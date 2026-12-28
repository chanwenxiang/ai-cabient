package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.ApprovalInstance;
import com.aicabinet.trade.domain.ApprovalTask;
import com.aicabinet.trade.domain.OpsException;
import com.aicabinet.trade.mapper.ApprovalInstanceMapper;
import com.aicabinet.trade.mapper.ApprovalTaskMapper;
import com.aicabinet.trade.mapper.OpsExceptionMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 审批超时提醒/升级（V600 用户拍板）：审批节点 SLA 24h，覆盖全部审批类型。
 *
 * <p>扫描 PENDING 审批任务，节点等待超过 24h 落运营异常卡 APPROVAL_TIMEOUT
 * （dedupScope=instanceId:nodeSeq，同节点只一张卡，周期扫描不刷屏）；
 * 严重度随等待时长升级：24–48h MEDIUM、48–72h HIGH、≥72h CRITICAL，
 * 由 {@link OpsExceptionService#report} 的同卡升级机制就地升 severity/标题/详情。
 * 节点处理完（无 PENDING 任务）后扫描自动关闭对应卡。</p>
 *
 * <p>同轮扫描另做两件事（覆盖全部 bizType）：指派人失效待办补发
 * （{@link ApprovalWorkflowService#repairInvalidPendingAssignees}，审计留痕+通知新处理人）；
 * 等待 ≥48h 待办升级通知全部超管督办/转派
 * （{@link ApprovalWorkflowService#escalateOverdueToSuperAdmins}，escalated_at 防重复刷屏）。</p>
 *
 * <p>ScheduledTaskService tryBegin/finish（启停开关 + 分布式锁 + 看护记录），
 * XXL 托管（2026-12-24 落码自审 A3 七处接线），种子行见 V600（默认启用，
 * 本任务只建提醒卡、不动业务数据）。</p>
 */
@Service
public class ApprovalTimeoutScheduler {

    private static final Logger log = LoggerFactory.getLogger(ApprovalTimeoutScheduler.class);
    static final String TASK_KEY = "approval-timeout-scan";
    static final String EXCEPTION_TYPE = "APPROVAL_TIMEOUT";
    /** 节点 SLA：等待超过 24 小时提醒。 */
    static final long SLA_HOURS = 24L;
    private static final int SCAN_BATCH = 500;

    private final ApprovalTaskMapper taskRepository;
    private final ApprovalInstanceMapper instanceRepository;
    private final OpsExceptionMapper exceptionRepository;
    private final OpsExceptionService exceptionService;
    private final ScheduledTaskService taskService;

    /** 审批引擎（可选注入，避免构造器变更打断手工构造点；未注入时只做超时卡）。 */
    private ApprovalWorkflowService approvalWorkflowService;
    private int lastRepairedCount;
    private int lastEscalatedCount;

    @Autowired(required = false)
    public void setApprovalWorkflowService(ApprovalWorkflowService approvalWorkflowService) {
        this.approvalWorkflowService = approvalWorkflowService;
    }

    public ApprovalTimeoutScheduler(ApprovalTaskMapper taskRepository,
                                    ApprovalInstanceMapper instanceRepository,
                                    OpsExceptionMapper exceptionRepository,
                                    OpsExceptionService exceptionService,
                                    ScheduledTaskService taskService) {
        this.taskRepository = taskRepository;
        this.instanceRepository = instanceRepository;
        this.exceptionRepository = exceptionRepository;
        this.exceptionService = exceptionService;
        this.taskService = taskService;
    }

    @Scheduled(fixedDelayString = "${aicabinet.approval.timeout-scan-ms:3600000}",
            initialDelayString = "${aicabinet.approval.timeout-scan-initial-ms:120000}")
    public void scanApprovalTimeouts() {
        long start = System.nanoTime();
        if (!taskService.tryBegin(TASK_KEY, 600)) {
            return;
        }
        boolean failed = false;
        boolean finished = false;
        String summary = "本次无审批超时";
        try {
            int[] result = scanOnce(Instant.now());
            summary = "审批超时提醒 " + result[0] + " 个节点，自动关闭已处理卡 " + result[1]
                    + " 张，失效指派补发 " + lastRepairedCount + " 条，48h升级通知超管 "
                    + lastEscalatedCount + " 条"
                    + (result[2] > 0 ? "，失败 " + result[2] + " 项" : "");
            // R19-B：逐项失败隔离执行但冒泡记 FAILED。
            failed = result[2] > 0;
            if (result[0] > 0) {
                log.warn("approval timeout scan: {}", summary);
            }
        } catch (Exception e) {
            failed = true;
            finished = true;
            taskService.finish(TASK_KEY, "FAILED", e.getMessage(), start);
            log.error("approval timeout scan failed", e);
        } finally {
            if (!finished) {
                taskService.finish(TASK_KEY, failed ? "FAILED" : "SUCCESS", summary, start);
            }
        }
    }

    /**
     * 单轮扫描（可测入口）：返回 [超时节点数, 自动关闭卡数, 失败数]。
     * 幂等：同一节点重复扫描只命中同一张卡（同级不刷屏、升级就地更新）。
     */
    int[] scanOnce(Instant now) {
        lastRepairedCount = 0;
        lastEscalatedCount = 0;
        int failures = 0;
        if (approvalWorkflowService != null) {
            // 先补发失效指派：新处理人拿到待办后，超时卡处理人名单才准确。
            // R19-B：子步骤隔离——补发抛错此前阻断超时卡/关卡/升级全部后续。
            try {
                lastRepairedCount = approvalWorkflowService.repairInvalidPendingAssignees();
            } catch (Exception e) {
                failures++;
                log.error("approval assignee repair failed", e);
            }
        }
        Instant cutoff = now.minus(Duration.ofHours(SLA_HOURS));
        List<ApprovalTask> overdue = taskRepository.findPendingCreatedBefore(cutoff, SCAN_BATCH);
        // 按实例+节点聚合（会签节点多人待办只一张卡），以最早任务创建时间计等待时长
        Map<String, List<ApprovalTask>> byNode = new LinkedHashMap<>();
        for (ApprovalTask task : overdue) {
            byNode.computeIfAbsent(task.getInstanceId() + ":" + task.getNodeSeq(),
                    k -> new ArrayList<>()).add(task);
        }
        int reported = 0;
        for (Map.Entry<String, List<ApprovalTask>> entry : byNode.entrySet()) {
            // R19-B：逐节点隔离，一张毒丸卡不得堵住其余节点/关卡/升级。
            try {
            List<ApprovalTask> tasks = entry.getValue();
            ApprovalTask first = tasks.get(0);
            long waitedHours = Math.max(SLA_HOURS,
                    Duration.between(first.getCreatedAt(), now).toHours());
            String severity = severityFor(waitedHours);
            ApprovalInstance instance = instanceRepository.selectById(first.getInstanceId());
            // 实例已办结/作废却残留 PENDING 待办（僵尸任务）不得再报超时卡：
            // 关卡判据看待办是否 PENDING，僵尸任务会让卡永不自动关闭。
            if (instance == null || !"PENDING".equals(instance.getStatus())) {
                continue;
            }
            String biz = instance == null
                    ? "instanceId=" + first.getInstanceId()
                    : instance.getBizType() + "/" + instance.getBizId()
                            + (instance.getTitle() == null ? "" : "「" + instance.getTitle() + "」");
            String assignees = tasks.stream()
                    .map(t -> String.valueOf(t.getAssigneeUserId()))
                    .distinct()
                    .collect(java.util.stream.Collectors.joining(","));
            String detail = "审批节点超时未处理：" + biz
                    + " 节点=" + (first.getNodeName() == null ? first.getNodeSeq() : first.getNodeName())
                    + " 处理人=" + assignees
                    + " 已等待约 " + waitedHours + " 小时（SLA " + SLA_HOURS + " 小时）"
                    + "，请尽快审批或转交";
            exceptionService.report(EXCEPTION_TYPE, severity,
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(
                            null, null, null, first.getAssigneeUserId()),
                    entry.getKey(),
                    "审批超时 " + waitedHours + " 小时待处理",
                    detail);
            reported++;
            } catch (Exception e) {
                failures++;
                log.error("approval timeout report failed node={}", entry.getKey(), e);
            }
        }
        int[] resolvedOutcome;
        try {
            resolvedOutcome = resolveHandledCards();
        } catch (Exception e) {
            failures++;
            log.error("approval timeout resolve handled cards failed", e);
            resolvedOutcome = new int[]{0, 0};
        }
        failures += resolvedOutcome[1];
        if (approvalWorkflowService != null) {
            try {
                lastEscalatedCount = approvalWorkflowService.escalateOverdueToSuperAdmins(now);
            } catch (Exception e) {
                failures++;
                log.error("approval overdue escalation failed", e);
            }
        }
        return new int[]{reported, resolvedOutcome[0], failures};
    }

    /** 关闭节点已处理完（无 PENDING 任务）的超时卡。@return [关闭数, 失败数] */
    private int[] resolveHandledCards() {
        int resolved = 0;
        int failures = 0;
        for (OpsException card : exceptionRepository.findOpenByExceptionType(EXCEPTION_TYPE, SCAN_BATCH)) {
            try {
            String dedupKey = card.getDedupKey();
            if (dedupKey == null || !dedupKey.startsWith(EXCEPTION_TYPE + ":")) {
                continue;
            }
            String scope = dedupKey.substring(EXCEPTION_TYPE.length() + 1);
            String[] parts = scope.split(":");
            if (parts.length != 2) {
                continue;
            }
            long instanceId;
            int nodeSeq;
            try {
                instanceId = Long.parseLong(parts[0]);
                nodeSeq = Integer.parseInt(parts[1]);
            } catch (NumberFormatException e) {
                continue;
            }
            boolean stillPending = taskRepository.findByInstanceIdAndNodeSeq(instanceId, nodeSeq)
                    .stream().anyMatch(t -> "PENDING".equals(t.getStatus()));
            if (!stillPending) {
                exceptionService.resolveSystem(EXCEPTION_TYPE, scope,
                        "审批节点已处理，超时提醒自动关闭");
                resolved++;
            }
            } catch (Exception e) {
                failures++;
                log.error("approval timeout card resolve failed cardId={}", card.getExceptionId(), e);
            }
        }
        return new int[]{resolved, failures};
    }

    /** 升级阶梯：24–48h MEDIUM、48–72h HIGH、≥72h CRITICAL。 */
    static String severityFor(long waitedHours) {
        if (waitedHours >= 72) {
            return "CRITICAL";
        }
        if (waitedHours >= 48) {
            return "HIGH";
        }
        return "MEDIUM";
    }
}
