package com.aicabinet.common.dto;

import jakarta.validation.constraints.NotBlank;

import java.util.List;

/**
 * 争议结案请求。
 * <ul>
 *   <li>CONFIRM — 按确认清单扣款（无订单时首次结算；有订单时按差额退/补）</li>
 *   <li>ADJUST — 同 CONFIRM，强调改单退补差</li>
 *   <li>WAIVE — 免单，退还已扣款项（items 可为空）</li>
 *   <li>KEEP — 维持原账单（items 可为空）</li>
 * </ul>
 * {@code action} 为 {@code resolutionType} 的兼容别名（历史客户端/脚本）。
 * {@code restoreInventory} 仅 WAIVE 有意义：true=回库，false=仅退款不回库，null=默认回库（兼容历史免单）。
 *
 * <h3>录像合规闸</h3>
 * <p>{@code videoReviewed} / {@code noVideoAck} 是 C 方案（加强门禁）的服务端校验：</p>
 * <ul>
 *   <li>会话 {@code shopping_session.video_uri} 非空 ⇒ 必须 {@code videoReviewed=true}</li>
 *   <li>会话无录像 ⇒ 必须 {@code noVideoAck=true}（运营确认无录像仍结案）</li>
 *   <li>两者不能同时为 true，也不能同时为 null/false（400 拦截）</li>
 * </ul>
 * 未传（null）默认视为"未完成录像核验"，后端会返回 400 阻止结案。
 */
public record ResolveDisputeRequest(
        List<ManualLineItem> items,
        String resolutionType,
        String action,
        Boolean restoreInventory,
        Boolean videoReviewed,
        Boolean noVideoAck,
        /** V605 责任方 PLATFORM/MERCHANT/VENDOR/CONSUMER，null=MERCHANT；仅运营结案采信，商户结案强制 MERCHANT。 */
        String responsibilityParty,
        /** C15 退款原因代码（RefundReasonCode 名），WAIVE 是否回库以映射为准；破损/过期强制不回库。 */
        String reasonCode,
        /** V625 驳回/拒绝类裁决（KEEP）具体理由，必填至少 4 字，落争议消息并通知消费者。 */
        String rejectReason
) {
    public record ManualLineItem(
            @NotBlank String skuId,
            int quantity
    ) {}

    public ResolveDisputeRequest {
        if (items == null) {
            items = List.of();
        }
    }

    /** 兼容仅传 items + resolutionType 的两参构造（单测/内部调用）。 */
    public ResolveDisputeRequest(List<ManualLineItem> items, String resolutionType) {
        this(items, resolutionType, null, null, null, null, null, null, null);
    }

    public ResolveDisputeRequest(List<ManualLineItem> items, String resolutionType, String action) {
        this(items, resolutionType, action, null, null, null, null, null, null);
    }

    public ResolveDisputeRequest(List<ManualLineItem> items, String resolutionType, String action,
                                  Boolean restoreInventory) {
        this(items, resolutionType, action, restoreInventory, null, null, null, null, null);
    }

    public ResolveDisputeRequest(List<ManualLineItem> items, String resolutionType, String action,
                                  Boolean restoreInventory, Boolean videoReviewed, Boolean noVideoAck) {
        this(items, resolutionType, action, restoreInventory, videoReviewed, noVideoAck, null, null, null);
    }

    public ResolveDisputeRequest(List<ManualLineItem> items, String resolutionType, String action,
                                  Boolean restoreInventory, Boolean videoReviewed, Boolean noVideoAck,
                                  String responsibilityParty) {
        this(items, resolutionType, action, restoreInventory, videoReviewed, noVideoAck,
                responsibilityParty, null, null);
    }

    public ResolveDisputeRequest(List<ManualLineItem> items, String resolutionType, String action,
                                  Boolean restoreInventory, Boolean videoReviewed, Boolean noVideoAck,
                                  String responsibilityParty, String reasonCode) {
        this(items, resolutionType, action, restoreInventory, videoReviewed, noVideoAck,
                responsibilityParty, reasonCode, null);
    }

    /** 优先 resolutionType，否则回落 action。 */
    public String effectiveResolutionType() {
        if (resolutionType != null && !resolutionType.isBlank()) {
            return resolutionType;
        }
        return action;
    }
}
