package com.aicabinet.jiangyi.ws;

import com.aicabinet.jiangyi.auth.DeviceTokenService;
import com.aicabinet.jiangyi.client.TradeInternalClient;
import com.aicabinet.jiangyi.tracker.CommandTracker;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.Claims;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.io.IOException;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * 将邑设备 WS 通道（CB-022）：identifier → 会话登记 + 开门指令下发。
 *
 * <p>下行（商户 → 设备）：购物开门 {@code {msgType:"openDoor", msgContent:"<sessionId>"}}——
 * orderNo=我方 sessionId（方案 §4 枢纽，V16 §4.3.2.7）；空 msgContent=强制开门，
 * 本网关一律拒绝下发（一期边界，方案 §4A）。</p>
 *
 * <p>上行（设备 → 商户 WS）：模式一协议的状态/识别上报走 HTTP 面（uploadDoorState /
 * addRecognitionGoodsToOrder 等），WS 上行预期只有心跳/回执类消息——心跳按 V16 §4.3.1
 * 回发 PONG 并节流转报 trade 维持在线态；其余宽松解析记 debug 不做业务处理
 * （铁律：未知消息宁可忽略也不误当业务数据）。建连/断开同步 trade 设备在线状态。</p>
 *
 * <p>P2（WS 鉴权缓存+异步发送）：连接级复核走 {@link WsAuthCache} 短 TTL 缓存
 * （握手/建连仍全量校验；DB 侧吊销最迟 TTL 后生效，语义见该类）；心跳快速路径不查 trade，
 * 只做本地验签+更新活跃时间，缓存过期时异步复核；下行走 per-session 有界异步队列
 * （{@link SessionSendQueue}），关键指令有界等待真实发送结果，队列满/超时断开慢会话
 * 而非静默丢弃，PONG 可丢。</p>
 */
@Component
public class DeviceWebSocketHandler extends TextWebSocketHandler implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(DeviceWebSocketHandler.class);

    public static final String MSG_TYPE_OPEN_DOOR = "openDoor";
    /** 补货开门（V16 §4.3.2.4，收尾E）：msgContent=补货单号（=trade 补货会话 id）。 */
    public static final String MSG_TYPE_SEND_OPEN_STOCK_DOOR = "sendOpenStockDoor";
    public static final String MSG_TYPE_UPDATE_MODEL = "updateModel";
    /** 设备模型下发完成回执。V16 §4.2.5 PDF 原件核对：主通道是设备 HTTP POST
     * /deviceInfo/downloadModelNotify（DeviceInfoController）；本 WS 分支为宽容兜底。 */
    public static final String MSG_TYPE_DOWNLOAD_MODEL_NOTIFY = "downloadModelNotify";
    /** 视频拉取（V16 §4.3.2.11）双向同字：云→设备=按 msgContent 单号查本地 mp4 上传；
     *  设备→云=「上传失败求重发」或「本地无此单视频」上报（固件 UploadIdentifyResult.uploadFailNew /
     *  DealSocketMsg .line 186-200 两种成因同帧，不可盲目自动重发——无文件单会成回环）。 */
    public static final String MSG_TYPE_UPLOAD_ERROR_ORDER_VIDEOS = "sendUploadErrorOrderVideos";
    /** 门磁查询（V16 §4.3.2.12 可选）：回执走 HTTP §4.2.16 deviceInfo/getDoorInfo。 */
    public static final String MSG_TYPE_GET_DOOR_STATE = "getDoorState";

    private final ObjectMapper objectMapper = new ObjectMapper();

    private final TradeInternalClient tradeInternalClient;

    private final DeviceTokenService deviceTokenService;

    private final CommandTracker commandTracker;

    /** identifier → 在线 WS 会话（单设备单连接；新连接顶替旧连接）。 */
    private final Map<String, WebSocketSession> sessions = new ConcurrentHashMap<>();

    /** identifier → 上次 wsOnline 上报时刻（ms）。心跳桥接节流：60s 内不重复打 trade。 */
    private final Map<String, Long> lastOnlineReportAt = new ConcurrentHashMap<>();

    /** identifier → 上次自动门磁查询下发时刻（ms）。同一开门常连报 uploadDoorState +
     *  uploadDeviceOpenStatus 两条，3s 节流只发一帧；手动「查询门磁」走关键下行不经此节流。 */
    private final Map<String, Long> lastDoorQueryAt = new ConcurrentHashMap<>();
    private static final long DOOR_QUERY_THROTTLE_MS = 3_000L;

    /** 心跳上报节流窗口：trade 巡检 2 分钟无 updated_at 刷新即判离线（DevicePresenceService），
     *  60s 上报一次留足冗余；将邑真机心跳周期见 V16 §4.3.1。 */
    private static final long ONLINE_REPORT_INTERVAL_MS = 60_000L;

    /** 鉴权缓存默认 TTL：吊销最迟 10s 后对已建连接生效（见 WsAuthCache 吊销语义）。 */
    static final long DEFAULT_AUTH_CACHE_TTL_MS = 10_000L;
    /** per-session 下行队列默认容量：正常下行低频，64 已远超突发量，满即慢客户端信号。 */
    static final int DEFAULT_SEND_QUEUE_CAPACITY = 64;
    /** 下行排队+发送默认截止：开门回执 watchdog 为 15s，5s 内未发出按慢客户端断开。 */
    static final long DEFAULT_SEND_TIMEOUT_MS = 5_000L;

    private final WsAuthCache authCache;
    private final int sendQueueCapacity;
    private final long sendTimeoutMs;
    private final LongSupplier clock;

    /** sessionId → 该会话下行队列（与 sessions 登记同生命周期，顶替/断开/failClosed 时关闭）。 */
    private final Map<String, SessionSendQueue> senders = new ConcurrentHashMap<>();

    /** identifier → 最近心跳时刻（ms，本地时钟）。心跳快速路径只更新此表，不查 trade。 */
    private final Map<String, Long> lastSeenAt = new ConcurrentHashMap<>();

    /** 心跳触发的异步复核 single-flight + 节流（identifier 维度）。 */
    private final Set<String> revalidating = ConcurrentHashMap.newKeySet();
    private final Map<String, Long> lastRevalidateAt = new ConcurrentHashMap<>();

    /** drain/异步复核线程池：慢会话只占自己一条 drain 线程，不阻塞其他会话。 */
    private final ExecutorService sendExecutor =
            Executors.newCachedThreadPool(daemonThreads("jiangyi-ws-send-"));
    /** 发送超时 watchdog：到截止时刻仍阻塞在 sendMessage 即断开慢客户端。 */
    private final ScheduledExecutorService sendWatchdog =
            Executors.newScheduledThreadPool(1, daemonThreads("jiangyi-ws-watchdog-"));
    /** 在线/离线回执单线程串行队列（第16轮）：此前 reportOnline/Offline 在 WS/
     * watchdog 线程同步调 trade（10s/30s 超时）——心跳 PONG 被拖、发送超时
     * watchdog 被占，且迟到的 offline 可覆盖重连后的 online（trade 无代次校验，
     * 设备明明在线却被标离线至下个心跳节流窗口）。串行+执行时会话新旧校验
     * 双保险：过期回执直接跳过。 */
    private final ExecutorService presenceExecutor =
            Executors.newSingleThreadExecutor(daemonThreads("jiangyi-ws-presence-"));

    private final AtomicLong pongDroppedCount = new AtomicLong();
    private final AtomicLong queueFullCount = new AtomicLong();
    private final AtomicLong sendTimeoutCount = new AtomicLong();

    @Autowired
    public DeviceWebSocketHandler(TradeInternalClient tradeInternalClient,
                                  DeviceTokenService deviceTokenService,
                                  CommandTracker commandTracker,
                                  @Value("${aicabinet.jiangyi.ws.auth-cache-ttl-ms:10000}")
                                  long authCacheTtlMs,
                                  @Value("${aicabinet.jiangyi.ws.send-queue-capacity:64}")
                                  int sendQueueCapacity,
                                  @Value("${aicabinet.jiangyi.ws.send-timeout-ms:5000}")
                                  long sendTimeoutMs) {
        this(tradeInternalClient, deviceTokenService, commandTracker,
                authCacheTtlMs, sendQueueCapacity, sendTimeoutMs, System::currentTimeMillis);
    }

    public DeviceWebSocketHandler(TradeInternalClient tradeInternalClient,
                                  DeviceTokenService deviceTokenService,
                                  CommandTracker commandTracker) {
        this(tradeInternalClient, deviceTokenService, commandTracker,
                DEFAULT_AUTH_CACHE_TTL_MS, DEFAULT_SEND_QUEUE_CAPACITY,
                DEFAULT_SEND_TIMEOUT_MS, System::currentTimeMillis);
    }

    /** 测试构造：可注入 TTL/队列容量/发送超时与时钟，验证缓存过期与慢客户端语义。 */
    DeviceWebSocketHandler(TradeInternalClient tradeInternalClient,
                           DeviceTokenService deviceTokenService,
                           CommandTracker commandTracker,
                           long authCacheTtlMs, int sendQueueCapacity, long sendTimeoutMs,
                           LongSupplier clock) {
        this.tradeInternalClient = tradeInternalClient;
        this.deviceTokenService = deviceTokenService;
        this.commandTracker = commandTracker;
        this.clock = clock;
        this.authCache = new WsAuthCache(authCacheTtlMs, clock);
        this.sendQueueCapacity = Math.max(1, sendQueueCapacity);
        this.sendTimeoutMs = Math.max(100L, sendTimeoutMs);
    }

    @Override
    public void destroy() {
        sendWatchdog.shutdownNow();
        sendExecutor.shutdownNow();
        presenceExecutor.shutdownNow();
    }

    private static ThreadFactory daemonThreads(String prefix) {
        AtomicInteger seq = new AtomicInteger();
        return runnable -> {
            Thread thread = new Thread(runnable, prefix + seq.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        String identifier = attrIdentifier(session);
        if (identifier == null) {
            return;
        }
        // WA-004：握手与建连之间 token 可能过期/吊销；先复核再顶替旧连接，失败不触碰旧登记。
        // P2：建连复核强制全量（不读鉴权缓存，与握手同级），通过后写入缓存供后续帧/下行复用。
        if (!authorize(session, identifier, true, true)) {
            return;
        }
        register(session, identifier);
        log.info("jiangyi ws connected identifier={} session={} onlineDevices={}",
                identifier, session.getId(), sessions.size());
        // 2026-10-09 联调缺陷⑥：建连即上报 trade（此前 wsOnline 是死代码，trade 侧
        // device_info.online_status 恒 OFFLINE → 开门 409「设备离线」）。失败不断连。
        reportOnline(session, identifier, attrDeviceId(session));
        // 上线即刷门磁快照：快照只由 §4.2.16 回执更新，无此触发时后台会长期停在
        // 上次手动查询的旧值（2026-12-25 实证：真机在线+消费成功，快照仍停 12-18）。
        sendDoorStateQuery(identifier);
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        String identifier = attrIdentifier(session);
        if (identifier == null) {
            return;
        }
        // 只移除自己登记的那条（顶替语义下旧连接关闭不动新连接的登记）。
        // AU-190（2026-10-18 批次 5）：remove 双参判定成功 = 本连接仍是当前登记会话才报离线；
        // 旧实现无条件 reportOffline ⇒ 新连接顶替后旧连接关闭把仍在线的设备误报离线。
        boolean wasCurrent = sessions.remove(identifier, session);
        closeSender(session);
        if (wasCurrent) {
            lastOnlineReportAt.remove(identifier);
            lastDoorQueryAt.remove(identifier);
            lastSeenAt.remove(identifier);
            lastRevalidateAt.remove(identifier);
        }
        log.info("jiangyi ws disconnected identifier={} session={} status={} wasCurrent={} onlineDevices={}",
                identifier, session.getId(), status, wasCurrent, sessions.size());
        if (wasCurrent) {
            reportOffline(session, identifier, attrDeviceId(session));
        } else {
            log.info("jiangyi ws stale close ignored (replaced by newer session) identifier={}", identifier);
        }
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        String identifier = attrIdentifier(session);
        if (identifier == null) {
            return;
        }
        JsonNode node;
        try {
            node = objectMapper.readTree(message.getPayload());
        } catch (Exception e) {
            // 非 JSON 帧不做业务处理也不触发鉴权（原实现先鉴权后解析；无业务面可达，
            // 吊销由下一合法帧/心跳本地验签/下行复核收口）。
            log.debug("jiangyi ws upstream non-JSON identifier={} len={}",
                    identifier, message.getPayload().length());
            return;
        }
        if ("heartBeat".equalsIgnoreCase(node.path("msgType").asText())) {
            handleHeartbeat(session, identifier);
            return;
        }
        // WA-004：非心跳上行先复核（P2：TTL 内走鉴权缓存，不查 trade）。
        if (!authorize(session, identifier, false, false)) {
            return;
        }
        registerIfMissing(session, identifier);
        handleAuthorizedTextMessage(session, message, node, identifier);
    }

    /**
     * 心跳快速路径（P2）：不查 trade/DB。基本帧校验 = JSON 已解析且 msgType=heartBeat
     * （调用方保证）+ token 存在且本地验签/exp/身份声明与会话属性一致（本地计算，无 IO）。
     * 只更新活跃时间；PONG 走可丢异步队列。缓存有效时节流上报 trade 在线态；
     * 缓存过期时不阻塞心跳线程查 trade，改异步复核（single-flight+节流），
     * 复核通过后补报在线、被拒则 failClosed、依赖不可用保持连接（P1-13）。
     * 未登记会话（建连时 trade 不可用未登记）走同步全量复核+补登记，保留既有自愈路径；
     * 已被顶替的旧会话心跳按 WA-004 拒绝并只关闭旧会话。
     */
    private void handleHeartbeat(WebSocketSession session, String identifier) {
        WebSocketSession current = sessions.get(identifier);
        if (current == null) {
            if (!authorize(session, identifier, false, false)) {
                return;
            }
            registerIfMissing(session, identifier);
        } else if (!session.equals(current)) {
            authorize(session, identifier, false, false);
            return;
        } else if (!verifyTokenLocally(session, identifier)) {
            return;
        }
        lastSeenAt.put(identifier, clock.getAsLong());
        // 先回 PONG 再上报/复核（第16轮）：此前 reportOnline 同步调 trade（30s 读超时）
        // 排在 PONG 之前，trade 慢时心跳应答被拖过设备判死阈值 ⇒ 无谓断连重连。
        enqueueDroppable(session, identifier, Map.of(
                "status", 200,
                "msgType", "heartBeat",
                "msgContent", "PONG"));
        String token = attrToken(session);
        if (authCache.isValid(token, attrDeviceId(session), identifier)) {
            // 心跳桥接：V16「心跳保持则机器在线」→ trade 巡检按 device_info.updated_at
            // 判活（2 分钟），节流转发心跳维持在线态（缺陷⑥ 的持续侧；断开侧见 closed）。
            reportOnlineThrottled(session, identifier, attrDeviceId(session));
        } else {
            // 缓存过期：不向 trade 刷新在线态（避免已吊销设备被心跳续命），异步复核收口。
            scheduleRevalidate(session, identifier);
        }
        // 🔴 电源感知厂商缺口（2026-12-24 核对）：心跳帧只有 PING，无市电/电池字段；
        // 状态上报（getDeviceSimInfo 等）同样无 power/battery/voltage。备用电池约半小时
        // 供电期间本网关无从感知断供，trade 侧 DevicePowerService 无信号恒不触发，
        // 现场断电靠运营手动停售（docs/ops/power-outage-runbook.md）。
        // 将邑若补电源字段，在此解析并转发 trade 心跳 mainsPower/batteryLevelPercent。
        // 心跳契约（2026-10-19 log3 修订）：真机发 {msgType:"heartBeat",msgContent:"PING"}，
        // 将邑云固定回 {status:200,msgType:"heartBeat",msgContent:"PONG"}（见上方先行入队）——
        // 固件日志对 heartBeat 帧统一记「收到心跳消息」，msgContent 值比对行为未定义；
        // 按真云行为固定回 PONG（不回显 PING），status 恒带（真云全带）。
    }

    /** 心跳本地验签：签名/exp/身份声明失配即 failClosed；不查 trade。 */
    private boolean verifyTokenLocally(WebSocketSession session, String identifier) {
        try {
            String token = attrToken(session);
            String deviceId = attrDeviceId(session);
            if (token == null || token.isBlank() || deviceId == null) {
                throw new IllegalStateException("missing token");
            }
            Claims claims = deviceTokenService.verify(token);
            if (!deviceId.equals(claims.getSubject())
                    || !identifier.equals(claims.get(DeviceTokenService.CLAIM_IDENTIFIER, String.class))) {
                throw new IllegalStateException("token identity mismatch");
            }
            return true;
        } catch (Exception e) {
            failClosed(session, identifier, e.getClass().getSimpleName());
            return false;
        }
    }

    /** 缓存过期后的异步全量复核：心跳线程不等待 trade；节流避免 trade 故障时每心跳一打。 */
    private void scheduleRevalidate(WebSocketSession session, String identifier) {
        long now = clock.getAsLong();
        Long last = lastRevalidateAt.get(identifier);
        if (last != null && now - last < Math.max(1_000L, sendTimeoutMs)) {
            return;
        }
        if (!revalidating.add(identifier)) {
            return;
        }
        lastRevalidateAt.put(identifier, now);
        try {
            sendExecutor.execute(() -> {
                try {
                    // 仅当仍是当前登记会话才复核/补报，避免顶替后误伤新连接。
                    if (session.equals(sessions.get(identifier))
                            && authorize(session, identifier, false, true)) {
                        reportOnlineThrottled(session, identifier, attrDeviceId(session));
                    }
                } finally {
                    revalidating.remove(identifier);
                }
            });
        } catch (RuntimeException e) {
            revalidating.remove(identifier);
            log.debug("jiangyi ws revalidate rejected identifier={}", identifier);
        }
    }

    /**
     * 补登记（2026-12-12）：建连时若 trade 不可用，{@code authorize} 的「依赖不可用」分支按 P1-13
     * 保持连接、返回 false ⇒ {@code afterConnectionEstablished} 直接 return，**连接保留但不登记**。
     * 此后心跳复核通过也不补登记 ⇒ 网关 {@code isOnline} 恒 false、开门恒 503，而 trade 侧已显示在线，
     * 设备有 PONG 无重连动机，可长期卡住。这里在复核通过后补登记 + 上报在线。
     */
    private void registerIfMissing(WebSocketSession session, String identifier) {
        if (session.equals(sessions.get(identifier))) {
            return;
        }
        register(session, identifier);
        log.info("jiangyi ws late registered identifier={} session={} onlineDevices={}",
                identifier, session.getId(), sessions.size());
        reportOnline(session, identifier, attrDeviceId(session));
        sendDoorStateQuery(identifier); // 补登记同建连：刷门磁快照（见 afterConnectionEstablished）
    }

    /** 登记为当前会话并顶替旧连接（旧连接的发送队列先关，待发关键指令以 false 完成）。 */
    private void register(WebSocketSession session, String identifier) {
        WebSocketSession prev = sessions.put(identifier, session);
        senderFor(session, identifier);
        if (prev != null && !prev.getId().equals(session.getId())) {
            closeSender(prev);
            if (prev.isOpen()) {
                log.info("jiangyi ws replacing stale session identifier={} prevSession={}",
                        identifier, prev.getId());
                try {
                    prev.close(CloseStatus.POLICY_VIOLATION);
                } catch (IOException e) {
                    log.debug("jiangyi ws stale session close failed identifier={}", identifier, e);
                }
            }
        }
    }

    private void handleAuthorizedTextMessage(WebSocketSession session, TextMessage message,
                                             JsonNode node, String identifier) {
        try {
            // 真机回执分发（2026-10-19 log3 实证，V15/V16 文档均无 *Sure 帧）：
            // sendOpenStockDoorSure msgContent=下单发出去的单号原样回 → 撤销 OPEN 15s 超时登记。
            if ("sendOpenStockDoorSure".equalsIgnoreCase(node.path("msgType").asText())
                    || "openDoorSure".equalsIgnoreCase(node.path("msgType").asText())) {
                String ackNo = node.path("msgContent").asText("");
                String deviceId = attrDeviceId(session);
                if (deviceId != null && !ackNo.isBlank()) {
                    boolean done = commandTracker.complete(CommandTracker.Kind.OPEN, ackNo, deviceId);
                    log.info("jiangyi ws door ack identifier={} no={} completed={}", identifier, ackNo, done);
                    // 中危：tracker 未匹配（跨机伪造/无登记/重复回执）不得转发 trade，
                    // 否则任意已鉴权设备报他机 sessionId 即可救援/推进他机会话。
                    if (done) {
                        forwardDoorAck(deviceId, ackNo);
                    }
                }
                return;
            }
            // updateModelSure msgContent 为空串（log3 实证）→ 按 deviceId 撤销 MODEL 登记全部条目。
            if ("updateModelSure".equalsIgnoreCase(node.path("msgType").asText())) {
                String deviceId = attrDeviceId(session);
                if (deviceId != null) {
                    int done = commandTracker.completeByDevice(CommandTracker.Kind.MODEL, deviceId);
                    log.info("jiangyi ws model ack identifier={} completed={}", identifier, done);
                }
                return;
            }
            // 模型下发完成回执（V16 §4.2.5）：宽容解析——只取 modelName，真实 msgContent
            // 形态待真机实锤（对象/字符串都容忍），缺失记 debug 不崩（CB-023 台账局限 2）。
            if (MSG_TYPE_DOWNLOAD_MODEL_NOTIFY.equalsIgnoreCase(node.path("msgType").asText())) {
                String deviceId = attrDeviceId(session);
                JsonNode content = node.path("msgContent");
                String modelName = content.isObject()
                        ? content.path("modelName").asText(null)
                        : (content.isTextual() ? content.asText() : null);
                if (deviceId != null && modelName != null && !modelName.isBlank()) {
                    try {
                        tradeInternalClient.modelConfirmed(deviceId, modelName);
                        log.info("jiangyi ws model confirmed deviceId={} modelName={}", deviceId, modelName);
                    } catch (Exception e) {
                        log.warn("jiangyi ws model-confirmed report failed deviceId={}: {}", deviceId, e.getMessage());
                    }
                } else {
                    log.debug("jiangyi ws downloadModelNotify without modelName identifier={} payload={}",
                            identifier, truncateForLog(message.getPayload()));
                }
                return;
            }
            // 音量执行回执（2026-11-10 真机实证，V16 文档未定义）：下发 sendDeviceSoundSwitch/
            // Volume 后固件回同名 *Sure。显式 INFO 留痕（此前落 WARN 未处理台账，与真未知帧混杂），
            // 使「现场听感无效」可判读：有 dispatched 无 sound ack=帧未被固件执行；
            // 有 ack 仍无效=固件已执行，问题在扬声器/档位听感侧。msgContent 原样记录不作事务数据。
            if ("sendDeviceSoundSwitchSure".equalsIgnoreCase(node.path("msgType").asText())
                    || "sendDeviceSoundVolumeSure".equalsIgnoreCase(node.path("msgType").asText())) {
                log.info("jiangyi ws sound ack identifier={} deviceId={} msgType={} msgContent={}",
                        identifier, attrDeviceId(session),
                        node.path("msgType").asText(""), node.path("msgContent").asText(""));
                return;
            }
            // 门磁/关门执行回执（V16 未定义，接口清单实证固件会回 getDoorStateSure/
            // closeDoorSure）：只留痕不推进状态。判读：有 dispatched 无 Sure=帧未被固件
            // 执行；有 Sure 无 §4.2.16 getDoorInfo=HTTP 回执腿出问题。
            if ("getDoorStateSure".equalsIgnoreCase(node.path("msgType").asText())
                    || "closeDoorSure".equalsIgnoreCase(node.path("msgType").asText())) {
                log.info("jiangyi ws door ack identifier={} deviceId={} msgType={} msgContent={}",
                        identifier, attrDeviceId(session),
                        node.path("msgType").asText(""), node.path("msgContent").asText(""));
                return;
            }
            // 视频拉取上报帧（设备→云）：单号原样回。两种成因同帧（上传失败求重发 / 本地无文件），
            // 不自动回拉避免无文件单回环；info 留痕供运营对照「拉取后仍无视频」。
            if (MSG_TYPE_UPLOAD_ERROR_ORDER_VIDEOS.equalsIgnoreCase(node.path("msgType").asText())) {
                log.info("jiangyi ws video-report upstream identifier={} orderNo={}",
                        identifier, node.path("msgContent").asText(""));
                return;
            }
            // 模式一业务上报全走 HTTP 面；WS 上行其余消息<b>仍不当事务处理</b>（铁律：未知消息
            // 宁可忽略也不误当业务数据），但 2026-10-21 起从 debug 升为 WARN 台账——与 HTTP 面
            // JIANGYI_PATH_UNIMPLEMENTED 对称：debug 级在生产的 INFO 阈值下等于静默丢帧，
            // 而固件下行回执族（*Sure / download*ModelNotify 变体）恰恰只在这条通道出现，
            // 需要可 grep 的清单才能决定补哪一条，而不是靠事后翻 logcat。
            // payload 截断（第16轮）：设备自报帧长不可信，全量 WARN 可被单机刷爆日志盘。
            log.warn("JIANGYI_WS_MSG_UNHANDLED identifier={} msgType={} payload={}",
                    identifier, truncateForLog(node.path("msgType").asText("")),
                    truncateForLog(message.getPayload()));
        } catch (Exception e) {
            log.debug("jiangyi ws upstream dispatch failed identifier={} len={}",
                    identifier, message.getPayload().length());
        }
    }

    /**
     * 解锁指令回执转发 trade。该回执只证明指令已执行，不证明物理拉门；
     * trade 用它救援 OPENING 会话，但保持 physicalOpenConfirmed=false。
     *
     * <p>2026-10-27 补货链与 2026-11-12 消费弱网链都依赖这条回执避免超时误杀。
     * 会话类型与终态判定统一由 trade 负责；转发失败仅告警，超时兜底仍在。</p>
     */
    private void forwardDoorAck(String deviceId, String sessionId) {
        try {
            boolean applied = tradeInternalClient.restockDoorOpened(deviceId, sessionId);
            log.info("jiangyi ws door-unlock ack forwarded deviceId={} sessionId={} applied={}",
                    deviceId, sessionId, applied);
        } catch (Exception e) {
            log.warn("jiangyi ws door-unlock ack forward failed deviceId={} sessionId={}: {}",
                    deviceId, sessionId, e.getMessage());
        }
    }

    /** 设备是否在线（开门路由前的健康判断）。identifier 空=离线（BOUND 设备
     * identifier 未回填时此前 sessions.get(null) 直接 NPE 500，第16轮）。 */
    public boolean isOnline(String identifier) {
        if (identifier == null || identifier.isBlank()) {
            return false;
        }
        WebSocketSession session = sessions.get(identifier);
        return session != null && session.isOpen();
    }

    public int onlineCount() {
        return (int) sessions.values().stream().filter(WebSocketSession::isOpen).count();
    }

    /**
     * 自动门磁查询（§4.3.2.12 getDoorState）：上线/物理开门/关门识别后触发，
     * 设备经 HTTP §4.2.16 getDoorInfo 回真实 doorState/lockState 落快照——
     * <b>不拿开门事件推断值冒充门磁自报</b>。
     * <p>可丢弃下行（同 PONG）：队列满/过期只丢本次查询，绝不断开会话、不阻塞
     * 调用方（识别结算 HTTP 线程也在调用方之列）；3s 节流防同一开门连报刷帧。
     * 手动「查询门磁」不走这里（DeviceCommandController 关键下行，运营要下发确认）。</p>
     *
     * @return true 已入队（发出≠设备已回执，回执看 getDoorInfo 日志）
     */
    public boolean sendDoorStateQuery(String identifier) {
        if (identifier == null || identifier.isBlank()) {
            return false;
        }
        WebSocketSession session = sessions.get(identifier);
        if (session == null || !session.isOpen()) {
            return false;
        }
        long now = clock.getAsLong();
        Long last = lastDoorQueryAt.get(identifier);
        if (last != null && now - last < DOOR_QUERY_THROTTLE_MS) {
            return false;
        }
        if (!authorize(session, identifier, false, false)) {
            return false;
        }
        boolean queued = enqueueDroppable(session, identifier, Map.of(
                "status", 200,
                "msgType", MSG_TYPE_GET_DOOR_STATE,
                "msgContent", ""));
        if (queued) {
            lastDoorQueryAt.put(identifier, now);
            log.info("jiangyi getDoorState auto-dispatched identifier={}", identifier);
        }
        return queued;
    }

    /**
     * 下发购物开门指令（msgContent=sessionId/orderNo）。
     *
     * @return true 已送达（发出≠设备已执行；执行回执走 HTTP lockStatus/doorStatus）
     */
    /**
     * 下发补货开门指令（msgContent=补货单号）。回执与购买开门同通道
     * （uploadLockState/uploadDoorState，orderNo=补货单号）。
     */
    public boolean sendOpenStockDoor(String identifier, String stockNo) {
        // 空 msgContent=强制开门，handler 层结构性拒绝（不只靠调用方守卫）；
        // null 还会让 Map.of 直接 NPE。
        if (identifier == null || identifier.isBlank()
                || stockNo == null || stockNo.isBlank()) {
            log.warn("jiangyi ws stock-door rejected: blank identifier/stockNo");
            return false;
        }
        WebSocketSession session = sessions.get(identifier);
        if (session == null || !session.isOpen()) {
            log.warn("jiangyi ws stock-door skipped: device offline identifier={} stockNo={}",
                    identifier, stockNo);
            return false;
        }
        return send(session, identifier, Map.of(
                "status", 200,
                "msgType", MSG_TYPE_SEND_OPEN_STOCK_DOOR,
                "msgContent", stockNo));
    }

    public boolean sendOpenDoor(String identifier, String sessionId) {
        // 空 msgContent=强制开门，handler 层结构性拒绝（同 sendOpenStockDoor）。
        if (identifier == null || identifier.isBlank()
                || sessionId == null || sessionId.isBlank()) {
            log.warn("jiangyi ws open-door rejected: blank identifier/sessionId");
            return false;
        }
        WebSocketSession session = sessions.get(identifier);
        if (session == null || !session.isOpen()) {
            log.warn("jiangyi ws open-door skipped: device offline identifier={} sessionId={}",
                    identifier, sessionId);
            return false;
        }
        return send(session, identifier, Map.of(
                "status", 200,
                "msgType", MSG_TYPE_OPEN_DOOR,
                "msgContent", sessionId));
    }

    /**
     * 下发模型更新指令（CB-023，V16 §4.3.2.9）：
     * {@code {msgType:"updateModel", msgContent:{quantity,modelUrl,textUrl,modelName}}}。
     * 发出 ≠ 设备已应用：回执主通道为 HTTP POST /deviceInfo/downloadModelNotify
     * （§4.2.5 PDF 原件核对，DeviceInfoController）；此处 WS 分支为宽容兜底。
     */
    public boolean sendModelUpdate(String identifier, String modelName, String modelUrl,
                                   String textUrl, int quantity) {
        if (identifier == null || identifier.isBlank()
                || modelName == null || modelName.isBlank()) {
            log.warn("jiangyi ws model-push rejected: blank identifier/modelName");
            return false;
        }
        WebSocketSession session = sessions.get(identifier);
        if (session == null || !session.isOpen()) {
            log.warn("jiangyi ws model-push skipped: device offline identifier={} modelName={}",
                    identifier, modelName);
            return false;
        }
        return send(session, identifier, Map.of(
                "status", 200,
                "msgType", MSG_TYPE_UPDATE_MODEL,
                "msgContent", Map.of(
                        "quantity", quantity,
                        "modelUrl", modelUrl == null ? "" : modelUrl,
                        "textUrl", textUrl == null ? "" : textUrl,
                        "modelName", modelName)));
    }

    /** 通用下发；强制开门（空 msgContent）在调用方已拒，此处不再开洞。 */
    public boolean send(String identifier, Map<String, Object> payload) {
        if (identifier == null || identifier.isBlank() || payload == null) {
            return false;
        }
        WebSocketSession session = sessions.get(identifier);
        if (session == null || !session.isOpen()) {
            return false;
        }
        return send(session, identifier, payload);
    }

    /**
     * 下行统一入口（P2 异步队列）：入队前复核授权（TTL 内走缓存，不查 trade；
     * drain 发送时不再复核，排队延迟以 sendTimeoutMs 为界，吊销生效界 = TTL + 排队截止）。
     * 关键消息（非心跳）有界等待真实发送结果，true=已发出，与既有调用方语义一致
     * （OpenDoor/DeviceCommand/ModelPush 均以 false→503 且撤 tracker 登记）；
     * 队列满/超时不静默丢弃，断开会话触发重连并返回 false。心跳 PONG 可丢，入队即返。
     */
    private boolean send(WebSocketSession session, String identifier, Map<String, Object> payload) {
        boolean critical = !"heartBeat".equalsIgnoreCase(String.valueOf(payload.get("msgType")));
        // WA-004：开门、模型、心跳 PONG 等所有下行均在发送前重新验签/exp/吊销（P2：TTL 内缓存放行）。
        if (!authorize(session, identifier, false, false)) {
            return false;
        }
        String json = serialize(session, identifier, payload);
        if (json == null) {
            return false;
        }
        if (!critical) {
            return enqueueDroppableJson(session, identifier, json);
        }
        SessionSendQueue sender = senderFor(session, identifier);
        CompletableFuture<Boolean> result = sender.offer(json, true);
        if (result == null) {
            if (sender.isClosed()) {
                return false;
            }
            queueFullCount.incrementAndGet();
            log.warn("jiangyi ws send queue full, closing session identifier={} session={} cumulative={}",
                    identifier, session.getId(), queueFullCount.get());
            failClosed(session, identifier, "send-queue-full");
            return false;
        }
        try {
            // 截止由队列 watchdog 在 sendTimeoutMs 处收口；此处多留 1s 仅作结果回收兜底。
            return result.get(sendTimeoutMs + 1_000L, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            log.warn("jiangyi ws send wait timeout (backstop) identifier={} session={}",
                    identifier, session.getId());
            failClosed(session, identifier, "send-timeout");
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    /** 心跳 PONG 入队（可丢）：已在心跳快速路径完成本地验签，此处不再复核、不等待。 */
    private boolean enqueueDroppable(WebSocketSession session, String identifier,
                                     Map<String, Object> payload) {
        String json = serialize(session, identifier, payload);
        return json != null && enqueueDroppableJson(session, identifier, json);
    }

    private boolean enqueueDroppableJson(WebSocketSession session, String identifier, String json) {
        if (senderFor(session, identifier).offer(json, false) == null) {
            pongDroppedCount.incrementAndGet();
            log.warn("jiangyi ws pong dropped (queue full/closed) identifier={} cumulative={}",
                    identifier, pongDroppedCount.get());
            return false;
        }
        return true;
    }

    private String serialize(WebSocketSession session, String identifier, Map<String, Object> payload) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (IOException e) {
            log.error("jiangyi ws send serialize failed identifier={}", identifier, e);
            failClosed(session, identifier, "send-failed");
            return null;
        }
    }

    private SessionSendQueue senderFor(WebSocketSession session, String identifier) {
        return senders.computeIfAbsent(session.getId(), key -> new SessionSendQueue(
                session, identifier, sendQueueCapacity, sendTimeoutMs, sendExecutor, sendWatchdog,
                new SessionSendQueue.Callbacks() {
                    @Override
                    public void onSendFailure() {
                        failClosed(session, identifier, "send-failed");
                    }

                    @Override
                    public void onCriticalTimeout() {
                        sendTimeoutCount.incrementAndGet();
                        log.warn("jiangyi ws send timeout, closing slow session identifier={} "
                                        + "session={} cumulative={}",
                                identifier, session.getId(), sendTimeoutCount.get());
                        failClosed(session, identifier, "send-timeout");
                    }

                    @Override
                    public void onDroppableExpired() {
                        pongDroppedCount.incrementAndGet();
                        log.warn("jiangyi ws pong expired in queue, dropped identifier={} cumulative={}",
                                identifier, pongDroppedCount.get());
                    }
                }));
    }

    private void closeSender(WebSocketSession session) {
        SessionSendQueue sender = senders.remove(session.getId());
        if (sender != null) {
            sender.close();
        }
    }

    /**
     * WA-004：连接级授权复核。token 只从 session attributes 读取，异常/缺失/失配一律拒绝。
     * tokenVersion/claim/authEnabled 沿用握手同一校验链（validateAgainstDevice）。
     *
     * <p>P2：{@code forceFull=false} 时先查 {@link WsAuthCache}——TTL 内同 token 指纹直接放行，
     * 不查 trade（DB 侧吊销最迟 TTL 后生效）；握手/建连/心跳异步复核传 {@code forceFull=true}
     * 全量校验并刷新缓存。trade 不可达时：缓存内放行；缓存过期后沿用 P1-13 不断连语义
     * （返回 false 跳过本次处理、不续期缓存）。</p>
     */
    private boolean authorize(WebSocketSession session, String identifier,
                              boolean allowReplace, boolean forceFull) {
        try {
            String token = attrToken(session);
            String deviceId = attrDeviceId(session);
            WebSocketSession current = sessions.get(identifier);
            if (token == null || token.isBlank() || deviceId == null
                    || (!allowReplace && current != null && !session.equals(current))) {
                throw new IllegalStateException("missing token or stale session");
            }
            if (!forceFull && authCache.isValid(token, deviceId, identifier)) {
                return true;
            }
            Claims claims = deviceTokenService.verify(token);
            if (!deviceId.equals(claims.getSubject())
                    || !identifier.equals(claims.get(DeviceTokenService.CLAIM_IDENTIFIER, String.class))) {
                throw new IllegalStateException("token identity mismatch");
            }
            TradeInternalClient.JiangyiDeviceView device = tradeInternalClient.device(deviceId)
                    .orElseThrow(() -> new IllegalStateException("device missing"));
            // 批次B：与 HTTP/握手共用同一校验链（claim↔DB / authEnabled / 版本严格相等）
            var rejectOutcome = deviceTokenService.validateAgainstDevice(claims, device);
            if (rejectOutcome.isPresent()) {
                throw new IllegalStateException("device auth rejected: " + rejectOutcome.get());
            }
            authCache.put(token, deviceId, identifier);
            return true;
        } catch (Exception e) {
            // 🔴 P1-13（2026-12-05）：**「依赖不可用」不是「认证失败」**。
            //
            // 原实现一刀切 failClosed：trade 超时/5xx 也会被当成「验签失败」关掉连接。
            // 而重连握手同样要查 trade ⇒ trade 抖动 → 全量断连 → 设备立即重连 → 重连又查 trade
            // ⇒ 「依赖故障 → 连接风暴 → 依赖更慢」的正反馈，在 trade 恢复前无法收敛。
            //
            // 现在分两路：依赖不可用 ⇒ **保持连接**、跳过本次处理、计数告警，让设备自然重试；
            // 真正的拒绝（验签/版本落后/非 BOUND/设备缺失）才 failClosed。
            if (isDependencyUnavailable(e)) {
                dependencyUnavailableCount.incrementAndGet();
                // 不记录异常消息/堆栈（与下方同因：避免夹带 token 本体）；只记类型。
                log.warn("jiangyi ws auth SKIPPED (trade unavailable, connection kept) "
                                + "identifier={} session={} reason={} cumulative={}",
                        identifier, session.getId(), e.getClass().getSimpleName(),
                        dependencyUnavailableCount.get());
                return false;
            }
            // 不记录异常消息/堆栈，避免第三方异常或未来日志改动夹带 token 本体。
            authCache.invalidate(attrToken(session), attrDeviceId(session), identifier);
            failClosed(session, identifier, e.getClass().getSimpleName());
            return false;
        }
    }

    /**
     * 判定异常是「依赖不可用」还是「被拒绝」。
     *
     * <p>`ResourceAccessException` = 连接被拒/读超时/连接超时（trade 进程不在、网络断、GC 卡住）——
     * 这类必须保持连接。`RestClientResponseException` 要按状态码分：**5xx 是对方挂了**，
     * 4xx（401/403/404）才是「你被拒绝」（key 错、设备不存在、未绑定）。
     */
    static boolean isDependencyUnavailable(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof org.springframework.web.client.ResourceAccessException) {
                return true;
            }
            if (t instanceof org.springframework.web.client.RestClientResponseException rc) {
                return rc.getStatusCode().is5xxServerError();
            }
        }
        return false;
    }

    /** P1-13：依赖不可用累计次数（供健康检查/运维观测；不引入新的 metric 依赖）。 */
    private final java.util.concurrent.atomic.AtomicLong dependencyUnavailableCount =
            new java.util.concurrent.atomic.AtomicLong();

    /** 撤销/依赖异常时立即摘除本连接登记并报离线；旧连接关闭不能误伤顶替它的新连接。 */
    private void failClosed(WebSocketSession session, String identifier, String reason) {
        boolean wasCurrent = sessions.remove(identifier, session);
        closeSender(session);
        if (wasCurrent) {
            lastOnlineReportAt.remove(identifier);
            lastDoorQueryAt.remove(identifier);
            lastSeenAt.remove(identifier);
            lastRevalidateAt.remove(identifier);
            reportOffline(session, identifier, attrDeviceId(session));
        }
        log.warn("jiangyi ws authorization/send rejected identifier={} session={} reason={} wasCurrent={}",
                identifier, session.getId(), reason, wasCurrent);
        try {
            session.close(CloseStatus.POLICY_VIOLATION);
        } catch (IOException e) {
            log.debug("jiangyi ws fail-closed close failed identifier={}", identifier, e);
        }
    }

    /** 设备自报内容进日志前截断+去换行（防日志注入/刷屏）。 */
    private static String truncateForLog(String value) {
        if (value == null) {
            return "";
        }
        String flat = value.replace('\n', ' ').replace('\r', ' ');
        return flat.length() <= 200 ? flat : flat.substring(0, 200) + "...";
    }

    private static String attrIdentifier(WebSocketSession session) {
        return Optional.ofNullable(session.getAttributes().get(DeviceHandshakeInterceptor.ATTR_IDENTIFIER))
                .map(Object::toString)
                .orElse(null);
    }

    private static String attrDeviceId(WebSocketSession session) {
        return Optional.ofNullable(session.getAttributes().get(DeviceHandshakeInterceptor.ATTR_DEVICE_ID))
                .map(Object::toString)
                .orElse(null);
    }

    private static String attrToken(WebSocketSession session) {
        Object token = session.getAttributes().get(DeviceHandshakeInterceptor.ATTR_TOKEN);
        return token instanceof String value ? value : null;
    }

    // —— P2 观测计数（供健康检查/单测；与 dependencyUnavailableCount 同款不引入 metric 依赖）——

    long authCacheHitCount() {
        return authCache.hitCount();
    }

    long authCacheMissCount() {
        return authCache.missCount();
    }

    long pongDroppedCount() {
        return pongDroppedCount.get();
    }

    long queueFullCount() {
        return queueFullCount.get();
    }

    long sendTimeoutCount() {
        return sendTimeoutCount.get();
    }

    Long lastSeenAt(String identifier) {
        return lastSeenAt.get(identifier);
    }

    /**
     * 建连/心跳 → trade ws-online（异步串行，见 presenceExecutor 注）；失败仅告警。
     * 执行时本会话已不是当前登记（已断开/被顶替）则跳过，防迟到 online 覆盖 offline。
     * 节流时间戳在入队时更新：上报失败时下一心跳窗口（60s）再报，trade 巡检 2 分钟兜底。
     */
    private void reportOnline(WebSocketSession session, String identifier, String deviceId) {
        if (deviceId == null) {
            return;
        }
        lastOnlineReportAt.put(identifier, clock.getAsLong());
        try {
            presenceExecutor.execute(() -> {
                if (!session.equals(sessions.get(identifier))) {
                    log.debug("jiangyi ws online report skipped (stale session) identifier={}",
                            identifier);
                    return;
                }
                try {
                    tradeInternalClient.wsOnline(deviceId);
                    log.info("jiangyi ws online reported deviceId={} identifier={}",
                            deviceId, identifier);
                } catch (Exception e) {
                    log.warn("jiangyi ws online report failed deviceId={} identifier={}: {}",
                            deviceId, identifier, e.getMessage());
                }
            });
        } catch (RuntimeException e) {
            log.debug("jiangyi ws online report rejected identifier={}", identifier);
        }
    }

    /** 心跳触发的节流版上报：窗口内不重复打 trade（心跳高频，内部接口要省）。 */
    private void reportOnlineThrottled(WebSocketSession session, String identifier,
                                       String deviceId) {
        if (deviceId == null) {
            return;
        }
        long now = clock.getAsLong();
        Long last = lastOnlineReportAt.get(identifier);
        if (last != null && now - last < ONLINE_REPORT_INTERVAL_MS) {
            return;
        }
        reportOnline(session, identifier, deviceId);
    }

    /**
     * 断开 → trade ws-offline（异步串行）；失败仅告警（trade 巡检 2 分钟兜底置离线）。
     * 执行时已有新会话登记则跳过，防迟到 offline 把重连成功的设备标离线。
     */
    private void reportOffline(WebSocketSession session, String identifier, String deviceId) {
        if (deviceId == null) {
            return;
        }
        try {
            presenceExecutor.execute(() -> {
                WebSocketSession current = sessions.get(identifier);
                if (current != null && !session.equals(current)) {
                    log.info("jiangyi ws offline report skipped (replaced) identifier={}",
                            identifier);
                    return;
                }
                try {
                    tradeInternalClient.wsOffline(deviceId);
                    log.info("jiangyi ws offline reported deviceId={} identifier={}",
                            deviceId, identifier);
                } catch (Exception e) {
                    log.warn("jiangyi ws offline report failed deviceId={} identifier={}: {}",
                            deviceId, identifier, e.getMessage());
                }
            });
        } catch (RuntimeException e) {
            log.debug("jiangyi ws offline report rejected identifier={}", identifier);
        }
    }
}
