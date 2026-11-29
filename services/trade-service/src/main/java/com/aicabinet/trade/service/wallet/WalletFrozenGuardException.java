package com.aicabinet.trade.service.wallet;

/**
 * WA-061：退款冲正扣回将<b>击穿提现冻结</b>时，由
 * {@link WalletEngine#reverseCreditAllowNegativeIfPresent} 抛出的专用异常。
 *
 * <p>此前撞冻结抛的是通用 412 {@code ResponseStatusException}，调用方无从区分「冲正撞冻结」
 * 与其它资金冲突 ⇒ {@code RevenueSplitService.reverseWalletCredit} 不捕获，退款 finalize
 * 整体回滚、反复重试反复失败（无人工单/无告警，liveness 缺失）。改抛本异常后：
 * </p>
 * <ul>
 *   <li>钱包锁封装 {@code runWithWalletLock} 按可预期业务冲突<b>原样透传</b>，不被包成 500；</li>
 *   <li>{@code RevenueSplitService.reverseWalletCredit} 按类型捕获，把该笔冲正落成持久的人工
 *       跟进标记（{@code order_revenue_split.failure_reason}，status 仍 VOIDED 终态防重放风暴）
 *       + {@code WALLET_FROZEN_REVERSAL_DEFERRED} 告警，退款 finalize 继续；</li>
 *   <li>冲正幂等键（SPLIT_REV/splitId）不变，冻结释放后可人工按同键安全重放。</li>
 * </ul>
 *
 * <p>字段摘要（account/needed/frozen）供人工跟进标记与告警正文使用；不携带商户可读话术，
 * 客户端兜底话术仍由 GlobalExceptionHandler 统一给追踪号。</p>
 */
public class WalletFrozenGuardException extends RuntimeException {

    /** 钱包账户摘要（{@code domain/ownerId}，如 {@code MERCHANT/M-1}）。 */
    private final String account;

    /** 冲正后将达到的余额（分）——低于该账户的 {@link #frozen} 即被本闸拦下。 */
    private final long needed;

    /** 拦下时账户的提现冻结额（分）。 */
    private final long frozen;

    public WalletFrozenGuardException(String account, long needed, long frozen) {
        super("退款冲正会击穿提现冻结：account=" + account
                + "，冲正后余额=" + needed + "分，冻结=" + frozen + "分（冲正转人工跟进）");
        this.account = account;
        this.needed = needed;
        this.frozen = frozen;
    }

    public String getAccount() {
        return account;
    }

    public long getNeeded() {
        return needed;
    }

    public long getFrozen() {
        return frozen;
    }
}
