package com.aicabinet.trade.service;

import com.aicabinet.common.dto.ReplenishmentStaffRowDto;
import com.aicabinet.common.util.PhoneMask;
import com.aicabinet.trade.domain.ReplenishmentTask;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.mapper.ReplenishmentTaskMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 补货员效率报表：任务量 / 完成率 / 平均耗时 / 日均任务。 */
@Service
public class ReplenishmentStaffReportService {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    // M-6：notes 现为标记首行 + 可选换行商户备注（selfInitiatedNotes），
    // 旧锚尾 $ 只认纯标记，带备注任务归属解析全灭——放行标记后换行尾巴。
    private static final java.util.regex.Pattern SELF_INITIATED_NOTES =
            java.util.regex.Pattern.compile(
                    "^self-initiated by user\\s+(\\d+)(?:\\R.*)?$", java.util.regex.Pattern.DOTALL);

    private final ReplenishmentTaskMapper taskRepository;
    private final UserInfoMapper userInfoRepository;

    public ReplenishmentStaffReportService(ReplenishmentTaskMapper taskRepository,
                                           UserInfoMapper userInfoRepository) {
        this.taskRepository = taskRepository;
        this.userInfoRepository = userInfoRepository;
    }

    @Transactional(readOnly = true)
    public List<ReplenishmentStaffRowDto> report(int days) {
        return report(days, null);
    }

    /**
     * @param deviceIds 数据范围（null=全局不限，空集=零范围）；域受限账号只聚合
     *                  范围内柜机的任务，不得读全平台补货员姓名/任务量（与理货台账同口径）
     */
    @Transactional(readOnly = true)
    public List<ReplenishmentStaffRowDto> report(int days, java.util.Collection<String> deviceIds) {
        int window = Math.min(Math.max(days, 1), 90);
        Instant since = LocalDate.now(ZONE).minusDays(window - 1L).atStartOfDay(ZONE).toInstant();
        Map<Long, StaffAgg> agg = aggregateStaffTasks(since, deviceIds);
        List<ReplenishmentStaffRowDto> out = new ArrayList<>();
        for (Map.Entry<Long, StaffAgg> e : agg.entrySet()) {
            out.add(toStaffRow(e.getKey(), e.getValue(), window));
        }
        out.sort(Comparator.comparingLong(ReplenishmentStaffRowDto::totalTasks).reversed());
        return out;
    }

    private Map<Long, StaffAgg> aggregateStaffTasks(Instant since,
                                                    java.util.Collection<String> deviceIds) {
        Map<Long, StaffAgg> agg = new LinkedHashMap<>();
        if (deviceIds != null && deviceIds.isEmpty()) {
            return agg;
        }
        for (ReplenishmentTask t : taskRepository.findByCreatedAtAfter(since)) {
            if (deviceIds != null && !deviceIds.contains(t.getDeviceId())) {
                continue;
            }
            Long operatorId = resolveOperatorId(t);
            if (operatorId == null) {
                continue;
            }
            recordTaskCreatedInWindow(agg.computeIfAbsent(operatorId, k -> new StaffAgg()), t);
        }
        // 窗口外创建、窗口内完成的任务计入完成量（补全边界）
        for (ReplenishmentTask t : taskRepository.findByCompletedAtAfter(since)) {
            if (deviceIds != null && !deviceIds.contains(t.getDeviceId())) {
                continue;
            }
            Long operatorId = resolveOperatorId(t);
            if (operatorId == null || !"COMPLETED".equalsIgnoreCase(t.getStatus())) {
                continue;
            }
            if (t.getCreatedAt() != null && t.getCreatedAt().isBefore(since)) {
                recordBoundaryCompleted(agg.computeIfAbsent(operatorId, k -> new StaffAgg()), t);
            }
        }
        return agg;
    }

    /**
     * MA-658：自助补货历史任务（如任务 1119）assignee_user_id 为空，但创建时 notes 固定写入
     * {@code self-initiated by user <userId>}（M-6 后可带换行商户备注）；按操作人兜底归属，新任务则由 selfInitiateTask 直接写 assignee。
     */
    static Long resolveOperatorId(ReplenishmentTask task) {
        if (task == null) {
            return null;
        }
        if (task.getAssigneeUserId() != null) {
            return task.getAssigneeUserId();
        }
        String notes = task.getNotes();
        if (notes == null) {
            return null;
        }
        java.util.regex.Matcher m = SELF_INITIATED_NOTES.matcher(notes.trim());
        if (!m.matches()) {
            return null;
        }
        try {
            return Long.parseLong(m.group(1));
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static void recordTaskCreatedInWindow(StaffAgg agg, ReplenishmentTask task) {
        agg.totalTasks++;
        if ("COMPLETED".equalsIgnoreCase(task.getStatus())) {
            agg.completedTasks++;
            recordDuration(agg, task);
        } else if ("CANCELLED".equalsIgnoreCase(task.getStatus())) {
            agg.cancelledTasks++;
        }
    }

    private static void recordBoundaryCompleted(StaffAgg agg, ReplenishmentTask task) {
        agg.totalTasks++;
        agg.completedTasks++;
        recordDuration(agg, task);
    }

    /**
     * 耗时样本（秒）：开始（签到优先、否则创建）与完成时刻齐全且完成不早于开始才计入。
     * 原先用 toMinutes() 截断，1 分钟内完成的任务全记 0 分，平均耗时假 0；
     * 开始时刻缺失（存量数据）也不得硬算/抛错，该任务不进样本，无样本时平均为 null 显暂无。
     */
    private static void recordDuration(StaffAgg agg, ReplenishmentTask task) {
        Instant start = startTime(task);
        Instant completed = task.getCompletedAt();
        if (start == null || completed == null || completed.isBefore(start)) {
            return;
        }
        agg.durationSeconds.add(Duration.between(start, completed).getSeconds());
    }

    private ReplenishmentStaffRowDto toStaffRow(Long userId, StaffAgg agg, int window) {
        // 待办只算未终态：已取消不是待办（完成率分母口径未动，待拍板）
        long open = Math.max(0, agg.totalTasks - agg.completedTasks - agg.cancelledTasks);
        double completionRate = agg.totalTasks > 0 ? (double) agg.completedTasks / agg.totalTasks : 0.0;
        // 无耗时样本（无完成任务/时刻不全）平均为 null，前端显暂无，不假报 0
        Double avgMinutes = agg.durationSeconds.isEmpty()
                ? null
                : agg.durationSeconds.stream().mapToDouble(Long::doubleValue).average().orElse(0.0) / 60.0;
        double avgDaily = agg.totalTasks / (double) window;
        UserInfo user = userInfoRepository.findById(userId).orElse(null);
        return new ReplenishmentStaffRowDto(
                userId,
                user != null ? user.getName() : null,
                // 手机号一律脱敏下发（与异常中心同口径，超管也不明文；前端/CSV 再兜底脱敏）
                user != null ? PhoneMask.mask(user.getPhoneNumber()) : null,
                agg.totalTasks,
                agg.completedTasks,
                completionRate,
                avgMinutes,
                open,
                Math.round(avgDaily * 100.0) / 100.0
        );
    }

    private static Instant startTime(ReplenishmentTask t) {
        return t.getCheckInAt() != null ? t.getCheckInAt() : t.getCreatedAt();
    }

    private static final class StaffAgg {
        long totalTasks;
        long completedTasks;
        long cancelledTasks;
        final List<Long> durationSeconds = new ArrayList<>();
    }
}
