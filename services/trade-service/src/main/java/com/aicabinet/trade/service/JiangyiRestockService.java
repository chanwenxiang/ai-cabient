package com.aicabinet.trade.service;

import com.aicabinet.trade.client.JiangyiRestockClient;
import com.aicabinet.trade.domain.DeviceSkuInventory;
import com.aicabinet.trade.domain.DeviceSkuPrice;
import com.aicabinet.trade.domain.JiangyiDevice;
import com.aicabinet.trade.domain.JiangyiSkuJiangyiLink;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.dto.JiangyiRestockDtos.CabinetCaptureProduct;
import com.aicabinet.trade.dto.JiangyiRestockDtos.RestockLine;
import com.aicabinet.trade.dto.JiangyiRestockDtos.RestockProgress;
import com.aicabinet.trade.dto.JiangyiRestockDtos.RestockSubmitCommand;
import com.aicabinet.trade.dto.JiangyiRestockDtos.RestockSubmitResult;
import com.aicabinet.trade.mapper.DeviceSkuInventoryMapper;
import com.aicabinet.trade.mapper.DeviceSkuPriceMapper;
import com.aicabinet.trade.mapper.JiangyiSkuJiangyiLinkMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * §7.11/§7.12 整单提交器：把「该层最终库存」从我方柜内清单生成并提交给将邑。
 *
 * <p><b>语义红线</b>：一次提交 = 该层补货后的最终库存，未列出的商品会被下架（§7.11）。
 * 因此提交必须带 {@code confirmDelist} 显式确认；{@code products:[]} 清层是否合法文档未证实
 * （附录 B 未覆盖）⇒ 空清单一律拒绝，清层走单独流程。</p>
 *
 * <p><b>重试幂等</b>：{@code requestId} 由 (deviceId, floorNum, 排序后的行内容) 哈希派生——
 * 同内容重试同号（附录 B「识别模板尚未生成」= 同号稍后重试），内容变化自动换号
 * （附录 B「补货内容已变更」= 换新号）。</p>
 *
 * <p>清单来源是<b>柜内库存 + 挂接条码 + 我方售价</b>，只放行商品状态为
 * {@code READY}（已有识别资料，免采集）或 {@code CABINET_PENDING}（手机图审核通过、可补货）
 * 的挂接；无挂接/无条码/状态未就绪的 SKU 一律跳过并标注原因，提交时同样拒绝未就绪条码，
 * 避免把尚未完成采集审核的商品上架。</p>
 */
@Service
public class JiangyiRestockService {

    private static final Logger log = LoggerFactory.getLogger(JiangyiRestockService.class);

    /** 可上架的商品状态：READY 免采集 / CABINET_PENDING 手机图审核通过。 */
    private static final Set<String> RESTOCK_READY_STATES = Set.of("READY", "CABINET_PENDING");

    private final JiangyiRestockClient restockClient;
    private final JiangyiDeviceDirectory deviceDirectory;
    private final DeviceSkuInventoryMapper inventoryMapper;
    private final SkuCatalogMapper skuCatalogMapper;
    private final JiangyiSkuJiangyiLinkMapper linkMapper;
    private final DeviceSkuPriceMapper priceMapper;
    private final MerchantSkuPricingService pricingService;
    private final AdminAuditService auditService;
    private final OpsExceptionService opsExceptionService;

    @Value("${JIANGYI_AUTO_RESTOCK_SYNC:true}")
    private boolean autoRestockSync;

    public JiangyiRestockService(JiangyiRestockClient restockClient,
                                 JiangyiDeviceDirectory deviceDirectory,
                                 DeviceSkuInventoryMapper inventoryMapper,
                                 SkuCatalogMapper skuCatalogMapper,
                                 JiangyiSkuJiangyiLinkMapper linkMapper,
                                 DeviceSkuPriceMapper priceMapper,
                                 MerchantSkuPricingService pricingService,
                                 AdminAuditService auditService,
                                 OpsExceptionService opsExceptionService) {
        this.restockClient = restockClient;
        this.deviceDirectory = deviceDirectory;
        this.inventoryMapper = inventoryMapper;
        this.skuCatalogMapper = skuCatalogMapper;
        this.linkMapper = linkMapper;
        this.priceMapper = priceMapper;
        this.pricingService = pricingService;
        this.auditService = auditService;
        this.opsExceptionService = opsExceptionService;
    }

    public record PreviewLine(String skuId, String skuName, String barCode, int stockNum, long salePriceCents) {}

    public record Preview(List<PreviewLine> lines, List<String> skippedSkus,
                          List<String> skippedReasons) {}

    /** 未纳入本次提交清单的库存商品（§7.11 整层覆盖语义下，未列出的商品会被下架）。 */
    public record SkippedSku(String skuId, String skuName, String reason) {}

    /** 候选柜预览摘要（多柜同步上架候选列表用，不携带售价；skippedItems 为本次不提交、可能被下架的行）。 */
    public record CandidatePreview(boolean containsTarget, String skipReason, int lineCount,
                                   List<SkippedSku> skippedItems) {
        public CandidatePreview(boolean containsTarget, String skipReason, int lineCount) {
            this(containsTarget, skipReason, lineCount, List.of());
        }
    }

    public record SubmitLine(String barCode, int stockNum, long salePriceCents) {}

    public record SubmitCommand(int floorNum, List<SubmitLine> lines, boolean confirmDelist) {}

    public record SubmitResult(String historyNo, RestockProgress progress,
                               List<CabinetCaptureProduct> cabinetCaptureProducts) {}

    /** 该柜当前可上架清单（库存 + 挂接条码 + 售价）；无挂接/未就绪的 SKU 进 skippedSkus。 */
    public Preview preview(String deviceId) {
        requireJiangyiDevice(deviceId);
        var policy = pricingService.loadPromoPolicy();
        List<PreviewLine> lines = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        List<String> skippedReasons = new ArrayList<>();
        for (DeviceSkuInventory inventory : inventoryMapper.findByIdDeviceId(deviceId)) {
            String skuId = inventory.getSkuId();
            SkuCatalog sku = skuCatalogMapper.selectById(skuId);
            if (sku == null) {
                skipped.add(skuId);
                skippedReasons.add(skuId + "（商品不存在）");
                continue;
            }
            // 🔴 BOUND 与 CREATED 都算「已在将邑库」：CREATED 是我方 7.6 新建的商品，
            // 审核通过后同样要上架；只排除 RETIRED（listBySku 已滤）。2026-11-10 实测：
            // 只收 BOUND 会让冰红茶（41175/CREATED）永远进不了预览 ⇒ 7.11 上架不了、
            // 柜内采集永远 onShelf=false（面板看不到、补货后自动同步也会漏掉）。
            List<JiangyiSkuJiangyiLink> active = linkMapper.listBySku(skuId).stream()
                    .filter(l -> "BOUND".equals(l.getSyncStatus()) || "CREATED".equals(l.getSyncStatus()))
                    .toList();
            JiangyiSkuJiangyiLink link = active.stream()
                    .filter(l -> l.getBarCode() != null && !l.getBarCode().isBlank())
                    .filter(l -> isRestockReady(l.getJiangyiState()))
                    .findFirst().orElse(null);
            if (link == null) {
                skipped.add(skuId);
                skippedReasons.add(skuId + "（" + skipReason(active) + "）");
                continue;
            }
            lines.add(new PreviewLine(skuId, sku.getSkuName(), link.getBarCode(),
                    inventory.getQuantity(),
                    pricingService.resolveUnitPriceCents(deviceId, sku, policy)));
        }
        return new Preview(lines, skipped, skippedReasons);
    }

    /**
     * 多柜候选评估摘要（只读、批量）：一次加载全部柜库存、商品、挂接、覆盖价，避免逐柜
     * {@link #preview(String)} 造成的「柜数 × SKU 数」查询放大；判定口径与 preview/submit 一致
     * （候选阶段必须校验售价，submit 会拒绝任意一行 salePriceCents≤0）。
     *
     * <p>售价校验不逐行调用完整定价链：基准价（目录价或启用中的覆盖价）>0 时，临期价仅在
     * >0 才生效、折扣保底 1 分，最终售价必 >0；只有基准价 ≤0 的少数行才复用同一份策略快照
     * 调用 {@link MerchantSkuPricingService#resolveUnitPriceCents(String, SkuCatalog, PricingPromoPolicy)}
     * 核对最终值，避免恢复 N×M 查询放大。</p>
     *
     * 入参 deviceIds 须为已绑定的将邑柜（调用方按绑定与数据范围过滤）。
     */
    public Map<String, CandidatePreview> candidatePreviews(Collection<String> deviceIds, String focusSkuId) {
        if (deviceIds == null || deviceIds.isEmpty()) {
            return new HashMap<>();
        }
        List<String> devices = new ArrayList<>(deviceIds);
        Map<String, List<DeviceSkuInventory>> invByDevice = new LinkedHashMap<>();
        for (DeviceSkuInventory inventory : inventoryMapper.findByIdDeviceIdIn(devices)) {
            invByDevice.computeIfAbsent(inventory.getDeviceId(), k -> new ArrayList<>()).add(inventory);
        }
        Set<String> skuIds = new LinkedHashSet<>();
        for (List<DeviceSkuInventory> rows : invByDevice.values()) {
            for (DeviceSkuInventory inventory : rows) {
                if (inventory.getSkuId() != null && !inventory.getSkuId().isBlank()) {
                    skuIds.add(inventory.getSkuId());
                }
            }
        }
        Map<String, SkuCatalog> skus = new HashMap<>();
        for (SkuCatalog sku : skuCatalogMapper.findBySkuIds(skuIds)) {
            skus.put(sku.getSkuId(), sku);
        }
        Map<String, List<JiangyiSkuJiangyiLink>> linksBySku = new HashMap<>();
        for (JiangyiSkuJiangyiLink link : linkMapper.listBySkus(skuIds)) {
            linksBySku.computeIfAbsent(link.getSkuId(), k -> new ArrayList<>()).add(link);
        }
        Map<String, Map<String, DeviceSkuPrice>> overridesByDevice = new HashMap<>();
        for (DeviceSkuPrice price : priceMapper.findByIdDeviceIdIn(devices)) {
            if (price.getDeviceId() != null && price.getSkuId() != null) {
                overridesByDevice.computeIfAbsent(price.getDeviceId(), k -> new HashMap<>())
                        .put(price.getSkuId(), price);
            }
        }
        PricingPromoPolicy policy = null;
        Map<String, CandidatePreview> out = new LinkedHashMap<>();
        for (String deviceId : devices) {
            int lineCount = 0;
            boolean containsTarget = false;
            String targetSkipReason = null;
            String invalidPriceSku = null;
            List<SkippedSku> skippedItems = new ArrayList<>();
            Map<String, DeviceSkuPrice> overrides = overridesByDevice.getOrDefault(deviceId, Map.of());
            for (DeviceSkuInventory inventory : invByDevice.getOrDefault(deviceId, List.of())) {
                String skuId = inventory.getSkuId();
                boolean isTarget = focusSkuId != null && focusSkuId.equals(skuId);
                if (skuId == null || skuId.isBlank()) {
                    if (isTarget) {
                        targetSkipReason = "无挂接/无条码";
                    }
                    continue;
                }
                SkuCatalog sku = skus.get(skuId);
                if (sku == null) {
                    if (isTarget) {
                        targetSkipReason = "商品不存在";
                    }
                    skippedItems.add(new SkippedSku(skuId, skuId, "商品不存在"));
                    continue;
                }
                String skuName = sku.getSkuName() == null || sku.getSkuName().isBlank()
                        ? skuId : sku.getSkuName();
                List<JiangyiSkuJiangyiLink> active = linksBySku.getOrDefault(skuId, List.of()).stream()
                        .filter(l -> "BOUND".equals(l.getSyncStatus()) || "CREATED".equals(l.getSyncStatus()))
                        .toList();
                JiangyiSkuJiangyiLink link = active.stream()
                        .filter(l -> l.getBarCode() != null && !l.getBarCode().isBlank())
                        .filter(l -> isRestockReady(l.getJiangyiState()))
                        .findFirst().orElse(null);
                if (link == null) {
                    String skip = skipReason(active);
                    if (isTarget) {
                        targetSkipReason = skip;
                    }
                    skippedItems.add(new SkippedSku(skuId, skuName, skip));
                    continue;
                }
                lineCount++;
                if (isTarget) {
                    containsTarget = true;
                }
                if (invalidPriceSku == null) {
                    DeviceSkuPrice override = overrides.get(skuId);
                    int base = override != null && override.isEnabled()
                            ? override.getPriceCents() : sku.getPriceCents();
                    if (base <= 0) {
                        if (policy == null) {
                            policy = pricingService.loadPromoPolicy();
                        }
                        if (pricingService.resolveUnitPriceCents(deviceId, sku, policy) <= 0) {
                            invalidPriceSku = skuId;
                        }
                    }
                }
            }
            String reason = containsTarget ? null
                    : targetSkipReason != null ? targetSkipReason
                    : "该柜库存清单没有它的可上架行（未挂接/未就绪）";
            if (containsTarget && invalidPriceSku != null) {
                containsTarget = false;
                reason = "清单存在未配置售价的商品（" + invalidPriceSku + "），请先设置售价";
            }
            out.put(deviceId, new CandidatePreview(containsTarget, reason, lineCount, List.copyOf(skippedItems)));
        }
        return out;
    }

    /** §7.11 提交该层最终库存；返回 historyNo + 首轮 §7.12 进度（UI 继续轮 progress）。 */
    public SubmitResult submit(Long operatorId, String deviceId, SubmitCommand command) {
        JiangyiDevice device = requireJiangyiDevice(deviceId);
        if (!command.confirmDelist()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "提交即覆盖该层清单：未列出的商品会被下架，请先勾选确认");
        }
        if (command.lines() == null || command.lines().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "清单不能为空：products:[] 清层语义文档未证实，清层请走单独流程");
        }
        List<RestockLine> products = new ArrayList<>();
        List<String> canonical = new ArrayList<>();
        for (SubmitLine line : command.lines()) {
            if (line.barCode() == null || line.barCode().isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "行缺少条码");
            }
            if (line.stockNum() < 0 || line.salePriceCents() <= 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "库存须 ≥0 且售价须 >0（条码 " + line.barCode() + "）");
            }
            Optional<JiangyiSkuJiangyiLink> link = linkMapper.byBarCode(line.barCode().trim());
            if (link.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "条码未挂接到我方 SKU，先建档/挂接再上架：" + line.barCode());
            }
            if (!isRestockReady(link.get().getJiangyiState())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "商品「" + stateLabel(link.get().getJiangyiState())
                                + "」暂不可上架，请先完成手机采集审核：" + line.barCode());
            }
            products.add(new RestockLine(null, line.barCode().trim(), line.stockNum(), line.salePriceCents()));
            canonical.add(line.barCode().trim() + ":" + line.stockNum() + ":" + line.salePriceCents());
        }
        canonical.sort(String::compareTo);
        String requestId = "rs-" + sha256(deviceId + "|" + command.floorNum() + "|" + String.join(",", canonical))
                .substring(0, 40);
        RestockSubmitResult result = restockClient.submitRestock(new RestockSubmitCommand(
                requestId, device.getIdentifier(), command.floorNum(), null, null, products));
        RestockProgress progress = restockClient.restockProgress(device.getIdentifier(), result.historyNo());
        auditService.appendLog(operatorId, "JIANGYI_RESTOCK_SUBMIT", "JIANGYI_DEVICE", deviceId,
                "floorNum=" + command.floorNum() + ",lines=" + products.size()
                        + ",historyNo=" + result.historyNo() + ",requestId=" + requestId);
        log.info("jiangyi restock submitted deviceId={} floor={} lines={} historyNo={} stage={}",
                deviceId, command.floorNum(), products.size(), result.historyNo(), progress.stage());
        return new SubmitResult(result.historyNo(), progress, result.cabinetCaptureProducts());
    }

    /** §7.12 轮询识别参数下发进度（ready=true 才可正常购物）。 */
    public RestockProgress progress(String deviceId, String historyNo) {
        JiangyiDevice device = requireJiangyiDevice(deviceId);
        return restockClient.restockProgress(device.getIdentifier(), historyNo);
    }

    private static boolean isRestockReady(String state) {
        return state != null && RESTOCK_READY_STATES.contains(state);
    }

    /** 未就绪原因（给人看的中文；未知状态保留原始值便于排查）。 */
    private static String stateLabel(String state) {
        if (state == null || state.isBlank()) {
            return "状态未同步，先查商品状态";
        }
        return switch (state) {
            case "READY" -> "已有识别资料（免采集）";
            case "CABINET_PENDING" -> "审核通过，可补货";
            case "NEED_PHONE" -> "待手机采集";
            case "REJECTED" -> "手机图被驳回，需重拍";
            case "REVIEWING" -> "手机图审核中";
            case "CABINET_REVIEWING" -> "柜内图审核中";
            case "NEW" -> "未建档";
            default -> "状态未就绪（" + state + "）";
        };
    }

    private static String skipReason(List<JiangyiSkuJiangyiLink> active) {
        JiangyiSkuJiangyiLink withBarCode = active.stream()
                .filter(l -> l.getBarCode() != null && !l.getBarCode().isBlank())
                .findFirst().orElse(null);
        if (withBarCode == null) {
            return "无挂接/无条码";
        }
        if (!isRestockReady(withBarCode.getJiangyiState())) {
            return stateLabel(withBarCode.getJiangyiState()) + "，暂不可上架";
        }
        return "无挂接/无条码";
    }

    private JiangyiDevice requireJiangyiDevice(String deviceId) {
        JiangyiDevice device = deviceDirectory.findDevice(deviceId);
        if (device == null || device.getIdentifier() == null || device.getIdentifier().isBlank()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "非将邑柜或未登记 identifier：" + deviceId);
        }
        return device;
    }

    private static String sha256(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    /**
     * 补货完成后自动把该柜现行库存同步为将邑该层最终库存（§7.11）。失败告警不阻断补货完成。
     *
     * <p>R22-3（四端审计 2026-11-12）：<b>本通道仅支持单层柜</b>（现网将邑柜均为单层，
     * {@code floorNum} 恒为 1）——§7.11 是「按层全量覆盖 + 未列出即下架」语义，多层柜若走
     * 本通道会把整柜库存写成第 1 层、其余层被厂商侧下架。多层柜必须走运营台手动面板
     * （可选 1–10 层并二次确认）。本地无柜层数据源，若引入多层柜型须先把本开关停用并改造。</p>
     */
    public void syncAfterRestock(String deviceId) {
        if (!autoRestockSync) {
            return;
        }
        try {
            if (!deviceDirectory.isJiangyi(deviceId)) {
                return;
            }
            Preview preview = preview(deviceId);
            if (preview.lines().isEmpty()) {
                return;
            }
            List<SubmitLine> lines = preview.lines().stream()
                    .map(l -> new SubmitLine(l.barCode(), l.stockNum(), l.salePriceCents()))
                    .toList();
            submit(0L, deviceId, new SubmitCommand(1, lines, true));
        } catch (Exception e) {
            // R22-3：失败必须留运营可追的痕——此前只有一条 warn，厂商 5xx/超时/identifier 未登记
            // 时两侧货道从此静默不一致，运营台无任何待办可追（同族路径都报 ops_exception）。
            log.warn("jiangyi auto restock sync skipped deviceId={}: {}", deviceId, e.getMessage());
            try {
                opsExceptionService.report(
                        "JIANGYI_AUTO_RESTOCK_SYNC_FAIL",
                        "MEDIUM",
                        new OpsExceptionService.ExceptionReport.ExceptionRefs(deviceId, null, null, null),
                        "将邑货道自动同步失败",
                        "补货后自动同步将邑货道未成功（floorNum=1 全量覆盖语义），厂商侧在售面可能与我方台账不一致，"
                                + "请到运营台手动面板重新提交最终库存。原因: " + e.getMessage());
            } catch (Exception reportEx) {
                log.error("jiangyi auto restock sync 留痕失败 deviceId={}", deviceId, reportEx);
            }
        }
    }
}