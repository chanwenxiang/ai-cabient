package com.aicabinet.trade.service;

import com.aicabinet.common.dto.MemberInviteSummaryDto;
import com.aicabinet.trade.domain.Member;
import com.aicabinet.trade.mapper.MemberMapper;
import com.aicabinet.trade.support.InviteCodes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;

/**
 * 会员邀请归因与发奖（营销 2，2026-11-23 用户拍板：新人满 ¥19 减 ¥5、邀请人 ¥5 无门槛）。
 *
 * <p>三个口径（改动前先读这三条）：
 * <ol>
 *   <li><b>只有「零消费记录」能绑</b>：绑定要求 {@code order_count = 0}，否则老用户会被"补录"成新客，
 *       等于给存量用户倒送拉新成本。</li>
 *   <li><b>新人券与邀请人券都在被邀请人首单支付后发</b>（2026-12-24 用户拍板，推翻原「绑定即发」）：
 *       绑定即发可被多账号互邀零成本批量领券；首单后发的新人券实际是二单券，
 *       以拉新成本真实性优先。绑定时另做手机号去重（同一手机号只参与一次）。</li>
 *   <li><b>结算幂等靠 {@code member.invite_settled_at}</b>：支付成功的三条路径
 *       （支付分回调 / 落单结算 / 欠款补缴）都会调 {@code MemberService.onOrderPaid}，
 *       没有这个标记就会重复发券。</li>
 * </ol>
 *
 * <p>⚠️ 未做设备级反作弊：全仓没有设备指纹/同 IP 画像，硬写「同设备 24h 去重」只会得到一个
 * 恒真的判据（看着防了，实际没防）。当前依赖的是「同一 userId 只能绑一次 + 绑定前必须零消费 +
 * 邀请人券只在真实支付后发」三条可验证约束。
 */
@Service
public class MemberInviteService implements FirstOrderInviteSettler {

    private static final Logger log = LoggerFactory.getLogger(MemberInviteService.class);

    /** 邀请活动总开关（2026-11-23 产品下线，默认关；关闭后 bind 直接拒、结算不发券，但已有券不回收）。 */
    public static final String KEY_ENABLED = "marketing.invite.enabled";

    /** 邀请人奖励月上限（张/自然月，Asia/Shanghai）；系统配置可调，默认 20。 */
    public static final String KEY_INVITER_MONTHLY_CAP = "marketing.invite.inviter_monthly_cap";
    public static final int DEFAULT_INVITER_MONTHLY_CAP = 20;

    private final MemberMapper memberRepository;
    private final InviteCouponIssuer couponIssuer;
    private final SystemConfigService systemConfigService;

    /** 手机号去重/月上限计数走 setter 可选注入，保留既有三参构造器与单测夹具；为 null 时跳过对应校验。 */
    private com.aicabinet.trade.mapper.UserInfoMapper userInfoRepository;
    private com.aicabinet.trade.mapper.UserCouponMapper userCouponRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setUserInfoRepository(com.aicabinet.trade.mapper.UserInfoMapper userInfoRepository) {
        this.userInfoRepository = userInfoRepository;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setUserCouponRepository(com.aicabinet.trade.mapper.UserCouponMapper userCouponRepository) {
        this.userCouponRepository = userCouponRepository;
    }

    /** 第二轮审查 #13：注销重注册新人冷却判定，setter 可选注入同上口径；为 null 时跳过。 */
    private NewcomerCooldownService newcomerCooldownService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setNewcomerCooldownService(NewcomerCooldownService newcomerCooldownService) {
        this.newcomerCooldownService = newcomerCooldownService;
    }

    public MemberInviteService(MemberMapper memberRepository,
                               InviteCouponIssuer couponIssuer,
                               SystemConfigService systemConfigService) {
        this.memberRepository = memberRepository;
        this.couponIssuer = couponIssuer;
        this.systemConfigService = systemConfigService;
    }

    // ── 我的邀请 ──────────────────────────────────────────

    /**
     * 我的邀请码 + 邀请进度。存量会员（V501 之前建的）没有码，这里惰性补一个 ——
     * 不用迁移回填：回填要 UPDATE 全表，而这里只在用户真正打开邀请页时才写一行。
     */
    public MemberInviteSummaryDto summary(Long userId) {
        Member me = memberRepository.findByUserId(userId).orElse(null);
        if (me == null) {
            return new MemberInviteSummaryDto(null, 0, 0, enabled());
        }
        return new MemberInviteSummaryDto(
                ensureInviteCode(me),
                (int) memberRepository.countByInvitedBy(userId),
                (int) memberRepository.countSettledByInvitedBy(userId),
                enabled());
    }

    private String ensureInviteCode(Member me) {
        if (me.getInviteCode() != null && !me.getInviteCode().isBlank()) {
            return me.getInviteCode();
        }
        String code = InviteCodes.next(memberRepository::existsInviteCode);
        // 条件更新（invite_code IS NULL）：并发两个请求同时补码时只有一个能写进去，
        // 另一个读回赢家的码，而不是把对方刚写的覆盖掉。
        if (memberRepository.writeInviteCodeIfAbsent(me.getUserId(), code) == 0) {
            return memberRepository.findByUserId(me.getUserId())
                    .map(Member::getInviteCode)
                    .orElse(code);
        }
        return code;
    }

    // ── 绑定 ─────────────────────────────────────────────

    /**
     * 绑定邀请人。**不开事务**：绑定是一条条件 UPDATE（原子），后续发券在
     * {@link InviteCouponIssuer} 的独立事务里；包成一个大事务反而会造成
     * 「券已发、绑定回滚」的窗口。
     */
    public MemberInviteSummaryDto bind(Long userId, String rawCode) {
        if (!enabled()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "邀请活动暂未开启");
        }
        String code = InviteCodes.normalize(rawCode);
        if (code.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请填写邀请码");
        }
        Member me = memberRepository.findByUserId(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "会员信息不存在，请刷新重试"));
        if (me.getInvitedBy() != null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "已绑定过邀请人，不能重复绑定");
        }
        if (me.getOrderCount() != null && me.getOrderCount() > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "已有消费记录，不支持绑定邀请人");
        }
        Member inviter = memberRepository.findByInviteCode(code)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "邀请码无效"));
        if (userId.equals(inviter.getUserId())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不能绑定自己的邀请码");
        }
        assertPhoneNotUsedForInvite(userId);
        // 条件更新把「已绑过 / 刚下了单」的并发情况关在一条 SQL 里，避免「读-判-写」之间的缝隙
        int rows = memberRepository.bindInviter(userId, inviter.getUserId(), Instant.now());
        if (rows == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "绑定失败：状态已变化，请刷新后重试");
        }
        // 2026-12-24 拍板：绑定只记归因、不发新人券；新人券改首单支付后与邀请人券一起发
        // （见 settleInviterReward），堵多账号互邀零成本领券。
        return summary(userId);
    }

    // ── 首单结算 ──────────────────────────────────────────

    /**
     * {@inheritDoc}
     *
     * <p>调用方是 {@code MemberService.onOrderPaid}，此刻外层事务**正持有 member 行锁**；
     * 所以这里只调 {@link InviteCouponIssuer}（独立事务、只写券相关表），绝不碰 member 行。</p>
     *
     * <p>WA-052：发券走 {@link InviteCouponIssuer#issueInviterReward}，按
     * 「邀请人-被邀请人」对幂等（user_coupon.source_ref 查重 + 局部唯一索引兜底）——
     * 外层回滚丢掉 invite_settled_at 后的重放只会拿回已有券 id，不再重复发券。</p>
     */
    @Override
    public Long settleInviterReward(Long inviteeUserId, Long inviterUserId, String orderId) {
        if (!enabled() || inviterUserId == null || inviterUserId.equals(inviteeUserId)) {
            return null;
        }
        // 第二轮审查 #13 纵深防御：绑定处已拦冷却期账号，此处再拦一次——
        // 冷却期内被邀请人不视为新人，新人券与邀请人券都不发。
        if (newcomerCooldownService != null && newcomerCooldownService.isUserInCooldown(inviteeUserId)) {
            log.info("invite settle skipped: invitee in newcomer cooldown invitee={} inviter={}",
                    inviteeUserId, inviterUserId);
            return null;
        }
        // 新人券首单支付后发（幂等键 INVITE_NEWCOMER:<inviteeUserId>，重放只拿回已有券）。
        // 发券失败不阻断邀请人结算：与绑定期旧口径一致，只记 warn。
        try {
            couponIssuer.issue(inviteeUserId, InviteCouponIssuer.CODE_NEWCOMER);
        } catch (Exception e) {
            log.warn("invite newcomer coupon after first order failed invitee={}", inviteeUserId, e);
        }
        if (inviterMonthlyCapReached(inviterUserId)) {
            // 本月已达上限：不发邀请人券且返回 null，外层不写 invite_settled_at，
            // 下月被邀请人再下单时仍可结算（若外层只在首单触发，则本奖励放弃——见交付报告）。
            log.info("invite inviter monthly cap reached inviter={} invitee={}", inviterUserId, inviteeUserId);
            return null;
        }
        Long couponId = couponIssuer.issueInviterReward(inviterUserId, inviteeUserId);
        if (couponId == null) {
            return null;
        }
        log.info("invite reward settled invitee={} inviter={} order={} coupon={}",
                inviteeUserId, inviterUserId, orderId, couponId);
        return couponId;
    }

    /**
     * 手机号去重：领新人权益前必须有手机号，且同一手机号下其他账号未参与过邀请
     * （已绑邀请人或已领新人券）。开门不要求绑手机，只在绑定邀请时校验，不伤转化。
     * user_info.phone_number 由短信登录写入；无手机号说明未走短信登录，拒绝绑定。
     */
    private void assertPhoneNotUsedForInvite(Long userId) {
        if (userInfoRepository == null) {
            return;
        }
        String phone = userInfoRepository.findById(userId)
                .map(com.aicabinet.trade.domain.UserInfo::getPhoneNumber)
                .orElse(null);
        if (phone == null || phone.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请先绑定手机号再参与邀请活动");
        }
        java.util.List<Long> samePhoneUserIds = userInfoRepository.findAllByPhoneNumber(phone.trim()).stream()
                .map(com.aicabinet.trade.domain.UserInfo::getUserId)
                .filter(id -> id != null && !id.equals(userId))
                .toList();
        if (samePhoneUserIds.isEmpty()) {
            return;
        }
        boolean used = memberRepository.findByUserIds(samePhoneUserIds).stream()
                .anyMatch(m -> m.getInvitedBy() != null || m.getInviteeCouponId() != null);
        if (used) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该手机号已参与过邀请活动");
        }
    }

    /**
     * 第二轮审查 #13：注销后冷却期内（默认 180 天）以同一手机号/微信重注册不视为新人，
     * 拒绝绑定邀请人——堵「注销→重注册→再领新人/邀请权益」套利。正常消费不受影响。
     */
    private void assertNotInNewcomerCooldown(Long userId) {
        if (newcomerCooldownService != null && newcomerCooldownService.isUserInCooldown(userId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该账号处于注销重注册冷却期（" + newcomerCooldownService.cooldownDays()
                            + " 天内不视为新人），暂不支持参与邀请活动");
        }
    }

    /** 邀请人本月已领奖励券数是否达上限（按 user_coupon source_ref 前缀 + 自然月起点计数）。 */
    private boolean inviterMonthlyCapReached(Long inviterUserId) {
        if (userCouponRepository == null) {
            return false;
        }
        int cap = systemConfigService.getPositiveLimit(KEY_INVITER_MONTHLY_CAP, DEFAULT_INVITER_MONTHLY_CAP);
        Instant monthStart = java.time.YearMonth.now(java.time.ZoneId.of("Asia/Shanghai"))
                .atDay(1).atStartOfDay(java.time.ZoneId.of("Asia/Shanghai")).toInstant();
        long issued = userCouponRepository.countByUserIdAndSourceRefPrefixSince(
                inviterUserId, InviteCouponIssuer.SOURCE_REF_INVITER_PREFIX, monthStart);
        return issued >= cap;
    }

    private boolean enabled() {
        return systemConfigService.getBoolean(KEY_ENABLED, false);
    }
}
