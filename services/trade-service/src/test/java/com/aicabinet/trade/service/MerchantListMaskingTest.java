package com.aicabinet.trade.service;

import com.aicabinet.common.dto.MerchantDto;
import com.aicabinet.common.dto.UpsertMerchantRequest;
import com.aicabinet.trade.config.ProfitSharingProperties;
import com.aicabinet.trade.config.WeChatPayProperties;
import com.aicabinet.trade.domain.Merchant;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.mapper.OrderRevenueSplitMapper;
import com.aicabinet.trade.payment.WeChatProfitSharingService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/** 安全路2：商户列表与用户列表同口径脱敏，详情按编辑权限看全，掩码禁止回写。 */
@ExtendWith(MockitoExtension.class)
class MerchantListMaskingTest {

    private static final long OPERATOR = 100000001L;

    @Mock private MerchantMapper merchantRepository;
    @Mock private DeviceInfoMapper deviceRepository;
    @Mock private OrderRevenueSplitMapper splitRepository;
    @Mock private PermissionService permissionService;
    @Mock private AdminAuditService auditService;
    @Mock private MerchantScopeService merchantScopeService;
    @Mock private WeChatProfitSharingService profitSharingService;
    @Mock private RevenueSplitService revenueSplitService;
    @Mock private ProfitSharingProperties profitSharingProperties;
    @Mock private WeChatPayProperties weChatPayProperties;
    @Mock private DistributedLockService distributedLockService;
    @Mock private MerchantIdService merchantIdService;
    @Mock private MerchantService self;

    private MerchantService service;
    private Merchant merchant;

    @BeforeEach
    void setUp() {
        service = new MerchantService(merchantRepository, deviceRepository, splitRepository,
                permissionService, auditService, merchantScopeService, profitSharingService,
                revenueSplitService, profitSharingProperties, weChatPayProperties,
                distributedLockService, merchantIdService, self);
        merchant = new Merchant();
        merchant.setMerchantId("MCH-1");
        merchant.setMerchantName("测试商户");
        merchant.setContactPhone("13900000001");
        merchant.setAlertContactPhone("13800000002");
        merchant.setWechatReceiverId("receiver-123456");
        merchant.setLegalPerson("张三丰");
        merchant.setContactName("李四海");
        merchant.setAlertContactName("王五洲");
        merchant.setBusinessLicenseUrl("https://example.com/license/secret.png");
        merchant.setStatus("ACTIVE");
    }

    @Test
    void listMerchants_masksSensitiveFields() {
        when(merchantScopeService.allowedMerchantIds(OPERATOR)).thenReturn(null);
        when(deviceRepository.findAll()).thenReturn(List.of());
        when(merchantRepository.findAll()).thenReturn(List.of(merchant));

        MerchantDto dto = service.listMerchants(OPERATOR).get(0);

        assertEquals("139****0001", dto.contactPhone());
        assertEquals("138****0002", dto.alertContactPhone());
        assertEquals("rec****3456", dto.wechatReceiverId());
        assertEquals("张**", dto.legalPerson());
        assertEquals("李**", dto.contactName());
        assertEquals("王**", dto.alertContactName());
        assertEquals("***", dto.businessLicenseUrl());
    }

    @Test
    void getMerchantDetail_returnsFullFields() {
        when(merchantRepository.findById("MCH-1")).thenReturn(Optional.of(merchant));
        when(deviceRepository.countByMerchantId("MCH-1")).thenReturn(3L);

        MerchantDto dto = service.getMerchantDetail(OPERATOR, "MCH-1");

        assertEquals("13900000001", dto.contactPhone());
        assertEquals("receiver-123456", dto.wechatReceiverId());
        assertEquals("张三丰", dto.legalPerson());
        assertEquals("李四海", dto.contactName());
        assertEquals("王五洲", dto.alertContactName());
        assertEquals("https://example.com/license/secret.png", dto.businessLicenseUrl());
    }

    @Test
    void upsertMerchant_rejectsMaskedWriteBack() {
        lenient().when(merchantRepository.findById("MCH-1")).thenReturn(Optional.of(merchant));
        when(distributedLockService.tryLock(anyString(), anyLong(), anyLong())).thenReturn(true);
        UpsertMerchantRequest request = new UpsertMerchantRequest(
                "MCH-1", "测试商户", "139****0001", 0, "rec****3456", "ACTIVE", null,
                null, null, null, null, null, "张**", "***");

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.upsertMerchant(OPERATOR, request));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
    }
}
