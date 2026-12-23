package com.aicabinet.common.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;

public record BinInboundRequest(
        @NotBlank String warehouseId,
        @NotBlank String binCode,
        @NotBlank String skuId,
        @NotBlank String batchNo,
        LocalDate productionDate,
        LocalDate expiryDate,
        @NotNull Integer quantity,
        /** 客户端幂等键（S-06）：同一 submitter+requestId 重放原单（含已审批/已驳回，全生命周期幂等）。 */
        @NotBlank @Size(max = 128) String requestId
) {}
