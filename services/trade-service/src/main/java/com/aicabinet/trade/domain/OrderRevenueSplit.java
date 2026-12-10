package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.IdType;
import java.time.Instant;
import java.time.LocalDate;
import lombok.Getter;
import lombok.Setter;

@TableName("order_revenue_split")
@Getter
@Setter
public class OrderRevenueSplit {

    @TableId(type = IdType.INPUT)
    private String splitId;

    private String orderId;

    private String merchantId;

    private String deviceId;

    private long grossCents;

    private long platformCents;

    private long merchantCents;

    /**
     * 本行生成/重算时生效的平台抽成费率（bps，10000 = 100%）。
     *
     * <p>2026-12-10 复审 #3 方案 A：退款/改单重算必须用「本行当时用的费率」，
     * 而不是当前系统配置 —— 否则历史低费率订单退款会被按今天的费率回溯抽成。
     * 迁移 {@code V560} 已用存量 {@code gross_cents}/{@code platform_cents} 反推回填。
     * {@code null} = 迁移前的未知行，重算时回落当前配置并把结果写回本列。
     */
    private Integer rateBps;

    /** 已因提现冻结延迟、尚未从商户钱包冲回的分账金额（分）。 */
    private long walletReversalPendingCents;

    private String status = "ACCRUED";

    private String wechatOutOrderNo;

    private String wechatTransactionId;

    private String failureReason;

    /** 已提交、待微信确认的分账回退单号 */
    private String wechatPendingReturnNo;

    /** 待确认的分账回退金额（分） */
    private Long wechatPendingReturnCents;

    private String settlementBatchNo;
    private LocalDate settleAfter;
    private Instant settledAt;

    private Instant createdAt;

}
