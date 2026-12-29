package com.aicabinet.common.dto;

import java.time.Instant;
import java.util.List;

/** 备货单详情（CB-104）：头信息 + 明细 + 汇总，锁定前可改量/加品/移除。 */
public record MerchantPrepOrderDetailDto(
        Long prepOrderId,
        String deviceId,
        String deviceName,
        String deviceAddress,
        String status,
        Instant generatedAt,
        Instant lockedAt,
        Instant cancelledAt,
        Long taskId,
        Long outboundId,
        String remark,
        int itemCount,
        int suggestUnits,
        int confirmUnits,
        int uncheckedCount,
        List<MerchantPrepOrderItemDto> items,
        /** M21：明细乐观并发令牌（skuId:confirmQty:checked 哈希），保存时回传校验。 */
        String itemsVersion
) {
    /** 旧构造器兼容（存量构造点/测试）：itemsVersion 为空。 */
    public MerchantPrepOrderDetailDto(Long prepOrderId, String deviceId, String deviceName,
                                      String deviceAddress, String status, Instant generatedAt,
                                      Instant lockedAt, Instant cancelledAt, Long taskId,
                                      Long outboundId, String remark, int itemCount,
                                      int suggestUnits, int confirmUnits, int uncheckedCount,
                                      List<MerchantPrepOrderItemDto> items) {
        this(prepOrderId, deviceId, deviceName, deviceAddress, status, generatedAt, lockedAt,
                cancelledAt, taskId, outboundId, remark, itemCount, suggestUnits, confirmUnits,
                uncheckedCount, items, null);
    }
}
