package com.aicabinet.jiangyi.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.aicabinet.jiangyi.auth.DeviceTokenIssueGuard;
import com.aicabinet.jiangyi.auth.DeviceTokenIssueGuard.Decision;
import com.aicabinet.jiangyi.auth.DeviceTokenIssueGuard.KnownState;
import com.aicabinet.jiangyi.auth.DeviceTokenService;
import com.aicabinet.jiangyi.client.TradeInternalClient;
import com.aicabinet.jiangyi.client.TradeInternalClient.JiangyiDeviceView;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class DeviceTokenControllerTest {

    private DeviceTokenService tokenService;
    private TradeInternalClient tradeClient;
    private DeviceTokenIssueGuard issueGuard;
    private HttpServletRequest httpRequest;
    private DeviceTokenController controller;

    @BeforeEach
    void setUp() {
        tokenService = mock(DeviceTokenService.class);
        tradeClient = mock(TradeInternalClient.class);
        issueGuard = mock(DeviceTokenIssueGuard.class);
        httpRequest = mock(HttpServletRequest.class);
        controller = new DeviceTokenController(tokenService, tradeClient, issueGuard, "test-secret");
        when(tradeClient.deviceBySn("SN-1")).thenReturn(Optional.of(device()));
        when(tokenService.issue(any())).thenReturn("jwt-token");
        when(issueGuard.fingerprint(any())).thenReturn("fp-known");
        when(issueGuard.peekKnown(anyString(), anyString())).thenReturn(KnownState.KNOWN);
        when(issueGuard.tryAcquire(anyString(), anyString()))
                .thenReturn(new Decision(true, true, false, 1, -1));
        when(issueGuard.newSourceAlertCooldownMs()).thenReturn(3_600_000L);
    }

    private static JiangyiDeviceView device() {
        return device("SN-1", "identifier-1", "BOUND", true);
    }

    private static JiangyiDeviceView device(String sn, String identifier, String status,
                                            Boolean authEnabled) {
        return new JiangyiDeviceView("D-1", sn, identifier, "M-1", "v1",
                status, 1L, null, Instant.now(), authEnabled);
    }

    private Map200 issue(String sn) {
        return new Map200(controller.issueToken(
                new DeviceTokenController.TokenIssueRequest(sn), httpRequest));
    }

    private record Map200(java.util.Map<String, Object> body) {
        int status() {
            return (Integer) body.get("status");
        }
    }

    @Test
    void knownSource_successWithoutNewSourceAlert() {
        assertEquals(200, issue("SN-1").status());
        verify(issueGuard).recordSuccessfulIssue("SN-1", "fp-known");
        verify(tradeClient, never()).postOpsAlert(anyString(), anyString(), anyString());
    }

    @Test
    void newSource_successAlertsNewSource() {
        when(issueGuard.fingerprint(any())).thenReturn("fp-new");
        when(issueGuard.peekKnown(anyString(), anyString())).thenReturn(KnownState.NEW_SOURCE);
        when(issueGuard.tryAcquire(anyString(), anyString()))
                .thenReturn(new Decision(true, false, false, 1, 1));

        assertEquals(200, issue("SN-1").status());
        verify(tradeClient).postOpsAlert(eq("JIANGYI_TOKEN_NEW_SOURCE"), eq("D-1"),
                contains("签发成功"));
    }

    @Test
    void firstSeenSource_successAlertsFirstSeen() {
        when(issueGuard.peekKnown(anyString(), anyString())).thenReturn(KnownState.FIRST_SEEN);
        when(issueGuard.tryAcquire(anyString(), anyString()))
                .thenReturn(new Decision(true, false, true, 1, 1));

        assertEquals(200, issue("SN-1").status());
        verify(tradeClient).postOpsAlert(eq("JIANGYI_TOKEN_SOURCE_FIRST_SEEN"), eq("D-1"),
                contains("首次记录"));
    }

    @Test
    void newSource_rejectedNotBoundAlertsButKnownSourceDoesNot() {
        when(tradeClient.deviceBySn("SN-1"))
                .thenReturn(Optional.of(device("SN-1", "identifier-1", "UNBOUND", true)));
        when(issueGuard.peekKnown(anyString(), anyString())).thenReturn(KnownState.NEW_SOURCE);

        ResponseStatusException error = assertThrows(ResponseStatusException.class, () -> issue("SN-1"));
        assertEquals(HttpStatus.FORBIDDEN, error.getStatusCode());
        verify(tradeClient).postOpsAlert(eq("JIANGYI_TOKEN_NEW_SOURCE"), eq("D-1"),
                contains("未绑定"));
        verify(tokenService, never()).issue(any());

        // 已知来源同类拒绝不发新来源告警
        when(issueGuard.peekKnown(anyString(), anyString())).thenReturn(KnownState.KNOWN);
        assertThrows(ResponseStatusException.class, () -> issue("SN-1"));
        verify(tradeClient, times(1)).postOpsAlert(eq("JIANGYI_TOKEN_NEW_SOURCE"),
                anyString(), anyString());
    }

    @Test
    void newSourceAlert_cooldownAggregatesSameSourceButNotDifferentSource() {
        when(tradeClient.deviceBySn("SN-1"))
                .thenReturn(Optional.of(device("SN-1", "identifier-1", "BOUND", false)));
        when(issueGuard.peekKnown(anyString(), anyString())).thenReturn(KnownState.NEW_SOURCE);
        when(issueGuard.fingerprint(any())).thenReturn("fp-a");

        assertThrows(ResponseStatusException.class, () -> issue("SN-1"));
        assertThrows(ResponseStatusException.class, () -> issue("SN-1"));
        verify(tradeClient, times(1)).postOpsAlert(eq("JIANGYI_TOKEN_NEW_SOURCE"),
                anyString(), anyString());

        when(issueGuard.fingerprint(any())).thenReturn("fp-b");
        assertThrows(ResponseStatusException.class, () -> issue("SN-1"));
        verify(tradeClient, times(2)).postOpsAlert(eq("JIANGYI_TOKEN_NEW_SOURCE"),
                anyString(), anyString());
    }

    @Test
    void quotaExceeded_unknownSourceAlertsBurstAndNewSource_knownSourceOnlyBurst() {
        when(issueGuard.tryAcquire(anyString(), anyString()))
                .thenReturn(new Decision(false, false, false, 3, 7));
        ResponseStatusException error = assertThrows(ResponseStatusException.class, () -> issue("SN-1"));
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, error.getStatusCode());
        verify(tradeClient).postOpsAlert(eq("JIANGYI_TOKEN_ISSUE_BURST"), eq("D-1"), anyString());
        verify(tradeClient).postOpsAlert(eq("JIANGYI_TOKEN_NEW_SOURCE"), eq("D-1"),
                contains("配额超限"));
        verify(tokenService, never()).issue(any());
    }

    @Test
    void guardUnavailable_failsClosed() {
        when(issueGuard.tryAcquire(anyString(), anyString()))
                .thenThrow(new IllegalStateException("redis down"));
        ResponseStatusException error = assertThrows(ResponseStatusException.class, () -> issue("SN-1"));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, error.getStatusCode());
        verify(tokenService, never()).issue(any());
    }

    @Test
    void bindingMismatch_blankIdentifierOrSnMismatchRejected() {
        when(tradeClient.deviceBySn("SN-1"))
                .thenReturn(Optional.of(device("SN-1", " ", "BOUND", true)));
        ResponseStatusException error = assertThrows(ResponseStatusException.class, () -> issue("SN-1"));
        assertEquals(HttpStatus.FORBIDDEN, error.getStatusCode());
        verify(tradeClient).postOpsAlert(eq("JIANGYI_TOKEN_BINDING_MISMATCH"), eq("D-1"), anyString());
        verify(tokenService, never()).issue(any());

        when(tradeClient.deviceBySn("SN-1"))
                .thenReturn(Optional.of(device("SN-OTHER", "identifier-1", "BOUND", true)));
        assertThrows(ResponseStatusException.class, () -> issue("SN-1"));
        verify(tokenService, never()).issue(any());
    }

    @Test
    void notActivated_nullAuthEnabledRejected() {
        when(tradeClient.deviceBySn("SN-1"))
                .thenReturn(Optional.of(device("SN-1", "identifier-1", "BOUND", null)));
        ResponseStatusException error = assertThrows(ResponseStatusException.class, () -> issue("SN-1"));
        assertEquals(HttpStatus.FORBIDDEN, error.getStatusCode());
        verify(tradeClient).postOpsAlert(eq("JIANGYI_TOKEN_UNACTIVATED"), eq("D-1"), anyString());
        verify(tokenService, never()).issue(any());
    }

    @Test
    void canonicalSnFromTradeUsedForGuard_despiteRequestCaseAndWhitespace() {
        when(tradeClient.deviceBySn("sn-1")).thenReturn(Optional.of(device()));

        assertEquals(200, issue(" sn-1 ").status());
        verify(issueGuard).tryAcquire(eq("SN-1"), anyString());
        verify(issueGuard).recordSuccessfulIssue(eq("SN-1"), anyString());
    }
}
