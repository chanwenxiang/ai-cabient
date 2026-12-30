package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.IdType;
import java.time.Instant;
import lombok.Getter;
import lombok.Setter;

@TableName("device_fault_report")
@Getter
@Setter
public class DeviceFaultReport {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    private String deviceId;

    private String issueType;

    private String description;

    /** C-12：结构化联系电话（与 description 分离，便于脱敏与查询）。 */
    private String contactPhone;

    /** V666 状态闭环：PENDING/PROCESSING/HANDLED/WITHDRAWN（存量默认 PENDING）。 */
    private String status;

    /** V666 关联的 DEVICE_FAULT 异常卡 id（同柜去重共用一张卡）；存量行为空。 */
    private String exceptionId;

    private Instant handledAt;

    /** V666 运营结案结果说明快照（异常 resolution 截断 512）。 */
    private String handleNote;

    private Instant createdAt;

    /** V672 消费者报修幂等键（同用户同键回放原单，含终态）；null=旧客户端。 */
    private String idempotencyKey;

    /** V672 载荷指纹 SHA-256 hex（同键异载荷 409）；与 idempotencyKey 同生同灭。 */
    private String payloadFingerprint;

}
