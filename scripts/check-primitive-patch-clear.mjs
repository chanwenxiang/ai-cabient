#!/usr/bin/env node
/**
 * 门禁：MyBatis-Plus「primitive 实体 patch 清零」+「嵌套三元混 null/primitive 拆箱 NPE」。
 *
 * 定位（2027-01-02 冻结口径）：本门禁只**防已知形态回归**，不保证拦截一切语义变体；
 * 资金语义正确性靠行为测试（单测/IT）与逐文件审查兜底，不得把本门禁当作安全证明。
 * 已知覆盖边界（P2 记录，不阻塞）：record 组件的 primitive 字段不入类表；扫描范围仅
 * `services/**\/src/main/java`（测试代码及其它目录不在扫描范围）。
 *
 * 两条判据都来自 2026-12-31 80 项验收 P0/P1（只修实例不入口岸，同类还会再出）：
 *
 *  A. P0-1（M20 月结确认清零）：`new MerchantSettlementBill()` 仅 set status/confirmed_at，
 *     因实体金额/单数字段为 primitive（new 默认 0），MP `update(entity, wrapper)` 非空更新
 *     把未 set 的 primitive 列一并写成 0 且不可恢复。判据：实体 patch（`new X()` / `X.builder()` /
 *     跨方法返回的 patch / 形参 patch / 集合实参 `updateBatchById(List.of(x))`）未经 insert/save
 *     直接作为 `.update(v, ...)` / `.updateById(v)` / `.saveOrUpdate(v)` / `.updateBatchById(list)`
 *     的实体参数，且实体类声明了 primitive 数值/布尔/字符字段（含继承来的）⇒ 红。
 *     清列/改状态必须走 UpdateWrapper 显式 set 目标列。
 *
 *  B. P1-1（M11 报损 NPE）：嵌套三元里混 `null` 与基本类型分支，Java 数值提升会把 `null`
 *     拆箱成 primitive ⇒ NullPointerException。
 *     判据：**任一句子位置**（赋值/返回/实参/字段初始化/条件分支内/括号内/lambda 体内）的三元树里，
 *     存在「作为另一个三元分支出现」的三元节点，其两个分支一边是 `null` 字面量、另一边是
 *     基本类型表达式（强转 `(int)`/`(char)`/`(boolean)`、`.intValue()` 等、基本类型变量、
 *     `Math.min/max/abs`、数值字面量）⇒ 红。单层 `cond ? null : (int) x` 不报
 *     （条件表达式类型为包装类，不拆箱，已用 javac 实证）。
 *
 * 假绿防线（四轮回派 B–I，2026-12-31）：
 *  - 作用域：变量表按**栈**解析（遮蔽：内层不得顶替外层、外层 persist 不得洗白内层）；
 *    lambda 形参、`instanceof` 模式变量也是声明事件（不得解析到外层同名 safe 变量）。
 *  - persist（「已持久化」）必须同时满足：
 *      (1) 接收者是仓储/mapper（`xxxRepository`/`xxxMapper`/`xxxMapper` 接口内裸调用）；
 *          `otherService.insert(v)` / `list.add(v)` 之类任意对象不算；
 *      (2) 在 update **之前**（顺序）；
 *      (3) **支配** update：persist 所在的每个「不确定区间」（条件块含无花括号单语句 /
 *          lambda 体 / 匿名类体 / 局部类体 / 三元分支 / 短路 `&&`/`||` 右侧）都必须也包含
 *          update 位置；否则该 persist 不算（条件分支里才 insert、三元里 insert、短路里 insert、
 *          局部类里 insert 都不洗白）；例外：if/else 与「if 内 insert + return」的 upsert 形态
 *          （insert 与 update 互斥，属既有 upsert 语义）；
 *      (4) 其后没有对同名变量**重赋值**。
 *  - 来源（变量级追踪，不再有「方法体里有仓储读就整块放行」）：
 *      只有能正向证明的才算整实体来源：仓储**任意**方法调用（`*Repository/*Mapper.xxx(`）、
 *      `Optional` 链（`.get()/.orElse()/.orElseThrow()`）、同文件 helper 返回仓储读（重载全部 safe
 *      才算 safe）、for-each 源为仓储结果/已证明安全集合、`values()/stream()/toList()` 的**源**
 *      已证明安全、lambda 实参来自安全集合/Optional 或功能接口回调实参为仓储读、
 *      形参的全部同文件/跨文件调用点实参都安全（或为已持久化的 patch）。
 *      其余（`new X()`、`X.builder()`、跨方法返回 patch、形参 patch、字段/数组/强转/requireNonNull
 *      包裹的 patch、无证据来源）⇒ 判红（`primitive-entity-patch` / `primitive-entity-patch-unproven`）。
 *  - 集合实参：`updateBatchById(List.of(a, b))`（多元素全查）、非裸标识符元素、`List.copyOf`、
 *    `new ArrayList<>()` + `add(x)`、`stream().map(...).toList()` / `Collectors.toList()`。
 *  - 掩码：文本块（`"""`）单独状态处理；未闭合字符串/字符/文本块/块注释一律 fail-closed。
 *  - 类表：类名与文件名不一致、无类型声明、花括号不配平、未闭合字面量 ⇒ fail-closed（抛错）；
 *    **包私有字段**、**继承**（含 `extends com.foo.Base` 全限定名）、**嵌套类/第二顶层类**都计入；
 *    同名不同包**并集**（任一有 primitive 字段即算，不覆盖）；`package-info.java` 跳过；
 *    文件名对应类型不要求是第一个顶层类型（包私有 helper 在前不假红）。
 *
 * 注释/字符串/文本块内容掩成等长空白（保留行号）。
 *
 *   node scripts/check-primitive-patch-clear.mjs
 */
import { existsSync, readFileSync, readdirSync, statSync } from 'node:fs';
import { dirname, join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-primitive-patch-clear]';
// G（第五轮收紧，2027-01-02 冻结口径）：下限贴近实测（1741 文件 / 161 primitive 类），
// 只留 ~2-3% 余量——旧值 500 / 120 分别允许 71% / 25.5% 退化（解析器悄悄坏掉仍绿）。
const MIN_FILES = 1700;
/** primitive 实体类数量下限：解析器退化/目录变更时会掉下来，防假绿 */
const MIN_PRIMITIVE_CLASSES = 158;
/**
 * 锚点类：必须被判为「含 primitive 字段」，否则说明扫描/解析退化。
 * G（第五轮）：除两个核心实体外，补「嵌套类」（CacheEntry，CacheService 内部类）与
 * 「同名不同包并集」（Merchant：domain.Merchant 有 primitive，common.dto.OrderViews.Merchant 无）
 * 两类锚点，钉住 G 面（嵌套类入表 + 同名并集）。仓库里没有「继承 primitive 父类」的真类
 * （无继承闭包锚点），该形态由夹具 G3/G4 钉。
 */
export const PRIMITIVE_ANCHORS = [
  'MerchantSettlementBill',
  'CabinetOrder',
  'CacheEntry',
  'Merchant'
];

function* walkJava(dir) {
  let entries;
  try {
    entries = readdirSync(dir);
  } catch {
    return;
  }
  for (const name of entries) {
    if (name === 'target' || name === 'node_modules') continue;
    const p = join(dir, name);
    const st = statSync(p);
    if (st.isDirectory()) yield* walkJava(p);
    else if (name.endsWith('.java')) yield p;
  }
}

/**
 * 注释/字符串/字符/文本块换等长空白，保留换行与行号。
 * 返回 {text, errors}：未闭合的块注释/字符串/字符/文本块记入 errors（fail-closed 用）。
 */
export function maskJavaSource(src) {
  let out = '';
  let state = 'code';
  const errors = [];
  const openLine = (i) => src.slice(0, i).split('\n').length;
  for (let i = 0; i < src.length; i++) {
    const c = src[i];
    const n = src[i + 1];
    if (state === 'code') {
      if (c === '/' && n === '/') {
        out += '  ';
        i++;
        state = 'line';
      } else if (c === '/' && n === '*') {
        out += '  ';
        i++;
        state = 'block';
      } else if (c === '"' && n === '"' && src[i + 2] === '"') {
        out += '   ';
        i += 2;
        state = 'textblock';
      } else if (c === '"') {
        out += c;
        state = 'str';
      } else if (c === "'") {
        out += c;
        state = 'char';
      } else {
        out += c;
      }
      continue;
    }
    if (state === 'line') {
      if (c === '\n') {
        out += '\n';
        state = 'code';
      } else out += ' ';
      continue;
    }
    if (state === 'block') {
      if (c === '*' && n === '/') {
        out += '  ';
        i++;
        state = 'code';
      } else out += c === '\n' ? '\n' : ' ';
      continue;
    }
    if (state === 'textblock') {
      if (c === '\\') {
        out += '  ';
        i++;
        if (i < src.length) out += src[i] === '\n' ? '\n' : ' ';
        continue;
      }
      if (c === '"' && n === '"' && src[i + 2] === '"') {
        out += '   ';
        i += 2;
        state = 'code';
        continue;
      }
      out += c === '\n' ? '\n' : ' ';
      continue;
    }
    // 字符串/字符字面量内容：掩掉（引号内文本不参与判据）
    if (c === '\\') {
      out += '  ';
      i++;
      if (i < src.length) out += src[i] === '\n' ? '\n' : ' ';
      continue;
    }
    // G（第四轮）：字符字面量不允许跨行 —— 换行即视为未闭合（fail-closed），不再静默吞掉
    if (c === '\n') {
      errors.push(
        state === 'char'
          ? `未闭合的字符字面量（起始行 ${openLine(i)}）`
          : `未闭合的字符串字面量（起始行 ${openLine(i)}）`
      );
      out += '\n';
      state = 'code';
      continue;
    }
    if ((state === 'str' && c === '"') || (state === 'char' && c === "'")) {
      out += c;
      state = 'code';
    } else {
      out += ' ';
    }
  }
  if (state === 'block') errors.push('未闭合的块注释');
  if (state === 'str') errors.push('未闭合的字符串字面量');
  if (state === 'char') errors.push('未闭合的字符字面量');
  if (state === 'textblock') errors.push('未闭合的文本块（"""）');
  return { text: out, errors };
}

/** 兼容旧调用：只取掩码文本。 */
export function maskJavaComments(src) {
  return maskJavaSource(src).text;
}

/** 花括号配平检查（掩码后文本）。 */
function bracesBalanced(text) {
  let d = 0;
  for (const ch of text) {
    if (ch === '{') d++;
    else if (ch === '}') {
      d--;
      if (d < 0) return false;
    }
  }
  return d === 0;
}

const PRIMITIVE_TYPES = 'int|long|short|byte|double|float|boolean|char';

/** 取简单类名（去掉包名/泛型/数组后缀）。 */
function simpleName(type) {
  if (!type) return type;
  let t = String(type)
    .trim()
    .replace(/<[\s\S]*>$/, '')
    .replace(/\[\]$/, '');
  const dot = t.lastIndexOf('.');
  if (dot >= 0) t = t.slice(dot + 1);
  return t.trim();
}

function depthArray(src) {
  const depth = new Int32Array(src.length + 1);
  let d = 0;
  for (let i = 0; i < src.length; i++) {
    depth[i] = d;
    const ch = src[i];
    if (ch === '{') d++;
    else if (ch === '}') d = Math.max(0, d - 1);
  }
  depth[src.length] = d;
  return depth;
}

function matchingBrace(text, open) {
  let d = 0;
  for (let i = open; i < text.length; i++) {
    if (text[i] === '{') d++;
    else if (text[i] === '}') {
      d--;
      if (d === 0) return i;
    }
  }
  return text.length - 1;
}

/** 从 `open`（指向 `(`）找配对的 `)`。 */
function matchingParen(src, open) {
  let d = 0;
  for (let i = open; i < src.length; i++) {
    if (src[i] === '(') d++;
    else if (src[i] === ')') {
      d--;
      if (d === 0) return i;
    }
  }
  return src.length;
}

/** 顶层（不跨括号）按逗号切分。 */
function splitTopLevel(text, sep = ',') {
  const out = [];
  let d = 0;
  let cur = '';
  for (const ch of text) {
    if (ch === '(' || ch === '[' || ch === '{') d++;
    else if (ch === ')' || ch === ']' || ch === '}') d = Math.max(0, d - 1);
    if (ch === sep && d === 0) {
      out.push(cur);
      cur = '';
    } else cur += ch;
  }
  if (cur.trim() || out.length > 0) out.push(cur);
  return out;
}

/**
 * 解析单个 Java 源文件的类型声明与「是否声明 primitive 实例字段」。
 * fail-closed：结构不完整/畸形（无类型声明、找不到与文件名一致的类型、花括号不配平、未闭合字面量）一律抛错。
 *
 * G（第四轮）：包私有字段计入；`extends` 支持全限定名（取简单名）；**嵌套类/第二顶层类**一并解析
 * （返回 `types`）；文件名对应类型不要求是第一个顶层声明（包私有 helper 在前不假红）。
 */
export function parseTypeDecl(rel, rawSource) {
  const relNorm = String(rel).replace(/\\/g, '/');
  const { text, errors } = maskJavaSource(rawSource);
  if (errors.length > 0) {
    throw new Error(`${rel}: ${errors.join('; ')}`);
  }
  if (!bracesBalanced(text)) {
    throw new Error(`${rel}: 花括号不配平（结构畸形）`);
  }
  const declRe = /\b(class|record|interface|enum)\s+([A-Za-z_$][\w$]*)/g;
  const decls = [...text.matchAll(declRe)];
  if (decls.length === 0) {
    throw new Error(`${rel}: 找不到类型声明（未知结构）`);
  }
  const fileBase = relNorm
    .split('/')
    .pop()
    .replace(/\.java$/, '');
  const depth = depthArray(text);
  // 圆括号深度：record 组件 / 构造器形参 / 方法形参都在括号里，不是字段
  const pdepth = new Int32Array(text.length + 1);
  let p = 0;
  for (let i = 0; i < text.length; i++) {
    pdepth[i] = p;
    if (text[i] === '(') p++;
    else if (text[i] === ')') p = Math.max(0, p - 1);
  }
  pdepth[text.length] = p;

  const fieldRe = new RegExp(
    `(?:^|[\\s;{}])((?:(?:private|protected|public|static|final|volatile|transient)\\s+)*)` +
      `(?:${PRIMITIVE_TYPES})\\s+[A-Za-z_$][\\w$]*\\s*(?:[;=,])`,
    'g'
  );
  const fieldMatches = [...text.matchAll(fieldRe)];

  const types = [];
  for (const d of decls) {
    const name = d[2];
    // 类型体：声明名之后第一个 `{`
    const bodyStart = text.indexOf('{', d.index + d[0].length);
    if (bodyStart < 0) {
      throw new Error(`${rel}: 类型 ${name} 缺少类体（结构畸形）`);
    }
    const bodyEnd = matchingBrace(text, bodyStart);
    const bodyDepth = depth[bodyStart] + 1;
    let hasPrimitiveField = false;
    for (const m of fieldMatches) {
      if (m.index <= bodyStart || m.index >= bodyEnd) continue;
      if (depth[m.index] !== bodyDepth) continue; // 只认本类型直属成员（局部变量/形参/嵌套类不算）
      if (pdepth[m.index] !== 0) continue; // 括号内（record 组件/构造器形参/方法形参）不是字段
      if (/static/.test(m[1])) continue; // 静态常量不是实体列
      hasPrimitiveField = true;
      break;
    }
    // 继承：`class Sub extends Base` / `extends com.foo.Base<T>`（只对 class 有意义）
    let extendsName = null;
    if (d[1] === 'class') {
      const after = text.slice(d.index + d[0].length);
      const ext = /^\s*(?:<[^>]*>)?\s*extends\s+([A-Za-z_$][\w$.]*)/.exec(after);
      if (ext) extendsName = simpleName(ext[1]);
    }
    const isTop = depth[d.index] === 0;
    types.push({ name, hasPrimitiveField, extendsName, topLevel: isTop, index: d.index });
  }
  const main = types.find((t) => t.topLevel && t.name === fileBase);
  if (!main) {
    const topNames = types.filter((t) => t.topLevel).map((t) => t.name);
    throw new Error(
      `${rel}: 找不到与文件名一致的类型声明（顶层类型：${topNames.join(', ') || '无'}，错位）`
    );
  }
  return {
    className: main.name,
    hasPrimitiveField: main.hasPrimitiveField,
    extendsName: main.extendsName,
    types
  };
}

/**
 * 解析仓库内所有实体类是否声明 primitive 字段（按简单类名索引）。
 * - 继承闭包：`class Sub extends Base` 且 Base 有 primitive 字段 ⇒ Sub 也算 primitive 实体（不动点迭代）；
 * - 嵌套类/第二顶层类一并入表；同名不同包**并集**（任一有 primitive 字段即算，不覆盖）；
 * - `package-info.java` / `module-info.java` 跳过（无类型声明，不是实体）。
 * 畸形即抛错（fail-closed）。
 */
export function buildPrimitiveClassMap(root) {
  const own = new Map(); // cls -> {rel, hasOwn, supers:Set}
  for (const p of walkJava(join(root, 'services'))) {
    const norm = p.replace(/\\/g, '/');
    if (!norm.includes('/src/main/java/')) continue;
    const rel = relative(root, p).replace(/\\/g, '/');
    const base = rel.split('/').pop();
    if (base === 'package-info.java' || base === 'module-info.java') continue;
    const parsed = parseTypeDecl(rel, readFileSync(p, 'utf8'));
    for (const t of parsed.types) {
      const prev = own.get(t.name);
      const supers = prev ? prev.supers : new Set();
      if (t.extendsName) supers.add(t.extendsName);
      own.set(t.name, {
        rel: prev ? prev.rel : rel,
        hasOwn: (prev ? prev.hasOwn : false) || t.hasPrimitiveField,
        supers
      });
    }
  }
  const primitive = new Map();
  for (const [cls, info] of own) {
    if (info.hasOwn) primitive.set(cls, info.rel);
  }
  let changed = true;
  while (changed) {
    changed = false;
    for (const [cls, info] of own) {
      if (primitive.has(cls)) continue;
      for (const sup of info.supers) {
        if (primitive.has(sup)) {
          primitive.set(cls, info.rel);
          changed = true;
          break;
        }
      }
    }
  }
  return primitive;
}

function lineLocator(src) {
  const starts = [0];
  for (let i = 0; i < src.length; i++) if (src[i] === '\n') starts.push(i + 1);
  return (idx) => {
    let lo = 0;
    let hi = starts.length - 1;
    while (lo < hi) {
      const mid = (lo + hi + 1) >> 1;
      if (starts[mid] <= idx) lo = mid;
      else hi = mid - 1;
    }
    return lo + 1;
  };
}

/** 写操作（update 家族）。`updateById` 家族任何接收者都算（service/this/super/裸）；`update` 只认仓储接收者。 */
const UPDATE_BY_ID_FAMILY =
  'updateById|updateAllColumnById|saveOrUpdate|saveOrUpdateBatch|updateBatchById';
const UPDATE_ALL = `${UPDATE_BY_ID_FAMILY}|update`;
/** 第二参是否像 MyBatis-Plus 的 Wrapper（`update(entity, wrapper)` 形态判据）。 */
function looksLikeWrapperArg(t) {
  const s = String(t || '').trim();
  if (!s) return false;
  if (/\b(?:UpdateWrapper|LambdaUpdateWrapper|LambdaQueryWrapper|QueryWrapper|Wrappers)\b/.test(s))
    return true;
  if (/\.\s*(?:lambdaUpdate|lambdaQuery)\s*\(/.test(s)) return true;
  if (/^(?:wrapper|updateWrapper|queryWrapper|uw|qw|lambdaWrapper)$/i.test(s)) return true;
  if (
    /\.\s*(?:eq|ne|in|isNull|isNotNull|like|likeRight|ge|le|gt|lt|set|and|or|apply|last)\s*\(/.test(
      s
    )
  )
    return true;
  return false;
}

/** 新增操作：出现即认为实体已被 insert（后续 update 合法） */
const INSERT_LIKE = 'insert|save|insertIfAbsent|insertIgnore|saveBatch';

/** 仓储/mapper 接收者：`xxxRepository` / `xxxMapper` / `repository` / `mapper` / `repo` / `dao` … */
const REPO_RECEIVER_RE = /(?:Repository|Mapper|mapper|repository|repo|Repo|Dao|DAO)$/;
/** 仓储类型的类名后缀（用于类型校验：不能只看接收者名字后缀，如 `Cache billRepository` 不是仓储）。 */
const REPO_TYPE_RE = /(?:Repository|Mapper|Dao|DAO|BaseTradeMapper|BaseMapper)$/;

/**
 * 接收者（`x` / `this.x`）的声明类型简单名：局部变量绑定 → 字段；拿不到返回 null。
 * （C：persist receiver 不能只按名字后缀判——`Cache billRepository` 这种按名像仓储但类型不是的可不行）
 */
function receiverDeclaredType(ctx, recv, pos) {
  if (!recv) return null;
  const name = /^this\s*\.\s*([A-Za-z_$][\w$]*)$/.test(recv) ? recv.split('.').pop() : recv;
  if (!/^[A-Za-z_$][\w$]*$/.test(name)) return null;
  if (!/^this\s*\./.test(recv)) {
    const arr = ctx.bindings.get(name);
    if (arr) {
      for (let i = arr.length - 1; i >= 0; i--) {
        const r = arr[i];
        if (r.pos > pos) continue;
        if (r.end != null && pos >= r.end) continue;
        if (!inScope(ctx.scope, r, pos)) continue;
        if (r.kind === 'decl' || r.kind === 'assign') ensureSource(ctx, r);
        if (r.cls) return r.cls;
        break;
      }
    }
    // 形参（方法签名里的声明类型；同名参数优先于字段）
    const owner = findOwnerMethod(ctx, pos);
    const param = owner ? owner.params.find((pp) => pp.name === name) : null;
    if (param && param.type) return param.type;
  }
  const f = ctx.fields.get(name);
  if (f && f.type) return f.type;
  return null;
}

/**
 * F（第五轮）：仓储接收者上的方法**只认读命名**才算「整实体来源」——
 * `billRepository.buildPatch()` 这类「仓储名接收者 + 非读方法」不得无脑判 safe（旧实现把
 * 任意仓储方法当 safe，被固化成 F11 正例 ⇒ 假绿）。写方法（insert/save/update/delete…）
 * 与构造/加工方法（build / make / to / create / new / assemble 前缀）不算读。
 */
function isRepoReadMethod(mName) {
  if (!mName) return false;
  const n = String(mName).trim();
  if (
    /^(?:find|select|get|list|query|load|count|exists|has|is|sum|total|read|search|fetch|scan|page|stream|values|keySet|entrySet|size|isEmpty)/.test(
      n
    )
  ) {
    return true;
  }
  if (/^by[A-Z_]/.test(n)) return true; // MyBatis 风格派生查询 byXxx / by_product
  if (/^by[a-z]/.test(n)) return true;
  return false;
}

/** 接收者是否是仓储/mapper（名后缀 + 声明类型校验；类型拿不到时按名兜底）。 */
function receiverIsRepository(ctx, recv, pos) {
  if (!recv) return false;
  const last = recv.split('.').pop();
  if (!REPO_RECEIVER_RE.test(last)) return false;
  const type = receiverDeclaredType(ctx, recv, pos);
  if (!type) return true;
  return REPO_TYPE_RE.test(type);
}

/**
 * 判断 `{` 之前是不是「条件分支」（if/else/for/while/switch/catch/try/do 块）。
 */
function isConditionalBlockOpen(prefix) {
  const tail = prefix.slice(-400);
  const m = /(\bif|\belse|\bfor|\bwhile|\bswitch|\bcatch|\btry|\bdo|\))\s*$/.exec(tail);
  if (!m) return false;
  if (m[1] !== ')') return true;
  let depth = 0;
  for (let i = tail.length - 1; i >= 0; i--) {
    if (tail[i] === ')') depth++;
    else if (tail[i] === '(') {
      depth--;
      if (depth === 0) {
        const before = tail.slice(0, i);
        return /\b(if|for|while|switch|catch)\s*$/.test(before);
      }
    }
  }
  return false;
}

/**
 * 「不确定/条件区间」列表（第四轮 C）：某位置的 guard 栈 = 包含它的区间集合。
 *  - 条件块体（if/else/for/while/switch/catch/try/do 的 `{...}`）与无花括号单语句；
 *  - lambda 体（块体 `{...}` 或表达式）；
 *  - 匿名类体 `new X(...) { ... }`；
 *  - 局部类/嵌套类体（类声明出现在另一个类体内部，depth >= 1 的 `{`）；
 *  - 三元分支（`?` 到三元表达式结束）；
 *  - 短路右侧（`&&` / `||` 之后到当前表达式结束）。
 * 返回 [{start, end}]（左闭右开）。
 */
function guardRegions(src) {
  const regions = [];
  const add = (a, b) => {
    if (b > a) regions.push({ start: a, end: b });
  };

  // (a) 无花括号条件语句（含 do 单句：`do x.insert(v); while (c);`）
  for (const m of src.matchAll(/\b(if|for|while|else|do)\b/g)) {
    let i = m.index + m[0].length;
    while (i < src.length && /\s/.test(src[i])) i++;
    if (m[1] === 'do') {
      // do 单句体：`do <stmt>;`（有花括号由块级扫描处理）
      if (src[i] === '{') continue;
      let d = 0;
      let j = i;
      for (; j < src.length; j++) {
        const c = src[j];
        if (c === '(' || c === '[' || c === '{') d++;
        else if (c === ')' || c === ']' || c === '}') {
          if (d === 0) break;
          d--;
        } else if (c === ';' && d === 0) break;
      }
      add(i, j + 1);
      continue;
    }
    if (m[1] !== 'else') {
      if (src[i] !== '(') continue;
      const close = matchingParen(src, i);
      i = close + 1;
      while (i < src.length && /\s/.test(src[i])) i++;
    } else if (src.startsWith('if', i)) {
      continue; // else if 由 if 分支处理
    }
    if (src[i] === '{') continue; // 有花括号：由块级扫描处理
    let d = 0;
    let j = i;
    for (; j < src.length; j++) {
      const c = src[j];
      if (c === '(' || c === '[' || c === '{') d++;
      else if (c === ')' || c === ']' || c === '}') {
        if (d === 0) break;
        d--;
      } else if (c === ';' && d === 0) break;
    }
    add(i, j + 1);
  }

  // (b) lambda 体（表达式体）
  for (const m of src.matchAll(/->/g)) {
    let i = m.index + 2;
    while (i < src.length && /\s/.test(src[i])) i++;
    if (src[i] === '{') continue; // 块体：块级扫描处理
    let d = 0;
    let j = i;
    for (; j < src.length; j++) {
      const c = src[j];
      if (c === '(' || c === '[' || c === '{') d++;
      else if (c === ')' || c === ']' || c === '}') {
        if (d === 0) break;
        d--;
      } else if ((c === ',' || c === ';') && d === 0) break;
    }
    add(i, j + 1);
  }

  // (c) 块级：条件块 / lambda 块体 / 匿名类体 / 局部类或嵌套类体
  const depth = depthArray(src);
  for (let i = 0; i < src.length; i++) {
    if (src[i] !== '{') continue;
    const before = src.slice(Math.max(0, i - 400), i);
    const cond = isConditionalBlockOpen(before);
    const lambdaBody = /->\s*$/.test(before);
    const anonClass = /new\s+[A-Za-z_$][\w$.<>]*\s*\([^;{}]*\)\s*$/.test(before);
    const nestedClass =
      depth[i] >= 1 &&
      /\b(class|interface|enum|record)\s+[A-Za-z_$][\w$]*(?:\s*<[^>]*>)?(?:\s+extends\s+[\w$.<>]+)?(?:\s+implements\s+[\w$.,<>\s]+)?\s*$/.test(
        before
      );
    if (cond || lambdaBody || anonClass || nestedClass) {
      add(i, matchingBrace(src, i) + 1);
    }
  }

  // (d) 三元分支：`?` 到三元表达式结束
  const depth2 = parenLikeDepth(src);
  for (let i = 0; i < src.length; i++) {
    if (src[i] !== '?') continue;
    if (src[i + 1] === '?' || src[i + 1] === '.' || src[i - 1] === '?') continue;
    if (src[i - 1] === '<' || src[i - 1] === ',') continue; // 泛型通配符（粗略排除）
    const rest = src.slice(i + 1);
    if (/^\s*(?:>|,|extends\b|super\b)/.test(rest)) continue;
    // 找匹配的 `:`
    const d0 = depth2[i];
    let pending = 0;
    let colon = -1;
    for (let j = i + 1; j < src.length; j++) {
      if (depth2[j] !== d0) continue;
      const ch = src[j];
      if (ch === '?') {
        if (src[j + 1] === '?' || src[j + 1] === '.' || src[j - 1] === '?') continue;
        if (/^\s*(?:>|,|extends\b|super\b)/.test(src.slice(j + 1))) continue;
        pending++;
      } else if (ch === ':') {
        if (pending === 0) {
          colon = j;
          break;
        }
        pending--;
      } else if (ch === ';' || ch === '{' || ch === '}') {
        break;
      }
    }
    if (colon < 0) continue;
    let d = d0;
    let end = src.length;
    for (let j = colon + 1; j < src.length; j++) {
      const ch = src[j];
      if (ch === '(' || ch === '[' || ch === '{') d++;
      else if (ch === ')' || ch === ']' || ch === '}') {
        if (d <= d0) {
          end = j;
          break;
        }
        d--;
      } else if ((ch === ',' || ch === ';') && d === d0) {
        end = j;
        break;
      }
    }
    add(i, end);
  }

  // (e) 短路右侧：`&&` / `||` 到当前表达式结束
  for (let i = 0; i < src.length - 1; i++) {
    if (!((src[i] === '&' && src[i + 1] === '&') || (src[i] === '|' && src[i + 1] === '|')))
      continue;
    let d = 0;
    let j = i + 2;
    for (; j < src.length; j++) {
      const c = src[j];
      if (c === '(' || c === '[' || c === '{') d++;
      else if (c === ')' || c === ']' || c === '}') {
        if (d === 0) break;
        d--;
      } else if ((c === ';' || c === ',') && d === 0) break;
    }
    add(i + 2, j);
  }

  regions.sort((a, b) => a.start - b.start || b.end - a.end);
  return regions;
}

/** 括号/方括号/花括号嵌套深度（与 parenDepth 同）。 */
function parenLikeDepth(text) {
  const depth = new Int32Array(text.length + 1);
  let d = 0;
  for (let i = 0; i < text.length; i++) {
    depth[i] = d;
    const ch = text[i];
    if (ch === '(' || ch === '[' || ch === '{') d++;
    else if (ch === ')' || ch === ']' || ch === '}') d = Math.max(0, d - 1);
  }
  depth[text.length] = d;
  return depth;
}

/** 区间列表里是否所有包含 a 的区间也包含 b（persist 支配 update）。 */
function dominatedBy(regions, a, b) {
  for (const r of regions) {
    if (r.start > a) break;
    if (a >= r.start && a < r.end) {
      if (!(b >= r.start && b < r.end)) return false;
    }
  }
  return true;
}

/** 块作用域链：`blockOf[i]` = 包住位置 i 的最内层 `{` 下标（顶层 -1）。 */
function scopeIndex(src) {
  const blockOf = new Int32Array(src.length + 1).fill(-1);
  const parent = new Map();
  let cur = -1;
  for (let i = 0; i < src.length; i++) {
    blockOf[i] = cur;
    const ch = src[i];
    if (ch === '{') {
      parent.set(i, cur);
      cur = i;
    } else if (ch === '}') {
      cur = parent.has(cur) ? parent.get(cur) : -1;
    }
  }
  blockOf[src.length] = cur;
  return { blockOf, parent };
}

function inScope(index, rec, pos) {
  if (rec.end != null && pos >= rec.end) return false;
  let b = index.blockOf[pos];
  while (b !== -1) {
    if (b === rec.block) return true;
    b = index.parent.has(b) ? index.parent.get(b) : -1;
  }
  return rec.block === -1;
}

/** 从 `pos` 起取到同层 `;`/`,`/`)`（声明 RHS 结束位置）。 */
function declRhsEnd(src, pos) {
  let d = 0;
  for (let i = pos; i < src.length; i++) {
    const c = src[i];
    if (c === '(' || c === '[' || c === '{') d++;
    else if (c === ')' || c === ']' || c === '}') {
      if (d === 0) return i;
      d--;
    } else if ((c === ';' || c === ',') && d === 0) return i;
  }
  return src.length;
}

// ── 方法/字段定义解析 ──────────────────────────────────────────────────────

/** 解析本文件的方法定义（名/形参/方法体区间）。 */
function parseMethods(src) {
  const methods = [];
  const re =
    /\b([A-Za-z_$][\w$<>\[\],.?\s]*?)\s+([A-Za-z_$][\w$]*)\s*\(([^;{}()]*)\)\s*(?:throws\s+[\w$.,\s]+)?\{/g;
  for (const m of src.matchAll(re)) {
    const name = m[2];
    if (
      [
        'if',
        'for',
        'while',
        'switch',
        'catch',
        'synchronized',
        'else',
        'do',
        'try',
        'new'
      ].includes(name)
    ) {
      continue;
    }
    const open = src.indexOf('{', m.index + m[0].length - 1);
    const close = matchingBrace(src, open);
    const params = splitTopLevel(m[3])
      .map((p) => p.trim())
      .filter((p) => p.length > 0)
      .map((p) => {
        const mm = /([A-Za-z_$][\w$]*)\s*$/.exec(p);
        const typePart = mm ? p.slice(0, mm.index).trim() : p;
        return { name: mm ? mm[1] : p, type: simpleName(typePart.replace(/\bfinal\b/g, '')) };
      });
    methods.push({
      name,
      params,
      open,
      close,
      bodyStart: open,
      bodyEnd: close,
      headerStart: m.index
    });
  }
  return methods;
}

/** 解析本文件的字段（类体直属层，含初始化表达式文本）。 */
function parseFields(src, depth, pdepth) {
  const fields = new Map();
  const re =
    /(?:^|[\s;{}])((?:(?:private|protected|public|static|final|volatile|transient)\s+)*)([A-Za-z_$][\w$.]*(?:\s*<[^;{}()=]*>)?(?:\[\])?)\s+([A-Za-z_$][\w$]*)\s*(=|;)/g;
  for (const m of src.matchAll(re)) {
    if (/\bstatic\b/.test(m[1])) continue;
    const pos = m.index;
    const d = depth[pos];
    if (d !== 1) continue; // 类体直属层
    if (pdepth[pos] !== 0) continue;
    const type = simpleName(m[2]);
    if (['return', 'new', 'throw', 'if', 'for', 'while', 'else', 'case'].includes(type)) continue;
    const eq = m[4] === '=';
    let rhs = '';
    if (eq) {
      const start = pos + m[0].length;
      const end = declRhsEnd(src, start);
      rhs = src.slice(start, end);
    }
    fields.set(m[3], { name: m[3], type, rhs, pos });
  }
  return fields;
}

// ── 来源分类（变量级追踪） ──────────────────────────────────────────────────

const COLLECTION_METHODS = new Set([
  'stream',
  'filter',
  'map',
  'flatMap',
  'sorted',
  'distinct',
  'limit',
  'skip',
  'peek',
  'collect',
  'toList',
  'values',
  'keySet',
  'entrySet',
  'iterator',
  'stream',
  'toArray',
  'findFirst',
  'findAny',
  'of',
  'copyOf',
  'asList',
  'subList',
  'reversed',
  'unmodifiableList'
]);
const OPTIONAL_METHODS = new Set(['get', 'orElse', 'orElseGet', 'orElseThrow', 'orElseGet']);

/** 去掉整体包裹的圆括号。 */
function stripOuterParens(t) {
  let s = t.trim();
  for (;;) {
    if (!s.startsWith('(') || !s.endsWith(')')) return s;
    let d = 0;
    let ok = true;
    for (let i = 0; i < s.length; i++) {
      if (s[i] === '(') d++;
      else if (s[i] === ')') {
        d--;
        if (d === 0 && i < s.length - 1) {
          ok = false;
          break;
        }
      }
    }
    if (!ok) return s;
    s = s.slice(1, -1).trim();
  }
}

/** 顶层 `.` 切链：`a.b(x).c()` → ['a', 'b(x)', 'c()']。 */
function splitChain(t) {
  const parts = [];
  let d = 0;
  let cur = '';
  for (let i = 0; i < t.length; i++) {
    const c = t[i];
    if (c === '(' || c === '[' || c === '{') d++;
    else if (c === ')' || c === ']' || c === '}') d = Math.max(0, d - 1);
    if (c === '.' && d === 0) {
      parts.push(cur);
      cur = '';
    } else cur += c;
  }
  parts.push(cur);
  return parts.map((s) => s.trim());
}

/** 顶层三元：返回 `?` 的下标或 -1（只看深度 0）。 */
function topLevelQuestion(t) {
  let d = 0;
  for (let i = 0; i < t.length; i++) {
    const c = t[i];
    if (c === '(' || c === '[' || c === '{') d++;
    else if (c === ')' || c === ']' || c === '}') d = Math.max(0, d - 1);
    else if (c === '?' && d === 0) {
      if (t[i + 1] === '?' || t[i + 1] === '.' || t[i - 1] === '?') continue;
      if (/^\s*(?:>|,|extends\b|super\b)/.test(t.slice(i + 1))) continue;
      return i;
    }
  }
  return -1;
}

function matchTernaryColon(t, q) {
  let d = 0;
  let pending = 0;
  for (let i = q + 1; i < t.length; i++) {
    const c = t[i];
    if (c === '(' || c === '[' || c === '{') d++;
    else if (c === ')' || c === ']' || c === '}') d = Math.max(0, d - 1);
    else if (c === '?' && d === 0) {
      if (t[i + 1] === '?' || t[i + 1] === '.' || t[i - 1] === '?') continue;
      if (/^\s*(?:>|,|extends\b|super\b)/.test(t.slice(i + 1))) continue;
      pending++;
    } else if (c === ':' && d === 0) {
      if (pending === 0) return i;
      pending--;
    }
  }
  return -1;
}

/**
 * 表达式来源分类。
 * 返回 { source: 'patch' | 'safe' | 'list' | 'unknown', cls, elems, viaNew, viaBuilder, viaHelper, viaCall }
 */
function classifyExpr(ctx, rawText, pos, hintCls, guard = new Set()) {
  let t = stripOuterParens(String(rawText || '').trim());
  if (!t) return { source: 'unknown', cls: hintCls };
  // `null` 字面量：不是实体 patch（三元/可空赋值里的 null 分支属 benign）
  if (t === 'null') return { source: 'safe', cls: hintCls };

  // 顶层三元（复合三元：逐分支判；任一分支持 patch ⇒ patch，全 safe ⇒ safe）
  const q = topLevelQuestion(t);
  if (q >= 0) {
    const colon = matchTernaryColon(t, q);
    if (colon > q) {
      const a = classifyExpr(ctx, t.slice(q + 1, colon), pos, hintCls, guard);
      const b = classifyExpr(ctx, t.slice(colon + 1), pos, hintCls, guard);
      if (a.source === 'patch' || b.source === 'patch') {
        return { source: 'patch', cls: a.cls || b.cls || hintCls, viaNew: a.viaNew || b.viaNew };
      }
      if (a.source === 'safe' && b.source === 'safe')
        return { source: 'safe', cls: a.cls || hintCls };
      if (a.source === 'list' && b.source === 'list') {
        const elems = [...(a.elems || []), ...(b.elems || [])];
        return { source: 'list', elems, cls: hintCls };
      }
      return { source: 'unknown', cls: hintCls };
    }
  }

  // 强转：`(int) x` / `(MoneyBill) x`
  const cast = /^\(\s*([A-Za-z_$][\w$.]*(?:\s*<[^()]*>)?)\s*\)\s*(\S[\s\S]*)$/.exec(t);
  if (cast && !/[=!<>&|+*/%?:-]/.test(cast[1])) {
    const inner = classifyExpr(ctx, cast[2], pos, simpleName(cast[1]), guard);
    return { ...inner, cls: inner.cls || simpleName(cast[1]) };
  }

  // Objects.requireNonNull(x[, msg])
  let m = /^(?:[a-z][\w$]*\s*\.\s*)*Objects\s*\.\s*requireNonNull\s*\(/.exec(t);
  if (m) {
    const open = t.indexOf('(');
    const close = matchingParen(t, open);
    const args = splitTopLevel(t.slice(open + 1, close));
    return classifyExpr(ctx, args[0] || '', pos, hintCls, guard);
  }

  // 容器 new（`new ArrayList<>()` / `new LinkedHashMap<>()`）不是实体 patch，先判
  m =
    /^new\s+(?:[a-z][\w$]*\s*\.\s*)*(?:ArrayList|LinkedList|HashSet|LinkedHashSet|TreeSet|HashMap|LinkedHashMap|ConcurrentHashMap|CopyOnWriteArrayList)\s*(?:<[^;(){}]*>)?\s*\(/.exec(
      t
    );
  if (m) {
    const open = t.indexOf('(');
    const close = matchingParen(t, open);
    const inner = t.slice(open + 1, close).trim();
    if (!inner) return { source: 'list', elems: [], cls: hintCls };
    const c = classifyExpr(ctx, inner, pos, hintCls, guard);
    if (c.source === 'list') {
      // E：`new ArrayList<>(map.values())` 等——必须把内层的 elems/elemExprs 带上来（旧实现丢元素 ⇒ 假绿）
      return { source: 'list', elems: c.elems, elemExprs: c.elemExprs, cls: hintCls };
    }
    if (c.source === 'safe') return { source: 'safe', cls: hintCls };
    return { source: 'unknown', cls: hintCls };
  }
  // new X(...) / new pkg.X(...)
  m = /^new\s+([A-Za-z_$][\w$.]*)\s*(?:<[^;(){}]*>)?\s*\(/.exec(t);
  if (m) {
    return { source: 'patch', cls: simpleName(m[1]), viaNew: true };
  }
  // new X[] { ... }
  m = /^new\s+([A-Za-z_$][\w$.]*)\s*\[\s*\]\s*\{/.exec(t);
  if (m) {
    const open = t.indexOf('{');
    const close = matchingBrace(t, open);
    const elems = splitTopLevel(t.slice(open + 1, close))
      .map((e) => classifyExpr(ctx, e, pos, simpleName(m[1]), guard))
      .map((c) => c.source);
    return { source: 'list', elems, cls: simpleName(m[1]) };
  }
  // 数组字面量 { new X(), ... }（声明 RHS 内）
  if (t.startsWith('{') && t.endsWith('}')) {
    const elems = splitTopLevel(t.slice(1, -1))
      .map((e) => classifyExpr(ctx, e, pos, hintCls, guard))
      .map((c) => c.source);
    return { source: 'list', elems, cls: hintCls };
  }
  // X.builder()...
  m = /^([A-Za-z_$][\w$.]*)\s*\.\s*builder\s*\(\s*\)/.exec(t);
  if (m) return { source: 'patch', cls: simpleName(m[1]), viaBuilder: true };

  // 集合字面量：List.of / Arrays.asList / List.copyOf / Set.of / Collections.singletonList
  m =
    /^(?:[a-z][\w$]*\s*\.\s*)*(List|Set|Arrays|Collections)\s*\.\s*(of|asList|singletonList|singleton|copyOf)\s*\(/.exec(
      t
    );
  if (m) {
    const open = t.indexOf('(');
    const close = matchingParen(t, open);
    const inner = t.slice(open + 1, close);
    if (m[2] === 'copyOf' || m[2] === 'singletonList' || m[2] === 'singleton') {
      const arg = splitTopLevel(inner)[0] || '';
      const c = classifyExpr(ctx, arg, pos, hintCls, guard);
      if (c.source === 'list') return c;
      if (c.source === 'safe') return { source: 'safe', cls: hintCls };
      if (c.source === 'patch') return { source: 'patch', cls: c.cls, viaNew: c.viaNew };
      return { source: 'unknown', cls: hintCls };
    }
    const parts = splitTopLevel(inner).map((e) => e.trim());
    const cs = parts.map((e) => classifyExpr(ctx, e, pos, hintCls, guard));
    return {
      source: 'list',
      elems: cs.map((c) => c.source),
      elemExprs: parts.map((e, i) => ({ expr: e, cls: cs[i].cls })),
      cls: hintCls
    };
  }
  // new ArrayList<>() / new ArrayList<>(x) / new HashSet<>(x)
  m =
    /^new\s+(?:[a-z][\w$]*\s*\.\s*)*(?:ArrayList|LinkedList|HashSet|LinkedHashSet|TreeSet|HashMap|LinkedHashMap|ConcurrentHashMap)\s*(?:<[^;(){}]*>)?\s*\(/.exec(
      t
    );
  if (m) {
    const open = t.indexOf('(');
    const close = matchingParen(t, open);
    const inner = t.slice(open + 1, close).trim();
    if (!inner) return { source: 'list', elems: [], cls: hintCls };
    const c = classifyExpr(ctx, inner, pos, hintCls, guard);
    if (c.source === 'list') return { source: 'list', elems: c.elems, cls: hintCls };
    if (c.source === 'safe') return { source: 'safe', cls: hintCls };
    return { source: 'unknown', cls: hintCls };
  }

  // 数组下标 `arr[0]`：按数组变量元素来源判
  m = /^([A-Za-z_$][\w$]*)\s*\[/.exec(t);
  if (m) {
    const arrRec = resolveVar(ctx, m[1], pos);
    if (arrRec) {
      if (arrRec.source === 'list') {
        if ((arrRec.elems || []).includes('patch'))
          return { source: 'patch', cls: arrRec.cls || hintCls };
        if ((arrRec.elems || []).length > 0 && (arrRec.elems || []).every((e) => e === 'safe')) {
          return { source: 'safe', cls: arrRec.cls || hintCls };
        }
        return { source: 'unknown', cls: arrRec.cls || hintCls };
      }
      if (arrRec.source === 'safe') return { source: 'safe', cls: arrRec.cls || hintCls };
    }
    return { source: 'unknown', cls: hintCls };
  }

  // 链式
  const parts = splitChain(t);
  const base = parts[0].trim();
  const methods = parts.slice(1);
  let chainMethods = methods;

  let rec = { source: 'unknown', cls: hintCls };
  let bindingRec = null; // 链首变量的原始绑定（containerElemExprs 需要 name/pos/block）

  if (/^[A-Za-z_$][\w$]*$/.test(base) && base !== 'this') {
    if (receiverIsRepository(ctx, base, pos)) {
      rec = { source: 'safe', cls: hintCls, viaRepo: base };
    } else if (
      ctx.isMapperInterface &&
      /^(?:select|find|get|list|query|load|count|exists|insert|update|delete|save)/.test(base) &&
      methods.length === 0
    ) {
      // mapper 接口 default 方法里的裸调用（隐式 this 是仓储）
      rec = { source: 'safe', cls: hintCls, viaRepo: base };
    } else {
      const b = resolveVar(ctx, base, pos);
      if (b) {
        bindingRec = b;
        rec = {
          source: b.source,
          cls: b.cls || hintCls,
          elems: b.elems,
          elemExprs: b.elemExprs,
          viaNew: b.viaNew,
          viaBuilder: b.viaBuilder
        };
      } else if (ctx.fields.has(base)) {
        rec = classifyField(ctx, base, pos, hintCls, guard);
      } else {
        rec = { source: 'unknown', cls: hintCls };
      }
    }
  } else if (/^this\s*\.\s*([A-Za-z_$][\w$]*)$/.test(base)) {
    const fname = /^this\s*\.\s*([A-Za-z_$][\w$]*)$/.exec(base)[1];
    rec = ctx.fields.has(fname)
      ? classifyField(ctx, fname, pos, hintCls, guard)
      : { source: 'unknown', cls: hintCls };
  } else if (/^[A-Za-z_$][\w$]*\s*\(/.test(base)) {
    const name = base.slice(0, base.indexOf('(')).trim();
    const hp = helperProvenance(ctx, name, guard);
    rec = {
      source: hp ? hp.source : 'unknown',
      cls: hintCls || (hp ? hp.cls : null) || null,
      viaCall: name
    };
  } else if (/^this$/.test(base)) {
    // `this.field`：splitChain 后 base=this、methods[0]=field（字段访问不是「其它方法」）
    const first = methods.length > 0 ? /^([A-Za-z_$][\w$]*)$/.exec(methods[0]) : null;
    if (first && ctx.fields.has(first[1])) {
      rec = classifyField(ctx, first[1], pos, hintCls, guard);
      chainMethods = methods.slice(1);
    } else {
      rec = { source: 'unknown', cls: hintCls };
    }
  } else {
    rec = { source: 'unknown', cls: hintCls };
  }

  for (const seg of chainMethods) {
    const mm = /^([A-Za-z_$][\w$]*)\s*\(?/.exec(seg);
    const mName = mm ? mm[1] : seg;
    const argsText = seg.includes('(') ? seg.slice(seg.indexOf('(') + 1, seg.lastIndexOf(')')) : '';
    // F：仓储接收者上的方法必须「读命名」才算 safe（`billRepository.buildPatch()` 等不算来源）
    if (
      rec.viaRepo &&
      rec.source === 'safe' &&
      !isRepoReadMethod(mName) &&
      !COLLECTION_METHODS.has(mName) &&
      !OPTIONAL_METHODS.has(mName)
    ) {
      rec = { source: 'unknown', cls: rec.cls || hintCls };
      continue;
    }
    if (mName === 'orElse' || mName === 'orElseGet') {
      // orElse(expr)：实参是 patch ⇒ 结果可能是 patch（不得被 base 的 safe 掩盖）；
      // 实参 null/safe ⇒ base 安全即安全；否则 unknown。
      // F（第五轮）：`orElseGet(() -> new MoneyBill())` / `orElseGet(() -> { return new …; })` ——
      // lambda 体必须拆出来分类，否则被 base 的 safe 掩盖（旧实现实参整段 lambda 分类不出 ⇒ unknown
      // 落进 base safe 分支 ⇒ 假绿）。
      const rawArg = argsText ? argsText.trim() : '';
      let argExprText = rawArg;
      const arrowIdx = rawArg.indexOf('->');
      if (arrowIdx >= 0) {
        let bodyText = rawArg.slice(arrowIdx + 2).trim();
        if (bodyText.startsWith('{')) {
          const mRet = /\breturn\b([\s\S]*?);/.exec(bodyText);
          bodyText = mRet ? mRet[1].trim() : '';
        }
        argExprText = bodyText;
        if (argExprText.startsWith('(') && argExprText.endsWith(')')) {
          argExprText = stripOuterParens(argExprText);
        }
      }
      const argC = argExprText
        ? classifyExpr(ctx, argExprText, pos, hintCls, guard)
        : { source: 'unknown' };
      if (argC.source === 'patch' || rec.source === 'patch') {
        rec = {
          source: 'patch',
          cls: rec.cls || argC.cls || hintCls,
          viaNew: rec.viaNew || argC.viaNew
        };
      } else if (rec.source === 'safe' || argC.source === 'safe') {
        rec = { source: 'safe', cls: rec.cls || argC.cls || hintCls };
      } else if (rec.source === 'list') {
        // keep list
      } else {
        rec = { source: 'unknown', cls: hintCls };
      }
      continue;
    }
    if (OPTIONAL_METHODS.has(mName) || COLLECTION_METHODS.has(mName)) {
      // 容器变量（`new LinkedHashMap<>()` + put）的 values/stream：按元素来源判
      if (rec.source === 'list' && ['values', 'keySet', 'entrySet', 'stream'].includes(mName)) {
        const ctarget = bindingRec || rec;
        const elems = containerElemSources(ctx, ctarget);
        const elemExprs = containerElemExprs(ctx, ctarget).map((e) => ({
          expr: e.expr,
          cls: e.cls
        }));
        if (elems.length > 0 && elems.every((e) => e === 'safe')) {
          rec = { source: 'safe', cls: rec.cls };
        } else if (elems.length > 0) {
          // 保留元素表达式（含 patch 元素时才能判红）；旧实现只认「全 safe」，其余丢元素 ⇒ 假绿
          rec = {
            source: 'list',
            cls: rec.cls,
            elems: elems.length > 0 ? elems : rec.elems,
            elemExprs: elemExprs.length > 0 ? elemExprs : rec.elemExprs
          };
        }
      }
      continue; // 保留 base 来源
    }
    // record 访问器：`plan.existing()` —— 按 record 各构造点该组件的实参来源判
    if (/^[A-Za-z_$][\w$]*$/.test(mName) && !argsText.trim() && rec.cls) {
      const rr = recordAccessorSource(ctx, rec, mName, guard);
      if (rr) {
        rec = rr;
        continue;
      }
    }
    // 其它方法：若 base 是仓储/mapper（safe）则结果安全；若 base 是 patch 则仍是 patch（同一实体）
    if (rec.source === 'safe' || rec.source === 'patch' || rec.source === 'list') continue;
    rec = { source: rec.source, cls: rec.cls || hintCls };
  }
  return rec;
}

/**
 * record 访问器来源：`plan.existing()`。按本文件里该 record 的**全部构造点**（`new Rec(...)`）
 * 对应组件实参的来源合并：任一 patch ⇒ patch；全部 safe ⇒ safe；否则 unknown。
 * 若构造点在 record 的静态工厂里（返回 `new Rec(...)` 的方法），沿工厂调用点（`Rec.factory(`）解析。
 */
function recordAccessorSource(ctx, baseRec, accessor, guard = new Set()) {
  if (!baseRec || !baseRec.cls) return null;
  const gkey = `rec:${baseRec.cls}.${accessor}`;
  if (guard.has(gkey)) return null;
  const g2 = new Set(guard);
  g2.add(gkey);
  const rt = ctx.records && ctx.records.get(baseRec.cls);
  if (!rt) return null;
  const idx = rt.components.findIndex((c) => c.name === accessor);
  if (idx < 0) return null;
  const src = ctx.src;
  const compType = rt.components[idx].type;
  const results = [];
  const re = new RegExp(`\\bnew\\s+${rt.name}\\s*\\(`, 'g');
  for (const m of src.matchAll(re)) {
    const open = m.index + m[0].length - 1;
    const close = matchingParen(src, open);
    const args = splitTopLevel(src.slice(open + 1, close));
    const owner = findOwnerMethod(ctx, m.index);
    if (owner && owner.name !== rt.name) {
      // 静态工厂：解析工厂的调用点
      const paramName = (args[idx] || '').trim();
      const pIdx = owner.params.findIndex((p) => p.name === paramName);
      if (pIdx >= 0) {
        const cre = new RegExp(`\\b${rt.name}\\s*\\.\\s*${owner.name}\\s*\\(`, 'g');
        for (const cm of src.matchAll(cre)) {
          const cOpen = cm.index + cm[0].length - 1;
          const cClose = matchingParen(src, cOpen);
          const cArgs = splitTopLevel(src.slice(cOpen + 1, cClose));
          const arg = (cArgs[pIdx] || '').trim();
          if (!arg) continue;
          results.push(classifyExpr(ctx, arg, cm.index, null, g2).source);
        }
        continue;
      }
    }
    results.push(classifyExpr(ctx, args[idx] || '', m.index, null, g2).source);
  }
  if (results.length === 0) return null;
  if (results.includes('patch')) return { source: 'patch', cls: compType };
  if (results.every((r) => r === 'safe')) return { source: 'safe', cls: compType };
  return { source: 'unknown', cls: compType };
}

/** 字段来源：类体字段初始化表达式 / 字段赋值（保守：只看初始化）。 */
function classifyField(ctx, name, pos, hintCls, guard) {
  const f = ctx.fields.get(name);
  if (!f) return { source: 'unknown', cls: hintCls };
  if (guard.has(`field:${name}`)) return { source: 'unknown', cls: f.type };
  const g = new Set(guard);
  g.add(`field:${name}`);
  // 字段初始化 + 字段赋值（`this.f = …` / `f = …`）保守合并：任一 patch ⇒ patch；全 safe ⇒ safe；
  // 否则 unknown。修 D：`this.patch = new MoneyBill();` 旧实现完全不跟踪（无初始化时恒 unknown）。
  const rhss = [];
  if (f.rhs && f.rhs.trim()) rhss.push({ rhs: f.rhs, pos: f.pos });
  for (const a of (ctx.fieldAssigns && ctx.fieldAssigns.get(name)) || []) {
    if (a.rhs && a.rhs.trim()) rhss.push({ rhs: a.rhs, pos: a.pos });
  }
  if (rhss.length === 0) return { source: 'unknown', cls: f.type };
  let sawSafe = false;
  let sawPatch = null;
  for (const r of rhss) {
    const c = classifyExpr(ctx, r.rhs, r.pos, f.type, g);
    if (c.source === 'patch') {
      sawPatch = { ...c, cls: c.cls || f.type };
      break;
    }
    if (c.source === 'safe') sawSafe = true;
    else if (
      c.source === 'list' &&
      (c.elems || []).every((e) => e === 'safe') &&
      (c.elems || []).length > 0
    ) {
      sawSafe = true;
    }
  }
  if (sawPatch) return sawPatch;
  if (sawSafe) return { source: 'safe', cls: f.type };
  return { source: 'unknown', cls: f.type };
}

/**
 * 同文件 helper 方法的返回值来源（重载：任一返回 patch ⇒ patch；全部 safe ⇒ safe；否则 unknown）。
 * 只看 `return` 表达式本身（无关的仓储读不洗白）。
 */
function helperProvenance(ctx, name, guard = new Set()) {
  const defs = ctx.methods.filter((mm) => mm.name === name);
  if (defs.length === 0) return null;
  if (guard.has(`helper:${name}`)) return { source: 'unknown', cls: null };
  const g = new Set(guard);
  g.add(`helper:${name}`);
  let anySafe = false;
  let allSafe = true;
  for (const def of defs) {
    const res = methodReturnProvenance(ctx, def, g);
    if (res.source === 'patch') return res;
    if (res.source === 'safe') anySafe = true;
    else allSafe = false;
  }
  if (anySafe && allSafe) return { source: 'safe', cls: null };
  return { source: 'unknown', cls: null };
}

function methodReturnProvenance(ctx, def, guard) {
  const body = ctx.src.slice(def.open, def.close + 1);
  // 找 return 语句（同层）
  const rets = [];
  const re = /\breturn\b/g;
  let m;
  while ((m = re.exec(body))) {
    let i = m.index + m[0].length;
    let d = 0;
    let j = i;
    for (; j < body.length; j++) {
      const c = body[j];
      if (c === '(' || c === '[' || c === '{') d++;
      else if (c === ')' || c === ']' || c === '}') d = Math.max(0, d - 1);
      else if (c === ';' && d === 0) break;
    }
    rets.push({ expr: body.slice(i, j), pos: def.open + i });
  }
  // 跳过 lambda 体内部的 return（那些是 lambda 的返回，不是本方法的）
  const lambdaRanges = ctx.lambdaRanges || [];
  const ownRets = rets.filter(
    (r) => !lambdaRanges.some((lr) => r.pos >= lr.start && r.pos < lr.end)
  );
  const finalRets = ownRets.length > 0 ? ownRets : rets;
  if (finalRets.length === 0) return { source: 'unknown', cls: null };
  let sawSafe = false;
  for (const r of finalRets) {
    const expr = r.expr.trim();
    if (!expr || expr === 'null') continue;
    const c = classifyExpr(ctx, expr, r.pos, null, guard);
    if (c.source === 'patch') return { source: 'patch', cls: c.cls || null };
    if (c.source === 'safe') sawSafe = true;
    else if (c.source === 'list' && (c.elems || []).every((e) => e === 'safe')) sawSafe = true;
    else return { source: 'unknown', cls: null };
  }
  return { source: sawSafe ? 'safe' : 'unknown', cls: null };
}

// ── 文件分析 ────────────────────────────────────────────────────────────────

/** 解析本文件的 record 类型与组件（record 访问器来源解析用）。 */
function parseRecordTypes(src) {
  const map = new Map();
  const re = /\brecord\s+([A-Za-z_$][\w$]*)\s*(?:<[^>]*>)?\s*\(([^()]*)\)/g;
  for (const m of src.matchAll(re)) {
    const comps = splitTopLevel(m[2])
      .map((p) => p.trim())
      .filter((p) => p.length > 0)
      .map((p) => {
        const mm = /([A-Za-z_$][\w$]*)\s*$/.exec(p);
        const typePart = mm ? p.slice(0, mm.index).trim() : p;
        return { name: mm ? mm[1] : p, type: simpleName(typePart.replace(/\bfinal\b/g, '')) };
      });
    map.set(m[1], { name: m[1], components: comps, pos: m.index });
  }
  return map;
}

function makeCtx(rel, src) {
  const depth = depthArray(src);
  const pdepth = new Int32Array(src.length + 1);
  {
    let p = 0;
    for (let i = 0; i < src.length; i++) {
      pdepth[i] = p;
      if (src[i] === '(') p++;
      else if (src[i] === ')') p = Math.max(0, p - 1);
    }
    pdepth[src.length] = p;
  }
  const methods = parseMethods(src);
  const fields = parseFields(src, depth, pdepth);
  const isMapperInterface =
    /(?:^|\s)interface\s+[A-Za-z_$][\w$]*[^{]*\b(?:extends\s+[\w$.,\s]*Mapper|BaseMapper)/.test(
      src
    ) || /\binterface\s+[A-Za-z_$]*Mapper\b/.test(src);
  return {
    rel,
    src,
    depth,
    pdepth,
    scope: scopeIndex(src),
    regions: guardRegions(src),
    methods,
    fields,
    isMapperInterface,
    records: parseRecordTypes(src),
    lambdaRanges: [],
    bindings: new Map(), // name -> [rec]
    lineOf: lineLocator(src)
  };
}

/** 词法上在 pos 生效的非 assign 绑定（decl / foreach / lambda / instanceof）。 */
function lexicalBaseAt(ctx, name, pos) {
  const arr = ctx.bindings.get(name);
  if (!arr) return null;
  for (let i = arr.length - 1; i >= 0; i--) {
    const r = arr[i];
    if (r.kind === 'assign') continue;
    if (r.pos > pos) continue;
    if (r.end != null && pos >= r.end) continue;
    if (!inScope(ctx.scope, r, pos)) continue;
    return r;
  }
  return null;
}

/**
 * pos 之前、同一方法内、作用于同一词法绑定的重赋值列表（按时间顺序）。
 * 内层同名遮蔽块里的重赋值若属于另一个 decl（shadow !== base）则跳过，不得污染外层。
 */
function assignBindingsAt(ctx, name, pos, base) {
  const arr = ctx.bindings.get(name);
  if (!arr) return [];
  const owner = findOwnerMethod(ctx, pos);
  const out = [];
  for (const r of arr) {
    if (r.kind !== 'assign') continue;
    if (r.pos > pos) continue;
    if (r.end != null && pos >= r.end) continue;
    const ro = findOwnerMethod(ctx, r.pos);
    if (owner && ro && owner.open !== ro.open) continue;
    if (!owner && ro) continue;
    const shadow = lexicalBaseAt(ctx, name, r.pos);
    if (shadow && shadow !== base) continue;
    out.push(r);
  }
  out.sort((a, b) => a.pos - b.pos);
  return out;
}

function joinStateSources(a, b) {
  if (a.source === 'patch' || b.source === 'patch') {
    return {
      source: 'patch',
      cls: a.source === 'patch' ? a.cls || b.cls : b.cls || a.cls,
      viaNew: Boolean(a.viaNew || b.viaNew),
      persistedAt: null
    };
  }
  if (a.source === 'safe' && b.source === 'safe') {
    return { source: 'safe', cls: a.cls || b.cls, persistedAt: null };
  }
  if (a.source === 'list' && b.source === 'list') {
    return {
      source: 'list',
      elems: [...(a.elems || []), ...(b.elems || [])],
      cls: a.cls || b.cls,
      persistedAt: null
    };
  }
  return { source: 'unknown', cls: a.cls || b.cls, persistedAt: null };
}

function resolveVar(ctx, name, pos) {
  const base = lexicalBaseAt(ctx, name, pos);
  const assigns = assignBindingsAt(ctx, name, pos, base);
  if (!base && assigns.length === 0) return null;
  const viewOf = (rec) => {
    const s = ensureSource(ctx, rec);
    return {
      source: s.source,
      cls: s.cls,
      elems: s.elems,
      elemExprs: s.elemExprs,
      viaNew: s.viaNew,
      viaBuilder: s.viaBuilder,
      viaCall: s.viaCall,
      persistedAt: s.persistedAt,
      persistedAts: s.persistedAts,
      _rec: s
    };
  };
  let state = base ? viewOf(base) : null;
  let singleRec = base || null;
  let merged = false;
  for (const a of assigns) {
    const av = viewOf(a);
    if (!state) {
      if (dominatedBy(ctx.regions, a.pos, pos)) {
        state = av;
        singleRec = a;
        merged = false;
      } else {
        state = joinStateSources({ source: 'unknown', cls: av.cls, persistedAt: null }, av);
        singleRec = null;
        merged = true;
      }
      continue;
    }
    if (dominatedBy(ctx.regions, a.pos, pos)) {
      state = av;
      singleRec = a;
      merged = false;
    } else {
      state = joinStateSources(state, av);
      singleRec = null;
      merged = true;
    }
  }
  if (!merged && singleRec) return ensureSource(ctx, singleRec);
  return {
    name,
    kind: 'view',
    cls: state.cls || (base ? base.cls : null),
    block: base ? base.block : ctx.scope.blockOf[pos],
    pos,
    source: state.source,
    elems: state.elems,
    elemExprs: state.elemExprs,
    viaNew: state.viaNew,
    viaBuilder: state.viaBuilder,
    viaCall: state.viaCall,
    persistedAt: state.persistedAt ?? null
  };
}

/** persist 事件应记到哪个绑定上（顺序取当前生效的最晚绑定；条件重赋值不改写外层 decl）。 */
function bindingForPersist(ctx, name, pos) {
  const base = lexicalBaseAt(ctx, name, pos);
  const assigns = assignBindingsAt(ctx, name, pos, base);
  for (let i = assigns.length - 1; i >= 0; i--) {
    const a = assigns[i];
    if (dominatedBy(ctx.regions, a.pos, pos)) return a;
  }
  if (base) return base;
  return assigns.length > 0 ? assigns[assigns.length - 1] : null;
}

/** 惰性解析绑定来源（带循环保护）；解析结果缓存在 rec 上。 */
function ensureSource(ctx, rec) {
  if (rec.source !== undefined) return rec;
  if (rec._resolving) return rec;
  rec._resolving = true;
  rec.source = 'unknown';
  try {
    if (rec.kind === 'decl' || rec.kind === 'assign') {
      const prev = rec.kind === 'assign' ? findPrevBinding(ctx, rec.name, rec.pos) : null;
      const hint = rec.cls || (prev ? prev.cls : null);
      const info = classifyExpr(ctx, rec.rhs || '', rec.pos, hint);
      rec.cls = rec.cls || info.cls || null;
      rec.source = info.source;
      rec.elems = info.elems;
      rec.elemExprs = info.elemExprs;
      rec.viaNew = info.viaNew;
      rec.viaBuilder = info.viaBuilder;
      rec.viaHelper = info.viaHelper;
      rec.viaCall = info.viaCall;
    } else if (rec.kind === 'foreach') {
      const info = classifyIterable(ctx, rec.rhs || '', rec.pos);
      rec.source = info.source;
      rec.elems = info.elems;
    } else if (rec.kind === 'lambda') {
      const info = classifyLambdaParamSource(ctx, rec.lambdaEv);
      rec.source = info.source;
      rec.elems = info.elems;
      rec.cls = info.cls || null;
    } else if (rec.kind === 'instanceof') {
      rec.source = 'unknown';
    }
  } finally {
    rec._resolving = false;
  }
  return rec;
}

/** 同名的前一个绑定（不含自身）。 */
function findPrevBinding(ctx, name, pos) {
  const arr = ctx.bindings.get(name);
  if (!arr) return null;
  for (let i = arr.length - 1; i >= 0; i--) {
    const r = arr[i];
    if (r.pos >= pos) continue;
    if (r.end != null && pos >= r.end) continue;
    if (!inScope(ctx.scope, r, pos)) continue;
    return r;
  }
  return null;
}

function pushBinding(ctx, name, rec) {
  const arr = ctx.bindings.get(name);
  if (arr) arr.push(rec);
  else ctx.bindings.set(name, [rec]);
}

/** 事件：声明 / 重赋值 / for-each / lambda 形参 / instanceof 模式变量。 */
function collectBindingEvents(ctx) {
  const src = ctx.src;
  const events = [];
  const declEqPositions = new Set();

  // 1) 声明 `Type name = rhs`（含 FQCN / 泛型 / 数组）；以及 `Type name;`
  const declRe =
    /\b(var|(?:[a-z][\w$]*\.)*[A-Z][\w$]*(?:\s*<[^;{}()=]*>)?(?:\[\])?)\s+([A-Za-z_$][\w$]*)\s*(=(?!=)|;)/g;
  for (const m of src.matchAll(declRe)) {
    const pos = m.index;
    const name = m[2];
    const typeRaw = m[1];
    const cls = typeRaw === 'var' ? null : simpleName(typeRaw);
    if (cls && ['return', 'new', 'throw', 'else', 'case'].includes(cls)) continue;
    // 类体直属层的字段声明不是方法内绑定（由 fields 表维护）——否则字段会被当作「方法 decl」，
    // 兄弟方法的 persist 记到同一个 binding 上，跨方法洗白（C：兄弟方法同名 insert 污染另一方法）
    if (ctx.depth[pos] === 1 && ctx.pdepth[pos] === 0) continue;
    const eqPos = pos + m[0].length - (m[3] === ';' ? 1 : 1);
    let rhs = '';
    let end = pos + m[0].length;
    if (m[3] === '=') {
      declEqPositions.add(eqPos);
      const start = pos + m[0].length;
      end = declRhsEnd(src, start);
      rhs = src.slice(start, end);
    }
    events.push({ kind: 'decl', pos, name, cls, rhs, eqPos, typeRaw });
    // 多声明符：`Type a = x, b = y;`
    if (m[3] === '=' && src[end] === ',') {
      let cursor = end;
      // 找声明语句结束
      let stmtEnd = src.indexOf(';', end);
      if (stmtEnd < 0) stmtEnd = end;
      const rest = src.slice(end + 1, stmtEnd);
      let pieceOffset = end + 1;
      for (const piece of splitTopLevel(rest)) {
        const pm = /^(\s*)([A-Za-z_$][\w$]*)\s*=\s*([\s\S]+)$/.exec(piece);
        if (pm) {
          const namePos = pieceOffset + pm[1].length;
          const pieceEq = piece.indexOf('=');
          const pEqPos = pieceOffset + pieceEq;
          declEqPositions.add(pEqPos);
          events.push({
            kind: 'decl',
            pos: namePos,
            name: pm[2],
            cls,
            rhs: pm[3],
            eqPos: pEqPos,
            typeRaw
          });
        }
        pieceOffset += piece.length + 1;
        cursor += piece.length + 1;
      }
      void cursor;
    }
  }

  // 2) 重赋值 `name = rhs`（非声明）
  for (const m of src.matchAll(/(?<![\w$.])([A-Za-z_$][\w$]*)\s*=(?!=)/g)) {
    // 类体直属层的 `field = ...` 是字段初始化（不是方法内重赋值）——跳过（走 fields 表）
    if (ctx.depth[m.index] === 1 && ctx.pdepth[m.index] === 0) continue;
    const eqPos = m.index + m[0].length - 1;
    // 声明语句里的 `=`: `Type name = ...` / 多声明符 `b = ...` 已经把该名字登记为 decl 绑定，
    // 不得再生成一个 cls=null 的 assign 绑定（否则同名绑定覆盖 decl 类型，如 `Cache billRepository`
    // 会被当成「类型未知的名字仓储接收者」而洗白 persist —— C：persist receiver 只按名后缀判）。
    if (declEqPositions.has(eqPos)) continue;
    const start = eqPos + 1;
    const end = declRhsEnd(src, start);
    // 重赋值作用域：落到「所在方法体块」；是否支配 update 由 resolveVar 按 guard 区间合并判定
    const owner = findOwnerMethod(ctx, m.index);
    events.push({
      kind: 'assign',
      pos: m.index,
      name: m[1],
      eqPos,
      rhs: src.slice(start, end),
      scopeBlock: owner ? owner.open : ctx.scope.blockOf[m.index]
    });
  }

  // 2b) 字段赋值 `this.f = rhs` / `f = rhs`（f 是类字段）—— 记录到 ctx.fieldAssigns 供 classifyField 用
  if (!ctx.fieldAssigns) ctx.fieldAssigns = new Map();
  for (const m of src.matchAll(
    /(?<![\w$.])(?:this\s*\.\s*)?([A-Za-z_$][\w$]*)\s*(?:\+|-|\*|\/|&|\||\^|<<|>>|>>>)?=(?!=)(?!=)(?!=)/g
  )) {
    const name = m[1];
    if (!/^[a-z_$][\w$]*$/.test(name)) continue;
    if (!ctx.fields.has(name)) continue; // 只记类字段，局部变量重赋值不进 fieldAssigns
    if (ctx.depth[m.index] === 1 && ctx.pdepth[m.index] === 0) continue; // 字段声明本身（有 f.rhs）
    const start = m.index + m[0].length;
    const eqIdx = src.lastIndexOf('=', start);
    if (declEqPositions.has(eqIdx)) continue;
    const end = declRhsEnd(src, start);
    const rhs = src.slice(start, end);
    if (!rhs.trim()) continue;
    const arr = ctx.fieldAssigns.get(name);
    if (arr) arr.push({ pos: m.index, rhs });
    else ctx.fieldAssigns.set(name, [{ pos: m.index, rhs }]);
  }

  // 3) for-each `for (Type v : iterable)`
  for (const m of src.matchAll(
    /\bfor\s*\(\s*(?:final\s+)?(var|(?:[a-z][\w$]*\.)*[A-Z][\w$]*(?:\s*<[^;{}()=]*>)?(?:\[\])?)\s+([A-Za-z_$][\w$]*)\s*:/g
  )) {
    const colon = m.index + m[0].length - 1;
    const openParen = src.indexOf('(', m.index);
    const close = matchingParen(src, openParen);
    events.push({
      kind: 'foreach',
      pos: m.index,
      name: m[2],
      cls: m[1] === 'var' ? null : simpleName(m[1]),
      rhs: src.slice(colon + 1, close)
    });
  }

  // 4) lambda 形参 `(a, b) -> ...` / `a -> ...`
  for (const m of src.matchAll(/(\([^()]*\)|[A-Za-z_$][\w$]*)\s*->/g)) {
    const arrow = m.index + m[0].length - 2;
    const paramText = m[1].trim();
    const names = [];
    if (paramText.startsWith('(')) {
      for (const p of splitTopLevel(paramText.slice(1, -1))) {
        const mm = /([A-Za-z_$][\w$]*)\s*$/.exec(p.trim());
        if (mm) names.push(mm[1]);
      }
    } else {
      names.push(paramText);
    }
    // lambda 体区间
    let i = arrow + 2;
    while (i < src.length && /\s/.test(src[i])) i++;
    let bodyStart = i;
    let bodyEnd;
    if (src[i] === '{') {
      bodyEnd = matchingBrace(src, i) + 1;
    } else {
      let d = 0;
      let j = i;
      for (; j < src.length; j++) {
        const c = src[j];
        if (c === '(' || c === '[' || c === '{') d++;
        else if (c === ')' || c === ']' || c === '}') {
          if (d === 0) break;
          d--;
        } else if ((c === ',' || c === ';') && d === 0) break;
      }
      bodyEnd = j;
    }
    events.push({
      kind: 'lambda',
      pos: m.index,
      names,
      arrow,
      bodyStart,
      bodyEnd
    });
    if (!ctx.lambdaRanges) ctx.lambdaRanges = [];
    ctx.lambdaRanges.push({ start: bodyStart, end: bodyEnd });
  }

  // 5) instanceof 模式变量 `x instanceof Type name`
  for (const m of src.matchAll(
    /\binstanceof\s+(?:[a-z][\w$]*\s*\.\s*)*([A-Z][\w$]*)\s*(?:<[^>]*>)?\s+([a-z_$][\w$]*)\b/g
  )) {
    events.push({
      kind: 'instanceof',
      pos: m.index,
      name: m[2],
      cls: m[1]
    });
  }

  events.sort((a, b) => a.pos - b.pos || rankKind(a.kind) - rankKind(b.kind));
  return events;
}

function rankKind(kind) {
  return { decl: 0, lambda: 1, foreach: 2, instanceof: 3, assign: 4 }[kind] ?? 5;
}

/**
 * 分析单个文件：构建变量绑定 + 收集 update 事件 + 产出违规（形参来源待外部解析的挂 pending）。
 */
function analyzeFile(rel, rawSource, hasPrimitiveField) {
  const { text: src, errors } = maskJavaSource(rawSource);
  if (errors.length > 0) {
    return {
      violations: [
        {
          rule: 'unparseable-source',
          file: rel,
          line: 1,
          detail: `源码掩码失败（${errors.join('; ')}）：无法保证扫描完整，按 fail-closed 判红`
        }
      ],
      ctx: null,
      pending: [],
      callSites: []
    };
  }

  const ctx = makeCtx(rel, src);
  const violations = [];
  const pending = [];
  const callSites = [];

  // ── 1) 绑定事件（全部入表，来源**惰性解析**：helper/回调可能要解析文件后部的声明） ──
  const events = collectBindingEvents(ctx);
  for (const ev of events) {
    if (ev.kind === 'decl') {
      pushBinding(ctx, ev.name, {
        name: ev.name,
        kind: 'decl',
        cls: ev.cls === 'var' ? null : ev.cls,
        block: ctx.scope.blockOf[ev.pos],
        pos: ev.pos,
        eqPos: ev.eqPos,
        rhs: ev.rhs,
        source: undefined,
        persistedAt: null
      });
    } else if (ev.kind === 'assign') {
      pushBinding(ctx, ev.name, {
        name: ev.name,
        kind: 'assign',
        cls: null,
        block: ev.scopeBlock != null ? ev.scopeBlock : ctx.scope.blockOf[ev.pos],
        pos: ev.pos,
        eqPos: ev.eqPos,
        rhs: ev.rhs,
        source: undefined,
        persistedAt: null
      });
    } else if (ev.kind === 'foreach') {
      pushBinding(ctx, ev.name, {
        name: ev.name,
        kind: 'foreach',
        cls: ev.cls || null,
        block: ctx.scope.blockOf[ev.pos],
        pos: ev.pos,
        eqPos: ev.pos,
        rhs: ev.rhs,
        source: undefined,
        persistedAt: null
      });
    } else if (ev.kind === 'lambda') {
      for (const name of ev.names) {
        pushBinding(ctx, name, {
          name,
          kind: 'lambda',
          cls: null,
          block: ctx.scope.blockOf[ev.pos],
          pos: ev.pos,
          eqPos: ev.pos,
          end: ev.bodyEnd,
          lambdaEv: ev,
          source: undefined,
          persistedAt: null
        });
      }
    } else if (ev.kind === 'instanceof') {
      pushBinding(ctx, ev.name, {
        name: ev.name,
        kind: 'instanceof',
        cls: ev.cls,
        block: ctx.scope.blockOf[ev.pos],
        pos: ev.pos,
        eqPos: ev.pos,
        source: 'unknown',
        persistedAt: null
      });
    }
  }
  for (const arr of ctx.bindings.values()) arr.sort((a, b) => a.pos - b.pos);

  // ── 2) persist 事件（接收者必须是仓储/mapper） ──
  const persistEvents = [];
  const persistRe = new RegExp(`\\.\\s*(?:${INSERT_LIKE})\\s*\\(`, 'g');
  for (const m of src.matchAll(persistRe)) {
    const dot = m.index;
    // 接收者
    let j = dot - 1;
    while (j >= 0 && /\s/.test(src[j])) j--;
    let recv = '';
    if (j >= 0 && /[\w$]/.test(src[j])) {
      let k = j;
      while (k >= 0 && /[\w$.]/.test(src[k])) k--;
      recv = src.slice(k + 1, j + 1);
    }
    const recvIsRepo = receiverIsRepository(ctx, recv, dot);
    const recvIsThis = recv === 'this' || recv === '';
    const open = dot + m[0].length - 1;
    const close = matchingParen(src, open);
    const args = splitTopLevel(src.slice(open + 1, close));
    const firstArg = (args[0] || '').trim();
    const nameMatch = /^([A-Za-z_$][\w$]*)$/.exec(firstArg);
    // 仓储接收者，或 mapper 接口内的裸调用（隐式 this 是仓储）
    if (!recvIsRepo && !(ctx.isMapperInterface && recvIsThis)) continue;
    if (!nameMatch) continue;
    persistEvents.push({ pos: dot, name: nameMatch[1], recv });
  }
  if (ctx.isMapperInterface) {
    // mapper 接口 default 方法里的裸 insert/save（隐式 this 是仓储）
    const bareRe = new RegExp(`(?:^|[^\\w$.])(?:${INSERT_LIKE})\\s*\\(`, 'g');
    for (const m of src.matchAll(bareRe)) {
      const open = src.indexOf('(', m.index);
      const close = matchingParen(src, open);
      const args = splitTopLevel(src.slice(open + 1, close));
      const firstArg = (args[0] || '').trim();
      const nameMatch = /^([A-Za-z_$][\w$]*)$/.exec(firstArg);
      if (!nameMatch) continue;
      persistEvents.push({ pos: m.index, name: nameMatch[1], recv: '' });
    }
  }
  persistEvents.sort((a, b) => a.pos - b.pos);
  ctx.persistEvents = persistEvents;

  // 把 persist 记到当前绑定上（持久化时间戳；支配/顺序/重赋值在 update 时判）
  // 同一绑定可能有多次 persist（如条件分支里一次 + 分支外一次），必须全部保留，
  // 否则只留最早（条件分支内）那次会让分支外合法的 update 被判未持久化（假红）。
  for (const pe of persistEvents) {
    const rec = bindingForPersist(ctx, pe.name, pe.pos);
    if (!rec) continue;
    if (!Array.isArray(rec.persistedAts)) rec.persistedAts = [];
    if (!rec.persistedAts.includes(pe.pos)) rec.persistedAts.push(pe.pos);
    if (rec.persistedAt == null || pe.pos < rec.persistedAt) rec.persistedAt = pe.pos;
  }

  // ── 3) update 事件 ──
  const updateEvents = [];
  const updRe = new RegExp(`\\b(${UPDATE_ALL})\\s*\\(`, 'g');
  for (const m of src.matchAll(updRe)) {
    const method = m[1];
    const before = src.slice(0, m.index);
    // 前一个非空白字符：判断是否 `.`（有接收者）或类型实参 `<...>`
    let j = m.index - 1;
    while (j >= 0 && /\s/.test(src[j])) j--;
    let recv = '';
    if (src[j] === '>') {
      // 泛型调用 `.<T>updateById(`：跳过 `<...>`
      let k = j;
      let d = 0;
      for (; k >= 0; k--) {
        if (src[k] === '>') d++;
        else if (src[k] === '<') {
          d--;
          if (d === 0) break;
        }
      }
      j = k - 1;
      while (j >= 0 && /\s/.test(src[j])) j--;
    }
    if (src[j] === '.') {
      let k = j - 1;
      while (k >= 0 && /\s/.test(src[k])) k--;
      let e = k;
      while (k >= 0 && /[\w$.]/.test(src[k])) k--;
      recv = src.slice(k + 1, e + 1);
    } else {
      recv = ''; // 裸调用
    }
    const recvRepo = receiverIsRepository(ctx, recv, m.index);
    const open = m.index + m[0].length - 1;
    const close = matchingParen(src, open);
    const argsText = src.slice(open + 1, close);
    const args = splitTopLevel(argsText);
    const firstArg = (args[0] || '').trim();
    if (!firstArg || firstArg === 'null') continue;
    const isUpdateByIdFamily = new RegExp(`^(?:${UPDATE_BY_ID_FAMILY})$`).test(method);
    if (!isUpdateByIdFamily) {
      // F（第五轮）：`update(patch, wrapper)` 不只有仓储接收者——`billService.update(patch, wrapper)`、
      // `this.update(...)`、裸 `update(...)`（ServiceImpl）同样是 MP 实体更新入口（旧实现只认仓储
      // 接收者 ⇒ 换个接收者就绕过）。非仓储接收者的 `update(...)` 只在 **MP 形态** 时纳入：
      // 两参且第二参是 Wrapper 表达式（排除 jdbcTemplate.update(sql,…) / 控制器同名方法 / 自身重载调用）。
      const repoish = recvRepo || (ctx.isMapperInterface && recv === '');
      if (!repoish && !looksLikeWrapperArg(args[1] || '')) continue;
    }
    // Wrapper 实参（`update(null, wrapper)` / `update(Wrappers.lambdaUpdate()...)`）不是实体 patch
    if (
      /^(?:[a-z][\w$]*\s*\.\s*)*(?:Wrappers|UpdateWrapper|LambdaUpdateWrapper|LambdaQueryWrapper|QueryWrapper)\b/.test(
        firstArg
      )
    )
      continue;
    if (/\bnew\s+(?:Lambda)?(?:Update|Query)Wrapper\s*</.test(firstArg)) continue;
    updateEvents.push({
      pos: m.index,
      method,
      recv,
      firstArg,
      args,
      ownerMethod: findOwnerMethod(ctx, m.index)
    });
  }

  // ── 4) 逐个 update 事件判定 ──
  for (const ev of updateEvents) {
    // 内联 new / builder
    const inlineNew = /^new\s+([A-Za-z_$][\w$.]*)\s*(?:<[^>]*>)?\s*\(/.exec(ev.firstArg);
    const CONTAINER_NEW_TYPES = new Set([
      'ArrayList',
      'LinkedList',
      'HashSet',
      'LinkedHashSet',
      'TreeSet',
      'HashMap',
      'LinkedHashMap',
      'ConcurrentHashMap',
      'CopyOnWriteArrayList'
    ]);
    if (inlineNew && !CONTAINER_NEW_TYPES.has(simpleName(inlineNew[1]))) {
      if (hasPrimitiveField(simpleName(inlineNew[1]))) {
        violations.push({
          rule: 'primitive-entity-patch',
          file: rel,
          line: ctx.lineOf(ev.pos),
          detail: `${ev.method}(new ${simpleName(inlineNew[1])}(), ...) 内联 patch（实体含 primitive 字段，未写列会被 MP 更新为默认 0）；改用 UpdateWrapper 只 set 目标列`
        });
      }
      continue;
    }
    const inlineBuilder = /^([A-Za-z_$][\w$.]*)\s*\.\s*builder\s*\(\s*\)/.exec(ev.firstArg);
    if (inlineBuilder) {
      if (hasPrimitiveField(simpleName(inlineBuilder[1]))) {
        violations.push({
          rule: 'primitive-entity-patch',
          file: rel,
          line: ctx.lineOf(ev.pos),
          detail: `${ev.method}(${simpleName(inlineBuilder[1])}.builder()..., ...) 内联 builder patch（实体含 primitive 字段）；改用 UpdateWrapper 只 set 目标列`
        });
      }
      continue;
    }

    // 集合实参（字面量 / 集合变量）
    const listTargets = expandListArg(ctx, ev.firstArg, ev.pos);
    if (listTargets) {
      for (const t of listTargets) {
        if (t.forcedPatch) {
          violations.push({
            rule: 'primitive-entity-patch',
            file: rel,
            line: ctx.lineOf(ev.pos),
            detail: `${ev.method}(${ev.firstArg}, ...) 集合实参含 patch 元素（含 primitive 字段）；改用 UpdateWrapper 只 set 目标列`
          });
          continue;
        }
        judgeTarget(ctx, ev, t.expr, t.cls, violations, pending, hasPrimitiveField, rel);
      }
      continue;
    }

    judgeTarget(ctx, ev, ev.firstArg, null, violations, pending, hasPrimitiveField, rel);
  }

  // ── 4b) B. 嵌套三元混 null/基本类型（任意语句位置，含括号内/lambda 体内） ──
  const primVars = collectPrimitiveVars(src);
  for (const stmt of splitStatements(src)) {
    if (!stmt.text.includes('?')) continue;
    const hit = findNestedNullCastTernary(stmt.text, primVars);
    if (hit != null) {
      violations.push({
        rule: 'nested-ternary-unboxing',
        file: rel,
        line: ctx.lineOf(stmt.start + hit),
        detail:
          '嵌套三元混 null 与基本类型分支：Java 数值提升会拆箱 null 触发 NPE；改显式 if/else 保持 null=未知语义'
      });
    }
  }

  // ── 5) 调用点（供跨文件形参解析） ──
  for (const cs of collectCallSites(ctx)) callSites.push(cs);

  return { violations, ctx, pending, callSites };
}

/** 找包住 pos 的方法定义。 */
function findOwnerMethod(ctx, pos) {
  let best = null;
  for (const m of ctx.methods) {
    if (m.open <= pos && pos <= m.close) {
      if (!best || m.open > best.open) best = m;
    }
  }
  return best;
}

/**
 * 集合实参展开：`List.of(a, b)`、`Arrays.asList(...)`、`List.copyOf(x)`、集合变量（含 ArrayList.add 累积）、
 * `stream().map(...).toList()`。返回 [{expr, cls}] 或 null（不是集合实参）。
 */
function expandListArg(ctx, argText, pos) {
  let t = stripOuterParens(argText.trim());
  if (!t) return null;
  // 集合字面量
  const lit =
    /^(?:[a-z][\w$]*\s*\.\s*)*(List|Set|Arrays|Collections)\s*\.\s*(of|asList|singletonList|singleton|copyOf)\s*\(/.exec(
      t
    );
  if (lit) {
    const open = t.indexOf('(');
    const close = matchingParen(t, open);
    const inner = t.slice(open + 1, close);
    if (lit[2] === 'copyOf' || lit[2] === 'singletonList' || lit[2] === 'singleton') {
      return (
        expandListArg(ctx, splitTopLevel(inner)[0] || '', pos) || [
          { expr: splitTopLevel(inner)[0] || '', cls: null }
        ]
      );
    }
    return splitTopLevel(inner).map((e) => ({ expr: e.trim(), cls: null }));
  }
  // 集合变量
  if (/^[A-Za-z_$][\w$]*$/.test(t)) {
    const rec = resolveVar(ctx, t, pos);
    if (rec && rec.source === 'list') {
      const es = containerElemExprs(ctx, rec);
      if (es.length > 0) return es;
      return (rec.elemExprs || []).map((e) => ({ expr: e.expr, cls: e.cls }));
    }
    if (rec && rec.listVar) {
      return (rec.listVar.elems || []).map((e) => ({ expr: e.expr, cls: e.cls }));
    }
    if (rec && rec.source === 'safe') return []; // 整实体列表（元素安全）
    return null;
  }
  // 链式：`x.stream()...toList()` / `x.collect(Collectors.toList())` / `x.stream().map(...).toList()`
  // / `x.values()` / `new ArrayList<>(x.values())`
  if (
    /\.\s*(?:stream|values|keySet|entrySet|toList|collect|copyOf|map|flatMap|filter|sorted|distinct|limit|skip|peek)\s*\(/.test(
      t
    )
  ) {
    const baseM = /^([A-Za-z_$][\w$]*)\s*\./.exec(t);
    if (baseM) {
      const rec = resolveVar(ctx, baseM[1], pos);
      if (rec && rec.source === 'list') {
        // 元素表达式：优先 elemExprs（`List.of(patch)` 的字面量元素），否则看容器 add/put 累积
        const exprElems =
          rec.elemExprs && rec.elemExprs.length > 0
            ? rec.elemExprs
            : containerElemExprs(ctx, rec).map((e) => ({ expr: e.expr, cls: e.cls }));
        const hasMap = /\.\s*(?:map|flatMap)\s*\(/.test(t);
        if (hasMap) {
          if (exprElems.length > 0) {
            const mapped = transformStreamMapChain(ctx, t, pos, exprElems);
            if (mapped) return mapped;
          }
          if ((rec.elems || []).includes('patch')) {
            const mapped = transformStreamMapChain(ctx, t, pos, [{ source: 'patch', cls: null }]);
            if (mapped) return mapped;
          }
        }
        if (exprElems.length > 0) return exprElems.map((e) => ({ expr: e.expr, cls: e.cls }));
        if ((rec.elems || []).includes('patch')) {
          return [{ expr: null, cls: null, forcedPatch: true }]; // 元素表达式拿不到但已知含 patch ⇒ 判红
        }
        return [];
      }
      if (rec && rec.listVar) {
        return (rec.listVar.elems || []).map((e) => ({ expr: e.expr, cls: e.cls }));
      }
      if (rec && rec.source === 'safe') {
        if (/\.\s*(?:map|flatMap)\s*\(/.test(t)) {
          const mapped = transformStreamMapChain(ctx, t, pos, [
            { source: 'safe', cls: rec.cls || null }
          ]);
          if (mapped) return mapped;
        }
        return [];
      }
      // 源 unknown：交给 judgeTarget 的表达式分支（fail-closed）
      return null;
    }
  }
  return null;
}

/**
 * E（第五轮）：`stream().map(x -> …)` 变换不得被当作恒等元素（旧实现只按源列表元素判，
 * 把「安全列表 map 成 new 实体 / helper 产物」放成假绿）。按 lambda 体在「形参来源=源元素来源」
 * 下的分类更新元素来源；identity（`x -> x`）保持原来源，非恒等变换按体表达式分类，
 * 分类不出则按 unknown fail-closed。
 */
function transformStreamMapChain(ctx, t, pos, exprElems) {
  const evalE = (e) => {
    if (e.forcedPatch) return { source: 'patch', cls: e.cls || null };
    if (!e.expr) return { source: e.source || 'unknown', cls: e.cls || null };
    const c = classifyExpr(ctx, e.expr, pos, e.cls || null);
    return { source: c.source, cls: c.cls || e.cls || null };
  };
  let states = exprElems.map(evalE);
  const mapRe = /\.\s*(map|flatMap)\s*\(/g;
  let sawMap = false;
  let mm;
  while ((mm = mapRe.exec(t))) {
    sawMap = true;
    const open = mm.index + mm[0].length - 1;
    const close = matchingParen(t, open);
    const arg = t.slice(open + 1, close).trim();
    let result = { source: 'unknown', cls: null };
    const arrow = arg.indexOf('->');
    if (arrow < 0) {
      // 方法引用：`MoneyBill::new` 产物是 patch；其余无法证明 ⇒ unknown
      result = { source: /::\s*new\b/.test(arg) ? 'patch' : 'unknown', cls: null };
    } else {
      const lhs = arg.slice(0, arrow).trim();
      const ids = [...lhs.matchAll(/[A-Za-z_$][\w$]*/g)].map((x) => x[0]);
      const param = ids.length > 0 ? ids[ids.length - 1] : null;
      let bodyText = arg.slice(arrow + 2).trim();
      const bodies = [];
      if (bodyText.startsWith('{')) {
        for (const rm of bodyText.matchAll(/\breturn\b([\s\S]*?);/g)) {
          const e = rm[1].trim();
          if (e) bodies.push(e);
        }
      } else if (bodyText) {
        bodies.push(bodyText);
      }
      if (param && bodies.length > 0) {
        const srcPatch = states.find((s) => s.source === 'patch');
        const allSafe = states.length > 0 && states.every((s) => s.source === 'safe');
        const pSrc = srcPatch
          ? 'patch'
          : allSafe
            ? 'safe'
            : states.length > 0 && states.every((s) => s.source === 'list')
              ? 'list'
              : 'unknown';
        const pCls =
          (srcPatch && srcPatch.cls) || (states.length === 1 ? states[0].cls : null) || null;
        const tmp = {
          name: param,
          kind: 'decl',
          cls: pCls,
          block: -1,
          pos,
          source: pSrc,
          elems: undefined,
          persistedAt: null
        };
        const arr = ctx.bindings.get(param);
        if (arr) arr.push(tmp);
        else ctx.bindings.set(param, [tmp]);
        try {
          let acc = null;
          for (const b of bodies) {
            const c = classifyExpr(ctx, b, pos, pCls);
            const st = { source: c.source, cls: c.cls || pCls };
            acc = acc ? joinStateSources(acc, st) : st;
          }
          result = acc || { source: 'unknown', cls: null };
        } finally {
          const a2 = ctx.bindings.get(param);
          if (a2) {
            const idx = a2.lastIndexOf(tmp);
            if (idx >= 0) a2.splice(idx, 1);
            if (a2.length === 0) ctx.bindings.delete(param);
          }
        }
      }
    }
    states = states.map(() => ({ source: result.source, cls: result.cls }));
  }
  if (!sawMap) return null;
  if (states.length === 0) return [];
  if (states.some((s) => s.source === 'patch'))
    return [{ expr: null, cls: null, forcedPatch: true }];
  if (states.some((s) => s.source !== 'safe')) {
    // fail-closed：变换后元素来源证明不了；交给 pending 解析判 unproven 红
    return [{ expr: 'unknownMappedElement()', cls: null }];
  }
  return [];
}

/** 判定单个 update 目标（表达式）。 */
function judgeTarget(ctx, ev, exprText, hintCls, violations, pending, hasPrimitiveField, rel) {
  const t = stripOuterParens(String(exprText || '').trim());
  if (!t || t === 'null') return;

  // 裸标识符：优先变量绑定
  if (/^[A-Za-z_$][\w$]*$/.test(t)) {
    const rec = resolveVar(ctx, t, ev.pos);
    if (rec) {
      if (rec.source === 'safe') return;
      if (rec.source === 'patch') {
        if (isPersistedFor(ctx, rec, t, ev.pos)) return;
        if (!hasPrimitiveField(rec.cls)) return;
        violations.push({
          rule: 'primitive-entity-patch',
          file: rel,
          line: ctx.lineOf(ev.pos),
          detail: `${ev.method}(${t}, ...) 使用 ${rec.viaNew ? `new ${rec.cls}()` : (rec.cls || '') + ' patch'}（含 primitive 字段，未写列会被 MP 更新为默认 0）；改用 UpdateWrapper 只 set 目标列`
        });
        return;
      }
      if (rec.source === 'list') {
        const elemExprs =
          (rec.elemExprs || []).length > 0
            ? rec.elemExprs
            : containerElemExprs(ctx, rec).map((e) => ({ expr: e.expr, cls: e.cls }));
        if (elemExprs.length === 0) {
          // 元素表达式拿不到时按元素来源兜底：含 patch ⇒ 红
          if ((rec.elems || []).includes('patch')) {
            violations.push({
              rule: 'primitive-entity-patch',
              file: rel,
              line: ctx.lineOf(ev.pos),
              detail: `${ev.method}(${t}, ...) 集合实参含 patch 元素（含 primitive 字段）；改用 UpdateWrapper 只 set 目标列`
            });
          }
          return;
        }
        for (const el of elemExprs) {
          if (!el.expr) continue;
          judgeTarget(ctx, ev, el.expr, el.cls, violations, pending, hasPrimitiveField, rel);
        }
        return;
      }
      // unknown
      if (rec.cls && !hasPrimitiveField(rec.cls)) return;
      if (isPersistedFor(ctx, rec, t, ev.pos)) return;
      pending.push({
        rel,
        pos: ev.pos,
        line: ctx.lineOf(ev.pos),
        method: ev.method,
        target: t,
        cls: rec.cls,
        kind: 'var',
        ownerMethod: ev.ownerMethod
      });
      return;
    }
    // 形参优先于同名字段（D：同名参数 shadow 字段——不得拿字段初始化（如仓储读）当来源放行）
    const ownerP = ev.ownerMethod || findOwnerMethod(ctx, ev.pos);
    const paramDecl = ownerP ? ownerP.params.find((pp) => pp.name === t) : null;
    if (paramDecl) {
      if (isPersistedFor(ctx, null, t, ev.pos)) return;
      pending.push({
        rel,
        pos: ev.pos,
        line: ctx.lineOf(ev.pos),
        method: ev.method,
        target: t,
        cls: paramDecl.type || hintCls,
        kind: 'param',
        ownerMethod: ownerP
      });
      return;
    }
    // 无绑定：可能是字段、形参
    if (ctx.fields.has(t)) {
      const fc = classifyField(ctx, t, ev.pos, hintCls, new Set());
      if (fc.source === 'safe') return;
      if (fc.source === 'patch') {
        if (!hasPrimitiveField(fc.cls)) return;
        violations.push({
          rule: 'primitive-entity-patch',
          file: rel,
          line: ctx.lineOf(ev.pos),
          detail: `${ev.method}(${t}, ...) 使用字段 patch（含 primitive 字段，未写列会被 MP 更新为默认 0）；改用 UpdateWrapper 只 set 目标列`
        });
        return;
      }
      if (fc.cls && !hasPrimitiveField(fc.cls)) return;
      if (isPersistedFor(ctx, null, t, ev.pos)) return;
      pending.push({
        rel,
        pos: ev.pos,
        line: ctx.lineOf(ev.pos),
        method: ev.method,
        target: t,
        cls: fc.cls,
        kind: 'field',
        ownerMethod: ev.ownerMethod
      });
      return;
    }
    // 形参
    if (isPersistedFor(ctx, null, t, ev.pos)) return;
    pending.push({
      rel,
      pos: ev.pos,
      line: ctx.lineOf(ev.pos),
      method: ev.method,
      target: t,
      cls: hintCls,
      kind: 'param',
      ownerMethod: ev.ownerMethod
    });
    return;
  }

  // 复杂表达式：强转 / requireNonNull / builder / helper / 字段访问 / 数组下标 / 三元 …
  const info = classifyExpr(ctx, t, ev.pos, hintCls);
  if (info.source === 'safe') return;
  if (info.source === 'patch') {
    // 表达式本身是 patch（如 `(MoneyBill) x`、`Objects.requireNonNull(p)`、`buildPatch()`）
    if (!hasPrimitiveField(info.cls)) return;
    // 表达式里的底层变量若已持久化则放行（如 `(MoneyBill) p` 且 p 已 insert）
    const inner = unwrapTargetIdent(t);
    if (inner) {
      const rec = resolveVar(ctx, inner, ev.pos);
      if (rec && rec.source === 'patch' && isPersistedFor(ctx, rec, inner, ev.pos)) return;
    }
    violations.push({
      rule: 'primitive-entity-patch',
      file: rel,
      line: ctx.lineOf(ev.pos),
      detail: `${ev.method}(${t}, ...) 传入 patch 表达式（含 primitive 字段，未写列会被 MP 更新为默认 0）；改用 UpdateWrapper 只 set 目标列`
    });
    return;
  }
  if (info.source === 'list') {
    // 非字面量集合表达式：按元素
    if (!info.elems || info.elems.length === 0) return;
    if (info.elems.includes('patch')) {
      violations.push({
        rule: 'primitive-entity-patch',
        file: rel,
        line: ctx.lineOf(ev.pos),
        detail: `${ev.method}(${t}, ...) 集合实参含 patch 元素（含 primitive 字段）；改用 UpdateWrapper 只 set 目标列`
      });
    }
    return;
  }
  if (info.cls && !hasPrimitiveField(info.cls)) return;
  {
    const innerIdent = unwrapTargetIdent(t);
    if (innerIdent && isPersistedFor(ctx, null, innerIdent, ev.pos)) return;
  }
  pending.push({
    rel,
    pos: ev.pos,
    line: ctx.lineOf(ev.pos),
    method: ev.method,
    target: t,
    cls: info.cls || hintCls,
    kind: 'expr',
    ownerMethod: ev.ownerMethod
  });
}

/** 拆掉强转 / requireNonNull，取底层标识符（用于持久化判定）。 */
function unwrapTargetIdent(t) {
  let s = stripOuterParens(t.trim());
  for (;;) {
    const cast = /^\(\s*[A-Za-z_$][\w$.]*\s*\)\s*([\s\S]+)$/.exec(s);
    if (cast) {
      s = stripOuterParens(cast[1].trim());
      continue;
    }
    const rn = /^(?:[a-z][\w$]*\s*\.\s*)*Objects\s*\.\s*requireNonNull\s*\(([\s\S]*)\)$/.exec(s);
    if (rn) {
      s = stripOuterParens(splitTopLevel(rn[1])[0].trim());
      continue;
    }
    break;
  }
  return /^[A-Za-z_$][\w$]*$/.test(s) ? s : null;
}

/** 变量 rec 在 update 位置是否已「有效持久化」（顺序 + 支配 + 重赋值 + upsert）。 */
function isPersistedFor(ctx, rec, name, updatePos) {
  if (rec) {
    // 有绑定：只认「本版本绑定」上的 persist（重赋值会换新绑定 ⇒ 旧 persist 失效；内层同名 persist 不会记到外层）
    const pts = Array.isArray(rec.persistedAts)
      ? rec.persistedAts
      : rec.persistedAt != null
        ? [rec.persistedAt]
        : [];
    if (pts.some((p) => p < updatePos && dominatedBy(ctx.regions, p, updatePos))) {
      return true;
    }
    return upsertInsertBefore(ctx, name, updatePos);
  }
  // 形参/字段/无绑定：看**同一方法内**的 persist 事件（顺序 + 支配 + 重赋值）
  const owner = findOwnerMethod(ctx, updatePos);
  const pe = ctx.persistEvents || [];
  for (const p of pe) {
    if (p.name !== name) continue;
    if (p.pos >= updatePos) continue;
    const pOwner = findOwnerMethod(ctx, p.pos);
    if (!owner || !pOwner || pOwner.open !== owner.open) continue; // 兄弟方法的 insert 不得洗白本方法
    if (!dominatedBy(ctx.regions, p.pos, updatePos)) continue;
    if (hasReassignBetween(ctx, name, p.pos, updatePos)) continue;
    return true;
  }
  return upsertInsertBefore(ctx, name, updatePos);
}

function hasReassignBetween(ctx, name, from, to) {
  const arr = ctx.bindings.get(name) || [];
  for (const r of arr) {
    if (r.kind === 'assign' && r.pos > from && r.pos < to) return true;
  }
  return false;
}

/** 从 `{` 反查包住它的 `if (...)` / `else if (...)` 条件文本；不是 if 块返回 null。 */
function ifConditionForBlock(src, blockStart) {
  let j = blockStart - 1;
  while (j >= 0 && /\s/.test(src[j])) j--;
  if (j < 0 || src[j] !== ')') return null;
  const closeParen = j;
  let d = 0;
  let openParen = -1;
  for (let k = j; k >= 0; k--) {
    if (src[k] === ')') d++;
    else if (src[k] === '(') {
      d--;
      if (d === 0) {
        openParen = k;
        break;
      }
    }
  }
  if (openParen < 0) return null;
  let k = openParen - 1;
  while (k >= 0 && /\s/.test(src[k])) k--;
  const wordEnd = k + 1;
  while (k >= 0 && /[\w$]/.test(src[k])) k--;
  const keyword = src.slice(k + 1, wordEnd);
  if (keyword !== 'if') return null;
  return src.slice(openParen + 1, closeParen);
}

/**
 * C（第五轮）：upsert 例外必须检查条件语义——只有条件真分支表示「记录不存在」的形态才允许
 * 「if 内 insert / else 或后续 update」洗白。任意布尔开关 `if (flag) { insert; return; } update;`
 * 不是 upsert（条件假时 update 未 insert 的 patch ⇒ 仍可能清零），不得放行。
 */
function conditionMeansAbsent(cond) {
  const t = String(cond || '').trim();
  if (!t) return false;
  if (/==\s*null\b|\bnull\s*==/.test(t)) return true;
  if (/\bObjects\s*\.\s*isNull\s*\(/.test(t)) return true;
  if (/!\s*[\w$.\s]*?(?:exists|isPresent|has)\w*\s*\(/i.test(t)) return true;
  if (/\.\s*is(?:Empty|Absent)\s*\(/.test(t)) return true;
  if (/(?:==|<=)\s*0\b/.test(t) && /\b(?:count|size)\w*\s*\(/i.test(t)) return true;
  return false;
}

/**
 * upsert：`if (...) { ... insert(x) ... } else { ... update(x) ... }`
 * 或 `if (...) { ... insert(x) ...; return ...; } ... update(x)`（早返回）。
 */
function upsertInsertBefore(ctx, name, updatePos) {
  const src = ctx.src;
  const pe = (ctx.persistEvents || []).filter((p) => p.name === name && p.pos < updatePos);
  if (pe.length === 0) return false;
  const owner = findOwnerMethod(ctx, updatePos);
  if (!owner) return false;
  for (const p of pe) {
    // 找包含 p 的最内层块
    let start = -1;
    let d = 0;
    for (let i = p.pos; i >= 0; i--) {
      if (src[i] === '}') d++;
      else if (src[i] === '{') {
        if (d === 0) {
          start = i;
          break;
        }
        d--;
      }
    }
    if (start < 0) continue;
    const end = matchingBrace(src, start);
    const isCond = isConditionalBlockOpen(src.slice(Math.max(0, start - 400), start));
    if (!isCond) continue;
    const ifCond = ifConditionForBlock(src, start);
    if (ifCond == null || !conditionMeansAbsent(ifCond)) continue;
    // 形态 A：if 块里 insert(name)，紧跟的 else 块里 update（update 在 else 块内）
    let k = end + 1;
    while (k < src.length && /\s/.test(src[k])) k++;
    if (src.startsWith('else', k) && !src.startsWith('else if', k)) {
      let m = k + 4;
      while (m < src.length && /\s/.test(src[m])) m++;
      if (src[m] === '{') {
        const elseEnd = matchingBrace(src, m);
        if (updatePos > m && updatePos <= elseEnd) return true;
      } else {
        // 无花括号单语句 else
        let dd = 0;
        let e2 = m;
        for (; e2 < src.length; e2++) {
          const c = src[e2];
          if (c === '(' || c === '[' || c === '{') dd++;
          else if (c === ')' || c === ']' || c === '}') {
            if (dd === 0) break;
            dd--;
          } else if (c === ';' && dd === 0) break;
        }
        if (updatePos >= m && updatePos <= e2) return true;
      }
    }
    // 形态 B：if 块内 insert 且该块**顶层无条件 return**（早返回 upsert），update 在该块之后。
    // 仅当 return 是该 if 块的直接语句（不在嵌套块/嵌套 if 单句体里）才算 —— 否则条件不满足时
    // 并不早退，insert 不支配 update（条件语义滥用，不得洗白）。
    if (updatePos > end) {
      if (hasTopLevelReturn(src, start, end)) return true;
    }
  }
  return false;
}

/** if 块内是否有**顶层无条件** return（直接挂在块体语句层级、不是 `if (x) return;` 这种条件单句）。 */
function hasTopLevelReturn(src, blockStart, blockEnd) {
  let d = 0;
  for (let i = blockStart; i <= blockEnd; i++) {
    const c = src[i];
    if (c === '{') {
      d++;
      continue;
    }
    if (c === '}') {
      d--;
      continue;
    }
    if (d !== 1) continue; // 只认块体直属层
    if (src.startsWith('return', i) && !/[\w$]/.test(src[i - 1] || '')) {
      // 前面必须是语句边界（`;`/`{`/`}`）而不是 `)`（`if (…) return;` 的条件单句）
      let j = i - 1;
      while (j >= 0 && /\s/.test(src[j])) j--;
      if (j >= 0 && (src[j] === ';' || src[j] === '{' || src[j] === '}')) return true;
    }
  }
  return false;
}

function findSiblingIfBlock(src, elseBlockStart) {
  let j = elseBlockStart - 1;
  while (j >= 0 && /\s/.test(src[j])) j--;
  if (j < 4 || src.slice(j - 3, j + 1) !== 'else') return null;
  j -= 4;
  while (j >= 0 && /\s/.test(src[j])) j--;
  if (src[j] !== '}') return null;
  let dd = 0;
  let ifStart = -1;
  for (let i = j; i >= 0; i--) {
    if (src[i] === '}') dd++;
    else if (src[i] === '{') {
      dd--;
      if (dd === 0) {
        ifStart = i;
        break;
      }
    }
  }
  if (ifStart < 0) return null;
  return src.slice(ifStart, j + 1);
}

function persistInText(ctx, text, name) {
  const re = new RegExp(`\\.\\s*(?:${INSERT_LIKE})\\s*\\(\\s*${name}\\s*[,)]`);
  if (re.test(text)) return true;
  if (ctx.isMapperInterface) {
    const bare = new RegExp(`(?:^|[^\\w$.])(?:${INSERT_LIKE})\\s*\\(\\s*${name}\\s*[,)]`);
    if (bare.test(text)) return true;
  }
  return false;
}

/** 容器变量（`new ArrayList<>()` / `new LinkedHashMap<>()`）在作用域内被 add/put 的元素表达式。 */
function containerElemExprs(ctx, rec) {
  const src = ctx.src;
  const out = [];
  const re = new RegExp(
    `(?<![\\w$.])${rec.name}\\s*\\.\\s*(add|put|addAll|putAll|offer|push)\\s*\\(`,
    'g'
  );
  for (const m of src.matchAll(re)) {
    if (m.index < rec.pos) continue;
    if (!inScope(ctx.scope, rec, m.index)) continue;
    const open = m.index + m[0].length - 1;
    const close = matchingParen(src, open);
    const args = splitTopLevel(src.slice(open + 1, close));
    const valExpr = m[1] === 'put' || m[1] === 'putAll' ? args[1] || '' : args[0] || '';
    if (!valExpr.trim()) continue;
    const c = classifyExpr(ctx, valExpr, m.index, null);
    out.push({ expr: valExpr.trim(), cls: c.cls, source: c.source });
  }
  return out;
}

function containerElemSources(ctx, rec) {
  return containerElemExprs(ctx, rec).map((e) => e.source);
}

/** for-each / 集合链的源分类（变量级：values/stream/toList 不无条件 safe）。 */
function classifyIterable(ctx, rhsText, pos) {
  let t = stripOuterParens(String(rhsText || '').trim());
  if (!t) return { source: 'unknown' };
  // 直接仓储读（方法名也要是读命名：`billRepository.buildPatch()` 不算）
  {
    const mRead = /^([A-Za-z_$][\w$]*)\s*\.\s*([A-Za-z_$][\w$]*)\s*\(/.exec(t);
    if (mRead && receiverIsRepository(ctx, mRead[1], pos) && isRepoReadMethod(mRead[2])) {
      return { source: 'safe' };
    }
  }
  if (ctx.isMapperInterface && /^(?:select|find|get|list|query|load)/.test(t))
    return { source: 'safe' };
  // 链式：`x.values()` / `x.stream()...` / `List.copyOf(x)`
  const m = /^([A-Za-z_$][\w$]*)\s*\.\s*(?:values|keySet|entrySet|stream|toList)\s*\(/.exec(t);
  if (m) {
    const rec = resolveVar(ctx, m[1], pos);
    if (rec) {
      if (rec.source === 'safe') return { source: 'safe' };
      if (rec.source === 'list') {
        const elems = containerElemSources(ctx, rec);
        if (elems.length > 0 && elems.every((e) => e === 'safe')) return { source: 'safe' };
        if (elems.includes('patch')) return { source: 'patch' };
        return { source: 'unknown', elems: rec.elems };
      }
    }
    return { source: 'unknown' };
  }
  const m2 =
    /^(?:[a-z][\w$]*\s*\.\s*)*(?:List|Set|Collections)\s*\.\s*copyOf\s*\(\s*([A-Za-z_$][\w$]*)\s*\)/.exec(
      t
    );
  if (m2) return classifyIterable(ctx, m2[1], pos);
  if (/^[A-Za-z_$][\w$]*$/.test(t)) {
    const rec = resolveVar(ctx, t, pos);
    if (rec) {
      if (rec.source === 'safe') return { source: 'safe' };
      if (rec.source === 'list') return { source: 'unknown', elems: rec.elems };
      if (rec.listVar) return { source: 'unknown', elems: rec.listVar.elems };
    }
    return { source: 'unknown' };
  }
  // 三元 / 其它表达式
  const c = classifyExpr(ctx, t, pos, null);
  if (c.source === 'safe') return { source: 'safe' };
  return { source: 'unknown' };
}

/** lambda 形参来源：来自安全集合/Optional 的元素，或功能接口回调实参为仓储读。 */
function classifyLambdaParamSource(ctx, ev) {
  const src = ctx.src;
  // 往前找包住 lambda 的调用 `(`：从 ev.pos 往前，跳过空白与 `(`/`)`/`,`/类型
  let i = ev.pos - 1;
  while (i >= 0 && /\s/.test(src[i])) i--;
  if (src[i] === ')') {
    // 形参列表的 `)`
    let d = 0;
    for (; i >= 0; i--) {
      if (src[i] === ')') d++;
      else if (src[i] === '(') {
        d--;
        if (d === 0) break;
      }
    }
    i--;
    while (i >= 0 && /\s/.test(src[i])) i--;
  }
  // 此时 src[i] 应是 `,` 或 `(`
  let argIndex = 0;
  if (src[i] === ',') {
    // 数同层逗号个数 → 实参序号
    let d = 0;
    let k = i - 1;
    let commas = 0;
    for (; k >= 0; k--) {
      const c = src[k];
      if (c === ')' || c === ']' || c === '}') d++;
      else if (c === '(' || c === '[' || c === '{') {
        if (d === 0) break;
        d--;
      } else if (c === ',' && d === 0) commas++;
    }
    if (src[k] !== '(') return { source: 'unknown' };
    argIndex = commas + 1;
    i = k;
  } else if (src[i] !== '(') {
    return { source: 'unknown' };
  }
  // 调用名与接收者
  let j = i - 1;
  while (j >= 0 && /\s/.test(src[j])) j--;
  let nameEnd = j;
  while (j >= 0 && /[\w$]/.test(src[j])) j--;
  const callName = src.slice(j + 1, nameEnd + 1);
  if (!callName) return { source: 'unknown' };
  let recvText = '';
  let k = j;
  while (k >= 0 && /\s/.test(src[k])) k--;
  if (src[k] === '.') {
    // 接收者：向前扫到同层语句边界（取整段表达式）
    let e = k - 1;
    while (e >= 0 && /\s/.test(src[e])) e--;
    let d = 0;
    let s = e;
    for (; s >= 0; s--) {
      const c = src[s];
      if (c === ')' || c === ']') d++;
      else if (c === '(' || c === '[') {
        if (d === 0) break;
        d--;
      } else if (
        d === 0 &&
        (c === ';' || c === '{' || c === '}' || c === '=' || c === '?' || c === ':' || c === ',')
      ) {
        break;
      }
    }
    recvText = src.slice(s + 1, e + 1).trim();
  }

  // (a) 集合/Optional 的元素：接收者安全 ⇒ 形参安全
  if (recvText) {
    const rc = classifyExpr(ctx, recvText, ev.pos, null);
    if (rc.source === 'safe') return { source: 'safe', elems: rc.elems };
    if (rc.source === 'patch') return { source: 'patch', cls: rc.cls };
  }
  // (b) 功能接口回调：调用的是本文件方法，且该方法把仓储读实参传进该形参（如 action.accept(locked)）
  const defs = ctx.methods.filter((mm) => mm.name === callName);
  for (const def of defs) {
    const param = def.params[argIndex];
    if (!param) continue;
    const body = src.slice(def.open, def.close + 1);
    const cbRe = new RegExp(
      `\\b${param.name}\\s*\\.\\s*(?:accept|apply|run|get|test|andThen)\\s*\\(\\s*([^;()]*?)\\s*\\)`,
      'g'
    );
    for (const cm of body.matchAll(cbRe)) {
      const argExpr = cm[1].trim();
      if (!argExpr) continue;
      const ac = classifyExpr(ctx, argExpr, def.open + cm.index, null);
      if (ac.source === 'safe') return { source: 'safe' };
    }
  }
  return { source: 'unknown' };
}

/** 调用点：`method(args)` 的实参分类（供跨文件/同文件形参解析）。 */
function collectCallSites(ctx, extraNames) {
  const out = [];
  const src = ctx.src;
  const names = new Set(ctx.methods.map((m) => m.name));
  if (extraNames) for (const n of extraNames) names.add(n);
  for (const name of names) {
    const re = new RegExp(`(?<![\\w$])${name}\\s*\\(`, 'g');
    for (const m of src.matchAll(re)) {
      // 排除方法定义本身（签名后是 `{` 或 `throws`）
      const open = m.index + m[0].length - 1;
      const close = matchingParen(src, open);
      const rest = src.slice(close + 1).trimStart();
      if (rest.startsWith('{') || rest.startsWith('throws')) continue;
      const args = splitTopLevel(src.slice(open + 1, close)).map((a) => {
        const c = classifyExpr(ctx, a, m.index, null);
        return {
          text: a.trim(),
          source: c.source,
          cls: c.cls,
          persisted: isPersistedAtCallSite(ctx, a.trim(), m.index)
        };
      });
      out.push({ method: name, pos: m.index, line: ctx.lineOf(m.index), args });
    }
  }
  return out;
}

function isPersistedAtCallSite(ctx, argText, pos) {
  const t = stripOuterParens(argText);
  if (!/^[A-Za-z_$][\w$]*$/.test(t)) return false;
  const rec = resolveVar(ctx, t, pos);
  if (rec && rec.source === 'patch') return isPersistedFor(ctx, rec, t, pos);
  return false;
}

// ── 对外入口 ────────────────────────────────────────────────────────────────

/**
 * 纯判据：单文件文本 → 违规列表 [{rule, line, detail}]。
 * @param {string} rel
 * @param {string} rawSource
 * @param {(cls:string)=>boolean} hasPrimitiveField
 * @param {{callSites?: Map<string, Array>}} [opts] 跨文件调用点索引（可选）
 */
export function violationsInSource(rel, rawSource, hasPrimitiveField, opts = {}) {
  const fa = analyzeFile(rel, rawSource, hasPrimitiveField);
  const violations = [...fa.violations];
  if (fa.pending.length === 0) return violations;

  const index = new Map();
  for (const cs of fa.callSites) {
    if (!index.has(cs.method)) index.set(cs.method, []);
    index.get(cs.method).push(cs);
  }
  if (opts.callSites) {
    for (const [name, sites] of opts.callSites) {
      if (!index.has(name)) index.set(name, []);
      for (const s of sites) {
        if (s.file && s.file !== rel) index.get(name).push(s);
        else if (!s.file) index.get(name).push(s);
      }
    }
  }

  for (const p of fa.pending) {
    const v = resolvePendingParam(rel, fa.ctx, p, index, hasPrimitiveField);
    if (v) violations.push(v);
  }
  return violations;
}

function resolvePendingParam(rel, ctx, p, index, hasPrimitiveField) {
  const methodName = p.ownerMethod ? p.ownerMethod.name : null;
  const paramIdx = p.ownerMethod ? p.ownerMethod.params.findIndex((x) => x.name === p.target) : -1;
  const sites = methodName ? index.get(methodName) || [] : [];
  // 过滤掉定义本身（实参个数不符的）
  const argSites = sites.filter(
    (s) => p.ownerMethod && s.args.length === p.ownerMethod.params.length
  );

  const detailBase = `${p.method}(${p.target}, ...)`;
  if (argSites.length === 0) {
    // 无调用点：字段/形参无法证明来源 ⇒ fail-closed
    return {
      rule: 'primitive-entity-patch-unproven',
      file: rel,
      line: p.line,
      detail: `${detailBase} 的目标无法证明来自仓储整实体（无同文件/跨文件调用点证据，来源=${p.kind}）⇒ fail-closed 判红；改用 UpdateWrapper 只 set 目标列`
    };
  }
  let sawPatchUnpersisted = false;
  let sawUnknown = false;
  for (const s of argSites) {
    const arg = s.args[paramIdx] || { text: '', source: 'unknown' };
    if (arg.source === 'safe') continue;
    if (arg.source === 'patch') {
      if (arg.persisted) continue;
      sawPatchUnpersisted = true;
    } else if (arg.source === 'list') {
      const elems = arg.elems || [];
      if (elems.length === 0 || elems.every((e) => e === 'safe')) continue;
      if (elems.includes('patch')) sawPatchUnpersisted = true;
      else sawUnknown = true;
    } else {
      sawUnknown = true;
    }
  }
  if (sawPatchUnpersisted) {
    return {
      rule: 'primitive-entity-patch',
      file: rel,
      line: p.line,
      detail: `${detailBase} 的实参在所有调用点并非仓储整实体（存在未持久化 patch 实参）⇒ 判红；改用 UpdateWrapper 只 set 目标列`
    };
  }
  if (sawUnknown) {
    return {
      rule: 'primitive-entity-patch-unproven',
      file: rel,
      line: p.line,
      detail: `${detailBase} 的实参来源无法证明（存在 unknown 实参）⇒ fail-closed 判红；改用 UpdateWrapper 只 set 目标列`
    };
  }
  return null;
}

// ── 三元：嵌套 null/primitive 拆箱 ─────────────────────────────────────────

const PRIMITIVE_CAST_RE = /^\(\s*(?:int|long|short|byte|double|float|boolean|char)\s*\)/;
const VALUE_METHOD_RE = /\.\s*(?:int|long|short|byte|double|float|boolean|char)Value\s*\(\s*\)\s*$/;
const MATH_PRIM_RE =
  /^(?:Math\s*\.\s*(?:min|max|abs|round|floor|ceil)|StrictMath\s*\.\s*(?:min|max|abs))\s*\(/;
const NUM_LITERAL_RE = /^-?\d+(?:\.\d+)?[lLfFdD]?$/;

/** 收集本文件里基本类型（primitive）变量名（声明/形参）。 */
function collectPrimitiveVars(src) {
  const names = new Set();
  const re = new RegExp(`\\b(?:${PRIMITIVE_TYPES})\\s+([A-Za-z_$][\\w$]*)\\s*(?:[;=,)])`, 'g');
  for (const m of src.matchAll(re)) names.add(m[1]);
  return names;
}

/** 是否是「基本类型表达式」（用于嵌套三元拆箱判据）。 */
function isPrimitiveExpr(text, primVars) {
  let t = stripOuterParens(text.trim());
  if (!t) return false;
  if (PRIMITIVE_CAST_RE.test(t)) return true;
  if (VALUE_METHOD_RE.test(t)) return true;
  if (MATH_PRIM_RE.test(t)) return true;
  if (NUM_LITERAL_RE.test(t)) return true;
  if (/^[A-Za-z_$][\w$]*$/.test(t) && primVars.has(t)) return true;
  return false;
}

/**
 * 在一条语句里找「作为另一个三元分支出现、且一边 null 一边基本类型表达式」的三元节点。
 * 返回命中偏移（相对语句）或 null。独立并列三元、单层三元都不报。
 */
export function findNestedNullCastTernary(stmt, primVars = new Set()) {
  const hits = [];
  const walk = (text, offset, nested, depthGuard) => {
    if (depthGuard > 30) return;
    const q = topLevelQuestion(text);
    if (q >= 0) {
      const colon = matchTernaryColon(text, q);
      if (colon > q) {
        const thenText = text.slice(q + 1, colon);
        // else 分支在顶层 `,` / `;` 处截断（同一语句里的多个并列三元不得互相当成嵌套）
        let end = text.length;
        {
          let d = 0;
          for (let i = colon + 1; i < text.length; i++) {
            const c = text[i];
            if (c === '(' || c === '[' || c === '{') d++;
            else if (c === ')' || c === ']' || c === '}') d = Math.max(0, d - 1);
            else if ((c === ',' || c === ';') && d === 0) {
              end = i;
              break;
            }
          }
        }
        const elseText = text.slice(colon + 1, end);
        const a = stripOuterParens(thenText.trim());
        const b = stripOuterParens(elseText.trim());
        const nullA = a === 'null';
        const nullB = b === 'null';
        if ((nullA || nullB) && nested) {
          const other = nullA ? b : a;
          if (isPrimitiveExpr(other, primVars)) hits.push(offset + q);
        }
        walk(thenText, offset + q + 1, true, depthGuard + 1);
        walk(elseText, offset + colon + 1, true, depthGuard + 1);
        return;
      }
    }
    // 顶层没有三元：看括号内 / lambda 体内
    let d = 0;
    const firstNonWs = text.search(/\S/);
    const lastNonWs = text.length - 1 - text.split('').reverse().join('').search(/\S/);
    for (let i = 0; i < text.length; i++) {
      const c = text[i];
      if (c === '(' || c === '[' || c === '{') {
        if (d === 0) {
          const close =
            c === '('
              ? matchingParen(text, i)
              : c === '{'
                ? matchingBrace(text, i)
                : findClose(text, i, '[', ']');
          const inner = text.slice(i + 1, close);
          // 整个分支就是一对括号包着（`c1 ? a : (c2 ? null : (int) b)`）⇒ 保持 nested；
          // 否则（方法实参/子表达式）⇒ 目标类型由外层调用决定，重置 nested=false
          const wholeGroup = i === firstNonWs && close === lastNonWs;
          walk(inner, offset + i + 1, wholeGroup ? nested : false, depthGuard + 1);
          i = close;
        }
        d++;
      } else if (c === ')' || c === ']' || c === '}') {
        d = Math.max(0, d - 1);
      }
    }
  };
  walk(stmt, 0, false, 0);
  return hits.length > 0 ? hits[0] : null;
}

function findClose(text, open, oc, cc) {
  let d = 0;
  for (let i = open; i < text.length; i++) {
    if (text[i] === oc) d++;
    else if (text[i] === cc) {
      d--;
      if (d === 0) return i;
    }
  }
  return text.length - 1;
}

/** 语句切分（顶层 `;`/`{`/`}`）。 */
function splitStatements(src) {
  const out = [];
  let segStart = 0;
  for (let i = 0; i < src.length; i++) {
    const ch = src[i];
    if (ch === ';' || ch === '{' || ch === '}') {
      const text = src.slice(segStart, i);
      if (text.trim()) out.push({ text, start: segStart });
      segStart = i + 1;
    }
  }
  return out;
}

export function scanRepo(root, opts = {}) {
  const mainRoot = join(root, 'services');
  const files = [...walkJava(mainRoot)].filter((p) =>
    p.replace(/\\/g, '/').includes('/src/main/java/')
  );
  const classMap = opts.classMap || buildPrimitiveClassMap(root);
  const hasPrimitive = (cls) => classMap.has(cls);

  // 第一遍：分析每个文件，收集 callSites
  const analyses = [];
  const index = new Map();
  const methodNameFiles = new Map(); // 方法名 → 定义它的文件集合（判「跨文件同名」歧义）
  for (const p of files) {
    const rel = relative(root, p).replace(/\\/g, '/');
    const raw = readFileSync(p, 'utf8');
    const fa = analyzeFile(rel, raw, hasPrimitive);
    analyses.push({ rel, fa });
    for (const cs of fa.callSites) {
      if (!index.has(cs.method)) index.set(cs.method, []);
      index.get(cs.method).push({ ...cs, file: rel });
    }
    if (fa.ctx) {
      for (const mm of fa.ctx.methods) {
        if (!methodNameFiles.has(mm.name)) methodNameFiles.set(mm.name, new Set());
        methodNameFiles.get(mm.name).add(rel);
      }
    }
  }
  // 第一遍补：跨文件调用点（只为 pending 的 ownerMethod 名字扫）
  const pendingNames = new Set();
  for (const { fa } of analyses) {
    for (const p of fa.pending) {
      if (p.ownerMethod) pendingNames.add(p.ownerMethod.name);
    }
  }
  if (pendingNames.size > 0) {
    for (const { rel, fa } of analyses) {
      if (!fa.ctx) continue;
      for (const cs of collectCallSites(fa.ctx, pendingNames)) {
        if (!index.has(cs.method)) index.set(cs.method, []);
        const list = index.get(cs.method);
        if (!list.some((x) => x.file === rel && x.pos === cs.pos)) list.push({ ...cs, file: rel });
      }
    }
  }
  // 第二遍：解析 pending（含跨文件调用点）
  const violations = [];
  for (const { rel, fa } of analyses) {
    violations.push(...fa.violations);
    if (fa.pending.length === 0) continue;
    const localIndex = new Map();
    for (const cs of fa.callSites) {
      if (!localIndex.has(cs.method)) localIndex.set(cs.method, []);
      localIndex.get(cs.method).push(cs);
    }
    for (const [name, sites] of index) {
      if (!localIndex.has(name)) localIndex.set(name, []);
      // F（第五轮）：跨文件调用点只在**该方法名全仓唯一（只在一个文件定义）**时可信——
      // 否则别的文件里同名不同方法的「安全」调用点会把本文件里没有真实调用点的形参洗白
      const uniqueDef = (methodNameFiles.get(name) || new Set()).size === 1;
      if (!uniqueDef) continue;
      for (const s of sites) {
        if (s.file !== rel) localIndex.get(name).push(s);
      }
    }
    for (const p of fa.pending) {
      const v = resolvePendingParam(rel, fa.ctx, p, localIndex, hasPrimitive);
      if (v) violations.push(v);
    }
  }
  return { filesScanned: files.length, violations, classMapSize: classMap.size };
}

function main() {
  if (!existsSync(join(ROOT, 'services'))) {
    console.error(`${TAG} FAIL: services/ 不存在`);
    process.exit(1);
  }
  let classMap;
  try {
    classMap = buildPrimitiveClassMap(ROOT);
  } catch (e) {
    console.error(`${TAG} FAIL: primitive 类表解析失败（fail-closed）：${e.message}`);
    process.exit(1);
  }
  const missingAnchors = PRIMITIVE_ANCHORS.filter((c) => !classMap.has(c));
  if (missingAnchors.length > 0) {
    console.error(
      `${TAG} FAIL: primitive 实体锚点缺失 ${missingAnchors.join(', ')}（解析器退化，防假绿）`
    );
    process.exit(1);
  }
  if (classMap.size < MIN_PRIMITIVE_CLASSES) {
    console.error(
      `${TAG} FAIL: primitive 实体类仅 ${classMap.size} < ${MIN_PRIMITIVE_CLASSES}（解析器退化/目录变更，防假绿）`
    );
    process.exit(1);
  }
  const { filesScanned, violations } = scanRepo(ROOT, { classMap });
  if (filesScanned < MIN_FILES) {
    console.error(
      `${TAG} FAIL: 扫描文件数 ${filesScanned} < ${MIN_FILES}（解析器退化/路径变更，防假绿）`
    );
    process.exit(1);
  }
  if (violations.length > 0) {
    for (const v of violations) {
      console.error(`${TAG} FAIL ${v.file}:${v.line} [${v.rule}] ${v.detail}`);
    }
    process.exit(1);
  }
  console.log(`${TAG} OK: ${filesScanned} files, ${classMap.size} primitive classes, 0 violations`);
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  main();
}
