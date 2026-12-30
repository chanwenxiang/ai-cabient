package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.Instant;
import lombok.Getter;
import lombok.Setter;

/**
 * 消费者争议补充证据幂等凭证（V672）：补充为追加型操作、无单据行可挂键，
 * 凭证行与附图绑定/说明消息同事务落库；同用户同键同载荷回放不重复追加，
 * 同键异载荷 409。只存键/指纹/争议单/消息 id，不存说明原文。
 */
@TableName("dispute_supplement_idempotency")
@Getter
@Setter
public class DisputeSupplementIdempotency {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    private String idempotencyKey;

    private String ticketId;

    private String payloadFingerprint;

    /** 本次补充落的 USER 消息 id；纯附图补充为 null。 */
    private Long messageId;

    private Instant createdAt;
}
