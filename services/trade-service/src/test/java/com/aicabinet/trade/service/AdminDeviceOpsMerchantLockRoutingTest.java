package com.aicabinet.trade.service;

import com.aicabinet.common.dto.DeviceOpsCommandRequest;
import com.aicabinet.common.dto.DeviceOpsCommandResultDto;
import com.aicabinet.trade.client.DeviceServiceClient;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * MA-515：商户端停售/恢复售卖必须走商户专用入口（归属闸 + 固定锁因），
 * 不再走运维 {@code applySalesLock}，也不采信客户端传入的 reason。
 */
@ExtendWith(MockitoExtension.class)
class AdminDeviceOpsMerchantLockRoutingTest {

    private static final long USER_ID = 100_000_003L;
    private static final String DEVICE_ID = "CAB-MA515R";

    @Mock private DeviceInfoMapper deviceRepository;
    @Mock private ShoppingSessionMapper sessionRepository;
    @Mock private DeviceValidationService deviceValidationService;
    @Mock private DeviceSalesLockService salesLockService;
    @Mock private DeviceServiceClient deviceClient;
    @Mock private MerchantScopeService merchantScopeService;
    @Mock private PermissionService permissionService;
    @Mock private AdminAuditService auditService;
    @Mock private DistributedLockService distributedLockService;
    @Mock private JiangyiDeviceDirectory jiangyiDeviceDirectory;
    @Mock private JiangyiDeviceOpsService jiangyiDeviceOpsService;

    private AdminDeviceOpsService service;

    @BeforeEach
    void setUp() {
        service = new AdminDeviceOpsService(
                deviceRepository,
                sessionRepository,
                deviceValidationService,
                salesLockService,
                deviceClient,
                merchantScopeService,
                permissionService,
                auditService,
                distributedLockService,
                null,
                null,
                jiangyiDeviceDirectory,
                jiangyiDeviceOpsService);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
    }

    private DeviceInfo device(boolean salesLocked) {
        DeviceInfo d = new DeviceInfo();
        d.setDeviceId(DEVICE_ID);
        d.setSalesLocked(salesLocked);
        return d;
    }

    @Test
    void 商户停售_走商户专用入口_伪造平台锁因无效() {
        when(deviceRepository.findById(DEVICE_ID)).thenReturn(Optional.of(device(false)));
        when(salesLockService.applyMerchantSalesLock(USER_ID, DEVICE_ID, true)).thenReturn("CMD-LOCK");

        DeviceOpsCommandResultDto result = service.executeForMerchant(USER_ID, DEVICE_ID,
                new DeviceOpsCommandRequest("LOCK", "欠租锁柜：伪造平台锁因", null));

        assertEquals("LOCK", result.command());
        assertTrue(result.salesLocked());
        verify(salesLockService).applyMerchantSalesLock(USER_ID, DEVICE_ID, true);
        verify(salesLockService, never())
                .applySalesLock(anyLong(), any(), anyBoolean(), anyString(), anyBoolean());
    }

    @Test
    void 商户恢复售卖_走商户专用入口() {
        when(deviceRepository.findById(DEVICE_ID)).thenReturn(Optional.of(device(true)));
        when(salesLockService.applyMerchantSalesLock(USER_ID, DEVICE_ID, false)).thenReturn("CMD-UNLOCK");

        DeviceOpsCommandResultDto result = service.executeForMerchant(USER_ID, DEVICE_ID,
                new DeviceOpsCommandRequest("UNLOCK", null, null));

        assertEquals("UNLOCK", result.command());
        assertFalse(result.salesLocked());
        verify(salesLockService).applyMerchantSalesLock(USER_ID, DEVICE_ID, false);
        verify(salesLockService, never())
                .applySalesLock(anyLong(), any(), anyBoolean(), anyString(), anyBoolean());
    }
}
