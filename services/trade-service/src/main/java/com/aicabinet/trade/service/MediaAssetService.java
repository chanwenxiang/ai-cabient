package com.aicabinet.trade.service;

import com.aicabinet.common.dto.MediaAssetDto;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.common.dto.UpsertMediaAssetRequest;
import com.aicabinet.trade.domain.MediaAsset;
import com.aicabinet.trade.mapper.AdCampaignItemMapper;
import com.aicabinet.trade.mapper.PromotionPlacementMapper;
import com.aicabinet.trade.mapper.MediaAssetMapper;
import com.aicabinet.trade.storage.MinioVideoService;
import com.aicabinet.trade.util.ImageDimensionReader;
import com.aicabinet.trade.util.ImageMetadataStripper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 广告/多媒体素材库：上传到 MinIO，维护标题/时长/状态元数据。
 */
@Service
public class MediaAssetService {
    private static final Logger log = LoggerFactory.getLogger(MediaAssetService.class);
    private static final String VIDEO = "VIDEO";
    private static final String IMAGE = "IMAGE";
    private static final String STATUS_ACTIVE = "ACTIVE";

    private static final long MAX_BYTES = 50L * 1024 * 1024;
    /** 仅允许图片/视频；禁止 HTML 等可执行内容经公开预览路径投毒。 */
    private static final Set<String> ALLOWED_IMAGE_TYPES = Set.of(
            "image/jpeg", "image/jpg", "image/png", "image/webp", "image/gif");
    private static final Set<String> ALLOWED_VIDEO_TYPES = Set.of(
            "video/mp4", "video/webm");
    private static final Map<String, String> EXT_BY_TYPE = Map.of(
            "image/jpeg", "jpg",
            "image/jpg", "jpg",
            "image/png", "png",
            "image/webp", "webp",
            "image/gif", "gif",
            "video/mp4", "mp4",
            "video/webm", "webm");

    private final MediaAssetMapper assetRepository;
    private final AdCampaignItemMapper campaignItemMapper;
    /** 活动展示位引用（CB-082）：素材被 banner/弹窗占用时不得删除。 */
    private final PromotionPlacementMapper placementMapper;
    private final MinioVideoService minioVideoService;
    private final DistributedLockService distributedLockService;
    /** MA-082：素材上传/改名/删除影响消费端轮播，此前零留痕。 */
    private final AdminAuditService auditService;

    public MediaAssetService(MediaAssetMapper assetRepository,
                             AdCampaignItemMapper campaignItemMapper,
                             PromotionPlacementMapper placementMapper,
                             MinioVideoService minioVideoService,
                             DistributedLockService distributedLockService,
                             AdminAuditService auditService) {
        this.assetRepository = assetRepository;
        this.campaignItemMapper = campaignItemMapper;
        this.placementMapper = placementMapper;
        this.minioVideoService = minioVideoService;
        this.distributedLockService = distributedLockService;
        this.auditService = auditService;
    }

    @Transactional(readOnly = true)
    public PageResult<MediaAssetDto> list(int page, int size) {
        return list(page, size, null, null, null);
    }

    @Transactional(readOnly = true)
    public PageResult<MediaAssetDto> list(int page, int size, String q, String status,
                                          String assetType) {
        if (status != null && !status.isBlank()
                && !"ACTIVE".equalsIgnoreCase(status.trim())
                && !"INACTIVE".equalsIgnoreCase(status.trim())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "status 仅支持 ACTIVE/INACTIVE");
        }
        if (assetType != null && !assetType.isBlank()
                && !IMAGE.equalsIgnoreCase(assetType.trim())
                && !VIDEO.equalsIgnoreCase(assetType.trim())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "assetType 仅支持 IMAGE/VIDEO");
        }
        int p = Math.max(0, page);
        int s = Math.min(Math.max(1, size), 500);
        Page<MediaAsset> result = assetRepository.searchPage(p, s, q, status, assetType);
        List<MediaAssetDto> items = result.getRecords().stream().map(this::toDto).toList();
        return new PageResult<>(items, p, s, result.getTotal());
    }

    /** 兼容旧调用：全量列表（内部/下拉用）。 */
    @Transactional(readOnly = true)
    public List<MediaAssetDto> list() {
        return list(0, 500).items();
    }

    @Transactional
    public MediaAssetDto upload(Long operatorId, MultipartFile file,
                                String title, int durationSeconds, String assetType) {
        if (file == null || file.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择文件");
        }
        if (file.getSize() > MAX_BYTES) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "文件不能超过 50MB");
        }
        String contentType = normalizeContentType(file.getContentType(), file.getOriginalFilename());
        String type = resolveAssetType(assetType, contentType);
        assertMimeAllowed(type, contentType);
        String ext = EXT_BY_TYPE.getOrDefault(contentType, "bin");
        String objectKey = "ad/" + LocalDate.now(ZoneId.of("Asia/Shanghai"))
                + "/" + UUID.randomUUID().toString().replace("-", "") + "." + ext;
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "文件读取失败: " + e.getMessage());
        }
        // 第19轮C面：此前只信客户端声明的 Content-Type/扩展名，HTML 改名 .png
        // 即可入库并经公开预览路径分发（FileAttachmentService 早已魔数嗅探+解码
        // fail-closed，本服务漏同族）。按真实文件头校验与声明一致；图片另设
        // 像素上限防解压炸弹，JPEG/PNG 去 EXIF/GPS 后再入库。
        bytes = validateMagicAndPrepare(type, contentType, bytes);
        String storageUri;
        try {
            storageUri = minioVideoService.putObject(objectKey, bytes, contentType)
                    .orElseThrow(() -> new ResponseStatusException(
                            HttpStatus.SERVICE_UNAVAILABLE, "文件上传失败"));
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "文件上传失败: " + e.getMessage());
        }
        MediaAsset asset = new MediaAsset();
        asset.setTitle(safeTitle(title, file.getOriginalFilename()));
        asset.setAssetType(type);
        asset.setStorageUri(storageUri);
        asset.setDurationSeconds(resolveDurationSeconds(durationSeconds, type));
        if (IMAGE.equals(type)) {
            ImageDimensionReader.read(bytes)
                    .ifPresent(dim -> {
                        asset.setImageWidth(dim[0]);
                        asset.setImageHeight(dim[1]);
                    });
        }
        asset.setStatus(STATUS_ACTIVE);
        asset.setUploadedBy(operatorId);
        try {
            assetRepository.insert(asset);
            auditService.appendLog(operatorId, "MEDIA_ASSET_UPLOAD", "MEDIA_ASSET",
                    String.valueOf(asset.getAssetId()), "title=" + asset.getTitle() + ",type=" + asset.getAssetType());
        } catch (RuntimeException e) {
            // 对象已入 MinIO 而元数据/审计落库失败：清理孤儿对象再抛（事务回滚管不到对象存储）
            try {
                minioVideoService.removeObject(storageUri);
            } catch (Exception cleanup) {
                log.warn("ad asset orphan cleanup failed uri={}", storageUri, cleanup);
            }
            throw e;
        }
        return toDto(asset);
    }

    @Transactional
    public MediaAssetDto update(Long operatorId, Long assetId, UpsertMediaAssetRequest request) {
        return runWithMediaAssetLock(assetId, () -> doUpdate(operatorId, assetId, request));
    }

    private MediaAssetDto doUpdate(Long operatorId, Long assetId, UpsertMediaAssetRequest request) {
        if (request == null || request.title() == null || request.title().isBlank()) {
            // 空标题此前静默回退旧标题并回成功，运营误判已改名
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "素材标题不能为空");
        }
        if (request.status() != null && request.status().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "status 仅支持 ACTIVE/INACTIVE");
        }
        MediaAsset asset = requireAssetForUpdate(assetId);
        asset.setTitle(safeTitle(request.title(), asset.getTitle()));
        asset.setDurationSeconds(requireDurationSeconds(request.durationSeconds()));
        if (request.status() != null) {
            // MA-084：status 落白名单——垃圾值静默从全部 ACTIVE 过滤面消失，超 16 字符 22001→500
            String status = request.status().trim().toUpperCase();
            if (!"ACTIVE".equals(status) && !"INACTIVE".equals(status)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "status 仅支持 ACTIVE/INACTIVE");
            }
            asset.setStatus(status);
        }
        if (assetRepository.updateById(asset) == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "素材不存在");
        }
        auditService.appendLog(operatorId, "MEDIA_ASSET_UPDATE", "MEDIA_ASSET", String.valueOf(assetId),
                "title=" + asset.getTitle() + ",status=" + asset.getStatus());
        return toDto(asset);
    }

    @Transactional
    public void delete(Long operatorId, Long assetId) {
        runWithMediaAssetLock(assetId, () -> {
            doDelete(operatorId, assetId);
            return null;
        });
    }

    private void doDelete(Long operatorId, Long assetId) {
        MediaAsset asset = requireAssetForUpdate(assetId);
        long used = campaignItemMapper.countByAssetId(assetId);
        if (used > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "素材仍被 " + used + " 个投放计划引用，请先从计划中移除");
        }
        long placed = placementMapper.countByAssetId(assetId);
        if (placed > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "素材仍被 " + placed + " 个活动展示位引用，请先调整活动展示位");
        }
        assetRepository.deleteById(assetId);
        auditService.appendLog(operatorId, "MEDIA_ASSET_DELETE", "MEDIA_ASSET", String.valueOf(assetId), null);
        // MinIO 对象必须在事务提交后清理：此前事务内先删对象，若后续回滚则元数据复活
        // 而对象已没，素材预览永久 404 且无从恢复。无事务时（单测直调）立即清理。
        String storageUri = asset.getStorageUri();
        Runnable cleanup = () -> {
            try {
                minioVideoService.removeObject(storageUri);
            } catch (Exception e) {
                log.warn("ad asset minio cleanup failed assetId={} uri={}", assetId, storageUri, e);
            }
        };
        if (org.springframework.transaction.support.TransactionSynchronizationManager
                .isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager
                    .registerSynchronization(
                            new org.springframework.transaction.support.TransactionSynchronization() {
                                @Override
                                public void afterCommit() {
                                    cleanup.run();
                                }
                            });
        } else {
            cleanup.run();
        }
    }

    private MediaAsset requireAsset(Long assetId) {
        return assetRepository.findById(assetId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "素材不存在"));
    }

    private MediaAsset requireAssetForUpdate(Long assetId) {
        return assetRepository.findByIdForUpdate(assetId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "素材不存在"));
    }

    static String mediaAssetLockKey(Long assetId) {
        return "media:asset:" + assetId;
    }

    private <T> T runWithMediaAssetLock(Long assetId, java.util.function.Supplier<T> action) {
        String key = mediaAssetLockKey(assetId);
        if (!distributedLockService.tryLock(key, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "素材处理中，请稍后重试");
        }
        try {
            return action.get();
        } finally {
            distributedLockService.unlock(key);
        }
    }

    /** 同源流式预览（浏览器不直连 MinIO public endpoint）；仅 ACTIVE 可公开访问。 */
    @Transactional(readOnly = true)
    public void streamPreview(Long assetId, HttpServletRequest request, HttpServletResponse response) {
        MediaAsset asset = requireAsset(assetId);
        if (!STATUS_ACTIVE.equalsIgnoreCase(asset.getStatus())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "素材不可用");
        }
        response.setHeader("X-Content-Type-Options", "nosniff");
        minioVideoService.streamTo(asset.getStorageUri(), request, response);
    }

    private MediaAssetDto toDto(MediaAsset asset) {
        // 同源代理，避免预签名 localhost:19000 在浏览器侧不可达（OBS-025）
        String preview = "/api/v2/media/ad-assets/" + asset.getAssetId();
        return new MediaAssetDto(
                asset.getAssetId(), asset.getTitle(), asset.getAssetType(),
                asset.getStorageUri(), preview, asset.getDurationSeconds(),
                asset.getStatus(), asset.getCreatedAt(),
                asset.getImageWidth(), asset.getImageHeight());
    }

    private static String resolveAssetType(String requested, String contentType) {
        if (requested != null && !requested.isBlank()) {
            String t = requested.trim().toUpperCase(Locale.ROOT);
            if (IMAGE.equals(t) || VIDEO.equals(t)) {
                return t;
            }
            if ("H5".equals(t)) {
                // 投放计划 linkUrl 仅小程序渠道跳转、不是 H5 素材通道，勿再指错路
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "不支持 H5 素材上传（禁止上传可执行页面文件），仅支持图片/视频");
            }
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "素材类型仅支持 IMAGE 或 VIDEO");
        }
        if (ALLOWED_IMAGE_TYPES.contains(contentType)) {
            return IMAGE;
        }
        if (ALLOWED_VIDEO_TYPES.contains(contentType)) {
            return VIDEO;
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不支持的文件类型");
    }

    private static void assertMimeAllowed(String assetType, String contentType) {
        if (IMAGE.equals(assetType) && ALLOWED_IMAGE_TYPES.contains(contentType)) {
            return;
        }
        if (VIDEO.equals(assetType) && ALLOWED_VIDEO_TYPES.contains(contentType)) {
            return;
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "文件类型与素材类型不匹配，仅支持 jpg/png/webp/gif 或 mp4/webm");
    }

    private static String normalizeContentType(String contentType, String fileName) {
        if (contentType != null && !contentType.isBlank()) {
            String type = contentType.trim().toLowerCase(Locale.ROOT);
            int semi = type.indexOf(';');
            if (semi > 0) {
                type = type.substring(0, semi).trim();
            }
            if (ALLOWED_IMAGE_TYPES.contains(type) || ALLOWED_VIDEO_TYPES.contains(type)) {
                // 声明 MIME 与已知扩展名须精确配对：PNG 字节改名 .mp4 此前按 MIME
                // 入库，素材类型/文件名/真实内容三者不一致，排查与下发都误判。
                String byExt = contentTypeByExtension(fileName);
                if (byExt != null && !sameImageType(byExt, type) && !byExt.equals(type)) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "文件扩展名与声明类型不一致，请勿改名上传");
                }
                return type;
            }
        }
        String byExt = contentTypeByExtension(fileName);
        if (byExt != null) {
            return byExt;
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "不支持的文件类型，仅允许 jpg/png/webp/gif/mp4/webm");
    }

    private static String contentTypeByExtension(String fileName) {
        String name = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
        if (name.endsWith(".jpg") || name.endsWith(".jpeg")) {
            return "image/jpeg";
        }
        if (name.endsWith(".png")) {
            return "image/png";
        }
        if (name.endsWith(".webp")) {
            return "image/webp";
        }
        if (name.endsWith(".gif")) {
            return "image/gif";
        }
        if (name.endsWith(".mp4")) {
            return "video/mp4";
        }
        if (name.endsWith(".webm")) {
            return "video/webm";
        }
        return null;
    }

    /** 标题净化：去路径段与控制字符、封顶 128 字（与编辑 DTO @Size(max=128) 对齐，此前上传 200 字标题编辑保存必被校验打回），防超长落库 500 与日志/审计注入。 */
    private static String safeTitle(String title, String fallback) {
        String raw = title == null || title.isBlank() ? fallback : title;
        if (raw == null || raw.isBlank()) {
            return "未命名素材";
        }
        String name = raw.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        StringBuilder sb = new StringBuilder(name.length());
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c >= 0x20 && c != 0x7F) {
                sb.append(c);
            }
        }
        String cleaned = sb.toString().trim();
        if (cleaned.isEmpty()) {
            return "未命名素材";
        }
        return cleaned.substring(0, Math.min(cleaned.length(), 128));
    }

    private static byte[] validateMagicAndPrepare(String type, String contentType, byte[] bytes) {
        if (IMAGE.equals(type)) {
            String sniffed = sniffImageType(bytes);
            if (sniffed == null || !sameImageType(sniffed, contentType)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "文件内容与声明的图片类型不一致，请上传真实图片文件");
            }
            int[] dim = ImageDimensionReader.read(bytes).orElseThrow(() ->
                    new ResponseStatusException(HttpStatus.BAD_REQUEST, "图片尺寸无法识别，请上传真实图片文件"));
            if (dim[0] > 8000 || dim[1] > 8000 || (long) dim[0] * dim[1] > 32_000_000L) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "图片尺寸 " + dim[0] + "x" + dim[1] + " 超出上限 8000px/32000000px");
            }
            if ("image/jpeg".equals(sniffed) || "image/jpg".equals(sniffed) || "image/png".equals(sniffed)) {
                try {
                    return ImageMetadataStripper.strip(bytes, sniffed);
                } catch (RuntimeException e) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
                }
            }
            // GIF/WebP 保留原字节（动图帧不丢）；已过魔数+尺寸闸，分发带 nosniff
            return bytes;
        }
        if (!sniffVideoType(contentType, bytes)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "文件内容与声明的视频类型不一致，请上传真实 mp4/webm 文件");
        }
        return bytes;
    }

    private static boolean sameImageType(String sniffed, String declared) {
        if (sniffed.equals(declared)) {
            return true;
        }
        return ("image/jpeg".equals(sniffed) || "image/jpg".equals(sniffed))
                && ("image/jpeg".equals(declared) || "image/jpg".equals(declared));
    }

    private static String sniffImageType(byte[] b) {
        if (b == null || b.length < 12) {
            return null;
        }
        if ((b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') {
            return "image/png";
        }
        if (b[0] == 'G' && b[1] == 'I' && b[2] == 'F' && b[3] == '8') {
            return "image/gif";
        }
        if ((b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) {
            return "image/jpeg";
        }
        if (b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F'
                && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') {
            return "image/webp";
        }
        return null;
    }

    private static boolean sniffVideoType(String contentType, byte[] b) {
        if (b == null || b.length < 12) {
            return false;
        }
        if ("video/webm".equals(contentType)) {
            // EBML 头 + DocType=webm：只看 EBML 魔数会把 Matroska(.mkv) 当 WebM 入库
            if (!((b[0] & 0xFF) == 0x1A && (b[1] & 0xFF) == 0x45
                    && (b[2] & 0xFF) == 0xDF && (b[3] & 0xFF) == 0xA3)) {
                return false;
            }
            String head = new String(b, 0, Math.min(b.length, 128),
                    java.nio.charset.StandardCharsets.US_ASCII);
            return head.contains("webm") && !head.contains("matroska");
        }
        // MP4：offset 4 起 ftyp box + 品牌白名单。此前仅排除 qt，HEIC/AVIF/M4A 等
        // 同为 ftyp 容器的文件改名 .mp4 也能入库，播放端才发现不是视频。
        if (!(b[4] == 'f' && b[5] == 't' && b[6] == 'y' && b[7] == 'p')) {
            return false;
        }
        String brand = new String(b, 8, 4, java.nio.charset.StandardCharsets.US_ASCII);
        return Set.of("isom", "iso2", "iso3", "iso4", "iso5", "iso6",
                "avc1", "mp41", "mp42", "dash", "M4V ", "mmp4").contains(brand);
    }

    /** 与前端 el-input-number max=3600 对齐：此前后端不限，误填/直调可落天文数字时长卡死轮播。 */
    private static int requireDurationSeconds(int durationSeconds) {
        if (durationSeconds < 0 || durationSeconds > 3600) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "durationSeconds 须在 0-3600 之间");
        }
        return durationSeconds;
    }

    private static int resolveDurationSeconds(int durationSeconds, String type) {
        requireDurationSeconds(durationSeconds);
        if (durationSeconds > 0) {
            return durationSeconds;
        }
        return VIDEO.equals(type) ? 0 : 10;
    }
}
