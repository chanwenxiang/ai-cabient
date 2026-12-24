package com.aicabinet.common.dto;

import java.time.Instant;

public record DeviceInventoryDto(
        String deviceId,
        String skuId,
        int quantity,
        int capacity,
        int lowThreshold,
        Instant updatedAt,
        /** 汇总库存乐观锁版本；写接口应回传 expectedVersion。 */
        long inventoryVersion,
        /** CB-051：上次配送后库存快照（补货完成后写入；null=无补货记录）。 */
        Integer lastRestockQty,
        /** 商品名（读面注解；写接口忽略）。零货道机型补货明细以此作标题——
         * 无货道可注解名称，缺了只能退回 SKU 编号（2026-10-27 用户反馈）。 */
        String skuName,
        /** 商品图（读面注解；写接口忽略）。柜机详情「在架商品」列表展示，缺图前端兜底。 */
        String imageUrl,
        /** 商品计价单位（sku_catalog.unit，读面注解；写接口忽略）。 */
        String unit,
        /** 2026-12-23：本次正向调库已提交盘盈调整单、待审批通过后生效（库存暂未增加）。 */
        Boolean pendingApproval,
        /** 关联的盘盈调整单号（pendingApproval=true 时非空）。 */
        String pendingApprovalDocNo,
        /**
         * 第六轮路B覆盖展示：商品保质期天数（sku_catalog.shelf_life_days，读面注解；写接口忽略）。
         * null=未录保质期，前端只显示覆盖天数、不做「覆盖&gt;保质期」标红判定。
         */
        Integer shelfLifeDays
) {
    public DeviceInventoryDto(
            String deviceId,
            String skuId,
            int quantity,
            int capacity,
            int lowThreshold,
            Instant updatedAt) {
        this(deviceId, skuId, quantity, capacity, lowThreshold, updatedAt, 0L, null, null, null, null, null, null, null);
    }

    public DeviceInventoryDto(
            String deviceId,
            String skuId,
            int quantity,
            int capacity,
            int lowThreshold,
            Instant updatedAt,
            long inventoryVersion) {
        this(deviceId, skuId, quantity, capacity, lowThreshold, updatedAt, inventoryVersion, null, null, null, null, null, null, null);
    }

    /** 不带商品名的兼容构造（读面需要名字时用全参构造）。 */
    public DeviceInventoryDto(
            String deviceId,
            String skuId,
            int quantity,
            int capacity,
            int lowThreshold,
            Instant updatedAt,
            long inventoryVersion,
            Integer lastRestockQty) {
        this(deviceId, skuId, quantity, capacity, lowThreshold, updatedAt, inventoryVersion, lastRestockQty,
                null, null, null, null, null, null);
    }

    /** 带商品名、不带图的兼容构造（读面需要图时用全参构造）。 */
    public DeviceInventoryDto(
            String deviceId,
            String skuId,
            int quantity,
            int capacity,
            int lowThreshold,
            Instant updatedAt,
            long inventoryVersion,
            Integer lastRestockQty,
            String skuName) {
        this(deviceId, skuId, quantity, capacity, lowThreshold, updatedAt, inventoryVersion, lastRestockQty,
                skuName, null, null, null, null, null);
    }

    /** 带商品名与图、不带单位的兼容构造。 */
    public DeviceInventoryDto(
            String deviceId,
            String skuId,
            int quantity,
            int capacity,
            int lowThreshold,
            Instant updatedAt,
            long inventoryVersion,
            Integer lastRestockQty,
            String skuName,
            String imageUrl) {
        this(deviceId, skuId, quantity, capacity, lowThreshold, updatedAt, inventoryVersion, lastRestockQty,
                skuName, imageUrl, null, null, null, null);
    }

    /** 带商品名/图/单位的兼容构造（不含待审批标记）。 */
    public DeviceInventoryDto(
            String deviceId,
            String skuId,
            int quantity,
            int capacity,
            int lowThreshold,
            Instant updatedAt,
            long inventoryVersion,
            Integer lastRestockQty,
            String skuName,
            String imageUrl,
            String unit) {
        this(deviceId, skuId, quantity, capacity, lowThreshold, updatedAt, inventoryVersion, lastRestockQty,
                skuName, imageUrl, unit, null, null, null);
    }

    /** 第六轮路B前的全参兼容构造（不带保质期）：存量调用方保持可编译。 */
    public DeviceInventoryDto(
            String deviceId,
            String skuId,
            int quantity,
            int capacity,
            int lowThreshold,
            Instant updatedAt,
            long inventoryVersion,
            Integer lastRestockQty,
            String skuName,
            String imageUrl,
            String unit,
            Boolean pendingApproval,
            String pendingApprovalDocNo) {
        this(deviceId, skuId, quantity, capacity, lowThreshold, updatedAt, inventoryVersion, lastRestockQty,
                skuName, imageUrl, unit, pendingApproval, pendingApprovalDocNo, null);
    }
}
