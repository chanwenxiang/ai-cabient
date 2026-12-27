package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.Instant;
import lombok.Getter;
import lombok.Setter;

@TableName("user_feedback")
@Getter
@Setter
public class UserFeedback {

    @TableId(type = IdType.AUTO)
    private Long feedbackId;
    private Long userId;
    private String feedbackType;
    private String content;
    private String contactInfo;
    private String deviceId;
    private String sessionId;
    /** V653：提交幂等键（同用户同键唯一；重复提交返回既有记录）。 */
    private String idempotencyKey;
    private String images;
    private Integer rating;
    private String status = "PENDING";
    private Long handlerId;
    private String reply;
    private Instant handledAt;
    private Instant createdAt;
    /** V625 反馈 SLA 截止（投诉24h/故障48h/建议72h）。 */
    private Instant slaDueAt;
    /** V625 分流分类 PAYMENT/DEVICE/PRODUCT/SERVICE/GENERAL。 */
    private String triageCategory;
    /** V625 分流队列 CUSTOMER_SERVICE/OPS_DEVICE/MERCHANT_OPS。 */
    private String routeTo;
    /** V625 处理满意度 1-5（与提交时 rating 分开存）。 */
    private Integer satisfactionRating;
    private String satisfactionComment;
    private Instant satisfactionRatedAt;

}
