package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.Member;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.aicabinet.trade.domain.MemberLevelRule;
import com.aicabinet.trade.domain.MemberPointsLog;
import com.aicabinet.trade.mapper.MemberMapper;
import com.aicabinet.trade.mapper.MemberLevelRuleMapper;
import com.aicabinet.trade.mapper.MemberPointsLogMapper;
import com.aicabinet.trade.mapper.RechargeOrderMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.support.InviteCodes;
import com.aicabinet.common.dto.MemberLevelRuleDto;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Service
public class MemberService {
    private static final Logger log = LoggerFactory.getLogger(MemberService.class);

    public static final String LEVEL_NORMAL = "NORMAL";
    public static final String LEVEL_SILVER = "SILVER";
    public static final String LEVEL_GOLD = "GOLD";
    public static final String LEVEL_PLATINUM = "PLATINUM";

    /**
     * 等级编码默认中文名（2026-10-23 用户反馈会员中心显示英文 NORMAL）。
     * 等级名未配置（或历史上 fallback 存成了编码本身）时按此映射兜底展示。
     */
    public static final Map<String, String> DEFAULT_LEVEL_NAMES = Map.of(
            LEVEL_NORMAL, "普通会员",
            LEVEL_SILVER, "白银会员",
            LEVEL_GOLD, "黄金会员",
            LEVEL_PLATINUM, "铂金会员");

    /** 等级展示名：空值或与编码相同（历史 fallback 把编码当名字存了）时回退默认中文名。 */
    public static String displayLevelName(String levelCode, String levelName) {
        if (levelName != null && !levelName.isBlank() && !levelName.equals(levelCode)) {
            return levelName;
        }
        return DEFAULT_LEVEL_NAMES.getOrDefault(levelCode, levelCode);
    }

    private final MemberMapper memberRepository;
    private final MemberLevelRuleMapper levelRuleRepository;
    private final MemberPointsLogMapper pointsLogRepository;
    private final RechargeOrderMapper rechargeOrderRepository;
    private final UserInfoMapper userInfoMapper;
    private final DistributedLockService distributedLockService;
    private final FirstOrderInviteSettler inviteSettler;
    private final MemberService self;
    /** V618（C12）：积分批次账（可选 setter 注入，避免改构造器签名打挂测试桩）。 */
    private PointsLotService pointsLotService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setPointsLotService(PointsLotService pointsLotService) {
        this.pointsLotService = pointsLotService;
    }

    /** V621：原单退款冻结该单积分兑出的未用券（可选 setter 注入同上）。 */
    private PointsClawbackGuardService pointsClawbackGuardService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setPointsClawbackGuardService(PointsClawbackGuardService pointsClawbackGuardService) {
        this.pointsClawbackGuardService = pointsClawbackGuardService;
    }

    public MemberService(MemberMapper memberRepository,
                         MemberLevelRuleMapper levelRuleRepository,
                         MemberPointsLogMapper pointsLogRepository,
                         RechargeOrderMapper rechargeOrderRepository,
                         UserInfoMapper userInfoMapper,
                         DistributedLockService distributedLockService,
                         FirstOrderInviteSettler inviteSettler,
                         @Lazy MemberService self) {
        this.memberRepository = memberRepository;
        this.levelRuleRepository = levelRuleRepository;
        this.pointsLogRepository = pointsLogRepository;
        this.rechargeOrderRepository = rechargeOrderRepository;
        this.userInfoMapper = userInfoMapper;
        this.distributedLockService = distributedLockService;
        this.inviteSettler = inviteSettler;
        this.self = self;
    }

    @Transactional
    public Member createMember(Long userId) {
        // CONCURRENCY: runWithMemberUserLock(userId) —— Redis 分布式锁 member-user:<userId>（tryLock 60s/5s），
        //   锁内 findByUserIdForUpdate 再取行锁；同一用户的并发建号只有一个能落行，其余读到已存在的行。
        return runWithMemberUserLock(userId, () -> {
            Member existing = memberRepository.findByUserIdForUpdate(userId).orElse(null);
            if (existing != null) {
                return existing;
            }

            Member member = new Member();
            member.setUserId(userId);
            member.setMemberLevel(LEVEL_NORMAL);
            member.setTotalSpent(BigDecimal.ZERO);
            member.setOrderCount(0);
            // 中危：积分列显式置 0，不依赖 DB 默认（默认缺失/变更时 nz 兜底掩盖脏值）。
            member.setTotalPoints(0);
            member.setAvailablePoints(0);
            member.setUsedPoints(0);
            member.setPendingClawbackPoints(0);
            // 建号即发邀请码：分享链接要能带出可归因的码（V501 之前该列从未被写过）
            member.setInviteCode(nextInviteCode());
            member.setCreatedAt(Instant.now());

            return memberRepository.save(member);
        });
    }

    // P1-7（2026-12-04）：原 `updateMemberStats(memberId, orderAmount)` 与 `doUpdateMemberStats`
    // 已删除。它是 `onOrderPaid` 之前的旧入口，**生产代码零调用**（只有单测在测它），
    // 且**没有 onOrderPaid 的幂等闸**（points_log 的 ORDER 行）—— 保留它等于留一个
    // 「无幂等的累计消费入口」：同一单重放就会把 member.total_spent 与 order_count 双计。
    // 如需按 memberId 累加，走 onOrderPaid（它带幂等 + 双写 user_info.total_spent_cents）。

    private void applyMemberStatsDelta(Member member, BigDecimal orderAmount) {
        member.setTotalSpent(member.getTotalSpent().add(orderAmount));
        int nextCount = Math.addExact(Math.max(0, member.getOrderCount()), 1);
        member.setOrderCount(nextCount);

        applyLevelIfChanged(member);
        member.setUpdatedAt(Instant.now());
    }

    /**
     * 按「累计消费 or 累计净充值」重算等级并写回实体字段（不落库，由调用方 save）。
     *
     * @return 等级是否发生变化
     */
    private boolean applyLevelIfChanged(Member member) {
        String newLevel = calculateMemberLevel(member.getTotalSpent(), netRechargeOf(member.getUserId()));
        String current = member.getMemberLevel();
        if (newLevel.equals(current)) {
            return false;
        }
        // 🔴 只升不降：等级高低由 member_level_rule.sortorder 升序定义（NORMAL 最小）。
        // refreshLevelOnRecharge 用 REQUIRES_NEW 挂起充值事务另开事务重算，读不到「同请求刚
        // 充值、尚未提交」的充值单 ⇒ netRechargeOf 得到旧值，会把已升档的用户误判降回 NORMAL
        // （日志实测 Member level upgraded: from=SILVER, to=NORMAL）。两条口径单调不减，等级
        // 本就不该回落，故新等级权重低于当前等级时保持现状，不写库。
        int newOrder = sortOrderOf(newLevel);
        int currentOrder = sortOrderOf(current);
        if (newOrder < currentOrder) {
            log.info("Member level downgrade suppressed: memberId={}, current={}({}), computed={}({})",
                    member.getMemberId(), current, currentOrder, newLevel, newOrder);
            return false;
        }
        member.setMemberLevel(newLevel);
        member.setLevelUpgradeAt(Instant.now());
        log.info("Member level upgraded: memberId={}, from={}, to={}",
                member.getMemberId(), current, newLevel);
        return true;
    }

    // ── V607 储值等级防刷：余额退款后权益冻结至下周期复核 ──────────────────────
    // 口径（2026-12-24 审查拍板）：充 1000 升铂金、退 1000 后「只升不降」会让铂金价永久白拿。
    // 修法不是立刻降展示等级，而是：① 退款成功后立即把**权益**（会员价/积分倍率）冻结到
    // 「退款后实际净充值 + 累计消费」对应的达标等级（benefit_level）；② 展示等级 member_level
    // 保留到下周期复核时点（退款后下月 1 日 00:00 Asia/Shanghai，benefit_frozen_until）；
    // ③ 复核时仍未达标 ⇒ member_level 正式降到实际达标档（这是只升不降的唯一例外，
    //    且只发生在冻结期满的复核）；期间重新充值/消费达标 ⇒ 提前解冻。
    // 复核触发：定时扫描（PointsExpiryScheduler 搭车）+ 充值/下单时惰性复核；即使复核迟到，
    // effectiveBenefitLevel 在冻结期满后仍按实际达标档算权益，不会先恢复高档权益。

    private static final ZoneId BENEFIT_ZONE = ZoneId.of("Asia/Shanghai");

    /** 复核时点：退款时刻（Asia/Shanghai）所在月的下月 1 日 00:00。 */
    static Instant nextBenefitReviewAt(Instant from) {
        LocalDate firstOfNextMonth = from.atZone(BENEFIT_ZONE).toLocalDate()
                .withDayOfMonth(1).plusMonths(1);
        return firstOfNextMonth.atStartOfDay(BENEFIT_ZONE).toInstant();
    }

    /**
     * 余额退款成功后冻结权益（调用方须在退款事务提交后调，失败不得连累退款）。
     * REQUIRES_NEW + 会员锁，幂等：重复调用按当时实际净充值重算，结果一致。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void freezeBenefitsAfterBalanceRefund(Long userId) {
        if (userId == null) {
            return;
        }
        runWithMemberUserLock(userId, () -> {
            Member member = memberRepository.findByUserIdForUpdate(userId).orElse(null);
            if (member == null) {
                return null;
            }
            String qualified = calculateMemberLevel(member.getTotalSpent(), netRechargeOf(userId));
            if (sortOrderOf(qualified) >= sortOrderOf(member.getMemberLevel())) {
                // 退款后仍达标（消费口径撑住或只退了一部分）：不冻结，并清掉旧冻结
                clearBenefitFreeze(member);
                return null;
            }
            member.setBenefitLevel(qualified);
            member.setBenefitFrozenUntil(nextBenefitReviewAt(Instant.now()));
            member.setUpdatedAt(Instant.now());
            memberRepository.save(member);
            log.info("member benefit frozen after balance refund userId={} level={} benefitLevel={} reviewAt={}",
                    userId, member.getMemberLevel(), qualified, member.getBenefitFrozenUntil());
            return null;
        });
    }

    /** 冻结期满复核（定时扫描入口）：仍未达标正式降档，达标解冻。 */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void reviewBenefitFreeze(Long userId) {
        if (userId == null) {
            return;
        }
        runWithMemberUserLock(userId, () -> {
            Member member = memberRepository.findByUserIdForUpdate(userId).orElse(null);
            if (member != null && reviewBenefitFreezeLocked(member)) {
                memberRepository.save(member);
            }
            return null;
        });
    }

    /**
     * 锁内复核（调用方已持会员锁/行锁并负责 save）：冻结未到期或未冻结返回 false 不动；
     * 到期则按实际达标档收口——未达标降 member_level，达标只解冻。
     */
    private boolean reviewBenefitFreezeLocked(Member member) {
        if (member.getBenefitFrozenUntil() == null
                || Instant.now().isBefore(member.getBenefitFrozenUntil())) {
            return false;
        }
        String qualified = calculateMemberLevel(member.getTotalSpent(), netRechargeOf(member.getUserId()));
        if (sortOrderOf(qualified) < sortOrderOf(member.getMemberLevel())) {
            log.info("member level downgraded at benefit review memberId={} from={} to={}",
                    member.getMemberId(), member.getMemberLevel(), qualified);
            member.setMemberLevel(qualified);
        }
        member.setBenefitLevel(null);
        member.setBenefitFrozenUntil(null);
        member.setUpdatedAt(Instant.now());
        // 高危8：调用方随后 save=updateById 跳过 null，清列必须显式 wrapper 落库，
        // 否则库里冻结列残留、每次复核都重复降档判定且权益口径与内存不一致。
        persistBenefitFreezeClear(member);
        return true;
    }

    /** 达标后提前解冻（充值/消费使实际达标档回到展示等级时）；锁内调用，负责 save 的是调用方。 */
    private boolean clearBenefitFreezeIfQualified(Member member) {
        if (member.getBenefitFrozenUntil() == null) {
            return false;
        }
        String qualified = calculateMemberLevel(member.getTotalSpent(), netRechargeOf(member.getUserId()));
        if (sortOrderOf(qualified) < sortOrderOf(member.getMemberLevel())) {
            // 仍未达标：顺带把冻结权益档刷新到最新实际档（部分回充可能已升一档）
            if (!qualified.equals(member.getBenefitLevel())) {
                member.setBenefitLevel(qualified);
                member.setUpdatedAt(Instant.now());
                return true;
            }
            return false;
        }
        member.setBenefitLevel(null);
        member.setBenefitFrozenUntil(null);
        member.setUpdatedAt(Instant.now());
        // 高危8：同 reviewBenefitFreezeLocked，显式 set null 落库（save 跳 null）。
        persistBenefitFreezeClear(member);
        return true;
    }

    /** 解冻清列显式落库：updateById 默认跳 null，必须 wrapper set(col, null)。 */
    private void persistBenefitFreezeClear(Member member) {
        if (member.getMemberId() == null) {
            return;
        }
        memberRepository.update(null, new LambdaUpdateWrapper<Member>()
                .eq(Member::getMemberId, member.getMemberId())
                .set(Member::getBenefitLevel, null)
                .set(Member::getBenefitFrozenUntil, null)
                .set(Member::getUpdatedAt, member.getUpdatedAt()));
    }

    private void clearBenefitFreeze(Member member) {
        if (member.getBenefitFrozenUntil() != null || member.getBenefitLevel() != null) {
            Instant now = Instant.now();
            member.setBenefitLevel(null);
            member.setBenefitFrozenUntil(null);
            member.setUpdatedAt(now);
            // updateById 默认跳 null：解冻清列必须显式 wrapper set(col, null)（M01）
            memberRepository.update(null, new LambdaUpdateWrapper<Member>()
                    .eq(Member::getMemberId, member.getMemberId())
                    .set(Member::getBenefitLevel, null)
                    .set(Member::getBenefitFrozenUntil, null)
                    .set(Member::getUpdatedAt, now));
        }
    }

    /**
     * 当前实际生效的权益等级：未冻结 = member_level；冻结期内 = benefit_level；
     * 冻结期满但复核未落库时按实际达标档与展示等级取低，防高档权益先行恢复。
     */
    public String effectiveBenefitLevel(Member member) {
        if (member == null || member.getMemberLevel() == null) {
            return LEVEL_NORMAL;
        }
        if (member.getBenefitFrozenUntil() == null) {
            return member.getMemberLevel();
        }
        if (Instant.now().isBefore(member.getBenefitFrozenUntil())) {
            return member.getBenefitLevel() != null ? member.getBenefitLevel() : member.getMemberLevel();
        }
        String qualified = calculateMemberLevel(member.getTotalSpent(), netRechargeOf(member.getUserId()));
        return sortOrderOf(qualified) < sortOrderOf(member.getMemberLevel())
                ? qualified : member.getMemberLevel();
    }

    /** 等级权重：按 member_level_rule.sortorder（V283：NORMAL=1<SILVER=2<GOLD=3<PLATINUM=4）；
     *  规则缺失时回退按同一内置顺序，兜底与真实 sortorder 对齐。 */
    /** 包内可见：积分摘要算「下一档」时，当前档已停用（不在 ACTIVE 列表）也要按其权重定位。 */
    int sortOrderOf(String levelCode) {
        if (levelCode == null) {
            return 0;
        }
        MemberLevelRule rule = levelRuleRepository.findByLevelCode(levelCode).orElse(null);
        if (rule != null && rule.getSortorder() != null) {
            return rule.getSortorder();
        }
        return switch (levelCode) {
            case LEVEL_NORMAL -> 1;
            case LEVEL_SILVER -> 2;
            case LEVEL_GOLD -> 3;
            case LEVEL_PLATINUM -> 4;
            default -> 0;
        };
    }

    /**
     * 累计净充值（元）= 曾支付成功的充值额 − 已原路退回额。
     *
     * <p>刻意**实时聚合** {@code recharge_order} 而不是在 member 上物化一列：
     * 物化列需要在每个入账/退款点挂钩子，漏一处就长期漂移；聚合天然幂等、可自愈，
     * 退款语义也直接由 {@code refunded_cents} 表达。代价是每次等级重算多一次 SUM 查询，
     * 而等级重算只发生在「订单支付后」与「充值入账后」两个低频点。
     */
    private BigDecimal netRechargeOf(Long userId) {
        if (userId == null) {
            return BigDecimal.ZERO;
        }
        return BigDecimal.valueOf(rechargeOrderRepository.sumNetRechargeByUser(userId), 2);
    }

    /**
     * 等级判定：**累计消费**与**累计净充值**两条口径取高（D1 储值等级）。
     *
     * <p>规则表按 sortorder 升序，逐条判断「消费落在 [minSpent, maxSpent)」或
     * 「净充值 ≥ minRecharge」，取**最后**一个达标档，即最高档。原实现「取首个达标档」
     * 在区间互斥时与取最后等价，故消费口径行为不变；不这样改则储值路径永远走不到
     * （NORMAL 的 minSpent=0 会先把任何输入吃掉）。
     *
     * <p>{@code minRecharge} 为 null 表示该档无储值路径，跳过该口径。
     * 两条口径都单调不减 ⇒ 等级只升不降。规则表为空时回落 NORMAL。
     */
    private String calculateMemberLevel(BigDecimal totalSpent, BigDecimal netRecharge) {
        List<MemberLevelRule> rules = levelRuleRepository.findByStatusOrderBySortorderAsc("ACTIVE");

        String matched = null;
        for (MemberLevelRule rule : rules) {
            if (matchesSpentTier(rule, totalSpent) || matchesRechargeTier(rule, netRecharge)) {
                matched = rule.getLevelCode();
            }
        }

        return matched != null ? matched : LEVEL_NORMAL;
    }

    private static boolean matchesSpentTier(MemberLevelRule rule, BigDecimal totalSpent) {
        return totalSpent != null
                && rule.getMinSpent() != null
                && totalSpent.compareTo(rule.getMinSpent()) >= 0
                && (rule.getMaxSpent() == null || totalSpent.compareTo(rule.getMaxSpent()) < 0);
    }

    private static boolean matchesRechargeTier(MemberLevelRule rule, BigDecimal netRecharge) {
        return netRecharge != null
                && rule.getMinRecharge() != null
                && netRecharge.compareTo(rule.getMinRecharge()) >= 0;
    }

    public Optional<Member> getMemberByUserId(Long userId) {
        return memberRepository.findByUserId(userId);
    }

    public Optional<Member> getMember(Long memberId) {
        return memberRepository.findById(memberId);
    }

    /** 订单支付成功后累计消费并刷新会员等级。 */
    // R21-1（结算/支付分回调审计）：调用方（finalizePaidSettlement / PayScoreOrderNotifyService.handlePaid）
    // 在钱已真扣后 try/catch 调本方法做「会员统计失败不回滚主资金」的副操作。保持 REQUIRED 时，
    // 内部拿 user 锁冲突/建号异常抛 RuntimeException 会把共享物理事务标 rollback-only，外层 catch
    // 兜住后提交仍炸 UnexpectedRollbackException，连 freezePaidAmount/recordSplit 一起回滚。
    // 改 REQUIRES_NEW 挂起外层另开事务（同仓 refreshLevelOnRecharge 已用同范式）；member 表
    // 与外层订单行无 FK，独立事务安全。调用方仍须 try/catch，否则异常继续向外传播。
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onOrderPaid(Long userId, int paidAmountCents, String orderId) {
        if (userId == null || paidAmountCents <= 0) {
            return;
        }
        runWithMemberUserLock(userId, () -> {
            Member member = memberRepository.findByUserIdForUpdate(userId)
                    .orElseGet(() -> createMemberIfAbsent(userId));
            // P2-3/P3-3：累计消费腿与返积分腿必须**同口径幂等**。旧实现只有积分腿幂等
            // （earnPoints 里的 existsByMemberAndSource），消费额/订单数腿无条件累加 ⇒
            // 同一订单走「结算落单支付 + 欠款补缴」两条路径时 total_spent 与 order_count 双计。
            // 判据用 EARN 行当「该单已计入」的唯一凭据：earnPoints 现在无论积分是否 >0 都会落这一行。
            if (pointsLogRepository.existsByMemberAndSource(member.getMemberId(), "ORDER", orderId)) {
                log.info("order already counted, skip memberId={} order={}", member.getMemberId(), orderId);
                return null;
            }
            applyMemberStatsDelta(member, BigDecimal.valueOf(paidAmountCents, 2));
            // V607：消费达标提前解冻 / 冻结到期惰性复核（随后 save 一并落库）
            if (!reviewBenefitFreezeLocked(member)) {
                clearBenefitFreezeIfQualified(member);
            }
            // P1-7：双写「分」列（user_info.total_spent_cents）。此前该列**业务代码从未写过**
            // （报告 §03 P1-7「Java 侧零引用」），于是同名的累计消费在两个单位上各存一份且必然不等，
            // 而 DataConsistencyService 里 total_spent 出现 0 次 —— 没有任何巡检会发现。
            // 这里在**同一幂等闸之后**累加，与 member.total_spent 共享「该单已计入」的判据；
            // 单位收敛（下线 DECIMAL）需要独立过渡期，不在本次改动内。
            // 原子 SQL 而非读改写：本事务 REQUIRES_NEW 下可能与其他订单并发。
            if (member.getUserId() != null) {
                userInfoMapper.addTotalSpentCents(member.getUserId(), paidAmountCents);
            }
            settleInviteRewardIfNeeded(member, orderId);
            memberRepository.save(member);
            self.earnPoints(member, paidAmountCents, orderId);
            return null;
        });
    }

    /**
     * 营销 2：被邀请人的首单支付成功后，把奖励券发给邀请人。
     *
     * <p>为什么不严格判「首单」而判 {@code invite_settled_at IS NULL}：绑定要求
     * {@code order_count = 0}，所以「绑定后的第一次支付」就是首单；用「未结算」当判据还能
     * 顺带获得**失败重试**——发券失败时不写结算时间，下一单再试，而不是永远丢掉。
     *
     * <p>🔴 本方法在持有 member 行锁的事务里执行：只允许改内存里的 member 字段（随调用方
     * 那次 save 落库），发券必须走 {@link FirstOrderInviteSettler}（独立事务、不碰 member 行）。
     */
    private void settleInviteRewardIfNeeded(Member member, String orderId) {
        Long inviterUserId = member.getInvitedBy();
        if (inviterUserId == null || member.getInviteSettledAt() != null) {
            return;
        }
        try {
            Long couponId = inviteSettler.settleInviterReward(member.getUserId(), inviterUserId, orderId);
            if (couponId == null) {
                return; // 活动关闭 / 券模板下架 / 发券冲突：保持未结算，下一单重试
            }
            member.setInviteSettledAt(Instant.now());
            member.setInviterRewardCouponId(couponId);
        } catch (Exception e) {
            // 发券失败不能连累会员统计与积分（调用方已 catch 本方法外的异常，但这里必须局部兜住，
            // 否则异常会把整条 onOrderPaid 事务标记成 rollback-only）
            log.warn("invite reward settle failed userId={} order={}", member.getUserId(), orderId, e);
        }
    }

    /**
     * 充值入账后刷新等级（D1「储值即升级」）。
     *
     * <p>⚠️ 用 {@link Propagation#REQUIRES_NEW}：调用方
     * {@code PaymentService.doCreditRecharge} 正处于「充值入账」事务中，本方法失败
     * <b>不得</b>把「钱已入账」一起回滚 —— 挂起外层事务另开一个，内部异常不会把外层
     * 标记为 rollback-only。调用方仍须 try/catch，否则异常会继续向外传播。
     *
     * <p>幂等：只做「读聚合 + 重算 + 需要时写等级」，不做累加，重复调用结果相同，
     * 故不需要幂等键（与 {@code applyRechargeBonus} 的账本流水不同）。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void refreshLevelOnRecharge(Long userId) {
        if (userId == null) {
            return;
        }
        runWithMemberUserLock(userId, () -> {
            Member member = memberRepository.findByUserIdForUpdate(userId)
                    .orElseGet(() -> createMemberIfAbsent(userId));
            // V607：充值可能使冻结用户重新达标（提前解冻）或冻结已到期（先复核再升级判定）
            boolean freezeChanged = reviewBenefitFreezeLocked(member)
                    || clearBenefitFreezeIfQualified(member);
            if (applyLevelIfChanged(member) || freezeChanged) {
                member.setUpdatedAt(Instant.now());
                memberRepository.save(member);
            }
            return null;
        });
    }

    private Member createMemberIfAbsent(Long userId) {
        Member existing = memberRepository.findByUserId(userId).orElse(null);
        if (existing != null) {
            return memberRepository.findByUserIdForUpdate(userId).orElse(existing);
        }
        Member member = new Member();
        member.setUserId(userId);
        member.setMemberLevel(LEVEL_NORMAL);
        member.setTotalSpent(BigDecimal.ZERO);
        member.setOrderCount(0);
        member.setTotalPoints(0);
        member.setAvailablePoints(0);
        member.setUsedPoints(0);
        member.setPendingClawbackPoints(0);
        // 与 createMember 同源：两条建号路径都必须带码，否则「有的用户能分享、有的不能」
        member.setInviteCode(nextInviteCode());
        member.setCreatedAt(Instant.now());
        return memberRepository.save(member);
    }

    /** 邀请码生成（唯一索引兜底，这里做一次查重避免偶发碰撞把建号打挂）。 */
    private String nextInviteCode() {
        return InviteCodes.next(memberRepository::existsInviteCode);
    }

    /** 按当前等级积分倍率返积分（1 元 = points_rate 积分），积分有效期 365 天。 */
    @Transactional
    public void earnPoints(Member passedMember, int paidAmountCents, String sourceId) {
        if (passedMember == null || paidAmountCents <= 0) {
            return;
        }
        // 中危：不依赖调用方外层锁——本方法内重读会员行 FOR UPDATE 串行化积分累加，
        // 直调/并发回调都不会读改写丢更新；同事务已持行锁时重读无副作用。
        Member member = passedMember.getUserId() == null ? passedMember
                : memberRepository.findByUserIdForUpdate(passedMember.getUserId())
                        .orElse(passedMember);
        // 幂等保障：同一订单只返一次积分（配合 V166 唯一索引）
        if (pointsLogRepository.existsByMemberAndSource(member.getMemberId(), "ORDER", sourceId)) {
            log.info("points already earned, skip memberId={} source={}", member.getMemberId(), sourceId);
            return;
        }
        // V607：积分倍率按实际权益等级（冻结期为 benefit_level），防刷等级拿高倍率
        MemberLevelRule rule = levelRuleRepository.findByLevelCode(effectiveBenefitLevel(member))
                .orElse(null);
        BigDecimal rate = rule != null && rule.getPointsRate() != null
                ? rule.getPointsRate()
                : BigDecimal.ONE;
        int points = rate.multiply(BigDecimal.valueOf(paidAmountCents, 2))
                .setScale(0, RoundingMode.DOWN).intValue();
        if (points <= 0) {
            // 0 分（金额不足 1 分/倍率）也落一行：它就是 onOrderPaid 判「该单已计入统计」的唯一凭据，
            // 不落行会让同一单的重复回调把 total_spent 累加两次。不置 expire_at ⇒ 积分过期扫描
            // （按 expire_at 区间取数）不会拾取；明细列表按 points<>0 过滤，消费者看不到这行。
            pointsLogRepository.save(orderEarnLog(member, 0, sourceId, rate));
            return;
        }
        // V621：后续得积分先抵退款待扣。抵扣量归 used（与扣回归 used 同口径保恒等式），
        // total 按毛额增、available 只增净额；批次按毛额建后优先冲本单批次抵扣量，
        // 使 Σ批次剩余仍等于 available 且本单批次溯源不丢。
        int offset = PointsClawbackMath.offsetOnEarn(nz(member.getPendingClawbackPoints()), points);
        member.setPendingClawbackPoints(nz(member.getPendingClawbackPoints()) - offset);
        member.setTotalPoints(nz(member.getTotalPoints()) + points);
        member.setAvailablePoints(nz(member.getAvailablePoints()) + points - offset);
        if (offset > 0) {
            member.setUsedPoints(nz(member.getUsedPoints()) + offset);
        }
        member.setUpdatedAt(Instant.now());
        memberRepository.save(member);

        MemberPointsLog earnLog = orderEarnLog(member, points, sourceId, rate);
        pointsLogRepository.save(earnLog);
        // V618（C12）：获得即建批次（到期日与 EARN 流水一致），过期只扣本批次剩余
        if (pointsLotService != null) {
            pointsLotService.earn(member.getMemberId(), points, "ORDER", sourceId,
                    earnLog.getId(), earnLog.getExpireAt());
            if (offset > 0) {
                pointsLotService.consumeForOrderClawback(member.getMemberId(), offset, sourceId);
            }
        }
        if (offset > 0) {
            log.info("points earn offset pending clawback memberId={} earned={} offset={} pendingLeft={}",
                    member.getMemberId(), points, offset, member.getPendingClawbackPoints());
        }
    }

    /** 返积分流水（R20-10：带上发放时倍率，退款扣回按它算）。 */
    private static MemberPointsLog orderEarnLog(Member member, int points, String sourceId,
                                                BigDecimal rate) {
        MemberPointsLog pointsLog = new MemberPointsLog();
        pointsLog.setMemberId(member.getMemberId());
        pointsLog.setPoints(points);
        pointsLog.setPointsType("EARN");
        pointsLog.setSourceType("ORDER");
        pointsLog.setSourceId(sourceId);
        pointsLog.setDescription("购物返积分");
        pointsLog.setEarnRate(rate);
        pointsLog.setExpireAt(points > 0 ? Instant.now().plus(365, ChronoUnit.DAYS) : null);
        return pointsLog;
    }

    /**
     * 退款时按比例扣回积分（幂等：同一退款键只扣一次）。
     * 多节点：member 行锁 + 流水 source 唯一索引。
     *
     * <p>R21-1：调用方 {@code OrderPaymentService.confirmProcessingOrderRefund}（REQUIRED 事务）
     * try/catch 调本方法做「扣回失败不回滚退款收口」的副操作。保持 REQUIRED 时内部异常会把
     * 外层事务标 rollback-only，提交炸 UnexpectedRollbackException 连 refundedCents 累加与
     * finalize 一起回滚。改 REQUIRES_NEW（同仓 refreshLevelOnRecharge 范式）；points_log.source_id
     * 是字符串非 FK，独立事务安全。调用方仍须 try/catch。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void clawbackPointsOnRefund(Long userId, int refundAmountCents, String orderId, String refundKey) {
        if (userId == null || refundAmountCents <= 0 || orderId == null || orderId.isBlank()) {
            return;
        }
        runWithMemberUserLock(userId, () -> {
            doClawbackPointsOnRefund(userId, refundAmountCents, orderId, refundKey);
            return null;
        });
    }

    private void doClawbackPointsOnRefund(Long userId, int refundAmountCents, String orderId, String refundKey) {
        // CONCURRENCY: findByUserIdForUpdate 行锁 + points_log ORDER_REFUND 唯一索引幂等（同源 earnPoints）
        String sourceId = orderId + ":" + (refundKey == null ? "default" : refundKey);
        Member member = memberRepository.findByUserIdForUpdate(userId).orElse(null);
        if (member == null) {
            return;
        }
        if (pointsLogRepository.existsByMemberAndSource(member.getMemberId(), "ORDER_REFUND", sourceId)) {
            return;
        }
        // P2-11：累计消费按**净额**回收（全额退款后归零）。
        // 有意不重算等级：等级只升不降（2026-11-12 产品拍板）——消费额回落不降级，
        // 否则用户会因一次退款掉档；权益成本由赠品/优惠券侧的预算闸兜。
        rollbackSpentQuietly(member, refundAmountCents);

        // P2-10：用**发放时**倍率扣回，不用当前等级倍率。
        // 「按下单时的 1.0 倍发了 100 分 → 升级到 2.0 倍后全额退款」若按当前倍率要扣 200 分，
        // 多扣的 100 分是用户从没拿到的。历史 EARN 行没有该列（null）⇒ 回落当前倍率（旧行为）。
        BigDecimal rate = pointsLogRepository.findOrderEarn(member.getMemberId(), orderId)
                .map(MemberPointsLog::getEarnRate)
                .orElse(null);
        if (rate == null) {
            MemberLevelRule rule = levelRuleRepository.findByLevelCode(member.getMemberLevel()).orElse(null);
            rate = rule != null && rule.getPointsRate() != null
                    ? rule.getPointsRate()
                    : BigDecimal.ONE;
        }
        int clawback = rate.multiply(BigDecimal.valueOf(refundAmountCents, 2))
                .setScale(0, RoundingMode.DOWN).intValue();
        if (clawback <= 0) {
            // R21-5（P2）：落 0 值 ORDER_REFUND 流水作幂等凭据。rollbackSpentQuietly 已扣 total_spent，
            // 不落行则同一退款键重放时 existsByMemberAndSource 恒 false，会反复扣减 total_spent 至归零
            // （对照 earnPoints 落 0 分防重复累加；明细列表按 points<>0 过滤，消费者看不到这行）。
            pointsLogRepository.save(clawbackLog(member, 0, sourceId, "退款扣回积分（无可扣积分）"));
            return;
        }
        int available = nz(member.getAvailablePoints());
        PointsClawbackMath.ClawbackPlan plan = PointsClawbackMath.planClawback(clawback, available);
        int actual = plan.actualDeduct();
        // V621 封堵套现：先冻结该单积分兑出的未用券，冻结券积分成本抵偿不足额；
        // 仍不足记 pending 待扣（后续得积分先抵），不再像旧实现直接丢弃不足部分。
        int freezeCredit = 0;
        if (plan.shortfall() > 0) {
            if (pointsClawbackGuardService == null) {
                // V621 fail-closed：守卫未装配时不得跳过未用券冻结放行扣回（与 CsMoneyGuardService 同口径）
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                        "积分扣回守卫未装配，拒绝退款扣回");
            }
            freezeCredit = pointsClawbackGuardService
                    .freezeUnusedRedeemCouponsFromOrder(member.getMemberId(), orderId);
        }
        int newPending = PointsClawbackMath.pendingAfterFreezeCredit(plan.shortfall(), freezeCredit);
        if (newPending > 0) {
            member.setPendingClawbackPoints(nz(member.getPendingClawbackPoints()) + newPending);
        }
        // 扣回是「消耗」而非「撤销发放」：total 只增不减，漏归 used 会破 POINTS_IDENTITY 恒等式（CB-058）
        member.setAvailablePoints(available - actual);
        member.setUsedPoints(nz(member.getUsedPoints()) + actual);
        member.setUpdatedAt(Instant.now());
        memberRepository.save(member);

        // actual 可为 0：0 值行仍是 ORDER_REFUND 幂等凭据（防重放重复扣 total_spent/重复记待扣）
        pointsLogRepository.save(clawbackLog(member, -actual, sourceId,
                newPending > 0 ? "退款扣回积分（不足部分记待扣）" : "退款扣回积分"));
        // V618（C12）：扣回优先冲原订单批次，不足 FIFO 冲其余，防到期时对同一批积分再扣一次
        if (pointsLotService != null && actual > 0) {
            pointsLotService.consumeForOrderClawback(member.getMemberId(), actual, orderId);
        }
        log.info("points clawback memberId={} order={} refund={} points={} shortfall={} freezeCredit={} newPending={}",
                member.getMemberId(), orderId, refundAmountCents, actual,
                plan.shortfall(), freezeCredit, newPending);
    }

    /** 退款扣回积分流水（points 可 0：0 值行是 ORDER_REFUND 幂等凭据，不进消费者明细）。 */
    private MemberPointsLog clawbackLog(Member member, int points, String sourceId, String description) {
        MemberPointsLog entry = new MemberPointsLog();
        entry.setMemberId(member.getMemberId());
        entry.setPoints(points);
        entry.setPointsType("USE");
        entry.setSourceType("ORDER_REFUND");
        entry.setSourceId(sourceId);
        entry.setDescription(description);
        return entry;
    }

    /**
     * 退款回收累计消费（净额口径，R20-11）。
     *
     * <p>旧实现 {@code total_spent} 只增不减：买满升级后全额退款，消费额与等级都留在原地，
     * 会员权益等于白拿（也是刷单升级的入口）。这里按退款金额扣回，并夹到 0
     * （历史数据/跨期退款可能比当前记账值还大，负数会污染等级判定与后台展示）。
     *
     * <p>⛔ **不重算等级**：等级只升不降（2026-11-12 产品拍板）。{@code applyLevelIfChanged}
     * 在这里会把用户降档，故故意不调用 —— 与「删数据要重启验一次」同理，这是一处
     * 按字面看像漏了、实际是刻意跳过的分支。
     */
    private void rollbackSpentQuietly(Member member, int refundAmountCents) {
        // CONCURRENCY: 唯一调用链在 runWithMemberUserLock(userId)（Redis 分布式锁）内，
        // 且入口已 findByUserIdForUpdate 行锁（doClawbackPointsOnRefund）⇒ member 实体读改写串行化；
        // user_info 腿为条件 UPDATE（GREATEST(0,…) 原子钳 0）；重复退款由 points_log ORDER_REFUND
        // 唯一索引幂等闸挡在调用方（同源 earnPoints）。
        if (refundAmountCents <= 0) {
            return;
        }
        BigDecimal spent = member.getTotalSpent() == null ? BigDecimal.ZERO : member.getTotalSpent();
        BigDecimal next = spent.subtract(BigDecimal.valueOf(refundAmountCents, 2));
        if (next.signum() < 0) {
            next = BigDecimal.ZERO;
        }
        member.setTotalSpent(next);
        member.setUpdatedAt(Instant.now());
        memberRepository.save(member);
        // P1-7 双写的对称腿：退款回退 member.total_spent 的同时，必须同步回退
        // user_info.total_spent_cents（同夹 0 语义，见 mapper GREATEST）——
        // 否则两套真相在第一笔退款后就漂移（生产实测巡检 MEMBER_TOTAL_SPENT FAIL
        // 850 vs 1150，2026-12-07 审计轮）。同处一个幂等闸内（ORDER_REFUND 流水）。
        if (member.getUserId() != null) {
            userInfoMapper.addTotalSpentCents(member.getUserId(), -refundAmountCents);
        }
        log.info("member spent rolled back memberId={} refund={} spent={}",
                member.getMemberId(), refundAmountCents, next);
    }

    private static int nz(Integer v) {
        return v == null ? 0 : v;
    }

    /**
     * 实际返分倍率（与 earnPoints 同口径）：按权益等级查规则行，不限 status——
     * 存量会员所在档被停用后 earnPoints 仍按该行倍率发分，摘要展示必须与实际一致，
     * 不能只在 ACTIVE 列表里找、找不到就假报 1 倍。
     */
    public BigDecimal benefitPointsRate(Member member) {
        MemberLevelRule rule = levelRuleRepository.findByLevelCode(effectiveBenefitLevel(member))
                .orElse(null);
        return rule != null && rule.getPointsRate() != null ? rule.getPointsRate() : BigDecimal.ONE;
    }

    public List<MemberLevelRuleDto> levelRulesActive() {
        return levelRuleRepository.findByStatusOrderBySortorderAsc("ACTIVE").stream()
                .map(r -> new MemberLevelRuleDto(
                        r.getId(),
                        r.getLevelCode(),
                        r.getLevelName(),
                        r.getMinSpent(),
                        r.getMaxSpent(),
                        r.getMinPoints() != null ? r.getMinPoints() : 0,
                        r.getPointsRate() != null ? r.getPointsRate() : java.math.BigDecimal.ONE,
                        r.getPriceDiscountPct() != null ? r.getPriceDiscountPct() : java.math.BigDecimal.ZERO,
                        r.getSortorder() != null ? r.getSortorder() : 0,
                        r.getStatus()))
                .toList();
    }

    /**
     * 会员价：按等级 {@code priceDiscountPct} 打折（如 5 → 95 折）。无会员/0 折返回原价。
     */
    @Transactional(readOnly = true)
    public int applyMemberPriceDiscount(Long userId, int unitPriceCents) {
        if (userId == null || unitPriceCents <= 0) {
            return Math.max(0, unitPriceCents);
        }
        Member member = memberRepository.findByUserId(userId).orElse(null);
        if (member == null || member.getMemberLevel() == null) {
            return unitPriceCents;
        }
        // V607：会员价按实际权益等级（冻结期为 benefit_level），防退款后继续享高档价
        MemberLevelRule rule = levelRuleRepository.findByLevelCode(effectiveBenefitLevel(member)).orElse(null);
        if (rule == null || rule.getPriceDiscountPct() == null
                || rule.getPriceDiscountPct().compareTo(BigDecimal.ZERO) <= 0) {
            return unitPriceCents;
        }
        BigDecimal pct = rule.getPriceDiscountPct().min(new BigDecimal("90"));
        BigDecimal factor = BigDecimal.ONE.subtract(pct.divide(new BigDecimal("100"), 4, RoundingMode.HALF_UP));
        int discounted = BigDecimal.valueOf(unitPriceCents).multiply(factor)
                .setScale(0, RoundingMode.HALF_UP).intValue();
        return Math.max(0, Math.min(unitPriceCents, discounted));
    }

    static String memberUserLockKey(long userId) {
        return "member:user:" + userId;
    }

    private <T> T runWithMemberUserLock(long userId, java.util.function.Supplier<T> action) {
        if (!distributedLockService.tryLock(memberUserLockKey(userId), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "会员处理中，请稍后重试");
        }
        try {
            return action.get();
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            distributedLockService.unlock(memberUserLockKey(userId));
        }
    }
}
