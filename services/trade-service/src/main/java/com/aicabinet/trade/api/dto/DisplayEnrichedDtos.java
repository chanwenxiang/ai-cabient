package com.aicabinet.trade.api.dto;

import com.aicabinet.common.dto.AdminSessionDto;
import com.aicabinet.common.dto.DisputeTicketDto;
import com.aicabinet.common.dto.OrderReadModel;
import com.aicabinet.common.dto.OrderViews;
import com.aicabinet.common.dto.OpsExceptionDto;
import com.aicabinet.common.dto.PullOffTaskDto;
import com.aicabinet.common.dto.ReplenishmentSuggestDto;
import com.aicabinet.common.dto.SkuDelistReviewDto;
import com.aicabinet.common.dto.UserFeedbackDto;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.fasterxml.jackson.annotation.JsonView;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * 运营读面展示回填 DTO（任务A）：在 common 基础 DTO 之上只增展示字段，JSON 向后兼容。
 *
 * <p>为什么包装而不是改 common record：本批次只改 trade-service；common DTO 被三端共用，
 * 加字段要同步全部构造点。{@link JsonUnwrapped} 使基础字段原样平铺，前端只多读新键。
 * 基础 DTO 已有同名字段（如 deviceName 快照可能为空）时，包装层用 {@code *DisplayName}
 * 避免 Jackson 重复属性；前端展示优先 *DisplayName、回落基础字段。
 *
 * <p>契约：FK 非空 ⇒ 对应 *Name 非空（主数据缺失/名称为空时回落可读占位，见
 * {@code DisplayEnrichmentService}）；手机号恒为脱敏值。金额汇总恒由服务端按
 * sku_catalog.price_cents × 数量计算（分，Long 防溢出），前端不得再自行汇总。
 * L-02：金额字段一律可空 Long——SKU 主数据缺失、无目录价时为 null（前端显
 * 「未统计」），不得用原始 long 回落 0 冒充真 ¥0.00；含未知行金额的单据
 * 总金额同样为 null，不给部分汇总的假总数。
 */
public final class DisplayEnrichedDtos {

    private DisplayEnrichedDtos() {}

    /** 通用用户回填：充值/发票等基础 DTO 只有 userId 的运营读面（无 JsonView 端点，故不加视图注解）。 */
    public record UserEnriched<T>(
            @JsonUnwrapped T base,
            String userName,
            String userPhone) {}

    /**
     * 运营订单：userName/userPhone + 设备/商户展示名兜底（快照为空时）。
     *
     * <p>🔴 {@code base} 必须带 {@code @JsonView(Admin)}：运营订单端点标了
     * {@code @JsonView(OrderViews.Admin)}，而 Spring Boot 默认关闭
     * {@code MapperFeature.DEFAULT_VIEW_INCLUSION}——无视图注解的
     * {@code @JsonUnwrapped} 属性会被整包裁掉，列表只剩下面四个展示字段，
     * 前端订单号列显「无单号」、金额/状态/会话全空（ApiResponse/PageResult
     * 标 Public 视图正是同一原因）。base 内各字段再按自身视图二次裁剪。
     */
    public record OrderEnriched(
            @JsonUnwrapped @JsonView(OrderViews.Admin.class) OrderReadModel base,
            @JsonView(OrderViews.Admin.class) String userName,
            @JsonView(OrderViews.Admin.class) String userPhone,
            @JsonView(OrderViews.Admin.class) String deviceDisplayName,
            @JsonView(OrderViews.Admin.class) String merchantDisplayName) {}

    /** 运营会话：userName/userPhone + 设备展示名兜底。 */
    public record SessionEnriched(
            @JsonUnwrapped AdminSessionDto base,
            String userName,
            String userPhone,
            String deviceDisplayName) {}

    /** 异常工单：用户/处理人/设备展示名。 */
    public record ExceptionEnriched(
            @JsonUnwrapped OpsExceptionDto base,
            String userName,
            String userPhone,
            String assigneeName,
            String deviceName) {}

    /** 用户反馈：提交人/处理人/设备展示名。 */
    public record FeedbackEnriched(
            @JsonUnwrapped UserFeedbackDto base,
            String userName,
            String userPhone,
            String handlerName,
            String deviceName) {}

    /** 争议工单：基础 DTO 无 userId，经 session 批量回填用户。 */
    public record DisputeEnriched(
            @JsonUnwrapped DisputeTicketDto base,
            Long userId,
            String userName,
            String userPhone,
            String deviceDisplayName) {}

    /** 仓库库存行：仓库名/商品名/图/单位/规格 + 服务端金额汇总。 */
    public record WarehouseInventoryEnriched(
            Long inventoryId,
            String warehouseId,
            String warehouseName,
            String skuId,
            String skuName,
            String skuImageUrl,
            String unit,
            String spec,
            String brand,
            String barcode,
            String batchNo,
            LocalDate productionDate,
            LocalDate expiryDate,
            int quantity,
            Long stockAmountCents) {}

    /** 仓库近效期行：同库存回填 + 到期天数/紧急度（基础 DTO 已算）。 */
    public record WarehouseExpiryEnriched(
            Long inventoryId,
            String warehouseId,
            String warehouseName,
            String skuId,
            String skuName,
            String skuImageUrl,
            String unit,
            String spec,
            String batchNo,
            LocalDate expiryDate,
            int quantity,
            int daysRemaining,
            boolean expired,
            String urgency,
            Long stockAmountCents) {}

    /** 货位库存行：仓库名/库位名/商品图/单位 + 金额汇总。 */
    public record WarehouseBinStockEnriched(
            Long id,
            Long binId,
            String warehouseId,
            String warehouseName,
            String binCode,
            String binName,
            String skuId,
            String skuName,
            String skuImageUrl,
            String unit,
            String spec,
            String batchNo,
            LocalDate productionDate,
            LocalDate expiryDate,
            int quantity,
            Long stockAmountCents) {}

    /** 库存流水行：仓库名/商品名/图/单位/库位/操作人。 */
    public record WarehouseMovementEnriched(
            Long movementId,
            String warehouseId,
            String warehouseName,
            String skuId,
            String skuName,
            String skuImageUrl,
            String unit,
            String batchNo,
            Long binId,
            String binCode,
            String binName,
            String movementType,
            int deltaQty,
            String refType,
            String refId,
            Long operatorId,
            String operatorName,
            Instant createdAt) {}

    /** 出库单行：商品名/图/单位/库位/设备展示名/到期 + 行金额（服务端算）。 */
    public record WarehouseOutboundLineEnriched(
            Long lineId,
            String deviceId,
            String deviceName,
            String deviceDisplayName,
            String skuId,
            String skuName,
            String skuImageUrl,
            String unit,
            String spec,
            String batchNo,
            LocalDate expiryDate,
            int quantity,
            int remainderQty,
            boolean picked,
            String handoverStatus,
            String slotId,
            Long binId,
            String binCode,
            String binName,
            Long lineAmountCents) {}

    /** 出库单：仓库名/领货人 + 总件数/总金额（服务端汇总行）。 */
    public record WarehouseOutboundEnriched(
            Long outboundId,
            String warehouseId,
            String warehouseName,
            Long routeId,
            String status,
            Long assigneeUserId,
            String assigneeName,
            String assigneePhone,
            String notes,
            Instant createdAt,
            Instant shippedAt,
            int totalQuantity,
            Long totalAmountCents,
            List<WarehouseOutboundLineEnriched> lines) {}

    /** 调拨单行：商品名/图/单位/调出调入库位 + 行金额。 */
    public record WarehouseTransferLineEnriched(
            Long lineId,
            String skuId,
            String skuName,
            String skuImageUrl,
            String unit,
            String spec,
            String batchNo,
            LocalDate expiryDate,
            int quantity,
            Long fromBinId,
            String fromBinCode,
            String fromBinName,
            Long toBinId,
            String toBinCode,
            String toBinName,
            int receivedQty,
            int lossQty,
            String lossReason,
            String lossNote,
            int returnedQty,
            int inTransitQty,
            Long lineAmountCents) {}

    /** 调拨单：调出/调入仓库名/操作人 + 总件数/总金额（服务端汇总）。 */
    public record WarehouseTransferEnriched(
            Long transferId,
            String transferNo,
            String fromWarehouseId,
            String fromWarehouseName,
            String toWarehouseId,
            String toWarehouseName,
            String status,
            String notes,
            Long operatorId,
            String operatorName,
            Instant shippedAt,
            Instant receivedAt,
            Instant createdAt,
            int totalQuantity,
            Long totalAmountCents,
            List<WarehouseTransferLineEnriched> lines) {}

    /** 在途行：仓库名（经出库单）/商品名/图/单位/库位/到期（经出库行）/设备展示名。 */
    public record WarehouseInTransitEnriched(
            Long transitId,
            Long outboundId,
            String warehouseId,
            String warehouseName,
            String deviceId,
            String deviceName,
            String deviceDisplayName,
            String skuId,
            String skuName,
            String skuImageUrl,
            String unit,
            String spec,
            String batchNo,
            LocalDate expiryDate,
            Long binId,
            String binCode,
            String binName,
            int quantity,
            String status,
            Instant createdAt,
            Instant receivedAt,
            Long lineAmountCents) {}

    /** 补货建议：设备名/归属仓名/商品名/图/单位 + 建议金额（服务端算）。 */
    public record ReplenishmentSuggestEnriched(
            @JsonUnwrapped ReplenishmentSuggestDto base,
            String deviceName,
            String warehouseId,
            String warehouseName,
            String skuName,
            String skuImageUrl,
            Long suggestAmountCents) {}

    /** 下架（近效期 PullOff）任务：设备名/商品名/图/单位。 */
    public record PullOffEnriched(
            @JsonUnwrapped PullOffTaskDto base,
            String deviceName,
            String skuName,
            String skuImageUrl,
            String unit) {}

    /** SKU 下架审核：商品图/单位/审核人展示名（skuName 基础 DTO 已有）。 */
    public record SkuDelistEnriched(
            @JsonUnwrapped SkuDelistReviewDto base,
            String skuImageUrl,
            String unit,
            String reviewedByName) {}
}
