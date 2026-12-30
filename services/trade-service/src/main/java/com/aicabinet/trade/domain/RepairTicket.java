package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.Instant;
import lombok.Getter;
import lombok.Setter;

@TableName("repair_ticket")
@Getter
@Setter
public class RepairTicket {

    @TableId(type = IdType.AUTO)
    private Long ticketId;
    private String deviceId;
    /** 设备名称冗余 */
    private String deviceName;
    /** 商户 ID 冗余 */
    private String merchantId;
    /** 商户名称冗余 */
    private String merchantName;
    private String title;
    private String faultType;
    private String status;
    private String assignee;
    private String priority;
    private String remark;
    private Long createdBy;
    @TableField(fill = FieldFill.INSERT)
    private Instant createdAt;
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private Instant updatedAt;
    private Instant closedAt;
    /** 工单来源：OPS 平台创建（存量默认）/ MERCHANT 商户申请（V665）。 */
    private String source;
    /** V672 商户维修创建幂等键（同创建人同键回放原单）；null=平台建单/旧客户端。 */
    private String idempotencyKey;
    /** V672 载荷指纹 SHA-256 hex（同键异载荷 409）；与 idempotencyKey 同生同灭。 */
    private String payloadFingerprint;

    @TableLogic(value = "false", delval = "true")
    @TableField("is_deleted")
    private Boolean deleted;

}
