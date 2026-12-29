#!/usr/bin/env node
/**
 * 门禁：Vue / AXML 模板文本节点禁止插值残留（孤立 `}}`、未闭合 `{{`、空插值）。
 *
 * 缺陷类（2026-12-29 实锤）：会员页模板里多出一个 `}}`，Vue 编译器把它当
 * 普通文本原样渲染到页面上，用户直接看见 `}}`；构建与类型检查都不报错，
 * 只有真机/截图能发现。同族形态：删表达式时留下空 `{{}}`、改文案时
 * `{{` 被吞掉只剩尾巴。
 *
 * 判据（纯静态、零白名单）：
 *   1. 扫 admin / consumer-mp / merchant-mp 三端 src 下全部 .vue 的
 *      <template> 段 + alipay-mp-shell 全部 .axml（整文件即模板）；
 *   2. 文本节点里出现未配对的 `}}` ⇒ 红（残留尾巴）；
 *   3. `{{` 未闭合、空插值 `{{}}` / `{{ }}`、插值内孤立单 `}` ⇒ 红；
 *   4. AXML 属性值里的 `{{…}}` 是合法绑定，只判其配平；Vue 属性值里的
 *      花括号不判（placeholder 示例文案等合法字面量）；
 *   5. HTML 注释、标签属性引号、`v-pre` 子树内的字面量不判；
 *      插值表达式里的字符串/模板串/对象字面量花括号正确配平
 *      （`{{ { a: 1 } }}`、`{{ x ? '}}' : '' }}` 不误报）；
 *   6. 锚点：各端 .vue 数 / .axml 数 / 模板段数 / 插值总数低于下限 ⇒ 红
 *      （扫描面缩水时「零残留」是假绿）。下限按 2026-12-29 实测留余量。
 *
 * 不判：<script> / <style> 段（字符串里的 `}}` 与本缺陷无关）；
 * 文本节点里单个 `{` / `}`（合法文案，如 JSON 示例的单括号）。
 * 真要在页面上展示字面 `{{…}}`，用 v-pre 或 HTML 实体，不要绕门禁。
 *
 *   node scripts/check-vue-template-mustache-residue.mjs
 */
import { existsSync, readFileSync, readdirSync, statSync } from 'node:fs';
import { dirname, join, relative, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-vue-template-mustache-residue]';
// 2026-12-29 实测：admin src 145 个 .vue、consumer-mp 40、merchant-mp 55。
export const SCAN_AREAS = [
  { dir: 'clients/admin-vue/src', ext: '.vue', minFiles: 100 },
  { dir: 'clients/consumer-mp/src', ext: '.vue', minFiles: 30 },
  { dir: 'clients/merchant-mp/src', ext: '.vue', minFiles: 40 },
  { dir: 'clients/alipay-mp-shell', ext: '.axml', minFiles: 2 }
];
export const MIN_TEMPLATES = 180;
export const MIN_INTERPOLATIONS = 800;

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
 * 从 SFC 里截 <template> 段（计嵌套 <template> 标签，跳注释与属性引号）。
 * 返回 { start, end }（段内容区间，不含外层标签）或 null（无模板段）。
 */
export function extractTemplateRange(rawSource) {
  const src = normalize(rawSource);
  // SFC 顶层 <template> 在行首；script 字符串里的字面量不算模板段起点。
  const open = /(?:^|\n)<template(?=[\s>])/.exec(src);
  if (!open) return null;
  let i = open.index + open[0].length - '<template'.length;
  let depth = 0;
  let contentStart = -1;
  while (i < src.length) {
    if (src.startsWith('<!--', i)) {
      const end = src.indexOf('-->', i + 4);
      if (end === -1) return { start: contentStart, end: src.length, unclosedComment: i };
      i = end + 3;
      continue;
    }
    const tagHead = /^<(\/?)template(?=[\s/>])/.exec(src.slice(i));
    if (tagHead) {
      // 扫到标签结束 >，属性引号内的 >（v-if="a > b"）不算结束。
      let j = i + tagHead[0].length;
      let quote = null;
      while (j < src.length) {
        const c = src[j];
        if (quote) {
          if (c === quote) quote = null;
        } else if (c === '"' || c === "'") quote = c;
        else if (c === '>') break;
        j++;
      }
      const text = src.slice(i, Math.min(j + 1, src.length));
      const isClose = text.startsWith('</');
      const selfClosing = /\/>$/.test(text);
      if (!isClose && !selfClosing) {
        depth++;
        if (depth === 1) contentStart = i + text.length;
      } else if (isClose) {
        depth--;
        if (depth === 0) return { start: contentStart, end: i };
      }
      i += text.length;
      continue;
    }
    i++;
  }
  return {
    start: contentStart === -1 ? open.index : contentStart,
    end: src.length,
    unclosed: true
  };
}

/**
 * 扫一段模板文本。mode: 'vue' | 'axml'。
 * 返回 { interpolations, problems: [{ line, message }] }，line 为段内行号偏移
 * 由调用方按 baseLine 修正（此处直接传 baseLine）。
 */
export function scanTemplateText(rawText, mode, baseLine = 1) {
  const text = normalize(rawText);
  const problems = [];
  let interpolations = 0;
  let i = 0;
  const n = text.length;
  const err = (index, message) =>
    problems.push({ line: baseLine + lineOf(text, index) - 1, message });

  // 元素栈：{ name, vPre }；vPreDepth>0 时文本字面量不判。
  const stack = [];
  let vPreDepth = 0;

  function skipQuotedInExpr(quote, openIndex) {
    i++;
    while (i < n && text[i] !== quote) {
      if (text[i] === '\\') i++;
      i++;
    }
    if (i >= n) err(openIndex, '插值表达式里字符串未闭合，解析不可信');
    else i++;
  }

  function skipTemplateInExpr(openIndex) {
    i++; // `
    while (i < n) {
      if (text[i] === '\\') i += 2;
      else if (text[i] === '`') {
        i++;
        return;
      } else if (text.startsWith('${', i)) {
        i += 2;
        let depth = 1;
        while (i < n && depth > 0) {
          if (text[i] === "'" || text[i] === '"') skipQuotedInExpr(text[i], openIndex);
          else if (text[i] === '`') skipTemplateInExpr(openIndex);
          else if (text[i] === '{') {
            depth++;
            i++;
          } else if (text[i] === '}') {
            depth--;
            i++;
          } else i++;
        }
      } else i++;
    }
    err(openIndex, '插值表达式里模板串未闭合，解析不可信');
  }

  // i 指向 `{{`：扫到配对 `}}`。返回是否正常闭合。
  function scanInterpolation() {
    const openIndex = i;
    interpolations++;
    i += 2;
    let braceDepth = 0;
    let sawContent = false;
    while (i < n) {
      const c = text[i];
      if (c === "'" || c === '"') {
        sawContent = true;
        skipQuotedInExpr(c, openIndex);
      } else if (c === '`') {
        sawContent = true;
        skipTemplateInExpr(openIndex);
      } else if (text.startsWith('/*', i)) {
        const end = text.indexOf('*/', i + 2);
        if (end === -1) {
          err(openIndex, '插值表达式里块注释未闭合，解析不可信');
          i = n;
          return false;
        }
        i = end + 2;
      } else if (c === '{') {
        braceDepth++;
        sawContent = true;
        i++;
      } else if (c === '}') {
        if (braceDepth > 0) {
          braceDepth--;
          i++;
        } else if (text[i + 1] === '}') {
          i += 2;
          if (!sawContent) err(openIndex, '空插值 {{}}：删表达式时留下的残留，页面会渲染空白占位');
          return true;
        } else {
          err(i, '插值内孤立单 }：表达式花括号不配平，疑似改文案时吞掉一半');
          i++;
        }
      } else {
        if (!/\s/.test(c)) sawContent = true;
        i++;
      }
    }
    err(openIndex, '插值 {{ 未闭合：模板尾巴被吞或残留，页面渲染不可信');
    return false;
  }

  // AXML 属性值：{{…}} 合法，只判配平与孤立 }}。
  function scanAttrValue(value, valueIndex) {
    let j = 0;
    while (j < value.length) {
      if (value.startsWith('{{', j)) {
        interpolations++;
        const close = value.indexOf('}}', j + 2);
        if (close === -1) {
          err(valueIndex + j, 'AXML 属性值里 {{ 未闭合');
          return;
        }
        if (!value.slice(j + 2, close).trim()) err(valueIndex + j, 'AXML 属性值里空插值 {{}}');
        j = close + 2;
      } else if (value.startsWith('}}', j)) {
        err(valueIndex + j, 'AXML 属性值里孤立 }}：插值残留尾巴');
        j += 2;
      } else j++;
    }
  }

  while (i < n) {
    if (text.startsWith('<!--', i)) {
      const end = text.indexOf('-->', i + 4);
      if (end === -1) {
        err(i, 'HTML 注释未闭合，模板解析不可信');
        break;
      }
      i = end + 3;
      continue;
    }
    if (text[i] === '<' && /[A-Za-z/!]/.test(text[i + 1] || '')) {
      // 标签：解析到 >（属性引号内的 > / {{ 不参与）
      const tagStart = i;
      const nameMatch = /^<(\/?)([A-Za-z][\w.-]*)/.exec(text.slice(i));
      i++;
      let quote = null;
      let attrText = '';
      while (i < n) {
        const c = text[i];
        if (quote) {
          if (c === quote) quote = null;
          attrText += c;
          i++;
        } else if (c === '"' || c === "'") {
          quote = c;
          attrText += c;
          i++;
        } else if (c === '>') {
          i++;
          break;
        } else {
          attrText += c;
          i++;
        }
      }
      if (quote) err(tagStart, '标签属性引号未闭合，模板解析不可信');
      if (mode === 'axml') {
        for (const m of attrText.matchAll(/"([^"]*)"|'([^']*)'/g)) {
          scanAttrValue(m[1] ?? m[2] ?? '', tagStart + 1 + m.index + 1);
        }
      }
      if (nameMatch) {
        const isClose = nameMatch[1] === '/';
        const name = nameMatch[2].toLowerCase();
        const selfClosing = /\/\s*$/.test(attrText);
        if (isClose) {
          // 弹栈到同名元素（容忍可选闭合标签的错位）
          for (let k = stack.length - 1; k >= 0; k--) {
            if (stack[k].name === name) {
              for (const el of stack.splice(k)) if (el.vPre) vPreDepth--;
              break;
            }
          }
        } else if (!selfClosing) {
          const vPre = /(?:^|\s)v-pre(?=[\s=/>]|$)/.test(attrText);
          stack.push({ name, vPre });
          if (vPre) vPreDepth++;
        }
      }
      continue;
    }
    if (vPreDepth === 0 && text.startsWith('{{', i)) {
      scanInterpolation();
      continue;
    }
    if (vPreDepth === 0 && text.startsWith('}}', i)) {
      err(i, '文本节点孤立 }}：插值残留尾巴，会原样渲染到页面上（展示字面量请用 v-pre 或实体）');
      i += 2;
      continue;
    }
    i++;
  }

  return { interpolations, problems };
}

/**
 * 纯判定：files 为 { 相对路径: 文本 }，路径后缀决定 vue/axml 模式。
 * opts 可下调锚点（仅供夹具单测）；areaCounts 为 { dir: 文件数 } 时
 * 逐区判文件数下限，缺省不判（夹具场景）。
 */
export function evaluateTemplates(files, opts = {}) {
  const minTemplates = opts.minTemplates ?? MIN_TEMPLATES;
  const minInterpolations = opts.minInterpolations ?? MIN_INTERPOLATIONS;
  const problems = [];
  let templates = 0;
  let interpolations = 0;
  for (const rel of Object.keys(files).sort()) {
    const src = normalize(files[rel]);
    if (rel.endsWith('.axml')) {
      templates++;
      const r = scanTemplateText(src, 'axml', 1);
      interpolations += r.interpolations;
      for (const p of r.problems) problems.push(`${rel}:${p.line} ${p.message}`);
      continue;
    }
    const range = extractTemplateRange(src);
    if (!range) continue; // 无模板段的 SFC（render 函数等）不判，靠模板总数锚点防缩水
    templates++;
    if (range.unclosed) problems.push(`${rel} <template> 段未闭合，模板解析不可信`);
    if (range.unclosedComment !== undefined) {
      problems.push(`${rel}:${lineOf(src, range.unclosedComment)} HTML 注释未闭合，模板解析不可信`);
    }
    const baseLine = lineOf(src, range.start);
    const r = scanTemplateText(src.slice(range.start, range.end), 'vue', baseLine);
    interpolations += r.interpolations;
    for (const p of r.problems) problems.push(`${rel}:${p.line} ${p.message}`);
  }
  if (opts.areaCounts) {
    for (const area of SCAN_AREAS) {
      const count = opts.areaCounts[area.dir] ?? 0;
      if (count < area.minFiles) {
        problems.push(
          `${area.dir} 只扫到 ${count} 个 ${area.ext}（< ${area.minFiles}）——扫描面缩水，零残留是假绿`
        );
      }
    }
  }
  if (templates < minTemplates) {
    problems.push(`只解析到 ${templates} 个模板段（< ${minTemplates}）——扫描面缩水，零残留不可信`);
  }
  if (interpolations < minInterpolations) {
    problems.push(
      `只解析到 ${interpolations} 处插值（< ${minInterpolations}）——解析器退化或扫描面缩水，零残留不可信`
    );
  }
  return { problems, stats: { files: Object.keys(files).length, templates, interpolations } };
}

function walk(dir, ext, out = []) {
  for (const name of readdirSync(dir).sort()) {
    const full = join(dir, name);
    const st = statSync(full);
    if (st.isDirectory()) {
      if (name === 'node_modules' || name === 'dist') continue;
      walk(full, ext, out);
    } else if (name.endsWith(ext)) out.push(full);
  }
  return out;
}

function main() {
  const files = {};
  const areaCounts = {};
  for (const area of SCAN_AREAS) {
    const abs = join(ROOT, area.dir);
    if (!existsSync(abs)) {
      console.error(`${TAG} FAIL: 扫描目录不存在 ${area.dir}——路径改错时不能静默绿`);
      process.exit(1);
    }
    const found = walk(abs, area.ext);
    areaCounts[area.dir] = found.length;
    for (const full of found) {
      files[relative(ROOT, full).replace(/\\/g, '/')] = readFileSync(full, 'utf8');
    }
  }
  const { problems, stats } = evaluateTemplates(files, { areaCounts });
  if (problems.length) {
    console.error(`${TAG} FAIL:\n  - ${problems.join('\n  - ')}`);
    console.error('修法：删残留尾巴或补全插值；确需展示字面 {{…}} 用 v-pre。');
    process.exit(1);
  }
  console.log(
    `${TAG} OK：${stats.files} 个文件 / ${stats.templates} 个模板段 / ${stats.interpolations} 处插值，零残留`
  );
}

if (import.meta.url === pathToFileURL(process.argv[1] || '').href) main();
