package com.aicabinet.common.dto;

import jakarta.validation.constraints.NotBlank;

import java.time.Instant;

public record DeviceOpsCommandRequest(
        /** OPEN_DOOR | LOCK | UNLOCK | REBOOT | SET_TEMP */
        @NotBlank String command,
        String reason,
        /** SET_TEMP 时必填，单位 °C */
        Integer targetTempC,
        /** LOCK 时可选锁因枚举：MAINTENANCE（维修）| MANUAL（人工停售）；缺省 MANUAL */
        String reasonCode,
        /** LOCK 且 reasonCode=MAINTENANCE 时预计恢复时间（消费者文案展示） */
        Instant expectedRecoveryAt
) {
    public DeviceOpsCommandRequest(String command, String reason) {
        this(command, reason, null, null, null);
    }

    public DeviceOpsCommandRequest(String command, String reason, Integer targetTempC) {
        this(command, reason, targetTempC, null, null);
    }
}
