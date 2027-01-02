package com.aicabinet.trade.service;

import com.aicabinet.common.dto.OpsPrepOrderBatchResultDto;
import com.aicabinet.common.dto.OpsPrepOrderBatchUpdateRequest;
import com.aicabinet.common.dto.OpsPrepOrderDetailDto;
import com.aicabinet.common.dto.OpsPrepOrderDto;
import com.aicabinet.common.dto.OpsPrepOrderItemDto;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.Merchant;
import com.aicabinet.trade.domain.PrepOrder;
import com.aicabinet.trade.domain.PrepOrderItem;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.mapper.OpsPrepOrderRow;
import com.aicabinet.trade.mapper.PrepOrderItemMapper;
import com.aicabinet.trade.mapper.PrepOrderMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.aicabinet.trade.support.CsvCells;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 运营后台备货单管理（CB-104 后台页）：待确认/已生成列表、详情、批量修改商品、导出。
 *
 * <p>只读与写路径都走 {@link MerchantScopeService#pushdownDeviceIds} 数据范围闸（fail-closed）：
 * 全局账号不限；范围账号只能看到/改自己范围内柜机的备货单，越权单号 403。
 * 批量修改只允许 DRAFT（待确认）单据，逐单校验并逐单回结果，不连坐。</p>
 */
@Service
public class OpsPrepOrderAdminService {

    public static final String PERM_LIST = "ops:prep-order:list";
    public static final String PERM_EDIT = "ops:prep-order:edit";
    public static final String PERM_EXPORT = "ops:prep-order:export";

    static final int MAX_BATCH_ORDERS = 50;
    static final int MAX_BATCH_SKUS = 50;
    static final int MAX_CONFIRM_QTY = 1000;
    static final int MAX_PAGE_SIZE = 100;
    static final int EXPORT_MAX_ROWS = 5000;
    static final String ACTION_SET_CONFIRM_QTY = "SET_CONFIRM_QTY";
    static final String ACTION_REMOVE = "REMOVE";
    private static final Set<String> STATUSES = Set.of(
            PrepOrder.STATUS_DRAFT, PrepOrder.STATUS_LOCKED,
            PrepOrder.STATUS_COMPLETED, PrepOrder.STATUS_CANCELLED);
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final PermissionService permissionService;
    private final MerchantScopeService merchantScopeService;
    private final PrepOrderMapper prepOrderMapper;
    private final PrepOrderItemMapper prepOrderItemMapper;
    private final DeviceInfoMapper deviceInfoMapper;
    private final MerchantMapper merchantMapper;
    private final SkuCatalogMapper skuCatalogMapper;
    private final AdminAuditService auditService;

    public OpsPrepOrderAdminService(PermissionService permissionService,
                                    MerchantScopeService merchantScopeService,
                                    PrepOrderMapper prepOrderMapper,
                                    PrepOrderItemMapper prepOrderItemMapper,
                                    DeviceInfoMapper deviceInfoMapper,
                                    MerchantMapper merchantMapper,
                                    SkuCatalogMapper skuCatalogMapper,
                                    AdminAuditService auditService) {
        this.permissionService = permissionService;
        this.merchantScopeService = merchantScopeService;
        this.prepOrderMapper = prepOrderMapper;
        this.prepOrderItemMapper = prepOrderItemMapper;
        this.deviceInfoMapper = deviceInfoMapper;
        this.merchantMapper = merchantMapper;
        this.skuCatalogMapper = skuCatalogMapper;
        this.auditService = auditService;
    }

    @Transactional(readOnly = true)
    public PageResult<OpsPrepOrderDto> list(Long operatorId, String status, String keyword,
                                            int page, int size) {
        permissionService.requirePermission(operatorId, PERM_LIST);
        String st = normalizeStatus(status);
        int p = Math.max(page, 0);
        int s = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        Collection<String> scope = merchantScopeService.pushdownDeviceIds(operatorId, null);
        if (scope != null && scope.isEmpty()) {
            return new PageResult<>(List.of(), p, s, 0);
        }
        Page<OpsPrepOrderRow> result = prepOrderMapper.searchOpsPage(
                new Page<>(p + 1L, s), scope, st, keywordPattern(keyword));
        List<OpsPrepOrderDto> items = result.getRecords().stream().map(this::toDto).toList();
        return new PageResult<>(items, p, s, result.getTotal());
    }

    @Transactional(readOnly = true)
    public OpsPrepOrderDetailDto detail(Long operatorId, Long prepOrderId) {
        permissionService.requirePermission(operatorId, PERM_LIST);
        PrepOrder order = requireScopedOrder(operatorId, prepOrderId);
        return toDetail(order);
    }

    /**
     * 批量修改备货单商品（只改 DRAFT）：SET_CONFIRM_QTY 或 REMOVE。
     * 先整批校验范围（越权直接 403 整单拒绝），再逐单处理并逐单回结果。
     */
    @Transactional
    public OpsPrepOrderBatchResultDto batchUpdateItems(Long operatorId,
                                                       OpsPrepOrderBatchUpdateRequest request) {
        permissionService.requirePermission(operatorId, PERM_EDIT);
        if (request == null || request.prepOrderIds() == null || request.prepOrderIds().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择要修改的备货单");
        }
        List<Long> orderIds = request.prepOrderIds().stream()
                .filter(java.util.Objects::nonNull).distinct().toList();
        if (orderIds.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择要修改的备货单");
        }
        if (orderIds.size() > MAX_BATCH_ORDERS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "单次批量最多 " + MAX_BATCH_ORDERS + " 张备货单");
        }
        String action = request.action() == null ? "" : request.action().trim().toUpperCase();
        if (!ACTION_SET_CONFIRM_QTY.equals(action) && !ACTION_REMOVE.equals(action)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "action 仅支持 SET_CONFIRM_QTY / REMOVE");
        }
        List<String> skuIds = request.skuIds() == null ? List.of()
                : request.skuIds().stream().filter(s -> s != null && !s.isBlank())
                        .map(String::trim).distinct().toList();
        if (skuIds.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择要修改的商品");
        }
        if (skuIds.size() > MAX_BATCH_SKUS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "单次最多选择 " + MAX_BATCH_SKUS + " 种商品");
        }
        Integer confirmQty = request.confirmQty();
        if (ACTION_SET_CONFIRM_QTY.equals(action)) {
            if (confirmQty == null || confirmQty < 0 || confirmQty > MAX_CONFIRM_QTY) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "确认数量须在 0~" + MAX_CONFIRM_QTY + " 之间");
            }
        }
        Collection<String> scope = merchantScopeService.pushdownDeviceIds(operatorId, null);
        List<OpsPrepOrderBatchResultDto.ItemResult> results = new ArrayList<>();
        int updatedOrders = 0;
        int updatedItems = 0;
        for (Long orderId : orderIds) {
            PrepOrder order = prepOrderMapper.findByIdForUpdate(orderId).orElse(null);
            if (order == null) {
                results.add(new OpsPrepOrderBatchResultDto.ItemResult(orderId, false, "备货单不存在", 0));
                continue;
            }
            if (scope != null && !scope.contains(order.getDeviceId())) {
                // 范围闸 fail-closed：任何一张越权单整单拒绝，不给逐单探测留口
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "备货单不在你的数据范围内");
            }
            if (!PrepOrder.STATUS_DRAFT.equals(order.getStatus())) {
                results.add(new OpsPrepOrderBatchResultDto.ItemResult(orderId, false,
                        "仅待确认（DRAFT）备货单可修改，当前状态：" + order.getStatus(), 0));
                continue;
            }
            List<PrepOrderItem> items = prepOrderItemMapper.selectList(
                    Wrappers.<PrepOrderItem>lambdaQuery().eq(PrepOrderItem::getPrepOrderId, orderId));
            Map<String, PrepOrderItem> bySku = new HashMap<>();
            for (PrepOrderItem item : items) {
                bySku.put(item.getSkuId(), item);
            }
            if (ACTION_REMOVE.equals(action)) {
                List<PrepOrderItem> toRemove = new ArrayList<>();
                for (String skuId : skuIds) {
                    PrepOrderItem hit = bySku.get(skuId);
                    if (hit != null) {
                        toRemove.add(hit);
                    }
                }
                if (items.size() - toRemove.size() <= 0) {
                    results.add(new OpsPrepOrderBatchResultDto.ItemResult(orderId, false,
                            "至少保留一种商品；这张单不备了请让商户撤销备货单", 0));
                    continue;
                }
                for (PrepOrderItem item : toRemove) {
                    prepOrderItemMapper.deleteById(item.getItemId());
                }
                if (!toRemove.isEmpty()) {
                    updatedOrders++;
                    updatedItems += toRemove.size();
                }
                results.add(new OpsPrepOrderBatchResultDto.ItemResult(orderId, true,
                        toRemove.isEmpty() ? "所选商品不在该单中，未改动" : "已移除 " + toRemove.size() + " 项",
                        toRemove.size()));
            } else {
                int affected = 0;
                for (String skuId : skuIds) {
                    PrepOrderItem hit = bySku.get(skuId);
                    if (hit == null) {
                        continue;
                    }
                    if (hit.getConfirmQty() != confirmQty) {
                        hit.setConfirmQty(confirmQty);
                        prepOrderItemMapper.updateById(hit);
                    }
                    affected++;
                }
                if (affected > 0) {
                    updatedOrders++;
                    updatedItems += affected;
                }
                results.add(new OpsPrepOrderBatchResultDto.ItemResult(orderId, true,
                        affected == 0 ? "所选商品不在该单中，未改动" : "已更新 " + affected + " 项确认数量",
                        affected));
            }
        }
        auditService.appendLog(operatorId, "OPS_PREP_ORDER_BATCH_UPDATE", "PREP_ORDER",
                truncateJoin(orderIds), "action=" + action + ";skuIds=" + truncateJoin(skuIds)
                        + (confirmQty == null ? "" : ";confirmQty=" + confirmQty)
                        + ";updatedOrders=" + updatedOrders + ";updatedItems=" + updatedItems);
        return new OpsPrepOrderBatchResultDto(updatedOrders, updatedItems, results);
    }

    /** 导出与列表同筛选同排序同口径（状态/关键词/数据范围），超上限显式拒绝而非静默截断。 */
    @Transactional(readOnly = true)
    public byte[] exportCsv(Long operatorId, String status, String keyword) {
        permissionService.requirePermission(operatorId, PERM_LIST);
        permissionService.requirePermission(operatorId, PERM_EXPORT);
        String st = normalizeStatus(status);
        Collection<String> scope = merchantScopeService.pushdownDeviceIds(operatorId, null);
        StringBuilder sb = new StringBuilder("\uFEFF备货单号,柜机编号,柜机名称,商户编号,商户名称,状态,生成时间,锁定时间,撤销时间,完成时间,补货任务ID,出库单ID,商品种数,建议合计,确认合计,备注\n");
        if (scope != null && scope.isEmpty()) {
            auditService.appendLog(operatorId, "OPS_PREP_ORDER_EXPORT", "PREP_ORDER",
                    st == null ? "ALL" : st, "rows=0;status=" + (st == null ? "" : st)
                            + ";emptyScope=true");
            return sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
        }
        Page<OpsPrepOrderRow> result = prepOrderMapper.searchOpsPage(
                new Page<>(1, EXPORT_MAX_ROWS + 1L), scope, st, keywordPattern(keyword));
        if (result.getTotal() > EXPORT_MAX_ROWS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "匹配 " + result.getTotal() + " 行，超过导出上限 " + EXPORT_MAX_ROWS
                            + " 行，请加筛选条件后重试");
        }
        for (OpsPrepOrderRow r : result.getRecords()) {
            sb.append(r.getPrepOrderId()).append(',')
                    .append(CsvCells.escape(r.getDeviceId())).append(',')
                    .append(CsvCells.escapeFreeText(r.getDeviceName())).append(',')
                    .append(CsvCells.escape(r.getMerchantId())).append(',')
                    .append(CsvCells.escapeFreeText(r.getMerchantName())).append(',')
                    .append(CsvCells.escape(r.getStatus())).append(',')
                    .append(fmt(r.getGeneratedAt())).append(',')
                    .append(fmt(r.getLockedAt())).append(',')
                    .append(fmt(r.getCancelledAt())).append(',')
                    .append(fmt(r.getCompletedAt())).append(',')
                    .append(r.getTaskId() == null ? "" : r.getTaskId()).append(',')
                    .append(r.getOutboundId() == null ? "" : r.getOutboundId()).append(',')
                    .append(r.getItemCount() == null ? 0 : r.getItemCount()).append(',')
                    .append(r.getSuggestUnits() == null ? 0 : r.getSuggestUnits()).append(',')
                    .append(r.getConfirmUnits() == null ? 0 : r.getConfirmUnits()).append(',')
                    .append(CsvCells.escapeFreeText(r.getRemark())).append('\n');
        }
        auditService.appendLog(operatorId, "OPS_PREP_ORDER_EXPORT", "PREP_ORDER",
                st == null ? "ALL" : st,
                "rows=" + result.getRecords().size() + ";status=" + (st == null ? "" : st)
                        + ";hasKeyword=" + (keyword != null && !keyword.isBlank()));
        return sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    // ── 内部 ────────────────────────────────────────────────────────────────

    private PrepOrder requireScopedOrder(Long operatorId, Long prepOrderId) {
        PrepOrder order = prepOrderId == null ? null : prepOrderMapper.selectById(prepOrderId);
        if (order == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "备货单不存在");
        }
        Collection<String> scope = merchantScopeService.pushdownDeviceIds(operatorId, null);
        if (scope != null && !scope.contains(order.getDeviceId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "备货单不在你的数据范围内");
        }
        return order;
    }

    private OpsPrepOrderDetailDto toDetail(PrepOrder order) {
        DeviceInfo device = order.getDeviceId() == null ? null
                : deviceInfoMapper.selectById(order.getDeviceId());
        String merchantId = order.getMerchantId() != null ? order.getMerchantId()
                : (device == null ? null : device.getMerchantId());
        Merchant merchant = merchantId == null ? null : merchantMapper.selectById(merchantId);
        List<PrepOrderItem> items = prepOrderItemMapper.selectList(
                Wrappers.<PrepOrderItem>lambdaQuery()
                        .eq(PrepOrderItem::getPrepOrderId, order.getPrepOrderId())
                        .orderByAsc(PrepOrderItem::getItemId));
        Set<String> skuIds = new LinkedHashSet<>();
        for (PrepOrderItem item : items) {
            if (item.getSkuId() != null) {
                skuIds.add(item.getSkuId());
            }
        }
        Map<String, SkuCatalog> catalog = new HashMap<>();
        if (!skuIds.isEmpty()) {
            for (SkuCatalog sku : skuCatalogMapper.selectBatchIds(skuIds)) {
                catalog.put(sku.getSkuId(), sku);
            }
        }
        List<OpsPrepOrderItemDto> itemDtos = items.stream().map(item -> {
            SkuCatalog sku = catalog.get(item.getSkuId());
            return new OpsPrepOrderItemDto(
                    item.getItemId(), item.getSkuId(),
                    sku == null ? item.getSkuId() : sku.getSkuName(),
                    sku == null ? null : sku.getBarcode(),
                    sku == null ? null : sku.getImageUrl(),
                    item.getCurrentQty(), item.getLastRestockQty(), item.getCapacity(),
                    item.getSuggestQty(), item.getConfirmQty(), item.isChecked(),
                    Math.max(1, item.getPackQty()), item.getUnit());
        }).toList();
        int suggest = itemDtos.stream().mapToInt(OpsPrepOrderItemDto::suggestQty).sum();
        int confirm = itemDtos.stream().mapToInt(OpsPrepOrderItemDto::confirmQty).sum();
        return new OpsPrepOrderDetailDto(
                order.getPrepOrderId(),
                order.getDeviceId(),
                device == null ? order.getDeviceId()
                        : (device.getDeviceName() == null || device.getDeviceName().isBlank()
                                ? order.getDeviceId() : device.getDeviceName()),
                device == null ? null : device.getAddress(),
                merchantId,
                merchant == null ? null : merchant.getMerchantName(),
                order.getStatus(),
                order.getGeneratedAt(), order.getLockedAt(), order.getCancelledAt(), order.getCompletedAt(),
                order.getTaskId(), order.getOutboundId(),
                itemDtos.size(), suggest, confirm, order.getRemark(), itemDtos);
    }

    private OpsPrepOrderDto toDto(OpsPrepOrderRow r) {
        return new OpsPrepOrderDto(
                r.getPrepOrderId(), r.getDeviceId(), r.getDeviceName(),
                r.getMerchantId(), r.getMerchantName(), r.getStatus(),
                r.getGeneratedAt(), r.getLockedAt(), r.getCancelledAt(), r.getCompletedAt(),
                r.getTaskId(), r.getOutboundId(),
                r.getItemCount() == null ? 0 : r.getItemCount(),
                r.getSuggestUnits() == null ? 0 : r.getSuggestUnits(),
                r.getConfirmUnits() == null ? 0 : r.getConfirmUnits(),
                r.getRemark());
    }

    static String normalizeStatus(String status) {
        if (status == null || status.isBlank() || "ALL".equalsIgnoreCase(status.trim())) {
            return null;
        }
        String st = status.trim().toUpperCase();
        if (!STATUSES.contains(st)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "status 仅支持 DRAFT/LOCKED/COMPLETED/CANCELLED");
        }
        return st;
    }

    /** 关键词 → ILIKE 包含模式（转义 LIKE 元字符，%/_ 按字面匹配）。 */
    static String keywordPattern(String keyword) {
        if (keyword == null || keyword.isBlank()) {
            return null;
        }
        String kw = keyword.trim()
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
        return "%" + kw + "%";
    }

    private static String fmt(Instant value) {
        return value == null ? "" : TIME_FMT.format(value.atZone(ZONE));
    }

    private static String truncateJoin(Collection<?> values) {
        String joined = values.stream().map(String::valueOf)
                .collect(java.util.stream.Collectors.joining(","));
        return joined.length() > 500 ? joined.substring(0, 500) + "…" : joined;
    }
}
