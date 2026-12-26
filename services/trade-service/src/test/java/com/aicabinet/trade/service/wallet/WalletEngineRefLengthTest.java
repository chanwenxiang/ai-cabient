package com.aicabinet.trade.service.wallet;

import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.mapper.WalletAccountMapper;
import com.aicabinet.trade.mapper.WalletLedgerMapper;
import com.aicabinet.trade.service.DistributedLockService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * 第10轮批次2：钱包 ref 超长抛错——查重全长、落库截断 64/32 会使幂等失效双入账，
 * 超长幂等键必须在查重/动账前 fail-closed，禁止静默截断。
 */
class WalletEngineRefLengthTest {

    @Test
    void requireRefWithinColumn_boundaryPasses_overlongThrows() {
        assertDoesNotThrow(() -> WalletEngine.requireRefWithinColumn(
                "E".repeat(32), "R".repeat(32), "I".repeat(64)));
        assertDoesNotThrow(() -> WalletEngine.requireRefWithinColumn(null, null, null));

        ResponseStatusException refIdEx = assertThrows(ResponseStatusException.class,
                () -> WalletEngine.requireRefWithinColumn("CREDIT", "ORDER", "I".repeat(65)));
        assertEquals(HttpStatus.BAD_REQUEST, refIdEx.getStatusCode());
        assertThrows(ResponseStatusException.class,
                () -> WalletEngine.requireRefWithinColumn("CREDIT", "R".repeat(33), "I-1"));
        assertThrows(ResponseStatusException.class,
                () -> WalletEngine.requireRefWithinColumn("E".repeat(33), "ORDER", "I-1"));
    }

    @Test
    void txCreditIfAbsent_overlongRefId_throwsBeforeDedupQuery() {
        WalletLedgerMapper ledgerMapper = mock(WalletLedgerMapper.class);
        WalletEngine engine = new WalletEngine(
                mock(WalletAccountMapper.class), ledgerMapper,
                mock(MerchantMapper.class), mock(DistributedLockService.class));

        assertThrows(ResponseStatusException.class, () -> engine.txCreditIfAbsent(
                WalletDomain.MERCHANT, "M-1", 100L, "CREDIT",
                "ORDER", "O-" + "x".repeat(70), "remark"));

        verify(ledgerMapper, never()).findByRef(anyString(), anyString(), anyString(), anyString());
        verify(ledgerMapper, never()).insert(org.mockito.ArgumentMatchers.any());
    }
}
