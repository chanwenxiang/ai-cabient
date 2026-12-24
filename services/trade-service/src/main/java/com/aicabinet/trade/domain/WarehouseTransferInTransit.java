package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;
import java.time.LocalDate;

/**
 * V617 C10 调拨在途资产账：发运扣调出仓后、收货入调入仓前，货物资产占用在本账，
 * 不再从两仓库存中消失。恒等式：shipped = received + loss + returned + inTransitQty()。
 * status: IN_TRANSIT / PARTIALLY_RECEIVED / RECEIVED / CLOSED（损耗/退回结清）。
 */
@TableName("warehouse_transfer_in_transit")
@Getter
@Setter
public class WarehouseTransferInTransit {
    @TableId(type = IdType.AUTO)
    private Long transitId;
    private Long transferId;
    private Long lineId;
    private String fromWarehouseId;
    private String toWarehouseId;
    private String skuId;
    private String batchNo;
    private LocalDate expiryDate;
    private int shippedQty;
    private int receivedQty;
    private int lossQty;
    private int returnedQty;
    private String status = "IN_TRANSIT";
    private Instant shippedAt;
    /** 超时异常卡时限：发运 +72h。 */
    private Instant dueAt;
    private Instant lastReceivedAt;
    private Instant overdueAlertedAt;
    private Instant createdAt;
    private Instant updatedAt;

    public int inTransitQty() {
        return shippedQty - receivedQty - lossQty - returnedQty;
    }
}
