package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

/**
 * 充值入账后自动补扣欠款（2026-12-24 用户拍板）。
 *
 * <p>此前余额不足落 PENDING 后只有催缴+禁开门，用户充值后还要手动补缴，
 * 回收漏斗多一层流失。本服务在充值入账事务提交后触发（见 PaymentService），
 * 按最旧优先逐笔走既有补缴入口 {@link UnpaidOrderService#collectByUser}（BALANCE 渠道、
 * 不降级），幂等与状态推进全部复用补缴链路，不新造扣款逻辑。
 *
 * <p>纪律：
 * <ul>
 *   <li>绝不抛异常：自动补扣失败不能影响已入账的充值；失败留待下次入账或手动补缴。</li>
 *   <li>单次最多处理 {@link #MAX_ORDERS_PER_TRIGGER} 笔，防限流与长尾占用回调线程。</li>
 *   <li>余额不足/限流即停（后面的单只会更贵或同样被限），其余异常跳过该笔继续。</li>
 * </ul>
 */
@Service
public class UnpaidAutoCollectService {

    private static final Logger log = LoggerFactory.getLogger(UnpaidAutoCollectService.class);

    static final int MAX_ORDERS_PER_TRIGGER = 5;

    private final CabinetOrderMapper orderRepository;
    private final UnpaidOrderService unpaidOrderService;
    private final NotificationService notificationService;

    public UnpaidAutoCollectService(CabinetOrderMapper orderRepository,
                                    UnpaidOrderService unpaidOrderService,
                                    NotificationService notificationService) {
        this.orderRepository = orderRepository;
        this.unpaidOrderService = unpaidOrderService;
        this.notificationService = notificationService;
    }

    /** @return 本次成功补扣的欠款单数 */
    public int collectPendingAfterCredit(Long userId) {
        if (userId == null) {
            return 0;
        }
        List<CabinetOrder> pending;
        try {
            pending = orderRepository.findPendingByUserIdOldestFirst(userId, MAX_ORDERS_PER_TRIGGER);
        } catch (Exception e) {
            log.warn("auto collect query failed userId={}", userId, e);
            return 0;
        }
        int collected = 0;
        for (CabinetOrder order : pending) {
            try {
                unpaidOrderService.collectByUser(userId, order.getOrderId(), "BALANCE");
                collected++;
                notifyCollected(userId, order);
            } catch (org.springframework.web.server.ResponseStatusException e) {
                // 412 余额不足 / 429 限流：继续试后面的单没有意义，停。
                if (e.getStatusCode() == org.springframework.http.HttpStatus.PRECONDITION_FAILED
                        || e.getStatusCode() == org.springframework.http.HttpStatus.TOO_MANY_REQUESTS) {
                    log.info("auto collect stop userId={} orderId={} status={}",
                            userId, order.getOrderId(), e.getStatusCode());
                    break;
                }
                log.warn("auto collect skip userId={} orderId={} status={}",
                        userId, order.getOrderId(), e.getStatusCode());
            } catch (Exception e) {
                log.warn("auto collect failed userId={} orderId={}", userId, order.getOrderId(), e);
            }
        }
        if (collected > 0) {
            log.info("auto collect done userId={} collected={}", userId, collected);
        }
        return collected;
    }

    private void notifyCollected(Long userId, CabinetOrder order) {
        try {
            // 模板 unpaid_auto_collected 需在通知模板种子中配置（未配时通知链路自行降级，不影响扣款）。
            notificationService.notifyConsumer(userId, "unpaid_auto_collected",
                    Map.of("orderId", order.getOrderId(),
                            "amount", java.math.BigDecimal.valueOf(order.getTotalAmountCents(), 2)
                                    .stripTrailingZeros().toPlainString()),
                    "ORDER", order.getOrderId());
        } catch (Exception e) {
            log.warn("auto collect notify failed userId={} orderId={}", userId, order.getOrderId(), e);
        }
    }
}
