package com.aicabinet.trade.service.wallet;

/**
 * 钱包受保护变更的三态结果（WA-060/061 重设计，2026-11-29 复核版）。
 *
 * <p>🔴 为什么是返回值而不是异常：旧设计由 {@code requireBalanceNotBelowFrozen} 在引擎
 * {@code @Transactional} 方法内抛 {@code WalletFrozenGuardException}——异常一旦穿过 Spring
 * 事务代理边界，事务即被标 rollback-only，外层 {@code catch} 无法挽救，退款 finalize
 * 照样整体回滚（复核 2026-11-29 实锤）。改为「预检+变更同锁原子、以返回值表达分歧」：
 * 撞冻结返回 {@link #FROZEN_DEFERRED}，调用方据此转人工，账务零副作用、事务零污染。
 */
public enum WalletMutationOutcome {
    /** 本次变更已生效。 */
    APPLIED,
    /** 幂等跳过：无原流水或该 refType+refId 已处理过（与旧 boolean false 同义）。 */
    IDEMPOTENT_SKIP,
    /** 会击穿提现冻结，<b>未动账</b>——调用方转人工跟进（failureReason + 告警）。 */
    FROZEN_DEFERRED
}
