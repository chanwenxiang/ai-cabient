package com.aicabinet.common.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.time.LocalDate;

@Schema(description = "库存盘点调整请求")
public record StocktakeAdjustRequest(
        @NotBlank
        @Schema(description = "设备 ID", requiredMode = Schema.RequiredMode.REQUIRED)
        String deviceId,

        @NotBlank
        @Schema(description = "SKU ID", requiredMode = Schema.RequiredMode.REQUIRED)
        String skuId,

        @NotNull @Min(0)
        @Schema(description = "盘点后数量", requiredMode = Schema.RequiredMode.REQUIRED)
        Integer countedQuantity,

        @Schema(description = "备注")
        String note,

        /** 盘点照片凭证；商户开启 photoStocktake 时必填 */
        @Schema(description = "盘点照片凭证 URL；商户开启 photoStocktake 时必填")
        String photoEvidenceUrl,

        /**
         * 客户端看到的库存版本。
         * <p><b>破坏性契约（2026-09-15）</b>：目标 SKU 在 {@code device_sku_inventory} 已有行时必填；
         * 缺失 → HTTP 400；与当前行不一致 → HTTP 409「他人已修改，请刷新」。
         * 新建库存行时可省略。调用方须先读列表/详情中的 {@code inventoryVersion}。
         */
        @Schema(description = "客户端看到的库存版本。已有库存行时必填：缺失返回 400，版本冲突返回 409。新建库存行时可省略。")
        Long expectedVersion,

        /**
         * V600 盘亏责任方（MERCHANT/SUPPLIER/LOGISTICS/NONE/UNDETERMINED=待认定）。
         * 盘亏（实盘 &lt; 账面）时必填，缺失 400；盘盈/持平可空。
         */
        @Schema(description = "盘亏责任方，盘亏时必填（UNDETERMINED=待认定）")
        String responsibleParty,

        /** C9 盘盈实物实际生产日期；未录入时盘盈入 BLOCKED 待核。 */
        @Schema(description = "盘盈实际生产日期")
        LocalDate productionDate,

        /** C9 盘盈实物实际到期日期；禁止服务端伪造新鲜效期。 */
        @Schema(description = "盘盈实际到期日期")
        LocalDate expiryDate
) {
    /** 兼容旧构造（未带责任方的存量调用方；盘亏会被服务端拒绝）。 */
    public StocktakeAdjustRequest(String deviceId, String skuId, Integer countedQuantity,
                                  String note, String photoEvidenceUrl, Long expectedVersion) {
        this(deviceId, skuId, countedQuantity, note, photoEvidenceUrl, expectedVersion, null, null, null);
    }

    public StocktakeAdjustRequest(String deviceId, String skuId, Integer countedQuantity,
                                  String note, String photoEvidenceUrl, Long expectedVersion,
                                  String responsibleParty) {
        this(deviceId, skuId, countedQuantity, note, photoEvidenceUrl, expectedVersion,
                responsibleParty, null, null);
    }
}
