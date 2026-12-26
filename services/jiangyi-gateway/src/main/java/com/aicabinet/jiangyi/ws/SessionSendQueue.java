package com.aicabinet.jiangyi.ws;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.io.IOException;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 单 WS 会话的下行有界异步发送队列（P2：WS 鉴权缓存+异步发送）。
 *
 * <p>背景：原下行在调用方线程（trade 开门 HTTP 线程 / 心跳上行线程）里
 * {@code synchronized(session)} 后直接 {@code session.sendMessage}，无发送超时——
 * 一台慢/半死柜机（4G NAT 半开、固件卡住）能把开门线程无限期占死。</p>
 *
 * <p>模型：per-session 有界队列 + 单 drain 任务串行发送（保序，同一会话帧序与入队序一致）。
 * drain 跑在 handler 的共享缓存线程池上，慢会话只占自己那一条 drain 线程，
 * 不阻塞其他会话的发送。入队即带截止时刻（入队时刻 + sendTimeoutMs）：</p>
 * <ul>
 *   <li>关键消息（开门/补货/模型/运维指令等非心跳下行）：调用方有界等待真实发送结果，
 *       {@code true} 仍表示「已发出」（与既有调用方语义一致：false→503+撤 tracker 登记）。
 *       队列满 / 排队或发送超时一律<b>不断言丢弃</b>，而是回调 handler 断开该会话触发设备
 *       重连并向调用方返回 false——静默丢开门指令会让 trade 以为已下发、只能等 watchdog。</li>
 *   <li>可丢消息（心跳 PONG）：队列满或排队过期直接丢弃并计数，不关闭会话；
 *       下一心跳自然再回 PONG。</li>
 *   <li>发送抛 IOException：回调 handler 沿用既有 failClosed 语义（摘登记+报离线+关连接）。</li>
 * </ul>
 *
 * <p>超时不保证设备未收到（帧可能已部分/全部刷出，与原阻塞发送抛 IOException 同类不确定性），
 * 断开会话后靠设备重连 + 回执/watchdog 对账，调用方不得把 false 解读为「确定未执行」。</p>
 */
final class SessionSendQueue {

    private static final Logger log = LoggerFactory.getLogger(SessionSendQueue.class);

    /** 发送异常/超时/可丢帧过期回调，由 handler 实现计数与 failClosed；回调不得反向阻塞队列。 */
    interface Callbacks {
        /** session.sendMessage 抛错（沿用既有 send-failed failClosed）。 */
        void onSendFailure();

        /** 关键消息排队或发送超过截止时刻（慢客户端，handler 应断开会话）。 */
        void onCriticalTimeout();

        /** 可丢消息（PONG）排队过期被丢弃。 */
        void onDroppableExpired();
    }

    private record Item(String json, boolean critical, long deadlineMs,
                        CompletableFuture<Boolean> result) {
    }

    private final WebSocketSession session;
    private final String identifier;
    private final long sendTimeoutMs;
    private final ExecutorService drainExecutor;
    private final ScheduledExecutorService watchdog;
    private final Callbacks callbacks;
    private final ArrayBlockingQueue<Item> queue;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicBoolean draining = new AtomicBoolean();
    private volatile Item inFlight;

    SessionSendQueue(WebSocketSession session, String identifier, int capacity, long sendTimeoutMs,
                     ExecutorService drainExecutor, ScheduledExecutorService watchdog,
                     Callbacks callbacks) {
        this.session = session;
        this.identifier = identifier;
        this.sendTimeoutMs = sendTimeoutMs;
        this.drainExecutor = drainExecutor;
        this.watchdog = watchdog;
        this.callbacks = callbacks;
        this.queue = new ArrayBlockingQueue<>(Math.max(1, capacity));
    }

    /**
     * 入队。返回结果 future；队列满或已关闭返回 {@code null}（满的处置由调用方按
     * critical 与否决定：关键消息断开会话、可丢消息计数丢弃）。
     */
    CompletableFuture<Boolean> offer(String json, boolean critical) {
        if (closed.get()) {
            return null;
        }
        Item item = new Item(json, critical,
                System.currentTimeMillis() + sendTimeoutMs, new CompletableFuture<>());
        if (!queue.offer(item)) {
            return null;
        }
        // offer/close 竞态（第16轮）：close 的 poll 可能发生在 offer 之前、
        // closed 检查之后，item 入队后无人 drain 也无人 complete，关键消息
        // 调用方只能等 backstop 超时。入队后复查：已关闭且能摘回则按关闭返回；
        // 摘不回说明 drain 已取走，由 sendOne 的 closed 检查收口。
        if (closed.get() && queue.remove(item)) {
            return null;
        }
        kickDrain();
        return item.result();
    }

    /** 关闭队列：待发与在途一律以 false 完成（幂等）；drain 线程在当前 sendMessage 返回后退出。 */
    void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        Item pending;
        while ((pending = queue.poll()) != null) {
            pending.result().complete(false);
        }
        Item current = inFlight;
        if (current != null) {
            current.result().complete(false);
        }
    }

    boolean isClosed() {
        return closed.get();
    }

    int pendingCount() {
        return queue.size();
    }

    private void kickDrain() {
        if (closed.get() || !draining.compareAndSet(false, true)) {
            return;
        }
        try {
            drainExecutor.execute(this::drainLoop);
        } catch (RejectedExecutionException e) {
            draining.set(false);
            log.warn("jiangyi ws send drain rejected identifier={}", identifier);
            close();
        }
    }

    private void drainLoop() {
        try {
            Item item;
            while (!closed.get() && (item = queue.poll()) != null) {
                if (!sendOne(item)) {
                    return;
                }
            }
        } finally {
            draining.set(false);
            // 入队与 drain 退出竞态：退出后仍有待发则重新拉起，避免帧滞留到下一入队。
            if (!closed.get() && !queue.isEmpty()) {
                kickDrain();
            }
        }
    }

    /** @return false 表示发送已失败/队列应停（handler 已 failClosed），drain 不再继续。 */
    private boolean sendOne(Item item) {
        if (closed.get()) {
            // drain 取走后、sendOne 前被 close：close 只 complete 队列内与 inFlight，
            // 本条两者皆不在，必须在此收口，否则调用方等 backstop 超时。
            item.result().complete(false);
            return false;
        }
        long now = System.currentTimeMillis();
        if (now > item.deadlineMs()) {
            item.result().complete(false);
            if (item.critical()) {
                callbacks.onCriticalTimeout();
            } else {
                callbacks.onDroppableExpired();
            }
            return !closed.get();
        }
        inFlight = item;
        ScheduledFuture<?> timeoutTask = watchdog.schedule(() -> {
            if (inFlight == item && item.result().complete(false)) {
                // sendMessage 仍阻塞中：断开慢客户端（close 试图打断阻塞写），
                // drain 线程为 daemon 且只属于本会话，不影响其他设备。
                callbacks.onCriticalTimeout();
            }
        }, Math.max(0L, item.deadlineMs() - now), TimeUnit.MILLISECONDS);
        try {
            session.sendMessage(new TextMessage(item.json()));
            item.result().complete(true);
            log.info("jiangyi ws downstream identifier={} payload={}", identifier, item.json());
            return true;
        } catch (IOException | RuntimeException e) {
            item.result().complete(false);
            if (!closed.get()) {
                log.error("jiangyi ws send failed identifier={}", identifier, e);
                callbacks.onSendFailure();
            }
            return false;
        } finally {
            timeoutTask.cancel(false);
            if (inFlight == item) {
                inFlight = null;
            }
        }
    }
}
