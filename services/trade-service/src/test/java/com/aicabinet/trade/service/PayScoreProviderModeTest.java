package com.aicabinet.trade.service;

import com.aicabinet.trade.config.PayScoreProperties;
import com.aicabinet.trade.config.SecurityProperties;
import com.aicabinet.trade.config.WeChatPayProperties;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.mapper.PayScoreOrderMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.payment.WeChatPayScoreClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** U-B1：服务商模式支付分创单必须带 sub_mchid，解析不到 fail-closed 不回落平台号。 */
class PayScoreProviderModeTest {

    private final PayScoreProperties payScoreProperties = mock(PayScoreProperties.class);
    private final SecurityProperties securityProperties = mock(SecurityProperties.class);
    private final WeChatPayProperties weChatPayProperties = mock(WeChatPayProperties.class);
    private final UserInfoMapper userInfoMapper = mock(UserInfoMapper.class);
    private final WeChatPayScoreClient payScoreClient = mock(WeChatPayScoreClient.class);
    private final PayScoreOrderMapper payScoreOrderMapper = mock(PayScoreOrderMapper.class);
    private final ProviderProfitSharingService providerService =
            mock(ProviderProfitSharingService.class);

    private PayScoreService service() {
        when(payScoreProperties.enabled()).thenReturn(true);
        when(payScoreClient.isContractReady()).thenReturn(true);
        when(securityProperties.mockEnabled()).thenReturn(false);
        PayScoreService service = new PayScoreService(payScoreProperties, securityProperties,
                weChatPayProperties, userInfoMapper, null, null, null,
                payScoreClient, payScoreOrderMapper, null);
        service.setProviderProfitSharingService(providerService);
        return service;
    }

    private ShoppingSession session() {
        UserInfo user = new UserInfo();
        user.setUserId(1L);
        user.setPayscoreEnabled(true);
        user.setPayscoreContractId("PS-CONTRACT");
        user.setWxOpenId("openid-1");
        when(userInfoMapper.findById(1L)).thenReturn(Optional.of(user));
        when(payScoreOrderMapper.selectCount(any())).thenReturn(0L);
        ShoppingSession session = new ShoppingSession();
        session.setSessionId("S-1");
        session.setUserId(1L);
        session.setDeviceId("D-1");
        return session;
    }

    @Test
    void providerModeOn_createServiceOrderCarriesSubMchId() throws Exception {
        when(providerService.isEnabled()).thenReturn(true);
        when(providerService.resolveSubMchIdForDevice("D-1"))
                .thenReturn(Optional.of("SUB-1"));
        when(payScoreClient.createServiceOrder(any(), any(), any(), anyInt(), any(), any(),
                eq("SUB-1")))
                .thenReturn(new ObjectMapper().readTree("{\"state\":\"CREATED\"}"));

        service().openServiceOrderForShopping(session(), 5_000);

        verify(payScoreClient).createServiceOrder(eq("S-1"), eq("openid-1"), any(),
                eq(5_000), any(), any(), eq("SUB-1"));
        verify(payScoreOrderMapper).insert(any());
    }

    @Test
    void providerModeOn_noSubMchId_failClosedNoOrderCreated() {
        when(providerService.isEnabled()).thenReturn(true);
        when(providerService.resolveSubMchIdForDevice("D-1"))
                .thenReturn(Optional.empty());

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service().openServiceOrderForShopping(session(), 5_000));

        assertEquals(HttpStatus.PRECONDITION_FAILED, error.getStatusCode());
        verify(payScoreClient, never()).createServiceOrder(any(), any(), any(), anyInt(),
                any(), any(), any());
        verify(payScoreOrderMapper, never()).insert(any());
    }
}
