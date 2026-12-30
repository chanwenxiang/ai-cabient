#!/usr/bin/env node
/**
 * `check-mp-scoped-hash.mjs` 的负向夹具（MA-280 / S8③）。
 *
 *   node scripts/check-mp-scoped-hash.test.mjs
 */
import {
  copyFileSync,
  existsSync,
  mkdirSync,
  mkdtempSync,
  readFileSync,
  renameSync,
  rmSync,
  writeFileSync
} from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { runAsync } from './lib/async-spawn.mjs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import {
  BUILD_HOOKS,
  BUILD_HOOK_TARGETS,
  countTemplates,
  findScopedHashMismatches,
  missingBuildHooks
} from './check-mp-scoped-hash.mjs';

const TAG = '[check-mp-scoped-hash.test]';
let checks = 0;
function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}
const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const GATE = resolve(ROOT, 'scripts/check-mp-scoped-hash.mjs');

const goodHook =
  'uni build -p mp-weixin && node ../../scripts/check-mp-scoped-hash.mjs dist/build/mp-weixin';
const goodAlipayHook =
  'uni build -p mp-alipay && node ../../scripts/check-mp-scoped-hash.mjs dist/build/mp-alipay';
const goodScripts = { 'build:mp-weixin': goodHook, 'build:mp-alipay': goodAlipayHook };

// 🔴 check-gate-runtime-hygiene：Windows 下递归 spawn 同 exe 会 EBUSY，
// 同步子进程会把「根本没跑起来」记成「全红」⇒ 一律走 async-spawn。
async function runGate(args, env = {}) {
  const r = await runAsync(process.execPath, [GATE, ...args], { cwd: ROOT, env });
  if (r.status !== 0) {
    const err = new Error(`exit=${r.status}: ${r.stderr}`);
    err.stderr = r.stderr;
    err.stdout = r.stdout;
    throw err;
  }
  return r.stdout;
}

// 1) 两侧都内嵌产物级检查 ⇒ 无缺失
{
  const missing = missingBuildHooks(() => ({ scripts: goodScripts }));
  assert(missing.length === 0, `接线齐全却报缺失：${missing.join(',')}`);
  assert(BUILD_HOOK_TARGETS.length === 2, '必须同时盯住 consumer 与 merchant 两侧');
  assert(BUILD_HOOKS.length === 3, '必须同时盯住 consumer 微信/支付宝与 merchant 微信三条构建');
}

// 2) 少一侧 / 脚本被改成不带产物路径 ⇒ 必须报缺失（这是 MA-280 的护栏）
{
  const missing = missingBuildHooks((rel) => ({
    scripts: {
      ...goodScripts,
      'build:mp-weixin': rel.includes('merchant') ? 'uni build -p mp-weixin' : goodHook
    }
  }));
  assert(
    missing.length === 1 && missing[0].includes('merchant'),
    `只删商户侧应报 1 条：${missing}`
  );
  const noPath = missingBuildHooks(() => ({
    scripts: {
      'build:mp-weixin': 'node ../../scripts/check-mp-scoped-hash.mjs',
      'build:mp-alipay': 'node ../../scripts/check-mp-scoped-hash.mjs'
    }
  }));
  assert(noPath.length === 3, `没带产物路径应三条构建都报：${noPath}`);
  // 支付宝构建单独删掉内嵌检查 ⇒ 必须点名 build:mp-alipay（防 dist 过期无人发现的护栏）
  const noAlipay = missingBuildHooks(() => ({
    scripts: { 'build:mp-weixin': goodHook, 'build:mp-alipay': 'uni build -p mp-alipay' }
  }));
  assert(
    noAlipay.length === 1 && noAlipay[0].includes('build:mp-alipay'),
    `只删支付宝侧应报 1 条且点名：${noAlipay}`
  );
}

// 3) 真仓面：三条 release 构建都必须内嵌检查
{
  const missing = missingBuildHooks((rel) => JSON.parse(readFileSync(resolve(ROOT, rel), 'utf8')));
  assert(missing.length === 0, `真仓面接线缺失：${missing.join(',')}`);
}

// 4) CI 干净检出（无产物）：不再默默 SKIP，必须输出「已验接线」
// 2026-12-30 gate-root-env-ban：不再用环境变量改产物根复刻无产物；把门禁
// 本体与两端 package.json 按仓内相对结构复制进沙箱后无参 spawn 副本
// （副本仓根即沙箱，默认产物目录全不存在 ⇒ 走无产物验接线分支）。
{
  const sb = mkdtempSync(join(tmpdir(), 'mp-scoped-hash-clean-'));
  let out;
  try {
    mkdirSync(join(sb, 'scripts'), { recursive: true });
    copyFileSync(GATE, join(sb, 'scripts/check-mp-scoped-hash.mjs'));
    for (const rel of BUILD_HOOK_TARGETS) {
      mkdirSync(join(sb, dirname(rel)), { recursive: true });
      copyFileSync(resolve(ROOT, rel), join(sb, rel));
    }
    const r = await runAsync(process.execPath, [join(sb, 'scripts/check-mp-scoped-hash.mjs')], {
      cwd: sb,
      env: {}
    });
    assert(r.status === 0, `无产物沙箱应绿，exit=${r.status}：${r.stderr}`);
    out = r.stdout;
  } finally {
    try {
      rmSync(sb, { recursive: true, force: true });
    } catch (e) {
      console.warn(
        `${TAG} WARN 沙箱清理失败（best-effort，不改变已定版结果）：${sb}（${e?.message ?? e}）`
      );
    }
  }
  assert(
    /已验 consumer\/merchant/.test(out) && /build:mp-alipay/.test(out),
    `无产物时没有验接线：${out}`
  );
  assert(!/SKIP/.test(out), `无产物时不许再 SKIP 冒充判过：${out}`);
}

// 5) 负向：显式传了产物路径却不存在 ⇒ 必须红（构建失败不许判绿）
{
  let red = false;
  try {
    await runGate(['__no_such_artifact_dir__'], {});
  } catch (e) {
    red = true;
    assert(/构建没产出|不得判绿/.test(String(e.stderr || '')), `报错文案不对：${e.stderr}`);
  }
  assert(red, '显式路径不存在时竟然 exit 0');
}

// 6) 支付宝 axml/acss 配对：同哈希绿、哈希不一致红、无 acss 红、空目录计数为 0
{
  const dir = mkdtempSync(join(tmpdir(), 'mp-scoped-hash-'));
  try {
    writeFileSync(join(dir, 'page.axml'), '<view class="x data-v-aaaa1111"/>', 'utf8');
    writeFileSync(join(dir, 'page.acss'), '.x.data-v-aaaa1111{color:red}', 'utf8');
    assert(countTemplates(dir) === 1, 'axml 应计入模板数');
    assert(findScopedHashMismatches(dir).length === 0, 'axml/acss 同哈希应绿');
    writeFileSync(join(dir, 'page.acss'), '.x.data-v-bbbb2222{color:red}', 'utf8');
    const bad = findScopedHashMismatches(dir);
    assert(
      bad.length === 1 && bad[0].missing.includes('aaaa1111'),
      `axml/acss 哈希不一致应红：${JSON.stringify(bad)}`
    );
    {
      const acssPath = join(dir, 'page.acss');
      if (existsSync(acssPath)) renameSync(acssPath, `${acssPath}.aside-0`);
    }
    const noStyle = findScopedHashMismatches(dir);
    assert(
      noStyle.length === 1 && noStyle[0].missing[0].includes('acss missing'),
      `有 axml 无 acss 应红：${JSON.stringify(noStyle)}`
    );
  } finally {
    try {
      rmSync(dir, { recursive: true, force: true });
    } catch (e) {
      console.warn(
        `${TAG} WARN 沙箱清理失败（best-effort，不改变已定版结果）：${dir}（${e?.message ?? e}）`
      );
    }
  }
}

console.log(`${TAG} OK：${checks} 项断言全过`);
