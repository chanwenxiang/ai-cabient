package com.aicabinet.trade.auth;

import com.aicabinet.common.security.InternalApiAuthInterceptor;
import com.aicabinet.trade.service.DeviceSettlementCredentialService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 结算驱动型内部端点一机一密兼容层拦截器（P2，2026-12-24）。
 *
 * <p>覆盖三条可驱动结算的内部端点：
 * {@code POST /internal/v1/vision/edge-results}、
 * {@code POST /internal/v1/sessions/door-event}、
 * {@code POST /internal/v1/sessions/gravity-deltas}。
 * 此前三者与全部 /internal/** 一样只认 fleet 共享 INTERNAL_API_KEY +
 * 来源 CIDR（InternalApiAuthInterceptor），靠 body deviceId 与会话绑定兜底。</p>
 *
 * <p>兼容语义（存量调用方零改动，逐机迁移）：</p>
 * <ol>
 *   <li><b>单机凭据优先</b>：带 {@code X-Device-Secret} 时必须同时带
 *       {@code X-Device-Id} 且校验通过（盐+SHA-256 恒定时间比对，见
 *       DeviceSettlementCredentialService）；校验失败一律 401，<b>不回退</b>
 *       共享 key——带了单机凭据还错，说明配置已漂移，回退会掩盖问题并给
 *       降级探测留口。单机凭据通过后不查 CIDR（与设备面
 *       DeviceHttpCredentialInterceptor 同口径：凭据本身即身份，端侧直连
 *       的来源 IP 本就不在内部网段内）。</li>
 *   <li><b>回退共享 key</b>：未带 {@code X-Device-Secret} 时原样委托
 *       InternalApiAuthInterceptor（共享 key + CIDR 缺省 deny + 未配置 503，
 *       fail-closed 与现状完全一致）；放行后计数 + 由控制器在拿到 body
 *       deviceId 后打 WARN 告警（{@link #assertBindingAndAuditFallback}），
 *       供逐机迁移对账——告警归零之日即可关闭回退。</li>
 * </ol>
 *
 * <p>body deviceId 绑定：拦截器不读请求体（避免消费流），单机模式下由控制器
 * 调 {@link #assertBindingAndAuditFallback} 把凭据 deviceId 与 body deviceId
 * 对齐，不符 403 DEVICE_MISMATCH（对齐 VisionInternalController P1-5 语义）；
 * 会话-柜机绑定仍由既有结算链校验，本层不改资金/状态机语义。</p>
 */
public class SettlementDeviceCredentialInterceptor implements HandlerInterceptor {

    private static final Logger log =
            LoggerFactory.getLogger(SettlementDeviceCredentialInterceptor.class);

    public static final String DEVICE_ID_HEADER = DeviceHttpCredentialInterceptor.DEVICE_ID_HEADER;
    public static final String DEVICE_SECRET_HEADER = DeviceHttpCredentialInterceptor.DEVICE_SECRET_HEADER;

    /** 本兼容层覆盖的结算驱动型端点（WebConfig 注册与 fleet 拦截器排除共用同一清单）。 */
    public static final List<String> SETTLEMENT_PATHS = List.of(
            "/internal/v1/vision/edge-results",
            "/internal/v1/sessions/door-event",
            "/internal/v1/sessions/gravity-deltas");

    static final String ATTR_AUTH_MODE = "settlement.auth.mode";
    static final String ATTR_DEVICE_ID = "settlement.auth.deviceId";
    static final String MODE_DEVICE = "DEVICE";
    static final String MODE_FLEET_FALLBACK = "FLEET_FALLBACK";

    private final DeviceSettlementCredentialService credentialService;
    private final InternalApiAuthInterceptor fleetInterceptor;

    /** 回退共享 key 放行计数（进程内指标；配合 WARN 日志做逐机迁移对账）。 */
    private final AtomicLong fleetFallbackCount = new AtomicLong();

    public SettlementDeviceCredentialInterceptor(DeviceSettlementCredentialService credentialService,
                                                 InternalApiAuthInterceptor fleetInterceptor) {
        this.credentialService = credentialService;
        this.fleetInterceptor = fleetInterceptor;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response,
                             Object handler) {
        String secret = request.getHeader(DEVICE_SECRET_HEADER);
        if (secret != null && !secret.isBlank()) {
            String deviceId = trimToNull(request.getHeader(DEVICE_ID_HEADER));
            if (deviceId == null || !credentialService.verify(deviceId, secret)) {
                // 带单机凭据但校验失败：401 且不回退共享 key（防降级探测/掩盖配置漂移）
                response.setStatus(HttpStatus.UNAUTHORIZED.value());
                return false;
            }
            request.setAttribute(ATTR_AUTH_MODE, MODE_DEVICE);
            request.setAttribute(ATTR_DEVICE_ID, deviceId);
            return true;
        }
        // 未带单机凭据：原样委托 fleet 校验（共享 key + CIDR + fail-closed 与现状一致）
        if (!fleetInterceptor.preHandle(request, response, handler)) {
            return false;
        }
        fleetFallbackCount.incrementAndGet();
        request.setAttribute(ATTR_AUTH_MODE, MODE_FLEET_FALLBACK);
        String deviceId = trimToNull(request.getHeader(DEVICE_ID_HEADER));
        if (deviceId != null) {
            request.setAttribute(ATTR_DEVICE_ID, deviceId);
        }
        return true;
    }

    /** 回退共享 key 累计放行次数（单测/运维对账用）。 */
    public long fleetFallbackCount() {
        return fleetFallbackCount.get();
    }

    /**
     * 控制器入口守卫（拿到 body deviceId 后调用）：
     * <ul>
     *   <li>单机模式：凭据 deviceId 必须等于 body deviceId，否则 403 DEVICE_MISMATCH；</li>
     *   <li>回退模式：WARN 告警（含 deviceId 与路径，不含任何密钥），提示该机尚未迁单机凭据；</li>
     *   <li>无鉴权标记（拦截器未命中）：401 fail-closed，不裸奔进结算链。</li>
     * </ul>
     */
    public static void assertBindingAndAuditFallback(HttpServletRequest request, String bodyDeviceId) {
        Object mode = request.getAttribute(ATTR_AUTH_MODE);
        if (MODE_DEVICE.equals(mode)) {
            Object credentialDeviceId = request.getAttribute(ATTR_DEVICE_ID);
            if (credentialDeviceId == null || !credentialDeviceId.equals(bodyDeviceId)) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "DEVICE_MISMATCH");
            }
            return;
        }
        if (MODE_FLEET_FALLBACK.equals(mode)) {
            log.warn("settlement internal endpoint fleet-key fallback deviceId={} path={} "
                            + "(per-device credential not presented; migrate this device)",
                    bodyDeviceId, request.getRequestURI());
            return;
        }
        throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "SETTLEMENT_AUTH_REQUIRED");
    }

    private static String trimToNull(String v) {
        if (v == null) {
            return null;
        }
        String t = v.trim();
        return t.isEmpty() ? null : t;
    }
}
