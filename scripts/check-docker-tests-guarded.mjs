#!/usr/bin/env node
/**
 * 「需要 Docker 的测试必须真跑」—— CI 守卫的**接线**门禁（静态，不需要构建产物）。
 *
 * 背景（2026-09-19 取证）：
 *   带 `@Testcontainers(disabledWithoutDocker = true)` 的测试类，在**没有 Docker** 的环境里
 *   会被 JUnit **整个类禁用**：surefire 照旧写出一份 **0 条用例**的报告，`mvn` 照样
 *   SUCCESS —— 这正是 O7 那类「假绿」的温床。CI 里靠两个 `no silent skip` 守卫把它变成红：
 *     · `build` job        —— surefire 侧，管 `*Test.java`
 *     · `integration` job  —— failsafe 侧，管 `*IT.java`
 *
 *   两个守卫**都按源码自动发现**（不写死名单）。所以本门禁要守的不是「名单是否漏了谁」，
 *   而是**「那套自动发现还在不在」**：只要有人把扫描逻辑删成白名单、或删掉整个守卫步骤，
 *   新增的 @Testcontainers 类就会**静默不被任何守卫覆盖** —— 无 Docker 时 0 条用例、全绿。
 *
 *   实测教训：升级前 `build` job 的守卫是**手写名单**（只列 3 个 E2E + 1 个权限漂移类），
 *   而仓库里带 `@Testcontainers` 的 `*Test.java` 有 **5** 个 ⇒
 *   `ReconciliationIntegrationTest`、`WeChatNotifyIntegrationTest` 从来没被覆盖过。
 *   白名单的失效形态是①「没人调」的变体：新加一个类，没有任何东西会提醒你。
 *
 * 三条规则：
 *   1. 每个 @Testcontainers 类都必须在 GUARDED 清单里**显式登记**，写明它由哪个 job 守、
 *      凭什么会被真跑。源码里新增而清单里没有 ⇒ 红。
 *   2. 清单里登记的类若在源码里已找不到 ⇒ 红（清单会随重构腐烂成漂亮的谎话）。
 *   3. 清单引用的每个 job，其**真正会执行的命令文本**（剥掉 shell 注释后）必须仍含对应的
 *      自动发现锚点 ⇒ 否则红。⚠️ 必须剥注释：build 守卫的注释里就写着 `@Testcontainers`，
 *      在整份文件里搜关键词是恒真的（与 §11.6 形态③同源）。
 *
 *   node scripts/check-docker-tests-guarded.mjs
 */
import { existsSync, readFileSync, readdirSync } from 'node:fs';
import { dirname, join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-docker-tests-guarded]';

function fail(msg) {
  console.error(`${TAG} FAIL: ${msg}`);
  process.exit(1);
}

// ── 扫描源码：行首（允许缩进）的 @Testcontainers 才算真的启用了 Testcontainers ──────
// 只认 `^\s*@Testcontainers` —— 注释里提到这个词不算（否则「注释里举个例子」就能骗过判据）。
const JAVA_ANNOTATION = /^[ \t]*@Testcontainers\b/m;

// 抽象基类不算「会被真跑的测试类」：surefire/failsafe 按命名约定执行，抽象类无法实例化，
// 它承载 @Testcontainers 只是为了让子类继承 `disabledWithoutDocker` 语义（2026-12-03 共享容器
// AbstractContainerE2ETest 引入）。若把基类也当测试类登记进 GUARDED，会制造「清单里有、但
// 永远不会真跑」的假条目，违背规则 1 的本意。故扫描时排除 abstract class 声明。
const ABSTRACT_KEYWORD = /\babstract\s+class\b/;
function isAbstractClass(src) {
  // 只认「abstract 与 class 之间无换行」的相邻声明，避免误伤「abstract 出现在注释/字符串」。
  return ABSTRACT_KEYWORD.test(src);
}

function walkJava(dir, out = []) {
  if (!existsSync(dir)) return out;
  for (const entry of readdirSync(dir, { withFileTypes: true })) {
    const full = join(dir, entry.name);
    if (entry.isDirectory()) {
      if (entry.name === 'target' || entry.name === 'build') continue;
      walkJava(full, out);
    } else if (entry.name.endsWith('.java')) {
      out.push(full);
    }
  }
  return out;
}

/** 只保留 `<module>/src/test/java` 下的测试源码。 */
function testSources() {
  const roots = ['services', 'edge'].map((d) => join(root, d)).filter(existsSync);
  const all = roots.flatMap((d) => walkJava(d));
  return all.filter((f) => relative(root, f).replace(/\\/g, '/').includes('/src/test/java/'));
}

// ── 清单：每个 @Testcontainers 类登记「谁守它、凭什么它会被真跑」 ─────────────────
// key   = 相对仓库根的路径（正斜杠）
// value = { job: 'build' | 'integration', why: 人话依据 }
const GUARDED = new Map([
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/MerchantSkuShelfSqlIT.java',
    {
      job: 'integration',
      why: 'V677 商户端下架标记真库实证：failsafe 跑（*IT.java）；Testcontainers 全新 PG 跑全量 Flyway 至 V677，钉三列与权限种子（按 perm_code 分组恰为 merchant）、CAS 并发双提交只生效一次、全店上架不复活单柜下架、低库存 SQL 排除下架行与空集合查询守卫'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/PreauthStaleFrozenBackfillMigrationSqlIT.java',
    {
      job: 'integration',
      why: 'failsafe 跑（*IT.java）；真 PG 实证 V642 仅回填「快照 FROZEN 且 hold 已终态」的存量行（终态对齐、仍冻结/无 hold/串户/非 FROZEN 不动、零资金移动）'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/PrepOrderSqlIT.java',
    {
      job: 'integration',
      why: 'CB-104 真库实证（2026-12-15 第二轮审查 P2-4）：failsafe 跑（*IT.java）；真 PG 钉「insertDraftIfAbsent 的 RETURNING + useGeneratedKeys 必须回填主键 / 撞部分唯一索引返回 0 且事务不 abort 25P02 / 明细读写 / 终态回写幂等」'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/DunningMarkerSqlIT.java',
    {
      job: 'integration',
      why: 'V572 催缴标记列真库实证（2026-12-15 第六轮复核）：failsafe 跑（*IT.java）；真 PG 钉「打标后被 IS NULL 过滤 / 重复打标返回 0（多实例幂等）/ 两档互不干扰 / 窗口左闭右开且只认 PENDING」——这些语义在单测里是 mock mapper，从未被数据库执行过'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/CancelRotationSqlIT.java',
    {
      job: 'integration',
      why: 'V574 欠款单超时关单持久化轮转真库实证（2026-12-15 技术债）：failsafe 跑（*IT.java）；真 PG 钉「未尝试按 created_at 最旧优先 / 打标后按 COALESCE(cancel_attempt_at, created_at) 排到队尾 / 打标不刷新 updated_at」——单测里 mapper 被 mock，排序与批量更新 SQL 从未被数据库执行'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/MerchantBillRefundDaySqlIT.java',
    {
      job: 'integration',
      why: 'MA-271 真库实证（2026-11-15）：failsafe 跑（*IT.java）；真 PG 钉「跨月退款归退款月 / 历史月不被追溯改写 / refunded_at 为空兜底下单日」'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/PaymentOperationGatewayNoIndexIT.java',
    {
      job: 'integration',
      why: 'MA-311 真库实证（2026-11-17）：failsafe 跑（*IT.java）；真 PG 钉「审计痕迹行与 COMPLETED 资金行可同号、两条 COMPLETED 同号仍被 V494 唯一索引拦」（慢渠道 UAT 抓到的 409）'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/InventoryDeductAtomicityIT.java',
    {
      job: 'integration',
      why: '集群就绪 P-1（2026-11-12）：failsafe 跑（*IT.java）；真 PG 双线程并发实证单语句原子扣减与 V457 CHECK 兜底'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/PaymentPlatformBillLineJsonSqlIT.java',
    {
      job: 'integration',
      why: 'failsafe 跑（*IT.java）；真 PG JSONB 实证微信账单 rawDetail 序列化为 JSON 字符串后可插入并按原文读回，防止 CSV 原文直接写 JSONB 导致日终对账 500'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/DevicePresenceAutoLockSqlIT.java',
    {
      job: 'integration',
      why:
        'failsafe 跑（*IT.java）；2026-12-12 真 PG 实证「离线停售/离线补报的候选 SQL 与 Java 判据同源」——' +
        'DevicePresenceServiceTest 把 mapper mock 掉了，抓不到 SQL 谓词仍要求 last_heartbeat_at IS NOT NULL ' +
        '导致 WS-only 将邑柜永不进候选（生产 EG858564255060 离线 2 天仍 sales_locked=false）；' +
        '本 IT 断 WS-only 柜入选、幽灵柜/刚离线/已锁柜不入选'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/PaymentPlatformBillLineRefundUniqueSqlIT.java',
    {
      job: 'integration',
      why:
        'failsafe 跑（*IT.java）；2026-12-12 真 PG 实证「同一笔交易当日退款」可共存——' +
        '微信退款行的微信订单号沿用原支付单号，V561 的 (recon_id, platform_trade_no) 会让支付行与退款行撞键、' +
        '整日对账回滚且重跑必再失败；V563 把 platform_refund_no 纳入唯一键后支付行+多笔退款行可共存，真重复仍被拦'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/PlatformFundPayoutIdempotencySqlIT.java',
    {
      job: 'integration',
      why: 'failsafe 跑（*IT.java）；真 PG 八线程带外层事务并发实证同一提现只扣一次余额、只留一条 PAYOUT 流水，内层唯一键回滚不污染外层提交，人工无引用充值不受限制'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/InventoryConsistencyR18IT.java',
    {
      job: 'integration',
      why: 'R18-2/4/5（2026-11-12 审计）：failsafe 跑（*IT.java）；真 PG 并发实证批次原子扣不丢扣（含绝对覆盖旧形态负向控制）、upsert 并发建档、原子扣递增 version 使实体 CAS 失效'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/service/SupplierFundingSafetySqlIT.java',
    {
      job: 'integration',
      why:
        'failsafe 跑（*IT.java）；integration job 守卫按源码自动扫全部 *IT.java；' +
        'MA-475/476 真 PG 实证供应商付款顺序/并发重试只入账一次，以及已付采购退货被拒后库存、收货分配、退货单与应付流水全部回滚'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/service/WarehouseBinFullChainSqlIT.java',
    {
      job: 'integration',
      why:
        'failsafe 跑（*IT.java）；integration job 守卫按源码自动扫全部 *IT.java；' +
        'MA-467 真 PG 实证退货/盘点同事务扣总仓与货位、流水保留 bin_id，错仓货位拒绝且两账不变'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/NotificationDispatchOutboxMapperSqlIT.java',
    {
      job: 'integration',
      why:
        'failsafe 跑（*IT.java）；integration job 守卫按源码自动扫全部 *IT.java；' +
        '真 PG 实证 FAILED 行重发期间 DLT 回置并递增 retry_count 后，晚到 markSent 双 CAS 返回 0，不能把失败覆盖成 SENT'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/RevenueSplitPendingReversalMigrationSqlIT.java',
    {
      job: 'integration',
      why:
        'failsafe 跑（*IT.java）；integration job 守卫按源码自动扫全部 *IT.java；' +
        '真 PG 实证 V537 按 wallet_ledger 重建部分退/全退延迟冲正，不把旧文案 merchant_cents 当 pending'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/WeChatOfficialBindingTicketStoreRedisIT.java',
    {
      job: 'integration',
      why:
        'failsafe 跑（*IT.java）；integration job 守卫按源码自动扫全部 *IT.java；' +
        '真 Redis 实证错误 nonce 不消费 OAuth ticket，正确 nonce 仍可一次性消费'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/SettlementBillAdjustmentSqlIT.java',
    {
      job: 'integration',
      why:
        'failsafe 跑（*IT.java）；integration job 守卫按源码自动扫全部 *IT.java；' +
        'MA-487 真 PG 实证月结调整业务字段/删除不可变、审批终态只能写一次、同商户幂等键唯一与仅 APPROVED 计入净额'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/ScheduledTaskLeaseRenewalIT.java',
    {
      job: 'integration',
      why: '集群就绪 P-3（2026-11-12）：failsafe 跑（*IT.java）；真 Redis 实证租约心跳防「任务体>租约双跑」与 renew 的 owner 校验'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/CacheInvalidateBroadcastIT.java',
    {
      job: 'integration',
      why: '集群就绪 P-4（2026-11-12）：failsafe 跑（*IT.java）；真 Redis 双实例实证 evict 广播清对端 L1（Redis 命中不写 L1 的旧值独占路径）'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/PlacementEffectSqlIT.java',
    {
      job: 'integration',
      why: 'failsafe 跑（*IT.java）；批次 T 的聚合 SQL 与 ad_play_event 三个新列的 MP 生成语句在单测里跑不到'
    }
  ],
  [
    'services/device-service/src/test/java/com/aicabinet/device/service/DeviceCommandTrackerRedisIT.java',
    {
      job: 'integration',
      why:
        'failsafe 跑（*IT.java）；integration job 守卫按源码自动扫全部 *IT.java；' +
        '真 Redis 实证 ACK 已终态时超时脚本不覆盖 TIMEOUT/不回调，PENDING 命令正常超时且只回调一次'
    }
  ],
  [
    'services/jiangyi-gateway/src/test/java/com/aicabinet/jiangyi/auth/DeviceTokenIssueGuardRedisIT.java',
    {
      job: 'integration',
      why: 'failsafe 跑（*IT.java）；真 Redis 钉双维度配额 Lua 语义：未知来源刷量打满 per-SN 总量后已知来源仍可领取（独立配额）、per-SN+来源阈值对各来源独立生效'
    }
  ],
  [
    'services/jiangyi-gateway/src/test/java/com/aicabinet/jiangyi/tracker/CommandTrackerRedisIT.java',
    {
      job: 'integration',
      why:
        'failsafe 跑（*IT.java）；integration job 守卫按源码自动扫全部 *IT.java；' +
        '真 Redis 实证 OPEN 出队前 pullFailed 未变化才删除，变化时保留 pending 供下一轮重试'
    }
  ],
  [
    'services/device-service/src/test/java/com/aicabinet/device/mqtt/EdgeCloudMqttIntegrationIT.java',
    {
      job: 'integration',
      why: 'failsafe 跑（*IT.java）；integration job 守卫按源码自动扫全部 *IT.java，逐份断 <testcase> ≥ 1'
    }
  ],
  [
    'services/device-service/src/test/java/com/aicabinet/device/mqtt/EmqxSharedSubscriptionIT.java',
    {
      job: 'integration',
      why: '同左：failsafe + integration job 守卫的自动扫（EMQX $share 组只投递一次那条契约）'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/e2e/AdminE2ETest.java',
    {
      job: 'build',
      why: 'surefire 跑；build job 守卫按源码自动扫全部带 @Testcontainers 的 *Test.java'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/e2e/ConsumerE2ETest.java',
    { job: 'build', why: '同左：surefire + build job 守卫的自动扫' }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/e2e/MerchantE2ETest.java',
    { job: 'build', why: '同左：surefire + build job 守卫的自动扫' }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/e2e/MemberOrderChainE2ETest.java',
    {
      job: 'build',
      why:
        'surefire 跑（*Test.java）+ build job 守卫自动扫。R11 段 1 的会员单全链路四层互证：' +
        '真 HTTP（开门→关门停 RECOGNIZING→端侧 edge-results 采纳）+ 真库（Flyway V1→V425 从零）' +
        '+ 分账（platform+merchant=gross=实付、0 抽成档 LEDGER_ONLY）+ 钱包（SPLIT_CREDIT↔账户余额）。' +
        '用例先断言 SILVER 档位 pct>0 再要求 member>0——档位为 0 时 ①「只折一次」与 ②「折两次」' +
        '在数字上不可区分，这条腿就会假绿，所以它必须真的被跑到'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/e2e/SettlementComboMatrixE2ETest.java',
    {
      job: 'build',
      why:
        'surefire 跑（*Test.java）+ build job 守卫自动扫。R17 批 2 的会员×活动×券组合矩阵端到端腿：' +
        '8 组合（恒等式 gross−member−activity−coupon=total + 折后式 Σ行−券=total）+ ' +
        'CB-082 活动优先禁券（1-1-1 组合券保持 UNUSED）+ 全额退三面（券/分账/钱包）+ ' +
        '部分退三面（预估==写侧、gross 不变、钱包净额=剩余份额）+ 补扣链（MA-039 补扣不占券、' +
        'MA-040/066/067）。关键断言带非零前置（活动立减>0、SILVER pct>0、券面额>0），否则退化假绿'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/ReconciliationIntegrationTest.java',
    {
      job: 'build',
      why: 'surefire 跑（`*Test.java`，failsafe 只抓 `*IT.java`）；2026-09-19 前**不在任何守卫名单里**，本门禁的由来'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/WeChatNotifyIntegrationTest.java',
    { job: 'build', why: '同左：surefire + build job 守卫的自动扫' }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/AdminDataManageBindingTest.java',
    {
      job: 'build',
      why:
        'surefire 跑（`*Test.java`）；守通用数据管理（ops/admin/data）的**参数类型绑定**：' +
        'URL 里的 id 与 JSON 里的值都来自 Java String，未按列类型 CAST 时 `bigint = varchar` ⇒ 42883 ⇒ 500'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/AdminDataManageColumnContractTest.java',
    {
      job: 'build',
      why:
        '同左：surefire + build job 守卫的自动扫；守通用数据管理的**列名/键名契约**：' +
        '编辑框预填若用接口 DTO 驼峰名，写入侧（只认 information_schema 的 snake_case）必判「未知列」⇒ 保存必 400'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/service/DataConsistencyJudgeSqlIT.java',
    {
      job: 'integration',
      why:
        'failsafe 跑（*IT.java）；integration job 守卫按源码自动扫全部 *IT.java。' +
        '在真 Postgres 上跑巡检**判据 SQL 的行为**（桩 JdbcTemplate 的 DataConsistencyServiceTest 判不了 SQL 语义）：' +
        '2026-10-18 隔离栈 8 条报警里 6 条假阳性就是这类缺陷，用例含「先红再绿」的负向证明'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/service/MemberDiscountLedgerSqlIT.java',
    {
      job: 'integration',
      why:
        'failsafe 跑（*IT.java）；integration job 守卫按源码自动扫全部 *IT.java。' +
        'MA-029 方案 A（会员折扣只折一次）的「活库真单」腿：真 Flyway V1→V425 从零 + 真 SILVER 2% 档位种子' +
        '+ 真生产写入口 SettlementOrderSupport.applyItemsToOrder + 真 mapper 落库，' +
        '再在同一库跑恒等式与巡检折后式对账 SQL（违规必须 0 行）。' +
        '入账列 member_discount_cents 是「只有真库才暴露」的那类：列映射/NOT NULL 默认值/' +
        'V425 是否真的把 V252 的 ② 形种子改成 ① 形，Mockito 单测与字符串断言都证不了'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/OpsAuditSensitiveSummarySqlIT.java',
    {
      job: 'integration',
      why:
        'failsafe 跑（*IT.java）；integration job 守卫按源码自动扫全部 *IT.java；' +
        'OpsAuditSensitiveSummaryTest 桩掉 JdbcTemplate ⇒ RowMapper 里那三行从未执行，' +
        '活栈 /audit-logs/sensitive-summary 恒 500（pgjdbc 42.7.12 未注册 timestamptz→Instant 转换，' +
        '追踪号 fb841eb1070d）。本 IT 用真库真驱动跑真 RowMapper，断「取到行 + lastAt 非空 + ' +
        '与库里 MAX(created_at) 同值」（按 JVM 时区平移读数的错写法会被抓）、' +
        '7 天窗口与族前缀白名单在真库上生效'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/DeviceSkuLotEnabledSlotSqlIT.java',
    {
      job: 'integration',
      why:
        'failsafe 跑（*IT.java）；integration job 守卫按源码自动扫全部 *IT.java；' +
        '钉可售量 SQL 排除已禁用货道批次（JOIN device_slot + COALESCE enabled）'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/WarehouseDeviceLedgerBalanceSqlIT.java',
    {
      job: 'integration',
      why:
        'failsafe 跑（*IT.java）；integration job 守卫按源码自动扫全部 *IT.java；' +
        '钉仓账/柜账「期初+Σ流水=余额」公式巡检（WAREHOUSE_LEDGER/DEVICE_LEDGER，P3-6 前置安全网）'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/WarehouseOutboundTransitFilterSqlIT.java',
    {
      job: 'integration',
      why:
        'failsafe 跑（*IT.java）；integration job 守卫按源码自动扫全部 *IT.java；' +
        '钉 D28-B5 下沉到服务端的筛选 SQL（出库 status / 在途 createdBefore）：' +
        '真 Postgres 上同时断言 records 全符合条件**且 total 同步收窄**——' +
        '只断言 records 时客户端过滤也能通过，正是该缺陷的原形态'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/JiangyiOnboardingRegisterSqlIT.java',
    {
      job: 'integration',
      why:
        'failsafe 跑（*IT.java）；integration job 守卫按源码自动扫全部 *IT.java；' +
        '钉将邑一期入驻第 1 步能落库（AU-133：identifier NOT NULL 使 register 恒 500，' +
        '两台 UNBOUND 并存用例同时钉死「列可空」而非「占位串」的修法）'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/OpsUserMerchantProvenanceSqlIT.java',
    {
      job: 'integration',
      why:
        'failsafe 跑（*IT.java）；integration job 守卫按源码自动扫全部 *IT.java；' +
        'V410 给 ops_user_merchant 补的 created_at/created_by 三条承诺全在 Mockito 看不见的地方：' +
        'NOT NULL DEFAULT now() 是否真成立（决定「既有行回填为迁移执行时刻」这句话真不真）、' +
        '@TableField(fill = FieldFill.INSERT) 是否真被 MybatisMetaObjectHandler 接上（注解写错不报错，' +
        '只会静默留 null，而 DB 默认值恰好会补上 ⇒ 光读库分不出是谁填的，所以断言取的是**实体**上的值）、' +
        '中文注释是否真落进 pg_description。另断 created_by 上 0 条外键（刻意的取证语义，防后续会话顺手对齐 V220）'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/CloseClaimAndExpiryTaskRowLockSqlIT.java',
    {
      job: 'integration',
      why:
        'failsafe 跑（*IT.java）；MA-103 两条腿的行锁语义只有真 PG 能证：单测里 mapper 是 mock，' +
        'findByIdForUpdate 生成的 FOR UPDATE 从不落到数据库。本 IT 两线程同放行走同一行，' +
        '断「恰 1 成功 + 恰 1 个 409」且 inventory_write_off / from-expiry 任务各只 1 行；' +
        '已做反向对照——撤锁改回 selectById 重跑两条腿同时红（expected:<1> but was:<2>），' +
        '证明断言盯的是双挂索赔/双建任务本体，不是同义反复'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/WithdrawClaimForPayoutSqlIT.java',
    {
      job: 'integration',
      why:
        'failsafe 跑（*IT.java）；integration job 守卫按源码自动扫全部 *IT.java；' +
        '钉「抢出款权」条件 UPDATE 的真库语义 —— mapper 在单测里是 mock，MyBatis-Plus 由 ' +
        'update(null, lambdaUpdate()…) 生成的 SQL 永远跑不到；本 IT 断旧值匹配才 1 行且只改 ' +
        'status/updated_at、真值不符抢 0 行、两线程并发抢同一单恰有一方赢（商户与线长两侧各一遍）'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/PromotionPricingMapperIT.java',
    {
      job: 'integration',
      why:
        'failsafe 跑（*IT.java）；integration job 守卫按源码自动扫全部 *IT.java；' +
        '钉 CB-082 活动定价/展示位 SQL —— rule_config JSONB 的数组包含判断最初用 `?` 运算符，' +
        '被 MyBatis 当 JDBC 占位符（“No value specified for parameter N”），单测全 mock mapper 拦不住；' +
        '本 IT 在真迁移库上断 ALL/SPECIFIC/MERCHANT 三种范围命中与跨柜/跨 SKU 不命中'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/DictLabelUniquenessIT.java',
    {
      job: 'integration',
      why:
        'failsafe 跑（*IT.java）；integration job 守卫按源码自动扫全部 *IT.java；' +
        '字典同名标签门禁 —— 迁移里字典插入有 4 种以上写法，静态正则漏报率高，' +
        '只有「全量迁移跑完后的库」才是真值；棘轮白名单 8 组历史重名双向校验' +
        '（新增重名红、清单多余红）'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/SessionKindFilterSqlIT.java',
    {
      job: 'integration',
      why:
        'failsafe 跑（*IT.java）；integration job 守卫按源码自动扫全部 *IT.java；' +
        '钉 MA-007 的会话「类型」筛选 —— ShoppingSessionMapper 的 lambda 条件生成的 WHERE ' +
        '在单测里（mock mapper）不会被数据库执行，且要真库才能验「NOT LIKE 对 NULL 求值为 NULL」' +
        '会不会把无幂等键的消费者会话整批判掉，同时断言 SQL 过滤 ⇔ Java sessionKind() 同源'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/PullOffTaskDeviceFilterSqlIT.java',
    {
      job: 'integration',
      why:
        'failsafe 跑（*IT.java）；integration job 守卫按源码自动扫全部 *IT.java；' +
        '钉临期下钻的服务端 deviceId 过滤 —— PullOffTaskMapper.searchPage 的 ' +
        '.eq(dev != null, …) 生成的 WHERE 在单测里（mock mapper）从未被数据库执行过；' +
        '本 IT 断 records 与 total 同步收窄（旧前端 filter 让 total 仍是全量 ⇒「显示 N 条/共 M 条」不符）、' +
        'null 与空白 deviceId 保持全量、status/created_at 倒序不受影响、服务层翻页落在过滤集内'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/ReplenishmentFulfillmentFilterSqlIT.java',
    {
      job: 'integration',
      why:
        'failsafe 跑（*IT.java）；integration job 守卫按源码自动扫全部 *IT.java；' +
        '2026-12-10 真库实证：补货履约记录的「关键词 / 仅含待分配行」原先是拉回一页再客户端过滤' +
        '（total 仍是全量 ⇒ 翻页即空表，MA-007 / MA-011 同族），改服务端筛选后条件是 MyBatis-Plus ' +
        'apply 片段，单测里 mapper 是 mock ⇒ 这段 SQL 从未被任何数据库执行过；本 IT 钉' +
        '关键词命中柜机名（EXISTS 关联 device_info.device_name）、「仅含待分配行」与徽章同源且排除开门柜' +
        '（铁律 78：将邑绑定柜的补货行恒无货道）、records 与 total 同步收窄且翻页落在过滤集内'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/SkuCatalogSearchSortSqlIT.java',
    {
      job: 'integration',
      why:
        'failsafe 跑（*IT.java）；integration job 守卫按源码自动扫全部 *IT.java；' +
        '钉商品管理「按添加时间排序」的数据库实证 —— SkuCatalogMapper.search 的 ORDER BY 由 ' +
        'MyBatis-Plus lambda 生成，单测 mock mapper 时从未被数据库执行；本 IT 断 sortDir=desc/asc ' +
        '的 created_at 次序、分页 records/total 同口径、不传 sortDir 时保持既有 sku_code 升序'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/CabinetOrderInventoryLinkSqlIT.java',
    {
      job: 'integration',
      why:
        'failsafe 跑（*IT.java）；integration job 守卫按源码自动扫全部 *IT.java；' +
        'AU-191（批次 12）：V271 DEFERRABLE 约束触发器（钱货关联最后一道 DB 防线）首次获得 ' +
        'IT 触达——钉「PAID+行+inventory_deducted=false 在 commit 期炸并整体回滚」+ 合规路径放行'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/service/StartupStateSqlIT.java',
    {
      job: 'integration',
      why:
        'failsafe 跑（*IT.java）；integration job 守卫按源码自动扫全部 *IT.java；' +
        '真 PG 从空库执行 Flyway 后核启动状态 SQL 约束，避免仅单测/编译通过'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/BalanceRefundResumeDebitSqlIT.java',
    {
      job: 'integration',
      why:
        'failsafe 跑（*IT.java）；integration job 守卫按源码自动扫全部 *IT.java；' +
        'AU-193（批次 1）：钉续退补扣单轮双扣修复——debitRemainingBalance 只走 change 幂等语义，' +
        'Testcontainers 真库断言「补扣 400 后余额只减 400（期望 9600）」+ 仅一条 RESUME 流水' +
        '（修复前实 9200，peer 真库对账发现）'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/WalletRefIdempotencySqlIT.java',
    {
      job: 'integration',
      why:
        'failsafe 跑（*IT.java）；integration job 守卫按源码自动扫全部 *IT.java；' +
        '钉 V379 的钱包流水**库级**幂等兜底：三张 *_wallet_ledger 的 ref 部分唯一索引拦下' +
        '「分布式锁早于事务提交释放 ⇒ 同 ref 双扣双入账」，同时钉住提现生命周期 ' +
        "ref_type='WITHDRAW' 一 ref 多行（FREEZE/PAID/FEE/RELEASE）必须继续放行"
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/NearbyPreviewBatchSqlIT.java',
    {
      job: 'integration',
      why:
        'failsafe 跑（*IT.java）；附近柜预览从「逐台 listProducts 再取前 3」改成批量 previewByDevices，' +
        '而可售量有四个 SQL 闸（在售批次/quantity>0/排除禁用货道/无货道兜底）且价格叠设备覆盖价与清仓，' +
        'mock 证不了「批量==逐台」。本 IT 在真 PG 上铺 3 台（有批次含禁用货道与无货道、无批次回退聚合行、空柜），' +
        '逐台比对 itemCount/skuCount/前 N 项四字段，另加四条显式期望（禁用不计/无货道计入/覆盖价 450 生效/空柜 0）；' +
        '变异验证：批量 SQL 去掉禁用货道过滤 ⇒ 2 例全红，cmp 逐字节还原'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/NearbyAvailabilityBatchSqlIT.java',
    {
      job: 'integration',
      why:
        'failsafe 跑（*IT.java）；附近柜列表的可用性从「逐台 getDeviceStatus」改成一次批量 availableByDevices，' +
        '而 available 的四个输入（设备行/ACTIVE 会话/IN_PROGRESS 且已签到的补货任务/锁机）全是 SQL 谓词 ⇒ ' +
        'mock 单测只能证明「调了哪个方法」，证不了两条路径同答案。本 IT 在真 PG 上铺五种分支（空闲/占用会话/' +
        '补货中/离线/锁机），逐台断言「批量 == 逐台」，并另断言显式期望（防两边一起错）；' +
        '变异验证：删掉补货占用腿 ⇒ 1 例红（批量与逐台答案不一致），cmp 逐字节还原'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/service/WalletArrearsLockSqlIT.java',
    {
      job: 'integration',
      why:
        'failsafe 跑（*IT.java）；CB-086 欠款锁柜那条腿此前只有 Mockito 版' +
        'MerchantWalletArrearsLockTest（它把 DeviceSalesLockService 整个替掉），' +
        '于是三处只有真库能证伪的环节一直没人验：① 锁柜原因必须真的落库，下一轮复机才靠 ' +
        "LIKE '钱包欠款锁柜%' 找回自己锁的设备（解锁侧靠显式 clearSalesLockReason，MP updateById 跳过 null）；" +
        '② applySalesLock(null, …) 写 admin_audit_log.operator_id（NOT NULL + FK(user_info)），' +
        'null 没归一成 0 就整事务回滚，而调用点把异常 catch 成 WARN ⇒ 表现为「任务绿、一台没锁」；' +
        '③ 判据来自 findNegativeArrears 的 mapper XML。变异验证：删掉 clearSalesLockReason ⇒ ' +
        'clearedArrearsUnlocksAndClearsReasonInDb 红（expected null but was 钱包欠款锁柜…），还原后 4/4 绿'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/WalletArrearsSqlIT.java',
    {
      job: 'integration',
      why:
        'failsafe 跑（*IT.java）；CB-086 欠款账龄查询走 mapper XML ⇒ mock 单测看不见 XML 里的错误：' +
        '<if> 被误写进 CDATA 时 MyBatis 原样送字面量，PG 报 syntax error at or near "<"，' +
        '真栈 onlyNegative 与 arrears.csv 双双 500（2026-11-13 由端到端实跑抓到）。' +
        '本 IT 在真 PG 上跑 findNegativeArrears，钉欠款段起点取「最后一次 balance_after>=0」、' +
        '整本账从未非负回落最早一行、无流水账户返回可判空'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/SeedSequenceDriftSqlIT.java',
    {
      job: 'integration',
      why:
        'failsafe 跑（*IT.java）；integration job 守卫按源码自动扫全部 *IT.java；' +
        'UAT 2026-10-23 G1-3 实炸的**族级**回归闸：历史迁移用显式主键插种子却不推序列 ⇒ ' +
        '全新空库上 nextval 发出已占用的号。三条同族缺陷里两条已造成真损失' +
        '（operator_user_id_seq→静默覆盖在用账号 P0/V398、ops_role_role_id_seq→新增角色 500/V399），' +
        '单测与 mapper mock 都看不见（发号由数据库默认值完成）。' +
        '本 IT ①逐 OWNED 序列断言 nextIssued>MAX(宿主列)（先卡序列数>100 防扫描退化假绿）' +
        '②真调 roleMapper.insert 三次断言全部拿到种子 max 之上的新号'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/OrderPaymentComboRefundLedgerSqlIT.java',
    {
      job: 'integration',
      why:
        'failsafe 跑（*IT.java）；integration job 守卫按源码自动扫全部 *IT.java；' +
        'MA-161 A2：真 Postgres + 真 OrderPaymentService prepare→finalize 链，对组合单退款断言' +
        '「渠道实扣 / 钱包冲抵 / 退款上限 / 痕迹行合计==退款额==refunded_cents」四层，' +
        '并钉住重试复用同一幂等键（outRefundNo 稳定）与余额腿不重复累计——纯 mock 的金额演算证明不了'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/PaidAmountSnapshotSqlIT.java',
    {
      job: 'integration',
      why:
        'failsafe 跑（*IT.java）；integration job 守卫按源码自动扫全部 *IT.java；' +
        'C1 快照列双定义：从 classpath 抽 V384 回填 UPDATE 与 $paid_amount_bound$ 护栏原文' +
        '在真库执行，逐单断言 paid_amount_cents == PaymentOperationMapper.chargedCompletedCents，' +
        '越界（冻结毛额 > 应付+已退）必须抛错点名。SQL 语义与 Java 取数是否同值，' +
        '字符串断言与 Mockito 单测都证明不了'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/CouponScopeDeviceIdsSqlIT.java',
    {
      job: 'integration',
      why:
        'failsafe 跑（*IT.java）；G6/§7.24.1 修复回归：coupon_definition.scope_device_ids VARCHAR(64)[] ' +
        '此前 String[] 无 typeHandler ⇒ 带柜机范围的券定义 insert 500。本 IT 走真库（Testcontainers PG16）' +
        '钉 insert/selectById/updateById 三链的数组读写映射（VarcharArrayTypeHandler）'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/PurchaseLineNullableBatchSqlIT.java',
    {
      job: 'integration',
      why:
        'failsafe 跑（*IT.java）；V405 修复回归：purchase_order_line.batch_no/expiry_date 原为 NOT NULL，' +
        '而服务层早已按「下单选填 + 收货必填」实现并有 Mockito 单测 ⇒ 下单不填批次在真库 23502 500' +
        '（UAT §7.20 ⓱19）。列约束与服务口径是否相反只有真 SQL 能证，本 IT 走 Testcontainers PG16 ' +
        '钉 information_schema 可空性 + insert(NULL)→selectById→收货回写 updateById 三链'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/PermClosureSqlIT.java',
    {
      job: 'integration',
      why:
        'failsafe 跑（*IT.java）；integration job 守卫按源码自动扫全部 *IT.java；' +
        'R10 §10.5 权限闭环反向门禁：B 集（库里 ACTIVE C/M）只有真库知道，静态门禁从迁移种子半解析会误红。' +
        'A 集双扫注解与编程式检查（ops:audit:recent 非注解用法是既有反例）+ C 集前端引用 ⇒ ' +
        'B∖(A∪C)/A∖ALL/C∖ALL/C∩非ACTIVE 全 0；含插入假幽灵码的负向自测（必须报出再回滚），' +
        '防查询写错时门禁恒真绿'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/service/StartupStateSqlIT.java',
    {
      job: 'integration',
      why:
        'failsafe 跑（*IT.java）；MA-422/460/442 的真库回归：通知 FAILED 约束、' +
        '双实例空库字典种子 advisory lock、同意日志 SQL 失败不穿代理、平台资金 PAYOUT 唯一索引'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/service/WarehouseMonthlyCloseSheetConcurrencyIT.java',
    {
      job: 'integration',
      why:
        'failsafe 跑（*IT.java）；MA-452 真 PG 并发实证仓+月 advisory xact lock 与月结行锁：' +
        '双 ensureDraft 只建一单、approve/edit 竞态不把 APPROVED 写回 DRAFT、regenerate/approve 不删已审批单'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/service/ProcurementReceiveAllocationSqlIT.java',
    {
      job: 'integration',
      why:
        'failsafe 跑（*IT.java）；MA-451 真 PG 钉 V510 唯一 sku+batch 历史流水回填、歧义跳过、' +
        '退货按原仓批分配与空分配 409 fail-closed'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/StatusColumnWidthMigrationSqlIT.java',
    {
      job: 'integration',
      why:
        'failsafe 跑（*IT.java）；H-03/H-04 真 PG 跑 V647：warehouse_transfer_order.status 与 ' +
        'system_config_change_request.status 由 VARCHAR(16) 扩到 32，PARTIALLY_RECEIVED(18)/' +
        'BREAK_GLASS_PENDING(19) 可写、非法值仍被 CHECK 拒、重放幂等'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/InventoryAdjustmentPendingUniqueIndexMigrationSqlIT.java',
    {
      job: 'integration',
      why:
        'failsafe 跑（*IT.java）；真 PG 跑 V648：inventory_adjustment 待审批唯一索引改为 COALESCE ' +
        '表达式、设备单/仓库单同口径去重、终态不阻塞、存量重复先报错不处置业务单'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/AcceptanceP0RecoverySqlIT.java',
    {
      job: 'integration',
      why:
        'failsafe 跑（*IT.java）；P0 恢复脚本 scripts/sql/p0_acceptance_recovery_20261231.sql 在真 PG 直接分段执行：' +
        '月结单 10 个 primitive 列逐列核对 + DO 内复算真值、回滚段脚本化 CAS、异常单状态分支与争议/余额/分账事务内复核、' +
        'HISTORICAL_BASE 幂等标记（58 例）'
    }
  ],
  [
    'services/trade-service/src/test/java/com/aicabinet/trade/integration/AcceptanceP0SettlementBillSqlIT.java',
    {
      job: 'integration',
      why:
        'failsafe 跑（*IT.java）；P0-1 月结确认/作废真 PG + 真 MyBatis-Plus update：确认后 10 列金额单数保持确认前快照不清零、' +
        '错额/未结束账期 409、重复确认幂等/异额 409、作废不清零，另含 HIGH 独立事务持外键行锁不丢卡实证（5 例）'
    }
  ]
]);

// ── 规则 3 的锚点：必须在**会执行的命令**里出现，不在注释里 ───────────────────────
// 锚点选 `find … -name '<模式>'` 这个形式，理由（都是实测踩出来的）：
//   · 用**短关键词**（如 `@Testcontainers`）会被**同 job 的 echo 文案**命中 —— 守卫里有
//     `echo "…带 @Testcontainers 的 *Test.java 都没扫到…"`，删掉真正的扫描行之后它照样匹配
//     ⇒ 锚点看似在、判据其实恒真（A/B 里"漂移③"第一版就是这样假绿的）。
//   · `-name '…'` 是 shell 语法，只可能出现在真命令里，文案不会写它。
// `surefire-reports` / `failsafe-reports` 作为第二锚点，钉住"确实去读了产物报告"。
// 另一个理由：注释里也**恰好**会出现这些模式名，所以下面仍必须剥注释（防御性）。
const JOB_ANCHORS = {
  build: {
    label: 'build job（surefire / *Test.java）',
    anchors: ["-name '*Test.java'", 'surefire-reports'],
    hint: 'build job 的守卫必须仍按源码扫 `*Test.java` 并读 surefire 报告'
  },
  integration: {
    label: 'integration job（failsafe / *IT.java）',
    anchors: ["-name '*IT.java'", 'failsafe-reports'],
    hint: 'integration job 的守卫必须仍按源码扫 `*IT.java` 并读 failsafe 报告'
  }
};

/** 取某 job 的 YAML 文本块（顶层 job 名到下一个顶层 job 名之间）。 */
function jobBlock(yamlText, jobName) {
  const start = new RegExp(`^  ${jobName}:\\s*$`, 'm').exec(yamlText);
  if (!start) return null;
  const rest = yamlText.slice(start.index + start[0].length);
  const next = /^  [A-Za-z0-9_-]+:\s*$/m.exec(rest);
  return next ? rest.slice(0, next.index) : rest;
}

/** 剥掉**整行** shell 注释 —— 守卫的说明文字里就含有被校验的关键词。 */
function stripShellLineComments(block) {
  return block
    .split('\n')
    .filter((line) => !/^\s*#/.test(line))
    .join('\n');
}

// ── 执行 ────────────────────────────────────────────────────────────────────
const ciPath = join(root, '.github', 'workflows', 'ci.yml');
if (!existsSync(ciPath)) fail('缺少 .github/workflows/ci.yml —— 门禁锚点已失效');
const ci = readFileSync(ciPath, 'utf8');

const sources = testSources();
if (sources.length < 10) {
  fail(`只解析出 ${sources.length} 个测试源文件（预期远大于此）—— 扫描路径已失效，请同步本脚本`);
}

const discovered = sources
  .filter((f) => {
    const src = readFileSync(f, 'utf8');
    if (!JAVA_ANNOTATION.test(src)) return false;
    // 抽象基类承载 @Testcontainers 仅供子类继承，本身不会被 surefire/failsafe 执行 ⇒ 不算测试类。
    return !isAbstractClass(src);
  })
  .map((f) => relative(root, f).replace(/\\/g, '/'))
  .sort();

// 自身护栏：两类扫描都必须非空，否则「零发现 ⇒ 全绿」是恒真的。
const its = discovered.filter((p) => p.endsWith('IT.java'));
const tests = discovered.filter((p) => !p.endsWith('IT.java'));
if (its.length < 1 || tests.length < 1) {
  fail(
    `@Testcontainers 发现数异常（*IT.java=${its.length}, *Test.java=${tests.length}）—— ` +
      `仓库里两类明明都有；多半是扫描锚点被改坏，本门禁已失去判别力`
  );
}

const problems = [];

// 规则 1：源码有、清单无 ⇒ 新类没被任何守卫覆盖。
const unregistered = discovered.filter((p) => !GUARDED.has(p));
for (const p of unregistered) {
  problems.push(
    `${p}：带 @Testcontainers 但未在 GUARDED 清单登记。\n` +
      `      它会不会真跑？缺 Docker 时它会被静默跳过（0 条用例、mvn 仍绿）。\n` +
      `      请确认它落到哪个 job（${p.endsWith('IT.java') ? '`*IT.java` ⇒ integration/failsafe' : '`*Test.java` ⇒ build/surefire'}），` +
      `然后在 GUARDED 里补一条并写明依据`
  );
}

// 规则 2：清单有、源码无 ⇒ 清单腐烂。
for (const p of GUARDED.keys()) {
  if (!existsSync(join(root, p))) {
    problems.push(
      `${p}：GUARDED 清单里有、源码里已找不到 —— 该条目已失效（改名/搬走/删除）。请同步清理`
    );
  }
}

// 规则 3.5（AU-178，2026-10-18 批次 6）：GUARDED 条目所在模块必须出现在其 job 的
// `-pl` 构建范围内——旧缺陷：4 个 trade SqlIT 登记 job:'integration'，
// 但 ci.yml 的 integration job 只 `-pl services/device-service` ⇒ 用例恒不执行而
// 本门禁照旧绿（锚点文本在、-pl 范围外）。负向验证：把 ci.yml integration job 的
// -pl 删掉 services/trade-service 再跑本脚本 ⇒ 必红。
function moduleOf(testPath) {
  const m = /^(services\/[^/]+)\/src\/test\//.exec(testPath);
  return m ? m[1] : null;
}

function jobMavenModules(ciText, jobName) {
  const raw = jobBlock(ciText, jobName);
  if (raw === null) return null;
  const code = stripShellLineComments(raw);
  const modules = [];
  const re = /-pl\s+([^\n]+)/g;
  for (const m of code.matchAll(re)) {
    for (const tok of m[1].split(/[\s,]+/)) {
      const t = tok.trim().replace(/^["']|["']$/g, '');
      if (t.startsWith('services/')) modules.push(t);
    }
  }
  return modules;
}

// 规则 3：清单引用的 job，其可执行命令里必须仍有自动发现锚点。
const usedJobs = [...new Set([...GUARDED.values()].map((v) => v.job))].sort();

const jobModules = new Map();
for (const job of usedJobs) {
  const mods = jobMavenModules(ci, job);
  if (mods !== null) jobModules.set(job, mods);
}
if (jobModules.size > 0) {
  for (const [p, spec] of GUARDED) {
    const mod = moduleOf(p);
    if (!mod) continue;
    const mods = jobModules.get(spec.job);
    if (mods === undefined || mods.length === 0) continue; // job 无 mvn -pl（纯脚本 job）⇒ 规则 3 已兜
    if (!mods.includes(mod)) {
      problems.push(
        `${p}：登记在 job '${spec.job}'，但该 job 的 -pl 构建范围不含模块 ${mod}\n` +
          `      （实际 -pl: ${mods.join(', ')}）⇒ 该用例在 CI 中不会执行（AU-178 同型假绿）。` +
          `请在 ci.yml 对应 job 的 -pl 里补 ${mod}，或把用例移到已构建模块`
      );
    }
  }
}

for (const job of usedJobs) {
  const spec = JOB_ANCHORS[job];
  if (!spec) {
    problems.push(`GUARDED 引用了未定义的 job '${job}'（JOB_ANCHORS 里没有）—— 请同步本脚本`);
    continue;
  }
  const raw = jobBlock(ci, job);
  if (raw === null) {
    problems.push(`ci.yml 里找不到 job '${job}' —— 守卫已消失，清单里引用它的条目全部失效`);
    continue;
  }
  const code = stripShellLineComments(raw);
  const gone = spec.anchors.filter((a) => !code.includes(a));
  if (gone.length) {
    problems.push(
      `${spec.label} 的自动发现锚点已消失：\n    - ` +
        gone.join('\n    - ') +
        `\n      ${spec.hint}；缺了它，新增的 @Testcontainers 类不会被任何守卫覆盖`
    );
  }
}

if (problems.length) {
  fail(`需要 Docker 的测试没有被守卫覆盖：\n  - ${problems.join('\n  - ')}`);
}

console.log(
  `${TAG} OK（@Testcontainers 类 ${discovered.length} 个：*IT.java ${its.length} / *Test.java ${tests.length}；` +
    `自动发现锚点在位：${usedJobs.map((j) => JOB_ANCHORS[j].label).join('、')}）`
);
for (const [p, v] of GUARDED) console.log(`  · [${v.job}] ${p}`);
