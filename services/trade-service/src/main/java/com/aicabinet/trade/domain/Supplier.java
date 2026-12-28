package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.IdType;
import java.time.Instant;
import java.time.LocalDate;
import lombok.Getter;
import lombok.Setter;

@TableName("supplier")
@Getter
@Setter
public class Supplier {
    @TableId(type = IdType.INPUT)
    private String supplierId;

    private String supplierName;
    private String contactName;
    private String contactPhone;
    private String status = "ACTIVE";
    private int paymentTermsDays = 30;
    private Long creditLimitCents;
    private Instant createdAt;

    /** V612 营业执照号（统一社会信用代码）；null=未录入。 */
    private String businessLicenseNo;
    /** V612 食品经营许可证号；null=未录入。 */
    private String foodBusinessLicenseNo;
    /** V612 食品经营许可证有效期至；到期前 30 天告警，过期拦采购入库。 */
    private LocalDate licenseValidUntil;
    /** V612 证照图片 URL（可选）。 */
    private String licenseImageUrl;
    /** V612 存量宽限截止日（迁移回填 +30 天）；null=无宽限（新建供应商）。 */
    private LocalDate credentialGraceUntil;

    public void setPaymentTermsDays(int paymentTermsDays) {
        // 0=货到付款；仅负数（脏数据）回落默认 30。
        this.paymentTermsDays = paymentTermsDays >= 0 ? paymentTermsDays : 30;
    }
}
