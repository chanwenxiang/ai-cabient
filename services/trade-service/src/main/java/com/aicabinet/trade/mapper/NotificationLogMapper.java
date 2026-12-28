package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.NotificationLog;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import java.util.Optional;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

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
        return selectPage(new Page<>(page + 1L, size),
                Wrappers.<NotificationLog>lambdaQuery().orderByDesc(NotificationLog::getCreatedAt));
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
