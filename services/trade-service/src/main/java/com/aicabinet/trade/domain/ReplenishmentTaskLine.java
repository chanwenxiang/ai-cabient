package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.IdType;
import java.time.Instant;
import java.time.LocalDate;
import lombok.Getter;
import lombok.Setter;

@TableName("replenishment_task_line")
@Getter
@Setter
public class ReplenishmentTaskLine {

    @TableId(type = IdType.AUTO)
    private Long lineId;

    private Long taskId;

    private String lineType;

    private String skuId;

    private String batchNo;

    private LocalDate productionDate;

    private LocalDate expiryDate;

    private int quantity;

    private String slotId;

    private boolean applied;

    /** V644 下架治理：责任方（仅 PULL_OFF 行，必填）。 */
    private String responsibleParty;

    /** V644 下架治理：库存去向 RETURN_WAREHOUSE / WRITE_OFF（仅 PULL_OFF 行，必填）。 */
    private String disposition;

    /** V644 下架治理：退仓目标仓（disposition=RETURN_WAREHOUSE 时必填）。 */
    private String returnWarehouseId;

    private Instant createdAt;

}
