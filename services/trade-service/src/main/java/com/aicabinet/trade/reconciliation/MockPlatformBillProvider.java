package com.aicabinet.trade.reconciliation;

import com.aicabinet.common.constants.CabinetConstants;
import com.aicabinet.trade.config.ReconciliationProperties;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.PaymentOperation;
import com.aicabinet.trade.domain.RechargeOrder;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.PaymentOperationMapper;
import com.aicabinet.trade.mapper.RechargeOrderMapper;
import com.aicabinet.trade.service.CommissionBaseCalc;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 本地 dev：用账本数据模拟<strong>支付通道</strong>账单（与 ledger 中微信/支付宝入账一致）。
 * 余额扣款订单不会出现在真实微信/支付宝对账单中，故 mock 也不纳入，避免联调误报差异。
 */
@Component
public class MockPlatformBillProvider implements PlatformBillProvider {

    private static final Set<String> GATEWAY_PAY_CHANNELS = Set.of(
            CabinetConstants.PAY_CHANNEL_WECHAT,
            "ALIPAY",
            "MOCK"
    );
    /**
     * 通道账单可计状态集（审计 §14#100 收口，2026-12-06）。
     *
     * <p>原第三套状态集 {@code ('PAID','REFUNDED')} 与销售额口径并存且不同源，漏
     * {@code COMPLETED}/{@code PARTIAL_REFUNDED}：这些订单同样走过通道支付，其 CHARGE 流水
     * 在 ledger 里，mock 账单却不给支付行 ⇒ 对账恒等式「账单入账 = ledger CHARGE 流水」翻红。
     * 现以 {@link CommissionBaseCalc#COUNTABLE_STATUSES} 为基数单源（禁止再私写状态字面量清单），
     * 追加 {@link CabinetConstants#ORDER_STATUS_REFUNDED}——全额退款单的<b>支付</b>仍在通道账单与
     * ledger 里（退款由下方 REFUND 行单独呈现，一正一负），排除它同样对不平。
     * 「通道账单」与「销售额报表」（COUNTABLE_STATUSES）是两个口径，不互相替换。
     */
    private static final Set<String> BILLABLE_ORDER_STATUSES = buildBillableStatuses();

    private static Set<String> buildBillableStatuses() {
        Set<String> statuses = new java.util.HashSet<>(CommissionBaseCalc.COUNTABLE_STATUSES);
        statuses.add(CabinetConstants.ORDER_STATUS_REFUNDED);
        return Set.copyOf(statuses);
    }
    private static final Set<String> GATEWAY_REFUND_TYPES = Set.of("REFUND", "RECHARGE_REFUND");

    private final ReconciliationProperties properties;
    private final CabinetOrderMapper orderRepository;
    private final RechargeOrderMapper rechargeRepository;
    private final PaymentOperationMapper paymentOperationRepository;

    public MockPlatformBillProvider(ReconciliationProperties properties,
                                    CabinetOrderMapper orderRepository,
                                    RechargeOrderMapper rechargeRepository,
                                    PaymentOperationMapper paymentOperationRepository) {
        this.properties = properties;
        this.orderRepository = orderRepository;
        this.rechargeRepository = rechargeRepository;
        this.paymentOperationRepository = paymentOperationRepository;
    }

    @Override
    public String channel() {
        return "MOCK";
    }

    @Override
    public List<PlatformBillLine> fetchDailyBill(LocalDate date) {
        return fetchDailyBill(date, "MOCK");
    }

    /**
     * 按渠道过滤的 mock 账单：WECHAT/ALIPAY 只给本渠道行，MOCK 给全网关聚合。
     * 此前任意渠道都返回聚合账单，微信/支付宝两边各记一份全量（双渠道重复）。
     */
    public List<PlatformBillLine> fetchDailyBill(LocalDate date, String channel) {
        String ch = channel == null || channel.isBlank() ? "MOCK" : channel.trim().toUpperCase(Locale.ROOT);
        boolean aggregate = "MOCK".equals(ch);
        if (!properties.mockEnabled()) {
            return List.of();
        }
        ZoneId zone = ZoneId.of("Asia/Shanghai");
        Instant start = date.atStartOfDay(zone).toInstant();
        Instant end = date.plusDays(1).atStartOfDay(zone).toInstant();
        List<PlatformBillLine> lines = new ArrayList<>();

        for (CabinetOrder order : orderRepository.findByCreatedAtBetween(start, end)) {
            if (!isGatewayBillableOrder(order)) {
                continue;
            }
            if (!aggregate && !ch.equalsIgnoreCase(
                    order.getPayChannel() == null ? "" : order.getPayChannel().trim())) {
                continue;
            }
            lines.add(new PlatformBillLine(
                    "WX-MOCK-" + order.getOrderId(),
                    order.getOrderId(),
                    order.getTotalAmountCents(),
                    order.getCreatedAt(),
                    "PAY",
                    null,
                    "{\"source\":\"mock\",\"type\":\"order\",\"payChannel\":\""
                            + safeChannel(order.getPayChannel()) + "\"}"
            ));
        }
        for (RechargeOrder recharge : rechargeRepository.findPaidBetween(start, end)) {
            if (!aggregate && !ch.equalsIgnoreCase(
                    recharge.getChannel() == null ? "" : recharge.getChannel().trim())) {
                continue;
            }
            lines.add(new PlatformBillLine(
                    "WX-MOCK-RCH-" + recharge.getOrderId(),
                    recharge.getOrderId(),
                    recharge.getAmountCents(),
                    recharge.getPaidAt(),
                    "RECHARGE",
                    null,
                    "{\"source\":\"mock\",\"type\":\"recharge\",\"status\":\""
                            + safeChannel(recharge.getStatus()) + "\"}"
            ));
        }
        // 通道退款（负向）与 ledger 中 WECHAT/ALIPAY RECHARGE_REFUND/REFUND 对齐
        for (PaymentOperation refund : findGatewayRefunds(start, end)) {
            if (!aggregate && !ch.equalsIgnoreCase(
                    refund.getChannel() == null ? "" : refund.getChannel().trim())) {
                continue;
            }
            String merchantOrderNo = firstNonBlank(refund.getOrderId(),
                    rechargeOrderIdFromIdempotency(refund.getIdempotencyKey()));
            lines.add(new PlatformBillLine(
                    "WX-MOCK-RF-" + refund.getOperationId(),
                    merchantOrderNo,
                    -Math.abs(refund.getAmountCents()),
                    refund.getCreatedAt(),
                    "REFUND",
                    null,
                    "{\"source\":\"mock\",\"type\":\"refund\",\"operationType\":\""
                            + safeChannel(refund.getOperationType()) + "\"}"
            ));
        }
        return lines;
    }

    private List<PaymentOperation> findGatewayRefunds(Instant start, Instant end) {
        return paymentOperationRepository.selectList(Wrappers.<PaymentOperation>lambdaQuery()
                .eq(PaymentOperation::getStatus, "COMPLETED")
                .in(PaymentOperation::getOperationType, GATEWAY_REFUND_TYPES)
                .in(PaymentOperation::getChannel, GATEWAY_PAY_CHANNELS)
                .ge(PaymentOperation::getCreatedAt, start)
                .lt(PaymentOperation::getCreatedAt, end));
    }

    /** 仅模拟支付通道入账：排除余额等站内扣款。 */
    static boolean isGatewayBillableOrder(CabinetOrder order) {
        if (order == null) {
            return false;
        }
        String status = order.getStatus() == null ? "" : order.getStatus().trim().toUpperCase(Locale.ROOT);
        if (!BILLABLE_ORDER_STATUSES.contains(status)) {
            return false;
        }
        String channel = order.getPayChannel() == null ? "" : order.getPayChannel().trim().toUpperCase(Locale.ROOT);
        return GATEWAY_PAY_CHANNELS.contains(channel);
    }

    static String rechargeOrderIdFromIdempotency(String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            return null;
        }
        String key = idempotencyKey.trim();
        // recharge-refund:{orderId} 或 RECHARGE-REFUND:{orderId}:amount:...
        String lower = key.toLowerCase(Locale.ROOT);
        if (lower.startsWith("recharge-refund:")) {
            String rest = key.substring("recharge-refund:".length());
            int colon = rest.indexOf(':');
            return colon > 0 ? rest.substring(0, colon) : rest;
        }
        return null;
    }

    private static String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) {
            return a.trim();
        }
        if (b != null && !b.isBlank()) {
            return b.trim();
        }
        return null;
    }

    private static String safeChannel(String payChannel) {
        return payChannel == null ? "" : payChannel.trim();
    }
}
