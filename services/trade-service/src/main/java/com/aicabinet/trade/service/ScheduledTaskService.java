package com.aicabinet.trade.service;

import com.aicabinet.common.dto.ScheduledTaskDto;
import com.aicabinet.common.dto.UpdateScheduledTaskMetaRequest;
import com.aicabinet.common.dto.UpsertScheduledTaskRequest;
import com.aicabinet.trade.domain.ScheduledTask;
import com.aicabinet.trade.mapper.ScheduledTaskMapper;
import com.xxl.job.core.context.XxlJobContext;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

/**
 * 定时任务管理：启停开关、分布式锁执行守卫、最近执行记录。
 * <p>所有写型定时任务通过 {@link #tryBegin}/{@link #finish} 包裹，保证集群下单实例执行，
 * 并在页面上可查看/启停/手动触发。</p>
 * <p>资金类等 {@link XxlJobManagedTasks}：开启 XXL-JOB 后内置 {@code @Scheduled} 自动让位，
 * 仅调度中心线程或 {@link #runAllowingBuiltin(Runnable)}（运营「立即执行」）可进入。</p>
 */
@Service
public class ScheduledTaskService {
    private static final Logger log = LoggerFactory.getLogger(ScheduledTaskService.class);
    private static final String SCHEDULED_TASK = "SCHEDULED_TASK";
    private static final String FAILURE_COUNTER = "aicabinet.scheduled.task.failures";


    private static final ThreadLocal<Boolean> ALLOW_BUILTIN = new ThreadLocal<>();
    /**
     * R19-B：当前线程的任务栈（非单值）。补跑器等场景会在外层任务体内嵌套触发子任务
     * （restart-catchup → finance-margin），单值 ThreadLocal 会被子任务覆盖、子任务 finish
     * 后又被清空，外层任务后续的 {@link #ensureLeaseHeld()} 从此静默失效。
     */
    /**
     * L-04：一次持锁执行的代际身份。generation 为进程内单调递增序号，永不复用——
     * 此前以线程 id 判代际，旧代 finish 被忽略后失锁标记残留，线程被池复用跑新一代时
     * 同 id 命中残留标记，新一代成功被误判 FAILED。
     */
    private record LeaseRun(String taskKey, long generation) {}

    private static final ThreadLocal<Deque<LeaseRun>> CURRENT_TASK_STACK = new ThreadLocal<>();

    private static Deque<LeaseRun> currentTaskStack() {
        Deque<LeaseRun> stack = CURRENT_TASK_STACK.get();
        if (stack == null) {
            stack = new ArrayDeque<>();
            CURRENT_TASK_STACK.set(stack);
        }
        return stack;
    }

    /** 当前线程最近一次 tryBegin 该任务的代际；未走 tryBegin（存量直调 finish）返回 null。 */
    private static Long currentGeneration(String taskKey) {
        Deque<LeaseRun> stack = CURRENT_TASK_STACK.get();
        if (stack == null) {
            return null;
        }
        for (LeaseRun run : stack) {
            if (run.taskKey().equals(taskKey)) {
                return run.generation();
            }
        }
        return null;
    }

    private static void popCurrentTask(String taskKey) {
        Deque<LeaseRun> stack = CURRENT_TASK_STACK.get();
        if (stack == null) {
            return;
        }
        // 栈顶为最近压入：同任务嵌套时先摘内层代际，外层代际保留。
        var it = stack.iterator();
        while (it.hasNext()) {
            if (it.next().taskKey().equals(taskKey)) {
                it.remove();
                break;
            }
        }
        if (stack.isEmpty()) {
            CURRENT_TASK_STACK.remove();
        }
    }

    /**
     * M19：本次 {@link #tryBegin} 返回 false 的原因（线程内）。
     * 调度入口（XXL handler）在 action 结束后读取，用于区分「跳过」与「执行成功」。
     */
    private static final ThreadLocal<String> LAST_SKIP_REASON = new ThreadLocal<>();

    private static final Pattern TASK_KEY_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9_-]{1,62}$");

    /**
     * 任务结果码（调度域专用，P3-72，2026-12-05）：{@code finish}/{@code markSkipped} 的 result 口径。
     * <p>🔴 与订单状态 {@link com.aicabinet.common.constants.CabinetConstants#ORDER_STATUS_FAILED} 是<b>两个域</b>——后者是
     * {@code cabinet_order.status} 的取值，碰巧同为 "FAILED" 才被错拿来当任务结果码用。
     * 任务结果码一旦要扩（如部分失败），订单状态域不会跟着走；调用方一律用本组常量。</p>
     */
    public static final String RESULT_SUCCESS = "SUCCESS";
    public static final String RESULT_FAILED = "FAILED";
    public static final String RESULT_SKIPPED = "SKIPPED";

    private final ScheduledTaskMapper taskRepository;
    private final ScheduledTaskRegistry registry;
    private final DistributedLockService lockService;
    private final AdminAuditService auditService;
    private final MeterRegistry meterRegistry;
    private final boolean xxlJobEnabled;

    public ScheduledTaskService(ScheduledTaskMapper taskRepository,
                                @Lazy ScheduledTaskRegistry registry,
                                DistributedLockService lockService,
                                AdminAuditService auditService,
                                MeterRegistry meterRegistry,
                                @Value("${aicabinet.xxljob.enabled:false}") boolean xxlJobEnabled) {
        this.taskRepository = taskRepository;
        this.registry = registry;
        this.lockService = lockService;
        this.auditService = auditService;
        this.meterRegistry = meterRegistry;
        this.xxlJobEnabled = xxlJobEnabled;
    }

    @Transactional(readOnly = true)
    public List<ScheduledTaskDto> listAll() {
        return taskRepository.findAllByOrderByTaskKeyAsc().stream()
                .map(this::toDto)
                .toList();
    }

    @Transactional(readOnly = true)
    public ScheduledTaskDto get(String taskKey) {
        return toDto(requireTask(taskKey));
    }

    /** 最近一次落库的执行结果（判成败用）。R19-8：XXL 侧不能只看 action 有没有抛异常。 */
    public record LastRun(String result, Instant lastRunAt) {}

    /**
     * R19-8（2026-11-12）：读最近一次执行结果。
     *
     * <p>背景：8 个任务体在 catch 里只 {@code finish(FAILED)} 后 return、**不重抛**，
     * 而 XXL handler 原先只看 {@code action().run()} 是否抛异常 ⇒ 调度台对这些任务恒绿，
     * {@code executor_fail_retry} 与告警全不生效。调用方必须用 {@code lastRunAt}
     * 判断这条结果是不是**本次**写的（任务体未调 finish 时不至于读到上一轮的 FAILED 误判）。
     */
    @Transactional(readOnly = true)
    public LastRun lastRun(String taskKey) {
        ScheduledTask row = taskRepository.selectById(taskKey);
        return row == null ? null : new LastRun(row.getLastResult(), row.getLastRunAt());
    }

    /** 新建自定义任务行（无代码 runner；仅作登记/启停，立即执行需后续注册）。 */
    @Transactional
    public ScheduledTaskDto create(Long operatorId, UpsertScheduledTaskRequest req) {
        if (req == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请求体不能为空");
        }
        String taskKey = normalizeTaskKey(req.taskKey());
        return runWithAdminTaskLock(taskKey, () -> doCreate(operatorId, taskKey, req));
    }

    private ScheduledTaskDto doCreate(Long operatorId, String taskKey, UpsertScheduledTaskRequest req) {
        if (taskRepository.selectById(taskKey) != null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "任务标识已存在: " + taskKey);
        }
        if (registry.get(taskKey).isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "任务标识与内置任务冲突: " + taskKey);
        }
        ScheduledTask row = new ScheduledTask();
        row.setTaskKey(taskKey);
        row.setTaskName(req.taskName().trim());
        row.setTaskGroup(normalizeGroup(req.taskGroup()));
        row.setScheduleDesc(blankToNull(req.scheduleDesc()));
        row.setEnabled(req.enabled() == null || Boolean.TRUE.equals(req.enabled()));
        row.setRemark(blankToNull(req.remark()));
        row.setUpdatedAt(Instant.now());
        taskRepository.save(row);
        auditService.appendLog(operatorId, "SCHEDULED_TASK_CREATE", SCHEDULED_TASK, taskKey, row.getTaskName());
        return toDto(row);
    }

    @Transactional
    public ScheduledTaskDto updateMeta(Long operatorId, String taskKey, UpdateScheduledTaskMetaRequest req) {
        if (req == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请求体不能为空");
        }
        return runWithAdminTaskLock(taskKey, () -> doUpdateMeta(operatorId, taskKey, req));
    }

    private ScheduledTaskDto doUpdateMeta(Long operatorId, String taskKey, UpdateScheduledTaskMetaRequest req) {
        ScheduledTask row = requireTaskForUpdate(taskKey);
        row.setTaskName(req.taskName().trim());
        row.setTaskGroup(normalizeGroup(req.taskGroup()));
        row.setScheduleDesc(blankToNull(req.scheduleDesc()));
        row.setRemark(blankToNull(req.remark()));
        // 刻意不刷 updatedAt：它是超期看护 NEVER_RUN 宽限的起点（无 enabled_at 列，
        // updatedAt 只在建行/启停状态真变/执行落痕时推进，见 ScheduledTask 字段注释）。
        // 改名/改说明/改备注若刷它，从未执行任务的宽限会被配置编辑无限续期、永不告警。
        taskRepository.save(row);
        // R13-MA-174：显式清列——updateById 跳 null，scheduleDesc/remark 清空后无法落库（M01 家族）。
        if (row.getScheduleDesc() == null) {
            taskRepository.update(null, Wrappers.<ScheduledTask>lambdaUpdate()
                    .eq(ScheduledTask::getTaskKey, taskKey)
                    .set(ScheduledTask::getScheduleDesc, null));
        }
        if (row.getRemark() == null) {
            taskRepository.update(null, Wrappers.<ScheduledTask>lambdaUpdate()
                    .eq(ScheduledTask::getTaskKey, taskKey)
                    .set(ScheduledTask::getRemark, null));
        }
        auditService.appendLog(operatorId, "SCHEDULED_TASK_UPDATE", SCHEDULED_TASK, taskKey, row.getTaskName());
        return toDto(row);
    }

    @Transactional
    public void delete(Long operatorId, String taskKey) {
        runWithAdminTaskLock(taskKey, () -> {
            doDelete(operatorId, taskKey);
            return null;
        });
    }

    private void doDelete(Long operatorId, String taskKey) {
        if (registry.get(taskKey).isPresent()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "内置任务不可删除，请停用");
        }
        ScheduledTask row = requireTaskForUpdate(taskKey);
        taskRepository.deleteById(taskKey);
        auditService.appendLog(operatorId, "SCHEDULED_TASK_DELETE", SCHEDULED_TASK, taskKey, row.getTaskName());
    }

    @Transactional(readOnly = true)
    public boolean isEnabled(String taskKey) {
        ScheduledTask row = taskRepository.selectById(taskKey);
        // 缺行=未注册/未种子化，fail-closed（此前缺行当启用，删行/漏种子任务照跑）。
        return row != null && Boolean.TRUE.equals(row.getEnabled());
    }

    @Transactional
    public ScheduledTaskDto setEnabled(Long operatorId, String taskKey, boolean enabled) {
        return runWithAdminTaskLock(taskKey, () -> doSetEnabled(operatorId, taskKey, enabled));
    }

    private ScheduledTaskDto doSetEnabled(Long operatorId, String taskKey, boolean enabled) {
        ScheduledTask row = requireTaskForUpdate(taskKey);
        // updatedAt 只在启停状态真变时推进：它是 NEVER_RUN 宽限起点（刚启用给首轮
        // 调度留宽限）；对已启用任务重复点「启用」若刷它，宽限会被反复续期掩盖停摆。
        if (!Boolean.valueOf(enabled).equals(row.getEnabled())) {
            row.setUpdatedAt(Instant.now());
        }
        row.setEnabled(enabled);
        taskRepository.save(row);
        auditService.appendLog(operatorId, enabled ? "SCHEDULED_TASK_ENABLE" : "SCHEDULED_TASK_DISABLE",
                SCHEDULED_TASK, taskKey, row.getTaskName());
        return toDto(row);
    }

    /** 更新任务备注（说明这个任务干嘛的），留审计。 */
    @Transactional
    public ScheduledTaskDto setRemark(Long operatorId, String taskKey, String remark) {
        return runWithAdminTaskLock(taskKey, () -> doSetRemark(operatorId, taskKey, remark));
    }

    private ScheduledTaskDto doSetRemark(Long operatorId, String taskKey, String remark) {
        ScheduledTask row = requireTaskForUpdate(taskKey);
        row.setRemark(blankToNull(remark));
        // 同 doUpdateMeta：备注编辑不刷 updatedAt，不得续期 NEVER_RUN 宽限。
        taskRepository.save(row);
        // R13-MA-174 兄弟路径（2026-11-12 核查补）：备注清空走同一"updateById 跳 null"陷阱。
        // doUpdateMeta 已带 wrapper，本端点（PUT /{taskKey}/remark）此前漏盖 ⇒ remark=null 清不掉旧值。
        if (row.getRemark() == null) {
            taskRepository.update(null, Wrappers.<ScheduledTask>lambdaUpdate()
                    .eq(ScheduledTask::getTaskKey, taskKey)
                    .set(ScheduledTask::getRemark, null));
        }
        auditService.appendLog(operatorId, "SCHEDULED_TASK_REMARK", SCHEDULED_TASK, taskKey, row.getTaskName());
        return toDto(row);
    }

    /**
     * 运营后台「立即执行」：即使任务已由 XXL 接管，也允许本进程跑一遍（仍走锁与执行记录）。
     */
    public void runAllowingBuiltin(Runnable action) {
        // R19-B：保存/恢复而非无条件 remove——嵌套调用（补跑器在外层强制执行内再触发子任务）
        // 时，内层 finally 不得把外层的放行标记清掉。
        Boolean previous = ALLOW_BUILTIN.get();
        ALLOW_BUILTIN.set(Boolean.TRUE);
        try {
            action.run();
        } finally {
            if (previous == null) {
                ALLOW_BUILTIN.remove();
            } else {
                ALLOW_BUILTIN.set(previous);
            }
        }
    }

    /** 执行守卫：任务启用检查 + 分布式锁；返回是否允许本次执行。 */
    public boolean tryBegin(String taskKey, long leaseSeconds) {
        if (shouldYieldToXxlJob(taskKey)) {
            recordSkip("builtin scheduler yields to xxl-job");
            return false;
        }
        ScheduledTask row = taskRepository.selectById(taskKey);
        if (row == null) {
            // 缺行 fail-closed：未种子化的任务不许照跑，先补 scheduled_task 种子。
            recordSkip("task not registered (missing scheduled_task row)");
            return false;
        }
        if (!Boolean.TRUE.equals(row.getEnabled())) {
            recordSkip("task disabled");
            return false;
        }
        if (!lockService.tryLock("job:" + taskKey, leaseSeconds, 0)) {
            recordSkip("lock busy");
            return false;
        }
        Long generation = null;
        boolean lockHeld = true;
        try {
            // R19-B：锁后复核启停开关。锁前检查与抢锁之间运营可能刚停用该任务
            // （紧急停用正是为了拦住下一轮），只查锁前会让被停用的任务照跑一整轮。
            ScheduledTask afterLock = taskRepository.selectById(taskKey);
            if (afterLock == null || !Boolean.TRUE.equals(afterLock.getEnabled())) {
                lockService.unlock("job:" + taskKey);
                lockHeld = false;
                recordSkip(afterLock == null
                        ? "task not registered (missing scheduled_task row)" : "task disabled");
                return false;
            }
            // 集群就绪 P-3：显式租约下 Redisson watchdog 不激活，任务体超过租约时
            // 第二实例能进临界区造成双跑——持锁后启动租约心跳按周期续租。
            // R18-6 配套：登记「执行中」标志（finish finally 移除），心跳续租前校验——
            // 防止 finish 已收尾而心跳句柄晚到/漏 cancel 时把锁继续钉在续租上限。
            leaseHolders.put(taskKey, Thread.currentThread());
            // L-04：每代分配单调递增 generation 作为代际身份（见 LeaseRun/leaseAborted），
            // 新一代 tryBegin 不得清掉上一代尚未 finish 的失锁标记——标记按代际区分，
            // 旧代迟到的 finish 自行清理，新一代不会误消费。
            generation = leaseGenerationSeq.incrementAndGet();
            leaseGenerations.put(taskKey, generation);
            currentTaskStack().push(new LeaseRun(taskKey, generation));
            startLeaseHeartbeat(taskKey, leaseSeconds, Thread.currentThread().getId(), generation);
            LAST_SKIP_REASON.remove();
            return true;
        } catch (RuntimeException e) {
            // 抢锁后任何登记/复核失败都必须回滚本次持锁状态；否则异常冒泡后
            // 没有 finish 入口，锁只能等租约到期，期间同任务在全集群被误判忙碌。
            if (generation != null) {
                leaseGenerations.remove(taskKey, generation);
                popCurrentTask(taskKey);
                leaseHolders.remove(taskKey, Thread.currentThread());
                cancelLeaseHeartbeat(taskKey);
            }
            if (lockHeld) {
                lockService.unlock("job:" + taskKey);
            }
            throw e;
        }
    }

    private static void recordSkip(String reason) {
        LAST_SKIP_REASON.set(reason);
    }

    /** M19：调度入口在 action 结束后调用，取走本次 tryBegin 跳过原因；未跳过返回 null。 */
    public String consumeLastTryBeginSkip() {
        String reason = LAST_SKIP_REASON.get();
        LAST_SKIP_REASON.remove();
        return reason;
    }

    /** 长任务每批副作用前调用：锁已丢失、被中断或任务被中途停用时立即停止，避免继续写入。 */
    public void ensureLeaseHeld() {
        Deque<LeaseRun> stack = CURRENT_TASK_STACK.get();
        LeaseRun top = stack == null ? null : stack.peek();
        if (top != null) {
            ensureLeaseHeld(top.taskKey());
        }
    }

    public void ensureLeaseHeld(String taskKey) {
        Thread current = Thread.currentThread();
        if (current.isInterrupted() || leaseHolders.get(taskKey) != current) {
            throw new IllegalStateException("scheduled task lease lost: " + taskKey);
        }
        // R19-B：运营中途停用必须能止住长批处理。停用此前只拦「下一轮 tryBegin」，
        // 已在跑的一轮会把整批做完（心跳续租下最长可达数十分钟），紧急停用形同虚设。
        // 节流复核：每批都查库太重，5 秒一次足够（停用生效延迟 ≤5 秒 + 当前批）。
        long nowMs = System.currentTimeMillis();
        Long lastCheck = lastEnabledCheckAt.get(taskKey);
        if (lastCheck == null || nowMs - lastCheck >= ENABLED_RECHECK_INTERVAL_MS) {
            lastEnabledCheckAt.put(taskKey, nowMs);
            ScheduledTask row = taskRepository.selectById(taskKey);
            if (row == null || !Boolean.TRUE.equals(row.getEnabled())) {
                throw new IllegalStateException(row == null
                        ? "scheduled task row missing during run: " + taskKey
                        : "scheduled task disabled during run: " + taskKey);
            }
        }
    }

    /** 存量直调形态（无代际上下文）：按当前登记代际记失锁标记。 */
    void stopLeaseAndInterrupt(String taskKey, long holderThreadId, String reason) {
        stopLeaseAndInterrupt(taskKey, holderThreadId, leaseGenerations.get(taskKey), reason);
    }

    void stopLeaseAndInterrupt(String taskKey, long holderThreadId, Long generation, String reason) {
        Long currentGeneration = leaseGenerations.get(taskKey);
        if (generation != null && currentGeneration != null
                && !generation.equals(currentGeneration)) {
            // L-04：旧代心跳晚到（新一代已接管）——不得中断新一代、不得给新一代
            // 记失锁标记、不得摘新一代心跳（无身份 cancel 会误摘）。整段忽略。
            log.warn("任务旧代心跳晚到终止锁，已忽略以免误伤新一代 task={} staleGeneration={} currentGeneration={} reason={}",
                    taskKey, generation, currentGeneration, reason);
            return;
        }
        Thread holder = leaseHolders.get(taskKey);
        if (holder != null && holder.getId() == holderThreadId) {
            holder.interrupt();
            leaseHolders.remove(taskKey, holder);
        }
        // MA-435：记下「本代失锁」，让 finish 把这一轮的结果标成不可信。
        // L-04：标记值是代际 generation 而非线程 id，线程复用跑新一代不误命中；
        // 无代际登记时（直调形态）分配新序号占位，finish 无上下文时一次性消费。
        leaseAborted.put(taskKey,
                generation != null ? generation : leaseGenerationSeq.incrementAndGet());
        cancelLeaseHeartbeat(taskKey);
        log.error("任务锁已终止 task={} reason={} —— 已中断持锁线程，防止继续产生副作用", taskKey, reason);
    }

    /**
     * M19：把「跳过」落库为执行记录（lastResult=SKIPPED），运营台可与「执行成功」区分。
     * <p>与 {@link #finish} 不同：不释放分布式锁——跳过场景锁可能正被其它实例持有。</p>
     *
     * <p><b>F1（收敛计划 2026-11-17）：跳过**不得**推进 {@code last_run_at}。</b>
     * 超期看护 {@link ScheduledTaskStaleMonitor} 的唯一判据就是 {@code last_run_at}，
     * 而 M19 之后「锁忙 / 让位给 XXL / 任务停用」都走本方法 —— 只要任务还在被调度，
     * 它就永远显示「刚刚执行过」。曾经真实发生的两次全量停摆（XXL 执行器注册 404、
     * 调度中心层漏部署）就是这种形态：内置调度每轮都 skip、{@code last_run_at} 一路刷新，
     * 看护 0 告警，直到人工发现业务数据不对。跳过≠执行，时间戳必须只由 {@link #finish} 推进。</p>
     *
     * <p>副作用是**期望的**：让位给 XXL 但调度中心从不派发 ⇒ last_run_at 冻住 ⇒ 看护按
     * OVERDUE 报出来；而另一实例真在跑时它会 finish 推进时间戳，多实例部署不会误报。
     * 停用（enabled=false）的任务看护本就跳过，不会因此刷出告警。</p>
     *
     * <p><b>P3-69（2026-12-05）：上一轮真实失败（FAILED）痕迹不得被「跳过」覆盖。</b>
     * 运维「立即执行」与定时触发重叠（或上一轮 FAILED 后手工重触）时，失败原因一旦被
     * SKIPPED 覆盖，调度台就只剩一条「跳过」，排障线索丢失。跳过只是「这轮没轮到我跑」，
     * 不代表上一轮的失败已被处理——FAILED 痕迹保留到下一次真实执行（{@link #finish}）为止。
     * XXL 调度侧配套：skip 分支读到上轮 FAILED 时上报 handleFail，不再 handleSuccess。</p>
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markSkipped(String taskKey, String message) {
        ScheduledTask row = taskRepository.findByIdForUpdate(taskKey).orElse(null);
        if (row == null) {
            return;
        }
        // P3-69：保留失败痕迹——SKIPPED 不覆盖 FAILED（last_run_at 本就不推进，见上）。
        if (RESULT_FAILED.equalsIgnoreCase(row.getLastResult())) {
            return;
        }
        row.setLastResult(RESULT_SKIPPED);
        row.setLastMessage(truncate(message, 500));
        row.setLastDurationMs(0L);
        // 不刷 updatedAt：它是 NEVER_RUN 宽限起点，跳过反复刷新会给从未执行的
        // 任务无限续期宽限（与 last_run_at 不推进同一口径）。
        taskRepository.save(row);
    }

    /** 记录执行结果并释放分布式锁（独立事务，外层异常回滚不影响记录）。
     *
     *  <p>R18-6（四端审计 2026-11-12）：cancel+unlock 必须 try/finally——此前裸顺序，
     *  save（REQUIRES_NEW 写库）一旦抛异常，cancel/unlock 被跳过，而心跳仍按 owner
     *  命中续租 ⇒ 锁在、任务不在，全集群静默跳过该任务至续租上限（约 6.6h）。</p>
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void finish(String taskKey, String result, String message, long startNanos) {
        // R19-B 代际守卫：失锁/超时被中断的旧代线程迟到 finish 时，新一代可能已抢到锁
        // 在跑。旧代无条件 remove 持锁标志 + cancel 心跳 + unlock，会把新一代的锁解掉
        // 并停掉它的续租，第三个实例随即进临界区与新一代双跑；其结果记录也会覆盖新一代。
        // 持锁标志是别的线程时，本次 finish 只摘自己的任务栈，其余一概不碰。
        Long myGeneration = currentGeneration(taskKey);
        Long currentGeneration = leaseGenerations.get(taskKey);
        Thread holder = leaseHolders.get(taskKey);
        boolean staleGeneration = myGeneration != null && currentGeneration != null
                && !myGeneration.equals(currentGeneration);
        if (staleGeneration || (holder != null && holder != Thread.currentThread())) {
            log.error("任务旧代迟到 finish，已忽略以免误解锁新一代 task={} holderThread={} currentThread={}",
                    taskKey, holder == null ? null : holder.getId(),
                    Thread.currentThread().getId());
            // L-04：旧代收尾清理自己的失锁标记（按代际精确摘除，不碰新一代标记），
            // 此前忽略分支不清理，标记残留到线程复用时误判新一代 FAILED。
            if (myGeneration != null) {
                leaseAborted.remove(taskKey, myGeneration);
            }
            popCurrentTask(taskKey);
            return;
        }
        // MA-435：本轮已判定失锁时，任务体仍可能带着「成功」回来 —— 强制改写为 FAILED，
        // 避免调度台显示一条两个实例都成功、实际却不可信的记录。
        String effectiveResult = result;
        String effectiveMessage = message;
        Long abortedGeneration = leaseAborted.get(taskKey);
        // L-04：只消费本代的失锁标记；无代际上下文的存量直调 finish 一次性消费占位标记。
        // 残留的旧代标记（旧代从未 finish）代际不等，不误判本代。
        if (abortedGeneration != null
                && (myGeneration == null || abortedGeneration.equals(myGeneration))
                && leaseAborted.remove(taskKey, abortedGeneration)) {
            effectiveResult = RESULT_FAILED;
            effectiveMessage = (message == null || message.isBlank())
                    ? "锁已丢失：本轮执行被中断，结果不可信"
                    : "锁已丢失：本轮结果不可信（原报：" + message + "）";
            log.error("任务在失锁后汇报结果，按不可信处理 task={} 原结果={} msg={}",
                    taskKey, result, effectiveMessage);
        }
        if (RESULT_FAILED.equalsIgnoreCase(effectiveResult) && meterRegistry != null) {
            meterRegistry.counter(FAILURE_COUNTER, "task_key", taskKey).increment();
        }
        try {
            ScheduledTask row = taskRepository.findByIdForUpdate(taskKey).orElse(null);
            if (row != null) {
                Instant now = Instant.now();
                row.setLastRunAt(now);
                row.setLastResult(effectiveResult);
                row.setLastMessage(truncate(defaultMessage(effectiveResult, effectiveMessage), 500));
                row.setLastDurationMs(Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L));
                row.setUpdatedAt(now);
                taskRepository.save(row);
            }
        } finally {
            // 先停心跳再解锁：解锁后 hash 已删、在途续租的 owner 校验必失败，此序无竞态窗口。
            leaseHolders.remove(taskKey, Thread.currentThread());
            // L-04：本代失锁标记随收尾清理；leaseGenerations 保留本代序号，
            // 使更旧代际迟到 finish 仍能被 staleGeneration 判出（下代 tryBegin 覆盖）。
            if (myGeneration != null) {
                leaseAborted.remove(taskKey, myGeneration);
            }
            popCurrentTask(taskKey);
            lastEnabledCheckAt.remove(taskKey);
            // R19-B：本轮已真实执行并收尾，内层子任务的 skip 痕迹不得冒充本轮结果
            // （XXL handler 靠 LAST_SKIP_REASON 区分跳过/成功，残留会把成功误报成跳过）。
            LAST_SKIP_REASON.remove();
            cancelLeaseHeartbeat(taskKey);
            lockService.unlock("job:" + taskKey);
        }
    }

    // ── 租约心跳（集群就绪 P-3）──

    /** 续租周期 = 租约 / 3；即使个别续租失败也有两次补救机会。 */
    private static final int HEARTBEAT_DIVISOR = 3;
    /**
     * 续租次数上限：防「任务线程挂死 + 心跳无限续租」把锁永久钉死、堵死实例级自愈。
     * F1（收敛计划 2026-11-17）由 120 收到 12：120 次 × 租约/3 ≈ 租约的 40 倍
     * （600s 租约 → 6.6h）意味着线程一旦卡死，**全集群 6.6 小时内都在 lock busy 里打转**，
     * 表现与「任务没接线」一模一样。12 次 × 租约/3 = 租约的 4 倍（600s → 约 40 分钟），
     * 对单轮最长的月结任务（租约 1800s → 约 2.5h）仍留足余量；
     * 真正需要更久的任务应当自行分段，而不是靠无限续租占着锁。
     */
    private static final int MAX_HEARTBEAT_RENEWALS = 12;

    private final Map<String, ScheduledFuture<?>> leaseHeartbeats = new ConcurrentHashMap<>();
    /** R18-6 配套 / F1：taskKey → 持锁执行线程。tryBegin 登记、finish finally 移除。
     *  心跳每轮校验「仍是同一线程 且 该线程仍存活」，任一不成立立即停租 ——
     *  线程已终止还给锁续租，等于替一个不存在的执行者把锁钉死。 */
    private final Map<String, Thread> leaseHolders = new ConcurrentHashMap<>();
    /**
     * MA-435（2026-12-05）：本代已被判定「锁丢失」的 taskKey。
     *
     * <p>背景：失锁处理已是「interrupt 持锁线程 + 停心跳」（{@link #stopLeaseAndInterrupt}），
     * 长任务在批间调用 {@link #ensureLeaseHeld()} 自停。但任务体若在**最后一个批间检查之后**
     * 才写完副作用（或不检查中断），调度入口仍会带着「成功」来 {@link #finish} ——
     * 台账上就成了「两个实例都成功」，与真正发生的事不符。
     *
     * <p>因此把「失锁」记为一次性的标记：{@code finish} 读到它时把结果强制改写为 FAILED
     * 并保留原文，让运维在调度台看到「这轮不可信」而不是一条假的 SUCCESS。
     * L-04：标记值是失锁代的 generation（单调递增、永不复用），只被该代自己的
     * finish 消费/清理；此前用线程 id，旧代标记残留会被复用同一线程的新一代误命中。
     */
    private final Map<String, Long> leaseAborted = new ConcurrentHashMap<>();
    /** L-04：代际序号源与 taskKey → 当前（最近）代际登记，finish/心跳判旧代用。 */
    private final AtomicLong leaseGenerationSeq = new AtomicLong();
    private final Map<String, Long> leaseGenerations = new ConcurrentHashMap<>();

    /** R19-B：ensureLeaseHeld 复核启停开关的节流表（taskKey 到上次复核毫秒）。 */
    private static final long ENABLED_RECHECK_INTERVAL_MS = 5_000L;
    private final Map<String, Long> lastEnabledCheckAt = new ConcurrentHashMap<>();

    /** 心跳续租的前置结论。抽成独立判据是为了能直接单测三种终止形态，
     *  而不是靠 sleep 等心跳线程跑一轮（那种测试必然不稳）。 */
    enum RenewalGuard {
        /** 仍是同一线程且存活 ⇒ 继续续租。 */
        CONTINUE,
        /** 执行中标志已消失或被新一代覆盖（finish 已收尾）⇒ 停。 */
        STOP_FLAG_GONE,
        /** 标志还在，但持锁线程已终止 ⇒ 停（F1：替死线程续租 = 把锁永久钉住）。 */
        STOP_THREAD_DEAD
    }

    static RenewalGuard inspectRenewalGuard(Thread holder, long holderThreadId) {
        if (holder == null || holder.getId() != holderThreadId) {
            return RenewalGuard.STOP_FLAG_GONE;
        }
        return holder.isAlive() ? RenewalGuard.CONTINUE : RenewalGuard.STOP_THREAD_DEAD;
    }

    private ScheduledExecutorService leaseHeartbeatExecutor;

    private synchronized ScheduledExecutorService heartbeatExecutor() {
        if (leaseHeartbeatExecutor == null) {
            leaseHeartbeatExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "scheduled-task-lease-heartbeat");
                t.setDaemon(true);
                return t;
            });
        }
        return leaseHeartbeatExecutor;
    }

    /** 任务体可能超过租约：持锁后按租约 1/3 周期续租；锁丢失/达到上限即停（留错误日志）。
     *
     *  <p>R18-7：renew 三态——LOST 才停，TRANSIENT（Redis 瞬断）保留心跳下周期再试；
     *  此前瞬断也返回 false ⇒ 一次抖动即永久停租。R18-8：取消只摘「自己这一代」的句柄
     *  （remove(key, future)），上一轮晚到的失败分支摘不掉新一代心跳。</p>
     */
    private void startLeaseHeartbeat(String taskKey, long leaseSeconds, long holderThreadId,
                                     long generation) {
        String lockKey = "job:" + taskKey;
        long period = Math.max(1, leaseSeconds / HEARTBEAT_DIVISOR);
        AtomicInteger renewals = new AtomicInteger();
        AtomicReference<ScheduledFuture<?>> selfRef = new AtomicReference<>();
        ScheduledFuture<?> future = heartbeatExecutor().scheduleAtFixedRate(() -> {
            try {
                // L-04：代际已被新一代覆盖时本心跳即旧代——即使持锁线程被复用为同一
                // 线程对象，线程判据也会误判 CONTINUE 给新一代续租/误报失锁。
                Long currentGeneration = leaseGenerations.get(taskKey);
                if (currentGeneration == null || currentGeneration != generation) {
                    ScheduledFuture<?> self = selfRef.get();
                    if (self != null) {
                        cancelLeaseHeartbeat(taskKey, self);
                    }
                    return;
                }
                Thread holder = leaseHolders.get(taskKey);
                RenewalGuard guard = inspectRenewalGuard(holder, holderThreadId);
                if (guard == RenewalGuard.STOP_FLAG_GONE) {
                    // R18-6 配套：执行中标志已被 finish finally 摘除（或被新一代覆盖）⇒ 本代已收尾，停
                    log.warn("任务锁心跳发现执行标志已消失（finish 已收尾或新一代接管）task={} —— 停止本代续租", taskKey);
                    ScheduledFuture<?> self = selfRef.get();
                    if (self != null) {
                        cancelLeaseHeartbeat(taskKey, self);
                    }
                    return;
                }
                if (guard == RenewalGuard.STOP_THREAD_DEAD) {
                    // F1：持锁线程已终止（被池强杀 / 线程泄漏后回收）⇒ 没人再需要这把锁。
                    // 不判这一条时，剩余续租次数会替一个死线程把锁继续钉住，全集群静默跳过该任务。
                    log.error("任务锁心跳发现持锁线程已终止 task={} threadId={} —— 立即停止续租，锁按租约过期后可被接管",
                            taskKey, holderThreadId);
                    ScheduledFuture<?> self = selfRef.get();
                    if (self != null) {
                        cancelLeaseHeartbeat(taskKey, self);
                    }
                    return;
                }
                DistributedLockService.RenewOutcome outcome =
                        lockService.renew(lockKey, leaseSeconds, holderThreadId);
                if (outcome == DistributedLockService.RenewOutcome.LOST) {
                    stopLeaseAndInterrupt(taskKey, holderThreadId, generation, "LOST");
                    return;
                }
                // TRANSIENT：锁状态未知（Redis 瞬断）——保留心跳，下一周期再试
            } catch (Throwable t) {
                log.warn("任务锁续租异常 task={}: {}", taskKey, t.toString());
            }
            if (renewals.incrementAndGet() >= MAX_HEARTBEAT_RENEWALS) {
                stopLeaseAndInterrupt(taskKey, holderThreadId, generation, "MAX_RENEWALS");
            }
        }, period, period, TimeUnit.SECONDS);
        selfRef.set(future);
        ScheduledFuture<?> prev = leaseHeartbeats.put(taskKey, future);
        if (prev != null) {
            prev.cancel(false);
        }
    }

    /** 无身份摘除（finish 收尾用：摘除当前登记的一代）。 */
    private void cancelLeaseHeartbeat(String taskKey) {
        ScheduledFuture<?> f = leaseHeartbeats.remove(taskKey);
        if (f != null) {
            f.cancel(false);
        }
    }

    /** R18-8：带身份摘除——只有 map 里登记的还是「自己这一代」才摘，上一轮晚到的失败分支摘不掉新一代。 */
    private void cancelLeaseHeartbeat(String taskKey, ScheduledFuture<?> mine) {
        if (leaseHeartbeats.remove(taskKey, mine)) {
            mine.cancel(false);
        }
    }

    @PreDestroy
    public void shutdownLeaseHeartbeat() {
        if (leaseHeartbeatExecutor != null) {
            leaseHeartbeatExecutor.shutdownNow();
        }
    }

    /** XXL 已接管且当前不是 XXL 线程 / 运营强制执行时，内置调度让位。 */
    boolean shouldYieldToXxlJob(String taskKey) {
        if (!xxlJobEnabled || !XxlJobManagedTasks.isManaged(taskKey)) {
            return false;
        }
        if (Boolean.TRUE.equals(ALLOW_BUILTIN.get())) {
            return false;
        }
        return !invokedByXxlJob();
    }

    private static boolean invokedByXxlJob() {
        try {
            return XxlJobContext.getXxlJobContext() != null;
        } catch (Exception ignored) {
            return false;
        }
    }

    /** 未传说明时的兜底；正常任务应写入本次处理条数/快照等结果。 */
    private static String defaultMessage(String result, String message) {
        if (message != null && !message.isBlank()) {
            return message.trim();
        }
        if (RESULT_FAILED.equals(result)) {
            return "执行失败";
        }
        if (RESULT_SKIPPED.equals(result)) {
            return "已跳过";
        }
        return "本次无处理";
    }

    private ScheduledTask requireTask(String taskKey) {
        ScheduledTask row = taskRepository.selectById(taskKey);
        if (row == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "任务不存在: " + taskKey);
        }
        return row;
    }

    private ScheduledTask requireTaskForUpdate(String taskKey) {
        return taskRepository.findByIdForUpdate(taskKey)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "任务不存在: " + taskKey));
    }

    static String scheduledTaskAdminLockKey(String taskKey) {
        return "scheduled-task:admin:" + taskKey;
    }

    private <T> T runWithAdminTaskLock(String taskKey, java.util.function.Supplier<T> action) {
        String key = scheduledTaskAdminLockKey(taskKey);
        if (!lockService.tryLock(key, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "定时任务配置处理中，请稍后重试");
        }
        try {
            return action.get();
        } finally {
            lockService.unlock(key);
        }
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static String normalizeTaskKey(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "任务标识不能为空");
        }
        String key = raw.trim().toLowerCase(Locale.ROOT);
        if (!TASK_KEY_PATTERN.matcher(key).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "任务标识须为小写字母开头，仅含字母数字_-，长度 2–63");
        }
        return key;
    }

    private static String normalizeGroup(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "任务分组不能为空");
        }
        String group = raw.trim().toUpperCase(Locale.ROOT);
        if (group.length() > 32) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "任务分组最长 32 字");
        }
        return group;
    }

    private static String blankToNull(String s) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    private ScheduledTaskDto toDto(ScheduledTask row) {
        return new ScheduledTaskDto(
                row.getTaskKey(),
                row.getTaskName(),
                row.getTaskGroup(),
                row.getScheduleDesc(),
                Boolean.TRUE.equals(row.getEnabled()),
                row.getLastRunAt(),
                row.getLastResult(),
                row.getLastMessage(),
                row.getLastDurationMs(),
                row.getRemark(),
                registry.get(row.getTaskKey()).isPresent());
    }
}
