#!/usr/bin/env node
/**
 * 门禁：三端 `api/*endpoints*.ts` 对象字面量禁止重复键 / 展开覆盖 / 计算键。
 *
 * 缺陷类（2026-12-29 实锤）：endpoints 对象里同一键写了两次，JS 静默以后写
 * 覆盖先写，调用方拿到的是后一条路径，tsc / eslint 均未拦下（对象字面量
 * 重复键在当前配置下不报错），只能靠人肉 diff 发现。展开 `...Other` 与
 * 计算键 `[expr]:` 同理：静态看不出最终键集，覆盖发生时无任何信号。
 *
 * 判据（纯静态、零白名单）：
 *   1. 扫 clients/{admin-vue,consumer-mp,merchant-mp}/src/api/*endpoints*.ts
 *      里每个 `const X = { … }` 对象字面量（含量嵌套的分组对象）；
 *   2. 同一层出现重复键（标识符 / 字符串 / 数字键同名）⇒ 红，报两次行号；
 *   3. 对象内出现展开 `...` 或计算键 `[…]:` ⇒ 红（键集不可静态核对，
 *      endpoints 必须逐键显式登记）；
 *   4. 解析不平（括号/字符串未闭合、键后无 `:`）⇒ 红，绝不静默放行；
 *   5. 锚点：文件数 / 对象数 / 总键数低于下限 ⇒ 红（扫描面缩水时
 *      「零重复」是假绿）。下限按 2026-12-29 实测留余量，只许上调。
 *
 * 不判：箭头函数体块 `{ if … }` 内的语句（不是对象字面量）、数组字面量
 * （ADMIN_ENDPOINT_PILOT_LITERALS 之类）里的重复字符串——那是另一类问题。
 *
 *   node scripts/check-endpoints-duplicate-keys.mjs
 */
import { existsSync, readFileSync, readdirSync, statSync } from 'node:fs';
import { dirname, join, relative, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-endpoints-duplicate-keys]';
const API_DIRS = [
  'clients/admin-vue/src/api',
  'clients/consumer-mp/src/api',
  'clients/merchant-mp/src/api'
];
// 2026-12-29 实测：4 文件（admin endpoints + settlement-payee、consumer、
// merchant）/ 7 个端点对象 / 键数数百。下限留余量防扫描面静默缩水。
export const MIN_FILES = 4;
export const MIN_OBJECTS = 6;
export const MIN_KEYS = 400;

function normalize(src) {
  return String(src)
    .replace(/^\uFEFF/, '')
    .replace(/\r\n?/g, '\n');
}

function lineOf(text, index) {
  let line = 1;
  for (let i = 0; i < index && i < text.length; i++) if (text[i] === '\n') line++;
  return line;
}

/**
 * 递归下降扫描一个源文件里的端点对象字面量。
 * 返回 { objects, keys, problems: [{ line, message }] }（problems 不含文件名）。
 */
export function scanEndpointsSource(rawSource) {
  const src = normalize(rawSource);
  const problems = [];
  let objects = 0;
  let keys = 0;
  let i = 0;
  const n = src.length;

  const err = (index, message) => problems.push({ line: lineOf(src, index), message });

  function skipWsComments() {
    for (;;) {
      while (i < n && /\s/.test(src[i])) i++;
      if (src.startsWith('//', i)) {
        while (i < n && src[i] !== '\n') i++;
      } else if (src.startsWith('/*', i)) {
        const end = src.indexOf('*/', i + 2);
        if (end === -1) {
          err(i, '块注释未闭合，解析中止');
          i = n;
          return;
        }
        i = end + 2;
      } else return;
    }
  }

  // 跳过 '…' / "…"，返回引号内原文；未闭合记错并吃到行尾。
  function skipQuoted(quote) {
    const start = i;
    i++;
    let out = '';
    while (i < n && src[i] !== quote && src[i] !== '\n') {
      if (src[i] === '\\') {
        out += src[i + 1] ?? '';
        i += 2;
      } else {
        out += src[i];
        i++;
      }
    }
    if (src[i] !== quote) err(start, '字符串字面量未闭合，解析不可信');
    else i++;
    return out;
  }

  // 跳过模板串 `…${ … }…`（表达式里可再嵌字符串/模板/括号）。
  function skipTemplate() {
    const start = i;
    i++; // `
    while (i < n) {
      if (src[i] === '\\') {
        i += 2;
      } else if (src[i] === '`') {
        i++;
        return;
      } else if (src.startsWith('${', i)) {
        i += 2;
        skipBalancedBraces(start);
      } else i++;
    }
    err(start, '模板串未闭合，解析不可信');
  }

  // i 在某个 `{` 之后（或 ${ 之后）：跳到配平的 `}` 并吃掉它。
  function skipBalancedBraces(openIndex) {
    let depth = 1;
    while (i < n && depth > 0) {
      const c = src[i];
      if (c === "'" || c === '"') skipQuoted(c);
      else if (c === '`') skipTemplate();
      else if (src.startsWith('//', i) || src.startsWith('/*', i)) skipWsComments();
      else if (c === '{') {
        depth++;
        i++;
      } else if (c === '}') {
        depth--;
        i++;
      } else i++;
    }
    if (depth > 0) err(openIndex, '花括号未配平，解析不可信');
  }

  // 跳过一个值：到本层 `,` 或 `}` 前为止（不吃掉分隔符）。
  // 值位置出现的 `{` 是嵌套对象（递归判重复键）；`=>` / `)` 后的 `{`
  // 是函数体块（整块跳过，不当对象）。
  function skipValue(objectName) {
    let paren = 0;
    let bracket = 0;
    let prevSignificant = ':';
    for (;;) {
      skipWsComments();
      if (i >= n) return;
      const c = src[i];
      if (paren === 0 && bracket === 0 && (c === ',' || c === '}')) return;
      if (c === "'" || c === '"') {
        skipQuoted(c);
        prevSignificant = 'value';
      } else if (c === '`') {
        skipTemplate();
        prevSignificant = 'value';
      } else if (c === '(') {
        paren++;
        i++;
        prevSignificant = '(';
      } else if (c === ')') {
        paren = Math.max(0, paren - 1);
        i++;
        prevSignificant = ')';
      } else if (c === '[') {
        bracket++;
        i++;
        prevSignificant = '[';
      } else if (c === ']') {
        bracket = Math.max(0, bracket - 1);
        i++;
        prevSignificant = ']';
      } else if (c === '{') {
        // 括号/方括号内的 { 多为参数类型字面量（opts?: { warehouseId?: string }）
        // 或实参对象，不当端点分组对象判；分组对象只出现在值顶层。
        if (prevSignificant === '=>' || prevSignificant === ')' || paren > 0 || bracket > 0) {
          i++;
          skipBalancedBraces(i - 1);
        } else {
          parseObject(objectName);
        }
        prevSignificant = 'value';
      } else if (src.startsWith('=>', i)) {
        i += 2;
        prevSignificant = '=>';
      } else {
        // 标识符 / 数字 / 运算符逐字吃；记录末个有意义字符供上面判别。
        prevSignificant = /[\w$]/.test(c) ? 'value' : c;
        i++;
      }
    }
  }

  // i 指向 `{`：解析一个对象字面量，判同层重复键。
  function parseObject(objectName) {
    const openIndex = i;
    objects++;
    i++; // {
    const seen = new Map(); // key -> 首次行号
    for (;;) {
      skipWsComments();
      if (i >= n) {
        err(openIndex, `对象 ${objectName} 未闭合，解析不可信`);
        return;
      }
      if (src[i] === '}') {
        i++;
        return;
      }
      if (src[i] === ',') {
        i++;
        continue;
      }
      const keyIndex = i;
      let key = null;
      if (src.startsWith('...', i)) {
        err(
          keyIndex,
          `对象 ${objectName} 里有展开 ...：展开键集静态不可核对，可能静默覆盖已登记端点，endpoints 必须逐键显式登记`
        );
        i += 3;
        skipValue(objectName);
        continue;
      }
      if (src[i] === '[') {
        err(
          keyIndex,
          `对象 ${objectName} 里有计算键 [...]：键名静态不可核对，endpoints 必须用字面键逐键登记`
        );
        // 跳过 [ … ] 后按普通值处理
        let depth = 0;
        while (i < n) {
          if (src[i] === '[') depth++;
          else if (src[i] === ']' && --depth === 0) {
            i++;
            break;
          } else if (src[i] === "'" || src[i] === '"') {
            skipQuoted(src[i]);
            continue;
          }
          i++;
        }
        skipWsComments();
        if (src[i] === ':') i++;
        skipValue(objectName);
        continue;
      }
      if (src[i] === "'" || src[i] === '"') {
        key = skipQuoted(src[i]);
      } else {
        const m = /^[A-Za-z_$][\w$]*|^\d+(?:\.\d+)?/.exec(src.slice(i));
        if (!m) {
          err(
            keyIndex,
            `对象 ${objectName} 里无法识别的键起始字符 ${JSON.stringify(src[i])}，解析不可信`
          );
          i++;
          continue;
        }
        key = m[0];
        i += m[0].length;
      }
      keys++;
      const keyLine = lineOf(src, keyIndex);
      if (seen.has(key)) {
        err(
          keyIndex,
          `对象 ${objectName} 键 ${JSON.stringify(key)} 重复登记（首次 L${seen.get(key)}，再次 L${keyLine}）：后写静默覆盖先写，调用方拿到的是后一条路径`
        );
      } else {
        seen.set(key, keyLine);
      }
      skipWsComments();
      if (src[i] === ':') {
        i++;
        skipValue(`${objectName}.${key}`);
      } else if (src[i] === '(') {
        // 方法简写 key(...) { … }：整段当值跳过
        skipValue(`${objectName}.${key}`);
      } else if (src[i] === ',' || src[i] === '}') {
        // 简写属性 { key }：无值
      } else if (i < n) {
        err(
          i,
          `对象 ${objectName} 键 ${JSON.stringify(key)} 后期望 ':'，实际 ${JSON.stringify(src[i])}，解析不可信`
        );
        skipValue(`${objectName}.${key}`);
      }
    }
  }

  // 顶层：找 `const Name (: Type)? = {` 形态的对象字面量逐个解析；
  // 其余代码（import / 数组 / 函数）逐字跳过，字符串与注释不参与匹配。
  while (i < n) {
    const c = src[i];
    if (c === "'" || c === '"') {
      skipQuoted(c);
      continue;
    }
    if (c === '`') {
      skipTemplate();
      continue;
    }
    if (src.startsWith('//', i) || src.startsWith('/*', i)) {
      skipWsComments();
      continue;
    }
    const m = /^const\s+([A-Za-z_$][\w$]*)\s*(?::[^=;{]+)?=\s*\{/.exec(src.slice(i));
    if (m && (i === 0 || !/[\w$]/.test(src[i - 1]))) {
      i += m[0].length - 1; // 停在 {
      parseObject(m[1]);
      continue;
    }
    i++;
  }

  return { objects, keys, problems };
}

/**
 * 纯判定：files 为 { 相对路径: 文本 }。
 * opts 可下调锚点（仅供夹具单测）；默认锚点即真实仓面 fail-closed 下限。
 */
export function evaluateEndpoints(files, opts = {}) {
  const minFiles = opts.minFiles ?? MIN_FILES;
  const minObjects = opts.minObjects ?? MIN_OBJECTS;
  const minKeys = opts.minKeys ?? MIN_KEYS;
  const problems = [];
  let objects = 0;
  let keys = 0;
  const rels = Object.keys(files).sort();
  for (const rel of rels) {
    const r = scanEndpointsSource(files[rel]);
    objects += r.objects;
    keys += r.keys;
    for (const p of r.problems) problems.push(`${rel}:${p.line} ${p.message}`);
    if (r.objects === 0) {
      problems.push(`${rel} 未解析到任何 const 对象字面量——文件形态变了或解析器退化，零命中不可信`);
    }
  }
  if (rels.length < minFiles) {
    problems.push(
      `只扫到 ${rels.length} 个 endpoints 文件（< ${minFiles}）——扫描面缩水，零重复是假绿`
    );
  }
  if (objects < minObjects) {
    problems.push(
      `只解析到 ${objects} 个端点对象（< ${minObjects}）——解析器退化或对象被改名移走，零重复不可信`
    );
  }
  if (keys < minKeys) {
    problems.push(
      `只解析到 ${keys} 个端点键（< ${minKeys}）——解析器退化或扫描面缩水，零重复不可信`
    );
  }
  return { problems, stats: { files: rels.length, objects, keys } };
}

function main() {
  const files = {};
  for (const dir of API_DIRS) {
    const abs = join(ROOT, dir);
    if (!existsSync(abs)) {
      console.error(`${TAG} FAIL: 扫描目录不存在 ${dir}——路径改错时不能静默绿`);
      process.exit(1);
    }
    for (const name of readdirSync(abs).sort()) {
      if (!/endpoints.*\.ts$/.test(name) || name.endsWith('.test.ts')) continue;
      const full = join(abs, name);
      if (!statSync(full).isFile()) continue;
      files[relative(ROOT, full).replace(/\\/g, '/')] = readFileSync(full, 'utf8');
    }
  }
  const { problems, stats } = evaluateEndpoints(files);
  if (problems.length) {
    console.error(`${TAG} FAIL:\n  - ${problems.join('\n  - ')}`);
    console.error(
      '修法：重复键删到只剩一条并确认调用方要的是哪条路径；展开/计算键改逐键显式登记。'
    );
    process.exit(1);
  }
  console.log(
    `${TAG} OK：${stats.files} 个 endpoints 文件 / ${stats.objects} 个对象 / ${stats.keys} 个键，零重复键、零展开、零计算键`
  );
}

if (import.meta.url === pathToFileURL(process.argv[1] || '').href) main();
