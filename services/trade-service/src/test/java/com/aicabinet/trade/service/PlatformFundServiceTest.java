package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.MerchantWithdrawRequest;
import com.aicabinet.trade.domain.PlatformFundAccount;
import com.aicabinet.trade.domain.PlatformFundFlow;
import com.aicabinet.trade.mapper.MerchantWithdrawRequestMapper;
import com.aicabinet.trade.mapper.OrderRevenueSplitMapper;
import com.aicabinet.trade.mapper.PlatformFundAccountMapper;
import com.aicabinet.trade.mapper.PlatformFundFlowMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * CB-033 平台资金池台账单测（含铁律负向：备付不足必须给出拦截原因 + 告警）。
 */
class PlatformFundServiceTest {
    static {
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                PlatformFundAccount.class);
    }

    private PlatformFundAccountMapper accountMapper;
    private PlatformFundFlowMapper flowMapper;
    private MerchantWithdrawRequestMapper withdrawMapper;
    private OrderRevenueSplitMapper splitMapper;
    private SystemConfigService systemConfigService;
    private OpsAlertDispatcher alertDispatcher;
    private ScheduledTaskService taskService;
    private com.aicabinet.trade.mapper.LineWithdrawRequestMapper lineWithdrawMapper;
    private PlatformFundService service;

    @BeforeEach
    void setUp() {
        accountMapper = mock(PlatformFundAccountMapper.class);
        flowMapper = mock(PlatformFundFlowMapper.class);
        withdrawMapper = mock(MerchantWithdrawRequestMapper.class);
        splitMapper = mock(OrderRevenueSplitMapper.class);
        systemConfigService = mock(SystemConfigService.class);
        alertDispatcher = mock(OpsAlertDispatcher.class);
        // 钉在 2026-10-12 08:00 上海时间，跨月边界可预测
        Clock clock = Clock.fixed(Instant.parse("2026-10-12T00:00:00Z"), ZoneId.of("Asia/Shanghai"));
        taskService = mock(ScheduledTaskService.class);
        when(taskService.tryBegin(anyString(), anyLong())).thenReturn(true);
        org.mockito.Mockito.lenient().when(accountMapper.findByIdForUpdate(anyLong()))
                .thenAnswer(inv -> accountMapper.findById(inv.getArgument(0)));
        PlatformFundService self = mock(PlatformFundService.class);
        service = new PlatformFundService(accountMapper, flowMapper, withdrawMapper, splitMapper,
                systemConfigService, alertDispatcher, taskService,
                new PlatformFundFlowService(accountMapper, flowMapper), clock, self);
        doAnswer(invocation -> {
            service.recordPayout(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2));
            return null;
        }).when(self).recordPayout(anyString(), anyLong(), anyString());
        when(systemConfigService.getDouble(anyString(), anyDouble()))
                .thenAnswer(inv -> inv.getArgument(1));
        when(flowMapper.insert(any(PlatformFundFlow.class))).thenReturn(1);
        // fail-closed：在途口径必须装配线长侧（缺失即拦打款）；默认无在途
        lineWithdrawMapper = mock(com.aicabinet.trade.mapper.LineWithdrawRequestMapper.class);
        org.mockito.Mockito.lenient()
                .when(lineWithdrawMapper.sumNetPendingByChannel(anyString(),
                        org.mockito.ArgumentMatchers.nullable(Long.class)))
                .thenReturn(0L);
        service.setLineWithdrawMapper(lineWithdrawMapper);
    }

    private PlatformFundAccount wechatAccount(long balanceCents) {
        PlatformFundAccount account = new PlatformFundAccount();
        account.setAccountId(1L);
        account.setChannel("WECHAT");
        account.setAccountName("微信运营账户");
        account.setBalanceCents(balanceCents);
        account.setStatus("ACTIVE");
        return account;
    }

    // ── gatePayout ────────────────────────────────────────────────────────

    /** fail-closed：渠道未登记台账 ⇒ 备付无从校验，必须拦打款（不再软启动放行）。 */
    @Test
    void gatePayout_noAccount_blocksAndAlerts() {
        when(accountMapper.findByChannel("WECHAT")).thenReturn(Optional.empty());

        Optional<String> reason = service.gatePayout("WECHAT", 1_000L, 9L);
        assertThat(reason).isPresent();
        assertThat(reason.get()).contains("台账未登记").contains("WECHAT");
        verify(alertDispatcher).trySend(eq(PlatformFundService.ALERT_SHORT),
                eq("提现打款被备付校验拦截（台账未登记）"), contains("未登记"), any());
    }

    /**
     * 2026-12-28 fail-closed 收口：原先 ALIPAY 未登记台账会软启动放行（见 #14 结案钉）；
     * 如今与 WECHAT 同口径——未登记一律拦打款，登记账户与余额后重试。
     */
    @Test
    void gatePayout_alipayNotRegistered_blocks() {
        when(accountMapper.findByChannel("ALIPAY")).thenReturn(Optional.empty());

        Optional<String> reason = service.gatePayout("ALIPAY", 1_000L, 9L);
        assertThat(reason).isPresent();
        assertThat(reason.get()).contains("台账未登记").contains("ALIPAY");
        verify(alertDispatcher).trySend(eq(PlatformFundService.ALERT_SHORT),
                eq("提现打款被备付校验拦截（台账未登记）"), contains("ALIPAY"), any());
    }

    /** 线长侧在途口径组件未装配 ⇒ 备付少算在途会虚高放行，必须 fail-closed 拦打款。 */
    @Test
    void gatePayout_lineWithdrawMapperMissing_blocks() {
        PlatformFundService noLine = new PlatformFundService(accountMapper, flowMapper, withdrawMapper,
                splitMapper, systemConfigService, alertDispatcher, taskService,
                new PlatformFundFlowService(accountMapper, flowMapper),
                Clock.fixed(Instant.parse("2026-10-12T00:00:00Z"), ZoneId.of("Asia/Shanghai")),
                mock(PlatformFundService.class));
        when(accountMapper.findByChannel("WECHAT")).thenReturn(Optional.of(wechatAccount(100_000L)));

        Optional<String> reason = noLine.gatePayout("WECHAT", 1_000L, 9L);
        assertThat(reason).isPresent();
        assertThat(reason.get()).contains("在途口径未装配");
        verify(alertDispatcher).trySend(eq(PlatformFundService.ALERT_SHORT),
                eq("提现打款被备付校验拦截（守卫未装配）"), contains("线长提现侧缺失"), any());
    }

    @Test
    void gatePayout_chineseStoredChannel_matchesWechatAndQueriesCanonicalPending() {
        PlatformFundAccount account = wechatAccount(10_000L);
        account.setChannel("微信");
        when(accountMapper.findByChannel("微信")).thenReturn(Optional.of(account));
        when(withdrawMapper.sumNetPendingByChannel("WECHAT", 9L)).thenReturn(2_000L);

        assertThat(service.gatePayout("WECHAT", 5_000L, 9L)).isEmpty();
        verify(withdrawMapper).sumNetPendingByChannel("WECHAT", 9L);
    }

    @Test
    void gatePayout_sufficient_allowWithoutAlert() {
        when(accountMapper.findByChannel("WECHAT")).thenReturn(Optional.of(wechatAccount(10_000L)));
        when(withdrawMapper.sumNetPendingByChannel("WECHAT", 9L)).thenReturn(2_000L);

        assertThat(service.gatePayout("WECHAT", 5_000L, 9L)).isEmpty();
        verify(alertDispatcher, never()).trySend(anyString(), anyString(), anyString(), any());
    }

    @Test
    void gatePayout_insufficient_blockReasonAndAlert() {
        when(accountMapper.findByChannel("WECHAT")).thenReturn(Optional.of(wechatAccount(3_000L)));
        when(withdrawMapper.sumNetPendingByChannel("WECHAT", 9L)).thenReturn(2_000L);

        // 余额 30 元 − 在途 20 元 < 本次 15 元 ⇒ 拦截
        Optional<String> reason = service.gatePayout("WECHAT", 1_500L, 9L);
        assertThat(reason).isPresent();
        assertThat(reason.get()).contains("备付金不足");
        verify(alertDispatcher).trySend(eq(PlatformFundService.ALERT_SHORT), anyString(), contains("充值"), any());
    }

    @Test
    void gatePayout_exactlyEqual_allow() {
        when(accountMapper.findByChannel("WECHAT")).thenReturn(Optional.of(wechatAccount(3_500L)));
        when(withdrawMapper.sumNetPendingByChannel("WECHAT", 9L)).thenReturn(2_000L);

        // 余额 35 元 − 在途 20 元 = 本次 15 元 ⇒ 恰好放行
        assertThat(service.gatePayout("WECHAT", 1_500L, 9L)).isEmpty();
    }

    /** 2026-12-28 子集A：已登记但停用必须 fail-closed 拦截，不能与未登记合并软放行。 */
    @Test
    void gatePayout_inactiveAccount_blocksAndAlerts() {
        PlatformFundAccount account = wechatAccount(10_000L);
        account.setStatus("INACTIVE");
        when(accountMapper.findByChannel("WECHAT")).thenReturn(Optional.of(account));

        Optional<String> reason = service.gatePayout("WECHAT", 1_000L, 9L);

        assertThat(reason).isPresent();
        assertThat(reason.get()).contains("已停用");
        verify(alertDispatcher).trySend(eq(PlatformFundService.ALERT_SHORT),
                contains("账户停用"), contains("已停用"), any());
    }

    /** 2026-12-28 子集A：入参为中文渠道名时在途也要按规范值查，否则在途算 0 虚高放行。 */
    @Test
    void gatePayout_chineseChannelInput_queriesCanonicalPending() {
        PlatformFundAccount account = wechatAccount(3_000L);
        account.setChannel("微信");
        when(accountMapper.findByChannel("微信")).thenReturn(Optional.of(account));
        when(withdrawMapper.sumNetPendingByChannel("WECHAT", 9L)).thenReturn(2_000L);

        assertThat(service.gatePayout("微信", 1_500L, 9L)).isPresent();
        verify(withdrawMapper).sumNetPendingByChannel("WECHAT", 9L);
    }

    /** 2026-12-28 子集A：建账初始余额与充值同上限，天文数字不能让备付门禁恒放行。 */
    @Test
    void createAccount_initialBalanceOverLimit_rejectedBeforeInsert() {
        assertThatThrownBy(() -> service.createAccount("WECHAT", "微信运营账户",
                com.aicabinet.trade.support.MoneyLimits.MAX_PLATFORM_FLOW_CENTS + 1, 77L, null))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        verify(accountMapper, never()).insert(any(PlatformFundAccount.class));
    }

    // ── recordPayoutQuietly ───────────────────────────────────────────────

    @Test
    void recordPayout_missingAccount_doesNotRepeatGateAlert() {
        when(accountMapper.findByChannel("WECHAT")).thenReturn(Optional.empty());

        service.recordPayoutQuietly("WECHAT", 5_000L, 42L);

        verify(flowMapper, never()).insert(any(PlatformFundFlow.class));
        verify(alertDispatcher, never()).trySend(anyString(), anyString(), anyString(), any());
    }

    @Test
    void recordPayout_success_writesNegativeFlow() {
        PlatformFundAccount account = wechatAccount(10_000L);
        when(accountMapper.findByChannel("WECHAT")).thenReturn(Optional.of(account));
        when(accountMapper.findById(1L)).thenReturn(Optional.of(account));
        when(accountMapper.adjustBalance(1L, -5_000L)).thenReturn(true);

        service.recordPayoutQuietly("WECHAT", 5_000L, 42L);

        ArgumentCaptor<PlatformFundFlow> captor = ArgumentCaptor.forClass(PlatformFundFlow.class);
        verify(flowMapper).insert(captor.capture());
        assertThat(captor.getValue().getAmountCents()).isEqualTo(-5_000L);
        assertThat(captor.getValue().getFlowType()).isEqualTo(PlatformFundFlow.TYPE_PAYOUT);
        assertThat(captor.getValue().getRefId()).isEqualTo("42");
    }

    @Test
    void recordPayout_duplicateRefDoesNotAdjustBalanceTwice() {
        when(accountMapper.findByChannel("WECHAT")).thenReturn(Optional.of(wechatAccount(10_000L)));
        when(flowMapper.countByRefTypeAndRefId("MERCHANT_WITHDRAW", "42")).thenReturn(1L);

        service.recordPayoutQuietly("WECHAT", 5_000L, 42L);

        verify(accountMapper, never()).adjustBalance(anyLong(), anyLong());
        verify(flowMapper, never()).insert(any(PlatformFundFlow.class));
    }

    @Test
    void recordPayout_duplicateRef_isNotAnAlert() {
        PlatformFundService self = mock(PlatformFundService.class);
        PlatformFundService duplicateService = new PlatformFundService(accountMapper, flowMapper,
                withdrawMapper, splitMapper, systemConfigService, alertDispatcher, taskService,
                new PlatformFundFlowService(accountMapper, flowMapper), Clock.systemDefaultZone(), self);
        doThrow(new DuplicateKeyException("duplicate payout ref"))
                .when(self).recordPayout("WECHAT", 5_000L, "42");
        when(flowMapper.countByRefTypeAndRefId(PlatformFundService.FLOW_REF_MERCHANT_WITHDRAW, "42"))
                .thenReturn(1L);

        duplicateService.recordPayoutQuietly("WECHAT", 5_000L, 42L);

        verify(alertDispatcher, never()).trySend(anyString(), anyString(), anyString(), any());
    }

    @Test
    void recordPayout_otherDuplicateKey_stillAlerts() {
        PlatformFundService self = mock(PlatformFundService.class);
        PlatformFundService duplicateService = new PlatformFundService(accountMapper, flowMapper,
                withdrawMapper, splitMapper, systemConfigService, alertDispatcher, taskService,
                new PlatformFundFlowService(accountMapper, flowMapper), Clock.systemDefaultZone(), self);
        doThrow(new DuplicateKeyException("primary key"))
                .when(self).recordPayout("WECHAT", 5_000L, "42");
        when(flowMapper.countByRefTypeAndRefId(PlatformFundService.FLOW_REF_MERCHANT_WITHDRAW, "42"))
                .thenReturn(0L);

        duplicateService.recordPayoutQuietly("WECHAT", 5_000L, 42L);

        verify(alertDispatcher).trySend(eq(PlatformFundService.ALERT_SHORT),
                eq("平台资金池流水登记失败"), contains("唯一键异常"), any());
    }

    // ── 台账登记 ──────────────────────────────────────────────────────────

    @Test
    void recharge_increasesBalanceAndWritesFlow() {
        PlatformFundAccount account = wechatAccount(1_000L);
        // 模拟 DB：adjustBalance 原子推进后 findById 读到的是新余额（recordFlow 内部也读一次 balanceAfter）
        when(accountMapper.findById(1L)).thenReturn(Optional.of(wechatAccount(3_500L)));
        when(accountMapper.adjustBalance(1L, 2_500L)).thenReturn(true);

        PlatformFundAccount after = service.recharge(1L, 2_500L, 77L, "财务充值", "REQ-1");

        assertThat(after.getBalanceCents()).isEqualTo(3_500L);
        verify(accountMapper).adjustBalance(1L, 2_500L);
        ArgumentCaptor<PlatformFundFlow> captor = ArgumentCaptor.forClass(PlatformFundFlow.class);
        verify(flowMapper).insert(captor.capture());
        assertThat(captor.getValue().getFlowType()).isEqualTo(PlatformFundFlow.TYPE_RECHARGE);
        assertThat(captor.getValue().getOperatorId()).isEqualTo(77L);
        assertThat(captor.getValue().getRefType()).isEqualTo(PlatformFundService.FLOW_REF_OPS_MANUAL);
        assertThat(captor.getValue().getRefId()).isEqualTo("REQ-1");
    }

    /**
     * 2026-12-15 审查 P1-1（二轮重入）：同键同额重试必须回放，不得落第二笔流水。
     * 原实现 refType/refId 恒传 null、查重分支整段被跳过 ⇒ 超时重试即第二笔真实记账。
     */
    @Test
    void recharge_sameRequestNo_replaysWithoutSecondFlow() {
        when(accountMapper.findById(1L)).thenReturn(Optional.of(wechatAccount(3_500L)));
        PlatformFundFlow existing = new PlatformFundFlow();
        existing.setAccountId(1L);
        existing.setFlowType(PlatformFundFlow.TYPE_RECHARGE);
        existing.setAmountCents(2_500L);
        when(flowMapper.findByRefTypeAndRefId(PlatformFundService.FLOW_REF_OPS_MANUAL, "REQ-REPLAY"))
                .thenReturn(Optional.of(existing));

        AdminAuditService auditService = mock(AdminAuditService.class);
        service.setAuditService(auditService);
        service.recharge(1L, 2_500L, 77L, "财务充值", "REQ-REPLAY");

        verify(accountMapper, never()).adjustBalance(anyLong(), anyLong());
        verify(flowMapper, never()).insert(any(PlatformFundFlow.class));
        // 5-6：回放写 *_REPLAY 审计留痕，与首次落账动作区分
        verify(auditService).appendLog(eq(77L), eq("PLATFORM_FUND_RECHARGE_REPLAY"),
                eq("PLATFORM_FUND_ACCOUNT"), eq("1"), contains("REQ-REPLAY"));
    }

    /** 同键异额必须 409（CB-089），不得静默回放旧金额。 */
    @Test
    void recharge_sameRequestNoDifferentAmount_conflicts() {
        when(accountMapper.findById(1L)).thenReturn(Optional.of(wechatAccount(3_500L)));
        PlatformFundFlow existing = new PlatformFundFlow();
        existing.setAccountId(1L);
        existing.setFlowType(PlatformFundFlow.TYPE_RECHARGE);
        existing.setAmountCents(2_500L);
        when(flowMapper.findByRefTypeAndRefId(PlatformFundService.FLOW_REF_OPS_MANUAL, "REQ-CONFLICT"))
                .thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> service.recharge(1L, 9_900L, 77L, "改额重提", "REQ-CONFLICT"))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .hasMessageContaining("requestNo");

        verify(accountMapper, never()).adjustBalance(anyLong(), anyLong());
        verify(flowMapper, never()).insert(any(PlatformFundFlow.class));
    }

    /** 同键换动作/换账户且金额相同：不是重放，也必须 409（不能静默吞掉）。 */
    @Test
    void sameRequestNoDifferentActionOrAccount_conflicts() {
        when(accountMapper.findById(1L)).thenReturn(Optional.of(wechatAccount(3_500L)));
        PlatformFundFlow existing = new PlatformFundFlow();
        existing.setAccountId(1L);
        existing.setFlowType(PlatformFundFlow.TYPE_RECHARGE);
        existing.setAmountCents(2_500L);
        when(flowMapper.findByRefTypeAndRefId(PlatformFundService.FLOW_REF_OPS_MANUAL, "REQ-ACTION"))
                .thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> service.adjust(1L, 2_500L, 77L, "同键换动作", "REQ-ACTION"))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .hasMessageContaining("requestNo");

        PlatformFundFlow otherAccount = new PlatformFundFlow();
        otherAccount.setAccountId(2L);
        otherAccount.setFlowType(PlatformFundFlow.TYPE_RECHARGE);
        otherAccount.setAmountCents(2_500L);
        when(flowMapper.findByRefTypeAndRefId(PlatformFundService.FLOW_REF_OPS_MANUAL, "REQ-ACCOUNT"))
                .thenReturn(Optional.of(otherAccount));

        assertThatThrownBy(() -> service.recharge(1L, 2_500L, 77L, "同键换账户", "REQ-ACCOUNT"))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .hasMessageContaining("requestNo");

        verify(accountMapper, never()).adjustBalance(anyLong(), anyLong());
        verify(flowMapper, never()).insert(any(PlatformFundFlow.class));
    }

    /** 幂等键必填（CB-089：键必填、不截断）。缺键不得退化成「每次新记账」。 */
    @Test
    void recharge_missingRequestNo_rejected() {
        when(accountMapper.findById(1L)).thenReturn(Optional.of(wechatAccount(1_000L)));

        assertThatThrownBy(() -> service.recharge(1L, 100L, 77L, "无键", null))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .hasMessageContaining("requestNo");
        assertThatThrownBy(() -> service.recharge(1L, 100L, 77L, "空键", "  "))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .hasMessageContaining("requestNo");

        verify(accountMapper, never()).adjustBalance(anyLong(), anyLong());
        verify(flowMapper, never()).insert(any(PlatformFundFlow.class));
    }

    /**
     * 2026-12-16 审查 P2-1：同账户并发同键时，后到者通过预检后在 recordOnce 拿到 false。
     * 旧实现丢弃返回值直接 200 ⇒ 调用方以为已记账、实际未落流水（同参重放场景）。
     * 修复后须回读现存流水按 sameIntent 判定并返回最新账户余额。
     */
    @Test
    void recharge_recordOnceReturnsFalse_sameIntentReplaysWithoutSecondFlow() {
        when(accountMapper.findById(1L)).thenReturn(Optional.of(wechatAccount(3_500L)));
        when(flowMapper.countByRefTypeAndRefId(PlatformFundService.FLOW_REF_OPS_MANUAL, "REQ-RACE-SAME"))
                .thenReturn(1L);
        PlatformFundFlow existing = new PlatformFundFlow();
        existing.setAccountId(1L);
        existing.setFlowType(PlatformFundFlow.TYPE_RECHARGE);
        existing.setAmountCents(2_500L);
        when(flowMapper.findByRefTypeAndRefId(PlatformFundService.FLOW_REF_OPS_MANUAL, "REQ-RACE-SAME"))
                .thenReturn(Optional.empty(), Optional.of(existing));

        PlatformFundAccount after = service.recharge(1L, 2_500L, 77L, "财务充值", "REQ-RACE-SAME");

        assertThat(after.getBalanceCents()).isEqualTo(3_500L);
        verify(accountMapper, never()).adjustBalance(anyLong(), anyLong());
        verify(flowMapper, never()).insert(any(PlatformFundFlow.class));
    }

    /** P2-1 异参分支：并发后到者 recordOnce=false 且现存流水金额不同 ⇒ 必须 409，不能静默 200。 */
    @Test
    void recharge_recordOnceReturnsFalse_differentAmount_conflicts409() {
        when(accountMapper.findById(1L)).thenReturn(Optional.of(wechatAccount(3_500L)));
        when(flowMapper.countByRefTypeAndRefId(PlatformFundService.FLOW_REF_OPS_MANUAL, "REQ-RACE-DIFF"))
                .thenReturn(1L);
        PlatformFundFlow existing = new PlatformFundFlow();
        existing.setAccountId(1L);
        existing.setFlowType(PlatformFundFlow.TYPE_RECHARGE);
        existing.setAmountCents(2_500L);
        when(flowMapper.findByRefTypeAndRefId(PlatformFundService.FLOW_REF_OPS_MANUAL, "REQ-RACE-DIFF"))
                .thenReturn(Optional.empty(), Optional.of(existing));

        var ex = org.assertj.core.api.Assertions.catchThrowableOfType(
                () -> service.recharge(1L, 9_900L, 77L, "改额重提", "REQ-RACE-DIFF"),
                org.springframework.web.server.ResponseStatusException.class);
        assertThat(ex).isNotNull();
        assertThat(ex.getStatusCode().value()).isEqualTo(409);
        assertThat(ex.getReason()).contains("requestNo");

        verify(accountMapper, never()).adjustBalance(anyLong(), anyLong());
        verify(flowMapper, never()).insert(any(PlatformFundFlow.class));
    }

    /**
     * 2026-12-16 审查 P2-2：不同账户并发同键会撞 uq_platform_fund_manual_ref，
     * 旧实现落到 GlobalExceptionHandler 泛化 409「数据校验未通过」。
     * 修复后必须给出指向 requestNo 的具体 409 文案。
     */
    @Test
    void recharge_duplicateKeyOnInsert_conflictsWithSpecific409() {
        when(accountMapper.findById(1L)).thenReturn(Optional.of(wechatAccount(1_000L)));
        when(accountMapper.adjustBalance(1L, 2_500L)).thenReturn(true);
        doThrow(new DuplicateKeyException("uq_platform_fund_manual_ref"))
                .when(flowMapper).insert(any(PlatformFundFlow.class));

        var ex = org.assertj.core.api.Assertions.catchThrowableOfType(
                () -> service.recharge(1L, 2_500L, 77L, "并发充值", "REQ-DUP"),
                org.springframework.web.server.ResponseStatusException.class);
        assertThat(ex).isNotNull();
        assertThat(ex.getStatusCode().value()).isEqualTo(409);
        assertThat(ex.getReason()).contains("requestNo").contains("并发");
    }

    @Test
    void sweep_takesPositiveAmountAsOutflow() {
        PlatformFundAccount account = wechatAccount(10_000L);
        when(accountMapper.findById(1L)).thenReturn(Optional.of(account));
        when(accountMapper.adjustBalance(1L, -4_000L)).thenReturn(true);

        service.sweep(1L, 4_000L, 77L, "归集到对公", "REQ-SWEEP");

        verify(accountMapper).adjustBalance(1L, -4_000L);
    }

    @Test
    void sweepAndNegativeAdjust_cannotDriveBalanceNegative() {
        // 归集是出账、负调整是扣减：超过备付余额必须 400 且不落流水，
        // 否则台账负余额会让 gatePayout 校验基准失效。
        when(accountMapper.findById(1L)).thenReturn(Optional.of(wechatAccount(3_000L)));

        assertThatThrownBy(() -> service.sweep(1L, 4_000L, 77L, "归集超额", "REQ-SWEEP-OVER"))
                .hasMessageContaining("不能为负");
        assertThatThrownBy(() -> service.adjust(1L, -4_000L, 77L, "差错扣减超额", "REQ-ADJ-OVER"))
                .hasMessageContaining("不能为负");
        verify(accountMapper, never()).adjustBalance(anyLong(), anyLong());
        verify(flowMapper, never()).insert(any(PlatformFundFlow.class));
    }

    @Test
    void adjust_withoutReason_rejected() {
        assertThatThrownBy(() -> service.adjust(1L, 100L, 77L, " ", "REQ-ADJ"))
                .hasMessageContaining("原因");
    }

    /**
     * MA-093 钉测：负数「充值」必须被 400 拒掉。它原来以 {@code TYPE_RECHARGE} 语义落一条
     * 负数出账流水直接扣余额 ⇒ 绕过 adjust 的「必填原因」口径，V341 三闸的类型语义失真。
     */
    @Test
    void recharge_nonPositive_rejected400_andTouchesNothing() {
        assertThatThrownBy(() -> service.recharge(1L, -500L, 77L, "伪装成充值的出账", "REQ-NEG"))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .hasMessageContaining("充值金额必须大于 0");
        // 控制器缺 amountCents 时是按 0L 传进来的 ⇒ 同一道闸必须接住，别当成「另一回事」
        assertThatThrownBy(() -> service.recharge(1L, 0L, 77L, "零元充值", "REQ-ZERO"))
                .hasMessageContaining("充值金额必须大于 0");

        var ex = org.assertj.core.api.Assertions.catchThrowableOfType(
                () -> service.recharge(1L, -1L, 77L, "x", "REQ-NEG2"),
                org.springframework.web.server.ResponseStatusException.class);
        assertThat(ex.getStatusCode().value())
                .isEqualTo(400);   // 码不许漂成 500/422：前端据此提示「去人工调整」

        verify(accountMapper, never()).adjustBalance(anyLong(), anyLong());
        verify(flowMapper, never()).insert(any(PlatformFundFlow.class));
    }

    @Test
    void createAccount_chineseChannel_storesReadableChinese() {
        when(accountMapper.findByChannel("微信")).thenReturn(Optional.empty());
        when(accountMapper.findByChannel("WECHAT")).thenReturn(Optional.empty());

        service.createAccount("微信", "微信运营账户", 0L, 77L, null);

        ArgumentCaptor<PlatformFundAccount> captor = ArgumentCaptor.forClass(PlatformFundAccount.class);
        verify(accountMapper).insert(captor.capture());
        assertThat(captor.getValue().getChannel()).isEqualTo("微信");
    }

    @Test
    void createAccount_unknownChannel_rejected() {
        assertThatThrownBy(() -> service.createAccount("OTHER", "未知渠道", 0L, 77L, null))
                .hasMessageContaining("不支持的渠道");
    }

    @Test
    void createAccount_duplicateChannel_conflict() {
        when(accountMapper.findByChannel("WECHAT")).thenReturn(Optional.of(wechatAccount(0L)));

        assertThatThrownBy(() -> service.createAccount("wechat", "重复账户", 0L, 77L, null))
                .hasMessageContaining("已登记");
    }

    // ── runDailyCheck ─────────────────────────────────────────────────────

    @Test
    void dailyCheck_noAccounts_alertsSoftStart() {
        when(accountMapper.selectList(null)).thenReturn(List.of());

        String summary = service.runDailyCheck();

        assertThat(summary).contains("未登记");
        verify(alertDispatcher).trySend(eq(PlatformFundService.ALERT_PLAN), anyString(), anyString(), any());
    }

    @Test
    void dailyCheck_shortfall_alertsPlan() {
        PlatformFundAccount account = wechatAccount(1_000L);
        when(accountMapper.selectList(null)).thenReturn(List.of(account));
        when(withdrawMapper.sumNetPendingByChannel("WECHAT", null)).thenReturn(3_000L);
        when(flowMapper.countByTypeBetween(eq(PlatformFundFlow.TYPE_SWEEP), any(Instant.class), any(Instant.class)))
                .thenReturn(0L);
        when(splitMapper.sumPlatformCentsBetween(any(Instant.class), any(Instant.class))).thenReturn(0L);

        service.runDailyCheck();

        verify(alertDispatcher).trySend(eq(PlatformFundService.ALERT_PLAN), anyString(), contains("请今日充值"), any());
    }

    @Test
    void dailyCheck_chineseAccount_queriesCanonicalPendingChannel() {
        PlatformFundAccount account = wechatAccount(100_000L);
        account.setChannel("微信");
        when(accountMapper.selectList(null)).thenReturn(List.of(account));
        when(withdrawMapper.sumNetPendingByChannel("WECHAT", null)).thenReturn(0L);

        service.runDailyCheck();

        verify(withdrawMapper).sumNetPendingByChannel("WECHAT", null);
    }

    @Test
    void dailyCheck_reconMismatch_alertsRecon() {
        PlatformFundAccount account = wechatAccount(100_000L);
        when(accountMapper.selectList(null)).thenReturn(List.of(account));
        when(withdrawMapper.sumNetPendingByChannel("WECHAT", null)).thenReturn(0L);
        when(flowMapper.countByTypeBetween(eq(PlatformFundFlow.TYPE_SWEEP), any(Instant.class), any(Instant.class)))
                .thenReturn(3L);
        when(flowMapper.sumAmountByTypeBetween(eq(PlatformFundFlow.TYPE_SWEEP), any(Instant.class), any(Instant.class)))
                .thenReturn(50_000L);
        when(splitMapper.sumPlatformCentsBetween(any(Instant.class), any(Instant.class))).thenReturn(80_000L);

        String summary = service.runDailyCheck();

        // 差异 30 元 > 容差 10 元 ⇒ 告警
        verify(alertDispatcher).trySend(eq(PlatformFundService.ALERT_RECON), anyString(), contains("超容差"), any());
        assertThat(summary).contains("超容差");
    }

    @Test
    void dailyCheck_negativeSweepSum_matchesPositivePlatformShare() {
        PlatformFundAccount account = wechatAccount(100_000L);
        when(accountMapper.selectList(null)).thenReturn(List.of(account));
        when(withdrawMapper.sumNetPendingByChannel("WECHAT", null)).thenReturn(0L);
        when(flowMapper.countByTypeBetween(eq(PlatformFundFlow.TYPE_SWEEP), any(Instant.class), any(Instant.class)))
                .thenReturn(2L);
        when(flowMapper.sumAmountByTypeBetween(eq(PlatformFundFlow.TYPE_SWEEP), any(Instant.class), any(Instant.class)))
                .thenReturn(-80_000L);
        when(splitMapper.sumPlatformCentsBetween(any(Instant.class), any(Instant.class))).thenReturn(80_000L);

        String summary = service.runDailyCheck();

        verify(alertDispatcher, never()).trySend(eq(PlatformFundService.ALERT_RECON), anyString(), anyString(), any());
        assertThat(summary).contains("归集核对平");
    }

    @Test
    void dailyCheck_reconBalanced_noAlert() {
        PlatformFundAccount account = wechatAccount(100_000L);
        when(accountMapper.selectList(null)).thenReturn(List.of(account));
        when(withdrawMapper.sumNetPendingByChannel("WECHAT", null)).thenReturn(0L);
        when(flowMapper.countByTypeBetween(eq(PlatformFundFlow.TYPE_SWEEP), any(Instant.class), any(Instant.class)))
                .thenReturn(2L);
        when(flowMapper.sumAmountByTypeBetween(eq(PlatformFundFlow.TYPE_SWEEP), any(Instant.class), any(Instant.class)))
                .thenReturn(80_000L);
        when(splitMapper.sumPlatformCentsBetween(any(Instant.class), any(Instant.class))).thenReturn(80_050L);

        String summary = service.runDailyCheck();

        // 差异 0.5 元 < 容差 10 元 ⇒ 不告警
        verify(alertDispatcher, never()).trySend(eq(PlatformFundService.ALERT_RECON), anyString(), anyString(), any());
        assertThat(summary).contains("归集核对平");
    }

    // ── 漏记巡检：已 PAID 但无 PAYOUT 流水（只读，只报卡点）─────────────────

    private MerchantWithdrawRequest paidWithoutFlow(long requestId) {
        MerchantWithdrawRequest request = new MerchantWithdrawRequest();
        request.setRequestId(requestId);
        request.setMerchantId("M-1");
        request.setPayChannel("WECHAT");
        request.setAmountCents(100L);
        request.setStatus("PAID");
        request.setPaidAt(Instant.parse("2026-10-11T20:10:00Z"));
        return request;
    }

    @Test
    void dailyCheck_paidWithoutPayoutFlow_reportsHighExceptionAndTouchesNothing() {
        OpsExceptionService opsExceptionService = mock(OpsExceptionService.class);
        service.setOpsExceptionService(opsExceptionService);
        when(accountMapper.selectList(null)).thenReturn(List.of());
        when(withdrawMapper.findByStatusAndPaidAtBetween(eq("PAID"), any(Instant.class), any(Instant.class)))
                .thenReturn(List.of(paidWithoutFlow(2L)));
        when(flowMapper.countByRefTypeAndRefId(PlatformFundService.FLOW_REF_MERCHANT_WITHDRAW, "2")).thenReturn(0L);

        String summary = service.runDailyCheck();

        verify(opsExceptionService).report(eq(PlatformFundService.EXCEPTION_PAYOUT_FLOW_MISSING), eq("HIGH"),
                any(OpsExceptionService.ExceptionReport.ExceptionRefs.class), eq("2"),
                anyString(), contains("platform_fund_flow"));
        assertThat(summary).contains("无出款流水");
        // 🔴 只读：绝不补录流水、绝不改余额
        verify(flowMapper, never()).insert(any(PlatformFundFlow.class));
        verify(accountMapper, never()).adjustBalance(anyLong(), anyLong());
    }

    @Test
    void dailyCheck_paidWithPayoutFlow_reportsNothing() {
        OpsExceptionService opsExceptionService = mock(OpsExceptionService.class);
        service.setOpsExceptionService(opsExceptionService);
        when(accountMapper.selectList(null)).thenReturn(List.of());
        when(withdrawMapper.findByStatusAndPaidAtBetween(eq("PAID"), any(Instant.class), any(Instant.class)))
                .thenReturn(List.of(paidWithoutFlow(2L)));
        when(flowMapper.countByRefTypeAndRefId(PlatformFundService.FLOW_REF_MERCHANT_WITHDRAW, "2")).thenReturn(1L);

        service.runDailyCheck();

        verify(opsExceptionService, never()).report(anyString(), anyString(),
                any(OpsExceptionService.ExceptionReport.ExceptionRefs.class), anyString(), anyString(), anyString());
    }

    // ── 停用/启用 ─────────────────────────────────────────────────────────

    @Test
    void disable_zeroBalance_disablesAndAudits() {
        AdminAuditService auditService = mock(AdminAuditService.class);
        service.setAuditService(auditService);
        when(accountMapper.findById(1L)).thenReturn(Optional.of(wechatAccount(0L)));
        when(accountMapper.update(any(), any())).thenReturn(1);

        PlatformFundAccount after = service.disableAccount(1L, 10L, "渠道账户注销");

        assertThat(after.getStatus()).isEqualTo("INACTIVE");
        verify(auditService).appendLog(eq(10L), eq("PLATFORM_FUND_DISABLE"),
                eq("PLATFORM_FUND_ACCOUNT"), eq("1"), contains("渠道账户注销"));
    }

    @Test
    void disable_nonZeroBalance_isConflict() {
        when(accountMapper.findById(1L)).thenReturn(Optional.of(wechatAccount(500L)));
        assertThatThrownBy(() -> service.disableAccount(1L, 10L, "停用"))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .hasMessageContaining("非零不能停用");
        verify(accountMapper, never()).update(any(), any());
    }

    @Test
    void disable_blankReason_isBadRequest() {
        assertThatThrownBy(() -> service.disableAccount(1L, 10L, " "))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .hasMessageContaining("停用理由不能为空");
    }

    @Test
    void disable_alreadyInactive_isIdempotent() {
        PlatformFundAccount account = wechatAccount(0L);
        account.setStatus("INACTIVE");
        when(accountMapper.findById(1L)).thenReturn(Optional.of(account));
        assertThat(service.disableAccount(1L, 10L, "重复停用").getStatus()).isEqualTo("INACTIVE");
        verify(accountMapper, never()).update(any(), any());
    }

    @Test
    void enable_inactive_reactivates() {
        PlatformFundAccount account = wechatAccount(0L);
        account.setStatus("INACTIVE");
        when(accountMapper.findById(1L)).thenReturn(Optional.of(account));
        when(accountMapper.update(any(), any())).thenReturn(1);
        assertThat(service.enableAccount(1L, 10L).getStatus()).isEqualTo("ACTIVE");
    }

    @Test
    void recharge_inactiveAccount_isConflict() {
        PlatformFundAccount account = wechatAccount(0L);
        account.setStatus("INACTIVE");
        when(accountMapper.findById(1L)).thenReturn(Optional.of(account));
        when(flowMapper.findByRefTypeAndRefId(eq(PlatformFundService.FLOW_REF_OPS_MANUAL), anyString()))
                .thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.recharge(1L, 100L, 10L, "充值", "req-disable-1"))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .hasMessageContaining("账户已停用");
    }
}
