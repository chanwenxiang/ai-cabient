package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.Member;
import com.aicabinet.trade.domain.MemberPointsLog;
import com.aicabinet.trade.domain.UserCoupon;
import com.aicabinet.trade.mapper.MemberMapper;
import com.aicabinet.trade.mapper.MemberPointsLogMapper;
import com.aicabinet.trade.mapper.UserCouponMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

/**
 * V607：积分兑换券过期未用 ⇒ 退回兑换积分。
 *
 * <p>口径：只退「兑换时实际扣的积分」({@code user_coupon.points_cost}，发券时登记)，
 * 券已核销（USED）不退；全额退款后因过期未恢复而翻 EXPIRED 的兑换券同样退
 * （用户既没享受到券、订单也全退，积分不应双失）。
 *
 * <p>幂等三层：① {@code claimPointsRefund} CAS 把 points_refunded_at 从 NULL 翻走，
 * 只有翻成功的那次加分；② points_log 以 (member, REDEEM_REFUND, COUPON:<couponId>)
 * 查存；③ 会员行锁串行化余额读改写。重复调度/并发/afterCommit 重放都不会重复退分。
 *
 * <p>触发：CouponService 全额退款过期分支 afterCommit 立即退 + PointsExpiryScheduler
 * 周期扫描兜底（券日批翻 EXPIRED 的普通过期走扫描）。
 *
 * <p>会员行不存在（注销/数据缺失）时积分无处可退：认领与异常卡同事务落库，
 * 认领使该券退出扫描候选（不堵整批），异常卡作为待人工补偿标记留痕；
 * 建卡失败则整事务回滚、认领撤销，下一轮扫描重试——绝不出现
 * 「认领已落、无标记、积分永久丢失」。
 */
@Service
public class PointsCouponRefundService {

    private static final Logger log = LoggerFactory.getLogger(PointsCouponRefundService.class);

    private final UserCouponMapper userCouponRepository;
    private final MemberMapper memberRepository;
    private final MemberPointsLogMapper pointsLogRepository;
    /** 经 Spring 代理调用本类 @Transactional 方法，避免自调用失效。 */
    private final PointsCouponRefundService self;

    /** V618（C12）：积分批次账（可选 setter 注入，避免改构造器签名）。 */
    private PointsLotService pointsLotService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setPointsLotService(PointsLotService pointsLotService) {
        this.pointsLotService = pointsLotService;
    }

    /** V621：兑换批次溯源（可选 setter 注入同上）。 */
    private com.aicabinet.trade.mapper.PointsRedeemLotAllocationMapper allocationRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAllocationRepository(
            com.aicabinet.trade.mapper.PointsRedeemLotAllocationMapper allocationRepository) {
        this.allocationRepository = allocationRepository;
    }

    /** 会员缺失时建异常卡作待补偿标记（可选 setter 注入同上，避免改构造器签名）。 */
    private OpsExceptionService opsExceptionService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setOpsExceptionService(OpsExceptionService opsExceptionService) {
        this.opsExceptionService = opsExceptionService;
    }

    public PointsCouponRefundService(UserCouponMapper userCouponRepository,
                                     MemberMapper memberRepository,
                                     MemberPointsLogMapper pointsLogRepository,
                                     @Lazy PointsCouponRefundService self) {
        this.userCouponRepository = userCouponRepository;
        this.memberRepository = memberRepository;
        this.pointsLogRepository = pointsLogRepository;
        this.self = self;
    }

    /** 扫描已过期未退分的兑换券并逐张退（单张失败不影响其余，下一轮扫描重试）。 */
    public int refundExpiredCouponPoints(int limit) {
        return refundExpiredCouponPointsWithOutcome(limit)[0];
    }

    /**
     * 同批扫描但返回 [退分数, 异常失败数]：供 PointsExpiryScheduler R19-B 汇总失败数记台账 FAILED，
     * 避免逐张 catch 吞异常后任务台账恒 SUCCESS（会员缺失已走异常卡补偿返回 false，属跳过非异常失败）。
     */
    public int[] refundExpiredCouponPointsWithOutcome(int limit) {
        List<UserCoupon> candidates = userCouponRepository.findExpiredPointsRefundCandidates(limit);
        int refunded = 0;
        int failed = 0;
        for (UserCoupon uc : candidates) {
            try {
                if (self.refundForExpiredCoupon(uc.getCouponId())) {
                    refunded++;
                }
            } catch (Exception e) {
                failed++;
                log.error("points refund for expired coupon failed couponId={}", uc.getCouponId(), e);
            }
        }
        if (refunded > 0) {
            log.info("points refunded for {} expired redeem coupons", refunded);
        }
        return new int[]{refunded, failed};
    }

    /**
     * 单张退分事务体：CAS 认领与加分、流水同事务，要么全成要么全回滚
     * （回滚后 points_refunded_at 仍为 NULL，扫描可重试）。
     *
     * @return true = 本次实际退了分；false = 非兑换券/未过期/已退过（幂等跳过），
     *         或会员不存在已建异常卡待人工补偿（未实际退分，不计入扫描退分张数）
     */
    @Transactional
    public boolean refundForExpiredCoupon(Long couponId) {
        if (couponId == null) {
            return false;
        }
        UserCoupon uc = userCouponRepository.findById(couponId).orElse(null);
        if (uc == null || uc.getUserId() == null
                || uc.getPointsCost() == null || uc.getPointsCost() <= 0
                || uc.getPointsRefundedAt() != null
                || !"EXPIRED".equalsIgnoreCase(uc.getStatus())) {
            return false;
        }
        int cost = uc.getPointsCost();
        if (userCouponRepository.claimPointsRefund(couponId, Instant.now()) <= 0) {
            return false;
        }
        Member member = memberRepository.findByUserIdForUpdate(uc.getUserId()).orElse(null);
        if (member == null) {
            // 会员行不存在（注销/数据缺失）：积分无处可退。认领已落且扫描靠
            // points_refunded_at 判已退——若直接返回，积分永久丢失且无任何标记。
            // 改为同事务建异常卡作待人工补偿标记：认领+建卡原子提交，该券退出
            // 扫描候选不堵整批，运营按卡面指引补建会员后清认领重扫、或人工补分后关卡。
            // 建卡不可用/失败则抛错回滚整事务（含认领），扫描下一轮重试，绝不静默丢分。
            if (opsExceptionService == null) {
                throw new IllegalStateException(
                        "member absent and ops exception service unavailable, "
                                + "rolling back points refund claim couponId=" + couponId);
            }
            // refs 全空：ops_exception.user_id 有真实外键，用户可能已注销，塞 userId 会 FK 违例；
            // 去重只靠 dedupScope（同券只建一张未关闭卡），userId/积分写进 detail 供人工核对。
            opsExceptionService.report(
                    "POINTS_REFUND_MEMBER_ABSENT", "HIGH",
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(null, null, null, null),
                    "COUPON:" + couponId,
                    "兑换券过期退积分失败：会员不存在待人工补偿",
                    "couponId=" + couponId + " userId=" + uc.getUserId() + " points=" + cost
                            + "。会员行不存在（注销/数据缺失），积分未退回、认领标记已落。"
                            + "处置：补建/恢复会员后将 user_coupon.points_refunded_at 置 NULL "
                            + "并关闭本卡，扫描将自动退分；或人工补分后直接关闭本卡"
                            + "（勿再清认领标记，防重复退分）。");
            log.warn("points refund pending manual compensation, member absent "
                            + "userId={} couponId={} points={}",
                    uc.getUserId(), couponId, cost);
            return false;
        }
        String sourceId = "COUPON:" + couponId;
        if (pointsLogRepository.existsByMemberAndSource(member.getMemberId(), "REDEEM_REFUND", sourceId)) {
            return true;
        }
        // V621：退分先抵待扣（与得积分同口径），净额才进 available；
        // 兑换时 available-cost / used+cost，逆转后抵扣量仍归 used，保 POINTS_IDENTITY 恒等式
        int offset = PointsClawbackMath.offsetOnEarn(nz(member.getPendingClawbackPoints()), cost);
        member.setPendingClawbackPoints(nz(member.getPendingClawbackPoints()) - offset);
        member.setAvailablePoints(nz(member.getAvailablePoints()) + cost - offset);
        member.setUsedPoints(Math.max(0, nz(member.getUsedPoints()) - cost + offset));
        member.setUpdatedAt(Instant.now());
        memberRepository.save(member);

        // V621：原批次到期日（溯源行）；无溯源的存量兑换回落「发券时点+365天」
        // （订单返分有效期口径），不再 expireAt=null 永久积分。已过原到期日的退分
        // 建批次后由过期扫描结转，不续命。
        java.util.List<com.aicabinet.trade.domain.PointsRedeemLotAllocation> allocations =
                allocationRepository == null ? java.util.List.of()
                        : allocationRepository.findByCouponId(couponId);
        Instant fallbackExpireAt = (uc.getReceivedAt() != null ? uc.getReceivedAt()
                : uc.getCreatedAt() != null ? uc.getCreatedAt() : Instant.now())
                .plus(365, java.time.temporal.ChronoUnit.DAYS);
        Instant logExpireAt = allocations.isEmpty() ? fallbackExpireAt
                : allocations.stream().map(com.aicabinet.trade.domain.PointsRedeemLotAllocation::getLotExpireAt)
                        .filter(java.util.Objects::nonNull).min(Instant::compareTo).orElse(null);

        MemberPointsLog entry = new MemberPointsLog();
        entry.setMemberId(member.getMemberId());
        entry.setPoints(cost);
        entry.setPointsType("EARN");
        entry.setSourceType("REDEEM_REFUND");
        entry.setSourceId(sourceId);
        entry.setDescription("兑换券过期退回积分");
        entry.setExpireAt(logExpireAt);
        pointsLogRepository.save(entry);
        if (pointsLotService != null) {
            if (allocations.isEmpty()) {
                pointsLotService.earn(member.getMemberId(), cost, "REDEEM_REFUND", sourceId,
                        entry.getId(), fallbackExpireAt);
            } else {
                int allocated = 0;
                for (com.aicabinet.trade.domain.PointsRedeemLotAllocation a : allocations) {
                    // 溯源合计超过实际扣分（脏数据）时钳到 cost，批次合计不得超过退回积分
                    int pts = Math.min(Math.max(0, a.getPoints()), cost - allocated);
                    if (pts <= 0) {
                        continue;
                    }
                    pointsLotService.earn(member.getMemberId(), pts, "REDEEM_REFUND",
                            sourceId, null, a.getLotExpireAt());
                    allocated += pts;
                }
                if (allocated < cost) {
                    // 溯源不足（批次漂移期兑换）：差额按回落到期日补建，Σ批次仍等于可用
                    pointsLotService.earn(member.getMemberId(), cost - allocated, "REDEEM_REFUND",
                            sourceId, null, fallbackExpireAt);
                }
            }
            if (offset > 0) {
                pointsLotService.consumeFifo(member.getMemberId(), offset);
            }
        }
        log.info("points refunded for expired coupon couponId={} userId={} points={}",
                couponId, uc.getUserId(), cost);
        return true;
    }

    private static int nz(Integer v) {
        return v == null ? 0 : v;
    }
}
