package com.aicabinet.trade.api;

import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.domain.FileAttachment;
import com.aicabinet.trade.service.FileAttachmentService;
import com.aicabinet.trade.service.MediaAssetService;
import com.aicabinet.trade.service.PrivateMediaAccessService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;

/**
 * Media endpoints used by {@code <img src>} (no Authorization header).
 * Product catalog images, brand logos and ad-asset previews are public by opaque id;
 * ops avatars / business licenses are private media: ownership-checked per viewer
 * (PrivateMediaAccessService，无权与不存在同回 404 防自增 fileId 枚举，同源 <img>
 * 经 HttpOnly 会话 Cookie 鉴权）。
 */
@RestController
@RequestMapping("/api/v2/media")
public class MediaController {

    private final FileAttachmentService fileAttachmentService;
    private final MediaAssetService mediaAssetService;
    private final PrivateMediaAccessService privateMediaAccessService;

    public MediaController(FileAttachmentService fileAttachmentService,
                           MediaAssetService mediaAssetService,
                           PrivateMediaAccessService privateMediaAccessService) {
        this.fileAttachmentService = fileAttachmentService;
        this.mediaAssetService = mediaAssetService;
        this.privateMediaAccessService = privateMediaAccessService;
    }

    @GetMapping("/sku-images/{fileId}")
    public void skuImage(HttpServletRequest request,
                         @PathVariable("fileId") Long fileId,
                         HttpServletResponse response) throws IOException {
        FileAttachment row = fileAttachmentService.requireSkuImage(fileId);
        fileAttachmentService.stream(row, request, response);
    }

    /** H43+路1：运营头像私有——仅本人或平台管理员，无权 404 防枚举。 */
    @GetMapping("/ops-avatars/{fileId}")
    public void opsAvatar(HttpServletRequest request,
                          @PathVariable("fileId") Long fileId,
                          HttpServletResponse response) throws IOException {
        Long viewerId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        FileAttachment row = privateMediaAccessService.requireOpsAvatarForViewer(viewerId, fileId);
        fileAttachmentService.stream(row, request, response);
    }

    @GetMapping("/ops-brand/{fileId}")
    public void opsBrand(HttpServletRequest request,
                         @PathVariable("fileId") Long fileId,
                         HttpServletResponse response) throws IOException {
        FileAttachment row = fileAttachmentService.requireOpsBrandLogo(fileId);
        fileAttachmentService.stream(row, request, response);
    }

    /**
     * MA-404+路1：商户营业执照图（提现资质）私有——平台侧须权限码
     * ops:merchant:license:view + 商户范围，或所属商户本人/上传者；
     * 无权 404 防枚举，访问落审计（见 PrivateMediaAccessService）。
     */
    @GetMapping("/business-licenses/{fileId}")
    public void businessLicense(HttpServletRequest request,
                                @PathVariable("fileId") Long fileId,
                                HttpServletResponse response) throws IOException {
        Long viewerId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        FileAttachment row = privateMediaAccessService.requireBusinessLicenseForViewer(viewerId, fileId);
        fileAttachmentService.stream(row, request, response);
    }

    @GetMapping("/ad-assets/{assetId}")
    public void adAsset(@PathVariable("assetId") Long assetId,
                        HttpServletRequest request,
                        HttpServletResponse response) {
        mediaAssetService.streamPreview(assetId, request, response);
    }
}
