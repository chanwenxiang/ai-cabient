package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.CabinetOrderLine;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface CabinetOrderLineMapper extends BaseTradeMapper<CabinetOrderLine> {

    /**
     * 商户账单（图4 对照，2026-10-15）：按日聚合 销售额/销售量/成本。
     * c0=day(yyyy-MM-DD)，c1=qty，c2=salesCents，c3=cogsCents，c4=orderCount。
     * deviceIds：null=不过滤；空集合=无可见设备（上层短路）；单元素=指定设备。
     */
    /**
     * v1 活动核销限制（CB-082）：统计某活动已核销的订单数；userId 非空时只算该用户。
     * 订单行带 activity_id 即视为该活动已核销。
     *
     * <p>R20-13：必须排除 {@code PENDING}/{@code CANCELLED}。旧实现只要行上有 activity_id 就计数，
     * 于是「下单未支付」「下单后取消」都白占名额：user_limit=1 的用户只要留着一张未支付单，
     * 就再也享受不到该活动价（且放开名额要靠他自己去取消，运营无从干预）。
     * 未支付单在关门超时后才会转 CANCELLED，中间那段窗口正是最常见的自助结算期。
     */
    @org.apache.ibatis.annotations.Select("""
        SELECT COUNT(DISTINCT l.order_id) FROM cabinet_order_line l
        JOIN cabinet_order o ON o.order_id = l.order_id
        WHERE l.activity_id = #{activityId}
          AND o.status NOT IN ('PENDING', 'CANCELLED')
          AND (#{userId} IS NULL OR o.user_id = #{userId})
        """)
    long countOrdersForActivity(@Param("activityId") Long activityId, @Param("userId") Long userId);

    /**
     * 同口径计数，但排除指定订单：争议改单重算时本单已带 activity_id，
     * 不排除会把自己算进 user_limit（user_limit=1 时反而丢失活动价）。
     */
    @org.apache.ibatis.annotations.Select("""
        SELECT COUNT(DISTINCT l.order_id) FROM cabinet_order_line l
        JOIN cabinet_order o ON o.order_id = l.order_id
        WHERE l.activity_id = #{activityId}
          AND o.status NOT IN ('PENDING', 'CANCELLED')
          AND (#{userId} IS NULL OR o.user_id = #{userId})
          AND l.order_id <> #{excludeOrderId}
        """)
    long countOrdersForActivityExcluding(@Param("activityId") Long activityId,
                                         @Param("userId") Long userId,
                                         @Param("excludeOrderId") String excludeOrderId);

    /**
     * 第五轮路A 活动日折扣额熔断：聚合窗口内订单行 activity_discount_cents（分）。
     * 与限购计数同口径排除 PENDING/CANCELLED；窗口由调用方按 Asia/Shanghai 业务日传入。
     */
    @org.apache.ibatis.annotations.Select("""
        SELECT COALESCE(SUM(l.activity_discount_cents), 0) FROM cabinet_order_line l
        JOIN cabinet_order o ON o.order_id = l.order_id
        WHERE l.activity_id = #{activityId}
          AND o.status NOT IN ('PENDING', 'CANCELLED')
          AND l.created_at >= #{from} AND l.created_at < #{to}
        """)
    long sumActivityDiscountCents(@Param("activityId") Long activityId,
                                  @Param("from") Instant from,
                                  @Param("to") Instant to);

    List<LinkedHashMap<String, Object>> selectMerchantBillSalesByDay(
            @Param("merchantIds") Collection<String> merchantIds,
            @Param("start") Instant start,
            @Param("end") Instant end,
            @Param("deviceIds") Collection<String> deviceIds);

    default List<Object[]> merchantBillSalesByDay(
            Collection<String> merchantIds, Instant start, Instant end, Collection<String> deviceIds) {
        return ColumnMapRows.toObjectRows(
                selectMerchantBillSalesByDay(merchantIds, start, end, deviceIds), 5);
    }

    /**
     * 商户账单：按日聚合退款（按订单 pay_channel 归桶）。
     * c0=day，c1=instantRefundCents（非余额渠道），c2=balanceRefundCents，c3=refundOrderCount。
     */
    List<LinkedHashMap<String, Object>> selectMerchantBillRefundsByDay(
            @Param("merchantIds") Collection<String> merchantIds,
            @Param("start") Instant start,
            @Param("end") Instant end,
            @Param("deviceIds") Collection<String> deviceIds);

    default List<Object[]> merchantBillRefundsByDay(
            Collection<String> merchantIds, Instant start, Instant end, Collection<String> deviceIds) {
        return ColumnMapRows.toObjectRows(
                selectMerchantBillRefundsByDay(merchantIds, start, end, deviceIds), 4);
    }

    /**
     * 商户月账单（C3）：按日聚合商户承担的券成本。c0=day，c1=merchantCouponCostCents。
     * 承担方口径同月结让利（MerchantSettlementBillMapper#sumPromotionDiscountByMerchant）：
     * coupon_definition.cost_bearer=PLATFORM 不扣商户，其余（含历史无承担方）按 MERCHANT。
     * 订单级聚合（不 join 订单行，防多行订单券额重复计数）；coupon_discount_cents 为
     * 部分退款比例摊后的剩余券额，与剩余行销售额同口径。
     */
    List<LinkedHashMap<String, Object>> selectMerchantBillCouponCostByDay(
            @Param("merchantIds") Collection<String> merchantIds,
            @Param("start") Instant start,
            @Param("end") Instant end,
            @Param("deviceIds") Collection<String> deviceIds);

    default List<Object[]> merchantBillCouponCostByDay(
            Collection<String> merchantIds, Instant start, Instant end, Collection<String> deviceIds) {
        return ColumnMapRows.toObjectRows(
                selectMerchantBillCouponCostByDay(merchantIds, start, end, deviceIds), 2);
    }

    default List<CabinetOrderLine> findByOrderId(String orderId) {
        return selectList(Wrappers.<CabinetOrderLine>lambdaQuery()
                .eq(CabinetOrderLine::getOrderId, orderId)
                .orderByAsc(CabinetOrderLine::getId));
    }

    default void deleteByOrderId(String orderId) {
        delete(Wrappers.<CabinetOrderLine>lambdaQuery().eq(CabinetOrderLine::getOrderId, orderId));
    }

    /** 订单商品件数（quantity 合计），用于列表「X 件」展示。 */
    default int sumQuantityByOrderId(String orderId) {
        if (orderId == null || orderId.isBlank()) {
            return 0;
        }
        return findByOrderId(orderId).stream().mapToInt(CabinetOrderLine::getQuantity).sum();
    }

    default Map<String, Integer> sumQuantityByOrderIds(Collection<String> orderIds) {
        Map<String, Integer> out = new LinkedHashMap<>();
        if (orderIds == null || orderIds.isEmpty()) {
            return out;
        }
        for (CabinetOrderLine line : selectList(Wrappers.<CabinetOrderLine>lambdaQuery()
                .in(CabinetOrderLine::getOrderId, orderIds))) {
            out.merge(line.getOrderId(), line.getQuantity(), Integer::sum);
        }
        return out;
    }

    /** 批量取订单行（列表摘要用，避免逐单 N+1 查询）。 */
    default List<CabinetOrderLine> findByOrderIds(Collection<String> orderIds) {
        if (orderIds == null || orderIds.isEmpty()) {
            return List.of();
        }
        return selectList(Wrappers.<CabinetOrderLine>lambdaQuery()
                .in(CabinetOrderLine::getOrderId, orderIds)
                .orderByAsc(CabinetOrderLine::getId));
    }

    long sumCogsSince(@Param("since") Instant since);

    long sumCogsTotal();

    List<LinkedHashMap<String, Object>> selectSumSoldQtyBySkuSince(
            @Param("deviceId") String deviceId, @Param("since") Instant since,
            @Param("statuses") Collection<String> statuses);

    /**
     * 设备维度销量（P1-30，2026-12-05）：状态集合**必须**传
     * {@link com.aicabinet.trade.service.CommissionBaseCalc#COUNTABLE_STATUSES}。
     *
     * <p>原实现只按时间过滤，退款/失败/取消单也计入销量 ⇒ {@code avgDaily} 被抬高、
     * {@code ropPoint} 偏高 ⇒ 过量补货压资金，且与结算 GMV 口径分叉。
     * 不在这里写死状态清单（跨语言口径必须单一来源，见 check:platform-margin-net-source 的教训）。
     */
    default List<Object[]> sumSoldQtyBySkuSince(String deviceId, Instant since, Collection<String> statuses) {
        return ColumnMapRows.toObjectRows(selectSumSoldQtyBySkuSince(deviceId, since, statuses), 2);
    }

    /** 设备×SKU 有销量自然日数（Asia/Shanghai），ROP 分母剔除售空/零销天。 */
    List<LinkedHashMap<String, Object>> selectActiveSalesDaysBySkuSince(
            @Param("deviceId") String deviceId, @Param("since") Instant since,
            @Param("statuses") Collection<String> statuses);

    default List<Object[]> activeSalesDaysBySkuSince(
            String deviceId, Instant since, Collection<String> statuses) {
        return ColumnMapRows.toObjectRows(
                selectActiveSalesDaysBySkuSince(deviceId, since, statuses), 2);
    }

    List<LinkedHashMap<String, Object>> selectSumSoldQtyAllSince(
            @Param("since") Instant since, @Param("statuses") Collection<String> statuses);

    /** 多柜 × SKU 窗口销量（CB-110 滞销视图）：一次批量取回，避免逐柜循环查。 */
    List<LinkedHashMap<String, Object>> selectSumSoldQtyByDeviceSkuSince(
            @Param("deviceIds") Collection<String> deviceIds,
            @Param("since") Instant since,
            @Param("statuses") Collection<String> statuses);

    default List<Object[]> sumSoldQtyByDeviceSkuSince(
            Collection<String> deviceIds, Instant since, Collection<String> statuses) {
        if (deviceIds == null || deviceIds.isEmpty()) {
            return List.of();
        }
        return ColumnMapRows.toObjectRows(
                selectSumSoldQtyByDeviceSkuSince(deviceIds, since, statuses), 3);
    }

    /** 全仓维度销量；状态集合同样必须与结算口径同源（见 {@link #sumSoldQtyBySkuSince}）。 */
    default List<Object[]> sumSoldQtyAllSince(Instant since, Collection<String> statuses) {
        return ColumnMapRows.toObjectRows(selectSumSoldQtyAllSince(since, statuses), 2);
    }

    /** 按 SKU + 自然日（Asia/Shanghai）聚合销量，供采购建议趋势预测使用（同样只计可结算状态）。 */
    List<LinkedHashMap<String, Object>> selectSoldQtyDailySince(
            @Param("since") Instant since, @Param("statuses") Collection<String> statuses);

    default List<Object[]> soldQtyDailySince(Instant since, Collection<String> statuses) {
        return ColumnMapRows.toObjectRows(selectSoldQtyDailySince(since, statuses), 3);
    }

    long sumCogsBetween(@Param("start") Instant start, @Param("end") Instant end);

    List<LinkedHashMap<String, Object>> selectSkuBreakdownSince(@Param("since") Instant since);

    default List<Object[]> skuBreakdownSince(Instant since) {
        return ColumnMapRows.toObjectRows(selectSkuBreakdownSince(since), 6);
    }

    /**
     * 选品诊断销量：只计可结算状态（调用方传 CommissionBaseCalc.COUNTABLE_STATUSES）。
     * 旧 selectSkuBreakdownSince 无状态过滤，未支付/取消/全额退款单也计销量——
     * 诊断面单独走本查询，不改旧查询以免影响其余调用方口径。
     */
    List<LinkedHashMap<String, Object>> selectSkuBreakdownSinceCountable(
            @Param("since") Instant since, @Param("statuses") Collection<String> statuses);

    default List<Object[]> skuBreakdownSinceCountable(Instant since, Collection<String> statuses) {
        return ColumnMapRows.toObjectRows(selectSkuBreakdownSinceCountable(since, statuses), 6);
    }

    List<LinkedHashMap<String, Object>> selectSkuBreakdownBetween(
            @Param("deviceIds") Collection<String> deviceIds,
            @Param("start") Instant start, @Param("end") Instant end,
            @Param("statuses") Collection<String> statuses,
            @Param("cogsStatuses") Collection<String> cogsStatuses);

    default List<Object[]> skuBreakdownBetween(Instant start, Instant end, Collection<String> statuses,
                                               Collection<String> cogsStatuses) {
        return ColumnMapRows.toObjectRows(
                selectSkuBreakdownBetween(null, start, end, statuses, cogsStatuses), 8);
    }

    /**
     * 7-5 销售报表真 SQL 分页：分组/排序/分页/窗口合计全下推，返回本页行 + total_* 合计列。
     *
     * <p>dimension/sortKey 必须由服务层白名单归一（PRODUCT/MARGIN/DEVICE/CHANNEL/
     * CATEGORY/MERCHANT 与 REVENUE/REFUND/MARGIN/DEFAULT），XML 只做固定分支选择。
     * deviceIds=null 不限范围；空集由调用方短路（片段对空集不加 IN，直调空集=全平台）。
     * 行列：dim_key/dim_label/order_count/qty/revenue_cents/cogs_cents/margin_cents/
     * refunded_cents/refund_order_count + total_rows/total_qty/total_revenue_cents/
     * total_cogs_cents/total_refunded_cents/total_margin_cents，金额整数分。</p>
     */
    List<LinkedHashMap<String, Object>> selectSalesReportGrouped(
            @Param("deviceIds") Collection<String> deviceIds,
            @Param("start") Instant start,
            @Param("end") Instant end,
            @Param("statuses") Collection<String> statuses,
            @Param("cogsStatuses") Collection<String> cogsStatuses,
            @Param("dimension") String dimension,
            @Param("keywordPattern") String keywordPattern,
            @Param("sortKey") String sortKey,
            @Param("sortAsc") boolean sortAsc,
            @Param("limit") int limit,
            @Param("offset") long offset);

    /** 7-5 空页补合计：同 {@link #selectSalesReportGrouped} 分组口径，恒返回一行 total_*。 */
    List<LinkedHashMap<String, Object>> selectSalesReportTotals(
            @Param("deviceIds") Collection<String> deviceIds,
            @Param("start") Instant start,
            @Param("end") Instant end,
            @Param("statuses") Collection<String> statuses,
            @Param("cogsStatuses") Collection<String> cogsStatuses,
            @Param("dimension") String dimension,
            @Param("keywordPattern") String keywordPattern);

    List<LinkedHashMap<String, Object>> selectSkuBreakdownByDevicesSince(
            @Param("deviceIds") Collection<String> deviceIds, @Param("since") Instant since);

    default List<Object[]> skuBreakdownByDevicesSince(Collection<String> deviceIds, Instant since) {
        return ColumnMapRows.toObjectRows(selectSkuBreakdownByDevicesSince(deviceIds, since), 6);
    }

    List<LinkedHashMap<String, Object>> selectSkuBreakdownByDevicesBetween(
            @Param("deviceIds") Collection<String> deviceIds,
            @Param("start") Instant start,
            @Param("end") Instant end,
            @Param("statuses") Collection<String> statuses,
            @Param("cogsStatuses") Collection<String> cogsStatuses);

    default List<Object[]> skuBreakdownByDevicesBetween(Collection<String> deviceIds, Instant start, Instant end,
                                                        Collection<String> statuses,
                                                        Collection<String> cogsStatuses) {
        return ColumnMapRows.toObjectRows(
                selectSkuBreakdownByDevicesBetween(deviceIds, start, end, statuses, cogsStatuses), 8);
    }

    List<LinkedHashMap<String, Object>> selectDeviceBreakdownBetween(
            @Param("deviceIds") Collection<String> deviceIds,
            @Param("start") Instant start,
            @Param("end") Instant end,
            @Param("statuses") Collection<String> statuses,
            @Param("cogsStatuses") Collection<String> cogsStatuses);

    default List<Object[]> deviceBreakdownBetween(Collection<String> deviceIds, Instant start, Instant end,
                                                  Collection<String> statuses,
                                                  Collection<String> cogsStatuses) {
        return ColumnMapRows.toObjectRows(
                selectDeviceBreakdownBetween(deviceIds, start, end, statuses, cogsStatuses), 7);
    }

    List<LinkedHashMap<String, Object>> selectChannelBreakdownBetween(
            @Param("deviceIds") Collection<String> deviceIds,
            @Param("start") Instant start,
            @Param("end") Instant end,
            @Param("statuses") Collection<String> statuses,
            @Param("cogsStatuses") Collection<String> cogsStatuses);

    default List<Object[]> channelBreakdownBetween(Collection<String> deviceIds, Instant start, Instant end,
                                                   Collection<String> statuses,
                                                   Collection<String> cogsStatuses) {
        return ColumnMapRows.toObjectRows(
                selectChannelBreakdownBetween(deviceIds, start, end, statuses, cogsStatuses), 7);
    }

    /**
     * MA-658（2026-12-17，对照 CB-057）：财务毛利 / 商品毛利 TOP 专用净额口径。
     * 只计 statuses（调用方必须传 {@link com.aicabinet.trade.service.CommissionBaseCalc#COUNTABLE_STATUSES}）；
     * c0=skuId c1=skuName c2=qty c3=netRevenue c4=cogs c5=orderCount。
     */
    List<LinkedHashMap<String, Object>> selectFinanceSkuBreakdownSince(
            @Param("since") Instant since,
            @Param("statuses") Collection<String> statuses);

    default List<Object[]> financeSkuBreakdownSince(Instant since, Collection<String> statuses) {
        return ColumnMapRows.toObjectRows(selectFinanceSkuBreakdownSince(since, statuses), 6);
    }

    List<LinkedHashMap<String, Object>> selectFinanceSkuBreakdownByDevicesSince(
            @Param("deviceIds") Collection<String> deviceIds,
            @Param("since") Instant since,
            @Param("statuses") Collection<String> statuses);

    default List<Object[]> financeSkuBreakdownByDevicesSince(Collection<String> deviceIds, Instant since,
                                                             Collection<String> statuses) {
        return ColumnMapRows.toObjectRows(
                selectFinanceSkuBreakdownByDevicesSince(deviceIds, since, statuses), 6);
    }

    long sumCogsByDeviceIdsSince(
            @Param("deviceIds") Collection<String> deviceIds, @Param("since") Instant since);

    long sumRevenueByDeviceIdsSince(
            @Param("deviceIds") Collection<String> deviceIds, @Param("since") Instant since);

    long sumCogsByDeviceIdsBetween(
            @Param("deviceIds") Collection<String> deviceIds,
            @Param("start") Instant start,
            @Param("end") Instant end);

    long sumRevenueByDeviceIdsBetween(
            @Param("deviceIds") Collection<String> deviceIds,
            @Param("start") Instant start,
            @Param("end") Instant end);

    /**
     * P1-24（2026-12-05）：平台 COGS 唯一口径 —— 只计可计订单（statuses 必须传
     * {@code CommissionBaseCalc.COUNTABLE_STATUSES}）的行成本。旧口径 {@code sumCogs*} 把
     * PENDING 单与全额退款单的行成本也算进毛利分母（货退回/未收款但成本照扣），与净额营收
     * 相减必然低估毛利。时间窗/deviceIds 语义同 CabinetOrderMapper.sumNetRevenue。
     */
    /** 7-4：COGS 按日聚合（c0=Asia/Shanghai 日, c1=COGS 分），口径同 sumCogsCountable。 */
    List<LinkedHashMap<String, Object>> selectCogsDailyCountable(
            @Param("deviceIds") Collection<String> deviceIds,
            @Param("start") Instant start, @Param("end") Instant end,
            @Param("statuses") Collection<String> statuses);

    long sumCogsCountable(@Param("deviceIds") Collection<String> deviceIds,
                          @Param("start") Instant start,
                          @Param("end") Instant end,
                          @Param("statuses") Collection<String> statuses);

    /**
     * 销售报表合计订单数（去重）：c0=COUNT(DISTINCT order_id)，c1=其中发生过退款的订单数。
     *
     * <p>与各维 breakdown 同宇宙（join 订单行、同状态集、同时间窗、同设备范围）：
     * 商品/品类维行求和会把多商品订单重复计数，合计必须走本查询。
     * deviceIds=null 不过滤；空集合由调用方短路（XML 对空集不加 IN 条件）。</p>
     */
    List<LinkedHashMap<String, Object>> selectSalesReportOrderCounts(
            @Param("deviceIds") Collection<String> deviceIds,
            @Param("start") Instant start,
            @Param("end") Instant end,
            @Param("statuses") Collection<String> statuses,
            @Param("dimension") String dimension,
            @Param("keywordPattern") String keywordPattern);

    default long[] salesReportOrderCounts(Collection<String> deviceIds, Instant start, Instant end,
                                          Collection<String> statuses, String dimension,
                                          String keywordPattern) {
        List<Object[]> rows = ColumnMapRows.toObjectRows(
                selectSalesReportOrderCounts(deviceIds, start, end, statuses, dimension,
                        keywordPattern), 2);
        if (rows.isEmpty()) {
            return new long[]{0L, 0L};
        }
        Object[] row = rows.get(0);
        long orders = row[0] instanceof Number n ? n.longValue() : 0L;
        long refundOrders = row.length > 1 && row[1] instanceof Number n ? n.longValue() : 0L;
        return new long[]{orders, refundOrders};
    }
}
