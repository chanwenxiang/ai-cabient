package com.aicabinet.common.dto;

import jakarta.validation.constraints.NotBlank;
import java.util.List;

public record WarehouseInboundRequest(
        String warehouseId,
        String refNo,
        String notes,
        List<WarehouseInboundLineDto> lines,
        @NotBlank String requestId,
        Long inboundId
) {}
