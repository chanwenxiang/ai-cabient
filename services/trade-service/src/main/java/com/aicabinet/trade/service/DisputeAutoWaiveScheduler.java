package com.aicabinet.trade.service;

import com.aicabinet.common.dto.ResolveDisputeResultDto;
import com.aicabinet.trade.config.DisputeAutoWaiveProperties;
import com.aicabinet.trade.domain.DisputeTicket;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.mapper.DisputeTicketMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * P3-4 争议超时自动免单（docs/P3_4_DISPUTE_AUTO_WAIVE_DESIGN.md）。
 *
 * <p>门控（设计稿 §3，全部满足才免单）：OPEN + 超时来源（reason 前缀「识别超时」）+
 * 未认领（assignee 为空）+ 创建早于阈值（默认 72h）；护栏：总开关默认 OFF（参数配置页
 * {@code dispute.auto_waive.enabled} 优先，env 兜底）、单轮上限、单用户滚动窗口上限
 * （历史按 operator_note='AUTO_WAIVE' 统计）。
 * 资金事实：超时单从未扣款且预授权已释放（C09），WAIVE 对未扣款单返 0——零资金移动纯结案。</p>
 */
@Service
public class DisputeAutoWaiveScheduler {
    private static final Logger log = LoggerFactory.getLogger(DisputeAutoWaiveScheduler.class);
    private static final String TASK_KEY = "dispute-auto-waive";
    private static final String AUTO_WAIVE_NOTE = "AUTO_WAIVE";
    private static final int SCAN_BATCH = 200;

    private final DisputeAutoWaiveProperties properties;
    private final SystemConfigService systemConfigService;
    private final DisputeTicketMapper disputeRepository;
    private final DisputeService disputeService;
    private final ShoppingSessionMapper sessionRepository;
    private final JdbcTemplate jdbcTemplate;
    private final OpsAlertDispatcher alertDispatcher;
    private final ScheduledTaskService taskService;

    public DisputeAutoWaiveScheduler(DisputeAutoWaiveProperties properties,
                                     SystemConfigService systemConfigService,
                                     DisputeTicketMapper disputeRepository,
                                     DisputeService disputeService,
                                     ShoppingSessionMapper sessionRepository,
                                     JdbcTemplate jdbcTemplate,
                                     OpsAlertDispatcher alertDispatcher,
                                     ScheduledTaskService taskService) {
        this.properties = properties;
        this.systemConfigService = systemConfigService;
        this.disputeRepository = disputeRepository;
        this.disputeService = disputeService;
        this.sessionRepository = sessionRepository;
        this.jdbcTemplate = jdbcTemplate;
        this.alertDispatcher = alertDispatcher;
        this.taskService = taskService;
    }

    /**
     * 总开关取值优先级：参数配置页（{@code dispute.auto_waive.enabled}）&gt; 环境变量
     * {@code AICABINET_DISPUTE_AUTO_WAIVE_ENABLED}（后者只作库里没有该键时的兜底默认）。
     *
     * <p>🔴 这把闸的语义是「跑但不放钱」：关掉后每轮仍扫描，台账里照常记候选单数，
     * 事后能回答「这段时间本会免掉几单」。要整轮不跑（连扫描和留痕都不要），
     * 用「系统 → 定时任务」里 {@code dispute-auto-waive} 那条的开关（另一把闸，权限 ops:task:edit）。</p>
     */
    boolean waiveEnabled() {
        return systemConfigService.getBoolean(
                SystemConfigService.DISPUTE_AUTO_WAIVE_ENABLED, properties.enabled());
    }

    @Scheduled(fixedRate = 900_000)
    public void autoWaive() {
        long start = System.nanoTime();
        if (!taskService.tryBegin(TASK_KEY, 600)) {
            return;
        }
        boolean failed = false;
        boolean finished = false;
        String summary = "争议自动免单未启用";
        try {
            if (!waiveEnabled()) {
                summary = properties.enabled()
                        ? "争议自动免单已由参数配置关闭（本轮不扫描、不免单）"
                        : "争议自动免单未启用（env 兜底关闭）";
                return;
            }
            RunOutcome outcome = runOnce();
            summary = outcome.summary();
            // R19-B：逐单失败此前只进 summary 文案、任务仍记 SUCCESS，XXL 重试与失败告警全不触发。
            failed = outcome.failures() > 0;
        } catch (Exception e) {
            failed = true;
            finished = true;
            taskService.finish(TASK_KEY, "FAILED", e.getMessage(), start);
            throw e;
        } finally {
            if (!finished) {
                taskService.finish(TASK_KEY, failed ? "FAILED" : "SUCCESS", summary, start);
            }
        }
    }

    private record RunOutcome(String summary, int failures) {}

    /** 单轮扫描：summary 供台账/告警，failures 决定任务结果是否记 FAILED。 */
    private RunOutcome runOnce() {
        // P3-4 调参后台可调（系统配置页，即时生效）；properties 仅作兜底默认。
        // R19-B：hours/窗口是上限型资金闸，读侧走 getPositiveLimit——存量脏值 0/负数
        // 此前经 getInt 直达 cutoff，hours=0 等于全部候选立即免单。
        int hours = systemConfigService.getPositiveLimit(
                SystemConfigService.DISPUTE_AUTO_WAIVE_HOURS, properties.hours());
        int maxPerRound = Math.min(systemConfigService.getInt(
                SystemConfigService.DISPUTE_AUTO_WAIVE_MAX_PER_ROUND, properties.maxPerRound()), SCAN_BATCH);
        int perUserMax = systemConfigService.getInt(
                SystemConfigService.DISPUTE_AUTO_WAIVE_PER_USER_MAX, properties.perUserMax());
        int perUserWindowDays = systemConfigService.getPositiveLimit(
                SystemConfigService.DISPUTE_AUTO_WAIVE_PER_USER_WINDOW_DAYS, properties.perUserWindowDays());
        Instant cutoff = Instant.now().minus(hours, ChronoUnit.HOURS);
        List<DisputeTicket> candidates =
                disputeRepository.findOpenTimeoutUnclaimedCreatedBefore(cutoff, SCAN_BATCH);
        if (candidates.isEmpty()) {
            return new RunOutcome("候选 0 张", 0);
        }
        int waived = 0;
        int skippedAbuse = 0;
        int failures = 0;
        Map<Long, Integer> perUserThisRound = new HashMap<>();
        for (DisputeTicket ticket : candidates) {
            if (waived >= maxPerRound) {
                break;
            }
            // R19-B：resolve/防薅查询也在逐单隔离内，毒丸工单不得堵住整批候选。
            try {
                Long userId = resolveUserId(ticket);
                if (userId != null && autoWaiveCountInWindow(userId, perUserWindowDays)
                        + perUserThisRound.getOrDefault(userId, 0) >= perUserMax) {
                    skippedAbuse++;
                    continue;
                }
                ResolveDisputeResultDto result = disputeService.autoWaiveTicket(ticket.getTicketId());
                if (result != null) {
                    waived++;
                    if (userId != null) {
                        perUserThisRound.merge(userId, 1, Integer::sum);
                    }
                }
            } catch (Exception e) {
                failures++;
                log.error("争议自动免单失败 ticket={}", ticket.getTicketId(), e);
            }
        }
        String summary = "候选 " + candidates.size() + "，免单 " + waived
                + "，防薅跳过 " + skippedAbuse + "，失败 " + failures;
        if (waived > 0 || skippedAbuse > 0) {
            try {
                alertDispatcher.send("DISPUTE", "争议超时自动免单", summary);
            } catch (Exception e) {
                log.error("争议自动免单告警发送失败", e);
            }
        }
        return new RunOutcome(summary, failures);
    }

    private Long resolveUserId(DisputeTicket ticket) {
        return sessionRepository.findById(ticket.getSessionId())
                .map(ShoppingSession::getUserId)
                .orElse(null);
    }

    /** 滚动窗口内该用户已被自动免单的历史张数（operator_note 标记）。 */
    private int autoWaiveCountInWindow(Long userId, int perUserWindowDays) {
        Instant since = Instant.now().minus(perUserWindowDays, ChronoUnit.DAYS);
        Integer count = jdbcTemplate.query(
                "SELECT COUNT(*) FROM dispute_ticket t "
                        + "JOIN shopping_session s ON s.session_id = t.session_id "
                        + "WHERE s.user_id = ? AND t.operator_note = ? AND t.status = 'RESOLVED' "
                        + "AND t.resolved_at > ?",
                rs -> rs.next() ? rs.getInt(1) : 0,
                userId, AUTO_WAIVE_NOTE, java.sql.Timestamp.from(since));
        return count != null ? count : 0;
    }
}
