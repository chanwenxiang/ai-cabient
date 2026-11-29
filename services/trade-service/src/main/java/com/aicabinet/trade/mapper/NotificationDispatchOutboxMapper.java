package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.NotificationDispatchOutbox;
import java.time.Instant;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface NotificationDispatchOutboxMapper {

    @Insert("""
            INSERT INTO notification_dispatch_outbox
                (idempotency_key, payload_json, status, retry_count, next_retry_at, created_at, updated_at)
            VALUES
                (#{idempotencyKey}, #{payloadJson}, 'PENDING', 0, #{nextRetryAt}, #{createdAt}, #{updatedAt})
            ON CONFLICT (idempotency_key) DO NOTHING
            """)
    int insertIgnore(NotificationDispatchOutbox row);

    @Select("""
            SELECT * FROM notification_dispatch_outbox
            WHERE status IN ('PENDING', 'FAILED') AND next_retry_at <= NOW()
            ORDER BY next_retry_at, id
            LIMIT #{limit}
            """)
    List<NotificationDispatchOutbox> findDue(@Param("limit") int limit);

    @Select("SELECT * FROM notification_dispatch_outbox WHERE id = #{id}")
    NotificationDispatchOutbox findById(@Param("id") Long id);

    @Select("SELECT * FROM notification_dispatch_outbox WHERE idempotency_key = #{key}")
    NotificationDispatchOutbox findByKey(@Param("key") String key);

    @Update("""
            UPDATE notification_dispatch_outbox
            SET status = 'SENT', sent_at = NOW(), updated_at = NOW(), last_error = NULL
            WHERE id = #{id}
            """)
    int markSent(@Param("id") Long id);

    @Update("""
            UPDATE notification_dispatch_outbox
            SET status = 'FAILED', retry_count = retry_count + 1,
                next_retry_at = #{nextRetryAt}, last_error = #{error}, updated_at = NOW()
            WHERE id = #{id}
            """)
    int markFailed(@Param("id") Long id, @Param("nextRetryAt") Instant nextRetryAt,
                   @Param("error") String error);

    /**
     * WA-003：把已被 markSent 的 outbox 行「un-SENT」回置为 FAILED，交由既有 outbox 重试机制接管。
     *
     * <p>触发场景：消息已投递 Kafka 并 markSent，但消费者渠道级失败 3 次后进 DLT——
     * 此时若不回置，通知永久丢失。本方法刻意<b>不递增</b> {@code retry_count}（与
     * {@link #markFailed} 的差异）：DLT 回置是一次「投递通道故障」而非「渠道发送失败」，
     * 退避时长由调用方固定为 5 分钟。基线 outbox 重试无上限（FAILED 行会被无限重试）；
     * P3 批合并后由 DEAD 终态封顶，此处注释先行钉住语义。</p>
     *
     * <p>CAS 守卫 {@code status = 'SENT'}：仅当行仍处于 SENT 时才回置——若并发里 outbox
     * 已自行重发或状态被改，返回 0，调用方按「不该回置」仅告警。</p>
     */
    @Update("""
            UPDATE notification_dispatch_outbox
            SET status = 'FAILED', next_retry_at = #{nextRetryAt}, last_error = #{error}, updated_at = NOW()
            WHERE id = #{id} AND status = 'SENT'
            """)
    int requeueFromDlt(@Param("id") Long id, @Param("nextRetryAt") Instant nextRetryAt,
                       @Param("error") String error);
    @Update("""
            UPDATE notification_dispatch_outbox
            SET status = 'DEAD', next_retry_at = NULL, last_error = #{error}, updated_at = NOW()
            WHERE id = #{id}
            """)
    int markDead(@Param("id") Long id, @Param("error") String error);
}
