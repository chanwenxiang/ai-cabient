package com.aicabinet.common.dto;

public record UpdateMerchantProfileRequest(
        String contactPhone,
        String alertContactName,
        String alertContactPhone,
        // MA-R3-4：带值 = 只改这一个商户；不带 = 兼容旧行为（改全部绑定商户）
        String merchantId
) {}
