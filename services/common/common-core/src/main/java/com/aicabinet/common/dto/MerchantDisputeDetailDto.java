package com.aicabinet.common.dto;

import java.util.List;

public record MerchantDisputeDetailDto(
        DisputeTicketDto ticket,
        List<DisputeMessageDto> messages,
        boolean canReply,
        boolean canResolve,
        /**
         * MA-513：录像核验闸判据，**与 {@code DisputeService.validateVideoReviewGate} 同源**（会话
         * {@code shopping_session.video_uri} 非空）。
         * <ul>
         *   <li>{@code true}  ⇒ 有录像，结案必须带 {@code videoReviewed=true}</li>
         *   <li>{@code false} ⇒ 无录像，结案必须带 {@code noVideoAck=true}</li>
         *   <li>{@code null}  ⇒ 未知（兼容构造/详情未装配），客户端必须 fail-closed 不得结案</li>
         * </ul>
         * 客户端**不得**用「有无可播地址」或列表 {@code hasVideo} 反推——那两个判据与本字段不同源。
         */
        Boolean videoReviewRequired
) {
    /** 兼容旧三参构造。 */
    public MerchantDisputeDetailDto(DisputeTicketDto ticket, List<DisputeMessageDto> messages, boolean canReply) {
        this(ticket, messages, canReply, false, null);
    }

    /** 兼容旧四参构造。 */
    public MerchantDisputeDetailDto(DisputeTicketDto ticket, List<DisputeMessageDto> messages,
                                    boolean canReply, boolean canResolve) {
        this(ticket, messages, canReply, canResolve, null);
    }
}
