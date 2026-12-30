package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.NotificationLog;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import java.util.Optional;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
public interface NotificationLogMapper extends BaseTradeMapper<NotificationLog> {

    @Insert("""
            INSERT INTO notification_log
                (template_code, category, channel, audience, user_id, merchant_id, title, body,
                 biz_type, biz_id, client_msg_id, status, created_at)
            VALUES
                (#{templateCode}, #{category}, #{channel}, #{audience}, #{userId}, #{merchantId}, #{title}, #{body},
                 #{bizType}, #{bizId}, #{clientMsgId}, #{status}, #{createdAt})
            ON CONFLICT DO NOTHING
            """)
    int insertIgnore(NotificationLog logEntry);

    NotificationLog findByIdForUpdateRaw(@Param("id") Long id);

    default Optional<NotificationLog> findByIdForUpdate(Long id) {
        return Optional.ofNullable(findByIdForUpdateRaw(id));
    }

    /** 状态 CAS（FAILED 重试成功→SENT / 运营关闭→CLOSED）：0 行=状态已被他人推进。 */
    @Update("UPDATE notification_log SET status = #{toStatus}"
            + " WHERE id = #{id} AND status = #{fromStatus}")
    int updateStatusCas(@Param("id") Long id, @Param("fromStatus") String fromStatus,
                        @Param("toStatus") String toStatus);

    default List<NotificationLog> findConsumerRecent(Long userId, int limit) {
        return selectList(Wrappers.<NotificationLog>lambdaQuery()
                .eq(NotificationLog::getAudience, "CONSUMER")
                .eq(NotificationLog::getUserId, userId)
                .eq(NotificationLog::getChannel, "IN_APP")
                .orderByDesc(NotificationLog::getCreatedAt)
                .last("LIMIT " + Math.min(Math.max(limit, 1), 100)));
    }

    default List<NotificationLog> findMerchantRecent(String merchantId, int limit) {
        // 消息重复修复（lane D）：只展示 SENT 行——外部渠道 FAILED 行（每重试一轮一条）
        // 此前与站内信混在商户消息中心重复出现，且 DTO 不带 status，商户把投递失败
        // 当未读新消息。消费者侧靠 channel=IN_APP 已避开，商户侧保留外部 SENT 行
        // （经营日报等无站内信行）但必须滤掉 FAILED。
        return selectList(Wrappers.<NotificationLog>lambdaQuery()
                .eq(NotificationLog::getAudience, "MERCHANT")
                .eq(NotificationLog::getMerchantId, merchantId)
                .eq(NotificationLog::getStatus, "SENT")
                .orderByDesc(NotificationLog::getCreatedAt)
                .last("LIMIT " + Math.min(Math.max(limit, 1), 100)));
    }

    default List<NotificationLog> findRecent(int limit) {
        return selectList(Wrappers.<NotificationLog>lambdaQuery()
                .orderByDesc(NotificationLog::getCreatedAt)
                .last("LIMIT " + Math.min(Math.max(limit, 1), 200)));
    }

    /** page 为 0-based。 */
    default Page<NotificationLog> searchRecent(int page, int size) {
        return searchRecent(page, size, null, null, null, null);
    }

    /**
     * 运营消息记录筛选进 SQL。此前无任何筛选且混入 OPS 内部信，外部渠道 FAILED
     * 行与站内信同标题混排，运营无法区分重复/失败/已受理。运营面只看消费者/商户。
     */
    default Page<NotificationLog> searchRecent(int page, int size, String q, String audience,
                                               String channel, String status) {
        var query = Wrappers.<NotificationLog>lambdaQuery()
                .in(NotificationLog::getAudience, java.util.List.of("CONSUMER", "MERCHANT"))
                .orderByDesc(NotificationLog::getCreatedAt)
                .orderByDesc(NotificationLog::getId);
        if (audience != null && !audience.isBlank()) {
            query.eq(NotificationLog::getAudience, audience.trim().toUpperCase());
        }
        if (channel != null && !channel.isBlank()) {
            query.eq(NotificationLog::getChannel, channel.trim().toUpperCase());
        }
        if (status != null && !status.isBlank()) {
            query.eq(NotificationLog::getStatus, status.trim().toUpperCase());
        }
        if (q != null && !q.isBlank()) {
            String kw = "%" + q.trim().replace("\\", "\\\\")
                    .replace("%", "\\%").replace("_", "\\_") + "%";
            query.and(w -> w.apply("title LIKE {0} ESCAPE '\\'", kw)
                    .or().apply("body LIKE {0} ESCAPE '\\'", kw)
                    .or().apply("biz_id LIKE {0} ESCAPE '\\'", kw)
                    .or().apply("merchant_id LIKE {0} ESCAPE '\\'", kw));
        }
        return selectPage(new Page<>(page + 1L, size), query);
    }

    /**
     * V607 营销频控计数：窗口内该用户已落站内信的营销类通知数（category 快照口径）。
     * 只数 IN_APP——一次营销发送的站内信行是其计数凭据，外部渠道行不重复计。
     */
    default long countMarketingInAppBetween(Long userId, java.time.Instant from, java.time.Instant to) {
        Long c = selectCount(Wrappers.<NotificationLog>lambdaQuery()
                .eq(NotificationLog::getUserId, userId)
                .eq(NotificationLog::getChannel, "IN_APP")
                .in(NotificationLog::getCategory, java.util.List.of("RECALL", "MARKETING"))
                .ge(NotificationLog::getCreatedAt, from)
                .lt(NotificationLog::getCreatedAt, to));
        return c == null ? 0L : c;
    }

    /** W-6：全部已读必须与 countUnreadConsumer 同口径全量更新，不受最近100条列表上限。 */
    @Update("""
            UPDATE notification_log SET read_at = #{readAt}
            WHERE audience = 'CONSUMER' AND channel = 'IN_APP'
              AND user_id = #{userId} AND read_at IS NULL
            """)
    int markConsumerAllRead(@Param("userId") Long userId, @Param("readAt") java.time.Instant readAt);

    default long countUnreadConsumer(Long userId) {
        Long c = selectCount(Wrappers.<NotificationLog>lambdaQuery()
                .eq(NotificationLog::getAudience, "CONSUMER")
                .eq(NotificationLog::getUserId, userId)
                .eq(NotificationLog::getChannel, "IN_APP")
                .isNull(NotificationLog::getReadAt));
        return c == null ? 0L : c;
    }

    default long countUnreadMerchant(String merchantId) {
        Long c = selectCount(Wrappers.<NotificationLog>lambdaQuery()
                .eq(NotificationLog::getAudience, "MERCHANT")
                .eq(NotificationLog::getMerchantId, merchantId)
                .eq(NotificationLog::getStatus, "SENT")
                .isNull(NotificationLog::getReadAt));
        return c == null ? 0L : c;
    }

    /** M5：多商户聚合消息列表（组织上下文为空=全部绑定商户），口径同 findMerchantRecent。 */
    default List<NotificationLog> findMerchantRecentIn(java.util.Collection<String> merchantIds, int limit) {
        if (merchantIds == null || merchantIds.isEmpty()) {
            return List.of();
        }
        return selectList(Wrappers.<NotificationLog>lambdaQuery()
                .eq(NotificationLog::getAudience, "MERCHANT")
                .in(NotificationLog::getMerchantId, merchantIds)
                .eq(NotificationLog::getStatus, "SENT")
                .orderByDesc(NotificationLog::getCreatedAt)
                .orderByDesc(NotificationLog::getId)
                .last("LIMIT " + Math.min(Math.max(limit, 1), 100)));
    }

    /**
     * M13：按人未读数——存量共享 read_at 非空视为已读（历史口径保留），
     * 且本人无 merchant_notification_read 行才算未读。
     */
    @Select("""
            <script>
            SELECT COUNT(*) FROM notification_log n
            WHERE n.audience = 'MERCHANT' AND n.status = 'SENT'
              AND n.merchant_id IN
              <foreach collection="merchantIds" item="mid" open="(" separator="," close=")">#{mid}</foreach>
              AND n.read_at IS NULL
              AND NOT EXISTS (SELECT 1 FROM merchant_notification_read r
                              WHERE r.notification_id = n.id AND r.user_id = #{userId})
            </script>
            """)
    long countUnreadMerchantForUser(@Param("merchantIds") java.util.Collection<String> merchantIds,
                                    @Param("userId") Long userId);

    /** M13：本人对这批消息的已读行（notification_id -> read_at 原始值）。 */
    @Select("""
            <script>
            SELECT notification_id, read_at FROM merchant_notification_read
            WHERE user_id = #{userId} AND notification_id IN
            <foreach collection="notificationIds" item="nid" open="(" separator="," close=")">#{nid}</foreach>
            </script>
            """)
    List<java.util.Map<String, Object>> findMerchantReadRows(
            @Param("userId") Long userId,
            @Param("notificationIds") java.util.Collection<Long> notificationIds);

    /** M13：写本人已读行，重复标记幂等。 */
    @Insert("""
            INSERT INTO merchant_notification_read (notification_id, user_id, read_at)
            VALUES (#{notificationId}, #{userId}, now())
            ON CONFLICT (notification_id, user_id) DO NOTHING
            """)
    int insertMerchantRead(@Param("notificationId") Long notificationId, @Param("userId") Long userId);

    default List<NotificationLog> findOpsRecent(Long userId, int limit) {
        return selectList(Wrappers.<NotificationLog>lambdaQuery()
                .eq(NotificationLog::getAudience, "OPS")
                .eq(NotificationLog::getUserId, userId)
                .orderByDesc(NotificationLog::getCreatedAt)
                .last("LIMIT " + Math.min(Math.max(limit, 1), 100)));
    }

    /** 未读运营站内信，按时间倒序；limit 上限 500。 */
    default List<NotificationLog> findOpsUnread(Long userId, int limit) {
        return selectList(Wrappers.<NotificationLog>lambdaQuery()
                .eq(NotificationLog::getAudience, "OPS")
                .eq(NotificationLog::getUserId, userId)
                .isNull(NotificationLog::getReadAt)
                .orderByDesc(NotificationLog::getCreatedAt)
                .last("LIMIT " + Math.min(Math.max(limit, 1), 500)));
    }

    default long countUnreadOps(Long userId) {
        Long c = selectCount(Wrappers.<NotificationLog>lambdaQuery()
                .eq(NotificationLog::getAudience, "OPS")
                .eq(NotificationLog::getUserId, userId)
                .isNull(NotificationLog::getReadAt));
        return c == null ? 0L : c;
    }
}
