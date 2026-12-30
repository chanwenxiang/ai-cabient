package com.aicabinet.trade.service;

import com.aicabinet.common.constants.CabinetConstants;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.DeviceRentalBill;
import com.aicabinet.trade.domain.DeviceRentalDeposit;
import com.aicabinet.trade.domain.DeviceRentalDepositEvent;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.DeviceRentalBillMapper;
import com.aicabinet.trade.mapper.DeviceRentalDepositEventMapper;
import com.aicabinet.trade.mapper.DeviceRentalDepositMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 设备租赁闭环（CB-034）：coopMode=RENTAL 的柜机按月出应收租金账单、押金收据化、欠租自动锁柜。
 *
 * <p><b>边界（读 CB-034 结论 1/2/3/4/6）</b>：</p>
 * <ol>
 *   <li><b>押金是负债不是收入</b>：不走平台资金池台账。收取方式按 {@code charge_mode} 分两条：
 *       <b>ONLINE</b>=登记即从商户余额真扣、结算时净额回入商户余额（走钱包幂等，可负=欠款，见
 *       {@code registerDeposit} 的 DEPOSIT_CHARGE 与 {@code settle} 的 DEPOSIT_RETURN）；
 *       <b>OFFLINE</b>=线下收缴只做收据化登记、系统不动钱（存量行为主）。
 *       两种模式都：登记→扣款抵扣→结算返还，每笔扣款必须填依据并留审计。</li>
 *   <li><b>租金是应收不是应付</b>：与 DeviceDataFeeBill 同为<b>商户应付</b>（柜机流量费由商户承担，
 *       快照口径分/天，2026-10-16 F-3 拍板；日扣模式下常规走钱包自动扣，账单页仅人工留痕）。
 *       本服务的租金收款仍由人工标记，不自动扣款（不碰资金动作）。</li>
 *   <li><b>欠租锁柜复用 DeviceSalesLockService</b>：逾期 UNPAID 账单 → 锁机；结清 → 解锁。
 *       解锁只针对「因欠租而锁」的柜机（salesLockReason 以 RENTAL_LOCK_PREFIX 开头），
 *       不碰其它原因的锁（维修/风控等各有自己的解锁路径）。</li>
 *   <li><b>押金返还是负债清偿不是收入</b>：主路径由退租结算动作驱动（友宝也是期满返还）。
 *       「按月自动返还 + 期满奖励」在 V360 采纳为<b>登记可配</b>参数（CB-034 口径往返见该条 ⚠️ 补记），
 *       但 V376（2026-10-16 DC-29）把 {@code deposit-monthly-refund} 种子行默认改 FALSE
 *       ⇒ <b>现行默认口径仍是人工退押</b>，自动返还需运营台显式打开该任务；奖励额不入账务、登记可填。</li>
 * </ol>
 */
@Service
public class DeviceRentalService {

    private static final Logger log = LoggerFactory.getLogger(DeviceRentalService.class);

    /** 欠租锁机原因前缀（解锁判定依据，改前先看 runDailyCheck 的解锁分支）。 */
    public static final String RENTAL_LOCK_PREFIX = "欠租锁柜";

    static final String CFG_OVERDUE_LOCK_DAYS = "device.rental.overdue_lock_days";

    private final DeviceRentalDepositMapper depositMapper;
    private final DeviceRentalDepositEventMapper depositEventMapper;
    private final DeviceRentalBillMapper billMapper;
    private final DeviceInfoMapper deviceMapper;
    private final PermissionService permissionService;
    private final AdminAuditService auditService;
    private final SystemConfigService systemConfigService;
    private final DeviceSalesLockService salesLockService;
    private final FeeBillMonthResolver monthResolver;
    private final DistributedLockService distributedLockService;
    private final MerchantWalletService merchantWalletService;
    private final ScheduledTaskService taskService;
    private final Clock clock;
    /**
     * R23X-06 / MA-285：押金登记/扣款/结算都是「按柜」的资金动作。当前只有 admin 持
     * {@code ops:rental:manage} 故不可利用，但功能码一旦下放给运营就是跨商户动押金——
     * 按「功能码 + 数据范围」双闸补齐，成本为零。
     */
    private final MerchantScopeService merchantScopeService;

    /**
     * 自代理（外部82条 4-2）：单柜出账走 REQUIRES_NEW 独立事务，整批一柜冲突只回滚
     * 该柜、不连带整批。字段注入避免改构造器签名（测试直构时为 null，回退 this 直调）。
     */
    @Autowired(required = false)
    @Lazy
    private DeviceRentalService self;

    public DeviceRentalService(DeviceRentalDepositMapper depositMapper,
                               DeviceRentalDepositEventMapper depositEventMapper,
                               DeviceRentalBillMapper billMapper,
                               DeviceInfoMapper deviceMapper,
                               PermissionService permissionService,
                               AdminAuditService auditService,
                               SystemConfigService systemConfigService,
                               DeviceSalesLockService salesLockService,
                               FeeBillMonthResolver monthResolver,
                               DistributedLockService distributedLockService,
                               ScheduledTaskService taskService,
                               MerchantScopeService merchantScopeService) {
        this(depositMapper, depositEventMapper, billMapper, deviceMapper, permissionService,
                auditService, systemConfigService, salesLockService, monthResolver, distributedLockService,
                null, taskService, Clock.systemDefaultZone(), merchantScopeService);
    }

    @Autowired // 双构造器（10 参便捷版供测试）必须显式指定 Spring 注入点，否则启动报 Clock bean 缺失
    public DeviceRentalService(DeviceRentalDepositMapper depositMapper,
                               DeviceRentalDepositEventMapper depositEventMapper,
                               DeviceRentalBillMapper billMapper,
                               DeviceInfoMapper deviceMapper,
                               PermissionService permissionService,
                               AdminAuditService auditService,
                               SystemConfigService systemConfigService,
                               DeviceSalesLockService salesLockService,
                               FeeBillMonthResolver monthResolver,
                               DistributedLockService distributedLockService,
                               MerchantWalletService merchantWalletService,
                               ScheduledTaskService taskService,
                               Clock clock,
                               MerchantScopeService merchantScopeService) {
        this.depositMapper = depositMapper;
        this.depositEventMapper = depositEventMapper;
        this.billMapper = billMapper;
        this.deviceMapper = deviceMapper;
        this.permissionService = permissionService;
        this.auditService = auditService;
        this.systemConfigService = systemConfigService;
        this.salesLockService = salesLockService;
        this.monthResolver = monthResolver;
        this.distributedLockService = distributedLockService;
        this.merchantWalletService = merchantWalletService;
        this.taskService = taskService;
        this.clock = clock;
        this.merchantScopeService = merchantScopeService;
    }

    // ── 押金台账 ──────────────────────────────────────────────────────────

    /**
     * 押金登记（2026-10-14 对齐老系统）：charge_mode=ONLINE 时**从商户余额真扣押金**
     * （老系统 OptUserAccount.amountCashAvailable 直减可负——押金是负债，余额不足也收取成功、
     * 欠款挂余额）；金额/月退额/起始月/期满奖励全部登记时按柜填写（不写死）。
     * 存量 OFFLINE 行（线下收缴收据化）不参与线上自动退还，避免双退。
     */
    @Transactional
    public DeviceRentalDeposit registerDeposit(Long operatorId, String deviceId, long amountCents, String remark) {
        return registerDeposit(operatorId, deviceId, amountCents, remark,
                null, null, null);
    }

    @Transactional
    public DeviceRentalDeposit registerDeposit(Long operatorId, String deviceId, long amountCents, String remark,
                                               Long monthlyRefundCents, Integer refundStartMonth,
                                               Long expireRewardCents) {
        return registerDeposit(operatorId, deviceId, amountCents, remark,
                monthlyRefundCents, refundStartMonth, expireRewardCents, null, null, null);
    }

    /**
     * 撤机清算三件套默认值。安装费默认 <b>0=不收</b>（用户 2026-10-17 拍板「这个费用默认为 0，
     * 做成按柜子配置」；V383 同步列默认）——老系统是全局硬编码 100 元、不分柜不分商户，
     * 行业撤机用「违约金/损失抵偿」名目（CB-044），故开箱不扣、要收就登记时逐柜填。
     */
    static final long DEFAULT_INSTALL_FEE_DEDUCT_CENTS = 0L;
    static final int DEFAULT_CONTRACT_YEARS = 5;

    @Transactional
    public DeviceRentalDeposit registerDeposit(Long operatorId, String deviceId, long amountCents, String remark,
                                               Long monthlyRefundCents, Integer refundStartMonth,
                                               Long expireRewardCents,
                                               Long installFeeDeductCents, Boolean installFeeClawbackEnabled,
                                               Integer contractYears) {
        // CONCURRENCY: 一台柜只允许一条押金行——DB 唯一约束 uk_rental_deposit_device 兜住并发
        // 重复登记（后到者 23505 → 全局异常处理器落 409/500）；余额扣减走幂等
        // debitIfAbsentAllowNegative（refType+refId 唯一），重投不会二次扣款。
        permissionService.requirePermission(operatorId, "ops:rental:manage");
        merchantScopeService.requireDeviceAccess(operatorId, deviceId);
        DeviceInfo device = requireRentalDevice(deviceId);
        if (amountCents <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "押金金额必须大于 0");
        }
        // 批次2：已作废押金不占登记名额（V643 唯一索引改部分索引 WHERE status<>'VOIDED'）
        if (depositMapper.findByDevice(deviceId)
                .filter(d -> !DeviceRentalDeposit.STATUS_VOIDED.equals(d.getStatus()))
                .isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该柜机已登记押金，请先用扣款/结算处置原押金");
        }
        DeviceRentalDeposit deposit = new DeviceRentalDeposit();
        deposit.setDeviceId(deviceId);
        deposit.setMerchantId(device.getMerchantId());
        deposit.setAmountCents(amountCents);
        deposit.setBalanceCents(amountCents);
        deposit.setChargeMode("ONLINE");
        // 负数参数一律 400，不再静默钳 0/忽略（填错与没填不可区分，押金已真扣后才发现）
        if (monthlyRefundCents != null && monthlyRefundCents < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "monthlyRefundCents 不能为负");
        }
        if (refundStartMonth != null && refundStartMonth < 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "refundStartMonth 必须 ≥ 1");
        }
        if (expireRewardCents != null && expireRewardCents < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "expireRewardCents 不能为负");
        }
        if (installFeeDeductCents != null && installFeeDeductCents < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "installFeeDeductCents 不能为负");
        }
        if (monthlyRefundCents != null && monthlyRefundCents > 0) {
            deposit.setMonthlyRefundCents(monthlyRefundCents);
            deposit.setRefundStartMonth(refundStartMonth == null ? 3 : refundStartMonth);
        }
        deposit.setExpireRewardCents(expireRewardCents == null ? 0L : expireRewardCents);
        // CB-044 拍板：撤机清算三件套登记可配（空值=老系统口径默认）
        deposit.setInstallFeeDeductCents(installFeeDeductCents == null
                ? DEFAULT_INSTALL_FEE_DEDUCT_CENTS : installFeeDeductCents);
        // DC-29（2026-10-16 拍板「靠运营台手动开」）：倒扣商户余额属资损面 ⇒ 空值不再等于老系统的「开」，
        // 必须显式传 true 才启用（与 V376 的列默认 FALSE 同向；运营台登记表单暂未暴露该参数）。
        deposit.setInstallFeeClawbackEnabled(Boolean.TRUE.equals(installFeeClawbackEnabled));
        if (contractYears != null && (contractYears < 1 || contractYears > 100)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "合同年数必须在 1..100 之间");
        }
        deposit.setContractYears(contractYears == null ? DEFAULT_CONTRACT_YEARS : contractYears);
        deposit.setRemark(trim(remark));
        depositMapper.insert(deposit);
        // 线上收取：从商户余额真扣（幂等 refType+refId；可负=欠款挂余额，老系统同款）。
        // WA-060（2026-11-29）：冻结闸已从 debitIfAbsentAllowNegative 挪出——商户有在途提现
        // 冻结时押金收取不再被 412 挡死，恢复「可负=欠款挂余额」原语义。
        merchantWalletService.debitIfAbsentAllowNegative(deposit.getMerchantId(), amountCents,
                "DEPOSIT_CHARGE", "RENTAL_DEPOSIT", String.valueOf(deposit.getDepositId()),
                "押金收取（柜机 " + deviceId + "）");
        insertEvent(deposit.getDepositId(), DeviceRentalDeposit.EVENT_CHARGE, amountCents,
                "押金收取（从商户余额扣，线上）", operatorId);
        auditService.appendLog(operatorId, "DEVICE_RENTAL_DEPOSIT_REGISTER", "DEVICE", deviceId,
                "amount=" + amountCents + " monthlyRefund=" + deposit.getMonthlyRefundCents()
                        + " startMonth=" + deposit.getRefundStartMonth()
                        + " reward=" + deposit.getExpireRewardCents());
        return deposit;
    }

    /** 押金扣款抵扣（欠租/验机损坏等，必须填依据；Σ扣款 ≤ 本金由余额非负约束保证）。 */
    @Transactional
    public DeviceRentalDeposit deduct(Long operatorId, Long depositId, long amountCents, String reason) {
        permissionService.requirePermission(operatorId, "ops:rental:manage");
        DeviceRentalDeposit deposit = requireDeposit(depositId);
        merchantScopeService.requireDeviceAccess(operatorId, deposit.getDeviceId());
        if (!DeviceRentalDeposit.STATUS_HELD.equals(deposit.getStatus())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "押金已结算，不能再扣款");
        }
        if (amountCents <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "扣款金额必须大于 0");
        }
        if (reason == null || reason.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "扣款必须填写依据（欠租账单/验机损坏等）");
        }
        if (depositMapper.adjustBalance(depositId, -amountCents) == 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "扣款超过剩余可退押金（余额 " + deposit.getBalanceCents() + " 分）");
        }
        insertEvent(depositId, DeviceRentalDeposit.EVENT_DEDUCT, -amountCents, reason, operatorId);
        auditService.appendLog(operatorId, "DEVICE_RENTAL_DEPOSIT_DEDUCT", "DEVICE", deposit.getDeviceId(),
                "amount=" + amountCents + " reason=" + reason.trim());
        return depositMapper.selectById(depositId);
    }

    /**
     * 结算返还（撤机清算，CB-044 拍板 2026-10-15 选项 1：复刻老三件套，费用参数登记可配不写死）：
     * <ul>
     *   <li><b>未满合同年数撤机</b>：退剩余押金 − 撤机安装费（installFeeDeductCents，默认 100 元，
     *       从押金内扣，最多扣到 0）；押金已按月退完且 installFeeClawbackEnabled（<b>默认关</b>，
     *       DC-29 拍板；登记时显式传 true 才启用）⇒
     *       向商户余额<b>倒扣</b>安装费（AllowNegative，可挂负，对齐老系统追回）。</li>
     *   <li><b>满 contractYears（默认 5）年撤机</b>：免扣安装费，发期满奖励 expireRewardCents
     *       （refId 与月度退还链同款 {@code depositId|REWARD}——幂等，月度链已发过则不双发）。</li>
     * </ul>
     * OFFLINE（线下收缴存量行）不向商户余额进钱/倒扣，只做台账事件留痕（同 V360 防双退纪律）。
     */
    @Transactional
    public DeviceRentalDeposit settle(Long operatorId, Long depositId, String remark) {
        // CONCURRENCY: adjustBalance 条件 UPDATE（返回 0 即 CAS 失败抛 409）+ creditIfAbsent 幂等键
        permissionService.requirePermission(operatorId, "ops:rental:manage");
        DeviceRentalDeposit deposit = requireDeposit(depositId);
        merchantScopeService.requireDeviceAccess(operatorId, deposit.getDeviceId());
        if (DeviceRentalDeposit.STATUS_SETTLED.equals(deposit.getStatus())) {
            return deposit;
        }
        // VOIDED/未知状态不得结算：作废押金余额为 0，原实现仍会走期满奖励入账/安装费倒扣并改写成 SETTLED
        if (!DeviceRentalDeposit.STATUS_HELD.equals(deposit.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "押金当前状态不可结算（" + deposit.getStatus() + "）");
        }
        long installFee = deposit.getInstallFeeDeductCents() == null
                ? DEFAULT_INSTALL_FEE_DEDUCT_CENTS : deposit.getInstallFeeDeductCents();
        boolean clawback = Boolean.TRUE.equals(deposit.getInstallFeeClawbackEnabled());
        int contractYears = deposit.getContractYears() == null ? 5 : deposit.getContractYears();
        boolean contractExpired = contractExpired(deposit, contractYears);

        long refund = deposit.getBalanceCents();
        // 本次已从押金内实际扣下的安装费（仅 ONLINE 扣减成立；OFFLINE 只记台账事件、
        // 押金全额事件返还，不算已扣）。下方 clawback 只能追差额，防重复收安装费。
        long installFeeDeductedCents = 0L;
        if (refund > 0) {
            // F4/BR18（2026-11-18 拍板）：满期即免安装费——无论押金是否已按月退完。
            // 旧口径只在「已退完」分支豁免，租满 5 年但余额未退完仍扣，与「满期免安装费」不一致。
            long fee = contractExpired ? 0L : Math.min(Math.max(0L, installFee), refund);
            long net = refund - fee;
            if (depositMapper.adjustBalance(depositId, -refund) == 0) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "押金余额推进失败，请重试");
            }
            if ("ONLINE".equals(deposit.getChargeMode())) {
                if (net > 0) {
                    // 线上押金：扣完安装费的剩余额退入商户余额（幂等），对齐老系统一次性结清分支
                    merchantWalletService.creditIfAbsent(deposit.getMerchantId(), net,
                            "DEPOSIT_RETURN", "RENTAL_DEPOSIT_SETTLE", String.valueOf(depositId),
                            fee > 0 ? "退租结算返还（已扣撤机安装费 " + fee + " 分，柜机 "
                                    + deposit.getDeviceId() + "）"
                                    : "退租结算返还（柜机 " + deposit.getDeviceId() + "）");
                    insertEvent(depositId, DeviceRentalDeposit.EVENT_RETURN, -net,
                            remark == null || remark.isBlank() ? "退租结算返还" : remark.trim(), operatorId);
                }
                if (fee > 0) {
                    installFeeDeductedCents = fee;
                    // 安装费=平台收入：从押金扣下不入商户余额（对齐老系统 INSTALL_FEE_DEDUCT）
                    insertEvent(depositId, DeviceRentalDeposit.EVENT_DEDUCT, -fee,
                            "撤机安装费扣减（未满 " + contractYears + " 年）", operatorId);
                }
            } else {
                insertEvent(depositId, DeviceRentalDeposit.EVENT_RETURN, -refund,
                        remark == null || remark.isBlank() ? "退租结算返还（线下）" : remark.trim(),
                        operatorId);
            }
        }
        // R21-4（P1）：原「退余额」与「发奖励」是互斥 if/else if——余额未退完（refund>0）且已满期时
        // 只走退余额分支、跳过期满奖励并置 SETTLED，违反方法契约「满 contractYears 撤机：免扣安装费
        // + 发期满奖励」。退余额与发奖励是正交动作，拆成两个独立 if：余额照退、奖励照发，互不排斥。
        if (contractExpired) {
            // 满 contractYears 撤机：发期满奖励（refId 与月度退还链一致 ⇒ 幂等不双发）。
            long reward = deposit.getExpireRewardCents() == null ? 0L : deposit.getExpireRewardCents();
            if (reward > 0 && "ONLINE".equals(deposit.getChargeMode())) {
                boolean credited = merchantWalletService.creditIfAbsent(deposit.getMerchantId(), reward,
                        "DEPOSIT_EXPIRE_REWARD", "RENTAL_DEPOSIT_REFUND",
                        depositId + "|REWARD",
                        "押金撤机期满奖励（柜机 " + deposit.getDeviceId() + "）");
                if (credited) {
                    insertEvent(depositId, DeviceRentalDeposit.EVENT_RETURN, reward,
                            "撤机期满奖励（满 " + contractYears + " 年）", operatorId);
                }
            }
        } else if (clawback && installFee > installFeeDeductedCents
                && "ONLINE".equals(deposit.getChargeMode())) {
            // 未满年数且押金内未扣满安装费（押金已退完 refund=0，或剩余押金不足以扣满）：
            // 只向商户余额倒扣差额（可挂负，对齐老系统追回；refId 幂等）。此前 refund>0
            // 已从押金扣 fee 后仍倒扣全额 installFee，安装费收两遍。
            // WA-060：共享原语冻结闸已挪出——安装费追回在提现冻结窗口内同样可挂负生效。
            long clawbackCents = installFee - installFeeDeductedCents;
            boolean deducted = merchantWalletService.debitIfAbsentAllowNegative(deposit.getMerchantId(),
                    clawbackCents, "DEPOSIT_INSTALL_FEE_CLAWBACK", "RENTAL_DEPOSIT_SETTLE",
                    depositId + "|CLAWBACK",
                    "撤机安装费追回（未满 " + contractYears + " 年，柜机 " + deposit.getDeviceId() + "）");
            if (deducted) {
                insertEvent(depositId, DeviceRentalDeposit.EVENT_DEDUCT, -clawbackCents,
                        "撤机安装费追回差额（押金内已扣 " + installFeeDeductedCents
                                + " 分，未满 " + contractYears + " 年）", operatorId);
            }
        }
        deposit = depositMapper.selectById(depositId);
        deposit.setStatus(DeviceRentalDeposit.STATUS_SETTLED);
        deposit.setSettledAt(Instant.now(clock));
        deposit.setUpdatedAt(Instant.now(clock));
        depositMapper.updateById(deposit);
        auditService.appendLog(operatorId, "DEVICE_RENTAL_DEPOSIT_SETTLE", "DEVICE", deposit.getDeviceId(),
                "refund=" + refund + " installFee=" + installFee + " expired=" + contractExpired);
        return deposit;
    }

    /**
     * 批次2 押金作废：仅 HELD 且余额=本金（未扣款、未月退）可作废，理由必填。
     * ONLINE 全额退回商户余额（幂等键 RENTAL_DEPOSIT_VOID 与收取/结算区分）；
     * 已扣/已退的押金走结算不走作废。作废后可重新登记（部分唯一索引放行）。
     */
    @Transactional
    public DeviceRentalDeposit voidDeposit(Long operatorId, Long depositId, String reason) {
        permissionService.requirePermission(operatorId, "ops:rental:manage");
        if (reason == null || reason.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "作废理由不能为空");
        }
        DeviceRentalDeposit deposit = requireDeposit(depositId);
        merchantScopeService.requireDeviceAccess(operatorId, deposit.getDeviceId());
        if (DeviceRentalDeposit.STATUS_VOIDED.equals(deposit.getStatus())) {
            return deposit;
        }
        if (!DeviceRentalDeposit.STATUS_HELD.equals(deposit.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "押金已结算，不可作废（当前 " + deposit.getStatus() + "）");
        }
        long amount = deposit.getAmountCents() == null ? 0L : deposit.getAmountCents();
        long balance = deposit.getBalanceCents() == null ? 0L : deposit.getBalanceCents();
        if (balance != amount) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "押金已有扣款/退还（余额 " + balance + " / 本金 " + amount + " 分），不可作废，请走结算");
        }
        if (amount > 0 && depositMapper.adjustBalance(depositId, -amount) == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "押金余额推进失败，请重试");
        }
        if (amount > 0 && "ONLINE".equals(deposit.getChargeMode())) {
            merchantWalletService.creditIfAbsent(deposit.getMerchantId(), amount,
                    "DEPOSIT_VOID_RETURN", "RENTAL_DEPOSIT_VOID", String.valueOf(depositId),
                    "押金作废全额退回（柜机 " + deposit.getDeviceId() + "）");
        }
        if (amount > 0) {
            insertEvent(depositId, DeviceRentalDeposit.EVENT_RETURN, -amount,
                    "押金作废退回：" + reason.trim(), operatorId);
        }
        deposit = depositMapper.selectById(depositId);
        deposit.setStatus(DeviceRentalDeposit.STATUS_VOIDED);
        deposit.setSettledAt(Instant.now(clock));
        deposit.setUpdatedAt(Instant.now(clock));
        depositMapper.updateById(deposit);
        auditService.appendLog(operatorId, "DEVICE_RENTAL_DEPOSIT_VOID", "DEVICE",
                deposit.getDeviceId(), "amount=" + amount + " reason=" + reason.trim());
        return deposit;
    }

    /** 登记是否满 contractYears（老系统 gmtCreated+5 年口径）；createdAt 缺失按未满期保守处理。 */
    private boolean contractExpired(DeviceRentalDeposit deposit, int contractYears) {
        if (deposit.getCreatedAt() == null || contractYears <= 0) {
            return false;
        }
        java.time.LocalDate created =
                java.time.LocalDate.ofInstant(deposit.getCreatedAt(), com.aicabinet.trade.support.ScheduleZones.ZONE);
        // R21-4（时区口径）：created 已按 ScheduleZones.ZONE 归一，now 也必须同 zone，
        // 否则 JVM 默认时区非 Asia/Shanghai（如 UTC 容器）时，每月 1 日 01:30 会把当天算成上月。
        return !created.plusYears(contractYears).isAfter(
                java.time.LocalDate.now(clock.withZone(com.aicabinet.trade.support.ScheduleZones.ZONE)));
    }

    // ── 押金按月退还（对齐老系统 MachineGuaranteeCashTask，2026-10-14 拍板） ──

    /** 事件类型：线上收取（对齐老系统 GUARANTEE_CASH_SAVE）。 */
    public static final String DEPOSIT_REFUND_TASK_KEY = "deposit-monthly-refund";

    /**
     * 每月退还（由 DepositMonthlyRefundJob 每月 1 日驱动）：遍历未结清押金
     * （charge_mode=ONLINE 且月退额>0），自登记月起第 refundStartMonth 个月开始每月退
     * monthlyRefundCents 入商户余额（幂等 refId=押金+月序）；第 threshold 月（=总额/月退额
     * +起始月-1，老系统同款公式）退完置结清，同 run 按 expireRewardCents 发期满奖励。
     * @return 已处理退还笔数
     */
    @Transactional
    public int runMonthlyRefunds() {
        // CONCURRENCY: creditIfAbsent 幂等键（refId 去重）+ adjustBalance 条件 UPDATE（余额回补 CAS）
        java.time.LocalDate today = java.time.LocalDate.now(clock.withZone(com.aicabinet.trade.support.ScheduleZones.ZONE));
        int monthIndex = today.getYear() * 12 + today.getMonthValue();
        List<DeviceRentalDeposit> held = depositMapper.selectList(
                com.baomidou.mybatisplus.core.toolkit.Wrappers.<DeviceRentalDeposit>lambdaQuery()
                        .eq(DeviceRentalDeposit::getStatus, DeviceRentalDeposit.STATUS_HELD)
                        .eq(DeviceRentalDeposit::getChargeMode, "ONLINE")
                        .isNotNull(DeviceRentalDeposit::getMonthlyRefundCents)
                        .gt(DeviceRentalDeposit::getMonthlyRefundCents, 0L));
        int processed = 0;
        for (DeviceRentalDeposit deposit : held) {
            java.time.LocalDate start = deposit.getCreatedAt() == null
                    ? null : java.time.LocalDate.ofInstant(deposit.getCreatedAt(), com.aicabinet.trade.support.ScheduleZones.ZONE)
                    .withDayOfMonth(1);
            if (start == null) {
                continue;
            }
            int monthFromStart = (today.getYear() * 12 + today.getMonthValue())
                    - (start.getYear() * 12 + start.getMonthValue()) + 1;
            int startMonth = deposit.getRefundStartMonth() == null ? 3 : deposit.getRefundStartMonth();
            long unit = deposit.getMonthlyRefundCents();
            long threshold = (deposit.getAmountCents() + unit - 1) / unit + startMonth - 1;
            if (monthFromStart < startMonth) {
                continue;
            }
            // 错过阈值月（任务停摆/当月失败）不得永久跳过：阈值月及以后一律按
            // 末月口径补退全部剩余余额并结清+发奖，幂等键仍按月序去重。
            boolean finalMonth = monthFromStart >= threshold;
            // 🔴 末月退余额（amount − 已退累计）而非固定 unit，防 ceil 超退（审计 🔴3）：
            // 月退额不能整除总额时，最后一个月退剩余部分，正好归零 → 结清+期满奖励可达。
            long unitThisMonth = finalMonth
                    ? deposit.getBalanceCents() : Math.min(unit, deposit.getBalanceCents());
            if (unitThisMonth <= 0 && !finalMonth) {
                continue;
            }
            if (unitThisMonth > 0) {
                // 🔴 顺序修正（审计 🔴3）：先扣押金台账余额（守卫失败=本事务回滚，不会出现
                // 「钱包已入账、押金未减」的超额退还），再入商户钱包（幂等 refId=押金+月序）。
                if (depositMapper.adjustBalance(deposit.getDepositId(), -unitThisMonth) == 0) {
                    continue;
                }
                String refId = deposit.getDepositId() + "|" + monthFromStart;
                boolean charged = merchantWalletService.creditIfAbsent(deposit.getMerchantId(), unitThisMonth,
                        "DEPOSIT_RETURN", "RENTAL_DEPOSIT_REFUND", refId,
                        "押金按月退还（第 " + monthFromStart + " 个月，柜机 " + deposit.getDeviceId() + "）");
                if (!charged) {
                    // 钱包流水已存在（重跑）：台账余额已扣 → 回补台账余额，保持两账一致
                    depositMapper.adjustBalance(deposit.getDepositId(), unitThisMonth);
                    continue;
                }
                insertEvent(deposit.getDepositId(), DeviceRentalDeposit.EVENT_RETURN, -unitThisMonth,
                        "按月退还（第 " + monthFromStart + "/" + threshold + " 个月）", null);
                processed++;
            } else {
                // 阈值月后余额已为 0 仍 HELD（错过结清月）：只补结清+期满奖励，不再退款。
                unitThisMonth = 0;
            }
            // F4/BR16：余额扣到 0 也必须落终态，否则押金永远 HELD、月退任务每月空转。
            // 期满（threshold）才发期满奖励；只是余额提前退完的，只结清不发奖。
            long remaining = deposit.getBalanceCents() - unitThisMonth;
            boolean expired = monthFromStart >= threshold;
            boolean fullyReturned = remaining <= 0;
            if (expired || fullyReturned) {
                DeviceRentalDeposit fresh = depositMapper.selectById(deposit.getDepositId());
                fresh.setStatus(DeviceRentalDeposit.STATUS_SETTLED);
                fresh.setSettledAt(Instant.now(clock));
                fresh.setUpdatedAt(Instant.now(clock));
                // 并发/重跑保护：只有仍是 HELD 才结清，避免覆盖更晚的状态。
                depositMapper.update(fresh, com.baomidou.mybatisplus.core.toolkit.Wrappers
                        .<DeviceRentalDeposit>lambdaUpdate()
                        .eq(DeviceRentalDeposit::getDepositId, fresh.getDepositId())
                        .eq(DeviceRentalDeposit::getStatus, DeviceRentalDeposit.STATUS_HELD));
                long reward = expired && deposit.getExpireRewardCents() != null
                        ? deposit.getExpireRewardCents() : 0L;
                if (reward > 0) {
                    // R21-4：creditIfAbsent 返回 false（重跑/并发已发过）时不能再 insertEvent，
                    // 否则重复台账事件。对齐 settle 分支的 if (credited) 判断。
                    boolean credited = merchantWalletService.creditIfAbsent(deposit.getMerchantId(), reward,
                            "DEPOSIT_EXPIRE_REWARD", "RENTAL_DEPOSIT_REFUND",
                            deposit.getDepositId() + "|REWARD",
                            "押金期满奖励（柜机 " + deposit.getDeviceId() + "）");
                    if (credited) {
                        insertEvent(deposit.getDepositId(), DeviceRentalDeposit.EVENT_RETURN, reward,
                                "期满奖励", null);
                    }
                }
            }
        }
        return processed;
    }

    /**
     * 押金事件（MA-316，2026-11-17）：先按押金行反查其柜机并过数据范围，再取事件。
     *
     * <p>修前形态：只按 {@code depositId} 直查 ⇒ 任何持 {@code ops:fund:list} 的账号都能靠自增 ID
     * 枚举读别家商户的押金金额与流水。判据与本类写侧（{@code deduct}/{@code settle}）同源：
     * {@link MerchantScopeService#requireDeviceAccess}。</p>
     */
    public List<DeviceRentalDepositEvent> listDepositEvents(Long operatorId, Long depositId) {
        DeviceRentalDeposit deposit = depositMapper.selectById(depositId);
        if (deposit == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "押金不存在");
        }
        merchantScopeService.requireDeviceAccess(operatorId, deposit.getDeviceId());
        return depositEventMapper.findByDepositOrderByCreatedDesc(depositId);
    }

    /**
     * 押金列表（MA-316）：范围判据与月租账单同源。
     *
     * <p>修前形态是 {@code selectList(null)}——全平台押金行返给任何持 {@code ops:fund:list} 的账号，
     * 而 V118 让 role 2（运营）持有 {@code ops:order:list}、V125 又把它传播成 {@code ops:fund:list}
     * ⇒ 域受限运营可读任意商户的押金金额。这里**不**保留无参重载：留着就等于给下一次「收了
     * operatorId 再丢掉」留门（R23X C43/C44 同族教训）。</p>
     */
    public List<DeviceRentalDeposit> listDeposits(Long operatorId) {
        return depositMapper.findScoped(merchantScopeService.pushdownDeviceIds(operatorId, null));
    }

    /** 商户自助押金视图（不下发运营备注/倒扣开关等内部字段）。 */
    public record MerchantDepositView(Long depositId, String deviceId, String merchantId,
                                      Long amountCents, Long balanceCents, String status,
                                      String chargeMode, Long monthlyRefundCents,
                                      Integer refundStartMonth, Long expireRewardCents,
                                      Integer contractYears, Instant settledAt, Instant createdAt) {}

    public record MerchantDepositEventView(Long eventId, String eventType, Long amountCents,
                                           String reason, Instant createdAt) {}

    /** 商户本人押金列表：范围恒为绑定商户集（allowedMerchantIds），空集 fail-closed 返回空。 */
    @Transactional(readOnly = true)
    public List<MerchantDepositView> myDeposits(Long userId) {
        java.util.Set<String> allowed = merchantScopeService.allowedMerchantIds(userId);
        if (allowed == null || allowed.isEmpty()) {
            return List.of();
        }
        return listDeposits(userId).stream()
                .filter(d -> d.getMerchantId() != null && allowed.contains(d.getMerchantId()))
                .map(d -> new MerchantDepositView(d.getDepositId(), d.getDeviceId(), d.getMerchantId(),
                        d.getAmountCents(), d.getBalanceCents(), d.getStatus(), d.getChargeMode(),
                        d.getMonthlyRefundCents(), d.getRefundStartMonth(), d.getExpireRewardCents(),
                        d.getContractYears(), d.getSettledAt(), d.getCreatedAt()))
                .toList();
    }

    /** 商户本人押金事件：先验押金归属绑定商户集，再取事件（不下发 operatorId）。 */
    @Transactional(readOnly = true)
    public List<MerchantDepositEventView> myDepositEvents(Long userId, Long depositId) {
        java.util.Set<String> allowed = merchantScopeService.allowedMerchantIds(userId);
        DeviceRentalDeposit deposit = depositId == null ? null : depositMapper.selectById(depositId);
        if (deposit == null || allowed == null || deposit.getMerchantId() == null
                || !allowed.contains(deposit.getMerchantId())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "押金不存在");
        }
        merchantScopeService.requireDeviceAccess(userId, deposit.getDeviceId());
        return depositEventMapper.findByDepositOrderByCreatedDesc(depositId).stream()
                .map(e -> new MerchantDepositEventView(e.getEventId(), e.getEventType(),
                        e.getAmountCents(), e.getReason(), e.getCreatedAt()))
                .toList();
    }

    // ── 月租账单 ──────────────────────────────────────────────────────────

    public PageResult<DeviceRentalBill> listBills(Long operatorId, String billMonth, String status,
                                                  String deviceId, int page, int size) {
        return listBills(operatorId, billMonth, status, deviceId, null, page, size);
    }

    /** 逾期判据单源：UNPAID 且账期 ≤（今日-宽限天数-1）所在月，锁柜与工作台计数/下钻共用。 */
    String overdueBeforeMonth() {
        LocalDate today = LocalDate.ofInstant(clock.instant(), ZoneId.of("Asia/Shanghai"));
        int graceDays = Math.max(0, systemConfigService.getInt(CFG_OVERDUE_LOCK_DAYS, 15));
        return YearMonth.from(today.minusDays(graceDays + 1L)).toString();
    }

    @Transactional(readOnly = true)
    public PageResult<DeviceRentalBill> listBills(Long operatorId, String billMonth, String status,
                                                  String deviceId, String keyword, int page, int size) {
        return listBills(operatorId, billMonth, status, deviceId, keyword, false, page, size);
    }

    @Transactional(readOnly = true)
    public PageResult<DeviceRentalBill> listBills(Long operatorId, String billMonth, String status,
                                                  String deviceId, String keyword, boolean overdue,
                                                  int page, int size) {
        permissionService.requirePermission(operatorId, "ops:fund:list");
        if (status != null && !status.isBlank()
                && !Set.of(CabinetConstants.FEE_BILL_STATUS_UNPAID,
                        CabinetConstants.FEE_BILL_STATUS_PAID,
                        CabinetConstants.FEE_BILL_STATUS_VOID).contains(status.trim())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "status 不在租赁账单状态词表内");
        }
        if (billMonth != null && !billMonth.isBlank()) {
            try {
                YearMonth.parse(billMonth.trim());
            } catch (RuntimeException e) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "billMonth 须为 YYYY-MM");
            }
        }
        int p = monthResolver.clampPage(page);
        int s = monthResolver.clampPageSize(size);
        // R23X C43 同族：月租账单此前只按 deviceId 过滤、operatorId 只用于鉴权 ⇒ 域受限账号翻全平台
        var result = billMapper.searchPage(blankToNull(billMonth), blankToNull(status),
                merchantScopeService.pushdownDeviceIds(operatorId, deviceId), keyword,
                overdue ? overdueBeforeMonth() : null, p, s); 
        return new PageResult<>(result.getRecords(), p, s, result.getTotal());
    }

    /**
     * 单柜出账（仅 RENTAL 且 rentCents>0；账期 ≥ 起租账期）。
     *
     * <p>外部82条 4-2：本方法不挂事务——分布式锁在事务外获取，落账经自代理
     * REQUIRES_NEW 独立事务（锁内提交），避免锁在事务内、整批共事务一柜冲突全回滚。</p>
     */
    public DeviceRentalBill generateBill(Long operatorId, String deviceId, String billMonth) {
        permissionService.requirePermission(operatorId, "ops:rental:manage");
        // N-05（2026-11-17）：出账是**写**，deviceId 来自 body ⇒ 拦截器看不见，
        // 此前只有功能权限、没有数据范围：域受限运营可给任意商户的柜机造出租金账单。
        merchantScopeService.requireDeviceAccess(operatorId, deviceId);
        String month = monthResolver.resolve(billMonth);
        return runWithLock(deviceId, month,
                () -> self != null
                        ? self.doGenerateOneInNewTx(operatorId, deviceId, month)
                        : doGenerateOneInNewTx(operatorId, deviceId, month));
    }

    /** 单柜出账独立事务入口（整批隔离：一柜失败只回滚该柜）。 */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public DeviceRentalBill doGenerateOneInNewTx(Long operatorId, String deviceId, String month) {
        return doGenerateOne(operatorId, deviceId, month);
    }

    /** 全量出账（手动）。不挂整批事务：逐柜 REQUIRES_NEW + 逐柜捕获，见 generateAllInternal。 */
    public List<DeviceRentalBill> generateAll(Long operatorId, String billMonth) {
        permissionService.requirePermission(operatorId, "ops:rental:manage");
        return generateAllInternal(operatorId, monthResolver.resolve(billMonth));
    }

    @Transactional
    public DeviceRentalBill markPaid(Long operatorId, Long billId) {
        permissionService.requirePermission(operatorId, "ops:rental:manage");
        DeviceRentalBill bill = requireBill(billId);
        // N-05：billId 是自增主键，可枚举；改账态前必须按账单行反查设备再过范围闸。
        merchantScopeService.requireDeviceAccess(operatorId, bill.getDeviceId());
        if (CabinetConstants.FEE_BILL_STATUS_VOID.equals(bill.getStatus())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "已作废账单不可标记已付");
        }
        if (CabinetConstants.FEE_BILL_STATUS_PAID.equals(bill.getStatus())) {
            return bill;
        }
        bill.setStatus(CabinetConstants.FEE_BILL_STATUS_PAID);
        bill.setPaidAt(Instant.now(clock));
        bill.setUpdatedAt(Instant.now(clock));
        // CAS：并发「标记已付 vs 作废」只许一方落账，updateById 会让后到者覆盖终态并双写审计
        if (billMapper.update(bill, com.baomidou.mybatisplus.core.toolkit.Wrappers
                .<DeviceRentalBill>lambdaUpdate()
                .eq(DeviceRentalBill::getBillId, billId)
                .eq(DeviceRentalBill::getStatus, CabinetConstants.FEE_BILL_STATUS_UNPAID)) == 0) {
            DeviceRentalBill current = requireBill(billId);
            if (CabinetConstants.FEE_BILL_STATUS_PAID.equals(current.getStatus())) {
                return current;
            }
            throw new ResponseStatusException(HttpStatus.CONFLICT, "账单状态已变更，请刷新后重试");
        }
        auditService.appendLog(operatorId, "DEVICE_RENTAL_BILL_PAID", "BILL", String.valueOf(billId),
                "month=" + bill.getBillMonth() + " amount=" + bill.getAmountCents());
        return bill;
    }

    @Transactional
    public DeviceRentalBill voidBill(Long operatorId, Long billId) {
        permissionService.requirePermission(operatorId, "ops:rental:manage");
        DeviceRentalBill bill = requireBill(billId);
        // N-05：同上——作废是资金账态变更，必须按账单行反查设备过范围闸。
        merchantScopeService.requireDeviceAccess(operatorId, bill.getDeviceId());
        if (CabinetConstants.FEE_BILL_STATUS_PAID.equals(bill.getStatus())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "已付账单不可作废");
        }
        if (CabinetConstants.FEE_BILL_STATUS_VOID.equals(bill.getStatus())) {
            return bill;
        }
        bill.setStatus(CabinetConstants.FEE_BILL_STATUS_VOID);
        bill.setUpdatedAt(Instant.now(clock));
        if (billMapper.update(bill, com.baomidou.mybatisplus.core.toolkit.Wrappers
                .<DeviceRentalBill>lambdaUpdate()
                .eq(DeviceRentalBill::getBillId, billId)
                .eq(DeviceRentalBill::getStatus, CabinetConstants.FEE_BILL_STATUS_UNPAID)) == 0) {
            DeviceRentalBill current = requireBill(billId);
            if (CabinetConstants.FEE_BILL_STATUS_VOID.equals(current.getStatus())) {
                return current;
            }
            throw new ResponseStatusException(HttpStatus.CONFLICT, "账单状态已变更，请刷新后重试");
        }
        auditService.appendLog(operatorId, "DEVICE_RENTAL_BILL_VOID", "BILL", String.valueOf(billId),
                "month=" + bill.getBillMonth());
        return bill;
    }

    private DeviceRentalBill doGenerateOne(Long operatorId, String deviceId, String month) {
        if (operatorId != null) {
            permissionService.requirePermission(operatorId, "ops:rental:manage");
        }
        DeviceInfo device = requireRentalDevice(deviceId);
        long rent = device.getRentCents() == null ? 0L : device.getRentCents();
        if (rent <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "该柜机未配置租赁月租（rentCents）或为 0，无法出账");
        }
        if (device.getRentStartYm() != null && month.compareTo(device.getRentStartYm()) < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "账期 " + month + " 早于起租账期 " + device.getRentStartYm());
        }
        // 外部82条 4-2：作废行占 (device_id, bill_month) 唯一键，此前一律 insert ⇒
        // 作废后重出账必撞唯一键、整批回滚。改为：非 VOID 已存在 409；仅 VOID 存在时
        // CAS 复活该行（金额按当前月租快照、清 paidAt/lockAt），不新增行。
        if (billMapper.countNonVoidByDeviceAndMonth(deviceId, month) > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该柜机 " + month + " 租金已出账");
        }
        List<DeviceRentalBill> existing = billMapper.findByDeviceAndMonth(deviceId, month);
        if (existing == null) {
            existing = List.of();
        }
        DeviceRentalBill voidBill = null;
        for (DeviceRentalBill row : existing) {
            if (!CabinetConstants.FEE_BILL_STATUS_VOID.equals(row.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "该柜机 " + month + " 租金已出账");
            }
            voidBill = row;
        }
        Instant now = Instant.now(clock);
        if (voidBill != null) {
            String remark = "作废后重出账：由设备租赁月租（分/月）快照生成；线下收款人工标记，不自动扣款";
            // CAS 只许 VOID→UNPAID；显式 set 清 paidAt/lockAt（updateById 跳 null 清不掉）。
            int updated = billMapper.update(null, com.baomidou.mybatisplus.core.toolkit.Wrappers
                    .<DeviceRentalBill>lambdaUpdate()
                    .eq(DeviceRentalBill::getBillId, voidBill.getBillId())
                    .eq(DeviceRentalBill::getStatus, CabinetConstants.FEE_BILL_STATUS_VOID)
                    .set(DeviceRentalBill::getStatus, CabinetConstants.FEE_BILL_STATUS_UNPAID)
                    .set(DeviceRentalBill::getDeviceName, device.getDeviceName())
                    .set(DeviceRentalBill::getMerchantId, device.getMerchantId())
                    .set(DeviceRentalBill::getAmountCents, rent)
                    .set(DeviceRentalBill::getRemark, remark)
                    .set(DeviceRentalBill::getPaidAt, null)
                    .set(DeviceRentalBill::getLockAt, null)
                    .set(DeviceRentalBill::getUpdatedAt, now));
            if (updated == 0) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "该柜机 " + month + " 租金账单状态已变更，请刷新后重试");
            }
            voidBill.setStatus(CabinetConstants.FEE_BILL_STATUS_UNPAID);
            voidBill.setDeviceName(device.getDeviceName());
            voidBill.setMerchantId(device.getMerchantId());
            voidBill.setAmountCents(rent);
            voidBill.setRemark(remark);
            voidBill.setPaidAt(null);
            voidBill.setLockAt(null);
            voidBill.setUpdatedAt(now);
            if (operatorId != null) {
                auditService.appendLog(operatorId, "DEVICE_RENTAL_BILL_GEN", "DEVICE", deviceId,
                        "month=" + month + " amount=" + rent + " reissuedAfterVoid=true billId="
                                + voidBill.getBillId());
            }
            return voidBill;
        }
        DeviceRentalBill bill = new DeviceRentalBill();
        bill.setDeviceId(deviceId);
        bill.setDeviceName(device.getDeviceName());
        bill.setMerchantId(device.getMerchantId());
        bill.setBillMonth(month);
        bill.setAmountCents(rent);
        bill.setRemark("由设备租赁月租（分/月）快照生成；线下收款人工标记，不自动扣款");
        bill.setCreatedAt(now);
        bill.setUpdatedAt(now);
        billMapper.insert(bill);
        if (operatorId != null) {
            auditService.appendLog(operatorId, "DEVICE_RENTAL_BILL_GEN", "DEVICE", deviceId,
                    "month=" + month + " amount=" + rent);
        }
        return bill;
    }

    private List<DeviceRentalBill> generateAllInternal(Long operatorId, String month) {
        List<DeviceRentalBill> created = new ArrayList<>();
        int failed = 0;
        List<String> failures = new ArrayList<>();
        // N-05（2026-11-17）：全量出账必须按数据范围收窄。原来直接遍历
        // deviceMapper.selectList(null)，域受限运营点一次「全量出账」就会给**全平台**柜机
        // 造出租金账单（跨商户写）。null = 不限（全局账号 / 内部任务），空集 = 一台都不出。
        Set<String> allowed = operatorId == null ? null : merchantScopeService.allowedDeviceIds(operatorId);
        for (DeviceInfo device : deviceMapper.selectList(null)) {
            if (allowed != null && !allowed.contains(device.getDeviceId())) {
                continue;
            }
            long rent = device.getRentCents() == null ? 0L : device.getRentCents();
            if (!"RENTAL".equals(device.getCoopMode()) || rent <= 0) {
                continue;
            }
            if (device.getRentStartYm() != null && month.compareTo(device.getRentStartYm()) < 0) {
                continue;
            }
            if (billMapper.countNonVoidByDeviceAndMonth(device.getDeviceId(), month) > 0) {
                continue;
            }
            // 外部82条 4-2：逐柜独立事务 + 逐柜捕获。此前整批共一事务，一柜唯一键冲突
            // （如 VOID 行占键）整批回滚、其余柜也出不了账；现失败只跳该柜并留痕，
            // 已成功柜的账单保留（幂等重跑只补失败柜）。
            try {
                created.add(runWithLock(device.getDeviceId(), month,
                        () -> self != null
                                ? self.doGenerateOneInNewTx(operatorId, device.getDeviceId(), month)
                                : doGenerateOneInNewTx(operatorId, device.getDeviceId(), month)));
            } catch (Exception e) {
                failed++;
                failures.add(device.getDeviceId() + ": " + e.getMessage());
                log.error("rental bill generation failed deviceId={} month={} operatorId={}",
                        device.getDeviceId(), month, operatorId, e);
            }
        }
        log.info("rental bills generated month={} count={} failed={} operatorId={}",
                month, created.size(), failed, operatorId);
        if (failed > 0) {
            // 不吞失败：已成功柜账单已独立提交（幂等重跑只补失败柜），但调用方
            // 必须看到部分失败，不能把「少出几柜」报成全量成功。
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                    "租赁批量出账部分失败（成功 " + created.size() + "，失败 " + failed
                            + "）：" + failures + "；已成功账单保留，修复后重跑只补失败柜");
        }
        return created;
    }

    // ── 每日任务：出账 + 欠租锁柜核对 ─────────────────────────────────────

    /**
     * 租赁日检（device-rental-daily，每日 08:20）：
     * ① 当前账期租金幂等出账；② 逾期 UNPAID 账单锁柜；③ 已结清且因欠租被锁的柜机解锁。
     *
     * @return 人读摘要（运营台任务历史可见）
     */
    // MA-260（2026-11-16 用户改判）：补 Spring 回退；XXL 开启时 tryBegin 让位，不双跑。
    @Scheduled(cron = "0 20 8 * * ?", zone = "${aicabinet.schedule.zone:Asia/Shanghai}")
    @Transactional
    public String runDailyCheck() {
        // AU-173（2026-10-18 批次 1）：39 任务唯二漏配执行守卫 ⇒ 无 job:* 分布式锁（多副本双跑）
        // 且 scheduled_task.enabled 停用开关被旁路（上线手册「资金任务保持关」关不住）。
        // 锁窗口=本事务期（unlock 由 finish 在提交前触发）：写侧出账/锁柜均幂等 + XXL cron 不重叠，
        // 残余窗口可接受；若后续拆事务须把守卫移到事务外。
        if (!taskService.tryBegin("device-rental-daily", 1800)) {
            return "skipped";
        }
        long start = System.nanoTime();
        try {
            String summary = doDailyCheck();
            taskService.finish("device-rental-daily", "SUCCESS", summary, start);
            return summary;
        } catch (Exception e) {
            taskService.finish("device-rental-daily", "FAILED", e.getMessage(), start);
            throw e;
        }
    }

    private String doDailyCheck() {
        ZoneId zone = ZoneId.of("Asia/Shanghai");
        LocalDate today = LocalDate.ofInstant(clock.instant(), zone);
        String currentMonth = YearMonth.from(today).toString();

        StringBuilder summary = new StringBuilder();

        // ① 出账（幂等；生成失败不阻断锁柜核对）
        // 2026-10-14：费用改日扣模式（DAILY_FEE 每日摊销扣余额）后，月度应收出账默认停用，
        // 否则同一租金既日扣又月出账会重复计费。开关 device.rental.monthly_bill.enabled 可回退。
        // getValue 桩/缺配置可能返回 null——常量在前防 NPE
        boolean monthlyBillEnabled = "true".equalsIgnoreCase(systemConfigService
                .getValue("device.rental.monthly_bill.enabled", "false"));
        int generated = 0;
        if (monthlyBillEnabled) {
            String genFailure = null;
            try {
                generated = generateAllInternal(null, currentMonth).size();
            } catch (Exception e) {
                genFailure = e.getMessage();
                log.error("rental bill generation failed on daily check", e);
            }
            summary.append("出账 ").append(generated).append(" 笔");
            if (genFailure != null) {
                summary.append("（部分失败：").append(genFailure).append("）");
            }
            summary.append("；");
        } else {
            summary.append("月度出账已停用（日扣模式）；");
        }

        // ②+③ 欠租锁柜 / 结清解锁
        String overdueBeforeMonth = overdueBeforeMonth(); 
        List<DeviceRentalBill> unpaid = billMapper.findUnpaidUpTo(overdueBeforeMonth);
        List<String> overdueDevices = unpaid.stream().map(DeviceRentalBill::getDeviceId).distinct().toList();

        // 欠租柜机批量点查（禁逐台 findById N+1）；锁柜判定仍逐台串行。
        java.util.Map<String, DeviceInfo> deviceById = overdueDevices.isEmpty()
                ? java.util.Map.of()
                : deviceMapper.selectBatchIds(overdueDevices).stream()
                        .collect(java.util.stream.Collectors.toMap(
                                DeviceInfo::getDeviceId, d -> d, (a, b) -> a));
        int locked = 0;
        for (String deviceId : overdueDevices) {
            DeviceRentalBill oldest = unpaid.stream()
                    .filter(b -> b.getDeviceId().equals(deviceId))
                    .findFirst().orElse(null);
            if (oldest == null) {
                continue;
            }
            DeviceInfo device = deviceById.get(deviceId);
            if (device == null || Boolean.TRUE.equals(device.getSalesLocked())) {
                // 已锁（不论原因）不再重复下发
                if (device != null) {
                    markBillLockAt(oldest);
                }
                continue;
            }
            try {
                salesLockService.applySalesLock(null, device, true,
                        RENTAL_LOCK_PREFIX + "：" + oldest.getBillMonth() + " 起租金未结清", true);
                markBillLockAt(oldest);
                auditService.appendLog(null, "DEVICE_RENTAL_OVERDUE_LOCK", "DEVICE", deviceId,
                        "oldestMonth=" + oldest.getBillMonth());
                locked++;
            } catch (Exception e) {
                log.error("rental overdue lock failed deviceId={}", deviceId, e);
            }
        }
        summary.append("欠租锁柜 ").append(locked).append(" 台；");

        int unlocked = 0;
        for (DeviceInfo device : deviceMapper.selectList(null)) {
            if (!Boolean.TRUE.equals(device.getSalesLocked())
                    || device.getSalesLockReason() == null
                    || !device.getSalesLockReason().startsWith(RENTAL_LOCK_PREFIX)) {
                continue;
            }
            if (overdueDevices.contains(device.getDeviceId())) {
                continue;
            }
            try {
                salesLockService.applySalesLock(null, device, false, "租金已结清，解除欠租锁柜", true);
                auditService.appendLog(null, "DEVICE_RENTAL_OVERDUE_UNLOCK", "DEVICE", device.getDeviceId(), null);
                unlocked++;
            } catch (Exception e) {
                log.error("rental overdue unlock failed deviceId={}", device.getDeviceId(), e);
            }
        }
        summary.append("结清解锁 ").append(unlocked).append(" 台");
        return summary.toString();
    }

    private void markBillLockAt(DeviceRentalBill bill) {
        if (bill.getLockAt() != null) {
            return;
        }
        // 只写 lock_at/updated_at 且限定仍 UNPAID：整行 updateById 会把并发已付账单写回 UNPAID
        Instant now = Instant.now(clock);
        billMapper.update(null, com.baomidou.mybatisplus.core.toolkit.Wrappers
                .<DeviceRentalBill>lambdaUpdate()
                .set(DeviceRentalBill::getLockAt, now)
                .set(DeviceRentalBill::getUpdatedAt, now)
                .eq(DeviceRentalBill::getBillId, bill.getBillId())
                .eq(DeviceRentalBill::getStatus, CabinetConstants.FEE_BILL_STATUS_UNPAID)
                .isNull(DeviceRentalBill::getLockAt));
    }

    // ── 公共 ──────────────────────────────────────────────────────────────

    private DeviceInfo requireRentalDevice(String deviceId) {
        DeviceInfo device = deviceMapper.findById(deviceId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "设备不存在"));
        if (!"RENTAL".equals(device.getCoopMode())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "该柜机合作模式非 RENTAL，不能登记租赁押金/出租赁账单");
        }
        return device;
    }

    private DeviceRentalDeposit requireDeposit(Long depositId) {
        DeviceRentalDeposit deposit = depositMapper.selectById(depositId);
        if (deposit == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "押金台账不存在");
        }
        return deposit;
    }

    private DeviceRentalBill requireBill(Long billId) {
        DeviceRentalBill bill = billMapper.selectById(billId);
        if (bill == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "租赁账单不存在");
        }
        return bill;
    }

    private void insertEvent(Long depositId, String type, long amountCents, String reason, Long operatorId) {
        DeviceRentalDepositEvent event = new DeviceRentalDepositEvent();
        event.setDepositId(depositId);
        event.setEventType(type);
        event.setAmountCents(amountCents);
        event.setReason(reason.trim());
        event.setOperatorId(operatorId);
        event.setCreatedAt(Instant.now(clock));
        depositEventMapper.insert(event);
    }

    private static String blankToNull(String v) {
        return v == null || v.isBlank() ? null : v.trim();
    }

    private static String trim(String s) {
        return s == null ? null : s.trim();
    }

    static String billLockKey(String deviceId, String billMonth) {
        return "device-rental-bill:" + deviceId + ":" + billMonth;
    }

    private <T> T runWithLock(String deviceId, String billMonth, java.util.function.Supplier<T> action) {
        String key = billLockKey(deviceId, billMonth);
        if (!distributedLockService.tryLock(key, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "租赁账单生成中，请稍后重试");
        }
        try {
            return action.get();
        } finally {
            distributedLockService.unlock(key);
        }
    }
}
