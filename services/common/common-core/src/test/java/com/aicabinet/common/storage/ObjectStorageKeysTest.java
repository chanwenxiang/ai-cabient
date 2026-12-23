package com.aicabinet.common.storage;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ObjectStorageKeysTest {

    private static String todayShanghai() {
        return LocalDate.now(ZoneId.of("Asia/Shanghai")).format(DateTimeFormatter.ofPattern("yyyy/MM/dd"));
    }

    @Test
    void disputeEvidenceKey_formatsPathAndNormalizesExtension() {
        String d = todayShanghai();
        assertEquals("dispute-evidence/" + d + "/user-42/abc-1.jpg",
                ObjectStorageKeys.disputeEvidenceKey(42L, "abc-1", "JPG"));
        assertEquals("dispute-evidence/" + d + "/user-42/abc-2.png",
                ObjectStorageKeys.disputeEvidenceKey(42L, "abc-2", ".PNG"));
        assertEquals("dispute-evidence/" + d + "/user-42/abc-3.mp4",
                ObjectStorageKeys.disputeEvidenceKey(42L, "abc-3", null), "未传扩展名默认 .mp4");
    }

    @Test
    void sanitizePreventsPathTraversalInTokenAndDeviceId() {
        String key = ObjectStorageKeys.deviceStocktakeEvidenceKey("../../etc", 7L, "a/b\\c token", "jpg");
        String d = todayShanghai();
        assertTrue(key.startsWith("device-stocktake-evidence/" + d + "/"), key);
        // 斜杠与反斜杠都被替换成下划线：deviceId 段直接变成 ".._.._etc"，不产生额外目录层级或 '/../' 逃逸段
        assertFalse(key.contains("/../"), "键内不得出现 '/../' 段");
        assertTrue(key.contains("/.._.._etc/user-7/"), "斜杠必须被清洗成下划线而非保留为目录分隔符: " + key);
        String filename = key.substring(key.lastIndexOf('/') + 1);
        assertTrue(filename.endsWith(".jpg"));
        assertTrue(filename.matches("[a-zA-Z0-9._-]+\\.jpg"), filename);
    }

    @Test
    void blankTokenFallsBackAndPrefixesMatchAllNineBusinessTypes() {
        String d = todayShanghai();
        assertEquals("business-license/" + d + "/ops-1/file.png",
                ObjectStorageKeys.businessLicenseKey(1L, "  ", "png"));
        assertEquals("replenishment-evidence/" + d + "/task-10/user-2/file.png",
                ObjectStorageKeys.replenishmentEvidenceKey(10L, 2L, null, "png"));
        assertEquals("replenishment-request/" + d + "/request-11/user-2/file.png",
                ObjectStorageKeys.replenishmentRequestEvidenceKey(11L, 2L, null, "png"));
        assertEquals("stocktake-evidence/" + d + "/stocktake-12/user-2/file.png",
                ObjectStorageKeys.stocktakeEvidenceKey(12L, 2L, null, "png"));
        assertEquals("sku-images/" + d + "/op-3/file.png",
                ObjectStorageKeys.skuImageKey(3L, "", "png"));
        assertEquals("ops-avatars/" + d + "/op-4/file.png",
                ObjectStorageKeys.opsAvatarKey(4L, null, "png"));
        assertEquals("ops-brand/" + d + "/op-5/file.png",
                ObjectStorageKeys.opsBrandLogoKey(5L, null, "png"));
    }

    @Test
    void extensionUppercaseNormalizedToLowercaseWithSingleDot() {
        assertTrue(ObjectStorageKeys.disputeEvidenceKey(1L, "t", "HEIC").endsWith(".heic"));
        assertTrue(ObjectStorageKeys.disputeEvidenceKey(1L, "t", ".WEBP").endsWith(".webp"));
    }
}
