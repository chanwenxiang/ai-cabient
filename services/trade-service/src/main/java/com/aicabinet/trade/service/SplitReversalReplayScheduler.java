package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.OrderRevenueSplit;
import com.aicabinet.trade.mapper.OrderRevenueSplitMapper;
import com.aicabinet.trade.service.wallet.WalletMutationOutcome;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.format.DateTimeFormatter;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;

/**
 * 分账冲回欠账重放（2026-12-02，外部审查 P2 修复）。
 *
 * <p><b>背景</b>：WA-060/WA-061 起，退款冲回撞提现冻结时不再裸扣击穿，而是把欠账
 * 持久化到 {@code wallet_reversal_pending_cents}（部分退累加差额、全退按
 * 「剩余分成+待冲回」），转 failureReason + 告警人工跟进。此前唯一自动消化点是
 * 之后再发生<b>全额退款</b>——订单不再全退，欠账永久挂着且无人重放。</p>
 *
 * <p><b>本任务</b>：每 30 分钟扫描 {@code wallet_reversal_pending_cents > 0} 的分账行，
 * 用 {@code debitIfAbsentGuarded} 重放冲回——该守卫本就带「扣后击穿提现冻结则不动账」
 * 保护，故重放天然安全：冻结未释放时返回 FROZEN_DEFERRED 原样保留、下轮再试；
 * 扣款成功（APPLIED）则条件 UPDATE 清欠账列与转人工标记（条件带原值防并发双清，
 * 列清空用显式 set(null) 走 M01 口径）。</p>
 *
 * <p><b>幂等与并发</b>：调度重入由 {@code tryBegin}（600s 幂等窗）挡住；重放流水
 * refId 每轮唯一（{@code splitId:r<时间戳>}），同轮内渠道幂等键防双扣；清列条件更新
 * 以原 pending 值为守卫，与打款路径并发时不产生二次冲回。</p>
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

    public SplitReversalReplayScheduler(OrderRevenueSplitMapper splitRepository,
                                        MerchantWalletService merchantWalletService,
                                        ScheduledTaskService taskService) {
        this.splitRepository = splitRepository;
        this.merchantWalletService = merchantWalletService;
        this.taskService = taskService;
    }

    @Scheduled(fixedDelayString = "${aicabinet.split.reversal-replay-ms:1800000}", initialDelay = 180_000)
    public void replayDeferredReversals() {
        if (!taskService.tryBegin(TASK_KEY, 600)) {
            return;
        }
        List<OrderRevenueSplit> pendingSplits = splitRepository.selectList(
                Wrappers.<OrderRevenueSplit>lambdaQuery()
                        .gt(OrderRevenueSplit::getWalletReversalPendingCents, 0)
                        .orderByAsc(OrderRevenueSplit::getSplitId)
                        .last("LIMIT " + BATCH_LIMIT));
        if (pendingSplits.isEmpty()) {
            return;
        }
        String roundStamp = ROUND_FMT.format(ZonedDateTime.now(ZoneId.of("Asia/Shanghai")));
        int replayed = 0;
        int stillFrozen = 0;
        for (OrderRevenueSplit split : pendingSplits) {
            long pending = Math.max(0, split.getWalletReversalPendingCents());
            if (pending <= 0) {
                continue;
            }
            WalletMutationOutcome outcome = merchantWalletService.debitIfAbsentGuarded(
                    split.getMerchantId(),
                    pending,
                    "SPLIT_PARTIAL_REVERSE",
                    "SPLIT_REPLAY",
                    split.getSplitId() + ":r" + roundStamp,
                    "延迟冲回重放 " + split.getOrderId());
            if (outcome == WalletMutationOutcome.APPLIED) {
                int updated = splitRepository.update(null, Wrappers.<OrderRevenueSplit>lambdaUpdate()
                        .eq(OrderRevenueSplit::getSplitId, split.getSplitId())
                        .eq(OrderRevenueSplit::getWalletReversalPendingCents, pending)
                        .set(OrderRevenueSplit::getWalletReversalPendingCents, null)
                        .set(OrderRevenueSplit::getFailureReason, null));
                if (updated > 0) {
                    replayed++;
                    log.info("延迟冲回重放成功 splitId={} order={} merchant={} amount={}",
                            split.getSplitId(), split.getOrderId(), split.getMerchantId(), pending);
                }
            } else {
                // FROZEN_DEFERRED：冻结仍未释放，保持欠账原样，下轮再试
                stillFrozen++;
            }
        }
        log.info("分账冲回欠账重放轮次完成：扫描={} 重放成功={} 仍撞冻结={}",
                pendingSplits.size(), replayed, stillFrozen);
    }
}
