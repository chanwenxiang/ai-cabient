package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.MerchantSettlementBill;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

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
                                                  pending_cents, failed_count, computed_at,
                                                  promotion_discount_cents,
                                                  platform_promotion_discount_cents,
                                                  merchant_promotion_discount_cents)
            VALUES (#{merchantId}, #{periodMonth}, #{billNo}, 'PENDING', #{orderCount},
                    #{grossCents}, #{platformCents}, #{merchantCents}, #{settledCents},
                    #{pendingCents}, #{failedCount}, #{computedAt},
                    #{promotionDiscountCents}, #{platformPromotionDiscountCents},
                    #{merchantPromotionDiscountCents})
            ON CONFLICT (merchant_id, period_month) DO UPDATE SET
                order_count = EXCLUDED.order_count,
                gross_cents = EXCLUDED.gross_cents,
                platform_cents = EXCLUDED.platform_cents,
                merchant_cents = EXCLUDED.merchant_cents,
                settled_cents = EXCLUDED.settled_cents,
                pending_cents = EXCLUDED.pending_cents,
                failed_count = EXCLUDED.failed_count,
                computed_at = EXCLUDED.computed_at,
                promotion_discount_cents = EXCLUDED.promotion_discount_cents,
                platform_promotion_discount_cents = EXCLUDED.platform_promotion_discount_cents,
                merchant_promotion_discount_cents = EXCLUDED.merchant_promotion_discount_cents
            WHERE merchant_settlement_bill.status NOT IN ('CONFIRMED', 'VOIDED')
            """)
    int upsertSnapshot(MerchantSettlementBill row);

    /**
     * 当期促销让利按商户汇总（月结展示行，2026-12-24）。
     *
     * <p>口径与账单主体一致：订单 created_at 归月、只算有非冲正分账的订单
     * （VOIDED/REVERSED 全额冲正单的让利不进月结）。让利 = 活动优惠
     * （cabinet_order.activity_discount_cents，承担方取 promotion_activity.cost_bearer）
     * + 券抵扣（coupon_discount_cents，承担方取 coupon_definition.cost_bearer，
     * 经 user_coupon 关联）；活动/券已删或历史无承担方时按 MERCHANT 计（迁移默认口径）。
     * 金额整数分；仅展示，不改变分账/实付。</p>
     */
    @Select("""
            SELECT o.merchant_id AS merchant_id,
                   COALESCE(SUM(COALESCE(o.activity_discount_cents, 0)
                              + COALESCE(o.coupon_discount_cents, 0)), 0) AS promotion_discount_cents,
                   COALESCE(SUM(
                       CASE WHEN UPPER(COALESCE(pa.cost_bearer, 'MERCHANT')) = 'PLATFORM'
                            THEN COALESCE(o.activity_discount_cents, 0) ELSE 0 END
                     + CASE WHEN UPPER(COALESCE(cd.cost_bearer, 'MERCHANT')) = 'PLATFORM'
                            THEN COALESCE(o.coupon_discount_cents, 0) ELSE 0 END), 0)
                       AS platform_promotion_discount_cents
            FROM cabinet_order o
            LEFT JOIN promotion_activity pa ON pa.activity_id = o.promotion_id
            LEFT JOIN user_coupon uc ON uc.coupon_id = o.coupon_id
            LEFT JOIN coupon_definition cd ON cd.coupon_def_id = uc.coupon_def_id
            WHERE o.created_at >= #{from} AND o.created_at < #{to}
              AND o.merchant_id IS NOT NULL AND o.merchant_id <> ''
              AND EXISTS (SELECT 1 FROM order_revenue_split s
                          WHERE s.order_id = o.order_id
                            AND UPPER(COALESCE(s.status, '')) NOT IN ('VOIDED', 'REVERSED'))
            GROUP BY o.merchant_id
            """)
    java.util.List<java.util.Map<String, Object>> sumPromotionDiscountByMerchant(
            @Param("from") java.time.Instant from, @Param("to") java.time.Instant to);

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
                .eq(MerchantSettlementBill::getStatus, "PENDING"));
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
