package com.aicabinet.trade.service;

import com.aicabinet.trade.config.CheckoutProperties;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.mapper.ConsumerPreauthHoldMapper;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.aicabinet.trade.mapper.UserAccountMapper;
import com.aicabinet.trade.support.CommissionParamBounds;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * MA-178：设备押金是开门预授权的**第二来源**，读侧原先只有
 * `Math.min(Integer.MAX_VALUE, deposit)` —— 没有业务上界，荒谬值会直接冻结消费者余额。
 * 现在与全局键 checkout.preauth_cents 共用 {@link CommissionParamBounds#PREAUTH_CENTS_CEILING}，
 * 超界的存量行降级回落配置默认（与全局键超限同款处置）。
 */
@ExtendWith(MockitoExtension.class)
class ConsumerPreauthServiceTest {

    @Mock private UserAccountMapper accountRepository;
    @Mock private ShoppingSessionMapper sessionRepository;
    @Mock private DeviceInfoMapper deviceRepository;
    @Mock private ConsumerPreauthHoldMapper holdRepository;
    @Mock private CheckoutProperties checkoutProperties;
    @Mock private BalanceLedgerService balanceLedgerService;
    @Mock private SystemConfigService systemConfigService;
    @Mock private DistributedLockService distributedLockService;

    private ConsumerPreauthService service;

    @BeforeEach
    void setUp() {
        service = new ConsumerPreauthService(accountRepository, sessionRepository, deviceRepository,
                holdRepository, checkoutProperties, balanceLedgerService, systemConfigService,
                distributedLockService);
    }

    @BeforeEach
    void stubConfigUnset() {
        // Mockito 对 int 返回类型默认给 0；MA-294 后 0=「关闭预授权」是显式语义 ⇒
        // 每个用例若没显式 stub getInt 会静默走关闭路径。类级默认 stub 为 -1（未配置哨兵）。
        // lenient：frozenHoldCents/syncPreauthOnto 等纯 hold 表用例不消费此 stub。
        org.mockito.Mockito.lenient().when(systemConfigService.getInt(
                org.mockito.ArgumentMatchers.eq(
                        com.aicabinet.trade.service.SystemConfigService.CHECKOUT_PREAUTH_CENTS),
                org.mockito.ArgumentMatchers.eq(-1))).thenReturn(-1);
    }

    private static DeviceInfo device(long depositCents) {
        DeviceInfo d = new DeviceInfo();
        d.setDeviceId("D-1");
        d.setDepositCents(depositCents);
        return d;
    }

    @Test
    void deviceDepositWithinCeiling_isUsedAsIs() {
        when(deviceRepository.findById("D-1")).thenReturn(Optional.of(device(12_000L)));

        assertEquals(12_000, service.resolvePreauthCents("D-1"));
        // MA-294 后 0 判据前移到方法最前 ⇒ getInt 一定先于设备分支被调用（新契约）；
        // 设备命中时仍不得触碰 checkoutProperties 默认值。
        verify(systemConfigService).getInt(
                com.aicabinet.trade.service.SystemConfigService.CHECKOUT_PREAUTH_CENTS, -1);
        verifyNoInteractions(checkoutProperties);
    }

    @Test
    void deviceDepositOverCeiling_fallsBackToConfigDefault() {
        when(deviceRepository.findById("D-1"))
                .thenReturn(Optional.of(device(CommissionParamBounds.PREAUTH_CENTS_CEILING + 1L)));
        // 未配置哨兵由 @BeforeEach stubConfigUnset 默认提供（-1），此处不再重复 stub
        when(checkoutProperties.resolvePreauthCents()).thenReturn(300);

        assertEquals(300, service.resolvePreauthCents("D-1"),
                "超上界的存量值不能被拿去冻结余额，必须回落配置默认");
    }

    @Test
    void deviceDepositExactlyAtCeiling_isAccepted() {
        when(deviceRepository.findById("D-1"))
                .thenReturn(Optional.of(device((long) CommissionParamBounds.PREAUTH_CENTS_CEILING)));

        assertEquals(CommissionParamBounds.PREAUTH_CENTS_CEILING,
                service.resolvePreauthCents("D-1"));
    }

    /** MA-294（拍板：0 压倒一切）：全局键 0=关闭预授权，必须压倒设备押金分支。 */
    @Test
    void globalZero_overridesDeviceDeposit() {
        org.mockito.Mockito.when(systemConfigService
                .getInt(com.aicabinet.trade.service.SystemConfigService.CHECKOUT_PREAUTH_CENTS, -1))
                .thenReturn(0);

        assertEquals(0, service.resolvePreauthCents("CAB-1"),
                "全局 0（关闭预授权）必须压倒设备押金");
        // 0 压倒一切 ⇒ 设备分支根本不该被走到（stub 会被判 UnnecessaryStubbing，
        // 改用 never() 验证强化语义）
        org.mockito.Mockito.verify(deviceRepository,
                org.mockito.Mockito.never()).findById(org.mockito.ArgumentMatchers.anyString());
    }

    // ==================== AP-02 丢失更新修复（2026-12-08） ====================

    private static com.aicabinet.trade.domain.ConsumerPreauthHold hold(String sessionId, int cents, String status) {
        com.aicabinet.trade.domain.ConsumerPreauthHold h = new com.aicabinet.trade.domain.ConsumerPreauthHold();
        h.setSessionId(sessionId);
        h.setUserId(20L);
        h.setHoldCents(cents);
        h.setStatus(status);
        return h;
    }

    /** 读侧权威：FROZEN hold 金额必须从 hold 表读出（session 快照可能被旧副本覆盖，不可信）。 */
    @Test
    void frozenHoldCents_readsAuthoritativeHoldTable() {
        when(holdRepository.findById("S-HOLD-1")).thenReturn(Optional.of(hold("S-HOLD-1", 10, "FROZEN")));
        assertEquals(10, service.frozenHoldCents("S-HOLD-1"));

        when(holdRepository.findById("S-HOLD-2")).thenReturn(Optional.of(hold("S-HOLD-2", 10, "RELEASED")));
        assertEquals(0, service.frozenHoldCents("S-HOLD-2"), "终态 hold 不得计入");

        when(holdRepository.findById("S-HOLD-3")).thenReturn(Optional.empty());
        assertEquals(0, service.frozenHoldCents("S-HOLD-3"));

        assertEquals(0, service.frozenHoldCents(null));
        assertEquals(0, service.frozenHoldCents(" "));
    }

    /** 写侧同步：调用方持有的旧副本必须被 hold 表状态覆写，杜绝 transition 整行覆盖回写。 */
    @Test
    void syncPreauthOnto_copiesFrozeHoldOntoCallerEntity() {
        com.aicabinet.trade.domain.ShoppingSession session = new com.aicabinet.trade.domain.ShoppingSession();
        session.setSessionId("S-SYNC-1");
        // 模拟 AP-02 实锤现场：快照被旧副本盖成 0/NONE
        session.setPreauthCents(0);
        session.setPreauthStatus("NONE");

        when(holdRepository.findById("S-SYNC-1")).thenReturn(Optional.of(hold("S-SYNC-1", 10, "FROZEN")));
        service.syncPreauthOnto(session);
        assertEquals(10, session.getPreauthCents());
        assertEquals("FROZEN", session.getPreauthStatus());

        // hold 已终态 ⇒ 快照必须归零，不得残留旧值
        when(holdRepository.findById("S-SYNC-2")).thenReturn(Optional.of(hold("S-SYNC-2", 10, "CAPTURED")));
        com.aicabinet.trade.domain.ShoppingSession s2 = new com.aicabinet.trade.domain.ShoppingSession();
        s2.setSessionId("S-SYNC-2");
        s2.setPreauthCents(10);
        s2.setPreauthStatus("FROZEN");
        service.syncPreauthOnto(s2);
        assertEquals(0, s2.getPreauthCents());
        assertEquals("NONE", s2.getPreauthStatus());
    }

    @Test
    void highTier_floorIs100Yuan() {
        DeviceInfo d = device(0L);
        d.setPreauthTier("HIGH");
        when(deviceRepository.findById("D-1")).thenReturn(Optional.of(d));
        when(checkoutProperties.resolvePreauthCents()).thenReturn(2_000);
        assertEquals(10_000, service.resolvePreauthCents("D-1"), "高价档冻结下限 ¥100");
    }

    @Test
    void highTier_explicitDepositAboveFloorWins() {
        DeviceInfo d = device(15_000L);
        d.setPreauthTier("HIGH");
        when(deviceRepository.findById("D-1")).thenReturn(Optional.of(d));
        assertEquals(15_000, service.resolvePreauthCents("D-1"));
    }

    @Test
    void standardTier_keepsExistingChain() {
        DeviceInfo d = device(0L);
        d.setPreauthTier(null);
        when(deviceRepository.findById("D-1")).thenReturn(Optional.of(d));
        when(checkoutProperties.resolvePreauthCents()).thenReturn(2_000);
        assertEquals(2_000, service.resolvePreauthCents("D-1"), "存量默认标准档行为不变");
    }

    // ==================== 2026-12-25 capture/release 终态同步回调用方 ====================

    private static com.aicabinet.trade.domain.ShoppingSession frozenSession(String sessionId) {
        com.aicabinet.trade.domain.ShoppingSession s = new com.aicabinet.trade.domain.ShoppingSession();
        s.setSessionId(sessionId);
        s.setUserId(20L);
        s.setPreauthCents(10);
        s.setPreauthStatus("FROZEN");
        return s;
    }

    private static com.aicabinet.trade.domain.UserAccount account(int balanceCents, int frozenCents) {
        com.aicabinet.trade.domain.UserAccount a = new com.aicabinet.trade.domain.UserAccount();
        a.setUserId(20L);
        a.setBalanceCents(balanceCents);
        a.setFrozenCents(frozenCents);
        return a;
    }

    private void stubPreauthLock() {
        when(distributedLockService.tryLock(anyString(),
                org.mockito.ArgumentMatchers.eq(60L),
                org.mockito.ArgumentMatchers.eq(5L))).thenReturn(true);
    }

    /**
     * 实锤场景：消费 ¥1、预授权 ¥0.10。capture 在 reload 副本上写 CAPTURED 后，
     * 调用方持有的旧副本必须同步翻转，否则其后整行 save 把终态盖回 FROZEN 长期假冻结。
     */
    @Test
    void captureForCharge_syncsCapturedOntoCallerEntity() {
        stubPreauthLock();
        com.aicabinet.trade.domain.ShoppingSession caller = frozenSession("S-CAP-1");
        com.aicabinet.trade.domain.ShoppingSession reloaded = frozenSession("S-CAP-1");
        com.aicabinet.trade.domain.ConsumerPreauthHold hold = hold("S-CAP-1", 10, "FROZEN");
        com.aicabinet.trade.domain.UserAccount account = account(1_000, 10);
        when(sessionRepository.findByIdForUpdate("S-CAP-1")).thenReturn(Optional.of(reloaded));
        when(holdRepository.findByIdForUpdate("S-CAP-1")).thenReturn(Optional.of(hold));
        when(holdRepository.findById("S-CAP-1")).thenReturn(Optional.of(hold));
        when(accountRepository.findByIdForUpdate(20L)).thenReturn(Optional.of(account));

        ConsumerPreauthService.CaptureChargeResult result =
                service.captureForCharge(caller, 100, "O-CAP-1");

        assertEquals(10, result.capturedCents());
        assertEquals(90, result.remainDebitCents());
        assertEquals("CAPTURED", caller.getPreauthStatus(),
                "调用方旧副本必须同步 CAPTURED，不得留 FROZEN 被整行 save 盖回");
        assertEquals("CAPTURED", reloaded.getPreauthStatus());
        assertEquals("CAPTURED", hold.getStatus());
        assertEquals(990, account.getBalanceCents());
        assertEquals(0, account.getFrozenCents());
    }

    /** 渠道腿兄弟入口：release 同样必须把 RELEASED 同步回调用方旧副本。 */
    @Test
    void releaseIfFrozen_syncsReleasedOntoCallerEntity() {
        stubPreauthLock();
        com.aicabinet.trade.domain.ShoppingSession caller = frozenSession("S-REL-1");
        com.aicabinet.trade.domain.ShoppingSession reloaded = frozenSession("S-REL-1");
        com.aicabinet.trade.domain.ConsumerPreauthHold hold = hold("S-REL-1", 10, "FROZEN");
        com.aicabinet.trade.domain.UserAccount account = account(1_000, 10);
        when(sessionRepository.findByIdForUpdate("S-REL-1")).thenReturn(Optional.of(reloaded));
        when(holdRepository.findByIdForUpdate("S-REL-1")).thenReturn(Optional.of(hold));
        when(holdRepository.findById("S-REL-1")).thenReturn(Optional.of(hold));
        when(accountRepository.findByIdForUpdate(20L)).thenReturn(Optional.of(account));

        service.releaseIfFrozen(caller);

        assertEquals("RELEASED", caller.getPreauthStatus(),
                "调用方旧副本必须同步 RELEASED，不得留 FROZEN 被整行 save 盖回");
        assertEquals("RELEASED", reloaded.getPreauthStatus());
        assertEquals("RELEASED", hold.getStatus());
        assertEquals(1_000, account.getBalanceCents());
        assertEquals(0, account.getFrozenCents());
    }

    @Test
    void normalizeTier_unknownReturnsNull() {
        assertEquals(null, ConsumerPreauthService.normalizeTier("VIP"));
        assertEquals("STANDARD", ConsumerPreauthService.normalizeTier(null));
        assertEquals("HIGH", ConsumerPreauthService.normalizeTier(" high "));
    }
}
