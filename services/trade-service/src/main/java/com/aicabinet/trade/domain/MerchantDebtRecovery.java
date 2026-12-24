package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * V604 商户欠款追偿记录：退出净额为负时挂一条 OPEN 记录（金额为正数分）。
 * (merchant_id, source) 唯一，插入走 ON CONFLICT DO NOTHING 保幂等。
 */
@TableName("merchant_debt_recovery")
@Getter
@Setter
public class MerchantDebtRecovery {

    public static final String SOURCE_EXIT_SETTLEMENT = "EXIT_SETTLEMENT";
    public static final String STATUS_OPEN = "OPEN";

    @TableId(type = IdType.AUTO)
    private Long debtId;
    private String merchantId;
    private String source = SOURCE_EXIT_SETTLEMENT;
    /** 欠款额（分，正数）。 */
    private Long amountCents;
    private String status = STATUS_OPEN;
    private Long netCents;
    private Long walletBalanceCents;
    private Long depositBalanceCents;
    private Long createdBy;
    private Instant createdAt;
    private Instant updatedAt;
}
