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
    /** PENDING / APPROVED / REJECTED / EXPIRED（超 72 小时时效，V628）
     *  / WITHDRAWN（申请人撤回，V639）/ BREAK_GLASS_PENDING（超管破窗待延迟生效，V639） */
    private String status;
    private Long reviewerId;
    private String reviewNote;
    private Instant createdAt;
    private Instant reviewedAt;
    /** V639 破窗标记：APPROVED 且 breakGlass=true 表示单人破窗生效（reviewer 恒空）。 */
    private Boolean breakGlass;
    /** V639 破窗原因（必填，强审计+通知原文）。 */
    private String breakGlassReason;
    /** V639 破窗延迟生效时刻（申请+1h）；到期前可撤回，到期由扫描生效。 */
    private Instant effectiveAt;
}
