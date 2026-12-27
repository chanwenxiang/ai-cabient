package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.DeviceSkuInventory;
import com.aicabinet.trade.domain.JiangyiDevice;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.dto.JiangyiRestockDtos.RestockProgress;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.DeviceSkuInventoryMapper;
import com.aicabinet.trade.mapper.JiangyiDeviceMapper;
import com.aicabinet.trade.mapper.JiangyiMultiShelfJobMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 多柜同步上架编排钉测：候选柜按绑定/库存/数据范围过滤；逐柜提交完整清单（不能只提交目标 SKU）；
 * 目标 SKU 不在该柜可上架清单时跳过不提交；单柜失败不拖垮其余柜并落运营异常；未确认覆盖不得写。
 */
@ExtendWith(MockitoExtension.class)
class JiangyiMultiShelfServiceTest {

    private static final String SKU = "100014";
    private static final String BAR = "6970000000014";
    private static final String OTHER_BAR = "6954767430386";

    @Mock private JiangyiRestockService restockService;
    @Mock private DeviceSkuInventoryMapper inventoryMapper;
    @Mock private JiangyiDeviceMapper jiangyiDeviceMapper;
    @Mock private DeviceInfoMapper deviceInfoMapper;
    @Mock private SkuCatalogMapper skuCatalogMapper;
    @Mock private MerchantScopeService merchantScopeService;
    @Mock private AdminAuditService auditService;
    @Mock private OpsExceptionService opsExceptionService;
    @Mock private JiangyiMultiShelfJobMapper jobMapper;

    private JiangyiMultiShelfService service() {
        return service(Runnable::run);
    }

    private JiangyiMultiShelfService service(Executor jobExecutor) {
        return new JiangyiMultiShelfService(restockService, inventoryMapper, jiangyiDeviceMapper,
                deviceInfoMapper, skuCatalogMapper, merchantScopeService, auditService, opsExceptionService,
                jobExecutor);
    }

    private static SkuCatalog sku() {
        SkuCatalog sku = new SkuCatalog();
        sku.setSkuId(SKU);
        sku.setSkuName("矿富泉泡茶水 1.5L");
        sku.setBarcode(BAR);
        return sku;
    }

    private static JiangyiDevice bound(String deviceId, String identifier) {
        JiangyiDevice d = new JiangyiDevice();
        d.setDeviceId(deviceId);
        d.setIdentifier(identifier);
        d.setStatus("BOUND");
        return d;
    }

    private static DeviceInfo info(String deviceId, String name) {
        DeviceInfo info = new DeviceInfo();
        info.setDeviceId(deviceId);
        info.setDeviceName(name);
        return info;
    }

    private static DeviceSkuInventory inv(String deviceId, int qty) {
        DeviceSkuInventory inv = new DeviceSkuInventory();
        inv.setDeviceId(deviceId);
        inv.setSkuId(SKU);
        inv.setQuantity(qty);
        return inv;
    }

    private static JiangyiRestockService.PreviewLine line(String skuId, String barCode, int stock, long price) {
        return new JiangyiRestockService.PreviewLine(skuId, "商品-" + skuId, barCode, stock, price);
    }

    private static JiangyiRestockService.Preview previewWithTarget() {
        return new JiangyiRestockService.Preview(
                List.of(line(SKU, BAR, 3, 400), line("100015", OTHER_BAR, 1, 200)),
                List.of(), List.of());
    }

    private static RestockProgress progress(boolean ready, String stage) {
        return new RestockProgress(ready, stage, 2, ready ? 2 : 0, List.of(), List.of());
    }

    @Test
    void candidates_filtersToBoundInScopeInventoryAndEvaluatesPreview() {
        when(skuCatalogMapper.selectById(SKU)).thenReturn(sku());
        when(jiangyiDeviceMapper.listBound()).thenReturn(List.of(
                bound("D-A", "CQYB-A"), bound("D-B", "CQYB-B"), bound("D-C", "CQYB-C")));
        when(inventoryMapper.findBySkuId(SKU)).thenReturn(List.of(
                inv("D-A", 3), inv("D-B", 5), inv("D-C", 1)));
        when(merchantScopeService.allowedDeviceIds(9L)).thenReturn(Set.of("D-A"));
        when(deviceInfoMapper.findByDeviceIdIn(any())).thenReturn(List.of(info("D-A", "一号柜")));
        when(restockService.candidatePreviews(any(), eq(SKU))).thenReturn(Map.of(
                "D-A", new JiangyiRestockService.CandidatePreview(true, null, 2,
                        List.of(new JiangyiRestockService.SkippedSku("100015", "冰红茶", "待手机采集，暂不可上架")))));

        JiangyiMultiShelfService.SkuShelfCandidates result = service().candidates(9L, SKU);

        assertEquals(SKU, result.skuId());
        assertEquals(1, result.devices().size());
        var candidate = result.devices().get(0);
        assertEquals("D-A", candidate.deviceId());
        assertEquals("一号柜", candidate.deviceName());
        assertEquals("CQYB-A", candidate.identifier());
        assertEquals(3, candidate.stockNum());
        assertTrue(candidate.eligible());
        assertNull(candidate.skipReason());
        assertEquals(2, candidate.previewLineCount());
        assertEquals(1, candidate.skippedItems().size());
        assertEquals("冰红茶", candidate.skippedItems().get(0).skuName());
        assertEquals("待手机采集，暂不可上架", candidate.skippedItems().get(0).reason());
        verify(restockService).candidatePreviews(Set.of("D-A"), SKU);
        verify(restockService, never()).preview(anyString());
    }

    @Test
    void candidates_reportsSkipReasonWhenTargetNotReady() {
        when(skuCatalogMapper.selectById(SKU)).thenReturn(sku());
        when(jiangyiDeviceMapper.listBound()).thenReturn(List.of(bound("D-A", "CQYB-A")));
        when(inventoryMapper.findBySkuId(SKU)).thenReturn(List.of(inv("D-A", 0)));
        when(merchantScopeService.allowedDeviceIds(9L)).thenReturn(null);
        when(deviceInfoMapper.findByDeviceIdIn(any())).thenReturn(List.of(info("D-A", "一号柜")));
        when(restockService.candidatePreviews(any(), eq(SKU))).thenReturn(Map.of(
                "D-A", new JiangyiRestockService.CandidatePreview(false, "待手机采集，暂不可上架", 0)));

        var candidate = service().candidates(9L, SKU).devices().get(0);

        assertFalse(candidate.eligible());
        assertEquals("待手机采集，暂不可上架", candidate.skipReason());
        verify(restockService, never()).preview(anyString());
    }

    @Test
    void shelfToDevices_submitsFullPreviewLinesForEachSelectedDeviceAndDedupes() {
        when(skuCatalogMapper.selectById(SKU)).thenReturn(sku());
        when(deviceInfoMapper.findByDeviceIdIn(any())).thenReturn(List.of(
                info("D-A", "一号柜"), info("D-B", "二号柜")));
        when(restockService.preview("D-A")).thenReturn(previewWithTarget());
        when(restockService.preview("D-B")).thenReturn(new JiangyiRestockService.Preview(
                List.of(line(SKU, BAR, 2, 400)), List.of(), List.of()));
        when(restockService.submit(eq(8L), eq("D-A"), any())).thenReturn(
                new JiangyiRestockService.SubmitResult("H-A", progress(true, "APPLIED"), List.of()));
        when(restockService.submit(eq(8L), eq("D-B"), any())).thenReturn(
                new JiangyiRestockService.SubmitResult("H-B", progress(false, "BUILDING"), List.of()));

        JiangyiMultiShelfService.BatchShelfJob result =
                service().startShelfBatch(8L, SKU, List.of("D-A", "D-B", "D-A"), 1, true);

        assertEquals(JiangyiMultiShelfService.JOB_COMPLETED, result.status());
        assertEquals(2, result.requestedDevices());
        assertEquals(2, result.devices().size());
        assertEquals("SHELVED", result.devices().get(0).status());
        assertEquals("H-A", result.devices().get(0).historyNo());
        assertTrue(result.devices().get(0).progress().ready());
        assertEquals("SHELVED", result.devices().get(1).status());
        assertEquals("H-B", result.devices().get(1).historyNo());
        assertFalse(result.devices().get(1).progress().ready());

        ArgumentCaptor<JiangyiRestockService.SubmitCommand> captor =
                ArgumentCaptor.forClass(JiangyiRestockService.SubmitCommand.class);
        verify(restockService).submit(eq(8L), eq("D-A"), captor.capture());
        assertEquals(1, captor.getValue().floorNum());
        assertTrue(captor.getValue().confirmDelist());
        assertEquals(2, captor.getValue().lines().size());
        assertEquals(OTHER_BAR, captor.getValue().lines().get(1).barCode());
        verify(merchantScopeService).requireDeviceAccess(8L, "D-A");
        verify(merchantScopeService).requireDeviceAccess(8L, "D-B");
        verify(auditService, times(2)).appendLog(eq(8L), eq("JIANGYI_MULTI_SHELF_SUBMIT"),
                eq("JIANGYI_SKU"), eq(SKU), anyString());
        verify(opsExceptionService, never()).report(any(), any(), any(), any(), any());
    }

    @Test
    void shelfToDevices_skipsDeviceWithoutTargetSkuWithoutSubmitting() {
        when(skuCatalogMapper.selectById(SKU)).thenReturn(sku());
        when(deviceInfoMapper.findByDeviceIdIn(any())).thenReturn(List.of(info("D-A", "一号柜")));
        when(restockService.preview("D-A")).thenReturn(new JiangyiRestockService.Preview(
                List.of(line("100015", OTHER_BAR, 1, 200)),
                List.of(SKU), List.of(SKU + "（待手机采集，暂不可上架）")));

        var result = service().startShelfBatch(8L, SKU, List.of("D-A"), 1, true);

        assertEquals(1, result.devices().size());
        assertEquals("SKIPPED", result.devices().get(0).status());
        assertTrue(result.devices().get(0).message().contains("待手机采集，暂不可上架"));
        verify(restockService, never()).submit(any(), anyString(), any());
        verify(opsExceptionService, never()).report(any(), any(), any(), any(), any());
    }

    @Test
    void shelfToDevices_partialFailureContinuesAndReportsOpsException() {
        when(skuCatalogMapper.selectById(SKU)).thenReturn(sku());
        when(deviceInfoMapper.findByDeviceIdIn(any())).thenReturn(List.of(
                info("D-A", "一号柜"), info("D-B", "二号柜")));
        when(restockService.preview("D-A")).thenReturn(previewWithTarget());
        when(restockService.preview("D-B")).thenReturn(previewWithTarget());
        when(restockService.submit(eq(8L), eq("D-A"), any())).thenThrow(
                new ResponseStatusException(HttpStatus.CONFLICT, "设备标识非法"));
        when(restockService.submit(eq(8L), eq("D-B"), any())).thenReturn(
                new JiangyiRestockService.SubmitResult("H-B", progress(true, "APPLIED"), List.of()));

        var result = service().startShelfBatch(8L, SKU, List.of("D-A", "D-B"), 1, true);

        assertEquals("FAILED", result.devices().get(0).status());
        assertEquals("设备标识非法", result.devices().get(0).message());
        assertEquals("SHELVED", result.devices().get(1).status());
        assertEquals("H-B", result.devices().get(1).historyNo());
        verify(opsExceptionService).report(
                eq(JiangyiMultiShelfService.OPS_EXCEPTION_TYPE), eq("MEDIUM"), any(),
                eq("多柜商品上架失败"), contains("设备标识非法"));
    }

    @Test
    void shelfToDevices_outOfScopeDeviceRejectedBeforeAnySubmit() {
        when(skuCatalogMapper.selectById(SKU)).thenReturn(sku());
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "无权访问")).when(merchantScopeService)
                .requireDeviceAccess(8L, "D-A");

        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> service().startShelfBatch(8L, SKU, List.of("D-A", "D-B"), 1, true));

        assertEquals(403, e.getStatusCode().value());
        verify(restockService, never()).preview(anyString());
        verify(restockService, never()).submit(any(), anyString(), any());
    }

    @Test
    void shelfToDevices_requiresConfirmDelistAndValidatesInput() {
        when(skuCatalogMapper.selectById(SKU)).thenReturn(sku());

        ResponseStatusException noConfirm = assertThrows(ResponseStatusException.class,
                () -> service().startShelfBatch(8L, SKU, List.of("D-A"), 1, false));
        assertEquals(409, noConfirm.getStatusCode().value());
        ResponseStatusException badFloor = assertThrows(ResponseStatusException.class,
                () -> service().startShelfBatch(8L, SKU, List.of("D-A"), 0, true));
        assertEquals(400, badFloor.getStatusCode().value());
        ResponseStatusException empty = assertThrows(ResponseStatusException.class,
                () -> service().startShelfBatch(8L, SKU, List.of(" ", ""), 1, true));
        assertEquals(400, empty.getStatusCode().value());

        List<String> tooMany = new ArrayList<>();
        for (int i = 0; i < JiangyiMultiShelfService.MAX_DEVICES + 1; i++) {
            tooMany.add("D-" + i);
        }
        ResponseStatusException overLimit = assertThrows(ResponseStatusException.class,
                () -> service().startShelfBatch(8L, SKU, tooMany, 1, true));
        assertEquals(400, overLimit.getStatusCode().value());
        verify(restockService, never()).preview(anyString());
        verify(restockService, never()).submit(any(), anyString(), any());
    }

    @Test
    void nonPreviewFloorRejectedForCandidatesAndBatch() {
        // 预览是整柜清单（无层维度）：第 2 层提交会整层误下架，候选与提交都拒绝
        ResponseStatusException candidates = assertThrows(ResponseStatusException.class,
                () -> service().candidates(8L, SKU, 2));
        assertEquals(400, candidates.getStatusCode().value());
        when(skuCatalogMapper.selectById(SKU)).thenReturn(sku());
        ResponseStatusException batch = assertThrows(ResponseStatusException.class,
                () -> service().startShelfBatch(8L, SKU, List.of("D-A"), 2, true, "k-floor"));
        assertEquals(400, batch.getStatusCode().value());
        verify(restockService, never()).submit(any(), anyString(), any());
    }

    @Test
    void sameIdempotencyKeyReturnsSameJobAndSubmitsOnce() {
        when(skuCatalogMapper.selectById(SKU)).thenReturn(sku());
        when(deviceInfoMapper.findByDeviceIdIn(any())).thenReturn(List.of(info("D-A", "一号柜")));
        when(restockService.preview("D-A")).thenReturn(previewWithTarget());
        when(restockService.submit(eq(8L), eq("D-A"), any())).thenReturn(
                new JiangyiRestockService.SubmitResult("H-A", progress(true, "APPLIED"), List.of()));
        JiangyiMultiShelfService svc = service();

        var first = svc.startShelfBatch(8L, SKU, List.of("D-A"), 1, true, "intent-1");
        var retry = svc.startShelfBatch(8L, SKU, List.of("D-A"), 1, true, "intent-1");

        assertEquals(first.jobId(), retry.jobId());
        verify(restockService, times(1)).submit(eq(8L), eq("D-A"), any());
        // 同键换柜集 = 键复用冲突
        ResponseStatusException conflict = assertThrows(ResponseStatusException.class,
                () -> svc.startShelfBatch(8L, SKU, List.of("D-B"), 1, true, "intent-1"));
        assertEquals(409, conflict.getStatusCode().value());
    }

    @Test
    void startShelfBatch_returnsRunningSnapshotThenCompletesAndOnlyOwnerCanRead() {
        when(skuCatalogMapper.selectById(SKU)).thenReturn(sku());
        when(deviceInfoMapper.findByDeviceIdIn(any())).thenReturn(List.of(
                info("D-A", "一号柜"), info("D-B", "二号柜")));
        when(restockService.preview("D-A")).thenReturn(previewWithTarget());
        when(restockService.preview("D-B")).thenReturn(new JiangyiRestockService.Preview(
                List.of(line(SKU, BAR, 2, 400)), List.of(), List.of()));
        when(restockService.submit(eq(8L), eq("D-A"), any())).thenReturn(
                new JiangyiRestockService.SubmitResult("H-A", progress(true, "APPLIED"), List.of()));
        when(restockService.submit(eq(8L), eq("D-B"), any())).thenReturn(
                new JiangyiRestockService.SubmitResult("H-B", progress(false, "BUILDING"), List.of()));

        List<Runnable> queued = new ArrayList<>();
        JiangyiMultiShelfService svc = service(queued::add);

        JiangyiMultiShelfService.BatchShelfJob started =
                svc.startShelfBatch(8L, SKU, List.of("D-A", "D-B"), 1, true);

        assertEquals(JiangyiMultiShelfService.JOB_RUNNING, started.status());
        assertEquals(2, started.devices().size());
        assertEquals(JiangyiMultiShelfService.STATUS_PENDING, started.devices().get(0).status());
        assertEquals("等待提交", started.devices().get(0).message());
        verify(restockService, never()).preview(anyString());
        verify(auditService).appendLog(eq(8L), eq("JIANGYI_MULTI_SHELF_SUBMIT"),
                eq("JIANGYI_SKU"), eq(SKU), contains("phase=ENQUEUED"));

        queued.forEach(Runnable::run);
        JiangyiMultiShelfService.BatchShelfJob done = svc.getShelfJob(8L, SKU, started.jobId());
        assertEquals(JiangyiMultiShelfService.JOB_COMPLETED, done.status());
        assertEquals("SHELVED", done.devices().get(0).status());
        assertEquals("H-A", done.devices().get(0).historyNo());
        assertEquals("SHELVED", done.devices().get(1).status());
        assertEquals("H-B", done.devices().get(1).historyNo());
        verify(auditService).appendLog(eq(8L), eq("JIANGYI_MULTI_SHELF_SUBMIT"),
                eq("JIANGYI_SKU"), eq(SKU), contains("phase=COMPLETED"));

        ResponseStatusException otherOperator = assertThrows(ResponseStatusException.class,
                () -> svc.getShelfJob(9L, SKU, started.jobId()));
        assertEquals(404, otherOperator.getStatusCode().value());
        ResponseStatusException wrongSku = assertThrows(ResponseStatusException.class,
                () -> svc.getShelfJob(8L, "other-sku", started.jobId()));
        assertEquals(404, wrongSku.getStatusCode().value());
        ResponseStatusException missing = assertThrows(ResponseStatusException.class,
                () -> svc.getShelfJob(8L, SKU, "not-exist"));
        assertEquals(404, missing.getStatusCode().value());
    }

    /** B-1：任务快照落库（首次 insert 为 RUNNING，推进/完成 updateById），跨实例/重启可查。 */
    @Test
    void startShelfBatch_persistsJobSnapshotToMapper() {
        when(skuCatalogMapper.selectById(SKU)).thenReturn(sku());
        when(deviceInfoMapper.findByDeviceIdIn(any())).thenReturn(List.of(info("D-A", "一号柜")));
        when(restockService.preview("D-A")).thenReturn(previewWithTarget());
        when(restockService.submit(eq(8L), eq("D-A"), any())).thenReturn(
                new JiangyiRestockService.SubmitResult("H-A", progress(true, "APPLIED"), List.of()));
        JiangyiMultiShelfService svc = new JiangyiMultiShelfService(restockService, inventoryMapper,
                jiangyiDeviceMapper, deviceInfoMapper, skuCatalogMapper, merchantScopeService,
                auditService, opsExceptionService, Runnable::run, null,
                JiangyiMultiShelfService.DEVICE_CALL_TIMEOUT_MS, jobMapper);

        JiangyiMultiShelfService.BatchShelfJob job =
                svc.startShelfBatch(8L, SKU, List.of("D-A"), 1, true);

        ArgumentCaptor<com.aicabinet.trade.domain.JiangyiMultiShelfJob> inserted =
                ArgumentCaptor.forClass(com.aicabinet.trade.domain.JiangyiMultiShelfJob.class);
        verify(jobMapper).insert(inserted.capture());
        assertEquals(job.jobId(), inserted.getValue().getJobId());
        assertEquals(JiangyiMultiShelfService.JOB_RUNNING, inserted.getValue().getStatus());
        ArgumentCaptor<com.aicabinet.trade.domain.JiangyiMultiShelfJob> updated =
                ArgumentCaptor.forClass(com.aicabinet.trade.domain.JiangyiMultiShelfJob.class);
        verify(jobMapper, org.mockito.Mockito.atLeastOnce()).updateSnapshot(updated.capture());
        assertEquals(JiangyiMultiShelfService.JOB_COMPLETED,
                updated.getAllValues().get(updated.getAllValues().size() - 1).getStatus());
    }

    /** B-3：RUNNING 超过阈值（实例重启/失联）⇒ 轮询即标记中断失败并提示到柜机核实，不再永久卡 RUNNING。 */
    @Test
    void getShelfJob_staleRunningRowIsInterruptedFailClosed() {
        com.aicabinet.trade.domain.JiangyiMultiShelfJob row =
                new com.aicabinet.trade.domain.JiangyiMultiShelfJob();
        row.setJobId("JOB-STALE");
        row.setOperatorId(8L);
        row.setSkuId(SKU);
        row.setSkuName("矿富泉泡茶水 1.5L");
        row.setFloorNum(1);
        row.setRequestedDevices(1);
        row.setStatus(JiangyiMultiShelfService.JOB_RUNNING);
        row.setDevicesJson("[{\"deviceId\":\"D-A\",\"deviceName\":\"一号柜\",\"status\":\"PENDING\","
                + "\"historyNo\":null,\"progress\":null,\"message\":\"等待提交\"}]");
        row.setCreatedAtMs(System.currentTimeMillis()
                - JiangyiMultiShelfService.RUNNING_STALE_MILLIS - 1000);
        when(jobMapper.selectById("JOB-STALE")).thenReturn(row);
        when(jobMapper.interruptIfStale(
                org.mockito.ArgumentMatchers.eq("JOB-STALE"),
                org.mockito.ArgumentMatchers.isNull(),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.any())).thenReturn(1);
        JiangyiMultiShelfService svc = new JiangyiMultiShelfService(restockService, inventoryMapper,
                jiangyiDeviceMapper, deviceInfoMapper, skuCatalogMapper, merchantScopeService,
                auditService, opsExceptionService, Runnable::run, null,
                JiangyiMultiShelfService.DEVICE_CALL_TIMEOUT_MS, jobMapper);

        JiangyiMultiShelfService.BatchShelfJob job = svc.getShelfJob(8L, SKU, "JOB-STALE");

        assertEquals(JiangyiMultiShelfService.JOB_COMPLETED, job.status());
        assertEquals(JiangyiMultiShelfService.STATUS_FAILED, job.devices().get(0).status());
        assertTrue(job.devices().get(0).message().contains("核实"));
        verify(jobMapper).interruptIfStale(
                org.mockito.ArgumentMatchers.eq("JOB-STALE"),
                org.mockito.ArgumentMatchers.isNull(),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.any());
    }

    /** N-2：RUNNING 任务以 updated_at（最近推进）判 stale，刚推进过的长任务不得被误中断。 */
    @Test
    void getShelfJob_recentlyUpdatedRunningRowIsNotInterrupted() {
        com.aicabinet.trade.domain.JiangyiMultiShelfJob row =
                new com.aicabinet.trade.domain.JiangyiMultiShelfJob();
        row.setJobId("JOB-ACTIVE");
        row.setOperatorId(8L);
        row.setSkuId(SKU);
        row.setSkuName("矿富泉泡茶水 1.5L");
        row.setFloorNum(1);
        row.setRequestedDevices(1);
        row.setStatus(JiangyiMultiShelfService.JOB_RUNNING);
        row.setDevicesJson("[{\"deviceId\":\"D-A\",\"deviceName\":\"一号柜\",\"status\":\"PENDING\","
                + "\"historyNo\":null,\"progress\":null,\"message\":\"等待提交\"}]");
        row.setCreatedAtMs(System.currentTimeMillis()
                - JiangyiMultiShelfService.RUNNING_STALE_MILLIS - 1000);
        row.setUpdatedAt(java.time.Instant.now());
        when(jobMapper.selectById("JOB-ACTIVE")).thenReturn(row);
        JiangyiMultiShelfService svc = new JiangyiMultiShelfService(restockService, inventoryMapper,
                jiangyiDeviceMapper, deviceInfoMapper, skuCatalogMapper, merchantScopeService,
                auditService, opsExceptionService, Runnable::run, null,
                JiangyiMultiShelfService.DEVICE_CALL_TIMEOUT_MS, jobMapper);

        JiangyiMultiShelfService.BatchShelfJob job = svc.getShelfJob(8L, SKU, "JOB-ACTIVE");

        assertEquals(JiangyiMultiShelfService.JOB_RUNNING, job.status());
        verify(jobMapper, org.mockito.Mockito.never()).interruptIfStale(
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any());
    }

    /** B-2：单柜厂商接口 hang 只让该柜超时失败，后续柜继续成功（不阻塞整批）。 */
    @Test
    void startShelfBatch_deviceTimeoutDoesNotBlockOtherDevices() {
        when(skuCatalogMapper.selectById(SKU)).thenReturn(sku());
        when(deviceInfoMapper.findByDeviceIdIn(any())).thenReturn(List.of(
                info("D-A", "一号柜"), info("D-B", "二号柜")));
        CountDownLatch hang = new CountDownLatch(1);
        when(restockService.preview("D-A")).thenAnswer(inv -> {
            hang.await();
            return previewWithTarget();
        });
        when(restockService.preview("D-B")).thenReturn(previewWithTarget());
        when(restockService.submit(eq(8L), eq("D-B"), any())).thenReturn(
                new JiangyiRestockService.SubmitResult("H-B", progress(true, "APPLIED"), List.of()));
        ExecutorService devicePool = Executors.newFixedThreadPool(2, r -> {
            Thread t = new Thread(r);
            t.setDaemon(true);
            return t;
        });
        try {
            JiangyiMultiShelfService svc = new JiangyiMultiShelfService(restockService, inventoryMapper,
                    jiangyiDeviceMapper, deviceInfoMapper, skuCatalogMapper, merchantScopeService,
                    auditService, opsExceptionService, Runnable::run, devicePool, 80, jobMapper);

            var job = svc.startShelfBatch(8L, SKU, List.of("D-A", "D-B"), 1, true);

            assertEquals("FAILED", job.devices().get(0).status());
            assertTrue(job.devices().get(0).message().contains("超时"));
            assertEquals("SHELVED", job.devices().get(1).status());
            assertEquals("H-B", job.devices().get(1).historyNo());
        } finally {
            hang.countDown();
            devicePool.shutdownNow();
        }
    }
}
