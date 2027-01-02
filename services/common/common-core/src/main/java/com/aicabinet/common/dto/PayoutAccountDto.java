package com.aicabinet.common.dto;

import java.time.Instant;

public record PayoutAccountDto(
        Long accountId,
        String accountType,
        String channel,
        String accountName,
        String accountNoMask,
        /** 历史银行字段，仅用于旧记录展示；新账户不再写入。 */
        String bankName,
        String bankBranch,
        String taxNo,
        Boolean isDefault,
        String status,
        Instant createdAt,
        /** 乐观锁版本号（编辑账户时回传 expectedVersion） */
        Integer version
) {
    public PayoutAccountDto(Long accountId, String accountType, String channel, String accountName,
                            String accountNoMask, String bankName, String bankBranch, String taxNo,
                            Boolean isDefault, String status, Instant createdAt) {
        this(accountId, accountType, channel, accountName, accountNoMask, bankName, bankBranch,
                taxNo, isDefault, status, createdAt, null);
    }
}
