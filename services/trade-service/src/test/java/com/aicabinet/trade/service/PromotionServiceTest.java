package com.aicabinet.trade.service;

import com.aicabinet.common.dto.CreatePromotionRequest;
import com.aicabinet.trade.domain.PromotionActivity;
import com.aicabinet.trade.mapper.PromotionActivityMapper;
import com.aicabinet.trade.mapper.PromotionPlacementMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PromotionServiceTest {

    @Mock private PromotionActivityMapper repository;
    @Mock private PromotionPlacementMapper placementRepository;
    @Mock private DistributedLockService distributedLockService;
    private PromotionService promotionService;

    @BeforeEach
    void setUp() {
        promotionService = new PromotionService(repository, distributedLockService,
                new PromotionActivityValidator(new ObjectMapper(), placementRepository), org.mockito.Mockito.mock(com.aicabinet.trade.service.AdminAuditService.class), null);
        org.springframework.test.util.ReflectionTestUtils.setField(promotionService, "self", promotionService);
        lenient().when(distributedLockService.tryLock(anyString(), eq(60L), eq(5L))).thenReturn(true);
    }

    @Test
    void create_shouldSaveAndReturn() {
        var req = new CreatePromotionRequest(
                "国庆活动", "FULL_REDUCE",
                Instant.now(), Instant.now().plus(7, ChronoUnit.DAYS),
                1000000L, 1, "ALL", "{\"threshold\":1000,\"discount\":200}", "测试活动",
                null, null, null);
        when(repository.save(any())).thenAnswer(i -> {
            var a = (PromotionActivity) i.getArgument(0);
            a.setActivityId(1L);
            return a;
        });

        var result = promotionService.create(9001L, req);

        assertEquals("国庆活动", result.activityName());
        assertEquals("FULL_REDUCE", result.activityType());
        assertEquals("DRAFT", result.status());
        assertEquals(1000000L, result.budgetCents());
        verify(repository, times(1)).save(any());
    }

    @Test
    void launch_shouldSetActive() {
        var activity = new PromotionActivity();
        activity.setActivityId(1L);
        // MA-085：launch 走 validateForLaunch→validateForSave，类型现在必须在字典 promotion_type 闭集内
        // （DB 列 activity_type 本就是 NOT NULL，空类型从来存不进真库）
        activity.setActivityName("国庆活动");
        activity.setActivityType("FULL_REDUCE");
        activity.setStatus("DRAFT");
        when(repository.findByIdForUpdate(1L)).thenReturn(Optional.of(activity));
        when(repository.save(any())).thenAnswer(i -> i.getArgument(0));

        var result = promotionService.launch(9001L, 1L);

        assertEquals("ACTIVE", result.status());
    }

    @Test
    void stop_shouldSetStopped() {
        var activity = new PromotionActivity();
        activity.setActivityId(1L);
        activity.setStatus("ACTIVE");
        when(repository.findByIdForUpdate(1L)).thenReturn(Optional.of(activity));
        when(repository.save(any())).thenAnswer(i -> i.getArgument(0));

        var result = promotionService.stop(9001L, 1L);

        assertEquals("STOPPED", result.status());
    }

    @Test
    void updateStatus_shouldThrow_whenNotFound() {
        when(repository.findByIdForUpdate(999L)).thenReturn(Optional.empty());
        assertThrows(ResponseStatusException.class,
                () -> promotionService.updateStatus(9001L, 999L, "ACTIVE"));
    }

    @Test
    void reserveBudgetOnClaim_shouldIncrementUsedCents() {
        var activity = new PromotionActivity();
        activity.setActivityId(1L);
        activity.setStatus("ACTIVE");
        activity.setBudgetCents(1000L);
        activity.setUsedCents(200L);
        when(repository.findByIdForUpdate(1L)).thenReturn(Optional.of(activity));
        when(repository.save(any())).thenAnswer(i -> i.getArgument(0));

        promotionService.reserveBudgetOnClaim(1L, 300);

        assertEquals(500L, activity.getUsedCents());
    }

    @Test
    void reserveBudgetOnClaim_shouldRejectWhenOverBudget() {
        var activity = new PromotionActivity();
        activity.setActivityId(1L);
        activity.setBudgetCents(1000L);
        activity.setUsedCents(900L);
        when(repository.findByIdForUpdate(1L)).thenReturn(Optional.of(activity));

        assertThrows(ResponseStatusException.class,
                () -> promotionService.reserveBudgetOnClaim(1L, 200));
    }

    @Test
    void releaseBudget_shouldNotGoBelowZero() {
        var activity = new PromotionActivity();
        activity.setActivityId(1L);
        activity.setUsedCents(100L);
        when(repository.findByIdForUpdate(1L)).thenReturn(Optional.of(activity));
        when(repository.save(any())).thenAnswer(i -> i.getArgument(0));

        promotionService.releaseBudget(1L, 200);

        assertEquals(0L, activity.getUsedCents());
    }

    @Test
    void listActive_shouldReturnOnlyActive() {
        var draft = new PromotionActivity();
        draft.setActivityId(1L);
        draft.setStatus("DRAFT");

        var active = new PromotionActivity();
        active.setActivityId(2L);
        active.setStatus("ACTIVE");

        when(repository.findByStatus("ACTIVE")).thenReturn(List.of(active));

        var result = promotionService.listActive();

        assertEquals(1, result.size());
        assertEquals("ACTIVE", result.get(0).status());
    }

    /** M23：PERCENT_OFF 无面额时按面额估算预留（rate×100 分 = 每百元消费），与核销口径一致。 */
    @Test
    void budgetReserveCents_percentOffWithoutDenomination_reservesRateEstimate() {
        var percentOff = new com.aicabinet.trade.domain.CouponDefinition();
        percentOff.setCouponType("PERCENT_OFF");
        percentOff.setDenominationCents(0);
        percentOff.setDiscountPercent(15);
        assertEquals(1500, PromotionService.budgetReserveCents(percentOff));

        var amountOff = new com.aicabinet.trade.domain.CouponDefinition();
        amountOff.setCouponType("AMOUNT_OFF");
        amountOff.setDenominationCents(300);
        assertEquals(300, PromotionService.budgetReserveCents(amountOff));

        assertEquals(0, PromotionService.budgetReserveCents(null));
    }

    // ── MA-085：预算与类型的写侧闸 ─────────────────────────────────────────────
    @Test
    void create_negativeBudget_rejectedBecauseReserveGuardWouldFailOpen() {
        // 负预算让 reserveBudget 的「budget > 0」整体跳过 ⇒ used_cents 无上限推进，资金闸形同虚设
        var req = new CreatePromotionRequest("负预算", "FULL_REDUCE", null, null, -1L, 1, "ALL",
                "{}", null, null, null, null);
        org.springframework.web.server.ResponseStatusException ex =
                assertThrows(org.springframework.web.server.ResponseStatusException.class,
                        () -> promotionService.create(9001L, req));
        assertEquals(org.springframework.http.HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertTrue(ex.getReason().contains("budgetCents"), ex.getReason());
        verify(repository, never()).save(any());
    }

    @Test
    void create_zeroBudgetIsStillAllowedBecauseZeroMeansUnlimited() {
        var req = new CreatePromotionRequest("不限额", "FULL_REDUCE", null, null, 0L, 1, "ALL",
                "{}", null, null, null, null);
        when(repository.save(any())).thenAnswer(i -> i.getArgument(0));
        assertEquals(0L, promotionService.create(9001L, req).budgetCents());
    }

    /**
     * R20-13：折扣类活动的 budget_cents 是死旋钮（只有发券/退券会读写它），
     * 后台却把它当「封顶」展示 ⇒ 写入侧按 0 收敛，避免运营以为折扣有预算上限。
     */
    @Test
    void create_skuActivity_dropsBudget() {
        var req = new CreatePromotionRequest("立减", "SKU_REDUCE",
                Instant.now(), Instant.now().plus(7, ChronoUnit.DAYS),
                500000L, 1, "ALL", "{\"skuIds\":[\"SKU-1\"]}", null, 300, null, null);
        when(repository.save(any())).thenAnswer(i -> i.getArgument(0));

        assertEquals(0L, promotionService.create(9001L, req).budgetCents(),
                "折扣类活动不吃预算，落库必须为 0");
    }

    /** 券类活动照旧保留预算（发券占预算/退券释放是真实存在的闸）。 */
    @Test
    void create_couponActivity_keepsBudget() {
        var req = new CreatePromotionRequest("满减券活动", "FULL_REDUCE",
                Instant.now(), Instant.now().plus(7, ChronoUnit.DAYS),
                500000L, 1, "ALL", "{}", null, null, null, null);
        when(repository.save(any())).thenAnswer(i -> i.getArgument(0));

        assertEquals(500000L, promotionService.create(9001L, req).budgetCents());
    }

    @Test
    void create_lowercaseActivityType_isNormalizedForMapperInFilter() {
        // 判定侧多处 equalsIgnoreCase 看着没事，但 PromotionActivityMapper:30 的定价筛选是
        // activity_type IN ('SKU_REDUCE',...) ⇒ 存小写会让该活动静默退出定价面
        var req = new CreatePromotionRequest("小写类型", " full_reduce ", null, null, 100L, 1, "ALL",
                "{}", null, null, null, null);
        when(repository.save(any())).thenAnswer(i -> i.getArgument(0));
        assertEquals("FULL_REDUCE", promotionService.create(9001L, req).activityType());
    }

    @Test
    void create_blankActivityType_rejected() {
        var req = new CreatePromotionRequest("空类型", "  ", null, null, 100L, 1, "ALL",
                "{}", null, null, null, null);
        assertTrue(assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> promotionService.create(9001L, req)).getReason().contains("activityType"));
    }
}
