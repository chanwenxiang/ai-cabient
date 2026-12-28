package com.aicabinet.trade.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

/** 异常标题写入归一化：DEAD 等英文枚举不得裸露进异常中心标题。 */
class OpsExceptionTitleTest {

    @Test
    void deadTokenBecomesChinese() {
        assertEquals("通知发送失败 死信（重试超限）",
                OpsExceptionService.normalizeTitle("通知发送失败 DEAD"));
        assertEquals("通知重试达上限未送达",
                OpsExceptionService.normalizeTitle("NOTIFICATION_DEAD"));
        assertEquals("设备事件投递死信 待处置",
                OpsExceptionService.normalizeTitle("DEVICE_EVENT_OUTBOX_DEAD 待处置"));
        assertEquals("死信 积压", OpsExceptionService.normalizeTitle("OUTBOX_DEAD 积压"));
    }

    @Test
    void siblingStatusTokensBecomeChinese() {
        assertEquals("结算 失败 待重试", OpsExceptionService.normalizeTitle("结算 FAILED 待重试"));
        assertEquals("通知 待处理", OpsExceptionService.normalizeTitle("通知 PENDING"));
        assertEquals("通知 已投递", OpsExceptionService.normalizeTitle("通知 SENT"));
    }

    /** OPEN/CLOSED/OFFLINE/ONLINE 是通用词/专名短语，不得改写正常标题。 */
    @Test
    void genericEnglishWordsUnchanged() {
        assertEquals("OPEN API 超时", OpsExceptionService.normalizeTitle("OPEN API 超时"));
        assertEquals("CLOSED beta 渠道异常", OpsExceptionService.normalizeTitle("CLOSED beta 渠道异常"));
        assertEquals("OFFLINE 模式同步失败", OpsExceptionService.normalizeTitle("OFFLINE 模式同步失败"));
        assertEquals("ONLINE 支付通道异常", OpsExceptionService.normalizeTitle("ONLINE 支付通道异常"));
    }

    @Test
    void chineseTitleAndAbbreviationsUnchanged() {
        assertEquals("设备事件投递失败（重试达上限）",
                OpsExceptionService.normalizeTitle("设备事件投递失败（重试达上限）"));
        assertEquals("SKU 识别 SLA 超时", OpsExceptionService.normalizeTitle("SKU 识别 SLA 超时"));
        assertEquals(OpsExceptionService.OFFLINE_AUTO_LOCK_TITLE,
                OpsExceptionService.normalizeTitle(OpsExceptionService.OFFLINE_AUTO_LOCK_TITLE));
    }

    @Test
    void blankTitlePassesThrough() {
        assertNull(OpsExceptionService.normalizeTitle(null));
        assertEquals("  ", OpsExceptionService.normalizeTitle("  "));
    }
}
