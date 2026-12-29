package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.common.dto.JiangyiBindingViewDto;
import com.aicabinet.common.dto.JiangyiClassMappingDto;
import com.aicabinet.common.dto.JiangyiDeviceDto;
import com.aicabinet.common.dto.PromotionSkuOptionDto;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.domain.DeviceFaultOrder;
import com.aicabinet.trade.domain.JiangyiClassMapping;
import com.aicabinet.trade.domain.JiangyiDevice;
import com.aicabinet.trade.domain.JiangyiModelDeployment;
import com.aicabinet.trade.service.AdminAuditService;
import com.aicabinet.trade.service.PromotionSkuOptionService;
import com.aicabinet.trade.service.JiangyiClassMappingService;
import com.aicabinet.trade.service.DeviceFaultOrderService;
import com.aicabinet.trade.service.JiangyiDeviceOpsService;
import com.aicabinet.trade.service.JiangyiFlowSummaryService;
import com.aicabinet.trade.service.JiangyiMappingReviewService;
import com.aicabinet.trade.service.JiangyiModelSyncService;
import com.aicabinet.trade.service.JiangyiOnboardingService;
import com.aicabinet.trade.service.JiangyiOrderVideoService;
import com.aicabinet.trade.service.JiangyiCabinetCaptureService;
import com.aicabinet.trade.service.JiangyiMultiShelfService;
import com.aicabinet.trade.service.JiangyiRestockService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 将邑接入运营后台接口（CB-022 收尾）：把此前只能手工 SQL 的登记/绑定/映射升级为
 * 设备详情页「将邑接入」卡片可直接操作。
 *
 * <p>能力面与 {@link JiangyiInternalController} 的入驻/映射面同源（同一批 service），
 * 区别只在入口：本控制器面向运营人员（RBAC + 审计），internal 面向 jiangyi-gateway
 * （INTERNAL_API_KEY）。库存不在此处——device_sku_inventory 已有运营货道管理
 * （OpsReplenishmentController），将邑柜直接复用。</p>
 *
 * <p>权限复用柜机既有权限位（ops:device:list 读 / ops:device:edit 写），
 * 不新增 RBAC 种子——将邑接入是柜机运维能力的一部分，不是独立角色面。</p>
 */
@RestController
@RequestMapping("/api/v2/ops/admin")
public class AdminJiangyiController {

    private final JiangyiOnboardingService jiangyiOnboardingService;
    private final JiangyiClassMappingService jiangyiClassMappingService;
    private final JiangyiModelSyncService jiangyiModelSyncService;
    private final JiangyiOrderVideoService jiangyiOrderVideoService;
    private final JiangyiDeviceOpsService jiangyiDeviceOpsService;
    private final JiangyiMappingReviewService jiangyiMappingReviewService;
    private final JiangyiFlowSummaryService jiangyiFlowSummaryService;
    private final DeviceFaultOrderService deviceFaultOrderService;
    private final JiangyiRestockService jiangyiRestockService;
    private final JiangyiCabinetCaptureService jiangyiCabinetCaptureService;
    private final JiangyiMultiShelfService jiangyiMultiShelfService;
    private final AdminAuditService auditService;
    private final PromotionSkuOptionService skuOptionService;

    public AdminJiangyiController(JiangyiOnboardingService jiangyiOnboardingService,
                                  JiangyiClassMappingService jiangyiClassMappingService,
                                  JiangyiModelSyncService jiangyiModelSyncService,
                                  JiangyiOrderVideoService jiangyiOrderVideoService,
                                  JiangyiDeviceOpsService jiangyiDeviceOpsService,
                                  JiangyiMappingReviewService jiangyiMappingReviewService,
                                  JiangyiFlowSummaryService jiangyiFlowSummaryService,
                                  DeviceFaultOrderService deviceFaultOrderService,
                                  JiangyiRestockService jiangyiRestockService,
                                  JiangyiCabinetCaptureService jiangyiCabinetCaptureService,
                                  JiangyiMultiShelfService jiangyiMultiShelfService,
                                  AdminAuditService auditService,
                                  PromotionSkuOptionService skuOptionService) {
        this.jiangyiOnboardingService = jiangyiOnboardingService;
        this.jiangyiClassMappingService = jiangyiClassMappingService;
        this.jiangyiModelSyncService = jiangyiModelSyncService;
        this.jiangyiOrderVideoService = jiangyiOrderVideoService;
        this.jiangyiDeviceOpsService = jiangyiDeviceOpsService;
        this.jiangyiMappingReviewService = jiangyiMappingReviewService;
        this.jiangyiFlowSummaryService = jiangyiFlowSummaryService;
        this.deviceFaultOrderService = deviceFaultOrderService;
        this.jiangyiRestockService = jiangyiRestockService;
        this.jiangyiCabinetCaptureService = jiangyiCabinetCaptureService;
        this.jiangyiMultiShelfService = jiangyiMultiShelfService;
        this.auditService = auditService;
        this.skuOptionService = skuOptionService;
    }

    /**
     * 视频复核：按订单查全部分片（serial 升序；video_urls 空串=该片生成/上传失败）。
     *
     * <p>🔴 参数 {@code orderNo} 传的是<b>将邑上报的订单编号</b>，它等于我方 {@code sessionId}
     * （网关枢纽约定，V16 §4.3.2.7「商户服务器生成、需唯一」）——所以订单管理侧拿到
     * sessionId 就能直接查，不需要额外映射表。</p>
     *
     * <p>🔴 DC-11（2026-10-19 拍板）：本端点对 {@code ops:device:list} 持有者回<b>脱敏行</b>
     * （对象键 videoUrls 不出网，只回片数统计）；看视频走 {@code ops:device:video} 的
     * play-url 端点（CB-029 授权分离在此闭环）。</p>
     */
    /**
     * 识别映射挂接 SKU 下拉（精简字段）：原先取商品管理端点 /skus（要 ops:sku:list 等），
     * 只有柜机权限（ops:device:list/edit）的角色打开识别映射页下拉必 403、挂不了 SKU。
     * 与营销选品同口径：本域权限 + 只回 skuId/skuName/priceCents/status，不外露采购成本。
     */
    @RequiresPermissions("ops:device:list")
    @GetMapping("/jiangyi/sku-options")
    public ApiResponse<List<PromotionSkuOptionDto>> skuOptions(HttpServletRequest request) {
        return ApiResponse.ok(skuOptionService.listOptions());
    }

    @RequiresPermissions("ops:device:list")
    @GetMapping("/jiangyi/order-videos/by-order")
    public ApiResponse<List<JiangyiOrderVideoService.VideoListItem>> orderVideosByOrder(
            HttpServletRequest request, @RequestParam("orderNo") String orderNo) {
        // R23X-01：脱敏只挡对象键，不挡「这一单属于谁」——逐行柜机仍要过数据范围。
        return ApiResponse.ok(jiangyiOrderVideoService.listByOrderRedacted(orderNo, operatorId(request)));
    }

    /** 视频复核：按补货任务查（收尾E 入口，补货视频 orderNo=补货会话 id）。DC-11：统一脱敏行。 */
    @RequiresPermissions("ops:device:video")
    @GetMapping("/jiangyi/order-videos/by-task/{taskId}")
    public ApiResponse<List<JiangyiOrderVideoService.VideoListItem>> orderVideosByTask(
            HttpServletRequest request, @PathVariable("taskId") long taskId) {
        return ApiResponse.ok(jiangyiOrderVideoService.listByTaskRedacted(taskId, operatorId(request)));
    }

    /** 视频复核：按设备查最近上报（设备详情「将邑接入」卡片入口）。DC-11：统一脱敏行。 */
    @RequiresPermissions("ops:device:list")
    @GetMapping("/jiangyi/order-videos/by-device")
    public ApiResponse<List<JiangyiOrderVideoService.VideoListItem>> orderVideosByDevice(
            HttpServletRequest request,
            @RequestParam("deviceId") String deviceId,
            @RequestParam(value = "limit", defaultValue = "20") int limit) {
        return ApiResponse.ok(jiangyiOrderVideoService.listRecentByDeviceRedacted(
                deviceId, limit, operatorId(request)));
    }

    /**
     * 视频复核：取该条上报的可播放地址（CB-029 读路径）。
     *
     * <p>🔴 <b>独立权限点</b> {@code ops:device:video}，刻意不复用 {@code ops:device:list}：
     * 行业团标《智能柜用户交易视频隐私保护规范》把交易视频单列为受约束对象，
     * 查看交易视频应与「看设备列表」分开授权（默认只给超级管理员与运营人员）。</p>
     */
    @RequiresPermissions("ops:device:video")
    @GetMapping("/jiangyi/order-videos/{id}/play-url")
    public ApiResponse<JiangyiOrderVideoService.PlayUrlView> orderVideoPlayUrl(
            HttpServletRequest request, @PathVariable("id") long id) {
        return ApiResponse.ok(jiangyiOrderVideoService.playUrls(id, operatorId(request)));
    }

    /**
     * 按单拉取柜内视频（V16 §4.3.2.11，方案 A 按需拉取）：orderNo=我方 sessionId。
     * 正常单视频默认只留柜内（isAutoUploadVideo=false 拍板不变），运营在此按需下发
     * 拉取指令 → 设备查 /sdcard/{单号}-*.mp4，有则传 OSS 回调入库，无则 WS 上报「无文件」。
     * 与查看视频同为 ops:device:video 授权；柜机需在线，无同步回执，稍后刷新视频列表看结果。
     */
    @RequiresPermissions("ops:device:video")
    @PostMapping("/jiangyi/order-videos/pull")
    public ApiResponse<Void> pullOrderVideo(HttpServletRequest request,
                                            @Valid @RequestBody PullVideoRequest body) {
        jiangyiDeviceOpsService.pullOrderVideo(operatorId(request), body.orderNo().trim());
        return ApiResponse.ok(null);
    }

    /** 绑定视图：binding=null = 未登记（前台展示「未接入」态 + 登记表单）。 */
    @RequiresPermissions("ops:device:list")
    @GetMapping("/devices/{deviceId}/jiangyi")
    public ApiResponse<JiangyiBindingViewDto> view(@PathVariable("deviceId") String deviceId) {
        JiangyiDevice device = jiangyiOnboardingService.findByDeviceId(deviceId);
        List<JiangyiClassMappingDto> mappings = jiangyiClassMappingService.listByDevice(deviceId)
                .stream().map(AdminJiangyiController::toDto).toList();
        return ApiResponse.ok(new JiangyiBindingViewDto(
                device == null ? null : toDto(device), mappings));
    }

    /** 登记：登记 jiangyi_device（status=UNBOUND），幂等按 SN 判存；柜机档案必须已存在。 */
    @RequiresPermissions("ops:device:edit")
    @PostMapping("/devices/{deviceId}/jiangyi/register")
    public ApiResponse<JiangyiDeviceDto> register(HttpServletRequest request,
                                                  @PathVariable("deviceId") String deviceId,
                                                  @Valid @RequestBody RegisterRequest body) {
        JiangyiDeviceDto dto = toDto(jiangyiOnboardingService.registerForDevice(
                deviceId, body.deviceSn().trim(), blankToNull(body.modelName())));
        auditService.appendLog(operatorId(request), "JIANGYI_DEVICE_REGISTER", "JIANGYI_DEVICE",
                deviceId, "sn=" + body.deviceSn().trim());
        return ApiResponse.ok(dto);
    }

    /**
     * 绑定：调将邑 setDomain 把设备指向我方 → 落 identifier → status=BOUND。
     * 需要部署侧已配置 JIANGYI_TENANT_ID/JIANGYI_SECRET，未配置时服务层报错前台提示。
     */
    @RequiresPermissions("ops:device:edit")
    @PostMapping("/devices/{deviceId}/jiangyi/bind")
    public ApiResponse<JiangyiDeviceDto> bind(HttpServletRequest request,
                                              @PathVariable("deviceId") String deviceId,
                                              @Valid @RequestBody BindRequest body) {
        JiangyiDeviceDto dto = toDto(jiangyiOnboardingService.bindForDevice(
                operatorId(request), deviceId, body.domain().trim(), blankToNull(body.socketUrl())));
        // S9 P2：设备绑定改变厂商云路由，成功路径留痕
        auditService.appendLog(operatorId(request), "JIANGYI_DEVICE_BIND", "JIANGYI_DEVICE",
                deviceId, "domain=" + body.domain().trim());
        return ApiResponse.ok(dto);
    }

    /**
     * 租户级 setDomain（2026-10-20，系统参数设置「将邑接入」区块）。
     *
     * <p><b>作用域是租户不是设备</b>：/platform/tenant/setDomain 一次覆盖租户下全部柜子，
     * 与 {@code /devices/{id}/jiangyi/bind} 调的是同一个厂商接口；本端点存在的理由是
     * BOUND 设备的卡片不显示接入表单（v-if=UNBOUND），且全局配置不该埋在单设备页。
     * socketUrl 留空按 domain 自动推导（wss://host/websocket/device/）。</p>
     *
     * <p>⚠️ 对厂商云共享状态的写：租户下所有设备的上报/WS 目标都会随之切换。</p>
     *
     * <p>🔴 MA-315（2026-11-17）：功能码 {@code ops:device:edit} 域受限运营也有（V8/V118），而本端点
     * 路径里没有 {@code {deviceId}} ⇒ {@code OpsDeviceScopeInterceptor} 拦不到。数据范围判定下沉到
     * {@code JiangyiOnboardingService#setTenantDomain}：只允许平台全局账号，其余 403。</p>
     */
    @RequiresPermissions("ops:device:edit")
    @PostMapping("/jiangyi/tenant-domain")
    public ApiResponse<JiangyiOnboardingService.TenantDomainView> setTenantDomain(
            HttpServletRequest request,
            @Valid @RequestBody TenantDomainRequest body) {
        return ApiResponse.ok(jiangyiOnboardingService.setTenantDomain(
                (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID),
                body.domain().trim(), blankToNull(body.socketUrl())));
    }

    /** 退役：拒绝一切后续路由与上报（gateway 校验 status）。 */
    @RequiresPermissions("ops:device:edit")
    @PostMapping("/devices/{deviceId}/jiangyi/retire")
    public ApiResponse<JiangyiDeviceDto> retire(HttpServletRequest request,
                                                @PathVariable("deviceId") String deviceId) {
        return ApiResponse.ok(toDto(jiangyiOnboardingService.retire(
                (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID), deviceId)));
    }

    /** 修改 SN（仅 UNBOUND）：登记抄错的纠正入口；SN 全局唯一，BOUND 须退役重登记。 */
    @RequiresPermissions("ops:device:edit")
    @PostMapping("/devices/{deviceId}/jiangyi/update-sn")
    public ApiResponse<JiangyiDeviceDto> updateSn(HttpServletRequest request,
                                                  @PathVariable("deviceId") String deviceId,
                                                  @Valid @RequestBody UpdateSnRequest body) {
        JiangyiDeviceDto dto = toDto(jiangyiOnboardingService.updateDeviceSn(deviceId, body.deviceSn()));
        auditService.appendLog(operatorId(request), "JIANGYI_DEVICE_UPDATE_SN", "JIANGYI_DEVICE",
                deviceId, "sn=" + body.deviceSn());
        return ApiResponse.ok(dto);
    }

    /**
     * 登记工控机机型（将邑原值 "76"/"88"）：模型预生成/下发按与厂商值字符串相等校验，
     * 未登记时 model-sync 与 model-push 均拒绝。
     */
    @RequiresPermissions("ops:device:edit")
    @PutMapping("/devices/{deviceId}/jiangyi/industrial-control-model")
    public ApiResponse<JiangyiDeviceDto> updateIndustrialControlModel(
            HttpServletRequest request,
            @PathVariable("deviceId") String deviceId,
            @Valid @RequestBody IndustrialControlModelRequest body) {
        JiangyiDeviceDto dto = toDto(jiangyiOnboardingService.setIndustrialControlModel(
                deviceId, body.industrialControlModel()));
        auditService.appendLog(operatorId(request), "JIANGYI_DEVICE_MODEL_UPDATE", "JIANGYI_DEVICE",
                deviceId, "model=" + body.industrialControlModel());
        return ApiResponse.ok(dto);
    }

    /** 将邑侧激活（V16 §5.4.10 confirmActivate）：出厂未入库设备用铭牌设备号入库。 */
    @RequiresPermissions("ops:device:edit")
    @PostMapping("/devices/{deviceId}/jiangyi/confirm-activate")
    public ApiResponse<JiangyiDeviceDto> confirmActivate(HttpServletRequest request,
                                                         @PathVariable("deviceId") String deviceId,
                                                         @Valid @RequestBody ConfirmActivateRequest body) {
        JiangyiDeviceDto dto = toDto(jiangyiOnboardingService.activateAtJiangyi(
                deviceId, blankToNull(body.identifier()), body.deviceName(),
                body.deviceAddress(), Boolean.TRUE.equals(body.screen())));
        // S9 P2：厂商侧激活（铭牌设备号入库）留痕
        auditService.appendLog(operatorId(request), "JIANGYI_DEVICE_CONFIRM_ACTIVATE", "JIANGYI_DEVICE",
                deviceId, "identifier=" + blankToNull(body.identifier()));
        return ApiResponse.ok(dto);
    }

    /**
     * 激活：允许该设备凭 SN 领取 token（审计 A1/P0-3 激活制，2026-10-15 拍板）。
     * SN 为出厂可枚举标识，绑定≠在场——设备到场通电前由运营逐台激活（预授权）。
     */
    @RequiresPermissions("ops:device:edit")
    @PostMapping("/devices/{deviceId}/jiangyi/activate")
    public ApiResponse<JiangyiDeviceDto> activate(HttpServletRequest request,
                                                  @PathVariable("deviceId") String deviceId) {
        JiangyiDeviceDto dto = toDto(jiangyiOnboardingService.setDeviceAuthEnabled(deviceId, true));
        // S9 P2：激活=允许设备凭 SN 领取 token，属于发放闸门，必须留痕
        auditService.appendLog(operatorId(request), "JIANGYI_DEVICE_ACTIVATE", "JIANGYI_DEVICE",
                deviceId, "authEnabled=true");
        return ApiResponse.ok(dto);
    }

    /** 停用：关闭开关并同步吊销存量 token（token_version+1，已发 token 即刻失效）。 */
    @RequiresPermissions("ops:device:edit")
    @PostMapping("/devices/{deviceId}/jiangyi/deactivate")
    public ApiResponse<JiangyiDeviceDto> deactivate(HttpServletRequest request,
                                                    @PathVariable("deviceId") String deviceId) {
        JiangyiDeviceDto dto = toDto(jiangyiOnboardingService.setDeviceAuthEnabled(deviceId, false));
        // S9 P2：停用同时吊销存量 token，必须留痕
        auditService.appendLog(operatorId(request), "JIANGYI_DEVICE_DEACTIVATE", "JIANGYI_DEVICE",
                deviceId, "authEnabled=false tokenRevoked");
        return ApiResponse.ok(dto);
    }

    /** 幂等 upsert 映射（识别换算 SKU 的唯一依据；未命中即结算 fail-closed 转 DISPUTED）。 */
    @RequiresPermissions("ops:device:edit")
    @PutMapping("/devices/{deviceId}/jiangyi/class-mappings/{classId}")
    public ApiResponse<JiangyiClassMappingDto> upsertMapping(
            HttpServletRequest request,
            @PathVariable("deviceId") String deviceId,
            @PathVariable("classId") Integer classId,
            @Valid @RequestBody MappingUpsertRequest body) {
        JiangyiClassMapping mapping = new JiangyiClassMapping();
        mapping.setDeviceId(deviceId);
        mapping.setClassId(classId);
        mapping.setModelName(blankToNull(body.modelName()));
        mapping.setTextName(blankToNull(body.textName()));
        mapping.setSkuId(blankToNull(body.skuId()));
        mapping.setStatus(Boolean.TRUE.equals(body.active()) ? "ACTIVE" : "DISABLED");
        mapping.setSource("MANUAL");
        return ApiResponse.ok(toDto(jiangyiClassMappingService.upsert(operatorId(request), mapping)));
    }

    /** 启停（停用即时生效：下次识别解析即 fail-closed）。 */
    @RequiresPermissions("ops:device:edit")
    @PostMapping("/devices/{deviceId}/jiangyi/class-mappings/{classId}/status")
    public ApiResponse<Integer> setMappingStatus(HttpServletRequest request,
                                                 @PathVariable("deviceId") String deviceId,
                                                 @PathVariable("classId") Integer classId,
                                                 @Valid @RequestBody MappingStatusRequest body) {
        return ApiResponse.ok(jiangyiClassMappingService.setStatus(
                operatorId(request), deviceId, classId, Boolean.TRUE.equals(body.active())));
    }

    // ---------- 设备控制面（V363，图2 对照，2026-10-15） ----------

    /** 音量设置（§4.3.2.16/17）：switchOn/volume 至少一项，volume 0=大/1=中/2=小。 */
    @RequiresPermissions("ops:device:edit")
    @PutMapping("/devices/{deviceId}/jiangyi/sound")
    public ApiResponse<Void> setSound(HttpServletRequest request,
                                      @PathVariable("deviceId") String deviceId,
                                      @Valid @RequestBody SoundRequest body) {
        jiangyiDeviceOpsService.setSound(operatorId(request), deviceId, body.switchOn(), body.volume());
        return ApiResponse.ok(null);
    }

    /** 实时拉取设备信息（§4.3.2.13）：回执异步落库，随后 GET signal 可读。 */
    @RequiresPermissions("ops:device:edit")
    @PostMapping("/devices/{deviceId}/jiangyi/device-info")
    public ApiResponse<Void> requestDeviceInfo(HttpServletRequest request,
                                               @PathVariable("deviceId") String deviceId) {
        jiangyiDeviceOpsService.requestDeviceInfo(operatorId(request), deviceId);
        return ApiResponse.ok(null);
    }

    /**
     * 关门/回锁（§4.3.2.6 可选指令 closeDoor）。
     * <p>有进行中的消费者会话/补货任务时 409；{@code force=true} 为运营二次确认后的强制下发。</p>
     */
    @RequiresPermissions("ops:device:edit")
    @PostMapping("/devices/{deviceId}/jiangyi/close-door")
    public ApiResponse<Void> closeDoor(HttpServletRequest request,
                                       @PathVariable("deviceId") String deviceId,
                                       @RequestParam(name = "force", defaultValue = "false") boolean force) {
        jiangyiDeviceOpsService.closeDoor(operatorId(request), deviceId, force);
        return ApiResponse.ok(null);
    }

    /** 信号强度视图（0-4 档；非将邑柜/未上报 signalStrength=null）。 */
    @RequiresPermissions("ops:device:list")
    @GetMapping("/devices/{deviceId}/jiangyi/signal")
    public ApiResponse<JiangyiDeviceOpsService.SignalView> signal(
            @PathVariable("deviceId") String deviceId) {
        return ApiResponse.ok(jiangyiDeviceOpsService.signal(deviceId));
    }

    /** 机器重启（§4.3.2.1 reboot）：无回执，设备重启期间 WS 断开；有进行中业务时 409，force 可越过。 */
    @RequiresPermissions("ops:device:edit")
    @PostMapping("/devices/{deviceId}/jiangyi/reboot")
    public ApiResponse<Void> reboot(HttpServletRequest request,
                                    @PathVariable("deviceId") String deviceId,
                                    @RequestParam(name = "force", defaultValue = "false") boolean force) {
        jiangyiDeviceOpsService.reboot(operatorId(request), deviceId, force);
        return ApiResponse.ok(null);
    }

    /** 下发门磁查询（§4.3.2.12 getDoorState）：回执经 §4.2.16 异步落库，随后 GET door-state 可读。 */
    @RequiresPermissions("ops:device:edit")
    @PostMapping("/devices/{deviceId}/jiangyi/door-state")
    public ApiResponse<Void> requestDoorState(HttpServletRequest request,
                                              @PathVariable("deviceId") String deviceId) {
        jiangyiDeviceOpsService.requestDoorState(operatorId(request), deviceId);
        return ApiResponse.ok(null);
    }

    /** 门磁快照视图（最近一次 §4.2.16 上报；未查询过全 null）。 */
    @RequiresPermissions("ops:device:list")
    @GetMapping("/devices/{deviceId}/jiangyi/door-state")
    public ApiResponse<JiangyiDeviceOpsService.DoorStateView> doorState(
            @PathVariable("deviceId") String deviceId) {
        return ApiResponse.ok(jiangyiDeviceOpsService.doorState(deviceId));
    }

    /** §7.11 上架预览：柜内库存 + 挂接条码 + 售价；无挂接的 SKU 进 skippedSkus 提示先建档。 */
    @RequiresPermissions("ops:device:list")
    @GetMapping("/devices/{deviceId}/jiangyi/restock/preview")
    public ApiResponse<JiangyiRestockService.Preview> restockPreview(
            @PathVariable("deviceId") String deviceId) {
        return ApiResponse.ok(jiangyiRestockService.preview(deviceId));
    }

    /**
     * §7.11 提交该层最终库存（未列出的商品会被下架 ⇒ 必须 confirmDelist=true）。
     * 返回 historyNo + 首轮 §7.12 进度；UI 用 progress 端点继续轮询到 ready。
     */
    @RequiresPermissions("ops:device:edit")
    @PostMapping("/devices/{deviceId}/jiangyi/restock")
    public ApiResponse<JiangyiRestockService.SubmitResult> restockSubmit(
            HttpServletRequest request,
            @PathVariable("deviceId") String deviceId,
            @Valid @RequestBody JiangyiRestockService.SubmitCommand body) {
        return ApiResponse.ok(jiangyiRestockService.submit(operatorId(request), deviceId, body));
    }

    /** §7.12 识别参数下发进度（ready=true 才可正常购物）。 */
    @RequiresPermissions("ops:device:list")
    @GetMapping("/devices/{deviceId}/jiangyi/restock/{historyNo}")
    public ApiResponse<com.aicabinet.trade.dto.JiangyiRestockDtos.RestockProgress> restockProgress(
            @PathVariable("deviceId") String deviceId,
            @PathVariable("historyNo") String historyNo) {
        return ApiResponse.ok(jiangyiRestockService.progress(deviceId, historyNo));
    }

    /** §7.13 厂商当前货道（只读对账：厂商侧 vs 我方清单）。 */
    @RequiresPermissions("ops:device:list")
    @GetMapping("/devices/{deviceId}/jiangyi/vendor-shelf")
    public ApiResponse<JiangyiCabinetCaptureService.VendorShelf> vendorShelf(
            @PathVariable("deviceId") String deviceId) {
        return ApiResponse.ok(jiangyiCabinetCaptureService.vendorShelf(deviceId));
    }

    /** §7.14 待柜内采集商品（onShelf=false 需先补货上架）。 */
    @RequiresPermissions("ops:device:list")
    @GetMapping("/devices/{deviceId}/jiangyi/cabinet-capture")
    public ApiResponse<java.util.List<com.aicabinet.trade.dto.JiangyiRestockDtos.CabinetCaptureProduct>> cabinetCaptureList(
            @PathVariable("deviceId") String deviceId) {
        return ApiResponse.ok(jiangyiCabinetCaptureService.list(deviceId));
    }

    /** §7.15 开始柜内采集（厂商云自动开锁录制；同柜同时只能一个会话）。 */
    @RequiresPermissions("ops:device:edit")
    @PostMapping("/devices/{deviceId}/jiangyi/cabinet-capture/start")
    public ApiResponse<com.aicabinet.trade.dto.JiangyiRestockDtos.CabinetCaptureSession> cabinetCaptureStart(
            HttpServletRequest request,
            @PathVariable("deviceId") String deviceId,
            @Valid @RequestBody CabinetCaptureStartRequest body) {
        return ApiResponse.ok(jiangyiCabinetCaptureService.start(operatorId(request), deviceId, body.productId()));
    }

    /** §7.16 柜内采集进度（phase 见文档；建议每秒轮询）。 */
    @RequiresPermissions("ops:device:list")
    @GetMapping("/devices/{deviceId}/jiangyi/cabinet-capture/{sessionId}")
    public ApiResponse<com.aicabinet.trade.dto.JiangyiRestockDtos.CabinetCaptureSession> cabinetCaptureStatus(
            @PathVariable("deviceId") String deviceId,
            @PathVariable("sessionId") int sessionId) {
        return ApiResponse.ok(jiangyiCabinetCaptureService.status(deviceId, sessionId));
    }

    /** §7.17 结束柜内采集（关门后调用）。 */
    @RequiresPermissions("ops:device:edit")
    @PostMapping("/devices/{deviceId}/jiangyi/cabinet-capture/{sessionId}/finish")
    public ApiResponse<com.aicabinet.trade.dto.JiangyiRestockDtos.CabinetCaptureSession> cabinetCaptureFinish(
            HttpServletRequest request,
            @PathVariable("deviceId") String deviceId,
            @PathVariable("sessionId") int sessionId) {
        return ApiResponse.ok(jiangyiCabinetCaptureService.finish(operatorId(request), deviceId, sessionId));
    }

    /** §7.18 取消柜内采集（释放约 15 分钟占用）。 */
    @RequiresPermissions("ops:device:edit")
    @PostMapping("/devices/{deviceId}/jiangyi/cabinet-capture/{sessionId}/cancel")
    public ApiResponse<com.aicabinet.trade.dto.JiangyiRestockDtos.CabinetCaptureSession> cabinetCaptureCancel(
            HttpServletRequest request,
            @PathVariable("deviceId") String deviceId,
            @PathVariable("sessionId") int sessionId) {
        return ApiResponse.ok(jiangyiCabinetCaptureService.cancel(operatorId(request), deviceId, sessionId));
    }

    record CabinetCaptureStartRequest(@jakarta.validation.constraints.Positive long productId) {}

    /**
     * 设备侧故障单列表（CB-077，V416）：固件自报故障（如摄像头打开失败）最近 N 条，
     * reported_at 降序。纯列表展示，不接待办/红点（台账拍板）；permission 与
     * signal/door-state 同口（铁律 66：同一面板取址口径统一）。
     */
    @RequiresPermissions("ops:device:list")
    @GetMapping("/devices/{deviceId}/jiangyi/fault-orders")
    public ApiResponse<List<DeviceFaultOrderService.FaultListItem>> faultOrders(
            @PathVariable("deviceId") String deviceId,
            @RequestParam(value = "limit", defaultValue = "20") int limit) {
        return ApiResponse.ok(deviceFaultOrderService.listByDevice(deviceId, limit));
    }

    // ---------- 模型同步面（CB-023 二期） ----------

    /** 将邑模型列表 + classes 解析预览（classId↔textName 对照表；rejectReason 非空=该模型解析被拒）。 */
    @RequiresPermissions("ops:device:list")
    @GetMapping("/jiangyi/models")
    public ApiResponse<List<JiangyiModelSyncService.ModelPreview>> models(
            @RequestParam(value = "classIdBase", defaultValue = "0") int classIdBase) {
        return ApiResponse.ok(jiangyiModelSyncService.previewModels(classIdBase));
    }

    /** 映射预生成：模型 classes → 该设备 MODEL_SYNC/DISABLED 行（sku_id 保留既有）。 */
    @RequiresPermissions("ops:device:edit")
    @PostMapping("/devices/{deviceId}/jiangyi/model-sync")
    public ApiResponse<Integer> modelSync(HttpServletRequest request,
                                          @PathVariable("deviceId") String deviceId,
                                          @Valid @RequestBody ModelSyncRequest body) {
        return ApiResponse.ok(jiangyiModelSyncService.pregenerateForDevice(operatorId(request),
                deviceId, body.modelName().trim(), body.classIdBase() == null ? 0 : body.classIdBase()));
    }

    /** 批量激活某设备某模型的预生成行（人工确认对照表后一次性生效）。 */
    @RequiresPermissions("ops:device:edit")
    @PostMapping("/devices/{deviceId}/jiangyi/class-mappings/activate")
    public ApiResponse<Integer> activatePregenerated(HttpServletRequest request,
                                                     @PathVariable("deviceId") String deviceId,
                                                     @Valid @RequestBody ModelSyncRequest body) {
        return ApiResponse.ok(jiangyiModelSyncService.activatePregenerated(
                operatorId(request), deviceId, body.modelName().trim()));
    }

    /** 下发模型到设备（BOUND+机型匹配+无未决 SENT；updateModel 经 gateway WS 下发）。 */
    @RequiresPermissions("ops:device:edit")
    @PostMapping("/devices/{deviceId}/jiangyi/model-push")
    public ApiResponse<Long> modelPush(HttpServletRequest request,
                                       @PathVariable("deviceId") String deviceId,
                                       @Valid @RequestBody ModelSyncRequest body) {
        return ApiResponse.ok(jiangyiModelSyncService.pushModel(
                operatorId(request), deviceId, body.modelName().trim()));
    }

    /**
     * 显式 URL 生成对照表（台账 G-14）：§4.4.4 回空数组时按操作人给的 classes 地址生成，
     * 仍落 DISABLED 等人工激活。机型这一步校验不了（显式载荷没有厂商型号字段），由操作人负责。
     */
    @RequiresPermissions("ops:device:edit")
    @PostMapping("/devices/{deviceId}/jiangyi/model-sync-explicit")
    public ApiResponse<Integer> modelSyncExplicit(HttpServletRequest request,
                                                  @PathVariable("deviceId") String deviceId,
                                                  @RequestBody ExplicitModelRequest body) {
        return ApiResponse.ok(jiangyiModelSyncService.pregenerateForDeviceByUrl(operatorId(request),
                deviceId, body.toSpec(), body.classIdBase() == null ? 0 : body.classIdBase()));
    }

    /** 显式 URL 下发（台账 G-14）：不查 §4.4.4，直接组 V16 §4.3.2.9 updateModel 经网关 WS 发出。 */
    @RequiresPermissions("ops:device:edit")
    @PostMapping("/devices/{deviceId}/jiangyi/model-push-explicit")
    public ApiResponse<Long> modelPushExplicit(HttpServletRequest request,
                                               @PathVariable("deviceId") String deviceId,
                                               @RequestBody ExplicitModelRequest body) {
        return ApiResponse.ok(jiangyiModelSyncService.pushModelByUrl(
                operatorId(request), deviceId, body.toSpec()));
    }

    /**
     * 厂商对照解码（V16 §5.5.3，<b>只读</b>）：classes.txt 每行 → 厂商标准商品品名/条码 +
     * 本平台条码命中的候选 SKU + 该柜当前挂接情况。给运营挂接对照时看人话用，
     * 不写任何映射行（§5.5.3 回的是厂商商品，不是我方 SKU——自动挂会错扣款）。
     */
    @RequiresPermissions("ops:device:list")
    @GetMapping("/devices/{deviceId}/jiangyi/class-decode")
    public ApiResponse<JiangyiModelSyncService.ClassDecodeView> classDecode(
            @PathVariable("deviceId") String deviceId,
            @RequestParam("textUrl") String textUrl,
            @RequestParam(value = "quantity", defaultValue = "0") int quantity,
            @RequestParam(value = "classIdBase", defaultValue = "0") int classIdBase) {
        return ApiResponse.ok(jiangyiModelSyncService.decodeVendorSkuByClasses(
                deviceId, textUrl, quantity, classIdBase));
    }

    /** 模型下发审计列表（SENT/CONFIRMED/FAILED + classes_version）。 */
    @RequiresPermissions("ops:device:list")
    @GetMapping("/devices/{deviceId}/jiangyi/model-deployments")
    public ApiResponse<List<DeploymentDto>> modelDeployments(@PathVariable("deviceId") String deviceId) {
        return ApiResponse.ok(jiangyiModelSyncService.listDeployments(deviceId).stream()
                .map(AdminJiangyiController::toDto).toList());
    }

    // ---------- 映射复核面（V400：重训后编号平移） ----------

    /** 复核态：verified=false 时识别整单转人工、在售面下发空表（一眼看出「为什么柜子不卖了」）。 */
    @RequiresPermissions("ops:device:list")
    @GetMapping("/devices/{deviceId}/jiangyi/mapping-status")
    public ApiResponse<JiangyiMappingReviewService.MappingStatus> mappingStatus(
            @PathVariable("deviceId") String deviceId) {
        return ApiResponse.ok(jiangyiMappingReviewService.status(deviceId));
    }

    /**
     * 差异预览（只读）：按 classes.txt 的识别名对照现存映射，算保留/平移/新增/失效/冲突。
     * 回包里的 classesVersion 是「确认令牌」——apply 时原样带回，防审 A 版落 B 版。
     */
    @RequiresPermissions("ops:device:list")
    @GetMapping("/devices/{deviceId}/jiangyi/mapping-rebuild")
    public ApiResponse<JiangyiMappingReviewService.RebuildPlan> mappingRebuildPlan(
            @PathVariable("deviceId") String deviceId,
            @RequestParam("modelName") String modelName,
            @RequestParam("textUrl") String textUrl,
            @RequestParam("quantity") int quantity,
            @RequestParam(value = "classIdBase", defaultValue = "0") int classIdBase) {
        return ApiResponse.ok(jiangyiMappingReviewService.plan(
                deviceId, modelName, textUrl, quantity, classIdBase));
    }

    /**
     * 应用差异 = 本轮人工复核通过（同一事务写映射 + 认领/确认 classes 版本）。
     * 柜机尚无 classes_version（厂商直推设备）时在此认领当前审阅版本。
     */
    @RequiresPermissions("ops:device:edit")
    @PostMapping("/devices/{deviceId}/jiangyi/mapping-rebuild")
    public ApiResponse<JiangyiMappingReviewService.ApplyResult> mappingRebuildApply(
            HttpServletRequest request,
            @PathVariable("deviceId") String deviceId,
            @Valid @RequestBody MappingRebuildRequest body) {
        return ApiResponse.ok(jiangyiMappingReviewService.apply(
                deviceId, body.modelName().trim(), body.textUrl().trim(), body.quantity(),
                body.classIdBase() == null ? 0 : body.classIdBase(),
                body.expectedClassesVersion(), operatorId(request)));
    }

    /**
     * 六步流程导航条数字面板：挂接/柜机/映射走本地库，待采集读我方挂接快照
     * （旧厂商读面已随 _AI-OK 旧链退场，相应指标恒 null）。
     */
    @RequiresPermissions("ops:device:list")
    @GetMapping("/jiangyi/flow-summary")
    public ApiResponse<JiangyiFlowSummaryService.FlowSummaryView> flowSummary() {
        return ApiResponse.ok(jiangyiFlowSummaryService.view());
    }

    // ---------- 多柜同步上架（§7.11 跨柜编排，入口在商品管理 → 将邑挂接） ----------

    /**
     * 候选柜机：含该 SKU 库存的已绑定将邑柜（按当前操作人设备范围过滤），逐柜带可上架结论。
     * 权限沿用柜机查看码；路径不含 {deviceId}，跨柜范围过滤在 service 内按 allowedDeviceIds 完成。
     */
    @RequiresPermissions("ops:device:list")
    @GetMapping("/skus/{skuId}/jiangyi/shelf-candidates")
    public ApiResponse<JiangyiMultiShelfService.SkuShelfCandidates> shelfCandidates(
            HttpServletRequest request,
            @PathVariable("skuId") String skuId,
            @RequestParam(value = "floorNum", required = false) Integer floorNum) {
        return ApiResponse.ok(jiangyiMultiShelfService.candidates(operatorId(request), skuId, floorNum));
    }

    /**
     * 多柜批量同步上架：参数/设备范围校验后入队异步任务并立即返回 RUNNING 快照（逐柜 PENDING），
     * 后台单线程逐柜 preview+submit，前端轮询 {@code GET .../shelf-batch/{jobId}} 逐台回显。
     */
    @RequiresPermissions("ops:device:edit")
    @PostMapping("/skus/{skuId}/jiangyi/shelf-batch")
    public ApiResponse<JiangyiMultiShelfService.BatchShelfJob> shelfBatch(
            HttpServletRequest request,
            @PathVariable("skuId") String skuId,
            @RequestBody(required = false) ShelfBatchRequest body) {
        if (body == null) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST, "请求体不能为空");
        }
        return ApiResponse.ok(jiangyiMultiShelfService.startShelfBatch(
                operatorId(request), skuId, body.deviceIds(), body.floorNum(),
                Boolean.TRUE.equals(body.confirmDelist()), body.idempotencyKey()));
    }

    /** 查询多柜同步任务快照（仅任务发起人可查，跨操作人/不存在统一 404）。 */
    @RequiresPermissions("ops:device:list")
    @GetMapping("/skus/{skuId}/jiangyi/shelf-batch/{jobId}")
    public ApiResponse<JiangyiMultiShelfService.BatchShelfJob> shelfBatchJob(
            HttpServletRequest request,
            @PathVariable("skuId") String skuId,
            @PathVariable("jobId") String jobId) {
        return ApiResponse.ok(jiangyiMultiShelfService.getShelfJob(operatorId(request), skuId, jobId));
    }

    record ShelfBatchRequest(List<String> deviceIds, Integer floorNum, Boolean confirmDelist,
                             String idempotencyKey) {}

    // ---------- 请求体 / 装配 ----------

    record RegisterRequest(@NotBlank(message = "设备 SN 不能为空") String deviceSn,
                           String modelName) {}

    record BindRequest(@NotBlank(message = "domain 不能为空") String domain,
                       String socketUrl) {}

    record TenantDomainRequest(@NotBlank(message = "domain 不能为空") String domain,
                               String socketUrl) {}

    record UpdateSnRequest(@NotBlank(message = "设备 SN 不能为空") String deviceSn) {}

    record IndustrialControlModelRequest(
            @NotBlank(message = "工控机机型不能为空") String industrialControlModel) {}

    /** V16 §5.4.10 表153：identifier/deviceSn 服务端补，deviceName/deviceAddress 必填，screen 可选。 */
    record ConfirmActivateRequest(String identifier,
                                  @NotBlank(message = "设备名称不能为空") String deviceName,
                                  @NotBlank(message = "投放地址不能为空") String deviceAddress,
                                  Boolean screen) {}

    record MappingUpsertRequest(@NotBlank(message = "SKU 不能为空") String skuId,
                                String textName,
                                String modelName,
                                Boolean active) {}

    record MappingStatusRequest(Boolean active) {}

    record ModelSyncRequest(@NotBlank(message = "模型名不能为空") String modelName,
                            Integer classIdBase) {}

    /** 显式下发（G-14）：V16 §4.3.2.9 updateModel 的四字段原样；空值/数量校验统一在 service 侧。 */
    record ExplicitModelRequest(String modelName, String modelUrl, String textUrl,
                                Integer quantity, Integer classIdBase) {
        JiangyiModelSyncService.ExplicitModel toSpec() {
            return new JiangyiModelSyncService.ExplicitModel(modelName, modelUrl, textUrl, quantity);
        }
    }

    /** 复核应用入参：expectedClassesVersion = 预览回包里的 classesVersion（内容令牌，必填）。 */
    record MappingRebuildRequest(@NotBlank(message = "模型名不能为空") String modelName,
                                 @NotBlank(message = "classes 地址不能为空") String textUrl,
                                 @jakarta.validation.constraints.NotNull(
                                         message = "模型商品数量不能为空") Integer quantity,
                                 Integer classIdBase,
                                 @NotBlank(message = "缺少审阅版本令牌，请重新拉取差异")
                                 String expectedClassesVersion) {}

    private static DeploymentDto toDto(JiangyiModelDeployment d) {
        return new DeploymentDto(d.getId(), d.getDeviceId(), d.getModelName(), d.getModelUrl(),
                d.getClassesTextUrl(), d.getIndustrialControlModel(), d.getClassesVersion(),
                d.getStatus(), d.getSentAt(), d.getConfirmedAt(), d.getFailReason());
    }

    /** 下发审计行（openapi inline schema）。classesTextUrl 供前端 §5.5.3 解码 classes 类目名用。 */
    public record DeploymentDto(Long id, String deviceId, String modelName, String modelUrl,
                                String classesTextUrl, String industrialControlModel,
                                String classesVersion, String status,
                                java.time.Instant sentAt, java.time.Instant confirmedAt,
                                String failReason) {}

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static Long operatorId(HttpServletRequest request) {
        return (Long) request.getAttribute(com.aicabinet.trade.auth.AuthInterceptor.ATTR_USER_ID);
    }

    /** 音量设置请求体：switchOn/volume 至少一项（service 校验）。 */
    record SoundRequest(Boolean switchOn, Integer volume) {}

    record PullVideoRequest(@NotBlank(message = "订单号（会话 id）不能为空") String orderNo) {}

    private static JiangyiDeviceDto toDto(JiangyiDevice d) {
        return new JiangyiDeviceDto(d.getDeviceId(), d.getDeviceSn(), d.getIdentifier(),
                d.getModelName(), d.getIndustrialControlModel(), d.getClassesVersion(),
                d.getCurrentTxtUrl(), d.getStatus(),
                d.getTokenVersion(), d.getTokenIssuedAt(), d.getLastWsOnlineAt(), d.getCreatedAt(),
                d.getUpdatedAt(), Boolean.TRUE.equals(d.getAuthEnabled()));
    }

    private static JiangyiClassMappingDto toDto(JiangyiClassMapping m) {
        return new JiangyiClassMappingDto(m.getId(), m.getDeviceId(), m.getClassId(),
                m.getModelName(), m.getTextName(), m.getSkuId(), m.getStatus(), m.getSource(),
                m.getCreatedAt(), m.getUpdatedAt());
    }
}
