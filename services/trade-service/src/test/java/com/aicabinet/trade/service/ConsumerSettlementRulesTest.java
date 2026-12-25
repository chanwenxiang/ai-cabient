package com.aicabinet.trade.service;

import com.aicabinet.common.enums.SessionState;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.domain.UserInfo;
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
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 2026-12-24 业务规则拍板：识别异常熔断 / 自助退款风控 / 争议开门闸 / 迟到 ACK 状态边。
 * 2026-12-25 阈值放宽：熔断 ¥200/20件、争议拦开门 3 笔；自助退款维持 ¥50/每日3次。
 * 本类 mock 回落默认（getPositiveLimit/getInt 返回入参默认值），断言即代码默认值边界。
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
        // 默认上限 20 件（2026-12-25 放宽）：21 件触发
        String reason = confidenceService.anomalyReasonIfNeeded(
                recognition(new RecognizedItem("SKU-1", 21, 1.0f)));
        assertNotNull(reason);
        assertTrue(reason.contains("件数"));
        assertTrue(reason.contains("20"));
    }

    @Test
    void anomaly_quantityAtLimit_passes() {
        // 恰 20 件不触发（>20 才熔断）；金额 20×350=7000 分 < ¥200
        when(skuCatalogRepository.findAllById(List.of("SKU-1")))
                .thenReturn(List.of(sku("SKU-1", 350)));
        assertNull(confidenceService.anomalyReasonIfNeeded(
                recognition(new RecognizedItem("SKU-1", 20, 1.0f))));
    }

    @Test
    void anomaly_amountOverLimit_triggers() {
        // 默认上限 ¥200（2026-12-25 放宽）：2×¥110=¥220 触发；旧 ¥120 口径已放行
        when(skuCatalogRepository.findAllById(List.of("SKU-1")))
                .thenReturn(List.of(sku("SKU-1", 11_000)));
        String reason = confidenceService.anomalyReasonIfNeeded(
                recognition(new RecognizedItem("SKU-1", 2, 1.0f)));
        assertNotNull(reason);
        assertTrue(reason.contains("金额"));
        assertTrue(reason.contains("200"));
    }

    @Test
    void anomaly_amountAtLimit_passes() {
        // 恰 ¥200 不触发（>¥200 才熔断）
        when(skuCatalogRepository.findAllById(List.of("SKU-1")))
                .thenReturn(List.of(sku("SKU-1", 10_000)));
        assertNull(confidenceService.anomalyReasonIfNeeded(
                recognition(new RecognizedItem("SKU-1", 2, 1.0f))));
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
        // 默认单笔上限 ¥50（2026-12-25 维持，不收紧）：5001 分拒绝
        stubRefundBasics();
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> refundPolicyService.assertConsumerSelfRefundAllowed(order(), 5001, false));
        assertTrue(ex.getReason().contains("50.00"));
    }

    @Test
    void selfRefund_dailyThirdAllowed_fourthRejected() {
        // 默认每日 3 次（2026-12-25 维持）：当日已用 2 次可退第 3 次，已用 3 次拒绝。
        // countRefundsSince 同供日限与 30 天风控计数，同值 2/3 均 < 风控上限 5，不干扰断言。
        stubRefundBasics();
        when(paymentOperationMapper.countRefundsSince(eq(42L), any())).thenReturn(2L);
        refundPolicyService.assertConsumerSelfRefundAllowed(order(), 1000, false);

        when(paymentOperationMapper.countRefundsSince(eq(42L), any())).thenReturn(3L);
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> refundPolicyService.assertConsumerSelfRefundAllowed(order(), 1000, false));
        assertTrue(ex.getReason().contains("今日自助退款次数已达上限（3 次）"));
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
        // 恰 ¥50 放行（>¥50 才拒绝）
        stubRefundBasics();
        refundPolicyService.assertConsumerSelfRefundAllowed(order(), 5000, false);
    }

    private UserValidationService openDoorValidation(long openDisputes) {
        UserInfoMapper userInfoRepository = mock(UserInfoMapper.class);
        PayScoreService payScoreService = mock(PayScoreService.class);
        ShoppingSessionMapper sessionRepository = mock(ShoppingSessionMapper.class);
        UserValidationService validation = new UserValidationService(
                userInfoRepository, mock(UserAccountMapper.class), mock(RiskControlService.class),
                payScoreService, mock(CheckoutProperties.class), mock(ConsumerPreauthService.class),
                deviceRepository, mock(MerchantOpsConfigMapper.class),
                mock(CabinetOrderMapper.class), systemConfigService);
        validation.setSessionRepository(sessionRepository);
        when(sessionRepository.countByUserIdAndState(42L, SessionState.DISPUTED))
                .thenReturn(openDisputes);
        // 过争议闸后走免密放行，证明未被争议闸拦（欠款闸 getBoolean 未桩=关，
        // 进行中订单闸 deviceRepository 未桩=findById 返回 null 跳过）
        lenient().when(userInfoRepository.findById(42L)).thenReturn(Optional.of(new UserInfo()));
        lenient().when(payScoreService.isPasswordFreeReadyForChannel(any(UserInfo.class), anyString()))
                .thenReturn(true);
        return validation;
    }

    @Test
    void openDoor_twoOpenDisputes_allowed() {
        // 默认阈值 3（2026-12-25 放宽）：2 笔未结可继续开门
        assertDoesNotThrow(() -> openDoorValidation(2L).validateCanOpenDoor(42L, "DEV-1", "WECHAT"));
    }

    @Test
    void openDoor_threeOpenDisputes_blocked() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> openDoorValidation(3L).validateCanOpenDoor(42L, "DEV-1", "WECHAT"));
        assertTrue(ex.getReason().contains("3 笔账单争议"));
    }

    @Test
    void lateAck_failedToDisputed_edgeExists() {
        assertTrue(SessionState.FAILED.canTransitionTo(SessionState.DISPUTED));
        assertTrue(SessionState.CANCELLED.canTransitionTo(SessionState.DISPUTED));
    }
}
