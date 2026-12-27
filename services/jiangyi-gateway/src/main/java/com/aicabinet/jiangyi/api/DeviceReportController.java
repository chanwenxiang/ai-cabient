package com.aicabinet.jiangyi.api;

import com.aicabinet.common.dto.DoorEventRequest;
import com.aicabinet.common.dto.VisionRecognitionResultDto;
import com.aicabinet.common.enums.DoorState;
import com.aicabinet.jiangyi.auth.DeviceAuthInterceptor;
import com.aicabinet.jiangyi.client.TradeInternalClient;
import com.aicabinet.jiangyi.normalize.DoorStateNormalizer;
import com.aicabinet.jiangyi.normalize.RecognitionNormalizer;
import com.aicabinet.jiangyi.outbox.DeviceEventOutboxClient;
import com.aicabinet.jiangyi.tracker.CommandTracker;
import com.aicabinet.jiangyi.ws.DeviceWebSocketHandler;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 将邑设备面上报端点（CB-022，方案 §4.2/§4.3 时序 2–4）。
 *
 * <p>路径<b>照抄 V16 文档</b>（设备固件按「domain+文档路径」硬拼，不可自定义），
 * {@code /jiangyi/api} 前缀 = setDomain 的 domain 尾段（nginx {@code /jiangyi/} 保留前缀转发）。
 * 响应一律将邑协议 envelope {@code {status:200, msg:"success", data:"0"}}。</p>
 *
 * <p>枢纽约定：orderNo = 我方 sessionId（方案 §4，V16 §4.3.2.7「商户服务器生成、需唯一」）。
 * 模式一<b>没有可用的关门上报</b>——识别上报到达时统一先合成 door-event CLOSED（推进 SHOPPING→
 * RECOGNIZING）再转发 edge-results；door-event 对已关门会话被 TOO_EARLY 拒收属预期幂等。
 * 固件确实发一条 {@code uploadOrderCloseStatus} 关门回执，但它 {@code yes} 不可信、只审计，
 * 见 {@link #uploadOrderCloseStatus}。</p>
 */
@RestController
public class DeviceReportController {

    private static final Logger log = LoggerFactory.getLogger(DeviceReportController.class);

    /** 留档处置码（与 trade {@code JiangyiRecognitionReport} 常量、V396 列注释同源）。 */
    private static final String OUTCOME_FORWARDED = "FORWARDED";
    private static final String OUTCOME_MAPPING_MISS = "MAPPING_MISS";
    private static final String OUTCOME_MAPPING_UNVERIFIED = "MAPPING_UNVERIFIED";
    private static final String OUTCOME_EMPTY_FORMS = "EMPTY_FORMS";
    private static final String OUTCOME_BLANK_ORDERNO = "BLANK_ORDERNO";
    private static final String OUTCOME_FORWARD_FAILED = "FORWARD_FAILED";
    private static final long OPEN_REJECT_LOOKBACK_MS = 15_000L;

    private final TradeInternalClient tradeInternalClient;
    private final RecognitionNormalizer recognitionNormalizer;
    private final CommandTracker commandTracker;
    private final ObjectMapper objectMapper;
    private final DeviceEventOutboxClient outboxClient;
    /** 自动门磁刷新下行（可空：存量单测构造形态缺席时跳过，不改变回包语义）。 */
    private final DeviceWebSocketHandler deviceWebSocketHandler;
    /**
     * U-D8：识别原始报文入队/处置留档/失败入队均为出站 RPC，原同步跑在设备请求线程，
     * trade 抖动时拖慢识别回包（固件超时重报）。改有界池异步：任务先入队再处理主链，
     * 队列满 CallerRuns 回压到请求线程（不丢数据，宁慢不丢）。存量单测构造形态传
     * 直接执行器保持同步确定性。
     */
    private final java.util.concurrent.Executor asyncExecutor;

    @org.springframework.beans.factory.annotation.Autowired
    public DeviceReportController(TradeInternalClient tradeInternalClient,
                                  RecognitionNormalizer recognitionNormalizer,
                                  CommandTracker commandTracker,
                                  ObjectMapper objectMapper,
                                  DeviceEventOutboxClient outboxClient,
                                  DeviceWebSocketHandler deviceWebSocketHandler) {
        this(tradeInternalClient, recognitionNormalizer, commandTracker, objectMapper,
                outboxClient, deviceWebSocketHandler, defaultAsyncExecutor());
    }

    DeviceReportController(TradeInternalClient tradeInternalClient,
                           RecognitionNormalizer recognitionNormalizer,
                           CommandTracker commandTracker,
                           ObjectMapper objectMapper,
                           DeviceEventOutboxClient outboxClient,
                           DeviceWebSocketHandler deviceWebSocketHandler,
                           java.util.concurrent.Executor asyncExecutor) {
        this.tradeInternalClient = tradeInternalClient;
        this.recognitionNormalizer = recognitionNormalizer;
        this.commandTracker = commandTracker;
        this.objectMapper = objectMapper;
        this.outboxClient = outboxClient;
        this.deviceWebSocketHandler = deviceWebSocketHandler;
        this.asyncExecutor = asyncExecutor;
    }

    private static java.util.concurrent.Executor defaultAsyncExecutor() {
        return new java.util.concurrent.ThreadPoolExecutor(
                2, 2, 60L, java.util.concurrent.TimeUnit.SECONDS,
                new java.util.concurrent.ArrayBlockingQueue<>(512),
                r -> {
                    Thread t = new Thread(r, "jiangyi-recognition-async");
                    t.setDaemon(true);
                    return t;
                },
                new java.util.concurrent.ThreadPoolExecutor.CallerRunsPolicy());
    }

    /** U-D8 异步提交口：拒绝（队列满）时回压同步执行，绝不丢留档/入队任务。 */
    private void submitAsync(String what, Runnable task) {
        try {
            asyncExecutor.execute(task);
        } catch (java.util.concurrent.RejectedExecutionException e) {
            log.warn("jiangyi async queue full, running inline what={}", what);
            task.run();
        }
    }

    DeviceReportController(TradeInternalClient tradeInternalClient,
                           RecognitionNormalizer recognitionNormalizer,
                           CommandTracker commandTracker,
                           ObjectMapper objectMapper,
                           DeviceEventOutboxClient outboxClient) {
        this(tradeInternalClient, recognitionNormalizer, commandTracker, objectMapper,
                outboxClient, null, Runnable::run);
    }

    /** 存量单测构造形态：outbox 入队为 fire-and-forget，缺席时跳过（不改变回包语义）。 */
    DeviceReportController(TradeInternalClient tradeInternalClient,
                           RecognitionNormalizer recognitionNormalizer,
                           CommandTracker commandTracker,
                           ObjectMapper objectMapper) {
        this(tradeInternalClient, recognitionNormalizer, commandTracker, objectMapper, null);
    }

    // ---------- §4.2.7 开锁状态 ----------

    /**
     * V16 §4.2.7「可以根据该接口知道机器是否已经解锁」——lockStatus=success 即开门回执：
     * complete(OPEN) 撤销 watchdog 15s 开门超时登记（联调实测缺陷：漏补导致已开锁会话被
     * watchdog 误判「15秒无设备回执」腰斩成 FAILED）；fail → trade open-failed
     * （markOpenDoorFailed 幂等）。开门会话状态由 doorState（门磁）事件推进。
     */
    @PostMapping("/jiangyi/api/device/uploadLockState")
    public Map<String, Object> uploadLockState(HttpServletRequest request,
                                               @RequestBody LockStateRequest body) {
        return handleLockState(request, body.orderNo(), body.lockStatus());
    }

    /**
     * 真机实路径（V15/V16 均未记载，2026-10-19 log3 实证：POST /order/uploadOrderLockStatus，
     * body {@code {"orderNo":"","lockStatus":"success"}}）——与 §4.2.7 uploadLockState 同语义，
     * 文档路径与固件路径并存兼容。orderNo 允许为空（真机实发空串）。
     */
    @PostMapping("/jiangyi/api/order/uploadOrderLockStatus")
    public Map<String, Object> uploadOrderLockStatus(HttpServletRequest request,
                                                     @RequestBody LockStateRequest body) {
        return handleLockState(request, body.orderNo(), body.lockStatus());
    }

    private Map<String, Object> handleLockState(HttpServletRequest request, String orderNo, String lockStatus) {
        String deviceId = device(request);
        Boolean success = DoorStateNormalizer.normalize(lockStatus);
        if (success == null) {
            // 未知词汇/缺字段：只告警不动会话——fail-close 会误杀进行中的订单（第三轮审计 P0-3）
            log.warn("jiangyi lock status UNKNOWN deviceId={} orderNo={} raw={} — ignore (fail-open)",
                    deviceId, orderNo, lockStatus);
            return ok();
        }
        if (success) {
            if (isBlank(orderNo)) {
                // 真机实锤 {"orderNo":"","lockStatus":"success"}：空单号无会话可完成，只审计
                log.info("jiangyi lock OK (blank orderNo, audit only) deviceId={}", deviceId);
                return ok();
            }
            commandTracker.complete(CommandTracker.Kind.OPEN, orderNo, deviceId);
            log.info("jiangyi lock OK deviceId={} orderNo={}", deviceId, orderNo);
            return ok();
        }
        if (isBlank(orderNo)) {
            log.warn("jiangyi lock FAIL with blank orderNo deviceId={} — nothing to fail", deviceId);
            return ok();
        }
        log.warn("jiangyi lock FAIL deviceId={} orderNo={} — notify open-failed", deviceId, orderNo);
        // 通知成功即撤 OPEN 登记（owner 守卫）：此前不撤，watchdog 到期再发一次
        // open-failed（trade 幂等吸收但成因/时序噪音）；通知失败保留登记等 watchdog 重发。
        if (notifyOpenFailed(orderNo, deviceId, "将邑设备上报开锁失败", false)) {
            commandTracker.evict(CommandTracker.Kind.OPEN, orderNo, deviceId);
        }
        return ok();
    }

    // ---------- §4.2.8 门磁状态 ----------

    /**
     * §4.2.8「上报用户拉门状态」：doorStatus=success = 用户拉门打开（door-event OPEN，
     * 会话 OPENING→SHOPPING）；fail = 拉门失败 → post pull-failed，trade 可回收
     * “仅解锁 ACK 未物理拉门”的会话；已确认物理开门的会话忽略迟到失败。
     * 「关门」在模式一无独立上报——由识别上报到达时 gateway 统一合成 CLOSED（RECOGNIZING）。
     */
    @PostMapping("/jiangyi/api/device/uploadDoorState")
    public Map<String, Object> uploadDoorState(HttpServletRequest request,
                                               @RequestBody DoorStateRequest body) {
        return handleDoorState(request, body.orderNo(), body.doorStatus());
    }

    /**
     * 真机实路径（V15/V16 均未记载，log3 实证 30 次：POST /deviceInfo/uploadDeviceOpenStatus，
     * body {@code {"openDoorStatus":"yes"}}，多数无 orderNo）——设备物理开门回报。
     * 带 orderNo 时按门开事件推进会话；不带只审计（无法关联会话，靠 §4.2.10 识别上报推进）。
     */
    @PostMapping("/jiangyi/api/deviceInfo/uploadDeviceOpenStatus")
    public Map<String, Object> uploadDeviceOpenStatus(HttpServletRequest request,
                                                      @RequestBody(required = false) Map<String, Object> body) {
        String deviceId = device(request);
        String status = body == null ? null : String.valueOf(body.getOrDefault("openDoorStatus", "")).trim();
        String orderNo = body == null || body.get("orderNo") == null ? null : body.get("orderNo").toString();
        log.info("jiangyi device open-status deviceId={} openDoorStatus={} orderNo={}",
                deviceId, status, orderNo);
        Boolean open = DoorStateNormalizer.normalize(status);
        if (Boolean.TRUE.equals(open)) {
            requestDoorMagnetRefresh(request, "device-open-status");
            if (!isBlank(orderNo)) {
                forwardDoorOpen(deviceId, orderNo);
                // 与 handleDoorState 成功分支同口径登记关门 300s 兜底（第16轮）：
                // 此前本路径只推进 OPEN 不登记 CLOSE，只走本路径的会话无识别超时兜底。
                commandTracker.register(CommandTracker.Kind.CLOSE, orderNo, deviceId,
                        String.valueOf(request.getAttribute(DeviceAuthInterceptor.ATTR_IDENTIFIER)));
            }
        }
        return ok();
    }

    private Map<String, Object> handleDoorState(HttpServletRequest request, String orderNo, String doorStatus) {
        String deviceId = device(request);
        Boolean success = DoorStateNormalizer.normalize(doorStatus);
        if (success == null) {
            // 未知词汇/缺字段：只告警不动会话（第三轮审计 P0-3 fail-open 修订）
            log.warn("jiangyi door status UNKNOWN deviceId={} orderNo={} raw={} — ignore (fail-open)",
                    deviceId, orderNo, doorStatus);
            return ok();
        }
        if (!success) {
            if (isBlank(orderNo)) {
                log.warn("jiangyi door FAIL with blank orderNo deviceId={} — nothing to fail", deviceId);
                return ok();
            }
            // V16 §4.2.8「如果开门失败，不会上报订单结果」——明确失败才立即 open-failed（幂等）
            log.warn("jiangyi door FAIL deviceId={} orderNo={} — notify open-failed", deviceId, orderNo);
            if (notifyOpenFailed(orderNo, deviceId, "将邑设备上报拉门失败", true)) {
                commandTracker.evict(CommandTracker.Kind.OPEN, orderNo, deviceId);
            } else {
                commandTracker.markPullFailed(CommandTracker.Kind.OPEN, orderNo, deviceId);
            }
            return ok();
        }
        if (isBlank(orderNo)) {
            requestDoorMagnetRefresh(request, "upload-door-state");
            log.info("jiangyi door OPEN (blank orderNo, audit only) deviceId={}", deviceId);
            return ok();
        }
        requestDoorMagnetRefresh(request, "upload-door-state");
        forwardDoorOpen(deviceId, orderNo);
        // 登记关门 300s 兜底（识别转发后 complete；误登记由 watchdog→trade 幂等处置消化）
        commandTracker.register(CommandTracker.Kind.CLOSE, orderNo, deviceId,
                String.valueOf(request.getAttribute(DeviceAuthInterceptor.ATTR_IDENTIFIER)));
        return ok();
    }

    /**
     * 物理开/关门后自动刷门磁快照：下发 §4.3.2.12 getDoorState，设备经
     * §4.2.16 getDoorInfo 回真实值落库。此前快照只靠运营手动「查询门磁」，
     * 真实消费开门不更新 ⇒ 后台长期显示旧值（2026-12-25 实证停在 12-18）。
     * 不拿事件推断值写快照（关门回执 yes 不可信，见 uploadOrderCloseStatus）；
     * 下行可丢弃、失败只丢本次刷新，绝不影响开门/结算主链路。
     */
    private void requestDoorMagnetRefresh(HttpServletRequest request, String reason) {
        if (deviceWebSocketHandler == null) {
            return;
        }
        try {
            String identifier = identifier(request);
            if (identifier != null && deviceWebSocketHandler.sendDoorStateQuery(identifier)) {
                log.info("jiangyi door-magnet auto-refresh dispatched reason={} deviceId={}",
                        reason, device(request));
            }
        } catch (Exception e) {
            log.warn("jiangyi door-magnet auto-refresh failed reason={}: {}", reason, e.getMessage());
        }
    }

    private void forwardDoorOpen(String deviceId, String orderNo) {
        forwardDoorEvent(deviceId, orderNo, DoorState.OPEN);
    }

    /**
     * U-D1：门事件转发失败不再吞掉回 200 了事——4xx 为 trade 永久拒绝（已关门
     * TOO_EARLY/会话终局等幂等场景）只记日志；5xx/网络失败入本地持久队列退避重投
     * （{@link DeviceEventOutboxClient#enqueueDoorEvent}），设备回包仍 200 防重试风暴。
     */
    private void forwardDoorEvent(String deviceId, String orderNo, DoorState state) {
        long occurredAtMs = System.currentTimeMillis();
        try {
            tradeInternalClient.doorEvent(new DoorEventRequest(
                    orderNo, deviceId, state, occurredAtMs));
            log.info("jiangyi door-event {} forwarded deviceId={} sessionId={}",
                    state, deviceId, orderNo);
        } catch (Exception e) {
            if (isPermanentRejection(e)) {
                log.warn("jiangyi door-event {} permanently rejected deviceId={} sessionId={} reason={}",
                        state, deviceId, orderNo, e.getMessage());
                return;
            }
            log.error("jiangyi door-event {} forward failed, enqueue retry deviceId={} sessionId={}",
                    state, deviceId, orderNo, e);
            if (outboxClient != null) {
                outboxClient.enqueueDoorEvent(orderNo, deviceId, state, occurredAtMs);
            }
        }
    }

    private static boolean isPermanentRejection(Exception e) {
        return e instanceof org.springframework.web.client.HttpStatusCodeException http
                && http.getStatusCode().is4xxClientError();
    }

    /**
     * U-D2：recognize-timeout 转发统一出口。直发异常（非 4xx 永久拒绝）入本地持久
     * 队列重投，不再吞掉——否则争议单成因丢失、会话只靠 watchdog 兜底。
     *
     * @return trade 是否已受理（入队重投时 false，调用方日志口径不变）
     */
    private boolean recognizeTimeoutOrEnqueue(String sessionId, String deviceId,
                                              String cause, String vendorDetail) {
        try {
            return tradeInternalClient.recognizeTimeout(sessionId, deviceId, cause, vendorDetail);
        } catch (Exception e) {
            if (isPermanentRejection(e)) {
                log.warn("jiangyi recognize-timeout permanently rejected sessionId={} cause={} reason={}",
                        sessionId, cause, e.getMessage());
                return false;
            }
            log.error("jiangyi recognize-timeout forward failed, enqueue retry sessionId={} cause={}",
                    sessionId, cause, e);
            if (outboxClient != null) {
                outboxClient.enqueueRecognizeTimeout(sessionId, deviceId, cause, vendorDetail);
            }
            return false;
        }
    }

    /** open-failed 统一出口：orderNo 空守卫（真机实发 ""——拼 URL 会产出 /sessions//open-failed）。 */
    private boolean notifyOpenFailed(String orderNo, String deviceId, String reason, boolean pullFailed) {
        if (isBlank(orderNo)) {
            log.warn("jiangyi open-failed skipped (blank orderNo) deviceId={} reason={}", deviceId, reason);
            return false;
        }
        try {
            tradeInternalClient.postOpenFailed(orderNo, reason, deviceId, pullFailed);
            return true;
        } catch (Exception e) {
            log.error("jiangyi open-failed notify failed orderNo={}", orderNo, e);
            // P2 durable outbox：直发失败入队 trade 重投（trade 不可达时 Redis 暂存补入队），
            // 不再只靠 watchdog 超时重发（成因 pullFailed/reason 会丢）。回包与 tracker 语义不变。
            if (outboxClient != null) {
                outboxClient.enqueueOpenFailed(orderNo, reason, deviceId, pullFailed);
            }
            return false;
        }
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private static String joinNonBlank(String first, String second) {
        if (isBlank(first)) {
            return isBlank(second) ? first : second.trim();
        }
        return isBlank(second) ? first : first.trim() + "｜" + second.trim();
    }

    // ---------- 关门回执（固件实发，V15/V16 未列）----------

    /**
     * 真机 2026-10-22 三次打到 {@code /order/uploadOrderCloseStatus}，body
     * {@code {orderNo, doorCloseStatus=yes, lockStatus=success}}；固件同一工具类另有
     * {@code /pokerOrder/uploadOrderCloseStatus} 拼写，且 {@code M_NAME ∈ {XY, YP, NO_NET}} 时整段跳过
     * （{@code control/lock/tool/UpDoorState:395-440}）⇒ 四种前缀拼写一律显式注册，少一种就是 catch-all 404。
     * 活体字段与 563 smali 已不一致（那边是 {@code doorStatus}，本机发 {@code lockStatus}），
     * 故收原始 Map 不锁字段名，日志只记脱敏摘要（LogBodySummary）。
     *
     * <p><b>只审计、不推进会话</b>：该回执不能当「门锁卡到位」判据——16:19 那轮设备自报「开门时间过长」，
     * 4 分钟后仍回 {@code doorCloseStatus=yes}；固件 {@code UpDoorState.persistPhysicallyClosedReceipts}
     * 更是把 {@code doorCloseStatus} 写死 {@code "yes"}。模式一的 SHOPPING→RECOGNIZING 仍只由识别上报
     * 合成 CLOSED（见类注），<b>别顺手把这个端点接进状态机</b>。</p>
     */
    @PostMapping({"/jiangyi/api/order/uploadOrderCloseStatus",
            "/jiangyi/api/pokerOrder/uploadOrderCloseStatus",
            "/jiangyi/api/device/order/uploadOrderCloseStatus",
            "/jiangyi/api/device/pokerOrder/uploadOrderCloseStatus"})
    public Map<String, Object> uploadOrderCloseStatus(HttpServletRequest request,
                                                      @RequestBody(required = false) Map<String, Object> body) {
        log.info("jiangyi order-close receipt (audit only) deviceId={} body={}", device(request), LogBodySummary.summarize(body));
        // 回执值不可信不落快照，但可作触发器：查真实门磁回执刷新快照
        requestDoorMagnetRefresh(request, "order-close-receipt");
        return ok();
    }

    // ---------- §4.2.10 识别结果 ----------

    /**
     * 识别上报（含二次甄别结果复用本端点的场景）：
     * ① 先补 door-event CLOSED（模式一无关门上报，保证 SHOPPING→RECOGNIZING）；
     * ② forms → 映射归一化（任一未命中 fail-closed → recognize-timeout 转 DISPUTED）；
     * ③ 转发 edge-results 进既有结算链路（金额我方按映射 SKU 价合计，分）；
     * ④ <b>无论走哪个分支，原始报文一律留档一行</b>（CB-062，V396）——留档在 finally 里，
     * 归一化/转发抛异常也留痕；存档失败只记 warn，不影响结算主链路。
     *
     * <p>两种前缀都要收：识别上报在固件里分两条腿——{@code uploadBuyGoodsInfo2JYServer} 用
     * {@code COMMON_URL + 该字面}（{@code UploadInfo2Server:324}），{@code uploadBuyGoodsInfo2OtherServer}
     * 用 {@code URL +} <b>同一字面</b>（{@code :597}）。两个字段开机时被赋成同一个串，而我方 nginx 里
     * 没有「只可能来自 COMMON_URL」的请求可判明设备走哪条 ⇒ 裸拼写与 {@code /device} 拼写一并收
     * （机制同 {@code DeviceExtensionController#getFloorByDevice} 的注）。</p>
     */
    @PostMapping({"/jiangyi/api/orderProduct/addRecognitionGoodsToOrder",
            "/jiangyi/api/device/orderProduct/addRecognitionGoodsToOrder"})
    public Map<String, Object> addRecognitionGoods(HttpServletRequest request,
                                                   @RequestBody RecognitionRequest body) {
        String deviceId = device(request);
        String sessionId = body.orderNo();
        // V611 inbox：原始报文先持久化再归一化——归一化/映射解析抛异常、映射未命中、
        // trade 不可达时原文都已落 device_event_outbox（或 Redis 暂存补入队），
        // trade 定时投递落留档台账；finally 里的处置留档保留（带 outcome/items 对照）。
        // 入队 fire-and-forget 永不抛，不改变回包与结算时序。
        if (outboxClient != null) {
            // U-D8：原文先序列化（请求线程内定格），入队 RPC 异步——任务在归一化前
            // 已提交队列（入队先行），不拖慢识别回包；队列满回压同步不丢。
            String rawJson;
            try {
                rawJson = objectMapper.writeValueAsString(body);
            } catch (Exception e) {
                rawJson = null;
                log.warn("jiangyi recognition raw serialize failed deviceId={} orderNo={}",
                        deviceId, sessionId, e);
            }
            if (rawJson != null) {
                String raw = rawJson;
                submitAsync("recognition-raw", () -> outboxClient.enqueueRecognitionRaw(
                        isBlank(sessionId) ? null : sessionId, deviceId, raw));
            }
        }
        String outcome = OUTCOME_FORWARD_FAILED;
        List<VisionRecognitionResultDto.Item> items = List.of();
        try {
            // 真机报文存在 orderNo 为空的形态（log3 实证）——空单号识别无法关联会话，只审计
            if (isBlank(sessionId)) {
                outcome = OUTCOME_BLANK_ORDERNO;
                log.warn("jiangyi recognition with blank orderNo deviceId={} forms={} — audit only",
                        deviceId, body.forms() == null ? 0 : body.forms().size());
                return ok();
            }
            forwardDoorClosed(deviceId, sessionId);
            requestDoorMagnetRefresh(request, "recognition-closed");

            // 复核闸口（V400）：classId 是 classes.txt 的行下标，重训会整体平移（台账 H-27）。
            // 未按柜机当前 classes 版本人工复核时，任何映射解析都可能「编号对、商品错」——
            // 整单不结算，统一转人工。此检查先于归一化，覆盖 thirdPid 绕过 classId 映射的通路。
            TradeInternalClient.MappingStatusView mappingStatus =
                    tradeInternalClient.mappingStatus(deviceId).orElse(null);
            if (mappingStatus == null || !mappingStatus.verified()) {
                outcome = OUTCOME_MAPPING_UNVERIFIED;
                String detail = mappingStatus == null
                        ? "trade 未返回复核态"
                        : "classesVersion=" + mappingStatus.classesVersion()
                                + " verifiedVersion=" + mappingStatus.verifiedVersion();
                boolean handled = recognizeTimeoutOrEnqueue(sessionId, deviceId,
                        TradeInternalClient.CAUSE_MAPPING_UNVERIFIED, detail);
                log.warn("jiangyi recognition {} deviceId={} sessionId={} detail={} handled={}",
                        outcome, deviceId, sessionId, detail, handled);
                return ok();
            }

            items = recognitionNormalizer.normalize(deviceId, body.forms());
            boolean explicitEmpty = body.forms() != null && body.forms().isEmpty();
            if (items.isEmpty() && !explicitEmpty) {
                // 映射未命中或 forms 缺失仍 fail-closed；只有设备明确回传空数组才代表 0 件。
                boolean isMiss = body.forms() != null;
                outcome = isMiss ? OUTCOME_MAPPING_MISS : OUTCOME_EMPTY_FORMS;
                boolean handled = recognizeTimeoutOrEnqueue(sessionId, deviceId,
                        isMiss ? TradeInternalClient.CAUSE_CLASS_MAPPING_MISS
                               : TradeInternalClient.CAUSE_EMPTY_FORMS,
                        isMiss ? describeForms(body.forms()) : null);
                log.warn("jiangyi recognition {} deviceId={} sessionId={} handled={}",
                        outcome, deviceId, sessionId, handled);
                return ok();
            }
            if (explicitEmpty) {
                outcome = OUTCOME_EMPTY_FORMS;
            }
            VisionRecognitionResultDto result = new VisionRecognitionResultDto(
                    sessionId,
                    deviceId,
                    null,
                    null,
                    items,
                    // 批次B置信度策略：将邑无置信信号，上报即终局（见 RecognitionNormalizer
                    // VENDOR_FINAL_CONFIDENCE 的策略说明与补偿控制清单），非实测满分。
                    RecognitionNormalizer.VENDOR_FINAL_CONFIDENCE,
                    false,
                    RecognitionNormalizer.modelVersion(tradeInternalClient.device(deviceId)
                            .map(TradeInternalClient.JiangyiDeviceView::modelName).orElse(null)),
                    null,
                    "JIANGYI",
                    Instant.now(),
                    explicitEmpty);
            boolean forwarded = false;
            try {
                var response = tradeInternalClient.edgeResults(result);
                // MA-288：只有 accepted（PROCESSED）或幂等已处理（ALREADY_HANDLED）才算送达并注销
                // CLOSE watchdog；TOO_EARLY/CANCELLED 注销会让真没送达的会话失去 300s 兜底。
                forwarded = response != null && (response.accepted()
                        || response.outcome() == com.aicabinet.common.enums.VisionIngestOutcome.ALREADY_HANDLED);
                log.info("jiangyi recognition forwarded deviceId={} sessionId={} items={} outcome={}",
                        deviceId, sessionId, items.size(), response == null ? "n/a" : response.outcome());
            } catch (Exception e) {
                log.error("jiangyi edge-results forward failed deviceId={} sessionId={}",
                        deviceId, sessionId, e);
            }
            if (forwarded) {
                if (!explicitEmpty) {
                    outcome = OUTCOME_FORWARDED;
                }
                // 受理结论已回：关门兜底使命完成
                commandTracker.complete(CommandTracker.Kind.CLOSE, sessionId, deviceId);
                // R21-7（P2）：走过大模型的单在 uploadOrderError 里登记了 DOING 兜底，正常返回这里
                // 只 complete(CLOSE) 会漏 complete(DOING)——每笔正常结算单 10 分钟后都会白发一次
                // recognizeTimeout。DOING 与 CLOSE 是不同阶段看门狗，必须成对注销（无 DOING 登记时
                // complete 因 hash 无主会被拒，属幂等 no-op）。
                commandTracker.complete(CommandTracker.Kind.DOING, sessionId, deviceId);
            } else {
                // AU-063（批次 11）：转发失败不撤销关门兜底——旧实现 finally 无条件 complete，
                // trade 不可达时识别数据丢失且 300s watchdog 不再触发（仅靠 trade 侧扫描）。
                // 保留兜底：watchdog 到期 open-failed → recognize-timeout → DISPUTED（fail-safe），
                // trade 恢复后自动收口；设备侧已回 200 不重报属既有取舍（防重试风暴，注释留痕）。
                log.warn("jiangyi edge-results forward incomplete, CLOSE watchdog retained deviceId={} sessionId={}",
                        deviceId, sessionId);
                // P2 durable outbox：未受理的识别结果入队 trade 重投（TOO_EARLY/异常均覆盖；
                // trade 不可达时 Redis 暂存补入队），赶在 300s watchdog 转 DISPUTED 前送达。
                // 设备回包不变（仍 200），CLOSE watchdog 保留作最后兜底。
                if (outboxClient != null) {
                    submitAsync("recognition-outbox", () -> outboxClient.enqueueRecognition(result));
                }
            }
            return ok();
        } finally {
            // U-D8：留档 RPC 异步（定格 items/outcome 快照），不拖慢设备回包；
            // 队列满回压同步执行，留档不丢。
            List<VisionRecognitionResultDto.Item> itemsSnapshot = items;
            String outcomeSnapshot = outcome;
            submitAsync("recognition-archive",
                    () -> archiveRecognition(deviceId, body, itemsSnapshot, outcomeSnapshot));
        }
    }

    /**
     * 原始报文留档（CB-062）：fire-and-forget——序列化或 trade 不可达都只记 warn，
     * 绝不能把可结算单拖成 DISPUTED（存档是证据，不在结算关键路径上）。
     */
    private void archiveRecognition(String deviceId, RecognitionRequest body,
                                    List<VisionRecognitionResultDto.Item> items, String outcome) {
        try {
            tradeInternalClient.postRecognitionReport(new TradeInternalClient.RecognitionReportRequest(
                    deviceId, isBlank(body.orderNo()) ? null : body.orderNo(),
                    body.transactionId(), body.payType(),
                    objectMapper.writeValueAsString(body.forms()),
                    items == null || items.isEmpty() ? null : objectMapper.writeValueAsString(items),
                    body.forms() == null ? 0 : body.forms().size(),
                    items == null ? 0 : items.size(),
                    RecognitionNormalizer.vendorAmountCents(body.forms()),
                    outcome, Instant.now()));
        } catch (Exception e) {
            log.warn("jiangyi recognition report archive failed deviceId={} orderNo={} outcome={}",
                    deviceId, body.orderNo(), outcome, e);
        }
    }

    /** 上报行的紧凑描述——只用于争议单/异常单排查，不参与结算；长度截断统一在 trade 侧做。 */
    private static String describeForms(List<RecognitionNormalizer.Form> forms) {
        return forms.stream()
                .filter(java.util.Objects::nonNull)   // 固件不可信：forms 里的 null 行不得把上报打成 500
                .map(f -> "classId=" + f.classId() + " qty=" + f.quantity() + " thirdPid=" + f.thirdPid()
                        + (f.productName() == null || f.productName().isBlank() ? "" : " 名=" + f.productName()))
                .collect(java.util.stream.Collectors.joining("; "));
    }

    // ---------- §4.2.11/4.2.12 异常/大模型 ----------

    /**
     * bigModel=doing（大小写不敏感，§4.2.11 bigModel / §4.2.12 BigModel）→ 保持
     * RECOGNIZING 等二次甄别重报；不传值/其他 = 异常订单 → recognize-timeout 转 DISPUTED。
     *
     * <p>{@code errorDetailMessage} 是设备自带的成因原文（固件 ErrorOrderEntity 字段，
     * {@code UploadInfo2Server.uploadErrorJY} 的第二参）。errorMsg 只有「人工复核」这类四字文案，
     * 不采就永远判不出是轨迹漏网还是商品未登记，故一并拼进争议单的设备原文。
     *
     * <p><b>四种拼写都收（2026-10-22）</b>，由两个正交的岔路叠出来：
     * ① 对接版本定尾串——{@code uploadErrorJY} 在 {@code M_NAME=NORMAL} 发
     * {@code /order/uploadErrorOrder}、其余头发 {@code /pokerOrder/uploadOrderError}
     * （{@code UploadInfo2Server:1197-1214}，body 同为 {@code ErrorOrderEntity}），厂商把本柜翻到
     * NORMAL 就换串；② base 定前缀——真机那 20 次走的是<b>字面自带 {@code /device}</b> 再拼
     * {@code URL}（{@code CameraPreviewNew:7184} 等四处），而 {@code UploadInfo2Server:1214} 是
     * {@code COMMON_URL +} 裸尾串，两字段同为我方 base 却无从判明落点 ⇒ 四种组合全收，
     * 少一种即静默 404、争议单失去成因。</p>
     */
    @PostMapping({"/jiangyi/api/device/pokerOrder/uploadOrderError",
            "/jiangyi/api/pokerOrder/uploadOrderError",
            "/jiangyi/api/device/order/uploadErrorOrder",
            "/jiangyi/api/order/uploadErrorOrder"})
    public Map<String, Object> uploadOrderError(HttpServletRequest request,
                                                @RequestBody OrderErrorRequest body) {
        String deviceId = device(request);
        String bigModel = body.bigModel() != null ? body.bigModel() : body.BigModel();
        if (DoorStateNormalizer.isDoing(bigModel)) {
            log.info("jiangyi order entering big-model review deviceId={} orderNo={}",
                    deviceId, body.orderNo());
            String orderNo = body.orderNo();
            // R21-7（P2）：orderNo 空时无单可盯，不能登记 DOING（register 会因 unsafe key 跳过，
            // 且会留下悬空 DOING）；异常分支（下方 isBlank 检查）与这里必须同源对齐。
            if (isBlank(orderNo)) {
                log.warn("jiangyi order big-model review with blank orderNo deviceId={} — nothing to track",
                        deviceId);
                return ok();
            }
            // R21-7：进入 10min 大模型复核前，必须先注销开门时登记的 5min CLOSE 兜底——否则
            // 大模型复核超过 5 分钟就被 sweepClose 提前判超时打成 DISPUTED，10 分钟窗口形同虚设。
            // owner 守卫（第16轮）：他机报本机 orderNo doing 不得腰斩本机 CLOSE 兜底。
            commandTracker.evict(CommandTracker.Kind.CLOSE, orderNo, deviceId);
            // 登记 10min 兜底：二次甄别若不来，超时转 DISPUTED
            commandTracker.register(CommandTracker.Kind.DOING, orderNo, deviceId,
                    String.valueOf(request.getAttribute(DeviceAuthInterceptor.ATTR_IDENTIFIER)));
            return ok();
        }
        String vendorText = joinNonBlank(body.errorMsg(), body.errorDetailMessage());
        log.warn("jiangyi order error deviceId={} orderNo={} errorMsg={} detail={} — fail-closed",
                deviceId, body.orderNo(), body.errorMsg(), body.errorDetailMessage());
        if (isBlank(body.orderNo())) {
            log.warn("jiangyi order error with blank orderNo deviceId={} — nothing to notify", deviceId);
            return ok();
        }
        // U-D2：转发失败入本地持久队列重投，不再吞掉回 200（成因/争议单不丢）
        recognizeTimeoutOrEnqueue(body.orderNo(), deviceId,
                TradeInternalClient.CAUSE_DEVICE_ERROR_ORDER, vendorText);
        return ok();
    }

    // ---------- 真机实路径 stub（V15/V16 均未记载，log3 实证高频调用） ----------

    /**
     * 运营模式同步（log3 实证 110 次：POST /operationMode/sync，开机及运行期周期调用）。
     * 契约未文档化——宽容收下记日志回 ok（设备按成功处理）；模式语义待厂商答复（汇报文件问题 7）。
     */
    @PostMapping("/jiangyi/api/operationMode/sync")
    public Map<String, Object> operationModeSync(HttpServletRequest request,
                                                 @RequestBody(required = false) Map<String, Object> body) {
        log.info("jiangyi operationMode sync deviceId={} body={}", device(request), LogBodySummary.summarize(body));
        return ok();
    }

    /**
     * 视频自动上传模式查询（log3 实证 34 次：POST /deviceInfo/isAutoUploadVideo）。
     * 与 §4.2.13 getArtificialCheckByIdentifier 同族：默认 data=false（只上传异常视频，
     * 全量上传属商户配置暂不开放）。
     *
     * <p><b>已知与云侧不一致，是拍板保留的、不要"顺手对齐"</b>：将邑云侧对同一台
     * CQYB10720 恒回 {@code data:true}（log3 行 300/312/4545/10674/16986…实测×15 无一次 false），
     * 即厂商环境是<b>每单全量上传视频</b>。我方回 false 的代价是「真机复现厂商行为」时少一路
     * 视频证据；对齐的代价是每单一段视频经 {@code /aliYunOss/getTempToken} 的 STS 凭证直传
     * 我方桶 ⇒ 物联卡上行流量 + OSS 存储成本随单量线性增长。2026-10-19 用户拍板：<b>保持 false</b>，
     * 需要逐单视频时按设备/租户粒度做成配置项再放开，不开全局开关。</p>
     */
    @PostMapping("/jiangyi/api/deviceInfo/isAutoUploadVideo")
    public Map<String, Object> isAutoUploadVideo(HttpServletRequest request) {
        log.info("jiangyi isAutoUploadVideo deviceId={} → false（默认只传异常视频）", device(request));
        return Map.of("status", 200, "msg", "success", "data", false);
    }

    // ---------- §4.2.9 双门占用（可选）/ 故障单 ----------

    @PostMapping("/jiangyi/api/order/openDoubleDoorError")
    public Map<String, Object> openDoubleDoorError(HttpServletRequest request,
                                                   @RequestBody DoubleDoorRequest body) {
        String deviceId = device(request);
        String sessionId = body.orderNo();
        // U-D9：空 orderNo 不再回退「最近任意 OPEN 会话」——同柜并发/迟到上报会把
        // 无关会话误置失败。无严格匹配即只审计不发，靠 watchdog 兜底真会话。
        if (isBlank(sessionId)) {
            log.warn("jiangyi double-door busy with blank orderNo deviceId={} doorPosition={} — audit only",
                    deviceId, body.doorPosition());
            return ok();
        }
        log.warn("jiangyi double-door busy deviceId={} orderNo={} sessionId={} doorPosition={}",
                deviceId, body.orderNo(), sessionId, body.doorPosition());
        // MA-498：先按设备反查最近 OPEN 会话（短时窗口）确认维护态关联，再通知拉门失败；
        // U-D9 已在上方对空 orderNo 早退，不回退任意最近会话，避免同柜并发/迟到上报串单。
        CommandTracker.RecentOpen recentOpen =
                commandTracker.recentOpen(deviceId, OPEN_REJECT_LOOKBACK_MS).orElse(null);
        if (recentOpen != null && !sessionId.equals(recentOpen.sessionId())) {
            log.warn("jiangyi double-door busy orderNo differs from recent OPEN deviceId={} orderNo={} recent={}",
                    deviceId, sessionId, recentOpen.sessionId());
        }
        if (!isBlank(sessionId)
                && notifyOpenFailed(sessionId, deviceId,
                "将邑设备上报正在使用中/维护态，拒绝开门", true)) {
            commandTracker.evict(CommandTracker.Kind.OPEN, sessionId, deviceId);
        } else if (!isBlank(sessionId)) {
            commandTracker.markPullFailed(CommandTracker.Kind.OPEN, sessionId, deviceId);
        }
        return ok();
    }

    /**
     * 故障单（§5.2.x）：CB-077 起转发 trade 入库（device_fault_order）供后台/商户端
     * 设备详情「故障记录」展示；转发失败仅记 warn（fire-and-forget，不阻断设备面）。
     * 会话生命周期仍由 watchdog 兜底，本端点不驱动任何状态机。
     */
    @PostMapping("/jiangyi/api/order/uploadFaultOrder")
    public Map<String, Object> uploadFaultOrder(HttpServletRequest request,
                                                @RequestBody FaultOrderRequest body) {
        log.warn("jiangyi fault order deviceId={} body={}", device(request), LogBodySummary.summarize(body));
        try {
            tradeInternalClient.deviceFaultOrder(device(request), identifier(request),
                    body.orderNo(), body.errorCode(), body.errorMsg());
        } catch (Exception e) {
            log.warn("jiangyi fault order forward failed deviceId={} orderNo={}: {}",
                    device(request), body.orderNo(), e.getMessage());
        }
        return ok();
    }

    // ---------- §4.2.15 上报设备信息 ----------

    /**
     * 设备信息上报（V16 §4.2.15 devicelnfo/getDeviceSimlnfo，可选接口）：
     * 机器启动默认上报一次；可下发 getDeviceInfo（§4.3.2.13）实时拉取。
     * 当前只取 signalStrength 0-4（M 必报；simNum/temperature/location 文档标注"暂无法获取"），
     * 转发 trade device_info.signal_strength（V363，图2 对照信号强度展示）。
     */
    @PostMapping("/jiangyi/api/deviceInfo/getDeviceSimInfo")
    public Map<String, Object> getDeviceSimInfo(HttpServletRequest request,
                                                @RequestBody(required = false) Map<String, Object> body) {
        String deviceId = device(request);
        // 宽容收 Map（同 uploadDeviceOpenStatus）：文档 signalStrength 为 String 0-4，
        // 但固件口径不可信（铁律）——若厂商固件升级后实发数值型/多余字段，强类型 record
        // 会整包 400 且无日志可查；Map 收下后只取 signalStrength，其余字段忽略。
        Object raw = body == null ? null : body.get("signalStrength");
        Integer signal = parseSignalStrength(raw == null ? null : String.valueOf(raw));
        if (signal == null) {
            // WARN 而非 debug：当前固件未实现本接口（2026-11-10 真机实测全史 0 次），
            // 将来一旦有回执却解析不出，必须能在日志里看到原始值判口径，不能静默丢。
            log.warn("jiangyi sim-info without usable signal deviceId={} signalStrength={} body={}",
                    deviceId, raw, LogBodySummary.summarize(body));
            return ok();
        }
        try {
            tradeInternalClient.deviceSignal(deviceId, signal);
            log.info("jiangyi signal reported deviceId={} signal={}", deviceId, signal);
        } catch (Exception e) {
            log.warn("jiangyi signal forward failed deviceId={} signal={}: {}",
                    deviceId, signal, e.getMessage());
        }
        return ok();
    }

    /** 文档 signalStrength 为 String 型 0-4；宽容解析（固件口径不可信，铁律）：数值型/字符串都收，越界丢弃。 */
    private static Integer parseSignalStrength(Object raw) {
        if (raw == null) {
            return null;
        }
        try {
            int v = raw instanceof Number n ? n.intValue()
                    : Integer.parseInt(String.valueOf(raw).trim());
            return v >= 0 && v <= 4 ? v : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    // ---------- §4.2.16-4.2.18 可选上报（2026-10-19 补齐：真机固件可能调用，缺端点会 404） ----------

    /**
     * 门磁实时状态上报（V16 §4.2.16 deviceInfo/getDoorInfo，可选）：
     * 运行过程下发命令后设备回报实时门/锁状态。落 trade device_info（V402）供后台「查询门磁」展示；
     * 门锁状态主链路仍走 §4.2.7 uploadLockState / §4.2.8 uploadDoorState（带 orderNo），
     * 本回执是设备自报口径，不作结算/开门判据。
     */
    @PostMapping("/jiangyi/api/deviceInfo/getDoorInfo")
    public Map<String, Object> getDoorInfo(HttpServletRequest request,
                                           @RequestBody DoorInfoRequest body) {
        String deviceId = device(request);
        log.info("jiangyi door-magnet report deviceId={} doorState={} lockState={}",
                deviceId, body.doorState(), body.lockState());
        try {
            tradeInternalClient.deviceDoorState(deviceId, body.doorState(), body.lockState());
        } catch (Exception e) {
            log.warn("jiangyi door-magnet forward failed deviceId={}: {}", deviceId, e.getMessage());
        }
        return ok();
    }

    /** Wi-Fi 连接状态上报（V16 §4.2.17 deviceInfo/changeWifi，可选）：服务器下发连网指令后回报。 */
    @PostMapping("/jiangyi/api/deviceInfo/changeWifi")
    public Map<String, Object> changeWifi(HttpServletRequest request,
                                          @RequestBody NetworkStateRequest body) {
        log.info("jiangyi wifi-state report deviceId={} network={}", device(request), body.network());
        return ok();
    }

    /** 机器端在线状态上报（V16 §4.2.18 deviceInfo/queryNetwork，可选）：下发查询后回报。 */
    @PostMapping("/jiangyi/api/deviceInfo/queryNetwork")
    public Map<String, Object> queryNetwork(HttpServletRequest request,
                                            @RequestBody NetworkStateRequest body) {
        log.info("jiangyi network-state report deviceId={} network={}", device(request), body.network());
        return ok();
    }

    /**
     * 厂商私有路径（V1.13/V16 无记载；smali 实锤 {@code OrderVedioInfo2Server} 打
     * {@code COMMON_URL + "/order/setOrderNoVideo"}，台账 D-4）：设备视频对账发现
     * 「某笔订单没有本地视频」时上报 {@code {tenantType, serialNum, videoQuantity,
     * transactionId}}，transactionId=我方 sessionId。
     *
     * <p><b>为什么从刻意 404 改为回 200（2026-10-30）</b>：固件拿不到 success 就
     * <b>无退避重试</b>（10-29 实测每 3 分钟一条；10-30 恶化为开机起 640ms 连环重试，
     * 且与消费开门「摄像头打开失败」故障同秒交织——对账重试风暴疑似挤占设备媒体/相机
     * 子系统）。本路径是纯视频记账，无资金语义，回 200 只是让固件把该条对账标记完成；
     * {@code order/**} 其余路径的资金前缀保护（catch-all 404）不变。留 INFO 台账，
     * 不建表、不改 jiangyi_order_video（videoQuantity>0 但无视频属设备侧自述，与我方
     * 视频台账口径无关）。</p>
     */
    @PostMapping("/jiangyi/api/order/setOrderNoVideo")
    public Map<String, Object> setOrderNoVideo(HttpServletRequest request,
                                               @RequestBody(required = false) OrderNoVideoRequest body) {
        log.info("jiangyi order no-video report deviceId={} transactionId={} serialNum={} videoQuantity={}",
                device(request),
                body == null ? null : body.transactionId(),
                body == null ? null : body.serialNum(),
                body == null ? null : body.videoQuantity());
        return ok();
    }

    // ---------- 内部 ----------

    /** 合成关门事件转发（模式一：识别/关门上报前统一推进 SHOPPING→RECOGNIZING）。
     * U-D1：失败入队重投见 {@link #forwardDoorEvent}；识别转发继续，由 edge-results 侧校验。 */
    private void forwardDoorClosed(String deviceId, String sessionId) {
        forwardDoorEvent(deviceId, sessionId, DoorState.CLOSED);
    }

    private static String device(HttpServletRequest request) {
        Object attr = request.getAttribute(DeviceAuthInterceptor.ATTR_DEVICE_ID);
        return attr == null ? "unknown" : attr.toString();
    }

    /** 鉴权拦截器解出的厂商标识（CQYB10720 等）；缺失回 null，不落 "null" 字符串。 */
    private static String identifier(HttpServletRequest request) {
        Object attr = request.getAttribute(DeviceAuthInterceptor.ATTR_IDENTIFIER);
        return attr == null ? null : attr.toString();
    }

    private static Map<String, Object> ok() {
        return Map.of("status", 200, "msg", "success", "data", "0");
    }

    // ---------- 请求体（V16 文档字段照抄） ----------

    record LockStateRequest(String orderNo, String lockStatus) {}
    record DoorStateRequest(String orderNo, String doorStatus) {}
    /**
     * 固件 {@code OrderEntity}（{@code rknn/tool/UploadInfo2Server} 构造）：
     * forms + orderNo + transactionId + payType。后两者 §4.2.10 文档未列但固件实发，
     * 缺席时为 null，只入留档台账、不参与结算。
     */
    record RecognitionRequest(String orderNo, String transactionId, String payType,
                              List<RecognitionNormalizer.Form> forms) {}
    /** §4.2.11 bigModel / §4.2.12 BigModel——大小写两存，运行时归一（铁律：固件不可信）。 */
    record OrderErrorRequest(String orderNo, String errorMsg, String errorDetailMessage,
                             String bigModel, String BigModel) {}
    record DoubleDoorRequest(String orderNo, String doorPosition) {}
    record FaultOrderRequest(String orderNo, String errorCode, String errorMsg) {}
    // §4.2.15 无强类型 DTO：getDeviceSimInfo 以 Map 宽容收（signalStrength 文档为
    // String 0-4，simNum/temperature/location/isMove 文档标注暂无法获取）。
    // 🔴 无电源/电池字段（2026-12-24 核对 V16 文档）：市电断供/低电量厂商不报，
    // 电源感知只能靠运营手动停售，见 docs/ops/power-outage-runbook.md；
    // 厂商补字段后在 getDeviceSimInfo 里取可选字段并转发 trade（DevicePowerService 已备接入点）。
    /** §4.2.16 门磁：doorState/lockState ∈ open|close（文档 String 型）。 */
    record DoorInfoRequest(String doorState, String lockState) {}
    /** §4.2.17/18 网络状态：network ∈ online|offline。 */
    record NetworkStateRequest(String network) {}

    /**
     * 厂商私有视频对账上报（台账 D-4，2026-10-30 补收）：真机实发
     * {@code {tenantType:"common", serialNum:1, videoQuantity:1, transactionId:"…"}}。
     * serialNum/videoQuantity 固件为 int，Integer 容忍缺席。
     */
    record OrderNoVideoRequest(String tenantType, Integer serialNum, Integer videoQuantity,
                               String transactionId) {}
}
