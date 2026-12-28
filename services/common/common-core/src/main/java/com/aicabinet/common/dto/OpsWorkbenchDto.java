package com.aicabinet.common.dto;

import java.util.List;

public record OpsWorkbenchDto(
        long openDisputes,
        long overdueDisputes,
        long offlineDevices,
        long lowStockItems,
        long pendingReplenishments,
        long staleSessions,
        /** 对账差异数；null = 设备域受限未统计（对账无设备归属），勿当 0 渲染。 */
        Long reconciliationMismatches,
        long splitExceptions,
        long inTransitOverdue,
        List<OpsActionItemDto> actionItems,
        /** 投放柜中未锁机（在售）数；在库/退役柜不计 */
        long devicesOnSale,
        /** 投放柜中锁机停售数；在库/退役柜不计 */
        long devicesSalesLocked,
        /** 待支付订单数 */
        long pendingUnpaidOrders
) {}
