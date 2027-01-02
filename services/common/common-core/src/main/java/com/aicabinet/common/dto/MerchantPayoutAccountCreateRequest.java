package com.aicabinet.common.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 商户小程序新增收款账户请求（⑤）。
 *
 * <p>🔴 明文账号只在请求体中出现一次，服务端立即加密入库，响应/日志只出掩码。
 */
public record MerchantPayoutAccountCreateRequest(
        /** 目标商户（多商户/上级代发起时必填；单商户可空走绑定商户） */
        @Size(max = 64) String merchantId,
        @NotBlank @Size(max = 32) String accountType,
        @NotBlank @Size(max = 32) String channel,
        @NotBlank @Size(max = 128) String accountName,
        @NotBlank @Size(max = 128) String accountNo,
        Boolean asDefault,
        /** 幂等键（防连点/超时重试）：同主体同键同参数返回首次结果，异参数 409 */
        @NotBlank @Size(min = 8, max = 128) String clientRequestNo
) {}
