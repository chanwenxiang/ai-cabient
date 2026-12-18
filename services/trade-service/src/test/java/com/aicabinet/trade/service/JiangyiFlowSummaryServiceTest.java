package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.JiangyiDevice;
import com.aicabinet.trade.domain.JiangyiSkuJiangyiLink;
import com.aicabinet.trade.mapper.JiangyiDeviceMapper;
import com.aicabinet.trade.mapper.JiangyiSkuJiangyiLinkMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.when;

/** 四步导航数字面板：只读本地挂接快照与柜机，按 V16 新状态聚合。 */
@ExtendWith(MockitoExtension.class)
class JiangyiFlowSummaryServiceTest {

    @Mock private JiangyiSkuJiangyiLinkMapper linkMapper;
    @Mock private JiangyiDeviceMapper deviceMapper;

    @Test
    void aggregatesNewFlowStatesAndLeavesVendorErrorNull() {
        List<JiangyiSkuJiangyiLink> links = List.of(
                link("READY"),
                link("CABINET_PENDING"),
                link("NEED_PHONE"),
                link("REJECTED"),
                link("REVIEWING"),
                link("CABINET_REVIEWING"),
                new JiangyiSkuJiangyiLink());
        when(linkMapper.listBoundAll()).thenReturn(links);
        when(deviceMapper.listBound()).thenReturn(List.of(new JiangyiDevice(), new JiangyiDevice()));

        JiangyiFlowSummaryService.FlowSummaryView view =
                new JiangyiFlowSummaryService(linkMapper, deviceMapper).view();

        assertEquals(7, view.linkedSkus());
        assertEquals(2, view.boundCabinets());
        assertEquals(2, view.needPhoneCapture());
        assertEquals(1, view.phoneReviewing());
        assertEquals(2, view.readyToRestock());
        assertEquals(1, view.cabinetPending());
        assertNull(view.vendorError());
    }

    @Test
    void emptyLinksAndCabinetsYieldZeroCounts() {
        when(linkMapper.listBoundAll()).thenReturn(List.of());
        when(deviceMapper.listBound()).thenReturn(List.of());

        JiangyiFlowSummaryService.FlowSummaryView view =
                new JiangyiFlowSummaryService(linkMapper, deviceMapper).view();

        assertEquals(0, view.linkedSkus());
        assertEquals(0, view.boundCabinets());
        assertEquals(0, view.needPhoneCapture());
        assertEquals(0, view.phoneReviewing());
        assertEquals(0, view.readyToRestock());
        assertEquals(0, view.cabinetPending());
    }

    private static JiangyiSkuJiangyiLink link(String state) {
        JiangyiSkuJiangyiLink l = new JiangyiSkuJiangyiLink();
        l.setJiangyiState(state);
        return l;
    }
}
