package com.aicabinet.jiangyi.ws;

import com.aicabinet.jiangyi.auth.DeviceTokenService;
import com.aicabinet.jiangyi.client.TradeInternalClient;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;

import java.util.Map;

/**
 * 将邑设备 WS 握手拦截（CB-022，方案 §3）：query token 校验且
 * claims.identifier 必须等于路径 identifier（防拿 A 机 token 连 B 机通道）。
 * <p>路径 {@code /websocket/device/{identifier}?token=<JWT>}（V16 §4.2.2 设备侧）。
 * 校验链与 DeviceAuthInterceptor 同款：验签+exp → status=BOUND → ver 未吊销。
 * 通过后把 deviceId/identifier 写入 handshake attributes 供 handler 使用。</p>
 */
@Component
public class DeviceHandshakeInterceptor implements HandshakeInterceptor {

    private static final Logger log = LoggerFactory.getLogger(DeviceHandshakeInterceptor.class);

    public static final String ATTR_DEVICE_ID = "jiangyi.deviceId";
    public static final String ATTR_IDENTIFIER = "jiangyi.identifier";
    /** 仅存于 WS session attributes，供连接期间逐帧复核；禁止日志或持久化。 */
    public static final String ATTR_TOKEN = "jiangyi.token";

    private final DeviceTokenService deviceTokenService;
    private final TradeInternalClient tradeInternalClient;

    public DeviceHandshakeInterceptor(DeviceTokenService deviceTokenService,
                                      TradeInternalClient tradeInternalClient) {
        this.deviceTokenService = deviceTokenService;
        this.tradeInternalClient = tradeInternalClient;
    }

    @Override
    public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                   WebSocketHandler wsHandler, Map<String, Object> attributes) {
        String path = request.getURI().getPath();
        String identifier = path.substring(path.lastIndexOf('/') + 1);
        if (identifier.isBlank()) {
            reject(response, "bad path");
            return false;
        }
        String token = queryParam(request, "token");
        if (token == null || token.isBlank()) {
            reject(response, "missing token");
            return false;
        }
        Claims claims;
        try {
            claims = deviceTokenService.verify(token);
        } catch (JwtException e) {
            log.info("jiangyi ws handshake rejected: bad token identifier={}", identifier);
            reject(response, "bad token");
            return false;
        }
        String claimedIdentifier = claims.get(DeviceTokenService.CLAIM_IDENTIFIER, String.class);
        String claimedSn = claims.get(DeviceTokenService.CLAIM_SN, String.class);
        String deviceId = claims.getSubject();
        // 成因注释（2026-10-20）：设备固件 WS 拨号 URL 的拼接段存在两种未证伪口径——
        // V16 §4.3.1 文档与我方 DEPLOYMENT_CHECKLIST 记为 identifier（CQYB10720），
        // 另一 AI 对 smali（SocketMsgDeal/OffNetDomainTool/initWebSocket）的读数为 SN。
        // 推送规格发出前无法定谳（反编译产物不在本机），故对两种形态都放行：
        // sn 与 identifier 同属 token 绑定的同一台设备，path 只可能与本机 token 二者其一吻合，
        // 跨机冒连（A 机 token 连 B 机通道）仍会在两处同时失配被拒——fail-closed 性质不变。
        boolean channelMatches = identifier.equals(claimedIdentifier)
                || (claimedSn != null && identifier.equals(claimedSn));
        if (!channelMatches) {
            // 铁律 fail-closed：token 与通道不匹配，拒绝
            log.info("jiangyi ws handshake rejected: identifier mismatch claimed={} sn={} path={}",
                    claimedIdentifier, claimedSn, identifier);
            reject(response, "identifier mismatch");
            return false;
        }
        TradeInternalClient.JiangyiDeviceView device;
        try {
            device = tradeInternalClient.device(deviceId).orElse(null);
        } catch (RuntimeException e) {
            // 依赖不可用 ≠ 认证失败（P1-13 同口径）：此前未捕获异常变 500，
            // 设备无退避重连风暴且日志看不出是 trade 抖动。5xx/网络回 503
            // 让设备稍后重试；4xx（key 错/设备不存在）仍 401 fail-closed。
            boolean dependency = DeviceWebSocketHandler.isDependencyUnavailable(e);
            log.warn("jiangyi ws handshake trade lookup failed identifier={} dependency={} reason={}",
                    identifier, dependency, e.getClass().getSimpleName());
            response.setStatusCode(dependency
                    ? HttpStatus.SERVICE_UNAVAILABLE : HttpStatus.UNAUTHORIZED);
            return false;
        }
        // 批次B：与 HTTP 面共用同一校验链（claim↔DB / authEnabled / 版本严格相等）
        var rejectOutcome = deviceTokenService.validateAgainstDevice(claims, device);
        if (rejectOutcome.isPresent()) {
            log.info("jiangyi ws handshake rejected: {} deviceId={}", rejectOutcome.get(), deviceId);
            reject(response, rejectOutcome.get());
            return false;
        }
        attributes.put(ATTR_DEVICE_ID, deviceId);
        // 归一化：无论 path 段是 identifier 还是 SN 形态，下游 handler（DeviceWebSocketHandler
        // 按 ATTR_IDENTIFIER 路由/回查）一律拿 canonical identifier。
        attributes.put(ATTR_IDENTIFIER, claimedIdentifier);
        attributes.put(ATTR_TOKEN, token);
        log.info("jiangyi ws handshake accepted deviceId={} identifier={}", deviceId, identifier);
        return true;
    }

    @Override
    public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response,
                               WebSocketHandler wsHandler, Exception exception) {
        // 无需处理
    }

    private static String queryParam(ServerHttpRequest request, String name) {
        if (request instanceof ServletServerHttpRequest servlet) {
            return servlet.getServletRequest().getParameter(name);
        }
        // 非 Servlet 容器兜底：手工解析 query string
        String query = request.getURI().getRawQuery();
        if (query == null) {
            return null;
        }
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0 && pair.substring(0, eq).equals(name)) {
                return pair.substring(eq + 1);
            }
        }
        return null;
    }

    private static void reject(ServerHttpResponse response, String reason) {
        response.setStatusCode(HttpStatus.UNAUTHORIZED);
        log.info("jiangyi ws handshake rejected: {}", reason);
    }
}
