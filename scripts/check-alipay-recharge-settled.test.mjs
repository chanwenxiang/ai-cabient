#!/usr/bin/env node
/**
 * `check-alipay-recharge-settled.mjs` 的负向夹具（铁律 4：新门禁必须证明「能红」）。
 *
 * 覆盖：
 *  ① 真实仓库当前必须绿；
 *  ② 解构里去掉 settled ⇒ 红；
 *  ③ 退回 `if (mode === 'live') { ... return; }` 早退 ⇒ 红；
 *  ④ 删掉 `if (!settled)` 分支 ⇒ 红；
 *  ⑤ `mode === 'live' ? A : B` 文案三元**不**误报；
 *  ⑥ 注释里的旧写法不误报（maskComments 生效）；
 *  ⑦ 调用点被改名（数量不足）⇒ 防空转红。
 *
 *   node scripts/check-alipay-recharge-settled.test.mjs
 */
import { readFileSync, readdirSync, statSync } from 'node:fs';
import { dirname, join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { checkRechargeSettled } from './check-alipay-recharge-settled.mjs';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-alipay-recharge-settled.test]';
let checks = 0;

function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}

function walk(dir, out = []) {
  for (const name of readdirSync(dir)) {
    const full = join(dir, name);
    if (statSync(full).isDirectory()) {
      if (name === 'node_modules' || name === 'dist') continue;
      walk(full, out);
      continue;
    }
    if (!/\.(vue|ts)$/.test(name)) continue;
    if (/\.(test|spec)\.ts$/.test(name)) continue;
    out.push(full);
  }
  return out;
}

function realEntries() {
  return walk(join(ROOT, 'clients', 'consumer-mp', 'src')).map((full) => ({
    rel: relative(ROOT, full).replaceAll('\\', '/'),
    source: readFileSync(full, 'utf8')
  }));
}

const base = realEntries();
const drawer = base.find((e) => e.rel.endsWith('components/open-prep-drawer.vue'));
assert(!!drawer, '找不到 open-prep-drawer.vue（夹具依赖真实文件）');

function mutate(rel, fn) {
  return base.map((e) => (e.rel === rel ? { ...e, source: fn(e.source) } : e));
}

// ① 真实仓库当前必须绿
{
  const { failures, callSites } = checkRechargeSettled(base);
  assert(failures.length === 0, `真实仓库应通过，却报：${failures.join(' | ')}`);
  assert(callSites >= 3, `真实仓库应有 ≥3 个调用点，实际 ${callSites}`);
}

// ② 解构里去掉 settled ⇒ 红
{
  const broken = mutate(drawer.rel, (s) =>
    s.replace(
      'const { mode, settled } = await runAlipayRecharge(',
      'const { mode } = await runAlipayRecharge('
    )
  );
  const { failures } = checkRechargeSettled(broken);
  assert(
    failures.some((f) => f.includes('解构了 settled')),
    `去掉 settled 应报红，实际：${failures.join(' | ') || '（无）'}`
  );
}

// ③ 退回 if (mode === 'live') 早退 ⇒ 红
{
  const broken = mutate(drawer.rel, (s) => s.replace('if (!settled) {', "if (mode === 'live') {"));
  const { failures } = checkRechargeSettled(broken);
  assert(
    failures.some((f) => f.includes("mode === 'live'")),
    `退回 mode === 'live' 早退应报红，实际：${failures.join(' | ') || '（无）'}`
  );
}

// ④ 删掉 if (!settled) 分支 ⇒ 红
{
  const broken = mutate(drawer.rel, (s) => s.replace('if (!settled) {', 'if (false) {'));
  const { failures } = checkRechargeSettled(broken);
  assert(
    failures.some((f) => f.includes('if (!settled) 分支')),
    `删掉 if (!settled) 应报红，实际：${failures.join(' | ') || '（无）'}`
  );
}

// ⑤ 文案三元不误报
{
  const { failures } = checkRechargeSettled(base);
  assert(
    !failures.some((f) => f.includes("mode === 'live'")),
    `mode === 'live' ? A : B 的文案三元不得误报：${failures.join(' | ')}`
  );
}

// ⑥ 注释里的旧写法不误报
{
  const commented = mutate(
    drawer.rel,
    (s) =>
      `${s}\n// 历史实现：if (mode === 'live') { return; }\n/* const { mode } = await runAlipayRecharge(x, y); */\n`
  );
  const { failures } = checkRechargeSettled(commented);
  assert(failures.length === 0, `注释里的旧写法不应报红：${failures.join(' | ')}`);
}

// ⑦ 调用点被改名 ⇒ 防空转红
{
  const renamed = base.map((e) => ({
    ...e,
    source: e.source.replaceAll('runAlipayRecharge(', 'runAlipayRechargeV2(')
  }));
  const { failures } = checkRechargeSettled(renamed);
  assert(
    failures.some((f) => f.includes('防空转')),
    `调用点改名应触发防空转红，实际：${failures.join(' | ') || '（无）'}`
  );
}

console.log(`${TAG} OK：${checks} 项断言全过（真实仓库绿 + 6 种破坏/边界均被点名）`);
