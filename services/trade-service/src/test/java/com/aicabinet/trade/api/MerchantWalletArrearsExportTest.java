package com.aicabinet.trade.api;

import com.aicabinet.common.constants.CabinetConstants;
import com.aicabinet.trade.auth.AccessDeniedAudit;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.config.MerchantWithdrawProperties;
import com.aicabinet.trade.domain.OpsUserRole;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.mapper.MerchantWithdrawRequestMapper;
import com.aicabinet.trade.mapper.OpsPermissionMapper;
import com.aicabinet.trade.mapper.OpsUserMerchantMapper;
import com.aicabinet.trade.mapper.OpsUserRoleMapper;
import com.aicabinet.trade.mapper.OrderRevenueSplitMapper;
import com.aicabinet.trade.mapper.PayoutAccountMapper;
import com.aicabinet.trade.payout.PayoutChannelRegistry;
import com.aicabinet.trade.payout.PayoutConfirmTicketStore;
import com.aicabinet.trade.service.AdminAuditService;
import com.aicabinet.trade.service.ApprovalWorkflowService;
import com.aicabinet.trade.service.DistributedLockService;
import com.aicabinet.trade.service.MerchantArrearsWriteOffService;
import com.aicabinet.trade.service.MerchantFeaturePackService;
import com.aicabinet.trade.service.MerchantScopeService;
import com.aicabinet.trade.service.MerchantWalletArrearsService;
import com.aicabinet.trade.service.MerchantWalletService;
import com.aicabinet.trade.service.MerchantWithdrawPayoutService;
import com.aicabinet.trade.service.MerchantWithdrawService;
import com.aicabinet.trade.service.NotificationService;
import com.aicabinet.trade.service.PayoutAccountService;
import com.aicabinet.trade.service.PermissionService;
import com.aicabinet.trade.service.PlatformFundService;
import com.aicabinet.trade.service.SystemConfigService;
import com.aicabinet.trade.service.WithdrawEligibilityService;
import com.aicabinet.trade.service.WithdrawPolicyResolver;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.server.ResponseStatusException;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 安全路2：欠款名单 CSV 导出纳管——方法名必须命中 ExportGuardAspect（含 export）、
 * 权限双码 AND（ops:finance:export + ops:merchant-withdraw:list），无导出码 403。
 */
class MerchantWalletArrearsExportTest {

    private static final long OPERATOR = CabinetConstants.OPERATOR_USER_ID_START + 1;

    private MerchantWithdrawService serviceWith(Set<String> perms) {
        OpsPermissionMapper permissionRepository = mock(OpsPermissionMapper.class);
        OpsUserRoleMapper userRoleRepository = mock(OpsUserRoleMapper.class);
        MerchantFeaturePackService featurePack = mock(MerchantFeaturePackService.class);
        AccessDeniedAudit denied = mock(AccessDeniedAudit.class);
        when(userRoleRepository.findByIdUserId(OPERATOR)).thenReturn(List.of(new OpsUserRole()));
        when(permissionRepository.findPermCodesByUserId(OPERATOR)).thenReturn(perms);
        lenient().when(featurePack.isPermEnabledForUser(anyLong(), anyString())).thenReturn(true);
        PermissionService permissionService = new PermissionService(
                permissionRepository, userRoleRepository,
                org.mockito.Mockito.mock(com.aicabinet.trade.mapper.OpsRoleMapper.class),
                featurePack, denied);
        return newService(permissionService);
    }

    private MerchantWithdrawService newService(PermissionService permissionService) {
        MerchantWithdrawProperties properties =
                new MerchantWithdrawProperties(true, 100, 1_000_000L, 4_000_000L, 50_000L, 0, 0);
        return new MerchantWithdrawService(
                mock(MerchantWithdrawRequestMapper.class), mock(MerchantMapper.class),
                mock(MerchantWalletService.class), mock(MerchantWithdrawPayoutService.class), properties,
                mock(PayoutAccountService.class), mock(PayoutAccountMapper.class),
                mock(MerchantFeaturePackService.class), mock(MerchantWalletArrearsService.class),
                mock(MerchantScopeService.class), permissionService, mock(AdminAuditService.class),
                mock(DistributedLockService.class), mock(ApprovalWorkflowService.class),
                WithdrawPolicyResolver.ymlOnly(properties),
                mock(PayoutChannelRegistry.class), mock(OrderRevenueSplitMapper.class),
                mock(WithdrawEligibilityService.class), mock(PlatformFundService.class),
                mock(SystemConfigService.class), mock(PayoutConfirmTicketStore.class),
                mock(NotificationService.class), mock(OpsUserMerchantMapper.class), null);
    }

    @Test
    @DisplayName("无导出码（只有列表码）⇒ 403，不读取欠款名单")
    void arrearsCsv_withoutExportPermission_is403() {
        MerchantWithdrawService service = serviceWith(Set.of("ops:merchant-withdraw:list"));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.arrearsCsv(OPERATOR));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
    }

    @Test
    @DisplayName("有导出码但无列表码 ⇒ 403（双码 AND 不可绕过）")
    void arrearsCsv_withoutListPermission_is403() {
        MerchantWithdrawService service = serviceWith(Set.of("ops:finance:export"));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.arrearsCsv(OPERATOR));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
    }

    @Test
    @DisplayName("双码齐全 ⇒ 允许导出（空范围只返回表头）")
    void arrearsCsv_withBothPermissions_succeeds() {
        OpsPermissionMapper permissionRepository = mock(OpsPermissionMapper.class);
        OpsUserRoleMapper userRoleRepository = mock(OpsUserRoleMapper.class);
        MerchantFeaturePackService featurePack = mock(MerchantFeaturePackService.class);
        AccessDeniedAudit denied = mock(AccessDeniedAudit.class);
        when(userRoleRepository.findByIdUserId(OPERATOR)).thenReturn(List.of(new OpsUserRole()));
        when(permissionRepository.findPermCodesByUserId(OPERATOR))
                .thenReturn(Set.of("ops:finance:export", "ops:merchant-withdraw:list"));
        lenient().when(featurePack.isPermEnabledForUser(anyLong(), anyString())).thenReturn(true);
        PermissionService permissionService = new PermissionService(
                permissionRepository, userRoleRepository,
                org.mockito.Mockito.mock(com.aicabinet.trade.mapper.OpsRoleMapper.class),
                featurePack, denied);
        MerchantScopeService scope = mock(MerchantScopeService.class);
        when(scope.allowedMerchantIds(OPERATOR)).thenReturn(Set.of());
        MerchantWithdrawService service = newServiceWithScope(permissionService, scope);

        String csv = service.arrearsCsv(OPERATOR);

        assertTrue(csv.startsWith("\uFEFF商户编号,商户名称,联系电话"));
        verify(scope).allowedMerchantIds(OPERATOR);
    }

    private MerchantWithdrawService newServiceWithScope(
            PermissionService permissionService, MerchantScopeService scope) {
        MerchantWithdrawProperties properties =
                new MerchantWithdrawProperties(true, 100, 1_000_000L, 4_000_000L, 50_000L, 0, 0);
        return new MerchantWithdrawService(
                mock(MerchantWithdrawRequestMapper.class), mock(MerchantMapper.class),
                mock(MerchantWalletService.class), mock(MerchantWithdrawPayoutService.class), properties,
                mock(PayoutAccountService.class), mock(PayoutAccountMapper.class),
                mock(MerchantFeaturePackService.class), mock(MerchantWalletArrearsService.class),
                scope, permissionService, mock(AdminAuditService.class),
                mock(DistributedLockService.class), mock(ApprovalWorkflowService.class),
                WithdrawPolicyResolver.ymlOnly(properties),
                mock(PayoutChannelRegistry.class), mock(OrderRevenueSplitMapper.class),
                mock(WithdrawEligibilityService.class), mock(PlatformFundService.class),
                mock(SystemConfigService.class), mock(PayoutConfirmTicketStore.class),
                mock(NotificationService.class), mock(OpsUserMerchantMapper.class), null);
    }

    @Test
    @DisplayName("Controller 方法名含 export（命中 ExportGuardAspect）+ 注解双码 AND + 路径不变")
    void controller_exportArrearsCsv_isGuardedAndDualCodeAnd() throws Exception {
        Method method = MerchantWalletController.class.getMethod(
                "exportArrearsCsv", HttpServletRequest.class);

        assertTrue(method.getName().contains("export"), "方法名须含 export 才会被 ExportGuardAspect 纳管");
        RequiresPermissions annotation = method.getAnnotation(RequiresPermissions.class);
        assertEquals(List.of("ops:finance:export", "ops:merchant-withdraw:list"),
                List.of(annotation.value()));
        assertEquals(RequiresPermissions.Logical.AND, annotation.logical());
        GetMapping mapping = method.getAnnotation(GetMapping.class);
        assertEquals(List.of("/arrears.csv"), List.of(mapping.value()));
    }

    @Test
    @DisplayName("Controller 导出返回 CSV 附件头并透传操作人")
    void controller_exportArrearsCsv_delegatesAndSetsCsvHeaders() {
        MerchantWithdrawService service = mock(MerchantWithdrawService.class);
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getAttribute(AuthInterceptor.ATTR_USER_ID)).thenReturn(7L);
        when(service.arrearsCsv(7L)).thenReturn("\uFEFF商户编号\n");
        MerchantWalletController controller = new MerchantWalletController(
                service, mock(MerchantArrearsWriteOffService.class));

        ResponseEntity<byte[]> response = controller.exportArrearsCsv(request);

        assertEquals("\uFEFF商户编号\n", new String(response.getBody(), StandardCharsets.UTF_8));
        assertTrue(String.valueOf(response.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION))
                .contains("merchant-wallet-arrears.csv"));
        verify(service).arrearsCsv(7L);
    }
}
