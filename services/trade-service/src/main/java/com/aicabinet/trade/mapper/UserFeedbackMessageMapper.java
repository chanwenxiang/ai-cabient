package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.UserFeedbackMessage;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface UserFeedbackMessageMapper extends BaseTradeMapper<UserFeedbackMessage> {

    default List<UserFeedbackMessage> findByFeedbackIdOrderByCreatedAtAsc(Long feedbackId) {
        return selectList(Wrappers.<UserFeedbackMessage>lambdaQuery()
                .eq(UserFeedbackMessage::getFeedbackId, feedbackId)
                .orderByAsc(UserFeedbackMessage::getCreatedAt)
                .orderByAsc(UserFeedbackMessage::getMessageId)
                .last("LIMIT 200"));
    }

    /** 列表页批量取消息串（运营页一页 / 消费者 mine 一次 IN 查询，避免逐行 N+1）。 */
    default List<UserFeedbackMessage> findByFeedbackIdsOrderByCreatedAtAsc(
            java.util.Collection<Long> feedbackIds) {
        if (feedbackIds == null || feedbackIds.isEmpty()) {
            return List.of();
        }
        return selectList(Wrappers.<UserFeedbackMessage>lambdaQuery()
                .in(UserFeedbackMessage::getFeedbackId, feedbackIds)
                .orderByAsc(UserFeedbackMessage::getCreatedAt)
                .orderByAsc(UserFeedbackMessage::getMessageId));
    }
}
