package com.aicabinet.trade.service;

import com.aicabinet.trade.recognition.RecognizedItem;
import com.aicabinet.trade.recognition.RecognitionOutcome;
import com.aicabinet.trade.domain.DeviceSkuInventory;
import com.aicabinet.trade.domain.DeviceSkuInventoryId;
import com.aicabinet.trade.mapper.DeviceSkuInventoryMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
public class InventoryService {
    private static final String ORDER = "ORDER";


    private static final Logger log = LoggerFactory.getLogger(InventoryService.class);
    /** 单柜库存扣减锁租约（秒） */
    private static final long INV_LOCK_LEASE_SECONDS = 30;
    private static final long INV_LOCK_WAIT_SECONDS = 5;

    private final DeviceSkuInventoryMapper inventoryRepository;
    private final InventoryLotService inventoryLotService;
    private final DeviceSlotService deviceSlotService;
    private final DeviceValidationService deviceValidationService;
    private final DistributedLockService lockService;
    /** 经 Spring 代理调用本类 @Transactional 方法，避免自调用失效。 */
    private final InventoryService self;
    /** 回库被原扣减上限钳制时写异常留痕（@Lazy 防与异常中心/结算链路循环依赖）。 */
    private final OpsExceptionService opsExceptionService;
    /** V613 扣减不足 409 漂移信号（setter 注入，避免改构造签名波及存量单测）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private DriftSignalRecorderService driftSignalRecorder;

    public InventoryService(DeviceSkuInventoryMapper inventoryRepository,
                            InventoryLotService inventoryLotService,
                            DeviceSlotService deviceSlotService,
                            DeviceValidationService deviceValidationService,
                            DistributedLockService lockService, @Lazy InventoryService self,
                            @Lazy OpsExceptionService opsExceptionService) {
        this.inventoryRepository = inventoryRepository;
        this.inventoryLotService = inventoryLotService;
        this.deviceSlotService = deviceSlotService;
        this.deviceValidationService = deviceValidationService;
        this.lockService = lockService;
        this.self = self;
        this.opsExceptionService = opsExceptionService;
    }

    /** 扣减库存，有批次时 FEFO；返回 skuId -> 主批次号。 */
    @Transactional
    public Map<String, String> deductForOrder(String deviceId, List<RecognizedItem> items) {
        return self.deductForOrder(deviceId, items, null);
    }

    @Transactional
    public Map<String, String> deductForOrder(String deviceId, List<RecognizedItem> items,
                                              String refId) {
        return runWithDeviceLock(deviceId, () -> doDeductForOrder(deviceId, items, refId));
    }

    /**
     * R21-3（四端审计 2026-11-12）：解锁必须晚于事务提交。此前锁在本类各 @Transactional
     * 方法体内 try/finally 释放——结算/退款调用方以 REQUIRED 传播进来的常态下，finally
     * 执行时事务尚未提交，「已解锁、未提交」窗口内其他实例可读到旧账面再扣。
     * 修法：若当前线程处于活跃事务，把 unlock 挂到 {@code afterCompletion}（提交或回滚后
     * 执行，回调线程即持锁线程）⇒ 锁的持有区间 ⊇ 事务区间；无事务（直调）则维持立即释放。
     * 四个入口（deduct/restore/recordRefundKeptGoods/adjustForOrder）共用本包装，一处生效。
     * 窗口内的账面并发本身已由 R18-2/4/5 的条件 UPDATE 谓词兜底（不超扣不丢扣），
     * 本修属锁语义与事务边界对齐，双保险。
     */
    private Map<String, String> runWithDeviceLock(String deviceId, java.util.function.Supplier<Map<String, String>> action) {
        String lockKey = deviceLockKey(deviceId);
        if (!lockService.tryLock(lockKey, INV_LOCK_LEASE_SECONDS, INV_LOCK_WAIT_SECONDS)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "库存繁忙，请稍后重试");
        }
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager
                    .registerSynchronization(new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override
                        public void afterCompletion(int status) {
                            // 回调内必须立即解锁：再调 unlock() 会二次延后且新回调不再触发，漏放至租约到期
                            lockService.unlockImmediately(lockKey);
                        }
                    });
            try {
                return action.get();
            } catch (RuntimeException e) {
                // 异常路径：事务回滚时 afterCompletion 仍会触发 unlock；此处若同步未激活的
                // 极端形态（同步已被清除）则兜底释放，双场景都不得漏。
                if (!org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()
                        || !org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()) {
                    lockService.unlock(lockKey);
                }
                throw e;
            }
        }
        try {
            return action.get();
        } finally {
            lockService.unlock(lockKey);
        }
    }

    static String deviceLockKey(String deviceId) {
        return "inv:" + deviceId;
    }

    private Map<String, String> doDeductForOrder(String deviceId, List<RecognizedItem> items,
                                                 String refId) {
        deviceValidationService.ensureSettlementAllowed(deviceId);
        Map<String, String> batchBySku = new HashMap<>();
        if (items == null || items.isEmpty()) {
            return batchBySku;
        }
        for (RecognizedItem item : items) {
            if (item.quantity() <= 0) {
                continue;
            }
            // V599 自动停售守卫：无批次账本效期品宽限期满已停售（柜+SKU 粒度），
            // 扣减入口拒绝，口径同「无可售库存」fail-closed；批次账本补建后标记清除自动恢复。
            // 必须在 FEFO 物化 LEGACY-OPENING 之前判，否则停售品会被并批后照常售出。
            inventoryRepository.findById(new DeviceSkuInventoryId(deviceId, item.skuId()))
                    .filter(inv -> inv.getExpirySaleBlockedAt() != null)
                    .ifPresent(inv -> {
                        throw new ResponseStatusException(HttpStatus.CONFLICT,
                                "expiry untracked sku sale blocked for sku=" + item.skuId()
                                        + " device=" + deviceId);
                    });
            // F4：批次口径按「柜 + SKU」判，不再用「该柜有任意批次」一刀切。
            // ① 本 SKU 有批次行（含已售罄/过期，FEFO 会 fail-closed）⇒ 走 FEFO；
            // ② 本 SKU 无批次但汇总有裸库存 ⇒ 走 FEFO，doDeductFefo 持锁补建 LEGACY-OPENING；
            // ③ 两者都没有 ⇒ 汇总原子扣减（0 行即 409），语义不变。
            boolean useLot = inventoryLotService.hasLotForSku(deviceId, item.skuId())
                    || inventoryLotService.rawAggregateQuantity(deviceId, item.skuId()) > 0;
            try {
                if (useLot) {
                    InventoryLotService.FefoDeductResult result = inventoryLotService.deductFefo(
                            deviceId, item.skuId(), item.quantity(), ORDER, refId);
                    batchBySku.put(item.skuId(), result.primaryBatch());
                } else {
                    applyDelta(deviceId, item.skuId(), -item.quantity());
                }
            } catch (ResponseStatusException e) {
                // V613：识别扣减库存不足 409 此前随结算事务回滚无任何落库计数，
                // 独立事务落漂移信号供柜/SKU 日级聚合告警；信号失败不掩盖原始 409。
                if (driftSignalRecorder != null && HttpStatus.CONFLICT.equals(e.getStatusCode())
                        && e.getReason() != null
                        && (e.getReason().contains("库存不足")
                            || e.getReason().contains("insufficient"))) {
                    try {
                        driftSignalRecorder.recordDeductInsufficient(deviceId, item.skuId(),
                                item.quantity(), refId, e.getReason());
                    } catch (RuntimeException signalFailure) {
                        log.warn("drift signal record failed device={} sku={}: {}",
                                deviceId, item.skuId(), signalFailure.toString());
                    }
                }
                throw e;
            }
        }
        // 批 3b 第十五刀②：货道实盘回写链退场——对 BOUND 柜 slotQty 恒空（无货道行），
        // 原分支恒走 sku 变体；生产只有 BOUND 柜 ⇒ 行为不变。
        // 货道实盘回写链已退场（第十五刀②）：BOUND 柜没有货道行，原调用恒为 no-op。
        return batchBySku;
    }

    /**
     * @param orderId 库存流水 ref_id，应传 cabinet_order.order_id；
     *                退货回库缺它会让 CROSS_LINK B（退款缺库存审计）永久 FAIL（V271 钱货约束）。
     */
    @Transactional
    public void restoreForOrder(String deviceId, List<RecognizedItem> items,
                                Map<String, String> batchBySku, String orderId) {
        runWithDeviceLock(deviceId, () -> {
            doRestoreForOrder(deviceId, items, batchBySku, orderId);
            return Map.<String, String>of();
        });
    }

    private void doRestoreForOrder(String deviceId, List<RecognizedItem> items,
                                   Map<String, String> batchBySku, String orderId) {
        if (items == null || items.isEmpty()) {
            return;
        }
        for (RecognizedItem item : items) {
            if (item.quantity() <= 0) {
                continue;
            }
            restoreSingleItem(deviceId, item, batchBySku, orderId);
        }
        // 货道实测回写随第十五刀②退场（对 BOUND 柜本就没有货道行，此步原为 no-op）
    }

    private String restoreSingleItem(String deviceId, RecognizedItem item,
                                     Map<String, String> batchBySku, String orderId) {
        String batch = batchBySku != null ? batchBySku.get(item.skuId()) : null;
        // 2026-12-23 混合模式：优先按原订单扣减流水限额回补原批次（不向新批次/未扣减批次凭空加货）
        InventoryLotService.RestoreOutcome restored = inventoryLotService.restoreFromDeductedBatches(
                deviceId, item.skuId(), batch, item.quantity(), orderId);
        if (restored != null && restored.handled()) {
            if (restored.shortfall() > 0) {
                reportRestoreShortfall(deviceId, item.skuId(), orderId, restored);
            }
            return null;
        }
        // 第10轮批次1退款回补无证据造库存：无原订单扣减流水时禁止按批次提示/
        // 随机新批次/汇总增量不限量回补（可重复退款刷库存）。fail-closed 不加库存，
        // 落异常单供运营按实物核对后走盘盈调整单入账；退款主流程不阻断。
        reportRestoreWithoutEvidence(deviceId, item, orderId, batch);
        return null;
    }

    /** 无扣减证据的回补请求：不加库存，异常留痕（独立事务，失败不阻断退款）。 */
    private void reportRestoreWithoutEvidence(String deviceId, RecognizedItem item,
                                              String orderId, String batchHint) {
        String detail = "退款回库无原订单扣减流水证据，已拒绝回补以防造库存：柜机 " + deviceId
                + " 商品 " + item.skuId() + " 申请回库 " + item.quantity()
                + " 件，订单 " + orderId + "，批次提示 " + batchHint
                + "。请核对柜内实物，确有实物走盘盈调整单入账。";
        log.error("refund restore without deduction evidence rejected device={} sku={} order={} qty={}",
                deviceId, item.skuId(), orderId, item.quantity());
        if (opsExceptionService == null) {
            return;
        }
        try {
            opsExceptionService.reportIndependent("INVENTORY_MISMATCH", "MEDIUM",
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(deviceId, null, orderId, null),
                    orderId + ":" + item.skuId() + ":no-evidence",
                    "退款回库无扣减证据已拒绝回补", detail);
        } catch (RuntimeException e) {
            log.warn("refund restore no-evidence report failed device={} sku={} order={}: {}",
                    deviceId, item.skuId(), orderId, e.getMessage());
        }
    }

    /**
     * 退款回库请求数量超过原订单实际扣减余量（已按上限无货可回）时留异常给运营核对：
     * 退款/免单流程照常推进不阻断，但不能再静默少回——异常卡点带订单/柜机/缺口供人工处理。
     */
    private void reportRestoreShortfall(String deviceId, String skuId, String orderId,
                                        InventoryLotService.RestoreOutcome outcome) {
        String detail = "退款回库数量超过原扣减上限：柜机 " + deviceId + " 商品 " + skuId
                + " 申请回库 " + outcome.requested() + " 件，原扣减余量仅 " + outcome.restored()
                + " 件（缺口 " + outcome.shortfall() + " 件），已按上限回补。请核对退款单与柜内实物库存。";
        log.error("refund restore clamped device={} sku={} order={} requested={} restored={} shortfall={}",
                deviceId, skuId, orderId, outcome.requested(), outcome.restored(), outcome.shortfall());
        if (opsExceptionService == null) {
            return;
        }
        try {
            opsExceptionService.reportIndependent("INVENTORY_MISMATCH", "MEDIUM",
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(deviceId, null, orderId, null),
                    orderId + ":" + skuId,
                    "退款回库数量受原扣减上限钳制", detail);
        } catch (RuntimeException e) {
            // 异常留痕失败不得反向阻断退款主流程，已有 error 日志兜底
            log.warn("refund restore shortfall report failed device={} sku={} order={}: {}",
                    deviceId, skuId, orderId, e.getMessage());
        }
    }

    /**
     * 仅退款不回库：销售时已 FEFO 扣减，此处只写 {@code REFUND_KEPT} 审计流水（delta=0），
     * 禁止再走报损扣库，避免账实与财务双重计损。
     */
    @Transactional
    public void recordRefundKeptGoods(String deviceId, List<RecognizedItem> items,
                                      Map<String, String> batchBySku, String orderId) {
        runWithDeviceLock(deviceId, () -> {
            doRecordRefundKeptGoods(deviceId, items, batchBySku, orderId);
            return Map.<String, String>of();
        });
    }

    private void doRecordRefundKeptGoods(String deviceId, List<RecognizedItem> items,
                                         Map<String, String> batchBySku, String orderId) {
        if (items == null || items.isEmpty() || orderId == null || orderId.isBlank()) {
            return;
        }
        for (RecognizedItem item : items) {
            if (item == null || item.quantity() <= 0 || item.skuId() == null || item.skuId().isBlank()) {
                continue;
            }
            String batch = batchBySku != null ? batchBySku.get(item.skuId()) : null;
            inventoryLotService.recordRefundKeptNote(
                    deviceId, item.skuId(), batch, item.quantity(), orderId);
        }
        log.info("refund kept goods noted device={} order={} skus={}",
                deviceId, orderId, items.size());
    }

    @Transactional
    public Map<String, String> adjustForOrder(String deviceId,
                               List<RecognizedItem> oldItems,
                               List<RecognizedItem> newItems) {
        return self.adjustForOrder(deviceId, oldItems, newItems, Map.of(), null);
    }

    /**
     * 改单库存差量：多扣则继续 FEFO 扣减；少扣则按原批次（batchBySku）优先回库，与货道实测同步。
     * 返回应写回订单行的 sku→batch（保留原批次；新扣减 SKU 用 FEFO 主批次补齐）。
     * <p>持有 {@link #deviceLockKey} 后会再进入 {@link InventoryLotService#deductFefo} 同 key 加锁；
     * 依赖 Redisson {@code RLock} 同线程可重入，勿换成不可重入实现。
     */
    @Transactional
    public Map<String, String> adjustForOrder(String deviceId,
                               List<RecognizedItem> oldItems,
                               List<RecognizedItem> newItems,
                               Map<String, String> batchBySku) {
        return self.adjustForOrder(deviceId, oldItems, newItems, batchBySku, null);
    }

    /**
     * @param orderRefId 库存流水 ref_id，应传 cabinet_order.order_id（V271 钱货约束）
     */
    @Transactional
    public Map<String, String> adjustForOrder(String deviceId,
                               List<RecognizedItem> oldItems,
                               List<RecognizedItem> newItems,
                               Map<String, String> batchBySku,
                               String orderRefId) {
        return runWithDeviceLock(deviceId, () -> doAdjustForOrder(deviceId, oldItems, newItems, batchBySku, orderRefId));
    }

    private Map<String, String> doAdjustForOrder(String deviceId,
                                                 List<RecognizedItem> oldItems,
                                                 List<RecognizedItem> newItems,
                                                 Map<String, String> batchBySku,
                                                 String orderRefId) {
        Map<String, String> resultBatches = new HashMap<>();
        if (batchBySku != null) {
            batchBySku.forEach((sku, batch) -> {
                if (sku != null && batch != null && !batch.isBlank()) {
                    resultBatches.put(sku, batch);
                }
            });
        }
        Map<String, Integer> oldQty = toQtyMap(oldItems);
        Map<String, Integer> newQty = toQtyMap(newItems);
        for (String skuId : unionKeys(oldQty, newQty)) {
            applySkuInventoryDelta(deviceId, skuId, newQty, oldQty, batchBySku, resultBatches, orderRefId);
        }
        return resultBatches;
    }

    private void applySkuInventoryDelta(String deviceId, String skuId,
                                        Map<String, Integer> newQty, Map<String, Integer> oldQty,
                                        Map<String, String> batchBySku,
                                        Map<String, String> resultBatches,
                                        String orderRefId) {
        int delta = newQty.getOrDefault(skuId, 0) - oldQty.getOrDefault(skuId, 0);
        if (delta == 0) {
            return;
        }
        if (delta > 0) {
            Map<String, String> deducted = doDeductForOrder(
                    deviceId, List.of(new RecognizedItem(skuId, delta, 1f)), orderRefId);
            deducted.forEach(resultBatches::putIfAbsent);
            return;
        }
        Map<String, String> restoreBatch = Map.of();
        if (batchBySku != null) {
            String batch = batchBySku.get(skuId);
            if (batch != null && !batch.isBlank()) {
                restoreBatch = Map.of(skuId, batch);
            }
        }
        doRestoreForOrder(deviceId,
                List.of(new RecognizedItem(skuId, -delta, 1f)), restoreBatch, orderRefId);
    }

    /**
     * 集群就绪 P-1：汇总台账增减改为<b>单语句原子 UPDATE</b>（数量谓词与写入同语句，无
     * 「检查-写入」间隙），DB 层另有 V457 CHECK 兜底。此前是「读→算→写」+ 实体 save CAS——
     * CAS 只防丢更新，防不住「先读后判不足」的窗口；多副本 + Redis 锁租约过期的组合下
     * 该窗口可产生超扣。影响行数 0 = 库存不足（或行缺失），按原口径抛 409。
     */
    private void applyDelta(String deviceId, String skuId, int delta) {
        if (delta == 0) {
            return;
        }
        if (delta < 0) {
            int take = -delta;
            int rows = inventoryRepository.deductQuantityAtomic(deviceId, skuId, take);
            if (rows == 0) {
                int current = inventoryRepository.findById(new DeviceSkuInventoryId(deviceId, skuId))
                        .map(DeviceSkuInventory::getQuantity)
                        .orElse(0);
                log.warn("库存不足 device={} sku={} qty={} delta={}", deviceId, skuId, current, delta);
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "库存不足 sku=" + skuId + " 当前=" + current + " 变更=" + delta);
            }
            log.info("库存已更新 device={} sku={} qty={}", deviceId, skuId, delta);
            return;
        }
        // 增量（回库）：单语句 upsert（R18-4）——此前「UPDATE 0 行→INSERT→catch
        // DuplicateKeyException→再 UPDATE」在 PG 下必炸：冲突后事务 aborted（25P02），
        // 同事务第二条 UPDATE 抛错，整笔回补 500 且增量丢失。upsert 无此间隙，
        // 默认 capacity=20 / low_threshold=2 与原 Java 建档口径一致。
        inventoryRepository.upsertIncreaseQuantity(deviceId, skuId, delta);
        log.info("库存已更新 device={} sku={} delta={}", deviceId, skuId, delta);
    }

    private static Map<String, Integer> toQtyMap(List<RecognizedItem> items) {
        if (items == null) {
            return new java.util.HashMap<>();
        }
        return items.stream()
                .filter(i -> i.quantity() > 0)
                .collect(Collectors.toMap(RecognizedItem::skuId, RecognizedItem::quantity, Integer::sum, java.util.HashMap::new));
    }

    private static java.util.Set<String> unionKeys(Map<String, Integer> a, Map<String, Integer> b) {
        java.util.Set<String> keys = new java.util.HashSet<>(a.keySet());
        keys.addAll(b.keySet());
        return keys;
    }
}
