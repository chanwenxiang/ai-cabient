/**
 * 防绕过自测：`check-untracked-sources` 必须**会红**（有未跟踪源码）、
 * **不假红**（只有忽略目录/非源码）、且逃生阀 `ALLOW_UNTRACKED=1` 只降级为警告并显式打印放行说明。
 * Run: node scripts/check-untracked-sources.test.mjs
 *
 * 沙箱纪律：全部在 `.tmp/` 下的**临时 git 仓库**里跑（真跑 `git ls-files --others`），
 * 绝不往真实树写探针，也不依赖真实工作区里有没有 `cabinet-qr-poster.ts`；
 * 收尾断言门禁脚本自身逐字节未变、沙箱已删。
 */
import { cpSync, existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { createHash } from 'node:crypto';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { runAsync } from './lib/async-spawn.mjs';
import { cleanupSandboxesBestEffort, makeSandbox } from './lib/gate-sandbox.mjs';
import { judge } from './check-untracked-sources.mjs';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-untracked-sources.test]';
const GATE = 'scripts/check-untracked-sources.mjs';
const LIB = 'scripts/lib/async-spawn.mjs';
let SANDBOX = '';
const createdDirs = [];

let failures = 0;
function check(name, cond, extra = '') {
  if (cond) {
    console.log(`  ok   ${name}`);
  } else {
    failures++;
    console.error(`  RED  ${name}${extra ? ` —— ${extra}` : ''}`);
  }
}

// ── 纯判据（不碰 git） ───────────────────────────────────────────────────
{
  const r = judge([
    'clients/admin-vue/src/utils/cabinet-qr-poster.ts',
    'node_modules/pkg/index.js',
    'clients/admin-vue/dist/app.js',
    '.tmp/scratch.ts',
    '.cursor/notes.json',
    '.lingxi/plans/x.yml',
    '.idea/workspace.xml',
    '.vscode/settings.json',
    'clients/admin-vue/src/assets/logo.png',
    'logs/app.log',
    '.DS_Store'
  ]);
  check(
    '未跟踪 .ts ⇒ 红，且只列出源码文件',
    r.status === 'red' && r.hits.length === 1,
    JSON.stringify(r)
  );
  check(
    '命中清单就是那个 .ts',
    r.hits[0] === 'clients/admin-vue/src/utils/cabinet-qr-poster.ts',
    r.hits[0]
  );
  check(
    '忽略目录与非源码全部被过滤',
    !r.hits.some((p) =>
      /node_modules|dist|\.tmp|\.cursor|\.lingxi|\.idea|\.vscode|png|log|DS_Store/.test(p)
    )
  );
  check('空清单 ⇒ 绿', judge([]).status === 'green');
  check('清单不可用（git 挂了）⇒ 红（fail-closed）', judge(null).status === 'red');
  check(
    'ALLOW_UNTRACKED ⇒ warn（调用方据此退出 0）',
    judge(['a/b.ts'], { allowUntracked: true }).status === 'warn'
  );
  const r2 = judge([
    '审查报告-2026-12-27.md',
    'infra/gateway/extra.conf',
    'clients/merchant-mp/src/pages/team/team.page.css',
    'clients/admin-vue/src/views/~OrderListView.vue.F12386B7.tmp',
    'clients/admin-vue/src/views/ReconciliationView.vue~RF112be3b8.TMP'
  ]);
  check(
    '.md/.conf/.css 与编辑器 tmp 残留 ⇒ 红（2026-12-27 补白名单）',
    r2.status === 'red' && r2.hits.length === 5,
    JSON.stringify(r2)
  );
}

// ── 端到端：临时 git 仓库 ────────────────────────────────────────────────
function put(rel, body = '// selftest\n') {
  const abs = join(SANDBOX, rel);
  mkdirSync(dirname(abs), { recursive: true });
  writeFileSync(abs, body, 'utf8');
}

async function sh(args) {
  const r = await runAsync('git', args, { cwd: SANDBOX });
  if (r.status !== 0) throw new Error(`git ${args.join(' ')} 失败：${r.stderr || r.stdout}`);
  return r.stdout;
}

async function freshRepo(extraFiles = []) {
  SANDBOX = makeSandbox('gate-selftest-untracked', join(ROOT, '.tmp'));
  createdDirs.push(SANDBOX);
  mkdirSync(join(SANDBOX, 'scripts', 'lib'), { recursive: true });
  // 门禁按自身文件位置定位 ROOT ⇒ 拷脚本 + 它依赖的 lib，判据一行不改；
  // 用 .gitignore 把拷进来的 scripts/ 排除掉，否则它们自己就是「未跟踪源码」。
  cpSync(join(ROOT, GATE), join(SANDBOX, GATE));
  cpSync(join(ROOT, LIB), join(SANDBOX, LIB));
  put('.gitignore', 'scripts/\n');
  await sh(['init', '-q', '-b', 'main']);
  for (const rel of [
    'node_modules/pkg/index.js',
    'dist/app.js',
    '.tmp/scratch.ts',
    '.cursor/notes.json',
    '.trae/documents/plan.md',
    '.lingxi/plans/x.yml',
    '.idea/workspace.xml',
    '.vscode/settings.json',
    'clients/admin-vue/src/assets/logo.png',
    'logs/app.log',
    '.DS_Store',
    ...extraFiles
  ]) {
    put(rel);
  }
}

function runGate(env) {
  // 自测必须**自控环境**：调用方（如聚合链在 ALLOW_UNTRACKED=1 下跑）会把该变量带进来。
  // 注意 runAsync 是 `{...process.env, ...env}` 合并 ⇒ 只 delete 不够，必须显式覆盖成空串，
  // 否则 ②「必须红」的用例会被逃生阀降级成 warn ⇒ 自测假红。只有 ③ 显式传 '1'。
  const base = { ...process.env, ALLOW_UNTRACKED: '' };
  return runAsync(process.execPath, [GATE], { cwd: SANDBOX, env: { ...base, ...(env || {}) } });
}

const gateShaBefore = createHash('md5')
  .update(readFileSync(join(ROOT, GATE)))
  .digest('hex');

try {
  // ① 只有忽略目录 + 非源码 ⇒ 绿
  await freshRepo();
  let r = await runGate();
  check('① 只有忽略目录/非源码 ⇒ 绿 rc=0', r.status === 0, `rc=${r.status} ${r.stdout}${r.stderr}`);

  // ② 有未跟踪 .ts ⇒ 红且列出
  await freshRepo(['clients/admin-vue/src/utils/cabinet-qr-poster.ts']);
  r = await runGate();
  const out2 = `${r.stdout}${r.stderr}`;
  check('② 有未跟踪 .ts ⇒ 红 rc=1', r.status === 1, `rc=${r.status} ${out2}`);
  check(
    '② 红信息列出该文件',
    out2.includes('clients/admin-vue/src/utils/cabinet-qr-poster.ts'),
    out2
  );
  check(
    '② 红信息给出处置提示（git add / .gitignore / 移出工作区）',
    /git add/.test(out2) && /\.gitignore/.test(out2),
    out2
  );

  // ③ ALLOW_UNTRACKED=1 ⇒ 退出 0 且打印放行说明
  r = await runGate({ ALLOW_UNTRACKED: '1' });
  const out3 = `${r.stdout}${r.stderr}`;
  check('③ ALLOW_UNTRACKED=1 ⇒ rc=0', r.status === 0, `rc=${r.status} ${out3}`);
  check(
    '③ 显式打印「已按 ALLOW_UNTRACKED=1 放行 1 个文件」',
    out3.includes('已按 ALLOW_UNTRACKED=1 放行 1 个文件'),
    out3
  );
  check(
    '③ 放行时仍列出文件',
    out3.includes('clients/admin-vue/src/utils/cabinet-qr-poster.ts'),
    out3
  );

  // ④ git 不可用 ⇒ 红（fail-closed），绝不当作「工作区干净」
  r = await runGate({ PATH: SANDBOX });
  const out4 = `${r.stdout}${r.stderr}`;
  check('④ git 不可用 ⇒ 红 rc=1（fail-closed）', r.status === 1, `rc=${r.status} ${out4}`);
  check('④ 红信息说明是 fail-closed', /fail-closed/.test(out4), out4);
} finally {
  cleanupSandboxesBestEffort(createdDirs, TAG);
}

for (const dir of createdDirs) {
  if (existsSync(dir)) console.warn(`${TAG} WARN 沙箱残留未删除（best-effort）：${dir}`);
}
const gateShaAfter = createHash('md5')
  .update(readFileSync(join(ROOT, GATE)))
  .digest('hex');
check('门禁脚本自身逐字节未变', gateShaBefore === gateShaAfter);

if (failures) {
  console.error(`${TAG} FAIL：${failures} 条用例未通过`);
  process.exit(1);
}
console.log(`${TAG} OK：全部用例通过`);
