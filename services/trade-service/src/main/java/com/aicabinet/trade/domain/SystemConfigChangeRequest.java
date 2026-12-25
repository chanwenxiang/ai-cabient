package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.Instant;
import lombok.Getter;
import lombok.Setter;

/**
 * 危险配置双人复核待审单（V620）：批准前不生效；old/new 存原值（与 system_config 同级敏感度），
 * 列表/预览展示时由服务层脱敏，批准时以 new_value 原值生效。
 */
@TableName("system_config_change_request")
@Getter
@Setter
public class SystemConfigChangeRequest {

    @TableId(type = IdType.AUTO)
    private Long requestId;
    private String configKey;
    /** UPSERT / DELETE */
    private String action;
    private String oldValue;
    private String newValue;
    private String description;
    private String reason;
    private String previewSnapshot;
    private Long requesterId;
    /** PENDING / APPROVED / REJECTED / EXPIRED（超 72 小时时效，V628） */
    private String status;
    private Long reviewerId;
    private String reviewNote;
    private Instant createdAt;
    private Instant reviewedAt;
}
