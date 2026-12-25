package com.aicabinet.trade.service;

import com.aicabinet.common.enums.SessionState;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.MerchantOpsConfigMapper;
import com.aicabinet.trade.mapper.PaymentOperationMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.aicabinet.trade.mapper.UserAccountMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.config.CheckoutProperties;
import com.aicabinet.trade.recognition.RecognitionOutcome;
import com.aicabinet.trade.recognition.RecognizedItem;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/**
 * 2026-12-24 业务规则拍板：识别异常熔断 / 自助退款风控 / 争议开门闸 / 迟到 ACK 状态边。
 */
@ExtendWith(MockitoExtension.class)
class ConsumerSettlementRulesTest {

    @Mock SkuCatalogMapper skuCatalogRepository;
    @Mock SystemConfigService systemConfigService;
    @Mock DeviceInfoMapper deviceRepository;
    @Mock PaymentOperationMapper paymentOperationMapper;
    @Mock RefundPolicyService refundSelf;

    SettlementConfidenceService confidenceService;
    RefundPolicyService refundPolicyService;

    @BeforeEach
    void setUp() {
        confidenceService = new SettlementConfidenceService(skuCatalogRepository, systemConfigService);
        refundPolicyService = new RefundPolicyService(
                deviceRepository, systemConfigService, paymentOperationMapper, refundSelf);
        lenient().when(systemConfigService.getPositiveLimit(anyString(), anyInt()))
                .thenAnswer(inv -> inv.getArgument(1));
        lenient().when(systemConfigService.getInt(anyString(), anyInt()))
                .thenAnswer(inv -> inv.getArgument(1));
    }

    private RecognitionOutcome recognition(RecognizedItem... items) {
        return new RecognitionOutcome("T-1", List.of(items), 1.0f, false, "jiangyi", List.of());
    }

    private SkuCatalog sku(String id, int priceCents) {
        SkuCatalog sku = new SkuCatalog();
        sku.setSkuId(id);
        sku.setSkuName(id);
        sku.setPriceCents(priceCents);
        return sku;
    }

    @Test
    void anomaly_quantityOverLimit_triggers() {
        String reason = confidenceService.anomalyReasonIfNeeded(
                recognition(new RecognizedItem("SKU-1", 11, 1.0f)));
        assertNotNull(reason);
        assertTrue(reason.contains("件数"));
    }

    @Test
    void anomaly_amountOverLimit_triggers() {
        when(skuCatalogRepository.findAllById(List.of("SKU-1")))
                .thenReturn(List.of(sku("SKU-1", 6000)));
        String reason = confidenceService.anomalyReasonIfNeeded(
                recognition(new RecognizedItem("SKU-1", 2, 1.0f)));
        assertNotNull(reason);
        assertTrue(reason.contains("金额"));
    }

    @Test
    void anomaly_normalOrder_passes() {
        when(skuCatalogRepository.findAllById(List.of("SKU-1")))
                .thenReturn(List.of(sku("SKU-1", 350)));
        assertNull(confidenceService.anomalyReasonIfNeeded(
                recognition(new RecognizedItem("SKU-1", 3, 1.0f))));
    }

    @Test
    void anomaly_unknownSku_failClosed() {
        when(skuCatalogRepository.findAllById(List.of("SKU-X"))).thenReturn(List.of());
        assertNotNull(confidenceService.anomalyReasonIfNeeded(
                recognition(new RecognizedItem("SKU-X", 1, 1.0f))));
    }

    private CabinetOrder order() {
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-1");
        order.setUserId(42L);
        order.setDeviceId("DEV-1");
        order.setCreatedAt(Instant.now());
        return order;
    }

    private void stubRefundBasics() {
        lenient().when(refundSelf.allowsAutoRefund(anyString())).thenReturn(true);
        lenient().when(refundSelf.allowsConsumerPartialRefund()).thenReturn(true);
        lenient().when(paymentOperationMapper.countRefundsSince(eq(42L), any())).thenReturn(0L);
        lenient().when(paymentOperationMapper.sumCompletedChargeCentsSince(eq(42L), any()))
                .thenReturn(100_000L);
        lenient().when(paymentOperationMapper.sumCompletedRefundCentsSince(eq(42L), any()))
                .thenReturn(0L);
    }

    @Test
    void selfRefund_overSingleLimit_rejected() {
        stubRefundBasics();
        assertThrows(ResponseStatusException.class,
                () -> refundPolicyService.assertConsumerSelfRefundAllowed(order(), 3001, false));
    }

    @Test
    void selfRefund_riskCountReached_rejected() {
        stubRefundBasics();
        // 当日次数 0（过日限），近30天累计 5（命中风控）
        when(paymentOperationMapper.countRefundsSince(eq(42L), any())).thenAnswer(inv -> {
            Instant since = inv.getArgument(1);
            return since.isBefore(Instant.now().minus(1, java.time.temporal.ChronoUnit.DAYS)) ? 5L : 0L;
        });
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> refundPolicyService.assertConsumerSelfRefundAllowed(order(), 1000, false));
        assertTrue(ex.getReason().contains("人工审核"));
    }

    @Test
    void selfRefund_riskRatioExceeded_rejected() {
        stubRefundBasics();
        when(paymentOperationMapper.sumCompletedChargeCentsSince(eq(42L), any()))
                .thenReturn(10_000L);
        when(paymentOperationMapper.sumCompletedRefundCentsSince(eq(42L), any()))
                .thenReturn(2_500L);
        // (2500+1000)/10000 = 35% > 30%
        assertThrows(ResponseStatusException.class,
                () -> refundPolicyService.assertConsumerSelfRefundAllowed(order(), 1000, false));
    }

    @Test
    void selfRefund_withinLimits_passes() {
        stubRefundBasics();
        refundPolicyService.assertConsumerSelfRefundAllowed(order(), 3000, false);
    }

    @Test
    void openDoor_twoOpenDisputes_blocked(
            @Mock UserInfoMapper userInfoRepository,
            @Mock UserAccountMapper userAccountRepository,
            @Mock RiskControlService riskControlService,
            @Mock PayScoreService payScoreService,
            @Mock CheckoutProperties checkoutProperties,
            @Mock ConsumerPreauthService consumerPreauthService,
            @Mock MerchantOpsConfigMapper opsConfigRepository,
            @Mock CabinetOrderMapper orderRepository,
            @Mock ShoppingSessionMapper sessionRepository) {
        UserValidationService validation = new UserValidationService(
                userInfoRepository, userAccountRepository, riskControlService, payScoreService,
                checkoutProperties, consumerPreauthService, deviceRepository,
                opsConfigRepository, orderRepository, systemConfigService);
        validation.setSessionRepository(sessionRepository);
        when(sessionRepository.countByUserIdAndState(42L, SessionState.DISPUTED)).thenReturn(2L);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> validation.validateCanOpenDoor(42L, "DEV-1"));
        assertTrue(ex.getReason().contains("争议"));
    }

    @Test
    void lateAck_failedToDisputed_edgeExists() {
        assertTrue(SessionState.FAILED.canTransitionTo(SessionState.DISPUTED));
        assertTrue(SessionState.CANCELLED.canTransitionTo(SessionState.DISPUTED));
    }
}
