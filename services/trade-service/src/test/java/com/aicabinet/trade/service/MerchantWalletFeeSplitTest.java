package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.WalletAccount;
import com.aicabinet.trade.domain.WalletLedger;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.mapper.WalletAccountMapper;
import com.aicabinet.trade.mapper.WalletLedgerMapper;
import com.aicabinet.trade.service.wallet.WalletDomain;
import com.aicabinet.trade.service.wallet.WalletEngine;
import com.aicabinet.trade.service.wallet.WalletMutationOutcome;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * V308 提现手续费拆分记账 —— 现由 {@link WalletEngine}（domain=MERCHANT）承载。
 *
 * <p>核心不变量：余额与冻结合计只扣一次 {@code net + fee}（== 毛额），流水拆 {@code WITHDRAW_PAID -net}
 * + {@code WITHDRAW_FEE -fee} 两行，两行相加==毛额。引擎<b>不再原地改账户对象</b>，而是走
 * {@code updateBalances} + {@code insert}，故断言取「捕获的入参」而非「变异后的 account」。
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("V308 提现手续费拆分记账（WalletEngine）")
class MerchantWalletFeeSplitTest {

    @Mock private WalletAccountMapper accountMapper;
    @Mock private WalletLedgerMapper ledgerMapper;
    @Mock private MerchantMapper merchantMapper;
    @Mock private DistributedLockService distributedLockService;

    private WalletEngine engine;

    @BeforeEach
    void setUp() {
        engine = new WalletEngine(accountMapper, ledgerMapper, merchantMapper, distributedLockService);
        // 橙项A：tx() 无代理 fail-closed，手工构造须显式注入 self（同 WalletWithdrawFreezeIdempotencyTest）
        org.springframework.test.util.ReflectionTestUtils.setField(engine, "self", engine);
        lenient().when(distributedLockService.tryLock(anyString(), anyLong(), anyLong())).thenReturn(true);
        // balance=100000 (¥1000), frozen=10000 (¥100)
        WalletAccount account = account(100_000L, 10_000L);
        lenient().when(accountMapper.findByOwnerRaw("MERCHANT", "M-1")).thenReturn(account);
        lenient().when(accountMapper.findByOwnerForUpdate("MERCHANT", "M-1"))
                .thenReturn(Optional.of(account));
        lenient().when(merchantMapper.selectById("M-1")).thenReturn(null);
    }

    private static WalletAccount account(long balance, long frozen) {
        WalletAccount a = new WalletAccount();
        a.setDomain("MERCHANT");
        a.setOwnerId("M-1");
        a.setBalanceCents(balance);
        a.setFrozenCents(frozen);
        return a;
    }

    @Test
    @DisplayName("有手续费时拆成两行：WITHDRAW_PAID -净额 + WITHDRAW_FEE -手续费，合计==毛额")
    void feePresent_writesTwoLedgerLines() {
        engine.consumeFrozenSplit(WalletDomain.MERCHANT, "M-1", 9_900L, 100L, "WITHDRAW", "R-1", "提现打款成功");

        ArgumentCaptor<WalletLedger> captor = ArgumentCaptor.forClass(WalletLedger.class);
        verify(ledgerMapper, times(2)).insert(captor.capture());
        List<WalletLedger> lines = captor.getAllValues();
        WalletLedger paid = find(lines, "WITHDRAW_PAID");
        WalletLedger fee = find(lines, "WITHDRAW_FEE");

        assertEquals(-9_900L, paid.getAmountCents());
        assertEquals(-100L, fee.getAmountCents());
        assertEquals(-10_000L, paid.getAmountCents() + fee.getAmountCents());
        // 余额/冻结各只扣一次毛额
        verify(accountMapper).updateBalances(eq("MERCHANT"), eq("M-1"), eq(90_000L), eq(0L), any(Instant.class));
    }

    @Test
    @DisplayName("🔴 两行流水金额之和必须等于毛额（对账恒等式）")
    void twoLinesSumEqualsGross() {
        engine.consumeFrozenSplit(WalletDomain.MERCHANT, "M-1", 9_975L, 25L, "WITHDRAW", "R-2", "ok");
        ArgumentCaptor<WalletLedger> captor = ArgumentCaptor.forClass(WalletLedger.class);
        verify(ledgerMapper, times(2)).insert(captor.capture());
        long sum = captor.getAllValues().stream().mapToLong(WalletLedger::getAmountCents).sum();
        assertEquals(-10_000L, sum);
    }

    @Test
    @DisplayName("无手续费时只记一行（不留 0 元流水噪音）")
    void zeroFee_writesSingleLine() {
        engine.consumeFrozenSplit(WalletDomain.MERCHANT, "M-1", 10_000L, 0L, "WITHDRAW", "R-3", "ok");
        ArgumentCaptor<WalletLedger> captor = ArgumentCaptor.forClass(WalletLedger.class);
        verify(ledgerMapper, times(1)).insert(captor.capture());
        assertEquals("WITHDRAW_PAID", captor.getValue().getEntryType());
        assertEquals(-10_000L, captor.getValue().getAmountCents());
        verify(accountMapper).updateBalances(eq("MERCHANT"), eq("M-1"), eq(90_000L), eq(0L), any(Instant.class));
    }

    @Test
    @DisplayName("快照可追溯：WITHDRAW_PAID 行的 balance_after 是「扣手续费前」的值")
    void balanceAfterSnapshot_isTraceable() {
        engine.consumeFrozenSplit(WalletDomain.MERCHANT, "M-1", 9_900L, 100L, "WITHDRAW", "R-4", "ok");
        ArgumentCaptor<WalletLedger> captor = ArgumentCaptor.forClass(WalletLedger.class);
        verify(ledgerMapper, times(2)).insert(captor.capture());
        WalletLedger paid = find(captor.getAllValues(), "WITHDRAW_PAID");
        WalletLedger fee = find(captor.getAllValues(), "WITHDRAW_FEE");
        assertEquals(90_100L, paid.getBalanceAfter());
        assertEquals(90_000L, fee.getBalanceAfter());
    }

    @Test
    @DisplayName("冻结不足 → 抛 412，既不更新余额也不记流水")
    void insufficientFrozen_throwsAndNoLedger() {
        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> engine.consumeFrozenSplit(WalletDomain.MERCHANT, "M-1", 19_900L, 100L, "WITHDRAW", "R-6", "ok"));
        assertEquals(HttpStatus.PRECONDITION_FAILED, e.getStatusCode());
        verify(ledgerMapper, never()).insert(any(WalletLedger.class));
        verify(accountMapper, never()).updateBalances(anyString(), anyString(), anyLong(), anyLong(), any());
    }

    @Test
    @DisplayName("负数手续费按 0 处理（不产生负向扣款/贷记）")
    void negativeFee_treatedAsZero() {
        engine.consumeFrozenSplit(WalletDomain.MERCHANT, "M-1", 10_000L, -500L, "WITHDRAW", "R-7", "ok");
        ArgumentCaptor<WalletLedger> captor = ArgumentCaptor.forClass(WalletLedger.class);
        verify(ledgerMapper, times(1)).insert(captor.capture());
        assertEquals(-10_000L, captor.getValue().getAmountCents());
    }

    @Test
    @DisplayName("净额与手续费都为 0 → 拒绝（金额不合法）")
    void bothZero_rejected() {
        assertThrows(ResponseStatusException.class,
                () -> engine.consumeFrozenSplit(WalletDomain.MERCHANT, "M-1", 0L, 0L, "WITHDRAW", "R-8", "ok"));
        verify(ledgerMapper, never()).insert(any(WalletLedger.class));
    }

    @Test
    @DisplayName("旧接口 consumeFrozen 行为不变（转发到拆分版，fee=0）")
    void legacyConsumeFrozen_unchanged() {
        engine.consumeFrozen(WalletDomain.MERCHANT, "M-1", 10_000L, "WITHDRAW", "R-9", "ok");
        ArgumentCaptor<WalletLedger> captor = ArgumentCaptor.forClass(WalletLedger.class);
        verify(ledgerMapper, times(1)).insert(captor.capture());
        assertEquals(-10_000L, captor.getValue().getAmountCents());
    }

    @Test
    @DisplayName("WA-061 复核版：分账冲正撞提现冻结返回 FROZEN_DEFERRED（未动账），不落任何账")
    void reverseCredit_frozenGuard_throwsSpecializedException() {
        when(accountMapper.findByOwnerForUpdate("MERCHANT", "M-1"))
                .thenReturn(Optional.of(account(100L, 100L)));
        when(ledgerMapper.findByRef("MERCHANT", "M-1", "SPLIT", "S-1"))
                .thenReturn(Optional.of(new WalletLedger()));

        // WA-061 复核版：撞冻结以返回值表达（FROZEN_DEFERRED，未动账），不再抛异常
        WalletMutationOutcome outcome = engine.reverseCreditAllowNegativeIfPresent(
                WalletDomain.MERCHANT, "M-1", 100L, "SPLIT_REVERSE",
                "SPLIT_REV", "S-1", "SPLIT", "S-1", "退款冲正");

        assertEquals(WalletMutationOutcome.FROZEN_DEFERRED, outcome,
                "冲正后余额=100-100=0 < 冻结 100 ⇒ 未动账转人工");
        verify(accountMapper, never()).updateBalances(anyString(), anyString(), anyLong(), anyLong(), any());
        verify(ledgerMapper, never()).insert(any(WalletLedger.class));
    }

    @Test
    @DisplayName("WA-060 回归：负向扣款允许把余额扣到冻结额以下（欠费挂账），照常记流水")
    void debitAllowNegative_mayFallBelowFrozen_postsLedger() {
        when(accountMapper.findByOwnerForUpdate("MERCHANT", "M-1"))
                .thenReturn(Optional.of(account(100L, 100L)));

        // 2026-10-14 拍板口径：日扣费/佣金冲正/租赁计费允许欠费挂账——提现冻结窗口不再 412
        assertTrue(engine.debitIfAbsentAllowNegative(
                WalletDomain.MERCHANT, "M-1", 100L, "DAILY_FEE",
                "FEE", "2026-11-28", "周期费用日扣"));

        verify(accountMapper).updateBalances(eq("MERCHANT"), eq("M-1"), eq(0L), eq(100L), any(Instant.class));
        ArgumentCaptor<WalletLedger> captor = ArgumentCaptor.forClass(WalletLedger.class);
        verify(ledgerMapper).insert(captor.capture());
        assertEquals(-100L, captor.getValue().getAmountCents());
        assertEquals(0L, captor.getValue().getBalanceAfter());
        assertEquals(100L, captor.getValue().getFrozenAfter(), "冻结分文不动（挂账只动余额）");
    }

    private static WalletLedger find(List<WalletLedger> lines, String entryType) {
        return lines.stream().filter(l -> entryType.equals(l.getEntryType())).findFirst().orElseThrow();
    }

    /** WA-060 复核版：部分退差额冲正走受保护扣减——撞冻结未动账返回 FROZEN_DEFERRED。 */
    @Test
    @DisplayName("WA-060 复核版：debitIfAbsentGuarded 余额将穿冻结 ⇒ FROZEN_DEFERRED 且零副作用")
    void debitGuarded_frozenWouldBreak_defersWithoutMutation() {
        when(accountMapper.findByOwnerForUpdate("MERCHANT", "M-1"))
                .thenReturn(Optional.of(account(100L, 100L)));
        when(ledgerMapper.findByRef("MERCHANT", "M-1", "SPLIT_PARTIAL_REV", "S-1:g50"))
                .thenReturn(Optional.empty());

        WalletMutationOutcome outcome = engine.debitIfAbsentGuarded(
                WalletDomain.MERCHANT, "M-1", 50L, "SPLIT_PARTIAL_REVERSE",
                "SPLIT_PARTIAL_REV", "S-1:g50", "分账部分冲正");

        assertEquals(WalletMutationOutcome.FROZEN_DEFERRED, outcome,
                "100-50=50 < 冻结 100 ⇒ 未动账转人工");
        verify(accountMapper, never()).updateBalances(anyString(), anyString(), anyLong(), anyLong(), any());
        verify(ledgerMapper, never()).insert(any(WalletLedger.class));
    }

    /** WA-060 复核版：扣后余额不穿冻结（=冻结线）⇒ APPLIED 正常落账。 */
    @Test
    @DisplayName("WA-060 复核版：debitIfAbsentGuarded 余额不穿冻结 ⇒ APPLIED 正常落账")
    void debitGuarded_frozenNotBroken_applies() {
        when(accountMapper.findByOwnerForUpdate("MERCHANT", "M-1"))
                .thenReturn(Optional.of(account(600L, 100L)));
        when(ledgerMapper.findByRef("MERCHANT", "M-1", "SPLIT_PARTIAL_REV", "S-1:g0"))
                .thenReturn(Optional.empty());
        when(accountMapper.updateBalances(anyString(), anyString(), anyLong(), anyLong(), any()))
                .thenReturn(1);

        WalletMutationOutcome outcome = engine.debitIfAbsentGuarded(
                WalletDomain.MERCHANT, "M-1", 500L, "SPLIT_PARTIAL_REVERSE",
                "SPLIT_PARTIAL_REV", "S-1:g0", "分账部分冲正");

        assertEquals(WalletMutationOutcome.APPLIED, outcome,
                "600-500=100 ≥ 冻结 100 ⇒ 正常扣减（可扣到冻结线，不穿）");
    }
}
