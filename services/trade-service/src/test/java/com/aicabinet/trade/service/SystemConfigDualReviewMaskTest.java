package com.aicabinet.trade.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.aicabinet.trade.domain.SystemConfigChangeRequest;
import com.aicabinet.trade.mapper.SystemConfigChangeRequestMapper;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

/** V620 路B：危险键判定、oncall 手机号脱敏、申请人不能自批、批准才生效。 */
class SystemConfigDualReviewMaskTest {

    @Test
    void mask_oncallRosterPhones() {
        String roster = "[{\"name\":\"张三\",\"phone\":\"13812345678\"}]";
        String masked = SystemConfigService.maskValue(
                SystemConfigService.OPS_ALERT_ONCALL_ROSTER, roster);
        assertTrue(masked.contains("138****5678"));
        assertFalse(masked.contains("13812345678"));
        // 非手机号键不误伤；密钥类仍整值掩码
        assertEquals("13812345678", SystemConfigService.maskValue("ops.brand.title", "13812345678"));
        assertEquals(SystemConfigService.MASKED_VALUE,
                SystemConfigService.maskValue("ops.alert.feishu_webhook", "https://x"));
    }

    @Test
    void dangerousKey_includesDualReviewSwitchItself() {
        assertTrue(SystemConfigService.isDangerousKey(
                SystemConfigService.OPS_CONFIG_DUAL_REVIEW_ENABLED));
        assertTrue(SystemConfigService.isDangerousKey(
                SystemConfigService.PLATFORM_COMMISSION_RATE_BPS));
        assertFalse(SystemConfigService.isDangerousKey("ops.brand.title"));
    }

    private SystemConfigChangeRequest pending(long requester) {
        SystemConfigChangeRequest req = new SystemConfigChangeRequest();
        req.setRequestId(1L);
        req.setConfigKey(SystemConfigService.PLATFORM_COMMISSION_RATE_BPS);
        req.setAction("UPSERT");
        req.setOldValue("1000");
        req.setNewValue("1200");
        req.setRequesterId(requester);
        req.setStatus("PENDING");
        req.setCreatedAt(Instant.now());
        return req;
    }

    @Test
    void approve_selfReviewForbiddenAndNotApplied() {
        var repo = mock(SystemConfigChangeRequestMapper.class);
        var config = mock(SystemConfigService.class);
        var service = new SystemConfigChangeReviewService(
                repo, config, mock(PermissionService.class), mock(AdminAuditService.class));
        when(repo.findById(1L)).thenReturn(Optional.of(pending(7L)));
        assertThrows(ResponseStatusException.class, () -> service.approve(7L, 1L, null));
        verify(config, never()).applyApprovedChange(any(), any(), any(), any(), any());
    }

    @Test
    void approve_otherAdminApplies() {
        var repo = mock(SystemConfigChangeRequestMapper.class);
        var config = mock(SystemConfigService.class);
        var service = new SystemConfigChangeReviewService(
                repo, config, mock(PermissionService.class), mock(AdminAuditService.class));
        when(repo.findById(1L)).thenReturn(Optional.of(pending(7L)));
        when(repo.casReview(eq(1L), eq("APPROVED"), eq(9L), any(), any())).thenReturn(1);
        var view = service.approve(9L, 1L, "ok");
        assertEquals("APPROVED", view.status());
        // 验旧值版：申请时 oldValue=1000 必须传到锁内比对，陈旧批准不得覆盖
        verify(config).applyApprovedChange(
                SystemConfigService.PLATFORM_COMMISSION_RATE_BPS, "1200", null, 9L, "1000");
    }
}
