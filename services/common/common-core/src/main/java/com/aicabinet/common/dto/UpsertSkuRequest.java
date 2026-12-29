package com.aicabinet.common.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

public record UpsertSkuRequest(
        /** 内部主键；新建可空，服务端生成与 skuCode 相同的纯数字 ID */
        String skuId,
        @NotBlank String skuName,
        @Min(1) int priceCents,
        @Min(0) Integer weightGrams,
        Boolean visionEnabled,
        String imageUrl,
        String description,
        String category,
        /**
         * 商品条码（CB-025）。
         * <p>🔴 <b>意向性宽松</b>：本字段**只做 trim + 唯一性校验**（见 OpsCatalogAdminService.assertBarcodeUnique），
         * 不做「长度 + GS1 校验位」强校验——后端要容忍 CSV 导入/外部来源的条码，以及产品上线前已入库的存量码。
         * 前端（admin-vue SkuListView.saveEdit）对<b>新建/改动</b>的条码做长度+GS1 强校验以拦输入错误；
         * 该前端校验不具传递性（后端不重复校验），二者口径差异见 docs/uat/rounds/R11-barcode-gs1-consistency.md。
         */
        String barcode,
        @Pattern(regexp = "ACTIVE|INACTIVE|DISABLED", message = "status must be ACTIVE, INACTIVE or DISABLED")
        String status,
        @Min(0) Integer shelfLifeDays,
        @Min(0) @Max(365) Integer nearExpiryDays,
        @Min(0) @Max(365) Integer blockSaleDaysBeforeExpiry,
        @Pattern(regexp = "AMBIENT|CHILLED|FROZEN|", message = "storageType must be AMBIENT, CHILLED or FROZEN")
        String storageType,
        @Min(0) Integer purchaseCostCents,
        @Min(0) Integer nearExpiryPriceCents,
        @DecimalMin(value = "0.5", message = "minChargeConfidence must be >= 0.5")
        @DecimalMax(value = "1.0", message = "minChargeConfidence must be <= 1.0")
        Float minChargeConfidence,
        String yoloClassName,
        @Pattern(regexp = "DRAFT|MAPPING|TESTED|PRODUCTION", message = "invalid visionEnrollmentStatus")
        String visionEnrollmentStatus,
        @DecimalMin(value = "0.1", message = "detectionMinConfidence must be >= 0.1")
        @DecimalMax(value = "1.0", message = "detectionMinConfidence must be <= 1.0")
        Float detectionMinConfidence,
        String referenceImageUrlsJson,
        /** 客户端传入会被忽略；仅兼容字段 */
        Long skuCode,
        String brand,
        String spec,
        String unit,
        /** 件装数（CB-061）：每件的支数，用于采购按件、库存/销售按支的换算；默认 1 表示无箱规。 */
        @Max(9999) int packQty,
        /** 经营归属（V349 字典 sku_operation_scope）；空=未分类，取值校验见 @Pattern */
        @Pattern(regexp = "DIRECT|NON_DIRECT|", message = "operationScope must be DIRECT or NON_DIRECT")
        String operationScope,
        /** 最高限价（V350，CB-037）：null=不改存量，0=清除（回落默认基准价 2 倍） */
        @Min(0) Integer maxPriceCents,
        /** 最低限价（V350，CB-037）：null=不改存量，0=清除为不限；用户否决"不低于成本"硬线，支持打折/清仓 */
        @Min(0) Integer minPriceCents,
        /**
         * 商品×场景上架限额（CB-049 扩展）：整单替换；商品必须至少配一个场景。
         * 同一场景重复出现判 400；上限 1..9999。
         */
        java.util.List<SkuSceneLimitItem> sceneLimits,
        /** V612 生产厂家；存量可空，空串=清空 */
        String manufacturer,
        /** V612 生产许可证号（SC 编号）；存量可空，空串=清空 */
        String productionLicenseNo,
        /** V612 产地；存量可空，空串=清空 */
        String originPlace,
        /** 状态 CAS：调用方读到行时的 status；与库中不一致判 409，防 stale 行整行回写复活召回/下架商品。null=不校验（存量调用方）。 */
        @Pattern(regexp = "ACTIVE|INACTIVE|DISABLED", message = "expectedStatus must be ACTIVE, INACTIVE or DISABLED")
        String expectedStatus
) {
    public UpsertSkuRequest {
        // 部分更新语义：null/缺省 = 不改存量（新建时由 SkuCatalog 字段默认值兜底）。
        // 此前这里把缺省 status 归 ACTIVE、visionEnabled 归 true、nearExpiryDays 归 7 等，
        // 局部 PUT（CSV 导入/行内调价等）会静默把已下架商品重新上架、把自定义效期重置。
        // operationScope 空串必须保留：它是「清回未分类」的显式信号，归 null 会让清列判据不可达。
        if (packQty <= 0) {
            packQty = 1;
        }
    }

    /** 兼容旧构造点（CSV 导入/测试等未提供溯源字段=null=不改）。 */
    public UpsertSkuRequest(String skuId, String skuName, int priceCents, Integer weightGrams,
                            Boolean visionEnabled, String imageUrl, String description,
                            String category, String barcode, String status,
                            Integer shelfLifeDays, Integer nearExpiryDays,
                            Integer blockSaleDaysBeforeExpiry, String storageType,
                            Integer purchaseCostCents, Integer nearExpiryPriceCents,
                            Float minChargeConfidence, String yoloClassName,
                            String visionEnrollmentStatus, Float detectionMinConfidence,
                            String referenceImageUrlsJson, Long skuCode, String brand,
                            String spec, String unit, int packQty, String operationScope,
                            Integer maxPriceCents, Integer minPriceCents,
                            java.util.List<SkuSceneLimitItem> sceneLimits) {
        this(skuId, skuName, priceCents, weightGrams, visionEnabled, imageUrl, description,
                category, barcode, status, shelfLifeDays, nearExpiryDays,
                blockSaleDaysBeforeExpiry, storageType, purchaseCostCents,
                nearExpiryPriceCents, minChargeConfidence, yoloClassName,
                visionEnrollmentStatus, detectionMinConfidence, referenceImageUrlsJson,
                skuCode, brand, spec, unit, packQty, operationScope, maxPriceCents,
                minPriceCents, sceneLimits, null, null, null, null);
    }
}
