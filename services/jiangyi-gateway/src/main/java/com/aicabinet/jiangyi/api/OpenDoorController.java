package com.aicabinet.jiangyi.api;

import com.aicabinet.jiangyi.client.TradeInternalClient;
import com.aicabinet.jiangyi.tracker.CommandTracker;
import com.aicabinet.jiangyi.ws.DeviceWebSocketHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * 将邑开门指令入口（CB-022，方案 §4.1 时序 1）：trade DeviceServiceClient 路由至此
 * （仅 isJiangyi 设备），gateway 经 WS 下发 {@code {msgType:"openDoor", msgContent:<sessionId>}}。
 *
 * <p>语义边界：msgContent 必须 = sessionId（orderNo=我方 sessionId，V16 §4.3.2.7）；
 * 强制开门（空 msgContent）本端点在结构上不可能发出（sessionId 为空直接 400）。
 * 下发成功 ≠ 门已开：物理执行回执走设备 HTTP 上报（uploadLockState/uploadDoorState）；
 * 15s 无回执由 SessionWatchdog 兜底 open-failed。</p>
 *
 * <p>鉴权：/internal/** 由 InternalApiAuthInterceptor 统一校验（GatewayWebConfig）。</p>
 */
@RestController
@RequestMapping("/internal/v1/jiangyi")
public class OpenDoorController {

    private static final Logger log = LoggerFactory.getLogger(OpenDoorController.class);

    private final TradeInternalClient tradeInternalClient;
    private final DeviceWebSocketHandler deviceWebSocketHandler;
    private final CommandTracker commandTracker;

    public OpenDoorController(TradeInternalClient tradeInternalClient,
                              DeviceWebSocketHandler deviceWebSocketHandler,
                              CommandTracker commandTracker) {
        this.tradeInternalClient = tradeInternalClient;
        this.deviceWebSocketHandler = deviceWebSocketHandler;
        this.commandTracker = commandTracker;
    }

    @PostMapping("/devices/{deviceId}/open-door")
    public void openDoor(@PathVariable("deviceId") String deviceId,
                         @RequestBody OpenDoorRequest request) {
        String sessionId = request == null || request.sessionId() == null
                ? null : request.sessionId().trim();
        if (sessionId == null || sessionId.isBlank()) {
            // 结构性拒绝强制开门：msgContent 空即强制开门（V16 §4.3.2），一期一律不下发
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "sessionId required（强制开门一期不支持）");
        }
        if (!sessionId.matches("[A-Za-z0-9_-]{1,64}")) {
            // 与 CommandTracker 安全键口径一致：非法 sessionId 登记必被拒，此前仍照常
            // 下发 ⇒ 无 watchdog 兜底的开门帧（第16轮）。我方 sessionId=BizIds 纯数字。
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "sessionId 非法");
        }
        TradeInternalClient.JiangyiDeviceView device = tradeInternalClient.device(deviceId).orElse(null);
        if (device == null || !"BOUND".equals(device.status())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "将邑设备未绑定：" + deviceId);
        }
        String identifier = device.identifier();
        // 收尾E：stock=true=补货开门（sendOpenStockDoor，msgContent=补货会话 id）。
        // 2026-10-19 修订：先登记后下发——消除「回执先于 register 到达被 owner==null 拒收」
        // 的理论竞态窗口（回执虽是秒级，顺序正确无成本）。
        // 2026-10-30：回执转发不再看 tracker 的 stock 标记（15s watchdog 会先清登记），
        // 开/补货一律按 sessionId 转发，由 trade 侧判定补货会话。
        // 命令幂等（第16轮）：此前 register 返回值被忽略——重复请求（响应丢失重试/
        // 双击）同 session 已 PENDING 甚至已 ACKED 也照常再发一帧 openDoor，
        // 门被二次解锁；他机占用同一 sessionId 也照发。现按 claim 三态分流：
        // EXISTING=首次已下发待回执，幂等成功不重发；REJECTED=409 不下发。
        CommandTracker.RegisterOutcome claim = commandTracker.registerClaim(
                CommandTracker.Kind.OPEN, sessionId, deviceId, identifier);
        if (claim == CommandTracker.RegisterOutcome.EXISTING) {
            log.info("jiangyi open-door duplicate suppressed deviceId={} sessionId={} stock={}",
                    deviceId, sessionId, request.stock());
            return;
        }
        if (claim == CommandTracker.RegisterOutcome.REJECTED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "开门会话已登记/已完成，拒绝重复下发");
        }
        // claim 在在线检查之前：重复请求即使设备已离线也幂等成功（首次帧已下发）；
        // 首次请求设备离线则撤登记回 503，trade 重试可重新 claim 真正下发。
        if (!deviceWebSocketHandler.isOnline(identifier)) {
            commandTracker.evict(CommandTracker.Kind.OPEN, sessionId, deviceId);
            log.warn("jiangyi open-door: device offline deviceId={} identifier={} sessionId={}",
                    deviceId, identifier, sessionId);
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "设备不在线");
        }
        boolean sent;
        try {
            sent = request.stock()
                    ? deviceWebSocketHandler.sendOpenStockDoor(identifier, sessionId)
                    : deviceWebSocketHandler.sendOpenDoor(identifier, sessionId);
        } catch (RuntimeException e) {
            // 与下发失败同口径回滚登记并回 503，不留无帧的 PENDING 等 watchdog 误判
            commandTracker.evict(CommandTracker.Kind.OPEN, sessionId, deviceId);
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "开门指令下发失败", e);
        }
        if (!sent) {
            // 下发失败要撤登记，否则残留后被 watchdog 误判「无设备回执」；
            // owner 守卫删除，只撤自己刚登记的这一条。
            commandTracker.evict(CommandTracker.Kind.OPEN, sessionId, deviceId);
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "开门指令下发失败");
        }
        log.info("jiangyi open-door dispatched deviceId={} identifier={} sessionId={} stock={}",
                deviceId, identifier, sessionId, request.stock());
    }

    /** 与 trade DeviceServiceClient.OpenDoorRequest 字段对齐（operatorMode=true 且非 stock 的运维开门在 trade 侧已 501）。 */
    public record OpenDoorRequest(String sessionId, Long userId, boolean operatorMode, boolean stock) {}
}
