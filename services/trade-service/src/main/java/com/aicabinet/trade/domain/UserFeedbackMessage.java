package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.Instant;
import lombok.Getter;
import lombok.Setter;

/**
 * 用户反馈追加式消息（V625）：运营回复不再覆盖 user_feedback.reply，
 * 每条回复落一行；reply 列保留为「最新一条」兼容既有展示。
 */
@TableName("user_feedback_message")
@Getter
@Setter
public class UserFeedbackMessage {

    @TableId(type = IdType.AUTO)
    private Long messageId;

    private Long feedbackId;

    /** PLATFORM / USER / SYSTEM */
    private String authorType;

    private Long authorId;

    private String body;

    @TableField(fill = FieldFill.INSERT)
    private Instant createdAt;
}
