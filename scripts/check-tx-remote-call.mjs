#!/usr/bin/env node
/**
 * check-tx-remote-call.mjs — @Transactional 方法体内禁止远程调用
 *
 * 背景：@Transactional 方法包裹远程 RPC/HTTP 调用是经典分布式事务反模式——
 * 远程调用成功但本地事务回滚会导致数据不一致（F3 红线家族）。
 * 与 check-tx-boundary-channel-call 互补：后者只盯**渠道资金**调用（带基线棘轮），
 * 本门禁覆盖所有远程形态（`xxxClient.anyMethod(...)` / RestTemplate / WebClient / HttpClient），
 * 用来兜住「非资金但同样不可回滚」的外部事实（实名核验、对账拉取、消息推送等）。
 *
 * 判据：
 *   R1 `@Transactional` 方法体内出现远程调用 → 红（基线已登记并写明排期的除外）
 *   R2 基线条目必须仍真实命中（修完后忘摘豁免 = 永久免检，同样红）
 *   R3 扫描面下限：`@Transactional` 方法数 / Java 文件数 / Client 字段数任一塌陷 → 红
 *
 * 🔴 2026-12-11 审阅 P1：旧判据两处失效，导致本门禁「1172 个事务方法 0 远程调用」的假绿：
 *   ① `:118` 要求 `.` 后的方法名首字母大写（Java 方法名全是小写）⇒ Client 字段分支永不命中；
 *   ② `:148` 取「窗口内最后一个 `{`」⇒ 方法体以 `if/try` 开头时只扫到内层块，方法后半段的
 *      远程调用被裁掉。两条都改成结构性判据，并补齐真夹具（旧 self-test 只有 1 条正例 +
 *      断言 0 违规，写死「主扫描已干净」，属自证式假绿）。
 *
 * 用法：
 *   node scripts/check-tx-remote-call.mjs
 *   node scripts/check-tx-remote-call.mjs --self-test
 */
import {
  existsSync,
  mkdirSync,
  writeFileSync,
  rmSync,
  readFileSync,
  readdirSync,
  statSync
} from 'node:fs';
import { dirname, join, resolve, relative } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const SRC = join(root, 'services', 'trade-service', 'src', 'main', 'java');
const BASELINE = join(root, 'scripts', 'tx-remote-call-baseline.json');
const TAG = '[check-tx-remote-call]';

/** 状态机 maskComments — 复制自 check-tx-boundary-channel-call.mjs 旗舰模板 */
export function maskComments(src) {
  const out = src.split('');
  let i = 0;
  let state = 'code';
  while (i < src.length) {
    const c = src[i];
    const n = src[i + 1];
    if (state === 'code') {
      if (c === '"') state = 'str';
      else if (c === "'") state = 'chr';
      else if (c === '/' && n === '/') {
        state = 'line';
        out[i] = ' ';
      } else if (c === '/' && n === '*') {
        state = 'block';
        out[i] = ' ';
        out[i + 1] = ' ';
        i += 2;
        continue;
      }
    } else if (state === 'line') {
      if (c === '\n') state = 'code';
      else out[i] = ' ';
    } else if (state === 'block') {
      if (c === '*' && n === '/') {
        out[i] = ' ';
        out[i + 1] = ' ';
        i += 2;
        state = 'code';
        continue;
      }
      if (c !== '\n') out[i] = ' ';
    } else if (state === 'str') {
      if (c === '\\') {
        out[i] = ' ';
        if (i + 1 < out.length) out[i + 1] = ' ';
        i += 2;
        continue;
      }
      if (c === '"') state = 'code';
      else if (c !== '\n') out[i] = ' ';
    } else if (state === 'chr') {
      if (c === '\\') {
        out[i] = ' ';
        if (i + 1 < out.length) out[i + 1] = ' ';
        i += 2;
        continue;
      }
      if (c === "'") state = 'code';
      else if (c !== '\n') out[i] = ' ';
    }
    i++;
  }
  return out.join('');
}

/** 找方法体 — {} 配对 */
export function methodBody(src, openBraceIndex) {
  let depth = 0;
  for (let i = openBraceIndex; i < src.length; i++) {
    if (src[i] === '{') depth++;
    else if (src[i] === '}') {
      depth--;
      if (depth === 0) return src.slice(openBraceIndex + 1, i);
    }
  }
  return src.slice(openBraceIndex + 1);
}

export function walk(dir, out = []) {
  if (!existsSync(dir)) return out;
  for (const name of readdirSync(dir)) {
    const p = join(dir, name);
    try {
      if (statSync(p).isDirectory()) walk(p, out);
      else if (name.endsWith('.java')) out.push(p);
    } catch {
      /* 不可读目录跳过 */
    }
  }
  return out;
}

/** 远程调用识别 */
export function remoteCalls(body, clientFields = []) {
  const hits = [];

  // 1. 已知 Client 字段调用
  if (clientFields.length) {
    const fieldRe = new RegExp('\\b(?:' + clientFields.join('|') + ')\\s*\\.', 'g');
    for (const m of body.matchAll(fieldRe)) {
      // 🔴 方法名首字母必须允许小写：Java 方法规范是 lowerCamelCase，
      // 旧判据 `^([A-Z]\w*)` 只认大驼峰 ⇒ Client 字段分支永不命中（2026-12-11 P1）。
      const after = body.slice(m.index + m[0].length);
      const methodMatch = after.match(/^\s*([A-Za-z_$][\w$]*)\s*\(/);
      if (!methodMatch) continue;
      const method = methodMatch[1];
      // 🔴 只排除**零参**的能力探测（`isConfigured()` / `hasSession()` / `getClass()`）：
      // 带参的 `getPhoneNumber(code)` / `isValidBarcode(code)` 是真实远程调用，不能一起放过
      //（2026-12-11 审阅：旧实现按前缀整类排除，把小写方法名放出来后这类调用会漏报）。
      const zeroArg = /^\(\s*\)/.test(after.slice(methodMatch[0].length - 1));
      if (zeroArg && /^(?:is|has|get|resolve)[A-Z]/.test(method)) continue;
      // Object 基础方法不是远程调用
      if (/^(?:toString|hashCode|equals|getClass)$/.test(method)) continue;
      hits.push({ kind: 'client-field', call: `${m[0]}${method}()` });
    }
  }

  // 2. HTTP REST 客户端（RestTemplate / WebClient / HttpClient）
  const HTTP_REST_RE = /\b(?:restTemplate|webClient|httpClient|okHttpClient)\s*\.\s*(\w+)\s*\(/g;
  for (const m of body.matchAll(HTTP_REST_RE)) {
    const method = m[1];
    // 与 Client 字段分支同口径：零参 get/is/has/resolve 是本地能力探测
    //（如 `restTemplate.getMessageConverters()`），不是远程调用；带参的才算。
    const zeroArg = /^\s*\)/.test(body.slice(m.index + m[0].length));
    if (zeroArg && /^(?:is|has|get|resolve)[A-Z]/.test(method)) continue;
    hits.push({ kind: 'http-rest', call: (m[0] ?? '').trim() });
  }

  return hits;
}

/** 从字段声明反查 Client 类型字段名 */
export function clientFieldNames(src) {
  const CLIENT_FIELD_RE =
    /\b(?:(?:private|protected|public)\s+)?(?:final\s+)?(?:[A-Za-z0-9_]+\.)*([A-Z][A-Za-z0-9_]*(?:Client|ServiceClient))\s+(\w+)\s*[;=]/g;
  return [...new Set([...src.matchAll(CLIENT_FIELD_RE)].map((m) => m[2]))];
}

/** 找所有 @Transactional 方法（方法体从匹配串末尾的 `{` 开始配对） */
export function findTxMethods(src) {
  const out = [];
  // 🔴 `throws` 子句必须允许：`...\) throws IOException {` 的方法体同样要扫，
  // 旧正则要求 `)` 后直接 `{` ⇒ 带 throws 的 @Transactional 方法整段漏扫（2026-12-11 审阅）。
  const METHOD_RE =
    /@Transactional\b[\s\S]{0,500}?\b(?:public|private|protected|static|\s)+[\w<>\[\],\s.?]+\s+(\w+)\s*\([^)]*\)\s*(?:throws[\w.,\s]+)?\{/g;
  for (const m of src.matchAll(METHOD_RE)) {
    const name = m[1];
    // 🔴 必须取「匹配串自身的开括号」：旧实现 `lastIndexOf('{', m.index + 500)` 会抓到
    // 方法体里的 `if (...) {` / `try {`，导致只扫到内层块、后半段远程调用被裁掉（2026-12-11 P1）。
    const openBraceIdx = m.index + m[0].length - 1;
    const body = methodBody(src, openBraceIdx);
    const lineNum = src.slice(0, m.index).split('\n').length;
    out.push({ name, body, lineNum });
  }
  return out;
}

/** 单文件检查（导出给钉测/文档脚本复用） */
export function checkOneFile(filePath) {
  const content = readFileSync(filePath, 'utf-8');
  const masked = maskComments(content);
  const txMethods = findTxMethods(masked);
  const clientFields = clientFieldNames(masked);

  const offenders = [];
  for (const tx of txMethods) {
    const calls = remoteCalls(tx.body, clientFields);
    if (calls.length > 0) {
      offenders.push({ method: tx.name, line: tx.lineNum, calls });
    }
  }

  return { txCount: txMethods.length, clientFields, offenders };
}

/** 字段名 → 简单类型（用于识别 Service 字段调用的跨方法远程）。 */
export function serviceFieldTypes(src) {
  const clean = maskComments(src);
  const map = {};
  const re =
    /\b(?:private|protected|public)\s+(?:final\s+)?(?:[A-Za-z0-9_]+\.)*([A-Z]\w*)\s+(\w+)\s*[;=]/g;
  for (const m of clean.matchAll(re)) {
    if (!(m[2] in map)) map[m[2]] = m[1];
  }
  return map;
}

/**
 * 跨方法盲区补齐（2026-12-15 审查）：
 * `@Transactional` 方法调用的 Service 字段方法若本身是「直连远程」的事务方法
 * （如 SessionOpenService#persistConsumerOpeningSession → PayScoreService#openServiceOrderForShopping），
 * 同属事务内远程调用，必须暴露出来走基线登记/整改，不能因跨方法而隐身。
 *
 * @param {{rel: string, content: string}[]} fileContents
 */
export function propagateServiceCallers(fileContents) {
  const directByType = new Map();
  for (const f of fileContents) {
    const masked = maskComments(f.content);
    const txMethods = findTxMethods(masked);
    const fields = clientFieldNames(masked);
    const type = f.rel
      .split('/')
      .pop()
      .replace(/\.java$/, '');
    for (const tx of txMethods) {
      if (remoteCalls(tx.body, fields).length === 0) continue;
      if (!directByType.has(type)) directByType.set(type, new Set());
      directByType.get(type).add(tx.name);
    }
  }
  const extra = [];
  for (const f of fileContents) {
    const masked = maskComments(f.content);
    const fieldTypes = serviceFieldTypes(masked);
    const txMethods = findTxMethods(masked);
    const clientFields = clientFieldNames(masked);
    for (const tx of txMethods) {
      if (remoteCalls(tx.body, clientFields).length > 0) continue;
      const calls = [];
      for (const [fieldName, fieldType] of Object.entries(fieldTypes)) {
        const methods = directByType.get(fieldType);
        if (!methods) continue;
        for (const method of methods) {
          const re = new RegExp(`\\b${fieldName}\\s*\\.\\s*${method}\\s*\\(`);
          if (re.test(tx.body)) {
            calls.push({ kind: 'service-field', call: `${fieldName}.${method}()` });
          }
        }
      }
      if (calls.length) {
        extra.push({
          key: `${f.rel}#${tx.name}`,
          rel: f.rel,
          method: tx.name,
          line: tx.lineNum,
          calls
        });
      }
    }
  }
  return extra;
}

/** 扫真实树，供 CLI 与钉测共用 */
export function evaluate() {
  const files = walk(SRC);
  let txMethods = 0;
  let clientFieldCount = 0;
  const offenders = [];
  const fileContents = [];
  for (const f of files) {
    const rel = relative(root, f).replace(/\\/g, '/');
    fileContents.push({ rel, content: readFileSync(f, 'utf-8') });
    const { txCount, clientFields, offenders: fileOffenders } = checkOneFile(f);
    txMethods += txCount;
    clientFieldCount += clientFields.length;
    for (const o of fileOffenders) {
      offenders.push({ key: `${rel}#${o.method}`, rel, ...o });
    }
  }
  for (const o of propagateServiceCallers(fileContents)) {
    if (!offenders.some((x) => x.key === o.key)) offenders.push(o);
  }
  return { files: files.length, txMethods, clientFieldCount, offenders };
}

/** R3：扫描面塌陷自检（正则失配时门禁会静默假绿） */
export function scanSanity({ files, txMethods, clientFieldCount }) {
  const errors = [];
  if (files < 300) errors.push(`R3 只扫到 ${files} 个 Java 文件（<300）——扫描面塌了`);
  if (txMethods < 1000)
    errors.push(`R3 只识别到 ${txMethods} 个 @Transactional 方法（<1000）——扫描面塌了`);
  if (clientFieldCount < 10) {
    errors.push(`R3 只识别到 ${clientFieldCount} 个 Client 字段（<10）——字段反查塌了`);
  }
  return errors;
}

export function loadBaseline(path = BASELINE) {
  if (!existsSync(path)) {
    return {
      error: `缺少基线文件 ${relative(root, path)}：存量必须显式登记并写排期，不能静默放行`
    };
  }
  try {
    return JSON.parse(readFileSync(path, 'utf8'));
  } catch (e) {
    return { error: `基线 JSON 解析失败：${e.message}` };
  }
}

/** R1 + R2：新增远程调用红；基线条目失效也红（棘轮只降不升） */
export function checkBaseline(offenders, baseline) {
  const errors = [];
  if (baseline.error) return [baseline.error];
  const entries = baseline.entries || [];
  for (const entry of entries) {
    if (!entry.key || !entry.reason) {
      errors.push(`基线条目缺 key 或 reason：${JSON.stringify(entry)}`);
    }
  }
  const liveKeys = new Set(offenders.map((o) => o.key));
  for (const entry of entries) {
    if (entry.key && !liveKeys.has(entry.key)) {
      errors.push(`R2 基线条目已不再命中（修完请摘掉豁免，防永久免检）：${entry.key}`);
    }
  }
  const exempt = new Set(entries.map((e) => e.key));
  for (const o of offenders) {
    if (exempt.has(o.key)) continue;
    errors.push(
      `R1 ${o.rel}:${o.line} #${o.method} 在 @Transactional 内调远程：` +
        o.calls.map((c) => `[${c.kind}] ${c.call}`).join(', ')
    );
  }
  return errors;
}

export function run() {
  const result = evaluate();
  const errors = [...scanSanity(result), ...checkBaseline(result.offenders, loadBaseline())];
  console.log(
    `${TAG} 扫描 ${result.files} Java 文件，${result.txMethods} 个 @Transactional 方法，` +
      `${result.offenders.length} 处事务内远程调用`
  );
  if (errors.length > 0) {
    console.error(`${TAG} FAIL：${errors.length} 项：`);
    for (const e of errors) console.error(`  - ${e}`);
    process.exit(1);
  }
  console.log(`${TAG} OK：无新增事务内远程调用（基线存量已逐条登记排期）`);
}

// -- Self-Test -------------------------------------------------------------
/**
 * 真夹具：每条都断言「期望命中数」，且必须包含**负例**（本地调用/能力探测/非事务方法），
 * 否则门禁会退化成「只会说 OK」的自证式假绿。
 */
export function selfTest() {
  console.log(`${TAG} 自检开始…`);
  const tmpDir = join(root, '.tmp', 'selftest-tx-remote');
  mkdirSync(tmpDir, { recursive: true });

  const fixtures = [
    [
      'TxGood.java',
      [
        'class T {',
        '  @Transactional',
        '  public void localOnly() {',
        '    orderRepository.save(order);',
        '  }',
        '}'
      ],
      0,
      '只有本地调用 → PASS'
    ],
    [
      'TxBadLower.java',
      [
        'class T {',
        '  private final IdentityVerifyClient identityVerifyClient;',
        '  @Transactional',
        '  public void verify() {',
        '    identityVerifyClient.verify("张三", "110101");',
        '  }',
        '}'
      ],
      1,
      'Client 字段 + 小写方法名 → 必须命中（旧判据 0 命中）'
    ],
    [
      'TxNestedBlock.java',
      [
        'class T {',
        '  private final WxPayClient wxPayClient;',
        '  @Transactional',
        '  public void settle(boolean x) {',
        '    if (x) {',
        '      log.info("x");',
        '    }',
        '    wxPayClient.chargeOrder(1L, 100);',
        '  }',
        '}'
      ],
      1,
      '方法体以 if 开头 → 仍须扫到后半段远程调用（旧判据只扫内层块）'
    ],
    [
      'TxProbeOnly.java',
      [
        'class T {',
        '  private final WxPayClient wxPayClient;',
        '  @Transactional',
        '  public boolean ready() {',
        '    return wxPayClient.isConfigured();',
        '  }',
        '}'
      ],
      0,
      'isXxx 能力探测不是远程调用 → PASS'
    ],
    [
      'TxPlainCall.java',
      [
        'class T {',
        '  private final WxPayClient wxPayClient;',
        '  public void notTx() {',
        '    wxPayClient.chargeOrder(1L, 100);',
        '  }',
        '}'
      ],
      0,
      '非 @Transactional 方法不在判据内 → PASS'
    ]
  ];

  let pass = 0;
  let fail = 0;
  for (const [path, lines, expectOffenders, desc] of fixtures) {
    const f = join(tmpDir, path);
    writeFileSync(f, lines.join('\n'));
    const { offenders } = checkOneFile(f);
    if (offenders.length === expectOffenders) {
      console.log(`  ✓ ${path}: ${desc}`);
      pass++;
    } else {
      console.error(
        `  ✗ ${path}: ${desc} — expected ${expectOffenders}, got ${offenders.length}` +
          (offenders.length
            ? ` (${offenders.map((o) => o.calls.map((c) => c.call).join(',')).join('; ')})`
            : '')
      );
      fail++;
    }
  }

  // 基线判据自检：命中项无豁免 = 红；豁免项不再命中 = 红
  const offenders = [
    {
      key: 'a/A.java#m',
      rel: 'a/A.java',
      method: 'm',
      line: 1,
      calls: [{ kind: 'client-field', call: 'c.x()' }]
    }
  ];
  const noExempt = checkBaseline(offenders, { entries: [] });
  const staleExempt = checkBaseline([], { entries: [{ key: 'a/A.java#m', reason: 'r' }] });
  if (noExempt.some((e) => e.startsWith('R1')) && staleExempt.some((e) => e.startsWith('R2'))) {
    console.log('  ✓ 基线判据：新增命中红 + 失效豁免红');
    pass++;
  } else {
    console.error('  ✗ 基线判据未按棘轮方向判红');
    fail++;
  }

  try {
    rmSync(tmpDir, { recursive: true, force: true });
  } catch {
    /* 清理失败不影响结论 */
  }
  console.log(`${TAG} 自检结束：${pass}/${pass + fail} 通过`);
  process.exit(fail === 0 ? 0 : 1);
}

// 仅在直接执行时跑主链：被夹具 import 时不得顺手扫全树（否则测试输出与耗时都被污染）
if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  if (process.argv.includes('--self-test') || process.argv.includes('--selftest')) {
    selfTest();
  } else {
    run();
  }
}
