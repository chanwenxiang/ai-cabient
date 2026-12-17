package com.aicabinet.trade.service;

import com.aicabinet.trade.config.MinioProperties;
import com.aicabinet.trade.domain.FileAttachment;
import com.aicabinet.trade.mapper.DeviceOpsEventMapper;
import com.aicabinet.trade.mapper.FileAttachmentMapper;
import com.aicabinet.trade.storage.MinioVideoService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 媒体缓存（2026-12-17）：商品图等媒体走 stream() 时，带 If-None-Match 且命中
 * content_sha256 派生的 ETag 必须回 304 且不传 body；不命中则回 200 + ETag。
 * 负向对照：无 If-None-Match / 值不匹配时必须回 200，证明 304 判据真的有效。
 */
@ExtendWith(MockitoExtension.class)
class FileAttachmentEtagTest {

    private static final String SHA = "c375216c08d6046514146b0a9b0c84c0bd03e1f3e4daf92f26c5591775f25c84";
    private static final String QUOTED = "\"" + SHA + "\"";

    @Mock private FileAttachmentMapper fileAttachmentMapper;
    @Mock private DeviceOpsEventMapper deviceOpsEventMapper;
    @Mock private MinioVideoService minioVideoService;
    @Mock private MinioProperties minioProperties;
    @Mock private DistributedLockService distributedLockService;

    private FileAttachmentService service;

    @BeforeEach
    void setUp() {
        service = new FileAttachmentService(fileAttachmentMapper, deviceOpsEventMapper, minioVideoService,
                minioProperties, distributedLockService, "./data/attachments");
    }

    private FileAttachment localRow(Path file, long size) {
        FileAttachment row = new FileAttachment();
        row.setStoragePath(file.toUri().toString());
        row.setContentType("image/jpeg");
        row.setFileSize(size);
        row.setContentSha256(SHA);
        return row;
    }

    private Path writeImage(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("a.jpg");
        Files.write(file, "jpeg-bytes".getBytes(StandardCharsets.UTF_8));
        return file;
    }

    @Test
    void ifNoneMatchHits_returns304WithoutBody(@TempDir Path dir) throws Exception {
        Path file = writeImage(dir);
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.addHeader("If-None-Match", QUOTED);
        MockHttpServletResponse resp = new MockHttpServletResponse();

        service.stream(localRow(file, Files.size(file)), req, resp);

        assertEquals(304, resp.getStatus());
        assertEquals(QUOTED, resp.getHeader("ETag"));
        assertEquals("private, max-age=3600, must-revalidate", resp.getHeader("Cache-Control"));
        assertNull(resp.getContentType(), "304 不得带 Content-Type，否则浏览器当成残图");
        assertEquals(0, resp.getContentAsByteArray().length, "304 不得带 body");
    }

    @Test
    void noIfNoneMatch_returns200WithEtagAndBody(@TempDir Path dir) throws Exception {
        Path file = writeImage(dir);
        MockHttpServletResponse resp = new MockHttpServletResponse();

        service.stream(localRow(file, Files.size(file)), new MockHttpServletRequest(), resp);

        assertEquals(200, resp.getStatus());
        assertEquals(QUOTED, resp.getHeader("ETag"));
        assertArrayEquals("jpeg-bytes".getBytes(StandardCharsets.UTF_8), resp.getContentAsByteArray());
    }

    @Test
    void ifNoneMatchMismatch_returns200_negativeControl(@TempDir Path dir) throws Exception {
        Path file = writeImage(dir);
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.addHeader("If-None-Match", "\"deadbeef\"");
        MockHttpServletResponse resp = new MockHttpServletResponse();

        service.stream(localRow(file, Files.size(file)), req, resp);

        assertEquals(200, resp.getStatus(), "负向对照：值不匹配必须回 200，证明 304 判据非恒真");
        assertArrayEquals("jpeg-bytes".getBytes(StandardCharsets.UTF_8), resp.getContentAsByteArray());
    }

    @Test
    void emptySha_noEtag_still200(@TempDir Path dir) throws Exception {
        Path file = writeImage(dir);
        FileAttachment row = localRow(file, Files.size(file));
        row.setContentSha256(null);
        MockHttpServletResponse resp = new MockHttpServletResponse();

        service.stream(row, new MockHttpServletRequest(), resp);

        assertEquals(200, resp.getStatus());
        assertNull(resp.getHeader("ETag"), "无 sha256 时不得伪造 ETag");
        assertEquals("private, max-age=3600", resp.getHeader("Cache-Control"));
    }

    @Test
    void etagMatches_weakAndMultiValue() {
        assertTrue(MinioVideoService.etagMatches(QUOTED, QUOTED), "精确命中");
        assertTrue(MinioVideoService.etagMatches("\"other\", " + QUOTED, QUOTED), "逗号多值命中");
        assertTrue(MinioVideoService.etagMatches("W/" + QUOTED, QUOTED), "W/ 弱比较命中");
        assertTrue(MinioVideoService.etagMatches("*", QUOTED), "通配符命中");
        assertFalse(MinioVideoService.etagMatches("\"nope\"", QUOTED), "不匹配");
        assertFalse(MinioVideoService.etagMatches(null, QUOTED), "null 不匹配");
    }
}
