package com.aicabinet.trade.service;

import com.aicabinet.common.dto.AdminAuditLogDto;
import com.aicabinet.common.dto.AdminAuditSensitiveSummaryDto;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.common.util.PhoneMask;
import com.aicabinet.trade.domain.AdminAuditLog;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.mapper.AdminAuditLogMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.support.AuditPiiMask;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 运营审计日志只读查询（原 AdminDashboardService 审计簇）。
 * Pass 3F PR-A：从神类拆出，门面仍可委托本类。
 */
@Service
public class OpsAuditQueryService {

    private final PermissionService permissionService;
    private final AdminAuditLogMapper auditLogRepository;
    private final UserInfoMapper userInfoRepository;
    private final JdbcTemplate jdbc;

    public OpsAuditQueryService(PermissionService permissionService,
                                AdminAuditLogMapper auditLogRepository,
                                UserInfoMapper userInfoRepository,
                                JdbcTemplate jdbc) {
        this.permissionService = permissionService;
        this.auditLogRepository = auditLogRepository;
        this.userInfoRepository = userInfoRepository;
        this.jdbc = jdbc;
    }

    public PageResult<AdminAuditLogDto> listAuditLogs(Long operatorId, int page, int size, boolean logIdAsc) {
        return listAuditLogs(operatorId, page, size, logIdAsc, null, null, false);
    }

    public PageResult<AdminAuditLogDto> listAuditLogs(
            Long operatorId,
            int page,
            int size,
            boolean logIdAsc,
            String action,
            String targetType,
            boolean mineOnly) {
        return listAuditLogs(operatorId, page, size, logIdAsc, action, targetType, mineOnly,
                null, null, null, null);
    }

    /**
     * 审计筛选全量形态。operatorFilterId 为按操作人筛选（mineOnly 时以本人为准，
     * 忽略外部传入，防「仅看我的」被参数改写成看他人）；keyword/from/to 见
     * {@link AdminAuditLogMapper#searchPage}。空参即全量，但权限点
     * {@code ops:audit:list} 恒校验——日志可见性本身是权限点，不存在空参越权。
     */
    public PageResult<AdminAuditLogDto> listAuditLogs(
            Long operatorId,
            int page,
            int size,
            boolean logIdAsc,
            String action,
            String targetType,
            boolean mineOnly,
            Long operatorFilterId,
            String keyword,
            Instant from,
            Instant to) {
        permissionService.requirePermission(operatorId, "ops:audit:list");
        if (from != null && to != null && from.isAfter(to)) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST, "审计时间范围起止倒置");
        }
        int p = Math.max(page, 0);
        int s = Math.min(Math.max(size, 1), 100);
        Long operatorFilter = mineOnly ? operatorId : operatorFilterId;
        Page<AdminAuditLog> result = auditLogRepository.searchPage(
                operatorFilter, blankToNull(action), blankToNull(targetType),
                blankToNull(keyword), from, to, logIdAsc, p, s);
        return toAuditPage(result);
    }

    public List<AdminAuditLogDto> listRecentAuditLogs(Long operatorId, int size, boolean mineOnly) {
        permissionService.requireAnyPermission(operatorId, "ops:audit:recent", "ops:audit:list");
        int limit = Math.min(Math.max(size, 1), 50);
        Pageable pageable = PageRequest.of(0, limit);
        Page<AdminAuditLog> result = mineOnly
                ? auditLogRepository.findByOperatorIdOrderByCreatedAtDesc(operatorId, pageable)
                : auditLogRepository.findAllByOrderByCreatedAtDesc(pageable);
        return enrichAuditLogs(result.getContent());
    }

    private PageResult<AdminAuditLogDto> toAuditPage(Page<AdminAuditLog> result) {
        return new PageResult<>(
                enrichAuditLogs(result.getContent()),
                result.getNumber(),
                result.getSize(),
                result.getTotalElements()
        );
    }

    private List<AdminAuditLogDto> enrichAuditLogs(List<AdminAuditLog> logs) {
        if (logs.isEmpty()) {
            return List.of();
        }
        List<Long> operatorIds = logs.stream()
                .map(AdminAuditLog::getOperatorId)
                .distinct()
                .toList();
        Map<Long, UserInfo> users = userInfoRepository.findByUserIdIn(operatorIds).stream()
                .collect(Collectors.toMap(UserInfo::getUserId, u -> u, (a, b) -> a, java.util.HashMap::new));
        return logs.stream()
                .map(log -> toAuditDto(log, users.get(log.getOperatorId())))
                .toList();
    }

    private static AdminAuditLogDto toAuditDto(AdminAuditLog log, UserInfo operator) {
        Long opId = log.getOperatorId();
        String phone = operator != null ? PhoneMask.mask(operator.getPhoneNumber()) : null;
        String name = operator != null ? operator.getName() : null;
        if (opId == null || opId <= 0L) {
            name = "系统";
            phone = null;
        } else if (name == null || name.isBlank()) {
            name = phone != null && !phone.isBlank() ? phone : ("账号 " + opId);
        }
        // detail 读时再脱敏一遍：写时脱敏（AuditPiiMask）上线前的历史行可能含明文
        // 手机号/凭据，列表、最近、CSV 导出（前端以行数据导出）都走本 DTO，一处收口。
        return new AdminAuditLogDto(
                log.getLogId(), opId, phone, name, log.getAction(),
                log.getTargetType(), AuditPiiMask.maskText(log.getTargetId()),
                AuditPiiMask.maskText(log.getDetail()),
                log.getCreatedAt()
        );
    }

    private static String blankToNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }

    // ═══ CB-021④ 敏感操作汇总报表（对齐思迅「收银员异常操作」形态：只记录不处理）═══

    /**
     * 敏感操作 action 前缀白名单（资金/权限/凭据/数据直改族）。
     * 枚举式清单会漂移（见 {@link AdminDataManageService} 前缀教训），故本表只用
     * 「族前缀」表达；新增敏感 action 命中任一前缀即自动纳入报表，无需改这里。
     */
    static final List<String> SENSITIVE_ACTION_PREFIXES = List.of(
            "BALANCE_ADJUST", "BALANCE_REFUND", "RECHARGE_REFUND",        // 余额/充值退款
            "SPLIT_LEDGER", "PROFIT_SHARING",                              // 分账
            "SITE_RENT", "DEVICE_RENTAL", "DEVICE_DATA_FEE",               // 租金/押金/数据费
            "DEVICE_MQTT_CREDENTIAL", "DEVICE_HTTP_CREDENTIAL",            // 凭据签发/吊销
            "DEVICE_REMOTE_OPEN", "DEVICE_RESET_HARDWARE", "DEVICE_REGENERATE_ID",
            "OPS_ROLE", "OPS_PERM", "OPS_USER_ROLE", "ORG_NODE_ASSIGN",    // 角色/权限/组织
            // 分仓负责人=「谁能自主发起补货/做分仓盘点」的归属，换人即换权（CB-070 第 4 点，2026-10-27）
            "WAREHOUSE_MANAGER",
            "APPROVAL_DEF", "CONFIG_",                                     // 审批流/系统配置
            "SCHEDULED_TASK", "ANNOUNCEMENT", "DEVOPS", "EXPORT",          // 任务启停/公告发布/运维触发/导出
            "MERCHANT_USER_RESET_PASSWORD", "MERCHANT_USER_DISABLE",        // 账号凭据/停用
            "DATA_UPDATE", "DATA_DELETE", "DATA_INSERT");                  // 数据直改

    /**
     * 近 N 天敏感操作按 action 聚合（计数 + 最近一次时间），供运营日常巡视。
     * 与明细页同权限点 {@code ops:audit:list}（CB-021③：日志可见性本身是权限点）。
     */
    public List<AdminAuditSensitiveSummaryDto> sensitiveSummary(Long operatorId, int days) {
        permissionService.requirePermission(operatorId, "ops:audit:list");
        /*
         * 成因注释（追踪号 499677148c50）：原实现把 LIKE 参数写成 MyBatis 风格的 `?1..?N`
         * 序号占位符，并把时间窗写成 `(days || ' days')::interval`（integer || text 在 PG 无
         * 此运算符）——本方法走 Spring JdbcTemplate（只认裸 `?`）+ Postgres，两条都必然
         * BadSqlGrammarException。钉住测试是 mock 判据（contains "LIKE ?"），区分不了好坏。
         * 现改为裸 `?` 占位符 + 内联 clamp 后的 int（1..90，无注入面）拼 INTERVAL 字面量。
         */
        int safeDays = Math.min(Math.max(days, 1), 90);
        StringBuilder where = new StringBuilder();
        for (int i = 0; i < SENSITIVE_ACTION_PREFIXES.size(); i++) {
            where.append(i == 0 ? " WHERE (" : " OR ").append("action LIKE ? ESCAPE '\\' ");
        }
        where.append(") AND created_at >= NOW() - INTERVAL '").append(safeDays).append(" days'");
        String sql = "SELECT action, COUNT(*) AS total, MAX(created_at) AS last_at"
                + " FROM admin_audit_log" + where
                + " GROUP BY action ORDER BY total DESC, action ASC";
        // 前缀里的 _ 是 LIKE 通配符：转义后才是字面量前缀匹配
        Object[] patterns = SENSITIVE_ACTION_PREFIXES.stream()
                .map(p -> p.replace("_", "\\_") + "%")
                .toArray();
        return jdbc.query(sql, (rs, i) -> new AdminAuditSensitiveSummaryDto(
                rs.getString("action"),
                rs.getLong("total"),
                readInstant(rs, "last_at")), patterns);
    }

    /**
     * 🔴 别「简化」回 {@code rs.getObject(col, Instant.class)}：pgjdbc 42.7.12 没注册
     * timestamptz→Instant 转换，在本方法的 {@code MAX(created_at)} 上必抛
     * {@code conversion to class java.time.Instant from timestamptz not supported}
     * （活栈 500，追踪号 fb841eb1070d）。桩掉 JdbcTemplate 的单测跑不到 RowMapper，
     * 这条腿由 {@code OpsAuditSensitiveSummarySqlIT} 在真库上钉。
     */
    private static Instant readInstant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }
}
