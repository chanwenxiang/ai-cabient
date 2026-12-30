package com.aicabinet.trade.service;

import com.aicabinet.trade.util.BizIds;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.Merchant;
import com.aicabinet.trade.domain.OrderRevenueSplit;
import com.aicabinet.trade.payment.WeChatProfitSharingService;
import com.aicabinet.trade.payment.WeChatProfitSharingService.ReturnSubmitOutcome;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.mapper.OrderRevenueSplitMapper;
import com.aicabinet.trade.service.wallet.WalletMutationOutcome;
import com.aicabinet.trade.support.RefundResponsibility;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;
@Service
public class RevenueSplitService {
    private static final String WECHAT_SUBMITTED = "WECHAT_SUBMITTED";
    private static final String LEDGER_ONLY = "LEDGER_ONLY";
    private static final String STATUS_SUCCESS = "SUCCESS";
    private static final String SETTLED = "SETTLED";
    private static final String ACCRUED = "ACCRUED";
    private static final String VOIDED = "VOIDED";

    /** WA-061：冲正撞提现冻结转人工跟进的告警类型（每笔一次，靠 VOIDED 终态幂等早退保证重试静默）。 */
    static final String ALERT_WALLET_FROZEN_REVERSAL_DEFERRED = "WALLET_FROZEN_REVERSAL_DEFERRED";

    // R20-2：入账时点判据单源在 OrderCollectionGate（与 SettlementOrderFinalizeService 共用，
    // 防「分账挪到实收、积分还留在结算」这种半修状态）。


    private static final Logger log = LoggerFactory.getLogger(RevenueSplitService.class);

    private final OrderRevenueSplitMapper splitRepository;
    private final DeviceInfoMapper deviceRepository;
    private final MerchantMapper merchantRepository;
    private final WeChatProfitSharingService profitSharingService;
    private final MerchantWalletService merchantWalletService;
    private final ProfitSharingReturnCompensationService returnCompensationService;
    private final ProfitSharingReturnAlertService profitSharingAlertService;
    private final DistributedLockService distributedLockService;
    /** R20-9：分账回退按腿立账的唯一写入口，禁止再直接改 split 的两列 pending。 */
    private final ProfitSharingReturnLegService returnLegService;
    /**
     * R20-2：只为「运营确认完结」这一条手动入账通道读订单状态。
     * 门必须落在<b>钱动作本体</b>这一侧而不是调用方——调用方今天只有 MerchantService，
     * 明天再多一个入口就会绕过；放在这里任何调用者都得过同一道实收判据。
     */
    private final CabinetOrderMapper orderRepository;
    /** MA-487：已确认月结不随退款回写，生成独立待审批调整单。 */
    private final MerchantSettlementBillAdjustmentService settlementBillAdjustmentService;
    /** 2026-12-07：平台分成比例改为系统配置（全局默认 + 商户覆盖），见 {@link #resolvePlatformRateBps}。 */
    private final SystemConfigService systemConfigService;
    /** WA-061：冲正撞冻结转人工时的运营告警通道；null 容忍（既有单测不关心告警）。 */
    private final OpsAlertDispatcher opsAlertDispatcher;

    /**
     * MA-276：事务边界必须整体落在锁内 ⇒ recordSplit（无注解，持锁）经 self 代理调
     * {@link #doRecordSplitInTx}（REQUIRES_NEW）。自引用走 @Lazy 代理，避免构造环。
     */
    private final RevenueSplitService self;

    /** V605 平台退款成本台账（setter 可选注入，避免动 14 参构造器与全部既有单测；生产必注入）。 */
    private PlatformRefundCostLedgerService platformRefundCostLedgerService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setPlatformRefundCostLedgerService(
            PlatformRefundCostLedgerService platformRefundCostLedgerService) {
        this.platformRefundCostLedgerService = platformRefundCostLedgerService;
    }

    public RevenueSplitService(OrderRevenueSplitMapper splitRepository,
                               DeviceInfoMapper deviceRepository,
                               MerchantMapper merchantRepository,
                               WeChatProfitSharingService profitSharingService,
                               MerchantWalletService merchantWalletService,
                               ProfitSharingReturnCompensationService returnCompensationService,
                               ProfitSharingReturnAlertService profitSharingAlertService,
                               DistributedLockService distributedLockService,
                               ProfitSharingReturnLegService returnLegService,
                               CabinetOrderMapper orderRepository,
                               MerchantSettlementBillAdjustmentService settlementBillAdjustmentService,
                               SystemConfigService systemConfigService,
                               OpsAlertDispatcher opsAlertDispatcher,
                               @org.springframework.context.annotation.Lazy RevenueSplitService self) {
        this.splitRepository = splitRepository;
        this.deviceRepository = deviceRepository;
        this.merchantRepository = merchantRepository;
        this.profitSharingService = profitSharingService;
        this.merchantWalletService = merchantWalletService;
        this.returnCompensationService = returnCompensationService;
        this.profitSharingAlertService = profitSharingAlertService;
        this.distributedLockService = distributedLockService;
        this.returnLegService = returnLegService;
        this.orderRepository = orderRepository;
        this.settlementBillAdjustmentService = settlementBillAdjustmentService;
        this.systemConfigService = systemConfigService;
        this.opsAlertDispatcher = opsAlertDispatcher;
        this.self = self;
    }

    /** rateBps 一律钳到 [0,10000]：存量行/手工改库的越界快照不得把平台份额算成负数或超毛额。 */
    static int clampRateBps(int rateBps) {
        return Math.max(0, Math.min(MAX_PLATFORM_RATE_BPS, rateBps));
    }

    /** 重算费率：本行快照优先，但快照同样钳制（null 才回落当前配置）。 */
    private int snapshotRateBps(OrderRevenueSplit split, Merchant merchant) {
        return split.getRateBps() != null
                ? clampRateBps(split.getRateBps()) : resolvePlatformRateBps(merchant);
    }

    /**
     * 差额调整轮次序号（不可变业务元素）：份额 100→80→100→80 时第二轮差额键若只按
     * 目标金额生成会与第一轮撞键被幂等吞账。序号随 split 行同事务递增落库，
     * 回滚则序号一并回滚、重试仍同键；提交后下一轮必为新键。
     */
    private static long nextAdjustmentSeq(OrderRevenueSplit split) {
        long next = split.getAdjustmentSeq() + 1;
        split.setAdjustmentSeq(next);
        return next;
    }

    /**
     * 平台分成比例（bps）单源判据：<b>系统配置优先</b>；仅当配置键缺失（哨兵 &lt; 0）才回落商户列
     * {@code platform_rate_bps}（2026-12-07 拍板）。配置显式 0 = 平台不抽成（合法业务值）。
     *
     * <p>防御性钳制：配置或商户列来自历史/人工改库可能越界，统一夹到 {@code [0, 10000]}，
     * 避免 {@code platform_cents > gross_cents} 导致商户分成变负。
     */
    int resolvePlatformRateBps(Merchant merchant) {
        int fromConfig = systemConfigService.getInt(SystemConfigService.PLATFORM_COMMISSION_RATE_BPS, -1);
        if (fromConfig >= 0) {
            return Math.min(MAX_PLATFORM_RATE_BPS, fromConfig);
        }
        if (merchant == null) {
            return 0;
        }
        return Math.max(0, Math.min(MAX_PLATFORM_RATE_BPS, merchant.getPlatformRateBps()));
    }

    private static final int MAX_PLATFORM_RATE_BPS = 10_000;

    /**
     * MA-276（C15/R23Q-15）：本方法**刻意不带** {@code @Transactional}。
     * 旧形态是「事务包住锁」：@Transactional 在方法入口开事务，锁在事务内获取、finally
     * 里提交前释放 ⇒ 锁失效窗口横跨「解锁 → 事务提交」，第二个持有者读不到未提交的分账行
     * 会再插一次；且 PostgreSQL 里 DuplicateKeyException 之后同事务任何查询都是 25P02，
     * catch 分支的重查根本跑不通。现在是「锁包住事务」：锁内经 self 代理进
     * {@link #doRecordSplitInTx}（REQUIRED——2026-11-16 修订：REQUIRES_NEW 会看不见结算
     * 编排外层事务里未提交的订单行导致 FK violation；重复插入防护由唯一键等待 + DKE 兜底，
     * 见内层方法 javadoc），DKE 分支是 join 形态下的真实兜底路径。
     */
    public Optional<OrderRevenueSplit> recordSplit(CabinetOrder order) {
        if (order == null || order.getOrderId() == null || order.getOrderId().isBlank()) {
            return Optional.empty();
        }
        // AU-182：guard 同步改净额口径（frozen=0 时回落 total，markPaid 时点行为等价；
        // 净额<=0 的全额退款残单不值得建 0 值分账行）
        if (CommissionBaseCalc.netCents(order) <= 0) {
            log.debug("skip revenue split: zero net order {}", order.getOrderId());
            return Optional.empty();
        }
        return runWithOrderSplitLock(order.getOrderId(), () -> self.doRecordSplitInTx(order));
    }

    /**
     * MA-276（2026-11-16 修订：REQUIRES_NEW → **REQUIRED**）。
     *
     * <p>修订原因（CI 全量 E2E 实锤，批 15）：结算编排 {@code SettlementSettleOrchestrator
     * .processRecognitionResultInTx} 是外层事务——先建 cabinet_order 行（**未提交**）再调
     * recordSplit。REQUIRES_NEW 的独立事务看不见外层未提交的订单行 ⇒ 分账行 FK
     * （order_revenue_split_order_id_fkey）必然 violation。FK 可见性是硬约束，分账事务必须
     * 能看见同一工作单元里的订单行 ⇒ REQUIRED：有外层 join，无外层自开短事务。</p>
     *
     * <p>锁语义变化（如实）：join 外层时提交点落回外层方法结束，「锁横跨提交」只在自开
     * 事务的路径（调用方无事务）上成立。join 路径的重复插入防护交给唯一键 uq_split_order：
     * 后来者在 INSERT 上等待前者提交——前者提交则 DKE → findSplitAfterRace（REQUIRES_NEW）
     * 能看见已提交行并返回；前者回滚则 INSERT 成功。等待 + DKE 兜底替代了锁横跨提交。</p>
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRED)
    public Optional<OrderRevenueSplit> doRecordSplitInTx(CabinetOrder order) {
        return doRecordSplit(order);
    }

    /**
     * MA-276（2026-11-16 修正）：插入分账行走 **NESTED**（JDBC savepoint）。
     *
     * <p>唯一键冲突只回滚到 savepoint，外层事务仍然可用；如果直接在 REQUIRED 事务里
     * 让唯一键异常冒出去，PostgreSQL 会把整个事务打成 aborted（25P02），调用方后续的
     * 会话保存/入账全部失败。DKE 后由 {@link #findSplitAfterRace} 在独立事务里读回
     * 已提交的分账行。</p>
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NESTED)
    public void insertSplitNested(OrderRevenueSplit split) {
        splitRepository.save(split);
    }

    /**
     * MA-276：DKE catch 分支的重查必须走**新事务**——PG 里同事务内 INSERT 撞唯一键后
     * 整个事务已 aborted，原重查必抛 25P02。锁现在横跨提交，本方法正常情况下不可达，
     * 仅作锁失效/人为并发时的兜底。
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public Optional<OrderRevenueSplit> findSplitAfterRace(String orderId) {
        return splitRepository.findByOrderIdForUpdate(orderId);
    }

    /** 按订单查分账状态码；无分账记录返回 empty。 */
    @Transactional(readOnly = true)
    public Optional<String> findStatusByOrderId(String orderId) {
        if (orderId == null || orderId.isBlank()) {
            return Optional.empty();
        }
        return splitRepository.findByOrderId(orderId.trim())
                .map(OrderRevenueSplit::getStatus)
                .filter(s -> s != null && !s.isBlank());
    }

    /** package-private：同包夹具把 self 代理委托到这里，走与生产一致的真实逻辑。 */
    Optional<OrderRevenueSplit> doRecordSplit(CabinetOrder order) {
        Optional<OrderRevenueSplit> existing = splitRepository.findByOrderIdForUpdate(order.getOrderId());
        if (existing.isPresent()) {
            // R20-2：这条早退支同时是「实收后再进来一次」的自愈入口——分账行可能是未实收时建的
            // （支付分腿 PENDING），DONE 回调或补缴成功后重调本方法，在此补入账。
            // creditIfAbsent 以 splitId 为幂等键，重复调用只可能命中同一流水，不会双记。
            if (OrderCollectionGate.collected(order)) {
                creditWalletIfLedgerOnly(existing.get());
            }
            return existing;
        }
        DeviceInfo device = deviceRepository.findById(order.getDeviceId()).orElse(null);
        if (device == null || device.getMerchantId() == null || device.getMerchantId().isBlank()) {
            log.debug("skip revenue split: no merchant on device {}", order.getDeviceId());
            return Optional.empty();
        }
        Merchant merchant = merchantRepository.findById(device.getMerchantId()).orElse(null);
        if (merchant == null || !"ACTIVE".equalsIgnoreCase(merchant.getStatus())) {
            log.warn("skip revenue split: merchant missing or inactive {}", device.getMerchantId());
            return Optional.empty();
        }

        // AU-182（2026-10-19 拍板）：分账基数与佣金同源——走 CommissionBaseCalc 净额
        // （冻结毛额−refunded）。此前用 totalAmountCents：金额退不改写 total ⇒ 部分退后
        // 分账不冲减（原 1000 退 700 仍按 1000 拆分）；按行退又会把冻结值再减一遍 total。
        long gross = CommissionBaseCalc.netCents(order);
        // 2026-12-10 复审 #3 方案 A：算的时候就把本次用的费率记下来，落到 rate_bps。
        // 「配置优先」不变（新行仍按当前配置算），但之后退款/改单一律只认本行费率。
        int rateBps = resolvePlatformRateBps(merchant);
        long platform = gross * rateBps / 10_000L;
        long merchantShare = gross - platform;

        OrderRevenueSplit split = new OrderRevenueSplit();
        split.setSplitId(BizIds.nextNumeric());
        split.setOrderId(order.getOrderId());
        split.setMerchantId(merchant.getMerchantId());
        split.setDeviceId(order.getDeviceId());
        split.setGrossCents(gross);
        split.setPlatformCents(platform);
        split.setMerchantCents(merchantShare);
        // 2026-12-10 复审 #3 方案 A：本行费率快照（退款/改单/补结重算的唯一依据）
        split.setRateBps(rateBps);
        split.setSettleAfter(com.aicabinet.trade.support.TimeWindows.now().plusDays(1));
        split.setSettlementBatchNo(BizIds.nextNumeric());
        if (platform <= 0 || merchant.getWechatReceiverId() == null || merchant.getWechatReceiverId().isBlank()) {
            // 拍板 2026-10-17「平台分账先不收」：rate=0 ⇒ merchantCents==订单毛额，
            // 微信服务商**全额分账是否允许未实证**（CB-032 的 30% 单订单上限仅 ⚪ 旁证）
            // ⇒ 0 抽成直接落仅记账，商户份额整笔入钱包，不发分账请求。
            split.setStatus(LEDGER_ONLY);
        } else if (!profitSharingService.isApiReady()) {
            split.setStatus(ACCRUED);
        } else {
            split.setStatus(ACCRUED);
        }
        try {
            self.insertSplitNested(split);
        } catch (DuplicateKeyException e) {
            log.info("split insert raced order={} splitId={}", order.getOrderId(), split.getSplitId());
            // MA-276：NESTED 插入撞唯一键只回滚到 savepoint，外层事务仍可继续；
            // 重查走 REQUIRES_NEW（读完即提交），避免在同事务里做 25P02 查询。
            return self.findSplitAfterRace(order.getOrderId());
        }
        if (OrderCollectionGate.collected(order)) {
            creditWalletIfLedgerOnly(split);
        } else {
            // 未实收：只建分账行不入钱包，等 DONE 回调/补缴成功重进本方法时由早退支补入账。
            log.warn("revenue split recorded but NOT credited (uncollected order) order={} status={} merchantShare={}",
                    order.getOrderId(), order.getStatus(), merchantShare);
        }
        maybeAutoSubmitAccruedSplit(order, split, merchant, 0);
        log.info("分账记账 order={} merchant={} gross={} platform={} merchantShare={} collected={}",
                order.getOrderId(), merchant.getMerchantId(), gross, platform, merchantShare,
                OrderCollectionGate.collected(order));
        return Optional.of(split);
    }

    /**
     * 订单全额退款后冲正分账：已有分账记录改为 VOIDED，避免账本仍显示应分金额。
     *
     * <p>§04#1（2026-12-06，清单「事务先开、锁后取」/ 自身规则 MA-276「锁必须在事务之外」）：
     * 本方法**刻意不带** {@code @Transactional}。旧形态是「事务包住锁」：事务在方法入口先开，
     * {@code runWithOrderSplitLock} 在事务内取锁，{@code finally} 解锁发生在提交**前** ⇒
     * 锁失效窗口横跨「解锁→提交」，并发持有者读不到未提交的 VOIDED 改写、钱包冲正可重放。
     * 现在对齐 {@link #recordSplit} 的范式：锁最外层，事务体经 {@code self} 代理进
     * {@link #doVoidSplitOnFullRefundTx}（REQUIRED——与 MA-276 修订同口径：有外层事务则 join
     * 保 FK 可见性，无外层则自开短事务、锁横跨提交）。
     */
    public void voidSplitOnFullRefund(String orderId) {
        if (orderId == null || orderId.isBlank()) {
            return;
        }
        runWithOrderSplitLock(orderId, () -> self.doVoidSplitOnFullRefundTx(orderId));
    }

    /** V605：责任方版全额冲正。PLATFORM/VENDOR 不冲商户钱包、不回退微信分账，进平台成本台账。 */
    public void voidSplitOnFullRefund(String orderId, String responsibilityParty) {
        if (orderId == null || orderId.isBlank()) {
            return;
        }
        String party = RefundResponsibility.normalize(responsibilityParty);
        runWithOrderSplitLock(orderId, () -> self.doVoidSplitOnFullRefundTx(orderId, party));
    }

    /** §04#1：冲正事务体。必须经 {@code self.} 调用才走代理——同类直调 {@code @Transactional} 失效。 */
    @Transactional
    public void doVoidSplitOnFullRefundTx(String orderId) {
        doVoidSplitOnFullRefund(orderId, RefundResponsibility.MERCHANT);
    }

    @Transactional
    public void doVoidSplitOnFullRefundTx(String orderId, String responsibilityParty) {
        doVoidSplitOnFullRefund(orderId, RefundResponsibility.normalize(responsibilityParty));
    }

    private void doVoidSplitOnFullRefund(String orderId) {
        doVoidSplitOnFullRefund(orderId, RefundResponsibility.MERCHANT);
    }

    private void doVoidSplitOnFullRefund(String orderId, String responsibilityParty) {
        boolean platformBorne = RefundResponsibility.isPlatformBorne(responsibilityParty);
        splitRepository.findByOrderIdForUpdate(orderId).ifPresent(split -> {
            if (VOIDED.equalsIgnoreCase(split.getStatus()) || "REVERSED".equalsIgnoreCase(split.getStatus())) {
                return;
            }
            boolean reversalDeferred;
            if (platformBorne) {
                // V605：平台/厂商责任——商户份额保留。已入钱包/已微信分账的不动；
                // ACCRUED 尚未入账的补记商户份额（幂等键 SPLIT/splitId 与正常入账同键，防双记），
                // 否则分账作废后商户仍少拿，平台承担落空。成本进平台台账（商户份额增量）。
                long merchantShare = Math.max(0, split.getMerchantCents());
                if (ACCRUED.equalsIgnoreCase(split.getStatus()) && merchantShare > 0
                        && split.getMerchantId() != null && split.getSplitId() != null) {
                    merchantWalletService.creditIfAbsent(split.getMerchantId(), merchantShare,
                            "SPLIT_CREDIT", "SPLIT", split.getSplitId(),
                            "平台责任退款商户份额补记 " + orderId);
                }
                if (platformRefundCostLedgerService != null) {
                    platformRefundCostLedgerService.recordFullRefund(orderId, split.getSplitId(),
                            split.getMerchantId(), responsibilityParty,
                            merchantShare + Math.max(0, split.getWalletReversalPendingCents()));
                }
                // 高危6：平台承担全额退后 split 落 VOIDED，待结算聚合只认
                // LEDGER_ONLY/SETTLED ⇒ 已入/补记钱包的商户份额绕过 T+1 可立即提现。
                // 把钱包实际保留额记入 walletPendingSettleCents，聚合按 settleAfter
                // 一并扣减；微信已分账（SUCCESS/WECHAT_SUBMITTED）钱不在钱包，不记。
                String voidStatus = split.getStatus() == null ? "" : split.getStatus().toUpperCase();
                if (LEDGER_ONLY.equals(voidStatus) || SETTLED.equals(voidStatus)
                        || ACCRUED.equals(voidStatus)) {
                    // 已有 walletPendingSettleCents 是此前平台承担部分退补记/保留的差额，
                    // merchantShare 是本行份额本身：VOIDED 后聚合不再认 merchantCents，
                    // 两者须相加（取 max 会漏掉先前差额那一段，仍可提前提走）。
                    split.setWalletPendingSettleCents(
                            Math.max(0, split.getWalletPendingSettleCents())
                                    + merchantShare
                                    + Math.max(0, split.getWalletReversalPendingCents()));
                }
                split.setWalletReversalPendingCents(0);
                reversalDeferred = false;
            } else {
                attemptWeChatReturnOnVoid(split);
                // WA-061：冲正撞提现冻结时返回 true——split 已带人工跟进 failureReason，下方不得清列
                reversalDeferred = reverseWalletCredit(split);
            }
            // MA-487：必须在改 split 前捕获原金额；原 CONFIRMED 账单不动，只追加调整单。
            // V605：平台承担时商户月结份额经济上未减，跳过调整单防月结二次扣回。
            if (!platformBorne) {
                settlementBillAdjustmentService.recordOrderChange(orderId, split, 0, 0, 0, true);
            }
            split.setStatus(VOIDED);
            if (reversalDeferred) {
                // WA-061：冲正欠账待人工——failureReason 在 reverseWalletCredit 的 catch 里已落，
                // 这里绝不能走清列分支，否则人工跟进标记随事务提交被抹掉。
                split.setFailureReason(frozenReversalDeferredReason(split));
            } else {
                split.setFailureReason(null);
            }
            splitRepository.save(split);
            // M01：updateById 忽略 null 列，清列须 wrapper 显式 set(null)；转人工分支保留标记不清列
            if (!reversalDeferred) {
                splitRepository.update(null, com.baomidou.mybatisplus.core.toolkit.Wrappers.<OrderRevenueSplit>lambdaUpdate()
                        .eq(OrderRevenueSplit::getSplitId, split.getSplitId())
                        .set(OrderRevenueSplit::getFailureReason, null));
            }
            log.info("分账已冲正（全额退款） order={} splitId={} reversalDeferred={}",
                    orderId, split.getSplitId(), reversalDeferred);
        });
    }

    /**
     * WA-061：转人工分支的持久跟进标记。status 仍落 VOIDED 终态（防退款重试反复重入、
     * 告警每笔只响一次），钱包欠账事实由本标记 + 告警承载；幂等键（SPLIT_REV/splitId）
     * 不变，冻结释放后可按同键人工重放冲正。
     */
    private static String frozenReversalDeferredReason(OrderRevenueSplit split) {
        long pending = Math.max(0, split.getWalletReversalPendingCents());
        long amount = pending > 0 ? pending : Math.max(0, split.getMerchantCents());
        return "钱包冲正待人工：冲回将击穿提现冻结（" + ALERT_WALLET_FROZEN_REVERSAL_DEFERRED
                + "），待冲回=" + amount + "分，处理提现冻结后按幂等键重放";
    }

    /**
     * 争议改单/部分退后按应付变化调整分账（增额重算、减额部分冲正/回退）。
     *
     * <p>§04#1（2026-12-06 / MA-276）：锁必须在事务之外——去 {@code @Transactional}，
     * {@code runWithOrderSplitLock} 最外层，事务体经 {@code self} 代理进
     * {@link #doAdjustSplitAfterOrderChangeTx}（REQUIRED，见 {@link #recordSplit} 同款口径）。
     */
    public void adjustSplitAfterOrderChange(CabinetOrder order, int priorPayableCents) {
        if (order == null || order.getOrderId() == null || order.getOrderId().isBlank()) {
            return;
        }
        runWithOrderSplitLock(order.getOrderId(),
                () -> self.doAdjustSplitAfterOrderChangeTx(order, priorPayableCents));
    }

    /** V605：争议改单减额的责任方版（增额与责任方无关，仍正常补分账）。 */
    public void adjustSplitAfterOrderChange(CabinetOrder order, int priorPayableCents,
                                            String responsibilityParty) {
        if (order == null || order.getOrderId() == null || order.getOrderId().isBlank()) {
            return;
        }
        String party = RefundResponsibility.normalize(responsibilityParty);
        runWithOrderSplitLock(order.getOrderId(),
                () -> self.doAdjustSplitAfterOrderChangeTx(order, priorPayableCents, party));
    }

    /** §04#1：调整事务体。必须经 {@code self.} 调用才走代理。 */
    @Transactional
    public void doAdjustSplitAfterOrderChangeTx(CabinetOrder order, int priorPayableCents) {
        doAdjustSplitAfterOrderChange(order, priorPayableCents, RefundResponsibility.MERCHANT);
    }

    @Transactional
    public void doAdjustSplitAfterOrderChangeTx(CabinetOrder order, int priorPayableCents,
                                                String responsibilityParty) {
        doAdjustSplitAfterOrderChange(order, priorPayableCents,
                RefundResponsibility.normalize(responsibilityParty));
    }

    private void doAdjustSplitAfterOrderChange(CabinetOrder order, int priorPayableCents,
                                               String responsibilityParty) {
        int newPayable = Math.max(0, order.getTotalAmountCents());
        if (newPayable <= 0) {
            doVoidSplitOnFullRefund(order.getOrderId(), responsibilityParty);
            return;
        }
        if (newPayable >= priorPayableCents) {
            doResyncSplitForOrder(order, responsibilityParty);
            return;
        }
        doAdjustSplitAfterPartialRefund(order, false, responsibilityParty);
    }

    /**
     * 部分退款/改单后按新旧商户分成差额冲正钱包（仅已入账的 LEDGER_ONLY / SETTLED）。
     */
    private void clawbackWalletDelta(OrderRevenueSplit split, long oldMerchantCents, long newMerchantCents) {
        clawbackWalletDelta(split, oldMerchantCents, newMerchantCents, RefundResponsibility.MERCHANT);
    }

    private void clawbackWalletDelta(OrderRevenueSplit split, long oldMerchantCents, long newMerchantCents,
                                     String responsibilityParty) {
        if (split == null || split.getMerchantId() == null || split.getSplitId() == null) {
            return;
        }
        long delta = oldMerchantCents - newMerchantCents;
        if (delta <= 0) {
            return;
        }
        String status = split.getStatus() == null ? "" : split.getStatus().toUpperCase();
        if (RefundResponsibility.isPlatformBorne(responsibilityParty)) {
            // V605：不冲商户。已入钱包（LEDGER_ONLY/SETTLED）保留差额；ACCRUED 尚未入账，
            // 补记差额（后续正常入账只记新份额，合计=旧份额）；微信已分账走 resyncSubmitted 分支不进此路。
            if (ACCRUED.equals(status)) {
                merchantWalletService.creditIfAbsent(split.getMerchantId(), delta,
                        "PLATFORM_REFUND_COMPENSATION", "PLATFORM_COST",
                        split.getSplitId() + ":" + oldMerchantCents + "->" + newMerchantCents
                                + ":a" + nextAdjustmentSeq(split),
                        "平台责任退款商户份额补记 " + split.getOrderId());
                // 补记差额已入钱包但 split 仍 ACCRUED、merchantCents 已是新份额：
                // 差额单列待结算额，防绕 T+1（与全额平台承担同口径）。
                split.setWalletPendingSettleCents(
                        Math.max(0, split.getWalletPendingSettleCents()) + delta);
            } else if (LEDGER_ONLY.equals(status) || SETTLED.equals(status)) {
                // 已入钱包保留差额：merchantCents 随后被改成新份额，聚合只认新份额
                // 会让保留差额绕 T+1；差额单列待结算（聚合 = 新份额 + 本差额 = 旧份额）。
                split.setWalletPendingSettleCents(
                        Math.max(0, split.getWalletPendingSettleCents()) + delta);
            }
            if (platformRefundCostLedgerService != null) {
                platformRefundCostLedgerService.recordPartialRefund(split.getOrderId(), split.getSplitId(),
                        split.getMerchantId(), responsibilityParty, oldMerchantCents, newMerchantCents);
            }
            log.info("平台责任部分退不冲商户 order={} splitId={} merchant={} delta={} party={}",
                    split.getOrderId(), split.getSplitId(), split.getMerchantId(), delta, responsibilityParty);
            return;
        }
        if (!LEDGER_ONLY.equals(status) && !SETTLED.equals(status)) {
            return;
        }
        String refId = split.getSplitId() + ":g" + newMerchantCents + ":a" + nextAdjustmentSeq(split);
        // 审计 T4（2026-10-15）：退款冲正是对账动作而非消费扣款——余额闸（412）不得卡死退款。
        // WA-060 复核版（2026-11-29）：部分退差额冲正同属「扣回类」，与全额退冲正同等保护
        // 提现冻结——改走 {@code debitIfAbsentGuarded}：扣后余额将击穿冻结时不动账、
        // 转 failureReason + 告警人工跟进（同 WA-061 口径），不再裸扣击穿冻结。
        // 历史口径修正说明：T4 解决的「负余额商户退款被 412 卡死」由「撞冻结才拦」保留——
        // 允许扣成负数（余额 < 扣额但未穿冻结）仍照扣挂账，负余额商户退款不再被卡。
        WalletMutationOutcome outcome = merchantWalletService.debitIfAbsentGuarded(
                split.getMerchantId(),
                delta,
                "SPLIT_PARTIAL_REVERSE",
                "SPLIT_PARTIAL_REV",
                refId,
                "分账部分冲正 " + split.getOrderId());
        if (outcome == WalletMutationOutcome.FROZEN_DEFERRED) {
            split.setWalletReversalPendingCents(
                    Math.max(0, split.getWalletReversalPendingCents()) + delta);
            split.setFailureReason(frozenReversalDeferredReason(split));
            log.warn("部分退冲正撞提现冻结，转人工跟进 splitId={} order={} merchant={} delta={} pending={}",
                    split.getSplitId(), split.getOrderId(), split.getMerchantId(), delta,
                    split.getWalletReversalPendingCents());
            if (opsAlertDispatcher != null) {
                opsAlertDispatcher.sendAfterCommit(ALERT_WALLET_FROZEN_REVERSAL_DEFERRED,
                        "钱包部分退冲正撞提现冻结，转人工跟进",
                        "order=" + split.getOrderId() + " splitId=" + split.getSplitId()
                                + " merchant=" + split.getMerchantId() + " 本次待冲回=" + delta
                                + "分，累计待冲回=" + split.getWalletReversalPendingCents() + "分");
            }
            return;
        }
        if (outcome == WalletMutationOutcome.APPLIED) {
            log.info("商户钱包部分冲正 merchant={} amount={} splitId={} newMerchant={} pending={}",
                    split.getMerchantId(), delta, split.getSplitId(), newMerchantCents,
                    split.getWalletReversalPendingCents());
        }
    }

    /**
     * 部分/全额退款后调整分账：账本重算、钱包冲正，已提交微信分账则本地重算并标记需人工回退。
     *
     * <p>§04#1（2026-12-06 / MA-276）：锁必须在事务之外——去 {@code @Transactional}，
     * {@code runWithOrderSplitLock} 最外层，事务体经 {@code self} 代理进
     * {@link #doAdjustSplitAfterPartialRefundTx}（REQUIRED，见 {@link #recordSplit} 同款口径）。
     */
    public void adjustSplitAfterPartialRefund(CabinetOrder order, boolean fullRefund) {
        if (order == null || order.getOrderId() == null || order.getOrderId().isBlank()) {
            return;
        }
        runWithOrderSplitLock(order.getOrderId(),
                () -> self.doAdjustSplitAfterPartialRefundTx(order, fullRefund));
    }

    /** V605：责任方版部分退调整。 */
    public void adjustSplitAfterPartialRefund(CabinetOrder order, boolean fullRefund,
                                              String responsibilityParty) {
        if (order == null || order.getOrderId() == null || order.getOrderId().isBlank()) {
            return;
        }
        String party = RefundResponsibility.normalize(responsibilityParty);
        runWithOrderSplitLock(order.getOrderId(),
                () -> self.doAdjustSplitAfterPartialRefundTx(order, fullRefund, party));
    }

    /** §04#1：部分退/全额退调整事务体。必须经 {@code self.} 调用才走代理。 */
    @Transactional
    public void doAdjustSplitAfterPartialRefundTx(CabinetOrder order, boolean fullRefund) {
        doAdjustSplitAfterPartialRefund(order, fullRefund, RefundResponsibility.MERCHANT);
    }

    @Transactional
    public void doAdjustSplitAfterPartialRefundTx(CabinetOrder order, boolean fullRefund,
                                                  String responsibilityParty) {
        doAdjustSplitAfterPartialRefund(order, fullRefund,
                RefundResponsibility.normalize(responsibilityParty));
    }

    private void doAdjustSplitAfterPartialRefund(CabinetOrder order, boolean fullRefund,
                                                 String responsibilityParty) {
        if (fullRefund) {
            doVoidSplitOnFullRefund(order.getOrderId(), responsibilityParty);
            return;
        }
        var existing = splitRepository.findByOrderIdForUpdate(order.getOrderId());
        if (existing.isEmpty()) {
            return;
        }
        OrderRevenueSplit split = existing.get();
        String status = split.getStatus() == null ? "" : split.getStatus().toUpperCase();
        if (WECHAT_SUBMITTED.equals(status) || STATUS_SUCCESS.equals(status)) {
            resyncSubmittedSplitAfterPartialRefund(order, split, responsibilityParty);
            return;
        }
        doResyncSplitForOrder(order, responsibilityParty);
    }

    private void resyncSubmittedSplitAfterPartialRefund(CabinetOrder order, OrderRevenueSplit split,
                                                        String responsibilityParty) {
        long oldMerchantCents = Math.max(0, split.getMerchantCents());
        Merchant merchant = merchantRepository.findById(split.getMerchantId()).orElse(null);
        if (merchant == null || !"ACTIVE".equalsIgnoreCase(merchant.getStatus())) {
            // 审计批次4：与首记口径一致——商户缺失/停用不做 0 费率重算（会把平台抽成静默
            // 清零、商户多分），保留原拆分并留痕待人工。
            log.warn("skip split resync (partial refund): merchant missing or inactive {}", split.getMerchantId());
            return;
        }
        // 2026-12-10 复审 #3 方案 A：重算用**本行快照费率**，不读当前配置。
        int rateBps = snapshotRateBps(split, merchant);
        // AU-182（2026-10-19 拍板）：基数与佣金同源走 CommissionBaseCalc 净额（冻结毛额−refunded），
        // 金额退/按行退按 refunded 冲减。🔴 冻结毛额由 V384 在首次扣款时点固定，退款/按行退/
        // 争议改单一律不得改写 ⇒ 争议 ADJUST 加价（ADJUST_CHARGE）不进基数，属已知形态
        // （DataConsistencyService#checkPaidGrossConsistency 登记为「佣金基数偏小」）。
        long gross = CommissionBaseCalc.netCents(order);
        long platform = gross * rateBps / 10_000L;
        long merchantShare = gross - platform;
        long returnCents = Math.max(0, oldMerchantCents - merchantShare);
        // V605：与 doVoidSplitOnFullRefund L329 同口径（PLATFORM/VENDOR 均平台承担）。
        boolean platformBorne = RefundResponsibility.isPlatformBorne(responsibilityParty);
        if (platformBorne && returnCents > 0) {
            // 平台/厂商责任：商户已分账份额保留，不发起微信分账回退，差额进平台成本台账
            // （同 clawbackWalletDelta 的 platformBorne 分支口径；金额均为整数分）。
            if (platformRefundCostLedgerService != null) {
                platformRefundCostLedgerService.recordPartialRefund(order.getOrderId(), split.getSplitId(),
                        split.getMerchantId(), responsibilityParty, oldMerchantCents, merchantShare);
            }
            log.info("平台责任部分退不回退微信分账 order={} splitId={} merchant={} delta={} party={}",
                    order.getOrderId(), split.getSplitId(), split.getMerchantId(), returnCents,
                    responsibilityParty);
        } else if (returnCents > 0 && merchant != null) {
            // 微信分账回退 out_return_no：协议幂等键，勿改成纯数字业务单号（lesson #223）
            String outReturnNo = "PSR" + split.getSplitId() + ":g" + merchantShare + ":a" + nextAdjustmentSeq(split);
            // AU-141：同全额路径——finalize 事务内不提交 HTTP，落 PENDING + 补偿任务异步提交
            applyWeChatReturnOutcome(split, outReturnNo, returnCents,
                    ReturnSubmitOutcome.PROCESSING, "部分退款分账回退 " + order.getOrderId());
            // R20-9：按腿排补偿任务，多轮部分退各占一个调度槽（旧实现按 splitId 去重会吞掉第二轮）。
            returnCompensationService.scheduleReturnRetry(
                    split, returnLegService.openLegs(split.getSplitId()), 30);
        }
        // V605：平台承担时跳过月结调整单，防商户月结二次扣回。
        if (!platformBorne) {
            settlementBillAdjustmentService.recordOrderChange(order.getOrderId(), split, gross, platform, merchantShare, false);
        }
        split.setGrossCents(gross);
        split.setPlatformCents(platform);
        split.setMerchantCents(merchantShare);
        // 2026-12-10 复审 #3 方案 A：把本次实际用的费率写回本行（迁移前的 null 行在此固定下来）
        split.setRateBps(rateBps);
        if (gross <= 0) {
            split.setStatus(VOIDED);
            split.setFailureReason("全额退款后分账作废");
        } else if (!platformBorne && returnCents > 0 && split.getFailureReason() != null) {
            // failureReason 已由 applyWeChatReturnOutcome 设置
        } else {
            split.setFailureReason(null);
        }
        splitRepository.save(split);
        // M01+2026-12-02（外部审查）：清列必须条件化——仅 failureReason 最终为 null 才显式清列；
        // 原先无条件 set(null) 会把 if/else 刚设的「全额退款后分账作废」/退款失败标记一并抹掉（WA-061 同类）。
        if (split.getFailureReason() == null) {
            splitRepository.update(null, com.baomidou.mybatisplus.core.toolkit.Wrappers.<OrderRevenueSplit>lambdaUpdate()
                    .eq(OrderRevenueSplit::getSplitId, split.getSplitId())
                    .set(OrderRevenueSplit::getFailureReason, null));
        }
        log.warn("split adjusted after partial refund (submitted wechat) order={} splitId={} oldMerchant={} newMerchant={} returnCents={} pendingReturn={}",
                order.getOrderId(), split.getSplitId(), oldMerchantCents, merchantShare, returnCents,
                split.getWechatPendingReturnNo());
    }

    /** 争议改单增额：已提交微信分账仅本地重算并标记需人工补分账。 */
    private void resyncSubmittedSplitAfterIncrease(CabinetOrder order, OrderRevenueSplit split) {
        long oldMerchantCents = Math.max(0, split.getMerchantCents());
        Merchant merchant = merchantRepository.findById(split.getMerchantId()).orElse(null);
        if (merchant == null || !"ACTIVE".equalsIgnoreCase(merchant.getStatus())) {
            // 审计批次4：同上——缺失/停用不重算，保留原拆分。
            log.warn("skip split resync (increase): merchant missing or inactive {}", split.getMerchantId());
            return;
        }
        // 2026-12-10 复审 #3 方案 A：同部分退款路径——只认本行快照费率。
        int rateBps = snapshotRateBps(split, merchant);
        // AU-182（2026-10-19 拍板）：基数与佣金同源走 CommissionBaseCalc 净额（冻结毛额−refunded），
        // 金额退/按行退按 refunded 冲减。🔴 冻结毛额由 V384 在首次扣款时点固定，退款/按行退/
        // 争议改单一律不得改写 ⇒ 争议 ADJUST 加价（ADJUST_CHARGE）不进基数，属已知形态
        // （DataConsistencyService#checkPaidGrossConsistency 登记为「佣金基数偏小」）。
        long gross = CommissionBaseCalc.netCents(order);
        long platform = gross * rateBps / 10_000L;
        long merchantShare = gross - platform;
        if (merchantShare <= oldMerchantCents) {
            log.info("skip submitted split increase resync order={} oldMerchant={} newMerchant={}",
                    order.getOrderId(), oldMerchantCents, merchantShare);
            return;
        }
        settlementBillAdjustmentService.recordOrderChange(order.getOrderId(), split, gross, platform, merchantShare, false);
        split.setGrossCents(gross);
        split.setPlatformCents(platform);
        split.setMerchantCents(merchantShare);
        // 2026-12-10 复审 #3 方案 A：费率快照随重算一起固化
        split.setRateBps(rateBps);
        split.setFailureReason("改单增额后分账金额已重算，需人工补分账");
        splitRepository.save(split);
        profitSharingAlertService.sendManualSupplementRequired(split, oldMerchantCents, merchantShare);
        log.warn("submitted split recalculated after order increase order={} splitId={} oldMerchant={} newMerchant={}",
                order.getOrderId(), split.getSplitId(), oldMerchantCents, merchantShare);
    }

    private void attemptWeChatReturnOnVoid(OrderRevenueSplit split) {
        if (split == null || split.getMerchantId() == null) {
            return;
        }
        String status = split.getStatus() == null ? "" : split.getStatus().toUpperCase();
        if (!WECHAT_SUBMITTED.equals(status) && !STATUS_SUCCESS.equals(status)) {
            return;
        }
        long amount = Math.max(0, split.getMerchantCents());
        if (amount <= 0) {
            return;
        }
        Merchant merchant = merchantRepository.findById(split.getMerchantId()).orElse(null);
        if (merchant == null) {
            return;
        }
        String outReturnNo = "PSR-FULL-" + split.getSplitId();
        // AU-141（批次 8）：退款 finalize 事务内不再同步提交微信回退 HTTP——直接落一条待确认腿
        // + 按腿排补偿任务（≤30s 异步提交，查单确认 / 重提均在补偿调度器的独立短事务）。
        // 本地商户钱包 clawback 已先行，渠道回退滞后无资损。
        applyWeChatReturnOutcome(split, outReturnNo, amount,
                ReturnSubmitOutcome.PROCESSING, "全额退款分账回退 " + split.getOrderId());
        returnCompensationService.scheduleReturnRetry(
                split, returnLegService.openLegs(split.getSplitId()), 30);
        if (split.getFailureReason() != null) {
            log.warn("wechat profit sharing full return failed splitId={} order={}", split.getSplitId(), split.getOrderId());
        }
    }

    /**
     * R20-9 / CB-085：写入改走「腿表」，不再覆盖 split 上的单值列。
     *
     * <p>改前这里三处 {@code setWechatPendingReturnXxx}，多轮部分退时后一轮把前一轮
     * 整笔抹掉 ⇒ 渠道只回退最后一笔。现在 {@link ProfitSharingReturnLegService#recordOutcome}
     * 按 out_return_no 幂等 upsert 一条腿，并把 split 两列重算成「最老未完结腿」的投影；
     * 补偿任务也按腿排，不再以 splitId 去重。
     */
    private void applyWeChatReturnOutcome(OrderRevenueSplit split,
                                          String outReturnNo,
                                          long returnCents,
                                          ReturnSubmitOutcome outcome,
                                          String failureMessage) {
        if (split == null || returnCents <= 0 || outcome == null) {
            return;
        }
        returnLegService.recordOutcome(split, outReturnNo, returnCents, outcome, failureMessage);
        switch (outcome) {
            case SUCCESS -> split.setFailureReason(null);
            case PROCESSING -> split.setFailureReason(null);
            case FAILED -> {
                split.setFailureReason(failureMessage);
                profitSharingAlertService.sendReturnSubmitFailed(split, outReturnNo, returnCents, failureMessage);
                returnCompensationService.scheduleReturnRetry(
                        split, returnLegService.openLegs(split.getSplitId()), 60);
            }
        }
    }

    /**
     * 运营确认仅记账完结：无微信分账接收方时商户份额已入钱包，运营确认后不再占用「分账待跟进」。
     * 幂等：已 SETTLED / SUCCESS 直接返回。
     *
     * <p>§04#1（2026-12-06 / MA-276）：锁必须在事务之外——去 {@code @Transactional}，
     * {@code runWithOrderSplitLock} 最外层，事务体经 {@code self} 代理进
     * {@link #doConfirmLedgerOnlyTx}（REQUIRED，见 {@link #recordSplit} 同款口径）。
     */
    public OrderRevenueSplit confirmLedgerOnly(OrderRevenueSplit split) {
        if (split == null) {
            throw new IllegalArgumentException("split required");
        }
        if (split.getOrderId() == null || split.getOrderId().isBlank()) {
            throw new IllegalArgumentException("split orderId required");
        }
        return runWithOrderSplitLock(split.getOrderId(),
                () -> self.doConfirmLedgerOnlyTx(split.getSplitId(), split.getOrderId()));
    }

    /** §04#1：确认完结事务体。必须经 {@code self.} 调用才走代理。 */
    @Transactional
    public OrderRevenueSplit doConfirmLedgerOnlyTx(String splitId, String orderId) {
        return doConfirmLedgerOnly(splitId, orderId);
    }

    private OrderRevenueSplit doConfirmLedgerOnly(String splitId, String orderId) {
        OrderRevenueSplit split = splitRepository.findByOrderIdForUpdate(orderId)
                .orElseThrow(() -> new IllegalStateException("分账不存在"));
        if (!splitId.equals(split.getSplitId())) {
            throw new IllegalStateException("分账记录已变更");
        }
        String status = split.getStatus() == null ? "" : split.getStatus().toUpperCase();
        if (SETTLED.equals(status) || STATUS_SUCCESS.equals(status)) {
            return split;
        }
        if (!LEDGER_ONLY.equals(status)) {
            throw new IllegalStateException("仅 LEDGER_ONLY 可确认完结，当前=" + split.getStatus());
        }
        // R20-2：这条是留在手动通道上的"把手"——自动入账已被实收门拦住，但运营点确认完结
        // 仍会把份额打进商户钱包。未实收（支付分腿 PENDING / 待支付单已取消）一律拒绝，
        // 让操作者看见原因，而不是静默放款之后再靠对账发现。
        // 订单行查不到同样拒绝：这条通道的失败方向必须是"少放款"，不能是"凭空造钱"。
        // 用 ResponseStatusException(CONFLICT) 而不是 IllegalStateException：
        // runWithOrderSplitLock 会把其它 Exception 统一包成 500，只有 ResponseStatusException
        // 原样透出——这里要让运营在界面上看到 409 + 具体原因。
        CabinetOrder order = orderRepository.findById(orderId).orElse(null);
        if (order == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "订单 " + orderId + " 查不到，拒绝确认完结（宁可少入账也不凭空放款）");
        }
        if (!OrderCollectionGate.collected(order)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "订单 " + orderId
                    + " 尚未实收（status=" + order.getStatus() + "），不能确认完结；待渠道到账回调或用户补缴后再操作");
        }
        creditWalletIfLedgerOnly(split);
        split.setStatus(SETTLED);
        split.setSettledAt(java.time.Instant.now());
        split.setFailureReason(null);
        splitRepository.save(split);
        // M01：updateById 忽略 null 列，清列须 wrapper 显式 set(null)
        splitRepository.update(null, com.baomidou.mybatisplus.core.toolkit.Wrappers.<OrderRevenueSplit>lambdaUpdate()
                .eq(OrderRevenueSplit::getSplitId, split.getSplitId())
                .set(OrderRevenueSplit::getFailureReason, null));
        return split;
    }

    /** 账本型分账（无微信分账接收方）同步入商户可提现钱包，幂等按 splitId。 */
    private void creditWalletIfLedgerOnly(OrderRevenueSplit split) {
        if (split == null || !LEDGER_ONLY.equalsIgnoreCase(split.getStatus())) {
            return;
        }
        long amount = Math.max(0, split.getMerchantCents());
        if (amount <= 0 || split.getMerchantId() == null || split.getSplitId() == null) {
            return;
        }
        boolean credited = merchantWalletService.creditIfAbsent(
                split.getMerchantId(),
                amount,
                "SPLIT_CREDIT",
                "SPLIT",
                split.getSplitId(),
                "分账入账 " + split.getOrderId());
        if (credited) {
            log.info("商户钱包入账 merchant={} amount={} splitId={}",
                    split.getMerchantId(), amount, split.getSplitId());
        }
    }

    /**
     * 全额退款的钱包冲正。@return true=冲正撞提现冻结已转人工（split 已落跟进标记并已告警），
     * 调用方据此跳过 failureReason 清列。
     */
    private boolean reverseWalletCredit(OrderRevenueSplit split) {
        if (split == null || split.getMerchantId() == null || split.getSplitId() == null) {
            return false;
        }
        long amount = Math.max(0, split.getMerchantCents())
                + Math.max(0, split.getWalletReversalPendingCents());
        if (amount <= 0) {
            return false;
        }
        // AU-181：改 AllowNegative 旁路（与 T4 的 clawbackWalletDelta 同构）——
        // 余额提空/为负商户的退款 finalize 不得被余额闸卡死；refId 不变保幂等。
        // WA-061 复核版（2026-11-29）：冻结闸保留，但撞冻结<b>以返回值表达</b>
        // （{@link WalletMutationOutcome#FROZEN_DEFERRED}，未动账）——不再抛异常：
        // 异常穿引擎 @Transactional 代理边界即 rollback-only，catch 后照样整体回滚。
        // 告警每笔一次的依据：转人工后 split 即 VOIDED 终态，重入在本方法上游被幂等早退拦下。
        WalletMutationOutcome outcome = merchantWalletService.reverseCreditAllowNegativeIfPresent(
                split.getMerchantId(),
                amount,
                "SPLIT_REVERSE",
                new MerchantWalletService.ReverseCreditCommand(
                        "SPLIT_REV", split.getSplitId(), "SPLIT", split.getSplitId(),
                        "分账冲正 " + split.getOrderId()));
        if (outcome == WalletMutationOutcome.FROZEN_DEFERRED) {
            split.setWalletReversalPendingCents(amount);
            // 账务口径（保守形态）：钱包一字不动（商户钱包仍持有该笔分成，欠账事实由 failureReason
            // + 告警承载），不发明「负冻结」之类的新账本形态；冻结释放后可按原幂等键人工重放。
            split.setFailureReason(frozenReversalDeferredReason(split));
            log.warn("退款冲正撞提现冻结，转人工跟进 splitId={} order={} merchant={} amount={}",
                    split.getSplitId(), split.getOrderId(), split.getMerchantId(), amount);
            if (opsAlertDispatcher != null) {
                opsAlertDispatcher.sendAfterCommit(ALERT_WALLET_FROZEN_REVERSAL_DEFERRED,
                        "钱包冲正撞提现冻结，转人工跟进",
                        "order=" + split.getOrderId() + " splitId=" + split.getSplitId()
                                + " merchant=" + split.getMerchantId() + " 待冲回=" + amount + "分");
            }
            return true;
        }
        if (outcome == WalletMutationOutcome.APPLIED) {
            split.setWalletReversalPendingCents(0);
            log.info("商户钱包冲正 merchant={} amount={} splitId={}",
                    split.getMerchantId(), amount, split.getSplitId());
        }
        return false;
    }

    /**
     * 争议改单后按新订单金额重算分账（仅未终态账本可改；已提交微信/已冲正则跳过）。
     *
     * <p>§04#1（2026-12-06 / MA-276）：锁必须在事务之外——去 {@code @Transactional}，
     * {@code runWithOrderSplitLock} 最外层，事务体经 {@code self} 代理进
     * {@link #doResyncSplitForOrderTx}（REQUIRED，见 {@link #recordSplit} 同款口径；
     * 内层 {@code insertSplitNested} 的 NESTED 语义不受影响——REQUIRED 自开/join 后总有事务）。
     */
    public void resyncSplitForOrder(CabinetOrder order) {
        if (order == null || order.getOrderId() == null || order.getOrderId().isBlank()) {
            return;
        }
        runWithOrderSplitLock(order.getOrderId(), () -> self.doResyncSplitForOrderTx(order));
    }

    /** §04#1：重算事务体。必须经 {@code self.} 调用才走代理。 */
    @Transactional
    public void doResyncSplitForOrderTx(CabinetOrder order) {
        doResyncSplitForOrder(order, RefundResponsibility.MERCHANT);
    }

    private void doResyncSplitForOrder(CabinetOrder order, String responsibilityParty) {
        var existing = splitRepository.findByOrderIdForUpdate(order.getOrderId());
        if (existing.isEmpty()) {
            if (order.getTotalAmountCents() > 0) {
                doRecordSplit(order);
            }
            return;
        }
        OrderRevenueSplit split = existing.get();
        String status = split.getStatus() == null ? "" : split.getStatus().toUpperCase();
        if (VOIDED.equals(status) || "REVERSED".equals(status)) {
            log.info("skip split resync order={} status={}", order.getOrderId(), split.getStatus());
            return;
        }
        if (WECHAT_SUBMITTED.equals(status) || STATUS_SUCCESS.equals(status)) {
            resyncSubmittedSplitAfterIncrease(order, split);
            return;
        }
        long oldMerchantCents = Math.max(0, split.getMerchantCents());
        Merchant merchant = merchantRepository.findById(split.getMerchantId()).orElse(null);
        if (merchant == null || !"ACTIVE".equalsIgnoreCase(merchant.getStatus())) {
            // 审计批次4：同上——缺失/停用不按 0 费率重算（钱包 clawback/credit 均会被扭曲），
            // 保留原拆分并留痕待人工。
            log.warn("skip split resync (local): merchant missing or inactive {}", split.getMerchantId());
            return;
        }
        // 2026-12-10 复审 #3 方案 A：三条重算路径（部分退款 / 改单增额 / 本地重算）统一只认
        // 本行快照 rate_bps；null 仅在迁移前未回填的行上出现，回落当前配置并随即写回。
        int rateBps = snapshotRateBps(split, merchant);
        // AU-182（2026-10-19 拍板）：基数与佣金同源走 CommissionBaseCalc 净额（冻结毛额−refunded），
        // 金额退/按行退按 refunded 冲减。🔴 冻结毛额由 V384 在首次扣款时点固定，退款/按行退/
        // 争议改单一律不得改写 ⇒ 争议 ADJUST 加价（ADJUST_CHARGE）不进基数，属已知形态
        // （DataConsistencyService#checkPaidGrossConsistency 登记为「佣金基数偏小」）。
        long gross = CommissionBaseCalc.netCents(order);
        long platform = gross * rateBps / 10_000L;
        long merchantShare = gross - platform;
        // 拍板 2026-10-17「平台分账先不收」：重算后平台份额为 0 ⇒ 这单不再走微信分账
        // （receiver.amount 会等于订单毛额，全额分账是否被服务商允许**未实证**）。
        // ACCRUED 行既没提交微信也没入过钱包，所以翻成 LEDGER_ONLY 后按**全额**入账，
        // 不能走下面的差额补入（差额口径只认 new−old，会把 oldMerchantCents 少付给商户）。
        boolean convertedToLedgerOnly = platform <= 0 && ACCRUED.equals(status);
        if (!convertedToLedgerOnly) {
            clawbackWalletDelta(split, oldMerchantCents, merchantShare, responsibilityParty);
            creditWalletDelta(split, oldMerchantCents, merchantShare);
        } else if (RefundResponsibility.isPlatformBorne(responsibilityParty)
                && merchantShare < oldMerchantCents) {
            // V605：转 LEDGER_ONLY 后只按新份额入账，平台承担差额须另行补记+记台账（clawback 同口径）。
            clawbackWalletDelta(split, oldMerchantCents, merchantShare, responsibilityParty);
        }
        // V605：平台承担的减额跳过月结调整单（增额仍记）；防月结二次扣回。
        boolean platformBorneDecrease = RefundResponsibility.isPlatformBorne(responsibilityParty)
                && merchantShare < oldMerchantCents;
        if (!platformBorneDecrease
                && (gross != split.getGrossCents() || platform != split.getPlatformCents()
                || merchantShare != split.getMerchantCents())) {
            settlementBillAdjustmentService.recordOrderChange(order.getOrderId(), split, gross, platform, merchantShare, false);
        }
        split.setGrossCents(gross);
        split.setPlatformCents(platform);
        split.setMerchantCents(merchantShare);
        // 2026-12-10 复审 #3 方案 A：费率快照随重算一起固化（迁移前 null 行在此定型）
        split.setRateBps(rateBps);
        if (gross <= 0) {
            split.setStatus(VOIDED);
        } else if (convertedToLedgerOnly) {
            split.setStatus(LEDGER_ONLY);
        }
        splitRepository.save(split);
        if (convertedToLedgerOnly && gross > 0) {
            if (OrderCollectionGate.collected(order)) {
                creditWalletIfLedgerOnly(split);
            } else {
                log.warn("repriced split converted to LEDGER_ONLY but NOT credited (uncollected order) "
                        + "order={} status={}", order.getOrderId(), order.getStatus());
            }
        }
        maybeAutoSubmitAccruedSplit(order, split, merchant, oldMerchantCents);
        log.info("分账已按改单重算 order={} gross={} platform={} merchantShare={}",
                order.getOrderId(), gross, platform, merchantShare);
    }

    private void creditWalletDelta(OrderRevenueSplit split, long oldMerchantCents, long newMerchantCents) {
        if (split == null || split.getMerchantId() == null || split.getSplitId() == null) {
            return;
        }
        String status = split.getStatus() == null ? "" : split.getStatus().toUpperCase();
        if (!LEDGER_ONLY.equals(status) && !SETTLED.equals(status)) {
            return;
        }
        long delta = newMerchantCents - oldMerchantCents;
        if (delta <= 0) {
            return;
        }
        String refId = split.getSplitId() + ":g" + newMerchantCents + ":a" + nextAdjustmentSeq(split);
        boolean credited = merchantWalletService.creditIfAbsent(
                split.getMerchantId(),
                delta,
                "SPLIT_PARTIAL_CREDIT",
                "SPLIT_PARTIAL",
                refId,
                "分账部分增额 " + split.getOrderId());
        if (credited) {
            log.info("商户钱包部分增额 merchant={} amount={} splitId={} newMerchant={}",
                    split.getMerchantId(), delta, split.getSplitId(), newMerchantCents);
        }
    }

    /**
     * 争议改单增额后：ACCRUED 且已有微信支付交易号时自动提交分账。
     */
    private void maybeAutoSubmitAccruedSplit(CabinetOrder order,
                                            OrderRevenueSplit split,
                                            Merchant merchant,
                                            long oldMerchantCents) {
        if (order == null || split == null || merchant == null) {
            return;
        }
        String status = split.getStatus() == null ? "" : split.getStatus().toUpperCase();
        if (!ACCRUED.equals(status) || split.getMerchantCents() <= 0) {
            return;
        }
        if (split.getMerchantCents() <= oldMerchantCents) {
            return;
        }
        if (merchant.getWechatReceiverId() == null || merchant.getWechatReceiverId().isBlank()) {
            return;
        }
        if (!profitSharingService.isApiReady()) {
            return;
        }
        String wxTxn = resolveWxTransactionId(order, split);
        if (wxTxn == null) {
            return;
        }
        // 审计 B2（2026-10-16）：分账 HTTP 不得在本事务（争议改单）内执行——
        // 事务提交后再提交分账；失败不回滚改单，submitSplit 自身会落 WECHAT_FAILED 供重试。
        final OrderRevenueSplit splitRef = split;
        final Merchant merchantRef = merchant;
        final String wxTxnRef = wxTxn;
        final String orderIdRef = order.getOrderId();
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    try {
                        profitSharingService.submitSplit(splitRef, merchantRef, wxTxnRef);
                        log.info("auto submit profit sharing after order increase order={} splitId={} wxTxn={}",
                                orderIdRef, splitRef.getSplitId(), wxTxnRef);
                    } catch (RuntimeException e) {
                        log.error("auto submit profit sharing after commit failed order={} splitId={}",
                                orderIdRef, splitRef.getSplitId(), e);
                    }
                }
            });
        } else {
            profitSharingService.submitSplit(splitRef, merchantRef, wxTxnRef);
            log.info("auto submit profit sharing after order increase order={} splitId={} wxTxn={}",
                    orderIdRef, splitRef.getSplitId(), wxTxnRef);
        }
    }

    private static String resolveWxTransactionId(CabinetOrder order, OrderRevenueSplit split) {
        if (order != null && order.getPayTradeNo() != null && !order.getPayTradeNo().isBlank()) {
            return order.getPayTradeNo().trim();
        }
        if (split != null && split.getWechatTransactionId() != null && !split.getWechatTransactionId().isBlank()) {
            return split.getWechatTransactionId().trim();
        }
        return null;
    }

    static String orderSplitLockKey(String orderId) {
        return "order:split:" + orderId;
    }

    @FunctionalInterface
    private interface LockedSplitSupplier<T> {
        T get();
    }

    @FunctionalInterface
    private interface LockedSplitAction {
        void run();
    }

    private void runWithOrderSplitLock(String orderId, LockedSplitAction action) {
        runWithOrderSplitLock(orderId, () -> {
            action.run();
            return null;
        });
    }

    private <T> T runWithOrderSplitLock(String orderId, LockedSplitSupplier<T> action) {
        if (!distributedLockService.tryLock(orderSplitLockKey(orderId), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "分账处理中，请稍后重试");
        }
        // 租约 60s 无看门狗时渠道/DB 慢调用可越租约被第二持有者接管：心跳续租到临界区结束。
        java.util.concurrent.ScheduledFuture<?> heartbeat =
                distributedLockService.startHeartbeat(orderSplitLockKey(orderId), 60);
        try {
            return action.get();
        } catch (ResponseStatusException e) {
            throw e;
        } catch (IllegalStateException e) {
            // MA-289：分账状态机的业务冲突（分账不存在 / 记录已变更 / 仅 LEDGER_ONLY 可确认完结）
            // 抛的是 IllegalStateException，旧封装一律包成 500 ⇒ 运营看到「服务器错误」而不是
            // 「请稍后重试/状态冲突」。这类是可预期的状态竞争，语义上是 409。
            throw new ResponseStatusException(HttpStatus.CONFLICT, e.getMessage(), e);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            distributedLockService.stopHeartbeat(heartbeat);
            distributedLockService.unlock(orderSplitLockKey(orderId));
        }
    }
}
