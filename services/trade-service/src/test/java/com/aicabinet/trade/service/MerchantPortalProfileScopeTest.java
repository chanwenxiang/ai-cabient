package com.aicabinet.trade.service;

import com.aicabinet.common.dto.UpdateMerchantProfileRequest;
import com.aicabinet.trade.domain.Merchant;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.support.MerchantPortalGuard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * MA-R3-4：编辑资料带 {@code merchantId} 时只改该商户；不带时仅单商户账号兼容（改其唯一商户），
 * 多商户账号不带 {@code merchantId} 须 400 拒绝，不得一次改全部授权商户。
 *
 * <p>🔴 脆弱点（有意承担）：{@link MerchantPortalService} 构造器有 42 个依赖，本测试按位置传
 * null/mock —— 构造器签名一旦增删参数即编译失败，需同步调整。取舍：换来实现级回归保护
 * （"多商户账号不再一次覆盖全部绑定商户的联系方式"），代价是构造器变动时要维护这里。
 */
@ExtendWith(MockitoExtension.class)
class MerchantPortalProfileScopeTest {

    private static final long USER_ID = 100_000_002L;
    private static final String M1 = "MCH-1";
    private static final String M2 = "MCH-2";

    @Mock private PermissionService permissionService;
    @Mock private MerchantPortalGuard merchantPortalGuard;
    @Mock private MerchantMapper merchantRepository;
    @Mock private DeviceInfoMapper deviceRepository;
    @Mock private AdminAuditService auditService;
    @Mock private MerchantFeaturePackService merchantFeaturePackService;
    @Mock private DistributedLockService distributedLockService;

    private MerchantPortalService service;

    @BeforeEach
    void setUp() {
        // 参数顺序必须与 MerchantPortalService 构造器逐位对齐（42 个）
        service = new MerchantPortalService(
                null, // merchantFinanceService
                null, // competitiveGapService
                permissionService,
                null, // merchantScopeService
                merchantPortalGuard,
                null, // userInfoRepository
                null, // userAccountRepository
                null, // userMerchantRepository
                null, // userRoleRepository
                null, // roleRepository
                null, // permissionRepository
                merchantRepository,
                deviceRepository,
                null, // orderRepository
                null, // splitRepository
                null, // sessionRepository
                null, // replenishmentTaskRepository
                null, // replenishmentTaskLineRepository
                null, // replenishmentRouteRepository
                null, // disputeRepository
                null, // inventoryRepository
                null, // pullOffTaskRepository
                null, // deviceSlotService
                null, // inventoryLotService
                auditService,
                null, // passwordEncoder
                null, // temperatureReadingRepository
                null, // deviceServiceClient
                null, // operatorUserIdAllocator
                merchantFeaturePackService,
                distributedLockService,
                null, // disputeService
                null, // workbenchQueryService
                null, // devicePortalService
                null, // tallyLedgerService
                null, // fileAttachmentService
                null, // inventoryPortalService
                null, // teamAdminService
                null, // systemConfigService
                null, // minioVideoService
                null, // jiangyiOrderVideoService
                null // self
        );
        lenient().when(distributedLockService.tryLock(any(), anyLong(), anyLong())).thenReturn(true);
        lenient().when(deviceRepository.findByMerchantIdIn(any())).thenReturn(List.of());
    }

    private static Merchant merchant(String merchantId) {
        Merchant m = new Merchant();
        m.setMerchantId(merchantId);
        return m;
    }

    private static UpdateMerchantProfileRequest req(String merchantId) {
        return new UpdateMerchantProfileRequest("13800000001", "张三", "13900000001", merchantId);
    }

    @Test
    void 带merchantId_只改该商户_不碰其它商户() {
        when(merchantFeaturePackService.allowedMerchantIdsForPack(anyLong(), any()))
                .thenReturn(Set.of(M1, M2));
        when(merchantRepository.findByIdForUpdate(M1)).thenReturn(Optional.of(merchant(M1)));

        service.updateProfile(USER_ID, req(M1));

        // 只写 M1；单商户路径不走 findAll，也不锁他商户
        verify(merchantRepository).save(any());
        verify(merchantRepository, never()).findAll();
        verify(merchantRepository, never()).findByIdForUpdate(M2);
    }

    @Test
    void merchantId不在授权范围_403且不写库() {
        when(merchantFeaturePackService.allowedMerchantIdsForPack(anyLong(), any()))
                .thenReturn(Set.of(M1));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.updateProfile(USER_ID, req(M2)));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verify(merchantRepository, never()).save(any());
        verify(merchantRepository, never()).findAll();
    }

    @Test
    void 多商户不带merchantId_400拒绝且不写库() {
        when(merchantFeaturePackService.allowedMerchantIdsForPack(anyLong(), any()))
                .thenReturn(Set.of(M1, M2));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.updateProfile(USER_ID, req(null)));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verify(merchantRepository, never()).save(any());
        verify(merchantRepository, never()).findAll();
    }

    @Test
    void 单商户不带merchantId_兼容_只改唯一商户() {
        when(merchantFeaturePackService.allowedMerchantIdsForPack(anyLong(), any()))
                .thenReturn(Set.of(M1));
        when(merchantRepository.findByIdForUpdate(M1)).thenReturn(Optional.of(merchant(M1)));

        service.updateProfile(USER_ID, req(null));

        verify(merchantRepository, times(1)).save(any());
        verify(merchantRepository, never()).findAll();
        verify(merchantRepository, never()).findByIdForUpdate(M2);
    }
}
