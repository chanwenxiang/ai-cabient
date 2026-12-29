package com.aicabinet.trade.service;

import com.aicabinet.common.dto.PageResult;
import com.aicabinet.trade.domain.WarehouseInTransit;
import com.aicabinet.trade.domain.WarehouseOutboundLine;
import com.aicabinet.trade.mapper.WarehouseInTransitMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
public class InTransitService {

    private static final Logger log = LoggerFactory.getLogger(InTransitService.class);
    private static final String STATUS_IN_TRANSIT = "IN_TRANSIT";
    private static final String STATUS_RECEIVED = "RECEIVED";

    private final WarehouseInTransitMapper transitRepository;
    private final DistributedLockService distributedLockService;
    private final DisplaySnapshotHelper displaySnapshotHelper;
    private final InTransitService self;

    public InTransitService(WarehouseInTransitMapper transitRepository,
                            DistributedLockService distributedLockService,
                            DisplaySnapshotHelper displaySnapshotHelper,
                            @Lazy InTransitService self) {
        this.transitRepository = transitRepository;
        this.distributedLockService = distributedLockService;
        this.displaySnapshotHelper = displaySnapshotHelper;
        this.self = self;
    }

    @Transactional
    public void recordFromOutbound(Long outboundId, List<WarehouseOutboundLine> lines) {
        if (outboundId == null || lines == null || lines.isEmpty()) {
            return;
        }
        Set<String> deviceIds = new HashSet<>();
        for (WarehouseOutboundLine line : lines) {
            if (line.getDeviceId() != null && !line.getDeviceId().isBlank() && line.getQuantity() > 0) {
                deviceIds.add(line.getDeviceId().trim());
            }
        }
        for (String deviceId : deviceIds) {
            runWithInTransitLock(outboundId, deviceId, () -> {
                doRecordFromOutboundForDevice(outboundId, deviceId, lines);
                return null;
            });
        }
    }

    private void doRecordFromOutboundForDevice(Long outboundId, String deviceId, List<WarehouseOutboundLine> lines) {
        // 审计批次4：幂等守卫——同一 outbound+device 已有在途行则整体跳过（当前唯一调用方
        // 持出库行锁，此处为多调用方/重试场景的兜底，防双记在途虚库存）。
        if (transitRepository.existsByOutboundIdAndDeviceIdAndStatus(outboundId, deviceId, STATUS_IN_TRANSIT)) {
            log.warn("in-transit rows already exist for outbound={} device={} — skip re-record", outboundId, deviceId);
            return;
        }
        for (WarehouseOutboundLine line : lines) {
            if (line.getDeviceId() != null && !line.getDeviceId().isBlank()
                    && line.getQuantity() > 0
                    && deviceId.equals(line.getDeviceId().trim())) {
                WarehouseInTransit transit = new WarehouseInTransit();
                transit.setOutboundId(outboundId);
                transit.setDeviceId(deviceId);
                transit.setSkuId(line.getSkuId());
                transit.setBatchNo(line.getBatchNo());
                transit.setQuantity(line.getQuantity());
                transit.setStatus(STATUS_IN_TRANSIT);
                transitRepository.save(transit);
            }
        }
        log.info("in-transit recorded outboundId={} deviceId={}", outboundId, deviceId);
    }

    @Transactional
    public int receiveForDevice(Long outboundId, String deviceId) {
        if (outboundId == null || deviceId == null || deviceId.isBlank()) {
            return 0;
        }
        return runWithInTransitLock(outboundId, deviceId.trim(),
                () -> doReceiveForDevice(outboundId, deviceId.trim()));
    }

    private int doReceiveForDevice(Long outboundId, String deviceId) {
        List<WarehouseInTransit> rows = transitRepository.findByOutboundIdAndDeviceIdAndStatusForUpdate(
                outboundId, deviceId, STATUS_IN_TRANSIT);
        Instant now = Instant.now();
        for (WarehouseInTransit row : rows) {
            row.setStatus(STATUS_RECEIVED);
            row.setReceivedAt(now);
            transitRepository.save(row);
        }
        if (!rows.isEmpty()) {
            log.info("in-transit received outboundId={} deviceId={} rows={}", outboundId, deviceId, rows.size());
        }
        return rows.size();
    }

    @Transactional(readOnly = true)
    public boolean hasOpenForDevice(Long outboundId, String deviceId) {
        if (outboundId == null || deviceId == null || deviceId.isBlank()) {
            return false;
        }
        return transitRepository.existsByOutboundIdAndDeviceIdAndStatus(
                outboundId, deviceId.trim(), STATUS_IN_TRANSIT);
    }

    /** 取消未签收的在途行（空任务/未签到清理用），不回写柜机库存。 */
    @Transactional
    public int cancelOpenForDevice(Long outboundId, String deviceId) {
        if (outboundId == null || deviceId == null || deviceId.isBlank()) {
            return 0;
        }
        return runWithInTransitLock(outboundId, deviceId.trim(),
                () -> doCancelOpenForDevice(outboundId, deviceId.trim()));
    }

    private int doCancelOpenForDevice(Long outboundId, String deviceId) {
        List<WarehouseInTransit> rows = transitRepository.findByOutboundIdAndDeviceIdAndStatusForUpdate(
                outboundId, deviceId, STATUS_IN_TRANSIT);
        for (WarehouseInTransit row : rows) {
            row.setStatus("CANCELLED");
            transitRepository.save(row);
        }
        if (!rows.isEmpty()) {
            log.info("in-transit cancelled outboundId={} deviceId={} rows={}", outboundId, deviceId, rows.size());
        }
        return rows.size();
    }

    @Transactional(readOnly = true)
    public Map<String, Integer> qtyBySkuForDevice(String deviceId) {
        Map<String, Integer> bySku = new HashMap<>();
        if (deviceId == null || deviceId.isBlank()) {
            return bySku;
        }
        for (WarehouseInTransit row : transitRepository.findByDeviceIdAndStatus(deviceId.trim(), STATUS_IN_TRANSIT)) {
            bySku.merge(row.getSkuId(), row.getQuantity(), Integer::sum);
        }
        return bySku;
    }

    /**
     * 台账可补容量口径专用：本机在途量但**排除指定出库单**。
     * 为什么不能直接用 {@link #qtyBySkuForDevice}：补货提交校验时，本任务自己的出库已经在途，
     * 若计入会把「本任务正在补的量」既当作占位又当作提交，双重扣减后任务建议量本身都过不了闸
     * （EG943322621391：台账可补 2、本任务出库在途 2，含自身口径算出余量 0）。
     * 排除后语义 = capacity − 在架 − **别人**占的在途 = 本任务还能补多少。
     */
    @Transactional(readOnly = true)
    public Map<String, Integer> qtyBySkuForDeviceExcludingOutbound(String deviceId, Long excludeOutboundId) {
        Map<String, Integer> bySku = new HashMap<>();
        if (deviceId == null || deviceId.isBlank()) {
            return bySku;
        }
        for (WarehouseInTransit row : transitRepository.findByDeviceIdAndStatus(deviceId.trim(), STATUS_IN_TRANSIT)) {
            if (excludeOutboundId != null && excludeOutboundId.equals(row.getOutboundId())) {
                continue;
            }
            bySku.merge(row.getSkuId(), row.getQuantity(), Integer::sum);
        }
        return bySku;
    }

    /**
     * 领货未上柜全量：设备范围下推（`null`=不限，空集=无可见柜机）。
     * R23X C44：本方法族此前**不接收 operatorId**，运营不传 deviceId 即返回全平台在途行。
     */
    @Transactional(readOnly = true)
    public List<com.aicabinet.common.dto.WarehouseInTransitDto> listInTransit(
            java.util.Collection<String> deviceIds) {
        return self.listInTransitPage(deviceIds, 0, 500).items();
    }

    @Transactional(readOnly = true)
    public PageResult<com.aicabinet.common.dto.WarehouseInTransitDto> listInTransitPage(
            java.util.Collection<String> deviceIds, int page, int size) {
        return listInTransitPage(deviceIds, false, page, size);
    }

    /** 领货未上柜超时口径：与前端 TRANSIT_OVERDUE_HOURS、OpsWorkbenchQueryService 均为 24h。 */
    static final long TRANSIT_OVERDUE_HOURS = 24;

    /** D28-B5：overdueOnly 时 createdAt 截止＝now-24h，筛选在服务端完成（别再客户端过滤分页页）。 */
    @Transactional(readOnly = true)
    public PageResult<com.aicabinet.common.dto.WarehouseInTransitDto> listInTransitPage(
            java.util.Collection<String> deviceIds, boolean overdueOnly, int page, int size) {
        return listInTransitPage(deviceIds, overdueOnly, null, page, size);
    }

    /** outboundId 下钻版：与 overdueOnly 可叠加，设备范围语义不变。 */
    @Transactional(readOnly = true)
    public PageResult<com.aicabinet.common.dto.WarehouseInTransitDto> listInTransitPage(
            java.util.Collection<String> deviceIds, boolean overdueOnly, Long outboundId,
            int page, int size) {
        return listInTransitPage(deviceIds, overdueOnly, outboundId, null, page, size);
    }

    @Transactional(readOnly = true)
    public PageResult<com.aicabinet.common.dto.WarehouseInTransitDto> listInTransitPage(
            java.util.Collection<String> deviceIds, boolean overdueOnly, Long outboundId,
            String keyword, int page, int size) {
        int p = Math.max(page, 0);
        int s = Math.min(Math.max(size, 1), 100);
        java.time.Instant createdBefore =
                overdueOnly ? java.time.Instant.now().minus(TRANSIT_OVERDUE_HOURS, java.time.temporal.ChronoUnit.HOURS)
                        : null;
        var result = transitRepository.searchPage(deviceIds, STATUS_IN_TRANSIT, createdBefore, outboundId, keyword, p, s);
        List<com.aicabinet.common.dto.WarehouseInTransitDto> items = result.getRecords().stream()
                .map(this::toDto)
                .toList();
        return new PageResult<>(items, p, s, result.getTotal());
    }

    static String inTransitLockKey(Long outboundId, String deviceId) {
        return "in-transit:" + outboundId + ":" + deviceId;
    }

    private <T> T runWithInTransitLock(Long outboundId, String deviceId, java.util.function.Supplier<T> action) {
        if (!distributedLockService.tryLock(inTransitLockKey(outboundId, deviceId), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该出库单的领货交接正在处理中，请稍后重试");
        }
        try {
            return action.get();
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            distributedLockService.unlock(inTransitLockKey(outboundId, deviceId));
        }
    }

    private com.aicabinet.common.dto.WarehouseInTransitDto toDto(WarehouseInTransit row) {
        return new com.aicabinet.common.dto.WarehouseInTransitDto(
                row.getTransitId(), row.getOutboundId(), row.getDeviceId(), row.getSkuId(),
                row.getBatchNo(), row.getQuantity(), row.getStatus(),
                row.getCreatedAt(), row.getReceivedAt(),
                displaySnapshotHelper.resolveDeviceName(row.getDeviceId())
        );
    }
}
