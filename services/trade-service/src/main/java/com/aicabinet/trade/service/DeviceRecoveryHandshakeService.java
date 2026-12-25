package com.aicabinet.trade.service;

import com.aicabinet.common.enums.SessionState;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.JiangyiDevice;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.JiangyiDeviceMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * 设备恢复对账握手：重连/开机时上报门磁/锁状态与拓扑版本，云端核对一致性。
 *
 * <p>字段全部复用既有口径，不臆造厂商协议：{@code doorState}/{@code lockState}
 * 取值 open/close（V402 getDoorInfo/getDoorState 落 {@code device_info}），
 * {@code topologyVersion} 对 {@code jiangyi_device.topology_version}（V594 建档版本）。
 *
 * <p>厂商缺口（接口先行）：将邑固件目前不在重连/开机时主动上报这三项——门状态靠
 * 云端 getDoorState 触发回执、拓扑版本固件不回读。字段全可空：缺失只记入响应
 * {@code gaps} 不判不一致、不锁机；等厂商信号接通后同一接口直接生效。
 *
 * <p>不一致处置：营业锁机（已锁则不覆盖原锁因）+ 异常卡（dedupScope 独立，
 * 不与离线自动锁卡互相吞没）。锁因不写 OFFLINE——对账不一致不能被「稳定在线
 * 自动解锁」误解，须人工核对后解锁；也不冒充 MAINTENANCE/MANUAL。
 * 对账一致时自动关闭此前的不一致异常卡。
 */
@Service
public class DeviceRecoveryHandshakeService {

    private static final Logger log = LoggerFactory.getLogger(DeviceRecoveryHandshakeService.class);

    static final String MISMATCH_TITLE = "设备恢复对账不一致";
    static final String LOCK_REASON = "恢复对账不一致自动停售";

    private final DeviceInfoMapper deviceRepository;
    private final JiangyiDeviceMapper jiangyiDeviceRepository;
    private final ShoppingSessionMapper sessionRepository;
    private final DeviceSalesLockService salesLockService;
    private final OpsExceptionService opsExceptionService;

    public DeviceRecoveryHandshakeService(DeviceInfoMapper deviceRepository,
                                          JiangyiDeviceMapper jiangyiDeviceRepository,
                                          ShoppingSessionMapper sessionRepository,
                                          DeviceSalesLockService salesLockService,
                                          OpsExceptionService opsExceptionService) {
        this.deviceRepository = deviceRepository;
        this.jiangyiDeviceRepository = jiangyiDeviceRepository;
        this.sessionRepository = sessionRepository;
        this.salesLockService = salesLockService;
        this.opsExceptionService = opsExceptionService;
    }

    public record HandshakeRequest(String doorState, String lockState, Integer topologyVersion) {}

    public record HandshakeResult(String deviceId, boolean consistent,
                                  List<String> mismatches, List<String> gaps,
                                  boolean salesLocked) {}

    public HandshakeResult handshake(String deviceId, HandshakeRequest request) {
        if (deviceId == null || deviceId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "设备不存在");
        }
        DeviceInfo device = deviceRepository.selectById(deviceId);
        if (device == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "设备不存在");
        }
        HandshakeRequest req = request != null ? request : new HandshakeRequest(null, null, null);
        String doorState = normalizeState(req.doorState(), "doorState");
        String lockState = normalizeState(req.lockState(), "lockState");

        List<String> mismatches = new ArrayList<>();
        List<String> gaps = new ArrayList<>();

        boolean hasActiveSession = !sessionRepository.findByDeviceIdAndStateIn(deviceId,
                List.of(SessionState.CREATED, SessionState.OPENING, SessionState.SHOPPING)).isEmpty();

        if (doorState == null) {
            gaps.add("doorState 未上报（厂商重连信号缺失，跳过门磁核对）");
        } else if ("open".equals(doorState) && !hasActiveSession) {
            mismatches.add("门磁为 open 但云端无进行中会话");
        }
        if (lockState == null) {
            gaps.add("lockState 未上报（厂商重连信号缺失，跳过锁状态核对）");
        } else if ("open".equals(lockState) && "close".equals(doorState) && !hasActiveSession) {
            mismatches.add("锁为 open、门为 close 且云端无进行中会话（柜门未锁止）");
        }

        JiangyiDevice jiangyi = jiangyiDeviceRepository.selectById(deviceId);
        Integer cloudTopologyVersion = jiangyi != null ? jiangyi.getTopologyVersion() : null;
        if (req.topologyVersion() == null) {
            gaps.add("topologyVersion 未上报（固件不回读拓扑版本，跳过拓扑核对）");
        } else if (cloudTopologyVersion == null) {
            gaps.add("云端无拓扑建档版本，无法核对设备上报版本 " + req.topologyVersion());
        } else if (!cloudTopologyVersion.equals(req.topologyVersion())) {
            mismatches.add("拓扑版本不一致：设备上报 " + req.topologyVersion()
                    + "，云端建档 " + cloudTopologyVersion);
        }

        // 上报事实落库（复用 V402 定点更新，只写非空侧），供后台展示与事后追溯。
        if (doorState != null || lockState != null) {
            deviceRepository.updateDoorState(deviceId, doorState, lockState, Instant.now());
        }

        boolean consistent = mismatches.isEmpty();
        boolean salesLocked = device.salesLockedEnabled();
        if (!consistent) {
            String detail = String.join("；", mismatches);
            if (!salesLocked) {
                salesLockService.applySalesLock(0L, device, true,
                        LOCK_REASON + "（" + detail + "）", true);
                salesLocked = true;
            }
            opsExceptionService.report("DEVICE_FAULT", "HIGH",
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(deviceId, null, null, null),
                    dedupScope(deviceId), MISMATCH_TITLE,
                    detail + "。已自动停售，须人工核对门磁/锁/拓扑后解锁。");
            log.warn("recovery handshake mismatch device={} detail={}", deviceId, detail);
        } else {
            opsExceptionService.resolveSystem("DEVICE_FAULT", dedupScope(deviceId),
                    "设备恢复对账一致，自动关闭不一致待办");
            log.info("recovery handshake consistent device={} gaps={}", deviceId, gaps.size());
        }
        return new HandshakeResult(deviceId, consistent,
                List.copyOf(mismatches), List.copyOf(gaps), salesLocked);
    }

    static String dedupScope(String deviceId) {
        return "recovery-handshake:" + deviceId;
    }

    /** 只认既有 open/close 口径；非法值 400 拒绝，不当不一致锁机（防脏数据误锁）。 */
    private static String normalizeState(String value, String field) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = value.trim().toLowerCase();
        if (!"open".equals(normalized) && !"close".equals(normalized)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    field + " 只接受 open/close: " + value);
        }
        return normalized;
    }
}
