package com.aicabinet.common.dto;

import java.time.Instant;
import java.time.LocalDate;

public record StocktakeLineDto(
        Long lineId,
        Long stocktakeId,
        Long binId,
        String binCode,
        String skuId,
        String skuName,
        String batchNo,
        LocalDate productionDate,
        LocalDate expiryDate,
        /** 盲盘未完成时为 null（不泄露账面）；明盘/已完成为账面量。 */
        Integer bookQty,
        Integer countedQty,
        /** 盲盘未完成时为 null（差异可反推账面）。 */
        Integer diffQty,
        String status,
        String notes,
        /**
         * V312：盘点差异原因分类。
         *
         * <p>null = 未分类（要治理的问题），<b>不等于</b> {@code OTHER}。
         * 与 {@code inventory_write_off.reason_category} 是两条链路（账实不符 vs 主动核销）。
         */
        String diffReason,
        Instant adjustedAt
) {}
