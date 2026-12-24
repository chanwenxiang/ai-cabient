package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.IdType;
import com.aicabinet.trade.config.JsonStringTypeHandler;
import java.time.Instant;
import lombok.Getter;
import lombok.Setter;

@TableName(value = "dispute_ticket", autoResultMap = true)
@Getter
@Setter
public class DisputeTicket {

    @TableId(type = IdType.INPUT)
    private String ticketId;

    private String sessionId;

    /**
     * 仅由「带设备范围的联表查询」回填（{@code DisputeTicketMapper#findByStatusAndDeviceIds…}）。
     * 非表列；这样工作台不必再为每行做一次 {@code sessionRepository.findById} 的 N+1。
     */
    @TableField(exist = false)
    private String sessionDeviceId;

    private String reason;

    private String status;

    private String category = "RECOGNITION";

    /** P0-P3（V625 统一；历史 URGENT/HIGH/NORMAL/LOW 读侧归一）。 */
    private String priority = "P2";

    @TableField(typeHandler = JsonStringTypeHandler.class)
    private String items;

    @TableField(typeHandler = JsonStringTypeHandler.class)
    private String resolutionItems;

    private Instant createdAt;

    private Instant resolvedAt;

    private Instant slaDueAt;

    private Instant slaReminderAt;

    private Instant slaAlertedAt;

    private String operatorNote;

    /** 处理人展示名（结案时写入，问责用） */
    private String assignee;

    private Instant closedAt;

    private Instant reopenedAt;

    /** LOW_CONF / EMPTY / UNMAPPED / NEED_REVIEW / WHITELIST */
    private String reviewCode;

    /** JSON array of vision detected class names (unmapped hints). */
    private String detectedClasses;

    /** V605 争议裁决责任方 PLATFORM/MERCHANT/VENDOR/CONSUMER（默认 MERCHANT）。 */
    private String responsibilityParty = "MERCHANT";

    /** V625 处理人用户 ID（assignee 为展示名，满意度报表按此聚合）。 */
    private Long handlerId;

    /** V625 消费者满意度 1-5，结案后一次幂等。 */
    private Integer satisfactionRating;

    private String satisfactionComment;

    private Instant satisfactionRatedAt;

}
