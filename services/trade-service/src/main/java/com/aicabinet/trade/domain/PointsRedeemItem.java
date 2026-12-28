package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.Instant;
import lombok.Getter;
import lombok.Setter;

@TableName("points_redeem_item")
@Getter
@Setter
public class PointsRedeemItem {

    @TableId(type = IdType.AUTO)
    private Long itemId;

    private String title;

    private String subtitle;

    private String coverEmoji = "🎁";

    private Integer pointsCost;

    private Long couponDefId;

    private Integer stockTotal = 0;

    private Integer redeemedCount = 0;

    /** V607：每人限兑次数（历史累计兑换数，含已过期退分）；NULL = 默认 3 次，0 = 不限。 */
    private Integer perUserLimit;

    private Integer sortOrder = 0;

    private String status = "ACTIVE";

    private Instant createdAt = Instant.now();

    private Instant updatedAt;

}
