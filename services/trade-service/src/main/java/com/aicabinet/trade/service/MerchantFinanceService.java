package com.aicabinet.trade.service;

import com.aicabinet.common.dto.*;
import com.aicabinet.trade.config.ProfitSharingProperties;
import com.aicabinet.trade.config.WeChatPayProperties;
import com.aicabinet.trade.domain.*;
import com.aicabinet.trade.dto.OrderVideoPlaylistDto;
import com.aicabinet.trade.payment.WeChatProfitSharingService;
import com.aicabinet.trade.mapper.*;
import com.aicabinet.trade.service.view.OrderViewAssembler;
import com.aicabinet.trade.support.ApiMessages;
import com.aicabinet.trade.support.MerchantPortalGuard;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.data.domain.*;
import org.springframework.http.HttpStatus;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import com.aicabinet.trade.support.ScheduleZones;
import java.time.*;
import java.util.*;
import java.util.stream.Collectors;

/**
 * 商户财务/结算/订单相关的查询与导出。
 */
@Service
public class MerchantFinanceService {
    private static final String MERCHANT_SETTLEMENTS_VIEW = "merchant:settlements:view";


    private static final int EXPORT_LIMIT = 5000;
    // §10#67（2026-12-06）：待结算口径收口到 RevenueSplitStatuses.PENDING_SETTLE 单源。
    // 原清单把 LEDGER_ONLY 也算「待结算」，而 LEDGER_ONLY 的权威语义是「仅记账、商户份额
    // 已整笔入钱包」（V382 / WeChatProfitSharingService 零抽成闸）——资金日账单
    // （FundBillService.isMerchantCreditedStatus）与月结单都把它算「已入账」，
    // 商户端独算「待结算」，同一笔钱两张报表两个含义，且「待结算金额」虚含已入钱包的份额。
    // 修复 = LEDGER_ONLY 移出待结算；三个口径的状态集一律引用 RevenueSplitStatuses 常量，
    // 不再私写字面量清单。
    private static final List<String> PENDING_SPLIT_STATUSES = RevenueSplitStatuses.PENDING_SETTLE;
    private static final List<String> FAILED_SPLIT_STATUSES = RevenueSplitStatuses.FAILED_SETTLE;

    private final PermissionService permissionService;
    private final MerchantFeaturePackService merchantFeaturePackService;
    private final MerchantPortalGuard merchantPortalGuard;
    private final CabinetOrderMapper orderRepository;
    private final CabinetOrderLineMapper orderLineRepository;
    private final OrderRevenueSplitMapper splitRepository;
    private final MerchantMapper merchantRepository;
    private final SettlementService settlementService;
    private final WeChatProfitSharingService profitSharingService;
    private final ProfitSharingProperties profitSharingProperties;
    private final WeChatPayProperties weChatPayProperties;
    private final ShoppingSessionMapper sessionRepository;
    private final JiangyiOrderVideoService jiangyiOrderVideoService;
    private final OrderViewAssembler orderViewAssembler;
    private final MerchantSettlementBillMapper settlementBillRepository;
    private final MerchantSettlementBillAdjustmentMapper settlementBillAdjustmentRepository;
    private final DeviceDataFeeBillMapper dataFeeBillRepository;
    /** MA-272：月账单「流量费」读真扣台账（merchant_fee_ledger）而不是月度出账表。 */
    private final MerchantFeeLedgerMapper feeLedgerRepository;
    /** 经 Spring 代理调用本类 @Transactional 方法，避免自调用失效。 */
    private final MerchantFinanceService self;

    /** 批次2 柜名回填（可选注入，不改构造器签名）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aicabinet.trade.support.DisplayEnrichmentService displayEnrichmentService;

    public MerchantFinanceService(PermissionService permissionService,
                                  MerchantFeaturePackService merchantFeaturePackService,
                                  MerchantPortalGuard merchantPortalGuard,
                                  CabinetOrderMapper orderRepository,
                                  CabinetOrderLineMapper orderLineRepository,
                                  OrderRevenueSplitMapper splitRepository,
                                  MerchantMapper merchantRepository,
                                  SettlementService settlementService,
                                  WeChatProfitSharingService profitSharingService,
                                  ProfitSharingProperties profitSharingProperties,
                                  WeChatPayProperties weChatPayProperties,
                                  ShoppingSessionMapper sessionRepository,
                                  JiangyiOrderVideoService jiangyiOrderVideoService,
                                  OrderViewAssembler orderViewAssembler,
                                  MerchantSettlementBillMapper settlementBillRepository,
                                  MerchantSettlementBillAdjustmentMapper settlementBillAdjustmentRepository,
                                  DeviceDataFeeBillMapper dataFeeBillRepository,
                                  MerchantFeeLedgerMapper feeLedgerRepository,
                                  @Lazy MerchantFinanceService self) {
        this.permissionService = permissionService;
        this.merchantFeaturePackService = merchantFeaturePackService;
        this.merchantPortalGuard = merchantPortalGuard;
        this.orderRepository = orderRepository;
        this.orderLineRepository = orderLineRepository;
        this.splitRepository = splitRepository;
        this.merchantRepository = merchantRepository;
        this.settlementService = settlementService;
        this.profitSharingService = profitSharingService;
        this.profitSharingProperties = profitSharingProperties;
        this.weChatPayProperties = weChatPayProperties;
        this.sessionRepository = sessionRepository;
        this.jiangyiOrderVideoService = jiangyiOrderVideoService;
        this.orderViewAssembler = orderViewAssembler;
        this.settlementBillRepository = settlementBillRepository;
        this.settlementBillAdjustmentRepository = settlementBillAdjustmentRepository;
        this.dataFeeBillRepository = dataFeeBillRepository;
        this.feeLedgerRepository = feeLedgerRepository;
        this.self = self;
    }

    @Transactional(readOnly = true)
    public PageResult<OrderReadModel> listOrders(Long userId, MerchantOrderListQuery query) {
        permissionService.requirePermission(userId, "merchant:orders:list");
        merchantPortalGuard.requireAccess(userId);
        Pageable pageable = PageRequest.of(query.page(), Math.min(query.size(), 100));
        Page<CabinetOrder> result = queryOrders(userId, query.deviceId(), query.status(),
                query.fromDate(), query.toDate(), query.keyword(), query.excludeZeroAmount(),
                query.restrictDeviceIds(), pageable);
        List<String> orderIds = result.getContent().stream().map(CabinetOrder::getOrderId).toList();
        Map<String, List<CabinetOrderLine>> linesByOrder = orderLineRepository.findByOrderIds(orderIds)
                .stream()
                .collect(Collectors.groupingBy(CabinetOrderLine::getOrderId));
        Map<String, String> splitStatusByOrder = splitRepository.findByOrderIdIn(orderIds).stream()
                .filter(s -> s.getOrderId() != null && s.getStatus() != null && !s.getStatus().isBlank())
                .collect(Collectors.toMap(OrderRevenueSplit::getOrderId, OrderRevenueSplit::getStatus, (a, b) -> a, java.util.HashMap::new));
        return new PageResult<>(
                result.getContent().stream()
                        .map(o -> orderViewAssembler.assembleSummary(
                                o,
                                linesByOrder.getOrDefault(o.getOrderId(), List.of()),
                                splitStatusByOrder.get(o.getOrderId()),
                                null,
                                null,
                                null))
                        .toList(),
                result.getNumber(), result.getSize(), result.getTotalElements()
        );
    }

    public record MerchantOrderListQuery(
            int page, int size, String deviceId, String status, String fromDate, String toDate, String keyword,
            boolean excludeZeroAmount, java.util.Collection<String> restrictDeviceIds) {

        /** 兼容旧 8 参调用（无组织收窄）。 */
        public MerchantOrderListQuery(int page, int size, String deviceId, String status,
                                      String fromDate, String toDate, String keyword,
                                      boolean excludeZeroAmount) {
            this(page, size, deviceId, status, fromDate, toDate, keyword, excludeZeroAmount, null);
        }
    }

    @Transactional(readOnly = true)
    public OrderReadModel getOrder(Long userId, String orderId) {
        permissionService.requirePermission(userId, "merchant:orders:list");
        merchantPortalGuard.requireAccess(userId);
        CabinetOrder order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.ORDER_NOT_FOUND));
        assertOrderBelongsToMerchant(userId, order);
        return settlementService.getOrderBySession(order.getSessionId());
    }

    /**
     * 商户端取本商户订单的购物视频清单（CB-030）。
     *
     * <p>来源=将邑视频台账 {@code jiangyi_order_video}，逐片签发短时效预签名地址
     * （{@code JIANGYI}）—— 桶私有、直传角色只有 PutObject，原始地址必然 403。
     * 旧边缘 {@code EDGE} 源已随旧视频链退役（2026-10-11 批6）；无台账行即 {@code NONE}。</p>
     */
    @Transactional(readOnly = true)
    public OrderVideoPlaylistDto orderVideos(Long userId, String orderId) {
        permissionService.requirePermission(userId, "merchant:orders:list");
        merchantPortalGuard.requireAccess(userId);
        CabinetOrder order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.ORDER_NOT_FOUND));
        assertOrderBelongsToMerchant(userId, order);
        String sessionId = order.getSessionId();
        if (sessionId == null || sessionId.isBlank()) {
            return new OrderVideoPlaylistDto(OrderVideoPlaylistDto.SOURCE_NONE, List.of());
        }
        return JiangyiOrderVideoService.playlist(jiangyiOrderVideoService.playByOrderNo(sessionId));
    }

    @Transactional(readOnly = true)
    public byte[] exportOrdersCsv(Long userId, String deviceId) {
        return exportOrdersCsv(userId, deviceId, null);
    }

    /**
     * M1（外部82条）：订单导出必须与列表同范围——列表按所选组织 merchantId 收窄到该商户
     * 设备集，导出此前忽略 merchantId，多商户账号在单组织视图导出却拿到全部商户订单。
     * restrictDeviceIds 由调用方按 merchantId 的设备集算好传入，与 BIZ 包范围取交集。
     */
    @Transactional(readOnly = true)
    public byte[] exportOrdersCsv(Long userId, String deviceId,
                                  java.util.Collection<String> restrictDeviceIds) {
        permissionService.requirePermission(userId, "merchant:reports:export");
        merchantPortalGuard.requireAccess(userId);
        Pageable pageable = PageRequest.of(0, EXPORT_LIMIT, Sort.by(Sort.Direction.DESC, "createdAt"));
        Page<CabinetOrder> page = queryOrders(userId, deviceId, null, null, null, null, false,
                restrictDeviceIds, pageable);
        Map<String, Integer> qtyByOrder = orderLineRepository.sumQuantityByOrderIds(
                page.getContent().stream().map(CabinetOrder::getOrderId).toList());
        // 第六轮路C 对账中文化：中文表头、金额元+分并存、柜名补充编号、状态中文、合计行、截断标记。
        StringBuilder sb = new StringBuilder(
                "订单号,会话号,货柜名称,货柜编号,订单金额(元),订单金额(分),已退款(元),已退款(分),订单状态,商品件数,下单时间\n");
        long totalCents = 0;
        long refundedCents = 0;
        long totalQty = 0;
        for (CabinetOrder o : page.getContent()) {
            totalCents += o.getTotalAmountCents();
            refundedCents += o.getRefundedCents();
            int qty = qtyByOrder.getOrDefault(o.getOrderId(), 0);
            totalQty += qty;
            sb.append(csv(o.getOrderId())).append(',')
                    .append(csv(o.getSessionId())).append(',')
                    .append(csvText(o.getDeviceName() == null || o.getDeviceName().isBlank()
                            ? o.getDeviceId() : o.getDeviceName())).append(',')
                    .append(csv(o.getDeviceId())).append(',')
                    .append(com.aicabinet.trade.service.support.ReconciliationCsv
                            .yuan(o.getTotalAmountCents())).append(',')
                    .append(o.getTotalAmountCents()).append(',')
                    .append(com.aicabinet.trade.service.support.ReconciliationCsv
                            .yuan(o.getRefundedCents())).append(',')
                    .append(o.getRefundedCents()).append(',')
                    .append(csv(com.aicabinet.trade.service.support.ReconciliationCsv
                            .orderStatusLabel(o.getStatus()))).append(',')
                    .append(qty).append(',')
                    .append(csv(com.aicabinet.trade.service.support.ReconciliationCsv
                            .timestamp(o.getCreatedAt()))).append('\n');
        }
        sb.append("合计,,,,")
                .append(com.aicabinet.trade.service.support.ReconciliationCsv.yuan(totalCents)).append(',')
                .append(totalCents).append(',')
                .append(com.aicabinet.trade.service.support.ReconciliationCsv.yuan(refundedCents)).append(',')
                .append(refundedCents).append(",,").append(totalQty).append(",\n");
        sb.append(com.aicabinet.trade.service.support.ReconciliationCsv.truncationNote(
                page.getTotalElements(), page.getContent().size(), EXPORT_LIMIT));
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    @Transactional(readOnly = true)
    public MerchantSettlementOverviewDto getSettlementOverview(Long userId) {
        permissionService.requirePermission(userId, MERCHANT_SETTLEMENTS_VIEW);
        merchantPortalGuard.requireAccess(userId);
        Set<String> merchantIds = merchantFeaturePackService.allowedMerchantIdsForPack(
                userId, MerchantFeaturePacks.BIZ);
        if (merchantIds == null || merchantIds.isEmpty()) {
            return new MerchantSettlementOverviewDto(0, 0, 0, 0, buildProfitSharingStatus(), List.of());
        }
        long pendingAmount = splitRepository.sumMerchantCentsByMerchantIdInAndStatusIn(
                merchantIds, PENDING_SPLIT_STATUSES);
        long pendingCount = splitRepository.countByMerchantIdInAndStatusIn(merchantIds, PENDING_SPLIT_STATUSES);
        Instant startOfMonth = LocalDate.now(ScheduleZones.ZONE).withDayOfMonth(1)
                .atStartOfDay(ScheduleZones.ZONE).toInstant();
        long settledMonth = splitRepository.sumSuccessMerchantCentsByMerchantIdInSince(merchantIds, startOfMonth);
        long failedCount = splitRepository.countByMerchantIdInAndStatusIn(merchantIds, FAILED_SPLIT_STATUSES);
        Map<String, String> merchantNames = merchantRepository.findAll().stream()
                .filter(m -> merchantIds.contains(m.getMerchantId()))
                .collect(Collectors.toMap(Merchant::getMerchantId, Merchant::getMerchantName, (a, b) -> a, java.util.HashMap::new));
        List<RevenueSplitDto> recentFailures = toSplitDtos(splitRepository
                .findTop5ByMerchantIdInAndStatusInOrderByCreatedAtDesc(merchantIds, FAILED_SPLIT_STATUSES),
                merchantNames);
        return new MerchantSettlementOverviewDto(
                pendingAmount, pendingCount, settledMonth, failedCount,
                buildProfitSharingStatus(), recentFailures);
    }

    /**
     * 商户端费用明细（2026-12-09）：账单里只有流量费汇总，商户被扣费无从核对。
     * 范围口径同结算（BIZ 功能包内的商户），只读最近 200 条。
     */
    @Transactional(readOnly = true)
    public com.aicabinet.common.dto.PageResult<com.aicabinet.trade.api.dto.MerchantFeeLedgerItemDto> listFeeLedgers(
            Long userId, String status, String feeType) {
        permissionService.requirePermission(userId, MERCHANT_SETTLEMENTS_VIEW);
        merchantPortalGuard.requireAccess(userId);
        Set<String> merchantIds = merchantFeaturePackService.allowedMerchantIdsForPack(
                userId, MerchantFeaturePacks.BIZ);
        if (merchantIds == null || merchantIds.isEmpty()) {
            return new com.aicabinet.common.dto.PageResult<>(List.of(), 1, 200, 0);
        }
        // 2026-12-09 复审 #29：原先只返回 List（硬截断 200 条，前端只能靠 length>=200 猜是否截断）。
        // 现在带 total：前端可显示「共 N 条 / 仅显示最近 200 条」，恰好 200 条时也不误报。
        long total = feeLedgerRepository.selectCount(com.baomidou.mybatisplus.core.toolkit.Wrappers
                .<com.aicabinet.trade.domain.MerchantFeeLedger>lambdaQuery()
                .in(com.aicabinet.trade.domain.MerchantFeeLedger::getMerchantId, merchantIds)
                .eq(status != null && !status.isBlank(),
                        com.aicabinet.trade.domain.MerchantFeeLedger::getStatus, status)
                .eq(feeType != null && !feeType.isBlank(),
                        com.aicabinet.trade.domain.MerchantFeeLedger::getFeeType, feeType));
        List<com.aicabinet.trade.api.dto.MerchantFeeLedgerItemDto> items = feeLedgerRepository.selectList(
                        com.baomidou.mybatisplus.core.toolkit.Wrappers
                                .<com.aicabinet.trade.domain.MerchantFeeLedger>lambdaQuery()
                                .in(com.aicabinet.trade.domain.MerchantFeeLedger::getMerchantId, merchantIds)
                                .eq(status != null && !status.isBlank(),
                                        com.aicabinet.trade.domain.MerchantFeeLedger::getStatus, status)
                                .eq(feeType != null && !feeType.isBlank(),
                                        com.aicabinet.trade.domain.MerchantFeeLedger::getFeeType, feeType)
                                .orderByDesc(com.aicabinet.trade.domain.MerchantFeeLedger::getFeeDate)
                                .orderByDesc(com.aicabinet.trade.domain.MerchantFeeLedger::getLedgerId)
                                .last("limit 200"))
                .stream()
                .map(l -> new com.aicabinet.trade.api.dto.MerchantFeeLedgerItemDto(
                        l.getLedgerId(), l.getFeeDate(), l.getFeeType(),
                        l.getAmountCents() == null ? 0L : l.getAmountCents(),
                        l.getStatus(), l.getSettledAt(), l.getRemark(),
                        l.getDeviceId(), deviceNameOf(l.getDeviceId())))
                .toList();
        return new com.aicabinet.common.dto.PageResult<>(items, 1, 200, total);
    }

    /**
     * 商户端月结调整记录（2026-12-09）：调整单改变结算金额却对商户不可见，
     * 金额对不上时无从核对。只暴露商户可理解字段，不含运营账号。
     */
    @Transactional(readOnly = true)
    public com.aicabinet.common.dto.PageResult<com.aicabinet.trade.api.dto.MerchantSettlementAdjustmentItemDto> listSettlementAdjustments(
            Long userId, String fromMonth, String toMonth) {
        permissionService.requirePermission(userId, MERCHANT_SETTLEMENTS_VIEW);
        merchantPortalGuard.requireAccess(userId);
        // M12：月份先验——无范围时非法月份也须 400，不得被空结果静默吞掉。
        java.time.LocalDate from = parseMonthOrNull(fromMonth);
        java.time.LocalDate to = parseMonthOrNull(toMonth);
        Set<String> merchantIds = merchantFeaturePackService.allowedMerchantIdsForPack(
                userId, MerchantFeaturePacks.BIZ);
        if (merchantIds == null || merchantIds.isEmpty()) {
            return new com.aicabinet.common.dto.PageResult<>(List.of(), 1, 200, 0);
        }
        // 2026-12-09 复审 #29：同费用明细——返回 total，前端才能区分「恰好 200 条」与「被截断」。
        long total = settlementBillAdjustmentRepository.selectCount(
                com.baomidou.mybatisplus.core.toolkit.Wrappers
                        .<com.aicabinet.trade.domain.MerchantSettlementBillAdjustment>lambdaQuery()
                        .in(com.aicabinet.trade.domain.MerchantSettlementBillAdjustment::getMerchantId,
                                merchantIds)
                        .ge(from != null,
                                com.aicabinet.trade.domain.MerchantSettlementBillAdjustment::getPeriodMonth,
                                from)
                        .le(to != null,
                                com.aicabinet.trade.domain.MerchantSettlementBillAdjustment::getPeriodMonth,
                                to));
        List<com.aicabinet.trade.api.dto.MerchantSettlementAdjustmentItemDto> items =
                settlementBillAdjustmentRepository.selectList(
                                com.baomidou.mybatisplus.core.toolkit.Wrappers
                                        .<com.aicabinet.trade.domain.MerchantSettlementBillAdjustment>lambdaQuery()
                                        .in(com.aicabinet.trade.domain.MerchantSettlementBillAdjustment::getMerchantId,
                                                merchantIds)
                                        .ge(from != null,
                                                com.aicabinet.trade.domain.MerchantSettlementBillAdjustment
                                                        ::getPeriodMonth, from)
                                        .le(to != null,
                                                com.aicabinet.trade.domain.MerchantSettlementBillAdjustment
                                                        ::getPeriodMonth, to)
                                        .orderByDesc(
                                                com.aicabinet.trade.domain.MerchantSettlementBillAdjustment
                                                        ::getCreatedAt)
                                        .last("limit 200"))
                        .stream()
                        .map(a -> new com.aicabinet.trade.api.dto.MerchantSettlementAdjustmentItemDto(
                                a.getAdjustmentNo(), a.getBillNo(), a.getPeriodMonth(), a.getSourceType(),
                                a.getMerchantDeltaCents(), a.getReason(), a.getStatus(),
                                a.getCreatedAt(), a.getReviewedAt(), a.getReviewRemark()))
                        .toList();
        return new com.aicabinet.common.dto.PageResult<>(items, 1, 200, total);
    }

    /**
     * 月份入参：接受 yyyy-MM 或 yyyy-MM-dd，空=不过滤。
     * M12：非空非法月份一律 400——此前静默回落 null=不过滤，商户以为在看某月、实际全量。
     */
    private static java.time.LocalDate parseMonthOrNull(String month) {
        if (month == null || month.isBlank()) {
            return null;
        }
        String v = month.trim();
        try {
            return v.length() <= 7 ? java.time.LocalDate.parse(v + "-01") : java.time.LocalDate.parse(v);
        } catch (java.time.format.DateTimeParseException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "月份格式应为 yyyy-MM");
        }
    }

    /** 组织上下文收窄：merchantId 非空时与绑定集取交集（越界商户得空集，不扩围）。 */
    static Set<String> intersectMerchantScope(Set<String> allowed, String merchantId) {
        if (allowed == null || allowed.isEmpty()) {
            return Set.of();
        }
        if (merchantId == null || merchantId.isBlank()) {
            return allowed;
        }
        String wanted = merchantId.trim();
        return allowed.contains(wanted) ? Set.of(wanted) : Set.of();
    }

    @Transactional(readOnly = true)
    public List<MerchantDailySettlementDto> listDailySettlements(Long userId, String fromDate, String toDate) {
        return listDailySettlements(userId, fromDate, toDate, null);
    }

    @Transactional(readOnly = true)
    public List<MerchantDailySettlementDto> listDailySettlements(Long userId, String fromDate, String toDate,
                                                                 String merchantId) {
        permissionService.requirePermission(userId, MERCHANT_SETTLEMENTS_VIEW);
        merchantPortalGuard.requireAccess(userId);
        // M11：日期先验——无范围时非法日期也须 400，不得被空结果静默吞掉。
        Instant from = parseDateStart(fromDate != null ? fromDate : LocalDate.now(ScheduleZones.ZONE).minusDays(30).toString());
        Instant to = parseDateEnd(toDate != null ? toDate : LocalDate.now(ScheduleZones.ZONE).toString());
        Set<String> merchantIds = intersectMerchantScope(
                merchantFeaturePackService.allowedMerchantIdsForPack(userId, MerchantFeaturePacks.BIZ),
                merchantId);
        if (merchantIds.isEmpty()) {
            return List.of();
        }
        return splitRepository.aggregateDailyByMerchants(merchantIds, from, to).stream()
                .map(this::toDailySettlement)
                .toList();
    }

    /**
     * 商户账单（图4 对照，叮当小柜商户版账单页，2026-10-15 用户拍板新页实现）。
     * 月×设备（deviceId 空=全部设备）聚合，销售报表口径：
     * 利润额 = 销售额 − 商品成本 − 流量费 − 商户承担券成本（C3）。
     * 🔴 销售额是剩余行口径：部分退款会把订单行改写为剩余行
     * （SettlementPartialRefundService），行金额已净掉退款，利润再减退款合计
     * 即双减（第四轮审查 C3）。全额退（REFUNDED）不进销售额/券成本聚合：部分退满额
     * 剩余行本为空，争议免单全额退不改写行（橙项A），纳入即虚计毛利。即时/余额退款字段仅展示当期退款发生额
     * （refund_flow 按退款日归桶），不进利润公式。券成本按 cost_bearer：
     * PLATFORM 承担不扣商户，其余扣商户（同月结让利口径）。
     * 与月度结算单（分账口径 CB-020）并存，口径不同不互相替代。
     *
     * @param month    yyyy-MM；空=当月
     * @param deviceId 设备筛选；空=该商户范围全部设备
     */
    @Transactional(readOnly = true)
    public MerchantMonthlyBillDto getMonthlyBill(Long userId, String month, String deviceId) {
        permissionService.requirePermission(userId, MERCHANT_SETTLEMENTS_VIEW);
        merchantPortalGuard.requireAccess(userId);
        // M12：月份格式先验——非法月份一律 400，不因无数据范围被 emptyBill 静默回落当月。
        YearMonth requestedMonth = parseBillMonth(month);
        Set<String> merchantIds = merchantFeaturePackService.allowedMerchantIdsForPack(
                userId, MerchantFeaturePacks.BIZ);
        if (merchantIds == null || merchantIds.isEmpty()) {
            // M10（外部82条）：无 BIZ 范围此前回全 0 账单，商户把「没开通/没绑定」误读成
            // 「本月没生意」。无范围 fail-closed 403，与其它结算入口的权限语义一致。
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "当前账号未绑定已开通经营功能的商户，无法查看月账单");
        }
        String normalizedDeviceId = (deviceId == null || deviceId.isBlank()) ? null : deviceId.trim();
        if (normalizedDeviceId != null) {
            merchantFeaturePackService.requireDevicePack(userId, normalizedDeviceId, MerchantFeaturePacks.BIZ);
        }
        Collection<String> deviceScope = merchantFeaturePackService.intersectDeviceFilterForPack(
                userId, normalizedDeviceId, MerchantFeaturePacks.BIZ);
        if (deviceScope != null && deviceScope.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "当前账号数据范围内没有可查看账单的货柜");
        }
        // 设备过滤口径：指定设备⇒单元素集合；未指定但功能包限定设备⇒集合过滤；否则 null=全部
        Collection<String> deviceFilter = normalizedDeviceId != null
                ? List.of(normalizedDeviceId)
                : (deviceScope != null ? deviceScope : null);

        YearMonth ym = requestedMonth;
        Instant start = ym.atDay(1).atStartOfDay(ScheduleZones.ZONE).toInstant();
        Instant end = ym.plusMonths(1).atDay(1).atStartOfDay(ScheduleZones.ZONE).toInstant();

        Map<String, Object[]> salesByDay = new LinkedHashMap<>();
        for (Object[] row : orderLineRepository.merchantBillSalesByDay(merchantIds, start, end, deviceFilter)) {
            salesByDay.put(String.valueOf(row[0]), row);
        }
        Map<String, Object[]> refundsByDay = new LinkedHashMap<>();
        for (Object[] row : orderLineRepository.merchantBillRefundsByDay(merchantIds, start, end, deviceFilter)) {
            refundsByDay.put(String.valueOf(row[0]), row);
        }
        // C3：商户承担券成本（平台承担不扣商户），与销售额同为剩余口径、按订单日归桶
        Map<String, Object[]> couponCostByDay = new LinkedHashMap<>();
        List<Object[]> couponRows = orderLineRepository.merchantBillCouponCostByDay(
                merchantIds, start, end, deviceFilter);
        if (couponRows != null) {
            for (Object[] row : couponRows) {
                couponCostByDay.put(String.valueOf(row[0]), row);
            }
        }

        // 流量费（MA-272）：全量视图读「真扣过钱」的日结台账，不再读月度出账表。
        // 日结批的实际动作是 walletService.debitIfAbsentAllowNegative(...) + 写 merchant_fee_ledger
        // （见 MerchantDailyIncomeNotifyScheduler#chargeDailyFee），而 device_data_fee_bill 那张
        // 月度出账表的开关默认关闭 ⇒ 原实现恒取到 0，商户看到的利润额里根本没减流量费。
        // 仍无日粒度下推：日行保持 0、只在月合计单列（与既有 DTO 口径一致，不改前端呈现）。
        long dataFeeCents;
        // B4（V486）：流量费源头逐台计收 ⇒ merchant_fee_ledger.DATA 恢复 device 维度。
        // basis 信号：单设备视图有该柜机逐台行 ⇒ DEVICE（真实金额）；
        // 无逐台行但商户有聚合行（历史月/未改造日）⇒ MERCHANT（前端显示「商户级」）；
        // 都没有 ⇒ NONE。MA-299 由此收口（不再读开关默认关闭的 device_data_fee_bill 死表）。
        String dataFeeBasis;
        if (normalizedDeviceId == null) {
            dataFeeCents = feeLedgerRepository.sumAmountByMerchantsAndTypeAndMonth(
                    merchantIds, MerchantFeeLedger.FEE_TYPE_DATA, ym.atDay(1), ym.atEndOfMonth());
            dataFeeBasis = dataFeeCents > 0 ? "MERCHANT" : "NONE";
        } else {
            java.util.List<MerchantFeeLedger> deviceRows = feeLedgerRepository.selectList(
                    com.baomidou.mybatisplus.core.toolkit.Wrappers.<MerchantFeeLedger>lambdaQuery()
                            .in(MerchantFeeLedger::getMerchantId, merchantIds)
                            .eq(MerchantFeeLedger::getFeeType, MerchantFeeLedger.FEE_TYPE_DATA)
                            .eq(MerchantFeeLedger::getDeviceId, normalizedDeviceId)
                            .ge(MerchantFeeLedger::getFeeDate, ym.atDay(1))
                            .le(MerchantFeeLedger::getFeeDate, ym.atEndOfMonth()));
            dataFeeCents = deviceRows.stream().mapToLong(r -> r.getAmountCents() == null ? 0L : r.getAmountCents()).sum();
            if (!deviceRows.isEmpty()) {
                dataFeeBasis = "DEVICE";
            } else {
                // MA-398：兜底只数商户级聚合行；不加 isNull 时同商户其它柜机的逐台行也会命中，
                // 把本该 NONE 的 basis 误判成 MERCHANT（前端显示「商户级」）。
                Long merchantAgg = feeLedgerRepository.selectCount(
                        com.baomidou.mybatisplus.core.toolkit.Wrappers.<MerchantFeeLedger>lambdaQuery()
                                .in(MerchantFeeLedger::getMerchantId, merchantIds)
                                .eq(MerchantFeeLedger::getFeeType, MerchantFeeLedger.FEE_TYPE_DATA)
                                .isNull(MerchantFeeLedger::getDeviceId)
                                .ge(MerchantFeeLedger::getFeeDate, ym.atDay(1))
                                .le(MerchantFeeLedger::getFeeDate, ym.atEndOfMonth()));
                dataFeeBasis = merchantAgg != null && merchantAgg > 0 ? "MERCHANT" : "NONE";
            }
        }

        List<MerchantBillDayDto> days = new ArrayList<>();
        int orderCount = 0;
        long salesCents = 0;
        int salesQty = 0;
        long instantRefundCents = 0;
        long balanceRefundCents = 0;
        long cogsCents = 0;
        long merchantCouponCostCents = 0;
        LocalDate d = ym.atDay(1);
        while (!d.isAfter(ym.atEndOfMonth())) {
            String key = d.toString();
            Object[] s = salesByDay.get(key);
            Object[] r = refundsByDay.get(key);
            int dayOrders = s == null ? 0 : asInt(row(s, 4));
            long daySales = s == null ? 0L : asLong(row(s, 2));
            int dayQty = s == null ? 0 : asInt(row(s, 1));
            long dayCogs = s == null ? 0L : asLong(row(s, 3));
            long dayInstant = r == null ? 0L : asLong(row(r, 1));
            long dayBalance = r == null ? 0L : asLong(row(r, 2));
            Object[] cc = couponCostByDay.get(key);
            long dayCouponCost = cc == null ? 0L : Math.max(0L, asLong(row(cc, 1)));
            if (dayOrders > 0 || dayInstant > 0 || dayBalance > 0) {
                // 老系统账单按日展示（日粒度无流量费出账，计 0；月合计单列）
                // C3：日利润同样不减退款（剩余行销售额已净），只减成本与商户券成本
                days.add(new MerchantBillDayDto(key, dayOrders, daySales, dayQty,
                        dayInstant, dayBalance, daySales - dayCogs - dayCouponCost));
            }
            orderCount += dayOrders;
            salesCents += daySales;
            salesQty += dayQty;
            cogsCents += dayCogs;
            merchantCouponCostCents += dayCouponCost;
            instantRefundCents += dayInstant;
            balanceRefundCents += dayBalance;
            d = d.plusDays(1);
        }

        // 批次2 纯 ID 回填：月账单直接带柜名，前端不再靠下拉映射猜名称
        String monthlyDeviceName = deviceNameOf(normalizedDeviceId);
        long refundedTotal = instantRefundCents + balanceRefundCents;
        // C3：利润只减一次退款——剩余行销售额已净掉退款，故公式不再减 refundedTotal
        // （该字段仅展示当期退款发生额）；商户承担券成本计入，平台承担不扣商户。
        long profitCents = monthlyBillProfitCents(salesCents, cogsCents, dataFeeCents,
                merchantCouponCostCents);
        return new MerchantMonthlyBillDto(ym.toString(), normalizedDeviceId, monthlyDeviceName,
                orderCount, salesCents, salesQty, instantRefundCents, balanceRefundCents,
                refundedTotal, cogsCents, dataFeeCents, dataFeeBasis,
                merchantCouponCostCents, profitCents, days);
    }

    private String deviceNameOf(String deviceId) {
        if (deviceId == null || deviceId.isBlank() || displayEnrichmentService == null) {
            return null;
        }
        var display = displayEnrichmentService.devices(List.of(deviceId)).get(deviceId);
        return display == null ? deviceId : display.deviceName();
    }

    /** C3 月账单利润纯函数：剩余行销售额 − 成本 − 流量费 − 商户承担券成本（退款不重复减）。 */
    static long monthlyBillProfitCents(long salesCents, long cogsCents, long dataFeeCents,
                                       long merchantCouponCostCents) {
        // 单源委托勾稽桥（第六轮路C），公式不变
        return com.aicabinet.trade.service.support.ProfitBridge
                .monthlyProfitCents(salesCents, cogsCents, dataFeeCents, merchantCouponCostCents);
    }

    private static Object row(Object[] arr, int idx) {
        return idx < arr.length ? arr[idx] : null;
    }

    private static int asInt(Object v) {
        return v instanceof Number n ? n.intValue() : 0;
    }

    private static long asLong(Object v) {
        return v instanceof Number n ? n.longValue() : 0L;
    }

    private static YearMonth parseBillMonth(String month) {
        if (month == null || month.isBlank()) {
            return YearMonth.now(ScheduleZones.ZONE);
        }
        try {
            return YearMonth.parse(month.trim());
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "月份格式应为 yyyy-MM");
        }
    }

    @Transactional(readOnly = true)
    public List<MerchantSettlementBatchDto> listSettlementBatches(Long userId, String fromDate, String toDate) {
        permissionService.requirePermission(userId, MERCHANT_SETTLEMENTS_VIEW);
        merchantPortalGuard.requireAccess(userId);
        // M11：日期先验——无范围时非法日期也须 400，不得被空结果静默吞掉。
        Instant from = parseDateStart(fromDate != null ? fromDate : LocalDate.now(ScheduleZones.ZONE).minusDays(90).toString());
        Instant to = parseDateEnd(toDate != null ? toDate : LocalDate.now(ScheduleZones.ZONE).toString());
        Set<String> merchantIds = merchantFeaturePackService.allowedMerchantIdsForPack(
                userId, MerchantFeaturePacks.BIZ);
        if (merchantIds == null || merchantIds.isEmpty()) {
            return List.of();
        }
        Map<String, String> merchantNames = merchantRepository.findAll().stream()
                .filter(m -> merchantIds.contains(m.getMerchantId()))
                .collect(Collectors.toMap(Merchant::getMerchantId, Merchant::getMerchantName, (a, b) -> a, java.util.HashMap::new));
        return splitRepository.aggregateBatchByMerchants(merchantIds, from, to).stream()
                .map(row -> toBatchSettlement(row, merchantNames))
                .toList();
    }

    /**
     * CB-020 ②：商户月度结算单（merchant_settlement_bill 物理表）。
     * from/to 为 yyyy-MM（默认最近 12 个月；区间自动校正，上限 24 个月）。
     * 与 /settlements/batches 的差别：批次视图逐单伪批次（batchNo 逐行发号），
     * 本接口返回真正的「商户×账期月」对账单快照。
     */
    @Transactional(readOnly = true)
    public List<MerchantSettlementBillDto> listMonthlySettlementBills(Long userId, String fromMonth, String toMonth) {
        permissionService.requirePermission(userId, MERCHANT_SETTLEMENTS_VIEW);
        merchantPortalGuard.requireAccess(userId);
        // M12：月份先验——无范围时非法月份也须 400，不得被空结果静默吞掉。
        ZoneId zone = ZoneId.of("Asia/Shanghai");
        YearMonth from = parseYearMonthOrDefault(fromMonth, YearMonth.now(zone).minusMonths(11));
        YearMonth to = parseYearMonthOrDefault(toMonth, YearMonth.now(zone));
        Set<String> merchantIds = merchantFeaturePackService.allowedMerchantIdsForPack(
                userId, MerchantFeaturePacks.BIZ);
        if (merchantIds == null || merchantIds.isEmpty()) {
            return List.of();
        }
        if (to.isBefore(from)) {
            YearMonth tmp = from;
            from = to;
            to = tmp;
        }
        if (from.plusMonths(24).isBefore(to)) {
            from = to.minusMonths(23);
        }
        List<MerchantSettlementBill> bills = settlementBillRepository.listByMerchantsAndPeriodBetween(
                merchantIds, from.atDay(1), to.plusMonths(1).atDay(1));
        Map<String, String> merchantNames = merchantRepository.findAll().stream()
                .filter(m -> merchantIds.contains(m.getMerchantId()))
                .collect(Collectors.toMap(Merchant::getMerchantId, Merchant::getMerchantName, (a, b) -> a, java.util.HashMap::new));
        return bills.stream()
                .map(b -> toMonthlyBill(b, merchantNames))
                .toList();
    }

    private static YearMonth parseYearMonthOrDefault(String raw, YearMonth fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return YearMonth.parse(raw.trim());
        } catch (Exception e) {
            // M12：非空非法月份不得静默回落默认区间（商户看到的账期与所选不一致）。
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "月份格式应为 yyyy-MM");
        }
    }

    private MerchantSettlementBillDto toMonthlyBill(MerchantSettlementBill b, Map<String, String> merchantNames) {
        long grossDelta = 0;
        long platformDelta = 0;
        long merchantDelta = 0;
        if ("CONFIRMED".equalsIgnoreCase(b.getStatus())) {
            for (var adjustment : settlementBillAdjustmentRepository.listApproved(b.getMerchantId(), b.getPeriodMonth())) {
                grossDelta = Math.addExact(grossDelta, adjustment.getGrossDeltaCents());
                platformDelta = Math.addExact(platformDelta, adjustment.getPlatformDeltaCents());
                merchantDelta = Math.addExact(merchantDelta, adjustment.getMerchantDeltaCents());
            }
        }
        return new MerchantSettlementBillDto(
                b.getBillNo(), b.getMerchantId(), merchantNames.get(b.getMerchantId()),
                b.getPeriodMonth(), b.getStatus(), b.getOrderCount(),
                b.getGrossCents(), b.getPlatformCents(), b.getMerchantCents(),
                b.getSettledCents(), b.getPendingCents(), b.getFailedCount(),
                b.getComputedAt(), b.getConfirmedAt(), grossDelta, platformDelta, merchantDelta,
                Math.addExact(b.getGrossCents(), grossDelta), Math.addExact(b.getPlatformCents(), platformDelta),
                Math.addExact(b.getMerchantCents(), merchantDelta));
    }

    @Transactional(readOnly = true)
    public List<RevenueSplitDto> getSettlementBatchDetail(Long userId, String batchNo) {
        permissionService.requirePermission(userId, MERCHANT_SETTLEMENTS_VIEW);
        merchantPortalGuard.requireAccess(userId);
        if (batchNo == null || batchNo.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "批次号不能为空");
        }
        Set<String> merchantIds = merchantFeaturePackService.allowedMerchantIdsForPack(
                userId, MerchantFeaturePacks.BIZ);
        Map<String, String> merchantNames = merchantRepository.findAll().stream()
                .filter(m -> merchantIds.contains(m.getMerchantId()))
                .collect(Collectors.toMap(Merchant::getMerchantId, Merchant::getMerchantName, (a, b) -> a, java.util.HashMap::new));
        return toSplitDtos(splitRepository.findByMerchantIdInAndSettlementBatchNoOrderByCreatedAtDesc(
                        merchantIds, batchNo.trim()), merchantNames);
    }

    @Transactional(readOnly = true)
    public byte[] exportSettlementsCsv(Long userId, String fromDate, String toDate) {
        return exportSettlementsCsv(userId, fromDate, toDate, null);
    }

    @Transactional(readOnly = true)
    public byte[] exportSettlementsCsv(Long userId, String fromDate, String toDate, String merchantId) {
        permissionService.requirePermission(userId, "merchant:settlements:export");
        merchantPortalGuard.requireAccess(userId);
        List<MerchantDailySettlementDto> days = self.listDailySettlements(userId, fromDate, toDate, merchantId);
        StringBuilder sb = new StringBuilder();
        sb.append("日期,订单数,交易总额(元),交易总额(分),平台抽成(元),平台抽成(分),商户应得(元),商户应得(分),已结算(元),已结算(分),待结算(元),待结算(分),失败笔数\n");
        long orders = 0, gross = 0, platform = 0, merchant = 0, settled = 0, pending = 0, failed = 0;
        for (MerchantDailySettlementDto d : days) {
            orders += d.orderCount();
            gross += d.grossCents();
            platform += d.platformCents();
            merchant += d.merchantCents();
            settled += d.settledCents();
            pending += d.pendingCents();
            failed += d.failedCount();
            sb.append(d.date()).append(',').append(d.orderCount());
            appendYuanCents(sb, d.grossCents());
            appendYuanCents(sb, d.platformCents());
            appendYuanCents(sb, d.merchantCents());
            appendYuanCents(sb, d.settledCents());
            appendYuanCents(sb, d.pendingCents());
            sb.append(',').append(d.failedCount()).append('\n');
        }
        sb.append("合计,").append(orders);
        appendYuanCents(sb, gross);
        appendYuanCents(sb, platform);
        appendYuanCents(sb, merchant);
        appendYuanCents(sb, settled);
        appendYuanCents(sb, pending);
        sb.append(',').append(failed).append('\n');
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    @Transactional(readOnly = true)
    public PageResult<RevenueSplitDto> listSplits(Long userId, int page, int size,
                                                  String status, String fromDate, String toDate) {
        permissionService.requirePermission(userId, "merchant:splits:list");
        merchantPortalGuard.requireAccess(userId);
        Set<String> allowed = merchantFeaturePackService.allowedMerchantIdsForPack(
                userId, MerchantFeaturePacks.BIZ);
        if (allowed.isEmpty()) {
            return new PageResult<>(List.of(), page, size, 0);
        }
        Pageable pageable = PageRequest.of(page, Math.min(size, 100));
        Instant from = resolveSplitRangeStart(fromDate);
        Instant to = resolveSplitRangeEnd(toDate);
        String normalizedStatus = status != null && !status.isBlank() ? status.trim().toUpperCase() : null;

        Page<OrderRevenueSplit> result = splitRepository.searchByMerchants(
                allowed, normalizedStatus != null ? normalizedStatus : "", from, to, pageable);

        Map<String, String> merchantNames = merchantRepository.findAll().stream()
                .filter(m -> allowed.contains(m.getMerchantId()))
                .collect(Collectors.toMap(Merchant::getMerchantId, Merchant::getMerchantName, (a, b) -> a, java.util.HashMap::new));
        return new PageResult<>(
                toSplitDtos(result.getContent(), merchantNames),
                result.getNumber(), result.getSize(), result.getTotalElements()
        );
    }

    @Transactional(readOnly = true)
    public byte[] exportSplitsCsv(Long userId, String status, String fromDate, String toDate) {
        return exportSplitsCsv(userId, status, fromDate, toDate, null);
    }

    @Transactional(readOnly = true)
    public byte[] exportSplitsCsv(Long userId, String status, String fromDate, String toDate,
                                  String merchantId) {
        permissionService.requirePermission(userId, "merchant:reports:export");
        merchantPortalGuard.requireAccess(userId);
        Set<String> allowed = intersectMerchantScope(
                merchantFeaturePackService.allowedMerchantIdsForPack(userId, MerchantFeaturePacks.BIZ),
                merchantId);
        Pageable pageable = PageRequest.of(0, EXPORT_LIMIT);
        String normalized = status != null && !status.isBlank() ? status.trim().toUpperCase() : "";
        Page<OrderRevenueSplit> page = splitRepository.searchByMerchants(
                allowed, normalized,
                resolveSplitRangeStart(fromDate), resolveSplitRangeEnd(toDate), pageable);
        Map<String, String> merchantNames = merchantRepository.findAll().stream()
                .filter(m -> allowed.contains(m.getMerchantId()))
                .collect(Collectors.toMap(Merchant::getMerchantId, Merchant::getMerchantName, (a, b) -> a, java.util.HashMap::new));
        // 柜名补充编号：按订单冗余 deviceName 批量回填（查不到回落编号，不裸奔无名）
        Map<String, String> deviceNameByOrder = new java.util.HashMap<>();
        try {
            var orders = orderRepository.selectBatchIds(page.getContent().stream()
                    .map(OrderRevenueSplit::getOrderId).filter(Objects::nonNull).distinct().toList());
            if (orders != null) {
                for (CabinetOrder o : orders) {
                    if (o.getDeviceName() != null && !o.getDeviceName().isBlank()) {
                        deviceNameByOrder.put(o.getOrderId(), o.getDeviceName());
                    }
                }
            }
        } catch (RuntimeException ignored) {
            // 柜名是展示补充，查询失败不拖垮导出本身
        }
        StringBuilder sb = new StringBuilder(
                "分账号,订单号,商户名称,商户编号,货柜名称,货柜编号,交易总额(元),交易总额(分),平台抽成(元),平台抽成(分),商户应得(元),商户应得(分),分账状态,创建时间\n");
        long gross = 0, platform = 0, merchant = 0;
        for (OrderRevenueSplit s : page.getContent()) {
            gross += s.getGrossCents();
            platform += s.getPlatformCents();
            merchant += s.getMerchantCents();
            sb.append(csv(s.getSplitId())).append(',')
                    .append(csv(s.getOrderId())).append(',')
                    .append(csvText(merchantNames.get(s.getMerchantId()))).append(',')
                    .append(csv(s.getMerchantId())).append(',')
                    .append(csvText(deviceNameByOrder.getOrDefault(s.getOrderId(), s.getDeviceId()))).append(',')
                    .append(csv(s.getDeviceId()));
            appendYuanCents(sb, s.getGrossCents());
            appendYuanCents(sb, s.getPlatformCents());
            appendYuanCents(sb, s.getMerchantCents());
            sb.append(',').append(csv(com.aicabinet.trade.service.support.ReconciliationCsv
                            .splitStatusLabel(s.getStatus())))
                    .append(',').append(csv(com.aicabinet.trade.service.support.ReconciliationCsv
                            .timestamp(s.getCreatedAt()))).append('\n');
        }
        sb.append("合计,,,,,");
        appendYuanCents(sb, gross);
        appendYuanCents(sb, platform);
        appendYuanCents(sb, merchant);
        sb.append(",,\n");
        sb.append(com.aicabinet.trade.service.support.ReconciliationCsv.truncationNote(
                page.getTotalElements(), page.getContent().size(), EXPORT_LIMIT));
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    /**
     * 有订单快照 merchantId 时按快照归属校验（防柜机转租后新商户读历史单）；
     * 无快照的旧数据回退到当前柜机功能包校验。
     */
    private void assertOrderBelongsToMerchant(Long userId, CabinetOrder order) {
        String snapshotMerchantId = order.getMerchantId();
        if (snapshotMerchantId != null && !snapshotMerchantId.isBlank()) {
            merchantFeaturePackService.requireMerchantPack(
                    userId, snapshotMerchantId, MerchantFeaturePacks.BIZ);
            // M-3 修正：有快照时归属以快照为准，只再验货柜收窄范围（DEVICE_IDS/ROUTE）。
            // 此前叠加 requireDevicePack 按柜机当前归属判定，柜机解绑/转租后原商户
            // 读自己历史单详情/录像被 403；新商户则已被快照归属挡住。
            merchantFeaturePackService.requireDeviceCabinetScopeOnly(userId, order.getDeviceId());
            return;
        }
        // 无快照旧数据：回退当前柜机功能包 + 货柜范围（M3 原口径）。
        merchantFeaturePackService.requireDevicePack(
                userId, order.getDeviceId(), MerchantFeaturePacks.BIZ);
    }

    private static java.util.Set<String> intersectSafe(Collection<String> a, java.util.Set<String> b) {
        java.util.Set<String> out = new java.util.HashSet<>(a);
        out.retainAll(b);
        return out;
    }

    private Page<CabinetOrder> queryOrders(Long userId, String deviceId, String status,
                                           String fromDate, String toDate, String keyword,
                                           boolean excludeZeroAmount, Pageable pageable) {
        return queryOrders(userId, deviceId, status, fromDate, toDate, keyword, excludeZeroAmount,
                null, pageable);
    }

    private Page<CabinetOrder> queryOrders(Long userId, String deviceId, String status,
                                           String fromDate, String toDate, String keyword,
                                           boolean excludeZeroAmount,
                                           java.util.Collection<String> restrictDeviceIds,
                                           Pageable pageable) {
        String normalizedDeviceId = (deviceId == null || deviceId.isBlank()) ? null : deviceId.trim();
        if (normalizedDeviceId != null) {
            merchantFeaturePackService.requireDevicePack(userId, normalizedDeviceId, MerchantFeaturePacks.BIZ);
        }
        Collection<String> deviceScope = merchantFeaturePackService.intersectDeviceFilterForPack(
                userId, normalizedDeviceId, MerchantFeaturePacks.BIZ);
        // CB-050 收尾：切换组织上下文——按所选商户的设备集合收窄（与 FIELD/BIZ 包范围取交集）
        if (restrictDeviceIds != null) {
            java.util.Set<String> restrict = new java.util.HashSet<>(restrictDeviceIds);
            deviceScope = deviceScope == null ? restrict : intersectSafe(deviceScope, restrict);
            if (deviceScope.isEmpty()) {
                return Page.empty(pageable);
            }
        }
        if (deviceScope != null && deviceScope.isEmpty()) {
            return Page.empty(pageable);
        }
        Instant from = (fromDate == null || fromDate.isBlank())
                ? null : parseDateStart(fromDate.trim());
        Instant to = (toDate == null || toDate.isBlank())
                ? null : parseDateEnd(toDate.trim());
        String normalizedStatus = (status == null || status.isBlank()) ? null : status.trim().toUpperCase();
        return orderRepository.findByFiltersOrderByCreatedAtDesc(
                new CabinetOrderMapper.OrderFilterCriteria(
                        normalizedDeviceId, deviceScope, normalizedStatus, null, from, to,
                        null, null, null, null, null, keyword, excludeZeroAmount),
                pageable);
    }

    /**
     * M17：分账列表柜名批量回填——此前逐行 findById 订单（N+1，一页 100 条=100 次查询）。
     * 一次 selectBatchIds 取全部订单柜名，口径与逐行版一致（查不到/柜名空回落 null）。
     */
    private List<RevenueSplitDto> toSplitDtos(List<OrderRevenueSplit> splits,
                                              Map<String, String> merchantNames) {
        List<String> orderIds = splits.stream()
                .map(OrderRevenueSplit::getOrderId)
                .filter(id -> id != null && !id.isBlank())
                .distinct()
                .toList();
        Map<String, String> deviceNameByOrder = new java.util.HashMap<>();
        if (!orderIds.isEmpty()) {
            for (CabinetOrder o : orderRepository.selectBatchIds(orderIds)) {
                if (o.getDeviceName() != null && !o.getDeviceName().isBlank()) {
                    deviceNameByOrder.put(o.getOrderId(), o.getDeviceName());
                }
            }
        }
        return splits.stream()
                .map(s -> toSplitDto(s, merchantNames.get(s.getMerchantId()),
                        deviceNameByOrder.get(s.getOrderId())))
                .toList();
    }

    private RevenueSplitDto toSplitDto(OrderRevenueSplit s, String merchantName, String deviceName) {
        return new RevenueSplitDto(
                s.getSplitId(), s.getOrderId(), s.getMerchantId(), merchantName,
                s.getDeviceId(), s.getGrossCents(), s.getPlatformCents(),
                s.getMerchantCents(), s.getStatus(), s.getWechatOutOrderNo(),
                s.getWechatTransactionId(), s.getFailureReason(), s.getCreatedAt(),
                s.getSettlementBatchNo(), s.getSettleAfter(), s.getSettledAt(),
                deviceName
        );
    }

    private MerchantDailySettlementDto toDailySettlement(Object[] row) {
        return new MerchantDailySettlementDto(
                String.valueOf(at(row, 0)),
                toLong(at(row, 1)), toLong(at(row, 2)), toLong(at(row, 3)), toLong(at(row, 4)),
                toLong(at(row, 5)), toLong(at(row, 6)), toLong(at(row, 7)),
                toLong(at(row, 8)), toLong(at(row, 9))
        );
    }

    private MerchantSettlementBatchDto toBatchSettlement(Object[] row, Map<String, String> merchantNames) {
        String batchNo = at(row, 0) != null ? String.valueOf(at(row, 0)) : null;
        String merchantId = at(row, 1) != null ? String.valueOf(at(row, 1)) : null;
        LocalDate settleAfter = toLocalDate(at(row, 2));
        Instant settledAt = toInstant(at(row, 3));
        long orderCount = toLong(at(row, 4));
        long gross = toLong(at(row, 5));
        long platform = toLong(at(row, 6));
        long merchant = toLong(at(row, 7));
        long settled = toLong(at(row, 8));
        long pending = toLong(at(row, 9));
        long failed = toLong(at(row, 10));
        long voided = toLong(at(row, 11));
        long voidedCents = toLong(at(row, 12));
        long failedCents = toLong(at(row, 13));
        // CB-098 展示口径（2026-12-08 真机退款验收）：全冲正批次不得显示 SETTLED——
        // 订单退款后分账行 VOIDE，批次若仍标 SETTLED 会误导商户以为退款没生效。
        String status = settlementBatchStatus(failed, pending, voided, orderCount, "PENDING");
        return new MerchantSettlementBatchDto(
                batchNo, merchantId, merchantNames.get(merchantId), settleAfter, settledAt,
                orderCount, gross, platform, merchant, settled, pending, failed, status,
                voidedCents, failedCents
        );
    }

    private static Object at(Object[] row, int index) {
        return row != null && index >= 0 && index < row.length ? row[index] : null;
    }

    private ProfitSharingStatusDto buildProfitSharingStatus() {
        boolean enabled = profitSharingProperties.enabled();
        boolean apiReady = profitSharingService.isApiReady();
        boolean mock = profitSharingService.isMockMode();
        String note;
        if (!enabled) {
            note = "平台分账未启用：余额支付默认「仅记账」(LEDGER_ONLY)，商户份额入钱包，不调用微信分账";
        } else if (mock) {
            note = "分账 Mock 已启用：提交分账会模拟成功，非真实微信分账";
        } else if (!weChatPayProperties.isConfigured()) {
            note = "微信支付未配置：多数订单仍为「仅记账」；配置收款方与交易号后方可提交微信分账";
        } else if (!apiReady) {
            note = "分账 API 未就绪：当前以记账模式为主，请联系平台运营";
        } else {
            note = "分账 API 已就绪：余额支付仍常为「仅记账」；有微信交易号时可手动/自动提交真分账";
        }
        return new ProfitSharingStatusDto(
                enabled, apiReady, profitSharingProperties.retryEnabled(),
                profitSharingProperties.retryBatchSize(),
                wechatConfigLabel(mock, weChatPayProperties.isConfigured()),
                note
        );
    }

    private static long toLong(Object value) {
        if (value == null) {
            return 0L;
        }
        if (value instanceof Number n) {
            return n.longValue();
        }
        return Long.parseLong(String.valueOf(value));
    }

    private static LocalDate toLocalDate(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LocalDate d) {
            return d;
        }
        if (value instanceof java.sql.Date d) {
            return d.toLocalDate();
        }
        if (value instanceof java.sql.Timestamp t) {
            return t.toLocalDateTime().toLocalDate();
        }
        if (value instanceof java.time.LocalDateTime ldt) {
            return ldt.toLocalDate();
        }
        if (value instanceof java.time.OffsetDateTime odt) {
            return odt.toLocalDate();
        }
        if (value instanceof Instant i) {
            return LocalDate.ofInstant(i, ScheduleZones.ZONE);
        }
        String raw = String.valueOf(value).trim();
        if (raw.length() >= 10 && raw.charAt(4) == '-' && raw.charAt(7) == '-') {
            return LocalDate.parse(raw.substring(0, 10));
        }
        return null;
    }

    private static Instant toInstant(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Instant i) {
            return i;
        }
        if (value instanceof java.sql.Timestamp t) {
            return t.toInstant();
        }
        if (value instanceof java.time.OffsetDateTime odt) {
            return odt.toInstant();
        }
        if (value instanceof java.time.LocalDateTime ldt) {
            return ldt.atZone(ScheduleZones.ZONE).toInstant();
        }
        if (value instanceof Number n) {
            long epoch = n.longValue();
            // tolerate seconds vs millis
            return Instant.ofEpochMilli(epoch < 100_000_000_000L ? epoch * 1000L : epoch);
        }
        String raw = String.valueOf(value).trim();
        if (raw.isEmpty() || raw.matches("^\\d{1,2}$")) {
            return null;
        }
        try {
            return Instant.parse(raw);
        } catch (Exception ignored) {
            return null;
        }
    }

    /** 金额双列：,元(2位小数),分（整数分勾稽列）。 */
    private static void appendYuanCents(StringBuilder sb, long cents) {
        sb.append(',').append(com.aicabinet.trade.service.support.ReconciliationCsv.yuan(cents))
                .append(',').append(cents);
    }

    private static String csv(String value) {
        // S3/审计 P1-7：统一走 CsvCells——补 \t\r 前缀覆盖
        return com.aicabinet.trade.support.CsvCells.escape(value);
    }

    /** 自由文本列（商户/柜机名）：嵌入 PII 脱敏后再转义。 */
    private static String csvText(String value) {
        return com.aicabinet.trade.support.CsvCells.escapeFreeText(value);
    }

    /** M11：非法日期是客户端参数错误，统一 400，不得让 DateTimeParseException 冒成 500。 */
    private static LocalDate parseDateParam(String date) {
        try {
            return LocalDate.parse(date.trim());
        } catch (java.time.format.DateTimeParseException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "日期格式应为 yyyy-MM-dd");
        }
    }

    private static Instant parseDateStart(String date) {
        if (date == null || date.isBlank()) {
            return null;
        }
        return parseDateParam(date).atStartOfDay(ScheduleZones.ZONE).toInstant();
    }

    private static Instant parseDateEnd(String date) {
        if (date == null || date.isBlank()) {
            return null;
        }
        return parseDateParam(date).plusDays(1).atStartOfDay(ScheduleZones.ZONE).toInstant();
    }

    private static Instant resolveSplitRangeStart(String fromDate) {
        Instant from = parseDateStart(fromDate);
        if (from != null) {
            return from;
        }
        return LocalDate.now(ScheduleZones.ZONE).minusYears(10)
                .atStartOfDay(ScheduleZones.ZONE).toInstant();
    }

    private static Instant resolveSplitRangeEnd(String toDate) {
        Instant to = parseDateEnd(toDate);
        if (to != null) {
            return to;
        }
        return LocalDate.now(ScheduleZones.ZONE).plusDays(1)
                .atStartOfDay(ScheduleZones.ZONE).toInstant();
    }

    private static String wechatConfigLabel(boolean mock, boolean configured) {
        if (mock) {
            return "MOCK";
        }
        return configured ? "CONFIGURED" : "MISSING";
    }

    private static String settlementBatchStatus(long failed, long pending, long voided, long orderCount,
                                                String pendingStatus) {
        if (failed > 0) {
            return "PARTIAL_FAILED";
        }
        if (pending > 0) {
            return pendingStatus;
        }
        // CB-098：冲正计数非 0 时展示冲正语义（全部行冲正=VOIDED，混合=PARTIAL_VOIDED）。
        if (voided > 0) {
            return voided >= orderCount ? "VOIDED" : "PARTIAL_VOIDED";
        }
        return "SETTLED";
    }
}
