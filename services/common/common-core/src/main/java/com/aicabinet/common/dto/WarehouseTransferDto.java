package com.aicabinet.common.dto;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public record WarehouseTransferDto(
        Long transferId,
        String transferNo,
        String fromWarehouseId,
        String toWarehouseId,
        String status,
        String notes,
        Long operatorId,
        Instant shippedAt,
        Instant receivedAt,
        Instant createdAt,
        List<WarehouseTransferLineDto> lines
) {
    public record WarehouseTransferLineDto(
            Long lineId,
            String skuId,
            String batchNo,
            LocalDate expiryDate,
            int quantity,
            Long fromBinId,
            Long toBinId,
            /** V314：实收数量。 */
            int receivedQty,
            /** V314：在途损耗数量（发运 − 实收）。 */
            int lossQty,
            /** V314：在途损耗原因。 */
            String lossReason,
            /** V314：在途损耗备注。 */
            String lossNote,
            /** V617 C10：累计退回调出仓数量。 */
            int returnedQty,
            /** V617 C10：在途占用量 = quantity - received - loss - returned（前端待展示）。 */
            int inTransitQty
    ) {
        public WarehouseTransferLineDto(Long lineId, String skuId, String batchNo, LocalDate expiryDate,
                                        int quantity, Long fromBinId, Long toBinId,
                                        int receivedQty, int lossQty, String lossReason, String lossNote) {
            this(lineId, skuId, batchNo, expiryDate, quantity, fromBinId, toBinId,
                    receivedQty, lossQty, lossReason, lossNote, 0,
                    Math.max(0, quantity - receivedQty - lossQty));
        }
    }
}
