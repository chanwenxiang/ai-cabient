package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.Instant;
import lombok.Getter;
import lombok.Setter;

/**
 * V618（C12）：积分批次账——每笔获得积分一个批次（获得量/剩余量/到期日）。
 *
 * <p>消费（兑换、退款扣回）按到期日 FIFO 扣减批次剩余；过期只扣到期批次的剩余，
 * 不再拿「到期 EARN 面额」去扣可能来自更新批次的可用余额（旧实现多扣清零）。
 * {@code expireAt} 为空 = 不过期批次（兑换券过期退分、存量对账补记）。
 * 不变量：Σ remaining_points = member.available_points（对账兜底见 PointsLotService）。
 */
@TableName("member_points_lot")
@Getter
@Setter
public class MemberPointsLot {

    @TableId(type = IdType.AUTO)
    private Long lotId;

    private Long memberId;

    /** 本批次获得积分（面额）。 */
    private int earnedPoints;

    /** 本批次剩余积分（消费/过期后递减，永不为负）。 */
    private int remainingPoints;

    /** 来源类型：ORDER / REDEEM_REFUND / BACKFILL / RECONCILE 等。 */
    private String sourceType;

    /** 来源引用（订单号、COUPON:&lt;couponId&gt; 等），退款扣回优先扣原订单批次。 */
    private String sourceRef;

    /** 对应 member_points_log.id（存量回填/订单返分），可空。 */
    private Long sourceLogId;

    /** 到期日；NULL = 不过期。 */
    private Instant expireAt;

    /** 本批次已过期结转量（累计）。 */
    private Integer expiredPoints;

    /** 过期结转完成时间（remaining 归零且到期后置）。 */
    private Instant expiredAt;

    /** 临期提醒已发送时间（发送成功才置，失败可重试）。 */
    private Instant remindedAt;

    private Instant createdAt = Instant.now();

    private Instant updatedAt = Instant.now();
}
