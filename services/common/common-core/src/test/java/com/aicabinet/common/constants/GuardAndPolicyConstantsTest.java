package com.aicabinet.common.constants;

import com.aicabinet.common.api.ApiVersions;
import org.junit.jupiter.api.Test;

import java.util.OptionalInt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GuardAndPolicyConstantsTest {

    @Test
    void sessionTimeouts_exactBoundaryGuardsPreventWatchdogRace() {
        // 恰等于地板允许；低 1ms 拒绝（先触发 watchdog 判死会误杀真开门会话）
        SessionTimeouts.requireWatchdogFloor(70_000L);
        SessionTimeouts.requireWatchdogFloor(120_000L);
        assertThrows(IllegalStateException.class, () -> SessionTimeouts.requireWatchdogFloor(69_999L));
        assertThrows(IllegalStateException.class, () -> SessionTimeouts.requireWatchdogFloor(0L));

        // trade openingSeconds=69 → 69s 早于 70s 地板（有 1s 余量）；70 → 70s 撞地板必须拒绝
        SessionTimeouts.requireTradeBelowWatchdog(69L);
        SessionTimeouts.requireTradeBelowWatchdog(60L);
        assertThrows(IllegalStateException.class, () -> SessionTimeouts.requireTradeBelowWatchdog(70L));
        assertThrows(IllegalStateException.class, () -> SessionTimeouts.requireTradeBelowWatchdog(71L));
    }

    @Test
    void payChannels_defaultWechatButEntryChannelStrict() {
        assertEquals("WECHAT", PayChannels.normalize(null));
        assertEquals("WECHAT", PayChannels.normalize("  "));
        assertEquals("ALIPAY", PayChannels.normalize(" alipay "));
        assertEquals("BALANCE", PayChannels.normalize("balance"));

        assertEquals("WECHAT", PayChannels.normalizeEntryChannel("wechat"));
        assertEquals("ALIPAY", PayChannels.normalizeEntryChannel(" ALIPAY "));
        assertEquals(null, PayChannels.normalizeEntryChannel("BALANCE"), "余额渠道不属于微信/支付宝入口渠道");
        assertEquals(null, PayChannels.normalizeEntryChannel(null));
        assertEquals(null, PayChannels.normalizeEntryChannel(" "));
    }

    @Test
    void couponScopeType_nullMeansAllAndInvalidRejected() {
        assertEquals(CouponScopeType.ALL, CouponScopeType.normalize(null));
        assertEquals(CouponScopeType.ALL, CouponScopeType.normalize("  "));
        assertEquals("LINE_MANAGER", CouponScopeType.normalize(" line_manager "));
        assertThrows(IllegalArgumentException.class, () -> CouponScopeType.normalize("STORE"));
        assertTrue(CouponScopeType.isValid(null));
        assertTrue(CouponScopeType.isValid("merchant"));
        assertFalse(CouponScopeType.isValid("STORE"));
    }

    @Test
    void stocktakeDiffReason_directionMatchingProtectsLossStats() {
        assertTrue(StocktakeDiffReason.isLossCategory(StocktakeDiffReason.NORMAL_SHRINKAGE));
        assertTrue(StocktakeDiffReason.isLossCategory(StocktakeDiffReason.SUSPECTED_THEFT));
        assertFalse(StocktakeDiffReason.isLossCategory(StocktakeDiffReason.MISENTRY_GAIN));
        assertFalse(StocktakeDiffReason.isLossCategory(null));

        // 未填原因永远合法；有差异才能填分类；OTHER 双向合法；盘盈原因绝不能填到盘亏行
        assertTrue(StocktakeDiffReason.matchesDirection(-3, null));
        assertTrue(StocktakeDiffReason.matchesDirection(-3, " "));
        assertFalse(StocktakeDiffReason.matchesDirection(0, StocktakeDiffReason.NORMAL_SHRINKAGE));
        assertFalse(StocktakeDiffReason.matchesDirection(0, StocktakeDiffReason.OTHER));
        assertTrue(StocktakeDiffReason.matchesDirection(-2, StocktakeDiffReason.OTHER));
        assertTrue(StocktakeDiffReason.matchesDirection(2, StocktakeDiffReason.OTHER));
        assertTrue(StocktakeDiffReason.matchesDirection(-2, StocktakeDiffReason.MISENTRY));
        assertFalse(StocktakeDiffReason.matchesDirection(-2, StocktakeDiffReason.MISENTRY_GAIN));
        assertFalse(StocktakeDiffReason.matchesDirection(2, StocktakeDiffReason.SUSPECTED_THEFT));
        assertTrue(StocktakeDiffReason.matchesDirection(2, StocktakeDiffReason.MISENTRY_GAIN));
    }

    @Test
    void writeOffReasonCategory_negationWinsAndUnknownStaysNullNotOther() {
        assertEquals(WriteOffReasonCategory.EXPIRED, WriteOffReasonCategory.infer("EXPIRED"));
        assertEquals(WriteOffReasonCategory.EXPIRED, WriteOffReasonCategory.infer("商品已过期三天"));
        assertEquals(WriteOffReasonCategory.DAMAGED, WriteOffReasonCategory.infer("外包装破损严重"));
        assertEquals(WriteOffReasonCategory.LOST, WriteOffReasonCategory.infer("THEFT"), "现有白名单值 THEFT 必须归为丢失");
        assertEquals(WriteOffReasonCategory.LOST, WriteOffReasonCategory.infer("途中遗失"));
        assertEquals(WriteOffReasonCategory.SHORT_SUPPLIED, WriteOffReasonCategory.infer("少发"));
        assertEquals(WriteOffReasonCategory.SHORT_SUPPLIED, WriteOffReasonCategory.infer("SHORT_SUPPLIED"));
        assertEquals(WriteOffReasonCategory.SAMPLING, WriteOffReasonCategory.infer("试吃"));
        // 包含匹配与精确匹配对齐（2026-12-23 修：原漏写这 4 个词，导致「少发2件」返回 null）
        assertEquals(WriteOffReasonCategory.SHORT_SUPPLIED, WriteOffReasonCategory.infer("供应商少发2件"));
        assertEquals(WriteOffReasonCategory.SHORT_SUPPLIED, WriteOffReasonCategory.infer("错发给了别的柜"));
        assertEquals(WriteOffReasonCategory.SAMPLING, WriteOffReasonCategory.infer("门店样品试吃"));

        // 否定词必须先于包含匹配
        assertEquals(null, WriteOffReasonCategory.infer("不过期"));
        assertEquals(null, WriteOffReasonCategory.infer("商品未损坏"));
        assertEquals(null, WriteOffReasonCategory.infer("NOT_EXPIRED"));
        assertEquals(null, WriteOffReasonCategory.infer("expired_not"));

        // 不确定绝不瞎猜成 OTHER；OTHER 只能人明确选
        assertEquals(null, WriteOffReasonCategory.infer("其它杂项说不清楚"));
        assertEquals(null, WriteOffReasonCategory.infer("   "));
        assertEquals(null, WriteOffReasonCategory.infer(null));
    }

    @Test
    void mqttTopics_formatAndDeviceSubscriptionMatchesCommandTopic() {
        assertEquals("cabinet/CAB-1/cmd", com.aicabinet.common.mqtt.MqttTopics.command("CAB-1"));
        assertEquals("cabinet/CAB-1/evt", com.aicabinet.common.mqtt.MqttTopics.event("CAB-1"));
        assertEquals(com.aicabinet.common.mqtt.MqttTopics.command("CAB-1"),
                com.aicabinet.common.mqtt.MqttTopics.deviceSubscribe("CAB-1"));
    }

    @Test
    void apiVersions_parsesOnlyExactPublicVersionSegment() {
        assertEquals(OptionalInt.of(2), ApiVersions.parsePublicApiMajor("/api/v2/orders"));
        assertEquals(OptionalInt.of(2), ApiVersions.parsePublicApiMajor("/api/v2?x=1"));
        assertEquals(OptionalInt.of(2), ApiVersions.parsePublicApiMajor("/api/v2"));
        assertEquals(OptionalInt.of(3), ApiVersions.parsePublicApiMajor("/api/v3/refunds"));
        assertTrue(ApiVersions.parsePublicApiMajor("/internal/v1/ping").isEmpty());
        assertTrue(ApiVersions.parsePublicApiMajor("/api/v2foo/x").isEmpty());
        assertTrue(ApiVersions.parsePublicApiMajor("/api/vabc/x").isEmpty());
        assertTrue(ApiVersions.parsePublicApiMajor(null).isEmpty());
        assertTrue(ApiVersions.isSupported(2));
        assertFalse(ApiVersions.isSupported(1));
        assertFalse(ApiVersions.isSupported(3));
        assertTrue(ApiVersions.unsupportedMessage(1).contains("v1"));
    }
}
