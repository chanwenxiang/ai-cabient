package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.OpsRole;
import com.aicabinet.trade.domain.OpsUserMerchant;
import com.aicabinet.trade.domain.OpsUserRole;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.mapper.OpsRoleMapper;
import com.aicabinet.trade.mapper.OpsUserMerchantMapper;
import com.aicabinet.trade.mapper.OpsUserRoleMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * CB-101：全局范围账号（超管）不允许再绑定商户范围——写路径**双向**拦截。
 *
 * <p>🔴 缺陷（2026-12-11 生产实查）：账号 {@code 100000006} 同时持有 {@code admin} 角色与
 * {@code ops_user_merchant} 绑定行——运营台**能绑上去**（写路径只校验 userId 号段、不看角色），
 * 商户端登录却 403「超管请用运营后台」**显示未绑定**（读路径 {@code MerchantPortalGuard} 对 admin
 * 一票否决）。而 {@code allowedMerchantIds} 对 admin 直接返回全部商户 ⇒ 那行绑定对数据范围完全无效，
 * 还会让日报 / 提现通知按绑定行 fan-out 给超管。</p>
 *
 * <p><b>为什么必须双向</b>：只拦「绑商户时拦 admin」的话，运营先绑商户、再授 admin 角色，
 * 同样能造出一模一样的脏状态。</p>
 *
 * <p><b>为什么用反射直调 private 方法</b>：public 入口要先过 requirePermission → runWithOperatorLock
 * → ensureOperatorAccount，那条链与本判据无关却要把 20 个依赖全 mock 到位（同
 * {@code OpsRbacSuperAdminProtectionTest} 的做法）。</p>
 */
class OpsRbacAdminMerchantBindingGuardTest {

    private static final String ADMIN = "admin";
    private static final String NORMAL = "merchant";

    private static final Long ACTOR_ADMIN = 100000902L;
    private static final Long TARGET = 100000801L;
    private static final Long ROLE_ADMIN_ID = 1L;
    private static final Long ROLE_NORMAL_ID = 2L;
    private static final String MERCHANT_ID = "M1";

    private OpsRoleMapper roleRepository;
    private OpsUserRoleMapper userRoleRepository;
    private OpsUserMerchantMapper userMerchantRepository;
    private MerchantMapper merchantRepository;
    private UserInfoMapper userInfoRepository;
    private MerchantScopeService merchantScopeService;
    private PermissionService permissionService;
    private OpsRbacService service;
    private Method doAssignMerchants;
    private Method replaceUserRoles;

    @BeforeEach
    void setUp() throws Exception {
        roleRepository = mock(OpsRoleMapper.class);
        userRoleRepository = mock(OpsUserRoleMapper.class);
        userMerchantRepository = mock(OpsUserMerchantMapper.class);
        merchantRepository = mock(MerchantMapper.class);
        userInfoRepository = mock(UserInfoMapper.class);
        org.mockito.Mockito.lenient().when(userInfoRepository.findById(org.mockito.ArgumentMatchers.anyLong())).thenAnswer(inv -> java.util.Optional.of(new com.aicabinet.trade.domain.UserInfo()));
        merchantScopeService = mock(MerchantScopeService.class);
        permissionService = mock(PermissionService.class);
        service = new OpsRbacService(
                roleRepository, null, null, userRoleRepository, userMerchantRepository,
                merchantRepository, permissionService, merchantScopeService, userInfoRepository,
                null, null, null, null, null, null, null, null,
                mock(AdminAuditService.class), null, null);
        ReflectionTestUtils.setField(service, "self", service);

        doAssignMerchants = OpsRbacService.class.getDeclaredMethod(
                "doAssignMerchants", Long.class, Long.class, List.class);
        doAssignMerchants.setAccessible(true);
        replaceUserRoles = OpsRbacService.class.getDeclaredMethod(
                "replaceUserRoles", Long.class, Long.class, List.class);
        replaceUserRoles.setAccessible(true);

        when(roleRepository.findById(ROLE_ADMIN_ID)).thenReturn(Optional.of(role(ROLE_ADMIN_ID, ADMIN)));
        when(roleRepository.findById(ROLE_NORMAL_ID)).thenReturn(Optional.of(role(ROLE_NORMAL_ID, NORMAL)));
        when(userInfoRepository.existsById(anyLong())).thenReturn(true);
        when(userRoleRepository.findByIdUserId(anyLong())).thenReturn(List.of());
        when(userMerchantRepository.findByIdUserId(anyLong())).thenReturn(List.of());
        when(merchantScopeService.hasNarrowingDeviceScope(anyLong())).thenReturn(false);
        when(merchantScopeService.allowedMerchantIds(anyLong())).thenReturn(Set.of(MERCHANT_ID));
        when(merchantRepository.existsById(anyString())).thenReturn(true);
    }

    private static OpsRole role(Long roleId, String roleKey) {
        OpsRole r = new OpsRole();
        r.setRoleId(roleId);
        r.setRoleKey(roleKey);
        return r;
    }

    private void grantRole(Long userId, Long roleId) {
        when(userRoleRepository.findByIdUserId(userId))
                .thenReturn(List.of(new OpsUserRole(userId, roleId)));
    }

    private void bindMerchant(Long userId) {
        when(userMerchantRepository.findByIdUserId(userId))
                .thenReturn(List.of(new OpsUserMerchant(userId, MERCHANT_ID)));
    }

    private void invokeAssign(Long actorId, Long targetId, List<String> merchantIds) {
        try {
            doAssignMerchants.invoke(service, actorId, targetId, merchantIds);
        } catch (java.lang.reflect.InvocationTargetException e) {
            if (e.getCause() instanceof RuntimeException re) {
                throw re;
            }
            throw new IllegalStateException(e);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    private void invokeRoles(Long actorId, Long targetId, List<Long> roleIds) {
        try {
            replaceUserRoles.invoke(service, actorId, targetId, roleIds);
        } catch (java.lang.reflect.InvocationTargetException e) {
            if (e.getCause() instanceof RuntimeException re) {
                throw re;
            }
            throw new IllegalStateException(e);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 🔴 超管账号绑商户必须拒绝，且不能在抛异常前已经整删整插。 */
    @Test
    void adminAccount_cannotBindMerchants() {
        grantRole(TARGET, ROLE_ADMIN_ID);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> invokeAssign(ACTOR_ADMIN, TARGET, List.of(MERCHANT_ID)));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(userMerchantRepository, never()).deleteByIdUserId(anyLong());
        verify(userMerchantRepository, never()).insert(any());
    }

    /** 空集合是「解绑/清理」动作，必须放行——否则存量脏数据没有清理入口。 */
    @Test
    void adminAccount_canClearMerchants() {
        grantRole(TARGET, ROLE_ADMIN_ID);
        bindMerchant(TARGET);

        assertDoesNotThrow(() -> invokeAssign(ACTOR_ADMIN, TARGET, List.of()));

        verify(userMerchantRepository).deleteByIdUserId(TARGET);
    }

    /** 非超管账号照常可绑（防止把保护写成「谁都不能绑」）。 */
    @Test
    void normalAccount_canBindMerchants() {
        grantRole(TARGET, ROLE_NORMAL_ID);

        assertDoesNotThrow(() -> invokeAssign(ACTOR_ADMIN, TARGET, List.of(MERCHANT_ID)));

        verify(userMerchantRepository).insert(any());
    }

    /** 🔴 反方向：已绑商户的账号不能直接授予超管（否则立刻变成「绑了但进不去」）。 */
    @Test
    void grantAdmin_rejectedWhenAccountAlreadyBoundMerchants() {
        grantRole(ACTOR_ADMIN, ROLE_ADMIN_ID);
        grantRole(TARGET, ROLE_NORMAL_ID);
        bindMerchant(TARGET);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> invokeRoles(ACTOR_ADMIN, TARGET, List.of(ROLE_ADMIN_ID)));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(userRoleRepository, never()).insert(any());
        verify(userRoleRepository, never()).deleteByIdUserId(anyLong());
    }

    /** 无商户绑定时授予超管照常放行（防「焊死」）。 */
    @Test
    void grantAdmin_allowedWhenNoMerchantBindings() {
        grantRole(ACTOR_ADMIN, ROLE_ADMIN_ID);
        grantRole(TARGET, ROLE_NORMAL_ID);

        assertDoesNotThrow(() -> invokeRoles(ACTOR_ADMIN, TARGET, List.of(ROLE_ADMIN_ID)));

        verify(userRoleRepository).insert(any());
    }

    /** 🔴 货柜范围同理：已配收窄货柜范围的账号不能直接授予超管（超管会整段忽略货柜范围）。 */
    @Test
    void grantAdmin_rejectedWhenAccountHasNarrowingDeviceScope() {
        grantRole(ACTOR_ADMIN, ROLE_ADMIN_ID);
        grantRole(TARGET, ROLE_NORMAL_ID);
        when(merchantScopeService.hasNarrowingDeviceScope(TARGET)).thenReturn(true);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> invokeRoles(ACTOR_ADMIN, TARGET, List.of(ROLE_ADMIN_ID)));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(userRoleRepository, never()).insert(any());
        verify(userRoleRepository, never()).deleteByIdUserId(anyLong());
    }
}
