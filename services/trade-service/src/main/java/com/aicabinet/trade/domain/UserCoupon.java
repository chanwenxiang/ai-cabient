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

}
