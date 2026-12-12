#!/usr/bin/env node
/**
 * 门禁：controller 端点带「范围维度」参数时，方法体（含其递归调用的本文件私有方法）
 * 必须出现数据范围判据调用 —— 防 MA-621 / MA-623 复发。
 *
 * 背景（MA-621 / MA-623，2026-12-12）：
 *   `OpsWarehouseController` 的月结单 list/detail/export/drift 此前不传 operatorId，
 *   域受限账号（分仓 / 线长 / 单商户）可读**全平台**月结单（含 18 列财务 xlsx）；
 *   `MerchantFeeLedgerService.list` 同款——列表不判商户范围，不传 merchantId 就能看全平台台账。
 *   修法是统一过 `OpsWarehouseAdminService.requireWarehouseInScope` / `pushdownWarehouseIds`
 *   / `MerchantScopeService` 下推。新端点极易再漏，故落判据。
 *
 * 判红条件（刻意窄，宁可漏报不误报）——四条同时成立才红：
 *   ① 文件是**权限码体系内的运营/商户管理面控制器**（出现 `@RequiresPermissions`）；
 *      消费者端 / 设备令牌面（`/api/v2/devices`、`DeviceAuthInterceptor`）没有权限码体系，
 *      也就不存在「域受限账号」概念，整类不判；
 *   ② 方法是 **public 方法**（扫描 `services/<svc>/src/main/java` 下递归的 `*Controller.java`）；
 *   ③ 方法**形参带范围维度**（warehouseId / merchantId / deviceId / storeId），
 *      且该形参带 `@RequestParam` / `@PathVariable`（显式命名或隐式形参名）；
 *   ④ 该端点**不**由 `OpsDeviceScopeInterceptor` 统一兜底（类级前缀不在 `/api/v2/ops` 下，
 *      或路径模板里没有 `{deviceId}` 路径变量）——运营后台的 `{deviceId}` 路径变量由拦截器
 *      统一 `requireDeviceAccess`（`check-ops-device-scope` R1–R3 守着这条机制），controller 再判就是误报；
 *   ⑤ 方法体（含其调用的本文件方法，递归到本文件内）**既没有**范围判据调用
 *      （require\w*InScope / require\w*Access / pushdown\w*Ids / isGlobalScope /
 *       allowedDevices / allowedMerchantIds / allowedWarehouseIds /
 *       merchantScopeService / warehouseAdminService / scopeService /
 *       requireMerchantAccess / requireWarehouseInScope）**也没有**把调用者身份
 *      （operatorId(...) / userId(...) / ATTR_USER_ID）交给下游。
 *   ⑤ 之所以是「既无范围判据、也无身份下传」：MA-621/623 的真形态是**身份在 controller 层
 *      就被丢掉**（月结单 list/detail/export/drift 不传 operatorId、费用台账 list 不传 operatorId）。
 *      本仓既有约定是 controller 把 operatorId 交给 service、由 service 下推范围——只按
 *      「方法体无范围判据」判会把这类端点整批判红（首版实测 179 处，绝大多数是
 *      「身份已下传、范围在 service / OpsDeviceScopeInterceptor 里」），那是误报不是缺陷。
 *   其余形态（无范围维度参数、只读详情、身份已下传、拦截器兜底等）**只打印提示，不判红**。
 *
 * 豁免：`scripts/scope-gate-exemptions.json`，形如
 *   `{ "<相对路径>::<方法名>": { "why": "…" } }`；
 *   登记的条目必须仍存在于源码（条目漂移即失效并判红），且 why 不得为空。
 *
 * fail-closed：读不到文件 / 解析失败（花括号不配平、解析出 0 个方法）/ 找不到扫描根或豁免表 /
 *   扫描面塌陷（controller 数、public 方法数低于锚点）⇒ 一律判红，绝不把「没扫到」当成「没问题」。
 *
 * 自测：`node scripts/check-scope-gate-coverage.test.mjs`（合成夹具，正反两向）。
 *
 *   node scripts/check-scope-gate-coverage.mjs
 */
import { existsSync, readFileSync, readdirSync } from 'node:fs';
import { dirname, join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const TAG = '[check-scope-gate-coverage]';

const ROOT = process.env.SCOPE_GATE_ROOT
  ? resolve(process.env.SCOPE_GATE_ROOT)
  : resolve(dirname(fileURLToPath(import.meta.url)), '..');
const EXEMPTION_FILE = process.env.SCOPE_GATE_EXEMPTIONS
  ? resolve(process.env.SCOPE_GATE_EXEMPTIONS)
  : join(ROOT, 'scripts', 'scope-gate-exemptions.json');

/** 范围维度：命中即进入判定面。 */
export const SCOPE_DIMENSIONS = ['warehouseId', 'merchantId', 'deviceId', 'storeId'];

/** 范围判据调用（按标识符识别，不要求必须是方法调用形态）。 */
export const SCOPE_CALL_RE =
  /\b(?:require\w*InScope|require\w*Access|pushdown\w*Ids|isGlobalScope|allowedDevices|allowedMerchantIds|allowedWarehouseIds|merchantScopeService|warehouseAdminService|scopeService|requireMerchantAccess|requireWarehouseInScope)\b/;

const MODIFIER_RE =
  /^(?:(?:public|protected|private|static|final|synchronized|abstract|default|native|strictfp)\s+)*/;
/** 这些词出现在「返回类型」位置 ⇒ 不是方法声明（构造器以外的类型/控制流/调用形态）。 */
const NOT_A_TYPE = new Set([
  'record',
  'class',
  'interface',
  'enum',
  'new',
  'return',
  'throw',
  'if',
  'for',
  'while',
  'switch',
  'catch',
  'synchronized',
  'else',
  'do',
  'try',
  'assert',
  'case',
  'instanceof',
  'super',
  'this',
  'yield'
]);

/* ------------------------------------------------------------------ *
 * Java 掩码：注释抹成空格（保长度 ⇒ 行号/下标与原文一一对应）；
 * 另出一份「连字符串/字符/文本块内容一起抹掉」的版本，专供结构解析
 * （花括号/圆括号配平不被字符串里的括号带偏）。
 * ------------------------------------------------------------------ */
export function maskJava(src) {
  const noComments = src.split('');
  const fully = src.split('');
  const blankBoth = (i) => {
    if (noComments[i] !== '\n') noComments[i] = ' ';
    if (fully[i] !== '\n') fully[i] = ' ';
  };
  const blankFully = (i) => {
    if (fully[i] !== '\n') fully[i] = ' ';
  };
  let state = 'code';
  for (let i = 0; i < src.length; i += 1) {
    const c = src[i];
    const n = src[i + 1];
    const nn = src[i + 2];
    if (state === 'code') {
      if (c === '/' && n === '/') {
        state = 'line';
        blankBoth(i);
        blankBoth(i + 1);
        i += 1;
      } else if (c === '/' && n === '*') {
        state = 'block';
        blankBoth(i);
        blankBoth(i + 1);
        i += 1;
      } else if (c === '"' && n === '"' && nn === '"') {
        state = 'text';
        blankFully(i);
        blankFully(i + 1);
        blankFully(i + 2);
        i += 2;
      } else if (c === '"') {
        state = 'str';
        blankFully(i);
      } else if (c === "'") {
        state = 'chr';
        blankFully(i);
      }
      continue;
    }
    if (state === 'line') {
      if (c === '\n') state = 'code';
      else blankBoth(i);
      continue;
    }
    if (state === 'block') {
      if (c === '*' && n === '/') {
        blankBoth(i);
        blankBoth(i + 1);
        i += 1;
        state = 'code';
      } else {
        blankBoth(i);
      }
      continue;
    }
    if (state === 'str') {
      if (c === '\\') {
        blankFully(i);
        blankFully(i + 1);
        i += 1;
      } else if (c === '"') {
        blankFully(i);
        state = 'code';
      } else {
        blankFully(i);
      }
      continue;
    }
    if (state === 'chr') {
      if (c === '\\') {
        blankFully(i);
        blankFully(i + 1);
        i += 1;
      } else if (c === "'") {
        blankFully(i);
        state = 'code';
      } else {
        blankFully(i);
      }
      continue;
    }
    // text block
    if (c === '"' && n === '"' && nn === '"') {
      blankFully(i);
      blankFully(i + 1);
      blankFully(i + 2);
      i += 2;
      state = 'code';
    } else {
      blankFully(i);
    }
  }
  return { noComments: noComments.join(''), fully: fully.join('') };
}

function matchParen(text, open, limit = text.length) {
  let depth = 0;
  for (let i = open; i < limit; i += 1) {
    const c = text[i];
    if (c === '(') depth += 1;
    else if (c === ')') {
      depth -= 1;
      if (depth === 0) return i;
    }
  }
  return -1;
}

function matchBrace(text, open, limit = text.length) {
  let depth = 0;
  for (let i = open; i < limit; i += 1) {
    const c = text[i];
    if (c === '{') depth += 1;
    else if (c === '}') {
      depth -= 1;
      if (depth === 0) return i;
    }
  }
  return -1;
}

/**
 * 抽注解：返回 [{ name, args }]，args 为注解圆括号内原文（字符串保留）。
 * 同时返回「把注解整段抹成空格」的文本，供后续声明形态校验。
 */
function extractAnnotations(fully, noComments, start, end) {
  const out = [];
  const clean = fully.slice(start, end).split('');
  for (let i = start; i < end; i += 1) {
    if (fully[i] !== '@') continue;
    let j = i + 1;
    while (j < end && /[A-Za-z0-9_$.]/.test(fully[j])) j += 1;
    const name = fully.slice(i + 1, j);
    if (!name) continue;
    let k = j;
    while (k < end && /\s/.test(fully[k])) k += 1;
    if (fully[k] === '(') {
      const close = matchParen(fully, k, end);
      if (close < 0) break;
      for (let p = i; p <= close && p < end; p += 1) clean[p - start] = ' ';
      out.push({ name, args: noComments.slice(k + 1, close) });
      i = close;
    } else {
      // 无参注解：只抹 `@Name` 本身，绝不能连带抹掉下一个记号的首字符
      // （否则 `@GetMapping` 后面的 `@RequiresPermissions(...)` / `public` 会被吃掉 ⇒ 方法被静默跳过）
      for (let p = i; p < j && p < end; p += 1) clean[p - start] = ' ';
      out.push({ name, args: null });
      i = j - 1;
    }
  }
  return { annotations: out, clean: clean.join('') };
}

/**
 * 解析一个「成员头 + `{`」候选：只有真的是方法声明才返回方法描述。
 * 判据：头部最后一个顶层圆括号组是形参表；其前是标识符（方法名），
 * 再往前是「注解 + 修饰符 + 返回类型」，且无顶层 `=`、不以 `.` 结尾、返回类型不是关键字。
 */
function parseHeader(fully, noComments, start, braceIdx) {
  const headerFully = fully.slice(start, braceIdx);
  const groups = [];
  let depth = 0;
  let open = -1;
  for (let i = 0; i < headerFully.length; i += 1) {
    const c = headerFully[i];
    if (c === '(') {
      if (depth === 0) open = i;
      depth += 1;
    } else if (c === ')') {
      depth -= 1;
      if (depth === 0 && open >= 0) {
        groups.push([open, i]);
        open = -1;
      }
    }
  }
  if (!groups.length) return null;
  const [openIdx, closeIdx] = groups[groups.length - 1];

  // 方法名：形参表 `(` 之前最近的标识符
  let j = openIdx - 1;
  while (j >= 0 && /\s/.test(headerFully[j])) j -= 1;
  const nameEnd = j;
  while (j >= 0 && /[A-Za-z0-9_$]/.test(headerFully[j])) j -= 1;
  const name = headerFully.slice(j + 1, nameEnd + 1);
  if (!name || /^[0-9]/.test(name)) return null;
  const nameStart = j + 1;
  if (nameStart > 0 && /\s/.test(headerFully[nameStart - 1])) {
    let b = nameStart - 1;
    while (b >= 0 && /\s/.test(headerFully[b])) b -= 1;
    if (b >= 0 && headerFully[b] === '.') return null; // `foo.bar(` 调用
  }

  // 形参表之后只能是空白或 throws 子句
  const tail = headerFully.slice(closeIdx + 1);
  if (!/^\s*(?:throws\b[\s\S]*)?$/.test(tail)) return null;

  const { annotations, clean } = extractAnnotations(fully, noComments, start, start + nameStart);
  const pre = clean.trim();
  if (!pre) return null; // 构造器：没有返回类型
  // 顶层 `=` ⇒ 字段初始化/赋值，不是声明
  let d = 0;
  for (const ch of pre) {
    if (ch === '(' || ch === '<' || ch === '[') d += 1;
    else if (ch === ')' || ch === '>' || ch === ']') d -= 1;
    else if (ch === '=' && d === 0) return null;
  }
  const visibility = /^(public|protected|private)\b/.exec(pre)?.[1] ?? 'package';
  const withoutMods = pre.replace(MODIFIER_RE, '').trim();
  let typeText = withoutMods;
  if (typeText.startsWith('<')) {
    const gt = matchAngle(typeText, 0);
    if (gt < 0) return null;
    typeText = typeText.slice(gt + 1).trim();
  }
  if (!typeText || typeText.endsWith('.')) return null;
  const firstToken = /^[A-Za-z_$][\w$.]*/.exec(typeText)?.[0] ?? '';
  const head = firstToken.split('.')[0];
  if (!head || NOT_A_TYPE.has(head)) return null;
  if (!/^[\w$.<>\[\],?&\s]+$/.test(typeText)) return null;

  const paramsStart = start + openIdx + 1;
  const paramsEnd = start + closeIdx;
  return {
    name,
    visibility,
    annotations,
    params: noComments.slice(paramsStart, paramsEnd),
    paramsFully: fully.slice(paramsStart, paramsEnd),
    line: 1 + (noComments.slice(0, start + nameStart).match(/\n/g) || []).length
  };
}

function matchAngle(text, open) {
  let depth = 0;
  for (let i = open; i < text.length; i += 1) {
    const c = text[i];
    if (c === '<') depth += 1;
    else if (c === '>') {
      depth -= 1;
      if (depth === 0) return i;
    }
  }
  return -1;
}

/** 解析一个 Java 源文件里的全部方法声明（含嵌套类里的）。 */
export function parseJavaFile(src) {
  const { noComments, fully } = maskJava(src);
  const methods = [];
  let paren = 0;
  let memberStart = 0;
  let braces = 0;
  for (let i = 0; i < fully.length; i += 1) {
    const c = fully[i];
    if (c === '(') {
      paren += 1;
      continue;
    }
    if (c === ')') {
      if (paren > 0) paren -= 1;
      continue;
    }
    if (paren > 0) continue;
    if (c === ';') {
      memberStart = i + 1;
      continue;
    }
    if (c === '}') {
      braces -= 1;
      memberStart = i + 1;
      continue;
    }
    if (c === '{') {
      braces += 1;
      const header = parseHeader(fully, noComments, memberStart, i);
      if (header) {
        const bodyEnd = matchBrace(fully, i);
        if (bodyEnd < 0) {
          return { methods, balanced: false, noComments, fully, classAnnotations: [] };
        }
        methods.push({
          ...header,
          body: noComments.slice(i + 1, bodyEnd),
          bodyFully: fully.slice(i + 1, bodyEnd)
        });
      }
      // 类体/方法体打开后，下一个成员头从 `{` 之后起算
      // （否则类里第一个方法的头部会把 package/import/class 声明一起吞进来 ⇒ 方法被静默跳过）
      memberStart = i + 1;
    }
  }
  return {
    methods,
    balanced: braces === 0,
    noComments,
    fully,
    classAnnotations: classLevelAnnotations(fully, noComments)
  };
}

/** 顶层类声明上的注解（要拿类级 `@RequestMapping` 前缀）。 */
function classLevelAnnotations(fully, noComments) {
  const m = /\bclass\s+[A-Za-z_$][\w$]*/.exec(fully);
  if (!m) return [];
  let start = m.index;
  while (start > 0 && !';{}'.includes(fully[start - 1])) start -= 1;
  return extractAnnotations(fully, noComments, start, m.index).annotations;
}

const MAPPING_ANNO_RE = /^(?:Get|Post|Put|Delete|Patch|Request)Mapping$/;

/** 映射注解里的路径字面量。 */
export function mappingLiterals(annotations) {
  const out = [];
  for (const a of annotations || []) {
    if (!MAPPING_ANNO_RE.test(a.name) || !a.args) continue;
    for (const m of a.args.matchAll(/"([^"]*)"/g)) out.push(m[1]);
  }
  return out;
}

/** 运营后台前缀：OpsDeviceScopeInterceptor 就挂在这个前缀上（check-ops-device-scope R1–R3）。 */
export const OPS_INTERCEPTOR_PREFIX = '/api/v2/ops';

/**
 * 该端点是否由 `OpsDeviceScopeInterceptor` 统一过设备范围闸：
 * 类级前缀在 `/api/v2/ops` 下 **且** 路径模板里带 `{deviceId}` 路径变量
 * （拦截器读 `URI_TEMPLATE_VARIABLES_ATTRIBUTE` → `requireDeviceAccess`，类级/方法级模板都算）。
 * 这类端点 controller 层不需要再判——判了就是误报。
 */
export function coveredByOpsInterceptor(classAnnotations, methodAnnotations) {
  const classPaths = mappingLiterals(classAnnotations);
  if (!classPaths.some((p) => p.startsWith(OPS_INTERCEPTOR_PREFIX))) return false;
  return [...classPaths, ...mappingLiterals(methodAnnotations)].some((p) =>
    p.includes('{deviceId}')
  );
}

/** 按顶层逗号切形参表，返回每段的原文（下标与 params 对齐）。 */
export function splitParams(params, paramsFully) {
  const segs = [];
  let depth = 0;
  let segStart = 0;
  for (let i = 0; i < paramsFully.length; i += 1) {
    const c = paramsFully[i];
    if (c === '(' || c === '<' || c === '[' || c === '{') depth += 1;
    else if (c === ')' || c === '>' || c === ']' || c === '}') depth -= 1;
    else if (c === ',' && depth === 0) {
      segs.push(params.slice(segStart, i));
      segStart = i + 1;
    }
  }
  segs.push(params.slice(segStart));
  return segs.filter((s) => s.trim() !== '');
}

/** 形参的生效参数名：注解显式命名优先，否则取形参名。 */
export function effectiveParamName(paramText) {
  const explicit = /@(?:RequestParam|PathVariable)\s*\(\s*(?:(?:name|value)\s*=\s*)?"([^"]+)"/.exec(
    paramText
  );
  if (explicit) return explicit[1];
  const declared = /([A-Za-z_$][\w$]*)\s*(?:\[\s*\])*\s*$/.exec(paramText.trim());
  return declared ? declared[1] : null;
}

/**
 * 方法形参里出现的范围维度（去重）。
 *
 * 只认**带 `@RequestParam` / `@PathVariable` 的形参**：请求体 DTO、record 分量、
 * 普通服务形参里的同名字段都不是「请求层范围维度」，判进去必是误报（宁可判据窄）。
 */
export function dimensionParams(params, paramsFully) {
  const hits = [];
  for (const seg of splitParams(params, paramsFully)) {
    if (!/@(?:RequestParam|PathVariable)\b/.test(seg)) continue;
    const name = effectiveParamName(seg);
    if (name && SCOPE_DIMENSIONS.includes(name) && !hits.includes(name)) hits.push(name);
  }
  return hits;
}

/** 方法体 + 其递归调用的本文件方法体（去重防环），用于范围判据识别。 */
export function collectScopeText(method, byName, visited = new Set()) {
  if (visited.has(method)) return '';
  visited.add(method);
  let text = method.bodyFully;
  // 只跟进**无限定**调用（`foo(...)` / `this.foo(...)` 之外的写法不跟）：
  // `x.foo(...)` 是别的对象的方法，不能因为本文件恰好有个同名方法就算进来（会凭空多出范围判据）
  for (const m of method.bodyFully.matchAll(/(?<![.\w$])([A-Za-z_$][\w$]*)\s*\(/g)) {
    const callee = byName.get(m[1]);
    if (!callee) continue;
    text += `\n${collectScopeText(callee, byName, visited)}`;
  }
  return text;
}

/** 豁免表形状校验（fail-closed：形状不对就红）。 */
export function validateExemptions(exemptions) {
  const problems = [];
  if (exemptions === null || typeof exemptions !== 'object' || Array.isArray(exemptions)) {
    return ['豁免表必须是 JSON 对象'];
  }
  for (const [key, entry] of Object.entries(exemptions)) {
    if (!key.includes('::')) {
      problems.push(`豁免键格式错误（应为 "<相对路径>::<方法名>"）：${key}`);
      continue;
    }
    if (entry === null || typeof entry !== 'object' || Array.isArray(entry)) {
      problems.push(`豁免条目 ${key} 必须是对象`);
      continue;
    }
    if (typeof entry.why !== 'string' || entry.why.trim() === '') {
      problems.push(`豁免条目 ${key} 缺 why（必须写清为什么可以不判红）`);
    }
  }
  return problems;
}

/**
 * 调用者身份：方法体（或其调用的本文件方法）里出现 operatorId(...) / userId(...) /
 * ATTR_USER_ID ⇒ 身份已交给下游，范围下推由 service 承担（本仓的既有约定），不判红。
 */
export const IDENTITY_RE = /\b(?:operatorId|userId|operator)\s*\(|\bATTR_USER_ID\b/;

/**
 * 运营/商户管理面控制器：文件里出现权限码注解 `@RequiresPermissions`。
 * 消费者端 / 设备令牌面（`/api/v2/devices`、`DeviceAuthInterceptor`）没有权限码体系，
 * 也就不存在「域受限账号」概念，整类不判（判进去必是误报）。
 */
export const OPERATOR_FILE_RE = /@RequiresPermissions\b/;

/**
 * 纯判据：喂 [{ path, source }] + 豁免表，返回 { ok, problems, hints, stats }。
 * 夹具直接调它，不碰真实树。
 */
export function judgeScopeGate({ files, exemptions }) {
  const problems = [...validateExemptions(exemptions)];
  const hints = [];
  const stats = {
    controllers: 0,
    methods: 0,
    dimensionMethods: 0,
    withScopeCall: 0,
    interceptorCovered: 0,
    delegated: 0,
    exempted: 0
  };
  const seenKeys = new Set();

  for (const file of files) {
    stats.controllers += 1;
    let parsed;
    try {
      parsed = parseJavaFile(file.source);
    } catch (e) {
      problems.push(`${file.path}: 解析失败（${e.message}）——fail-closed`);
      continue;
    }
    if (!parsed.balanced) {
      problems.push(`${file.path}: 花括号不配平，解析失败——fail-closed`);
      continue;
    }
    if (parsed.methods.length === 0) {
      problems.push(`${file.path}: 一个方法都没解析出来——解析退化（fail-closed）`);
      continue;
    }
    const byName = new Map();
    for (const m of parsed.methods) {
      if (!byName.has(m.name)) byName.set(m.name, m);
    }
    const operatorFile = OPERATOR_FILE_RE.test(parsed.fully);
    for (const m of parsed.methods) {
      if (m.visibility !== 'public') continue;
      stats.methods += 1;
      const key = `${file.path}::${m.name}`;
      seenKeys.add(key);
      if (!operatorFile) continue;
      const dims = dimensionParams(m.params, m.paramsFully);
      if (!dims.length) continue;
      stats.dimensionMethods += 1;
      if (coveredByOpsInterceptor(parsed.classAnnotations, m.annotations)) {
        stats.interceptorCovered += 1;
        continue;
      }
      const text = collectScopeText(m, byName);
      if (SCOPE_CALL_RE.test(text)) {
        stats.withScopeCall += 1;
        continue;
      }
      if (IDENTITY_RE.test(text)) {
        stats.delegated += 1;
        continue;
      }
      const entry = exemptions && typeof exemptions === 'object' ? exemptions[key] : undefined;
      if (entry && typeof entry.why === 'string' && entry.why.trim() !== '') {
        stats.exempted += 1;
        hints.push(`提示：${key} 按登记豁免 —— ${entry.why}`);
        continue;
      }
      problems.push(
        `${file.path}:${m.line}  ${m.name}  形参含范围维度 [${dims.join(', ')}]，但方法体` +
          `（含其调用的本文件私有方法）既没有范围判据调用（require*InScope / require*Access / ` +
          `pushdown*Ids / isGlobalScope / allowed* / *scopeService），也没有把调用者身份` +
          `（operatorId/userId/ATTR_USER_ID）交给下游 —— 域受限账号可越权读全平台数据`
      );
    }
  }

  for (const key of Object.keys(exemptions && typeof exemptions === 'object' ? exemptions : {})) {
    if (!seenKeys.has(key)) {
      problems.push(
        `豁免条目漂移：${key} 在源码里已不存在（文件或方法被删/改名）——请同步删除该登记`
      );
    }
  }

  if (stats.methods === 0) {
    problems.push('扫描面塌陷：一个 public 方法都没解析出来——判据可能已失效（fail-closed）');
  }

  return { ok: problems.length === 0, problems, hints, stats };
}

/* ----------------------------- CLI ----------------------------- */

/** 扫 `services/<svc>/src/main/java` 下递归的 `*Controller.java`（读不到一律记成问题，fail-closed）。 */
export function collectControllers(root) {
  const problems = [];
  const files = [];
  const servicesDir = join(root, 'services');
  if (!existsSync(servicesDir)) {
    problems.push(`找不到扫描根 ${servicesDir}——门禁无判据（fail-closed）`);
    return { files, problems };
  }
  let services;
  try {
    services = readdirSync(servicesDir, { withFileTypes: true });
  } catch (e) {
    problems.push(`读不到 ${servicesDir}（${e.message}）——fail-closed`);
    return { files, problems };
  }
  const walk = (dir) => {
    let entries;
    try {
      entries = readdirSync(dir, { withFileTypes: true });
    } catch (e) {
      problems.push(`读不到目录 ${relative(root, dir).replace(/\\/g, '/')}（${e.message}）`);
      return;
    }
    for (const entry of entries) {
      const full = join(dir, entry.name);
      if (entry.isDirectory()) walk(full);
      else if (/Controller\.java$/.test(entry.name)) files.push(full);
    }
  };
  for (const svc of services) {
    if (!svc.isDirectory()) continue;
    const base = join(servicesDir, svc.name, 'src', 'main', 'java');
    if (!existsSync(base)) continue;
    walk(base);
  }
  const sources = [];
  for (const full of files.sort()) {
    const path = relative(root, full).replace(/\\/g, '/');
    try {
      sources.push({ path, source: readFileSync(full, 'utf8') });
    } catch (e) {
      problems.push(`${path}: 读不到文件（${e.message}）——fail-closed`);
    }
  }
  return { files: sources, problems };
}

function main() {
  const { files, problems: collectProblems } = collectControllers(ROOT);
  const problems = [...collectProblems];

  let exemptions;
  if (!existsSync(EXEMPTION_FILE)) {
    problems.push(
      `找不到豁免表 ${relative(ROOT, EXEMPTION_FILE).replace(/\\/g, '/')}——fail-closed`
    );
    exemptions = {};
  } else {
    try {
      exemptions = JSON.parse(readFileSync(EXEMPTION_FILE, 'utf8'));
    } catch (e) {
      problems.push(`豁免表解析失败（${e.message}）——fail-closed`);
      exemptions = {};
    }
  }

  const verdict = judgeScopeGate({ files, exemptions });
  problems.push(...verdict.problems);

  const minControllers = Number(process.env.SCOPE_GATE_MIN_CONTROLLERS || 30);
  const minMethods = Number(process.env.SCOPE_GATE_MIN_METHODS || 300);
  if (files.length < minControllers) {
    problems.push(
      `只扫到 ${files.length} 个 controller（锚点 ${minControllers}）——扫描面塌了，零命中不可信`
    );
  }
  if (verdict.stats.methods < minMethods) {
    problems.push(
      `只解析出 ${verdict.stats.methods} 个 public 方法（锚点 ${minMethods}）——解析器退化，零命中不可信`
    );
  }

  for (const h of verdict.hints) console.log(`${TAG} ${h}`);
  if (problems.length) {
    console.error(
      `${TAG} FAIL：${problems.length} 处范围闸缺失/异常（扫描 ${verdict.stats.controllers} 个 controller / ` +
        `${verdict.stats.methods} 个 public 方法；带范围维度形参 ${verdict.stats.dimensionMethods} 个 = ` +
        `${verdict.stats.withScopeCall} 已有范围判据 + ${verdict.stats.interceptorCovered} 拦截器兜底 + ` +
        `${verdict.stats.delegated} 身份已下传 + ${verdict.stats.exempted} 按登记豁免）：`
    );
    for (const p of problems) console.error(`  - ${p}`);
    console.error(
      '\n修法：把 operatorId 下传并在方法体（或本文件私有方法）调 require*InScope / require*Access / ' +
        'pushdown*Ids / isGlobalScope / allowed*Ids / *scopeService；确实不需要判范围的，' +
        '在 scripts/scope-gate-exemptions.json 里带 why 登记。'
    );
    process.exit(1);
  }
  console.log(
    `${TAG} OK：扫描 ${verdict.stats.controllers} 个 controller / ${verdict.stats.methods} 个 public 方法；` +
      `带范围维度形参 ${verdict.stats.dimensionMethods} 个（${verdict.stats.withScopeCall} 个已有范围判据，` +
      `${verdict.stats.interceptorCovered} 个由 OpsDeviceScopeInterceptor 兜底，` +
      `${verdict.stats.delegated} 个身份已下传 service，${verdict.stats.exempted} 个按登记豁免）`
  );
}

const isCli =
  process.argv[1] !== undefined &&
  resolve(process.argv[1]) === resolve(fileURLToPath(import.meta.url));
if (isCli) main();
