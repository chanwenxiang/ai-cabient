package com.aicabinet.trade.service;

import com.aicabinet.common.constants.CabinetConstants;
import com.aicabinet.common.dto.CreateMerchantUserRequest;
import com.aicabinet.common.dto.MerchantTeamRoleDto;
import com.aicabinet.common.dto.MerchantUserDto;
import com.aicabinet.common.dto.ResetMerchantUserPasswordRequest;
import com.aicabinet.common.dto.UpdateMerchantUserRequest;
import com.aicabinet.common.util.PhoneMask;
import com.aicabinet.trade.domain.OpsUserMerchant;
import com.aicabinet.trade.domain.OpsUserRole;
import com.aicabinet.trade.domain.OpsRole;
import com.aicabinet.trade.domain.UserAccount;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.mapper.OpsRoleMapper;
import com.aicabinet.trade.mapper.OpsUserMerchantMapper;
import com.aicabinet.trade.mapper.OpsUserRoleMapper;
import com.aicabinet.trade.mapper.UserAccountMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.support.MerchantPortalGuard;
import com.aicabinet.trade.support.PasswordPolicy;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * 商户门户团队成员 / 角色管理（原 MerchantPortalService team 簇）。
 * Pass 3F G5：角色 ID 硬编码 6–12，须与 DB seed 对齐。
 */
@Service
public class MerchantTeamAdminService {

    private static final String MERCHANT_STORE_MANAGER = "merchant_store_manager";
    private static final String MERCHANT_REPLENISHER = "merchant_replenisher";
    private static final String MERCHANT_USERS_EDIT = "merchant:users:edit";
    private static final String MERCHANT_FINANCE = "merchant_finance";
    private static final String MERCHANT_STAFF = "merchant_staff";
    /** 2026-12-08：客服从「并到店员」改成独立角色（V555）。客诉/订单为主，不给现场作业权。 */
    private static final String MERCHANT_SERVICE = "merchant_service";
    private static final String MERCHANT_ADMIN = "merchant_admin";
    private static final String MERCHANT = "merchant";
    private static final String LITERAL = "成员不存在";

    /** G5 seed 对齐：商户相关角色主键。 */
    public static final long MERCHANT_ROLE_ID = 6L;
    public static final long MERCHANT_STAFF_ROLE_ID = 7L;
    public static final long MERCHANT_FINANCE_ROLE_ID = 8L;
    public static final long MERCHANT_STORE_MANAGER_ROLE_ID = 10L;
    public static final long MERCHANT_REPLENISHER_ROLE_ID = 11L;
    public static final long MERCHANT_SERVICE_ROLE_ID = 12L;

    private static final Set<String> MERCHANT_TEAM_ROLE_KEYS = Set.of(
            MERCHANT, MERCHANT_ADMIN, MERCHANT_STAFF, MERCHANT_FINANCE,
            MERCHANT_STORE_MANAGER, MERCHANT_REPLENISHER, MERCHANT_SERVICE
    );

    /** P1-10：停用团队成员后立刻作废其会话（否则被封禁的人还能用到 token 过期）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aicabinet.trade.auth.SessionRevocationService sessionRevocationService;

    private final PermissionService permissionService;
    private final MerchantPortalGuard merchantPortalGuard;
    private final MerchantFeaturePackService merchantFeaturePackService;
    private final UserInfoMapper userInfoRepository;
    private final UserAccountMapper userAccountRepository;
    private final OpsUserMerchantMapper userMerchantRepository;
    private final OpsUserRoleMapper userRoleRepository;
    private final OpsRoleMapper roleRepository;
    private final AdminAuditService auditService;
    private final PasswordEncoder passwordEncoder;
    private final OperatorUserIdAllocator operatorUserIdAllocator;
    private final DistributedLockService distributedLockService;
    private com.aicabinet.trade.mapper.MerchantRoleTemplateMapper roleTemplateMapper;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setRoleTemplateMapper(com.aicabinet.trade.mapper.MerchantRoleTemplateMapper roleTemplateMapper) {
        this.roleTemplateMapper = roleTemplateMapper;
    }

    public MerchantTeamAdminService(PermissionService permissionService,
                                    MerchantPortalGuard merchantPortalGuard,
                                    MerchantFeaturePackService merchantFeaturePackService,
                                    UserInfoMapper userInfoRepository,
                                    UserAccountMapper userAccountRepository,
                                    OpsUserMerchantMapper userMerchantRepository,
                                    OpsUserRoleMapper userRoleRepository,
                                    OpsRoleMapper roleRepository,
                                    AdminAuditService auditService,
                                    PasswordEncoder passwordEncoder,
                                    OperatorUserIdAllocator operatorUserIdAllocator,
                                    DistributedLockService distributedLockService) {
        this.permissionService = permissionService;
        this.merchantPortalGuard = merchantPortalGuard;
        this.merchantFeaturePackService = merchantFeaturePackService;
        this.userInfoRepository = userInfoRepository;
        this.userAccountRepository = userAccountRepository;
        this.userMerchantRepository = userMerchantRepository;
        this.userRoleRepository = userRoleRepository;
        this.roleRepository = roleRepository;
        this.auditService = auditService;
        this.passwordEncoder = passwordEncoder;
        this.operatorUserIdAllocator = operatorUserIdAllocator;
        this.distributedLockService = distributedLockService;
    }

    @Transactional(readOnly = true)
    public List<MerchantUserDto> listTeamUsers(Long userId) {
        permissionService.requirePermission(userId, "merchant:users:list");
        merchantPortalGuard.requireAccess(userId);
        Set<String> merchants = merchantFeaturePackService.allowedMerchantIdsForPack(
                userId, MerchantFeaturePacks.TEAM);
        if (merchants == null || merchants.isEmpty()) {
            return List.of();
        }
        Set<Long> userIds = userMerchantRepository.findByMerchantIdIn(merchants).stream()
                .map(m -> m.getId().getUserId())
                .collect(Collectors.toSet());
        if (userIds.isEmpty()) {
            return List.of();
        }
        return userInfoRepository.findByUserIdIn(new ArrayList<>(userIds)).stream()
                .sorted(Comparator.comparing(UserInfo::getUserId))
                .map(u -> toMerchantUserDto(u, u.getUserId().equals(userId)))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<MerchantTeamRoleDto> listTeamRoles(Long userId) {
        permissionService.requireAnyPermission(userId, "merchant:users:invite", MERCHANT_USERS_EDIT);
        merchantPortalGuard.requireAccess(userId);
        // 固定 5 角色为底（2026-12-02 修复：角色集合属于权限体系，不随「推荐岗位」模板增减；
        // 此前模板驱动「全有或全无」，seed 只映射 3 条 ⇒ 商户端可邀请角色从 5 缩成 3，
        // 现有「商户管理员/店员」成员无法再被授予同名角色）
        List<MerchantTeamRoleDto> roles = new ArrayList<>(List.of(
                new MerchantTeamRoleDto(MERCHANT, "商户管理员", "全量经营与团队管理"),
                new MerchantTeamRoleDto(MERCHANT_STORE_MANAGER, "店长", "现场+经营只读，可看团队"),
                new MerchantTeamRoleDto(MERCHANT_FINANCE, "财务", "结算对账与钱包只读"),
                new MerchantTeamRoleDto(MERCHANT_REPLENISHER, "补货员", "柜机补货与库存"),
                new MerchantTeamRoleDto(MERCHANT_STAFF, "店员", "通用只读协同"),
                new MerchantTeamRoleDto(MERCHANT_SERVICE, "客服", "客诉处理与订单查询")));
        if (roleTemplateMapper != null) {
            // 推荐岗位模板只做展示增强：permission_hint 命中团队角色键的模板覆盖名称/描述，
            // 命中不到的模板（如客服/仓库员，hint 是权限码串）忽略，不再影响角色集合本身
            Map<String, MerchantTeamRoleDto> override = new java.util.LinkedHashMap<>();
            for (com.aicabinet.trade.domain.MerchantRoleTemplate t : roleTemplateMapper.findAllOrdered()) {
                String roleKey = t.getPermissionHint() == null ? "" : t.getPermissionHint().trim();
                if (!MERCHANT_TEAM_ROLE_KEYS.contains(roleKey) || override.containsKey(roleKey)) {
                    continue;
                }
                String name = t.getTemplateName() == null || t.getTemplateName().isBlank()
                        ? roleKey : t.getTemplateName().trim();
                String desc = t.getDescription() == null ? "" : t.getDescription().trim();
                override.put(roleKey, new MerchantTeamRoleDto(roleKey, name, desc));
            }
            for (int i = 0; i < roles.size(); i++) {
                MerchantTeamRoleDto o = override.get(roles.get(i).roleKey());
                if (o != null) {
                    roles.set(i, o);
                }
            }
        }
        return roles;
    }

    @Transactional
    public MerchantUserDto updateTeamUser(Long operatorId, Long targetUserId, UpdateMerchantUserRequest request) {
        permissionService.requirePermission(operatorId, MERCHANT_USERS_EDIT);
        merchantPortalGuard.requireAccess(operatorId);
        return runWithTeamUserLock(targetUserId, () -> doUpdateTeamUser(operatorId, targetUserId, request));
    }

    private MerchantUserDto doUpdateTeamUser(Long operatorId, Long targetUserId, UpdateMerchantUserRequest request) {
        UserInfo target = userInfoRepository.findByIdForUpdate(targetUserId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, LITERAL));
        assertTeamMemberAccess(operatorId, targetUserId);
        if (request.displayName() != null && !request.displayName().isBlank()) {
            target.setName(request.displayName().trim());
        }
        if (request.roleKey() != null && !request.roleKey().isBlank()) {
            if (targetUserId.equals(operatorId)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不能修改自己的角色");
            }
            long roleId = resolveMerchantRoleId(request.roleKey());
            boolean demotingAdmin = isAdminUser(targetUserId) && roleId != MERCHANT_ROLE_ID;
            if (demotingAdmin) {
                assertNotLastActiveAdmin(targetUserId);
            }
            String oldRoleKey = resolveMerchantRoleKey(targetUserId);
            userRoleRepository.deleteByIdUserId(targetUserId);
            userRoleRepository.insert(new OpsUserRole(targetUserId, roleId));
            // V605：改角色即作废会话（同停用/重置密码先例），旧 token 的权限快照不得继续生效。
            if (!oldRoleKey.equals(resolveMerchantRoleKey(targetUserId))
                    && sessionRevocationService != null) {
                sessionRevocationService.bumpUserEpochQuietly(targetUserId);
            }
        }
        userInfoRepository.save(target);
        auditService.appendLog(operatorId, "MERCHANT_USER_UPDATE", "USER", String.valueOf(targetUserId),
                "role=" + request.roleKey() + ",name=" + request.displayName());
        return toMerchantUserDto(target, false);
    }

    @Transactional
    public MerchantUserDto disableTeamUser(Long operatorId, Long targetUserId) {
        permissionService.requirePermission(operatorId, "merchant:users:disable");
        merchantPortalGuard.requireAccess(operatorId);
        if (targetUserId.equals(operatorId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不能停用自己");
        }
        return runWithTeamUserLock(targetUserId, () -> doDisableTeamUser(operatorId, targetUserId));
    }

    private MerchantUserDto doDisableTeamUser(Long operatorId, Long targetUserId) {
        UserInfo target = userInfoRepository.findByIdForUpdate(targetUserId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, LITERAL));
        assertTeamMemberAccess(operatorId, targetUserId);
        // V605：至少保留一名在职管理员，停用最后一名管理员直接拒绝。
        assertNotLastActiveAdmin(targetUserId);
        target.setStatus("INACTIVE"); 
        userInfoRepository.save(target);
        // P1-10：停用即作废该用户全部会话
        if (sessionRevocationService != null) {
            sessionRevocationService.bumpUserEpochQuietly(targetUserId);
        }
        auditService.appendLog(operatorId, "MERCHANT_USER_DISABLE", "USER", String.valueOf(targetUserId), null);
        return toMerchantUserDto(target, false);
    }

    @Transactional
    public MerchantUserDto enableTeamUser(Long operatorId, Long targetUserId) {
        // M16：与停用同权限（merchant:users:disable），防低权限成员复活被停用账号。
        permissionService.requirePermission(operatorId, "merchant:users:disable");
        merchantPortalGuard.requireAccess(operatorId);
        return runWithTeamUserLock(targetUserId, () -> doEnableTeamUser(operatorId, targetUserId));
    }

    private MerchantUserDto doEnableTeamUser(Long operatorId, Long targetUserId) {
        UserInfo target = userInfoRepository.findByIdForUpdate(targetUserId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, LITERAL));
        assertTeamMemberAccess(operatorId, targetUserId);
        target.setStatus(CabinetConstants.PROMOTION_STATUS_ACTIVE);
        userInfoRepository.save(target);
        auditService.appendLog(operatorId, "MERCHANT_USER_ENABLE", "USER", String.valueOf(targetUserId), null);
        return toMerchantUserDto(target, false);
    }

    @Transactional
    public MerchantUserDto resetTeamUserPassword(Long operatorId, Long targetUserId,
                                                 ResetMerchantUserPasswordRequest request) {
        permissionService.requirePermission(operatorId, "merchant:users:reset-password");
        merchantPortalGuard.requireAccess(operatorId);
        // CB-021：原仅查「至少 6 位」（连上限都没有），统一走 PasswordPolicy
        PasswordPolicy.validate(request.password());
        return runWithTeamUserLock(targetUserId, () -> doResetTeamUserPassword(operatorId, targetUserId, request));
    }

    private MerchantUserDto doResetTeamUserPassword(Long operatorId, Long targetUserId,
                                                    ResetMerchantUserPasswordRequest request) {
        UserInfo target = userInfoRepository.findByIdForUpdate(targetUserId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, LITERAL));
        assertTeamMemberAccess(operatorId, targetUserId);
        // P1-10：重置成员密码属账号接管级动作，先 bump 会话纪元作废其全部旧 token，再落新密码
        if (sessionRevocationService != null) {
            sessionRevocationService.bumpUserEpochQuietly(targetUserId);
        }
        target.setPasswordHash(passwordEncoder.encode(request.password()));
        // 他人代设的密码只是临时密码：与运营侧建号/重置对齐，置首登强制改密，
        // 否则设密人长期知晓成员口令、「初始/临时」文案与实际不符。
        // 自重置（API 直调）是本人自选密码，视为已改密，与短信自助重置口径一致。
        target.setMustChangePassword(!targetUserId.equals(operatorId));
        userInfoRepository.save(target);
        auditService.appendLog(operatorId, "MERCHANT_USER_RESET_PASSWORD", "USER", String.valueOf(targetUserId), null);
        return toMerchantUserDto(target, targetUserId.equals(operatorId));
    }

    @Transactional
    public MerchantUserDto createTeamUser(Long userId, CreateMerchantUserRequest request) {
        permissionService.requirePermission(userId, "merchant:users:invite");
        merchantPortalGuard.requireAccess(userId);
        if (request.phoneNumber() == null || request.phoneNumber().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "手机号不能为空");
        }
        // CB-021：原仅查「至少 6 位」，统一走 PasswordPolicy
        PasswordPolicy.validate(request.password());
        String phone = request.phoneNumber().trim();
        return runWithTeamPhoneLock(phone, () -> doCreateTeamUser(userId, request, phone));
    }

    private MerchantUserDto doCreateTeamUser(Long userId, CreateMerchantUserRequest request, String phone) {
        if (userInfoRepository.findByPhoneNumber(phone).isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该手机号已注册");
        }
        Set<String> merchants = merchantFeaturePackService.allowedMerchantIdsForPack(
                userId, MerchantFeaturePacks.TEAM);
        if (merchants == null || merchants.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "该商户未开通对应功能包");
        }
        // M15（外部82条）：邀请此前把新成员绑定到邀请人全部 TEAM 商户——在 A 店邀请的
        // 店员自动获得 B/C 店全部数据范围。收窄到邀请商户：传 merchantId 校验归属只绑它；
        // 未传且多商户拒绝并引导先切组织；单商户绑它（旧客户端兼容）。
        String inviteMerchantId = request.merchantId() == null ? null : request.merchantId().trim();
        if (inviteMerchantId != null && !inviteMerchantId.isEmpty()) {
            if (!merchants.contains(inviteMerchantId)) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权为该商户邀请成员");
            }
            merchants = Set.of(inviteMerchantId);
        } else if (merchants.size() > 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "当前账号绑定多个商户，请先切换到要邀请成员的组织再邀请");
        }
        long newUserId = operatorUserIdAllocator.nextId();

        UserInfo user = new UserInfo();
        user.setUserId(newUserId);
        user.setAccountType(CabinetConstants.ACCOUNT_TYPE_OPERATOR);
        user.setPhoneNumber(phone);
        user.setName(request.displayName() != null && !request.displayName().isBlank()
                ? request.displayName().trim() : "商户成员");
        // AU-184（2026-10-18 批次 5）：verified 是实名认证结论，商户管理员自助建号无实名凭据，
        // 硬写 true = 未实名主体借子账号绕过提现实名校验（WithdrawEligibilityService 只判 isVerified）。
        // 实名只能由实名认证服务写入；提现门槛同时已按商户主体实名联系人收紧（对账简报）。
        user.setVerified(false);
        user.setStatus(CabinetConstants.PROMOTION_STATUS_ACTIVE);
        user.setPasswordHash(passwordEncoder.encode(request.password()));
        // 管理员代设的初始密码只是临时密码：首登强制改密（同运营侧建号），
        // 避免邀请人长期知晓成员口令。
        user.setMustChangePassword(true);
        // 同 OpsRbacService.doCreateOperator：分配来的 id 只允许 insert，撞号必须报错回滚而不是覆盖已有账号
        userInfoRepository.insert(user);

        UserAccount account = new UserAccount();
        account.setUserId(newUserId);
        account.setBalanceCents(0);
        userAccountRepository.insert(account);

        long roleId = resolveMerchantRoleId(request.roleKey());
        userRoleRepository.insert(new OpsUserRole(newUserId, roleId));
        for (String merchantId : merchants) {
            // V410：绑定行记操作人，否则「商户自助建号」这条路径授的权在库里查不到是谁授的
            OpsUserMerchant binding = new OpsUserMerchant(newUserId, merchantId);
            binding.setCreatedBy(userId);
            userMerchantRepository.insert(binding);
        }
        auditService.appendLog(userId, "MERCHANT_USER_CREATE", "USER", String.valueOf(newUserId),
                "phone=" + PhoneMask.mask(phone) + ",role=" + request.roleKey());
        return toMerchantUserDto(user, false);
    }

    /**
     * V605 owner 转让：当前商户管理员把管理员角色转给同商户在职成员，自己降为店员。
     * 系统无独立 owner 列，商户管理员（roleId=6）即 owner 语义。先升目标、再降自己，
     * 同事务内任一商户都不会出现零管理员；双方会话纪元都 bump，旧权限快照立即失效。
     * 角色是全局单角色：若转让人在其它商户是唯一管理员，转让整体拒绝（防连带失管）。
     */
    @Transactional
    public MerchantUserDto transferOwnership(Long operatorId, Long targetUserId) {
        permissionService.requirePermission(operatorId, MERCHANT_USERS_EDIT);
        merchantPortalGuard.requireAccess(operatorId);
        if (targetUserId == null || targetUserId.equals(operatorId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不能把管理员转让给自己");
        }
        long first = Math.min(operatorId, targetUserId);
        long second = Math.max(operatorId, targetUserId);
        return runWithTeamUserLock(first,
                () -> runWithTeamUserLock(second, () -> doTransferOwnership(operatorId, targetUserId)));
    }

    private MerchantUserDto doTransferOwnership(Long operatorId, Long targetUserId) {
        UserInfo target = userInfoRepository.findByIdForUpdate(targetUserId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, LITERAL));
        assertTeamMemberAccess(operatorId, targetUserId);
        if (!isAdminUser(operatorId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "仅商户管理员可转让管理员角色");
        }
        if (!CabinetConstants.PROMOTION_STATUS_ACTIVE.equals(target.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "只能转让给在职成员");
        }
        // 先升目标为管理员，再校验转让人在各商户降权后仍至少有一名管理员，最后降自己。
        userRoleRepository.deleteByIdUserId(targetUserId);
        userRoleRepository.insert(new OpsUserRole(targetUserId, MERCHANT_ROLE_ID));
        Set<String> operatorMerchants = userMerchantRepository.findByIdUserId(operatorId).stream()
                .map(m -> m.getId().getMerchantId())
                .collect(Collectors.toSet());
        for (String merchantId : operatorMerchants) {
            if (countActiveAdmins(merchantId, operatorId) == 0) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "转让后商户 " + merchantId + " 将无管理员，请先为该商户指定另一名管理员");
            }
        }
        userRoleRepository.deleteByIdUserId(operatorId);
        userRoleRepository.insert(new OpsUserRole(operatorId, MERCHANT_STAFF_ROLE_ID));
        if (sessionRevocationService != null) {
            sessionRevocationService.bumpUserEpochQuietly(targetUserId);
            sessionRevocationService.bumpUserEpochQuietly(operatorId);
        }
        auditService.appendLog(operatorId, "MERCHANT_OWNER_TRANSFER", "USER", String.valueOf(targetUserId),
                "from=" + operatorId + ",to=" + targetUserId);
        return toMerchantUserDto(target, false);
    }

    private boolean isAdminUser(Long userId) {
        String roleKey = resolveMerchantRoleKey(userId);
        return MERCHANT.equals(roleKey) || MERCHANT_ADMIN.equals(roleKey);
    }

    /**
     * 商户管理员判定（roleKey=merchant/merchant_admin，与 owner 转让同口径）。
     * 供结算单确认/异议等「仅商户管理员」写入口复用；财务/店长/店员/客服均不算。
     */
    public boolean isMerchantAdmin(Long userId) {
        return userId != null && isAdminUser(userId);
    }

    /** V605：停用/降权最后一名在职管理员时拒绝（按目标绑定的每个商户逐一校验）。 */
    private void assertNotLastActiveAdmin(Long targetUserId) {
        if (!isAdminUser(targetUserId)) {
            return;
        }
        Set<String> merchants = userMerchantRepository.findByIdUserId(targetUserId).stream()
                .map(m -> m.getId().getMerchantId())
                .collect(Collectors.toSet());
        for (String merchantId : merchants) {
            if (countActiveAdmins(merchantId, targetUserId) == 0) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "商户至少保留一名管理员，请先指定或转让给另一名成员");
            }
        }
    }

    /** 某商户在职管理员数（可排除一人，用于停用/降权/转让后的存量校验）。 */
    private long countActiveAdmins(String merchantId, Long excludeUserId) {
        Set<Long> boundUserIds = userMerchantRepository.findByMerchantId(merchantId).stream()
                .map(m -> m.getId().getUserId())
                .filter(id -> excludeUserId == null || !excludeUserId.equals(id))
                .collect(Collectors.toSet());
        if (boundUserIds.isEmpty()) {
            return 0;
        }
        Set<Long> activeUserIds = userInfoRepository.findByUserIdIn(new ArrayList<>(boundUserIds)).stream()
                .filter(u -> CabinetConstants.PROMOTION_STATUS_ACTIVE.equals(u.getStatus()))
                .map(UserInfo::getUserId)
                .collect(Collectors.toSet());
        if (activeUserIds.isEmpty()) {
            return 0;
        }
        List<OpsUserRole> activeUserRoles = userRoleRepository.findByIdUserIdIn(activeUserIds).stream()
                .filter(ur -> activeUserIds.contains(ur.getId().getUserId()))
                .toList();
        // 角色批量点查（禁逐条 findById N+1）。
        Map<Long, String> roleKeyById = activeUserRoles.isEmpty() ? Map.of()
                : roleRepository.selectBatchIds(activeUserRoles.stream()
                                .map(ur -> ur.getId().getRoleId()).distinct().toList())
                        .stream().collect(Collectors.toMap(
                                OpsRole::getRoleId, OpsRole::getRoleKey, (a, b) -> a));
        return activeUserRoles.stream()
                .filter(ur -> {
                    long roleId = ur.getId().getRoleId();
                    if (roleId == MERCHANT_ROLE_ID) {
                        return true;
                    }
                    String key = roleKeyById.getOrDefault(roleId, "");
                    return MERCHANT.equals(key) || MERCHANT_ADMIN.equals(key);
                })
                .map(ur -> ur.getId().getUserId())
                .distinct()
                .count();
    }

    private void assertTeamMemberAccess(Long operatorId, Long targetUserId) {
        Set<String> merchants = merchantFeaturePackService.allowedMerchantIdsForPack(
                operatorId, MerchantFeaturePacks.TEAM);
        if (merchants == null || merchants.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "该商户未开通对应功能包");
        }
        Set<String> targetMerchants = userMerchantRepository.findByIdUserId(targetUserId).stream()
                .map(m -> m.getId().getMerchantId())
                .collect(Collectors.toSet());
        boolean overlap = targetMerchants.stream().anyMatch(merchants::contains);
        if (!overlap) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权管理该成员");
        }
    }

    private MerchantUserDto toMerchantUserDto(UserInfo user, boolean self) {
        String roleKey = resolveMerchantRoleKey(user.getUserId());
        String roleName = switch (roleKey) {
            case MERCHANT -> "商户管理员";
            case MERCHANT_STORE_MANAGER -> "店长";
            case MERCHANT_FINANCE -> "财务";
            case MERCHANT_REPLENISHER -> "补货员";
            case MERCHANT_STAFF -> "店员";
            case MERCHANT_SERVICE -> "客服";
            default -> roleKey;
        };
        return new MerchantUserDto(
                user.getUserId(),
                // 脱敏车道：团队成员电话仅本人看全，他人后端脱敏（此前商户管理员可批量拿全号）
                self ? user.getPhoneNumber() : PhoneMask.mask(user.getPhoneNumber()),
                user.getName(),
                roleKey,
                roleName,
                user.getStatus() == null ? CabinetConstants.PROMOTION_STATUS_ACTIVE : user.getStatus(),
                self
        );
    }

    /** G5：硬编码 roleId 6–11，与 seed 对齐；变更须同步迁移。 */
    public long resolveMerchantRoleId(String roleKey) {
        if (roleKey == null || roleKey.isBlank()) {
            return MERCHANT_STAFF_ROLE_ID;
        }
        String key = roleKey.trim().toLowerCase(Locale.ROOT);
        return switch (key) {
            case MERCHANT, MERCHANT_ADMIN -> MERCHANT_ROLE_ID;
            case MERCHANT_FINANCE -> MERCHANT_FINANCE_ROLE_ID;
            case MERCHANT_STORE_MANAGER -> MERCHANT_STORE_MANAGER_ROLE_ID;
            case MERCHANT_REPLENISHER -> MERCHANT_REPLENISHER_ROLE_ID;
            case MERCHANT_STAFF -> MERCHANT_STAFF_ROLE_ID;
            case MERCHANT_SERVICE -> MERCHANT_SERVICE_ROLE_ID;
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不支持的角色: " + roleKey);
        };
    }

    private String resolveMerchantRoleKey(Long userId) {
        // 角色批量点查（禁逐条 findById N+1）；命中顺序仍按用户角色行序。
        List<OpsUserRole> userRoles = userRoleRepository.findByIdUserId(userId);
        Map<Long, String> roleKeyById = userRoles.isEmpty() ? Map.of()
                : roleRepository.selectBatchIds(userRoles.stream()
                                .map(ur -> ur.getId().getRoleId()).distinct().toList())
                        .stream().collect(Collectors.toMap(
                                OpsRole::getRoleId, OpsRole::getRoleKey, (a, b) -> a));
        return userRoles.stream()
                .map(ur -> roleKeyById.get(ur.getId().getRoleId()))
                .filter(java.util.Objects::nonNull)
                .filter(MERCHANT_TEAM_ROLE_KEYS::contains)
                .map(key -> MERCHANT_ADMIN.equals(key) ? MERCHANT : key)
                .findFirst()
                .orElse(MERCHANT_STAFF);
    }

    /** 邀请成员手机号锁（门面/并发测试兼容入口）。 */
    public static String merchantTeamPhoneLockKey(String phone) {
        return PhoneOccupancyLockKeys.of(phone);
    }

    private <T> T runWithTeamUserLock(long targetUserId, Supplier<T> action) {
        return runWithLock(AccountService.userAccountLockKey(targetUserId), "成员处理中，请稍后重试", action);
    }

    private <T> T runWithTeamPhoneLock(String phone, Supplier<T> action) {
        return runWithLock(merchantTeamPhoneLockKey(phone), "成员邀请处理中，请稍后重试", action);
    }

    private <T> T runWithLock(String lockKey, String busyMessage, Supplier<T> action) {
        if (!distributedLockService.tryLock(lockKey, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, busyMessage);
        }
        try {
            return action.get();
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            distributedLockService.unlock(lockKey);
        }
    }

}
