package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.PayScoreOrder;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.PayScoreOrderMapper;
import com.aicabinet.trade.mapper.PaymentOperationMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 微信支付分订单事件回调：DONE→PAID+流水 / USER_PAYING→提醒 / EXPIRED→升级催缴（CB-064）。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PayScoreOrderNotifyTest {

    @BeforeEach
    void registerLambdaCache() {
        // 纯单测里没人初始化 MyBatis-Plus 的 lambda 列缓存：handleOrderNotify 与
        // MA-275 的 CAS 都用 Wrappers/LambdaQueryWrapper 引用 PayScoreOrder 的方法引用。
        // 之前全量能绿是靠「某个 @SpringBootTest 先跑过」的顺序依赖假绿（单独跑必红）。
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                PayScoreOrder.class);
        // 默认让状态 CAS 成功；竞态/0 行用例在各自测试内覆盖返回值。
        org.mockito.Mockito.lenient().when(payScoreOrderMapper.update(any(), any())).thenReturn(1);
    }

    @Mock PayScoreOrderMapper payScoreOrderMapper;
    @Mock CabinetOrderMapper cabinetOrderMapper;
    @Mock PaymentOperationMapper paymentOperationMapper;
    @Mock UnpaidDunningService unpaidDunningService;
    @Mock OpsExceptionService opsExceptionService;
    /** R20-2：DONE 是本单的分账/商户钱包入账时点（结算时未实收，只建了分账行）。 */
    @Mock RevenueSplitService revenueSplitService;
    /** R20-2：会员消费统计/返积分与 order_paid 通知同样挪到实收确认点。 */
    @Mock MemberService memberService;
    @Mock NotificationService notificationService;
    /** N-002：实收确认点落平台券成本台账。 */
    @Mock PlatformCouponCostLedgerService platformCouponCostLedgerService;

    @InjectMocks PayScoreOrderNotifyService service;

    private PayScoreOrder po(String state, String orderId) {
        PayScoreOrder po = new PayScoreOrder();
        po.setOutOrderNo("1792659000000000000001");
        po.setOrderId(orderId);
        po.setUserId(10002L);
        po.setOrderState(state);
        po.setActualAmountCents(350);
        return po;
    }

    private CabinetOrder order(String status) {
        CabinetOrder o = new CabinetOrder();
        o.setOrderId("1792659779535535992400");
        o.setUserId(10002L);
        o.setStatus(status);
        o.setTotalAmountCents(350);
        return o;
    }

    @Test
    void doneEvent_marksPaidAndRecordsChargeAndClearsDebt() {
        PayScoreOrder po = po("USER_PAYING", "1792659779535535992400");
        CabinetOrder o = order("PENDING");
        when(payScoreOrderMapper.selectList(any())).thenReturn(List.of(po));
        when(cabinetOrderMapper.selectById("1792659779535535992400")).thenReturn(o);
when(cabinetOrderMapper.markPaidFromPayScore(any(), any(),
                org.mockito.ArgumentMatchers.anyInt(), any())).thenReturn(1);
        when(paymentOperationMapper.findByIdempotencyKey(any())).thenReturn(Optional.empty());
        // R21-2：DONE 回调补插 CHARGE 后必须冻结毛额 paidAmountCents（否则部分退款会双倍扣减净 GMV）。
        // chargedCompletedCents 是 PaymentOperationMapper default 方法，mock 下默认返回 0，
        // 显式 stub 350 钉住「冻结值 = 已完成 CHARGE 合计」。
        when(paymentOperationMapper.chargedCompletedCents("1792659779535535992400")).thenReturn(350);

        var event = new ObjectMapper().createObjectNode()
                .put("out_order_no", "1792659000000000000001")
                .put("state", "DONE")
                .put("transaction_id", "WX-TF-1");
        service.handleOrderNotify(event);

ArgumentCaptor<String> tradeNoCap = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Integer> paidCap = ArgumentCaptor.forClass(Integer.class);
        verify(cabinetOrderMapper).markPaidFromPayScore(eq(o.getOrderId()), tradeNoCap.capture(),
                paidCap.capture(), any());
        assertEquals("WX-TF-1", tradeNoCap.getValue());
        // R21-2：毛额已冻结（原先留在 0，部分退款会按 totalAmount 回落再减 refunded 双倍扣减）
        assertEquals(350, paidCap.getValue());
        assertEquals("PAID", o.getStatus(), "条件更新成功后实体同步状态");
        ArgumentCaptor<com.aicabinet.trade.domain.PaymentOperation> opCap =
                ArgumentCaptor.forClass(com.aicabinet.trade.domain.PaymentOperation.class);
        verify(paymentOperationMapper).insert(opCap.capture());
        assertEquals("CHARGE", opCap.getValue().getOperationType());
        assertEquals(350, opCap.getValue().getAmountCents());
        verify(unpaidDunningService).onUnpaidCleared(10002L);
        // 幂等键与同步扣款同约定，回调重推/补偿都收敛
        assertEquals("CHARGE:1792659779535535992400:350", opCap.getValue().getIdempotencyKey());
        // R20-2：钱在这里才真的进来 ⇒ 分账入账必须跟着在这里发生（recordSplit 幂等，重推无害）
        verify(revenueSplitService).recordSplit(o);
        // R20-2：结算时被推迟的两腿在此补做，基数与结算路径同口径（订单总额，非本次实收额）
        verify(memberService).onOrderPaid(10002L, 350, o.getOrderId());
        verify(notificationService).notifyConsumer(
                eq(10002L), eq("order_paid"), any(), eq("ORDER"), eq(o.getOrderId()));
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void doneEvent_amountKeepsTwoDecimals() {
        // WA-026：用户可见金额统一保两位小数（350 分 → "3.50"），不能被
        // stripTrailingZeros 缩成 "3.5"，与仓内其它分转元路径口径一致。
        PayScoreOrder po = po("USER_PAYING", "1792659779535535992400");
        CabinetOrder o = order("PENDING");
        when(payScoreOrderMapper.selectList(any())).thenReturn(List.of(po));
when(cabinetOrderMapper.selectById("1792659779535535992400")).thenReturn(o);
        when(cabinetOrderMapper.markPaidFromPayScore(any(), any(),
                org.mockito.ArgumentMatchers.anyInt(), any())).thenReturn(1);
        when(paymentOperationMapper.findByIdempotencyKey(any())).thenReturn(Optional.empty());
        // A2 残留3：DONE 置 PAID 前看净额（已收净额覆盖应付）——mock 下显式给足额证据
        when(paymentOperationMapper.chargedCompletedCents(any())).thenReturn(350);

        var event = new ObjectMapper().createObjectNode()
                .put("out_order_no", "1792659000000000000001")
                .put("state", "DONE")
                .put("transaction_id", "WX-TF-1");
        service.handleOrderNotify(event);

        ArgumentCaptor<java.util.Map<String, String>> mapCap =
                ArgumentCaptor.forClass((Class) java.util.Map.class);
        verify(notificationService).notifyConsumer(
                eq(10002L), eq("order_paid"), mapCap.capture(), eq("ORDER"), eq(o.getOrderId()));
        assertEquals("3.50", mapCap.getValue().get("amount"));
    }

    @Test
    void userPayingEvent_keepsPendingAndReminds() {
        PayScoreOrder po = po("USER_PAYING", "1792659779535535992400");
        CabinetOrder o = order("PENDING");
        when(payScoreOrderMapper.selectList(any())).thenReturn(List.of(po));
        when(cabinetOrderMapper.selectById("1792659779535535992400")).thenReturn(o);

        var event = new ObjectMapper().createObjectNode()
                .put("out_order_no", "1792659000000000000001")
                .put("state", "USER_PAYING");
        service.handleOrderNotify(event);

        verify(unpaidDunningService).remindBySms(o, false);
        verify(unpaidDunningService, never()).recordUnpaidAndEscalate(any());
        verify(paymentOperationMapper, never()).insert(any(com.aicabinet.trade.domain.PaymentOperation.class));
    }

    @Test
    void expiredEvent_escalatesDunning() {
        PayScoreOrder po = po("USER_PAYING", "1792659779535535992400");
        CabinetOrder o = order("PENDING");
        when(payScoreOrderMapper.selectList(any())).thenReturn(List.of(po));
        when(cabinetOrderMapper.selectById("1792659779535535992400")).thenReturn(o);

        var event = new ObjectMapper().createObjectNode()
                .put("out_order_no", "1792659000000000000001")
                .put("state", "EXPIRED");
        service.handleOrderNotify(event);

        verify(unpaidDunningService).recordUnpaidAndEscalate(10002L);
        verify(paymentOperationMapper, never()).insert(any(com.aicabinet.trade.domain.PaymentOperation.class));
        // R20-2：微信最终没扣到钱 ⇒ 这条腿既不改订单状态也不触发入账，商户份额永不进钱包
        // （全仓无 SPLIT 反冲路径，所以「不入」就是唯一的正确处置）
        verify(revenueSplitService, never()).recordSplit(any(CabinetOrder.class));
        verifyNoInteractions(memberService, notificationService);
        assertEquals("PENDING", o.getStatus());
    }

    /**
     * R20-8：终态订单（REFUNDED/CANCELLED/PARTIAL_REFUNDED）收到迟到 DONE —— 只留 HIGH 痕迹，
     * 不得回写成 PAID（否则 DisputeService 只挡 REFUNDED 的旧实现还能二次退款）。
     */
    @Test
    void doneEvent_onTerminalOrder_doesNotResurrect() {
        PayScoreOrder po = po("USER_PAYING", "1792659779535535992400");
        CabinetOrder o = order("REFUNDED");
        when(payScoreOrderMapper.selectList(any())).thenReturn(List.of(po));
        when(cabinetOrderMapper.selectById("1792659779535535992400")).thenReturn(o);

        var event = new ObjectMapper().createObjectNode()
                .put("out_order_no", "1792659000000000000001")
                .put("state", "DONE")
                .put("transaction_id", "WX-TF-9");
        service.handleOrderNotify(event);

verify(cabinetOrderMapper, never()).markPaidFromPayScore(any(), any(),
                org.mockito.ArgumentMatchers.anyInt(), any());
        verify(paymentOperationMapper, never()).insert(any(com.aicabinet.trade.domain.PaymentOperation.class));
        verify(opsExceptionService).report(eq("PAYSCORE_DONE_ON_TERMINAL_ORDER"), eq("HIGH"), any(), any(), any());
        assertEquals("REFUNDED", o.getStatus());
    }

    @Test
    void expiredEvent_duplicateAndRevokedAfterExpired_doNotRecount() {
        // per-order 去重：已 EXPIRED 后同态重推、再来 REVOKED 都不得再记欠款计数
        for (String already : List.of("EXPIRED", "REVOKED")) {
            for (String incoming : List.of("EXPIRED", "REVOKED")) {
                PayScoreOrder po = po(already, "1792659779535535992400");
                CabinetOrder o = order("PENDING");
                when(payScoreOrderMapper.selectList(any())).thenReturn(List.of(po));
                when(cabinetOrderMapper.selectById("1792659779535535992400")).thenReturn(o);
                var event = new ObjectMapper().createObjectNode()
                        .put("out_order_no", "1792659000000000000001")
                        .put("state", incoming);
                service.handleOrderNotify(event);
            }
        }
        verify(unpaidDunningService, never()).recordUnpaidAndEscalate(any());
    }

    /**
     * R20-P2-5（2026-11-12）：扣除成功（DONE）之后，微信仍可能异步补投 USER_PAYING/EXPIRED。
     * 旧实现把这两种状态当「未收到钱」处理 ⇒ 已扣款用户被记欠款 + 升级催缴 + 被欠款闸拦下一次开门。
     */
    @Test
    void expiredEvent_afterDone_doesNotEscalateNorRegressState() {
        PayScoreOrder po = po("DONE", "1792659779535535992400");
        CabinetOrder o = order("PAID");
        when(payScoreOrderMapper.selectList(any())).thenReturn(List.of(po));
        when(cabinetOrderMapper.selectById("1792659779535535992400")).thenReturn(o);

        var event = new ObjectMapper().createObjectNode()
                .put("out_order_no", "1792659000000000000001")
                .put("state", "EXPIRED");
        service.handleOrderNotify(event);

        verify(unpaidDunningService, never()).recordUnpaidAndEscalate(any());
        verify(unpaidDunningService, never()).remindBySms(any(), anyBoolean());
        // 快照不得从 DONE 倒退成 EXPIRED（查单/对账据此判断钱到没到）
        verify(payScoreOrderMapper, never()).updateById(any(PayScoreOrder.class));
        assertEquals("DONE", po.getOrderState());
    }

    @Test
    void userPayingEvent_afterDone_doesNotRemind() {
        PayScoreOrder po = po("DONE", "1792659779535535992400");
        CabinetOrder o = order("PAID");
        when(payScoreOrderMapper.selectList(any())).thenReturn(List.of(po));
        when(cabinetOrderMapper.selectById("1792659779535535992400")).thenReturn(o);

        var event = new ObjectMapper().createObjectNode()
                .put("out_order_no", "1792659000000000000001")
                .put("state", "USER_PAYING");
        service.handleOrderNotify(event);

        verify(unpaidDunningService, never()).remindBySms(any(), anyBoolean());
        verify(unpaidDunningService, never()).recordUnpaidAndEscalate(any());
        verify(payScoreOrderMapper, never()).updateById(any(PayScoreOrder.class));
    }

    /**
     * 第二层判据：即便快照因历史脏数据不是 DONE，只要订单 PAID **且有实收流水证据**
     * （W-1：已完成扣款毛额覆盖应付），迟到欠款事件也不得催缴。
     */
    @Test
    void revokedEvent_whenOrderAlreadyPaid_doesNotEscalate() {
        PayScoreOrder po = po("USER_PAYING", "1792659779535535992400");
        CabinetOrder o = order("PAID");
        when(payScoreOrderMapper.selectList(any())).thenReturn(List.of(po));
        when(cabinetOrderMapper.selectById("1792659779535535992400")).thenReturn(o);
        when(paymentOperationMapper.chargedCompletedCents("1792659779535535992400")).thenReturn(350);

        var event = new ObjectMapper().createObjectNode()
                .put("out_order_no", "1792659000000000000001")
                .put("state", "REVOKED");
        service.handleOrderNotify(event);

        verify(unpaidDunningService, never()).recordUnpaidAndEscalate(any());
        assertEquals("PAID", o.getStatus());
    }

    /**
     * W-1：订单误置 PAID 但无实收流水证据时，迟到失败回调不得被当已收忽略——
     * 照常记欠款升级催缴并落 HIGH 异常（订单状态不擅自回退，交人工核对）。
     */
    @Test
    void expiredEvent_whenOrderPaidWithoutEvidence_escalatesAndReports() {
        PayScoreOrder po = po("USER_PAYING", "1792659779535535992400");
        CabinetOrder o = order("PAID");
        when(payScoreOrderMapper.selectList(any())).thenReturn(List.of(po));
        when(cabinetOrderMapper.selectById("1792659779535535992400")).thenReturn(o);
        when(paymentOperationMapper.chargedCompletedCents("1792659779535535992400")).thenReturn(0);

        var event = new ObjectMapper().createObjectNode()
                .put("out_order_no", "1792659000000000000001")
                .put("state", "EXPIRED");
        service.handleOrderNotify(event);

        verify(unpaidDunningService).recordUnpaidAndEscalate(10002L);
        verify(opsExceptionService).report(
                eq("PAYSCORE_ORDER_PAID_NO_EVIDENCE"), eq("HIGH"), any(), any(), any());
        assertEquals("EXPIRED", po.getOrderState());
        assertEquals("PAID", o.getStatus(), "不擅自回退订单状态，交人工核对");
    }

    // ── MA-275：订单态 CAS —— 并发通知不得把 DONE 覆盖回催缴态 ──────────────────

    /**
     * 并发竞态：EXPIRED 投递的快照读在 DONE 落库之前，入口判据没拦住；CAS 抢失败后
     * 重读现值=DONE ⇒ paid-evidence 判据兜住，不得催缴、不得倒退快照。
     */
    @Test
    void expiredEvent_casLostToConcurrentDone_dropsDunningAndKeepsDone() {
        PayScoreOrder po = po("USER_PAYING", "1792659779535535992400");
        CabinetOrder o = order("PENDING");
        when(payScoreOrderMapper.selectList(any())).thenReturn(List.of(po));
        when(cabinetOrderMapper.selectById("1792659779535535992400")).thenReturn(o);
        when(payScoreOrderMapper.update(any(), any())).thenReturn(0);
        // A2 残留3：DONE 证据看净额（毛额 350 ≥ 应付 350）——迟到的 EXPIRED 才被当已收忽略
        when(paymentOperationMapper.chargedCompletedCents(any())).thenReturn(350);
        PayScoreOrder fresh = po("DONE", "1792659779535535992400");
        when(payScoreOrderMapper.selectById(any())).thenReturn(fresh);

        var event = new ObjectMapper().createObjectNode()
                .put("out_order_no", "1792659000000000000001")
                .put("state", "EXPIRED");
        service.handleOrderNotify(event);

        verify(unpaidDunningService, never()).recordUnpaidAndEscalate(any());
        verify(payScoreOrderMapper, never()).updateById(any(PayScoreOrder.class));
        assertEquals("DONE", fresh.getOrderState());
    }

    /**
     * 自愈：EXPIRED 抢先落库记了欠款后，迟到的 DONE 仍能把状态 CAS 回 DONE 并入账
     *（单向「只进不退」对 DONE 这一侧是允许回头的——钱到了是权威）。
     */
    @Test
    void doneEvent_afterConcurrentExpire_retriesCasAndMarksPaid() {
        PayScoreOrder po = po("EXPIRED", "1792659779535535992400");
        CabinetOrder o = order("PENDING");
        when(payScoreOrderMapper.selectList(any())).thenReturn(List.of(po));
        when(cabinetOrderMapper.selectById("1792659779535535992400")).thenReturn(o);
when(payScoreOrderMapper.update(any(), any())).thenReturn(0, 1);
        when(cabinetOrderMapper.markPaidFromPayScore(any(), any(),
                org.mockito.ArgumentMatchers.anyInt(), any())).thenReturn(1);
        PayScoreOrder fresh = po("EXPIRED", "1792659779535535992400");
        fresh.setActualAmountCents(350);
        when(payScoreOrderMapper.selectById(any())).thenReturn(fresh);

        var event = new ObjectMapper().createObjectNode()
                .put("out_order_no", "1792659000000000000001")
                .put("state", "DONE");
        service.handleOrderNotify(event);

        // 第二轮 CAS 命中 ⇒ 业务分支照常执行（DONE → 入账/分账链）。
        // CAS 成功那轮的工作对象是重读出的 fresh（po 已被替换），断言落在 fresh 上。
        verify(paymentOperationMapper).insert(any(com.aicabinet.trade.domain.PaymentOperation.class));
        assertEquals("DONE", fresh.getOrderState());
    }

    /** 同态重复投递：CAS 影响行数 0 但现值已是目标态 ⇒ 幂等退出，业务分支不重复执行。 */
    @Test
    void duplicateDoneDelivery_casZeroButFreshEqualsTarget_idempotentExit() {
        PayScoreOrder po = po("DONE", "1792659779535535992400");
        CabinetOrder o = order("PAID");
        when(payScoreOrderMapper.selectList(any())).thenReturn(List.of(po));
        when(cabinetOrderMapper.selectById("1792659779535535992400")).thenReturn(o);
        when(payScoreOrderMapper.update(any(), any())).thenReturn(0);
        PayScoreOrder fresh = po("DONE", "1792659779535535992400");
        when(payScoreOrderMapper.selectById(any())).thenReturn(fresh);

        var event = new ObjectMapper().createObjectNode()
                .put("out_order_no", "1792659000000000000001")
                .put("state", "DONE");
        service.handleOrderNotify(event);

        verify(paymentOperationMapper, never()).insert(any(com.aicabinet.trade.domain.PaymentOperation.class));
        verify(payScoreOrderMapper, never()).updateById(any(PayScoreOrder.class));
    }

    @Test
    void doneEvent_orderStatusUpdateZero_throwsSoControllerCanReleaseNonce() {
        PayScoreOrder po = po("USER_PAYING", "1792659779535535992400");
        CabinetOrder o = order("PENDING");
        when(payScoreOrderMapper.selectList(any())).thenReturn(List.of(po));
        when(cabinetOrderMapper.selectById("1792659779535535992400")).thenReturn(o);
when(payScoreOrderMapper.update(any(), any())).thenReturn(1);
        // 条件 UPDATE 影响 0 行 + 重读仍是 PENDING ⇒ 必须抛错让控制器归还 nonce（不能被当成幂等）
        when(cabinetOrderMapper.markPaidFromPayScore(any(), any(),
                org.mockito.ArgumentMatchers.anyInt(), any())).thenReturn(0);
        when(paymentOperationMapper.findByIdempotencyKey(any())).thenReturn(Optional.empty());
        // A2 残留3：净额足额（350）才会走到 markPaidFromPayScore
        when(paymentOperationMapper.chargedCompletedCents(any())).thenReturn(350);
        var event = new ObjectMapper().createObjectNode()
                .put("out_order_no", "1792659000000000000001")
                .put("state", "DONE");

        assertThrows(IllegalStateException.class, () -> service.handleOrderNotify(event));

        verify(revenueSplitService, never()).recordSplit(any());
        verify(unpaidDunningService, never()).onUnpaidCleared(anyLong());
    }

    @Test
    void stateCasExhausted_throwsInsteadOfConfirmingUnprocessedNotification() {
        PayScoreOrder po = po("USER_PAYING", "1792659779535535992400");
        CabinetOrder o = order("PENDING");
        when(payScoreOrderMapper.selectList(any())).thenReturn(List.of(po));
        when(cabinetOrderMapper.selectById("1792659779535535992400")).thenReturn(o);
        when(payScoreOrderMapper.update(any(), any())).thenReturn(0);
        when(payScoreOrderMapper.selectById(any())).thenReturn(
                po("USER_CONFIRM", "1792659779535535992400"),
                po("DOING", "1792659779535535992400"),
                po("CREATED", "1792659779535535992400"));
        var event = new ObjectMapper().createObjectNode()
                .put("out_order_no", "1792659000000000000001")
                .put("state", "DONE");

        assertThrows(IllegalStateException.class, () -> service.handleOrderNotify(event));

verify(payScoreOrderMapper, org.mockito.Mockito.times(3)).update(any(), any());
        verify(cabinetOrderMapper, never()).markPaidFromPayScore(any(), any(),
                org.mockito.ArgumentMatchers.anyInt(), any());
        verify(paymentOperationMapper, never()).insert(any());
    }

    @Test
    void stateCasReadMissing_throwsInsteadOfBlindUpsert() {
        PayScoreOrder po = po("USER_PAYING", "1792659779535535992400");
        when(payScoreOrderMapper.selectList(any())).thenReturn(List.of(po));
        when(payScoreOrderMapper.update(any(), any())).thenReturn(0);
        when(payScoreOrderMapper.selectById(any())).thenReturn(null);
        var event = new ObjectMapper().createObjectNode()
                .put("out_order_no", "1792659000000000000001")
                .put("state", "DONE");

        assertThrows(IllegalStateException.class, () -> service.handleOrderNotify(event));

        verify(payScoreOrderMapper, never()).updateById(any());
        verify(paymentOperationMapper, never()).insert(any());
    }

    @Test
    void unmatchedOrderEvent_isSwallowed() {
        when(payScoreOrderMapper.selectList(any())).thenReturn(List.of());
        var event = new ObjectMapper().createObjectNode()
                .put("out_order_no", "PSU-NOBODY")
                .put("state", "DONE");
        service.handleOrderNotify(event);
verify(cabinetOrderMapper, never()).markPaidFromPayScore(any(), any(),
                org.mockito.ArgumentMatchers.anyInt(), any());
        verify(paymentOperationMapper, never()).insert(any(com.aicabinet.trade.domain.PaymentOperation.class));
    }

    @Test
    void orderEventRouting_byOutOrderNoPresence() {
        var orderEvent = new ObjectMapper().createObjectNode().put("out_order_no", "x");
        var permEvent = new ObjectMapper().createObjectNode().put("authorization_code", "y");
        assertTrue(PayScoreOrderNotifyService.isOrderEvent(orderEvent));
        assertFalse(PayScoreOrderNotifyService.isOrderEvent(permEvent));
    }

    /**
     * #18 修（2026-12-10）：{@code DISPUTED} 已并入终态白名单 —— 争议中的单收到迟到 DONE
     * 不再被改写成 PAID（修复前会，且 {@code DisputeService} 依赖「非 REFUNDED」的去重判据
     * 随之失效、同一笔可再退一次）。现在只落 HIGH 痕迹交人工核对。
     */
    @Test
    void doneEvent_onDisputedOrder_isTreatedAsTerminalAndReported() {
        PayScoreOrder po = po("USER_PAYING", "1792659779535535992400");
        CabinetOrder o = order("DISPUTED");
        when(payScoreOrderMapper.selectList(any())).thenReturn(List.of(po));
        when(cabinetOrderMapper.selectById("1792659779535535992400")).thenReturn(o);

        var event = new ObjectMapper().createObjectNode()
                .put("out_order_no", "1792659000000000000001")
                .put("state", "DONE")
                .put("transaction_id", "WX-TF-D");
        service.handleOrderNotify(event);

        verify(cabinetOrderMapper, never()).markPaidFromPayScore(any(), any(),
                org.mockito.ArgumentMatchers.anyInt(), any());
        verify(opsExceptionService).report(eq("PAYSCORE_DONE_ON_TERMINAL_ORDER"), eq("HIGH"), any(), any(), any());
        assertEquals("DISPUTED", o.getStatus(), "争议单不得被回调推进为 PAID");
    }

    /**
     * #18 修（2026-12-10）：回写只动 {@code status / pay_trade_no / paid_amount_cents} 三列
     * （条件 UPDATE），不再整行 {@code updateById}。{@code refunded_cents} 由退款链路并发维护，
     * 实体上读到的值既不会被写回、也不会被覆盖 —— 这是 payment_operation 的 REFUND 行
     * 能与订单列对得上的前提（修复前整行覆盖会把并发退款刚落库的值抹回旧值）。
     */
    @Test
    void doneEvent_onlyTouchesPaidColumns_refundedCentsUntouched() {
        PayScoreOrder po = po("USER_PAYING", "1792659779535535992400");
        CabinetOrder o = order("PENDING");
        o.setRefundedCents(500);
        when(payScoreOrderMapper.selectList(any())).thenReturn(List.of(po));
        when(cabinetOrderMapper.selectById("1792659779535535992400")).thenReturn(o);
        when(cabinetOrderMapper.markPaidFromPayScore(any(), any(),
                org.mockito.ArgumentMatchers.anyInt(), any())).thenReturn(1);
        when(paymentOperationMapper.findByIdempotencyKey(any())).thenReturn(Optional.empty());
        // A2 残留3：净额 = 毛额 900 − 订单列已退 500 = 400 ≥ 应付 350 ⇒ 允许置 PAID
        when(paymentOperationMapper.chargedCompletedCents(any())).thenReturn(900);

        var event = new ObjectMapper().createObjectNode()
                .put("out_order_no", "1792659000000000000001")
                .put("state", "DONE")
                .put("transaction_id", "WX-TF-C");
        service.handleOrderNotify(event);

        verify(cabinetOrderMapper).markPaidFromPayScore(eq(o.getOrderId()), eq("WX-TF-C"), eq(900), any());
        verify(cabinetOrderMapper, never()).updateById(any(CabinetOrder.class));
        assertEquals(500, o.getRefundedCents(), "回写路径不碰 refunded_cents（不再整行覆盖）");
    }

    // ── A2 残留3（2027-01-02 复审）：支付分 DONE 回调加净额检查 ──

    /**
     * DONE 实际到账 200 < 应付 350（净额不足）：不得置 PAID、不得分账；保持 PENDING 走差额补收，
     * 并落 HIGH（PAYSCORE_DONE_UNDERPAID）。实扣的 200 仍落 CHARGE 流水（钱确实到了）。
     */
    @Test
    void doneEvent_insufficientNet_doesNotMarkPaid_reportsHigh() {
        PayScoreOrder po = po("USER_PAYING", "1792659779535535992400");
        po.setActualAmountCents(200);
        CabinetOrder o = order("PENDING");
        when(payScoreOrderMapper.selectList(any())).thenReturn(List.of(po));
        when(cabinetOrderMapper.selectById("1792659779535535992400")).thenReturn(o);
        when(cabinetOrderMapper.markPaidFromPayScore(any(), any(),
                org.mockito.ArgumentMatchers.anyInt(), any())).thenReturn(1);
        when(paymentOperationMapper.findByIdempotencyKey(any())).thenReturn(Optional.empty());
        when(paymentOperationMapper.chargedCompletedCents(any())).thenReturn(200);

        var event = new ObjectMapper().createObjectNode()
                .put("out_order_no", "1792659000000000000001")
                .put("state", "DONE")
                .put("transaction_id", "WX-TF-U");
        service.handleOrderNotify(event);

        verify(cabinetOrderMapper, never()).markPaidFromPayScore(any(), any(),
                org.mockito.ArgumentMatchers.anyInt(), any());
        verify(revenueSplitService, never()).recordSplit(any(CabinetOrder.class));
        verify(opsExceptionService).reportHighIndependent(eq("PAYSCORE_DONE_UNDERPAID"), any(), any(), any(),
                org.mockito.ArgumentMatchers.contains("已收净额"));
        assertEquals("PENDING", o.getStatus(), "净额不足：订单保持待支付走差额补收");
        ArgumentCaptor<com.aicabinet.trade.domain.PaymentOperation> opCap =
                ArgumentCaptor.forClass(com.aicabinet.trade.domain.PaymentOperation.class);
        verify(paymentOperationMapper).insert(opCap.capture());
        assertEquals(200, opCap.getValue().getAmountCents(), "实扣 200 仍要落 CHARGE 流水（钱确实到了）");
    }

    /**
     * 净额不足的 DONE 不能当「已收证据」短路迟到催缴事件：快照 USER_PAYING、CAS 落到 DONE 后
     * 重读 → paidEvidence(DONE) 因净额不足返回 null → 照常记欠款催缴（旧实现 DONE 无条件算已收）。
     */
    @Test
    void expiredEvent_casLostToDoneWithInsufficientNet_escalatesDunning() {
        PayScoreOrder po = po("USER_PAYING", "1792659779535535992400");
        CabinetOrder o = order("PENDING");
        when(payScoreOrderMapper.selectList(any())).thenReturn(List.of(po));
        when(cabinetOrderMapper.selectById("1792659779535535992400")).thenReturn(o);
        when(payScoreOrderMapper.update(any(), any())).thenReturn(0, 1);
        when(paymentOperationMapper.chargedCompletedCents(any())).thenReturn(200); // 净额 200 < 350
        PayScoreOrder fresh = po("DONE", "1792659779535535992400");
        when(payScoreOrderMapper.selectById(any())).thenReturn(fresh);

        var event = new ObjectMapper().createObjectNode()
                .put("out_order_no", "1792659000000000000001")
                .put("state", "EXPIRED");
        service.handleOrderNotify(event);

        verify(unpaidDunningService).recordUnpaidAndEscalate(10002L);
        assertEquals("EXPIRED", fresh.getOrderState());
    }

    private static void assertFalse(boolean b) {
        org.junit.jupiter.api.Assertions.assertFalse(b);
    }
}

