package com.aicabinet.common.dto;

/**
 * 运营台设备经营报表行。
 * 在订单/营收/会话汇总外附带点位与机况字段，便于外勤与运维筛选。
 *
 * <p>口径声明：本报表累计/今日营收是<b>毛额趋势口径</b>（SUM(total_amount_cents)，不滤状态、不减退款），
 * 用于趋势展示；财务毛利页/商户账单是<b>净额对账口径</b>（可计状态，实付/应收−退款），
 * 两者差异是设计口径，不是数据错误（MA-658 已在页面/接口文案显式标注）。</p>
 */
public record AdminDeviceReportDto(
        String deviceId,
        String deviceName,
        String onlineStatus,
        long orderTotal,
        long revenueTotalCents,
        long orderToday,
        long revenueTodayCents,
        long sessionTotal,
        long sessionActive,
        String merchantId,
        String merchantName,
        String routeCode,
        String address,
        boolean salesLocked,
        String salesLockReason,
        Integer currentTempC,
        String firmwareVersion,
        long avgOrderValueTodayCents,
        long avgOrderValueTotalCents,
        Double onlineRate7d
) {
    /** 兼容旧 9 字段构造。 */
    public AdminDeviceReportDto(
            String deviceId,
            String deviceName,
            String onlineStatus,
            long orderTotal,
            long revenueTotalCents,
            long orderToday,
            long revenueTodayCents,
            long sessionTotal,
            long sessionActive
    ) {
        this(
                deviceId,
                deviceName,
                onlineStatus,
                orderTotal,
                revenueTotalCents,
                orderToday,
                revenueTodayCents,
                sessionTotal,
                sessionActive,
                null,
                null,
                null,
                null,
                false,
                null,
                null,
                null,
                orderToday > 0 ? Math.round(revenueTodayCents / (double) orderToday) : 0,
                orderTotal > 0 ? Math.round(revenueTotalCents / (double) orderTotal) : 0,
                null
        );
    }
}
