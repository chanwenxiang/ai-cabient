package com.aicabinet.common.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/**
 * 商户批量调价（第四轮 B2）：勾选多柜同价一次提交。
 *
 * <p>逐条独立落库、逐条回结果（见 {@link BatchMerchantSkuPriceResultDto}）：
 * 单条越界/版本冲突/无柜机权限只失败该条，不整批回滚——20 柜同价时一柜冲突
 * 不应让其余 19 柜白改。金额恒为整数分；{@code priceCents=null} 表示取消覆盖恢复基准价。
 * 幂等：目标价与现覆盖价相同（且已启用）时服务端直接回现行行，不重复写审计、不涨版本，
 * 客户端超时重试同一批请求安全。
 */
public record BatchUpdateMerchantSkuPriceRequest(
        List<Item> items
) {
    /**
     * 🔴 必须显式命名：嵌套 record 简单名 Item 与 VisionRecognitionResultDto.Item、
     * BatchRefundResultDto.Item 碰撞，springdoc 只保留一个 Item schema ⇒ 8ef18508
     * 重生成的 openapi.ts 里本请求 items 被误绑视觉识别 Item（skuId/quantity/confidence），
     * deviceId/priceCents/expectedVersion 全丢。改名后须重跑 gen:api-types。
     */
    @Schema(name = "BatchMerchantSkuPriceItem")
    public record Item(
            String deviceId,
            String skuId,
            Integer priceCents,
            /** 已有覆盖价时必填；与列表 priceVersion 一致，冲突该条 HTTP 409。 */
            Long expectedVersion
    ) {}
}
