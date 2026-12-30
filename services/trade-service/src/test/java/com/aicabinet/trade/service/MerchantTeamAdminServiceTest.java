package com.aicabinet.trade.service;

import com.aicabinet.common.dto.CreateMerchantUserRequest;
import com.aicabinet.common.dto.MerchantTeamRoleDto;
import com.aicabinet.trade.mapper.OpsRoleMapper;
import com.aicabinet.trade.mapper.OpsUserMerchantMapper;
import com.aicabinet.trade.mapper.OpsUserRoleMapper;
import com.aicabinet.trade.mapper.UserAccountMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.support.MerchantPortalGuard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MerchantTeamAdminServiceTest {

    @Mock PermissionService permissionService;
    @Mock MerchantPortalGuard merchantPortalGuard;
    @Mock MerchantFeaturePackService merchantFeaturePackService;
    @Mock UserInfoMapper userInfoRepository;
    @Mock UserAccountMapper userAccountRepository;
    @Mock OpsUserMerchantMapper userMerchantRepository;
    @Mock OpsUserRoleMapper userRoleRepository;
    @Mock OpsRoleMapper roleRepository;
    @Mock AdminAuditService auditService;
    @Mock PasswordEncoder passwordEncoder;
    @Mock OperatorUserIdAllocator operatorUserIdAllocator;
    @Mock DistributedLockService distributedLockService;
    @Mock com.aicabinet.trade.mapper.MerchantRoleTemplateMapper roleTemplateMapper;
    @Mock com.aicabinet.trade.auth.SessionRevocationService sessionRevocationService;

    private MerchantTeamAdminService service;

    @BeforeEach
    void setUp() {
        service = new MerchantTeamAdminService(
                permissionService, merchantPortalGuard, merchantFeaturePackService,
                userInfoRepository, userAccountRepository, userMerchantRepository,
                userRoleRepository, roleRepository, auditService, passwordEncoder,
                operatorUserIdAllocator, distributedLockService);
        service.setRoleTemplateMapper(roleTemplateMapper);
        org.springframework.test.util.ReflectionTestUtils.setField(
                service, "sessionRevocationService", sessionRevocationService);
    }

    @Test
    void resetTeamUserPassword_bumpsSessionEpochBeforeSavingPassword() {
        when(distributedLockService.tryLock(AccountService.userAccountLockKey(2L), 60L, 5L)).thenReturn(true);
        when(merchantFeaturePackService.allowedMerchantIdsForPack(1L, MerchantFeaturePacks.TEAM))
                .thenReturn(java.util.Set.of("M-1"));
        when(userMerchantRepository.findByIdUserId(2L))
                .thenReturn(List.of(new com.aicabinet.trade.domain.OpsUserMerchant(2L, "M-1")));
        com.aicabinet.trade.domain.UserInfo target = new com.aicabinet.trade.domain.UserInfo();
        target.setUserId(2L);
        target.setPhoneNumber("13900002222");
        target.setName("店员");
        target.setStatus("ACTIVE");
        when(userInfoRepository.findByIdForUpdate(2L)).thenReturn(java.util.Optional.of(target));
        when(passwordEncoder.encode("newpass123")).thenReturn("hash-new");
        when(userRoleRepository.findByIdUserId(2L)).thenReturn(List.of());

        var dto = service.resetTeamUserPassword(1L, 2L,
                new com.aicabinet.common.dto.ResetMerchantUserPasswordRequest("newpass123"));

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(sessionRevocationService, userInfoRepository);
        order.verify(sessionRevocationService).bumpUserEpochQuietly(2L);
        order.verify(userInfoRepository).save(target);
        assertEquals("hash-new", target.getPasswordHash());
        // 他人代设＝临时密码，首登必须改密（设密人不得长期知晓成员口令）
        assertTrue(target.isMustChangePassword());
        assertEquals(2L, dto.userId());
        verify(auditService).appendLog(1L, "MERCHANT_USER_RESET_PASSWORD", "USER", "2", null);
        verify(distributedLockService).unlock(AccountService.userAccountLockKey(2L));
    }

    @Test
    void g5_resolveMerchantRoleId_matchesHardcodedSeedIds() {
        assertEquals(6L, service.resolveMerchantRoleId("merchant"));
        assertEquals(6L, service.resolveMerchantRoleId("merchant_admin"));
        assertEquals(7L, service.resolveMerchantRoleId("merchant_staff"));
        assertEquals(8L, service.resolveMerchantRoleId("merchant_finance"));
        assertEquals(10L, service.resolveMerchantRoleId("merchant_store_manager"));
        assertEquals(11L, service.resolveMerchantRoleId("merchant_replenisher"));
        // V555：客服独立成角色（原本并到 merchant_staff）
        assertEquals(12L, service.resolveMerchantRoleId("merchant_service"));
        assertEquals(MerchantTeamAdminService.MERCHANT_SERVICE_ROLE_ID, service.resolveMerchantRoleId("MERCHANT_SERVICE"));
        assertEquals(MerchantTeamAdminService.MERCHANT_STAFF_ROLE_ID, service.resolveMerchantRoleId(null));
        assertEquals(MerchantTeamAdminService.MERCHANT_ROLE_ID, MerchantTeamAdminService.MERCHANT_ROLE_ID);
    }

    @Test
    void resolveMerchantRoleId_unknown_rejects() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.resolveMerchantRoleId("ops_admin"));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
    }

    @Test
    void listTeamRoles_returnsFixedRolesRegardlessOfTemplates() {
        // 2026-12-02 修复：固定角色为底，不随「推荐岗位」模板增减（原实现模板驱动全有或全无，
        // seed 只映射 3 条 ⇒ 可邀请角色 5 缩 3）。2026-12-08 V555 客服独立 ⇒ 由 5 个变 6 个。
        when(roleTemplateMapper.findAllOrdered()).thenReturn(List.of());
        List<MerchantTeamRoleDto> roles = service.listTeamRoles(1L);
        assertEquals(6, roles.size());
        assertTrue(roles.stream().anyMatch(r -> "merchant".equals(r.roleKey())));
        assertTrue(roles.stream().anyMatch(r -> "merchant_staff".equals(r.roleKey())));
        assertTrue(roles.stream().anyMatch(r -> "merchant_service".equals(r.roleKey())));
        assertTrue(roles.stream().anyMatch(r -> "店长".equals(r.roleName())));
        assertTrue(roles.stream().anyMatch(r -> "客服".equals(r.roleName())));
    }

    @Test
    void listTeamRoles_templatesOnlyOverrideDisplay_notRoleSet() {
        // 模板只覆盖名称/描述；未映射的角色（merchant/merchant_staff）必须仍在可邀请列表
        com.aicabinet.trade.domain.MerchantRoleTemplate store = new com.aicabinet.trade.domain.MerchantRoleTemplate();
        store.setTemplateName("门店现场负责人");
        store.setDescription("模板定制描述");
        store.setPermissionHint("merchant_store_manager");
        store.setSortOrder(1);
        com.aicabinet.trade.domain.MerchantRoleTemplate junk = new com.aicabinet.trade.domain.MerchantRoleTemplate();
        junk.setTemplateName("客诉助理");
        junk.setPermissionHint("merchant:orders:list,merchant:disputes:list"); // 权限码串 ≠ 角色键 ⇒ 忽略
        junk.setSortOrder(0);
        when(roleTemplateMapper.findAllOrdered()).thenReturn(List.of(junk, store));

        List<MerchantTeamRoleDto> roles = service.listTeamRoles(1L);
        assertEquals(6, roles.size(), "角色集合恒定（V555 起 6 个），模板命中与否不影响集合大小");
        assertTrue(roles.stream().anyMatch(r -> "merchant".equals(r.roleKey())), "商户管理员不得因模板未映射而消失");
        assertTrue(roles.stream().anyMatch(r -> "merchant_staff".equals(r.roleKey())), "店员不得因模板未映射而消失");
        var overridden = roles.stream().filter(r -> "merchant_store_manager".equals(r.roleKey())).findFirst().orElseThrow();
        assertEquals("门店现场负责人", overridden.roleName(), "命中模板覆盖展示名");
        assertEquals("模板定制描述", overridden.description());
        assertTrue(roles.stream().noneMatch(r -> "客诉助理".equals(r.roleName())),
                "权限码串模板不得注入新角色（客服自 V555 起是内置角色，故改断模板自带的名称）");
    }

    @Test
    void createTeamUser_whenPhoneLockBusy_rejectsWithConflict() {
        when(distributedLockService.tryLock(
                MerchantTeamAdminService.merchantTeamPhoneLockKey("13900009999"), 60L, 5L))
                .thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.createTeamUser(1L,
                        new CreateMerchantUserRequest("13900009999", "pass12", "成员", "merchant_staff")));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }

    @Test
    void createTeamUser_setsMustChangePasswordForAdminSetInitialPassword() {
        when(distributedLockService.tryLock(
                MerchantTeamAdminService.merchantTeamPhoneLockKey("13900009998"), 60L, 5L))
                .thenReturn(true);
        when(userInfoRepository.findByPhoneNumber("13900009998"))
                .thenReturn(java.util.Optional.empty());
        when(merchantFeaturePackService.allowedMerchantIdsForPack(1L, MerchantFeaturePacks.TEAM))
                .thenReturn(java.util.Set.of("M-1"));
        when(operatorUserIdAllocator.nextId()).thenReturn(9L);
        when(passwordEncoder.encode("initpass123")).thenReturn("hash-init");
        when(userRoleRepository.findByIdUserId(9L))
                .thenReturn(List.of(new com.aicabinet.trade.domain.OpsUserRole(9L, 7L)));
        stubRoleSelectBatch();

        var dto = service.createTeamUser(1L,
                new CreateMerchantUserRequest("13900009998", "initpass123", "成员", "merchant_staff"));

        assertEquals(9L, dto.userId());
        // 邀请人代设的初始密码只是临时密码：落库必须带首登强制改密标志
        verify(userInfoRepository).insert(org.mockito.ArgumentMatchers.argThat(
                (com.aicabinet.trade.domain.UserInfo u) ->
                        u.isMustChangePassword() && "hash-init".equals(u.getPasswordHash())));
    }

    /** 角色已改为 selectBatchIds 批量点查（禁逐条 findById N+1），夹具同步按 id 回表。 */
    @SuppressWarnings("unchecked")
    private void stubRoleSelectBatch() {
        when(roleRepository.selectBatchIds(org.mockito.ArgumentMatchers.any())).thenAnswer(inv -> {
            java.util.Collection<?> ids = inv.getArgument(0);
            java.util.List<com.aicabinet.trade.domain.OpsRole> out = new java.util.ArrayList<>();
            if (ids != null) {
                for (Object item : ids) {
                    long id = ((Number) item).longValue();
                    if (id == 6L) {
                        out.add(role(6L, "merchant"));
                    } else if (id == 7L) {
                        out.add(role(7L, "merchant_staff"));
                    } else if (id == 8L) {
                        out.add(role(8L, "merchant_finance"));
                    }
                }
            }
            return out;
        });
    }

    private com.aicabinet.trade.domain.UserInfo teamUser(long userId, String status) {
        var user = new com.aicabinet.trade.domain.UserInfo();
        user.setUserId(userId);
        user.setPhoneNumber("1390000000" + userId);
        user.setName("成员" + userId);
        user.setStatus(status);
        return user;
    }

    private com.aicabinet.trade.domain.OpsRole role(long roleId, String roleKey) {
        var role = new com.aicabinet.trade.domain.OpsRole();
        role.setRoleId(roleId);
        role.setRoleKey(roleKey);
        return role;
    }

    @Test
    void updateTeamUser_roleChange_bumpsSessionEpoch() {
        when(distributedLockService.tryLock(AccountService.userAccountLockKey(2L), 60L, 5L)).thenReturn(true);
        when(merchantFeaturePackService.allowedMerchantIdsForPack(1L, MerchantFeaturePacks.TEAM))
                .thenReturn(java.util.Set.of("M-1"));
        when(userMerchantRepository.findByIdUserId(2L))
                .thenReturn(List.of(new com.aicabinet.trade.domain.OpsUserMerchant(2L, "M-1")));
        when(userInfoRepository.findByIdForUpdate(2L))
                .thenReturn(java.util.Optional.of(teamUser(2L, "ACTIVE")));
        when(userRoleRepository.findByIdUserId(2L))
                .thenReturn(List.of(new com.aicabinet.trade.domain.OpsUserRole(2L, 7L)))
                .thenReturn(List.of(new com.aicabinet.trade.domain.OpsUserRole(2L, 7L)))
                .thenReturn(List.of(new com.aicabinet.trade.domain.OpsUserRole(2L, 8L)));
        stubRoleSelectBatch();

        service.updateTeamUser(1L, 2L,
                new com.aicabinet.common.dto.UpdateMerchantUserRequest(null, "merchant_finance"));

        verify(sessionRevocationService).bumpUserEpochQuietly(2L);
    }

    @Test
    void disableTeamUser_lastAdmin_rejected() {
        when(distributedLockService.tryLock(AccountService.userAccountLockKey(2L), 60L, 5L)).thenReturn(true);
        when(merchantFeaturePackService.allowedMerchantIdsForPack(1L, MerchantFeaturePacks.TEAM))
                .thenReturn(java.util.Set.of("M-1"));
        when(userMerchantRepository.findByIdUserId(2L))
                .thenReturn(List.of(new com.aicabinet.trade.domain.OpsUserMerchant(2L, "M-1")));
        when(userInfoRepository.findByIdForUpdate(2L))
                .thenReturn(java.util.Optional.of(teamUser(2L, "ACTIVE")));
        when(userRoleRepository.findByIdUserId(2L))
                .thenReturn(List.of(new com.aicabinet.trade.domain.OpsUserRole(2L, 6L)));
        stubRoleSelectBatch();
        // 商户内只有目标一人绑定，排除目标后零管理员
        when(userMerchantRepository.findByMerchantId("M-1"))
                .thenReturn(List.of(new com.aicabinet.trade.domain.OpsUserMerchant(2L, "M-1")));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.disableTeamUser(1L, 2L));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }

    @Test
    void transferOwnership_promotesTarget_demotesOperator_bumpsBoth() {
        when(distributedLockService.tryLock(AccountService.userAccountLockKey(1L), 60L, 5L)).thenReturn(true);
        when(distributedLockService.tryLock(AccountService.userAccountLockKey(2L), 60L, 5L)).thenReturn(true);
        when(merchantFeaturePackService.allowedMerchantIdsForPack(1L, MerchantFeaturePacks.TEAM))
                .thenReturn(java.util.Set.of("M-1"));
        when(userMerchantRepository.findByIdUserId(2L))
                .thenReturn(List.of(new com.aicabinet.trade.domain.OpsUserMerchant(2L, "M-1")));
        when(userMerchantRepository.findByIdUserId(1L))
                .thenReturn(List.of(new com.aicabinet.trade.domain.OpsUserMerchant(1L, "M-1")));
        when(userInfoRepository.findByIdForUpdate(2L))
                .thenReturn(java.util.Optional.of(teamUser(2L, "ACTIVE")));
        // 操作人是管理员；转让后目标成为管理员（计数时目标在职且 roleId=6）
        when(userRoleRepository.findByIdUserId(1L))
                .thenReturn(List.of(new com.aicabinet.trade.domain.OpsUserRole(1L, 6L)));
        stubRoleSelectBatch();
        when(userMerchantRepository.findByMerchantId("M-1")).thenReturn(List.of(
                new com.aicabinet.trade.domain.OpsUserMerchant(1L, "M-1"),
                new com.aicabinet.trade.domain.OpsUserMerchant(2L, "M-1")));
        when(userInfoRepository.findByUserIdIn(List.of(2L)))
                .thenReturn(List.of(teamUser(2L, "ACTIVE")));
        when(userRoleRepository.findByIdUserIdIn(java.util.Set.of(2L)))
                .thenReturn(List.of(new com.aicabinet.trade.domain.OpsUserRole(2L, 6L)));
        when(userRoleRepository.findByIdUserId(2L))
                .thenReturn(List.of(new com.aicabinet.trade.domain.OpsUserRole(2L, 6L)));

        var dto = service.transferOwnership(1L, 2L);

        assertEquals(2L, dto.userId());
        verify(userRoleRepository).insert(org.mockito.ArgumentMatchers.argThat(
                (com.aicabinet.trade.domain.OpsUserRole ur) ->
                        ur.getId().getUserId() == 2L && ur.getId().getRoleId() == 6L));
        verify(userRoleRepository).insert(org.mockito.ArgumentMatchers.argThat(
                (com.aicabinet.trade.domain.OpsUserRole ur) ->
                        ur.getId().getUserId() == 1L && ur.getId().getRoleId() == 7L));
        verify(sessionRevocationService).bumpUserEpochQuietly(2L);
        verify(sessionRevocationService).bumpUserEpochQuietly(1L);
        verify(auditService).appendLog(1L, "MERCHANT_OWNER_TRANSFER", "USER", "2", "from=1,to=2");
    }

    @Test
    void merchantTeamPhoneLockKey_facadeAliases() {
        assertEquals(
                MerchantTeamAdminService.merchantTeamPhoneLockKey("13900001111"),
                MerchantPortalService.merchantTeamPhoneLockKey("13900001111"));
    }
}
