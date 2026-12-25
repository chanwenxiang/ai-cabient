package com.aicabinet.common.dto;

import java.time.Instant;
import java.time.LocalDate;

public record SupplierDto(
        String supplierId,
        String supplierName,
        String contactName,
        String contactPhone,
        String status,
        Integer paymentTermsDays,
        Long creditLimitCents,
        Instant createdAt,
        /** V612 营业执照号；null=未录入 */
        String businessLicenseNo,
        /** V612 食品经营许可证号；null=未录入 */
        String foodBusinessLicenseNo,
        /** V612 食品经营许可证有效期至 */
        LocalDate licenseValidUntil,
        /** V612 证照图片 URL（可选） */
        String licenseImageUrl,
        /** V612 存量宽限截止日（只读回显，保存时服务端忽略入参）；null=无宽限 */
        LocalDate credentialGraceUntil
) {
    /** 兼容旧构造点（证照字段未提供=未录入）。 */
    public SupplierDto(String supplierId, String supplierName, String contactName,
                       String contactPhone, String status, Integer paymentTermsDays,
                       Long creditLimitCents, Instant createdAt) {
        this(supplierId, supplierName, contactName, contactPhone, status,
                paymentTermsDays, creditLimitCents, createdAt, null, null, null, null, null);
    }
}
