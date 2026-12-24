package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * 设备结算驱动型内部端点独立凭据（P2 一机一密兼容层，2026-12-24）：
 * edge-results / door-event / gravity-deltas 三个可驱动结算的内部端点专用。
 *
 * <p>与 {@link DeviceHttpCredential}（OTA/screen-content/ad-play 设备面）拆表、
 * 拆 secret：作用域隔离——设备面 secret 泄露不能驱动结算，结算 secret 轮换
 * 不打断 OTA。明文 secret 仅签发响应一次性返回，本表只存随机盐 +
 * sha256(salt:secret)，绝不存明文。</p>
 */
@Getter
@Setter
@TableName("device_settlement_credential")
public class DeviceSettlementCredential {
    @TableId(type = IdType.INPUT)
    private String deviceId;

    /** 随机盐（hex，16 字节）；吊销时与 hash 一并清空。 */
    private String secretSalt;
    /** sha256(secretSalt + ":" + secret) 的 hex；吊销时清空。 */
    private String secretHash;
    private String status;
    private Long issuedBy;
    private Instant issuedAt;
    private Instant rotatedAt;
    private Instant revokedAt;
    private String revokeReason;
}
