package com.aicabinet.common.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;

/**
 * 运营批量退款请求（V611）：按柜 + 时段筛选已付订单全额退（剩余可退额）。
 * {@code clientBatchId} 为创建幂等键（同键重放返回既有批次，不重复建批）；
 * {@code confirm} 为二次确认，创建时必须为 true；{@code restoreInventory}、
 * {@code responsibilityParty} 与 {@code reasonCode}（V661，RefundReasonCode 名）
 * 原样透传单笔运营退款（责任方 null 回落 MERCHANT；reasonCode 映射决定回库，
 * 破损/过期/变质/异物强制不回库、restoreInventory 不能覆盖，与单笔同口径；
 * 未知 reasonCode 服务端 400 fail-closed）。三者均落批次表并进 clientBatchId
 * 幂等指纹，同键异参 409。金额上限与单批单数上限由服务端配置封顶，
 * 超限拒绝创建（拆批处理）。
 */
public record BatchRefundRequest(
        @NotBlank @Size(max = 64) String deviceId,
        Instant fromInclusive,
        Instant toExclusive,
        @NotBlank @Size(min = 4, max = 256) String reason,
        Boolean restoreInventory,
        @Size(max = 16) String responsibilityParty,
        @Size(max = 128) String clientBatchId,
        Boolean confirm,
        @Size(max = 32) String reasonCode) {

    /** 存量调用兼容：无 reasonCode 时回落显式 restoreInventory/运营默认（不猜文案）。 */
    public BatchRefundRequest(String deviceId, Instant fromInclusive, Instant toExclusive,
                              String reason, Boolean restoreInventory,
                              String responsibilityParty, String clientBatchId, Boolean confirm) {
        this(deviceId, fromInclusive, toExclusive, reason, restoreInventory,
                responsibilityParty, clientBatchId, confirm, null);
    }
}
