package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.DeviceSlot;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.mapper.DeviceSlotMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 开门价目快照：消费者开门时锁定柜内在售 SKU 的目录单价（分），
 * 结算以快照为目录价基数（会员/活动/临期/时段取优逻辑不变、在其上计算），
 * 商户购物中途改价不影响在途会话。无快照的存量会话结算回落现价并告警计数。
 */
@Service
public class PriceSnapshotService {

    private static final Logger log = LoggerFactory.getLogger(PriceSnapshotService.class);

    private final DeviceSlotMapper slotRepository;
    private final SkuCatalogMapper skuCatalogRepository;
    private final MerchantSkuPricingService skuPricingService;
    private final ObjectMapper objectMapper;

    public PriceSnapshotService(DeviceSlotMapper slotRepository,
                                SkuCatalogMapper skuCatalogRepository,
                                MerchantSkuPricingService skuPricingService,
                                ObjectMapper objectMapper) {
        this.slotRepository = slotRepository;
        this.skuCatalogRepository = skuCatalogRepository;
        this.skuPricingService = skuPricingService;
        this.objectMapper = objectMapper;
    }

    /**
     * 抓取柜内启用货道 SKU 的当前目录价，返回 JSON v2
     * {@code {"prices":{skuId:unitPriceCents},"nearExpiryDiscountPerUnitCents":{skuId:cents}}}；
     * 无在售 SKU 返回 null。C4：临期绝对价须带标记进快照，否则结算只见价格不见口径、
     * 会再叠会员/活动折扣；nearExpiryDiscountPerUnitCents 含该 SKU 即临期价成交。
     */
    public String capture(String deviceId) {
        if (deviceId == null || deviceId.isBlank()) {
            return null;
        }
        Map<String, Integer> prices = new LinkedHashMap<>();
        Map<String, Integer> nearExpiryDiscounts = new LinkedHashMap<>();
        for (DeviceSlot slot : slotRepository.findByIdDeviceId(deviceId)) {
            if (!slot.isEnabled() || slot.getAssignedSkuId() == null || slot.getAssignedSkuId().isBlank()) {
                continue;
            }
            String skuId = slot.getAssignedSkuId().trim();
            if (prices.containsKey(skuId)) {
                continue;
            }
            SkuCatalog sku = skuCatalogRepository.findById(skuId).orElse(null);
            if (sku == null) {
                continue;
            }
            MerchantSkuPricingService.PriceQuote quote =
                    skuPricingService.resolveUnitPriceQuote(deviceId, sku);
            if (quote != null && quote.unitPriceCents() > 0) {
                prices.put(skuId, quote.unitPriceCents());
                if (quote.nearExpiryApplied()) {
                    nearExpiryDiscounts.put(skuId, Math.max(0, quote.nearExpiryDiscountPerUnitCents()));
                }
            }
        }
        if (prices.isEmpty()) {
            return null;
        }
        try {
            Map<String, Object> snapshot = new LinkedHashMap<>();
            snapshot.put("prices", prices);
            snapshot.put("nearExpiryDiscountPerUnitCents", nearExpiryDiscounts);
            return objectMapper.writeValueAsString(snapshot);
        } catch (Exception e) {
            log.warn("price snapshot serialize failed device={}", deviceId, e);
            return null;
        }
    }

    /** 解析快照价格；兼容 v1 {skuId:price} 与 v2 {prices:{...}}。空/损坏返回空 Map。 */
    public Map<String, Integer> parse(String json) {
        return parseSection(json, "prices", true);
    }

    /** C4：快照中临期价 SKU 的每件折扣额；含 key 即临期绝对价（值可为 0=夹取后等于原价）。 */
    public Map<String, Integer> parseNearExpiryDiscountPerUnitCents(String json) {
        return parseSection(json, "nearExpiryDiscountPerUnitCents", false);
    }

    private Map<String, Integer> parseSection(String json, String section, boolean positiveOnly) {
        if (json == null || json.isBlank()) {
            return new HashMap<>();
        }
        try {
            com.fasterxml.jackson.databind.JsonNode root = objectMapper.readTree(json);
            // v1 快照无临期段：临期解析必须返回空，不能把价格表误当临期标记
            if (!"prices".equals(section) && !root.has(section)) {
                return new HashMap<>();
            }
            com.fasterxml.jackson.databind.JsonNode node = root.has(section) ? root.get(section) : root;
            if (node == null || !node.isObject()) {
                return new HashMap<>();
            }
            Map<String, Integer> raw = objectMapper.convertValue(node, new TypeReference<>() {});
            if (raw == null || raw.isEmpty()) {
                return new HashMap<>();
            }
            Map<String, Integer> out = new LinkedHashMap<>();
            raw.forEach((skuId, value) -> {
                if (skuId != null && value != null && (!positiveOnly || value > 0)) {
                    out.put(skuId, Math.max(0, value));
                }
            });
            return out;
        } catch (Exception e) {
            log.warn("price snapshot parse failed, fallback to current price", e);
            return new HashMap<>();
        }
    }
}
