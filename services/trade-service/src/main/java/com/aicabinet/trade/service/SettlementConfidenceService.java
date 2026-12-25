package com.aicabinet.trade.service;

import com.aicabinet.trade.recognition.RecognizedItem;
import com.aicabinet.trade.recognition.RecognitionOutcome;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
public class SettlementConfidenceService {

    private static final float MEDIUM_BAND_LOW = 0.80f;
    /** SKU 未命中时的扣款阈值兜底（与商品主数据默认一致）。 */
    private static final float DEFAULT_SKU_MIN_CHARGE = 0.92f;
    private static final double DEFAULT_OVERALL_MIN = 0.72d;

    private final SkuCatalogMapper skuCatalogRepository;
    private final SystemConfigService systemConfigService;

    public SettlementConfidenceService(SkuCatalogMapper skuCatalogRepository,
                                       SystemConfigService systemConfigService) {
        this.skuCatalogRepository = skuCatalogRepository;
        this.systemConfigService = systemConfigService;
    }

    /**
     * 二次校验：整体置信度低于全局门槛、单品置信度不足，或存在中等置信度带，
     * 防「识别错但高置信度误扣」。
     * <p>
     * 全局门槛读 {@link SystemConfigService#SETTLEMENT_MIN_CONFIDENCE}；
     * 单品门槛用 SKU {@code minChargeConfidence}。
     */
    public String reviewReasonIfNeeded(RecognitionOutcome recognition) {
        if (recognition.items().isEmpty()) {
            return null;
        }
        float overallMin = (float) systemConfigService.getDouble(
                SystemConfigService.SETTLEMENT_MIN_CONFIDENCE, DEFAULT_OVERALL_MIN);
        if (recognition.overallConfidence() < overallMin) {
            return String.format("整体识别置信度 %.0f%% 低于自动结算门槛 %.0f%%，需人工审核",
                    recognition.overallConfidence() * 100, overallMin * 100);
        }

        List<String> skuIds = recognition.items().stream()
                .map(RecognizedItem::skuId)
                .distinct()
                .toList();
        Map<String, SkuCatalog> skus = skuCatalogRepository.findAllById(skuIds).stream()
                .collect(Collectors.toMap(SkuCatalog::getSkuId, s -> s, (a, b) -> a, java.util.HashMap::new));

        boolean hasMediumBand = false;
        for (RecognizedItem item : recognition.items()) {
            SkuCatalog sku = skus.get(item.skuId());
            float minConf = sku != null ? sku.getMinChargeConfidence() : DEFAULT_SKU_MIN_CHARGE;
            if (item.confidence() < minConf) {
                String name = sku != null ? sku.getSkuName() : item.skuId();
                return String.format("商品「%s」置信度 %.0f%% 低于扣款阈值 %.0f%%，需人工审核",
                        name, item.confidence() * 100, minConf * 100);
            }
            if (item.confidence() >= MEDIUM_BAND_LOW && item.confidence() < minConf + 0.03f) {
                hasMediumBand = true;
            }
        }

        if (hasMediumBand && recognition.overallConfidence() >= 0.90f) {
            return "存在中等置信度商品且整体置信偏高，防误扣需人工审核";
        }
        return null;
    }

    /**
     * 识别异常熔断（2026-12-24 拍板）：厂商无置信度信号（恒 1.0）时置信度闸永不触发，
     * 用金额/件数硬规则替代——单笔目录价合计超上限或总件数超上限即进争议先不扣。
     * 金额按 SKU 目录价 {@code priceCents} 估算（不含柜机价覆盖/活动/会员价，属异常判定
     * 而非结算定价，结算仍走 SettlementOrderSupport 全口径）；SKU 未命中无法核价，
     * fail-closed 进人工。本方法即无重力柜真正生效的熔断（默认金额 &gt;¥200 / 件数 &gt;20 /
     * 未命中目录；2026-12-25 用户拍板由 ¥100/10 件放宽）；
     * {@code blocksSilentSettle} 的重力不一致判定只查 modelVersion 子串，
     * 将邑链路从不写入该标记、单门柜无重力秤，故恒不触发，勿以为另有重力防护兜底。
     *
     * @return 非空=熔断原因（进 DISPUTED）；null=放行
     */
    public String anomalyReasonIfNeeded(RecognitionOutcome recognition) {
        if (recognition == null || recognition.items().isEmpty()) {
            return null;
        }
        int maxItems = systemConfigService.getPositiveLimit(
                SystemConfigService.SETTLEMENT_ANOMALY_MAX_ITEMS, 20);
        long totalQty = recognition.items().stream()
                .mapToLong(item -> Math.max(0, item.quantity())).sum();
        if (totalQty > maxItems) {
            return String.format("单次识别总件数 %d 超过异常熔断上限 %d 件，需人工审核",
                    totalQty, maxItems);
        }
        int maxAmountCents = systemConfigService.getPositiveLimit(
                SystemConfigService.SETTLEMENT_ANOMALY_MAX_AMOUNT_CENTS, 20_000);
        List<String> skuIds = recognition.items().stream()
                .map(RecognizedItem::skuId).distinct().toList();
        Map<String, SkuCatalog> skus = skuCatalogRepository.findAllById(skuIds).stream()
                .collect(Collectors.toMap(SkuCatalog::getSkuId, s -> s, (a, b) -> a, java.util.HashMap::new));
        long totalCents = 0L;
        for (RecognizedItem item : recognition.items()) {
            SkuCatalog sku = skus.get(item.skuId());
            if (sku == null) {
                return "识别商品 " + item.skuId() + " 未命中商品目录，无法核价，需人工审核";
            }
            totalCents += (long) Math.max(0, sku.getPriceCents()) * Math.max(0, item.quantity());
        }
        if (totalCents > maxAmountCents) {
            return String.format("单笔识别金额约 ¥%.2f 超过异常熔断上限 ¥%.2f，需人工审核",
                    totalCents / 100.0, maxAmountCents / 100.0);
        }
        return null;
    }
}
