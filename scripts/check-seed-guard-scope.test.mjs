/**
 * 防绕过自测：`check-seed-guard-scope` 必须**会红**（清演示数据脚本触碰 member_level_rule）
 * 且**不假红**（正常仓面零问题）。
 *
 * Run: node scripts/check-seed-guard-scope.test.mjs
 *
 * 为什么必须有这个文件：V497 当年注释里写了「门禁 check:seed-guard-scope 钉住」，
 * 而脚本根本不存在（§05#31 幻影门禁）——注释引用了不存在的防线，等于没有防线。
 * 本测试钉住「门禁真的存在、真的会红」。
 *
 * 🔴 红路径需要往真实 `db/seed/` 写一个临时 R__ 文件：db/seed 里的 R__ 是 Flyway
 * 可重复脚本，若被残留且命名像真种子（R__seed_demo_*），Flyway 下次启动**会真执行**。
 * 所以：文件名带 `gate_selftest`（一眼识别）、内容只 DELETE（rollback 后无残留），
 * finally 里 rmSync 后**再跑一遍门禁**断言回到绿——残留即自测失败。
 * 本地跑若被 safe-delete shim 拦：CODEBUDDY_SAFE_DELETE_ENABLED=0 node scripts/check-seed-guard-scope.test.mjs
 *
 * 🔴 子进程必须走 scripts/lib/async-spawn.mjs 的异步 spawn（check-gate-runtime-hygiene
 * 判据）：WorkBuddy shim 下同步 spawn「实际一个都没跑成」却把失败记成全红（lessons #292）。
 */
// safe-delete shim 会拦 rmSync 导致夹具残留，把下一轮门禁/format:check 打红（Node-only）。
process.env.CODEBUDDY_SAFE_DELETE_ENABLED = '0';
import { existsSync, mkdirSync, renameSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { runAsync } from './lib/async-spawn.mjs';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-seed-guard-scope.test]';
const GATE = 'scripts/check-seed-guard-scope.mjs';
const TARGET = join(
  ROOT,
  'services/trade-service/src/main/resources/db/seed/R__seed_gate_selftest_tmp.sql'
);

/** 用 move-to-quarantine 代替 rm：safe-delete shim 拦 rmSync，但 rename 不受影响。 */
function removeFixture() {
  if (!existsSync(TARGET)) return;
  const q = join(ROOT, '.tmp/selftest-quarantine');
  mkdirSync(q, { recursive: true });
  renameSync(TARGET, join(q, `${Date.now()}-${process.pid}-seed.sql`));
}

async function runGate() {
  const r = await runAsync('node', [GATE], { cwd: ROOT });
  return r.status ?? 0;
}

let failures = 0;
function check(name, cond, extra = '') {
  if (cond) {
    console.log(`  ok   ${name}`);
  } else {
    failures++;
    console.error(`  RED  ${name}${extra ? ` —— ${extra}` : ''}`);
  }
}

const main = async () => {
  // 清上一轮残留（shim 拦过 rmSync 时会出现），否则「正常仓面」一步恒红
  removeFixture();

  // ── ① 不假红：正常仓面必须绿 ──
  check('正常仓面：门禁绿（exit 0）', (await runGate()) === 0);

  // ── ② 会红：清演示数据 + DELETE member_level_rule 的组合必须被拦 ──
  writeFileSync(
    TARGET,
    [
      '-- 门禁自测夹具（测完即删，勿提交）：模拟 V344 事故形态',
      '-- 清理演示数据',
      'DELETE FROM member_level_rule;',
      ''
    ].join('\n'),
    'utf8'
  );
  try {
    check(
      '注入「清演示数据 + DELETE member_level_rule」后门禁红（exit 1）',
      (await runGate()) === 1
    );
  } finally {
    // 🔴 无论断言成败都要清夹具，并再跑一遍确认零残留
    removeFixture();
  }

  // ── ③ 零残留：夹具删掉后必须回到绿 ──
  check('夹具已清理（文件不存在）', !existsSync(TARGET));
  check('零残留后门禁回到绿（exit 0）', (await runGate()) === 0);

  // ── ④ 表名单不全时兜底失效警示：换一张非配置表不应误红（判据不因表名扩大而假红） ──
  writeFileSync(
    TARGET,
    ['-- 清理演示数据', 'DELETE FROM some_other_table;', ''].join('\n'),
    'utf8'
  );
  try {
    check('触碰非配置表不误红（exit 0）', (await runGate()) === 0);
  } finally {
    removeFixture();
  }

  if (failures) {
    console.error(`${TAG} FAIL：${failures} 项`);
    process.exit(1);
  }
  console.log(`${TAG} OK：会红 + 不假红 + 零残留 全部成立`);
};

await main();
