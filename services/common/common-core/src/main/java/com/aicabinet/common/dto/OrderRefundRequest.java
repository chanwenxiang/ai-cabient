package com.aicabinet.common.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 消费者/运营发起订单退款。
 * <p>
 * {@code restoreInventory} 对齐无人柜竞品常见分岔：
 * <ul>
 *   <li>{@code true} — 退货退款 / 误识别未拿走：退款并回库</li>
 *   <li>{@code false} — 仅退款（货已离柜）：退款不回库</li>
 *   <li>{@code null} — 由 reasonCode 映射或角色默认决定（不再按原因文案关键词推断，C15）</li>
 * </ul>
 * {@code lines} 非空时为按行部分退（运营为主）；为空则全额退。
 * <p>
 * {@code responsibilityParty}（V605）：PLATFORM/MERCHANT/VENDOR/CONSUMER，null=MERCHANT。
 * 仅运营退款入口采信；消费者自助退款服务端强制 MERCHANT（受益方不得自转成本）。
 * PLATFORM/VENDOR 不冲商户钱包，进平台成本台账。
 */
public record OrderRefundRequest(
        @NotBlank @Size(max = 256) String reason,
        List<Long> evidenceFileIds,
        Boolean restoreInventory,
        @Valid List<PartialRefundLine> lines,
        @Size(max = 128) String clientRefundId,
        @Size(max = 16) String responsibilityParty,
        /**
         * C15 退款原因代码（RefundReasonCode 名）：是否回库以代码映射为准，
         * 破损/过期/变质/异物强制不回库、restoreInventory 不能覆盖。
         * 未传时不猜原因文案，只用 restoreInventory/角色默认。前端应传。
         */
        @Size(max = 32) String reasonCode
) {
    public OrderRefundRequest(String reason, List<Long> evidenceFileIds) {
        this(reason, evidenceFileIds, null, null, null, null, null);
    }

    public OrderRefundRequest(String reason, List<Long> evidenceFileIds, Boolean restoreInventory) {
        this(reason, evidenceFileIds, restoreInventory, null, null, null, null);
    }

    public OrderRefundRequest(String reason, List<Long> evidenceFileIds, Boolean restoreInventory,
                              List<PartialRefundLine> lines) {
        this(reason, evidenceFileIds, restoreInventory, lines, null, null, null);
    }

    public OrderRefundRequest(String reason, List<Long> evidenceFileIds, Boolean restoreInventory,
                              List<PartialRefundLine> lines, String clientRefundId) {
        this(reason, evidenceFileIds, restoreInventory, lines, clientRefundId, null, null);
    }

    public OrderRefundRequest(String reason, List<Long> evidenceFileIds, Boolean restoreInventory,
                              List<PartialRefundLine> lines, String clientRefundId,
                              String responsibilityParty) {
        this(reason, evidenceFileIds, restoreInventory, lines, clientRefundId, responsibilityParty, null);
    }

    public record PartialRefundLine(
            @NotBlank String skuId,
            @Min(1) int quantity,
            /** 行级覆盖；null 则回落到请求级。破损/过期等强制不回库代码不能被它覆盖为 true。 */
            Boolean restoreInventory,
            /** C15 行级原因代码；null 则用请求级 reasonCode。 */
            @Size(max = 32) String reasonCode
    ) {
        public PartialRefundLine(String skuId, int quantity, Boolean restoreInventory) {
            this(skuId, quantity, restoreInventory, null);
        }
    }
}
