package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.Instant;

/**
 * 大额运营调账冻结待审单（V605）。
 *
 * <p>调账金额绝对值超过阈值（默认 100000 分，system_config
 * {@code merchant.wallet.adjust.freeze_threshold_cents} 可配）时落本单：
 * 正调账先入账再冻结同额（不可提现），负调账已扣减挂账；审批终审通过解冻、
 * 驳回反向冲正。{@code requestNo} 与调账幂等键 / 审批 bizId 三者同值。</p>
 *
 * <p>状态机：HELD → RELEASED（终审通过）/ REVERSED（终审驳回已冲正），
 * CAS 推进，终态不可再动钱。</p>
 */
@Data
@TableName("merchant_wallet_adjust_hold")
public class MerchantWalletAdjustHold {

    public static final String STATUS_HELD = "HELD";
    public static final String STATUS_RELEASED = "RELEASED";
    public static final String STATUS_REVERSED = "REVERSED";

    @TableId(type = IdType.INPUT)
    private String requestNo;

    private String merchantId;

    /** 带符号调账金额（分）：正=入账冻结，负=扣减待审。 */
    private long amountCents;

    private String status = STATUS_HELD;

    private Long operatorId;

    private Long reviewerId;

    private Instant createdAt;

    private Instant updatedAt;
}
