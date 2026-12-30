package com.aicabinet.trade.service;

import com.aicabinet.trade.config.MinioProperties;
import com.aicabinet.trade.domain.FileAttachment;
import com.aicabinet.trade.domain.Merchant;
import com.aicabinet.trade.mapper.DeviceOpsEventMapper;
import com.aicabinet.trade.mapper.FileAttachmentMapper;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.storage.MinioVideoService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 商户自助营业执照上传通道：复用附件存储、refId=商户归属锚点、
 * 去重不跨商户、配额、提交时站内执照图归属校验、后台治理视图带图。
 */
@ExtendWith(MockitoExtension.class)
class MerchantQualificationLicenseTest {

    private static final Long USER = 200_001L;
    private static final String MID = "MCH-A";

    @Mock private FileAttachmentMapper fileAttachmentMapper;
    @Mock private DeviceOpsEventMapper deviceOpsEventMapper;
    @Mock private MinioVideoService minioVideoService;
    @Mock private MinioProperties minioProperties;
    @Mock private DistributedLockService distributedLockService;

    private FileAttachmentService attachmentService;

    @BeforeEach
    void setUp() {
        attachmentService = new FileAttachmentService(fileAttachmentMapper, deviceOpsEventMapper,
                minioVideoService, minioProperties, distributedLockService, "./data/attachments");
    }

    private static MockMultipartFile jpegFile() throws Exception {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(
                new java.awt.image.BufferedImage(8, 6, java.awt.image.BufferedImage.TYPE_INT_RGB),
                "jpg", out);
        return new MockMultipartFile("file", "license.jpg", "image/jpeg", out.toByteArray());
    }

    private static FileAttachment licenseRow(long fileId, String refId, Long uploadedBy) {
        FileAttachment row = new FileAttachment();
        row.setFileId(fileId);
        row.setRefType(FileAttachmentService.REF_BUSINESS_LICENSE);
        row.setRefId(refId);
        row.setUploadedBy(uploadedBy);
        row.setStoragePath("file:///tmp/license-" + fileId + ".jpg");
        row.setContentType("image/jpeg");
        return row;
    }

    @Test
    @DisplayName("商户上传执照：落 BUSINESS_LICENSE/refId=商户，返回站内私有媒体 url")
    void merchantUpload_storesWithMerchantRef() throws Exception {
        when(fileAttachmentMapper.findByContentSha256(anyString())).thenReturn(List.of());
        when(fileAttachmentMapper.selectCount(any())).thenReturn(0L);
        when(minioVideoService.putObject(anyString(), any(byte[].class), eq("image/jpeg")))
                .thenReturn(Optional.of("minio://bucket/license/x.jpg"));
        when(fileAttachmentMapper.insert(any(FileAttachment.class))).thenAnswer(inv -> {
            inv.getArgument(0, FileAttachment.class).setFileId(42L);
            return 1;
        });

        var dto = attachmentService.uploadBusinessLicenseForMerchant(USER, MID, jpegFile());

        assertEquals("/api/v2/media/business-licenses/42", dto.url());
        ArgumentCaptor<FileAttachment> captor = ArgumentCaptor.forClass(FileAttachment.class);
        verify(fileAttachmentMapper).insert(captor.capture());
        assertEquals(FileAttachmentService.REF_BUSINESS_LICENSE, captor.getValue().getRefType());
        assertEquals(MID, captor.getValue().getRefId());
        assertEquals(USER, captor.getValue().getUploadedBy());
    }

    @Test
    @DisplayName("同图去重只复用本商户行，不复用他人执照行")
    void merchantUpload_dedupScopedToMerchant() throws Exception {
        when(fileAttachmentMapper.findByContentSha256(anyString()))
                .thenReturn(List.of(licenseRow(7L, "MCH-OTHER", 999L), licenseRow(9L, MID, 888L)));

        var dto = attachmentService.uploadBusinessLicenseForMerchant(USER, MID, jpegFile());

        assertEquals(9L, dto.fileId());
        verify(fileAttachmentMapper, never()).insert(any(FileAttachment.class));
    }

    @Test
    @DisplayName("商户执照上传达配额上限 ⇒ 400 不落库")
    void merchantUpload_quotaExceeded() throws Exception {
        when(fileAttachmentMapper.findByContentSha256(anyString())).thenReturn(List.of());
        when(fileAttachmentMapper.selectCount(any()))
                .thenReturn((long) FileAttachmentService.MAX_LICENSE_UPLOADS_PER_MERCHANT);

        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> attachmentService.uploadBusinessLicenseForMerchant(USER, MID, jpegFile()));

        assertEquals(HttpStatus.BAD_REQUEST, e.getStatusCode());
        verify(fileAttachmentMapper, never()).insert(any(FileAttachment.class));
    }

    @Test
    @DisplayName("执照归属校验：只认商户归属，他人行/本人为他商户上传行均拒绝")
    void requireLicenseOwnedByMerchant_checksRefAndUploader() {
        when(fileAttachmentMapper.selectById(7L)).thenReturn(licenseRow(7L, "MCH-OTHER", 999L));
        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> attachmentService.requireLicenseOwnedByMerchant(USER, MID, 7L));
        assertEquals(HttpStatus.BAD_REQUEST, e.getStatusCode());

        when(fileAttachmentMapper.selectById(9L)).thenReturn(licenseRow(9L, MID, 888L));
        attachmentService.requireLicenseOwnedByMerchant(USER, MID, 9L);

        // 高危7：uploadedBy=提交人不再放行（同一成员绑定多商户时防串户），只认 refId=本商户
        when(fileAttachmentMapper.selectById(11L)).thenReturn(licenseRow(11L, "100000900", USER));
        ResponseStatusException ownUpload = assertThrows(ResponseStatusException.class,
                () -> attachmentService.requireLicenseOwnedByMerchant(USER, MID, 11L));
        assertEquals(HttpStatus.BAD_REQUEST, ownUpload.getStatusCode());
    }

    @Test
    @DisplayName("执照 URL 形态：拒协议相对/反斜杠/空白，放行站内路径与 http(s)")
    void licenseUrlShape() {
        assertTrue(MerchantGovernanceService.isValidLicenseUrl("/api/v2/media/business-licenses/42"));
        assertTrue(MerchantGovernanceService.isValidLicenseUrl("https://file.example/license.jpg"));
        assertFalse(MerchantGovernanceService.isValidLicenseUrl("//evil.example/license.jpg"));
        assertFalse(MerchantGovernanceService.isValidLicenseUrl("/\\evil.example/license.jpg"));
        assertFalse(MerchantGovernanceService.isValidLicenseUrl("javascript:alert(1)"));
        assertFalse(MerchantGovernanceService.isValidLicenseUrl("https://file.example/a b.jpg"));
        assertFalse(MerchantGovernanceService.isValidLicenseUrl(""));
    }

    // ── 治理服务接缝 ─────────────────────────────────────────

    @Mock private MerchantMapper merchantMapper;
    @Mock private MerchantWalletService merchantWalletService;
    @Mock private com.aicabinet.trade.mapper.DeviceRentalDepositMapper depositMapper;
    @Mock private com.aicabinet.trade.mapper.MerchantDebtRecoveryMapper debtRecoveryMapper;
    @Mock private com.aicabinet.trade.mapper.OpsUserMerchantMapper userMerchantMapper;
    @Mock private com.aicabinet.trade.mapper.OpsUserRoleMapper userRoleMapper;
    @Mock private com.aicabinet.trade.mapper.UserInfoMapper userInfoMapper;
    @Mock private OpsRbacService opsRbacService;
    @Mock private PermissionService permissionService;
    @Mock private MerchantScopeService merchantScopeService;
    @Mock private AdminAuditService auditService;
    @Mock private FileAttachmentService fileAttachmentServiceMock;

    private MerchantGovernanceService governanceService() {
        MerchantGovernanceService service = new MerchantGovernanceService(merchantMapper,
                merchantWalletService, depositMapper, debtRecoveryMapper, userMerchantMapper,
                userRoleMapper, userInfoMapper, opsRbacService, permissionService,
                merchantScopeService, auditService, () -> java.time.Instant.now());
        service.setFileAttachmentService(fileAttachmentServiceMock);
        return service;
    }

    private Merchant pendingMerchant() {
        Merchant merchant = new Merchant();
        merchant.setMerchantId(MID);
        merchant.setMerchantName("测试商户");
        merchant.setStatus("ACTIVE");
        merchant.setLegalPerson("张三");
        merchant.setBusinessLicenseUrl("https://file.example/old.jpg");
        merchant.setQualificationStatus("REJECTED");
        merchant.setExitStatus("NONE");
        return merchant;
    }

    @Test
    @DisplayName("提交他人执照 fileId ⇒ 归属校验拒绝，不落 CAS")
    void submitQualification_otherLicenseRejected() {
        when(merchantScopeService.allowedMerchantIds(USER)).thenReturn(Set.of(MID));
        when(merchantMapper.findById(MID)).thenReturn(Optional.of(pendingMerchant()));
        doThrow(new ResponseStatusException(HttpStatus.BAD_REQUEST, "营业执照照片无效"))
                .when(fileAttachmentServiceMock).requireLicenseOwnedByMerchant(USER, MID, 7L);

        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> governanceService().submitQualification(USER, MID, "张三",
                        "/api/v2/media/business-licenses/7"));

        assertEquals(HttpStatus.BAD_REQUEST, e.getStatusCode());
        verify(merchantMapper, never()).casQualificationSubmit(any(), any(), any(), any());
    }

    @Test
    @DisplayName("上传执照：未绑定商户 ⇒ 403，不走附件通道")
    void uploadQualificationLicense_unboundForbidden() throws Exception {
        when(merchantScopeService.allowedMerchantIds(USER)).thenReturn(Set.of("MCH-OTHER"));

        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> governanceService().uploadQualificationLicense(USER, MID, jpegFile()));

        assertEquals(HttpStatus.FORBIDDEN, e.getStatusCode());
        verify(fileAttachmentServiceMock, never())
                .uploadBusinessLicenseForMerchant(anyLong(), anyString(), any());
    }

    @Test
    @DisplayName("后台治理视图带法人+执照图（审核能看图）")
    void governanceView_carriesLegalPersonAndLicense() {
        Merchant merchant = pendingMerchant();
        merchant.setBusinessLicenseUrl("/api/v2/media/business-licenses/42");
        when(merchantMapper.findById(MID)).thenReturn(Optional.of(merchant));

        var view = governanceService().get(100_000_900L, MID);

        assertEquals("张三", view.legalPerson());
        assertEquals("/api/v2/media/business-licenses/42", view.businessLicenseUrl());
    }
}
