package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.IdType;
import java.time.Instant;
import lombok.Getter;
import lombok.Setter;

@TableName("inventory_movement")
@Getter
@Setter
public class InventoryMovement {

    @TableId(type = IdType.AUTO)
    private Long movementId;

    private String deviceId;

    private String skuId;

    private String batchNo;

    private String movementType;

    private int deltaQty;

    /** 成本金额（分）：盘盈入库 = 调整单单位成本快照 × 数量（S-07）；其余流水 NULL。 */
    private Integer costCents;

    private String refType;

    private String refId;

    private Long operatorId;

    private Instant createdAt;

}
