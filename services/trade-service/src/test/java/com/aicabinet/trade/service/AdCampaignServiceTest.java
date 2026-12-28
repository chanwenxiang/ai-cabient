package com.aicabinet.trade.service;

import com.aicabinet.common.dto.ScreenContentDto;
import com.aicabinet.trade.domain.AdCampaign;
import com.aicabinet.trade.domain.AdCampaignDevice;
import com.aicabinet.trade.domain.AdCampaignItem;
import com.aicabinet.trade.domain.AdPlayEvent;
import com.aicabinet.trade.domain.MediaAsset;
import com.aicabinet.trade.mapper.AdCampaignDeviceMapper;
import com.aicabinet.trade.mapper.AdCampaignItemMapper;
import com.aicabinet.trade.mapper.AdCampaignMapper;
import com.aicabinet.trade.mapper.AdPlayEventMapper;
import com.aicabinet.trade.mapper.MediaAssetMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.aicabinet.trade.service.AdPlayEventDeduplicator.PlayEventKey;
import org.mockito.ArgumentCaptor;
import static org.junit.jupiter.api.Assertions.assertNull;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AdCampaignServiceTest {

    @Mock private AdCampaignMapper campaignRepository;
    @Mock private AdCampaignItemMapper itemRepository;
    @Mock private AdCampaignDeviceMapper deviceRepository;
    @Mock private MediaAssetMapper assetRepository;
    @Mock private AdminAuditService auditService;
    @Mock private AdPlayEventMapper playEventRepository;
    @Mock private DistributedLockService distributedLockService;
    @Mock private MerchantScopeService merchantScopeService;

    private AdCampaignService service;

    @BeforeEach
    void setUp() {
        org.mockito.Mockito.lenient().when(distributedLockService.tryLock(
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.anyLong())).thenReturn(true);
        // 存量用例按全局域运营跑；非全局域用例显式 stub isGlobalScope=false + 设备子集闸
        org.mockito.Mockito.lenient().when(merchantScopeService.isGlobalScope(
                org.mockito.ArgumentMatchers.anyLong())).thenReturn(true);
        // 打点/上线校验素材归属与可用性：默认计划含素材 100/101 且在用
        AdCampaignItem item100 = new AdCampaignItem();
        item100.setAssetId(100L);
        AdCampaignItem item101 = new AdCampaignItem();
        item101.setAssetId(101L);
        org.mockito.Mockito.lenient().when(itemRepository.findByCampaignId(anyLong()))
                .thenReturn(List.of(item100, item101));
        org.mockito.Mockito.lenient().when(assetRepository.findAllById(org.mockito.ArgumentMatchers.anyList()))
                .thenReturn(List.of(activeImage(100L), activeImage(101L)));
        service = new AdCampaignService(campaignRepository, itemRepository, deviceRepository,
                assetRepository, auditService, playEventRepository, distributedLockService,
                new AdPlayEventDeduplicator(), merchantScopeService);
    }

    private static AdCampaign campaign(Long id, String status, String scope) {
        AdCampaign c = new AdCampaign();
        c.setCampaignId(id);
        c.setName("C" + id);
        c.setStatus(status);
        c.setDeviceScope(scope);
        c.setCreatedAt(Instant.now());
        return c;
    }

    @Test
    void screenContent_shouldReturnRunningAllScopeCampaign() {
        AdCampaign campaign = campaign(1L, "RUNNING", "ALL");
        when(campaignRepository.findRunningInWindow(any())).thenReturn(List.of(campaign));
        AdCampaignItem item = new AdCampaignItem();
        item.setItemId(10L);
        item.setCampaignId(1L);
        item.setAssetId(100L);
        item.setSortOrder(0);
        when(itemRepository.findByCampaignId(1L)).thenReturn(List.of(item));
        MediaAsset asset = new MediaAsset();
        asset.setAssetId(100L);
        asset.setTitle("可乐广告");
        asset.setAssetType("IMAGE");
        asset.setStorageUri("minio://bucket/ad/a.png");
        asset.setDurationSeconds(10);
        asset.setStatus("ACTIVE");
        // N+1 修复后素材走批量预取（findAllById），单条 findById 不再被调用
        when(assetRepository.findAllById(List.of(100L))).thenReturn(List.of(asset));

        ScreenContentDto out = service.screenContent("CAB-001");

        assertEquals(1L, out.campaignId());
        assertEquals(1, out.items().size());
        assertEquals("可乐广告", out.items().get(0).title());
        assertEquals("minio://bucket/ad/a.png", out.items().get(0).storageUri());
        assertEquals("/api/v2/media/ad-assets/100", out.items().get(0).playUrl());
        // 锁 N+1 回归：同一计划的素材只批量取一次（逐条 findById 会随条目数放大查询）
        verify(assetRepository, times(1)).findAllById(List.of(100L));
    }

    @Test
    void screenContent_shouldMatchSpecificDeviceOnly() {
        AdCampaign campaign = campaign(2L, "RUNNING", "SPECIFIC");
        when(campaignRepository.findRunningInWindow(any())).thenReturn(List.of(campaign));
        AdCampaignDevice row = new AdCampaignDevice();
        row.setCampaignId(2L);
        row.setDeviceId("CAB-001");
        when(deviceRepository.findByCampaignId(2L)).thenReturn(List.of(row));
        AdCampaignItem item = new AdCampaignItem();
        item.setCampaignId(2L);
        item.setAssetId(101L);
        item.setSortOrder(0);
        when(itemRepository.findByCampaignId(2L)).thenReturn(List.of(item));
        MediaAsset asset = new MediaAsset();
        asset.setAssetId(101L);
        asset.setTitle("定向广告");
        asset.setAssetType("IMAGE");
        asset.setStorageUri("minio://bucket/ad/b.png");
        asset.setStatus("ACTIVE");
        when(assetRepository.findAllById(List.of(101L))).thenReturn(List.of(asset));

        assertEquals(1, service.screenContent("CAB-001").items().size());
        // 未选中的设备不命中该投放
        ScreenContentDto other = service.screenContent("CAB-002");
        assertEquals(0, other.items().size());
    }

    @Test
    void screenContent_shouldIgnoreStoppedOrInactiveAssets() {
        when(campaignRepository.findRunningInWindow(any())).thenReturn(List.of());
        ScreenContentDto out = service.screenContent("CAB-001");
        assertTrue(out.items().isEmpty());
    }

    @Test
    void recordPlayEvent_shouldRejectWhenCampaignNotRunning() {
        when(campaignRepository.findById(1L)).thenReturn(Optional.of(campaign(1L, "STOPPED", "ALL")));

        service.recordPlayEvent("CAB-001", 1L, 100L, "IMPRESSION");

        verify(playEventRepository, never()).insert(any(AdPlayEvent.class));
    }

    @Test
    void recordPlayEvent_shouldRejectWhenDeviceOutOfScope() {
        when(campaignRepository.findById(2L)).thenReturn(Optional.of(campaign(2L, "RUNNING", "SPECIFIC")));
        AdCampaignDevice row = new AdCampaignDevice();
        row.setCampaignId(2L);
        row.setDeviceId("CAB-001");
        when(deviceRepository.findByCampaignId(2L)).thenReturn(List.of(row));

        // 未在投放范围内的设备上报：静默丢弃（不抛 4xx，防接口探测）
        service.recordPlayEvent("CAB-002", 2L, 100L, "IMPRESSION");

        verify(playEventRepository, never()).insert(any(AdPlayEvent.class));
    }

    @Test
    void recordPlayEvent_shouldRecordForDeviceInScope() {
        when(campaignRepository.findById(2L)).thenReturn(Optional.of(campaign(2L, "RUNNING", "SPECIFIC")));
        AdCampaignDevice row = new AdCampaignDevice();
        row.setCampaignId(2L);
        row.setDeviceId("CAB-001");
        when(deviceRepository.findByCampaignId(2L)).thenReturn(List.of(row));

        service.recordPlayEvent("cab-001", 2L, 100L, "COMPLETE");

        verify(playEventRepository).insert(any(AdPlayEvent.class));
    }

    @Test
    void recordPlayEvent_allScopeAcceptsAnyDevice() {
        when(campaignRepository.findById(3L)).thenReturn(Optional.of(campaign(3L, "RUNNING", "ALL")));

        service.recordPlayEvent("CAB-XYZ", 3L, 100L, "IMPRESSION");

        verify(playEventRepository).insert(any(AdPlayEvent.class));
    }

    // ── MA-150（A 档）：小程序侧上报按人归因 ──────────────────────────────────
    //
    // 改前的缺陷：这条口不取登录主体（device_id 是唯一维度），⇒ 任何登录用户都能给任意**已存在**的
    // 柜机造曝光，且「换 deviceId」正好绕开 60s 去重窗口。下面四条把「归因 + 按人去重」钉住。

    @Test
    void recordPlayEvent_attributed_writesUserAndBannerPosition_andKeepsDeviceId() {
        when(campaignRepository.findById(3L)).thenReturn(Optional.of(campaign(3L, "RUNNING", "ALL")));

        service.recordPlayEvent("CAB-001", 3L, 100L, "IMPRESSION", 55L);

        ArgumentCaptor<AdPlayEvent> captor = ArgumentCaptor.forClass(AdPlayEvent.class);
        verify(playEventRepository).insert(captor.capture());
        assertEquals(Long.valueOf(55L), captor.getValue().getUserId());
        assertEquals("BANNER", captor.getValue().getPosition(),
                "必须带位置，否则批次 T 的按位置报表会把这条落到 UNKNOWN 桶");
        assertEquals("CAB-001", captor.getValue().getDeviceId(), "柜机维度要留着——按柜 ROI 靠它");
    }

    @Test
    void recordPlayEvent_attributed_dedupesByPersonAcrossDevices() {
        when(campaignRepository.findById(3L)).thenReturn(Optional.of(campaign(3L, "RUNNING", "ALL")));

        service.recordPlayEvent("CAB-001", 3L, 100L, "IMPRESSION", 55L);
        // 同一个人换柜机号：改前会各记一行（换 deviceId 即绕开窗口），现在必须被吞
        service.recordPlayEvent("CAB-002", 3L, 100L, "IMPRESSION", 55L);

        verify(playEventRepository, times(1)).insert(any(AdPlayEvent.class));
    }

    @Test
    void recordPlayEvent_attributed_differentUsersEachCounted() {
        when(campaignRepository.findById(3L)).thenReturn(Optional.of(campaign(3L, "RUNNING", "ALL")));

        service.recordPlayEvent("CAB-001", 3L, 100L, "IMPRESSION", 55L);
        service.recordPlayEvent("CAB-001", 3L, 100L, "IMPRESSION", 56L);

        verify(playEventRepository, times(2)).insert(any(AdPlayEvent.class));
    }

    @Test
    void recordPlayEvent_attributedWithoutDevice_specificScopeDropped_allScopeCounted() {
        // SPECIFIC 无柜码无法证明在范围内：丢弃（此前放行，定向计划可被任意用户刷量）
        when(campaignRepository.findById(2L)).thenReturn(Optional.of(campaign(2L, "RUNNING", "SPECIFIC")));
        service.recordPlayEvent(null, 2L, 100L, "CLICK", 55L);
        verify(playEventRepository, never()).insert(any(AdPlayEvent.class));

        // ALL 计划无柜码仍计，且不写伪装柜机号
        when(campaignRepository.findById(3L)).thenReturn(Optional.of(campaign(3L, "RUNNING", "ALL")));
        service.recordPlayEvent(null, 3L, 100L, "CLICK", 55L);
        ArgumentCaptor<AdPlayEvent> captor = ArgumentCaptor.forClass(AdPlayEvent.class);
        verify(playEventRepository).insert(captor.capture());
        assertNull(captor.getValue().getDeviceId());
        assertEquals(Long.valueOf(55L), captor.getValue().getUserId());
    }

    @Test
    void recordPlayEvent_legacyOverload_keepsDeviceOnlySemantics() {
        // 设备凭据口（/internal/v1/…，无登录主体）：device_id 照记，user_id/position 留 NULL，
        // 去重键逐字保持历史格式（键格式一变，60s 窗口内的在途键会失效）
        when(campaignRepository.findById(3L)).thenReturn(Optional.of(campaign(3L, "RUNNING", "ALL")));

        service.recordPlayEvent("CAB-SCREEN", 3L, 100L, "IMPRESSION");

        ArgumentCaptor<AdPlayEvent> captor = ArgumentCaptor.forClass(AdPlayEvent.class);
        verify(playEventRepository).insert(captor.capture());
        assertNull(captor.getValue().getUserId());
        assertNull(captor.getValue().getPosition());
        assertEquals("CAB-SCREEN", captor.getValue().getDeviceId());
    }

    // ── 服务端去重（docs/AD_MONETIZATION_DESIGN.md §10 第 2 条）────────────────────
    //
    // 客户端去重（`impressed` / `completeTimers`）可被改包或脚本绕过，服务端是最后一道。
    // 🔴 每条都**同时**断言「该记的仍然记」——只断言 never/次数会漏掉「整块功能坏掉」的假绿。

    @Test
    void recordPlayEvent_dedupesSameEventWithinWindow() {
        when(campaignRepository.findById(3L)).thenReturn(Optional.of(campaign(3L, "RUNNING", "ALL")));

        service.recordPlayEvent("CAB-DUP", 3L, 100L, "IMPRESSION");
        service.recordPlayEvent("CAB-DUP", 3L, 100L, "IMPRESSION");
        // 空白与 eventType 大小写被归一 ⇒ 同一组合只记一次；
        // deviceId 大小写敏感（与 device_info 原样一致，旧版强转 toUpperCase 会把小写柜机转没）
        service.recordPlayEvent(" CAB-DUP ", 3L, 100L, " impression ");

        verify(playEventRepository, times(1)).insert(any(AdPlayEvent.class));
    }

    @Test
    void recordPlayEvent_caseDistinctDevicesCountSeparately() {
        when(campaignRepository.findById(3L)).thenReturn(Optional.of(campaign(3L, "RUNNING", "ALL")));

        service.recordPlayEvent("CAB-DUP", 3L, 100L, "IMPRESSION");
        service.recordPlayEvent("cab-dup", 3L, 100L, "IMPRESSION");

        // 大小写不同 = 两台不同柜机，各自计入（deviceId 大小写敏感契约）
        verify(playEventRepository, times(2)).insert(any(AdPlayEvent.class));
    }

    @Test
    void recordPlayEvent_keepsDistinctCombinations() {
        when(campaignRepository.findById(3L)).thenReturn(Optional.of(campaign(3L, "RUNNING", "ALL")));

        service.recordPlayEvent("CAB-K1", 3L, 100L, "IMPRESSION");
        service.recordPlayEvent("CAB-K1", 3L, 101L, "IMPRESSION"); // 换素材
        service.recordPlayEvent("CAB-K1", 3L, 100L, "COMPLETE");   // 换事件类型
        service.recordPlayEvent("CAB-K2", 3L, 100L, "IMPRESSION"); // 换设备

        verify(playEventRepository, times(4)).insert(any(AdPlayEvent.class));
    }

    @Test
    void recordPlayEvent_releasesSlotWhenInsertFails() {
        when(campaignRepository.findById(3L)).thenReturn(Optional.of(campaign(3L, "RUNNING", "ALL")));
        // 🔴 `insert` 返回 int（MyBatis-Plus BaseMapper），不是 void ⇒ 第二次不能写 doNothing()
        doThrow(new IllegalStateException("db down"))
                .doReturn(1)
                .when(playEventRepository).insert(any(AdPlayEvent.class));

        assertThrows(IllegalStateException.class,
                () -> service.recordPlayEvent("CAB-RL", 3L, 100L, "CLICK"));
        // 落库失败必须归还资格 ⇒ 同窗口内重试仍能落库（否则一次 DB 抖动就永久吞掉这次曝光）
        service.recordPlayEvent("CAB-RL", 3L, 100L, "CLICK");

        verify(playEventRepository, times(2)).insert(any(AdPlayEvent.class));
    }

    @Test
    void screenContent_skipsMiniProgramChannel() {
        AdCampaign campaign = campaign(9L, "RUNNING", "ALL");
        campaign.setChannel(AdCampaignService.CHANNEL_MINI_PROGRAM);
        when(campaignRepository.findRunningInWindow(any())).thenReturn(List.of(campaign));

        ScreenContentDto out = service.screenContent("CAB-001");

        assertEquals(null, out.campaignId(), "小程序渠道广告不得上柜机屏（V296/P3-6）");
        assertEquals(0, out.items().size());
    }

    @Test
    void upsert_rejectsUnknownChannel() {
        when(assetRepository.findAllById(List.of(100L))).thenReturn(List.of(activeImage(100L)));
        var request = new com.aicabinet.common.dto.UpsertAdCampaignRequest(
                "x", "ALL", "TV", null, null, null, List.of(100L), null);

        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> service.upsert(1L, null, request));
    }

    @Test
    void listMiniProgramBanners_picksFirstActiveImage_skipsCabinetChannel() {
        AdCampaign mp = campaign(7L, "RUNNING", "ALL");
        mp.setChannel(AdCampaignService.CHANNEL_MINI_PROGRAM);
        mp.setLinkUrl("/pages/coupons/coupons");
        AdCampaign cabinet = campaign(8L, "RUNNING", "ALL"); // 柜机屏渠道，不得混入
        when(campaignRepository.findRunningInWindow(any())).thenReturn(List.of(mp, cabinet));
        AdCampaignItem item = new AdCampaignItem();
        item.setItemId(70L);
        item.setCampaignId(7L);
        item.setAssetId(700L);
        item.setSortOrder(0);
        when(itemRepository.findByCampaignId(7L)).thenReturn(List.of(item));
        when(assetRepository.findAllById(List.of(700L))).thenReturn(List.of(activeImage(700L)));

        var banners = service.listMiniProgramBanners(5, null);

        assertEquals(1, banners.size());
        assertEquals(7L, banners.get(0).campaignId());
        assertEquals(700L, banners.get(0).assetId());
        assertEquals("/pages/coupons/coupons", banners.get(0).linkUrl());
    }

    @Test
    void listMiniProgramBanners_specificScopeRequiresDeviceContext() {
        AdCampaign scoped = campaign(6L, "RUNNING", "SPECIFIC");
        scoped.setChannel(AdCampaignService.CHANNEL_MINI_PROGRAM);
        when(campaignRepository.findRunningInWindow(any())).thenReturn(List.of(scoped));
        when(deviceRepository.findByCampaignId(6L)).thenReturn(List.of(deviceOf("CAB-IN")));
        AdCampaignItem item = new AdCampaignItem();
        item.setItemId(60L);
        item.setCampaignId(6L);
        item.setAssetId(600L);
        item.setSortOrder(0);
        when(itemRepository.findByCampaignId(6L)).thenReturn(List.of(item));
        when(assetRepository.findAllById(List.of(600L))).thenReturn(List.of(activeImage(600L)));

        // 无柜码上下文（落地页）→ SPECIFIC 不出
        assertEquals(0, service.listMiniProgramBanners(5, null).size());
        // 柜码不在投放范围 → 不出
        assertEquals(0, service.listMiniProgramBanners(5, "CAB-OUT").size());
        // 柜码在投放范围 → 出
        var banners = service.listMiniProgramBanners(5, "cab-in");
        assertEquals(1, banners.size());
        assertEquals(6L, banners.get(0).campaignId());
    }

    private static AdCampaignDevice deviceOf(String deviceId) {
        AdCampaignDevice d = new AdCampaignDevice();
        d.setDeviceId(deviceId);
        return d;
    }

    @Test
    void recordPlayEvent_miniProgramSpecificScopeStillChecked() {
        AdCampaign campaign = campaign(5L, "RUNNING", "SPECIFIC");
        campaign.setChannel(AdCampaignService.CHANNEL_MINI_PROGRAM);
        when(campaignRepository.findById(5L)).thenReturn(Optional.of(campaign));
        when(deviceRepository.findByCampaignId(5L)).thenReturn(List.of(deviceOf("CAB-IN")));

        // 范围外柜码上报丢弃（此前小程序渠道整段跳过校验）
        service.recordPlayEvent("CAB-OUT", 5L, 100L, "IMPRESSION", 55L);
        verify(playEventRepository, never()).insert(any(AdPlayEvent.class));
        // 范围内照常计
        service.recordPlayEvent("CAB-IN", 5L, 100L, "IMPRESSION", 55L);
        verify(playEventRepository, times(1)).insert(any(AdPlayEvent.class));
    }

    private static MediaAsset activeImage(long assetId) {
        MediaAsset asset = new MediaAsset();
        asset.setAssetId(assetId);
        asset.setTitle("A" + assetId);
        asset.setAssetType("IMAGE");
        asset.setStorageUri("minio://bucket/ad/" + assetId + ".png");
        asset.setDurationSeconds(10);
        asset.setStatus("ACTIVE");
        return asset;
    }


    // ── 批次 S：展示位打点（弹窗位此前完全没有打点）────────────────────────
    @Test
    void recordPlacementEvent_shouldAttributeToUserAndPosition_notDevice() {
        service.recordPlacementEvent(7L, "POPUP_BEFORE_OPEN", 55L, null, null, "impression");

        ArgumentCaptor<AdPlayEvent> cap = ArgumentCaptor.forClass(AdPlayEvent.class);
        verify(playEventRepository).insert(cap.capture());
        AdPlayEvent ev = cap.getValue();
        assertEquals(7L, ev.getUserId());
        assertEquals("POPUP_BEFORE_OPEN", ev.getPosition());
        assertEquals(55L, ev.getActivityId());
        assertEquals("IMPRESSION", ev.getEventType());
        // 🔴 小程序流量不再伪装成柜机号（此前是 MP-U{userId} 塞进 device_id）
        assertNull(ev.getDeviceId());
    }

    @Test
    void recordPlacementEvent_dedupsPerUser_notPerDevice() {
        service.recordPlacementEvent(7L, "POPUP_AFTER_CLOSE", 55L, null, 9L, "IMPRESSION");
        service.recordPlacementEvent(7L, "POPUP_AFTER_CLOSE", 55L, null, 9L, "IMPRESSION");
        verify(playEventRepository, times(1)).insert(any(AdPlayEvent.class));

        // 换一个人报同一位置同一活动 ⇒ 必须各算一次（按设备号去重时会被互相吞掉）
        service.recordPlacementEvent(8L, "POPUP_AFTER_CLOSE", 55L, null, 9L, "IMPRESSION");
        verify(playEventRepository, times(2)).insert(any(AdPlayEvent.class));
    }

    @Test
    void recordPlacementEvent_sameUserDifferentPosition_isNotDeduped() {
        service.recordPlacementEvent(7L, "POPUP_BEFORE_OPEN", 55L, null, 9L, "IMPRESSION");
        service.recordPlacementEvent(7L, "POPUP_AFTER_CLOSE", 55L, null, 9L, "IMPRESSION");
        verify(playEventRepository, times(2)).insert(any(AdPlayEvent.class));
    }

    @Test
    void upsert_rejectsUnknownDeviceScope() {
        // 拼写错误的 SPECIFIC 此前落库后按全设备下发；白名单外一律 400 且不落库
        var request = new com.aicabinet.common.dto.UpsertAdCampaignRequest(
                "x", "SPECIFC", "CABINET_SCREEN", null, null, null, List.of(100L), List.of("CAB-001"));

        var e = assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> service.upsert(1L, null, request));
        assertEquals(org.springframework.http.HttpStatus.BAD_REQUEST, e.getStatusCode());
        verify(campaignRepository, never()).insert(any(AdCampaign.class));
    }

    @Test
    void screenContent_invalidStoredScope_failClosedNotAllDevices() {
        AdCampaign campaign = campaign(11L, "RUNNING", "SPECIFC");
        when(campaignRepository.findRunningInWindow(any())).thenReturn(List.of(campaign));

        ScreenContentDto out = service.screenContent("CAB-001");

        assertEquals(null, out.campaignId());
        assertEquals(0, out.items().size());
    }

    @Test
    void listMiniProgramBanners_invalidStoredScope_failClosed() {
        AdCampaign campaign = campaign(12L, "RUNNING", "EVERYWHERE");
        campaign.setChannel(AdCampaignService.CHANNEL_MINI_PROGRAM);
        when(campaignRepository.findRunningInWindow(any())).thenReturn(List.of(campaign));

        assertEquals(0, service.listMiniProgramBanners(5, "CAB-001").size());
    }

    @Test
    void recordPlayEvent_invalidStoredScope_dropped() {
        when(campaignRepository.findById(13L))
                .thenReturn(Optional.of(campaign(13L, "RUNNING", "SPECIFC")));

        service.recordPlayEvent("CAB-001", 13L, 100L, "IMPRESSION");

        verify(playEventRepository, never()).insert(any(AdPlayEvent.class));
    }

    // ── P1 广告投放域绕过：ALL 空清单 / 既有 ALL 计划操作 ─────────────────────

    private void stubNonGlobal(long operatorId) {
        when(merchantScopeService.isGlobalScope(operatorId)).thenReturn(false);
    }

    @Test
    void upsert_nonGlobalAllScopeEmptyDevices_rejected403BeforeInsert() {
        stubNonGlobal(99L);
        var request = new com.aicabinet.common.dto.UpsertAdCampaignRequest(
                "x", "ALL", "CABINET_SCREEN", null, null, null, List.of(100L), List.of());

        var e = assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> service.upsert(99L, null, request));
        assertEquals(org.springframework.http.HttpStatus.FORBIDDEN, e.getStatusCode());
        verify(campaignRepository, never()).insert(any(AdCampaign.class));
    }

    @Test
    void upsert_nonGlobalSpecificInScope_succeeds() {
        stubNonGlobal(99L);
        when(assetRepository.findAllById(List.of(100L))).thenReturn(List.of(activeImage(100L)));
        when(campaignRepository.insert(any(AdCampaign.class))).thenAnswer(inv -> {
            inv.getArgument(0, AdCampaign.class).setCampaignId(21L);
            return 1;
        });
        when(itemRepository.findByCampaignId(21L)).thenReturn(List.of());
        when(deviceRepository.findByCampaignId(21L)).thenReturn(List.of(deviceOf("CAB-IN")));
        var request = new com.aicabinet.common.dto.UpsertAdCampaignRequest(
                "x", "SPECIFIC", "CABINET_SCREEN", null, null, null,
                List.of(100L), List.of(" CAB-IN ", "CAB-IN"));

        var dto = service.upsert(99L, null, request);

        assertEquals(21L, dto.campaignId());
        verify(merchantScopeService).requireDeviceAccess(99L, "CAB-IN");
    }

    @Test
    void launchStopDelete_nonGlobalAllCampaign_rejected403() {
        stubNonGlobal(99L);
        when(campaignRepository.findByIdForUpdate(31L))
                .thenReturn(Optional.of(campaign(31L, "DRAFT", "ALL")));
        when(campaignRepository.findByIdForUpdate(32L))
                .thenReturn(Optional.of(campaign(32L, "RUNNING", "ALL")));
        when(campaignRepository.findByIdForUpdate(33L))
                .thenReturn(Optional.of(campaign(33L, "STOPPED", "ALL")));

        assertEquals(org.springframework.http.HttpStatus.FORBIDDEN,
                assertThrows(org.springframework.web.server.ResponseStatusException.class,
                        () -> service.launch(99L, 31L)).getStatusCode());
        assertEquals(org.springframework.http.HttpStatus.FORBIDDEN,
                assertThrows(org.springframework.web.server.ResponseStatusException.class,
                        () -> service.stop(99L, 32L)).getStatusCode());
        assertEquals(org.springframework.http.HttpStatus.FORBIDDEN,
                assertThrows(org.springframework.web.server.ResponseStatusException.class,
                        () -> service.delete(99L, 33L)).getStatusCode());
        verify(campaignRepository, never()).updateById(any(AdCampaign.class));
        verify(campaignRepository, never()).deleteById(anyLong());
    }

    @Test
    void upsert_nonGlobalEditAllCampaignToSpecific_rejected403() {
        stubNonGlobal(99L);
        when(assetRepository.findAllById(List.of(100L))).thenReturn(List.of(activeImage(100L)));
        when(campaignRepository.findByIdForUpdate(34L))
                .thenReturn(Optional.of(campaign(34L, "DRAFT", "ALL")));
        var request = new com.aicabinet.common.dto.UpsertAdCampaignRequest(
                "x", "SPECIFIC", "CABINET_SCREEN", null, null, null,
                List.of(100L), List.of("CAB-IN"));

        var e = assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> service.upsert(99L, 34L, request));
        assertEquals(org.springframework.http.HttpStatus.FORBIDDEN, e.getStatusCode());
        verify(campaignRepository, never()).updateById(any(AdCampaign.class));
    }

    @Test
    void stop_nonGlobalSpecificOutOfScopeDevice_rejected403() {
        stubNonGlobal(99L);
        when(campaignRepository.findByIdForUpdate(35L))
                .thenReturn(Optional.of(campaign(35L, "RUNNING", "SPECIFIC")));
        when(deviceRepository.findByCampaignId(35L)).thenReturn(List.of(deviceOf("CAB-OUT")));
        doThrow(new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.FORBIDDEN, "无权"))
                .when(merchantScopeService).requireDeviceAccess(99L, "CAB-OUT");

        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> service.stop(99L, 35L));
        verify(campaignRepository, never()).updateById(any(AdCampaign.class));
    }

    @Test
    void launch_nonGlobalSpecificInScope_succeeds() {
        stubNonGlobal(99L);
        AdCampaign scoped = campaign(36L, "DRAFT", "SPECIFIC");
        when(campaignRepository.findByIdForUpdate(36L)).thenReturn(Optional.of(scoped));
        when(deviceRepository.findByCampaignId(36L)).thenReturn(List.of(deviceOf("CAB-IN")));
        AdCampaignItem item = new AdCampaignItem();
        item.setCampaignId(36L);
        item.setAssetId(100L);
        when(itemRepository.findByCampaignId(36L)).thenReturn(List.of(item));

        var dto = service.launch(99L, 36L);

        assertEquals("RUNNING", dto.status());
        verify(merchantScopeService).requireDeviceAccess(99L, "CAB-IN");
    }

    @Test
    void upsert_blankDeviceScopeOrChannel_rejectedNotDefaultAll() {
        var noScope = new com.aicabinet.common.dto.UpsertAdCampaignRequest(
                "x", null, "CABINET_SCREEN", null, null, null, List.of(100L), List.of());
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> service.upsert(1L, null, noScope));
        var noChannel = new com.aicabinet.common.dto.UpsertAdCampaignRequest(
                "x", "ALL", " ", null, null, null, List.of(100L), List.of());
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> service.upsert(1L, null, noChannel));
        verify(campaignRepository, never()).insert(any(AdCampaign.class));
    }

    @Test
    void recordPlayEvent_assetNotInCampaign_dropped() {
        when(campaignRepository.findById(3L)).thenReturn(Optional.of(campaign(3L, "RUNNING", "ALL")));
        service.recordPlayEvent("CAB-001", 3L, 999L, "IMPRESSION");
        verify(playEventRepository, never()).insert(any(AdPlayEvent.class));
    }

    @Test
    void playEventKey_devicePathDedupsByDeviceAsBefore() {
        AdPlayEventDeduplicator d = new AdPlayEventDeduplicator();
        PlayEventKey k = new PlayEventKey("EG-1", null, null, 3L, 4L, "CLICK");
        assertTrue(d.tryAcquire(k));
        assertTrue(!d.tryAcquire(k),
                "设备/柜机屏侧仍按设备号去重，且 position/activity 为空时键格式必须与旧版逐字一致"
                        + "（否则 60s 窗口内的在途键会失效，等于放开一次重复上报）");
    }
}
