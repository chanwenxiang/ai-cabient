package com.aicabinet.common.dto;

import java.time.Instant;

/** 铺货模板列表行（CB-109）。 */
public record DistributionTemplateDto(
        Long templateId,
        String templateName,
        String ownerType,
        String ownerMerchantId,
        String ownerMerchantName,
        String remark,
        int itemCount,
        Instant createdAt,
        Instant updatedAt
) {}
