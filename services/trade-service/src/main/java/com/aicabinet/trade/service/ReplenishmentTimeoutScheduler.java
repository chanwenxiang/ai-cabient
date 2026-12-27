package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.ReplenishmentTask;
import com.aicabinet.trade.domain.ReplenishmentTaskLine;
import com.aicabinet.trade.mapper.ReplenishmentRouteMapper;
import com.aicabinet.trade.mapper.ReplenishmentTaskLineMapper;
import com.aicabinet.trade.mapper.ReplenishmentTaskMapper;
import com.aicabinet.trade.support.TextTruncate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

/**
 * 已签到补货任务长时间未完成会挡消费者开门；超时自动关会话并终态收口。
 */
@Service
public class ReplenishmentTimeoutScheduler {
    private static final String REPLENISHMENT_TIMEOUT = "replenishment-timeout";
    private static final String STATUS_IN_PROGRESS = "IN_PROGRESS";
    private static final String STATUS_CANCELLED = "CANCELLED";
    private static final String STATUS_COMPLETED = "COMPLETED";


    private static final Logger log = LoggerFactory.getLogger(ReplenishmentTimeoutScheduler.class);
    /** 签到后超过该小时仍 IN_PROGRESS 则收口。 */
    private static final long STALE_CHECK_IN_HOURS = 4;

    private final ReplenishmentTaskMapper taskRepository;
    private final ReplenishmentTaskLineMapper taskLineRepository;
    private final ReplenishmentRouteMapper routeRepository;
    private final SessionService sessionService;
    private final OpsExceptionService opsExceptionService;
    private final ScheduledTaskService taskService;
    /** 调拨超时扫描（setter 可选注入，手工构造零改动）。 */
    private com.aicabinet.trade.mapper.WarehouseTransferOrderMapper transferOrderMapper;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setTransferOrderMapper(
            com.aicabinet.trade.mapper.WarehouseTransferOrderMapper transferOrderMapper) {
        this.transferOrderMapper = transferOrderMapper;
    }

    /** 单条任务多步收口事务（setter 可选注入，手工构造零改动）。 */
    private org.springframework.transaction.support.TransactionTemplate transactionTemplate;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setTransactionTemplate(
            org.springframework.transaction.support.TransactionTemplate transactionTemplate) {
        this.transactionTemplate = transactionTemplate;
    }

    public ReplenishmentTimeoutScheduler(ReplenishmentTaskMapper taskRepository,
                                         ReplenishmentTaskLineMapper taskLineRepository,
                                         ReplenishmentRouteMapper routeRepository,
                                         SessionService sessionService,
                                         OpsExceptionService opsExceptionService,
                                         ScheduledTaskService taskService) {
        this.taskRepository = taskRepository;
        this.taskLineRepository = taskLineRepository;
        this.routeRepository = routeRepository;
        this.sessionService = sessionService;
        this.opsExceptionService = opsExceptionService;
        this.taskService = taskService;
    }

    // R19-B：故意不加方法级 @Transactional——整批共享事务时单条毒丸抛错被 catch 吞掉后
    // 事务已 rollback-only，finish(SUCCESS) 先提交、外层提交再抛 UnexpectedRollbackException，
    // 整批取消/关卡回滚且每分钟重演。每条条件更新自成短事务，单条失败只影响单条。
    @Scheduled(fixedRate = 60_000, initialDelay = 35000)
    public void expireStaleCheckedInTasks() {
        long start = System.nanoTime();
        if (!taskService.tryBegin(REPLENISHMENT_TIMEOUT, 600)) {
            return;
        }
        boolean failed = false;
        boolean finished = false;
        String summary = "本次无超时补货任务";
        try {
        Instant cutoff = Instant.now().minus(STALE_CHECK_IN_HOURS, ChronoUnit.HOURS);
        List<ReplenishmentTask> stale = taskRepository.findByStatusAndCheckInAtBefore(
                STATUS_IN_PROGRESS, cutoff, 100);
        int n = 0;
        int failures = 0;
        for (ReplenishmentTask task : stale) {
            int outcome = expireStaleTaskSafely(task);
            if (outcome > 0) {
                n++;
            } else if (outcome < 0) {
                failures++;
            }
        }
        int[] pendingOutcome = expireOverduePendingTasks();
        int[] transferOutcome = reportOverdueTransfers();
        failures += pendingOutcome[1] + transferOutcome[1];
        summary = "超时取消补货任务 " + n + " 条，PENDING 过期终结 " + pendingOutcome[0]
                + " 条，调拨在途超时告警 " + transferOutcome[0] + " 条"
                + (failures > 0 ? "，失败 " + failures + " 项" : "");
        failed = failures > 0;
        if (n > 0) {
            log.info("expired stale checked-in replenishment tasks count={}", n);
        }
        } catch (Exception e) {
            failed = true;
            finished = true;
            taskService.finish(REPLENISHMENT_TIMEOUT, "FAILED", e.getMessage(), start);
            throw e;
        } finally {
            if (!finished) {
                taskService.finish(REPLENISHMENT_TIMEOUT, failed ? "FAILED" : "SUCCESS", summary, start);
            }
        } 
    }

    /**
     * PENDING 过截止未签到：终结释放同柜自动补货防重（否则遗忘任务永久挡新任务），
     * 并落异常卡升级。条件取消防并发覆盖已推进状态。
     */
    /** @return [终结数, 失败数] */
    int[] expireOverduePendingTasks() {
        int done = 0;
        int failures = 0;
        for (ReplenishmentTask task : taskRepository.findPendingOverdue(Instant.now(), 100)) {
            try {
            boolean expired = executeInTransaction(() -> expirePendingOne(task));
            if (expired) {
                done++;
            }
            } catch (Exception e) {
                failures++;
                log.warn("expire overdue pending replenishment failed taskId={}", task.getTaskId(), e);
            }
        }
        return new int[]{done, failures};
    }

    private boolean expirePendingOne(ReplenishmentTask task) {
        String note = "补货任务超过截止时间未处理，系统自动取消并释放自动补货";
        String prev = task.getNotes();
        String merged = prev == null || prev.isBlank() ? note : prev + "；" + note;
        int rows = taskRepository.cancelIfStatus(task.getTaskId(), "PENDING",
                TextTruncate.safeTruncate(merged, 256));
        if (rows <= 0) {
            return false;
        }
        finalizeRouteIfReady(task.getRouteId());
        opsExceptionService.report("RESTOCK_TASK_OVERDUE",
                "HIGH".equals(task.getPriority()) ? "HIGH" : "MEDIUM",
                new OpsExceptionService.ExceptionReport.ExceptionRefs(
                        task.getDeviceId(), null, null, null),
                "补货任务超时未处理",
                "任务 " + task.getTaskId() + "（" + task.getPriority()
                        + "）超过截止 " + task.getDueAt() + " 未签到，已自动取消");
        return true;
    }

    /**
     * 单条任务的取消、关会话、路线收口与异常卡必须同事务：任一步失败整条回滚，
     * 任务仍保留原状态供下一轮重试；整批仍逐条隔离，不恢复整批共享事务。
     * 手工构造未注入模板时直跑（单测以模板替身验证事务边界）。
     */
    private boolean executeInTransaction(java.util.function.BooleanSupplier action) {
        if (transactionTemplate == null) {
            return action.getAsBoolean();
        }
        Boolean result = transactionTemplate.execute(status -> action.getAsBoolean());
        return Boolean.TRUE.equals(result);
    }

    /** SHIPPED 超 72h 未收货：异常卡告警（同单重复扫描靠异常台去重口径收敛）。 */
    /** @return [告警数, 失败数] */
    int[] reportOverdueTransfers() {
        if (transferOrderMapper == null) {
            return new int[]{0, 0};
        } 
        Instant cutoff = Instant.now().minus(72, ChronoUnit.HOURS);
        var overdue = transferOrderMapper.selectList(
                com.baomidou.mybatisplus.core.toolkit.Wrappers
                        .<com.aicabinet.trade.domain.WarehouseTransferOrder>lambdaQuery()
                        .eq(com.aicabinet.trade.domain.WarehouseTransferOrder::getStatus, "SHIPPED")
                        .isNotNull(com.aicabinet.trade.domain.WarehouseTransferOrder::getShippedAt)
                        .lt(com.aicabinet.trade.domain.WarehouseTransferOrder::getShippedAt, cutoff)
                        // R19-B：无排序 LIMIT 100 时同一批 100 单每分钟重复报卡、101 单后永不告警；
                        // 按发运时间升序至少保证最久未收货的先报（去重收敛重复卡）。
                        .orderByAsc(com.aicabinet.trade.domain.WarehouseTransferOrder::getShippedAt)
                        .last("LIMIT 100"));
        if (overdue == null) {
            return new int[]{0, 0};
        }
        int reported = 0;
        int failures = 0;
        for (var order : overdue) {
            try {
                opsExceptionService.report("WH_TRANSFER_OVERDUE", "HIGH",
                        new OpsExceptionService.ExceptionReport.ExceptionRefs(null, null, null, null),
                        "调拨在途超时",
                        "调拨单 " + order.getTransferNo() + " 发运于 " + order.getShippedAt()
                                + "，超过 72 小时未收货，请核查在途损耗");
                reported++;
            } catch (Exception e) {
                failures++;
                log.warn("wh transfer overdue report failed transferNo={}", order.getTransferNo(), e);
            }
        }
        return new int[]{reported, failures};
    }

    /** @return 1=已取消，0=并发抢先跳过，-1=失败 */
    private int expireStaleTaskSafely(ReplenishmentTask task) {
        try {
            return executeInTransaction(() -> expireOne(task)) ? 1 : 0;
        } catch (Exception e) {
            log.warn("expire stale replenishment task failed taskId={}", task.getTaskId(), e);
            return -1;
        }
    } 

    /** @return true=本次确实把任务取消掉了（计数只认这个，被并发抢先的不算） */
    private boolean expireOne(ReplenishmentTask task) {
        Long taskId = task.getTaskId();

        boolean hasApplied = taskLineRepository.findByTaskIdOrderByLineIdAsc(taskId).stream()
                .anyMatch(ReplenishmentTaskLine::isApplied);

        String note = "签到超过" + STALE_CHECK_IN_HOURS + "小时未完成，系统自动取消以恢复售卖";
        String prev = task.getNotes();
        String mergedNotes = prev == null || prev.isBlank() ? note : (prev + "；" + note);

        // R20 P2-2（2026-11-12）：条件更新取代「快照直写」。
        // 扫描拿到的是几秒前的 IN_PROGRESS 快照；这期间补货员可能刚好完成（或运营取消）。
        // 旧实现无条件 setStatus(CANCELLED) + save ⇒ 把别人的 COMPLETED 覆盖成 CANCELLED，
        // 还会连带关掉他的会话、把路线按取消收口。判据必须回数据库再看一眼：只有仍是
        // IN_PROGRESS 才落 CANCELLED，改到 0 行即整体放弃（不关会话/不收口路线/不告警）。
        int rows = taskRepository.cancelIfStatus(taskId, STATUS_IN_PROGRESS,
                TextTruncate.safeTruncate(mergedNotes, 256));
        if (rows <= 0) {
            log.info("stale replenishment task no longer IN_PROGRESS, skip taskId={} snapshotStatus={}",
                    taskId, task.getStatus());
            return false;
        }

        sessionService.closeRestockSessionsForTask(taskId, "补货任务超时自动关闭会话");
        finalizeRouteIfReady(task.getRouteId());

        opsExceptionService.report(
                "RESTOCK_TASK_TIMEOUT", hasApplied ? "HIGH" : "MEDIUM", new OpsExceptionService.ExceptionReport.ExceptionRefs(task.getDeviceId(), null, null, null), "补货任务超时", "任务 " + taskId + " 已签到超时自动取消"
                        + (hasApplied ? "（存在已上架明细，请核对库存）" : ""));
        log.warn("stale replenishment task cancelled taskId={} device={} hasApplied={}",
                taskId, task.getDeviceId(), hasApplied);
        return true;
    }

    private void finalizeRouteIfReady(Long routeId) {
        if (routeId == null) {
            return;
        }
        List<ReplenishmentTask> routeTasks = taskRepository.findByRouteId(routeId);
        if (routeTasks.isEmpty()) {
            return;
        }
        boolean allTerminal = routeTasks.stream()
                .allMatch(item -> STATUS_COMPLETED.equals(item.getStatus()) || STATUS_CANCELLED.equals(item.getStatus()));
        if (!allTerminal) {
            return;
        }
        boolean anyCompleted = routeTasks.stream().anyMatch(item -> STATUS_COMPLETED.equals(item.getStatus()));
        routeRepository.findById(routeId).ifPresent(route -> {
            route.setStatus(anyCompleted ? STATUS_COMPLETED : STATUS_CANCELLED);
            routeRepository.save(route);
        });
    }
}
