package com.aicabinet.trade.service;

import com.aicabinet.common.dto.InventoryLossRateRowDto;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.InventoryLossRateMapper;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * 货损率只读报表（2026-12-24 拍板：先只读建基线，红线/归责等基线出来再定）。
 *
 * <p>口径见 {@link InventoryLossRateRowDto}。本服务只读聚合，不写账、不改报损/出库记录。
 * 月份按 Asia/Shanghai 日历月（与月结账期同口径），不用裸 {@code YearMonth.now()}。</p>
 */
@Service
public class InventoryLossRateService {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter MONTH_FMT = DateTimeFormatter.ofPattern("yyyy-MM");

    public static final String GROUP_DEVICE = "DEVICE";
    public static final String GROUP_OPERATOR = "OPERATOR";

    private final InventoryLossRateMapper lossRateMapper;
    private final DeviceInfoMapper deviceInfoMapper;
    private final MerchantScopeService merchantScopeService;

    public InventoryLossRateService(InventoryLossRateMapper lossRateMapper,
                                    DeviceInfoMapper deviceInfoMapper,
                                    MerchantScopeService merchantScopeService) {
        this.lossRateMapper = lossRateMapper;
        this.deviceInfoMapper = deviceInfoMapper;
        this.merchantScopeService = merchantScopeService;
    }

    /**
     * @param month   yyyy-MM，空 = 当月（Asia/Shanghai）
     * @param groupBy DEVICE（按柜）/ OPERATOR（按报损操作人），空 = DEVICE
     */
    @Transactional(readOnly = true)
    public List<InventoryLossRateRowDto> monthlyLossRate(String month, String groupBy) {
        return monthlyLossRate(null, month, groupBy);
    }

    /** 带操作人设备范围：分子分母同一下推集合，空范围直接空报表。 */
    @Transactional(readOnly = true)
    public List<InventoryLossRateRowDto> monthlyLossRate(Long operatorId, String month, String groupBy) {
        java.util.Collection<String> deviceIds =
                merchantScopeService.pushdownDeviceIds(operatorId, null);
        if (deviceIds != null && deviceIds.isEmpty()) {
            // 仍校验 month/groupBy 合法性，避免空范围掩盖参数错误
            parseMonth(month);
            String g = groupBy == null || groupBy.isBlank() ? GROUP_DEVICE
                    : groupBy.trim().toUpperCase(Locale.ROOT);
            if (!GROUP_DEVICE.equals(g) && !GROUP_OPERATOR.equals(g)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "groupBy 必须是 DEVICE 或 OPERATOR");
            }
            return List.of();
        }
        YearMonth ym = parseMonth(month);
        String group = groupBy == null || groupBy.isBlank()
                ? GROUP_DEVICE : groupBy.trim().toUpperCase(Locale.ROOT);
        if (!GROUP_DEVICE.equals(group) && !GROUP_OPERATOR.equals(group)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "groupBy 必须是 DEVICE 或 OPERATOR");
        }
        Instant from = ym.atDay(1).atStartOfDay(ZONE).toInstant();
        Instant to = ym.plusMonths(1).atDay(1).atStartOfDay(ZONE).toInstant();
        if (GROUP_OPERATOR.equals(group)) {
            List<Map<String, Object>> writeOffs = nullToEmpty(lossRateMapper.writeOffByOperator(from, to, deviceIds));
            List<Map<String, Object>> totals = nullToEmpty(lossRateMapper.outboundTotal(from, to, deviceIds));
            return mergeOperatorRows(ym.format(MONTH_FMT), writeOffs,
                    totals.isEmpty() ? Map.of() : totals.get(0));
        }
        List<Map<String, Object>> writeOffs = nullToEmpty(lossRateMapper.writeOffByDevice(from, to, deviceIds));
        List<Map<String, Object>> outbound = nullToEmpty(lossRateMapper.outboundByDevice(from, to, deviceIds));
        Map<String, String> deviceNames = new LinkedHashMap<>();
        List<String> rowDeviceIds = new ArrayList<>();
        for (Map<String, Object> r : writeOffs) {
            addDeviceId(rowDeviceIds, r.get("device_id"));
        }
        for (Map<String, Object> r : outbound) {
            addDeviceId(rowDeviceIds, r.get("device_id"));
        }
        if (!rowDeviceIds.isEmpty()) {
            for (DeviceInfo d : deviceInfoMapper.selectBatchIds(rowDeviceIds)) {
                deviceNames.put(d.getDeviceId(), d.getDeviceName());
            }
        }
        return mergeDeviceRows(ym.format(MONTH_FMT), writeOffs, outbound, deviceNames);
    }

    static YearMonth parseMonth(String month) {
        if (month == null || month.isBlank()) {
            return YearMonth.now(ZONE);
        }
        try {
            return YearMonth.parse(month.trim(), MONTH_FMT);
        } catch (DateTimeParseException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "month 格式应为 yyyy-MM");
        }
    }

    /** 纯合并（单测钉口径）：报损与出库按柜取并集，无报损的柜也出行（率=0 是真实基线）。 */
    static List<InventoryLossRateRowDto> mergeDeviceRows(String month,
                                                         List<Map<String, Object>> writeOffs,
                                                         List<Map<String, Object>> outbound,
                                                         Map<String, String> deviceNames) {
        Map<String, Map<String, Object>> woByDevice = indexBy(writeOffs, "device_id");
        Map<String, Map<String, Object>> outByDevice = indexBy(outbound, "device_id");
        LinkedHashMap<String, Boolean> keys = new LinkedHashMap<>();
        woByDevice.keySet().forEach(k -> keys.put(k, Boolean.TRUE));
        outByDevice.keySet().forEach(k -> keys.put(k, Boolean.TRUE));
        List<InventoryLossRateRowDto> rows = new ArrayList<>();
        for (String deviceId : keys.keySet()) {
            Map<String, Object> wo = woByDevice.getOrDefault(deviceId, Map.of());
            Map<String, Object> out = outByDevice.getOrDefault(deviceId, Map.of());
            long writeOffCost = asLong(wo.get("write_off_cost_cents"));
            long outboundCost = asLong(out.get("outbound_cost_cents"));
            rows.add(new InventoryLossRateRowDto(
                    month, GROUP_DEVICE, deviceId,
                    deviceNames == null ? null : deviceNames.get(deviceId), null,
                    asLong(wo.get("write_off_count")), asLong(wo.get("write_off_qty")),
                    writeOffCost, asLong(wo.get("missing_cost_count")),
                    asLong(out.get("outbound_qty")), outboundCost,
                    asLong(out.get("outbound_line_count")), asLong(out.get("costed_line_count")),
                    lossRateBps(writeOffCost, outboundCost), "DEVICE"));
        }
        rows.sort(Comparator.comparingLong(InventoryLossRateRowDto::writeOffCostCents).reversed()
                .thenComparing(InventoryLossRateRowDto::deviceId));
        return rows;
    }

    /** 按人合并：分母=当月全柜出库成本（贡献率，非个人考核率，见 DTO 注释）。 */
    static List<InventoryLossRateRowDto> mergeOperatorRows(String month,
                                                           List<Map<String, Object>> writeOffs,
                                                           Map<String, Object> outboundTotal) {
        long outboundCost = asLong(outboundTotal.get("outbound_cost_cents"));
        List<InventoryLossRateRowDto> rows = new ArrayList<>();
        for (Map<String, Object> wo : writeOffs) {
            long writeOffCost = asLong(wo.get("write_off_cost_cents"));
            rows.add(new InventoryLossRateRowDto(
                    month, GROUP_OPERATOR, null, null,
                    asLongOrNull(wo.get("operator_id")),
                    asLong(wo.get("write_off_count")), asLong(wo.get("write_off_qty")),
                    writeOffCost, asLong(wo.get("missing_cost_count")),
                    asLong(outboundTotal.get("outbound_qty")), outboundCost,
                    asLong(outboundTotal.get("outbound_line_count")),
                    asLong(outboundTotal.get("costed_line_count")),
                    lossRateBps(writeOffCost, outboundCost), "MONTH_TOTAL"));
        }
        rows.sort(Comparator.comparingLong(InventoryLossRateRowDto::writeOffCostCents).reversed());
        return rows;
    }

    /** 货损率万分比（四舍五入）；分母 ≤0 返回 null，不伪造 0%。 */
    static Integer lossRateBps(long writeOffCostCents, long outboundCostCents) {
        if (outboundCostCents <= 0) {
            return null;
        }
        return (int) Math.round(writeOffCostCents * 10_000.0 / outboundCostCents);
    }

    private static Map<String, Map<String, Object>> indexBy(List<Map<String, Object>> rows, String key) {
        Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) {
            Object v = r.get(key);
            if (v != null && !v.toString().isBlank()) {
                out.put(v.toString(), r);
            }
        }
        return out;
    }

    private static void addDeviceId(List<String> ids, Object v) {
        if (v != null && !v.toString().isBlank() && !ids.contains(v.toString())) {
            ids.add(v.toString());
        }
    }

    private static List<Map<String, Object>> nullToEmpty(List<Map<String, Object>> rows) {
        return rows == null ? List.of() : rows;
    }

    private static long asLong(Object v) {
        return v instanceof Number n ? n.longValue() : 0L;
    }

    private static Long asLongOrNull(Object v) {
        return v instanceof Number n ? n.longValue() : null;
    }
}
