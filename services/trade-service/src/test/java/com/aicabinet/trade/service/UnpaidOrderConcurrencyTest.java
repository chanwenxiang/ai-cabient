package com.aicabinet.trade.service;

import com.aicabinet.common.dto.UnpaidOrderActionResultDto;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.CabinetOrderLine;
import com.aicabinet.trade.mapper.AdminAuditLogMapper;
import com.aicabinet.trade.mapper.CabinetOrderLineMapper;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.config.WeChatMiniAppProperties;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.wechat.MiniAppTarget;
import com.aicabinet.trade.wechat.WeChatMiniAppClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class UnpaidOrderConcurrencyTest {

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
    /** V325：欠款催缴阶梯（CB-011）。用 mock 避免本测试关心短信副作用。 */
    @Mock private UnpaidDunningService unpaidDunningService;
    @Mock private com.aicabinet.trade.mapper.PayScoreOrderMapper payScoreOrderMapper;

    private UnpaidOrderService service;

    @BeforeEach
    void setUp() {
        TrackingTxManager.ACTIVE.set(false);
        TrackingTxManager.CHARGE_IN_TX.remove();
        TrackingTxManager.SAVE_IN_TX.set(null);
        service = new UnpaidOrderService(
                orderRepository, orderLineRepository, userInfoRepository, auditLogRepository,
                inventoryService, orderPaymentService, revenueSplitService, memberService,
                couponService, merchantScopeService, permissionService, auditService,
                riskControlService, systemConfigService, weChatMiniAppClient,
                weChatMiniAppProperties, settlementService, consumerPreauthService,
                notificationService, distributedLockService, apiRateLimitService,
                opsExceptionService, unpaidDunningService, new TrackingTxManager(), payScoreOrderMapper,
                org.mockito.Mockito.mock(PlatformCouponCostLedgerService.class));
        // P1-2（2026-12-31）：有效实收单源在 mock 下按同式实现 max(流水净额, 冻结实收−已退)，
        // 避免单测口径与 OrderPaymentLedgerService.effectivePaidNetCents 漂移。
        lenient().when(orderPaymentService.effectivePaidNetCents(any())).thenAnswer(inv -> {
            CabinetOrder o = inv.getArgument(0);
            if (o == null) {
                return 0;
            }
            // A（2026-12-31 第三轮复审）：单源 = max(0, max(流水毛额, 冻结实收) − max(流水退款, 订单列已退))
            // —— 必须扣「订单列已退」的 excess（流水无 REFUND 行时旧口径会多算）。
            int charged = orderPaymentService.chargedCompletedCents(o.getOrderId());
            int ledgerRefunded = orderPaymentService.refundedCompletedCents(o.getOrderId());
            int ledgerNet = orderPaymentService.netCompletedCents(o.getOrderId());
            int ledgerGross = charged > 0 ? charged : Math.max(0, ledgerNet + ledgerRefunded);
            int gross = Math.max(Math.max(0, ledgerGross), Math.max(0, o.getPaidAmountCents()));
            int refunded = Math.max(Math.max(0, ledgerRefunded), Math.max(0, o.getRefundedCents()));
            return Math.max(0, gross - refunded);
        });

        // P1-2（2026-12-31 复审）：finalize 的足额证据只认独立来源（流水毛额 + 显式基数）。
        // mock 下把 chargedCompletedCents 折算成「毛额」，未 stub 时退化为 netCompletedCents，
        // 与各用例原本的 net 语义保持一致；显式基数（HISTORICAL_BASE）默认 0。
        lenient().when(orderPaymentService.independentGrossReceivedCents(anyString())).thenAnswer(inv -> {
            String id = inv.getArgument(0);
            int charged = orderPaymentService.chargedCompletedCents(id);
            int base = orderPaymentService.historicalBaseCents(id);
            return (charged > 0 || base > 0) ? charged + base
                    : Math.max(0, orderPaymentService.netCompletedCents(id));
        });
        lenient().when(orderPaymentService.independentNetReceivedCents(any())).thenAnswer(inv -> {
            CabinetOrder o = inv.getArgument(0);
            if (o == null) {
                return 0;
            }
            int gross = orderPaymentService.independentGrossReceivedCents(o.getOrderId());
            int refunded = Math.max(o.getRefundedCents(), orderPaymentService.refundedCompletedCents(o.getOrderId()));
            return Math.max(0, gross - refunded);
        });
        // A2 残留3（2027-01-02 复审）：finalizeCollected 的收口证据改用 session 维度
        // （本单 + 同 session 旧单）；单测里等价于 independent*（无同 session 旧单）。
        lenient().when(orderPaymentService.sessionIndependentGrossReceivedCents(any())).thenAnswer(inv -> {
            CabinetOrder o = inv.getArgument(0);
            return o == null ? 0 : orderPaymentService.independentGrossReceivedCents(o.getOrderId());
        });
        lenient().when(orderPaymentService.sessionIndependentNetReceivedCents(any())).thenAnswer(inv -> {
            CabinetOrder o = inv.getArgument(0);
            return o == null ? 0 : orderPaymentService.independentNetReceivedCents(o);
        });
        lenient().when(orderPaymentService.unmaterializedBaseCents(any())).thenAnswer(inv -> {
            CabinetOrder o = inv.getArgument(0);
            if (o == null) {
                return 0;
            }
            return Math.max(0, o.getPaidAmountCents()
                    - orderPaymentService.independentGrossReceivedCents(o.getOrderId()));
        });
        lenient().when(orderPaymentService.fullyRefunded(any())).thenAnswer(inv -> {
            CabinetOrder o = inv.getArgument(0);
            if (o == null) {
                return false;
            }
            int gross = Math.max(o.getPaidAmountCents(),
                    orderPaymentService.independentGrossReceivedCents(o.getOrderId()));
            int refunded = Math.max(o.getRefundedCents(), orderPaymentService.refundedCompletedCents(o.getOrderId()));
            return gross > 0 && refunded >= gross;
        });
        // A3（2027-01-02）：催缴单一口径 unpaidCents = max(0, 应付 − 有效实收)
        lenient().when(orderPaymentService.unpaidCents(any())).thenAnswer(inv -> {
            CabinetOrder o = inv.getArgument(0);
            if (o == null) {
                return 0;
            }
            return Math.max(0, o.getTotalAmountCents() - orderPaymentService.effectivePaidNetCents(o));
        });

    }

    /** B1-B 形态钉：补缴入口不得再挂外层事务（否则行锁又会横跨渠道 HTTP）。 */
    @Test
    void staleUnlinkedPayscoreOrder_isReportedNotAutoCancelled() {
        com.aicabinet.trade.domain.PayScoreOrder po = new com.aicabinet.trade.domain.PayScoreOrder();
        po.setOutOrderNo("S-UNLINKED");
        po.setUserId(10001L);
        po.setCreatedAt(java.time.Instant.now().minus(3, java.time.temporal.ChronoUnit.HOURS));
        when(payScoreOrderMapper.findUnlinkedBefore(any(java.time.Instant.class), eq(20)))
                .thenReturn(java.util.List.of(po));

        assertEquals(1, service.alertStaleUnlinkedPayscoreOrders());

        verify(opsExceptionService).report(
                eq("PAYSCORE_ORDER_UNLINKED"), eq("HIGH"),
                any(OpsExceptionService.ExceptionReport.ExceptionRefs.class),
                contains("支付分单"), contains("S-UNLINKED"));
    }

    /**
     * 催缴两档动作窗口必须各自下推取数（2026-12-15 第二轮审查）：
     * 上一版「13 小时大窗口 + 每 15 分钟轮 200 条」在窗口内 PENDING 超过 800 张时会随机漏催，
     * 而两条判据都只认 1 小时窄带 ⇒ 现在拆成两档、每档窗口正好 1 小时、按 order_id 分页取全。
     *
     * <p>V572 起两档各走自己的标记列查询（{@code call_todo_at / dun_sms_at IS NULL}），
     * 「是否处理过」由落库标记决定，不再靠进程内游标。
     */
    @Test
    void autoRemind_scansActionableWindow_perBandMarkerQuery() {
        when(systemConfigService.getInt(SystemConfigService.UNPAID_SMS_DELAY_MINUTES, 720)).thenReturn(720);
        when(systemConfigService.getInt(SystemConfigService.UNPAID_CALL_AFTER_MINUTES, 1440)).thenReturn(1440);
        when(systemConfigService.getInt(SystemConfigService.UNPAID_CALL_MIN_CENTS, 2000)).thenReturn(2000);
        when(orderRepository.findPendingForCallTodo(any(), any(), isNull(), eq(200))).thenReturn(List.of());
        when(orderRepository.findPendingForSmsDunning(any(), any(), isNull(), eq(200))).thenReturn(List.of());

        assertEquals(0, service.autoRemindUnpaidOrders());

        ArgumentCaptor<java.time.Instant> callFrom = ArgumentCaptor.forClass(java.time.Instant.class);
        ArgumentCaptor<java.time.Instant> callTo = ArgumentCaptor.forClass(java.time.Instant.class);
        verify(orderRepository).findPendingForCallTodo(
                callFrom.capture(), callTo.capture(), isNull(), eq(200));
        ArgumentCaptor<java.time.Instant> smsFrom = ArgumentCaptor.forClass(java.time.Instant.class);
        ArgumentCaptor<java.time.Instant> smsTo = ArgumentCaptor.forClass(java.time.Instant.class);
        verify(orderRepository).findPendingForSmsDunning(
                smsFrom.capture(), smsTo.capture(), isNull(), eq(200));
        for (int i = 0; i < 2; i++) {
            java.time.Instant from = i == 0 ? callFrom.getValue() : smsFrom.getValue();
            java.time.Instant to = i == 0 ? callTo.getValue() : smsTo.getValue();
            long spanMinutes = java.time.Duration.between(from, to).toMinutes();
            // 两端各取一次 Instant.now()，亚分钟抖动会让 toMinutes() 落在 59~60
            assertTrue(spanMinutes >= 59 && spanMinutes <= 60,
                    "每档动作窗口必须是 1 小时窄带，实际 " + spanMinutes + " 分钟");
        }
        // 旧口径（最旧 N 条、无时间下界）必须彻底不再使用
        verify(orderRepository, never()).findByStatusAndCreatedAtBefore(anyString(), any(), anyInt());
    }

    /**
     * 🔴 V572：只有通知链路真的走通（SMS / IN_APP）才打标；通道失败（channel=FAILED）不打标
     * ⇒ 下一轮随窗口重扫重试，并且必须升级成运营卡（否则这些单滑出 1 小时窗口后永久漏催）。
     */
    @Test
    void autoRemind_smsBand_marksOnlyHandledOrders_andReportsFailureCard() {
        when(systemConfigService.getInt(SystemConfigService.UNPAID_SMS_DELAY_MINUTES, 720)).thenReturn(720);
        when(systemConfigService.getInt(SystemConfigService.UNPAID_CALL_AFTER_MINUTES, 1440)).thenReturn(1440);
        when(systemConfigService.getInt(SystemConfigService.UNPAID_CALL_MIN_CENTS, 2000)).thenReturn(2000);
        java.time.Instant base = java.time.Instant.now()
                .minus(12, java.time.temporal.ChronoUnit.HOURS)
                .minus(30, java.time.temporal.ChronoUnit.MINUTES);
        List<CabinetOrder> page = new java.util.ArrayList<>();
        for (int i = 0; i < 3; i++) {
            CabinetOrder o = new CabinetOrder();
            java.time.Instant createdAt = base.plus(i, java.time.temporal.ChronoUnit.MINUTES);
            o.setOrderId(createdAt.toEpochMilli() + "00000000" + i);
            o.setStatus("PENDING");
            o.setCreatedAt(createdAt);
            o.setTotalAmountCents(5000);
            page.add(o);
        }
        CabinetOrder failed = page.get(2);
        // 只喂短信档（to 距今 12h）；电话档返回空页
        when(orderRepository.findPendingForSmsDunning(any(), any(), any(), eq(200)))
                .thenAnswer(inv -> {
                    java.time.Instant to = inv.getArgument(1);
                    long ageHours = java.time.Duration.between(to, java.time.Instant.now()).toHours();
                    return ageHours < 20 ? page : List.of();
                });
        when(orderRepository.findPendingForCallTodo(any(), any(), any(), eq(200))).thenReturn(List.of());
        when(unpaidDunningService.remindBySms(any(), eq(false))).thenAnswer(inv -> {
            CabinetOrder o = inv.getArgument(0);
            return failed.getOrderId().equals(o.getOrderId())
                    ? new UnpaidDunningService.DunningResult(false, "FAILED", "催缴发送失败，已记日志")
                    : new UnpaidDunningService.DunningResult(true, "SMS", "催缴短信已发送");
        });

        assertEquals(2, service.autoRemindUnpaidOrders());

        verify(orderRepository, times(2)).markSmsDunned(anyString(), any());
        verify(orderRepository, never()).markSmsDunned(eq(failed.getOrderId()), any());
        // 失败必须升级成运营卡（dedupScope 重载：无订单外键，同档 OPEN 期间不刷屏）
        verify(opsExceptionService).report(
                eq("UNPAID_DUNNING_ACTION_FAILED"), eq("MEDIUM"),
                any(OpsExceptionService.ExceptionReport.ExceptionRefs.class),
                eq("SMS"), anyString(), anyString());
    }

    /**
     * 🔴 催缴打标三态口径：总闸关闭（旧实现返回 IN_APP）与无手机号（NONE）都不得打标，
     * 下一轮必须重扫重试；只有 SMS 真实投递成功才打标，且打标只写 dun_sms_at，不动订单 status/updated_at。
     */
    @Test
    void autoRemind_smsBand_nonSmsOutcomes_neverMarkDunned() {
        when(systemConfigService.getInt(SystemConfigService.UNPAID_SMS_DELAY_MINUTES, 720)).thenReturn(720);
        when(systemConfigService.getInt(SystemConfigService.UNPAID_CALL_AFTER_MINUTES, 1440)).thenReturn(1440);
        when(systemConfigService.getInt(SystemConfigService.UNPAID_CALL_MIN_CENTS, 2000)).thenReturn(2000);
        java.time.Instant base = java.time.Instant.now()
                .minus(12, java.time.temporal.ChronoUnit.HOURS)
                .minus(30, java.time.temporal.ChronoUnit.MINUTES);
        List<CabinetOrder> page = new java.util.ArrayList<>();
        for (int i = 0; i < 3; i++) {
            CabinetOrder o = new CabinetOrder();
            java.time.Instant createdAt = base.plus(i, java.time.temporal.ChronoUnit.MINUTES);
            o.setOrderId(createdAt.toEpochMilli() + "00000000" + i);
            o.setStatus("PENDING");
            o.setCreatedAt(createdAt);
            o.setTotalAmountCents(5000);
            o.setUserId(10001L);
            page.add(o);
        }
        CabinetOrder ok = page.get(0);
        CabinetOrder switchOff = page.get(1);
        CabinetOrder noPhone = page.get(2);
        when(orderRepository.findPendingForSmsDunning(any(), any(), any(), eq(200)))
                .thenAnswer(inv -> {
                    java.time.Instant to = inv.getArgument(1);
                    long ageHours = java.time.Duration.between(to, java.time.Instant.now()).toHours();
                    return ageHours < 20 ? page : List.of();
                });
        when(orderRepository.findPendingForCallTodo(any(), any(), any(), eq(200))).thenReturn(List.of());
        when(unpaidDunningService.remindBySms(any(), eq(false))).thenAnswer(inv -> {
            CabinetOrder o = inv.getArgument(0);
            if (ok.getOrderId().equals(o.getOrderId())) {
                return new UnpaidDunningService.DunningResult(true, "SMS", "催缴短信已发送");
            }
            if (switchOff.getOrderId().equals(o.getOrderId())) {
                return new UnpaidDunningService.DunningResult(false, "IN_APP", "短信通道未开启");
            }
            return new UnpaidDunningService.DunningResult(false, "NONE", "用户无手机号");
        });

        assertEquals(1, service.autoRemindUnpaidOrders());

        verify(orderRepository, times(1)).markSmsDunned(eq(ok.getOrderId()), any());
        verify(orderRepository, never()).markSmsDunned(eq(switchOff.getOrderId()), any());
        verify(orderRepository, never()).markSmsDunned(eq(noPhone.getOrderId()), any());
        // 非 FAILED 的未送达不打失败卡（总闸关闭/无手机号不是通道故障）；订单状态/updated_at 未被催缴触碰
        verify(opsExceptionService, never()).report(
                eq("UNPAID_DUNNING_ACTION_FAILED"), eq("MEDIUM"),
                any(OpsExceptionService.ExceptionReport.ExceptionRefs.class),
                eq("SMS"), anyString(), anyString());
        verify(orderRepository, never()).updateById(any());
        verify(orderRepository, never()).save(any());
    }

    /**
     * 🔴 V572：电话档建卡成功才打标；建卡抛错不打标（下一轮重试）并升级运营卡。
     */
    @Test
    void autoRemind_callBand_marksOnSuccessOnly_andReportsFailureCard() {
        when(systemConfigService.getInt(SystemConfigService.UNPAID_SMS_DELAY_MINUTES, 720)).thenReturn(720);
        when(systemConfigService.getInt(SystemConfigService.UNPAID_CALL_AFTER_MINUTES, 1440)).thenReturn(1440);
        when(systemConfigService.getInt(SystemConfigService.UNPAID_CALL_MIN_CENTS, 2000)).thenReturn(2000);
        java.time.Instant base = java.time.Instant.now()
                .minus(24, java.time.temporal.ChronoUnit.HOURS)
                .minus(30, java.time.temporal.ChronoUnit.MINUTES);
        List<CabinetOrder> page = new java.util.ArrayList<>();
        for (int i = 0; i < 2; i++) {
            CabinetOrder o = new CabinetOrder();
            java.time.Instant createdAt = base.plus(i, java.time.temporal.ChronoUnit.MINUTES);
            o.setOrderId(createdAt.toEpochMilli() + "00000000" + i);
            o.setStatus("PENDING");
            o.setCreatedAt(createdAt);
            o.setTotalAmountCents(5000);
            o.setUserId(10001L);
            page.add(o);
        }
        CabinetOrder ok = page.get(0);
        CabinetOrder bad = page.get(1);
        // 只喂电话档（to 距今 24h）；短信档返回空页
        when(orderRepository.findPendingForCallTodo(any(), any(), any(), eq(200)))
                .thenAnswer(inv -> {
                    java.time.Instant to = inv.getArgument(1);
                    long ageHours = java.time.Duration.between(to, java.time.Instant.now()).toHours();
                    return ageHours >= 20 ? page : List.of();
                });
        when(orderRepository.findPendingForSmsDunning(any(), any(), any(), eq(200))).thenReturn(List.of());
        when(opsExceptionService.report(
                eq("UNPAID_CALL_REQUIRED"), eq("MEDIUM"),
                any(OpsExceptionService.ExceptionReport.ExceptionRefs.class), anyString(), anyString()))
                .thenAnswer(inv -> {
                    OpsExceptionService.ExceptionReport.ExceptionRefs refs = inv.getArgument(2);
                    if (bad.getOrderId().equals(refs.orderId())) {
                        throw new IllegalStateException("ops exception table down");
                    }
                    return null;
                });

        service.autoRemindUnpaidOrders();

        verify(orderRepository).markCallTodoCreated(eq(ok.getOrderId()), any());
        verify(orderRepository, never()).markCallTodoCreated(eq(bad.getOrderId()), any());
        verify(opsExceptionService).report(
                eq("UNPAID_DUNNING_ACTION_FAILED"), eq("MEDIUM"),
                any(OpsExceptionService.ExceptionReport.ExceptionRefs.class),
                eq("CALL"), anyString(), anyString());
    }

    /**
     * 2026-12-15 技术债（V574）：超时关单扫集靠落库的 cancel_attempt_at 持久化轮转
     * （服务端不再持有进程内 AtomicReference 游标）——每轮取批后必须把本批打上尝试时刻，
     * 否则挂账单/失败单会永久占住队头，后面的超期单扫不到。
     */
    @Test
    void autoCancel_marksAttemptBatchForPersistentRotation() {
        when(systemConfigService.getInt(SystemConfigService.UNPAID_AUTO_CANCEL_HOURS, 48)).thenReturn(48);
        when(systemConfigService.getBoolean(anyString(), anyBoolean())).thenReturn(false);
        CabinetOrder oldest = new CabinetOrder();
        oldest.setOrderId("O-1");
        oldest.setStatus("PENDING");
        oldest.setCreatedAt(java.time.Instant.now().minus(72, java.time.temporal.ChronoUnit.HOURS));
        when(orderRepository.findExpiredPendingForCancel(any(), eq(500)))
                .thenReturn(List.of(oldest));

        service.autoCancelExpired();
        service.autoCancelExpired();

        verify(orderRepository, times(2)).findExpiredPendingForCancel(any(), eq(500));
        verify(orderRepository, times(2)).markCancelAttemptBatch(eq(List.of("O-1")), any());
        verify(orderRepository, never()).findByStatusAndCreatedAtBefore(anyString(), any(), anyInt());
    }

    @Test
    void collectEntrypoints_haveNoOuterTransaction() throws Exception {
        assertNull(UnpaidOrderService.class.getMethod("collect", Long.class, String.class)
                .getAnnotation(org.springframework.transaction.annotation.Transactional.class));
        assertNull(UnpaidOrderService.class.getMethod("collectByUser", Long.class, String.class, String.class)
                .getAnnotation(org.springframework.transaction.annotation.Transactional.class));
    }

    @Test
    void collectByUser_whenLockBusy_rejectsWithConflict() {
        when(distributedLockService.tryLock(
                OrderPaymentService.orderPaymentLockKey("O-PEND"), 60L, 5L))
                .thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.collectByUser(10001L, "O-PEND", null));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }

    @Test
    void remind_usesConsumerOrderStatusTemplateKeys() {
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-REMIND");
        order.setUserId(10001L);
        order.setDeviceId("CAB-1");
        order.setStatus("PENDING");
        order.setTotalAmountCents(1200);
        when(orderRepository.findByIdForUpdate("O-REMIND")).thenReturn(Optional.of(order));
        when(auditLogRepository.findByTargetTypeAndTargetIdOrderByCreatedAtAsc("ORDER", "O-REMIND"))
                .thenReturn(List.of());
        UserInfo user = new UserInfo();
        user.setUserId(10001L);
        user.setWxOpenId("openid-1");
        when(userInfoRepository.findById(10001L)).thenReturn(Optional.of(user));
        when(weChatMiniAppProperties.resolveConsumerTemplateId()).thenReturn("consumer-tpl");
        when(weChatMiniAppClient.sendSubscribeMessage(eq("openid-1"), eq("consumer-tpl"),
                eq("pages/orders/orders"), anyMap(), eq(MiniAppTarget.CONSUMER))).thenReturn(true);
        // 2026-12-07 行为变更：当场**只发订阅消息**，短信改由延时任务在满 delay 后发，
        // 所以这里不再 stub remindBySms（否则 UnnecessaryStubbing 报红），并断言当场不发短信。
        when(unpaidDunningService.remindByOfficial(any(), any(), anyLong()))
                .thenReturn(new UnpaidDunningService.DunningResult(false, "NONE", "未配置公众号催付模板"));

        service.remind(100L, "O-REMIND");

        verify(unpaidDunningService, never()).remindBySms(any(), anyBoolean());

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, String>> data = ArgumentCaptor.forClass(Map.class);
        verify(weChatMiniAppClient).sendSubscribeMessage(eq("openid-1"), eq("consumer-tpl"),
                eq("pages/orders/orders"), data.capture(), eq(MiniAppTarget.CONSUMER));
        assertEquals(Set.of("thing8", "thing2"), data.getValue().keySet());
        assertEquals("待支付订单提醒", data.getValue().get("thing8"));
        assertTrue(data.getValue().get("thing2").startsWith("¥12.00 "));
        assertTrue(data.getValue().get("thing2").matches("¥12\\.00 \\d{2}-\\d{2} \\d{2}:\\d{2}"));
    }

    /**
     * A（2026-12-31 第三轮复审）：订单列已退 300 但流水无 REFUND 行时，催缴金额必须扣这 300
     * （有效实收 700 ⇒ 欠 300），旧口径会按 1000 少报/不催。
     */
    @Test
    void remind_excessRefundColumn_reportsNetUnpaidAmount() {
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-EXC-REMIND");
        order.setUserId(10001L);
        order.setDeviceId("CAB-1");
        order.setStatus("PENDING");
        order.setTotalAmountCents(1000);
        order.setPaidAmountCents(1000);
        order.setRefundedCents(300);
        when(orderRepository.findByIdForUpdate("O-EXC-REMIND")).thenReturn(Optional.of(order));
        when(auditLogRepository.findByTargetTypeAndTargetIdOrderByCreatedAtAsc("ORDER", "O-EXC-REMIND"))
                .thenReturn(List.of());
        when(unpaidDunningService.remindByOfficial(any(), any(), anyLong()))
                .thenReturn(new UnpaidDunningService.DunningResult(false, "NONE", "未配置公众号催付模板"));
        when(userInfoRepository.findById(10001L)).thenReturn(Optional.empty());

        service.remind(100L, "O-EXC-REMIND");

        verify(unpaidDunningService).remindByOfficial(any(), any(), eq(300L));
    }

    // ── A1（2027-01-02 复审）：混合未物化基数单扣款前拦截（绝不先扣后 409）──────────────

    /**
     * A1：历史已付 400 / 应付 1000 / 无 HISTORICAL_BASE 标记行 ⇒ 补缴在**扣款前**被拦
     * （409 + HIGH `CHARGE_BLOCKED_UNMAT_BASE`），一分未扣、订单保持 PENDING。
     */
    @Test
    void collectByUser_unmaterializedBase_blockedBeforeCharge_noMoneyMoves() {
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-UNMAT-BLK");
        order.setUserId(10001L);
        order.setStatus("PENDING");
        order.setSessionId("S-UNMAT");
        order.setTotalAmountCents(1000);
        order.setPaidAmountCents(400);

        when(distributedLockService.tryLock(
                OrderPaymentService.orderPaymentLockKey("O-UNMAT-BLK"), 60L, 5L)).thenReturn(true);
        when(orderRepository.findByIdForUpdate("O-UNMAT-BLK")).thenReturn(Optional.of(order));
        when(orderPaymentService.netCompletedCents("O-UNMAT-BLK")).thenReturn(0);
        when(orderPaymentService.chargedCompletedCents("O-UNMAT-BLK")).thenReturn(0);
        org.mockito.Mockito.doThrow(new ResponseStatusException(HttpStatus.CONFLICT,
                        "订单含未核验的历史冻结实收（未物化基数 400 分），补缴前需人工核验；已拒绝扣款"))
                .when(orderPaymentService).guardUnmaterializedBaseBeforeCharge(order);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.collectByUser(10001L, "O-UNMAT-BLK", null));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(orderPaymentService).guardUnmaterializedBaseBeforeCharge(order);
        // 扣款前被拦：任何扣款入口都不得被调用（一分未扣）
        verify(orderPaymentService, never()).resolveChargePlan(any(), any());
        verify(orderPaymentService, never()).chargeOrderWithPlan(any(), any(), any());
        verify(orderPaymentService, never()).chargeOrder(any(), any());
        assertEquals("PENDING", order.getStatus(), "被拦后订单保持待支付");
    }

    /**
     * A1：同幂等键重试仍然被拦、仍然一分未扣（不重复扣、也不因失败把订单短路成已付/已关）。
     */
    @Test
    void collectByUser_unmaterializedBase_retryStillBlocked_noDoubleCharge_noShortCircuit() {
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-UNMAT-RETRY");
        order.setUserId(10001L);
        order.setStatus("PENDING");
        order.setSessionId("S-UNMAT-R");
        order.setTotalAmountCents(1000);
        order.setPaidAmountCents(400);

        when(distributedLockService.tryLock(
                OrderPaymentService.orderPaymentLockKey("O-UNMAT-RETRY"), 60L, 5L)).thenReturn(true);
        when(orderRepository.findByIdForUpdate("O-UNMAT-RETRY")).thenReturn(Optional.of(order));
        when(orderPaymentService.netCompletedCents("O-UNMAT-RETRY")).thenReturn(0);
        when(orderPaymentService.chargedCompletedCents("O-UNMAT-RETRY")).thenReturn(0);
        org.mockito.Mockito.doThrow(new ResponseStatusException(HttpStatus.CONFLICT,
                        "订单含未核验的历史冻结实收（未物化基数 400 分），补缴前需人工核验；已拒绝扣款"))
                .when(orderPaymentService).guardUnmaterializedBaseBeforeCharge(order);

        for (int i = 0; i < 2; i++) {
            ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                    () -> service.collectByUser(10001L, "O-UNMAT-RETRY", null));
            assertEquals(HttpStatus.CONFLICT, ex.getStatusCode(), "第 " + (i + 1) + " 次重试仍被拦");
        }
        verify(orderPaymentService, times(2)).guardUnmaterializedBaseBeforeCharge(order);
        verify(orderPaymentService, never()).chargeOrderWithPlan(any(), any(), any());
        verify(orderPaymentService, never()).chargeOrder(any(), any());
        assertEquals("PENDING", order.getStatus(), "多次被拦不得短路成已付/已关");
    }

    /**
     * A1：人工核验并物化基数（HISTORICAL_BASE 400）后，补缴 600 可正常收口 PAID
     * （独立来源毛额 = 流水 600 + 基数 400 = 1000 ≥ 应付），且 guard 在 resolveChargePlan 之前。
     */
    @Test
    void collectByUser_afterBaseMaterialized_chargesDifferenceAndFinalizes() {
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-UNMAT-MAT");
        order.setUserId(10001L);
        order.setStatus("PENDING");
        order.setSessionId("S-UNMAT-M");
        order.setTotalAmountCents(1000);
        order.setPaidAmountCents(400);

        when(distributedLockService.tryLock(
                OrderPaymentService.orderPaymentLockKey("O-UNMAT-MAT"), 60L, 5L)).thenReturn(true);
        when(orderRepository.findByIdForUpdate("O-UNMAT-MAT")).thenReturn(Optional.of(order));
        // 物化后：独立来源毛额 = 流水毛额 + 显式基数 400（扣 600 前 0+400=400，扣后 600+400=1000）
        java.util.concurrent.atomic.AtomicBoolean charged = new java.util.concurrent.atomic.AtomicBoolean(false);
        when(orderPaymentService.netCompletedCents("O-UNMAT-MAT")).thenAnswer(inv -> charged.get() ? 1000 : 0);
        when(orderPaymentService.chargedCompletedCents("O-UNMAT-MAT")).thenAnswer(inv -> charged.get() ? 600 : 0);
        when(orderPaymentService.historicalBaseCents("O-UNMAT-MAT")).thenReturn(400);
        when(orderPaymentService.resolveChargePlan(any(), any())).thenReturn(
                OrderPaymentService.ChargePlan.of(OrderPaymentService.ChargeLeg.BALANCE));
        org.mockito.Mockito.doAnswer(inv -> {
            charged.set(true);
            return null;
        }).when(orderPaymentService).chargeOrderWithPlan(any(), any(), any());
        when(couponService.selectBestCoupon(eq(10001L), eq(1000), any()))
                .thenReturn(java.util.Optional.empty());

        service.collectByUser(10001L, "O-UNMAT-MAT", null);

        assertEquals("PAID", order.getStatus(), "物化基数后补缴 600 应能收口 PAID");
        verify(orderPaymentService).guardUnmaterializedBaseBeforeCharge(order);
        verify(orderPaymentService).chargeOrderWithPlan(eq(order), isNull(), any());
    }

    /**
     * A2（2027-01-02 复审）：excess 全额流水单（流水 CHARGE 1000 已完成 + 订单列 refunded_cents=300、
     * 流水无 REFUND 行 ⇒ 有效实收 700）——collectByUser 按差额 300 补收后能收口 PAID
     * （独立来源净实收 = 毛额 1300 − 已退 300 = 1000 ≥ 应付 1000）。
     */
    @Test
    void collectByUser_excessRefundNetShortfall_chargesDifferenceAndFinalizes() {
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-EXC-1");
        order.setUserId(10001L);
        order.setStatus("PENDING");
        order.setSessionId("S-EXC");
        order.setTotalAmountCents(1000);
        order.setPaidAmountCents(1000);
        order.setRefundedCents(300);

        when(distributedLockService.tryLock(
                OrderPaymentService.orderPaymentLockKey("O-EXC-1"), 60L, 5L)).thenReturn(true);
        when(orderRepository.findByIdForUpdate("O-EXC-1")).thenReturn(Optional.of(order));
        // 补收差额 300 前：流水毛额 1000（有效实收 700）；补收后：流水毛额 1300（有效实收 1000）
        java.util.concurrent.atomic.AtomicBoolean charged = new java.util.concurrent.atomic.AtomicBoolean(false);
        when(orderPaymentService.chargedCompletedCents("O-EXC-1")).thenAnswer(inv -> charged.get() ? 1300 : 1000);
        when(orderPaymentService.netCompletedCents("O-EXC-1")).thenAnswer(inv -> charged.get() ? 1300 : 1000);
        when(orderPaymentService.resolveChargePlan(any(), any())).thenReturn(
                OrderPaymentService.ChargePlan.of(OrderPaymentService.ChargeLeg.BALANCE));
        org.mockito.Mockito.doAnswer(inv -> {
            charged.set(true);
            return null;
        }).when(orderPaymentService).chargeOrderWithPlan(any(), any(), any());
        when(couponService.selectBestCoupon(eq(10001L), eq(1000), any()))
                .thenReturn(java.util.Optional.empty());

        service.collectByUser(10001L, "O-EXC-1", null);

        assertEquals("PAID", order.getStatus(), "差额补收 300 后（净额 1000）应能收口 PAID");
        verify(orderPaymentService).chargeOrderWithPlan(eq(order), isNull(), any());
        assertEquals(0, orderPaymentService.unpaidCents(order), "收口后未收归 0");
    }

    /** A1：guard 必须在 resolveChargePlan（选腿）之前调用（扣款前拦截，不是扣款后）。 */
    @Test
    void collectByUser_guardRunsBeforeResolveChargePlan() {
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-GUARD-ORDER");
        order.setUserId(10001L);
        order.setStatus("PENDING");
        order.setSessionId("S-GUARD");
        order.setTotalAmountCents(1000);
        order.setPaidAmountCents(0);

        when(distributedLockService.tryLock(
                OrderPaymentService.orderPaymentLockKey("O-GUARD-ORDER"), 60L, 5L)).thenReturn(true);
        when(orderRepository.findByIdForUpdate("O-GUARD-ORDER")).thenReturn(Optional.of(order));
        when(orderPaymentService.netCompletedCents("O-GUARD-ORDER")).thenReturn(0, 1000);
        when(orderPaymentService.resolveChargePlan(any(), any())).thenReturn(
                OrderPaymentService.ChargePlan.of(OrderPaymentService.ChargeLeg.BALANCE));
        when(couponService.selectBestCoupon(eq(10001L), eq(1000), any()))
                .thenReturn(java.util.Optional.empty());

        service.collectByUser(10001L, "O-GUARD-ORDER", null);

        org.mockito.InOrder inOrder = org.mockito.Mockito.inOrder(orderPaymentService);
        inOrder.verify(orderPaymentService).guardUnmaterializedBaseBeforeCharge(order);
        inOrder.verify(orderPaymentService, org.mockito.Mockito.atLeastOnce()).resolveChargePlan(order, null);
        inOrder.verify(orderPaymentService).chargeOrderWithPlan(eq(order), isNull(), any());
    }

    // ── A3（2027-01-02 复审）：催缴两通道走 unpaidCents 单一口径，未付 0 不发 ────────────

    /** A3：回退模板（通用消费者模板）金额也走未收差额，不按应付全额报高。 */
    @Test
    void remind_fallbackTemplate_usesUnpaidDifference() {
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-FALLBACK");
        order.setUserId(10001L);
        order.setDeviceId("CAB-1");
        order.setStatus("PENDING");
        order.setTotalAmountCents(1200);
        order.setPaidAmountCents(400);
        when(orderRepository.findByIdForUpdate("O-FALLBACK")).thenReturn(Optional.of(order));
        when(auditLogRepository.findByTargetTypeAndTargetIdOrderByCreatedAtAsc("ORDER", "O-FALLBACK"))
                .thenReturn(List.of());
        UserInfo user = new UserInfo();
        user.setUserId(10001L);
        user.setWxOpenId("openid-1");
        when(userInfoRepository.findById(10001L)).thenReturn(Optional.of(user));
        // 专用模板未配置 ⇒ 回退通用消费者模板（旧实现在这里按 total 报 ¥12.00）
        when(systemConfigService.getValue(anyString(), anyString())).thenReturn("");
        when(weChatMiniAppProperties.resolveConsumerTemplateId()).thenReturn("consumer-tpl");
        when(weChatMiniAppClient.sendSubscribeMessage(eq("openid-1"), eq("consumer-tpl"),
                eq("pages/orders/orders"), anyMap(), eq(MiniAppTarget.CONSUMER))).thenReturn(true);
        when(unpaidDunningService.remindByOfficial(any(), any(), anyLong()))
                .thenReturn(new UnpaidDunningService.DunningResult(false, "NONE", "未配置公众号催付模板"));

        service.remind(100L, "O-FALLBACK");

        verify(unpaidDunningService).remindByOfficial(any(), any(), eq(800L));
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, String>> data = ArgumentCaptor.forClass(Map.class);
        verify(weChatMiniAppClient).sendSubscribeMessage(eq("openid-1"), eq("consumer-tpl"),
                eq("pages/orders/orders"), data.capture(), eq(MiniAppTarget.CONSUMER));
        assertTrue(data.getValue().get("thing2").startsWith("¥8.00 "),
                "回退模板金额应为未收差额 8.00：" + data.getValue().get("thing2"));
    }

    /** A3：已付足（未收 0）⇒ 两个通道都不发催缴。 */
    @Test
    void remind_paidInFull_skipsAllChannels() {
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-PAIDFULL");
        order.setUserId(10001L);
        order.setDeviceId("CAB-1");
        order.setStatus("PENDING");
        order.setTotalAmountCents(1000);
        order.setPaidAmountCents(1000);
        when(orderRepository.findByIdForUpdate("O-PAIDFULL")).thenReturn(Optional.of(order));

        UnpaidOrderActionResultDto result = service.remind(100L, "O-PAIDFULL");

        assertFalse(result.notified(), "已付足不得发催缴");
        assertTrue(result.message().contains("已付足"), result.message());
        verify(unpaidDunningService, never()).remindByOfficial(any(), any(), anyLong());
        verify(weChatMiniAppClient, never()).sendSubscribeMessage(anyString(), anyString(), anyString(),
                anyMap(), any());
        verify(unpaidDunningService, never()).remindBySms(any(), anyBoolean());
    }

    /** A3：自动短信档（批量催缴）遇到已付足单直接跳过（不调 remindBySms、不打标）。 */
    @Test
    void autoRemind_smsBand_skipsPaidInFullOrder() {
        when(systemConfigService.getInt(SystemConfigService.UNPAID_SMS_DELAY_MINUTES, 720)).thenReturn(720);
        when(systemConfigService.getInt(SystemConfigService.UNPAID_CALL_AFTER_MINUTES, 1440)).thenReturn(1440);
        when(systemConfigService.getInt(SystemConfigService.UNPAID_CALL_MIN_CENTS, 2000)).thenReturn(2000);
        CabinetOrder paidFull = new CabinetOrder();
        paidFull.setOrderId("O-AUTO-PAID");
        paidFull.setUserId(10001L);
        paidFull.setStatus("PENDING");
        paidFull.setTotalAmountCents(1000);
        paidFull.setPaidAmountCents(1000);
        paidFull.setCreatedAt(java.time.Instant.now().minus(java.time.Duration.ofHours(13)));

        when(orderRepository.findPendingForCallTodo(any(), any(), any(), eq(200))).thenReturn(List.of());
        when(orderRepository.findPendingForSmsDunning(any(), any(), any(), eq(200)))
                .thenReturn(List.of(paidFull), List.of());
        when(payScoreOrderMapper.findByOrderId("O-AUTO-PAID")).thenReturn(List.of());

        service.autoRemindUnpaidOrders();

        verify(unpaidDunningService, never()).remindBySms(any(), anyBoolean());
        verify(orderRepository, never()).markSmsDunned(any(), any());
    }

    // ── MA-154：支付入口的归属闸（钱会动的那条；此前只钉过「锁忙」与本人正向）──────

    @Test
    void collectByUser_foreignUser_notFoundAndNothingCharged() {
        CabinetOrder other = new CabinetOrder();
        other.setOrderId("O-OWN");
        other.setUserId(20002L);
        other.setStatus("PENDING");
        other.setSessionId("S-OWN");
        other.setTotalAmountCents(500);
        when(distributedLockService.tryLock(
                OrderPaymentService.orderPaymentLockKey("O-OWN"), 60L, 5L)).thenReturn(true);
        when(orderRepository.findByIdForUpdate("O-OWN")).thenReturn(Optional.of(other));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.collectByUser(10001L, "O-OWN", null));

        assertEquals(HttpStatus.NOT_FOUND, ex.getStatusCode(),
                "他人订单要回 404（不确认订单号存在），而且绝不能走到扣款");
        verify(orderLineRepository, never()).findByOrderId("O-OWN");
        verify(orderRepository, never()).save(any(CabinetOrder.class));
    }

    @Test
    void collectByUser_owner_passesOwnershipGate() {
        // 正向对照：本人过得了归属门——用「状态非 PENDING」的 409 证明失败原因不是归属，
        // 否则「闸写反成只放行非本人」也能让上一条保持绿
        CabinetOrder mine = new CabinetOrder();
        mine.setOrderId("O-MINE");
        mine.setUserId(10001L);
        mine.setStatus("PAID");
        when(distributedLockService.tryLock(
                OrderPaymentService.orderPaymentLockKey("O-MINE"), 60L, 5L)).thenReturn(true);
        when(orderRepository.findByIdForUpdate("O-MINE")).thenReturn(Optional.of(mine));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.collectByUser(10001L, "O-MINE", null));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode(), "应停在状态门而不是归属门");
    }

    @Test
    void collectByUser_acquiresLockAndLoadsOrderForUpdate() {
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-OK");
        order.setUserId(10001L);
        order.setStatus("PENDING");
        order.setSessionId("S-1");
        order.setTotalAmountCents(500);

        when(distributedLockService.tryLock(
                OrderPaymentService.orderPaymentLockKey("O-OK"), 60L, 5L))
                .thenReturn(true);
        when(orderRepository.findByIdForUpdate("O-OK")).thenReturn(Optional.of(order));
        // W-1：prepare 读净额 0，扣款落账后 finalize 证据断言读净额 500（覆盖应付）
        when(orderPaymentService.netCompletedCents("O-OK")).thenReturn(0, 500);
        when(orderLineRepository.findByOrderId("O-OK")).thenReturn(java.util.List.of());
        when(couponService.selectBestCoupon(eq(10001L), eq(500), any())).thenReturn(java.util.Optional.empty());
        when(settlementService.getOrderBySession("S-1")).thenReturn(null);

        service.collectByUser(10001L, "O-OK", null);

        org.mockito.Mockito.verify(orderRepository, org.mockito.Mockito.atLeastOnce())
                .findByIdForUpdate("O-OK");
        org.mockito.Mockito.verify(distributedLockService).unlock(OrderPaymentService.orderPaymentLockKey("O-OK"));
    }

    /**
     * CB-082：活动价 PENDING 单补扣时不得再叠券——与结算主链同口径（活动优先）。
     */
    @Test
    void collectByUser_activityOrder_doesNotStackCoupon() {
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-ACT");
        order.setUserId(10001L);
        order.setStatus("PENDING");
        order.setSessionId("S-ACT");
        order.setDeviceId("CAB-ACT");
        order.setActivityDiscountCents(150);
        order.setTotalAmountCents(1026);
        CabinetOrderLine line = new CabinetOrderLine();
        line.setSkuId("SKU-A");
        line.setQuantity(3);
        line.setUnitPriceCents(342);
        line.setLineAmountCents(1026);
        order.setLines(new java.util.ArrayList<>(List.of(line)));

        when(distributedLockService.tryLock(
                OrderPaymentService.orderPaymentLockKey("O-ACT"), 60L, 5L))
                .thenReturn(true);
        when(orderRepository.findByIdForUpdate("O-ACT")).thenReturn(Optional.of(order));
        when(orderPaymentService.netCompletedCents("O-ACT")).thenReturn(0, 1026); // W-1 finalize 证据
        when(settlementService.getOrderBySession("S-ACT")).thenReturn(null);

        service.collectByUser(10001L, "O-ACT", null);

        verify(couponService, never()).selectBestCoupon(any(), anyInt(), any());
        assertEquals(1026, order.getTotalAmountCents(), "活动价必须保持，不得再减券");
        assertEquals(0, order.getCouponDiscountCents());
        assertNull(order.getCouponId());
    }

    /** F1-C 净额三分支①：冲抵净额已覆盖应付 ⇒ 直接收口 PAID，绝不重复扣款。 */
    @Test
    void collectByUser_whenNetCoversFull_marksPaidWithoutCharge() {
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-NET-FULL");
        order.setUserId(10001L);
        order.setStatus("PENDING");
        order.setSessionId("S-2");
        order.setTotalAmountCents(350);

        when(distributedLockService.tryLock(
                OrderPaymentService.orderPaymentLockKey("O-NET-FULL"), 60L, 5L))
                .thenReturn(true);
        when(orderRepository.findByIdForUpdate("O-NET-FULL")).thenReturn(Optional.of(order));
        when(orderPaymentService.netCompletedCents("O-NET-FULL")).thenReturn(350);

        service.collectByUser(10001L, "O-NET-FULL", null);

        assertEquals("PAID", order.getStatus(), "F1-C：净额覆盖应付必须直接收口");
        org.mockito.Mockito.verify(orderPaymentService, org.mockito.Mockito.never())
                .chargeOrder(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        org.mockito.Mockito.verify(distributedLockService).unlock(
                OrderPaymentService.orderPaymentLockKey("O-NET-FULL"));
    }

    /**
     * P0-2（2026-12-31）：历史已付单无 payment_operation 流水，paid_amount_cents=300 覆盖应付
     * ⇒ /pay（collectByUser）必须直接收口 PAID，绝不发起二次扣款。
     */
    @Test
    void collectByUser_historicalPaidNoLedger_marksPaidWithoutCharge() {
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-HIST-PAID");
        order.setUserId(10001L);
        order.setStatus("PENDING");
        order.setSessionId("S-HIST");
        order.setTotalAmountCents(300);
        order.setPaidAmountCents(300);
        order.setPaymentOperationId("OP-HIST");

        when(distributedLockService.tryLock(
                OrderPaymentService.orderPaymentLockKey("O-HIST-PAID"), 60L, 5L))
                .thenReturn(true);
        when(orderRepository.findByIdForUpdate("O-HIST-PAID")).thenReturn(Optional.of(order));
        when(orderPaymentService.netCompletedCents("O-HIST-PAID")).thenReturn(0);

        service.collectByUser(10001L, "O-HIST-PAID", null);

        assertEquals("PAID", order.getStatus(), "historical paid order must close PAID from paidAmountCents fact");
        org.mockito.Mockito.verify(orderPaymentService, org.mockito.Mockito.never())
                .resolveChargePlan(any(), any());
        org.mockito.Mockito.verify(orderPaymentService, org.mockito.Mockito.never())
                .chargeOrder(any(), any());
        org.mockito.Mockito.verify(orderPaymentService, org.mockito.Mockito.never())
                .chargeOrderWithPlan(any(), any(), any());
    }

    /**
     * P1-2（2026-12-31 复审）：收口证据只认独立来源（流水毛额 + 显式历史基数），不得自证——
     * 冻结实收 400 没有流水也没有 HISTORICAL_BASE 标记时，补缴收口必须拒绝（保持 PENDING）
     * 并落 HIGH 卡（FINALIZE_PAID_BASE_UNVERIFIED）转人工核验。
     */
    @Test
    void collectByUser_unmaterializedFrozenBase_refusesFinalizeAndReportsHigh() {
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-BASE-UNVERIFIED");
        order.setUserId(10001L);
        order.setStatus("PENDING");
        order.setSessionId("S-BASE");
        order.setTotalAmountCents(1000);
        order.setPaidAmountCents(400);

        when(distributedLockService.tryLock(
                OrderPaymentService.orderPaymentLockKey("O-BASE-UNVERIFIED"), 60L, 5L)).thenReturn(true);
        when(orderRepository.findByIdForUpdate("O-BASE-UNVERIFIED")).thenReturn(Optional.of(order));
        when(orderPaymentService.netCompletedCents("O-BASE-UNVERIFIED")).thenReturn(0);
        when(orderPaymentService.chargedCompletedCents("O-BASE-UNVERIFIED")).thenReturn(0);
        when(orderPaymentService.resolveChargePlan(any(), any())).thenReturn(
                OrderPaymentService.ChargePlan.of(OrderPaymentService.ChargeLeg.BALANCE));
        when(couponService.selectBestCoupon(eq(10001L), eq(1000), any()))
                .thenReturn(java.util.Optional.empty());

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.collectByUser(10001L, "O-BASE-UNVERIFIED", null));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertEquals("PENDING", order.getStatus(), "证据不足必须保持待支付，不得置 PAID");
        verify(opsExceptionService).reportHighIndependent(
                eq("FINALIZE_PAID_BASE_UNVERIFIED"), any(), any(), any(), contains("未物化基数"));
    }

    /** P1-2：刚好足额 / 多收 都能收口；零元单无需证据。 */
    @Test
    void collectByUser_exactAndOverpay_finalizePaid() {
        CabinetOrder exact = new CabinetOrder();
        exact.setOrderId("O-EXACT");
        exact.setUserId(10001L);
        exact.setStatus("PENDING");
        exact.setSessionId("S-EXACT");
        exact.setTotalAmountCents(350);
        when(distributedLockService.tryLock(
                OrderPaymentService.orderPaymentLockKey("O-EXACT"), 60L, 5L)).thenReturn(true);
        when(orderRepository.findByIdForUpdate("O-EXACT")).thenReturn(Optional.of(exact));
        when(orderPaymentService.netCompletedCents("O-EXACT")).thenReturn(350);
        service.collectByUser(10001L, "O-EXACT", null);
        assertEquals("PAID", exact.getStatus(), "刚好足额应收口 PAID");

        CabinetOrder over = new CabinetOrder();
        over.setOrderId("O-OVER");
        over.setUserId(10001L);
        over.setStatus("PENDING");
        over.setSessionId("S-OVER");
        over.setTotalAmountCents(350);
        when(distributedLockService.tryLock(
                OrderPaymentService.orderPaymentLockKey("O-OVER"), 60L, 5L)).thenReturn(true);
        when(orderRepository.findByIdForUpdate("O-OVER")).thenReturn(Optional.of(over));
        when(orderPaymentService.netCompletedCents("O-OVER")).thenReturn(400);
        service.collectByUser(10001L, "O-OVER", null);
        assertEquals("PAID", over.getStatus(), "多收（400 ≥ 350）也应能收口");
    }

    /** P0-2 部分支付口径：历史单 paid_amount_cents=400/1000 未付足 ⇒ 仍需走补缴（不误判已付）。 */
    @Test
    void collectByUser_historicalPartialPaid_stillNeedsCollect() {
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-HIST-PART");
        order.setUserId(10001L);
        order.setStatus("PENDING");
        order.setSessionId("S-HIST-PART");
        order.setTotalAmountCents(1000);
        order.setPaidAmountCents(400);

        when(distributedLockService.tryLock(
                OrderPaymentService.orderPaymentLockKey("O-HIST-PART"), 60L, 5L))
                .thenReturn(true);
        when(orderRepository.findByIdForUpdate("O-HIST-PART")).thenReturn(Optional.of(order));
        when(orderPaymentService.netCompletedCents("O-HIST-PART")).thenReturn(0, 1000);
        when(orderPaymentService.resolveChargePlan(any(), any())).thenReturn(
                OrderPaymentService.ChargePlan.of(OrderPaymentService.ChargeLeg.BALANCE));
        when(couponService.selectBestCoupon(eq(10001L), eq(1000), any()))
                .thenReturn(java.util.Optional.empty());

        service.collectByUser(10001L, "O-HIST-PART", null);

        assertEquals("PAID", order.getStatus());
        org.mockito.Mockito.verify(orderPaymentService, org.mockito.Mockito.atLeastOnce()).resolveChargePlan(order, null);
        org.mockito.Mockito.verify(orderPaymentService).chargeOrderWithPlan(eq(order), isNull(), any());
    }

    /** F1-C 净额三分支②：净额部分覆盖（F1 竞态单）⇒ 委托 chargeOrder 按净额口径只补差额。 */
    /** B1-B1 结构验证：prepare/finalize 在 tx 内，渠道 HTTP 在 tx 外（真栈 pg_locks 需真实慢渠道）。 */
    @Test
    void channelCharge_runsOutsideFinalizeTransaction() {
        CabinetOrder order = reconcileOrder(100);
        order.setStatus("PENDING");
        when(distributedLockService.tryLock(
                OrderPaymentService.orderPaymentLockKey("O-R"), 60L, 5L)).thenReturn(true);
        when(orderRepository.findByIdForUpdate("O-R")).thenReturn(Optional.of(order));
        when(orderRepository.save(any())).thenAnswer(inv -> {
            TrackingTxManager.SAVE_IN_TX.compareAndSet(null, TrackingTxManager.ACTIVE.get());
            return null;
        });
        when(orderPaymentService.netCompletedCents("O-R")).thenReturn(0, 100); // W-1 finalize 证据
        when(orderPaymentService.resolveChargePlan(any(), any())).thenReturn(
                OrderPaymentService.ChargePlan.of(OrderPaymentService.ChargeLeg.CHANNEL, "WECHAT"));
        org.mockito.Mockito.doAnswer(inv -> {
            TrackingTxManager.CHARGE_IN_TX.set(TrackingTxManager.ACTIVE.get());
            return null;
        }).when(orderPaymentService).chargeOrderWithPlan(any(), any(), any());

        service.collectByUser(10001L, "O-R", null);

        assertTrue(Boolean.TRUE.equals(TrackingTxManager.SAVE_IN_TX.get()), "选券/收口必须在事务内");
        assertFalse(Boolean.TRUE.equals(TrackingTxManager.CHARGE_IN_TX.get()), "渠道调用必须在事务外");
    }

    /** 内存事务管理器：只为观察回调时是否处于事务内，不接真实 DataSource。 */
    static final class TrackingTxManager implements org.springframework.transaction.PlatformTransactionManager {
        static final ThreadLocal<Boolean> ACTIVE = ThreadLocal.withInitial(() -> false);
        static final ThreadLocal<Boolean> CHARGE_IN_TX = new ThreadLocal<>();
        static final java.util.concurrent.atomic.AtomicReference<Boolean> SAVE_IN_TX =
                new java.util.concurrent.atomic.AtomicReference<>();

        @Override
        public org.springframework.transaction.TransactionStatus getTransaction(
                org.springframework.transaction.TransactionDefinition definition) {
            ACTIVE.set(true);
            return new org.springframework.transaction.support.SimpleTransactionStatus();
        }

        @Override
        public void commit(org.springframework.transaction.TransactionStatus status) {
            ACTIVE.set(false);
        }

        @Override
        public void rollback(org.springframework.transaction.TransactionStatus status) {
            ACTIVE.set(false);
        }
    }

    /** B1-B2：reconciler 查到 SUCCESS ⇒ 补记流水 + 收口 PAID。 */
    @Test
    void reconcileChargePending_success_finalizesPaid() {
        CabinetOrder order = reconcileOrder(100);
        when(distributedLockService.tryLock(
                OrderPaymentService.orderPaymentLockKey("O-R"), 60L, 5L)).thenReturn(true);
        when(orderPaymentService.hasChargePending("O-R")).thenReturn(true);
        when(orderRepository.findById("O-R")).thenReturn(Optional.of(order));
        when(orderRepository.findByIdForUpdate("O-R")).thenReturn(Optional.of(order));
        when(orderPaymentService.netCompletedCents("O-R")).thenReturn(100); // W-1 finalize 证据

        boolean ok = service.reconcileChargePending("O-R", 100, "WECHAT", 40, "TXN-R");

        assertTrue(ok);
        assertEquals("PAID", order.getStatus());
        verify(orderPaymentService).recordReconciledCharge(order, 100, "WECHAT", 40, "TXN-R");
        verify(distributedLockService).unlock(OrderPaymentService.orderPaymentLockKey("O-R"));
    }

    /** B1-B2：总额与痕迹不一致 ⇒ 只记流水/终结痕迹 + 告警，不擅自置 PAID。 */
    @Test
    void reconcileChargePending_amountMismatch_alertsWithoutMarkingPaid() {
        CabinetOrder order = reconcileOrder(90);
        when(distributedLockService.tryLock(
                OrderPaymentService.orderPaymentLockKey("O-R"), 60L, 5L)).thenReturn(true);
        when(orderPaymentService.hasChargePending("O-R")).thenReturn(true);
        when(orderRepository.findById("O-R")).thenReturn(Optional.of(order));

        boolean ok = service.reconcileChargePending("O-R", 100, "WECHAT", 40, "TXN-R");

        assertFalse(ok);
        assertEquals("PENDING", order.getStatus());
        verify(orderPaymentService).recordReconciledCharge(order, 100, "WECHAT", 40, "TXN-R");
        verify(orderPaymentService).finalizeChargePending("O-R", "TXN-R");
        verify(opsExceptionService).reportHighIndependent(eq("CHARGE_PENDING_RECONCILE_MANUAL"),
                any(), any(), eq("渠道扣款成功但无法自动收口"), contains("订单总额"));
    }

    private static CabinetOrder reconcileOrder(int totalCents) {
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-R");
        order.setUserId(10001L);
        order.setStatus("PENDING");
        order.setSessionId("S-R");
        order.setDeviceId("DEV-R");
        order.setTotalAmountCents(totalCents);
        return order;
    }

    @Test
    void collectByUser_whenNetPartial_delegatesRemainderCharge() {
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-NET-PART");
        order.setUserId(10001L);
        order.setStatus("PENDING");
        order.setSessionId("S-2");
        order.setTotalAmountCents(350);

        when(distributedLockService.tryLock(
                OrderPaymentService.orderPaymentLockKey("O-NET-PART"), 60L, 5L))
                .thenReturn(true);
        when(orderRepository.findByIdForUpdate("O-NET-PART")).thenReturn(Optional.of(order));
        // 净额 200（F1 竞态保留的冲抵），差额 150 由 chargeOrder 净额口径补扣
        when(orderPaymentService.netCompletedCents("O-NET-PART")).thenReturn(200, 350); // 差额落账后净额覆盖
        when(couponService.selectBestCoupon(eq(10001L), eq(350), any())).thenReturn(java.util.Optional.empty());

        service.collectByUser(10001L, "O-NET-PART", null);

        assertEquals("PAID", order.getStatus());
        org.mockito.Mockito.verify(orderPaymentService, org.mockito.Mockito.times(1))
                .chargeOrder(order, null);
    }

    private CabinetOrder asyncOrder(String orderId) {
        CabinetOrder order = new CabinetOrder();
        order.setOrderId(orderId);
        order.setUserId(10001L);
        order.setStatus("PENDING");
        order.setSessionId("S-" + orderId);
        order.setTotalAmountCents(350);
        when(distributedLockService.tryLock(
                OrderPaymentService.orderPaymentLockKey(orderId), 60L, 5L)).thenReturn(true);
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(orderPaymentService.resolveChargePlan(any(), any())).thenReturn(
                OrderPaymentService.ChargePlan.of(OrderPaymentService.ChargeLeg.ASYNC));
        return order;
    }

    /** W-1：支付分 ASYNC 腿无实收证据 ⇒ 保持 PENDING，不置 PAID/不分账，等 DONE 回调。 */
    @Test
    void collectByUser_asyncPayScoreLeg_keepsPendingWithoutFinalize() {
        CabinetOrder order = asyncOrder("O-ASYNC");
        when(orderPaymentService.netCompletedCents("O-ASYNC")).thenReturn(0);

        service.collectByUser(10001L, "O-ASYNC", null);

        assertEquals("PENDING", order.getStatus());
        verify(orderPaymentService, times(1)).chargeOrder(order, null);
        verify(revenueSplitService, never()).recordSplit(any());
    }

    /** W-1：ASYNC 腿回落同步扣款且净实收覆盖应付 ⇒ 收口 PAID（钱到账不留欠款态）。 */
    @Test
    void collectByUser_asyncLegFellBackToSyncCharge_finalizesPaid() {
        CabinetOrder order = asyncOrder("O-ASYNC-SYNC");
        when(orderPaymentService.netCompletedCents("O-ASYNC-SYNC")).thenReturn(0, 350, 350);
        when(orderRepository.findById("O-ASYNC-SYNC")).thenReturn(Optional.of(order));

        service.collectByUser(10001L, "O-ASYNC-SYNC", null);

        assertEquals("PAID", order.getStatus());
        verify(revenueSplitService, times(1)).recordSplit(order);
    }

    /** W-1：渠道腿扣款未落账（净实收不足且无支付分 DONE 证据）⇒ finalize 拒绝置 PAID。 */
    @Test
    void collectByUser_channelLegWithoutPaidEvidence_refusesPaid() {
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-NOEVID");
        order.setUserId(10001L);
        order.setStatus("PENDING");
        order.setSessionId("S-NOEVID");
        order.setTotalAmountCents(350);
        when(distributedLockService.tryLock(
                OrderPaymentService.orderPaymentLockKey("O-NOEVID"), 60L, 5L)).thenReturn(true);
        when(orderRepository.findByIdForUpdate("O-NOEVID")).thenReturn(Optional.of(order));
        when(orderPaymentService.netCompletedCents("O-NOEVID")).thenReturn(0);
        when(orderPaymentService.resolveChargePlan(any(), any())).thenReturn(
                OrderPaymentService.ChargePlan.of(OrderPaymentService.ChargeLeg.CHANNEL, "WECHAT"));
        when(payScoreOrderMapper.findByOrderId("O-NOEVID")).thenReturn(List.of());

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.collectByUser(10001L, "O-NOEVID", null));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertEquals("PENDING", order.getStatus());
        verify(revenueSplitService, never()).recordSplit(any());
    }
}
