package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

/**
 * 备货单明细（CB-104，V567）：保存生成时的库存/容量/建议值快照与商户确认值。
 *
 * <p>{@code lastRestockQty} 取 {@code device_sku_inventory.last_restock_qty}（CB-051 上次配送后库存快照），
 * 对应竞品详情页「当前库存 / 上次配货后库存」两个数。
 */
@TableName("prep_order_item")
@Getter
@Setter
public class PrepOrderItem {

    @TableId(type = IdType.AUTO)
    private Long itemId;

    private Long prepOrderId;

    private String skuId;

    private int currentQty;

    /** 上次配货后库存（无快照时为 NULL） */
    private Integer lastRestockQty;

    private int capacity;

    private int suggestQty;

    private int confirmQty;

    /** 是否已人工核对（竞品「未核对」标签） */
    private boolean checked;

    private int packQty = 1;

    private String unit;
}
