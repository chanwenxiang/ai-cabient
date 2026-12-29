package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.IdType;
import com.aicabinet.common.dto.SkuCatalogDto;
import java.time.Instant;
import lombok.Getter;
import lombok.Setter;

@TableName("sku_catalog")
@Getter
@Setter
public class SkuCatalog {

    @TableId(type = IdType.INPUT)
    private String skuId;

    private Long skuCode;

    private String skuName;

    private int priceCents;

    private Integer weightGrams;

    private boolean visionEnabled = true;

    private String imageUrl;

    private String description;

    private String category;

    @TableField("category_id")
    private String categoryId;

    private String barcode;

    private String brand;

    private String spec;

    private String unit = "件";

    private String status = "ACTIVE";

    private float minChargeConfidence = 0.92f;

    private float detectionMinConfidence = 0.5f;

    private Integer shelfLifeDays;

    private int nearExpiryDays = 7;

    private int blockSaleDaysBeforeExpiry = 0;

    private String storageType = "AMBIENT";

    private Integer purchaseCostCents;

    private Integer nearExpiryPriceCents;

    private Integer maxPriceCents;

    /** 显式最低限价（V350，CB-037）：null=不限（仅要求 >0），支持清仓/引流打折；低于成本由前端提醒。 */
    private Integer minPriceCents;

    /** 件装数（CB-061）：每件的支数，用于采购按件、库存/销售按支的换算；默认 1 表示无箱规。 */
    private int packQty = 1;

    /**
     * M-1（2026-12-22 口径拍板）：{@code purchaseCostCents} 的权威单位是**每件价**
     * （与采购录入、供应商应付、采购页合计一致）。库存/销售/报损按「支」记账，
     * 需要每支成本的一律调用本方法，禁止直接拿 purchaseCostCents 乘支数。
     */
    public Integer unitCostPerPieceCents() {
        if (purchaseCostCents == null) {
            return null;
        }
        int pack = packQty > 0 ? packQty : 1;
        if (pack <= 1) {
            return purchaseCostCents;
        }
        // 整数四舍五入（不用 float/double）；仅供单支展示/估算，批次总成本
        // 一律走 BatchCostAllocator 精确分摊，余数不靠本方法收口。
        return (int) ((purchaseCostCents + pack / 2L) / pack);
    }

    @TableField(fill = FieldFill.INSERT)
    private Instant createdAt;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private Instant updatedAt;

    @TableLogic(value = "false", delval = "true")
    @TableField("is_deleted")
    private Boolean deleted;

    @TableField("updated_by_user_id")
    private Long updatedByUserId;

    @TableField("updated_by_name")
    private String updatedByName;

    /** 经营归属（V349，字典 sku_operation_scope：DIRECT/NON_DIRECT；NULL=未分类，见 CB-036）。 */
    private String operationScope;

    /** 下架模式（V604）：STOP_REPLENISH=停补卖完为止（默认），RECALL=召回立即停售+回收。 */
    private String offShelfMode = "STOP_REPLENISH";

    /** 召回时刻（V604）；null=未召回。 */
    private Instant recalledAt;

    /** V612 生产厂家；存量可空，召回/溯源展示用。 */
    private String manufacturer;

    /** V612 生产许可证号（SC 编号）；存量可空。 */
    private String productionLicenseNo;

    /** V612 产地；存量可空。 */
    private String originPlace;

    public SkuCatalogDto toDto() {
        return toDto(null);
    }

    /** admin 读路径用：带商品×场景上架限额（CB-049 扩展）；其他消费方传 null。 */
    public SkuCatalogDto toDto(java.util.List<com.aicabinet.common.dto.SkuSceneLimitItem> sceneLimits) {
        return new SkuCatalogDto(
                skuId,
                skuCode,
                skuName,
                priceCents,
                weightGrams,
                visionEnabled,
                imageUrl,
                description,
                category,
                barcode,
                brand,
                spec,
                unit,
                status,
                shelfLifeDays,
                nearExpiryDays,
                blockSaleDaysBeforeExpiry,
                storageType,
                purchaseCostCents,
                nearExpiryPriceCents,
                maxPriceCents,
                minPriceCents,
                minChargeConfidence,
                detectionMinConfidence,
                createdAt,
                updatedByUserId,
                updatedByName,
                operationScope,
                packQty,
                sceneLimits,
                manufacturer,
                productionLicenseNo,
                originPlace,
                offShelfMode,
                recalledAt
        );
    }


}
