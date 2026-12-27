package com.aicabinet.trade.support;

import com.aicabinet.common.dto.AdminSessionDto;
import com.aicabinet.common.dto.DisputeTicketDto;
import com.aicabinet.common.dto.InvoiceRequestDto;
import com.aicabinet.common.dto.OrderReadModel;
import com.aicabinet.common.dto.OpsExceptionDto;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.common.dto.PullOffTaskDto;
import com.aicabinet.common.dto.RechargeOrderDto;
import com.aicabinet.common.dto.ReplenishmentSuggestDto;
import com.aicabinet.common.dto.SkuDelistReviewDto;
import com.aicabinet.common.dto.UserFeedbackDto;
import com.aicabinet.common.dto.WarehouseBinStockDto;
import com.aicabinet.common.dto.WarehouseExpiryAlertDto;
import com.aicabinet.common.dto.WarehouseInTransitDto;
import com.aicabinet.common.dto.WarehouseInventoryDto;
import com.aicabinet.common.dto.WarehouseMovementDto;
import com.aicabinet.common.dto.WarehouseOutboundDto;
import com.aicabinet.common.dto.WarehouseOutboundLineDto;
import com.aicabinet.common.dto.WarehouseTransferDto;
import com.aicabinet.common.util.PhoneMask;
import com.aicabinet.trade.api.dto.DisplayEnrichedDtos;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.Merchant;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.domain.Warehouse;
import com.aicabinet.trade.domain.WarehouseBin;
import com.aicabinet.trade.domain.WarehouseOutbound;
import com.aicabinet.trade.domain.WarehouseOutboundLine;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.mapper.WarehouseBinMapper;
import com.aicabinet.trade.mapper.WarehouseMapper;
import com.aicabinet.trade.mapper.WarehouseOutboundLineMapper;
import com.aicabinet.trade.mapper.WarehouseOutboundMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import org.springframework.stereotype.Component;

/**
 * 统一展示回填层（任务A）：Sku/Device/User/Warehouse/Bin/Merchant 批量 IN 回填。
 *
 * <p>防 N+1 契约：每个实体类型对一页数据至多发 ceil(去重FK数/500) 条 IN 查询
 * （分页 size≤100 时恒为 1 条/类型），与行数无关；空集合不发 SQL。
 * 禁止在循环里逐行 selectById —— 新读面一律先收集 FK、批量查、再装配。
 *
 * <p>名称契约：FK 非空 ⇒ 展示名非空。主数据缺失或名称为空时回落可读占位
 * （用户{id}/skuId/deviceId/warehouseId/货位{id}），运营不会看到空白误判无主。
 * 手机号恒经 {@link PhoneMask} 脱敏；金额汇总恒服务端按 sku 价格×数量算（分）。
 *
 * <p>mapper 可为 null（单测手工构造控制器时的兜底实例）：此时只回占位名，不查库。
 */
@Component
public class DisplayEnrichmentService {

    static final int IN_CHUNK = 500;

    private final UserInfoMapper userMapper;
    private final SkuCatalogMapper skuMapper;
    private final DeviceInfoMapper deviceMapper;
    private final WarehouseMapper warehouseMapper;
    private final WarehouseBinMapper binMapper;
    private final MerchantMapper merchantMapper;
    private final ShoppingSessionMapper sessionMapper;
    private final WarehouseOutboundMapper outboundMapper;
    private final WarehouseOutboundLineMapper outboundLineMapper;

    public DisplayEnrichmentService(UserInfoMapper userMapper,
                                    SkuCatalogMapper skuMapper,
                                    DeviceInfoMapper deviceMapper,
                                    WarehouseMapper warehouseMapper,
                                    WarehouseBinMapper binMapper,
                                    MerchantMapper merchantMapper,
                                    ShoppingSessionMapper sessionMapper,
                                    WarehouseOutboundMapper outboundMapper,
                                    WarehouseOutboundLineMapper outboundLineMapper) {
        this.userMapper = userMapper;
        this.skuMapper = skuMapper;
        this.deviceMapper = deviceMapper;
        this.warehouseMapper = warehouseMapper;
        this.binMapper = binMapper;
        this.merchantMapper = merchantMapper;
        this.sessionMapper = sessionMapper;
        this.outboundMapper = outboundMapper;
        this.outboundLineMapper = outboundLineMapper;
    }

    /** 无 DB 兜底（占位名仍满足名称非空契约）。 */
    public static DisplayEnrichmentService fallback() {
        return new DisplayEnrichmentService(null, null, null, null, null, null, null, null, null);
    }

    public record UserDisplay(Long userId, String userName, String userPhone) {}

    /** priceCents 可空：SKU 主数据缺失时为 null（L-02，未知价不得回落 0 冒充真 0 元）。 */
    public record SkuDisplay(String skuId, String skuName, String skuImageUrl, String unit,
                             String spec, String brand, String barcode, Integer priceCents) {}

    public record DeviceDisplay(String deviceId, String deviceName, String merchantId,
                                String homeWarehouseId) {}

    public record WarehouseDisplay(String warehouseId, String warehouseName) {}

    public record BinDisplay(Long binId, String warehouseId, String binCode, String binName) {}

    // ---------- 批量 IN 基础查询 ----------

    public Map<Long, UserDisplay> users(Collection<Long> userIds) {
        Map<Long, UserDisplay> out = new LinkedHashMap<>();
        List<Long> ids = distinctLongs(userIds);
        if (ids.isEmpty()) {
            return out;
        }
        Map<Long, UserInfo> rows = batchById(ids,
                chunk -> userMapper == null ? List.of() : userMapper.selectBatchIds(chunk),
                UserInfo::getUserId);
        for (Long id : ids) {
            UserInfo u = rows.get(id);
            String name = u == null ? null : firstNonBlank(u.getName(), u.getNickname());
            String phone = u == null || u.getPhoneNumber() == null || u.getPhoneNumber().isBlank()
                    ? null : PhoneMask.mask(u.getPhoneNumber());
            out.put(id, new UserDisplay(id, name != null ? name : "用户" + id, phone));
        }
        return out;
    }

    public Map<String, SkuDisplay> skus(Collection<String> skuIds) {
        Map<String, SkuDisplay> out = new LinkedHashMap<>();
        List<String> ids = distinctStrings(skuIds);
        if (ids.isEmpty()) {
            return out;
        }
        Map<String, SkuCatalog> rows = batchById(ids,
                chunk -> skuMapper == null ? List.of() : skuMapper.selectBatchIds(chunk),
                SkuCatalog::getSkuId);
        for (String id : ids) {
            SkuCatalog s = rows.get(id);
            if (s == null) {
                out.put(id, new SkuDisplay(id, id, null, null, null, null, null, null));
            } else {
                String name = SkuDisplayNames.of(s);
                out.put(id, new SkuDisplay(id, name != null ? name : id, s.getImageUrl(),
                        firstNonBlank(s.getUnit(), "件"), s.getSpec(), s.getBrand(),
                        s.getBarcode(), s.getPriceCents()));
            }
        }
        return out;
    }

    public Map<String, DeviceDisplay> devices(Collection<String> deviceIds) {
        Map<String, DeviceDisplay> out = new LinkedHashMap<>();
        List<String> ids = distinctStrings(deviceIds);
        if (ids.isEmpty()) {
            return out;
        }
        Map<String, DeviceInfo> rows = batchById(ids,
                chunk -> deviceMapper == null ? List.of() : deviceMapper.selectBatchIds(chunk),
                DeviceInfo::getDeviceId);
        for (String id : ids) {
            DeviceInfo d = rows.get(id);
            String name = d == null ? null : firstNonBlank(d.getDeviceName());
            out.put(id, new DeviceDisplay(id, name != null ? name : id,
                    d == null ? null : d.getMerchantId(),
                    d == null ? null : d.getHomeWarehouseId()));
        }
        return out;
    }

    public Map<String, WarehouseDisplay> warehouses(Collection<String> warehouseIds) {
        Map<String, WarehouseDisplay> out = new LinkedHashMap<>();
        List<String> ids = distinctStrings(warehouseIds);
        if (ids.isEmpty()) {
            return out;
        }
        Map<String, Warehouse> rows = batchById(ids,
                chunk -> warehouseMapper == null ? List.of() : warehouseMapper.selectBatchIds(chunk),
                Warehouse::getWarehouseId);
        for (String id : ids) {
            Warehouse w = rows.get(id);
            String name = w == null ? null : firstNonBlank(w.getWarehouseName());
            out.put(id, new WarehouseDisplay(id, name != null ? name : id));
        }
        return out;
    }

    public Map<Long, BinDisplay> bins(Collection<Long> binIds) {
        Map<Long, BinDisplay> out = new LinkedHashMap<>();
        List<Long> ids = distinctLongs(binIds);
        if (ids.isEmpty()) {
            return out;
        }
        Map<Long, WarehouseBin> rows = batchById(ids,
                chunk -> binMapper == null ? List.of() : binMapper.selectBatchIds(chunk),
                WarehouseBin::getBinId);
        for (Long id : ids) {
            WarehouseBin b = rows.get(id);
            String code = b == null ? null : firstNonBlank(b.getBinCode());
            String name = b == null ? null : firstNonBlank(b.getBinName(), b.getBinCode());
            out.put(id, new BinDisplay(id, b == null ? null : b.getWarehouseId(),
                    code != null ? code : "货位" + id,
                    name != null ? name : "货位" + id));
        }
        return out;
    }

    public Map<String, String> merchantNames(Collection<String> merchantIds) {
        Map<String, String> out = new LinkedHashMap<>();
        List<String> ids = distinctStrings(merchantIds);
        if (ids.isEmpty()) {
            return out;
        }
        Map<String, Merchant> rows = batchById(ids,
                chunk -> merchantMapper == null ? List.of() : merchantMapper.selectBatchIds(chunk),
                Merchant::getMerchantId);
        for (String id : ids) {
            Merchant m = rows.get(id);
            String name = m == null ? null : firstNonBlank(m.getMerchantName());
            out.put(id, name != null ? name : id);
        }
        return out;
    }

    /** sessionId -> userId（争议工单无 userId 时经会话批量回填，一条 IN）。 */
    public Map<String, Long> sessionUserIds(Collection<String> sessionIds) {
        Map<String, Long> out = new LinkedHashMap<>();
        List<String> ids = distinctStrings(sessionIds);
        if (ids.isEmpty() || sessionMapper == null) {
            return out;
        }
        Map<String, ShoppingSession> rows = batchById(ids,
                sessionMapper::selectBatchIds, ShoppingSession::getSessionId);
        rows.forEach((id, s) -> {
            if (s.getUserId() != null) {
                out.put(id, s.getUserId());
            }
        });
        return out;
    }

    // ---------- 用户系读面 ----------

    public PageResult<DisplayEnrichedDtos.OrderEnriched> enrichOrders(PageResult<OrderReadModel> page) {
        if (page == null) {
            return null;
        }
        List<OrderReadModel> items = safe(page.items());
        Map<Long, UserDisplay> users = users(items.stream().map(OrderReadModel::userId).toList());
        Map<String, DeviceDisplay> devices = devices(items.stream().map(OrderReadModel::deviceId).toList());
        Map<String, String> merchants = merchantNames(items.stream().map(OrderReadModel::merchantId).toList());
        return mapPage(page, items.stream().map(o -> toOrder(o, users, devices, merchants)).toList());
    }

    public DisplayEnrichedDtos.OrderEnriched enrichOrder(OrderReadModel order) {
        if (order == null) {
            return null;
        }
        return enrichOrders(new PageResult<>(List.of(order), 0, 1, 1)).items().get(0);
    }

    private DisplayEnrichedDtos.OrderEnriched toOrder(OrderReadModel o,
            Map<Long, UserDisplay> users, Map<String, DeviceDisplay> devices,
            Map<String, String> merchants) {
        UserDisplay u = o.userId() == null ? null : users.get(o.userId());
        String deviceName = firstNonBlank(o.deviceName(),
                o.deviceId() == null ? null : devices.getOrDefault(o.deviceId(),
                        new DeviceDisplay(o.deviceId(), o.deviceId(), null, null)).deviceName());
        String merchantName = firstNonBlank(o.merchantName(),
                o.merchantId() == null ? null : merchants.get(o.merchantId()));
        return new DisplayEnrichedDtos.OrderEnriched(o,
                u == null ? null : u.userName(), u == null ? null : u.userPhone(),
                deviceName, merchantName);
    }

    public PageResult<DisplayEnrichedDtos.SessionEnriched> enrichSessions(PageResult<AdminSessionDto> page) {
        if (page == null) {
            return null;
        }
        List<AdminSessionDto> items = safe(page.items());
        Map<Long, UserDisplay> users = users(items.stream().map(AdminSessionDto::userId).toList());
        Map<String, DeviceDisplay> devices = devices(items.stream().map(AdminSessionDto::deviceId).toList());
        return mapPage(page, items.stream().map(s -> {
            UserDisplay u = s.userId() == null ? null : users.get(s.userId());
            String deviceName = firstNonBlank(s.deviceName(),
                    s.deviceId() == null ? null : devices.get(s.deviceId()) == null
                            ? s.deviceId() : devices.get(s.deviceId()).deviceName());
            return new DisplayEnrichedDtos.SessionEnriched(s,
                    u == null ? null : u.userName(), u == null ? null : u.userPhone(), deviceName);
        }).toList());
    }

    public DisplayEnrichedDtos.SessionEnriched enrichSession(AdminSessionDto session) {
        if (session == null) {
            return null;
        }
        return enrichSessions(new PageResult<>(List.of(session), 0, 1, 1)).items().get(0);
    }

    public PageResult<DisplayEnrichedDtos.UserEnriched<RechargeOrderDto>> enrichRecharges(
            PageResult<RechargeOrderDto> page) {
        if (page == null) {
            return null;
        }
        List<RechargeOrderDto> items = safe(page.items());
        Map<Long, UserDisplay> users = users(items.stream().map(RechargeOrderDto::userId).toList());
        return mapPage(page, items.stream().map(r -> userEnriched(r, r.userId(), users)).toList());
    }

    public DisplayEnrichedDtos.UserEnriched<RechargeOrderDto> enrichRecharge(RechargeOrderDto dto) {
        if (dto == null) {
            return null;
        }
        return enrichRecharges(new PageResult<>(List.of(dto), 0, 1, 1)).items().get(0);
    }

    public PageResult<DisplayEnrichedDtos.UserEnriched<InvoiceRequestDto>> enrichInvoices(
            PageResult<InvoiceRequestDto> page) {
        if (page == null) {
            return null;
        }
        List<InvoiceRequestDto> items = safe(page.items());
        Map<Long, UserDisplay> users = users(items.stream().map(InvoiceRequestDto::userId).toList());
        return mapPage(page, items.stream().map(r -> userEnriched(r, r.userId(), users)).toList());
    }

    public DisplayEnrichedDtos.UserEnriched<InvoiceRequestDto> enrichInvoice(InvoiceRequestDto dto) {
        if (dto == null) {
            return null;
        }
        return enrichInvoices(new PageResult<>(List.of(dto), 0, 1, 1)).items().get(0);
    }

    public PageResult<DisplayEnrichedDtos.FeedbackEnriched> enrichFeedbacks(PageResult<UserFeedbackDto> page) {
        if (page == null) {
            return null;
        }
        List<UserFeedbackDto> items = safe(page.items());
        List<Long> userIds = new ArrayList<>();
        items.forEach(f -> {
            userIds.add(f.userId());
            userIds.add(f.handlerId());
        });
        Map<Long, UserDisplay> users = users(userIds);
        Map<String, DeviceDisplay> devices = devices(items.stream().map(UserFeedbackDto::deviceId).toList());
        return mapPage(page, items.stream().map(f -> new DisplayEnrichedDtos.FeedbackEnriched(f,
                userName(users, f.userId()), userPhone(users, f.userId()),
                userName(users, f.handlerId()),
                f.deviceId() == null ? null : deviceName(devices, f.deviceId()))).toList());
    }

    public DisplayEnrichedDtos.FeedbackEnriched enrichFeedback(UserFeedbackDto dto) {
        if (dto == null) {
            return null;
        }
        return enrichFeedbacks(new PageResult<>(List.of(dto), 0, 1, 1)).items().get(0);
    }

    public PageResult<DisplayEnrichedDtos.ExceptionEnriched> enrichExceptions(PageResult<OpsExceptionDto> page) {
        if (page == null) {
            return null;
        }
        List<OpsExceptionDto> items = safe(page.items());
        List<Long> userIds = new ArrayList<>();
        items.forEach(e -> {
            userIds.add(e.userId());
            userIds.add(e.assigneeUserId());
        });
        Map<Long, UserDisplay> users = users(userIds);
        Map<String, DeviceDisplay> devices = devices(items.stream().map(OpsExceptionDto::deviceId).toList());
        return mapPage(page, items.stream().map(e -> new DisplayEnrichedDtos.ExceptionEnriched(e,
                userName(users, e.userId()), userPhone(users, e.userId()),
                userName(users, e.assigneeUserId()),
                e.deviceId() == null ? null : deviceName(devices, e.deviceId()))).toList());
    }

    public DisplayEnrichedDtos.ExceptionEnriched enrichException(OpsExceptionDto dto) {
        if (dto == null) {
            return null;
        }
        return enrichExceptions(new PageResult<>(List.of(dto), 0, 1, 1)).items().get(0);
    }

    public PageResult<DisplayEnrichedDtos.DisputeEnriched> enrichDisputes(PageResult<DisputeTicketDto> page) {
        if (page == null) {
            return null;
        }
        List<DisputeTicketDto> items = safe(page.items());
        Map<String, Long> userBySession = sessionUserIds(
                items.stream().map(DisputeTicketDto::sessionId).toList());
        Map<Long, UserDisplay> users = users(userBySession.values());
        Map<String, DeviceDisplay> devices = devices(items.stream().map(DisputeTicketDto::deviceId).toList());
        return mapPage(page, items.stream().map(d -> {
            Long userId = d.sessionId() == null ? null : userBySession.get(d.sessionId());
            String deviceName = firstNonBlank(d.deviceName(),
                    d.deviceId() == null ? null : deviceName(devices, d.deviceId()));
            return new DisplayEnrichedDtos.DisputeEnriched(d, userId,
                    userName(users, userId), userPhone(users, userId), deviceName);
        }).toList());
    }

    public DisplayEnrichedDtos.DisputeEnriched enrichDispute(DisputeTicketDto dto) {
        if (dto == null) {
            return null;
        }
        return enrichDisputes(new PageResult<>(List.of(dto), 0, 1, 1)).items().get(0);
    }

    // ---------- 仓库系读面 ----------

    public PageResult<DisplayEnrichedDtos.WarehouseInventoryEnriched> enrichWarehouseInventory(
            PageResult<WarehouseInventoryDto> page) {
        if (page == null) {
            return null;
        }
        List<WarehouseInventoryDto> items = safe(page.items());
        Map<String, WarehouseDisplay> whs = warehouses(items.stream().map(WarehouseInventoryDto::warehouseId).toList());
        Map<String, SkuDisplay> skus = skus(items.stream().map(WarehouseInventoryDto::skuId).toList());
        return mapPage(page, items.stream().map(i -> {
            SkuDisplay s = sku(skus, i.skuId());
            return new DisplayEnrichedDtos.WarehouseInventoryEnriched(
                    i.inventoryId(), i.warehouseId(), warehouseName(whs, i.warehouseId()),
                    i.skuId(), s.skuName(), s.skuImageUrl(), s.unit(), s.spec(), s.brand(), s.barcode(),
                    i.batchNo(), i.productionDate(), i.expiryDate(), i.quantity(),
                    amountCents(s, i.quantity()));
        }).toList());
    }

    public PageResult<DisplayEnrichedDtos.WarehouseExpiryEnriched> enrichWarehouseExpiry(
            PageResult<WarehouseExpiryAlertDto> page) {
        if (page == null) {
            return null;
        }
        List<WarehouseExpiryAlertDto> items = safe(page.items());
        Map<String, WarehouseDisplay> whs = warehouses(items.stream().map(WarehouseExpiryAlertDto::warehouseId).toList());
        Map<String, SkuDisplay> skus = skus(items.stream().map(WarehouseExpiryAlertDto::skuId).toList());
        return mapPage(page, items.stream().map(i -> {
            SkuDisplay s = sku(skus, i.skuId());
            return new DisplayEnrichedDtos.WarehouseExpiryEnriched(
                    i.inventoryId(), i.warehouseId(), warehouseName(whs, i.warehouseId()),
                    i.skuId(), s.skuName(), s.skuImageUrl(), s.unit(), s.spec(),
                    i.batchNo(), i.expiryDate(), i.quantity(), i.daysRemaining(),
                    i.expired(), i.urgency(), amountCents(s, i.quantity()));
        }).toList());
    }

    public PageResult<DisplayEnrichedDtos.WarehouseBinStockEnriched> enrichBinStock(
            PageResult<WarehouseBinStockDto> page) {
        if (page == null) {
            return null;
        }
        List<WarehouseBinStockDto> items = safe(page.items());
        Map<String, WarehouseDisplay> whs = warehouses(items.stream().map(WarehouseBinStockDto::warehouseId).toList());
        Map<String, SkuDisplay> skus = skus(items.stream().map(WarehouseBinStockDto::skuId).toList());
        Map<Long, BinDisplay> bins = bins(items.stream().map(WarehouseBinStockDto::binId).toList());
        return mapPage(page, items.stream().map(i -> {
            SkuDisplay s = sku(skus, i.skuId());
            BinDisplay b = i.binId() == null ? null : bins.get(i.binId());
            return new DisplayEnrichedDtos.WarehouseBinStockEnriched(
                    i.id(), i.binId(), i.warehouseId(), warehouseName(whs, i.warehouseId()),
                    firstNonBlank(i.binCode(), b == null ? null : b.binCode()),
                    b == null ? firstNonBlank(i.binCode()) : b.binName(),
                    i.skuId(), firstNonBlank(i.skuName(), s.skuName()), s.skuImageUrl(), s.unit(), s.spec(),
                    i.batchNo(), i.productionDate(), i.expiryDate(), i.quantity(),
                    amountCents(s, i.quantity()));
        }).toList());
    }

    public PageResult<DisplayEnrichedDtos.WarehouseMovementEnriched> enrichMovements(
            PageResult<WarehouseMovementDto> page) {
        if (page == null) {
            return null;
        }
        List<WarehouseMovementDto> items = safe(page.items());
        Map<String, WarehouseDisplay> whs = warehouses(items.stream().map(WarehouseMovementDto::warehouseId).toList());
        Map<String, SkuDisplay> skus = skus(items.stream().map(WarehouseMovementDto::skuId).toList());
        Map<Long, BinDisplay> bins = bins(items.stream().map(WarehouseMovementDto::binId).toList());
        Map<Long, UserDisplay> users = users(items.stream().map(WarehouseMovementDto::operatorId).toList());
        return mapPage(page, items.stream().map(m -> {
            SkuDisplay s = sku(skus, m.skuId());
            BinDisplay b = m.binId() == null ? null : bins.get(m.binId());
            return new DisplayEnrichedDtos.WarehouseMovementEnriched(
                    m.movementId(), m.warehouseId(), warehouseName(whs, m.warehouseId()),
                    m.skuId(), s.skuName(), s.skuImageUrl(), s.unit(), m.batchNo(),
                    m.binId(), b == null ? null : b.binCode(), b == null ? null : b.binName(),
                    m.movementType(), m.deltaQty(), m.refType(), m.refId(),
                    m.operatorId(), userName(users, m.operatorId()), m.createdAt());
        }).toList());
    }

    public PageResult<DisplayEnrichedDtos.WarehouseOutboundEnriched> enrichOutbounds(
            PageResult<WarehouseOutboundDto> page) {
        if (page == null) {
            return null;
        }
        List<WarehouseOutboundDto> items = safe(page.items());
        return mapPage(page, enrichOutboundList(items));
    }

    public DisplayEnrichedDtos.WarehouseOutboundEnriched enrichOutbound(WarehouseOutboundDto dto) {
        if (dto == null) {
            return null;
        }
        return enrichOutboundList(List.of(dto)).get(0);
    }

    /** 出库行带 binId 的装配（基础行 DTO 无 binId，WarehouseService 域行路径用）。 */
    public DisplayEnrichedDtos.WarehouseOutboundEnriched enrichOutboundWithDomainLines(
            WarehouseOutboundDto dto, List<WarehouseOutboundLine> domainLines) {
        if (dto == null) {
            return null;
        }
        Map<Long, Long> binByLine = new LinkedHashMap<>();
        if (domainLines != null) {
            domainLines.forEach(l -> {
                if (l.getLineId() != null && l.getBinId() != null) {
                    binByLine.put(l.getLineId(), l.getBinId());
                }
            });
        }
        return enrichOutboundList(List.of(dto), binByLine).get(0);
    }

    private List<DisplayEnrichedDtos.WarehouseOutboundEnriched> enrichOutboundList(
            List<WarehouseOutboundDto> items) {
        return enrichOutboundList(items, Map.of());
    }

    private List<DisplayEnrichedDtos.WarehouseOutboundEnriched> enrichOutboundList(
            List<WarehouseOutboundDto> items, Map<Long, Long> binByLine) {
        // 基础行 DTO 无 binId：按 outboundIds 一条 IN 查域行补库位（恒定 SQL，非逐行）。
        Map<Long, Long> effectiveBinByLine = new LinkedHashMap<>(binByLine);
        if (effectiveBinByLine.isEmpty() && outboundLineMapper != null) {
            List<Long> outboundIds = distinctLongs(
                    items.stream().map(WarehouseOutboundDto::outboundId).toList());
            for (List<Long> chunk : chunks(outboundIds)) {
                safe(outboundLineMapper.selectList(Wrappers.<WarehouseOutboundLine>lambdaQuery()
                                .in(WarehouseOutboundLine::getOutboundId, chunk)))
                        .forEach(l -> {
                            if (l.getLineId() != null && l.getBinId() != null) {
                                effectiveBinByLine.putIfAbsent(l.getLineId(), l.getBinId());
                            }
                        });
            }
        }
        List<WarehouseOutboundLineDto> allLines = items.stream()
                .flatMap(o -> safe(o.lines()).stream()).toList();
        Map<String, WarehouseDisplay> whs = warehouses(items.stream().map(WarehouseOutboundDto::warehouseId).toList());
        Map<Long, UserDisplay> users = users(items.stream().map(WarehouseOutboundDto::assigneeUserId).toList());
        Map<String, SkuDisplay> skus = skus(allLines.stream().map(WarehouseOutboundLineDto::skuId).toList());
        Map<String, DeviceDisplay> devices = devices(allLines.stream().map(WarehouseOutboundLineDto::deviceId).toList());
        Map<Long, BinDisplay> bins = bins(effectiveBinByLine.values());
        return items.stream().map(o -> {
            List<DisplayEnrichedDtos.WarehouseOutboundLineEnriched> lines = safe(o.lines()).stream()
                    .map(l -> {
                        SkuDisplay s = sku(skus, l.skuId());
                        Long binId = l.lineId() == null ? null : effectiveBinByLine.get(l.lineId());
                        BinDisplay b = binId == null ? null : bins.get(binId);
                        String deviceName = firstNonBlank(l.deviceName(),
                                l.deviceId() == null ? null : deviceName(devices, l.deviceId()));
                        return new DisplayEnrichedDtos.WarehouseOutboundLineEnriched(
                                l.lineId(), l.deviceId(), l.deviceName(), deviceName,
                                l.skuId(), s.skuName(), s.skuImageUrl(), s.unit(), s.spec(),
                                l.batchNo(), l.expiryDate(), l.quantity(), l.remainderQty(),
                                l.picked(), l.handoverStatus(), l.slotId(), binId,
                                b == null ? null : b.binCode(), b == null ? null : b.binName(),
                                amountCents(s, l.quantity()));
                    }).toList();
            int totalQty = lines.stream().mapToInt(
                    DisplayEnrichedDtos.WarehouseOutboundLineEnriched::quantity).sum();
            Long totalAmount = totalAmountCents(lines.stream()
                    .map(DisplayEnrichedDtos.WarehouseOutboundLineEnriched::lineAmountCents).toList());
            return new DisplayEnrichedDtos.WarehouseOutboundEnriched(
                    o.outboundId(), o.warehouseId(), warehouseName(whs, o.warehouseId()),
                    o.routeId(), o.status(), o.assigneeUserId(),
                    userName(users, o.assigneeUserId()), userPhone(users, o.assigneeUserId()),
                    o.notes(), o.createdAt(), o.shippedAt(), totalQty, totalAmount, lines);
        }).toList();
    }

    public PageResult<DisplayEnrichedDtos.WarehouseTransferEnriched> enrichTransfers(
            PageResult<WarehouseTransferDto> page) {
        if (page == null) {
            return null;
        }
        List<WarehouseTransferDto> items = safe(page.items());
        return mapPage(page, enrichTransferList(items));
    }

    public DisplayEnrichedDtos.WarehouseTransferEnriched enrichTransfer(WarehouseTransferDto dto) {
        if (dto == null) {
            return null;
        }
        return enrichTransferList(List.of(dto)).get(0);
    }

    private List<DisplayEnrichedDtos.WarehouseTransferEnriched> enrichTransferList(
            List<WarehouseTransferDto> items) {
        List<WarehouseTransferDto.WarehouseTransferLineDto> allLines = items.stream()
                .flatMap(t -> safe(t.lines()).stream()).toList();
        List<String> whIds = new ArrayList<>();
        items.forEach(t -> {
            whIds.add(t.fromWarehouseId());
            whIds.add(t.toWarehouseId());
        });
        Map<String, WarehouseDisplay> whs = warehouses(whIds);
        Map<Long, UserDisplay> users = users(items.stream().map(WarehouseTransferDto::operatorId).toList());
        Map<String, SkuDisplay> skus = skus(allLines.stream()
                .map(WarehouseTransferDto.WarehouseTransferLineDto::skuId).toList());
        List<Long> binIds = new ArrayList<>();
        allLines.forEach(l -> {
            binIds.add(l.fromBinId());
            binIds.add(l.toBinId());
        });
        Map<Long, BinDisplay> bins = bins(binIds);
        return items.stream().map(t -> {
            List<DisplayEnrichedDtos.WarehouseTransferLineEnriched> lines = safe(t.lines()).stream()
                    .map(l -> {
                        SkuDisplay s = sku(skus, l.skuId());
                        BinDisplay from = l.fromBinId() == null ? null : bins.get(l.fromBinId());
                        BinDisplay to = l.toBinId() == null ? null : bins.get(l.toBinId());
                        return new DisplayEnrichedDtos.WarehouseTransferLineEnriched(
                                l.lineId(), l.skuId(), s.skuName(), s.skuImageUrl(), s.unit(), s.spec(),
                                l.batchNo(), l.expiryDate(), l.quantity(),
                                l.fromBinId(), from == null ? null : from.binCode(),
                                from == null ? null : from.binName(),
                                l.toBinId(), to == null ? null : to.binCode(),
                                to == null ? null : to.binName(),
                                l.receivedQty(), l.lossQty(), l.lossReason(), l.lossNote(),
                                l.returnedQty(), l.inTransitQty(), amountCents(s, l.quantity()));
                    }).toList();
            int totalQty = lines.stream().mapToInt(
                    DisplayEnrichedDtos.WarehouseTransferLineEnriched::quantity).sum();
            Long totalAmount = totalAmountCents(lines.stream()
                    .map(DisplayEnrichedDtos.WarehouseTransferLineEnriched::lineAmountCents).toList());
            return new DisplayEnrichedDtos.WarehouseTransferEnriched(
                    t.transferId(), t.transferNo(), t.fromWarehouseId(),
                    warehouseName(whs, t.fromWarehouseId()), t.toWarehouseId(),
                    warehouseName(whs, t.toWarehouseId()), t.status(), t.notes(),
                    t.operatorId(), userName(users, t.operatorId()),
                    t.shippedAt(), t.receivedAt(), t.createdAt(), totalQty, totalAmount, lines);
        }).toList();
    }

    public PageResult<DisplayEnrichedDtos.WarehouseInTransitEnriched> enrichInTransit(
            PageResult<WarehouseInTransitDto> page) {
        if (page == null) {
            return null;
        }
        List<WarehouseInTransitDto> items = safe(page.items());
        Map<String, SkuDisplay> skus = skus(items.stream().map(WarehouseInTransitDto::skuId).toList());
        Map<String, DeviceDisplay> devices = devices(items.stream().map(WarehouseInTransitDto::deviceId).toList());
        // 仓库经出库单、到期/库位经出库行：各一条 IN，不逐行查。
        List<Long> outboundIds = distinctLongs(items.stream().map(WarehouseInTransitDto::outboundId).toList());
        Map<Long, WarehouseOutbound> outbounds = outboundIds.isEmpty() || outboundMapper == null
                ? Map.of() : batchById(outboundIds, outboundMapper::selectBatchIds,
                        WarehouseOutbound::getOutboundId);
        Map<String, WarehouseDisplay> whs = warehouses(
                outbounds.values().stream().map(WarehouseOutbound::getWarehouseId).toList());
        Map<String, WarehouseOutboundLine> lineByKey = new LinkedHashMap<>();
        if (!outboundIds.isEmpty() && outboundLineMapper != null) {
            for (List<Long> chunk : chunks(outboundIds)) {
                safe(outboundLineMapper.selectList(Wrappers.<WarehouseOutboundLine>lambdaQuery()
                                .in(WarehouseOutboundLine::getOutboundId, chunk)))
                        .forEach(l -> lineByKey.putIfAbsent(
                                l.getOutboundId() + "|" + l.getSkuId() + "|" + l.getBatchNo(), l));
            }
        }
        Map<Long, BinDisplay> bins = bins(lineByKey.values().stream()
                .map(WarehouseOutboundLine::getBinId).toList());
        return mapPage(page, items.stream().map(t -> {
            SkuDisplay s = sku(skus, t.skuId());
            WarehouseOutbound outbound = t.outboundId() == null ? null : outbounds.get(t.outboundId());
            String warehouseId = outbound == null ? null : outbound.getWarehouseId();
            WarehouseOutboundLine line = lineByKey.get(
                    t.outboundId() + "|" + t.skuId() + "|" + t.batchNo());
            BinDisplay b = line == null || line.getBinId() == null ? null : bins.get(line.getBinId());
            String deviceName = firstNonBlank(t.deviceName(),
                    t.deviceId() == null ? null : deviceName(devices, t.deviceId()));
            return new DisplayEnrichedDtos.WarehouseInTransitEnriched(
                    t.transitId(), t.outboundId(), warehouseId, warehouseName(whs, warehouseId),
                    t.deviceId(), t.deviceName(), deviceName,
                    t.skuId(), s.skuName(), s.skuImageUrl(), s.unit(), s.spec(), t.batchNo(),
                    line == null ? null : line.getExpiryDate(),
                    line == null ? null : line.getBinId(),
                    b == null ? null : b.binCode(), b == null ? null : b.binName(),
                    t.quantity(), t.status(), t.createdAt(), t.receivedAt(),
                    amountCents(s, t.quantity()));
        }).toList());
    }

    public PageResult<DisplayEnrichedDtos.PullOffEnriched> enrichPullOffs(PageResult<PullOffTaskDto> page) {
        if (page == null) {
            return null;
        }
        List<PullOffTaskDto> items = safe(page.items());
        Map<String, SkuDisplay> skus = skus(items.stream().map(PullOffTaskDto::skuId).toList());
        Map<String, DeviceDisplay> devices = devices(items.stream().map(PullOffTaskDto::deviceId).toList());
        return mapPage(page, items.stream().map(t -> {
            SkuDisplay s = sku(skus, t.skuId());
            return new DisplayEnrichedDtos.PullOffEnriched(t,
                    t.deviceId() == null ? null : deviceName(devices, t.deviceId()),
                    s.skuName(), s.skuImageUrl(), s.unit());
        }).toList());
    }

    public DisplayEnrichedDtos.PullOffEnriched enrichPullOff(PullOffTaskDto dto) {
        if (dto == null) {
            return null;
        }
        return enrichPullOffs(new PageResult<>(List.of(dto), 0, 1, 1)).items().get(0);
    }

    public List<DisplayEnrichedDtos.ReplenishmentSuggestEnriched> enrichSuggests(
            List<ReplenishmentSuggestDto> items) {
        List<ReplenishmentSuggestDto> safeItems = safe(items);
        Map<String, SkuDisplay> skus = skus(safeItems.stream().map(ReplenishmentSuggestDto::skuId).toList());
        Map<String, DeviceDisplay> devices = devices(safeItems.stream().map(ReplenishmentSuggestDto::deviceId).toList());
        Map<String, WarehouseDisplay> whs = warehouses(devices.values().stream()
                .map(DeviceDisplay::homeWarehouseId).toList());
        return safeItems.stream().map(t -> {
            SkuDisplay s = sku(skus, t.skuId());
            DeviceDisplay d = t.deviceId() == null ? null : devices.get(t.deviceId());
            String warehouseId = d == null ? null : d.homeWarehouseId();
            return new DisplayEnrichedDtos.ReplenishmentSuggestEnriched(t,
                    d == null ? t.deviceId() : d.deviceName(), warehouseId,
                    warehouseName(whs, warehouseId), s.skuName(), s.skuImageUrl(),
                    amountCents(s, t.suggestQty()));
        }).toList();
    }

    public List<DisplayEnrichedDtos.SkuDelistEnriched> enrichDelists(List<SkuDelistReviewDto> items) {
        List<SkuDelistReviewDto> safeItems = safe(items);
        Map<String, SkuDisplay> skus = skus(safeItems.stream().map(SkuDelistReviewDto::skuId).toList());
        Map<Long, UserDisplay> users = users(safeItems.stream().map(SkuDelistReviewDto::reviewedBy).toList());
        return safeItems.stream().map(t -> {
            SkuDisplay s = sku(skus, t.skuId());
            return new DisplayEnrichedDtos.SkuDelistEnriched(t, s.skuImageUrl(), s.unit(),
                    userName(users, t.reviewedBy()));
        }).toList();
    }

    // ---------- 内部工具 ----------

    private <T> DisplayEnrichedDtos.UserEnriched<T> userEnriched(T base, Long userId,
            Map<Long, UserDisplay> users) {
        return new DisplayEnrichedDtos.UserEnriched<>(base,
                userName(users, userId), userPhone(users, userId));
    }

    private static String userName(Map<Long, UserDisplay> users, Long userId) {
        if (userId == null) {
            return null;
        }
        UserDisplay u = users.get(userId);
        return u == null ? "用户" + userId : u.userName();
    }

    private static String userPhone(Map<Long, UserDisplay> users, Long userId) {
        if (userId == null) {
            return null;
        }
        UserDisplay u = users.get(userId);
        return u == null ? null : u.userPhone();
    }

    private static String deviceName(Map<String, DeviceDisplay> devices, String deviceId) {
        DeviceDisplay d = devices.get(deviceId);
        return d == null ? deviceId : d.deviceName();
    }

    private static String warehouseName(Map<String, WarehouseDisplay> whs, String warehouseId) {
        if (warehouseId == null || warehouseId.isBlank()) {
            return null;
        }
        WarehouseDisplay w = whs.get(warehouseId);
        return w == null ? warehouseId : w.warehouseName();
    }

    private static SkuDisplay sku(Map<String, SkuDisplay> skus, String skuId) {
        if (skuId == null || skuId.isBlank()) {
            return new SkuDisplay(skuId, skuId, null, null, null, null, null, null);
        }
        return skus.getOrDefault(skuId,
                new SkuDisplay(skuId, skuId, null, null, null, null, null, null));
    }

    /**
     * 金额汇总服务端算：sku 目录价（分）× 数量，Long 防 int 溢出。
     * L-02：目录价未知（SKU 缺失）返回 null，前端显「未统计」而非假 ¥0.00。
     */
    static Long amountCents(SkuDisplay sku, int quantity) {
        return sku.priceCents() == null ? null : (long) sku.priceCents() * quantity;
    }

    /** 单据总金额：任一行金额未知 ⇒ 总额未知（null），不给部分汇总的假总数。 */
    static Long totalAmountCents(List<Long> lineAmounts) {
        long total = 0L;
        for (Long amount : lineAmounts) {
            if (amount == null) {
                return null;
            }
            total += amount;
        }
        return total;
    }

    private static <T> List<T> safe(List<T> items) {
        return items == null ? List.of() : items.stream().filter(Objects::nonNull).toList();
    }

    private static <A, B> PageResult<B> mapPage(PageResult<A> page, List<B> items) {
        return new PageResult<>(items, page.page(), page.size(), page.total());
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v.trim();
            }
        }
        return null;
    }

    private static List<Long> distinctLongs(Collection<Long> ids) {
        if (ids == null) {
            return List.of();
        }
        return new ArrayList<>(new LinkedHashSet<>(
                ids.stream().filter(Objects::nonNull).toList()));
    }

    private static List<String> distinctStrings(Collection<String> ids) {
        if (ids == null) {
            return List.of();
        }
        return new ArrayList<>(new LinkedHashSet<>(
                ids.stream().filter(id -> id != null && !id.isBlank()).map(String::trim).toList()));
    }

    private static <ID> List<List<ID>> chunks(List<ID> ids) {
        List<List<ID>> out = new ArrayList<>();
        for (int i = 0; i < ids.size(); i += IN_CHUNK) {
            out.add(ids.subList(i, Math.min(ids.size(), i + IN_CHUNK)));
        }
        return out;
    }

    private static <ID, T> Map<ID, T> batchById(List<ID> ids,
            Function<Collection<ID>, List<T>> query, Function<T, ID> idOf) {
        Map<ID, T> out = new LinkedHashMap<>();
        for (List<ID> chunk : chunks(ids)) {
            List<T> rows = query.apply(chunk);
            if (rows == null) {
                continue;
            }
            for (T row : rows) {
                if (row != null && idOf.apply(row) != null) {
                    out.putIfAbsent(idOf.apply(row), row);
                }
            }
        }
        return out;
    }
}
