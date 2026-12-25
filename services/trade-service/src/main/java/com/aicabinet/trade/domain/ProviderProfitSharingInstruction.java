package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/** 服务商模式分账指令（V611）。mode: PROFIT_SHARING 分账抽费 / LEASE_BILL 超30%走租赁账单。 */
@TableName("provider_profit_sharing_instruction")
@Getter
@Setter
public class ProviderProfitSharingInstruction {
    @TableId(type = IdType.INPUT)
    private String instructionId;
    private String orderId;
    private String merchantId;
    private String subMchId;
    private int totalAmountCents;
    private int platformFeeCents;
    private int feeBps;
    private String mode;
    /** PENDING / SUBMITTED / RETURN_PENDING / RETURNED / FAILED */
    private String status;
    private int refundReturnCents;
    /** V630：渠道单号（提交/回退成功回写）；lastError 为最近失败原因，成功清空。 */
    private String channelRef;
    private String lastError;
    private Instant createdAt;
    private Instant updatedAt;
}
