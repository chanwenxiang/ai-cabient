package com.aicabinet.trade.support;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aicabinet.common.util.DisputeConsumerCopy;
import org.junit.jupiter.api.Test;

class DisputeConsumerCopyTest {

    @Test
    void statusLabel_open() {
        assertEquals("审核中 · 暂未扣款", DisputeConsumerCopy.statusLabel("OPEN", 100, 0));
    }

    @Test
    void statusLabel_resolvedWithBillAndRefund() {
        assertEquals("已结案 · 扣款 ¥12.30 / 退款 ¥1.00",
                DisputeConsumerCopy.statusLabel("RESOLVED", 1230, 100));
    }

    @Test
    void reviewCopy_resolved() {
        var copy = DisputeConsumerCopy.reviewCopy("RESOLVED", "anything", 500, 0);
        assertEquals("success", copy.tone());
        assertEquals("人工审核已完成", copy.title());
        assertTrue(copy.detail().contains("¥5.00"));
    }

    @Test
    void reviewCopy_consumerDetailStripsVendorTail() {
        String reason = "识别超时（映射未按柜机当前模型人工复核，暂停结算），已转人工审核，本次暂未扣款"
                + "｜设备原文：classesVersion=null verifiedVersion=null";
        var copy = DisputeConsumerCopy.reviewCopy("OPEN", reason, 0, 0);
        assertEquals("账单审核中", copy.title());
        assertTrue(copy.detail().contains("识别超时"), copy.detail());
        assertTrue(!copy.detail().contains("设备原文"), copy.detail());
        assertTrue(!copy.detail().contains("classesVersion"), copy.detail());
        assertTrue(!copy.detail().contains("verifiedVersion"), copy.detail());
    }

    @Test
    void amountDiffNote_withMemberAndCoupon() {
        String note = DisputeConsumerCopy.amountDiffNote(1000, 700, 200, 100);
        assertEquals("识别参考 ¥10.00，实扣 ¥7.00（会员优惠 ¥2.00 + 优惠券 ¥1.00）", note);
    }

    @Test
    void amountDiffNote_noneWhenEqual() {
        assertEquals("", DisputeConsumerCopy.amountDiffNote(100, 100, 0, 0));
    }

    @Test
    void withdrawnNoChargeCopy_neverClaimsDeduction() {
        var copy = DisputeConsumerCopy.withdrawnNoChargeCopy();
        assertEquals("success", copy.tone());
        assertEquals("已撤回争议", copy.title());
        assertTrue(copy.detail().contains("未产生扣款"), copy.detail());
        assertTrue(!copy.detail().contains("扣款 ¥"), copy.detail());
        assertEquals("已结案 · 未扣款", DisputeConsumerCopy.statusLabel("RESOLVED", 0, 0));
    }
}
