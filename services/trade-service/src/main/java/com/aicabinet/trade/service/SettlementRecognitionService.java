package com.aicabinet.trade.service;

import com.aicabinet.common.dto.OrderReadModel;
import com.aicabinet.trade.recognition.RecognitionOutcome;
import com.aicabinet.trade.recognition.RecognizedItem;
import com.aicabinet.trade.config.SecurityProperties;
import com.aicabinet.trade.config.StagingProperties;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 识别结果决策管线（从 {@link SettlementService} 拆出）：审单旁路、空购零结、争议升级。
 * 落单委托 {@link SettlementService}；DTO 委托 {@link SettlementOrderSupport}。
 *
 * <p>重力兜底已随 DC-27 批2 删除：识别只认端侧上报（edge-results / Kafka 回调同一份 DTO 管道），
 * 没有「拿重力信号凑出结算成功」的通路。
 */
@Service
public class SettlementRecognitionService {

    private static final Logger log = LoggerFactory.getLogger(SettlementRecognitionService.class);

    private final ShoppingSessionMapper sessionRepository;
    private final CabinetOrderMapper orderRepository;
    private final SettlementConfidenceService confidenceService;
    private final SecurityProperties securityProperties;
    private final StagingProperties stagingProperties;
    private final SystemConfigService systemConfigService;
    private final DisputeService disputeService;
    private final ConsumerPreauthService consumerPreauthService;
    private final SettlementService settlement;
    private final SettlementOrderSupport orderSupport;
    private final RecognitionResultWriter recognitionResultWriter;
    private final OpsAlertDispatcher opsAlertDispatcher;

    public SettlementRecognitionService(ShoppingSessionMapper sessionRepository,
                                        CabinetOrderMapper orderRepository,
                                        SettlementConfidenceService confidenceService,
                                        SecurityProperties securityProperties,
                                        StagingProperties stagingProperties,
                                        SystemConfigService systemConfigService,
                                        @Lazy DisputeService disputeService,
                                        ConsumerPreauthService consumerPreauthService,
                                        @Lazy SettlementService settlement,
                                        SettlementOrderSupport orderSupport,
                                        RecognitionResultWriter recognitionResultWriter,
                                        OpsAlertDispatcher opsAlertDispatcher) {
        this.sessionRepository = sessionRepository;
        this.orderRepository = orderRepository;
        this.confidenceService = confidenceService;
        this.securityProperties = securityProperties;
        this.stagingProperties = stagingProperties;
        this.systemConfigService = systemConfigService;
        this.disputeService = disputeService;
        this.consumerPreauthService = consumerPreauthService;
        this.settlement = settlement;
        this.orderSupport = orderSupport;
        this.recognitionResultWriter = recognitionResultWriter;
        this.opsAlertDispatcher = opsAlertDispatcher;
    }

    /**
     * 识别结果落库（会话维度一份）——<b>唯一的运行期写入点</b>。
     *
     * <p>位置选在这里的理由：{@code processRecognitionResultUnlocked} 是三条路径的公共下游——
     * 同步关门（{@code SettlementSettleOrchestrator#processRecognitionAfterVision}）、
     * 端侧识别结果回调（{@code SettlementService#processRecognitionResult}）、开发上传识别；
     * 一处即可全覆盖。若挂在上游各个入口，三份代码会各自漂移，
     * 且历史上默认配置下异步投递通道（vision-async，2026-10-17 已整体退役）根本不启用，
     * 只挂那条入口等于没落库。
     *
     * <p>记录的是<b>归一之后</b>的识别结果（已含强制复核标记），即平台据此决策的那一份；
     * 端侧原始报文的逐字对账不在本表职责内。
     *
     * <p><b>失败语义</b>：与结算<b>共用同一个事务</b>（理由见 {@link RecognitionResultWriter} 类注释——
     * 外键会让独立事务与外层 {@code FOR UPDATE} 互锁）。因此落库失败会让结算一起回滚，这是刻意的
     * fail-hard：宁可让本次结算失败并可重试，也不接受「已扣款却没有识别记录」的对账黑洞。
     * 异常不在此处吞掉，交由上层按结算失败统一处理（会话置 FAILED + 运维事件）。
     */
    private void recordRecognitionResult(ShoppingSession session,
                                         RecognitionOutcome recognition) {
        RecognitionResultWriter.Outcome outcome =
                recognitionResultWriter.persist(session.getSessionId(), recognition);
        if (outcome != RecognitionResultWriter.Outcome.WRITTEN) {
            log.info("识别结果未落库 session={} outcome={}", session.getSessionId(), outcome);
        }
    }

    /** 识别决策结果：early 非空=直接返回（已存在订单）；否则 items 交结算落单。 */
    record RecognitionPlan(OrderReadModel early, List<RecognizedItem> items) {}

    RecognitionPlan processRecognitionResultUnlocked(ShoppingSession session,
                                                    RecognitionOutcome recognition) {
        return processRecognitionResultUnlocked(session, recognition, true);
    }

    RecognitionPlan processRecognitionResultUnlocked(ShoppingSession session,
                                                    RecognitionOutcome recognition,
                                                    boolean allowDevFallback) {
        // CONCURRENCY: 唯一调用方 SettlementSettleOrchestrator.decideRecognition 在
        // REQUIRES_NEW 事务内先 sessionRepository.findByIdForUpdate 行锁再进本方法
        // （主流入口另持 runWithSessionSettleLock 会话锁）；已有订单早退防重复落单，
        // recognition_task_id 单列条件更新不整行覆盖并发状态。
        var existingOrder = orderRepository.findBySessionId(session.getSessionId());
        if (existingOrder.isPresent()) {
            // WA-005：空识别自动零结后又收到带商品的上报——静默早退会造成少收且无人察觉，
            // 保守收口 = 转人工（不自动补结算挪钱，矛盾顶给人）。非零结单据维持现状。
            if (isZeroSettleContradictedByItems(session, recognition, existingOrder.get())) {
                log.warn("zero-settled session contradicted by later recognition session={} orderId={} items={}",
                        session.getSessionId(), existingOrder.get().getOrderId(), recognition.items().size());
                opsAlertDispatcher.sendAfterCommit("SETTLEMENT_ZERO_SETTLE_CONTRADICTION",
                        "零结会话收到带货二次上报",
                        "sessionId=" + session.getSessionId()
                                + " orderId=" + existingOrder.get().getOrderId()
                                + " 二次上报商品数=" + recognition.items().size()
                                + " 已自动建争议单（不自动补结算），请人工复核补结算");
                escalateToDispute(session, recognition, "空识别自动零结后又上报商品，需人工复核补结算");
            }
            return new RecognitionPlan(orderSupport.toDto(existingOrder.get()), List.of());
        }

        session.setRecognitionTaskId(recognition.taskId());
        // 中危：只写 recognition_task_id——整行 save 会用读时旧状态覆盖并发推进
        // （关门/争议/超时同会话并发写 status 等列）。
        // 用 UpdateWrapper（列名字符串）而非 LambdaUpdateWrapper：后者要 MyBatis-Plus 的 lambda
        // 缓存，纯单测（mapper 被 mock、实体未注册）会抛「can not find lambda cache」
        // （与 SettlementOrderFinalizeService 终态降级 CAS 同口径）。
        sessionRepository.update(null, new UpdateWrapper<ShoppingSession>()
                .set("recognition_task_id", recognition.taskId())
                .eq("session_id", session.getSessionId()));

        recognition = forceReviewIfMockOrMismatch(recognition);
        if (recognition == null) {
            throw new IllegalStateException("recognition result is null after review normalize");
        }
        recordRecognitionResult(session, recognition);

        escalateIfHumanReviewRequired(session, recognition);
        if (trySettleEmptyRecognition(session, recognition)) {
            return new RecognitionPlan(null, List.of());
        }

        if (skipConfidenceGate(allowDevFallback)) {
            log.info("dev mock settle session={} cartItems={}",
                    session.getSessionId(), recognition.items().size());
            return new RecognitionPlan(null, recognition.items());
        }

        // 识别异常熔断（2026-12-24 拍板）：金额/件数超阈值先不扣进争议 + 运营异常卡。
        // 不受 dispute.auto_open 开关影响（熔断是资金保险，不是自动开单偏好）。
        String anomalyReason = confidenceService.anomalyReasonIfNeeded(recognition);
        if (anomalyReason != null) {
            opsAlertDispatcher.sendAfterCommit("SETTLEMENT_ANOMALY",
                    "识别异常熔断转争议",
                    "sessionId=" + session.getSessionId() + " deviceId=" + session.getDeviceId()
                            + " reason=" + anomalyReason);
            escalateToDispute(session, recognition, anomalyReason);
        }

        String confidenceReason = confidenceService.reviewReasonIfNeeded(recognition);
        if (confidenceReason != null
                && systemConfigService.getBoolean(SystemConfigService.DISPUTE_AUTO_OPEN, true)) {
            escalateToDispute(session, recognition, confidenceReason);
        } else if (confidenceReason != null) {
            log.info("dispute.auto_open=false, settle despite low confidence session={} reason={}",
                    session.getSessionId(), confidenceReason);
        }

        // 旧「识别入驻白名单」闸已随旧链退役（2026-10-11）：将邑链的准入=classId 映射激活
        // （未命中在 gateway 即 fail-closed 转 DISPUTED），置信度闸在上方 confidenceService。
        return new RecognitionPlan(null, recognition.items());
    }

    /**
     * 端侧显式 need_review（含 {@link #forceReviewIfMockOrMismatch} 强制标记）：一律进人工审核，
     * 不静默扣款——没有任何「拿重力/购物车证据凑成结算成功」的旁路。
     */
    private void escalateIfHumanReviewRequired(ShoppingSession session,
                                               RecognitionOutcome recognition) {
        if (recognition.needReview()) {
            escalateToDispute(session, recognition, humanReviewReason(recognition));
        }
    }

    /**
     * 本地 mock 环境不卡置信度闸（标称精度在 {@code forceReviewIfMockOrMismatch} 已被拦在静默结算之前，
     * 能走到这里的都是端侧/开发上报的明细）；生产的置信度闸始终生效。
     */
    private boolean skipConfidenceGate(boolean allowDevFallback) {
        return allowDevFallback && securityProperties.mockEnabled();
    }

    /** 识别无商品：自动零结 / 进审单。 */
    private boolean trySettleEmptyRecognition(ShoppingSession session,
                                              RecognitionOutcome recognition) {
        if (!recognition.items().isEmpty()) {
            return false;
        }
        // explicitEmpty 仅保留识别留痕，不构成资金放行依据；所有空结果统一受策略控制。
        // 政策关闭时生产进争议，防摄像头静默失败。
        if (shouldAutoCompleteEmptyCart()) {
            log.info("empty cart auto-complete session={} device={}",
                    session.getSessionId(), session.getDeviceId());
            return true;
        }
        escalateToDispute(session, recognition, "未识别到商品，需人工审核");
        return false;
    }

    /**
     * 识别无商品时是否自动零结（{@code settlement.empty_auto_complete}，默认 false 进争议）。
     * 沙箱/staging 与 mock 环境豁免：演示与预发不产生真实争议工单。
     */
    private boolean shouldAutoCompleteEmptyCart() {
        if (systemConfigService.getBoolean(SystemConfigService.SETTLEMENT_EMPTY_AUTO_COMPLETE, false)) {
            return true;
        }
        return securityProperties.mockEnabled() || stagingProperties.stagingMode();
    }

    private static RecognitionOutcome forceReviewIfMockOrMismatch(
            RecognitionOutcome recognition) {
        if (recognition == null || recognition.needReview() || !SettlementService.blocksSilentSettle(recognition)) {
            return recognition;
        }
        return new RecognitionOutcome(
                recognition.taskId(),
                recognition.items(),
                recognition.overallConfidence(),
                true,
                recognition.modelVersion(),
                recognition.detectedClasses()
        );
    }

    /** 争议文案统一走 {@link SettlementDecision}，与矩阵单测同源。 */
    private static String humanReviewReason(RecognitionOutcome recognition) {
        SettlementDecision decision = SettlementDecision.classify(recognition);
        String reason = decision.reviewReason(recognition);
        if (reason != null) {
            return reason;
        }
        return SettlementService.reviewReasonFor(recognition);
    }

    void escalateToDispute(ShoppingSession session,
                           RecognitionOutcome recognition,
                           String reason) {
        // 转人工暂不扣款：释放开门预授权，避免多笔争议会话叠冻结导致可用余额为 0（BUG-001）
        consumerPreauthService.releaseIfFrozen(session);
        disputeService.createTicket(session, recognition, reason);
        throw new DisputeRequiredException(reason);
    }

    /**
     * WA-005：是否「空识别自动零结」后被带商品的上报打脸的矛盾单。
     *
     * <p>判据全部复用既有落库痕迹，零迁移：</p>
     * <ol>
     *   <li>本次上报 items 非空（空上报重投是幂等重放，不算矛盾）；</li>
     *   <li>订单金额为 0——{@code buildOrder} 只在 items 为空时才会落 0 元单
     *       （行金额合计=total），带货单金额必然 &gt; 0，退款走 refundedCents 独立列不改 total；</li>
     *   <li>{@code recognition_result} 里该会话的识别结果为空明细（{@code "[]"}）——
     *       首报必先落库再进零结判定，这条痕迹把「首报空识别」从历史脏数据里筛出来。</li>
     * </ol>
     *
     * <p>三条同时成立 ⇒ 该单只可能是 explicitEmpty 直通（绕过空车政策）或
     * {@code settlement.empty_auto_complete} 政策零结的产物；两类都属于「自动零结」，
     * 带货二次上报即端侧首报漏识别，统一转人工。静默场景不升级：普通已完成单
     * （首报有货、金额 &gt; 0 或落库明细非空）与空上报重投都保持既有早退行为。</p>
     */
    private boolean isZeroSettleContradictedByItems(ShoppingSession session,
                                                    RecognitionOutcome recognition,
                                                    CabinetOrder existingOrder) {
        if (recognition.items().isEmpty()) {
            return false;
        }
        if (existingOrder.getTotalAmountCents() != 0) {
            return false;
        }
        return recognitionResultWriter.recordedItemsEmpty(session.getSessionId());
    }
}
