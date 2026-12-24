package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.Instant;

/**
 * 商户 P0 事件告警台账（V626，第六轮路A）：离线 / 停售「必达」的状态机落库。
 *
 * <p>此前边沿标记（Redis）在<b>发送前</b>落、TTL 30 天：微信推送失败 / 无订阅者 /
 * 抖动防抖压掉时，本次事件在恢复前永远不再报。现以本表为事实源：事件发生先落
 * PENDING，商户腿真的送达才 SENT + 落边沿标记；失败保留 PENDING 由巡检补报；
 * 未确认（acked_at 为空）超阈走短信兜底（限频 + 全局配额）；商户确认 ACKED 后
 * 停一切兜底；设备恢复 / 解锁 RESOLVED，下次同类事件新建一行重新计时。</p>
 *
 * <p>状态机：PENDING → SENT → ACKED → RESOLVED（PENDING/SENT 亦可直接
 * ACKED/RESOLVED）。同柜同类型至多一行活跃（PENDING/SENT/ACKED，部分唯一索引）。</p>
 */
@Data
@TableName("merchant_incident_alert")
public class MerchantIncidentAlert {

    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_SENT = "SENT";
    public static final String STATUS_ACKED = "ACKED";
    public static final String STATUS_RESOLVED = "RESOLVED";

    @TableId(type = IdType.AUTO)
    private Long id;

    private String deviceId;

    /** DEVICE_OFFLINE / SALES_LOCKED（与订阅偏好 alert_type 同词表）。 */
    private String alertType;

    private String status = STATUS_PENDING;

    private String title;

    private String detail;

    /** 事件首次发现时刻（短信兜底计时锚点，不随补报刷新）。 */
    private Instant firstSeenAt;

    private Instant lastAttemptAt;

    private int attemptCount;

    /** 运营腿（钉钉/企微/邮件）首次送达时刻；非空后补报不再重复刷运营。 */
    private Instant opsSentAt;

    /** 商户腿（微信订阅）首次送达时刻；边沿标记只在此后落。 */
    private Instant merchantSentAt;

    private Instant ackedAt;

    private Long ackedByUserId;

    private Instant lastSmsAt;

    private int smsCount;

    private Instant resolvedAt;

    private Instant createdAt;

    private Instant updatedAt;
}
