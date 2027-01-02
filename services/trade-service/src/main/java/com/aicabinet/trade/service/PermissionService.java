package com.aicabinet.trade.service;

import com.aicabinet.common.constants.CabinetConstants;
import com.aicabinet.trade.auth.AccessDeniedAudit;
import com.aicabinet.trade.mapper.OpsPermissionMapper;
import com.aicabinet.trade.mapper.OpsRoleMapper;
import com.aicabinet.trade.mapper.OpsUserRoleMapper;
import com.aicabinet.trade.support.ApiMessages;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.Objects;
import java.util.Set;

@Service
public class PermissionService {

    private final OpsPermissionMapper permissionRepository;
    private final OpsUserRoleMapper userRoleRepository;
    private final OpsRoleMapper roleRepository;
    private final MerchantFeaturePackService merchantFeaturePackService;
    private final AccessDeniedAudit accessDeniedAudit;

    public PermissionService(OpsPermissionMapper permissionRepository,
                           OpsUserRoleMapper userRoleRepository,
                           OpsRoleMapper roleRepository,
                           MerchantFeaturePackService merchantFeaturePackService,
                           AccessDeniedAudit accessDeniedAudit) {
        this.permissionRepository = permissionRepository;
        this.userRoleRepository = userRoleRepository;
        this.roleRepository = roleRepository;
        this.merchantFeaturePackService = merchantFeaturePackService;
        this.accessDeniedAudit = accessDeniedAudit;
    }

    public void requireOperator(Long userId) {
        if (!OperatorAuth.isOperator(userId)) {
            accessDeniedAudit.denied(userId, null, ApiMessages.OPERATOR_REQUIRED);
            OperatorAuth.requireOperator(userId);
        }
    }

    public void requirePermission(Long userId, String permCode) {
        requireOperator(userId);
        if (!hasPermission(userId, permCode)) {
            accessDeniedAudit.denied(userId, permCode, ApiMessages.PERMISSION_DENIED);
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, ApiMessages.PERMISSION_DENIED);
        }
    }

    public void requireAnyPermission(Long userId, String... permCodes) {
        requireOperator(userId);
        for (String permCode : permCodes) {
            if (hasPermission(userId, permCode)) {
                return;
            }
        }
        accessDeniedAudit.denied(userId, String.join(",", permCodes), ApiMessages.PERMISSION_DENIED);
        throw new ResponseStatusException(HttpStatus.FORBIDDEN, ApiMessages.PERMISSION_DENIED);
    }

    /**
     * 🔴 资金级动作的平台超管角色硬校验：role_key 恰为 {@code admin} **且角色 status=ACTIVE**。
     *
     * <p>复审②修复：即使权限码被误授给其他运营角色，只要其角色 key 不是 admin 即 403；
     * 反过来 admin 角色**被禁用（status != ACTIVE）**后，其成员哪怕仍挂着退款权限码也必须 403
     * ——两把锁独立生效，任一不过即拒，并把拒绝行为写入访问拒绝审计。
     */
    public void requireSuperAdmin(Long userId) {
        requireOperator(userId);
        boolean superAdmin = userRoleRepository.findByIdUserId(userId).stream()
                .map(ur -> ur.getId() == null ? null : ur.getId().getRoleId())
                .filter(Objects::nonNull)
                .map(roleRepository::selectById)
                .filter(Objects::nonNull)
                .anyMatch(r -> "admin".equals(r.getRoleKey() == null ? null : r.getRoleKey().trim())
                        && ("ACTIVE".equalsIgnoreCase(String.valueOf(r.getStatus()))));
        if (!superAdmin) {
            accessDeniedAudit.denied(userId, "role:admin", ApiMessages.PERMISSION_DENIED);
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "仅平台超管可执行该操作");
        }
    }

    public boolean hasPermission(Long userId, String permCode) {
        if (userId == null || userId < CabinetConstants.OPERATOR_USER_ID_START) {
            return false;
        }
        // 生产安全默认：未分配角色的运营账号没有任何权限。
        // 初始化管理员必须显式绑定 admin 角色，避免新建运营号默认越权。
        if (!hasAnyRole(userId)) {
            return false;
        }
        Set<String> perms = permissionRepository.findPermCodesByUserId(userId);
        if (perms.isEmpty()) {
            return false;
        }
        if (perms.contains("ops:admin")) {
            // B-13：超管仅运营域；禁止 ops:admin 跨域放行 merchant:*
            if (permCode != null && permCode.startsWith("merchant:")) {
                return false;
            }
            return true;
        }
        if (permCode == null || permCode.isBlank()) {
            return false;
        }
        if (!permMatchesCode(perms, permCode)) {
            return false;
        }
        if (permCode.startsWith("merchant:")) {
            return merchantFeaturePackService.isPermEnabledForUser(userId, permCode);
        }
        return true;
    }

    private static boolean permMatchesCode(Set<String> perms, String permCode) {
        if (perms.contains(permCode)) {
            return true;
        }
        String[] segments = permCode.split(":");
        for (int i = segments.length - 1; i >= 1; i--) {
            StringBuilder wildcard = new StringBuilder();
            for (int j = 0; j < i; j++) {
                if (j > 0) {
                    wildcard.append(':');
                }
                wildcard.append(segments[j]);
            }
            wildcard.append(":*");
            if (perms.contains(wildcard.toString())) {
                return true;
            }
        }
        return false;
    }

    public boolean hasAnyPermission(Long userId, String... permCodes) {
        if (permCodes == null) {
            return false;
        }
        for (String permCode : permCodes) {
            if (hasPermission(userId, permCode)) {
                return true;
            }
        }
        return false;
    }

    public Set<String> listPermCodes(Long userId) {
        requireOperator(userId);
        return permissionRepository.findPermCodesByUserId(userId);
    }

    public boolean hasAnyRole(Long userId) {
        return !userRoleRepository.findByIdUserId(userId).isEmpty();
    }
}
