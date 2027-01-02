package com.aicabinet.trade.service;
import com.aicabinet.trade.dto.JiangyiGatherDtos.MerchantGatherStatusDto;

import com.aicabinet.common.constants.CabinetConstants;
import com.aicabinet.common.dto.*;
import com.aicabinet.common.enums.SessionState;
import com.aicabinet.trade.client.DeviceServiceClient;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.Merchant;
import com.aicabinet.trade.domain.ReplenishmentTask;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.DeviceTemperatureReadingMapper;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.mapper.ReplenishmentTaskMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.aicabinet.trade.support.AlertContactSupport;
import com.aicabinet.trade.support.ApiMessages;
import com.aicabinet.trade.support.DeviceNameSupport;
import com.aicabinet.trade.support.MerchantPortalGuard;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * 商户门户设备 / 温控 / 货道 / 设备报表（原 MerchantPortalService device 簇）。
 * Pass 3F：从神类拆出，门面仍可委托本类。
 */
@Service
public class MerchantDevicePortalService {

    private static final List<SessionState> ACTIVE_STATES = List.of(
            SessionState.CREATED, SessionState.OPENING, SessionState.SHOPPING,
            SessionState.RECOGNIZING, SessionState.WAITING_UPLOAD, SessionState.SETTLING
    );

    private final PermissionService permissionService;
    private final MerchantPortalGuard merchantPortalGuard;
    private final MerchantFeaturePackService merchantFeaturePackService;
    private final DeviceInfoMapper deviceRepository;
    private final DeviceSlotService deviceSlotService;
    private final AdminAuditService auditService;
    private final DeviceTemperatureReadingMapper temperatureReadingRepository;
    private final DeviceServiceClient deviceServiceClient;
    private final ShoppingSessionMapper sessionRepository;
    private final CabinetOrderMapper orderRepository;
    private final ReplenishmentTaskMapper replenishmentTaskRepository;
    private final MerchantMapper merchantRepository;
    private final DistributedLockService distributedLockService;
    private final InventoryLotService inventoryLotService;
    private final MerchantOpsPolicyService merchantOpsPolicyService;
    private final DeviceValidationService deviceValidationService;
    private final JiangyiDeviceDirectory jiangyiDeviceDirectory;
    private final com.aicabinet.trade.mapper.DeviceOpsEventMapper opsEventRepository;
    private final com.aicabinet.trade.mapper.DeviceSkuInventoryMapper inventoryRepository;
    private final SessionService sessionService;
    private final MerchantDevicePortalService self;
    /** 会话设备名快照（写入时固化）；盘点开门此前不回填 → 列表显示编号，2026-10-30 修复。 */
    private final DisplaySnapshotHelper displaySnapshotHelper;
    /** 2026-12-23 混合模式：盘点盘盈走调整单 + 审批，不即时加可售库存。 */
    private final InventoryAdjustmentService inventoryAdjustmentService;

    public MerchantDevicePortalService(PermissionService permissionService,
                                       MerchantPortalGuard merchantPortalGuard,
                                       MerchantFeaturePackService merchantFeaturePackService,
                                       DeviceInfoMapper deviceRepository,
                                       DeviceSlotService deviceSlotService,
                                       AdminAuditService auditService,
                                       DeviceTemperatureReadingMapper temperatureReadingRepository,
                                       DeviceServiceClient deviceServiceClient,
                                       ShoppingSessionMapper sessionRepository,
                                       CabinetOrderMapper orderRepository,
                                       ReplenishmentTaskMapper replenishmentTaskRepository,
                                       MerchantMapper merchantRepository,
                                       DistributedLockService distributedLockService,
                                       InventoryLotService inventoryLotService,
                                       MerchantOpsPolicyService merchantOpsPolicyService,
                                       DeviceValidationService deviceValidationService,
                                       JiangyiDeviceDirectory jiangyiDeviceDirectory,
                                       com.aicabinet.trade.mapper.DeviceOpsEventMapper opsEventRepository,
                                       com.aicabinet.trade.mapper.DeviceSkuInventoryMapper inventoryRepository,
                                       @org.springframework.context.annotation.Lazy SessionService sessionService,
                                       @org.springframework.context.annotation.Lazy MerchantDevicePortalService self,
                                       DisplaySnapshotHelper displaySnapshotHelper,
                                       InventoryAdjustmentService inventoryAdjustmentService) {
        this.permissionService = permissionService;
        this.merchantPortalGuard = merchantPortalGuard;
        this.merchantFeaturePackService = merchantFeaturePackService;
        this.deviceRepository = deviceRepository;
        this.deviceSlotService = deviceSlotService;
        this.auditService = auditService;
        this.temperatureReadingRepository = temperatureReadingRepository;
        this.deviceServiceClient = deviceServiceClient;
        this.sessionRepository = sessionRepository;
        this.orderRepository = orderRepository;
        this.replenishmentTaskRepository = replenishmentTaskRepository;
        this.merchantRepository = merchantRepository;
        this.distributedLockService = distributedLockService;
        this.inventoryLotService = inventoryLotService;
        this.merchantOpsPolicyService = merchantOpsPolicyService;
        this.deviceValidationService = deviceValidationService;
        this.jiangyiDeviceDirectory = jiangyiDeviceDirectory;
        this.opsEventRepository = opsEventRepository;
        this.inventoryRepository = inventoryRepository;
        this.sessionService = sessionService;
        this.self = self;
        this.displaySnapshotHelper = displaySnapshotHelper;
        this.inventoryAdjustmentService = inventoryAdjustmentService;
    }

    @Transactional(readOnly = true)
    public List<MerchantDeviceDto> listDevices(Long userId) {
        permissionService.requirePermission(userId, "merchant:devices:list");
        merchantPortalGuard.requireAccess(userId);
        return buildDeviceDtos(merchantFeaturePackService.allowedDevicesForPack(userId, MerchantFeaturePacks.FIELD));
    }

    @Transactional(readOnly = true)
    public DeviceDetailDto getDeviceDetail(Long userId, String deviceId) {
        permissionService.requirePermission(userId, "merchant:devices:detail");
        merchantPortalGuard.requireAccess(userId);
        merchantFeaturePackService.requireDevicePack(userId, deviceId, MerchantFeaturePacks.FIELD);
        return deviceSlotService.getDeviceDetail(userId, deviceId);
    }

    @Transactional(readOnly = true)
    public MerchantDeviceSettingsDto getDeviceSettings(Long userId, String deviceId) {
        permissionService.requirePermission(userId, "merchant:devices:detail");
        merchantPortalGuard.requireAccess(userId);
        merchantFeaturePackService.requireDevicePack(userId, deviceId, MerchantFeaturePacks.FIELD);
        DeviceInfo device = deviceRepository.findById(deviceId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.DEVICE_NOT_FOUND));
        return toDeviceSettings(device);
    }

    @Transactional
    public MerchantDeviceSettingsDto updateDeviceSettings(Long userId, String deviceId,
                                                          UpdateMerchantDeviceSettingsRequest request) {
        permissionService.requirePermission(userId, "merchant:devices:edit");
        merchantPortalGuard.requireAccess(userId);
        merchantFeaturePackService.requireDevicePack(userId, deviceId, MerchantFeaturePacks.FIELD);
        return runWithDeviceSettingsLock(deviceId, () -> doUpdateDeviceSettings(userId, deviceId, request));
    }

    /**
     * 商户盘点开门（2026-10-28）：开门柜逐商品盘点前的开门动作。
     * <p>流程=先扫码选中柜机（人在柜边）→ 本接口落 STOCKTAKE 会话并经
     * {@link DeviceServiceClient#requestOpenDoorStock} 下发将邑 sendOpenStockDoor（与补货开门
     * 同一真路由）；关门上报（§4.2.14）按设备推进，{@code SessionDoorService} 对 STOCKTAKE
     * 会话关门即完成——不识别、不结算。占柜期间消费者开门 409（ensureNoBlockingSession）。</p>
     * <p>权限同货道盘点（merchant:slots:edit）；仅开门柜；须在线且无占用会话（允许锁机盘点）。</p>
     */
    public SessionDto openStocktakeDoor(Long userId, String deviceId) {
        permissionService.requirePermission(userId, "merchant:slots:edit");
        merchantPortalGuard.requireAccess(userId);
        merchantFeaturePackService.requireDevicePack(userId, deviceId, MerchantFeaturePacks.FIELD);
        if (!jiangyiDeviceDirectory.isJiangyi(deviceId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "仅开门柜支持盘点开门；弹簧柜走货道实盘无需开门");
        }
        String lockKey = SessionService.sessionOpenLockKey(deviceId);
        if (!distributedLockService.tryLock(lockKey, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "设备开门处理中，请稍后重试");
        }
        try {
            return doOpenStocktakeDoor(userId, deviceId);
        } finally {
            distributedLockService.unlock(lockKey);
        }
    }

    private SessionDto doOpenStocktakeDoor(Long userId, String deviceId) {
        deviceValidationService.ensureOpsRemoteDoorAllowed(deviceId);
        String sessionId = com.aicabinet.trade.util.BizIds.nextNumeric();
        self.persistStocktakeOpeningSession(userId, deviceId, sessionId);
        try {
            deviceServiceClient.requestOpenDoorStock(sessionId, deviceId, userId);
        } catch (ResponseStatusException e) {
            self.markStocktakeSessionFailed(sessionId, e.getReason() != null ? e.getReason() : "开门指令下发失败");
            throw e;
        } catch (Exception e) {
            self.markStocktakeSessionFailed(sessionId, "开门指令下发失败");
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "开门指令下发失败（请确认设备在线）", e);
        }
        auditService.appendLog(userId, "MERCHANT_STOCKTAKE_OPEN_DOOR", "SESSION", sessionId,
                "deviceId=" + deviceId + "（盘点开门，扫码后发起）");
        return sessionService.getSession(userId, sessionId);
    }

    /** STOCKTAKE 会话落库（短事务，与 MQTT 下发分离；同 persistRestockOpeningSession 模式）。 */
    @Transactional
    public void persistStocktakeOpeningSession(Long userId, String deviceId, String sessionId) {
        ShoppingSession session = new ShoppingSession();
        session.setSessionId(sessionId);
        session.setUserId(userId);
        session.setDeviceId(deviceId);
        session.setIdempotencyKey("STOCKTAKE:" + userId + ":" + sessionId);
        session.setState(SessionState.OPENING);
        // 设备名快照写入时固化（与消费者开门同款）：缺了会话列表只好回退显示设备编号
        displaySnapshotHelper.applySessionDeviceName(session);
        sessionRepository.save(session);
    }

    @Transactional
    public void markStocktakeSessionFailed(String sessionId, String failReason) {
        ShoppingSession session = sessionRepository.findById(sessionId).orElse(null);
        if (session == null) {
            return;
        }
        if (session.getState() == SessionState.FAILED
                || session.getState() == SessionState.CANCELLED
                || session.getState() == SessionState.COMPLETED) {
            return;
        }
        session.setFailReason(failReason);
        sessionService.transition(session, SessionState.FAILED);
    }

    /**
     * 开门柜盘点提交：逐商品实盘覆盖式调账（唯一入口，2026-10-28）。
     * <p>台账→实盘差值自动加/减：{@link InventoryLotService#stocktakeAdjust} 在锁内
     * 动批次+台账并同步聚合并（三层账一起对，铁律 79）；事件落 AISLE_AUDIT
     * 与货道盘点同池（理货记录-盘点可查）。同 SKU 重复行 fail-closed 拒绝。</p>
     */
    @Transactional
    public MerchantDoorStocktakeResult submitDoorStocktake(Long userId, String deviceId,
                                                           MerchantDoorStocktakeRequest request) {
        // CONCURRENCY: 逐行盘点调账走 inventoryLotService.stocktakeAdjust（设备批次锁 + expectedQuantity CAS，
        // 冲突 409 整单回滚），盘盈行进 InventoryAdjustmentService（锁内复核后落调整单 + 审批）；
        // 事件与流水按 refId 同事务落库。
        permissionService.requirePermission(userId, "merchant:slots:edit");
        merchantPortalGuard.requireAccess(userId);
        merchantFeaturePackService.requireDevicePack(userId, deviceId, MerchantFeaturePacks.FIELD);
        if (request == null || request.lines() == null || request.lines().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "盘点明细不能为空");
        }
        // 防盘点串柜（P1）：草稿所属柜机必须与路径柜机一致。前端切柜后旧柜明细若被误带到
        // 新柜提交，这里整单 409 fail-closed，绝不把 A 柜实盘覆盖式记到 B 柜台账。
        if (request.deviceId() != null && !request.deviceId().isBlank()
                && !deviceId.equals(request.deviceId().trim())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "盘点明细属于其他柜机，已拒绝提交，请重新扫码核对当前柜机后再盘点");
        }
        assertEvidenceBelongsToDevice(deviceId, request.photoEvidenceUrl());
        String clientRequestNo = request.clientRequestNo() == null
                ? "" : request.clientRequestNo().trim();
        if (clientRequestNo.length() > 64) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "clientRequestNo 过长（最多 64 字符）");
        }
        // 盘亏责任方：DTO @Pattern 已拦 HTTP 入口，这里再兜一层（直调服务层/旧客户端带
        // 空白或小写时归一，非法值整单 400，绝不静默丢弃或落脏值进事件 detail）。
        String responsibleParty = normalizeResponsibleParty(request.responsibleParty());
        String payloadFingerprint = clientRequestNo.isEmpty() ? null
                : stocktakePayloadFingerprint(userId, deviceId, request);
        if (!clientRequestNo.isEmpty()) {
            assertNoPriorStocktakeSubmission(clientRequestNo, userId, deviceId, payloadFingerprint);
        }
        if (!jiangyiDeviceDirectory.isJiangyi(deviceId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "仅开门柜支持按商品盘点");
        }
        // R-07：柜机盘点调账必须基于到柜盘点开门（STOCKTAKE 会话），禁止纯远程调账。
        if (!sessionRepository.existsRecentStocktakeSession(userId, deviceId,
                java.time.Instant.now().minus(java.time.Duration.ofHours(4)))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "请先在柜机旁完成盘点开门并核对实物后再提交盘点调整");
        }
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (MerchantDoorStocktakeRequest.StocktakeLine line : request.lines()) {
            if (line.skuId() == null || line.skuId().isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "盘点行缺少 skuId");
            }
            if (!seen.add(line.skuId())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "同一商品重复提交：" + line.skuId() + "（请合并为一行实盘总数）");
            }
        }
        merchantOpsPolicyService.requirePhotoEvidence(deviceId, true, request.photoEvidenceUrl());

        Map<String, Integer> before = new java.util.HashMap<>();
        boolean lotLedger = inventoryLotService.deviceUsesLotLedger(deviceId);
        if (!lotLedger) {
            for (com.aicabinet.trade.domain.DeviceSkuInventory inv : inventoryRepository.findByIdDeviceId(deviceId)) {
                before.put(inv.getSkuId(), inv.getQuantity());
            }
        }
        String refId = com.aicabinet.trade.util.BizIds.nextNumeric();
        // 先全量计算账面/差值（不落任何库存写），再按责任方/盘亏治理/盘盈分级统一分流，
        // 避免边算边写导致校验失败时已调账行无法回滚到「未发生」语义（事务仍整体回滚，但入口 fail-closed 更早）。
        record PlannedLine(MerchantDoorStocktakeRequest.StocktakeLine line, int beforeQty,
                           int delta, boolean skuHasLots) {}
        List<PlannedLine> plans = new java.util.ArrayList<>(request.lines().size());
        for (MerchantDoorStocktakeRequest.StocktakeLine line : request.lines()) {
            // 2026-12-23 审查：批次判据必须贴「柜+SKU」——有批次账本的柜里仍可能存在
            // 尚未建批次的裸库存 SKU（历史行），按设备级 lotLedger 读 sellable 会把它误判为 0，
            // 导致 before/delta 失真并把持平/盘亏错路由成盘盈申请。
            boolean skuHasLots = inventoryLotService.hasLotForSku(deviceId, line.skuId());
            int beforeQty;
            if (skuHasLots) {
                beforeQty = inventoryLotService.sellableQuantity(deviceId, line.skuId());
            } else if (lotLedger) {
                beforeQty = inventoryLotService.rawAggregateQuantity(deviceId, line.skuId());
            } else {
                beforeQty = before.getOrDefault(line.skuId(), 0);
            }
            plans.add(new PlannedLine(line, beforeQty, line.countedQuantity() - beforeQty, skuHasLots));
        }
        boolean hasLoss = plans.stream().anyMatch(p -> p.delta() < 0);
        // 盘亏治理 fail-closed：有盘亏行必须显式责任方（可填待认定），不再允许空值静默落库。
        if (hasLoss && responsibleParty == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "存在盘亏行，必须选择责任方（可填待认定）");
        }
        List<MerchantDoorStocktakeResult.LineResult> results = new java.util.ArrayList<>(request.lines().size());
        List<MerchantDoorStocktakeResult.PendingGainLine> pendingGainLines = new java.util.ArrayList<>();
        List<MerchantDoorStocktakeResult.GainLineResult> autoApprovedGainLines = new java.util.ArrayList<>();
        List<MerchantDoorStocktakeResult.GainLineResult> blockedExpiryGainLines = new java.util.ArrayList<>();
        List<MerchantDoorStocktakeResult.PendingLossLine> pendingLossLines = new java.util.ArrayList<>();
        List<InventoryAdjustmentService.GainLine> gainLines = new java.util.ArrayList<>();
        List<PlannedLine> gainPlans = new java.util.ArrayList<>();
        List<InventoryAdjustmentService.LossLine> lossLines = new java.util.ArrayList<>();
        List<PlannedLine> lossPlans = new java.util.ArrayList<>();
        for (PlannedLine p : plans) {
            MerchantDoorStocktakeRequest.StocktakeLine line = p.line();
            if (p.delta() > 0) {
                // 2026-12-23 混合模式：盘盈不即时加可售库存，统一进入调整单（小额免审/审批/待核效期由后端判定）
                gainLines.add(new InventoryAdjustmentService.GainLine(
                        line.skuId(), line.countedQuantity(), line.expectedQuantity(),
                        line.productionDate(), line.expiryDate()));
                gainPlans.add(p);
                continue;
            }
            if (p.delta() < 0) {
                // 2026-12-31 盘亏治理：统一走 InventoryAdjustmentService.requestLoss——
                // 责任方必填、按阈值即时落报损台账或转审批，不再直接 stocktakeAdjust 绕过台账/审批。
                lossLines.add(new InventoryAdjustmentService.LossLine(
                        line.skuId(), line.countedQuantity(), p.beforeQty(), null));
                lossPlans.add(p);
                continue;
            }
            inventoryLotService.stocktakeAdjust(deviceId, line.skuId(), line.countedQuantity(), userId, refId,
                    line.expectedQuantity());
            // 覆盖式调账成功后该 SKU 可售/汇总恒等于实盘数；有批次时再读一次批次合计以回显真实值
            int afterQty = p.skuHasLots()
                    ? inventoryLotService.sellableQuantity(deviceId, line.skuId())
                    : line.countedQuantity();
            results.add(new MerchantDoorStocktakeResult.LineResult(line.skuId(), p.beforeQty(), afterQty,
                    afterQty - p.beforeQty()));
        }
        String lossDocNo = null;
        boolean lossPendingApproval = false;
        if (!lossLines.isEmpty()) {
            var lossResult = inventoryAdjustmentService.requestLoss(
                    deviceId, InventoryAdjustmentService.SOURCE_MERCHANT_STOCKTAKE, userId,
                    "开门柜盘点盘亏（ref=" + refId + "）", request.photoEvidenceUrl(), refId,
                    responsibleParty, com.aicabinet.common.constants.WriteOffReasonCategory.SHRINKAGE,
                    null, null, "OTHER", lossLines);
            lossDocNo = lossResult == null ? null : lossResult.docNo();
            lossPendingApproval = lossResult != null && lossResult.pendingApproval();
            for (PlannedLine p : lossPlans) {
                MerchantDoorStocktakeRequest.StocktakeLine line = p.line();
                if (lossPendingApproval) {
                    pendingLossLines.add(new MerchantDoorStocktakeResult.PendingLossLine(
                            line.skuId(), p.beforeQty(), line.countedQuantity(), p.delta(), lossDocNo));
                } else {
                    results.add(new MerchantDoorStocktakeResult.LineResult(
                            line.skuId(), p.beforeQty(), line.countedQuantity(), p.delta()));
                }
            }
        }
        String pendingDocNo = null;
        if (!gainLines.isEmpty()) {
            var gainResult = inventoryAdjustmentService.requestGains(
                    deviceId, InventoryAdjustmentService.SOURCE_MERCHANT_STOCKTAKE, userId,
                    "开门柜盘点盘盈（ref=" + refId + "）", request.photoEvidenceUrl(), refId, gainLines);
            boolean autoApproved = gainResult != null && gainResult.autoApproved();
            java.util.Map<String, InventoryAdjustmentDto> gainBySku = new java.util.HashMap<>();
            if (gainResult != null && gainResult.lines() != null) {
                for (InventoryAdjustmentDto dto : gainResult.lines()) {
                    if (dto != null && dto.skuId() != null) gainBySku.put(dto.skuId(), dto);
                }
            }
            for (PlannedLine p : gainPlans) {
                MerchantDoorStocktakeRequest.StocktakeLine line = p.line();
                if (autoApproved) {
                    InventoryAdjustmentDto dto = gainBySku.get(line.skuId());
                    var row = new MerchantDoorStocktakeResult.GainLineResult(
                            line.skuId(), p.beforeQty(), line.countedQuantity(), p.delta(),
                            gainResult.docNo());
                    if (dto != null && dto.expiryPendingVerify()) {
                        blockedExpiryGainLines.add(row);
                    } else {
                        autoApprovedGainLines.add(row);
                    }
                } else {
                    pendingGainLines.add(new MerchantDoorStocktakeResult.PendingGainLine(
                            line.skuId(), p.beforeQty(), line.countedQuantity(), p.delta()));
                }
            }
            if (!autoApproved) {
                pendingDocNo = gainResult == null ? null : gainResult.docNo();
            }
        }
        try {
            opsEventRepository.insert(newStocktakeEvent(deviceId, refId, results, pendingGainLines,
                    autoApprovedGainLines, blockedExpiryGainLines, pendingLossLines, lossDocNo,
                    lossPendingApproval, request.photoEvidenceUrl(), request.latitude(), request.longitude(),
                    clientRequestNo.isEmpty() ? null : clientRequestNo, userId, payloadFingerprint,
                    responsibleParty));
        } catch (org.springframework.dao.DuplicateKeyException e) {
            // 并发同键（异柜/异人/同意图双提）越过预检后由 V652 唯一索引兜底：
            // 整单事务回滚（含已调账行与盘盈/盘亏单），转 409 明确拒绝，不以 500 冒充系统错误。
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该盘点提交已处理或 clientRequestNo 已被占用，请刷新台账核对后再提交");
        }
        auditService.appendLog(userId, "MERCHANT_DEVICE_STOCKTAKE", "DEVICE", deviceId,
                "ref=" + refId + "；即时调账行数=" + results.size()
                        + "；待审批盘盈行数=" + pendingGainLines.size()
                        + "；小额免审盘盈行数=" + autoApprovedGainLines.size()
                        + "；待核保质期盘盈行数=" + blockedExpiryGainLines.size()
                        + "；待审批盘亏行数=" + pendingLossLines.size()
                        + (pendingDocNo != null ? "；盘盈调整单=" + pendingDocNo : "")
                        + (lossDocNo != null ? "；盘亏调整单=" + lossDocNo
                                + (lossPendingApproval ? "（待审批）" : "（已落报损台账）") : "")
                        + (responsibleParty != null ? "；盘亏责任方=" + responsibleParty : ""));
        return new MerchantDoorStocktakeResult(deviceId, refId, results, pendingDocNo, pendingGainLines,
                autoApprovedGainLines, blockedExpiryGainLines, lossDocNo, lossPendingApproval,
                pendingLossLines);
    }

    /**
     * 凭证防串柜：柜机盘点凭证 URL 形如 .../devices/{deviceId}/stocktake-evidence/{fileId}，
     * URL 里的柜机与提交柜机不一致（A 柜照片满足 B 柜「必须拍照」）整单 409。
     * 非空但非该形态（外链/任意字符串）一律 400：上传链路产物固定为同源相对路径
     * （FileAttachmentService 拼 /api/v2/merchant/devices/...），放行非规范 URL 等于绕过
     * 「凭证必须属于当前柜机」。必须是无 scheme/无 host 的站内路径再锚定匹配：
     * 仅取 getPath() 会放行 https://evil/devices/{本柜}/stocktake-evidence/x 这类外链
     * （路径同形、host 是外站）。
     */
    private static void assertEvidenceBelongsToDevice(String deviceId, String evidenceUrl) {
        if (evidenceUrl == null || evidenceUrl.isBlank()) {
            return;
        }
        String path = null;
        try {
            java.net.URI uri = java.net.URI.create(evidenceUrl.trim());
            // 站内相对路径才认可：带 scheme/host（含 //evil/... 协议相对）一律非规范
            if (uri.getScheme() == null && uri.getHost() == null && uri.getRawAuthority() == null) {
                path = uri.getPath();
            }
        } catch (IllegalArgumentException ex) {
            path = null;
        }
        java.util.regex.Matcher m = path == null ? null : java.util.regex.Pattern
                .compile("^(?:/api/v2/merchant)?/devices/([^/]+)/stocktake-evidence/[^/]+$")
                .matcher(path);
        if (m == null || !m.matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "盘点凭证地址不合法，请在当前柜机重新拍照上传后再盘点");
        }
        String evidenceDeviceId = java.net.URLDecoder.decode(m.group(1),
                java.nio.charset.StandardCharsets.UTF_8);
        if (!deviceId.equals(evidenceDeviceId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "盘点凭证属于其他柜机，已拒绝提交，请在当前柜机重新拍照后再盘点");
        }
    }

    /**
     * 幂等预检：同键已落盘点事件 ⇒ 同一意图已处理（409 引导刷新核对，不重复调账）；
     * 异柜/异人/异明细复用同键同样 409，绝不回放或串记。并发双提由 V652 唯一索引兜底。
     */
    private void assertNoPriorStocktakeSubmission(String clientRequestNo, Long userId,
                                                  String deviceId, String payloadFingerprint) {
        com.aicabinet.trade.domain.DeviceOpsEvent prior = opsEventRepository.selectOne(
                Wrappers.<com.aicabinet.trade.domain.DeviceOpsEvent>lambdaQuery()
                        .eq(com.aicabinet.trade.domain.DeviceOpsEvent::getStocktakeClientRequestNo,
                                clientRequestNo)
                        .last("LIMIT 1"));
        if (prior == null) {
            return;
        }
        boolean sameSubmission = deviceId.equals(prior.getDeviceId())
                && userId != null && userId.equals(prior.getStocktakeOperatorId())
                && payloadFingerprint != null
                && payloadFingerprint.equals(prior.getStocktakePayloadFingerprint());
        throw new ResponseStatusException(HttpStatus.CONFLICT, sameSubmission
                ? "该盘点已提交，请刷新台账核对结果，不要重复提交"
                : "clientRequestNo 已被其他柜机/操作人/明细的盘点占用，请重新提交生成新盘点");
    }

    /**
     * 盘亏责任方归一与校验：取值集与商户小程序 RESPONSIBLE_PARTIES 逐字一致
     * （MERCHANT/SUPPLIER/LOGISTICS/NONE/UNDETERMINED）。空/空白 ⇒ null（旧版客户端
     * 未传，不在此强制盘亏必填——存量小程序不带此字段，强制会整单拒掉其盘亏提交，
     * 是否收紧待产品拍板）；非空非法值 ⇒ 400，绝不静默丢弃。
     */
    private static String normalizeResponsibleParty(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String value = raw.trim().toUpperCase(java.util.Locale.ROOT);
        switch (value) {
            case "MERCHANT", "SUPPLIER", "LOGISTICS", "NONE", "UNDETERMINED" -> {
                return value;
            }
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "盘亏责任方取值不合法：" + raw.trim());
        }
    }

    /** 明细指纹：柜机+操作人+逐行（SKU/实盘/台账快照/生产/到期）+凭证 URL+责任方，行序无关。 */
    private static String stocktakePayloadFingerprint(Long userId, String deviceId,
                                                      MerchantDoorStocktakeRequest request) {
        List<String> rows = new java.util.ArrayList<>();
        for (MerchantDoorStocktakeRequest.StocktakeLine line : request.lines()) {
            rows.add(String.valueOf(line.skuId()) + ':' + line.countedQuantity() + ':'
                    + line.expectedQuantity() + ':' + line.productionDate() + ':' + line.expiryDate());
        }
        java.util.Collections.sort(rows);
        // 责任方进指纹：同键异责任方 = 异意图，须 409 而非当同一提交放过。
        // 归一口径与落库一致（空归一为空串），避免传空白与未传算出两个指纹。
        String responsibleParty = normalizeResponsibleParty(request.responsibleParty());
        String material = deviceId + '|' + userId + '|' + String.join(";", rows) + '|'
                + (request.photoEvidenceUrl() == null ? "" : request.photoEvidenceUrl().trim())
                + '|' + (responsibleParty == null ? "" : responsibleParty);
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(material.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private com.aicabinet.trade.domain.DeviceOpsEvent newStocktakeEvent(
            String deviceId, String refId, List<MerchantDoorStocktakeResult.LineResult> results,
            List<MerchantDoorStocktakeResult.PendingGainLine> pendingGainLines,
            List<MerchantDoorStocktakeResult.GainLineResult> autoApprovedGainLines,
            List<MerchantDoorStocktakeResult.GainLineResult> blockedExpiryGainLines,
            List<MerchantDoorStocktakeResult.PendingLossLine> pendingLossLines,
            String lossDocNo, boolean lossPendingApproval,
            String evidenceUrl, Double latitude, Double longitude,
            String clientRequestNo, Long operatorId, String payloadFingerprint,
            String responsibleParty) {
        String location = latitude != null && longitude != null
                ? "；定位 %.6f,%.6f".formatted(latitude, longitude)
                : "";
        String appliedDiffs = results.stream()
                .map(r -> "%s %d→%d（%s%d）".formatted(r.skuId(), r.quantityBefore(), r.quantityAfter(),
                        r.delta() > 0 ? "+" : "", r.delta()))
                .collect(java.util.stream.Collectors.joining("；"));
        String pendingDiffs = pendingGainLines == null ? "" : pendingGainLines.stream()
                .map(r -> "%s %d→%d（盘盈+%d 待审批）".formatted(r.skuId(), r.quantityBefore(),
                        r.countedQuantity(), r.delta()))
                .collect(java.util.stream.Collectors.joining("；"));
        String autoDiffs = autoApprovedGainLines == null ? "" : autoApprovedGainLines.stream()
                .map(r -> "%s %d→%d（盘盈+%d 小额免审）".formatted(r.skuId(), r.quantityBefore(),
                        r.countedQuantity(), r.delta()))
                .collect(java.util.stream.Collectors.joining("；"));
        String blockedDiffs = blockedExpiryGainLines == null ? "" : blockedExpiryGainLines.stream()
                .map(r -> "%s %d→%d（盘盈+%d 待核保质期）".formatted(r.skuId(), r.quantityBefore(),
                        r.countedQuantity(), r.delta()))
                .collect(java.util.stream.Collectors.joining("；"));
        String pendingLossDiffs = pendingLossLines == null ? "" : pendingLossLines.stream()
                .map(r -> "%s %d→%d（盘亏%d 待审批）".formatted(r.skuId(), r.quantityBefore(),
                        r.countedQuantity(), Math.abs(r.delta())))
                .collect(java.util.stream.Collectors.joining("；"));
        String lossNote = lossDocNo == null ? "" : "；盘亏调整单=" + lossDocNo
                + (lossPendingApproval ? "（待审批）" : "（已落报损台账）");
        String diffs = java.util.stream.Stream.of(appliedDiffs, pendingDiffs, autoDiffs, blockedDiffs,
                        pendingLossDiffs)
                .filter(s -> s != null && !s.isBlank())
                .collect(java.util.stream.Collectors.joining("；"));
        com.aicabinet.trade.domain.DeviceOpsEvent e = new com.aicabinet.trade.domain.DeviceOpsEvent();
        e.setDeviceId(deviceId);
        e.setEventType("AISLE_AUDIT");
        e.setSeverity("INFO");
        e.setTitle("开门柜盘点 " + refId);
        // MA-516：凭证 URL 必须落进事件 detail —— 上传配额按「是否已被某次盘点引用」计，
        // 没有引用记录就分不清「历史凭证」与「只传不提交的孤儿」。
        e.setDetail(diffs
                + lossNote
                + (responsibleParty != null ? "；盘亏责任方=" + responsibleParty : "")
                + (evidenceUrl != null && !evidenceUrl.isBlank()
                        ? "；凭证=有（" + evidenceUrl.trim() + "）"
                        : "；凭证=无")
                + location);
        e.setCreatedAt(Instant.now());
        e.setStocktakeClientRequestNo(clientRequestNo);
        e.setStocktakeOperatorId(clientRequestNo == null ? null : operatorId);
        e.setStocktakePayloadFingerprint(payloadFingerprint);
        return e;
    }

    private MerchantDeviceSettingsDto doUpdateDeviceSettings(Long userId, String deviceId,
                                                           UpdateMerchantDeviceSettingsRequest request) {
        DeviceInfo device = deviceRepository.findByIdForUpdate(deviceId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.DEVICE_NOT_FOUND));

        // M8（外部82条）：温控是平台运营参数——设备指令白名单明示 SET_TEMP 不开放商户、
        // 前端目标温度入口已下线（2026-10-28 拍板），settings PATCH 不再落库/下发
        // targetTempC。M-8 修正：旧版小程序改名/改联系人时仍回传 targetTempC，
        // 整单拒绝会连带打断改名——改为忽略该字段、其余字段照常落库，响应以
        // tempCommandSent=false + message 明示未改温（不静默冒充已设置）。
        boolean tempIgnored = request.targetTempC() != null
                && !request.targetTempC().equals(device.getTargetTempC());
        applyDeviceSettingFields(device, request);
        deviceRepository.save(device);
        // R12-MA-169：显式清列——updateById 跳 null，清空后无法落库（M01 家族）。
        // 前端已改 `?? undefined` 确保键恒发（空串→`''`），后端归一(`''`)=null，
        // 但 updateById NOT_NULL 策略跳 null ⇒ 必须 lambdaUpdate().set(null) 真清列。
        // opsRemark 先行修复；告警联系人姓名/电话同款缺陷一并补齐（此前只 set null 到内存，
        // 响应看着已清、刷新即复活）。
        boolean clearOpsRemark = request.opsRemark() != null && device.getOpsRemark() == null;
        boolean clearAlertName = request.alertContactName() != null && device.getAlertContactName() == null;
        boolean clearAlertPhone = request.alertContactPhone() != null && device.getAlertContactPhone() == null;
        if (clearOpsRemark || clearAlertName || clearAlertPhone) {
            deviceRepository.update(null, Wrappers.<DeviceInfo>lambdaUpdate()
                    .eq(DeviceInfo::getDeviceId, deviceId)
                    .set(clearOpsRemark, DeviceInfo::getOpsRemark, null)
                    .set(clearAlertName, DeviceInfo::getAlertContactName, null)
                    .set(clearAlertPhone, DeviceInfo::getAlertContactPhone, null));
        }
        // M8：商户不再下发温控；带了异值 targetTempC 时明示忽略（旧版小程序兼容）
        TempCommandResult tempResult = tempIgnored
                ? new TempCommandResult(false, "目标温度为平台运营参数，本次未修改，请联系平台调整")
                : TempCommandResult.none();
        auditService.appendLog(userId, "MERCHANT_DEVICE_SETTINGS", "DEVICE", deviceId,
                "名称：" + device.getDeviceName());
        return toDeviceSettings(device, tempResult.sent(), tempResult.message());
    }

    private void applyDeviceSettingFields(DeviceInfo device, UpdateMerchantDeviceSettingsRequest request) {
        if (request.deviceName() != null && !request.deviceName().isBlank()) {
            device.setDeviceName(request.deviceName().trim());
        }
        if (request.alertContactName() != null) {
            device.setAlertContactName(AlertContactSupport.normalizeName(request.alertContactName()));
        }
        if (request.alertContactPhone() != null) {
            // 非空电话须过格式校验（与运营 PATCH 同口径）；空串归一 null 表示清除
            device.setAlertContactPhone(AlertContactSupport.normalizePhone(request.alertContactPhone()));
        }
        // M8：targetTempC 为平台运营参数，此处不落库（入口忽略并在响应明示）。
        if (request.opsRemark() != null) {
            device.setOpsRemark(blankToNull(request.opsRemark()));
        }
    }

    private record TempCommandResult(Boolean sent, String message) {
        static TempCommandResult none() {
            return new TempCommandResult(null, null);
        }
    }

    @Transactional(readOnly = true)
    public List<DeviceTemperatureReadingDto> getTemperatureHistory(Long userId, String deviceId, int hours) {
        permissionService.requirePermission(userId, "merchant:temp:history");
        merchantPortalGuard.requireAccess(userId);
        merchantFeaturePackService.requireDevicePack(userId, deviceId, MerchantFeaturePacks.FIELD);
        int clampedHours = Math.min(Math.max(hours, 1), 168);
        Instant since = Instant.now().minus(clampedHours, ChronoUnit.HOURS);
        // 按小时放大上限，硬顶 5000，避免长窗口 + 高频上报拖垮接口
        int pointLimit = Math.min(5000, Math.max(DeviceTemperatureReadingMapper.DEFAULT_HISTORY_LIMIT, clampedHours * 30));
        return temperatureReadingRepository.findByDeviceIdSince(deviceId, since, pointLimit).stream()
                .map(r -> new DeviceTemperatureReadingDto(r.getDeviceId(), r.getTempC(), r.getReportedAt()))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<MerchantDeviceReportDto> deviceReports(Long userId) {
        return deviceReports(userId, null);
    }

    @Transactional(readOnly = true)
    public List<MerchantDeviceReportDto> deviceReports(Long userId, String merchantId) {
        permissionService.requirePermission(userId, "merchant:reports:view");
        merchantPortalGuard.requireAccess(userId);
        Instant todayStart = LocalDate.now(ZoneId.systemDefault())
                .atStartOfDay(ZoneId.systemDefault()).toInstant();
        Map<String, ShoppingSession> activeByDevice = sessionRepository.findByStateIn(ACTIVE_STATES, 2000).stream()
                .collect(Collectors.toMap(ShoppingSession::getDeviceId, s -> s, (a, b) -> a, java.util.HashMap::new));

        String wantedMerchant = merchantId == null || merchantId.isBlank() ? null : merchantId.trim();
        return merchantFeaturePackService.allowedDevicesForPack(userId, MerchantFeaturePacks.BIZ).stream()
                .filter(d -> wantedMerchant == null || wantedMerchant.equals(d.getMerchantId()))
                .map(d -> {
                    String id = d.getDeviceId();
                    long orderTotal = orderRepository.countByDeviceId(id);
                    long revenueTotal = orderRepository.sumAmountByDeviceId(id);
                    long orderToday = orderRepository.countByDeviceIdAndCreatedAtAfter(id, todayStart);
                    long revenueToday = orderRepository.sumAmountByDeviceIdSince(id, todayStart);
                    return new MerchantDeviceReportDto(
                            id,
                            DeviceNameSupport.resolve(id, d.getDeviceName()),
                            d.getOnlineStatus(),
                            orderTotal,
                            revenueTotal,
                            orderToday,
                            revenueToday,
                            sessionRepository.countByDeviceId(id),
                            activeByDevice.containsKey(id) ? 1 : 0,
                            orderToday > 0 ? revenueToday / orderToday : 0,
                            orderTotal > 0 ? revenueTotal / orderTotal : 0,
                            d.getRouteCode(),
                            d.getAddress(),
                            d.salesLockedEnabled(),
                            d.getSalesLockReason(),
                            d.getCurrentTempC(),
                            d.getFirmwareVersion()
                    );
                })
                .toList();
    }

    @Transactional(readOnly = true)
    public byte[] exportDeviceReportsCsv(Long userId) {
        return exportDeviceReportsCsv(userId, null);
    }

    @Transactional(readOnly = true)
    public byte[] exportDeviceReportsCsv(Long userId, String merchantId) {
        permissionService.requirePermission(userId, "merchant:reports:export");
        merchantPortalGuard.requireAccess(userId);
        // 第六轮路C 对账中文化：中文表头、柜名在前、金额元+分、枚举中文、合计行
        StringBuilder sb = new StringBuilder(
                "货柜名称,货柜编号,在线状态,线路编码,地址,是否锁机,锁机原因,当前温度(℃),固件版本,累计订单数,累计营收(元),累计营收(分),累计客单价(元),累计客单价(分),今日订单数,今日营收(元),今日营收(分),今日客单价(元),今日客单价(分),累计会话数,进行中会话数\n");
        long orderTotal = 0, revenueTotal = 0, orderToday = 0, revenueToday = 0;
        for (MerchantDeviceReportDto r : deviceReports(userId, merchantId)) {
            orderTotal += r.orderTotal();
            revenueTotal += r.revenueTotalCents();
            orderToday += r.orderToday();
            revenueToday += r.revenueTodayCents();
            sb.append(csvText(r.deviceName() == null || r.deviceName().isBlank()
                            ? r.deviceId() : r.deviceName())).append(',')
                    .append(csv(r.deviceId())).append(',')
                    .append(csv(onlineStatusLabel(r.onlineStatus()))).append(',')
                    .append(csv(r.routeCode())).append(',')
                    .append(csvText(r.address())).append(',')
                    .append(r.salesLocked() ? "是" : "否").append(',')
                    .append(csvText(DeviceSalesLockService.displayLockReason(r.salesLockReason()))).append(',')
                    .append(r.currentTempC() == null ? "" : r.currentTempC()).append(',')
                    .append(csv(r.firmwareVersion())).append(',')
                    .append(r.orderTotal());
            appendYuanCents(sb, r.revenueTotalCents());
            appendYuanCents(sb, r.avgOrderValueTotalCents());
            sb.append(',').append(r.orderToday());
            appendYuanCents(sb, r.revenueTodayCents());
            appendYuanCents(sb, r.avgOrderValueTodayCents());
            sb.append(',').append(r.sessionTotal())
                    .append(',').append(r.sessionActive()).append('\n');
        }
        sb.append("合计,,,,,,,,,").append(orderTotal);
        appendYuanCents(sb, revenueTotal);
        sb.append(",,").append(',').append(orderToday);
        appendYuanCents(sb, revenueToday);
        sb.append(",,,,\n");
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private List<MerchantDeviceDto> buildDeviceDtos(List<DeviceInfo> devices) {
        // 「补货中」只认已签到的任务：挂着没签到的 IN_PROGRESS（出库明细生成即置位）不该占住柜机状态位。
        // 取数走 findRestockingNowTasks()（判据下推 SQL），**不要**改回「取最早 500 条再内存过滤」——
        // 没签到的脏行不回自愈，攒够 500 条后新签到的任务会被 LIMIT 挤出窗口，「补货中」永远不亮（B13）。
        Set<String> replenishing = replenishmentTaskRepository.findRestockingNowTasks().stream()
                .filter(ReplenishmentTask::isRestockingNow)
                .map(ReplenishmentTask::getDeviceId)
                .collect(Collectors.toSet());
        Map<String, ShoppingSession> activeByDevice = sessionRepository.findByStateIn(ACTIVE_STATES, 2000).stream()
                .collect(Collectors.toMap(ShoppingSession::getDeviceId, s -> s, (a, b) -> a.getCreatedAt().isAfter(b.getCreatedAt()) ? a : b
                , java.util.HashMap::new));
        Map<String, String> merchantNames = merchantRepository.findAll().stream()
                .collect(Collectors.toMap(Merchant::getMerchantId, m -> com.aicabinet.trade.support.MerchantNameSupport.resolve(
                                m.getMerchantId(), m.getMerchantName()),
                        (a, b) -> a, java.util.HashMap::new));
        Map<String, DeviceSlotService.SkuStockCounts> stockByDevice = devices.stream()
                .collect(Collectors.toMap(DeviceInfo::getDeviceId, d -> deviceSlotService.countSkuStock(d.getDeviceId()),
                        (a, b) -> a, java.util.HashMap::new));

        return devices.stream()
                .map(d -> toDeviceDto(
                        d,
                        activeByDevice.get(d.getDeviceId()),
                        replenishing.contains(d.getDeviceId()),
                        merchantNames,
                        stockByDevice.getOrDefault(d.getDeviceId(), DeviceSlotService.SkuStockCounts.EMPTY)))
                .toList();
    }

    private MerchantDto toMerchantDto(Merchant m, long deviceCount) {
        return new MerchantDto(
                m.getMerchantId(), m.getMerchantName(), m.getContactPhone(),
                m.getAlertContactName(), m.getAlertContactPhone(),
                m.getPlatformRateBps(), m.getWechatReceiverId(), m.getStatus(),
                m.getRemark(), deviceCount,
                m.isAllowMerchantPricingEdit(),
                m.isPackFieldEnabled(), m.isPackBizEnabled(), m.isPackTeamEnabled(),
                m.getParentMerchantId(),
                m.getLegalPerson(), m.getBusinessLicenseUrl(),
                m.getCreatedAt(), m.getUpdatedAt(),
                m.getContactName()
        );
    }

    private MerchantDeviceDto toDeviceDto(DeviceInfo d, ShoppingSession active,
                                       boolean replenishmentInProgress,
                                       Map<String, String> merchantNames,
                                       DeviceSlotService.SkuStockCounts stock) {
        DeviceSlotService.SkuStockCounts counts =
                stock != null ? stock : DeviceSlotService.SkuStockCounts.EMPTY;
        return new MerchantDeviceDto(
                d.getDeviceId(), DeviceNameSupport.resolve(d.getDeviceId(), d.getDeviceName()), d.getDeviceType(), d.getOnlineStatus(),
                d.getMerchantId(),
                d.getMerchantId() != null ? merchantNames.get(d.getMerchantId()) : null,
                active != null ? active.getSessionId() : null,
                active != null ? active.getState().name() : null,
                d.getUpdatedAt(), replenishmentInProgress,
                d.salesLockedEnabled(),
                d.getAddress(),
                d.getRouteCode(),
                d.getCurrentTempC(),
                d.getTargetTempC(),
                d.getLifecycleStatus(),
                counts.lowStockSkuCount(),
                counts.oosSkuCount(),
                d.getSalesLockReason(),
                d.getLatitude(),
                d.getLongitude(),
                d.getFirmwareVersion(),
                counts.fillRatePct(),
                counts.lastCheckAt(),
                counts.lastRestockAt()
        );
    }

    private MerchantDeviceSettingsDto toDeviceSettings(DeviceInfo d) {
        return toDeviceSettings(d, null, null);
    }

    private MerchantDeviceSettingsDto toDeviceSettings(DeviceInfo d, Boolean tempCommandSent, String tempCommandMessage) {
        return new MerchantDeviceSettingsDto(
                d.getDeviceId(), DeviceNameSupport.resolve(d.getDeviceId(), d.getDeviceName()), d.getDeviceType(), d.getOnlineStatus(),
                d.getAddress(), d.getAlertContactName(), d.getAlertContactPhone(),
                d.getTargetTempC(), d.getCurrentTempC(), d.getTempReportedAt(),
                isTempOutOfRange(d), d.getOpsRemark(), tempCommandSent, tempCommandMessage,
                d.salesLockedEnabled(),
                d.getRouteCode(),
                d.getLifecycleStatus(),
                d.getSalesLockReason(),
                d.getLatitude(),
                d.getLongitude(),
                d.getFirmwareVersion(),
                // MA-515：可解标记单源 —— 与商户端停售/恢复售卖的 409 闸同一判据
                DeviceSalesLockService.isMerchantOwnedLockReason(d.getSalesLockReason())
        );
    }

    static boolean isTempOutOfRange(DeviceInfo d) {
        if (d.getTargetTempC() == null || d.getCurrentTempC() == null) {
            return false;
        }
        return Math.abs(d.getCurrentTempC() - d.getTargetTempC()) > 3;
    }

    private <T> T runWithDeviceSettingsLock(String deviceId, Supplier<T> action) {
        String lockKey = DeviceAssetService.deviceAssetLockKey(deviceId);
        if (!distributedLockService.tryLock(lockKey, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "设备设置处理中，请稍后重试");
        }
        try {
            return action.get();
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            distributedLockService.unlock(lockKey);
        }
    }

    private static String blankToNull(String s) {
        if (s == null || s.isBlank()) return null;
        return s.trim();
    }

    private static void appendYuanCents(StringBuilder sb, long cents) {
        sb.append(',').append(com.aicabinet.trade.service.support.ReconciliationCsv.yuan(cents))
                .append(',').append(cents);
    }

    private static String onlineStatusLabel(String status) {
        if (status == null || status.isBlank()) {
            return "未知";
        }
        return switch (status.trim().toUpperCase()) {
            case "ONLINE" -> "在线";
            case "OFFLINE" -> "离线";
            default -> status.trim();
        };
    }

    private static String csv(String value) {
        // S3：统一走 CsvCells（原实现已有公式中和，补齐 \t\r 前缀覆盖）
        return com.aicabinet.trade.support.CsvCells.escape(value);
    }

    /** 自由文本列（柜机名/地址/锁机原因）：嵌入 PII 脱敏后再转义。 */
    private static String csvText(String value) {
        return com.aicabinet.trade.support.CsvCells.escapeFreeText(value);
    }

    /** 旧 gather/status 退场后的绑定态读面：仅返回 bound（采集锁已无生产者，恒 false）。 */
    public MerchantGatherStatusDto jiangyiBindingStatus(Long userId, String deviceId) {
        merchantPortalGuard.requireAccess(userId);
        // M9 同类：绑定态此前不验柜机范围，任意商户可探测任意 deviceId 是否将邑柜。
        merchantFeaturePackService.requireDevicePack(userId, deviceId, MerchantFeaturePacks.FIELD);
        return new MerchantGatherStatusDto(jiangyiDeviceDirectory.isJiangyi(deviceId), false);
    }

    /**
     * M9（外部82条）：将邑商品采集（查状态/传图/提交）归属门。此前三入口只验权限码、
     * 不验归属：任意商户可按任意条码探测采集状态，且 §7.5 首次查询有建采集任务的
     * 厂商侧写副作用。采集是为自家将邑柜备商品——要求账号 FIELD 范围内至少有一台
     * 将邑开门柜；无将邑柜的商户一律 403（新商品未入柜的合法采集不受影响）。
     */
    @Transactional(readOnly = true)
    public void requireJiangyiCaptureAccess(Long userId) {
        merchantPortalGuard.requireAccess(userId);
        boolean hasJiangyiDevice = merchantFeaturePackService
                .allowedDevicesForPack(userId, MerchantFeaturePacks.FIELD).stream()
                .anyMatch(d -> jiangyiDeviceDirectory.isJiangyi(d.getDeviceId()));
        if (!hasJiangyiDevice) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "当前账号范围内没有将邑开门柜，不能使用商品采集");
        }
    }
}
