package com.aicabinet.trade.service;

import com.aicabinet.common.dto.OtaCheckResponse;
import com.aicabinet.common.dto.OtaReleaseDto;
import com.aicabinet.trade.domain.OtaRelease;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.OtaDeviceReportMapper;
import com.aicabinet.trade.mapper.OtaReleaseMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * OTA 发布校验 fail-closed：校验和必填 64 位十六进制、下载地址必填 https。
 * 前端校验只是体验，后端必须独立拒绝——推错/无校验的包是全车队事故。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class OtaPublishValidationTest {

    private static final String VALID_CHECKSUM = "a".repeat(64);
    private static final String VALID_URL = "https://cdn.example.com/app.apk";

    @Mock private OtaReleaseMapper releaseRepository;
    @Mock private DeviceInfoMapper deviceRepository;
    @Mock private OtaDeviceReportMapper reportRepository;
    @Mock private OtaCdnService otaCdnService;
    @Mock private DistributedLockService distributedLockService;
    @Mock private SystemConfigService systemConfigService;
    @Mock private AdminAuditService auditService;

    private OtaService service;

    @BeforeEach
    void setUp() {
        service = new OtaService(releaseRepository, deviceRepository, reportRepository,
                otaCdnService, new ObjectMapper(), distributedLockService, systemConfigService, auditService);
        when(releaseRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
    }

    private OtaReleaseDto body(String downloadUrl, String checksum) {
        return new OtaReleaseDto(null, "9.9.9", "stable", downloadUrl,
                null, checksum, null, false, null, null, null, 100, List.of(), 3600);
    }

    private void assertBadRequest(OtaReleaseDto body) {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.publishRelease(1L, body));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
    }

    @Test
    void publish_rejectsMissingOrMalformedChecksum() {
        assertBadRequest(body(VALID_URL, null));
        assertBadRequest(body(VALID_URL, ""));
        assertBadRequest(body(VALID_URL, "   "));
        assertBadRequest(body(VALID_URL, "a".repeat(63)));
        assertBadRequest(body(VALID_URL, "a".repeat(65)));
        assertBadRequest(body(VALID_URL, "g".repeat(64)));
        verify(releaseRepository, never()).save(any());
    }

    @Test
    void publish_rejectsNonHttpsDownloadUrl() {
        assertBadRequest(body(null, VALID_CHECKSUM));
        assertBadRequest(body("", VALID_CHECKSUM));
        assertBadRequest(body("http://cdn.example.com/app.apk", VALID_CHECKSUM));
        assertBadRequest(body("ftp://cdn.example.com/app.apk", VALID_CHECKSUM));
        assertBadRequest(body("https:///app.apk", VALID_CHECKSUM));
        assertBadRequest(body("https://user:pass@cdn.example.com/app.apk", VALID_CHECKSUM));
        assertBadRequest(body("not a url", VALID_CHECKSUM));
        verify(releaseRepository, never()).save(any());
    }

    @Test
    void publish_normalizesUppercaseChecksumAndTrimsUrl() {
        service.publishRelease(1L, body("  " + VALID_URL + "  ", "A".repeat(64)));

        ArgumentCaptor<OtaRelease> saved = ArgumentCaptor.forClass(OtaRelease.class);
        verify(releaseRepository).save(saved.capture());
        assertEquals(VALID_CHECKSUM, saved.getValue().getChecksumSha256());
        assertEquals(VALID_URL, saved.getValue().getDownloadUrl());
    }

    @Test
    void checkUpdate_blocksLegacyReleaseWithInvalidChecksum() {
        OtaRelease legacy = new OtaRelease();
        legacy.setReleaseId(7L);
        legacy.setAppVersion("9.9.9");
        legacy.setChannel("stable");
        legacy.setDownloadUrl(VALID_URL);
        legacy.setChecksumSha256(null);
        legacy.setStatus("PUBLISHED");
        when(releaseRepository.findFirstByChannelAndStatusOrderByPublishedAtDesc("stable", "PUBLISHED"))
                .thenReturn(Optional.of(legacy));
        when(otaCdnService.isInGrayRollout("CAB-001", legacy)).thenReturn(true);

        OtaCheckResponse resp = service.checkUpdate("CAB-001", "1.0.0", "stable");

        assertFalse(resp.updateAvailable(), "无合法校验和的存量版本不得下发给设备");
    }

    @Test
    void unpublish_legacyReleaseWithoutChecksumDoesNotNpe() {
        OtaRelease legacy = new OtaRelease();
        legacy.setReleaseId(8L);
        legacy.setAppVersion("9.9.9");
        legacy.setChannel("stable");
        legacy.setChecksumSha256(null);
        legacy.setStatus("PUBLISHED");
        when(distributedLockService.tryLock(any(), org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.anyLong())).thenReturn(true);
        when(releaseRepository.findByIdForUpdate(8L)).thenReturn(Optional.of(legacy));

        OtaReleaseDto result = service.unpublishRelease(1L, 8L);

        assertEquals("UNPUBLISHED", result.status());
    }

    @Test
    void checkUpdate_blocksDeviceBelowMinVersion() {
        OtaRelease release = new OtaRelease();
        release.setReleaseId(9L);
        release.setAppVersion("9.9.9");
        release.setChannel("stable");
        release.setDownloadUrl(VALID_URL);
        release.setChecksumSha256(VALID_CHECKSUM);
        release.setMinVersion("2.0.0");
        release.setStatus("PUBLISHED");
        when(releaseRepository.findFirstByChannelAndStatusOrderByPublishedAtDesc("stable", "PUBLISHED"))
                .thenReturn(Optional.of(release));

        assertFalse(service.checkUpdate("CAB-001", "1.9.9", " Stable ").updateAvailable(),
                "低于 minVersion 的柜机不得收到该版本");
    }

    @Test
    void publish_rejectsBlankAllowlistEntry() {
        OtaReleaseDto body = new OtaReleaseDto(null, "9.9.9", "stable", VALID_URL,
                null, VALID_CHECKSUM, null, false, null, null, null, 100,
                List.of("CAB-001", "  "), 3600);
        assertBadRequest(body);
        verify(releaseRepository, never()).save(any());
    }
}
