package com.aicabinet.trade.service;

import com.aicabinet.common.constants.PayChannels;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.PayScoreOrder;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.mapper.PayScoreOrderMapper;
import com.aicabinet.trade.util.BizIds;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;

/**
 * 批次C拆分第三刀：支付分订单痕迹落库/会话取消释放自 OrderPaymentService 纯搬移。
 * 依赖仅 PayScoreOrderMapper + OpsAlertDispatcher，无锁、无事务注解、无渠道调用；
 * 事务/异常/幂等语义与搬移前逐字一致（痕迹落库失败不阻断扣款、已扣款取消落
 * REFUND_REQUIRED + 告警，真实渠道释放/退款 API 未接入的口径不变）。
 */
@Service
public class OrderPayScoreService {

    private static final Logger log = LoggerFactory.getLogger(OrderPayScoreService.class);

    private final PayScoreOrderMapper payScoreOrderMapper;
    private final OpsAlertDispatcher opsAlertDispatcher;

    public OrderPayScoreService(PayScoreOrderMapper payScoreOrderMapper,
                                OpsAlertDispatcher opsAlertDispatcher) {
        this.payScoreOrderMapper = payScoreOrderMapper;
        this.opsAlertDispatcher = opsAlertDispatcher;
    }

    /** H64(a): 支付分/代扣渠道扣款成功后落 payscore_order 一行（含渠道单号与状态）。 */
    void recordPayScoreOrder(CabinetOrder order, UserInfo user, PayScoreService.ChargeResult charge,
                                     int chargeCents) {
        if (!PayChannels.WECHAT.equalsIgnoreCase(charge.channel()) || payScoreOrderMapper == null) {
            return;
        }
        try {
            PayScoreOrder psOrder = new PayScoreOrder();
            psOrder.setPayscoreOrderId(BizIds.nextNumeric());
            psOrder.setOrderId(order.getOrderId());
            psOrder.setUserId(order.getUserId());
            psOrder.setOpenId(user.getWxOpenId() == null ? "" : user.getWxOpenId());
            // gateway 代扣场景无微信 service_id：以签约协议号标识扣款依据
            psOrder.setServiceId(user.getPayscoreContractId() == null ? "" : user.getPayscoreContractId());
            psOrder.setOutOrderNo(order.getOrderId());
            psOrder.setServiceStartTime(Instant.now());
            psOrder.setServiceEndTime(Instant.now());
            // 记**实扣差额**而不是应付：与渠道侧真正扣掉的金额一致，否则痕迹行比微信账单虚高
            psOrder.setTotalAmountCents(chargeCents);
            psOrder.setActualAmountCents(chargeCents);
            psOrder.setOrderState("DONE");
            psOrder.setNeedUserConfirm(false);
            psOrder.setNeedCollection(false);
            psOrder.setCreatedAt(Instant.now());
            psOrder.setUpdatedAt(Instant.now());
            payScoreOrderMapper.insert(psOrder);
        } catch (Exception e) {
            // 痕迹落库失败不阻断扣款主流程，但必须留日志
            log.error("payscore_order persist failed order={}", order.getOrderId(), e);
        }
    }

    /** H64(b): 会话取消时释放 payscore_order —— 未支付单置 CANCELLED，已支付单标记需退款并告警。 */
    public void cancelPayScoreOrdersForSession(String orderId) {
        if (payScoreOrderMapper == null || orderId == null || orderId.isBlank()) {
            return;
        }
        for (PayScoreOrder psOrder : payScoreOrderMapper.findByOrderId(orderId)) {
            String state = psOrder.getOrderState() == null ? "" : psOrder.getOrderState();
            if ("DONE".equalsIgnoreCase(state)) {
                // 真实渠道释放/退款 API 未接入（明确不在代码修复内）：先落本地退款标记与告警
                psOrder.setOrderState("REFUND_REQUIRED");
                psOrder.setUpdatedAt(Instant.now());
                payScoreOrderMapper.updateById(psOrder);
                log.error("session cancel but payscore order already charged, refund required order={} psOrder={}",
                        orderId, psOrder.getPayscoreOrderId());
                try {
                    opsAlertDispatcher.sendAfterCommit("PAYSCORE_ORDER_REFUND_REQUIRED", "支付分订单取消需退款",
                            "会话取消但渠道已扣款，需人工退款 orderId=" + orderId
                                    + " payscoreOrder=" + psOrder.getPayscoreOrderId());
                } catch (Exception e) {
                    log.warn("ops alert failed payscore refund required orderId={}", orderId, e);
                }
            } else if (!"CANCELLED".equalsIgnoreCase(state) && !"REFUND_REQUIRED".equalsIgnoreCase(state)) {
                psOrder.setOrderState("CANCELLED");
                psOrder.setUpdatedAt(Instant.now());
                payScoreOrderMapper.updateById(psOrder);
                log.info("payscore order cancelled on session cancel order={} psOrder={}",
                        orderId, psOrder.getPayscoreOrderId());
            }
        }
    }
}
