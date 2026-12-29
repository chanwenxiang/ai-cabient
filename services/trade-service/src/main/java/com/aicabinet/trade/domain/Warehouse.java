package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.IdType;
import java.time.Instant;
import lombok.Getter;
import lombok.Setter;

@TableName("warehouse")
@Getter
@Setter
public class Warehouse {

    @TableId(type = IdType.INPUT)
    private String warehouseId;

    private String warehouseName;

    private String address;

    private String status = "ACTIVE";

    /** 分仓负责人（补货员）user_info.user_id；空表示未绑人 */
    private Long managerUserId;

    /**
     * V658 经营模式：DIRECT=直营（盘亏线长承担）/ NON_DIRECT=非自营（盘亏商户承担）；
     * null=未配置（盘亏责任方走运营显式申报，未申报记 UNDETERMINED，不猜测）。
     */
    private String operationMode;

    /** V658 非自营仓归属商户 merchant.merchant_id（NON_DIRECT 时必填）。 */
    private String merchantId;

    /** V658 直营仓线长 user_info.user_id（DIRECT 时必填，盘亏承担人）。 */
    private Long lineLeaderUserId;

    private Instant createdAt;

}
