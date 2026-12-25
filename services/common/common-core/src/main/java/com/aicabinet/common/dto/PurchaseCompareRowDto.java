package com.aicabinet.common.dto;

/**
 * 采购对比行：按「补货员 × SKU」对照窗口内采购收货与补货上架/下架支数（只读聚合）。
 *
 * <p>口径（与 {@code TallyLedgerService#purchaseCompare} 同源，改一处须同步另一处）：
 * <ul>
 *   <li>{@code purchaseReceivedQty} = 采购收货 allocation 净支数
 *       （{@code received_qty - returned_qty}，逐行下限 0），按收货仓的主责人
 *       （{@code warehouse_manager} 最早绑定者）归属到补货员；仓无负责人时落
 *       「未归属」桶（{@code userId=null}、{@code userName=未归属}）。</li>
 *   <li>{@code restockQty} / {@code pullOffQty} = 已完成（COMPLETED）且已应用
 *       （applied）补货行的上架（RESTOCK）/ 下架（非 RESTOCK）支数绝对值，
 *       按任务操作员归属。</li>
 *   <li>{@code differenceQty} = {@code purchaseReceivedQty - restockQty + pullOffQty}
 *       （采购净收货 − 净上架；正数=尚有货未净上架，负数=净上架超过窗口内采购收货，
 *       常见于消耗窗口前库存）。</li>
 * </ul>
 * 两侧以 FULL OUTER JOIN 对齐：只有采购没有补货、或只有补货没有采购的行都会出现，
 * 缺失侧支数为 0。
 */
public record PurchaseCompareRowDto(
        Long userId,
        String userName,
        String skuId,
        String skuName,
        long purchaseReceivedQty,
        long restockQty,
        long pullOffQty,
        long differenceQty
) {}
