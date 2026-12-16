package com.aicabinet.trade.service;

import com.aicabinet.common.dto.PromotionSkuOptionDto;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 营销活动选品读面（2026-12-15 审查 P1-2）。
 *
 * <p>只回 {@link PromotionSkuOptionDto} 四个字段：不外露采购成本 / 最低限价 / 识别置信度等
 * 商品管理字段，也不做分页与关键字搜索（营销选品是下拉，数据量与商品管理页同源）。
 */
@Service
public class PromotionSkuOptionService {

    private final SkuCatalogMapper skuCatalogMapper;

    public PromotionSkuOptionService(SkuCatalogMapper skuCatalogMapper) {
        this.skuCatalogMapper = skuCatalogMapper;
    }

    @Transactional(readOnly = true)
    public List<PromotionSkuOptionDto> listOptions() {
        return skuCatalogMapper.findAllByOrderBySkuIdAsc().stream()
                .map(PromotionSkuOptionService::toOption)
                .toList();
    }

    private static PromotionSkuOptionDto toOption(SkuCatalog sku) {
        return new PromotionSkuOptionDto(
                sku.getSkuId(),
                sku.getSkuName(),
                sku.getPriceCents(),
                sku.getStatus());
    }
}
