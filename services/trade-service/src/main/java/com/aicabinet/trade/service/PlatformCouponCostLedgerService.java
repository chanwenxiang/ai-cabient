package com.aicabinet.trade.service;

import com.aicabinet.common.dto.PageResult;
import com.aicabinet.common.dto.PlatformCouponCostLedgerDto;
import com.aicabinet.common.dto.PlatformCouponCostRowDto;
import com.aicabinet.common.dto.PlatformCouponCostSummaryDto;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.CouponDefinition;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.PlatformCouponCostLedger;
import com.aicabinet.trade.domain.PromotionActivity;
import com.aicabinet.trade.domain.UserCoupon;
import com.aicabinet.trade.mapper.CouponDefinitionMapper;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.PlatformCouponCostLedgerMapper;
import com.aicabinet.trade.mapper.PromotionActivityMapper;
import com.aicabinet.trade.mapper.UserCouponMapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 平台券成本台账（N-002）。
 *
 * <p>口径（2026-12-15 用户拍板，A 案）：平台券只投自营柜机（由券/活动范围控制，不加新校验字段）。
 * 自营柜机订单用券后，微信分账与月结继续按券后实付（现有计算完全不动），平台把券抵扣额
 * 记作平台券成本/营销费用；非自营券/活动由商户承担，不入本台账；历史订单不回溯。</p>
 *
 * <p>写入点：实收确认点落首次入账（幂等，一行一单）；部分退 / 全额退 / 争议改单后按订单
 * {@code coupon_discount_cents} 同步剩余成本与已冲回成本。台账失败不吞：与所在资金事务同提交/回滚。</p>
 */
@Service
public class PlatformCouponCostLedgerService {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final int DEFAULT_DAYS = 30;

    private final PlatformCouponCostLedgerMapper ledgerMapper;
    private final DeviceInfoMapper deviceInfoMapper;
    private final UserCouponMapper userCouponMapper;
    private final CouponDefinitionMapper couponDefinitionMapper;
    private final PromotionActivityMapper activityMapper;

    public PlatformCouponCostLedgerService(PlatformCouponCostLedgerMapper ledgerMapper,
                                           DeviceInfoMapper deviceInfoMapper,
                                           UserCouponMapper userCouponMapper,
                                           CouponDefinitionMapper couponDefinitionMapper,
                                           PromotionActivityMapper activityMapper) {
        this.ledgerMapper = ledgerMapper;
        this.deviceInfoMapper = deviceInfoMapper;
        this.userCouponMapper = userCouponMapper;
        this.couponDefinitionMapper = couponDefinitionMapper;
        this.activityMapper = activityMapper;
    }

    /**
     * 实收确认点入账：仅「已实收 + 用券且有抵扣 + 自营柜机」落一行平台券成本；重投/并发幂等。
     *
     * @param order 订单（调用方需在已完成 coupon 抵扣计算与状态落库后调用）
     */
    public void recordOnCollected(CabinetOrder order) {
        if (order == null || order.getOrderId() == null || order.getOrderId().isBlank()) {
            return;
        }
        if (!OrderCollectionGate.collected(order)) {
            return;
        }
        if (order.getCouponId() == null || order.getCouponDiscountCents() <= 0) {
            return;
        }
        String deviceId = order.getDeviceId();
        if (deviceId == null || deviceId.isBlank()) {
            return;
        }
        // 只读元数据：自营柜机才记平台成本；非自营券由商户自行承担（维持现有券后结算）
        DeviceInfo device = deviceInfoMapper.selectById(deviceId);
        if (device == null || device.getCoopMode() == null
                || !PlatformCouponCostLedger.COOP_MODE_SELF.equalsIgnoreCase(device.getCoopMode().trim())) {
            return;
        }
        UserCoupon userCoupon = userCouponMapper.selectById(order.getCouponId());
        Long couponDefId = userCoupon == null ? null : userCoupon.getCouponDefId();
        CouponDefinition definition = couponDefId == null ? null
                : couponDefinitionMapper.selectById(couponDefId);
        Long activityId = definition == null ? null : definition.getActivityId();
        int cost = Math.max(0, order.getCouponDiscountCents());
        Instant now = Instant.now();
        PlatformCouponCostLedger row = new PlatformCouponCostLedger();
        row.setOrderId(order.getOrderId());
        row.setUserCouponId(order.getCouponId());
        row.setCouponDefId(couponDefId);
        row.setActivityId(activityId);
        row.setDeviceId(deviceId);
        row.setMerchantId(device.getMerchantId() != null && !device.getMerchantId().isBlank()
                ? device.getMerchantId() : order.getMerchantId());
        row.setCoopMode(PlatformCouponCostLedger.COOP_MODE_SELF);
        row.setCostType(PlatformCouponCostLedger.COST_TYPE_PLATFORM_COUPON);
        row.setOriginalCostCents(cost);
        row.setCurrentCostCents(cost);
        row.setRefundedCostCents(0);
        row.setOccurredAt(order.getCreatedAt() != null ? order.getCreatedAt() : now);
        row.setCreatedAt(now);
        row.setUpdatedAt(now);
        // CONCURRENCY: ON CONFLICT (order_id) DO NOTHING —— 幂等键=订单号，并发/重投不双记。
        ledgerMapper.insertIgnore(row);
    }

    /**
     * 退款/改单后同步台账：按订单当前券抵扣更新剩余成本与已冲回成本；无台账行的订单
     * （历史单 / 非自营 / 无券）直接跳过，不做历史回填。
     */
    public void syncCostForOrder(CabinetOrder order) {
        if (order == null || order.getOrderId() == null || order.getOrderId().isBlank()) {
            return;
        }
        PlatformCouponCostLedger existing = ledgerMapper.selectByOrderId(order.getOrderId());
        if (existing == null) {
            return;
        }
        int original = Math.max(0, existing.getOriginalCostCents());
        int current = Math.max(0, order.getCouponDiscountCents());
        int refunded = Math.max(0, original - current);
        if (current == existing.getCurrentCostCents() && refunded == existing.getRefundedCostCents()) {
            return;
        }
        // CONCURRENCY: 按 order_id 单行更新；退款/改单在订单锁内串行，等价条件重放不重复变更。
        ledgerMapper.updateCost(order.getOrderId(), current, refunded, Instant.now());
    }

    /**
     * 平台券成本报表：按 活动 × 券定义 聚合区间内订单数与成本（当前成本为退款冲回后的净额）。
     */
    @Transactional(readOnly = true)
    public PlatformCouponCostSummaryDto summary(LocalDate from, LocalDate to) {
        Range range = resolveRange(from, to);
        List<Map<String, Object>> rows =
                ledgerMapper.sumGroupedByActivityAndCoupon(range.start(), range.end());
        Set<Long> couponDefIds = new LinkedHashSet<>();
        Set<Long> activityIds = new LinkedHashSet<>();
        for (Map<String, Object> r : rows) {
            Long couponDefId = asLongOrNull(r.get("coupon_def_id"));
            Long activityId = asLongOrNull(r.get("activity_id"));
            if (couponDefId != null) {
                couponDefIds.add(couponDefId);
            }
            if (activityId != null) {
                activityIds.add(activityId);
            }
        }
        Map<Long, String> couponNames = new HashMap<>();
        if (!couponDefIds.isEmpty()) {
            for (CouponDefinition def : couponDefinitionMapper.selectBatchIds(couponDefIds)) {
                couponNames.put(def.getCouponDefId(), def.getCouponName());
            }
        }
        Map<Long, String> activityNames = new HashMap<>();
        if (!activityIds.isEmpty()) {
            for (PromotionActivity activity : activityMapper.selectBatchIds(activityIds)) {
                activityNames.put(activity.getActivityId(), activity.getActivityName());
            }
        }
        long orderCount = 0;
        long original = 0;
        long current = 0;
        long refunded = 0;
        List<PlatformCouponCostRowDto> out = new ArrayList<>(rows.size());
        for (Map<String, Object> r : rows) {
            Long couponDefId = asLongOrNull(r.get("coupon_def_id"));
            Long activityId = asLongOrNull(r.get("activity_id"));
            long rowOrders = asLong(r.get("order_count"));
            long rowOriginal = asLong(r.get("original_cost_cents"));
            long rowCurrent = asLong(r.get("current_cost_cents"));
            long rowRefunded = asLong(r.get("refunded_cost_cents"));
            orderCount += rowOrders;
            original += rowOriginal;
            current += rowCurrent;
            refunded += rowRefunded;
            out.add(new PlatformCouponCostRowDto(
                    activityId, activityId == null ? null : activityNames.get(activityId),
                    couponDefId, couponDefId == null ? null : couponNames.get(couponDefId),
                    rowOrders, rowOriginal, rowCurrent, rowRefunded));
        }
        return new PlatformCouponCostSummaryDto(orderCount, original, current, refunded, out);
    }

    /**
     * 平台券成本台账明细分页（按发生时间倒序）。
     */
    @Transactional(readOnly = true)
    public PageResult<PlatformCouponCostLedgerDto> ledger(LocalDate from, LocalDate to, int page, int size) {
        Range range = resolveRange(from, to);
        int p = Math.max(0, page);
        int s = Math.min(Math.max(size, 1), 100);
        IPage<PlatformCouponCostLedger> result = ledgerMapper.selectPage(new Page<>(p + 1L, s),
                Wrappers.<PlatformCouponCostLedger>lambdaQuery()
                        .ge(PlatformCouponCostLedger::getOccurredAt, range.start())
                        .lt(PlatformCouponCostLedger::getOccurredAt, range.end())
                        .orderByDesc(PlatformCouponCostLedger::getOccurredAt)
                        .orderByDesc(PlatformCouponCostLedger::getId));
        List<PlatformCouponCostLedger> records = result.getRecords() == null ? List.of() : result.getRecords();
        Set<Long> couponDefIds = new LinkedHashSet<>();
        Set<Long> activityIds = new LinkedHashSet<>();
        Set<String> deviceIds = new LinkedHashSet<>();
        for (PlatformCouponCostLedger row : records) {
            if (row.getCouponDefId() != null) {
                couponDefIds.add(row.getCouponDefId());
            }
            if (row.getActivityId() != null) {
                activityIds.add(row.getActivityId());
            }
            if (row.getDeviceId() != null && !row.getDeviceId().isBlank()) {
                deviceIds.add(row.getDeviceId());
            }
        }
        Map<Long, String> couponNames = new HashMap<>();
        if (!couponDefIds.isEmpty()) {
            for (CouponDefinition def : couponDefinitionMapper.selectBatchIds(couponDefIds)) {
                couponNames.put(def.getCouponDefId(), def.getCouponName());
            }
        }
        Map<Long, String> activityNames = new HashMap<>();
        if (!activityIds.isEmpty()) {
            for (PromotionActivity activity : activityMapper.selectBatchIds(activityIds)) {
                activityNames.put(activity.getActivityId(), activity.getActivityName());
            }
        }
        Map<String, String> deviceNames = new HashMap<>();
        if (!deviceIds.isEmpty()) {
            for (DeviceInfo device : deviceInfoMapper.selectBatchIds(deviceIds)) {
                deviceNames.put(device.getDeviceId(), device.getDeviceName());
            }
        }
        List<PlatformCouponCostLedgerDto> items = new ArrayList<>(records.size());
        for (PlatformCouponCostLedger row : records) {
            items.add(new PlatformCouponCostLedgerDto(
                    row.getId(),
                    row.getOrderId(),
                    row.getUserCouponId(),
                    row.getCouponDefId(),
                    row.getCouponDefId() == null ? null : couponNames.get(row.getCouponDefId()),
                    row.getActivityId(),
                    row.getActivityId() == null ? null : activityNames.get(row.getActivityId()),
                    row.getDeviceId(),
                    row.getDeviceId() == null ? null : deviceNames.get(row.getDeviceId()),
                    row.getMerchantId(),
                    row.getCoopMode(),
                    row.getCostType(),
                    row.getOriginalCostCents(),
                    row.getCurrentCostCents(),
                    row.getRefundedCostCents(),
                    row.getOccurredAt()));
        }
        return new PageResult<>(items, p, s, result.getTotal());
    }

    private record Range(Instant start, Instant end) {}

    private static Range resolveRange(LocalDate from, LocalDate to) {
        LocalDate today = LocalDate.now(ZONE);
        LocalDate startDate = from != null ? from : today.minusDays(DEFAULT_DAYS - 1L);
        LocalDate endDate = to != null ? to : today;
        if (startDate.isAfter(endDate)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "开始日期不能晚于结束日期");
        }
        return new Range(startDate.atStartOfDay(ZONE).toInstant(),
                endDate.plusDays(1).atStartOfDay(ZONE).toInstant());
    }

    private static Long asLongOrNull(Object v) {
        return v instanceof Number n ? n.longValue() : null;
    }

    private static long asLong(Object v) {
        return v instanceof Number n ? n.longValue() : 0L;
    }
}
