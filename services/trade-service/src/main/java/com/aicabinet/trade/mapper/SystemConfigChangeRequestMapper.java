package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.SystemConfigChangeRequest;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface SystemConfigChangeRequestMapper extends BaseTradeMapper<SystemConfigChangeRequest> {

    default List<SystemConfigChangeRequest> findPending(int limit) {
        // 破窗待生效单也要展示（可撤回窗口内必须可见，否则延迟生效等于暗改）
        return selectList(Wrappers.<SystemConfigChangeRequest>lambdaQuery()
                .in(SystemConfigChangeRequest::getStatus, "PENDING", "BREAK_GLASS_PENDING")
                .orderByAsc(SystemConfigChangeRequest::getCreatedAt)
                .last("LIMIT " + Math.max(1, Math.min(limit, 500))));
    }

    /** 同键同动作的未审结单（去重判据；DB 部分唯一索引保证至多一张，含破窗待生效）。 */
    default Optional<SystemConfigChangeRequest> findPendingByKeyAction(String configKey,
                                                                       String action) {
        return Optional.ofNullable(selectOne(Wrappers.<SystemConfigChangeRequest>lambdaQuery()
                .eq(SystemConfigChangeRequest::getConfigKey, configKey)
                .eq(SystemConfigChangeRequest::getAction, action)
                .in(SystemConfigChangeRequest::getStatus, "PENDING", "BREAK_GLASS_PENDING")
                .last("LIMIT 1")));
    }

    /** 到期破窗单（延迟生效扫描取数）。 */
    default List<SystemConfigChangeRequest> findDueBreakGlass(Instant now, int limit) {
        return selectList(Wrappers.<SystemConfigChangeRequest>lambdaQuery()
                .eq(SystemConfigChangeRequest::getStatus, "BREAK_GLASS_PENDING")
                .le(SystemConfigChangeRequest::getEffectiveAt, now)
                .orderByAsc(SystemConfigChangeRequest::getEffectiveAt)
                .last("LIMIT " + Math.max(1, Math.min(limit, 100))));
    }

    /** CAS 撤回：仅申请人本人、仅 PENDING/BREAK_GLASS_PENDING 可撤（防与审结/生效竞态）。 */
    @Update("UPDATE system_config_change_request SET status = 'WITHDRAWN', reviewed_at = #{at} "
            + "WHERE request_id = #{requestId} AND requester_id = #{requesterId} "
            + "AND status IN ('PENDING', 'BREAK_GLASS_PENDING')")
    int casWithdraw(@Param("requestId") Long requestId, @Param("requesterId") Long requesterId,
                    @Param("at") Instant at);

    /** CAS 破窗申请：仅申请人本人 PENDING 单可转破窗待生效（延迟 1h，窗口内可撤回）。 */
    @Update("UPDATE system_config_change_request SET status = 'BREAK_GLASS_PENDING', "
            + "break_glass = TRUE, break_glass_reason = #{reason}, effective_at = #{effectiveAt} "
            + "WHERE request_id = #{requestId} AND requester_id = #{requesterId} AND status = 'PENDING'")
    int casBreakGlass(@Param("requestId") Long requestId, @Param("requesterId") Long requesterId,
                      @Param("reason") String reason, @Param("effectiveAt") Instant effectiveAt);

    /** 破窗单超 72h 时效仍未生效（扫描长期停跑）：置 EXPIRED，防陈旧意图迟到生效。 */
    @Update("UPDATE system_config_change_request SET status = 'EXPIRED', reviewed_at = #{at} "
            + "WHERE request_id = #{requestId} AND status = 'BREAK_GLASS_PENDING'")
    int expireBreakGlassPending(@Param("requestId") Long requestId, @Param("at") Instant at);

    /** CAS 破窗生效审结：仅到期 BREAK_GLASS_PENDING 可迁 APPROVED（reviewer 恒空，DB CHECK）。 */
    @Update("UPDATE system_config_change_request SET status = 'APPROVED', reviewed_at = #{at} "
            + "WHERE request_id = #{requestId} AND status = 'BREAK_GLASS_PENDING' "
            + "AND effective_at <= #{at}")
    int casApplyBreakGlass(@Param("requestId") Long requestId, @Param("at") Instant at);

    /** 超期 PENDING 置 EXPIRED（仅 PENDING 可迁，防与并发审结互相覆盖）。返回影响行数。 */
    @Update("UPDATE system_config_change_request SET status = 'EXPIRED', reviewed_at = #{at} "
            + "WHERE request_id = #{requestId} AND status = 'PENDING'")
    int expirePending(@Param("requestId") Long requestId, @Param("at") Instant at);

    /** CAS 审结：仅 PENDING 且复核人非申请人可落审，防并发双批/自批。返回影响行数。 */
    @Update("UPDATE system_config_change_request SET status = #{status}, reviewer_id = #{reviewerId}, "
            + "review_note = #{note}, reviewed_at = #{at} "
            + "WHERE request_id = #{requestId} AND status = 'PENDING' AND requester_id <> #{reviewerId}")
    int casReview(@Param("requestId") Long requestId, @Param("status") String status,
                  @Param("reviewerId") Long reviewerId, @Param("note") String note,
                  @Param("at") Instant at);
}
