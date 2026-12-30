#!/usr/bin/env node
/**
 * 负向验证：两道 admin 前端门禁（write-perm-codes / csv-escape）必须「能红、报对文件、注释不误伤」。
 *
 * 铁律依据：
 *   - 铁律 4/75：改门禁必须负向验证（绿→注入红→还原绿）。
 *   - 铁律 51：判据与写侧口径一致；用事务/沙箱保证零残留。
 *
 * 为什么用沙箱而不是改真实文件：真实树是并发多会话工作区，注入后若进程被打断
 * 会留下半成品（`.gatebak` 残留、构建噪音）。这里复制最小树到 `.tmp/` 下跑。
 * 2026-12-30 gate-root-env-ban：两道门禁已不接受环境变量改扫描根，旧夹具靠
 * ADMIN_*_ROOT 把注入指进沙箱，注入实际落在门禁扫描面之外 ⇒ 3 处注入假绿。
 * 现按仓内相对结构把 admin src（.vue/.ts）与 services 的 .java 整树复制进沙箱、
 * 门禁本体复制进沙箱 scripts/ 后 spawn 副本，注入写进沙箱的 admin src 内；
 * MIN_FILES 锚点在沙箱内同口径真跑（整树复制使计数与真仓一致）。
 *
 * 用法：node scripts/devops/verify-admin-gates.mjs
 */
import {
  mkdirSync,
  writeFileSync,
  rmSync,
  readdirSync,
  readFileSync,
  existsSync,
  renameSync
} from 'node:fs';
import { tmpdir } from 'node:os';
import { join, dirname, resolve, relative, isAbsolute, basename } from 'node:path';
import { fileURLToPath } from 'node:url';
import { createHash } from 'node:crypto';
import { spawnSync } from 'node:child_process';

const TAG = '[verify-admin-gates]';
const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..');
const SANDBOX_PREFIX = 'aicabinet-verify-admin-gates-';
const SANDBOX = join(tmpdir(), `${SANDBOX_PREFIX}${process.pid}`);

/** 清理前校验：沙箱必须位于 os.tmpdir() 下且带本脚本专用前缀，否则拒绝删除并判红。 */
function isSandboxPathSafe(p) {
  const tmp = resolve(tmpdir());
  const abs = resolve(p);
  const rel = relative(tmp, abs);
  return (
    Boolean(rel) &&
    !rel.startsWith('..') &&
    !isAbsolute(rel) &&
    basename(abs).startsWith(SANDBOX_PREFIX)
  );
}

const PERM_GATE = join(ROOT, 'scripts', 'check-admin-write-perm-codes.mjs');
const CSV_GATE = join(ROOT, 'scripts', 'check-admin-csv-escape.mjs');
// 沙箱内的门禁副本：ROOT 由脚本自身位置派生，副本扫的是沙箱树。
const SANDBOX_PERM_GATE = join(SANDBOX, 'scripts', 'check-admin-write-perm-codes.mjs');
const SANDBOX_CSV_GATE = join(SANDBOX, 'scripts', 'check-admin-csv-escape.mjs');
const SANDBOX_ADMIN_SRC = join(SANDBOX, 'clients', 'admin-vue', 'src');

/** 按仓内相对结构复制一棵树（只复制门禁判定面内的文件类型，跳过构建产物）。 */
function copyTree(relSrc, keep) {
  const srcRoot = join(ROOT, relSrc);
  const walk = (dir) => {
    for (const e of readdirSync(dir, { withFileTypes: true })) {
      if (e.name === 'node_modules' || e.name === 'dist' || e.name === 'target') continue;
      const src = join(dir, e.name);
      if (e.isDirectory()) walk(src);
      else if (keep(e.name)) {
        const dst = join(SANDBOX, src.slice(ROOT.length + 1));
        mkdirSync(dirname(dst), { recursive: true });
        writeFileSync(dst, readFileSync(src));
      }
    }
  };
  walk(srcRoot);
}

let failures = 0;
function ok(msg) {
  console.log(`PASS  ${msg}`);
}
function bad(msg) {
  console.error(`FAIL  ${msg}`);
  failures += 1;
}

function runGate(script) {
  const r = spawnSync(process.execPath, [script], {
    cwd: ROOT,
    encoding: 'utf8',
    shell: false
  });
  return { code: r.status ?? 1, out: `${r.stdout || ''}${r.stderr || ''}` };
}

/** 真实树指纹：注入前后必须一致（证明没碰真实文件）。 */
function treeFingerprint(dir) {
  const h = createHash('sha256');
  const walk = (d) => {
    for (const e of readdirSync(d, { withFileTypes: true }).sort((a, b) =>
      a.name.localeCompare(b.name)
    )) {
      const full = join(d, e.name);
      if (e.isDirectory()) walk(full);
      else h.update(full).update(readFileSync(full));
    }
  };
  walk(dir);
  return h.digest('hex');
}

// ── 0. 真实树基线 ─────────────────────────────────────────────────────────
const ADMIN_SRC = join(ROOT, 'clients', 'admin-vue', 'src');
const before = treeFingerprint(ADMIN_SRC);

const permBase = runGate(PERM_GATE);
if (permBase.code !== 0) bad(`权限门禁基线应为绿，实得 exit ${permBase.code}\n${permBase.out}`);
else ok('权限门禁 基线绿（真实树 236 文件）');

const csvBase = runGate(CSV_GATE);
if (csvBase.code !== 0) bad(`CSV 门禁基线应为绿，实得 exit ${csvBase.code}\n${csvBase.out}`);
else ok('CSV 门禁 基线绿');

// ── 1. 沙箱准备 ───────────────────────────────────────────────────────────
// 准备阶段清理保持 fail-closed：路径校验不通过直接拒绝并中止，不删任何东西。
if (!isSandboxPathSafe(SANDBOX)) {
  console.error(
    `${TAG} FAIL: 沙箱路径不安全（须位于 ${tmpdir()} 下且前缀 ${SANDBOX_PREFIX}），拒绝清理：${SANDBOX}`
  );
  process.exit(1);
}
rmSync(SANDBOX, { recursive: true, force: true });
// 整树复制判定面：admin src 供两道门禁扫，services 的 .java 供 perm 门禁
// 收集后端显式 OR 双门白名单（缺了它 OkBackendOr 合法用例会被误红）。
copyTree(join('clients', 'admin-vue', 'src'), (n) => /\.(vue|ts)$/.test(n));
copyTree('services', (n) => n.endsWith('.java'));
mkdirSync(join(SANDBOX, 'scripts'), { recursive: true });
writeFileSync(SANDBOX_PERM_GATE, readFileSync(PERM_GATE));
writeFileSync(SANDBOX_CSV_GATE, readFileSync(CSV_GATE));

const PERM_DIR = join(SANDBOX_ADMIN_SRC, 'gate-fixture-perm');
mkdirSync(PERM_DIR, { recursive: true });

// 合法：两个都是写码，无前缀关系
writeFileSync(
  join(PERM_DIR, 'OkWriteCodes.vue'),
  `<script setup lang="ts">
const acts = [{ key: 'a', perm: ['ops:sku:edit', 'ops:sku:delete'] }];
</script>
`
);
// 合法：与后端显式 OR 双门一致（OpsGapFeaturesController: {rbac:assign, rbac:assign:device}）
writeFileSync(
  join(PERM_DIR, 'OkBackendOr.vue'),
  `<script setup lang="ts">
const acts = [{ key: 'a', perm: ['ops:rbac:assign', 'ops:rbac:assign:device'] }];
</script>
`
);

let r = runGate(SANDBOX_PERM_GATE);
if (r.code !== 0) bad(`权限门禁：合法用例不得报红，实得 exit ${r.code}\n${r.out}`);
else ok('权限门禁 合法用例（写码并列 / 后端 OR 组合）不误伤');

// 违规：数组里混入查看码
writeFileSync(
  join(PERM_DIR, 'BadPermArray.vue'),
  `<script setup lang="ts">
const canDelete = true;
const acts = [{ key: 'delete', perm: ['ops:feedback', 'ops:feedback:reply'] }];
</script>
`
);
r = runGate(SANDBOX_PERM_GATE);
if (r.code === 0) bad('权限门禁：注入查看码数组应报红，实得绿');
else if (!r.out.includes('BadPermArray.vue')) bad(`权限门禁：报红但未指到注入文件\n${r.out}`);
else ok('权限门禁 注入 perm 数组查看码 → 红且报对文件');

// 违规：hasPerm OR 形态
writeFileSync(
  join(PERM_DIR, 'BadPermOr.vue'),
  `<script setup lang="ts">
const auth = { hasPerm: (_c: string) => true };
const canDelete = () => auth.hasPerm('ops:feedback') || auth.hasPerm('ops:feedback:reply');
</script>
`
);
r = runGate(SANDBOX_PERM_GATE);
if (r.code === 0) bad('权限门禁：注入 hasPerm OR 应报红，实得绿');
else if (!r.out.includes('BadPermOr.vue')) bad(`权限门禁：报红但未指到 BadPermOr.vue\n${r.out}`);
else ok('权限门禁 注入 hasPerm OR → 红且报对文件');

// 注释不误伤：注释里的旧写法不得命中
for (const [name, idx] of [
  ['BadPermArray.vue', 0],
  ['BadPermOr.vue', 1]
]) {
  const p = join(PERM_DIR, name);
  if (existsSync(p)) renameSync(p, `${p}.aside-${idx}`);
}
writeFileSync(
  join(PERM_DIR, 'Commented.vue'),
  `<script setup lang="ts">
// 历史写法（已删）：perm: ['ops:feedback', 'ops:feedback:reply']
const acts: unknown[] = [];
</script>
`
);
r = runGate(SANDBOX_PERM_GATE);
if (r.code !== 0) bad(`权限门禁：注释不应命中，实得 exit ${r.code}\n${r.out}`);
else ok('权限门禁 注释态不误伤');

// ── 2. CSV 门禁 ───────────────────────────────────────────────────────────
const CSV_DIR = join(SANDBOX_ADMIN_SRC, 'gate-fixture-csv');
mkdirSync(CSV_DIR, { recursive: true });

writeFileSync(
  join(CSV_DIR, 'OkCsv.vue'),
  `<script setup lang="ts">
import { downloadCsv } from '@/utils/csv';
function exportIt() {
  const blob = new Blob(['a,b'], { type: 'text/csv;charset=utf-8' });
  void blob;
  downloadCsv('x.csv', ['a', 'b'], [['1', '2']]);
}
</script>
`
);
r = runGate(SANDBOX_CSV_GATE);
if (r.code !== 0) bad(`CSV 门禁：合规用例不得报红，实得 exit ${r.code}\n${r.out}`);
else ok('CSV 门禁 合规用例（downloadCsv）不误伤');

// 导入控件不算导出（真实树曾因此误报）
writeFileSync(
  join(CSV_DIR, 'ImportOnly.vue'),
  `<template><input type="file" accept=".csv,text/csv" /></template>
`
);
r = runGate(SANDBOX_CSV_GATE);
if (r.code !== 0) bad(`CSV 门禁：仅导入控件不应报红，实得 exit ${r.code}\n${r.out}`);
else ok('CSV 门禁 导入控件（accept=text/csv）不误伤');
if (existsSync(join(CSV_DIR, 'ImportOnly.vue')))
  renameSync(join(CSV_DIR, 'ImportOnly.vue'), join(CSV_DIR, 'ImportOnly.vue.aside-0'));

// 违规：手写拼装
writeFileSync(
  join(CSV_DIR, 'BadCsv.vue'),
  `<script setup lang="ts">
function exportIt(rows: string[][]) {
  const csv =
    '\\ufeff' + rows.map((row) => row.map((c) => \`"\${String(c).replace(/"/g, '""')}"\`).join(',')).join('\\r\\n');
  const blob = new Blob([csv], { type: 'text/csv;charset=utf-8' });
  void blob;
}
</script>
`
);
r = runGate(SANDBOX_CSV_GATE);
if (r.code === 0) bad('CSV 门禁：注入手写转义应报红，实得绿');
else if (!r.out.includes('BadCsv.vue')) bad(`CSV 门禁：报红但未指到 BadCsv.vue\n${r.out}`);
else ok('CSV 门禁 注入手写转义 → 红且报对文件');

// ── 3. 真实树零写入断言 + best-effort 清理 ─────────────────────────────────
const after = treeFingerprint(ADMIN_SRC);
if (before !== after) bad('真实树被写入（指纹变化）');
else ok('真实树指纹未变（零写入）');

// 断言结果先定版：清理（无论成功/失败）都不得改变这个退出码。
let exitCode = failures > 0 ? 1 : 0;

/** best-effort 清理：分片删顶层子目录降低单次 trash 体积（不逐文件 rmSync），失败仅告警。 */
function cleanupSandboxBestEffort() {
  if (!existsSync(SANDBOX)) {
    console.log('PASS  沙箱已删除（零残留）');
    return;
  }
  try {
    for (const name of readdirSync(SANDBOX)) {
      try {
        rmSync(join(SANDBOX, name), { recursive: true, force: true });
      } catch (e) {
        console.warn(
          `${TAG} WARN 子项清理失败（best-effort）：${join(SANDBOX, name)}（${e?.message ?? e}）`
        );
      }
    }
    rmSync(SANDBOX, { recursive: true, force: true });
  } catch (e) {
    console.warn(
      `${TAG} WARN 沙箱清理失败（best-effort，不改变已定版退出码）：${SANDBOX}（${e?.message ?? e}）`
    );
  }
  if (existsSync(SANDBOX)) {
    console.warn(`${TAG} WARN 沙箱残留未删除（请手工清理）：${SANDBOX}`);
  } else {
    console.log('PASS  沙箱已删除（零残留）');
  }
}

try {
  if (failures > 0) {
    console.error(`\n${TAG} FAIL: ${failures} 项未通过`);
  } else {
    console.log(
      `\n${TAG} PASS: 两道门禁三态验证全部通过（基线绿 / 红能红且报对文件 / 注释与合理设计不误伤）`
    );
  }
} finally {
  // 清理在 finally 执行；路径不合法时拒绝删除并判红（改 exitCode=1）。
  if (!isSandboxPathSafe(SANDBOX)) {
    console.error(
      `${TAG} FAIL: 沙箱路径不安全（须位于 ${tmpdir()} 下且前缀 ${SANDBOX_PREFIX}），拒绝清理：${SANDBOX}`
    );
    exitCode = 1;
  } else {
    cleanupSandboxBestEffort();
  }
}
process.exit(exitCode);
