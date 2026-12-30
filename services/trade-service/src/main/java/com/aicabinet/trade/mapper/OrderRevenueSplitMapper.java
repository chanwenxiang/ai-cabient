package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.OrderRevenueSplit;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

@Mapper
public interface OrderRevenueSplitMapper extends BaseTradeMapper<OrderRevenueSplit> {

    OrderRevenueSplit findByOrderIdForUpdateRaw(@org.apache.ibatis.annotations.Param("orderId") String orderId);

    /**
     * MA-287：按**订单 created_at** 窗口取分账行（月结单归月与商户月账单同源）。
     * SQL JOIN 一条完成，避免把整月订单 id 拉进内存再 IN（订单量大时撞绑定参数上限）。
     */
    @org.apache.ibatis.annotations.Select("""
            SELECT s.* FROM order_revenue_split s
            JOIN cabinet_order o ON o.order_id = s.order_id
            WHERE o.created_at >= #{from} AND o.created_at < #{to}
              AND s.settlement_batch_no IS NOT NULL
            """)
    List<OrderRevenueSplit> findByOrderCreatedAtBetween(
            @org.apache.ibatis.annotations.Param("from") Instant from,
            @org.apache.ibatis.annotations.Param("to") Instant to);

    default Optional<OrderRevenueSplit> findByOrderIdForUpdate(String orderId) {
        return Optional.ofNullable(findByOrderIdForUpdateRaw(orderId));
    }

    default Optional<OrderRevenueSplit> findByOrderId(String orderId) {
    return Optional.ofNullable(selectOne(Wrappers.<OrderRevenueSplit>lambdaQuery().eq(OrderRevenueSplit::getOrderId, orderId)));
    }

    default List<OrderRevenueSplit> findByOrderIdIn(Collection<String> orderIds) {
        if (orderIds == null || orderIds.isEmpty()) {
            return List.of();
        }
        return selectList(Wrappers.<OrderRevenueSplit>lambdaQuery().in(OrderRevenueSplit::getOrderId, orderIds));
    }

    default long countByStatusIn(Collection<String> statuses) {
    Long c = selectCount(Wrappers.<OrderRevenueSplit>lambdaQuery().in(OrderRevenueSplit::getStatus, statuses));
    return c == null ? 0 : c;
    }

    default long countByStatusInAndDeviceIdIn(Collection<String> statuses, Collection<String> deviceIds) {
        if (deviceIds == null || deviceIds.isEmpty()) {
            return 0;
        }
        Long c = selectCount(Wrappers.<OrderRevenueSplit>lambdaQuery()
                .in(OrderRevenueSplit::getStatus, statuses)
                .in(OrderRevenueSplit::getDeviceId, deviceIds));
        return c == null ? 0 : c;
    }

    default Page<OrderRevenueSplit> findByMerchantIdOrderByCreatedAtDesc(String merchantId, Pageable pageable) {
    var mpPage = new com.baomidou.mybatisplus.extension.plugins.pagination.Page<OrderRevenueSplit>(
            pageable.getPageNumber() + 1L, pageable.getPageSize());
    var result = selectPage(mpPage, Wrappers.<OrderRevenueSplit>lambdaQuery().eq(OrderRevenueSplit::getMerchantId, merchantId).orderByDesc(OrderRevenueSplit::getCreatedAt));
    return new org.springframework.data.domain.PageImpl<>(result.getRecords(), pageable, result.getTotal());
    }

    default Page<OrderRevenueSplit> findAllByOrderByCreatedAtDesc(Pageable pageable) {
    var mpPage = new com.baomidou.mybatisplus.extension.plugins.pagination.Page<OrderRevenueSplit>(
            pageable.getPageNumber() + 1L, pageable.getPageSize());
    var result = selectPage(mpPage, Wrappers.<OrderRevenueSplit>lambdaQuery().orderByDesc(OrderRevenueSplit::getCreatedAt));
    return new org.springframework.data.domain.PageImpl<>(result.getRecords(), pageable, result.getTotal());
    }

    default Page<OrderRevenueSplit> findByMerchantIdInOrderByCreatedAtDesc( Collection<String> merchantIds, Pageable pageable) {
    var mpPage = new com.baomidou.mybatisplus.extension.plugins.pagination.Page<OrderRevenueSplit>(
            pageable.getPageNumber() + 1L, pageable.getPageSize());
    var result = selectPage(mpPage, Wrappers.<OrderRevenueSplit>lambdaQuery().in(OrderRevenueSplit::getMerchantId, merchantIds).orderByDesc(OrderRevenueSplit::getCreatedAt));
    return new org.springframework.data.domain.PageImpl<>(result.getRecords(), pageable, result.getTotal());
    }

    default Page<OrderRevenueSplit> findByStatusInOrderByCreatedAtDesc( Collection<String> statuses, Pageable pageable) {
    var mpPage = new com.baomidou.mybatisplus.extension.plugins.pagination.Page<OrderRevenueSplit>(
            pageable.getPageNumber() + 1L, pageable.getPageSize());
    var result = selectPage(mpPage, Wrappers.<OrderRevenueSplit>lambdaQuery().in(OrderRevenueSplit::getStatus, statuses).orderByDesc(OrderRevenueSplit::getCreatedAt));
    return new org.springframework.data.domain.PageImpl<>(result.getRecords(), pageable, result.getTotal());
    }

    default Page<OrderRevenueSplit> findByMerchantIdAndStatusInOrderByCreatedAtDesc( String merchantId, Collection<String> statuses, Pageable pageable) {
    var mpPage = new com.baomidou.mybatisplus.extension.plugins.pagination.Page<OrderRevenueSplit>(
            pageable.getPageNumber() + 1L, pageable.getPageSize());
    var result = selectPage(mpPage, Wrappers.<OrderRevenueSplit>lambdaQuery().eq(OrderRevenueSplit::getMerchantId, merchantId).in(OrderRevenueSplit::getStatus, statuses).orderByDesc(OrderRevenueSplit::getCreatedAt));
    return new org.springframework.data.domain.PageImpl<>(result.getRecords(), pageable, result.getTotal());
    }

    default Page<OrderRevenueSplit> findByMerchantIdInAndStatusInOrderByCreatedAtDesc( Collection<String> merchantIds, Collection<String> statuses, Pageable pageable) {
    var mpPage = new com.baomidou.mybatisplus.extension.plugins.pagination.Page<OrderRevenueSplit>(
            pageable.getPageNumber() + 1L, pageable.getPageSize());
    var result = selectPage(mpPage, Wrappers.<OrderRevenueSplit>lambdaQuery().in(OrderRevenueSplit::getMerchantId, merchantIds).in(OrderRevenueSplit::getStatus, statuses).orderByDesc(OrderRevenueSplit::getCreatedAt));
    return new org.springframework.data.domain.PageImpl<>(result.getRecords(), pageable, result.getTotal());
    }

    /**
     * 运营分账列表统一查询：商户范围（allowedMerchantIds=null 不限、空集由调用方短路）
     * + 商户筛选词解析出的编号集合（merchantIds=null 未筛选、空集由调用方短路）
     * + 状态集（status=EXCEPTION 已在服务层展开）+ deviceId + keyword。
     * keyword 按 order_id 模糊匹配（工作台分账异常下钻 keyword=orderId），
     * 同时兼容 split_id/device_id 检索。排序补 split_id 次序防翻页重漏。
     */
    default Page<OrderRevenueSplit> searchOpsSplits(
            Collection<String> allowedMerchantIds, Collection<String> merchantIds,
            Collection<String> statuses, String deviceId, String keyword,
            Pageable pageable) {
        return searchOpsSplits(allowedMerchantIds, merchantIds, statuses, deviceId, keyword,
                null, pageable);
    }

    /** allowedDeviceIds=null 不限货柜；空集 fail-closed 空页（不用 IN 空集生成非法 SQL）。 */
    default Page<OrderRevenueSplit> searchOpsSplits(
            Collection<String> allowedMerchantIds, Collection<String> merchantIds,
            Collection<String> statuses, String deviceId, String keyword,
            Collection<String> allowedDeviceIds, Pageable pageable) {
        var query = Wrappers.<OrderRevenueSplit>lambdaQuery()
                .orderByDesc(OrderRevenueSplit::getCreatedAt)
                .orderByDesc(OrderRevenueSplit::getSplitId);
        // 范围与筛选词必须同时生效（AND）：此前 merchantIds 非空时 allowed 被整段忽略，
        // 只靠调用方先在范围内解析；任一新调用方漏解析即越权看全平台分账。
        // 空集表示「无可见范围/无匹配」，fail-closed 返回空页，不得忽略成不限。
        if (allowedMerchantIds != null) {
            if (allowedMerchantIds.isEmpty()) {
                query.apply("1 = 0");
            } else {
                query.in(OrderRevenueSplit::getMerchantId, allowedMerchantIds);
            }
        }
        if (merchantIds != null) {
            if (merchantIds.isEmpty()) {
                query.apply("1 = 0");
            } else {
                query.in(OrderRevenueSplit::getMerchantId, merchantIds);
            }
        }
        if (statuses != null && !statuses.isEmpty()) {
            query.in(OrderRevenueSplit::getStatus, statuses);
        }
        if (allowedDeviceIds != null) {
            if (allowedDeviceIds.isEmpty()) {
                query.apply("1 = 0");
            } else {
                query.in(OrderRevenueSplit::getDeviceId, allowedDeviceIds);
            }
        }
        if (deviceId != null && !deviceId.isBlank()) {
            query.eq(OrderRevenueSplit::getDeviceId, deviceId.trim());
        }
        if (keyword != null && !keyword.isBlank()) {
            // %/_ 必须转义：keyword=% 旧口径匹配全部行，筛选形同虚设。
            String like = "%" + escapeLike(keyword.trim()) + "%";
            query.and(w -> w.apply("order_id ILIKE {0} ESCAPE '\\'", like)
                    .or().apply("split_id ILIKE {0} ESCAPE '\\'", like)
                    .or().apply("device_id ILIKE {0} ESCAPE '\\'", like));
        }
        var mpPage = new com.baomidou.mybatisplus.extension.plugins.pagination.Page<OrderRevenueSplit>(
                pageable.getPageNumber() + 1L, pageable.getPageSize());
        var result = selectPage(mpPage, query);
        return new org.springframework.data.domain.PageImpl<>(
                result.getRecords(), pageable, result.getTotal());
    }

    static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    default List<OrderRevenueSplit> findTop20ByStatusOrderByCreatedAtAsc(String status) {
    return selectList(Wrappers.<OrderRevenueSplit>lambdaQuery().eq(OrderRevenueSplit::getStatus, status).orderByAsc(OrderRevenueSplit::getCreatedAt).last("LIMIT 20"));
    }

    /**
     * 运营工作台「分账待跟进」：状态 + **设备范围下推**，仍保留每状态 Top-N 的形状
     * （调用方按状态各取一批，再按展示上限截断）。
     *
     * <p>旧写法 {@code findTop20ByStatusOrderByCreatedAtAsc(status)} 再内存过滤 deviceId：
     * 窗口是全局最早的 20 条，域受限账号自己的失败分账排在窗口外就一条都看不到 ——
     * 分账失败是**要主动跟进才回款**的资金项，漏看比离线柜更贵（B13 同族）。
     */
    default List<OrderRevenueSplit> findTopNByStatusAndDeviceIdInOrderByCreatedAtAsc(
            String status, Collection<String> deviceIds, int limit) {
        int lim = Math.max(1, Math.min(limit, 500));
        if (deviceIds == null) {
            return findTop20ByStatusOrderByCreatedAtAsc(status);
        }
        if (deviceIds.isEmpty()) {
            return List.of();
        }
        return selectList(Wrappers.<OrderRevenueSplit>lambdaQuery()
                .eq(OrderRevenueSplit::getStatus, status)
                .in(OrderRevenueSplit::getDeviceId, deviceIds)
                .orderByAsc(OrderRevenueSplit::getCreatedAt)
                .last("LIMIT " + lim));
    }

    // R20-9：原 findTop20ByWechatPendingReturnNo… / findTop20ByFailureReasonContaining…
    // 两个扫描入口已随「单值列」一起下线。回退待办统一从 order_split_return_leg 的
    // 开放腿扫描（OrderSplitReturnLegMapper.findOpenLegs），避免多轮部分退被覆盖后扫不到。
    // 铁律 62：删功能必须同时删掉入口，不留半截可调用路径。

    default long countByMerchantIdInAndStatusIn(Collection<String> merchantIds, Collection<String> statuses) {
    Long c = selectCount(Wrappers.<OrderRevenueSplit>lambdaQuery().in(OrderRevenueSplit::getMerchantId, merchantIds).in(OrderRevenueSplit::getStatus, statuses));
    return c == null ? 0 : c;
    }

// P1-38：不带状态集的「今日/累计收益」入口已下线——冲正只改 status、金额列保留原值，
        // 少了状态过滤就把已退款的钱算成收益（实测虚高 500 分）。收益一律走
        // sumMerchantCentsByMerchantIdInAndStatusIn[Since]，状态集取 RevenueSplitStatuses.EARNED。
        // 铁律 62：删口径同时删入口，不留半截可调用路径。


    default List<OrderRevenueSplit> findByMerchantIdInAndCreatedAtAfter( Collection<String> merchantIds, java.time.Instant since) {
    // 第14轮：窗口起点含界（ge）——调用方传自然日零点，gt 会漏掉恰在零点生成的行，
    // 与 sum*Since 的 >= 口径分叉。
    return selectList(Wrappers.<OrderRevenueSplit>lambdaQuery().in(OrderRevenueSplit::getMerchantId, merchantIds).ge(OrderRevenueSplit::getCreatedAt, since));
    }

    /** 第14轮：商户趋势收益取数——状态集必传（EARNED），无状态集版本会把冲正行计入收益。 */
    default List<OrderRevenueSplit> findByMerchantIdInAndStatusInAndCreatedAtAfter(
            Collection<String> merchantIds, Collection<String> statuses, java.time.Instant since) {
        if (merchantIds == null || merchantIds.isEmpty() || statuses == null || statuses.isEmpty()) {
            return List.of();
        }
        return selectList(Wrappers.<OrderRevenueSplit>lambdaQuery()
                .in(OrderRevenueSplit::getMerchantId, merchantIds)
                .in(OrderRevenueSplit::getStatus, statuses)
                .ge(OrderRevenueSplit::getCreatedAt, since));
    }

    /** 第14轮：不限商户范围版（merchantIds=null 的趋势取数），状态集仍必传。 */
    default List<OrderRevenueSplit> findByStatusInAndCreatedAtAfter(
            Collection<String> statuses, java.time.Instant since) {
        if (statuses == null || statuses.isEmpty()) {
            return List.of();
        }
        return selectList(Wrappers.<OrderRevenueSplit>lambdaQuery()
                .in(OrderRevenueSplit::getStatus, statuses)
                .ge(OrderRevenueSplit::getCreatedAt, since));
    }

    /**
     * 商户分账列表：DB 侧 LIMIT/OFFSET（禁止先全表再 subList）。
     * {@code status} 为空串时不过滤状态。
     */
    default Page<OrderRevenueSplit> searchByMerchants(
            Collection<String> merchantIds,
            String status,
            java.time.Instant from,
            java.time.Instant to,
            Pageable pageable) {
        if (merchantIds == null || merchantIds.isEmpty()) {
            return new org.springframework.data.domain.PageImpl<>(List.of(), pageable, 0);
        }
        boolean filterStatus = status != null && !status.isBlank();
        var mpPage = new com.baomidou.mybatisplus.extension.plugins.pagination.Page<OrderRevenueSplit>(
                pageable.getPageNumber() + 1L, pageable.getPageSize());
        var result = selectPage(
                mpPage,
                Wrappers.<OrderRevenueSplit>lambdaQuery()
                        .in(OrderRevenueSplit::getMerchantId, merchantIds)
                        .ge(OrderRevenueSplit::getCreatedAt, from)
                        .lt(OrderRevenueSplit::getCreatedAt, to)
                        .eq(filterStatus, OrderRevenueSplit::getStatus, status)
                        // 第14轮：同刻多行时仅按 created_at 排序不稳定，翻页会重/漏；补主键次序。
                        .orderByDesc(OrderRevenueSplit::getCreatedAt)
                        .orderByDesc(OrderRevenueSplit::getSplitId));
        return new org.springframework.data.domain.PageImpl<>(result.getRecords(), pageable, result.getTotal());
    }

        long sumMerchantCentsByMerchantIdInAndStatusIn( @org.springframework.data.repository.query.Param("merchantIds") Collection<String> merchantIds, @org.springframework.data.repository.query.Param("statuses") Collection<String> statuses);


        long sumMerchantCentsByMerchantIdInAndStatusInSince( @org.springframework.data.repository.query.Param("merchantIds") Collection<String> merchantIds, @org.springframework.data.repository.query.Param("statuses") Collection<String> statuses, @org.springframework.data.repository.query.Param("since") java.time.Instant since);


        long sumSuccessMerchantCentsByMerchantIdInSince( @org.springframework.data.repository.query.Param("merchantIds") Collection<String> merchantIds, @org.springframework.data.repository.query.Param("since") java.time.Instant since);


    default List<OrderRevenueSplit> findTop5ByMerchantIdInAndStatusInOrderByCreatedAtDesc( Collection<String> merchantIds, Collection<String> statuses) {
    return selectList(Wrappers.<OrderRevenueSplit>lambdaQuery().in(OrderRevenueSplit::getMerchantId, merchantIds).in(OrderRevenueSplit::getStatus, statuses).orderByDesc(OrderRevenueSplit::getCreatedAt).last("LIMIT 5"));
    }

    default List<OrderRevenueSplit> findByMerchantIdInAndSettlementBatchNoOrderByCreatedAtDesc( Collection<String> merchantIds, String settlementBatchNo) {
    return selectList(Wrappers.<OrderRevenueSplit>lambdaQuery().in(OrderRevenueSplit::getMerchantId, merchantIds).eq(OrderRevenueSplit::getSettlementBatchNo, settlementBatchNo).orderByDesc(OrderRevenueSplit::getCreatedAt));
    }

    /**
     * CB-033 归集核对：区间内平台分成合计（分），排除冲正行（VOIDED/REVERSED 不构成平台收入）。
     * 与 {@code platform_fund_flow} 的 SWEEP 流水做「Σ平台分成 ≈ Σ归集」交叉核对。
     */
    @org.apache.ibatis.annotations.Select(
            "SELECT COALESCE(SUM(platform_cents), 0) FROM order_revenue_split "
            + "WHERE status NOT IN ('VOIDED', 'REVERSED') AND created_at >= #{from} AND created_at < #{to}")
    long sumPlatformCentsBetween(@org.apache.ibatis.annotations.Param("from") Instant from,
                                 @org.apache.ibatis.annotations.Param("to") Instant to);


    /**
     * V308：某商户<b>已入钱包但尚未到可提现日</b>的金额合计（分）。
     *
     * <p>🔴 <b>为什么需要它</b>：T+1（{@code settleAfter}）此前只是个<b>展示字段</b>——
     * {@code RevenueSplitService.creditWalletIfLedgerOnly} 在下单时就把钱打进钱包，
     * 提现校验只看「余额 − 冻结」，于是商户能<b>当天提走昨天的钱</b>，
     * 而 T+1 的风控意义（等退款/争议窗口过去）完全失效。
     *
     * <p><b>状态口径必须与入账口径一致</b>：只有真正入过钱包的
     * {@code LEDGER_ONLY} / {@code SETTLED} 才算。
     * 加上 {@code ACCRUED} 会把「走微信分账、钱直接到商户」的钱也算进冻结 ——
     * 那笔钱<b>根本不在我们钱包里</b>，扣它会导致商户可提现额被凭空减少。
     *
     * @param settledBy 已解锁到的日期（CB-035：一般为今日；解锁时刻未到时为昨日）；{@code settleAfter > 该日期} 的才算未解冻
     */
    default long sumWalletCreditedButNotYetWithdrawable(String merchantId, java.time.LocalDate settledBy) {
        if (merchantId == null) {
            return 0L;
        }
        List<OrderRevenueSplit> rows = selectList(Wrappers.<OrderRevenueSplit>lambdaQuery()
                .eq(OrderRevenueSplit::getMerchantId, merchantId)
                .isNotNull(OrderRevenueSplit::getSettleAfter)
                .gt(OrderRevenueSplit::getSettleAfter, settledBy)
                .and(w -> w.in(OrderRevenueSplit::getStatus, "LEDGER_ONLY", "SETTLED")
                        .or().gt(OrderRevenueSplit::getWalletPendingSettleCents, 0L)));
        long sum = 0L;
        for (OrderRevenueSplit row : rows) {
            // LEDGER_ONLY/SETTLED：merchantCents 已入钱包；VOIDED/ACCRUED 只认
            // walletPendingSettleCents（平台承担保留/补记额），防 VOIDED 绕 T+1，
            // 也防商户承担 VOIDED（钱包已冲正）被重复扣减。
            if ("LEDGER_ONLY".equalsIgnoreCase(row.getStatus())
                    || "SETTLED".equalsIgnoreCase(row.getStatus())) {
                sum += Math.max(0L, row.getMerchantCents());
            }
            sum += Math.max(0L, row.getWalletPendingSettleCents());
        }
        return sum;
    }

    java.util.List<java.util.LinkedHashMap<String, Object>> selectAggregateDailyByMerchants(
            @org.springframework.data.repository.query.Param("merchantIds") Collection<String> merchantIds,
            @org.springframework.data.repository.query.Param("from") Instant from,
            @org.springframework.data.repository.query.Param("to") Instant to);

    default List<Object[]> aggregateDailyByMerchants(Collection<String> merchantIds, Instant from, Instant to) {
        // c0~c9：日期/笔数/gross/platform/merchant/settled/pending/failedCount/voidedCents/failedCents
        return ColumnMapRows.toObjectRows(selectAggregateDailyByMerchants(merchantIds, from, to), 10);
    }

    java.util.List<java.util.LinkedHashMap<String, Object>> selectAggregateBatchByMerchants(
            @org.springframework.data.repository.query.Param("merchantIds") Collection<String> merchantIds,
            @org.springframework.data.repository.query.Param("from") Instant from,
            @org.springframework.data.repository.query.Param("to") Instant to);

    default List<Object[]> aggregateBatchByMerchants(Collection<String> merchantIds, Instant from, Instant to) {
        // c0~c13：批次/商户/日期/条数/gross/platform/merchant/settled/pending/failedCount/voidedCount/voidedCents/failedCents
        return ColumnMapRows.toObjectRows(selectAggregateBatchByMerchants(merchantIds, from, to), 14);
    }

}
