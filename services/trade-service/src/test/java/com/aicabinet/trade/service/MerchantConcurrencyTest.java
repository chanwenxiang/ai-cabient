package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.Merchant;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.aicabinet.common.dto.UpsertMerchantRequest;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.mapper.OrderRevenueSplitMapper;
import com.aicabinet.trade.config.ProfitSharingProperties;
import com.aicabinet.trade.config.WeChatPayProperties;
import com.aicabinet.trade.payment.WeChatProfitSharingService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MerchantConcurrencyTest {
    static {
        // M01 门禁修复引入 LambdaUpdateWrapper：纯 Mockito 环境需手动注册 TableInfo 缓存
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                Merchant.class);
    }


    @Mock private MerchantMapper merchantRepository;
    @Mock private DeviceInfoMapper deviceRepository;
    @Mock private OrderRevenueSplitMapper splitRepository;
    @Mock private PermissionService permissionService;
    @Mock private AdminAuditService auditService;
    @Mock private MerchantScopeService merchantScopeService;
    @Mock private WeChatProfitSharingService profitSharingService;
    @Mock private RevenueSplitService revenueSplitService;
    @Mock private DistributedLockService distributedLockService;
    @Mock private MerchantIdService merchantIdService;

    private MerchantService service;

    @BeforeEach
    void setUp() {
        service = new MerchantService(merchantRepository, deviceRepository, splitRepository,
                permissionService, auditService, merchantScopeService, profitSharingService,
                revenueSplitService, new ProfitSharingProperties(false, false, false, 20),
                new WeChatPayProperties(false, "", "", "", "", "", "", "", true),
                distributedLockService, merchantIdService, null);
        // §04#1：纯单测无 Spring 代理，self 用本体替代（仅 confirmLedgerOnly 路径需要；
        // 本用例只测 upsertMerchant 锁竞争，不触该路径）。
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
    }

    @Test
    void upsertMerchant_whenLockBusy_rejectsWithConflict() {
        Merchant existing = new Merchant();
        existing.setMerchantId("M-1");
        when(merchantRepository.findById("M-1")).thenReturn(Optional.of(existing));
        when(distributedLockService.tryLock(
                MerchantService.merchantLockKey("M-1"), 60L, 5L))
                .thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.upsertMerchant(1L,
                        new UpsertMerchantRequest("M-1", "测试商户", null, 1000, null,
                                "ACTIVE", null, null, null, null, null, null, null, null)));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }

    @Test
    void upsertMerchant_whenPermissionDenied_unlocksLock() {
        Merchant existing = new Merchant();
        existing.setMerchantId("M-2");
        when(merchantRepository.findById("M-2")).thenReturn(Optional.of(existing));
        when(distributedLockService.tryLock(
                MerchantService.merchantLockKey("M-2"), 60L, 5L))
                .thenReturn(true);
        org.mockito.Mockito.doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "denied"))
                .when(permissionService).requirePermission(1L, "ops:merchant:edit");

        assertThrows(ResponseStatusException.class,
                () -> service.upsertMerchant(1L,
                        new UpsertMerchantRequest("M-2", "测试商户", null, 1000, null,
                                "ACTIVE", null, null, null, null, null, null, null, null)));

        verify(distributedLockService).unlock(MerchantService.merchantLockKey("M-2"));
    }

    @Test
    void upsertMerchant_platformRateOutOfRange_rejectedBeforeWrite() {
        Merchant existing = new Merchant();
        existing.setMerchantId("M-3");
        when(merchantRepository.findById("M-3")).thenReturn(Optional.of(existing));
        when(distributedLockService.tryLock(MerchantService.merchantLockKey("M-3"), 60L, 5L))
                .thenReturn(true);
        when(merchantRepository.findByIdForUpdate("M-3")).thenReturn(Optional.of(existing));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.upsertMerchant(1L,
                        new UpsertMerchantRequest("M-3", "测试商户", null, 10_001, null,
                                "ACTIVE", null, null, null, null, null, null, null, null)));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verify(merchantRepository, org.mockito.Mockito.never()).insert(org.mockito.ArgumentMatchers.any());
        verify(merchantRepository, org.mockito.Mockito.never()).updateById(org.mockito.ArgumentMatchers.any());
        verify(distributedLockService).unlock(MerchantService.merchantLockKey("M-3"));
    }

    @Test
    void upsertMerchant_createWithHandFilledId_rejected() {
        when(merchantRepository.findById("MCH-EAST")).thenReturn(Optional.empty());
        when(merchantIdService.resolveForCreate("MCH-EAST"))
                .thenThrow(new ResponseStatusException(HttpStatus.BAD_REQUEST, "商户编号由系统自动生成，不可指定"));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.upsertMerchant(1L,
                        new UpsertMerchantRequest("MCH-EAST", "华东", null, 1000, null,
                                "ACTIVE", null, null, null, null, null, null, null, null)));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
    }
}
