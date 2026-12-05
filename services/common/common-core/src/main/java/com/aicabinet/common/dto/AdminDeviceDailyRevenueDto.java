package com.aicabinet.common.dto;

/**
 * CB-018①：柜机×日营收序列单行（设备报表「近 N 日营收趋势」数据源）。
 *
 * <p><b>口径声明（P3-68 / P2-91，2026-12-05）：</b>本序列是<b>毛额</b>——
 * {@code SUM(total_amount_cents)} 不过滤订单状态、不减退款。日序列求和可与设备报表
 * 累计/今日营收（同为毛额）对平，<b>但与商户月账单/财务看板对不平，这是设计而不是 bug</b>。</p>
 *
 * <p>营收对账的唯一事实源是<b>净额</b>口径：冻结毛额(paid>0，回落成交额) − 退款、仅计
 * {@code CommissionBaseCalc.COUNTABLE_STATUSES}（FinanceReportService / FundBillService，P1-24 起同源）。
 * 本毛额只作 <b>ROI / 趋势展示用，不对账</b>；两者差异由 formula_version（V545）与声明分隔。</p>
 */
public record AdminDeviceDailyRevenueDto(
        String deviceId,
        /** Asia/Shanghai 日历日（yyyy-MM-dd）。 */
        String date,
        long revenueCents,
        long orderCount
) {}
