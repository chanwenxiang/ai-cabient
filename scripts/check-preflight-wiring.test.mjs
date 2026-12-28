#!/usr/bin/env node
/**
 * `check-preflight-wiring.mjs` 的 sibling 负向夹具（S8③：判据改动必须同批带夹具）。
 *
 * 判据逻辑是纯函数 `evaluatePreflightWiring`，这里用合成源码逐条证明它**能红**：
 *   - 缺 runMpTypeCheck('<端>') / runClientUnitTests('<端>') 调用
 *   - 调用被挪进 `if (full)` 块
 *   - 函数体退化成只打印（无 run(/vue-tsc/vitest.mjs/'run'）
 *   - 注释里的调用语句不算数
 *
 *   node scripts/check-preflight-wiring.test.mjs
 */
import { evaluatePreflightWiring } from './check-preflight-wiring.mjs';

const TAG = '[check-preflight-wiring.test]';
let checks = 0;
function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}

const MP = ['consumer-mp', 'merchant-mp'];
const VITEST = ['admin-vue', 'consumer-mp', 'merchant-mp'];

const GOOD = `
function runMpTypeCheck(mp) {
  const bin = resolve(cwd, 'node_modules/vue-tsc/bin/vue-tsc.js');
  run(mp + ' type-check', node, [bin, '--noEmit'], { cwd });
}
function runClientUnitTests(client) {
  const bin = resolve(cwd, 'node_modules/vitest/vitest.mjs');
  run(client + ' unit tests', node, [bin, 'run'], { cwd });
}
runMpTypeCheck('consumer-mp');
runMpTypeCheck('merchant-mp');
runClientUnitTests('admin-vue');
runClientUnitTests('consumer-mp');
runClientUnitTests('merchant-mp');
if (full) {
  console.log('extra');
}
`;

function evalSrc(src) {
  return evaluatePreflightWiring({ src, mpDirs: MP, vitestClients: VITEST });
}

// 1) 合规样本 ⇒ 零违规
{
  const p = evalSrc(GOOD);
  assert(p.length === 0, `合规样本应绿，实际：${p.join(' | ')}`);
}

// 2) 缺一端 vitest 调用（2026-12-28 的真实形态）⇒ 红
{
  const src = GOOD.replace("runClientUnitTests('admin-vue');", '');
  const p = evalSrc(src);
  assert(p.length === 1, `缺 admin-vue 单测调用应红，实际 ${p.length}`);
  assert(p[0].includes("runClientUnitTests('admin-vue')"), `红因应点名缺失端：${p[0]}`);
}

// 3) 缺一端 type-check 调用 ⇒ 红
{
  const src = GOOD.replace("runMpTypeCheck('consumer-mp');", '');
  const p = evalSrc(src);
  assert(p.length === 1, `缺 consumer-mp type-check 调用应红，实际 ${p.length}`);
  assert(p[0].includes("runMpTypeCheck('consumer-mp')"), `红因应点名缺失端：${p[0]}`);
}

// 4) 调用写进注释不算数（注释必须先剥离）⇒ 红
{
  const src = GOOD.replace(
    "runClientUnitTests('merchant-mp');",
    "// runClientUnitTests('merchant-mp');"
  );
  const p = evalSrc(src);
  assert(p.length === 1, `注释里的调用应无效，实际 ${p.length}`);
  assert(p[0].includes("runClientUnitTests('merchant-mp')"), `红因应点名缺失端：${p[0]}`);
}

// 5) 单测调用被挪进 if (full) 块 ⇒ 红
{
  const src = GOOD.replace(
    "runClientUnitTests('merchant-mp');",
    "if (full) {\n  runClientUnitTests('merchant-mp');\n}"
  );
  const p = evalSrc(src);
  assert(p.length === 1, `调用在 if (full) 内应红，实际 ${p.length}`);
  assert(p[0].includes('if (full)'), `红因应点名 if (full)：${p[0]}`);
}

// 6) type-check 调用被挪进 if (full) 块 ⇒ 红
{
  const src = GOOD.replace(
    "runMpTypeCheck('consumer-mp');",
    "if (full) {\n  runMpTypeCheck('consumer-mp');\n}"
  );
  const p = evalSrc(src);
  assert(p.length === 1, `type-check 调用在 if (full) 内应红，实际 ${p.length}`);
  assert(p[0].includes('if (full)'), `红因应点名 if (full)：${p[0]}`);
}

// 7) 单测函数体退化成只打印（无 run(）⇒ 红
{
  const src = GOOD.replace(
    "  run(client + ' unit tests', node, [bin, 'run'], { cwd });",
    '  console.log(bin);'
  );
  const p = evalSrc(src);
  assert(
    p.some((m) => m.includes('run( 调用')),
    `只打印应报无 run(，实际：${p.join(' | ')}`
  );
  assert(
    p.some((m) => m.includes('run 子命令')),
    `无 'run' 子命令也应报红，实际：${p.join(' | ')}`
  );
}

// 8) 单测函数体换成别的测试器（无 vitest.mjs）⇒ 红
{
  const src = GOOD.replace('node_modules/vitest/vitest.mjs', 'node_modules/jest/bin/jest.js');
  const p = evalSrc(src);
  assert(
    p.some((m) => m.includes('vitest.mjs')),
    `非 vitest.mjs 应红，实际：${p.join(' | ')}`
  );
}

// 9) type-check 函数体缺 vue-tsc ⇒ 红
{
  const src = GOOD.replace('node_modules/vue-tsc/bin/vue-tsc.js', 'node_modules/tsc/bin/tsc.js');
  const p = evalSrc(src);
  assert(
    p.some((m) => m.includes('vue-tsc')),
    `缺 vue-tsc 应红，实际：${p.join(' | ')}`
  );
}

// 10) 整个 runClientUnitTests 函数被删 ⇒ 红
{
  const src = GOOD.replace(/function runClientUnitTests\(client\) \{[\s\S]*?\n\}/, '');
  const p = evalSrc(src);
  assert(
    p.some((m) => m.includes('找不到 `function runClientUnitTests`')),
    `函数缺失应红，实际：${p.join(' | ')}`
  );
}

console.log(`${TAG} OK：${checks} 项断言全过`);
