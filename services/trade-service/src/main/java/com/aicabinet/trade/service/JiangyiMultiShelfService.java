package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.DeviceSkuInventory;
import com.aicabinet.trade.domain.JiangyiDevice;
import com.aicabinet.trade.domain.JiangyiMultiShelfJob;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.dto.JiangyiRestockDtos.RestockProgress;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.DeviceSkuInventoryMapper;
import com.aicabinet.trade.mapper.JiangyiDeviceMapper;
import com.aicabinet.trade.mapper.JiangyiMultiShelfJobMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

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
    /**
     * 预览/候选清单的层号：库存台账无层字段，preview 是整柜清单而非按层清单。
     * 在按层库存数据源落地前只允许提交到第 1 层——任选 2–10 层会把整柜清单覆盖到
     * 另一层、整层误下架，且 confirmDelist 清单与真实层无关（fail-closed）。
     */
    static final int PREVIEW_FLOOR = 1;
    private static final int MAX_RETAINED_JOBS = 50;
    private static final long JOB_TTL_MILLIS = TimeUnit.HOURS.toMillis(2);
    /** B-2：单柜厂商接口调用上限（超时即标记该柜失败，不阻塞后续柜机/其他任务）。 */
    static final long DEVICE_CALL_TIMEOUT_MS = TimeUnit.SECONDS.toMillis(60);
    /** B-3：RUNNING 超过该时长视为执行实例失联/重启，标记中断失败并允许回收。 */
    static final long RUNNING_STALE_MILLIS = TimeUnit.MINUTES.toMillis(30);
    /** B-2：任务线程池大小（跨任务并行；单任务内部逐柜串行）。 */
    private static final int JOB_POOL_THREADS = 4;
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String INTERRUPTED_DEVICE_MESSAGE =
            "任务执行中断（服务重启或超时），结果未知；请到柜机核实是否已提交，勿重复提交";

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
    private final Executor deviceCallExecutor;
    private final long deviceCallTimeoutMs;
    private final JiangyiMultiShelfJobMapper jobMapper;
    /** 幂等入队锁：同 idempotencyKey 并发双击/重试只建一个 job。 */
    private final Object submitLock = new Object();
    private final Map<String, ShelfJobState> jobs = new ConcurrentHashMap<>();

    @Autowired
    public JiangyiMultiShelfService(JiangyiRestockService restockService,
                                    DeviceSkuInventoryMapper inventoryMapper,
                                    JiangyiDeviceMapper jiangyiDeviceMapper,
                                    DeviceInfoMapper deviceInfoMapper,
                                    SkuCatalogMapper skuCatalogMapper,
                                    MerchantScopeService merchantScopeService,
                                    AdminAuditService auditService,
                                    OpsExceptionService opsExceptionService,
                                    JiangyiMultiShelfJobMapper jobMapper) {
        this(restockService, inventoryMapper, jiangyiDeviceMapper, deviceInfoMapper, skuCatalogMapper,
                merchantScopeService, auditService, opsExceptionService, newJobExecutor(),
                newDeviceCallExecutor(), DEVICE_CALL_TIMEOUT_MS, jobMapper);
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
        this(restockService, inventoryMapper, jiangyiDeviceMapper, deviceInfoMapper, skuCatalogMapper,
                merchantScopeService, auditService, opsExceptionService, jobExecutor,
                null, DEVICE_CALL_TIMEOUT_MS, null);
    }

    /** 供单测注入持久化 mapper / 单柜调用执行器 / 超时阈值。 */
    JiangyiMultiShelfService(JiangyiRestockService restockService,
                             DeviceSkuInventoryMapper inventoryMapper,
                             JiangyiDeviceMapper jiangyiDeviceMapper,
                             DeviceInfoMapper deviceInfoMapper,
                             SkuCatalogMapper skuCatalogMapper,
                             MerchantScopeService merchantScopeService,
                             AdminAuditService auditService,
                             OpsExceptionService opsExceptionService,
                             Executor jobExecutor,
                             Executor deviceCallExecutor,
                             long deviceCallTimeoutMs,
                             JiangyiMultiShelfJobMapper jobMapper) {
        this.restockService = restockService;
        this.inventoryMapper = inventoryMapper;
        this.jiangyiDeviceMapper = jiangyiDeviceMapper;
        this.deviceInfoMapper = deviceInfoMapper;
        this.skuCatalogMapper = skuCatalogMapper;
        this.merchantScopeService = merchantScopeService;
        this.auditService = auditService;
        this.opsExceptionService = opsExceptionService;
        this.jobExecutor = jobExecutor;
        this.deviceCallExecutor = deviceCallExecutor;
        this.deviceCallTimeoutMs = deviceCallTimeoutMs;
        this.jobMapper = jobMapper;
    }

    private static ExecutorService newJobExecutor() {
        // B-2：跨任务并行（固定小池），单任务内部仍逐柜串行，避免一个柜机 hang 阻塞所有运营的操作。
        return Executors.newFixedThreadPool(JOB_POOL_THREADS, r -> {
            Thread t = new Thread(r, "jiangyi-multi-shelf");
            t.setDaemon(true);
            return t;
        });
    }

    private static ExecutorService newDeviceCallExecutor() {
        return Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "jiangyi-multi-shelf-device");
            t.setDaemon(true);
            return t;
        });
    }

    @PreDestroy
    void shutdownJobExecutor() {
        if (jobExecutor instanceof ExecutorService es) {
            es.shutdownNow();
        }
        if (deviceCallExecutor instanceof ExecutorService es) {
            es.shutdownNow();
        }
    }

    /** 候选柜（含该 SKU 库存的已绑定将邑柜）；eligible=该柜可按 §7.11 提交该层清单。 */
    public record DeviceCandidate(String deviceId, String deviceName, String identifier, int stockNum,
                                  boolean eligible, String skipReason, int previewLineCount,
                                  List<JiangyiRestockService.SkippedSku> skippedItems) {}

    /** floorNum 为预览清单所属层（整柜清单恒为 {@link #PREVIEW_FLOOR}），前端据此锁定层号。 */
    public record SkuShelfCandidates(String skuId, String skuName, String barCode, int floorNum,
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
        return candidates(operatorId, skuId, PREVIEW_FLOOR);
    }

    /** 按层取候选：预览清单无层维度，非预览层直接拒绝，不给「清单与层无关」的确认机会。 */
    public SkuShelfCandidates candidates(Long operatorId, String skuId, Integer floorNum) {
        requirePreviewFloor(floorNum);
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
            return new SkuShelfCandidates(sku.getSkuId(), sku.getSkuName(), sku.getBarcode(),
                    PREVIEW_FLOOR, List.of());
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
        return new SkuShelfCandidates(sku.getSkuId(), sku.getSkuName(), sku.getBarcode(),
                PREVIEW_FLOOR, List.copyOf(out));
    }

    /**
     * 异步启动多柜同步任务：仅做参数/数据范围校验与入队，立即返回 RUNNING 任务快照（逐柜 PENDING）。
     * 真正 preview+submit 由后台单线程逐柜执行，前端轮询 {@link #getShelfJob}。
     */
    public BatchShelfJob startShelfBatch(Long operatorId, String skuId, List<String> rawDeviceIds,
                                         Integer floorNum, boolean confirmDelist) {
        return startShelfBatch(operatorId, skuId, rawDeviceIds, floorNum, confirmDelist, null);
    }

    /**
     * 带幂等键启动：前端一次提交意图生成一个键，双击/网络重试同键只建一个 job 并回同一快照；
     * 同键换柜集/层/SKU 属键复用冲突，409 拒绝。无键（旧调用方）保持随机 jobId。
     * 幂等窗口与任务保留期一致（终态 TTL/上限回收后同键可再建，前端每次新意图换新键）。
     */
    public BatchShelfJob startShelfBatch(Long operatorId, String skuId, List<String> rawDeviceIds,
                                         Integer floorNum, boolean confirmDelist,
                                         String idempotencyKey) {
        SkuCatalog sku = requireSku(skuId);
        List<String> deviceIds = normalizeDevices(rawDeviceIds);
        int floor = requirePreviewFloor(floorNum);
        String idemKey = idempotencyKey == null ? "" : idempotencyKey.trim();
        if (idemKey.length() > 128) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "幂等键过长");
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
        synchronized (submitLock) {
            return enqueueShelfJob(operatorId, sku, skuId, floor, deviceIds, names, idemKey);
        }
    }

    private BatchShelfJob enqueueShelfJob(Long operatorId, SkuCatalog sku, String skuId, int floor,
                                          List<String> deviceIds, Map<String, String> names,
                                          String idemKey) {
        pruneJobs();
        String jobId = idemKey.isEmpty()
                ? UUID.randomUUID().toString().replace("-", "")
                : idempotentJobId(operatorId, skuId, idemKey);
        if (!idemKey.isEmpty()) {
            BatchShelfJob existing = existingIdempotentJob(jobId, operatorId, skuId, floor, deviceIds);
            if (existing != null) {
                return existing;
            }
        }
        ShelfJobState state = new ShelfJobState(jobId, operatorId, sku, floor, deviceIds, names);
        jobs.put(jobId, state);
        auditService.appendLog(operatorId, "JIANGYI_MULTI_SHELF_SUBMIT", "JIANGYI_SKU", skuId,
                "phase=ENQUEUED,jobId=" + jobId + ",floorNum=" + floor + ",requested=" + deviceIds.size());
        try {
            jobExecutor.execute(() -> runShelfJob(jobId));
        } catch (RuntimeException e) {
            jobs.remove(jobId);
            // N-1：构造 ShelfJobState 时已 insert 落库，入队失败必须同步删除，避免残留 RUNNING 任务
            if (jobMapper != null) {
                try {
                    jobMapper.deleteById(jobId);
                } catch (RuntimeException cleanupEx) {
                    log.warn("jiangyi multi shelf enqueue cleanup failed jobId={}: {}",
                            jobId, cleanupEx.getMessage());
                }
            }
            log.error("jiangyi multi shelf enqueue failed jobId={}", jobId, e);
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "多柜同步任务队列不可用，请稍后重试");
        }
        return state.snapshot;
    }

    /** 层一致校验：预览清单是整柜清单（无层维度），只允许提交到预览层，其余层拒绝。 */
    private static int requirePreviewFloor(Integer floorNum) {
        int floor = floorNum == null ? PREVIEW_FLOOR : floorNum;
        if (floor != PREVIEW_FLOOR) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "多柜同步预览为整柜清单（库存无层维度），仅支持第 " + PREVIEW_FLOOR
                            + " 层；第 " + floor + " 层须待按层库存数据源落地后开放，避免整层误下架");
        }
        return floor;
    }

    /** jobId 由（操作人, SKU, 幂等键）派生：同键重试落到同一任务行，无需新增幂等列。 */
    private static String idempotentJobId(Long operatorId, String skuId, String idempotencyKey) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest((operatorId + "|" + skuId + "|" + idempotencyKey)
                            .getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest).substring(0, 32);
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    /**
     * 同幂等键已有任务则回其快照（进程内优先，其次持久化行，覆盖重启/跨实例）；
     * 柜集/层/操作人/SKU 任一不一致即键复用冲突 409，不静默串单。
     */
    private BatchShelfJob existingIdempotentJob(String jobId, Long operatorId, String skuId,
                                                int floor, List<String> deviceIds) {
        ShelfJobState inMemory = jobs.get(jobId);
        if (inMemory != null) {
            boolean sameOwner = inMemory.operatorId == null ? operatorId == null
                    : inMemory.operatorId.equals(operatorId);
            if (!sameOwner || !inMemory.skuId.equals(skuId) || inMemory.floorNum != floor
                    || !new java.util.HashSet<>(inMemory.deviceIds)
                            .equals(new java.util.HashSet<>(deviceIds))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "幂等键已被另一多柜同步请求使用，请刷新后重新提交");
            }
            return inMemory.snapshot;
        }
        if (jobMapper != null) {
            JobView view = loadJobView(jobId);
            if (view != null) {
                BatchShelfJob snap = view.snapshot();
                boolean sameOwner = view.operatorId() == null ? operatorId == null
                        : view.operatorId().equals(operatorId);
                java.util.Set<String> snapDevices = new java.util.HashSet<>();
                for (BatchDeviceResult r : snap.devices()) {
                    snapDevices.add(r.deviceId());
                }
                if (!sameOwner || !snap.skuId().equals(skuId) || snap.floorNum() != floor
                        || !snapDevices.equals(new java.util.HashSet<>(deviceIds))) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "幂等键已被另一多柜同步请求使用，请刷新后重新提交");
                }
                return snap;
            }
        }
        return null;
    }

    /** 查询任务快照：仅任务发起人可查看；任务不存在/已过期/跨操作人统一 404。 */
    public BatchShelfJob getShelfJob(Long operatorId, String skuId, String jobId) {
        String normalizedId = jobId == null ? "" : jobId.trim();
        if (normalizedId.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "多柜同步任务不存在或已过期");
        }
        JobView view = loadJobView(normalizedId);
        if (view == null || !view.snapshot().skuId().equals(skuId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "多柜同步任务不存在或已过期");
        }
        boolean sameOwner = view.operatorId() == null ? operatorId == null
                : view.operatorId().equals(operatorId);
        if (!sameOwner) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "多柜同步任务不存在或已过期");
        }
        return view.snapshot();
    }

    private record JobView(BatchShelfJob snapshot, Long operatorId) {}

    /** B-1：优先读持久化任务（跨实例/重启可见）；无 mapper（单测）时回落进程内状态。 */
    private JobView loadJobView(String jobId) {
        if (jobMapper != null) {
            JiangyiMultiShelfJob row = jobMapper.selectById(jobId);
            if (row != null) {
                BatchShelfJob snapshot = snapshotFromRow(row);
                if (JOB_RUNNING.equals(row.getStatus())
                        && System.currentTimeMillis() - lastActivityMs(row) > RUNNING_STALE_MILLIS) {
                    if (!interruptJobRow(row)) {
                        JiangyiMultiShelfJob latest = jobMapper.selectById(row.getJobId());
                        if (latest != null) {
                            row = latest;
                        }
                    }
                    snapshot = snapshotFromRow(row);
                }
                return new JobView(snapshot, row.getOperatorId());
            }
        }
        ShelfJobState state = jobs.get(jobId);
        if (state == null) {
            return null;
        }
        return new JobView(state.snapshot, state.operatorId);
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
                BatchDeviceResult result = processDeviceWithTimeout(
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

    /**
     * B-2：单柜调用加超时上限——任一柜机厂商接口 hang 只把该柜标记失败并继续其余柜，
     * 不再永久占住任务线程。超时/中断都提示结果未知并请到柜机核实，避免运营误重复提交。
     */
    private BatchDeviceResult processDeviceWithTimeout(Long operatorId, String skuId, int floor,
                                                       String deviceId, String deviceName) {
        if (deviceCallExecutor == null) {
            return processDevice(operatorId, skuId, floor, deviceId, deviceName);
        }
        Future<BatchDeviceResult> future = null;
        try {
            future = submitDeviceCall(() ->
                    processDevice(operatorId, skuId, floor, deviceId, deviceName));
            return future.get(deviceCallTimeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            if (future != null) {
                future.cancel(true);
            }
            long seconds = Math.max(1, deviceCallTimeoutMs / 1000);
            String msg = "柜机响应超时（超过 " + seconds + " 秒），结果未知；请到柜机核实是否已提交，勿重复提交";
            reportFailure(deviceId, skuId, floor, msg);
            return new BatchDeviceResult(deviceId, deviceName, STATUS_FAILED, null, null, msg);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (future != null) {
                future.cancel(true);
            }
            String msg = "任务被中断，结果未知；请到柜机核实是否已提交";
            reportFailure(deviceId, skuId, floor, msg);
            return new BatchDeviceResult(deviceId, deviceName, STATUS_FAILED, null, null, msg);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            String msg = rootMessage(cause);
            reportFailure(deviceId, skuId, floor, msg);
            return new BatchDeviceResult(deviceId, deviceName, STATUS_FAILED, null, null, msg);
        }
    }

    private Future<BatchDeviceResult> submitDeviceCall(
            java.util.concurrent.Callable<BatchDeviceResult> call) {
        if (deviceCallExecutor instanceof ExecutorService es) {
            return es.submit(call);
        }
        java.util.concurrent.FutureTask<BatchDeviceResult> task =
                new java.util.concurrent.FutureTask<>(call);
        deviceCallExecutor.execute(task);
        return task;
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

    /**
     * B-3：回收任务。
     * ① RUNNING 超过 {@link #RUNNING_STALE_MILLIS} ⇒ 标记中断失败（不自动重放已下发的提交）；
     * ② 终态任务超过 {@link #JOB_TTL_MILLIS} 删除；
     * ③ 达 {@link #MAX_RETAINED_JOBS} 上限时优先删最老终态；全为活跃任务则拒绝新提交（cap 生效）。
     */
    private void pruneJobs() {
        long now = System.currentTimeMillis();
        if (jobMapper != null) {
            prunePersistedJobs(now);
            return;
        }
        for (ShelfJobState state : jobs.values()) {
            if (state.snapshot != null && JOB_RUNNING.equals(state.snapshot.status())
                    && now - state.createdAtMs > RUNNING_STALE_MILLIS) {
                state.interruptPendingDevices();
            }
        }
        jobs.entrySet().removeIf(e -> {
            BatchShelfJob snap = e.getValue().snapshot;
            return snap != null && JOB_COMPLETED.equals(snap.status())
                    && now - e.getValue().createdAtMs > JOB_TTL_MILLIS;
        });
        enforceRetainedCap(jobs.size(), () -> jobs.values().stream()
                .filter(s -> s.snapshot != null && JOB_COMPLETED.equals(s.snapshot.status()))
                .sorted(Comparator.comparingLong((ShelfJobState s) -> s.createdAtMs))
                .map(s -> s.jobId)
                .limit(1)
                .findFirst()
                .ifPresent(jobs::remove));
        if (jobs.size() >= MAX_RETAINED_JOBS) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "多柜同步任务队列繁忙，请稍后重试");
        }
    }

    private void prunePersistedJobs(long now) {
        List<JiangyiMultiShelfJob> rows = jobMapper.listAllOrderByCreatedAsc();
        for (JiangyiMultiShelfJob row : rows) {
            if (JOB_RUNNING.equals(row.getStatus())
                    && now - lastActivityMs(row) > RUNNING_STALE_MILLIS) {
                interruptJobRow(row);
            }
        }
        rows = jobMapper.listAllOrderByCreatedAsc();
        for (JiangyiMultiShelfJob row : rows) {
            if (JOB_COMPLETED.equals(row.getStatus())
                    && now - row.getCreatedAtMs() > JOB_TTL_MILLIS) {
                jobMapper.deleteById(row.getJobId());
                jobs.remove(row.getJobId());
            }
        }
        enforceRetainedCap(rows.size(), () -> {
            JiangyiMultiShelfJob oldestCompleted = jobMapper.listAllOrderByCreatedAsc().stream()
                    .filter(r -> JOB_COMPLETED.equals(r.getStatus()))
                    .findFirst()
                    .orElse(null);
            if (oldestCompleted != null) {
                jobMapper.deleteById(oldestCompleted.getJobId());
                jobs.remove(oldestCompleted.getJobId());
            }
        });
        if (jobMapper.listAllOrderByCreatedAsc().size() >= MAX_RETAINED_JOBS) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "多柜同步任务队列繁忙，请稍后重试");
        }
    }

    /** 超过 MAX_RETAINED_JOBS 时反复调用 removeOldestTerminal，最多删到 < MAX。 */
    private void enforceRetainedCap(int initialCount, Runnable removeOldestTerminal) {
        int count = initialCount;
        while (count >= MAX_RETAINED_JOBS) {
            int before = currentRetainedCount();
            removeOldestTerminal.run();
            int after = currentRetainedCount();
            if (after >= before) {
                break; // 没有可回收的终态任务
            }
            count = after;
        }
    }

    private int currentRetainedCount() {
        if (jobMapper == null) {
            return jobs.size();
        }
        Long count = jobMapper.selectCount(null);
        return count == null ? 0 : count.intValue();
    }

    private boolean interruptJobRow(JiangyiMultiShelfJob row) {
        List<BatchDeviceResult> devices = new ArrayList<>(parseDevices(row.getDevicesJson()));
        List<BatchDeviceResult> updated = new ArrayList<>(devices.size());
        for (BatchDeviceResult d : devices) {
            if (d != null && STATUS_PENDING.equals(d.status())) {
                updated.add(new BatchDeviceResult(d.deviceId(), d.deviceName(),
                        STATUS_FAILED, null, null, INTERRUPTED_DEVICE_MESSAGE));
            } else {
                updated.add(d);
            }
        }
        String devicesJson = writeDevices(updated);
        Instant now = Instant.now();
        int rows = jobMapper.interruptIfStale(row.getJobId(), row.getUpdatedAt(), devicesJson, now);
        if (rows == 0) {
            return false;
        }
        row.setDevicesJson(devicesJson);
        row.setStatus(JOB_COMPLETED);
        row.setUpdatedAt(now);
        ShelfJobState cached = jobs.get(row.getJobId());
        if (cached != null) {
            cached.interruptPendingDevices();
        }
        return true;
    }

    /** stale 判据取最近一次推进时间（updated_at），旧数据无 updated_at 才回落创建时间。 */
    private static long lastActivityMs(JiangyiMultiShelfJob row) {
        if (row.getUpdatedAt() != null) {
            return row.getUpdatedAt().toEpochMilli();
        }
        if (row.getCreatedAt() != null) {
            return row.getCreatedAt().toEpochMilli();
        }
        Long created = row.getCreatedAtMs();
        return created == null ? 0L : created;
    }

    private BatchShelfJob snapshotFromRow(JiangyiMultiShelfJob row) {
        List<BatchDeviceResult> devices = parseDevices(row.getDevicesJson());
        int requested = row.getRequestedDevices() == null
                ? devices.size() : row.getRequestedDevices();
        return new BatchShelfJob(row.getJobId(), row.getSkuId(), row.getSkuName(), row.getBarCode(),
                row.getFloorNum() == null ? 1 : row.getFloorNum(), requested,
                row.getStatus(), devices);
    }

    private static String writeDevices(List<BatchDeviceResult> devices) {
        try {
            return JSON.writeValueAsString(devices == null ? List.of() : devices);
        } catch (Exception e) {
            throw new IllegalStateException("多柜同步任务结果序列化失败", e);
        }
    }

    private static List<BatchDeviceResult> parseDevices(String devicesJson) {
        if (devicesJson == null || devicesJson.isBlank()) {
            return List.of();
        }
        try {
            return JSON.readValue(devicesJson, new TypeReference<List<BatchDeviceResult>>() {});
        } catch (Exception e) {
            log.error("jiangyi multi shelf job devices json parse failed", e);
            return List.of();
        }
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
                    "多柜商品上架失败",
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
        private boolean persisted;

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
            syncToDb();
        }

        /** B-1：把当前快照持久化（任务首次落库失败直接抛出，避免提交成功却查不到任务）。 */
        private void syncToDb() {
            if (jobMapper == null || snapshot == null) {
                return;
            }
            boolean first = !persisted;
            try {
                JiangyiMultiShelfJob row = new JiangyiMultiShelfJob();
                row.setJobId(jobId);
                row.setOperatorId(operatorId);
                row.setSkuId(skuId);
                row.setSkuName(skuName);
                row.setBarCode(barCode);
                row.setFloorNum(floorNum);
                row.setRequestedDevices(deviceIds.size());
                row.setStatus(snapshot.status());
                row.setDevicesJson(writeDevices(snapshot.devices()));
                row.setCreatedAtMs(createdAtMs);
                row.setCreatedAt(Instant.ofEpochMilli(createdAtMs));
                row.setUpdatedAt(Instant.now());
                if (first) {
                    jobMapper.insert(row);
                    persisted = true;
                } else {
                    jobMapper.updateSnapshot(row);
                }
            } catch (RuntimeException e) {
                if (first) {
                    throw e;
                }
                log.error("jiangyi multi shelf job persist failed jobId={}", jobId, e);
            }
        }

        /** 把仍为 PENDING 的柜标记为中断失败并完成（B-3 回收陈旧 RUNNING）。 */
        private synchronized void interruptPendingDevices() {
            if (JOB_COMPLETED.equals(jobStatus)) {
                return;
            }
            for (String deviceId : deviceIds) {
                BatchDeviceResult current = results.get(deviceId);
                if (current != null && STATUS_PENDING.equals(current.status())) {
                    results.put(deviceId, new BatchDeviceResult(deviceId,
                            deviceNames.getOrDefault(deviceId, deviceId),
                            STATUS_FAILED, null, null, INTERRUPTED_DEVICE_MESSAGE));
                }
            }
            jobStatus = JOB_COMPLETED;
            publish();
        }
    }
}
