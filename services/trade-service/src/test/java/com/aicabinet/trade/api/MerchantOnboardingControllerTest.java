package com.aicabinet.trade.api;

import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.service.MerchantOnboardingService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/** 审批入口严格解析：approve 缺失/写错不得默认当驳回。 */
class MerchantOnboardingControllerTest {

    private MockHttpServletRequest request() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute(AuthInterceptor.ATTR_USER_ID, 1L);
        return request;
    }

    @Test
    void review_missingApprove_rejected() {
        MerchantOnboardingController controller =
                new MerchantOnboardingController(mock(MerchantOnboardingService.class));
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> controller.review(request(), 7L, Map.of("remark", "x")));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
    }

    @Test
    void review_stringApprove_rejected() {
        MerchantOnboardingController controller =
                new MerchantOnboardingController(mock(MerchantOnboardingService.class));
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> controller.review(request(), 7L, Map.of("approve", "true")));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
    }

    @Test
    void review_booleanApprove_delegatesWithSelfReviewFields() {
        MerchantOnboardingService service = mock(MerchantOnboardingService.class);
        MerchantOnboardingController controller = new MerchantOnboardingController(service);
        controller.review(request(), 7L, Map.of(
                "approve", false,
                "remark", "资料不全",
                "selfReviewConfirmed", true,
                "selfReviewReason", "单人值守"));
        verify(service).review(1L, 7L, false, "资料不全", true, "单人值守");
    }
}
