package com.aicabinet.trade.service;

import com.aicabinet.common.dto.CreateCouponRequest;
import com.aicabinet.common.dto.UpdateCouponRequest;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.CabinetOrderLine;
import com.aicabinet.trade.domain.CouponDefinition;
import com.aicabinet.trade.domain.UserCoupon;
import com.aicabinet.trade.mapper.CabinetOrderLineMapper;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.CouponDefinitionMapper;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.UserCouponMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class CouponServiceTest {

    @Mock private CouponDefinitionMapper definitionRepository;
    @Mock private UserCouponMapper userCouponRepository;
    @Mock private UserInfoMapper userInfoRepository;
    @Mock private CabinetOrderMapper orderRepository;
    @Mock private CabinetOrderLineMapper orderLineRepository;
    /** V319：范围判定需要柜机所属商户。 */
    @Mock private DeviceInfoMapper deviceInfoMapper;
    @Mock private MarketingLineScopeService lineScopeService;
    @Mock private DistributedLockService distributedLockService;
    @Mock private ScheduledTaskService taskService;
    @Mock private PromotionService promotionService;

    private CouponService couponService;

    @BeforeEach
    void setUp() {
        couponService = new CouponService(
                taskService, definitionRepository, userCouponRepository, userInfoRepository, orderRepository,
                orderLineRepository, distributedLockService, promotionService, deviceInfoMapper,
                lineScopeService,
                org.mockito.Mockito.mock(com.aicabinet.trade.service.AdminAuditService.class), null);
        org.springframework.test.util.ReflectionTestUtils.setField(couponService, "self", couponService);
        // V625 客服动钱守卫可选注入：fail-closed 要求单测装配，避免把未装配误当无额度限制
        CsMoneyGuardService guard = org.mockito.Mockito.mock(CsMoneyGuardService.class);
        lenient().when(guard.reserve(any())).thenReturn(CsMoneyGuardService.Permit.none());
        couponService.setCsMoneyGuardService(guard);
        lenient().when(taskService.tryBegin(anyString(), anyLong())).thenReturn(true);
        lenient().when(distributedLockService.tryLock(anyString(), anyLong(), anyLong())).thenReturn(true);
    }

    @Test
    void fullRefund_releasesActualDiscountNotCouponFaceValue() {
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-BUDGET");
        order.setCouponId(55L);
        order.setCouponDiscountCents(200);
        UserCoupon uc = new UserCoupon();
        uc.setCouponId(55L);
        uc.setCouponDefId(7L);
        uc.setStatus("USED");
        uc.setDiscountCents(200);
        CouponDefinition def = new CouponDefinition();
        def.setCouponDefId(7L);
        def.setActivityId(1L);
        def.setDenominationCents(500);
        when(userCouponRepository.findById(55L)).thenReturn(Optional.of(uc));
        when(userCouponRepository.restoreUsedToUnused(55L)).thenReturn(1);
        when(definitionRepository.findById(7L)).thenReturn(Optional.of(def));

        couponService.settleAfterFullRefund(order);

        // 恢复 UNUSED：核销时已释放「预留−实抵」，此处只补预留差额 300 使贡献回到全额预留 500；
        // 已释放的实抵 200 不再重复释放（否则可用券预算贡献归 0，再核销/过期会击穿预算）
        verify(promotionService).restoreBudgetReserve(1L, 300);
        verify(promotionService, never()).releaseBudget(anyLong(), anyInt());
        verify(promotionService, never()).releaseBudget(1L, 500);
    }

    @Test
    void partialThenFullRefund_releasesOriginalBudgetExactlyOnce() {
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-BUDGET-CHAIN");
        order.setCouponId(55L);
        order.setCouponDiscountCents(200);
        UserCoupon uc = new UserCoupon();
        uc.setCouponId(55L);
        uc.setCouponDefId(7L);
        uc.setStatus("USED");
        uc.setDiscountCents(200);
        CouponDefinition def = new CouponDefinition();
        def.setCouponDefId(7L);
        def.setActivityId(1L);
        def.setDenominationCents(500);
        when(userCouponRepository.findById(55L)).thenReturn(Optional.of(uc));
        when(definitionRepository.findById(7L)).thenReturn(Optional.of(def));
        when(userCouponRepository.restoreUsedToUnused(55L)).thenReturn(1);

        assertEquals(100, couponService.settleAfterPartialRefund(order, 1_000, 500));
        assertEquals(100, order.getCouponDiscountCents());
        assertEquals(200, uc.getDiscountCents(), "部分退不得改写核销时的预算占用");
        verify(userCouponRepository, never()).save(any());
        verify(promotionService, never()).releaseBudget(anyLong(), anyInt());

        couponService.settleAfterFullRefund(order);

        verify(promotionService).restoreBudgetReserve(1L, 300);
        verify(promotionService, never()).releaseBudget(anyLong(), anyInt());
        verify(promotionService, never()).releaseBudget(1L, 100);
        assertEquals(0, order.getCouponDiscountCents());
    }

    @Test
    void createDefinition_shouldSaveAndReturn() {
        var req = new CreateCouponRequest("测试券", "AMOUNT_OFF", 500, 0, null, 30, 100, "测试");
        when(definitionRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var result = couponService.createDefinition(9001L, req);

        assertNotNull(result);
        assertEquals("测试券", result.couponName());
        assertEquals(500, result.denominationCents());
        assertNull(result.discountPercent());
        assertNull(result.activityId());
        assertEquals("ACTIVE", result.status());
        verify(definitionRepository, times(1)).save(any());
        verify(promotionService, never()).requireExists(any());
    }

    /// P3-待定①（口径 B，拍板材料 docs/PENDING_DECISIONS_5_2026-11-13.md）：改单后券未产生
    /// 任何折扣 → 返还（USED→UNUSED）+ 清订单券链接；已产生折扣 → 维持 USED 不返还。
    @Test
    void restoreUnappliedCoupon_returnsWhenDiscountZero() {
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-R1");
        order.setCouponId(55L);
        order.setCouponDiscountCents(0);
        UserCoupon uc = new UserCoupon();
        uc.setCouponId(55L);
        uc.setCouponDefId(7L);
        uc.setStatus("USED");
        when(userCouponRepository.findById(55L)).thenReturn(Optional.of(uc));
        when(userCouponRepository.restoreUsedToUnused(55L)).thenReturn(1);

        assertTrue(couponService.restoreUnappliedCouponOnOrder(order));

        assertNull(order.getCouponId());
        assertEquals(0, order.getCouponDiscountCents());
        verify(userCouponRepository).restoreUsedToUnused(55L);
        verify(orderRepository).clearOrderCouponColumns(eq("O-R1"), any(Instant.class));
    }

    @Test
    void restoreUnappliedCoupon_keepsUsedWhenDiscountApplied() {
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-R2");
        order.setCouponId(56L);
        order.setCouponDiscountCents(200);

        assertFalse(couponService.restoreUnappliedCouponOnOrder(order));
        verify(userCouponRepository, never()).restoreUsedToUnused(any());
        verify(orderRepository, never()).clearOrderCouponColumns(anyString(), any());
    }

    @Test
    void restoreUnappliedCoupon_idempotentWhenCouponNotUsed() {
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-R3");
        order.setCouponId(57L);
        order.setCouponDiscountCents(0);
        UserCoupon uc = new UserCoupon();
        uc.setCouponId(57L);
        uc.setStatus("UNUSED");
        when(userCouponRepository.findById(57L)).thenReturn(Optional.of(uc));

        assertFalse(couponService.restoreUnappliedCouponOnOrder(order));
        verify(userCouponRepository, never()).restoreUsedToUnused(any());
        verify(orderRepository, never()).clearOrderCouponColumns(anyString(), any());
    }

    @Test
    void createDefinition_shouldBindActivityId() {
        var req = new CreateCouponRequest("预算券", "AMOUNT_OFF", 100, 100, null, 7, 10, "T-102", 1L);
        when(definitionRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var result = couponService.createDefinition(9001L, req);

        assertEquals(1L, result.activityId());
        verify(promotionService, times(1)).requireExists(1L);
        verify(definitionRepository, times(1)).save(argThat(def ->
                Long.valueOf(1L).equals(def.getActivityId())));
    }

    @Test
    void createDefinition_shouldRejectBlankName() {
        var req = new CreateCouponRequest("  ", "AMOUNT_OFF", 500, 0, null, 30, 100, "测试");
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> couponService.createDefinition(9001L, req));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
    }

    @Test
    void createDefinition_shouldRejectAmountOffWithoutDenomination() {
        var req = new CreateCouponRequest("坏券", "AMOUNT_OFF", 0, 0, null, 30, 100, "测试");
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> couponService.createDefinition(9001L, req));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
    }

    @Test
    void createDefinition_shouldRejectPercentOffWithoutRate() {
        var req = new CreateCouponRequest("坏折扣", "PERCENT_OFF", 0, 0, null, 30, 100, "测试");
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> couponService.createDefinition(9001L, req));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
    }

    @Test
    void updateDefinition_shouldUpdateFieldsAndPreserveStatus() {
        var def = new CouponDefinition();
        def.setCouponDefId(1L);
        def.setCouponName("旧券");
        def.setCouponType("AMOUNT_OFF");
        def.setDenominationCents(100);
        def.setMinSpendCents(0);
        def.setValidityDays(7);
        def.setMaxIssueCount(50);
        def.setStatus("INACTIVE");
        def.setIssuedCount(10);

        var req = new UpdateCouponRequest("新券", "PERCENT_OFF", 0, 1000, 20, 60, 200, "更新说明", 9L);
        when(definitionRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(def));
        when(definitionRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var result = couponService.updateDefinition(9001L, 1L, req);

        assertEquals("新券", result.couponName());
        assertEquals("PERCENT_OFF", result.couponType());
        assertEquals(20, result.discountPercent());
        assertEquals(9L, result.activityId());
        assertEquals("INACTIVE", result.status());
        assertEquals(10, result.issuedCount());
        verify(promotionService, times(1)).requireExists(9L);
        verify(definitionRepository, times(1)).save(def);
    }

    @Test
    void updateDefinition_shouldThrow_whenNotFound() {
        when(definitionRepository.findByIdForUpdate(99L)).thenReturn(Optional.empty());

        assertThrows(ResponseStatusException.class,
                () -> couponService.updateDefinition(9001L, 99L,
                        new UpdateCouponRequest("x", "AMOUNT_OFF", 100, 0, null, 30, 100, null)));
    }

    @Test
    void issueToUser_shouldCreateUserCoupon() {
        var def = new CouponDefinition();
        def.setCouponDefId(1L);
        def.setCouponName("测试券");
        def.setCouponType("AMOUNT_OFF");
        def.setDenominationCents(500);
        def.setValidityDays(30);
        def.setStatus("ACTIVE");
        def.setMaxIssueCount(100);

        var user = new com.aicabinet.trade.domain.UserInfo();
        user.setUserId(10001L);

        when(definitionRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(def));
        when(userInfoRepository.findById(10001L)).thenReturn(Optional.of(user));
        when(userCouponRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        when(userCouponRepository.countByCouponDefId(1L)).thenReturn(1L);

        var result = couponService.issueToUser(9001L, 10001L, 1L);

        assertNotNull(result);
        assertEquals("UNUSED", result.status());
        assertNotNull(result.couponCode());
        assertEquals(12, result.couponCode().length());
        assertEquals(1, def.getIssuedCount());
    }

    @Test
    void issueToUser_shouldThrow_whenDefinitionExpired() {
        var def = new CouponDefinition();
        def.setCouponDefId(1L);
        def.setStatus("DISABLED");
        when(definitionRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(def));

        assertThrows(ResponseStatusException.class,
                () -> couponService.issueToUser(9001L, 10001L, 1L));
    }

    @Test
    void listUserCoupons_shouldReturnFilteredList() {
        var uc = new UserCoupon();
        uc.setCouponId(1L);
        uc.setUserId(10001L);
        uc.setCouponDefId(1L);
        uc.setCouponCode("TEST1234ABCD");
        uc.setStatus("UNUSED");
        uc.setExpireAt(Instant.now().plus(30, ChronoUnit.DAYS));

        when(userCouponRepository.findUnusedNotExpired(org.mockito.ArgumentMatchers.eq(10001L), any(), org.mockito.ArgumentMatchers.eq(CouponService.LIST_MAX)))
                .thenReturn(List.of(uc));

        var def = new CouponDefinition();
        def.setCouponDefId(1L);
        def.setCouponName("测试券");
        def.setDenominationCents(500);
        when(definitionRepository.findAllById(anyCollection())).thenReturn(List.of(def));

        var result = couponService.listUserCoupons(10001L, "UNUSED");

        assertEquals(1, result.size());
        assertEquals("测试券", result.get(0).couponName());
        verify(definitionRepository, times(1)).findAllById(anyCollection());
        verify(definitionRepository, never()).findById(any());
    }

    @Test
    @DisplayName("MA-026：日批没跑时，过期券不得在读面冒充「未使用/可用」")
    void listUserCoupons_excludesExpiredButStillUnusedRows() {
        UserCoupon stale = userCoupon(1L, "UNUSED", Instant.now().minus(5, ChronoUnit.DAYS));
        UserCoupon fresh = userCoupon(2L, "UNUSED", Instant.now().plus(5, ChronoUnit.DAYS));
        when(userCouponRepository.findUnusedNotExpired(org.mockito.ArgumentMatchers.eq(10001L), any(), org.mockito.ArgumentMatchers.eq(CouponService.LIST_MAX)))
                .thenReturn(List.of(fresh));
        when(definitionRepository.findAllById(anyCollection())).thenReturn(List.of());

        var listed = couponService.listUserCoupons(10001L, "UNUSED");
        assertEquals(List.of(2L), listed.stream().map(c -> c.couponId()).toList(),
                "库里还是 UNUSED 但已过 expire_at 的券不该留在「未使用」页签里");

        // 不带筛选时仍要出现，但状态必须是有效状态 EXPIRED（前端据此禁掉「设为优先使用」）
        when(userCouponRepository.findByUserIdOrderByCreatedAtDesc(10001L, CouponService.LIST_MAX))
                .thenReturn(List.of(stale));
        var all = couponService.listUserCoupons(10001L, null);
        assertEquals("EXPIRED", all.get(0).status(), "读面下发的必须是有效状态，与 useCoupon/selectBestCoupon 同判据");

        // 可用张数走「UNUSED 且未过期」，不再用裸 status 计数
        when(userCouponRepository.countUnusedNotExpired(anyLong(), any())).thenReturn(1L);
        assertEquals(1L, couponService.countAvailable(10001L));
        verify(userCouponRepository, never()).countByUserIdAndStatus(anyLong(), anyString());
    }

    @Test
    @DisplayName("§24：「已过期」页签必须包含库里仍是 UNUSED 但已过期的券（日批没跑），且不混入未过期的 UNUSED")
    void listUserCoupons_expiredTab_includesStaleUnusedRows() {
        UserCoupon staleUnused = userCoupon(1L, "UNUSED", Instant.now().minus(5, ChronoUnit.DAYS));
        UserCoupon dbExpired = userCoupon(2L, "EXPIRED", Instant.now().minus(1, ChronoUnit.DAYS));
        UserCoupon freshUnused = userCoupon(3L, "UNUSED", Instant.now().plus(5, ChronoUnit.DAYS));
        when(userCouponRepository.findExpiredEffective(org.mockito.ArgumentMatchers.eq(10001L), any(), org.mockito.ArgumentMatchers.eq(CouponService.LIST_MAX)))
                .thenReturn(List.of(staleUnused, dbExpired));
        when(definitionRepository.findAllById(anyCollection())).thenReturn(List.of());

        var listed = couponService.listUserCoupons(10001L, "EXPIRED");

        assertEquals(List.of(1L, 2L), listed.stream().map(c -> c.couponId()).toList(),
                "库里仍 UNUSED 但已过期的券必须出现在「已过期」页签；未过期的 UNUSED 不得混入");
        // 取数口径：库内 EXPIRED ∪ 库内 UNUSED，且带上有界上限
        verify(userCouponRepository).findExpiredEffective(
                org.mockito.ArgumentMatchers.eq(10001L), any(), eq(CouponService.LIST_MAX));
    }

    @Test
    @DisplayName("§24：列表查询必须有界（LIST_MAX），不再整库拉取")
    void listUserCoupons_passesBoundedLimit() {
        when(userCouponRepository.findByUserIdOrderByCreatedAtDesc(10001L, CouponService.LIST_MAX))
                .thenReturn(List.of());

        couponService.listUserCoupons(10001L, null);

        verify(userCouponRepository).findByUserIdOrderByCreatedAtDesc(10001L, CouponService.LIST_MAX);
        verify(userCouponRepository, never()).findByUserIdOrderByCreatedAtDesc(anyLong());
    }

    @Test
    @DisplayName("MA-026：effectiveStatus 只把「UNUSED 且已过期」翻成 EXPIRED，其它状态原样")
    void effectiveStatus_onlyFlipsUnusedPastExpiry() {
        Instant now = Instant.now();
        assertEquals("EXPIRED", CouponService.effectiveStatus(userCoupon(1L, "UNUSED", now.minusSeconds(1)), now));
        assertEquals("UNUSED", CouponService.effectiveStatus(userCoupon(2L, "UNUSED", now.plusSeconds(1)), now));
        assertEquals("UNUSED", CouponService.effectiveStatus(userCoupon(3L, "UNUSED", null), now));
        assertEquals("USED", CouponService.effectiveStatus(userCoupon(4L, "USED", now.minusSeconds(1)), now));
    }

    @Test
    @DisplayName("MA-028：券名里的「满 N 减」必须等于最低消费，不含数字门槛的名字不受约束")
    void validateNameMatchesThreshold_rejectsContradictingNames() {
        // 名字承诺与门槛不符 ⇒ 拒（这正是 dev 库里 id 4/5/6 三张演示券的形态）
        assertThrows(ResponseStatusException.class,
                () -> CouponService.validateNameMatchesThreshold("满 100 减 20 券", 5000));
        assertThrows(ResponseStatusException.class,
                () -> CouponService.validateNameMatchesThreshold("满 20 减 5 券", 0));
        // 对齐后放行
        CouponService.validateNameMatchesThreshold("满 50 减 20 券", 5000);
        CouponService.validateNameMatchesThreshold("无门槛减 5 券", 0);
        CouponService.validateNameMatchesThreshold("满 99.9 减 10 券", 9990);
        // 「满减券 ¥5」没有数字门槛承诺，不该被误拦
        CouponService.validateNameMatchesThreshold("满减券 ¥5", 2000);
        CouponService.validateNameMatchesThreshold("新人立减 ¥2", 0);
    }

    @Test
    @DisplayName("§04#6：券名门槛非法小数 / 超大金额一律 400，不再 500 或 (int) 静默截断")
    void validateNameMatchesThreshold_malformedAmountIsBadRequest() {
        // 三位小数：YuanFen.toCents 抛 IllegalArgumentException，原先裸奔成 500
        ResponseStatusException tooPrecise = assertThrows(ResponseStatusException.class,
                () -> CouponService.validateNameMatchesThreshold("满 99.999 减 10 券", 9999));
        assertEquals(HttpStatus.BAD_REQUEST, tooPrecise.getStatusCode());

        // 2,147,483,648 分 > Integer.MAX_VALUE：原 (int) 强转截断为负数，结论随机
        ResponseStatusException overflow = assertThrows(ResponseStatusException.class,
                () -> CouponService.validateNameMatchesThreshold("满 21474836.48 减 10 券", 0));
        assertEquals(HttpStatus.BAD_REQUEST, overflow.getStatusCode());
    }

    private static UserCoupon userCoupon(Long id, String status, Instant expireAt) {
        UserCoupon uc = new UserCoupon();
        uc.setCouponId(id);
        uc.setUserId(10001L);
        uc.setCouponDefId(1L);
        uc.setCouponCode("TEST" + id);
        uc.setStatus(status);
        uc.setExpireAt(expireAt);
        return uc;
    }

    @Test
    void useCoupon_shouldMarkUsed() {
        var uc = new UserCoupon();
        uc.setCouponId(1L);
        uc.setUserId(10001L);
        uc.setCouponDefId(1L);
        uc.setCouponCode("TEST1234ABCD");
        uc.setStatus("UNUSED");
        uc.setExpireAt(Instant.now().plus(30, ChronoUnit.DAYS));

        var def = new CouponDefinition();
        def.setCouponDefId(1L);
        def.setCouponName("测试券");
        def.setCouponType("AMOUNT_OFF");
        def.setDenominationCents(500);
        def.setStatus("ACTIVE");

        when(userCouponRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(uc));
        when(definitionRepository.findById(1L)).thenReturn(Optional.of(def));
        when(userCouponRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        var order = new CabinetOrder();
        order.setOrderId("O-TEST-001");
        order.setUserId(10001L);
        order.setStatus("PENDING");
        order.setTotalAmountCents(2000);
        when(orderRepository.findByIdForUpdate("O-TEST-001")).thenReturn(Optional.of(order));
        when(orderRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        when(userCouponRepository.findByOrderIdAndStatus("O-TEST-001", "USED")).thenReturn(List.of());
        when(orderLineRepository.findByOrderId("O-TEST-001")).thenReturn(List.of());

        var result = couponService.useCoupon(10001L, 1L, "O-TEST-001", "CAB-001");

        assertEquals("USED", result.status());
        assertEquals("USED", uc.getStatus());
        assertEquals("O-TEST-001", uc.getOrderId());
    }

    @Test
    void useCoupon_shouldThrow_whenWrongUser() {
        var uc = new UserCoupon();
        uc.setCouponId(1L);
        uc.setUserId(99999L);  // different user
        uc.setStatus("UNUSED");
        uc.setExpireAt(Instant.now().plus(30, ChronoUnit.DAYS));

        when(userCouponRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(uc));

        assertThrows(ResponseStatusException.class,
                () -> couponService.useCoupon(10001L, 1L, "O-TEST", "CAB-001"));
    }

    @Test
    void issueToUser_shouldReservePromotionBudgetWhenLinked() {
        var def = new CouponDefinition();
        def.setCouponDefId(10L);
        def.setStatus("ACTIVE");
        def.setActivityId(99L);
        def.setDenominationCents(300);
        def.setValidityDays(7);
        def.setMaxIssueCount(0);

        when(definitionRepository.findByIdForUpdate(10L)).thenReturn(Optional.of(def));
        when(userInfoRepository.findById(10001L)).thenReturn(Optional.of(new com.aicabinet.trade.domain.UserInfo()));
        when(userCouponRepository.countByCouponDefId(10L)).thenReturn(0L);
        when(userCouponRepository.save(any())).thenAnswer(i -> {
            UserCoupon uc = i.getArgument(0);
            uc.setCouponId(1L);
            return uc;
        });
        when(definitionRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        couponService.issueToUser(9001L, 10001L, 10L);

        verify(promotionService).reserveBudgetOnClaim(99L, 300);
    }

    // ==================== WA-052：source_ref 幂等发券 ====================

    private CouponDefinition activeDefForSourceRefTest() {
        CouponDefinition def = new CouponDefinition();
        def.setCouponDefId(20L);
        def.setCouponName("邀请人奖励券");
        def.setCouponType("AMOUNT_OFF");
        def.setDenominationCents(500);
        def.setValidityDays(30);
        def.setStatus("ACTIVE");
        def.setMaxIssueCount(0);
        return def;
    }

    /** 第二次结算同 (userId, sourceRef)：直接返回已有券，不新增券行、不再更新计数。 */
    @Test
    void issueToUser_withSourceRef_secondCallReturnsSameCouponWithoutNewRow() {
        CouponDefinition def = activeDefForSourceRefTest();
        when(definitionRepository.findByIdForUpdate(20L)).thenReturn(Optional.of(def));
        when(userInfoRepository.findById(10001L))
                .thenReturn(Optional.of(new com.aicabinet.trade.domain.UserInfo()));
        when(userCouponRepository.findByUserIdAndSourceRef(10001L, "INVITE_INVITER:20002"))
                .thenReturn(Optional.empty(), Optional.of(existingInviterCoupon(55L)));
        // useGeneratedKeys 在真库回填自增 id；单测里用 stub 模拟回填
        when(userCouponRepository.insertWithSourceRefIgnoreConflict(any())).thenAnswer(i -> {
            UserCoupon uc = i.getArgument(0);
            uc.setCouponId(1L);
            return 1;
        });
        when(userCouponRepository.countByCouponDefId(20L)).thenReturn(1L);
        when(definitionRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var first = couponService.issueToUser(null, 10001L, 20L, "INVITE_INVITER:20002");
        var second = couponService.issueToUser(null, 10001L, 20L, "INVITE_INVITER:20002");

        assertEquals(1L, first.couponId());
        assertEquals(55L, second.couponId(), "重放必须拿回已有券 id（WA-052）");
        verify(userCouponRepository, times(1)).insertWithSourceRefIgnoreConflict(any());
        verify(userCouponRepository, never()).save(any());
        // 查重命中不应再更新 issued_count（只在真正发券的那次 save 一次）
        verify(definitionRepository, times(1)).save(any());
    }

    /** 预查与插入之间并发撞唯一索引：回查已有券原样返回，并释放本次已预留的活动预算。 */
    @Test
    void issueToUser_withSourceRef_onConflictReturnsExistingAndReleasesBudget() {
        CouponDefinition def = activeDefForSourceRefTest();
        def.setActivityId(99L);
        def.setDenominationCents(300);
        when(definitionRepository.findByIdForUpdate(20L)).thenReturn(Optional.of(def));
        when(userInfoRepository.findById(10001L))
                .thenReturn(Optional.of(new com.aicabinet.trade.domain.UserInfo()));
        when(userCouponRepository.findByUserIdAndSourceRef(10001L, "INVITE_INVITER:20002"))
                .thenReturn(Optional.empty(), Optional.of(existingInviterCoupon(66L)));
        when(userCouponRepository.insertWithSourceRefIgnoreConflict(any())).thenReturn(0);

        var result = couponService.issueToUser(null, 10001L, 20L, "INVITE_INVITER:20002");

        assertEquals(66L, result.couponId());
        verify(promotionService).reserveBudgetOnClaim(99L, 300);
        verify(promotionService).releaseBudget(99L, 300);
        verify(definitionRepository, never()).save(any());
    }

    private static UserCoupon existingInviterCoupon(long couponId) {
        UserCoupon uc = new UserCoupon();
        uc.setCouponId(couponId);
        uc.setUserId(10001L);
        uc.setCouponDefId(20L);
        uc.setStatus("UNUSED");
        uc.setSourceRef("INVITE_INVITER:20002");
        return uc;
    }

    @Test
    void markUsed_shouldReleaseUnusedPromotionBudget() {
        var uc = new UserCoupon();
        uc.setCouponId(1L);
        uc.setUserId(10001L);
        uc.setCouponDefId(10L);
        uc.setStatus("UNUSED");
        uc.setExpireAt(Instant.now().plus(7, ChronoUnit.DAYS));

        var def = new CouponDefinition();
        def.setCouponDefId(10L);
        def.setActivityId(99L);
        def.setDenominationCents(500);

        when(userCouponRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(uc));
        when(definitionRepository.findById(10L)).thenReturn(Optional.of(def));
        when(userCouponRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        when(userCouponRepository.findByOrderIdAndStatus("O-1", "USED")).thenReturn(List.of());

        couponService.markUsed(10001L, 1L, "O-1", "CAB-1", 200);

        verify(promotionService).releaseBudget(99L, 300);
    }

    @Test
    void markUsed_shouldReject_whenOtherCouponAlreadyUsedOnOrder() {
        var existing = new UserCoupon();
        existing.setCouponId(2L);
        existing.setUserId(10001L);
        existing.setStatus("USED");
        existing.setOrderId("O-1");

        var uc = new UserCoupon();
        uc.setCouponId(1L);
        uc.setUserId(10001L);
        uc.setStatus("UNUSED");
        uc.setExpireAt(Instant.now().plus(7, ChronoUnit.DAYS));

        when(userCouponRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(uc));
        when(userCouponRepository.findByOrderIdAndStatus("O-1", "USED")).thenReturn(List.of(existing));

        assertThrows(ResponseStatusException.class,
                () -> couponService.markUsed(10001L, 1L, "O-1", "CAB-1", 200));
    }

    @Test
    void useCoupon_shouldUseLineSubtotalNotDiscountedHeader() {
        var uc = new UserCoupon();
        uc.setCouponId(1L);
        uc.setUserId(10001L);
        uc.setCouponDefId(1L);
        uc.setStatus("UNUSED");
        uc.setExpireAt(Instant.now().plus(30, ChronoUnit.DAYS));

        var def = new CouponDefinition();
        def.setCouponDefId(1L);
        def.setCouponType("AMOUNT_OFF");
        def.setDenominationCents(200);
        def.setMinSpendCents(0);
        def.setStatus("ACTIVE");

        var line = new CabinetOrderLine();
        line.setLineAmountCents(2000);
        var order = new CabinetOrder();
        order.setOrderId("O-LINE");
        order.setUserId(10001L);
        order.setStatus("PENDING");
        order.setTotalAmountCents(150);

        when(userCouponRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(uc));
        when(definitionRepository.findById(1L)).thenReturn(Optional.of(def));
        when(userCouponRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        when(orderRepository.findByIdForUpdate("O-LINE")).thenReturn(Optional.of(order));
        when(orderRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        when(userCouponRepository.findByOrderIdAndStatus("O-LINE", "USED")).thenReturn(List.of());
        when(orderLineRepository.findByOrderId("O-LINE")).thenReturn(List.of(line));

        couponService.useCoupon(10001L, 1L, "O-LINE", "CAB-001");

        assertEquals(1800, order.getTotalAmountCents());
        assertEquals(200, order.getCouponDiscountCents());
    }

    @Test
    void useCoupon_shouldReject_whenOtherCouponAlreadyUsedOnOrder() {
        var existing = new UserCoupon();
        existing.setCouponId(2L);
        existing.setUserId(10001L);
        existing.setStatus("USED");
        existing.setOrderId("O-1");

        var uc = new UserCoupon();
        uc.setCouponId(1L);
        uc.setUserId(10001L);
        uc.setStatus("UNUSED");
        uc.setExpireAt(Instant.now().plus(7, ChronoUnit.DAYS));

        var order = new CabinetOrder();
        order.setOrderId("O-1");
        order.setUserId(10001L);
        order.setStatus("PENDING");
        order.setTotalAmountCents(2000);

        when(userCouponRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(uc));
        when(orderRepository.findByIdForUpdate("O-1")).thenReturn(Optional.of(order));
        when(userCouponRepository.findByOrderIdAndStatus("O-1", "USED")).thenReturn(List.of(existing));

        assertThrows(ResponseStatusException.class,
                () -> couponService.useCoupon(10001L, 1L, "O-1", "CAB-1"));
    }

    /** C07：争议订单禁止手动核销用券（原来只降总额会造成退款差额口径不一致）。 */
    @Test
    void useCoupon_shouldReject_whenOrderDisputed() {
        var uc = new UserCoupon();
        uc.setCouponId(1L);
        uc.setUserId(10001L);
        uc.setCouponDefId(1L);
        uc.setStatus("UNUSED");
        uc.setExpireAt(Instant.now().plus(30, ChronoUnit.DAYS));

        var order = new CabinetOrder();
        order.setOrderId("O-DISPUTED");
        order.setUserId(10001L);
        order.setStatus("DISPUTED");
        order.setTotalAmountCents(2000);

        when(userCouponRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(uc));
        when(orderRepository.findByIdForUpdate("O-DISPUTED")).thenReturn(Optional.of(order));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> couponService.useCoupon(10001L, 1L, "O-DISPUTED", "CAB-1"));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertEquals("争议处理中的订单不支持使用优惠券", ex.getReason());
        verify(userCouponRepository, never()).save(any());
        verify(orderRepository, never()).save(any());
    }

    /**
     * R20-3：活动价订单禁券。结算与补扣都拦，唯独用户端手动核销入口漏了 —— 活动单挂 PENDING 后
     * 手动用券 = 活动价再叠一张券，且可逐单重复。
     */
    @Test
    void useCoupon_shouldReject_whenOrderHasActivityDiscount() {
        var uc = new UserCoupon();
        uc.setCouponId(1L);
        uc.setUserId(10001L);
        uc.setCouponDefId(1L);
        uc.setStatus("UNUSED");
        uc.setExpireAt(Instant.now().plus(30, ChronoUnit.DAYS));

        var order = new CabinetOrder();
        order.setOrderId("O-ACT");
        order.setUserId(10001L);
        order.setStatus("PENDING");
        order.setTotalAmountCents(2000);
        order.setActivityDiscountCents(300);

        when(userCouponRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(uc));
        when(orderRepository.findByIdForUpdate("O-ACT")).thenReturn(Optional.of(order));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> couponService.useCoupon(10001L, 1L, "O-ACT", "CAB-1"));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertTrue(ex.getReason().contains("活动价"));
        verify(userCouponRepository, never()).save(any());
        verify(orderRepository, never()).save(any());
    }

    /** M23：手动核销路径校验券定义状态——INACTIVE 定义不可核销。 */
    @Test
    void useCoupon_shouldReject_whenDefinitionInactive() {
        var uc = new UserCoupon();
        uc.setCouponId(1L);
        uc.setUserId(10001L);
        uc.setCouponDefId(1L);
        uc.setStatus("UNUSED");
        uc.setExpireAt(Instant.now().plus(30, ChronoUnit.DAYS));

        var def = new CouponDefinition();
        def.setCouponDefId(1L);
        def.setCouponType("AMOUNT_OFF");
        def.setDenominationCents(500);
        def.setStatus("INACTIVE");

        var order = new CabinetOrder();
        order.setOrderId("O-INACT");
        order.setUserId(10001L);
        order.setStatus("PENDING");
        order.setTotalAmountCents(2000);

        when(userCouponRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(uc));
        when(orderRepository.findByIdForUpdate("O-INACT")).thenReturn(Optional.of(order));
        when(definitionRepository.findById(1L)).thenReturn(Optional.of(def));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> couponService.useCoupon(10001L, 1L, "O-INACT", "CAB-1"));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertEquals("优惠券已停用", ex.getReason());
        verify(userCouponRepository, never()).save(any());
        verify(orderRepository, never()).save(any());
    }

    @Test
    void expireOverdueCoupons_shouldReleasePromotionBudget() {
        var expired = new UserCoupon();
        expired.setCouponId(1L);
        expired.setUserId(10001L);
        expired.setCouponDefId(10L);
        expired.setStatus("UNUSED");
        expired.setExpireAt(Instant.now().minus(1, ChronoUnit.DAYS));

        var def = new CouponDefinition();
        def.setCouponDefId(10L);
        def.setActivityId(99L);
        def.setDenominationCents(400);

        when(userCouponRepository.findByStatusAndExpireAtBefore(eq("UNUSED"), any()))
                .thenReturn(List.of(expired));
        when(definitionRepository.findAllById(anyCollection())).thenReturn(List.of(def));
        // 报告 §04#5：整实体 saveAll 改为条件 UPDATE（WHERE coupon_id + status='UNUSED' + expire_at < now），
        // 1 行=真正翻转；只有翻转的行才释放预算
        when(userCouponRepository.update(isNull(), any())).thenReturn(1);

        couponService.expireOverdueCoupons();

        verify(promotionService).releaseBudget(99L, 400);
        verify(userCouponRepository).update(isNull(), any());
        // 不再整实体覆盖（那会把并发核销写成的 USED 覆盖回 EXPIRED）
        verify(userCouponRepository, never()).saveAll(anyList());
    }

    @Test
    @DisplayName("§04#5：条件 UPDATE 0 行（已被并发核销抢先）时不释放活动预算")
    void expireOverdueCoupons_skipsBudgetReleaseWhenRowNotFlipped() {
        var racy = new UserCoupon();
        racy.setCouponId(2L);
        racy.setUserId(10001L);
        racy.setCouponDefId(10L);
        racy.setStatus("UNUSED");
        racy.setExpireAt(Instant.now().minus(1, ChronoUnit.DAYS));

        var def = new CouponDefinition();
        def.setCouponDefId(10L);
        def.setActivityId(99L);
        def.setDenominationCents(400);

        when(userCouponRepository.findByStatusAndExpireAtBefore(eq("UNUSED"), any()))
                .thenReturn(List.of(racy));
        when(definitionRepository.findAllById(anyCollection())).thenReturn(List.of(def));
        // 并发 useCoupon 已把该行改成 USED ⇒ 条件 UPDATE 命中 0 行
        when(userCouponRepository.update(isNull(), any())).thenReturn(0);

        couponService.expireOverdueCoupons();

        verify(promotionService, never()).releaseBudget(anyLong(), anyInt());
    }

    @Test
    @DisplayName("过期日批：单张券处理抛错不影响其余券，任务结果记 FAILED")
    void expireOverdueCoupons_oneCouponFails_othersStillProcessedAndTaskMarkedFailed() {
        UserCoupon failing = new UserCoupon();
        failing.setCouponId(3L);
        failing.setUserId(10001L);
        failing.setCouponDefId(10L);
        failing.setStatus("UNUSED");
        failing.setExpireAt(Instant.now().minus(1, ChronoUnit.DAYS));

        UserCoupon healthy = new UserCoupon();
        healthy.setCouponId(4L);
        healthy.setUserId(10001L);
        healthy.setCouponDefId(10L);
        healthy.setStatus("UNUSED");
        healthy.setExpireAt(Instant.now().minus(1, ChronoUnit.DAYS));

        var def = new CouponDefinition();
        def.setCouponDefId(10L);
        def.setActivityId(99L);
        def.setDenominationCents(400);

        when(userCouponRepository.findByStatusAndExpireAtBefore(eq("UNUSED"), any()))
                .thenReturn(List.of(failing, healthy));
        when(definitionRepository.findAllById(anyCollection())).thenReturn(List.of(def));
        when(userCouponRepository.update(isNull(), any()))
                .thenThrow(new RuntimeException("db boom"))
                .thenReturn(1);

        couponService.expireOverdueCoupons();

        verify(promotionService, times(1)).releaseBudget(99L, 400);
        verify(taskService).finish(eq("coupon-expire"), eq(ScheduledTaskService.RESULT_FAILED),
                anyString(), anyLong());
    }

    // ── AU-110 负向验证：手动核销必须过 DEVICE/MERCHANT 范围 ──

    /** UNUSED 券 + ACTIVE 定义 + PENDING 订单（orderDevice 指定）全套装配。 */
    private void stubUsablePair(CouponDefinition def, String orderDeviceId) {
        var uc = new UserCoupon();
        uc.setCouponId(1L);
        uc.setUserId(10001L);
        uc.setCouponDefId(1L);
        uc.setCouponCode("TEST1234ABCD");
        uc.setStatus("UNUSED");
        uc.setExpireAt(Instant.now().plus(30, ChronoUnit.DAYS));
        var order = new CabinetOrder();
        order.setOrderId("O-SCOPE-1");
        order.setUserId(10001L);
        order.setStatus("PENDING");
        order.setTotalAmountCents(2000);
        order.setDeviceId(orderDeviceId);
        when(userCouponRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(uc));
        when(definitionRepository.findById(1L)).thenReturn(Optional.of(def));
        when(orderRepository.findByIdForUpdate("O-SCOPE-1")).thenReturn(Optional.of(order));
        // 拒用用例在范围判定处即抛，触不到 save/明细查询 ⇒ 这三处用 lenient 供两用例族共用
        lenient().when(orderRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        lenient().when(userCouponRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        when(userCouponRepository.findByOrderIdAndStatus("O-SCOPE-1", "USED")).thenReturn(List.of());
        lenient().when(orderLineRepository.findByOrderId("O-SCOPE-1")).thenReturn(List.of());
    }

    private static CouponDefinition amountOffDef(String scopeType, String[] deviceIds, String merchantId) {
        var def = new CouponDefinition();
        def.setCouponDefId(1L);
        def.setCouponName("定向券");
        def.setCouponType("AMOUNT_OFF");
        def.setDenominationCents(500);
        def.setStatus("ACTIVE");
        def.setScopeType(scopeType);
        def.setScopeDeviceIds(deviceIds);
        def.setScopeMerchantId(merchantId);
        return def;
    }

    @Test
    void useCoupon_deviceScopedCoupon_rejectsOrderOnForeignDevice() {
        stubUsablePair(amountOffDef("DEVICE", new String[]{"CAB-001"}, null), "CAB-999");

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> couponService.useCoupon(10001L, 1L, "O-SCOPE-1", "CAB-999"));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
    }

    @Test
    void useCoupon_merchantScopedCoupon_rejectsOrderOnForeignMerchantDevice() {
        var device = new com.aicabinet.trade.domain.DeviceInfo();
        device.setDeviceId("CAB-999");
        device.setMerchantId("M2");
        // R21-6：merchantIdOf 已从 findByIdForUpdateRaw（FOR UPDATE）改为无锁 selectById。
        when(deviceInfoMapper.selectById("CAB-999")).thenReturn(device);
        stubUsablePair(amountOffDef("MERCHANT", null, "M1"), "CAB-999");

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> couponService.useCoupon(10001L, 1L, "O-SCOPE-1", "CAB-999"));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
    }

    @Test
    void useCoupon_deviceScopedCoupon_allowsOrderOnOwnDevice() {
        stubUsablePair(amountOffDef("DEVICE", new String[]{"CAB-999"}, null), "CAB-999");

        var result = couponService.useCoupon(10001L, 1L, "O-SCOPE-1", "CAB-999");

        assertEquals("USED", result.status());
    }

    // ── CB-106：线长范围 ─────────────────────────────────

    private static CouponDefinition lineManagerDef(Long... managerIds) {
        var def = amountOffDef("LINE_MANAGER", null, null);
        def.setScopeManagerIds(managerIds);
        return def;
    }

    @Test
    void useCoupon_lineManagerScopedCoupon_allowsDeviceCurrentlyBoundToSelectedManager() {
        stubUsablePair(lineManagerDef(11L), "CAB-LM");
        when(lineScopeService.findActiveManagerIds("CAB-LM")).thenReturn(java.util.Set.of(11L));

        var result = couponService.useCoupon(10001L, 1L, "O-SCOPE-1", "CAB-LM");

        assertEquals("USED", result.status());
    }

    @Test
    void useCoupon_lineManagerScopedCoupon_rejectsDeviceBoundToOtherManager() {
        stubUsablePair(lineManagerDef(11L), "CAB-LM");
        when(lineScopeService.findActiveManagerIds("CAB-LM")).thenReturn(java.util.Set.of(12L));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> couponService.useCoupon(10001L, 1L, "O-SCOPE-1", "CAB-LM"));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
    }

    @Test
    void useCoupon_lineManagerScopedCoupon_rejectsWhenManagerDisabledOrUnbound() {
        stubUsablePair(lineManagerDef(11L), "CAB-LM");
        when(lineScopeService.findActiveManagerIds("CAB-LM")).thenReturn(java.util.Set.of());

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> couponService.useCoupon(10001L, 1L, "O-SCOPE-1", "CAB-LM"));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
    }

    @Test
    void createDefinition_lineManagerScope_validatesAndStoresManagerIds() {
        when(lineScopeService.validateAndNormalize(List.of(11L, 11L))).thenReturn(List.of(11L));
        when(definitionRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        var req = new CreateCouponRequest(
                "线长券", "AMOUNT_OFF", 500, 0, null, 30, 100, "线长投放",
                null, "LINE_MANAGER", null, List.of(), List.of(11L, 11L));

        var result = couponService.createDefinition(9001L, req);

        assertEquals("LINE_MANAGER", result.scopeType());
        assertEquals(List.of("11"), result.scopeManagerIds());
        verify(lineScopeService).validateAndNormalize(List.of(11L, 11L));
    }

    // ── V607 过期券不恢复：全额退翻 EXPIRED + 通知 + 兑换退分 ─────────────────

    @Test
    void fullRefund_expiredUsedCoupon_notRestored_notifiesAndRefundsPoints() {
        NotificationService notificationService = mock(NotificationService.class);
        PointsCouponRefundService pointsRefund = mock(PointsCouponRefundService.class);
        couponService.setNotificationService(notificationService);
        couponService.setPointsCouponRefundService(pointsRefund);
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-EXPIRED");
        order.setCouponId(56L);
        order.setCouponDiscountCents(200);
        UserCoupon uc = new UserCoupon();
        uc.setCouponId(56L);
        uc.setCouponDefId(7L);
        uc.setUserId(100L);
        uc.setStatus("USED");
        uc.setDiscountCents(200);
        uc.setExpireAt(Instant.now().minus(1, ChronoUnit.DAYS));
        CouponDefinition def = new CouponDefinition();
        def.setCouponDefId(7L);
        def.setCouponName("满20减5");
        def.setActivityId(1L);
        def.setDenominationCents(500);
        when(userCouponRepository.findById(56L)).thenReturn(Optional.of(uc));
        when(definitionRepository.findById(7L)).thenReturn(Optional.of(def));
        when(userCouponRepository.expireUsedCoupon(56L)).thenReturn(1);

        couponService.settleAfterFullRefund(order);

        verify(userCouponRepository).expireUsedCoupon(56L);
        verify(userCouponRepository, never()).restoreUsedToUnused(56L);
        verify(promotionService).releaseBudget(1L, 200);
        verify(notificationService).notifyConsumer(eq(100L), eq("coupon_expired_not_restored"),
                eq(java.util.Map.of("couponName", "满20减5", "orderId", "O-EXPIRED")),
                eq("COUPON"), eq("56"));
        verify(pointsRefund).refundForExpiredCoupon(56L);
        assertNull(order.getCouponId());
        assertEquals(0, order.getCouponDiscountCents());
    }

    @Test
    void fullRefund_unexpiredUsedCoupon_restoredWithoutExpiredNotice() {
        NotificationService notificationService = mock(NotificationService.class);
        couponService.setNotificationService(notificationService);
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-ALIVE");
        order.setCouponId(57L);
        order.setCouponDiscountCents(200);
        UserCoupon uc = new UserCoupon();
        uc.setCouponId(57L);
        uc.setCouponDefId(7L);
        uc.setUserId(100L);
        uc.setStatus("USED");
        uc.setDiscountCents(200);
        uc.setExpireAt(Instant.now().plus(7, ChronoUnit.DAYS));
        CouponDefinition def = new CouponDefinition();
        def.setCouponDefId(7L);
        def.setActivityId(1L);
        def.setDenominationCents(500);
        when(userCouponRepository.findById(57L)).thenReturn(Optional.of(uc));
        when(definitionRepository.findById(7L)).thenReturn(Optional.of(def));
        when(userCouponRepository.restoreUsedToUnused(57L)).thenReturn(1);

        couponService.settleAfterFullRefund(order);

        verify(userCouponRepository).restoreUsedToUnused(57L);
        verify(userCouponRepository, never()).expireUsedCoupon(57L);
        verify(notificationService, never()).notifyConsumer(any(), any(), any(), any(), any());
    }

    @Test
    void fullRefund_expiredCouponCasMiss_noDuplicateNoticeOrBudgetRelease() {
        NotificationService notificationService = mock(NotificationService.class);
        PointsCouponRefundService pointsRefund = mock(PointsCouponRefundService.class);
        couponService.setNotificationService(notificationService);
        couponService.setPointsCouponRefundService(pointsRefund);
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-EXPIRED-RACE");
        order.setCouponId(58L);
        order.setCouponDiscountCents(200);
        UserCoupon uc = new UserCoupon();
        uc.setCouponId(58L);
        uc.setCouponDefId(7L);
        uc.setUserId(100L);
        uc.setStatus("USED");
        uc.setDiscountCents(200);
        uc.setExpireAt(Instant.now().minus(1, ChronoUnit.DAYS));
        CouponDefinition def = new CouponDefinition();
        def.setCouponDefId(7L);
        def.setActivityId(1L);
        def.setDenominationCents(500);
        when(userCouponRepository.findById(58L)).thenReturn(Optional.of(uc));
        when(definitionRepository.findById(7L)).thenReturn(Optional.of(def));
        when(userCouponRepository.expireUsedCoupon(58L)).thenReturn(0);

        couponService.settleAfterFullRefund(order);

        verify(promotionService, never()).releaseBudget(anyLong(), anyInt());
        verify(notificationService, never()).notifyConsumer(any(), any(), any(), any(), any());
        verify(pointsRefund, never()).refundForExpiredCoupon(any());
    }
}
