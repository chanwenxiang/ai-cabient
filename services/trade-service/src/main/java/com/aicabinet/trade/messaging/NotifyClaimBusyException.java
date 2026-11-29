package com.aicabinet.trade.messaging;

/**
 * WA-024：外部渠道发送前的 Redis 声明锁（SETNX）被并发发送方持有——本实例未抢到发送权。
 *
 * <p>语义上这<b>不是渠道失败</b>，而是「这笔该不该由我发」仍未定：
 * 旧实现拿不到锁静默 return（跳过发送），上游会把这条消息当「成功」终态化
 * （listener markDone + outbox markSent）；持锁方随后发送失败会释放锁，
 * 这条通知就被终态吞掉、永不重试。</p>
 *
 * <p>处置约定：</p>
 * <ul>
 *   <li>异步链路（{@code NotificationDispatchListener.onMessage}）：特殊处理该异常——
 *       绝不 markDone，release Kafka 去重槽后原样上抛，Kafka 按既有重试语义重投；
 *       下轮要么持锁方已 DONE（claim=DONE 跳过）要么槽位已释放（补发）。</li>
 *   <li>同步模式（afterCommit 直调 {@code dispatch}）：由调用方既有的「回调异常隔离」吞掉，
 *       与旧静默跳过行为等价、不退化。</li>
 * </ul>
 */
public class NotifyClaimBusyException extends IllegalStateException {

    public NotifyClaimBusyException(String message) {
        super(message);
    }
}
