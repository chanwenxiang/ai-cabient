package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.FinanceMarginDailyLock;
import com.aicabinet.trade.mapper.FinanceMarginDailyLockMapper;
import com.aicabinet.trade.support.ScheduleZones;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDate;
import java.util.List;

/**
 * 重启补跑器（2026-12-17）：补回「XXL-JOB 重启窗口内因执行器未注册而触发失败」的一次性任务。
 *
 * <p><b>为什么需要。</b>开启 XXL 托管后，业务任务的 {@code @Scheduled} 经
 * {@link ScheduledTaskService#tryBegin} 无条件让位；容器重启时执行器注册线程异步，
 * 窗口内调度中心触发会得到「执行器地址为空 → Address Router Fail」（实测 2026-12-17 1242 条）。
 * 高频任务（秒/分钟级）由下个自然周期覆盖，无需补跑；<b>日/月级一次性任务</b>错过一次要等
 * 24h/一个月，必须补。</p>
 *
 * <p><b>判据取业务状态，不取失败痕迹。</b>与 {@code merchant-daily-report-retry} 同原则：
 * 看业务表「该业务日是否已产生结果」，而不是看 xxl_job_log 有没有失败记录或
 * scheduled_task.last_result——后者在主跑根本没派发时是空的，会报「无事可补」假装成功。
 * 已跑过则跳过，保证幂等；主跑与补跑重复触发都不会产生第二次副作用。</p>
 *
 * <p><b>Spring 常驻，刻意不进 {@link XxlJobManagedTasks#KEYS}。</b>它是「检测 XXL 漏跑」的
 * 兜底，若也交给 XXL 会与被补跑任务同生共死。纳入 {@link ScheduledTaskStaleMonitor} 看护
 * （SPRING_RESIDENT_TASK_KEYS），自己停跑也能被发现。</p>
 *
 * <p><b>补跑走既有幂等业务方法 + runAllowingBuiltin。</b>不新造写入路径：子任务仍走自己的
 * tryBegin/finish（锁+执行记录），只由 {@code runAllowingBuiltin} 临时绕过「让位给 XXL」的
 * 判断，使 Spring 侧主动补跑能真正执行。</p>
 */
@Component
public class RestartCatchupJob {
    private static final Logger log = LoggerFactory.getLogger(RestartCatchupJob.class);
    public static final String TASK_KEY = "restart-catchup";

    private final ScheduledTaskService taskService;
    private final ScheduledTaskRegistry registry;
    private final FinanceMarginDailyLockMapper marginLockMapper;
    private final long startupDelayMs;

    public RestartCatchupJob(ScheduledTaskService taskService,
                             ScheduledTaskRegistry registry,
                             FinanceMarginDailyLockMapper marginLockMapper,
                             @Value("${aicabinet.restart-catchup.startup-delay-ms:60000}") long startupDelayMs) {
        this.taskService = taskService;
        this.registry = registry;
        this.marginLockMapper = marginLockMapper;
        this.startupDelayMs = Math.max(0, startupDelayMs);
    }

    /** 启动时延迟一次：等服务完全就绪（注册/依赖），避开与正常启动流程竞争。 */
    @EventListener(ApplicationReadyEvent.class)
    public void onStartup() {
        if (startupDelayMs == 0) {
            runOnce();
            return;
        }
        Thread t = new Thread(() -> {
            try {
                Thread.sleep(startupDelayMs);
                runOnce();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                log.info("restart catchup skipped: interrupted during startup delay");
            }
        }, "restart-catchup-startup");
        t.setDaemon(true);
        t.start();
    }

    /**
     * 每天中午补扫一次，覆盖非重启原因的漏跑；与启动补跑共用同一幂等判据。
     * <p>tryBegin/finish 直接写在本方法体内（不抽到 runOnce）——check-scheduled-task-watched
     * 的 R1 静态解析只认 {@code @Scheduled} 方法体内的 tryBegin 字面量，不追方法调用。</p>
     */
    @Scheduled(cron = "0 0 12 * * *", zone = "${aicabinet.schedule.zone:Asia/Shanghai}")
    public void scheduledCatchup() {
        long start = System.nanoTime();
        if (!taskService.tryBegin(TASK_KEY, 600)) {
            return;
        }
        boolean failed = false;
        String summary = "无需补跑";
        try {
            int caughtUp = catchupFinanceMargin();
            summary = caughtUp == 0 ? "无需补跑" : "补跑 " + caughtUp + " 个任务";
        } catch (Exception e) {
            failed = true;
            taskService.finish(TASK_KEY, "FAILED", e.getMessage(), start);
            log.warn("restart catchup failed", e);
        } finally {
            if (!failed) {
                taskService.finish(TASK_KEY, "SUCCESS", summary, start);
            }
        }
    }

    /** 供启动 listener、运营台「立即执行」与单测直接调用的入口（复用与 scheduledCatchup 相同的守卫）。 */
    public void runOnce() {
        scheduledCatchup();
    }

    /**
     * 补跑「昨日毛利固化」：业务判据＝finance_margin_daily_lock 是否有昨日行。
     * 有则跳过（主跑已执行，幂等）；无则用既有 action 补跑（自带 tryBegin/finish）。
     *
     * @return 1 = 本次补跑了一个任务；0 = 无需补跑
     * @throws IllegalStateException 判据说漏跑、已调用 action，但业务表仍无昨日固化行（任务被停用/执行失败）
     */
    int catchupFinanceMargin() {
        String key = "finance-margin";
        LocalDate yesterday = LocalDate.now(ScheduleZones.ZONE).minusDays(1);
        FinanceMarginDailyLock existing = marginLockMapper.selectById(yesterday);
        if (existing != null) {
            log.info("restart catchup: {} 业务日 {} 已固化，跳过", key, yesterday);
            return 0;
        }
        ScheduledTaskRegistry.TaskDescriptor descriptor = registry.get(key)
                .orElseThrow(() -> new IllegalStateException("补跑任务未注册: " + key));
        // 绕过「让位给 XXL」判断，仍走 action 自身的 tryBegin/finish 与业务幂等。
        // 🔴 必须传 descriptor.action()（getter 返回的 Runnable），不能写 descriptor::action——
        // 后者是「调用 getter」的方法引用，run() 时只取到 action 却不执行它，造成假补跑。
        taskService.runAllowingBuiltin(descriptor.action());
        // 以业务表落库结果为准：任务被后台停用或执行失败时 action 会静默返回，不能凭「调用了 action」报补跑成功。
        FinanceMarginDailyLock after = marginLockMapper.selectById(yesterday);
        if (after == null) {
            String message = "补跑任务 " + key + " 在业务日 " + yesterday
                    + " 仍未产生固化结果（任务可能被停用或执行失败）";
            log.warn("restart catchup: {}", message);
            // 不能返回 0：0 在 scheduledCatchup 表示「无需补跑」，会把失败谎报成 SUCCESS
            throw new IllegalStateException(message);
        }
        log.info("restart catchup: {} 业务日 {} 已补跑", key, yesterday);
        return 1;
    }

    /** 保留：供后续任务扩展时读取阈值/看护语义（当前仅 finance-margin 试点）。 */
    static Duration defaultLease() {
        return Duration.ofMinutes(10);
    }
}
