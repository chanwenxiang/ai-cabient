package com.aicabinet.common.dto;

/**
 * 提现渠道余额拆分（⑤ 提现设置）：按收款渠道展示可提现池与在途金额。
 *
 * <p>🔴 商户钱包余额是单一资金池（不按渠道分账），{@code availableCents} 为该渠道
 * 当前可用的共享可提现余额（与 {@link MerchantWalletOverviewDto#availableCents()} 同口径）；
 * {@code inTransitCents} 才是该渠道专属的（PENDING_REVIEW/APPROVED/PAYING 在途提现单金额合计）。
 * 前端必须明示「可提现余额为共享池，在途按渠道拆分」，不得暗示各渠道余额可相加。
 */
public record PayoutChannelBalanceDto(
        String channel,
        Long availableCents,
        Long inTransitCents,
        Integer activeAccountCount,
        String defaultAccountMask
) {}
