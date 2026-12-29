package com.aicabinet.trade.service;

import com.aicabinet.trade.config.AlipayProperties;
import com.aicabinet.trade.config.PayScoreProperties;
import com.aicabinet.trade.config.SecurityProperties;
import com.aicabinet.trade.config.WeChatPayProperties;
import com.aicabinet.trade.domain.Merchant;
import com.aicabinet.trade.domain.MerchantPaymentOnboarding;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.mapper.MerchantPaymentOnboardingMapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 进件列表：服务端分页真实 total、数据范围下推、筛选值校验、仅登记不回显假同步时间。 */
@ExtendWith(MockitoExtension.class)
class MerchantOnboardingListTest {

    @Mock private MerchantPaymentOnboardingMapper onboardingMapper;
    @Mock private MerchantMapper merchantMapper;
    @Mock private PermissionService permissionService;
    @Mock private MerchantScopeService merchantScopeService;
    @Mock private AdminAuditService auditService;
    @Mock private DistributedLockService distributedLockService;
    @Mock private ApprovalWorkflowService approvalWorkflowService;

    private MerchantOnboardingService service;

    @BeforeEach
    void setUp() {
        service = new MerchantOnboardingService(onboardingMapper, merchantMapper, permissionService,
                merchantScopeService, auditService, new SecurityProperties(true),
                new WeChatPayProperties(false, "", "", "", "", "", "", "", true),
                new AlipayProperties(false, "", "", "", "", "", "", "", "", "", "", "", ""),
                new PayScoreProperties(false, false, 550, false, "", "", "", ""),
                distributedLockService, approvalWorkflowService);
    }

    @Test
    void listPage_scopedTotalAndNoFakeSyncTime() {
        MerchantPaymentOnboarding row = new MerchantPaymentOnboarding();
        row.setOnboardingId(7L);
        row.setMerchantId("M-1");
        row.setChannel("WECHAT");
        row.setStatus("ACTIVE");
        row.setExternalMchId("EXT-1");
        row.setLastSyncedAt(java.time.Instant.now());
        Page<MerchantPaymentOnboarding> page = new Page<>(1, 20);
        page.setRecords(List.of(row));
        page.setTotal(501);
        when(merchantScopeService.allowedMerchantIds(1L)).thenReturn(Set.of("M-1"));
        when(onboardingMapper.searchPage(null, "WECHAT", "SUBMITTED", Set.of("M-1"), null, null, null, 0, 20))
                .thenReturn(page);
        Merchant merchant = new Merchant();
        merchant.setMerchantId("M-1");
        merchant.setMerchantName("测试商户");
        when(merchantMapper.findById("M-1")).thenReturn(Optional.of(merchant));

        Map<String, Object> result = service.listPage(1L, null, "wechat", "submitted", null, 0, 20);

        assertEquals(501L, result.get("total"));
        List<?> items = (List<?>) result.get("items");
        assertEquals(1, items.size());
        var dto = (com.aicabinet.common.dto.MerchantPaymentOnboardingDto) items.get(0);
        assertEquals(null, dto.lastSyncedAt());
        verify(onboardingMapper).searchPage(null, "WECHAT", "SUBMITTED", Set.of("M-1"), null, null, null, 0, 20);
    }

    @Test
    void listPage_invalidChannel_rejected() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.listPage(1L, null, "UNIONPAY", null, null, 0, 20));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
    }

    @Test
    void listPage_oversize_rejected() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.listPage(1L, null, null, null, null, 0, 201));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
    }
}
