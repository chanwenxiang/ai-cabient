package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.DataChangeLog;
import com.aicabinet.trade.domain.DataConsistencyRecord;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.PaymentOperationTypes;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.DataChangeLogMapper;
import com.aicabinet.trade.mapper.DataConsistencyRecordMapper;
import com.aicabinet.trade.service.wallet.WalletLedgerEntryTypes;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 定时资金/库存一致性巡检（BE-004）。
 * <p>
 * 默认只记录 FAIL、不自动改数；修复须经 {@link #fixInconsistency(Long, Long)} /
 * {@link #fixInconsistencyDetailed(Long, Long)} 显式触发（并留 CONSISTENCY_FIX 审计）。
 * 源文件请保持 UTF-8。
 * <p>
 * 口径说明：
 * <ul>
 *   <li>ORDER_AMOUNT 扫 {@code PAID}/{@code PARTIAL_REFUNDED}（{@code DISPUTED} 尚在人工审单，故意排除）</li>
 *   <li>PAYMENT_AMOUNT 对 PAID/PARTIAL_REFUNDED/REFUNDED 用 LEFT JOIN，无流水且应付&gt;0 也会 FAIL</li>
 *   <li>INVENTORY_MISMATCH / INVENTORY_ORPHAN_LOT 修复时以在架批次合计为准回写汇总表</li>
 *   <li>POINTS_IDENTITY 只校验 available+used+expired=total，与 POINTS_BALANCE（流水合计）互补；
 *       两者均**仅巡检不自动修**——差在哪个桶要由人工按流水判方向，回写 total 会静默改「累计发放」（CB-058）</li>
 *   <li>PAID_GROSS_MISMATCH 只校验冻结毛额列 = 流水入账和（G11），同样**仅巡检**——
 *       该列是佣金基数来源，改写等于动钱；冻结&gt;入账和是资损方向，冻结&lt;入账和含争议加价的已知形态</li>
 *   <li>净额类判据（PAYMENT_AMOUNT / ORDER_AMOUNT 提示语 / 两条修复路径取数）的类型清单
 *       一律取自 {@link PaymentOperationTypes}，**禁止在本类内再写字面清单**
 *       （门禁 {@code check:payment-net-types-single-source}；起因见 lessons-learned #326）</li>
 *   <li>MERCHANT/LINE/STAFF × {WALLET, WALLET_LEDGER_SUM} + WALLET_LEDGER_CHAIN 三域同表按 {@code domain} 泛化；
 *       链判据只看 balance 维度、跳过每 owner 首行（V388 搬运的历史首行不保证从 0 起）</li>
 * </ul>
 */
@Service
public class DataConsistencyService {
    private static final String UPDATE_CABINET_ORDER_SET_TOTAL_AMOUNT_CENTS_WHERE_ORDER_ID = "UPDATE cabinet_order SET total_amount_cents = ? WHERE order_id = ?";
    private static final String INVENTORY_MISMATCH = "INVENTORY_MISMATCH";
    private static final String INVENTORY_ORPHAN_LOT = "INVENTORY_ORPHAN_LOT";
    /** B批 A 档（§7.38）：有货道建档、汇总台账有货，却一行批次账本都没有的柜机。 */
    private static final String INVENTORY_NO_LOT_LEDGER = "INVENTORY_NO_LOT_LEDGER";
    private static final String POINTS_BALANCE = "POINTS_BALANCE";
    private static final String POINTS_IDENTITY = "POINTS_IDENTITY";
    /**
     * P1-7：会员累计消费的两套真相对账。
     *
     * <p>{@code member.total_spent} 是 {@code DECIMAL(12,2)}「元」（{@code MemberService.onOrderPaid}
     * 累加、{@code calculateMemberLevel} 判等级），{@code user_info.total_spent_cents} 是
     * {@code BIGINT}「分」。报告 §03 P1-7 指出该分列「Java 侧零引用」，且
     * DataConsistencyService 里 {@code total_spent} 出现 0 次 ⇒ 两列必然不等、且无人发现。
     *
     * <p>V546 已回填、{@code onOrderPaid} 已双写，本规则负责「之后不许再漂」。
     * 判据只比两列（不重算订单），因为「累计消费 = Σ订单净额」还涉及退款/部分退的时序口径，
     * 硬比会让巡检长期误报（报告 §18.3 的教训）—— 跨口径比对等 P1-24 定下 RevenueCaliber 再做。
     */
    private static final String MEMBER_TOTAL_SPENT = "MEMBER_TOTAL_SPENT";
    /**
     * P2 级观察项（P1-7 的次生风险）：INT 金额列逼近上限。
     *
     * <p>全库约 54 个金额列是 {@code integer}（上限 2,147,483,647 分 ≈ <b>2147 万元</b>）。
     * 报告 §03 P1-7 判断「对聚合列是潜在溢出面」，但**实测否定了一半**：
     * 真正的聚合列（{@code device_info.total_sales_cents} / {@code *_gmv_cents} /
     * {@code user_info.total_spent_cents}）**已全部是 BIGINT**；54 个 INT 里没有一个是聚合列，
     * 都是单笔交易金额（几百元）或配置单价（万元级），2147 万到不了。
     *
     * <p>所以本规则**不驱动改类型**（{@code ALTER TYPE integer→bigint} 在 PG 会重写整表 +
     * 取 ACCESS EXCLUSIVE 锁，54 列散在 40+ 张表，为一个到不了的上限去锁核心交易表不划算），
     * 而是**兜住「未来有人把聚合值写进单笔列」**这种误用：一旦某列真的逼近上限，
     * 说明它被当成了累加器，那时再按需迁移。
     */
    private static final String INT_MONEY_OVERFLOW = "INT_MONEY_OVERFLOW";
    /** 告警阈值：1 亿分 = 100 万元。取 INT 上限（2147 万元）的 1/21，留足迁移窗口。 */
    private static final long INT_MONEY_WARN_CENTS = 100_000_000L;


    private static final String REVENUE_SPLIT_SUM = "REVENUE_SPLIT_SUM";
    private static final String REVENUE_SPLIT_MISSING = "REVENUE_SPLIT_MISSING";
    /** MA-270：已退款订单的分账毛额必须等于净额（冻结毛额 − refunded）。 */
    static final String REVENUE_SPLIT_REFUND_STALE = "REVENUE_SPLIT_REFUND_STALE";
    /** B3（V485）：退款流水合计必须等于订单 refunded_cents（漏埋点/双记的巡检兜底）。 */
    static final String REFUND_FLOW_VS_ORDER_MISMATCH = "REFUND_FLOW_VS_ORDER_MISMATCH";
    /**
     * 审计 §10#72：平台资金池恒等式 balance = Σflow（{@code platform_fund_account.balance_cents}
     * 必须等于该账户 {@code platform_fund_flow.amount_cents} 合计）。原实现只有「余额 vs 在途待付」
     * 的备付缺口告警，没有任何巡检——台账写坏或余额被负向写到 10 亿都不会有人知道。
     */
    static final String PLATFORM_FUND_IDENTITY = "PLATFORM_FUND_IDENTITY";
    private static final String WAREHOUSE_NEGATIVE = "WAREHOUSE_NEGATIVE";
    private static final String WAREHOUSE_LEDGER = "WAREHOUSE_LEDGER";
    private static final String WAREHOUSE_RESERVED = "WAREHOUSE_RESERVED";
    private static final String OUTBOUND_HANDOVER = "OUTBOUND_HANDOVER";
    /**
     * 三域钱包判据的类型后缀：判据按 {@code domain + 后缀} 拼出（见 {@link #WALLET_DOMAINS}），
     * {@code applyFix} 用后缀而非逐个枚举识别「仅巡检」——逐个枚举正是补货员域当初被漏掉的方式
     * （统一前四份手写副本只有商户/线长，STAFF 钱包错了没人查）。
     */
    private static final String WALLET_BALANCE_TYPE_SUFFIX = "_WALLET";
    private static final String WALLET_LEDGER_SUM_TYPE_SUFFIX = "_WALLET_LEDGER_SUM";
    /** 三域共用的流水链断裂判据（checkKey 带 domain 前缀，故类型只有一条）。 */
    private static final String WALLET_LEDGER_CHAIN = "WALLET_LEDGER_CHAIN";
    /**
     * V388 三域物理统一后 {@code wallet_account}/{@code wallet_ledger} 的域全集。
     * 判据按此循环 ⇒ 不可能再出现「只写了商户/线长、补货员钱包错了没人查」的盲区。
     */
    private static final List<String> WALLET_DOMAINS = List.of("MERCHANT", "LINE", "STAFF");
    private static final Map<String, String> WALLET_DOMAIN_LABELS =
            Map.of("MERCHANT", "商户", "LINE", "线长", "STAFF", "补货员");
    private static final String DEVICE_LEDGER = "DEVICE_LEDGER";
    private static final String COUPON_OVER_QUOTA = "COUPON_OVER_QUOTA";
    private static final String TOTAL_AMOUNT_CENTS = "total_amount_cents";
    private static final String DATA_CONSISTENCY = "data-consistency";
    private static final String COUPON_USED_LINK = "COUPON_USED_LINK";
    private static final String COUPON_DISCOUNT = "coupon_discount";
    private static final String PAYMENT_AMOUNT = "PAYMENT_AMOUNT";
    /** 冻结毛额 vs 流水入账和（G11，2026-10-18）；仅巡检，不自动修（改列=改佣金基数）。 */
    private static final String PAID_GROSS_MISMATCH = "PAID_GROSS_MISMATCH";
    private static final String ORDER_LINE_SUM = "ORDER_LINE_SUM";
    private static final String WALLET_BALANCE = "WALLET_BALANCE";
    private static final String REFUND_AMOUNT = "REFUND_AMOUNT";
    private static final String ORDER_AMOUNT = "ORDER_AMOUNT";
    /** 关联投影漂移（扣库/退款库存/争议/订单归属）；仅巡检，不自动修。 */
    private static final String CROSS_LINK = "CROSS_LINK";
    private static final String EXPECTED = "expected";
    private static final String ORDER_ID = "order_id";
    private static final String ACTUAL = "actual";
    private static final String LOT_ON_SALE_STATUSES =
            "UPPER(COALESCE(l.status, '')) IN ('ON_SALE', 'NEAR_EXPIRY')";
    /**
     * 钱包冻结/解冻的<b>备忘行</b>：只挪冻结维度、<b>不改变总余额</b>（freeze 不动 balance、
     * release 亦不动），故对账「Σ资金流水 = 总余额」时必须剔除（见 {@link #checkWalletLedgerSumConsistency(String)}）。
     *
     * <p>§05#30（2026-12-06）：字面量清单已上收为
     * {@link com.aicabinet.trade.service.wallet.WalletLedgerEntryTypes#MEMO_ENTRY_TYPES_SQL}
     * 单源——本类不再手写类型清单，新增备忘类型只改那一处。
     */
    private static final String LEDGER_MEMO_ENTRY_TYPES = WalletLedgerEntryTypes.MEMO_ENTRY_TYPES_SQL;

    private static final Logger log = LoggerFactory.getLogger(DataConsistencyService.class);

    public static final String STATUS_PASS = "PASS";
    public static final String STATUS_FAIL = "FAIL";
    public static final String STATUS_FIXED = "FIXED";
    /** §04#11：巡检自动关闭的误报——与人工修复的 FIXED 区分，带审计。 */
    public static final String STATUS_AUTO_CLOSED = "AUTO_CLOSED";

    /** 单轮巡检最多落库的不一致条数，避免全表扫描撑爆内存。 */
    private static final int CHECK_BATCH = 200;

    /** 显式修复结果（供运营 API 回传 message）。 */
    /** F3b：事务内只登记退款意图，事务提交后再发渠道。 */
    record RefundIntent(String orderId, int overCents, int netPaidCents) {}

    record FixPlan(FixOutcome outcome, List<RefundIntent> refunds) {}

    public record FixOutcome(boolean fixed, String message) {
        public static FixOutcome ok(String message) {
            return new FixOutcome(true, message);
        }

        public static FixOutcome fail(String message) {
            return new FixOutcome(false, message);
        }
    }

    private final DataChangeLogMapper changeLogRepository;
    private final DataConsistencyRecordMapper consistencyRepository;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final ScheduledTaskService taskService;
    private final DistributedLockService distributedLockService;
    private final CouponService couponService;
    private final CabinetOrderMapper cabinetOrderRepository;
    private final OrderPaymentService orderPaymentService;
    /** MA-270：退多收后按净额回算分账（@Lazy 防与分账侧潜在循环）。 */
    private final RevenueSplitService revenueSplitService;
    private final AdminAuditService auditService;
    private final DataConsistencyService self;

    public DataConsistencyService(DataChangeLogMapper changeLogRepository,
                                  DataConsistencyRecordMapper consistencyRepository,
                                  JdbcTemplate jdbcTemplate,
                                  ObjectMapper objectMapper,
                                  ScheduledTaskService taskService,
                                  DistributedLockService distributedLockService,
                                  CouponService couponService,
                                  CabinetOrderMapper cabinetOrderRepository,
                                  OrderPaymentService orderPaymentService,
                                  @Lazy RevenueSplitService revenueSplitService,
                                  AdminAuditService auditService,
                                  @Lazy DataConsistencyService self) {
        this.changeLogRepository = changeLogRepository;
        this.consistencyRepository = consistencyRepository;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.taskService = taskService;
        this.distributedLockService = distributedLockService;
        this.couponService = couponService;
        this.cabinetOrderRepository = cabinetOrderRepository;
        this.orderPaymentService = orderPaymentService;
        this.revenueSplitService = revenueSplitService;
        this.auditService = auditService;
        this.self = self;
    }

    private JdbcTemplate requireJdbc() {
        return java.util.Objects.requireNonNull(jdbcTemplate, "jdbcTemplate");
    }

    private int queryInt(String sql, Object... args) {
        Integer value = requireJdbc().query(sql, rs -> rs.next() ? rs.getInt(1) : 0, args);
        return value != null ? value : 0;
    }

    private Integer queryNullableInt(String sql, Object... args) {
        return requireJdbc().query(sql, rs -> rs.next() ? rs.getInt(1) : null, args);
    }

    /** 记录业务变更（可选审计）；失败不影响主流程。 */
    public void logChange(String tableName, String recordId, String operation,
                          Object oldValue, Object newValue, String changedBy) {
        try {
            DataChangeLog changeLog = new DataChangeLog();
            changeLog.setTableName(tableName);
            changeLog.setRecordId(recordId);
            changeLog.setOperation(operation);
            changeLog.setOldValue(oldValue != null ? objectMapper.writeValueAsString(oldValue) : null);
            changeLog.setNewValue(newValue != null ? objectMapper.writeValueAsString(newValue) : null);
            changeLog.setChangedBy(changedBy);
            changeLogRepository.save(changeLog);
        } catch (Exception e) {
            log.error("记录数据变更失败", e);
        }
    }

    @Scheduled(fixedDelay = 300000)
    public void performConsistencyCheck() {
        long start = System.nanoTime();
        if (!taskService.tryBegin(DATA_CONSISTENCY, 900)) {
            return;
        }
        boolean failed = false;
        String summary = "巡检完成，无不一致";
        try {
            int failCount = runConsistencyCheck();
            summary = failCount <= 0
                    ? "巡检通过，无不一致"
                    : "巡检完成，仍有不一致 " + failCount + " 条";
        } catch (Exception e) {
            failed = true;
            taskService.finish(DATA_CONSISTENCY, "FAILED", e.getMessage(), start);
            throw e;
        } finally {
            if (!failed) {
                taskService.finish(DATA_CONSISTENCY, "SUCCESS", summary, start);
            }
        }
    }

    /** 立即巡检（运营手动触发 / 联调）。返回当前仍为 FAIL 的条数。 */
    public int runConsistencyCheck() {
        log.info("开始数据一致性巡检");
        try {
            checkOrderConsistency();
            checkPaymentConsistency();
            checkPaidGrossConsistency();
            checkInventoryConsistency();
            checkInventoryOrphanLotConsistency();
            checkInventoryNoLotLedgerConsistency();
            checkPointsConsistency();
            checkPointsIdentityConsistency();
            checkMemberTotalSpentConsistency();
            checkIntMoneyColumnOverflow();
            checkCouponIssuedConsistency();
            checkCouponOverQuotaConsistency();
            checkWalletBalanceConsistency();
            for (String domain : WALLET_DOMAINS) {
                checkWalletLatestBalanceConsistency(domain);
                checkWalletLedgerSumConsistency(domain);
            }
            checkWalletLedgerChainConsistency();
            checkRefundAmountConsistency();
            checkOrderLineSumConsistency();
            checkCouponUsedLinkConsistency();
            checkRevenueSplitSumConsistency();
            checkRevenueSplitMissingConsistency();
            checkRevenueSplitRefundStaleConsistency();
            checkRefundFlowVsOrderConsistency();
            checkWarehouseNegativeConsistency();
            checkWarehouseLedgerConsistency();
            checkWarehouseReservationConsistency();
            checkDeviceLedgerConsistency();
            checkOutboundHandoverConsistency();
            checkCrossLinkConsistency();
            checkPlatformFundIdentityConsistency();
        } catch (RuntimeException e) {
            // R19-7（2026-11-12）：以前这里 `catch (Exception) { log.error }` 后继续往下走，
            // 于是巡检中途崩掉时 getFailedChecks() 只反映「已跑完的那几项」，
            // 任务结果仍是 SUCCESS / 「巡检通过，无不一致」——资金对账最该报警的地方假绿。
            // 中断即结论不可信：向上抛，让 runScheduled 落 FAILED、手动触发返回 5xx。
            log.error("数据一致性巡检中断，本次结论不可信（不得报『无不一致』）", e);
            throw e;
        }
        log.info("数据一致性巡检结束");
        // §05#29（2026-12-06）：对外数字必须走真实 COUNT——getFailedChecks() 带 200 上限，
        // 真实超过 200 时「巡检发现 200 条」会让运营严重低估失控程度。列表展示仍走
        // getFailedChecks()（前 200 条 + 总数），两者语义分开。
        return Math.toIntExact(consistencyRepository.countByStatus(STATUS_FAIL));
    }

    /**
     * PAID/PARTIAL_REFUNDED 订单头金额 vs 明细折后合计（明细 − 券；不含 DISPUTED）。
     *
     * <p>MA-029 方案 A（2026-11-02）：会员/活动折扣都在 {@code line_amount_cents} 的单价里
     * 已经生效，所以应收 = 行合计 − 券。本式以前还减了一次 {@code member_discount_cents}，
     * 在该列恒 0 时看着对；结算一开始真实入账会员折扣，这条就会把每单会员折扣误报成不一致
     * （与 813bb20e 拆掉的修复侧那条雷同形）。会员档自本批起只是留档，仍随消息打印供人工看差额构成。
     */
    void checkOrderConsistency() {
        String sql = "SELECT o.order_id, o.total_amount_cents, "
                + "COALESCE(SUM(ol.line_amount_cents), 0) AS line_subtotal, "
                + "COALESCE(o.coupon_discount_cents, 0) AS coupon_discount, "
                + "COALESCE(o.member_discount_cents, 0) AS member_discount, "
                + "COALESCE(SUM(ol.line_amount_cents), 0) "
                + "- COALESCE(o.coupon_discount_cents, 0) AS payable_from_lines, "
                + "COALESCE((SELECT SUM(" + PaymentOperationTypes.netCaseSql("po.") + ") FROM payment_operation po "
                + "  WHERE po.order_id = o.order_id AND po.status = 'COMPLETED' "
                + "  AND " + PaymentOperationTypes.netTypesFilterSql("po.") + "), 0) AS net_paid "
                + "FROM cabinet_order o LEFT JOIN cabinet_order_line ol ON o.order_id = ol.order_id "
                + "WHERE o.status IN ('PAID', 'PARTIAL_REFUNDED') "
                + "GROUP BY o.order_id, o.total_amount_cents, o.coupon_discount_cents, o.member_discount_cents "
                + "HAVING o.total_amount_cents <> COALESCE(SUM(ol.line_amount_cents), 0) "
                + "- COALESCE(o.coupon_discount_cents, 0) "
                + "LIMIT " + CHECK_BATCH;

        Set<String> failing = new HashSet<>();
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql);
        for (Map<String, Object> row : rows) {
            String orderId = String.valueOf(row.get(ORDER_ID));
            failing.add(orderId);
            String header = String.valueOf(row.get(TOTAL_AMOUNT_CENTS));
            String payable = String.valueOf(row.get("payable_from_lines"));
            recordInconsistency(ORDER_AMOUNT, "cabinet_order",
                    orderId,
                    header,
                    payable,
                    buildOrderAmountErrorMessage(row));
        }
        resolveStaleFailuresIfComplete(ORDER_AMOUNT, failing, rows.size());
    }

    static String buildOrderAmountErrorMessage(Map<String, Object> row) {
        int header = toInt(row.get(TOTAL_AMOUNT_CENTS));
        int lineSubtotal = toInt(row.get("line_subtotal"));
        int couponDiscount = toInt(row.get(COUPON_DISCOUNT));
        int memberDiscount = toInt(row.get("member_discount"));
        int payable = toInt(row.get("payable_from_lines"));
        int netPaid = toInt(row.get("net_paid"));
        StringBuilder msg = new StringBuilder();
        msg.append("订单头 ").append(header).append(" ≠ 按明细应收 ").append(payable)
                .append("（明细 ").append(lineSubtotal)
                .append("，券 ").append(couponDiscount)
                .append("，会员 ").append(memberDiscount).append("）");
        if (couponDiscount > lineSubtotal) {
            msg.append("；券抵扣超过明细，疑似未封顶");
        }
        if (netPaid == header && header == lineSubtotal && payable != header) {
            msg.append("；实付与明细原价一致，券字段未生效（可尝试「修复」清除脏券）");
        } else if (netPaid == payable && payable != header) {
            msg.append("；实付已按折后入账，订单头未同步");
        } else if (netPaid != header && netPaid != payable) {
            msg.append("；实付 ").append(netPaid).append(" 与订单头/折后均不符，需人工核对");
        }
        return msg.toString();
    }

    private static int toInt(Object value) {
        if (value == null) {
            return 0;
        }
        if (value instanceof Number n) {
            return n.intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(value));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /**
     * 净入账（COMPLETED 入账类型 − REFUND，清单取自 {@link PaymentOperationTypes}）vs 订单应付净额。
     * 期望 = 订单头 − 已退（{@code refunded_cents}）；REFUNDED 期望净额为 0（全额退，
     * 状态与已退额不一致时仍能检出）。LEFT JOIN 可检出「已付状态却无流水」。
     *
     * <p>🔴 此后期望直接取订单头：凡退过款（PARTIAL_REFUNDED，或状态仍 PAID 的部分退款——
     * 本系统常态）净入账必然比订单头少一个退款额，恒报「期望≠实际」假阳性，
     * 且本类型可点「修复」，误报会把运营引向错误的多收退款判断。</p>
     */
    void checkPaymentConsistency() {
        String netCase = PaymentOperationTypes.netCaseSql("po.");
        String expectedExpr = "CASE WHEN o.status = 'REFUNDED' THEN 0 "
                + "ELSE o.total_amount_cents - COALESCE(o.refunded_cents, 0) END";
        String sql = "SELECT o.order_id, "
                + expectedExpr + " AS expected_cents, "
                + "COALESCE(SUM(" + netCase + "), 0) AS net_paid "
                + "FROM cabinet_order o "
                + "LEFT JOIN payment_operation po ON po.order_id = o.order_id "
                + "AND po.status = 'COMPLETED' "
                + "AND " + PaymentOperationTypes.netTypesFilterSql("po.") + " "
                + "WHERE o.status IN ('PAID', 'REFUNDED', 'PARTIAL_REFUNDED') "
                + "GROUP BY o.order_id, o.status, o.total_amount_cents, o.refunded_cents "
                + "HAVING " + expectedExpr + " <> COALESCE(SUM(" + netCase + "), 0) "
                + "LIMIT " + CHECK_BATCH;

        Set<String> failing = new HashSet<>();
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql);
        for (Map<String, Object> row : rows) {
            String orderId = String.valueOf(row.get(ORDER_ID));
            failing.add(orderId);
            String expected = String.valueOf(row.get("expected_cents"));
            String actual = String.valueOf(row.get("net_paid"));
            recordInconsistency(PAYMENT_AMOUNT, "payment_operation",
                    orderId,
                    expected,
                    actual,
                    "期望净入账 " + expected + " ≠ 实际净入账 " + actual + "（请走退款/调账）");
        }
        resolveStaleFailuresIfComplete(PAYMENT_AMOUNT, failing, rows.size());
    }

    /**
     * 冻结毛额对账（G11，2026-10-18）：{@code cabinet_order.paid_amount_cents} 必须等于
     * 该单 COMPLETED 的入账类型流水之和（定义见 V384/CB-057，与
     * {@code PaymentOperationMapper.chargedCompletedCents} 逐字同构，过滤清单取自
     * {@link PaymentOperationTypes#inboundTypesFilterSql(String)}）。只扫冻结过的单
     * （{@code paid_amount_cents > 0}；0 = 从未扣到款，读侧回落 {@code total}）。
     *
     * <p>两个方向含义不同：
     * <ul>
     *   <li>冻结 &gt; 入账和：流水缺钱（挂错单/重复冻结/流水缺失）——V384 回填断言的同款资损方向，必须人工核实；</li>
     *   <li>冻结 &lt; 入账和：冻结之后又有入账流水未重放 {@code freezePaidAmount}——
     *       争议改单<b>加价</b>（{@code ADJUST_CHARGE}，V384 头注释「争议改单不得改写本列」）
     *       属已知设计形态，佣金基数按首冻口径偏小；其余出现则是漏重放，同样偏佣金基数。</li>
     * </ul>
     * 仅巡检：自动改写本列等于改佣金基数（资损面），必须人工按流水定方向。
     */
    void checkPaidGrossConsistency() {
        String sql = "SELECT o.order_id, "
                + "o.paid_amount_cents AS frozen_gross, "
                + "COALESCE(SUM(po.amount_cents), 0) AS inbound_sum "
                + "FROM cabinet_order o "
                + "LEFT JOIN payment_operation po ON po.order_id = o.order_id "
                + "AND po.status = 'COMPLETED' "
                + "AND " + PaymentOperationTypes.inboundTypesFilterSql("po.") + " "
                + "WHERE o.paid_amount_cents > 0 "
                + "GROUP BY o.order_id, o.paid_amount_cents "
                + "HAVING o.paid_amount_cents <> COALESCE(SUM(po.amount_cents), 0) "
                + "LIMIT " + CHECK_BATCH;

        Set<String> failing = new HashSet<>();
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql);
        for (Map<String, Object> row : rows) {
            String orderId = String.valueOf(row.get(ORDER_ID));
            failing.add(orderId);
            String frozen = String.valueOf(row.get("frozen_gross"));
            String inbound = String.valueOf(row.get("inbound_sum"));
            recordInconsistency(PAID_GROSS_MISMATCH, "cabinet_order",
                    orderId,
                    frozen,
                    inbound,
                    buildPaidGrossErrorMessage(toInt(row.get("frozen_gross")), toInt(row.get("inbound_sum"))));
        }
        resolveStaleFailuresIfComplete(PAID_GROSS_MISMATCH, failing, rows.size());
    }

    /** 冻结毛额 ≠ 流水入账和的提示语：按两个方向给出核对路径（静态便于单测）。 */
    static String buildPaidGrossErrorMessage(int frozenGross, int inboundSum) {
        if (frozenGross > inboundSum) {
            return "冻结毛额 " + frozenGross + " 大于流水入账和 " + inboundSum
                    + "：流水缺钱（挂错 order_id/重复冻结/流水缺失），资损方向，禁止改列迁就流水，须逐笔核实";
        }
        return "冻结毛额 " + frozenGross + " 小于流水入账和 " + inboundSum
                + "：冻结后仍有入账流水未重放冻结（争议改单加价属已知形态），佣金基数偏小方向，请人工核对是否需补冻结";
    }

    /**
     * 柜机 SKU 汇总库存 vs 在架批次合计（ON_SALE + NEAR_EXPIRY；临期仍占位可售）。
     * 只记录，不自动改库存（避免误伤 FEFO 批次）。
     *
     * <p>🔴 口径修正（2026-10-10）：仅对<b>已启用批次账本</b>的柜机校验 —— 判据用
     * {@code EXISTS(device_sku_lot WHERE device_id = i.device_id)}，与写侧
     * {@link InventoryLotService#deviceUsesLotLedger}（存在任意 lot 行）<b>同一条判据</b>。
     * 无批次柜机（如演示柜 500909625160）售货/退货在 {@code InventoryService} 里走
     * {@code applyDelta} 直改汇总表、批次表本就为空，旧判据会对它<b>永久</b>报
     * 「汇总 ≠ 批次」假阳性（dev 库实测恒 6 条，永远消解不掉）。
     */
    void checkInventoryConsistency() {
        String sql = "SELECT i.device_id, i.sku_id, i.quantity AS expected_qty, "
                + "COALESCE(SUM(l.quantity), 0) AS lot_qty "
                + "FROM device_sku_inventory i "
                + "LEFT JOIN device_sku_lot l ON l.device_id = i.device_id AND l.sku_id = i.sku_id "
                + "AND " + LOT_ON_SALE_STATUSES + " "
                + "WHERE EXISTS (SELECT 1 FROM device_sku_lot x WHERE x.device_id = i.device_id) "
                + "GROUP BY i.device_id, i.sku_id, i.quantity "
                + "HAVING i.quantity <> COALESCE(SUM(l.quantity), 0) "
                + "LIMIT " + CHECK_BATCH;

        Set<String> failing = new HashSet<>();
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql);
        for (Map<String, Object> row : rows) {
            String key = row.get("device_id") + "|" + row.get("sku_id");
            failing.add(key);
            String expected = String.valueOf(row.get("expected_qty"));
            String actual = String.valueOf(row.get("lot_qty"));
            recordInconsistency(INVENTORY_MISMATCH, "device_sku_inventory",
                    key,
                    expected,
                    actual,
                    "汇总库存 " + expected + " ≠ 在架批次合计 " + actual);
        }
        resolveStaleFailuresIfComplete(INVENTORY_MISMATCH, failing, rows.size());
    }

    /**
     * 在架批次有库存，但缺失 device_sku_inventory 汇总行（补货写批后漏同步）。
     */
    void checkInventoryOrphanLotConsistency() {
        String sql = "SELECT l.device_id, l.sku_id, COALESCE(SUM(l.quantity), 0) AS lot_qty "
                + "FROM device_sku_lot l "
                + "WHERE " + LOT_ON_SALE_STATUSES + " AND l.quantity > 0 "
                + "AND NOT EXISTS ( "
                + "  SELECT 1 FROM device_sku_inventory i "
                + "  WHERE i.device_id = l.device_id AND i.sku_id = l.sku_id) "
                + "GROUP BY l.device_id, l.sku_id "
                + "LIMIT " + CHECK_BATCH;

        Set<String> failing = new HashSet<>();
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql);
        for (Map<String, Object> row : rows) {
            String key = row.get("device_id") + "|" + row.get("sku_id");
            failing.add(key);
            String lotQty = String.valueOf(row.get("lot_qty"));
            recordInconsistency(INVENTORY_ORPHAN_LOT, "device_sku_lot",
                    key, "0", lotQty,
                    "有在架批次合计 " + lotQty + " 但无汇总库存行");
        }
        resolveStaleFailuresIfComplete(INVENTORY_ORPHAN_LOT, failing, rows.size());
    }

    /**
     * 有货道建档、汇总台账有货，但该机<b>一行批次账本都没有</b>（B批 A 档，2026-10-26 §7.38）。
     *
     * <p>这类柜机在所有既有巡检里是<b>隐形</b>的：{@link #checkInventoryConsistency()} 的谓词带
     * {@code EXISTS(device_sku_lot)}（2026-10-10 为消演示柜永久假阳性做的口径修正），无批次柜整体
     * 被排除；而 {@code DeviceSlotService.loadBookQtyBySlot} 只读批次表且<b>无回退</b> ⇒ 每个货道
     * 账面恒 0、看板全缺货、补货建议按满 par 提量，且没有任何一处会报警。
     *
     * <p>「有账本」的判据与写侧 {@link InventoryLotService#deviceUsesLotLedger}（存在任意 lot 行）
     * <b>同一条</b>，这里只取其反面，不再造一套定义。<b>只记录不修数</b>：正解是让期初走真实补货/
     * 收货入库（{@code InventoryLotService.doAddRestock} 在无 lot 行时会新建批次账本并同步汇总），
     * 而不是把汇总硬摊成 lot 行 —— 那是 B 档，会连带翻转结算 FEFO、消费者可售口径与 V271
     * 钱货关联约束触发器的适用范围，必须等真柜第一次真实补货之后再复评。
     */
    void checkInventoryNoLotLedgerConsistency() {
        String sql = "SELECT i.device_id, i.sku_id, i.quantity AS expected_qty, "
                + "(SELECT COUNT(*) FROM device_slot s "
                + "  WHERE s.device_id = i.device_id AND s.enabled AND s.par_level > 0 "
                + "  AND s.assigned_sku_id = i.sku_id) AS slot_cnt "
                + "FROM device_sku_inventory i "
                + "WHERE i.quantity > 0 "
                + "AND NOT EXISTS (SELECT 1 FROM device_sku_lot l WHERE l.device_id = i.device_id) "
                + "AND EXISTS (SELECT 1 FROM device_slot s "
                + "  WHERE s.device_id = i.device_id AND s.enabled AND s.par_level > 0 "
                + "  AND s.assigned_sku_id = i.sku_id) "
                + "AND EXISTS (SELECT 1 FROM device_info d "
                + "  WHERE d.device_id = i.device_id AND d.is_deleted = false) "
                + "ORDER BY i.device_id, i.sku_id "
                + "LIMIT " + CHECK_BATCH;

        Set<String> failing = new HashSet<>();
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql);
        for (Map<String, Object> row : rows) {
            String key = row.get("device_id") + "|" + row.get("sku_id");
            failing.add(key);
            String qty = String.valueOf(row.get("expected_qty"));
            recordInconsistency(INVENTORY_NO_LOT_LEDGER, "device_sku_inventory",
                    key,
                    qty,
                    "0",
                    "汇总台账 " + qty + " 件但该柜无批次账本行（" + row.get("slot_cnt")
                            + " 个启用货道绑此 SKU 且 par>0）⇒ 货道账面恒 0、看板全缺货；"
                            + "期初请走真实补货/收货入库生成批次账本");
        }
        resolveStaleFailuresIfComplete(INVENTORY_NO_LOT_LEDGER, failing, rows.size());
    }

    /**
     * 会员可用积分 vs 积分流水 points 字段合计（EARN 为正、USE/EXPIRE 为负）。
     */
    void checkPointsConsistency() {
        String sql = "SELECT m.member_id, m.available_points AS expected, "
                + "COALESCE((SELECT SUM(l.points) "
                + "  FROM member_points_log l WHERE l.member_id = m.member_id), 0) AS calculated "
                + "FROM member m "
                + "WHERE m.available_points <> COALESCE((SELECT SUM(l.points) "
                + "  FROM member_points_log l WHERE l.member_id = m.member_id), 0) "
                + "LIMIT " + CHECK_BATCH;

        Set<String> failing = new HashSet<>();
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql);
        for (Map<String, Object> row : rows) {
            String memberId = String.valueOf(row.get("member_id"));
            failing.add(memberId);
            String expected = String.valueOf(row.get(EXPECTED));
            String actual = String.valueOf(row.get("calculated"));
            recordInconsistency(POINTS_BALANCE, "member",
                    memberId, expected, actual,
                    "可用积分 " + expected + " ≠ 积分日志汇总 " + actual);
        }
        resolveStaleFailuresIfComplete(POINTS_BALANCE, failing, rows.size());
    }

    /**
     * 会员积分三角恒等式：available + used + expired = total。
     */
    void checkPointsIdentityConsistency() {
        String sql = "SELECT m.member_id, "
                + "COALESCE(m.total_points, 0) AS expected, "
                + "COALESCE(m.available_points, 0) + COALESCE(m.used_points, 0) "
                + "+ COALESCE(m.expired_points, 0) AS calculated "
                + "FROM member m "
                + "WHERE COALESCE(m.total_points, 0) <> COALESCE(m.available_points, 0) "
                + "+ COALESCE(m.used_points, 0) + COALESCE(m.expired_points, 0) "
                + "LIMIT " + CHECK_BATCH;

        Set<String> failing = new HashSet<>();
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql);
        for (Map<String, Object> row : rows) {
            String memberId = String.valueOf(row.get("member_id"));
            failing.add(memberId);
            String expected = String.valueOf(row.get(EXPECTED));
            String actual = String.valueOf(row.get("calculated"));
            recordInconsistency(POINTS_IDENTITY, "member",
                    memberId, expected, actual,
                    "累计积分 " + expected + " ≠ available+used+expired " + actual);
        }
        resolveStaleFailuresIfComplete(POINTS_IDENTITY, failing, rows.size());
    }

    /**
     * P1-7：会员累计消费「两套真相」对账 —— {@code member.total_spent}（元）vs
     * {@code user_info.total_spent_cents}（分）。
     *
     * <p>期望值取「元 × 100」，因为 {@code onOrderPaid} 的累加就是
     * {@code BigDecimal.valueOf(paidAmountCents, 2)}（分 → 元），两侧同源、可逐行精确比对。
     *
     * <p><b>为什么不比「Σ订单净额」</b>：那要处理退款/部分退的时序（订单已退但退款回调未到、
     * 结算与补缴两条路径的幂等），口径未定前硬比会让巡检长期误报 —— 正是报告 §18.3
     * 「口径未实测支持就出结论」的教训。跨口径比对等 P1-24 的 RevenueCaliber 落地后再加。
     */
    void checkMemberTotalSpentConsistency() {
        String sql = "SELECT m.member_id, "
                + "round(COALESCE(m.total_spent, 0) * 100)::bigint AS expected, "
                + "COALESCE(u.total_spent_cents, 0) AS calculated "
                + "FROM member m "
                + "JOIN user_info u ON u.user_id = m.user_id "
                + "WHERE round(COALESCE(m.total_spent, 0) * 100)::bigint"
                + " <> COALESCE(u.total_spent_cents, 0) "
                + "LIMIT " + CHECK_BATCH;

        Set<String> failing = new HashSet<>();
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql);
        for (Map<String, Object> row : rows) {
            String memberId = String.valueOf(row.get("member_id"));
            failing.add(memberId);
            String expected = String.valueOf(row.get(EXPECTED));
            String actual = String.valueOf(row.get("calculated"));
            recordInconsistency(MEMBER_TOTAL_SPENT, "member",
                    memberId, expected, actual,
                    "累计消费（分）" + actual + " ≠ member.total_spent×100 " + expected
                            + "（两套真相已漂移：onOrderPaid 双写与回填必须同时生效）");
        }
        resolveStaleFailuresIfComplete(MEMBER_TOTAL_SPENT, failing, rows.size());
    }

    /**
     * P1-7 次生风险：INT 金额列逼近上限（详见 {@link #INT_MONEY_OVERFLOW} 的说明）。
     *
     * <p><b>为什么动态扫 {@code information_schema} 而不是写死清单</b>：写死清单 = fail-open
     * （新增的 INT 金额列不会被覆盖），而这条规则的全部价值就在「覆盖未来」。
     * 表名/列名来自库内元数据、且经 {@code ^[a-z0-9_]+$} 校验后才拼进 SQL，无注入面。
     *
     * <p><b>为什么一条 UNION ALL 而不是 N 条查询</b>：54 个独立 {@code SELECT MAX} 会跑 54 个
     * 往返；拼成一条后 PG 一次规划、可并行。代价是语句较长，但只读、无锁。
     *
     * <p>阈值口径：{@code MAX(ABS(col))}，负值（冲正/红冲行）也纳入 —— 溢出与符号无关。
     */
    void checkIntMoneyColumnOverflow() {
        List<Map<String, Object>> cols = jdbcTemplate.queryForList(
                "SELECT c.table_name AS t, c.column_name AS c FROM information_schema.columns c "
                        + "JOIN information_schema.tables tb ON tb.table_name = c.table_name"
                        + " AND tb.table_schema = c.table_schema "
                        + "WHERE c.table_schema = 'public' AND tb.table_type = 'BASE TABLE'"
                        + " AND c.data_type = 'integer'"
                        + " AND (c.column_name LIKE '%cents' OR c.column_name LIKE '%amount%') "
                        + "ORDER BY c.table_name, c.column_name");

        StringBuilder sql = new StringBuilder();
        for (Map<String, Object> row : cols) {
            String table = String.valueOf(row.get("t"));
            String col = String.valueOf(row.get("c"));
            // 元数据来自库内，但仍校验标识符形状 —— 拼接 SQL 时不接受任何非标识符字符
            if (!table.matches("[a-z0-9_]+") || !col.matches("[a-z0-9_]+")) {
                continue;
            }
            if (sql.length() > 0) {
                sql.append(" UNION ALL ");
            }
            sql.append("SELECT '")
                    .append(table)
                    .append('.')
                    .append(col)
                    .append("' AS col_key, COALESCE(MAX(ABS(")
                    .append(col)
                    .append(")), 0)::bigint AS mx FROM ")
                    .append(table);
        }
        if (sql.length() == 0) {
            return;
        }

        Set<String> failing = new HashSet<>();
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql.toString());
        for (Map<String, Object> row : rows) {
            String colKey = String.valueOf(row.get("col_key"));
            long max = ((Number) row.get("mx")).longValue();
            if (max < INT_MONEY_WARN_CENTS) {
                continue;
            }
            failing.add(colKey);
            recordInconsistency(INT_MONEY_OVERFLOW, colKey.split("\\.")[0], colKey,
                    "≤" + INT_MONEY_WARN_CENTS, String.valueOf(max),
                    "INT 金额列已达 " + max + " 分（" + (max / 100) + " 元），"
                            + "逼近 INT 上限 21.47 亿分 / 2147 万元。"
                            + "该列被当成累加器了？先查写入侧，再决定是否迁移为 BIGINT");
        }
        resolveStaleFailuresIfComplete(INT_MONEY_OVERFLOW, failing, failing.size());
    }

    /**
     * 券定义已发数 vs user_coupon 实际发放数。
     */
    void checkCouponIssuedConsistency() {
        String sql = "SELECT d.coupon_def_id, d.issued_count AS expected, "
                + "(SELECT COUNT(*) FROM user_coupon uc WHERE uc.coupon_def_id = d.coupon_def_id) AS actual "
                + "FROM coupon_definition d "
                + "WHERE d.issued_count <> (SELECT COUNT(*) FROM user_coupon uc WHERE uc.coupon_def_id = d.coupon_def_id) "
                + "LIMIT " + CHECK_BATCH;

        Set<String> failing = new HashSet<>();
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql);
        for (Map<String, Object> row : rows) {
            String defId = String.valueOf(row.get("coupon_def_id"));
            failing.add(defId);
            String expected = String.valueOf(row.get(EXPECTED));
            String actual = String.valueOf(row.get(ACTUAL));
            recordInconsistency("COUPON_ISSUED", "coupon_definition",
                    defId, expected, actual,
                    "券定义已发数 " + expected + " ≠ 实际发放 " + actual);
        }
        resolveStaleFailuresIfComplete("COUPON_ISSUED", failing, rows.size());
    }

    /**
     * 余额账户 vs 最近一条余额渠道流水的 balance_after（仅有 BALANCE 流水时比对）。
     */
    void checkWalletBalanceConsistency() {
        // §04#10（2026-12-06）：原 JOIN LATERAL 有两个盲区——
        // ① 「无 BALANCE 流水但余额≠0」的账户被内连接整行滤掉（充值入口全走新渠道后
        //    老账户的孤儿余额永远不巡检）；
        // ② 「BALANCE 流水存在但 user_account 无此账户」（删号残留）完全不检测。
        // ① 改 LEFT JOIN LATERAL + 空流水时按 expected<>0 判红；② 补孤儿流水判据。
        String sql = "SELECT ua.user_id, ua.balance_cents AS expected, "
                + "latest.balance_after_cents AS actual, "
                + "(latest.balance_after_cents IS NULL) AS no_flow "
                + "FROM user_account ua "
                + "LEFT JOIN LATERAL ( "
                + "  SELECT po.balance_after_cents "
                + "  FROM payment_operation po "
                + "  WHERE po.user_id = ua.user_id AND po.channel = 'BALANCE' "
                + "  AND po.status = 'COMPLETED' AND po.balance_after_cents IS NOT NULL "
                + "  ORDER BY po.created_at DESC, po.operation_id DESC "
                + "  LIMIT 1 "
                + ") latest ON true "
                + "WHERE (latest.balance_after_cents IS NULL AND ua.balance_cents <> 0) "
                + "OR ua.balance_cents <> latest.balance_after_cents "
                + "LIMIT " + CHECK_BATCH;

        // ② 孤儿流水：BALANCE COMPLETED 流水指向不存在的账户
        String orphanSql = "SELECT DISTINCT po.user_id "
                + "FROM payment_operation po "
                + "WHERE po.channel = 'BALANCE' AND po.status = 'COMPLETED' "
                + "AND NOT EXISTS (SELECT 1 FROM user_account ua WHERE ua.user_id = po.user_id) "
                + "LIMIT " + CHECK_BATCH;

        Set<String> failing = new HashSet<>();
        int foundCount = 0;
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql);
        foundCount += rows.size();
        for (Map<String, Object> row : rows) {
            String userId = String.valueOf(row.get("user_id"));
            failing.add(userId);
            boolean noFlow = Boolean.TRUE.equals(row.get("no_flow"));
            recordInconsistency(WALLET_BALANCE, "user_account",
                    userId,
                    String.valueOf(row.get(EXPECTED)),
                    String.valueOf(row.get(ACTUAL)),
                    noFlow
                            ? "账户余额 " + row.get(EXPECTED) + " ≠ 0 但无任何余额渠道流水"
                                    + "（盲区①：请人工核对充值/调账来源）"
                            : "账户余额 " + row.get(EXPECTED) + " ≠ 最近流水余额 "
                                    + row.get(ACTUAL) + "（请人工核对充值/退款/调账）");
        }
        List<Map<String, Object>> orphans = jdbcTemplate.queryForList(orphanSql);
        foundCount += orphans.size();
        for (Map<String, Object> row : orphans) {
            String userId = String.valueOf(row.get("user_id"));
            failing.add(userId);
            recordInconsistency(WALLET_BALANCE, "user_account",
                    userId, null, null,
                    "余额渠道流水存在但用户账户表无此账户（删号残留，请人工核对）");
        }
        resolveStaleFailuresIfComplete(WALLET_BALANCE, failing, foundCount);
    }

    /**
     * 资金退款场景：
     * <ul>
     *   <li>购物单：订单已退字段 vs 已完成 REFUND 流水合计</li>
     *   <li>充值单：已完成 RECHARGE_REFUND 合计不得超过原单金额；已标 REFUNDED 须有退款流水</li>
     * </ul>
     */
    void checkRefundAmountConsistency() {
        Set<String> failing = new HashSet<>();
        int foundCount = 0;

        String orderSql = "SELECT o.order_id, COALESCE(o.refunded_cents, 0) AS expected, "
                + "COALESCE(SUM(po.amount_cents), 0) AS actual "
                + "FROM cabinet_order o "
                + "LEFT JOIN payment_operation po ON po.order_id = o.order_id "
                + "AND po.operation_type = 'REFUND' AND po.status = 'COMPLETED' "
                + "WHERE o.status IN ('REFUNDED', 'PARTIAL_REFUNDED') "
                + "GROUP BY o.order_id, o.refunded_cents "
                + "HAVING COALESCE(o.refunded_cents, 0) <> COALESCE(SUM(po.amount_cents), 0) "
                + "LIMIT " + CHECK_BATCH;

        List<Map<String, Object>> orderRows = jdbcTemplate.queryForList(orderSql);
        foundCount += orderRows.size();
        for (Map<String, Object> row : orderRows) {
            String orderId = String.valueOf(row.get(ORDER_ID));
            failing.add(orderId);
            recordInconsistency(REFUND_AMOUNT, "cabinet_order",
                    orderId,
                    String.valueOf(row.get(EXPECTED)),
                    String.valueOf(row.get(ACTUAL)),
                    "订单已退字段 " + row.get(EXPECTED) + " ≠ 退款流水合计 "
                            + row.get(ACTUAL) + "（请走退款/调账）");
        }

        // 充值净额场景：退款合计不可超过原单；REFUNDED 须有退款流水
        String rechargeSql = "SELECT r.order_id, r.amount_cents AS expected, "
                + "COALESCE(rf.refunded, 0) AS actual, r.status AS recharge_status "
                + "FROM recharge_order r "
                + "LEFT JOIN LATERAL ( "
                + "  SELECT SUM(po.amount_cents) AS refunded "
                + "  FROM payment_operation po "
                + "  WHERE po.status = 'COMPLETED' AND po.operation_type = 'RECHARGE_REFUND' "
                + "  AND (po.order_id = r.order_id "
                + "    OR po.idempotency_key ILIKE '%' || r.order_id || '%') "
                + ") rf ON true "
                + "WHERE r.status IN ('PAID', 'REFUNDED') "
                + "AND (COALESCE(rf.refunded, 0) > r.amount_cents "
                + "  OR (r.status = 'REFUNDED' AND COALESCE(rf.refunded, 0) = 0)) "
                + "LIMIT " + CHECK_BATCH;

        List<Map<String, Object>> rechargeRows = jdbcTemplate.queryForList(rechargeSql);
        foundCount += rechargeRows.size();
        for (Map<String, Object> row : rechargeRows) {
            String orderId = String.valueOf(row.get(ORDER_ID));
            String key = "RCH|" + orderId;
            failing.add(key);
            int expected = toInt(row.get(EXPECTED));
            int actual = toInt(row.get(ACTUAL));
            String status = String.valueOf(row.get("recharge_status"));
            String msg = actual > expected
                    ? "充值退款合计 " + actual + " 超过原单 " + expected
                    : "充值单状态 REFUNDED 但无 RECHARGE_REFUND 流水";
            recordInconsistency(REFUND_AMOUNT, "recharge_order",
                    key,
                    String.valueOf(expected),
                    String.valueOf(actual),
                    msg + "（status=" + status + "）");
        }

        resolveStaleFailuresIfComplete(REFUND_AMOUNT, failing, foundCount);
    }

    /**
     * 订单行金额 vs 单价×数量（PAID/PENDING/PARTIAL_REFUNDED/DISPUTED）。
     */
    void checkOrderLineSumConsistency() {
        String sql = "SELECT ol.order_id || '|' || ol.sku_id AS line_key, "
                + "ol.line_amount_cents AS expected, "
                + "(ol.unit_price_cents * ol.quantity) AS actual "
                + "FROM cabinet_order_line ol "
                + "JOIN cabinet_order o ON o.order_id = ol.order_id "
                + "WHERE o.status IN ('PAID', 'PENDING', 'PARTIAL_REFUNDED', 'DISPUTED') "
                + "AND ol.line_amount_cents <> (ol.unit_price_cents * ol.quantity) "
                + "LIMIT " + CHECK_BATCH;

        Set<String> failing = new HashSet<>();
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql);
        for (Map<String, Object> row : rows) {
            String key = String.valueOf(row.get("line_key"));
            failing.add(key);
            recordInconsistency(ORDER_LINE_SUM, "cabinet_order_line",
                    key,
                    String.valueOf(row.get(EXPECTED)),
                    String.valueOf(row.get(ACTUAL)),
                    "行金额 " + row.get(EXPECTED) + " ≠ 单价×数量 " + row.get(ACTUAL));
        }
        resolveStaleFailuresIfComplete(ORDER_LINE_SUM, failing, rows.size());
    }

    /**
     * 已核销 user_coupon 与订单券字段不一致（coupon_id / discount_cents）。
     */
    void checkCouponUsedLinkConsistency() {
        String sql = "SELECT uc.order_id, "
                + "COALESCE(o.coupon_discount_cents, 0) AS order_discount, "
                + "COALESCE(uc.discount_cents, 0) AS coupon_discount, "
                + "COALESCE(CAST(o.coupon_id AS VARCHAR), '') AS order_coupon_id, "
                + "CAST(uc.coupon_id AS VARCHAR) AS user_coupon_id "
                + "FROM user_coupon uc "
                + "JOIN cabinet_order o ON o.order_id = uc.order_id "
                + "WHERE uc.status = 'USED' AND uc.order_id IS NOT NULL "
                + "AND (o.coupon_id IS DISTINCT FROM uc.coupon_id "
                + "OR COALESCE(o.coupon_discount_cents, 0) <> COALESCE(uc.discount_cents, 0)) "
                + "LIMIT " + CHECK_BATCH;

        Set<String> failing = new HashSet<>();
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql);
        for (Map<String, Object> row : rows) {
            String orderId = String.valueOf(row.get(ORDER_ID));
            failing.add(orderId);
            recordInconsistency(COUPON_USED_LINK, "user_coupon",
                    orderId,
                    String.valueOf(row.get("order_discount")),
                    String.valueOf(row.get(COUPON_DISCOUNT)),
                    "订单券抵扣 " + row.get("order_discount") + " / 券ID "
                            + row.get("order_coupon_id") + " ≠ 核销券 "
                            + row.get(COUPON_DISCOUNT) + " / ID " + row.get("user_coupon_id"));
        }
        resolveStaleFailuresIfComplete(COUPON_USED_LINK, failing, rows.size());
    }

    /** 券定义已发数超过 max_issue_count（配额&gt;0 时）。 */
    void checkCouponOverQuotaConsistency() {
        String sql = "SELECT d.coupon_def_id, d.max_issue_count AS expected, d.issued_count AS actual "
                + "FROM coupon_definition d "
                + "WHERE COALESCE(d.max_issue_count, 0) > 0 "
                + "AND COALESCE(d.issued_count, 0) > d.max_issue_count "
                + "LIMIT " + CHECK_BATCH;

        Set<String> failing = new HashSet<>();
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql);
        for (Map<String, Object> row : rows) {
            String defId = String.valueOf(row.get("coupon_def_id"));
            failing.add(defId);
            recordInconsistency(COUPON_OVER_QUOTA, "coupon_definition",
                    defId,
                    String.valueOf(row.get(EXPECTED)),
                    String.valueOf(row.get(ACTUAL)),
                    "已发数 " + row.get(ACTUAL) + " 超过发放上限 " + row.get(EXPECTED));
        }
        resolveStaleFailuresIfComplete(COUPON_OVER_QUOTA, failing, rows.size());
    }

    /**
     * 「总余额 = Σ资金流水」全史公式（同名的 {@code *_WALLET} 只比最近一条快照，账本历史写错时两处同错=全绿）。
     *
     * <p>🔴 口径修正（2026-10-10）：旧判据是 {@code (balance - frozen) == Σ全部流水}，
     * 但写侧 {@code consumeFrozenSplit}（提现打款）把 balance 与 frozen <b>同减毛额</b>
     * （⇒ 可用余额 balance-frozen 不变），流水却记 {@code WITHDRAW_PAID -净额} +
     * {@code WITHDRAW_FEE -手续费}（合计 -毛额）；而 {@code WITHDRAW_FREEZE}（-毛额）/
     * {@code WITHDRAW_RELEASE}（+毛额）是冻结维度的备忘行、<b>不动总余额</b>。
     * ⇒ 每完成一笔提现，旧判据就永久差一个毛额（恒假阳性），与写侧记账口径不一致。
     *
     * <p>正确不变量：剔除冻结/解冻备忘行后，{@code Σ资金流水 == 总余额（balance_cents）}。
     * 逐态校验：提现打款后 balance 减毛额、剔除后流水亦为 -毛额（绿）；提现冻结中 balance 不变、
     * 剔除后流水为 0（绿）；提现取消 release 回退、剔除后流水仍为 0（绿）。
     */
    void checkWalletLedgerSumConsistency(String domain) {
        String checkType = domain + WALLET_LEDGER_SUM_TYPE_SUFFIX;
        String sum = "COALESCE(SUM(CASE WHEN l.entry_type NOT IN (" + LEDGER_MEMO_ENTRY_TYPES + ") "
                + "THEN l.amount_cents ELSE 0 END), 0)";
        String sql = "SELECT a.owner_id AS owner_id, a.balance_cents AS expected, " + sum + " AS actual "
                + "FROM wallet_account a "
                + "LEFT JOIN wallet_ledger l ON l.domain = a.domain AND l.owner_id = a.owner_id "
                + "WHERE a.domain = '" + domain + "' "
                + "GROUP BY a.owner_id, a.balance_cents "
                + "HAVING a.balance_cents <> " + sum + " "
                + "LIMIT " + CHECK_BATCH;

        Set<String> failing = new HashSet<>();
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql);
        for (Map<String, Object> row : rows) {
            String ownerId = String.valueOf(row.get("owner_id"));
            failing.add(ownerId);
            recordInconsistency(checkType, "wallet_account",
                    ownerId,
                    String.valueOf(row.get(EXPECTED)),
                    String.valueOf(row.get(ACTUAL)),
                    walletLabel(domain) + "钱包余额 " + row.get(EXPECTED) + " ≠ 资金流水合计 " + row.get(ACTUAL));
        }
        resolveStaleFailuresIfComplete(checkType, failing, rows.size());
    }

    /** 「账户余额 = 最近一条流水 {@code balance_after}」快照判据，三域同表按 {@code domain} 泛化。 */
    void checkWalletLatestBalanceConsistency(String domain) {
        String checkType = domain + WALLET_BALANCE_TYPE_SUFFIX;
        String sql = "SELECT a.owner_id AS owner_id, a.balance_cents AS expected, "
                + "latest.balance_after AS actual "
                + "FROM wallet_account a "
                + "JOIN LATERAL ( "
                + "  SELECT l.balance_after "
                + "  FROM wallet_ledger l "
                + "  WHERE l.domain = a.domain AND l.owner_id = a.owner_id "
                + "  ORDER BY l.created_at DESC, l.ledger_id DESC "
                + "  LIMIT 1 "
                + ") latest ON true "
                + "WHERE a.domain = '" + domain + "' AND a.balance_cents IS DISTINCT FROM latest.balance_after "
                + "LIMIT " + CHECK_BATCH;

        Set<String> failing = new HashSet<>();
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql);
        for (Map<String, Object> row : rows) {
            String ownerId = String.valueOf(row.get("owner_id"));
            failing.add(ownerId);
            recordInconsistency(checkType, "wallet_account",
                    ownerId,
                    String.valueOf(row.get(EXPECTED)),
                    String.valueOf(row.get(ACTUAL)),
                    walletLabel(domain) + "钱包 " + row.get(EXPECTED) + " ≠ 最近流水余额 " + row.get(ACTUAL));
        }
        resolveStaleFailuresIfComplete(checkType, failing, rows.size());
    }

    /**
     * 流水链连续性：{@code balance_after = 上一行 balance_after + 本期变动}（冻结/解冻备忘行的变动计 0）。
     *
     * <p>补的是「最近一条」与「Σ 全部」两条判据<b>同时失明</b>的盲区：中间行被改写而首尾恰好抵消时，
     * 上面两条都静默（不变量从 2026-10-18 隔离栈 44 行真实提现流水导出：非备忘行 {@code ba = prev_ba + amount}
     * 逐行成立，{@code WITHDRAW_FREEZE/RELEASE} 的 {@code balance_after} 等于上一行）。
     *
     * <p>每个 owner <b>首行不参与</b>比较：V388 从六张旧表搬运的历史首行不保证期初为 0，
     * 比了就是新的恒假阳性源。
     *
     * <p>🔴 与两条 {@code domain} 参数化的检查不同，本检查<b>单次扫全部 domain</b>：{@code checkType}
     * 三域共用，按域拆成三次跑会让每次的「本轮未再检出 ⇒ 自动 FIXED」把另两域的真 FAIL 误关。
     */
    /**
     * 钱包流水链连续性：每行 {@code balance_after} 必须等于「上一行 balance_after + 本行对余额的影响」，
     * 冻结/解冻备忘行影响计 0。补的是「Σ 剔除口径」和「最近快照口径」都看不见的<b>中间行被改写</b>。
     *
     * <p>🔴 每域<b>首行跳过</b>（{@code prev_balance IS NOT NULL}）：V388 从六张旧表搬运的历史首行
     * 不保证期初余额为 0，比首行就是造假阳性。
     *
     * <p>🔴 本判据<b>一次扫三域</b>而非按 domain 循环：checkType 三域共用一条，若按域分三次跑，
     * 每轮的「本轮未检出 ⇒ 自动 FIXED」会把其它两域的在案 FAIL 误关。
     */
    void checkWalletLedgerChainConsistency() {
        String sql = "SELECT domain, owner_id, ledger_id, prev_balance, effect_cents, balance_after FROM ("
                + "  SELECT l.domain, l.owner_id, l.ledger_id, l.balance_after, "
                + "    LAG(l.balance_after) OVER (PARTITION BY l.domain, l.owner_id "
                + "      ORDER BY l.created_at, l.ledger_id) AS prev_balance, "
                + "    CASE WHEN l.entry_type IN (" + LEDGER_MEMO_ENTRY_TYPES + ") "
                + "      THEN 0 ELSE l.amount_cents END AS effect_cents "
                + "  FROM wallet_ledger l"
                + ") t "
                + "WHERE prev_balance IS NOT NULL AND balance_after <> prev_balance + effect_cents "
                + "ORDER BY domain, owner_id, ledger_id "
                + "LIMIT " + CHECK_BATCH;

        Set<String> failing = new HashSet<>();
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql);
        for (Map<String, Object> row : rows) {
            String domain = String.valueOf(row.get("domain"));
            String ownerId = String.valueOf(row.get("owner_id"));
            String ledgerId = String.valueOf(row.get("ledger_id"));
            String key = domain + "|" + ledgerId;
            failing.add(key);
            long prev = ((Number) row.get("prev_balance")).longValue();
            long effect = ((Number) row.get("effect_cents")).longValue();
            recordInconsistency(WALLET_LEDGER_CHAIN, "wallet_ledger",
                    key,
                    String.valueOf(prev + effect),
                    String.valueOf(row.get("balance_after")),
                    walletLabel(domain) + "钱包流水断链 owner=" + ownerId + " 行 " + ledgerId
                            + "：balance_after 应为 上一行 " + prev + " + 本期 " + effect
                            + "，实际 " + row.get("balance_after"));
        }
        resolveStaleFailuresIfComplete(WALLET_LEDGER_CHAIN, failing, rows.size());
    }

    private static String walletLabel(String domain) {
        return WALLET_DOMAIN_LABELS.getOrDefault(domain, domain);
    }

    /** 分账行金额闭合：platform + merchant = gross（排除 VOIDED）。 */
    void checkRevenueSplitSumConsistency() {
        String sql = "SELECT s.split_id, s.order_id, s.gross_cents AS expected, "
                + "COALESCE(s.platform_cents, 0) + COALESCE(s.merchant_cents, 0) AS actual "
                + "FROM order_revenue_split s "
                + "WHERE UPPER(COALESCE(s.status, '')) <> 'VOIDED' "
                + "AND COALESCE(s.gross_cents, 0) <> COALESCE(s.platform_cents, 0) "
                + "+ COALESCE(s.merchant_cents, 0) "
                + "LIMIT " + CHECK_BATCH;

        Set<String> failing = new HashSet<>();
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql);
        for (Map<String, Object> row : rows) {
            String key = row.get("order_id") + "|" + row.get("split_id");
            failing.add(key);
            recordInconsistency(REVENUE_SPLIT_SUM, "order_revenue_split",
                    key,
                    String.valueOf(row.get(EXPECTED)),
                    String.valueOf(row.get(ACTUAL)),
                    "分账毛额 " + row.get(EXPECTED) + " ≠ 平台+商户 " + row.get(ACTUAL));
        }
        resolveStaleFailuresIfComplete(REVENUE_SPLIT_SUM, failing, rows.size());
    }

    /**
     * 已付/部分退订单缺少有效分账记录。
     * <p><b>为什么排除 0 元订单。</b>{@code RevenueSplitService#recordSplit} 对
     * {@code totalAmountCents <= 0} 是<b>有意跳过</b>记账的（零毛额无可分账金额，全额券抵扣即属此类），
     * 所以「0 元已付订单没有分账记录」是正常业务态而非不一致。此前巡检未排除该口径，
     * 导致此类订单被每轮巡检判为 FAIL 且永远无法消解（假阳性会淹没真正的不一致）。</p>
     */
    void checkRevenueSplitMissingConsistency() {
        String sql = "SELECT o.order_id, o.total_amount_cents AS expected, 0 AS actual "
                + "FROM cabinet_order o "
                + "WHERE o.status IN ('PAID', 'PARTIAL_REFUNDED') "
                + "AND o." + TOTAL_AMOUNT_CENTS + " > 0 "
                + "AND NOT EXISTS ( "
                + "  SELECT 1 FROM order_revenue_split s "
                + "  WHERE s.order_id = o.order_id "
                + "  AND UPPER(COALESCE(s.status, '')) <> 'VOIDED') "
                + "LIMIT " + CHECK_BATCH;

        Set<String> failing = new HashSet<>();
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql);
        for (Map<String, Object> row : rows) {
            String orderId = String.valueOf(row.get(ORDER_ID));
            failing.add(orderId);
            recordInconsistency(REVENUE_SPLIT_MISSING, "cabinet_order",
                    orderId,
                    String.valueOf(row.get(EXPECTED)),
                    "0",
                    "已付订单缺少有效分账记录");
        }
        resolveStaleFailuresIfComplete(REVENUE_SPLIT_MISSING, failing, rows.size());
    }

    /**
     * MA-270：已退款订单的分账毛额必须按<b>净额</b>回算。
     *
     * <p>缺陷形态：退款只改 {@code cabinet_order.refunded_cents}，分账行不会自己跟着变。
     * dev 库实锤一笔（订单 total=879 / paid=586 / refunded=293，{@code order_revenue_split.gross_cents=586}）
     * —— 净额应是 293，多记 293 分。这笔钱在佣金、GMV、月度结算三处都被算多了。
     *
     * <p>净额口径与发佣/冲正/分账同源：{@link CommissionBaseCalc#netCents}
     * = max(0, (paid>0 ? paid : total) − refunded)。SQL 必须照着这个式子写，
     * 不能自己另立一个「total − refunded」（会把冻结毛额换成订单头，同一笔退款扣两遍）。
     *
     * <p><b>为什么把台账里的「PAID + refunded&gt;0」并进这一条而不是单列：</b>
     * {@code OrderPaymentService#refundOrder} 全路径不改订单状态（只有
     * {@code SettlementPartialRefundService} / {@code DisputeService} 会显式置
     * {@code PARTIAL_REFUNDED}），所以「状态仍是 PAID 但退过款」是<b>常态</b>而非异常；
     * 单列会全库假阳性、并且修完也永远消不掉。真正可判定的是「退过款、分账毛额却没按净额回算」
     * —— 这条修完即消解。状态机不迁移另登记（MA-300）。
     */
    void checkRevenueSplitRefundStaleConsistency() {
        String netExpr = "GREATEST(0, (CASE WHEN o.paid_amount_cents > 0 THEN o.paid_amount_cents"
                + " ELSE o.total_amount_cents END) - GREATEST(0, COALESCE(o.refunded_cents, 0)))";
        String sql = "SELECT o.order_id, s.split_id, " + netExpr + " AS expected, "
                + "COALESCE(s.gross_cents, 0) AS actual "
                + "FROM cabinet_order o "
                + "JOIN order_revenue_split s ON s.order_id = o.order_id "
                + "WHERE o.status IN ('PAID', 'COMPLETED', 'PARTIAL_REFUNDED', 'REFUNDED') "
                + "AND COALESCE(o.refunded_cents, 0) > 0 "
                + "AND UPPER(COALESCE(s.status, '')) <> 'VOIDED' "
                + "AND COALESCE(s.gross_cents, 0) <> " + netExpr + " "
                + "LIMIT " + CHECK_BATCH;

        Set<String> failing = new HashSet<>();
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql);
        for (Map<String, Object> row : rows) {
            String key = row.get(ORDER_ID) + "|" + row.get("split_id");
            failing.add(key);
            recordInconsistency(REVENUE_SPLIT_REFUND_STALE, "order_revenue_split",
                    key,
                    String.valueOf(row.get(EXPECTED)),
                    String.valueOf(row.get(ACTUAL)),
                    "已退款订单分账毛额未按净额回算：应为 " + row.get(EXPECTED)
                            + "（冻结毛额−已退），实际 " + row.get(ACTUAL));
        }
        resolveStaleFailuresIfComplete(REVENUE_SPLIT_REFUND_STALE, failing, rows.size());
    }

    /**
     * B3（V485）：refund_flow 逐笔合计 vs 订单 refunded_cents 聚合——两侧必须一致。
     * <p>不等只可能是「埋点漏记 / 双记 / 手工改账」：流水是明细账（月账单分日键），
     * 订单 refunded_cents 是资金真值（MA-284 判据、MA-270 巡检都读它）。差异不自动修
     * （方向未知：可能是流水少记也可能是 refunded_cents 被绕过推进），人工按 refund_flow
     * 逐笔核对。</p>
     */
    void checkRefundFlowVsOrderConsistency() {
        String sql = "SELECT o.order_id, COALESCE(o.refunded_cents, 0) AS expected, "
                + "COALESCE(f.flow_sum, 0) AS actual "
                + "FROM cabinet_order o "
                + "LEFT JOIN (SELECT order_id, SUM(amount_cents) AS flow_sum "
                + "           FROM refund_flow GROUP BY order_id) f ON f.order_id = o.order_id "
                + "WHERE COALESCE(o.refunded_cents, 0) <> COALESCE(f.flow_sum, 0) "
                + "AND (COALESCE(o.refunded_cents, 0) > 0 OR COALESCE(f.flow_sum, 0) > 0) "
                // 与 V485 回填/月账单同口径：FAILED 单不回填、不计入账单，巡检也排除，
                // 否则「FAILED + refunded>0」会永久报假不一致。
                + "AND COALESCE(o.status, '') <> 'FAILED' "
                + "LIMIT " + CHECK_BATCH;
        Set<String> failing = new HashSet<>();
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql);
        for (Map<String, Object> row : rows) {
            String key = String.valueOf(row.get(ORDER_ID));
            failing.add(key);
            recordInconsistency(REFUND_FLOW_VS_ORDER_MISMATCH, "refund_flow",
                    key,
                    String.valueOf(row.get(EXPECTED)),
                    String.valueOf(row.get(ACTUAL)),
                    "退款流水合计与订单 refunded_cents 不一致：订单聚合 "
                            + row.get(EXPECTED) + "，流水合计 " + row.get(ACTUAL)
                            + "（埋点漏记/双记/手工改账，人工逐笔核对 refund_flow）");
        }
        resolveStaleFailuresIfComplete(REFUND_FLOW_VS_ORDER_MISMATCH, failing, rows.size());
    }

    /** 仓存数量为负（明显账实异常）。 */
    void checkWarehouseNegativeConsistency() {
        String sql = "SELECT i.warehouse_id, i.sku_id, COALESCE(i.batch_no, '') AS batch_no, "
                + "0 AS expected, i.quantity AS actual "
                + "FROM warehouse_inventory i "
                + "WHERE i.quantity < 0 "
                + "LIMIT " + CHECK_BATCH;

        Set<String> failing = new HashSet<>();
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql);
        for (Map<String, Object> row : rows) {
            String key = row.get("warehouse_id") + "|" + row.get("sku_id") + "|" + row.get("batch_no");
            failing.add(key);
            recordInconsistency(WAREHOUSE_NEGATIVE, "warehouse_inventory",
                    key,
                    "0",
                    String.valueOf(row.get(ACTUAL)),
                    "仓存数量为负 " + row.get(ACTUAL));
        }
        resolveStaleFailuresIfComplete(WAREHOUSE_NEGATIVE, failing, rows.size());
    }

    /**
     * 仓账余额公式（借鉴旧弹簧柜月台账「期初 + Σ流水 = 应有」口径，见
     * docs/SYSTEM_COMPARISON_EASYGO_VS_AICABINET_2026-10-01.md §5）：有流水的
     * （仓库×SKU×批次）组，warehouse_inventory 余额必须等于 warehouse_movement.delta_qty
     * 合计。无流水的组不检（期初缺口属于播种/修复问题，demo 播种已补记期初流水）。
     */
    void checkWarehouseLedgerConsistency() {
        String sql = "SELECT g.warehouse_id, g.sku_id, g.batch_no, g.movement_sum, "
                + "COALESCE(i.quantity, 0) AS balance FROM ( "
                + "SELECT warehouse_id, sku_id, COALESCE(batch_no, '') AS batch_no, "
                + "SUM(delta_qty) AS movement_sum FROM warehouse_movement "
                + "GROUP BY warehouse_id, sku_id, COALESCE(batch_no, '') ) g "
                + "LEFT JOIN warehouse_inventory i ON i.warehouse_id = g.warehouse_id "
                + "AND i.sku_id = g.sku_id AND COALESCE(i.batch_no, '') = g.batch_no "
                + "WHERE COALESCE(i.quantity, 0) <> g.movement_sum "
                + "LIMIT " + CHECK_BATCH;

        Set<String> failing = new HashSet<>();
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql);
        for (Map<String, Object> row : rows) {
            String key = row.get("warehouse_id") + "|" + row.get("sku_id") + "|" + row.get("batch_no");
            failing.add(key);
            String movementSum = String.valueOf(row.get("movement_sum"));
            String balance = String.valueOf(row.get("balance"));
            recordInconsistency(WAREHOUSE_LEDGER, "warehouse_inventory",
                    key, movementSum, balance,
                    "仓账余额 " + balance + " ≠ 流水合计 " + movementSum + "（期初缺口或漏记账）");
        }
        resolveStaleFailuresIfComplete(WAREHOUSE_LEDGER, failing, rows.size());
    }

    void checkWarehouseReservationConsistency() {
        String sql = "SELECT i.warehouse_id, i.sku_id, COALESCE(i.batch_no, '') AS batch_no, "
                + "i.quantity AS actual, COALESCE(SUM(l.quantity), 0) AS expected FROM warehouse_inventory i "
                + "LEFT JOIN warehouse_outbound o ON o.warehouse_id = i.warehouse_id "
                + "AND o.status IN ('DRAFT', 'PICKED') "
                + "LEFT JOIN warehouse_outbound_line l ON l.outbound_id = o.outbound_id "
                + "AND l.sku_id = i.sku_id AND l.batch_no = i.batch_no AND l.handover_status <> 'CANCELLED' "
                + "GROUP BY i.warehouse_id, i.sku_id, i.batch_no, i.quantity "
                + "HAVING COALESCE(SUM(l.quantity), 0) > i.quantity LIMIT " + CHECK_BATCH;
        Set<String> failing = new HashSet<>();
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql);
        for (Map<String, Object> row : rows) {
            String key = row.get("warehouse_id") + "|" + row.get("sku_id") + "|" + row.get("batch_no");
            failing.add(key);
            recordInconsistency(WAREHOUSE_RESERVED, "warehouse_inventory", key,
                    String.valueOf(row.get("actual")), String.valueOf(row.get(EXPECTED)),
                    "出库预留 " + row.get(EXPECTED) + " 超过仓存 " + row.get(ACTUAL));
        }
        resolveStaleFailuresIfComplete(WAREHOUSE_RESERVED, failing, rows.size());
    }

    /**
     * P1-3：仓配交接两账一致性——warehouse_in_transit（在途层）与
     * warehouse_outbound_line.handover_status（交接层）必须同向：
     * A. 在途有未签收行，但出库行侧已无任何未完成交接状态 ⇒ 签收漏了 in_transit；
     * B. 出库行还挂在 IN_TRANSIT，但在途层已无未签收行 ⇒ 签收漏了 handover。
     *
     * <p>CB-074：{@code PARTIAL} 从 B 里摘出去。它现在是「领而未上」的**合法终态**
     * （差额已写进 {@code remainder_qty}，在途必须结掉——货确实出了仓，只是没进柜），
     * 继续当异常只会让巡检天天误报，把真漏签埋进噪声里。
     */
    void checkOutboundHandoverConsistency() {
        String sql = "SELECT 'ORPHAN_TRANSIT' AS kind, t.outbound_id, t.device_id "
                + "FROM (SELECT DISTINCT outbound_id, device_id FROM warehouse_in_transit "
                + "  WHERE status = 'IN_TRANSIT') t "
                + "WHERE NOT EXISTS (SELECT 1 FROM warehouse_outbound_line l "
                + "  WHERE l.outbound_id = t.outbound_id AND l.device_id = t.device_id "
                + "  AND l.handover_status IN ('PENDING','READY','IN_TRANSIT','PARTIAL')) "
                + "UNION ALL "
                + "SELECT 'STUCK_HANDOVER' AS kind, l.outbound_id, l.device_id "
                + "FROM warehouse_outbound_line l "
                + "WHERE l.handover_status = 'IN_TRANSIT' "
                + "AND l.device_id IS NOT NULL AND l.device_id <> '' "
                + "AND NOT EXISTS (SELECT 1 FROM warehouse_in_transit t "
                + "  WHERE t.outbound_id = l.outbound_id AND t.device_id = l.device_id "
                + "  AND t.status = 'IN_TRANSIT') "
                + "UNION ALL "
                + "SELECT 'CANCELLED_HAS_RECEIVED' AS kind, o.outbound_id, l.device_id "
                + "FROM warehouse_outbound o JOIN warehouse_outbound_line l ON l.outbound_id = o.outbound_id "
                + "WHERE o.status = 'CANCELLED' AND l.handover_status IN ('RECEIVED', 'PARTIAL') "
                + "LIMIT " + CHECK_BATCH;

        Set<String> failing = new HashSet<>();
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql);
        for (Map<String, Object> row : rows) {
            String key = row.get("outbound_id") + "|" + row.get("device_id");
            failing.add(key);
            String kind = String.valueOf(row.get("kind"));
            recordInconsistency(OUTBOUND_HANDOVER, "warehouse_outbound_line",
                    key, kind, "MISMATCH",
                    "ORPHAN_TRANSIT".equals(kind)
                            ? "领货未结层仍有未结行，但出库行已全部上柜结清（漏结 in_transit 或重复收口）"
                            : "CANCELLED_HAS_RECEIVED".equals(kind)
                                    ? "出库单头已作废，但仍含已签收/部分签收行（整单取消状态错误）"
                                    : "出库行仍是「已领未上柜」，但领货未结层已无未结行（漏调 markDeviceHandoverReceived）");
        }
        resolveStaleFailuresIfComplete(OUTBOUND_HANDOVER, failing, rows.size());
    }

    /**
     * 平台资金池恒等式（审计 §10#72）：{@code balance_cents = Σ platform_fund_flow.amount_cents}。
     *
     * <p>为什么只巡检不自动修：差额方向未知（漏记流水 / 绕过 flow 直改余额 / 重复登记），
     * 自动「按流水对齐」= 猜测资金方向。余额为负额外单列——{@code gatePayout} 会把它算成
     * 「可用为负」而静默跳过全部打款，只会在备付告警里表现为「缺口很大」，看不出是台账坏了。</p>
     *
     * <p>口径说明：{@code platform_fund_flow} 没有冻结类流水（FREEZE/RELEASE 在
     * {@code wallet_ledger}），所以 Σflow 可直接与 balance 比，不需剔除任何类型。</p>
     */
    void checkPlatformFundIdentityConsistency() {
        String sql = "SELECT a.account_id, a.channel, a.balance_cents, "
                + "COALESCE(SUM(f.amount_cents), 0) AS flow_sum, "
                + "CASE WHEN a.balance_cents < 0 THEN 'NEGATIVE_BALANCE' ELSE 'BALANCE_NE_FLOW_SUM' END AS kind "
                + "FROM platform_fund_account a "
                + "LEFT JOIN platform_fund_flow f ON f.account_id = a.account_id "
                + "GROUP BY a.account_id, a.channel, a.balance_cents "
                + "HAVING a.balance_cents < 0 OR a.balance_cents <> COALESCE(SUM(f.amount_cents), 0) "
                + "LIMIT " + CHECK_BATCH;

        Set<String> failing = new HashSet<>();
        List<Map<String, Object>> rows = requireJdbc().queryForList(sql);
        for (Map<String, Object> row : rows) {
            String accountId = String.valueOf(row.get("account_id"));
            failing.add(accountId);
            String kind = String.valueOf(row.get("kind"));
            recordInconsistency(PLATFORM_FUND_IDENTITY, "platform_fund_account",
                    accountId,
                    "flowSum=" + row.get("flow_sum"), "balance=" + row.get("balance_cents"),
                    "NEGATIVE_BALANCE".equals(kind)
                            ? "平台资金池账户余额为负（渠道 " + row.get("channel") + "）：会把备付校验算成可用为负、静默跳过全部打款"
                            : "平台资金池恒等式不平（渠道 " + row.get("channel")
                                    + "）：balance ≠ Σflow，需人工按流水核对补录");
        }
        resolveStaleFailuresIfComplete(PLATFORM_FUND_IDENTITY, failing, rows.size());
    }

    /**
     * 柜机账余额公式：按（设备×SKU×批次）聚合 device_sku_lot 余额，必须等于
     * inventory_movement.delta_qty 合计。批次可能拆多个货道 lot 行，故按批次组聚合。
     *
     * <p>🔴 只校验**有入库流水**的批次（2026-11-10）：迁移期初批次（如 LEGACY-OPENING）
     * 建 lot 时没有写入库流水，账本式「余额 = 流水合计」对它结构性不成立，会永久假阳性
     * （实测雪碧 LEGACY-OPENING 恒 FAIL）。无入库来源的批次不在本巡检范围——其漂移
     * 由 INVENTORY_MISMATCH（聚合 vs 批次）兜底。代价：这类批次内部的流水漂移不被本检查发现。</p>
     */
    void checkDeviceLedgerConsistency() {
        String sql = "SELECT g.device_id, g.sku_id, g.batch_no, g.movement_sum, "
                + "COALESCE(l.lot_qty, 0) AS balance FROM ( "
                + "SELECT device_id, sku_id, COALESCE(batch_no, '') AS batch_no, "
                + "SUM(delta_qty) AS movement_sum, "
                + "MAX(CASE WHEN delta_qty > 0 THEN 1 ELSE 0 END) AS has_inbound "
                + "FROM inventory_movement "
                + "GROUP BY device_id, sku_id, COALESCE(batch_no, '') ) g "
                + "LEFT JOIN ( "
                + "SELECT device_id, sku_id, COALESCE(batch_no, '') AS batch_no, "
                + "SUM(quantity) AS lot_qty FROM device_sku_lot "
                + "GROUP BY device_id, sku_id, COALESCE(batch_no, '') ) l "
                + "ON l.device_id = g.device_id AND l.sku_id = g.sku_id AND l.batch_no = g.batch_no "
                + "WHERE g.has_inbound = 1 AND COALESCE(l.lot_qty, 0) <> g.movement_sum "
                + "LIMIT " + CHECK_BATCH;

        Set<String> failing = new HashSet<>();
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql);
        for (Map<String, Object> row : rows) {
            String key = row.get("device_id") + "|" + row.get("sku_id") + "|" + row.get("batch_no");
            failing.add(key);
            String movementSum = String.valueOf(row.get("movement_sum"));
            String balance = String.valueOf(row.get("balance"));
            recordInconsistency(DEVICE_LEDGER, "device_sku_lot",
                    key, movementSum, balance,
                    "批次余额 " + balance + " ≠ 流水合计 " + movementSum + "（漏记账或直接改库）");
        }
        resolveStaleFailuresIfComplete(DEVICE_LEDGER, failing, rows.size());
    }

    /**
     * 关联投影漂移：已付缺扣库标记/SALE、退款缺库存审计、争议终态关联、订单 merchant_id 与柜机归属不一致。
     * 全部记入 CROSS_LINK，仅人工处理。
     */
    void checkCrossLinkConsistency() {
        Set<String> failing = new HashSet<>();
        failing.addAll(checkCrossLinkMissingSale());
        failing.addAll(checkCrossLinkRefundInventory());
        failing.addAll(checkCrossLinkDispute());
        failing.addAll(checkCrossLinkOrderMerchant());
        resolveStaleFailuresIfComplete(CROSS_LINK, failing, failing.size());
    }

    /** A：已付有货但未扣库（inventory_deducted=false），或柜机有批次账本却无 SALE 流水。 */
    private Set<String> checkCrossLinkMissingSale() {
        String sql = "SELECT o.order_id, "
                + "CASE WHEN o.inventory_deducted = FALSE THEN 'INVENTORY_FLAG' ELSE 'MISSING_SALE' END AS reason "
                + "FROM cabinet_order o "
                + "WHERE o.status IN ('PAID', 'PARTIAL_REFUNDED') "
                + "AND EXISTS (SELECT 1 FROM cabinet_order_line ol "
                + "  WHERE ol.order_id = o.order_id AND ol.quantity > 0) "
                + "AND ("
                + "  o.inventory_deducted = FALSE "
                + "  OR ("
                + "    EXISTS (SELECT 1 FROM device_sku_lot l WHERE l.device_id = o.device_id) "
                // MA-015（2026-10-31）：只有「从批次里扣减」的销售才可能产生 SALE 流水。历史订单下单时
                // 可能还没有批次账本（行 batch_no 为空、走无批次扣减），设备后来才建批次 ⇒ 这类订单
                // 不该被永久判红。要求订单行本身带批次再检查流水。
                + "    AND EXISTS (SELECT 1 FROM cabinet_order_line bl "
                + "      WHERE bl.order_id = o.order_id AND COALESCE(bl.batch_no,'') <> '') "
                + "    AND NOT EXISTS ("
                + "      SELECT 1 FROM inventory_movement m "
                + "      WHERE m.movement_type = 'SALE' AND m.ref_type = 'ORDER' AND m.ref_id = o.order_id"
                + "    )"
                + "  )"
                + ") "
                + "LIMIT " + CHECK_BATCH;
        Set<String> keys = new HashSet<>();
        for (Map<String, Object> row : jdbcTemplate.queryForList(sql)) {
            String orderId = String.valueOf(row.get(ORDER_ID));
            String key = "SALE|" + orderId;
            keys.add(key);
            String reason = String.valueOf(row.get("reason"));
            String msg = "INVENTORY_FLAG".equals(reason)
                    ? "已付有货但 inventory_deducted=false"
                    : "已付有货且柜机有批次账本，但缺少 SALE+ORDER 库存流水";
            recordInconsistency(CROSS_LINK, "cabinet_order", key, "SALE_OK", reason, msg);
        }
        return keys;
    }

    /**
     * B：存在已完成购物退款，但无 REFUND / REFUND_KEPT 库存审计。
     *
     * <p>🔴 必须限定 {@code inventory_deducted = TRUE}：退款判据的隐含前提是「这笔订单当初扣过库存」，
     * 缺货取消/未扣库的订单退款<b>本就不该</b>有 REFUND/REFUND_KEPT 流水 ⇒ 缺守卫时每条都是恒假阳性
     * （2026-10-18 隔离栈实测 2 条，与钱包统一无关，是判据原有缺陷）。
     */
    private Set<String> checkCrossLinkRefundInventory() {
        String sql = "SELECT DISTINCT po.order_id "
                + "FROM payment_operation po "
                + "JOIN cabinet_order o ON o.order_id = po.order_id "
                + "WHERE po.operation_type = 'REFUND' AND po.status = 'COMPLETED' "
                + "AND o.status IN ('REFUNDED', 'PARTIAL_REFUNDED', 'PAID') "
                + "AND o.inventory_deducted = TRUE "
                + "AND NOT EXISTS ("
                + "  SELECT 1 FROM inventory_movement m "
                + "  WHERE m.movement_type IN ('REFUND', 'REFUND_KEPT') "
                + "  AND (m.ref_id = po.order_id OR m.ref_id LIKE po.order_id || ':%')"
                + ") "
                + "LIMIT " + CHECK_BATCH;
        Set<String> keys = new HashSet<>();
        for (Map<String, Object> row : jdbcTemplate.queryForList(sql)) {
            String orderId = String.valueOf(row.get(ORDER_ID));
            String key = "RFINV|" + orderId;
            keys.add(key);
            recordInconsistency(CROSS_LINK, "inventory_movement", key,
                    "REFUND_OR_KEPT", "MISSING",
                    "购物退款已完成，但缺少 REFUND/REFUND_KEPT 库存审计流水");
        }
        return keys;
    }

    /**
     * C：争议结案缺订单，或仍 OPEN 但订单已 PAID 终态。
     *
     * <p>MA-016（2026-11-16 按推荐修）：识别超时争议（category=RECOGNITION）本就可能没有订单——
     * 设备识别超时未回传、本次不扣款，结案后 LEFT JOIN 不到 order 是合法无购买形态，不是链接缺失。
     * 该分支只对非 RECOGNITION 类结案缺单报；OPEN 且订单已 PAID 的分支不受影响。</p>
     */
    private Set<String> checkCrossLinkDispute() {
        String sql = "SELECT d.ticket_id, d.status AS ticket_status, s.order_id, o.status AS order_status "
                + "FROM dispute_ticket d "
                + "LEFT JOIN shopping_session s ON s.session_id = d.session_id "
                + "LEFT JOIN cabinet_order o ON o.order_id = s.order_id "
                + "WHERE ("
                + "  (UPPER(COALESCE(d.status,'')) IN ('RESOLVED','CLOSED') "
                + "    AND UPPER(COALESCE(d.category,'')) <> 'RECOGNITION' "
                + "    AND (s.order_id IS NULL OR s.order_id = '' OR o.order_id IS NULL)) "
                + "  OR (UPPER(COALESCE(d.status,'')) = 'OPEN' "
                + "    AND UPPER(COALESCE(o.status,'')) = 'PAID')"
                + ") "
                + "LIMIT " + CHECK_BATCH;
        Set<String> keys = new HashSet<>();
        for (Map<String, Object> row : jdbcTemplate.queryForList(sql)) {
            String ticketId = String.valueOf(row.get("ticket_id"));
            String key = "DSP|" + ticketId;
            keys.add(key);
            String ticketStatus = String.valueOf(row.get("ticket_status"));
            String orderStatus = row.get("order_status") == null ? "null" : String.valueOf(row.get("order_status"));
            String msg = "OPEN".equalsIgnoreCase(ticketStatus)
                    ? "争议仍 OPEN 但订单已 PAID（可能结案遗漏）"
                    : "争议已结案但缺少关联订单";
            recordInconsistency(CROSS_LINK, "dispute_ticket", key,
                    "LINKED", ticketStatus + "/" + orderStatus, msg);
        }
        return keys;
    }

    /**
     * D：订单快照 merchant_id 与当前柜机归属不一致（鉴权字段漂移；device_name 允许历史快照差异，不检）。
     */
    private Set<String> checkCrossLinkOrderMerchant() {
        String sql = "SELECT o.order_id, o.merchant_id AS order_merchant, d.merchant_id AS device_merchant "
                + "FROM cabinet_order o "
                + "JOIN device_info d ON d.device_id = o.device_id "
                + "WHERE o.merchant_id IS NOT NULL AND btrim(o.merchant_id) <> '' "
                + "AND d.merchant_id IS NOT NULL AND btrim(d.merchant_id) <> '' "
                + "AND o.merchant_id IS DISTINCT FROM d.merchant_id "
                + "LIMIT " + CHECK_BATCH;
        Set<String> keys = new HashSet<>();
        for (Map<String, Object> row : jdbcTemplate.queryForList(sql)) {
            String orderId = String.valueOf(row.get(ORDER_ID));
            String key = "ODV|" + orderId;
            keys.add(key);
            recordInconsistency(CROSS_LINK, "cabinet_order", key,
                    String.valueOf(row.get("device_merchant")),
                    String.valueOf(row.get("order_merchant")),
                    "订单快照 merchant_id 与柜机当前归属不一致（可能转租/易主）");
        }
        return keys;
    }

    /**
     * 仅在本轮未触达批次上限时关闭误报；触顶说明可能还有未扫到的 FAIL，避免误标 FIXED。
     */
    void resolveStaleFailuresIfComplete(String checkType, Set<String> stillFailing, int foundCount) {
        if (foundCount >= CHECK_BATCH) {
            log.warn("一致性巡检触顶 type={} found={} batch={}，跳过误报自动关闭",
                    checkType, foundCount, CHECK_BATCH);
            return;
        }
        resolveStaleFailures(checkType, stillFailing);
    }

    /** 本轮未再检出的 FAIL 不再冒充人工修复（§04#11）：改置 AUTO_CLOSED + 落审计，
     * 与 fixInconsistencyDetailed 的人工 FIXED 区分——运营报表上「FIXED」必须是真人
     * 核过的结论，自动关闭的误报单独成列。 */
    void resolveStaleFailures(String checkType, Set<String> stillFailing) {
        try {
            List<DataConsistencyRecord> open = consistencyRepository
                    .findByCheckTypeAndStatus(checkType, STATUS_FAIL);
            if (open == null || open.isEmpty()) {
                return;
            }
            Instant now = Instant.now();
            for (DataConsistencyRecord consistencyRecord : open) {
                if (stillFailing != null && stillFailing.contains(consistencyRecord.getCheckKey())) {
                    continue;
                }
                consistencyRecord.setStatus(STATUS_AUTO_CLOSED);
                consistencyRecord.setFixedAt(now);
                consistencyRepository.save(consistencyRecord);
                auditService.appendLog(null, "CONSISTENCY_AUTO_CLOSED", "CONSISTENCY_RECORD",
                        String.valueOf(consistencyRecord.getId()),
                        "type=" + checkType + " key=" + consistencyRecord.getCheckKey()
                                + " 本轮巡检未再检出，自动关闭");
                log.info("一致性误报已自动关闭 type={} key={} recordId={}",
                        checkType, consistencyRecord.getCheckKey(), consistencyRecord.getId());
            }
        } catch (Exception e) {
            log.error("关闭过期一致性 FAIL 失败 type={}", checkType, e);
        }
    }

    /**
     * 写入 FAIL 记录；同一 checkType+checkKey 已有未修复 FAIL 则只刷新期望/实际值，避免每 5 分钟刷屏。
     */
    void recordInconsistency(String checkType, String tableName,
                             String checkKey, String expected, String actual) {
        recordInconsistency(checkType, tableName, checkKey, expected, actual, null);
    }

    void recordInconsistency(String checkType, String tableName,
                             String checkKey, String expected, String actual, String errorMessage) {
        String lockKey = consistencyCheckLockKey(checkType, checkKey);
        if (!distributedLockService.tryLock(lockKey, 60, 5)) {
            log.warn("consistency check lock busy type={} key={}", checkType, checkKey);
            return;
        }
        try {
            doRecordInconsistency(checkType, tableName, checkKey, expected, actual, errorMessage);
        } finally {
            distributedLockService.unlock(lockKey);
        }
    }

    private void doRecordInconsistency(String checkType, String tableName,
                                       String checkKey, String expected, String actual, String errorMessage) {
        try {
            List<DataConsistencyRecord> open = consistencyRepository
                    .findByCheckTypeAndCheckKeyAndStatus(checkType, checkKey, STATUS_FAIL);
            if (open != null && !open.isEmpty()) {
                DataConsistencyRecord existing = consistencyRepository.findByIdForUpdate(open.get(0).getId())
                        .orElse(open.get(0));
                existing.setExpectedValue(expected);
                existing.setActualValue(actual);
                if (errorMessage != null && !errorMessage.isBlank()) {
                    existing.setErrorMessage(errorMessage);
                }
                existing.setCheckedAt(Instant.now());
                consistencyRepository.save(existing);
            } else {
                DataConsistencyRecord consistencyRecord = new DataConsistencyRecord();
                consistencyRecord.setCheckType(checkType);
                consistencyRecord.setTableName(tableName);
                consistencyRecord.setCheckKey(checkKey);
                consistencyRecord.setExpectedValue(expected);
                consistencyRecord.setActualValue(actual);
                consistencyRecord.setErrorMessage(errorMessage);
                consistencyRecord.setStatus(STATUS_FAIL);
                consistencyRecord.setCheckedAt(Instant.now());
                consistencyRepository.save(consistencyRecord);
            }
        } catch (Exception e) {
            log.error("持久化一致性记录失败 type={} key={}", checkType, checkKey, e);
        }

        log.warn("发现数据不一致 type={} key={} expected={} actual={}",
                checkType, checkKey, expected, actual);
    }

    static String consistencyCheckLockKey(String checkType, String checkKey) {
        return "data-consistency:check:" + checkType + ":" + checkKey;
    }

    /** 人工修复入口：ORDER_AMOUNT / INVENTORY_* / 行金额 / 券核销 / 支付多收 可修（积分两类只巡检）。 */
    public boolean fixInconsistency(Long operatorId, Long recordId) {
        return self.fixInconsistencyDetailed(operatorId, recordId).fixed();
    }

    /**
     * 带说明的修复入口（运营控制台）。
     *
     * <p>MA-116：修复链会直改订单头金额、清券、并触发<b>真实退款</b>，此前连操作者都没有——
     * 修错了无法回答「谁按了修复」。现在 operatorId 从 Controller 透传，成功后写
     * {@code admin_audit_log(action=CONSISTENCY_FIX)}，detail 带 checkType/checkKey/结果。
     *
     * <p>🔴 P1-3（2026-12-05）：<b>本方法与其 {@code fixInconsistency} 均刻意不加 {@code @Transactional}</b>。
     *
     * <p>原实现两者都带，而方法注释早就写着「事务外退款」—— 实际上 {@code doRefundOutsideTx}
     * 跑在外层事务**之内**：{@code refundOrder} 刻意设计为无外层长期事务，被包住后订单行锁与
     * DB 连接横跨整个渠道 HTTP。更糟的是 {@code applyFixInTx} / {@code markFixedInTx} 都是
     * {@code REQUIRES_NEW}（先独立提交），而退款流水挂在外层未提交事务里 ⇒ 外层一旦提交失败，
     * 就是「钱已退、payment_operation 无 COMPLETED 流水、一致性记录却已是 FIXED」——
     * 该记录再不会被巡检或人工重放。
     *
     * <p>去掉外层事务后即与 {@code chargeOrder/refundOrder} 同构的三段式：
     * {@code applyFixInTx}（REQUIRES_NEW 提交）→ <b>事务外退款</b> → {@code markFixedInTx}（REQUIRES_NEW）。
     * 退款链内部的原子性由 {@code refundOrder} / {@code adjustSplitAfterPartialRefund} 各自的
     * {@code @Transactional} 保证，不依赖这层外层事务。
     *
     * <p>{@code runWithConsistencyRecordLock} 是分布式锁（非事务），去掉注解不影响互斥。
     */
    public FixOutcome fixInconsistencyDetailed(Long operatorId, Long recordId) {
        return runWithConsistencyRecordLock(recordId, () -> doFixInconsistencyDetailed(operatorId, recordId));
    }

    private FixOutcome doFixInconsistencyDetailed(Long operatorId, Long recordId) {
        try {
            FixPlan plan = self.applyFixInTx(recordId);
            if (!plan.outcome().fixed()) {
                return plan.outcome();
            }
            StringBuilder message = new StringBuilder(
                    plan.outcome().message() == null ? "" : plan.outcome().message());
            for (RefundIntent intent : plan.refunds()) {
                FixOutcome refund = doRefundOutsideTx(intent);
                if (!refund.fixed()) {
                    // 记录保持 FAIL：DB 修复已提交（幂等），退款可重试，不能假报 FIXED
                    return refund;
                }
                message.append(refund.message());
            }
            String finalMessage = message.toString();
            self.markFixedInTx(recordId, operatorId, finalMessage);
            return FixOutcome.ok(finalMessage);
        } catch (Exception e) {
            log.error("修复一致性问题失败 recordId={} operator={}", recordId, operatorId, e);
            return FixOutcome.fail("修复异常: " + e.getMessage());
        }
    }

    /** 事务内只做 DB 修复；退款意图带出来，事务提交后再走渠道。 */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public FixPlan applyFixInTx(Long recordId) {
        DataConsistencyRecord consistencyRecord = consistencyRepository.findByIdForUpdate(recordId).orElse(null);
        if (consistencyRecord == null) {
            return new FixPlan(FixOutcome.fail("记录不存在"), List.of());
        }
        if (!STATUS_FAIL.equals(consistencyRecord.getStatus())) {
            // 只修仍在案的 FAIL：AUTO_CLOSED/PASS/未知状态是已消解或非巡检结论，
            // 旧实现只拦 FIXED，拿一条已自动关闭的旧记录仍可触发改数/真实退款。
            return new FixPlan(FixOutcome.fail("该记录状态为 " + consistencyRecord.getStatus()
                    + "，不是未修复的 FAIL，不重放修复（请重新巡检出新的 FAIL 再处理）"),
                    List.of());
        }
        List<RefundIntent> refunds = new java.util.ArrayList<>();
        FixOutcome outcome = applyFix(consistencyRecord, refunds);
        return new FixPlan(outcome, outcome.fixed() ? refunds : List.of());
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markFixedInTx(Long recordId, Long operatorId, String message) {
        DataConsistencyRecord consistencyRecord = consistencyRepository.findByIdForUpdate(recordId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "一致性记录不存在"));
        consistencyRecord.setStatus(STATUS_FIXED);
        consistencyRecord.setFixedAt(Instant.now());
        if (message != null) {
            String original = consistencyRecord.getErrorMessage();
            consistencyRecord.setErrorMessage((original == null ? "" : original + "\n")
                    + "[FIX " + Instant.now() + "] " + message);
        }
        consistencyRepository.save(consistencyRecord);
        auditService.appendLog(operatorId, "CONSISTENCY_FIX", "DATA_CONSISTENCY_RECORD",
                String.valueOf(recordId),
                "checkType=" + consistencyRecord.getCheckType()
                        + ",checkKey=" + consistencyRecord.getCheckKey()
                        + ",result=" + message);
        log.info("已修复一致性问题 recordId={} operator={} msg={}", recordId, operatorId, message);
    }

    /** 事务外退款：渠道 HTTP + 分账回算（回算自身有事务）。 */
    private FixOutcome doRefundOutsideTx(RefundIntent intent) {
        CabinetOrder order = cabinetOrderRepository.findById(intent.orderId()).orElse(null);
        if (order == null) {
            // 订单已不存在时退款并未发生：旧实现回报 ok 并把记录标 FIXED，等于假报已退。
            return FixOutcome.fail("订单不存在，多收 " + intent.overCents() + " 分未能退款，须人工核对");
        }
        if (!orderPaymentService.refundOrder(order, intent.overCents(), "一致性修复退多收")) {
            return FixOutcome.fail("多收 " + intent.overCents() + " 分的退款未被确认"
                    + "（渠道幂等跳过或失败），须人工复核后再重新巡修复，勿按已退处理");
        }
        CabinetOrder refreshed = cabinetOrderRepository.findById(intent.orderId()).orElse(order);
        boolean fullRefund = intent.netPaidCents() > 0 && intent.overCents() >= intent.netPaidCents();
        try {
            revenueSplitService.adjustSplitAfterPartialRefund(refreshed, fullRefund);
        } catch (RuntimeException e) {
            log.error("退多收后回算分账失败 orderId={} over={} full={}",
                    intent.orderId(), intent.overCents(), fullRefund, e);
            return FixOutcome.ok("，已退多收 " + intent.overCents() + " 分（分账回算失败，已留待巡检复核："
                    + e.getMessage() + "）");
        }
        return FixOutcome.ok("，已退多收 " + intent.overCents() + " 分（分账已按净额回算）");
    }

    static String recordLockKey(Long recordId) {
        return "data-consistency:record:" + recordId;
    }

    private <T> T runWithConsistencyRecordLock(Long recordId, java.util.function.Supplier<T> action) {
        String key = recordLockKey(recordId);
        if (!distributedLockService.tryLock(key, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "一致性记录处理中，请稍后重试");
        }
        try {
            return action.get();
        } finally {
            distributedLockService.unlock(key);
        }
    }

    private <T> T runWithDeviceInventoryLock(String deviceId, java.util.function.Supplier<T> action) {
        String key = InventoryService.deviceLockKey(deviceId);
        if (!distributedLockService.tryLock(key, 30, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "库存繁忙，请稍后重试");
        }
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager
                    .registerSynchronization(new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override
                        public void afterCompletion(int status) {
                            distributedLockService.unlock(key);
                        }
                    });
            try {
                return action.get();
            } catch (RuntimeException e) {
                if (!org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()
                        || !org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()) {
                    distributedLockService.unlock(key);
                }
                throw e;
            }
        }
        try {
            return action.get();
        } finally {
            distributedLockService.unlock(key);
        }
    }

    private FixOutcome applyFix(DataConsistencyRecord consistencyRecord, List<RefundIntent> refunds) {
        String checkType = consistencyRecord.getCheckType();
        if (isWalletScanOnlyType(checkType)) {
            return FixOutcome.fail("该类仅巡检记录，请人工核对处理");
        }
        return switch (checkType) {
            case ORDER_AMOUNT -> fixOrderAmount(consistencyRecord, refunds);
            case INVENTORY_MISMATCH -> fixInventoryMismatch(consistencyRecord);
            case INVENTORY_ORPHAN_LOT -> fixInventoryOrphanLot(consistencyRecord);
            case ORDER_LINE_SUM -> fixOrderLineSum(consistencyRecord, refunds);
            case COUPON_USED_LINK -> fixCouponUsedLink(consistencyRecord);
            case PAYMENT_AMOUNT -> fixPaymentAmount(consistencyRecord, refunds);
            // MEMBER_TOTAL_SPENT 可自动修：漂移方向已知（退款回退漏 user_info 侧，member 数值
            // 是双写都生效时的应有值），不涉及资金转移，只是把派生计数器对齐权威侧。
            case MEMBER_TOTAL_SPENT -> fixMemberTotalSpent(consistencyRecord);
            case REFUND_AMOUNT, WALLET_BALANCE,
                 REVENUE_SPLIT_SUM, REVENUE_SPLIT_MISSING,
                 // MA-270：回算分账会冲正商户钱包（钱会变），与 PAID_GROSS_MISMATCH 同档 —— 不自动改。
                 REVENUE_SPLIT_REFUND_STALE,
                 // B3：流水 vs 聚合差异方向未知（少记 or 绕过推进），自动修=猜资金方向
                 REFUND_FLOW_VS_ORDER_MISMATCH,
                 WAREHOUSE_NEGATIVE, COUPON_OVER_QUOTA,
                 // 无批次账本的正解是「期初走真实补货/收货入库」，一键把汇总摊成 lot 行就是 B 档
                 // （会翻转结算 FEFO 与消费者可售口径），所以这里必须拒绝自动修，别落到 default 的
                 // 「不支持自动修复」——那条文案会把运营推去找开发而不是去补货。
                 INVENTORY_NO_LOT_LEDGER,
                 // POINTS_IDENTITY 不能自动修：`total_points` 是「累计发放」这一业务事实，
                 // 用三桶之和回写等于悄悄把它改小（CB-058 拍板 D：更正应由人工按流水做增量归集）。
                 POINTS_IDENTITY, POINTS_BALANCE, CROSS_LINK ->
                     FixOutcome.fail("该类仅巡检记录，请人工核对处理");
            // 审计 §10#72：平台资金池恒等式差额方向未知（漏记/绕过/重复登记），自动对齐=猜资金方向
            case PLATFORM_FUND_IDENTITY -> FixOutcome.fail("该类仅巡检记录，请人工按流水核对处理");
            // 冻结毛额是佣金/GMV 基数来源列（CB-057/F-9），自动改写=动钱，必须人工按流水定方向（G11）
            case PAID_GROSS_MISMATCH -> FixOutcome.fail("该类仅巡检记录，请人工核对处理");
            default -> FixOutcome.fail("不支持自动修复的类型: " + checkType);
        };
    }

    /**
     * 三域钱包判据的类型名由 {@code domain} 拼出，逐个枚举必然漏域（STAFF 当初就是漏在这儿，
     * 结果钱包错账走到「不支持自动修复」而非「仅巡检」）。
     */
    private static boolean isWalletScanOnlyType(String checkType) {
        return checkType != null
                && (WALLET_LEDGER_CHAIN.equals(checkType)
                        || checkType.endsWith(WALLET_LEDGER_SUM_TYPE_SUFFIX)
                        || checkType.endsWith(WALLET_BALANCE_TYPE_SUFFIX));
    }

    private FixOutcome fixOrderAmount(DataConsistencyRecord consistencyRecord,
                                     List<RefundIntent> refunds) {
        String orderId = consistencyRecord.getCheckKey();
        OrderAmountSnapshot snap = loadOrderAmountSnapshot(orderId);
        if (snap == null) {
            return FixOutcome.fail("订单不存在");
        }
        if (snap.header() == snap.payableFromLines()) {
            return FixOutcome.ok("头金额已与明细折后一致");
        }
        FixOutcome couponFix = tryClearStaleCouponMismatch(orderId, snap);
        if (couponFix != null) {
            return couponFix;
        }
        FixOutcome paidEqualsHeader = tryFixWhenPaidEqualsHeader(orderId, snap, refunds);
        if (paidEqualsHeader != null) {
            return paidEqualsHeader;
        }
        return tryAlignHeaderToPayable(orderId, snap, refunds);
    }

    private OrderAmountSnapshot loadOrderAmountSnapshot(String orderId) {
        Integer header = queryNullableInt(
                "SELECT total_amount_cents FROM cabinet_order WHERE order_id = ?",
                orderId);
        if (header == null) {
            return null;
        }
        int paid = queryInt(
                "SELECT COALESCE(SUM(" + PaymentOperationTypes.netCaseSql("") + "), 0) "
                        + "FROM payment_operation "
                        + "WHERE order_id = ? AND status = 'COMPLETED' "
                        + "AND " + PaymentOperationTypes.netTypesFilterSql(""),
                orderId);
        int lineSum = queryInt(
                "SELECT COALESCE(SUM(line_amount_cents), 0) FROM cabinet_order_line WHERE order_id = ?",
                orderId);
        int couponDiscountCents = queryInt(
                "SELECT COALESCE(coupon_discount_cents, 0) FROM cabinet_order WHERE order_id = ?",
                orderId);
        int memberDiscountCents = queryInt(
                "SELECT COALESCE(member_discount_cents, 0) FROM cabinet_order WHERE order_id = ?",
                orderId);
        int lineCount = queryInt(
                "SELECT COUNT(*) FROM cabinet_order_line WHERE order_id = ?",
                orderId);
        // MA-023②前置拆雷：`line_amount_cents` 存的是**会员折后 + 活动折后**的单价 × 数量，
        // 会员折扣已经含在行金额里；再减一次 `member_discount_cents` 是重复扣减。
        // 此前该列恒 0（全仓无写入者）所以公式看着对；一旦结算开始真实入账会员折扣，
        // 这条 `payableFromLines` 会立刻偏小，并把下面的自动修复逻辑带偏 ⇒ 先把口径改对。
        return new OrderAmountSnapshot(header, paid, lineSum, couponDiscountCents, memberDiscountCents,
                lineSum - couponDiscountCents, lineCount);
    }

    private FixOutcome tryClearStaleCouponMismatch(String orderId, OrderAmountSnapshot snap) {
        // 本分支治的是「**券**字段残留」：paid==header==lineSum 说明券从未真正扣过，而头里还挂着
        // coupon_discount_cents。会员折扣不是残留字段（它含在行金额里、且合法 >0），
        // 不能因为 member>0 就触发这条清理，否则会把合法的会员折扣一起抹成 0。
        if (snap.paid() == snap.header() && snap.paid() == snap.lineSum()
                && snap.couponDiscountCents() > 0
                && snap.payableFromLines() != snap.header()) {
            return clearStaleCouponFields(orderId, snap.couponDiscountCents(), snap.memberDiscountCents());
        }
        return null;
    }

    private FixOutcome tryFixWhenPaidEqualsHeader(String orderId, OrderAmountSnapshot snap,
                                                List<RefundIntent> refunds) {
        if (snap.paid() != snap.header()) {
            return null;
        }
        if (snap.lineCount() == 1 && snap.couponDiscountCents() == 0 && snap.memberDiscountCents() == 0
                && snap.lineSum() != snap.header()) {
            return alignSingleLineToHeader(orderId, snap.header(), refunds);
        }
        if (snap.lineCount() == 0) {
            return FixOutcome.fail("无明细行，无法自动补 SKU，请人工补行");
        }
        return FixOutcome.fail("多行明细与头金额不一致，需人工拆分/改价");
    }

    private FixOutcome tryAlignHeaderToPayable(String orderId, OrderAmountSnapshot snap,
                                             List<RefundIntent> refunds) {
        if (snap.lineSum() > 0 && snap.paid() == 0) {
            jdbcTemplate.update(
                    UPDATE_CABINET_ORDER_SET_TOTAL_AMOUNT_CENTS_WHERE_ORDER_ID,
                    snap.payableFromLines(), orderId);
            return FixOutcome.ok("无匹配入账流水，已把头金额改为明细折后 " + snap.payableFromLines());
        }
        if (snap.lineSum() > 0 && snap.paid() == snap.payableFromLines() && snap.paid() != snap.header()) {
            jdbcTemplate.update(
                    UPDATE_CABINET_ORDER_SET_TOTAL_AMOUNT_CENTS_WHERE_ORDER_ID,
                    snap.payableFromLines(), orderId);
            return FixOutcome.ok("实付已与折后一致，已同步订单头为 " + snap.payableFromLines());
        }
        return FixOutcome.fail("明细折后与入账不一致，无法自动修复（请走退款/调账或人工改券）");
    }

    private record OrderAmountSnapshot(int header, int paid, int lineSum, int couponDiscountCents,
                                       int memberDiscountCents, int payableFromLines, int lineCount) {}

    /**
     * 实付=明细原价但券字段未生效：清除脏券元数据并尝试退还券占用。
     *
     * <p>MA-029 方案 A：会员档自本批起是「含在行金额里」的合法留档（`gross − member − activity
     * − coupon = total` 的一环），不是残留字段，因此这里刻意**只清券**、不动会员。
     */
    private FixOutcome clearStaleCouponFields(String orderId, int couponDiscount, int memberDiscount) {
        jdbcTemplate.update(
                "UPDATE cabinet_order SET coupon_id = NULL, coupon_discount_cents = 0 WHERE order_id = ?",
                orderId);
        int released = couponService.releaseStaleUsedCouponsForOrder(orderId);
        return FixOutcome.ok("实付与明细一致，已清除未生效的券字段"
                + "（券 " + couponDiscount + "，会员留档 " + memberDiscount + " 保持不变"
                + "；释放错绑核销券 " + released + " 张）");
    }

    /** 单行订单按单价×数量对齐；头金额不能整除数量时同步头金额为折后行合计。 */
    private FixOutcome alignSingleLineToHeader(String orderId, int header,
                                             List<RefundIntent> refunds) {
        Integer quantity = jdbcTemplate.query(
                "SELECT quantity FROM cabinet_order_line WHERE order_id = ? LIMIT 1",
                rs -> rs.next() ? rs.getInt(1) : null,
                orderId);
        int qty = quantity != null && quantity > 0 ? quantity : 1;
        int unit = header / qty;
        int line = unit * qty;
        jdbcTemplate.update(
                "UPDATE cabinet_order_line SET line_amount_cents = ?, unit_price_cents = ? WHERE order_id = ?",
                line, unit, orderId);
        if (line != header) {
            jdbcTemplate.update(
                    UPDATE_CABINET_ORDER_SET_TOTAL_AMOUNT_CENTS_WHERE_ORDER_ID,
                    line, orderId);
            FixOutcome refund = refundOverchargeIfNeeded(orderId, line, refunds);
            if (!refund.fixed()) {
                return refund;
            }
            return FixOutcome.ok("已按单价×数量对齐明细 " + line + "（原头金额 " + header
                    + " 含 " + (header - line) + " 分尾差）" + refund.message());
        }
        return FixOutcome.ok("已按入账金额对齐单行明细");
    }

    /**
     * 订单头下调后，若净入账仍高于新头金额则退多收差额。
     *
     * <p>MA-124：{@code refundOrder} 的返回值是契约的一部分（false = 幂等跳过/渠道未确认，
     * 见 {@code OrderPaymentService#refundOrder}）。原实现忽略它并回报「已退多收 X 分」，
     * 等于给用户一个假的资金结论。
     */
    /**
     * 只登记「多收待退」，不在这里退。
     *
     * <p>F3b：退款是渠道 HTTP，必须在事务外执行；旧实现直接 refundOrder + 回算分账，
     * 被 {@code fixInconsistencyDetailed} 的外层事务包住 ⇒ 退款期间一直持有记录/订单行锁。
     * 现在事务内只算差额，事务提交后由 {@link #doRefundOutsideTx} 真正退。</p>
     */
    private FixOutcome refundOverchargeIfNeeded(String orderId, int newHeaderCents,
                                               List<RefundIntent> refunds) {
        Integer netPaid = queryNetCompletedCents(orderId);
        if (netPaid == null || netPaid <= newHeaderCents) {
            return FixOutcome.ok("");
        }
        int over = netPaid - newHeaderCents;
        refunds.add(new RefundIntent(orderId, over, netPaid));
        return FixOutcome.ok("，多收 " + over + " 分待退");
    }

    private Integer queryNetCompletedCents(String orderId) {
        return jdbcTemplate.query(
                "SELECT COALESCE(SUM(" + PaymentOperationTypes.netCaseSql("") + "), 0) "
                        + "FROM payment_operation "
                        + "WHERE order_id = ? AND status = 'COMPLETED' "
                        + "AND " + PaymentOperationTypes.netTypesFilterSql(""),
                rs -> rs.next() ? rs.getInt(1) : null,
                orderId);
    }

    private FixOutcome fixOrderLineSum(DataConsistencyRecord consistencyRecord,
                                     List<RefundIntent> refunds) {
        String[] parts = consistencyRecord.getCheckKey().split("\\|", 2);
        if (parts.length < 2) {
            return FixOutcome.fail("行键格式无效，期望 orderId|skuId");
        }
        String orderId = parts[0];
        String skuId = parts[1];
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT ol.quantity, ol.unit_price_cents, ol.line_amount_cents, o.total_amount_cents "
                        + "FROM cabinet_order_line ol "
                        + "JOIN cabinet_order o ON o.order_id = ol.order_id "
                        + "WHERE ol.order_id = ? AND ol.sku_id = ?",
                orderId, skuId);
        if (rows.isEmpty()) {
            return FixOutcome.fail("订单行不存在");
        }
        Map<String, Object> row = rows.get(0);
        int qty = ((Number) row.get("quantity")).intValue();
        if (qty <= 0) {
            return FixOutcome.fail("行数量无效");
        }
        int unit = ((Number) row.get("unit_price_cents")).intValue();
        int line = ((Number) row.get("line_amount_cents")).intValue();
        int header = ((Number) row.get(TOTAL_AMOUNT_CENTS)).intValue();
        int computed = unit * qty;
        if (line == computed) {
            return FixOutcome.ok("行金额已与单价×数量一致");
        }
        int alignedLine;
        int alignedUnit;
        if (line % qty == 0) {
            alignedUnit = line / qty;
            alignedLine = line;
        } else {
            alignedUnit = unit;
            alignedLine = computed;
        }
        jdbcTemplate.update(
                "UPDATE cabinet_order_line SET line_amount_cents = ?, unit_price_cents = ? "
                        + "WHERE order_id = ? AND sku_id = ?",
                alignedLine, alignedUnit, orderId, skuId);
        Integer lineCount = jdbcTemplate.query(
                "SELECT COUNT(*) FROM cabinet_order_line WHERE order_id = ?",
                rs -> rs.next() ? rs.getInt(1) : 0,
                orderId);
        if (lineCount != null && lineCount == 1 && header != alignedLine) {
            jdbcTemplate.update(
                    UPDATE_CABINET_ORDER_SET_TOTAL_AMOUNT_CENTS_WHERE_ORDER_ID,
                    alignedLine, orderId);
            FixOutcome refund = refundOverchargeIfNeeded(orderId, alignedLine, refunds);
            if (!refund.fixed()) {
                return refund;
            }
            return FixOutcome.ok("已对齐行金额 " + alignedLine + "（原 " + line + "），并同步订单头"
                    + refund.message());
        }
        return FixOutcome.ok("已对齐行金额 " + alignedLine + "（原 " + line + "）");
    }

    /** 实付大于订单头时退多收差额（常见于修行金额后遗留尾差）。 */
    private FixOutcome fixPaymentAmount(DataConsistencyRecord consistencyRecord,
                                       List<RefundIntent> refunds) {
        String orderId = consistencyRecord.getCheckKey();
        int expected = parseRecordCents(consistencyRecord.getExpectedValue());
        int actual = parseRecordCents(consistencyRecord.getActualValue());
        if (actual <= expected) {
            return FixOutcome.fail("仅支持实付大于订单头的多收场景，少收请走补扣/调账");
        }
        CabinetOrder order = cabinetOrderRepository.findByIdForUpdate(orderId).orElse(null);
        if (order == null) {
            return FixOutcome.fail("订单不存在");
        }
        String status = order.getStatus() == null ? "" : order.getStatus();
        if (!Set.of("PAID", "PARTIAL_REFUNDED").contains(status)) {
            return FixOutcome.fail("订单状态 " + status + " 不支持自动退多收");
        }
        // 必须按当前订单头/已退/净入账重算：旧实现直接用巡检记录里的 expected/actual
        // 差额退款，巡检后已人工退款或改单时会对同一笔多收重复退。
        int currentExpected = order.getTotalAmountCents() - Math.max(0, order.getRefundedCents());
        Integer netPaidBox = queryNetCompletedCents(orderId);
        int currentActual = netPaidBox == null ? 0 : netPaidBox;
        if (currentExpected != expected || currentActual != actual) {
            return FixOutcome.fail("巡检后金额已变化（期望 " + expected + "→" + currentExpected
                    + "，净入账 " + actual + "→" + currentActual + "），请重新巡检后再修复");
        }
        int over = currentActual - currentExpected;
        refunds.add(new RefundIntent(orderId, over, currentActual));
        return FixOutcome.ok("多收 " + over + " 分待退");
    }

    private static int parseRecordCents(String raw) {
        if (raw == null || raw.isBlank()) {
            return 0;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /**
     * MEMBER_TOTAL_SPENT 修复：以 {@code member.total_spent}（元）为权威口径，把
     * {@code user_info.total_spent_cents} 对齐回 {@code round(member×100)}（夹 0，与
     * {@code UserInfoMapper} 的 GREATEST 钳制同语义）。
     *
     * <p><b>为什么 member 侧权威</b：漂移的唯一已实证成因是退款回退漏 user_info 侧
     * （{@code rollbackSpentQuietly} 原先只回退 member），member 数值即「双写都生效时」的
     * 应有值；12-07 历史漂移的人工对齐（user_id=1 1150→850）也按此口径。两侧写入路径
     * （{@code onOrderPaid} 双写 + rollback 双回退）现已同事务生效，对齐后不应再漂移。
     *
     * <p>守卫同库存修复：重读两侧现值，member 侧与巡检记录不符（巡检后又变了）⇒ 拒修请重扫；
     * 两侧已一致则直接报成功。
     */
    private FixOutcome fixMemberTotalSpent(DataConsistencyRecord consistencyRecord) {
        String memberId = consistencyRecord.getCheckKey();
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT user_id, round(COALESCE(total_spent, 0) * 100)::bigint AS member_cents "
                        + "FROM member WHERE member_id = ?",
                memberId);
        if (rows.isEmpty()) {
            return FixOutcome.fail("member 不存在: " + memberId);
        }
        long userId = ((Number) rows.get(0).get("user_id")).longValue();
        long memberCents = ((Number) rows.get(0).get("member_cents")).longValue();
        if (memberCents != parseRecordCents(consistencyRecord.getExpectedValue())) {
            return FixOutcome.fail("member 侧巡检后已变化（现 " + memberCents + " ≠ 记录 "
                    + consistencyRecord.getExpectedValue() + "），请重新巡检后再修复");
        }
        long userCents = queryInt(
                "SELECT COALESCE(total_spent_cents, 0) FROM user_info WHERE user_id = ?",
                userId);
        if (userCents == memberCents) {
            return FixOutcome.ok("两侧已一致（" + memberCents + " 分），无需修复");
        }
        if (userCents != parseRecordCents(consistencyRecord.getActualValue())) {
            return FixOutcome.fail("user_info 侧巡检后已变化（现 " + userCents + " ≠ 记录 "
                    + consistencyRecord.getActualValue() + "），请重新巡检后再修复");
        }
        jdbcTemplate.update(
                "UPDATE user_info SET total_spent_cents = ? WHERE user_id = ?",
                Math.max(0, memberCents), userId);
        return FixOutcome.ok("已将 user_info.total_spent_cents 对齐 member 口径 "
                + userCents + " → " + Math.max(0, memberCents) + "（分，user_id=" + userId + "）");
    }

    private FixOutcome fixCouponUsedLink(DataConsistencyRecord consistencyRecord) {
        String orderId = consistencyRecord.getCheckKey();
        Integer orderDiscount = jdbcTemplate.query(
                "SELECT COALESCE(coupon_discount_cents, 0) FROM cabinet_order WHERE order_id = ?",
                rs -> rs.next() ? rs.getInt(1) : null,
                orderId);
        Long orderCouponId = jdbcTemplate.query(
                "SELECT coupon_id FROM cabinet_order WHERE order_id = ?",
                rs -> rs.next() && rs.getObject(1) != null ? rs.getLong(1) : null,
                orderId);
        if (orderDiscount == null) {
            return FixOutcome.fail("订单不存在");
        }
        if (orderCouponId != null && orderDiscount > 0) {
            return FixOutcome.fail("订单已绑券且抵扣生效，请人工核对券字段与核销记录");
        }
        int released = couponService.releaseStaleUsedCouponsForOrder(orderId);
        if (released <= 0) {
            return FixOutcome.fail("未找到可释放的错绑核销券");
        }
        jdbcTemplate.update(
                "UPDATE cabinet_order SET coupon_id = NULL, coupon_discount_cents = 0 "
                        + "WHERE order_id = ?", // coupon_id 已空但 discount 残留时旧条件命中 0 行却报已修复
                orderId);
        return FixOutcome.ok("已释放 " + released + " 张错绑核销券");
    }

    private FixOutcome fixInventoryMismatch(DataConsistencyRecord consistencyRecord) {
        String[] parts = consistencyRecord.getCheckKey().split("\\|", 2);
        if (parts.length < 2) {
            return FixOutcome.fail("库存键格式无效，期望 deviceId|skuId");
        }
        String deviceId = parts[0];
        String skuId = parts[1];
        return runWithDeviceInventoryLock(deviceId, () -> {
            int currentLotQty = queryInt(
                    "SELECT COALESCE(SUM(quantity), 0) FROM device_sku_lot "
                            + "WHERE device_id = ? AND sku_id = ? "
                            + "AND UPPER(COALESCE(status, '')) IN ('ON_SALE', 'NEAR_EXPIRY')",
                    deviceId, skuId);
            if (currentLotQty != parseRecordCents(consistencyRecord.getActualValue())) {
                return FixOutcome.fail("巡检后在架批次合计已变化，请重新巡检后再修复");
            }
            int updated = jdbcTemplate.update(
                    "UPDATE device_sku_inventory SET quantity = CAST(? AS INT) "
                            + "WHERE device_id = ? AND sku_id = ?",
                    currentLotQty, deviceId, skuId);
            if (updated <= 0) {
                return FixOutcome.fail("未更新到库存行");
            }
            return FixOutcome.ok("已将汇总库存改为在架批次合计 " + currentLotQty);
        });
    }

    /** 按在架批次合计补建/回写缺失的汇总库存行。 */
    private FixOutcome fixInventoryOrphanLot(DataConsistencyRecord consistencyRecord) {
        String[] parts = consistencyRecord.getCheckKey().split("\\|", 2);
        if (parts.length < 2) {
            return FixOutcome.fail("库存键格式无效，期望 deviceId|skuId");
        }
        String deviceId = parts[0];
        String skuId = parts[1];
        return runWithDeviceInventoryLock(deviceId, () -> {
            int lotQty = queryInt(
                    "SELECT COALESCE(SUM(quantity), 0) FROM device_sku_lot "
                            + "WHERE device_id = ? AND sku_id = ? "
                            + "AND UPPER(COALESCE(status, '')) IN ('ON_SALE', 'NEAR_EXPIRY')",
                    deviceId, skuId);
            if (lotQty != parseRecordCents(consistencyRecord.getActualValue())) {
                return FixOutcome.fail("巡检后在架批次合计已变化，请重新巡检后再修复");
            }
            int updated = jdbcTemplate.update(
                    "INSERT INTO device_sku_inventory (device_id, sku_id, quantity, updated_at) "
                            + "VALUES (?, ?, ?, NOW()) "
                            + "ON CONFLICT (device_id, sku_id) DO UPDATE "
                            + "SET quantity = EXCLUDED.quantity, updated_at = NOW()",
                    deviceId, skuId, lotQty);
            if (updated <= 0) {
                return FixOutcome.fail("未能写入汇总库存行");
            }
            return FixOutcome.ok("已按在架批次合计 " + lotQty + " 补齐汇总库存");
        });
    }

    public List<DataConsistencyRecord> getFailedChecks() {
        return consistencyRepository.findByStatus(STATUS_FAIL);
    }

    public List<DataChangeLog> getUnverifiedChanges() {
        return changeLogRepository.findByVerifiedFalse();
    }
}
