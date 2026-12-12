package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.OrderRevenueSplit;
import com.aicabinet.trade.mapper.OrderRevenueSplitMapper;
import com.aicabinet.trade.service.wallet.WalletMutationOutcome;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.format.DateTimeFormatter;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 分账冲回欠账重放（2026-12-02，外部审查 P2 修复；同日二审 P0 修正）。
 *
 * <p><b>背景</b>：WA-060/WA-061 起，退款冲回撞提现冻结时不再裸扣击穿，而是把欠账
 * 持久化到 {@code wallet_reversal_pending_cents}（部分退累加差额、全退按
 * 「剩余分成+待冲回」），转 failureReason + 告警人工跟进。此前唯一自动消化点是
 * 之后再发生<b>全额退款</b>——订单不再全退，欠账永久挂着且无人重放。</p>
 *
 * <p><b>本任务</b>：每 30 分钟扫描 {@code wallet_reversal_pending_cents > 0} 的分账行，
 * 每行在一个独立事务里完成「锁行 → 扣款 → 清账」（二审 P0 修正）：</p>
 * <ul>
 *   <li>{@code FOR UPDATE} 锁分账行，杜绝与全额退款冲正并发双扣；</li>
 *   <li>钱包引擎 {@code debitIfAbsentGuarded} 事务传播 REQUIRED，与清账同事务——
 *       任一失败整体回滚，不存在「扣款已提交、清账失败」的中间态（首版 {@code set(null)}
 *       撞 V537 NOT NULL 约束会引发每 30 分钟重复扣款，已改 {@code set(0L)}）；</li>
 *   <li>守卫语义不变：冻结未释放时 FROZEN_DEFERRED 不动账、欠账原样保留、下轮再试；</li>
 *   <li>{@code tryBegin}/{@code finish} 配对落执行记录（RiskAutoDisposition 同模式）。</li>
 * </ul>
 */
@Service
public class SplitReversalReplayScheduler {

    private static final Logger log = LoggerFactory.getLogger(SplitReversalReplayScheduler.class);
    static final String TASK_KEY = "split-reversal-replay";
    private static final int BATCH_LIMIT = 50;
    private static final DateTimeFormatter ROUND_FMT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    /**
     * 同一 split 连续撞提现冻结的告警阈值（2026-12-12）：本任务每 30 分钟一轮，
     * 连续 3 轮（≈1.5 小时）冻结仍未释放就不再是「等一等」，必须人工介入。
     */
    private static final int FROZEN_STREAK_ALERT_THRESHOLD = 3;

    private final OrderRevenueSplitMapper splitRepository;
    private final MerchantWalletService merchantWalletService;
    private final ScheduledTaskService taskService;
    private final OpsExceptionService opsExceptionService;
    private final SplitReversalReplayScheduler self;
    /**
     * 轮转游标：上一轮扫到的最后一个 split_id。旧实现固定「按 split_id 升序取前 50」，
     * 撞冻结的行（FROZEN，欠账原样保留、下轮再试）永远占着结果集前部，累计 ≥50 行后
     * split_id 更大的欠账每轮都扫不到、永久挂账而任务仍记 SUCCESS。
     */
    private final AtomicReference<String> rotationCursor = new AtomicReference<>();
    /** 连续 FROZEN 计数（进程内；持久化需加列，见交付说明）。 */
    private final Map<String, Integer> frozenStreaks = new ConcurrentHashMap<>();

    public SplitReversalReplayScheduler(OrderRevenueSplitMapper splitRepository,
                                        MerchantWalletService merchantWalletService,
                                        ScheduledTaskService taskService,
                                        OpsExceptionService opsExceptionService,
                                        @Lazy SplitReversalReplayScheduler self) {
        this.splitRepository = splitRepository;
        this.merchantWalletService = merchantWalletService;
        this.taskService = taskService;
        this.opsExceptionService = opsExceptionService;
        // @Transactional 需经代理调用（同类自调用不走代理），项目惯例：@Lazy 注入自身代理
        this.self = self;
    }

    @Scheduled(fixedDelayString = "${aicabinet.split.reversal-replay-ms:1800000}", initialDelay = 180_000)
    public void replayDeferredReversals() {
        long startNanos = System.nanoTime();
        if (!taskService.tryBegin(TASK_KEY, 600)) {
            return;
        }
        try {
            List<OrderRevenueSplit> pendingSplits = scanRotating();
            if (pendingSplits.isEmpty()) {
                taskService.finish(TASK_KEY, "SUCCESS", "无待冲回欠账", startNanos);
                return;
            }
            String roundStamp = ROUND_FMT.format(ZonedDateTime.now(ZoneId.of("Asia/Shanghai")));
            int replayed = 0;
            int stillFrozen = 0;
            int failed = 0;
            for (OrderRevenueSplit scan : pendingSplits) {
                // 2026-12-02（三审 P2）：单行失败必须隔离——某行商户钱包正被提现持锁（5s 超时抛 409）
                // 时，原实现整轮中断记 FAILED，后排欠账本轮全跳过再等 30 分钟。
                try {
                    String outcome = self.replayOne(scan.getSplitId(), roundStamp);
                    if ("REPLAYED".equals(outcome)) {
                        replayed++;
                        frozenStreaks.remove(scan.getSplitId());
                    } else if ("FROZEN".equals(outcome)) {
                        stillFrozen++;
                        alertIfFrozenTooLong(scan);
                    } else {
                        // SKIP：欠账已被并发方清零，不再计入冻结 streak
                        frozenStreaks.remove(scan.getSplitId());
                    }
                } catch (Exception e) {
                    failed++;
                    log.warn("单行冲回重放失败（隔离，下轮再试） splitId={} err={}",
                            scan.getSplitId(), e.toString());
                }
            }
            log.info("分账冲回欠账重放轮次完成：扫描={} 重放成功={} 仍撞冻结={} 行失败={}",
                    pendingSplits.size(), replayed, stillFrozen, failed);
            taskService.finish(TASK_KEY, failed > 0 ? "FAILED" : "SUCCESS",
                    "扫描=" + pendingSplits.size() + " 重放成功=" + replayed + " 仍撞冻结=" + stillFrozen
                            + " 行失败=" + failed,
                    startNanos);
        } catch (Exception e) {
            log.error("分账冲回欠账重放轮次失败", e);
            taskService.finish(TASK_KEY, "FAILED", e.getMessage(), startNanos);
        }
    }

    /**
     * 轮转取数（2026-12-12）：按「上一轮扫到的最后一个 split_id 之后」续扫，扫到队尾再回绕到队首。
     *
     * <p>旧实现每轮都从最小的 split_id 取前 50 行，而撞提现冻结的行 FROZEN 不动账、欠账原样保留、
     * 下轮再试 —— 于是它们永远占着结果集前部；累计 ≥50 行冻结欠账后，split_id 更大的欠账本轮与
     * 后续每轮都扫不到，永久挂账且任务仍记 SUCCESS。轮转保证每个欠账行在 ⌈N/50⌉+1 轮内必被扫到；
     * 同一行被重复尝试是安全的（{@link #replayOne} 锁行 + 幂等守卫，欠账清零即 SKIP）。</p>
     */
    private List<OrderRevenueSplit> scanRotating() {
        String cursor = rotationCursor.get();
        List<OrderRevenueSplit> rows = queryPendingAfter(cursor);
        if (rows.isEmpty() && cursor != null) {
            // 游标已到队尾：回绕到队首，前排冻结行下轮才会再试
            rotationCursor.set(null);
            rows = queryPendingAfter(null);
        }
        if (!rows.isEmpty()) {
            rotationCursor.set(rows.get(rows.size() - 1).getSplitId());
        }
        return rows;
    }

    private List<OrderRevenueSplit> queryPendingAfter(String afterSplitId) {
        return splitRepository.selectList(
                Wrappers.<OrderRevenueSplit>lambdaQuery()
                        .gt(OrderRevenueSplit::getWalletReversalPendingCents, 0)
                        .gt(afterSplitId != null, OrderRevenueSplit::getSplitId, afterSplitId)
                        .orderByAsc(OrderRevenueSplit::getSplitId)
                        .last("LIMIT " + BATCH_LIMIT));
    }

    /** 同一 split 连续 FROZEN 达阈值即单独告警（告警后计数归零，避免每轮刷屏）。 */
    private void alertIfFrozenTooLong(OrderRevenueSplit scan) {
        int streak = frozenStreaks.merge(scan.getSplitId(), 1, Integer::sum);
        if (streak < FROZEN_STREAK_ALERT_THRESHOLD) {
            return;
        }
        frozenStreaks.put(scan.getSplitId(), 0);
        log.error("分账冲回欠账连续撞提现冻结 splitId={} order={} merchant={} pending={} 连续={} 轮",
                scan.getSplitId(), scan.getOrderId(), scan.getMerchantId(),
                scan.getWalletReversalPendingCents(), streak);
        opsExceptionService.report("SPLIT_REVERSAL_REPLAY_FROZEN_STUCK", "HIGH",
                new OpsExceptionService.ExceptionReport.ExceptionRefs(
                        scan.getDeviceId(), null, scan.getOrderId(), null),
                "分账冲回欠账连续撞提现冻结",
                "splitId=" + scan.getSplitId() + " orderId=" + scan.getOrderId()
                        + " merchantId=" + scan.getMerchantId()
                        + " 待冲回(分)=" + scan.getWalletReversalPendingCents()
                        + " 已连续 " + streak + " 轮撞提现冻结，需人工核查冻结是否长期未释放");
    }

    /**
     * 单行重放：独立事务 = FOR UPDATE 锁行 → 校验欠账仍在 → 钱包扣款（同事务）→ 清账。
     * 任一失败整体回滚，杜绝「扣款已提交、清账撞 NOT NULL」导致的重复扣款（二审 P0）。
     *
     * @return REPLAYED / FROZEN / SKIP（欠账已被并发方清零）
     */
    @Transactional
    public String replayOne(String splitId, String roundStamp) {
        OrderRevenueSplit split = splitRepository.selectOne(
                Wrappers.<OrderRevenueSplit>lambdaQuery()
                        .eq(OrderRevenueSplit::getSplitId, splitId)
                        .last("FOR UPDATE"));
        if (split == null) {
            return "SKIP";
        }
        long pending = Math.max(0, split.getWalletReversalPendingCents());
        if (pending <= 0) {
            return "SKIP";
        }
        WalletMutationOutcome outcome = merchantWalletService.debitIfAbsentGuarded(
                split.getMerchantId(),
                pending,
                "SPLIT_PARTIAL_REVERSE",
                "SPLIT_REPLAY",
                split.getSplitId() + ":r" + roundStamp,
                "延迟冲回重放 " + split.getOrderId());
        if (outcome != WalletMutationOutcome.APPLIED) {
            // FROZEN_DEFERRED：冻结仍未释放——本事务未做任何写，回滚无副作用，欠账原样保留下轮再试
            log.info("延迟冲回重放仍撞提现冻结 splitId={} order={} pending={}",
                    split.getSplitId(), split.getOrderId(), pending);
            return "FROZEN";
        }
        // 🔴 清账必须 set(0L)：V537 定义 wallet_reversal_pending_cents NOT NULL，set(null) 必撞约束
        splitRepository.update(null, Wrappers.<OrderRevenueSplit>lambdaUpdate()
                .eq(OrderRevenueSplit::getSplitId, split.getSplitId())
                .set(OrderRevenueSplit::getWalletReversalPendingCents, 0L)
                .set(OrderRevenueSplit::getFailureReason, null));
        log.info("延迟冲回重放成功 splitId={} order={} merchant={} amount={}",
                split.getSplitId(), split.getOrderId(), split.getMerchantId(), pending);
        return "REPLAYED";
    }
}
