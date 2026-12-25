package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.ApprovalInstance;
import com.aicabinet.trade.domain.ApprovalTask;
import com.aicabinet.trade.domain.OpsException;
import com.aicabinet.trade.mapper.ApprovalInstanceMapper;
import com.aicabinet.trade.mapper.ApprovalTaskMapper;
import com.aicabinet.trade.mapper.OpsExceptionMapper;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ApprovalTimeoutSchedulerTest {

    private final ApprovalTaskMapper tasks = mock(ApprovalTaskMapper.class);
    private final ApprovalInstanceMapper instances = mock(ApprovalInstanceMapper.class);
    private final OpsExceptionMapper exceptionMapper = mock(OpsExceptionMapper.class);
    private final OpsExceptionService exceptions = mock(OpsExceptionService.class);
    private final ScheduledTaskService taskService = mock(ScheduledTaskService.class);
    private final ApprovalWorkflowService workflow = mock(ApprovalWorkflowService.class);
    private final ApprovalTimeoutScheduler scheduler = new ApprovalTimeoutScheduler(
            tasks, instances, exceptionMapper, exceptions, taskService);

    {
        scheduler.setApprovalWorkflowService(workflow);
    }

    private static ApprovalTask task(long instanceId, int nodeSeq, long assignee, Instant createdAt) {
        ApprovalTask task = new ApprovalTask();
        task.setInstanceId(instanceId);
        task.setNodeSeq(nodeSeq);
        task.setNodeName("审核");
        task.setAssigneeUserId(assignee);
        task.setStatus("PENDING");
        task.setCreatedAt(createdAt);
        return task;
    }

    private static ApprovalInstance instance(long id, String bizType, String bizId) {
        ApprovalInstance instance = new ApprovalInstance();
        instance.setInstanceId(id);
        instance.setBizType(bizType);
        instance.setBizId(bizId);
        instance.setTitle("测试单");
        return instance;
    }

    @Test
    void severityLadderBoundaries() {
        assertEquals("MEDIUM", ApprovalTimeoutScheduler.severityFor(24));
        assertEquals("MEDIUM", ApprovalTimeoutScheduler.severityFor(47));
        assertEquals("HIGH", ApprovalTimeoutScheduler.severityFor(48));
        assertEquals("HIGH", ApprovalTimeoutScheduler.severityFor(71));
        assertEquals("CRITICAL", ApprovalTimeoutScheduler.severityFor(72));
    }

    @Test
    void scanReportsOverdueNodeOncePerNodeWithEscalatedSeverity() {
        Instant now = Instant.now();
        // 节点 1 等待 30h（MEDIUM，会签两人只一张卡）；节点 2 等待 50h（HIGH）
        when(tasks.findPendingCreatedBefore(any(), anyInt())).thenReturn(List.of(
                task(1L, 1, 11L, now.minus(30, ChronoUnit.HOURS)),
                task(1L, 1, 12L, now.minus(29, ChronoUnit.HOURS)),
                task(2L, 1, 13L, now.minus(50, ChronoUnit.HOURS))));
        when(instances.selectById(1L)).thenReturn(instance(1L, "INVENTORY_LOSS_ADJUSTMENT", "IL1"));
        when(instances.selectById(2L)).thenReturn(instance(2L, "PURCHASE_ORDER", "PO1"));
        when(exceptionMapper.findOpenByExceptionType(anyString(), anyInt())).thenReturn(List.of());

        int[] result = scheduler.scanOnce(now);
        // 幂等：重复扫描命中同一 dedupScope，不产生新卡（去重在 OpsExceptionService）
        scheduler.scanOnce(now);

        assertEquals(2, result[0]);
        // 同轮扫描：失效指派补发 + 48h 升级通知超管（各一次，重复扫描各再一次）
        verify(workflow, times(2)).repairInvalidPendingAssignees();
        verify(workflow, times(2)).escalateOverdueToSuperAdmins(any());
        verify(exceptions, times(2)).report(eq("APPROVAL_TIMEOUT"), eq("MEDIUM"),
                any(), eq("1:1"), contains("30"), contains("INVENTORY_LOSS_ADJUSTMENT/IL1"));
        verify(exceptions, times(2)).report(eq("APPROVAL_TIMEOUT"), eq("HIGH"),
                any(), eq("2:1"), contains("50"), contains("PURCHASE_ORDER/PO1"));
    }

    @Test
    void scanResolvesCardWhenNodeHandled() {
        Instant now = Instant.now();
        when(tasks.findPendingCreatedBefore(any(), anyInt())).thenReturn(List.of());
        OpsException card = new OpsException();
        card.setExceptionType("APPROVAL_TIMEOUT");
        card.setDedupKey("APPROVAL_TIMEOUT:9:2");
        card.setStatus("OPEN");
        when(exceptionMapper.findOpenByExceptionType(eq("APPROVAL_TIMEOUT"), anyInt()))
                .thenReturn(List.of(card));
        ApprovalTask done = task(9L, 2, 11L, now.minus(30, ChronoUnit.HOURS));
        done.setStatus("APPROVED");
        when(tasks.findByInstanceIdAndNodeSeq(9L, 2)).thenReturn(List.of(done));

        int[] result = scheduler.scanOnce(now);

        assertEquals(0, result[0]);
        assertEquals(1, result[1]);
        verify(exceptions).resolveSystem(eq("APPROVAL_TIMEOUT"), eq("9:2"), contains("已处理"));
        verify(exceptions, never()).report(anyString(), anyString(), any(), anyString(),
                anyString(), anyString());
    }

    @Test
    void scanKeepsCardWhileNodeStillPending() {
        Instant now = Instant.now();
        when(tasks.findPendingCreatedBefore(any(), anyInt())).thenReturn(List.of());
        OpsException card = new OpsException();
        card.setExceptionType("APPROVAL_TIMEOUT");
        card.setDedupKey("APPROVAL_TIMEOUT:9:2");
        card.setStatus("OPEN");
        when(exceptionMapper.findOpenByExceptionType(eq("APPROVAL_TIMEOUT"), anyInt()))
                .thenReturn(List.of(card));
        when(tasks.findByInstanceIdAndNodeSeq(9L, 2))
                .thenReturn(List.of(task(9L, 2, 11L, now.minus(30, ChronoUnit.HOURS))));

        int[] result = scheduler.scanOnce(now);

        assertEquals(0, result[1]);
        verify(exceptions, never()).resolveSystem(anyString(), anyString(), anyString());
    }
}
