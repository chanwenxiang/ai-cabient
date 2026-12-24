package com.aicabinet.simulator;

import com.aicabinet.common.constants.CabinetConstants;
import com.aicabinet.common.enums.DoorState;
import com.aicabinet.common.mqtt.MqttTopics;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.eclipse.paho.client.mqttv3.*;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import java.util.concurrent.Executors;

/**
 * 桌面设备模拟器：订阅 OPEN_DOOR，模拟开门→购物→关门；支持 OTA 心跳、广告轮播、温控回显。
 *
 * <p>环境变量：
 * <ul>
 *   <li>{@code AICABINET_SIM_GRAVITY_JSON} — 关门时附带的重力取证 JSON（仅取证，不参与结算）</li>
 *   <li>{@code AICABINET_SIM_APP_VERSION=0.9.0} — OTA 检查用版本号</li>
 *   <li>{@code AICABINET_SIM_SHOPPING_MS} — 开门后自动关门等待；{@code 0} 表示保持开门，需点 HTTP「关门」或走小程序结算</li>
 *   <li>{@code MQTT_USERNAME} / {@code MQTT_PASSWORD} — 必填，无硬编码兜底（批次A）</li>
 *   <li>{@code AICABINET_SIM_HTTP_PORT} — 测试用关门页端口，默认 {@code 18089}；{@code 0} 关闭</li>
 *   <li>{@code AICABINET_SIM_HTTP_BIND} — 关门页绑定地址，默认 {@code 127.0.0.1}；容器端口发布场景须显式设 {@code 0.0.0.0}</li>
 *   <li>{@code AICABINET_SIM_HTTP_TOKEN} — 关门页访问 token（请求头 {@code X-Sim-Token} 或 {@code ?token=}）；未设则启动时随机生成并打印</li>
 *   <li>{@code AICABINET_SIM_CURRENT_TEMP_C} — 初始柜内温度（℃），默认 {@code 12}</li>
 *   <li>{@code AICABINET_SIM_TARGET_TEMP_C} — 初始目标温度（℃），默认 {@code 8}；收到 SET_TARGET_TEMP 后更新</li>
 *   <li>{@code AICABINET_SIM_AD_POLL_MS} — 屏广告轮询间隔（ms），默认 {@code 20000}；{@code 0} 关闭</li>
 * </ul>
 */
public class DeviceSimulator implements MqttCallbackExtended {

    private final String deviceId;
    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final Object doorLock = new Object();
    private MqttClient client;
    private boolean lastOperatorMode;
    private long lastUserId;
    /** {@code SHOPPING_MS=0} 时记录当前开门会话，供 HTTP /close 手动关门。 */
    private volatile String openSessionId;
    /** 模拟柜内温度（℃）；心跳上报，并向目标温度逐步收敛。 */
    private volatile double currentTempC;
    private volatile int targetTempC;
    /** HTTP 控制面 token（批次A）：env 注入或启动时随机生成，校验见 {@link #httpAuthorized}。 */
    private volatile String httpToken;

    public DeviceSimulator(String deviceId) {
        this.deviceId = deviceId;
        this.currentTempC = parseDoubleEnv("AICABINET_SIM_CURRENT_TEMP_C", 12);
        this.targetTempC = (int) Math.round(parseDoubleEnv("AICABINET_SIM_TARGET_TEMP_C", 8));
    }

    public void start(String broker) throws MqttException {
        // clientId 必须等于 deviceId：EMQX 文件授权器按 cabinet/${clientid}/# 做设备级隔离，
        // 带随机后缀的 clientId 会被 no_match_action=deny 拒绝发布/订阅。
        client = new MqttClient(broker, deviceId, new MemoryPersistence());
        MqttConnectOptions options = new MqttConnectOptions();
        options.setAutomaticReconnect(true);
        options.setCleanSession(true);
        // 批次A：MQTT 凭据只认 env，无硬编码兜底——共享开发凭据写死在源码等于随仓库分发。
        // EMQX 5 配置认证器后无凭据连接会被直接拒绝，缺失时宁可启动即报错也不静默连不上。
        String mqttUsername = env("MQTT_USERNAME", null);
        String mqttPassword = env("MQTT_PASSWORD", null);
        if (mqttUsername == null || mqttUsername.isBlank()
                || mqttPassword == null || mqttPassword.isBlank()) {
            throw new IllegalStateException(
                    "DeviceSimulator needs MQTT_USERNAME / MQTT_PASSWORD env (no hardcoded fallback)");
        }
        options.setUserName(mqttUsername.trim());
        options.setPassword(mqttPassword.toCharArray());
        client.setCallback(this);
        client.connect(options);
        subscribeCommands();
        checkOta();
        publishHeartbeat();
        startHeartbeatLoop();
        startAdScreenLoop();
        startHttpControl();
    }

    private void subscribeCommands() throws MqttException {
        String topic = MqttTopics.command(deviceId);
        client.subscribe(topic, 1);
        System.out.println("[simulator] subscribed " + topic);
    }

    /**
     * 审计 A1/P0-2：设备面 HTTP 端点（OTA check/progress、screen-content、ad-play）已切
     * 一机一密（X-Device-Id + X-Device-Secret），fleet 共享 INTERNAL_API_KEY 不再被接受。
     * 模拟器经 env DEVICE_HTTP_SECRET 注入签发的设备凭据；未注入时设备面调用静默跳过。
     */
    private String deviceHttpSecret() {
        return env("DEVICE_HTTP_SECRET", "");
    }

    private void checkOta() {
        String secret = deviceHttpSecret();
        if (secret.isBlank()) {
            System.out.println("[simulator] OTA check skipped: DEVICE_HTTP_SECRET not set");
            return;
        }
        String tradeUrl = env("TRADE_SERVICE_URL", "http://localhost:8080");
        String url = tradeUrl + "/internal/v1/devices/" + deviceId
                + "/ota/check?currentVersion=" + appVersion() + "&channel=stable";
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .header("X-Device-Id", deviceId)
                    .header("X-Device-Secret", secret)
                    .GET()
                    .timeout(Duration.ofSeconds(10))
                    .build();
            HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() == 200) {
                JsonNode root = mapper.readTree(res.body());
                JsonNode data = root.path("data");
                if (data.path("updateAvailable").asBoolean(false)) {
                    System.out.println("[simulator] OTA available -> " + data.path("targetVersion").asText()
                            + " mandatory=" + data.path("mandatory").asBoolean());
                } else {
                    System.out.println("[simulator] OTA up to date");
                }
            }
        } catch (Exception e) {
            System.out.println("[simulator] OTA check skipped: " + e.getMessage());
        }
    }

    private void startHeartbeatLoop() {
        long intervalMs = Long.parseLong(env("AICABINET_SIM_HEARTBEAT_MS", "30000"));
        Thread t = new Thread(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    Thread.sleep(Math.max(5_000, intervalMs));
                    publishHeartbeat();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (Exception e) {
                    System.err.println("[simulator] heartbeat failed: " + e.getMessage());
                }
            }
        }, "sim-heartbeat-" + deviceId);
        t.setDaemon(true);
        t.start();
    }

    /**
     * 推广位播放器模拟：轮询 screen-content，对当前素材回写 IMPRESSION/COMPLETE。
     * ⚠️ 2026-10-14 澄清：本项目没有柜机屏硬件（将邑柜无屏），广告/推广展示在小程序内——
     * 本播放器仅为联调 screen-content 接口的模拟件，真实柜机不消费该接口。
     *
     * <p>⚠️ 命名说明：本项目**没有柜机屏** —— 位置真实落在**消费者小程序首页**
     * （见 {@code docs/AD_MONETIZATION_DESIGN.md} §2）。本模拟器只是替代「真人在小程序里看广告」
     * 这一步，让开发期在没有真机、没有真实小程序的情况下也能跑通上报链路。
     * 旧注释写作「柜机屏播放器模拟」，属命名债，已更正。
     */
    private void startAdScreenLoop() {
        long intervalMs = Long.parseLong(env("AICABINET_SIM_AD_POLL_MS", "20000"));
        if (intervalMs <= 0) {
            System.out.println("[simulator] ad screen loop disabled");
            return;
        }
        Thread t = new Thread(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    pollAndReportAdPlay();
                    Thread.sleep(Math.max(5_000, intervalMs));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (Exception e) {
                    System.err.println("[simulator] ad screen poll failed: " + e.getMessage());
                    try {
                        Thread.sleep(Math.max(5_000, intervalMs));
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
        }, "sim-ad-screen-" + deviceId);
        t.setDaemon(true);
        t.start();
    }

    private void pollAndReportAdPlay() throws Exception {
        String secret = deviceHttpSecret();
        if (secret.isBlank()) {
            throw new IOException("screen-content skipped: DEVICE_HTTP_SECRET not set");
        }
        String tradeUrl = env("TRADE_SERVICE_URL", "http://localhost:8080");
        String contentUrl = tradeUrl + "/internal/v1/devices/" + deviceId + "/screen-content";
        HttpRequest get = HttpRequest.newBuilder()
                .uri(URI.create(contentUrl))
                .timeout(Duration.ofSeconds(8))
                .header("X-Device-Id", deviceId)
                .header("X-Device-Secret", secret)
                .GET()
                .build();
        HttpResponse<String> resp = http.send(get, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new IOException("screen-content HTTP " + resp.statusCode());
        }
        JsonNode root = mapper.readTree(resp.body());
        JsonNode data = root.path("data");
        long campaignId = data.path("campaignId").asLong(0L);
        JsonNode items = data.path("items");
        if (campaignId <= 0 || !items.isArray() || items.isEmpty()) {
            return;
        }
        JsonNode first = items.get(0);
        long assetId = first.path("assetId").asLong(0L);
        if (assetId <= 0) {
            return;
        }
        postAdPlay(tradeUrl, secret, campaignId, assetId, "IMPRESSION");
        postAdPlay(tradeUrl, secret, campaignId, assetId, "COMPLETE");
        System.out.println("[simulator] ad-play campaign=" + campaignId + " asset=" + assetId
                + " items=" + items.size());
    }

    private void postAdPlay(String tradeUrl, String deviceSecret, long campaignId, long assetId, String eventType)
            throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("campaignId", campaignId);
        body.put("assetId", assetId);
        body.put("eventType", eventType);
        byte[] payload = mapper.writeValueAsBytes(body);
        HttpRequest post = HttpRequest.newBuilder()
                .uri(URI.create(tradeUrl + "/internal/v1/devices/" + deviceId + "/ad-play"))
                .timeout(Duration.ofSeconds(8))
                .header("Content-Type", "application/json")
                .header("X-Device-Id", deviceId)
                .header("X-Device-Secret", deviceSecret)
                .POST(HttpRequest.BodyPublishers.ofByteArray(payload))
                .build();
        HttpResponse<String> resp = http.send(post, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new IOException("ad-play " + eventType + " HTTP " + resp.statusCode());
        }
    }

    private void publishHeartbeat() {
        try {
            convergeTempTowardTarget();
            // 报文构造见 SimulatorSupport.heartbeatPayload（P0-7：抽成纯函数以便契约测试复用真报文）
            // currentTempC 取整，与 device-service MqttEventListener.parseTemp 的 asInt() 对齐
            Map<String, Object> payload = SimulatorSupport.heartbeatPayload(
                    deviceId,
                    System.currentTimeMillis(),
                    appVersion(),
                    env("AICABINET_SIM_FIRMWARE_VERSION", "1.0.0"),
                    (int) Math.round(currentTempC));
            client.publish(MqttTopics.event(deviceId), new MqttMessage(mapper.writeValueAsBytes(payload)));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    /** 每心跳向目标温度靠近约 1℃，便于联调「下发温度 → 曲线收敛」。 */
    private void convergeTempTowardTarget() {
        double delta = targetTempC - currentTempC;
        if (Math.abs(delta) < 0.05) {
            currentTempC = targetTempC;
            return;
        }
        double step = Math.signum(delta) * Math.min(1.0, Math.abs(delta));
        currentTempC += step;
    }

    @Override
    public void connectionLost(Throwable cause) {
        System.err.println("[simulator] connection lost: " + cause.getMessage());
    }

    @Override
    public void connectComplete(boolean reconnect, String serverURI) {
        try {
            subscribeCommands();
            System.out.println("[simulator] " + (reconnect ? "re" : "") + "connected to " + serverURI
                    + ", resubscribed commands");
            if (reconnect) {
                publishHeartbeat();
            }
        } catch (MqttException e) {
            System.err.println("[simulator] failed to resubscribe after reconnect: " + e.getMessage());
        }
    }

    @Override
    public void messageArrived(String topic, MqttMessage message) throws Exception {
        JsonNode node = mapper.readTree(message.getPayload());
        String type = node.path("type").asText();
        String commandId = node.path("commandId").asText();
        if (!CabinetConstants.MQTT_CMD_OPEN_DOOR.equals(type)) {
            if (CabinetConstants.MQTT_CMD_SET_TARGET_TEMP.equals(type)) {
                int nextTarget = node.path("targetTempC").asInt(targetTempC);
                targetTempC = nextTarget;
                System.out.println("[simulator] SET_TARGET_TEMP received target=" + nextTarget
                        + " current=" + Math.round(currentTempC));
                publishAck(commandId);
                // 立即心跳一次，联调无需等 30s 才看到温度
                publishHeartbeat();
                return;
            }
            if (CabinetConstants.MQTT_CMD_LOCK.equals(type)
                    || CabinetConstants.MQTT_CMD_UNLOCK.equals(type)
                    || CabinetConstants.MQTT_CMD_REBOOT.equals(type)) {
                System.out.println("[simulator] " + type + " received");
                publishAck(commandId);
            }
            return;
        }

        String sessionId = node.path("sessionId").asText();
        long userId = node.path("userId").asLong(0L);
        boolean operatorMode = node.path("operatorMode").asBoolean(false);
        System.out.println("[simulator] OPEN_DOOR received session=" + sessionId
                + " userId=" + userId + " operatorMode=" + operatorMode);

        publishAck(commandId);
        scheduleShoppingFlow(sessionId, userId, operatorMode);
    }

    /** 购物/关门在独立线程执行，避免阻塞 Paho 回调导致 keepalive 超时断连。 */
    private void scheduleShoppingFlow(String sessionId, long userId, boolean operatorMode) {
        Thread t = new Thread(() -> {
            try {
                lastUserId = userId;
                lastOperatorMode = operatorMode;
                Thread.sleep(500);
                publishDoorEvent(sessionId, DoorState.OPEN, null);
                long shoppingMs = shoppingDelayMs();
                if (shoppingMs <= 0) {
                    openSessionId = sessionId;
                    System.out.println("[simulator] door OPEN session=" + sessionId
                            + " — waiting for HTTP /close (no auto-close)");
                    return;
                }
                System.out.println("[simulator] door OPEN, shopping " + (shoppingMs / 1000) + "s...");
                Thread.sleep(shoppingMs);
                completeDoorClose(sessionId);
            } catch (Exception e) {
                System.err.println("[simulator] shopping flow failed session=" + sessionId + ": " + e.getMessage());
            }
        }, "sim-shop-" + sessionId);
        t.setDaemon(true);
        t.start();
    }

    /**
     * 关门上报：只发 doorState + 重力取证 JSON。
     *
     * <p>旧链在这里上传购物录像（顶摄/侧摄/离线续传）并带 videoUri/uploadStatus/
     * videoClipsJson/cameraFusionMode —— 随 DC-27(b) 批6 整体删除：trade 侧
     * {@code /internal/v1/sessions/video*} 端点与 DoorEventRequest 的视频字段早已不存在，
     * 这些上传只会打出 404。将邑柜录像由平台侧 OSS 台账（jiangyi_order_video）承载，模拟器不参与。
     */
    private void completeDoorClose(String sessionId) throws Exception {
        try {
            publishDoorEvent(sessionId, DoorState.CLOSED, resolveGravityJson());
            System.out.println("[simulator] door CLOSED session=" + sessionId);
        } finally {
            if (sessionId != null && sessionId.equals(openSessionId)) {
                openSessionId = null;
            }
        }
    }

    /** 测试页：手动触发关门（SHOPPING_MS=0 时用）。端口 {@code AICABINET_SIM_HTTP_PORT}，0 关闭。 */
    private void startHttpControl() {
        int port;
        try {
            port = Integer.parseInt(env("AICABINET_SIM_HTTP_PORT", "18089"));
        } catch (NumberFormatException e) {
            System.err.println("[simulator] invalid AICABINET_SIM_HTTP_PORT, HTTP control disabled");
            return;
        }
        if (port <= 0) {
            System.out.println("[simulator] HTTP control disabled (port<=0)");
            return;
        }
        try {
            // 批次A：默认只绑 loopback，不再靠 compose 发布前缀兜底暴露面。容器内经
            // Docker 端口发布访问的场景须显式 AICABINET_SIM_HTTP_BIND=0.0.0.0，
            // 且所有端点另有 token 把守（见 httpAuthorized）。
            String bind = env("AICABINET_SIM_HTTP_BIND", "127.0.0.1");
            httpToken = resolveHttpToken();
            HttpServer server = HttpServer.create(new InetSocketAddress(bind.trim(), port), 0);
            server.createContext("/", this::handleHttpRoot);
            server.createContext("/status", this::handleHttpStatus);
            server.createContext("/close", this::handleHttpClose);
            server.setExecutor(Executors.newCachedThreadPool(r -> {
                Thread t = new Thread(r, "sim-http-" + deviceId);
                t.setDaemon(true);
                return t;
            }));
            server.start();
            System.out.println("[simulator] HTTP control bound " + bind.trim() + ":" + port
                    + " (POST /close, GET /status, token required)；关门页 http://127.0.0.1:" + port
                    + "/?token=" + httpToken);
        } catch (Exception e) {
            System.err.println("[simulator] HTTP control failed: " + e.getMessage());
        }
    }

    /** env token 须为安全字符集（会嵌入关门页 JS）；未设/不合法则随机生成，启动日志打印带 token 的 URL。 */
    private static String resolveHttpToken() {
        String configured = env("AICABINET_SIM_HTTP_TOKEN", null);
        if (configured != null && configured.trim().matches("[A-Za-z0-9._-]{8,128}")) {
            return configured.trim();
        }
        return UUID.randomUUID().toString();
    }

    /** 请求头 X-Sim-Token 或 query token= 任一命中（常量时间比较）；未授权返回 false。 */
    private boolean httpAuthorized(HttpExchange ex) {
        String expected = httpToken;
        if (expected == null || expected.isBlank()) {
            return false;
        }
        String presented = ex.getRequestHeaders().getFirst("X-Sim-Token");
        if (presented == null) {
            String query = ex.getRequestURI().getRawQuery();
            if (query != null) {
                for (String pair : query.split("&")) {
                    if (pair.startsWith("token=")) {
                        presented = pair.substring("token=".length());
                        break;
                    }
                }
            }
        }
        return presented != null && MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                presented.trim().getBytes(StandardCharsets.UTF_8));
    }

    private void handleHttpRoot(HttpExchange ex) throws IOException {
        if (!httpAuthorized(ex)) {
            writeText(ex, 401, "text/plain; charset=utf-8", "Unauthorized: append ?token=<启动日志里的 token>");
            return;
        }
        if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            writeText(ex, 405, "text/plain; charset=utf-8", "Method Not Allowed");
            return;
        }
        String sid = openSessionId;
        String html = """
                <!DOCTYPE html>
                <html lang="zh-CN">
                <head>
                  <meta charset="utf-8"/>
                  <meta name="viewport" content="width=device-width, initial-scale=1"/>
                  <title>模拟器关门 · %s</title>
                  <style>
                    body{font-family:system-ui,sans-serif;background:#0f172a;color:#e2e8f0;
                         display:flex;min-height:100vh;align-items:center;justify-content:center;margin:0}
                    .card{background:#1e293b;padding:28px 32px;border-radius:16px;width:min(420px,92vw);
                          box-shadow:0 12px 40px rgba(0,0,0,.35)}
                    h1{font-size:1.25rem;margin:0 0 8px}
                    p{margin:0 0 20px;color:#94a3b8;font-size:.95rem;word-break:break-all}
                    button{width:100%%;border:0;border-radius:12px;padding:16px;font-size:1.1rem;
                           font-weight:600;cursor:pointer;background:#10b981;color:#042f2e}
                    button:disabled{opacity:.45;cursor:not-allowed}
                    .ok{color:#6ee7b7}.warn{color:#fbbf24}.err{color:#fca5a5}
                  </style>
                </head>
                <body>
                  <div class="card">
                    <h1>设备 %s</h1>
                    <p id="state">%s</p>
                    <button id="btn" %s onclick="closeDoor()">关门结算</button>
                    <p id="msg" style="margin-top:16px;margin-bottom:0"></p>
                  </div>
                  <script>
                    async function closeDoor(){
                      const btn=document.getElementById('btn');
                      const msg=document.getElementById('msg');
                      btn.disabled=true; msg.textContent='关门中…'; msg.className='';
                      try{
                        const r=await fetch('/close',{method:'POST',headers:{'X-Sim-Token':'%s'}});
                        const t=await r.text();
                        msg.textContent=t;
                        msg.className=r.ok?'ok':'err';
                        if(r.ok){ document.getElementById('state').textContent='门已关，无进行中会话'; }
                        else { btn.disabled=false; }
                      }catch(e){ msg.textContent=String(e); msg.className='err'; btn.disabled=false; }
                    }
                    setInterval(async()=>{
                      try{
                        const r=await fetch('/status',{headers:{'X-Sim-Token':'%s'}}); const j=await r.json();
                        const el=document.getElementById('state');
                        const btn=document.getElementById('btn');
                        if(j.open){ el.textContent='开门中 · session='+j.sessionId; el.className='warn'; btn.disabled=false; }
                        else { el.textContent='门已关 / 无进行中会话'; el.className=''; }
                      }catch(_){}
                    }, 2000);
                  </script>
                </body>
                </html>
                """.formatted(
                deviceId,
                deviceId,
                sid == null || sid.isBlank()
                        ? "门已关 / 无进行中会话"
                        : "开门中 · session=" + sid,
                sid == null || sid.isBlank() ? "disabled" : "",
                httpToken,
                httpToken);
        writeText(ex, 200, "text/html; charset=utf-8", html);
    }

    private void handleHttpStatus(HttpExchange ex) throws IOException {
        if (!httpAuthorized(ex)) {
            writeText(ex, 401, "text/plain; charset=utf-8", "Unauthorized");
            return;
        }
        if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            writeText(ex, 405, "text/plain; charset=utf-8", "Method Not Allowed");
            return;
        }
        String sid = openSessionId;
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("deviceId", deviceId);
        body.put("open", sid != null && !sid.isBlank());
        body.put("sessionId", sid);
        body.put("currentTempC", (int) Math.round(currentTempC));
        body.put("targetTempC", targetTempC);
        writeText(ex, 200, "application/json; charset=utf-8", mapper.writeValueAsString(body));
    }

    private void handleHttpClose(HttpExchange ex) throws IOException {
        if (!httpAuthorized(ex)) {
            writeText(ex, 401, "text/plain; charset=utf-8", "Unauthorized");
            return;
        }
        // 批次A：关门只认 POST——GET 可被预取/爬虫/跨站 img 标签误触发结算链路。
        String method = ex.getRequestMethod();
        if (!"POST".equalsIgnoreCase(method)) {
            writeText(ex, 405, "text/plain; charset=utf-8", "Method Not Allowed");
            return;
        }
        synchronized (doorLock) {
            String sid = openSessionId;
            if (sid == null || sid.isBlank()) {
                writeText(ex, 409, "text/plain; charset=utf-8", "无开门会话，无需关门");
                return;
            }
            try {
                completeDoorClose(sid);
                writeText(ex, 200, "text/plain; charset=utf-8", "已关门 session=" + sid);
            } catch (Exception e) {
                writeText(ex, 500, "text/plain; charset=utf-8",
                        "关门失败: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
            }
        }
    }

    private static void writeText(HttpExchange ex, int status, String contentType, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", contentType);
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    private void publishAck(String commandId) throws Exception {
        // 报文构造见 SimulatorSupport.ackPayload（P0-7）
        // §09#59：模拟器恒回 success=true（联调便利，原实现如此，本轮不改协议语义）——
        // 真实固件存在 ack 失败/超时分支；模拟器全绿不代表真机可用，ack 负例只有真机/E2E 覆盖。
        byte[] payload = mapper.writeValueAsBytes(
                SimulatorSupport.ackPayload(commandId, true, System.currentTimeMillis()));
        client.publish(MqttTopics.event(deviceId), new MqttMessage(payload));
    }

    private void publishDoorEvent(String sessionId, DoorState state, String gravityDeltasJson) throws Exception {
        // 报文构造见 SimulatorSupport.doorEventPayload（P0-7）
        Map<String, Object> data = SimulatorSupport.doorEventPayload(
                sessionId, state.name(), System.currentTimeMillis(), gravityDeltasJson);

        MqttMessage msg = new MqttMessage(mapper.writeValueAsBytes(data));
        msg.setQos(1);
        client.publish(MqttTopics.event(deviceId), msg);
    }

    /** 关门重力：仅当显式配置时才注入，避免演示时未取货却被扣款。 */
    private String resolveGravityJson() {
        String configured = env("AICABINET_SIM_GRAVITY_JSON", null);
        if (configured != null) {
            return configured;
        }
        if (lastOperatorMode) {
            return null;
        }
        String sku = env("AICABINET_SIM_GRAVITY_SKU", null);
        if (sku == null || sku.isBlank()) {
            return null;
        }
        // 开门柜口径（2026-11-04 拍板）：重力增量只带 SKU，不带货道号；货道档位随货道概念一起退场。
        try {
            return mapper.writeValueAsString(List.of(Map.of("skuId", sku.trim(), "delta", -1)));
        } catch (Exception e) {
            return null;
        }
    }

    private static long shoppingDelayMs() {
        return Long.parseLong(env("AICABINET_SIM_SHOPPING_MS", "0"));
    }

    private static String appVersion() {
        return env("AICABINET_SIM_APP_VERSION", "0.9.0");
    }

    /** 环境变量取值（纯逻辑见 {@link SimulatorSupport#env}，这里只负责注入真实 env）。 */
    private static String env(String key, String defaultValue) {
        return SimulatorSupport.env(System.getenv(), key, defaultValue);
    }

    /** double 配置解析（纯逻辑见 {@link SimulatorSupport#parseDoubleOrDefault}）。 */
    private static double parseDoubleEnv(String key, double defaultValue) {
        return SimulatorSupport.parseDoubleOrDefault(env(key, null), defaultValue);
    }

    @Override
    public void deliveryComplete(IMqttDeliveryToken token) {}

    public static void main(String[] args) throws Exception {
        // 子命令分发：`jiangyi` 走将邑开门柜模拟器（HTTP+WS，CB-022）；缺省仍是 MQTT/chzh8 柜
        if (args.length > 0 && "jiangyi".equalsIgnoreCase(args[0])) {
            com.aicabinet.simulator.jiangyi.JiangyiDeviceSimulator.main(args);
            return;
        }
        String deviceId = args.length > 0 ? args[0] : firstNonBlank(
                System.getenv("DEVICE_ID"),
                System.getenv("E2E_DEVICE_ID"));
        if (deviceId == null || deviceId.isBlank()) {
            throw new IllegalArgumentException(
                    "DeviceSimulator needs deviceId: pass arg[0] or set DEVICE_ID / E2E_DEVICE_ID "
                            + "(cabinet ids are system-allocated 12-digit, never hardcode)");
        }
        String broker = args.length > 1 ? args[1] : "tcp://localhost:11883";
        new DeviceSimulator(deviceId.trim()).start(broker);
        Thread.currentThread().join();
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v.trim();
            }
        }
        return null;
    }

}
