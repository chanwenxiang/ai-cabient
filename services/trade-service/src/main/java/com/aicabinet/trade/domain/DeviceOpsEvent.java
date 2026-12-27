package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.Instant;
import lombok.Getter;
import lombok.Setter;

@TableName("device_ops_event")
@Getter
@Setter
public class DeviceOpsEvent {
    @TableId(type = IdType.AUTO)
    private Long eventId;
    private String deviceId;
    private String eventType;
    private String severity;
    private String title;
    private String detail;
    private Instant createdAt;
    /** V652：柜机盘点提交幂等键（clientRequestNo）；非盘点事件恒 null，唯一索引只约束非空。 */
    private String stocktakeClientRequestNo;
    /** V652：盘点提交操作人，幂等键绑定操作人核对用。 */
    private Long stocktakeOperatorId;
    /** V652：盘点提交明细指纹（柜机+操作人+明细 SHA-256），同键异载荷 409 核对用。 */
    private String stocktakePayloadFingerprint;

}
