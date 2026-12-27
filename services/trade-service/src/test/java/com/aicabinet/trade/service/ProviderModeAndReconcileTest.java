package com.aicabinet.trade.service;

import com.aicabinet.trade.config.ProviderModeProperties;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.MerchantPaymentOnboarding;
import com.aicabinet.trade.domain.PayScoreOrder;
import com.aicabinet.trade.domain.ProviderProfitSharingInstruction;
import com.aicabinet.trade.mapper.MerchantPaymentOnboardingMapper;
import com.aicabinet.trade.mapper.PayScoreOrderMapper;
import com.aicabinet.trade.mapper.ProviderProfitSharingInstructionMapper;
import com.aicabinet.trade.mapper.ProviderProfitSharingRefundEventMapper;
import com.aicabinet.trade.payment.ProviderChannelClient;
import com.aicabinet.trade.payment.WeChatPayScoreClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 第三轮 P0：支付分查单对账 + 服务商模式骨架（开关/30%上限/退款回退/UNKNOWN处置）。 */
class ProviderModeAndReconcileTest {

    static {
        // 批次B lock/reconcile 写侧用 LambdaUpdateWrapper，单测须预置实体表元信息
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                PayScoreOrder.class);
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                ProviderProfitSharingInstruction.class);
    }

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler h) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, h);
    }

    private static CabinetOrder order(String merchantId, int totalCents) {
        CabinetOrder o = new CabinetOrder();
        o.setOrderId("ORD-1");
        o.setMerchantId(merchantId);
        o.setTotalAmountCents(totalCents);
        return o;
    }

    private ProviderProfitSharingService providerService(boolean enabled, int feeBps,
                                                         AtomicReference<ProviderProfitSharingInstruction> stored) {
        MerchantPaymentOnboardingMapper onboarding = proxy(MerchantPaymentOnboardingMapper.class, (p, m, a) -> {
            if (m.getName().equals("findByMerchantAndChannel")) {
                MerchantPaymentOnboarding row = new MerchantPaymentOnboarding();
                row.setStatus("ACTIVE");
                row.setExternalMchId("sub-mch-1");
                return Optional.of(row);
            }
            return null;
        });
        ProviderProfitSharingInstructionMapper instructions =
                proxy(ProviderProfitSharingInstructionMapper.class, (p, m, a) -> {
                    switch (m.getName()) {
                        case "findByOrderId" -> {
                            return Optional.ofNullable(stored.get());
                        }
                        case "insert" -> {
                            stored.set((ProviderProfitSharingInstruction) a[0]);
                            return 1;
                        }
                        case "updateById", "update" -> {
                            return 1;
                        }
                        default -> {
                            return null;
                        }
                    }
                });
        return new ProviderProfitSharingService(new ProviderModeProperties(enabled, feeBps),
                onboarding, instructions,
                // V630：退款事件幂等键插入返回影响行数（1=新事件，0=重放）
                proxy(ProviderProfitSharingRefundEventMapper.class,
                        (p, m, a) -> "insertIfAbsent".equals(m.getName()) ? 1 : null),
                new ProviderChannelClient.NoopProviderChannelClient());
    }

    @Test
    void providerModeOffKeepsLedgerMode() {
        var stored = new AtomicReference<ProviderProfitSharingInstruction>();
        assertTrue(providerService(false, 1000, stored).planForOrder(order("M1", 10000)).isEmpty());
        assertEquals(null, stored.get());
    }

    @Test
    void feeWithinCapUsesProfitSharing() {
        var stored = new AtomicReference<ProviderProfitSharingInstruction>();
        var ins = providerService(true, 1000, stored).planForOrder(order("M1", 10000)).orElseThrow();
        assertEquals("PROFIT_SHARING", ins.getMode());
        assertEquals(1000, ins.getPlatformFeeCents());
        assertEquals("sub-mch-1", ins.getSubMchId());
        assertEquals("PENDING", ins.getStatus());
    }

    @Test
    void feeOverCapFallsToLeaseBill() {
        var stored = new AtomicReference<ProviderProfitSharingInstruction>();
        var ins = providerService(true, 4000, stored).planForOrder(order("M1", 10000)).orElseThrow();
        assertEquals("LEASE_BILL", ins.getMode());
        assertEquals(4000, ins.getPlatformFeeCents());
    }

    @Test
    void refundReturnIsProportionalAndCapped() {
        var stored = new AtomicReference<ProviderProfitSharingInstruction>();
        var svc = providerService(true, 1000, stored);
        svc.planForOrder(order("M1", 10000));
        // V630：退款返还必须带 refundEventId 幂等键，否则 fail-closed 不累加
        var after = svc.markRefundReturn("ORD-1", "REFUND-EVT-1", 5000).orElseThrow();
        assertEquals(500, after.getRefundReturnCents());
        // 分账尚未提交（PENDING）时先累加回退额并保留原状态，提交成功后链式触发回退；
        // 直接置 RETURN_PENDING 会让 submitIfPossible 的 CAS（PENDING/FAILED）永不命中。
        assertEquals("PENDING", after.getStatus());
        var capped = svc.markRefundReturn("ORD-1", "REFUND-EVT-2", 100000).orElseThrow();
        assertEquals(1000, capped.getRefundReturnCents());
    }

    @Test
    void reconcileFeedsChannelStateToNotify() throws Exception {
        PayScoreOrder po = new PayScoreOrder();
        po.setPayscoreOrderId("PS-1");
        po.setOutOrderNo("SESSION-1");
        po.setOrderId("ORD-1");
        po.setOrderState("UNKNOWN");
        po.setReconcileAttempts(0);
        PayScoreOrderMapper mapper = proxy(PayScoreOrderMapper.class, (p, m, a) -> {
            if (m.getName().equals("findReconcileCandidates")) {
                return List.of(po);
            }
            if (m.getName().equals("update")) {
                return 1;
            }
            return null;
        });
        WeChatPayScoreClient client = new WeChatPayScoreClient(null, null, null) {
            @Override
            public com.fasterxml.jackson.databind.JsonNode queryServiceOrder(String outOrderNo) {
                try {
                    return new ObjectMapper().readTree(
                            "{\"state\":\"DONE\",\"transaction_id\":\"TX-1\"}");
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }
        };
        AtomicReference<String> notifiedState = new AtomicReference<>();
        PayScoreOrderNotifyService notify = new PayScoreOrderNotifyService(
                null, null, null, null, null, null, null, null, null) {
            @Override
            public void handleOrderNotify(com.fasterxml.jackson.databind.JsonNode event) {
                notifiedState.set(event.path("state").asText());
            }
        };
        var svc = new PayScoreReconcileService(mapper, client, notify, null);
        assertEquals(1, svc.reconcileOnce(Instant.now()));
        assertEquals("DONE", notifiedState.get());
    }

    @Test
    void reconcileNotCompletedBecomesExpiredDunning() throws Exception {
        PayScoreOrder po = new PayScoreOrder();
        po.setPayscoreOrderId("PS-2");
        po.setOutOrderNo("SESSION-2");
        po.setOrderState("UNKNOWN");
        po.setReconcileAttempts(0);
        PayScoreOrderMapper mapper = proxy(PayScoreOrderMapper.class, (p, m, a) -> {
            if (m.getName().equals("findReconcileCandidates")) {
                return List.of(po);
            }
            return 1;
        });
        WeChatPayScoreClient client = new WeChatPayScoreClient(null, null, null) {
            @Override
            public com.fasterxml.jackson.databind.JsonNode queryServiceOrder(String outOrderNo) {
                try {
                    return new ObjectMapper().readTree("{\"state\":\"DOING\"}");
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }
        };
        AtomicReference<String> notifiedState = new AtomicReference<>();
        PayScoreOrderNotifyService notify = new PayScoreOrderNotifyService(
                null, null, null, null, null, null, null, null, null) {
            @Override
            public void handleOrderNotify(com.fasterxml.jackson.databind.JsonNode event) {
                notifiedState.set(event.path("state").asText());
            }
        };
        new PayScoreReconcileService(mapper, client, notify, null).reconcileOnce(Instant.now());
        assertEquals("EXPIRED", notifiedState.get());
    }
}
