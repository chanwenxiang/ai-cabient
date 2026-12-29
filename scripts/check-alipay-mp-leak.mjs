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
 *     - 无产物（CI 干净检出，不构建小程序）：跳过并 exit 0（对齐 check-mp-release-bundle
 *       的「聚合链无产物就跳过」——CI 不构建，硬红会把「没产物」误报成「有泄漏」）；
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
const SOURCE_GUARD_RES = [
  ...JS_DEAD_BRANCH_RES,
  /\bplatform\s*!==?\s*['"]alipay['"][^;{}]*$/,
  /\bplatform\s*===?\s*['"]weixin['"][^;{}]*$/,
  /\b(?:entryChannel|channel)(?:\.value)?\s*===?\s*['"]WECHAT['"][^;{}]*$/,
  /!\s*\b(?:isMpAlipay|isAlipay)\b[^;{}]*$/,
  /\b(?:isMpWeixin|isWeixin)\b\s*(?:\?|&&)[^;{}]*$/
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

/** 源码脚本面纯判定：普通竞品字面量（条件编译/注释/守卫/字典豁免后）即红。 */
export function checkSourceLeak(sourceFiles) {
  const problems = [];
  for (const { rel, text } of sourceFiles || []) {
    const stripped = stripForAlipaySource(text, rel);
    SOURCE_LEAK_RE.lastIndex = 0;
    let m;
    while ((m = SOURCE_LEAK_RE.exec(stripped)) !== null) {
      if (isSourceGuarded(stripped, m.index)) continue;
      problems.push(
        `${rel}:${lineOf(stripped, m.index)} 支付宝端脚本泄漏竞品字样「${m[0]}」——须条件编译排除、平台/渠道守卫分流、中性化文案或 Unicode 转义`
      );
      break;
    }
  }
  return problems;
}

// A8/A2：源码禁止字典直渲染支付渠道（必须走 pay-channel-label 收口）
const SOURCE_BANNED_RE = /\b(?:displayLabel|dictLabel)\(\s*['"]pay_channel['"]/;

// 防空扫阈值：正常 mp-alipay 产物有几十个 .axml，少于 8 视为产物残缺
const MIN_AXML = 8;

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
  const { axmls, appJson, hasDist, jsFiles = [], jsonFiles = [], sourceFiles = [] } = input;

  // 源码脚本面普通竞品字面量（无产物/CI 也查，不依赖构建）
  problems.push(...checkSourceLeak(sourceFiles));

  // A8 源码面：无产物（CI）也要查——字典直渲染是源码缺陷，不依赖构建。
  for (const { rel, text } of sourceFiles) {
    const m = SOURCE_BANNED_RE.exec(text);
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
  // A8 源码面恒查（CI 无产物也查字典直渲染）；产物面无产物才跳过。
  const srcDir = join(ROOT, 'clients', 'consumer-mp', 'src');
  const sourceFiles = walk(srcDir, /\.(vue|ts)$/)
    .filter((p) => !/\.test\.ts$/.test(p) && !p.endsWith('pay-channel-label.ts'))
    .map((p) => ({
      rel: relative(ROOT, p).replaceAll('\\', '/'),
      text: readFileSync(p, 'utf8')
    }));

  if (!arg && !hasDist) {
    const problems = checkLeak({ axmls: [], appJson: null, hasDist: false, sourceFiles });
    if (problems.length) {
      console.error(`${TAG} FAIL:\n  ${problems.join('\n  ')}\n`);
      process.exit(1);
    }
    console.log(
      `${TAG} SKIP 产物面：无 mp-alipay 产物（CI 不构建小程序）；源码面 ${sourceFiles.length} 文件零字典直渲染`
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
    sourceFiles
  });
  if (problems.length) {
    console.error(`${TAG} FAIL:\n  ${problems.join('\n  ')}\n`);
    process.exit(1);
  }
  console.log(
    `${TAG} OK：mp-alipay 产物 ${axmlFiles.length} 个 .axml + ${jsFiles.length} 个 .js + 页面 .json（defaultTitle）零竞品字样泄漏，源码零字典直渲染`
  );
}

// 被测试 import 时不执行主流程
if (process.argv[1] && resolve(process.argv[1]) === resolve(fileURLToPath(import.meta.url))) {
  main();
}
