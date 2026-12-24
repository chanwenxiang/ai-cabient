package com.aicabinet.common.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;

import java.time.LocalDate;
import java.util.List;

/**
 * 开门柜盘点提交（2026-10-28）：逐商品实盘覆盖式调账。
 * <p>实盘数即最终数：服务端按 台账→实盘 差值自动加/减（多了补 STOCKTAKE 批次、
 * 少了按 FEFO 扣减），批次/台账/聚合三层账一起动。无弹簧柜货道概念。</p>
 */
public record MerchantDoorStocktakeRequest(
        @NotEmpty @Valid List<StocktakeLine> lines,
        /** 盘点照片凭证；商户开启 photoStocktake 时必填 */
        String photoEvidenceUrl,
        /** 盘点定位（可选，凭证防伪，写入盘点事件 detail） */
        Double latitude,
        Double longitude
) {
    /**
     * 单商品实盘行。countedQuantity = 柜里数到的总数（覆盖式，非增量）。
     *
     * <p>expectedQuantity = 商户**看到台账那一刻**的账面数（乐观并发快照，2026-12-15 审查 P2）。
     * 服务端在批次锁内发现库内当前值已不等于它（盘点期间发生了销售扣减/补货等）就整单 409，
     * 让商户重新核对——否则「实盘绝对值覆盖」会把期间那笔销售直接抹掉。
     * 为空表示旧版客户端不带快照，跳过该校验（兼容存量小程序）。
     */
    public record StocktakeLine(
            @NotBlank String skuId,
            @Min(0) int countedQuantity,
            @Min(0) Integer expectedQuantity,
            /** C9 盘盈实物实际生产日期（现场看包装录入）；盘亏/持平可空。 */
            LocalDate productionDate,
            /** C9 盘盈实物实际到期日期；未录入时盘盈审批后入 BLOCKED 待核，不可售。 */
            LocalDate expiryDate
    ) {
        /** 兼容不带快照的旧客户端与既有调用点。 */
        public StocktakeLine(String skuId, int countedQuantity) {
            this(skuId, countedQuantity, null, null, null);
        }

        public StocktakeLine(String skuId, int countedQuantity, Integer expectedQuantity) {
            this(skuId, countedQuantity, expectedQuantity, null, null);
        }
    }
}
