package com.aicabinet.trade.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aicabinet.trade.config.MinioProperties;
import org.junit.jupiter.api.Test;

/**
 * 第13轮：MinIO 预签名守卫——只签本平台桶、file:// 不透传、有效期钳制 24h。
 * 全部离线：异桶/file 在触达 MinioClient 前被拒；同桶用 public-endpoint 本地签名。
 */
class MinioVideoServicePresignGuardTest {

    private static MinioVideoService service() {
        return new MinioVideoService(new MinioProperties(
                "http://127.0.0.1:9000",
                "https://files.example.com",
                "test-access-key",
                "test-secret-key",
                "platform-bucket",
                3600));
    }

    @Test
    void foreignBucketIsRejectedForAllSchemes() {
        MinioVideoService svc = service();
        assertTrue(svc.presignDownloadUrl("minio://other-bucket/secret.mp4", 3600).isEmpty());
        assertTrue(svc.presignDownloadUrl("oss://other-bucket/secret.mp4", 3600).isEmpty());
        assertTrue(svc.presignDownloadUrl("s3://other-bucket/secret.mp4", 3600).isEmpty());
        assertTrue(svc.presignDownloadUrl("minio://platform-bucket", 3600).isEmpty());
        assertTrue(svc.presignDownloadUrl("minio://platform-bucket/", 3600).isEmpty());
    }

    @Test
    void fileUriIsNotPassedThrough() {
        assertTrue(service().presignDownloadUrl("file:///etc/passwd", 3600).isEmpty());
    }

    @Test
    void expiryIsClampedTo24Hours() {
        assertEquals(60, MinioVideoService.clampPresignExpiry(0));
        assertEquals(60, MinioVideoService.clampPresignExpiry(-5));
        assertEquals(3600, MinioVideoService.clampPresignExpiry(3600));
        assertEquals(86400, MinioVideoService.clampPresignExpiry(7 * 24 * 3600));
        // 配置层同步钳制
        assertEquals(86400, new MinioProperties("e", "p", "a", "s", "b", 999999)
                .presignExpirySeconds());
    }

    @Test
    void ownBucketPresignsWithClampedExpiry() {
        var url = service().presignDownloadUrl("minio://platform-bucket/video/a.mp4", 999999);
        assertTrue(url.isPresent(), "同桶预签名应成功（本地签名，无网络）");
        assertTrue(url.get().contains("X-Amz-Expires=86400"), url.get());
    }
}
