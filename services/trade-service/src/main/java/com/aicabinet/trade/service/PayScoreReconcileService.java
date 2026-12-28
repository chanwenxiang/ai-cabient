package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.PayScoreOrder;
import com.aicabinet.trade.mapper.PayScoreOrderMapper;
import com.aicabinet.trade.payment.WeChatPayScoreClient;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

/**
 * 微信支付分查单对账（第三轮 P0-1）。
 *
 * <p>完结调用超时/响应丢失时本地结果未知：旧路径事务回滚后支付分单停在
 * CREATED/DOING，无人再问渠道——真成功钱收了无流水，真失败假已付无催缴。
 * 本服务：①完结失败先以独立事务落 UNKNOWN（不随结算事务回滚）；
 * ②定时扫描 UNKNOWN 与超时 USER_PAYING，查单后把渠道状态喂回
 * {@link PayScoreOrderNotifyService#handleOrderNotify}，与回调共用同一
 * 状态机/幂等/CAS——DONE 补 CHARGE 流水+分账，EXPIRED/REVOKED 转欠款催缴；
 * ③查单显示仍 CREATED/DOING（完结未落渠道）且超宽限，按 EXPIRED 处置转欠款，
 * 不再假装已付。查单连续失败超上限落运营异常卡。</p>
 */
@Service
public class PayScoreReconcileService {

    private static final Logger log = LoggerFactory.getLogger(PayScoreReconcileService.class);
    static final int MAX_ATTEMPTS_BEFORE_ALERT = 12;

    private final PayScoreOrderMapper payScoreOrderMapper;
    private final WeChatPayScoreClient weChatPayScoreClient;
    private final PayScoreOrderNotifyService notifyService;
    private final OpsExceptionService opsExceptionService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public PayScoreReconcileService(PayScoreOrderMapper payScoreOrderMapper,
                                    WeChatPayScoreClient weChatPayScoreClient,
                                    PayScoreOrderNotifyService notifyService,
                                    OpsExceptionService opsExceptionService) {
        this.payScoreOrderMapper = payScoreOrderMapper;
        this.weChatPayScoreClient = weChatPayScoreClient;
        this.notifyService = notifyService;
        this.opsExceptionService = opsExceptionService;
    }

    /**
     * 完结结果未知落痕。REQUIRES_NEW：结算事务随后回滚也不能抹掉 UNKNOWN，
     * 否则查单补偿找不到这张单。CAS 只迁 CREATED/DOING，重复调用幂等。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markCompleteUnknown(String sessionId, String orderId, int amountCents) {
        int moved = payScoreOrderMapper.update(null, new LambdaUpdateWrapper<PayScoreOrder>()
                .eq(PayScoreOrder::getOutOrderNo, sessionId)
                .in(PayScoreOrder::getOrderState, List.of("CREATED", "DOING"))
                .set(PayScoreOrder::getOrderState, "UNKNOWN")
                .set(PayScoreOrder::getOrderId, orderId)
                .set(PayScoreOrder::getActualAmountCents, amountCents)
                .set(PayScoreOrder::getUnknownSince, Instant.now())
                .set(PayScoreOrder::getUpdatedAt, Instant.now()));
        log.warn("payscore complete unknown marked session={} order={} moved={}", sessionId, orderId, moved);
    }

    /** 一轮对账：返回实际处理张数。单张失败不毒化整轮。 */
    public int reconcileOnce(Instant now) {
        Instant cutoff = now.minusSeconds(300);
        List<PayScoreOrder> candidates = payScoreOrderMapper.findReconcileCandidates(cutoff, 100);
        int handled = 0;
        for (PayScoreOrder po : candidates) {
            try {
                reconcileOne(po, now);
                handled++;
            } catch (Exception e) {
                // reconcileOne 只在成功喂回状态机后记一次尝试；失败在此记一次，
                // 不得两处都记（旧实现查单无 state/notify 抛错时一轮 +2，告警提前且计数失真）。
                recordAttempt(po, now);
                int attempts = (po.getReconcileAttempts() == null ? 0 : po.getReconcileAttempts()) + 1;
                log.warn("payscore reconcile failed outOrderNo={} attempts={} err={}",
                        po.getOutOrderNo(), attempts, e.getMessage());
                if (attempts >= MAX_ATTEMPTS_BEFORE_ALERT) {
                    alertStuck(po);
                }
            }
        }
        return handled;
    }

    void reconcileOne(PayScoreOrder po, Instant now) {
        JsonNode resp = weChatPayScoreClient.queryServiceOrder(po.getOutOrderNo());
        String state = resp == null ? "" : resp.path("state").asText("");
        if (state.isBlank()) {
            state = resp == null ? "" : resp.path("collection").path("state").asText("");
        }
        if (state.isBlank()) {
            throw new IllegalStateException("payscore query without state: " + po.getOutOrderNo());
        }
        // 完结未落渠道（仍 CREATED/DOING）且已超宽限：钱没扣到，按欠款处置，
        // 订单保持 PENDING 走催缴/补缴，不假装 PAID。
        String effective = ("CREATED".equals(state) || "DOING".equals(state)) ? "EXPIRED" : state;
        ObjectNode event = objectMapper.createObjectNode();
        event.put("out_order_no", po.getOutOrderNo());
        event.put("state", effective);
        String tradeNo = resp.path("transaction_id").asText("");
        if (!tradeNo.isBlank()) {
            event.put("transaction_id", tradeNo);
        }
        notifyService.handleOrderNotify(event);
        recordAttempt(po, now);
        log.info("payscore reconciled outOrderNo={} channelState={} effective={}",
                po.getOutOrderNo(), state, effective);
    }

    private void recordAttempt(PayScoreOrder po, Instant now) {
        payScoreOrderMapper.update(null, new LambdaUpdateWrapper<PayScoreOrder>()
                .eq(PayScoreOrder::getPayscoreOrderId, po.getPayscoreOrderId())
                // SQL 原子自增：旧实现按扫描快照回写，并发两轮会互相覆盖少记。
                .setSql("reconcile_attempts = COALESCE(reconcile_attempts, 0) + 1")
                .set(PayScoreOrder::getLastReconcileAt, now)
                .set(PayScoreOrder::getUpdatedAt, now));
    }

    private void alertStuck(PayScoreOrder po) {
        try {
            opsExceptionService.report("PAYSCORE_RECONCILE_STUCK", "HIGH",
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(
                            null, po.getOutOrderNo(), po.getOrderId(), po.getUserId()),
                    "支付分查单对账连续失败",
                    "outOrderNo=" + po.getOutOrderNo() + " state=" + po.getOrderState()
                            + " attempts>=" + MAX_ATTEMPTS_BEFORE_ALERT + "，请人工核对渠道扣款事实");
        } catch (Exception e) {
            log.warn("payscore reconcile alert failed outOrderNo={}", po.getOutOrderNo(), e);
        }
    }
}
