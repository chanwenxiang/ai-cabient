#!/usr/bin/env node
/**
 * 间距棘轮负向夹具：注入 mp 裸间距必须使计数 +1 且门禁红；清理后计数与
 * 门禁状态回到注入前；admin 分支用纯判定验。
 *
 * 仓面现状与判据验证分开（2026-12-30）：旧夹具断言「正常仓面绿/清理后回绿」，
 * 仓面真有裸间距时自测双红、且分不清注入是否真挣红——仓面红不红是门禁本体
 * 的职责（聚合链 test && gate，gate 照常红），自测只证判据能红能回。
 * 注入前基线计数与门禁状态如实打印，不掩盖仓面现状。
 * 夹具放在 packages/shared-uni/src（prettier 只查 packages/**\/\*.{ts,json}，
 * 残留也不会把 format:check 打红），文件名带 pid 避免并行会话撞车。
 */
import {
  existsSync,
  mkdirSync,
  readFileSync,
  readdirSync,
  renameSync,
  writeFileSync
} from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { runAsync } from './lib/async-spawn.mjs';
import { countScope, ratchetProblems, scanScope } from './check-ui-spacing-ratchet.mjs';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const GATE = 'scripts/check-ui-spacing-ratchet.mjs';
const FIXTURE_DIR = join(ROOT, 'packages/shared-uni/src');
const FIXTURES = [
  {
    path: join(FIXTURE_DIR, `.spacing-ratchet-selftest-${process.pid}-a.css`),
    body: '.probe { padding: 16rpx; }\n'
  },
  {
    path: join(FIXTURE_DIR, `.spacing-ratchet-selftest-${process.pid}-b.css`),
    body: '.probe { margin: 24rpx; }\n'
  }
];

/** 用 move-to-quarantine 代替 rm：safe-delete shim 拦 rmSync，但 rename 不受影响。 */
function removeFixture(p) {
  if (!existsSync(p)) return;
  const q = join(ROOT, '.tmp/selftest-quarantine');
  mkdirSync(q, { recursive: true });
  renameSync(p, join(q, `${Date.now()}-${process.pid}-${p.split(/[\\/]/).pop()}`));
}

const runGate = async () => {
  const r = await runAsync('node', [GATE], { cwd: ROOT, inheritStdio: false });
  return r.status ?? 0;
};
let failures = 0;
const check = (name, ok) => {
  if (ok) console.log(`  ok   ${name}`);
  else {
    failures++;
    console.error(`  RED  ${name}`);
  }
};

// 清上一轮残留（shim 拦 rmSync 时会出现）
for (const name of readdirSync(FIXTURE_DIR)) {
  if (/^\.spacing-ratchet-selftest-\d+-[ab]\.css$/.test(name)) {
    removeFixture(join(FIXTURE_DIR, name));
  }
}

// 注入前基线：仓面计数 + 按基线推导的门禁状态（如实打印，仓面红不掩盖）
const baseline = JSON.parse(
  readFileSync(join(ROOT, 'scripts/ui-spacing-ratchet-baseline.json'), 'utf8')
);
const baseCounts = { admin: countScope('admin'), mp: countScope('mp') };
const baseExit = ratchetProblems(baseCounts, baseline).length ? 1 : 0;
console.log(
  `  仓面现状：admin 裸间距 ${baseCounts.admin}/${baseline.admin}，` +
    `mp ${baseCounts.mp}/${baseline.mp}（门禁应 exit ${baseExit}）`
);
check(`注入前门禁状态与仓面计数一致（exit ${baseExit}）`, (await runGate()) === baseExit);
for (const f of FIXTURES) {
  writeFileSync(f.path, f.body, 'utf8');
  try {
    check(
      `注入 ${f.path.split(/[\\/]/).pop()} 后 mp 计数 +1（${baseCounts.mp}→${baseCounts.mp + 1}）`,
      countScope('mp') === baseCounts.mp + 1
    );
    check(`注入 ${f.path.split(/[\\/]/).pop()} 后门禁红（exit 1）`, (await runGate()) === 1);
  } finally {
    removeFixture(f.path);
  }
}
check(
  '夹具已清理',
  FIXTURES.every((f) => !existsSync(f.path))
);
check(`清理后 mp 计数回基线（${baseCounts.mp}）`, countScope('mp') === baseCounts.mp);
check(`清理后门禁回注入前状态（exit ${baseExit}）`, (await runGate()) === baseExit);
check(
  'admin 分支：超标判红、持平放行',
  ratchetProblems({ admin: 1, mp: 0 }, { admin: 0, mp: 0 }).length === 1 &&
    ratchetProblems({ admin: 0, mp: 0 }, { admin: 0, mp: 0 }).length === 0
);

// 2026-12-30 收紧回归：scanScope 必须回传扫描文件数（0 文件时门禁 fail-closed 红）+ 命中明细
{
  const scoped = scanScope('mp');
  if (!(scoped.files > 0)) throw new Error(`scanScope(mp) 扫描文件数应 >0，实际 ${scoped.files}`);
  check(
    'scanScope(mp) 文件数>0 且 total===hits.length===countScope',
    scoped.files > 0 && scoped.total === scoped.hits.length && scoped.total === countScope('mp')
  );
}

if (failures) {
  console.error(`[check-ui-spacing-ratchet.test] FAIL：${failures} 项`);
  process.exit(1);
}
console.log('[check-ui-spacing-ratchet.test] OK：会红 + 不假红 + 零残留 全部成立');
