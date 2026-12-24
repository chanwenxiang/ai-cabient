package com.aicabinet.common.dto;

/**
 * 客服赔付标准表（第二轮审查 #10）只读快照：值来自 system_config 的 compensation.* 键
 * （V606 种子），运营台改配置即生效，代码不散落硬编码。金额一律整数分。
 */
public record CompensationPolicyDto(
        boolean mischargeFullRefund,
        int mischargeCouponCents,
        int expiredItemMultiplier,
        int expiredItemCompensationCapCents,
        int disputeOverdueHours,
        int disputeOverdueCouponCents,
        int approvalAutoMaxCents,
        int approvalSupervisorMaxCents) {
}
