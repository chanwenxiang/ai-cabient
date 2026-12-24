package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.PromotionActivity;
import com.aicabinet.trade.mapper.PromotionPlacementMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;

/**
 * 第五轮路A 活动上线门禁：SKU 定价活动两限至少一限必填；
 * ALL 范围两限必填或折扣幅度在上限内（默认五折）。
 */
@ExtendWith(MockitoExtension.class)
class PromotionLaunchGateTest {

    @Mock private PromotionPlacementMapper placementMapper;

    private PromotionActivityValidator validator;

    @BeforeEach
    void setUp() {
        validator = new PromotionActivityValidator(new ObjectMapper(), placementMapper);
        lenient().when(placementMapper.countByActivityIdAndPosition(any(), eq("BANNER")))
                .thenReturn(1L);
    }

    private PromotionActivity activity(String type, String scope, int userLimit,
                                       String ruleConfig) {
        PromotionActivity a = new PromotionActivity();
        a.setActivityId(1L);
        a.setActivityName("测试活动");
        a.setActivityType(type);
        a.setDeviceScope(scope);
        a.setUserLimit(userLimit);
        a.setStartTime(Instant.now().minus(1, ChronoUnit.HOURS));
        a.setEndTime(Instant.now().plus(1, ChronoUnit.DAYS));
        a.setRuleConfig(ruleConfig);
        a.setReduceCents(100);
        a.setDiscountBps(3000);
        a.setFixedPriceCents(100);
        return a;
    }

    @Test
    void skuActivity_noLimits_rejectedAtLaunch() {
        PromotionActivity a = activity("SKU_REDUCE", "SPECIFIC", 0,
                "{\"skuIds\":[\"S1\"],\"deviceIds\":[\"D1\"]}");
        assertThrows(ResponseStatusException.class, () -> validator.validateForLaunch(a));
    }

    @Test
    void skuActivity_userLimitOnly_specificScope_ok() {
        PromotionActivity a = activity("SKU_REDUCE", "SPECIFIC", 1,
                "{\"skuIds\":[\"S1\"],\"deviceIds\":[\"D1\"]}");
        validator.validateForLaunch(a);
    }

    @Test
    void skuActivity_totalLimitOnly_specificScope_ok() {
        PromotionActivity a = activity("SKU_REDUCE", "SPECIFIC", 0,
                "{\"skuIds\":[\"S1\"],\"deviceIds\":[\"D1\"],\"totalOrderLimit\":100}");
        validator.validateForLaunch(a);
    }

    @Test
    void allScope_reduce_oneLimitOnly_rejected() {
        // 立减无基价不可判折扣幅度，ALL 必须两限必填
        PromotionActivity a = activity("SKU_REDUCE", "ALL", 1, "{\"skuIds\":[\"S1\"]}");
        assertThrows(ResponseStatusException.class, () -> validator.validateForLaunch(a));
    }

    @Test
    void allScope_reduce_bothLimits_ok() {
        PromotionActivity a = activity("SKU_REDUCE", "ALL", 1,
                "{\"skuIds\":[\"S1\"],\"totalOrderLimit\":100}");
        validator.validateForLaunch(a);
    }

    @Test
    void allScope_discountWithinCap_oneLimit_ok() {
        PromotionActivity a = activity("SKU_DISCOUNT", "ALL", 1, "{\"skuIds\":[\"S1\"]}");
        a.setDiscountBps(5000);
        validator.validateForLaunch(a);
    }

    @Test
    void allScope_discountOverCap_oneLimit_rejected() {
        PromotionActivity a = activity("SKU_DISCOUNT", "ALL", 1, "{\"skuIds\":[\"S1\"]}");
        a.setDiscountBps(9000);
        assertThrows(ResponseStatusException.class, () -> validator.validateForLaunch(a));
    }

    @Test
    void draftSave_noLimits_stillAllowed() {
        // 门禁只拦上线，草稿保存可暂缺限购
        PromotionActivity a = activity("SKU_REDUCE", "ALL", 0, "{\"skuIds\":[\"S1\"]}");
        validator.validateForSave(a);
    }

    @Test
    void negativeLimits_rejectedAtSave() {
        PromotionActivity a = activity("SKU_REDUCE", "SPECIFIC", -1,
                "{\"skuIds\":[\"S1\"],\"deviceIds\":[\"D1\"]}");
        assertThrows(ResponseStatusException.class, () -> validator.validateForSave(a));
        PromotionActivity b = activity("SKU_REDUCE", "SPECIFIC", 0,
                "{\"skuIds\":[\"S1\"],\"deviceIds\":[\"D1\"],\"totalOrderLimit\":-5}");
        assertThrows(ResponseStatusException.class, () -> validator.validateForSave(b));
    }

    @Test
    void nonSkuActivity_noLimitGate() {
        PromotionActivity a = activity("FULL_REDUCE", "ALL", 0, "{}");
        validator.validateForLaunch(a);
    }
}
