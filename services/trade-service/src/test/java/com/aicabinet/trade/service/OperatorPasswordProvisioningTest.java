package com.aicabinet.trade.service;

import com.aicabinet.common.dto.CreateOpsOperatorRequest;
import com.aicabinet.common.dto.CreateOperatorResult;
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
import com.aicabinet.trade.mapper.UserAccountMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.sms.SmsCodeService;
import com.aicabinet.trade.support.PasswordPolicy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 运营账号密码开通改造：建号由服务端随机生成临时密码 + 首登强制改密；
 * 超管手动重置后同样置为待改密。
 */
@ExtendWith(MockitoExtension.class)
class OperatorPasswordProvisioningTest {

    private static final Long ACTOR = 100_000_001L;
    private static final Long TARGET = 100_000_002L;
    private static final String PHONE = "13900000003";
    private static final long NEW_ID = 100_000_050L;
    private static final long ADMIN_ROLE_ID = 9001L;

    @Mock private OpsRoleMapper roleRepository;
    @Mock private OpsPermissionMapper permissionRepository;
    @Mock private OpsRolePermissionMapper rolePermissionRepository;
    @Mock private OpsUserRoleMapper userRoleRepository;
    @Mock private OpsUserMerchantMapper userMerchantRepository;
    @Mock private PermissionService permissionService;
    @Mock private MerchantScopeService merchantScopeService;
    @Mock private UserInfoMapper userInfoRepository;
    @Mock private UserAccountMapper userAccountRepository;
    @Mock private OperatorUserIdAllocator operatorUserIdAllocator;
    @Mock private DistributedLockService distributedLockService;
    @Mock private OpsUserDepartmentMapper userDepartmentRepository;
    @Mock private OpsDepartmentMapper departmentRepository;
    @Mock private AdminAuditService auditService;
    @Mock private SmsCodeService smsCodeService;
    @Mock private PasswordEncoder passwordEncoder;
    @Mock private com.aicabinet.trade.auth.SessionRevocationService sessionRevocationService;

    private final OpsRbacService self = mock(OpsRbacService.class);
    private OpsRbacService rbac;

    @BeforeEach
    void setUp() {
        org.mockito.Mockito.lenient().when(userInfoRepository.findById(org.mockito.ArgumentMatchers.anyLong())).thenAnswer(inv -> java.util.Optional.of(new com.aicabinet.trade.domain.UserInfo()));
        lenient().doNothing().when(permissionService).requirePermission(anyLong(), anyString());
        rbac = new OpsRbacService(roleRepository, permissionRepository, rolePermissionRepository,
                userRoleRepository, userMerchantRepository, null, permissionService, merchantScopeService,
                userInfoRepository, userAccountRepository, operatorUserIdAllocator, passwordEncoder,
                distributedLockService, null, userDepartmentRepository, departmentRepository, null,
                auditService, smsCodeService, self);
        org.springframework.test.util.ReflectionTestUtils.setField(
                rbac, "sessionRevocationService", sessionRevocationService);
        // 运营账号/手机号统一占用锁：fail-closed 下未精确 stub 的 key 会直接 409
        lenient().when(distributedLockService.tryLock(anyString(), anyLong(), anyLong())).thenReturn(true);
    }

    @Test
    void createOperator_generatesRandomTempPasswordAndForcesChange() {
        when(distributedLockService.tryLock(OpsRbacService.opsOperatorPhoneLockKey(PHONE), 60L, 5L)).thenReturn(true);
        when(userInfoRepository.findByPhoneNumber(PHONE)).thenReturn(Optional.empty());
        when(operatorUserIdAllocator.nextId()).thenReturn(NEW_ID);
        when(passwordEncoder.encode(anyString())).thenReturn("hash");

        // 入参 password 传 null：证明服务端忽略管理员输入、自行生成
        CreateOperatorResult result = rbac.createOperator(ACTOR,
                new CreateOpsOperatorRequest(PHONE, "张三", null, "ACTIVE", List.of(), null, null));

        assertNotNull(result.tempPassword(), "建号应返回一次性临时密码");
        assertEquals(10, result.tempPassword().length());
        assertDoesNotThrow(() -> PasswordPolicy.validate(result.tempPassword()));

        // 落库的是「生成密码的哈希」而非入参，且置首登强制改密
        ArgumentCaptor<String> encodedArg = ArgumentCaptor.forClass(String.class);
        verify(passwordEncoder).encode(encodedArg.capture());
        assertEquals(result.tempPassword(), encodedArg.getValue());

        ArgumentCaptor<UserInfo> inserted = ArgumentCaptor.forClass(UserInfo.class);
        verify(userInfoRepository).insert(inserted.capture());
        assertEquals(NEW_ID, inserted.getValue().getUserId());
        assertEquals("hash", inserted.getValue().getPasswordHash());
        assertTrue(inserted.getValue().isMustChangePassword(), "新建账号必须置首登强制改密");
        assertEquals(NEW_ID, result.operator().userId());
    }

    @Test
    void superAdminReset_setsMustChangePassword() {
        when(distributedLockService.tryLock(OpsRbacService.opsOperatorLockKey(TARGET), 60L, 5L)).thenReturn(true);
        // ACTOR 为超管
        when(userRoleRepository.findByIdUserId(ACTOR))
                .thenReturn(List.of(new OpsUserRole(ACTOR, ADMIN_ROLE_ID)));
        when(roleRepository.findById(ADMIN_ROLE_ID)).thenReturn(Optional.of(adminRole()));
        // 目标存在且非超管
        when(userRoleRepository.findByIdUserId(TARGET)).thenReturn(List.of());
        UserInfo target = operator(TARGET, "13900000002");
        when(userInfoRepository.findByIdForUpdate(TARGET)).thenReturn(Optional.of(target));
        when(passwordEncoder.encode(anyString())).thenReturn("hash2");

        CreateOperatorResult result = rbac.resetOperatorPassword(ACTOR, TARGET);

        assertNotNull(result.tempPassword(), "重置应返回一次性临时密码");
        assertEquals(10, result.tempPassword().length());
        assertDoesNotThrow(() -> PasswordPolicy.validate(result.tempPassword()));
        verify(passwordEncoder).encode(result.tempPassword());
        verify(sessionRevocationService).bumpUserEpochQuietly(TARGET);
        ArgumentCaptor<UserInfo> saved = ArgumentCaptor.forClass(UserInfo.class);
        verify(userInfoRepository).save(saved.capture());
        assertEquals("hash2", saved.getValue().getPasswordHash());
        assertTrue(saved.getValue().isMustChangePassword(), "超管重置后应要求首登改密");
        assertNotEquals(result.tempPassword(), saved.getValue().getPasswordHash());
    }

    @Test
    void changeMyPassword_sameAsOld_rejected() {
        when(distributedLockService.tryLock(OpsRbacService.opsOperatorLockKey(TARGET), 60L, 5L)).thenReturn(true);
        UserInfo user = operator(TARGET, "13900000002");
        user.setPasswordHash("hash-old");
        when(userInfoRepository.findByIdForUpdate(TARGET)).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("oldpass1", "hash-old")).thenReturn(true);

        var ex = org.junit.jupiter.api.Assertions.assertThrows(
                org.springframework.web.server.ResponseStatusException.class,
                () -> rbac.changeMyPassword(TARGET,
                        new com.aicabinet.common.dto.ChangePasswordRequest("oldpass1", "oldpass1")));
        assertEquals(org.springframework.http.HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verify(userInfoRepository, org.mockito.Mockito.never()).save(any(UserInfo.class));
    }

    private static OpsRole adminRole() {
        OpsRole role = new OpsRole();
        role.setRoleId(ADMIN_ROLE_ID);
        role.setRoleKey("admin");
        role.setRoleName("超级管理员");
        return role;
    }

    private static UserInfo operator(long userId, String phone) {
        UserInfo u = new UserInfo();
        u.setUserId(userId);
        u.setPhoneNumber(phone);
        u.setAccountType("OPERATOR");
        u.setStatus("ACTIVE");
        return u;
    }
}
