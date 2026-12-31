package com.aicabinet.trade.mapper;

import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/** 商品库条目分页查询投影（含目录/商户联查字段）。 */
@Getter
@Setter
public class ProductLibraryItemRow {
    private Long itemId;
    private String ownerType;
    private String ownerMerchantId;
    private String skuId;
    private String displayName;
    private Integer priceCents;
    private Integer capacity;
    private String status;
    private String remark;
    private Instant createdAt;
    private Instant updatedAt;
    private String skuName;
    private String barcode;
    private String category;
    private Integer catalogPriceCents;
    private String ownerMerchantName;
}
