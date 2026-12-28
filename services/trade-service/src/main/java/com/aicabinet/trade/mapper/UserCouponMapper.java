package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.UserCoupon;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface UserCouponMapper extends BaseTradeMapper<UserCoupon> {

    UserCoupon findByIdForUpdateRaw(@Param("couponId") Long couponId);

    default Optional<UserCoupon> findByIdForUpdate(Long couponId) {
        return Optional.ofNullable(findByIdForUpdateRaw(couponId));
    }

    default List<UserCoupon> findByUserIdAndStatus(Long userId, String status) {
    return selectList(Wrappers.<UserCoupon>lambdaQuery().eq(UserCoupon::getUserId, userId).eq(UserCoupon::getStatus, status));
    }

    default List<UserCoupon> findByUserIdOrderByCreatedAtDesc(Long userId) {
    return selectList(Wrappers.<UserCoupon>lambdaQuery().eq(UserCoupon::getUserId, userId).orderByDesc(UserCoupon::getCreatedAt));
    }

    /**
     * 有界版「我的券」列表（2026-12-10 §21/§24）：原先无上限，券多的用户每次切页签都是整库拉取。
     * 排序与无界版一致（created_at 倒序），只在 SQL 尾部加 LIMIT。
     */
    default List<UserCoupon> findByUserIdOrderByCreatedAtDesc(Long userId, int limit) {
        return selectList(Wrappers.<UserCoupon>lambdaQuery()
                .eq(UserCoupon::getUserId, userId)
                .orderByDesc(UserCoupon::getCreatedAt)
                .last("LIMIT " + Math.max(1, limit)));
    }

    /** 有界版「按库内状态」列表（created_at 倒序 + LIMIT）。 */
    default List<UserCoupon> findByUserIdAndStatusOrderByCreatedAtDesc(Long userId, String status, int limit) {
        return selectList(Wrappers.<UserCoupon>lambdaQuery()
                .eq(UserCoupon::getUserId, userId)
                .eq(UserCoupon::getStatus, status)
                .orderByDesc(UserCoupon::getCreatedAt)
                .last("LIMIT " + Math.max(1, limit)));
    }

    /**
     * 「已过期」页签取数（2026-12-10 §21/§24）：库里 status 只在日批（{@code expireOverdueCoupons}）
     * 或真正用券时翻成 EXPIRED，批没跑时已过期的券仍停在 UNUSED ⇒ 只按库内 EXPIRED 取会漏掉它们。
     *
     * <p>取「库内 EXPIRED ∪ 库内 UNUSED」，有效状态由服务层 {@code effectiveStatus} 收敛
     * （与 {@code useCoupon} / {@code selectBestCoupon} / {@code countAvailable} 同一判据）；
     * 按 expire_at 倒序（最近过期的在前），保证被 LIMIT 截掉的是最久以前过期的那些。
     */
    default List<UserCoupon> findByUserIdAndStatusInOrderByExpireAtDesc(Long userId, List<String> statuses, int limit) {
        return selectList(Wrappers.<UserCoupon>lambdaQuery()
                .eq(UserCoupon::getUserId, userId)
                .in(UserCoupon::getStatus, statuses)
                .orderByDesc(UserCoupon::getExpireAt)
                .last("LIMIT " + Math.max(1, limit)));
    }

    default Optional<UserCoupon> findByCouponCode(String couponCode) {
    return Optional.ofNullable(selectOne(Wrappers.<UserCoupon>lambdaQuery().eq(UserCoupon::getCouponCode, couponCode)));
    }

    default long countByUserIdAndStatus(Long userId, String status) {
    Long c = selectCount(Wrappers.<UserCoupon>lambdaQuery().eq(UserCoupon::getUserId, userId).eq(UserCoupon::getStatus, status));
    return c == null ? 0 : c;
    }

    /**
     * MA-026：真正「可用」的张数＝状态 UNUSED **且未过 expire_at**。
     *
     * <p>不能只看 status：置过期依赖 {@code coupon-expire} 日批（{@code expireOverdueCoupons}），
     * 批没跑（夜间关机、调度停摆）时库里会留着一堆 UNUSED 的过期券，消费者端因此报
     * 「N 张可用 · 结算自动选最优券」，而 {@code selectBestCoupon}/{@code useCoupon}
     * 都按 expire_at 拒绝/排除 ⇒ 提示与结算自相矛盾。读面必须自带 expire 判据。
     */
    default long countUnusedNotExpired(Long userId, Instant now) {
    Long c = selectCount(Wrappers.<UserCoupon>lambdaQuery()
            .eq(UserCoupon::getUserId, userId)
            .eq(UserCoupon::getStatus, "UNUSED")
            .ge(UserCoupon::getExpireAt, now));
    return c == null ? 0 : c;
    }

    /** 过期日批单批上限：积压时分批翻转，避免一次全量载入内存；下一轮调度继续处理。 */
    default List<UserCoupon> findByStatusAndExpireAtBefore(String status, Instant now) {
    return selectList(Wrappers.<UserCoupon>lambdaQuery().eq(UserCoupon::getStatus, status)
            .lt(UserCoupon::getExpireAt, now)
            .orderByAsc(UserCoupon::getExpireAt)
            .last("LIMIT 1000"));
    }

    /** 有效未使用：UNUSED 且未过 expire_at（谓词下推，避免过期券挤占列表 LIMIT）。 */
    default List<UserCoupon> findUnusedNotExpired(Long userId, Instant now, int limit) {
        return selectList(Wrappers.<UserCoupon>lambdaQuery()
                .eq(UserCoupon::getUserId, userId)
                .eq(UserCoupon::getStatus, "UNUSED")
                .and(w -> w.isNull(UserCoupon::getExpireAt).or().ge(UserCoupon::getExpireAt, now))
                .orderByDesc(UserCoupon::getCreatedAt)
                .last("LIMIT " + Math.max(1, limit)));
    }

    /** 有效已过期：库内 EXPIRED ∪ UNUSED 但已过 expire_at（谓词下推，避免可用券挤占 LIMIT）。 */
    default List<UserCoupon> findExpiredEffective(Long userId, Instant now, int limit) {
        return selectList(Wrappers.<UserCoupon>lambdaQuery()
                .eq(UserCoupon::getUserId, userId)
                .and(w -> w.eq(UserCoupon::getStatus, "EXPIRED")
                        .or(o -> o.eq(UserCoupon::getStatus, "UNUSED")
                                .lt(UserCoupon::getExpireAt, now)))
                .orderByDesc(UserCoupon::getExpireAt)
                .last("LIMIT " + Math.max(1, limit)));
    }

    default List<UserCoupon> findByStatusAndExpireAtBetween(String status, Instant from, Instant to) {
        return selectList(Wrappers.<UserCoupon>lambdaQuery()
                .eq(UserCoupon::getStatus, status)
                .isNull(UserCoupon::getRemindedAt)
                .ge(UserCoupon::getExpireAt, from)
                .lt(UserCoupon::getExpireAt, to)
                .orderByAsc(UserCoupon::getExpireAt)
                .last("LIMIT 1000"));
    }

    /**
     * 配额计数（maxIssueCount 判据 + issuedCount 回填）：已撤销（REVOKED）券不占配额，
     * 撤销即回收（第10轮批次3拍板）；过期/已用仍占配额不回收。
     */
    default long countByCouponDefId(Long couponDefId) {
    Long c = selectCount(Wrappers.<UserCoupon>lambdaQuery()
            .eq(UserCoupon::getCouponDefId, couponDefId)
            .ne(UserCoupon::getStatus, "REVOKED"));
    return c == null ? 0 : c;
    }

    /** 限领计数：已撤销券不占限领名额（与配额 countByCouponDefId 同口径），撤销后可重新领取。 */
    default long countByUserIdAndCouponDefId(Long userId, Long couponDefId) {
        Long c = selectCount(Wrappers.<UserCoupon>lambdaQuery()
                .eq(UserCoupon::getUserId, userId)
                .eq(UserCoupon::getCouponDefId, couponDefId)
                .ne(UserCoupon::getStatus, "REVOKED"));
        return c == null ? 0 : c;
    }

    default List<UserCoupon> findByCouponDefId(Long couponDefId) {
        return selectList(Wrappers.<UserCoupon>lambdaQuery().eq(UserCoupon::getCouponDefId, couponDefId));
    }

    default long countByCouponDefIdAndStatus(Long couponDefId, String status) {
        Long c = selectCount(Wrappers.<UserCoupon>lambdaQuery()
                .eq(UserCoupon::getCouponDefId, couponDefId)
                .eq(UserCoupon::getStatus, status));
        return c == null ? 0 : c;
    }

    /**
     * 按券定义聚合「已领取 / 已使用」张数（R20 P2-15）。
     *
     * <p>ROI 表原来对每个券定义跑三次查询（总数、USED 数、全部实例），一个活动挂 5 种券就是 15 次；
     * 这里一条 group-by 收口。调用方仍按「活动 → 其下全部券定义」求和，与旧口径一致。
     *
     * <p>返回列名保持下划线原样（MyBatis 对 {@code Map} 结果不做驼峰转换，与
     * {@code AdPlayEventMapper.aggregatePlacementsSince} 同规矩）。
     */
    @org.apache.ibatis.annotations.Select("""
            <script>
            SELECT coupon_def_id,
                   COUNT(*) AS claimed, -- 发券含已撤销：撤销未用券不得缩小核销率分母
                   COALESCE(SUM(CASE WHEN status = 'USED' THEN 1 ELSE 0 END), 0) AS used
            FROM user_coupon
            WHERE coupon_def_id IN
            <foreach collection="defIds" item="id" open="(" separator="," close=")">#{id}</foreach>
            GROUP BY coupon_def_id
            </script>
            """)
    List<java.util.Map<String, Object>> countGroupByCouponDefIds(
            @Param("defIds") java.util.Collection<Long> defIds);

    default List<UserCoupon> findByOrderIdAndStatus(String orderId, String status) {
        return selectList(Wrappers.<UserCoupon>lambdaQuery()
                .eq(UserCoupon::getOrderId, orderId)
                .eq(UserCoupon::getStatus, status));
    }

    /** WA-052：按「用户 + 来源幂等引用」查已发券（source_ref 非空路径专用）。 */
    /** 邀请人奖励月上限计数：source_ref 前缀 + 领取时间下界。 */
    default long countByUserIdAndSourceRefPrefixSince(Long userId, String sourceRefPrefix, java.time.Instant since) {
        Long c = selectCount(Wrappers.<UserCoupon>lambdaQuery()
                .eq(UserCoupon::getUserId, userId)
                .likeRight(UserCoupon::getSourceRef, sourceRefPrefix)
                .ge(UserCoupon::getCreatedAt, since));
        return c == null ? 0L : c;
    }

    /** 撤销时清幂等引用：撤销券不占配额/限领，同一来源应可重新发放（updateById 跳过 null 须显式 UPDATE）。 */
    @org.apache.ibatis.annotations.Update(
            "UPDATE user_coupon SET source_ref = NULL WHERE coupon_id = #{couponId}")
    int clearSourceRef(@Param("couponId") Long couponId);

    default Optional<UserCoupon> findByUserIdAndSourceRef(Long userId, String sourceRef) {
        return Optional.ofNullable(selectOne(Wrappers.<UserCoupon>lambdaQuery()
                .eq(UserCoupon::getUserId, userId)
                .eq(UserCoupon::getSourceRef, sourceRef)));
    }

    /**
     * WA-052：带 {@code source_ref} 的幂等 INSERT，命中局部唯一索引
     * {@code uk_user_coupon_user_source_ref} 时静默跳过（DO NOTHING）。
     *
     * <p>{@code useGeneratedKeys} 让新插入行回填自增 coupon_id（审计/toDto 需要）；
     * DO NOTHING（rows=0）时无键回填，调用方按返回值 0 回查已有券。</p>
     *
     * @return 1 = 新插入；0 = 已存在同 (user_id, source_ref) 券，调用方回查即可
     */
    @org.apache.ibatis.annotations.Insert("""
            INSERT INTO user_coupon
                (user_id, coupon_def_id, coupon_code, status, received_at, expire_at, source_ref, created_at,
                 snapshot_coupon_name, snapshot_coupon_type, snapshot_denomination_cents,
                 snapshot_min_spend_cents, snapshot_discount_percent, snapshot_validity_days)
            VALUES
                (#{userId}, #{couponDefId}, #{couponCode}, #{status}, NOW(), #{expireAt}, #{sourceRef}, NOW(),
                 #{snapshotCouponName}, #{snapshotCouponType}, #{snapshotDenominationCents},
                 #{snapshotMinSpendCents}, #{snapshotDiscountPercent}, #{snapshotValidityDays})
            ON CONFLICT (user_id, source_ref) WHERE source_ref IS NOT NULL
            DO NOTHING
            """)
    @org.apache.ibatis.annotations.Options(useGeneratedKeys = true, keyProperty = "couponId", keyColumn = "coupon_id")
    int insertWithSourceRefIgnoreConflict(UserCoupon coupon);

    /**
     * 临期提醒定向 CAS：只写 reminded_at，且仅当券仍 UNUSED 且未提醒。
     * 禁全字段 save——扫描快照在通知期间被核销/撤销后，save 会把 USED/REVOKED
     * 状态、used_at/order_id 等旧值整行写回复活已核销券。
     *
     * @return 1=已标记；0=已被核销/撤销/提醒，调用方不得再写
     */
    default int markExpiryRemindedIfUnused(Long couponId, Instant at) {
        if (couponId == null) {
            return 0;
        }
        return update(
                null,
                Wrappers.<UserCoupon>lambdaUpdate()
                        .eq(UserCoupon::getCouponId, couponId)
                        .eq(UserCoupon::getStatus, "UNUSED")
                        .isNull(UserCoupon::getRemindedAt)
                        .set(UserCoupon::getRemindedAt, at));
    }

    /**
     * 将 USED 券原子恢复为 UNUSED（仅当当前仍为 USED 时生效），防并发/重复部分退重复退券。
     *
     * @return 影响行数，0 表示未改（已非 USED 或已被别人恢复）
     */
    default int restoreUsedToUnused(Long couponId) {
        if (couponId == null) {
            return 0;
        }
        return update(
                null,
                Wrappers.<UserCoupon>lambdaUpdate()
                        .eq(UserCoupon::getCouponId, couponId)
                        .eq(UserCoupon::getStatus, "USED")
                        .set(UserCoupon::getStatus, "UNUSED")
                        .set(UserCoupon::getUsedAt, null)
                        .set(UserCoupon::getOrderId, null)
                        .set(UserCoupon::getDeviceId, null)
                        .set(UserCoupon::getDiscountCents, 0));
    }

    /**
     * V607：全额退款时券已过期——USED 直接翻 EXPIRED（不恢复为 UNUSED、不续命）。
     * CAS 只认当前 USED，防并发重复释放预算/重复通知。清订单链接，保留 discount_cents 留档。
     */
    default int expireUsedCoupon(Long couponId) {
        if (couponId == null) {
            return 0;
        }
        return update(
                null,
                Wrappers.<UserCoupon>lambdaUpdate()
                        .eq(UserCoupon::getCouponId, couponId)
                        .eq(UserCoupon::getStatus, "USED")
                        .set(UserCoupon::getStatus, "EXPIRED")
                        .set(UserCoupon::getOrderId, null)
                        .set(UserCoupon::getDeviceId, null));
    }

    /** V607：积分兑换发券后登记实际扣分（只写空位，幂等重放不覆盖）。 */
    default int writePointsCostIfAbsent(Long couponId, int pointsCost) {
        if (couponId == null || pointsCost <= 0) {
            return 0;
        }
        return update(
                null,
                Wrappers.<UserCoupon>lambdaUpdate()
                        .eq(UserCoupon::getCouponId, couponId)
                        .isNull(UserCoupon::getPointsCost)
                        .set(UserCoupon::getPointsCost, pointsCost));
    }

    /**
     * V607：过期退积分的 CAS 认领——只有真正把 points_refunded_at 从 NULL 翻走的那次
     * 才允许给会员加分，重复调度/并发/重放都返回 0，杜绝重复退分。
     */
    default int claimPointsRefund(Long couponId, Instant at) {
        if (couponId == null) {
            return 0;
        }
        return update(
                null,
                Wrappers.<UserCoupon>lambdaUpdate()
                        .eq(UserCoupon::getCouponId, couponId)
                        .eq(UserCoupon::getStatus, "EXPIRED")
                        .gt(UserCoupon::getPointsCost, 0)
                        .isNull(UserCoupon::getPointsRefundedAt)
                        .set(UserCoupon::getPointsRefundedAt, at));
    }

    /** V607：已过期、兑换扣过分、尚未退分的券（退分扫描候选，有界）。 */
    default List<UserCoupon> findExpiredPointsRefundCandidates(int limit) {
        return selectList(Wrappers.<UserCoupon>lambdaQuery()
                .eq(UserCoupon::getStatus, "EXPIRED")
                .gt(UserCoupon::getPointsCost, 0)
                .isNull(UserCoupon::getPointsRefundedAt)
                .orderByAsc(UserCoupon::getExpireAt)
                .last("LIMIT " + Math.max(1, Math.min(limit, 500))));
    }

}
