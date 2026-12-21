package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.mapper.OpsPermissionMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 异常转派接收人候选：只返回启用中的运营账号，且具备异常处理权限或 admin 角色。
 *
 * <p>不复用 {@code /rbac/operators}：该接口要求 RBAC 分配/补货编辑权限，而真正持有
 * {@code ops:exception:handle} 的 operator 角色没有这些权限，会被 403 拦死。</p>
 */
@Service
public class OpsExceptionAssigneeService {

    private static final String PERM_EXCEPTION_HANDLE = "ops:exception:handle";
    private static final String ROLE_ADMIN = "admin";

    private final OpsPermissionMapper permissionMapper;
    private final UserInfoMapper userInfoMapper;

    public OpsExceptionAssigneeService(OpsPermissionMapper permissionMapper, UserInfoMapper userInfoMapper) {
        this.permissionMapper = permissionMapper;
        this.userInfoMapper = userInfoMapper;
    }

    public record AssigneeOption(Long userId, String name) {}

    public List<AssigneeOption> listAssignees() {
        Set<Long> ids = new LinkedHashSet<>();
        ids.addAll(permissionMapper.findUserIdsByPermCode(PERM_EXCEPTION_HANDLE));
        ids.addAll(permissionMapper.findUserIdsByRoleKey(ROLE_ADMIN));
        if (ids.isEmpty()) {
            return List.of();
        }
        List<AssigneeOption> out = new ArrayList<>();
        for (UserInfo user : userInfoMapper.selectBatchIds(ids)) {
            if (user == null || user.getUserId() == null) {
                continue;
            }
            if (!"ACTIVE".equalsIgnoreCase(user.getStatus())) {
                continue;
            }
            if (user.getAccountType() != null && !"OPERATOR".equalsIgnoreCase(user.getAccountType())) {
                continue;
            }
            String name = user.getName() == null || user.getName().isBlank()
                    ? "运营 " + user.getUserId() : user.getName();
            out.add(new AssigneeOption(user.getUserId(), name));
        }
        out.sort(Comparator.comparing(AssigneeOption::userId));
        return List.copyOf(out);
    }

    public boolean isEligible(Long userId) {
        if (userId == null) {
            return false;
        }
        return listAssignees().stream().anyMatch(option -> userId.equals(option.userId()));
    }
}
