package com.aicabinet.simulator.jiangyi;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;

/**
 * 将邑开门柜模拟器（CB-022，方案 §7）：按模式一协议走通「取 token → WS 在线 →
 * 收 openDoor → 拉门上报 → 识别上报」全链路，供一期验收（§9 步骤 12）。
 *
 * <p>与 DeviceSimulator（MQTT/chzh8）完全独立：将邑是 HTTP+WS 协议，无 MQTT 面。</p>
 *
 * <p>⚠️ 这<b>只是联调模拟器</b>：全部日志与流程均为「模拟器行为，不代表真机固件」
 * （CODE_REVIEW_2026-12 §09 附录#54）。与真机的已知差异——<b>联调全绿 ≠ 真机可用</b>，
 * 下列链路只有真机才能验证：</p>
 * <ul>
 *   <li>不发 {@code heartBeat}（真机每 10s 一次；模拟器静默 2 分钟即被 trade 巡检判离线）
 *       ——心跳保持/离线判定链路只有真机覆盖（§9.3）</li>
 *   <li>不回 {@code openDoorSure}/{@code sendOpenStockDoorSure} 门回执（唯一可靠的开门完成
 *       路径，log3 真机实证）——开门看门狗的「正常回执」分支只有真机走</li>
 *   <li>识别上报恒为合法 form；空 orderNo（强制开门）、未知 classId、403/404/429 等负例
 *       零覆盖（§9.5 P3）</li>
 * </ul>
 *
 * <p>环境变量：</p>
 * <ul>
 *   <li>{@code JIANGYI_GATEWAY_BASE} — gateway 基址，默认 {@code http://localhost:18084}
 *       （compose 端口；联调期填穿透域名 https://xxx）</li>
 *   <li>{@code JIANGYI_DEVICE_SN} — 设备 SN（必填，无默认值；禁止把真实柜机 SN 写进源码）</li>
 *   <li>{@code JIANGYI_SIM_CLASS_ID} — 模拟识别 classId，默认 {@code 1}</li>
 *   <li>{@code JIANGYI_SIM_QTY} — 模拟数量，默认 {@code 1}</li>
 *   <li>{@code JIANGYI_SIM_SHOPPING_MS} — 拉门到识别上报的间隔，默认 {@code 3000}</li>
 *   <li>{@code JIANGYI_SIM_TEXT_NAME} —（二期）按 textName 从 classes.txt 对照行号取 classId
 *       （0-based，可用 {@code JIANGYI_SIM_CLASS_ID_BASE} 改 1-based）；设置后覆盖
 *       {@code JIANGYI_SIM_CLASS_ID}。classes 内容来自 updateModel 下发的 textUrl</li>
 *   <li>{@code JIANGYI_SIM_RECONNECT_MS} — WS 断开后重连退避间隔，默认 {@code 5000}</li>
 *   <li>{@code JIANGYI_SIM_RECONNECT_MAX} — 最大重连次数，默认 {@code 10}；{@code 0} 关闭重连
 *       （断开即退出，旧行为）</li>
 * </ul>
 *
 * <p>用法：{@code java -jar device-simulator.jar jiangyi}（模块 shade 入口见 pom exec 配置，
 * 或直接运行主类）。</p>
 */
public class JiangyiDeviceSimulator implements WebSocket.Listener {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final String base;
    private final String deviceSn;
    private final int classId;
    private final int qty;
    private final long shoppingMs;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    private volatile String token;
    private volatile String identifier;
    private volatile WebSocket ws;
    /** 二期：最近一次 updateModel 的模型上下文（下载模拟 + classes 对照取 classId）。 */
    private volatile String currentModelName;
    private volatile String currentTextUrl;
    private volatile List<String> classesRows = List.of();
    /** 当前 WS 断开信号；§09#57 重连循环每轮重建（原 final 单发版只支持一次连接）。 */
    private volatile CountDownLatch keepAlive = new CountDownLatch(1);

    public JiangyiDeviceSimulator(String base, String deviceSn, int classId, int qty, long shoppingMs) {
        this.base = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        this.deviceSn = deviceSn;
        this.classId = classId;
        this.qty = qty;
        this.shoppingMs = shoppingMs;
    }

    public static void main(String[] args) throws Exception {
        String base = env("JIANGYI_GATEWAY_BASE", "http://localhost:18084");
        String deviceSn = env("JIANGYI_DEVICE_SN", "");
        if (deviceSn.isBlank()) {
            throw new IllegalStateException(
                    "缺少 JIANGYI_DEVICE_SN：请通过环境变量传入测试柜 SN，源码不再内置默认 SN");
        }
        int classId = Integer.parseInt(env("JIANGYI_SIM_CLASS_ID", "1"));
        int qty = Integer.parseInt(env("JIANGYI_SIM_QTY", "1"));
        long shoppingMs = Long.parseLong(env("JIANGYI_SIM_SHOPPING_MS", "3000"));
        new JiangyiDeviceSimulator(base, deviceSn, classId, qty, shoppingMs).run();
    }

    private void run() throws Exception {
        // §09#54：显式「模拟器」标记——本进程的 token 换取/开门流程/模型回执全是模拟器行为，
        // 不代表真机固件；联调全绿不等于真机可用（差异清单见类注释）。
        log("【模拟器】本进程是联调模拟器（jiangyi），以下行为不代表真机固件：");
        log("【模拟器】base=" + base + " sn=" + deviceSn);
        // ① 取 token（V16 §4.2.3：设备以 SN 换 token）
        fetchToken();
        // ② WS 在线（wss://…/websocket/device/{identifier}?token=）
        // §09#57：原实现零重连——网关重启/网络抖动后进程直接退出，联调者易误判设备仍在线。
        // 改为有限次自动重连：复用已取 token（TTL 7 天）与 identifier，不重走 SN 换 token；
        // 默认 10 次 × 5s 退避，可用 env 调整，JIANGYI_SIM_RECONNECT_MAX=0 恢复旧行为（断开即退）。
        long backoffMs = Math.max(1000L, Long.parseLong(env("JIANGYI_SIM_RECONNECT_MS", "5000")));
        int maxRetries = Integer.parseInt(env("JIANGYI_SIM_RECONNECT_MAX", "10"));
        int failures = 0;
        while (true) {
            // latch 在连接前重建：连接过程中若已断开（onClose/onError），countDown 落在本轮 latch 上
            keepAlive = new CountDownLatch(1);
            try {
                connectWebSocket();
            } catch (Exception e) {
                failures++;
                if (maxRetries <= 0 || failures > maxRetries) {
                    log("连接失败 " + failures + " 次，放弃退出（需人工排查后重启）");
                    return;
                }
                log("连接失败：" + e.getMessage() + "，" + backoffMs + "ms 后重试（"
                        + failures + "/" + maxRetries + "）");
                Thread.sleep(backoffMs);
                continue;
            }
            failures = 0;
            log("在线等待 openDoor 指令…（Ctrl+C 退出）");
            keepAlive.await(); // onClose / onError 会 countDown
            if (maxRetries <= 0) {
                log("WS 已断开（重连已关闭），退出");
                return;
            }
            log("WS 已断开，第 " + (failures + 1) + "/" + maxRetries + " 次重连（" + backoffMs + "ms 后）…");
            Thread.sleep(backoffMs);
        }
    }

    /** ③ 收到购物开门指令 → 模拟用户：开锁 → 拉门 → 购物 → 关门识别。 */
    private void onOpenDoor(String sessionId) {
        // §09#54：关键路径标记——以下全自动流程是模拟器行为；真机是用户实拉门/实识别，
        // 且真机会回 openDoorSure 门回执，本模拟器不回（见类注释差异清单）。
        log("收到 openDoor orderNo=" + sessionId + "（=我方 sessionId）【模拟器行为，不代表真机】");
        try {
            post("/jiangyi/api/device/uploadLockState",
                    body().put("orderNo", sessionId).put("lockStatus", "success"));
            log("已上报开锁成功 lockStatus=success");
            post("/jiangyi/api/device/uploadDoorState",
                    body().put("orderNo", sessionId).put("doorStatus", "success"));
            log("已上报拉门 doorStatus=success，购物 " + shoppingMs + "ms…");
            Thread.sleep(shoppingMs);
            int effectiveClassId = resolveClassId();
            ObjectNode form = MAPPER.createObjectNode();
            form.put("classId", effectiveClassId);
            form.put("quantity", qty);
            ArrayNode forms = MAPPER.createArrayNode().add(form);
            ObjectNode recognition = body().put("orderNo", sessionId);
            recognition.set("forms", forms);
            post("/jiangyi/api/orderProduct/addRecognitionGoodsToOrder", recognition);
            log("已上报识别结果 forms=[{classId=" + effectiveClassId + ", quantity=" + qty
                    + "}]，流程结束（结算在 trade 侧）");
        } catch (Exception e) {
            log("模拟流程失败：" + e.getMessage());
        }
    }

    /**
     * 二期：识别 classId 取值。设置 JIANGYI_SIM_TEXT_NAME 时按 classes.txt 行号对照
     * （classes 源自最近一次 updateModel 的 textUrl）；行不存在/未拉到 classes 则回落
     * 固定 JIANGYI_SIM_CLASS_ID 并告警。
     */
    private int resolveClassId() {
        String textName = env("JIANGYI_SIM_TEXT_NAME", "");
        if (textName.isBlank() || classesRows.isEmpty()) {
            return classId;
        }
        int base = Integer.parseInt(env("JIANGYI_SIM_CLASS_ID_BASE", "0"));
        for (int i = 0; i < classesRows.size(); i++) {
            if (classesRows.get(i).equals(textName)) {
                log("classes 对照：textName=\"" + textName + "\" → classId=" + (i + base)
                        + "（行 " + (i + 1) + "，base=" + base + "）");
                return i + base;
            }
        }
        log("警告：classes 中未找到 textName=\"" + textName + "\"，回落固定 classId=" + classId);
        return classId;
    }

    /** 二期（V16 §4.3.2.9）：收到 updateModel → 模拟下载 model/text → 上报 downloadModelNotify。 */
    private void onUpdateModel(JsonNode content) {
        try {
            String modelName = content.path("modelName").asText("");
            String modelUrl = content.path("modelUrl").asText("");
            String textUrl = content.path("textUrl").asText("");
            int quantity = content.path("quantity").asInt(-1);
            log("收到 updateModel modelName=" + modelName + " quantity=" + quantity
                    + " modelUrl=" + modelUrl);
            // 模拟机器端下载：GET model 文件（只验证可达性，不落盘）
            if (!modelUrl.isBlank()) {
                HttpResponse<String> modelResp = http.send(HttpRequest.newBuilder()
                                .uri(URI.create(modelUrl)).timeout(Duration.ofSeconds(30))
                                .GET().build(),
                        HttpResponse.BodyHandlers.ofString());
                log("模拟下载模型 " + modelUrl + " → " + modelResp.statusCode());
            }
            // 拉 classes.txt 建立行号对照（识别 classId 用）
            if (!textUrl.isBlank()) {
                HttpResponse<String> textResp = http.send(HttpRequest.newBuilder()
                                .uri(URI.create(textUrl)).timeout(Duration.ofSeconds(30))
                                .GET().build(),
                        HttpResponse.BodyHandlers.ofString());
                if (textResp.statusCode() == 200 && textResp.body() != null) {
                    classesRows = java.util.Arrays.stream(textResp.body().split("\r?\n"))
                            .map(String::strip).filter(s -> !s.isEmpty()).toList();
                    currentTextUrl = textUrl;
                    log("classes 已缓存 " + classesRows.size() + " 行（前 3 行：" + classesRows.stream()
                            .limit(3).toList() + "…）");
                }
            }
            currentModelName = modelName;
            // 回执（V16 §4.2.5 PDF 原件核对）：downloadModelNotify 是设备 HTTP POST
            // 商户服务器 /deviceInfo/downloadModelNotify（Authorization 头 + identifier/modelName），
            // 不是 WS 上行——真机固件按此实现，模拟器对齐真机行为；成功后机器端重启，模拟器不重启只回执
            post("/jiangyi/api/deviceInfo/downloadModelNotify",
                    body().put("identifier", identifier).put("modelName", modelName));
            log("已上报 downloadModelNotify（HTTP §4.2.5）modelName=" + modelName);
            // §09#57：补发 WS 上行 updateModelSure（log3 真机实证形态 {"msgType":"updateModelSure",
            // "msgContent":""}，网关 DeviceWebSocketHandler 按 deviceId 清空 MODEL 看门狗队列）。
            // 原实现只发 HTTP downloadModelNotify、缺这一帧 → 网关 10 分钟模型下发超时
            // （SessionWatchdog MODEL_TIMEOUT_MS）必然假红置 FAILED。
            sendWs("{\"msgType\":\"updateModelSure\",\"msgContent\":\"\"}");
            log("已上行 WS updateModelSure（§09#57，模拟真机回执）modelName=" + modelName);
        } catch (Exception e) {
            log("updateModel 模拟失败：" + e.getMessage());
        }
    }

    // ---------- 基础设施 ----------

    private void fetchToken() throws Exception {
        // §09#59：按 V16 §4.2.3 厂商协议原样「仅凭 deviceSn 单因子换 token」——这是将邑真机
        // 协议语义，模拟器刻意不改；单因子的安全加固在网关侧（P1-12：已绑定+已激活双前置
        // 已修），不在模拟器。非法 SN/未激活/429 等负例只有真机或专项测试能覆盖。
        JsonNode resp = post("/jiangyi/api/token/openDoorDeviceStatus",
                body().put("deviceSn", deviceSn), false);
        JsonNode data = resp.path("data");
        if (resp.path("status").asInt() != 200 || data.path("token").asText("").isBlank()) {
            throw new IllegalStateException("取 token 失败：status=" + resp.path("status").asInt() + " " + maskSecret(resp.toString()));
        }
        this.token = data.path("token").asText();
        this.identifier = data.path("identifier").asText("");
        log("token 已获取 identifier=" + identifier);
        // §4.2.4（PDF 原件核对）：真机取 token 后调 /deviceInfo/getDetail 换设备编码（WS 路径依此拼）；
        // 模拟器走一遍验证该端点（返回的 identifier 应与 token data 一致，不一致以 getDetail 为准）
        JsonNode detail = post("/jiangyi/api/deviceInfo/getDetail", MAPPER.createObjectNode());
        String detailIdentifier = detail.path("data").path("identifier").asText("");
        if (!detailIdentifier.isBlank() && !detailIdentifier.equals(identifier)) {
            log("警告：getDetail identifier=" + detailIdentifier + " ≠ token identifier=" + identifier
                    + "，以 getDetail 为准（§4.2.4 语义）");
            this.identifier = detailIdentifier;
        }
    }

    private void connectWebSocket() throws Exception {
        String wsBase = base.replaceFirst("^http", "ws");
        URI uri = URI.create(wsBase + "/websocket/device/" + identifier + "?token=" + token);
        http.newWebSocketBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .buildAsync(uri, this)
                .get();
        log("WS 已连接 " + maskSecret(uri.toString()));
    }

    private JsonNode post(String path, ObjectNode body) throws Exception {
        return post(path, body, true);
    }

    private JsonNode post(String path, ObjectNode payload, boolean withAuth) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(base + path))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(payload)));
        if (withAuth) {
            builder.header("Authorization", "Bearer " + token);
        }
        HttpResponse<String> resp = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        JsonNode node = MAPPER.readTree(resp.body() == null || resp.body().isBlank() ? "{}" : resp.body());
        log("POST " + path + " → " + resp.statusCode() + " " + maskSecret(resp.body()));
        return node;
    }

    private static ObjectNode body() {
        return MAPPER.createObjectNode();
    }

    /** WS 上行一帧完整文本；失败只记日志——回执通道故障不应中断模拟器主流程（§09#57）。 */
    private void sendWs(String text) {
        WebSocket socket = this.ws;
        if (socket == null) {
            log("WS 上行跳过（未连接）：" + text);
            return;
        }
        try {
            socket.sendText(text, true);
        } catch (Exception e) {
            log("WS 上行失败：" + e.getMessage());
        }
    }

    private static String env(String key, String def) {
        String v = System.getenv(key);
        return v == null || v.isBlank() ? def : v.trim();
    }

    private static void log(String msg) {
        System.out.println("[jiangyi-sim] " + msg);
    }

    // ---------- WebSocket.Listener ----------

    @Override
    public void onOpen(WebSocket webSocket) {
        WebSocket.Listener.super.onOpen(webSocket);
        this.ws = webSocket;
        webSocket.request(1);
    }

    @Override
    public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
        try {
            JsonNode node = MAPPER.readTree(data.toString());
            String msgType = node.path("msgType").asText();
            if ("openDoor".equalsIgnoreCase(msgType)) {
                String sessionId = node.path("msgContent").asText("");
                if (sessionId.isBlank()) {
                    log("收到空 msgContent（强制开门）——一期不支持，忽略");
                } else {
                    new Thread(() -> onOpenDoor(sessionId), "jiangyi-sim-flow").start();
                }
            } else if ("updateModel".equalsIgnoreCase(msgType)) {
                new Thread(() -> onUpdateModel(node.path("msgContent")), "jiangyi-sim-model").start();
            } else {
                log("WS 下行：" + data);
            }
        } catch (Exception e) {
            log("WS 下行解析失败：" + data);
        }
        webSocket.request(1);
        return null;
    }

    @Override
    public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
        log("WS 关闭 statusCode=" + statusCode + " reason=" + reason);
        keepAlive.countDown();
        return WebSocket.Listener.super.onClose(webSocket, statusCode, reason);
    }

    @Override
    public void onError(WebSocket webSocket, Throwable error) {
        log("WS 错误：" + error.getMessage());
        keepAlive.countDown();
    }
    /**
     * §09#55（2026-12-06）：token TTL 7 天且单因子可换，任何 stdout 输出都脱敏——
     * 原 WS 日志带完整 ?token=、POST 日志打完整响应体，取 token 失败时整个 JSON 进异常消息。
     * 这里只保留前 8 位便于联调对照（与审计建议一致），其余截断。
     */
    private static String maskSecret(String text) {
        if (text == null) {
            return null;
        }
        String masked = text.replaceAll("(token=)([A-Za-z0-9._-]{8})[A-Za-z0-9._-]*", "$1$2…");
        masked = masked.replaceAll("(\"token\"\\s*:\\s*\")([A-Za-z0-9._-]{8})[A-Za-z0-9._-]*", "$1$2…");
        return masked;
    }

}
