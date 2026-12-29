package com.aicabinet.trade.service;

import com.aicabinet.common.dto.OtaCheckResponse;
import com.aicabinet.common.dto.OtaReleaseDto;
import com.aicabinet.common.dto.OtaUpgradeProgressDto;
import com.aicabinet.trade.domain.OtaDeviceReport;
import com.aicabinet.trade.domain.OtaRelease;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.OtaDeviceReportMapper;
import com.aicabinet.trade.mapper.OtaReleaseMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;

@Service
public class OtaService {
    private static final Logger log = LoggerFactory.getLogger(OtaService.class);
    private static final String STATUS_PUBLISHED = "PUBLISHED";

    /** 升级状态取值（O2）。收纳在服务端是为了让「不认识的状态」显式 400，而不是静默落库。 */
    static final String PROGRESS_IDLE = "IDLE";
    static final String PROGRESS_DOWNLOADING = "DOWNLOADING";
    static final String PROGRESS_INSTALLING = "INSTALLING";
    static final String PROGRESS_SUCCESS = "SUCCESS";
    static final String PROGRESS_FAILED = "FAILED";
    private static final Set<String> ALLOWED_PROGRESS_STATUS =
            Set.of(PROGRESS_IDLE, PROGRESS_DOWNLOADING, PROGRESS_INSTALLING, PROGRESS_SUCCESS, PROGRESS_FAILED);

    private final OtaReleaseMapper releaseRepository;
    private final DeviceInfoMapper deviceRepository;
    private final OtaDeviceReportMapper reportRepository;
    private final OtaCdnService otaCdnService;
    private final ObjectMapper objectMapper;
    private final DistributedLockService distributedLockService;
    private final SystemConfigService systemConfigService;
    private final AdminAuditService auditService;

    public OtaService(OtaReleaseMapper releaseRepository,
                      DeviceInfoMapper deviceRepository,
                      OtaDeviceReportMapper reportRepository,
                      OtaCdnService otaCdnService,
                      ObjectMapper objectMapper,
                      DistributedLockService distributedLockService,
                      SystemConfigService systemConfigService,
                      AdminAuditService auditService) {
        this.releaseRepository = releaseRepository;
        this.deviceRepository = deviceRepository;
        this.reportRepository = reportRepository;
        this.otaCdnService = otaCdnService;
        this.objectMapper = objectMapper;
        this.distributedLockService = distributedLockService;
        this.systemConfigService = systemConfigService;
        this.auditService = auditService;
    }

    @Transactional(readOnly = true)
    public List<OtaReleaseDto> listReleases(Long operatorId) {
        return listReleases(operatorId, null);
    }

    @Transactional(readOnly = true)
    public List<OtaReleaseDto> listReleases(Long operatorId, String keyword) {
        // 管理列表须含已下架历史（此前只回 PUBLISHED，下架后版本从页面消失、无从核对）
        var q = com.baomidou.mybatisplus.core.toolkit.Wrappers.<OtaRelease>lambdaQuery()
                .orderByDesc(OtaRelease::getPublishedAt);
        if (keyword != null && !keyword.isBlank()) {
            // 关键词：发布ID / 版本 / 渠道 / 最低版本 / 说明；LIKE 通配符转义按字面匹配
            String kw = keyword.trim()
                    .replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
            q.and(w -> w.like(OtaRelease::getAppVersion, kw)
                    .or().like(OtaRelease::getChannel, kw)
                    .or().like(OtaRelease::getMinVersion, kw)
                    .or().like(OtaRelease::getReleaseNotes, kw)
                    .or().apply("CAST(release_id AS TEXT) LIKE {0}", "%" + kw + "%"));
        }
        return releaseRepository.selectList(q).stream()
                .map(this::toDto)
                .toList();
    }

    @Transactional
    public OtaReleaseDto publishRelease(Long operatorId, OtaReleaseDto body) {
        if (body == null || body.appVersion() == null || body.appVersion().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "版本号不能为空");
        }
        String downloadUrl = requireHttpsDownloadUrl(body.downloadUrl());
        String checksum = body.checksumSha256() == null ? ""
                : body.checksumSha256().trim().toLowerCase(java.util.Locale.ROOT);
        if (!isValidChecksumSha256(checksum)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "checksumSha256 必填且须为 64 位十六进制（edge 端强制校验）");
        }
        // MA-125：channel 落白名单——拼错（"stabel"）会让发布静默不可见
        String channel = body.channel() == null || body.channel().isBlank()
                ? "stable" : body.channel().trim().toLowerCase();
        if (!"stable".equals(channel) && !"beta".equals(channel)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "channel 仅支持 stable/beta");
        }
        OtaRelease release = new OtaRelease();
        release.setAppVersion(body.appVersion().trim());
        release.setChannel(channel);
        release.setDownloadUrl(downloadUrl);
        release.setObjectStorageUri(body.objectStorageUri());
        release.setChecksumSha256(checksum);
        release.setReleaseNotes(body.releaseNotes());
        release.setMandatory(body.mandatory());
        release.setMinVersion(trimToNull(body.minVersion()));
        // MA-125：grayPercent 钳 0-100（未传仍按 100 全量）；presignTtlSeconds 设上界（防配出一年有效预签名）
        release.setGrayPercent(body.grayPercent() > 0 ? Math.min(100, body.grayPercent()) : 100);
        release.setPresignTtlSeconds(body.presignTtlSeconds() > 0
                ? Math.min(86_400, body.presignTtlSeconds()) : 3600);
        if (releaseRepository.findByVersionAndChannel(release.getAppVersion(), channel) != null) {
            // MA-125：重复版本此前撞唯一索引 500
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该版本在 " + channel + " 渠道已存在，请换版本号或走更新");
        }
        if (body.deviceAllowlist() != null && !body.deviceAllowlist().isEmpty()) {
            // 白名单是排他范围：含空项/序列化失败时静默丢弃会把定向发布变成灰度/全量，必须 fail-closed
            List<String> allowlist = body.deviceAllowlist().stream()
                    .map(v -> v == null ? "" : v.trim()).distinct().toList();
            if (allowlist.stream().anyMatch(String::isBlank)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "定向设备白名单不得含空设备编号");
            }
            try {
                release.setDeviceAllowlist(objectMapper.writeValueAsString(allowlist));
            } catch (Exception e) {
                throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                        "定向设备白名单保存失败，发布已中止", e);
            }
        }
        release.setStatus(STATUS_PUBLISHED);
        release.setPublishedAt(Instant.now());
        OtaRelease saved = releaseRepository.save(release);
        // MA-115：发布即全车队推送，出事必须能回答「谁推的哪个包」
        auditService.appendLog(operatorId, "OTA_PUBLISH", "OTA_RELEASE", String.valueOf(saved.getReleaseId()),
                "version=" + saved.getAppVersion() + ",channel=" + saved.getChannel()
                        + ",checksum=" + checksum.substring(0, 12)
                        + ",grayPercent=" + saved.getGrayPercent()
                        + ",mandatory=" + saved.isMandatory()
                        + ",allowlist=" + (body.deviceAllowlist() == null ? 0 : body.deviceAllowlist().size()));
        return toDto(saved);
    }

    /** 下架（回滚）：停止向设备推送该版本，设备端 check 将回落到更早的已发布版本。 */
    @Transactional
    public OtaReleaseDto unpublishRelease(Long operatorId, Long releaseId) {
        return runWithReleaseLock(releaseId, () -> doUnpublishRelease(operatorId, releaseId));
    }

    private OtaReleaseDto doUnpublishRelease(Long operatorId, Long releaseId) {
        OtaRelease release = releaseRepository.findByIdForUpdate(releaseId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "发布版本不存在"));
        if ("UNPUBLISHED".equalsIgnoreCase(release.getStatus())) {
            return toDto(release); // 重复下架幂等（批量重试/超时重发不报假失败）
        }
        if (!STATUS_PUBLISHED.equalsIgnoreCase(release.getStatus())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "仅已发布版本可下架");
        }
        release.setStatus("UNPUBLISHED");
        releaseRepository.save(release);
        auditService.appendLog(operatorId, "OTA_UNPUBLISH", "OTA_RELEASE", String.valueOf(releaseId),
                "version=" + release.getAppVersion() + ",channel=" + release.getChannel()
                        + ",checksum=" + checksumPrefix(release.getChecksumSha256()));
        return toDto(release);
    }

    @Transactional(readOnly = true)
    public OtaCheckResponse checkUpdate(String deviceId, String currentVersion, String channel) {
        String ch = channel == null || channel.isBlank() ? "stable"
                : channel.trim().toLowerCase(java.util.Locale.ROOT);
        OtaRelease latest = releaseRepository
                .findFirstByChannelAndStatusOrderByPublishedAtDesc(ch, STATUS_PUBLISHED)
                .orElse(null);
        if (latest == null || latest.getAppVersion().equals(currentVersion)) {
            return new OtaCheckResponse(false, null, null, null, false, null);
        }
        if (currentVersion != null && compareVersion(latest.getAppVersion(), currentVersion) <= 0) {
            return new OtaCheckResponse(false, null, null, null, false, null);
        }
        // minVersion 此前只落库不判定：前端明示「低于该版本的柜机不推送」却照推
        String minVersion = trimToNull(latest.getMinVersion());
        if (minVersion != null && (currentVersion == null || currentVersion.isBlank()
                || compareVersion(currentVersion.trim(), minVersion) < 0)) {
            return new OtaCheckResponse(false, null, null, null, false, null);
        }
        if (!otaCdnService.isInGrayRollout(deviceId, latest)) {
            return new OtaCheckResponse(false, null, null, null, false, null);
        }
        // fail-closed：存量脏数据（发布校验上线前的空/非法校验和）不得下发给设备，
        // 否则 edge 端无从校验包完整性。运营侧需下架该版本后以合法校验和重新发布。
        String checksum = latest.getChecksumSha256() == null ? ""
                : latest.getChecksumSha256().trim().toLowerCase(java.util.Locale.ROOT);
        if (!isValidChecksumSha256(checksum)) {
            log.warn("ota check blocked: release {} version {} has invalid checksumSha256",
                    latest.getReleaseId(), latest.getAppVersion());
            return new OtaCheckResponse(false, null, null, null, false, null);
        }
        String signedUrl = otaCdnService.resolveDownloadUrl(latest);
        return new OtaCheckResponse(
                true,
                latest.getAppVersion(),
                signedUrl,
                checksum,
                latest.isMandatory(),
                latest.getReleaseNotes()
        );
    }

    @Transactional
    public void reportVersion(String deviceId, String appVersion) {
        runWithDeviceVersionLock(deviceId, () -> {
            deviceRepository.findByIdForUpdate(deviceId).ifPresent(d -> {
                d.setAppVersion(appVersion);
                deviceRepository.save(d);
            });
            return null;
        });
    }

    /**
     * 设备侧上报 OTA 升级进度（O2）。
     *
     * <p>开关 {@code ota.progress.enabled} 关闭时**不写库**并返回 {@link Optional#empty()}
     * —— 即行为与接入前完全一致（该表保持零写入）。这是刻意的 fail-closed：
     * 新表在开关打开前不该被任何流量写入。
     *
     * <p>语义：
     * <ul>
     *   <li>首次上报 INSERT，其后 UPDATE（主键 device_id，天然幂等，重复上报只是刷新）；</li>
     *   <li>{@code progressPercent} 收敛到 0-100（越界不报错，按边界存，避免脏数据入库）；</li>
     *   <li>非 FAILED 一律清空 {@code errorMessage} —— 上一次的失败原因残留会变成假线索；</li>
     *   <li>SUCCESS 时同步改写 {@code device_info.app_version}，与既有
     *       {@link #reportVersion} 落**同一个字段**，不制造第二套「当前版本」。</li>
     * </ul>
     */
    @Transactional
    public Optional<OtaUpgradeProgressDto> reportProgress(String deviceId,
                                                          String targetVersion,
                                                          String status,
                                                          Integer progressPercent,
                                                          String errorMessage) {
        if (!progressEnabled()) {
            return Optional.empty();
        }
        String dev = requireDeviceId(deviceId);
        String st = normalizeProgressStatus(status);
        String target = trimToNull(targetVersion);
        String error = PROGRESS_FAILED.equals(st) ? trimToNull(errorMessage) : null;
        int pct = clampProgressPercent(progressPercent);
        return Optional.of(
                runWithDeviceVersionLock(dev, () -> doReportProgress(dev, target, st, pct, error)));
    }

    private OtaUpgradeProgressDto doReportProgress(String deviceId, String targetVersion,
                                                   String status, int progressPercent, String errorMessage) {
        Instant now = Instant.now();
        OtaDeviceReport existing = reportRepository.selectById(deviceId);
        if (existing != null && shouldIgnoreStaleAfterSuccess(existing, status, targetVersion)) {
            log.info("ota progress ignored after terminal SUCCESS device={} incomingStatus={} incomingTarget={} keptTarget={}",
                    deviceId, status, targetVersion, existing.getTargetVersion());
            return toProgressDto(existing);
        }
        // 当前版本此前从不写入（运营台恒显「—」）：SUCCESS=目标版本，其余取设备档案现值
        var deviceRow = deviceRepository.selectById(deviceId);
        String currentVersion = PROGRESS_SUCCESS.equals(status) && targetVersion != null
                ? targetVersion
                : deviceRow == null ? null : deviceRow.getAppVersion();
        if (currentVersion == null && existing != null) {
            currentVersion = existing.getAppVersion();
        }
        if (existing == null) {
            OtaDeviceReport row = new OtaDeviceReport();
            row.setDeviceId(deviceId);
            row.setAppVersion(currentVersion);
            row.setReportedAt(now);
            row.setUpdatedAt(now);
            row.setUpgradeStatus(status);
            row.setProgressPercent(progressPercent);
            row.setTargetVersion(targetVersion);
            row.setErrorMessage(errorMessage);
            reportRepository.insert(row);
            existing = row;
        } else {
            // 进度列里有「必须能写 null」的字段 ⇒ 走显式 set（updateById 会跳过 null，清不掉列）
            reportRepository.updateProgress(deviceId, currentVersion, targetVersion, status, progressPercent, errorMessage, now);
            existing.setAppVersion(currentVersion); // reportedAt 保留首次上报语义，不改写
            existing.setTargetVersion(targetVersion);
            existing.setUpgradeStatus(status);
            existing.setProgressPercent(progressPercent);
            existing.setErrorMessage(errorMessage);
            existing.setUpdatedAt(now);
        }
        if (PROGRESS_SUCCESS.equals(status) && targetVersion != null) {
            deviceRepository.findByIdForUpdate(deviceId).ifPresent(d -> {
                d.setAppVersion(targetVersion);
                deviceRepository.save(d);
            });
        }
        log.info("ota progress reported device={} status={} target={} pct={}",
                deviceId, status, targetVersion, progressPercent);
        return toProgressDto(existing);
    }

    /**
     * O5：SUCCESS 是「本次升级目标」的终态。成功后迟到/重传的同目标（或无目标）非 SUCCESS 进度直接忽略，
     * 避免运营台状态回退误判失败；仅当设备携带严格更新的 targetVersion 时才视作下一轮升级允许推进。
     * SUCCESS 报文若目标版本低于当前已成功目标，也忽略——防止延迟重传把 app_version 回退。
     */
    private boolean shouldIgnoreStaleAfterSuccess(OtaDeviceReport existing, String status, String targetVersion) {
        if (!PROGRESS_SUCCESS.equals(existing.getUpgradeStatus())) {
            return false;
        }
        String prevTarget = trimToNull(existing.getTargetVersion());
        if (PROGRESS_SUCCESS.equals(status)) {
            return prevTarget != null && targetVersion != null
                    && compareVersion(targetVersion, prevTarget) < 0;
        }
        return !(prevTarget != null && targetVersion != null
                && compareVersion(targetVersion, prevTarget) > 0);
    }

    /**
     * 运营台查看设备升级进度（O2）。
     *
     * <p>读侧**不**受开关控制：关掉开关是「不再写入新进度」，不该把历史进度也藏起来
     * （排障时恰恰要看开关关掉之前发生了什么）。
     */
    @Transactional(readOnly = true)
    public List<OtaUpgradeProgressDto> listProgress(String status, int limit) {
        return listProgress(status, null, limit);
    }

    public List<OtaUpgradeProgressDto> listProgress(String status, String keyword, int limit) {
        String normalized = (status == null || status.isBlank())
                ? null : normalizeProgressStatus(status);
        List<OtaDeviceReport> rows = reportRepository.search(normalized, keyword, limit);
        return rows.stream().map(OtaService::toProgressDto).toList();
    }

    /** SHA-256 校验和：恰好 64 位十六进制（调用方先 trim 并转小写）。 */
    static boolean isValidChecksumSha256(String checksum) {
        return checksum != null && checksum.matches("[0-9a-f]{64}");
    }

    /**
     * 下载地址 fail-closed：必填、须为带 host 的 https URL，且不得内嵌 userinfo
     * （账号口令会随地址下发到设备并进入日志）。http 明文包即使有校验和也不放行——
     * 校验和与包同源下发时，明文通道可同时篡改两者。返回 trim 后的地址。
     */
    static String requireHttpsDownloadUrl(String raw) {
        String url = raw == null ? "" : raw.trim();
        java.net.URI uri;
        try {
            uri = java.net.URI.create(url);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "下载地址不是合法 URL");
        }
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                || uri.getUserInfo() != null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "下载地址必填且须为 https:// 开头的公网地址（不得内嵌账号口令）");
        }
        return url;
    }

    /** 审计 detail 只留校验和前 12 位；存量空/短校验和不得让下架动作 NPE。 */
    private static String checksumPrefix(String checksum) {
        if (checksum == null || checksum.isBlank()) {
            return "(empty)";
        }
        String trimmed = checksum.trim();
        return trimmed.substring(0, Math.min(12, trimmed.length()));
    }

    private boolean progressEnabled() {
        return systemConfigService.getBoolean(SystemConfigService.OTA_PROGRESS_ENABLED, false);
    }

    private static String requireDeviceId(String deviceId) {
        if (deviceId == null || deviceId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "设备 ID 不能为空");
        }
        return deviceId.trim();
    }

    /** 空值视为 IDLE（设备只表示「没在升级」）；不认识的状态显式 400，不静默落库。 */
    static String normalizeProgressStatus(String status) {
        String s = trimToNull(status);
        if (s == null) {
            return PROGRESS_IDLE;
        }
        String upper = s.toUpperCase(java.util.Locale.ROOT);
        if (!ALLOWED_PROGRESS_STATUS.contains(upper)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不支持的升级状态：" + status);
        }
        return upper;
    }

    /** 收敛到 0-100；null 视作 0。 */
    static int clampProgressPercent(Integer progressPercent) {
        if (progressPercent == null) {
            return 0;
        }
        return Math.max(0, Math.min(100, progressPercent));
    }

    private static String trimToNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }

    private static OtaUpgradeProgressDto toProgressDto(OtaDeviceReport r) {
        return new OtaUpgradeProgressDto(
                r.getDeviceId(),
                r.getAppVersion(),
                r.getTargetVersion(),
                r.getUpgradeStatus(),
                r.getProgressPercent(),
                r.getErrorMessage(),
                r.getReportedAt(),
                r.getUpdatedAt());
    }

    static String otaReleaseLockKey(Long releaseId) {
        return "ota:release:" + releaseId;
    }

    static String otaDeviceVersionLockKey(String deviceId) {
        return "ota:device-version:" + deviceId.trim();
    }

    private <T> T runWithReleaseLock(Long releaseId, java.util.function.Supplier<T> action) {
        String key = otaReleaseLockKey(releaseId);
        if (!distributedLockService.tryLock(key, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "OTA 版本处理中，请稍后重试");
        }
        try {
            return action.get();
        } finally {
            distributedLockService.unlock(key);
        }
    }

    private <T> T runWithDeviceVersionLock(String deviceId, java.util.function.Supplier<T> action) {
        String key = otaDeviceVersionLockKey(deviceId);
        if (!distributedLockService.tryLock(key, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "设备版本上报处理中，请稍后重试");
        }
        try {
            return action.get();
        } finally {
            distributedLockService.unlock(key);
        }
    }

    private int compareVersion(String a, String b) {
        String[] pa = a.split("\\.");
        String[] pb = b.split("\\.");
        int len = Math.max(pa.length, pb.length);
        for (int i = 0; i < len; i++) {
            int va = i < pa.length ? parseIntSafe(pa[i]) : 0;
            int vb = i < pb.length ? parseIntSafe(pb[i]) : 0;
            if (va != vb) {
                return Integer.compare(va, vb);
            }
        }
        return 0;
    }

    private int parseIntSafe(String s) {
        try {
            return Integer.parseInt(s.replaceAll("\\D.*", ""));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private OtaReleaseDto toDto(OtaRelease r) {
        List<String> allowlist = List.of();
        if (r.getDeviceAllowlist() != null && !r.getDeviceAllowlist().isBlank()) {
            try {
                allowlist = objectMapper.readValue(r.getDeviceAllowlist(),
                        objectMapper.getTypeFactory().constructCollectionType(List.class, String.class));
            } catch (Exception ignored) {
                // Corrupt allowlist JSON in DB: fall back to empty allowlist.
            }
        }
        return new OtaReleaseDto(
                r.getReleaseId(), r.getAppVersion(), r.getChannel(), r.getDownloadUrl(),
                r.getObjectStorageUri(), r.getChecksumSha256(), r.getReleaseNotes(), r.isMandatory(),
                r.getMinVersion(), r.getStatus(), r.getPublishedAt(),
                r.getGrayPercent(), allowlist, r.getPresignTtlSeconds()
        );
    }
}
