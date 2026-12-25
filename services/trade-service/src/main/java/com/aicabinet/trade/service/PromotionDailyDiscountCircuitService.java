package com.aicabinet.trade.service;

import com.aicabinet.common.constants.CabinetConstants;
import com.aicabinet.trade.domain.PromotionActivity;
import com.aicabinet.trade.mapper.CabinetOrderLineMapper;
import com.aicabinet.trade.mapper.PromotionActivityMapper;
import com.aicabinet.trade.support.ScheduleZones;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * SKU 定价类活动日折扣额熔断（第五轮路A骨架）。
 *
 * <p>背景：折扣类活动预算不生效（见 PromotionService.normalizeBudgetForType），
 * 控量只有 userLimit/totalOrderLimit 单数口径；配置错误（如一口价 1 分 + ALL 范围）
 * 时单数限购挡不住金额敞口。本熔断按活动聚合当日订单行
 * {@code activity_discount_cents}（分，排除 PENDING/CANCELLED，与限购计数同口径），
 * 达到配置阈值 {@code promotion.daily_discount.cap_cents}（默认 500000 分=¥5000/活动/日，
 * 0=关闭熔断）即自动暂停活动（ACTIVE→STOPPED）+ 异常卡 + 审计，运营核实后手动重新上线。</p>
 *
 * <p>骨架边界：周期扫描（默认 10 分钟）而非结算链实时拦截——扫描间隔内仍可继续
 * 产生折扣，阈值应留余量；实时拦截需在定价/结算链加聚合查询，拖慢开门计价，
 * 待运营确认阈值口径后再评估。暂停只停活动定价，不影响已结算订单。</p>
 */
@Service
public class PromotionDailyDiscountCircuitService {

    private static final Logger log = LoggerFactory.getLogger(PromotionDailyDiscountCircuitService.class);

    public static final String EXCEPTION_TYPE = "PROMOTION_DAILY_DISCOUNT_CAP";
    static final long DEFAULT_CAP_CENTS = 500_000L;

    private final PromotionActivityMapper activityRepository;
    private final CabinetOrderLineMapper orderLineRepository;
    private final SystemConfigService systemConfigService;
    private final OpsExceptionService opsExceptionService;
    private final AdminAuditService auditService;

    public PromotionDailyDiscountCircuitService(PromotionActivityMapper activityRepository,
                                                CabinetOrderLineMapper orderLineRepository,
                                                SystemConfigService systemConfigService,
                                                OpsExceptionService opsExceptionService,
                                                AdminAuditService auditService) {
        this.activityRepository = activityRepository;
        this.orderLineRepository = orderLineRepository;
        this.systemConfigService = systemConfigService;
        this.opsExceptionService = opsExceptionService;
        this.auditService = auditService;
    }

    public record Result(int evaluated, int paused, long capCents) {}

    /** 单轮扫描（调度器周期调用；now 注入便于单测）。 */
    @Transactional
    public Result runOnce(Instant now) {
        long capCents = systemConfigService.getInt(
                SystemConfigService.PROMOTION_DAILY_DISCOUNT_CAP_CENTS, (int) DEFAULT_CAP_CENTS);
        if (capCents <= 0) {
            return new Result(0, 0, capCents);
        }
        LocalDate today = LocalDate.ofInstant(now, ScheduleZones.ZONE);
        Instant from = today.atStartOfDay(ScheduleZones.ZONE).toInstant();
        Instant to = today.plusDays(1).atStartOfDay(ScheduleZones.ZONE).toInstant();
        List<PromotionActivity> active = activityRepository
                .findByStatus(CabinetConstants.PROMOTION_STATUS_ACTIVE).stream()
                .filter(a -> PromotionActivityValidator.isSkuActivity(a.getActivityType()))
                .toList();
        int paused = 0;
        for (PromotionActivity activity : active) {
            long discountCents = orderLineRepository
                    .sumActivityDiscountCents(activity.getActivityId(), from, to);
            if (discountCents >= capCents) {
                if (pauseActivity(activity.getActivityId(), discountCents, capCents, today)) {
                    paused++;
                }
            }
        }
        if (paused > 0) {
            log.warn("promotion daily discount circuit paused={} capCents={} day={}",
                    paused, capCents, today);
        }
        return new Result(active.size(), paused, capCents);
    }

    /** 行锁复读后仍 ACTIVE 才暂停（与运营手动停/改竞态时以先到者为准，不重复留痕）。 */
    private boolean pauseActivity(Long activityId, long discountCents, long capCents, LocalDate day) {
        PromotionActivity locked = activityRepository.findByIdForUpdate(activityId).orElse(null);
        if (locked == null
                || !CabinetConstants.PROMOTION_STATUS_ACTIVE.equals(locked.getStatus())) {
            return false;
        }
        locked.setStatus("STOPPED");
        locked.setUpdatedAt(Instant.now());
        activityRepository.save(locked);
        String detail = "activityId=" + activityId + " name=" + locked.getActivityName()
                + " day=" + day + " discountCents=" + discountCents + " capCents=" + capCents
                + "，已自动暂停；核实活动配置（价格/范围/限购）后手动重新上线";
        auditService.appendLog(SystemConfigService.SYSTEM_OPERATOR_ID, "PROMOTION_AUTO_PAUSE",
                "PROMOTION", String.valueOf(activityId), detail);
        try {
            opsExceptionService.reportIndependent(EXCEPTION_TYPE, "HIGH",
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(null, null, null, null),
                    "activity:" + activityId + ":" + day,
                    "活动日折扣额熔断已自动暂停", detail);
        } catch (Exception e) {
            log.error("promotion circuit exception card failed activityId={}", activityId, e);
        }
        return true;
    }
}
