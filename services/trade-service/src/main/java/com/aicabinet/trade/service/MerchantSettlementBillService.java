package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.MerchantSettlementBill;
import com.aicabinet.trade.domain.OrderRevenueSplit;
import com.aicabinet.trade.mapper.MerchantSettlementBillMapper;
import com.aicabinet.trade.mapper.OrderRevenueSplitMapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 商户月度结算单（CB-020 ②，V330）。
 *
 * <p>背景：商户端既有「结算批次」是 order_revenue_split 按 settlement_batch_no 的
 * 聚合视图，而 batchNo 逐行独立发号——批次实际逐单一号，无对账单形态。本服务把
 * 每个商户的每个账期月聚合成一张<b>物理结算单</b>（{@code merchant_settlement_bill}），
 * 对齐友宝「每月正式结算」节奏。</p>
 *
 * <p>口径（与商户端既有视图可对平，差异处均在 javadoc 注明）：</p>
 * <ul>
 *   <li>账期月 = **订单 created_at** 的 Asia/Shanghai 日历月（MA-287，2026-11-15 拍板）：
 *       原按 split.created_at 归月，跨月补缴的 split 落进补缴月 ⇒ 与商户月账单
 *       （MerchantFinanceService 按订单 created_at 归月）差一笔。与月账单同源。</li>
 *   <li>排除退款冲正单 VOIDED/REVERSED（旧聚合视图未剔除，属口径瑕疵，不延续）。</li>
 *   <li>settled = status='SUCCESS'；pending = 其余有效状态；failedCount 只数
 *       WECHAT_FAILED/FAILED（与 selectAggregateBatchByMerchants 的 c8/c9/c10 同义）。</li>
 *   <li>重建即真相：幂等整月覆盖；已 CONFIRMED 行**不参与重建**（金额/存在性都冻结）；本月已无
 *       有效 split 的陈旧行删除。</li>
 * </ul>
 */
@Service
public class MerchantSettlementBillService {

    private static final Logger log = LoggerFactory.getLogger(MerchantSettlementBillService.class);
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter BILL_MONTH = DateTimeFormatter.ofPattern("yyyyMM");
    /** 账期锁租约（秒）；按 租约/3 续租（心跳周期见构造）。 */
    static final long LOCK_LEASE_SECONDS = 120;

    private final OrderRevenueSplitMapper splitRepository;
    private final MerchantSettlementBillMapper billRepository;
    private final DistributedLockService distributedLockService;
    private final PermissionService permissionService;
    private final MerchantScopeService merchantScopeService;
    private final AdminAuditService auditService;
    /**
     * MA-274 同款心跳。审计 §10#62：重建是「全月商户 × (select + insert)」的长任务，
     * 原实现 120s 租约无续租 ⇒ 商户多时锁先过期，第二个实例接管后双跑重复出账，
     * 撞唯一键又让**整月**回滚（见下方 insert 的 DuplicateKeyException 兜底）。
     */
    private final LockHeartbeat rebuildLockHeartbeat;

    /**
     * #4（2026-12-10）：已确认账期的迟到分账要用异常卡点暴露。**可选 setter 注入**，不改 6 参构造器
     * —— 资金域铁律：改既有签名会连带打挂全部测试桩（批次二踩过）。
     */
    private OpsExceptionService opsExceptionService;

    /**
     * 可选注入（#4）：未装配时漂移只记 WARN，不影响重建主流程。
     * 2026-12-30 结算确认/异议：补 {@code @Autowired}——此前无注解、生产从未装配，
     * 漂移/作废迟到分账的异常卡实际只落 WARN；异议入口依赖它落争议队列，
     * 必须真装配（未装配时异议 fail-closed，不静默吞）。
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setOpsExceptionService(OpsExceptionService opsExceptionService) {
        this.opsExceptionService = opsExceptionService;
    }

    /** 商户管理员判定（结算确认/异议仅管理员）；可选 setter 注入，同上不改构造器。 */
    private MerchantTeamAdminService merchantTeamAdminService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setMerchantTeamAdminService(MerchantTeamAdminService merchantTeamAdminService) {
        this.merchantTeamAdminService = merchantTeamAdminService;
    }

    /** 商户门户统一闸（拒全局态/未绑商户）；可选 setter 注入，同上。 */
    private com.aicabinet.trade.support.MerchantPortalGuard merchantPortalGuard;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setMerchantPortalGuard(
            com.aicabinet.trade.support.MerchantPortalGuard merchantPortalGuard) {
        this.merchantPortalGuard = merchantPortalGuard;
    }

    /** 窗口向前探测的最大月份数，防止历史脏数据把每日重建拖成全量扫。 */
    static final int MAX_REBUILD_WINDOW_MONTHS = 12;

    public MerchantSettlementBillService(OrderRevenueSplitMapper splitRepository,
                                         MerchantSettlementBillMapper billRepository,
                                         DistributedLockService distributedLockService,
                                         PermissionService permissionService,
                                         MerchantScopeService merchantScopeService,
                                         AdminAuditService auditService) {
        this.splitRepository = splitRepository;
        this.billRepository = billRepository;
        this.distributedLockService = distributedLockService;
        this.permissionService = permissionService;
        this.merchantScopeService = merchantScopeService;
        this.auditService = auditService;
        this.rebuildLockHeartbeat = new LockHeartbeat(distributedLockService, LOCK_LEASE_SECONDS,
                LOCK_LEASE_SECONDS / 3, "settlement-bill-rebuild-lock-heartbeat");
    }

    static String settlementBillLockKey(YearMonth month) {
        return "settlement-bill:rebuild:" + month;
    }

    /** 结算单号确定性生成：SB+yyyyMM-商户号（同月同商户重建不换号，唯一索引兜底）。 */
    static String buildBillNo(YearMonth month, String merchantId) {
        return "SB" + month.format(BILL_MONTH) + "-" + merchantId;
    }

    /** 退款冲正单不计入结算单：VOIDED=全额退款冲正、REVERSED=分账回退冲正。 */
    static boolean isReversed(String status) {
        return "VOIDED".equalsIgnoreCase(status) || "REVERSED".equalsIgnoreCase(status);
    }

    /**
     * 账期未结束不得定版（2026-12-27 月结错单修复）：本月单只是滚动快照
     * （调度每日重建刷新），未到月末就 CONFIRMED 会冻结半月金额——此后本月
     * 新增分账被 upsert 的 CONFIRMED 冻结挡住、只能靠漂移异常+调整单补，
     * 正是「12 月未到月底已生成定版单」的错单形态。作废同理：VOIDED 是永久
     * 墓碑，本月作废会挡住本月剩余天数的自动出账。两者一律等账期结束
     * （Asia/Shanghai 日历月进入次月）后才可操作；商户中途退场需提前结账/
     * 作废的口径未拍板前 fail-closed，不开后门。
     */
    static void requirePeriodEnded(YearMonth period, String action) {
        if (period == null) {
            throw new ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,
                    "月结单账期缺失，不可" + action);
        }
        YearMonth current = YearMonth.now(ZONE);
        if (!period.isBefore(current)) {
            throw new ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,
                    "账期 " + period + " 尚未结束（本月为滚动快照），不可" + action
                            + "；请于次月账期结束后操作");
        }
    }

    /**
     * 重建某账期月的全部商户结算单（幂等，整月覆盖）。
     *
     * @return 写入行数（insert + update，不含删除的陈旧行）
     */
    @Transactional
    public int rebuildMonth(YearMonth month) {
        // 未来账期不生成（2026-12-27 月结错单修复）：调度只重建本月+历史未确认月，
        // 未来月出现分账只可能是时钟漂移/脏数据，生成未来月结单即错月份单据。
        // 本月允许（滚动快照），定版由 requirePeriodEnded 挡。
        if (month == null || month.isAfter(YearMonth.now(ZONE))) {
            throw new ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST,
                    "不可重建未来账期的月结单：" + month);
        }
        String lockKey = settlementBillLockKey(month);
        if (!distributedLockService.tryLock(lockKey, LOCK_LEASE_SECONDS, 5)) {
            log.warn("settlement bill rebuild lock busy month={}", month);
            return 0;
        }
        // 审计 §10#62：租约到期前持续续租（否则长任务被第二实例接管 → 双跑重复出账）。
        java.util.concurrent.ScheduledFuture<?> heartbeat =
                rebuildLockHeartbeat.start(lockKey, Thread.currentThread().getId());
        // 接缝审查（第10轮）：仅 synchronization 活跃而无实际事务时 afterCompletion
        // 永不触发，心跳会无限续租把账期锁永久占死；与 DistributedLockService 同判据。
        if (TransactionSynchronizationManager.isActualTransactionActive()
                && TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    rebuildLockHeartbeat.stop(heartbeat);
                    // 回调内立即解锁，禁止再调会二次延后的 unlock()
                    distributedLockService.unlockImmediately(lockKey);
                }
            });
            return doRebuildMonth(month);
        }
        try {
            return doRebuildMonth(month);
        } finally {
            rebuildLockHeartbeat.stop(heartbeat);
            distributedLockService.unlock(lockKey);
        }
    }

    private int doRebuildMonth(YearMonth month) {
        Instant from = month.atDay(1).atStartOfDay(ZONE).toInstant();
        Instant to = month.plusMonths(1).atDay(1).atStartOfDay(ZONE).toInstant();
        // MA-287：窗口按**订单** created_at 划，split 只按订单集合取——跨月补缴（3 月的单
        // 4 月才建 split）归 3 月，与商户月账单同源。SQL JOIN 一条完成（2026-11-16 修正：
        // 原实现把整月订单 id 拉进内存再 IN，订单量大时撞绑定参数上限）。
        List<OrderRevenueSplit> splits = splitRepository.findByOrderCreatedAtBetween(from, to);
        List<MerchantSettlementBill> rows = buildRows(month, splits, Instant.now());
        // 促销让利展示行（按承担方拆分）：只落快照字段，不参与分账/实付计算
        applyPromotionDiscounts(rows, billRepository.sumPromotionDiscountByMerchant(from, to));

        // 第10轮批次3拍板：作废为永久墓碑。迟到 split 命中 VOIDED 行时不重建
        // PENDING、不覆盖墓碑，落异常卡待人工处置（调整单/线下结算），防作废后
        // 自动复活出账与作废理由脱钩。
        List<MerchantSettlementBill> voidedRows = billRepository.selectList(
                Wrappers.<MerchantSettlementBill>lambdaQuery()
                        .eq(MerchantSettlementBill::getPeriodMonth, month.atDay(1))
                        .eq(MerchantSettlementBill::getStatus, "VOIDED"));
        java.util.Set<String> voidedMerchants = voidedRows == null ? java.util.Set.of()
                : voidedRows.stream().map(MerchantSettlementBill::getMerchantId)
                        .collect(Collectors.toSet());
        int written = 0;
        for (MerchantSettlementBill row : rows) {
            if (voidedMerchants.contains(row.getMerchantId())) {
                log.warn("settlement bill VOIDED tombstone, late split not rebuilt merchant={} period={} merchantCents={}",
                        row.getMerchantId(), row.getPeriodMonth(), row.getMerchantCents());
                reportVoidedLateSplit(row);
                continue;
            }
            // 审计 §10#62：写入收口成一条原子 upsert（ON CONFLICT … WHERE status <> 'CONFIRMED'）：
            // ① 并发实例已插入同键行时不再抛 DuplicateKeyException——在 PostgreSQL 里那会把整个月
            //    事务打成 aborted，整月回滚、运营台只看到「本月没有账单」（静默不出账）；
            // ② CONFIRMED 行由 SQL 的 WHERE 冻结（F5：已对账事实不得回溯改金额，走调整单）。
            if (billRepository.upsertSnapshot(row) > 0) {
                written++;
            } else {
                log.warn("settlement bill CONFIRMED, skip rebuild override merchant={} period={}",
                        row.getMerchantId(), row.getPeriodMonth());
            }
        }

        deleteStaleRows(month, rows);
        log.info("settlement bill rebuilt month={} merchants={} window=[{}, {})", month, written, from, to);
        return written;
    }

    /** 本月已无有效 split 的商户结算单删除（重建即真相，避免退款冲正后账单残留虚高金额）。 */
    private void deleteStaleRows(YearMonth month, List<MerchantSettlementBill> currentRows) {
        Set<String> currentMerchantIds = currentRows.stream()
                .map(MerchantSettlementBill::getMerchantId)
                .collect(Collectors.toSet());
        List<MerchantSettlementBill> persisted = billRepository.selectList(Wrappers.<MerchantSettlementBill>lambdaQuery()
                .eq(MerchantSettlementBill::getPeriodMonth, month.atDay(1)));
        if (persisted == null) {
            return;
        }
        for (MerchantSettlementBill old : persisted) {
            if ("CONFIRMED".equalsIgnoreCase(old.getStatus())
                    || "VOIDED".equalsIgnoreCase(old.getStatus())) {
                // F5 已确认单不删；第10轮批次3：VOIDED 是永久墓碑，本月暂无 split
                // 也绝不删除——删掉后迟到 split 会重建 PENDING 使作废复活。
                continue;
            }
            if (old.getMerchantId() != null && !currentMerchantIds.contains(old.getMerchantId())) {
                billRepository.delete(Wrappers.<MerchantSettlementBill>lambdaQuery()
                        .eq(MerchantSettlementBill::getMerchantId, old.getMerchantId())
                        .eq(MerchantSettlementBill::getPeriodMonth, month.atDay(1))
                        .eq(MerchantSettlementBill::getStatus, "PENDING"));
                log.info("settlement bill stale row removed month={} merchant={}", month, old.getMerchantId());
            }
        }
    }

    /**
     * 人工确认月结单（PENDING → CONFIRMED，写 confirmed_at）。
     *
     * <p>审计 §10#63：全仓此前**没有任何 CONFIRMED 写入点**（只在重建时被读来冻结），
     * 于是 {@code merchant_settlement_bill_adjustment} 那条「仅 CONFIRMED 可建调整」的链路
     * 在应用内不可达——已对过账的月份无法签字，跨月退款也就无从调整。本方法补上唯一的写入点。</p>
     *
     * <p>为什么必须二次确认金额：确认后金额被冻结（重建不再刷新），只能走调整单。所以要求调用方
     * 回传<b>它看到的</b> merchantCents，与库里不一致说明期间被重建刷新过 → 409 让人重看，
     * 不允许「照着旧数字签字」。状态 CAS（WHERE status='PENDING'）挡住并发双确认。</p>
     *
     * @param expectedMerchantCents 前端展示的商户分成合计（二次确认用）
     */
    @Transactional
    public MerchantSettlementBill confirm(Long operatorId, String billNo, Long expectedMerchantCents) {
        permissionService.requirePermission(operatorId, "ops:merchant-withdraw:review");
        return confirmChecked(operatorId, billNo, expectedMerchantCents, "ops");
    }

    /**
     * 商户管理员确认月结单（2026-12-30 拍板：商户管理员确认结算单）。
     * 与运营确认共用同一状态机/CAS/账期锁/二次确认金额，差异仅入口闸：
     * 商户门户闸 + {@code merchant:settlements:view} + 商户管理员角色
     * （merchant/merchant_admin，财务/店长/店员/客服不可确认）+ 本商户 scope。
     * 已 CONFIRMED 幂等返回；异议处理中不可确认（见 doConfirm 守卫）。
     */
    @Transactional
    public MerchantSettlementBill confirmByMerchantAdmin(Long userId, String billNo,
                                                         Long expectedMerchantCents) {
        requireMerchantAdminAccess(userId);
        return confirmChecked(userId, billNo, expectedMerchantCents, "merchant_admin");
    }

    /** 异议回执：结算单状态/金额不变，exceptionId 为争议队列（异常卡）引用。 */
    public record ObjectionResult(String billNo, String status, String exceptionId,
                                  boolean alreadyOpen) {
    }

    /** 异议卡类型：复用已登记字典的 SETTLEMENT_ANOMALY（结算异常），不新增类型。 */
    static final String OBJECTION_EXCEPTION_TYPE = "SETTLEMENT_ANOMALY";

    static String objectionDedupScope(String billNo) {
        // CONCURRENCY: 本方法为纯函数产 dedup scope；调用方 objectByMerchantAdmin 持账期锁
        // withLock(settlementBillLockKey(period)) 后进 doObject，hasOpen+report 建卡在同锁内串行，
        // 同单并发异议只建一张卡；confirm 侧同锁同 scope 查 open 卡阻断定版。
        return "settle-objection:" + billNo;
    }

    /**
     * 商户管理员对月结单提出异议（2026-12-30 拍板：异议进争议队列、不自动改账）。
     *
     * <p>落点选运营异常/争议处置队列（{@code ops_exception}，与结算漂移卡同队列）
     * 而非消费者争议工单 {@code dispute_ticket}：后者绑购物会话、裁决链会动消费者
     * 退款，结算异议塞进去是死单。卡片带结算单号/商户/账期/金额快照/异议理由，
     * 运营核对后差异走既有月结调整单，本方法<b>不改结算单状态与任何金额</b>。</p>
     *
     * <p>幂等：同结算单已有未关闭异议卡时复用该卡（dedup=settle-objection:单号），
     * 不重复建卡，{@code alreadyOpen=true}，但每次异议都落审计（含理由原文）；
     * 卡被运营关闭后可再次提出。
     * PENDING 与 CONFIRMED 均可异议（已确认差异走调整单）；VOIDED 与未结束账期拒绝。</p>
     */
    @Transactional
    public ObjectionResult objectByMerchantAdmin(Long userId, String billNo, String reason) {
        requireMerchantAdminAccess(userId);
        if (billNo == null || billNo.isBlank()) {
            throw new ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "月结单号不能为空");
        }
        String safeReason = reason == null ? "" : reason.trim();
        if (safeReason.isEmpty()) {
            throw new ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "异议理由不能为空");
        }
        if (safeReason.length() > 500) {
            throw new ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST,
                    "异议理由不能超过 500 字");
        }
        if (opsExceptionService == null) {
            // fail-closed：争议队列未装配时明确失败，不静默吞掉异议让商户以为已提交。
            throw new ResponseStatusException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE,
                    "异议提交暂不可用，请稍后重试或联系运营");
        }
        MerchantSettlementBill bill = findBillOrThrow(billNo.trim());
        merchantScopeService.requireMerchantAccess(userId, bill.getMerchantId());
        if (bill.getPeriodMonth() == null) {
            throw new ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,
                    "月结单账期缺失，不可提出异议");
        }
        YearMonth period = YearMonth.from(bill.getPeriodMonth());
        requirePeriodEnded(period, "提出异议");
        // 与确认/重建共用账期锁：异议建卡与确认定版串行，防确认刚冻结、异议快照还写 PENDING。
        return withLock(settlementBillLockKey(period),
                () -> doObject(userId, billNo.trim(), safeReason, period));
    }

    private ObjectionResult doObject(Long userId, String billNo, String reason, YearMonth period) {
        MerchantSettlementBill bill = findBillOrThrow(billNo);
        if ("VOIDED".equalsIgnoreCase(bill.getStatus())) {
            throw new ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,
                    "月结单已作废，不可提出异议，请联系运营核对");
        }
        requirePeriodEnded(bill.getPeriodMonth() == null ? null
                : YearMonth.from(bill.getPeriodMonth()), "提出异议");
        String scope = objectionDedupScope(billNo);
        boolean alreadyOpen = opsExceptionService.hasOpen(OBJECTION_EXCEPTION_TYPE, scope);
        String detail = "billNo=" + billNo + " merchant=" + bill.getMerchantId()
                + " period=" + period + " status=" + bill.getStatus()
                + " orderCount=" + bill.getOrderCount()
                + " grossCents=" + bill.getGrossCents()
                + " platformCents=" + bill.getPlatformCents()
                + " merchantCents=" + bill.getMerchantCents()
                + " settledCents=" + bill.getSettledCents()
                + " pendingCents=" + bill.getPendingCents()
                + " 提出人userId=" + userId
                + " 异议理由：" + reason
                + "；不自动改账：请运营核对后差异走月结调整单，勿直接改原结算单行";
        var card = opsExceptionService.report(OBJECTION_EXCEPTION_TYPE, "HIGH",
                new OpsExceptionService.ExceptionReport.ExceptionRefs(null, null, null, null),
                scope, "商户结算单异议（待人工核对，勿自动改账）", detail);
        // 每次异议都落审计（含理由原文）：已有未关闭卡时 report 去重不更新卡面 detail，
        // 若审计也跳过，第二次异议理由被静默丢弃、运营无从核对新增诉求。
        auditService.appendLog(userId, "MERCHANT_SETTLEMENT_BILL_OBJECTION",
                "MERCHANT_SETTLEMENT_BILL", billNo,
                "period=" + period + ";merchant=" + bill.getMerchantId()
                        + ";merchantCents=" + bill.getMerchantCents()
                        + ";exceptionId=" + (card == null ? "" : card.exceptionId())
                        + ";alreadyOpen=" + alreadyOpen
                        + ";reason=" + reason);
        log.info("settlement bill objection bill={} merchant={} period={} user={} alreadyOpen={}",
                billNo, bill.getMerchantId(), period, userId, alreadyOpen);
        return new ObjectionResult(billNo, bill.getStatus(),
                card == null ? null : card.exceptionId(), alreadyOpen);
    }

    /** 商户管理员入口闸：门户闸 + 结算查看权限 + 管理员角色，任一缺失 fail-closed。 */
    private void requireMerchantAdminAccess(Long userId) {
        permissionService.requirePermission(userId, "merchant:settlements:view");
        if (merchantPortalGuard == null || merchantTeamAdminService == null) {
            throw new ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN,
                    "商户管理员校验暂不可用，请稍后重试");
        }
        merchantPortalGuard.requireAccess(userId);
        if (!merchantTeamAdminService.isMerchantAdmin(userId)) {
            throw new ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN,
                    "仅商户管理员可确认结算单或提出异议");
        }
    }

    private MerchantSettlementBill findBillOrThrow(String billNo) {
        return billRepository.selectList(Wrappers.<MerchantSettlementBill>lambdaQuery()
                .eq(MerchantSettlementBill::getBillNo, billNo))
                .stream().findFirst().orElseThrow(() -> new ResponseStatusException(
                        org.springframework.http.HttpStatus.NOT_FOUND, "月结单不存在"));
    }

    private MerchantSettlementBill confirmChecked(Long operatorId, String billNo,
                                                  Long expectedMerchantCents, String actor) {
        if (billNo == null || billNo.isBlank()) {
            throw new ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "月结单号不能为空");
        }
        if (expectedMerchantCents == null) {
            throw new ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST,
                    "缺少二次确认金额（请带上当前商户分成合计）");
        }
        MerchantSettlementBill bill = billRepository.selectList(Wrappers.<MerchantSettlementBill>lambdaQuery()
                .eq(MerchantSettlementBill::getBillNo, billNo.trim()))
                .stream().findFirst().orElseThrow(() -> new ResponseStatusException(
                        org.springframework.http.HttpStatus.NOT_FOUND, "月结单不存在"));
        merchantScopeService.requireMerchantAccess(operatorId, bill.getMerchantId());
        if ("CONFIRMED".equalsIgnoreCase(bill.getStatus())) {
            // 幂等回放也核二次确认金额：金额不一致不是重放，静默返回会让调用方
            // 以为自己确认的是另一个数字（不重复写 confirmedAt/审计）。
            if (bill.getMerchantCents() != expectedMerchantCents) {
                throw new ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,
                        "月结单已确认金额为 " + bill.getMerchantCents()
                                + " 分，与本次确认金额不一致，请刷新核对");
            }
            return bill;
        }
        if ("VOIDED".equalsIgnoreCase(bill.getStatus())) {
            throw new ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,
                    "月结单已作废，不可确认");
        }
        if (bill.getPeriodMonth() == null) {
            throw new ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,
                    "月结单账期缺失，不可确认");
        }
        YearMonth period = YearMonth.from(bill.getPeriodMonth());
        // 未到月末不得定版：本月滚动快照确认后金额冻结，剩余天数分账进不了单（错单）。
        requirePeriodEnded(period, "确认定版");
        return withLock(settlementBillLockKey(period), () -> doConfirm(operatorId, billNo.trim(),
                expectedMerchantCents, period, actor));
    }

    private MerchantSettlementBill doConfirm(Long operatorId, String billNo, long expectedMerchantCents,
                                             YearMonth period, String actor) {
        MerchantSettlementBill bill = billRepository.selectList(Wrappers.<MerchantSettlementBill>lambdaQuery()
                .eq(MerchantSettlementBill::getBillNo, billNo))
                .stream().findFirst().orElseThrow(() -> new ResponseStatusException(
                        org.springframework.http.HttpStatus.NOT_FOUND, "月结单不存在"));
        if ("CONFIRMED".equalsIgnoreCase(bill.getStatus())) {
            if (bill.getMerchantCents() != expectedMerchantCents) {
                throw new ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,
                        "月结单已确认金额为 " + bill.getMerchantCents()
                                + " 分，与本次确认金额不一致，请刷新核对");
            }
            return bill;
        }
        // 锁内按重读行再验账期：防锁外读到的账期与锁内行不一致时串单定版。
        requirePeriodEnded(bill.getPeriodMonth() == null ? null
                : YearMonth.from(bill.getPeriodMonth()), "确认定版");
        if (bill.getMerchantCents() != expectedMerchantCents) {
            throw new ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,
                    "月结金额已变动（当前商户分成 " + bill.getMerchantCents() + " 分），请刷新后重新确认");
        }
        // 异议处理中不可定版（运营/商户两入口同守）：先由运营核对关闭异议卡，
        // 再确认或走调整单，防「异议未决金额先冻结」的矛盾状态。
        // 异议守卫 fail-closed：争议队列未装配时无法证明无未决异议，拒绝定版
        // （与 objectByMerchantAdmin 未装配即 503 同口径，不静默放行冻结金额）。
        if (opsExceptionService == null) {
            throw new ResponseStatusException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE,
                    "异议状态校验暂不可用，暂不可确认月结单，请稍后重试");
        }
        if (opsExceptionService.hasOpen(
                OBJECTION_EXCEPTION_TYPE, objectionDedupScope(billNo))) {
            throw new ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,
                    "该月结单异议处理中，暂不可确认；请等待平台核对结果");
        }
        // 🔴 P0-1（2026-12-31）：此前用 new MerchantSettlementBill() 仅 set 状态/时间的 patch
        // 走 MP update(entity, wrapper)，实体金额/单数为 primitive（new 默认 0），非空更新会把
        // gross/platform/merchant/order_count 等列一律写成 0 且不可恢复。确认只允许改
        // status/confirmed_at 两个目标列，金额与单数一律不碰（用 UpdateWrapper 显式 set）。
        // CONCURRENCY: 调用方 confirmChecked 持账期分布式锁
        // withLock(settlementBillLockKey(period))（tryLock + 事务完成才释放）后进 doConfirm，
        // 与异议建卡/重建/作废同锁串行；本 UPDATE 再带状态+金额 CAS
        // （WHERE merchant_id/period_month/status='PENDING'/merchant_cents=expected），
        // 锁租约失效或重建插队时 0 行 → 409，不照旧数字定版。
        int updated = billRepository.update(null, new UpdateWrapper<MerchantSettlementBill>()
                .set("status", "CONFIRMED")
                .set("confirmed_at", Instant.now())
                .eq("merchant_id", bill.getMerchantId())
                .eq("period_month", bill.getPeriodMonth())
                // 状态 CAS：并发确认/重建插队时只有一方能改（wrapper 仅作 WHERE）
                .eq("status", "PENDING")
                // 金额 CAS：二次确认金额进 WHERE，锁租约失效/重建插队改额时 0 行→409，
                // 不允许照着已被刷新掉的旧数字签字（读后校验与 UPDATE 之间无窗口）。
                .eq("merchant_cents", expectedMerchantCents));
        if (updated <= 0) {
            throw new ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,
                    "月结单已被并发确认或重建，请刷新后重试");
        }
        auditService.appendLog(operatorId, "MERCHANT_SETTLEMENT_BILL_CONFIRM", "MERCHANT_SETTLEMENT_BILL",
                billNo, "period=" + period + ";merchant=" + bill.getMerchantId()
                        + ";merchantCents=" + bill.getMerchantCents() + ";actor=" + actor);
        log.info("settlement bill confirmed bill={} merchant={} period={} operator={}",
                billNo, bill.getMerchantId(), period, operatorId);
        return billRepository.selectList(Wrappers.<MerchantSettlementBill>lambdaQuery()
                .eq(MerchantSettlementBill::getBillNo, billNo))
                .stream().findFirst().orElse(bill);
    }

    /**
     * 批次2 结算单作废（void）：仅 PENDING 可作废，理由必填。
     * CONFIRMED 已签字冻结不可作废（差异走调整单）；作废后重建 upsert 不再覆盖
     * （mapper WHERE 排除 VOIDED），该商户该账期不再自动出账。
     * 与确认/重建共用账期锁 + 状态 CAS。
     */
    @Transactional
    public MerchantSettlementBill voidBill(Long operatorId, String billNo, String reason) {
        permissionService.requirePermission(operatorId, "ops:merchant-withdraw:review");
        if (billNo == null || billNo.isBlank()) {
            throw new ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "月结单号不能为空");
        }
        if (reason == null || reason.isBlank()) {
            throw new ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "作废理由不能为空");
        }
        MerchantSettlementBill bill = billRepository.selectList(Wrappers.<MerchantSettlementBill>lambdaQuery()
                .eq(MerchantSettlementBill::getBillNo, billNo.trim()))
                .stream().findFirst().orElseThrow(() -> new ResponseStatusException(
                        org.springframework.http.HttpStatus.NOT_FOUND, "月结单不存在"));
        merchantScopeService.requireMerchantAccess(operatorId, bill.getMerchantId());
        if ("VOIDED".equalsIgnoreCase(bill.getStatus())) {
            return bill;
        }
        if ("CONFIRMED".equalsIgnoreCase(bill.getStatus())) {
            throw new ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,
                    "已确认月结单不可作废，差异请走月结调整单");
        }
        if (bill.getPeriodMonth() == null) {
            throw new ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,
                    "月结单账期缺失，不可作废");
        }
        YearMonth period = YearMonth.from(bill.getPeriodMonth());
        // 未到月末不得作废：VOIDED 永久墓碑会挡住本月剩余天数自动出账（错单）。
        requirePeriodEnded(period, "作废");
        return withLock(settlementBillLockKey(period), () -> {
            MerchantSettlementBill current = billRepository.selectList(
                    Wrappers.<MerchantSettlementBill>lambdaQuery()
                            .eq(MerchantSettlementBill::getBillNo, billNo.trim()))
                    .stream().findFirst().orElseThrow(() -> new ResponseStatusException(
                            org.springframework.http.HttpStatus.NOT_FOUND, "月结单不存在"));
            if ("VOIDED".equalsIgnoreCase(current.getStatus())) {
                return current;
            }
            // 锁内按重读行再验账期（同 confirm，防串单）。
            requirePeriodEnded(current.getPeriodMonth() == null ? null
                    : YearMonth.from(current.getPeriodMonth()), "作废");
            // 同 P0-1：作废同样只能改 status（primitive 实体 patch 会把金额/单数清零）。
            int updated = billRepository.update(null, new UpdateWrapper<MerchantSettlementBill>()
                    .set("status", "VOIDED")
                    .eq("merchant_id", current.getMerchantId())
                    .eq("period_month", current.getPeriodMonth())
                    .eq("status", "PENDING"));
            if (updated <= 0) {
                throw new ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,
                        "月结单状态已变更（可能已确认），请刷新后重试");
            }
            auditService.appendLog(operatorId, "MERCHANT_SETTLEMENT_BILL_VOID",
                    "MERCHANT_SETTLEMENT_BILL", billNo.trim(),
                    "period=" + period + ";merchant=" + current.getMerchantId()
                            + ";merchantCents=" + current.getMerchantCents()
                            + ";reason=" + reason.trim());
            return billRepository.selectList(Wrappers.<MerchantSettlementBill>lambdaQuery()
                    .eq(MerchantSettlementBill::getBillNo, billNo.trim()))
                    .stream().findFirst().orElse(current);
        });
    }

    /** 与重建/调整单共用同一把账期锁；事务提交后才释放（避免「提交前解锁」读到未提交状态）。 */
    private <T> T withLock(String lockKey, java.util.function.Supplier<T> action) {
        if (!distributedLockService.tryLock(lockKey, LOCK_LEASE_SECONDS, 5)) {
            throw new ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,
                    "该账期正在重建/确认，请稍后重试");
        }
        if (TransactionSynchronizationManager.isActualTransactionActive()
                && TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    distributedLockService.unlockImmediately(lockKey);
                }
            });
            return action.get();
        }
        try {
            return action.get();
        } finally {
            distributedLockService.unlock(lockKey);
        }
    }

    /**
     * #4（2026-12-10）：重建窗口 = 本月 + 最近 {@code extraMonths} 个「仍存在未确认账单」的账期。
     *
     * <p>原调度写死「上月 + 本月」：某账期一旦滑出窗口就不再重算，而该月可能还有 PENDING 账单
     * —— 之后迟到落账的 split（延迟插入，或 PENDING_SETTLE→MERCHANT_CREDITED 的状态变更）
     * 永远吸收不进去，{@code settled_cents} 停旧值、{@code pending_cents} 永久虚高。
     * 改判据为「该月还有未确认单就继续重算」，不按自然月硬砍。</p>
     *
     * <p>全 CONFIRMED 的月份跳过（重建对它本就 0 行、无副作用），但**继续往前找**更早的未确认月；
     * 最多探测 {@link #MAX_REBUILD_WINDOW_MONTHS} 个月，避免脏数据把任务拖成全量扫。</p>
     */
    public List<YearMonth> rebuildWindowMonths(int extraMonths) {
        YearMonth current = YearMonth.now(ZONE);
        List<YearMonth> months = new ArrayList<>();
        months.add(current);
        int remaining = Math.max(0, extraMonths);
        for (int i = 1; i <= MAX_REBUILD_WINDOW_MONTHS && remaining > 0; i++) {
            YearMonth candidate = current.minusMonths(i);
            if (!billRepository.existsUnconfirmedByPeriod(candidate.atDay(1))) {
                continue;
            }
            months.add(candidate);
            remaining--;
        }
        return months;
    }

    /**
     * #4（2026-12-10）：已确认账期的迟到分账检测。
     *
     * <p>CONFIRMED 账单金额被冻结（{@code upsertSnapshot} 的 {@code WHERE status <> 'CONFIRMED'}），
     * 重建不会刷新它。若该月之后仍有分账落账/状态变更，账单与源头就会永久分叉 —— 钱在分账与钱包层
     * 是对的，账单口径是错的。这里对窗口内已确认账期做一次**只读重算**并与库中账单比对，
     * 差异落 {@code ops_exception}（type=SETTLEMENT_LATE_SPLIT，dedup=settle:商户:账期），
     * 由运营按既有「月结调整单」通道补差，**绝不改动已确认行**（F5 冻结语义）。</p>
     *
     * <p>为什么不用 split 的更新时间做判据：{@code order_revenue_split} 没有 {@code updated_at}
     * 列（建表 V15 只有 created_at，后续 V17/V34/V203 也未加），只有 {@code created_at} 可用，
     * 那只能覆盖「延迟插入」而漏掉「状态迟到变更」。重算对比两种都覆盖。</p>
     *
     * @return 上报的 (商户, 账期) 差异数
     */
    public int detectConfirmedBillDrift(int extraMonths) {
        int reported = 0;
        // 🔴 不能复用 rebuildWindowMonths：那个窗口刻意**排除**全确认月（重建它们无意义），
        // 而全确认月恰恰是本检测的唯一对象 —— 复用会让检测形同虚设（此坑在实现时踩过）。
        YearMonth current = YearMonth.now(ZONE);
        int span = Math.min(Math.max(0, extraMonths) + 1, MAX_REBUILD_WINDOW_MONTHS);
        for (int offset = 0; offset < span; offset++) {
            YearMonth month = current.minusMonths(offset);
            List<MerchantSettlementBill> confirmed = billRepository.listConfirmedByPeriod(month.atDay(1));
            if (confirmed.isEmpty()) {
                continue;
            }
            Instant from = month.atDay(1).atStartOfDay(ZONE).toInstant();
            Instant to = month.plusMonths(1).atDay(1).atStartOfDay(ZONE).toInstant();
            List<OrderRevenueSplit> splits = splitRepository.findByOrderCreatedAtBetween(from, to);
            Map<String, MerchantSettlementBill> expected = new LinkedHashMap<>();
            for (MerchantSettlementBill row : buildRows(month, splits, Instant.now())) {
                expected.put(row.getMerchantId(), row);
            }
            for (MerchantSettlementBill bill : confirmed) {
                MerchantSettlementBill recomputed = expected.get(bill.getMerchantId());
                if (!drifted(bill, recomputed)) {
                    continue;
                }
                reported++;
                // 只有「已结算」列不同 ≠ 迟到分账：旧账单快照按旧判据（只认 SUCCESS）生成，
                // 而现口径把 LEDGER_ONLY/SETTLED 也算已入账（MA-580 同批口径修正）⇒ 存量确认单
                // 首跑必然出现 settled 0→正的差异。这不是源头多出的钱，不能按「差额走月结调整单」
                // 让运营做一笔并不存在的调账（2026-12-11 审阅 P1）。
                boolean settledOnly = !amountsDiffer(bill, recomputed);
                log.warn("settlement bill drift after CONFIRMED merchant={} period={} billMerchant={} recomputed={} settledOnly={}",
                        bill.getMerchantId(), bill.getPeriodMonth(), bill.getMerchantCents(),
                        recomputed == null ? "none" : recomputed.getMerchantCents(), settledOnly);
                reportDrift(bill, recomputed, settledOnly);
            }
        }
        if (reported > 0) {
            log.warn("settlement bill drift detected count={} windowExtra={}", reported, extraMonths);
        }
        return reported;
    }

    private static boolean drifted(MerchantSettlementBill bill, MerchantSettlementBill recomputed) {
        if (recomputed == null) {
            // 该月已无任何有效 split（全额冲正）：账单还挂着金额，属漂移
            return bill.getOrderCount() != 0 || bill.getGrossCents() != 0 || bill.getMerchantCents() != 0;
        }
        return bill.getOrderCount() != recomputed.getOrderCount()
                || bill.getGrossCents() != recomputed.getGrossCents()
                || bill.getMerchantCents() != recomputed.getMerchantCents()
                || bill.getSettledCents() != recomputed.getSettledCents();
    }

    /** 发生额（笔数/毛额/商户额）是否不同；只差 settled 时属口径回填，不是迟到分账。 */
    private static boolean amountsDiffer(MerchantSettlementBill bill, MerchantSettlementBill recomputed) {
        if (recomputed == null) {
            return true;
        }
        return bill.getOrderCount() != recomputed.getOrderCount()
                || bill.getGrossCents() != recomputed.getGrossCents()
                || bill.getMerchantCents() != recomputed.getMerchantCents();
    }

    /** 作废墓碑命中迟到分账：不重建 PENDING，落异常卡待人工（复用 SETTLEMENT_LATE_SPLIT 类型字典）。 */
    private void reportVoidedLateSplit(MerchantSettlementBill recomputed) {
        if (opsExceptionService == null) {
            return;
        }
        String scope = "settle-voided:" + recomputed.getMerchantId() + ":" + recomputed.getPeriodMonth();
        String detail = "merchant=" + recomputed.getMerchantId()
                + " period=" + recomputed.getPeriodMonth()
                + " 月结单已作废（永久墓碑），迟到分账重算[笔数=" + recomputed.getOrderCount()
                + " 毛额=" + recomputed.getGrossCents()
                + " 商户=" + recomputed.getMerchantCents()
                + " 已结算=" + recomputed.getSettledCents()
                + "]未重建 PENDING；请人工核对作废理由后走月结调整单/线下结算，勿改原行";
        try {
            opsExceptionService.report("SETTLEMENT_LATE_SPLIT", "HIGH",
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(null, null, null, null),
                    scope, "已作废月结单命中迟到分账（墓碑不重建，待人工）", detail);
        } catch (Exception e) {
            log.warn("ops exception report failed for voided settlement merchant={} period={}",
                    recomputed.getMerchantId(), recomputed.getPeriodMonth(), e);
        }
    }

    private void reportDrift(MerchantSettlementBill bill, MerchantSettlementBill recomputed, boolean settledOnly) {
        if (opsExceptionService == null) {
            return;
        }
        String scope = "settle:" + bill.getMerchantId() + ":" + bill.getPeriodMonth();
        String detail = "merchant=" + bill.getMerchantId() + " period=" + bill.getPeriodMonth()
                + " 账单[笔数=" + bill.getOrderCount() + " 毛额=" + bill.getGrossCents()
                + " 商户=" + bill.getMerchantCents() + " 已结算=" + bill.getSettledCents() + "]"
                + " 重算[" + (recomputed == null ? "无有效分账"
                        : "笔数=" + recomputed.getOrderCount() + " 毛额=" + recomputed.getGrossCents()
                                + " 商户=" + recomputed.getMerchantCents()
                                + " 已结算=" + recomputed.getSettledCents()) + "]";
        // 口径回填 vs 真·迟到分账：两者的处置动作完全不同，必须分开报（severity + 文案）。
        // 复用 SETTLEMENT_LATE_SPLIT 类型是为了不动 ops 异常类型字典与运营既有筛选口径
        //（新增类型要走 check:exception-type-dict），用 severity=LOW + 标题/详情区分。
        String title = settledOnly
                ? "已确认账单的已结算金额与现口径不一致（口径回填，非迟到分账）"
                : "已确认月结单与源头重算不一致（迟到分账）";
        detail += settledOnly
                ? "；仅「已结算」列不同：旧账单快照按旧判据（只认 SUCCESS）生成，现口径含"
                        + " LEDGER_ONLY/SETTLED，属口径回填，无需月结调整单；发生额未变，"
                        + "如需精确可重算 settled 快照（勿改原行）"
                : "；金额以已确认账单为准，差额须走月结调整单（勿改原行）";
        try {
            opsExceptionService.report("SETTLEMENT_LATE_SPLIT", settledOnly ? "LOW" : "HIGH",
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(null, null, null, null),
                    scope, title, detail);
        } catch (Exception e) {
            log.warn("ops exception report failed for settlement bill drift merchant={} period={}",
                    bill.getMerchantId(), bill.getPeriodMonth(), e);
        }
    }

    /**
     * 纯函数：把账期月窗口内的 split 按商户聚合为结算单行（未持久化）。
     * 口径见类注释；包级可见供纯逻辑单测直接钉住。
     */
    /**
     * 把让利汇总合并进账单行（纯函数，单测钉口径）。汇总里有、账单行里没有的商户
     * （当期无有效分账）不新建账单行——账单存在性仍由分账决定；商户份额 = 合计 − 平台份额，
     * 平台份额钳制在 [0, 合计] 内防脏数据拆出负数。
     */
    static void applyPromotionDiscounts(List<MerchantSettlementBill> rows,
                                        List<Map<String, Object>> discountSums) {
        if (rows == null || discountSums == null || discountSums.isEmpty()) {
            return;
        }
        Map<String, Map<String, Object>> byMerchant = new LinkedHashMap<>();
        for (Map<String, Object> sum : discountSums) {
            Object merchantId = sum.get("merchant_id");
            if (merchantId != null) {
                byMerchant.put(merchantId.toString(), sum);
            }
        }
        for (MerchantSettlementBill row : rows) {
            Map<String, Object> sum = byMerchant.get(row.getMerchantId());
            if (sum == null) {
                continue;
            }
            long total = Math.max(0, asLong(sum.get("promotion_discount_cents")));
            long platform = Math.min(total,
                    Math.max(0, asLong(sum.get("platform_promotion_discount_cents"))));
            row.setPromotionDiscountCents(total);
            row.setPlatformPromotionDiscountCents(platform);
            row.setMerchantPromotionDiscountCents(total - platform);
        }
    }

    private static long asLong(Object v) {
        return v instanceof Number n ? n.longValue() : 0L;
    }

    static List<MerchantSettlementBill> buildRows(YearMonth month,
                                                  List<OrderRevenueSplit> splits,
                                                  Instant computedAt) {
        // 0=count, 1=gross, 2=platform, 3=merchant, 4=settled, 5=pending, 6=failed
        Map<String, long[]> agg = new LinkedHashMap<>();
        for (OrderRevenueSplit s : splits) {
            String merchantId = s.getMerchantId();
            if (merchantId == null || merchantId.isBlank() || isReversed(s.getStatus())) {
                continue;
            }
            long[] a = agg.computeIfAbsent(merchantId, k -> new long[7]);
            a[0]++;
            a[1] += s.getGrossCents();
            a[2] += s.getPlatformCents();
            a[3] += s.getMerchantCents();
            // 2026-12-09 复审 #7：原实现只认字面量 "SUCCESS"，而全仓没有任何地方写入 SUCCESS
            //（微信 FINISHED 映射为 WECHAT_SUBMITTED，零抽成走 LEDGER_ONLY），
            // 于是 settled_cents 结构性恒 0：资金日账单说「已入账」、月结单说「已结算 0」。
            // 改用 RevenueSplitStatuses.MERCHANT_CREDITED（SUCCESS/SETTLED/LEDGER_ONLY，口径单源）。
            String splitStatus = s.getStatus() == null ? ""
                    : s.getStatus().toUpperCase(java.util.Locale.ROOT);
            if (com.aicabinet.trade.domain.RevenueSplitStatuses.MERCHANT_CREDITED.contains(splitStatus)) {
                a[4] += s.getMerchantCents();
            } else if (com.aicabinet.trade.domain.RevenueSplitStatuses.PENDING_SETTLE.contains(splitStatus)) {
                // 失败态既不进已结算也不进待结算，只进失败笔数 —— 与 OrderRevenueSplitMapper.xml
                // 的 c5/c6/c7 同口径。原先失败金额混进待结算：同一笔钱既显示「待结算」又计入
                // 「失败笔数」，待结算虚高且这笔钱永不到账。gross/platform/merchant 仍是发生额口径。
                a[5] += s.getMerchantCents();
            }
            if (com.aicabinet.trade.domain.RevenueSplitStatuses.FAILED_SETTLE.contains(splitStatus)) {
                a[6]++;
            }
        }
        List<MerchantSettlementBill> rows = new ArrayList<>(agg.size());
        for (Map.Entry<String, long[]> e : agg.entrySet()) {
            MerchantSettlementBill row = new MerchantSettlementBill();
            row.setMerchantId(e.getKey());
            row.setPeriodMonth(month.atDay(1));
            row.setBillNo(buildBillNo(month, e.getKey()));
            row.setOrderCount((int) e.getValue()[0]);
            row.setGrossCents(e.getValue()[1]);
            row.setPlatformCents(e.getValue()[2]);
            row.setMerchantCents(e.getValue()[3]);
            row.setSettledCents(e.getValue()[4]);
            row.setPendingCents(e.getValue()[5]);
            row.setFailedCount((int) e.getValue()[6]);
            row.setComputedAt(computedAt);
            rows.add(row);
        }
        return rows;
    }
}
