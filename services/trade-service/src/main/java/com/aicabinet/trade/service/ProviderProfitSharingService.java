package com.aicabinet.trade.service;

import com.aicabinet.trade.config.ProviderModeProperties;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.ProviderProfitSharingInstruction;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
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
 * ① 分账回退取整尘埃归谁（平台/商户，现 floor 归平台）；② LEASE_BILL
 * （&gt;30%）租赁账单的生成/收取语义。两者未定前由
 * {@link #validateProviderModeWiring} 启动守卫禁止开启未接线配置。
 * 退款先于分账提交的顺序已收口：累加保留 PENDING/FAILED，提交成功链式回退。</p>
 */
@Service
public class ProviderProfitSharingService
        implements org.springframework.beans.factory.InitializingBean {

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

    /** 设备→商户解析（setter 可选注入，手工构造夹具零改动；未注入时下单解析 fail-closed）。 */
    private DeviceInfoMapper deviceInfoMapper;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setDeviceInfoMapper(DeviceInfoMapper deviceInfoMapper) {
        this.deviceInfoMapper = deviceInfoMapper;
    }

    /**
     * U-B1/U-B4 启动守卫（全 profile，含 dev/staging）：服务商模式未接线时禁止开启。
     * 渠道客户端未配置（现仅 Noop 实现）时 enabled=true 会让用户付款进平台号（二清）
     * 且分账永远停 PENDING；platformFeeBps&gt;3000 时 LEASE_BILL 无生成/消费方
     * （现有 DeviceDataFeeBill 是设备流量费月账单，非销售额比例租赁费，不得硬接），
     * 指令永久 PENDING。两者一律启动失败，须先完成渠道联调/租赁账单语义拍板再开启。
     */
    @Override
    public void afterPropertiesSet() {
        validateProviderModeWiring();
    }

    void validateProviderModeWiring() {
        if (!properties.enabled()) {
            return;
        }
        if (!channelClient.isConfigured()) {
            throw new IllegalStateException(
                    "aicabinet.provider-mode.enabled=true but provider channel client is not "
                            + "configured (待微信支付服务商凭据联调); refusing to start to avoid "
                            + "collecting merchant funds into the platform account (二清)");
        }
        if (properties.platformFeeBps() > PROFIT_SHARING_CAP_BPS) {
            throw new IllegalStateException(
                    "aicabinet.provider-mode.platform-fee-bps=" + properties.platformFeeBps()
                            + " exceeds profit-sharing cap " + PROFIT_SHARING_CAP_BPS
                            + "bps and LEASE_BILL has no bill generation/consumer yet; "
                            + "refusing to start (租赁账单语义待拍板)");
        }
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
     * 下单侧子商户号解析（U-B1）：会话只有 deviceId，经设备行取 merchantId 再走
     * {@link #resolveSubMchId}。开关关返回空（直连口径）；开关开但设备/商户/进件
     * 任一缺失也返回空，调用方必须 fail-closed 拒绝下单，不得回落平台号收款。
     */
    public Optional<String> resolveSubMchIdForDevice(String deviceId) {
        if (!properties.enabled() || deviceId == null || deviceId.isBlank()
                || deviceInfoMapper == null) {
            return Optional.empty();
        }
        return deviceInfoMapper.findById(deviceId)
                .map(device -> device.getMerchantId())
                .flatMap(this::resolveSubMchId);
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
        if ("LEASE_BILL".equals(ins.getMode())) {
            // U-B4 纵深：启动守卫已禁 >3000bps 配置；仍走到这里说明配置被绕过/历史数据，
            // LEASE_BILL 无账单生成/消费方，指令将停 PENDING，必须 ERROR 留痕转人工，
            // 不得静默当作已收费（租赁账单语义待拍板，见 validateProviderModeWiring）。
            log.error("provider LEASE_BILL instruction has no bill consumer, stays PENDING "
                    + "for manual handling instruction={} order={} feeBps={} platformFeeCents={}",
                    ins.getInstructionId(), ins.getOrderId(), feeBps, ins.getPlatformFeeCents());
        }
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
        if (!"PROFIT_SHARING".equals(ins.getMode())) {
            // LEASE_BILL：平台费未走分账抽取（且账单未生成，见 U-B4），无可回退的
            // 已抽额；不落事件、不改状态，避免指令被推入 RETURN_PENDING 永久悬空。
            log.warn("provider refund return skipped for non-PROFIT_SHARING instruction={} "
                    + "order={} mode={} refundCents={}",
                    ins.getInstructionId(), orderId, ins.getMode(), refundCents);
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
            if (ins.getRefundReturnCents() > 0
                    && ("RETURN_PENDING".equals(ins.getStatus())
                    || "SUBMITTED".equals(ins.getStatus()))) {
                // SUBMITTED+已有累计 = 回退腿曾漏触发（如分账提交成功后才累加），
                // 重放时自愈推入 RETURN_PENDING 再提交；CAS 防并发重复推进。
                int retryCumulative = ins.getRefundReturnCents();
                if ("SUBMITTED".equals(ins.getStatus())) {
                    int moved = instructionMapper.update(null,
                            Wrappers.<ProviderProfitSharingInstruction>lambdaUpdate()
                                    .set(ProviderProfitSharingInstruction::getStatus,
                                            "RETURN_PENDING")
                                    .set(ProviderProfitSharingInstruction::getUpdatedAt,
                                            Instant.now())
                                    .eq(ProviderProfitSharingInstruction::getInstructionId,
                                            ins.getInstructionId())
                                    .eq(ProviderProfitSharingInstruction::getStatus, "SUBMITTED")
                                    .eq(ProviderProfitSharingInstruction::getRefundReturnCents,
                                            retryCumulative));
                    if (moved == 0) {
                        return Optional.of(ins);
                    }
                    ins.setStatus("RETURN_PENDING");
                }
                scheduleAfterCommit(() -> submitReturnIfPossible(ins, retryCumulative));
            }
            return Optional.of(ins);
        }
        if (applied <= 0) {
            // U-B3：比例取整为 0（尘埃）或累计已封顶时只落事件台账（上方已插入，
            // applied=0），不改累计、不改状态、不提交渠道——此前无条件置
            // RETURN_PENDING 会让已 RETURNED 的指令倒退并重复 submitReturn。
            log.info("provider refund return applied=0, state unchanged order={} "
                    + "refundEventId={} status={} cumulative={}",
                    orderId, refundEventId.trim(), ins.getStatus(), cumulative);
            return Optional.of(ins);
        }
        // 分账尚未提交（PENDING/FAILED）时先退款：累加回退额但保留原状态，
        // 否则覆盖成 RETURN_PENDING 后 submitIfPossible 的 CAS（PENDING/FAILED）
        // 永不命中、分账永不提交；提交成功后由 submitIfPossible 链式触发回退。
        boolean sharingSubmitted = "SUBMITTED".equals(ins.getStatus())
                || "RETURN_PENDING".equals(ins.getStatus())
                || "RETURNED".equals(ins.getStatus());
        String nextStatus = sharingSubmitted ? "RETURN_PENDING" : ins.getStatus();
        // CAS 累加：并发退款已改累计值/状态时本次整事务回滚（含事件台账），
        // 调用方以同一 refundEventId 重试即可，不丢累加、不重复累加。
        int updated = instructionMapper.update(null,
                Wrappers.<ProviderProfitSharingInstruction>lambdaUpdate()
                        .set(ProviderProfitSharingInstruction::getRefundReturnCents, cumulative)
                        .set(ProviderProfitSharingInstruction::getStatus, nextStatus)
                        .set(ProviderProfitSharingInstruction::getUpdatedAt, Instant.now())
                        .eq(ProviderProfitSharingInstruction::getInstructionId,
                                ins.getInstructionId())
                        .eq(ProviderProfitSharingInstruction::getStatus, ins.getStatus())
                        .eq(ProviderProfitSharingInstruction::getRefundReturnCents,
                                ins.getRefundReturnCents()));
        if (updated == 0) {
            throw new IllegalStateException(
                    "provider refund return CAS conflict, retry with same refundEventId order="
                            + orderId);
        }
        ins.setRefundReturnCents(cumulative);
        ins.setStatus(nextStatus);
        ins.setUpdatedAt(Instant.now());
        if (sharingSubmitted) {
            scheduleAfterCommit(() -> submitReturnIfPossible(ins, cumulative));
        } else {
            log.warn("provider refund return accumulated before profit sharing submitted "
                    + "instruction={} order={} status={} cumulative={} "
                    + "(return will chain after submit succeeds)",
                    ins.getInstructionId(), orderId, nextStatus, cumulative);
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
                // 退款先于分账提交时回退额已累加在指令上（markRefundReturn 保留
                // PENDING/FAILED 状态）；提交成功后重读最新累计，链式触发回退，
                // 否则平台费全额抽取后无人回退。
                instructionMapper.findByOrderId(ins.getOrderId())
                        .filter(fresh -> fresh.getRefundReturnCents() > 0)
                        .ifPresent(fresh -> {
                            int cumulative = fresh.getRefundReturnCents();
                            int moved = instructionMapper.update(null,
                                    Wrappers.<ProviderProfitSharingInstruction>lambdaUpdate()
                                            .set(ProviderProfitSharingInstruction::getStatus,
                                                    "RETURN_PENDING")
                                            .set(ProviderProfitSharingInstruction::getUpdatedAt,
                                                    Instant.now())
                                            .eq(ProviderProfitSharingInstruction::getInstructionId,
                                                    ins.getInstructionId())
                                            .eq(ProviderProfitSharingInstruction::getStatus,
                                                    "SUBMITTED")
                                            .eq(ProviderProfitSharingInstruction::getRefundReturnCents,
                                                    cumulative));
                            if (moved > 0) {
                                fresh.setStatus("RETURN_PENDING");
                                submitReturnIfPossible(fresh, cumulative);
                            }
                        });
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
