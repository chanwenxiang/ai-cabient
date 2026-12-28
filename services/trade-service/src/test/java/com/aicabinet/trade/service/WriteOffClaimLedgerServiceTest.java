package com.aicabinet.trade.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.aicabinet.trade.domain.InventoryWriteOff;
import com.aicabinet.trade.mapper.InventoryWriteOffMapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.server.ResponseStatusException;

/** 待索赔台账：wire page 0 起 → MyBatis-Plus Page 1 起的换算与日期区间校验。 */
@ExtendWith(MockitoExtension.class)
class WriteOffClaimLedgerServiceTest {

    @Mock private InventoryWriteOffMapper writeOffMapper;

    @Test
    void listClaimsConvertsZeroBasedPageAndClampsSize() {
        Page<InventoryWriteOff> empty = new Page<>(2, 100);
        empty.setRecords(List.of());
        empty.setTotal(0);
        when(writeOffMapper.selectPage(any(), any())).thenReturn(empty);
        var service = new WriteOffClaimLedgerService(writeOffMapper);

        var result = service.listClaims(null, null, null, 88L, 1, 500);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Page<InventoryWriteOff>> captor = ArgumentCaptor.forClass(Page.class);
        verify(writeOffMapper).selectPage(captor.capture(), any());
        assertEquals(2L, captor.getValue().getCurrent(), "wire 第 2 页(page=1) 须换算为 MP current=2");
        assertEquals(100L, captor.getValue().getSize(), "size 须钳到 100");
        assertEquals(1, result.page());
        assertEquals(100, result.size());
    }

    @Test
    void listClaimsRejectsInvertedDateRange() {
        var service = new WriteOffClaimLedgerService(writeOffMapper);
        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> service.listClaims(null, LocalDate.of(2026, 12, 2),
                        LocalDate.of(2026, 12, 1), 0, 20));
        assertEquals(400, e.getStatusCode().value());
    }
}
