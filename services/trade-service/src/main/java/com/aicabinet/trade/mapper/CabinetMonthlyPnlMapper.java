package com.aicabinet.trade.mapper;

import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 单柜月度 P&amp;L 只读聚合（2026-12-24；7-6 公式/排序/分页 SQL 化）。
 *
 * <p>一条查询完成各分项聚合 + P&amp;L 公式
 * （销售毛利 − 商户分账 − 点位租金 − 货损 − 里程折钱）+ pnl 升序排序 + 分页，
 * 不再把全量柜机行拉进 JVM 组装排序切片。返回行列名见 XML（device_id 起，
 * 金额整数分，total_rows 为窗口总数）。
 *
 * <p>状态集必须由调用方传入同源常量：订单传 CommissionBaseCalc.COUNTABLE_STATUSES，
 * 分账传 RevenueSplitStatuses.EARNED，禁止在本文件另写状态清单（P1-24/P1-38 教训）。
 * deviceIds=null 不限范围（全局/预警全平台）；空集由调用方短路
 * （XML 对空集不加 IN，直调空集会变成全平台，禁止）。
 * centsPerKm=null 表示里程单价未配，只报米数不折钱（mileage_cost_cents 为 null）。</p>
 */
@Mapper
public interface CabinetMonthlyPnlMapper {

    /**
     * 单柜 P&amp;L 行（pnl_cents 升序、device_id 次序键），limit=null 不分页（预警全量）。
     * 含当月零活动柜（device_info 左连接，租金-only 亏损也要可见）。
     */
    List<LinkedHashMap<String, Object>> selectPnlRows(
            @Param("deviceIds") Collection<String> deviceIds,
            @Param("start") Instant start,
            @Param("end") Instant end,
            @Param("billMonth") String billMonth,
            @Param("countableStatuses") Collection<String> countableStatuses,
            @Param("splitStatuses") Collection<String> splitStatuses,
            @Param("centsPerKm") Integer centsPerKm,
            @Param("includeDataFee") boolean includeDataFee,
            @Param("limit") Integer limit,
            @Param("offset") long offset);

    /** 历史月连续负月回溯：只取 device_id/pnl_cents（c0/c1），公式同 {@link #selectPnlRows}。 */
    List<LinkedHashMap<String, Object>> selectPnlCents(
            @Param("deviceIds") Collection<String> deviceIds,
            @Param("start") Instant start,
            @Param("end") Instant end,
            @Param("billMonth") String billMonth,
            @Param("countableStatuses") Collection<String> countableStatuses,
            @Param("splitStatuses") Collection<String> splitStatuses,
            @Param("centsPerKm") Integer centsPerKm,
            @Param("includeDataFee") boolean includeDataFee);

    /** 空页补总数：范围内柜机数（与 selectPnlRows 的 device_info 基表同口径）。 */
    long selectPnlCount(@Param("deviceIds") Collection<String> deviceIds);
}
