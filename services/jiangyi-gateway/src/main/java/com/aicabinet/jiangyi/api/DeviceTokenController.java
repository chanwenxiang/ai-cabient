package com.aicabinet.jiangyi.api;

import com.aicabinet.jiangyi.auth.DeviceTokenIssueGuard;
import com.aicabinet.jiangyi.auth.DeviceTokenIssueGuard.Decision;
import com.aicabinet.jiangyi.auth.DeviceTokenIssueGuard.KnownState;
import com.aicabinet.jiangyi.auth.DeviceTokenService;
import com.aicabinet.jiangyi.client.TradeInternalClient;
import com.aicabinet.jiangyi.client.TradeInternalClient.JiangyiDeviceView;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 将邑设备 token 签发（CB-022，方案 §3）：设备启动后以 SN 换 token
 * （V16 §4.2.3「设备获取商户服务器返回的 token」）。
 *
 * <p>响应为将邑协议 envelope：{@code {status, msg, data:{token}}}（文档表格 7），
 * <b>不是</b> ApiResponse。失败语义：404 未登记 / 403 未绑定或退役 / 503 密钥未配置
 * 或 trade 不可达（fail-closed）。签发成功后回执 trade 记 token_issued_at。</p>
 *
 * <p>本端点是设备唯一免鉴权入口（GatewayWebConfig 排除），换取 token 后所有
 * /jiangyi/api/** 请求走 DeviceAuthInterceptor。</p>
 *
 * <p>补偿控制（审查 P1.4 / P2 第 4 项，固件无设备密钥期间）：来源网络指纹 +
 * 双维度配额（per-SN+来源 与 per-SN 未知来源总量，已知来源独立配额不被异地
 * 刷量挤占）+ 新来源签发成功/失败告警，见 {@link DeviceTokenIssueGuard}。
 * 设备请求形态不变（仍只传 deviceSn）。一次性激活码需固件配合，未落地。</p>
 */
@RestController
public class DeviceTokenController {

    private static final Logger log = LoggerFactory.getLogger(DeviceTokenController.class);

    /** 未激活/突发等既有告警的同设备+来源抑制窗（防刷屏；内存态，重启清零可接受——告警是概率防御）。 */
    private static final long ALERT_SUPPRESS_MS = 10 * 60 * 1000L;
    /** 告警抑制表上限，超限时清理已过期项，防来源轮换把内存 Map 撑大。 */
    private static final int ALERT_SUPPRESS_MAX_ENTRIES = 10_000;

    private final DeviceTokenService deviceTokenService;
    private final TradeInternalClient tradeInternalClient;
    private final DeviceTokenIssueGuard issueGuard;
    private final boolean keyConfiguredMarker;
    /** 告警抑制窗，key=type|deviceId|来源指纹（不同来源互不抑制）。 */
    private final Map<String, Instant> alertSuppressedUntil = new ConcurrentHashMap<>();

    public DeviceTokenController(DeviceTokenService deviceTokenService,
                                 TradeInternalClient tradeInternalClient,
                                 DeviceTokenIssueGuard issueGuard,
                                 @Value("${aicabinet.jiangyi.jwt-secret:}") String jwtSecret) {
        this.deviceTokenService = deviceTokenService;
        this.tradeInternalClient = tradeInternalClient;
        this.issueGuard = issueGuard;
        this.keyConfiguredMarker = jwtSecret != null && !jwtSecret.isBlank();
    }

    /**
     * 主路径照抄 V16 §4.2.3（设备固件按 domain+"token/openDoorDeviceStatus" 硬拼）；
     * {@code /jiangyi/api/token} 为方案 §3 简短别名（文档笔误容错，两路同语义）。
     */
    @PostMapping({"/jiangyi/api/token/openDoorDeviceStatus", "/jiangyi/api/token"})
    public Map<String, Object> issueToken(@RequestBody TokenIssueRequest request,
                                          HttpServletRequest httpRequest) {
        String requestedSn = request == null || request.deviceSn() == null
                ? null : request.deviceSn().trim();
        if (requestedSn == null || requestedSn.isBlank()) {
            return envelope(400, "deviceSn required", null);
        }
        if (!keyConfiguredMarker) {
            // fail-closed：密钥未配置时不做任何签发尝试（方案 §3）
            log.warn("jiangyi token issue rejected: JIANGYI_JWT_SECRET not configured");
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "token 服务未配置");
        }
        JiangyiDeviceView device = tradeInternalClient.deviceBySn(requestedSn).orElse(null);
        if (device == null) {
            // 未登记 SN 不告警：枚举探测可无限造 SN，告警只会洪泛；靠网关限流 + 日志。
            log.info("jiangyi token issue rejected: unknown deviceSn={}", LogBodySummary.maskId(requestedSn));
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "设备未登记");
        }
        String fingerprint = issueGuard.fingerprint(httpRequest);
        // 绑定一致性：trade 返回行必须与请求 SN 对应（大小写不敏感容错固件形态），
        // 且 deviceId/identifier 齐全——否则 token claim 与 WS 路径自相矛盾，
        // 此前 identifier 为 null 还会在组装响应 Map.of 时 NPE 成 500。
        // 配额/已知集一律以 trade 返回的规范 SN 为键，防大小写/空白变体绕配额。
        String deviceSn = device.deviceSn() == null ? null : device.deviceSn().trim();
        if (deviceSn == null || deviceSn.isBlank() || !deviceSn.equalsIgnoreCase(requestedSn)
                || isBlank(device.deviceId()) || isBlank(device.identifier())) {
            log.warn("jiangyi token issue rejected: binding mismatch deviceId={} sn={} srcFp={}",
                    device.deviceId(), LogBodySummary.maskId(requestedSn), shortFp(fingerprint));
            alertSuppressed("JIANGYI_TOKEN_BINDING_MISMATCH", device.deviceId(), fingerprint,
                    "将邑设备 token 请求与绑定信息不一致（SN/deviceId/identifier 缺失或不对应），已拒发",
                    ALERT_SUPPRESS_MS);
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "设备绑定信息不完整，请联系运营");
        }
        KnownState knownState = issueGuard.peekKnown(deviceSn, fingerprint);
        if (!"BOUND".equals(device.status())) {
            log.info("jiangyi token issue rejected: deviceSn={} status={} srcFp={} known={}",
                    LogBodySummary.maskId(deviceSn), device.status(), shortFp(fingerprint), knownState);
            alertNewSourceIfNeeded(knownState, device, fingerprint, "签发被拒（设备未绑定或已退役）");
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "设备未绑定或已退役");
        }
        // 审计 A1/P0-3 激活制（2026-10-15 拍板）：SN 为出厂可枚举标识，未激活设备一律拒发
        // ——仿冒 SN 拿不到 token，即进不了识别上报链。未激活请求本身=可疑探测，HIGH 告警。
        if (!Boolean.TRUE.equals(device.authEnabled())) {
            log.info("jiangyi token issue rejected: deviceSn={} deviceId={} not activated srcFp={} known={}",
                    LogBodySummary.maskId(deviceSn), device.deviceId(), shortFp(fingerprint), knownState);
            alertSuppressed("JIANGYI_TOKEN_UNACTIVATED", device.deviceId(), fingerprint,
                    deviceSn + "：未激活将邑设备请求 token（SN 可能为仿冒探测）", ALERT_SUPPRESS_MS);
            alertNewSourceIfNeeded(knownState, device, fingerprint, "签发被拒（设备未激活）");
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "设备未激活，请联系运营");
        }
        Decision decision;
        try {
            decision = issueGuard.tryAcquire(deviceSn, fingerprint);
        } catch (Exception e) {
            log.warn("jiangyi token issue rate limit unavailable deviceSn={}: {}",
                    LogBodySummary.maskId(deviceSn), e.toString());
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "token 服务暂不可用");
        }
        if (!decision.allowed()) {
            alertSuppressed("JIANGYI_TOKEN_ISSUE_BURST", device.deviceId(), fingerprint,
                    deviceSn + "：同一设备短时间连续领取 token，SN 可能泄露", ALERT_SUPPRESS_MS);
            if (!decision.knownSource()) {
                alertNewSource(device, fingerprint, decision.firstSeen(),
                        "签发被拒（配额超限 perSource=" + decision.perSourceCount()
                                + " unknownTotal=" + decision.unknownTotalCount() + "）");
            }
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "token 领取过于频繁，请稍后重试");
        }
        String token;
        try {
            token = deviceTokenService.issue(device);
        } catch (IllegalStateException e) {
            // 密钥强度不足等 fail-closed 场景
            log.warn("jiangyi token issue rejected: deviceSn={} reason={}",
                    LogBodySummary.maskId(deviceSn), e.getMessage());
            if (!decision.knownSource()) {
                alertNewSource(device, fingerprint, decision.firstSeen(), "签发失败（服务配置）");
            }
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage());
        }
        issueGuard.recordSuccessfulIssue(deviceSn, fingerprint);
        if (!decision.knownSource()) {
            alertNewSource(device, fingerprint, decision.firstSeen(), "签发成功");
        }
        try {
            tradeInternalClient.tokenIssued(device.deviceId());
        } catch (Exception e) {
            // 回执失败不阻断签发（token 已交付；签发时间缺失只影响审计精度）
            log.warn("jiangyi token issued receipt failed deviceId={}", device.deviceId(), e);
        }
        log.info("jiangyi token issued deviceId={} identifier={} sn={} srcFp={} knownSource={}",
                device.deviceId(), device.identifier(), LogBodySummary.maskId(deviceSn),
                shortFp(fingerprint), decision.knownSource());
        // data 附带 identifier：设备/模拟器直接拼 WS 路径 /websocket/device/{identifier}（自描述）。
        // activeStatus：云侧真实响应字段（log3 实证 29 次 {"activeStatus":"设备激活成功",...}），
        // V15/V16 文档均未记载——补齐对齐云侧形态（第三轮审计 P1-4）。
        return envelope(200, "success", Map.of(
                "token", token,
                "identifier", device.identifier(),
                "activeStatus", "设备激活成功"));
    }

    /** 签发前失败路径的新来源告警：已知来源与无法判定（Redis 异常）不告警。 */
    private void alertNewSourceIfNeeded(KnownState knownState, JiangyiDeviceView device,
                                        String fingerprint, String outcome) {
        if (knownState == KnownState.NEW_SOURCE || knownState == KnownState.FIRST_SEEN) {
            alertNewSource(device, fingerprint, knownState == KnownState.FIRST_SEEN, outcome);
        }
    }

    /**
     * 新来源告警（复用运营告警通道 postOpsAlert → trade /internal/v1/ops-alerts）。
     * 首次记录与新来源分型，便于运营区分新设备上线基线与异地领取；
     * 同设备+来源冷却聚合（默认 1 小时，配置 token-issue.new-source-alert-cooldown-seconds）。
     * 告警文案只带 SN（运营对单需要，与既有告警一致）与结果，不带原始 IP。
     */
    private void alertNewSource(JiangyiDeviceView device, String fingerprint,
                                boolean firstSeen, String outcome) {
        String type = firstSeen ? "JIANGYI_TOKEN_SOURCE_FIRST_SEEN" : "JIANGYI_TOKEN_NEW_SOURCE";
        String message = device.deviceSn() + "："
                + (firstSeen ? "将邑设备首次记录 token 领取来源网络" : "将邑设备从新来源网络领取 token")
                + "（" + outcome + "），请核对是否为真机/正常换网";
        alertSuppressed(type, device.deviceId(), fingerprint, message,
                issueGuard.newSourceAlertCooldownMs());
    }

    /** 同设备+来源+类型告警限频：抑制窗内不重发（防洪泛，不同来源互不抑制）。 */
    private void alertSuppressed(String type, String deviceId, String fingerprint,
                                 String message, long suppressMs) {
        Instant now = Instant.now();
        Instant until = now.plusMillis(suppressMs);
        String key = type + '|' + deviceId + '|' + fingerprint;
        Instant prev = alertSuppressedUntil.putIfAbsent(key, until);
        if (prev != null) {
            if (prev.isAfter(now)) {
                return;
            }
            if (!alertSuppressedUntil.replace(key, prev, until)) {
                return;
            }
        }
        if (alertSuppressedUntil.size() > ALERT_SUPPRESS_MAX_ENTRIES) {
            alertSuppressedUntil.entrySet().removeIf(e -> !e.getValue().isAfter(now));
        }
        tradeInternalClient.postOpsAlert(type, deviceId, message);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    /** 指纹日志短形（哈希前 8 位），足够对单、不暴露网络。 */
    private static String shortFp(String fingerprint) {
        return fingerprint == null || fingerprint.length() <= 8
                ? String.valueOf(fingerprint) : fingerprint.substring(0, 8);
    }

    private static Map<String, Object> envelope(int status, String msg, Object data) {
        return Map.of("status", status, "msg", msg, "data", data == null ? Map.of() : data);
    }

    /** V16 §4.2.3 请求体：{deviceSn}。 */
    public record TokenIssueRequest(String deviceSn) {}
}
