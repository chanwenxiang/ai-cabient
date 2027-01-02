package com.aicabinet.common.dto;

/**
 * CB-051：开门柜按商品管理库存——SKU 级 upsert 请求。
 * 全字段可选：只更新显式传入的字段；新建行时缺省 quantity=0 / capacity=0 / lowThreshold=2。
 *
 * <p>2026-12-31 盘点闭环补充：后台编辑库存更名「运营纠错调账」——数量变化必填 reason，
 * 调减必须带 responsibleParty（与盘亏治理同集），二者随调整单落库可追溯。</p>
 */
public record UpsertDeviceSkuInventoryRequest(
        String skuId,
        Integer quantity,
        Integer capacity,
        Integer lowThreshold,
        /** 运营纠错调账原因（数量变化时必填，最多 200 字）。 */
        String reason,
        /** 调减时的盘亏责任方（MERCHANT/SUPPLIER/LOGISTICS/NONE/UNDETERMINED）。 */
        String responsibleParty) {

    /** 兼容旧调用方（无原因/责任方字段）：数量变化时由服务层 fail-closed 要求补齐。 */
    public UpsertDeviceSkuInventoryRequest(String skuId, Integer quantity, Integer capacity,
                                           Integer lowThreshold) {
        this(skuId, quantity, capacity, lowThreshold, null, null);
    }

    /** 简易校验：skuId 必带，数值字段不允许负数。 */
    public void validate() {
        if (skuId == null || skuId.isBlank()) {
            throw new IllegalArgumentException("skuId 必填");
        }
        if ((quantity != null && quantity < 0) || (capacity != null && capacity < 0)
                || (lowThreshold != null && lowThreshold < 0)) {
            throw new IllegalArgumentException("库存/容量/阈值不允许负数");
        }
        if (reason != null && reason.trim().length() > 200) {
            throw new IllegalArgumentException("调账原因最多 200 字");
        }
    }
}
