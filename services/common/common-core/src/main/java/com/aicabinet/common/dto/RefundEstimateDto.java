package com.aicabinet.common.dto;

/**
 * MA-512：按行退款的只读预估金额。
 *
 * <p>预估口径与写侧 {@code SettlementPartialRefundService#estimatePartialRefundCents} 完全同源
 * （铁律 51：判据与写侧口径一致）——前端只用它展示「预计退回」，真正退款额以退款接口返回的
 * {@link OrderRefundResultDto#refundedCents()} 为准。金额单位：分。
 */
public record RefundEstimateDto(int refundCents) {}
