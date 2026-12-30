package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.DisputeSupplementIdempotency;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface DisputeSupplementIdempotencyMapper
        extends BaseTradeMapper<DisputeSupplementIdempotency> {

    default Optional<DisputeSupplementIdempotency> findByUserIdAndIdempotencyKey(
            Long userId, String idempotencyKey) {
        if (userId == null || idempotencyKey == null || idempotencyKey.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(selectOne(
                Wrappers.<DisputeSupplementIdempotency>lambdaQuery()
                        .eq(DisputeSupplementIdempotency::getUserId, userId)
                        .eq(DisputeSupplementIdempotency::getIdempotencyKey,
                                idempotencyKey.trim())));
    }

    /**
     * V672 带键补充幂等 INSERT：命中唯一索引
     * {@code uk_dispute_supplement_user_idempotency_key} 时 DO NOTHING 返回 0，
     * 调用方回查核对指纹后回放/409。禁 catch DuplicateKey 后同事务回查
     * （PG 事务已 aborted）。跨争议单同键并发（工单锁互不覆盖）由此收口。
     *
     * @return 1=新插入（id 回填）；0=同键已补充
     */
    @org.apache.ibatis.annotations.Insert("""
            INSERT INTO dispute_supplement_idempotency
                (user_id, idempotency_key, ticket_id, payload_fingerprint,
                 message_id, created_at)
            VALUES
                (#{userId}, #{idempotencyKey}, #{ticketId}, #{payloadFingerprint},
                 #{messageId}, #{createdAt})
            ON CONFLICT (user_id, idempotency_key) DO NOTHING
            """)
    @org.apache.ibatis.annotations.Options(useGeneratedKeys = true, keyProperty = "id", keyColumn = "id")
    int insertIfAbsent(DisputeSupplementIdempotency row);
}
