package com.aicabinet.trade.mapper;

import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/** 铺货模板导出行（模板头 + 商品行，一模板多行）。 */
@Getter
@Setter
public class DistributionTemplateExportRow {
    private Long templateId;
    private String templateName;
    private String ownerType;
    private String ownerMerchantId;
    private String ownerMerchantName;
    private String templateRemark;
    private Instant createdAt;
    private Long itemId;
    private Long libraryItemId;
    private String skuId;
    private String skuName;
    private String displayName;
    private Integer priceCents;
    private Integer capacity;
    private Integer libraryPriceCents;
    private Integer libraryCapacity;
    private Integer catalogPriceCents;
    private Integer sortOrder;
    private String libraryStatus;
    private Boolean libraryDeleted;
    private String libraryOwnerType;
    private String libraryOwnerMerchantId;
}
