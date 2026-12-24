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
}
