#!/usr/bin/env node
/**
 * 门禁：新增迁移里的**金额列**必须登记到通用数据管理通道的写保护清单。
 *
 * 背景（报告 §17.2，P0-2）：外审用实库 `information_schema` 扫出 73 张带金额列的基表，
 * 其中 40 张仍可经通用数据管理通道直改、20 张「改了就是改钱」。而
 * `AdminDataManageService.WRITE_PROTECTED_TABLES` / `WRITE_PROTECTED_COLUMNS` 是**枚举清单** ——
 * 枚举型清单的失效形态天然是 **fail-open**：新增一张资金表，没有任何东西提醒你补清单。
 *
 * 报告 §17.3 要求的根治方案是「写闸改反向白名单（未登记表一律 403）」。本门禁是它的
 * **低成本替代**：不维护 150+ 张表的白名单（那需要 §15.2 业务签字 + 生产使用数据），
 * 而是把「新增金额列必须登记」变成 CI 判据 —— 白名单的核心价值（防未来新表漏掉）
 * 用零业务打断成本拿到。
 *
 * 判据：
 *   基线版本（{@link BASELINE_VERSION}）之后的迁移里，若出现
 *     ① `CREATE TABLE <t> (... <金额列> ...)`，或
 *     ② `ALTER TABLE <t> ADD COLUMN <金额列>`
 *   ⇒ 该表必须已登记到下列之一：
 *     - `WRITE_PROTECTED_TABLES`（整表挡）
 *     - `WRITE_PROTECTED_COLUMNS`（列级挡，**且必须覆盖到该金额列**）
 *     - `EXCLUDED_TABLES` / `EXCLUDED_PREFIXES`（通道根本不开放）
 *
 * 金额列判据（刻意不含裸 `*_total`）：
 *   列名匹配 `/_cents$|amount|balance|spent|fee/` **且** 类型是数值。
 *   🔴 裸 `*_total` 排除的原因：实测 `external_import_batch.rows_total` 与
 *   `device_availability_kpi_daily.device_total` 是**计数列**，把它们当金额登记会误挡
 *   运营改导入批次行数 —— 那是真实伤害。代价是 `payment_reconciliation.platform_total` /
 *   `ledger_total` 这类会被漏，但它们已在列级清单里（判据 ① 只看新增，存量靠 `--all` 盘点）。
 *   宁可漏判 + 靠 `--all` 盘点，也不要误判打断业务。
 *
 * 用法：
 *   node scripts/check-money-column-registration.mjs             # 只查基线之后的新增迁移
 *   node scripts/check-money-column-registration.mjs --all       # 盘点全部存量未登记项（不判红）
 *   node scripts/check-money-column-registration.mjs --self-test # 真实注入，证明能红
 */
import { readFileSync, readdirSync } from 'node:fs';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';

const TAG = '[check-money-column-registration]';
const ROOT = join(dirname(fileURLToPath(import.meta.url)), '..');
const MIGRATION_DIR = join(
  ROOT,
  'services',
  'trade-service',
  'src',
  'main',
  'resources',
  'db',
  'migration'
);
const SERVICE_FILE = join(
  ROOT,
  'services/trade-service/src/main/java/com/aicabinet/trade/service/AdminDataManageService.java'
);

/** 基线：此版本及之前的迁移视为存量，不受检（存量欠账用 --all 盘点）。 */
const BASELINE_VERSION = 545;

/** 金额列名判据（刻意不含裸 `*_total`，见文件头）。 */
const MONEY_COL = /_cents$|amount|balance|spent|fee/i;
/** 数值类型（金额列必须是数值，避免把 `amount_desc varchar` 这类文本列算进来）。 */
const NUMERIC_TYPE = /^(integer|bigint|numeric|decimal|int|int2|int4|int8|smallint|real|double)$/i;

function stripSqlComments(src) {
  return src
    .split('\n')
    .map((l) => {
      const i = l.indexOf('--');
      return i < 0 ? l : l.slice(0, i);
    })
    .join('\n');
}

/** 按括号配平取 CREATE TABLE 的列定义块（避免 `NUMERIC(12,2)` 里的括号让非贪婪匹配截断）。 */
function balancedBlock(src, fromIdx) {
  let depth = 0;
  for (let i = fromIdx; i < src.length; i++) {
    if (src[i] === '(') depth++;
    else if (src[i] === ')') {
      depth--;
      if (depth === 0) return src.slice(fromIdx + 1, i);
    }
  }
  return null;
}

/**
 * 按**顶层逗号**切分列定义块。
 *
 * <p>不能按 `\n` 切：`CREATE TABLE t (id bigint, balance_cents bigint);` 写成一行时，
 * 按行切只会看到第一个列定义，金额列整个被漏（self-test 抓到的真 bug）。
 * 也不能裸按 `,` 切：`NUMERIC(12,2)` 与 `PRIMARY KEY (a, b)` 里的逗号在括号内。
 */
function splitTopLevel(block) {
  const parts = [];
  let depth = 0;
  let cur = '';
  for (const ch of block) {
    if (ch === '(') depth++;
    else if (ch === ')') depth--;
    if (ch === ',' && depth === 0) {
      parts.push(cur);
      cur = '';
    } else {
      cur += ch;
    }
  }
  if (cur.trim()) parts.push(cur);
  return parts;
}

/** 解析一段列定义块，返回金额列名集合。 */
function moneyColumnsIn(block) {
  const cols = new Set();
  for (const part of splitTopLevel(block)) {
    const m = /^\s*"?([a-z0-9_]+)"?\s+([A-Za-z_][A-Za-z0-9_]*)/.exec(part);
    if (!m) continue;
    const col = m[1].toLowerCase();
    const type = m[2].toLowerCase();
    if (MONEY_COL.test(col) && NUMERIC_TYPE.test(type)) cols.add(col);
  }
  return cols;
}

/**
 * 从一个迁移文件里抽出「表 -> 新增金额列」。
 *
 * @returns {Map<string, Set<string>>}
 */
export function extractMoneyColumns(sql) {
  const clean = stripSqlComments(sql);
  const out = new Map();
  const add = (t, cols) => {
    if (!cols.size) return;
    const key = t.toLowerCase();
    if (!out.has(key)) out.set(key, new Set());
    cols.forEach((c) => out.get(key).add(c));
  };

  // ① CREATE TABLE
  const createRe = /CREATE\s+TABLE\s+(?:IF\s+NOT\s+EXISTS\s+)?"?([a-z0-9_]+)"?\s*\(/gi;
  let m;
  while ((m = createRe.exec(clean))) {
    const block = balancedBlock(clean, createRe.lastIndex - 1);
    if (block) add(m[1], moneyColumnsIn(block));
  }

  // ② ALTER TABLE ... ADD COLUMN
  //
  // 🔴 必须按「ALTER TABLE <t> 到分号」的整块扫，再在块内找**所有** ADD COLUMN ——
  // 不能只匹配 `ALTER TABLE` 后面紧跟的那一个。实测 `V127__device_asset_lifecycle.sql` 是一条
  // ALTER 加多列（`ADD COLUMN IF NOT EXISTS data_fee_cents BIGINT, ADD COLUMN ... deposit_cents ...`），
  // 只匹配第一个会漏掉后面全部 ⇒ `device_info` 实库 4 个金额列、盘点只报 1 个。
  const alterTableRe = /ALTER\s+TABLE\s+(?:ONLY\s+)?"?([a-z0-9_]+)"?([\s\S]*?);/gi;
  const addColRe =
    /ADD\s+(?:COLUMN\s+)?(?:IF\s+NOT\s+EXISTS\s+)?"?([a-z0-9_]+)"?\s+([A-Za-z_][A-Za-z0-9_]*)/gi;
  let am;
  while ((am = alterTableRe.exec(clean))) {
    const table = am[1];
    let cm;
    addColRe.lastIndex = 0;
    while ((cm = addColRe.exec(am[2]))) {
      const col = cm[1].toLowerCase();
      const type = cm[2].toLowerCase();
      if (MONEY_COL.test(col) && NUMERIC_TYPE.test(type)) {
        add(table, new Set([col]));
      }
    }
  }
  return out;
}

/**
 * 读 AdminDataManageService，抽出**运行时真正生效**的三类判据。
 *
 * <p>🔴 必须复刻 {@code isWriteProtectedTable} 的完整语义，而不是只读某一个常量 ——
 * 运行时是 `isFundsLedgerTable(t) || WRITE_PROTECTED_TABLES.contains(t)`，
 * 而 `isFundsLedgerTable` 又 = `FUNDS_LEDGER_TABLES` 点名 + `FUNDS_LEDGER_SUFFIXES` 后缀。
 * 第一版只读 `WRITE_PROTECTED_TABLES`，于是把 `recharge_order`（点名）、
 * `order_revenue_split` / `payment_operation` / `*_wallet_ledger`（后缀）全判成未登记 ——
 * **假阳性 20+ 条**。判据要贴责任边界（铁律 84③）：问「这张表会不会被 requireWritable 挡住」。
 */
export function readRegistries(javaSrc) {
  // Map.of / Map.ofEntries 两种写法都要认（列级清单超过 10 张表后改用了 ofEntries，
  // Map.of 最多 10 对 key-value）
  const decl = (name, kind) =>
    new RegExp(`${name}\\s*=\\s*${kind}\\.of(?:Entries)?\\(([\\s\\S]*?)\\)\\s*;`).exec(
      javaSrc
    )?.[1] ?? '';
  const strings = (s) => [...s.matchAll(/"([a-z0-9_]+)"/gi)].map((x) => x[1].toLowerCase());

  const wholeTables = new Set(strings(decl('WRITE_PROTECTED_TABLES', 'Set')));
  // 删除侧判据（写闸是它的超集，所以同样算「已登记」）
  const ledgerTables = new Set(strings(decl('FUNDS_LEDGER_TABLES', 'Set')));
  const ledgerSuffixes = strings(decl('FUNDS_LEDGER_SUFFIXES', 'Set'));
  const excludedTables = new Set(strings(decl('EXCLUDED_TABLES', 'Set')));
  const excludedPrefixes = strings(decl('EXCLUDED_PREFIXES', 'List'));

  // 列级：Map.of("table", Set.of("col", ...), ...) ⇒ 逐表解析
  const columnProtected = new Map();
  const colDecl = decl('WRITE_PROTECTED_COLUMNS', 'Map');
  const entryRe = /"([a-z0-9_]+)"\s*,\s*Set\.of\(([\s\S]*?)\)/gi;
  let em;
  while ((em = entryRe.exec(colDecl))) {
    columnProtected.set(em[1].toLowerCase(), new Set(strings(em[2])));
  }

  return {
    wholeTables,
    ledgerTables,
    ledgerSuffixes,
    columnProtected,
    excludedTables,
    excludedPrefixes
  };
}

/** 复刻 isWriteProtectedTable：整表是否已被写闸挡住。 */
function isWholeTableProtected(table, reg) {
  return (
    reg.ledgerTables.has(table) ||
    reg.ledgerSuffixes.some((s) => table.endsWith(s)) ||
    reg.wholeTables.has(table)
  );
}

/**
 * 判定一张表的一组新增金额列是否已登记。
 *
 * @returns {string[]} 未登记的列（空 = 通过）
 */
export function unregistered(table, cols, reg) {
  if (reg.excludedTables.has(table)) return [];
  if (reg.excludedPrefixes.some((p) => table.startsWith(p))) return [];
  if (isWholeTableProtected(table, reg)) return [];
  const covered = reg.columnProtected.get(table) ?? new Set();
  return [...cols].filter((c) => !covered.has(c)).sort();
}

function listMigrations() {
  return readdirSync(MIGRATION_DIR)
    .filter((f) => /^V\d+__.*\.sql$/.test(f))
    .map((f) => ({ file: f, version: Number(/^V(\d+)__/.exec(f)[1]) }))
    .sort((a, b) => a.version - b.version);
}

/**
 * 扫全部迁移，收集**已被 DROP 的表**。
 *
 * <p>🔴 迁移文件不等于最终表结构：表建了之后可能被后续迁移删掉或搬走。
 * 实测踩过：`line_wallet_account` / `merchant_wallet_account`（V133/V139 建）已被
 * `V389__drop_six_legacy_wallet_tables.sql` 删除 —— 6 张 legacy wallet 表由 V388 搬到
 * `wallet_account` / `wallet_ledger` 多态表后 DROP；`platform_stored_value`（V125 建）
 * 被 `V128__remove_invite_and_commercial_hub.sql` 删除。
 * 不排除它们，盘点会把**已不存在的表**报成「余额主表仍可直改」—— 假阳性 + 误导排查方向。
 *
 * <p>这正是报告用**实库 `information_schema`** 扫 73 张基表的原因，也是本门禁 `--all`
 * 盘点必须标注「以实库为准」的原因：CI 里不能连库，只能做增量判据。
 */
export function collectDroppedTables() {
  const dropped = new Set();
  const re = /DROP\s+TABLE\s+(?:IF\s+EXISTS\s+)?([^;]+);/gi;
  for (const { file } of listMigrations()) {
    const clean = stripSqlComments(readFileSync(join(MIGRATION_DIR, file), 'utf8'));
    let m;
    while ((m = re.exec(clean))) {
      // DROP TABLE a, b CASCADE —— 一次可删多张，CASCADE/RESTRICT 是尾缀
      for (const part of m[1].split(',')) {
        const name = part
          .replace(/\bCASCADE\b|\bRESTRICT\b/gi, '')
          .replace(/"/g, '')
          .trim()
          .toLowerCase();
        if (/^[a-z0-9_]+$/.test(name)) dropped.add(name);
      }
    }
  }
  return dropped;
}

function scan({ all }) {
  const javaSrc = readFileSync(SERVICE_FILE, 'utf8');
  const reg = readRegistries(javaSrc);
  const dropped = collectDroppedTables();
  const migrations = listMigrations();
  const problems = [];
  let checkedTables = 0;
  let skippedDropped = 0;

  for (const { file, version } of migrations) {
    if (!all && version <= BASELINE_VERSION) continue;
    const sql = readFileSync(join(MIGRATION_DIR, file), 'utf8');
    for (const [table, cols] of extractMoneyColumns(sql)) {
      if (dropped.has(table)) {
        skippedDropped++;
        continue;
      }
      checkedTables++;
      const missing = unregistered(table, cols, reg);
      if (missing.length) {
        problems.push(
          `${file}: 表 ${table} 的金额列未登记写保护：${missing.join(', ')}` +
            ` —— 加进 WRITE_PROTECTED_TABLES（整表挡）或 WRITE_PROTECTED_COLUMNS（列级挡）`
        );
      }
    }
  }
  return { problems, checkedTables, migrations, skippedDropped };
}

function selfTest() {
  const javaSrc = readFileSync(SERVICE_FILE, 'utf8');
  const reg = readRegistries(javaSrc);
  const cases = [];
  const add = (name, sql, expect) => cases.push([name, sql, expect]);

  // —— 正例：已登记的表不该判红 ——
  add(
    '已整表挡的表（wallet_account）',
    'CREATE TABLE wallet_account (id bigint, balance_cents bigint);',
    0
  );
  add(
    '已列级挡的表+列（cabinet_order.total_amount_cents）',
    'ALTER TABLE cabinet_order ADD COLUMN total_amount_cents bigint;',
    0
  );
  add(
    '通道不开放的表（system_config）',
    'CREATE TABLE system_config (k varchar, fee_cents bigint);',
    0
  );
  add(
    '排除前缀（ops_user_role）',
    'CREATE TABLE ops_user_role (id bigint, amount_cents bigint);',
    0
  );
  // 判据收紧的实证：计数列不该被当金额
  add(
    '计数列不该误报（rows_total）',
    'CREATE TABLE external_import_batch (id bigint, rows_total integer);',
    0
  );
  add('非数值类型不该误报', 'CREATE TABLE t (id bigint, amount_desc varchar(64));', 0);

  // —— 反例：未登记必须判红 ——
  add(
    '新表含金额列且未登记',
    'CREATE TABLE split_refund_account (id bigint, balance_cents bigint);',
    1
  );
  add(
    '存量表 ALTER 加金额列且未登记',
    'ALTER TABLE shopping_session ADD COLUMN refund_amount_cents bigint;',
    1
  );
  add(
    '列级清单只挡了部分列（新增列未覆盖）',
    'ALTER TABLE cabinet_order ADD COLUMN extra_fee_cents bigint;',
    1
  );
  // 括号配平的实证：NUMERIC(12,2) 不该让块截断
  add(
    '括号配平：NUMERIC(12,2) 之后仍有金额列要抓到',
    'CREATE TABLE t2 (id bigint, ratio numeric(12,2), settle_amount_cents bigint);',
    1
  );
  // 🔴 一条 ALTER 加多列：两个金额列都要抓到（否则 device_info 这类会漏 3/4）。
  // 反例必须用**虚构表名**：存量金额列已全部登记（--all 盘点为零），拿真实表当反例会
  // 因为「已登记」而判绿 —— 那是正确行为，不是判据失效（实测踩过两次：device_info、coupon_definition）。
  add(
    '多列 ALTER：一条 ADD 多列必须全抓到',
    'ALTER TABLE selftest_fake_multi\n  ADD COLUMN IF NOT EXISTS data_fee_cents BIGINT,\n  ADD COLUMN IF NOT EXISTS deposit_cents BIGINT;',
    1
  );
  // 注释里的金额列不该算
  add(
    '注释里的金额列不该算',
    '-- CREATE TABLE ghost (id bigint, balance_cents bigint);\nCREATE TABLE real_t (id bigint);',
    0
  );

  let failed = 0;
  for (const [name, sql, expect] of cases) {
    const problems = [];
    for (const [table, cols] of extractMoneyColumns(sql)) {
      const missing = unregistered(table, cols, reg);
      if (missing.length) problems.push(`${table}.${missing.join(',')}`);
    }
    const ok = problems.length === expect;
    if (!ok) failed++;
    console.log(
      `${ok ? '✓' : '✗'} ${name} —— 期望 ${expect} 条，实得 ${problems.length} 条` +
        (problems.length ? `（${problems.join(' ; ')}）` : '')
    );
  }

  // —— 已删表必须被 collectDroppedTables 抓到（否则盘点会报「已不存在的表仍可直改」）——
  const dropped = collectDroppedTables();
  const mustBeDropped = [
    'line_wallet_account', // V133 建 → V389 删（搬到 wallet_account 多态表）
    'merchant_wallet_account', // V139 建 → V389 删
    'platform_stored_value' // V125 建 → V128 删
  ];
  const notDropped = mustBeDropped.filter((t) => !dropped.has(t));
  const dropOk = notDropped.length === 0;
  if (!dropOk) failed++;
  console.log(
    `${dropOk ? '✓' : '✗'} 已删表必须被识别 —— ` +
      (dropOk
        ? `共识别 ${dropped.size} 张已删表`
        : `漏了：${notDropped.join(', ')}（盘点会把它们报成「余额主表仍可直改」）`)
  );

  if (failed) {
    console.error(`${TAG} self-test 失败：${failed} 例不符（判据与实现漂移）`);
    process.exit(1);
  }
  console.log(`${TAG} self-test 通过（${cases.length + 1} 例）`);
}

if (process.argv.includes('--self-test')) {
  selfTest();
  process.exit(0);
}

const all = process.argv.includes('--all');
const { problems, checkedTables, migrations, skippedDropped } = scan({ all });

if (all) {
  // 盘点模式：只列清单、不判红（存量欠账需要 §15.2 签字才能逐条决定）
  console.log(
    `${TAG} 盘点：已跳过 ${skippedDropped} 个「建后被 DROP」的表定义（迁移文件 ≠ 最终表结构）`
  );
  if (problems.length) {
    console.log(`${TAG} 存量 ${problems.length} 处金额列未登记写保护（不判红）：`);
    for (const p of problems) console.log(`  - ${p}`);
    console.log(
      `\n  ⚠️ 本清单来自**迁移文件扫描**，CI 不能连库，无法反映最终表结构。\n` +
        `  权威口径是实库：SELECT table_name, column_name FROM information_schema.columns\n` +
        `  WHERE table_schema='public' AND (column_name LIKE '%_cents' OR column_name LIKE '%amount%');\n` +
        `  报告 §17.2 的 73 张基表就是实库扫出来的 —— 若两者不一致，以实库为准。`
    );
  } else {
    console.log(`${TAG} 存量盘点：全部金额列均已登记`);
  }
  process.exit(0);
}

if (problems.length) {
  console.error(`${TAG} 发现 ${problems.length} 处新增金额列未登记写保护：`);
  for (const p of problems) console.error(`  - ${p}`);
  console.error(
    `\n  清单是枚举型、失效形态天然 fail-open（P0-2 的成因）。\n` +
      `  整表挡 ⇒ 加进 WRITE_PROTECTED_TABLES；只挡金额列 ⇒ 加进 WRITE_PROTECTED_COLUMNS。\n` +
      `  确属业务需要可经通用通道订正 ⇒ 在注释里写明依据后加豁免。`
  );
  process.exit(1);
}

const newer = migrations.filter((m) => m.version > BASELINE_VERSION).length;
console.log(
  `${TAG} OK：基线 V${BASELINE_VERSION} 之后 ${newer} 个迁移、` +
    `${checkedTables} 个含金额列的表定义全部已登记写保护`
);
