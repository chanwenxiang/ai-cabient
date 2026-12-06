package com.aicabinet.trade.service.wallet;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 钱包账本 {@code wallet_ledger.entry_type} 的关键类型**单源**（§05#30，2026-12-06）。
 *
 * <p>起因：对账判据把「不动总余额的备忘类型」写成 SQL 字面量清单
 * （原 {@code DataConsistencyService.LEDGER_MEMO_ENTRY_TYPES = "'WITHDRAW_FREEZE', 'WITHDRAW_RELEASE'"}），
 * {@link WalletEngine} 的冻结占用额判据又手写了另一份含 PAID/FEE 的清单——两份都是
 * 手写字面量，新增动冻结/动余额的 entryType 时任何一处漏改都会让对账静默失真
 * （与 lessons-learned #326「净额类型 4 份手写副本」同型的事故面）。
 *
 * <p>规则：**任何**需要枚举这些 entryType 的地方（Java 判据、拼接 SQL）一律引用本类常量，
 * 禁止再写字面清单；新增类型先在这里登记。
 */
public final class WalletLedgerEntryTypes {

    /** 提现冻结：amount 记负、frozen 增加，balance 不动 ⇒ 备忘行。 */
    public static final String WITHDRAW_FREEZE = "WITHDRAW_FREEZE";
    /** 提现解冻/释放：amount 记正、frozen 减少，balance 不动 ⇒ 备忘行。 */
    public static final String WITHDRAW_RELEASE = "WITHDRAW_RELEASE";
    /** 提现打款：balance 与 frozen 同减毛额（拆 WITHDRAW_PAID + WITHDRAW_FEE 两行）。 */
    public static final String WITHDRAW_PAID = "WITHDRAW_PAID";
    /** 提现手续费。 */
    public static final String WITHDRAW_FEE = "WITHDRAW_FEE";

    /**
     * **备忘行**集合：只挪冻结维度、<b>不改变总余额</b>（freeze 不动 balance、release 亦不动）。
     * 「Σ资金流水 = 总余额」与「流水链逐行连续」两类对账判据必须剔除它们
     * （消费方：{@code DataConsistencyService.checkWalletLedgerSumConsistency} /
     * {@code checkWalletLedgerChainConsistency}）。
     */
    public static final Set<String> MEMO_ENTRY_TYPES = Set.of(WITHDRAW_FREEZE, WITHDRAW_RELEASE);

    /**
     * 备忘类型的 SQL 字面量清单（{@code 'A', 'B'} 形态，可直接拼进
     * {@code entry_type IN (...)} / {@code NOT IN (...)}）。**只由** {@link #MEMO_ENTRY_TYPES}
     * 派生，不允许任何手写副本；用 List 派生以固定拼接顺序（{@code Set.of} 顺序不保证）。
     */
    public static final String MEMO_ENTRY_TYPES_SQL = List.of(WITHDRAW_FREEZE, WITHDRAW_RELEASE).stream()
            .map(t -> "'" + t + "'")
            .collect(Collectors.joining(", "));

    /**
     * 会改动「冻结占用额」的流水类型：冻结记负、释放/扣款记正 ⇒ 单笔提现占用额 = {@code -Σamount}。
     * 新增任何动冻结的 entryType 必须加进来，否则该单的幂等判据会把占用额算小（多释放）。
     */
    public static final Set<String> FROZEN_ENTRY_TYPES =
            Set.of(WITHDRAW_FREEZE, WITHDRAW_RELEASE, WITHDRAW_PAID, WITHDRAW_FEE);

    private WalletLedgerEntryTypes() {
    }
}
