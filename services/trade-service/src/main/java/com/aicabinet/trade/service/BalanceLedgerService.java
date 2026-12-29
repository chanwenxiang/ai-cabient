package com.aicabinet.trade.service;

import com.aicabinet.common.constants.PayChannels;
import com.aicabinet.common.dto.BalanceTransactionDto;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.trade.domain.PaymentOperation;
import com.aicabinet.trade.domain.UserAccount;
import com.aicabinet.trade.mapper.PaymentOperationMapper;
import com.aicabinet.trade.mapper.UserAccountMapper;
import com.aicabinet.trade.support.ApiMessages;
import com.aicabinet.trade.support.TextTruncate;
import com.aicabinet.trade.util.BizIds;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Service
public class BalanceLedgerService {
    private static final String ADJUST_CHARGE = "ADJUST_CHARGE";
    private static final String CHARGE = "CHARGE";

    private final UserAccountMapper accountRepository;
    private final PaymentOperationMapper operationRepository;
    private final DistributedLockService distributedLockService;
    /** 编程式事务：见 change() 的锁序说明（@Transactional 自调用不生效，故不用注解）。 */
    private final TransactionTemplate txTemplate;

    public BalanceLedgerService(UserAccountMapper accountRepository,
                                PaymentOperationMapper operationRepository,
                                DistributedLockService distributedLockService,
                                TransactionTemplate txTemplate) {
        this.accountRepository = accountRepository;
        this.operationRepository = operationRepository;
        this.distributedLockService = distributedLockService;
        this.txTemplate = txTemplate;
    }

    /**
     * 加锁在事务之外：若事务直接包住 change 整体，DB 连接会在等待 Redis 分布式锁期间就被
     * 占用，同用户高并发时最多可挂住 min(pool, 等锁请求数) 个连接。现在的顺序是
     * 锁 → 开事务 → 提交 → 解锁，等锁阶段零连接占用。
     *
     * <p>MA-066：「余额不足」是**转待支付的业务信号**，不是回滚理由。编程式事务
     * （{@code TransactionTemplate}）没有 {@code noRollbackFor} 概念——回调里逃逸出去的
     * **任何** RuntimeException 都会把参与的全局事务标成 rollback-only，上层吞掉异常后照常
     * 提交只会抛 {@code UnexpectedRollbackException}（2026-11-02 活栈实测：争议 CONFIRM 给
     * 余额不足的用户生成欠款单必 500，订单/工单/风控整链回滚）。这里在回调内收下异常、
     * 事务与锁都退出后再抛：判额发生在扣减之前，写侧本就未发生，语义与原实现一致。</p>
     */
    public PaymentOperation change(Long userId, int deltaCents, String businessType,
                                   String businessId, String idempotencyKey, String reason) {
        return changeTracked(userId, deltaCents, businessType, businessId, idempotencyKey, reason).operation();
    }

    /**
     * 同 {@link #change}，但额外告诉调用方「本次**是否真的**记了这笔流水」。
     *
     * <p>MA-269（2026-11-15）：回调侧原先只能靠「先查一次幂等键」判断重投——**检查与写入不在
     * 同一个临界区**，同一 {@code refund_id} 的两次并发投递都能通过检查，于是余额只扣一次
     * （第二次在 {@link #doChangeTracked} 内被幂等键去重），但调用方的后续动作（推进单据金额）
     * 却各做一次 ⇒ 账面比渠道多退。判据必须由**写入方**给出：只有真正落下流水的那一次
     * {@code applied=true}；重投命中已有流水时 {@code applied=false}，调用方据此跳过一切
     * 「只能发生一次」的后续动作。</p>
     *
     * <p>去重的落点仍是持久化事实（{@code payment_operation.idempotency_key} 唯一索引 +
     * {@code user_account} 行锁内的二次复查），不依赖 Redis 锁租期——锁只是减少争用，
     * 键过期的极端情况下行锁 + 复查仍兜住。</p>
     */
    public AppliedChange changeTracked(Long userId, int deltaCents, String businessType,
                                       String businessId, String idempotencyKey, String reason) {
        final ResponseStatusException[] insufficient = new ResponseStatusException[1];
        AppliedChange result = runWithBalanceLock(userId, () -> txTemplate.execute(tx -> {
            try {
                return doChangeTracked(userId, deltaCents, businessType, businessId, idempotencyKey, reason);
            } catch (ResponseStatusException e) {
                if (!isInsufficientBalance(e)) {
                    throw e;
                }
                insufficient[0] = e;
                return null;
            }
        }));
        if (insufficient[0] != null) {
            throw insufficient[0];
        }
        return result;
    }

    /**
     * 一次余额变动的结果。{@code applied=false} 表示幂等键已存在、本次是重投（**未扣款**），
     * {@code operation} 是首次落账那条流水。
     */
    public record AppliedChange(PaymentOperation operation, boolean applied) {}

    /** 只有账本自己的「余额不足」412 走信号路径；其它 4xx/5xx 仍按原样回滚。 */
    private static boolean isInsufficientBalance(ResponseStatusException e) {
        return e.getStatusCode() == HttpStatus.PRECONDITION_FAILED
                && ApiMessages.INSUFFICIENT_BALANCE.equals(e.getReason());
    }

    private AppliedChange doChangeTracked(Long userId, int deltaCents, String businessType,
                                          String businessId, String idempotencyKey, String reason) {
        if (deltaCents == 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.INVALID_REQUEST);
        }
        var existing = operationRepository.findByIdempotencyKey(idempotencyKey);
        if (existing.isPresent()) {
            AppliedChange replay = replayOutcome(existing.get(), userId, deltaCents, businessType);
            if (replay != null) {
                return replay;
            }
            // 历史 FAILED/REFUND_FAILED 行：钱从未动过，不能按幂等命中假成功返回，
            // 继续走下方真入账并把该行 CAS 转 COMPLETED（只动一次）。
        }

        UserAccount account = accountRepository.findByIdForUpdate(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.ACCOUNT_NOT_FOUND));
        existing = operationRepository.findByIdempotencyKey(idempotencyKey);
        if (existing.isPresent()) {
            AppliedChange replay = replayOutcome(existing.get(), userId, deltaCents, businessType);
            if (replay != null) {
                return replay;
            }
        }
        int before = account.getBalanceCents();
        long next = (long) before + deltaCents;
        if (next < 0) {
            throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED, ApiMessages.INSUFFICIENT_BALANCE);
        }
        if (deltaCents < 0) {
            int frozen = Math.max(0, account.getFrozenCents());
            if ((long) before - frozen + deltaCents < 0) {
                throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED, ApiMessages.INSUFFICIENT_BALANCE);
            }
        }
        if (next > Integer.MAX_VALUE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.INVALID_REQUEST);
        }
        account.setBalanceCents((int) next);
        accountRepository.save(account);

        if (existing.isPresent()) {
            // 历史 FAILED 行真入账：CAS 转 COMPLETED 并补余额快照；CAS 未命中说明并发已推进，
            // 抛错回滚本次账户变更，绝不双动余额。
            PaymentOperation failed = existing.get();
            int changed = operationRepository.update(null,
                    com.baomidou.mybatisplus.core.toolkit.Wrappers.<PaymentOperation>lambdaUpdate()
                            .eq(PaymentOperation::getOperationId, failed.getOperationId())
                            .eq(PaymentOperation::getStatus, failed.getStatus())
                            .set(PaymentOperation::getStatus, "COMPLETED")
                            .set(PaymentOperation::getUserId, userId)
                            .set(PaymentOperation::getOperationType, businessType)
                            .set(PaymentOperation::getAmountCents, Math.abs(deltaCents))
                            .set(PaymentOperation::getOrderId,
                                    resolveCabinetOrderId(businessType, businessId))
                            .set(PaymentOperation::getBalanceBeforeCents, before)
                            .set(PaymentOperation::getBalanceAfterCents, (int) next)
                            .set(PaymentOperation::getReason,
                                    buildReason(businessType, businessId, reason))
                            .set(PaymentOperation::getUpdatedAt, java.time.Instant.now()));
            if (changed == 0) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "余额流水状态已被并发推进，请稍后重试");
            }
            failed.setStatus("COMPLETED");
            failed.setUserId(userId);
            failed.setBalanceBeforeCents(before);
            failed.setBalanceAfterCents((int) next);
            return new AppliedChange(failed, true);
        }

        PaymentOperation operation = new PaymentOperation();
        operation.setOperationId(BizIds.nextNumeric());
        operation.setOrderId(resolveCabinetOrderId(businessType, businessId));
        operation.setOperationType(businessType);
        operation.setAmountCents(Math.abs(deltaCents));
        operation.setChannel(PayChannels.BALANCE);
        operation.setStatus("COMPLETED");
        operation.setIdempotencyKey(idempotencyKey);
        operation.setReason(buildReason(businessType, businessId, reason));
        operation.setUserId(userId);
        operation.setBalanceBeforeCents(before);
        operation.setBalanceAfterCents((int) next);
        return new AppliedChange(operationRepository.saveAndFlush(operation), true);
    }

    /**
     * 幂等键已存在时的重放判定：COMPLETED 且同参 ⇒ applied=false；异参（用户/类型/金额/
     * 方向不一致）⇒ 409 拒绝按异参重放冒充原笔；FAILED/REFUND_FAILED ⇒ 返回 null 表示
     * 钱从未动过、须真入账；其它未终态（PROCESSING/INITIATED 等）结果未确认 ⇒ 409
     * fail-closed，绝不 applied=false 假成功让调用方推进下游。
     */
    private static AppliedChange replayOutcome(PaymentOperation existing, Long userId,
                                               int deltaCents, String businessType) {
        if (existing.getUserId() != null && !existing.getUserId().equals(userId)
                || existing.getOperationType() != null
                        && !existing.getOperationType().equals(businessType)
                || existing.getAmountCents() != Math.abs(deltaCents)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "余额幂等键已存在但参数不一致，拒绝异参重放");
        }
        if ("COMPLETED".equals(existing.getStatus())) {
            if (existing.getBalanceBeforeCents() != null
                    && existing.getBalanceAfterCents() != null) {
                int appliedDelta = existing.getBalanceAfterCents()
                        - existing.getBalanceBeforeCents();
                if (appliedDelta != 0 && Integer.signum(appliedDelta) != Integer.signum(deltaCents)) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "余额幂等键已存在但方向不一致，拒绝异参重放");
                }
            }
            return new AppliedChange(existing, false);
        }
        if ("FAILED".equals(existing.getStatus())
                || "REFUND_FAILED".equals(existing.getStatus())) {
            return null;
        }
        throw new ResponseStatusException(HttpStatus.CONFLICT,
                "余额流水状态未确认（" + existing.getStatus() + "），请勿重复发起");
    }

    /**
     * 记录预授权冻结/释放/冲抵流水（余额字段仅作审计快照；冻结额变更由调用方完成）。
     * 事务边界在锁内侧，理由同 {@link #change}。
     */
    public PaymentOperation recordFreezeOnly(Long userId, BalanceFreezeCommand command) {
        return runWithBalanceLock(userId, () -> txTemplate.execute(tx -> doRecordFreezeOnly(userId, command)));
    }

    public record BalanceFreezeCommand(
            int amountCents, String businessType, String businessId, String idempotencyKey,
            String reason, int balanceBefore, int balanceAfter,
            /** F1-A：订单冲抵类流水（PREAUTH_CAPTURE）须挂 orderId 供净额查询可见；其余为 null */
            String orderId) {}

    private PaymentOperation doRecordFreezeOnly(Long userId, BalanceFreezeCommand command) {
        if (command.amountCents() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.INVALID_REQUEST);
        }
        var existing = operationRepository.findByIdempotencyKey(command.idempotencyKey());
        if (existing.isPresent()) {
            return existing.get();
        }
        PaymentOperation operation = new PaymentOperation();
        operation.setOperationId(BizIds.nextNumeric());
        // F1-A：订单冲抵类流水（PREAUTH_CAPTURE）挂 orderId 供净额查询可见；其余保持 null
        operation.setOrderId(command.orderId());
        operation.setOperationType(command.businessType());
        operation.setAmountCents(command.amountCents());
        operation.setChannel(PayChannels.BALANCE);
        operation.setStatus("COMPLETED");
        operation.setIdempotencyKey(command.idempotencyKey());
        operation.setReason(buildReason(command.businessType(), command.businessId(), command.reason()));
        operation.setUserId(userId);
        operation.setBalanceBeforeCents(command.balanceBefore());
        operation.setBalanceAfterCents(command.balanceAfter());
        return operationRepository.saveAndFlush(operation);
    }

    static String balanceLockKey(long userId) {
        return AdminDashboardService.userBalanceLockKey(userId);
    }

    private <T> T runWithBalanceLock(long userId, java.util.function.Supplier<T> action) {
        if (!distributedLockService.tryLock(balanceLockKey(userId), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "余额处理中，请稍后重试");
        }
        try {
            return action.get();
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            distributedLockService.unlock(balanceLockKey(userId));
        }
    }

    /** 仅购物扣款/退款类流水挂接 cabinet_order，避免充值单号触发 FK 失败。 */
    private static String resolveCabinetOrderId(String businessType, String businessId) {
        if (businessId == null || businessId.isBlank()) return null;
        return switch (businessType) {
            case CHARGE, "REFUND", ADJUST_CHARGE -> businessId;
            default -> null;
        };
    }

    private static String buildReason(String businessType, String businessId, String reason) {
        String base = trim(reason);
        if (businessId == null || businessId.isBlank()) return base;
        if (CHARGE.equals(businessType) || "REFUND".equals(businessType) || ADJUST_CHARGE.equals(businessType)) {
            return base;
        }
        String suffix = "#" + businessId;
        if (base == null || base.isBlank()) return trim(suffix);
        if (base.contains(businessId)) return base;
        return trim(base + " " + suffix);
    }

    /**
     * 用户可见的「余额明细」：只含真正改变可用余额的流水。
     *
     * <p>纯冻结/释放（{@code PREAUTH_FREEZE} / {@code PREAUTH_RELEASE} /
     * {@code BALANCE_REFUND_FREEZE} / {@code BALANCE_REFUND_RELEASE}）只动账户
     * {@code frozen_cents}，可用余额前后一致，被排除在列表外——否则一次「开门准备 → 超时释放」
     * 就往明细里写两条金额相同、余额不变的行，多次开门后用户看到的全是这种噪音
     * （实测 user 10003：21 条流水里 20 条是冻结/释放对）。
     * 冻结状态改由明细页顶部「冻结 ¥x」表达。</p>
     */
    @Transactional(readOnly = true)
    public PageResult<BalanceTransactionDto> list(Long userId, int page, int size) {
        var result = operationRepository.findVisibleByUserIdOrderByCreatedAtDesc(
                userId, PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100)));
        return new PageResult<>(result.getContent().stream().map(this::toDto).toList(),
                result.getNumber(), result.getSize(), result.getTotalElements());
    }

    /**
     * 计算流水的「带符号金额」。
     *
     * <p>优先以可用余额差值（after - before）为准，它天然覆盖购物扣款、退款、预授权冲抵、
     * 充值等所有真正改动用例余额的操作。
     *
     * <p>但 {@code recordFreezeOnly} 写入的**纯冻结 / 纯释放**流水（{@code PREAUTH_FREEZE}、
     * {@code PREAUTH_RELEASE}、{@code BALANCE_REFUND_FREEZE}、{@code BALANCE_REFUND_RELEASE}）
     * 只调整账户冻结额，可用余额前后一致，余额差恒为 0 —— 若沿用上面的算法会让这些流水
     * 全部显示成「¥0.00」，这正是 W-4。此类流水改为取操作金额并按业务方向取符号：
     * 冻结/申请冻结为流出（负），释放/解冻为流入（正）。
     *
     * <p>一致性依据：{@code doRecordFreezeOnly} 的调用方在 {@code capture > 0} / {@code release > 0}
     * 时才落库，故「余额差为 0」与「纯冻结/释放」严格等价，不会误判其它类型。
     */
    private static int resolveSignedAmount(PaymentOperation operation) {
        Integer before = operation.getBalanceBeforeCents();
        Integer after = operation.getBalanceAfterCents();
        if (before != null && after != null) {
            if (!before.equals(after)) {
                return after - before;
            }
            Integer holdAmount = holdSignedAmount(operation.getOperationType(), operation.getAmountCents());
            // 余额未变的已知冻结/释放类型 → 用操作金额表达；未知类型维持原有 0 语义
            return holdAmount != null ? holdAmount : 0;
        }
        // 历史数据缺失余额快照：沿用按操作类型的兜底
        return switch (operation.getOperationType() == null ? "" : operation.getOperationType()) {
            case CHARGE, ADJUST_CHARGE -> -operation.getAmountCents();
            default -> operation.getAmountCents();
        };
    }

    /** 纯冻结/释放类型的带符号金额；非该类返回 {@code null}。 */
    private static Integer holdSignedAmount(String operationType, int amountCents) {
        if (operationType == null) {
            return null;
        }
        return switch (operationType) {
            case "PREAUTH_FREEZE", "BALANCE_REFUND_FREEZE" -> -amountCents;
            case "PREAUTH_RELEASE", "BALANCE_REFUND_RELEASE" -> amountCents;
            default -> null;
        };
    }

    private BalanceTransactionDto toDto(PaymentOperation operation) {
        return new BalanceTransactionDto(operation.getOperationId(), operation.getUserId(),
                operation.getOperationType(), operation.getOrderId(), resolveSignedAmount(operation),
                value(operation.getBalanceBeforeCents()), value(operation.getBalanceAfterCents()),
                operation.getReason(), operation.getCreatedAt());
    }

    private static int value(Integer value) { return value == null ? 0 : value; }
    private static String trim(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        // A7/P3：按 code point 边界截断，不切碎代理对（emoji）
        return TextTruncate.safeTruncate(trimmed, 128);
    }
}
