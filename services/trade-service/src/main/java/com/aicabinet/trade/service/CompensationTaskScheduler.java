package com.aicabinet.trade.service;
import com.aicabinet.common.constants.CabinetConstants;

import com.aicabinet.trade.domain.CompensationTask;
import com.aicabinet.trade.domain.Merchant;
import com.aicabinet.trade.domain.OrderRevenueSplit;
import com.aicabinet.trade.domain.OrderSplitReturnLeg;
import com.aicabinet.trade.mapper.CompensationTaskMapper;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.mapper.OrderRevenueSplitMapper;
import com.aicabinet.trade.mapper.OrderSplitReturnLegMapper;
import com.aicabinet.trade.payment.WeChatProfitSharingService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

/**
 * 补偿任务调度。TCC/分布式事务死代码已于 L2-3 下线（无业务写入方，历史见
 * docs/THREE_END_FULL_REVIEW_2026-09-27.md §10.2）；当前唯一活跃补偿语义是
 * 分账回退重试（{@code PROFIT_SHARING_RETURN}）。
 */
@Service
public class CompensationTaskScheduler {
    private static final String COMPENSATION_PROCESS = "compensation-process";
    private static final String STATUS_COMPLETED = "COMPLETED";

    private static final Logger log = LoggerFactory.getLogger(CompensationTaskScheduler.class);

    static final int PROFIT_SHARING_RETURN_MAX_RETRIES = 5;

    /**
     * PROCESSING 悬挂回收阈值（2026-12-12）。
     *
     * <p>依据：一条任务内只有两次微信 HTTP（{@code refreshPendingReturn} 查单 +
     * {@code retryFailedReturnLegs} 提交回退），单次远小于 10 分钟；本调度每 30 秒一轮、
     * 执行守卫租约 600 秒，超过 10 分钟仍停在 PROCESSING 只可能是领取后进程崩溃 / OOM / DB 异常。
     * 阈值同时充当「不与正在跑的另一实例打架」的护栏：领取时 {@code claimIfPending} 已写
     * {@code executed_at}，10 分钟内的行不会被回收。
     */
    static final long STALE_PROCESSING_MINUTES = 10;

    private final CompensationTaskMapper taskRepository;
    private final ScheduledTaskService taskService;
    private final OrderRevenueSplitMapper splitRepository;
    private final MerchantMapper merchantRepository;
    private final WeChatProfitSharingService profitSharingService;
    private final ProfitSharingReturnAlertService profitSharingReturnAlertService;
    /** R20-9：补偿任务按腿而非按 split 定位，多条腿互不遮挡。 */
    private final OrderSplitReturnLegMapper legRepository;
    /** 自注入：保证 processTask 上的 @Transactional 经 Spring 代理生效。 */
    private final CompensationTaskScheduler self;

    public CompensationTaskScheduler(CompensationTaskMapper taskRepository,
                                       ScheduledTaskService taskService,
                                       OrderRevenueSplitMapper splitRepository,
                                       MerchantMapper merchantRepository,
                                       WeChatProfitSharingService profitSharingService,
                                       ProfitSharingReturnAlertService profitSharingReturnAlertService,
                                       OrderSplitReturnLegMapper legRepository,
                                       @Lazy CompensationTaskScheduler self) {
        this.taskRepository = taskRepository;
        this.taskService = taskService;
        this.splitRepository = splitRepository;
        this.merchantRepository = merchantRepository;
        this.profitSharingService = profitSharingService;
        this.profitSharingReturnAlertService = profitSharingReturnAlertService;
        this.legRepository = legRepository;
        this.self = self;
    }
    @Scheduled(fixedDelay = 30000, initialDelay = 5000)
    public void processCompensationTasks() {
        long start = System.nanoTime();
        if (!taskService.tryBegin(COMPENSATION_PROCESS, 600)) {
            return;
        }
        try {
            // 2026-12-12：先回收悬挂 PROCESSING，再扫可执行任务——回收把行改回 PENDING，
            // 本轮就能被 findExecutableTasks 选中重跑。
            recoverStaleProcessingTasks();
            List<CompensationTask> tasks = taskRepository.findExecutableTasks(Instant.now());
            log.info("Found {} compensation tasks to process", tasks.size());

            for (CompensationTask task : tasks) {
                taskService.ensureLeaseHeld();
                processTaskSafely(task);
            }
            String summary = tasks.isEmpty()
                    ? "本次无补偿任务"
                    : "处理补偿任务 " + tasks.size() + " 条";
            taskService.finish(COMPENSATION_PROCESS, ScheduledTaskService.RESULT_SUCCESS, summary, start);
        } catch (Exception e) {
            taskService.finish(COMPENSATION_PROCESS, ScheduledTaskService.RESULT_FAILED, e.getMessage(), start);
            throw e;
        }
    }

    /**
     * P2-93（2026-12-04）：**本方法刻意不加 {@code @Transactional}**。
     *
     * <p>原实现带 {@code @Transactional}，而方法体里两次调微信 HTTP：
     * {@code refreshPendingReturn}（→ {@code queryReturnOutcome} 查单）与
     * {@code retryFailedReturnLegs}（→ {@code returnMerchantShare} 提交回退）。Spring 默认
     * {@code REQUIRED} 传播 ⇒ 内层那些「短事务」全部**加入**外层大事务，于是：
     * <ol>
     *   <li>整个处理期（最长 5 次退避，每次一次查单 + 一次回退提交）都在一个 DB 事务里，
     *       <b>持连接跨 HTTP 超时</b>；</li>
     *   <li>事务里同时握着 {@code claimIfPending} 写下的 {@code compensation_task} 行锁，
     *       另一实例的 {@code findExecutableTasks} 快照会撞上它；</li>
     *   <li>HTTP 后段抛异常时，同一事务里已经成功的 {@code applyReturnOutcome} 落库也会被回滚 ——
     *       下轮查单幂等可自愈，但白白多打一轮微信接口。</li>
     * </ol>
     *
     * <p><b>同仓两处注释早就给了正确答案，只是这一处没遵守</b>：
     * {@code WeChatProfitSharingService.applyReturnOutcome} 写「短事务：只把查单/回退结果
     * 落到腿 + 投影，不包含任何渠道 HTTP」；{@code ProfitSharingRetryScheduler} 调度入口
     * 刻意不加事务，注释写「内部 submitSplit 是『短事务 → HTTP → 短事务』三段式，外层事务会让
     * 微信 HTTP 又被包进 DB 事务」。去掉本方法的注解后，本方法与后者**完全同构**。
     *
     * <p><b>为什么去掉外层事务不丢原子性</b>：本链路上每一步落库都是**条件 UPDATE**，
     * 自带守卫、不依赖外层事务：
     * <ul>
     *   <li>领取：{@code claimIfPending}（{@code WHERE status='PENDING'}，0 行即整条放弃）</li>
     *   <li>落终态：{@code finishIfProcessing}（{@code WHERE status='PROCESSING'}）</li>
     *   <li>退避重排：{@code rescheduleIfProcessing}（同上）</li>
     * </ul>
     * 内层 {@code applyReturnOutcome} 等仍有自己的短事务（{@code self.} 自注入保证代理生效）。
     * 判据与铁律 87② 一致：<b>定时清扫须 {@code UPDATE … WHERE status=<快照态>}，0 行即整条放弃</b>。
     *
     * <p>🔴 回归钉见 {@code CompensationTaskSchedulerTest.processTask_mustNotRunHttpInsideTransaction}：
     * 它在两次 HTTP 调用点断言「无活跃事务」，光把注解加回来就会红。
     */
    public void processTask(CompensationTask task) {
        // F5：条件领取。扫描结果可能是几秒前的 PENDING 快照，另一实例可能已领取/终结；
        // 无条件 save(PROCESSING) 会把别人的终态复活成处理中。
        if (taskRepository.claimIfPending(task.getTaskId()) <= 0) {
            log.info("compensation task already claimed/finished, skip taskId={} snapshot={}",
                    task.getTaskId(), task.getStatus());
            return;
        }
        task.setStatus("PROCESSING");
        if (ProfitSharingReturnCompensationService.TASK_TYPE.equals(task.getTaskType())) {
            processProfitSharingReturnTask(task);
            return;
        }
        // L2-3：TCC/分布式事务语义下线后，其余任务类型没有可自动执行的动作，防御性终态
        finishCompensationTask(task, CabinetConstants.ORDER_STATUS_FAILED,
                "unsupported task type: " + task.getTaskType());
    }

    /**
     * R20-9 / CB-085：补偿任务只负责**一条腿**。改前按 split 单值判断「还有没有 pending」，
     * 多腿时一条腿成功就会把整条任务判完成，其余腿再没人查单/重提。
     */
    private void processProfitSharingReturnTask(CompensationTask task) {
        String splitId = task.getTxId();
        try {
            OrderSplitReturnLeg leg = resolveLeg(task);
            if (leg == null) {
                finishCompensationTask(task, STATUS_COMPLETED, "no pending return leg");
                return;
            }
            splitId = leg.getSplitId();
            if (!ProfitSharingReturnLegService.isOpen(leg.getStatus())) {
                finishCompensationTask(task, STATUS_COMPLETED, "return leg already confirmed");
                return;
            }
            OrderRevenueSplit split = splitRepository.selectById(splitId);
            if (split == null) {
                finishCompensationTask(task, CabinetConstants.ORDER_STATUS_FAILED, "split not found");
                return;
            }
            Merchant merchant = merchantRepository.findById(split.getMerchantId()).orElse(null);
            if (merchant == null) {
                finishCompensationTask(task, CabinetConstants.ORDER_STATUS_FAILED, "merchant not found");
                return;
            }
            profitSharingService.refreshPendingReturn(split, leg);
            leg = legRepository.selectById(leg.getLegId());
            if (leg == null || !ProfitSharingReturnLegService.isOpen(leg.getStatus())) {
                finishCompensationTask(task, STATUS_COMPLETED, "return confirmed");
                return;
            }
            profitSharingService.retryFailedReturnLegs(
                    List.of(leg), Map.of(merchant.getMerchantId(), merchant));
            leg = legRepository.selectById(leg.getLegId());
            if (leg == null || !ProfitSharingReturnLegService.isOpen(leg.getStatus())) {
                finishCompensationTask(task, STATUS_COMPLETED, "return succeeded");
                return;
            }
            deferProfitSharingReturnTask(task, splitId);
        } catch (Exception e) {
            deferProfitSharingReturnTask(task, splitId, "error: " + e.getMessage());
            log.warn("profit sharing return compensation error taskId={}", task.getTaskId(), e);
        }
    }

    /**
     * 新任务的 txId 是 {@code LEG:<legId>}；存量任务仍是裸 {@code splitId}，
     * 此时取该 split 最老一条开放腿跑完即止，不改写历史行。
     */
    private OrderSplitReturnLeg resolveLeg(CompensationTask task) {
        String txId = task.getTxId();
        if (txId == null || txId.isBlank()) {
            return null;
        }
        String prefix = ProfitSharingReturnLegService.LEG_TX_PREFIX;
        if (txId.startsWith(prefix)) {
            try {
                return legRepository.selectById(Long.parseLong(txId.substring(prefix.length())));
            } catch (NumberFormatException e) {
                log.warn("invalid return leg txId={}", txId);
                return null;
            }
        }
        List<OrderSplitReturnLeg> open = legRepository.findOpenBySplitId(txId);
        return open.isEmpty() ? null : open.get(0);
    }

    private void deferProfitSharingReturnTask(CompensationTask task, String splitId) {
        deferProfitSharingReturnTask(task, splitId, "awaiting return confirmation");
    }

    private void deferProfitSharingReturnTask(CompensationTask task, String splitId, String result) {
        int attempt = Math.max(0, task.getRetryCount()) + 1;
        task.setRetryCount(attempt);
        if (attempt >= PROFIT_SHARING_RETURN_MAX_RETRIES) {
            finishCompensationTask(task, CabinetConstants.ORDER_STATUS_FAILED,
                    "max retries exceeded (" + attempt + ") splitId=" + splitId);
            log.warn("profit sharing return compensation exhausted splitId={} attempts={}", splitId, attempt);
            OrderRevenueSplit split = splitRepository.selectById(splitId);
            if (split != null) {
                // R20-9：告警金额按腿聚合，不再取 split 上被覆盖过的单值。
                profitSharingReturnAlertService.sendCompensationExhausted(
                        task, split, legRepository.findOpenBySplitId(splitId));
            }
            return;
        }
        long delaySeconds = profitSharingReturnBackoffSeconds(attempt);
        Instant nextAt = Instant.now().plusSeconds(delaySeconds);
        String merged = result + "; retry=" + attempt + "/" + PROFIT_SHARING_RETURN_MAX_RETRIES;
        if (taskRepository.rescheduleIfProcessing(task.getTaskId(), nextAt, merged) <= 0) {
            log.info("compensation task no longer PROCESSING, skip reschedule taskId={}", task.getTaskId());
            return;
        }
        task.setStatus("PENDING");
        task.setScheduledAt(nextAt);
        task.setResult(merged);
        log.info("profit sharing return retry deferred splitId={} attempt={} delay={}s",
                splitId, attempt, delaySeconds);
    }

  /** 指数退避：60s, 240s, 540s, 960s（封顶 900s）。 */
    static long profitSharingReturnBackoffSeconds(int attempt) {
        if (attempt <= 0) {
            return 60;
        }
        return Math.min(900L, 60L * attempt * attempt);
    }

    private void finishCompensationTask(CompensationTask task, String status, String result) {
        Instant executedAt = Instant.now();
        if (taskRepository.finishIfProcessing(task.getTaskId(), status, result, executedAt) <= 0) {
            log.info("compensation task no longer PROCESSING, skip finish taskId={} wanted={}",
                    task.getTaskId(), status);
            return;
        }
        task.setStatus(status);
        task.setResult(result);
        task.setExecutedAt(executedAt);
        log.info("profit sharing return compensation finished taskId={} status={}", task.getTaskId(), status);
    }

    private void processTaskSafely(CompensationTask task) {
        try {
            self.processTask(task);
        } catch (Exception e) {
            log.error("Failed to process compensation task: {}", task.getTaskId(), e);
        }
    }

    /**
     * 回收悬挂 PROCESSING（2026-12-12）：领取后崩溃会让任务永久停在这一态，
     * {@code findExecutableTasks} 只扫 PENDING ⇒ 分账回退永不完成、无死信、无告警。
     * 回收全部走条件 UPDATE（仍是 PROCESSING 且领取时刻早于阈值），0 行即整条放弃，
     * 不会与正在跑的另一实例打架；单条失败只影响单条。
     */
    private void recoverStaleProcessingTasks() {
        Instant cutoff = Instant.now().minus(STALE_PROCESSING_MINUTES, ChronoUnit.MINUTES);
        List<CompensationTask> stale = taskRepository.findStaleProcessing(cutoff);
        for (CompensationTask task : stale) {
            taskService.ensureLeaseHeld();
            try {
                reclaimStaleTask(task, cutoff);
            } catch (Exception e) {
                log.error("Failed to reclaim stale compensation task: {}", task.getTaskId(), e);
            }
        }
    }

    private void reclaimStaleTask(CompensationTask task, Instant cutoff) {
        int attempt = Math.max(0, task.getRetryCount()) + 1;
        if (attempt >= PROFIT_SHARING_RETURN_MAX_RETRIES) {
            // 回收次数已用尽：转死信并告警，避免同一条任务无限重放
            String result = "stale PROCESSING recovered; max retries exceeded (" + attempt + ")";
            if (taskRepository.deadLetterStaleProcessing(task.getTaskId(), cutoff, Instant.now(), result) <= 0) {
                log.info("compensation task no longer stale PROCESSING, skip dead letter taskId={}", task.getTaskId());
                return;
            }
            task.setStatus(CabinetConstants.ORDER_STATUS_FAILED);
            task.setResult(result);
            task.setRetryCount(attempt);
            log.error("compensation task stale PROCESSING exhausted taskId={} attempts={}", task.getTaskId(), attempt);
            alertStaleExhausted(task);
            return;
        }
        String result = "stale PROCESSING recovered; retry=" + attempt + "/" + PROFIT_SHARING_RETURN_MAX_RETRIES;
        if (taskRepository.requeueStaleProcessing(task.getTaskId(), cutoff, Instant.now(), result) <= 0) {
            log.info("compensation task no longer stale PROCESSING, skip requeue taskId={}", task.getTaskId());
            return;
        }
        task.setStatus("PENDING");
        task.setResult(result);
        task.setRetryCount(attempt);
        log.warn("compensation task stale PROCESSING reclaimed taskId={} attempt={}", task.getTaskId(), attempt);
    }

    /** 死信告警与重试耗尽同一出口（金额按腿聚合）；单条查询留在独立方法里，不在回收循环块内。 */
    private void alertStaleExhausted(CompensationTask task) {
        OrderSplitReturnLeg leg = resolveLeg(task);
        String splitId = leg != null ? leg.getSplitId() : task.getTxId();
        OrderRevenueSplit split = splitId == null ? null : splitRepository.selectById(splitId);
        if (split == null) {
            log.error("compensation task stale PROCESSING exhausted but split not found taskId={} splitId={}",
                    task.getTaskId(), splitId);
            return;
        }
        profitSharingReturnAlertService.sendCompensationExhausted(task, split, legRepository.findOpenBySplitId(splitId));
    }
}
