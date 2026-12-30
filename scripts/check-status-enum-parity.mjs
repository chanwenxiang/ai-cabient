#!/usr/bin/env node
/**
 * R20 P3-1 门禁（2026-11-13，第 6~8 批扩展：8 个迁移 / 30 列）：状态列 CHECK 值域与源码/字典**自动对齐**。
 *
 * 🔴 判据设计（铁律 84 / 47 / 38 / 88④）：
 *   ① 扫 Java/SQL 源码前 maskComments() 抹注释为等长空格（迁移头注释本身单独用 raw 读）；
 *   ② 跨语言口径**自动对齐**：CHECK 字面量集合 ←→ SysDictBootstrap 字典族 ←→ shared-dict
 *      同名族，常量引用走本地常量 / CabinetConstants 解析，禁止人工枚举白名单；
 *   ③ 判据贴真实责任边界：只解析 ADD CONSTRAINT ... CHECK (col IN (...)) 的真谓词；
 *   ④ 迁移形态 fail-closed：每条 ADD CONSTRAINT 必须 NOT VALID（不扫存量行、不持全表锁），
 *      VALIDATE 故意解耦为部署前脏值探针后的运维动作（唯一例外：V671 已执行
 *      原稿确切两条，见 evaluate 内收窄豁免——已执行迁移不改 checksum 迎合门禁）；
 *   ⑤ 欠账登记制：baselineMissingCheck(87) − 已覆盖列数 = maxPendingColumns，只减不增；
 *   ⑥ DDL DEFAULT 必须 ∈ CHECK 值域（否则建表默认插入即被拒 —— 静态可判、100% 可靠）；
 *   ⑦ 带实体类名锚点的源码写入值 set(Cls::getStatus, X) 必须 ⊆ CHECK 值域。
 *      🔴 只认类名锚点，不做「变量名→类型」推断：后者跨方法作用域会把别的表写入值串进来，
 *      实证会误报 balance_refund_request=PENDING/PROCESSING、replenishment_task=PENDING_REVIEW
 *      （真身分别在通用常量与 LineWithdrawService/MerchantWithdrawService）。本判据是**单向、
 *      不完备**的必要检查：抓得到的一律不许越界，抓不到的靠部署前逐列脏值探针兜底。
 *      🔴 第 12 批起键升级为 `${cls}::${getter}` 按列推 getter 精确锚定：DeviceInfo（online_status/
 *      lifecycle_status 双列）、WarehouseOutbound（status/handover_status 双列）等同实体多状态列，
 *      按类聚合会把 A 列写入值错拿去对 B 列 CHECK（跨列污染）。
 *   ⑧ 状态列宽必须装得下值域最长值：V647 实锤 VARCHAR(16) 写不进
 *      PARTIALLY_RECEIVED(18)/BREAK_GLASS_PENDING(19)，CHECK 与字典三方对齐
 *      却仍在写入时被列宽拒绝。按迁移版本序回放 CREATE/ADD/ALTER TYPE 取终宽，
 *      终宽可判定且 < 最长值即红；TEXT 视为不限宽。
 *   ⑨ V479（第 16 批）之后新增/重建的状态 CHECK 必须登记：V639/V640 的新状态域
 *      未登记进 MIGRATIONS 时本门禁全盲，直到 V647/V649 前向重建才收口。
 *      以 table.column 为键取最后定义（同列旧约束改名重建不误报，如 V621→V643），
 *      最后定义落在未登记迁移即红，逼同批登记 inventory + 字典族。
 *
 * 用法：
 *   node scripts/check-status-enum-parity.mjs             # 正向门禁
 *   node scripts/check-status-enum-parity.mjs --self-test # 沙箱化负向变异 + md5 零残留
 *   node scripts/check-status-enum-parity.mjs --emit      # 打印自动提取的值域清单
 */
import { createHash } from 'node:crypto';
import { readFileSync, readdirSync } from 'node:fs';
import { join } from 'node:path';

const ROOT = process.cwd();
const MIG_DIR = 'services/trade-service/src/main/resources/db/migration';
const JAVA_SCAN_DIR = 'services';
const MIGRATIONS = [
  'V464__status_check_batch1.sql',
  'V465__status_check_batch2_fund.sql',
  'V466__status_check_batch3_order.sql',
  'V467__status_check_batch4_dispute.sql',
  'V468__status_check_batch5_recon.sql',
  'V469__status_check_batch6_device.sql',
  'V470__status_check_batch7_masterdata.sql',
  'V471__status_check_batch8_content.sql',
  'V472__status_check_batch9_sysdict_media.sql',
  'V473__status_check_batch10_ops_activations.sql',
  'V474__status_check_batch11_user_account_status.sql',
  'V475__status_check_batch12_dedicated_families.sql',
  'V476__status_check_batch13_approval_coupon.sql',
  'V477__status_check_batch14_notification_ota.sql',
  'V478__status_check_batch15_line_chain.sql',
  'V479__status_check_batch16_misc_final.sql',
  // 枚举扩展（2026-11-17 补登记）：同一约束在后续迁移里 DROP + 重建时以**最后定义**为准，
  // 不得新增第二份「未 DROP 的直接重名」（那说明两条迁移都在抢着定义同一列）。
  'V493__reconciliation_status_empty.sql',
  // 通知失败留痕（MA-422）后续演进：V508 已扩 FAILED，V513 以 NOT VALID 形态纳入状态门禁。
  'V513__notification_log_status_parity.sql',
  // 用户券积分兑出冻结（V621）后续演进：V634 以同名 NOT VALID 重建纳入状态门禁，域扩 FROZEN。
  'V634__user_coupon_status_frozen_parity.sql',
  // 第8-17轮批次2 撤回/作废状态域扩展（WITHDRAWN/DELETED/VOIDED/REVOKED/CANCELLED 等）：
  // V643 对 7 条既有 chk_* 先 DROP 再以 NOT VALID 重建，须登记进列表以「最后定义」对齐字典族。
  'V643__batch2_withdraw_void_statuses.sql',
  // H-03/H-04 状态列宽修复：warehouse_transfer_order / system_config_change_request
  // 此前已有 CHECK 但 VARCHAR(16) 写不进 PARTIALLY_RECEIVED / BREAK_GLASS_PENDING，
  // 且无字典族。V647 扩列宽 + NOT VALID 重建 CHECK，两列新纳入三方对齐防再漂移。
  'V647__transfer_and_config_change_status_width.sql',
  // L-15：V640 调整单状态 CHECK 未 NOT VALID/未登记、V617 在途账 status 无 CHECK；
  // 已发布迁移不改 checksum，V649 同名同值域 NOT VALID 重建 + 新增在途账 CHECK 后登记。
  // V628/V639 配置复核状态域已由 V647 前向收口，不重复登记旧文件（旧文件含 DML）。
  'V649__settlement_adjustment_and_transfer_in_transit_status_parity.sql',
  // 第 19 批：存量 10 份迁移（V531/V534/V595/V596/V605/V608/V611/V621/V625/V626）的 13 个
  // 状态列 CHECK 最后定义未登记 ⇒ 三方对齐全盲。已发布迁移不改 checksum，V651 同值域
  // NOT VALID 前向重建并登记（13 族：通知 outbox / 收款方 / 凭据 / 设备 outbox / 调账冻结 /
  // 商户资质与退出 / 追偿 / 分账指令 / 召回目标 / 客服动钱 / 事故告警）。
  'V651__status_enum_parity_register_batch19.sql',
  // V663：cancelPending 写 approval_instance=CANCELLED，V476 旧域无此值致待审批
  // 业务单作废必撞 CHECK；扩域重建后登记，以最后定义对齐字典族。
  'V663__approval_instance_cancelled_status_check.sql',
  // V667：消息记录 FAILED 关闭动作扩 notification_log 状态域 CLOSED，NOT VALID 重建后登记。
  'V667__notification_log_closed_status.sql',
  // V669：V665/V666 新状态域（repair_ticket.source / device_fault_report.status）
  // 此前故意不加 CHECK 绕登记，V669 前向补 NOT VALID CHECK 后登记（中危 57）。
  'V669__repair_source_and_fault_report_status_checks.sql',
  // V671：消息 FAILED 关闭停投扩 notification_dispatch_outbox 状态域 CLOSED，
  // NOT VALID 重建后登记（inventory 已指向 V671，字典族两端已含 CLOSED）。
  // 原稿含两条 VALIDATE 且已在本地库执行（checksum 已落 history），不改已执行
  // 迁移迎合门禁，evaluate 内仅对确切那两条登记豁免（同 V667 先例）。
  'V671__notification_outbox_closed_and_writeoff_idempotency.sql',
  // V675：device_info.power_supply_status 的 V622 CHECK 藏在 DO $$ 块内且带
  // IS NULL OR 形态，extractChecks 解析不到 ⇒ R9b 判无 CHECK；同值域 NOT VALID
  // 前向重建为可解析形态后登记 inventory + 字典族三方对齐（同 V651 先例）。
  'V675__device_power_supply_status_parity.sql'
].map((f) => `${MIG_DIR}/${f}`);

const P = {
  bootstrap:
    'services/trade-service/src/main/java/com/aicabinet/trade/service/SysDictBootstrap.java',
  constants:
    'services/common/common-core/src/main/java/com/aicabinet/common/constants/CabinetConstants.java',
  dictTs: 'packages/shared-dict/src/index.ts',
  bench: 'docs/COMPETITOR_BENCHMARK.md',
  inv: 'scripts/status-check-inventory.json'
};

const maskJava = (s) => s.replace(/\/\*[\s\S]*?\*\/|\/\/[^\n]*/g, (m) => m.replace(/[^\n]/g, ' '));
const maskSql = (s) => s.replace(/--[^\n]*/g, (m) => m.replace(/[^\n]/g, ' '));
const eq = (a, b) => a.length === b.length && [...a].sort().join('|') === [...b].sort().join('|');

function balanced(src, openIdx, open = '(', close = ')') {
  let depth = 1,
    q = null;
  for (let i = openIdx; i < src.length; i++) {
    const c = src[i];
    if (q) {
      if (c === '\\') i++;
      else if (c === q) q = null;
      continue;
    }
    if (c === '"' || c === "'") {
      q = c;
      continue;
    }
    if (c === open) depth++;
    else if (c === close && --depth === 0) return src.slice(openIdx, i);
  }
  return '';
}

function splitTop(s) {
  const out = [];
  let cur = '',
    q = null;
  for (const c of s) {
    if (q) {
      cur += c;
      if (c === q) q = null;
      continue;
    }
    if (c === '"' || c === "'") {
      q = c;
      cur += c;
      continue;
    }
    if (c === ',') {
      out.push(cur.trim());
      cur = '';
      continue;
    }
    cur += c;
  }
  if (cur.trim()) out.push(cur.trim());
  return out;
}

function collectConstants(src) {
  const m = {};
  const re = /(?:public|private)\s+static\s+final\s+String\s+(\w+)\s*=\s*"([^"]*)"\s*;/g;
  let x;
  while ((x = re.exec(src))) m[x[1]] = x[2];
  return m;
}

function resolveToken(tok, local, global) {
  const lit = /^"([^"]*)"$/.exec(tok);
  if (lit) return lit[1];
  const q = /^CabinetConstants\.(\w+)$/.exec(tok);
  if (q) return global[q[1]] ?? null;
  if (/^\w+$/.test(tok)) return local[tok] ?? null;
  return null;
}

/** 从 map.put("<family>", t(..., m(k1,label1,...))) 自动提取 key 集合。 */
function dictFamily(src, family, local, global) {
  const i = src.indexOf(`map.put("${family}",`);
  if (i < 0) return null;
  const mIdx = src.indexOf('m(', i);
  if (mIdx < 0) return null;
  const args = splitTop(balanced(src, mIdx + 2));
  const keys = [];
  for (let k = 0; k < args.length; k += 2) {
    const v = resolveToken(args[k], local, global);
    if (!v) return null;
    keys.push(v);
  }
  return keys;
}

/** shared-dict 同名族的键集合（花括号平衡，兼容单行/多行对象）。 */
function sharedFamily(ts, family) {
  const m = new RegExp(`\\b${family}\\s*:\\s*\\{`).exec(ts);
  if (!m) return null;
  const body = balanced(ts, m[0].length + m.index, '{', '}');
  return [...body.matchAll(/([A-Z][A-Z0-9_]*)\s*:/g)].map((x) => x[1]);
}

/** 解析迁移里每条 ADD CONSTRAINT 的 CHECK 真谓词（不 grep 注释）。 */
function extractChecks(sql) {
  const out = [];
  const re =
    /ALTER\s+TABLE\s+(\w+)\s+ADD\s+CONSTRAINT\s+(\w+)\s+CHECK\s*\(\s*(\w+)\s+IN\s*\(([^)]*)\)\s*\)\s*(NOT\s+VALID)?/gi;
  let m;
  while ((m = re.exec(sql))) {
    out.push({
      table: m[1],
      constraint: m[2],
      column: m[3],
      values: [...m[4].matchAll(/'([^']*)'/g)].map((x) => x[1]),
      notValid: !!m[5],
      index: m.index
    });
  }
  return out;
}

/** R6：从全部 V*.sql 的 CREATE TABLE 块 + ALTER TABLE ADD COLUMN 自动提取 table.column -> DEFAULT 字面量。 */
function collectDdlDefaults(sqlFiles) {
  const map = new Map();
  for (const [, raw] of sqlFiles) {
    const s = maskSql(raw);
    const re = /CREATE\s+TABLE\s+(?:IF\s+NOT\s+EXISTS\s+)?(\w+)\s*\(/gi;
    let m;
    while ((m = re.exec(s))) {
      const table = m[1];
      const body = balanced(s, m.index + m[0].length);
      for (const part of splitTop(body)) {
        const cm =
          /^(\w+)\s+(?:VARCHAR|CHARACTER\s+VARYING|TEXT|SMALLINT|INT|INTEGER|BIGINT|NUMERIC|BOOLEAN)\b/i.exec(
            part
          );
        if (!cm) continue;
        const dm = /DEFAULT\s+'([^']*)'/i.exec(part);
        map.set(`${table}.${cm[1]}`, dm ? dm[1] : null);
      }
    }
    // ALTER TABLE <t> ... ; 内逐条 ADD COLUMN [IF NOT EXISTS] <col> <type> ... DEFAULT 'X'
    // （覆盖 V18 多子句 ALTER / V96 等追加列的默认值形态；一条 ALTER 可含多个逗号分隔 ADD COLUMN）
    const alterRe = /ALTER\s+TABLE\s+(?:IF\s+NOT\s+EXISTS\s+)?(\w+)\b([\s\S]*?);/gi;
    let alt;
    while ((alt = alterRe.exec(s))) {
      const table = alt[1];
      const body = alt[2];
      const addRe =
        /ADD\s+COLUMN\s+(?:IF\s+NOT\s+EXISTS\s+)?(\w+)\s+(?:VARCHAR|CHARACTER\s+VARYING|TEXT|SMALLINT|INT|INTEGER|BIGINT|NUMERIC|BOOLEAN)\b([^,;]*)/gi;
      let add;
      while ((add = addRe.exec(body))) {
        // 无 DEFAULT 的追加列同样登记为 null（V622 power_supply_status 形态），
        // 否则 R6 对这类列恒报「找不到列」；已有 DEFAULT 记录时不被无默认值形态覆盖。
        const dm = /DEFAULT\s+'([^']*)'/i.exec(add[2]);
        const key = `${table}.${add[1]}`;
        if (dm) map.set(key, dm[1]);
        else if (!map.has(key)) map.set(key, null);
      }
    }
  }
  return map;
}

/** R8：按版本序回放 DDL 取 table.column 终宽（VARCHAR(n)=n，TEXT=Infinity）。 */
function migrationVersion(path) {
  const m = /\/(?:V(\d+)__|R__)/.exec(path);
  return m && m[1] ? Number(m[1]) : Number.MAX_SAFE_INTEGER;
}
function collectColumnWidths(sqlFiles) {
  const map = new Map();
  const ordered = [...sqlFiles].sort(
    (a, b) => migrationVersion(a[0]) - migrationVersion(b[0]) || a[0].localeCompare(b[0])
  );
  const widthOf = (type, n) => (/^TEXT$/i.test(type) ? Infinity : Number(n));
  for (const [, raw] of ordered) {
    const s = maskSql(raw);
    const createRe = /CREATE\s+TABLE\s+(?:IF\s+NOT\s+EXISTS\s+)?(\w+)\s*\(/gi;
    let m;
    while ((m = createRe.exec(s))) {
      const table = m[1];
      const body = balanced(s, m.index + m[0].length);
      for (const part of splitTop(body)) {
        const cm = /^(\w+)\s+(VARCHAR|CHARACTER\s+VARYING|TEXT)(?:\s*\(\s*(\d+)\s*\))?/i.exec(part);
        if (cm) map.set(`${table}.${cm[1]}`, widthOf(cm[2], cm[3]));
      }
    }
    const alterRe = /ALTER\s+TABLE\s+(?:IF\s+NOT\s+EXISTS\s+)?(\w+)\b([\s\S]*?);/gi;
    let alt;
    while ((alt = alterRe.exec(s))) {
      const table = alt[1];
      const body = alt[2];
      for (const add of body.matchAll(
        /ADD\s+COLUMN\s+(?:IF\s+NOT\s+EXISTS\s+)?(\w+)\s+(VARCHAR|CHARACTER\s+VARYING|TEXT)(?:\s*\(\s*(\d+)\s*\))?/gi
      )) {
        map.set(`${table}.${add[1]}`, widthOf(add[2], add[3]));
      }
      for (const chg of body.matchAll(
        /ALTER\s+COLUMN\s+(\w+)\s+(?:SET\s+DATA\s+)?TYPE\s+(VARCHAR|CHARACTER\s+VARYING|TEXT)(?:\s*\(\s*(\d+)\s*\))?/gi
      )) {
        map.set(`${table}.${chg[1]}`, widthOf(chg[2], chg[3]));
      }
    }
  }
  return map;
}

/** R7：@TableName -> 实体类；带类名锚点的状态写入值（字面量 / 唯一常量 / CabinetConstants）。
 *  🔴 键 = `${cls}::${getter}`（按 getter 精确锚定）：DeviceInfo（status/online_status/lifecycle_status）、
 *  WarehouseOutbound（status/handover_status）等同实体多状态列，若按实体类聚合会把 A 列写入值错拿去
 *  对 B 列 CHECK（铁律 84② 判据贴真实责任边界）。 */
function collectWriterValues(javaFiles, global) {
  const t2c = new Map();
  for (const [p, raw] of javaFiles) {
    const m = /@TableName\("(\w+)"\)/.exec(raw);
    if (m)
      t2c.set(
        m[1],
        p
          .split('/')
          .pop()
          .replace(/\.java$/, '')
      );
  }
  const consts = new Map();
  for (const [, raw] of javaFiles) {
    for (const m of maskJava(raw).matchAll(
      /static\s+final\s+String\s+(\w+)\s*=\s*"([A-Z][A-Z0-9_]*)"\s*;/g
    )) {
      if (!consts.has(m[1])) consts.set(m[1], new Set());
      consts.get(m[1]).add(m[2]);
    }
  }
  const byClass = new Map();
  for (const [, raw] of javaFiles) {
    const s = maskJava(raw);
    const re =
      /set\s*\(\s*([A-Z]\w*)::(get(?:Status|[A-Za-z]*Status))\s*,\s*("[^"]*"|CabinetConstants\.\w+|[A-Z][A-Z0-9_]*)\s*\)/g;
    for (const m of s.matchAll(re)) {
      const cls = m[1],
        getter = m[2],
        tok = m[3];
      let vals = [];
      if (tok.startsWith('"')) vals = [tok.slice(1, -1)];
      else if (tok.startsWith('CabinetConstants.')) {
        const v = global[tok.split('.')[1]];
        if (v) vals = [v];
      } else {
        const set = consts.get(tok);
        // 同名常量映射到多个值时放弃（歧义 ⇒ 不判，避免假红）
        if (set && set.size === 1) vals = [...set];
      }
      const key = `${cls}::${getter}`;
      if (!byClass.has(key)) byClass.set(key, new Set());
      for (const v of vals) byClass.get(key).add(v);
    }
  }
  return { t2c, byClass };
}

function evaluate(input) {
  const { read, sqlFiles, javaFiles } = input;
  const problems = [];
  const bad = (msg) => problems.push(msg);
  const boot = maskJava(read(P.bootstrap));
  const global = collectConstants(maskJava(read(P.constants)));
  const local = collectConstants(boot);
  const ts = maskJava(read(P.dictTs));
  const bench = read(P.bench);
  const inv = JSON.parse(read(P.inv));

  // ── 汇总全部登记迁移的 CHECK 谓词，并记录每条约束属于哪个迁移 ──
  const byConstraint = new Map();
  const constraintFile = new Map();
  for (const path of MIGRATIONS) {
    const raw = read(path);
    const sql = maskSql(raw);
    const checks = extractChecks(sql);
    const addCount = (sql.match(/\bADD\s+CONSTRAINT\b/gi) || []).length;
    if (!addCount) bad(`${path}: 没有任何 ADD CONSTRAINT（R3 判据失效）`);
    if (addCount !== checks.length)
      bad(`${path}: 存在无法解析成 CHECK (col IN (...)) 的 ADD CONSTRAINT`);
    for (const c of checks) {
      if (byConstraint.has(c.constraint)) {
        // 枚举扩展允许「后续迁移先 DROP 再 ADD 同名约束」；没有 DROP 的直接重名仍是错误。
        // 第 N 次重建必须有第 N 次 DROP 出现在它**之前**（ADD…DROP 顺序或一次 DROP 放行多次重建都不算）。
        const droppedBefore = (
          sql
            .slice(0, c.index)
            .match(
              new RegExp(`DROP\\s+CONSTRAINT\\s+(?:IF\\s+EXISTS\\s+)?${c.constraint}\\b`, 'gi')
            ) || []
        ).length;
        const addedBefore =
          (
            sql
              .slice(0, c.index)
              .match(new RegExp(`ADD\\s+CONSTRAINT\\s+${c.constraint}\\b`, 'gi')) || []
          ).length + 1;
        if (droppedBefore < addedBefore) {
          bad(`约束名重复：${c.constraint}（${constraintFile.get(c.constraint)} 与 ${path}）`);
        }
      }
      byConstraint.set(c.constraint, c);
      constraintFile.set(c.constraint, path);
      if (!c.notValid)
        bad(`${c.constraint} 缺 NOT VALID（会全表扫并持 ACCESS EXCLUSIVE，核心老表禁止）`);
    }
    // VALIDATE 判据（2026-12-30 V671 收窄兼容）：登记迁移默认禁 VALIDATE
    // （大表全扫 + 存量脏值会让 Flyway 失败＝部署失败，解耦为部署前脏值
    // 探针后的运维动作）。唯一例外：V671 原稿含两条 VALIDATE 且已在本地
    // 库执行、checksum 已落 flyway_schema_history，删改文件迎合门禁会造成
    // checksum mismatch——已执行迁移不改 checksum（同 V667 头格式兼容
    // 先例），故仅对 V671 原稿确切的两条（表名+约束名精确匹配、数量恰好
    // 2）登记豁免；V671 出现第三条/删一条/改表/改约束名、其他登记迁移
    // 出现任何 VALIDATE，仍判红。判据只收紧不放宽，豁免不外溢。
    const validateStmts = [
      ...sql.matchAll(
        /\bALTER\s+TABLE\s+(?:ONLY\s+)?"?([A-Za-z_]\w*)"?\s+VALIDATE\s+CONSTRAINT\s+"?([A-Za-z_]\w*)"?/gi
      )
    ].map((m) => `${m[1].toLowerCase()}.${m[2].toLowerCase()}`);
    const validateCount = (sql.match(/\bVALIDATE\s+CONSTRAINT\b/gi) || []).length;
    const v671ValidateExempt =
      path === `${MIG_DIR}/V671__notification_outbox_closed_and_writeoff_idempotency.sql` &&
      validateCount === 2 &&
      validateStmts.length === 2 &&
      validateStmts.includes(
        'notification_dispatch_outbox.chk_notification_dispatch_outbox_status'
      ) &&
      validateStmts.includes('notification_log.chk_notification_log_status');
    if (validateCount && !v671ValidateExempt)
      bad(`${path}: 出现 VALIDATE CONSTRAINT（大表全扫 + 存量脏值会让 Flyway 失败＝部署失败）`);

    // ── R4 迁移头（中危 61 放宽）：KIND=schema 可带括注；COMPETITOR_REF 可为
    // CB 编号（带括注）或 not-applicable/不适用+括注理由。头格式过严曾诱发
    // 改已执行迁移头迎合门禁（V667 checksum 不一致），故兼容既有写法；
    // 无理由 N/A、非法编号、台账不存在编号仍判红。
    const ref = /^--\s*COMPETITOR_REF\s*:\s*(.+)$/im.exec(raw);
    if (!ref) bad(`${path}: 迁移头缺 COMPETITOR_REF`);
    else if (/^(not-applicable|不适用)\s*[（(].+[）)]\s*$/.test(ref[1].trim())) {
      // 既有表扩域/补约束类迁移的合法不适用声明（须带理由）
    } else
      for (const part of ref[1].split(',').map((x) => x.trim())) {
        const id = /^(CB-\d{3})(?!\d)/.exec(part)?.[1];
        if (!id) bad(`${path}: COMPETITOR_REF 引用了非法编号「${part}」`);
        else if (!bench.includes(`### ${id}`)) bad(`COMPETITOR_REF 引用了台账里不存在的 ${id}`);
      }
    if (!/^--\s*MIGRATION_KIND\s*:\s*schema\s*(?:[（(].*[）)])?\s*$/im.test(raw))
      bad(`${path}: 迁移头 MIGRATION_KIND 必须是 schema（可带括注，本迁移无 DML）`);
  }

  const ddlDefaults = collectDdlDefaults(sqlFiles);
  const { t2c, byClass } = collectWriterValues(javaFiles, global);

  // ── R1 登记制：表名/列名/约束名/迁移文件四要素一一对应 ──
  if (!Array.isArray(inv.tables) || !inv.tables.length) bad('清单里没有任何已对齐表');
  for (const t of inv.tables || []) {
    const c = byConstraint.get(t.constraint);
    if (!c) {
      bad(`迁移里找不到约束 ${t.constraint}（清单登记了 ${t.table}.${t.column}）`);
      continue;
    }
    if (c.table !== t.table || c.column !== t.column)
      bad(
        `${t.constraint} 的表/列与清单不一致（迁移=${c.table}.${c.column}，清单=${t.table}.${t.column}）`
      );
    const expected = `${MIG_DIR}/${t.migration}`;
    if (!MIGRATIONS.includes(expected))
      bad(`${t.constraint}: 清单 migration 字段「${t.migration}」不在已登记迁移列表里`);
    else if (constraintFile.get(t.constraint) !== expected)
      bad(`${t.constraint}: 实际在 ${constraintFile.get(t.constraint)}，清单却登记 ${expected}`);
  }

  // ── R2 自动对齐 + R6 DEFAULT + R7 源码锚点写入值 ──
  const emit = [];
  for (const t of inv.tables || []) {
    const fromDict = dictFamily(boot, t.dictFamily, local, global);
    const fromTs = sharedFamily(ts, t.dictFamily);
    const c = byConstraint.get(t.constraint);
    if (fromDict === null) {
      bad(`字典族 ${t.dictFamily} 无法从 SysDictBootstrap 自动提取（常量解析失败）`);
      continue;
    }
    if (fromTs === null) {
      bad(`shared-dict 找不到同名族 ${t.dictFamily}`);
      continue;
    }
    if (!eq(fromDict, fromTs))
      bad(`${t.dictFamily} 跨端不同源：SysDictBootstrap=[${fromDict}] vs shared-dict=[${fromTs}]`);
    if (c && !eq(c.values, fromDict))
      bad(
        `${t.constraint} 的 CHECK 值域与字典族不同源：CHECK=[${c.values}] vs ${t.dictFamily}=[${fromDict}]`
      );

    // R6：DDL DEFAULT ⊆ CHECK 值域
    const key = `${t.table}.${t.column}`;
    if (!ddlDefaults.has(key)) bad(`DDL 里找不到列 ${key}，无法校验 DEFAULT（R6 判据失效）`);
    else {
      const dv = ddlDefaults.get(key);
      if (dv !== null && c && !c.values.includes(dv))
        bad(`${key} 的 DDL DEFAULT '${dv}' 不在 CHECK 值域（默认插入会被拒）`);
    }

    // R7：带类名锚点的源码写入值 ⊆ CHECK 值域（按列名推 getter 精确锚定，防同实体多状态列跨列污染）
    const cls = t2c.get(t.table);
    const expectedGetter =
      'get' +
      t.column
        .split('_')
        .map((s) => s.charAt(0).toUpperCase() + s.slice(1))
        .join('');
    const writers =
      cls && byClass.get(`${cls}::${expectedGetter}`)
        ? [...byClass.get(`${cls}::${expectedGetter}`)].sort()
        : [];
    if (cls && c)
      for (const v of writers)
        if (!c.values.includes(v))
          bad(`${key} 源码锚点写入值 '${v}' 不在 CHECK 值域（上线写入会失败）`);

    emit.push({
      ...t,
      entity: cls ?? null,
      ddlDefault: ddlDefaults.get(key) ?? null,
      writerValues: writers,
      dictValues: fromDict.sort(),
      sharedValues: fromTs.sort(),
      checkValues: c ? [...c.values].sort() : null
    });
  }

  // ── R8 列宽装得下值域最长值（V647 形态：三方对齐但 VARCHAR(16) 写不进长状态）──
  const widths = collectColumnWidths(sqlFiles);
  for (const t of inv.tables || []) {
    const c = byConstraint.get(t.constraint);
    if (!c || !c.values.length) continue;
    const longest = c.values.reduce((a, b) => (b.length > a.length ? b : a));
    const w = widths.get(`${t.table}.${t.column}`);
    if (w !== undefined && w < longest.length)
      bad(
        `${t.table}.${t.column} 列宽 VARCHAR(${w}) 装不下状态值 '${longest}'（${longest.length} 字符）——写入会被列宽拒绝，须扩列宽迁移（同 V647）`
      );
  }

  // ── R9 V479 后状态 CHECK 最后定义必须登记（V639/V640 未登记全盲形态）──
  const registered = new Set(MIGRATIONS);
  const lastDef = new Map(); // table.column -> {path, version}
  for (const [path, raw] of sqlFiles) {
    const version = migrationVersion(path);
    if (version <= 479) continue;
    const sql = maskSql(raw);
    const defs = extractChecks(sql).map((c) => ({ table: c.table, column: c.column }));
    // CREATE TABLE 内联 CHECK (status IN (...)) 同样是状态域定义，不得绕过登记
    const createRe = /CREATE\s+TABLE\s+(?:IF\s+NOT\s+EXISTS\s+)?(\w+)\s*\(/gi;
    let cm;
    while ((cm = createRe.exec(sql))) {
      const body = balanced(sql, cm.index + cm[0].length);
      for (const part of splitTop(body)) {
        const im = /CHECK\s*\(\s*(\w+)\s+IN\s*\(/i.exec(part);
        if (im) defs.push({ table: cm[1], column: im[1] });
      }
    }
    for (const d of defs) {
      if (!/(^|_)status$/.test(d.column)) continue;
      const key = `${d.table}.${d.column}`;
      const prev = lastDef.get(key);
      if (!prev || version >= prev.version) lastDef.set(key, { path, version });
    }
  }
  for (const [key, def] of lastDef) {
    if (!registered.has(def.path))
      bad(
        `${key} 的状态 CHECK 最后定义在未登记迁移 ${def.path}——须登记进 check-status-enum-parity 的 MIGRATIONS + status-check-inventory + 字典族（同 V643/V647/V649），未登记时三方对齐全盲`
      );
  }

  // ── R9b V479 后新增状态列无 CHECK 不得绕过登记（中危 57/61）──
  const inventoried = new Set((inv.tables || []).map((t) => `${t.table}.${t.column}`));
  const excluded = new Set(inv.excludedColumns || []);
  const checkedColumns = new Set(lastDef.keys());
  for (const t of inv.tables || []) checkedColumns.add(`${t.table}.${t.column}`);
  for (const [, raw] of sqlFiles) {
    for (const c of extractChecks(maskSql(raw))) checkedColumns.add(`${c.table}.${c.column}`);
  }
  for (const [path, raw] of sqlFiles) {
    const version = migrationVersion(path);
    if (version <= 479) continue;
    const sql = maskSql(raw);
    const addRe =
      /ALTER\s+TABLE\s+(\w+)[\s\S]*?ADD\s+COLUMN\s+(?:IF\s+NOT\s+EXISTS\s+)?(\w+)\s+(?:VARCHAR|TEXT|CHAR)\b/gi;
    let am;
    while ((am = addRe.exec(sql))) {
      const table = am[1];
      const column = am[2];
      const isStateColumn =
        /(^|_)status$/.test(column) || (table === 'repair_ticket' && column === 'source');
      if (!isStateColumn) continue;
      const key = `${table}.${column}`;
      if (checkedColumns.has(key) || inventoried.has(key) || excluded.has(key)) continue;
      bad(
        `${key} 在 ${path} 新增状态列但无 CHECK 定义——须补 NOT VALID CHECK 并登记 inventory + 字典族，或登记 excludedColumns 说明理由`
      );
    }
  }

  // ── R5 欠账棘轮：baselineMissingCheck − 已覆盖 = maxPendingColumns，只减不增 ──
  const base = Number(inv.baselineMissingCheck);
  if (!Number.isInteger(base) || base !== 87)
    bad(
      `baselineMissingCheck=${inv.baselineMissingCheck} 必须是 dev 实测的 87（禁止改口径做小欠账）`
    );
  const derived = base - (inv.tables || []).length;
  if (inv.maxPendingColumns !== derived)
    bad(
      `maxPendingColumns=${inv.maxPendingColumns} 与派生值 ${derived} 不符（新增表必须同步减小欠账，禁止改大）`
    );

  return { problems, emit };
}

const diskRead = (p) => readFileSync(join(ROOT, p), 'utf8');
const md5 = (s) => createHash('md5').update(s).digest('hex');

function diskScan(dir, re) {
  const out = [];
  const walk = (rel) => {
    let entries;
    try {
      entries = readdirSync(join(ROOT, rel), { withFileTypes: true });
    } catch {
      return;
    }
    for (const e of entries) {
      const p = `${rel}/${e.name}`;
      if (e.isDirectory()) walk(p);
      else if (re.test(e.name)) out.push([p, diskRead(p)]);
    }
  };
  walk(dir);
  return out;
}

function baselineInput() {
  const sqlFiles = diskScan(MIG_DIR, /\.sql$/);
  const javaFiles = diskScan(JAVA_SCAN_DIR, /\.java$/);
  const staticPaths = [...Object.values(P), ...MIGRATIONS];
  const all = new Map();
  for (const p of staticPaths) if (!all.has(p)) all.set(p, diskRead(p));
  for (const [p, c] of [...sqlFiles, ...javaFiles]) if (!all.has(p)) all.set(p, c);
  return { sqlFiles, javaFiles, paths: [...all.keys()], all };
}

function selfTest() {
  const base = baselineInput();
  const before = new Map(base.paths.map((p) => [p, md5(base.all.get(p))]));
  const V464 = MIGRATIONS[0],
    V465 = MIGRATIONS[1],
    V466 = MIGRATIONS[2];
  const DDL_WITHDRAW = `${MIG_DIR}/V139__merchant_withdraw.sql`;
  const MAPPER_WITHDRAW =
    'services/trade-service/src/main/java/com/aicabinet/trade/mapper/MerchantWithdrawRequestMapper.java';

  const mutations = [
    ['CHECK 漏一个合法状态', V464, (s) => s.replace("'DISPUTED',", ''), 'CHECK 值域与字典族不同源'],
    [
      '字典族新增状态但没同步约束',
      P.bootstrap,
      (s) =>
        s.replace(
          '"DISPUTED", "争议中", "REFUNDED", "已退款", "PARTIAL_REFUNDED", "部分退款",',
          '"DISPUTED", "争议中", "ARCHIVED", "已归档", "REFUNDED", "已退款", "PARTIAL_REFUNDED", "部分退款",'
        ),
      'CHECK 值域与字典族不同源'
    ],
    [
      '跨端 shared-dict 删一个键',
      P.dictTs,
      (s) => s.replace("  order_status: {\n    PENDING: '待支付',", '  order_status: {\n'),
      '跨端不同源'
    ],
    ['去掉 NOT VALID', V464, (s) => s.replace('NOT VALID;', ';'), '缺 NOT VALID'],
    [
      '迁移里偷偷加 VALIDATE',
      V466,
      (s) => s + '\nALTER TABLE purchase_order VALIDATE CONSTRAINT chk_purchase_order_status;\n',
      'VALIDATE CONSTRAINT'
    ],
    [
      '删迁移头 COMPETITOR_REF',
      V465,
      (s) => s.replace(/^--\s*COMPETITOR_REF.*$/m, ''),
      '缺 COMPETITOR_REF'
    ],
    [
      'COMPETITOR_REF 引用不存在编号',
      V465,
      (s) => s.replace('COMPETITOR_REF: CB-036', 'COMPETITOR_REF: CB-999'),
      '台账里不存在'
    ],
    [
      'MIGRATION_KIND 被改掉',
      V466,
      (s) => s.replace('MIGRATION_KIND: schema', 'MIGRATION_KIND: backfill'),
      'MIGRATION_KIND'
    ],
    [
      'COMPETITOR_REF 无理由 N/A 仍判红（中危 61）',
      MIGRATIONS[MIGRATIONS.length - 1],
      (s) => s.replace(/COMPETITOR_REF: not-applicable.*/, 'COMPETITOR_REF: N/A'),
      '非法编号'
    ],
    [
      'V669 删 device_fault_report CHECK（R9b/登记咬住）',
      MIGRATIONS[25],
      (s) =>
        s.replace(/ALTER TABLE device_fault_report\n  ADD CONSTRAINT[\s\S]*?NOT VALID;\n?/, ''),
      '找不到约束'
    ],
    [
      '清单改错 dictFamily',
      P.inv,
      (s) => s.replace('"order_status"', '"order_status_v2"'),
      '无法从 SysDictBootstrap 自动提取'
    ],
    [
      '欠账棘轮被改大',
      P.inv,
      (s) => s.replace(/"maxPendingColumns": \d+/, '"maxPendingColumns": 90'),
      '欠账'
    ],
    [
      '基线口径被改小',
      P.inv,
      (s) => s.replace('"baselineMissingCheck": 87', '"baselineMissingCheck": 60'),
      'baselineMissingCheck'
    ],
    [
      '清单与迁移约束名对不上',
      P.inv,
      (s) => s.replace('chk_cabinet_order_status', 'chk_cabinet_order_status_v2'),
      '找不到约束'
    ],
    [
      '清单 migration 字段指错文件',
      P.inv,
      (s) =>
        s.replace(
          '"migration": "V467__status_check_batch4_dispute.sql"',
          '"migration": "V465__status_check_batch2_fund.sql"'
        ),
      '实际在'
    ],
    [
      '新迁移删掉一条约束',
      MIGRATIONS[3],
      (s) => s.replace(/ALTER TABLE repair_ticket[\s\S]*?NOT VALID;\n/, ''),
      '找不到约束'
    ],
    [
      'DDL DEFAULT 改成族外值',
      DDL_WITHDRAW,
      (s) => s.replace("DEFAULT 'PENDING_REVIEW'", "DEFAULT 'TOTALLY_BOGUS'"),
      'DDL DEFAULT'
    ],
    [
      'ALTER 加列 DEFAULT 越界',
      `${MIG_DIR}/V68__enhance_existing_tables.sql`,
      (s) => s.replace("DEFAULT 'ACTIVE'", "DEFAULT 'TOTALLY_BOGUS'"),
      'DDL DEFAULT'
    ],
    [
      '源码锚点写入越界值',
      MAPPER_WITHDRAW,
      (s) =>
        s.replace(
          'set(MerchantWithdrawRequest::getStatus, "PAYING")',
          'set(MerchantWithdrawRequest::getStatus, "TOTALLY_BOGUS")'
        ),
      '源码锚点写入值'
    ],
    [
      '新链迁移删掉一条约束',
      MIGRATIONS[6],
      (s) => s.replace(/ALTER TABLE merchant[\s\S]*?NOT VALID;\n/, ''),
      '找不到约束'
    ],
    ['新链迁移去掉 NOT VALID', MIGRATIONS[7], (s) => s.replace('NOT VALID;', ';'), '缺 NOT VALID'],
    [
      '新链 CHECK 漏一个合法状态',
      MIGRATIONS[6],
      (s) => s.replace(",'PENDING'", ''),
      'CHECK 值域与字典族不同源'
    ],
    [
      'V472 迁移删掉一条约束',
      MIGRATIONS[8],
      (s) => s.replace(/ALTER TABLE sys_dict_data[\s\S]*?NOT VALID;\n/, ''),
      '找不到约束'
    ],
    ['V472 迁移去掉 NOT VALID', MIGRATIONS[8], (s) => s.replace('NOT VALID;', ';'), '缺 NOT VALID'],
    [
      'V472 CHECK 漏一个合法状态',
      MIGRATIONS[8],
      (s) =>
        s.replace(/CHECK \(status IN \('ACTIVE','INACTIVE'\)\)/, "CHECK (status IN ('ACTIVE'))"),
      'CHECK 值域与字典族不同源'
    ],
    [
      'V473 迁移删掉一条约束',
      MIGRATIONS[9],
      (s) => s.replace(/ALTER TABLE ops_department[\s\S]*?NOT VALID;\n/, ''),
      '找不到约束'
    ],
    ['V473 迁移去掉 NOT VALID', MIGRATIONS[9], (s) => s.replace('NOT VALID;', ';'), '缺 NOT VALID'],
    [
      'V473 CHECK 漏一个合法状态',
      MIGRATIONS[9],
      (s) =>
        s.replace(/CHECK \(status IN \('ACTIVE','INACTIVE'\)\)/, "CHECK (status IN ('ACTIVE'))"),
      'CHECK 值域与字典族不同源'
    ],
    [
      'V474 迁移删掉一条约束',
      MIGRATIONS[10],
      (s) => s.replace(/ALTER TABLE user_info[\s\S]*?NOT VALID;\n/, ''),
      '找不到约束'
    ],
    [
      'V474 迁移去掉 NOT VALID',
      MIGRATIONS[10],
      (s) => s.replace('NOT VALID;', ';'),
      '缺 NOT VALID'
    ],
    [
      'V474 CHECK 漏 DELETED（复活第 10 批陷阱）',
      MIGRATIONS[10],
      (s) =>
        s.replace(
          /CHECK \(status IN \('ACTIVE','INACTIVE','DELETED'\)\)/,
          "CHECK (status IN ('ACTIVE','INACTIVE'))"
        ),
      'CHECK 值域与字典族不同源'
    ],
    [
      'V475 迁移删掉一条约束',
      MIGRATIONS[11],
      (s) => s.replace(/ALTER TABLE device_sku_lot[\s\S]*?NOT VALID;\n/, ''),
      '找不到约束'
    ],
    [
      'V475 迁移去掉 NOT VALID',
      MIGRATIONS[11],
      (s) => s.replace('NOT VALID;', ';'),
      '缺 NOT VALID'
    ],
    [
      'V475 CHECK 漏一个合法状态（族=CHECK 严判）',
      MIGRATIONS[11],
      (s) =>
        s.replace(
          /CHECK \(status IN \('ON_SALE','NEAR_EXPIRY','BLOCKED','DEPLETED'\)\)/,
          "CHECK (status IN ('ON_SALE','NEAR_EXPIRY','BLOCKED'))"
        ),
      'CHECK 值域与字典族不同源'
    ],
    [
      'V475 多状态列跨列污染回归（R7 按 getter 锚定后仍须咬住）',
      MIGRATIONS[11],
      (s) =>
        s.replace(
          /CHECK \(lifecycle_status IN \('IDLE','INBOUND','DEPLOYED','RETURNING','RETIRED'\)\)/,
          "CHECK (lifecycle_status IN ('IDLE','INBOUND','RETURNING','RETIRED'))"
        ),
      'CHECK 值域与字典族不同源'
    ],
    [
      // approval_instance 最后定义已移 V663，V476 只剩 approval_task/user_coupon；
      // 删 instance 旧定义不再咬（最后定义覆盖），改删仍以 V476 为最后定义的 task。
      'V476 迁移删掉一条约束',
      MIGRATIONS[12],
      (s) => s.replace(/ALTER TABLE approval_task[\s\S]*?NOT VALID;\n/, ''),
      '找不到约束'
    ],
    [
      'V476 迁移去掉 NOT VALID',
      MIGRATIONS[12],
      (s) => s.replace('NOT VALID;', ';'),
      '缺 NOT VALID'
    ],
    [
      // instance 最后定义在 V663（扩 CANCELLED），分族判据须变异最后定义才咬得住。
      'V663 instance CHECK 混入 SKIPPED（分族判据）',
      MIGRATIONS[23],
      (s) =>
        s.replace(
          "CHECK (status IN ('PENDING','APPROVED','REJECTED','CANCELLED'))",
          "CHECK (status IN ('PENDING','APPROVED','REJECTED','CANCELLED','SKIPPED'))"
        ),
      'CHECK 值域与字典族不同源'
    ],
    [
      'V663 删掉 instance 最后定义（清单指回 V476 旧定义）',
      MIGRATIONS[23],
      (s) => s.replace(/ALTER TABLE approval_instance\n  ADD CONSTRAINT[\s\S]*?NOT VALID;\n?/, ''),
      '实际在'
    ],
    [
      'V663 instance CHECK 漏 CANCELLED（扩域收窄假绿测试）',
      MIGRATIONS[23],
      (s) =>
        s.replace(
          "CHECK (status IN ('PENDING','APPROVED','REJECTED','CANCELLED'))",
          "CHECK (status IN ('PENDING','APPROVED','REJECTED'))"
        ),
      'CHECK 值域与字典族不同源'
    ],
    [
      'V476 CHECK 漏 SKIPPED（task 域收窄假绿测试）',
      MIGRATIONS[12],
      (s) =>
        s.replace(
          /CHECK \(status IN \('PENDING','APPROVED','SKIPPED','REJECTED'\)\)/,
          "CHECK (status IN ('PENDING','APPROVED','REJECTED'))"
        ),
      'CHECK 值域与字典族不同源'
    ],
    [
      'V477 迁移删掉一条约束',
      MIGRATIONS[13],
      (s) => s.replace(/ALTER TABLE ota_device_report[\s\S]*?NOT VALID;\n/, ''),
      '找不到约束'
    ],
    [
      'V477 迁移去掉 NOT VALID',
      MIGRATIONS[13],
      (s) => s.replace('NOT VALID;', ';'),
      '缺 NOT VALID'
    ],
    [
      'V477 CHECK 漏 FAILED（升级域收窄假绿测试）',
      MIGRATIONS[13],
      (s) =>
        s.replace(
          /CHECK \(upgrade_status IN \('IDLE','DOWNLOADING','INSTALLING','SUCCESS','FAILED'\)\)/,
          "CHECK (upgrade_status IN ('IDLE','DOWNLOADING','INSTALLING','SUCCESS'))"
        ),
      'CHECK 值域与字典族不同源'
    ],
    [
      'V478 迁移删掉一条约束',
      MIGRATIONS[14],
      (s) => s.replace(/ALTER TABLE line_route[\s\S]*?NOT VALID;\n/, ''),
      '找不到约束'
    ],
    [
      'V478 迁移去掉 NOT VALID',
      MIGRATIONS[14],
      (s) => s.replace('NOT VALID;', ';'),
      '缺 NOT VALID'
    ],
    [
      'V478 CHECK 漏 ARCHIVED（线路域收窄假绿测试）',
      MIGRATIONS[14],
      (s) =>
        s.replace(/CHECK \(status IN \('ACTIVE','ARCHIVED'\)\)/, "CHECK (status IN ('ACTIVE'))"),
      'CHECK 值域与字典族不同源'
    ],
    [
      'V479 迁移删掉一条约束',
      MIGRATIONS[15],
      (s) => s.replace(/ALTER TABLE pull_off_task[\s\S]*?NOT VALID;\n/, ''),
      '找不到约束'
    ],
    [
      'V479 迁移去掉 NOT VALID',
      MIGRATIONS[15],
      (s) => s.replace('NOT VALID;', ';'),
      '缺 NOT VALID'
    ],
    [
      'V479 CHECK 漏 CAPTURED（预授权域收窄假绿测试）',
      MIGRATIONS[15],
      (s) =>
        s.replace(
          /CHECK \(preauth_status IN \('NONE','FROZEN','CAPTURED','RELEASED'\)\)/,
          "CHECK (preauth_status IN ('NONE','FROZEN','RELEASED'))"
        ),
      'CHECK 值域与字典族不同源'
    ],
    [
      '设备在线列 DDL DEFAULT 越界',
      `${MIG_DIR}/V1__init_schema.sql`,
      (s) =>
        s.replace(
          "online_status     VARCHAR(16)  NOT NULL DEFAULT 'OFFLINE'",
          "online_status     VARCHAR(16)  NOT NULL DEFAULT 'TOTALLY_BOGUS'"
        ),
      'DDL DEFAULT'
    ],
    [
      '后续迁移未 DROP 就重名（枚举扩展只允许先 DROP 再重建）',
      MIGRATIONS[16],
      (s) =>
        s +
        "\nALTER TABLE payment_reconciliation ADD CONSTRAINT chk_payment_reconciliation_status CHECK (status IN ('FAILED','MATCHED','MISMATCH','PENDING')) NOT VALID;\n",
      '约束名重复'
    ],
    [
      'COMPETITOR_REF 编号位数不对（CB-9999 不得当 CB-999 前缀放过）',
      MIGRATIONS[16],
      (s) => s.replace('COMPETITOR_REF: CB-061', 'COMPETITOR_REF: CB-9999'),
      '非法编号'
    ],
    [
      // notification_log 最后定义已移 V667（扩 CLOSED），删/改 V513 旧定义不再咬；
      // NOT VALID 判据逐条查全部登记迁移，V513 那条仍有效保留。
      'V667 通知状态删掉最后定义（清单指回 V513 旧定义）',
      MIGRATIONS[24],
      (s) => s.replace(/ALTER TABLE notification_log\n  ADD CONSTRAINT[\s\S]*?NOT VALID;\n?/, ''),
      '实际在'
    ],
    [
      'V513 通知状态迁移去掉 NOT VALID',
      MIGRATIONS[17],
      (s) => s.replace('NOT VALID;', ';'),
      '缺 NOT VALID'
    ],
    [
      'V667 通知状态 CHECK 漏 FAILED',
      MIGRATIONS[24],
      (s) =>
        s.replace(
          "CHECK (status IN ('SENT', 'FAILED', 'CLOSED'))",
          "CHECK (status IN ('SENT', 'CLOSED'))"
        ),
      'CHECK 值域与字典族不同源'
    ],
    [
      'V667 通知状态 CHECK 漏 CLOSED（扩域收窄假绿测试）',
      MIGRATIONS[24],
      (s) =>
        s.replace(
          "CHECK (status IN ('SENT', 'FAILED', 'CLOSED'))",
          "CHECK (status IN ('SENT', 'FAILED'))"
        ),
      'CHECK 值域与字典族不同源'
    ],
    [
      'V671 outbox CHECK 漏 CLOSED（扩域收窄假绿测试）',
      MIGRATIONS[26],
      (s) =>
        s.replace(
          "CHECK (status IN ('PENDING', 'FAILED', 'SENT', 'DEAD', 'CLOSED'))",
          "CHECK (status IN ('PENDING', 'FAILED', 'SENT', 'DEAD'))"
        ),
      'CHECK 值域与字典族不同源'
    ],
    [
      'V671 追加第三条 VALIDATE（豁免恰好两条，第三条仍判红）',
      MIGRATIONS[26],
      (s) =>
        s +
        '\nALTER TABLE notification_dispatch_outbox VALIDATE CONSTRAINT chk_notification_dispatch_outbox_status;\n',
      'VALIDATE CONSTRAINT'
    ],
    [
      'V671 改 VALIDATE 约束名（豁免精确匹配，改名仍判红）',
      MIGRATIONS[26],
      (s) =>
        s.replace(
          'VALIDATE CONSTRAINT chk_notification_log_status',
          'VALIDATE CONSTRAINT chk_notification_log_status_v2'
        ),
      'VALIDATE CONSTRAINT'
    ],
    [
      'V671 删一条已执行 VALIDATE（改已执行迁移、数量不恰好 2 仍判红）',
      MIGRATIONS[26],
      (s) =>
        s.replace(
          '\nALTER TABLE notification_log\n  VALIDATE CONSTRAINT chk_notification_log_status;\n',
          '\n'
        ),
      'VALIDATE CONSTRAINT'
    ],
    [
      'V667 加 VALIDATE（V671 豁免不外溢到其他登记迁移）',
      MIGRATIONS[24],
      (s) =>
        s + '\nALTER TABLE notification_log VALIDATE CONSTRAINT chk_notification_log_status;\n',
      'VALIDATE CONSTRAINT'
    ],
    [
      'V675 供电状态 CHECK 漏 BATTERY（DO 块形态收口回归）',
      MIGRATIONS[27],
      (s) =>
        s.replace(
          "CHECK (power_supply_status IN ('MAINS', 'BATTERY'))",
          "CHECK (power_supply_status IN ('MAINS'))"
        ),
      'CHECK 值域与字典族不同源'
    ],
    [
      'V649 调整单迁移删掉约束',
      MIGRATIONS[21],
      (s) =>
        s.replace(
          /ALTER TABLE merchant_settlement_bill_adjustment\n  ADD CONSTRAINT[\s\S]*?NOT VALID;\n/,
          ''
        ),
      '找不到约束'
    ],
    [
      'V649 迁移去掉 NOT VALID',
      MIGRATIONS[21],
      (s) => s.replace('NOT VALID;', ';'),
      '缺 NOT VALID'
    ],
    [
      'V649 调整单 CHECK 漏 CANCELLED（V640 值域收窄假绿测试）',
      MIGRATIONS[21],
      (s) =>
        s.replace(
          "CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'CANCELLED'))",
          "CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED'))"
        ),
      'CHECK 值域与字典族不同源'
    ],
    [
      'V649 在途账 CHECK 漏 CLOSED（损耗/退回结清写点越界测试）',
      MIGRATIONS[21],
      (s) =>
        s.replace(
          "CHECK (status IN ('IN_TRANSIT', 'PARTIALLY_RECEIVED', 'RECEIVED', 'CLOSED'))",
          "CHECK (status IN ('IN_TRANSIT', 'PARTIALLY_RECEIVED', 'RECEIVED'))"
        ),
      'CHECK 值域与字典族不同源'
    ],
    [
      'V647 列宽改回 VARCHAR(16)（BREAK_GLASS_PENDING 写不进回归）',
      MIGRATIONS[20],
      (s) =>
        s.replace(
          'ALTER TABLE system_config_change_request\n    ALTER COLUMN status TYPE VARCHAR(32);',
          'ALTER TABLE system_config_change_request\n    ALTER COLUMN status TYPE VARCHAR(16);'
        ),
      '列宽'
    ],
    [
      '未登记迁移新增状态 CHECK（V639/V640 全盲形态回归）',
      `${MIG_DIR}/V640__settlement_bill_adjustment_cancel.sql`,
      (s) =>
        s +
        "\nALTER TABLE ops_exception ADD CONSTRAINT chk_ops_exception_status_v2 CHECK (status IN ('OPEN')) NOT VALID;\n",
      '未登记迁移'
    ]
  ];
  let passed = 0;
  for (const [name, path, mutate, expect] of mutations) {
    const copy = new Map(base.all);
    const src = base.all.get(path);
    if (!src) {
      console.error(`[self-test] FAIL 基线缺少文件：${path}`);
      process.exit(1);
    }
    const mutated = mutate(src);
    if (mutated === src) {
      console.error(`[self-test] FAIL 变异未生效：${name}`);
      process.exit(1);
    }
    copy.set(path, mutated);
    const input = {
      read: (p) => copy.get(p),
      sqlFiles: base.sqlFiles.map(([p, c]) => [p, copy.get(p) ?? c]),
      javaFiles: base.javaFiles.map(([p, c]) => [p, copy.get(p) ?? c])
    };
    const { problems } = evaluate(input);
    if (!problems.length) {
      console.error(`[self-test] FAIL 变异未被咬住：${name}`);
      process.exit(1);
    }
    if (!problems.some((x) => x.includes(expect))) {
      console.error(`[self-test] FAIL 命中的不是预期判据「${expect}」：${name}`, problems);
      process.exit(1);
    }
    passed++;
  }
  // 反向：注释里复述旧写法不得假红（迁移头注释里本来就写了 CHECK/VALIDATE 示例）
  const withComment = new Map(base.all);
  withComment.set(
    V465,
    base.all.get(V465) +
      "\n-- 旧写法：ALTER TABLE x ADD CONSTRAINT bad CHECK (status IN ('BOGUS'));\n-- ALTER TABLE x VALIDATE CONSTRAINT bad;\n"
  );
  const cp = evaluate({
    read: (p) => withComment.get(p),
    sqlFiles: base.sqlFiles.map(([p, c]) => [p, withComment.get(p) ?? c]),
    javaFiles: base.javaFiles.map(([p, c]) => [p, withComment.get(p) ?? c])
  }).problems;
  if (cp.length) {
    console.error('[self-test] FAIL 注释里的旧写法造成假红：', cp);
    process.exit(1);
  }
  passed++;
  for (const p of base.paths)
    if (md5(diskRead(p)) !== before.get(p)) {
      console.error(`[self-test] FAIL 磁盘被改动：${p}`);
      process.exit(1);
    }
  console.log(
    `[check-status-enum-parity] self-test OK：${passed} 个变异/防假红断言全部符合，md5 零残留`
  );
  process.exit(0);
}

if (process.argv.includes('--self-test')) selfTest();
else {
  const base = baselineInput();
  const { problems, emit } = evaluate({
    read: diskRead,
    sqlFiles: base.sqlFiles,
    javaFiles: base.javaFiles
  });
  if (process.argv.includes('--emit')) {
    console.log(JSON.stringify(emit, null, 2));
    process.exit(problems.length ? 1 : 0);
  }
  if (problems.length) {
    console.error('[check-status-enum-parity] FAIL');
    for (const p of problems) console.error(`  - ${p}`);
    process.exit(1);
  }
  console.log(
    `[check-status-enum-parity] OK：${emit.length} 列三方自动对齐 + ${MIGRATIONS.length} 个登记迁移 ADD 全 NOT VALID（V671 已执行 VALIDATE 精确登记） + DDL DEFAULT/源码锚点单向包含 + 欠账棘轮=${base.all.get(P.inv) ? JSON.parse(base.all.get(P.inv)).maxPendingColumns : '?'}，9 组判据全绿`
  );
}
