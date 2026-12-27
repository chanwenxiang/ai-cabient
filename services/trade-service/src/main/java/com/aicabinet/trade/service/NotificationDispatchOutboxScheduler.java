package com.aicabinet.trade.service;

import com.aicabinet.common.dto.NotificationDispatchMessage;
import com.aicabinet.trade.domain.NotificationDispatchOutbox;
import com.aicabinet.trade.mapper.NotificationDispatchOutboxMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class NotificationDispatchOutboxScheduler {

    private static final Logger log = LoggerFactory.getLogger(NotificationDispatchOutboxScheduler.class);
    private static final String TASK_KEY = "notification-outbox-retry";

    private final NotificationDispatchOutboxService outboxService;
    private final ScheduledTaskService taskService;
    private final NotificationDispatchOutboxMapper outboxRepository;
    private final ObjectMapper objectMapper;
    private final OpsExceptionService opsExceptionService;

    public NotificationDispatchOutboxScheduler(NotificationDispatchOutboxService outboxService,
                                               ScheduledTaskService taskService,
                                               NotificationDispatchOutboxMapper outboxRepository,
                                               ObjectMapper objectMapper,
                                               OpsExceptionService opsExceptionService) {
        this.outboxService = outboxService;
        this.taskService = taskService;
        this.outboxRepository = outboxRepository;
        this.objectMapper = objectMapper;
        this.opsExceptionService = opsExceptionService;
    }

    @Scheduled(fixedDelayString = "${aicabinet.notify.outbox-retry-delay-ms:60000}")
    public void retry() {
        long start = System.nanoTime();
        if (!taskService.tryBegin(TASK_KEY, 300)) {
            return;
        }
        boolean failed = false;
        boolean finished = false;
        String summary = "通知重试队列无待办";
        try {
            int sent = outboxService.dispatchDue();
            summary = sent == 0 ? "通知重试队列无待办" : "通知重试队列发送 " + sent + " 条";
            int[] deadOutcome = reportNewlyDead();
            if (deadOutcome[0] > 0) {
                summary = summary + "；DEAD 转运营待办 " + deadOutcome[0] + " 条";
            }
            // R19-B：DEAD 扫报失败此前只打日志、任务恒 SUCCESS——死信无人知晓正是本扫报要防的。
            if (deadOutcome[1] > 0) {
                summary = summary + "；DEAD 扫报失败 " + deadOutcome[1] + " 条";
                failed = true;
            }
        } catch (Exception e) {
            failed = true;
            finished = true;
            taskService.finish(TASK_KEY, "FAILED", e.getMessage(), start);
            log.error("notification outbox retry failed", e);
        } finally {
            if (!finished) {
                taskService.finish(TASK_KEY, failed ? "FAILED" : "SUCCESS", summary, start);
            }
        }
    }

    /**
     * DEAD 兜底（2026-12-14）：重试到上限的通知此前只 {@code log.error} 一行就沉底——
     * 既没有站内兜底，也没有运营待办/告警，账面上"处理过了"。
     *
     * <p>生产实证（outbox id=25）：支付宝新号没有手机号 ⇒ 短信渠道必然不可达 ⇒ 9 次重试后
     * DEAD，一笔 ¥3 催缴静默失败、无人知道。这不是偶发：只要用户无手机号就会重现，
     * 而按"两端都要上线"的口径这类用户只会变多。
     *
     * <p>这里把尚未提醒过的 DEAD 行落成运营异常卡点（{@code ops_exception}，异常台可见、带 SLA），
     * 让催收/客服有人工入口。是否已提醒由持久化标记 {@code dead_alerted_at} 决定（V573）：
     * 上报成功才 CAS 打标，失败不打标 ⇒ 下一轮重试（至少一次）；原先的 15 分钟时间窗口在调度
     * 被阻塞或重启跨过窗口时会永久漏报。重复上报由 {@code OpsExceptionService} 按
     * {@code type:dedupScope} 的 OPEN 卡去重；R19-B 起扫报失败计数冒泡，任务记 FAILED。
     *
     * @return [本次新报出的条数, 失败条数]
     */
    private int[] reportNewlyDead() {
        int reported = 0;
        int failures = 0;
        List<NotificationDispatchOutbox> dead;
        try {
            dead = outboxRepository.findUnalertedDead();
        } catch (Exception e) {
            log.warn("notification outbox DEAD sweep query failed", e);
            return new int[]{0, 1};
        }
        for (NotificationDispatchOutbox row : dead) {
            try {
                NotificationDispatchMessage message = readMessage(row);
                // 🔴 refs 只带 userId：ops_exception 的 order_id/session_id/device_id 都有真实
                // 外键，而 payload 的 bizId 在不同模板下可能是提现单/争议单等非本表主键，
                // 直接借位会 FK 违例（V215/V217）。订单号放 detail 文本里够运营定位。
                Long userId = message == null ? null : message.userId();
                String template = message == null ? "(payload 不可解析)" : message.templateCode();
                String biz = message == null ? "-" : message.bizType() + "/" + message.bizId();
                opsExceptionService.report(
                        "NOTIFICATION_DEAD",
                        "HIGH",
                        new OpsExceptionService.ExceptionReport.ExceptionRefs(null, null, null, userId),
                        "notification-outbox:" + row.getId(),
                        "通知重试达上限转 DEAD（用户未收到）",
                        "outbox id=" + row.getId() + " 模板=" + template + " 业务=" + biz
                                + " 重试=" + row.getRetryCount() + " 次"
                                + "；最后错误=" + row.getLastError()
                                + "。外部渠道已不可达（常见：用户无手机号 / 未授权订阅消息），"
                                + "本条内容用户**完全没收到**，请从运营台人工联系用户处置；"
                                + "勿直接改行状态掩盖（重放前先确认渠道已可用）");
                // 上报成功才打标（V573）：失败不打标 ⇒ 下一轮重扫重试（至少一次）；打标本身失败
                // 只记日志，下一轮重报会被 ops_exception 的 OPEN 卡去重兜住
                try {
                    outboxRepository.markDeadAlerted(row.getId());
                } catch (Exception markEx) {
                    failures++;
                    log.warn("notification outbox DEAD mark alerted failed id={}", row.getId(), markEx);
                }
                reported++;
            } catch (Exception e) {
                failures++;
                log.warn("notification outbox DEAD report failed id={}", row.getId(), e);
            }
        }
        return new int[]{reported, failures};
    }

    private NotificationDispatchMessage readMessage(NotificationDispatchOutbox row) {
        try {
            return objectMapper.readValue(row.getPayloadJson(), NotificationDispatchMessage.class);
        } catch (Exception e) {
            log.warn("notification outbox payload unparsable id={}", row.getId(), e);
            return null;
        }
    }
}
