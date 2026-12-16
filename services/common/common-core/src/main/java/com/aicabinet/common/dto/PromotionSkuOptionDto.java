package com.aicabinet.common.dto;

/**
 * 营销活动选品用的<b>精简</b>商品选项（2026-12-15 审查 P1-2）。
 *
 * <p>为什么不是 {@link SkuCatalogDto}：营销角色只有 {@code ops:promotion:list/edit}，
 * 不该看到采购成本 {@code purchaseCostCents}、最低限价、识别置信度等商品管理字段。
 * 原先营销页取商品管理端点 {@code /api/v2/ops/admin/skus}（要 {@code ops:sku:list}）⇒ 403；
 * 改指争议/异常专用的 {@code /api/v2/ops/skus} 也不通（它要 {@code ops:dispute|ops:exception:handle}）。
 * 故新增本 DTO + 营销专用只读端点，权限面不放宽、字段面收窄。
 */
public record PromotionSkuOptionDto(
        String skuId,
        String skuName,
        int priceCents,
        String status
) {}
