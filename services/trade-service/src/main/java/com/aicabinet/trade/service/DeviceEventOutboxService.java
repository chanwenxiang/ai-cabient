package com.aicabinet.trade.service;

import com.aicabinet.common.dto.DoorEventRequest;
import com.aicabinet.common.dto.VisionRecognitionResultDto;
import com.aicabinet.common.dto.VisionResultIngestResponseDto;
import com.aicabinet.common.enums.DoorState;
import com.aicabinet.common.enums.VisionIngestOutcome;
import com.aicabinet.trade.domain.DeviceEventOutbox;
import com.aicabinet.trade.domain.JiangyiRecognitionReport;
import com.aicabinet.trade.mapper.DeviceEventOutboxMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 设备事件 durable outbox（V596，P2 识别/开门通知）。
 *
 * <p><b>背景</b>：jiangyi-gateway 转发识别结果（edge-results）/ 开门失败（open-failed）到 trade
 * 失败时只记日志并对设备回 200（设备不重报，防重试风暴的既有取舍不变）；识别数据此前靠
 * 300s CLOSE watchdog 转 DISPUTED 兜底——数据本身丢失、必走人工。本类承接转发失败事件：
 * gateway 入队（trade 不可达时先暂存 Redis、恢复后补入队），本类定时投递、指数退避，
 * 超限转 DEAD + 运营异常卡/告警。</p>
 *
 * <p><b>结算语义不变</b>：投递一律走既有入口——识别先补 door-event CLOSED（模式一无关门上报，
 * 与 gateway 直发时序一致）再 {@link VisionResultIngestService#ingest}；开门失败走
 * {@link SessionOpenService} 的 CAS 幂等处置。下游结论 PROCESSED / ALREADY_HANDLED / CANCELLED
 * 均为终局（标记 SENT）；TOO_EARLY 为可重试；4xx 明确拒绝与 payload 不可解析为不可重试
 * （直接 DEAD 告警，不空转）。</p>
 *
 * <p><b>幂等</b>：biz_key 只由不可变业务元素构成（gateway 侧生成：
 * {@code RECOGNITION:{sessionId}:{items哈希}} / {@code OPEN_FAILED:{sessionId}:{pullFailed}}），
 * 唯一索引 + ON CONFLICT DO NOTHING，重复入队（设备重报 / Redis 补入队 / 网关重试）不产生第二行。</p>
 */
@Service
public class DeviceEventOutboxService {

    private static final Logger log = LoggerFactory.getLogger(DeviceEventOutboxService.class);

    /** 单轮投递上限（有界扫描，积压分轮消化）。 */
    static final int DUE_PAGE_SIZE = 100;
    /** 逐行 claim 租约秒数：覆盖单行投递（识别 ingest/留档），崩溃后到期自动重试。 */
    static final long CLAIM_LEASE_SECONDS = 120;
    /** payload 上限：识别 items 正常远小于此，超限视为异常报文拒绝入队。 */
    static final int MAX_PAYLOAD_CHARS = 65_536;
    private static final int MAX_ERROR_CHARS = 500;

    private final DeviceEventOutboxMapper mapper;
    private final VisionResultIngestService visionIngestService;
    private final SessionService sessionService;
    private final SessionOpenService sessionOpenService;
    private final OpsExceptionService opsExceptionService;
    private final OpsAlertDispatcher opsAlertDispatcher;
    private final JiangyiRecognitionReportService recognitionReportService;
    private final ObjectMapper objectMapper;
    private final int maxRetry;
    private final long baseDelaySeconds;
    private final long maxDelaySeconds;

    @org.springframework.beans.factory.annotation.Autowired
    public DeviceEventOutboxService(DeviceEventOutboxMapper mapper,
                                    VisionResultIngestService visionIngestService,
                                    SessionService sessionService,
                                    SessionOpenService sessionOpenService,
                                    OpsExceptionService opsExceptionService,
                                    OpsAlertDispatcher opsAlertDispatcher,
                                    JiangyiRecognitionReportService recognitionReportService,
                                    ObjectMapper objectMapper,
                                    @Value("${aicabinet.device-event-outbox.max-retry:8}") int maxRetry,
                                    @Value("${aicabinet.device-event-outbox.base-delay-seconds:15}") long baseDelaySeconds,
                                    @Value("${aicabinet.device-event-outbox.max-delay-seconds:900}") long maxDelaySeconds) {
        this.mapper = mapper;
        this.visionIngestService = visionIngestService;
        this.sessionService = sessionService;
        this.sessionOpenService = sessionOpenService;
        this.opsExceptionService = opsExceptionService;
        this.opsAlertDispatcher = opsAlertDispatcher;
        this.recognitionReportService = recognitionReportService;
        this.objectMapper = objectMapper;
        this.maxRetry = maxRetry;
        this.baseDelaySeconds = baseDelaySeconds;
        this.maxDelaySeconds = maxDelaySeconds;
    }

    /** 存量单测构造形态：无留档服务时 RECOGNITION_RAW 投递转死信告警，不静默丢。 */
    DeviceEventOutboxService(DeviceEventOutboxMapper mapper,
                             VisionResultIngestService visionIngestService,
                             SessionService sessionService,
                             SessionOpenService sessionOpenService,
                             OpsExceptionService opsExceptionService,
                             OpsAlertDispatcher opsAlertDispatcher,
                             ObjectMapper objectMapper,
                             int maxRetry, long baseDelaySeconds, long maxDelaySeconds) {
        this(mapper, visionIngestService, sessionService, sessionOpenService,
                opsExceptionService, opsAlertDispatcher, null, objectMapper,
                maxRetry, baseDelaySeconds, maxDelaySeconds);
    }

    /**
     * 入队（幂等）。
     *
     * @return true=新入队；false=同 biz_key 已存在（重复入队，静默吸收）
     * @throws IllegalArgumentException 事件类型/键/payload 不合法（调用方应回 400，不重试）
     */
    public boolean enqueue(String eventType, String bizKey, String sessionId, String deviceId,
                           String payloadJson) {
        if (!DeviceEventOutbox.TYPE_RECOGNITION.equals(eventType)
                && !DeviceEventOutbox.TYPE_OPEN_FAILED.equals(eventType)
                && !DeviceEventOutbox.TYPE_RECOGNITION_RAW.equals(eventType)) {
            throw new IllegalArgumentException("unsupported eventType: " + eventType);
        }
        if (bizKey == null || bizKey.isBlank() || bizKey.length() > 160) {
            throw new IllegalArgumentException("bizKey blank or too long");
        }
        if (payloadJson == null || payloadJson.isBlank() || payloadJson.length() > MAX_PAYLOAD_CHARS) {
            throw new IllegalArgumentException("payloadJson blank or too large");
        }
        Instant now = Instant.now();
        DeviceEventOutbox row = new DeviceEventOutbox();
        row.setEventType(eventType);
        row.setBizKey(bizKey);
        row.setSessionId(blankToNull(sessionId));
        row.setDeviceId(blankToNull(deviceId));
        row.setPayloadJson(payloadJson);
        row.setNextRetryAt(now.plus(Duration.ofSeconds(baseDelaySeconds)));
        row.setCreatedAt(now);
        row.setUpdatedAt(now);
        boolean inserted = mapper.insertIgnore(row) > 0;
        if (inserted) {
            log.warn("device-event outbox enqueued type={} bizKey={} sessionId={} deviceId={}",
                    eventType, bizKey, sessionId, deviceId);
        }
        return inserted;
    }

    /** 投递一轮到期事件 + 上报未提醒死信。返回本轮投递成功条数。 */
    public int dispatchDue() {
        int sent = 0;
        // 第10轮批次2：逐行 claim（租约=next_retry_at 推后）替代普通 SELECT——
        // 多实例同轮不再重复投递同一行；逐行使租约从该行投递开始计时。
        for (int i = 0; i < DUE_PAGE_SIZE; i++) {
            List<DeviceEventOutbox> claimed = mapper.claimDue(1, CLAIM_LEASE_SECONDS);
            if (claimed == null || claimed.isEmpty()) {
                break;
            }
            if (deliver(claimed.get(0))) {
                sent++;
            }
        }
        reportUnalertedDead();
        return sent;
    }

    /** @return true=已投递终局（SENT）；false=已退避重试或转死信 */
    boolean deliver(DeviceEventOutbox row) {
        try {
            deliverPayload(row);
        } catch (PermanentFailure e) {
            log.error("device-event outbox permanent failure id={} bizKey={}: {}",
                    row.getId(), row.getBizKey(), e.getMessage());
            int dead = mapper.markDeadCas(row.getId(), row.getStatus(), row.getRetryCount(),
                    truncate(e.getMessage()));
            if (dead == 0) {
                log.warn("device-event outbox markDead CAS lost id={} bizKey={}",
                        row.getId(), row.getBizKey());
            }
            return false;
        } catch (Exception e) {
            String error = truncate(e.getClass().getSimpleName() + ": " + e.getMessage());
            int dead = mapper.markDeadIfRetryExhaustedCas(row.getId(), row.getStatus(),
                    row.getRetryCount(), error, maxRetry);
            if (dead > 0) {
                log.error("device-event outbox DEAD id={} bizKey={} retry={} error={}",
                        row.getId(), row.getBizKey(), row.getRetryCount() + 1, error);
            } else {
                Instant next = Instant.now().plus(backoff(row.getRetryCount()));
                int failed = mapper.markFailedCas(row.getId(), row.getStatus(),
                        row.getRetryCount(), next, error, maxRetry);
                if (failed == 0) {
                    log.warn("device-event outbox markFailed CAS lost id={} bizKey={}",
                            row.getId(), row.getBizKey());
                }
                log.warn("device-event outbox retry scheduled id={} bizKey={} attempt={} next={} error={}",
                        row.getId(), row.getBizKey(), row.getRetryCount() + 1, next, error);
            }
            return false;
        }
        int marked = mapper.markSent(row.getId(), row.getStatus(), row.getRetryCount());
        if (marked == 0) {
            // 并发轮次已推进该行：下游投递本身幂等（ALREADY_HANDLED/CAS），不重复标记
            log.warn("device-event outbox markSent CAS lost id={} bizKey={}", row.getId(), row.getBizKey());
        }
        return true;
    }

    private void deliverPayload(DeviceEventOutbox row) throws Exception {
        switch (row.getEventType()) {
            case DeviceEventOutbox.TYPE_RECOGNITION -> deliverRecognition(row);
            case DeviceEventOutbox.TYPE_OPEN_FAILED -> deliverOpenFailed(row);
            case DeviceEventOutbox.TYPE_RECOGNITION_RAW -> deliverRecognitionRaw(row);
            default -> throw new PermanentFailure("unknown eventType " + row.getEventType());
        }
    }

    private void deliverRecognition(DeviceEventOutbox row) throws Exception {
        VisionRecognitionResultDto result;
        try {
            result = objectMapper.readValue(row.getPayloadJson(), VisionRecognitionResultDto.class);
        } catch (Exception e) {
            throw new PermanentFailure("recognition payload unparsable: " + e.getMessage());
        }
        // 与 gateway 直发时序一致：先合成 door-event CLOSED 推进 SHOPPING→RECOGNIZING；
        // 已关门/已终局时被拒属预期幂等，识别投递继续由 ingest 结论裁定
        try {
            sessionService.handleDoorEvent(new DoorEventRequest(
                    result.sessionId(), result.deviceId(), DoorState.CLOSED,
                    System.currentTimeMillis()));
        } catch (Exception e) {
            log.debug("device-event outbox door-closed rejected sessionId={} reason={}",
                    result.sessionId(), e.getMessage());
        }
        VisionResultIngestResponseDto response;
        try {
            response = visionIngestService.ingest(result);
        } catch (ResponseStatusException e) {
            if (e.getStatusCode().is4xxClientError()) {
                throw new PermanentFailure("edge-results rejected " + e.getStatusCode()
                        + ": " + e.getReason());
            }
            throw e;
        }
        VisionIngestOutcome outcome = response == null ? null : response.outcome();
        if (outcome == VisionIngestOutcome.TOO_EARLY) {
            // 会话尚未进识别态：退避重试（与端侧契约「TOO_EARLY 可稍后重试」一致）
            throw new IllegalStateException("edge-results TOO_EARLY sessionId=" + result.sessionId());
        }
        // PROCESSED / ALREADY_HANDLED / CANCELLED 均为终局
        log.info("device-event outbox recognition delivered id={} sessionId={} outcome={}",
                row.getId(), result.sessionId(), outcome);
    }

    /**
     * 原始报文 inbox 投递（V611）：落 jiangyi_recognition_report（outcome=RAW_INBOX）
     * 后由调用方标记 SENT；落档失败抛异常走退避重试，超限 DEAD + 运营卡——
     * 原文始终在本表 payload_json，不静默丢。结算不经此路（归一化后 RECOGNITION 事件
     * 负责重投结算）；本路保证「厂商到底报了什么」在归一化失败/网关崩溃时仍可查、
     * 可人工按原文重驱。留档 append-only：重试可能多落一行同原文，属既有口径。
     */
    private void deliverRecognitionRaw(DeviceEventOutbox row) throws Exception {
        if (recognitionReportService == null) {
            throw new PermanentFailure("recognition report service unavailable");
        }
        JsonNode payload;
        try {
            payload = objectMapper.readTree(row.getPayloadJson());
        } catch (Exception e) {
            throw new PermanentFailure("recognition-raw payload unparsable: " + e.getMessage());
        }
        JsonNode forms = payload.path("forms");
        boolean hasForms = forms.isArray();
        JiangyiRecognitionReport report = new JiangyiRecognitionReport();
        report.setDeviceId(truncateTo(
                row.getDeviceId() == null || row.getDeviceId().isBlank()
                        ? "unknown" : row.getDeviceId(), 64));
        String orderNo = textOrNull(payload, "orderNo");
        report.setOrderNo(orderNo == null || orderNo.isBlank() ? null : truncateTo(orderNo, 64));
        report.setTransactionId(truncateTo(textOrNull(payload, "transactionId"), 64));
        report.setPayType(truncateTo(textOrNull(payload, "payType"), 16));
        report.setFormsJson(hasForms ? forms.toString() : "[]");
        report.setFormCount(hasForms ? forms.size() : 0);
        report.setItemCount(0);
        report.setVendorAmountCents(vendorAmountCents(forms));
        report.setOutcome("RAW_INBOX");
        report.setReportedAt(row.getCreatedAt());
        recognitionReportService.archive(report);
        log.info("device-event outbox recognition-raw archived id={} sessionId={} forms={}",
                row.getId(), row.getSessionId(), report.getFormCount());
    }

    /** 厂商上报价合计（分）只存档不参与结算（A 档）；无 price 字段返回 null 区分 0 元单。 */
    private static Long vendorAmountCents(JsonNode forms) {
        if (forms == null || !forms.isArray()) {
            return null;
        }
        long total = 0;
        boolean anyPriced = false;
        for (JsonNode form : forms) {
            if (form != null && form.hasNonNull("price") && form.hasNonNull("quantity")) {
                anyPriced = true;
                total += form.path("price").asLong() * form.path("quantity").asLong();
            }
        }
        return anyPriced ? total : null;
    }

    private static String truncateTo(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    private void deliverOpenFailed(DeviceEventOutbox row) throws Exception {
        JsonNode payload;
        try {
            payload = objectMapper.readTree(row.getPayloadJson());
        } catch (Exception e) {
            throw new PermanentFailure("open-failed payload unparsable: " + e.getMessage());
        }
        String sessionId = textOrNull(payload, "sessionId");
        if (sessionId == null || sessionId.isBlank()) {
            throw new PermanentFailure("open-failed payload missing sessionId");
        }
        String reason = textOrNull(payload, "reason");
        if (reason == null || reason.isBlank()) {
            reason = "开门指令失败（outbox 重投）";
        }
        String deviceId = textOrNull(payload, "deviceId");
        boolean pullFailed = payload.path("pullFailed").asBoolean(false);
        if (pullFailed) {
            sessionOpenService.markPullFailed(sessionId, reason, deviceId);
        } else {
            sessionOpenService.markOpenDoorFailed(sessionId, reason, deviceId);
        }
        log.info("device-event outbox open-failed delivered id={} sessionId={} pullFailed={}",
                row.getId(), sessionId, pullFailed);
    }

    /** 死信上报：运营异常卡（站内待办）+ 运营告警通道（飞书/钉钉/企微/Webhook）。 */
    void reportUnalertedDead() {
        List<DeviceEventOutbox> dead;
        try {
            dead = mapper.findUnalertedDead();
        } catch (Exception e) {
            log.warn("device-event outbox DEAD sweep query failed", e);
            return;
        }
        for (DeviceEventOutbox row : dead) {
            try {
                // refs 全空：session/device 可能为设备自报的伪造值，借位填 FK 列会违例；
                // 定位信息放 detail 文本（同 NotificationDispatchOutboxScheduler 口径）
                opsExceptionService.report(
                        "DEVICE_EVENT_OUTBOX_DEAD",
                        "HIGH",
                        new OpsExceptionService.ExceptionReport.ExceptionRefs(null, null, null, null),
                        "device-event-outbox:" + row.getId(),
                        "设备事件投递达上限转 DEAD（" + row.getEventType() + "）",
                        "outbox id=" + row.getId() + " 类型=" + row.getEventType()
                                + " bizKey=" + row.getBizKey()
                                + " sessionId=" + row.getSessionId()
                                + " deviceId=" + row.getDeviceId()
                                + " 重试=" + row.getRetryCount() + " 次"
                                + "；最后错误=" + row.getLastError()
                                + "。识别类请核对该会话是否已转 DISPUTED 并按争议单处置，"
                                + "开门失败类请核对会话终态与预授权释放；"
                                + "payload 原文在 device_event_outbox.payload_json，勿直接改行状态掩盖");
                opsAlertDispatcher.trySend("DEVICE_EVENT_OUTBOX_DEAD",
                        "设备事件 outbox 死信 " + row.getEventType(),
                        "bizKey=" + row.getBizKey() + " sessionId=" + row.getSessionId()
                                + " deviceId=" + row.getDeviceId()
                                + " 最后错误=" + row.getLastError(),
                        row.getDeviceId() == null ? Map.of() : Map.of("deviceId", row.getDeviceId()));
                try {
                    mapper.markDeadAlerted(row.getId());
                } catch (Exception markEx) {
                    log.warn("device-event outbox DEAD mark alerted failed id={}", row.getId(), markEx);
                }
            } catch (Exception e) {
                // 上报失败不打标，下一轮重扫重试（至少一次；运营卡按 dedup 去重）
                log.warn("device-event outbox DEAD report failed id={}", row.getId(), e);
            }
        }
    }

    /** 指数退避：base * 2^attempt，封顶 maxDelay（attempt 为已失败次数）。 */
    Duration backoff(int attempt) {
        long shift = Math.min(attempt, 20);
        long seconds = Math.min(maxDelaySeconds, baseDelaySeconds << shift);
        return Duration.ofSeconds(Math.max(1L, seconds));
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String textOrNull(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }

    private static String truncate(String value) {
        if (value == null) {
            return null;
        }
        return value.length() <= MAX_ERROR_CHARS ? value : value.substring(0, MAX_ERROR_CHARS);
    }

    /** 不可重试失败：直接转死信告警，不空转退避。 */
    static final class PermanentFailure extends Exception {
        PermanentFailure(String message) {
            super(message);
        }
    }
}
