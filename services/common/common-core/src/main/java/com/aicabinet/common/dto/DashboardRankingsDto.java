package com.aicabinet.common.dto;

import java.time.Instant;
import java.util.List;

/**
 * 首页排行榜（CB-110）：商品/货柜/商户 Top N，与销售报表同口径（同一 SQL 分组/状态/净额口径）。
 * 空数据返回空列表（前端展示「暂无数据」，不以 0 冒充）；basis/asOf 随包下发。
 */
public record DashboardRankingsDto(
        List<SalesReportRowDto> products,
        List<SalesReportRowDto> cabinets,
        List<SalesReportRowDto> merchants,
        String basis,
        Instant asOf,
        int days
) {}
