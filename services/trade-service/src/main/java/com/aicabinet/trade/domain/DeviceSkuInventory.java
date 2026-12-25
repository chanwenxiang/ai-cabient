package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.TableField;
import java.time.Instant;
import lombok.Getter;
import lombok.Setter;

@TableName("device_sku_inventory")
@Getter
@Setter
public class DeviceSkuInventory {

    @TableField(exist = false)
    private DeviceSkuInventoryId id;

    private String deviceId;

    private String skuId;

    private int quantity;

    private int capacity;

    private int lowThreshold = 2;

    /** 乐观锁版本；与设备库存分布式锁并存。 */
    private long version;

    private Instant updatedAt;

    /** CB-051：上次配送后库存快照（补货完成后写入；NULL=无补货记录）。 */
    private Integer lastRestockQty;

    /**
     * 无批次账本效期品首次发现时刻（V599，2026-12-24 拍板）：有货+配保质期+无批次账本
     * 时由 ExpiryAutoWriteOffService 落标，7 天宽限自此起算；账本补建/归零后清除。
     * NULL=未发现或已恢复。
     */
    private Instant expiryUntrackedFirstSeenAt;

    /**
     * 无批次账本效期品自动停售时刻（V598）：宽限期满仍无批次账本时置位（柜+SKU 粒度），
     * 消费者列表隐藏且订单扣减入口拒绝；账本补建/归零后清除恢复可售。NULL=可售。
     */
    private Instant expirySaleBlockedAt;


    public DeviceSkuInventoryId getId() {
        if (id == null && deviceId != null && skuId != null) {
            id = new DeviceSkuInventoryId(deviceId, skuId);
        }
        return id;
    }
    public void setId(DeviceSkuInventoryId id) {
        this.id = id;
        if (id != null) {
            this.deviceId = id.getDeviceId();
            this.skuId = id.getSkuId();
        }
    }

}
