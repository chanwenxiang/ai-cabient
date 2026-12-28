package com.aicabinet.trade.service;

import com.aicabinet.common.dto.AssignDepartmentMembersRequest;
import com.aicabinet.common.dto.OpsDepartmentDto;
import com.aicabinet.common.dto.OpsDepartmentMembersDto;
import com.aicabinet.common.dto.UpsertOpsDepartmentRequest;
import com.aicabinet.trade.domain.OpsDepartment;
import com.aicabinet.trade.domain.OpsUserDepartment;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.mapper.OpsDepartmentMapper;
import com.aicabinet.trade.mapper.OpsUserDepartmentMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.springframework.http.HttpStatus;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

@Service
public class DepartmentService {
    private static final String PERM_OPS_DEPT_EDIT = "ops:dept:edit";


    private static final Set<String> STATUSES = Set.of("ACTIVE", "INACTIVE");

    private final OpsDepartmentMapper departmentRepository;
    private final OpsUserDepartmentMapper userDepartmentRepository;
    private final UserInfoMapper userInfoRepository;
    private final PermissionService permissionService;
    private final AdminAuditService auditService;
    /** 经 Spring 代理调用本类 @Transactional 方法，避免自调用失效。 */
    private final DepartmentService self;

    public DepartmentService(OpsDepartmentMapper departmentRepository,
                             OpsUserDepartmentMapper userDepartmentRepository,
                             UserInfoMapper userInfoRepository,
                             PermissionService permissionService,
                             AdminAuditService auditService, @Lazy DepartmentService self) {
        this.departmentRepository = departmentRepository;
        this.userDepartmentRepository = userDepartmentRepository;
        this.userInfoRepository = userInfoRepository;
        this.permissionService = permissionService;
        this.auditService = auditService;
        this.self = self;
    }

    /** 软删判据：deleted_at 非空（status 同步 INACTIVE，不扩状态域/字典族）。 */
    private static boolean isDeleted(OpsDepartment row) {
        return row.getDeletedAt() != null;
    }

    @Transactional(readOnly = true)
    public List<OpsDepartmentDto> list(Long operatorId) {
        permissionService.requireAnyPermission(operatorId, "ops:dept:list", "ops:approval:config", "ops:rbac:assign");
        return departmentRepository.findAllOrderBySort().stream()
                .filter(d -> !isDeleted(d))
                .map(this::toDto).toList();
    }

    /**
     * 删除部门（软删）：纯配置类可删，但有成员/有未删子部门时 409——
     * 先移走成员、删/移子部门再删，避免审批按部门指派静默落空。
     * 理由必填进审计；已删重复调用幂等返回、不重复审计。编码不释放
     * （dept_key 唯一，删后重建同编码仍 409，防历史引用串到新部门）。
     */
    @Transactional
    public OpsDepartmentDto deleteDepartment(Long operatorId, Long deptId, String reason) {
        permissionService.requirePermission(operatorId, PERM_OPS_DEPT_EDIT);
        String deleteReason = trimToNull(reason);
        if (deleteReason == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "删除理由不能为空");
        }
        OpsDepartment row = departmentRepository.selectById(deptId);
        if (row == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "部门不存在");
        }
        if (isDeleted(row)) {
            return toDto(row);
        }
        long members = userDepartmentRepository.countByDeptId(deptId);
        if (members > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "部门下还有 " + members + " 名成员，请先移走成员再删除（或先停用）");
        }
        Long children = departmentRepository.selectCount(Wrappers.<OpsDepartment>lambdaQuery()
                .eq(OpsDepartment::getParentId, deptId)
                .isNull(OpsDepartment::getDeletedAt));
        if (children != null && children > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "部门下还有 " + children + " 个子部门，请先删除或移走子部门再删除");
        }
        Instant now = Instant.now();
        int updated = departmentRepository.update(null, Wrappers.<OpsDepartment>lambdaUpdate()
                .set(OpsDepartment::getStatus, "INACTIVE")
                .set(OpsDepartment::getDeletedAt, now)
                .set(OpsDepartment::getUpdatedAt, now)
                .eq(OpsDepartment::getDeptId, deptId)
                .isNull(OpsDepartment::getDeletedAt));
        if (updated != 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "部门状态已变化，请刷新后重试");
        }
        row.setStatus("INACTIVE");
        row.setDeletedAt(now);
        auditService.appendLog(operatorId, "OPS_DEPT_DELETE", "OPS_DEPT",
                String.valueOf(deptId),
                row.getDeptKey() + ":" + row.getDeptName() + ",reason=" + deleteReason);
        return toDto(row);
    }

    @Transactional
    public OpsDepartmentDto upsert(Long operatorId, Long deptId, UpsertOpsDepartmentRequest req) {
        permissionService.requirePermission(operatorId, PERM_OPS_DEPT_EDIT);
        if (req == null || req.deptName() == null || req.deptName().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "部门名称不能为空");
        }
        OpsDepartment row = resolveDepartmentForUpsert(deptId, req);
        Long beforeParentId = row.getParentId();
        validateParentDepartment(deptId, req.parentId());
        if (req.parentId() != null && !req.parentId().equals(beforeParentId)) {
            OpsDepartment parent = departmentRepository.selectById(req.parentId());
            if (parent != null && "INACTIVE".equals(parent.getStatus())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "上级部门已停用，不能挂到停用部门下");
            }
        }
        applyDepartmentFields(row, req);
        if (row.getDeptId() == null) {
            departmentRepository.insert(row);
        } else {
            departmentRepository.updateById(row);
            // updateById 跳 null：移回根部门(parentId=null)/清空备注此前保存成功却不落库
            if (row.getParentId() == null || row.getRemark() == null) {
                var clear = Wrappers.<OpsDepartment>lambdaUpdate().eq(OpsDepartment::getDeptId, row.getDeptId());
                if (row.getParentId() == null) clear.set(OpsDepartment::getParentId, null);
                if (row.getRemark() == null) clear.set(OpsDepartment::getRemark, null);
                departmentRepository.update(null, clear);
            }
        }
        auditService.appendLog(operatorId, "OPS_DEPT_UPSERT", "OPS_DEPT",
                String.valueOf(row.getDeptId()), row.getDeptKey() + ":" + row.getDeptName());
        return toDto(row);
    }

    private OpsDepartment resolveDepartmentForUpsert(Long deptId, UpsertOpsDepartmentRequest req) {
        if (deptId == null) {
            String key = normalizeKey(req.deptKey(), req.deptName());
            if (departmentRepository.findByDeptKey(key).isPresent()) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "部门编码已存在: " + key);
            }
            OpsDepartment row = new OpsDepartment();
            row.setDeptKey(key);
            row.setCreatedAt(Instant.now());
            return row;
        }
        OpsDepartment row = departmentRepository.selectById(deptId);
        if (row == null || isDeleted(row)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "部门不存在");
        }
        return row;
    }

    private void validateParentDepartment(Long deptId, Long parentId) {
        if (parentId == null) {
            return;
        }
        if (deptId != null && parentId.equals(deptId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "上级部门不能是自己");
        }
        OpsDepartment parent = departmentRepository.selectById(parentId);
        if (parent == null || isDeleted(parent)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "上级部门不存在");
        }
        if (deptId != null && isAncestorOf(deptId, parentId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不能将上级设为自己的下级");
        }
    }

    private void applyDepartmentFields(OpsDepartment row, UpsertOpsDepartmentRequest req) {
        row.setParentId(req.parentId());
        row.setDeptName(req.deptName().trim());
        row.setSortOrder(req.sortOrder() == null ? 0 : req.sortOrder());
        String status = req.status() == null || req.status().isBlank()
                ? (row.getStatus() == null || row.getStatus().isBlank() ? "ACTIVE" : row.getStatus()) : req.status().trim().toUpperCase(Locale.ROOT); // 编辑未传状态=保持原状态，不得把停用部门误恢复
        if (!STATUSES.contains(status)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "status 仅支持 ACTIVE/INACTIVE");
        }
        row.setStatus(status);
        row.setRemark(trimToNull(req.remark()));
        row.setUpdatedAt(Instant.now());
    }

    @Transactional(readOnly = true)
    public OpsDepartmentMembersDto members(Long operatorId, Long deptId) {
        permissionService.requireAnyPermission(operatorId, "ops:dept:list", PERM_OPS_DEPT_EDIT);
        OpsDepartment dept = requireDept(deptId);
        List<OpsUserDepartment> members = userDepartmentRepository.findByDeptId(deptId);
        // 批量取用户：此前逐成员 selectById，部门人数即查询数（N+1）
        java.util.Map<Long, UserInfo> usersById = members.isEmpty()
                ? java.util.Map.of()
                : userInfoRepository.selectBatchIds(
                                members.stream().map(OpsUserDepartment::getUserId).toList())
                        .stream()
                        .collect(java.util.stream.Collectors.toMap(UserInfo::getUserId, u -> u, (a, b) -> a));
        List<Long> userIds = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (OpsUserDepartment ud : members) {
            userIds.add(ud.getUserId());
            UserInfo u = usersById.get(ud.getUserId());
            String displayName;
            if (u == null) {
                displayName = String.valueOf(ud.getUserId());
            } else if (u.getName() == null || u.getName().isBlank()) {
                // 脱敏车道：无姓名时展示名回落电话必须脱敏，不得把全号当姓名下发
                displayName = com.aicabinet.common.util.PhoneMask.mask(u.getPhoneNumber());
            } else {
                displayName = u.getName();
            }
            names.add(displayName);
        }
        return new OpsDepartmentMembersDto(dept.getDeptId(), dept.getDeptKey(), dept.getDeptName(), userIds, names);
    }

    @Transactional
    public OpsDepartmentMembersDto assignMembers(Long operatorId, Long deptId, AssignDepartmentMembersRequest req) {
        permissionService.requirePermission(operatorId, PERM_OPS_DEPT_EDIT);
        OpsDepartment dept = requireDept(deptId);
        if (req == null || req.userIds() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "成员列表不能为空（清空成员请传空数组）");
        }
        Set<Long> next = parseAssignMemberUserIds(req);
        if ("INACTIVE".equals(dept.getStatus())) {
            java.util.Set<Long> existing = new java.util.HashSet<>();
            userDepartmentRepository.findByDeptId(deptId).forEach(ud -> existing.add(ud.getUserId()));
            if (!existing.containsAll(next)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "部门已停用，不能新增成员（可移除成员或先启用部门）");
            }
        }
        Set<Long> previousPrimaries = collectPrimaryMembers(deptId);
        userDepartmentRepository.deleteByDeptId(deptId);
        assignMembersToDept(deptId, next, previousPrimaries);
        for (Long leftUserId : previousPrimaries) {
            if (!next.contains(leftUserId)) {
                ensureHasPrimary(leftUserId);
            }
        }
        auditService.appendLog(operatorId, "OPS_DEPT_MEMBERS", "OPS_DEPT",
                String.valueOf(deptId), "members=" + next.size());
        return self.members(operatorId, dept.getDeptId());
    }

    private Set<Long> parseAssignMemberUserIds(AssignDepartmentMembersRequest req) {
        Set<Long> next = new LinkedHashSet<>();
        if (req == null || req.userIds() == null) {
            return next;
        }
        // 批量取用户：此前逐 id selectById（N+1）；报错仍按入参顺序逐个判，首错不变
        List<Long> candidateIds = req.userIds().stream()
                .filter(id -> id != null && id >= 100000001L)
                .distinct()
                .toList();
        java.util.Map<Long, UserInfo> usersById = candidateIds.isEmpty()
                ? java.util.Map.of()
                : userInfoRepository.selectBatchIds(candidateIds).stream()
                        .collect(java.util.stream.Collectors.toMap(UserInfo::getUserId, u -> u, (a, b) -> a));
        for (Long userId : req.userIds()) {
            if (userId == null || userId < 100000001L) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "非法运营账号: " + userId);
            }
            UserInfo u = usersById.get(userId);
            if (u == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "用户不存在: " + userId);
            }
            if (u.getAccountType() != null && !u.getAccountType().isBlank() && !"OPERATOR".equalsIgnoreCase(u.getAccountType().trim())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "非运营账号不能加入部门: " + userId);
            }
            next.add(userId);
        }
        return next;
    }

    private Set<Long> collectPrimaryMembers(Long deptId) {
        Set<Long> previousPrimaries = new HashSet<>();
        for (OpsUserDepartment ud : userDepartmentRepository.findByDeptId(deptId)) {
            if (Boolean.TRUE.equals(ud.getIsPrimary())) {
                previousPrimaries.add(ud.getUserId());
            }
        }
        return previousPrimaries;
    }

    private void assignMembersToDept(Long deptId, Set<Long> next, Set<Long> previousPrimaries) {
        for (Long userId : next) {
            boolean makePrimary = previousPrimaries.contains(userId)
                    || userDepartmentRepository.findByUserId(userId).isEmpty();
            OpsUserDepartment row = new OpsUserDepartment(userId, deptId, makePrimary);
            userDepartmentRepository.insert(row);
            if (makePrimary) {
                clearOtherPrimaries(userId, deptId);
            }
        }
    }

    /**
     * 替换用户全部部门归属；primaryDeptId 为空时取列表第一个为主部门。
     */
    @Transactional
    public void replaceUserDepartments(Long userId, List<Long> deptIds, Long primaryDeptId) {
        if (userId == null || userId < 100000001L) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "非法运营账号");
        }
        LinkedHashSet<Long> next = new LinkedHashSet<>();
        if (deptIds != null) {
            for (Long deptId : deptIds) {
                if (deptId == null) continue;
                requireDept(deptId);
                next.add(deptId);
            }
        }
        Long primary = primaryDeptId;
        if (primary != null && !next.contains(primary)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "主部门必须在所属部门列表中");
        }
        if (primary == null && !next.isEmpty()) {
            primary = next.iterator().next();
        }
        userDepartmentRepository.deleteByUserId(userId);
        for (Long deptId : next) {
            boolean isPrimary = Objects.equals(deptId, primary);
            userDepartmentRepository.insert(new OpsUserDepartment(userId, deptId, isPrimary));
        }
    }

    private void clearOtherPrimaries(Long userId, Long keepDeptId) {
        userDepartmentRepository.update(null, Wrappers.<OpsUserDepartment>lambdaUpdate()
                .set(OpsUserDepartment::getIsPrimary, false)
                .eq(OpsUserDepartment::getUserId, userId)
                .eq(OpsUserDepartment::getIsPrimary, true)
                .ne(OpsUserDepartment::getDeptId, keepDeptId));
    }

    private void ensureHasPrimary(Long userId) {
        List<OpsUserDepartment> list = userDepartmentRepository.findByUserId(userId);
        if (list.isEmpty()) {
            return;
        }
        boolean has = list.stream().anyMatch(ud -> Boolean.TRUE.equals(ud.getIsPrimary()));
        if (!has) {
            OpsUserDepartment first = list.get(0);
            userDepartmentRepository.update(null, Wrappers.<OpsUserDepartment>lambdaUpdate()
                    .set(OpsUserDepartment::getIsPrimary, true)
                    .eq(OpsUserDepartment::getUserId, userId)
                    .eq(OpsUserDepartment::getDeptId, first.getDeptId()));
        }
    }

    /** parentId 是否在 deptId 的子孙链上（会死循环的挂靠） */
    private boolean isAncestorOf(Long deptId, Long candidateParentId) {
        Long cursor = candidateParentId;
        int guard = 0;
        while (cursor != null && guard++ < 64) {
            if (cursor.equals(deptId)) {
                return true;
            }
            OpsDepartment p = departmentRepository.selectById(cursor);
            cursor = p == null ? null : p.getParentId();
        }
        return false;
    }

    private OpsDepartment requireDept(Long deptId) {
        OpsDepartment dept = departmentRepository.selectById(deptId);
        if (dept == null || isDeleted(dept)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "部门不存在");
        }
        return dept;
    }

    private OpsDepartmentDto toDto(OpsDepartment d) {
        return new OpsDepartmentDto(
                d.getDeptId(),
                d.getDeptKey(),
                d.getDeptName(),
                d.getParentId(),
                d.getSortOrder(),
                d.getStatus(),
                d.getRemark(),
                (int) userDepartmentRepository.countByDeptId(d.getDeptId()),
                d.getUpdatedAt());
    }

    private static String normalizeKey(String deptKey, String deptName) {
        if (deptKey != null && !deptKey.isBlank()) {
            String normalized = deptKey.trim().toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9_]", "_");
            if (!normalized.matches(".*[A-Z0-9].*")) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "部门编码须含字母或数字，请填写英文编码（如 FINANCE）");
            }
            return normalized;
        }
        String base = deptName.trim().toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "_");
        if (!base.matches(".*[A-Z0-9].*")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "部门编码须含字母或数字，请填写英文编码（如 FINANCE）");
        }
        return base;
    }

    private static String trimToNull(String v) {
        if (v == null) return null;
        String t = v.trim();
        return t.isEmpty() ? null : t;
    }
}
