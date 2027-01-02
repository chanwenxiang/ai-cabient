/**
 * A-P2-005 试点：运营后台高频端点集中定义。
 * 新调用优先从此处取路径，禁止业务层再散落同款裸字符串。
 * 与后端 `ApiVersions.PATH_PREFIX` / shared-api `API_PREFIX` 对齐（当前 v2）。
 *
 * ## 前缀约定（debt-tracker D12）
 * | 前缀 | 用途 |
 * |------|------|
 * | `/api/v2/ops/admin/*` | 运营后台主域（设备/订单/仓配/RBAC…） |
 * | `/api/v2/ops/disputes*`、`/ops/restock/*` | 争议/补货开门等非 admin 子路径 |
 * | `/api/v2/coupons/*` | 优惠券定义与发放 |
 * | `/api/v2/ops/promotions|announcements|feedback` | 活动/公告/反馈 |
 * | `/api/v2/auth/*` | 登录登出（见 `AuthEndpoints`） |
 * | `/api/v2/public/*`（若出现） | 无鉴权公开面，禁止混进需登录写路径 |
 *
 * 门禁：`scripts/check-admin-endpoints.mjs` 扫 views/composables 裸字面量 + `ADMIN_ENDPOINT_PILOT_LITERALS`。
 */
import { adminCatalogQuery, adminOptionsQuery } from '../utils/admin-catalog-query';

export const API_PREFIX = '/api/v2' as const;

const ops = `${API_PREFIX}/ops/admin` as const;

/** 鉴权相关（与 AdminEndpoints 并列，供 client 与门禁使用）。 */
export const AuthEndpoints = {
  logout: `${API_PREFIX}/auth/logout`
} as const;

export const AdminEndpoints = {
  /** 表名 → 是否允许删除（后端由 pg_constraint 推导，前端据此隐藏注定失败的入口） */
  dataCapabilities: `${API_PREFIX}/ops/admin/data/capabilities`,
  dataDelete: (table: string, id: string) =>
    `${API_PREFIX}/ops/admin/data/${table}/${encodeURIComponent(id)}`,
  /** 工作台 KPI */
  stats: `${ops}/stats`,
  workbench: `${ops}/workbench`,
  workbenchBundle: `${ops}/workbench-bundle`,
  dataScope: `${ops}/data-scope`,
  sla: `${ops}/sla`,
  financeStats: `${ops}/finance/stats`,
  deviceAvailabilityKpi: `${ops}/device-availability-kpi`,
  deviceAvailabilityKpiOn: (date?: string) =>
    date
      ? `${ops}/device-availability-kpi?date=${encodeURIComponent(date)}`
      : `${ops}/device-availability-kpi`,
  /** 设备下拉参照 */
  devicesRef: `${ops}/devices/ref`,
  trend: (days: number) => `${ops}/trend?days=${days}`,
  trendOps: (days: number) => `${ops}/trend/ops?days=${days}`,
  trendChannels: (days: number) => `${ops}/trend/channels?days=${days}`,

  /** 异常中心（列表 / 详情 / 动作） */
  exceptions: `${ops}/exceptions`,
  exceptionsList: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/exceptions?${query}`
      : `${ops}/exceptions?${query.toString()}`,
  exceptionsOpenCount: `${ops}/exceptions?status=OPEN&page=0&size=1`,
  exceptionAssignees: `${ops}/exceptions/assignees`,
  exception: (exceptionId: string) => `${ops}/exceptions/${encodeURIComponent(exceptionId)}`,
  exceptionArchive: (exceptionId: string) =>
    `${ops}/exceptions/${encodeURIComponent(exceptionId)}/archive`,
  exceptionUnarchive: (exceptionId: string) =>
    `${ops}/exceptions/${encodeURIComponent(exceptionId)}/unarchive`,
  exceptionClaim: (exceptionId: string) =>
    `${ops}/exceptions/${encodeURIComponent(exceptionId)}/claim`,
  /** B4 批量领取/归档：涉钱异常服务端逐条拒绝，返回逐条结果 */
  exceptionsBatchClaim: `${ops}/exceptions/batch-claim`,
  exceptionsBatchArchive: `${ops}/exceptions/batch-archive`,
  exceptionResolve: (exceptionId: string) =>
    `${ops}/exceptions/${encodeURIComponent(exceptionId)}/resolve`,
  exceptionNotes: (exceptionId: string) =>
    `${ops}/exceptions/${encodeURIComponent(exceptionId)}/notes`,
  exceptionTransfer: (exceptionId: string) =>
    `${ops}/exceptions/${encodeURIComponent(exceptionId)}/transfer`,
  exceptionCancelSession: (exceptionId: string) =>
    `${ops}/exceptions/${encodeURIComponent(exceptionId)}/cancel-session`,
  exceptionResolveWithRepair: (exceptionId: string) =>
    `${ops}/exceptions/${encodeURIComponent(exceptionId)}/resolve-with-repair`,
  exceptionRetry: (exceptionId: string) =>
    `${ops}/exceptions/${encodeURIComponent(exceptionId)}/retry`,
  exceptionManualResolve: (exceptionId: string) =>
    `${ops}/exceptions/${encodeURIComponent(exceptionId)}/manual-resolve`,

  /** 订单中心 */
  orders: `${ops}/orders`,
  ordersList: (query: URLSearchParams | string) =>
    typeof query === 'string' ? `${ops}/orders?${query}` : `${ops}/orders?${query.toString()}`,
  ordersExport: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/orders/export?${query}`
      : `${ops}/orders/export?${query.toString()}`,
  order: (orderId: string) => `${ops}/orders/${encodeURIComponent(orderId)}`,
  orderRefund: (orderId: string) => `${ops}/orders/${encodeURIComponent(orderId)}/refund`,
  orderRemind: (orderId: string) => `${ops}/orders/${encodeURIComponent(orderId)}/remind`,
  orderCollect: (orderId: string) => `${ops}/orders/${encodeURIComponent(orderId)}/collect`,
  orderCancel: (orderId: string) => `${ops}/orders/${encodeURIComponent(orderId)}/cancel`,
  /** ④ 订单纠错面（V685）：列表/明细与四类纠错动作；额外退款独立权限 ops:order-correction:refund */
  orderCorrections: (query?: URLSearchParams | string) => {
    if (!query) return `${ops}/order-corrections`;
    return typeof query === 'string'
      ? `${ops}/order-corrections?${query}`
      : `${ops}/order-corrections?${query.toString()}`;
  },
  orderCorrectionExtraRefund: (orderId: string) =>
    `${ops}/order-corrections/${encodeURIComponent(orderId)}/extra-refund`,
  orderCorrectionClose: (orderId: string) =>
    `${ops}/order-corrections/${encodeURIComponent(orderId)}/close`,
  orderCorrectionRemind: (orderId: string) =>
    `${ops}/order-corrections/${encodeURIComponent(orderId)}/remind`,
  orderCorrectionBlacklist: (orderId: string) =>
    `${ops}/order-corrections/${encodeURIComponent(orderId)}/blacklist`,
  /** 批量退款（V611）：按柜 + 时段预览/建批/执行/查批，权限 ops:order:refund */
  batchRefundPreview: `${ops}/batch-refunds/preview`,
  batchRefunds: `${ops}/batch-refunds`,
  batchRefund: (batchId: string) => `${ops}/batch-refunds/${encodeURIComponent(batchId)}`,
  batchRefundExecute: (batchId: string) =>
    `${ops}/batch-refunds/${encodeURIComponent(batchId)}/execute`,

  /** 开门会话 */
  sessions: `${ops}/sessions`,
  sessionsList: (query: URLSearchParams | string) =>
    typeof query === 'string' ? `${ops}/sessions?${query}` : `${ops}/sessions?${query.toString()}`,
  sessionsExport: (query?: URLSearchParams | string) => {
    if (query == null || query === '') return `${ops}/sessions/export`;
    const qs = typeof query === 'string' ? query : query.toString();
    return qs ? `${ops}/sessions/export?${qs}` : `${ops}/sessions/export`;
  },
  sessionCancel: (sessionId: string) => `${ops}/sessions/${encodeURIComponent(sessionId)}/cancel`,

  /** 柜机中心（list / detail / 生命周期 / 指令 / 货道 / 温控） */
  devices: `${ops}/devices`,
  devicesList: (query: URLSearchParams | string) =>
    typeof query === 'string' ? `${ops}/devices?${query}` : `${ops}/devices?${query.toString()}`,
  /** 轻量选项下拉（size=200，见 admin-catalog-query / D7） */
  devicesOptions: `${ops}/devices?${adminOptionsQuery()}`,
  devicesMapPoints: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/devices/map-points?${query}`
      : `${ops}/devices/map-points?${query.toString()}`,
  device: (deviceId: string) => `${ops}/devices/${encodeURIComponent(deviceId)}`,
  deviceDetail: (deviceId: string) => `${ops}/devices/${encodeURIComponent(deviceId)}/detail`,
  devicePolicy: (deviceId: string) => `${ops}/devices/${encodeURIComponent(deviceId)}/policy`,
  deviceLifecycle: (deviceId: string) => `${ops}/devices/${encodeURIComponent(deviceId)}/lifecycle`,
  /** CB-051：开门柜 SKU 级库存 upsert（柜×商品行） */
  deviceSkuInventoryPut: (deviceId: string) =>
    `${ops}/devices/${encodeURIComponent(deviceId)}/sku-inventory`,
  /** CB-051：下架=删除柜×商品库存行 */
  deviceSkuInventoryDelete: (deviceId: string, skuId: string) =>
    `${ops}/devices/${encodeURIComponent(deviceId)}/sku-inventory/${encodeURIComponent(skuId)}`,
  deviceLifecycleEvents: (deviceId: string, limit = 40) =>
    `${ops}/devices/${encodeURIComponent(deviceId)}/lifecycle-events?limit=${limit}`,
  deviceCommands: (deviceId: string) => `${ops}/devices/${encodeURIComponent(deviceId)}/commands`,
  deviceQrLink: (deviceId: string) => `${ops}/devices/${encodeURIComponent(deviceId)}/qr-link`,
  // 柜门贴码：小程序码（微信扫一扫直达小程序，不依赖「扫普通链接二维码」域名规则）
  deviceWxaCode: (deviceId: string) => `${ops}/devices/${encodeURIComponent(deviceId)}/wxacode.jpg`,
  // 普通链接二维码：仅 H5 落地页兜底，不可作为柜门贴码
  deviceQrPng: (deviceId: string) => `${ops}/devices/${encodeURIComponent(deviceId)}/qr.png`,
  deviceTempPlan: (deviceId: string) => `${ops}/devices/${encodeURIComponent(deviceId)}/temp-plan`,
  deviceTempPlanApply: (deviceId: string) =>
    `${ops}/devices/${encodeURIComponent(deviceId)}/temp-plan/apply`,
  deviceEnvReadings: (deviceId: string, query: URLSearchParams | string = 'hours=24&limit=200') =>
    typeof query === 'string'
      ? `${ops}/devices/${encodeURIComponent(deviceId)}/env-readings?${query}`
      : `${ops}/devices/${encodeURIComponent(deviceId)}/env-readings?${query.toString()}`,
  deviceResetHardwareBinding: (deviceId: string) =>
    `${ops}/devices/${encodeURIComponent(deviceId)}/reset-hardware-binding`,
  deviceRegenerateId: (deviceId: string) =>
    `${ops}/devices/${encodeURIComponent(deviceId)}/regenerate-id`,

  /** 单柜定价（V350，CB-037）：行内改覆盖价/启停/恢复基准；查看 ops:device:list、改价 ops:pricing:edit */
  devicePricing: (deviceId: string) => `${ops}/devices/${encodeURIComponent(deviceId)}/pricing`,
  /** 批量重置价格：清除该柜全部覆盖价恢复商品库默认价（图1 对照，2026-10-15） */
  devicePricingReset: (deviceId: string) =>
    `${ops}/devices/${encodeURIComponent(deviceId)}/pricing/reset`,
  devicePricingUpdate: (deviceId: string, skuId: string) =>
    `${ops}/devices/${encodeURIComponent(deviceId)}/pricing/${encodeURIComponent(skuId)}`,

  /** 将邑接入（CB-022 收尾）：SN 登记 / setDomain 绑定 / 退役 / class 映射；库存走货道管理 */
  deviceJiangyi: (deviceId: string) => `${ops}/devices/${encodeURIComponent(deviceId)}/jiangyi`,
  /** 租户级 setDomain（2026-10-20）：全局配置，一次覆盖租户下全部柜子（系统参数设置用） */
  jiangyiTenantDomain: `${ops}/jiangyi/tenant-domain`,
  /** 外部82条 2-4：识别映射页 SKU 下拉走设备权限码端点，纯设备角色不再 403。 */
  jiangyiSkuOptions: `${ops}/jiangyi/sku-options`,
  deviceJiangyiRegister: (deviceId: string) =>
    `${ops}/devices/${encodeURIComponent(deviceId)}/jiangyi/register`,
  deviceJiangyiBind: (deviceId: string) =>
    `${ops}/devices/${encodeURIComponent(deviceId)}/jiangyi/bind`,
  deviceJiangyiRetire: (deviceId: string) =>
    `${ops}/devices/${encodeURIComponent(deviceId)}/jiangyi/retire`,
  /** 修改 SN（仅 UNBOUND）：登记抄错的纠正入口 */
  deviceJiangyiUpdateSn: (deviceId: string) =>
    `${ops}/devices/${encodeURIComponent(deviceId)}/jiangyi/update-sn`,
  /** 将邑入库激活（V16 §5.4.10 confirmActivate）：出厂新设备用铭牌设备号入库 */
  deviceJiangyiConfirmActivate: (deviceId: string) =>
    `${ops}/devices/${encodeURIComponent(deviceId)}/jiangyi/confirm-activate`,
  /** 审计 A1/P0-3 激活制：SN 可枚举，激活后方可凭 SN 领 token；停用同步吊销存量 token */
  deviceJiangyiActivate: (deviceId: string) =>
    `${ops}/devices/${encodeURIComponent(deviceId)}/jiangyi/activate`,
  deviceJiangyiDeactivate: (deviceId: string) =>
    `${ops}/devices/${encodeURIComponent(deviceId)}/jiangyi/deactivate`,
  /** 登记工控机机型（将邑原值 "76"/"88"）：模型预生成/下发按字符串相等校验 */
  deviceJiangyiIndustrialControlModel: (deviceId: string) =>
    `${ops}/devices/${encodeURIComponent(deviceId)}/jiangyi/industrial-control-model`,
  deviceJiangyiMapping: (deviceId: string, classId: number) =>
    `${ops}/devices/${encodeURIComponent(deviceId)}/jiangyi/class-mappings/${classId}`,
  deviceJiangyiMappingStatus: (deviceId: string, classId: number) =>
    `${ops}/devices/${encodeURIComponent(deviceId)}/jiangyi/class-mappings/${classId}/status`,
  /** 映射复核（V400）：重训后 classId 整体平移，按识别名重算 + 人工确认才恢复结算 */
  deviceJiangyiMappingReviewStatus: (deviceId: string) =>
    `${ops}/devices/${encodeURIComponent(deviceId)}/jiangyi/mapping-status`,
  /** GET=差异预览（只读，回包 classesVersion 为确认令牌）；POST=应用复核 */
  deviceJiangyiMappingRebuild: (deviceId: string) =>
    `${ops}/devices/${encodeURIComponent(deviceId)}/jiangyi/mapping-rebuild`,

  /** 将邑模型同步（CB-023 二期）：classes 对照→预生成→激活→WS 下发→回执审计 */
  jiangyiModels: `${ops}/jiangyi/models`,
  deviceJiangyiModelSync: (deviceId: string) =>
    `${ops}/devices/${encodeURIComponent(deviceId)}/jiangyi/model-sync`,
  deviceJiangyiMappingActivate: (deviceId: string) =>
    `${ops}/devices/${encodeURIComponent(deviceId)}/jiangyi/class-mappings/activate`,
  deviceJiangyiModelPush: (deviceId: string) =>
    `${ops}/devices/${encodeURIComponent(deviceId)}/jiangyi/model-push`,
  /** 台账 G-14：§4.4.4 模型列表为空时，按厂商给的裸地址生成对照 / 下发 */
  deviceJiangyiModelSyncExplicit: (deviceId: string) =>
    `${ops}/devices/${encodeURIComponent(deviceId)}/jiangyi/model-sync-explicit`,
  deviceJiangyiModelPushExplicit: (deviceId: string) =>
    `${ops}/devices/${encodeURIComponent(deviceId)}/jiangyi/model-push-explicit`,
  deviceJiangyiModelDeployments: (deviceId: string) =>
    `${ops}/devices/${encodeURIComponent(deviceId)}/jiangyi/model-deployments`,
  /** V16 §5.5.3 只读解码：classes 行 → 厂商标准商品 + 本平台条码候选（不写映射） */
  deviceJiangyiClassDecode: (deviceId: string) =>
    `${ops}/devices/${encodeURIComponent(deviceId)}/jiangyi/class-decode`,
  /** 音量设置（V363，图2 对照；§4.3.2.16/17） */
  deviceJiangyiSound: (deviceId: string) =>
    `${ops}/devices/${encodeURIComponent(deviceId)}/jiangyi/sound`,
  /** 实时拉取设备信息（§4.3.2.13 getDeviceInfo，回执落信号强度） */
  deviceJiangyiDeviceInfo: (deviceId: string) =>
    `${ops}/devices/${encodeURIComponent(deviceId)}/jiangyi/device-info`,
  /** 信号强度视图（0-4 档） */
  deviceJiangyiSignal: (deviceId: string) =>
    `${ops}/devices/${encodeURIComponent(deviceId)}/jiangyi/signal`,
  /** 关门/回锁（§4.3.2.6 可选，无回执） */
  deviceJiangyiCloseDoor: (deviceId: string) =>
    `${ops}/devices/${encodeURIComponent(deviceId)}/jiangyi/close-door`,
  /** 门磁状态：POST=下发查询（§4.3.2.12），GET=最近一次上报快照（§4.2.16） */
  deviceJiangyiDoorState: (deviceId: string) =>
    `${ops}/devices/${encodeURIComponent(deviceId)}/jiangyi/door-state`,
  /** 设备侧故障单（CB-077）：固件自报（如摄像头打开失败），reported_at 降序 */
  deviceJiangyiFaultOrders: (deviceId: string, limit = 20) =>
    `${ops}/devices/${encodeURIComponent(deviceId)}/jiangyi/fault-orders?limit=${limit}`,
  /** 机器重启（§4.3.2.1，无回执） */
  deviceJiangyiReboot: (deviceId: string) =>
    `${ops}/devices/${encodeURIComponent(deviceId)}/jiangyi/reboot`,
  /** 流程导航条数字面板：挂接/柜机/映射/待采本地读（旧学习链厂商读面已退场） */
  jiangyiFlowSummary: `${ops}/jiangyi/flow-summary`,

  /** 将邑订单视频复核（CB-029）：按订单/设备查上报 → 取短时效播放地址（独立权限点 ops:device:video） */
  jiangyiOrderVideosByOrder: (orderNo: string) =>
    `${ops}/jiangyi/order-videos/by-order?orderNo=${encodeURIComponent(orderNo)}`,
  jiangyiOrderVideosByDevice: (deviceId: string, limit = 20) =>
    `${ops}/jiangyi/order-videos/by-device?deviceId=${encodeURIComponent(deviceId)}&limit=${limit}`,
  jiangyiOrderVideoPlayUrl: (id: number) => `${ops}/jiangyi/order-videos/${id}/play-url`,
  /** 按单拉取柜内视频（§4.3.2.11）：下发指令后设备趁本地未覆盖上传，稍后刷新列表 */
  jiangyiOrderVideoPull: `${ops}/jiangyi/order-videos/pull`,
  jiangyiOrderVideosByTask: (taskId: number | string) =>
    `${ops}/jiangyi/order-videos/by-task/${taskId}`,

  /** 将邑商品库挂接（CB-023 二期）：SKU ↔ 将邑商品关联 + 学习回填 */
  skuJiangyiLink: (skuId: string) => `${ops}/skus/${encodeURIComponent(skuId)}/jiangyi-link`,
  /** 批量生效挂接（商品管理「将邑挂接」列 join 用） */
  jiangyiLinks: `${ops}/jiangyi/links`,
  skuJiangyiLinkCreate: (skuId: string) =>
    `${ops}/skus/${encodeURIComponent(skuId)}/jiangyi-link/create`,
  skuJiangyiLinkPullTextName: (skuId: string) =>
    `${ops}/skus/${encodeURIComponent(skuId)}/jiangyi-link/pull-text-name`,
  skuJiangyiLinkVendorProduct: (skuId: string, linkId: number) =>
    `${ops}/skus/${encodeURIComponent(skuId)}/jiangyi-link/${linkId}/jiangyi-product`,
  /** V1.13 §4.1.7 改将邑主图（只对我方新增 CREATED 开放） */
  skuJiangyiLinkMainImage: (skuId: string, linkId: number) =>
    `${ops}/skus/${encodeURIComponent(skuId)}/jiangyi-link/${linkId}/main-image`,
  jiangyiPendingGather: (name?: string) =>
    `${ops}/jiangyi/pending-gather${name ? `?name=${encodeURIComponent(name)}` : ''}`,
  jiangyiStdSkus: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/jiangyi/std-skus?${query}`
      : `${ops}/jiangyi/std-skus?${query.toString()}`,
  jiangyiProductCategories: `${ops}/jiangyi/product-categories`,

  /** 第七章商品面：状态/建档/批量刷新/手机采集（拍照在商户小程序，后台只读+建档） */
  jiangyiCapturePolicy: `${ops}/jiangyi/capture/policy`,
  jiangyiProductState: (barCode: string) =>
    `${ops}/jiangyi/products/${encodeURIComponent(barCode)}/state`,
  jiangyiProductStateRefresh: `${ops}/jiangyi/products/state/refresh`,
  jiangyiProductCreate: `${ops}/jiangyi/products/create`,

  /** §7.11/§7.12 整单上架：预览/提交（confirmDelist）/进度轮询 */
  jiangyiRestockPreview: (deviceId: string) =>
    `${ops}/devices/${encodeURIComponent(deviceId)}/jiangyi/restock/preview`,
  jiangyiRestockSubmit: (deviceId: string) =>
    `${ops}/devices/${encodeURIComponent(deviceId)}/jiangyi/restock`,
  jiangyiRestockProgress: (deviceId: string, historyNo: string) =>
    `${ops}/devices/${encodeURIComponent(deviceId)}/jiangyi/restock/${encodeURIComponent(historyNo)}`,
  /** 多柜同步上架（§7.11 跨柜编排）：候选柜机 / 异步批量任务 / 任务快照轮询 */
  jiangyiShelfCandidates: (skuId: string) =>
    `${ops}/skus/${encodeURIComponent(skuId)}/jiangyi/shelf-candidates`,
  jiangyiShelfBatch: (skuId: string) =>
    `${ops}/skus/${encodeURIComponent(skuId)}/jiangyi/shelf-batch`,
  jiangyiShelfBatchJob: (skuId: string, jobId: string) =>
    `${ops}/skus/${encodeURIComponent(skuId)}/jiangyi/shelf-batch/${encodeURIComponent(jobId)}`,

  /** §7.13 厂商货道核对 + §7.14~§7.18 柜内采集 */
  jiangyiVendorShelf: (deviceId: string) =>
    `${ops}/devices/${encodeURIComponent(deviceId)}/jiangyi/vendor-shelf`,
  jiangyiCabinetCaptureList: (deviceId: string) =>
    `${ops}/devices/${encodeURIComponent(deviceId)}/jiangyi/cabinet-capture`,
  jiangyiCabinetCaptureStart: (deviceId: string) =>
    `${ops}/devices/${encodeURIComponent(deviceId)}/jiangyi/cabinet-capture/start`,
  jiangyiCabinetCaptureStatus: (deviceId: string, sessionId: number) =>
    `${ops}/devices/${encodeURIComponent(deviceId)}/jiangyi/cabinet-capture/${sessionId}`,
  jiangyiCabinetCaptureFinish: (deviceId: string, sessionId: number) =>
    `${ops}/devices/${encodeURIComponent(deviceId)}/jiangyi/cabinet-capture/${sessionId}/finish`,
  jiangyiCabinetCaptureCancel: (deviceId: string, sessionId: number) =>
    `${ops}/devices/${encodeURIComponent(deviceId)}/jiangyi/cabinet-capture/${sessionId}/cancel`,

  /** 商户 / 分账 */
  merchants: `${ops}/merchants`,
  merchantsList: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/merchants?${query}`
      : `${ops}/merchants?${query.toString()}`,
  /** 商户目录下拉（size=500，见 admin-catalog-query / D7） */
  merchantsCatalog: `${ops}/merchants?${adminCatalogQuery()}`,
  /**
   * 商户范围对话框专用分页查询（G2-11 ⑪）：服务端 q 模糊匹配（编号/名称）+ size 降为 100，
   * 目录超 100 家后不再静默截断，靠 total 提示 + 关键字查找补全。
   */
  merchantsCatalogPage: (extra?: Record<string, string | number>) =>
    `${ops}/merchants?${adminCatalogQuery(extra)}`,
  /** 商户详情（全量未脱敏，ops:merchant:edit）：列表已脱敏，编辑前必须拉详情回填。 */
  merchantDetail: (merchantId: string) => `${ops}/merchants/${encodeURIComponent(merchantId)}`,
  merchantsProfitSharingStatus: `${ops}/merchants/profit-sharing/status`,
  merchantsRevenueSplits: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/merchants/revenue-splits?${query}`
      : `${ops}/merchants/revenue-splits?${query.toString()}`,
  merchantOpsConfig: (merchantId: string) =>
    `${ops}/merchants/${encodeURIComponent(merchantId)}/ops-config`,
  merchantRevenueSplitConfirmLedger: (splitId: string) =>
    `${ops}/merchants/revenue-splits/${encodeURIComponent(splitId)}/confirm-ledger`,
  merchantRevenueSplitWechatSubmit: (splitId: string) =>
    `${ops}/merchants/revenue-splits/${encodeURIComponent(splitId)}/wechat-submit`,
  merchantRevenueSplitWechatRefresh: (splitId: string) =>
    `${ops}/merchants/revenue-splits/${encodeURIComponent(splitId)}/wechat-refresh`,
  merchantRoleTemplates: `${ops}/merchant-role-templates`,
  merchantRoleTemplate: (templateKey: string) =>
    `${ops}/merchant-role-templates/${encodeURIComponent(templateKey)}`,

  /** 商户入驻 */
  merchantOnboarding: `${ops}/merchant-onboarding`,
  merchantOnboardingList: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/merchant-onboarding?${query}`
      : `${ops}/merchant-onboarding?${query.toString()}`,
  merchantOnboardingSubmittedCount: `${ops}/merchant-onboarding?status=SUBMITTED&page=0&size=1`,
  merchantOnboardingLiveHints: `${ops}/merchant-onboarding/live-hints`,
  merchantOnboardingItem: (onboardingId: string | number) =>
    `${ops}/merchant-onboarding/${encodeURIComponent(String(onboardingId))}`,
  merchantOnboardingReview: (onboardingId: string | number) =>
    `${ops}/merchant-onboarding/${encodeURIComponent(String(onboardingId))}/review`,
  /** 商户治理：资质审核 + 退出四步清算（读 ops:merchant:list 等，写 ops:merchant:governance:edit） */
  merchantGovernance: (merchantId: string) =>
    `${ops}/merchant-governance/${encodeURIComponent(merchantId)}`,
  merchantGovernanceQualificationReview: (merchantId: string) =>
    `${ops}/merchant-governance/${encodeURIComponent(merchantId)}/qualification/review`,
  // 后端 MerchantGovernanceController 是四条具体路由（无 {step} 通配），
  // 逐条写死对齐，动态拼段会被 admin-endpoint-paths 判死路由。
  merchantGovernanceExit: (
    merchantId: string,
    step: 'freeze' | 'observe' | 'settle' | 'disable-team'
  ): string => {
    switch (step) {
      case 'freeze':
        return `${ops}/merchant-governance/${encodeURIComponent(merchantId)}/exit/freeze`;
      case 'observe':
        return `${ops}/merchant-governance/${encodeURIComponent(merchantId)}/exit/observe`;
      case 'settle':
        return `${ops}/merchant-governance/${encodeURIComponent(merchantId)}/exit/settle`;
      case 'disable-team':
        return `${ops}/merchant-governance/${encodeURIComponent(merchantId)}/exit/disable-team`;
    }
  },

  /** SKU 目录 */
  skus: `${ops}/skus`,
  skusList: (query: URLSearchParams | string) =>
    typeof query === 'string' ? `${ops}/skus?${query}` : `${ops}/skus?${query.toString()}`,
  skusCatalogPage: `${ops}/skus?${adminCatalogQuery()}`,
  /**
   * 争议审核 / 异常中心选品专用（2026-12-15 审查 P1-2）。
   *
   * <p>后端 `OpsController GET /api/v2/ops/skus` 要 `ops:sku:list|ops:dispute|ops:exception:handle`；
   * 而 `skusCatalogPage` 指向的商品管理端点要 `ops:sku:list|ops:replenishment:list|ops:warehouse:list`
   * ⇒ 只授争议/异常权限的角色打开异常就 403、争议页商品下拉空。
   * ⚠️ 该端点返回**裸数组**（无 {items} 包装、无分页），调用方必须按数组解析。
   */
  opsSkusOptions: `${API_PREFIX}/ops/skus`,
  sku: (skuId: string) => `${ops}/skus/${encodeURIComponent(skuId)}`,
  skuRecall: (skuId: string) => `${ops}/skus/${encodeURIComponent(skuId)}/recall`,
  skusImage: `${ops}/skus/image`,
  merchantsLicenseUpload: `${ops}/merchants/license-upload`,

  /** P1 第1批：商品库 + 铺货模板（CB-109） */
  productLibraryItemsList: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/product-library?${query}`
      : `${ops}/product-library?${query.toString()}`,
  productLibraryItem: (itemId: string | number) =>
    `${ops}/product-library/${encodeURIComponent(String(itemId))}`,
  productLibraryItemOrgs: (itemId: string | number) =>
    `${ops}/product-library/${encodeURIComponent(String(itemId))}/orgs`,
  productLibraryItemOrgsGet: (itemId: string | number) =>
    `${ops}/product-library/${encodeURIComponent(String(itemId))}/orgs`,
  productLibraryItemsExport: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/product-library/export?${query}`
      : `${ops}/product-library/export?${query.toString()}`,
  distributionTemplatesList: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/product-library/templates?${query}`
      : `${ops}/product-library/templates?${query.toString()}`,
  distributionTemplate: (templateId: string | number) =>
    `${ops}/product-library/templates/${encodeURIComponent(String(templateId))}`,
  distributionTemplateItems: (templateId: string | number) =>
    `${ops}/product-library/templates/${encodeURIComponent(String(templateId))}/items`,
  distributionTemplateItem: (templateId: string | number, itemId: string | number) =>
    `${ops}/product-library/templates/${encodeURIComponent(String(templateId))}/items/${encodeURIComponent(String(itemId))}`,
  distributionTemplateDistribute: (templateId: string | number) =>
    `${ops}/product-library/templates/${encodeURIComponent(String(templateId))}/distribute`,
  distributionTemplatesExport: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/product-library/templates/export?${query}`
      : `${ops}/product-library/templates/export?${query.toString()}`,

  /** 外部渠道对账导入（CB-036） */
  externalImportTemplates: `${ops}/external-import/templates`,
  externalImportPreview: `${ops}/external-import/preview`,
  externalImportBatches: `${ops}/external-import/batches`,
  externalImportBatch: (batchId: string | number) =>
    `${ops}/external-import/batches/${encodeURIComponent(String(batchId))}`,
  externalImportBatchCommit: (batchId: string | number) =>
    `${ops}/external-import/batches/${encodeURIComponent(String(batchId))}/commit`,
  externalImportFlows: `${ops}/external-import/flows`,
  externalProducts: `${ops}/external-products`,
  externalProductMapping: (externalProductId: string | number) =>
    `${ops}/external-products/${encodeURIComponent(String(externalProductId))}/mapping`,
  /** CB-025：条码查编码中心官方资料（商品建档自动带出名称/品牌/规格） */
  skuBarcodeLookup: (code: string) => `${ops}/skus/barcode-lookup?code=${encodeURIComponent(code)}`,

  /** 补货 / 效期 */
  /** P1 第1批：运营后台备货单管理（CB-104 后台页） */
  prepOrdersList: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/prep-orders?${query}`
      : `${ops}/prep-orders?${query.toString()}`,
  prepOrder: (prepOrderId: string | number) =>
    `${ops}/prep-orders/${encodeURIComponent(String(prepOrderId))}`,
  prepOrdersBatchUpdateItems: `${ops}/prep-orders/batch-update-items`,
  prepOrdersExport: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/prep-orders/export?${query}`
      : `${ops}/prep-orders/export?${query.toString()}`,
  replenishmentSummary: `${ops}/replenishment/summary`,
  replenishmentPlan: `${ops}/replenishment/plan`,
  // CB-018①：按补货建议直接生成补货任务（不经路线规划）；body 可空 { deviceId, assigneeUserId? }
  replenishmentSuggestCreateTask: `${ops}/replenishment/suggest/create-task`,
  replenishmentRoutesExport: `${ops}/replenishment/routes/export`,
  replenishmentRoutes: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/replenishment/routes?${query}`
      : `${ops}/replenishment/routes?${query.toString()}`,
  replenishmentFulfillmentTasks: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/replenishment/fulfillment-tasks?${query}`
      : `${ops}/replenishment/fulfillment-tasks?${query.toString()}`,
  replenishmentRouteCancelEmpty: (routeId: string | number) =>
    `${ops}/replenishment/routes/${encodeURIComponent(String(routeId))}/cancel-empty`,
  /** CB-038 任务级：只取消单张任务，不像路线级那样连带同路线其它任务 */
  replenishmentTaskCancelEmpty: (taskId: string | number) =>
    `${ops}/replenishment/tasks/${encodeURIComponent(String(taskId))}/cancel-empty`,
  /** 批次1运营补救：转派卡死补货任务（已签到先解冻再转） */
  replenishmentTaskReassign: (taskId: string | number) =>
    `${ops}/replenishment/tasks/${encodeURIComponent(String(taskId))}/reassign`,
  /** S-03：批量取消上线前遗留的「无出库单且未上架」开放任务 */
  replenishmentTasksCancelNoOutbound: `${ops}/replenishment/tasks/cancel-no-outbound`,
  /** C3 商品模板（铺货模板）：设备货道陈列存为模板 / 套用（V368） */
  replenishmentReportStaff: (days: number | string) =>
    `${ops}/replenishment-report/staff?days=${encodeURIComponent(String(days))}`,
  /** C2 理货记录台账（老系统 stock_operator_record 对位）：补货任务行粒度只读流水 */
  replenishmentTallyRecords: (query: URLSearchParams) =>
    `${ops}/replenishment-report/tally-records?${query.toString()}`,
  /** 采购对比：采购收货 vs 补货上架/下架，按补货员 × SKU 只读聚合 */
  replenishmentPurchaseCompare: (days: number | string) =>
    `${ops}/replenishment-report/purchase-compare?days=${encodeURIComponent(String(days))}`,
  expiryAlerts: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/expiry/alerts?${query}`
      : `${ops}/expiry/alerts?${query.toString()}`,
  expiryAlertsEnsure: `${ops}/expiry/alerts/ensure`,
  expiryAlertCreateReplenishment: (taskId: string | number) =>
    `${ops}/expiry/alerts/${encodeURIComponent(String(taskId))}/create-replenishment`,
  /** B7 临期批量生成：同柜合并一条路线，逐条结果 */
  expiryAlertsBatchCreate: `${ops}/expiry/alerts/batch-create-replenishment`,

  /** 仓配 / 供应商 / 采购 */
  warehouseList: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/warehouse/list?${query}`
      : `${ops}/warehouse/list?${query.toString()}`,
  warehouseListAll: `${ops}/warehouse/list?${adminCatalogQuery()}`,
  warehouseItem: (warehouseId: string) => `${ops}/warehouse/${encodeURIComponent(warehouseId)}`,
  /** D28-B3/B5：inventory/movements 传 warehouseId、outbounds 传 status——服务端导出跟随页面筛选。 */
  warehouseExport: (tab: string, opts?: { warehouseId?: string; status?: string }) => {
    const q = new URLSearchParams({ tab });
    if (opts?.warehouseId) q.set('warehouseId', opts.warehouseId);
    if (opts?.status) q.set('status', opts.status);
    return `${ops}/warehouse/export?${q.toString()}`;
  },
  warehouseInbound: `${ops}/warehouse/inbound`,
  /** 2026-12-23：仓库手工入库审批（其他入库 / 入库到货位）通过后落库存 */
  warehouseInboundApprovalReview: (docNo: string) =>
    `${ops}/warehouse/inbound-adjustments/${encodeURIComponent(docNo)}/review`,
  /** 入库审批前只读明细（盲批闭合）：拉不到明细前端取消审批 */
  warehouseInboundApprovalDetail: (docNo: string) =>
    `${ops}/warehouse/inbound-adjustments/${encodeURIComponent(docNo)}`,
  /** 入库调整单列表（历史单据查询，服务端真筛选+仓范围下推） */
  warehouseInboundAdjustments: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/warehouse/inbound-adjustments?${query}`
      : `${ops}/warehouse/inbound-adjustments?${query.toString()}`,
  warehouseOutbounds: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/warehouse/outbounds?${query}`
      : `${ops}/warehouse/outbounds?${query.toString()}`,
  warehouseOutboundsAll: `${ops}/warehouse/outbounds?${adminCatalogQuery()}`,
  warehouseOutbound: (outboundId: string | number) =>
    `${ops}/warehouse/outbounds/${encodeURIComponent(String(outboundId))}`,
  warehouseOutboundAction: (outboundId: string | number, action: string) =>
    `${ops}/warehouse/outbounds/${encodeURIComponent(String(outboundId))}/${encodeURIComponent(action)}`,
  warehouseOutboundsCleanupStale: `${ops}/warehouse/outbounds/cleanup-stale`,
  warehouseInTransit: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/warehouse/in-transit?${query}`
      : `${ops}/warehouse/in-transit?${query.toString()}`,
  warehouseInventory: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/warehouse/inventory?${query}`
      : `${ops}/warehouse/inventory?${query.toString()}`,
  warehouseMovements: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/warehouse/movements?${query}`
      : `${ops}/warehouse/movements?${query.toString()}`,
  /**
   * V320 仓库侧近效期预警。
   * 🔴 与 `expiryAlerts`（设备侧，走 PullOffTask）**不是同一份数据** ——
   * 那个只看柜机批次，这个只看仓库库存。
   */
  warehouseExpiryAlerts: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/warehouse/expiry-alerts?${query}`
      : `${ops}/warehouse/expiry-alerts?${query.toString()}`,
  warehouseMonthlyClose: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/warehouse/monthly-close?${query}`
      : `${ops}/warehouse/monthly-close?${query.toString()}`,
  /** 月结「领货」列下钻：件数分别装进了哪台柜、出自哪张出库单，并拆出上柜实收与领而未上。 */
  warehouseMonthlyCloseRestockDetail: (query: URLSearchParams | string) =>
    `${ops}/warehouse/monthly-close/restock-detail?${
      typeof query === 'string' ? query : query.toString()
    }`,
  /** 月结单台账（V327，E7：两步法——生成草稿→审批锁单→逐行处置，CB-017）。 */
  warehouseCloseSheets: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/warehouse/close-sheets?${query}`
      : `${ops}/warehouse/close-sheets?${query.toString()}`,
  warehouseCloseSheetsGenerate: `${ops}/warehouse/close-sheets/generate`,
  warehouseCloseSheet: (closeId: string | number) =>
    `${ops}/warehouse/close-sheets/${encodeURIComponent(String(closeId))}`,
  warehouseCloseSheetApprove: (closeId: string | number) =>
    `${ops}/warehouse/close-sheets/${encodeURIComponent(String(closeId))}/approve`,
  /** 批次2 月结作废：仅 DRAFT，body { reason } 必填（ops:warehouse:edit） */
  warehouseCloseSheetVoid: (closeId: string | number) =>
    `${ops}/warehouse/close-sheets/${encodeURIComponent(String(closeId))}/void`,
  warehouseCloseSheetDispose: (closeId: string | number, lineId: string | number) =>
    `${ops}/warehouse/close-sheets/${encodeURIComponent(String(closeId))}/lines/${encodeURIComponent(String(lineId))}/disposition`,
  /** 草稿阶段行编辑（V348）：实盘修正/摇机·费用抵扣补录/备注。 */
  warehouseCloseSheetLineUpdate: (closeId: string | number, lineId: string | number) =>
    `${ops}/warehouse/close-sheets/${encodeURIComponent(String(closeId))}/lines/${encodeURIComponent(String(lineId))}`,
  /** 财务 18 列导出（V348，xlsx）。 */
  warehouseCloseSheetExport: (closeId: string | number) =>
    `${ops}/warehouse/close-sheets/${encodeURIComponent(String(closeId))}/export`,
  warehouseCloseSheetDrift: (closeId: string | number) =>
    `${ops}/warehouse/close-sheets/${encodeURIComponent(String(closeId))}/drift`,
  warehouseStocktakes: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/warehouse/stocktakes?${query}`
      : `${ops}/warehouse/stocktakes?${query.toString()}`,
  warehouseStocktakesCreate: `${ops}/warehouse/stocktakes`,
  warehouseStocktake: (stocktakeId: string | number) =>
    `${ops}/warehouse/stocktakes/${encodeURIComponent(String(stocktakeId))}`,
  warehouseStocktakeLine: (stocktakeId: string | number, lineId: string | number) =>
    `${ops}/warehouse/stocktakes/${encodeURIComponent(String(stocktakeId))}/lines/${encodeURIComponent(String(lineId))}`,
  /** 盘盈加行（账外实物，空仓建单后入口） */
  warehouseStocktakeSurplusLine: (stocktakeId: string | number) =>
    `${ops}/warehouse/stocktakes/${encodeURIComponent(String(stocktakeId))}/surplus-lines`,
  warehouseStocktakeComplete: (stocktakeId: string | number) =>
    `${ops}/warehouse/stocktakes/${encodeURIComponent(String(stocktakeId))}/complete`,
  /** P2-6：完成并过账（一个动作） */
  warehouseStocktakeCompleteAndAdjust: (stocktakeId: string | number) =>
    `${ops}/warehouse/stocktakes/${encodeURIComponent(String(stocktakeId))}/complete-and-adjust`,
  warehouseStocktakeAdjust: (stocktakeId: string | number) =>
    `${ops}/warehouse/stocktakes/${encodeURIComponent(String(stocktakeId))}/adjust`,
  warehouseStocktakeCancel: (stocktakeId: string | number) =>
    `${ops}/warehouse/stocktakes/${encodeURIComponent(String(stocktakeId))}/cancel`,
  warehouseBins: `${ops}/warehouse/bins`,
  warehouseBinsStock: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/warehouse/bins/stock?${query}`
      : `${ops}/warehouse/bins/stock?${query.toString()}`,
  warehouseBinsStockInbound: `${ops}/warehouse/bins/stock/inbound`,
  warehouseBinsStockMove: `${ops}/warehouse/bins/stock/move`,
  warehouseTransfers: (query?: URLSearchParams | string) => {
    if (query == null || query === '') return `${ops}/warehouse/transfers`;
    const qs = typeof query === 'string' ? query : query.toString();
    return qs ? `${ops}/warehouse/transfers?${qs}` : `${ops}/warehouse/transfers`;
  },
  warehouseTransferShip: (transferId: string | number) =>
    `${ops}/warehouse/transfers/${encodeURIComponent(String(transferId))}/ship`,
  warehouseTransferReceive: (transferId: string | number) =>
    `${ops}/warehouse/transfers/${encodeURIComponent(String(transferId))}/receive`,
  warehouseTransferCancel: (transferId: string | number) =>
    `${ops}/warehouse/transfers/${encodeURIComponent(String(transferId))}/cancel`,
  suppliersList: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/suppliers?${query}`
      : `${ops}/suppliers?${query.toString()}`,
  suppliersListAll: `${ops}/suppliers?${adminCatalogQuery()}`,
  supplier: (supplierId: string) => `${ops}/suppliers/${encodeURIComponent(supplierId)}`,
  suppliersPayables: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/suppliers/payables?${query}`
      : `${ops}/suppliers/payables?${query.toString()}`,
  suppliersPayablesSummary: `${ops}/suppliers/payables/summary`,
  suppliersPayablePay: (payableId: string | number) =>
    `${ops}/suppliers/payables/${encodeURIComponent(String(payableId))}/pay`,
  purchaseOrders: `${ops}/purchase-orders`,
  purchaseOrdersList: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/purchase-orders?${query}`
      : `${ops}/purchase-orders?${query.toString()}`,
  purchaseOrdersReturnable: `${ops}/purchase-orders?${adminCatalogQuery({ returnableOnly: true })}`,
  purchaseOrder: (purchaseOrderId: string | number) =>
    `${ops}/purchase-orders/${encodeURIComponent(String(purchaseOrderId))}`,
  purchaseOrderReview: (purchaseOrderId: string | number) =>
    `${ops}/purchase-orders/${encodeURIComponent(String(purchaseOrderId))}/review`,
  purchaseOrderReceive: (purchaseOrderId: string | number) =>
    `${ops}/purchase-orders/${encodeURIComponent(String(purchaseOrderId))}/receive`,
  /** 取消（作废）采购单：仅 PENDING_APPROVAL / CREATED，body { reason }，已取消幂等。 */
  purchaseOrderCancel: (purchaseOrderId: string | number) =>
    `${ops}/purchase-orders/${encodeURIComponent(String(purchaseOrderId))}/cancel`,
  purchaseReturns: `${ops}/purchase-returns`,
  purchaseReturnSources: (purchaseOrderId: string | number) =>
    `${ops}/purchase-orders/${encodeURIComponent(String(purchaseOrderId))}/return-sources`,
  /** 批次2 采购退货作废：仅 COMPLETED，body { reason } 必填，应付/已退量逆转（ops:procurement:edit） */
  purchaseReturnVoid: (returnId: string | number) =>
    `${ops}/purchase-returns/${encodeURIComponent(String(returnId))}/void`,
  purchaseReturnsList: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/purchase-returns?${query}`
      : `${ops}/purchase-returns?${query.toString()}`,
  procurementSuggestions: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/procurement/suggestions?${query}`
      : `${ops}/procurement/suggestions?${query.toString()}`,
  /** 供应商月度对账单（V326 流水口径，supplierId + month=yyyy-MM）。 */
  supplierReconciliation: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/procurement/reconciliation?${query}`
      : `${ops}/procurement/reconciliation?${query.toString()}`,

  /** 财务 / 资金 / 提现 / 发票 / 线长 */
  financeReport: (days: number | string) =>
    `${ops}/finance/report?days=${encodeURIComponent(String(days))}`,
  financeMarginLocksSolidify: `${ops}/finance/margin-locks/solidify`,
  fundDailyBills: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/fund/daily-bills?${query}`
      : `${ops}/fund/daily-bills?${query.toString()}`,
  fundDailyBillsExport: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/fund/daily-bills/export?${query}`
      : `${ops}/fund/daily-bills/export?${query.toString()}`,
  fundLedger: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/fund/ledger?${query}`
      : `${ops}/fund/ledger?${query.toString()}`,
  /** 平台资金池台账（CB-033）：账户余额 + 流水 + 充值/归集/调整（ops:fund:list / ops:fund:manage） */
  platformFundAccounts: `${ops}/platform-fund/accounts`,
  platformFundFlows: (accountId: string | number, limit = 50) =>
    `${ops}/platform-fund/accounts/${encodeURIComponent(String(accountId))}/flows?limit=${limit}`,
  platformFundRecharge: (accountId: string | number) =>
    `${ops}/platform-fund/accounts/${encodeURIComponent(String(accountId))}/recharge`,
  platformFundSweep: (accountId: string | number) =>
    `${ops}/platform-fund/accounts/${encodeURIComponent(String(accountId))}/sweep`,
  platformFundAdjust: (accountId: string | number) =>
    `${ops}/platform-fund/accounts/${encodeURIComponent(String(accountId))}/adjust`,
  platformFundDisable: (accountId: string | number) =>
    `${ops}/platform-fund/accounts/${encodeURIComponent(String(accountId))}/disable`,
  platformFundEnable: (accountId: string | number) =>
    `${ops}/platform-fund/accounts/${encodeURIComponent(String(accountId))}/enable`,
  settlementBillAdjustments: (billNo: string) =>
    `${ops}/settlement-bills/${encodeURIComponent(billNo)}/adjustments`,
  settlementBillAdjustmentReview: (billNo: string, adjustmentId: string | number) =>
    `${ops}/settlement-bills/${encodeURIComponent(billNo)}/adjustments/${encodeURIComponent(String(adjustmentId))}/review`,
  settlementBillAdjustmentCancel: (billNo: string, adjustmentId: string | number) =>
    `${ops}/settlement-bills/${encodeURIComponent(billNo)}/adjustments/${encodeURIComponent(String(adjustmentId))}/cancel`,
  /** CONFIRMED 月结单候选（调整单查询下拉，ops 端 merchant-settlement-bills） */
  merchantSettlementBills: `${ops}/merchant-settlement-bills`,
  /** 批次2 商户结算单作废：仅 PENDING，body { reason } 必填（ops:merchant-withdraw:review） */
  merchantSettlementBillVoid: (billNo: string) =>
    `${ops}/merchant-settlement-bills/${encodeURIComponent(billNo)}/void`,
  /** 设备租赁闭环（CB-034）：押金收据化 + 月租应收账单（ops:fund:list / ops:rental:manage） */
  rentalDeposits: `${ops}/device-rental/deposits`,
  rentalDepositEvents: (depositId: string | number) =>
    `${ops}/device-rental/deposits/${encodeURIComponent(String(depositId))}/events`,
  rentalDepositDeduct: (depositId: string | number) =>
    `${ops}/device-rental/deposits/${encodeURIComponent(String(depositId))}/deduct`,
  rentalDepositSettle: (depositId: string | number) =>
    `${ops}/device-rental/deposits/${encodeURIComponent(String(depositId))}/settle`,
  /** 批次2 押金作废：仅 HELD 且余额=本金，body { reason } 必填（ops:rental:manage） */
  rentalDepositVoid: (depositId: string | number) =>
    `${ops}/device-rental/deposits/${encodeURIComponent(String(depositId))}/void`,
  rentalBills: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/device-rental/bills?${query}`
      : `${ops}/device-rental/bills?${query.toString()}`,
  rentalBillsGenerate: `${ops}/device-rental/bills/generate`,
  rentalBillMarkPaid: (billId: string | number) =>
    `${ops}/device-rental/bills/${encodeURIComponent(String(billId))}/mark-paid`,
  rentalBillVoid: (billId: string | number) =>
    `${ops}/device-rental/bills/${encodeURIComponent(String(billId))}/void`,
  balanceRefundsList: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/balance-refunds?${query}`
      : `${ops}/balance-refunds?${query.toString()}`,
  balanceRefundReview: (requestId: string | number) =>
    `${ops}/balance-refunds/${encodeURIComponent(String(requestId))}/review`,
  invoicesList: (query: URLSearchParams | string) =>
    typeof query === 'string' ? `${ops}/invoices?${query}` : `${ops}/invoices?${query.toString()}`,
  invoiceIssue: (invoiceId: string | number) =>
    `${ops}/invoices/${encodeURIComponent(String(invoiceId))}/issue`,
  invoiceReject: (invoiceId: string | number) =>
    `${ops}/invoices/${encodeURIComponent(String(invoiceId))}/reject`,
  invoiceDeliver: (invoiceId: string | number) =>
    `${ops}/invoices/${encodeURIComponent(String(invoiceId))}/deliver`,
  invoiceRedFlush: (invoiceId: string | number) =>
    `${ops}/invoices/${encodeURIComponent(String(invoiceId))}/red-flush`,
  lineRoutes: `${ops}/line-routes`,
  lineRouteUpdate: (routeId: string | number) =>
    `${ops}/line-routes/${encodeURIComponent(String(routeId))}`,
  lineRouteArchive: (routeId: string | number) =>
    `${ops}/line-routes/${encodeURIComponent(String(routeId))}/archive`,
  lineRouteMembers: (routeId: string | number) =>
    `${ops}/line-routes/${encodeURIComponent(String(routeId))}/members`,
  lineRouteMemberRemove: (routeId: string | number, memberId: string | number) =>
    `${ops}/line-routes/${encodeURIComponent(String(routeId))}/members/${encodeURIComponent(String(memberId))}`,
  lineRouteChiefManagers: `${ops}/line-routes/chief-managers`,
  lineCommissionMonthlySummary: (month: string) =>
    `${ops}/line-routes/monthly-summary?month=${encodeURIComponent(month)}`,
  // 批次B：补货员钱包列表已分页（PageResult），调用方须传 page/size 并读 items/total
  staffWallets: (page = 0, size = 20, keyword?: string) =>
    `${ops}/staff-wallets?page=${page}&size=${size}${keyword?.trim() ? `&keyword=${encodeURIComponent(keyword.trim())}` : ''}`,
  staffWalletLedger: (staffUserId: string | number) =>
    `${ops}/staff-wallets/${encodeURIComponent(String(staffUserId))}/ledger`,
  staffWalletPayout: (staffUserId: string | number) =>
    `${ops}/staff-wallets/${encodeURIComponent(String(staffUserId))}/payout`,
  machinePayeeBills: `${ops}/machine-payee-bills`,
  machinePayeeBillGenerate: (billMonth: string) =>
    `${ops}/machine-payee-bills/generate?billMonth=${encodeURIComponent(billMonth)}`,
  machinePayeeBillSettle: (billId: string | number) =>
    `${ops}/machine-payee-bills/${encodeURIComponent(String(billId))}/settle`,
  machinePayeeBillVoid: (billId: string | number, reason: string) =>
    `${ops}/machine-payee-bills/${encodeURIComponent(String(billId))}/void?reason=${encodeURIComponent(reason)}`,
  machinePayeeBillConfig: (deviceId: string) =>
    `${ops}/machine-payee-bills/config/${encodeURIComponent(deviceId)}`,
  /** 商户费用台账（V355/V380）：日扣留痕（扣款成功即 SETTLED）+ 人工结清 + 按日期重跑 */
  merchantFeeLedgers: `${ops}/merchant-fee-ledgers`,
  merchantFeeLedgerSettle: (ledgerId: string | number, remark?: string) =>
    `${ops}/merchant-fee-ledgers/${encodeURIComponent(String(ledgerId))}/settle` +
    (remark ? `?remark=${encodeURIComponent(remark)}` : ''),
  /** 批次2 费用台账撤销：仅 PENDING，body { reason } 必填（ops:merchant-withdraw:adjust） */
  merchantFeeLedgerVoid: (ledgerId: string | number) =>
    `${ops}/merchant-fee-ledgers/${encodeURIComponent(String(ledgerId))}/void`,
  merchantFeeLedgerRerun: (feeDate: string) =>
    `${ops}/merchant-fee-ledgers/rerun-daily-fees?feeDate=${encodeURIComponent(feeDate)}`,
  lineManagers: `${ops}/line-managers`,
  lineManagersList: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/line-managers?${query}`
      : `${ops}/line-managers?${query.toString()}`,
  lineManagerDevices: (managerId: string | number) =>
    `${ops}/line-managers/${encodeURIComponent(String(managerId))}/devices`,
  lineManagerAdjust: (managerId: string | number) =>
    `${ops}/line-managers/${encodeURIComponent(String(managerId))}/adjust`,
  lineManagerIdentityVerify: (managerId: string | number) =>
    `${ops}/line-managers/${encodeURIComponent(String(managerId))}/identity-verify`,
  payoutAccountsList: (ownerType: string, ownerId: string | number) =>
    `${ops}/payout-accounts?ownerType=${encodeURIComponent(ownerType)}&ownerId=${encodeURIComponent(String(ownerId))}`,
  payoutAccountCreate: `${ops}/payout-accounts`,
  payoutAccountDefault: (accountId: string | number) =>
    `${ops}/payout-accounts/${encodeURIComponent(String(accountId))}/default`,
  payoutAccountDisable: (accountId: string | number) =>
    `${ops}/payout-accounts/${encodeURIComponent(String(accountId))}/disable`,
  lineManagerLedgers: (managerId: string | number, limit = 50) =>
    `${ops}/line-managers/${encodeURIComponent(String(managerId))}/ledgers?limit=${limit}`,
  lineManagerKpi: (managerId: string | number) =>
    `${ops}/line-managers/${encodeURIComponent(String(managerId))}/kpi`,
  lineManagerWithdraw: (managerId: string | number) =>
    `${ops}/line-managers/${encodeURIComponent(String(managerId))}/withdraw`,
  lineWithdrawsList: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/line-withdraws?${query}`
      : `${ops}/line-withdraws?${query.toString()}`,
  lineWithdrawsPayoutMode: `${ops}/line-withdraws/payout-mode`,
  // V308：出款侧对账（本地自洽口径 —— **未与渠道账单比对**，scope 恒 LOCAL_SELF_CONSISTENT_ONLY）
  payoutReconciliation: (date?: string) =>
    date
      ? `${ops}/merchant-withdraws/payout-reconciliation?date=${encodeURIComponent(date)}`
      : `${ops}/merchant-withdraws/payout-reconciliation`,
  lineWithdrawReview: (requestId: string | number) =>
    `${ops}/line-withdraws/${encodeURIComponent(String(requestId))}/review`,
  lineWithdrawPayout: (requestId: string | number) =>
    `${ops}/line-withdraws/${encodeURIComponent(String(requestId))}/payout`,
  lineWithdrawCancel: (requestId: string | number) =>
    `${ops}/line-withdraws/${encodeURIComponent(String(requestId))}/cancel`,
  linePromoTasks: `${ops}/line-promo-tasks`,
  linePromoTasksList: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/line-promo-tasks?${query}`
      : `${ops}/line-promo-tasks?${query.toString()}`,
  merchantWalletsList: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/merchant-wallets?${query}`
      : `${ops}/merchant-wallets?${query.toString()}`,
  merchantWalletAdjust: (merchantId: string) =>
    `${ops}/merchant-wallets/${encodeURIComponent(merchantId)}/adjust`,
  /** CB-086：欠款名单 CSV（管理端 token 在 sessionStorage，需带鉴权下载） */
  merchantWalletsArrearsCsv: `${ops}/merchant-wallets/arrears.csv`,
  /** CB-086 第 4.1 条：欠款核销（平台兜底，金额由服务端按实际负余额计算） */
  merchantWalletWriteOff: (merchantId: string) =>
    `${ops}/merchant-wallets/${encodeURIComponent(merchantId)}/arrears-writeoff`,
  merchantWalletLedgers: (merchantId: string, limit = 50) =>
    `${ops}/merchant-wallets/${encodeURIComponent(merchantId)}/ledgers?limit=${limit}`,
  merchantWalletWithdraw: (merchantId: string) =>
    `${ops}/merchant-wallets/${encodeURIComponent(merchantId)}/withdraw`,
  merchantWithdrawsList: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/merchant-withdraws?${query}`
      : `${ops}/merchant-withdraws?${query.toString()}`,
  merchantWithdrawsPayoutMode: `${ops}/merchant-withdraws/payout-mode`,
  merchantWithdrawReview: (requestId: string | number) =>
    `${ops}/merchant-withdraws/${encodeURIComponent(String(requestId))}/review`,
  merchantWithdrawPayout: (requestId: string | number) =>
    `${ops}/merchant-withdraws/${encodeURIComponent(String(requestId))}/payout`,
  merchantWithdrawCancel: (requestId: string | number) =>
    `${ops}/merchant-withdraws/${encodeURIComponent(String(requestId))}/cancel`,

  /** RBAC / 部门 */
  rbacRoles: `${ops}/rbac/roles`,
  rbacRole: (roleId: string | number) => `${ops}/rbac/roles/${encodeURIComponent(String(roleId))}`,
  rbacRolePermissions: (roleId: string | number) =>
    `${ops}/rbac/roles/${encodeURIComponent(String(roleId))}/permissions`,
  rbacPermissions: `${ops}/rbac/permissions`,
  rbacPermissionsIncludeInactive: `${ops}/rbac/permissions?includeInactive=true`,
  rbacPermission: (permissionId: string | number) =>
    `${ops}/rbac/permissions/${encodeURIComponent(String(permissionId))}`,
  rbacOperators: `${ops}/rbac/operators`,
  rbacOperatorsList: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/rbac/operators?${query}`
      : `${ops}/rbac/operators?${query.toString()}`,
  rbacOperatorsPage: (page = 0, size = 200) => `${ops}/rbac/operators?page=${page}&size=${size}`,
  rbacOperator: (userId: string | number) =>
    `${ops}/rbac/operators/${encodeURIComponent(String(userId))}`,
  rbacOperatorResetPassword: (userId: string | number) =>
    `${ops}/rbac/operators/${encodeURIComponent(String(userId))}/reset-password`,
  /** C-02：重新生成临时密码并重发短信（旧密码作废） */
  rbacOperatorResendTempPassword: (userId: string | number) =>
    `${ops}/rbac/operators/${encodeURIComponent(String(userId))}/resend-temp-password`,
  rbacUserRoles: (userId: string | number) =>
    `${ops}/rbac/users/${encodeURIComponent(String(userId))}/roles`,
  rbacUserMerchants: (userId: string | number) =>
    `${ops}/rbac/users/${encodeURIComponent(String(userId))}/merchants`,
  /** G2-11 ⑦：按商户反查授权账号（商户列表 → 已授权账号） */
  rbacMerchantUsers: (merchantId: string) =>
    `${ops}/rbac/merchants/${encodeURIComponent(merchantId)}/users`,
  /** G2-11 ⑦：单行回收（只摘这一条绑定，不做自动级联） */
  rbacUserMerchantRevoke: (userId: string | number, merchantId: string) =>
    `${ops}/rbac/users/${encodeURIComponent(String(userId))}/merchants/${encodeURIComponent(merchantId)}`,
  rbacUserDevices: (userId: string | number) =>
    `${ops}/rbac/users/${encodeURIComponent(String(userId))}/devices`,
  rbacMe: `${ops}/rbac/me`,
  rbacMePermissions: `${ops}/rbac/me/permissions`,
  rbacMeNav: `${ops}/rbac/me/nav`,
  rbacMePassword: `${ops}/rbac/me/password`,
  rbacMeAvatar: `${ops}/rbac/me/avatar`,
  rbacMePhoneSmsCode: (phoneNumber: string) =>
    `${ops}/rbac/me/phone-sms-code?phoneNumber=${encodeURIComponent(phoneNumber)}`,
  rbacMeTwoFactorStatus: `${ops}/rbac/me/two-factor/status`,
  rbacMeTwoFactorEnroll: `${ops}/rbac/me/two-factor/enroll`,
  rbacMeTwoFactorConfirm: `${ops}/rbac/me/two-factor/confirm`,
  rbacMeTwoFactorDisable: `${ops}/rbac/me/two-factor/disable`,
  departments: `${ops}/departments`,
  department: (deptId: string | number) =>
    `${ops}/departments/${encodeURIComponent(String(deptId))}`,
  departmentMembers: (deptId: string | number) =>
    `${ops}/departments/${encodeURIComponent(String(deptId))}/members`,
  departmentDelete: (deptId: string | number) =>
    `${ops}/departments/${encodeURIComponent(String(deptId))}/delete`,

  /** 系统配置 / 字典 / 定时任务 / 审批 / 组织 / DevOps / 审计 */
  systemConfigs: `${ops}/system-configs`,
  systemConfig: (configKey: string) => `${ops}/system-configs/${encodeURIComponent(configKey)}`,
  /** F1 策略版本：某键的变更历史（读）与回滚到指定历史版本的变更前值（写） */
  systemConfigHistory: (configKey: string) =>
    `${ops}/system-configs/${encodeURIComponent(configKey)}/history`,
  systemConfigRollback: (configKey: string) =>
    `${ops}/system-configs/${encodeURIComponent(configKey)}/rollback`,
  systemConfigBrandLogo: `${ops}/system-configs/brand-logo`,
  systemConfigAlertTest: `${ops}/system-configs/alert-test`,
  /** 功能开关注册表（权威清单，只读）：驱动「参数配置」页的分组筛选与类型化控件 */
  systemConfigFeatureFlags: `${ops}/system-configs/feature-flags`,
  /** 危险配置双人复核：待复核列表 + 批准/驳回（申请人不能自批，后端三重校验） */
  systemConfigChangeRequestsPending: `${ops}/system-configs/change-requests/pending`,
  systemConfigChangeRequestApprove: (requestId: string | number) =>
    `${ops}/system-configs/change-requests/${encodeURIComponent(String(requestId))}/approve`,
  systemConfigChangeRequestReject: (requestId: string | number) =>
    `${ops}/system-configs/change-requests/${encodeURIComponent(String(requestId))}/reject`,
  dicts: `${ops}/dicts`,
  dictTypes: `${ops}/dicts/types`,
  dictType: (dictType: string) => `${ops}/dicts/types/${encodeURIComponent(dictType)}`,
  dictItems: (dictType: string) => `${ops}/dicts/${encodeURIComponent(dictType)}/items`,
  dictItem: (dictType: string, dictDataId: string | number) =>
    `${ops}/dicts/${encodeURIComponent(dictType)}/items/${encodeURIComponent(String(dictDataId))}`,
  dictItemById: (dictDataId: string | number) =>
    `${ops}/dicts/items/${encodeURIComponent(String(dictDataId))}`,
  /** 字典运行时覆盖（登录后拉取；stores/dict-runtime 消费） */
  dictRuntime: `${API_PREFIX}/dicts/runtime`,
  scheduledTasks: `${ops}/scheduled-tasks`,
  scheduledTask: (taskKey: string) => `${ops}/scheduled-tasks/${encodeURIComponent(taskKey)}`,
  scheduledTaskEnabled: (taskKey: string) =>
    `${ops}/scheduled-tasks/${encodeURIComponent(taskKey)}/enabled`,
  scheduledTaskRun: (taskKey: string) =>
    `${ops}/scheduled-tasks/${encodeURIComponent(taskKey)}/run`,
  approvalsDefinitions: `${ops}/approvals/definitions`,
  approvalsPreviewAssignees: `${ops}/approvals/definitions/preview-assignees`,
  approvalsDefinition: (defId: string | number) =>
    `${ops}/approvals/definitions/${encodeURIComponent(String(defId))}`,
  approvalsInbox: (limit = 15) => `${ops}/approvals/inbox?limit=${limit}`,
  /** R9 拍板：后台手动发起审批实例（零代码使用新建审批流） */
  approvalsInstances: `${ops}/approvals/instances`,
  /** MA-166：大额调账审批（MERCHANT_WALLET_ADJUST）人工审批 */
  merchantWalletAdjustReview: (bizId: string) =>
    `${ops}/merchant-withdraws/wallet-adjustments/${encodeURIComponent(bizId)}/review`,
  /** 2026-12-23：库存盘盈调整单列表 / 审批（通过后生成盘盈凭据入可售库存） */
  inventoryAdjustments: (query: URLSearchParams | string = '') =>
    typeof query === 'string'
      ? `${ops}/inventory-adjustments${query ? `?${query}` : ''}`
      : `${ops}/inventory-adjustments?${query.toString()}`,
  /** 审批前查看盘盈调整单明细（前后值/原因/凭证） */
  inventoryAdjustmentDetail: (docNo: string) =>
    `${ops}/inventory-adjustments/${encodeURIComponent(docNo)}`,
  inventoryAdjustmentReview: (docNo: string) =>
    `${ops}/inventory-adjustments/${encodeURIComponent(docNo)}/review`,
  /** 批次2 库存调整撤回：仅提交人本人且全行 PENDING（ops:replenishment:edit / ops:approval:list） */
  inventoryAdjustmentWithdraw: (docNo: string) =>
    `${ops}/inventory-adjustments/${encodeURIComponent(docNo)}/withdraw`,
  /** C9 已批盘盈 BLOCKED 批次录入实际效期放行：POST { productionDate?, expiryDate } */
  inventoryAdjustmentVerifyExpiry: (docNo: string) =>
    `${ops}/inventory-adjustments/${encodeURIComponent(docNo)}/verify-expiry`,
  /** 审批待办计数（处理人可见性；后端 ApprovalController /tasks/pending-count） */
  approvalsPendingCount: `${ops}/approvals/tasks/pending-count`,
  /** 客服超额度动钱待审批（ops:dispute:money-approve）：列表 + 通过/驳回 { remark } */
  disputeMoneyApprovalsPending: `${ops}/disputes/money-approvals/pending`,
  disputeMoneyApprovalApprove: (actionId: string | number) =>
    `${ops}/disputes/money-approvals/${encodeURIComponent(String(actionId))}/approve`,
  disputeMoneyApprovalReject: (actionId: string | number) =>
    `${ops}/disputes/money-approvals/${encodeURIComponent(String(actionId))}/reject`,
  approvalsTaskRead: (taskId: string | number) =>
    `${ops}/approvals/tasks/${encodeURIComponent(String(taskId))}/read`,
  /** 超管转派待办：POST { toUserId, reason }，仅超级管理员（后端校验，前端仅超管可见入口） */
  approvalsTaskReassign: (taskId: string | number) =>
    `${ops}/approvals/tasks/${encodeURIComponent(String(taskId))}/reassign`,
  approvalsMessageRead: (messageId: string | number) =>
    `${ops}/approvals/messages/${encodeURIComponent(String(messageId))}/read`,
  /** 收件箱批量标已读（替代打开面板时逐条 POST 的 N+1） */
  approvalsInboxRead: `${ops}/approvals/inbox/read`,
  /** B6 独立审批页批量审批：逐条分发各业务 review，权限/节点校验不绕过 */
  approvalsBatchReview: `${ops}/approvals/batch-review`,
  orgTree: `${ops}/org/tree`,
  orgNodes: `${ops}/org/nodes`,
  orgNode: (nodeId: string | number) => `${ops}/org/nodes/${encodeURIComponent(String(nodeId))}`,
  orgNodeToggle: (nodeId: string | number, enabled: boolean) =>
    `${ops}/org/nodes/${encodeURIComponent(String(nodeId))}/toggle?enabled=${enabled}`,
  orgNodeDevices: (nodeId: string | number) =>
    `${ops}/org/nodes/${encodeURIComponent(String(nodeId))}/devices`,
  devopsHub: `${ops}/devops/hub`,
  devopsSonarScan: `${ops}/devops/sonar/scan`,
  /** CB-021④ 敏感操作汇总报表（近 N 天按 action 聚合，只记录不处理） */
  auditSensitiveSummary: (days: number) => `${ops}/audit-logs/sensitive-summary?days=${days}`,
  auditLogsList: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/audit-logs?${query}`
      : `${ops}/audit-logs?${query.toString()}`,

  /** 增长运营 / 广告 */
  growthNotificationsList: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/growth/notifications?${query}`
      : `${ops}/growth/notifications?${query.toString()}`,
  growthNotificationsSend: `${ops}/growth/notifications/send`,
  growthNotificationsBatchDelete: `${ops}/growth/notifications/batch-delete`,
  growthNotification: (notificationId: string | number) =>
    `${ops}/growth/notifications/${encodeURIComponent(String(notificationId))}`,
  /** 投递失败重试（回置 outbox 重投）/ 关闭（确认不再投递） */
  growthNotificationRetry: (notificationId: string | number) =>
    `${ops}/growth/notifications/${encodeURIComponent(String(notificationId))}/retry`,
  growthNotificationClose: (notificationId: string | number) =>
    `${ops}/growth/notifications/${encodeURIComponent(String(notificationId))}/close`,
  /** 增长报表族（此前后端有接口无页面） */
  growthPointsLiability: `${ops}/growth/points-liability`,
  growthCostMonthlyBill: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/growth/growth-cost/monthly-bill?${query}`
      : `${ops}/growth/growth-cost/monthly-bill?${query.toString()}`,
  growthFunnel: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/growth/funnel?${query}`
      : `${ops}/growth/funnel?${query.toString()}`,
  growthRecallBatches: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/growth/recall-batches?${query}`
      : `${ops}/growth/recall-batches?${query.toString()}`,
  growthRecallBatchTargets: (batchId: string | number, query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/growth/recall-batches/${encodeURIComponent(String(batchId))}/targets?${query}`
      : `${ops}/growth/recall-batches/${encodeURIComponent(String(batchId))}/targets?${query.toString()}`,
  disputeSatisfactionReport: (days: number) => `${ops}/disputes/satisfaction-report?days=${days}`,
  growthMemberLevels: `${ops}/growth/member-levels`,
  growthMemberLevelStatus: (levelId: string | number) =>
    `${ops}/growth/member-levels/${encodeURIComponent(String(levelId))}/status`,
  growthPointsRedeem: `${ops}/growth/points-redeem`,
  growthPointsRedeemStatus: (itemId: string | number) =>
    `${ops}/growth/points-redeem/${encodeURIComponent(String(itemId))}/status`,
  growthSkuReviewList: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/growth/sku-review?${query}`
      : `${ops}/growth/sku-review?${query.toString()}`,
  growthSkuReviewRun: (days: number) => `${ops}/growth/sku-review/run?days=${days}`,
  growthSkuReviewDecide: (skuId: string) =>
    `${ops}/growth/sku-review/${encodeURIComponent(skuId)}/decide`,
  growthUserAnalysis: (days: number) => `${ops}/growth/user-analysis?days=${days}`,
  growthUserRecall: `${ops}/growth/user-recall`,
  growthMarketingRoi: (days: number) => `${ops}/growth/marketing-roi?days=${days}`,
  growthMarketingRoiPlacements: (days: number) =>
    `${ops}/growth/marketing-roi/placements?days=${days}`,
  adAssets: `${ops}/ad/assets`,
  adAssetsList: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/ad/assets?${query}`
      : `${ops}/ad/assets?${query.toString()}`,
  adAsset: (assetId: string | number) => `${ops}/ad/assets/${encodeURIComponent(String(assetId))}`,
  adCampaigns: `${ops}/ad/campaigns`,
  adCampaignsList: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/ad/campaigns?${query}`
      : `${ops}/ad/campaigns?${query.toString()}`,
  adCampaign: (campaignId: string | number) =>
    `${ops}/ad/campaigns/${encodeURIComponent(String(campaignId))}`,
  adCampaignLaunch: (campaignId: string | number) =>
    `${ops}/ad/campaigns/${encodeURIComponent(String(campaignId))}/launch`,
  adCampaignStop: (campaignId: string | number) =>
    `${ops}/ad/campaigns/${encodeURIComponent(String(campaignId))}/stop`,

  /** 用户 / 风控 / OTA / 报修 / 场地账单 / 报表 / 对账 / 视觉映射 / 其它 */
  usersList: (query: URLSearchParams | string) =>
    typeof query === 'string' ? `${ops}/users?${query}` : `${ops}/users?${query.toString()}`,
  usersSearchByPhone: (phone: string, page = 0, size = 5) =>
    `${ops}/users?page=${page}&size=${size}&phone=${encodeURIComponent(phone)}`,
  userVerify: (userId: string | number) =>
    `${ops}/users/${encodeURIComponent(String(userId))}/verify`,
  userBalance: (userId: string | number) =>
    `${ops}/users/${encodeURIComponent(String(userId))}/balance`,
  phoneVerifyLogsList: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/phone-verify/logs?${query}`
      : `${ops}/phone-verify/logs?${query.toString()}`,
  phoneVerifyLogs: `${ops}/phone-verify/logs`,
  phoneVerifyLog: (logId: string | number) =>
    `${ops}/phone-verify/logs/${encodeURIComponent(String(logId))}`,
  riskEventsList: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/risk/events?${query}`
      : `${ops}/risk/events?${query.toString()}`,
  riskEventsExport: `${ops}/risk/events/export`,
  riskEventDispose: (eventId: string | number) =>
    `${ops}/risk/events/${encodeURIComponent(String(eventId))}/dispose`,
  riskRuntimeConfig: `${ops}/risk/runtime-config`,
  riskBlacklist: `${ops}/risk/blacklist`,
  riskBlacklistList: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/risk/blacklist?${query}`
      : `${ops}/risk/blacklist?${query.toString()}`,
  riskBlacklistExport: `${ops}/risk/blacklist/export`,
  riskBlacklistUser: (userId: string | number) =>
    `${ops}/risk/blacklist/${encodeURIComponent(String(userId))}`,
  otaReleases: `${ops}/ota/releases`,
  otaReleasesList: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/ota/releases?${query}`
      : `${ops}/ota/releases?${query.toString()}`,
  otaReleaseUnpublish: (releaseId: string | number) =>
    `${ops}/ota/releases/${encodeURIComponent(String(releaseId))}/unpublish`,
  /** 设备升级进度列表（O2）；status 省略即不过滤。 */
  otaReports: (query?: URLSearchParams | string) => {
    if (!query) return `${ops}/ota/reports`;
    const qs = typeof query === 'string' ? query : query.toString();
    return qs ? `${ops}/ota/reports?${qs}` : `${ops}/ota/reports`;
  },
  repairTickets: `${ops}/repair-tickets`,
  repairTicketsList: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/repair-tickets?${query}`
      : `${ops}/repair-tickets?${query.toString()}`,
  repairTicketsBatchAssign: `${ops}/repair-tickets/batch-assign`,
  repairTicketsByDevice: (deviceId: string, limit = 5) =>
    `${ops}/repair-tickets/by-device/${encodeURIComponent(deviceId)}?limit=${limit}`,
  repairTicket: (ticketId: string | number) =>
    `${ops}/repair-tickets/${encodeURIComponent(String(ticketId))}`,
  repairTicketTransition: (ticketId: string | number) =>
    `${ops}/repair-tickets/${encodeURIComponent(String(ticketId))}/transition`,
  siteContractsList: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/site-contracts?${query}`
      : `${ops}/site-contracts?${query.toString()}`,
  siteContract: (contractOrDeviceId: string | number) =>
    `${ops}/site-contracts/${encodeURIComponent(String(contractOrDeviceId))}`,
  siteContractRentSplitRules: (contractId: string | number) =>
    `${ops}/site-contracts/${encodeURIComponent(String(contractId))}/rent-split-rules`,
  siteContractRentBillsGenerate: (contractId: string | number) =>
    `${ops}/site-contracts/${encodeURIComponent(String(contractId))}/rent-bills/generate`,
  siteRentBillsList: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/site-rent-bills?${query}`
      : `${ops}/site-rent-bills?${query.toString()}`,
  siteRentBillsGenerate: `${ops}/site-rent-bills/generate`,
  siteRentBillPay: (billId: string | number) =>
    `${ops}/site-rent-bills/${encodeURIComponent(String(billId))}/pay`,
  siteRentBillVoid: (billId: string | number) =>
    `${ops}/site-rent-bills/${encodeURIComponent(String(billId))}/void`,
  deviceDataFeeBillsList: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/device-data-fee-bills?${query}`
      : `${ops}/device-data-fee-bills?${query.toString()}`,
  deviceDataFeeBillsGenerate: `${ops}/device-data-fee-bills/generate`,
  deviceDataFeeBillPay: (billId: string | number) =>
    `${ops}/device-data-fee-bills/${encodeURIComponent(String(billId))}/pay`,
  deviceDataFeeBillVoid: (billId: string | number) =>
    `${ops}/device-data-fee-bills/${encodeURIComponent(String(billId))}/void`,
  reportsDevicesList: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/reports/devices?${query}`
      : `${ops}/reports/devices?${query.toString()}`,
  // CB-018①：柜机×日营收序列（days 档位 7/30/90；deviceId 可选深链单台设备）
  reportsDevicesDailyRevenue: (deviceId?: string, days = 7) => {
    const q = new URLSearchParams({ days: String(days) });
    if (deviceId) q.set('deviceId', deviceId);
    return `${ops}/reports/devices/daily-revenue?${q.toString()}`;
  },
  reportsStockHealthList: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/reports/stock-health?${query}`
      : `${ops}/reports/stock-health?${query.toString()}`,
  reportsStockHealthExport: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/reports/stock-health/export?${query}`
      : `${ops}/reports/stock-health/export?${query.toString()}`,
  /** P1 第1批：滞销/风险货柜 + 首页排行榜（CB-110） */
  slowMoverConfig: `${ops}/reports/slow-mover-config`,
  slowMoversList: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/reports/slow-movers?${query}`
      : `${ops}/reports/slow-movers?${query.toString()}`,
  cabinetRiskList: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/reports/cabinet-risk?${query}`
      : `${ops}/reports/cabinet-risk?${query.toString()}`,
  dashboardRankings: (days: number, limit = 5) =>
    `${ops}/dashboard/rankings?days=${encodeURIComponent(String(days))}&limit=${encodeURIComponent(String(limit))}`,
  /** 补货记录明细导出（服务端整表，字段按系统实际补货行；query: fromDate/toDate=YYYY-MM-DD） */
  replenishmentRecordsExport: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/replenishment-records/export?${query}`
      : `${ops}/replenishment-records/export?${query.toString()}`,
  /** 销售汇总导出（服务端整表，字段按系统实际销售汇总；query: fromDate/toDate=YYYY-MM-DD） */
  salesSummaryExport: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/sales-summary/export?${query}`
      : `${ops}/sales-summary/export?${query.toString()}`,
  inventoryWriteOff: `${ops}/inventory/write-off`,
  /**
   * V311 配套：待索赔台账（缺口 #4 方案 C）。
   *
   * 🔴 只列「责任方非空 **且** 索赔额 > 0」的记录 —— 只有两项都填了才算**可追偿的主张**。
   * 缺任一项的仍留在 `inventory_write_off`（可查、可补），但不该出现在「要向人追钱」的
   * 清单里：混进来会让清单虚高、真正要追的钱被淹没。
   */
  inventoryWriteOffClaims: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/inventory/write-off/claims?${query}`
      : `${ops}/inventory/write-off/claims?${query.toString()}`,
  /** 待索赔台账按责任方汇总（谁该赔多少钱）。 */
  /** 货损率只读报表（按柜/人/月，报损成本/销售出库成本） */
  inventoryLossRate: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/inventory/write-off/loss-rate?${query}`
      : `${ops}/inventory/write-off/loss-rate?${query.toString()}`,
  inventoryWriteOffClaimsSummary: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/inventory/write-off/claims/summary?${query}`
      : `${ops}/inventory/write-off/claims/summary?${query.toString()}`,
  salesReportsList: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/sales-reports?${query}`
      : `${ops}/sales-reports?${query.toString()}`,
  salesReportsExport: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/sales-reports/export?${query}`
      : `${ops}/sales-reports/export?${query.toString()}`,
  reconciliationList: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/reconciliation?${query}`
      : `${ops}/reconciliation?${query.toString()}`,
  reconciliationRun: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/reconciliation/run?${query}`
      : `${ops}/reconciliation/run?${query.toString()}`,
  /** B14 一键跑全部渠道（WECHAT/ALIPAY），逐渠道结果 */
  reconciliationRunAll: (date: string) =>
    `${ops}/reconciliation/run-all?date=${encodeURIComponent(date)}`,
  reconciliation: (reconId: string | number) =>
    `${ops}/reconciliation/${encodeURIComponent(String(reconId))}`,
  consistencyFailures: `${ops}/consistency/failures`,
  consistencyRun: `${ops}/consistency/run`,
  consistencyFix: (failureId: string | number) =>
    `${ops}/consistency/${encodeURIComponent(String(failureId))}/fix`,
  analyticsFootfall: (days: number, deviceLimit = 50, skuLimit = 20) =>
    `${ops}/analytics/footfall?days=${days}&deviceLimit=${deviceLimit}&skuLimit=${skuLimit}`,
  /**
   * 地址 → 坐标。
   * 🔴 `city` / `district` 必须带上：不给定时高德全国模糊匹配，实测会把
   * 「测试门店」解析到广东省梅州市兴宁市。带上行政区后越界会被后端拒绝。
   */
  geoGeocode: (address: string, city?: string, district?: string) => {
    const q = new URLSearchParams({ address });
    if (city) q.set('city', city);
    if (district) q.set('district', district);
    return `${ops}/geo/geocode?${q.toString()}`;
  },
  /** 行政区划下一级（省 / 市 / 区），`parent` 留空取省级 */
  geoDistricts: (parent?: string) =>
    `${ops}/geo/districts${parent ? `?parent=${encodeURIComponent(parent)}` : ''}`,
  geoStatus: `${ops}/geo/status`,
  deviceOpsEventsList: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/device-ops/events?${query}`
      : `${ops}/device-ops/events?${query.toString()}`,
  rechargesList: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${ops}/recharges?${query}`
      : `${ops}/recharges?${query.toString()}`,
  rechargeRefund: (orderId: string) => `${ops}/recharge/${encodeURIComponent(orderId)}/refund`,

  /**
   * 争议 / 补货开门（路径在 `/api/v2/ops/...`，**不**在 `/ops/admin` 下）。
   * A-P2-005 扩展：钱/柜门写路径同样必须走本目录，禁止 views 裸字面量（debt-tracker D1）。
   */
  disputesList: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${API_PREFIX}/ops/disputes?${query}`
      : `${API_PREFIX}/ops/disputes?${query.toString()}`,
  dispute: (ticketId: string) => `${API_PREFIX}/ops/disputes/${encodeURIComponent(ticketId)}`,
  /** 运营手动建争议单（客服代建，ops:dispute:resolve） */
  disputeCreate: `${API_PREFIX}/ops/disputes`,
  disputeClaim: (ticketId: string) =>
    `${API_PREFIX}/ops/disputes/${encodeURIComponent(ticketId)}/claim`,
  /** B4 批量领取/归档（关闭已解决），逐条结果 */
  disputesBatchClaim: `${API_PREFIX}/ops/disputes/batch-claim`,
  disputesBatchClose: `${API_PREFIX}/ops/disputes/batch-close`,
  disputeResolve: (ticketId: string) =>
    `${API_PREFIX}/ops/disputes/${encodeURIComponent(ticketId)}/resolve`,
  disputeClose: (ticketId: string) =>
    `${API_PREFIX}/ops/disputes/${encodeURIComponent(ticketId)}/close`,
  disputeReopen: (ticketId: string) =>
    `${API_PREFIX}/ops/disputes/${encodeURIComponent(ticketId)}/reopen`,
  /**
   * 第六轮【售后客服】新端点在 `/ops/admin/disputes` 下（与旧争议路径并存，勿混用）：
   * 证据包 / 回复消费者 / 历史聚合。字段契约见 utils/dispute-support 归一层。
   */
  disputeEvidence: (ticketId: string) => `${ops}/disputes/${encodeURIComponent(ticketId)}/evidence`,
  disputeReply: (ticketId: string) => `${ops}/disputes/${encodeURIComponent(ticketId)}/reply`,
  disputeRelated: (ticketId: string) => `${ops}/disputes/${encodeURIComponent(ticketId)}/related`,
  restockOpenDoor: `${API_PREFIX}/ops/restock/open-door`,

  /**
   * 券 / 活动 / 公告 / 反馈（路径不在 `/ops/admin` 下）。
   * debt-tracker D2 / lessons #115：views 禁止再散落同款裸字面量。
   */
  couponDefinitionsList: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${API_PREFIX}/coupons/definitions?${query}`
      : `${API_PREFIX}/coupons/definitions?${query.toString()}`,
  couponDefinitionsActive: `${API_PREFIX}/coupons/definitions?${adminCatalogQuery({ status: 'ACTIVE' })}`,
  couponDefinitionsCatalog: `${API_PREFIX}/coupons/definitions?${adminCatalogQuery()}`,
  couponDefinitions: `${API_PREFIX}/coupons/definitions`,
  couponDefinition: (couponDefId: string | number) =>
    `${API_PREFIX}/coupons/definitions/${encodeURIComponent(String(couponDefId))}`,
  couponDefinitionStatus: (couponDefId: string | number, status: string) =>
    `${API_PREFIX}/coupons/definitions/${encodeURIComponent(String(couponDefId))}/status?status=${encodeURIComponent(status)}`,
  /** CB-106 券范围线长下拉（精简字段，权限沿用 ops:coupon:list） */
  couponLineManagerOptions: (keyword = '') =>
    keyword.trim()
      ? `${API_PREFIX}/coupons/definitions/line-managers?keyword=${encodeURIComponent(keyword.trim())}`
      : `${API_PREFIX}/coupons/definitions/line-managers`,
  couponIssue: `${API_PREFIX}/coupons/issue`,
  couponBatchIssue: `${API_PREFIX}/coupons/batch-issue`,
  /** 批次2 已发券撤销：仅 UNUSED，body { reason } 必填（ops:coupon:create / ops:coupon:issue） */
  couponUserCouponRevoke: (couponId: string | number) =>
    `${API_PREFIX}/coupons/user-coupons/${encodeURIComponent(String(couponId))}/revoke`,

  promotionsList: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${API_PREFIX}/ops/promotions?${query}`
      : `${API_PREFIX}/ops/promotions?${query.toString()}`,
  promotionsOptions: `${API_PREFIX}/ops/promotions?${adminOptionsQuery()}`,
  promotions: `${API_PREFIX}/ops/promotions`,
  promotion: (activityId: string | number) =>
    `${API_PREFIX}/ops/promotions/${encodeURIComponent(String(activityId))}`,
  promotionLaunch: (activityId: string | number) =>
    `${API_PREFIX}/ops/promotions/${encodeURIComponent(String(activityId))}/launch`,
  promotionStop: (activityId: string | number) =>
    `${API_PREFIX}/ops/promotions/${encodeURIComponent(String(activityId))}/stop`,
  /** CB-082 活动展示位：banner 必选，开门前/关门后弹窗二选一 */
  promotionPlacements: (activityId: string | number) =>
    `${API_PREFIX}/ops/promotions/${encodeURIComponent(String(activityId))}/placements`,
  /**
   * 活动选品下拉（2026-12-15 审查 P1-2）：营销域自己的只读入口，权限 ops:promotion:list。
   *
   * <p>原先取 `skusCatalogPage`（商品管理端点，要 ops:sku:list）⇒ 只有营销权限的角色
   * 打不开活动、选不了品；改指争议/异常专用的 `/api/v2/ops/skus` 也不通（它要
   * ops:dispute|ops:exception:handle）。返回**裸数组**，且只有 skuId/skuName/priceCents/status。
   */
  promotionSkuOptions: `${API_PREFIX}/ops/promotions/skus`,
  /** CB-106 活动范围线长下拉（精简字段，权限沿用 ops:promotion:list） */
  promotionLineManagerOptions: (keyword = '') =>
    keyword.trim()
      ? `${API_PREFIX}/ops/promotions/line-managers?keyword=${encodeURIComponent(keyword.trim())}`
      : `${API_PREFIX}/ops/promotions/line-managers`,

  announcementsList: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${API_PREFIX}/ops/announcements?${query}`
      : `${API_PREFIX}/ops/announcements?${query.toString()}`,
  announcements: `${API_PREFIX}/ops/announcements`,
  /** 公告 CSV 批量导入：整批事务（ops:announcement:import，已发布行另需 publish） */
  announcementImport: `${API_PREFIX}/ops/announcements/import`,
  announcement: (announceId: string | number) =>
    `${API_PREFIX}/ops/announcements/${encodeURIComponent(String(announceId))}`,
  announcementPublish: (announceId: string | number) =>
    `${API_PREFIX}/ops/announcements/${encodeURIComponent(String(announceId))}/publish`,
  announcementArchive: (announceId: string | number) =>
    `${API_PREFIX}/ops/announcements/${encodeURIComponent(String(announceId))}/archive`,
  /** 批次2 公告软删：仅 DRAFT/ARCHIVED（已发布须先归档），可恢复（ops:announcement:edit） */
  announcementDelete: (announceId: string | number) =>
    `${API_PREFIX}/ops/announcements/${encodeURIComponent(String(announceId))}/delete`,
  /** 批次2 公告恢复为草稿：仅 ARCHIVED/DELETED（ops:announcement:edit） */
  announcementRestore: (announceId: string | number) =>
    `${API_PREFIX}/ops/announcements/${encodeURIComponent(String(announceId))}/restore`,

  feedbackList: (query: URLSearchParams | string) =>
    typeof query === 'string'
      ? `${API_PREFIX}/ops/feedback?${query}`
      : `${API_PREFIX}/ops/feedback?${query.toString()}`,
  feedback: (feedbackId: string | number) =>
    `${API_PREFIX}/ops/feedback/${encodeURIComponent(String(feedbackId))}`,
  feedbackReply: (feedbackId: string | number) =>
    `${API_PREFIX}/ops/feedback/${encodeURIComponent(String(feedbackId))}/reply`,

  // 审计 P2-14 漏网收口（原为视图/Store 内裸字面量）
  opsBranding: `${API_PREFIX}/public/ops-branding`,
  /** 消费者端公开配置（匿名可读）：含 consumer.service_phone，带样式贴码取客服电话用 */
  publicConsumerConfig: `${API_PREFIX}/public/consumer-config`
} as const;

/** 门禁扫描用：这些字面量不得再出现在 views/composables（endpoints.ts 除外）。 */
export const ADMIN_ENDPOINT_PILOT_LITERALS = [
  '/api/v2/ops/admin/stats',
  '/api/v2/ops/admin/workbench',
  '/api/v2/ops/admin/workbench-bundle',
  '/api/v2/ops/admin/data-scope',
  '/api/v2/ops/admin/sla',
  '/api/v2/ops/admin/finance/stats',
  '/api/v2/ops/admin/finance/',
  '/api/v2/ops/admin/device-availability-kpi',
  '/api/v2/ops/admin/devices/ref',
  '/api/v2/ops/admin/devices',
  '/api/v2/ops/admin/exceptions',
  '/api/v2/ops/admin/orders',
  '/api/v2/ops/admin/sessions',
  '/api/v2/ops/admin/merchants',
  '/api/v2/ops/admin/merchant-onboarding',
  '/api/v2/ops/admin/skus',
  '/api/v2/ops/admin/sku-vision',
  '/api/v2/ops/admin/replenishment/',
  '/api/v2/ops/admin/replenishment-report',
  '/api/v2/ops/admin/expiry',
  '/api/v2/ops/admin/warehouse',
  '/api/v2/ops/admin/suppliers',
  '/api/v2/ops/admin/purchase-orders',
  '/api/v2/ops/admin/purchase-returns',
  '/api/v2/ops/admin/procurement',
  '/api/v2/ops/admin/fund',
  '/api/v2/ops/admin/balance-refunds',
  '/api/v2/ops/admin/batch-refunds',
  '/api/v2/ops/admin/invoices',
  '/api/v2/ops/admin/line-managers',
  '/api/v2/ops/admin/line-withdraws',
  '/api/v2/ops/admin/line-promo-tasks',
  '/api/v2/ops/admin/merchant-wallets',
  '/api/v2/ops/admin/merchant-withdraws',
  '/api/v2/ops/admin/rbac',
  '/api/v2/ops/admin/departments',
  '/api/v2/ops/admin/system-configs',
  '/api/v2/ops/admin/dicts',
  '/api/v2/ops/admin/scheduled-tasks',
  '/api/v2/ops/admin/approvals',
  '/api/v2/ops/admin/org',
  '/api/v2/ops/admin/devops',
  '/api/v2/ops/admin/audit-logs',
  '/api/v2/ops/admin/growth',
  '/api/v2/ops/admin/ad',
  '/api/v2/ops/admin/users',
  '/api/v2/ops/admin/phone-verify',
  '/api/v2/ops/admin/risk',
  '/api/v2/ops/admin/ota',
  '/api/v2/ops/admin/repair-tickets',
  '/api/v2/ops/admin/site-contracts',
  '/api/v2/ops/admin/site-rent-bills',
  '/api/v2/ops/admin/device-data-fee-bills',
  '/api/v2/ops/admin/reports',
  '/api/v2/ops/admin/inventory',
  '/api/v2/ops/admin/inventory-adjustments',
  '/api/v2/ops/admin/sales-reports',
  '/api/v2/ops/admin/reconciliation',
  '/api/v2/ops/admin/consistency',
  '/api/v2/ops/admin/analytics',
  '/api/v2/ops/admin/geo',
  '/api/v2/ops/admin/device-ops',
  '/api/v2/ops/admin/recharges',
  '/api/v2/ops/admin/recharge',
  // 非 /ops/admin 前缀：争议与补货开门（debt-tracker D1 / lessons #115）
  '/api/v2/ops/disputes',
  '/api/v2/ops/admin/disputes',
  '/api/v2/ops/restock/open-door',
  // 券 / 活动 / 公告 / 反馈（debt-tracker D2）
  '/api/v2/coupons',
  '/api/v2/ops/promotions',
  '/api/v2/ops/announcements',
  '/api/v2/ops/feedback'
] as const;
