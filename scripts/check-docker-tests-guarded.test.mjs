#!/usr/bin/env node
/**
 * `check-docker-tests-guarded.mjs` 的负向夹具（S8③/S8④：改判据必须同批动夹具）。
 *
 * 不 import 判据文件——它顶层就直接跑扫描（无 import.meta 守卫），import 会把整条门禁
 * 连着执行一遍，夹具失败时看到的会是门禁的报错而不是自己的断言。这里改为解析源码里的
 * `GUARDED` 字面量，逐条验登记内容本身的真实性。
 *
 *   node scripts/check-docker-tests-guarded.test.mjs
 */
import { existsSync, readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const TAG = '[check-docker-tests-guarded.test]';
const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const GATE = resolve(ROOT, 'scripts/check-docker-tests-guarded.mjs');
let checks = 0;
function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}

const src = readFileSync(GATE, 'utf8');
const body = src.slice(src.indexOf('GUARDED = new Map(['));
assert(body.length > 100, 'GUARDED 清单提取失败（结构变了要先同步本夹具）');

// 逐条：[ '路径', { job: '…', why: '…' } ]
const entries = [...body.matchAll(/\[\s*'([^']+\.java)'\s*,\s*\{([\s\S]*?)\}\s*\]/g)];
// 2026-12-01 合并批新增 5 条 *IT.java 登记（60 条）；
// 2026-12-27 补 V647/V648 迁移 SqlIT 两条后真实登记 70 条，下限随真实登记收紧，防止提取器失效时静默少读
// 2027-01-02 P0 验收修复批补 AcceptanceP0RecoverySqlIT / AcceptanceP0SettlementBillSqlIT 两条后真实登记 73 条，下限收紧 70→73
assert(entries.length >= 73, `GUARDED 条目数异常（读到 ${entries.length}，提取器可能失效）`);

const JOBS = new Set(['integration', 'build']);
let badJob = 0;
let thinWhy = 0;
let missing = 0;
let notTestcontainers = 0;
for (const [, rel, block] of entries) {
  const job = (block.match(/job:\s*'([^']+)'/) || [])[1];
  if (!job || !JOBS.has(job)) badJob++;
  const whyText = (block.match(/why:\s*([\s\S]*)$/) || ['', ''])[1].replace(/['+\s]/g, '');
  if (whyText.length < 20) thinWhy++;
  const abs = resolve(ROOT, rel);
  if (!existsSync(abs)) {
    missing++;
    continue;
  }
  if (!hasTestcontainersOrInherits(abs)) notTestcontainers++;
}
assert(badJob === 0, `有 ${badJob} 条登记缺少合法 job（integration/build）`);
assert(thinWhy === 0, `有 ${thinWhy} 条登记的 why 依据短于 20 字（空话登记=假守卫）`);
assert(missing === 0, `有 ${missing} 条登记指向不存在的测试文件（清单腐烂）`);
assert(
  notTestcontainers === 0,
  `有 ${notTestcontainers} 条登记的目标类不带 @Testcontainers（不是 Docker 依赖用例，不该占位）`
);

/**
 * 判据（check-docker-tests-guarded.mjs）的「发现列表」只认**文件自身行首**的
 * {@code @Testcontainers}，而 e2e/*E2ETest.java 靠继承 {@code AbstractContainerE2ETest}
 * 基类获得注解（基类带 {@code @Testcontainers(disabledWithoutDocker=true)}）——
 * 子类文件里没有这个字面量。夹具若只查文件自身，会把这类「靠继承获得 Docker 依赖」的
 * 合法用例误判成「普通测试塞进 GUARDED 占位」。故这里放宽：文件自身不含时，解析其
 * {@code extends X} 并在同目录找 X.java，基类含注解即视为合法。
 */
function hasTestcontainersOrInherits(abs) {
  const own = readFileSync(abs, 'utf8');
  if (own.includes('@Testcontainers')) return true;
  const m = /class\s+\w+\s+extends\s+([A-Za-z0-9_]+)/.exec(own);
  if (!m) return false;
  const parent = join(dirname(abs), `${m[1]}.java`);
  return existsSync(parent) && readFileSync(parent, 'utf8').includes('@Testcontainers');
}

// 本批新增条目（CB-086 欠款账龄查询）：正向用例，退成未登记/写错 job 都要红
const mine = entries.find(([, rel]) => rel.endsWith('WalletArrearsSqlIT.java'));
assert(
  !!mine,
  'WalletArrearsSqlIT 必须在 GUARDED 里登记（否则它只在有 Docker 时跑，CI 缺 Docker 就 0 用例假绿）'
);
assert(
  /job:\s*'integration'/.test(mine[2]),
  'WalletArrearsSqlIT 属 *IT.java ⇒ job 必须是 integration（failsafe）'
);

// V677 商户端下架标记真库 IT：退成未登记或写错 job 都要红
const v677It = entries.find(([, rel]) => rel.endsWith('MerchantSkuShelfSqlIT.java'));
assert(!!v677It, 'MerchantSkuShelfSqlIT 必须在 GUARDED 里登记');
assert(
  !!v677It && /job:\s*'integration'/.test(v677It[2]),
  'MerchantSkuShelfSqlIT 属 *IT.java ⇒ job 必须是 integration（failsafe）'
);
assert(
  /CDATA/.test(mine[2]),
  'WalletArrearsSqlIT 的 why 必须写明它守的是 mapper XML 那类 mock 单测抓不到的缺陷'
);

// R18-2/4/5 并发实证条目（51916f22 判据扩面）：正向用例，钉住批次原子扣/upsert 建档/CAS 失效三判据的 GUARDED 登记
const r18 = entries.find(([, rel]) => rel.endsWith('InventoryConsistencyR18IT.java'));
assert(
  !!r18,
  'InventoryConsistencyR18IT 必须在 GUARDED 里登记（R18-2/4/5 并发实证，判据扩面的正向用例）'
);
assert(
  /job:\s*'integration'/.test(r18[2]),
  'InventoryConsistencyR18IT 属 *IT.java ⇒ job 必须是 integration（failsafe）'
);

// 同族的第二条（CB-086 锁柜腿，2026-11-14）：它不在 integration/ 目录而在 service/ 包，
// 清单腐烂最容易发生在这种「路径不合常规」的条目上 ⇒ 逐条钉住登记的真实性与 why 的信息量。
const lock = entries.find(([, rel]) => rel.endsWith('WalletArrearsLockSqlIT.java'));
assert(
  !!lock,
  'WalletArrearsLockSqlIT 必须在 GUARDED 里登记（@Testcontainers(disabledWithoutDocker=true) 的类' +
    '一旦缺 Docker 就跑 0 用例，只有清单能证明它由 integration 守）'
);
assert(
  /job:\s*'integration'/.test(lock[2]),
  'WalletArrearsLockSqlIT 是 *IT.java ⇒ job 必须是 integration（failsafe），不能因放在 service 包就记成 build'
);
assert(
  /operator_id/.test(lock[2]) && /LIKE/.test(lock[2]),
  'WalletArrearsLockSqlIT 的 why 必须同时点名两条「mock 版替不掉」的腿：' +
    '锁柜原因要真的落库（下轮靠 LIKE 找回）与审计 operator_id 的 NOT NULL+FK 归一' +
    '——否则 why 会退化成「加了个 IT」这类空话登记'
);

// MA-271（2026-11-15）本批新增条目：月账单退款归日的真库实证。
// S8③：同批给 GUARDED 加了条目，夹具必须同批跟上——否则「登记了」只是把字符串塞进清单，
// 没有任何用例会阻止它被改名/删掉/写错 job。
const refundDay = entries.find(([, rel]) => rel.endsWith('MerchantBillRefundDaySqlIT.java'));
assert(
  !!refundDay,
  'MerchantBillRefundDaySqlIT 必须在 GUARDED 里登记（@Testcontainers(disabledWithoutDocker=true)' +
    ' 的类缺 Docker 时跑 0 用例，只有清单能证明它由 integration 守）'
);
assert(
  /job:\s*'integration'/.test(refundDay[2]),
  'MerchantBillRefundDaySqlIT 是 *IT.java ⇒ job 必须是 integration（failsafe）'
);
assert(
  /refunded_at/.test(refundDay[2]) && /追溯/.test(refundDay[2]),
  'why 必须点名两条 mock 单测抓不到的腿：退款按 refunded_at 归日与「历史月不被追溯改写」' +
    '——否则 why 会退化成「加了个 IT」这类空话登记'
);

// MA-311（2026-11-17）本批新增条目：V494 唯一索引真库实证（慢渠道 UAT 抓到的 409）。
// 同批补正向用例：该 IT 必须由 integration 守，且 why 要点名「痕迹/资金同号」判据。
const gwno = entries.find(([, rel]) => rel.endsWith('PaymentOperationGatewayNoIndexIT.java'));
assert(
  !!gwno,
  'PaymentOperationGatewayNoIndexIT 必须在 GUARDED 里登记（@Testcontainers 类缺 Docker 时跑 0 用例，' +
    '只有清单能证明它由 integration 守）'
);
assert(
  /job:\s*'integration'/.test(gwno[2]),
  'PaymentOperationGatewayNoIndexIT 是 *IT.java ⇒ job 必须是 integration（failsafe）'
);
assert(
  /同号/.test(gwno[2]) && /COMPLETED/.test(gwno[2]),
  'why 必须点名「审计痕迹行与 COMPLETED 资金行可同号、两条 COMPLETED 同号仍拦」判据' +
    '——否则 why 会退化成「加了个 IT」这类空话登记'
);

for (const name of ['ProcurementReceiveAllocationSqlIT', 'StartupStateSqlIT']) {
  const entry = entries.find(([, rel]) => rel.endsWith(`${name}.java`));
  assert(!!entry, `${name} 必须在 GUARDED 里登记，缺 Docker 时不能 0 用例假绿`);
  assert(/job:\s*'integration'/.test(entry[2]), `${name} 是 *IT.java ⇒ job 必须是 integration`);
}

const supplierFunding = entries.find(([, rel]) => rel.endsWith('SupplierFundingSafetySqlIT.java'));
assert(
  !!supplierFunding,
  'SupplierFundingSafetySqlIT 必须在 GUARDED 里登记（付款幂等与已付退货回滚的真库证据）'
);
assert(
  /job:\s*'integration'/.test(supplierFunding[2]),
  'SupplierFundingSafetySqlIT 是 *IT.java ⇒ job 必须是 integration（failsafe）'
);
assert(
  /付款/.test(supplierFunding[2]) && /回滚/.test(supplierFunding[2]),
  'SupplierFundingSafetySqlIT 的 why 必须点名付款只入账一次与退货整事务回滚两条真库判据'
);

const binFullChain = entries.find(([, rel]) => rel.endsWith('WarehouseBinFullChainSqlIT.java'));
assert(!!binFullChain, 'WarehouseBinFullChainSqlIT 必须在 GUARDED 里登记（货位全链路真库证据）');
assert(
  /job:\s*'integration'/.test(binFullChain[2]),
  'WarehouseBinFullChainSqlIT 是 *IT.java ⇒ job 必须是 integration（failsafe）'
);
assert(
  /bin_id/.test(binFullChain[2]) && /错仓/.test(binFullChain[2]),
  'WarehouseBinFullChainSqlIT 的 why 必须点名流水 bin_id 与错仓货位拒绝判据'
);

const settlementAdjustment = entries.find(([, rel]) =>
  rel.endsWith('SettlementBillAdjustmentSqlIT.java')
);
assert(
  !!settlementAdjustment,
  'SettlementBillAdjustmentSqlIT 必须在 GUARDED 里登记（月结调整不可变真库证据）'
);
assert(
  /job:\s*'integration'/.test(settlementAdjustment[2]),
  'SettlementBillAdjustmentSqlIT 是 *IT.java ⇒ job 必须是 integration（failsafe）'
);
assert(
  /不可变/.test(settlementAdjustment[2]) && /APPROVED/.test(settlementAdjustment[2]),
  'SettlementBillAdjustmentSqlIT 的 why 必须点名不可变触发器与仅 APPROVED 计入净额'
);

// 2026-12-01 合并批（资金/仓储/通知复查 + 将邑指令）新登记的 5 个 Docker IT：
// 判据 mjs 同批加了这 5 条 GUARDED，夹具必须钉住它们，否则「改判据不动夹具」（S8③）会红。
// 每条验三件事：已在清单、job=integration（*IT.java 走 failsafe）、why 点名真库证据而非空话。
for (const [pathSuffix, whyKeyword] of [
  ['trade/integration/NotificationDispatchOutboxMapperSqlIT.java', 'markSent'],
  ['trade/integration/RevenueSplitPendingReversalMigrationSqlIT.java', 'V537'],
  ['trade/integration/WeChatOfficialBindingTicketStoreRedisIT.java', 'nonce'],
  ['device/service/DeviceCommandTrackerRedisIT.java', 'TIMEOUT'],
  ['jiangyi/tracker/CommandTrackerRedisIT.java', 'pullFailed']
]) {
  const name = pathSuffix
    .split('/')
    .pop()
    .replace(/\.java$/, '');
  // 🔴 必须按完整路径后缀匹配：`CommandTrackerRedisIT.java` 会误命中 `DeviceCommandTrackerRedisIT.java`
  const entry = entries.find(([, rel]) => rel.endsWith(pathSuffix));
  assert(
    !!entry,
    `${name} 必须在 GUARDED 里登记（合并批新增 Docker IT，缺 Docker 时只有清单能证明它被守）`
  );
  assert(
    /job:\s*'integration'/.test(entry[2]),
    `${name} 属 *IT.java ⇒ job 必须是 integration（failsafe）`
  );
  assert(entry[2].includes(whyKeyword), `${name} 的 why 必须点名 ${whyKeyword} 这条真库证据判据`);
}

// 2026-12-11：多行 why 的解析健壮性（Prettier 重排了 PullOffTaskDeviceFilterSqlIT 的续行缩进）。
// 该条目 why 跨 5 行 `+` 续行；断言提取器在格式化后仍能拿到完整内容（防多行续行提取失效
// ——「登记了但 why 被截断成空话」是本夹具 thinWhy 之外的另一种清单腐烂形态）。
const pullOff = entries.find(([, rel]) => rel.endsWith('PullOffTaskDeviceFilterSqlIT.java'));
assert(
  !!pullOff,
  'PullOffTaskDeviceFilterSqlIT 必须在 GUARDED 里登记（临期下钻 deviceId 过滤的真库证据）'
);
assert(
  /job:\s*'integration'/.test(pullOff[2]),
  'PullOffTaskDeviceFilterSqlIT 是 *IT.java ⇒ job 必须是 integration（failsafe）'
);
assert(
  /deviceId/.test(pullOff[2]) &&
    /PullOffTaskMapper/.test(pullOff[2]) &&
    /records/.test(pullOff[2]) &&
    /total/.test(pullOff[2]),
  'PullOffTaskDeviceFilterSqlIT 的多行 why 必须完整含 deviceId 过滤 / PullOffTaskMapper / ' +
    'records 与 total 同步收窄三条证据（多行 `+` 续行被 Prettier 重排后提取器仍须拿到完整内容）'
);

// 2026-12-12：对账明细唯一键必须容忍「同一笔交易当日退款」的真库实证（V563）。
// 同批给 GUARDED 加了这条，夹具必须钉住：登记在册 + job=integration + why 点名撞键判据。
const refundUnique = entries.find(([, rel]) =>
  rel.endsWith('PaymentPlatformBillLineRefundUniqueSqlIT.java')
);
assert(
  !!refundUnique,
  'PaymentPlatformBillLineRefundUniqueSqlIT 必须在 GUARDED 里登记（@Testcontainers 类缺 Docker 时跑 0 用例，' +
    '只有清单能证明它由 integration 守）'
);
assert(
  /job:\s*'integration'/.test(refundUnique[2]),
  'PaymentPlatformBillLineRefundUniqueSqlIT 属 *IT.java ⇒ job 必须是 integration（failsafe）'
);
assert(
  /platform_refund_no/.test(refundUnique[2]) && /V561/.test(refundUnique[2]),
  'why 必须点名 platform_refund_no 与 V561 撞键这条真库判据——否则 why 会退化成「加了个 IT」这类空话登记'
);

// 2026-12-12：离线停售/离线补报候选 SQL 与 Java 判据同源的真库实证（MA-534/MA-535）。
// 单测把 mapper mock 掉了，只有这条 IT 能钉住「SQL 谓词漏 WS-only 将邑柜」。
const presence = entries.find(([, rel]) => rel.endsWith('DevicePresenceAutoLockSqlIT.java'));
assert(
  !!presence,
  'DevicePresenceAutoLockSqlIT 必须在 GUARDED 里登记（@Testcontainers 类缺 Docker 时跑 0 用例，' +
    '只有清单能证明它由 integration 守）'
);
assert(
  /job:\s*'integration'/.test(presence[2]),
  'DevicePresenceAutoLockSqlIT 属 *IT.java ⇒ job 必须是 integration（failsafe）'
);
assert(
  /last_heartbeat_at/.test(presence[2]) && /mapper/.test(presence[2]),
  'why 必须点名 last_heartbeat_at 谓词与「单测 mock 掉 mapper」这条真库判据——否则 why 会退化成空话登记'
);

// 2026-12-15：V574 欠款单超时关单持久化轮转真库实证。同批给 GUARDED 加了这条，夹具必须钉住：
// 登记在册 + job=integration + why 点名「COALESCE 排序 / cancel_attempt_at」真库判据。
const cancelRotation = entries.find(([, rel]) => rel.endsWith('CancelRotationSqlIT.java'));
assert(
  !!cancelRotation,
  'CancelRotationSqlIT 必须在 GUARDED 里登记（@Testcontainers 类缺 Docker 时跑 0 用例，' +
    '只有清单能证明它由 integration 守）'
);
assert(
  /job:\s*'integration'/.test(cancelRotation[2]),
  'CancelRotationSqlIT 属 *IT.java ⇒ job 必须是 integration（failsafe）'
);
assert(
  /cancel_attempt_at/.test(cancelRotation[2]) && /COALESCE/.test(cancelRotation[2]),
  'why 必须点名 cancel_attempt_at 与 COALESCE 轮转排序这条 mock 单测抓不到的真库判据'
);

// 2026-12-24：双维度配额 Lua 真 Redis IT（V6xx 来源配额）必须登记在 integration 且 why 点名独立配额判据。
const tokenQuota = entries.find(([, rel]) => rel.endsWith('DeviceTokenIssueGuardRedisIT.java'));
assert(
  !!tokenQuota,
  'DeviceTokenIssueGuardRedisIT 必须在 GUARDED 登记（*IT.java 靠 failsafe，缺 Docker 时单测静默跳过）'
);
assert(
  /job:\s*'integration'/.test(tokenQuota[2]),
  'DeviceTokenIssueGuardRedisIT 属 *IT.java ⇒ job 必须是 integration'
);
assert(
  /per-SN/.test(tokenQuota[2]) && /来源/.test(tokenQuota[2]),
  'why 必须点名 per-SN 与来源维度的独立配额语义——否则 why 退化成空话'
);

// 2026-12-26：V642 预授权冻结快照回填 IT 登记（第8-17轮门禁批同批补 S8③ 正向钉住）
const preauthBackfill = entries.find(([, rel]) =>
  rel.endsWith('PreauthStaleFrozenBackfillMigrationSqlIT.java')
);
assert(
  !!preauthBackfill,
  'PreauthStaleFrozenBackfillMigrationSqlIT 必须在 GUARDED 登记（真 PG 实证 V642 回填边界）'
);
assert(
  preauthBackfill[2].includes("job: 'integration'"),
  'PreauthStaleFrozenBackfillMigrationSqlIT 属 *IT.java ⇒ job 必须是 integration'
);
assert(
  /FROZEN/.test(preauthBackfill[2]) && /V642/.test(preauthBackfill[2]),
  'why 必须点名 V642 与 FROZEN 快照过滤口径'
);

// 2026-12-27：H-03/H-04 状态列宽（V647）与待审批唯一索引（V648）两份迁移 SqlIT 登记（CI 红灯补登记同批补 S8③ 正向钉住）
const statusWidth = entries.find(([, rel]) => rel.endsWith('StatusColumnWidthMigrationSqlIT.java'));
assert(
  !!statusWidth,
  'StatusColumnWidthMigrationSqlIT 必须在 GUARDED 登记（真 PG 跑 V647 状态列宽与 CHECK 实测）'
);
assert(
  /job:\s*'integration'/.test(statusWidth[2]),
  'StatusColumnWidthMigrationSqlIT 属 *IT.java ⇒ job 必须是 integration（failsafe）'
);
assert(
  /V647/.test(statusWidth[2]) && /PARTIALLY_RECEIVED/.test(statusWidth[2]),
  'why 必须点名 V647 与 PARTIALLY_RECEIVED 这条静态门禁抓不到的列宽判据'
);
const pendingIdx = entries.find(([, rel]) =>
  rel.endsWith('InventoryAdjustmentPendingUniqueIndexMigrationSqlIT.java')
);
assert(
  !!pendingIdx,
  'InventoryAdjustmentPendingUniqueIndexMigrationSqlIT 必须在 GUARDED 登记（真 PG 跑 V648 部分唯一索引）'
);
assert(
  /job:\s*'integration'/.test(pendingIdx[2]),
  'InventoryAdjustmentPendingUniqueIndexMigrationSqlIT 属 *IT.java ⇒ job 必须是 integration（failsafe）'
);
assert(
  /V648/.test(pendingIdx[2]) && /COALESCE/.test(pendingIdx[2]),
  'why 必须点名 V648 与 COALESCE 去重口径'
);

console.log(`${TAG} OK：${checks} 项断言全过（GUARDED ${entries.length} 条逐条验真）`);
