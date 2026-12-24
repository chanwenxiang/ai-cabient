package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.Instant;
import lombok.Getter;
import lombok.Setter;

/**
 * 客服动钱台账 + 待审批记录（V625，第六轮售后客服）。
 *
 * <p>一行 = 一次动钱意图（免单/退款/改单/发券，批量发券按总额一行）。
 * 状态机：RESERVED（额度内已预留，执行中）→ EXECUTED / RELEASED（执行失败释放）；
 * 超额度 → PENDING_APPROVAL → APPROVED（待申请人重试消费）/ REJECTED；
 * APPROVED 被重试消费时转 RESERVED → EXECUTED。日累计统计
 * RESERVED+PENDING_APPROVAL+APPROVED+EXECUTED（防拆单/并发绕额度）。
 * 金额整数分。通用数据通道整表写保护（AdminDataManageService 登记）。</p>
 */
@TableName("cs_money_action")
@Getter
@Setter
public class CsMoneyAction {

    @TableId(type = IdType.AUTO)
    private Long actionId;

    /** WAIVE / REFUND / ADJUST / COUPON_ISSUE / COUPON_BATCH_ISSUE */
    private String actionType;

    /** 业务引用：ticketId / orderId / couponDefId:userId / couponDefId:batch:hash */
    private String bizRef;

    private String ticketId;

    private String orderId;

    private Long operatorId;

    /** 金额整数分（long：批量发券总额可超 int 上限，列类型 BIGINT 见 V631）。 */
    private long amountCents;

    /** PLATFORM / MERCHANT / VENDOR / CONSUMER */
    private String responsibilityParty;

    /** RESERVED / PENDING_APPROVAL / APPROVED / REJECTED / EXECUTED / RELEASED */
    private String status;

    private Long approverId;

    private String approvalRemark;

    private Instant decidedAt;

    private Instant executedAt;

    private String detail;

    @TableField(fill = FieldFill.INSERT)
    private Instant createdAt;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private Instant updatedAt;
}
