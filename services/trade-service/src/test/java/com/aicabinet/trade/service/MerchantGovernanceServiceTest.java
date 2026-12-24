package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.Merchant;
import com.aicabinet.trade.domain.MerchantWalletAccount;
import com.aicabinet.trade.domain.OpsUserMerchant;
import com.aicabinet.trade.domain.OpsUserRole;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.mapper.DeviceRentalDepositMapper;
import com.aicabinet.trade.mapper.MerchantDebtRecoveryMapper;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.mapper.OpsUserMerchantMapper;
import com.aicabinet.trade.mapper.OpsUserRoleMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** V604 商户治理：资质审核 + 退出四步清算（CAS/幂等/净额/欠款/团队停用筛选）。 */
@ExtendWith(MockitoExtension.class)
class MerchantGovernanceServiceTest {

    private static final Long OPERATOR = 100_000_900L;
    private static final String MID = "MCH-A";
    private static final Instant NOW = Instant.parse("2027-01-01T00:00:00Z");

    @Mock private MerchantMapper merchantMapper;
    @Mock private MerchantWalletService merchantWalletService;
    @Mock private DeviceRentalDepositMapper depositMapper;
    @Mock private MerchantDebtRecoveryMapper debtRecoveryMapper;
    @Mock private OpsUserMerchantMapper userMerchantMapper;
    @Mock private OpsUserRoleMapper userRoleMapper;
    @Mock private UserInfoMapper userInfoMapper;
    @Mock private OpsRbacService opsRbacService;
    @Mock private PermissionService permissionService;
    @Mock private MerchantScopeService merchantScopeService;
    @Mock private AdminAuditService auditService;

    private Merchant merchant;
    private MerchantGovernanceService service;

    @BeforeEach
    void setUp() {
        merchant = new Merchant();
        merchant.setMerchantId(MID);
        merchant.setMerchantName("测试商户");
        merchant.setStatus("ACTIVE");
        merchant.setLegalPerson("张三");
        merchant.setBusinessLicenseUrl("https://file.example/license.pdf");
        merchant.setQualificationStatus("PENDING");
        merchant.setExitStatus("NONE");
        service = new MerchantGovernanceService(merchantMapper, merchantWalletService,
                depositMapper, debtRecoveryMapper, userMerchantMapper, userRoleMapper,
                userInfoMapper, opsRbacService, permissionService, merchantScopeService,
                auditService, () -> NOW);
    }

    private void stubMerchant() {
        when(merchantMapper.findById(MID)).thenReturn(Optional.of(merchant));
    }

    // ── 资质审核 ─────────────────────────────────────────

    @Test
    @DisplayName("审核通过：PENDING→APPROVED 走 CAS 并回填审核人")
    void reviewApprove_casToApproved() {
        stubMerchant();
        when(merchantMapper.casQualificationStatus(eq(MID), eq("PENDING"), eq("APPROVED"),
                eq(OPERATOR), eq(null), eq(NOW))).thenAnswer(inv -> {
            merchant.setQualificationStatus("APPROVED");
            merchant.setQualificationReviewerId(OPERATOR);
            return 1;
        });

        var view = service.reviewQualification(OPERATOR, MID, true, null);

        assertEquals("APPROVED", view.qualificationStatus());
        assertEquals(OPERATOR, view.qualificationReviewerId());
    }

    @Test
    @DisplayName("驳回不填原因 ⇒ 400，不落 CAS")
    void reviewRejectWithoutReason_is400() {
        stubMerchant();
        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> service.reviewQualification(OPERATOR, MID, false, "  "));
        assertEquals(400, e.getStatusCode().value());
        verify(merchantMapper, never()).casQualificationStatus(any(), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("缺营业执照不能审核通过 ⇒ 409")
    void reviewApproveMissingLicense_is409() {
        merchant.setBusinessLicenseUrl(null);
        stubMerchant();
        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> service.reviewQualification(OPERATOR, MID, true, null));
        assertEquals(409, e.getStatusCode().value());
    }

    @Test
    @DisplayName("已通过再点通过 ⇒ 幂等返回，不重复 CAS")
    void reviewApproveAlreadyApproved_idempotent() {
        merchant.setQualificationStatus("APPROVED");
        stubMerchant();
        var view = service.reviewQualification(OPERATOR, MID, true, null);
        assertEquals("APPROVED", view.qualificationStatus());
        verify(merchantMapper, never()).casQualificationStatus(any(), any(), any(), any(), any(), any());
    }

    // ── 退出四步 ─────────────────────────────────────────

    @Test
    @DisplayName("步1 冻结：观察期截止 = 冻结时点 + 30 天")
    void freeze_setsObservationEndsPlus30Days() {
        stubMerchant();
        when(merchantMapper.casExitFreeze(eq(MID), eq(OPERATOR), eq(NOW),
                eq(NOW.plus(Duration.ofDays(30))))).thenAnswer(inv -> {
            merchant.setStatus("INACTIVE");
            merchant.setExitStatus("EXIT_FROZEN");
            merchant.setExitObservationEndsAt(NOW.plus(Duration.ofDays(30)));
            return 1;
        });

        var view = service.freezeForExit(OPERATOR, MID);

        assertEquals("EXIT_FROZEN", view.exitStatus());
        assertEquals("INACTIVE", view.merchantStatus());
        assertEquals(NOW.plus(Duration.ofDays(30)), view.exitObservationEndsAt());
    }

    @Test
    @DisplayName("步1 重复冻结 ⇒ 幂等，不重复 CAS")
    void freezeAlreadyFrozen_idempotent() {
        merchant.setExitStatus("EXIT_FROZEN");
        stubMerchant();
        assertEquals("EXIT_FROZEN", service.freezeForExit(OPERATOR, MID).exitStatus());
        verify(merchantMapper, never()).casExitFreeze(any(), any(), any(), any());
    }

    @Test
    @DisplayName("未冻结直接进观察期 ⇒ 409")
    void observeBeforeFreeze_is409() {
        stubMerchant();
        assertThrows(ResponseStatusException.class,
                () -> service.beginObservation(OPERATOR, MID));
    }

    @Test
    @DisplayName("观察期未满结算 ⇒ 409")
    void settleBeforeObservationEnds_is409() {
        merchant.setExitStatus("EXIT_OBSERVING");
        merchant.setExitObservationEndsAt(NOW.plus(Duration.ofDays(1)));
        stubMerchant();
        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> service.settleExit(OPERATOR, MID));
        assertEquals(409, e.getStatusCode().value());
        verify(merchantMapper, never()).casExitSettle(any(), any(), any(),
                anyLong(), anyLong(), anyLong(), anyLong(), anyLong());
    }

    @Test
    @DisplayName("钱包仍有冻结额（在途提现）结算 ⇒ 409，不双算")
    void settleWithFrozenWallet_is409() {
        merchant.setExitStatus("EXIT_OBSERVING");
        merchant.setExitObservationEndsAt(NOW.minus(Duration.ofDays(1)));
        stubMerchant();
        MerchantWalletAccount wallet = new MerchantWalletAccount();
        wallet.setBalanceCents(10_000L);
        wallet.setFrozenCents(3_000L);
        when(merchantWalletService.findAccount(MID)).thenReturn(wallet);

        assertThrows(ResponseStatusException.class, () -> service.settleExit(OPERATOR, MID));
        verify(debtRecoveryMapper, never()).insertExitDebtIfAbsent(any(), anyLong(), anyLong(),
                anyLong(), anyLong(), any());
    }

    @Test
    @DisplayName("负净额结算：钱包 -5000 + 押金 2000 = -3000，挂欠款追偿 3000")
    void settleNegativeNet_recordsDebt() {
        merchant.setExitStatus("EXIT_OBSERVING");
        merchant.setExitObservationEndsAt(NOW.minus(Duration.ofDays(1)));
        stubMerchant();
        MerchantWalletAccount wallet = new MerchantWalletAccount();
        wallet.setBalanceCents(-5_000L);
        wallet.setFrozenCents(0L);
        when(merchantWalletService.findAccount(MID)).thenReturn(wallet);
        when(depositMapper.sumHeldBalanceByMerchant(MID)).thenReturn(2_000L);
        when(merchantMapper.casExitSettle(eq(MID), eq(OPERATOR), eq(NOW),
                eq(-5_000L), eq(0L), eq(2_000L), eq(-3_000L), eq(3_000L)))
                .thenAnswer(inv -> {
                    merchant.setExitStatus("EXIT_SETTLED");
                    merchant.setExitNetCents(-3_000L);
                    merchant.setExitDebtCents(3_000L);
                    return 1;
                });

        var view = service.settleExit(OPERATOR, MID);

        assertEquals(-3_000L, view.exitNetCents());
        assertEquals(3_000L, view.exitDebtCents());
        verify(debtRecoveryMapper).insertExitDebtIfAbsent(MID, 3_000L, -3_000L,
                -5_000L, 2_000L, OPERATOR);
    }

    @Test
    @DisplayName("正净额结算：不挂欠款")
    void settlePositiveNet_noDebt() {
        merchant.setExitStatus("EXIT_OBSERVING");
        merchant.setExitObservationEndsAt(NOW.minus(Duration.ofDays(1)));
        stubMerchant();
        MerchantWalletAccount wallet = new MerchantWalletAccount();
        wallet.setBalanceCents(8_000L);
        wallet.setFrozenCents(0L);
        when(merchantWalletService.findAccount(MID)).thenReturn(wallet);
        when(depositMapper.sumHeldBalanceByMerchant(MID)).thenReturn(2_000L);
        when(merchantMapper.casExitSettle(eq(MID), eq(OPERATOR), eq(NOW),
                eq(8_000L), eq(0L), eq(2_000L), eq(10_000L), eq(0L)))
                .thenAnswer(inv -> {
                    merchant.setExitStatus("EXIT_SETTLED");
                    merchant.setExitNetCents(10_000L);
                    merchant.setExitDebtCents(0L);
                    return 1;
                });

        var view = service.settleExit(OPERATOR, MID);

        assertEquals(10_000L, view.exitNetCents());
        verify(debtRecoveryMapper, never()).insertExitDebtIfAbsent(any(), anyLong(), anyLong(),
                anyLong(), anyLong(), any());
    }

    @Test
    @DisplayName("已结算重复结算 ⇒ 幂等返回快照，不重算不重复挂账")
    void settleAlreadySettled_idempotent() {
        merchant.setExitStatus("EXIT_SETTLED");
        merchant.setExitNetCents(-3_000L);
        merchant.setExitDebtCents(3_000L);
        stubMerchant();

        var view = service.settleExit(OPERATOR, MID);

        assertEquals(-3_000L, view.exitNetCents());
        verify(merchantWalletService, never()).findAccount(any());
        verify(debtRecoveryMapper, never()).insertExitDebtIfAbsent(any(), anyLong(), anyLong(),
                anyLong(), anyLong(), any());
    }

    @Test
    @DisplayName("未结算停用团队 ⇒ 409")
    void disableTeamBeforeSettle_is409() {
        merchant.setExitStatus("EXIT_OBSERVING");
        stubMerchant();
        assertThrows(ResponseStatusException.class,
                () -> service.disableTeamForExit(OPERATOR, MID));
        verify(opsRbacService, never()).disableOperator(any(), any());
    }

    @Test
    @DisplayName("团队停用：纯团队成员停用，兼运营角色/多商户绑定跳过并列明")
    void disableTeam_onlyPureTeamMembers() {
        merchant.setExitStatus("EXIT_SETTLED");
        stubMerchant();
        long pureMember = 100_000_001L;
        long opsMember = 100_000_002L;
        long multiMerchantMember = 100_000_003L;
        when(userMerchantMapper.findByMerchantId(MID)).thenReturn(List.of(
                new OpsUserMerchant(pureMember, MID),
                new OpsUserMerchant(opsMember, MID),
                new OpsUserMerchant(multiMerchantMember, MID)));
        for (long id : List.of(pureMember, opsMember, multiMerchantMember)) {
            UserInfo user = new UserInfo();
            user.setUserId(id);
            user.setStatus("ACTIVE");
            when(userInfoMapper.findById(id)).thenReturn(Optional.of(user));
        }
        when(userRoleMapper.findByIdUserId(pureMember)).thenReturn(List.of(
                new OpsUserRole(pureMember, MerchantTeamAdminService.MERCHANT_STAFF_ROLE_ID)));
        // 兼非团队角色（1 = 运营侧角色）⇒ 跳过，防误停运营账号
        when(userRoleMapper.findByIdUserId(opsMember)).thenReturn(List.of(
                new OpsUserRole(opsMember, MerchantTeamAdminService.MERCHANT_STAFF_ROLE_ID),
                new OpsUserRole(opsMember, 1L)));
        when(userRoleMapper.findByIdUserId(multiMerchantMember)).thenReturn(List.of(
                new OpsUserRole(multiMerchantMember, MerchantTeamAdminService.MERCHANT_ROLE_ID)));
        when(userMerchantMapper.findByIdUserId(pureMember)).thenReturn(List.of(
                new OpsUserMerchant(pureMember, MID)));
        when(userMerchantMapper.findByIdUserId(multiMerchantMember)).thenReturn(List.of(
                new OpsUserMerchant(multiMerchantMember, MID),
                new OpsUserMerchant(multiMerchantMember, "MCH-B")));
        when(merchantMapper.casExitComplete(eq(MID), eq(OPERATOR), eq(NOW)))
                .thenAnswer(inv -> {
                    merchant.setExitStatus("EXIT_COMPLETED");
                    return 1;
                });

        var view = service.disableTeamForExit(OPERATOR, MID);

        assertEquals("EXIT_COMPLETED", view.exitStatus());
        assertEquals(1, view.teamDisabledCount());
        assertTrue(view.teamSkippedUserIds().containsAll(List.of(opsMember, multiMerchantMember)));
        verify(opsRbacService).disableOperator(OPERATOR, pureMember);
        verify(opsRbacService, never()).disableOperator(OPERATOR, opsMember);
        verify(opsRbacService, never()).disableOperator(OPERATOR, multiMerchantMember);
    }

    @Test
    @DisplayName("净额/欠款计算：负钱包被押金覆盖时欠款为 0")
    void netAndDebtCalculation() {
        assertEquals(1_000L, MerchantGovernanceService.computeNetCents(-1_000L, 2_000L));
        assertEquals(0L, MerchantGovernanceService.computeDebtCents(1_000L));
        assertEquals(0L, MerchantGovernanceService.computeDebtCents(0L));
        assertEquals(3_000L, MerchantGovernanceService.computeDebtCents(-3_000L));
    }
}
