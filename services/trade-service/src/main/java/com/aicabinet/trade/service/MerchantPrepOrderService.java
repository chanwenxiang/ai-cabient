package com.aicabinet.trade.service;

import com.aicabinet.common.dto.MerchantPrepOrderDetailDto;
import com.aicabinet.common.dto.MerchantPrepOrderDto;
import com.aicabinet.common.dto.MerchantPrepOrderListDto;
import com.aicabinet.common.dto.MerchantPrepOrderItemDto;
import com.aicabinet.common.dto.MerchantPrepOrderItemUpdate;
import com.aicabinet.common.dto.MerchantPrepOrderSaveRequest;
import com.aicabinet.common.dto.MerchantPrepSummaryDto;
import com.aicabinet.common.dto.MerchantPrepSummaryItemDto;
import com.aicabinet.common.dto.MerchantPrepPreviewGroupDto;
import com.aicabinet.common.dto.MerchantPrepPreviewItemDto;
import com.aicabinet.common.dto.MerchantSelfReplenishLine;
import com.aicabinet.common.dto.MerchantSelfReplenishRequest;
import com.aicabinet.common.dto.ReplenishmentTaskDto;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.DeviceSkuInventory;
import com.aicabinet.trade.domain.PrepOrder;
import com.aicabinet.trade.domain.PrepOrderItem;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.DeviceSkuInventoryMapper;
import com.aicabinet.trade.mapper.PrepOrderItemMapper;
import com.aicabinet.trade.mapper.PrepOrderMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.aicabinet.trade.support.MerchantPortalGuard;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 商户备货单（CB-104，V567）：生成 → 改量/加品/移除 → 保存 → 锁定（建补货任务与出库）→ 撤销。
 *
 * <p>与旧实现的分界：旧「确认生成」直接调 {@link MerchantReplenishmentService#selfInitiateTask}
 * 落任务，没有单据；现在生成只落 {@code DRAFT} 备货单，<b>锁定</b>才建任务与出库
 * （2026-12-14 用户拍板「锁定才建任务」）。
 */
@Service
public class MerchantPrepOrderService {

    private static final String PERM_REQUEST = "merchant:replenishment:request";
    private static final String PERM_VIEW = "merchant:replenishment:view";
    /** 锁定生成任务时的幂等键前缀：同一张备货单重复点锁定只回放同一任务 */
    private static final String LOCK_REQUEST_PREFIX = "PREPORDER-";
    private static final int MAX_CONFIRM_QTY = 1000;
    /** 列表/汇总单次窗口：超出即 truncated=true（2026-12-15 审查 P2-1，不再静默截断）。 */
    private static final int LIST_WINDOW = 200;

    private final PermissionService permissionService;
    private final MerchantPortalGuard merchantPortalGuard;
    private final MerchantScopeService merchantScopeService;
    private final MerchantFeaturePackService merchantFeaturePackService;
    private final PrepOrderMapper prepOrderMapper;
    private final PrepOrderItemMapper prepOrderItemMapper;
    private final DeviceInfoMapper deviceRepository;
    private final SkuCatalogMapper skuCatalogMapper;
    private final DeviceSkuInventoryMapper inventoryRepository;
    private final MerchantReplenishmentService merchantReplenishmentService;
    private final AdminAuditService auditService;

    public MerchantPrepOrderService(PermissionService permissionService,
                                    MerchantPortalGuard merchantPortalGuard,
                                    MerchantScopeService merchantScopeService,
                                    MerchantFeaturePackService merchantFeaturePackService,
                                    PrepOrderMapper prepOrderMapper,
                                    PrepOrderItemMapper prepOrderItemMapper,
                                    DeviceInfoMapper deviceRepository,
                                    SkuCatalogMapper skuCatalogMapper,
                                    DeviceSkuInventoryMapper inventoryRepository,
                                    MerchantReplenishmentService merchantReplenishmentService,
                                    AdminAuditService auditService) {
        this.permissionService = permissionService;
        this.merchantPortalGuard = merchantPortalGuard;
        this.merchantScopeService = merchantScopeService;
        this.merchantFeaturePackService = merchantFeaturePackService;
        this.prepOrderMapper = prepOrderMapper;
        this.prepOrderItemMapper = prepOrderItemMapper;
        this.deviceRepository = deviceRepository;
        this.skuCatalogMapper = skuCatalogMapper;
        this.inventoryRepository = inventoryRepository;
        this.merchantReplenishmentService = merchantReplenishmentService;
        this.auditService = auditService;
    }

    /**
     * 一键生成（按柜）：把预览结果落成 DRAFT 备货单。
     * 同柜已有 DRAFT 时直接返回原单（幂等），不覆盖商户已改过的确认值。
     */
    @Transactional
    public MerchantPrepOrderDetailDto generate(Long userId, String deviceId) {
        // CONCURRENCY: insertDraftIfAbsent 依赖 uk_prep_order_device_draft + ON CONFLICT DO NOTHING
        // 串行化同柜并发生成；冲突方回读已落草稿，避免重复明细。
        permissionService.requirePermission(userId, PERM_REQUEST);
        merchantPortalGuard.requireAccess(userId);
        String id = deviceId == null ? "" : deviceId.trim();
        if (id.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "设备 ID 不能为空");
        }
        requireDevice(userId, id);

        PrepOrder existing = findDraft(id);
        if (existing != null) {
            return toDetail(existing);
        }

        // 2026-12-15 技术债：只在写事务里算目标柜（原实现调全量 prepPreview(userId,true)
        // 遍历该商户所有 FIELD 柜机，每柜再查一次商品目录）。单柜结果与全量里筛出该柜完全一致。
        MerchantPrepPreviewGroupDto group =
                merchantReplenishmentService.prepPreviewForDevice(userId, id, true);
        List<MerchantPrepPreviewItemDto> rows = group == null || group.items() == null
                ? List.of()
                : group.items().stream()
                        .filter(it -> it.suggestQty() > 0)
                        .toList();
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "该柜当前没有需要备货的商品");
        }

        DeviceInfo device = deviceRepository.findById(id).orElse(null);
        PrepOrder order = new PrepOrder();
        order.setDeviceId(id);
        order.setMerchantId(device == null ? null : device.getMerchantId());
        order.setStatus(PrepOrder.STATUS_DRAFT);
        order.setGeneratedBy(userId);
        order.setGeneratedAt(Instant.now());
        // 🔴 2026-12-15 审查修复：冲突即静默跳过（ON CONFLICT DO NOTHING），不抛异常。
        // PostgreSQL 里唯一键冲突会把当前事务打成 aborted（25P02），同一事务内随后的查询必然失败，
        // 所以原实现「catch DuplicateKeyException 后回读已落的那张」在并发下永远走不通（商户看到服务端错误）。
        int inserted = prepOrderMapper.insertDraftIfAbsent(order);
        if (inserted == 0 || order.getPrepOrderId() == null) {
            // 并发「一键生成」撞 uk_prep_order_device_draft：另一请求已落单，回读它（事务仍可查询）
            PrepOrder raced = findDraft(id);
            if (raced == null) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "备货单正在生成，请稍后重试");
            }
            return toDetail(raced);
        }

        Map<String, Integer> lastRestockBySku = loadLastRestock(id);
        for (MerchantPrepPreviewItemDto row : rows) {
            PrepOrderItem item = new PrepOrderItem();
            item.setPrepOrderId(order.getPrepOrderId());
            item.setSkuId(row.skuId());
            item.setCurrentQty(row.currentQty());
            item.setCapacity(row.capacity());
            item.setSuggestQty(row.suggestQty());
            item.setConfirmQty(row.suggestQty());
            item.setChecked(false);
            item.setPackQty(Math.max(1, row.packQty()));
            item.setUnit(row.unit());
            item.setLastRestockQty(lastRestockBySku.get(row.skuId()));
            prepOrderItemMapper.insert(item);
        }
        auditService.appendLog(userId, "MERCHANT_PREP_ORDER_GENERATE", "PREP_ORDER",
                String.valueOf(order.getPrepOrderId()), "deviceId=" + id);
        return toDetail(order);
    }

    /** 列表：status 为空时返回全部（前端用 DRAFT / LOCKED 分两个页签） */
    @Transactional(readOnly = true)
    public MerchantPrepOrderListDto list(Long userId, String status) {
        permissionService.requirePermission(userId, PERM_VIEW);
        merchantPortalGuard.requireAccess(userId);
        // 🔴 2026-12-15 审查修复：范围必须下推到 SQL。原先「先取全局最新 200 条再在内存里按
        // 可访问柜机过滤」，多商户共用时范围账号自己的备货单会被其他商户的单挤出 200 条窗口、
        // 整页显示为空且无任何截断提示。null=全局账号不限；空集=范围内没有柜机，直接空结果
        // （同时避免生成 IN () 空列表语法）。
        java.util.Collection<String> deviceIds = merchantScopeService.pushdownDeviceIds(userId, null);
        if (deviceIds != null && deviceIds.isEmpty()) {
            return new MerchantPrepOrderListDto(List.of(), 0, false);
        }
        String st = status == null ? "" : status.trim().toUpperCase();
        // 2026-12-15 审查 P2-1：窗口诚实性进契约 —— total 单独 count（不受窗口影响），
        // 取 limit+1 条判断是否被截断，truncated 交给页面显式提示。
        long total = prepOrderMapper.selectCount(
                Wrappers.<PrepOrder>lambdaQuery()
                        .eq(!st.isEmpty(), PrepOrder::getStatus, st)
                        .in(deviceIds != null, PrepOrder::getDeviceId, deviceIds));
        List<PrepOrder> orders = prepOrderMapper.selectList(
                Wrappers.<PrepOrder>lambdaQuery()
                        .eq(!st.isEmpty(), PrepOrder::getStatus, st)
                        .in(deviceIds != null, PrepOrder::getDeviceId, deviceIds)
                        .orderByDesc(PrepOrder::getGeneratedAt)
                        .last("limit " + (LIST_WINDOW + 1)));
        boolean truncated = orders.size() > LIST_WINDOW;
        if (truncated) {
            orders = orders.subList(0, LIST_WINDOW);
        }
        if (orders.isEmpty()) {
            return new MerchantPrepOrderListDto(List.of(), (int) Math.min(total, Integer.MAX_VALUE), false);
        }
        Map<String, DeviceInfo> devices = deviceRepository
                .selectBatchIds(orders.stream().map(PrepOrder::getDeviceId).collect(Collectors.toSet()))
                .stream()
                .collect(Collectors.toMap(DeviceInfo::getDeviceId, d -> d, (a, b) -> a));
        Map<Long, List<PrepOrderItem>> itemsByOrder = loadItems(
                orders.stream().map(PrepOrder::getPrepOrderId).collect(Collectors.toSet()));
        List<MerchantPrepOrderDto> items = orders.stream()
                .map(o -> new MerchantPrepOrderDto(
                        o.getPrepOrderId(),
                        o.getDeviceId(),
                        devices.containsKey(o.getDeviceId())
                                ? devices.get(o.getDeviceId()).getDeviceName()
                                : o.getDeviceId(),
                        o.getStatus(),
                        o.getGeneratedAt(),
                        o.getLockedAt(),
                        o.getCancelledAt(),
                        o.getTaskId(),
                        o.getOutboundId(),
                        itemsByOrder.getOrDefault(o.getPrepOrderId(), List.of()).size(),
                        itemsByOrder.getOrDefault(o.getPrepOrderId(), List.of()).stream()
                                .mapToInt(PrepOrderItem::getSuggestQty).sum(),
                        itemsByOrder.getOrDefault(o.getPrepOrderId(), List.of()).stream()
                                .mapToInt(PrepOrderItem::getConfirmQty).sum()))
                .toList();
        return new MerchantPrepOrderListDto(items, (int) Math.min(total, Integer.MAX_VALUE), truncated);
    }

    /**
     * 跨单按商品汇总（CB-104「汇总」，2026-12-15 用户拍板）：数据范围内全部未撤销（DRAFT + LOCKED）
     * 备货单的明细按 skuId 合并——同一商品在多台柜 / 多张单上的确认量相加，供一次拣货跑多柜。
     *
     * <p>口径与 {@link #list} 完全一致（同范围闸、同 limit、同批量取数），不在循环里回查，
     * 避免「柜多单多」时的 N+1。
     *
     * <p>2026-12-15 审查 P2：{@code merchantId} 非空时再按「所选组织」收窄——汇总结果只有
     * 柜名没有柜号，前端无法像备货单列表那样自己按组织重算。越权组织直接 403
     * （{@code requireMerchantAccess}），不静默返回空汇总。
     */
    @Transactional(readOnly = true)
    public MerchantPrepSummaryDto summary(Long userId, String merchantId) {
        permissionService.requirePermission(userId, PERM_VIEW);
        merchantPortalGuard.requireAccess(userId);
        // 与 list() 同口径：范围下推到 SQL。原实现「取全局最新 200 条再内存过滤」在多商户共用时
        // 会把范围账号自己的单挤出窗口（跨 DRAFT+LOCKED 两状态，挤占更严重），页面汇总为空。
        java.util.Collection<String> deviceIds = merchantScopeService.pushdownDeviceIds(userId, null);
        String org = merchantId == null ? "" : merchantId.trim();
        if (!org.isEmpty()) {
            merchantScopeService.requireMerchantAccess(userId, org);
            Set<String> orgDevices = deviceRepository.findByMerchantIdIn(List.of(org)).stream()
                    .map(DeviceInfo::getDeviceId)
                    .collect(Collectors.toSet());
            deviceIds = deviceIds == null
                    ? orgDevices
                    : orgDevices.stream().filter(deviceIds::contains).toList();
        }
        if (deviceIds != null && deviceIds.isEmpty()) {
            return new MerchantPrepSummaryDto(0, 0, 0, 0, 0, List.of(), false);
        }
        List<PrepOrder> orders = prepOrderMapper.selectList(
                Wrappers.<PrepOrder>lambdaQuery()
                        .in(PrepOrder::getStatus,
                                List.of(PrepOrder.STATUS_DRAFT, PrepOrder.STATUS_LOCKED))
                        .in(deviceIds != null, PrepOrder::getDeviceId, deviceIds)
                        .orderByDesc(PrepOrder::getGeneratedAt)
                        .last("limit " + (LIST_WINDOW + 1)));
        // 2026-12-15 审查 P2-1：汇总一旦被窗口截断，页面上的合计就是**少算的**，必须显式告知。
        boolean truncated = orders.size() > LIST_WINDOW;
        if (truncated) {
            orders = orders.subList(0, LIST_WINDOW);
        }
        if (orders.isEmpty()) {
            return new MerchantPrepSummaryDto(0, 0, 0, 0, 0, List.of(), false);
        }
        Map<String, DeviceInfo> devices = deviceRepository
                .selectBatchIds(orders.stream().map(PrepOrder::getDeviceId).collect(Collectors.toSet()))
                .stream()
                .collect(Collectors.toMap(DeviceInfo::getDeviceId, d -> d, (a, b) -> a, HashMap::new));
        Map<Long, List<PrepOrderItem>> itemsByOrder = loadItems(
                orders.stream().map(PrepOrder::getPrepOrderId).collect(Collectors.toSet()));
        Set<String> skuIds = itemsByOrder.values().stream()
                .flatMap(List::stream)
                .map(PrepOrderItem::getSkuId)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        Map<String, SkuCatalog> catalogBySku = skuIds.isEmpty()
                ? new HashMap<>()
                : skuCatalogMapper.selectList(
                                Wrappers.<SkuCatalog>lambdaQuery().in(SkuCatalog::getSkuId, skuIds))
                        .stream()
                        .collect(Collectors.toMap(SkuCatalog::getSkuId, s -> s, (a, b) -> a, HashMap::new));

        // [建议合计, 确认合计, 涉及单数]
        Map<String, int[]> totals = new LinkedHashMap<>();
        Map<String, Set<String>> deviceNamesBySku = new LinkedHashMap<>();
        Map<String, PrepOrderItem> sampleBySku = new LinkedHashMap<>();
        int suggestUnits = 0;
        int confirmUnits = 0;
        for (PrepOrder order : orders) {
            String deviceName = devices.containsKey(order.getDeviceId())
                    ? devices.get(order.getDeviceId()).getDeviceName()
                    : order.getDeviceId();
            for (PrepOrderItem item : itemsByOrder.getOrDefault(order.getPrepOrderId(), List.of())) {
                int[] total = totals.computeIfAbsent(item.getSkuId(), k -> new int[3]);
                total[0] += item.getSuggestQty();
                total[1] += item.getConfirmQty();
                total[2] += 1;
                deviceNamesBySku.computeIfAbsent(item.getSkuId(), k -> new LinkedHashSet<>())
                        .add(deviceName);
                sampleBySku.putIfAbsent(item.getSkuId(), item);
                suggestUnits += item.getSuggestQty();
                confirmUnits += item.getConfirmQty();
            }
        }

        List<MerchantPrepSummaryItemDto> rows = new ArrayList<>();
        for (Map.Entry<String, int[]> entry : totals.entrySet()) {
            String skuId = entry.getKey();
            int[] total = entry.getValue();
            PrepOrderItem sample = sampleBySku.get(skuId);
            SkuCatalog catalog = catalogBySku.get(skuId);
            rows.add(new MerchantPrepSummaryItemDto(
                    skuId,
                    catalog == null ? skuId : catalog.getSkuName(),
                    catalog == null ? null : catalog.getImageUrl(),
                    catalog == null ? null : catalog.getBarcode(),
                    catalog == null ? null : catalog.getSpec(),
                    sample.getUnit() == null ? (catalog == null ? "件" : catalog.getUnit()) : sample.getUnit(),
                    Math.max(1, sample.getPackQty()),
                    total[0],
                    total[1],
                    total[2],
                    deviceNamesBySku.get(skuId).stream().sorted().toList()));
        }
        rows.sort(Comparator.comparing(MerchantPrepSummaryItemDto::skuName));
        int deviceCount = (int) orders.stream().map(PrepOrder::getDeviceId).distinct().count();
        return new MerchantPrepSummaryDto(
                orders.size(), deviceCount, rows.size(), suggestUnits, confirmUnits, rows, truncated);
    }

    @Transactional(readOnly = true)
    public MerchantPrepOrderDetailDto detail(Long userId, Long prepOrderId) {
        permissionService.requirePermission(userId, PERM_VIEW);
        merchantPortalGuard.requireAccess(userId);
        return toDetail(requireOrder(userId, prepOrderId));
    }

    /**
     * 保存（全量语义）：请求 items 即最终明细，未列出删除、新 skuId 从目录与柜内台账补快照。
     * 只允许 DRAFT —— 锁定后数量已进入任务/出库，改量必须走补货任务页（避免两套口径）。
     */
    @Transactional
    public MerchantPrepOrderDetailDto save(Long userId, Long prepOrderId, MerchantPrepOrderSaveRequest req) {
        permissionService.requirePermission(userId, PERM_REQUEST);
        merchantPortalGuard.requireAccess(userId);
        PrepOrder order = requireOrderForUpdate(userId, prepOrderId);
        requireDraft(order);

        // M-6：备货备注此前无写入口（remark 列只读、锁定也不带入任务），商户现场
        // 备注在备货路径静默丢失。null=不改存量（旧客户端），空串=清空，限长 200
        // 与任务 notes 备注同口径。只更新 remark 列，不整行回写。
        if (req != null && req.remark() != null) {
            String remark = req.remark().trim();
            if (remark.length() > 200) {
                remark = remark.substring(0, 200);
            }
            prepOrderMapper.update(null, new UpdateWrapper<PrepOrder>()
                    .eq("prep_order_id", prepOrderId)
                    .set("remark", remark.isEmpty() ? null : remark));
            order.setRemark(remark.isEmpty() ? null : remark);
        }

        List<PrepOrderItem> currentItems = loadItems(Set.of(prepOrderId))
                .getOrDefault(prepOrderId, List.of());
        // M21（外部82条）：全量替换保存此前无并发保护——两人基于同一旧快照先后保存，
        // 后者静默覆盖/删掉前者的改量（行锁只串行事务，不防旧快照）。带期望令牌时
        // 与当前明细哈希比对，不一致 409 引导刷新；不带令牌的旧客户端保持兼容。
        if (req != null && req.expectedItemsVersion() != null
                && !req.expectedItemsVersion().isBlank()
                && !req.expectedItemsVersion().trim().equals(itemsVersion(currentItems))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "备货单已被他人修改，请刷新后重新核对再保存");
        }
        Map<String, PrepOrderItem> existing = currentItems.stream()
                .collect(Collectors.toMap(PrepOrderItem::getSkuId, i -> i, (a, b) -> a, LinkedHashMap::new));
        // 同 skuId 多次出现取最后一条（前端步进器连续点也可能重复提交）
        Map<String, MerchantPrepOrderItemUpdate> incoming = new LinkedHashMap<>();
        if (req != null && req.items() != null) {
            for (MerchantPrepOrderItemUpdate u : req.items()) {
                if (u == null || u.skuId() == null || u.skuId().isBlank()) {
                    continue;
                }
                incoming.put(u.skuId().trim(), u);
            }
        }

        Map<String, DeviceSkuInventory> invBySku = inventoryRepository.findByIdDeviceId(order.getDeviceId())
                .stream()
                .collect(Collectors.toMap(DeviceSkuInventory::getSkuId, i -> i, (a, b) -> a));
        // 🔴 2026-12-15 审查修复（P2-3）：save 是全量语义，空 items = 把明细删光。空单会占住
        // uk_prep_order_device_draft（同柜唯一 DRAFT），再点「生成备货单」只会幂等拿回这张空单，
        // 商户只能撤销重来。前端 assertRowsNotEmpty 只拦界面，接口仍可直调 ⇒ 后端同样拒绝。
        if (incoming.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "至少保留一种商品；这张单不备了请撤销备货单");
        }
        // 2026-12-15 技术债：新增行原先在循环里逐条 skuCatalogMapper.selectById（N+1）；
        // 改为先批量查一遍目录（空集合不查），循环内只做内存组装。
        Set<String> newSkuIds = incoming.keySet().stream()
                .filter(skuId -> !existing.containsKey(skuId))
                .collect(Collectors.toCollection(LinkedHashSet::new));
        Map<String, SkuCatalog> newCatalogBySku = newSkuIds.isEmpty()
                ? new HashMap<>()
                : skuCatalogMapper.selectBatchIds(newSkuIds).stream()
                        .collect(Collectors.toMap(SkuCatalog::getSkuId, c -> c, (a, b) -> a, HashMap::new));
        for (Map.Entry<String, MerchantPrepOrderItemUpdate> e : incoming.entrySet()) {
            String skuId = e.getKey();
            MerchantPrepOrderItemUpdate u = e.getValue();
            PrepOrderItem item = existing.get(skuId);
            if (item == null) {
                // 🔴 2026-12-15 审查修复（P2-2）：新增行必须属于该柜机的在售商品（台账白名单）。
                // 原先只校验「SKU 在商品目录里」，接口直调可把任意目录商品塞进单 → 锁定 → 出库上柜。
                if (!invBySku.containsKey(skuId)) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "商品 " + skuId + " 不在该柜机的在售商品里");
                }
                item = newItem(skuId, invBySku.get(skuId), newCatalogBySku.get(skuId));
                item.setPrepOrderId(prepOrderId);
                item.setConfirmQty(clampQty(u.confirmQty() == null ? 1 : u.confirmQty()));
                item.setChecked(Boolean.TRUE.equals(u.checked()));
                prepOrderItemMapper.insert(item);
            } else {
                if (u.confirmQty() != null) {
                    item.setConfirmQty(clampQty(u.confirmQty()));
                }
                if (u.checked() != null) {
                    item.setChecked(u.checked());
                }
                prepOrderItemMapper.updateById(item);
            }
            existing.remove(skuId);
        }
        // 未出现在请求里的老行 = 商户移除
        for (PrepOrderItem removed : existing.values()) {
            prepOrderItemMapper.deleteById(removed.getItemId());
        }
        auditService.appendLog(userId, "MERCHANT_PREP_ORDER_SAVE", "PREP_ORDER",
                String.valueOf(prepOrderId), "items=" + incoming.size());
        return toDetail(order);
    }

    /** 锁定：DRAFT → 建补货任务与出库（复用 selfInitiateTask），成功置 LOCKED。重复锁定幂等返回。 */
    @Transactional
    public MerchantPrepOrderDetailDto lock(Long userId, Long prepOrderId) {
        permissionService.requirePermission(userId, PERM_REQUEST);
        merchantPortalGuard.requireAccess(userId);
        PrepOrder order = requireOrderForUpdate(userId, prepOrderId);
        if (PrepOrder.STATUS_LOCKED.equals(order.getStatus())) {
            return toDetail(order);
        }
        if (PrepOrder.STATUS_COMPLETED.equals(order.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "备货单已备货完成，不能再锁定");
        }
        if (PrepOrder.STATUS_CANCELLED.equals(order.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "备货单已撤销，不能锁定");
        }
        List<PrepOrderItem> items = loadItems(Set.of(prepOrderId)).getOrDefault(prepOrderId, List.of());
        List<MerchantSelfReplenishLine> lines = items.stream()
                .filter(i -> i.getConfirmQty() > 0)
                .map(i -> new MerchantSelfReplenishLine(i.getSkuId(), i.getConfirmQty()))
                .toList();
        if (lines.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "确认数量全为 0，无法锁定备货单");
        }
        // 🔴 2026-12-15 第二轮审查（P2-2 补全）：save 只校验**新增行**是否在柜机台账，
        // 商品从柜机下架后旧 DRAFT 里已存在的那一行仍能锁定 → 生成出库并上柜。锁定前按同一份
        // 台账再过一遍（只校验确认量 > 0 的行），把下架商品挡在出库之前。
        Set<String> onShelf = inventoryRepository.findByIdDeviceId(order.getDeviceId()).stream()
                .map(DeviceSkuInventory::getSkuId)
                .collect(Collectors.toSet());
        List<String> offShelf = items.stream()
                .filter(i -> i.getConfirmQty() > 0 && !onShelf.contains(i.getSkuId()))
                .map(PrepOrderItem::getSkuId)
                .toList();
        if (!offShelf.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "这些商品已从柜机下架，请先在详情里移除后再锁定：" + String.join("、", offShelf));
        }
        // M-6：备货备注带入任务 notes（此前只写「备货单 #id 锁定生成」，
        // 商户备注到补货员现场就丢了）；无备注保持原文案。
        String taskNotes = "备货单 #" + prepOrderId + " 锁定生成"
                + (order.getRemark() == null || order.getRemark().isBlank()
                        ? "" : "；" + order.getRemark().trim());
        ReplenishmentTaskDto task = merchantReplenishmentService.selfInitiateTask(
                userId,
                new MerchantSelfReplenishRequest(
                        order.getDeviceId(),
                        taskNotes,
                        lines,
                        LOCK_REQUEST_PREFIX + prepOrderId));
        // 🔴 状态突变必须 CAS（纪律 6）：读-判-写在并发重复锁定时会把「已锁定」覆盖回
        // LOCKED 的另一份快照；只在仍是 DRAFT 时写，0 行说明已被并发锁定（幂等返回现状）。
        int rows = prepOrderMapper.update(null, new UpdateWrapper<PrepOrder>()
                .eq("prep_order_id", prepOrderId)
                .eq("status", PrepOrder.STATUS_DRAFT)
                .set("status", PrepOrder.STATUS_LOCKED)
                .set("locked_by", userId)
                .set("locked_at", Instant.now())
                .set("task_id", task.taskId())
                .set("outbound_id", task.outboundId()));
        if (rows == 0) {
            PrepOrder latest = prepOrderMapper.selectById(prepOrderId);
            if (latest != null && PrepOrder.STATUS_LOCKED.equals(latest.getStatus())) {
                return toDetail(latest);
            }
            throw new ResponseStatusException(HttpStatus.CONFLICT, "备货单状态已变化，请刷新后重试");
        }
        order.setStatus(PrepOrder.STATUS_LOCKED);
        order.setLockedBy(userId);
        order.setLockedAt(Instant.now());
        order.setTaskId(task.taskId());
        order.setOutboundId(task.outboundId());
        auditService.appendLog(userId, "MERCHANT_PREP_ORDER_LOCK", "PREP_ORDER",
                String.valueOf(prepOrderId),
                "deviceId=" + order.getDeviceId() + ",task=" + task.taskId());
        return toDetail(order);
    }

    /**
     * 撤销：DRAFT 直接作废；LOCKED 先把补货任务按「空任务」规则取消（已上架/已开始会 409），
     * 成功后再作废备货单。已撤销幂等返回。
     */
    @Transactional
    public MerchantPrepOrderDetailDto cancel(Long userId, Long prepOrderId) {
        permissionService.requirePermission(userId, PERM_REQUEST);
        merchantPortalGuard.requireAccess(userId);
        PrepOrder order = requireOrderForUpdate(userId, prepOrderId);
        if (PrepOrder.STATUS_CANCELLED.equals(order.getStatus())) {
            return toDetail(order);
        }
        // 已备货完成不可撤销（V568）：任务与库存都已落定，撤销只会让账面对不上；历史单保留可查
        if (PrepOrder.STATUS_COMPLETED.equals(order.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "备货单已备货完成，不能撤销");
        }
        if (PrepOrder.STATUS_LOCKED.equals(order.getStatus()) && order.getTaskId() != null) {
            merchantReplenishmentService.cancelEmptyTask(userId, order.getTaskId());
        }
        // 撤销同样 CAS：只允许从 DRAFT/LOCKED 落到 CANCELLED，并发重复撤销 0 行按幂等处理
        int rows = prepOrderMapper.update(null, new UpdateWrapper<PrepOrder>()
                .eq("prep_order_id", prepOrderId)
                .in("status", List.of(PrepOrder.STATUS_DRAFT, PrepOrder.STATUS_LOCKED))
                .set("status", PrepOrder.STATUS_CANCELLED)
                .set("cancelled_by", userId)
                .set("cancelled_at", Instant.now()));
        if (rows == 0) {
            return toDetail(requireOrder(userId, prepOrderId));
        }
        order.setStatus(PrepOrder.STATUS_CANCELLED);
        order.setCancelledBy(userId);
        order.setCancelledAt(Instant.now());
        auditService.appendLog(userId, "MERCHANT_PREP_ORDER_CANCEL", "PREP_ORDER",
                String.valueOf(prepOrderId), "deviceId=" + order.getDeviceId());
        return toDetail(order);
    }

    // ── 内部 ────────────────────────────────────────────────────────────────

    private PrepOrder findDraft(String deviceId) {
        List<PrepOrder> rows = prepOrderMapper.selectList(
                Wrappers.<PrepOrder>lambdaQuery()
                        .eq(PrepOrder::getDeviceId, deviceId)
                        .eq(PrepOrder::getStatus, PrepOrder.STATUS_DRAFT)
                        .orderByDesc(PrepOrder::getPrepOrderId)
                        .last("limit 1"));
        return rows.isEmpty() ? null : rows.get(0);
    }

    private PrepOrder requireOrder(Long userId, Long prepOrderId) {
        PrepOrder order = prepOrderId == null ? null : prepOrderMapper.selectById(prepOrderId);
        if (order == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "备货单不存在");
        }
        if (!merchantScopeService.canAccessDevice(userId, order.getDeviceId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "备货单不在你的数据范围内");
        }
        return order;
    }

    /**
     * 写路径（保存 / 锁定 / 撤销）专用：先锁住单据行再读状态与明细。
     *
     * <p>🔴 2026-12-15 审查修复：原先三处都只做普通读，与并发的保存/锁定之间没有互斥——
     * 保存只对读到的快照判「是否待锁定」，随后对明细的增删改不带状态条件；锁定则先读明细、
     * 建补货任务与出库，最后才条件更新状态。于是「锁定后明细仍可被在途保存改写」「锁定按保存
     * 提交前的旧明细建任务」两个窗口都存在。锁行后同一张单据的写操作串行化，状态判断与明细
     * 写入落在同一个临界区里。</p>
     */
    private PrepOrder requireOrderForUpdate(Long userId, Long prepOrderId) {
        PrepOrder order = prepOrderId == null ? null
                : prepOrderMapper.findByIdForUpdate(prepOrderId).orElse(null);
        if (order == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "备货单不存在");
        }
        if (!merchantScopeService.canAccessDevice(userId, order.getDeviceId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "备货单不在你的数据范围内");
        }
        return order;
    }

    private void requireDraft(PrepOrder order) {
        if (PrepOrder.STATUS_LOCKED.equals(order.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "备货单已锁定，改量请到补货任务页调整");
        }
        if (PrepOrder.STATUS_COMPLETED.equals(order.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "备货单已备货完成，不能再改");
        }
        if (PrepOrder.STATUS_CANCELLED.equals(order.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "备货单已撤销");
        }
    }

    private void requireDevice(Long userId, String deviceId) {
        if (!merchantScopeService.canAccessDevice(userId, deviceId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "柜机不在你的数据范围内");
        }
        merchantFeaturePackService.requireDevicePack(userId, deviceId, MerchantFeaturePacks.FIELD);
    }

    private PrepOrderItem newItem(String skuId, DeviceSkuInventory inv, SkuCatalog catalog) {
        PrepOrderItem item = new PrepOrderItem();
        item.setSkuId(skuId);
        item.setCurrentQty(inv == null ? 0 : inv.getQuantity());
        item.setCapacity(inv == null ? 0 : inv.getCapacity());
        item.setLastRestockQty(inv == null ? null : inv.getLastRestockQty());
        item.setSuggestQty(0);
        item.setPackQty(catalog == null ? 1 : Math.max(1, catalog.getPackQty()));
        item.setUnit(catalog == null ? "件" : catalog.getUnit());
        return item;
    }

    private int clampQty(int qty) {
        return Math.max(0, Math.min(MAX_CONFIRM_QTY, qty));
    }

    private Map<String, Integer> loadLastRestock(String deviceId) {
        Map<String, Integer> out = new HashMap<>();
        for (DeviceSkuInventory inv : inventoryRepository.findByIdDeviceId(deviceId)) {
            if (inv.getLastRestockQty() != null) {
                out.put(inv.getSkuId(), inv.getLastRestockQty());
            }
        }
        return out;
    }

    private Map<Long, List<PrepOrderItem>> loadItems(Set<Long> prepOrderIds) {
        if (prepOrderIds.isEmpty()) {
            // 门禁 check:java-batch-query-safety：批量查询空分支必须可变 Map（Map.of 的 null key 会 NPE）
            return new HashMap<>();
        }
        return prepOrderItemMapper.selectList(
                        Wrappers.<PrepOrderItem>lambdaQuery()
                                .in(PrepOrderItem::getPrepOrderId, prepOrderIds)
                                .orderByAsc(PrepOrderItem::getItemId))
                .stream()
                .collect(Collectors.groupingBy(PrepOrderItem::getPrepOrderId, LinkedHashMap::new, Collectors.toList()));
    }

    private MerchantPrepOrderDetailDto toDetail(PrepOrder order) {
        List<PrepOrderItem> items = loadItems(Set.of(order.getPrepOrderId()))
                .getOrDefault(order.getPrepOrderId(), List.of());
        Set<String> skuIds = items.stream().map(PrepOrderItem::getSkuId).collect(Collectors.toCollection(LinkedHashSet::new));
        Map<String, SkuCatalog> catalogBySku = skuIds.isEmpty()
                ? new HashMap<>()
                : skuCatalogMapper.selectList(
                                Wrappers.<SkuCatalog>lambdaQuery().in(SkuCatalog::getSkuId, skuIds))
                        .stream()
                        .collect(Collectors.toMap(SkuCatalog::getSkuId, s -> s, (a, b) -> a));
        DeviceInfo device = deviceRepository.findById(order.getDeviceId()).orElse(null);
        List<MerchantPrepOrderItemDto> itemDtos = new ArrayList<>();
        for (PrepOrderItem i : items) {
            SkuCatalog c = catalogBySku.get(i.getSkuId());
            itemDtos.add(new MerchantPrepOrderItemDto(
                    i.getItemId(),
                    i.getSkuId(),
                    c == null ? i.getSkuId() : c.getSkuName(),
                    c == null ? null : c.getImageUrl(),
                    c == null ? null : c.getBarcode(),
                    c == null ? null : c.getSpec(),
                    i.getUnit() == null ? (c == null ? "件" : c.getUnit()) : i.getUnit(),
                    Math.max(1, i.getPackQty()),
                    i.getCurrentQty(),
                    i.getLastRestockQty(),
                    i.getCapacity(),
                    i.getSuggestQty(),
                    i.getConfirmQty(),
                    i.isChecked()));
        }
        itemDtos.sort(Comparator.comparing(MerchantPrepOrderItemDto::skuId));
        int suggestUnits = itemDtos.stream().mapToInt(MerchantPrepOrderItemDto::suggestQty).sum();
        int confirmUnits = itemDtos.stream().mapToInt(MerchantPrepOrderItemDto::confirmQty).sum();
        int unchecked = (int) itemDtos.stream().filter(d -> !d.checked()).count();
        return new MerchantPrepOrderDetailDto(
                order.getPrepOrderId(),
                order.getDeviceId(),
                device == null ? order.getDeviceId() : device.getDeviceName(),
                device == null ? null : device.getAddress(),
                order.getStatus(),
                order.getGeneratedAt(),
                order.getLockedAt(),
                order.getCancelledAt(),
                order.getTaskId(),
                order.getOutboundId(),
                order.getRemark(),
                itemDtos.size(),
                suggestUnits,
                confirmUnits,
                unchecked,
                itemDtos,
                itemsVersion(items));
    }

    /** M21：明细版本令牌——skuId:confirmQty:checked 排序后 SHA-256 前 16 位十六进制。 */
    static String itemsVersion(List<PrepOrderItem> items) {
        String canonical = items.stream()
                .sorted(Comparator.comparing(PrepOrderItem::getSkuId,
                        Comparator.nullsFirst(Comparator.naturalOrder())))
                .map(i -> i.getSkuId() + ":" + i.getConfirmQty() + ":" + (i.isChecked() ? 1 : 0))
                .collect(Collectors.joining(";"));
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(16);
            for (int i = 0; i < 8; i++) {
                hex.append(String.format("%02x", digest[i]));
            }
            return hex.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
