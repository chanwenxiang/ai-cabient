#!/usr/bin/env node
/**
 * 门禁：两棵小程序树都不得把「错误对象的消息」直接丢给 toast。
 *
 * 背景（MA-580，2026-12-11 商户端补审）：消息页 load 失败 `showError(e.message)`，
 * 而共享 toast（`shared-uni/notify.ts#showAppToast`）对 >20 字的文案会截成 19 字 + 省略号，
 * 后端的业务驳回理由（实名/仲裁指引/距离说明等 50 字级）商户只能看到半句。
 * 商户端 43 处、消费端 22 处已批量改为 `showLongError`（≤20 字仍 toast、更长走 modal 全文）。
 *
 * 判据：`showError(<首个实参>)` 的首个实参里出现 `.message` ⇒ 红。
 *   - 覆盖直接形态 `showError(e.message)` 与三元形态
 *     `showError(e instanceof Error ? e.message : '加载失败')`；
 *   - 参数用括号配平提取（prettier 会把长调用折行，按行截取会漏判）。
 *
 * 刻意不判红（边界，别把它当成这类缺口的全覆盖）：
 *   - `showError(someState.value)`：状态里可能装着服务端长文案，但无法静态判定长度，
 *     且这类调用大量存在、多为本地固定文案 ⇒ 判红会退化成噪声。靠 code review 兜。
 *   - 固定字面量 / 模板串（如 `` showError(`无${x}权限`) ``）：长度可控，本来就该 toast。
 *
 * 用法：
 *   node scripts/check-mp-error-toast-truncation.mjs              # 扫真实仓库
 *   node scripts/check-mp-error-toast-truncation.mjs --self-test  # 真实文件注入，证明能红
 */
import { readFileSync, readdirSync, statSync } from 'node:fs';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';

const TAG = '[check-mp-error-toast-truncation]';
const ROOT = join(dirname(fileURLToPath(import.meta.url)), '..');
const TREES = ['clients/merchant-mp/src', 'clients/consumer-mp/src'];
/** 自测读文件用的基准树（两份源码结构对称，取商户端即可） */
const MP_SRC = join(ROOT, TREES[0]);

/** 从 `(` 位置起做括号配平，返回参数字符串（去掉注释影响由调用方保证）。 */
export function firstArgOf(src, openParenIdx) {
  let depth = 0;
  for (let i = openParenIdx; i < src.length; i++) {
    const ch = src[i];
    if (ch === '(') depth++;
    else if (ch === ')') {
      depth--;
      if (depth === 0) return src.slice(openParenIdx + 1, i);
    }
  }
  return null;
}

/**
 * 找出一个文件里所有「showError 首参含 .message」的调用。
 * @param {string} src 源码
 * @returns {string[]} 命中的首参（截断展示）
 */
export function findOffenders(src) {
  const out = [];
  for (const m of src.matchAll(/\bshowError\s*\(/g)) {
    const open = m.index + m[0].length - 1;
    const arg = firstArgOf(src, open);
    if (!arg) continue;
    // 只取首个实参（顶层逗号前）：第二个参数是 duration，不含 .message
    let depth = 0;
    let end = arg.length;
    for (let i = 0; i < arg.length; i++) {
      const ch = arg[i];
      if (ch === '(' || ch === '{' || ch === '[') depth++;
      else if (ch === ')' || ch === '}' || ch === ']') depth--;
      else if (ch === ',' && depth === 0) {
        end = i;
        break;
      }
    }
    const first = arg.slice(0, end);
    if (/\.message\b/.test(first)) out.push(first.trim().replace(/\s+/g, ' ').slice(0, 90));
  }
  return out;
}

function walk(d, out = []) {
  for (const e of readdirSync(d)) {
    const p = join(d, e);
    const s = statSync(p);
    if (s.isDirectory()) walk(p, out);
    else if (/\.(vue|ts)$/.test(p) && !/\.test\.ts$/.test(p)) out.push(p);
  }
  return out;
}

function selfTest() {
  const cases = [];
  const read = (rel) => readFileSync(join(MP_SRC, rel), 'utf8');
  const readConsumer = (rel) => readFileSync(join(ROOT, TREES[1], rel), 'utf8');

  // 正例：已批量改造后的真实文件必须绿
  cases.push(['已修：messages 页面', read('pages/messages/messages.vue'), 0]);
  cases.push(['已修：pricing 页面（409 冲突仍用短 toast）', read('pages/pricing/pricing.vue'), 0]);
  cases.push([
    '已修：useHomeWorkbench（去 slice 截断）',
    read('composables/useHomeWorkbench.ts'),
    0
  ]);
  cases.push(['已修：consumer mine 页面', readConsumer('pages/mine/mine.vue'), 0]);
  cases.push(['已修：consumer dispute-evidence', readConsumer('utils/dispute-evidence.ts'), 0]);

  // 反例：真实文件注入
  const messages = read('pages/messages/messages.vue');
  cases.push([
    '注入：messages 改回 showError(e.message)',
    messages.replace(
      /showLongError\(e, '加载失败'\)/,
      "showError(e instanceof Error ? e.message : '加载失败')"
    ),
    1
  ]);
  cases.push([
    '注入：consumer mine 改回 showError(e.message)',
    readConsumer('pages/mine/mine.vue').replace(
      /showLongError\(e, '昵称保存失败'\)/,
      "showError(e instanceof Error ? e.message : '昵称保存失败')"
    ),
    1
  ]);
  cases.push([
    '合成：跨行折行的三元调用也要抓到',
    '<script setup lang="ts">\nconst f = (e) => {\n  showError(\n    e instanceof Error\n      ? e.message\n      : \'加载失败\'\n  );\n};\n</script>',
    1
  ]);
  cases.push([
    '合成：固定字面量不判红',
    '<script setup lang="ts">\nconst f = () => showError(\'无导出权限\');\n</script>',
    0
  ]);

  let failed = 0;
  for (const [name, src, expect] of cases) {
    const hits = findOffenders(src);
    const ok = hits.length === expect;
    if (!ok) failed++;
    console.log(
      `${ok ? '✓' : '✗'} ${name} —— 期望 ${expect} 处，实得 ${hits.length} 处` +
        (hits.length ? `\n    ${hits[0]}` : '')
    );
  }
  if (failed) {
    console.error(`${TAG} self-test 失败：${failed} 例不符（门禁判据与实现漂移）`);
    process.exit(1);
  }
  console.log(`${TAG} self-test 通过（${cases.length} 例，含真实文件注入）`);
}

if (process.argv.includes('--self-test')) {
  selfTest();
  process.exit(0);
}

if (!statSync(MP_SRC, { throwIfNoEntry: false })) {
  console.error(`${TAG} 范围失效：${MP_SRC} 不存在`);
  process.exit(1);
}
const files = walk(MP_SRC);
if (files.length === 0) {
  console.error(`${TAG} 范围失效：src 下没有任何 .ts/.vue，门禁已失效`);
  process.exit(1);
}
const problems = [];
let scanned = 0;
for (const tree of TREES) {
  const dir = join(ROOT, tree);
  if (!statSync(dir, { throwIfNoEntry: false })) {
    console.error(`${TAG} 范围失效：${tree} 不存在`);
    process.exit(1);
  }
  const files = walk(dir);
  if (files.length === 0) {
    console.error(`${TAG} 范围失效：${tree} 下没有任何 .ts/.vue，门禁已失效`);
    process.exit(1);
  }
  scanned += files.length;
  for (const f of files) {
    const hits = findOffenders(readFileSync(f, 'utf8'));
    const rel = f.slice(ROOT.length + 1).replace(/\\/g, '/');
    for (const h of hits) {
      problems.push(
        `${rel}: showError(${h}) —— 服务端长文案会被 toast 截成 19 字，改用 showLongError`
      );
    }
  }
}
if (problems.length) {
  console.error(`${TAG} 发现 ${problems.length} 处「错误消息直塞 toast」：`);
  for (const p of problems) console.error(`  - ${p}`);
  process.exit(1);
}
console.log(`${TAG} OK：${scanned} 个文件，无「错误对象消息直塞 toast」（边界见文件头）`);
