package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.IdType;
import java.time.Instant;
import lombok.Getter;
import lombok.Setter;

@TableName("user_coupon")
@Getter
@Setter
public class UserCoupon {

    @TableId(type = IdType.AUTO)
    private Long couponId;

    private Long userId;

    private Long couponDefId;

    private String couponCode;

    private String status = "UNUSED";

    private Instant receivedAt;

    private Instant usedAt;

    private Instant expireAt;

    private Instant remindedAt;

    private String orderId;

    private String deviceId;

    private Integer discountCents;

    private Instant createdAt;

    /**
     * WA-052：发券来源幂等引用（V535）。非 null 时 (user_id, source_ref) 局部唯一，
     * 当前唯一取值 {@code INVITE_INVITER:<inviteeUserId>}——同一邀请人因同一被邀请人
     * 至多一张邀请奖励券；NULL = 非幂等发券路径，语义不变。
     */
    private String sourceRef;

    /** V607：积分兑换发券时实际扣的积分（非兑换券为 NULL）；券过期未用时按此退回积分。 */
    private Integer pointsCost;

    /** V607：过期退积分完成时间（CAS 幂等闸，NULL = 未退）。 */
    private Instant pointsRefundedAt;

    /**
     * V618（C7）：发券时面额/门槛/类型/折扣/有效天数/券名快照。核销、选券、展示一律按快照，
     * 券定义编辑只影响新发券，不追溯已发未用券。存量行由 V618 回填当时定义值；
     * 快照为空（迁移前手工造数等）时服务层回落定义值。
     */
    private String snapshotCouponName;
    private String snapshotCouponType;
    private Integer snapshotDenominationCents;
    private Integer snapshotMinSpendCents;
    private Integer snapshotDiscountPercent;
    private Integer snapshotValidityDays;

    /** V621：冻结时间。原单退款冻结该单积分兑出的未用券时置，status 同步翻 FROZEN（不可核销/选券）。 */
    private Instant frozenAt;

    /** V621：触发冻结的原订单号。 */
    private String frozenSourceOrderId;
}
