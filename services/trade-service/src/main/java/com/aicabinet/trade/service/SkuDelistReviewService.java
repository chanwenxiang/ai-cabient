package com.aicabinet.trade.service;

import com.aicabinet.common.dto.SkuDelistReviewDto;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.trade.domain.DeviceSkuInventory;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.domain.SkuDelistReview;
import com.aicabinet.trade.mapper.CabinetOrderLineMapper;
import com.aicabinet.trade.mapper.DeviceSkuInventoryMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.aicabinet.trade.mapper.SkuDelistReviewMapper;
import com.aicabinet.trade.support.SkuOnShelf;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 选品淘汰闭环：SKU 动销诊断（销量/营收/库存天数）→ 运营评审（淘汰/保留/替换）→ 下架动作。
 */
@Service
public class SkuDelistReviewService {
    static final String REVIEW_BATCH_LOCK_KEY = "sku:delist-review:batch";

    private static final Logger log = LoggerFactory.getLogger(SkuDelistReviewService.class);
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final CabinetOrderLineMapper lineRepository;
    private final DeviceSkuInventoryMapper inventoryRepository;
    private final SkuCatalogMapper skuCatalogRepository;
    private final SkuDelistReviewMapper reviewRepository;
    private final InventoryLotService inventoryLotService;
    private final DistributedLockService distributedLockService;
    private final AdminAuditService auditService;
    /** 经 Spring 代理调用本类 @Transactional 方法，避免自调用失效。 */
    private final SkuDelistReviewService self;

    public SkuDelistReviewService(CabinetOrderLineMapper lineRepository,
                                  DeviceSkuInventoryMapper inventoryRepository,
                                  SkuCatalogMapper skuCatalogRepository,
                                  SkuDelistReviewMapper reviewRepository,
                                  InventoryLotService inventoryLotService,
                                  DistributedLockService distributedLockService,
                                  AdminAuditService auditService,
                                  @Lazy SkuDelistReviewService self) {
        this.lineRepository = lineRepository;
        this.inventoryRepository = inventoryRepository;
        this.skuCatalogRepository = skuCatalogRepository;
        this.reviewRepository = reviewRepository;
        this.inventoryLotService = inventoryLotService;
        this.distributedLockService = distributedLockService;
        this.auditService = auditService;
        this.self = self;
    }

    /** 基于近 N 天订单生成/刷新全量 SKU 评审行。 */
    @Transactional
    public List<SkuDelistReviewDto> runReview(Long operatorId, int days) {
        // 🔴 定时任务（SkuReviewScheduler）没有登录人，传 null；而审计行 operator_id 是 NOT NULL + FK(user_info)，
        // 直接透传会让整轮事务回滚、选品复核一行都不落库。归一到系统操作人（0）与其余系统写入同口径。
        long actor = operatorId == null ? SystemConfigService.SYSTEM_OPERATOR_ID : operatorId;
        if (!distributedLockService.tryLock(REVIEW_BATCH_LOCK_KEY, 120, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "选品评审刷新中，请稍后重试");
        }
        try {
            List<SkuDelistReviewDto> rows = doRunReview(days);
            auditService.appendLog(actor, "SKU_DELIST_REVIEW_RUN", "SKU_DELIST_REVIEW", "-",
                    "days=" + days + ",rows=" + rows.size());
            return rows;
        } finally {
            distributedLockService.unlock(REVIEW_BATCH_LOCK_KEY);
        }
    }

    private List<SkuDelistReviewDto> doRunReview(int days) {
        int window = Math.min(Math.max(days, 7), 90);
        Instant since = LocalDate.now(ZONE).minusDays(window - 1L).atStartOfDay(ZONE).toInstant();
        Map<String, long[]> sales = loadSalesBySku(since);
        Map<String, Long> stock = loadStockBySku();
        Map<String, SkuCatalog> skus = skuCatalogRepository.findAllByOrderBySkuIdAsc().stream()
                .collect(LinkedHashMap::new, (m, s) -> m.put(s.getSkuId(), s), LinkedHashMap::putAll);
        for (SkuCatalog sku : skus.values()) {
            // 已下架（INACTIVE）/禁售（DISABLED）SKU 不再进诊断：停售商品继续出「无销量」
            // 建议是噪音（2026-10-21 用户拍板下架口径，禁售同理且更强）
            if (sku == null || sku.getSkuId() == null || sku.getSkuId().isBlank()
                    || SkuOnShelf.isDelisted(sku)
                    || "DISABLED".equalsIgnoreCase(sku.getStatus())) {
                continue;
            }
            upsertSkuReview(sku, sales, stock, window);
        }
        log.info("sku review refreshed window={}d skus={}", window, skus.size());
        return self.list();
    }

    private Map<String, long[]> loadSalesBySku(Instant since) {
        Map<String, long[]> sales = new HashMap<>();
        // 销量/原价营收只计可结算状态（PAID/COMPLETED/PARTIAL_REFUNDED，与结算同源）：
        // 旧 skuBreakdownSince 无状态过滤，未支付/取消/全额退款单也算销量，
        // 滞销商品会被假销量抬成「正常」、库存天数随之失真。
        for (Object[] row : lineRepository.skuBreakdownSinceCountable(
                since, CommissionBaseCalc.COUNTABLE_STATUSES)) {
            if (row == null || row.length < 4 || row[0] == null) {
                continue;
            }
            String skuId = String.valueOf(row[0]);
            long qty = num(row[2]);
            long revenue = num(row[3]);
            sales.merge(skuId, new long[]{qty, revenue}, (a, b) -> new long[]{a[0] + b[0], a[1] + b[1]});
        }
        return sales;
    }

    /** 库存聚合页大小：逐页游标读取全量，不再 findAllLimit(5000) 静默截断尾部柜机。 */
    static final int STOCK_PAGE_SIZE = 1000;

    private Map<String, Long> loadStockBySku() {
        Map<String, Long> stock = new HashMap<>();
        Map<String, Boolean> ledgerByDevice = new HashMap<>();
        Map<String, Map<String, Integer>> sellableByDevice = new HashMap<>();
        String lastDeviceId = null;
        String lastSkuId = null;
        while (true) {
            List<DeviceSkuInventory> page =
                    inventoryRepository.findAllAfter(lastDeviceId, lastSkuId, STOCK_PAGE_SIZE);
            if (page == null || page.isEmpty()) {
                break;
            }
            for (DeviceSkuInventory inv : page) {
                if (inv == null || inv.getSkuId() == null || inv.getDeviceId() == null) {
                    // 游标键缺失无法可靠续页：宁可整轮失败也不能静默漏算库存
                    throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                            "库存数据不完整（deviceId/skuId 为空），选品诊断已中止");
                }
                String deviceId = inv.getDeviceId();
                boolean ledger = ledgerByDevice.computeIfAbsent(deviceId, inventoryLotService::deviceUsesLotLedger);
                int qty = ledger
                        ? sellableByDevice.computeIfAbsent(deviceId, inventoryLotService::sellableQtyBySku)
                        .getOrDefault(inv.getSkuId(), 0)
                        : inv.getQuantity();
                // 账面负数是库存异常，不是「负库存天数」：钳到 0 并留痕，异常本身走库存对账面
                if (qty < 0) {
                    log.warn("sku review stock negative device={} sku={} qty={}",
                            deviceId, inv.getSkuId(), qty);
                    qty = 0;
                }
                stock.merge(inv.getSkuId(), (long) qty, Long::sum);
            }
            if (page.size() < STOCK_PAGE_SIZE) {
                break;
            }
            DeviceSkuInventory last = page.get(page.size() - 1);
            lastDeviceId = last.getDeviceId();
            lastSkuId = last.getSkuId();
        }
        return stock;
    }

    private void upsertSkuReview(SkuCatalog sku, Map<String, long[]> sales, Map<String, Long> stock, int window) {
        if (sku == null || sku.getSkuId() == null || sku.getSkuId().isBlank()) {
            return;
        }
        long[] s = sales.getOrDefault(sku.getSkuId(), new long[]{0L, 0L});
        long qty = s[0];
        long revenue = s[1];
        long curStock = stock.getOrDefault(sku.getSkuId(), 0L);
        double avgDaily = window <= 0 ? 0d : (double) qty / window;
        Integer stockDays = resolveStockDays(avgDaily, curStock);
        SkuDelistReview review = reviewRepository.findBySkuId(sku.getSkuId())
                .orElseGet(() -> {
                    SkuDelistReview r = new SkuDelistReview();
                    r.setSkuId(sku.getSkuId());
                    r.setReviewStatus("PENDING");
                    r.setCreatedAt(Instant.now());
                    return r;
                });
        review.setPerformanceLevel(performanceLevel(qty, avgDaily));
        review.setSalesQty((int) Math.min(qty, Integer.MAX_VALUE));
        review.setRevenueCents(revenue);
        review.setStockDays(stockDays);
        review.setUpdatedAt(Instant.now());
        if (review.getReviewStatus() == null || review.getReviewStatus().isBlank()) {
            review.setReviewStatus("PENDING");
        }
        // 商品已重新上架（本方法只处理在售 SKU）但评审还停在 DELISTED：新一轮诊断
        // 必须重置为待评审并清旧决策，否则该行永远 409、采购建议永远排除它。
        boolean resetDelisted = "DELISTED".equalsIgnoreCase(review.getReviewStatus());
        if (resetDelisted) {
            review.setReviewStatus("PENDING");
            review.setActionType(null);
            review.setReason(null);
            review.setReplaceSkuId(null);
            review.setReviewedBy(null);
            review.setReviewedAt(null);
        }
        if (review.getId() == null) {
            reviewRepository.insert(review);
        } else {
            reviewRepository.updateById(review);
            if (resetDelisted) {
                // updateById 跳 null，旧决策字段须显式清列才真落库
                reviewRepository.update(null,
                        com.baomidou.mybatisplus.core.toolkit.Wrappers.<SkuDelistReview>lambdaUpdate()
                                .eq(SkuDelistReview::getId, review.getId())
                                .set(SkuDelistReview::getActionType, null)
                                .set(SkuDelistReview::getReason, null)
                                .set(SkuDelistReview::getReplaceSkuId, null)
                                .set(SkuDelistReview::getReviewedBy, null)
                                .set(SkuDelistReview::getReviewedAt, null));
            }
        }
    }

    private static Integer resolveStockDays(double avgDaily, long curStock) {
        // 勿写 ?: 混用 int / Integer：无销量有库存时第二支为 null，外层会按 int 拆箱 NPE（BUG-011）
        if (avgDaily > 0) {
            return (int) Math.round(curStock / avgDaily);
        }
        if (curStock > 0) {
            return null;
        }
        return 0;
    }

    @Transactional(readOnly = true)
    public List<SkuDelistReviewDto> list() {
        Map<String, SkuCatalog> skus = skuCatalogRepository.findAllByOrderBySkuIdAsc().stream()
                .collect(LinkedHashMap::new, (m, s) -> m.put(s.getSkuId(), s), LinkedHashMap::putAll);
        return reviewRepository.findAll().stream()
                // 已下架/禁售 SKU 不出现在诊断列表（与 searchPage 口径一致）；
                // 商品已删（孤儿评审行）同样不出现——此前 sku==null 被放行，
                // 列表里会出现查不到商品、点了必 404 的行。
                .filter(r -> {
                    SkuCatalog sku = skus.get(r.getSkuId());
                    return sku != null && !SkuOnShelf.isDelisted(sku)
                            && !"DISABLED".equalsIgnoreCase(sku.getStatus());
                })
                .map(r -> toDto(r, skus.get(r.getSkuId()), skus))
                .toList();
    }

    @Transactional(readOnly = true)
    public PageResult<SkuDelistReviewDto> listPage(int page, int size) {
        return listPage(page, size, null, null);
    }

    /** status 非法值 400 fail-closed；keyword 服务端真筛选（此前前端拉全量过滤）。 */
    @Transactional(readOnly = true)
    public PageResult<SkuDelistReviewDto> listPage(int page, int size, String status, String keyword) {
        String st = status == null || status.isBlank() ? null : status.trim().toUpperCase();
        if (st != null && !List.of("PENDING", "RECOMMEND_DELIST", "DELISTED", "KEPT").contains(st)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "非法 status：" + st);
        }
        int p = Math.max(page, 0);
        int s = Math.min(Math.max(size, 1), 100);
        Page<SkuDelistReview> result = reviewRepository.searchPage(p, s, st, keyword); 
        Map<String, SkuCatalog> skus = skuCatalogRepository.findAllByOrderBySkuIdAsc().stream()
                .collect(LinkedHashMap::new, (m, e) -> m.put(e.getSkuId(), e), LinkedHashMap::putAll);
        List<SkuDelistReviewDto> items = result.getRecords().stream()
                .map(r -> toDto(r, skus.get(r.getSkuId()), skus))
                .toList();
        return new PageResult<>(items, p, s, result.getTotal());
    }

    /**
     * 评审动作：RECOMMEND_DELIST 建议下架 / DELIST 确认下架（改商品状态）/ KEEP 保留。
     */
    @Transactional
    public SkuDelistReviewDto decide(String skuId, String action, String reason, String replaceSkuId, Long operatorId) {
        return runWithSkuReviewLock(skuId, () -> doDecide(skuId, action, reason, replaceSkuId, operatorId));
    }

    private SkuDelistReviewDto doDecide(String skuId, String action, String reason, String replaceSkuId, Long operatorId) {
        String act = action == null ? "" : action.trim().toUpperCase();
        if (!List.of("RECOMMEND_DELIST", "DELIST", "KEEP").contains(act)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不支持的评审动作");
        }
        if (operatorId == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "评审动作需要登录操作人");
        }
        SkuDelistReview review = reviewRepository.findBySkuIdForUpdate(skuId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "该商品暂无诊断记录"));
        SkuCatalog sku = skuCatalogRepository.findById(skuId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "商品不存在"));
        boolean stopped = SkuOnShelf.isDelisted(sku)
                || "DISABLED".equalsIgnoreCase(sku.getStatus());
        // 状态机守卫：已下架评审行不能再被「保留/建议」改写——商品并不会因此重新上架，
        // 只会留下一条与档案态矛盾的 KEPT 记录并继续影响采购建议排除口径。
        // 要恢复销售先在商品管理重新上架，再运行诊断生成新一轮评审。
        if ("DELISTED".equalsIgnoreCase(review.getReviewStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该商品已确认下架；如需恢复销售，请先在商品管理重新上架后重新运行诊断");
        }
        if (stopped && !"DELIST".equals(act)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该商品已停售，不能做保留/建议下架评审");
        }
        String trimmedReason = reason == null ? null : reason.trim();
        if (trimmedReason != null && trimmedReason.length() > 500) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "评审原因不能超过 500 字");
        }
        String trimmedReplace = replaceSkuId == null || replaceSkuId.isBlank()
                ? null : replaceSkuId.trim();
        if (!"DELIST".equals(act)) {
            // 替换 SKU 只在确认下架时有意义，其余动作不留残值误导采购/运营
            trimmedReplace = null;
        } else if (trimmedReplace != null) {
            final String replaceId = trimmedReplace;
            if (replaceId.equals(skuId)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "替换 SKU 不能是商品本身");
            }
            SkuCatalog replaceSku = skuCatalogRepository.findById(replaceId)
                    .orElseThrow(() -> new ResponseStatusException(
                            HttpStatus.BAD_REQUEST, "替换 SKU 不存在：" + replaceId));
            if (!SkuOnShelf.isOnShelf(replaceSku)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "替换 SKU 不是在售商品：" + trimmedReplace);
            }
        }
        review.setActionType(act);
        review.setReason(trimmedReason == null || trimmedReason.isEmpty() ? null : trimmedReason);
        review.setReplaceSkuId(trimmedReplace);
        review.setReviewedBy(operatorId);
        review.setReviewedAt(Instant.now());
        review.setUpdatedAt(Instant.now());
        if ("DELIST".equals(act)) {
            review.setReviewStatus("DELISTED");
            // 禁售（DISABLED）强于下架：确认下架不得把禁售降级成普通下架，
            // 否则后续批量上架会把本应禁售的商品恢复销售。
            if (!"DISABLED".equalsIgnoreCase(sku.getStatus())) {
                sku.setStatus("INACTIVE");
                // 同 OpsCatalogAdminService.applySkuRequest：评审下架也只改档案，账面留着（货仍在柜里）。
                skuCatalogRepository.save(sku);
            }
        } else if ("KEEP".equals(act)) {
            review.setReviewStatus("KEPT");
        } else {
            review.setReviewStatus("RECOMMEND_DELIST");
        }
        reviewRepository.save(review);
        if (review.getReason() == null || review.getReplaceSkuId() == null) {
            // save=updateById 跳 null：本次决策没带原因/替换 SKU 时，旧值必须显式清列，
            // 否则列表/导出还会显示上一轮决策的原因与替换建议。
            var clear = com.baomidou.mybatisplus.core.toolkit.Wrappers.<SkuDelistReview>lambdaUpdate()
                    .eq(SkuDelistReview::getId, review.getId());
            if (review.getReason() == null) {
                clear.set(SkuDelistReview::getReason, null);
            }
            if (review.getReplaceSkuId() == null) {
                clear.set(SkuDelistReview::getReplaceSkuId, null);
            }
            reviewRepository.update(null, clear);
        }

        Map<String, SkuCatalog> skus = skuCatalogRepository.findAllByOrderBySkuIdAsc().stream()
                .collect(LinkedHashMap::new, (m, s) -> m.put(s.getSkuId(), s), LinkedHashMap::putAll);
        auditService.appendLog(operatorId, "SKU_DELIST_DECIDE", "SKU", skuId,
                "action=" + act + ",status=" + review.getReviewStatus()
                        + ",replaceSkuId=" + trimmedReplace + ",reason=" + trimmedReason);
        return toDto(review, skus.get(skuId), skus);
    }

    private static String performanceLevel(long qty, double avgDaily) {
        if (qty <= 0) {
            return "NO_SALES";
        }
        if (avgDaily >= 1.0) {
            return "BEST_SELLER";
        }
        if (avgDaily >= 0.2) {
            return "NORMAL";
        }
        return "SLOW_MOVER";
    }

    private SkuDelistReviewDto toDto(SkuDelistReview r, SkuCatalog sku, Map<String, SkuCatalog> skus) {
        String skuName = sku != null ? sku.getSkuName() : r.getSkuId();
        String category = sku != null ? sku.getCategory() : null;
        String replaceName = null;
        if (r.getReplaceSkuId() != null) {
            SkuCatalog replaceSku = skus.get(r.getReplaceSkuId());
            replaceName = replaceSku != null ? replaceSku.getSkuName() : r.getReplaceSkuId();
        }
        return new SkuDelistReviewDto(
                r.getId(),
                r.getSkuId(),
                skuName,
                category,
                r.getReviewStatus(),
                r.getPerformanceLevel(),
                r.getSalesQty() == null ? 0 : r.getSalesQty(),
                r.getRevenueCents() == null ? 0L : r.getRevenueCents(),
                r.getStockDays(),
                r.getActionType(),
                r.getReason(),
                r.getReplaceSkuId(),
                replaceName,
                r.getReviewedBy(),
                r.getReviewedAt(),
                r.getCreatedAt(),
                r.getUpdatedAt()
        );
    }

    private static long num(Object v) {
        if (v == null) {
            return 0L;
        }
        if (v instanceof Number n) {
            return n.longValue();
        }
        try {
            return new BigDecimal(String.valueOf(v)).longValue();
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    static String skuReviewLockKey(String skuId) {
        return "sku:delist-review:" + skuId;
    }

    private <T> T runWithSkuReviewLock(String skuId, java.util.function.Supplier<T> action) {
        if (!distributedLockService.tryLock(skuReviewLockKey(skuId), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "选品评审处理中，请稍后重试");
        }
        try {
            return action.get();
        } finally {
            distributedLockService.unlock(skuReviewLockKey(skuId));
        }
    }
}
