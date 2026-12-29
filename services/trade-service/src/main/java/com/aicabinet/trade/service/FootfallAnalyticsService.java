package com.aicabinet.trade.service;

import com.aicabinet.common.dto.FootfallAnalyticsDto;
import com.aicabinet.common.dto.FootfallDeviceDto;
import com.aicabinet.common.dto.FootfallOverviewDto;
import com.aicabinet.common.dto.HourlyHeatDto;
import com.aicabinet.common.dto.SkuHeatDto;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.mapper.CabinetOrderLineMapper;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 客流 / 时段热区 / 坪效分析：以开门会话为客流、支付订单为转化，输出柜机坪效排行、
 * 24 小时时段热力与商品热区。
 * 口径（2026-12-28 审查统一）：窗口为 Asia/Shanghai 自然日（days=1 即今天 00:00 起，
 * 不是滚动 24 小时）；订单只计 {@link CommissionBaseCalc#COUNTABLE_STATUSES}
 * （PAID/COMPLETED/PARTIAL_REFUNDED，只认 PAID 会让订单完结后从统计里消失），
 * 营收/客单为净额（冻结毛额−退款，{@link CommissionBaseCalc#netCents}），
 * SKU 热区同走可计状态净额分摊，不再把未支付/取消/全额退款单算销量。
 * 本系统无柜机面积字段，「坪效」是单柜净营收排行，不是元/㎡。
 * 🔴 热区只到商品维度：本系统是开门柜，订单行不带货道坐标；货道级热区读面已按
 * 「开门柜不设货道概念」的口径整体移除（2026-11-04），别再往回加。
 */
@Service
public class FootfallAnalyticsService {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final ShoppingSessionMapper sessionRepository;
    private final CabinetOrderMapper orderRepository;
    private final CabinetOrderLineMapper orderLineRepository;
    private final DeviceInfoMapper deviceRepository;
    private final MerchantScopeService merchantScopeService;

    @org.springframework.beans.factory.annotation.Autowired
    public FootfallAnalyticsService(ShoppingSessionMapper sessionRepository,
                                    CabinetOrderMapper orderRepository,
                                    CabinetOrderLineMapper orderLineRepository,
                                    DeviceInfoMapper deviceRepository,
                                    MerchantScopeService merchantScopeService) {
        this.sessionRepository = sessionRepository;
        this.orderRepository = orderRepository;
        this.orderLineRepository = orderLineRepository;
        this.deviceRepository = deviceRepository;
        this.merchantScopeService = merchantScopeService;
    }

    /** 测试构造：无范围服务时按全平台（生产走五参构造）。 */
    FootfallAnalyticsService(ShoppingSessionMapper sessionRepository,
                             CabinetOrderMapper orderRepository,
                             CabinetOrderLineMapper orderLineRepository,
                             DeviceInfoMapper deviceRepository) {
        this(sessionRepository, orderRepository, orderLineRepository, deviceRepository, null);
    }

    @Transactional(readOnly = true)
    public FootfallAnalyticsDto analytics(int days, int deviceLimit, int skuLimit) {
        return analytics(null, days, deviceLimit, skuLimit);
    }

    /**
     * 第15轮：带操作人范围——此前客流分析恒全平台，域受限账号能看到别家柜机
     * 排行/营收/商品热区。订单与柜机清单按范围过滤，开门数按范围柜机求和，
     * SKU 热区走已有的按设备范围查询。
     */
    @Transactional(readOnly = true)
    public FootfallAnalyticsDto analytics(Long operatorId, int days, int deviceLimit, int skuLimit) {
        // 🔴 fail-closed：生产构造带范围服务时 operatorId 缺失不得回落全平台
        //（空参=全局正是范围绕过）；仅无范围服务的测试构造允许 null。
        if (operatorId == null && merchantScopeService != null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "未登录");
        }
        int d = Math.max(1, Math.min(days, 90));
        LocalDate today = LocalDate.now(ZONE);
        Instant since = today.minusDays(d - 1L).atStartOfDay(ZONE).toInstant();
        Instant until = today.plusDays(1).atStartOfDay(ZONE).toInstant();
        java.util.Set<String> scopedDevices = operatorId == null || merchantScopeService == null
                ? null : merchantScopeService.allowedDeviceIds(operatorId);
        // 7-7：三统计统一 [since, until) 上界，未来日期行不再进窗口
        List<CabinetOrder> paidOrders = orderRepository.findByStatusInAndCreatedAtBetween(
                CommissionBaseCalc.COUNTABLE_STATUSES, since, until);
        if (scopedDevices != null) {
            paidOrders = paidOrders.stream()
                    .filter(o -> scopedDevices.contains(o.getDeviceId()))
                    .toList();
        }
        long opens = scopedDevices == null
                ? sessionRepository.countByCreatedAtBetween(since, until)
                : scopedDevices.isEmpty() ? 0
                : sessionRepository.countByDeviceIdInAndCreatedAtBetween(scopedDevices, since, until);
        long orders = paidOrders.size();
        long revenue = paidOrders.stream().mapToLong(CommissionBaseCalc::netCents).sum();
        long repeatBuyers = countRepeatBuyers(paidOrders);

        // R20 P2-17：柜机清单只取一次（原来 overview 取一次、下面循环又取一次），
        // 每台柜机的开门数改成一条 group-by 取回——原实现是「柜机数」次 count 查询。
        List<DeviceInfo> allDevices = deviceRepository.findAllOrderByDeviceIdAsc();
        if (scopedDevices != null) {
            allDevices = allDevices.stream()
                    .filter(dev -> scopedDevices.contains(dev.getDeviceId()))
                    .toList();
        }

        FootfallOverviewDto overview = new FootfallOverviewDto(
                opens, orders, revenue,
                opens == 0 ? 0 : round2(orders * 100.0 / opens),
                orders == 0 ? 0 : Math.round(revenue / (double) orders),
                repeatBuyers,
                allDevices.size());

        Map<String, long[]> perDevice = bucketByDevice(paidOrders);
        Map<String, Long> opensByDevice = new HashMap<>();
        for (Map<String, Object> agg : sessionRepository.countOpensGroupByDeviceBetween(since, until)) {
            Object deviceId = agg.get("device_id");
            Object opensOfDevice = agg.get("opens");
            if (deviceId != null && opensOfDevice instanceof Number n) {
                opensByDevice.put(String.valueOf(deviceId), n.longValue());
            }
        }
        List<FootfallDeviceDto> devices = new ArrayList<>();
        java.util.Set<String> listedDeviceIds = new java.util.HashSet<>();
        for (DeviceInfo device : allDevices) {
            listedDeviceIds.add(device.getDeviceId());
            long deviceOpens = opensByDevice.getOrDefault(device.getDeviceId(), 0L);
            long[] agg = perDevice.getOrDefault(device.getDeviceId(), new long[]{0, 0});
            devices.add(new FootfallDeviceDto(
                    device.getDeviceId(),
                    device.getDeviceName() != null ? device.getDeviceName() : device.getDeviceId(),
                    deviceOpens,
                    agg[0],
                    agg[1],
                    deviceOpens == 0 ? 0 : round2(agg[0] * 100.0 / deviceOpens),
                    agg[1]));
        }
        // 总览含已删除/未登记柜机的开门与订单；排行不补行则两处永远对不上且无提示。
        // 补行以编号为名（域受限时只补范围内编号，group-by 的范围外行不进榜）。
        java.util.Set<String> unlisted = new java.util.TreeSet<>();
        unlisted.addAll(perDevice.keySet());
        unlisted.addAll(opensByDevice.keySet());
        unlisted.removeAll(listedDeviceIds);
        if (scopedDevices != null) {
            unlisted.retainAll(scopedDevices);
        }
        for (String deviceId : unlisted) {
            long deviceOpens = opensByDevice.getOrDefault(deviceId, 0L);
            long[] agg = perDevice.getOrDefault(deviceId, new long[]{0, 0});
            devices.add(new FootfallDeviceDto(
                    deviceId, deviceId, deviceOpens, agg[0], agg[1],
                    deviceOpens == 0 ? 0 : round2(agg[0] * 100.0 / deviceOpens), agg[1]));
        }
        devices.sort(Comparator.comparingLong(FootfallDeviceDto::revenueCents).reversed());
        int dl = Math.max(1, Math.min(deviceLimit, 200));
        if (devices.size() > dl) {
            devices = devices.subList(0, dl);
        }

        List<HourlyHeatDto> hourly = bucketByHour(paidOrders);
        List<SkuHeatDto> skus = skuHeat(since, until, skuLimit, scopedDevices);
        return new FootfallAnalyticsDto(overview, devices, hourly, skus);
    }

    private static long countRepeatBuyers(List<CabinetOrder> paidOrders) {
        Map<Long, Integer> byUser = new HashMap<>();
        for (CabinetOrder order : paidOrders) {
            // userId 为空的历史/游客单不能合并成一个「复购用户」
            if (order.getUserId() == null) {
                continue;
            }
            byUser.merge(order.getUserId(), 1, Integer::sum);
        }
        long repeat = 0;
        for (int c : byUser.values()) {
            if (c >= 2) {
                repeat++;
            }
        }
        return repeat;
    }

    private static Map<String, long[]> bucketByDevice(List<CabinetOrder> paidOrders) {
        Map<String, long[]> map = new HashMap<>();
        for (CabinetOrder order : paidOrders) {
            if (order.getDeviceId() == null) {
                continue;
            }
            long[] agg = map.computeIfAbsent(order.getDeviceId(), k -> new long[]{0, 0});
            agg[0]++;
            agg[1] += CommissionBaseCalc.netCents(order);
        }
        return map;
    }

    private static List<HourlyHeatDto> bucketByHour(List<CabinetOrder> paidOrders) {
        long[] ordersByHour = new long[24];
        long[] revenueByHour = new long[24];
        for (CabinetOrder order : paidOrders) {
            if (order.getCreatedAt() == null) {
                continue;
            }
            int hour = LocalDateTime.ofInstant(order.getCreatedAt(), ZONE).getHour();
            ordersByHour[hour]++;
            revenueByHour[hour] += CommissionBaseCalc.netCents(order);
        }
        List<HourlyHeatDto> out = new ArrayList<>(24);
        for (int h = 0; h < 24; h++) {
            out.add(new HourlyHeatDto(h, ordersByHour[h], revenueByHour[h]));
        }
        return out;
    }

    private List<SkuHeatDto> skuHeat(Instant since, Instant until, int limit,
                                     java.util.Set<String> scopedDevices) {
        int lim = Math.max(1, Math.min(limit, 100));
        if (scopedDevices != null && scopedDevices.isEmpty()) {
            return List.of();
        }
        // 可计状态净额分摊（c3=毛额分摊，c6=退款分摊，净=c3-c6）；旧 skuBreakdownSince
        // 无状态过滤，未支付/取消/全额退款单也算销量，与总览支付订单口径打架。
        // scopedDevices=null 表示不限（XML 空集/空参才跳过谓词，空集已在上面短路）。
        List<Object[]> rows = orderLineRepository.skuBreakdownByDevicesBetween(
                scopedDevices, since, until,
                CommissionBaseCalc.COUNTABLE_STATUSES, CommissionBaseCalc.COUNTABLE_STATUSES);
        // SQL 按 (sku_id, sku_name) 分组，商品改名后同一 SKU 裂成多行进 TOP20；按 skuId 合并。
        Map<String, SkuHeatDto> bySku = new java.util.LinkedHashMap<>();
        for (Object[] row : rows) {
            String skuId = (String) row[0];
            if (skuId == null) {
                continue;
            }
            long qty = row[2] instanceof Number n ? n.longValue() : 0L;
            long gross = row[3] instanceof Number n ? n.longValue() : 0L;
            long refunded = row.length > 6 && row[6] instanceof Number n ? n.longValue() : 0L;
            long net = gross - refunded;
            bySku.merge(skuId,
                    new SkuHeatDto(skuId, (String) row[1], qty, net),
                    (a, b) -> new SkuHeatDto(skuId,
                            b.revenueCents() > a.revenueCents() ? b.skuName() : a.skuName(),
                            a.qtySold() + b.qtySold(),
                            a.revenueCents() + b.revenueCents()));
        }
        List<SkuHeatDto> out = new ArrayList<>(bySku.values());
        out.sort(Comparator.comparingLong(SkuHeatDto::revenueCents).reversed());
        return out.size() > lim ? out.subList(0, lim) : out;
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
