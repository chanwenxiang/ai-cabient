package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * 商户订单纠错台账（V685，④）。
 *
 * <p>记录额外退款 / 关单 / 拉黑 / 催缴的幂等凭据与追溯（原订单、操作人、原因、金额）。
 * 不修改历史结算单；额外退款只走支付层原路退回并在此留痕。
 */
@TableName("merchant_order_correction")
@Getter
@Setter
public class MerchantOrderCorrection {

    @TableId(type = IdType.AUTO)
    private Long correctionId;
    private String correctionNo;
    private String clientRequestNo;
    /** EXTRA_REFUND / ORDER_CLOSE / BLACKLIST / UNPAID_REMIND */
    private String correctionType;
    /** PENDING / SUCCEEDED / FAILED（非订单状态机） */
    private String correctionState;
    private String orderId;
    private String sessionId;
    private String merchantId;
    private String deviceId;
    /** 金额（分，整数）；非金额类纠错为 0 */
    private Long amountCents;
    private String reasonCode;
    private String reason;
    private String refundNo;
    private String resultMessage;
    private Long operatorId;
    private String onBehalfMerchantId;
    private String errorMessage;
    private Instant createdAt;
    private Instant updatedAt;
}
