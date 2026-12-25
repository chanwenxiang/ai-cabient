package com.aicabinet.trade.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/** 第二轮审查 #10：赔付标准试算（配置缺失时回落 V606 种子默认值）。 */
@ExtendWith(MockitoExtension.class)
class CompensationPolicyServiceTest {

    @Mock private SystemConfigService systemConfigService;

    private CompensationPolicyService service;

    @BeforeEach
    void setUp() {
        service = new CompensationPolicyService(systemConfigService);
        // 配置行缺失：getInt/getBoolean 回落调用方默认值
        when(systemConfigService.getInt(anyString(), anyInt()))
                .thenAnswer(inv -> inv.getArgument(1));
        when(systemConfigService.getBoolean(anyString(), org.mockito.ArgumentMatchers.anyBoolean()))
                .thenAnswer(inv -> inv.getArgument(1));
    }

    @Test
    void mischarge_fullRefundPlusCoupon() {
        var quote = service.quoteMischarge(1500);
        assertEquals(1500, quote.refundCents());
        assertEquals(500, quote.compensationCents());
        assertEquals(2000, quote.totalCents());
        assertEquals(CompensationPolicyService.ApprovalTier.AUTO, quote.approvalTier());
    }

    @Test
    void expiredItem_refundPlusTriple_capped() {
        var small = service.quoteExpiredItem(1000);
        assertEquals(1000, small.refundCents());
        assertEquals(3000, small.compensationCents());

        var capped = service.quoteExpiredItem(1_000_000);
        assertEquals(100_000, capped.compensationCents());
        // 两级分级：超出自批上限统一 SUPERVISOR，不再有 MANAGER 级
        assertEquals(CompensationPolicyService.ApprovalTier.SUPERVISOR, capped.approvalTier());
    }

    @Test
    void disputeOverdue_couponOnly() {
        var quote = service.quoteDisputeOverdue();
        assertEquals(0, quote.refundCents());
        assertEquals(500, quote.compensationCents());
        assertEquals(CompensationPolicyService.ApprovalTier.AUTO, quote.approvalTier());
    }

    @Test
    void approvalTier_boundaries() {
        // 自批上限 ¥100 与客服动钱单笔额度对齐；超出统一主管/经理批（两级）
        assertEquals(CompensationPolicyService.ApprovalTier.AUTO, service.approvalTier(10_000));
        assertEquals(CompensationPolicyService.ApprovalTier.SUPERVISOR, service.approvalTier(10_001));
        assertEquals(CompensationPolicyService.ApprovalTier.SUPERVISOR, service.approvalTier(20_000));
        assertEquals(CompensationPolicyService.ApprovalTier.SUPERVISOR, service.approvalTier(1_000_000));
    }
}
