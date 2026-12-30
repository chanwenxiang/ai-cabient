package com.aicabinet.trade.service;

import com.aicabinet.common.dto.FileAttachmentDto;
import com.aicabinet.common.storage.ObjectStorageKeys;
import com.aicabinet.trade.config.MinioProperties;
import com.aicabinet.trade.domain.DeviceOpsEvent;
import com.aicabinet.trade.domain.FileAttachment;
import com.aicabinet.trade.mapper.DeviceOpsEventMapper;
import com.aicabinet.trade.mapper.FileAttachmentMapper;
import com.aicabinet.trade.storage.MinioVideoService;
import com.aicabinet.trade.util.ImageMetadataStripper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class FileAttachmentService {
    private static final String IMAGE_WEBP = "image/webp";
    private static final String IMAGE_JPEG = "image/jpeg";
    private static final String IMAGE_PNG = "image/png";
    private static final String IMAGE_GIF = "image/gif";
    private static final String MINIO = "minio://";
    private static final String FILE = "file://";
    private static final String LOCAL = "local";


    public static final String REF_PENDING = "PENDING_DISPUTE";
    public static final String REF_DISPUTE = "DISPUTE";
    public static final String REF_REPLENISHMENT = "REPLENISHMENT_TASK";
    public static final String REF_STOCKTAKE = "STOCKTAKE";
    /** CB-050 扩展：柜机扫码盘点凭证（refId=deviceId，url 回填 photoEvidenceUrl） */
    public static final String REF_DEVICE_STOCKTAKE = "DEVICE_STOCKTAKE";
    public static final String REF_SKU_IMAGE = "SKU_IMAGE";
    public static final String REF_OPS_AVATAR = "OPS_AVATAR";
    public static final String REF_OPS_BRAND_LOGO = "OPS_BRAND_LOGO";
    /** MA-404：商户营业执照图（提现资质，运营台「编辑商户组织」上传）。 */
    public static final String REF_BUSINESS_LICENSE = "BUSINESS_LICENSE";
    private static final long MAX_BYTES = 5 * 1024 * 1024L;
    private static final int MAX_EVIDENCE = 5;
    /** R15-L3：单用户未绑定（PENDING）凭证配额——堵「只传不绑」的无界堆积面。 */
    private static final int MAX_PENDING_EVIDENCE = 20;
    /** 商户自助上传营业执照配额（按商户累计行数）：防只传不提交无界堆积；同图去重不占新额。 */
    static final int MAX_LICENSE_UPLOADS_PER_MERCHANT = 30;
    /** MA-516：柜机盘点凭证 URL 片段（回看路径）与 fileId 提取式。 */
    private static final String DEVICE_STOCKTAKE_EVIDENCE_URL_FRAGMENT = "/stocktake-evidence/";
    private static final Pattern DEVICE_STOCKTAKE_EVIDENCE_FILE_ID_PATTERN =
            Pattern.compile("/stocktake-evidence/(\\d+)");
    private static final Set<String> ALLOWED_TYPES = Set.of(
            IMAGE_JPEG, "image/jpg", IMAGE_PNG, IMAGE_WEBP, IMAGE_GIF
    );

    private final FileAttachmentMapper fileAttachmentMapper;
    private final DeviceOpsEventMapper deviceOpsEventMapper;
    private final MinioVideoService minioVideoService;
    private final MinioProperties minioProperties;
    private final Path localRoot;
    private final DistributedLockService distributedLockService;

    /** 集群模式应关闭本地回退：MinIO 不可用时直接报错，避免文件只存在单节点。 */
    @Value("${app.storage.local-fallback-enabled:true}")
    private boolean localFallbackEnabled;

    public FileAttachmentService(FileAttachmentMapper fileAttachmentMapper,
                                 DeviceOpsEventMapper deviceOpsEventMapper,
                                 MinioVideoService minioVideoService,
                                 MinioProperties minioProperties,
                                 DistributedLockService distributedLockService,
                                 @Value("${app.storage.local-dir:./data/attachments}") String localDir) {
        this.fileAttachmentMapper = fileAttachmentMapper;
        this.deviceOpsEventMapper = deviceOpsEventMapper;
        this.minioVideoService = minioVideoService;
        this.minioProperties = minioProperties;
        this.distributedLockService = distributedLockService;
        this.localRoot = Paths.get(localDir).toAbsolutePath().normalize();
    }

    @Transactional
    public FileAttachmentDto uploadDisputeEvidence(Long userId, MultipartFile file) {
        if (userId == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "未登录");
        }
        if (file == null || file.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择图片");
        }
        if (file.getSize() > MAX_BYTES) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "单张图片不能超过 5MB");
        }
        PreparedImage prepared = prepareImage(file);
        String contentType = prepared.contentType();
        // R15-L3：未绑定凭证配额——绑定侧已有单争议 ≤MAX_EVIDENCE 张，但「上传后不绑定」
        // 此前零配额：反复上传即可向对象存储无界堆积（叠加「图片永久保存」ILM 放大）。
        // 配额按用户 PENDING 行数收口；孤儿巡检与超龄清理策略另行立项（涉及保留期产品决策）。
        Long pending = fileAttachmentMapper.selectCount(
                com.baomidou.mybatisplus.core.toolkit.Wrappers.<FileAttachment>lambdaQuery()
                        .eq(FileAttachment::getRefType, REF_PENDING)
                        .eq(FileAttachment::getUploadedBy, userId));
        if (pending != null && pending >= MAX_PENDING_EVIDENCE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "未提交的凭证照片过多（" + MAX_PENDING_EVIDENCE + " 张上限），请先在争议中提交后再上传");
        }
        byte[] bytes = prepared.bytes();
        String sha = sha256Hex(bytes);
        String ext = extensionFor(contentType, file.getOriginalFilename());
        String token = UUID.randomUUID().toString().replace("-", "");
        String objectKey = ObjectStorageKeys.disputeEvidenceKey(userId, token, ext);
        String storagePath = storeOrReuse(sha, objectKey, bytes, contentType);
        FileAttachment row = new FileAttachment();
        row.setRefType(REF_PENDING);
        row.setRefId(String.valueOf(userId));
        row.setFileName(safeName(file.getOriginalFilename(), token + ext));
        row.setFileSize((long) bytes.length);
        row.setContentType(contentType);
        row.setStoragePath(storagePath);
        row.setStorageBucket(storagePath.startsWith(MINIO) ? minioProperties.bucket() : LOCAL);
        row.setContentSha256(sha);
        row.setUploadedBy(userId);
        row.setCreatedAt(Instant.now());
        fileAttachmentMapper.insert(row);
        return toDto(row);
    }

    @Transactional
    public List<FileAttachmentDto> bindEvidenceToDispute(Long userId, String ticketId, List<Long> fileIds) {
        if (fileIds == null || fileIds.isEmpty()) {
            return List.of();
        }
        return runWithDisputeLock(ticketId, () -> doBindEvidenceToDispute(userId, ticketId, fileIds));
    }

    private List<FileAttachmentDto> doBindEvidenceToDispute(Long userId, String ticketId, List<Long> fileIds) {
        if (fileIds.size() > MAX_EVIDENCE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "最多上传 " + MAX_EVIDENCE + " 张图片");
        }
        List<FileAttachment> rows = fileAttachmentMapper.findByIds(fileIds);
        if (rows.size() != fileIds.stream().distinct().count()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "部分附图不存在或已失效");
        }
        List<FileAttachmentDto> out = new ArrayList<>();
        for (FileAttachment row : rows) {
            if (!userId.equals(row.getUploadedBy())) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权使用该附图");
            }
            boolean pendingMine = REF_PENDING.equals(row.getRefType())
                    && String.valueOf(userId).equals(row.getRefId());
            boolean alreadyBound = REF_DISPUTE.equals(row.getRefType())
                    && ticketId.equals(row.getRefId());
            if (!pendingMine && !alreadyBound) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "附图已被其它工单使用");
            }
            if (pendingMine) {
                row.setRefType(REF_DISPUTE);
                row.setRefId(ticketId);
                fileAttachmentMapper.updateById(row);
            }
            out.add(toDto(row));
        }
        return out;
    }

    @Transactional(readOnly = true)
    public List<FileAttachmentDto> listDisputeEvidence(String ticketId) {
        return fileAttachmentMapper.findByRef(REF_DISPUTE, ticketId).stream()
                .map(this::toDto)
                .toList();
    }

    /**
     * H58：返回争议凭证原始行（含 storagePath），供商户端生成预签名临时 URL。
     * 与 {@link #listDisputeEvidence} 同源只读，不改变既有方法行为。
     */
    @Transactional(readOnly = true)
    public List<FileAttachment> listDisputeEvidenceRows(String ticketId) {
        return fileAttachmentMapper.findByRef(REF_DISPUTE, ticketId);
    }

    /** 按行生成商户可见 URL：预签名临时地址，本地 file:// 等无法预签名时回退既有接口地址。 */
    public FileAttachmentDto toMerchantEvidenceDto(FileAttachment row) {
        String presigned = minioVideoService.presignPlaybackUrl(row.getStoragePath())
                .filter(url -> !url.startsWith("file:"))
                .orElse(null);
        FileAttachmentDto legacy = toDto(row);
        if (presigned == null) {
            return legacy;
        }
        return FileAttachmentDto.of(row.getFileId(), row.getFileName(), row.getContentType(),
                row.getFileSize(), presigned);
    }

    @Transactional
    public FileAttachmentDto uploadReplenishmentEvidence(Long userId, Long taskId, MultipartFile file) {
        if (userId == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "未登录");
        }
        if (taskId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "任务不存在");
        }
        return runWithReplenishmentLock(taskId, () -> doUploadReplenishmentEvidence(userId, taskId, file));
    }

    private FileAttachmentDto doUploadReplenishmentEvidence(Long userId, Long taskId, MultipartFile file) {
        long existing = fileAttachmentMapper.findByRef(REF_REPLENISHMENT, String.valueOf(taskId)).size();
        if (existing >= MAX_EVIDENCE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "最多上传 " + MAX_EVIDENCE + " 张现场照片");
        }
        if (file == null || file.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择图片");
        }
        if (file.getSize() > MAX_BYTES) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "单张图片不能超过 5MB");
        }
        PreparedImage prepared = prepareImage(file);
        String contentType = prepared.contentType();
        byte[] bytes = prepared.bytes();
        String sha = sha256Hex(bytes);
        String ext = extensionFor(contentType, file.getOriginalFilename());
        String token = UUID.randomUUID().toString().replace("-", "");
        String objectKey = ObjectStorageKeys.replenishmentEvidenceKey(taskId, userId, token, ext);
        String storagePath = storeOrReuse(sha, objectKey, bytes, contentType);
        FileAttachment row = new FileAttachment();
        row.setRefType(REF_REPLENISHMENT);
        row.setRefId(String.valueOf(taskId));
        row.setFileName(safeName(file.getOriginalFilename(), token + ext));
        row.setFileSize((long) bytes.length);
        row.setContentType(contentType);
        row.setStoragePath(storagePath);
        row.setStorageBucket(storagePath.startsWith(MINIO) ? minioProperties.bucket() : LOCAL);
        row.setContentSha256(sha);
        row.setUploadedBy(userId);
        row.setCreatedAt(Instant.now());
        fileAttachmentMapper.insert(row);
        return toDto(row);
    }

    @Transactional(readOnly = true)
    public int countReplenishmentEvidence(Long taskId) {
        if (taskId == null) {
            return 0;
        }
        return fileAttachmentMapper.findByRef(REF_REPLENISHMENT, String.valueOf(taskId)).size();
    }

    /** 批量统计补货任务凭证数（refId = taskId 字符串）。 */
    @Transactional(readOnly = true)
    public Map<Long, Integer> countReplenishmentEvidenceByTaskIds(Collection<Long> taskIds) {
        Map<Long, Integer> out = new HashMap<>();
        if (taskIds == null || taskIds.isEmpty()) {
            return out;
        }
        List<String> refIds = taskIds.stream()
                .filter(Objects::nonNull)
                .map(String::valueOf)
                .distinct()
                .toList();
        if (refIds.isEmpty()) {
            return out;
        }
        for (FileAttachment row : fileAttachmentMapper.findByRefTypeAndRefIds(REF_REPLENISHMENT, refIds)) {
            if (row.getRefId() == null || row.getRefId().isBlank()) {
                continue;
            }
            try {
                long taskId = Long.parseLong(row.getRefId().trim());
                out.merge(taskId, 1, Integer::sum);
            } catch (NumberFormatException ignored) {
                // skip non-numeric refs
            }
        }
        return out;
    }

    @Transactional(readOnly = true)
    public List<FileAttachmentDto> listReplenishmentEvidence(Long taskId) {
        return fileAttachmentMapper.findByRef(REF_REPLENISHMENT, String.valueOf(taskId)).stream()
                .map(this::toDto)
                .toList();
    }

    /**
     * 仓库盘点现场取证图（V349 商户小程序）：与补货凭证同一套大小/类型/去重约束，
     * refType=STOCKTAKE、refId=盘点单 ID。权限与归属由调用方（MerchantWarehouseStocktakeController）
     * 校验——这里只管存储约束，与 uploadReplenishmentEvidence 分工一致。
     */
    @Transactional
    public FileAttachmentDto uploadStocktakeEvidence(Long userId, Long stocktakeId, MultipartFile file) {
        if (userId == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "未登录");
        }
        if (stocktakeId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "盘点单不存在");
        }
        if (!distributedLockService.tryLock("warehouse:stocktake:" + stocktakeId, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "盘点单处理中，请稍后重试");
        }
        try {
            return doUploadStocktakeEvidence(userId, stocktakeId, file);
        } finally {
            distributedLockService.unlock("warehouse:stocktake:" + stocktakeId);
        }
    }

    private FileAttachmentDto doUploadStocktakeEvidence(Long userId, Long stocktakeId, MultipartFile file) {
        // CONCURRENCY: 仅由 uploadStocktakeEvidence 在 warehouse:stocktake:{stocktakeId} 分布式锁内调用，配额检查与 insert 串行
        long existing = fileAttachmentMapper.findByRef(REF_STOCKTAKE, String.valueOf(stocktakeId)).size();
        if (existing >= MAX_EVIDENCE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "最多上传 " + MAX_EVIDENCE + " 张盘点照片");
        }
        if (file == null || file.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择图片");
        }
        if (file.getSize() > MAX_BYTES) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "单张图片不能超过 5MB");
        }
        PreparedImage prepared = prepareImage(file);
        String contentType = prepared.contentType();
        byte[] bytes = prepared.bytes();
        String sha = sha256Hex(bytes);
        String ext = extensionFor(contentType, file.getOriginalFilename());
        String token = UUID.randomUUID().toString().replace("-", "");
        String objectKey = ObjectStorageKeys.stocktakeEvidenceKey(stocktakeId, userId, token, ext);
        String storagePath = storeOrReuse(sha, objectKey, bytes, contentType);
        FileAttachment row = new FileAttachment();
        row.setRefType(REF_STOCKTAKE);
        row.setRefId(String.valueOf(stocktakeId));
        row.setFileName(safeName(file.getOriginalFilename(), token + ext));
        row.setFileSize((long) bytes.length);
        row.setContentType(contentType);
        row.setStoragePath(storagePath);
        row.setStorageBucket(storagePath.startsWith(MINIO) ? minioProperties.bucket() : LOCAL);
        row.setContentSha256(sha);
        row.setUploadedBy(userId);
        row.setCreatedAt(Instant.now());
        fileAttachmentMapper.insert(row);
        return toDto(row);
    }

    @Transactional(readOnly = true)
    public List<FileAttachmentDto> listStocktakeEvidence(Long stocktakeId) {
        return fileAttachmentMapper.findByRef(REF_STOCKTAKE, String.valueOf(stocktakeId)).stream()
                .map(this::toDto)
                .toList();
    }

    /** 校验附件确属该盘点单（refType+refId 双匹配），返回原始行供流式输出。 */
    @Transactional(readOnly = true)
    public FileAttachment requireStocktakeEvidence(Long stocktakeId, Long fileId) {
        FileAttachment row = fileAttachmentMapper.selectById(fileId);
        if (row == null
                || !REF_STOCKTAKE.equals(row.getRefType())
                || !String.valueOf(stocktakeId).equals(row.getRefId())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "附件不存在");
        }
        return row;
    }

    /** CB-050 扩展：校验附件确属该柜机的盘点凭证（refType+refId 双匹配）。 */
    @Transactional(readOnly = true)
    public FileAttachment requireDeviceStocktakeEvidence(String deviceId, Long fileId) {
        FileAttachment row = fileAttachmentMapper.selectById(fileId);
        if (row == null
                || !REF_DEVICE_STOCKTAKE.equals(row.getRefType())
                || !deviceId.equals(row.getRefId())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "附件不存在");
        }
        return row;
    }

    /**
     * MA-516：柜机盘点凭证「尚未被任何盘点记录引用」的张数（配额只计这一部分）。
     * <p>历史实现按 deviceId <b>累计</b>限 5 张且全仓无清理路径 ⇒ 该柜第 6 张起永久 400，
     * ops-config 打开「盘点必须拍照」时该柜盘点直接被永久阻断。改为「已引用的不再占配额」后，
     * 历史凭证全部保留可回看，正常流程永不触顶；只传不提交的孤儿仍受
     * {@link #MAX_PENDING_EVIDENCE} 约束（与争议侧 PENDING 配额同口径）。
     */
    long countUnreferencedDeviceStocktakeEvidence(String deviceId) {
        List<FileAttachment> rows = fileAttachmentMapper.findByRef(REF_DEVICE_STOCKTAKE, deviceId);
        if (rows.isEmpty()) {
            return 0L;
        }
        Set<Long> referenced = referencedDeviceStocktakeEvidenceFileIds(deviceId);
        return rows.stream()
                .filter(r -> r.getFileId() == null || !referenced.contains(r.getFileId()))
                .count();
    }

    /**
     * MA-516：已被某次柜机盘点记录引用的凭证 fileId 集合。
     * <p>引用记录 = 该柜机 {@code device_ops_event.detail} 里的凭证 URL（提交盘点时写入，
     * 见 {@code MerchantDevicePortalService#newStocktakeEvent}）；DB 侧先按 URL 片段过滤，
     * 不做全表扫，也不需要耦合事件类型字面量。
     */
    Set<Long> referencedDeviceStocktakeEvidenceFileIds(String deviceId) {
        List<DeviceOpsEvent> events = deviceOpsEventMapper.selectList(
                Wrappers.<DeviceOpsEvent>lambdaQuery()
                        .eq(DeviceOpsEvent::getDeviceId, deviceId)
                        .like(DeviceOpsEvent::getDetail, DEVICE_STOCKTAKE_EVIDENCE_URL_FRAGMENT));
        Set<Long> ids = new HashSet<>();
        for (DeviceOpsEvent event : events) {
            String detail = event.getDetail();
            if (detail == null || detail.isBlank()) {
                continue;
            }
            Matcher matcher = DEVICE_STOCKTAKE_EVIDENCE_FILE_ID_PATTERN.matcher(detail);
            while (matcher.find()) {
                try {
                    ids.add(Long.parseLong(matcher.group(1)));
                } catch (NumberFormatException ignored) {
                    // 数字溢出等极端情况：当作未引用，宁可多占配额也不误放行
                }
            }
        }
        return ids;
    }

    /**
     * CB-050 扩展：柜机扫码盘点凭证（refType=DEVICE_STOCKTAKE，refId=deviceId）。
     * 返回带 url 的附件（运营台可回看）；url 由商户端填入盘点请求 photoEvidenceUrl。
     */
    @Transactional
    public FileAttachmentDto uploadDeviceStocktakeEvidence(Long userId, String deviceId, MultipartFile file) {
        if (userId == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "未登录");
        }
        if (deviceId == null || deviceId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "柜机不存在");
        }
        // MA-516：配额是「读计数 → 写 insert」的读改写，并发两个上传会同时通过计数闸 ⇒ 必须串行。
        // 与 uploadStocktakeEvidence / 争议 / 补货凭证同族：按业务对象加分布式锁。
        String lockKey = "device:stocktake-evidence:" + deviceId;
        if (!distributedLockService.tryLock(lockKey, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "凭证上传处理中，请稍后重试");
        }
        try {
            return doUploadDeviceStocktakeEvidence(userId, deviceId, file);
        } finally {
            distributedLockService.unlock(lockKey);
        }
    }

    private FileAttachmentDto doUploadDeviceStocktakeEvidence(Long userId, String deviceId, MultipartFile file) {
        // CONCURRENCY: 分布式锁 —— 入口 uploadDeviceStocktakeEvidence 已按
        // lockKey = "device:stocktake-evidence:" + deviceId 串行化（tryLock 60s / finally unlock），
        // 本方法内的「读配额计数 → 写 insert」读改写不需再加锁（MA-516，与 uploadStocktakeEvidence /
        // uploadReplenishmentEvidence / uploadDisputeEvidence 同族：外层加锁、内层 doUpload* 只做写）。
        long unreferenced = countUnreferencedDeviceStocktakeEvidence(deviceId);
        if (unreferenced >= MAX_PENDING_EVIDENCE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "未提交过的盘点照片已达上限 " + MAX_PENDING_EVIDENCE
                            + " 张，请先提交盘点或联系运营清理");
        }
        if (file == null || file.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择图片");
        }
        if (file.getSize() > MAX_BYTES) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "单张图片不能超过 5MB");
        }
        PreparedImage prepared = prepareImage(file);
        String contentType = prepared.contentType();
        byte[] bytes = prepared.bytes();
        String sha = sha256Hex(bytes);
        String ext = extensionFor(contentType, file.getOriginalFilename());
        String token = UUID.randomUUID().toString().replace("-", "");
        String objectKey = com.aicabinet.common.storage.ObjectStorageKeys.deviceStocktakeEvidenceKey(
                deviceId, userId, token, ext);
        String storagePath = storeOrReuse(sha, objectKey, bytes, contentType);
        FileAttachment row = new FileAttachment();
        row.setRefType(REF_DEVICE_STOCKTAKE);
        row.setRefId(deviceId);
        row.setFileName(safeName(file.getOriginalFilename(), token + ext));
        row.setFileSize((long) bytes.length);
        row.setContentType(contentType);
        row.setStoragePath(storagePath);
        row.setStorageBucket(storagePath.startsWith(MINIO) ? minioProperties.bucket() : LOCAL);
        row.setContentSha256(sha);
        row.setUploadedBy(userId);
        row.setCreatedAt(Instant.now());
        fileAttachmentMapper.insert(row);
        return toDto(row);
    }

    @Transactional
    public FileAttachmentDto uploadSkuImage(Long operatorId, MultipartFile file) {
        if (operatorId == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "未登录");
        }
        if (file == null || file.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择图片");
        }
        if (file.getSize() > MAX_BYTES) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "单张图片不能超过 5MB");
        }
        PreparedImage prepared = prepareImage(file);
        String contentType = prepared.contentType();
        byte[] bytes = prepared.bytes();
        String sha = sha256Hex(bytes);
        // 商品主图去重：同一内容只保留一条记录与一个对象，重复上传直接复用已有地址
        if (sha != null) {
            FileAttachment existing = fileAttachmentMapper.findByContentSha256(sha).stream()
                    .filter(r -> REF_SKU_IMAGE.equals(r.getRefType()))
                    .filter(r -> r.getStoragePath() != null && !r.getStoragePath().isBlank())
                    .filter(r -> !r.getStoragePath().startsWith(MINIO)
                            || minioVideoService.objectExists(r.getStoragePath()))
                    .findFirst()
                    .orElse(null);
            if (existing != null) {
                return toDto(existing);
            }
        }
        String ext = extensionFor(contentType, file.getOriginalFilename());
        String token = UUID.randomUUID().toString().replace("-", "");
        String objectKey = ObjectStorageKeys.skuImageKey(operatorId, token, ext);
        String storagePath = storeOrReuse(sha, objectKey, bytes, contentType);
        FileAttachment row = new FileAttachment();
        row.setRefType(REF_SKU_IMAGE);
        row.setRefId(String.valueOf(operatorId));
        row.setFileName(safeName(file.getOriginalFilename(), token + ext));
        row.setFileSize((long) bytes.length);
        row.setContentType(contentType);
        row.setStoragePath(storagePath);
        row.setStorageBucket(storagePath.startsWith(MINIO) ? minioProperties.bucket() : LOCAL);
        row.setContentSha256(sha);
        row.setUploadedBy(operatorId);
        row.setCreatedAt(Instant.now());
        fileAttachmentMapper.insert(row);
        return toDto(row);
    }

    /** 运营个人中心头像 / Logo 上传。 */
    @Transactional
    public FileAttachmentDto uploadOpsAvatar(Long operatorId, MultipartFile file) {
        if (operatorId == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "未登录");
        }
        // 运营头像目录不对外开放（见 WebConfig 放行清单：ops-avatars 要求运营登录），
        // 写入侧同样只收运营账号——否则消费者 JWT 也能往这个命名空间堆文件（实测 2026-10-29）。
        OperatorAuth.requireOperator(operatorId);
        if (file == null || file.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择图片");
        }
        if (file.getSize() > MAX_BYTES) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "单张图片不能超过 5MB");
        }
        PreparedImage prepared = prepareImage(file);
        String contentType = prepared.contentType();
        byte[] bytes = prepared.bytes();
        String sha = sha256Hex(bytes);
        if (sha != null) {
            FileAttachment existing = fileAttachmentMapper.findByContentSha256(sha).stream()
                    .filter(r -> REF_OPS_AVATAR.equals(r.getRefType()))
                    .filter(r -> r.getStoragePath() != null && !r.getStoragePath().isBlank())
                    .filter(r -> !r.getStoragePath().startsWith(MINIO)
                            || minioVideoService.objectExists(r.getStoragePath()))
                    .findFirst()
                    .orElse(null);
            if (existing != null) {
                return toDto(existing);
            }
        }
        String ext = extensionFor(contentType, file.getOriginalFilename());
        String token = UUID.randomUUID().toString().replace("-", "");
        String objectKey = ObjectStorageKeys.opsAvatarKey(operatorId, token, ext);
        String storagePath = storeOrReuse(sha, objectKey, bytes, contentType);
        FileAttachment row = new FileAttachment();
        row.setRefType(REF_OPS_AVATAR);
        row.setRefId(String.valueOf(operatorId));
        row.setFileName(safeName(file.getOriginalFilename(), token + ext));
        row.setFileSize((long) bytes.length);
        row.setContentType(contentType);
        row.setStoragePath(storagePath);
        row.setStorageBucket(storagePath.startsWith(MINIO) ? minioProperties.bucket() : LOCAL);
        row.setContentSha256(sha);
        row.setUploadedBy(operatorId);
        row.setCreatedAt(Instant.now());
        fileAttachmentMapper.insert(row);
        return toDto(row);
    }

    /**
     * 商户营业执照图上传（提现资质，MA-404）。此前资质字段是手贴 URL 文本框——运营没有图床，
     * 字段永远空着 ⇒ 提现资质门禁（法人+执照非空）永远拦着代提现。与 opsAvatar 同款守卫
     * （仅运营账号可传）+ 独立 refType 命名空间 + sha256 去重。
     */
    @Transactional
    public FileAttachmentDto uploadBusinessLicense(Long operatorId, MultipartFile file) {
        OperatorAuth.requireOperator(operatorId);
        return doUploadBusinessLicense(operatorId, String.valueOf(operatorId), file, null);
    }

    /**
     * 商户自助上传营业执照（资质提交/重提前置通道）：此前只有运营台上传入口，
     * 商户小程序资质提交只能手填图片地址、无图床可用。复用同一存储/魔数嗅探/
     * 去 EXIF 通道，refId=商户 ID（归属锚点，提交时据此校验不得挂他人执照），
     * uploadedBy=上传成员。调用方须先校验 userId 对 merchantId 的绑定范围。
     * 去重只复用本商户的既有行——复用他人行会让提交归属校验误判、
     * 且预览放行口径（上传者/所属商户）对本人不成立。
     */
    @Transactional
    public FileAttachmentDto uploadBusinessLicenseForMerchant(Long userId, String merchantId,
                                                              MultipartFile file) {
        if (userId == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "未登录");
        }
        String mid = merchantId == null ? "" : merchantId.trim();
        if (mid.isEmpty() || mid.length() > 64) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "商户 ID 无效");
        }
        return doUploadBusinessLicense(userId, mid, file, mid);
    }

    /**
     * @param merchantScope 非空=商户自助：去重限本商户/本人行 + 按商户累计配额；
     *                      空=运营上传（既有口径不变）
     */
    private FileAttachmentDto doUploadBusinessLicense(Long uploadedBy, String refId,
                                                      MultipartFile file, String merchantScope) {
        if (file == null || file.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择营业执照照片");
        }
        if (file.getSize() > MAX_BYTES) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "单张图片不能超过 5MB");
        }
        PreparedImage prepared = prepareImage(file);
        String contentType = prepared.contentType();
        byte[] bytes = prepared.bytes();
        String sha = sha256Hex(bytes);
        if (sha != null) {
            FileAttachment existing = fileAttachmentMapper.findByContentSha256(sha).stream()
                    .filter(r -> REF_BUSINESS_LICENSE.equals(r.getRefType()))
                    // 高危7：商户自助去重只复用本商户行（refId=商户）；此前 uploadedBy
                    // 命中也复用，同一成员绑定多商户时为 A 传的执照会被 B 复用串户。
                    .filter(r -> merchantScope == null
                            || merchantScope.equals(r.getRefId()))
                    .filter(r -> r.getStoragePath() != null && !r.getStoragePath().isBlank())
                    .filter(r -> !r.getStoragePath().startsWith(MINIO)
                            || minioVideoService.objectExists(r.getStoragePath()))
                    .findFirst()
                    .orElse(null);
            if (existing != null) {
                return toDto(existing);
            }
        }
        if (merchantScope != null) {
            Long uploaded = fileAttachmentMapper.selectCount(
                    com.baomidou.mybatisplus.core.toolkit.Wrappers.<FileAttachment>lambdaQuery()
                            .eq(FileAttachment::getRefType, REF_BUSINESS_LICENSE)
                            .eq(FileAttachment::getRefId, merchantScope));
            if (uploaded != null && uploaded >= MAX_LICENSE_UPLOADS_PER_MERCHANT) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "营业执照照片上传次数已达上限（" + MAX_LICENSE_UPLOADS_PER_MERCHANT
                                + " 张），请联系运营处理");
            }
        }
        String ext = extensionFor(contentType, file.getOriginalFilename());
        String token = UUID.randomUUID().toString().replace("-", "");
        String objectKey = ObjectStorageKeys.businessLicenseKey(uploadedBy, token, ext);
        String storagePath = storeOrReuse(sha, objectKey, bytes, contentType);
        FileAttachment row = new FileAttachment();
        row.setRefType(REF_BUSINESS_LICENSE);
        row.setRefId(refId);
        row.setFileName(safeName(file.getOriginalFilename(), token + ext));
        row.setFileSize((long) bytes.length);
        row.setContentType(contentType);
        row.setStoragePath(storagePath);
        row.setStorageBucket(storagePath.startsWith(MINIO) ? minioProperties.bucket() : LOCAL);
        row.setContentSha256(sha);
        row.setUploadedBy(uploadedBy);
        row.setCreatedAt(Instant.now());
        fileAttachmentMapper.insert(row);
        return toDto(row);
    }

    /**
     * 资质提交归属校验：执照图 URL 指向站内营业执照附件时，该附件须属于本商户
     * （refId=商户 ID，只认商户归属）；否则商户可把他人执照 fileId 挂到自己档案，
     * 审核看到错图且私有媒体反查会把本商户判为所属商户放行查看。高危7：此前
     * uploadedBy=提交人也放行，同一成员绑定多商户时可把为 A 商户上传的执照
     * 用于 B 商户，现移除该放行（运营代传存量图靠提交侧「与现值相同」放行）。
     */
    @Transactional(readOnly = true)
    public void requireLicenseOwnedByMerchant(Long userId, String merchantId, Long fileId) {
        FileAttachment row = fileAttachmentMapper.selectById(fileId);
        boolean owned = row != null && REF_BUSINESS_LICENSE.equals(row.getRefType())
                && merchantId != null && merchantId.equals(row.getRefId());
        if (!owned) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "营业执照照片无效，请重新上传后再提交");
        }
    }

    /** 运营后台品牌 Logo 上传。 */
    @Transactional
    public FileAttachmentDto uploadOpsBrandLogo(Long operatorId, MultipartFile file) {
        if (operatorId == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "未登录");
        }
        if (file == null || file.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择图片");
        }
        if (file.getSize() > MAX_BYTES) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "单张图片不能超过 5MB");
        }
        PreparedImage prepared = prepareImage(file);
        String contentType = prepared.contentType();
        byte[] bytes = prepared.bytes();
        String sha = sha256Hex(bytes);
        if (sha != null) {
            FileAttachment existing = fileAttachmentMapper.findByContentSha256(sha).stream()
                    .filter(r -> REF_OPS_BRAND_LOGO.equals(r.getRefType()))
                    .filter(r -> r.getStoragePath() != null && !r.getStoragePath().isBlank())
                    .filter(r -> !r.getStoragePath().startsWith(MINIO)
                            || minioVideoService.objectExists(r.getStoragePath()))
                    .findFirst()
                    .orElse(null);
            if (existing != null) {
                return toDto(existing);
            }
        }
        String ext = extensionFor(contentType, file.getOriginalFilename());
        String token = UUID.randomUUID().toString().replace("-", "");
        String objectKey = ObjectStorageKeys.opsBrandLogoKey(operatorId, token, ext);
        String storagePath = storeOrReuse(sha, objectKey, bytes, contentType);
        FileAttachment row = new FileAttachment();
        row.setRefType(REF_OPS_BRAND_LOGO);
        row.setRefId(String.valueOf(operatorId));
        row.setFileName(safeName(file.getOriginalFilename(), token + ext));
        row.setFileSize((long) bytes.length);
        row.setContentType(contentType);
        row.setStoragePath(storagePath);
        row.setStorageBucket(storagePath.startsWith(MINIO) ? minioProperties.bucket() : LOCAL);
        row.setContentSha256(sha);
        row.setUploadedBy(operatorId);
        row.setCreatedAt(Instant.now());
        fileAttachmentMapper.insert(row);
        return toDto(row);
    }

    /**
     * 商品主图被替换/移除时释放旧图：同对象仍被其它附件引用则仅删记录，
     * 无引用时同时删除对象存储里的旧文件（含本地回退文件）。
     *
     * <p>🔴 R15-L1：本方法的存活判定只数 {@code file_attachment} 行，而
     * {@code uploadSkuImage} 按 sha256 去重——多个 SKU 共用同一 fileId 时恒 1 行，
     * 删除后必判「无引用」并物理删对象。调用方（SKU 换图/清图）必须先判
     * {@code sku_catalog} 档案层无任何 SKU 引用该 URL（见
     * {@code OpsCatalogAdminService#updateSku} 的 {@code existsByImageUrl} 守卫），
     * 否则会删掉其它 SKU 正在使用的图。</p>
     */
    public void releaseSkuImageIfUnused(String imageUrl) {
        if (imageUrl == null || imageUrl.isBlank()) {
            return;
        }
        String mediaPrefix = "/api/v2/media/sku-images/";
        if (!imageUrl.startsWith(mediaPrefix)) {
            return;
        }
        Long fileId;
        try {
            fileId = Long.valueOf(imageUrl.substring(mediaPrefix.length()));
        } catch (NumberFormatException e) {
            return;
        }
        FileAttachment row = fileAttachmentMapper.selectById(fileId);
        if (row == null || !REF_SKU_IMAGE.equals(row.getRefType())) {
            return;
        }
        String path = row.getStoragePath();
        fileAttachmentMapper.deleteById(row.getFileId());
        if (path == null || path.isBlank()) {
            return;
        }
        boolean stillReferenced = fileAttachmentMapper.findByStoragePath(path).stream()
                .anyMatch(r -> r.getStoragePath() != null && r.getStoragePath().equals(path));
        if (stillReferenced) {
            return;
        }
        if (path.startsWith(MINIO) || path.startsWith(FILE)) {
            minioVideoService.removeObject(path);
        }
    }

    /** 同内容（sha256）已有可用对象时复用其存储路径，避免重复占用容量。 */
    private String storeOrReuse(String sha256, String objectKey, byte[] bytes, String contentType) {
        String reused = findReusableStoragePath(sha256);
        if (reused != null) {
            return reused;
        }
        return minioVideoService.putObject(objectKey, bytes, contentType)
                .orElseGet(() -> fallbackStore(objectKey, bytes));
    }

    private String findReusableStoragePath(String sha256) {
        if (sha256 == null) {
            return null;
        }
        for (FileAttachment r : fileAttachmentMapper.findByContentSha256(sha256)) {
            String path = r.getStoragePath();
            if (path == null || path.isBlank()) {
                continue;
            }
            if (path.startsWith(MINIO) && minioVideoService.objectExists(path)) {
                return path;
            }
            if (path.startsWith(FILE) && localFileExists(path)) {
                return path;
            }
        }
        return null;
    }

    private static boolean localFileExists(String path) {
        try {
            return Files.isRegularFile(Paths.get(URI.create(path)));
        } catch (Exception ignored) {
            return false;
        }
    }

    /** 上传图片校验/去元数据后的结果（contentType 取真实文件头，修正扩展名与内容不一致）。 */
    private record PreparedImage(String contentType, byte[] bytes) {
    }

    /**
     * 读取上传字节，按文件头识别真实图片类型（兼容 .jpg 实为 WebP 等改名/错误声明），
     * 再走类型白名单与去 EXIF/GPS。真实类型优先于浏览器声明的 Content-Type。
     */
    private static PreparedImage prepareImage(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择图片");
        }
        if (file.getSize() > MAX_BYTES) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "单张图片不能超过 5MB");
        }
        byte[] raw;
        try {
            raw = file.getBytes();
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "读取上传文件失败");
        }
        String sniffed = sniffImageContentType(raw);
        String contentType = sniffed != null
                ? sniffed
                : normalizeContentType(file.getContentType(), file.getOriginalFilename());
        if (!ALLOWED_TYPES.contains(contentType)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "仅支持 jpg/png/webp/gif");
        }
        try {
            return new PreparedImage(contentType, ImageMetadataStripper.strip(raw, contentType));
        } catch (ImageMetadataStripper.OversizedImageException e) {
            // R15-L2：解压炸弹（小文件声明超大像素）在解码前拒收，避免单请求打爆堆
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        } catch (IllegalArgumentException e) {
            // WA-055：伪造/损坏图片（声明 image/* 却解不出图）fail-closed 拒收为 400，
            // 与本文件其它校验失败（类型白名单/尺寸上限）同一口径，不再宽容入库
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    /** 只按魔数识别允许的图片类型；未知格式返回 null，由调用方回退到声明类型再走解码拒收。 */
    private static String sniffImageContentType(byte[] b) {
        if (b == null || b.length < 12) {
            return null;
        }
        if ((b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') {
            return IMAGE_PNG;
        }
        if (b[0] == 'G' && b[1] == 'I' && b[2] == 'F') {
            return IMAGE_GIF;
        }
        if ((b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8) {
            return IMAGE_JPEG;
        }
        if (b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F'
                && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') {
            return IMAGE_WEBP;
        }
        return null;
    }

    private static String sha256Hex(byte[] data) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(data);
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            return null;
        }
    }

    @Transactional(readOnly = true)
    public FileAttachment requireSkuImage(Long fileId) {
        FileAttachment row = fileAttachmentMapper.selectById(fileId);
        if (row == null || !REF_SKU_IMAGE.equals(row.getRefType())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "商品图片不存在");
        }
        return row;
    }

    public FileAttachment requireOpsAvatar(Long fileId) {
        FileAttachment row = fileAttachmentMapper.selectById(fileId);
        if (row == null || !REF_OPS_AVATAR.equals(row.getRefType())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "头像不存在");
        }
        return row;
    }

    public FileAttachment requireOpsBrandLogo(Long fileId) {
        FileAttachment row = fileAttachmentMapper.selectById(fileId);
        if (row == null || !REF_OPS_BRAND_LOGO.equals(row.getRefType())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "品牌 Logo 不存在");
        }
        return row;
    }

    /** MA-404：商户营业执照图（提现资质）读取——仅运营，图片经流式接口出（带 cookie 即可）。 */
    public FileAttachment requireBusinessLicense(Long fileId) {
        FileAttachment row = fileAttachmentMapper.selectById(fileId);
        if (row == null || !REF_BUSINESS_LICENSE.equals(row.getRefType())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "营业执照照片不存在");
        }
        return row;
    }

    /**
     * H24：运营经通用附件读取入口（requireReadable）可见的附件类别白名单。
     * 仅限运营职责必需的争议、补货与仓库盘点证据（含关联争议/补货申请的待归属附件）；
     * 商品图 / 头像 / Logo 各有专属访问路径，不经此口放行。
     * 宁窄勿宽：仓库出现新 refType 时默认不可读，需显式加入。
     */
    private static final Set<String> OPERATOR_READABLE_REF_TYPES = Set.of(
            REF_PENDING, REF_DISPUTE, REF_REPLENISHMENT, REF_STOCKTAKE);

    @Transactional(readOnly = true)
    public FileAttachment requireReadable(Long requesterId, Long fileId, boolean operator) {
        FileAttachment row = fileAttachmentMapper.selectById(fileId);
        if (row == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "附件不存在");
        }
        if (operator) {
            if (row.getRefType() == null || !OPERATOR_READABLE_REF_TYPES.contains(row.getRefType())) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权查看该附件");
            }
            return row;
        }
        if (requesterId.equals(row.getUploadedBy())) {
            return row;
        }
        throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权查看该附件");
    }

    @Transactional(readOnly = true)
    public FileAttachment requireReplenishmentEvidence(Long taskId, Long fileId) {
        FileAttachment row = fileAttachmentMapper.selectById(fileId);
        if (row == null
                || !REF_REPLENISHMENT.equals(row.getRefType())
                || !String.valueOf(taskId).equals(row.getRefId())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "附件不存在");
        }
        return row;
    }

    public void stream(FileAttachment row, HttpServletResponse response) throws IOException {
        stream(row, null, response);
    }

    /**
     * 媒体缓存（2026-12-17）：用附件的 content_sha256 作强 ETag，浏览器刷新带
     * If-None-Match 且命中时回 304（不传字节），解决「商品图每次刷新都全量重下」。
     * 304 判断一律放在确认文件/对象存在之后，且在任何 Content-Type 之前——
     * 既保留「对象缺失不预设 image/*」的 404 语义，也避免 304 带 image/* 被当成残图。
     */
    public void stream(FileAttachment row, HttpServletRequest request, HttpServletResponse response) throws IOException {
        String path = row.getStoragePath();
        if (path == null || path.isBlank()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "附件文件缺失");
        }
        String etag = row.getContentSha256();
        if (path.startsWith(FILE)) {
            Path local = Paths.get(URI.create(path));
            // 先确认文件在，再写响应头：头一旦带上 image/*，后续 404 的 JSON 体就会因
            // 「No converter for [ApiResponse] with preset Content-Type 'image/jpeg'」变成 500。
            if (!Files.isRegularFile(local)) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "附件文件缺失");
            }
            boolean hasEtag = etag != null && !etag.isBlank();
            if (hasEtag) {
                String quoted = "\"" + etag + "\"";
                response.setHeader("ETag", quoted);
                response.setHeader("Cache-Control", "private, max-age=3600, must-revalidate");
                String inm = request != null ? request.getHeader("If-None-Match") : null;
                if (MinioVideoService.etagMatches(inm, quoted)) {
                    response.setStatus(HttpServletResponse.SC_NOT_MODIFIED);
                    return;
                }
            }
            // 第11轮纵深：服务层自带 nosniff，不只依赖网关（直连端口时防 MIME 嗅探）
            response.setHeader("X-Content-Type-Options", "nosniff");
            response.setContentType(row.getContentType() != null ? row.getContentType() : "application/octet-stream");
            if (!hasEtag) {
                response.setHeader("Cache-Control", "private, max-age=3600");
            }
            if (row.getFileSize() != null && row.getFileSize() > 0) {
                response.setContentLengthLong(row.getFileSize());
            }
            try (InputStream in = Files.newInputStream(local); OutputStream out = response.getOutputStream()) {
                in.transferTo(out);
            }
            return;
        }
        // MinIO / OSS：头信息（Content-Type / Cache-Control / 长度）由 streamTo 在 statObject
        // 成功之后设置；对象缺失时保持响应未提交，让 404 走正常错误体而不是退化成 500。
        minioVideoService.streamTo(path, request, response, etag);
    }

    public FileAttachmentDto toDto(FileAttachment row) {
        String url;
        if (REF_REPLENISHMENT.equals(row.getRefType())) {
            url = "/api/v2/merchant/replenishment/tasks/" + row.getRefId() + "/evidence/" + row.getFileId();
        } else if (REF_STOCKTAKE.equals(row.getRefType())) {
            // 仓库盘点凭证（refId=stocktakeId）：此前落 else 变成争议凭证端点，点开即 404/403
            url = "/api/v2/merchant/warehouse/stocktakes/" + row.getRefId() + "/evidence/" + row.getFileId();
        } else if (REF_DEVICE_STOCKTAKE.equals(row.getRefType())) {
            url = "/api/v2/merchant/devices/" + row.getRefId() + "/stocktake-evidence/" + row.getFileId();
        } else if (REF_SKU_IMAGE.equals(row.getRefType())) {
            url = "/api/v2/media/sku-images/" + row.getFileId();
        } else if (REF_OPS_AVATAR.equals(row.getRefType())) {
            url = "/api/v2/media/ops-avatars/" + row.getFileId();
        } else if (REF_OPS_BRAND_LOGO.equals(row.getRefType())) {
            url = "/api/v2/media/ops-brand/" + row.getFileId();
        } else if (REF_BUSINESS_LICENSE.equals(row.getRefType())) {
            url = "/api/v2/media/business-licenses/" + row.getFileId();
        } else {
            url = "/api/v2/disputes/evidence/" + row.getFileId();
        }
        return FileAttachmentDto.of(row.getFileId(), row.getFileName(), row.getContentType(), row.getFileSize(), url);
    }

    private <T> T runWithDisputeLock(String ticketId, java.util.function.Supplier<T> action) {
        String key = DisputeService.disputeTicketLockKey(ticketId);
        if (!distributedLockService.tryLock(key, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "争议工单处理中，请稍后重试");
        }
        try {
            return action.get();
        } finally {
            distributedLockService.unlock(key);
        }
    }

    private <T> T runWithReplenishmentLock(Long taskId, java.util.function.Supplier<T> action) {
        String key = ReplenishmentService.replenishmentTaskLockKey(taskId);
        if (!distributedLockService.tryLock(key, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "补货任务处理中，请稍后重试");
        }
        try {
            return action.get();
        } finally {
            distributedLockService.unlock(key);
        }
    }

    /** MinIO 不可用时的兜底：允许本地回退时写本地磁盘，否则直接报错（集群模式）。 */
    private String fallbackStore(String objectKey, byte[] data) {
        if (!localFallbackEnabled) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "对象存储不可用且已禁用本地回退（集群模式），请检查 MinIO");
        }
        return writeLocal(objectKey, data);
    }

    private String writeLocal(String objectKey, byte[] data) {
        try {
            Path target = localRoot.resolve(objectKey).normalize();
            if (!target.startsWith(localRoot)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "非法存储路径");
            }
            Files.createDirectories(target.getParent());
            Files.write(target, data);
            return target.toUri().toString();
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "保存附图失败");
        }
    }

    private static String normalizeContentType(String contentType, String fileName) {
        if (contentType != null && !contentType.isBlank()) {
            String type = contentType.trim().toLowerCase(Locale.ROOT);
            int semi = type.indexOf(';');
            if (semi > 0) {
                type = type.substring(0, semi).trim();
            }
            if ("image/jpg".equals(type)) {
                return IMAGE_JPEG;
            }
            return type;
        }
        String lower = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".png")) return IMAGE_PNG;
        if (lower.endsWith(".webp")) return IMAGE_WEBP;
        if (lower.endsWith(".gif")) return IMAGE_GIF;
        return IMAGE_JPEG;
    }

    private static String extensionFor(String contentType, String fileName) {
        if (contentType != null) {
            return switch (contentType) {
                case IMAGE_PNG -> ".png";
                case IMAGE_WEBP -> ".webp";
                case IMAGE_GIF -> ".gif";
                default -> ".jpg";
            };
        }
        if (fileName != null && fileName.contains(".")) {
            return fileName.substring(fileName.lastIndexOf('.'));
        }
        return ".jpg";
    }

    private static String safeName(String original, String fallback) {
        if (original == null || original.isBlank()) {
            return fallback;
        }
        String name = original.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        // 第19轮C面：去控制字符（含 CR/LF），防文件名进日志/响应头时注入
        StringBuilder sb = new StringBuilder(name.length());
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c >= 0x20 && c != 0x7F) {
                sb.append(c);
            }
        }
        name = sb.toString().trim();
        return name.isEmpty() ? fallback : name.substring(0, Math.min(name.length(), 200));
    }
}
