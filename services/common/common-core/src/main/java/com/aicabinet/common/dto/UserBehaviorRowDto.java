package com.aicabinet.common.dto;

import java.math.BigDecimal;
import java.time.Instant;

public record UserBehaviorRowDto(
        Long userId,
        /** 手机号脱敏值（PhoneMask 前 3 后 4），禁止明文下发：本行同时进页面与 CSV 导出 */
        String phone,
        /** 姓名脱敏值（SensitiveMask.name 只留首字），禁止明文下发 */
        String name,
        int orderCount,
        /** 累计消费（元，兼容旧前端） */
        BigDecimal totalSpent,
        /** 累计消费（分） */
        Long totalSpentCents,
        Instant lastOrderAt
) {
    /** 兼容旧调用：lastOrderAt 传 epoch 毫秒的 BigDecimal */
    public UserBehaviorRowDto(
            Long userId,
            String phone,
            String name,
            int orderCount,
            BigDecimal totalSpent,
            BigDecimal lastOrderAtEpochMs
    ) {
        this(
                userId,
                phone,
                name,
                orderCount,
                totalSpent,
                totalSpent == null
                        ? null
                        : totalSpent.movePointRight(2).setScale(0, java.math.RoundingMode.HALF_UP).longValue(),
                lastOrderAtEpochMs == null
                        ? null
                        : Instant.ofEpochMilli(lastOrderAtEpochMs.longValue())
        );
    }
}
