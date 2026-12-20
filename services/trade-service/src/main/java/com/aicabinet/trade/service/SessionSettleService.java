package com.aicabinet.trade.service;

import com.aicabinet.common.dto.OrderReadModel;
import com.aicabinet.common.dto.SessionDto;
import com.aicabinet.common.enums.SessionState;
import com.aicabinet.trade.recognition.RecognizedItem;
import com.aicabinet.trade.recognition.RecognitionOutcome;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.aicabinet.trade.metrics.CabinetMetrics;
import com.aicabinet.trade.support.ApiMessages;
import com.aicabinet.trade.support.SessionLogContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;

/**
 * 会话结算编排：关门后 settle、端侧识别结果回调、演示零元结案、开发上传识别。
 * <p>锁与状态迁移委托 {@link SessionService}；订单/扣款仍由 {@link SettlementService} 幂等保护。</p>
 */
@Service
public class SessionSettleService {
    private static final String BALANCE_INSUFFICIENT = "BALANCE_INSUFFICIENT";
    private static final String LITERAL = "结算余额不足";
    private static final Logger log = LoggerFactory.getLogger(SessionSettleService.class);

    private final ShoppingSessionMapper repository;
    private final SettlementService settlementService;
    private final CabinetMetrics cabinetMetrics;
    private final OpsExceptionService opsExceptionService;
    private final SessionService sessionService;

    public SessionSettleService(ShoppingSessionMapper repository,
                                SettlementService settlementService,
                                CabinetMetrics cabinetMetrics,
                                OpsExceptionService opsExceptionService,
                                @Lazy SessionService sessionService) {
        this.repository = repository;
        this.settlementService = settlementService;
        this.cabinetMetrics = cabinetMetrics;
        this.opsExceptionService = opsExceptionService;
        this.sessionService = sessionService;
    }

    /**
     * 关门事务提交后再结算，避免 vision/扣款失败把「已关门」回滚掉。
     * 无外层长事务：分布式锁内调用 settle / 异步投递。
     */
    public SessionDto settleAfterClose(String sessionId) {
        return sessionService.runWithSessionLifeLock(sessionId, () -> {
            ShoppingSession session = repository.findById(sessionId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.SESSION_NOT_FOUND));
            if (session.getState() != SessionState.RECOGNIZING) {
                return sessionService.toDto(session);
            }
            return settleSession(session);
        });
    }

    SessionDto settleSession(ShoppingSession session) {
        if (session.getState() == SessionState.COMPLETED) {
            return sessionService.toDto(session);
        }
        if (session.getState() == SessionState.RECOGNIZING) {
            sessionService.transition(session, SessionState.SETTLING);
        }
        try {
            OrderReadModel order = settlementService.settle(session);
            session.setOrderId(order.orderId());
            sessionService.transition(session, SessionState.COMPLETED);
            log.info("session completed {} order={}", SessionLogContext.of(session), order.orderId());
            cabinetMetrics.recordSettlementSuccess();
            if ("PENDING".equalsIgnoreCase(order.status())) {
                try {
                    opsExceptionService.report(BALANCE_INSUFFICIENT, "HIGH",
                            new OpsExceptionService.ExceptionReport.ExceptionRefs(
                                    session.getDeviceId(), session.getSessionId(), order.orderId(), session.getUserId()),
                            "订单待支付", "余额不足，已生成待支付订单，可催付或关单");
                } catch (RuntimeException reportEx) {
                    log.error("pending order alert report failed {}", SessionLogContext.of(session), reportEx);
                }
            }
        } catch (DisputeRequiredException e) {
            sessionService.transition(session, SessionState.DISPUTED);
            opsExceptionService.report("RECOGNITION_FAILED", "HIGH",
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(
                            session.getDeviceId(), session.getSessionId(), session.getOrderId(), session.getUserId()),
                    "识别结果需人工审核", e.getMessage());
            log.warn("session disputed {}", SessionLogContext.of(session));
            cabinetMetrics.recordSettlementFailure();
            return sessionService.toDto(session);
        } catch (BalanceInsufficientException e) {
            // 兼容旧路径：若结算仍抛余额不足且未落单，则进争议
            session.setFailReason(e.getMessage());
            sessionService.transition(session, SessionState.DISPUTED);
            opsExceptionService.report(BALANCE_INSUFFICIENT, "HIGH",
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(
                            session.getDeviceId(), session.getSessionId(), session.getOrderId(), session.getUserId()),
                    LITERAL, e.getMessage());
            log.warn("session balance insufficient {}", SessionLogContext.of(session));
            cabinetMetrics.recordSettlementFailure();
            return sessionService.toDto(session);
        } catch (ResponseStatusException e) {
            if (e.getStatusCode() == HttpStatus.PRECONDITION_FAILED) {
                session.setFailReason(e.getReason());
                sessionService.transition(session, SessionState.DISPUTED);
                cabinetMetrics.recordSettlementFailure();
                opsExceptionService.report(BALANCE_INSUFFICIENT, "HIGH",
                        new OpsExceptionService.ExceptionReport.ExceptionRefs(
                                session.getDeviceId(), session.getSessionId(), session.getOrderId(), session.getUserId()),
                        LITERAL, e.getReason());
                return sessionService.toDto(session);
            }
            session.setFailReason(e.getReason());
            sessionService.transition(session, SessionState.FAILED);
            repository.save(session);
            log.warn("session failed {} reason={}", SessionLogContext.of(session), e.getReason());
            cabinetMetrics.recordSettlementFailure();
            return sessionService.toDto(session);
        } catch (RestClientException e) {
            log.error("vision/settle remote call failed {}", SessionLogContext.of(session), e);
            sessionService.transition(session, SessionState.FAILED);
            cabinetMetrics.recordSettlementFailure();
            try {
                opsExceptionService.report("RECOGNITION_UNAVAILABLE", "HIGH",
                        new OpsExceptionService.ExceptionReport.ExceptionRefs(
                                session.getDeviceId(), session.getSessionId(), session.getOrderId(), session.getUserId()),
                        "识别或结算服务不可用", e.getMessage());
            } catch (RuntimeException reportEx) {
                log.error("recognition unavailable alert report failed {}", SessionLogContext.of(session), reportEx);
            }
            return sessionService.toDto(session);
        } catch (RuntimeException e) {
            log.error("settle failed {}", SessionLogContext.of(session), e);
            cabinetMetrics.recordSettlementFailure();
            if (session.getState().canTransitionTo(SessionState.FAILED)) {
                session.setFailReason(ApiMessages.INTERNAL_ERROR);
                sessionService.transition(session, SessionState.FAILED);
                repository.save(session);
            }
            reportSettlementFailure(session, e);
            return sessionService.toDto(session);
        }
        return sessionService.toDto(session);
    }

    /**
     * 端侧识别结果回调（HTTP edge-results 到达时）：无外层长事务；会话态短事务与结算短事务分离（扣款已 NOT_SUPPORTED）。
     */
    public void completeAsyncRecognition(String sessionId, RecognitionOutcome recognition) {
        sessionService.runWithSessionLifeLock(sessionId, () -> {
            doCompleteAsyncRecognition(sessionId, recognition);
            return null;
        });
    }

    private void doCompleteAsyncRecognition(String sessionId, RecognitionOutcome recognition) {
        ShoppingSession session = repository.findById(sessionId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.SESSION_NOT_FOUND));
        if (session.getState() != SessionState.RECOGNIZING) {
            log.warn("ignore async recognition {} state={}", SessionLogContext.of(session), session.getState());
            return;
        }
        sessionService.transition(session, SessionState.SETTLING);
        try {
            OrderReadModel order = settlementService.processRecognitionResult(session, recognition);
            session.setOrderId(order.orderId());
            sessionService.transition(session, SessionState.COMPLETED);
            log.info("async session completed {} order={}", SessionLogContext.of(session), order.orderId());
            cabinetMetrics.recordSettlementSuccess();
            if ("PENDING".equalsIgnoreCase(order.status())) {
                // 订单已落库且会话已 COMPLETED；此处告警失败不得落入下方 catch(RuntimeException)
                // 把已完成的结算误判为失败（重复记失败指标 / 污染 failReason）。
                try {
                    opsExceptionService.report(BALANCE_INSUFFICIENT, "HIGH",
                            new OpsExceptionService.ExceptionReport.ExceptionRefs(
                                    session.getDeviceId(), session.getSessionId(), order.orderId(), session.getUserId()),
                            "订单待支付", "余额不足，已生成待支付订单，可催付或关单");
                } catch (RuntimeException reportEx) {
                    log.error("async pending order alert report failed {}", SessionLogContext.of(session), reportEx);
                }
            }
        } catch (DisputeRequiredException e) {
            sessionService.transition(session, SessionState.DISPUTED);
            opsExceptionService.report("RECOGNITION_FAILED", "HIGH",
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(
                            session.getDeviceId(), session.getSessionId(), session.getOrderId(), session.getUserId()),
                    "识别结果需人工审核", e.getMessage());
            log.warn("async session disputed {}", SessionLogContext.of(session));
            cabinetMetrics.recordSettlementFailure();
        } catch (BalanceInsufficientException e) {
            session.setFailReason(e.getMessage());
            sessionService.transition(session, SessionState.DISPUTED);
            opsExceptionService.report(BALANCE_INSUFFICIENT, "HIGH",
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(
                            session.getDeviceId(), session.getSessionId(), session.getOrderId(), session.getUserId()),
                    LITERAL, e.getMessage());
            log.warn("async session balance insufficient {}", SessionLogContext.of(session));
            cabinetMetrics.recordSettlementFailure();
        } catch (ResponseStatusException e) {
            if (e.getStatusCode() == HttpStatus.CONFLICT) {
                sessionService.transition(session, SessionState.DISPUTED);
                log.warn("async session disputed {}", SessionLogContext.of(session));
                cabinetMetrics.recordSettlementFailure();
                return;
            }
            if (e.getStatusCode() == HttpStatus.PRECONDITION_FAILED) {
                session.setFailReason(e.getReason());
                sessionService.transition(session, SessionState.DISPUTED);
                opsExceptionService.report(BALANCE_INSUFFICIENT, "HIGH",
                        new OpsExceptionService.ExceptionReport.ExceptionRefs(
                                session.getDeviceId(), session.getSessionId(), session.getOrderId(), session.getUserId()),
                        LITERAL, e.getReason());
                log.warn("async session balance insufficient {}", SessionLogContext.of(session));
                cabinetMetrics.recordSettlementFailure();
                return;
            }
            session.setFailReason(e.getReason());
            sessionService.transition(session, SessionState.FAILED);
            repository.save(session);
            log.warn("async session failed {} reason={}", SessionLogContext.of(session), e.getReason());
            cabinetMetrics.recordSettlementFailure();
        } catch (RuntimeException e) {
            // A7：与同步 settleSession 对齐——置 SETTLING 后的非 typed 运行时异常不得逃逸，
            // 否则会话滞留 SETTLING 且丢失即时 SETTLEMENT_FAILED 告警与失败指标。
            log.error("async settle failed {}", SessionLogContext.of(session), e);
            cabinetMetrics.recordSettlementFailure();
            if (session.getState().canTransitionTo(SessionState.FAILED)) {
                session.setFailReason(ApiMessages.INTERNAL_ERROR);
                sessionService.transition(session, SessionState.FAILED);
                repository.save(session);
            }
            reportSettlementFailure(session, e);
        }
    }

    /** 开发上传识别：用真实 vision 结果结算，不走 mock 兜底。无外层长事务。 */
    public SessionDto completeDevUploadRecognition(String sessionId,
                                                   RecognitionOutcome recognition) {
        return sessionService.runWithSessionLifeLock(sessionId,
                () -> doCompleteDevUploadRecognition(sessionId, recognition));
    }

    private SessionDto doCompleteDevUploadRecognition(String sessionId,
                                                      RecognitionOutcome recognition) {
        // CONCURRENCY: 调用方 runWithSessionLifeLock(sessionId) 串行化；会话状态机迁移在锁内完成
        ShoppingSession session = repository.findById(sessionId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.SESSION_NOT_FOUND));
        if (session.getState() == SessionState.SHOPPING) {
            sessionService.transition(session, SessionState.RECOGNIZING);
        }
        if (session.getState() == SessionState.RECOGNIZING) {
            sessionService.transition(session, SessionState.SETTLING);
        }
        try {
            OrderReadModel order = settlementService.processRecognitionResult(session, recognition, false);
            session.setOrderId(order.orderId());
            sessionService.transition(session, SessionState.COMPLETED);
            log.info("dev upload session completed {} order={}", SessionLogContext.of(session), order.orderId());
            cabinetMetrics.recordSettlementSuccess();
        } catch (DisputeRequiredException e) {
            sessionService.transition(session, SessionState.DISPUTED);
            log.warn("dev upload session disputed {}", SessionLogContext.of(session));
            cabinetMetrics.recordSettlementFailure();
        } catch (ResponseStatusException e) {
            if (e.getStatusCode() == HttpStatus.CONFLICT) {
                sessionService.transition(session, SessionState.DISPUTED);
                log.warn("session disputed {} reason={}", SessionLogContext.of(session), e.getReason());
                cabinetMetrics.recordSettlementFailure();
                return sessionService.toDto(session);
            }
            session.setFailReason(e.getReason());
            sessionService.transition(session, SessionState.FAILED);
            repository.save(session);
            log.warn("dev upload session failed {} reason={}", SessionLogContext.of(session), e.getReason());
            cabinetMetrics.recordSettlementFailure();
        } catch (RuntimeException e) {
            log.error("dev upload settle failed {}", SessionLogContext.of(session), e);
            cabinetMetrics.recordSettlementFailure();
            if (session.getState().canTransitionTo(SessionState.FAILED)) {
                session.setFailReason(ApiMessages.INTERNAL_ERROR);
                sessionService.transition(session, SessionState.FAILED);
                repository.save(session);
            }
            reportSettlementFailure(session, e);
        }
        return sessionService.toDto(session);
    }

    /** A7：失败告警上报与状态收口解耦——上报自身失败只记日志，不得让会话停在 SETTLING。 */
    private void reportSettlementFailure(ShoppingSession session, RuntimeException e) {
        try {
            opsExceptionService.report("SETTLEMENT_FAILED", "HIGH",
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(
                            session.getDeviceId(), session.getSessionId(), session.getOrderId(), session.getUserId()),
                    "订单结算失败", e.getMessage());
        } catch (RuntimeException reportEx) {
            log.error("settlement failure alert report failed {}", SessionLogContext.of(session), reportEx);
        }
    }

    /**
     * 演示关门且购物车为空：零元订单并完结会话（与文案「未选则不扣款」一致）。
     *
     * <p>🔴 P1-23（2026-12-05）：<b>本方法刻意不加 {@code @Transactional}</b>。
     *
     * <p>原实现带事务，于是 {@code repository.findByIdForUpdate(sessionId)} 在**外层事务**里
     * 持有 {@code shopping_session} 行锁；而 {@code settleManual} 走的
     * {@code prepareSettlement} / {@code finalizePaidSettlement} 都是 {@code REQUIRES_NEW}
     * （**新连接、新事务**），其中还会 {@code save(session)} 同一行 ——
     * 形成「**应用线程等内层、内层等外层锁**」。
     *
     * <p>PostgreSQL 只检测**事务之间**的等待环；这里是应用线程等内层事务、内层事务等外层事务的行锁，
     * 不构成环 ⇒ 不会被死锁检测杀掉，表现为请求线程挂死并长期占用连接与会话锁。
     * （本条为代码路径推断，未在真库复现 —— 该路径仅 {@code mockEnabled=true} 的演示/联调可达。）
     *
     * <p>去掉外层事务后：{@code findByIdForUpdate} 在没有事务时**不持锁**（行锁只在事务内有效），
     * 互斥仍由 {@code sessionService.runWithSessionLifeLock}（Redis 锁 + 心跳）保证。
     * 会话状态推进的原子性由 {@code sessionService.transition} 自身的事务负责。
     */
    public SessionDto completeDemoZeroSettle(Long userId, String sessionId) {
        return sessionService.runWithSessionLifeLock(sessionId, () -> {
            ShoppingSession session = repository.findByIdForUpdate(sessionId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.SESSION_NOT_FOUND));
            if (!session.getUserId().equals(userId)) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.SESSION_NOT_FOUND);
            }
            if (session.getState() != SessionState.SHOPPING) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "当前会话状态不可关门结算");
            }
            log.info("demo-close zero-settle {}", SessionLogContext.of(session));
            // 演示关门没有柜门 CLOSED 事件，必须在此补关门时刻；否则 close_time 恒空，
            // 开门记录时长列永远 0 秒（2026-10-20 用户反馈）。
            if (session.getCloseTime() == null) {
                session.setCloseTime(Instant.now());
            }
            sessionService.transition(session, SessionState.RECOGNIZING);
            sessionService.transition(session, SessionState.SETTLING);
            OrderReadModel order = settlementService.settleManual(session, List.of());
            session.setOrderId(order.orderId());
            sessionService.transition(session, SessionState.COMPLETED);
            cabinetMetrics.recordSettlementSuccess();
            return sessionService.toDto(session);
        });
    }
}
