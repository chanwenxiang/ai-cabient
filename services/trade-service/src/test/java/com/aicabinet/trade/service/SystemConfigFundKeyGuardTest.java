package com.aicabinet.trade.service;

import com.aicabinet.trade.config.AlipayMiniProperties;
import com.aicabinet.trade.config.AlipayProperties;
import com.aicabinet.trade.config.PayScoreProperties;
import com.aicabinet.trade.config.QrProperties;
import com.aicabinet.trade.config.SecurityProperties;
import com.aicabinet.trade.config.WeChatMiniAppProperties;
import com.aicabinet.trade.config.WeChatPayProperties;
import com.aicabinet.trade.config.WeChatWebProperties;
import com.aicabinet.trade.domain.SystemConfig;
import com.aicabinet.trade.domain.SystemConfigChangeRequest;
import com.aicabinet.trade.mapper.SystemConfigChangeRequestMapper;
import com.aicabinet.trade.domain.SystemConfigHistory;
import com.aicabinet.trade.mapper.SystemConfigHistoryMapper;
import com.aicabinet.trade.mapper.SystemConfigMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * AU-048：资金阈值键写守卫（值校验 + 强制留痕）与审计开关默认改开。
 * 推翻 F1 旧不变式「默认零留痕」——键族留痕 fail-open、其余键仍可显式关。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class SystemConfigFundKeyGuardTest {

    @Mock private SystemConfigMapper repository;
    @Mock private SystemConfigHistoryMapper historyRepository;
    @Mock private AdminAuditService auditService;
    @Mock private DistributedLockService distributedLockService;

    private SystemConfigService service;

    @BeforeEach
    void setUp() {
        service = new SystemConfigService(
                repository, historyRepository, auditService,
                new SecurityProperties(false),
                new AlipayProperties(false, "", "", "", "", "", "", "", "", "", "", "", ""),
                new AlipayMiniProperties(false, ""),
                new WeChatPayProperties(false, "", "", "", "", "", "", "", true),
                new PayScoreProperties(false, false, 550, false, "", "", "", ""),
                new WeChatWebProperties(false, "", ""),
                new WeChatMiniAppProperties(false, "", "", "", "", "", "", "", "", "", "", "formal"),
                new QrProperties("", "", "", "", ""),
                com.aicabinet.trade.config.MerchantDailyReportProperties.disabled(),
                distributedLockService, null);
        ReflectionTestUtils.setField(service, "self", service);
        lenient().when(distributedLockService.tryLock(anyString(), anyLong(), anyLong())).thenReturn(true);
        lenient().when(repository.save(any(SystemConfig.class))).thenAnswer(inv -> inv.getArgument(0));
        lenient().when(historyRepository.save(any(SystemConfigHistory.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        lenient().when(repository.findByIdForUpdate(anyString())).thenReturn(Optional.empty());
    }

    /** 库中显式写入审计开关的当前值（区别于「库里没这一行」的默认态）。 */
    private void auditSwitchRow(String value) {
        SystemConfig flag = new SystemConfig();
        flag.setConfigKey(SystemConfigService.OPS_CONFIG_AUDIT_ENABLED);
        flag.setConfigValue(value);
        when(repository.findById(SystemConfigService.OPS_CONFIG_AUDIT_ENABLED)).thenReturn(Optional.of(flag));
    }

    @Test
    void upsert_riskThreshold_validValue_saves() {
        service.upsert(SystemConfigService.RISK_MAX_DISPUTES_PER_7_DAYS, "5", "d", 9L);
        verify(repository).save(any(SystemConfig.class));
    }

    @Test
    void upsert_riskThreshold_auditDisabled_stillForcesHistoryAndAdminAudit() {
        auditSwitchRow("false");
        service.upsert(SystemConfigService.RISK_MAX_DISPUTES_PER_7_DAYS, "5", "d", 9L);
        verify(historyRepository).save(any(SystemConfigHistory.class));
        verify(auditService).appendLog(9L, "CONFIG_UPSERT", "system_config",
                SystemConfigService.RISK_MAX_DISPUTES_PER_7_DAYS, "（未配置） → 5");
    }

    @Test
    void upsert_fundKey_negativeValue_rejected400() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.upsert(SystemConfigService.RECHARGE_MAX_CENTS, "-1", "d", 9L));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verify(repository, never()).save(any());
    }

    @Test
    void upsert_fundKey_nonNumeric_rejected400() {
        assertThrows(ResponseStatusException.class,
                () -> service.upsert(SystemConfigService.REFUND_AUTO_APPROVE_MAX_CENTS, "abc", "d", 9L));
        verify(repository, never()).save(any());
    }

    @Test
    void upsert_fundKey_overflowInt_rejected400() {
        // 读取侧 getInt：>Integer.MAX_VALUE 的值会当场炸读取路径，必须在写侧拒
        assertThrows(ResponseStatusException.class,
                () -> service.upsert(SystemConfigService.MERCHANT_WITHDRAW_DAILY_LIMIT_CENTS,
                        "99999999999", "d", 9L));
        verify(repository, never()).save(any());
    }

    @Test
    void upsert_limitKey_zero_rejected400_dc6() {
        // DC-6（2026-10-19 拍板）：上限型资金键不允许 0——旧口径「0=不限制」是 fail-open 缺口
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.upsert(SystemConfigService.RECHARGE_MAX_CENTS, "0", "d", 9L));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertTrue(String.valueOf(ex.getReason()).contains("上限"));
        verify(repository, never()).save(any());
    }

    @Test
    void upsert_limitKey_zero_allThreeKeys_rejected400() {
        for (String key : java.util.List.of(
                SystemConfigService.RECHARGE_MAX_CENTS,
                SystemConfigService.BALANCE_REFUND_MAX_CENTS,
                SystemConfigService.REFUND_SELF_MAX_CENTS)) {
            ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                    () -> service.upsert(key, "0", "d", 9L));
            assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode(), key);
        }
        verify(repository, never()).save(any());
    }

    @Test
    void upsert_nonLimitFundKey_zero_stillAllowed() {
        // 提现族 0 语义（免收/全部人工审核/不封顶）是 2026-10-16 拍板，不在 DC-6 范围
        service.upsert(SystemConfigService.MERCHANT_WITHDRAW_FEE_CENTS, "0", "d", 9L);
        verify(repository).save(any(SystemConfig.class));
    }

    @Test
    void upsert_refundMin_zero_rejected400() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.upsert(SystemConfigService.BALANCE_REFUND_MIN_CENTS, "0", "d", 9L));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verify(repository, never()).save(any());
    }

    @Test
    void getBalanceRefundMin_aboveMax_fallsBackToDefault() {
        SystemConfig min = new SystemConfig();
        min.setConfigKey(SystemConfigService.BALANCE_REFUND_MIN_CENTS);
        min.setConfigValue("60000");
        when(repository.findById(SystemConfigService.BALANCE_REFUND_MIN_CENTS)).thenReturn(Optional.of(min));
        SystemConfig max = new SystemConfig();
        max.setConfigKey(SystemConfigService.BALANCE_REFUND_MAX_CENTS);
        max.setConfigValue("50000");
        when(repository.findById(SystemConfigService.BALANCE_REFUND_MAX_CENTS)).thenReturn(Optional.of(max));

        assertEquals(100, service.getBalanceRefundMinCents());
    }

    @Test
    void getPositiveLimit_nonPositiveValue_fallsBackToDefault_dc6() {
        // 读侧双保险：存量行配了 0（旧口径遗留）⇒ 回落默认上限，不再放开
        SystemConfig row = new SystemConfig();
        row.setConfigKey(SystemConfigService.RECHARGE_MAX_CENTS);
        row.setConfigValue("0");
        when(repository.findById(SystemConfigService.RECHARGE_MAX_CENTS)).thenReturn(Optional.of(row));
        assertEquals(500_000, service.getPositiveLimit(SystemConfigService.RECHARGE_MAX_CENTS, 500_000));
    }

    @Test
    void getPositiveLimit_positiveValue_passesThrough() {
        SystemConfig row = new SystemConfig();
        row.setConfigKey(SystemConfigService.RECHARGE_MAX_CENTS);
        row.setConfigValue("800000");
        when(repository.findById(SystemConfigService.RECHARGE_MAX_CENTS)).thenReturn(Optional.of(row));
        assertEquals(800_000, service.getPositiveLimit(SystemConfigService.RECHARGE_MAX_CENTS, 500_000));
    }

    // ── S12 扩面（2026-11-14 拍板，docs/PENDING_DECISIONS_R23_2026-11-14.md ⑧）：资金键天花板 ──

    @Test
    void upsert_feeBps_aboveCeiling_rejected400() {
        // 提现手续费率天花板 1000bps（=10%）：老系统 6‰=60bps，1001bps 即荒谬值
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.upsert(SystemConfigService.MERCHANT_WITHDRAW_FEE_BPS, "1001", "d", 9L));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertTrue(String.valueOf(ex.getReason()).contains("天花板"));
        verify(repository, never()).save(any());
    }

    @Test
    void upsert_feeBps_atCeiling_allowed() {
        service.upsert(SystemConfigService.MERCHANT_WITHDRAW_FEE_BPS, "1000", "d", 9L);
        verify(repository).save(any(SystemConfig.class));
    }

    @Test
    void upsert_perMerchantFeePrefix_aboveCeiling_rejected400() {
        // 按商户费率覆盖键（前缀形态，不在 FUND_GUARDED_KEYS）同受天花板
        String prefixed = SystemConfigService.MERCHANT_WITHDRAW_FEE_BPS_PREFIX + "MCH-T1";
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.upsert(prefixed, "1500", "d", 9L));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode(), prefixed);
        verify(repository, never()).save(any());
    }

    @Test
    void upsert_perMerchantFeePrefix_zeroAllowed_atCeilingRejected() {
        // 0 = 该商户免收（合法语义）；前缀键 0 走同一条校验链不误伤
        service.upsert(SystemConfigService.MERCHANT_WITHDRAW_FEE_BPS_PREFIX + "MCH-T1",
                "0", "d", 9L);
        verify(repository).save(any(SystemConfig.class));
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.upsert(SystemConfigService.MERCHANT_WITHDRAW_FEE_BPS_PREFIX + "MCH-T1",
                        "1001", "d", 9L));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
    }

    @Test
    void upsert_preauth_aboveCeiling_rejected400_zeroAllowed() {
        // checkout.preauth_cents 此前完全无写侧校验（S12 扩面前）：天花板 ¥1 万；0=关闭预授权合法
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.upsert(SystemConfigService.CHECKOUT_PREAUTH_CENTS, "1000001", "d", 9L));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verify(repository, never()).save(any());

        service.upsert(SystemConfigService.CHECKOUT_PREAUTH_CENTS, "0", "d", 9L);
        verify(repository).save(any(SystemConfig.class));
    }

    @Test
    void upsert_refundMaxCents_aboveCeiling_rejected400() {
        // balance.refund.max_cents：DC-6 拒 0 之后，S12 再拒 >¥5 万
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.upsert(SystemConfigService.BALANCE_REFUND_MAX_CENTS,
                        "5000001", "d", 9L));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verify(repository, never()).save(any());
    }

    @Test
    void getPositiveLimit_aboveCeiling_fallsBackToDefault_s12() {
        // 读侧双保险：存量行荒谬值（写侧 400 之前入的）⇒ 回落默认而非放大资金乘数
        SystemConfig row = new SystemConfig();
        row.setConfigKey(SystemConfigService.BALANCE_REFUND_MAX_CENTS);
        row.setConfigValue("6000000");
        when(repository.findById(SystemConfigService.BALANCE_REFUND_MAX_CENTS))
                .thenReturn(Optional.of(row));
        assertEquals(500_000,
                service.getPositiveLimit(SystemConfigService.BALANCE_REFUND_MAX_CENTS, 500_000));
    }

    @Test
    void getPositiveLimit_atCeiling_passesThrough_s12() {
        SystemConfig row = new SystemConfig();
        row.setConfigKey(SystemConfigService.BALANCE_REFUND_MAX_CENTS);
        row.setConfigValue("5000000");
        when(repository.findById(SystemConfigService.BALANCE_REFUND_MAX_CENTS))
                .thenReturn(Optional.of(row));
        assertEquals(5_000_000,
                service.getPositiveLimit(SystemConfigService.BALANCE_REFUND_MAX_CENTS, 500_000));
    }

    @Test
    void consumerPublicConfig_limitKeys_fallBackLikeDecisionPath_s12() {
        // 展示面与判定侧同源：超天花板的存量行 / 非正值都不得原样下发给客户端。
        SystemConfig refund = new SystemConfig();
        refund.setConfigKey(SystemConfigService.BALANCE_REFUND_MAX_CENTS);
        refund.setConfigValue("6000000"); // S12：超过 ¥5 万天花板
        when(repository.findById(SystemConfigService.BALANCE_REFUND_MAX_CENTS))
                .thenReturn(Optional.of(refund));
        SystemConfig recharge = new SystemConfig();
        recharge.setConfigKey(SystemConfigService.RECHARGE_MAX_CENTS);
        recharge.setConfigValue("0"); // DC-6：0 不再表示「不限制」
        when(repository.findById(SystemConfigService.RECHARGE_MAX_CENTS))
                .thenReturn(Optional.of(recharge));

        var consumer = service.consumerPublicConfig();
        assertEquals("500000", consumer.get("balanceRefundMaxCents"));
        assertEquals("500000", consumer.get("rechargeMaxCents"));
    }

    @Test
    void publicConfigs_exposeWithdrawAndRefundMinimums() {
        SystemConfig merchantMin = new SystemConfig();
        merchantMin.setConfigKey("merchant.withdraw.min_cents");
        merchantMin.setConfigValue("1000");
        when(repository.findById("merchant.withdraw.min_cents")).thenReturn(Optional.of(merchantMin));
        SystemConfig lineMin = new SystemConfig();
        lineMin.setConfigKey("line.withdraw.min_cents");
        lineMin.setConfigValue("500");
        when(repository.findById("line.withdraw.min_cents")).thenReturn(Optional.of(lineMin));
        SystemConfig refundMin = new SystemConfig();
        refundMin.setConfigKey("balance.refund.min_cents");
        refundMin.setConfigValue("200");
        when(repository.findById("balance.refund.min_cents")).thenReturn(Optional.of(refundMin));

        var merchant = service.merchantPublicConfig();
        var consumer = service.consumerPublicConfig();

        assertEquals("1000", merchant.get("merchantWithdrawMinCents"));
        assertEquals("500", merchant.get("lineWithdrawMinCents"));
        assertEquals("200", consumer.get("balanceRefundMinCents"));
    }

    @Test
    void merchantPublicConfig_missingWithdrawMinimums_doesNotInventDefaults() {
        var merchant = service.merchantPublicConfig();
        assertNull(merchant.get("merchantWithdrawMinCents"));
        assertNull(merchant.get("lineWithdrawMinCents"));
    }

    @Test
    void consumerPublicConfig_limitKeys_passThroughValidValues_s12() {
        // 双向钉住：合法值必须原样透传，防止把修复写成「永远回落默认」。
        SystemConfig refund = new SystemConfig();
        refund.setConfigKey(SystemConfigService.BALANCE_REFUND_MAX_CENTS);
        refund.setConfigValue("800000");
        when(repository.findById(SystemConfigService.BALANCE_REFUND_MAX_CENTS))
                .thenReturn(Optional.of(refund));

        assertEquals("800000", service.consumerPublicConfig().get("balanceRefundMaxCents"));
    }

    @Test
    void upsert_fundKey_auditExplicitlyDisabled_stillLeavesHistory() {
        // 攻击形态：先把开关关掉，再改资金键——键族留痕必须不受开关节制
        auditSwitchRow("false");
        service.upsert(SystemConfigService.RECHARGE_MAX_CENTS, "1", "d", 9L);
        verify(historyRepository).save(any(SystemConfigHistory.class));
        verify(auditService).appendLog(anyLong(), anyString(), anyString(), anyString(), anyString());
    }

    /**
     * MA-068：布尔型「资金动作开关」（自动免单）不在 FUND_GUARDED_KEYS 里（那里的校验只吃整数，
     * 塞进去会把 "true"/"false" 判成 400），但审计总开关关掉时同样必须留痕——
     * 否则「谁把免单打开了」在 dev/线上都查不到（实测 dev 的 ops.config.audit.enabled 就是 false）。
     */
    @Test
    void upsert_auditForcedSwitchKey_auditExplicitlyDisabled_stillLeavesHistory() {
        auditSwitchRow("false");

        service.upsert(SystemConfigService.DISPUTE_AUTO_WAIVE_ENABLED, "true", "d", 9L);

        verify(historyRepository).save(any(SystemConfigHistory.class));
        verify(auditService).appendLog(anyLong(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void delete_fundKey_auditExplicitlyDisabled_stillLeavesHistory() {
        auditSwitchRow("false");
        SystemConfig existing = new SystemConfig();
        existing.setConfigKey(SystemConfigService.MERCHANT_WITHDRAW_MAX_CENTS);
        existing.setConfigValue("1000");
        when(repository.findByIdForUpdate(SystemConfigService.MERCHANT_WITHDRAW_MAX_CENTS))
                .thenReturn(Optional.of(existing));

        service.delete(SystemConfigService.MERCHANT_WITHDRAW_MAX_CENTS, 9L);

        verify(historyRepository).save(any(SystemConfigHistory.class));
    }

    @Test
    void upsert_nonFundKey_auditRowAbsent_defaultOn_recordsHistory() {
        // 默认改开的核心断言：库里没有开关行 ⇒ 视为开启（旧设计=视为关⇒零留痕，被 AU-048 推翻）
        when(repository.findById(SystemConfigService.OPS_CONFIG_AUDIT_ENABLED)).thenReturn(Optional.empty());
        service.upsert(SystemConfigService.CONSUMER_ORDER_SEARCH_ENABLED, "true", "d", 9L);
        verify(historyRepository).save(any(SystemConfigHistory.class));
    }

    @Test
    void upsert_nonFundKey_auditExplicitlyDisabled_stillRecordsHistory_c1() {
        // C1 推翻旧不变式：所有配置变更恒留痕，审计开关不可关闭
        auditSwitchRow("false");
        service.upsert(SystemConfigService.CONSUMER_ORDER_SEARCH_ENABLED, "true", "d", 9L);
        verify(historyRepository).save(any(SystemConfigHistory.class));
        verify(auditService).appendLog(anyLong(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void upsert_rechargeBonusPercent_over100_rejected400_c1() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.upsert(SystemConfigService.RECHARGE_BONUS_PERCENT, "1000", "d", 9L));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verify(repository, never()).save(any());
    }

    @Test
    void upsert_rechargeBonusPercent_at100_allowed_c1() {
        service.upsert(SystemConfigService.RECHARGE_BONUS_PERCENT, "100", "d", 9L);
        verify(repository).save(any(SystemConfig.class));
        verify(historyRepository).save(any(SystemConfigHistory.class));
    }

    @Test
    void upsert_clearanceDiscount_100_rejected99Allowed_c1() {
        assertThrows(ResponseStatusException.class,
                () -> service.upsert(SystemConfigService.PRICING_CLEARANCE_DISCOUNT_PERCENT, "100", "d", 9L));
        assertThrows(ResponseStatusException.class,
                () -> service.upsert(SystemConfigService.PRICING_TIME_WINDOW_DISCOUNT_PERCENT, "-1", "d", 9L));
        service.upsert(SystemConfigService.PRICING_CLEARANCE_DISCOUNT_PERCENT, "99", "d", 9L);
        verify(repository).save(any(SystemConfig.class));
    }

    @Test
    void upsert_unregisteredKey_rejected400_c1() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.upsert("pricing.some.flag", "1", "d", 9L));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertTrue(String.valueOf(ex.getReason()).contains("未注册"));
        verify(repository, never()).save(any());
    }

    @Test
    void upsert_unregisteredExistingKey_grandfatherAllowed_c1() {
        SystemConfig existing = new SystemConfig();
        existing.setConfigKey("legacy.some.key");
        existing.setConfigValue("1");
        when(repository.findByIdForUpdate("legacy.some.key")).thenReturn(Optional.of(existing));
        service.upsert("legacy.some.key", "2", "d", 9L);
        verify(repository).save(any(SystemConfig.class));
        verify(historyRepository).save(any(SystemConfigHistory.class));
    }

    @Test
    void upsert_turnOffAuditSwitch_itselfLeavesHistory_c1() {
        auditSwitchRow("true");
        service.upsert(SystemConfigService.OPS_CONFIG_AUDIT_ENABLED, "false", "d", 9L);
        verify(historyRepository).save(any(SystemConfigHistory.class));
        verify(auditService).appendLog(9L, "CONFIG_UPSERT", "system_config",
                SystemConfigService.OPS_CONFIG_AUDIT_ENABLED, "（未配置） → false");
    }

    @Test
    void delete_dangerousKey_withoutConfirm_rejected_c1() {
        assertThrows(ResponseStatusException.class,
                () -> service.delete(SystemConfigService.RECHARGE_BONUS_PERCENT, 9L, false));
        verify(repository, never()).deleteById(anyString());
    }

    @Test
    void delete_dangerousKey_withConfirm_leavesHistory_c1() {
        SystemConfig existing = new SystemConfig();
        existing.setConfigKey(SystemConfigService.RECHARGE_BONUS_PERCENT);
        existing.setConfigValue("10");
        when(repository.findByIdForUpdate(SystemConfigService.RECHARGE_BONUS_PERCENT))
                .thenReturn(Optional.of(existing));
        service.delete(SystemConfigService.RECHARGE_BONUS_PERCENT, 9L, true);
        verify(repository).deleteById(SystemConfigService.RECHARGE_BONUS_PERCENT);
        verify(historyRepository).save(any(SystemConfigHistory.class));
    }

    @Test
    void upsert_v637ThresholdKeys_zeroAndAboveCeilingRejected() {
        for (String key : java.util.List.of(
                SystemConfigService.CS_MONEY_PLATFORM_EXEMPT_MAX_CENTS,
                SystemConfigService.INVENTORY_LOSS_SINGLE_THRESHOLD_CENTS,
                SystemConfigService.INVENTORY_LOSS_DAILY_THRESHOLD_CENTS,
                SystemConfigService.INVENTORY_LOSS_STRICT_SINGLE_THRESHOLD_CENTS,
                SystemConfigService.INVENTORY_LOSS_STRICT_DAILY_THRESHOLD_CENTS,
                SystemConfigService.INVENTORY_GAIN_AUTO_APPROVE_MAX_CENTS,
                SystemConfigService.INVENTORY_GAIN_AUTO_APPROVE_DAILY_MAX_CENTS,
                SystemConfigService.WAREHOUSE_INBOUND_AUTO_APPROVE_MAX_CENTS,
                SystemConfigService.WAREHOUSE_INBOUND_AUTO_APPROVE_DAILY_MAX_CENTS,
                SystemConfigService.APPROVAL_SELF_APPROVE_MAX_CENTS)) {
            assertThrows(ResponseStatusException.class,
                    () -> service.upsert(key, "0", "d", 9L), key);
        }
        assertThrows(ResponseStatusException.class, () -> service.upsert(
                SystemConfigService.CS_MONEY_PLATFORM_EXEMPT_MAX_CENTS, "100001", "d", 9L));
        assertThrows(ResponseStatusException.class, () -> service.upsert(
                SystemConfigService.INVENTORY_GAIN_AUTO_APPROVE_MAX_CENTS, "1000001", "d", 9L));
        assertThrows(ResponseStatusException.class, () -> service.upsert(
                SystemConfigService.APPROVAL_SELF_APPROVE_MAX_CENTS, "10000001", "d", 9L));
        verify(repository, never()).save(any());
        // 天花板内合法值可写（证明已注册且非一律拒绝）
        service.upsert(SystemConfigService.INVENTORY_LOSS_SINGLE_THRESHOLD_CENTS, "50000", "d", 9L);
        verify(repository).save(any(SystemConfig.class));
    }

    @Test
    void upsert_superAdminPhoneKey_registered() {
        service.upsert(SystemConfigService.OPS_ALERT_SUPER_ADMIN_PHONE, "13800000000", "d", 9L);
        verify(repository).save(any(SystemConfig.class));
    }

    private SystemConfigChangeRequest breakGlassRequest(java.time.Instant createdAt) {
        SystemConfigChangeRequest req = new SystemConfigChangeRequest();
        req.setRequestId(5L);
        req.setConfigKey(SystemConfigService.INVENTORY_LOSS_SINGLE_THRESHOLD_CENTS);
        req.setAction("UPSERT");
        req.setOldValue("50000");
        req.setNewValue("60000");
        req.setRequesterId(8L);
        req.setStatus("BREAK_GLASS_PENDING");
        req.setCreatedAt(createdAt);
        req.setEffectiveAt(createdAt.plus(java.time.Duration.ofHours(1)));
        return req;
    }

    @Test
    void createChangeRequest_dedupHitBreakGlass_wordingNotDualReview() {
        SystemConfigChangeRequestMapper changeRequests =
                org.mockito.Mockito.mock(SystemConfigChangeRequestMapper.class);
        service.setChangeRequestRepository(changeRequests);
        when(changeRequests.findPendingByKeyAction(
                SystemConfigService.INVENTORY_LOSS_SINGLE_THRESHOLD_CENTS, "UPSERT"))
                .thenReturn(Optional.of(breakGlassRequest(java.time.Instant.now())));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.createChangeRequest(
                        SystemConfigService.INVENTORY_LOSS_SINGLE_THRESHOLD_CENTS, "UPSERT",
                        "50000", "70000", "d", "r", 9L));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertTrue(String.valueOf(ex.getReason()).contains("破窗待生效"), ex.getReason());
        assertTrue(!String.valueOf(ex.getReason()).contains("另一管理员"), ex.getReason());
    }

    @Test
    void createChangeRequest_expiredBreakGlass_expiresBreakGlassPending() {
        SystemConfigChangeRequestMapper changeRequests =
                org.mockito.Mockito.mock(SystemConfigChangeRequestMapper.class);
        service.setChangeRequestRepository(changeRequests);
        when(changeRequests.findPendingByKeyAction(
                SystemConfigService.INVENTORY_LOSS_SINGLE_THRESHOLD_CENTS, "UPSERT"))
                .thenReturn(Optional.of(breakGlassRequest(
                        java.time.Instant.now().minus(java.time.Duration.ofHours(73)))));
        when(changeRequests.insert(any(SystemConfigChangeRequest.class))).thenAnswer(inv -> {
            inv.<SystemConfigChangeRequest>getArgument(0).setRequestId(99L);
            return 1;
        });

        long id = service.createChangeRequest(
                SystemConfigService.INVENTORY_LOSS_SINGLE_THRESHOLD_CENTS, "UPSERT",
                "50000", "70000", "d", "r", 9L);

        assertEquals(99L, id);
        verify(changeRequests).expireBreakGlassPending(eq(5L), any(java.time.Instant.class));
        verify(changeRequests, never()).expirePending(anyLong(), any(java.time.Instant.class));
    }

    @Test
    void previewChange_dangerousKey_returnsImpactWithoutSaving_c1() {
        var preview = service.previewChange(SystemConfigService.RECHARGE_BONUS_PERCENT, "10");
        assertEquals(Boolean.TRUE, preview.get("dangerous"));
        assertTrue(String.valueOf(preview.get("impact")).contains("充值赠送"));
        verify(repository, never()).save(any());
        assertThrows(ResponseStatusException.class,
                () -> service.previewChange(SystemConfigService.RECHARGE_BONUS_PERCENT, "1000"));
    }
}
