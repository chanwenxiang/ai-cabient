package com.aicabinet.common.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record MerchantTaxProfileDto(
        String merchantId,
        @NotBlank @Size(max = 128) String companyName,
        @NotBlank
        @Size(max = 32)
        @Pattern(regexp = "^[0-9A-Z]{15,20}$", message = "税号应为 15-20 位数字或大写字母")
        String taxNo,
        @Size(max = 256) String address,
        @Size(max = 128) String bankName,
        @Size(max = 64) String bankAccount,
        @Size(max = 32) String phone
) {}
