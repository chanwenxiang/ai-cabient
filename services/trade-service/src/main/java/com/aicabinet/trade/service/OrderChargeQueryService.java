package com.aicabinet.trade.service;

import com.aicabinet.common.constants.PayChannels;
import com.aicabinet.trade.domain.PaymentOperation;
import com.aicabinet.trade.payment.AgreementChargeClient;
import com.aicabinet.trade.payment.AlipayPayClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.Locale;

/**
 * 批次C上帝类增量拆分第二刀：自 {@link OrderPaymentService} 纯搬移的「渠道查单」方法簇
 * （queryPendingCharge/queryGatewayCharge/queryAlipayNative/parseYuanCents）。
 * 行为等价：只读查单、状态映射、金额分解析、异常兜底逐字不变；
 * {@link OrderPaymentService} 保留同名委托入口与 ChargeQueryResult/ChargeQueryStatus
 * 嵌套类型（外部类型名不变），调用方零改动。依赖仅两个渠道 client，无状态、无事务。
 */
@Service
public class OrderChargeQueryService {
    private static final Logger log = LoggerFactory.getLogger(OrderChargeQueryService.class);

    private final AlipayPayClient alipayPayClient;
    private final AgreementChargeClient agreementChargeClient;

    public OrderChargeQueryService(AlipayPayClient alipayPayClient,
                                   AgreementChargeClient agreementChargeClient) {
        this.alipayPayClient = alipayPayClient;
        this.agreementChargeClient = agreementChargeClient;
    }

    /**
     * B1-B2：按痕迹里的 attempted_channel 查渠道真实结果（只读）。
     * SUCCESS 才允许自动补收口；FAILED 终结痕迹；UNKNOWN 留给下一轮 + 告警。
     * 支付宝 native 与网关都可能承载同一笔，二者都查：任一 SUCCESS 即成功，只有都明确失败才 FAILED。
     */
    public OrderPaymentService.ChargeQueryResult queryPendingCharge(PaymentOperation pending) {
        String channel = pending.getAttemptedChannel();
        if (channel == null || channel.isBlank()) {
            return OrderPaymentService.ChargeQueryResult.unknown(channel);
        }
        channel = channel.trim().toUpperCase(Locale.ROOT);
        String orderId = pending.getOrderId();
        try {
            if (PayChannels.WECHAT.equals(channel)) {
                return queryGatewayCharge(orderId, channel, pending.getChargeCents());
            }
            if (PayChannels.ALIPAY.equals(channel)) {
                // 两路隔离：任一路查单异常不得吞掉另一路已确认的 SUCCESS
                // （旧实现网关抛错时 native 成功结果一并落 UNKNOWN，反复重查）。
                OrderPaymentService.ChargeQueryResult nativeResult;
                try {
                    nativeResult = alipayPayClient != null && alipayPayClient.isConfigured()
                            ? queryAlipayNative(orderId, channel, pending.getChargeCents())
                            : OrderPaymentService.ChargeQueryResult.unknown(channel);
                } catch (Exception e) {
                    log.warn("alipay native charge query failed orderId={}: {}", orderId, e.getMessage());
                    nativeResult = OrderPaymentService.ChargeQueryResult.unknown(channel);
                }
                if (nativeResult.status() == OrderPaymentService.ChargeQueryStatus.SUCCESS) {
                    return nativeResult;
                }
                OrderPaymentService.ChargeQueryResult gatewayResult;
                try {
                    gatewayResult = agreementChargeClient != null && agreementChargeClient.isConfigured()
                            ? queryGatewayCharge(orderId, channel, pending.getChargeCents())
                            : OrderPaymentService.ChargeQueryResult.unknown(channel);
                } catch (Exception e) {
                    log.warn("agreement gateway charge query failed orderId={}: {}", orderId, e.getMessage());
                    gatewayResult = OrderPaymentService.ChargeQueryResult.unknown(channel);
                }
                if (nativeResult.status() == OrderPaymentService.ChargeQueryStatus.SUCCESS) {
                    return nativeResult;
                }
                if (gatewayResult.status() == OrderPaymentService.ChargeQueryStatus.SUCCESS) {
                    return gatewayResult;
                }
                if (nativeResult.status() == OrderPaymentService.ChargeQueryStatus.FAILED
                        && gatewayResult.status() == OrderPaymentService.ChargeQueryStatus.FAILED) {
                    return new OrderPaymentService.ChargeQueryResult(OrderPaymentService.ChargeQueryStatus.FAILED, channel, null, null);
                }
                return OrderPaymentService.ChargeQueryResult.unknown(channel);
            }
            return OrderPaymentService.ChargeQueryResult.unknown(channel);
        } catch (Exception e) {
            log.warn("charge query failed orderId={} channel={}: {}", orderId, channel, e.getMessage());
            return OrderPaymentService.ChargeQueryResult.unknown(channel);
        }
    }

    private OrderPaymentService.ChargeQueryResult queryGatewayCharge(String orderId, String channel, Integer expectedCents) {
        if (agreementChargeClient == null || !agreementChargeClient.isConfigured()) {
            return OrderPaymentService.ChargeQueryResult.unknown(channel);
        }
        var response = agreementChargeClient.queryCharge(orderId);
        if (response.isEmpty()) {
            return OrderPaymentService.ChargeQueryResult.unknown(channel);
        }
        String status = response.get().status();
        if ("SUCCESS".equalsIgnoreCase(status)
                && response.get().tradeNo() != null && !response.get().tradeNo().isBlank()) {
            return new OrderPaymentService.ChargeQueryResult(OrderPaymentService.ChargeQueryStatus.SUCCESS, channel, response.get().tradeNo(), expectedCents);
        }
        if (status != null) {
            String s = status.trim().toUpperCase(Locale.ROOT);
            if (s.equals("FAILED") || s.equals("FAIL") || s.equals("CLOSED")
                    || s.equals("NOTPAY") || s.equals("CANCELLED") || s.equals("CANCELED")) {
                return new OrderPaymentService.ChargeQueryResult(OrderPaymentService.ChargeQueryStatus.FAILED, channel, null, null);
            }
        }
        return OrderPaymentService.ChargeQueryResult.unknown(channel);
    }

    private OrderPaymentService.ChargeQueryResult queryAlipayNative(String orderId, String channel, Integer expectedCents) {
        com.fasterxml.jackson.databind.JsonNode remote = alipayPayClient.queryByOutTradeNo(orderId);
        String tradeStatus = remote.path("trade_status").asText("");
        if ("TRADE_SUCCESS".equals(tradeStatus) || "TRADE_FINISHED".equals(tradeStatus)) {
            String tradeNo = remote.path("trade_no").asText(null);
            Integer amountCents = parseYuanCents(remote.path("total_amount").asText(null));
            if (tradeNo == null || tradeNo.isBlank()
                    || (expectedCents != null && !expectedCents.equals(amountCents))) {
                log.error("alipay charge amount mismatch orderId={} expected={} actual={}",
                        orderId, expectedCents, amountCents);
                return OrderPaymentService.ChargeQueryResult.unknown(channel);
            }
            return new OrderPaymentService.ChargeQueryResult(OrderPaymentService.ChargeQueryStatus.SUCCESS, channel, tradeNo, amountCents);
        }
        // WAIT_BUYER_PAY 是未终态（仍可能付款成功），判 FAILED 会诱导换路重复扣款；
        // 只有 TRADE_CLOSED 是确定未扣。WAIT 落下方 UNKNOWN 等下一轮查单。
        if ("TRADE_CLOSED".equals(tradeStatus)) {
            return new OrderPaymentService.ChargeQueryResult(OrderPaymentService.ChargeQueryStatus.FAILED, channel, null, null);
        }
        return OrderPaymentService.ChargeQueryResult.unknown(channel);
    }

    // CONCURRENCY: 只读金额换算（无资金/库存写路径，不改变任何状态）
    static Integer parseYuanCents(String yuan) {
        if (yuan == null || yuan.isBlank()) {
            return null;
        }
        try {
            long cents = com.aicabinet.trade.util.YuanFen.toCents(new java.math.BigDecimal(yuan));
            if (cents < Integer.MIN_VALUE || cents > Integer.MAX_VALUE) {
                return null;
            }
            return (int) cents;
        } catch (RuntimeException e) {
            return null;
        }
    }
}
