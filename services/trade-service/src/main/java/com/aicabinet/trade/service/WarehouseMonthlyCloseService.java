package com.aicabinet.trade.service;

import com.aicabinet.common.dto.WarehouseMonthlyCloseDto;
import com.aicabinet.common.dto.WarehouseMonthlyCloseLineDto;
import com.aicabinet.common.dto.WarehouseMonthlyCloseRestockLineDto;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.ExternalChannelFlow;
import com.aicabinet.trade.domain.ExternalImportTemplate;
import com.aicabinet.trade.domain.InventoryWriteOff;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.domain.Warehouse;
import com.aicabinet.trade.domain.WarehouseMovement;
import com.aicabinet.trade.domain.WarehouseMonthlyCloseLine;
import com.aicabinet.trade.domain.WarehouseMonthlyCloseSheet;
import com.aicabinet.trade.domain.WarehouseOutboundLine;
import com.aicabinet.trade.domain.WarehouseStocktake;
import com.aicabinet.trade.domain.WarehouseStocktakeLine;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.ExternalChannelFlowMapper;
import com.aicabinet.trade.mapper.InventoryWriteOffMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.mapper.WarehouseMapper;
import com.aicabinet.trade.mapper.WarehouseMovementMapper;
import com.aicabinet.trade.mapper.WarehouseMonthlyCloseLineMapper;
import com.aicabinet.trade.mapper.WarehouseMonthlyCloseSheetMapper;
import com.aicabinet.trade.mapper.WarehouseOutboundLineMapper;
import com.aicabinet.trade.mapper.WarehouseStocktakeLineMapper;
import com.aicabinet.trade.mapper.WarehouseStocktakeMapper;
import com.aicabinet.trade.support.WarehouseMonthlyCloseMath;
import com.aicabinet.trade.support.WarehouseMonthlyCloseMath.Acc;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * 分仓月结计算服务（V348 账期制返工，2026-10-13 拍板）。
 *
 * <p>🔴 <b>账期制</b>：账期 P = 上月 26 日 00:00 ~ 本月 25 日 24:00（上海时区），
 * {@code yearMonth} 参数 = <b>结束月标签</b>（与外部对账 CSV 统计时间/文件命名一致）。
 *
 * <p>🔴 <b>期初结转</b>（用户拍板「跟老系统一致」）：优先取上一账期月结单实盘（{@code PERIOD_CLOSE}），
 * 其次取外部导入「期末盘点」流水（导入口径：N 期末盘点所属月份填下一账期、操作类型=仓库盘点）；
 * 都没有则账面流水结转（{@code BOOK}，账期级告警「期初为账面值」）。
 *
 * <p>🔴 <b>实盘取数优先级</b>：账期内系统盘点（最近一次 COMPLETED/ADJUSTED）→
 * 外部导入盘点流水（period=下一账期的 WAREHOUSE_STOCKTAKE，即本账期期末盘点）→ 未盘。
 *
 * <p>🔴 <b>损耗四列归集</b>（字典 {@code monthly_loss_type}，前端 label；映射为应用层设计判断）：
 * <ul>
 *   <li>过期损耗 ← 仓库报损核销 {@code inventory_write_off.reasonCategory=EXPIRED}</li>
 *   <li>摇机损耗 ← 核销 {@code reasonCategory=DAMAGED}（摇机=外力损坏场景的财务称呼，
 *       自己的设计判断，可经字典/后续调整）+ 草稿阶段手工补录</li>
 *   <li>客情用水 ← 外部导入 {@code GUEST_WATER} 流水（movement 侧 {@code refType=GUEST_WATER}
 *       预留，补货目的链路待补货模块返工）</li>
 *   <li>费用抵扣 ← 财务审批前草稿阶段手工补录</li>
 * </ul>
 * 核销总量（movement {@code WRITE_OFF}）扣除过期/摇机后的余量兜底并入 lossQty
 * （SHRINKAGE/LOST/SAMPLING/OTHER 不进 18 列，维持差异台账化口径）。
 * 四列与 lossQty 一样<b>不进 expected</b>——expected 保持「损耗前应有」，与实盘对差异。
 */
@Service
public class WarehouseMonthlyCloseService {

    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter PERIOD_FMT = DateTimeFormatter.ofPattern("yyyyMM");
    private static final DateTimeFormatter STAMP_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(SHANGHAI);
    /** 发运流水（= 月结「上柜」列的正项，见 {@link WarehouseMonthlyCloseMath#applyInMonth}）。 */
    private static final String MOVEMENT_OUTBOUND_SHIP = "OUTBOUND_SHIP";
    /** 发运作废回库流水（写正 delta）；「上柜」列据此减回，下钻必须以负行并入才能同源。 */
    private static final String MOVEMENT_OUTBOUND_CANCEL = "OUTBOUND_CANCEL";
    private static final String FORMULA_HINT =
            "应有=上期+采购入库+调入−退货−调出−领货（四损耗列单独展示不进应有）；"
                    + "「领货」=出库单从本仓带出的件数，其中没进柜的部分点该列下钻看「领而未上」（CB-074）；"
                    + "实盘=账期内最近一次已完成盘点或期末盘点导入；账期=上月26日~本月25日；与结算金额无关";

    private final WarehouseMapper warehouseRepository;
    private final WarehouseMovementMapper movementRepository;
    private final WarehouseStocktakeMapper stocktakeRepository;
    private final WarehouseStocktakeLineMapper stocktakeLineRepository;
    private final SkuCatalogMapper skuCatalogRepository;
    private final WarehouseMonthlyCloseSheetMapper sheetMapper;
    private final WarehouseMonthlyCloseLineMapper lineMapper;
    private final InventoryWriteOffMapper writeOffMapper;
    private final ExternalChannelFlowMapper flowMapper;
    private final UserInfoMapper userMapper;
    private final DeviceInfoMapper deviceMapper;
    private final WarehouseOutboundLineMapper outboundLineMapper;

    public WarehouseMonthlyCloseService(WarehouseMapper warehouseRepository,
                                        WarehouseMovementMapper movementRepository,
                                        WarehouseStocktakeMapper stocktakeRepository,
                                        WarehouseStocktakeLineMapper stocktakeLineRepository,
                                        SkuCatalogMapper skuCatalogRepository,
                                        WarehouseMonthlyCloseSheetMapper sheetMapper,
                                        WarehouseMonthlyCloseLineMapper lineMapper,
                                        InventoryWriteOffMapper writeOffMapper,
                                        ExternalChannelFlowMapper flowMapper,
                                        UserInfoMapper userMapper,
                                        DeviceInfoMapper deviceMapper,
                                        WarehouseOutboundLineMapper outboundLineMapper) {
        this.warehouseRepository = warehouseRepository;
        this.movementRepository = movementRepository;
        this.stocktakeRepository = stocktakeRepository;
        this.stocktakeLineRepository = stocktakeLineRepository;
        this.skuCatalogRepository = skuCatalogRepository;
        this.sheetMapper = sheetMapper;
        this.lineMapper = lineMapper;
        this.writeOffMapper = writeOffMapper;
        this.flowMapper = flowMapper;
        this.userMapper = userMapper;
        this.deviceMapper = deviceMapper;
        this.outboundLineMapper = outboundLineMapper;
    }

    public WarehouseMonthlyCloseDto closeSheet(String warehouseId, String yearMonth) {
        if (warehouseId == null || warehouseId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择仓库");
        }
        String wh = warehouseId.trim();
        Warehouse warehouse = warehouseRepository.findById(wh)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "仓库不存在"));
        YearMonth period = parseYearMonth(yearMonth);
        // 账期 P = 上月 26 日 00:00 ~ 本月 26 日 00:00（左闭右开）
        Instant start = period.minusMonths(1).atDay(26).atStartOfDay(SHANGHAI).toInstant();
        Instant end = period.atDay(26).atStartOfDay(SHANGHAI).toInstant();
        String periodLabel = period.format(PERIOD_FMT);
        String nextLabel = period.plusMonths(1).format(PERIOD_FMT);

        Map<String, Acc> bySku = WarehouseMonthlyCloseMath.aggregate(
                movementRepository.findByWarehouseId(wh), start, end);

        // ── 期初结转：上期单实盘 → 外部期末盘点流水 → 账面 ─────────────────────────────
        Map<String, Integer> prevCounted = prevSheetCounted(wh, period);
        boolean prevFromSheet = !prevCounted.isEmpty();
        // MA-268：外部盘点导入口径是「N 期末盘点填下一账期」——本期期末在 nextLabel，
        // 则上期期末（= 本期期初）在本期标签 periodLabel。原实现取 period.minusMonths(1)
        // 会拿到「上期期初」（上上期末）的盘点，仅在上期未关账、需要外部流水兜底时触发，
        // 与同文件 flowStocktakeBySku 的 javadoc 直接矛盾。
        Map<String, Integer> prevFlowStocktake = prevFromSheet
                ? Map.of() : flowStocktakeBySku(periodLabel, wh);
        boolean openingFromPeriod = prevFromSheet || !prevFlowStocktake.isEmpty();

        // ── 实盘：系统盘点 → 外部期末盘点流水（period=下一账期 = 本账期期末盘点导入口径）────
        Map<String, Integer> counted = countedBySku(wh, start, end);
        boolean countedFromFlow = false;
        if (counted.isEmpty()) {
            counted = flowStocktakeBySku(nextLabel, wh);
            countedFromFlow = !counted.isEmpty();
        }
        // ── 损耗四列归集 ────────────────────────────────────────────────────────────────
        Map<String, Integer> expiredBySku = writeOffBySku(wh, start, end,
                com.aicabinet.common.constants.WriteOffReasonCategory.EXPIRED);
        Map<String, Integer> rockBySku = writeOffBySku(wh, start, end,
                com.aicabinet.common.constants.WriteOffReasonCategory.DAMAGED);
        Map<String, Integer> guestFlowBySku = flowBySku(periodLabel, wh,
                ExternalImportTemplate.OP_GUEST_WATER);
        // 2026-12-03：将期初实盘/外部期初盘点、本期实盘、报损与外部客情流水里的 SKU 全部并入，
        // 防止无本系统 warehouse_movement 且本期未盘的存量商品从月结表静默消失。
        for (String skuId : prevCounted.keySet()) {
            bySku.computeIfAbsent(skuId, k -> new Acc());
        }
        for (String skuId : prevFlowStocktake.keySet()) {
            bySku.computeIfAbsent(skuId, k -> new Acc());
        }
        for (String skuId : counted.keySet()) {
            bySku.computeIfAbsent(skuId, k -> new Acc());
        }
        for (String skuId : expiredBySku.keySet()) {
            bySku.computeIfAbsent(skuId, k -> new Acc());
        }
        for (String skuId : rockBySku.keySet()) {
            bySku.computeIfAbsent(skuId, k -> new Acc());
        }
        for (String skuId : guestFlowBySku.keySet()) {
            bySku.computeIfAbsent(skuId, k -> new Acc());
        }
        Map<String, Integer> countedFinal = counted;

        List<String> skuIds = new ArrayList<>(bySku.keySet());
        skuIds.sort(Comparator.naturalOrder());
        Map<String, SkuCatalog> catalog = catalogBySku(skuIds);
        List<WarehouseMonthlyCloseLineDto> lines = new ArrayList<>();
        for (String skuId : skuIds) {
            Acc acc = bySku.get(skuId);
            SkuCatalog sku = catalog.get(skuId);
            int expired = expiredBySku.getOrDefault(skuId, 0);
            int rock = rockBySku.getOrDefault(skuId, 0);
            int guest = acc.guestWaterQty + guestFlowBySku.getOrDefault(skuId, 0);
            // 核销余量（SHRINKAGE/LOST/SAMPLING/OTHER）兜底进 lossQty；负值=数据越界，钳 0
            int residualWriteOff = Math.max(0, acc.writeOffQty - expired - rock);
            int lossQty = acc.lossQty + residualWriteOff;

            // 期初：上期实盘（单/流水）覆盖账面结转
            Integer opening;
            if (prevCounted.containsKey(skuId)) {
                opening = prevCounted.get(skuId);
            } else if (prevFlowStocktake.containsKey(skuId)) {
                opening = prevFlowStocktake.get(skuId);
            } else {
                opening = acc.openingQty;
            }
            acc.openingQty = opening;
            int expected = acc.expectedQty();
            Integer countedQty = countedFinal.get(skuId);
            Integer gap = countedQty == null ? null : countedQty - expected;
            lines.add(new WarehouseMonthlyCloseLineDto(
                    skuId,
                    skuName(sku, skuId),
                    sku == null ? null : blankToNull(sku.getBarcode()),
                    opening,
                    acc.purchaseInQty,
                    acc.transferInQty,
                    acc.transferOutQty,
                    acc.restockQty,
                    acc.returnQty,
                    lossQty,
                    expected,
                    countedQty,
                    gap,
                    rock,
                    expired,
                    Math.max(guest, 0),
                    0,
                    unitPriceCents(sku)
            ));
        }
        String name = warehouse.getWarehouseName();
        boolean countedExternal = countedFromFlow;
        String hint = countedExternal
                ? FORMULA_HINT + "；实盘来自期末盘点导入（外部渠道对账导入）"
                : FORMULA_HINT;
        return new WarehouseMonthlyCloseDto(
                warehouse.getWarehouseId(),
                name == null || name.isBlank() ? warehouse.getWarehouseId() : name,
                managerUserName(warehouse.getManagerUserId()),
                Math.toIntExact(deviceMapper.selectCount(Wrappers.<DeviceInfo>lambdaQuery()
                        .eq(DeviceInfo::getHomeWarehouseId, warehouse.getWarehouseId()))),
                period.toString(),
                hint,
                openingFromPeriod
                        ? WarehouseMonthlyCloseSheet.OPENING_PERIOD_CLOSE
                        : WarehouseMonthlyCloseSheet.OPENING_BOOK,
                lines
        );
    }

    /**
     * 月结「上柜」列的柜机下钻明细（件数）。
     *
     * <p>🔴 骨架是 {@code OUTBOUND_SHIP} / {@code OUTBOUND_CANCEL} 流水而不是出库单：月结的 restockQty
     * 就是「发运 − 作废」逐条累加出来的（{@link WarehouseMonthlyCloseMath#applyInMonth}），
     * 换任何别的真源都会造出「明细合计 ≠ 列值」——那种差异比「某台柜没归属」更难向运营解释。
     * 作废回库写正 delta，下钻取负行并入，才能抵消列值里的减项（R16 §5.1）。
     * 柜机归属与领而未上差额由出库行回填：{@code WarehouseService.doShipOutbound} 逐 line 写流水
     * （{@code WarehouseService.java:978-985}），故 {@code (outboundId, skuId, batchNo)} 能与流水精确配对。
     *
     * <p>🔴 已知展示边界（P3，如实登记不改口径）：列值在全部流水应用完后钳 0
     * （{@link WarehouseMonthlyCloseMath#aggregate}），下钻不钳。若本账期作废量大于发运量
     * （典型：发运在上个账期、作废落在本账期），净额为负 ⇒ 明细合计 &lt; 0 而列值显示 0。
     * 这里不伪造钳制（那会掩盖作废流向），是否另列核对口径待产品确认。
     *
     * <p>CB-074：列值是**领货量**（出了分仓多少），不是进柜量。下钻里把
     * 领货 / 上柜实收 / 领而未上 三列拆开，运营才看得见「带了 10 件只上了 7 件」这 3 件去哪了
     * ——它既不在分仓账（已发运扣减）也不在柜机账（现场没确认），是未结差额。
     *
     * <p>归属可能为空是数据现状而非缺陷：{@code device_info.home_warehouse_id} 决定柜机挂在哪个仓，
     * 但出库行本身带 {@code device_id}，所以明细按出库单归属、不经该列；未填只影响「按仓筛柜」。
     */
    public List<WarehouseMonthlyCloseRestockLineDto> restockDetail(String warehouseId, String yearMonth) {
        if (warehouseId == null || warehouseId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择仓库");
        }
        String wh = warehouseId.trim();
        YearMonth period = parseYearMonth(yearMonth);
        Instant start = period.minusMonths(1).atDay(26).atStartOfDay(SHANGHAI).toInstant();
        Instant end = period.atDay(26).atStartOfDay(SHANGHAI).toInstant();

        List<WarehouseMovement> movements = movementRepository.selectList(
                        Wrappers.<WarehouseMovement>lambdaQuery()
                                .eq(WarehouseMovement::getWarehouseId, wh)
                                .in(WarehouseMovement::getMovementType,
                                        MOVEMENT_OUTBOUND_SHIP, MOVEMENT_OUTBOUND_CANCEL)
                                .ge(WarehouseMovement::getCreatedAt, start)
                                .lt(WarehouseMovement::getCreatedAt, end)
                                .orderByAsc(WarehouseMovement::getCreatedAt)
                                .orderByAsc(WarehouseMovement::getMovementId))
                .stream()
                // 客情用水在月结里是独立列、不进上柜 ⇒ 发运/作废两侧必须同样剔除，否则明细合计偏
                .filter(m -> !WarehouseMonthlyCloseMath.REF_GUEST_WATER.equalsIgnoreCase(
                        m.getRefType() == null ? "" : m.getRefType().trim()))
                .toList();
        if (movements.isEmpty()) {
            return List.of();
        }

        Map<String, List<WarehouseOutboundLine>> lineByKey = outboundLineByMovement(movements);
        Map<String, RestockAcc> grouped = new TreeMap<>();
        Map<String, List<WarehouseMovement>> movementsByKey = new LinkedHashMap<>();
        for (WarehouseMovement movement : movements) {
            movementsByKey.computeIfAbsent(
                    lineKey(movement.getRefId(), movement.getSkuId(), movement.getBatchNo()),
                    key -> new ArrayList<>()).add(movement);
        }
        for (Map.Entry<String, List<WarehouseMovement>> entry : movementsByKey.entrySet()) {
            String key = entry.getKey();
            List<WarehouseMovement> keyMovements = entry.getValue();
            List<WarehouseOutboundLine> lines = lineByKey.getOrDefault(key, List.of());
            int totalShip = keyMovements.stream()
                    .filter(m -> MOVEMENT_OUTBOUND_SHIP.equals(m.getMovementType()))
                    .mapToInt(m -> Math.max(-m.getDeltaQty(), 0)).sum();
            int totalCancel = keyMovements.stream()
                    .filter(m -> MOVEMENT_OUTBOUND_CANCEL.equals(m.getMovementType()))
                    .mapToInt(m -> Math.max(m.getDeltaQty(), 0)).sum();
            Instant lastShippedAt = keyMovements.stream()
                    .filter(m -> MOVEMENT_OUTBOUND_SHIP.equals(m.getMovementType()))
                    .map(WarehouseMovement::getCreatedAt)
                    .filter(java.util.Objects::nonNull)
                    .max(Instant::compareTo).orElse(null);
            if (lines.isEmpty()) {
                // 历史/外部单据没有出库行：只按流水出账，归属留空，不猜设备。
                RestockAcc acc = grouped.computeIfAbsent(
                        "|" + keyMovements.get(0).getSkuId(), ignored -> new RestockAcc());
                acc.skuId = keyMovements.get(0).getSkuId();
                acc.qty += totalShip - totalCancel;
                addMovementMetadata(acc, keyMovements, lastShippedAt);
                continue;
            }
            lines.sort(java.util.Comparator.comparing(WarehouseOutboundLine::getLineId,
                    java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder())));
            Map<Long, Integer> lineIndexes = new HashMap<>();
            for (int i = 0; i < lines.size(); i++) {
                if (lines.get(i).getLineId() != null) {
                    lineIndexes.put(lines.get(i).getLineId(), i);
                }
            }
            int[] shipQtyByLine = new int[lines.size()];
            int[] cancelQtyByLine = new int[lines.size()];
            int matchedShip = 0;
            int matchedCancel = 0;
            for (WarehouseMovement movement : keyMovements) {
                Integer index = movement.getOutboundLineId() == null
                        ? null : lineIndexes.get(movement.getOutboundLineId());
                if (index == null) {
                    continue;
                }
                if (MOVEMENT_OUTBOUND_SHIP.equals(movement.getMovementType())) {
                    int qty = Math.max(-movement.getDeltaQty(), 0);
                    shipQtyByLine[index] += qty;
                    matchedShip += qty;
                } else if (MOVEMENT_OUTBOUND_CANCEL.equals(movement.getMovementType())) {
                    int qty = Math.max(movement.getDeltaQty(), 0);
                    cancelQtyByLine[index] += qty;
                    matchedCancel += qty;
                }
            }
            // 无行身份的流水只能按原行集兜底；当前行可能已在后续账期作废，不能据此抹掉历史发运。
            int[] shipFallback = apportionByRemainingCapacity(
                    totalShip - matchedShip, lines, shipQtyByLine);
            for (int i = 0; i < shipFallback.length; i++) {
                shipQtyByLine[i] += shipFallback[i];
            }
            List<WarehouseOutboundLine> cancelLines = lines.stream()
                    .filter(line -> "CANCELLED".equals(line.getHandoverStatus()))
                    .toList();
            if (cancelLines.isEmpty()) {
                cancelLines = lines;
            }
            int[] matchedCancelByTarget = cancelLines.stream()
                    .mapToInt(line -> cancelQtyByLine[lines.indexOf(line)])
                    .toArray();
            int[] cancelFallback = apportionByRemainingCapacity(
                    totalCancel - matchedCancel, cancelLines, matchedCancelByTarget);
            for (int i = 0; i < cancelFallback.length; i++) {
                cancelQtyByLine[lines.indexOf(cancelLines.get(i))] += cancelFallback[i];
            }
            for (int i = 0; i < lines.size(); i++) {
                WarehouseOutboundLine line = lines.get(i);
                boolean cancelled = "CANCELLED".equals(line.getHandoverStatus());
                int shipQty = shipQtyByLine[i];
                int cancelQty = cancelQtyByLine[i];
                if (shipQty == 0 && cancelQty == 0) {
                    continue;
                }
                int netQty = shipQty - cancelQty;
                int lineRemainder = Math.min(Math.max(0, line.getRemainderQty()),
                        Math.max(0, line.getQuantity()));
                // 作废反向冲销同一行的领而未上；全量作废时 remainder 归 0。
                int remainder = cancelled || netQty == 0 ? 0
                        : (int) Math.signum(netQty) * Math.min(lineRemainder, Math.abs(netQty));
                String deviceId = blankToNull(line.getDeviceId());
                RestockAcc acc = grouped.computeIfAbsent(
                        (deviceId == null ? "" : deviceId) + "|" + line.getSkuId(),
                        ignored -> new RestockAcc());
                acc.deviceId = deviceId;
                acc.skuId = line.getSkuId();
                acc.qty += netQty;
                acc.remainderQty += remainder;
                addMovementMetadata(acc, keyMovements, shipQty > 0 ? lastShippedAt : null);
            }
        }

        Map<String, String> deviceNames = deviceNames(grouped.values());
        Map<String, SkuCatalog> catalog = catalogBySku(grouped.values().stream()
                .map(a -> a.skuId).distinct().sorted().toList());

        List<WarehouseMonthlyCloseRestockLineDto> rows = new ArrayList<>();
        for (RestockAcc acc : grouped.values()) {
            SkuCatalog sku = catalog.get(acc.skuId);
            rows.add(new WarehouseMonthlyCloseRestockLineDto(
                    acc.deviceId,
                    acc.deviceId == null ? null
                            : deviceNames.getOrDefault(acc.deviceId, acc.deviceId),
                    acc.skuId,
                    skuName(sku, acc.skuId),
                    sku == null ? null : blankToNull(sku.getBarcode()),
                    acc.qty,
                    acc.qty - acc.remainderQty,
                    acc.remainderQty,
                    String.join("、", acc.outboundIds),
                    acc.lastShippedAt == null ? null : STAMP_FMT.format(acc.lastShippedAt)
            ));
        }
        return rows;
    }

    /** 流水 → 出库行：按 {@code (outboundId, skuId, batchNo)} 回查，用于取柜机归属与领而未上差额（发运/作废同键）。 */
    private Map<String, List<WarehouseOutboundLine>> outboundLineByMovement(List<WarehouseMovement> movements) {
        Set<Long> outboundIds = new LinkedHashSet<>();
        for (WarehouseMovement m : movements) {
            String ref = blankToNull(m.getRefId());
            if (ref == null) {
                continue;
            }
            try {
                outboundIds.add(Long.parseLong(ref));
            } catch (NumberFormatException ignored) {
                // 非数字 refId（历史/外部单据）不参与柜机回填，明细仍按流水出账，归属留空
            }
        }
        if (outboundIds.isEmpty()) {
            return new java.util.HashMap<>();
        }
        Map<String, List<WarehouseOutboundLine>> byLine = new HashMap<>();
        for (WarehouseOutboundLine line : outboundLineMapper.selectList(
                Wrappers.<WarehouseOutboundLine>lambdaQuery()
                        .in(WarehouseOutboundLine::getOutboundId, outboundIds))) {
            byLine.computeIfAbsent(
                    lineKey(String.valueOf(line.getOutboundId()), line.getSkuId(), line.getBatchNo()),
                    key -> new ArrayList<>()).add(line);
        }
        return byLine;
    }

    /** 最大余数法按出库行剩余容量分摊；同余数按行顺序，超过剩余容量时 fail-closed。 */
    private static int[] apportionByRemainingCapacity(int total, List<WarehouseOutboundLine> lines,
                                                       int[] matchedQtyByLine) {
        int[] result = new int[lines.size()];
        if (total <= 0 || lines.isEmpty()) {
            return result;
        }
        long[] weights = new long[lines.size()];
        long weightSum = 0;
        for (int i = 0; i < lines.size(); i++) {
            weights[i] = Math.max(0, lines.get(i).getQuantity() - matchedQtyByLine[i]);
            weightSum += weights[i];
        }
        boolean allOriginalQuantitiesZero = lines.stream()
                .allMatch(line -> line.getQuantity() <= 0);
        if (weightSum == 0 && allOriginalQuantitiesZero) {
            java.util.Arrays.fill(weights, 1L);
            weightSum = lines.size();
        } else if (total > weightSum) {
            // 2026-12-02（外部审查）：异常必须带出库行明细（outboundId/sku/剩余量），
            // 否则历史脏数据触发 fail-closed 时无法定位是哪期哪张出库单
            String detail = java.util.stream.IntStream.range(0, lines.size())
                    .mapToObj(i -> "lineId=" + lines.get(i).getLineId()
                            + ",outboundId=" + lines.get(i).getOutboundId()
                            + ",sku=" + lines.get(i).getSkuId()
                            + ",剩余=" + weights[i])
                    .collect(java.util.stream.Collectors.joining("; "));
            throw new IllegalStateException("月结上柜明细分摊超过出库行剩余数量：待分摊=" + total
                    + "，行明细[" + detail + "]");
        }
        long allocated = 0;
        long[] remainders = new long[lines.size()];
        for (int i = 0; i < lines.size(); i++) {
            long numerator = (long) total * weights[i];
            result[i] = (int) (numerator / weightSum);
            remainders[i] = numerator % weightSum;
            allocated += result[i];
        }
        int left = total - (int) allocated;
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) order.add(i);
        order.sort(java.util.Comparator.<Integer>comparingLong(i -> remainders[i]).reversed()
                .thenComparingInt(i -> i));
        for (int i = 0; i < left; i++) {
            result[order.get(i)]++;
        }
        return result;
    }

    private static void addMovementMetadata(RestockAcc acc, List<WarehouseMovement> movements,
                                            Instant lastShippedAt) {
        for (WarehouseMovement movement : movements) {
            String refId = blankToNull(movement.getRefId());
            if (refId != null) {
                acc.outboundIds.add(refId);
            }
        }
        if (lastShippedAt != null && (acc.lastShippedAt == null || lastShippedAt.isAfter(acc.lastShippedAt))) {
            acc.lastShippedAt = lastShippedAt;
        }
    }

    private Map<String, String> deviceNames(Iterable<RestockAcc> accs) {
        List<String> ids = new ArrayList<>();
        for (RestockAcc acc : accs) {
            if (acc.deviceId != null && !ids.contains(acc.deviceId)) {
                ids.add(acc.deviceId);
            }
        }
        if (ids.isEmpty()) {
            return new java.util.HashMap<>();
        }
        Map<String, String> names = new HashMap<>();
        for (DeviceInfo device : deviceMapper.selectBatchIds(ids)) {
            names.put(device.getDeviceId(),
                    device.getDeviceName() == null || device.getDeviceName().isBlank()
                            ? device.getDeviceId() : device.getDeviceName());
        }
        return names;
    }

    private static String lineKey(String outboundId, String skuId, String batchNo) {
        return blankToNull(outboundId) + "|" + blankToNull(skuId) + "|"
                + (batchNo == null ? "" : batchNo.trim());
    }

    private static final class RestockAcc {
        private String deviceId;
        private String skuId;
        /** 领货净额：发运为正、作废为负。 */
        private int qty;
        /** 领而未上（CB-074）：本账期该柜×商品出库行上未结的差额合计（作废同额回退）。 */
        private int remainderQty;
        private final Set<String> outboundIds = new LinkedHashSet<>();
        private Instant lastShippedAt;
    }

    /** 上一账期月结单的实盘列（APPROVED/DRAFT 均可——期初结转要的是「上一期期末数」；
     *  VOIDED 是人工判定作废的单，其数绝不能再作期初且标 PERIOD_CLOSE 可信）。 */
    private Map<String, Integer> prevSheetCounted(String warehouseId, YearMonth period) {
        WarehouseMonthlyCloseSheet prev = sheetMapper.selectOne(Wrappers
                .<WarehouseMonthlyCloseSheet>lambdaQuery()
                .eq(WarehouseMonthlyCloseSheet::getWarehouseId, warehouseId)
                .eq(WarehouseMonthlyCloseSheet::getYearMonth, period.minusMonths(1).toString())
                .in(WarehouseMonthlyCloseSheet::getStatus,
                        WarehouseMonthlyCloseSheet.STATUS_DRAFT,
                        WarehouseMonthlyCloseSheet.STATUS_APPROVED));
        if (prev == null) {
            return new java.util.HashMap<>();
        }
        Map<String, Integer> counted = new HashMap<>();
        for (WarehouseMonthlyCloseLine line : lineMapper.selectList(Wrappers
                .<WarehouseMonthlyCloseLine>lambdaQuery()
                .eq(WarehouseMonthlyCloseLine::getCloseId, prev.getCloseId()))) {
            if (line.getSkuId() != null && line.getCountedQty() != null) {
                counted.put(line.getSkuId().trim(), line.getCountedQty());
            }
        }
        return counted;
    }

    /**
     * 外部导入盘点流水（{@code WAREHOUSE_STOCKTAKE}）：仓×SKU 聚合 qty。
     * 导入口径：N 期末盘点所属月份填<b>下一账期</b>——所以本期期末盘点在 {@code nextLabel}，
     * 本期期初（=上期末盘点）在 {@code periodLabel}。
     */
    private Map<String, Integer> flowStocktakeBySku(String periodLabel, String warehouseId) {
        return flowBySku(periodLabel, warehouseId, ExternalImportTemplate.OP_WAREHOUSE_STOCKTAKE);
    }

    private Map<String, Integer> flowBySku(String periodLabel, String warehouseId, String opType) {
        List<ExternalChannelFlow> flows = flowMapper.selectList(Wrappers.<ExternalChannelFlow>lambdaQuery()
                .eq(ExternalChannelFlow::getPeriodLabel, periodLabel)
                .eq(ExternalChannelFlow::getWarehouseId, warehouseId)
                .eq(ExternalChannelFlow::getOpType, opType));
        if (flows.isEmpty()) {
            return new java.util.HashMap<>();
        }
        Map<String, Integer> bySku = new HashMap<>();
        for (ExternalChannelFlow flow : flows) {
            if (flow.getSkuId() == null || flow.getSkuId().isBlank()) {
                continue;
            }
            bySku.merge(flow.getSkuId().trim(), Math.max(flow.getQty(), 0), Integer::sum);
        }
        return bySku;
    }

    /** 仓库报损核销按 reasonCategory 归集（quantity 汇总；createdAt 在账期内）。 */
    private Map<String, Integer> writeOffBySku(String warehouseId, Instant start, Instant end,
                                               String reasonCategory) {
        List<InventoryWriteOff> rows = writeOffMapper.selectList(Wrappers.<InventoryWriteOff>lambdaQuery()
                .eq(InventoryWriteOff::getWarehouseId, warehouseId)
                .eq(InventoryWriteOff::getReasonCategory, reasonCategory)
                .ge(InventoryWriteOff::getCreatedAt, start)
                .lt(InventoryWriteOff::getCreatedAt, end));
        if (rows.isEmpty()) {
            return new java.util.HashMap<>();
        }
        Map<String, Integer> bySku = new HashMap<>();
        for (InventoryWriteOff row : rows) {
            if (row.getSkuId() == null || row.getSkuId().isBlank()) {
                continue;
            }
            bySku.merge(row.getSkuId().trim(), Math.max(row.getQuantity(), 0), Integer::sum);
        }
        return bySku;
    }

    private Map<String, Integer> countedBySku(String warehouseId, Instant start, Instant end) {
        List<WarehouseStocktake> done = stocktakeRepository.selectList(Wrappers.<WarehouseStocktake>lambdaQuery()
                .eq(WarehouseStocktake::getWarehouseId, warehouseId)
                .in(WarehouseStocktake::getStatus, List.of("COMPLETED", "ADJUSTED"))
                .ge(WarehouseStocktake::getCompletedAt, start)
                .lt(WarehouseStocktake::getCompletedAt, end)
                .orderByDesc(WarehouseStocktake::getCompletedAt)
                .orderByDesc(WarehouseStocktake::getStocktakeId));
        if (done.isEmpty()) {
            return new java.util.HashMap<>();
        }
        Map<String, Integer> counted = new HashMap<>();
        for (WarehouseStocktakeLine line : stocktakeLineRepository.findByStocktakeIdOrderByLineIdAsc(
                done.get(0).getStocktakeId())) {
            if (line.getSkuId() == null || line.getCountedQty() == null) {
                continue;
            }
            counted.merge(line.getSkuId().trim(), line.getCountedQty(), Integer::sum);
        }
        return counted;
    }

    /**
     * 一次批量取目录：月结一行要读名称/条码/单价三个字段，逐字段 {@code findById} 会把每行
     * 两次查询涨到三次，改成按行集一次 {@code selectBatchIds}。
     */
    private Map<String, SkuCatalog> catalogBySku(List<String> skuIds) {
        if (skuIds.isEmpty()) {
            return new java.util.HashMap<>();
        }
        Map<String, SkuCatalog> byId = new HashMap<>();
        for (SkuCatalog sku : skuCatalogRepository.selectBatchIds(skuIds)) {
            byId.put(sku.getSkuId(), sku);
        }
        return byId;
    }

    private static String skuName(SkuCatalog sku, String skuId) {
        return sku == null || sku.getSkuName() == null || sku.getSkuName().isBlank()
                ? skuId : sku.getSkuName();
    }

    /** 单价快照 = 每支成本（目录每件价 ÷ 件装数；未配置 → null，行级留空）。 */
    private static Long unitPriceCents(SkuCatalog sku) {
        if (sku == null) {
            return null;
        }
        Integer perPiece = sku.unitCostPerPieceCents();
        if (perPiece == null || perPiece <= 0) {
            return null;
        }
        return perPiece.longValue();
    }

    /** 分仓主责人姓名；未绑定或查不到时 null（前端留空，不显示「未知」）。 */
    private String managerUserName(Long managerUserId) {
        if (managerUserId == null) {
            return null;
        }
        return userMapper.findById(managerUserId)
                .map(UserInfo::getName)
                .filter(n -> n != null && !n.isBlank())
                .orElse(null);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    static YearMonth parseYearMonth(String yearMonth) {
        if (yearMonth == null || yearMonth.isBlank()) {
            return YearMonth.now(SHANGHAI);
        }
        try {
            return YearMonth.parse(yearMonth.trim());
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "月份格式须为 YYYY-MM");
        }
    }
}
