#!/usr/bin/env node
/**
 * 推送前 CI 预检（本机可跑的子集，与 ci.yml 对齐口径）。
 *
 * 用法：
 *   node scripts/pre-push-ci-preflight.mjs           # 默认：format + mp type-check + 三端前端单测 + lint + audit-gates + CI-only 门禁
 *   node scripts/pre-push-ci-preflight.mjs --quick   # 仅 format + line-endings
 *   node scripts/pre-push-ci-preflight.mjs --full    # 默认 + admin 产物 / openapi regen 校验
 *
 * 设计：
 * - 一律 `node …` / `node node_modules/…` 直调，避免本机 pnpm script-shell 假绿（见 ~/.workbuddy MEMORY）。
 * - 不能替代 e2e-h5（需整栈）；推前声明该限制，禁止宣称「CI 必绿」。
 * - 失败 exit 1；Agent / 人工推送前必须跑通本脚本（规则 pre-push-ci-green）。
 */
import { spawnSync } from 'node:child_process';
import { existsSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { analyzeOpenApiSurfaceRisk } from './lib/openapi-surface.mjs';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const args = new Set(process.argv.slice(2));
const quick = args.has('--quick');
const full = args.has('--full') || (!quick && args.has('--with-build'));

const node = process.execPath;

function run(label, cmd, cmdArgs, opts = {}) {
  console.log(`\n── ${label} ──`);
  console.log(`$ ${cmd} ${cmdArgs.join(' ')}`);
  const r = spawnSync(cmd, cmdArgs, {
    cwd: opts.cwd ?? root,
    stdio: 'inherit',
    shell: false,
    env: { ...process.env, ...opts.env }
  });
  const code = r.status ?? 1;
  if (code !== 0) {
    console.error(`\n✗ FAIL: ${label} (exit ${code})`);
    process.exit(code);
  }
  console.log(`✓ ${label}`);
}

function gitDiffNames(pattern) {
  const r = spawnSync('git', ['diff', '--name-only', 'origin/dev...HEAD'], {
    cwd: root,
    encoding: 'utf8',
    shell: false
  });
  // also include unstaged/staged working tree vs HEAD
  const r2 = spawnSync('git', ['diff', '--name-only', 'HEAD'], {
    cwd: root,
    encoding: 'utf8',
    shell: false
  });
  const r3 = spawnSync('git', ['diff', '--name-only', '--cached'], {
    cwd: root,
    encoding: 'utf8',
    shell: false
  });
  const names = new Set(
    `${r.stdout || ''}\n${r2.stdout || ''}\n${r3.stdout || ''}`
      .split(/\r?\n/)
      .map((s) => s.trim())
      .filter(Boolean)
  );
  if (!pattern) return [...names];
  return [...names].filter((n) => pattern.test(n));
}

/**
 * 小程序 type-check（对齐 ci.yml `mini-programs` 的 Consumer/Merchant MP type-check 两步）。
 *
 * 🔴 一律直调 `clients/<mp>/node_modules/vue-tsc/bin/vue-tsc.js --noEmit`：
 *    - cwd 必须是该 mp 目录（tsconfig 相对路径），不能从仓库根跑；
 *    - 本机 `pnpm --filter … run type-check` 会空转却 exit 0（假绿，见 ~/.workbuddy MEMORY §1）；
 *    - 缺 vue-tsc 一律 fail-closed（exit 1），绝不静默跳过。
 *
 * 背景：2026-09-25 23:41 → 09-26 11:22 曾连续 20 个 run 挂在 Consumer type-check，
 * 而预检当时只打印「请另跑」并不执行，只能等每轮 6 分钟的 CI 反馈。
 */
function runMpTypeCheck(mp) {
  const cwd = resolve(root, 'clients', mp);
  const bin = resolve(cwd, 'node_modules/vue-tsc/bin/vue-tsc.js');
  if (!existsSync(bin)) {
    console.error(`\n✗ FAIL: ${mp} type-check —— 缺少 ${bin}（先 pnpm install）`);
    process.exit(1);
  }
  run(`${mp} type-check`, node, [bin, '--noEmit'], { cwd });
}

/**
 * 三端前端单测（对齐 ci.yml `mini-programs` 的 Admin / Consumer / Merchant unit tests 三步）。
 *
 * 🔴 2026-12-28 实红：admin `config-discoverability` 断言旧文案，预检全绿推上 dev 才被 CI
 *    拦红（mini-programs job 的 vitest 失败）。与 type-check 同因同解：
 *    - 直调 `clients/<端>/node_modules/vitest/vitest.mjs run`（= 各端 `pnpm test` 的 `vitest run`）；
 *    - cwd 必须是该端目录（vitest.config.ts 相对路径 / alias 解析），不能从仓库根跑；
 *    - 不走 `pnpm --filter … test`（本机 pnpm script-shell 假绿，见 type-check 注释）；
 *    - 缺 vitest 一律 fail-closed（exit 1），绝不静默跳过。
 */
function runClientUnitTests(client) {
  const cwd = resolve(root, 'clients', client);
  const bin = resolve(cwd, 'node_modules/vitest/vitest.mjs');
  if (!existsSync(bin)) {
    console.error(`\n✗ FAIL: ${client} unit tests —— 缺少 ${bin}（先 pnpm install）`);
    process.exit(1);
  }
  run(`${client} unit tests`, node, [bin, 'run'], { cwd });
}

const prettier = resolve(root, 'node_modules/prettier/bin/prettier.cjs');
const eslint = resolve(root, 'node_modules/eslint/bin/eslint.js');

if (!existsSync(prettier) || !existsSync(eslint)) {
  console.error('缺少 node_modules（prettier/eslint）。先: pnpm install 或在有依赖的环境跑。');
  process.exit(1);
}

console.log('pre-push-ci-preflight: mode =', quick ? 'quick' : full ? 'full' : 'default');
console.log('注意: 本脚本不跑 e2e-h5 / mvn verify；那些仍依赖 CI 或本机整栈。');

// 1) Format（与 ci.yml `pnpm format:check` 同 globs）
run('format:check', node, [
  prettier,
  '--check',
  'clients/**/*.{ts,vue,js,mjs,css,html,json}',
  'packages/**/*.{ts,json}',
  'scripts/**/*.mjs'
]);

if (quick) {
  run('line-endings', node, [resolve(root, 'scripts/check-line-endings.mjs')]);
  console.log('\n✓ quick 预检通过。推前建议再跑默认档（无 --quick）。');
  process.exit(0);
}

// 2) 小程序 type-check（对齐 ci.yml mini-programs job；无条件跑，约 7s/端）
//    ⚠️ 不能改成「仅打印提示」：本机与 CI 同源（已负向验证注入错误必红），
//       打印提示等于把 20 连红的历史重演一遍。
runMpTypeCheck('consumer-mp');
runMpTypeCheck('merchant-mp');

// 2.5) 三端前端单测（对齐 ci.yml mini-programs job 的三个 vitest 步骤；约 30s）
//      ⚠️ 同样不得退化成「请另跑」：本机不跑 = 推上 dev 才知道红（2026-12-28 实测）。
runClientUnitTests('admin-vue');
runClientUnitTests('consumer-mp');
runClientUnitTests('merchant-mp');

// 3) Lint（与 ci `pnpm lint` 对齐：eslint .）
run('lint', node, [eslint, '.']);

// 4) 审计门禁链（解析 package.json check:audit-gates）
run('audit-gates', node, [resolve(root, 'scripts/run-audit-gates.mjs')]);

// 5) CI-only 门禁（不在本机聚合链内，但 build job 会跑）
run('migration-safety', node, [resolve(root, 'scripts/check-migration-safety.mjs')]);
run('flyway-seed-separation', node, [resolve(root, 'scripts/check-flyway-seed-separation.mjs')]);
// 🔴 这几道是**基线 diff** 门禁（origin/dev…HEAD + 工作树），与 migration-safety 同性质：
//    进聚合链会在 CI push 到 dev 时基线==HEAD ⇒ 恒空 ⇒ 假绿，故只在这里和 CI 独立步骤里跑。
run('migration-immutable', node, [resolve(root, 'scripts/check-migration-immutable.mjs')]);
// 编号倒挂（2026-10-24 实炸形态）：新增 V 号必须 > 基线已发布最大号，否则「已跑过高号」
// 的库下次启动即 Validate failed。同为基线 diff 门禁，故也只在这里 + CI 独立步骤。
run('migration-number-order', node, [resolve(root, 'scripts/check-migration-number-order.mjs')]);
run('openapi-regen', node, [resolve(root, 'scripts/check-openapi-regen-required.mjs')]);
// CI build job 直调、既不在聚合链也不在 package.json 的 8 道门禁（2026-12-26 审查：
// 此前 preflight 全绿仍可能被它们在 CI 拦红，V643 未登记 status-enum 即此形态）。
// 与 ci.yml 同序同参（含 --self-test），纯 node 静态检查、本机可跑。
for (const gate of [
  'check-p3-window-and-dict-parity',
  'check-split-return-leg-conservation',
  'check-mqtt-callback-no-blocking-rpc',
  'check-payment-callback-silent-trace',
  'check-system-config-cache',
  'check-no-commonpool-blocking',
  'check-oss-thumb-param',
  'check-status-enum-parity'
]) {
  run(gate, node, [resolve(root, `scripts/${gate}.mjs`)]);
  run(`${gate}:self-test`, node, [resolve(root, `scripts/${gate}.mjs`), '--self-test']);
}
// MA-392 判据自测随预检同跑：判定函数的负向夹具（fire×2/none×3/warn×2）每次推送前必过
run('openapi-surface:test', node, [resolve(root, 'scripts/lib/openapi-surface.test.mjs')]);

// S8③：判据改动 ↔ 负向夹具同批对账。同为基线 diff 门禁（吃 origin/dev…HEAD 推送前语义，
// CI 里 origin/dev 已含本次推送 ⇒ 恒空恒绿），只在这里跑；接线由 check-audit-gates-wiring
// 规则 2 认 preflight 锚点。负向用例先跑（与 check:* 命令的「test 先行」同序）。
run('gate-test-coupling:test', node, [resolve(root, 'scripts/check-gate-test-coupling.test.mjs')]);
run('gate-test-coupling', node, [
  resolve(root, 'scripts/check-gate-test-coupling.mjs'),
  '--range',
  'origin/dev...HEAD'
]);

// 5.5) 运行态漂移（本地独有：需要 docker，CI 无 docker 环境，故不进聚合链也不进 ci.yml）
// 🔴 2026-12-01 D2 审计实测：trade 镜像构建于 11-23（f3e0f864），而修复提交在 11-28，
//    容器只是 restart 过 ⇒ 源码、单测、CI 全绿，用户看到的仍是旧行为。当时落后 256 个提交。
//    判据：从运行镜像 tag 里取 commit sha 与 HEAD 比；落后且区间含后端/迁移改动 ⇒ error。
//    默认只 WARN（开发中改后端不重建镜像是常态，硬红会逼人绕过）；--full 档升级为 strict 判红。
run('runtime-drift:test', node, [resolve(root, 'scripts/check-runtime-drift.test.mjs')]);
run('runtime-drift', node, [
  resolve(root, 'scripts/check-runtime-drift.mjs'),
  ...(full ? ['--strict'] : [])
]);

// 5.6) admin UI 标签不得泄漏代码变量名（2026-12-01 用户截图「按billId」；
//     同批 9 处：排序标签回退字段名 + 列头/表单 label="userId" 等）
run('admin-label-no-identifier:test', node, [
  resolve(root, 'scripts/check-admin-label-no-identifier.test.mjs')
]);
run('admin-label-no-identifier', node, [
  resolve(root, 'scripts/check-admin-label-no-identifier.mjs')
]);

// 6) 按改动面加检
const changed = gitDiffNames();
const adminSrcChanged = changed.some((n) => n.startsWith('clients/admin-vue/src/'));
const openApiSurface = changed.some(
  (n) =>
    /services\/trade-service\/.*Controller\.java$/.test(n) ||
    /services\/common\/common-core\/.*\.java$/.test(n) ||
    n.includes('packages/shared-types/src/generated')
);

// MA-392（2026-11-22 CI #1479 实炸形态）：trade-service 非控制器 Java（service 内嵌
// record / dto）改形状不落在上面的路径判据里 ⇒ 本地假绿、CI 起真 jar 才红。springdoc
// 按返回类型图反射、控制器文本不引用类型名（实测 0/289），本地无 jar 无真值 ⇒ 只能
// 强制显式决策：形状载体改动未同批重生成 shared-types ⇒ 必须 OPENAPI_DRIFT_ACK=1。
const surfaceRisk = analyzeOpenApiSurfaceRisk(changed);
if (surfaceRisk.level === 'fire' && process.env.OPENAPI_DRIFT_ACK !== '1') {
  console.error(
    '\n✗ OPENAPI 面漂移风险（MA-392）：以下改动含 record/dto 形状定义、同批未动 shared-types/generated：'
  );
  surfaceRisk.files.forEach((f) => console.error('  ' + f));
  console.error(
    '  springdoc 按返回类型图反射进 spec，本地无 jar 无法判定是否漂移（无真值）。二选一：'
  );
  console.error(
    '  a) 本次改了 API 形状 → 重生成 shared-types（真判据=CI 起 jar 抓 /v3/api-docs；本地配方见 4736edee 提交）；'
  );
  console.error('  b) 确认本次不涉及 API 形状 → OPENAPI_DRIFT_ACK=1 重跑本预检（显式留痕）。');
  process.exit(1);
}
if (surfaceRisk.level === 'fire') {
  console.log('\n── openapi 面漂移风险（MA-392）──');
  console.log('已显式确认 OPENAPI_DRIFT_ACK=1：以下改动声明不涉及 API 形状 ——');
  surfaceRisk.files.forEach((f) => console.log('  ' + f));
}
if (surfaceRisk.level === 'warn') {
  console.log(
    '\n⚠️ trade-service src/main 有非控制器改动（无 record/dto 形状信号）。若本次涉及响应/请求结构，'
  );
  console.log('   记得同批 pnpm gen:api-types 重生成（4736edee 教训：漏生成 = 本地全绿 CI 红）。');
}

if (adminSrcChanged || full) {
  // 🔴 该门禁只在 CI build job 单步跑、不在聚合链里 ⇒ 本地预检不跑就等于「推了才知道红」
  //    （2026-10-22 实测：`--full` 全绿，CI 却因 index chunk +253B 红）。它只读已提交产物，
  //    不依赖 Vite 重建，Windows 也能跑。
  // 夹具先跑：判据（额度/必需 chunk/单页上限）退化时，实跑真实产物前就报红
  run('admin-bundle-budget:test', node, [
    resolve(root, 'scripts/check-admin-bundle-budget.test.mjs')
  ]);
  run('admin-bundle-budget', node, [resolve(root, 'scripts/check-admin-bundle-budget.mjs')]);
  if (process.platform === 'win32') {
    console.log('\n── admin 源码有改动 ──');
    console.log(
      'Windows 跳过 build-admin 产物比对：Vite 内容哈希与 Linux CI 不同（lessons #287）。'
    );
    console.log('admin-artifacts 以 GitHub Linux 重建为准。');
    // 🔴 不能只写「请用 Docker 构建」——纯文字提示没有可执行入口，
    //    实际结果是每次都漏提交产物、CI 的 admin-artifacts job 每次都红
    //    （与「沉默开关」同型：能力存在但没人知道怎么用）。
    //
    // 🔴 2026-10-08：入口改了。原先指的 build-admin-docker.sh 走「宿主工作区打包进容器」，
    //    而工作区里有被 gitignore 的 clients/admin-vue/.env.local（VITE_DEV_PROXY 等），
    //    vite 会把 VITE_* 内联进产物字节 ⇒ 产物与 CI 的干净检出不同 ⇒ 门禁必红。
    //    该脚本连续两次「重建并提交」都没治好 CI，就是这个原因。
    //    现指向 build-admin-ci-fidelity.sh：容器内 **git clone 干净检出** 后重建，与 CI 同源。
    console.log(
      'Windows 本地重建产物（从 git 干净检出重建，node:24.18.0 对齐 CI，不碰宿主 node_modules）：'
    );
    console.log('    bash scripts/build-admin-ci-fidelity.sh');
    console.log('  （诊断产物门禁为何红：bash scripts/diag-admin-ci-replica.sh）');
    console.log('  然后**把 static/admin 一并提交** —— CI 会做字节比对。');
  } else {
    console.log('\n── admin 源码有改动 → 重建产物并核对（对齐 admin-artifacts job）──');
    run('build-admin', node, [resolve(root, 'scripts/build-admin.mjs')]);
    const st = spawnSync(
      'git',
      [
        'status',
        '--porcelain',
        '-uall',
        '--',
        'services/trade-service/src/main/resources/static/admin'
      ],
      {
        cwd: root,
        encoding: 'utf8',
        shell: false
      }
    );
    const dirty = (st.stdout || '')
      .split(/\r?\n/)
      .filter((line) => line && !line.includes('runtime-config.json'))
      .join('\n')
      .trim();
    if (dirty) {
      console.error('✗ static/admin 与源码不同步。请提交重建产物：\n' + dirty);
      process.exit(1);
    }
    console.log('✓ static/admin 与源码一致');
  }
}

if (openApiSurface) {
  console.log(
    '\n检测到 Controller/DTO/generated 改动，先跑结构档 openapi 门禁（X1 修复：此前仅打印提示）；'
  );
  console.log(
    '  live 比对（起 trade 拉 /v3/api-docs）仍由 CI regen 负责。请确认已: pnpm gen:api-types → 提交 shared-types。'
  );
  // X1：结构档不再只是提示——generated 与别名组的结构性漂移在推送前即失败。
  run('openapi-types', node, [resolve(root, 'scripts/check-openapi-types.mjs')]);
  if (full && existsSync(resolve(root, '.tmp/live-openapi.json'))) {
    run('openapi-types-regen', node, [resolve(root, 'scripts/check-openapi-types.mjs')], {
      env: { OPENAPI_CHECK_REGEN: '1', OPENAPI_FILE: '.tmp/live-openapi.json' }
    });
  } else if (full) {
    console.warn(
      '  --full 但缺少 .tmp/live-openapi.json，跳过 regen 校验（结构性 gate 已在上方强制执行）。'
    );
  }
}

console.log(`
════════════════════════════════════════
✓ 预检通过（format / mp type-check / 三端单测 / lint / audit-gates / migration 门禁${adminSrcChanged || full ? ' / admin 产物' : ''}）
仍不覆盖: mp H5 build、e2e-h5、mvn verify、真 Docker IT。
推送后请看 Actions；若仅 e2e-h5 红，按该 job 日志修，勿上调 UAT_MAX_FAIL。
════════════════════════════════════════
`);
