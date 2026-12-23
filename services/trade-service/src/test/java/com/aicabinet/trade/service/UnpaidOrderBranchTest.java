package com.aicabinet.trade.service;

import com.aicabinet.trade.config.WeChatMiniAppProperties;
import com.aicabinet.trade.domain.AdminAuditLog;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.CabinetOrderLine;
import com.aicabinet.trade.mapper.AdminAuditLogMapper;
import com.aicabinet.trade.mapper.CabinetOrderLineMapper;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.PayScoreOrderMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.wechat.WeChatMiniAppClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 第三批聚焦补测（只补测试不改生产）：钉住欠单代收最优券（活动优先/已有券/最优券封顶）、
 * 关单回库幂等与批次映射、催缴 30 分钟冷却窗判定。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class UnpaidOrderBranchTest {

    @Mock private CabinetOrderMapper orderRepository;
    @Mock private CabinetOrderLineMapper orderLineRepository;
    @Mock private UserInfoMapper userInfoRepository;
    @Mock private AdminAuditLogMapper auditLogRepository;
    @Mock private InventoryService inventoryService;
    @Mock private OrderPaymentService orderPaymentService;
    @Mock private RevenueSplitService revenueSplitService;
    @Mock private MemberService memberService;
    @Mock private CouponService couponService;
    @Mock private MerchantScopeService merchantScopeService;
    @Mock private PermissionService permissionService;
    @Mock private AdminAuditService auditService;
    @Mock private RiskControlService riskControlService;
    @Mock private SystemConfigService systemConfigService;
    @Mock private WeChatMiniAppClient weChatMiniAppClient;
    @Mock private WeChatMiniAppProperties weChatMiniAppProperties;
    @Mock private SettlementService settlementService;
    @Mock private ConsumerPreauthService consumerPreauthService;
    @Mock private NotificationService notificationService;
    @Mock private DistributedLockService distributedLockService;
    @Mock private ApiRateLimitService apiRateLimitService;
    @Mock private OpsExceptionService opsExceptionService;
    @Mock private UnpaidDunningService unpaidDunningService;
    @Mock private PayScoreOrderMapper payScoreOrderMapper;

    private UnpaidOrderService service;

    @BeforeEach
    void setUp() {
        service = new UnpaidOrderService(
                orderRepository, orderLineRepository, userInfoRepository, auditLogRepository,
                inventoryService, orderPaymentService, revenueSplitService, memberService,
                couponService, merchantScopeService, permissionService, auditService,
                riskControlService, systemConfigService, weChatMiniAppClient,
                weChatMiniAppProperties, settlementService, consumerPreauthService,
                notificationService, distributedLockService, apiRateLimitService,
                opsExceptionService, unpaidDunningService, new UnpaidOrderConcurrencyTest.TrackingTxManager(),
                payScoreOrderMapper,
                mock(PlatformCouponCostLedgerService.class));
        lenient().when(orderLineRepository.findByOrderId(anyString())).thenReturn(List.of());
    }

    private static CabinetOrderLine line(String sku, int qty, int amount, String batchNo) {
        CabinetOrderLine l = new CabinetOrderLine();
        l.setSkuId(sku);
        l.setQuantity(qty);
        l.setUnitPriceCents(qty > 0 ? amount / qty : amount);
        l.setLineAmountCents(amount);
        l.setBatchNo(batchNo);
        return l;
    }

    private static CabinetOrder pendingOrder(String id, String status) {
        CabinetOrder o = new CabinetOrder();
        o.setOrderId(id);
        o.setStatus(status);
        o.setDeviceId("CAB-UP-1");
        o.setUserId(90002L);
        o.setTotalAmountCents(500);
        return o;
    }

    private CouponService.BestCoupon applyCoupon(CabinetOrder o) {
        return ReflectionTestUtils.invokeMethod(service, "applyBestCouponForCollect", o);
    }

    @Test
    void applyBestCoupon_guardNullUserOrNonPositiveTotal() {
        CabinetOrder noUser = pendingOrder("O-C1", "PENDING");
        noUser.setUserId(null);
        assertNull(applyCoupon(noUser));
        assertEquals(500, noUser.getTotalAmountCents(), "守卫未通过不得改价");

        CabinetOrder zeroTotal = pendingOrder("O-C2", "PENDING");
        zeroTotal.setTotalAmountCents(0);
        assertNull(applyCoupon(zeroTotal));
        verify(couponService, never()).selectBestCoupon(any(), eq(0), anyString());
    }

    @Test
    void applyBestCoupon_activityPriorityWinsAndClearsPreselectedCoupon() {
        CabinetOrder o = pendingOrder("O-C3", "PENDING");
        o.setActivityDiscountCents(120);
        o.setCouponId(777L);
        o.setCouponDiscountCents(50);
        o.setLines(new ArrayList<>(List.of(line("A", 2, 500, "B1"))));

        CouponService.BestCoupon picked = applyCoupon(o);

        assertNull(picked, "CB-082：活动价订单禁用券");
        assertNull(o.getCouponId(), "必须清掉已预选的券，防活动价再叠券少收钱");
        assertEquals(0, o.getCouponDiscountCents());
        assertEquals(500, o.getOriginalAmountCents());
        assertEquals(500, o.getTotalAmountCents(), "总价回到折后原价小计，不含券抵扣");
        verify(couponService, never()).discountForOrderCoupon(any(), eq(500));
        verify(couponService, never()).selectBestCoupon(any(), eq(500), anyString());
    }

    @Test
    void applyBestCoupon_existingCouponDiscountAndInvalidCouponFallback() {
        CabinetOrder valid = pendingOrder("O-C4", "PENDING");
        valid.setCouponId(88L);
        valid.setLines(new ArrayList<>(List.of(line("A", 1, 400, null), line("A", 1, 100, null))));
        when(couponService.discountForOrderCoupon(88L, 500)).thenReturn(150);

        CouponService.BestCoupon p1 = applyCoupon(valid);
        assertEquals(88L, p1.couponId());
        assertEquals(150, p1.discountCents());
        assertEquals(350, valid.getTotalAmountCents());
        assertEquals(150, valid.getCouponDiscountCents());
        verify(couponService, never()).selectBestCoupon(any(), eq(500), anyString());

        // 已绑定券面额返回 0（过期/范围不符）→ 清券并按小计收
        CabinetOrder invalid = pendingOrder("O-C5", "PENDING");
        invalid.setCouponId(89L);
        invalid.setCouponDiscountCents(999);
        invalid.setLines(new ArrayList<>(List.of(line("A", 1, 300, null))));
        when(couponService.discountForOrderCoupon(89L, 300)).thenReturn(0);

        assertNull(applyCoupon(invalid));
        assertNull(invalid.getCouponId());
        assertEquals(0, invalid.getCouponDiscountCents());
        assertEquals(300, invalid.getTotalAmountCents());
    }

    @Test
    void applyBestCoupon_selectsBestWithDeviceIdAndClampsDiscountAtSubtotal() {
        CabinetOrder none = pendingOrder("O-C6", "PENDING");
        none.setLines(new ArrayList<>(List.of(line("A", 1, 600, null))));
        when(couponService.selectBestCoupon(90002L, 600, "CAB-UP-1")).thenReturn(java.util.Optional.empty());
        assertNull(applyCoupon(none));
        assertEquals(600, none.getTotalAmountCents());
        // V319 范围闸：必须带 deviceId 查询最优券，不能传 null 绕过范围
        verify(couponService).selectBestCoupon(90002L, 600, "CAB-UP-1");

        CabinetOrder big = pendingOrder("O-C7", "PENDING");
        big.setLines(new ArrayList<>(List.of(line("A", 1, 200, null))));
        CouponService.BestCoupon huge = new CouponService.BestCoupon(99L, 500, "大额券");
        when(couponService.selectBestCoupon(90002L, 200, "CAB-UP-1")).thenReturn(java.util.Optional.of(huge));

        CouponService.BestCoupon picked = applyCoupon(big);
        assertEquals(99L, big.getCouponId());
        assertEquals(200, big.getCouponDiscountCents(), "写入订单的券抵扣不得超过小计（500 → 钳到 200）");
        assertEquals(0, big.getTotalAmountCents(), "订单应付总价不为负");
        // 返回的是原 pick（未重新包装 clamp 后的值），但唯一调用方 :789 忽略返回值、只按 order 重算 ChargePlan
        assertTrue(picked != null && picked.couponId().equals(99L));
    }

    @Test
    void applyBestCoupon_subtotalFallsBackToOriginalThenTotalWhenLinesEmpty() {
        CabinetOrder o = pendingOrder("O-C8", "PENDING");
        o.setOriginalAmountCents(700);
        o.setTotalAmountCents(650);
        when(orderLineRepository.findByOrderId("O-C8")).thenReturn(List.of());
        when(couponService.selectBestCoupon(eq(90002L), eq(700), eq("CAB-UP-1"))).thenReturn(java.util.Optional.empty());

        applyCoupon(o);

        assertEquals(700, o.getOriginalAmountCents(), "无有效行小计时回落原价");
        verify(couponService).selectBestCoupon(90002L, 700, "CAB-UP-1");
    }

    @Test
    void restoreInventory_skipsWhenNotDeductedOrNoLines_andIsIdempotent() {
        CabinetOrder notDeducted = pendingOrder("O-I1", "CANCELLED");
        notDeducted.setInventoryDeducted(false);
        notDeducted.setLines(new ArrayList<>(List.of(line("A", 1, 100, "B1"))));
        ReflectionTestUtils.invokeMethod(service, "restoreInventory", notDeducted);
        verify(inventoryService, never()).restoreForOrder(anyString(), any(), any(), anyString());

        CabinetOrder emptyLines = pendingOrder("O-I2", "CANCELLED");
        emptyLines.setInventoryDeducted(true);
        emptyLines.setLines(List.of());
        when(orderLineRepository.findByOrderId("O-I2")).thenReturn(List.of());
        ReflectionTestUtils.invokeMethod(service, "restoreInventory", emptyLines);
        verify(inventoryService, never()).restoreForOrder(anyString(), any(), any(), anyString());
        assertTrue(emptyLines.isInventoryDeducted(), "无行可回库时不得把扣减标志清掉掩盖问题");

        CabinetOrder normal = pendingOrder("O-I3", "CANCELLED");
        normal.setInventoryDeducted(true);
        normal.setLines(new ArrayList<>(List.of(
                line("A", 1, 100, "B1"), line("B", 2, 200, "  "), line("A", 1, 100, "B2"))));
        ReflectionTestUtils.invokeMethod(service, "restoreInventory", normal);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, String>> batchCap = ArgumentCaptor.forClass(Map.class);
        verify(inventoryService).restoreForOrder(eq("CAB-UP-1"), any(), batchCap.capture(), eq("O-I3"));
        assertEquals(Map.of("A", "B1"), batchCap.getValue(),
                "同 SKU 多行取第一个非空白批次；空白批次不进映射");
        assertFalse(normal.isInventoryDeducted(), "回库完成后必须置 false，防重复关单重复回库");

        // 二次关单回放：inventoryDeducted=false ⇒ 不再调用 restoreForOrder
        ReflectionTestUtils.invokeMethod(service, "restoreInventory", normal);
        verify(inventoryService).restoreForOrder(anyString(), any(), any(), eq("O-I3"));
    }

    private static AdminAuditLog remindLog(String action, Instant at) {
        AdminAuditLog row = mock(AdminAuditLog.class);
        lenient().when(row.getAction()).thenReturn(action);
        lenient().when(row.getCreatedAt()).thenReturn(at);
        return row;
    }

    @Test
    void recentlyReminded_cooldownWindowActionAndNullTimestampBranches() {
        Instant now = Instant.now();
        // 先构造好列表：Mockito 的 thenReturn(...) 参数内不能再嵌套调用 when(...)
        List<AdminAuditLog> l1 = List.of(
                remindLog("ORDER_REMIND", now.minus(60, ChronoUnit.MINUTES)),
                remindLog("ORDER_REMIND", now.minus(5, ChronoUnit.MINUTES)));
        List<AdminAuditLog> l2 = List.of(remindLog("ORDER_REMIND", now.minus(31, ChronoUnit.MINUTES)));
        List<AdminAuditLog> l3 = List.of(
                remindLog("ORDER_CANCEL", now.minus(1, ChronoUnit.MINUTES)),
                remindLog("ORDER_REMIND", null));
        List<AdminAuditLog> l4 = List.of();
        when(auditLogRepository.findByTargetTypeAndTargetIdOrderByCreatedAtAsc("ORDER", "O-RM"))
                .thenReturn(l1, l2, l3, l4);

        boolean withinCooldown = ReflectionTestUtils.invokeMethod(service, "recentlyReminded", "O-RM");
        boolean outsideCooldown = ReflectionTestUtils.invokeMethod(service, "recentlyReminded", "O-RM");
        boolean nonRemindActions = ReflectionTestUtils.invokeMethod(service, "recentlyReminded", "O-RM");
        boolean noAudit = ReflectionTestUtils.invokeMethod(service, "recentlyReminded", "O-RM");
        assertTrue(withinCooldown, "最新一次催缴在 5 分钟前（30 分钟冷却内）⇒ true");
        assertFalse(outsideCooldown, "上一次催缴在 31 分钟前（超出 30 分钟冷却）⇒ false");
        assertFalse(nonRemindActions, "非 ORDER_REMIND 动作与 null 时间戳都必须跳过，不得 NPE");
        assertFalse(noAudit, "无审计记录 ⇒ false");
    }
}
