#!/usr/bin/env node
/**
 * `check-ops-alert-escalation.mjs` 的负向夹具（S8③/S8④：改判据必须同批动夹具）。
 *
 * 🔴 为什么走沙箱：门禁顶层直接跑扫描（无 import.meta 守卫、无导出函数）⇒ import 会把整条
 * 门禁连着跑一遍，夹具失败时看到的是门禁报错而非本夹具断言。故拷入被校验文件 → 注入违规
 * → 门禁必红 → 还原 → 必绿 → 真实树零残留（与 verify-mp-payscore-authorize-params-gate 同法）。
 *
 * 🔴 为什么只拷这些文件：services/ 整树 394MB 不可整拷；门禁只直读 5 个文件
 * （OpsAlertDispatcher / SystemConfigService / OnCallRoster / AlertRuleView / 通道门禁），
 * 外加 E6 要 walk services/ 找 5 个升级类型字面量的出处。故只拷「门禁直读的 3 个 Java +
 * AlertRuleView + 通道门禁」+「含类型字面量的 6 个 main Java」。沙箱目录结构与真实树一致
 * （门禁按 ROOT=scripts/.. 推导相对路径）。
 *
 * 🔴 跑门禁副本一律走 `scripts/lib/async-spawn.mjs`（runAsync）：WorkBuddy 下同步子进程
 * （spawnSync/execFileSync）一律 EBUSY ⇒ status=null 会被误判成「全红」，假红与假绿同等危险。
 *
 *   node scripts/check-ops-alert-escalation.test.mjs
 */
import { createHash } from 'node:crypto';
import {
  cpSync,
  existsSync,
  mkdirSync,
  mkdtempSync,
  readFileSync,
  rmSync,
  writeFileSync
} from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { runAsync } from './lib/async-spawn.mjs';

const ROOT = join(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-ops-alert-escalation.test]';
const SVC = 'services/trade-service/src/main/java/com/aicabinet/trade/service';

/** 门禁直读文件 + E6 类型字面量出处（相对 root 的 POSIX 路径）。 */
const FILES = [
  'scripts/check-ops-alert-escalation.mjs',
  'scripts/check-ops-alert-channels.mjs',
  'clients/admin-vue/src/views/system/AlertRuleView.vue',
  `${SVC}/OpsAlertDispatcher.java`,
  `${SVC}/SystemConfigService.java`,
  'services/trade-service/src/main/resources/db/migration/V562__system_config_defaults_backfill.sql',
  `${SVC}/OnCallRoster.java`,
  // E6：5 个升级类型字面量散落在这几个 main 类里（沙箱缺了它们 E6 会假红）
  `${SVC}/DisputeSlaAlertService.java`,
  `${SVC}/PaymentService.java`,
  `${SVC}/OrderPaymentService.java`,
  `${SVC}/WeChatRefundReconciler.java`,
  `${SVC}/ProfitSharingReturnAlertService.java`,
  `${SVC}/OrderPayScoreService.java`,
  `${SVC}/SysDictBootstrap.java`
];
const INJECT = `${SVC}/OpsAlertDispatcher.java`;

function fail(m) {
  console.error(`${TAG} FAIL: ${m}`);
  process.exit(1);
}

/**
 * 在指定根目录下跑门禁副本（门禁按自身位置推导 ROOT，故必须跑该目录下的副本）。
 * 走 runAsync：status 永不为 null（spawn 失败记 spawnError + status=1，fail-closed）。
 */
async function runGate(cwd) {
  const gate = join(cwd, 'scripts', 'check-ops-alert-escalation.mjs');
  const r = await runAsync(process.execPath, [gate], { cwd, inheritStdio: false });
  if (r.spawnError) fail(`门禁副本起不来（spawn failed: ${r.spawnError}）：${gate}`);
  return { code: r.status, out: `${r.stdout}${r.stderr}` };
}

function md5(file) {
  return createHash('md5').update(readFileSync(file)).digest('hex');
}

// ── 0. 真实树当前必须绿（否则前置状态就不对） ──
const before = await runGate(ROOT);
if (before.code !== 0) fail(`真实树在注入前就不绿，无法做负向验证：\n${before.out}`);

// ── 1. 记录真实树 md5 基线（只管本夹具会碰/会读的文件） ──
const baseline = new Map();
for (const f of FILES) {
  const abs = join(ROOT, f);
  if (!existsSync(abs)) fail(`缺少被拷文件 ${f}（路径可能已变，需同步本夹具）`);
  baseline.set(f, md5(abs));
}

// ── 2. 建沙箱，拷入最小必要文件集 ──
const sandbox = mkdtempSync(join(tmpdir(), 'ops-alert-esc-neg-'));
try {
  for (const f of FILES) {
    const dst = join(sandbox, f);
    mkdirSync(dirname(dst), { recursive: true });
    cpSync(join(ROOT, f), dst);
  }
  // 沙箱基线必须绿：拷入的文件集要足以满足全部判据（含 E6 类型出处）
  const sbBase = await runGate(sandbox);
  if (sbBase.code !== 0) fail(`沙箱基线不绿（拷入文件集不足以满足判据）：\n${sbBase.out}`);

  // ── 3. 注入违规：OpsAlertDispatcher 追加硬编码 http(s) 地址（E5） ──
  const target = join(sandbox, INJECT);
  const original = readFileSync(target, 'utf8');
  const broken =
    original +
    '\n// 负向夹具注入：硬编码地址（E5）\n' +
    'class __NegFixture { static final String U = "https://hardcoded.example.com/hook"; }\n';
  if (broken === original) fail('注入失败：未能向 OpsAlertDispatcher 追加内容');
  writeFileSync(target, broken, 'utf8');

  // ── 4. 沙箱内门禁必须判红且指出硬编码地址 ──
  const during = await runGate(sandbox);
  if (during.code === 0) {
    fail(`🔴 门禁对注入的硬编码地址没有判红（恒绿）——判据无效：\n${during.out}`);
  }
  if (!/硬编码/.test(during.out)) {
    fail(`门禁虽判红但未指出硬编码地址，输出不精确：\n${during.out}`);
  }
  console.log(`${TAG} 注入态：门禁按预期判红并指出硬编码地址 ✔`);

  // ── 5. 还原沙箱 ⇒ 必须恢复绿 ──
  writeFileSync(target, original, 'utf8');
  const after = await runGate(sandbox);
  if (after.code !== 0) {
    fail(`还原后门禁仍判红（判据不可逆或沙箱被污染）：\n${after.out}`);
  }
  console.log(`${TAG} 还原态：门禁恢复绿 ✔`);

  // ── 5b. 注入违规二：白名单留空退回全类型升级（E11，夜间误呼） ──
  const brokenWhitelist = original.replace(
    /(configured == null \|\| configured\.isBlank\(\)\) \{\s*)return false;/,
    '$1return true;'
  );
  if (brokenWhitelist === original) fail('注入失败：未找到空白名单 fail-closed 分支');
  writeFileSync(target, brokenWhitelist, 'utf8');
  const duringWhitelist = await runGate(sandbox);
  if (duringWhitelist.code === 0 || !/白名单留空/.test(duringWhitelist.out)) {
    fail(`🔴 门禁对空白名单全类型升级没有判红（E11 恒绿）：\n${duringWhitelist.out}`);
  }
  console.log(`${TAG} 注入态二：门禁按预期判红并指出白名单留空 ✔`);
  writeFileSync(target, original, 'utf8');
  const afterWhitelist = await runGate(sandbox);
  if (afterWhitelist.code !== 0) fail(`还原二后门禁仍判红：\n${afterWhitelist.out}`);
} finally {
  try {
    rmSync(sandbox, { recursive: true, force: true });
  } catch (e) {
    console.warn(
      `${TAG} WARN 沙箱清理失败（best-effort，不改变已定版结果）：${sandbox}（${e?.message ?? e}）`
    );
  }
}

// ── 6. 真实树零残留断言（逐文件 md5 比对） ──
for (const [f, h] of baseline) {
  const abs = join(ROOT, f);
  if (!existsSync(abs)) fail(`真实树文件缺失：${f}`);
  if (md5(abs) !== h) fail(`真实树文件被改动（md5 不一致）：${f}`);
}
console.log(`${TAG} 真实树零残留：${baseline.size} 个文件 md5 全部一致 ✔`);

console.log(`${TAG} OK：门禁具备真实判红能力（注入红 → 还原绿 + 零残留）。`);
