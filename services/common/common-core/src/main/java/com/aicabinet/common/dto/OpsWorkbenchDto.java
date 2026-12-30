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
        long pendingUnpaidOrders,
        /**
         * 待处理商户维修申请数（source=MERCHANT 且 status=OPEN，与维修工单页
         * source=MERCHANT&status=OPEN 下钻同口径）；null = 无维修工单查看权限未统计，勿当 0 渲染。
         */
        Long pendingMerchantRepairRequests
) {
    /** 兼容旧构造（无商户维修申请计数）：按未统计 null。 */
    public OpsWorkbenchDto(
            long openDisputes,
            long overdueDisputes,
            long offlineDevices,
            long lowStockItems,
            long pendingReplenishments,
            long staleSessions,
            Long reconciliationMismatches,
            long splitExceptions,
            long inTransitOverdue,
            List<OpsActionItemDto> actionItems,
            long devicesOnSale,
            long devicesSalesLocked,
            long pendingUnpaidOrders) {
        this(openDisputes, overdueDisputes, offlineDevices, lowStockItems,
                pendingReplenishments, staleSessions, reconciliationMismatches,
                splitExceptions, inTransitOverdue, actionItems, devicesOnSale,
                devicesSalesLocked, pendingUnpaidOrders, null);
    }
}
