package com.aicabinet.trade.api.dto;

import java.time.Instant;
import java.time.LocalDate;

/**
 * 商户端「费用明细」行（2026-12-09）。
 *
 * <p>此前商户只能看到账单里的流量费**汇总数字**，看不到逐条扣费依据
 * （哪天、什么类型、多少钱、结清没有）——被扣费无从核对。运营侧台账
 * （OpsMerchantFeeLedgerController）有全量明细，这里只暴露商户可见字段，
 * 不含 merchantId / 内部操作备注等运营面信息。
 */
public record MerchantFeeLedgerItemDto(
        Long ledgerId,
        LocalDate feeDate,
        /** REN=租金 / DATA=流量费 */
        String feeType,
        long amountCents,
        /** PENDING=待结清 / SETTLED=已结清 */
        String status,
        Instant settledAt,
        String remark,
        /** 费用归属柜机（逐台行才有；商户级聚合行为 null） */
        String deviceId,
        /** 柜机名称（纯 ID 回填；查不到回落 deviceId） */
        String deviceName) {
    /** 兼容旧构造点：无柜机维度。 */
    public MerchantFeeLedgerItemDto(Long ledgerId, LocalDate feeDate, String feeType,
                                    long amountCents, String status, Instant settledAt,
                                    String remark) {
        this(ledgerId, feeDate, feeType, amountCents, status, settledAt, remark, null, null);
    }
}
