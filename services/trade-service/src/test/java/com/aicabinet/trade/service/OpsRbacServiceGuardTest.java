package com.aicabinet.trade.service;

import com.aicabinet.common.dto.CreateOpsPermissionRequest;
import com.aicabinet.common.dto.ChangePasswordRequest;
import com.aicabinet.common.dto.OpsOperatorDto;
import com.aicabinet.common.dto.UpdateOpsMeRequest;
import com.aicabinet.common.dto.UpdateOpsOperatorRequest;
import com.aicabinet.trade.domain.OpsPermission;
import com.aicabinet.trade.domain.OpsRole;
import com.aicabinet.trade.domain.OpsUserRole;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.mapper.OpsDepartmentMapper;
import com.aicabinet.trade.mapper.OpsPermissionMapper;
import com.aicabinet.trade.mapper.OpsRoleMapper;
import com.aicabinet.trade.mapper.OpsRolePermissionMapper;
import com.aicabinet.trade.mapper.OpsUserDepartmentMapper;
import com.aicabinet.trade.mapper.OpsUserMerchantMapper;
import com.aicabinet.trade.mapper.OpsUserRoleMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.sms.SmsCodeService;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * C14 / C15 / C16 / H65：运营换绑手机短信校验、保留权限禁分配、超管保护、通配权限码禁创建。
 */
@ExtendWith(MockitoExtension.class)
class OpsRbacServiceGuardTest {

    static {
        // 显式清列走 Wrappers.<UserInfo>lambdaUpdate()，单测无 Spring 需先注册 lambda 列缓存
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""), UserInfo.class);
    }

    private static final Long ACTOR = 100_000_001L;
    private static final Long TARGET = 100_000_002L;

    @Mock private OpsRoleMapper roleRepository;
    @Mock private OpsPermissionMapper permissionRepository;
    @Mock private OpsRolePermissionMapper rolePermissionRepository;
    @Mock private OpsUserRoleMapper userRoleRepository;
    @Mock private OpsUserMerchantMapper userMerchantRepository;
    @Mock private com.aicabinet.trade.mapper.MerchantMapper merchantRepository;
    @Mock private PermissionService permissionService;
    @Mock private MerchantScopeService merchantScopeService;
    @Mock private UserInfoMapper userInfoRepository;
    @Mock private DistributedLockService distributedLockService;
    @Mock private OpsUserDepartmentMapper userDepartmentRepository;
    @Mock private OpsDepartmentMapper departmentRepository;
    @Mock private AdminAuditService auditService;
    @Mock private SmsCodeService smsCodeService;
    @Mock private org.springframework.security.crypto.password.PasswordEncoder passwordEncoder;

    private OpsRbacService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        org.mockito.Mockito.lenient().when(userInfoRepository.findById(org.mockito.ArgumentMatchers.anyLong())).thenAnswer(inv -> java.util.Optional.of(new com.aicabinet.trade.domain.UserInfo()));
        // lenient：sendPhoneChangeCode 用 requireOperator，不经过 requirePermission
        org.mockito.Mockito.lenient().doNothing().when(permissionService).requirePermission(anyLong(), anyString());
        service = new OpsRbacService(roleRepository, permissionRepository, rolePermissionRepository,
                userRoleRepository, userMerchantRepository, merchantRepository, permissionService, merchantScopeService,
                userInfoRepository, null, null, passwordEncoder, distributedLockService, null,
                userDepartmentRepository, departmentRepository, null, auditService, smsCodeService, null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        // 运营账号/手机号统一占用锁：fail-closed 下未命中的锁 key 会直接 409，单测统一放行
        org.mockito.Mockito.lenient().when(distributedLockService
                        .tryLock(org.mockito.ArgumentMatchers.anyString(),
                                org.mockito.ArgumentMatchers.anyLong(),
                                org.mockito.ArgumentMatchers.anyLong()))
                .thenReturn(true);
    }

    private void allowLock(String key) {
        when(distributedLockService.tryLock(key, 60L, 5L)).thenReturn(true);
    }

    private static OpsRole role(long roleId, String roleKey) {
        OpsRole role = new OpsRole();
        role.setRoleId(roleId);
        role.setRoleKey(roleKey);
        return role;
    }

    private static OpsPermission permission(long id, String code) {
        OpsPermission p = new OpsPermission();
        p.setPermissionId(id);
        p.setPermCode(code);
        return p;
    }

    private static UserInfo operator(long userId, String phone) {
        UserInfo user = new UserInfo();
        user.setUserId(userId);
        user.setPhoneNumber(phone);
        user.setPasswordHash("hash-" + userId); 
        user.setName("运营");
        user.setStatus("ACTIVE");
        user.setAccountType("OPERATOR");
        return user;
    }

    // ── C15：保留权限不可分配给自定义角色 ─────────────────────────────────

    @Test
    void assignRolePermissions_rejectsOpsAdminForCustomRole() {
        allowLock(OpsRbacService.opsRoleLockKey(5L));
        when(roleRepository.findByIdForUpdate(5L)).thenReturn(Optional.of(role(5L, "CUSTOM")));
        doNothing().when(rolePermissionRepository).deleteByIdRoleId(5L);
        when(permissionRepository.findById(7L)).thenReturn(Optional.of(permission(7L, "ops:admin")));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.assignRolePermissions(ACTOR, 5L, List.of(7L)));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertEquals("保留权限不可分配给自定义角色", ex.getReason());
        verify(rolePermissionRepository, never()).insert(any());
    }

    @Test
    void assignRolePermissions_rejectsWildcardCodeForCustomRole() {
        allowLock(OpsRbacService.opsRoleLockKey(5L));
        when(roleRepository.findByIdForUpdate(5L)).thenReturn(Optional.of(role(5L, "CUSTOM")));
        doNothing().when(rolePermissionRepository).deleteByIdRoleId(5L);
        when(permissionRepository.findById(8L)).thenReturn(Optional.of(permission(8L, "ops:user:*")));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.assignRolePermissions(ACTOR, 5L, List.of(8L)));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertEquals("保留权限不可分配给自定义角色", ex.getReason());
    }

    // ── C16：超管禁用/重置保护 ────────────────────────────────────────────

    @Test
    void disableOperator_rejectsAdminTarget() {
        allowLock(OpsRbacService.opsOperatorLockKey(TARGET));
        org.mockito.Mockito.lenient().when(userInfoRepository.existsById(TARGET)).thenReturn(true);
        when(userRoleRepository.findByIdUserId(TARGET)).thenReturn(List.of(new OpsUserRole(TARGET, 1L)));
        when(roleRepository.findById(1L)).thenReturn(Optional.of(role(1L, "admin")));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.disableOperator(ACTOR, TARGET));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        assertEquals("不允许禁用/重置超级管理员账号", ex.getReason());
        verify(userInfoRepository, never()).save(any());
    }

    @Test
    void resetOperatorPassword_rejectsAdminTarget() {
        allowLock(OpsRbacService.opsOperatorLockKey(TARGET));
        org.mockito.Mockito.lenient().when(userInfoRepository.existsById(TARGET)).thenReturn(true);
        // 新逻辑：手动重置仅超管可发起；ACTOR 须为超管才能走到「目标为超管」的 C16 守卫
        when(userRoleRepository.findByIdUserId(ACTOR)).thenReturn(List.of(new OpsUserRole(ACTOR, 1L)));
        when(userRoleRepository.findByIdUserId(TARGET)).thenReturn(List.of(new OpsUserRole(TARGET, 1L)));
        when(roleRepository.findById(1L)).thenReturn(Optional.of(role(1L, "admin")));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.resetOperatorPassword(ACTOR, TARGET));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        assertEquals("不允许禁用/重置超级管理员账号", ex.getReason());
    }

    @Test
    void disableOperator_nonAdmin_targetAudited() {
        allowLock(OpsRbacService.opsOperatorLockKey(TARGET));
        org.mockito.Mockito.lenient().when(userInfoRepository.existsById(TARGET)).thenReturn(true);
        when(userRoleRepository.findByIdUserId(TARGET)).thenReturn(List.of());
        when(userInfoRepository.findByIdForUpdate(TARGET)).thenReturn(Optional.of(operator(TARGET, "13900000002")));

        service.disableOperator(ACTOR, TARGET);

        verify(userInfoRepository).save(any());
        verify(auditService).appendLog(eq(ACTOR), eq("OPS_OPERATOR_DISABLE"),
                eq("USER"), eq(String.valueOf(TARGET)), any());
    }

    /**
     * AU-047（审计 B-8 S-02）：PUT 编辑运营时把 status 传 INACTIVE 是禁用操作的旁路 ——
     * DELETE 路径有 C16 超管守卫，PUT 必须同守卫，否则持 assign:edit 者可停用超管。
     *（复核更正：禁自禁在 PUT 路径 :463 本已存在，S-02 的「无禁自身校验」表述偏宽，
     * 唯缺的是 C16 超管守卫。）
     */
    @Test
    void updateOperator_statusInactiveOnAdminTarget_rejected() {
        allowLock(OpsRbacService.opsOperatorLockKey(TARGET));
        UserInfo admin = operator(TARGET, "13900000002");
        org.mockito.Mockito.lenient().when(userInfoRepository.existsById(TARGET)).thenReturn(true);
        when(userRoleRepository.findByIdUserId(TARGET)).thenReturn(List.of(new OpsUserRole(TARGET, 1L)));
        when(roleRepository.findById(1L)).thenReturn(Optional.of(role(1L, "admin")));
        org.mockito.Mockito.lenient().when(userInfoRepository.findByIdForUpdate(TARGET)).thenReturn(Optional.of(admin));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.updateOperator(ACTOR, TARGET, new UpdateOpsOperatorRequest(
                        null, "运营", "INACTIVE", null, null, null)));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verify(userInfoRepository, never()).save(any());
    }

    // ── H65：运行时禁止创建通配 / 内置权限码 ─────────────────────────────

    @Test
    void createPermission_rejectsWildcardCode() {
        allowLock(OpsRbacService.opsPermissionCodeLockKey("ops:user:*"));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.createPermission(ACTOR, new CreateOpsPermissionRequest(
                        0L, "ops:user:*", "用户通配", "F", null, 1, null)));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verify(permissionRepository, never()).save(any());
    }

    @Test
    void createPermission_rejectsReservedOpsAdminCode() {
        allowLock(OpsRbacService.opsPermissionCodeLockKey("ops:admin"));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.createPermission(ACTOR, new CreateOpsPermissionRequest(
                        0L, "ops:admin", "超管", "F", null, 1, null)));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertEquals("系统内置权限不可创建", ex.getReason());
    }

    @Test
    void createPermission_acceptsConcreteSegmentedCode() {
        allowLock(OpsRbacService.opsPermissionCodeLockKey("ops:user:export"));
        when(permissionRepository.findByPermCode("ops:user:export")).thenReturn(Optional.empty());
        when(roleRepository.findByRoleKey("admin")).thenReturn(Optional.empty());

        service.createPermission(ACTOR, new CreateOpsPermissionRequest(
                0L, "ops:user:export", "用户导出", "F", null, 1, null));

        verify(permissionRepository).save(any());
    }

    // ── C14：换绑手机号需短信验证码 ───────────────────────────────────────

    @Test
    void updateMyProfile_phoneChangedWithoutSmsCode_rejected() {
        allowLock(OpsRbacService.opsOperatorLockKey(ACTOR));
        when(userInfoRepository.findByIdForUpdate(ACTOR)).thenReturn(Optional.of(operator(ACTOR, "13900000001")));
        when(passwordEncoder.matches("actor-pass", "hash-" + ACTOR)).thenReturn(true);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.updateMyProfile(ACTOR, new UpdateOpsMeRequest(
                        "13900000002", "新名字", null, null, null, "actor-pass")));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertEquals("换绑手机号需提供短信验证码", ex.getReason());
    }

    /** 外部82条 8-1：只验新号短信不够——缺当前密码直接拒绝，且不烧短信验证码。 */
    @Test
    void updateMyProfile_phoneChangedWithoutCurrentPassword_rejected() {
        allowLock(OpsRbacService.opsOperatorLockKey(ACTOR));
        when(userInfoRepository.findByIdForUpdate(ACTOR)).thenReturn(Optional.of(operator(ACTOR, "13900000001")));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.updateMyProfile(ACTOR, new UpdateOpsMeRequest(
                        "13900000002", "新名字", null, null, "123456")));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertEquals("换绑手机号需提供当前登录密码", ex.getReason());
        verify(smsCodeService, never()).verifyCode(anyString(), anyString());
    }

    /** 外部82条 8-1：当前密码错误拒绝换绑，短信验证码不被消费。 */
    @Test
    void updateMyProfile_phoneChangedWithWrongCurrentPassword_rejected() {
        allowLock(OpsRbacService.opsOperatorLockKey(ACTOR));
        when(userInfoRepository.findByIdForUpdate(ACTOR)).thenReturn(Optional.of(operator(ACTOR, "13900000001")));
        when(passwordEncoder.matches("wrong-pass", "hash-" + ACTOR)).thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.updateMyProfile(ACTOR, new UpdateOpsMeRequest(
                        "13900000002", "新名字", null, null, "123456", "wrong-pass")));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertEquals("当前登录密码错误", ex.getReason());
        verify(smsCodeService, never()).verifyCode(anyString(), anyString());
    }

    @Test
    void updateMyProfile_phoneChangedWithWrongSmsCode_rejected() {
        allowLock(OpsRbacService.opsOperatorLockKey(ACTOR));
        when(userInfoRepository.findByIdForUpdate(ACTOR)).thenReturn(Optional.of(operator(ACTOR, "13900000001")));
        when(passwordEncoder.matches("actor-pass", "hash-" + ACTOR)).thenReturn(true);
        when(smsCodeService.verifyCode("13900000002", "000000")).thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.updateMyProfile(ACTOR, new UpdateOpsMeRequest(
                        "13900000002", "新名字", null, null, "000000", "actor-pass")));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
    }

    @Test
    void updateMyProfile_phoneUnchanged_noSmsRequired() {
        allowLock(OpsRbacService.opsOperatorLockKey(ACTOR));
        UserInfo user = operator(ACTOR, "13900000001");
        when(userInfoRepository.findByIdForUpdate(ACTOR)).thenReturn(Optional.of(user));
        when(userInfoRepository.findById(ACTOR)).thenReturn(Optional.of(user));
        when(userInfoRepository.findByPhoneNumber("13900000001")).thenReturn(Optional.of(user));
        stubOperatorDtoLookups();

        service.updateMyProfile(ACTOR, new UpdateOpsMeRequest(
                "13900000001", "新名字", null, null, null));

        verify(smsCodeService, never()).verifyCode(anyString(), anyString());
        verify(userInfoRepository).save(user);
    }

    @Test
    void updateOperator_phoneChangedWithValidSmsCode_succeeds() {
        allowLock(OpsRbacService.opsOperatorLockKey(TARGET));
        UserInfo user = operator(TARGET, "13900000001");
        org.mockito.Mockito.lenient().when(userInfoRepository.existsById(TARGET)).thenReturn(true);
        when(userInfoRepository.findByIdForUpdate(TARGET)).thenReturn(Optional.of(user));
        // 外部82条 8-1：验操作者本人密码（ACTOR），不是目标账号密码
        when(userInfoRepository.findById(ACTOR)).thenReturn(Optional.of(operator(ACTOR, "13900000009")));
        when(passwordEncoder.matches("actor-pass", "hash-" + ACTOR)).thenReturn(true);
        when(smsCodeService.verifyCode("13900000002", "123456")).thenReturn(true);
        when(userInfoRepository.findByPhoneNumber("13900000002")).thenReturn(Optional.empty());
        stubOperatorDtoLookups();

        OpsOperatorDto dto = service.updateOperator(ACTOR, TARGET, new UpdateOpsOperatorRequest(
                "13900000002", "新名字", null, null, null, "123456", "actor-pass"));

        assertEquals("新名字", dto.name());
        verify(userInfoRepository).save(user);
    }

    @Test
    void sendPhoneChangeCode_sendsToNewPhoneViaSmsService() {
        doNothing().when(permissionService).requireOperator(ACTOR);

        service.sendPhoneChangeCode(ACTOR, " 13900000002 ");

        verify(smsCodeService).sendCode("13900000002");
    }

    /**
     * 2026-10-29 实测：消费者 JWT 打 {@code PUT /api/v2/ops/admin/rbac/me/password}
     * 回 400「原密码错误」——已经进到业务逻辑，没被运营身份拦住。
     * 自助端点没有功能权限码，但运营身份必须在动锁/查库之前就校验。
     */
    @Test
    void changeMyPassword_rejectsNonOperatorBeforeLocking() {
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "需要运营账号权限"))
                .when(permissionService).requireOperator(anyLong());

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.changeMyPassword(10_001L, new ChangePasswordRequest("old-pass1", "new-pass1")));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verify(distributedLockService, never()).tryLock(anyString(), anyLong(), anyLong());
        verify(userInfoRepository, never()).save(any());
    }

    /** 外部82条 8-2：账号列表整页批量取关系，不再逐账号查角色/商户/部门。 */
    @Test
    void listOperators_batchPreloadsRelations() {
        UserInfo u1 = operator(ACTOR, "13900000001");
        UserInfo u2 = operator(TARGET, "13900000002");
        var page = new org.springframework.data.domain.PageImpl<>(List.of(u1, u2),
                org.springframework.data.domain.PageRequest.of(0, 20), 2);
        when(userInfoRepository.findOperatorsOrderByUserIdDesc(anyString(), anyLong(), any(), any(), any()))
                .thenReturn(page);
        when(userRoleRepository.findByIdUserIdIn(any())).thenReturn(List.of(
                new OpsUserRole(ACTOR, 1L), new OpsUserRole(TARGET, 1L)));
        OpsRole admin = role(1L, "admin");
        admin.setRoleName("超级管理员");
        when(roleRepository.selectBatchIds(any())).thenReturn(List.of(admin));
        when(userMerchantRepository.findByIdUserIdIn(any())).thenReturn(List.of(
                new com.aicabinet.trade.domain.OpsUserMerchant(ACTOR, "M1")));
        com.aicabinet.trade.domain.Merchant merchant = new com.aicabinet.trade.domain.Merchant();
        merchant.setMerchantId("M1");
        merchant.setMerchantName("商户一");
        when(merchantRepository.selectBatchIds(any())).thenReturn(List.of(merchant));
        when(userDepartmentRepository.findByUserIdIn(any())).thenReturn(List.of(
                new com.aicabinet.trade.domain.OpsUserDepartment(ACTOR, 7L, true)));
        com.aicabinet.trade.domain.OpsDepartment dept = new com.aicabinet.trade.domain.OpsDepartment();
        dept.setDeptId(7L);
        dept.setDeptName("运营部");
        when(departmentRepository.selectBatchIds(any())).thenReturn(List.of(dept));

        var result = service.listOperators(ACTOR, 0, 20, null);

        assertEquals(2, result.items().size());
        assertEquals(List.of("超级管理员"), result.items().get(0).roleNames());
        assertEquals(List.of("商户一"), result.items().get(0).merchantNames());
        assertEquals("运营部", result.items().get(0).primaryDeptName());
        assertEquals(List.of(), result.items().get(1).merchantIds());
        verify(userRoleRepository, never()).findByIdUserId(anyLong());
        verify(userMerchantRepository, never()).findByIdUserId(anyLong());
        verify(userDepartmentRepository, never()).findByUserId(anyLong());
    }

    private void stubOperatorDtoLookups() {
        // 不同用例走不同查询路径：lenient 避免严格模式误报
        org.mockito.Mockito.lenient().when(userRoleRepository.findByIdUserId(anyLong())).thenReturn(List.of());
        org.mockito.Mockito.lenient().when(userMerchantRepository.findByIdUserId(anyLong())).thenReturn(List.of());
        org.mockito.Mockito.lenient().when(userDepartmentRepository.findByUserId(anyLong())).thenReturn(List.of());
        org.mockito.Mockito.lenient().when(permissionRepository.findPermCodesByUserId(anyLong())).thenReturn(java.util.Set.of());
    }
}
