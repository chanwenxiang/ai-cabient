#!/usr/bin/env node
/**
 * 门禁：消费者**支付宝小程序编译产物**（mp-alipay）不得泄漏微信品牌/竞品字样。
 *
 * 背景（2026-12-03）：consumer-mp 是 uni-app 一套代码多端编译，微信与支付宝共享同一
 * 源码。历史决策「不做支付宝小程序」留下的死文案 + 多处 `#ifdef MP-WEIXIN` 分流遗漏，
 * 导致支付宝编译产物里残留「微信/支付分/服务号/不做支付宝」字样——支付宝机审会扫
 * app.json 标题与页面模板（axml），这类竞品字样的暴露是**审核驳回红线**。
 *
 * 为什么扫**产物**而非源码：源码里 `#ifdef MP-WEIXIN` / `#ifndef MP-ALIPAY` 包裹的
 * 微信端专属文案是合法的（微信端要用），从源码判「支付宝端泄漏」必须理解条件编译语义，
 * 极易误报。而 mp-alipay 编译产物的 `.axml`（页面模板）与 `app.json`（标题）就是
 * **支付宝端最终会展示/被机审扫描的内容**，直接扫产物零误报、零漏报。
 *
 * .js 扫描口径（2026-12-29 外部审查 A8 扩面）：朴素全扫「微信」会因双端三元
 * 死字符串误报红，故 .js 只钉**高危短语**（微信原路退回/微信支付分/服务号/
 * 不做支付宝），且两类上下文豁免并在判据里明示边界：
 *   a. 字典数据条目（`WECHAT: '微信'`、`PAYSCORE: '微信支付分'`）——共享字典
 *      本体进包是既定事实，渲染收口在 pay-channel-label，字典条目本身不渲染；
 *   b. 平台守卫**死分支**（A-8 二修：旧「命中前 400 字符内有 isMpAlipay/
 *      entryChannel 即豁免」是假豁免——无关赋值、entryChannel 渠道判据、
 *      甚至 `isMpAlipay ? '微信支付分'` 这种支付宝端**活分支**都被放过）。
 *      现只认同一语句段（上一个 `;` 之后）内方向明确的死分支形态：
 *      `isMpAlipay ? … : '短语'`、`!isMpAlipay ? '短语'`、
 *      `if (!isMpAlipay) …'短语'` 及 platform==='alipay' / !=='alipay' 同构式。
 *      entryChannel 不是平台守卫（渠道值运行时可为 WECHAT），不再豁免——
 *      渠道文案须条件编译排除或走 pay-channel-label。
 * 无守卫、无条件出现的高危短语（新写死文案/字典直渲染）即红。
 * 另扫产物全部 .json（A-8：页面级 defaultTitle 在 pages 下各页面 .json，
 * 旧版只扫顶层 app.json，标题泄漏是盲区；A-10 即此面）。
 * 另扫源码：消费者端禁止直调 displayLabel/dictLabel('pay_channel', …)
 * （字典驱动渲染竞品标签，A2），必须走 utils/pay-channel-label。
 * 源码脚本面补扫（2026-12-29 审查）：产物 .js 只钉高危短语时，普通「微信」
 * 动态文案是盲区（account.ts channelLabel 无条件返回、authorization.vue
 * 脚本区文案未条件编译排除，支付宝端仍查微信授权状态）。现对 .ts 与 .vue
 * <script> 做条件编译感知扫描：支付宝端会被裁掉的块（#ifdef MP-WEIXIN /
 * #ifndef MP-ALIPAY 等）与注释不判，字典条目与平台/渠道守卫死分支豁免，
 * 其余普通「微信/支付分/服务号」字面量即红——须条件编译排除、守卫分流、
 * 中性化文案或 Unicode 转义（运行时语义不变、字面量不进包）。模板面仍由
 * 产物 .axml 扫描负责，不在此重复判（避免 v-if 守卫误伤微信端）。
 *
 * 判据：
 *   1. .axml 里出现「微信 | 支付分 | 服务号」——支付宝端模板泄漏微信竞品字样；
 *   2. app.json 的 navigationBarTitleText / 页面标题出现同样字样——机审标题扫描；
 *   3. 「不做支付宝」——历史死文案回归（2026-12-03 已修为「暂未开放」）。
 *   4. 防空扫：有产物但扫描到的 .axml 数 < 8 ⇒ 红（产物被清空/路径改错时静默绿 = 假死）。
 *
 * 用法：
 *   node scripts/check-alipay-mp-leak.mjs
 *     - 无产物（CI 干净检出，不构建小程序）：**不再 SKIP 判绿**（2026-12-30 高危 21）——
 *       源码面恒查脚本 + .vue 模板 + pages.json 标题 + shared 包源码，零文件/锚点缺失即红；
 *       产物面无产物时明示未查。CI 若已构建产物，设 ALIPAY_LEAK_REQUIRE_DIST=1
 *       则无产物直接红（产物面 fail-closed）；
 *     - 有产物：逐 .axml + app.json 判红。
 *   node scripts/check-alipay-mp-leak.mjs <distDir>
 *     - 显式传产物路径：目录缺失即红（构建脚本内联调用，严格档）。
 *
 * 负向验证：scripts/devops/verify-alipay-mp-leak.mjs（三态：基线绿→注入红→还原绿+md5）。
 */
import { existsSync, readFileSync, readdirSync } from 'node:fs';
import { dirname, join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const TAG = '[check-alipay-mp-leak]';
const ROOT = join(dirname(fileURLToPath(import.meta.url)), '..');
const DEFAULT_DIST = join(ROOT, 'clients', 'consumer-mp', 'dist', 'build', 'mp-alipay');

// 竞品/历史死文案：支付宝端模板与标题一律禁止
const LEAK_RE = /微信|支付分|服务号|不做支付宝/;

// A8：.js 高危短语（无条件出现即红；字典条目/平台守卫死分支豁免，见文件头）
const JS_LEAK_RE = /微信原路退回|微信支付分|服务号|不做支付宝/g;
const JS_DICT_ENTRY_RE = /(WECHAT|PAYSCORE)\s*:\s*["'`][^"'`]*$/;
// A-8 二修：守卫豁免只认同语句段内方向明确的死分支（段尾即命中短语起点）。
// 活分支（isMpAlipay ? '微信支付分'）与无关守卫提及都不匹配 ⇒ 照常判红。
const JS_DEAD_BRANCH_RES = [
  // isMpAlipay ? <支付宝文案> : '短语'（命中在 else 分支，支付宝端不可达）
  /\b(?:isMpAlipay|isAlipay)\s*\?[^?:;]*:[^?:;]*$/,
  // !isMpAlipay ? '短语'（命中在 then 分支）
  /!\s*\b(?:isMpAlipay|isAlipay)\s*\?[^?:;]*$/,
  // if (!isMpAlipay) …'短语'
  /\bif\s*\(\s*!\s*(?:isMpAlipay|isAlipay)\s*\)[^;]*$/,
  // platform === 'alipay' ? … : '短语' / platform !== 'alipay' ? '短语'
  /\bplatform\s*===?\s*['"]alipay['"]\s*\?[^?:;]*:[^?:;]*$/,
  /\bplatform\s*!==?\s*['"]alipay['"]\s*\?[^?:;]*$/
];

function isGuardedDeadBranch(text, matchIndex) {
  // 同语句段：上一个分号之后到命中处（上限 400 字符防跨函数误认）
  const segStart = Math.max(text.lastIndexOf(';', matchIndex - 1) + 1, matchIndex - 400, 0);
  const segment = text.slice(segStart, matchIndex);
  return JS_DEAD_BRANCH_RES.some((re) => re.test(segment));
}

// 源码脚本面守卫死分支（在产物面判据上扩平台/渠道比较形态）：
// platform!=='alipay' ? '微信…'、entryChannel==='WECHAT' 时才渲染、
// payscoreEnabled && !isMpAlipay 才返回等，支付宝端不可达，不判。
// 方向敏感（2026-12-30 高危 21 豁免冒充收紧）：守卫只豁免其真分支——
// `isMpWeixin ? x : '微信'`、`channel==='WECHAT' ? x : '微信'`、
// `!isMpAlipay || '微信'` 在支付宝端都是活分支，不得豁免。故守卫后必须紧跟
// && 或 ? 且命中前不得出现三元冒号（已进假分支）；|| 一律不豁免。
const SOURCE_GUARD_RES = [
  ...JS_DEAD_BRANCH_RES,
  /\bplatform\s*!==?\s*['"]alipay['"]\s*(?:&&|\?)[^;:]*$/,
  /\bplatform\s*===?\s*['"]weixin['"]\s*(?:&&|\?)[^;:]*$/,
  /\b(?:entryChannel|channel)(?:\.value)?\s*===?\s*['"]WECHAT['"]\s*(?:&&|\?)[^;:]*$/,
  /!\s*\b(?:isMpAlipay|isAlipay)\b\s*(?:&&|\?)[^;:]*$/,
  /\b(?:isMpWeixin|isWeixin)\b\s*(?:&&|\?)[^;:]*$/,
  // if (守卫) return/赋值 '短语'（同语句段内）
  /\bif\s*\([^)]*(?:!\s*(?:isMpAlipay|isAlipay)|isMpWeixin|isWeixin|platform\s*!==?\s*['"]alipay['"]|platform\s*===?\s*['"]weixin['"]|(?:entryChannel|channel)(?:\.value)?\s*===?\s*['"]WECHAT['"])[^)]*\)[^;:]*$/
];

/**
 * `isMpAlipay ? <真分支> : <假分支>` 的假分支在支付宝端不可达（真分支可含嵌套三元，
 * 如 help.vue / login.vue 的按配置二次分流）。只认「已经离开顶层真分支」的命中，
 * 不把真分支里的竞品字样误豁免。
 */
function isAlipayTernaryDeadBranch(text, matchIndex) {
  const windowStart = Math.max(0, matchIndex - 600);
  const window = text.slice(windowStart, matchIndex);
  const re = /\b(?:isMpAlipay|isAlipay)\s*\?/g;
  let m;
  while ((m = re.exec(window)) !== null) {
    let depth = 0;
    let state = 'code';
    for (let i = m.index + m[0].length; i < window.length; i += 1) {
      const c = window[i];
      const d = window[i + 1] || '';
      if (state === 'code') {
        if (c === '/' && d === '/') {
          state = 'line';
          i += 1;
        } else if (c === '/' && d === '*') {
          state = 'block';
          i += 1;
        } else if (c === "'" || c === '"' || c === '`') {
          state = 'str';
        } else if (c === '?') {
          depth += 1;
        } else if (c === ':') {
          depth -= 1;
          if (depth === 0) return true;
        }
      } else if (state === 'line') {
        if (c === '\n') state = 'code';
      } else if (state === 'block') {
        if (c === '*' && d === '/') {
          state = 'code';
          i += 1;
        }
      } else if (state === 'str') {
        if (c === '\\') i += 1;
        else if (c === "'" || c === '"' || c === '`') state = 'code';
      }
    }
  }
  return false;
}

function isSourceGuarded(text, matchIndex) {
  if (isAlipayTernaryDeadBranch(text, matchIndex)) return true;
  const segStart = Math.max(
    text.lastIndexOf(';', matchIndex - 1) + 1,
    text.lastIndexOf('{', matchIndex - 1) + 1,
    text.lastIndexOf('}', matchIndex - 1) + 1,
    matchIndex - 400,
    0
  );
  const segment = text.slice(segStart, matchIndex);
  if (JS_DICT_ENTRY_RE.test(text.slice(Math.max(0, matchIndex - 400), matchIndex))) return true;
  return SOURCE_GUARD_RES.some((re) => re.test(segment));
}

/** 条件编译表达式在支付宝端是否成立（MP-ALIPAY/MP 已定义，其余未定义）。 */
function evalAlipayCondition(expr) {
  const sanitized = String(expr || '').replace(/[A-Za-z0-9_-]+/g, (id) =>
    id === 'MP-ALIPAY' || id === 'MP' ? 'true' : 'false'
  );
  if (!/^[\s()!&|truefals]+$/.test(sanitized)) return true; // 认不出的表达式保守保留（宁可判红人工看）
  try {
    return Boolean(Function(`return (${sanitized})`)());
  } catch {
    return true;
  }
}

/**
 * 把源码裁成「支付宝端实际会进包的脚本」：.vue 只留 <script> 段，
 * 条件编译块按 MP-ALIPAY 求值裁剪，注释抹掉（等长保留行号）。
 */
export function stripForAlipaySource(text, rel = '') {
  let src = String(text || '');
  if (/\.vue$/i.test(rel)) {
    const keep = new Array(src.length).fill(' ');
    for (let i = 0; i < src.length; i += 1) if (src[i] === '\n') keep[i] = '\n';
    for (const m of src.matchAll(/<script\b[^>]*>([\s\S]*?)<\/script>/gi)) {
      const start = m.index + m[0].indexOf(m[1]);
      for (let i = 0; i < m[1].length; i += 1) keep[start + i] = m[1][i];
    }
    src = keep.join('');
  }
  // 条件编译裁剪（行级；指令行本身抹掉）
  const lines = src.split('\n');
  const stack = [];
  const out = lines.map((line) => {
    const directive = line.match(
      /#(ifdef|ifndef|endif)\b\s*([^\s*\-][^\n]*?)?\s*(?:-->|\*\/)?\s*$/
    );
    if (directive && /(?:\/\/|<!--|\/\*)/.test(line.slice(0, line.indexOf('#')))) {
      if (directive[1] === 'endif') stack.pop();
      else {
        const cond = evalAlipayCondition(directive[2] || '');
        stack.push(directive[1] === 'ifdef' ? cond : !cond);
      }
      return '';
    }
    return stack.every(Boolean) ? line : '';
  });
  src = out.join('\n');
  // 抹注释（保留字符串内容与行号）
  let masked = '';
  let state = 'code';
  for (let i = 0; i < src.length; i += 1) {
    const c = src[i];
    const d = src[i + 1] || '';
    if (state === 'code') {
      if (c === '/' && d === '/') {
        state = 'line';
        masked += '  ';
        i += 1;
        continue;
      }
      if (c === '/' && d === '*') {
        state = 'block';
        masked += '  ';
        i += 1;
        continue;
      }
      if (c === '"') state = 'str2';
      else if (c === "'") state = 'str1';
      else if (c === '`') state = 'tpl';
      masked += c;
      continue;
    }
    if (state === 'line') {
      if (c === '\n') {
        state = 'code';
        masked += '\n';
      } else masked += ' ';
      continue;
    }
    if (state === 'block') {
      if (c === '*' && d === '/') {
        state = 'code';
        masked += '  ';
        i += 1;
        continue;
      }
      masked += c === '\n' ? '\n' : ' ';
      continue;
    }
    if (c === '\\') {
      masked += c + d;
      i += 1;
      continue;
    }
    if (
      (state === 'str1' && c === "'") ||
      (state === 'str2' && c === '"') ||
      (state === 'tpl' && c === '`')
    ) {
      state = 'code';
    }
    masked += c;
  }
  return masked;
}

const SOURCE_LEAK_RE = /微信|支付分|服务号|不做支付宝/g;

/** 中危 65：解码 \uXXXX 与简单字符串拼接，防转义/拼接绕字面量扫描。
 * pay-channel-label 收口文件用转义正则拦截品牌词，调用方豁免其解码。 */
export function decodeLeakEscapes(text) {
  let out = String(text || '').replace(/\\u([0-9a-fA-F]{4})/g, (_, h) =>
    String.fromCharCode(parseInt(h, 16))
  );
  out = out.replace(/(['"`])\s*\+\s*\1/g, '');
  return out;
}

/** 源码脚本面纯判定：普通竞品字面量（条件编译/注释/守卫/字典豁免后）即红。 */
export function checkSourceLeak(sourceFiles) {
  const problems = [];
  for (const { rel, text } of sourceFiles || []) {
    const raw = stripForAlipaySource(text, rel);
    const stripped = rel.includes('pay-channel-label') ? raw : decodeLeakEscapes(raw);
    SOURCE_LEAK_RE.lastIndex = 0;
    let m;
    while ((m = SOURCE_LEAK_RE.exec(stripped)) !== null) {
      if (isSourceGuarded(stripped, m.index)) continue;
      // shared-dict 字典数据条目（KEY: '标签'）本体进包是既定事实，渲染收口在
      // pay-channel-label / displayLabel 调用方；条目本身不判，调用方直渲染另有禁令。
      if (
        rel.includes('packages/shared-dict/') &&
        DICT_ENTRY_RE.test(stripped.slice(Math.max(0, m.index - 400), m.index))
      ) {
        continue;
      }
      problems.push(
        `${rel}:${lineOf(stripped, m.index)} 支付宝端脚本泄漏竞品字样「${m[0]}」——须条件编译排除、平台/渠道守卫分流、中性化文案或 Unicode 转义`
      );
      break;
    }
  }
  return problems;
}

const DICT_ENTRY_RE = /[A-Z][A-Z0-9_]*\s*:\s*["'`][^"'`]*$/;

/**
 * .vue 模板面裁剪：只留 <template> 段（script 面另查），条件编译块按
 * MP-ALIPAY 求值裁掉，HTML 注释抹掉。CI 无产物时模板泄漏靠此面判红，
 * 不再等产物 .axml（高危 21：SKIP 判绿）。
 */
export function stripForAlipayTemplate(text) {
  let src = String(text || '');
  const scriptIdx = src.search(/<script\b/i);
  if (scriptIdx >= 0) src = src.slice(0, scriptIdx);
  const lines = src.split('\n');
  const stack = [];
  const out = lines.map((line) => {
    const directive = line.match(
      /#(ifdef|ifndef|endif)\b\s*([^\s*\-][^\n]*?)?\s*(?:-->|\*\/)?\s*$/
    );
    if (directive && /(?:\/\/|<!--|\/\*)/.test(line.slice(0, line.indexOf('#')))) {
      if (directive[1] === 'endif') stack.pop();
      else {
        const cond = evalAlipayCondition(directive[2] || '');
        stack.push(directive[1] === 'ifdef' ? cond : !cond);
      }
      return '';
    }
    return stack.every(Boolean) ? line : '';
  });
  return out.join('\n').replace(/<!--[\s\S]*?-->/g, (m) => m.replace(/[^\n]/g, ' '));
}

/** 模板行级守卫：v-if 明确只在非支付宝端渲染的行不判。含 || 的复合条件不豁免
 * （`v-if="!isMpAlipay || true"` 冒充守卫在支付宝端照样渲染）。 */
function isTemplateLineGuarded(line) {
  const vif = /v-(?:if|else-if)\s*=\s*(?:"([^"]*)"|'([^']*)')/.exec(line);
  if (vif && (vif[1] || vif[2] || '').includes('||')) return false;
  return (
    /v-(?:if|else-if)\s*=\s*"[^"]*(?:!\s*(?:isMpAlipay|isAlipay)\b|\b(?:isMpWeixin|isWeixin)\b|platform\s*!==?\s*'alipay'|entryChannel\s*===?\s*'WECHAT')/.test(
      line
    ) ||
    /v-(?:if|else-if)\s*=\s*'[^']*(?:!\s*(?:isMpAlipay|isAlipay)\b|\b(?:isMpWeixin|isWeixin)\b)/.test(
      line
    )
  );
}

export function checkTemplateLeak(sourceFiles) {
  const problems = [];
  for (const { rel, text } of sourceFiles || []) {
    if (!/\.vue$/i.test(rel)) continue;
    const stripped = stripForAlipayTemplate(text);
    const lines = stripped.split('\n');
    for (let i = 0; i < lines.length; i += 1) {
      const m = LEAK_RE.exec(lines[i]);
      if (!m) continue;
      if (isTemplateLineGuarded(lines[i])) continue;
      // {{ }} 表达式里的平台守卫死分支与脚本面同判据
      const idx = lines.slice(0, i).join('\n').length + (i ? 1 : 0) + m.index;
      if (isSourceGuarded(stripped, idx)) continue;
      problems.push(
        `${rel}:${i + 1} 支付宝端模板泄漏竞品字样「${m[0]}」——须条件编译排除、平台守卫分流或中性化文案`
      );
      break;
    }
  }
  return problems;
}

/** pages.json 标题面：条件编译裁剪后 navigationBarTitleText 不得含竞品字样。 */
export function checkTitleLeak(titleFiles) {
  const problems = [];
  for (const { rel, text } of titleFiles || []) {
    const lines = String(text || '').split('\n');
    const stack = [];
    lines.forEach((line, i) => {
      const directive = line.match(/#(ifdef|ifndef|endif)\b\s*(\S+)?/);
      if (directive && line.includes('//')) {
        if (directive[1] === 'endif') stack.pop();
        else {
          const cond = evalAlipayCondition(directive[2] || '');
          stack.push(directive[1] === 'ifdef' ? cond : !cond);
        }
        return;
      }
      if (!stack.every(Boolean)) return;
      const m = /"navigationBarTitleText"\s*:\s*"([^"]*)"/.exec(line);
      if (m && LEAK_RE.test(m[1])) {
        problems.push(`${rel}:${i + 1} 页面标题泄漏竞品字样「${m[1]}」——机审会扫标题，须按端分流`);
      }
    });
  }
  return problems;
}

// A8/A2：源码禁止字典直渲染支付渠道（必须走 pay-channel-label 收口）
const SOURCE_BANNED_RE = /\b(?:displayLabel|dictLabel)\(\s*['"]pay_channel['"]/;
// 唯一收口本身必须调字典再中性化，只豁免其精确路径的直渲染禁令；
// 脚本/模板泄漏扫描仍覆盖该文件（竞品字面量照样判红），同名文件在别处不豁免。
const PAY_CHANNEL_LABEL_REL = 'clients/consumer-mp/src/utils/pay-channel-label.ts';

// 防空扫阈值：正常 mp-alipay 产物有几十个 .axml，少于 8 视为产物残缺
const MIN_AXML = 8;
// 防空扫阈值（源码面）：真实扫描面是 consumer-mp src + 三个 shared 包 src，
// .vue/.ts 合计数百；只剩个位数文件 = 路径改错/扫描面塌陷，不得空扫判绿
// （2026-12-30 负向实证：删掉大半源码面后仅剩 1 个文件，旧判据仍返回空）。
const MIN_SOURCE_FILES = 8;

/**
 * 递归收集目录下指定扩展名文件。
 */
export function walk(dir, ext, out = []) {
  if (!existsSync(dir)) return out;
  for (const entry of readdirSync(dir, { withFileTypes: true })) {
    const full = join(dir, entry.name);
    if (entry.isDirectory()) {
      if (entry.name === 'node_modules') continue;
      walk(full, ext, out);
      continue;
    }
    if (ext.test(entry.name)) out.push(full);
  }
  return out;
}

function lineOf(text, index) {
  let line = 1;
  for (let i = 0; i < index; i += 1) if (text[i] === '\n') line += 1;
  return line;
}

/**
 * 纯判定：给已收集的 axml 内容数组 + app.json 文本，返回问题清单（空数组=绿）。
 * 抽纯函数供负向验证喂夹具，不起仓库文件。
 * @param {{axmls: {rel:string, text:string}[], appJson: string|null, hasDist: boolean}} input
 * @returns {string[]}
 */
export function checkLeak(input) {
  const problems = [];
  const {
    axmls,
    appJson,
    hasDist,
    jsFiles = [],
    jsonFiles = [],
    sourceFiles = [],
    titleFiles = []
  } = input;

  // 源码面零文件/文件过少 = 扫描面塌陷，fail-closed（不得空扫判绿）
  if (sourceFiles.length < MIN_SOURCE_FILES) {
    problems.push(
      `源码面扫描文件过少：仅 ${sourceFiles.length} 个（< ${MIN_SOURCE_FILES}，含 0 个文件情形）` +
        '——路径改错/扫描面塌陷时门禁必须红，不得空扫判绿'
    );
  }
  // 标题面零文件同理：pages.json/manifest.json 都没扫到时标题判据恒空转
  if (!titleFiles.length) {
    problems.push('标题面扫描到 0 个文件（pages.json/manifest.json 缺失时门禁必须红）');
  }
  // 源码脚本面普通竞品字面量（无产物/CI 也查，不依赖构建）
  problems.push(...checkSourceLeak(sourceFiles));
  // 模板面 + 标题面（CI 无产物时替代产物 .axml/app.json 面，不再 SKIP）
  problems.push(...checkTemplateLeak(sourceFiles));
  problems.push(...checkTitleLeak(titleFiles));

  // A8 源码面：无产物（CI）也要查——字典直渲染是源码缺陷，不依赖构建。
  for (const { rel, text } of sourceFiles) {
    if (rel.replaceAll('\\', '/') === PAY_CHANNEL_LABEL_REL) continue;
    const aliases = [
      ...text.matchAll(/\b(?:displayLabel|dictLabel)\s+as\s+([A-Za-z_$][\w$]*)/g)
    ].map((x) => x[1]);
    const aliasRe = aliases.length
      ? new RegExp(`\\b(?:${aliases.join('|')})\\(\\s*['"]pay_channel['"]`)
      : null;
    const m = SOURCE_BANNED_RE.exec(text) || (aliasRe ? aliasRe.exec(text) : null);
    if (m) {
      problems.push(
        `${rel}:${lineOf(text, m.index)} 字典直渲染 pay_channel（支付宝端会渲染竞品标签）——改走 utils/pay-channel-label 的 payChannelLabel`
      );
    }
  }

  if (!hasDist) {
    // 无产物：产物面跳过（调用方决定是否记绿），源码面问题照常返回。
    return problems;
  }

  if (axmls.length < MIN_AXML) {
    problems.push(
      `扫描到 ${axmls.length} 个 .axml（< ${MIN_AXML}）——产物残缺/路径改错时门禁必须红而不是静默绿`
    );
  }

  for (const { rel, text } of axmls) {
    const m = LEAK_RE.exec(text);
    if (m) {
      problems.push(
        `${rel}:${lineOf(text, m.index)} 支付宝端模板泄漏微信竞品字样「${m[0]}」——须用条件编译排除或按端分流`
      );
    }
  }

  if (appJson != null) {
    const m = LEAK_RE.exec(appJson);
    if (m) {
      problems.push(
        `app.json:${lineOf(appJson, m.index)} 标题/页面注册泄漏竞品字样「${m[0]}」——机审会扫 app.json 标题`
      );
    }
  }

  // A-8 产物 .json 面：页面级 defaultTitle 等标题在 pages/**/*.json，
  // 与 app.json 同为机审标题面，全量扫（app.json 已在上方单扫，此处跳过防重复报）。
  for (const { rel, text } of jsonFiles) {
    if (rel === 'app.json' || rel.endsWith('/app.json')) continue;
    const m = LEAK_RE.exec(text);
    if (m) {
      problems.push(
        `${rel}:${lineOf(text, m.index)} 页面标题（defaultTitle）泄漏竞品字样「${m[0]}」——机审会扫页面 json 标题，须按端分流标题`
      );
    }
  }

  // A8 产物 .js 面：高危短语无条件出现即红；字典条目/守卫死分支豁免（边界见文件头）。
  for (const { rel, text } of jsFiles) {
    JS_LEAK_RE.lastIndex = 0;
    let m;
    while ((m = JS_LEAK_RE.exec(text)) !== null) {
      const window = text.slice(Math.max(0, m.index - 400), m.index);
      if (JS_DICT_ENTRY_RE.test(window)) continue;
      if (isGuardedDeadBranch(text, m.index)) continue;
      problems.push(
        `${rel}:${lineOf(text, m.index)} 支付宝端 JS 无条件泄漏高危短语「${m[0]}」——须条件编译排除、平台守卫分流或中性化文案`
      );
      break; // 每文件报首处即可，避免压缩包刷屏
    }
  }

  return problems;
}

function main() {
  const arg = process.argv[2];
  const distDir = arg ? resolve(arg) : DEFAULT_DIST;
  const hasDist = existsSync(join(distDir, 'app.json'));

  if (arg && !hasDist) {
    console.error(`${TAG} FAIL: 显式传入的产物目录不存在 app.json：${distDir}`);
    process.exit(1);
  }
  // 源码面恒查（高危 21）：消费者端 src + 进支付宝包的 shared 包源码
  // （shared-uni/shared-dict/shared-rbac）。pay-channel-label 不整文件豁免——
  // 它的竞品词在注释（掩码后不判）与 unicode 转义正则里，源码面必须能扫它本身；
  // 仅字典直渲染禁令按精确路径豁免收口本身（见 PAY_CHANNEL_LABEL_REL）。
  const SOURCE_DIRS = [
    join(ROOT, 'clients', 'consumer-mp', 'src'),
    join(ROOT, 'packages', 'shared-uni', 'src'),
    join(ROOT, 'packages', 'shared-dict', 'src'),
    join(ROOT, 'packages', 'shared-rbac', 'src')
  ];
  const sourceFiles = SOURCE_DIRS.flatMap((dir) =>
    walk(dir, /\.(vue|ts)$/)
      .filter((p) => !/\.(test|spec)\.ts$/.test(p))
      .map((p) => ({
        rel: relative(ROOT, p).replaceAll('\\', '/'),
        text: readFileSync(p, 'utf8')
      }))
  );
  const titleFiles = [
    join(ROOT, 'clients', 'consumer-mp', 'src', 'pages.json'),
    join(ROOT, 'clients', 'consumer-mp', 'src', 'manifest.json')
  ]
    .filter((p) => existsSync(p))
    .map((p) => ({
      rel: relative(ROOT, p).replaceAll('\\', '/'),
      text: readFileSync(p, 'utf8')
    }));
  // 扫描面锚：每个源码根都必须扫到文件，塌陷即红（fail-closed）
  for (const dir of SOURCE_DIRS) {
    const relDir = relative(ROOT, dir).replaceAll('\\', '/');
    if (!sourceFiles.some((f) => f.rel.startsWith(`${relDir}/`))) {
      console.error(`${TAG} FAIL: 源码扫描根 ${relDir} 扫到 0 个文件（路径改错/塌陷）`);
      process.exit(1);
    }
  }
  if (!titleFiles.length) {
    console.error(`${TAG} FAIL: pages.json/manifest.json 标题面扫到 0 个文件`);
    process.exit(1);
  }

  if (!arg && !hasDist) {
    if (process.env.ALIPAY_LEAK_REQUIRE_DIST === '1') {
      console.error(
        `${TAG} FAIL: ALIPAY_LEAK_REQUIRE_DIST=1 但无 mp-alipay 产物（产物面 fail-closed）`
      );
      process.exit(1);
    }
    const problems = checkLeak({
      axmls: [],
      appJson: null,
      hasDist: false,
      sourceFiles,
      titleFiles
    });
    if (problems.length) {
      console.error(`${TAG} FAIL:\n  ${problems.join('\n  ')}\n`);
      process.exit(1);
    }
    console.log(
      `${TAG} OK（源码面）：${sourceFiles.length} 文件脚本+模板+标题零泄漏；产物面无 mp-alipay 产物未查（构建后重跑或设 ALIPAY_LEAK_REQUIRE_DIST=1）`
    );
    return;
  }

  const axmlFiles = walk(distDir, /\.axml$/).map((p) => ({
    rel: relative(ROOT, p).replaceAll('\\', '/'),
    text: readFileSync(p, 'utf8')
  }));
  const jsFiles = walk(distDir, /\.js$/).map((p) => ({
    rel: relative(ROOT, p).replaceAll('\\', '/'),
    text: readFileSync(p, 'utf8')
  }));
  // A-8：页面级 .json（defaultTitle）与 app.json 同扫
  const jsonFiles = walk(distDir, /\.json$/).map((p) => ({
    rel: relative(distDir, p).replaceAll('\\', '/'),
    text: readFileSync(p, 'utf8')
  }));
  const appJsonPath = join(distDir, 'app.json');
  const appJson = existsSync(appJsonPath) ? readFileSync(appJsonPath, 'utf8') : null;

  const problems = checkLeak({
    axmls: axmlFiles,
    appJson,
    hasDist: true,
    jsFiles,
    jsonFiles,
    sourceFiles,
    titleFiles
  });
  if (problems.length) {
    console.error(`${TAG} FAIL:\n  ${problems.join('\n  ')}\n`);
    process.exit(1);
  }
  console.log(
    `${TAG} OK：mp-alipay 产物 ${axmlFiles.length} 个 .axml + ${jsFiles.length} 个 .js + 页面 .json（defaultTitle）零竞品字样泄漏，源码 ${sourceFiles.length} 文件脚本+模板+标题零泄漏`
  );
}

// 被测试 import 时不执行主流程
if (process.argv[1] && resolve(process.argv[1]) === resolve(fileURLToPath(import.meta.url))) {
  main();
}
