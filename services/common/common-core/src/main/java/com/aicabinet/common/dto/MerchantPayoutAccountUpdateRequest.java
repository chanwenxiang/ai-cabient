package com.aicabinet.common.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * 商户小程序编辑收款账户请求（⑤）：乐观锁 {@code expectedVersion} 必填。
 * 账号留空表示不修改账号，仅改户名/渠道等非敏感字段。
 */
public record MerchantPayoutAccountUpdateRequest(
        @Size(max = 64) String merchantId,
        @NotBlank @Size(max = 32) String accountType,
        @NotBlank @Size(max = 32) String channel,
        @NotBlank @Size(max = 128) String accountName,
        @Size(max = 128) String accountNo,
        @NotNull @Min(0) Integer expectedVersion
) {}
