#!/usr/bin/env node
/**
 * 异常类型字典覆盖门禁（G7 §7.27 FS-G7-5）。
 *
 * 判据：运营异常台按 `exception_type` 字典渲染类型标签，而类型串来自代码字面量
 * （`opsExceptionService.report("X", …)`）——字面量不在字典里 ⇒ 异常真产了但后台显示不出来。
 * 本门禁把两侧对账：① 抽取全部 report 站点首参（含本文件/被引类里的 static final String 常量）；
 * ② 解析 SysDictBootstrap.seedCatalog() 的 exception_type 内置集（启动时 ensureMissingDictItems
 * 会对已存在库补种 ⇒ 改这里就够，不需要迁移）；③ 差集必须为空。
 *
 * 动态站点（首参是变量/方法返回值）机器无法静态求值 ⇒ 记数并钉在上限 BASELINE_DYNAMIC 上，
 * 新增动态站点会红，逼人来登记它的取值集合。
 *
 * 2026-12-28 追加：标题归一化词表前后端同源对账（见文件尾段）。
 */
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

// 扫描根固定仓根（2026-12-30 gate-root-env-ban）：不接受环境变量改根
// （CI 可被改指假树假绿）；夹具把门禁复制进沙箱 scripts/ 后 spawn。
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const errors = [];

/** ops_exception.exception_type 的列宽（varchar(32)）。 */
const EXCEPTION_TYPE_MAX = 32;

function fail(msg) {
  errors.push(msg);
}

function stripComments(src) {
  return src.replace(/\/\*[\s\S]*?\*\//g, '').replace(/(^|[^:])\/\/.*$/gm, '$1');
}

function walkJava(dir, acc = []) {
  if (!fs.existsSync(dir)) return acc;
  for (const ent of fs.readdirSync(dir, { withFileTypes: true })) {
    const p = path.join(dir, ent.name);
    if (ent.isDirectory()) {
      if (ent.name === 'node_modules' || ent.name === 'target') continue;
      walkJava(p, acc);
    } else if (ent.name.endsWith('.java')) acc.push(p);
  }
  return acc;
}

const srcRoots = [
  'services/trade-service/src/main/java',
  'services/user-service/src/main/java',
  'services/payment-service/src/main/java',
  'services/order-service/src/main/java',
  'common'
];
const files = [];
for (const rel of srcRoots) {
  const abs = path.join(root, rel);
  if (!fs.existsSync(abs)) continue;
  if (fs.statSync(abs).isFile() && abs.endsWith('.java')) files.push(abs);
  else walkJava(abs, files);
}

const consts = new Map();
const bodies = new Map();
for (const f of files) {
  const src = stripComments(fs.readFileSync(f, 'utf8'));
  bodies.set(f, src);
  for (const m of src.matchAll(/\bstatic\s+final\s+String\s+([A-Z][A-Z0-9_]*)\s*=\s*"([^"]+)"/g)) {
    if (!consts.has(m[1])) consts.set(m[1], m[2]);
  }
}

/** 把类型实参解析成字面量：字符串字面量直接取，标识符查 static final String 常量。 */
function resolveType(token, file) {
  const lit = /^"([^"]+)"$/.exec(token.trim());
  if (lit) return lit[1];
  const name = token.trim();
  if (!/^[A-Z][A-Z0-9_]*$/.test(name)) return null;
  const local = new RegExp(`\\bString\\s+${name}\\s*=\\s*"([^"]+)"`).exec(bodies.get(file) ?? '');
  if (local) return local[1];
  return consts.get(name) ?? null;
}

const reportSites = [];
const dynamicSites = [];
// 首参是变量/方法返回值的站点：取值集合人工枚举自源码，新增此类站点必须先来这儿登记集合，否则红。
const DYNAMIC_TYPE_SETS = {
  // OpsExceptionScannerService：scanDoorOpen 传字面量，scanUpdatedState(…, type, …) 的两个调用点
  'OpsExceptionScannerService.java': [
    'RECOGNITION_STUCK',
    'SETTLEMENT_STUCK',
    'DOOR_OPEN_TOO_LONG'
  ],
  // JiangyiRecognitionTimeoutService:196-206 exceptionType(cause) 的 switch 三个分支
  'JiangyiRecognitionTimeoutService.java': [
    'JIANGYI_CLASS_MAPPING_MISS',
    'RECOGNITION_FAILED',
    'RECOGNITION_TIMEOUT'
  ]
};
for (const f of files) {
  const src = bodies.get(f);
  const baseline = DYNAMIC_TYPE_SETS[path.basename(f)];
  for (const m of src.matchAll(
    /\b(?:opsExceptionService|exceptionService)\.report\(\s*([^,()]*(?:\([^()]*\))?[^,()]*),/g
  )) {
    const arg = m[1].trim();
    const type = resolveType(arg, f);
    if (type === null) {
      if (!baseline) dynamicSites.push(`${path.relative(root, f)}: report( 首参未解析 = ${arg}`);
      else
        for (const t of baseline)
          reportSites.push({ type: t, where: `${path.relative(root, f)}（动态集合）` });
    } else reportSites.push({ type, where: path.relative(root, f) });
  }
  for (const m of src.matchAll(/\breport\(\s*session,\s*([^,]+),/g)) {
    const arg = m[1].trim();
    const type = resolveType(arg, f);
    if (type === null) {
      if (!baseline)
        dynamicSites.push(`${path.relative(root, f)}: report(session, …) 第 2 参未解析 = ${arg}`);
    } else reportSites.push({ type, where: path.relative(root, f) });
  }
}

const bootstrap = path.join(
  root,
  'services/trade-service/src/main/java/com/aicabinet/trade/service/SysDictBootstrap.java'
);
const bootSrc = stripComments(fs.readFileSync(bootstrap, 'utf8'));
const start = bootSrc.indexOf('map.put("exception_type"');
if (start < 0) fail('SysDictBootstrap 里找不到 exception_type 的内置集');
let block = '';
if (start >= 0) {
  let depth = 0;
  for (let i = bootSrc.indexOf('(', start); i < bootSrc.length; i++) {
    if (bootSrc[i] === '(') depth++;
    else if (bootSrc[i] === ')') depth--;
    block += bootSrc[i];
    if (depth === 0) break;
  }
}
const dictValues = new Set();
const mBlock = /m\(([\s\S]*)\)\s*\)/.exec(block);
if (mBlock) {
  const tokens = [];
  for (const t of mBlock[1].matchAll(/"([^"]+)"|([A-Z][A-Z0-9_]*)/g)) {
    tokens.push(t[1] !== undefined ? t[1] : t[2]);
  }
  for (let i = 0; i + 1 < tokens.length; i += 2) {
    dictValues.add(
      /^[A-Z][A-Z0-9_]*$/.test(tokens[i]) ? (consts.get(tokens[i]) ?? tokens[i]) : tokens[i]
    );
  }
}
if (dictValues.size === 0) fail('exception_type 内置集解析为空（写法变了，请同步本门禁）');

const missing = [...new Set(reportSites.filter((s) => !dictValues.has(s.type)).map((s) => s.type))];
for (const type of missing) {
  const where = reportSites.filter((s) => s.type === type).map((s) => s.where);
  fail(
    `代码会写但 exception_type 字典没有：${type}（${where.join(' / ')}）⇒ 后台异常台渲染不出该类型`
  );
}

if (dynamicSites.length > 0) {
  fail(
    '未登记的动态 report 站点（首参是变量/方法返回值，机器求不出值）——' +
      '请把它的取值集合加进 DYNAMIC_TYPE_SETS 再提交：\n' +
      dynamicSites.map((s) => `  - ${s}`).join('\n')
  );
}

const dictOnlyTypes = [...dictValues].filter((v) => !reportSites.some((s) => s.type === v));

// 🔴 2026-12-13（MA-641）：`ops_exception.exception_type` 是 varchar(32)。超长类型会让
// opsExceptionService.report 的 INSERT 直接抛「value too long for type character varying(32)」，
// 任务整条 FAILED——platform-fund-daily 曾因 PLATFORM_FUND_PAYOUT_FLOW_MISSING(33) 每日失败，
// 而本门禁原先只看「在不在字典里」，看不见列宽。字典值与 report 站点两侧都要卡长度。
for (const type of new Set([...dictValues, ...reportSites.map((s) => s.type)])) {
  if (type.length > EXCEPTION_TYPE_MAX) {
    fail(
      `exception_type 超长（${type.length} > ${EXCEPTION_TYPE_MAX}，ops_exception.exception_type varchar(32)）：${type}` +
        ` ⇒ report() 的 INSERT 会抛 value too long、任务整条失败`
    );
  }
}

// ── 标题归一化词表前后端同源（2026-12-28）──────────────────────────────────
// ops_exception.title 写入侧 OpsExceptionService.normalizeTitle 与前端展示侧
// clients/admin-vue/src/utils/exception-title.ts 各维护一份「英文枚举 → 中文」
// 替换表：写入侧管新建卡，前端兜存量行。两份词表此前无同源校验，改一侧漏一侧
// 就会出现「新卡中文、存量行英文」（或反之）的漂移，且替换对任意标题生效，
// 词表里混入通用英文词会改写正常标题（如 OPEN API → 待处理 API，上一批已删
// OPEN/CLOSED/OFFLINE/ONLINE）。本段把两侧解析成有序 (pattern → label) 序列
// 逐项对账（含 *_DEAD 复合正则的位置），并锁死通用词不得回潮。
// 解析不到锚点/序列过短一律红（fail-closed），不许静默跳过。
const GENERIC_TITLE_WORDS = ['OPEN', 'CLOSED', 'OFFLINE', 'ONLINE'];
const backendTitleSeq = [];
const opsSvcPath = path.join(
  root,
  'services/trade-service/src/main/java/com/aicabinet/trade/service/OpsExceptionService.java'
);
if (!fs.existsSync(opsSvcPath)) {
  fail('标题词表同源：找不到 OpsExceptionService.java（fail-closed）');
} else {
  const svcSrc = stripComments(fs.readFileSync(opsSvcPath, 'utf8')).replace(/\r\n/g, '\n');
  const mStart = svcSrc.indexOf('static String normalizeTitle(');
  if (mStart < 0) {
    fail('标题词表同源：OpsExceptionService 里找不到 normalizeTitle（写法变了，请同步本门禁）');
  } else {
    // 方法体 = 自签名起第一个 { 到配平的 }
    let depth = 0;
    let body = '';
    for (let i = svcSrc.indexOf('{', mStart); i < svcSrc.length; i++) {
      if (svcSrc[i] === '{') depth++;
      else if (svcSrc[i] === '}') depth--;
      body += svcSrc[i];
      if (depth === 0) break;
    }
    for (const m of body.matchAll(/replaceAll\("((?:[^"\\]|\\.)*)",\s*"((?:[^"\\]|\\.)*)"\)/g)) {
      // Java 字符串字面量里的 \\b 还原为正则 \b，与前端正则字面量同形比较
      backendTitleSeq.push([m[1].replace(/\\\\/g, '\\'), m[2]]);
    }
    if (backendTitleSeq.length < 10) {
      fail(
        `标题词表同源：normalizeTitle 只解析出 ${backendTitleSeq.length} 条 replaceAll（锚点下限 10，写法变了请同步本门禁）`
      );
    }
  }
}

const frontendTitleSeq = [];
const titleTsPath = path.join(root, 'clients/admin-vue/src/utils/exception-title.ts');
if (!fs.existsSync(titleTsPath)) {
  fail('标题词表同源：找不到 clients/admin-vue/src/utils/exception-title.ts（fail-closed）');
} else {
  const tsSrc = stripComments(fs.readFileSync(titleTsPath, 'utf8')).replace(/\r\n/g, '\n');
  const parseLabelMap = (name) => {
    const start = tsSrc.indexOf(`const ${name}`);
    if (start < 0) {
      fail(`标题词表同源：exception-title.ts 里找不到 ${name}（写法变了，请同步本门禁）`);
      return [];
    }
    const open = tsSrc.indexOf('{', start);
    const close = tsSrc.indexOf('};', open);
    if (open < 0 || close < 0) {
      fail(`标题词表同源：${name} 词表块解析失败（fail-closed）`);
      return [];
    }
    return [...tsSrc.slice(open, close).matchAll(/([A-Z][A-Z0-9_]*):\s*'([^']+)'/g)].map((m) => [
      `\\b${m[1]}\\b`,
      m[2]
    ]);
  };
  const codeSeq = parseLabelMap('TITLE_CODE_LABELS');
  const tokenSeq = parseLabelMap('TITLE_TOKEN_LABELS');
  // *_DEAD 复合正则必须存在且位于类型码与状态词之间（顺序决定 NOTIFICATION_DEAD
  // 先命中完整码文案而不是被复合规则收敛成「死信」）。
  const composites = [];
  for (const m of tsSrc.matchAll(/text\.replace\(\/(.+?)\/g,\s*'([^']+)'\)/g)) {
    if (m[1].includes('_DEAD') || m[1].includes('DEAD_')) composites.push([m[1], m[2]]);
  }
  if (composites.length !== 2) {
    fail(
      `标题词表同源：exception-title.ts 里 *_DEAD 复合正则解析出 ${composites.length} 条（应为 2，写法变了请同步本门禁）`
    );
  }
  const codeLoopAt = tsSrc.indexOf('Object.entries(TITLE_CODE_LABELS)');
  const compositeAt = tsSrc.indexOf('text.replace(/', codeLoopAt);
  const tokenLoopAt = tsSrc.indexOf('Object.entries(TITLE_TOKEN_LABELS)');
  if (!(codeLoopAt >= 0 && compositeAt > codeLoopAt && tokenLoopAt > compositeAt)) {
    fail('标题词表同源：exception-title.ts 替换顺序不是 类型码 → *_DEAD 复合 → 状态词');
  }
  frontendTitleSeq.push(...codeSeq, ...composites, ...tokenSeq);
  if (frontendTitleSeq.length < 10) {
    fail(
      `标题词表同源：exception-title.ts 只解析出 ${frontendTitleSeq.length} 条替换（锚点下限 10）`
    );
  }
}

if (backendTitleSeq.length >= 10 && frontendTitleSeq.length >= 10) {
  const fmt = (seq) => seq.map(([p, l]) => `${p} → ${l}`).join('；');
  if (JSON.stringify(backendTitleSeq) !== JSON.stringify(frontendTitleSeq)) {
    fail(
      '标题归一化词表前后端不一致（OpsExceptionService.normalizeTitle vs exception-title.ts，' +
        '改一侧必须同批改另一侧）：\n' +
        `    后端：${fmt(backendTitleSeq)}\n    前端：${fmt(frontendTitleSeq)}`
    );
  }
  for (const word of GENERIC_TITLE_WORDS) {
    if (backendTitleSeq.some(([p]) => p === `\\b${word}\\b`)) {
      fail(
        `标题词表混入通用英文词 ${word}：替换对任意标题生效，会改写含该词的正常标题（商品/渠道名），不得入替换集`
      );
    }
  }
}

if (errors.length) {
  console.error('check-exception-type-dict: FAIL');
  for (const e of errors) console.error(`  ✗ ${e}`);
  process.exit(1);
}
console.log(
  `check-exception-type-dict: PASS（report 站点 ${new Set(reportSites.map((s) => s.type)).size} 类 ⊆ ` +
    `exception_type 字典 ${dictValues.size} 类；字典内 ${dictOnlyTypes.length} 类由其他链路/历史写入；` +
    `动态站点全部已登记；标题词表前后端 ${backendTitleSeq.length} 条同源）`
);
