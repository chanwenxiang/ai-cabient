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

    /**
     * 逐行 claim（第10轮批次2，同 DeviceEventOutboxMapper.claimDue 口径）：
     * {@code FOR UPDATE SKIP LOCKED} + next_retry_at 租约推后，多实例同轮只一方
     * 投递；崩溃后租约到期自动重试。DEAD/SENT 不在 claim 范围，死信不自动重放。
     */
    @Select("""
            UPDATE notification_dispatch_outbox
            SET next_retry_at = NOW() + make_interval(secs => #{leaseSeconds}),
                updated_at = NOW()
            WHERE id IN (
                SELECT id FROM notification_dispatch_outbox
                WHERE status IN ('PENDING', 'FAILED') AND next_retry_at <= NOW()
                ORDER BY next_retry_at, id
                LIMIT #{limit}
                FOR UPDATE SKIP LOCKED
            )
            RETURNING *
            """)
    List<NotificationDispatchOutbox> claimDue(@Param("limit") int limit,
                                              @Param("leaseSeconds") long leaseSeconds);

    @Select("SELECT * FROM notification_dispatch_outbox WHERE id = #{id}")
    NotificationDispatchOutbox findById(@Param("id") Long id);

    @Select("SELECT * FROM notification_dispatch_outbox WHERE idempotency_key = #{key}")
    NotificationDispatchOutbox findByKey(@Param("key") String key);

    /**
     * DEAD 兜底扫描（V573）：取「尚未上报运营卡」的 DEAD 行交给运营待办。
     *
     * <p>替换原「15 分钟内新死」时间窗口（{@code findDeadSince}）：窗口依赖调度按点跑，
     * 一轮被阻塞/重启超过 15 分钟就会永久漏报；改成 {@code dead_alerted_at IS NULL} 后
     * 是否提醒由持久化标记决定，上报成功才 CAS 打标（见 {@link #markDeadAlerted}），
     * 失败不打标 ⇒ 下一轮重扫重试。用显式 SQL 而非 LambdaQueryWrapper：后者要 MyBatis-Plus 的
     * lambda 缓存，纯单测（mapper 被 mock、实体未注册）会抛「can not find lambda cache」。
     */
    @Select("""
            SELECT * FROM notification_dispatch_outbox
            WHERE status = 'DEAD' AND dead_alerted_at IS NULL
            ORDER BY id
            LIMIT 200
            """)
    List<NotificationDispatchOutbox> findUnalertedDead();

    /**
     * DEAD 已上报打标（V573）：只在该行尚未打标时写，0 行 = 别的实例已打标（幂等）。
     *
     * <p>不动 {@code status / updated_at}：这是运维提醒元数据，不是投递状态变更。
     */
    @Update("""
            UPDATE notification_dispatch_outbox
            SET dead_alerted_at = NOW()
            WHERE id = #{id} AND dead_alerted_at IS NULL
            """)
    int markDeadAlerted(@Param("id") Long id);

    @Update("""
            UPDATE notification_dispatch_outbox
            SET status = 'SENT', sent_at = NOW(), updated_at = NOW(), last_error = NULL
            WHERE id = #{id} AND status = #{expectedStatus}
              AND retry_count = #{expectedRetryCount}
            """)
    int markSent(@Param("id") Long id, @Param("expectedStatus") String expectedStatus,
                 @Param("expectedRetryCount") int expectedRetryCount);

    @Update("""
            UPDATE notification_dispatch_outbox
            SET status = 'FAILED', retry_count = retry_count + 1,
                next_retry_at = #{nextRetryAt}, last_error = #{error}, updated_at = NOW()
            WHERE id = #{id} AND status IN ('PENDING', 'FAILED')
            """)
    int markFailed(@Param("id") Long id, @Param("nextRetryAt") Instant nextRetryAt,
                   @Param("error") String error);

    /**
     * WA-003：把已投递或投递中的 outbox 行回置为 FAILED，交由既有 outbox 重试机制接管。
     *
     * <p>DLT 可能早于 markSent 提交到达，因此 CAS 允许 SENT/PENDING/FAILED；每次回置都递增
     * retry_count，达到上限由调用方转 DEAD。markSent 必须同时按发送前状态与 retry_count 做 CAS，
     * 才能避免晚到的成功提交覆盖本次 DLT 回置。</p>
     */
    @Update("""
            UPDATE notification_dispatch_outbox
            SET status = 'FAILED', retry_count = retry_count + 1, sent_at = NULL,
                next_retry_at = #{nextRetryAt}, last_error = #{error}, updated_at = NOW()
            WHERE id = #{id} AND status IN ('SENT', 'PENDING', 'FAILED')
              AND retry_count + 1 < #{maxRetry}
            """)
    int requeueFromDlt(@Param("id") Long id, @Param("nextRetryAt") Instant nextRetryAt,
                       @Param("error") String error, @Param("maxRetry") int maxRetry);
    @Update("""
            UPDATE notification_dispatch_outbox
            SET status = 'DEAD', sent_at = NULL,
                last_error = #{error}, updated_at = NOW()
            WHERE id = #{id} AND status IN ('PENDING', 'FAILED')
              AND retry_count + 1 >= #{maxRetry}
            """)
    int markDeadIfRetryExhausted(@Param("id") Long id, @Param("error") String error,
                                 @Param("maxRetry") int maxRetry);

    /**
     * 转 DEAD（第10轮批次2 补守卫）：此前无状态条件，晚到失败可把已 SENT 行
     * 打回 DEAD、或重复覆盖 DEAD 的 last_error；现仅 PENDING/FAILED 可转。
     */
    @Update("""
            UPDATE notification_dispatch_outbox
            SET status = 'DEAD', sent_at = NULL,
                last_error = #{error}, updated_at = NOW()
            WHERE id = #{id} AND status IN ('PENDING', 'FAILED')
            """)
    int markDead(@Param("id") Long id, @Param("error") String error);

    // ---- 快照 CAS 版（第10轮批次2）：以 claim/重读时的 status+retry_count 推进，
    // 租约过期被接管后晚到写 0 行。旧版保留存量调用，守卫同上。

    @Update("""
            UPDATE notification_dispatch_outbox
            SET status = 'FAILED', retry_count = retry_count + 1,
                next_retry_at = #{nextRetryAt}, last_error = #{error}, updated_at = NOW()
            WHERE id = #{id} AND status = #{expectedStatus}
              AND retry_count = #{expectedRetryCount}
            """)
    int markFailedCas(@Param("id") Long id, @Param("expectedStatus") String expectedStatus,
                      @Param("expectedRetryCount") int expectedRetryCount,
                      @Param("nextRetryAt") Instant nextRetryAt, @Param("error") String error);

    @Update("""
            UPDATE notification_dispatch_outbox
            SET status = 'DEAD', sent_at = NULL,
                last_error = #{error}, updated_at = NOW()
            WHERE id = #{id} AND status = #{expectedStatus}
              AND retry_count = #{expectedRetryCount}
            """)
    int markDeadCas(@Param("id") Long id, @Param("expectedStatus") String expectedStatus,
                    @Param("expectedRetryCount") int expectedRetryCount,
                    @Param("error") String error);

    /**
     * 运营手动重试回置（消息记录 FAILED 重试动作）：DEAD/FAILED → PENDING，
     * retry_count 清零给足新预算、next_retry_at 立即到期、清 dead_alerted_at
     * （再次转 DEAD 时须重新上报运营卡）；last_error 保留作上次失败留痕，
     * 本次投递结果会覆盖。CAS 按 id+当前状态，0 行=状态已被他人推进。
     */
    @Update("""
            UPDATE notification_dispatch_outbox
            SET status = 'PENDING', retry_count = 0, next_retry_at = NOW(),
                dead_alerted_at = NULL, sent_at = NULL, updated_at = NOW()
            WHERE id = #{id} AND status IN ('DEAD', 'FAILED')
            """)
    int resetForManualRetry(@Param("id") Long id);

    /**
     * 运营关闭失败消息时同步停投（高危4）：PENDING/FAILED/DEAD → CLOSED 终态，
     * claimDue/findDue 只取 PENDING/FAILED，关闭后自动重试不再投递。SENT 不在
     * 范围（已送达不得假装未送达，调用方据重读状态拒绝关闭）；CLOSED 重复关闭
     * 0 行幂等。last_error 记关闭原因留痕。
     */
    @Update("""
            UPDATE notification_dispatch_outbox
            SET status = 'CLOSED', last_error = #{error}, updated_at = NOW()
            WHERE id = #{id} AND status IN ('PENDING', 'FAILED', 'DEAD')
            """)
    int markClosedCas(@Param("id") Long id, @Param("error") String error);
}
