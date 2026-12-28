package com.aicabinet.trade.service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * V621：沉睡召回对照组骨架——10% 哈希对照组 + 30 天冷却，接入 UserRecallService 发送路径。
 *
 * <p>分流：userId 稳定哈希（Knuth 乘法哈希取模 100，&lt;10 为 CONTROL）。同一用户跨批次恒同组，
 * 保证对照组不被后续批次「污染」发券，实验可比。CONTROL 只落 recall_target 记录不发券不通知；
 * TREATMENT 且 30 天内已被召回发过券（recall_target ISSUED）者 SKIPPED_COOLDOWN 不发。
 * 批次与目标与发券同事务：plan/markIssued 自带 @Transactional（REQUIRED），
 * 经 UserRecallService.recall 调用时加入其事务，独立调用时亦原子落批，失败整体回滚不留半批。
 */
@Service
public class RecallExperimentService {

    public static final int CONTROL_PERCENT = 10;
    public static final int COOLDOWN_DAYS = 30;

    private final JdbcTemplate jdbc;

    public RecallExperimentService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 稳定分流：同一 userId 恒同组。 */
    static boolean isControl(long userId) {
        long h = (userId * 2654435761L) >>> 16;
        return Math.floorMod(h, 100) < CONTROL_PERCENT;
    }

    public record RecallPlan(long batchId, List<Long> treatmentUserIds,
                             int controlCount, int cooldownSkippedCount) {}

    /**
     * 建批次并分流落目标行。返回真正可发的 TREATMENT 名单；对照/冷却只记录。
     * 目标行先以 ISSUED 预记治疗组，发券后由 {@link #markIssued} 回填 coupon_id；
     * 事务回滚时整批消失，不会把未发成的记成已发。
     */
    @Transactional
    public RecallPlan plan(Long operatorId, String requestId, Long couponDefId,
                           Integer dormantDays, List<Long> targets) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbc.update(con -> {
            var ps = con.prepareStatement("""
                    INSERT INTO recall_batch (operator_id, coupon_def_id, request_id, dormant_days,
                                              target_count)
                    VALUES (?, ?, ?, ?, ?)
                    """, new String[]{"batch_id"});
            ps.setObject(1, operatorId);
            ps.setObject(2, couponDefId);
            ps.setString(3, requestId);
            ps.setObject(4, dormantDays);
            ps.setInt(5, targets.size());
            return ps;
        }, keyHolder);
        Number key = keyHolder.getKey();
        long batchId = key == null ? 0L : key.longValue();

        Instant cooldownSince = Instant.now().minus(COOLDOWN_DAYS, ChronoUnit.DAYS);
        List<Long> treatment = new ArrayList<>();
        int control = 0;
        int cooldown = 0;
        for (Long userId : targets) {
            if (userId == null) {
                continue;
            }
            if (isControl(userId)) {
                insertTarget(batchId, userId, "CONTROL", "CONTROL_HELD");
                control++;
            } else if (recentlyIssued(userId, cooldownSince)) {
                insertTarget(batchId, userId, "TREATMENT", "SKIPPED_COOLDOWN");
                cooldown++;
            } else {
                insertTarget(batchId, userId, "TREATMENT", "ISSUED");
                treatment.add(userId);
            }
        }
        jdbc.update("""
                UPDATE recall_batch SET treatment_count = ?, control_count = ?,
                       cooldown_skipped_count = ? WHERE batch_id = ?
                """, treatment.size(), control, cooldown, batchId);
        return new RecallPlan(batchId, treatment, control, cooldown);
    }

    private boolean recentlyIssued(Long userId, Instant since) {
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM recall_target
                WHERE user_id = ? AND status = 'ISSUED' AND created_at >= ?
                """, Integer.class, userId, java.sql.Timestamp.from(since));
        return count != null && count > 0;
    }

    private void insertTarget(long batchId, Long userId, String groupType, String status) {
        jdbc.update("INSERT INTO recall_target (batch_id, user_id, group_type, status) VALUES (?, ?, ?, ?)",
                batchId, userId, groupType, status);
    }

    /** 发券后回填 coupon_id（按发券顺序与治疗组名单对齐，batchIssue 顺序即输入顺序）。 */
    @Transactional
    public void markIssued(long batchId, List<Long> treatmentUserIds, List<Long> couponIds,
                           List<Long> notifiedUserIds) {
        for (int i = 0; i < treatmentUserIds.size() && i < couponIds.size(); i++) {
            jdbc.update("UPDATE recall_target SET coupon_id = ? WHERE batch_id = ? AND user_id = ?",
                    couponIds.get(i), batchId, treatmentUserIds.get(i));
        }
        // 通知成功者回填 notified_at（原 notifiedCount 入参被直接丢弃，该列恒空）
        if (notifiedUserIds != null) {
            for (Long userId : notifiedUserIds) {
                jdbc.update("UPDATE recall_target SET notified_at = NOW()"
                        + " WHERE batch_id = ? AND user_id = ?", batchId, userId);
            }
        }
        // issued_count 按实际发出的券数，不按治疗组人数冒充
        jdbc.update("UPDATE recall_batch SET issued_count = ? WHERE batch_id = ?",
                couponIds.size(), batchId);
    }

    /** 批次汇总（治疗/对照人数、发券、冷却跳过）供效果对照读面。 */
    @Transactional(readOnly = true)
    public Map<String, Object> batchSummary(long batchId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT batch_id, coupon_def_id, dormant_days, target_count, treatment_count,"
                        + " control_count, cooldown_skipped_count, issued_count, created_at"
                        + " FROM recall_batch WHERE batch_id = ?", batchId);
        if (rows.isEmpty()) {
            // 不存在与空批次分开：原返回 {} 200，调用方会把查无此批读成全 0
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.NOT_FOUND, "召回批次不存在");
        }
        return rows.get(0); // 不外泄 operator_id / request_id 幂等键
    }
}
