package com.aicabinet.trade.service;

import com.aicabinet.trade.mapper.CouponDefinitionMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 邀请专用发券出口（营销 2）。
 *
 * <p>两条调用路径（首单后发新人券、首单发邀请人券）都从这里走，只做三件事：按
 * {@code system_code} 找在架券模板 → 发券 → 返回券 id。找不到模板就返回 {@code null}
 * （功能降级，不报错）。
 *
 * <p>🔴 必须是 {@code REQUIRES_NEW}：调用方要么正持有 member 行锁（首单结算），
 * 要么正处在绑定流程里，发券失败（券发完 / 预算不足）**不能**把调用方的事务标记成
 * rollback-only —— 一旦标记，`onOrderPaid` 那条腿会让会员消费统计与积分一起回滚，
 * 变成「钱收了、积分没了」。
 */
@Service
public class InviteCouponIssuer {

    private static final Logger log = LoggerFactory.getLogger(InviteCouponIssuer.class);

    /** 新人券（2026-12-24 起被邀请人首单支付后发，原绑定即发已停）。 */
    public static final String CODE_NEWCOMER = "INVITE_NEWCOMER";
    /** 邀请人奖励券（被邀请人首单支付后发）。 */
    public static final String CODE_INVITER = "INVITE_INVITER";

    public static final String SOURCE_REF_NEWCOMER_PREFIX = "INVITE_NEWCOMER:";
    /** WA-052：邀请人奖励券的 source_ref 前缀，整串为 {@code INVITE_INVITER:<inviteeUserId>}。 */
    public static final String SOURCE_REF_INVITER_PREFIX = "INVITE_INVITER:";

    private final CouponDefinitionMapper definitionRepository;
    private final CouponService couponService;

    public InviteCouponIssuer(CouponDefinitionMapper definitionRepository,
                              CouponService couponService) {
        this.definitionRepository = definitionRepository;
        this.couponService = couponService;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Long issue(Long userId, String systemCode) {
        Long defId = definitionRepository.findActiveIdBySystemCode(systemCode);
        if (defId == null) {
            log.info("invite coupon template missing/inactive code={} userId={}", systemCode, userId);
            return null;
        }
        Long couponId = couponService.issueToUser(null, userId, defId,
                // 幂等命名空间按 systemCode 隔离，避免不同模板共用同一 sourceRef 互相吞券
                // systemCode 本身已是 INVITE_ 前缀（CODE_NEWCOMER="INVITE_NEWCOMER"），勿再拼 INVITE_ 造成双前缀
                systemCode + ":" + userId).couponId();
        log.info("invite coupon issued code={} userId={} couponId={}", systemCode, userId, couponId);
        return couponId;
    }

    /**
     * WA-052：发邀请人奖励券，按「邀请人-被邀请人」对幂等。
     *
     * <p>结构问题（WA-052）：本方法独立事务先提交、外层 {@code member.invite_settled_at}
     * 随外层回滚丢失 ⇒ 同一被邀请人的下一单会再结算一次 = 重复发券。V535 给
     * {@code user_coupon.source_ref} 建局部唯一索引后，同一（邀请人，被邀请人）对只发一张：
     * 命中查重/唯一索引时 {@link CouponService#issueToUser} 返回已有券 id，外层拿它补写
     * {@code invite_settled_at}，终态收敛。</p>
     *
     * @return 券 id（新发或已有）；无在架券模板时返回 {@code null}
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Long issueInviterReward(Long inviterUserId, Long inviteeUserId) {
        Long defId = definitionRepository.findActiveIdBySystemCode(CODE_INVITER);
        if (defId == null) {
            log.info("invite coupon template missing/inactive code={} inviter={}", CODE_INVITER, inviterUserId);
            return null;
        }
        return couponService.issueToUser(null, inviterUserId, defId,
                SOURCE_REF_INVITER_PREFIX + inviteeUserId).couponId();
    }
}
