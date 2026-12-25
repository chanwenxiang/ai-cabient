package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.Instant;
import lombok.Getter;
import lombok.Setter;

/**
 * 设备事件 durable outbox 行（V596，P2 识别/开门通知）。
 *
 * <p>gateway 转发识别结果 / 开门失败通知到 trade 失败时入队本表，trade 定时重试投递；
 * 超限转 DEAD 并上报运营卡。{@code bizKey} 为不可变业务元素构成的幂等键，唯一索引防重复入队。</p>
 */
@TableName("device_event_outbox")
@Getter
@Setter
public class DeviceEventOutbox {

    public static final String TYPE_RECOGNITION = "RECOGNITION";
    public static final String TYPE_OPEN_FAILED = "OPEN_FAILED";
    /** 归一化前原始识别报文 inbox（V611）：投递落 jiangyi_recognition_report 留档。 */
    public static final String TYPE_RECOGNITION_RAW = "RECOGNITION_RAW";

    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_FAILED = "FAILED";
    public static final String STATUS_SENT = "SENT";
    public static final String STATUS_DEAD = "DEAD";

    @TableId(type = IdType.AUTO)
    private Long id;

    private String eventType;

    private String bizKey;

    private String sessionId;

    private String deviceId;

    private String payloadJson;

    private String status;

    private int retryCount;

    private Instant nextRetryAt;

    private String lastError;

    private Instant createdAt;

    private Instant updatedAt;

    private Instant sentAt;

    /** DEAD 上报运营卡的时刻：上报成功才 CAS 写；NULL=尚未提醒（调度重扫重试）。 */
    private Instant deadAlertedAt;
}
