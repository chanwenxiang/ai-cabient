package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.Instant;
import lombok.Getter;
import lombok.Setter;

/**
 * V621：积分兑换扣分批次溯源——兑换时 FIFO 实际扣了哪个批次、多少、原到期日。
 *
 * <p>两个用途：①兑换券过期退分按 {@link #lotExpireAt} 恢复（不再永久积分）；
 * ②原订单退款时按 {@link #lotSourceRef}=订单号 溯源冻结该单积分兑出的未用券。
 */
@TableName("points_redeem_lot_allocation")
@Getter
@Setter
public class PointsRedeemLotAllocation {

    @TableId(type = IdType.AUTO)
    private Long allocationId;

    private Long couponId;
    private Long memberId;
    private Long lotId;
    private int points;
    /** 被扣批次原到期日；NULL=原批次不过期（退分恢复为不过期，与原口径一致）。 */
    private Instant lotExpireAt;
    /** 被扣批次来源引用（订单返分批次为订单号）。 */
    private String lotSourceRef;
    private Instant createdAt = Instant.now();
}
