package com.aicabinet.trade.mapper;

import lombok.Getter;
import lombok.Setter;

/** 模板商品行详情投影（模板行 + 商品库条目 + SKU 目录）。 */
@Getter
@Setter
public class DistributionTemplateItemRow {
    private Long itemId;
    private Long templateId;
    private Long libraryItemId;
    private Integer priceCents;
    private Integer capacity;
    private Integer sortOrder;
    private String skuId;
    private String displayName;
    private Integer libraryPriceCents;
    private Integer libraryCapacity;
    private String libraryStatus;
    private Boolean libraryDeleted;
    private String libraryOwnerType;
    private String libraryOwnerMerchantId;
    private String skuName;
    private String barcode;
    private String imageUrl;
    private Integer catalogPriceCents;
}
