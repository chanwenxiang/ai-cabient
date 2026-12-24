package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.Member;
import com.aicabinet.trade.domain.MemberPointsLot;
import com.aicabinet.trade.mapper.MemberPointsLotMapper;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * V618（C12）：积分批次账服务——获得建批次、消费 FIFO 扣批次、过期只扣到期批次。
 *
 * <p>调用方须已持有会员行锁 / 会员维度分布式锁（与既有积分增减同串行化口径），
 * 本服务只做批次行读改写，不单独开事务（加入调用方事务，保证余额与批次同成同败）。
 *
 * <p>对账兜底 {@link #reconcile(Member)}：仍有未接入批次账的积分增减路径时，
 * Σremaining 与 available 会漂移。过期/提醒/消费前先对账——批次多于余额视为
 * 已被旁路消费，按 FIFO（最早到期先）冲减；批次少于余额视为旁路获得，
 * 补记不过期批次（来源不明不臆造到期日，宁可不过期也不多扣用户）。
 */
@Service
public class PointsLotService {

    private static final Logger log = LoggerFactory.getLogger(PointsLotService.class);

    private final MemberPointsLotMapper lotRepository;

    public PointsLotService(MemberPointsLotMapper lotRepository) {
        this.lotRepository = lotRepository;
    }

    /** 获得积分建批次。points&lt;=0 不建。 */
    public MemberPointsLot earn(Long memberId, int points, String sourceType, String sourceRef,
                                Long sourceLogId, Instant expireAt) {
        if (memberId == null || points <= 0) {
            return null;
        }
        MemberPointsLot lot = new MemberPointsLot();
        lot.setMemberId(memberId);
        lot.setEarnedPoints(points);
        lot.setRemainingPoints(points);
        lot.setSourceType(sourceType);
        lot.setSourceRef(sourceRef);
        lot.setSourceLogId(sourceLogId);
        lot.setExpireAt(expireAt);
        lot.setExpiredPoints(0);
        Instant now = Instant.now();
        lot.setCreatedAt(now);
        lot.setUpdatedAt(now);
        lotRepository.save(lot);
        return lot;
    }

    /**
     * 消费 FIFO 扣批次：最早到期先扣（不过期批次最后）。
     *
     * @return 实际从批次扣掉的量（批次不足时小于 points，差额由对账补记后下次收敛；
     *         调用方余额扣减不受影响）
     */
    public int consumeFifo(Long memberId, int points) {
        return consume(memberId, points, null).stream().mapToInt(LotAllocation::points).sum();
    }

    /** V621：兑换消费并返回实际扣的批次明细（溯源退分原到期日/原单冻结）。 */
    public java.util.List<LotAllocation> consumeFifoAllocations(Long memberId, int points) {
        return consume(memberId, points, null);
    }

    /** V621：一次批次扣减明细。 */
    public record LotAllocation(Long lotId, int points, Instant expireAt, String sourceRef) {}

    /**
     * 退款扣回：优先扣原订单获得批次（sourceRef=订单号），不足部分再 FIFO 扣其余批次——
     * 扣回的是「这单赚的积分」，不该先吃掉更早到期但与本单无关的批次后又让本单批次到期再扣一次。
     */
    public int consumeForOrderClawback(Long memberId, int points, String orderId) {
        return consume(memberId, points, orderId).stream().mapToInt(LotAllocation::points).sum();
    }

    private java.util.List<LotAllocation> consume(Long memberId, int points, String preferredSourceRef) {
        if (memberId == null || points <= 0) {
            return java.util.List.of();
        }
        java.util.List<LotAllocation> allocations = new ArrayList<>();
        List<MemberPointsLot> lots = new ArrayList<>(lotRepository.findRemainingByMemberId(memberId));
        lots.sort(fifoComparator());
        if (preferredSourceRef != null && !preferredSourceRef.isBlank()) {
            // 稳定排序：原订单批次提到最前，其余保持 FIFO
            lots.sort(Comparator.comparingInt(
                    lot -> preferredSourceRef.equals(lot.getSourceRef()) ? 0 : 1));
        }
        int remainingToConsume = points;
        Instant now = Instant.now();
        for (MemberPointsLot lot : lots) {
            if (remainingToConsume <= 0) {
                break;
            }
            int take = Math.min(Math.max(0, lot.getRemainingPoints()), remainingToConsume);
            if (take <= 0) {
                continue;
            }
            lot.setRemainingPoints(lot.getRemainingPoints() - take);
            lot.setUpdatedAt(now);
            lotRepository.save(lot);
            allocations.add(new LotAllocation(lot.getLotId(), take, lot.getExpireAt(), lot.getSourceRef()));
            remainingToConsume -= take;
        }
        int consumed = points - remainingToConsume;
        if (remainingToConsume > 0) {
            log.warn("points lot consume shortfall memberId={} points={} consumed={} (reconcile will backfill)",
                    memberId, points, consumed);
        }
        return allocations;
    }

    /**
     * 对账：使 Σremaining = member.available_points。
     * 批次多 → FIFO 冲减（视为旁路消费已发生）；批次少 → 补记不过期批次。
     * 调用方须持会员行锁，且 member.available_points 为当前真值。
     */
    public void reconcile(Member member) {
        if (member == null || member.getMemberId() == null) {
            return;
        }
        int available = Math.max(0, member.getAvailablePoints() == null ? 0 : member.getAvailablePoints());
        List<MemberPointsLot> lots = new ArrayList<>(lotRepository.findRemainingByMemberId(member.getMemberId()));
        lots.sort(fifoComparator());
        int sum = lots.stream().mapToInt(l -> Math.max(0, l.getRemainingPoints())).sum();
        if (sum > available) {
            int excess = sum - available;
            Instant now = Instant.now();
            for (MemberPointsLot lot : lots) {
                if (excess <= 0) {
                    break;
                }
                int take = Math.min(Math.max(0, lot.getRemainingPoints()), excess);
                lot.setRemainingPoints(lot.getRemainingPoints() - take);
                lot.setUpdatedAt(now);
                lotRepository.save(lot);
                excess -= take;
            }
            log.info("points lot reconcile trim memberId={} excess={}", member.getMemberId(), sum - available);
        } else if (sum < available) {
            earn(member.getMemberId(), available - sum, "RECONCILE", null, null, null);
            log.info("points lot reconcile backfill memberId={} points={}",
                    member.getMemberId(), available - sum);
        }
    }

    /** FIFO：到期日升序（NULL 不过期最后），其次创建时间、批次 id。 */
    static Comparator<MemberPointsLot> fifoComparator() {
        return Comparator
                .comparing(MemberPointsLot::getExpireAt,
                        Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(MemberPointsLot::getCreatedAt,
                        Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(MemberPointsLot::getLotId,
                        Comparator.nullsLast(Comparator.naturalOrder()));
    }
}
