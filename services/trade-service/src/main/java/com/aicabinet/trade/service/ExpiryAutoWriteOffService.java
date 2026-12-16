package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.DeviceSkuLot;
import com.aicabinet.trade.domain.PullOffTask;
import com.aicabinet.trade.mapper.DeviceSkuInventoryMapper;
import com.aicabinet.trade.mapper.DeviceSkuLotMapper;
import com.aicabinet.trade.mapper.PullOffTaskMapper;
import com.aicabinet.trade.support.ScheduleZones;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * N-001（测试计划 §21）：过期批次自动报废 + 下架任务超期告警 + 无批次账本效期提示。
 *
 * <p><b>候选口径</b>（见 {@code DeviceSkuLotMapper.selectExpiredBlockedForAutoWriteOff}）：
 * 已过期（{@code expiry_date < today}）+ {@code BLOCKED} + {@code quantity > 0}，且该批次的
 * OPEN 下架任务不存在（已 RESOLVED）或创建已超时（超过 {@code open-pull-off-days} 天）。
 * 键集游标 {@code (expiry_date, lot_id)} 连续追平（同 CB-091），单批失败不阻塞其余批次。</p>
 *
 * <p><b>幂等</b>：幂等键 {@code EXPIRY_WRITEOFF:<lotId>} 写入 {@code inventory_movement.ref_id}；
 * 实际扣减/写单/幂等复查在 {@link InventoryOpsService#autoWriteOffExpiredLot} 的设备锁内完成，
 * 与人工报损共用同一原语。</p>
 *
 * <p><b>配套告警</b>（都落 {@code ops_exception} 运营异常台，可 claim→resolve）：
 * <ul>
 *   <li>{@code PULL_OFF_TASK_OVERDUE}：OPEN 下架任务超时未处理，dedup 锚定 taskId；</li>
 *   <li>{@code EXPIRY_UNTRACKED_SKU}：有货、配了保质期但无批次账本（效期不可控，仅提示不自动停售），
 *       全局聚合一张卡，恢复为 0 时自动结案。</li>
 * </ul></p>
 */
@Service
public class ExpiryAutoWriteOffService {

    private static final Logger log = LoggerFactory.getLogger(ExpiryAutoWriteOffService.class);

    static final String PULL_OFF_OVERDUE_TYPE = "PULL_OFF_TASK_OVERDUE";
    static final String PULL_OFF_OVERDUE_TITLE = "下架任务超期未处理";
    static final String UNTRACKED_SKU_TYPE = "EXPIRY_UNTRACKED_SKU";
    static final String UNTRACKED_SKU_TITLE = "有货 SKU 无批次账本（效期不可控）";
    static final String GLOBAL_SCOPE = "GLOBAL";
    /** 幂等键前缀：写入 inventory_movement.ref_id（列宽 64；lotId ≤ 32 ⇒ 总长 ≤ 49）。 */
    static final String IDEMPOTENCY_PREFIX = "EXPIRY_WRITEOFF:";

    private static final int BATCH_SIZE = 200;
    private static final int ALERT_LIMIT = 500;
    private static final int DETAIL_LIST_LIMIT = 20;

    private final DeviceSkuLotMapper lotRepository;
    private final PullOffTaskMapper pullOffTaskRepository;
    private final DeviceSkuInventoryMapper inventoryRepository;
    private final InventoryOpsService inventoryOpsService;
    private final OpsExceptionService opsExceptionService;
    private final int openPullOffTimeoutDays;

    public ExpiryAutoWriteOffService(DeviceSkuLotMapper lotRepository,
                                     PullOffTaskMapper pullOffTaskRepository,
                                     DeviceSkuInventoryMapper inventoryRepository,
                                     InventoryOpsService inventoryOpsService,
                                     OpsExceptionService opsExceptionService,
                                     @Value("${aicabinet.expiry.auto-writeoff.open-pull-off-days:7}")
                                     int openPullOffTimeoutDays) {
        this.lotRepository = lotRepository;
        this.pullOffTaskRepository = pullOffTaskRepository;
        this.inventoryRepository = inventoryRepository;
        this.inventoryOpsService = inventoryOpsService;
        this.opsExceptionService = opsExceptionService;
        this.openPullOffTimeoutDays = Math.max(1, openPullOffTimeoutDays);
    }

    /** 本轮执行结果（供调度执行记录 summary 与单测断言）。 */
    public record Result(int writtenOff, int skipped, int failed, int overdueTasks, int untrackedSkus) {
    }

    public Result runOnce() {
        LocalDate today = LocalDate.now(ScheduleZones.ZONE);
        Instant now = Instant.now();
        Instant openCutoff = now.minus(Duration.ofDays(openPullOffTimeoutDays));

        int writtenOff = 0;
        int skipped = 0;
        int failed = 0;
        LocalDate cursorExpiry = null;
        String cursorLotId = null;
        while (true) {
            List<DeviceSkuLot> lots = lotRepository.findExpiredBlockedForAutoWriteOff(
                    today, openCutoff, cursorExpiry, cursorLotId, BATCH_SIZE);
            if (lots == null || lots.isEmpty()) {
                break;
            }
            for (DeviceSkuLot lot : lots) {
                String idempotencyKey = IDEMPOTENCY_PREFIX + lot.getLotId();
                try {
                    if (inventoryOpsService.autoWriteOffExpiredLot(lot.getLotId(), today, idempotencyKey)) {
                        writtenOff++;
                    } else {
                        skipped++;
                    }
                } catch (Exception e) {
                    failed++;
                    log.warn("expiry auto write-off failed lot={} device={} sku={}: {}",
                            lot.getLotId(), lot.getDeviceId(), lot.getSkuId(), e.getMessage());
                }
            }
            if (lots.size() < BATCH_SIZE) {
                break;
            }
            DeviceSkuLot last = lots.get(lots.size() - 1);
            cursorExpiry = last.getExpiryDate();
            cursorLotId = last.getLotId();
        }

        int overdueTasks = alertOverduePullOffTasks(openCutoff);
        int untrackedSkus = alertUntrackedShelfLifeInventory();
        return new Result(writtenOff, skipped, failed, overdueTasks, untrackedSkus);
    }

    private int alertOverduePullOffTasks(Instant openCutoff) {
        List<PullOffTask> overdueTasks;
        try {
            overdueTasks = pullOffTaskRepository.findOpenCreatedBefore(openCutoff, ALERT_LIMIT);
        } catch (Exception e) {
            log.warn("query overdue pull-off tasks failed: {}", e.toString());
            return 0;
        }
        if (overdueTasks == null || overdueTasks.isEmpty()) {
            return 0;
        }
        int reported = 0;
        for (PullOffTask task : overdueTasks) {
            try {
                opsExceptionService.report(PULL_OFF_OVERDUE_TYPE, "MEDIUM",
                        new OpsExceptionService.ExceptionReport.ExceptionRefs(
                                task.getDeviceId(), null, null, null),
                        "task:" + task.getTaskId(),
                        PULL_OFF_OVERDUE_TITLE,
                        overdueDetail(task));
                reported++;
            } catch (Exception e) {
                // 告警报不上不得中断已完成的报废，也不得拖垮整轮
                log.warn("report overdue pull-off task failed taskId={}: {}", task.getTaskId(), e.toString());
            }
        }
        return reported;
    }

    private String overdueDetail(PullOffTask task) {
        return "下架任务超期未处理：taskId=" + task.getTaskId()
                + " deviceId=" + dashIfBlank(task.getDeviceId())
                + " skuId=" + dashIfBlank(task.getSkuId())
                + " batchNo=" + dashIfBlank(task.getBatchNo())
                + " lotId=" + dashIfBlank(task.getLotId())
                + " quantity=" + task.getQuantity()
                + " reason=" + dashIfBlank(task.getReason())
                + " createdAt=" + task.getCreatedAt()
                + "；已超过阈值 " + openPullOffTimeoutDays + " 天仍未处理；"
                + "处置：完成下架/补货任务后 resolve，或确认过期批次已报废后结案";
    }

    private int alertUntrackedShelfLifeInventory() {
        try {
            List<LinkedHashMap<String, Object>> rows =
                    inventoryRepository.findUntrackedShelfLifeInventory(ALERT_LIMIT);
            if (rows == null || rows.isEmpty()) {
                opsExceptionService.resolveSystem(UNTRACKED_SKU_TYPE, GLOBAL_SCOPE,
                        "已无有货但无批次账本的效期商品");
                return 0;
            }
            int shown = Math.min(rows.size(), DETAIL_LIST_LIMIT);
            StringBuilder detail = new StringBuilder()
                    .append("有货且配了保质期、但该柜该 SKU 无批次账本（效期不可控）共 ")
                    .append(rows.size()).append(" 项（仅提示，不自动停售）：");
            for (int i = 0; i < shown; i++) {
                Map<String, Object> row = rows.get(i);
                detail.append("\n").append(i + 1)
                        .append(". device=").append(row.get("device_id"))
                        .append(" sku=").append(row.get("sku_id"))
                        .append(" qty=").append(row.get("quantity"))
                        .append(" shelfLifeDays=").append(row.get("shelf_life_days"));
            }
            if (rows.size() > shown) {
                detail.append("\n… 其余 ").append(rows.size() - shown).append(" 项略");
            }
            detail.append("\n处置：走真实补货/收货入库生成批次账本；期初无批次台账见 INVENTORY_NO_LOT_LEDGER 巡检");
            opsExceptionService.report(UNTRACKED_SKU_TYPE, "LOW",
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(null, null, null, null),
                    GLOBAL_SCOPE, UNTRACKED_SKU_TITLE, detail.toString());
            return rows.size();
        } catch (Exception e) {
            log.warn("untracked shelf-life inventory alert failed: {}", e.toString());
            return 0;
        }
    }

    private static String dashIfBlank(String value) {
        return value == null || value.isBlank() ? "-" : value;
    }
}
