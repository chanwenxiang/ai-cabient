package com.aicabinet.trade.service;

import com.aicabinet.common.dto.CouponDto;
import com.aicabinet.trade.mapper.CouponDefinitionMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class InviteCouponIssuerTest {

    @Mock private CouponDefinitionMapper definitionRepository;
    @Mock private CouponService couponService;

    @Test
    void newcomerCoupon_usesStableSourceRefSoRetryCannotIssueTwice() {
        when(definitionRepository.findActiveIdBySystemCode(InviteCouponIssuer.CODE_NEWCOMER)).thenReturn(20L);
        org.mockito.Mockito.lenient().when(couponService.issueToUser(100L, 20L))
                .thenReturn(org.mockito.Mockito.mock(CouponDto.class));
        org.mockito.Mockito.lenient().when(couponService.issueToUser(null, 100L, 20L, "INVITE_NEWCOMER:100"))
                .thenReturn(org.mockito.Mockito.mock(CouponDto.class));
        InviteCouponIssuer issuer = new InviteCouponIssuer(definitionRepository, couponService);

        issuer.issue(100L, InviteCouponIssuer.CODE_NEWCOMER);

        verify(couponService).issueToUser(null, 100L, 20L, "INVITE_NEWCOMER:100");
    }
}
