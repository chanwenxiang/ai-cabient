package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.MerchantSettlementBill;
import com.aicabinet.trade.domain.OrderRevenueSplit;
import com.aicabinet.trade.mapper.MerchantSettlementBillMapper;
import com.aicabinet.trade.mapper.OrderRevenueSplitMapper;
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
     * 重建某账期月的全部商户结算单（幂等，整月覆盖）。
     *
     * @return 写入行数（insert + update，不含删除的陈旧行）
     */
    @Transactional
    public int rebuildMonth(YearMonth month) {
        String lockKey = settlementBillLockKey(month);
        if (!distributedLockService.tryLock(lockKey, LOCK_LEASE_SECONDS, 5)) {
            log.warn("settlement bill rebuild lock busy month={}", month);
            return 0;
        }
        // 审计 §10#62：租约到期前持续续租（否则长任务被第二实例接管 → 双跑重复出账）。
        java.util.concurrent.ScheduledFuture<?> heartbeat =
                rebuildLockHeartbeat.start(lockKey, Thread.currentThread().getId());
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    rebuildLockHeartbeat.stop(heartbeat);
                    distributedLockService.unlock(lockKey);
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

        int written = 0;
        for (MerchantSettlementBill row : rows) {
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
        for (MerchantSettlementBill old : persisted) {
            if ("CONFIRMED".equalsIgnoreCase(old.getStatus())) {
                // F5：已确认的单不因「本月无 split」被删——那会把已对账事实整行抹掉。
                continue;
            }
            if (old.getMerchantId() != null && !currentMerchantIds.contains(old.getMerchantId())) {
                billRepository.delete(Wrappers.<MerchantSettlementBill>lambdaQuery()
                        .eq(MerchantSettlementBill::getMerchantId, old.getMerchantId())
                        .eq(MerchantSettlementBill::getPeriodMonth, month.atDay(1)));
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
            return bill; // 幂等：已确认直接返回（不重复写 confirmedAt/审计）
        }
        YearMonth period = YearMonth.from(bill.getPeriodMonth());
        return withLock(settlementBillLockKey(period), () -> doConfirm(operatorId, billNo.trim(),
                expectedMerchantCents, period));
    }

    private MerchantSettlementBill doConfirm(Long operatorId, String billNo, long expectedMerchantCents,
                                             YearMonth period) {
        MerchantSettlementBill bill = billRepository.selectList(Wrappers.<MerchantSettlementBill>lambdaQuery()
                .eq(MerchantSettlementBill::getBillNo, billNo))
                .stream().findFirst().orElseThrow(() -> new ResponseStatusException(
                        org.springframework.http.HttpStatus.NOT_FOUND, "月结单不存在"));
        if ("CONFIRMED".equalsIgnoreCase(bill.getStatus())) {
            return bill;
        }
        if (bill.getMerchantCents() != expectedMerchantCents) {
            throw new ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,
                    "月结金额已变动（当前商户分成 " + bill.getMerchantCents() + " 分），请刷新后重新确认");
        }
        MerchantSettlementBill patch = new MerchantSettlementBill();
        patch.setStatus("CONFIRMED");
        patch.setConfirmedAt(Instant.now());
        int updated = billRepository.update(patch, Wrappers.<MerchantSettlementBill>lambdaQuery()
                .eq(MerchantSettlementBill::getMerchantId, bill.getMerchantId())
                .eq(MerchantSettlementBill::getPeriodMonth, bill.getPeriodMonth())
                // 状态 CAS：并发确认/重建插队时只有一方能改（MyBatis-Plus 的 wrapper 仅作 WHERE）
                .eq(MerchantSettlementBill::getStatus, "PENDING"));
        if (updated <= 0) {
            throw new ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,
                    "月结单已被并发确认或重建，请刷新后重试");
        }
        auditService.appendLog(operatorId, "MERCHANT_SETTLEMENT_BILL_CONFIRM", "MERCHANT_SETTLEMENT_BILL",
                billNo, "period=" + period + ";merchant=" + bill.getMerchantId()
                        + ";merchantCents=" + bill.getMerchantCents());
        log.info("settlement bill confirmed bill={} merchant={} period={} operator={}",
                billNo, bill.getMerchantId(), period, operatorId);
        return billRepository.selectList(Wrappers.<MerchantSettlementBill>lambdaQuery()
                .eq(MerchantSettlementBill::getBillNo, billNo))
                .stream().findFirst().orElse(bill);
    }

    /** 与重建/调整单共用同一把账期锁；事务提交后才释放（避免「提交前解锁」读到未提交状态）。 */
    private <T> T withLock(String lockKey, java.util.function.Supplier<T> action) {
        if (!distributedLockService.tryLock(lockKey, LOCK_LEASE_SECONDS, 5)) {
            throw new ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,
                    "该账期正在重建/确认，请稍后重试");
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    distributedLockService.unlock(lockKey);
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
     * 纯函数：把账期月窗口内的 split 按商户聚合为结算单行（未持久化）。
     * 口径见类注释；包级可见供纯逻辑单测直接钉住。
     */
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
            if ("SUCCESS".equalsIgnoreCase(s.getStatus())) {
                a[4] += s.getMerchantCents();
            } else {
                a[5] += s.getMerchantCents();
            }
            if ("WECHAT_FAILED".equalsIgnoreCase(s.getStatus()) || "FAILED".equalsIgnoreCase(s.getStatus())) {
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
