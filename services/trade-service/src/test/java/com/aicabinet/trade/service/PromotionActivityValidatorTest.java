package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.PromotionActivity;
import com.aicabinet.trade.mapper.PromotionPlacementMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PromotionActivityValidatorTest {

    @Mock private PromotionPlacementMapper placementRepository;
    @Mock private MarketingLineScopeService lineScopeService;
    private PromotionActivityValidator validator;

    @BeforeEach
    void setUp() {
        validator = new PromotionActivityValidator(new ObjectMapper(), placementRepository, lineScopeService);
    }

    private PromotionActivity activity(String type) {
        PromotionActivity a = new PromotionActivity();
        a.setActivityId(1L);
        a.setActivityType(type);
        a.setActivityName("测试活动");
        a.setDeviceScope("ALL");
        a.setStartTime(Instant.now());
        a.setEndTime(Instant.now().plus(1, ChronoUnit.DAYS));
        return a;
    }

    @Test
    void skuReduce_withoutWindow_rejected() {
        PromotionActivity a = activity("SKU_REDUCE");
        a.setStartTime(null);
        a.setReduceCents(100);
        a.setRuleConfig("{\"skuIds\":[\"SKU-1\"]}");
        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> validator.validateForSave(a));
        assertEquals(400, e.getStatusCode().value());
    }

    @Test
    void skuReduce_withoutSku_rejected() {
        PromotionActivity a = activity("SKU_REDUCE");
        a.setReduceCents(100);
        a.setRuleConfig("{}");
        assertThrows(ResponseStatusException.class, () -> validator.validateForSave(a));
    }

    @Test
    void skuReduce_valid_passes() {
        PromotionActivity a = activity("SKU_REDUCE");
        a.setReduceCents(100);
        a.setRuleConfig("{\"skuIds\":[\"SKU-1\"],\"totalOrderLimit\":100}");
        assertDoesNotThrow(() -> validator.validateForSave(a));
    }

    @Test
    void skuDiscount_zeroBps_rejected() {
        PromotionActivity a = activity("SKU_DISCOUNT");
        a.setDiscountBps(0);
        a.setRuleConfig("{\"skuIds\":[\"SKU-1\"]}");
        assertThrows(ResponseStatusException.class, () -> validator.validateForSave(a));
    }

    @Test
    void skuFixedPrice_zero_rejected_noFreeOrder() {
        PromotionActivity a = activity("SKU_FIXED_PRICE");
        a.setFixedPriceCents(0);
        a.setRuleConfig("{\"skuIds\":[\"SKU-1\"]}");
        assertThrows(ResponseStatusException.class, () -> validator.validateForSave(a));
    }

    @Test
    void merchantScope_requiresMerchantIds() {
        PromotionActivity a = activity("SKU_REDUCE");
        a.setReduceCents(100);
        a.setDeviceScope("MERCHANT");
        a.setRuleConfig("{\"skuIds\":[\"SKU-1\"]}");
        assertThrows(ResponseStatusException.class, () -> validator.validateForSave(a));

        a.setRuleConfig("{\"skuIds\":[\"SKU-1\"],\"merchantIds\":[\"M-1\"]}");
        assertDoesNotThrow(() -> validator.validateForSave(a));
    }

    @Test
    void merchantScope_notAllowedForLegacyCouponType() {
        PromotionActivity a = activity("FULL_REDUCE");
        a.setDeviceScope("MERCHANT");
        a.setRuleConfig("{\"merchantIds\":[\"M-1\"]}");
        assertThrows(ResponseStatusException.class, () -> validator.validateForSave(a));
    }

    @Test
    void lineManagerScope_normalizesIdsAndPersistsInRuleConfig() throws Exception {
        PromotionActivity a = activity("SKU_REDUCE");
        a.setReduceCents(100);
        a.setDeviceScope("LINE_MANAGER");
        a.setRuleConfig("{\"skuIds\":[\"SKU-1\"],\"lineManagerIds\":[\"11\",\"11\",12]}");
        when(lineScopeService.validateAndNormalize(java.util.List.of(11L, 11L, 12L)))
                .thenReturn(java.util.List.of(11L, 12L));

        validator.validateForSave(a);

        var root = new ObjectMapper().readTree(a.getRuleConfig());
        assertEquals("[11,12]", root.get("lineManagerIds").toString());
        assertEquals("SKU-1", root.get("skuIds").get(0).asText());
    }

    @Test
    void lineManagerScope_requiresAtLeastOneManager() {
        PromotionActivity a = activity("SKU_REDUCE");
        a.setReduceCents(100);
        a.setDeviceScope("LINE_MANAGER");
        a.setRuleConfig("{\"skuIds\":[\"SKU-1\"],\"lineManagerIds\":[]}");
        assertThrows(ResponseStatusException.class, () -> validator.validateForSave(a));
    }

    @Test
    void lineManagerScope_rejectsNonNumericIds() {
        PromotionActivity a = activity("SKU_REDUCE");
        a.setReduceCents(100);
        a.setDeviceScope("LINE_MANAGER");
        a.setRuleConfig("{\"skuIds\":[\"SKU-1\"],\"lineManagerIds\":[\"abc\"]}");
        assertThrows(ResponseStatusException.class, () -> validator.validateForSave(a));
    }

    @Test
    void lineManagerScope_notAllowedForLegacyCouponType() {
        PromotionActivity a = activity("FULL_REDUCE");
        a.setDeviceScope("LINE_MANAGER");
        a.setRuleConfig("{\"lineManagerIds\":[11]}");
        assertThrows(ResponseStatusException.class, () -> validator.validateForSave(a));
    }

    @Test
    void switchingAwayFromLineManagerScope_removesStaleIds() throws Exception {
        PromotionActivity a = activity("SKU_REDUCE");
        a.setReduceCents(100);
        a.setDeviceScope("ALL");
        a.setRuleConfig("{\"skuIds\":[\"SKU-1\"],\"lineManagerIds\":[11]}");

        validator.validateForSave(a);

        var root = new ObjectMapper().readTree(a.getRuleConfig());
        assertFalse(root.has("lineManagerIds"));
    }

    @Test
    void legacyType_doesNotRequireWindow() {
        PromotionActivity a = activity("FULL_REDUCE");
        a.setStartTime(null);
        a.setEndTime(null);
        assertDoesNotThrow(() -> validator.validateForSave(a));
    }

    @Test
    void launch_skuActivity_withoutBanner_rejected() {
        PromotionActivity a = activity("SKU_REDUCE");
        // 第五轮路A：先满足 ALL 范围双限门禁，才能走到轮播横幅 409 判据
        a.setUserLimit(1);
        a.setReduceCents(100);
        a.setRuleConfig("{\"skuIds\":[\"SKU-1\"],\"totalOrderLimit\":10}");
        when(placementRepository.countByActivityIdAndPosition(1L, "BANNER")).thenReturn(0L);
        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> validator.validateForLaunch(a));
        assertEquals(409, e.getStatusCode().value());
    }

    @Test
    void launch_skuActivity_withBanner_passes() {
        PromotionActivity a = activity("SKU_REDUCE");
        a.setUserLimit(1);
        a.setReduceCents(100);
        a.setRuleConfig("{\"skuIds\":[\"SKU-1\"],\"totalOrderLimit\":10}");
        when(placementRepository.countByActivityIdAndPosition(1L, "BANNER")).thenReturn(1L);
        assertDoesNotThrow(() -> validator.validateForLaunch(a));
    }

    // ── MA-085：类型闭集（权威源 = 字典 promotion_type，种子见 V180）──────────────────
    @Test
    void knownDictionaryTypes_stillPassValidation() {
        // 库里实测在用的四个非/半 SKU 类型不能被自己的白名单拦死
        for (String type : new String[] { "DISCOUNT", "NEW_USER", "POINTS", "FULL_REDUCE" }) {
            final String t = type;
            org.junit.jupiter.api.Assertions.assertDoesNotThrow(
                    () -> validator.validateForSave(activity(t)), t);
        }
    }

    @Test
    void couponTypeUsedAsActivityType_rejectedBecauseItWouldLaunchButNeverPrice() {
        // AMOUNT_OFF 是券类型（CouponService:355），不是活动类型：
        // 原来它落库后既不走 SKU 定价也不被任何 switch 命中，却能 launch 成 ACTIVE ⇒ 活动在线但不生效
        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> validator.validateForSave(activity("AMOUNT_OFF")));
        assertEquals(400, e.getStatusCode().value());
        org.junit.jupiter.api.Assertions.assertTrue(e.getReason().contains("promotion_type"), e.getReason());
    }

    @Test
    void blankActivityType_rejected() {
        assertThrows(ResponseStatusException.class, () -> validator.validateForSave(activity(null)));
        assertThrows(ResponseStatusException.class, () -> validator.validateForSave(activity("   ")));
    }

    @Test
    void managerIds_handlesNullRuleConfigAndSnowflakeStringIds() {
        PromotionActivity a = activity("SKU_REDUCE");
        a.setRuleConfig(null);
        org.junit.jupiter.api.Assertions.assertTrue(validator.managerIds(a).isEmpty());

        a.setRuleConfig("{\"lineManagerIds\":[\"1796633000000000001\"]}");
        assertEquals(java.util.List.of(1796633000000000001L), validator.managerIds(a));
    }
}
