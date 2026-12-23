package com.aicabinet.common.dto;

import java.util.List;

/**
 * 开门柜盘点提交结果：逐行前后账面与差值（正=盘盈/负=盘亏），供前端即时回显。
 * <p>2026-12-23 混合模式：盘亏即时调账（{@link #lines}）；盘盈不再即时加库存，而是进入
 * {@link #pendingGainLines} 等待平台审批（审批通过后才生成盘盈凭据并入可售库存）。</p>
 */
public record MerchantDoorStocktakeResult(
        String deviceId,
        String refId,
        List<LineResult> lines,
        /** 本次盘盈调整单号；无盘盈行为 null。 */
        String pendingApprovalDocNo,
        /** 待审批的盘盈行。 */
        List<PendingGainLine> pendingGainLines
) {
    /** 兼容旧构造（无盘盈待审批信息）。 */
    public MerchantDoorStocktakeResult(String deviceId, String refId, List<LineResult> lines) {
        this(deviceId, refId, lines, null, List.of());
    }

    public record LineResult(
            String skuId,
            int quantityBefore,
            int quantityAfter,
            int delta
    ) {
    }

    public record PendingGainLine(
            String skuId,
            int quantityBefore,
            int countedQuantity,
            int delta
    ) {
    }
}
