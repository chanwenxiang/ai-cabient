package com.aicabinet.common.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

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
        Double longitude,
        /**
         * 草稿所属柜机（防盘点串柜）：前端在加载台账时绑定、提交时原样带回；
         * 与路径 deviceId 不一致时服务端整单 409，绝不把 A 柜实盘记到 B 柜。
         * 为空表示旧版客户端，退回仅按路径柜机处理（兼容存量小程序）。
         */
        String deviceId,
        /**
         * 提交意图幂等键（同自助补货 clientRequestNo 契约）：同一意图超时重试复用同键，
         * 服务端按「键 + 柜机 + 操作人 + 明细指纹」核对，异柜/异人/异明细复用同键整单 409。
         * 为空表示旧版客户端，不做幂等凭证落库。
         */
        String clientRequestNo,
        /**
         * 盘亏责任方（商户小程序 RESPONSIBLE_PARTIES 同集）：MERCHANT 商户 / SUPPLIER 供应商 /
         * LOGISTICS 物流 / NONE 无责任方（自然损耗）/ UNDETERMINED 待认定。前端有盘亏行时
         * 必选、无盘亏行不传；服务端落盘点事件 detail + 审计并纳入幂等指纹。此前 DTO 无此
         * 字段，前端透传被 Jackson 静默丢弃，责任归属无从追溯。为空表示旧版客户端未传。
         */
        @Size(max = 16)
        @Pattern(regexp = "MERCHANT|SUPPLIER|LOGISTICS|NONE|UNDETERMINED",
                message = "responsibleParty 取值不合法")
        String responsibleParty
) {
    /** 兼容不带柜机绑定与幂等键的旧客户端与既有调用点。 */
    public MerchantDoorStocktakeRequest(List<StocktakeLine> lines, String photoEvidenceUrl,
                                        Double latitude, Double longitude) {
        this(lines, photoEvidenceUrl, latitude, longitude, null, null, null);
    }

    /** 兼容不带责任方的既有调用点（旧版客户端与存量测试）。 */
    public MerchantDoorStocktakeRequest(List<StocktakeLine> lines, String photoEvidenceUrl,
                                        Double latitude, Double longitude,
                                        String deviceId, String clientRequestNo) {
        this(lines, photoEvidenceUrl, latitude, longitude, deviceId, clientRequestNo, null);
    }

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
