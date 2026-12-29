package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.MerchantWithdrawRequest;
import com.aicabinet.trade.domain.PlatformFundAccount;
import com.aicabinet.trade.domain.PlatformFundFlow;
import com.aicabinet.trade.mapper.MerchantWithdrawRequestMapper;
import com.aicabinet.trade.mapper.OrderRevenueSplitMapper;
import com.aicabinet.trade.mapper.PlatformFundAccountMapper;
import com.aicabinet.trade.mapper.PlatformFundFlowMapper;
import com.aicabinet.trade.util.YuanFen;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

/**
 * 平台资金池台账（CB-033）。
 *
 * <p><b>解决的问题</b>：商户提现的真实出款钱从平台侧渠道账户（微信运营账户/支付宝/对公）
 * 出，渠道「余额不足即付款失败」（微信官方口径）。旧系统靠 NOTENOUGH 短信人肉补救，
 * 本服务把「公司存钱」变成系统化台账：<b>登记余额 → 提现前校验 → 缺口告警 → 归集核对</b>。</p>
 *
 * <p><b>三条边界（读 CB-033 结论 1/2/3）</b>：</p>
 * <ol>
 *   <li><b>软启动</b>：渠道未登记台账账户 ⇒ 只告警不拦截（否则上线首日所有提现被拦死）。
 *       登记后校验即为硬门禁。</li>
 *   <li><b>拦截不置失败</b>：备付不足时打款<b>静默跳过</b>（单据保持 APPROVED，可充值后重试
 *       打款），绝不置 FAILED/解冻 —— 那会制造「申请成功却收不到钱」的商户体验，也正是
 *       旧系统「失败→释放→重提→再失败」循环的根源。跳过必须留审计+告警。</li>
 *   <li><b>PAYOUT 流水永不阻断打款主链</b>：登记失败只记日志+告警，打款结果照常落账
 *       （打款是既成事实，台账坏了不能反过来否认它）。</li>
 * </ol>
 *
 * <p>归集核对口径：本月 Σ平台分成（{@code order_revenue_split.platform_cents}，排除
 * VOIDED/REVERSED）vs 本月 Σ SWEEP 流水，差异超容差告警；本月尚无归集登记则只在
 * 日检消息里提醒（软启动，避免上线首日就红）。</p>
 */
@Service
public class PlatformFundService {

    private static final Logger log = LoggerFactory.getLogger(PlatformFundService.class);

    /** 告警类型（OpsAlertDispatcher 分发到飞书/钉钉/企微/webhook）。 */
    public static final String ALERT_SHORT = "PLATFORM_FUND_SHORT";
    public static final String ALERT_PLAN = "PLATFORM_FUND_PLAN";
    public static final String ALERT_RECON = "PLATFORM_FUND_RECON";

    static final String CFG_PLAN_BUFFER_YUAN = SystemConfigService.PLATFORM_FUND_PLAN_BUFFER_YUAN;
    static final String CFG_RECON_TOLERANCE_YUAN = SystemConfigService.PLATFORM_FUND_RECON_TOLERANCE_YUAN;

    public static final String FLOW_REF_MERCHANT_WITHDRAW = "MERCHANT_WITHDRAW";

    /**
     * 2026-12-09 复审 #15：线长提现打款的流水归类。
     *
     * <p>必须与商户侧分开——两侧 {@code requestId} 各自独立自增，混用会撞
     * {@code platform_fund_flow(ref_type, ref_id)} 唯一键，后到的那笔被当成重复而不入账。
     */
    public static final String FLOW_REF_LINE_WITHDRAW = "LINE_WITHDRAW";

    /**
     * 运营台手动资金动作（充值 / 归集 / 调账）的流水 refType。
     *
     * <p>2026-12-15 审查 P1-1：与 PAYOUT / WECHAT_FUND_BILL 一样需要 DB 级幂等，V578 给本
     * refType 建了 partial unique index（只对本 refType 生效，其余 flowType 不受影响）。
     */
    public static final String FLOW_REF_OPS_MANUAL = "OPS_MANUAL";

    /** 2026-12-12 P3：已 PAID 但平台资金池无对应 PAYOUT 流水的异常卡点类型。 */
    static final String EXCEPTION_PAYOUT_FLOW_MISSING = "PLATFORM_FUND_PAYOUT_MISSING";

    /** 漏记巡检回看窗口（只扫近期已打款单，避免全表扫；超窗的历史漏记需人工触发一次）。 */
    private static final Duration PAYOUT_FLOW_LOOKBACK = Duration.ofDays(30);

    private final PlatformFundAccountMapper accountMapper;
    private final PlatformFundFlowMapper flowMapper;
    private final MerchantWithdrawRequestMapper withdrawMapper;
    private final OrderRevenueSplitMapper splitMapper;
    private final SystemConfigService systemConfigService;
    private final OpsAlertDispatcher alertDispatcher;
    private final Clock clock;
    private final ScheduledTaskService taskService;
    private final PlatformFundFlowService flowService;
    private final PlatformFundService self;

    /**
     * 2026-12-09 复审 #15：线长提现的打款同样从渠道账户扣钱，在途口径不含线长侧就是少算。
     *
     * <p>用可选注入而非构造器参数：本类构造器被多处测试直接 {@code new}，加参数会波及全部测试桩；
     * 未注入时退回「只算商户侧」的旧口径（不误算，只是少算），与修复前行为一致。
     */
    private com.aicabinet.trade.mapper.LineWithdrawRequestMapper lineWithdrawMapper;

    @Autowired(required = false)
    public void setLineWithdrawMapper(com.aicabinet.trade.mapper.LineWithdrawRequestMapper lineWithdrawMapper) {
        this.lineWithdrawMapper = lineWithdrawMapper;
    }

    /**
     * 2026-12-12 P3：漏记巡检要报异常卡点。
     *
     * <p>用可选注入而非构造器参数：本类构造器被多处测试直接 {@code new}，加参数会波及全部测试桩；
     * 未注入时巡检整段跳过（只读，不改台账）。</p>
     */
    private OpsExceptionService opsExceptionService;

    @Autowired(required = false)
    public void setOpsExceptionService(OpsExceptionService opsExceptionService) {
        this.opsExceptionService = opsExceptionService;
    }

    /** 停用/启用审计；可选注入同上（测试直接 new 本类时为空，审计跳过不影响状态机）。 */
    private AdminAuditService auditService;

    @Autowired(required = false)
    public void setAuditService(AdminAuditService auditService) {
        this.auditService = auditService;
    }

    @Autowired
    public PlatformFundService(PlatformFundAccountMapper accountMapper,
                               PlatformFundFlowMapper flowMapper,
                               MerchantWithdrawRequestMapper withdrawMapper,
                               OrderRevenueSplitMapper splitMapper,
                               SystemConfigService systemConfigService,
                               OpsAlertDispatcher alertDispatcher,
                               ScheduledTaskService taskService,
                               PlatformFundFlowService flowService,
                               @Lazy PlatformFundService self) {
        this(accountMapper, flowMapper, withdrawMapper, splitMapper, systemConfigService,
                alertDispatcher, taskService, flowService, Clock.systemDefaultZone(), self);
    }

    public PlatformFundService(PlatformFundAccountMapper accountMapper,
                               PlatformFundFlowMapper flowMapper,
                               MerchantWithdrawRequestMapper withdrawMapper,
                               OrderRevenueSplitMapper splitMapper,
                               SystemConfigService systemConfigService,
                               OpsAlertDispatcher alertDispatcher,
                               ScheduledTaskService taskService,
                               PlatformFundFlowService flowService,
                               Clock clock,
                               PlatformFundService self) {
        this.accountMapper = accountMapper;
        this.flowMapper = flowMapper;
        this.withdrawMapper = withdrawMapper;
        this.splitMapper = splitMapper;
        this.systemConfigService = systemConfigService;
        this.alertDispatcher = alertDispatcher;
        this.taskService = taskService;
        this.flowService = flowService;
        this.clock = clock;
        this.self = self;
    }

    // ── 台账登记（运营台） ────────────────────────────────────────────────

    @Transactional
    public PlatformFundAccount createAccount(String channel, String accountName, long initialBalanceCents,
                                             Long operatorId, String remark) {
        String ch = normalizeChannel(channel);
        // 建账初始余额与充值同上限：此前只有 recharge/sweep/adjust 限幅，建账可写 9e18
        // 让备付门禁恒放行（与审计 §10#65 同族漏网入口）。校验前置到 insert 之前。
        if (initialBalanceCents < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "建账初始余额不能为负");
        }
        if (initialBalanceCents > 0) {
            com.aicabinet.trade.support.MoneyLimits.requirePositiveWithin(
                    "建账初始余额", initialBalanceCents,
                    com.aicabinet.trade.support.MoneyLimits.MAX_PLATFORM_FLOW_CENTS);
        }
        requireMaxLength(accountName, 128, "账户名");
        requireMaxLength(remark, 512, "备注");
        if (findAccount(ch).isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该渠道已登记平台资金账户，请直接在原账户上登记充值");
        }
        PlatformFundAccount account = new PlatformFundAccount();
        account.setChannel(ch);
        account.setAccountName(trim(accountName, "账户名"));
        account.setBalanceCents(0L);
        account.setRemark(trim(remark));
        account.setCreatedAt(Instant.now());
        account.setUpdatedAt(Instant.now());
        accountMapper.insert(account);
        if (initialBalanceCents > 0) {
            recordFlow(account, PlatformFundFlow.TYPE_RECHARGE, initialBalanceCents,
                    null, null, operatorId, "建账初始余额");
        }
        return account;
    }

    /**
     * 充值登记（财务往渠道账户打钱后登记，正数）。
     *
     * <p>MA-093：原来只有 manualFlow 的「≠0」兜着，负数会以 TYPE_RECHARGE 语义落账并扣余额——
     * 既绕过 {@link #adjust} 的「必须填原因」闸，又让台账按充值口径解释一笔出账。
     */
    @Transactional
    public PlatformFundAccount recharge(long accountId, long amountCents, Long operatorId, String remark,
                                        String requestNo) {
        if (amountCents <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "充值金额必须大于 0（负数请走人工调整并填原因）");
        }
        // 审计 §10#65：充值原只有「>0」判定、无上限，而 sweep/adjust 都有（R19-6）——同一条台账
        // 三个入口只有充值能写 9e18，备付门禁（gatePayout 读 balance）随即可被写成天文数字而恒放行。
        com.aicabinet.trade.support.MoneyLimits.requirePositiveWithin(
                "充值金额", amountCents, com.aicabinet.trade.support.MoneyLimits.MAX_PLATFORM_FLOW_CENTS);
        return manualFlow(accountId, PlatformFundFlow.TYPE_RECHARGE, amountCents, operatorId, remark, requestNo);
    }

    /** 归集登记（渠道账户 → 公司对公账户，出账填正数由本方法取负）。 */
    @Transactional
    public PlatformFundAccount sweep(long accountId, long amountCents, Long operatorId, String remark,
                                     String requestNo) {
        if (amountCents <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "归集金额必须大于 0");
        }
        // R19-6：归集原无上限，可与 adjust 一起把台账写成天文数字
        com.aicabinet.trade.support.MoneyLimits.requirePositiveWithin(
                "归集金额", amountCents, com.aicabinet.trade.support.MoneyLimits.MAX_PLATFORM_FLOW_CENTS);
        return manualFlow(accountId, PlatformFundFlow.TYPE_SWEEP, -amountCents, operatorId, remark, requestNo);
    }

    /** 人工调整（纠正渠道侧不可见动作：分账冻结/退款回退等造成的台账偏差，带符号）。 */
    @Transactional
    public PlatformFundAccount adjust(long accountId, long deltaCents, Long operatorId, String remark,
                                      String requestNo) {
        if (deltaCents == 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "调整金额不能为 0");
        }
        if (remark == null || remark.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "人工调整必须填写原因");
        }
        // R19-6：平台资金池调账原先 long 无界（可写 9e18）
        com.aicabinet.trade.support.MoneyLimits.requireWithin(
                "平台资金池调账", deltaCents, com.aicabinet.trade.support.MoneyLimits.MAX_PLATFORM_FLOW_CENTS);
        return manualFlow(accountId, PlatformFundFlow.TYPE_ADJUST, deltaCents, operatorId, remark, requestNo);
    }

    /**
     * 停用渠道资金账户：停用后该渠道提现备付门禁 fail-closed（gatePayout 拦打款），
     * 手动充值/归集/调账亦拦（先启用再登记）。余额非零 409——先归集/调平到 0
     * 再停用，防备付余额被停用藏起来。理由必填进审计；已停用幂等返回。
     * 一渠道一行且不可重建，故停用必须与 {@link #enableAccount} 成对。
     */
    @Transactional
    public PlatformFundAccount disableAccount(long accountId, Long operatorId, String reason) {
        String disableReason = reason == null ? "" : reason.trim();
        if (disableReason.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "停用理由不能为空");
        }
        PlatformFundAccount account = accountMapper.findByIdForUpdate(accountId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "平台资金账户不存在"));
        if ("INACTIVE".equals(account.getStatus())) {
            return account;
        }
        if (!"ACTIVE".equals(account.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "当前状态（" + account.getStatus() + "）的账户不能停用");
        }
        if (account.getBalanceCents() != 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "账户备付余额为 " + account.getBalanceCents() + " 分，非零不能停用；请先归集/调平到 0");
        }
        int updated = accountMapper.update(null,
                com.baomidou.mybatisplus.core.toolkit.Wrappers.<PlatformFundAccount>lambdaUpdate()
                        .set(PlatformFundAccount::getStatus, "INACTIVE")
                        .set(PlatformFundAccount::getUpdatedAt, Instant.now())
                        .eq(PlatformFundAccount::getAccountId, accountId)
                        .eq(PlatformFundAccount::getStatus, "ACTIVE")
                        .eq(PlatformFundAccount::getBalanceCents, 0L));
        if (updated != 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "账户状态/余额已变化，请刷新后重试");
        }
        account.setStatus("INACTIVE");
        if (auditService != null) {
            auditService.appendLog(operatorId, "PLATFORM_FUND_DISABLE", "PLATFORM_FUND_ACCOUNT",
                    String.valueOf(accountId),
                    "渠道=" + account.getChannel() + " reason=" + disableReason);
        }
        return account;
    }

    /** 启用已停用账户（恢复备付门禁与手动登记）；已启用幂等返回、不重复审计。 */
    @Transactional
    public PlatformFundAccount enableAccount(long accountId, Long operatorId) {
        PlatformFundAccount account = accountMapper.findByIdForUpdate(accountId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "平台资金账户不存在"));
        if ("ACTIVE".equals(account.getStatus())) {
            return account;
        }
        if (!"INACTIVE".equals(account.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "当前状态（" + account.getStatus() + "）的账户不能启用");
        }
        int updated = accountMapper.update(null,
                com.baomidou.mybatisplus.core.toolkit.Wrappers.<PlatformFundAccount>lambdaUpdate()
                        .set(PlatformFundAccount::getStatus, "ACTIVE")
                        .set(PlatformFundAccount::getUpdatedAt, Instant.now())
                        .eq(PlatformFundAccount::getAccountId, accountId)
                        .eq(PlatformFundAccount::getStatus, "INACTIVE"));
        if (updated != 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "账户状态已变化，请刷新后重试");
        }
        account.setStatus("ACTIVE");
        if (auditService != null) {
            auditService.appendLog(operatorId, "PLATFORM_FUND_ENABLE", "PLATFORM_FUND_ACCOUNT",
                    String.valueOf(accountId), "渠道=" + account.getChannel());
        }
        return account;
    }

    /**
     * 运营台手动资金动作（充值 / 归集 / 调账）统一入口。
     *
     * <p>2026-12-15 审查 P1-1：原先 refType/refId 恒传 null，{@code recordOnce} 的查重分支被整段
     * 跳过 ⇒ 网关 5xx / 浏览器超时后运营原样重试就是第二笔真实记账，且两笔在审计里都合法。
     * 现按 CB-089 落 (refType=OPS_MANUAL, refId=requestNo)：同键同额回放、异额 409；
     * DB 侧由 V578 的 partial unique index 兜并发。
     */
    private PlatformFundAccount manualFlow(long accountId, String flowType, long amountCents,
                                           Long operatorId, String remark, String requestNo) {
        requireMaxLength(remark, 512, "备注");
        PlatformFundAccount account = requireAccount(accountId);
        if (amountCents == 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "金额不能为 0");
        }
        String no = requireManualRequestNo(requestNo);
        // 回放判定先于记账：命中同键即不落第二笔流水。
        var replay = flowMapper.findByRefTypeAndRefId(FLOW_REF_OPS_MANUAL, no);
        if (replay.isPresent()) {
            return replayManual(accountId, flowType, amountCents, replay.get(), account,
                    operatorId, no);
        }
        if (!"ACTIVE".equals(account.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "账户已停用，不能登记充值/归集/调账；请先启用账户");
        }
        // 归集是出账（渠道账户 → 公司对公账户，sweep 取负）、负调整是差错扣减：
        // 两者都不得把备付台账写成负数——负余额会让 gatePayout 的校验基准失效。
        // 前端有同口径拦截，这里是后端兜底（直调 API 同样拦）。打款流出不走 manualFlow，不受影响。
        if (amountCents < 0 && account.getBalanceCents() + amountCents < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "登记后备付余额不能为负（当前 " + account.getBalanceCents()
                            + " 分，本次变动 " + amountCents + " 分）");
        }
        boolean recorded;
        try {
            recorded = recordFlow(account, flowType, amountCents, FLOW_REF_OPS_MANUAL, no, operatorId, remark);
        } catch (DuplicateKeyException e) {
            // 2026-12-16 审查 P2-2：不同账户并发用同一 requestNo 时锁的是不同账户行，
            // 两笔都能通过查重，后到者在 INSERT 撞 V578 partial unique index。
            // 此时 PG 事务已进入 aborted 态，不能在同一事务里再查库；直接抛具体 409，
            // 由外层事务回滚撤销本笔 adjustBalance。
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该 requestNo 正被另一笔资金登记占用（并发冲突），请更换 requestNo 后重试");
        }
        if (!recorded) {
            // 2026-12-16 审查 P2-1：同账户并发同键时，后到者在账户行锁释放后
            // 由 recordOnce 发现流水已存在并返回 false——不能静默 200 当作已记账，
            // 必须回读现存流水做 sameIntent 判定（同参回放 / 异参 409）。
            PlatformFundFlow existing = flowMapper.findByRefTypeAndRefId(FLOW_REF_OPS_MANUAL, no)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT,
                            "该 requestNo 幂等状态冲突，请更换 requestNo 后重试"));
            return replayManual(accountId, flowType, amountCents, existing, account,
                    operatorId, no);
        }
        PlatformFundAccount after = accountMapper.findById(accountId).orElse(account);
        // 资金审计：首次落账写 PLATFORM_FUND_*；幂等回放写 *_REPLAY（见 replayManual），
        // 事后能分清一笔记账与多次重试，不再像充值几次。
        if (auditService != null) {
            String action = manualFundAction(flowType);
            auditService.appendLog(operatorId, action, "PLATFORM_FUND_ACCOUNT",
                    String.valueOf(accountId),
                    "金额=" + amountCents + "分 余额=" + after.getBalanceCents()
                            + "分 requestNo=" + no);
        }
        return after;
    }

    /**
     * 2026-12-15 审查 P3：唯一键只有 (ref_type, ref_id)，不含账户/动作；
     * 同键换账户、换动作或改金额都不是重放，必须 409，不能静默当回放吞掉。
     */
    private PlatformFundAccount replayManual(long accountId, String flowType, long amountCents,
                                             PlatformFundFlow existing, PlatformFundAccount fallback,
                                             Long operatorId, String requestNo) {
        boolean sameIntent = Long.valueOf(accountId).equals(existing.getAccountId())
                && flowType.equals(existing.getFlowType())
                && existing.getAmountCents() == amountCents;
        if (!sameIntent) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该 requestNo 已用于另一笔资金登记（账户/动作/金额不一致），请重新发起并更换 requestNo");
        }
        // 5-6：回放不落第二笔流水，但写 *_REPLAY 审计留痕（谁何时重试了哪笔），
        // 与首次落账的 PLATFORM_FUND_* 区分，事后分得清一笔两笔。
        if (auditService != null) {
            auditService.appendLog(operatorId, manualFundAction(flowType) + "_REPLAY",
                    "PLATFORM_FUND_ACCOUNT", String.valueOf(accountId),
                    "金额=" + amountCents + "分 requestNo=" + requestNo + "（幂等回放，未重复记账）");
        }
        return accountMapper.findById(accountId).orElse(fallback);
    }

    private static String manualFundAction(String flowType) {
        return switch (flowType) {
            case PlatformFundFlow.TYPE_RECHARGE -> "PLATFORM_FUND_RECHARGE";
            case PlatformFundFlow.TYPE_SWEEP -> "PLATFORM_FUND_SWEEP";
            default -> "PLATFORM_FUND_ADJUST";
        };
    }

    /**
     * 手动资金动作幂等键校验：必填、不截断（CB-089）。截断会让两个不同意图撞成同一个键 ⇒
     * 第二笔被当成重放静默吞掉，比不幂等更坏。
     */
    private static String requireManualRequestNo(String requestNo) {
        String no = requestNo == null ? "" : requestNo.trim();
        if (no.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "缺少幂等键 requestNo（重试须复用同一键）");
        }
        if (no.length() > 64) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "requestNo 过长（最多 64 字符）");
        }
        return no;
    }

    private PlatformFundAccount requireAccount(long accountId) {
        // 行锁读：与停用/启用同锁序，防「读到 ACTIVE → 并发停用提交 → 流水落到停用账户」。
        return accountMapper.findByIdForUpdate(accountId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "平台资金账户不存在"));
    }

    private boolean recordFlow(PlatformFundAccount account, String flowType, long amountCents,
                               String refType, String refId, Long operatorId, String remark) {
        return flowService.recordOnce(account.getAccountId(), flowType, amountCents,
                refType, refId, operatorId, trim(remark));
    }

    public List<PlatformFundAccount> listAccounts() {
        return accountMapper.selectList(null);
    }

    public List<PlatformFundFlow> listFlows(long accountId, int limit) {
        return flowMapper.findByAccountIdOrderByCreatedDesc(accountId, Math.min(Math.max(limit, 1), 200));
    }

    // ── 备付校验（提现打款前硬门禁） ──────────────────────────────────────

    /**
     * 打款前备付校验。
     *
     * @return 空表示放行；非空为跳过打款的原因文案（单据保持原状态，可充值后重试）
     */
    public Optional<String> gatePayout(String channel, long netCents, Long excludeRequestId) {
        return gatePayoutInternal(channel, netCents, excludeRequestId, null);
    }

    /** 线长提现备付校验（与商户侧同一资金池；在途含两侧，排除自身单避免双计）。 */
    public Optional<String> gateLinePayout(String channel, long netCents, Long excludeLineRequestId) {
        return gatePayoutInternal(channel, netCents, null, excludeLineRequestId);
    }

    private Optional<String> gatePayoutInternal(String channel, long netCents,
                                                Long excludeMerchantRequestId,
                                                Long excludeLineRequestId) {
        String ch = channel == null ? "" : channel.trim();
        PlatformFundAccount account = findAccount(channel).orElse(null);
        if (account == null) {
            // fail-closed：渠道未登记台账 ⇒ 备付无从校验，软放行等于备付门禁不存在
            // （渠道余额不足只能等渠道拒绝，且资金池流水不记）。单据保留原状态，
            // 在运营台「资金账单-平台资金池」登记账户与余额后重试打款。
            String reason = "平台资金池台账未登记：渠道 " + ch
                    + " 备付门禁拦截打款，请先登记账户与余额后再打款";
            alertDispatcher.trySend(ALERT_SHORT, "提现打款被备付校验拦截（台账未登记）",
                    reason, java.util.Map.of());
            return Optional.of(reason);
        }
        if (lineWithdrawMapper == null) {
            // 在途口径缺线长侧会少算待付、备付虚高放行；守卫组件未装配时 fail-closed。
            String reason = "平台资金池在途口径未装配（线长提现侧缺失），备付门禁拦截打款";
            alertDispatcher.trySend(ALERT_SHORT, "提现打款被备付校验拦截（守卫未装配）",
                    reason, java.util.Map.of());
            return Optional.of(reason);
        }
        if (!"ACTIVE".equals(account.getStatus())) {
            // 已登记但停用 ≠ 未登记：disableAccount 的语义就是停用后 fail-closed 拦打款，
            // 此前与未登记合并走软启动放行，停用形同虚设（前端确认框也承诺拦截）。
            String reason = "平台资金池账户已停用：渠道 " + ch + " 备付门禁拦截打款，"
                    + "请先在「平台资金池」启用账户后再打款";
            alertDispatcher.trySend(ALERT_SHORT, "提现打款被备付校验拦截（账户停用）",
                    reason, java.util.Map.of());
            return Optional.of(reason);
        }
        // 在途单的 pay_channel 存规范值（WECHAT/ALIPAY/BANK）；入参可能是中文渠道名，
        // 直接拿原样查会把在途算成 0、备付校验虚高放行。
        long pending = pendingNetByChannel(canonicalChannel(ch), excludeMerchantRequestId, excludeLineRequestId);
        long available = account.getBalanceCents() - pending;
        if (available >= netCents) {
            return Optional.empty();
        }
        String reason = "平台备付金不足：渠道 " + ch + " 台账余额 "
                + yuan(account.getBalanceCents()) + " 元 − 在途待付 "
                + yuan(pending) + " 元 < 本次 " + yuan(netCents)
                + " 元，请先充值登记后再打款";
        alertDispatcher.trySend(ALERT_SHORT, "提现打款被备付校验拦截",
                reason + "；请财务向渠道账户充值并在「平台资金池」登记后重试打款", java.util.Map.of());
        return Optional.of(reason);
    }

    /** 提现打款成功后登记流出。永不抛异常（见类注释边界 3）。 */
    public void recordPayoutQuietly(String channel, long netCents, long requestId) {
        String refId = String.valueOf(requestId);
        try {
            self.recordPayout(channel, netCents, refId);
        } catch (DuplicateKeyException e) {
            if (flowMapper.countByRefTypeAndRefId(FLOW_REF_MERCHANT_WITHDRAW, refId) > 0) {
                log.info("platform fund payout flow already recorded: channel={}, requestId={}", channel, requestId);
                return;
            }
            log.error("platform fund payout flow duplicate key without existing ref: channel={}, requestId={}",
                    channel, requestId, e);
            alertDispatcher.trySend(ALERT_SHORT, "平台资金池流水登记失败",
                    "打款成功但台账唯一键异常：channel=" + channel + " requestId=" + requestId
                            + "，请人工核对补录", java.util.Map.of());
        } catch (Exception e) {
            // 🔴 台账写失败绝不能把已成功的打款改成失败（那等于否认资金事实）——只告警由人工补
            log.error("platform fund payout flow failed: channel={}, requestId={}", channel, requestId, e);
            alertDispatcher.trySend(ALERT_SHORT, "平台资金池流水登记失败",
                    "打款成功但台账登记异常：channel=" + channel + " requestId=" + requestId
                            + "，请人工核对补录；异常=" + e.getMessage(), java.util.Map.of());
        }
    }

    // 打款已成功，台账独立提交；唯一键冲突回滚不能牵连调用方事务。
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordPayout(String channel, long netCents, String refId) {
        PlatformFundAccount account = findAccount(channel).orElse(null);
        if (account == null) {
            log.warn("platform fund account missing for payout, flow not recorded: channel={}, requestId={}",
                    channel, refId);
            return;
        }
        if (flowMapper.countByRefTypeAndRefId(FLOW_REF_MERCHANT_WITHDRAW, refId) > 0) {
            return;
        }
        recordFlow(account, PlatformFundFlow.TYPE_PAYOUT, -netCents,
                FLOW_REF_MERCHANT_WITHDRAW, refId, null, "商户提现打款");
    }

    /** 2026-12-09 复审 #15：带流水归类的打款登记（线长侧用 {@link #FLOW_REF_LINE_WITHDRAW}）。 */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordPayout(String channel, long netCents, String refId, String refType, String summary) {
        PlatformFundAccount account = findAccount(channel).orElse(null);
        if (account == null) {
            log.warn("platform fund account missing for payout, flow not recorded: channel={}, requestId={}",
                    channel, refId);
            return;
        }
        if (flowMapper.countByRefTypeAndRefId(refType, refId) > 0) {
            return;
        }
        recordFlow(account, PlatformFundFlow.TYPE_PAYOUT, -netCents, refType, refId, null, summary);
    }

    /**
     * 2026-12-09 复审 #15：线长提现打款成功后登记流出。
     *
     * <p>与商户侧同款静默语义：台账写失败只告警由人工补录，绝不把已成功的打款改成失败。
     */
    public void recordLinePayoutQuietly(String channel, long netCents, long requestId) {
        String refId = String.valueOf(requestId);
        try {
            self.recordPayout(channel, netCents, refId, FLOW_REF_LINE_WITHDRAW, "线长提现打款");
        } catch (DuplicateKeyException e) {
            if (flowMapper.countByRefTypeAndRefId(FLOW_REF_LINE_WITHDRAW, refId) > 0) {
                log.info("platform fund line payout flow already recorded: channel={}, requestId={}",
                        channel, requestId);
                return;
            }
            log.error("platform fund line payout flow duplicate key without existing ref: channel={}, requestId={}",
                    channel, requestId, e);
            alertDispatcher.trySend(ALERT_SHORT, "平台资金池流水登记失败（线长提现）",
                    "打款成功但台账唯一键异常：channel=" + channel + " requestId=" + requestId
                            + "，请人工核对补录", java.util.Map.of());
        } catch (Exception e) {
            log.error("platform fund line payout flow failed: channel={}, requestId={}", channel, requestId, e);
            alertDispatcher.trySend(ALERT_SHORT, "平台资金池流水登记失败（线长提现）",
                    "打款成功但台账写入失败：channel=" + channel + " requestId=" + requestId
                            + "，请人工核对补录；异常=" + e.getMessage(), java.util.Map.of());
        }
    }

    /** 在途待付（商户侧 + 线长侧）；线长侧未注入时退回商户侧口径。 */
    private long pendingNetByChannel(String channel, Long excludeMerchantRequestId,
                                     Long excludeLineRequestId) {
        long pending = withdrawMapper.sumNetPendingByChannel(channel, excludeMerchantRequestId);
        if (lineWithdrawMapper != null) {
            pending += lineWithdrawMapper.sumNetPendingByChannel(channel, excludeLineRequestId);
        }
        return pending;
    }

    // ── 每日任务：备付计划 + 归集核对 ─────────────────────────────────────

    /**
     * 平台资金日检（platform-fund-daily，每日 08:10）：
     * ① 各渠道「余额 vs 在途待付+buffer」缺口告警（替代旧系统「公司每天存钱」的人肉记忆）；
     * ② 归集核对：本月 Σ平台分成 vs Σ归集登记，差异超容差告警；
     * ③ 漏记巡检：已 PAID 但平台资金池无对应 PAYOUT 流水 ⇒ 报 HIGH 异常卡点（只读，不补录不改余额）。
     *
     * @return 人读摘要（运营台任务历史可见）
     */
    // MA-260（2026-11-16 用户改判）：补 Spring 回退；XXL 开启时 tryBegin 让位，不双跑。
    @Scheduled(cron = "0 10 8 * * ?", zone = "${aicabinet.schedule.zone:Asia/Shanghai}")
    public String runDailyCheck() {
        // AU-173（2026-10-18 批次 1）：39 任务唯二漏配执行守卫 ⇒ 无 job:* 分布式锁（多副本双跑）
        // 且 scheduled_task.enabled 停用开关被旁路（上线手册「资金任务保持关」关不住）。
        // 本方法无 @Transactional（只读+告警），锁外包裹无事务交互；skip 原因由 XXL handler
        // consumeLastTryBeginSkip 读取并落 SKIPPED 记录。
        if (!taskService.tryBegin("platform-fund-daily", 1800)) {
            return "skipped";
        }
        long start = System.nanoTime();
        try {
            String summary = doDailyCheck();
            taskService.finish("platform-fund-daily", "SUCCESS", summary, start);
            return summary;
        } catch (Exception e) {
            taskService.finish("platform-fund-daily", "FAILED", e.getMessage(), start);
            throw e;
        }
    }

    private String doDailyCheck() {
        Instant now = clock.instant();
        ZoneId zone = ScheduleZoneHolder.ZONE;
        LocalDate today = LocalDate.ofInstant(now, zone);
        Instant monthStart = today.withDayOfMonth(1).atStartOfDay(zone).toInstant();
        StringBuilder summary = new StringBuilder();

        // ① 备付计划
        long bufferCents = Math.max(
                0L,
                YuanFen.toCents(
                        BigDecimal.valueOf(systemConfigService.getDouble(CFG_PLAN_BUFFER_YUAN, 500.0))));
        List<PlatformFundAccount> accounts = listAccounts();
        if (accounts.isEmpty()) {
            summary.append("平台资金池未登记任何账户（软启动，备付校验未生效）");
            alertDispatcher.trySend(ALERT_PLAN, "平台资金池未登记",
                    "尚未登记任何平台资金账户，备付校验与日检未生效。请登记微信运营账户等台账", java.util.Map.of());
        }
        for (PlatformFundAccount account : accounts) {
            taskService.ensureLeaseHeld();
            if (!"ACTIVE".equals(account.getStatus())) {
                continue;
            }
            long pending = pendingNetByChannel(canonicalChannel(account.getChannel()), null, null);
            long need = pending + bufferCents;
            if (account.getBalanceCents() < need) {
                alertDispatcher.trySend(ALERT_PLAN, "备付金缺口",
                        "渠道 " + account.getChannel() + "（" + account.getAccountName()
                                + "）：余额 " + yuan(account.getBalanceCents())
                                + " 元 < 在途待付 " + yuan(pending) + " 元 + 备付缓冲 "
                                + yuan(bufferCents) + " 元，请今日充值", java.util.Map.of());
                summary.append("[").append(account.getChannel()).append("] 缺口 ")
                        .append(yuan(need - account.getBalanceCents())).append(" 元；");
            } else {
                summary.append("[").append(account.getChannel()).append("] 充足（余额 ")
                        .append(yuan(account.getBalanceCents())).append(" 元）；");
            }
        }

        // ② 归集核对（本月）
        long monthPlatform = splitMapper.sumPlatformCentsBetween(monthStart, now);
        long sweepCount = flowMapper.countByTypeBetween(PlatformFundFlow.TYPE_SWEEP, monthStart, now);
        if (sweepCount > 0) {
            long monthSweep = Math.abs(flowMapper.sumAmountByTypeBetween(
                    PlatformFundFlow.TYPE_SWEEP, monthStart, now));
            long tolerance = Math.max(
                    0L,
                    YuanFen.toCents(
                            BigDecimal.valueOf(systemConfigService.getDouble(CFG_RECON_TOLERANCE_YUAN, 10.0))));
            long diff = Math.abs(monthPlatform - monthSweep);
            if (diff > tolerance) {
                alertDispatcher.trySend(ALERT_RECON, "归集核对不平",
                        "本月平台分成 " + yuan(monthPlatform) + " 元 vs 归集登记 "
                                + yuan(monthSweep) + " 元，差异 " + yuan(diff)
                                + " 元超容差 " + yuan(tolerance) + " 元；"
                                + "请核对归集登记是否有遗漏（渠道侧分账冻结/退款回退可用人工调整纠偏）", java.util.Map.of());
                summary.append(" 归集核对差异 ").append(yuan(diff)).append(" 元（超容差）");
            } else {
                summary.append(" 归集核对平（差异 ").append(yuan(diff)).append(" 元）");
            }
        } else if (monthPlatform > 0) {
            summary.append(" 本月平台分成 ").append(yuan(monthPlatform))
                    .append(" 元尚未登记归集（提醒）");
        }

        // ③ 漏记巡检：已 PAID 但平台资金池无对应 PAYOUT 流水（只读，只报异常卡点）
        int missingPayout = reportMissingPayoutFlows(now);
        if (missingPayout > 0) {
            summary.append(" 已打款但无出款流水 ") .append(missingPayout).append(" 笔（已报异常卡点）");
        }
        return summary.toString();
    }

    /**
     * 巡检「提现单已 PAID 但 {@code platform_fund_flow} 无对应 PAYOUT 流水」的漏记。
     *
     * <p>🔴 <b>只读 + 只报卡点，绝不自动补录流水、绝不改余额</b>：漏记的流出已被每日对账的
     * {@code TYPE_ADJUST} 吸收、与人工调账同型不可区分，自动补录会把台账改出第二笔差异。
     * 去重键用提现单号（{@code ops_exception} 的 order/session/device/user 列有外键，不能借位）。</p>
     *
     * @return 命中漏记的单数
     */
    private int reportMissingPayoutFlows(Instant now) {
        if (opsExceptionService == null) {
            return 0;
        }
        List<MerchantWithdrawRequest> paid =
                withdrawMapper.findByStatusAndPaidAtBetween("PAID", now.minus(PAYOUT_FLOW_LOOKBACK), now);
        int missing = 0;
        for (MerchantWithdrawRequest request : paid) {
            taskService.ensureLeaseHeld();
            if (request.getRequestId() == null) {
                continue;
            }
            String refId = String.valueOf(request.getRequestId());
            if (flowMapper.countByRefTypeAndRefId(FLOW_REF_MERCHANT_WITHDRAW, refId) > 0) {
                continue;
            }
            missing++;
            opsExceptionService.report(
                    EXCEPTION_PAYOUT_FLOW_MISSING,
                    "HIGH",
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(null, null, null, null),
                    refId,
                    "提现已打款但平台资金池无出款流水",
                    "提现单 " + refId + "（商户 " + request.getMerchantId() + "，渠道 "
                            + request.getPayChannel() + "，金额 "
                            + yuan(request.getAmountCents() == null ? 0L : request.getAmountCents())
                            + " 元，paidAt=" + request.getPaidAt()
                            + "）已 PAID，但 platform_fund_flow 无 ref_type=" + FLOW_REF_MERCHANT_WITHDRAW
                            + " 的 PAYOUT 流水；请人工核对后决定是否补录（本巡检不改台账）");
        }
        return missing;
    }

    private static String yuan(long cents) {
        return String.format(java.util.Locale.ROOT, "%.2f", cents / 100.0);
    }

    private Optional<PlatformFundAccount> findAccount(String channel) {
        String display = normalizeChannel(channel);
        Optional<PlatformFundAccount> exact = accountMapper.findByChannel(display);
        return exact.isPresent() ? exact : accountMapper.findByChannel(canonicalChannel(display));
    }

    private static String normalizeChannel(String channel) {
        if (channel == null || channel.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "渠道不能为空");
        }
        String value = channel.trim().toUpperCase(java.util.Locale.ROOT);
        return switch (value) {
            case "WECHAT", "微信" -> "微信";
            case "ALIPAY", "支付宝" -> "支付宝";
            case "BANK", "银行", "银行卡" -> "银行";
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不支持的渠道：" + channel);
        };
    }

    private static String canonicalChannel(String channel) {
        return switch (normalizeChannel(channel)) {
            case "微信" -> "WECHAT";
            case "支付宝" -> "ALIPAY";
            case "银行" -> "BANK";
            default -> throw new IllegalStateException("unreachable channel");
        };
    }

    private static String trim(String s) {
        return s == null ? null : s.trim();
    }

    /** 列宽前置校验：超长此前落到 PG 才报 22001 变 500，运营看不懂也无法自纠。 */
    private static void requireMaxLength(String value, int max, String label) {
        if (value != null && value.trim().length() > max) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    label + "过长（最多 " + max + " 字符）");
        }
    }

    private static String trim(String s, String label) {
        String t = trim(s);
        if (t == null || t.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, label + "不能为空");
        }
        return t;
    }

    /** 仅用于把 ZoneId 常量从本类解耦（避免与 ScheduleZones 循环依赖的错觉，实际无依赖）。 */
    private static final class ScheduleZoneHolder {
        static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    }
}
