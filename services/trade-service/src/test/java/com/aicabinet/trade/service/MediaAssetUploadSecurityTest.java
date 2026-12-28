package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.MediaAsset;
import com.aicabinet.trade.mapper.AdCampaignItemMapper;
import com.aicabinet.trade.mapper.PromotionPlacementMapper;
import com.aicabinet.trade.mapper.MediaAssetMapper;
import com.aicabinet.trade.storage.MinioVideoService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MediaAssetUploadSecurityTest {

    @Mock private MediaAssetMapper assetRepository;
    @Mock private AdCampaignItemMapper campaignItemMapper;
    @Mock private PromotionPlacementMapper placementMapper;
    @Mock private MinioVideoService minioVideoService;
    @Mock private DistributedLockService distributedLockService;

    private MediaAssetService service;

    @BeforeEach
    void setUp() {
        service = new MediaAssetService(assetRepository, campaignItemMapper, placementMapper, minioVideoService, distributedLockService, org.mockito.Mockito.mock(com.aicabinet.trade.service.AdminAuditService.class));
    }

    @Test
    void upload_rejectsHtmlMime() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "x.html", "text/html", "<script>alert(1)</script>".getBytes());

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.upload(1L, file, "坏文件", 0, "H5"));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verify(minioVideoService, never()).putObject(anyString(), any(byte[].class), anyString());
    }

    @Test
    void upload_acceptsJpeg() throws Exception {
        // 第19轮C面：魔数+解码校验后，3 字节伪 JPEG 不再入库，须用真实图片字节
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(
                new java.awt.image.BufferedImage(4, 3, java.awt.image.BufferedImage.TYPE_INT_RGB),
                "jpg", out);
        MockMultipartFile file = new MockMultipartFile(
                "file", "ad.jpg", "image/jpeg", out.toByteArray());
        when(minioVideoService.putObject(anyString(), any(byte[].class), eq("image/jpeg")))
                .thenReturn(Optional.of("minio://bucket/ad/x.jpg"));

        var dto = service.upload(1L, file, "海报", 5, "IMAGE");

        assertEquals("IMAGE", dto.assetType());
        assertEquals(4, dto.imageWidth());
        verify(assetRepository).insert(any(MediaAsset.class));
    }

    @Test
    void upload_rejectsHtmlDisguisedAsPng() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "ad.png", "image/png",
                "<html><script>alert(1)</script></html>".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.upload(1L, file, "海报", 5, "IMAGE"));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verify(minioVideoService, never()).putObject(anyString(), any(byte[].class), anyString());
    }

    @Test
    void upload_rejectsFakeMp4AndOversizedPngHeader() {
        MockMultipartFile fakeVideo = new MockMultipartFile(
                "file", "ad.mp4", "video/mp4",
                "<html>not a video at all</html>".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertThrows(ResponseStatusException.class,
                () -> service.upload(1L, fakeVideo, "视频", 5, "VIDEO"));

        // PNG 头声明 20000x20000：解码前按像素上限拒收（解压炸弹）
        byte[] png = new byte[32];
        png[0] = (byte) 0x89; png[1] = 'P'; png[2] = 'N'; png[3] = 'G';
        png[16] = 0x00; png[17] = 0x00; png[18] = 0x4E; png[19] = 0x20; // 20000
        png[20] = 0x00; png[21] = 0x00; png[22] = 0x4E; png[23] = 0x20;
        MockMultipartFile huge = new MockMultipartFile("file", "huge.png", "image/png", png);
        assertThrows(ResponseStatusException.class,
                () -> service.upload(1L, huge, "大图", 5, "IMAGE"));
        verify(minioVideoService, never()).putObject(anyString(), any(byte[].class), anyString());
    }

    @Test
    void upload_rejectsHeicBrandAsMp4AndMatroskaAsWebmAndExtMismatch() {
        byte[] heic = new byte[16];
        System.arraycopy("ftypheic".getBytes(java.nio.charset.StandardCharsets.US_ASCII), 0, heic, 4, 8);
        assertThrows(ResponseStatusException.class, () -> service.upload(1L,
                new MockMultipartFile("file", "ad.mp4", "video/mp4", heic), "视频", 0, "VIDEO"));

        byte[] mkv = new byte[64];
        mkv[0] = 0x1A; mkv[1] = 0x45; mkv[2] = (byte) 0xDF; mkv[3] = (byte) 0xA3;
        System.arraycopy("matroska".getBytes(java.nio.charset.StandardCharsets.US_ASCII), 0, mkv, 16, 8);
        assertThrows(ResponseStatusException.class, () -> service.upload(1L,
                new MockMultipartFile("file", "ad.webm", "video/webm", mkv), "视频", 0, "VIDEO"));

        // PNG 声明改名 .mp4：扩展名与 MIME 不配对直接拒
        assertThrows(ResponseStatusException.class, () -> service.upload(1L,
                new MockMultipartFile("file", "ad.mp4", "image/png", new byte[16]), "图", 5, "IMAGE"));
        verify(minioVideoService, never()).putObject(anyString(), any(byte[].class), anyString());
    }

    @Test
    void streamPreview_rejectsInactive() {
        MediaAsset asset = new MediaAsset();
        asset.setAssetId(9L);
        asset.setStatus("INACTIVE");
        asset.setStorageUri("minio://bucket/ad/x.jpg");
        when(assetRepository.findById(9L)).thenReturn(Optional.of(asset));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.streamPreview(9L, new MockHttpServletRequest(), new MockHttpServletResponse()));

        assertEquals(HttpStatus.NOT_FOUND, ex.getStatusCode());
        verify(minioVideoService, never()).streamTo(anyString(), any(), any());
    }
}
