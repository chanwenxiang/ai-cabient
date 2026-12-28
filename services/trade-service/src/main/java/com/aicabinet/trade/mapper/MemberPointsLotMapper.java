package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.MemberPointsLot;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.time.Instant;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;

/** V618（C12）：积分批次账 mapper。FIFO 顺序 = 到期日升序（不过期批次最后）、创建时间升序。 */
@Mapper
public interface MemberPointsLotMapper extends BaseTradeMapper<MemberPointsLot> {

    /** 某会员全部有剩余的批次（FIFO 顺序），消费扣减/对账用。 */
    default List<MemberPointsLot> findRemainingByMemberId(Long memberId) {
        return selectList(Wrappers.<MemberPointsLot>lambdaQuery()
                .eq(MemberPointsLot::getMemberId, memberId)
                .gt(MemberPointsLot::getRemainingPoints, 0)
                .orderByAsc(MemberPointsLot::getExpireAt)
                .orderByAsc(MemberPointsLot::getCreatedAt)
                .orderByAsc(MemberPointsLot::getLotId));
    }

    /** 已到期且仍有剩余的批次（过期结转候选）。 */
    default List<MemberPointsLot> findDueLots(Instant now, int limit) {
        return selectList(Wrappers.<MemberPointsLot>lambdaQuery()
                .gt(MemberPointsLot::getRemainingPoints, 0)
                .isNotNull(MemberPointsLot::getExpireAt)
                .le(MemberPointsLot::getExpireAt, now)
                .orderByAsc(MemberPointsLot::getExpireAt)
                .orderByAsc(MemberPointsLot::getLotId)
                .last("LIMIT " + Math.max(1, Math.min(limit, 2000))));
    }

    /**
     * 临期提醒定向 CAS：只写 reminded_at/updated_at，且仅当未提醒且仍有剩余。
     * 禁全字段 save——扫描快照的 remaining_points 在通知期间被消费冲减后，
     * save 会把旧剩余整行写回，等于凭空恢复已花积分。
     *
     * @return 1=已标记；0=已被提醒或剩余已清零
     */
    default int markExpiryRemindedIfRemaining(Long lotId, Instant at) {
        if (lotId == null) {
            return 0;
        }
        return update(
                null,
                Wrappers.<MemberPointsLot>lambdaUpdate()
                        .eq(MemberPointsLot::getLotId, lotId)
                        .isNull(MemberPointsLot::getRemindedAt)
                        .gt(MemberPointsLot::getRemainingPoints, 0)
                        .set(MemberPointsLot::getRemindedAt, at)
                        .set(MemberPointsLot::getUpdatedAt, at));
    }

    /** 临期且未提醒、仍有剩余的批次（提醒候选；金额按 remaining 如实报）。 */
    default List<MemberPointsLot> findExpiringBetween(Instant from, Instant to) {
        return selectList(Wrappers.<MemberPointsLot>lambdaQuery()
                .gt(MemberPointsLot::getRemainingPoints, 0)
                .isNull(MemberPointsLot::getRemindedAt)
                .ge(MemberPointsLot::getExpireAt, from)
                .lt(MemberPointsLot::getExpireAt, to)
                .orderByAsc(MemberPointsLot::getExpireAt)
                .orderByAsc(MemberPointsLot::getLotId)
                // 有界扫描（与 findDueLots 同口径）：已提醒的标记后退出候选，下一轮继续推进
                .last("LIMIT 2000"));
    }
}
