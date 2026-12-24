package com.aicabinet.trade.api;

import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.domain.FileAttachment;
import com.aicabinet.trade.service.FileAttachmentService;
import com.aicabinet.trade.service.PrivateMediaAccessService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * H43+安全修复路1：私有媒体（运营头像/营业执照）走归属校验，
 * 无权与不存在同回 404，防止按自增 fileId 枚举（未登录在拦截器层 401）。
 * 归属判定本身见 PrivateMediaAccessServiceTest。
 */
@ExtendWith(MockitoExtension.class)
class MediaControllerTest {

    @Mock private FileAttachmentService fileAttachmentService;
    @Mock private PrivateMediaAccessService privateMediaAccessService;
    @Mock private HttpServletRequest request;
    @Mock private HttpServletResponse response;

    private MediaController controller;

    @BeforeEach
    void setUp() {
        controller = new MediaController(fileAttachmentService, null, privateMediaAccessService);
    }

    @Test
    void opsAvatar_unauthorized_shouldBe404AndNotStream() throws Exception {
        when(request.getAttribute(AuthInterceptor.ATTR_USER_ID)).thenReturn(5L);
        when(privateMediaAccessService.requireOpsAvatarForViewer(5L, 9L))
                .thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND, "头像不存在"));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> controller.opsAvatar(request, 9L, response));

        assertEquals(404, ex.getStatusCode().value());
        verify(fileAttachmentService, never()).stream(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void opsAvatar_owner_shouldStream() throws Exception {
        FileAttachment row = new FileAttachment();
        when(request.getAttribute(AuthInterceptor.ATTR_USER_ID)).thenReturn(100_000_001L);
        when(privateMediaAccessService.requireOpsAvatarForViewer(100_000_001L, 9L)).thenReturn(row);
        doNothing().when(fileAttachmentService).stream(row, request, response);

        controller.opsAvatar(request, 9L, response);

        verify(fileAttachmentService).stream(row, request, response);
    }

    @Test
    void businessLicense_unauthorized_shouldBe404AndNotStream() throws Exception {
        when(request.getAttribute(AuthInterceptor.ATTR_USER_ID)).thenReturn(100_000_002L);
        when(privateMediaAccessService.requireBusinessLicenseForViewer(100_000_002L, 42L))
                .thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND, "营业执照照片不存在"));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> controller.businessLicense(request, 42L, response));

        assertEquals(404, ex.getStatusCode().value());
        verify(fileAttachmentService, never()).stream(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void businessLicense_authorized_shouldStream() throws Exception {
        FileAttachment row = new FileAttachment();
        when(request.getAttribute(AuthInterceptor.ATTR_USER_ID)).thenReturn(100_000_001L);
        when(privateMediaAccessService.requireBusinessLicenseForViewer(100_000_001L, 42L)).thenReturn(row);
        doNothing().when(fileAttachmentService).stream(row, request, response);

        controller.businessLicense(request, 42L, response);

        verify(fileAttachmentService).stream(row, request, response);
    }
}
