package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.CouponDefinition;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface CouponDefinitionMapper extends BaseTradeMapper<CouponDefinition> {

    /**
     * 显式写「可清空」列（R2-E2）。updateById 跳过 null ⇒ 券型从 PERCENT_OFF 切走时
     * {@code discount_percent} 残留、解绑活动时 {@code activity_id} 残留（领取预算预留/释放
     * 仍挂在旧活动上，而审计行写的是 null ⇒ 账实两套口径）。清列必须走显式 UPDATE。
     */
    @Update("""
            UPDATE coupon_definition
               SET discount_percent = #{discountPercent},
                   activity_id = #{activityId}
             WHERE coupon_def_id = #{couponDefId}
            """)
    int writeNullableColumns(@Param("couponDefId") Long couponDefId,
                             @Param("discountPercent") Integer discountPercent,
                             @Param("activityId") Long activityId);

    /**
     * CB-106：范围切换时显式清空不适用的旧字段。
     * updateById 跳过 null，若只依赖实体保存，从 LINE_MANAGER 切回 ALL 后旧 ID 会残留并被回显。
     */
    @Update("""
            UPDATE coupon_definition
               SET scope_merchant_id = #{scopeMerchantId},
                   scope_device_ids = #{scopeDeviceIds,jdbcType=ARRAY,
                       typeHandler=com.aicabinet.trade.config.VarcharArrayTypeHandler},
                   scope_manager_ids = #{scopeManagerIds,jdbcType=ARRAY,
                       typeHandler=com.aicabinet.trade.config.LongArrayTypeHandler}
             WHERE coupon_def_id = #{couponDefId}
            """)
    int writeScopeColumns(@Param("couponDefId") Long couponDefId,
                          @Param("scopeMerchantId") String scopeMerchantId,
                          @Param("scopeDeviceIds") String[] scopeDeviceIds,
                          @Param("scopeManagerIds") Long[] scopeManagerIds);

    CouponDefinition findByIdForUpdateRaw(@Param("couponDefId") Long couponDefId);

    /**
     * 按系统固定标识取「在架」券模板 id（V501 新增 {@code system_code}）。
     *
     * <p>只按代码语义取、只认 ACTIVE：券模板被运营下架时这里返回 null ⇒ 调用方跳过发券，
     * 而不是发到 {@code issueToUser} 里再抛「优惠券已停用」——那会把一次「运营下架」
     * 变成用户侧的错误弹窗。也刻意不按券名取：券名是运营可改的展示文案，改名就会失联。
     */
    @Select("""
            SELECT coupon_def_id FROM coupon_definition
             WHERE system_code = #{systemCode} AND status = 'ACTIVE'
             ORDER BY coupon_def_id
             LIMIT 1
            """)
    Long findActiveIdBySystemCode(@Param("systemCode") String systemCode);

    default Optional<CouponDefinition> findByIdForUpdate(Long couponDefId) {
        return Optional.ofNullable(findByIdForUpdateRaw(couponDefId));
    }

    default List<CouponDefinition> findByStatus(String status) {
    return selectList(Wrappers.<CouponDefinition>lambdaQuery().eq(CouponDefinition::getStatus, status));
    }

    default List<CouponDefinition> findByActivityId(Long activityId) {
    // 确定性排序：活动挂多张券时领取/展示取同一张，不随 DB 返回顺序漂移
    return selectList(Wrappers.<CouponDefinition>lambdaQuery()
            .eq(CouponDefinition::getActivityId, activityId)
            .orderByAsc(CouponDefinition::getCouponDefId));
    }

    /**
     * 批量按活动取券定义（R20 P2-15）：ROI 表原来对**每个活动**调一次 {@link #findByActivityId}，
     * 活动越多查询越多（N+1）。这里一次 {@code IN} 取回，调用方按 activityId 分组。
     *
     * <p>口径与 {@code findByActivityId} 一致：**不过滤** {@code is_deleted}——实体没有映射该列，
     * 单条版同样不过滤；批量版若擅自加上，会与单条版/历史统计口径分叉（软删列未映射属另一族问题）。
     */
    default List<CouponDefinition> findByActivityIdIn(java.util.Collection<Long> activityIds) {
        if (activityIds == null || activityIds.isEmpty()) {
            return List.of();
        }
        return selectList(Wrappers.<CouponDefinition>lambdaQuery()
                .in(CouponDefinition::getActivityId, activityIds)
                .orderByAsc(CouponDefinition::getCouponDefId));
    }

    default long countByStatus(String status) {
    Long c = selectCount(Wrappers.<CouponDefinition>lambdaQuery().eq(CouponDefinition::getStatus, status));
    return c == null ? 0 : c;
    }

    /** page 为 0-based；status=ACTIVE/INACTIVE（INACTIVE 表示非 ACTIVE）。 */
    default Page<CouponDefinition> searchPage(String q, String status, int page, int size) {
        var query = Wrappers.<CouponDefinition>lambdaQuery().orderByDesc(CouponDefinition::getCouponDefId);
        if (status != null && !status.isBlank()) {
            if ("ACTIVE".equalsIgnoreCase(status.trim())) {
                query.eq(CouponDefinition::getStatus, "ACTIVE");
            } else if ("INACTIVE".equalsIgnoreCase(status.trim())) {
                query.ne(CouponDefinition::getStatus, "ACTIVE");
            }
        }
        if (q != null && !q.isBlank()) {
            String kw = q.trim();
            // LIKE 元字符转义：关键词 %/_ 此前把筛选放大成全表命中
            String likeKw = kw.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
            query.and(w -> {
                w.like(CouponDefinition::getCouponName, likeKw)
                        .or().like(CouponDefinition::getCouponType, likeKw);
                try {
                    long id = Long.parseLong(kw);
                    w.or().eq(CouponDefinition::getCouponDefId, id);
                } catch (NumberFormatException ignored) {
                    // not numeric id
                }
            });
        }
        return selectPage(new Page<>(page + 1L, size), query);
    }

}
