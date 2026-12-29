package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.UserFeedback;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface UserFeedbackMapper extends BaseTradeMapper<UserFeedback> {

    UserFeedback findByIdForUpdateRaw(@Param("feedbackId") Long feedbackId);

    /**
     * 带幂等键提交的插入（V653 部分唯一索引 uk_user_feedback_user_idempotency_key）：
     * ON CONFLICT DO NOTHING 使同用户同键并发冲突不抛错、不毒化当前 PostgreSQL
     * 事务，冲突时返回 null，服务层随后在同一事务内回读既有记录安全（此前普通
     * insert 抛 DuplicateKey 后同事务回读必撞 25P02「current transaction is
     * aborted」，幂等重放反而 500）。列清单与 UserFeedbackService.submit 落的字段一致。
     */
    @Select("""
            INSERT INTO user_feedback
                (user_id, feedback_type, content, contact_info, device_id, session_id,
                 idempotency_key, rating, status, created_at, sla_due_at,
                 triage_category, route_to)
            VALUES
                (#{userId}, #{feedbackType}, #{content}, #{contactInfo}, #{deviceId},
                 #{sessionId}, #{idempotencyKey}, #{rating}, #{status}, #{createdAt},
                 #{slaDueAt}, #{triageCategory}, #{routeTo})
            ON CONFLICT DO NOTHING
            RETURNING feedback_id
            """)
    Long insertIgnoreReturningId(UserFeedback row);

    default Optional<UserFeedback> findByIdForUpdate(Long feedbackId) {
        return Optional.ofNullable(findByIdForUpdateRaw(feedbackId));
    }

    default Optional<UserFeedback> findByUserIdAndIdempotencyKey(Long userId, String idempotencyKey) {
        return Optional.ofNullable(selectOne(Wrappers.<UserFeedback>lambdaQuery()
                .eq(UserFeedback::getUserId, userId)
                .eq(UserFeedback::getIdempotencyKey, idempotencyKey)));
    }

    default List<UserFeedback> findAllOrderByCreatedAtDesc() {
        return selectList(Wrappers.<UserFeedback>lambdaQuery().orderByDesc(UserFeedback::getCreatedAt));
    }

    default List<UserFeedback> findByStatusOrderByCreatedAtDesc(String status) {
        return selectList(Wrappers.<UserFeedback>lambdaQuery()
                .eq(UserFeedback::getStatus, status)
                .orderByDesc(UserFeedback::getCreatedAt));
    }

    /** page 为 0-based。 */
    default Page<UserFeedback> search(String status, int page, int size) {
        return search(status, null, null, null, null, false, null, page, size);
    }

    /**
     * 运营列表筛选（page 为 0-based）：状态 / 关键词 / 类型 /
     * 创建时间区间 [createdFrom, createdToExclusive) / 仅超期未处理。
     * 关键词覆盖页面展示的反馈编号 / 内容 / 回复 / 用户编号 / 设备编号。
     * 超期口径：仍 PENDING 且 sla_due_at 已过（已处理/已撤回不算超期）；
     * sla_due_at 为空的历史行不命中超期筛选。关键词不搜 contact_info，
     * 避免运营用联系方式原文反查（列表也只下发脱敏值）。
     */
    default Page<UserFeedback> search(String status, String keyword, String feedbackType,
                                      java.time.Instant createdFrom,
                                      java.time.Instant createdToExclusive,
                                      boolean overdueOnly, java.time.Instant now,
                                      int page, int size) {
        var q = Wrappers.<UserFeedback>lambdaQuery().orderByDesc(UserFeedback::getCreatedAt);
        if (status != null && !status.isBlank()) {
            q.eq(UserFeedback::getStatus, status.trim().toUpperCase());
        }
        if (feedbackType != null && !feedbackType.isBlank()) {
            q.eq(UserFeedback::getFeedbackType, feedbackType.trim().toUpperCase());
        }
        if (keyword != null && !keyword.isBlank()) {
            // LIKE 通配符转义：%/_ 按字面匹配，搜「%」不得命中全部反馈
            String kw = keyword.trim()
                    .replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
            q.and(w -> w.like(UserFeedback::getContent, kw)
                    .or().like(UserFeedback::getReply, kw)
                    .or().like(UserFeedback::getDeviceId, kw)
                    .or().like(UserFeedback::getSessionId, kw)
                    .or().apply("CAST(feedback_id AS TEXT) LIKE {0}", "%" + kw + "%")
                    .or().apply("CAST(user_id AS TEXT) LIKE {0}", "%" + kw + "%"));
        }
        if (createdFrom != null) {
            q.ge(UserFeedback::getCreatedAt, createdFrom);
        }
        if (createdToExclusive != null) {
            q.lt(UserFeedback::getCreatedAt, createdToExclusive);
        }
        if (overdueOnly) {
            q.eq(UserFeedback::getStatus, "PENDING")
                    .isNotNull(UserFeedback::getSlaDueAt)
                    .lt(UserFeedback::getSlaDueAt, now == null ? java.time.Instant.now() : now);
        }
        return selectPage(new Page<>(page + 1L, size), q);
    }

    default List<UserFeedback> findByUserIdOrderByCreatedAtDesc(Long userId) {
        return selectList(Wrappers.<UserFeedback>lambdaQuery()
                .eq(UserFeedback::getUserId, userId)
                .orderByDesc(UserFeedback::getCreatedAt)
                .last("LIMIT 100"));
    }
}
