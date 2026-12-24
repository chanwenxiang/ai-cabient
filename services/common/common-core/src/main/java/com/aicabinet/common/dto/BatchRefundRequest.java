package com.aicabinet.common.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;

/**
 * 运营批量退款请求（V611）：按柜 + 时段筛选已付订单全额退（剩余可退额）。
 * {@code clientBatchId} 为创建幂等键（同键重放返回既有批次，不重复建批）；
 * {@code confirm} 为二次确认，创建时必须为 true；{@code restoreInventory}
 * 与 {@code responsibilityParty} 原样透传单笔运营退款（null 时单笔策略推断 /
 * 责任方回落 MERCHANT，批量通道不绕过责任方字段）。金额上限与单批单数上限
 * 由服务端配置封顶，超限拒绝创建（拆批处理）。
 */
public record BatchRefundRequest(
        @NotBlank @Size(max = 64) String deviceId,
        Instant fromInclusive,
        Instant toExclusive,
        @NotBlank @Size(min = 4, max = 256) String reason,
        Boolean restoreInventory,
        @Size(max = 16) String responsibilityParty,
        @Size(max = 128) String clientBatchId,
        Boolean confirm) {}
