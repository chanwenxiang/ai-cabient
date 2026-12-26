package com.aicabinet.trade.service;

import com.aicabinet.trade.config.ProviderModeProperties;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.ProviderProfitSharingInstruction;
import com.aicabinet.trade.mapper.MerchantPaymentOnboardingMapper;
import com.aicabinet.trade.mapper.ProviderProfitSharingInstructionMapper;
import com.aicabinet.trade.mapper.ProviderProfitSharingRefundEventMapper;
import com.aicabinet.trade.payment.ProviderChannelClient;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.util.Optional;

/**
 * 服务商模式骨架（第三轮 P0 二清整改）。
 *
 * <p>定性：货属商户、平台供柜收费。开关开启后用户付款进商户子商户号
 * （进件表 external_mch_id，channel=WECHAT 且 ACTIVE），平台柜费以分账抽取；
 * 费率 &gt;30%（微信分账接收方上限）不走分账，标记 LEASE_BILL 单独租赁账单收。
 * 开关默认关：关时 {@link #planForOrder} 直接返回空，现行账本模式不变。
 * 指令以 order_id 唯一幂等；渠道未配置（待服务商凭据联调）指令停 PENDING。</p>
 *
 * <p>高危1修复（2026-12-24）：渠道调用一律移出事务——事务内只落指令
 * （PENDING/RETURN_PENDING）与退款事件幂等台账（V630），提交后 afterCommit
 * 才调渠道并以 CAS 部分更新回写状态/渠道单号；失败写 last_error 留痕，
 * 状态停 FAILED（提交）/RETURN_PENDING（回退）可由重复调用重试，绝不假装成功，
 * 也绝不把调用方事务标 rollback-only。feeBps 夹取 [0,10000] 并告警。
 * 金额一律整数分。</p>
 *
 * <p>⚠️ 上线前未定口径（第10轮批次3 残留，开关开启前必须拍板，勿默认）：
 * ① 分账回退取整尘埃归谁（平台/商户）；② 分账指令未提交（PENDING）时先退款
 * 的顺序与状态收口。开关默认关期间不改现行口径。</p>
 */
@Service
public class ProviderProfitSharingService {

    private static final Logger log = LoggerFactory.getLogger(ProviderProfitSharingService.class);
    static final int PROFIT_SHARING_CAP_BPS = 3000;
    static final int MAX_FEE_BPS = 10_000;

    private final ProviderModeProperties properties;
    private final MerchantPaymentOnboardingMapper onboardingMapper;
    private final ProviderProfitSharingInstructionMapper instructionMapper;
    private final ProviderProfitSharingRefundEventMapper refundEventMapper;
    private final ProviderChannelClient channelClient;

    public ProviderProfitSharingService(ProviderModeProperties properties,
                                        MerchantPaymentOnboardingMapper onboardingMapper,
                                        ProviderProfitSharingInstructionMapper instructionMapper,
                                        ProviderProfitSharingRefundEventMapper refundEventMapper,
                                        ProviderChannelClient channelClient) {
        this.properties = properties;
        this.onboardingMapper = onboardingMapper;
        this.instructionMapper = instructionMapper;
        this.refundEventMapper = refundEventMapper;
        this.channelClient = channelClient;
    }

    public boolean isEnabled() {
        return properties.enabled();
    }

    /** 商户子商户号：仅进件 ACTIVE 且已填 external_mch_id 才可用，否则空（不得回落平台号收款）。 */
    public Optional<String> resolveSubMchId(String merchantId) {
        if (!properties.enabled() || merchantId == null || merchantId.isBlank()) {
            return Optional.empty();
        }
        return onboardingMapper.findByMerchantAndChannel(merchantId, "WECHAT")
                .filter(row -> "ACTIVE".equals(row.getStatus()))
                .map(row -> row.getExternalMchId())
                .filter(id -> id != null && !id.isBlank());
    }

    /**
     * 实收确认点生成分账指令（幂等：同订单重复调用返回既有指令，
     * 既有指令停 PENDING/FAILED 时顺带重试渠道提交）。
     * 开关关/无子商户号返回空并告警——开启模式下无子商户号意味着进件未完成，
     * 不得静默按账本模式收钱。事务内只落 PENDING 指令，渠道提交在 afterCommit。
     */
    @Transactional
    public Optional<ProviderProfitSharingInstruction> planForOrder(CabinetOrder order) {
        if (!properties.enabled() || order == null) {
            return Optional.empty();
        }
        Optional<ProviderProfitSharingInstruction> existing =
                instructionMapper.findByOrderId(order.getOrderId());
        if (existing.isPresent()) {
            ProviderProfitSharingInstruction ins = existing.get();
            if ("PENDING".equals(ins.getStatus()) || "FAILED".equals(ins.getStatus())) {
                scheduleAfterCommit(() -> submitIfPossible(ins));
            }
            return existing;
        }
        Optional<String> subMchId = resolveSubMchId(order.getMerchantId());
        if (subMchId.isEmpty()) {
            log.warn("provider mode on but merchant {} has no active sub_mch_id, order={}",
                    order.getMerchantId(), order.getOrderId());
            return Optional.empty();
        }
        int total = Math.max(0, order.getTotalAmountCents());
        int feeBps = clampFeeBps(properties.platformFeeBps(), order.getOrderId());
        ProviderProfitSharingInstruction ins = new ProviderProfitSharingInstruction();
        ins.setInstructionId("PPS-" + order.getOrderId());
        ins.setOrderId(order.getOrderId());
        ins.setMerchantId(order.getMerchantId());
        ins.setSubMchId(subMchId.get());
        ins.setTotalAmountCents(total);
        ins.setFeeBps(feeBps);
        // 夹取后 platformFeeCents <= total 恒成立，min 为双保险（对齐 V611/V630 CHECK）。
        ins.setPlatformFeeCents(Math.min(total, (int) ((long) total * feeBps / 10_000)));
        ins.setMode(feeBps <= PROFIT_SHARING_CAP_BPS ? "PROFIT_SHARING" : "LEASE_BILL");
        ins.setStatus("PENDING");
        ins.setRefundReturnCents(0);
        ins.setCreatedAt(Instant.now());
        ins.setUpdatedAt(Instant.now());
        instructionMapper.insert(ins);
        scheduleAfterCommit(() -> submitIfPossible(ins));
        return Optional.of(ins);
    }

    /**
     * 退款回退腿：按退款占总额比例回退平台已抽费用，累计不超已抽额。
     *
     * @param refundEventId 退款事件幂等键（退款单号/退款流水号等不可变业务标识，
     *                      必填）：同一事件重放只累加一次（V630 台账
     *                      ON CONFLICT DO NOTHING）；重放时若回退尚停
     *                      RETURN_PENDING，顺带重试渠道回退但不重复累加。
     *                      事务内只落台账+RETURN_PENDING，渠道回退在 afterCommit。
     */
    @Transactional
    public Optional<ProviderProfitSharingInstruction> markRefundReturn(
            String orderId, String refundEventId, int refundCents) {
        if (!properties.enabled() || refundCents <= 0) {
            return Optional.empty();
        }
        if (refundEventId == null || refundEventId.isBlank()) {
            // 无事件键无法幂等，fail-closed：不累加、不调渠道，避免重放双退平台费。
            log.warn("provider refund return rejected: blank refundEventId order={} refundCents={}",
                    orderId, refundCents);
            return Optional.empty();
        }
        Optional<ProviderProfitSharingInstruction> found = instructionMapper.findByOrderId(orderId);
        if (found.isEmpty()) {
            return Optional.empty();
        }
        ProviderProfitSharingInstruction ins = found.get();
        if (ins.getTotalAmountCents() <= 0 || ins.getPlatformFeeCents() <= 0) {
            return Optional.of(ins);
        }
        int proportional = (int) ((long) ins.getPlatformFeeCents() * refundCents
                / ins.getTotalAmountCents());
        int cumulative = Math.min(ins.getPlatformFeeCents(),
                ins.getRefundReturnCents() + Math.max(0, proportional));
        int applied = cumulative - ins.getRefundReturnCents();
        int inserted = refundEventMapper.insertIfAbsent(ins.getInstructionId(),
                refundEventId.trim(), orderId, refundCents, applied, Instant.now());
        if (inserted == 0) {
            // 重放：不重复累加；回退未完成则重试渠道（金额取既有累计值）。
            log.info("provider refund return replay ignored order={} refundEventId={} cumulative={}",
                    orderId, refundEventId.trim(), ins.getRefundReturnCents());
            if ("RETURN_PENDING".equals(ins.getStatus()) && ins.getRefundReturnCents() > 0) {
                int retryCumulative = ins.getRefundReturnCents();
                scheduleAfterCommit(() -> submitReturnIfPossible(ins, retryCumulative));
            }
            return Optional.of(ins);
        }
        // CAS 累加：并发退款已改累计值时本次整事务回滚（含事件台账），
        // 调用方以同一 refundEventId 重试即可，不丢累加、不重复累加。
        int updated = instructionMapper.update(null,
                Wrappers.<ProviderProfitSharingInstruction>lambdaUpdate()
                        .set(ProviderProfitSharingInstruction::getRefundReturnCents, cumulative)
                        .set(ProviderProfitSharingInstruction::getStatus, "RETURN_PENDING")
                        .set(ProviderProfitSharingInstruction::getUpdatedAt, Instant.now())
                        .eq(ProviderProfitSharingInstruction::getInstructionId,
                                ins.getInstructionId())
                        .eq(ProviderProfitSharingInstruction::getRefundReturnCents,
                                ins.getRefundReturnCents()));
        if (updated == 0) {
            throw new IllegalStateException(
                    "provider refund return CAS conflict, retry with same refundEventId order="
                            + orderId);
        }
        ins.setRefundReturnCents(cumulative);
        ins.setStatus("RETURN_PENDING");
        ins.setUpdatedAt(Instant.now());
        if (cumulative > 0) {
            scheduleAfterCommit(() -> submitReturnIfPossible(ins, cumulative));
        }
        return Optional.of(ins);
    }

    /**
     * @deprecated 无退款事件键无法幂等（重放会重复累加），fail-closed 不累加、
     * 不调渠道；调用方必须改用 {@link #markRefundReturn(String, String, int)}
     * 并传退款单号/退款流水号。
     */
    @Deprecated
    public Optional<ProviderProfitSharingInstruction> markRefundReturn(String orderId, int refundCents) {
        log.warn("provider refund return rejected: legacy call without refundEventId "
                + "order={} refundCents={} (fail-closed, not accumulated)", orderId, refundCents);
        if (!properties.enabled()) {
            return Optional.empty();
        }
        return instructionMapper.findByOrderId(orderId);
    }

    private int clampFeeBps(int feeBps, String orderId) {
        if (feeBps < 0 || feeBps > MAX_FEE_BPS) {
            log.warn("provider platformFeeBps={} out of [0,{}] clamped, order={}",
                    feeBps, MAX_FEE_BPS, orderId);
            return Math.max(0, Math.min(MAX_FEE_BPS, feeBps));
        }
        return feeBps;
    }

    /**
     * 渠道调用移出事务：有活跃事务时注册 afterCommit（调用方事务亦然），
     * 无事务时直接执行。action 自身吞异常留痕，绝不回滚已提交的指令。
     */
    private void scheduleAfterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()
                && TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(
                    new TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            action.run();
                        }
                    });
        } else {
            action.run();
        }
    }

    /** afterCommit 执行（无事务上下文）：调渠道后 CAS 回写，失败留痕停 FAILED 可重试。 */
    private void submitIfPossible(ProviderProfitSharingInstruction ins) {
        if (!channelClient.isConfigured() || !"PROFIT_SHARING".equals(ins.getMode())) {
            return;
        }
        try {
            String channelRef = channelClient.submitProfitSharing(ins);
            int updated = instructionMapper.update(null,
                    Wrappers.<ProviderProfitSharingInstruction>lambdaUpdate()
                            .set(ProviderProfitSharingInstruction::getStatus, "SUBMITTED")
                            .set(ProviderProfitSharingInstruction::getChannelRef, channelRef)
                            .setSql("last_error = NULL")
                            .set(ProviderProfitSharingInstruction::getUpdatedAt, Instant.now())
                            .eq(ProviderProfitSharingInstruction::getInstructionId,
                                    ins.getInstructionId())
                            .in(ProviderProfitSharingInstruction::getStatus,
                                    "PENDING", "FAILED"));
            if (updated > 0) {
                ins.setStatus("SUBMITTED");
                ins.setChannelRef(channelRef);
                ins.setLastError(null);
            } else {
                log.warn("provider profit sharing submit CAS missed instruction={} "
                        + "(concurrent state change), channelRef={}",
                        ins.getInstructionId(), channelRef);
            }
        } catch (RuntimeException e) {
            log.error("provider profit sharing submit failed instruction={} order={} "
                    + "(stays FAILED, retry via planForOrder)",
                    ins.getInstructionId(), ins.getOrderId(), e);
            ins.setStatus("FAILED");
            ins.setLastError(truncateError(e));
            instructionMapper.update(null,
                    Wrappers.<ProviderProfitSharingInstruction>lambdaUpdate()
                            .set(ProviderProfitSharingInstruction::getStatus, "FAILED")
                            .set(ProviderProfitSharingInstruction::getLastError, ins.getLastError())
                            .set(ProviderProfitSharingInstruction::getUpdatedAt, Instant.now())
                            .eq(ProviderProfitSharingInstruction::getInstructionId,
                                    ins.getInstructionId())
                            .in(ProviderProfitSharingInstruction::getStatus,
                                    "PENDING", "FAILED"));
        }
    }

    /** afterCommit 执行：回退成功 CAS 置 RETURNED；失败留痕停 RETURN_PENDING 可重试。 */
    private void submitReturnIfPossible(ProviderProfitSharingInstruction ins, int cumulative) {
        if (!channelClient.isConfigured() || !"PROFIT_SHARING".equals(ins.getMode())) {
            return;
        }
        try {
            String channelRef = channelClient.submitReturn(ins, cumulative);
            int updated = instructionMapper.update(null,
                    Wrappers.<ProviderProfitSharingInstruction>lambdaUpdate()
                            .set(ProviderProfitSharingInstruction::getStatus, "RETURNED")
                            .set(ProviderProfitSharingInstruction::getChannelRef, channelRef)
                            .set(ProviderProfitSharingInstruction::getLastError, null)
                            .set(ProviderProfitSharingInstruction::getUpdatedAt, Instant.now())
                            .eq(ProviderProfitSharingInstruction::getInstructionId,
                                    ins.getInstructionId())
                            .eq(ProviderProfitSharingInstruction::getStatus, "RETURN_PENDING")
                            // 累计值 CAS：期间又有新退款累加时不误置 RETURNED，
                            // 由新一轮 afterCommit 以新累计值提交。
                            .eq(ProviderProfitSharingInstruction::getRefundReturnCents, cumulative));
            if (updated > 0) {
                ins.setStatus("RETURNED");
                ins.setChannelRef(channelRef);
                ins.setLastError(null);
            } else {
                log.warn("provider profit sharing return CAS missed instruction={} cumulative={} "
                        + "(newer refund accumulated, stays RETURN_PENDING)",
                        ins.getInstructionId(), cumulative);
            }
        } catch (RuntimeException e) {
            log.error("provider profit sharing return failed instruction={} order={} cumulative={} "
                    + "(stays RETURN_PENDING, retry via replaying refund event)",
                    ins.getInstructionId(), ins.getOrderId(), cumulative, e);
            ins.setLastError(truncateError(e));
            instructionMapper.update(null,
                    Wrappers.<ProviderProfitSharingInstruction>lambdaUpdate()
                            .set(ProviderProfitSharingInstruction::getLastError, ins.getLastError())
                            .set(ProviderProfitSharingInstruction::getUpdatedAt, Instant.now())
                            .eq(ProviderProfitSharingInstruction::getInstructionId,
                                    ins.getInstructionId())
                            .eq(ProviderProfitSharingInstruction::getStatus, "RETURN_PENDING"));
        }
    }

    private String truncateError(RuntimeException e) {
        String message = e.getClass().getSimpleName() + ": " + e.getMessage();
        return message.length() > 512 ? message.substring(0, 512) : message;
    }
}
