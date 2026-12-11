package com.aicabinet.trade.service;

import com.aicabinet.common.dto.MerchantWorkbenchDto;
import com.aicabinet.trade.config.WeChatMiniAppProperties;
import com.aicabinet.trade.domain.MerchantSubscribePref;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.mapper.MerchantNotifyLogMapper;
import com.aicabinet.trade.mapper.MerchantSubscribePrefMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.support.MerchantPortalGuard;
import com.aicabinet.trade.wechat.MiniAppTarget;
import com.aicabinet.trade.wechat.WeChatMiniAppClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MerchantNotifyServicePayloadTest {

    @Mock private MerchantPortalGuard merchantPortalGuard;
    @Mock private PermissionService permissionService;
    @Mock private MerchantPortalService merchantPortalService;
    @Mock private MerchantFeaturePackService merchantFeaturePackService;
    @Mock private OpsExceptionService opsExceptionService;
    @Mock private UserInfoMapper userInfoRepository;
    @Mock private MerchantSubscribePrefMapper subscribePrefRepository;
    @Mock private MerchantNotifyLogMapper notifyLogRepository;
    @Mock private WeChatMiniAppClient weChatMiniAppClient;
    @Mock private WeChatMiniAppProperties weChatMiniAppProperties;
    @Mock private NotifyChannelSwitchService channelSwitch;
    @Mock private DistributedLockService distributedLockService;

    private MerchantNotifyService service;

    @BeforeEach
    void setUp() {
        service = new MerchantNotifyService(merchantPortalGuard, permissionService, merchantPortalService,
                merchantFeaturePackService, opsExceptionService, userInfoRepository, subscribePrefRepository,
                notifyLogRepository, weChatMiniAppClient, weChatMiniAppProperties,
                channelSwitch, distributedLockService, null);
        ReflectionTestUtils.setField(service, "self", service);
    }

    @Test
    void persistWxOpenId_duplicateOpenId_returnsConflictInsteadOf500() {
        // CB-100：wx_merchant_open_id 有 DB 唯一索引 uk_user_wx_merchant_open_id，同一 openid 绑第二个账号时
        // 整行 update 撞唯一键 ⇒ 旧实现抛裸 DuplicateKeyException → 500（2026-12-09 12:04 生产日志实锤）。
        // 必须转成可自助诊断的 409。
        Long userId = 900L;
        UserInfo user = new UserInfo();
        user.setUserId(userId);
        when(userInfoRepository.findByIdForUpdate(userId)).thenReturn(Optional.of(user));
        when(userInfoRepository.save(any(UserInfo.class)))
                .thenThrow(new org.springframework.dao.DuplicateKeyException("uk_user_wx_merchant_open_id"));

        org.springframework.web.server.ResponseStatusException ex = assertThrows(
                org.springframework.web.server.ResponseStatusException.class,
                () -> service.persistWxOpenId(userId, "obNQlxtPQml5010G4IF4O6lR6a00"));

        assertEquals(org.springframework.http.HttpStatus.CONFLICT, ex.getStatusCode());
    }

    @Test
    void maybeNotifyUser_usesDeviceIncidentTemplateKeys() {
        Long userId = 900L;
        when(distributedLockService.tryLock(MerchantNotifyService.merchantNotifyUserLockKey(userId), 60L, 5L))
                .thenReturn(true);
        UserInfo user = new UserInfo();
        user.setUserId(userId);
        user.setWxMerchantOpenId("ox-demo");
        when(userInfoRepository.findById(userId)).thenReturn(Optional.of(user));
        when(channelSwitch.wechatEnabled()).thenReturn(true);
        when(permissionService.hasPermission(userId, "merchant:alerts:view")).thenReturn(true);
        when(subscribePrefRepository.findByIdUserIdAndEnabledTrue(userId))
                .thenReturn(List.of(new MerchantSubscribePref(userId, "LOW_STOCK")));
        when(merchantPortalService.getWorkbench(userId))
                .thenReturn(new MerchantWorkbenchDto(0, 0, 1, 0, 0, 0, List.of()));
        when(notifyLogRepository.findFirstByUserIdAndDigestAndSentAtAfter(eq(userId), anyString(), any()))
                .thenReturn(Optional.empty());
        when(weChatMiniAppProperties.subscribeTemplateId()).thenReturn("tpl-1");
        when(weChatMiniAppProperties.resolveNotifyPage()).thenReturn("pages/alerts/alerts");
        when(weChatMiniAppClient.sendSubscribeMessage(
                eq("ox-demo"), eq("tpl-1"), anyString(), anyMap(), eq(MiniAppTarget.MERCHANT)))
                .thenReturn(true);

        assertTrue(service.maybeNotifyUser(userId));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, String>> data = ArgumentCaptor.forClass(Map.class);
        verify(weChatMiniAppClient).sendSubscribeMessage(
                eq("ox-demo"), eq("tpl-1"), anyString(), data.capture(), eq(MiniAppTarget.MERCHANT));
        assertEquals(Set.of("thing2", "thing11", "time5"), data.getValue().keySet());
        assertEquals("低库存1", data.getValue().get("thing2"));
        assertEquals("商户运营待办", data.getValue().get("thing11"));
        assertTrue(data.getValue().get("time5") != null && !data.getValue().get("time5").isBlank());
    }
}
