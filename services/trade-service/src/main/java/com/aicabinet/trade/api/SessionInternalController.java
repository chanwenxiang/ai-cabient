package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.common.dto.DoorEventRequest;
import com.aicabinet.common.dto.GravityDeltaRequest;
import com.aicabinet.common.dto.LiveCartDto;
import com.aicabinet.common.dto.LiveCartUpdateRequest;
import com.aicabinet.common.dto.SessionDto;
import com.aicabinet.trade.auth.SettlementDeviceCredentialInterceptor;
import com.aicabinet.trade.service.DisputeService;
import com.aicabinet.trade.service.SessionOpenService;
import com.aicabinet.trade.service.SessionService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/internal/v1/sessions")
public class SessionInternalController {

    private final SessionService sessionService;
    private final SessionOpenService sessionOpenService;
    /** 迟到 ACK 转争议；setter 注入避免构造夹具改动。 */
    private DisputeService disputeService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setDisputeService(DisputeService disputeService) {
        this.disputeService = disputeService;
    }

    public SessionInternalController(SessionService sessionService,
                                     SessionOpenService sessionOpenService) {
        this.sessionService = sessionService;
        this.sessionOpenService = sessionOpenService;
    }

    @PostMapping("/door-event")
    public ApiResponse<SessionDto> doorEvent(HttpServletRequest httpRequest,
                                            @Valid @RequestBody DoorEventRequest request) {
        // P2 一机一密兼容层：单机模式绑定凭据 deviceId=body deviceId；回退共享 key 打告警
        SettlementDeviceCredentialInterceptor.assertBindingAndAuditFallback(
                httpRequest, request.deviceId());
        return ApiResponse.ok(sessionService.handleDoorEvent(request));
    }

    /**
     * ⚠️ 自有柜专用闲置端点：重力柜实时重量变化（负 delta 表示取走）。
     * 现行单门柜无重力秤、走将邑链路，从不调用本端点；保留仅供未来自有重力柜接入。
     */
    @PostMapping("/gravity-deltas")
    public ApiResponse<SessionDto> gravityDeltas(HttpServletRequest httpRequest,
                                                @Valid @RequestBody GravityDeltaRequest request) {
        SettlementDeviceCredentialInterceptor.assertBindingAndAuditFallback(
                httpRequest, request.deviceId());
        return ApiResponse.ok(sessionService.attachGravityDeltas(request));
    }

    /** 第三方识别推送开门中实时购物车（仅展示，不扣款） */
    @PostMapping("/{sessionId}/live-cart")
    public ApiResponse<LiveCartDto> liveCart(
            @PathVariable("sessionId") String sessionId,
            @Valid @RequestBody LiveCartUpdateRequest body) {
        return ApiResponse.ok(sessionService.updateLiveCartFromVision(sessionId, body));
    }

    /**
     * H54：device-service 开门指令 ACK 超时回调——立即把 OPENING 会话置为失败并释放预授权，
     * 不等 90s 兜底清扫。幂等：非终态才迁移（见 SessionOpenService.markOpenDoorFailed）。
     */
    @PostMapping("/{sessionId}/open-failed")
    public ApiResponse<Void> openDoorFailed(@PathVariable("sessionId") String sessionId,
                                            @RequestBody(required = false) OpenDoorFailedRequest body) {
        String reason = body != null && body.reason() != null && !body.reason().isBlank()
                ? body.reason() : "开门指令失败";
        if (body != null && Boolean.TRUE.equals(body.pullFailed())) {
            sessionOpenService.markPullFailed(sessionId, reason, body.deviceId());
        } else {
            sessionOpenService.markOpenDoorFailed(sessionId, reason,
                    body != null ? body.deviceId() : null);
        }
        return ApiResponse.ok(null);
    }

    /**
     * 迟到成功 ACK（2026-12-24 拍板）：开门指令超时判死后设备迟到回成功，
     * 转争议人工处置（不自动复活/补扣）。幂等，见 DisputeService.rescueLateAckSession。
     */
    @PostMapping("/{sessionId}/late-ack")
    public ApiResponse<Void> lateAck(@PathVariable("sessionId") String sessionId,
                                     @RequestBody(required = false) LateAckRequest body) {
        if (disputeService == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "争议服务未就绪");
        }
        disputeService.rescueLateAckSession(sessionId, body != null ? body.commandId() : null);
        return ApiResponse.ok(null);
    }

    /** 迟到 ACK 请求体：指令号（可空，仅留痕）。 */
    public record LateAckRequest(String commandId, String deviceId) {}

    /** H54 请求体：失败原因（可空）；AU-060 增报报设备（可空=非设备上报来源）；pullFailed=设备明确拉门失败。 */
    public record OpenDoorFailedRequest(String reason, String deviceId, Boolean pullFailed) {}
}
