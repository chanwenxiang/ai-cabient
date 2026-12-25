package com.aicabinet.trade.mapper;

import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 单柜月度 P&amp;L 只读聚合（2026-12-24）。全部按 device_id 分组一次取回，禁止逐柜 N+1。
 * 返回行沿用仓内 c0/c1/... 列约定（见 CabinetOrderMapper.selectRevenueDailyByDeviceSince）。
 *
 * <p>状态集必须由调用方传入同源常量：订单传 CommissionBaseCalc.COUNTABLE_STATUSES，
 * 分账传 RevenueSplitStatuses.EARNED，禁止在本文件另写状态清单（P1-24/P1-38 教训）。
 * deviceIds 由调用方先过 MerchantScopeService 范围解析后下推，恒为非空集合。</p>
 */
@Mapper
public interface CabinetMonthlyPnlMapper {

    /** c0=deviceId, c1=可计订单数, c2=成交净额(分)。净额公式与 CabinetOrderMapper.sumNetRevenue 逐字同源。 */
    List<LinkedHashMap<String, Object>> selectOrderAgg(
            @Param("deviceIds") Collection<String> deviceIds,
            @Param("start") Instant start,
            @Param("end") Instant end,
            @Param("statuses") Collection<String> statuses);

    /** c0=deviceId, c1=售出件数, c2=有成本件数, c3=COGS(分)。COGS 公式与 sumCogsCountable 同源。 */
    List<LinkedHashMap<String, Object>> selectLineAgg(
            @Param("deviceIds") Collection<String> deviceIds,
            @Param("start") Instant start,
            @Param("end") Instant end,
            @Param("statuses") Collection<String> statuses);

    /** c0=deviceId, c1=商户分账(分，收益口径)。 */
    List<LinkedHashMap<String, Object>> selectSplitAgg(
            @Param("deviceIds") Collection<String> deviceIds,
            @Param("start") Instant start,
            @Param("end") Instant end,
            @Param("statuses") Collection<String> statuses);

    /** c0=deviceId, c1=点位租金应付合计(分), c2=非 VOID 账单数。 */
    List<LinkedHashMap<String, Object>> selectRentAgg(
            @Param("deviceIds") Collection<String> deviceIds,
            @Param("billMonth") String billMonth);

    /** c0=deviceId, c1=数据费账单合计(分，向商户收取、备查), c2=非 VOID 账单数。 */
    List<LinkedHashMap<String, Object>> selectDataFeeAgg(
            @Param("deviceIds") Collection<String> deviceIds,
            @Param("billMonth") String billMonth);

    /** c0=deviceId, c1=货损成本合计(分), c2=货损件数, c3=cost_cents 为空的报损单数。 */
    List<LinkedHashMap<String, Object>> selectWriteOffAgg(
            @Param("deviceIds") Collection<String> deviceIds,
            @Param("start") Instant start,
            @Param("end") Instant end);

    /**
     * c0=deviceId, c1=当月完成补货任务数, c2=里程未知任务数, c3=分摊里程(米)。
     * 里程源 = replenishment_route.total_distance_m（路线总里程），按路线内完成任务的
     * distinct 柜机数均摊到单柜；同柜同路线多任务只摊一份。无路线/路线无里程的任务计入 c2。
     */
    List<LinkedHashMap<String, Object>> selectMileageAgg(
            @Param("deviceIds") Collection<String> deviceIds,
            @Param("start") Instant start,
            @Param("end") Instant end);
}
