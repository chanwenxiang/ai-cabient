package com.aicabinet.common.dto;

/**
 * 「手动生成备货单」预览行：单柜 × 单商品的建议补货量（A 方案，2026-10-29）。
 *
 * <p>currentQty=账面（台账有账看账本、未建账回货道账面，与补货建议同一条口径）；
 * capacity=台账容量（0=未建账）；inTransitQty=已出库未上架的在途抵扣；
 * suggestQty=建议补货量（第六轮路C：有动销时按目标覆盖天数算、容量缺口钳制，
 * 无动销回落上限−实际−在途）。cases/remainUnits 由前端按 packQty 换算展示。</p>
 *
 * <p>coverageDays=账面可卖天数（账面/日均销量），无动销为 null；urgencyRank/Label
 * 见 ReplenishmentUrgency（0售空 1临界 2逾期 3高优先级 4常规）；
 * warehouseAvailableQty=所属分仓 FEFO 可领量（null=未归仓/未知）；
 * allocationShortfallQty=按紧急度分配后仍缺的量（&gt;0 表示仓储短缺、分配不足）。</p>
 */
public record MerchantPrepPreviewItemDto(
        String skuId,
        String skuName,
        /** SKU 商品图（sku_catalog.image_url，相对路径）；无图由前端用名称首字兜底 */
        String imageUrl,
        String unit,
        int packQty,
        int currentQty,
        int capacity,
        int inTransitQty,
        int suggestQty,
        Double coverageDays,
        Integer urgencyRank,
        String urgencyLabel,
        int soldQty7d,
        Integer warehouseAvailableQty,
        int allocationShortfallQty
) {
    public MerchantPrepPreviewItemDto(String skuId, String skuName, String imageUrl, String unit,
                                      int packQty, int currentQty, int capacity, int inTransitQty,
                                      int suggestQty) {
        this(skuId, skuName, imageUrl, unit, packQty, currentQty, capacity, inTransitQty, suggestQty,
                null, null, null, 0, null, 0);
    }
}
