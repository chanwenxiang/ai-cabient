package com.aicabinet.trade.service;

import com.aicabinet.common.dto.VisionRecognitionResultDto;
import com.aicabinet.common.dto.VisionResultIngestResponseDto;
import com.aicabinet.common.enums.SessionState;
import com.aicabinet.common.enums.VisionIngestOutcome;
import com.aicabinet.trade.recognition.RecognizedItem;
import com.aicabinet.trade.recognition.RecognitionOutcome;
import com.aicabinet.trade.domain.RecognitionResult;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.mapper.RecognitionResultMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.aicabinet.trade.metrics.CabinetMetrics;
import com.aicabinet.trade.support.ApiMessages;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 端侧识别结果直报入站（第三方端侧盒子识别完成后上报，见 {@code QuectelRecognizer} 契约自述）。
 *
 * <p><b>结算链路的复用</b>：本类不重新实现结算，采纳时一律调用
 * {@link SessionService#completeAsyncRecognition}，与云端识别回调走同一条结算链路，
 * 保证「同一份识别结果从哪个入口进来都得到同一个结果」。
 *
 * <p>本类只额外做三件事：
 * <ol>
 *   <li><b>入口 fail-closed 校验</b>：{@code modelVersion} 必填。结算管线以
 *       「modelVersion 是否含 mock/fallback」判定「非生产精度不得静默扣款」
 *       （{@code SettlementService#blocksSilentSettle}）；HTTP 入站可被外部构造
 *       ⇒ 若允许留空即可绕过该闸，故在入口直接拒绝。同处一并拦截
 *       {@code modelVersion} 超列宽（{@link VisionRecognitionResultDto#MODEL_VERSION_MAX_LENGTH}），
 *       避免「入口放行 → 写库报错 → 被 best-effort 吞掉」造成识别结果静默缺失。</li>
 *   <li><b>明确回执</b>：结算侧 {@code doCompleteAsyncRecognition} 在非 RECOGNIZING 态是
 *       静默 return，HTTP 调用方无从区分「已结算」与「被丢弃」⇒ 本类把受理结论显式回给端侧，
 *       端侧据此决定是否重发。</li>
 *   <li><b>通道健康度信号</b>（P0-1 阶段 B「边缘盒监控」）：每次上报记一笔受理结论计数
 *       （{@code cabinet.edge.ingest{outcome}}）。{@code TOO_EARLY} 偏高说明端侧报得太早、
 *       {@code ALREADY_HANDLED} 偏高说明端侧在重发、{@code PROCESSED} 长时间为 0 说明端侧通道断了 ——
 *       没有这个计数，端侧通道的质量问题在监控上是隐形的。</li>
 * </ol>
 */
@Service
public class VisionResultIngestService {

    private static final Logger log = LoggerFactory.getLogger(VisionResultIngestService.class);

    /** AU-038 入口数量上界（保守默认，取值口径待 DC-18 拍板；结算侧另有列域硬保证）。 */
    static final int MAX_QUANTITY_PER_ITEM = 1000;

    private final ShoppingSessionMapper repository;
    private final SessionService sessionService;
    private final CabinetMetrics metrics;
    private final OpsExceptionService opsExceptionService;
    private final DisputeService disputeService;
    private final RecognitionResultMapper recognitionResultMapper;
    private final ObjectMapper objectMapper;

    @org.springframework.beans.factory.annotation.Autowired
    public VisionResultIngestService(ShoppingSessionMapper repository, SessionService sessionService,
                                     CabinetMetrics metrics, OpsExceptionService opsExceptionService,
                                     @org.springframework.context.annotation.Lazy DisputeService disputeService,
                                     RecognitionResultMapper recognitionResultMapper,
                                     ObjectMapper objectMapper) {
        this.repository = repository;
        this.sessionService = sessionService;
        this.metrics = metrics;
        this.opsExceptionService = opsExceptionService;
        this.disputeService = disputeService;
        this.recognitionResultMapper = recognitionResultMapper;
        this.objectMapper = objectMapper;
    }

    /** 存量单测构造形态：无识别结果读口时终态带商品一律按矛盾留痕（不静默丢）。 */
    VisionResultIngestService(ShoppingSessionMapper repository, SessionService sessionService,
                              CabinetMetrics metrics, OpsExceptionService opsExceptionService,
                              DisputeService disputeService) {
        this(repository, sessionService, metrics, opsExceptionService, disputeService,
                null, new ObjectMapper());
    }

    /**
     * 受理一批端侧识别结果（一个会话一份结果）。
     *
     * @throws ResponseStatusException 400=入参不合法；404=会话不存在
     */
    public VisionResultIngestResponseDto ingest(VisionRecognitionResultDto request) {
        validate(request);
        String sessionId = request.sessionId().trim();
        ShoppingSession before = repository.findById(sessionId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.SESSION_NOT_FOUND));
        // 审计 P1-5：识别结果必须来自会话所属柜机。本端点是唯一「无设备凭据即可驱动结算」的入口，
        // fleet 共享内部 key 一旦泄露，缺这层绑定时持 key 者可为任意 RECOGNIZING 会话伪造结果
        // （多算=多扣顾客钱）。对齐 persistAttachedVideo / door 事件的设备绑定口径；
        // 先于状态判定拒绝，避免向非归属方泄露会话状态。
        if (isBlank(request.deviceId()) || !before.getDeviceId().equals(request.deviceId().trim())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.DEVICE_MISMATCH);
        }
        SessionState stateBefore = before.getState();

        if (stateBefore != SessionState.RECOGNIZING) {
            VisionIngestOutcome outcome = outcomeFor(stateBefore);
            // 端侧通道健康度：非 RECOGNIZING 的每一次上报都记一笔（TOO_EARLY 高说明端侧报得太早、
            // ALREADY_HANDLED 高说明端侧在重发）——没有这个计数，通道质量问题在监控上是隐形的。
            metrics.recordEdgeIngest(outcome.name());
            // 2026-11-12 真机事故（会话 1794452035347297629828）兜账：弱网下开门会话被
            // OPEN_TIMEOUT 清扫误杀，设备随后把「用户确实拿了商品」的识别结果补报上来，此前只有
            // 一条 INFO 日志、三端全部不可见 ⇒ 资金损失无人知晓。
            // 兜账 v2（用户拍板「半自动」）：CANCELLED 会话带商品上报 → 自动转 DISPUTED +
            // 自动建争议单（结案时人工确认扣款/免单，复用既有结案链）；FAILED 会话维持 HIGH
            // 异常留痕（真实事故路径只有 CANCELLED）。兜账失败/竞争落空退回留痕，不让端侧误判通道故障。
            boolean hasItems = request.items() != null && !request.items().isEmpty();
            if (hasItems && stateBefore == SessionState.CANCELLED) {
                VisionResultIngestResponseDto rescued = rescueCancelledSession(request, sessionId, stateBefore);
                if (rescued != null) {
                    return rescued;
                }
            }
            if (hasItems && (stateBefore == SessionState.CANCELLED || stateBefore == SessionState.FAILED)) {
                reportLateRecognition(sessionId, request, stateBefore);
            }
            // 终态后更正/矛盾识别不静默丢：COMPLETED/DISPUTED（及结算中 SETTLING）收到与
            // 已落库识别结果不一致的商品（或 explicitEmpty 与已有商品矛盾）时，结算不重算
            // （防重复扣款），但必须进运营异常卡人工核对差额；与已落库完全一致的重复投递
            // 是正常幂等重报，不建卡防刷屏。无已落库识别行时无法证明一致，同样建卡。
            if (stateBefore == SessionState.COMPLETED || stateBefore == SessionState.DISPUTED
                    || stateBefore == SessionState.SETTLING) {
                reportContradictoryRecognition(sessionId, request, stateBefore);
            }
            log.info("端侧识别结果未采纳 session={} state={} outcome={}",
                    sessionId, stateBefore, outcome);
            return new VisionResultIngestResponseDto(false, outcome,
                    reasonFor(stateBefore), sessionId, request.taskId(), stateBefore.name());
        }

        RecognitionOutcome result = toResult(request);
        sessionService.completeAsyncRecognition(sessionId, result);

        String stateAfter = repository.findById(sessionId)
                .map(session -> session.getState().name())
                .orElse("UNKNOWN");
        metrics.recordEdgeIngest(VisionIngestOutcome.PROCESSED.name());
        log.info("端侧识别结果已采纳 session={} task={} provider={} 终态={}",
                sessionId, request.taskId(), request.provider(), stateAfter);
        return new VisionResultIngestResponseDto(true, VisionIngestOutcome.PROCESSED,
                "已采纳并结算，会话终态 " + stateAfter, sessionId, request.taskId(), stateAfter);
    }

    /**
     * 兜账 v2：CANCELLED 会话带商品上报 → 委托 {@link DisputeService#rescueCancelledSessionWithLateRecognition}
     * 自动转争议单（同事务：DISPUTED 迁移 + 建单 + 用户通知）。返回 null=救援落空（并发重复上报/异常），
     * 调用方退回 v1 留痕。不抛出：本端点是设备面 HTTP 契约，兜账链故障不应让端侧误判「通道坏了」而重发。
     */
    private VisionResultIngestResponseDto rescueCancelledSession(VisionRecognitionResultDto request,
                                                                 String sessionId, SessionState stateBefore) {
        com.aicabinet.common.dto.DisputeTicketDto ticket;
        try {
            ticket = disputeService.rescueCancelledSessionWithLateRecognition(sessionId, toResult(request));
        } catch (Exception e) {
            log.error("迟到识别自动转争议单失败 session={}（退回 HIGH 异常留痕）", sessionId, e);
            return null;
        }
        if (ticket == null) {
            return null;
        }
        try {
            opsExceptionService.report(
                    "LATE_RECOGNITION",
                    "HIGH",
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(
                            request.deviceId(), sessionId, null, null),
                    "迟到识别已自动转争议单",
                    "会话已 " + stateBefore.name() + "（开门超时误杀后端侧补报取货商品），"
                            + "已自动转 DISPUTED 并建争议单 ticket=" + ticket.ticketId() + "，"
                            + "请人工核实后确认扣款或免单");
        } catch (Exception e) {
            log.error("迟到识别转争议单的运维留痕失败 session={} ticket={}", sessionId, ticket.ticketId(), e);
        }
        return new VisionResultIngestResponseDto(false, VisionIngestOutcome.ALREADY_HANDLED,
                "迟到识别已自动转争议单人工核实，请勿重发", sessionId, request.taskId(), "DISPUTED");
    }

    /**
     * 终态会话收到带商品识别上报 → HIGH 级运维异常（疑似用户取货未结算的资金线索）。
     * 仅留痕不抛出：本端点是设备面 HTTP 契约，异常系统故障不应让端侧误判「通道坏了」而重发。
     */
    private void reportLateRecognition(String sessionId, VisionRecognitionResultDto request,
                                       SessionState state) {
        StringBuilder items = new StringBuilder();
        for (VisionRecognitionResultDto.Item item : request.items()) {
            if (items.length() > 0) {
                items.append("、");
            }
            items.append(item.skuId()).append("×").append(item.quantity());
        }
        try {
            opsExceptionService.report(
                    "LATE_RECOGNITION",
                    "HIGH",
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(
                            request.deviceId(), sessionId, null, null),
                    "终态会话收到带商品识别上报",
                    "会话已 " + state.name() + "（疑似开门超时误杀后用户已取货未结算），"
                            + "识别商品: " + items + "，请人工核实兜账");
        } catch (Exception e) {
            log.error("终态会话迟到识别上报留痕失败 session={} items={}", sessionId, items, e);
        }
    }

    /**
     * 终态后更正/矛盾识别 → HIGH 运营异常卡（dedup 按会话+本次商品哈希，重复投递同
     * 矛盾只一张卡；不同更正各一张）。仅留痕不抛出、不重算结算。
     */
    private void reportContradictoryRecognition(String sessionId,
                                                VisionRecognitionResultDto request,
                                                SessionState state) {
        try {
            Map<String, Integer> incoming = quantityBySku(request);
            Map<String, Integer> settled = settledQuantityBySku(sessionId);
            if (settled != null && settled.equals(incoming)) {
                return;
            }
            if (incoming.isEmpty() && settled == null && !request.explicitEmpty()) {
                // 无商品且非明确空报（如 needReview 空结果重报）：无资金线索，不建卡
                return;
            }
            String dedupScope = sessionId + ":" + sha256Hex16(incoming.toString()
                    + "|explicitEmpty=" + request.explicitEmpty());
            opsExceptionService.report(
                    "RECOGNITION_CONTRADICTION",
                    "HIGH",
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(
                            request.deviceId(), sessionId, null, null),
                    dedupScope,
                    "终态后收到矛盾识别结果",
                    "会话已 " + state.name() + "，又收到与已落库识别不一致的结果（更正/二次甄别/矛盾上报），"
                            + "结算未重算以防重复扣款，请人工核对差额后走争议/退款/补扣流程。"
                            + "已落库: " + (settled == null ? "无识别结果行" : settled)
                            + "；本次: " + incoming
                            + (request.explicitEmpty() ? "（explicitEmpty 明确 0 件）" : "")
                            + "；provider=" + request.provider()
                            + " modelVersion=" + request.modelVersion());
        } catch (Exception e) {
            log.error("终态矛盾识别上报留痕失败 session={}", sessionId, e);
        }
    }

    private static Map<String, Integer> quantityBySku(VisionRecognitionResultDto request) {
        Map<String, Integer> bySku = new TreeMap<>();
        if (request.items() != null) {
            for (VisionRecognitionResultDto.Item item : request.items()) {
                bySku.merge(item.skuId().trim(), item.quantity(), Integer::sum);
            }
        }
        return bySku;
    }

    /** 已落库识别商品（sku→qty）；无行/读口缺席/解析失败返回 null（无法证明一致）。 */
    private Map<String, Integer> settledQuantityBySku(String sessionId) {
        if (recognitionResultMapper == null) {
            return null;
        }
        RecognitionResult row = recognitionResultMapper.findBySessionId(sessionId).orElse(null);
        if (row == null || row.getItems() == null || row.getItems().isBlank()) {
            return null;
        }
        try {
            Map<String, Integer> bySku = new TreeMap<>();
            for (JsonNode item : objectMapper.readTree(row.getItems())) {
                bySku.merge(item.path("skuId").asText(), item.path("quantity").asInt(),
                        Integer::sum);
            }
            return bySku;
        } catch (Exception e) {
            log.warn("已落库识别结果解析失败 session={} items={}", sessionId, row.getItems(), e);
            return null;
        }
    }

    private static String sha256Hex16(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest).substring(0, 16);
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /** 非识别态下的受理结论：已处理过的不必重发，未到识别态的可以稍后重试。 */
    private static VisionIngestOutcome outcomeFor(SessionState state) {
        return switch (state) {
            case SETTLING, COMPLETED, DISPUTED, FAILED -> VisionIngestOutcome.ALREADY_HANDLED;
            case CANCELLED -> VisionIngestOutcome.CANCELLED;
            case CREATED, OPENING, SHOPPING, WAITING_UPLOAD, RECOGNIZING -> VisionIngestOutcome.TOO_EARLY;
        };
    }

    private static String reasonFor(SessionState state) {
        return switch (state) {
            case SETTLING -> "会话结算进行中，识别结果已受理过，请勿重发";
            case COMPLETED -> "会话已完成结算，请勿重发";
            case DISPUTED -> "识别结果已进入人工审核，请勿重发";
            case FAILED -> "会话结算已失败，请勿重发（重试需由平台侧发起）";
            case CANCELLED -> "会话已取消，请勿重发";
            case CREATED, OPENING, SHOPPING -> "会话尚未关门识别，请在会话进入识别态后上报";
            case WAITING_UPLOAD -> "会话等待视频上传，尚未进入识别态，请稍后重试";
            case RECOGNIZING -> "会话处于识别态";
        };
    }

    private static void validate(VisionRecognitionResultDto request) {
        if (request == null) {
            throw badRequest("请求体不能为空");
        }
        if (isBlank(request.sessionId())) {
            throw badRequest("sessionId 必填：需指明识别结果归属的开门会话");
        }
        if (isBlank(request.modelVersion())) {
            throw badRequest("modelVersion 必填：平台据此判定识别是否生产精度，留空会导致"
                    + "「非生产精度不得静默扣款」校验被绕过");
        }
        if (request.modelVersion().trim().length() > VisionRecognitionResultDto.MODEL_VERSION_MAX_LENGTH) {
            throw badRequest("modelVersion 超长：识别结果表该列宽为 "
                    + VisionRecognitionResultDto.MODEL_VERSION_MAX_LENGTH
                    + " 字符，超长会被平台拒收，请上报真实且不超长的版本号");
        }
        if (request.explicitEmpty()
                && (request.items() == null || !request.items().isEmpty() || request.needReview())) {
            throw badRequest("explicitEmpty=true 仅表示端侧明确完成识别且结果为 0 件，不能同时带商品或要求人工复核");
        }
        // AU-039：整体置信度同样必须在值域内——结算侧拿它比「全局自动结算门槛」，
        // 百分数形态（如 99.0）恒高于门槛 ⇒ 低置信转人工的闸被整体绕过
        checkConfidence(request.overallConfidence(), "overallConfidence");
        if (request.items() != null) {
            for (VisionRecognitionResultDto.Item item : request.items()) {
                if (item == null || isBlank(item.skuId())) {
                    throw badRequest("items[].skuId 必填");
                }
                if (item.quantity() <= 0) {
                    throw badRequest("items[].quantity 必须大于 0");
                }
                // AU-038 入口档：数量上界挡明显脏值（结算侧另有 long 夹列域的硬保证，
                // 因为「单价×数量」的乘积溢出不是单靠数量上界能挡住的）。取值口径同 AU-090，待 DC-18 拍板。
                if (item.quantity() > MAX_QUANTITY_PER_ITEM) {
                    throw badRequest("items[].quantity 超过单次上报上限（最多 " + MAX_QUANTITY_PER_ITEM + "）");
                }
                checkConfidence(item.confidence(), "items[].confidence");
            }
        }
    }

    /**
     * 置信度值域校验（AU-039）。契约（{@link VisionRecognitionResultDto} javadoc）是 0~1 小数。
     *
     * <p>选择<b>拒绝</b>而非钳制：把 99.0 钳成 1.0 等于「越界上报一律按满置信自动扣款」，
     * 恰好是本次要堵的绕过；拒收会让端侧固件的单位错误在联调期立刻暴露。</p>
     */
    private static void checkConfidence(double confidence, String field) {
        // 写成「非区间内即拒」而非两段比较：NaN 与任何数比较都是 false，
        // `confidence < 0 || confidence > 1` 会放它过去（JSON 允许 NaN/Infinity 形态入参）
        if (!(confidence >= 0.0 && confidence <= 1.0)) {
            throw badRequest(field + " 必须在 0~1 之间（小数，非百分数），当前=" + confidence
                    + "；越界值会绕过「低置信转人工审核」判定");
        }
    }

    private static RecognitionOutcome toResult(VisionRecognitionResultDto request) {
        List<RecognizedItem> items = new ArrayList<>();
        if (request.items() != null) {
            for (VisionRecognitionResultDto.Item item : request.items()) {
                items.add(new RecognizedItem(
                        item.skuId().trim(), item.quantity(), (float) item.confidence()));
            }
        }
        List<String> classes = request.detectedClasses() == null
                ? List.of()
                : List.copyOf(request.detectedClasses());
        String taskId = isBlank(request.taskId())
                ? "T-" + request.sessionId().trim()
                : request.taskId().trim();
        return new RecognitionOutcome(
                taskId,
                items,
                (float) request.overallConfidence(),
                request.needReview(),
                request.modelVersion().trim(),
                classes,
                request.explicitEmpty());
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static ResponseStatusException badRequest(String reason) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
    }
}
