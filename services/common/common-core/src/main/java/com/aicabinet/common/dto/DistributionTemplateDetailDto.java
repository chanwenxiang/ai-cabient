package com.aicabinet.common.dto;

import java.time.Instant;
import java.util.List;

/** 铺货模板详情（头 + 商品行）。 */
public record DistributionTemplateDetailDto(
        Long templateId,
        String templateName,
        String ownerType,
        String ownerMerchantId,
        String ownerMerchantName,
        String remark,
        int itemCount,
        Instant createdAt,
        Instant updatedAt,
        List<DistributionTemplateItemDto> items
) {}
