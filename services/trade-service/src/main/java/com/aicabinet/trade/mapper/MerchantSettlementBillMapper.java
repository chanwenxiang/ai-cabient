package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.MerchantSettlementBill;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;

@Mapper
public interface MerchantSettlementBillMapper extends BaseTradeMapper<MerchantSettlementBill> {

    /**
     * 重建写入 = 原子 upsert（审计 §10#62）。
     *
     * <p>为什么不是「insert → catch DuplicateKeyException → update」：在 PostgreSQL 里唯一键冲突
     * 会把调用方事务打成 aborted（25P02），后续语句全部失败——整月回滚、静默不出账，正是本条要修
     * 的现象（同款教训见 {@code RefundFlowMapper#insertIgnore}）。撞键必须在 SQL 内消化。</p>
     *
     * <p>CONFIRMED 行由 {@code DO UPDATE ... WHERE status <> 'CONFIRMED'} 挡住（F5 冻结语义不变，
     * 且 status/confirmed_at 一律不被覆盖）。</p>
     *
     * @return 1=本次插入或刷新；0=CONFIRMED 已冻结、未改动
     */
    @Insert("""
            INSERT INTO merchant_settlement_bill (merchant_id, period_month, bill_no, status, order_count,
                                                  gross_cents, platform_cents, merchant_cents, settled_cents,
                                                  pending_cents, failed_count, computed_at)
            VALUES (#{merchantId}, #{periodMonth}, #{billNo}, 'PENDING', #{orderCount},
                    #{grossCents}, #{platformCents}, #{merchantCents}, #{settledCents},
                    #{pendingCents}, #{failedCount}, #{computedAt})
            ON CONFLICT (merchant_id, period_month) DO UPDATE SET
                order_count = EXCLUDED.order_count,
                gross_cents = EXCLUDED.gross_cents,
                platform_cents = EXCLUDED.platform_cents,
                merchant_cents = EXCLUDED.merchant_cents,
                settled_cents = EXCLUDED.settled_cents,
                pending_cents = EXCLUDED.pending_cents,
                failed_count = EXCLUDED.failed_count,
                computed_at = EXCLUDED.computed_at
            WHERE merchant_settlement_bill.status <> 'CONFIRMED'
            """)
    int upsertSnapshot(MerchantSettlementBill row);

    /** 联合主键点查（实体无 @TableId，禁用 selectById）。 */
    default MerchantSettlementBill findByMerchantAndPeriod(String merchantId, LocalDate periodMonth) {
        return selectOne(Wrappers.<MerchantSettlementBill>lambdaQuery()
                .eq(MerchantSettlementBill::getMerchantId, merchantId)
                .eq(MerchantSettlementBill::getPeriodMonth, periodMonth));
    }

    /** 商户集合 × 账期月区间（左闭右开）列表，月份倒序。 */
    default List<MerchantSettlementBill> listByMerchantsAndPeriodBetween(Collection<String> merchantIds,
                                                                         LocalDate fromMonthIncl,
                                                                         LocalDate toMonthExcl) {
        if (merchantIds == null || merchantIds.isEmpty()) {
            return List.of();
        }
return selectList(Wrappers.<MerchantSettlementBill>lambdaQuery()
                .in(MerchantSettlementBill::getMerchantId, merchantIds)
                .ge(MerchantSettlementBill::getPeriodMonth, fromMonthIncl)
                .lt(MerchantSettlementBill::getPeriodMonth, toMonthExcl)
                .orderByDesc(MerchantSettlementBill::getPeriodMonth)
                .orderByAsc(MerchantSettlementBill::getMerchantId));
    }

    /**
     * 该账期是否还有未确认（{@code PENDING}）账单（#4，2026-12-10）。
     *
     * <p>重建窗口不再写死「上月+本月」：只要某历史账期还有未确认单，它就仍需每日重算
     * —— 否则该月滑出窗口后，迟到落账的 split（延迟插入或 PENDING→MERCHANT_CREDITED 的状态变更）
     * 再也不会被吸收，{@code settled_cents} 永久停在旧值、{@code pending_cents} 永久虚高。</p>
     */
    default boolean existsUnconfirmedByPeriod(LocalDate periodMonth) {
        Long pending = selectCount(Wrappers.<MerchantSettlementBill>lambdaQuery()
                .eq(MerchantSettlementBill::getPeriodMonth, periodMonth)
                .ne(MerchantSettlementBill::getStatus, "CONFIRMED"));
        return pending != null && pending > 0;
    }

    /** 该账期已确认（{@code CONFIRMED}）的账单；重建不覆盖它们，只用于迟到分账漂移检测（#4）。 */
    default List<MerchantSettlementBill> listConfirmedByPeriod(LocalDate periodMonth) {
        return selectList(Wrappers.<MerchantSettlementBill>lambdaQuery()
                .eq(MerchantSettlementBill::getPeriodMonth, periodMonth)
                .eq(MerchantSettlementBill::getStatus, "CONFIRMED")
                .orderByAsc(MerchantSettlementBill::getMerchantId));
    }
}
