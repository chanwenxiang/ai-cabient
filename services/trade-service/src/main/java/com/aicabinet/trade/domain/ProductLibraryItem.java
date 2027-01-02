package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * 商品库条目（CB-109，V679）：平台共享（PLATFORM）或商户自有（MERCHANT），必须引用 sku_catalog。
 *
 * <p>商户对平台共享商品只读；商户自有条目可改展示名/覆盖价/容量/状态，但绝不改 sku_catalog 全局状态。
 * priceCents 为整数分（NULL=沿用目录原价）；capacity 默认 8。
 */
@TableName("product_library_item")
@Getter
@Setter
public class ProductLibraryItem {

    public static final String OWNER_PLATFORM = "PLATFORM";
    public static final String OWNER_MERCHANT = "MERCHANT";
    public static final String STATUS_ACTIVE = "ACTIVE";
    public static final String STATUS_INACTIVE = "INACTIVE";
    public static final int DEFAULT_CAPACITY = 8;

    @TableId(type = IdType.AUTO)
    private Long itemId;

    private String ownerType = OWNER_PLATFORM;

    private String ownerMerchantId;

    private String skuId;

    private String displayName;

    private Integer priceCents;

    private int capacity = DEFAULT_CAPACITY;

    private String status = STATUS_ACTIVE;

    private String remark;

    private Long createdBy;

    private Instant createdAt;

    private Long updatedBy;

    private Instant updatedAt;

    @TableLogic(value = "false", delval = "true")
    private Boolean deleted;
}
