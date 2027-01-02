package com.aicabinet.trade.mapper;

import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/** 运营后台备货单列表查询行（PrepOrderMapper.searchOpsPage 投影）。 */
@Getter
@Setter
public class OpsPrepOrderRow {
    private Long prepOrderId;
    private String deviceId;
    private String deviceName;
    private String merchantId;
    private String merchantName;
    private String status;
    private Instant generatedAt;
    private Instant lockedAt;
    private Instant cancelledAt;
    private Instant completedAt;
    private Long taskId;
    private Long outboundId;
    private String remark;
    private Integer itemCount;
    private Integer suggestUnits;
    private Integer confirmUnits;
}
