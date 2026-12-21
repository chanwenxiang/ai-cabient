package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.DeviceSkuInventory;
import com.aicabinet.trade.domain.JiangyiDevice;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.dto.JiangyiRestockDtos.RestockProgress;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.DeviceSkuInventoryMapper;
import com.aicabinet.trade.mapper.JiangyiDeviceMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * 多柜批量同步上架（V16 §7.11/§7.12）：商品级采集审核通过后，把同一商品一次同步到多台已有库存的柜机。
 *
 * <p><b>为什么是逐柜复用 {@link JiangyiRestockService} 而不是新协议</b>：§7.11 的语义始终是
 * 「单柜该层最终库存覆盖」，没有跨柜接口；本类只做跨柜编排——逐柜 preview 校验目标 SKU 是否可上架、
 * 再以该柜完整清单提交，避免把「只含目标商品」的局部清单提交上去导致该层其他在售商品被下架。</p>
 *
 * <p><b>安全闸</b>：① 必须显式 confirmDelist；② 逐柜设备范围校验（路径不含 {deviceId}，
 * {@code OpsDeviceScopeInterceptor} 覆盖不到，必须在写之前补 requireDeviceAccess）；
 * ③ 目标 SKU 不在该柜可上架清单时跳过，绝不提交；④ 单批上限 20 台。</p>
 *
 * <p><b>异步化</b>：20 台逐柜 preview+submit 会串行调厂商接口，同步 HTTP 会撞前端 30s 超时并丢结果；
 * 现在 POST 只做参数/范围校验并落内存任务（返回 jobId + 全部 PENDING），由单线程后台执行器逐柜推进，
 * 前端轮询任务快照逐台回显；单柜失败仍不拖累其余柜，任务完成后写汇总审计。</p>
 */
@Service
public class JiangyiMultiShelfService {

    private static final Logger log = LoggerFactory.getLogger(JiangyiMultiShelfService.class);

    public static final int MAX_DEVICES = 20;
    private static final int MAX_FLOOR = 10;
    private static final int MAX_RETAINED_JOBS = 50;
    private static final long JOB_TTL_MILLIS = TimeUnit.HOURS.toMillis(2);

    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_SHELVED = "SHELVED";
    public static final String STATUS_SKIPPED = "SKIPPED";
    public static final String STATUS_FAILED = "FAILED";

    public static final String JOB_RUNNING = "RUNNING";
    public static final String JOB_COMPLETED = "COMPLETED";

    /** ops_exception.exception_type（长度 ≤32，字典由 SysDictBootstrap 静态校验）。 */
    static final String OPS_EXCEPTION_TYPE = "JIANGYI_MULTI_SHELF_FAIL";

    private final JiangyiRestockService restockService;
    private final DeviceSkuInventoryMapper inventoryMapper;
    private final JiangyiDeviceMapper jiangyiDeviceMapper;
    private final DeviceInfoMapper deviceInfoMapper;
    private final SkuCatalogMapper skuCatalogMapper;
    private final MerchantScopeService merchantScopeService;
    private final AdminAuditService auditService;
    private final OpsExceptionService opsExceptionService;
    private final Executor jobExecutor;
    private final Map<String, ShelfJobState> jobs = new ConcurrentHashMap<>();

    @Autowired
    public JiangyiMultiShelfService(JiangyiRestockService restockService,
                                    DeviceSkuInventoryMapper inventoryMapper,
                                    JiangyiDeviceMapper jiangyiDeviceMapper,
                                    DeviceInfoMapper deviceInfoMapper,
                                    SkuCatalogMapper skuCatalogMapper,
                                    MerchantScopeService merchantScopeService,
                                    AdminAuditService auditService,
                                    OpsExceptionService opsExceptionService) {
        this(restockService, inventoryMapper, jiangyiDeviceMapper, deviceInfoMapper, skuCatalogMapper,
                merchantScopeService, auditService, opsExceptionService, newJobExecutor());
    }

    /** 供单测注入同步/手工执行器，确保异步状态机可确定性断言。 */
    JiangyiMultiShelfService(JiangyiRestockService restockService,
                             DeviceSkuInventoryMapper inventoryMapper,
                             JiangyiDeviceMapper jiangyiDeviceMapper,
                             DeviceInfoMapper deviceInfoMapper,
                             SkuCatalogMapper skuCatalogMapper,
                             MerchantScopeService merchantScopeService,
                             AdminAuditService auditService,
                             OpsExceptionService opsExceptionService,
                             Executor jobExecutor) {
        this.restockService = restockService;
        this.inventoryMapper = inventoryMapper;
        this.jiangyiDeviceMapper = jiangyiDeviceMapper;
        this.deviceInfoMapper = deviceInfoMapper;
        this.skuCatalogMapper = skuCatalogMapper;
        this.merchantScopeService = merchantScopeService;
        this.auditService = auditService;
        this.opsExceptionService = opsExceptionService;
        this.jobExecutor = jobExecutor;
    }

    private static ExecutorService newJobExecutor() {
        // 全局单线程串行执行所有多柜任务：避免并发任务同时给多个柜提交导致互相覆盖；线程守护并在销毁时关闭。
        return Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "jiangyi-multi-shelf");
            t.setDaemon(true);
            return t;
        });
    }

    @PreDestroy
    void shutdownJobExecutor() {
        if (jobExecutor instanceof ExecutorService es) {
            es.shutdownNow();
        }
    }

    /** 候选柜（含该 SKU 库存的已绑定将邑柜）；eligible=该柜可按 §7.11 提交该层清单。 */
    public record DeviceCandidate(String deviceId, String deviceName, String identifier, int stockNum,
                                  boolean eligible, String skipReason, int previewLineCount,
                                  List<JiangyiRestockService.SkippedSku> skippedItems) {}

    public record SkuShelfCandidates(String skuId, String skuName, String barCode,
                                     List<DeviceCandidate> devices) {}

    public record BatchDeviceResult(String deviceId, String deviceName, String status, String historyNo,
                                    RestockProgress progress, String message) {}

    /** 异步批量任务快照：PENDING 行随后台逐柜推进更新，status=COMPLETED 表示整批结束。 */
    public record BatchShelfJob(String jobId, String skuId, String skuName, String barCode, int floorNum,
                                int requestedDevices, String status, List<BatchDeviceResult> devices) {}

    /**
     * 列出该 SKU 可同步的其他柜机候选，并按当前数据范围过滤。
     * 候选摘要含逐柜可上架结论、未纳入清单（可能下架）的 skipped 明细。
     */
    public SkuShelfCandidates candidates(Long operatorId, String skuId) {
        SkuCatalog sku = requireSku(skuId);
        Map<String, JiangyiDevice> bound = new LinkedHashMap<>();
        for (JiangyiDevice device : jiangyiDeviceMapper.listBound()) {
            if (device.getIdentifier() != null && !device.getIdentifier().isBlank()) {
                bound.put(device.getDeviceId(), device);
            }
        }
        Set<String> allowed = merchantScopeService.allowedDeviceIds(operatorId);
        Map<String, DeviceSkuInventory> inventoryByDevice = new LinkedHashMap<>();
        for (DeviceSkuInventory inventory : inventoryMapper.findBySkuId(skuId)) {
            if (!bound.containsKey(inventory.getDeviceId())) {
                continue;
            }
            if (allowed != null && !allowed.contains(inventory.getDeviceId())) {
                continue;
            }
            inventoryByDevice.putIfAbsent(inventory.getDeviceId(), inventory);
        }
        if (inventoryByDevice.isEmpty()) {
            return new SkuShelfCandidates(sku.getSkuId(), sku.getSkuName(), sku.getBarcode(), List.of());
        }
        Map<String, DeviceInfo> infoById = new HashMap<>();
        for (DeviceInfo info : deviceInfoMapper.findByDeviceIdIn(inventoryByDevice.keySet())) {
            infoById.put(info.getDeviceId(), info);
        }
        // 一次批量评估全部候选柜（避免逐柜 preview 的 柜数×SKU数 查询放大）
        Map<String, JiangyiRestockService.CandidatePreview> summaries =
                restockService.candidatePreviews(inventoryByDevice.keySet(), skuId);
        List<DeviceCandidate> out = new ArrayList<>(inventoryByDevice.size());
        for (Map.Entry<String, DeviceSkuInventory> entry : inventoryByDevice.entrySet()) {
            String deviceId = entry.getKey();
            JiangyiDevice jd = bound.get(deviceId);
            DeviceInfo info = infoById.get(deviceId);
            JiangyiRestockService.CandidatePreview summary = summaries.get(deviceId);
            if (summary == null) {
                summary = new JiangyiRestockService.CandidatePreview(false,
                        "该柜库存清单没有它的可上架行（未挂接/未就绪）", 0);
            }
            out.add(new DeviceCandidate(deviceId, info == null ? null : info.getDeviceName(),
                    jd.getIdentifier(), entry.getValue().getQuantity(), summary.containsTarget(),
                    summary.containsTarget() ? null : summary.skipReason(), summary.lineCount(),
                    summary.skippedItems() == null ? List.of() : summary.skippedItems()));
        }
        return new SkuShelfCandidates(sku.getSkuId(), sku.getSkuName(), sku.getBarcode(), List.copyOf(out));
    }

    /**
     * 异步启动多柜同步任务：仅做参数/数据范围校验与入队，立即返回 RUNNING 任务快照（逐柜 PENDING）。
     * 真正 preview+submit 由后台单线程逐柜执行，前端轮询 {@link #getShelfJob}。
     */
    public BatchShelfJob startShelfBatch(Long operatorId, String skuId, List<String> rawDeviceIds,
                                         Integer floorNum, boolean confirmDelist) {
        SkuCatalog sku = requireSku(skuId);
        List<String> deviceIds = normalizeDevices(rawDeviceIds);
        int floor = floorNum == null ? 1 : floorNum;
        if (floor < 1 || floor > MAX_FLOOR) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "层号须在 1–" + MAX_FLOOR + " 之间");
        }
        if (!confirmDelist) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "提交即覆盖所选柜机该层清单（未列出的商品会被下架），请先勾选确认");
        }
        // 路径不含 {deviceId}，数据范围拦截器覆盖不到：必须在任何写操作前逐柜校验范围
        for (String deviceId : deviceIds) {
            merchantScopeService.requireDeviceAccess(operatorId, deviceId);
        }
        Map<String, String> names = new HashMap<>();
        for (DeviceInfo info : deviceInfoMapper.findByDeviceIdIn(deviceIds)) {
            names.put(info.getDeviceId(), info.getDeviceName());
        }
        pruneJobs();
        String jobId = UUID.randomUUID().toString().replace("-", "");
        ShelfJobState state = new ShelfJobState(jobId, operatorId, sku, floor, deviceIds, names);
        jobs.put(jobId, state);
        auditService.appendLog(operatorId, "JIANGYI_MULTI_SHELF_SUBMIT", "JIANGYI_SKU", skuId,
                "phase=ENQUEUED,jobId=" + jobId + ",floorNum=" + floor + ",requested=" + deviceIds.size());
        try {
            jobExecutor.execute(() -> runShelfJob(jobId));
        } catch (RuntimeException e) {
            jobs.remove(jobId);
            log.error("jiangyi multi shelf enqueue failed jobId={}", jobId, e);
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "多柜同步任务队列不可用，请稍后重试");
        }
        return state.snapshot;
    }

    /** 查询任务快照：仅任务发起人可查看；任务不存在/已过期/跨操作人统一 404。 */
    public BatchShelfJob getShelfJob(Long operatorId, String skuId, String jobId) {
        String normalizedId = jobId == null ? "" : jobId.trim();
        ShelfJobState state = normalizedId.isEmpty() ? null : jobs.get(normalizedId);
        if (state == null || !state.skuId.equals(skuId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "多柜同步任务不存在或已过期");
        }
        boolean sameOwner = state.operatorId == null ? operatorId == null
                : state.operatorId.equals(operatorId);
        if (!sameOwner) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "多柜同步任务不存在或已过期");
        }
        return state.snapshot;
    }

    private void runShelfJob(String jobId) {
        ShelfJobState state = jobs.get(jobId);
        if (state == null) {
            return;
        }
        try {
            for (String deviceId : state.deviceIds) {
                if (state.isCompleted()) {
                    break;
                }
                String deviceName = state.deviceNames.getOrDefault(deviceId, deviceId);
                BatchDeviceResult result = processDevice(
                        state.operatorId, state.skuId, state.floorNum, deviceId, deviceName);
                state.updateDevice(result);
            }
        } catch (RuntimeException e) {
            String message = "任务异常中断：" + rootMessage(e);
            log.error("jiangyi multi shelf job failed jobId={}", jobId, e);
            for (String deviceId : state.deviceIds) {
                BatchDeviceResult current = state.current(deviceId);
                if (current != null && STATUS_PENDING.equals(current.status())) {
                    state.updateDevice(new BatchDeviceResult(deviceId,
                            state.deviceNames.getOrDefault(deviceId, deviceId),
                            STATUS_FAILED, null, null, message));
                }
            }
        } finally {
            BatchShelfJob done = state.complete();
            long shelved = done.devices().stream().filter(r -> STATUS_SHELVED.equals(r.status())).count();
            long skipped = done.devices().stream().filter(r -> STATUS_SKIPPED.equals(r.status())).count();
            long failed = done.devices().stream().filter(r -> STATUS_FAILED.equals(r.status())).count();
            try {
                auditService.appendLog(state.operatorId, "JIANGYI_MULTI_SHELF_SUBMIT", "JIANGYI_SKU",
                        state.skuId, "phase=COMPLETED,jobId=" + jobId + ",floorNum=" + state.floorNum
                                + ",requested=" + state.deviceIds.size() + ",shelved=" + shelved
                                + ",skipped=" + skipped + ",failed=" + failed);
            } catch (RuntimeException auditEx) {
                log.error("jiangyi multi shelf audit failed jobId={}", jobId, auditEx);
            }
            log.info("jiangyi multi shelf job completed jobId={} skuId={} floor={} requested={} "
                            + "shelved={} skipped={} failed={}",
                    jobId, state.skuId, state.floorNum, state.deviceIds.size(), shelved, skipped, failed);
        }
    }

    private BatchDeviceResult processDevice(Long operatorId, String skuId, int floor,
                                            String deviceId, String deviceName) {
        try {
            JiangyiRestockService.Preview preview = restockService.preview(deviceId);
            boolean containsTarget = preview.lines().stream().anyMatch(l -> skuId.equals(l.skuId()));
            if (!containsTarget) {
                // 该柜没有目标商品或未就绪：不提交，避免整层覆盖把别的东西下架
                return new BatchDeviceResult(deviceId, deviceName, STATUS_SKIPPED, null, null,
                        "该柜不含此 SKU 或商品未就绪，未提交：" + skipReason(preview, skuId));
            }
            List<JiangyiRestockService.SubmitLine> lines = preview.lines().stream()
                    .map(l -> new JiangyiRestockService.SubmitLine(
                            l.barCode(), l.stockNum(), l.salePriceCents()))
                    .toList();
            JiangyiRestockService.SubmitResult submitted = restockService.submit(operatorId, deviceId,
                    new JiangyiRestockService.SubmitCommand(floor, lines, true));
            return new BatchDeviceResult(deviceId, deviceName, STATUS_SHELVED,
                    submitted.historyNo(), submitted.progress(),
                    "已提交该层最终库存，等待识别参数下发");
        } catch (ResponseStatusException e) {
            String msg = e.getReason() == null ? "提交失败" : e.getReason();
            reportFailure(deviceId, skuId, floor, msg);
            return new BatchDeviceResult(deviceId, deviceName, STATUS_FAILED, null, null, msg);
        } catch (RuntimeException e) {
            String msg = rootMessage(e);
            reportFailure(deviceId, skuId, floor, msg);
            return new BatchDeviceResult(deviceId, deviceName, STATUS_FAILED, null, null, msg);
        }
    }

    private void pruneJobs() {
        long now = System.currentTimeMillis();
        jobs.entrySet().removeIf(e -> {
            BatchShelfJob snap = e.getValue().snapshot;
            return snap != null && JOB_COMPLETED.equals(snap.status())
                    && now - e.getValue().createdAtMs > JOB_TTL_MILLIS;
        });
        if (jobs.size() < MAX_RETAINED_JOBS) {
            return;
        }
        int removeCount = jobs.size() - MAX_RETAINED_JOBS + 1;
        jobs.values().stream()
                .filter(s -> s.snapshot != null && JOB_COMPLETED.equals(s.snapshot.status()))
                .sorted(Comparator.comparingLong((ShelfJobState s) -> s.createdAtMs))
                .limit(removeCount)
                .map(s -> s.jobId)
                .forEach(jobs::remove);
    }

    private static String skipReason(JiangyiRestockService.Preview preview, String skuId) {
        String prefix = skuId + "（";
        return preview.skippedReasons().stream()
                .filter(r -> r != null && r.startsWith(prefix))
                .findFirst()
                .map(r -> {
                    String raw = r.substring(prefix.length());
                    return raw.endsWith("）") ? raw.substring(0, raw.length() - 1) : raw;
                })
                .orElse("该柜库存清单没有它的可上架行（未挂接/未就绪）");
    }

    private void reportFailure(String deviceId, String skuId, int floor, String message) {
        log.warn("jiangyi multi shelf failed deviceId={} skuId={} floor={} err={}",
                deviceId, skuId, floor, message);
        try {
            opsExceptionService.report(
                    OPS_EXCEPTION_TYPE,
                    "MEDIUM",
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(deviceId, null, null, null),
                    "将邑多柜同步上架失败",
                    "SKU " + skuId + " 同步到柜机 " + deviceId + " 第 " + floor + " 层失败：" + message);
        } catch (Exception reportEx) {
            log.error("jiangyi multi shelf 异常留痕失败 deviceId={}", deviceId, reportEx);
        }
    }

    private SkuCatalog requireSku(String skuId) {
        if (skuId == null || skuId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "SKU 不能为空");
        }
        SkuCatalog sku = skuCatalogMapper.selectById(skuId);
        if (sku == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "SKU 不存在：" + skuId);
        }
        return sku;
    }

    private static List<String> normalizeDevices(List<String> rawDeviceIds) {
        Set<String> unique = new LinkedHashSet<>();
        if (rawDeviceIds != null) {
            for (String id : rawDeviceIds) {
                if (id != null && !id.isBlank()) {
                    unique.add(id.trim());
                }
            }
        }
        if (unique.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请至少选择一台柜机");
        }
        if (unique.size() > MAX_DEVICES) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "一次最多同步 " + MAX_DEVICES + " 台柜机，请分批提交");
        }
        return List.copyOf(unique);
    }

    private static String rootMessage(Throwable e) {
        Throwable cur = e;
        while (cur.getCause() != null && cur.getCause() != cur) {
            cur = cur.getCause();
        }
        return cur.getMessage() == null || cur.getMessage().isBlank()
                ? cur.getClass().getSimpleName() : cur.getMessage();
    }

    private final class ShelfJobState {
        private final String jobId;
        private final Long operatorId;
        private final String skuId;
        private final String skuName;
        private final String barCode;
        private final int floorNum;
        private final List<String> deviceIds;
        private final Map<String, String> deviceNames;
        private final long createdAtMs = System.currentTimeMillis();
        private final Map<String, BatchDeviceResult> results = new HashMap<>();
        private String jobStatus = JOB_RUNNING;
        private volatile BatchShelfJob snapshot;

        private ShelfJobState(String jobId, Long operatorId, SkuCatalog sku, int floorNum,
                              List<String> deviceIds, Map<String, String> deviceNames) {
            this.jobId = jobId;
            this.operatorId = operatorId;
            this.skuId = sku.getSkuId();
            this.skuName = sku.getSkuName();
            this.barCode = sku.getBarcode();
            this.floorNum = floorNum;
            this.deviceIds = List.copyOf(deviceIds);
            this.deviceNames = new HashMap<>(deviceNames);
            for (String deviceId : deviceIds) {
                results.put(deviceId, new BatchDeviceResult(deviceId,
                        this.deviceNames.getOrDefault(deviceId, deviceId),
                        STATUS_PENDING, null, null, "等待提交"));
            }
            publish();
        }

        private synchronized void updateDevice(BatchDeviceResult result) {
            if (JOB_COMPLETED.equals(jobStatus)) {
                return;
            }
            results.put(result.deviceId(), result);
            publish();
        }

        private synchronized BatchDeviceResult current(String deviceId) {
            return results.get(deviceId);
        }

        private synchronized boolean isCompleted() {
            return JOB_COMPLETED.equals(jobStatus);
        }

        private synchronized BatchShelfJob complete() {
            jobStatus = JOB_COMPLETED;
            publish();
            return snapshot;
        }

        private void publish() {
            List<BatchDeviceResult> ordered = new ArrayList<>(deviceIds.size());
            for (String deviceId : deviceIds) {
                ordered.add(results.get(deviceId));
            }
            snapshot = new BatchShelfJob(jobId, skuId, skuName, barCode, floorNum,
                    deviceIds.size(), jobStatus, List.copyOf(ordered));
        }
    }
}
