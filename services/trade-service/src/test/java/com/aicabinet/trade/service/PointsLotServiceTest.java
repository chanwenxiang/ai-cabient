package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.Member;
import com.aicabinet.trade.domain.MemberPointsLot;
import com.aicabinet.trade.mapper.MemberPointsLotMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** V618（C12）：积分批次 FIFO 消费、退款扣回优先原订单批次、对账收敛。 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PointsLotServiceTest {

    @Mock MemberPointsLotMapper lotRepository;
    private PointsLotService service;

    @BeforeEach
    void setUp() {
        service = new PointsLotService(lotRepository);
    }

    private static MemberPointsLot lot(long id, int remaining, Instant expireAt, String sourceRef) {
        MemberPointsLot lot = new MemberPointsLot();
        lot.setLotId(id);
        lot.setMemberId(1L);
        lot.setEarnedPoints(remaining);
        lot.setRemainingPoints(remaining);
        lot.setExpireAt(expireAt);
        lot.setSourceRef(sourceRef);
        lot.setCreatedAt(Instant.now().minus(10, ChronoUnit.DAYS));
        return lot;
    }

    @Test
    void consumeFifo_earliestExpiryFirst_nonExpiringLast() {
        MemberPointsLot late = lot(2L, 100, Instant.now().plus(300, ChronoUnit.DAYS), "O2");
        MemberPointsLot early = lot(1L, 50, Instant.now().plus(10, ChronoUnit.DAYS), "O1");
        MemberPointsLot never = lot(3L, 100, null, null);
        when(lotRepository.findRemainingByMemberId(1L)).thenReturn(List.of(late, never, early));

        int consumed = service.consumeFifo(1L, 80);

        assertEquals(80, consumed);
        assertEquals(0, early.getRemainingPoints(), "最早到期先花");
        assertEquals(70, late.getRemainingPoints());
        assertEquals(100, never.getRemainingPoints(), "不过期批次最后动");
    }

    @Test
    void clawback_prefersOriginalOrderLot() {
        MemberPointsLot earlyOther = lot(1L, 100, Instant.now().plus(10, ChronoUnit.DAYS), "OTHER");
        MemberPointsLot orderLot = lot(2L, 60, Instant.now().plus(300, ChronoUnit.DAYS), "O-9");
        when(lotRepository.findRemainingByMemberId(1L)).thenReturn(List.of(earlyOther, orderLot));

        int consumed = service.consumeForOrderClawback(1L, 60, "O-9");

        assertEquals(60, consumed);
        assertEquals(0, orderLot.getRemainingPoints(), "扣回先冲本单批次");
        assertEquals(100, earlyOther.getRemainingPoints());
    }

    @Test
    void reconcile_excessLotsTrimmedFifo() {
        MemberPointsLot early = lot(1L, 100, Instant.now().plus(10, ChronoUnit.DAYS), "O1");
        MemberPointsLot late = lot(2L, 100, Instant.now().plus(300, ChronoUnit.DAYS), "O2");
        when(lotRepository.findRemainingByMemberId(1L)).thenReturn(List.of(late, early));
        Member member = new Member();
        member.setMemberId(1L);
        member.setAvailablePoints(120); // 旁路消费 80 未冲批次

        service.reconcile(member);

        assertEquals(20, early.getRemainingPoints(), "多余批次按 FIFO 冲减视为已消费");
        assertEquals(100, late.getRemainingPoints());
    }

    @Test
    void reconcile_shortfallBackfillsNonExpiringLot() {
        MemberPointsLot only = lot(1L, 30, Instant.now().plus(10, ChronoUnit.DAYS), "O1");
        when(lotRepository.findRemainingByMemberId(1L)).thenReturn(List.of(only));
        Member member = new Member();
        member.setMemberId(1L);
        member.setAvailablePoints(100);

        service.reconcile(member);

        org.mockito.ArgumentCaptor<MemberPointsLot> captor =
                org.mockito.ArgumentCaptor.forClass(MemberPointsLot.class);
        verify(lotRepository).save(captor.capture());
        assertEquals(70, captor.getValue().getRemainingPoints());
        assertEquals("RECONCILE", captor.getValue().getSourceType());
        assertEquals(null, captor.getValue().getExpireAt(), "来源不明不臆造到期日");
    }
}
