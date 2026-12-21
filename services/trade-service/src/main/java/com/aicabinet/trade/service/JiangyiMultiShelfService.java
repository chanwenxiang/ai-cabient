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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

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
 */
@Service
public class JiangyiMultiShelfService {

    private static final Logger log = LoggerFactory.getLogger(JiangyiMultiShelfService.class);

    public static final int MAX_DEVICES = 20;
    private static final int MAX_FLOOR = 10;

    public static final String STATUS_SHELVED = "SHELVED";
    public static final String STATUS_SKIPPED = "SKIPPED";
    public static final String STATUS_FAILED = "FAILED";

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

    public JiangyiMultiShelfService(JiangyiRestockService restockService,
                                    DeviceSkuInventoryMapper inventoryMapper,
                                    JiangyiDeviceMapper jiangyiDeviceMapper,
                                    DeviceInfoMapper deviceInfoMapper,
                                    SkuCatalogMapper skuCatalogMapper,
                                    MerchantScopeService merchantScopeService,
                                    AdminAuditService auditService,
                                    OpsExceptionService opsExceptionService) {
        this.restockService = restockService;
        this.inventoryMapper = inventoryMapper;
        this.jiangyiDeviceMapper = jiangyiDeviceMapper;
        this.deviceInfoMapper = deviceInfoMapper;
        this.skuCatalogMapper = skuCatalogMapper;
        this.merchantScopeService = merchantScopeService;
        this.auditService = auditService;
        this.opsExceptionService = opsExceptionService;
    }

    /** 候选柜（含该 SKU 库存的已绑定将邑柜）；eligible=该柜可按 §7.11 提交该层清单。 */
    public record DeviceCandidate(String deviceId, String deviceName, String identifier, int stockNum,
                                  boolean eligible, String skipReason, int previewLineCount) {}

    public record SkuShelfCandidates(String skuId, String skuName, String barCode,
                                     List<DeviceCandidate> devices) {}

    public record BatchDeviceResult(String deviceId, String deviceName, String status, String historyNo,
                                    RestockProgress progress, String message) {}

    public record BatchShelfResult(String skuId, String skuName, String barCode, int floorNum,
                                   int requestedDevices, List<BatchDeviceResult> devices) {}

    /**
     * 列出该 SKU 可同步的其他柜机候选，并按当前数据范围过滤。
     * 每一行先跑一次本柜 preview，只把「可上架 / 跳过原因」带给界面，避免运营点完才看到失败。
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
                    summary.containsTarget() ? null : summary.skipReason(), summary.lineCount()));
        }
        return new SkuShelfCandidates(sku.getSkuId(), sku.getSkuName(), sku.getBarcode(), List.copyOf(out));
    }

    /**
     * 批量把该 SKU 所在柜机同步上架到将邑 §7.11：逐柜独立处理、部分成功逐柜回显。
     * 不抛单项异常拖垮整批；返回每台柜的 SHELVED / SKIPPED / FAILED 与 §7.12 首轮进度。
     */
    public BatchShelfResult shelfToDevices(Long operatorId, String skuId, List<String> rawDeviceIds,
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
        List<BatchDeviceResult> results = new ArrayList<>(deviceIds.size());
        for (String deviceId : deviceIds) {
            String deviceName = names.getOrDefault(deviceId, deviceId);
            try {
                JiangyiRestockService.Preview preview = restockService.preview(deviceId);
                boolean containsTarget = preview.lines().stream().anyMatch(l -> skuId.equals(l.skuId()));
                if (!containsTarget) {
                    // 该柜没有目标商品或未就绪：不提交，避免整层覆盖把别的东西下架
                    results.add(new BatchDeviceResult(deviceId, deviceName, STATUS_SKIPPED, null, null,
                            "该柜不含此 SKU 或商品未就绪，未提交：" + skipReason(preview, skuId)));
                    continue;
                }
                List<JiangyiRestockService.SubmitLine> lines = preview.lines().stream()
                        .map(l -> new JiangyiRestockService.SubmitLine(
                                l.barCode(), l.stockNum(), l.salePriceCents()))
                        .toList();
                JiangyiRestockService.SubmitResult submitted = restockService.submit(operatorId, deviceId,
                        new JiangyiRestockService.SubmitCommand(floor, lines, true));
                results.add(new BatchDeviceResult(deviceId, deviceName, STATUS_SHELVED,
                        submitted.historyNo(), submitted.progress(),
                        "已提交该层最终库存，等待识别参数下发"));
            } catch (ResponseStatusException e) {
                String msg = e.getReason() == null ? "提交失败" : e.getReason();
                results.add(new BatchDeviceResult(deviceId, deviceName, STATUS_FAILED, null, null, msg));
                reportFailure(deviceId, skuId, floor, msg);
            } catch (RuntimeException e) {
                String msg = rootMessage(e);
                results.add(new BatchDeviceResult(deviceId, deviceName, STATUS_FAILED, null, null, msg));
                reportFailure(deviceId, skuId, floor, msg);
            }
        }
        long shelved = results.stream().filter(r -> STATUS_SHELVED.equals(r.status())).count();
        long skipped = results.stream().filter(r -> STATUS_SKIPPED.equals(r.status())).count();
        long failed = results.stream().filter(r -> STATUS_FAILED.equals(r.status())).count();
        auditService.appendLog(operatorId, "JIANGYI_MULTI_SHELF_SUBMIT", "JIANGYI_SKU", skuId,
                "floorNum=" + floor + ",requested=" + deviceIds.size() + ",shelved=" + shelved
                        + ",skipped=" + skipped + ",failed=" + failed);
        log.info("jiangyi multi shelf skuId={} floor={} requested={} shelved={} skipped={} failed={}",
                skuId, floor, deviceIds.size(), shelved, skipped, failed);
        return new BatchShelfResult(sku.getSkuId(), sku.getSkuName(), sku.getBarcode(), floor,
                deviceIds.size(), List.copyOf(results));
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
}
