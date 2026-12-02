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

    private final OrderRevenueSplitMapper splitRepository;
    private final MerchantWalletService merchantWalletService;
    private final ScheduledTaskService taskService;
    private final SplitReversalReplayScheduler self;

    public SplitReversalReplayScheduler(OrderRevenueSplitMapper splitRepository,
                                        MerchantWalletService merchantWalletService,
                                        ScheduledTaskService taskService,
                                        @Lazy SplitReversalReplayScheduler self) {
        this.splitRepository = splitRepository;
        this.merchantWalletService = merchantWalletService;
        this.taskService = taskService;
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
            List<OrderRevenueSplit> pendingSplits = splitRepository.selectList(
                    Wrappers.<OrderRevenueSplit>lambdaQuery()
                            .gt(OrderRevenueSplit::getWalletReversalPendingCents, 0)
                            .orderByAsc(OrderRevenueSplit::getSplitId)
                            .last("LIMIT " + BATCH_LIMIT));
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
                    } else if ("FROZEN".equals(outcome)) {
                        stillFrozen++;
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
