package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.trade.service.DeviceEventOutboxService;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

/**
 * 设备事件 outbox 入队端点（V596，内部 API，由 InternalApiAuthInterceptor 统一鉴权）。
 *
 * <p>jiangyi-gateway 转发识别结果 / 开门失败通知失败时调用本端点落 durable outbox，
 * 由 trade 定时重试投递。入队幂等：同 bizKey 重复入队回 {@code enqueued=false} 且仍 200，
 * gateway 据此可安全重发（设备重报 / Redis 暂存补入队）。参数不合法回 400，gateway 不应重试。</p>
 */
@RestController
@RequestMapping("/internal/v1/device-event-outbox")
public class DeviceEventOutboxInternalController {

    private final DeviceEventOutboxService outboxService;

    public DeviceEventOutboxInternalController(DeviceEventOutboxService outboxService) {
        this.outboxService = outboxService;
    }

    @PostMapping
    public ApiResponse<Map<String, Object>> enqueue(@RequestBody EnqueueRequest body) {
        try {
            boolean enqueued = outboxService.enqueue(body.eventType(), body.bizKey(),
                    body.sessionId(), body.deviceId(), body.payloadJson());
            return ApiResponse.ok(Map.of("enqueued", enqueued));
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    /** 与 gateway TradeInternalClient.DeviceEventOutboxRequest 对齐。 */
    public record EnqueueRequest(String eventType, String bizKey, String sessionId,
                                 String deviceId, String payloadJson) {}
}
