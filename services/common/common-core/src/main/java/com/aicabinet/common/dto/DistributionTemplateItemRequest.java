package com.aicabinet.common.dto;

/**
 * 模板添加/编辑商品行请求：libraryItemId 指向可见商品库条目；
 * priceCents 为空表示不覆盖（回落条目价，再回落目录原价）；
 * capacity 为空表示不覆盖（回落条目 capacity；条目容量缺失时铺货 fail-closed 拒绝，不再默认 8）。
 * PUT 更新时 priceCents/capacity=null 表示清除已有覆盖。
 */
public record DistributionTemplateItemRequest(
        Long libraryItemId,
        Integer priceCents,
        Integer capacity,
        Integer sortOrder
) {}
