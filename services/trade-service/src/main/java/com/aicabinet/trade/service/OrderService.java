package com.aicabinet.trade.service;

import com.aicabinet.common.dto.OrderReadModel;
import com.aicabinet.common.dto.OrderRefundRequest;
import com.aicabinet.common.dto.OrderRefundResultDto;
import com.aicabinet.common.dto.RefundEstimateDto;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.CabinetOrderLine;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.mapper.CabinetOrderLineMapper;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.aicabinet.trade.service.view.OrderViewAssembler;
import com.aicabinet.trade.support.ApiMessages;
import org.springframework.context.annotation.Lazy;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

@Service
public class OrderService {

    private final CabinetOrderMapper orderRepository;
    private final CabinetOrderLineMapper orderLineRepository;
    private final SettlementService settlementService;
    private final DisputeService disputeService;
    private final OrderViewAssembler orderViewAssembler;
    private final SkuCatalogMapper skuCatalogMapper;
    private final OrderPaymentService orderPaymentService;

    public OrderService(CabinetOrderMapper orderRepository,
                        CabinetOrderLineMapper orderLineRepository,
                        SettlementService settlementService,
                        @Lazy DisputeService disputeService,
                        OrderViewAssembler orderViewAssembler,
                        SkuCatalogMapper skuCatalogMapper,
                        OrderPaymentService orderPaymentService) {
        this.orderRepository = orderRepository;
        this.orderLineRepository = orderLineRepository;
        this.settlementService = settlementService;
        this.disputeService = disputeService;
        this.orderViewAssembler = orderViewAssembler;
        this.skuCatalogMapper = skuCatalogMapper;
        this.orderPaymentService = orderPaymentService;
    }

    @Transactional(readOnly = true)
    public PageResult<OrderReadModel> listMyOrders(Long userId, int page, int size) {
        Pageable pageable = PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 50));
        Page<CabinetOrder> result = orderRepository.findByUserIdOrderByCreatedAtDesc(userId, pageable);
        // R14-F2：跨单批量取图——旧写法逐单 toSummary → loadSkuImages 每单一次 sku_catalog
        // 点查（每页 +N 次）。改为整页收集行 → 一次 findByOrderIds + 一次 findBySkuIds。
        List<String> orderIds = result.getContent().stream()
                .map(o -> String.valueOf(o.getOrderId()))
                .toList();
        Map<String, String> pageImages = loadPageSkuImages(orderIds);
        // C-03：列表与详情同一口径——整页一次查支付流水，按 charged/refunded 覆盖金额与状态，
        // 避免列表显示原实付/已完成而详情显示部分退款/实际净额。
        Map<String, OrderPaymentService.LedgerTotals> ledgers =
                orderPaymentService.completedLedgerByOrderIds(orderIds);
        return new PageResult<>(
                result.getContent().stream()
                        .map(o -> applyLedger(toSummary(o, pageImages),
                                ledgers.get(String.valueOf(o.getOrderId()))))
                        .toList(),
                result.getNumber(),
                result.getSize(),
                result.getTotalElements()
        );
    }

    private OrderReadModel applyLedger(OrderReadModel model,
                                       OrderPaymentService.LedgerTotals totals) {
        if (model == null || totals == null
                || (totals.chargedCents() <= 0 && totals.refundedCents() <= 0)) {
            return model;
        }
        return orderViewAssembler.applyPaymentLedger(
                model, totals.chargedCents(), totals.refundedCents());
    }

    /** 整页所有订单行的 skuId → imageUrl 映射（两次批查，替代逐单 N 次 selectBatchIds）。 */
    private Map<String, String> loadPageSkuImages(List<String> orderIds) {
        if (orderIds == null || orderIds.isEmpty()) {
            return new java.util.HashMap<>();
        }
        try {
            List<CabinetOrderLine> allLines = orderLineRepository.findByOrderIds(orderIds);
            if (allLines == null || allLines.isEmpty()) {
                return new java.util.HashMap<>();
            }
            List<String> skuIds = allLines.stream()
                    .map(CabinetOrderLine::getSkuId)
                    .filter(Objects::nonNull)
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .distinct()
                    .toList();
            if (skuIds.isEmpty()) {
                return new java.util.HashMap<>();
            }
            Map<String, String> images = new java.util.HashMap<>();
            for (SkuCatalog sku : skuCatalogMapper.findBySkuIds(skuIds)) {
                if (sku != null && sku.getSkuId() != null && sku.getImageUrl() != null
                        && !sku.getImageUrl().isBlank()) {
                    images.put(sku.getSkuId().trim(), sku.getImageUrl().trim());
                }
            }
            return images;
        } catch (RuntimeException e) {
            return new java.util.HashMap<>(); // 与 loadSkuImages 同口径：订单读面不因配图缺失而失败
        }
    }

    private OrderReadModel toSummary(CabinetOrder order, Map<String, String> pageImages) {
        if (order.getLines() == null || order.getLines().isEmpty()) {
            order.setLines(new java.util.ArrayList<>(orderLineRepository.findByOrderId(order.getOrderId())));
        }
        return orderViewAssembler.assemble(
                order, order.getLines(), null, null, null, null, false, pageImages);
    }

    /** 待支付/处理中订单数（消息中心角标）。 */
    @Transactional(readOnly = true)
    public long countMyPendingOrders(Long userId) {
        return orderRepository.countByUserIdAndStatusIn(
                userId, java.util.List.of("PENDING", "PROCESSING", "UNPAID"));
    }

    @Transactional(readOnly = true)
    public OrderReadModel getMyOrder(Long userId, String orderId) {
        CabinetOrder order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.ORDER_NOT_FOUND));
        if (!order.getUserId().equals(userId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.ORDER_NOT_FOUND);
        }
        return settlementService.getOrderBySession(order.getSessionId());
    }

    @Transactional
    public OrderRefundResultDto refundMyOrder(Long userId, String orderId, OrderRefundRequest request) {
        return disputeService.refundByConsumer(userId, orderId, request);
    }

    /**
     * MA-512：按行退款预估（只读）。归属校验复用 getMyOrder 的「查不到即 404」范式（防 IDOR），
     * 金额走 settlementService 与写侧同一方法（铁律 51）——前端仅展示，实际金额以退款接口为准。
     * 空行集 = 全额退款预估（净实收剩余，W-10）。
     */
    @Transactional(readOnly = true)
    public RefundEstimateDto estimateMyRefund(Long userId, String orderId, OrderRefundRequest request) {
        CabinetOrder order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.ORDER_NOT_FOUND));
        if (!order.getUserId().equals(userId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.ORDER_NOT_FOUND);
        }
        List<OrderRefundRequest.PartialRefundLine> lines = request == null ? null : request.lines();
        if (lines == null || lines.isEmpty()) {
            // W-10：全额退款预估 = 有效实收剩余（P1-2 单源：max(流水净额, 冻结实收−已退)，
            // 与全额退写侧 SettlementWaiveRefundService 同口径）。前端确认弹窗此前拿
            // totalAmountCents，部分退款/争议退后总额大于实际到账额。
            return new RefundEstimateDto(Math.max(0,
                    orderPaymentService.effectivePaidNetCents(order)));
        }
        return new RefundEstimateDto(settlementService.estimatePartialRefundCents(order, lines));
    }

    private OrderReadModel toSummary(CabinetOrder order) {
        if (order.getLines() == null || order.getLines().isEmpty()) {
            order.setLines(new java.util.ArrayList<>(orderLineRepository.findByOrderId(order.getOrderId())));
        }
        return orderViewAssembler.assembleSummary(
                order, order.getLines(), null, null, null, null);
    }
}
