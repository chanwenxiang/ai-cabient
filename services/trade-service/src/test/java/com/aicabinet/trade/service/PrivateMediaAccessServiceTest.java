package com.aicabinet.trade.service;

import com.aicabinet.trade.auth.AccessDeniedAudit;
import com.aicabinet.trade.domain.FileAttachment;
import com.aicabinet.trade.domain.Merchant;
import com.aicabinet.trade.mapper.MerchantMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 安全修复路1：营业执照/头像归属校验——无权 404 防枚举，执照访问落审计。
 */
@ExtendWith(MockitoExtension.class)
class PrivateMediaAccessServiceTest {

    @Mock private FileAttachmentService fileAttachmentService;
    @Mock private MerchantMapper merchantMapper;
    @Mock private MerchantScopeService merchantScopeService;
    @Mock private PermissionService permissionService;
    @Mock private AdminAuditService auditService;
    @Mock private AccessDeniedAudit accessDeniedAudit;

    private PrivateMediaAccessService service;

    @BeforeEach
    void setUp() {
        service = new PrivateMediaAccessService(fileAttachmentService, merchantMapper,
                merchantScopeService, permissionService, auditService, accessDeniedAudit);
    }

    private FileAttachment licenseRow(long uploadedBy) {
        FileAttachment row = new FileAttachment();
        row.setFileId(42L);
        row.setRefType(FileAttachmentService.REF_BUSINESS_LICENSE);
        row.setUploadedBy(uploadedBy);
        when(fileAttachmentService.requireBusinessLicense(42L)).thenReturn(row);
        return row;
    }

    private void ownerIs(String merchantId) {
        Merchant m = new Merchant();
        m.setMerchantId(merchantId);
        when(merchantMapper.selectList(any())).thenReturn(List.of(m));
    }

    @Test
    void license_platformWithPermAndScope_grantedAndAudited() {
        FileAttachment row = licenseRow(100_000_009L);
        ownerIs("M-1");
        when(permissionService.hasPermission(100_000_001L, PrivateMediaAccessService.LICENSE_VIEW_PERM))
                .thenReturn(true);
        when(merchantScopeService.allowedMerchantIds(100_000_001L)).thenReturn(Set.of("M-1", "M-2"));

        assertSame(row, service.requireBusinessLicenseForViewer(100_000_001L, 42L));
        verify(auditService).appendLogIndependent(eq(100_000_001L), eq("MERCHANT_LICENSE_VIEW"),
                eq("MERCHANT_LICENSE"), eq("42"), org.mockito.ArgumentMatchers.contains("GRANTED"));
    }

    @Test
    void license_platformWithPermButOutOfScope_404AndAuditedDenied() {
        licenseRow(100_000_009L);
        ownerIs("M-1");
        when(permissionService.hasPermission(100_000_001L, PrivateMediaAccessService.LICENSE_VIEW_PERM))
                .thenReturn(true);
        when(merchantScopeService.allowedMerchantIds(100_000_001L)).thenReturn(Set.of("M-OTHER"));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.requireBusinessLicenseForViewer(100_000_001L, 42L));
        assertEquals(404, ex.getStatusCode().value());
        verify(auditService).appendLogIndependent(anyLong(), eq("MERCHANT_LICENSE_VIEW"),
                eq("MERCHANT_LICENSE"), eq("42"), org.mockito.ArgumentMatchers.contains("DENIED"));
    }

    @Test
    void license_merchantSelfWithoutPerm_granted() {
        FileAttachment row = licenseRow(100_000_009L);
        ownerIs("M-1");
        when(permissionService.hasPermission(200_000_001L, PrivateMediaAccessService.LICENSE_VIEW_PERM))
                .thenReturn(false);
        when(merchantScopeService.allowedMerchantIds(200_000_001L)).thenReturn(Set.of("M-1"));

        assertSame(row, service.requireBusinessLicenseForViewer(200_000_001L, 42L));
    }

    @Test
    void license_otherMerchantWithoutPerm_404() {
        licenseRow(100_000_009L);
        ownerIs("M-1");
        when(permissionService.hasPermission(200_000_002L, PrivateMediaAccessService.LICENSE_VIEW_PERM))
                .thenReturn(false);
        when(merchantScopeService.allowedMerchantIds(200_000_002L)).thenReturn(Set.of("M-2"));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.requireBusinessLicenseForViewer(200_000_002L, 42L));
        assertEquals(404, ex.getStatusCode().value());
        assertEquals("营业执照照片不存在", ex.getReason());
    }

    @Test
    void license_uploaderPreviewBeforeAttached_granted() {
        FileAttachment row = licenseRow(100_000_001L);
        when(merchantMapper.selectList(any())).thenReturn(List.of());
        when(permissionService.hasPermission(100_000_001L, PrivateMediaAccessService.LICENSE_VIEW_PERM))
                .thenReturn(false);

        assertSame(row, service.requireBusinessLicenseForViewer(100_000_001L, 42L));
    }

    @Test
    void licenseAllowed_pureDecisionMatrix() {
        assertTrue(PrivateMediaAccessService.licenseAllowed(true, false, false, false, false));
        assertTrue(PrivateMediaAccessService.licenseAllowed(false, true, true, false, true));
        assertFalse(PrivateMediaAccessService.licenseAllowed(false, true, false, false, true));
        assertTrue(PrivateMediaAccessService.licenseAllowed(false, true, false, true, false));
        assertFalse(PrivateMediaAccessService.licenseAllowed(false, true, false, false, false));
        assertTrue(PrivateMediaAccessService.licenseAllowed(false, false, true, false, true));
        assertFalse(PrivateMediaAccessService.licenseAllowed(false, false, false, true, true));
    }

    @Test
    void avatar_selfGranted_otherOperator404_adminGranted() {
        FileAttachment row = new FileAttachment();
        row.setFileId(9L);
        row.setRefType(FileAttachmentService.REF_OPS_AVATAR);
        row.setRefId("100000001");
        row.setUploadedBy(100_000_001L);
        when(fileAttachmentService.requireOpsAvatar(9L)).thenReturn(row);

        assertSame(row, service.requireOpsAvatarForViewer(100_000_001L, 9L));

        when(permissionService.hasPermission(100_000_002L, "ops:admin")).thenReturn(false);
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.requireOpsAvatarForViewer(100_000_002L, 9L));
        assertEquals(404, ex.getStatusCode().value());
        verify(accessDeniedAudit).denied(eq(100_000_002L), eq("ops:admin"), anyString());

        when(permissionService.hasPermission(100_000_003L, "ops:admin")).thenReturn(true);
        assertSame(row, service.requireOpsAvatarForViewer(100_000_003L, 9L));
    }
}
