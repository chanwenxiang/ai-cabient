package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.DeviceSkuLot;
import com.aicabinet.trade.domain.PullOffTask;
import com.aicabinet.trade.mapper.DeviceSkuInventoryMapper;
import com.aicabinet.trade.mapper.DeviceSkuLotMapper;
import com.aicabinet.trade.mapper.PullOffTaskMapper;
import com.aicabinet.trade.support.ScheduleZones;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * N-001（测试计划 §21）：过期批次自动报废 + 下架任务超期告警 + 无批次账本效期处置。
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
 * <p><b>下架 SLA 分级升级（2026-12-24 拍板）</b>：自动报废时点维持
 * {@code open-pull-off-days}（默认 7 天，给运营留实物下架窗口、不提前动库存真值），
 * 但告警先升级——OPEN 下架任务创建满 {@code pull-off-alert.high-hours}（默认 48h）
 * 报 HIGH、满 {@code pull-off-alert.critical-hours}（默认 96h）升 CRITICAL。
 * 复用 {@link OpsExceptionService} 异常卡：dedup 锚定 taskId，同卡 severity 升级时
 * 就地升级标题/详情/SLA（upgradeIfSeverityRaised），同级重复上报不刷卡。</p>
 *
 * <p><b>无批次账本效期品（2026-12-24 拍板）</b>：{@code EXPIRY_UNTRACKED_SKU}
 * 首次发现落 {@code device_sku_inventory.expiry_untracked_first_seen_at} 起算宽限
 * （{@code untracked-grace-days}，默认 7 天）；宽限内全局卡 LOW 提示，宽限期满仍无
 * 批次账本则置 {@code expiry_sale_blocked_at} 自动停售（柜+SKU 粒度：消费者列表
 * 隐藏 + {@link InventoryService#deductForOrder} 扣减入口拒绝，口径同「无可售库存」），
 * 全局卡升 HIGH。批次账本补建/库存归零/保质期配置移除后标记自动清除、恢复可售。</p>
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
    private final int pullOffAlertHighHours;
    private final int pullOffAlertCriticalHours;
    private final int untrackedGraceDays;

    @Autowired
    public ExpiryAutoWriteOffService(DeviceSkuLotMapper lotRepository,
                                     PullOffTaskMapper pullOffTaskRepository,
                                     DeviceSkuInventoryMapper inventoryRepository,
                                     InventoryOpsService inventoryOpsService,
                                     OpsExceptionService opsExceptionService,
                                     @Value("${aicabinet.expiry.auto-writeoff.open-pull-off-days:7}")
                                     int openPullOffTimeoutDays,
                                     @Value("${aicabinet.expiry.pull-off-alert.high-hours:48}")
                                     int pullOffAlertHighHours,
                                     @Value("${aicabinet.expiry.pull-off-alert.critical-hours:96}")
                                     int pullOffAlertCriticalHours,
                                     @Value("${aicabinet.expiry.untracked-grace-days:7}")
                                     int untrackedGraceDays) {
        this.lotRepository = lotRepository;
        this.pullOffTaskRepository = pullOffTaskRepository;
        this.inventoryRepository = inventoryRepository;
        this.inventoryOpsService = inventoryOpsService;
        this.opsExceptionService = opsExceptionService;
        this.openPullOffTimeoutDays = Math.max(1, openPullOffTimeoutDays);
        this.pullOffAlertHighHours = Math.max(1, pullOffAlertHighHours);
        // CRITICAL 阈值必须严格大于 HIGH，否则分级塌成一级
        this.pullOffAlertCriticalHours = Math.max(this.pullOffAlertHighHours + 1, pullOffAlertCriticalHours);
        this.untrackedGraceDays = Math.max(1, untrackedGraceDays);
    }

    /** 兼容既有单测构造：分级/宽限取拍板默认值（48h HIGH / 96h CRITICAL / 7 天宽限）。 */
    ExpiryAutoWriteOffService(DeviceSkuLotMapper lotRepository,
                              PullOffTaskMapper pullOffTaskRepository,
                              DeviceSkuInventoryMapper inventoryRepository,
                              InventoryOpsService inventoryOpsService,
                              OpsExceptionService opsExceptionService,
                              int openPullOffTimeoutDays) {
        this(lotRepository, pullOffTaskRepository, inventoryRepository, inventoryOpsService,
                opsExceptionService, openPullOffTimeoutDays, 48, 96, 7);
    }

    /** 本轮执行结果（供调度执行记录 summary 与单测断言）。 */
    public record Result(int writtenOff, int skipped, int failed, int overdueTasks,
                         int untrackedSkus, int untrackedStopped) {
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

        int overdueTasks = alertOverduePullOffTasks(now);
        UntrackedOutcome untracked = alertUntrackedShelfLifeInventory(now);
        return new Result(writtenOff, skipped, failed, overdueTasks,
                untracked.total(), untracked.stoppedNow());
    }

    /**
     * 下架 SLA 分级：满 highHours 报 HIGH、满 criticalHours 升 CRITICAL。
     * 告警时点与自动报废时点（openPullOffTimeoutDays）解耦——先催人、后动账。
     */
    private int alertOverduePullOffTasks(Instant now) {
        Instant alertCutoff = now.minus(Duration.ofHours(pullOffAlertHighHours));
        List<PullOffTask> overdueTasks;
        try {
            overdueTasks = pullOffTaskRepository.findOpenCreatedBefore(alertCutoff, ALERT_LIMIT);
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
                long ageHours = task.getCreatedAt() == null ? pullOffAlertHighHours
                        : Math.max(0, Duration.between(task.getCreatedAt(), now).toHours());
                String severity = ageHours >= pullOffAlertCriticalHours ? "CRITICAL" : "HIGH";
                opsExceptionService.report(PULL_OFF_OVERDUE_TYPE, severity,
                        new OpsExceptionService.ExceptionReport.ExceptionRefs(
                                task.getDeviceId(), null, null, null),
                        "task:" + task.getTaskId(),
                        PULL_OFF_OVERDUE_TITLE,
                        overdueDetail(task, ageHours, severity));
                reported++;
            } catch (Exception e) {
                // 告警报不上不得中断已完成的报废，也不得拖垮整轮
                log.warn("report overdue pull-off task failed taskId={}: {}", task.getTaskId(), e.toString());
            }
        }
        return reported;
    }

    private String overdueDetail(PullOffTask task, long ageHours, String severity) {
        return "下架任务超期未处理（" + severity + "）：taskId=" + task.getTaskId()
                + " deviceId=" + dashIfBlank(task.getDeviceId())
                + " skuId=" + dashIfBlank(task.getSkuId())
                + " batchNo=" + dashIfBlank(task.getBatchNo())
                + " lotId=" + dashIfBlank(task.getLotId())
                + " quantity=" + task.getQuantity()
                + " reason=" + dashIfBlank(task.getReason())
                + " createdAt=" + task.getCreatedAt()
                + " 已等待约 " + ageHours + " 小时（SLA：满 " + pullOffAlertHighHours
                + "h HIGH、满 " + pullOffAlertCriticalHours + "h CRITICAL；"
                + "自动报废时点为任务创建满 " + openPullOffTimeoutDays + " 天）；"
                + "处置：完成下架/补货任务后 resolve，或确认过期批次已报废后结案";
    }

    private record UntrackedOutcome(int total, int stoppedNow) {
    }

    /**
     * 无批次账本效期品：首次发现落标起算宽限，期满自动停售 + 全局卡升 HIGH。
     * 标记清除（账本补建/归零/保质期移除）在查询前先行，恢复可售不依赖人工。
     */
    private UntrackedOutcome alertUntrackedShelfLifeInventory(Instant now) {
        try {
            inventoryRepository.clearStaleExpiryUntrackedMarkers();
            List<LinkedHashMap<String, Object>> rows =
                    inventoryRepository.findUntrackedShelfLifeInventory(ALERT_LIMIT);
            if (rows == null || rows.isEmpty()) {
                opsExceptionService.resolveSystem(UNTRACKED_SKU_TYPE, GLOBAL_SCOPE,
                        "已无有货但无批次账本的效期商品");
                return new UntrackedOutcome(0, 0);
            }
            Instant graceCutoff = now.minus(Duration.ofDays(untrackedGraceDays));
            int stoppedNow = 0;
            int blockedTotal = 0;
            StringBuilder detail = new StringBuilder()
                    .append("有货且配了保质期、但该柜该 SKU 无批次账本（效期不可控）共 ")
                    .append(rows.size()).append(" 项；宽限 ").append(untrackedGraceDays)
                    .append(" 天（自首次发现起算），期满自动停售：");
            int shown = Math.min(rows.size(), DETAIL_LIST_LIMIT);
            for (int i = 0; i < rows.size(); i++) {
                Map<String, Object> row = rows.get(i);
                String deviceId = String.valueOf(row.get("device_id"));
                String skuId = String.valueOf(row.get("sku_id"));
                Instant firstSeen = toInstant(row.get("expiry_untracked_first_seen_at"));
                if (firstSeen == null) {
                    inventoryRepository.markExpiryUntrackedFirstSeen(deviceId, skuId, now);
                    firstSeen = now;
                }
                Instant blockedAt = toInstant(row.get("expiry_sale_blocked_at"));
                if (blockedAt == null && !firstSeen.isAfter(graceCutoff)) {
                    if (inventoryRepository.blockExpiryUntrackedSale(deviceId, skuId, now) > 0) {
                        stoppedNow++;
                    }
                    blockedAt = now;
                }
                if (blockedAt != null) {
                    blockedTotal++;
                }
                if (i < shown) {
                    detail.append("\n").append(i + 1)
                            .append(". device=").append(deviceId)
                            .append(" sku=").append(skuId)
                            .append(" qty=").append(row.get("quantity"))
                            .append(" shelfLifeDays=").append(row.get("shelf_life_days"))
                            .append(" firstSeenAt=").append(firstSeen)
                            .append(blockedAt != null
                                    ? " 已自动停售 blockedAt=" + blockedAt
                                    : " 宽限至 " + firstSeen.plus(Duration.ofDays(untrackedGraceDays)));
                }
            }
            if (rows.size() > shown) {
                detail.append("\n… 其余 ").append(rows.size() - shown).append(" 项略");
            }
            detail.append("\n已停售 ").append(blockedTotal).append(" 项（本轮新增停售 ")
                    .append(stoppedNow).append(" 项）。")
                    .append("\n处置：走真实补货/收货入库生成批次账本后自动恢复可售；")
                    .append("期初无批次台账见 INVENTORY_NO_LOT_LEDGER 巡检");
            opsExceptionService.report(UNTRACKED_SKU_TYPE, blockedTotal > 0 ? "HIGH" : "LOW",
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(null, null, null, null),
                    GLOBAL_SCOPE, UNTRACKED_SKU_TITLE, detail.toString());
            return new UntrackedOutcome(rows.size(), stoppedNow);
        } catch (Exception e) {
            log.warn("untracked shelf-life inventory alert failed: {}", e.toString());
            return new UntrackedOutcome(0, 0);
        }
    }

    /** MyBatis Map 行里 TIMESTAMPTZ 的实际类型随驱动而定，统一收敛为 Instant。 */
    static Instant toInstant(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Instant instant) {
            return instant;
        }
        if (value instanceof OffsetDateTime odt) {
            return odt.toInstant();
        }
        if (value instanceof Timestamp ts) {
            return ts.toInstant();
        }
        if (value instanceof LocalDateTime ldt) {
            return ldt.atZone(ScheduleZones.ZONE).toInstant();
        }
        try {
            return Instant.parse(String.valueOf(value).trim());
        } catch (Exception e) {
            return null;
        }
    }

    private static String dashIfBlank(String value) {
        return value == null || value.isBlank() ? "-" : value;
    }
}
