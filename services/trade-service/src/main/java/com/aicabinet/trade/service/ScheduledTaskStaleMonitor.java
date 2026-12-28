package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.ScheduledTask;
import com.aicabinet.trade.mapper.ScheduledTaskMapper;
import com.aicabinet.trade.support.ScheduleZones;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.lang.management.ManagementFactory;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

/**
 * 托管任务「超期看护」：以业务表 {@code scheduled_task.last_run_at} 为准，检测
 * {@link XxlJobManagedTasks#KEYS} 里的任务是否仍在按时执行。
 *
 * <p><b>为什么必须有这一层。</b>开启 {@code aicabinet.xxljob.enabled} 后，清单内任务的
 * 内置 {@code @Scheduled} 会经 {@link ScheduledTaskService#tryBegin} <b>无条件让位</b>给调度中心
 * —— 让位条件里只判「开关开 + key 在清单」，<b>不校验调度中心是否可达、执行器是否已注册</b>。
 * 于是任意一次配置漂移（如 {@code XXL_JOB_ADMIN_ADDRESSES} 多带路径前缀）都会让两边同时失效：
 * 任务永久停跑，{@code last_run_at} 只是停止推进，<b>没有报错、没有告警、测试也覆盖不到</b>。</p>
 *
 * <p><b>判据只取 {@code last_run_at}，不看调度台。</b>{@code xxl_job_info.trigger_status=1} 与
 * 每分钟刷新的 {@code trigger_last_time} 在故障期间看起来完全正常（见审计 §18）。</p>
 *
 * <p>命中超期时三路可见：① 运营「异常列表」写入一条 {@code SCHEDULED_TASK_STALE} 系统级异常
 * （恢复后自动关闭）；② 经 {@link OpsAlertDispatcher} 推送钉钉/企微/Webhook；③ 暴露
 * {@code aicabinet_scheduled_task_silence_seconds} / {@code ..._stale_count} 供 Prometheus 告警。</p>
 *
 * <p><b>停机不算超期。</b>判据起点取 {@code max(last_run_at, 进程启动时刻)}：进程没活着的那段时间里
 * 任务本来就不可能执行，把这段静默算作「超期」等于每次重启/开机都误报一次（本机开发环境每天关机，
 * 高频任务阈值只有 20~45 分钟，必中）。豁免的是「停机期」而不是「任务」：进程恢复后仍超过阈值的
 * 静默照报。</p>
 *
 * <p><b>能力边界（必须知道）。</b>看护与被看护的任务同进程，<b>看不到本进程整体消失</b> —— 进程不在时
 * 它也没了。所以它只能治「进程活着但任务不触发」（上一轮 11 个任务成功率 0% 且零告警就是这种），
 * 治不了「进程整个没了」：那种情况要等进程回来才说话（迟到但有用），或交给进程外的探针
 * （如 Prometheus {@code up{job="trade-service"} == 0}）。宿主休眠/待机同理不被豁免 ——
 * 挂起期间时钟推进但 {@code serviceStart} 不变，会被判超期。</p>
 */
@Service
public class ScheduledTaskStaleMonitor {

    /** R4-E6：Spring 常驻任务（不进 XXL KEYS，注册表有行）同样纳入超期看护扫描。 */
    static final java.util.List<String> SPRING_RESIDENT_TASK_KEYS =
            java.util.List.of(
                    "session-failed-hold-clear",
                    "refund-query",
                    "refund-retry",
                    "notification-outbox-retry",
                    // WA-027：日报失败当日补跑（09:40 错峰），与主跑 merchant-daily-report 同等需要看护
                    "merchant-daily-report-retry",
                    "settlement-bill",
                    // 2026-12-02：分账冲回欠账重放——WA-060/061 转人工欠账的唯一自动消化点，
                    // 停跑 = 冲回欠账永久挂账且零告警（形态同 charge-pending-reconcile F1）
                    "split-reversal-replay",
                    // R5-E2：config 开关在任务体内，tryBegin/finish 照走（留痕刷新），收编安全
                    "auto-replenish-task",
                    "sms-delivery-probe",
                    // F1（收敛计划 2026-11-17）：charge-pending-reconcile 有注册行（V492）、有阈值
                    // （ScheduleZones:129 = 10 分钟）、也真的在跑，却**不在这张表也不在 XXL KEYS** ⇒
                    // 看护扫不到它。它是「渠道已扣款、本地仍 PENDING」的唯一自动收口点，停跑等于
                    // 资金差异无人收敛且零告警。漏登记形态与上面几个不同：不是没建，是**建好了没进名单**。
                    "charge-pending-reconcile",
                    // CB-104 终态补偿：停跑 = 回写失败的单永久留在 LOCKED 并重复进拣货清单
                    "prep-order-completion-sweep",
                    // N-001：过期批次自动报废 + 超期下架告警（默认停用；开启后停跑须可见）
                    "expiry-auto-writeoff",
                    // 2026-12-17：重启补跑器本身——补回 XXL 执行器未注册窗口漏掉的日/月任务，
                    // 它停跑等于漏跑无人补；不进 XXL KEYS（否则与被测任务同生共死）
                    "restart-catchup",
                    // 2026-12-24 落码自审 A3：15 秒设备事件 outbox，同 notification-outbox-retry
                    // 先例留 Spring 常驻（fixedDelay 退避语义，XXL 秒级 cron 会扎堆派发）
                    "device-event-outbox-retry",
                    // V639：破窗延迟生效扫描停跑 = 破窗单永不生效且无人知，必须看护
                    "config-break-glass-apply");

    static java.util.List<String> watchedKeys() {
        java.util.List<String> keys = new ArrayList<>(XxlJobManagedTasks.KEYS);
        keys.addAll(SPRING_RESIDENT_TASK_KEYS);
        keys.sort(null);
        return keys;
    }
    private static final Logger log = LoggerFactory.getLogger(ScheduledTaskStaleMonitor.class);

    static final String TASK_KEY = "scheduled-task-stale-monitor";
    /** 告警类型；沿用 ops_exception 的 type 语义。 */
    public static final String ALERT_TYPE = "SCHEDULED_TASK_STALE";
    /** 系统级异常没有设备/会话/订单引用，去重键落到 GLOBAL（见 OpsExceptionService#first）。 */
    private static final String GLOBAL_BUSINESS_KEY = "GLOBAL";
    /** 邮件里的时间省略年份与秒：告警看的是"几点、静默多久"，不需要精确到秒的时间戳。 */
    private static final DateTimeFormatter SHORT_TIME_FMT =
            DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.of("Asia/Shanghai"));

    /** 超期原因。 */
    enum Reason {
        /** 注册表/托管清单里有这个任务，但运营台没有登记行 —— 连执行记录都无处落。 */
        MISSING_ROW("运营台无登记行"),
        /** 有登记行但没有任何执行记录（从未跑过，或登记行是刚补的 —— 措辞按"记录"说，不臆断事实）。 */
        NEVER_RUN("无执行记录"),
        OVERDUE("超过最大静默时长"),
        /** 在托管清单里，却没有登记进执行注册表 —— 调度中心会派发，但执行器只能回 handleFail。 */
        NOT_REGISTERED("执行器未注册");

        private final String text;

        Reason(String text) {
            this.text = text;
        }

        String text() {
            return text;
        }
    }

    record StaleTask(String taskKey, String taskName, Reason reason, Instant lastRunAt,
                     Duration silence, Duration maxSilence, boolean afterRestart) {
    }

    /**
     * 本进程启动时刻。早于它的静默不能用「任务没跑」解释 —— 那时进程根本不在。
     * 取 JVM 启动时间：容器/宿主重启会同步推进它，正是停机豁免需要的语义。
     *
     * <p>非 final 且包内可见：单测需要构造「刚重启（uptime &lt; 阈值）」与「已运行很久」两种场景，
     * 而 JVM 启动时间是进程级事实，无法注入。生产代码只读不写。</p>
     */
    volatile Instant serviceStart;

    private final ScheduledTaskMapper taskRepository;
    private final ScheduledTaskService taskService;
    private final OpsAlertDispatcher alertDispatcher;
    private final OpsExceptionService exceptionService;
    /**
     * 用 {@link ObjectProvider} 而非直接注入：{@link ScheduledTaskRegistry} 的构造器里
     * 反向依赖本类（把 {@link #check} 登记成任务），直接注入会形成构造器循环依赖 ——
     * Spring Boot 2.6+ 默认禁止循环引用，直接注入会让整个服务起不来。
     */
    private final ObjectProvider<ScheduledTaskRegistry> registryProvider;
    private final boolean enabled;
    private final Duration realertInterval;

    /** 每个托管任务的静默秒数（-1 = 无记录），随每次巡检刷新，供 Prometheus 抓取。 */
    private final Map<String, AtomicLong> silenceSeconds = new LinkedHashMap<>();
    private final AtomicLong staleCount = new AtomicLong();

    private volatile String lastAlertFingerprint;
    private volatile Instant lastAlertAt = Instant.EPOCH;

    public ScheduledTaskStaleMonitor(ScheduledTaskMapper taskRepository,
                                     ScheduledTaskService taskService,
                                     OpsAlertDispatcher alertDispatcher,
                                     OpsExceptionService exceptionService,
                                     ObjectProvider<ScheduledTaskRegistry> registryProvider,
                                     MeterRegistry meterRegistry,
                                     @Value("${aicabinet.scheduled-task.stale-monitor-enabled:true}")
                                     boolean enabled,
                                     @Value("${aicabinet.scheduled-task.stale-monitor-realert-minutes:360}")
                                     long realertMinutes) {
        this.taskRepository = taskRepository;
        this.taskService = taskService;
        this.alertDispatcher = alertDispatcher;
        this.exceptionService = exceptionService;
        this.registryProvider = registryProvider;
        this.enabled = enabled;
        this.realertInterval = Duration.ofMinutes(Math.max(1, realertMinutes));
        this.serviceStart = Instant.ofEpochMilli(ManagementFactory.getRuntimeMXBean().getStartTime());
        for (String key : watchedKeys()) {
            AtomicLong holder = new AtomicLong(-1);
            silenceSeconds.put(key, holder);
            Gauge.builder("aicabinet.scheduled.task.silence.seconds", holder, AtomicLong::doubleValue)
                    .description("托管任务距最近一次执行的秒数（-1 = 无执行记录；已扣除进程停机期）")
                    .tag("task", key)
                    .register(meterRegistry);
        }
        Gauge.builder("aicabinet.scheduled.task.stale.count", staleCount, AtomicLong::doubleValue)
                .description("最近一次巡检判定为超期未执行的托管任务数")
                .register(meterRegistry);
    }

    @Scheduled(fixedDelayString = "${aicabinet.scheduled-task.stale-monitor-interval-ms:300000}")
    public void check() {
        if (!enabled) {
            return;
        }
        long start = System.nanoTime();
        if (!taskService.tryBegin(TASK_KEY, 600)) {
            return;
        }
        boolean failed = false;
        String summary = "未巡检";
        try {
            List<StaleTask> stale = scan(Instant.now());
            staleCount.set(stale.size());
            summary = stale.isEmpty()
                    ? "看护任务 " + watchedKeys().size() + " 个均按时执行"
                    : "超期 " + stale.size() + " 个：" + stale.stream()
                            .map(StaleTask::taskKey).collect(Collectors.joining("、"));
if (stale.isEmpty()) {
                exceptionService.resolveSystem(ALERT_TYPE, GLOBAL_BUSINESS_KEY, "看护任务已恢复按时执行");
            } else {
                onStale(stale);
            }
            // 告警渠道体检：全空时把「告警发不出去」变成运营台可见的一条 WARN 异常（只写站内、不外发）。
            // 放在看护里顺带跑，是为了不额外新增 @Scheduled 入口（H38：未登记的 @Scheduled 执行记录会被丢弃）。
            try {
                if (alertChannelGuard != null) {
                    alertChannelGuard.evaluate();
                }
            } catch (Exception e) {
                log.warn("alert channel guard failed: {}", e.getMessage());
            }
        } catch (Exception e) {
            failed = true;
            log.error("scheduled task stale monitor failed", e);
            taskService.finish(TASK_KEY, "FAILED", e.getMessage(), start);
            throw e;
        } finally {
            if (!failed) {
                taskService.finish(TASK_KEY, "SUCCESS", summary, start);
            }
        }
    }

/**
     * 告警渠道体检（可选注入）：单测直接 {@code new} 本类时不参与，避免污染既有断言。
     *
     * <p>为什么不放在构造函数：本类的单测按位置参数构造，多一个参数会连带改一堆测试；
     * setter 注入 + {@code required=false} 既保持 Spring 侧可用，也不影响既有用例。</p>
     */
    private AlertChannelGuard alertChannelGuard;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAlertChannelGuard(AlertChannelGuard alertChannelGuard) {
        this.alertChannelGuard = alertChannelGuard;
    }

    /** 只读巡检，便于单测直接断言（不触发告警与指标刷新）。 */
    List<StaleTask> scan(Instant now) {
        return scan(now, serviceStart);
    }

    /**
     * 只读巡检。{@code serviceStart} 显式传入，便于单测构造停机/重启场景。
     *
     * <p>判据起点 = {@code max(lastRunAt, serviceStart)}。{@code NEVER_RUN} 也给一个阈值宽限期：
     * 刚重启时任何任务都还没有「本次启动后」的执行记录，立刻报超期没有信息量。</p>
     */
    List<StaleTask> scan(Instant now, Instant serviceStart) {
        List<StaleTask> stale = new ArrayList<>();
        int exemptedByRestart = 0;
        ScheduledTaskRegistry registry = registryProvider.getIfAvailable();
        List<String> keys = watchedKeys();
        Map<String, ScheduledTask> rowsByKey = keys.isEmpty()
                ? Map.of()
                : taskRepository.selectBatchIds(keys).stream()
                        .collect(Collectors.toMap(ScheduledTask::getTaskKey, r -> r, (a, b) -> a));
        for (String key : keys) {
            Duration maxSilence = ScheduleZones.MAX_SILENCE_BY_TASK.get(key);
            if (maxSilence == null) {
                // 阈值缺失属静态契约漂移，由 scripts/check-xxl-job-wiring.mjs 拦截；此处保守跳过，
                // 但静默 gauge 必须清掉旧值，不得留着上一轮的超期秒数误导 Prometheus。
                setSilence(key, -1);
                continue;
            }
            // 条件装配关闭的任务（如 aicabinet.fee-bill.auto-generate-enabled=false 时 OpsFeeBillJob
            // 不建 bean）不进 registry —— 那是运维有意配置的「不跑」，不是停摆，豁免之。
            // 不豁免的话：XXL 每月派发一次 handleFail("任务未注册")，看护再按 OVERDUE 误报一次，
            // 让「关掉一个开关」变成两处持续噪音。
            if (registry != null) {
                if (registry.isConditionallyAbsent(key)) {
                    setSilence(key, -1);
                    continue;
                }
                // 豁免名单之外仍查不到 descriptor = 真·漏注册（KEYS / 具名 handler / seed 三处都在，
                // 却没登记进执行注册表）。这正是「托管了但接不到」的同族缺陷，必须报出来，
                // 否则看护的豁免会把它一起静音。
                if (registry.get(key).isEmpty()) {
                    setSilence(key, -1);
                    stale.add(new StaleTask(key, key, Reason.NOT_REGISTERED, null, null, maxSilence, false));
                    continue;
                }
            }
            ScheduledTask row = rowsByKey.get(key);
            if (row == null) {
                setSilence(key, -1);
                // 标题/正文用注册表中文名，勿把英文 key 当任务名外露（key 仍在正文括号内）
                String displayName = registry == null ? key
                        : registry.get(key).map(ScheduledTaskRegistry.TaskDescriptor::name).orElse(key);
                stale.add(new StaleTask(key, displayName, Reason.MISSING_ROW, null, null, maxSilence, false));
                continue;
            }
            if (!Boolean.TRUE.equals(row.getEnabled())) {
                setSilence(key, -1);
                continue;
            }
            Instant lastRunAt = row.getLastRunAt();
            if (lastRunAt == null) {
                setSilence(key, -1);
                // 无执行记录：给一个阈值宽限期，让本次启动后的首次调度有机会发生。
                // 宽限起点还须含「刚种子/刚启用」：默认停用任务被运营启用时进程早已运行很久，
                // 只看 serviceStart 会在首轮调度前恒报 NEVER_RUN（日任务可挂近一天）。
                // updatedAt 在 lastRunAt 为空时可信：markSkipped 不再刷新它（跳过≠执行），
                // 配置编辑/重复启用也不刷，它只在建行/启停真变时推进（见 ScheduledTask
                // 字段注释），故此处可作「刚种子/刚启用」起点；种子迁移 ON CONFLICT DO
                // NOTHING 不动既有行，配置订正迁移亦不得顺手 updated_at = NOW()。
                // 此前仅 lastResult 为空才采信：刚启用任务首轮被跳过（锁忙/让位）后
                // lastResult=SKIPPED，宽限即失效、首轮调度前就误报 NEVER_RUN。
                Instant graceStart = serviceStart;
                if (row.getUpdatedAt() != null && row.getUpdatedAt().isAfter(graceStart)) {
                    graceStart = row.getUpdatedAt();
                }
                if (Duration.between(graceStart, now).compareTo(maxSilence) > 0) {
                    stale.add(new StaleTask(key, row.getTaskName(), Reason.NEVER_RUN, null, null,
                            maxSilence, false));
                }
                continue;
            }
            boolean afterRestart = lastRunAt.isBefore(serviceStart);
            if (afterRestart) {
                exemptedByRestart++;
            }
            // 停机期不算任务失职：起点取「最近执行」与「进程启动」中较晚者。
            Instant reference = afterRestart ? serviceStart : lastRunAt;
            Duration silence = Duration.between(reference, now);
            setSilence(key, Math.max(0, silence.getSeconds()));
            if (silence.compareTo(maxSilence) > 0) {
                stale.add(new StaleTask(key, row.getTaskName(), Reason.OVERDUE, lastRunAt, silence,
                        maxSilence, afterRestart));
            }
        }
        if (exemptedByRestart > 0) {
            log.info("静默起算点被进程启动时刻截断（停机豁免）count={} serviceStart={}",
                    exemptedByRestart, serviceStart);
        }
        stale.sort(Comparator.comparing(StaleTask::taskKey));
        return stale;
    }

    private void setSilence(String key, long seconds) {
        AtomicLong holder = silenceSeconds.get(key);
        if (holder != null) {
            holder.set(seconds);
        }
    }

    private void onStale(List<StaleTask> stale) {
        // 指纹含原因：同一任务 NEVER_RUN→OVERDUE 恶化时须重新告警，不得被 6h 节流吞掉
        String fingerprint = stale.stream()
                .map(t -> t.taskKey() + ':' + t.reason())
                .collect(Collectors.joining(","));
        log.warn("scheduled task stale detected count={} tasks={}", stale.size(), fingerprint);
        exceptionService.report(ALERT_TYPE, "CRITICAL",
                new OpsExceptionService.ExceptionReport.ExceptionRefs(null, null, null, null),
                titleOf(stale), detailOf(stale));
        Instant now = Instant.now();
        boolean newSet = !fingerprint.equals(lastAlertFingerprint);
        if (!newSet && Duration.between(lastAlertAt, now).compareTo(realertInterval) < 0) {
            return;
        }
        // 2026-11-19：extra 不再重复列 staleTasks（正文已逐条列出），只留数量；
        // 判据说明也移进正文一处，避免同一封邮件里出现多份重复信息。
        // 全部渠道投递失败时不记节流时间，下一轮巡检立即重试，不得静默 6 小时。
        boolean delivered = alertDispatcher.trySend(ALERT_TYPE, "定时任务未按时执行",
                detailOf(stale) + "\n判据：scheduled_task.last_run_at（不看调度台状态）",
                Map.of("count", stale.size()));
        if (delivered) {
            lastAlertFingerprint = fingerprint;
            lastAlertAt = now;
        } else {
            log.error("scheduled task stale alert delivery failed count={}", stale.size());
        }
    }

    /** 异常标题列任务名（只报个数时运营须点开详情才知哪两个停摆）；超 5 个截断，明细在正文。 */
    static String titleOf(List<StaleTask> stale) {
        String names = stale.stream().limit(5).map(StaleTask::taskName)
                .collect(Collectors.joining("、"));
        if (stale.size() > 5) {
            names += " 等";
        }
        return "定时任务未按时执行（" + stale.size() + " 个）：" + names;
    }

    private static String detailOf(List<StaleTask> stale) {
        // 2026-11-19：邮件正文排版优化——旧格式每个任务一整行长句、8 个堆一起很难读。
        // 改为「序号. 中文名（技术 key）」+ 缩进行列原因/上次执行/静默时长；
        // 时间省略年份与秒（告警看的是"几点静默多久"，不是精确到秒的时间戳）。
        StringBuilder sb = new StringBuilder("超期 ").append(stale.size()).append(" 个任务：");
        int i = 0;
        for (StaleTask t : stale) {
            sb.append('\n').append(++i).append(". ").append(t.taskName())
                    .append("（").append(t.taskKey()).append("）")
                    .append('\n').append("   原因：").append(t.reason().text());
            if (t.lastRunAt() == null) {
                sb.append(" · 阈值 ").append(t.maxSilence().toMinutes()).append(" 分钟");
            } else if (t.afterRestart()) {
                sb.append(" · 上次执行 ").append(SHORT_TIME_FMT.format(t.lastRunAt()))
                        .append("（早于本次启动）· 本次已静默 ")
                        .append(t.silence().toMinutes()).append(" 分钟 · 阈值 ")
                        .append(t.maxSilence().toMinutes()).append(" 分钟");
            } else {
                sb.append(" · 上次执行 ").append(SHORT_TIME_FMT.format(t.lastRunAt()))
                        .append(" · 已静默 ").append(t.silence().toMinutes()).append(" 分钟");
            }
        }
        return sb.toString();
    }
}
