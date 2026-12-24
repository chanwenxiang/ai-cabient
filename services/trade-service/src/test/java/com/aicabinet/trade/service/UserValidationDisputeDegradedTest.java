package com.aicabinet.trade.service;

import com.aicabinet.trade.config.CheckoutProperties;
import com.aicabinet.trade.domain.UserAccount;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.MerchantOpsConfigMapper;
import com.aicabinet.trade.mapper.UserAccountMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 纠纷降级开门闸（2026-12-24 拍板）：驳回达阈值先降级（必须冻结预授权）不自动拉黑。
 * 降级用户即使免密就绪也不放行免密，必须过余额冻结闸；文案通用，不透传降级原因。
 */
@ExtendWith(MockitoExtension.class)
class UserValidationDisputeDegradedTest {

    @Mock private UserInfoMapper userInfoRepository;
    @Mock private UserAccountMapper userAccountRepository;
    @Mock private RiskControlService riskControlService;
    @Mock private PayScoreService payScoreService;
    @Mock private ConsumerPreauthService consumerPreauthService;
    @Mock private CabinetOrderMapper orderRepository;
    @Mock private SystemConfigService systemConfigService;

    private UserValidationService service() {
        when(systemConfigService.getBoolean("debt.block_open_on_pending", true)).thenReturn(true);
        when(orderRepository.countByUserIdAndStatus(anyLong(), any())).thenReturn(0L);
        UserInfo user = new UserInfo();
        user.setUserId(1001L);
        when(userInfoRepository.findById(1001L)).thenReturn(Optional.of(user));
        return new UserValidationService(
                userInfoRepository, userAccountRepository, riskControlService, payScoreService,
                new CheckoutProperties(false, 0), consumerPreauthService,
                mock(DeviceInfoMapper.class), mock(MerchantOpsConfigMapper.class),
                orderRepository, systemConfigService);
    }

    @Test
    @DisplayName("降级 + 免密就绪 + 余额不足 ⇒ 412 通用余额文案，不透传降级/驳回原因")
    void degradedPasswordFreeInsufficientBalance_blockedGeneric() {
        when(riskControlService.isDisputeDegraded(1001L)).thenReturn(true);
        when(userAccountRepository.findById(1001L)).thenReturn(Optional.of(new UserAccount()));
        when(consumerPreauthService.resolvePreauthCents("DEV-1")).thenReturn(2000);
        when(consumerPreauthService.availableCents(any())).thenReturn(0);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service().validateCanOpenDoor(1001L, "DEV-1", "WECHAT"));

        String body = String.valueOf(ex.getBody());
        assertTrue(body.contains("余额不足"), "应报通用余额不足，实际：" + body);
        assertTrue(!body.contains("降级") && !body.contains("驳回") && !body.contains("纠纷"),
                "不应透传内部风控原因，实际：" + body);
    }

    @Test
    @DisplayName("降级 + 余额充足 ⇒ 放行（走冻结预授权路径）")
    void degradedWithBalance_allowed() {
        when(riskControlService.isDisputeDegraded(1001L)).thenReturn(true);
        when(userAccountRepository.findById(1001L)).thenReturn(Optional.of(new UserAccount()));
        when(consumerPreauthService.resolvePreauthCents("DEV-1")).thenReturn(2000);
        when(consumerPreauthService.availableCents(any())).thenReturn(5000);

        assertDoesNotThrow(() -> service().validateCanOpenDoor(1001L, "DEV-1", "WECHAT"));
    }

    @Test
    @DisplayName("未降级 + 免密就绪 ⇒ 原免密放行不变（不查余额）")
    void notDegradedPasswordFree_allowed() {
        when(riskControlService.isDisputeDegraded(1001L)).thenReturn(false);
        when(payScoreService.isPasswordFreeReadyForChannel(any(UserInfo.class), any()))
                .thenReturn(true);

        assertDoesNotThrow(() -> service().validateCanOpenDoor(1001L, "DEV-1", "WECHAT"));
    }
}
