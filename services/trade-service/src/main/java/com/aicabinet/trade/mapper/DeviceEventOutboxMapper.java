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

    /**
     * 逐行 claim（第10轮批次2）：到期行以 {@code next_retry_at} 为租约原子抢占——
     * {@code FOR UPDATE SKIP LOCKED} 选行 + 同语句把 next_retry_at 推到租约后，
     * 多实例/多轮并发只有抢到租约的一方投递；投递方崩溃则租约到期后自动可重试，
     * 不丢行。状态与 retry_count 不动，投递后 markSent/markFailedCas/markDeadCas
     * 仍以抢占前快照（status+retry_count）CAS，租约过期被他人接管时晚到写 0 行。
     * 调用方逐行 claim（limit=1）使每行租约从各自投递开始计时，不被批内排队吃掉。
     */
    @Select("""
            UPDATE device_event_outbox
            SET next_retry_at = NOW() + make_interval(secs => #{leaseSeconds}),
                updated_at = NOW()
            WHERE id IN (
                SELECT id FROM device_event_outbox
                WHERE status IN ('PENDING', 'FAILED') AND next_retry_at <= NOW()
                ORDER BY next_retry_at, id
                LIMIT #{limit}
                FOR UPDATE SKIP LOCKED
            )
            RETURNING *
            """)
    List<DeviceEventOutbox> claimDue(@Param("limit") int limit,
                                     @Param("leaseSeconds") long leaseSeconds);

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

    // ---- 快照 CAS 版（第10轮批次2）：投递方以 claim 时的 status+retry_count 为
    // 快照推进；租约过期被他人接管并推进后，晚到写命中 0 行，不覆盖他人结论。
    // 旧无快照版保留给存量调用方，但状态守卫已含 PENDING/FAILED，不覆盖 SENT/DEAD。

    @Update("""
            UPDATE device_event_outbox
            SET status = 'FAILED', retry_count = retry_count + 1,
                next_retry_at = #{nextRetryAt}, last_error = #{error}, updated_at = NOW()
            WHERE id = #{id} AND status = #{expectedStatus}
              AND retry_count = #{expectedRetryCount}
              AND retry_count + 1 < #{maxRetry}
            """)
    int markFailedCas(@Param("id") Long id, @Param("expectedStatus") String expectedStatus,
                      @Param("expectedRetryCount") int expectedRetryCount,
                      @Param("nextRetryAt") Instant nextRetryAt,
                      @Param("error") String error, @Param("maxRetry") int maxRetry);

    @Update("""
            UPDATE device_event_outbox
            SET status = 'DEAD', retry_count = retry_count + 1, sent_at = NULL,
                last_error = #{error}, updated_at = NOW()
            WHERE id = #{id} AND status = #{expectedStatus}
              AND retry_count = #{expectedRetryCount}
              AND retry_count + 1 >= #{maxRetry}
            """)
    int markDeadIfRetryExhaustedCas(@Param("id") Long id,
                                    @Param("expectedStatus") String expectedStatus,
                                    @Param("expectedRetryCount") int expectedRetryCount,
                                    @Param("error") String error, @Param("maxRetry") int maxRetry);

    @Update("""
            UPDATE device_event_outbox
            SET status = 'DEAD', retry_count = retry_count + 1, sent_at = NULL,
                last_error = #{error}, updated_at = NOW()
            WHERE id = #{id} AND status = #{expectedStatus}
              AND retry_count = #{expectedRetryCount}
            """)
    int markDeadCas(@Param("id") Long id, @Param("expectedStatus") String expectedStatus,
                    @Param("expectedRetryCount") int expectedRetryCount,
                    @Param("error") String error);
}
