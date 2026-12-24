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
        return selectList(Wrappers.<SystemConfigChangeRequest>lambdaQuery()
                .eq(SystemConfigChangeRequest::getStatus, "PENDING")
                .orderByAsc(SystemConfigChangeRequest::getCreatedAt)
                .last("LIMIT " + Math.max(1, Math.min(limit, 500))));
    }

    /** 同键同动作的 PENDING 单（去重判据；DB 部分唯一索引保证至多一张）。 */
    default Optional<SystemConfigChangeRequest> findPendingByKeyAction(String configKey,
                                                                       String action) {
        return Optional.ofNullable(selectOne(Wrappers.<SystemConfigChangeRequest>lambdaQuery()
                .eq(SystemConfigChangeRequest::getConfigKey, configKey)
                .eq(SystemConfigChangeRequest::getAction, action)
                .eq(SystemConfigChangeRequest::getStatus, "PENDING")
                .last("LIMIT 1")));
    }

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
