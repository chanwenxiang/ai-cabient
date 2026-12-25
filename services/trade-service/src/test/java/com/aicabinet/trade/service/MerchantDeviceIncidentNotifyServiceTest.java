package com.aicabinet.trade.service;

import com.aicabinet.trade.config.WeChatMiniAppProperties;
import com.aicabinet.trade.domain.MerchantIncidentAlert;
import com.aicabinet.trade.domain.MerchantSubscribePref;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.mapper.MerchantIncidentAlertMapper;
import com.aicabinet.trade.mapper.MerchantNotifyLogMapper;
import com.aicabinet.trade.mapper.MerchantSubscribePrefMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.sms.AliyunSmsSender;
import com.aicabinet.trade.sms.SmsQuotaService;
import com.aicabinet.trade.wechat.MiniAppTarget;
import com.aicabinet.trade.wechat.WeChatMiniAppClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.api.RBucket;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MerchantDeviceIncidentNotifyServiceTest {

    @Mock private MerchantSubscribePrefMapper subscribePrefRepository;
    @Mock private MerchantNotifyLogMapper notifyLogRepository;
    @Mock private UserInfoMapper userInfoRepository;
    @Mock private MerchantFeaturePackService merchantFeaturePackService;
    @Mock private PermissionService permissionService;
    @Mock private WeChatMiniAppClient weChatMiniAppClient;
    @Mock private WeChatMiniAppProperties weChatMiniAppProperties;
    @Mock private OpsAlertDispatcher opsAlertDispatcher;
    @Mock private SystemConfigService systemConfigService;
    @Mock private RedissonClient redissonClient;
    @Mock private MerchantIncidentAlertMapper incidentRepository;
    @Mock private AliyunSmsSender aliyunSmsSender;
    @Mock private SmsQuotaService smsQuotaService;
    @Mock private RBucket<String> edgeBucket;
    @Mock private RBucket<String> flapBucket;

    private MerchantDeviceIncidentNotifyService service;
    private MerchantIncidentAlert pending;

    @BeforeEach
    void setUp() {
        service = new MerchantDeviceIncidentNotifyService(
                subscribePrefRepository, notifyLogRepository, userInfoRepository,
                merchantFeaturePackService, permissionService, weChatMiniAppClient,
                weChatMiniAppProperties, opsAlertDispatcher, systemConfigService, redissonClient,
                incidentRepository, aliyunSmsSender, smsQuotaService);
        pending = new MerchantIncidentAlert();
        pending.setId(1L);
        pending.setDeviceId("CAB-001");
        pending.setAlertType("DEVICE_OFFLINE");
        pending.setStatus(MerchantIncidentAlert.STATUS_PENDING);
        pending.setTitle("柜机离线");
        pending.setDetail("连续 2 分钟未收到心跳");
        pending.setFirstSeenAt(Instant.now());
        lenient().when(redissonClient.<String>getBucket(
                        startsWith("aicabinet:notify:incident-flap-guard:"), eq(StringCodec.INSTANCE)))
                .thenReturn(flapBucket);
        lenient().when(redissonClient.<String>getBucket(
                        startsWith("aicabinet:notify:incident:"), eq(StringCodec.INSTANCE)))
                .thenReturn(edgeBucket);
        lenient().when(flapBucket.get()).thenReturn(null);
        lenient().when(incidentRepository.selectActive(anyString(), anyString()))
                .thenReturn(pending);
        lenient().when(incidentRepository.claimAttempt(anyLong(), any(), any())).thenReturn(1);
        lenient().when(opsAlertDispatcher.trySend(anyString(), anyString(), anyString(), anyMap()))
                .thenReturn(true);
        lenient().when(systemConfigService.getInt(
                SystemConfigService.MERCHANT_INCIDENT_NOTIFY_COOLDOWN_MINUTES, 30)).thenReturn(30);
    }

    @Test
    void notify_noSubscriber_staysPendingAndEdgeMarkerNotSet() {
        // 核心回归：无订阅者=未送达，边沿标记不得落（旧版发送前落标记，30 天内永不补报）。
        when(subscribePrefRepository.findByAlertTypeAndEnabledTrue("DEVICE_OFFLINE"))
                .thenReturn(List.of());

        int sent = service.notifyDeviceOffline("CAB-001", "连续 2 分钟未收到心跳");

        assertEquals(0, sent);
        verify(incidentRepository).insertActiveIgnore(
                eq("CAB-001"), eq("DEVICE_OFFLINE"), anyString(), anyString(), any());
        verify(incidentRepository, never()).markMerchantSent(anyLong(), any());
        verify(edgeBucket, never()).set(anyString(), any(Duration.class));
        verify(flapBucket, never()).set(anyString(), any(Duration.class));
    }

    @Test
    void notify_pushFails_staysPendingForRetry() {
        stubSubscriber(900L, "DEVICE_OFFLINE");
        when(weChatMiniAppClient.sendSubscribeMessage(anyString(), anyString(), anyString(),
                anyMap(), eq(MiniAppTarget.MERCHANT))).thenReturn(false);

        int sent = service.notifyDeviceOffline("CAB-001", "心跳超时");

        assertEquals(0, sent);
        verify(incidentRepository, never()).markMerchantSent(anyLong(), any());
        verify(edgeBucket, never()).set(anyString(), any(Duration.class));
    }

    @Test
    void notify_delivered_marksSentAndSetsEdgeAndFlapGuard() {
        stubSubscriber(900L, "DEVICE_OFFLINE");
        when(weChatMiniAppClient.sendSubscribeMessage(anyString(), anyString(), anyString(),
                anyMap(), eq(MiniAppTarget.MERCHANT))).thenReturn(true);

        int sent = service.notifyDeviceOffline("CAB-001", "心跳超时");

        assertEquals(1, sent);
        verify(incidentRepository).markMerchantSent(eq(1L), any());
        verify(edgeBucket).set(eq("1"), eq(Duration.ofDays(30)));
        verify(flapBucket).set(eq("1"), eq(Duration.ofMinutes(30)));
        verify(notifyLogRepository).save(any());
    }

    @Test
    void notify_alreadySent_skipsDispatch() {
        pending.setStatus(MerchantIncidentAlert.STATUS_SENT);
        pending.setMerchantSentAt(Instant.now());

        int sent = service.notifyDeviceOffline("CAB-001", "仍离线");

        assertEquals(0, sent);
        verify(opsAlertDispatcher, never()).trySend(anyString(), anyString(), anyString(), anyMap());
        verify(subscribePrefRepository, never()).findByAlertTypeAndEnabledTrue(anyString());
    }

    @Test
    void notify_acked_skipsDispatch() {
        pending.setStatus(MerchantIncidentAlert.STATUS_ACKED);
        pending.setAckedAt(Instant.now());

        assertEquals(0, service.notifyDeviceOffline("CAB-001", "仍离线"));
        verify(incidentRepository, never()).claimAttempt(anyLong(), any(), any());
    }

    @Test
    void notify_flapGuardPresent_defersButKeepsPending() {
        // 抖动窗口内再离线：不立即推，但台账 PENDING 保留，防抖到期巡检补报（不静默丢失）。
        when(flapBucket.get()).thenReturn("1");

        assertEquals(0, service.notifyDeviceOffline("CAB-001", "离线→恢复→再离线"));
        verify(incidentRepository, never()).claimAttempt(anyLong(), any(), any());
        verify(opsAlertDispatcher, never()).trySend(anyString(), anyString(), anyString(), anyMap());
    }

    @Test
    void clearIncidentAlert_resolvesLedgerAndDeletesEdge() {
        service.clearIncidentAlert("CAB-001", MerchantDeviceIncidentNotifyService.ALERT_DEVICE_OFFLINE);
        verify(incidentRepository).resolve(eq("CAB-001"), eq("DEVICE_OFFLINE"), any());
        verify(edgeBucket).delete();
    }

    @Test
    void smsFallback_clampAndDueRules() {
        assertEquals(0, MerchantDeviceIncidentNotifyService.clampSmsFallbackMinutes(0));
        assertEquals(30, MerchantDeviceIncidentNotifyService.clampSmsFallbackMinutes(5));
        assertEquals(45, MerchantDeviceIncidentNotifyService.clampSmsFallbackMinutes(45));
        assertEquals(60, MerchantDeviceIncidentNotifyService.clampSmsFallbackMinutes(600));
        Instant first = Instant.now().minus(Duration.ofMinutes(50));
        Instant now = Instant.now();
        assertTrue(MerchantDeviceIncidentNotifyService.isSmsDue(
                first, null, 0, now, 45, 120, 2));
        assertFalse(MerchantDeviceIncidentNotifyService.isSmsDue(
                first, null, 2, now, 45, 120, 2));
        assertFalse(MerchantDeviceIncidentNotifyService.isSmsDue(
                first, now.minus(Duration.ofMinutes(30)), 1, now, 45, 120, 2));
        assertFalse(MerchantDeviceIncidentNotifyService.isSmsDue(
                now.minus(Duration.ofMinutes(10)), null, 0, now, 45, 120, 2));
    }

    @Test
    void retry_unackedOverThreshold_sendsSmsWithQuota() {
        pending.setStatus(MerchantIncidentAlert.STATUS_SENT);
        pending.setMerchantSentAt(Instant.now().minus(Duration.ofMinutes(50)));
        pending.setFirstSeenAt(Instant.now().minus(Duration.ofMinutes(50)));
        when(incidentRepository.selectUnacked(100)).thenReturn(List.of(pending));
        stubSmsConfig();
        when(aliyunSmsSender.isConfigured()).thenReturn(true);
        MerchantSubscribePref pref = new MerchantSubscribePref(900L, "DEVICE_OFFLINE");
        when(subscribePrefRepository.findByAlertTypeAndEnabledTrue("DEVICE_OFFLINE"))
                .thenReturn(List.of(pref));
        when(permissionService.hasPermission(900L, "merchant:alerts:view")).thenReturn(true);
        when(merchantFeaturePackService.allowedDeviceIdsForPack(900L, MerchantFeaturePacks.FIELD))
                .thenReturn(Set.of("CAB-001"));
        UserInfo user = new UserInfo();
        user.setUserId(900L);
        user.setPhoneNumber("13800000000");
        when(userInfoRepository.findById(900L)).thenReturn(Optional.of(user));
        when(incidentRepository.claimSms(eq(1L), any(), any(), eq(2))).thenReturn(1);
        SmsQuotaService.Reservation reservation =
                new SmsQuotaService.Reservation(List.of("k"), 1, 10000, "2026-12-24");
        when(smsQuotaService.reserve(null)).thenReturn(reservation);

        int actions = service.retryUnackedIncidents();

        assertEquals(1, actions);
        verify(aliyunSmsSender).sendMessage(eq("13800000000"), eq("SMS_INCIDENT"), anyMap());
        verify(smsQuotaService).onSendSucceeded(reservation);
        verify(smsQuotaService, never()).release(any());
    }

    @Test
    void retry_ackedIncident_noSms() {
        pending.setStatus(MerchantIncidentAlert.STATUS_ACKED);
        pending.setAckedAt(Instant.now());
        pending.setFirstSeenAt(Instant.now().minus(Duration.ofHours(3)));
        when(incidentRepository.selectUnacked(100)).thenReturn(List.of(pending));

        assertEquals(0, service.retryUnackedIncidents());
        verify(aliyunSmsSender, never()).sendMessage(anyString(), anyString(), anyMap());
        verify(incidentRepository, never()).claimSms(anyLong(), any(), any(), anyInt());
    }

    @Test
    void ackIncident_inScope_stopsFallback() {
        when(merchantFeaturePackService.allowedDeviceIdsForPack(900L, MerchantFeaturePacks.FIELD))
                .thenReturn(Set.of("CAB-001"));
        when(incidentRepository.ack(eq("CAB-001"), eq("DEVICE_OFFLINE"), eq(900L), any()))
                .thenReturn(1);

        assertTrue(service.ackIncident(900L, "CAB-001", "DEVICE_OFFLINE"));
        verify(permissionService).requirePermission(900L, "merchant:alerts:view");
    }

    private void stubSubscriber(Long userId, String type) {
        MerchantSubscribePref pref = new MerchantSubscribePref(userId, type);
        when(subscribePrefRepository.findByAlertTypeAndEnabledTrue(type)).thenReturn(List.of(pref));
        when(permissionService.hasPermission(userId, "merchant:alerts:view")).thenReturn(true);
        when(merchantFeaturePackService.allowedDeviceIdsForPack(userId, MerchantFeaturePacks.FIELD))
                .thenReturn(Set.of("CAB-001"));
        UserInfo user = new UserInfo();
        user.setUserId(userId);
        user.setWxMerchantOpenId("ox-demo");
        when(userInfoRepository.findById(userId)).thenReturn(Optional.of(user));
        lenient().when(notifyLogRepository.findFirstByUserIdAndDigestAndSentAtAfter(
                eq(userId), anyString(), any())).thenReturn(Optional.empty());
        lenient().when(weChatMiniAppProperties.subscribeTemplateId()).thenReturn("tpl-1");
        lenient().when(weChatMiniAppProperties.resolveNotifyPage()).thenReturn("pages/alerts/alerts");
    }

    private void stubSmsConfig() {
        when(systemConfigService.getBoolean(
                SystemConfigService.MERCHANT_INCIDENT_SMS_ENABLED, true)).thenReturn(true);
        when(systemConfigService.getInt(
                SystemConfigService.MERCHANT_INCIDENT_SMS_FALLBACK_MINUTES, 45)).thenReturn(45);
        when(systemConfigService.getInt(
                SystemConfigService.MERCHANT_INCIDENT_SMS_INTERVAL_MINUTES, 120)).thenReturn(120);
        when(systemConfigService.getInt(
                SystemConfigService.MERCHANT_INCIDENT_SMS_MAX_PER_INCIDENT, 2)).thenReturn(2);
        when(systemConfigService.getValue(
                SystemConfigService.MERCHANT_INCIDENT_SMS_TEMPLATE_CODE, ""))
                .thenReturn("SMS_INCIDENT");
    }
}
