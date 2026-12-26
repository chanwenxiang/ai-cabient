package com.aicabinet.trade.support;

/**
 * 批次成本整数分精确分摊（第10轮批次3）。
 *
 * <p>每件成本除以件装数取整会丢余数：如 100 分/件、件装 3 支，float 取整得
 * 33 分/支，3 支合计 99 分丢 1 分；1 分/件、件装 24 支取整得 0 分/支，
 * 整批成本被记成 0，报损/盘亏审批阈值系统性失真。本类只做整数分运算：
 * 分摊额向下取整、余数留在剩余库存成本里，最后一支取走全部剩余，
 * 全程守恒（Σ分摊 = 总成本），不丢不造。</p>
 */
public final class BatchCostAllocator {

    private BatchCostAllocator() {
    }

    /**
     * 从「剩余总成本 totalCents / 剩余数量 totalQty」中取走 takeQty 的成本（分）。
     * takeQty == totalQty 时返回全部剩余（余数在此收口）；否则向下取整，
     * 余数留在剩余部分，后续分摊继续携带。
     */
    public static long allocate(long totalCents, long totalQty, long takeQty) {
        if (totalQty <= 0 || takeQty <= 0) {
            return 0L;
        }
        if (takeQty >= totalQty) {
            return totalCents;
        }
        // totalCents * takeQty 可能溢出 long 的极端脏数据用 BigInteger 兜底，正常路径纯 long。
        if (totalCents > Long.MAX_VALUE / takeQty) {
            return java.math.BigInteger.valueOf(totalCents)
                    .multiply(java.math.BigInteger.valueOf(takeQty))
                    .divide(java.math.BigInteger.valueOf(totalQty))
                    .longValueExact();
        }
        return totalCents * takeQty / totalQty;
    }

    /**
     * 按「每件价 caseCostCents / 件装 packQty 支」估算 pieces 支的成本（分）：
     * 整件部分按件价精确计，零头支数按 {@link #allocate} 分摊余数不丢。
     * pieces 小于件装时结果可以为 0（真值不足 1 分），调用方不得把 0 当未知。
     */
    public static long caseCostForPieces(long caseCostCents, int packQty, long pieces) {
        if (pieces <= 0 || caseCostCents <= 0) {
            return 0L;
        }
        int pack = Math.max(1, packQty);
        long fullCases = pieces / pack;
        long remainderPieces = pieces % pack;
        return fullCases * caseCostCents + allocate(caseCostCents, pack, remainderPieces);
    }
}
