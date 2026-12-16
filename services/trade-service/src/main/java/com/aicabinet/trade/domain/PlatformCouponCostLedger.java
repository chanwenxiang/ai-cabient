package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.Instant;

/**
 * 平台券成本台账（N-002）。
 *
 * <p>仅「自营柜机（{@code device_info.coop_mode=SELF}）+ 订单用券且有抵扣」入账；一行一单
 * （{@code order_id} 唯一）。只记账，不改分账基数 / 钱包 / 微信分账 / 月结口径。</p>
 */
@Data
@TableName("platform_coupon_cost_ledger")
public class PlatformCouponCostLedger {

    public static final String COST_TYPE_PLATFORM_COUPON = "PLATFORM_COUPON";
    public static final String COOP_MODE_SELF = "SELF";

    @TableId(type = IdType.AUTO)
    private Long id;

    private String orderId;

    private Long userCouponId;

    private Long couponDefId;

    private Long activityId;

    private String deviceId;

    private String merchantId;

    private String coopMode;

    private String costType;

    private int originalCostCents;

    private int currentCostCents;

    private int refundedCostCents;

    private Instant occurredAt;

    private Instant createdAt;

    private Instant updatedAt;
}
