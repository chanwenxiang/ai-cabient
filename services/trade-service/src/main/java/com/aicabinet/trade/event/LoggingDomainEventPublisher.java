package com.aicabinet.trade.event;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 领域事件发布器的<b>当前实现：只打日志</b>（同步、进程内、无投递保证）。
 *
 * <p>报告 §05#33（P3）：审查时把「支付/分账没有领域事件」读成了「这里该发事件」，但本类
 * 的实际契约要窄得多——<b>它只服务于「会话/门禁」这一族事件</b>，现有调用方全部来自
 * {@code SessionService} / {@code SessionDoorService} / {@code SessionRestockService}
 * （DoorUnlocked / DoorOpened / SessionStateChanged / SessionForceCancelled /
 * SessionRestockAutoClosed）。这些事件只是运营审计线索，丢一条不影响钱。</p>
 *
 * <p>🔴 <b>资金域不要用本类</b>：支付、退款、分账、提现要对外发布事件时，必须走
 * <b>DB outbox</b>（事件与业务写在同一事务里落表，再由投递器异步搬运）——本类在事务内
 * 只打日志，既没有持久化也没有重试，进程在提交前崩溃就等于「事件从未发生过」，用它表达
 * 资金事实会造出「账上有、下游没有」的不可对账缺口。把这条写在这里是为了让后来者按用途选，
 * 而不是看到类名 {@code DomainEventPublisher} 就以为是通用事件总线。</p>
 */
@Component
public class LoggingDomainEventPublisher implements DomainEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(LoggingDomainEventPublisher.class);

    @Override
    public void publish(String eventType, String aggregateId, Map<String, Object> payload) {
        // 刻意保持 INFO + 结构化键值：这是会话事件的唯一「留痕」，无下游消费者；
        // 资金域事件若也走到这里，就是选错了通道（见类注释）。
        log.info("domain_event type={} aggregateId={} payload={}", eventType, aggregateId, payload);
    }
}
