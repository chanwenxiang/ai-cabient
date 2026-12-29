package com.aicabinet.common.dto;

public record CreateMerchantUserRequest(
        String phoneNumber,
        String password,
        String displayName,
        String roleKey,
        /** M15：邀请归属商户（组织上下文）；多商户账号必填，只绑该商户。 */
        String merchantId
) {
    /** 旧构造器兼容（存量调用方/测试）：merchantId 为空走单商户/多商户校验。 */
    public CreateMerchantUserRequest(String phoneNumber, String password,
                                     String displayName, String roleKey) {
        this(phoneNumber, password, displayName, roleKey, null);
    }
}
