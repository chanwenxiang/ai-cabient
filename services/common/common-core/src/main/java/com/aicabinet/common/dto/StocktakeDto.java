package com.aicabinet.common.dto;

import java.time.Instant;
import java.util.List;

/**
 * @param warehouseOperationMode   V658 仓库经营模式 DIRECT/NON_DIRECT，null=未配置
 * @param autoLossResponsibleParty 按经营模式自动判定的盘亏责任方
 *                                 （DIRECT→LINE_LEADER 线长 / NON_DIRECT→MERCHANT 商户）；
 *                                 未配置为 null，前端须让运营显式申报
 * @param lossMerchantId           非自营仓盘亏承担商户 merchant_id（自动判定 MERCHANT 时）
 * @param lossLineLeaderUserId     直营仓盘亏承担线长 user_id（自动判定 LINE_LEADER 时）
 */
public record StocktakeDto(
        Long stocktakeId,
        String stocktakeNo,
        String warehouseId,
        String warehouseName,
        String mode,
        String status,
        /** 盲盘未完成时 bookQty/diffQty/diffLineCount 为 null（不泄露账面与差异）。 */
        Integer bookQty,
        int countedQty,
        Integer diffQty,
        Integer diffLineCount,
        Long operatorId,
        String notes,
        Instant createdAt,
        Instant startedAt,
        Instant completedAt,
        List<StocktakeLineDto> lines,
        String warehouseOperationMode,
        String autoLossResponsibleParty,
        String lossMerchantId,
        Long lossLineLeaderUserId
) {
    /** 兼容既有构造方（未带 V658 自动判定字段）。 */
    public StocktakeDto(Long stocktakeId, String stocktakeNo, String warehouseId,
                        String warehouseName, String mode, String status, int bookQty,
                        int countedQty, int diffQty, int diffLineCount, Long operatorId,
                        String notes, Instant createdAt, Instant startedAt, Instant completedAt,
                        List<StocktakeLineDto> lines) {
        this(stocktakeId, stocktakeNo, warehouseId, warehouseName, mode, status, bookQty,
                countedQty, diffQty, diffLineCount, operatorId, notes, createdAt, startedAt,
                completedAt, lines, null, null, null, null);
    }
}
