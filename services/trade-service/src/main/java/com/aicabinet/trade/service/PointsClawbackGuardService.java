package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.PointsRedeemLotAllocation;
import com.aicabinet.trade.domain.UserCoupon;
import com.aicabinet.trade.mapper.PointsRedeemLotAllocationMapper;
import com.aicabinet.trade.mapper.UserCouponMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * V621：原单退款时冻结「该单积分兑换出的未用券」，封堵买单赚分→兑券→退单套现。
 *
 * <p>溯源靠 {@code points_redeem_lot_allocation.lot_source_ref}=原订单号（V621 后兑换才有溯源行；
 * 存量兑换无溯源，只能靠待扣兜底）。冻结用 CAS（UNUSED→FROZEN）：已核销券不动（价值已实现，
 * 由待扣追回）、已过期券不动（退分路径按原到期日处理）。FROZEN 后核销/选券只认 UNUSED 自动不可用，
 * 过期退分 CAS 只认 EXPIRED 故不会退分再铸。
 *
 * <p>调用方须持会员行锁并在同一事务内（MemberService 退款扣回），冻结与待扣记账同成同败。
 * 冻结券的 points_cost 全额计入抵偿（券整张作废，用户损失整张券），抵偿封顶于追回不足额，
 * 避免「冻券 + 全额待扣」双重处罚；部分退款也整张冻结是已知粗粒度（见汇报风险）。
 */
@Service
public class PointsClawbackGuardService {

    private static final Logger log = LoggerFactory.getLogger(PointsClawbackGuardService.class);

    private final PointsRedeemLotAllocationMapper allocationRepository;
    private final UserCouponMapper userCouponRepository;

    public PointsClawbackGuardService(PointsRedeemLotAllocationMapper allocationRepository,
                                      UserCouponMapper userCouponRepository) {
        this.allocationRepository = allocationRepository;
        this.userCouponRepository = userCouponRepository;
    }

    /**
     * 冻结该会员由原订单积分兑出的全部未用券。
     *
     * @return 被冻结券的 points_cost 合计（调用方封顶抵偿追回不足额）
     */
    public int freezeUnusedRedeemCouponsFromOrder(Long memberId, String orderId) {
        if (memberId == null || orderId == null || orderId.isBlank()) {
            return 0;
        }
        List<PointsRedeemLotAllocation> allocations =
                allocationRepository.findByMemberAndLotSourceRef(memberId, orderId);
        Set<Long> couponIds = new LinkedHashSet<>();
        java.util.Map<Long, Integer> allocationPointsByCoupon = new java.util.HashMap<>();
        for (PointsRedeemLotAllocation a : allocations) {
            if (a.getCouponId() != null) {
                couponIds.add(a.getCouponId());
                allocationPointsByCoupon.merge(a.getCouponId(),
                        Math.max(0, a.getPoints()), Integer::sum);
            }
        }
        int credit = 0;
        Instant now = Instant.now();
        for (Long couponId : couponIds) {
            UserCoupon uc = userCouponRepository.selectById(couponId);
            if (uc == null || !"UNUSED".equalsIgnoreCase(uc.getStatus())) {
                continue;
            }
            int rows = userCouponRepository.update(null, Wrappers.<UserCoupon>lambdaUpdate()
                    .eq(UserCoupon::getCouponId, couponId)
                    .eq(UserCoupon::getStatus, "UNUSED")
                    .set(UserCoupon::getStatus, "FROZEN")
                    .set(UserCoupon::getFrozenAt, now)
                    .set(UserCoupon::getFrozenSourceOrderId, orderId));
            if (rows > 0) {
                // points_cost 存量为空时按溯源行合计抵偿：券已整张冻结作废，抵偿记 0
                // 会变成「冻券 + 全额待扣」双重处罚
                int cost = uc.getPointsCost() == null ? 0 : Math.max(0, uc.getPointsCost());
                credit += cost > 0 ? cost
                        : allocationPointsByCoupon.getOrDefault(couponId, 0);
                log.info("redeem coupon frozen on order refund couponId={} memberId={} order={} pointsCost={}",
                        couponId, memberId, orderId, uc.getPointsCost());
            }
        }
        return credit;
    }
}
