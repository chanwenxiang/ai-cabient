package com.aicabinet.trade.mapper;

import com.aicabinet.common.constants.CabinetConstants;
import com.aicabinet.trade.domain.UserInfo;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

@Mapper
public interface UserInfoMapper extends BaseTradeMapper<UserInfo> {

    /** LIKE 元字符转义：%/_ 按字面匹配，防关键词放大成全表命中。 */
    private static String escapeLike(String s) {
        return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    UserInfo findByIdForUpdateRaw(@Param("userId") Long userId);

    /**
     * P1-7：累计消费（**分**）原子累加 —— 与 {@code member.total_spent}（**元**）双写。
     *
     * <p><b>为什么用原子 SQL 而不是读改写</b>：本方法在 {@code onOrderPaid} 的
     * {@code REQUIRES_NEW} 事务里被调用，同一用户可能有多笔订单并发回调；
     * 读改写会丢更新，而 {@code total_spent_cents = total_spent_cents + ?} 交给 PG 行锁。
     *
     * <p><b>为什么写在 Mapper 而不是改实体</b>：{@code UserInfo} 实体刻意没有映射
     * {@code total_spent_cents}（34 列里只有资料字段），给它加字段会让所有 {@code selectById}
     * 多查一列、并让 {@code updateById} 有机会把它写回旧值。用一条定向 UPDATE 最小侵入。
     *
     * <p><b>为什么夹 GREATEST(0, …)</b>：退款回退（{@code rollbackSpentQuietly}）传负 delta 时，
     * {@code member.total_spent} 侧夹 0（历史数据/跨期退款可能大于当前记账值）；
     * 本列必须同策略，否则退款一次两套真相就漂移（生产实测 MEMBER_TOTAL_SPENT 巡检 FAIL：
     * member 850 vs user_info 1150，2026-12-07 审计轮）。正向累加传正 delta，GREATEST 无影响。
     */
    @Update(
            "UPDATE user_info SET total_spent_cents = GREATEST(0, total_spent_cents + #{deltaCents})"
                    + " WHERE user_id = #{userId}")
    int addTotalSpentCents(@Param("userId") Long userId, @Param("deltaCents") long deltaCents);

    default Optional<UserInfo> findByIdForUpdate(Long userId) {
        return Optional.ofNullable(findByIdForUpdateRaw(userId));
    }

    default Optional<UserInfo> findByPhoneNumber(String phoneNumber) {
    return Optional.ofNullable(selectOne(Wrappers.<UserInfo>lambdaQuery().eq(UserInfo::getPhoneNumber, phoneNumber)));
    }

    /** 同手机号全部账号（邀请去重用）：phone_number 无唯一约束，禁止 selectOne。 */
    default List<UserInfo> findAllByPhoneNumber(String phoneNumber) {
        if (phoneNumber == null || phoneNumber.isBlank()) {
            return List.of();
        }
        return selectList(Wrappers.<UserInfo>lambdaQuery().eq(UserInfo::getPhoneNumber, phoneNumber));
    }

    default Optional<UserInfo> findByWxOpenId(String wxOpenId) {
        if (wxOpenId == null || wxOpenId.isBlank()) {
            return Optional.empty();
        }
        List<UserInfo> rows = selectList(Wrappers.<UserInfo>lambdaQuery()
                .eq(UserInfo::getWxOpenId, wxOpenId));
        return pickWxOpenIdMatch(rows);
    }

    /** 同一 OpenID 多行时优先消费者、再取较小 user_id；禁止 selectOne（重复会 500）。 */
    static Optional<UserInfo> pickWxOpenIdMatch(List<UserInfo> rows) {
        if (rows == null || rows.isEmpty()) {
            return Optional.empty();
        }
        return rows.stream()
                .min(Comparator
                        .comparing((UserInfo u) ->
                                CabinetConstants.ACCOUNT_TYPE_CONSUMER.equals(u.getAccountType()) ? 0 : 1)
                        .thenComparing(UserInfo::getUserId, Comparator.nullsLast(Long::compareTo)));
    }

    default Optional<UserInfo> findByAlipayUserId(String alipayUserId) {
        return Optional.ofNullable(selectOne(Wrappers.<UserInfo>lambdaQuery().eq(UserInfo::getAlipayUserId, alipayUserId)));
    }

    default Optional<UserInfo> findByAlipayAgreementId(String alipayAgreementId) {
        return Optional.ofNullable(selectOne(Wrappers.<UserInfo>lambdaQuery()
                .eq(UserInfo::getAlipayAgreementId, alipayAgreementId)));
    }

    default Page<UserInfo> findAllByOrderByUserIdDesc(Pageable pageable) {
    var mpPage = new com.baomidou.mybatisplus.extension.plugins.pagination.Page<UserInfo>(
            pageable.getPageNumber() + 1L, pageable.getPageSize());
    var result = selectPage(mpPage, Wrappers.<UserInfo>lambdaQuery().orderByDesc(UserInfo::getUserId));
    return new org.springframework.data.domain.PageImpl<>(result.getRecords(), pageable, result.getTotal());
    }

    default Page<UserInfo> findByPhoneNumberContainingOrderByUserIdDesc(String phoneNumber, Pageable pageable) {
    var mpPage = new com.baomidou.mybatisplus.extension.plugins.pagination.Page<UserInfo>(
            pageable.getPageNumber() + 1L, pageable.getPageSize());
    var result = selectPage(mpPage, Wrappers.<UserInfo>lambdaQuery().like(UserInfo::getPhoneNumber, phoneNumber).orderByDesc(UserInfo::getUserId));
    return new org.springframework.data.domain.PageImpl<>(result.getRecords(), pageable, result.getTotal());
    }

    default Page<UserInfo> searchForAdmin(@Param("userId") Long userId, @Param("phone") String phone, @Param("name") String name, @Param("verified") Boolean verified, @Param("minUserId") Long minUserId, @Param("maxUserId") Long maxUserId, Pageable pageable) {
        var mpPage = new com.baomidou.mybatisplus.extension.plugins.pagination.Page<UserInfo>(
                pageable.getPageNumber() + 1L, pageable.getPageSize());
        var q = Wrappers.<UserInfo>lambdaQuery()
                .eq(userId != null, UserInfo::getUserId, userId)
                .like(phone != null && !phone.isEmpty(), UserInfo::getPhoneNumber, phone)
                .like(name != null && !name.isEmpty(), UserInfo::getName, name)
                .eq(verified != null, UserInfo::isVerified, verified)
                .ge(minUserId != null, UserInfo::getUserId, minUserId)
                .le(maxUserId != null, UserInfo::getUserId, maxUserId)
                .orderByDesc(UserInfo::getUserId);
        var result = selectPage(mpPage, q);
        return new org.springframework.data.domain.PageImpl<>(result.getRecords(), pageable, result.getTotal());
    }

    default Page<UserInfo> findByUserIdGreaterThanEqualOrderByUserIdDesc(Long userId, Pageable pageable) {
    var mpPage = new com.baomidou.mybatisplus.extension.plugins.pagination.Page<UserInfo>(
            pageable.getPageNumber() + 1L, pageable.getPageSize());
    var result = selectPage(mpPage, Wrappers.<UserInfo>lambdaQuery().ge(UserInfo::getUserId, userId).orderByDesc(UserInfo::getUserId));
    return new org.springframework.data.domain.PageImpl<>(result.getRecords(), pageable, result.getTotal());
    }

    default Page<UserInfo> findByUserIdGreaterThanEqualAndPhoneNumberContainingOrderByUserIdDesc( Long userId, String phoneNumber, Pageable pageable) {
    var mpPage = new com.baomidou.mybatisplus.extension.plugins.pagination.Page<UserInfo>(
            pageable.getPageNumber() + 1L, pageable.getPageSize());
    var result = selectPage(mpPage, Wrappers.<UserInfo>lambdaQuery().ge(UserInfo::getUserId, userId).like(UserInfo::getPhoneNumber, phoneNumber).orderByDesc(UserInfo::getUserId));
    return new org.springframework.data.domain.PageImpl<>(result.getRecords(), pageable, result.getTotal());
    }

    /**
     * 运营账号列表：优先 accountType=OPERATOR；
     * accountType 为空的历史数据仍按 userId ≥ operatorStart 兜底（A-7 过渡）。
     */
    default Page<UserInfo> findOperatorsOrderByUserIdDesc(String accountType, long operatorUserIdStart,
                                                          String phoneNumber, Pageable pageable) {
        return findOperatorsOrderByUserIdDesc(accountType, operatorUserIdStart, phoneNumber, null,
                pageable);
    }

    /** keyword 匹配账号名称 / 手机号包含，或用户编号精确；与 phone 旧参数取交集。 */
    default Page<UserInfo> findOperatorsOrderByUserIdDesc(String accountType, long operatorUserIdStart,
                                                          String phoneNumber, String keyword,
                                                          Pageable pageable) {
        var mpPage = new com.baomidou.mybatisplus.extension.plugins.pagination.Page<UserInfo>(
                pageable.getPageNumber() + 1L, pageable.getPageSize());
        var q = Wrappers.<UserInfo>lambdaQuery()
                .and(w -> w.eq(UserInfo::getAccountType, accountType)
                        .or(w2 -> w2.isNull(UserInfo::getAccountType)
                                .ge(UserInfo::getUserId, operatorUserIdStart)));
        if (phoneNumber != null && !phoneNumber.isBlank()) {
            q.like(UserInfo::getPhoneNumber, escapeLike(phoneNumber.trim()));
        }
        if (keyword != null && !keyword.isBlank()) {
            String kw = escapeLike(keyword.trim());
            Long kwId = null;
            try {
                kwId = Long.parseLong(keyword.trim());
            } catch (NumberFormatException ignored) {
                // 非数字关键词只按名称/手机号包含匹配
            }
            Long id = kwId;
            q.and(w -> {
                w.like(UserInfo::getName, kw).or().like(UserInfo::getPhoneNumber, kw);
                if (id != null) {
                    w.or().eq(UserInfo::getUserId, id);
                }
            });
        }
        q.orderByDesc(UserInfo::getUserId);
        var result = selectPage(mpPage, q);
        return new org.springframework.data.domain.PageImpl<>(result.getRecords(), pageable, result.getTotal());
    }

    default List<UserInfo> findByUserIdIn(List<Long> userIds) {
    return selectList(Wrappers.<UserInfo>lambdaQuery().in(UserInfo::getUserId, userIds));
    }

        Long nextOperatorUserId();

        Long nextConsumerUserId(@Param("operatorStart") long operatorStart);


}
