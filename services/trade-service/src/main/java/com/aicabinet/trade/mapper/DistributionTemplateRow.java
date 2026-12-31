package com.aicabinet.trade.mapper;

import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/** 铺货模板列表查询投影。 */
@Getter
@Setter
public class DistributionTemplateRow {
    private Long templateId;
    private String templateName;
    private String ownerType;
    private String ownerMerchantId;
    private String remark;
    private Instant createdAt;
    private Instant updatedAt;
    private String ownerMerchantName;
    private Integer itemCount;
}
