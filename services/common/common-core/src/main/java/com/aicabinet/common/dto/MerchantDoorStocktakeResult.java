package com.aicabinet.common.dto;

import java.util.List;

/**
 * 开门柜盘点提交结果：逐行前后账面与差值（正=盘盈/负=盘亏），供前端即时回显。
 * <p>2026-12-23 混合模式：盘亏即时调账（{@link #lines}）；盘盈进入调整单待审批/小额免审。</p>
 * <p>2026-12-31 盘点闭环补充：盘盈按后端实际落账结果拆为
 * {@link #autoApprovedGainLines 小额免审已可售}、{@link #pendingGainLines 待审批}、
 * {@link #blockedExpiryGainLines 待核保质期（已批但批次 BLOCKED）}；
 * 盘亏走盘亏治理，拆为 {@link #lines 已即时落账（含报损台账单号）}与
 * {@link #pendingLossLines 超阈值待审批}。</p>
 */
public record MerchantDoorStocktakeResult(
        String deviceId,
        String refId,
        List<LineResult> lines,
        /** 本次待审批盘盈调整单号；无待审批盘盈行或小额免审时为 null。 */
        String pendingApprovalDocNo,
        /** 待审批的盘盈行（平台审批通过前不入可售库存）。 */
        List<PendingGainLine> pendingGainLines,
        /** 小额免审已入账盘盈行（效期可售、已生成可售批次）。 */
        List<GainLineResult> autoApprovedGainLines,
        /** 待核保质期盘盈行（已审批/免审但批次 BLOCKED，待后台核实效期放行）。 */
        List<GainLineResult> blockedExpiryGainLines,
        /** 盘亏调整单号（即时落账或待审批共用）；无盘亏行为 null。 */
        String lossDocNo,
        /** 盘亏是否转审批（true=库存未动，false=已即时落账并写报损台账）。 */
        boolean lossPendingApproval,
        /** 超阈值待审批的盘亏行。 */
        List<PendingLossLine> pendingLossLines
) {
    /** 兼容旧构造（无盘盈待审批信息）。 */
    public MerchantDoorStocktakeResult(String deviceId, String refId, List<LineResult> lines) {
        this(deviceId, refId, lines, null, List.of(), List.of(), List.of(), null, false, List.of());
    }

    /** 兼容旧构造（仅盘盈待审批信息）。 */
    public MerchantDoorStocktakeResult(String deviceId, String refId, List<LineResult> lines,
                                       String pendingApprovalDocNo,
                                       List<PendingGainLine> pendingGainLines) {
        this(deviceId, refId, lines, pendingApprovalDocNo, pendingGainLines,
                List.of(), List.of(), null, false, List.of());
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

    /** 已落账盘盈行（小额免审可售 / 待核保质期共用；docNo=调整单号）。 */
    public record GainLineResult(
            String skuId,
            int quantityBefore,
            int countedQuantity,
            int delta,
            String docNo
    ) {
    }

    /** 待审批盘亏行（超阈值；库存未动）。 */
    public record PendingLossLine(
            String skuId,
            int quantityBefore,
            int countedQuantity,
            int delta,
            String docNo
    ) {
    }
}
