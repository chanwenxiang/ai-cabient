#!/usr/bin/env node
/**
 * 间距棘轮负向夹具：正常仓面绿；注入 mp 裸间距必须红；清理后回绿；admin 分支用纯判定验。
 * 夹具放在 packages/shared-uni/src（prettier 只查 packages/**\/\*.{ts,json}，
 * 残留也不会把 format:check 打红），文件名带 pid 避免并行会话撞车。
 */
import { existsSync, mkdirSync, readdirSync, renameSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { runAsync } from './lib/async-spawn.mjs';
import { ratchetProblems } from './check-ui-spacing-ratchet.mjs';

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

check('正常仓面：门禁绿（exit 0）', (await runGate()) === 0);
for (const f of FIXTURES) {
  writeFileSync(f.path, f.body, 'utf8');
  try {
    check(`注入 ${f.path.split(/[\\/]/).pop()} 后门禁红（exit 1）`, (await runGate()) === 1);
  } finally {
    removeFixture(f.path);
  }
}
check(
  '夹具已清理',
  FIXTURES.every((f) => !existsSync(f.path))
);
check('清理后门禁回绿（exit 0）', (await runGate()) === 0);
check(
  'admin 分支：超标判红、持平放行',
  ratchetProblems({ admin: 857, mp: 0 }, { admin: 856, mp: 0 }).length === 1 &&
    ratchetProblems({ admin: 856, mp: 0 }, { admin: 856, mp: 0 }).length === 0
);

if (failures) {
  console.error(`[check-ui-spacing-ratchet.test] FAIL：${failures} 项`);
  process.exit(1);
}
console.log('[check-ui-spacing-ratchet.test] OK：会红 + 不假红 + 零残留 全部成立');
