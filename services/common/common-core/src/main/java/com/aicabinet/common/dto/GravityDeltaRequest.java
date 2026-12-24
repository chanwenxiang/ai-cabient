package com.aicabinet.common.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;

import java.util.List;

/**
 * 自有柜专用：重力增量上报 DTO（{@code /internal/v1/sessions/gravity-deltas}）。
 * 现行单门柜无重力秤、走将邑链路，该路径闲置；勿据此以为线上存在重力信号。
 */
public record GravityDeltaRequest(
        @NotBlank String sessionId,
        @NotBlank String deviceId,
        @NotEmpty List<GravityDeltaItem> deltas
) {
    public record GravityDeltaItem(
            @NotBlank String skuId,
            int delta,
            String slotId
    ) {}
}
