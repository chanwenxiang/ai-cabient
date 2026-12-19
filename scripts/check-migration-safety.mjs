#!/usr/bin/env node
/**
 * CI / 本地：扫描「相对基线分支新增」的 Flyway 脚本，拦截高风险裸 DDL。
 *
 *   node scripts/check-migration-safety.mjs
 *   MIGRATION_BASE_REF=origin/main node scripts/check-migration-safety.mjs
 *
 * 规则见 docs/MIGRATION_SAFETY.md
 */
import { gitAsync } from './lib/async-spawn.mjs';
import { readdirSync, readFileSync } from 'node:fs';
import { dirname, join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const __dirname = dirname(fileURLToPath(import.meta.url));
const root = resolve(__dirname, '..');
const migrationDir = join(
  root,
  'services',
  'trade-service',
  'src',
  'main',
  'resources',
  'db',
  'migration'
);

const HOT_TABLES = [
  'cabinet_order',
  'cabinet_order_line',
  'shopping_session',
  'payment_operation',
  'device_info',
  'user_account',
  'user_info',
  'inventory_lot',
  'dispute_ticket'
];

function fail(msg) {
  console.error(`[check-migration-safety] ${msg}`);
  process.exit(1);
}

/**
 * 跑一条 git 命令并拿回 stdout。
 *
 * 🔴 走共用的异步 spawn（`scripts/lib/async-spawn.mjs`）：WorkBuddy 环境下
 * 同步子进程一律 `EBUSY`/`status=null`（lessons #292），会把「git 跑不起来」
 * 误判成「没有新迁移」而静默放行。本门禁必须读到 git diff / ls-files 的**内容**，
 * 降级 stdio 的垫片也解决不了（拿不到 stdout）。
 */
function git(args) {
  return gitAsync(args, { cwd: root });
}

const baseRef = process.env.MIGRATION_BASE_REF || 'origin/dev';
const committedDiff = await git([
  'diff',
  '--name-only',
  '--diff-filter=AR',
  `${baseRef}...HEAD`,
  '--',
  migrationDir
]);
const workingDiff = await git([
  'diff',
  '--name-only',
  '--diff-filter=AR',
  baseRef,
  '--',
  migrationDir
]);
if (!committedDiff.ok || !workingDiff.ok) {
  fail(
    '无法枚举新增/重排迁移（git 不可用或被环境阻断）：' +
      `${committedDiff.spawnError || committedDiff.out || ''}${workingDiff.spawnError || workingDiff.out || ''}`
  );
}
const diffList = {
  ok: true,
  out: [committedDiff.out, workingDiff.out].filter(Boolean).join('\n')
};
// 刻意**不**加 --exclude-standard：migration 目录里任何未跟踪的 .sql 都是一次真实的新迁移，
// 被 .gitignore 掉 != 不会被 Flyway 执行（例如 check-migration-safety.test.mjs 写进去的
// 临时脚本，已由 .gitignore 兜底防误提交）。带 --exclude-standard 会让这类文件对安全门禁**完全隐形** ——
// 2026-09-16 实测：一旦把该临时文件名加进 .gitignore，本脚本就再也扫不到它，
// 于是「空头 MIGRATION_REVIEWED 必须被拦」的自测直接退化成恒假。
const untracked = await git(['ls-files', '--others', '--', migrationDir]);

// 🔴 枚举不到 ≠「没有新迁移」。沙箱/受限宿主下 spawn 会 EBUSY（status=null），git() 返回 ok=false；
// 若两路都失败而这里默认放行，门禁就在**没看**的情况下报 OK —— 比漏检更糟（信号在骗读者）。
// 实测 2026-09-23：本机沙箱下不带垫片时，新增的 V285 完全扫不到，却打印「no new Flyway scripts; OK」。
if (!untracked.ok) {
  fail(
    '无法枚举未跟踪迁移（git 不可用或被环境阻断）：' + (untracked.spawnError || untracked.out || '')
  );
}

const errors = [];
const warnings = [];

const versionFiles = new Map();
try {
  for (const name of readdirSync(migrationDir)) {
    const m = /^V(\d+)__/.exec(name);
    if (!m) continue;
    const list = versionFiles.get(m[1]) || [];
    list.push(name);
    versionFiles.set(m[1], list);
  }
} catch (e) {
  fail(`无法读取 migration 目录：${e instanceof Error ? e.message : e}`);
}
for (const [ver, list] of versionFiles) {
  if (list.length > 1) {
    errors.push(`duplicate Flyway version V${ver}: ${list.join(', ')}`);
  }
}

const names = new Set(
  [
    ...(diffList.ok && diffList.out ? diffList.out.split(/\r?\n/).filter(Boolean) : []),
    ...(untracked.ok && untracked.out ? untracked.out.split(/\r?\n/).filter(Boolean) : [])
  ].filter((p) => /\.sql$/i.test(p))
);
const files = [...names];
if (files.length === 0 && errors.length === 0) {
  console.log('[check-migration-safety] no new Flyway scripts vs baseline; OK');
  process.exit(0);
}

function touchesHotTable(body) {
  return HOT_TABLES.some((t) => new RegExp(`\\b${t}\\b`, 'i').test(body));
}

for (const rel of files) {
  const abs = join(root, rel);
  let body;
  try {
    body = readFileSync(abs, 'utf8');
  } catch {
    errors.push(`${rel}: cannot read`);
    continue;
  }
  const reviewed = /MIGRATION_REVIEWED\s*:\s*yes/i.test(body);
  const lockRisk = (body.match(/LOCK_RISK\s*:\s*(low|medium|high)/i) || [])[1] || '';
  const notes = (body.match(/NOTES\s*:\s*(.+)/i) || [])[1] || '';
  const tables = (body.match(/TABLES\s*:\s*(.+)/i) || [])[1] || '';

  const hasDropColumn = /DROP\s+COLUMN/i.test(body);
  // PostgreSQL: ALTER COLUMN ... TYPE / SET NOT NULL / DROP DEFAULT 等可触发重写或长锁
  const alterColumn =
    /ALTER\s+COLUMN/i.test(body) ||
    // 窗口须覆盖长表名/多子句；过短会漏检超长 ALTER（曾用 400）
    /ALTER\s+TABLE[\s\S]{0,2000}?\b(TYPE|SET\s+NOT\s+NULL|DROP\s+NOT\s+NULL|SET\s+DEFAULT|DROP\s+DEFAULT)\b/i.test(
      body
    );
  const dropIndex = /DROP\s+INDEX(?!\s+IF\s+EXISTS)(?!\s+CONCURRENTLY)/i.test(body);
  // 滚动替换要求「迁移必须先于旧副本退出仍向后兼容」：删列/删表/改名/清表/改列类型会让
  // 仍在服务的旧代码命中不存在/类型不匹配的列，必须显式声明 ROLLING_COMPAT: breaking。
  const breaksRollingDeploy =
    /DROP\s+COLUMN|DROP\s+TABLE|TRUNCATE(?:\s+TABLE)?|RENAME\s+(?:COLUMN|TO|TABLE)\b|ALTER\s+COLUMN[\s\S]{0,200}?\bTYPE\b/i.test(
      body
    );
  if (breaksRollingDeploy && !/ROLLING_COMPAT\s*:\s*breaking/i.test(body)) {
    errors.push(
      `${rel}: 破坏滚动兼容的 DDL（DROP COLUMN/TABLE、TRUNCATE、RENAME、ALTER COLUMN TYPE）` +
        `须显式声明 "ROLLING_COMPAT: breaking" 并说明停机/兼容方案（见 docs/MIGRATION_SAFETY.md）`
    );
  }
  const touchesHot = touchesHotTable(body);
  // CREATE INDEX 判热表按**目标表**判定，而非文件全文：外键 REFERENCES user_info
  // 或注释里提到热表名，不代表索引建在热表上（V412 误报实证：新表 warehouse_manager
  // 的索引因文件里出现 REFERENCES user_info 被拦）。CONCURRENTLY 不能进事务，
  // 新表建索引本就无并发问题——误报会逼人写出跑不起来的迁移。
  const createIndexTargets = [
    ...body.matchAll(
      /CREATE\s+(?:UNIQUE\s+)?INDEX(?:\s+(?:IF\s+NOT\s+EXISTS\s+)?\S+)?\s+ON\s+([A-Za-z_][\w.]*)/gi
    )
  ].map((m) => m[1].split('.').pop());
  const createIndexOnHot = createIndexTargets.some((t) =>
    HOT_TABLES.some((h) => h.toLowerCase() === t.toLowerCase())
  );
  const needsReviewGate = hasDropColumn || (alterColumn && touchesHot) || createIndexOnHot;

  // 禁止空头「MIGRATION_REVIEWED: yes」绕过：凡触发评审门禁的脚本必须带齐元数据
  if (reviewed && needsReviewGate) {
    if (!lockRisk) {
      errors.push(
        `${rel}: MIGRATION_REVIEWED yes requires LOCK_RISK: low|medium|high (see docs/MIGRATION_SAFETY.md)`
      );
    }
    if (!String(notes).trim()) {
      errors.push(`${rel}: MIGRATION_REVIEWED yes requires non-empty NOTES`);
    }
    if (!String(tables).trim()) {
      errors.push(`${rel}: MIGRATION_REVIEWED yes requires TABLES: <name> (~rows)`);
    }
  }

  if (hasDropColumn && !reviewed) {
    errors.push(
      `${rel}: DROP COLUMN without "MIGRATION_REVIEWED: yes" header (see docs/MIGRATION_SAFETY.md)`
    );
  }
  if (alterColumn && touchesHot && !reviewed) {
    errors.push(
      `${rel}: ALTER COLUMN (or TYPE/SET NOT NULL) on hot table without "MIGRATION_REVIEWED: yes"`
    );
  } else if (alterColumn && !reviewed) {
    warnings.push(`${rel}: ALTER COLUMN without MIGRATION_REVIEWED — confirm lock risk on staging`);
  }
  if (/LOCK_RISK\s*:\s*high/i.test(body) && !String(notes).trim()) {
    errors.push(`${rel}: LOCK_RISK high requires non-empty NOTES`);
  }

  if (createIndexOnHot && !/CONCURRENTLY/i.test(body)) {
    const msg = `${rel}: CREATE INDEX on hot table (${createIndexTargets
      .filter((t) => HOT_TABLES.some((h) => h.toLowerCase() === t.toLowerCase()))
      .join(', ')}) without CONCURRENTLY`;
    if (reviewed && lockRisk === 'high') warnings.push(msg);
    else errors.push(msg);
  }
  if (dropIndex && touchesHot) {
    warnings.push(`${rel}: DROP INDEX on hot table — prefer DROP INDEX CONCURRENTLY`);
  }

  console.log(`[check-migration-safety] reviewed=${reviewed || false} ${relative(root, abs)}`);
}

for (const w of warnings) {
  console.warn(`[check-migration-safety] WARN ${w}`);
}
if (errors.length) {
  for (const e of errors) console.error(`[check-migration-safety] FAIL ${e}`);
  fail(`${errors.length} migration safety issue(s)`);
}
console.log(`[check-migration-safety] OK (${files.length} new script(s))`);
