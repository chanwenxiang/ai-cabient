package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.DeviceEventOutbox;
import java.time.Instant;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * 设备事件 outbox Mapper（V596）。写法对齐 {@link NotificationDispatchOutboxMapper}：
 * 幂等入队走唯一索引 + ON CONFLICT DO NOTHING，状态推进走 CAS，禁止在 PG 事务内
 * catch DuplicateKeyException 后再查。
 */
@Mapper
public interface DeviceEventOutboxMapper {

    @Insert("""
            INSERT INTO device_event_outbox
                (event_type, biz_key, session_id, device_id, payload_json,
                 status, retry_count, next_retry_at, created_at, updated_at)
            VALUES
                (#{eventType}, #{bizKey}, #{sessionId}, #{deviceId}, #{payloadJson},
                 'PENDING', 0, #{nextRetryAt}, #{createdAt}, #{updatedAt})
            ON CONFLICT (biz_key) DO NOTHING
            """)
    int insertIgnore(DeviceEventOutbox row);

    @Select("""
            SELECT * FROM device_event_outbox
            WHERE status IN ('PENDING', 'FAILED') AND next_retry_at <= NOW()
            ORDER BY next_retry_at, id
            LIMIT #{limit}
            """)
    List<DeviceEventOutbox> findDue(@Param("limit") int limit);

    @Select("SELECT * FROM device_event_outbox WHERE biz_key = #{bizKey}")
    DeviceEventOutbox findByBizKey(@Param("bizKey") String bizKey);

    /** DEAD 兜底扫描：尚未上报运营卡的死信（持久化标记决定是否提醒，重启不漏报）。 */
    @Select("""
            SELECT * FROM device_event_outbox
            WHERE status = 'DEAD' AND dead_alerted_at IS NULL
            ORDER BY id
            LIMIT 200
            """)
    List<DeviceEventOutbox> findUnalertedDead();

    @Update("""
            UPDATE device_event_outbox
            SET dead_alerted_at = NOW()
            WHERE id = #{id} AND dead_alerted_at IS NULL
            """)
    int markDeadAlerted(@Param("id") Long id);

    /** 投递成功标记：按投递前状态 + retry_count CAS，晚到成功不得覆盖并发回置。 */
    @Update("""
            UPDATE device_event_outbox
            SET status = 'SENT', sent_at = NOW(), updated_at = NOW(), last_error = NULL
            WHERE id = #{id} AND status = #{expectedStatus}
              AND retry_count = #{expectedRetryCount}
            """)
    int markSent(@Param("id") Long id, @Param("expectedStatus") String expectedStatus,
                 @Param("expectedRetryCount") int expectedRetryCount);

    @Update("""
            UPDATE device_event_outbox
            SET status = 'FAILED', retry_count = retry_count + 1,
                next_retry_at = #{nextRetryAt}, last_error = #{error}, updated_at = NOW()
            WHERE id = #{id} AND status IN ('PENDING', 'FAILED')
              AND retry_count + 1 < #{maxRetry}
            """)
    int markFailed(@Param("id") Long id, @Param("nextRetryAt") Instant nextRetryAt,
                   @Param("error") String error, @Param("maxRetry") int maxRetry);

    @Update("""
            UPDATE device_event_outbox
            SET status = 'DEAD', retry_count = retry_count + 1, sent_at = NULL,
                last_error = #{error}, updated_at = NOW()
            WHERE id = #{id} AND status IN ('PENDING', 'FAILED')
              AND retry_count + 1 >= #{maxRetry}
            """)
    int markDeadIfRetryExhausted(@Param("id") Long id, @Param("error") String error,
                                 @Param("maxRetry") int maxRetry);

    /** 不可重试失败（payload 不可解析 / 下游 4xx 明确拒绝）直接转死信，不空转重试。 */
    @Update("""
            UPDATE device_event_outbox
            SET status = 'DEAD', retry_count = retry_count + 1, sent_at = NULL,
                last_error = #{error}, updated_at = NOW()
            WHERE id = #{id} AND status IN ('PENDING', 'FAILED')
            """)
    int markDead(@Param("id") Long id, @Param("error") String error);
}
