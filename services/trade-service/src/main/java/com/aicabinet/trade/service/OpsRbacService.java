package com.aicabinet.trade.service;

import com.aicabinet.common.constants.CabinetConstants;
import com.aicabinet.common.dto.*;
import com.aicabinet.common.util.PhoneMask;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.aicabinet.trade.domain.Merchant;
import com.aicabinet.trade.domain.OpsPermission;
import com.aicabinet.trade.domain.OpsRole;
import com.aicabinet.trade.domain.OpsRolePermission;
import com.aicabinet.trade.domain.OpsDepartment;
import com.aicabinet.trade.domain.OpsUserDepartment;
import com.aicabinet.trade.domain.OpsUserMerchant;
import com.aicabinet.trade.domain.OpsUserRole;
import com.aicabinet.trade.domain.UserAccount;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.mapper.OpsDepartmentMapper;
import com.aicabinet.trade.mapper.OpsPermissionMapper;
import com.aicabinet.trade.mapper.OpsRolePermissionMapper;
import com.aicabinet.trade.mapper.OpsRoleMapper;
import com.aicabinet.trade.mapper.OpsUserDepartmentMapper;
import com.aicabinet.trade.mapper.OpsUserMerchantMapper;
import com.aicabinet.trade.mapper.OpsUserRoleMapper;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.mapper.UserAccountMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.mapper.FileAttachmentMapper;
import com.aicabinet.trade.domain.FileAttachment;
import com.aicabinet.trade.sms.SmsCodeService;
import com.aicabinet.trade.support.ApiMessages;
import com.aicabinet.trade.support.PasswordPolicy;
import com.aicabinet.trade.support.TempPasswordGenerator;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

@Service
public class OpsRbacService {
    private static final String PERM_OPS_RBAC_ASSIGN = "ops:rbac:assign";
    private static final String PERM_OPS_RBAC_ASSIGN_DEVICE = "ops:rbac:assign:device";
    private static final String PERM_OPS_RBAC_ROLE = "ops:rbac:role";
    private static final String INACTIVE = "INACTIVE";
    private static final String ADMIN = "admin";
    /** 平台补货员 / 商户补货员：共用小程序、靠商户范围区分任务 ⇒ 二者互斥（前端 saveRoles 同句柄，G2-12 ⑦ 实测接口层此前不拦） */
    private static final String ROLE_KEY_REPLENISHER = "replenisher";
    private static final String ROLE_KEY_MERCHANT_REPLENISHER = "merchant_replenisher";


    private final OpsRoleMapper roleRepository;
    private final OpsPermissionMapper permissionRepository;
    private final OpsRolePermissionMapper rolePermissionRepository;
    private final OpsUserRoleMapper userRoleRepository;
    private final OpsUserMerchantMapper userMerchantRepository;
    private final MerchantMapper merchantRepository;
    private final PermissionService permissionService;
    private final MerchantScopeService merchantScopeService;
    private final UserInfoMapper userInfoRepository;
    private final UserAccountMapper userAccountRepository;
    private final OperatorUserIdAllocator operatorUserIdAllocator;
    private final PasswordEncoder passwordEncoder;
    private final DistributedLockService distributedLockService;
    private final DepartmentService departmentService;
    private final OpsUserDepartmentMapper userDepartmentRepository;
    private final OpsDepartmentMapper departmentRepository;
    private final FileAttachmentMapper fileAttachmentRepository;
    private final AdminAuditService auditService;
    private final SmsCodeService smsCodeService;
    /** 经 Spring 代理调用本类 @Transactional 方法，避免自调用失效。 */
    private final OpsRbacService self;

    public OpsRbacService(OpsRoleMapper roleRepository,
                          OpsPermissionMapper permissionRepository,
                          OpsRolePermissionMapper rolePermissionRepository,
                          OpsUserRoleMapper userRoleRepository,
                          OpsUserMerchantMapper userMerchantRepository,
                          MerchantMapper merchantRepository,
                          PermissionService permissionService,
                          MerchantScopeService merchantScopeService,
                          UserInfoMapper userInfoRepository,
                          UserAccountMapper userAccountRepository,
                          OperatorUserIdAllocator operatorUserIdAllocator,
                          PasswordEncoder passwordEncoder,
                          DistributedLockService distributedLockService,
                          DepartmentService departmentService,
                          OpsUserDepartmentMapper userDepartmentRepository,
                          OpsDepartmentMapper departmentRepository,
                          FileAttachmentMapper fileAttachmentRepository,
                          AdminAuditService auditService,
                          SmsCodeService smsCodeService,
                          @Lazy OpsRbacService self) {
        this.roleRepository = roleRepository;
        this.permissionRepository = permissionRepository;
        this.rolePermissionRepository = rolePermissionRepository;
        this.userRoleRepository = userRoleRepository;
        this.userMerchantRepository = userMerchantRepository;
        this.merchantRepository = merchantRepository;
        this.permissionService = permissionService;
        this.merchantScopeService = merchantScopeService;
        this.userInfoRepository = userInfoRepository;
        this.userAccountRepository = userAccountRepository;
        this.operatorUserIdAllocator = operatorUserIdAllocator;
        this.passwordEncoder = passwordEncoder;
        this.distributedLockService = distributedLockService;
        this.departmentService = departmentService;
        this.userDepartmentRepository = userDepartmentRepository;
        this.departmentRepository = departmentRepository;
        this.fileAttachmentRepository = fileAttachmentRepository;
        this.auditService = auditService;
        this.smsCodeService = smsCodeService;
        this.self = self;
    }

    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(OpsRbacService.class);

    /**
     * P1-10 统一：自助改密也 bump 会话纪元（与商户侧 {@code changeOwnPassword} 一致，旧 token 全作废）。
     * 字段注入而非构造参数：本类构造已 20 参、3 处测试装配，且仅在改密这一应急动作用到。
     * 测试装配下为 null ⇒ {@link #bumpUserEpochQuietly} 直接跳过。
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aicabinet.trade.auth.SessionRevocationService sessionRevocationService;

    /** 改密前 bump 纪元；失败不阻断改密（用户至多多输一次），但记 error。 */
    private void bumpUserEpochQuietly(Long userId) {
        if (sessionRevocationService == null || userId == null) {
            return;
        }
        // fail-closed：吊销失败抛 503 阻断停用/重置/换绑等动作，不再吞异常放行旧会话。
        sessionRevocationService.bumpUserEpochQuietly(userId);
    }

    @Transactional
    public OpsRoleDto createRole(Long operatorId, CreateOpsRoleRequest request) {
        permissionService.requirePermission(operatorId, "ops:rbac:role:add");
        String roleKey = request.roleKey().trim();
        return runWithRoleKeyLock(roleKey, () -> doCreateRole(operatorId, request, roleKey));
    }

    private OpsRoleDto doCreateRole(Long operatorId, CreateOpsRoleRequest request, String roleKey) {
        if (roleRepository.findByRoleKey(roleKey).isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "角色标识已存在");
        }
        if (ADMIN.equalsIgnoreCase(roleKey)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不允许创建 admin 角色");
        }
        // 角色标识是代码/种子引用的稳定键：只允许小写分段字符，避免「Finance / finance」
        // 大小写双胞胎、含空格标识在各处按 roleKey 精确匹配时静默失配。
        if (!roleKey.matches("[a-z][a-z0-9_-]*")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "角色标识须以小写字母开头，仅含小写字母、数字、下划线或连字符");
        }
        OpsRole role = new OpsRole();
        role.setRoleKey(roleKey);
        role.setRoleName(request.roleName().trim());
        role.setRemark(request.remark());
        role.setStatus(normalizeRoleStatus(request.status()));
        roleRepository.save(role);
        // CB-021：角色/权限/分配类变更纳入审计留痕（此前仅禁用/重置密码留痕，
        // 建角色、改权限树、改分配完全无痕，出事后无法回答「谁在什么时候改了什么」）
        auditService.appendLog(operatorId, "OPS_ROLE_CREATE", "ROLE", String.valueOf(role.getRoleId()),
                "roleKey=" + roleKey + ",roleName=" + role.getRoleName() + ",status=" + role.getStatus());
        return toRoleDto(role, 0);
    }

    @Transactional
    public OpsRoleDto updateRole(Long operatorId, Long roleId, UpdateOpsRoleRequest request) {
        permissionService.requirePermission(operatorId, "ops:rbac:role:edit");
        return runWithRoleLock(roleId, () -> doUpdateRole(operatorId, roleId, request));
    }

    private OpsRoleDto doUpdateRole(Long operatorId, Long roleId, UpdateOpsRoleRequest request) {
        OpsRole role = roleRepository.findByIdForUpdate(roleId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.ROLE_NOT_FOUND));
        if (ADMIN.equals(role.getRoleKey()) && request.status() != null
                && !CabinetConstants.PROMOTION_STATUS_ACTIVE.equalsIgnoreCase(request.status().trim())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不能停用超级管理员角色");
        }
        // 目标保护与账号侧对齐：非超管不得改名/停用超级管理员角色（改名会让前端按
        // 角色名判超管的入口、审计口径一起漂移；停用虽已单独挡，改名此前无守卫）。
        if (ADMIN.equals(role.getRoleKey()) && !userHasRoleKey(operatorId, ADMIN)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权修改超级管理员角色");
        }
        // 停用自己持有的角色 = 当场回收自己的权限（含恢复入口），非超管禁止自锁；
        // 确需停用请由超级管理员或其他管理员操作。
        if (request.status() != null && INACTIVE.equalsIgnoreCase(request.status().trim())
                && !userHasRoleKey(operatorId, ADMIN)
                && userRoleRepository.findByIdUserId(operatorId).stream()
                        .anyMatch(ur -> roleId.equals(ur.getId().getRoleId()))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "不能停用自己持有的角色，请由超级管理员或其他管理员操作");
        }
        role.setRoleName(request.roleName().trim());
        role.setRemark(blankToNull(request.remark()));
        if (request.status() != null && !request.status().isBlank()) {
            role.setStatus(normalizeRoleStatus(request.status()));
        }
        roleRepository.save(role);
        if (role.getRemark() == null) {
            // updateById 跳 null：备注清空须显式清列，否则保存成功但旧备注永留（假成功）
            roleRepository.update(null, Wrappers.<OpsRole>lambdaUpdate()
                    .eq(OpsRole::getRoleId, roleId)
                    .set(OpsRole::getRemark, null));
        }
        auditService.appendLog(operatorId, "OPS_ROLE_UPDATE", "ROLE", String.valueOf(roleId),
                "roleKey=" + role.getRoleKey() + ",status=" + role.getStatus());
        int permCount = rolePermissionRepository.findPermissionIdsByRoleId(roleId).size();
        return toRoleDto(role, permCount);
    }

    @Transactional(readOnly = true)
    public List<OpsRoleDto> listRoles(Long operatorId) {
        // 角色页维护 / 运营账号分配角色 均可读取角色列表
        permissionService.requireAnyPermission(operatorId, PERM_OPS_RBAC_ROLE, PERM_OPS_RBAC_ASSIGN);
        return roleRepository.findAll().stream()
                .map(r -> {
                    int permCount = rolePermissionRepository.findPermissionIdsByRoleId(r.getRoleId()).size();
                    return toRoleDto(r, permCount);
                })
                .toList();
    }

    @Transactional(readOnly = true)
    public List<OpsPermissionDto> listPermissions(Long operatorId, boolean includeInactive) {
        // 角色分配权限 / 菜单管理页 均可读取权限树
        permissionService.requireAnyPermission(operatorId, PERM_OPS_RBAC_ROLE, "ops:rbac:menu");
        List<OpsPermission> rows = includeInactive
                ? permissionRepository.findAllOrderBySortOrderAsc()
                : permissionRepository.findByStatusOrderBySortOrderAsc(CabinetConstants.PROMOTION_STATUS_ACTIVE);
        return rows.stream().map(this::toPermissionDto).toList();
    }

    @Transactional
    public OpsPermissionDto createPermission(Long operatorId, CreateOpsPermissionRequest request) {
        permissionService.requirePermission(operatorId, "ops:rbac:menu:add");
        String permCode = request.permCode().trim();
        return runWithPermissionCodeLock(permCode, () -> doCreatePermission(operatorId, request, permCode));
    }

    /**
     * H65：运行时新建权限码必须是具体分段码，禁止通配（PermissionService 对 xxx:* 显式放行）。
     * 菜单管理页有「商户权限」页签且新增时预填 merchant: 前缀，后端却只放行 ops:，
     * 商户码新增必吃 400（入口无后端）——故两域都放行，商户码不自动挂超管（见下）。
     */
    private static final java.util.regex.Pattern OPS_PERM_CODE_PATTERN =
            java.util.regex.Pattern.compile("^(ops|merchant):[a-z0-9-]+(:[a-z0-9-]+)*$");

    private OpsPermissionDto doCreatePermission(Long operatorId, CreateOpsPermissionRequest request, String permCode) {
        String permType = normalizePermType(request.permType());
        if (permCode == null || permCode.contains("*") || !OPS_PERM_CODE_PATTERN.matcher(permCode).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "权限标识须为 ops:xxx 或 merchant:xxx 分段格式（小写字母数字与连字符），不允许通配符");
        }
        if ("ops:admin".equals(permCode) || "merchant:admin".equals(permCode)) {
            // ops:admin 仅由数据库初始化脚本（V 系列迁移）创建，运行时一律拒绝
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "系统内置权限不可创建");
        }
        if (permissionRepository.findByPermCode(permCode).isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "权限标识已存在");
        }
        Long parentId = request.parentId() == null ? 0L : request.parentId();
        ensureParentExists(parentId);
        OpsPermission p = new OpsPermission();
        p.setParentId(parentId);
        p.setPermCode(permCode);
        p.setPermName(request.permName().trim());
        p.setPermType(permType);
        p.setPath(blankToNull(request.path()));
        p.setSortOrder(request.sortOrder() == null ? 0 : request.sortOrder());
        p.setStatus(normalizeStatus(request.status()));
        permissionRepository.save(p);
        // 新建 ops 码默认挂到超级管理员（复合主键实体用 insert，避免 save→selectById）；
        // merchant 码是商户域授权，挂到运营超管既无意义又污染其权限清单，故不挂。
        if (permCode.startsWith("ops:")) {
            roleRepository.findByRoleKey(ADMIN).ifPresent(admin ->
                    rolePermissionRepository.insert(new OpsRolePermission(admin.getRoleId(), p.getPermissionId())));
        }
        auditService.appendLog(operatorId, "OPS_PERM_CREATE", "PERMISSION", String.valueOf(p.getPermissionId()),
                "permCode=" + permCode + ",type=" + permType);
        return toPermissionDto(p);
    }

    @Transactional
    public OpsPermissionDto updatePermission(Long operatorId, Long permissionId, UpdateOpsPermissionRequest request) {
        permissionService.requirePermission(operatorId, "ops:rbac:menu:edit");
        return runWithPermissionLock(permissionId, () -> doUpdatePermission(operatorId, permissionId, request));
    }

    private OpsPermissionDto doUpdatePermission(Long operatorId, Long permissionId, UpdateOpsPermissionRequest request) {
        OpsPermission p = permissionRepository.findByIdForUpdate(permissionId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "菜单权限不存在"));
        Long parentId = request.parentId() == null ? p.getParentId() : request.parentId();
        if (parentId.equals(permissionId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "父级不能是自身");
        }
        ensureParentValid(permissionId, parentId);
        String nextType = normalizePermType(request.permType());
        if ("F".equals(nextType) && !"F".equals(p.getPermType())
                && permissionRepository.countByParentIdAndStatus(permissionId, CabinetConstants.PROMOTION_STATUS_ACTIVE) > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该菜单下还有子菜单，不能改成按钮类型，请先移走子菜单");
        }
        p.setParentId(parentId);
        p.setPermName(request.permName().trim());
        p.setPermType(nextType);
        p.setPath(blankToNull(request.path()));
        if (request.sortOrder() != null) {
            p.setSortOrder(request.sortOrder());
        }
        if (request.status() != null && !request.status().isBlank()) {
            String nextStatus = normalizeStatus(request.status());
            // 🔴 与 doDeletePermission 的内置码保护对称：删除挡了 ops:admin/ops，更新却没挡，
            // 于是「编辑菜单」就能把内置权限停用 ⇒ 超管通配旁路失效、未显式授给 admin 角色的码全部 403。
            if (isBuiltInPermission(p.getPermCode()) && INACTIVE.equals(nextStatus)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "系统内置权限不可停用");
            }
            // 与 doDeletePermission 对齐：编辑里选「停用」此前绕过子菜单检查，
            // 父级停用后子按钮码仍 ACTIVE 可用、侧栏却整棵隐藏，状态与实际不一致。
            if (INACTIVE.equals(nextStatus) && !INACTIVE.equals(p.getStatus())
                    && permissionRepository.countByParentIdAndStatus(permissionId, CabinetConstants.PROMOTION_STATUS_ACTIVE) > 0) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "请先停用子菜单再停用上级菜单");
            }
            p.setStatus(nextStatus);
        }
        permissionRepository.save(p);
        // R14-A1（MA-174 残余第 7 处）：显式清列——updateById 跳 null，path 清空
        // /F 型按钮强制 null 后旧路由永留（M01 家族，模板同 updateMyProfile 的 email/avatarUrl）。
        if (p.getPath() == null) {
            permissionRepository.update(null, Wrappers.<OpsPermission>lambdaUpdate()
                    .eq(OpsPermission::getPermissionId, permissionId)
                    .set(OpsPermission::getPath, null));
        }
        auditService.appendLog(operatorId, "OPS_PERM_UPDATE", "PERMISSION", String.valueOf(permissionId),
                "permCode=" + p.getPermCode() + ",status=" + p.getStatus());
        return toPermissionDto(p);
    }

    @Transactional
    public void deletePermission(Long operatorId, Long permissionId) {
        permissionService.requirePermission(operatorId, "ops:rbac:menu:remove");
        runWithPermissionLock(permissionId, () -> {
            doDeletePermission(operatorId, permissionId);
            return null;
        });
    }

    private void doDeletePermission(Long operatorId, Long permissionId) {
        OpsPermission p = permissionRepository.findByIdForUpdate(permissionId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "菜单权限不存在"));
        long childCount = permissionRepository.countByParentIdAndStatus(permissionId, CabinetConstants.PROMOTION_STATUS_ACTIVE);
        if (childCount > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "请先删除或停用子菜单");
        }
        if (isBuiltInPermission(p.getPermCode())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "系统内置权限不可删除");
        }
        p.setStatus(INACTIVE);
        permissionRepository.save(p);
        // 实际是软删（置 INACTIVE），action 语义与 OPS_OPERATOR_DISABLE 对齐
        auditService.appendLog(operatorId, "OPS_PERM_DISABLE", "PERMISSION", String.valueOf(permissionId),
                "permCode=" + p.getPermCode());
    }

    private OpsPermissionDto toPermissionDto(OpsPermission p) {
        return new OpsPermissionDto(
                p.getPermissionId(), p.getParentId(), p.getPermCode(),
                p.getPermName(), p.getPermType(), p.getPath(), p.getSortOrder(), p.getStatus());
    }

    private void ensureParentExists(Long parentId) {
        ensureParentValid(null, parentId);
    }

    /**
     * 父级校验：存在、不是按钮(F)、且不形成环。此前只查存在与自指，
     * A→B→A 两步即可成环，环上节点在前端 buildPermTree 里整棵消失、
     * 菜单管理页再也找不到也改不回来，只能改库；挂到按钮下同理不可见。
     */
    private void ensureParentValid(Long permissionId, Long parentId) {
        if (parentId == null || parentId == 0L) {
            return;
        }
        OpsPermission parent = permissionRepository.findById(parentId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "父级菜单不存在"));
        if ("F".equals(parent.getPermType())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "按钮权限不能作为上级菜单");
        }
        Long cursor = parentId;
        int guard = 0;
        while (cursor != null && cursor != 0L && guard++ < 64) {
            if (permissionId != null && cursor.equals(permissionId)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不能将上级设为自己的下级");
            }
            OpsPermission node = permissionRepository.findById(cursor).orElse(null);
            cursor = node == null ? null : node.getParentId();
        }
    }

    private static String normalizePermType(String permType) {
        if (permType == null || permType.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "权限类型不能为空");
        }
        String t = permType.trim().toUpperCase();
        if (!"M".equals(t) && !"C".equals(t) && !"F".equals(t)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "权限类型仅支持 M/C/F");
        }
        return t;
    }

    /**
     * 系统内置权限码：仅由 V 系列迁移创建/维护，运行时既不可删除也不可停用。
     *
     * <p>🔴 删除与更新必须共用这一条判据——历史上只有删除挡了，编辑菜单里的状态单选能把它停用。
     */
    private static boolean isBuiltInPermission(String permCode) {
        // 2026-12-25 太严放宽：RBAC/菜单管理入口恒可达——停用 ops:rbac:role/menu/assign
        // 会让权限码从 findPermCodesByUserId 消失（status=ACTIVE 过滤），连恢复入口一起没了，
        // 只能改库。故与 ops:admin 同级保护：不可停用、不可删除（存量已停用行由 V639 恢复）。
        return "ops:admin".equals(permCode) || "ops".equals(permCode) || "merchant".equals(permCode)
                || "ops:rbac:role".equals(permCode)
                || "ops:rbac:menu".equals(permCode)
                || "ops:rbac:assign".equals(permCode);
    }

    private static String normalizeStatus(String status) {
        if (status == null || status.isBlank()) {
            return CabinetConstants.PROMOTION_STATUS_ACTIVE;
        }
        String s = status.trim().toUpperCase();
        if (!CabinetConstants.PROMOTION_STATUS_ACTIVE.equals(s) && !INACTIVE.equals(s)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "状态仅支持 ACTIVE 或 INACTIVE");
        }
        return s;
    }

    private static String blankToNull(String path) {
        if (path == null || path.isBlank()) {
            return null;
        }
        return path.trim();
    }

    @Transactional(readOnly = true)
    public OpsRolePermissionsDto getRolePermissions(Long operatorId, Long roleId) {
        permissionService.requireAnyPermission(operatorId, PERM_OPS_RBAC_ROLE, "ops:rbac:role:perm");
        var role = roleRepository.findById(roleId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.ROLE_NOT_FOUND));
        List<Long> permissionIds = rolePermissionRepository.findPermissionIdsByRoleId(roleId);
        return new OpsRolePermissionsDto(role.getRoleId(), role.getRoleKey(), role.getRoleName(), permissionIds);
    }

    @Transactional
    public OpsRolePermissionsDto assignRolePermissions(Long operatorId, Long roleId, List<Long> permissionIds) {
        permissionService.requirePermission(operatorId, "ops:rbac:role:perm");
        return runWithRoleLock(roleId, () -> doAssignRolePermissions(operatorId, roleId, permissionIds));
    }

    private OpsRolePermissionsDto doAssignRolePermissions(Long operatorId, Long roleId, List<Long> permissionIds) {
        var role = roleRepository.findByIdForUpdate(roleId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.ROLE_NOT_FOUND));
        if (ADMIN.equals(role.getRoleKey())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.CANNOT_MODIFY_ADMIN_ROLE);
        }
        java.util.Set<Long> beforePermIds = new java.util.HashSet<>(rolePermissionRepository.findPermissionIdsByRoleId(roleId));
        boolean actorIsAdmin = userHasRoleKey(operatorId, ADMIN);
        java.util.Set<String> actorCodes = actorIsAdmin ? java.util.Collections.emptySet() : permissionRepository.findPermCodesByUserId(operatorId);
        rolePermissionRepository.deleteByIdRoleId(roleId);
        java.util.List<String> assignedCodes = new java.util.ArrayList<>();
        if (permissionIds != null) {
            // MA-071：重复 ID 撞复合主键 500，去重后幂等接受
            for (Long permissionId : java.util.List.copyOf(new java.util.LinkedHashSet<>(permissionIds))) {
                OpsPermission permission = permissionRepository.findById(permissionId)
                        .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST,
                                ApiMessages.INVALID_REQUEST + "：permissionId=" + permissionId));
                // C15：保留权限（ops:admin / 通配码）不可落到自定义角色，否则持有即放行全部运营权限
                String code = permission.getPermCode();
                if (!ADMIN.equals(role.getRoleKey()) && isReservedPermissionCode(code)) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "保留权限不可分配给自定义角色");
                }
                if (!actorIsAdmin && !beforePermIds.contains(permissionId) && code != null && code.startsWith("ops:") && !actorHoldsCode(actorCodes, code)) {
                    throw new ResponseStatusException(HttpStatus.FORBIDDEN, "不能转授自己未持有的运营权限：" + code);
                }
                rolePermissionRepository.insert(new OpsRolePermission(roleId, permissionId));
                assignedCodes.add(code);
            }
        }
        auditService.appendLog(operatorId, "OPS_ROLE_PERM_ASSIGN", "ROLE", String.valueOf(roleId),
                "roleKey=" + role.getRoleKey() + ",perms=" + String.join(",", assignedCodes));
        return self.getRolePermissions(operatorId, roleId);
    }

    /** 操作者是否持有该码（精确命中或 xxx:* 通配覆盖），口径与 PermissionService 一致。 */
    static boolean actorHoldsCode(java.util.Set<String> actorCodes, String code) {
        if (actorCodes == null || code == null) return false;
        if (actorCodes.contains(code) || actorCodes.contains("ops:admin")) return true;
        String[] seg = code.split(":");
        StringBuilder prefix = new StringBuilder();
        for (int i = 0; i < seg.length - 1; i++) {
            if (i > 0) prefix.append(':');
            prefix.append(seg[i]);
            if (actorCodes.contains(prefix + ":*")) return true;
        }
        return false;
    }

    /** C15：ops:admin 与 xxx:* 通配码为保留权限，仅超级管理员角色可持有。 */
    private static boolean isReservedPermissionCode(String permCode) {
        if (permCode == null) {
            return false;
        }
        return "ops:admin".equals(permCode) || permCode.endsWith(":*");
    }

    @Transactional(readOnly = true)
    public PageResult<OpsOperatorDto> listOperators(Long operatorId, int page, int size, String phone) {
        return self.listOperators(operatorId, page, size, phone, null);
    }

    @Transactional(readOnly = true)
    public PageResult<OpsOperatorDto> listOperators(Long operatorId, int page, int size, String phone,
                                                    String keyword) {
        permissionService.requireAnyPermission(operatorId, PERM_OPS_RBAC_ASSIGN, "ops:replenishment:edit");
        // page<0 / size<=0 此前 PageRequest 直接抛 IllegalArgument 变 500；钳制到合法区间
        var pageable = PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100));
        // keyword 优先（名称/手机号/编号）；phone 为旧调用方兼容，两者取交集由 Mapper 处理
        Page<UserInfo> users = userInfoRepository.findOperatorsOrderByUserIdDesc(
                CabinetConstants.ACCOUNT_TYPE_OPERATOR,
                CabinetConstants.OPERATOR_USER_ID_START,
                phone,
                keyword,
                pageable);
        // 外部82条 8-2：整页关系批量预载（角色/商户/部门各 2 查询），
        // 此前逐账号 toOperatorDto 每人 3+3N 查询，页大小 100 时 N+1 显著。
        OperatorRelations relations = preloadOperatorRelations(users.getContent());
        List<OpsOperatorDto> items = users.getContent().stream()
                .map(user -> toOperatorDto(user, relations))
                .toList();
        return new PageResult<>(items, users.getNumber(), users.getSize(), users.getTotalElements());
    }

    @Transactional
    public CreateOperatorResult createOperator(Long operatorId, CreateOpsOperatorRequest request) {
        permissionService.requirePermission(operatorId, "ops:rbac:assign:add");
        String phone = normalizePhone(request.phoneNumber());
        return runWithOperatorPhoneLock(phone, () -> doCreateOperator(operatorId, request, phone));
    }

    private CreateOperatorResult doCreateOperator(Long actorUserId, CreateOpsOperatorRequest request, String phone) {
        // CONCURRENCY: 外层 createOperator 已用 runWithOperatorPhoneLock(phone) 串行化；手机号唯一约束兜底
        if (userInfoRepository.findByPhoneNumber(phone).isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.PHONE_ALREADY_EXISTS);
        }
        // 密码改由服务端随机生成（满足 PasswordPolicy），管理员不再输入；配合 must_change_password 首登必改。
        String tempPassword = TempPasswordGenerator.generate();
        long newUserId = operatorUserIdAllocator.nextId();
        UserInfo user = new UserInfo();
        user.setUserId(newUserId);
        user.setAccountType(CabinetConstants.ACCOUNT_TYPE_OPERATOR);
        user.setPhoneNumber(phone);
        user.setName(request.name().trim());
        user.setVerified(true);
        user.setPasswordHash(passwordEncoder.encode(tempPassword));
        user.setMustChangePassword(true);
        user.setStatus(normalizeAccountStatus(request.status()));
        // 分配来的 id 必须 insert 不能 save：save() 见主键已存在会 updateById，序列滞后就变成静默覆盖别人的账号
        userInfoRepository.insert(user);

        UserAccount account = new UserAccount();
        account.setUserId(newUserId);
        account.setBalanceCents(0);
        userAccountRepository.insert(account);

        if (request.roleIds() != null && !request.roleIds().isEmpty()) {
            replaceUserRoles(actorUserId, newUserId, request.roleIds());
        }
        if (request.deptIds() != null || request.primaryDeptId() != null) {
            departmentService.replaceUserDepartments(newUserId, request.deptIds(), request.primaryDeptId());
        }
        auditService.appendLog(actorUserId, "OPS_OPERATOR_CREATE", "USER", String.valueOf(newUserId),
                "phone=" + PhoneMask.mask(phone) + ",name=" + user.getName());
        // tempPassword 仅本次返回（一次性回显/短信），绝不写日志、不落库明文。
        return new CreateOperatorResult(toOperatorDto(user), tempPassword);
    }

    @Transactional
    public OpsOperatorDto updateOperator(Long operatorId, Long userId, UpdateOpsOperatorRequest request) {
        permissionService.requirePermission(operatorId, "ops:rbac:assign:edit");
        // 锁序固定 账号锁→手机号占用锁；填了新号才占锁，锁内复查占用防与注册/建号并发双占。
        return runWithOperatorLock(userId, () ->
                request.phoneNumber() == null || request.phoneNumber().isBlank()
                        ? doUpdateOperator(operatorId, userId, request)
                        : runWithOperatorPhoneLock(normalizePhone(request.phoneNumber()),
                                () -> doUpdateOperator(operatorId, userId, request)));
    }

    private OpsOperatorDto doUpdateOperator(Long operatorId, Long userId, UpdateOpsOperatorRequest request) {
        ensureOperatorAccount(userId);
        // 目标保护补齐：此前只挡停用超管，非超管持 assign:edit 仍可改超管姓名/部门，
        // 甚至把超管手机号换绑到自己控制的号码（验证码发往新号、自己能收）再走找回密码接管。
        if (userHasRoleKey(userId, ADMIN) && !userHasRoleKey(operatorId, ADMIN)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权修改超级管理员账号");
        }
        UserInfo user = userInfoRepository.findByIdForUpdate(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.USER_NOT_FOUND));
        // 手机号留空=保持原号（编辑弹窗里列表给的是脱敏号，不能回传）；要换绑才填新号并验证短信
        String phone = request.phoneNumber() == null || request.phoneNumber().isBlank()
                ? user.getPhoneNumber()
                : normalizePhone(request.phoneNumber());
        boolean phoneChanged = !phone.equals(user.getPhoneNumber());
        if (phoneChanged) {
            // 外部82条 8-1：换绑先验操作者本人当前密码（与改密同口径），再验新号短信；
            // 只验新号短信时持 assign:edit 者可把他人号换到自己号码再找回密码接管。
            // 先验密码后验短信，密码错不烧短信验证码。
            verifyActorCurrentPassword(operatorId, userId, user, request.currentPassword());
            // C14：换绑手机号必须先校验发往新号码的短信验证码
            verifyPhoneChangeSmsCode(phone, request.phoneSmsCode());
        }
        userInfoRepository.findByPhoneNumber(phone).ifPresent(existing -> {
            if (!existing.getUserId().equals(userId)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.PHONE_ALREADY_EXISTS);
            }
        });
        user.setPhoneNumber(phone);
        user.setName(request.name().trim());
        if (request.status() != null && !request.status().isBlank()) {
            String status = normalizeAccountStatus(request.status());
            if (INACTIVE.equals(status)) {
                if (userId.equals(operatorId)) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.CANNOT_DISABLE_SELF);
                }
                // C16（AU-047）：与 disableOperator 对齐——PUT 旁路不得禁用超级管理员账号
                if (userHasRoleKey(userId, ADMIN)) {
                    throw new ResponseStatusException(HttpStatus.FORBIDDEN, "不允许禁用/重置超级管理员账号");
                }
            }
            if (INACTIVE.equals(status)) bumpUserEpochQuietly(userId);
            user.setStatus(status);
        }
        if (phoneChanged && !userId.equals(operatorId)) {
            // 他人手机号被换绑：作废其全部旧会话（与重置密码同口径），防旧会话继续操作。
            bumpUserEpochQuietly(userId);
        }
        userInfoRepository.save(user);
        if (request.deptIds() != null || request.primaryDeptId() != null) {
            departmentService.replaceUserDepartments(userId, request.deptIds(), request.primaryDeptId());
        }
        auditService.appendLog(operatorId, "OPS_OPERATOR_UPDATE", "USER", String.valueOf(userId),
                "phone=" + PhoneMask.mask(phone) + ",name=" + user.getName()
                        + (user.getStatus() == null ? "" : ",status=" + user.getStatus()));
        return toOperatorDto(user);
    }

    @Transactional
    public void disableOperator(Long operatorId, Long userId) {
        permissionService.requirePermission(operatorId, "ops:rbac:assign:disable");
        runWithOperatorLock(userId, () -> {
            doDisableOperator(operatorId, userId);
            return null;
        });
    }

    private void doDisableOperator(Long operatorId, Long userId) {
        ensureOperatorAccount(userId);
        if (userId.equals(operatorId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.CANNOT_DISABLE_SELF);
        }
        // C16：超级管理员账号不允许被其他运营禁用
        if (userHasRoleKey(userId, ADMIN)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "不允许禁用/重置超级管理员账号");
        }
        UserInfo user = userInfoRepository.findByIdForUpdate(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.USER_NOT_FOUND));
        user.setStatus(INACTIVE);
        userInfoRepository.save(user);
        bumpUserEpochQuietly(userId);
        auditService.appendLog(operatorId, "OPS_OPERATOR_DISABLE", "USER", String.valueOf(userId), null);
    }

    /** 管理员重置他人运营账号密码；禁止重置自己（请走个人中心）。临时密码由服务端随机生成并一次性返回。 */
    @Transactional
    public CreateOperatorResult resetOperatorPassword(Long operatorId, Long userId) {
        permissionService.requirePermission(operatorId, "ops:rbac:assign:reset-password");
        return runWithOperatorLock(userId, () -> doResetOperatorPassword(operatorId, userId));
    }

    private CreateOperatorResult doResetOperatorPassword(Long operatorId, Long userId) {
        ensureOperatorAccount(userId);
        // 重置他人密码＝账号接管级高危动作，收窄到仅超级管理员。
        // 超管唯一，故不存在「重置比自己权限高的号」的越权面；普通管理员改走「建号/忘记密码」自助链路。
        if (!userHasRoleKey(operatorId, ADMIN)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "仅超级管理员可重置他人密码");
        }
        if (userId.equals(operatorId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.CANNOT_RESET_OWN_PASSWORD);
        }
        // C16：超级管理员账号不允许被其他运营重置密码
        if (userHasRoleKey(userId, ADMIN)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "不允许禁用/重置超级管理员账号");
        }
        // 与建号对齐：管理员不再手输新密码，服务端生成随机临时密码（满足 PasswordPolicy），
        // 后台一次性回显 + 尽力短信下发；首登强制改密。
        String tempPassword = TempPasswordGenerator.generate();
        UserInfo user = userInfoRepository.findByIdForUpdate(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.USER_NOT_FOUND));
        // 重置他人密码属账号接管级动作：先 bump 会话纪元作废其全部旧 token（旧 token 不带 mc，不 bump 会绕过首登改密）
        bumpUserEpochQuietly(userId);
        user.setPasswordHash(passwordEncoder.encode(tempPassword));
        user.setMustChangePassword(true);
        userInfoRepository.save(user);
        auditService.appendLog(operatorId, "OPS_OPERATOR_RESET_PASSWORD", "USER", String.valueOf(userId), null);
        return new CreateOperatorResult(toOperatorDto(user), tempPassword);
    }
    @Transactional
    public void changeMyPassword(Long operatorId, ChangePasswordRequest request) {
        // 个人中心自助端点没有功能权限码，但必须先确认是运营账号：
        // 否则消费者 JWT 也能走这条 /api/v2/ops/** 路径改自己的密码（实测 2026-10-29）。
        permissionService.requireOperator(operatorId);
        runWithOperatorLock(operatorId, () -> {
            doChangeMyPassword(operatorId, request);
            return null;
        });
    }

    private void doChangeMyPassword(Long operatorId, ChangePasswordRequest request) {
        String newPassword = request.newPassword();
        // CB-021：原仅查长度，统一走 PasswordPolicy（仅新设/改密生效，不锁存量）
        PasswordPolicy.validate(newPassword);
        UserInfo user = userInfoRepository.findByIdForUpdate(operatorId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.USER_NOT_FOUND));
        String hash = user.getPasswordHash();
        if (hash == null || hash.isBlank() || !passwordEncoder.matches(request.oldPassword(), hash)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "原密码错误");
        }
        // 与商户侧 changeOwnPassword 对齐：新密码不得与原密码相同，避免用临时密码原样「改密」绕过首登强制改密
        if (passwordEncoder.matches(newPassword, hash)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "新密码不能与当前密码相同");
        }
        // 统一会话失效（与商户侧 changeOwnPassword 一致）：先 bump 纪元再改密，旧 token 全作废；
        // 必须在密码落库之前——若 bump 失败用户只是多输一次，反之密码已换而旧会话仍活才是风险敞口。
        bumpUserEpochQuietly(operatorId);
        user.setPasswordHash(passwordEncoder.encode(newPassword));
        // 首登强制改密：自助改密即视为已满足，解除待改密态（前端改密后重新登录，签发不带 mc 的新 token）
        user.setMustChangePassword(false);
        userInfoRepository.save(user);
        // MA-072：自助改密此前零留痕——他人重置有 OPS_OPERATOR_RESET_PASSWORD，自己改却查不到，
        // 账号接管链（先改密再操作）在审计页上断了一截。不落任何密码材料。
        auditService.appendLog(operatorId, "OPS_OPERATOR_PWD_CHANGE", "USER",
                String.valueOf(operatorId), "自助修改密码");
    }

    @Transactional(readOnly = true)
    public OpsUserRolesDto getUserRoles(Long operatorId, Long userId) {
        // 批次 Q：柜机范围子码角色要能在用户详情页看到自己负责的范围（与 CompetitiveGapService 写侧同形）
        permissionService.requireAnyPermission(operatorId, PERM_OPS_RBAC_ASSIGN_DEVICE, PERM_OPS_RBAC_ASSIGN);
        ensureOperatorAccount(userId);
        List<Long> roleIds = userRoleRepository.findByIdUserId(userId).stream()
                .map(ur -> ur.getId().getRoleId())
                .toList();
        Set<String> perms = permissionRepository.findPermCodesByUserId(userId);
        return new OpsUserRolesDto(userId, roleIds, perms.stream().toList());
    }

    @Transactional
    public OpsUserRolesDto assignRoles(Long operatorId, Long userId, List<Long> roleIds) {
        permissionService.requirePermission(operatorId, "ops:rbac:assign:role");
        return runWithOperatorLock(userId, () -> {
            ensureOperatorAccount(userId);
            replaceUserRoles(operatorId, userId, roleIds);
            return self.getUserRoles(operatorId, userId);
        });
    }

    private void replaceUserRoles(Long actorUserId, Long userId, List<Long> roleIds) {
        // 最后超管保护的并发面：两名超管同时互摘时各自的 operator 锁互不阻塞，
        // 计数检查与摘除必须在同一把全局锁内串行，否则双双通过检查后 admin 持有者归零。
        // 角色分配是低频操作，整段串行可接受；锁服务未注入（单测直调）时直跑。
        if (distributedLockService == null) {
            doReplaceUserRoles(actorUserId, userId, roleIds);
            return;
        }
        runWithRoleKeyLock(ADMIN, () -> {
            doReplaceUserRoles(actorUserId, userId, roleIds);
            return null;
        });
    }

    private void doReplaceUserRoles(Long actorUserId, Long userId, List<Long> roleIds) {
        // P1-36（2026-12-04）：目标保护——非超管不得变更超管的角色集合。
        // 此前只挡「授予 ADMIN」（下文的 assigningAdmin 判定），却没挡「摘掉目标超管」：
        // roleIds == null 的清空分支直接 deleteByIdUserId，任何有 ops:rbac:assign:role 的人
        // 都能把超管摘成权限真空。同类 doDisableOperator / resetOperatorPassword 都有目标保护，
        // 这里缺一条。注意判据是**目标**是否超管，而不是「本次是否授予 ADMIN」。
        boolean actorIsAdmin = userHasRoleKey(actorUserId, ADMIN);
        if (!actorIsAdmin && userHasRoleKey(userId, ADMIN)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "无权变更超级管理员的角色");
        }
        if (roleIds == null) {
            requireNotLastAdminRemoval(userId, false);
            userRoleRepository.deleteByIdUserId(userId);
            auditService.appendLog(actorUserId, "OPS_USER_ROLE_ASSIGN", "USER", String.valueOf(userId),
                    "roles=(清空)");
            return;
        }
        boolean assigningAdmin = false;
        java.util.ArrayList<OpsRole> resolved = new java.util.ArrayList<>();
        for (Long roleId : roleIds) {
            OpsRole role = roleRepository.findById(roleId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            ApiMessages.INVALID_REQUEST + "：roleId=" + roleId));
            if (ADMIN.equals(role.getRoleKey())) {
                assigningAdmin = true;
            }
            resolved.add(role);
        }
        if (assigningAdmin && !actorIsAdmin) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, ApiMessages.CANNOT_ASSIGN_ADMIN_ROLE);
        }
        // 防转授（与 assignRolePermissions 同口径）：非超管只能新授「其全部运营权限
        // 自己都持有」的既有角色。此前只拦 admin，持 assign:role 的弱权账号可把
        // 财务/系统等强权角色授给自己或新建账号（新建还回临时密码）直接提权。
        // 目标已持有的角色保留不查（重存既有分配不被操作者权限子集误伤）。
        if (!actorIsAdmin) {
            requireActorCanGrantNewRoles(actorUserId, userId, resolved);
        }
        requireNotLastAdminRemoval(userId, assigningAdmin);
        // CB-101：反方向同样要拦——已绑商户的账号不能直接授予超管，否则立刻变成
        // 「绑了但商户端进不去」的脏状态（读路径对 admin 一票否决），运营只能靠猜。
        if (assigningAdmin && !userMerchantRepository.findByIdUserId(userId).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该账号已绑定商户，不能直接授予超级管理员（超管为全局范围，商户绑定会被忽略）：请先解除商户绑定");
        }
        // CB-101：货柜范围同理——admin 会整段跳过货柜范围，授 admin 前必须先清回「全部」。
        if (assigningAdmin && merchantScopeService.hasNarrowingDeviceScope(userId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该账号已配置货柜范围，不能直接授予超级管理员（超管会忽略货柜范围）：请先把货柜范围改回「全部」");
        }
        boolean platformReplenisher = resolved.stream()
                .anyMatch(r -> ROLE_KEY_REPLENISHER.equals(r.getRoleKey()));
        boolean merchantReplenisher = resolved.stream()
                .anyMatch(r -> ROLE_KEY_MERCHANT_REPLENISHER.equals(r.getRoleKey()));
        if (platformReplenisher && merchantReplenisher) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "平台补货员与商户补货员一般只选其一：共用小程序，靠商户范围区分自营/加盟任务");
        }
        userRoleRepository.deleteByIdUserId(userId);
        StringBuilder roleKeys = new StringBuilder();
        // MA-071：重复 roleId 撞复合主键 500，按 roleId 去重
        java.util.List<OpsRole> distinctRoles = resolved.stream()
                .collect(java.util.stream.Collectors.toMap(OpsRole::getRoleId, r -> r, (a, b) -> a, java.util.LinkedHashMap::new))
                .values().stream().toList();
        for (OpsRole role : distinctRoles) {
            userRoleRepository.insert(new OpsUserRole(userId, role.getRoleId()));
            if (roleKeys.length() > 0) {
                roleKeys.append(',');
            }
            roleKeys.append(role.getRoleKey());
        }
        auditService.appendLog(actorUserId, "OPS_USER_ROLE_ASSIGN", "USER", String.valueOf(userId),
                "roles=" + roleKeys);
    }

    /**
     * 防转授：非超管新授角色时，角色的每个运营权限码都须操作者本人持有
     * （精确或通配覆盖，判据 {@link #actorHoldsCode} 与 assignRolePermissions 同源）。
     * 保留权限（ops:admin / xxx:*）操作者不可能合法持有（自定义角色本就禁挂），
     * 一并被此判据挡下。目标已持有的角色跳过：那是保留存量，不是本次转授。
     */
    private void requireActorCanGrantNewRoles(Long actorUserId, Long userId,
                                              java.util.List<OpsRole> resolved) {
        java.util.Set<Long> beforeRoleIds = userRoleRepository.findByIdUserId(userId).stream()
                .map(ur -> ur.getId().getRoleId())
                .collect(java.util.stream.Collectors.toSet());
        java.util.Set<String> actorCodes = permissionRepository.findPermCodesByUserId(actorUserId);
        // 一次批量取全部待授角色的权限定义，避免「角色 × 权限」双层循环里逐条 findById（N+1）
        java.util.Map<Long, List<Long>> perRolePermissionIds = new java.util.LinkedHashMap<>();
        java.util.Set<Long> permissionIds = new java.util.LinkedHashSet<>();
        for (OpsRole role : resolved) {
            if (beforeRoleIds.contains(role.getRoleId())) {
                continue;
            }
            List<Long> ids = rolePermissionRepository.findPermissionIdsByRoleId(role.getRoleId());
            List<Long> safeIds = ids == null ? List.of() : ids;
            perRolePermissionIds.put(role.getRoleId(), safeIds);
            permissionIds.addAll(safeIds);
        }
        if (permissionIds.isEmpty()) {
            return;
        }
        java.util.Map<Long, OpsPermission> permissionById = permissionRepository
                .selectBatchIds(permissionIds)
                .stream()
                .collect(java.util.stream.Collectors.toMap(
                        OpsPermission::getPermissionId, p -> p, (a, b) -> a));
        for (OpsRole role : resolved) {
            for (Long permissionId : perRolePermissionIds.getOrDefault(role.getRoleId(), List.of())) {
                OpsPermission permission = permissionById.get(permissionId);
                String code = permission == null ? null : permission.getPermCode();
                if (code != null && code.startsWith("ops:") && !actorHoldsCode(actorCodes, code)) {
                    throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                            "不能分配自己未持有全部权限的角色：" + role.getRoleKey() + "（缺 " + code + "）");
                }
            }
        }
    }

    /**
     * 最后超管保护（2026-12-25 太严放宽配套）：摘除后 admin 持有者须 ≥1，否则 409。
     * 此前超管可把自己/唯一另一超管摘掉，系统进入无人可管理权限状态只能改库。
     * 持有者口径 = ACTIVE 账号 + ACTIVE admin 角色（findUserIdsByRoleKey），
     * 已禁用账号不算可用超管。调用方须在 replaceUserRoles 的全局锁内（并发互摘串行）。
     */
    private void requireNotLastAdminRemoval(Long userId, boolean assigningAdmin) {
        if (assigningAdmin || !userHasRoleKey(userId, ADMIN)) {
            return;
        }
        List<Long> holders = permissionRepository == null
                ? List.of()
                : permissionRepository.findUserIdsByRoleKey(ADMIN);
        long others = holders == null ? 0
                : holders.stream().filter(id -> id != null && !id.equals(userId)).distinct().count();
        if (others < 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "不能摘除最后一个超级管理员：摘除后将无人可管理权限，请先授予另一账号超级管理员角色");
        }
    }

    private boolean userHasRoleKey(Long userId, String roleKey) {
        if (userId == null || roleKey == null || roleKey.isBlank()) {
            return false;
        }
        return userRoleRepository.findByIdUserId(userId).stream()
                .map(ur -> roleRepository.findById(ur.getId().getRoleId()))
                .flatMap(java.util.Optional::stream)
                .anyMatch(r -> roleKey.equals(r.getRoleKey()));
    }

    @Transactional(readOnly = true)
    public OpsUserMerchantsDto getUserMerchants(Long operatorId, Long userId) {
        permissionService.requireAnyPermission(operatorId, PERM_OPS_RBAC_ASSIGN_DEVICE, PERM_OPS_RBAC_ASSIGN);
        ensureOperatorAccount(userId);
        List<String> merchantIds = userMerchantRepository.findByIdUserId(userId).stream()
                .map(m -> m.getId().getMerchantId())
                .toList();
        return new OpsUserMerchantsDto(userId, merchantIds);
    }

    @Transactional
    public OpsUserMerchantsDto assignMerchants(Long operatorId, Long userId, List<String> merchantIds) {
        permissionService.requirePermission(operatorId, "ops:rbac:assign:merchant");
        return runWithOperatorLock(userId, () -> doAssignMerchants(operatorId, userId, merchantIds));
    }

    private OpsUserMerchantsDto doAssignMerchants(Long operatorId, Long userId, List<String> merchantIds) {
        ensureOperatorAccount(userId);
        // CB-101：全局范围（admin）账号不能再绑商户范围——写路径拦截。
        // 读路径 MerchantPortalGuard 对 admin 一票否决（403「超管请用运营后台」），
        // 且 allowedMerchantIds 对 admin 直接返回全部商户 ⇒ 绑定行对 admin 是无效脏数据，
        // 还会让日报/提现通知按绑定行 fan-out 给超管（2026-12-11 生产实锤 100000006）。
        // 空集合放行：那是解绑/清理动作，存量脏数据必须能通过界面清掉。
        boolean wantsBinding = merchantIds != null
                && merchantIds.stream().anyMatch(id -> id != null && !id.isBlank());
        if (wantsBinding && userHasRoleKey(userId, ADMIN)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "超级管理员账号已是全局范围，不能再绑定商户：若确需数据视角，请先摘掉超级管理员角色，或改用非超管账号");
        }
        Set<String> allowed = merchantScopeService.allowedMerchantIds(operatorId);
        // G2-11 ⑨：before 必须在 delete 之前取——本表是「整删整插」，删完就再也问不出原范围
        List<String> before = userMerchantRepository.findByIdUserId(userId).stream()
                .map(m -> m.getId().getMerchantId())
                .toList();
        userMerchantRepository.deleteByIdUserId(userId);
        List<String> after = new ArrayList<>();
        if (merchantIds != null) {
            // MA-071：重复 merchantId 撞复合主键 500，去重后幂等接受
            for (String merchantId : new java.util.LinkedHashSet<>(merchantIds)) {
                if (merchantId == null || merchantId.isBlank()) {
                    continue;
                }
                String id = merchantId.trim();
                if (!merchantRepository.existsById(id)) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            ApiMessages.INVALID_REQUEST + "：merchantId=" + id);
                }
                if (allowed != null && !allowed.contains(id)) {
                    throw new ResponseStatusException(HttpStatus.FORBIDDEN, ApiMessages.PERMISSION_DENIED);
                }
                OpsUserMerchant binding = new OpsUserMerchant(userId, id);
                binding.setCreatedBy(operatorId);
                userMerchantRepository.insert(binding);
                after.add(id);
            }
        }
        auditService.appendLog(operatorId, "OPS_USER_MERCHANT_ASSIGN", "USER", String.valueOf(userId),
                scopeAuditDetail(before, after));
        return self.getUserMerchants(operatorId, userId);
    }

    /**
     * G2-11 ⑦：按商户反查授权账号。此前只有「账号 → 商户」单向读面——扩权会静默扩散到下属
     * （子商户继承父级范围），却没有任何入口回答「这家商户现在还授权给谁」。
     */
    @Transactional(readOnly = true)
    public OpsMerchantUsersDto listMerchantUsers(Long operatorId, String merchantId) {
        // 与 controller 的 assign / assign:device 双轨对齐：只授 device 细分码的角色也能看范围
        permissionService.requireAnyPermission(operatorId, PERM_OPS_RBAC_ASSIGN, "ops:rbac:assign:device");
        Merchant merchant = requireMerchantInScope(operatorId, merchantId);
        List<OpsUserMerchant> bindings = userMerchantRepository.findByMerchantId(merchant.getMerchantId());
        Map<Long, UserInfo> users = new HashMap<>();
        for (UserInfo user : userInfoRepository.findAllById(
                bindings.stream().map(OpsUserMerchant::getUserId).distinct().toList())) {
            users.put(user.getUserId(), user);
        }
        Map<Long, String> creatorNames = new HashMap<>();
        for (UserInfo creator : userInfoRepository.findAllById(
                bindings.stream().map(OpsUserMerchant::getCreatedBy).filter(Objects::nonNull).distinct().toList())) {
            creatorNames.put(creator.getUserId(), creator.getName());
        }
        List<OpsMerchantUserDto> rows = new ArrayList<>();
        for (OpsUserMerchant binding : bindings) {
            UserInfo user = users.get(binding.getUserId());
            Long createdBy = binding.getCreatedBy();
            rows.add(new OpsMerchantUserDto(
                    binding.getUserId(),
                    user == null ? null : PhoneMask.mask(user.getPhoneNumber()),
                    user == null ? null : user.getName(),
                    user == null ? null : user.getStatus(),
                    createdBy,
                    createdBy == null ? null : creatorNames.getOrDefault(createdBy, String.valueOf(createdBy)),
                    binding.getCreatedAt()));
        }
        return new OpsMerchantUsersDto(merchant.getMerchantId(), merchant.getMerchantName(), rows);
    }

    /**
     * G2-11 ⑦：单行回收——只摘掉这一条绑定，不做自动级联。
     *
     * <p>刻意不回收下属账号的授权：子商户是独立授权事实，静默批量回收会误伤仍在履职的人；
     * 运营应在反查清单里逐个确认后再收。
     */
    @Transactional
    public OpsUserMerchantsDto revokeMerchant(Long operatorId, Long userId, String merchantId) {
        permissionService.requirePermission(operatorId, "ops:rbac:assign:merchant");
        return runWithOperatorLock(userId, () -> doRevokeMerchant(operatorId, userId, merchantId));
    }

    private OpsUserMerchantsDto doRevokeMerchant(Long operatorId, Long userId, String merchantId) {
        ensureOperatorAccount(userId);
        Merchant merchant = requireMerchantInScope(operatorId, merchantId);
        String id = merchant.getMerchantId();
        List<String> before = userMerchantRepository.findByIdUserId(userId).stream()
                .map(m -> m.getId().getMerchantId())
                .toList();
        if (!before.contains(id)) {
            // 幂等：未绑定视为已达终态；无变更不写审计
            return new OpsUserMerchantsDto(userId, before);
        }
        userMerchantRepository.deleteByIdUserIdAndMerchantId(userId, id);
        List<String> after = before.stream().filter(existing -> !existing.equals(id)).toList();
        auditService.appendLog(operatorId, "OPS_USER_MERCHANT_REVOKE", "USER", String.valueOf(userId),
                scopeAuditDetail(before, after));
        return new OpsUserMerchantsDto(userId, after);
    }

    /** 商户必须存在且落在操作者自己的数据范围内，否则反查/回收都会成为越权探针。 */
    private Merchant requireMerchantInScope(Long operatorId, String merchantId) {
        if (merchantId == null || merchantId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.INVALID_REQUEST);
        }
        String id = merchantId.trim();
        // 先判范围再查存在性：范围外商户无论是否存在一律 403，不作存在性探针。
        Set<String> allowed = merchantScopeService.allowedMerchantIds(operatorId);
        if (allowed != null && !allowed.contains(id)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, ApiMessages.PERMISSION_DENIED);
        }
        return merchantRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        ApiMessages.INVALID_REQUEST + "：merchantId=" + id));
    }

    /** 审计 detail 单侧字符上限：两侧 + 前缀须稳落在 {@link AdminAuditService} 的 512 截断兜底之内。 */
    private static final int SCOPE_AUDIT_SIDE_MAX = 200;

    /**
     * 商户范围变更的审计形态：{@code merchants=old->new}，与本仓既有的
     * {@code LineManagerService.update}（{@code field=old->new}）同源。
     * 包级可见供纯逻辑单测钉住格式与截断形态（不起 Spring、不连库）。
     */
    static String scopeAuditDetail(Collection<String> before, Collection<String> after) {
        return "merchants=" + scopeForAudit(before) + "->" + scopeForAudit(after);
    }

    /** 空集显式写成 {@code (空)}：旧形态 null→"(清空)"、空列表→空串，两种都读不出「清掉的是什么」。 */
    private static String scopeForAudit(Collection<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return "(空)";
        }
        String joined = String.join(",", ids.stream().sorted().toList());
        return joined.length() <= SCOPE_AUDIT_SIDE_MAX
                ? joined
                : joined.substring(0, SCOPE_AUDIT_SIDE_MAX) + "...(截断)";
    }

    @Transactional(readOnly = true)
    public Set<String> myPermissions(Long operatorId) {
        permissionService.requireOperator(operatorId);
        return permissionService.listPermCodes(operatorId);
    }

    /**
     * 系统中状态为 ACTIVE 的菜单/目录权限码，用于侧栏与路由门禁。
     * 停用菜单后即使持有 ops:admin 也不应再出现在导航中。
     */
    @Transactional(readOnly = true)
    public Set<String> activeNavPermissions(Long operatorId) {
        permissionService.requireOperator(operatorId);
        java.util.LinkedHashSet<String> codes = permissionRepository
                .findByStatusOrderBySortOrderAsc(CabinetConstants.PROMOTION_STATUS_ACTIVE).stream()
                .filter(p -> {
                    String t = p.getPermType();
                    return "C".equals(t) || "M".equals(t);
                })
                .map(OpsPermission::getPermCode)
                .filter(code -> code != null && !code.isBlank())
                .collect(java.util.stream.Collectors.toCollection(java.util.LinkedHashSet::new));
        // RBAC/菜单入口恒可达：即使存量行被停用（V639 恢复前/异常数据），导航也不藏恢复入口；
        // 是否真能进入仍由前端 hasPerm + 后端接口权限码双重判定，这里只保证不被菜单停用误藏。
        codes.add("ops:rbac:role");
        codes.add("ops:rbac:menu");
        codes.add("ops:rbac:assign");
        return codes;
    }

    @Transactional(readOnly = true)
    public OpsMeDto myProfile(Long operatorId) {
        permissionService.requireOperator(operatorId);
        UserInfo user = userInfoRepository.findById(operatorId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.USER_NOT_FOUND));
        List<Long> roleIds = userRoleRepository.findByIdUserId(operatorId).stream()
                .map(ur -> ur.getId().getRoleId())
                .toList();
        List<String> roleNames = roleIds.stream()
                .flatMap(id -> roleRepository.findById(id).stream())
                .map(OpsRole::getRoleName)
                .toList();
        int permCount = permissionRepository.findPermCodesByUserId(operatorId).size();
        boolean global = merchantScopeService.isGlobalScope(operatorId);
        List<String> merchantIds = global
                ? List.of()
                : userMerchantRepository.findByIdUserId(operatorId).stream()
                        .map(m -> m.getId().getMerchantId())
                        .toList();
        List<String> merchantNames = resolveMerchantNames(merchantIds);
        return new OpsMeDto(
                operatorId,
                user.getPhoneNumber(),
                user.getName(),
                user.getEmail(),
                resolveAvatarUrl(user.getAvatarUrl()),
                roleNames,
                permCount,
                global,
                merchantIds,
                merchantNames
        );
    }

    /**
     * 清库/附件被删后 user_info.avatar_url 可能悬空；对已失效的 ops-avatars 链接返回 null，避免侧栏反复 404。
     */
    private String resolveAvatarUrl(String avatarUrl) {
        if (avatarUrl == null || avatarUrl.isBlank()) {
            return null;
        }
        String trimmed = avatarUrl.trim();
        String prefix = "/api/v2/media/ops-avatars/";
        if (!trimmed.startsWith(prefix)) {
            return trimmed;
        }
        try {
            long fileId = Long.parseLong(trimmed.substring(prefix.length()).trim());
            FileAttachment row = fileAttachmentRepository.selectById(fileId);
            if (row == null || !FileAttachmentService.REF_OPS_AVATAR.equals(row.getRefType())) {
                return null;
            }
            return trimmed;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    /** 运营账号自助更新个人资料（姓名 / 手机 / 邮箱 / 头像）。 */
    @Transactional
    public OpsMeDto updateMyProfile(Long operatorId, UpdateOpsMeRequest request) {
        permissionService.requireOperator(operatorId);
        String phone = normalizePhone(request.phoneNumber());
        return runWithOperatorLock(operatorId, () -> runWithOperatorPhoneLock(phone,
                () -> doUpdateMyProfile(operatorId, request, phone))); 
    }

    private OpsMeDto doUpdateMyProfile(Long operatorId, UpdateOpsMeRequest request, String phone) {
        UserInfo user = userInfoRepository.findByIdForUpdate(operatorId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.USER_NOT_FOUND));
        if (!phone.equals(user.getPhoneNumber())) {
            // 外部82条 8-1：自助换绑先验本人当前密码（与改密同口径）再验新号短信；
            // 只验新号短信时盗用会话即可换绑到攻击者号码再找回密码接管。
            verifyActorCurrentPassword(operatorId, operatorId, user, request.currentPassword());
            // C14：换绑手机号必须先校验发往新号码的短信验证码
            verifyPhoneChangeSmsCode(phone, request.phoneSmsCode());
        }
        userInfoRepository.findByPhoneNumber(phone).ifPresent(existing -> {
            if (!existing.getUserId().equals(operatorId)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.PHONE_ALREADY_EXISTS);
            }
        });
        String name = request.name() == null ? "" : request.name().trim();
        if (name.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "姓名不能为空");
        }
        String email = blankToNull(request.email());
        String avatarUrl = blankToNull(request.avatarUrl());
        if (avatarUrl != null && avatarUrl.length() > 512) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "头像地址过长");
        }
        String oldPhone = user.getPhoneNumber();
        String oldName = user.getName();
        String oldEmail = user.getEmail();
        String oldAvatar = user.getAvatarUrl();
        user.setPhoneNumber(phone);
        user.setName(name);
        user.setEmail(email);
        user.setAvatarUrl(avatarUrl);
        userInfoRepository.save(user);
        // R13-MA-174：显式清列——updateById 跳 null，email/avatarUrl 清空后无法落库（M01 家族）。
        if (user.getEmail() == null) {
            userInfoRepository.update(null, Wrappers.<UserInfo>lambdaUpdate()
                    .eq(UserInfo::getUserId, operatorId)
                    .set(UserInfo::getEmail, null));
        }
        if (user.getAvatarUrl() == null) {
            userInfoRepository.update(null, Wrappers.<UserInfo>lambdaUpdate()
                    .eq(UserInfo::getUserId, operatorId)
                    .set(UserInfo::getAvatarUrl, null));
        }
        // S9 P2：运营自助改绑手机/资料此前无 admin 审计；只记变更项，不落手机号/邮箱原文。
        auditService.appendLog(operatorId, "OPS_PROFILE_UPDATE", "USER", String.valueOf(operatorId),
                "phoneChanged=" + !phone.equals(oldPhone)
                        + " nameChanged=" + !name.equals(oldName == null ? "" : oldName)
                        + " emailChanged=" + !java.util.Objects.equals(email, oldEmail)
                        + " avatarChanged=" + !java.util.Objects.equals(avatarUrl, oldAvatar));
        return myProfile(operatorId);
    }

    /**
     * C14：发送换绑手机验证码到新号码（运营登录态即可调用）。
     * 冷却 / 小时限频复用 {@link SmsCodeService} 既有节流。
     */
    public void sendPhoneChangeCode(Long operatorId, String phoneNumber) {
        permissionService.requireOperator(operatorId);
        smsCodeService.sendCode(normalizePhone(phoneNumber));
    }

    /**
     * 外部82条 8-1：换绑手机号的密码步进校验。验的是**操作者本人**当前密码
     * （管理员改他人号验管理员自己的，不是要目标账号密码），与自助改密同口径：
     * 缺失/哈希缺失/不匹配一律 400 fail-closed，不落任何密码材料。
     */
    private void verifyActorCurrentPassword(Long actorId, Long targetUserId,
                                            UserInfo targetUser, String currentPassword) {
        if (currentPassword == null || currentPassword.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "换绑手机号需提供当前登录密码");
        }
        UserInfo actor = actorId != null && actorId.equals(targetUserId)
                ? targetUser
                : userInfoRepository.findById(actorId).orElse(null);
        String hash = actor == null ? null : actor.getPasswordHash();
        if (hash == null || hash.isBlank() || !passwordEncoder.matches(currentPassword, hash)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "当前登录密码错误");
        }
    }

    /** C14：校验发往新手机号的短信验证码；缺失或不匹配抛业务异常。 */
    private void verifyPhoneChangeSmsCode(String newPhone, String smsCode) {
        if (smsCode == null || smsCode.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "换绑手机号需提供短信验证码");
        }
        if (!smsCodeService.verifyCode(newPhone, smsCode.trim())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.INVALID_CODE);
        }
    }

    private OpsOperatorDto toOperatorDto(UserInfo user) {
        List<Long> roleIds = userRoleRepository.findByIdUserId(user.getUserId()).stream()
                .map(ur -> ur.getId().getRoleId())
                .toList();
        List<String> roleNames = roleIds.stream()
                .flatMap(id -> roleRepository.findById(id).stream())
                .map(OpsRole::getRoleName)
                .toList();
        List<String> merchantIds = userMerchantRepository.findByIdUserId(user.getUserId()).stream()
                .map(m -> m.getId().getMerchantId())
                .toList();
        List<String> merchantNames = resolveMerchantNames(merchantIds);
        List<OpsUserDepartment> deptLinks = userDepartmentRepository.findByUserId(user.getUserId());
        List<Long> deptIds = deptLinks.stream().map(OpsUserDepartment::getDeptId).toList();
        List<String> deptNames = deptIds.stream()
                .map(id -> departmentRepository.findById(id)
                        .map(OpsDepartment::getDeptName)
                        .orElse(String.valueOf(id)))
                .toList();
        Long primaryDeptId = deptLinks.stream()
                .filter(ud -> Boolean.TRUE.equals(ud.getIsPrimary()))
                .map(OpsUserDepartment::getDeptId)
                .findFirst()
                .orElse(null);
        String primaryDeptName = primaryDeptId == null ? null
                : departmentRepository.findById(primaryDeptId).map(OpsDepartment::getDeptName).orElse(null);
        return buildOperatorDto(user, roleNames, roleIds, merchantIds, merchantNames,
                deptIds, deptNames, primaryDeptId, primaryDeptName);
    }

    /** 整页预载的关系快照（外部82条 8-2）；缺失名称的回退口径与逐账号版一致。 */
    private record OperatorRelations(
            Map<Long, List<Long>> roleIdsByUser,
            Map<Long, String> roleNameById,
            Map<Long, List<String>> merchantIdsByUser,
            Map<String, String> merchantNameById,
            Map<Long, List<OpsUserDepartment>> deptLinksByUser,
            Map<Long, String> deptNameById) {}

    private OperatorRelations preloadOperatorRelations(List<UserInfo> users) {
        List<Long> userIds = users.stream().map(UserInfo::getUserId).filter(Objects::nonNull).toList();
        Map<Long, List<Long>> roleIdsByUser = new HashMap<>();
        List<OpsUserRole> roleLinks = userIds.isEmpty() ? List.of()
                : userRoleRepository.findByIdUserIdIn(userIds);
        if (roleLinks != null) {
            for (OpsUserRole link : roleLinks) {
                if (link.getUserId() != null && link.getId() != null) {
                    roleIdsByUser.computeIfAbsent(link.getUserId(), k -> new ArrayList<>())
                            .add(link.getId().getRoleId());
                }
            }
        }
        Map<Long, String> roleNameById = new HashMap<>();
        Set<Long> roleIds = new java.util.LinkedHashSet<>();
        roleIdsByUser.values().forEach(roleIds::addAll);
        if (!roleIds.isEmpty()) {
            List<OpsRole> roles = roleRepository.selectBatchIds(roleIds);
            if (roles != null) {
                for (OpsRole role : roles) {
                    roleNameById.put(role.getRoleId(), role.getRoleName());
                }
            }
        }
        Map<Long, List<String>> merchantIdsByUser = new HashMap<>();
        List<OpsUserMerchant> merchantLinks = userIds.isEmpty() ? List.of()
                : userMerchantRepository.findByIdUserIdIn(userIds);
        if (merchantLinks != null) {
            for (OpsUserMerchant link : merchantLinks) {
                if (link.getUserId() != null && link.getId() != null) {
                    merchantIdsByUser.computeIfAbsent(link.getUserId(), k -> new ArrayList<>())
                            .add(link.getId().getMerchantId());
                }
            }
        }
        Map<String, String> merchantNameById = new HashMap<>();
        Set<String> merchantIds = new java.util.LinkedHashSet<>();
        merchantIdsByUser.values().forEach(merchantIds::addAll);
        if (!merchantIds.isEmpty() && merchantRepository != null) {
            List<Merchant> merchants = merchantRepository.selectBatchIds(merchantIds);
            if (merchants != null) {
                for (Merchant merchant : merchants) {
                    merchantNameById.put(merchant.getMerchantId(), merchant.getMerchantName());
                }
            }
        }
        Map<Long, List<OpsUserDepartment>> deptLinksByUser = new HashMap<>();
        List<OpsUserDepartment> deptLinks = userIds.isEmpty() ? List.of()
                : userDepartmentRepository.findByUserIdIn(userIds);
        if (deptLinks != null) {
            for (OpsUserDepartment link : deptLinks) {
                if (link.getUserId() != null) {
                    deptLinksByUser.computeIfAbsent(link.getUserId(), k -> new ArrayList<>()).add(link);
                }
            }
        }
        Map<Long, String> deptNameById = new HashMap<>();
        Set<Long> deptIds = new java.util.LinkedHashSet<>();
        deptLinksByUser.values().forEach(links -> links.forEach(l -> deptIds.add(l.getDeptId())));
        deptIds.remove(null);
        if (!deptIds.isEmpty()) {
            List<OpsDepartment> departments = departmentRepository.selectBatchIds(deptIds);
            if (departments != null) {
                for (OpsDepartment department : departments) {
                    deptNameById.put(department.getDeptId(), department.getDeptName());
                }
            }
        }
        return new OperatorRelations(roleIdsByUser, roleNameById, merchantIdsByUser,
                merchantNameById, deptLinksByUser, deptNameById);
    }

    private OpsOperatorDto toOperatorDto(UserInfo user, OperatorRelations relations) {
        List<Long> roleIds = relations.roleIdsByUser().getOrDefault(user.getUserId(), List.of());
        List<String> roleNames = roleIds.stream()
                .filter(relations.roleNameById()::containsKey)
                .map(relations.roleNameById()::get)
                .toList();
        List<String> merchantIds = relations.merchantIdsByUser().getOrDefault(user.getUserId(), List.of());
        List<String> merchantNames = merchantIds.stream()
                .map(id -> {
                    String name = relations.merchantNameById().get(id);
                    return name == null || name.isBlank() ? id : name;
                })
                .toList();
        List<OpsUserDepartment> deptLinks = relations.deptLinksByUser()
                .getOrDefault(user.getUserId(), List.of());
        List<Long> deptIds = deptLinks.stream().map(OpsUserDepartment::getDeptId).toList();
        List<String> deptNames = deptIds.stream()
                .map(id -> relations.deptNameById().getOrDefault(id, String.valueOf(id)))
                .toList();
        Long primaryDeptId = deptLinks.stream()
                .filter(ud -> Boolean.TRUE.equals(ud.getIsPrimary()))
                .map(OpsUserDepartment::getDeptId)
                .findFirst()
                .orElse(null);
        String primaryDeptName = primaryDeptId == null ? null
                : relations.deptNameById().get(primaryDeptId);
        return buildOperatorDto(user, roleNames, roleIds, merchantIds, merchantNames,
                deptIds, deptNames, primaryDeptId, primaryDeptName);
    }

    private OpsOperatorDto buildOperatorDto(UserInfo user, List<String> roleNames, List<Long> roleIds,
                                           List<String> merchantIds, List<String> merchantNames,
                                           List<Long> deptIds, List<String> deptNames,
                                           Long primaryDeptId, String primaryDeptName) {
        return new OpsOperatorDto(
                user.getUserId(),
                PhoneMask.mask(user.getPhoneNumber()),
                user.getName(),
                user.getStatus() == null || user.getStatus().isBlank() ? CabinetConstants.PROMOTION_STATUS_ACTIVE : user.getStatus(),
                roleNames,
                roleIds,
                merchantIds,
                merchantNames,
                deptIds,
                deptNames,
                primaryDeptId,
                primaryDeptName,
                user.getAccountType() == null || user.getAccountType().isBlank()
                        ? CabinetConstants.ACCOUNT_TYPE_OPERATOR
                        : user.getAccountType().trim().toUpperCase()
        );
    }

    private List<String> resolveMerchantNames(List<String> merchantIds) {
        if (merchantIds == null || merchantIds.isEmpty()) {
            return List.of();
        }
        return merchantIds.stream()
                .map(id -> merchantRepository.findById(id)
                        .map(m -> m.getMerchantName() == null || m.getMerchantName().isBlank()
                                ? id
                                : m.getMerchantName())
                        .orElse(id))
                .toList();
    }

    private void ensureOperatorAccount(Long userId) {
        if (userId == null || userId < CabinetConstants.OPERATOR_USER_ID_START) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.NOT_OPERATOR_ACCOUNT);
        }
        UserInfo target = userInfoRepository.findById(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.USER_NOT_FOUND));
        String type = target.getAccountType();
        if (type != null && !type.isBlank() && !CabinetConstants.ACCOUNT_TYPE_OPERATOR.equalsIgnoreCase(type.trim())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.NOT_OPERATOR_ACCOUNT);
        }
    }

    private static String normalizePhone(String phone) {
        if (phone == null || phone.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.INVALID_PHONE);
        }
        String normalized = phone.trim();
        if (!normalized.matches("1\\d{10}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.INVALID_PHONE);
        }
        return normalized;
    }

    private static String normalizeAccountStatus(String status) {
        if (status == null || status.isBlank()) {
            return CabinetConstants.PROMOTION_STATUS_ACTIVE;
        }
        String normalized = status.trim().toUpperCase();
        if (!CabinetConstants.PROMOTION_STATUS_ACTIVE.equals(normalized) && !INACTIVE.equals(normalized)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "账号状态仅支持 ACTIVE 或 INACTIVE");
        }
        return normalized;
    }

    private static String normalizeRoleStatus(String status) {
        if (status == null || status.isBlank()) {
            return CabinetConstants.PROMOTION_STATUS_ACTIVE;
        }
        String normalized = status.trim().toUpperCase();
        if (!CabinetConstants.PROMOTION_STATUS_ACTIVE.equals(normalized) && !INACTIVE.equals(normalized)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "角色状态仅支持 ACTIVE 或 INACTIVE");
        }
        return normalized;
    }

    private static OpsRoleDto toRoleDto(OpsRole role, int permCount) {
        return new OpsRoleDto(
                role.getRoleId(), role.getRoleKey(), role.getRoleName(),
                role.getStatus(), role.getRemark(), List.of(permCount + " 项权限"));
    }

    static String opsRoleLockKey(Long roleId) {
        return "ops:role:" + roleId;
    }

    static String opsRoleKeyLockKey(String roleKey) {
        return "ops:role:key:" + roleKey.trim().toLowerCase();
    }

    static String opsPermissionLockKey(Long permissionId) {
        return "ops:permission:" + permissionId;
    }

    static String opsPermissionCodeLockKey(String permCode) {
        return "ops:permission:code:" + permCode.trim();
    }

    static String opsOperatorLockKey(Long userId) {
        return "ops:operator:" + userId;
    }

    static String opsOperatorPhoneLockKey(String phone) {
        return PhoneOccupancyLockKeys.of(phone);
    }

    private <T> T runWithRoleLock(Long roleId, java.util.function.Supplier<T> action) {
        String key = opsRoleLockKey(roleId);
        if (!distributedLockService.tryLock(key, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "角色处理中，请稍后重试");
        }
        try {
            return action.get();
        } finally {
            distributedLockService.unlock(key);
        }
    }

    private <T> T runWithRoleKeyLock(String roleKey, java.util.function.Supplier<T> action) {
        String key = opsRoleKeyLockKey(roleKey);
        if (!distributedLockService.tryLock(key, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "角色处理中，请稍后重试");
        }
        try {
            return action.get();
        } finally {
            distributedLockService.unlock(key);
        }
    }

    private <T> T runWithPermissionLock(Long permissionId, java.util.function.Supplier<T> action) {
        String key = opsPermissionLockKey(permissionId);
        if (!distributedLockService.tryLock(key, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "菜单权限处理中，请稍后重试");
        }
        try {
            return action.get();
        } finally {
            distributedLockService.unlock(key);
        }
    }

    private <T> T runWithPermissionCodeLock(String permCode, java.util.function.Supplier<T> action) {
        String key = opsPermissionCodeLockKey(permCode);
        if (!distributedLockService.tryLock(key, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "菜单权限处理中，请稍后重试");
        }
        try {
            return action.get();
        } finally {
            distributedLockService.unlock(key);
        }
    }

    private <T> T runWithOperatorLock(Long userId, java.util.function.Supplier<T> action) {
        String key = opsOperatorLockKey(userId);
        if (!distributedLockService.tryLock(key, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "运营账号处理中，请稍后重试");
        }
        try {
            return action.get();
        } finally {
            distributedLockService.unlock(key);
        }
    }

    private <T> T runWithOperatorPhoneLock(String phone, java.util.function.Supplier<T> action) {
        String key = opsOperatorPhoneLockKey(phone);
        if (!distributedLockService.tryLock(key, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "运营账号处理中，请稍后重试");
        }
        try {
            return action.get();
        } finally {
            distributedLockService.unlock(key);
        }
    }
}
