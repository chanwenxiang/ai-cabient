export interface ApiResponse<T> {
  code: number;
  message: string;
  data: T;
}

/**
 * @deprecated 优先使用 OpenApiPageResultOf&lt;T&gt; 或具体 OpenApiPageResult*（springdoc 分页壳）。
 */
export interface PageResult<T> {
  items: T[];
  total: number;
  page: number;
  size: number;
}

export interface LoginResponse {
  token: string;
  userId: string;
  expiresInSeconds?: number;
  serverBootEpoch?: number;
  /** 服务端已写入 HttpOnly 会话 Cookie 时，浏览器端无需持久化 token */
  cookieEnabled?: boolean;
  /** 密码已通过但需完成双因子认证；token 为短时 challenge，须调用 2FA 完成登录 */
  twoFactorRequired?: boolean;
  /** 首登强制改密：当前为系统下发的临时密码，须先改密才能进入业务（服务端 AuthInterceptor 同步硬拦） */
  mustChangePassword?: boolean;
}

export interface TwoFactorEnroll {
  secret: string;
  otpauthUri: string;
  recoveryCodes: string[];
}

export interface TwoFactorStatus {
  enabled: boolean;
}

export interface DeviceTempPlanEntry {
  entryId?: number;
  startMinute: number;
  targetTempC: number;
}

export interface DeviceTempPlan {
  deviceId: string;
  enabled: boolean;
  entries: DeviceTempPlanEntry[];
}

export interface DeviceEnvReading {
  deviceId: string;
  metricType: string;
  value: number;
  reportedAt?: string;
}

export interface MediaAssetDto {
  assetId: number;
  title: string;
  assetType: string;
  storageUri?: string;
  previewUrl?: string;
  durationSeconds: number;
  status: string;
  createdAt?: string;
}

export interface ScreenContentItemDto {
  assetId: number;
  title: string;
  assetType: string;
  storageUri?: string;
  durationSeconds: number;
  playUrl?: string;
}

export interface ScreenContentDto {
  campaignId?: number | null;
  campaignName?: string | null;
  items: ScreenContentItemDto[];
}

export interface FootfallOverview {
  totalOpens: number;
  totalPaidOrders: number;
  revenueCents: number;
  conversionRate: number;
  avgOrderValueCents: number;
  repeatBuyers: number;
  deviceCount: number;
}

export interface FootfallDevice {
  deviceId: string;
  deviceName: string;
  opens: number;
  orders: number;
  revenueCents: number;
  conversionRate: number;
  revenuePerDeviceCents: number;
}

export interface HourlyHeat {
  hour: number;
  orders: number;
  revenueCents: number;
}

export interface SkuHeat {
  skuId: string;
  skuName: string;
  qtySold: number;
  revenueCents: number;
}

export interface FootfallAnalytics {
  overview: FootfallOverview;
  devices: FootfallDevice[];
  hourly: HourlyHeat[];
  topSkus: SkuHeat[];
}

export interface OrgNodeDto {
  nodeId: number;
  parentId?: number;
  name: string;
  nodeType: string;
  sortOrder: number;
  enabled: boolean;
  deviceIds: string[];
  children: OrgNodeDto[];
}

export interface SiteContractDto {
  contractId: number;
  deviceId: string;
  deviceName: string;
  siteName: string;
  address?: string;
  landlordName?: string;
  landlordPhone?: string;
  startDate?: string;
  endDate?: string;
  monthlyFeeCents: number;
  status: string;
  remark?: string;
  updatedAt?: string;
}

/** 场地租金应付账单（出账台账，标记已付不自动打款） */
export interface SiteRentBillDto {
  billId: number;
  contractId: number;
  deviceId: string;
  siteName: string;
  billMonth: string;
  partyType: string;
  partyId?: string;
  shareBps: number;
  fixedCents: number;
  baseFeeCents: number;
  amountCents: number;
  status: string;
  paidAt?: string;
  remark?: string;
  createdAt?: string;
  updatedAt?: string;
}

/** 柜机流量费月结应付账单 */
export interface DeviceDataFeeBillDto {
  billId: number;
  deviceId: string;
  deviceName?: string;
  merchantId?: string;
  billMonth: string;
  amountCents: number;
  status: string;
  paidAt?: string;
  remark?: string;
  createdAt?: string;
  updatedAt?: string;
}

export interface AdCampaignDto {
  campaignId: number;
  name: string;
  status: string;
  deviceScope: string;
  /** V296/P3-6：投放端 CABINET_SCREEN | MINI_PROGRAM */
  channel?: string;
  /** V296/P3-6：小程序轮播位点击深链 */
  linkUrl?: string | null;
  startAt?: string;
  endAt?: string;
  assetIds: number[];
  deviceIds: string[];
  createdAt?: string;
  updatedAt?: string;
  impressionCount?: number;
  completeCount?: number;
}

/** @deprecated 使用 OpenApiAdminDeviceDto（springdoc AdminDeviceDto） */
export type DeviceInfo = import('./generated/admin-models').OpenApiAdminDeviceDto;

/**
 * 商户端柜机列表读模型。
 *
 * `/api/v2/merchant/devices` **实际返回的是 `MerchantDeviceDto`**（含 `oosSkuCount` /
 * `lowStockSkuCount` / `lifecycleStatus` / `firmwareVersion` / `salesLockReason` / `routeCode`），
 * 此前 `merchant-api.ts` 把它错标成 `DeviceInfo`（= `AdminDeviceDto`），导致
 * `devices.vue` 读这些字段时 vue-tsc 报「类型无公共属性」——运行时是对的，类型是错的。
 * （字段名自第十八刀/第二十一刀起为 SKU 语义计数，旧的货道名计数已全仓删除——
 * 这行刻意不写旧字段名，好让「grep 旧名 = 0」能当作退场判据用。）
 */
export type MerchantDeviceInfo =
  import('./generated/openapi').components['schemas']['MerchantDeviceDto'];

/** 我的邀请摘要（营销 2：邀请码 + 已邀请人数 + 已结算人数；`GET /api/v2/member/invite/me`） */
export type OpenApiMemberInviteSummaryDto =
  import('./generated/openapi').components['schemas']['MemberInviteSummaryDto'];

/** 商户柜机设置读模型（`GET .../devices/{id}/settings`） */
export type OpenApiMerchantDeviceSettingsDto =
  import('./generated/openapi').components['schemas']['MerchantDeviceSettingsDto'];

/** 商户柜机设置写请求（`PATCH .../devices/{id}/settings`） */
export type OpenApiUpdateMerchantDeviceSettingsRequest =
  import('./generated/openapi').components['schemas']['UpdateMerchantDeviceSettingsRequest'];

/** 柜机详情 KPI 汇总（`GET .../devices/{id}/sales-summary`，CB-050） */
export type OpenApiMerchantDeviceSalesSummaryDto =
  import('./generated/openapi').components['schemas']['MerchantDeviceSalesSummaryDto'];

/** 柜机完整详情（`GET .../devices/{id}`，device=AdminDeviceDto 含场景/上下线时间/信号强度） */
export type OpenApiDeviceDetailDto =
  import('./generated/openapi').components['schemas']['DeviceDetailDto'];

/** 商户备货单列表行（`GET /api/v2/merchant/prep-orders`，CB-104） */
export type OpenApiMerchantPrepOrderDto =
  import('./generated/openapi').components['schemas']['MerchantPrepOrderDto'];

/**
 * 商户备货单列表信封（CB-104，2026-12-15 审查 P2-1）：items 单页最多 200 张，
 * total 是范围全量、truncated 说明窗口是否被截断。
 */
export type OpenApiMerchantPrepOrderListDto =
  import('./generated/openapi').components['schemas']['MerchantPrepOrderListDto'];

/** 商户备货单详情（`GET /api/v2/merchant/prep-orders/{id}`，CB-104） */
export type OpenApiMerchantPrepOrderDetailDto =
  import('./generated/openapi').components['schemas']['MerchantPrepOrderDetailDto'];

/** 商户备货单明细行（CB-104：图/条码/当前库存/上次配货后/容量/建议/确认/核对） */
export type OpenApiMerchantPrepOrderItemDto =
  import('./generated/openapi').components['schemas']['MerchantPrepOrderItemDto'];

/** 备货单跨单汇总（CB-104「汇总」：全部未撤销单按 SKU 合并，含单数/柜数/种数/合计） */
export type OpenApiMerchantPrepSummaryDto =
  import('./generated/openapi').components['schemas']['MerchantPrepSummaryDto'];

/** 备货汇总行（CB-104：合计确认量 + 涉及单数 + 涉及柜机） */
export type OpenApiMerchantPrepSummaryItemDto =
  import('./generated/openapi').components['schemas']['MerchantPrepSummaryItemDto'];

/** 备货单保存请求（全量替换，CB-104） */
export type OpenApiMerchantPrepOrderSaveRequest =
  import('./generated/openapi').components['schemas']['MerchantPrepOrderSaveRequest'];

/** 备货单保存单行（skuId + 确认值 + 核对标记，CB-104） */
export type OpenApiMerchantPrepOrderItemUpdate =
  import('./generated/openapi').components['schemas']['MerchantPrepOrderItemUpdate'];

/** 设备控制指令结果（`POST .../devices/{id}/commands`，CB-050 商户端白名单 LOCK/UNLOCK/REBOOT） */
export type OpenApiDeviceOpsCommandResultDto =
  import('./generated/openapi').components['schemas']['DeviceOpsCommandResultDto'];

/** 开门柜盘点提交（`POST .../devices/{id}/door-stocktake`，2026-10-28） */
export type MerchantDoorStocktakeRequest =
  import('./generated/openapi').components['schemas']['MerchantDoorStocktakeRequest'];

/** 开门柜盘点提交结果（逐行前后账面与差值） */
export type MerchantDoorStocktakeResult =
  import('./generated/openapi').components['schemas']['MerchantDoorStocktakeResult'];

/** 理货记录-配货分页（CB-050 扩展） */
export type OpenApiPageResultTallyRecordRowDto =
  import('./generated/openapi').components['schemas']['PageResultTallyRecordRowDto'];

/** 理货记录-盘点分页（AISLE_AUDIT 事件，CB-050 扩展） */
export type OpenApiPageResultDeviceOpsEventDto =
  import('./generated/openapi').components['schemas']['PageResultDeviceOpsEventDto'];

/** 可切换组织（绑定商户 + 下级树，CB-050 扩展） */
export type MerchantOrgDto = import('./generated/openapi').components['schemas']['MerchantOrgDto'];

/** 将邑采集模式状态（`GET .../devices/{id}/jiangyi/gather/status`，CB-023 商户端补充）：
 * bound=false 表示非将邑绑定柜机（前端隐藏入口），gatherLocked=true 表示营业开门已被 409 闸断 */
export type OpenApiMerchantGatherStatusDto =
  import('./generated/openapi').components['schemas']['MerchantGatherStatusDto'];

/** 商户「学习进度」只读聚合（`GET .../devices/{id}/jiangyi/gather/training-status`，CB-023）：
 * 只读本地学习票据（不读厂商云）；一次 §4.4.3 调用可扇出多 SKU，items 逐条列状态，
 * PENDING=等待将邑回调（回调前柜机采集锁保持） */

/** 商户「缺货巡柜」聚合行（货道级统一口径，缺口=建议 headroom，2026-10-15） */
export type OpenApiMerchantShortageSummaryDto =
  import('./generated/openapi').components['schemas']['MerchantShortageSummaryDto'];

export interface MerchantDto {
  merchantId: string;
  merchantName: string;
  contactPhone?: string;
  /** 告警联系人（后端 toMerchantDto 已返回；编辑资料弹层回填用） */
  alertContactName?: string;
  alertContactPhone?: string;
  platformRateBps: number;
  wechatReceiverId?: string;
  status: string;
  remark?: string;
  deviceCount?: number;
  allowMerchantPricingEdit?: boolean;
  /** 功能包：现场作业 */
  packFieldEnabled?: boolean;
  /** 功能包：经营工具 */
  packBizEnabled?: boolean;
  /** 功能包：团队与设置 */
  packTeamEnabled?: boolean;
  parentMerchantId?: string | null;
  /** MA-165：法人姓名（提现资质，WithdrawEligibilityService 校验用） */
  legalPerson?: string | null;
  /** MA-165：营业执照图片 URL（提现资质） */
  businessLicenseUrl?: string | null;
}

export interface RevenueSplit {
  splitId: string;
  orderId: string;
  merchantId: string;
  merchantName?: string;
  deviceId: string;
  grossCents: number;
  platformCents: number;
  merchantCents: number;
  status: string;
  wechatOutOrderNo?: string;
  wechatTransactionId?: string;
  failureReason?: string;
  createdAt?: string;
  settlementBatchNo?: string;
  settleAfter?: string;
  settledAt?: string;
  /** 柜机展示名（后端 `RevenueSplitDto.deviceName` 一直返回，此前手写模型漏了它，
   *  导致 `splits.vue` 的 `s.deviceName` 恒被判为不存在、柜机名永远退化成 deviceId）。 */
  deviceName?: string;
}

export interface MerchantUserDto {
  userId: number;
  phoneNumber?: string;
  displayName?: string;
  roleKey?: string;
  roleName?: string;
  status?: string;
  self?: boolean;
}

export interface MerchantTeamRoleDto {
  roleKey: string;
  roleName: string;
  description?: string;
}

export interface ProfitSharingStatus {
  enabled: boolean;
  apiReady: boolean;
  retryEnabled: boolean;
  retryBatchSize: number;
  wechatPayConfigured: string;
  note: string;
}

/**
 * 三端共用订单聚合读模型（与后端 {@code OrderReadModel} 字段对齐；时间为 ISO 字符串）。
 * OpenAPI 生成类型见 {@link ./generated/openapi.ts}。
 */
export interface OrderReadModel {
  orderId: string;
  sessionId?: string;
  userId?: string | number;
  deviceId?: string;
  deviceName?: string;
  merchantId?: string;
  merchantName?: string;
  totalAmountCents: number;
  originalAmountCents?: number;
  /** MA-137：全部优惠前毛额（后端 OrderReadModel 一直下发，生成物有）；列表补活动/会员标签时对平用 */
  grossAmountCents?: number;
  /** MA-127：活动优惠额。后端 {@code OrderReadModel} 一直下发（@JsonView Public），
   *  但手写类型缺这一列 ⇒ merchant-mp 全端 0 引用、admin 明细也没有活动行，
   *  同一活动单在列表（含活动）与明细（只列券/会员）之间对不平。 */
  activityDiscountCents?: number;
  status?: string;
  payChannel?: string;
  lineCount?: number;
  lineSummary?: string;
  /** 列表封面图：第一条有图商品行的 sku_catalog.image_url（相对路径，前端 absoluteImageUrl 补域名） */
  coverImageUrl?: string;
  payTradeNo?: string;
  paymentOperationId?: string;
  refundedAt?: string;
  refundedCents?: number;
  couponDiscountCents?: number;
  memberDiscountCents?: number;
  inventoryDeducted?: boolean;
  refundPolicy?: string;
  createdAt?: string;
  /** 支付完成时间 */
  paidAt?: string;
  /** 兼容部分响应里的更新时间 */
  updatedAt?: string;
  /** 分账状态（联 order_revenue_split） */
  splitStatus?: string;
  /** 详情才有；列表为 undefined */
  lines?: OrderLineDto[];
  /** 兼容部分旧响应里的 items 别名 */
  items?: OrderLineDto[];
  balanceBeforeCents?: number;
  balanceAfterCents?: number;
  payTime?: string;
}

/** @deprecated 使用 OrderReadModel */
export type OrderSummary = OrderReadModel;

/** OpenAPI 生成的订单读模型别名（与 springdoc /v3/api-docs 同步；优先用于 API 响应泛型）。 */
export type {
  OpenApiOrderReadModel,
  OpenApiOrderReadModelAdmin,
  OpenApiOrderReadModelMerchant,
  OpenApiOrderReadModelConsumer,
  OpenApiOrderLineDto
} from './generated/order-models';

export type {
  OpenApiReplenishmentSuggestDto,
  OpenApiMerchantWarehouseStockDto,
  OpenApiMerchantReplenishmentEfficiencyDto,
  OpenApiDeviceInventoryDto,
  OpenApiMerchantSelfReplenishRequest,
  OpenApiMerchantSelfReplenishLine,
  OpenApiReplenishmentTaskDto,
  OpenApiMerchantPrepGroupDto,
  OpenApiMerchantPrepPreviewGroupDto,
  OpenApiMerchantPrepPreviewItemDto,
  OpenApiReplenishmentHeadroomDto,
  OpenApiReplenishmentTaskLineDto,
  OpenApiSubmitReplenishmentLinesRequest,
  OpenApiPullOffTaskDto,
  OpenApiReplenishmentCheckInRequest,
  OpenApiMerchantReplenishmentDeviceAccessDto,
  OpenApiMerchantReplenishmentDoorSessionDto,
  OpenApiSessionDto,
  OpenApiStocktakeDto,
  OpenApiStocktakeLineDto,
  OpenApiPageResultStocktakeDto
} from './generated/replenishment-models';

export type {
  OpenApiMemberProfileDto,
  OpenApiMemberLevelRuleDto,
  OpenApiMemberPointsSummaryDto,
  OpenApiMemberPointsLogDto,
  OpenApiPointsRedeemItemDto,
  OpenApiCouponDto
} from './generated/member-coupon-models';

export type {
  OpenApiNotificationDto,
  OpenApiNotifyPrefDto,
  OpenApiWeChatOfficialBindTicketDto,
  OpenApiWeChatOfficialBindingStatusDto,
  OpenApiMerchantNotifyPrefDto,
  OpenApiMarketingBannerDto,
  OpenApiMarketingCampaignDto
} from './generated/notify-marketing-models';

export type {
  OpenApiMerchantWalletLedgerDto,
  OpenApiMerchantWithdrawRequestDto,
  OpenApiMerchantWalletOverviewDto,
  OpenApiLineWalletLedgerDto,
  OpenApiLineWithdrawRequestDto,
  OpenApiLineWalletOverviewDto,
  OpenApiMerchantDisputeSummaryDto,
  OpenApiDisputeTicketDto,
  OpenApiDisputeMessageDto,
  OpenApiMerchantDisputeDetailDto
} from './generated/merchant-finance-models';

export type {
  OpenApiMerchantDeviceReportDto,
  OpenApiUpdateMerchantProfileRequest,
  OpenApiMerchantTrendDto,
  OpenApiMerchantDailyTrendDto,
  OpenApiMerchantDashboardStatsDto,
  OpenApiOpsExceptionDto,
  OpenApiSalesReportRowDto,
  OpenApiMerchantDto,
  OpenApiMerchantTaxProfileDto,
  OpenApiMerchantOpsConfigDto,
  OpenApiSatelliteSkuOptionDto,
  OpenApiWarehouseMonthlyCloseDto,
  OpenApiWarehouseMonthlyCloseLineDto
} from './generated/merchant-ops-models';

export type {
  OpenApiAdminDeviceDto,
  OpenApiPageResultAdminDeviceDto,
  OpenApiCouponDefinitionDto,
  OpenApiPromotionActivityDto,
  OpenApiPageResultPromotionActivityDto,
  OpenApiAnnouncement,
  OpenApiPageResultAnnouncement,
  OpenApiPageResultOf
} from './generated/admin-models';

export interface DisputeSummary {
  ticketId: string;
  sessionId?: string;
  deviceId?: string;
  deviceName?: string;
  status: string;
  reason?: string;
  createdAt?: string;
}

export interface SkuCatalog {
  skuId: string;
  skuCode?: number;
  skuName: string;
  priceCents: number;
  weightGrams?: number;
  visionEnabled?: boolean;
  imageUrl?: string;
  description?: string;
  category?: string;
  barcode?: string;
  brand?: string;
  spec?: string;
  unit?: string;
  status?: string;
  shelfLifeDays?: number;
  nearExpiryDays?: number;
  blockSaleDaysBeforeExpiry?: number;
  storageType?: string;
  purchaseCostCents?: number;
  nearExpiryPriceCents?: number;
  maxPriceCents?: number;
  /** 显式最低限价（V350，CB-037）：空=不限，仅要求 >0；支持打折/清仓 */
  minPriceCents?: number;
  minChargeConfidence?: number;
  detectionMinConfidence?: number;
  createdAt?: string;
  updatedByUserId?: number;
  updatedByName?: string;
  /** 经营归属（V349 字典 sku_operation_scope：DIRECT/NON_DIRECT；空=未分类，CB-036） */
  operationScope?: string;
  /** 件装数（V395，CB-061）：每件的支数，采购按件/库存按支换算；缺省 1 */
  packQty?: number;
  /** 商品×场景上架限额（CB-049 扩展）：admin 读路径回填；其他消费方缺省 */
  sceneLimits?: SkuSceneLimitItem[];
  /** V612 生产厂家；存量可空 */
  manufacturer?: string;
  /** V612 生产许可证号（SC 编号）；存量可空 */
  productionLicenseNo?: string;
  /** V612 产地；存量可空 */
  originPlace?: string;
  /** 下架模式（V604）：STOP_REPLENISH=停补卖完为止，RECALL=已召回；区分已召回与普通下架 */
  offShelfMode?: string;
  /** 召回时刻（V604）；空=未召回 */
  recalledAt?: string;
}

/** 商品×场景上架限额条目（CB-049 扩展） */
export interface SkuSceneLimitItem {
  sceneType: string;
  maxQty: number;
}

/** 商品条码官方资料查询结果（CB-025，编码中心注册库聚合接口） */
export interface BarcodeLookupDto {
  found: boolean;
  name?: string;
  brand?: string;
  spec?: string;
  manufacturer?: string;
  category?: string;
  imageUrl?: string;
  message?: string;
}

export interface UpsertSkuRequest {
  /** 新建可空，服务端生成与 skuCode 相同的纯数字 ID */
  skuId?: string;
  skuName: string;
  priceCents: number;
  weightGrams?: number;
  visionEnabled?: boolean;
  imageUrl?: string;
  description?: string;
  category?: string;
  barcode?: string;
  brand?: string;
  spec?: string;
  unit?: string;
  status?: string;
  shelfLifeDays?: number;
  nearExpiryDays?: number;
  blockSaleDaysBeforeExpiry?: number;
  storageType?: string;
  purchaseCostCents?: number;
  nearExpiryPriceCents?: number;
  /** 最高限价（V350，CB-037）：空=默认售价 2 倍 */
  maxPriceCents?: number;
  /** 最低限价（V350，CB-037）：空=不限（仅要求 >0）；用户否决"不低于成本"硬线 */
  minPriceCents?: number;
  minChargeConfidence?: number;
  detectionMinConfidence?: number;
  /** 经营归属（V349 字典 sku_operation_scope）；空=未分类 */
  operationScope?: string;
  /** 件装数（V395）：>0，<=0 服务端归 1；采购按件下单、库存按支计 */
  packQty?: number;
  /** 商品×场景上架限额（CB-049 扩展）：整单替换；新建必须非空，编辑 null=保留原限额 */
  sceneLimits?: SkuSceneLimitItem[];
  /** V612 生产厂家；空串=清空，缺省=不改 */
  manufacturer?: string;
  /** V612 生产许可证号（SC 编号）；空串=清空，缺省=不改 */
  productionLicenseNo?: string;
  /** V612 产地；空串=清空，缺省=不改 */
  originPlace?: string;
  /** 状态 CAS：读到行时的 status，库中已变（如被召回）服务端 409，防整行回写复活 */
  expectedStatus?: string;
  /** 只读；写入时服务端忽略 */
  skuCode?: number;
}

export interface MerchantSkuPricing {
  deviceId: string;
  deviceName?: string;
  skuId: string;
  skuName: string;
  /** 商品条码，用于补货/出入库扫码匹配 */
  barcode?: string;
  /** 商品主图（后台在商品管理中上传，三端共用） */
  imageUrl?: string;
  basePriceCents: number;
  overridePriceCents?: number | null;
  effectivePriceCents: number;
  quantity?: number;
  /** 商户可改价下限（分），空表示不限制 */
  minPriceCents?: number | null;
  /** 商户可改价上限（分），空表示不限制 */
  maxPriceCents?: number | null;
  /** 柜机改价乐观锁版本 */
  priceVersion?: number;
  /** 第六轮路B：每支成本（分，已按件装数折支）；null/缺省=未录成本，不得按 0 算毛利 */
  unitCostCents?: number | null;
  /** 后端库存量（MerchantSkuPricingDto.inventoryQty）；旧 quantity 为兼容别名 */
  inventoryQty?: number;
  /** V677 商户端下架标记：true=已下架（不在售，仍留在定价页供改价/上架）；false/缺省=在售 */
  offShelf?: boolean;
  /** V677 下架范围：CABINET=单柜下架 / STORE=全店下架；未下架为 null/缺省 */
  offShelfScope?: string | null;
}

/** 第四轮 B2：商户批量调价逐条结果（BatchMerchantSkuPriceResultDto；顺序与请求 items 一致） */
export interface BatchMerchantSkuPriceItemResult {
  deviceId: string;
  skuId: string;
  success: boolean;
  /** 失败时的 HTTP 状态码（400 越界 / 403 无柜机权限 / 409 版本冲突）；成功为 null */
  statusCode?: number | null;
  /** 失败原因（可直接展示）；成功为 null */
  message?: string | null;
  /** 成功后的现行定价行（含新 priceVersion）；失败为 null */
  pricing?: MerchantSkuPricing | null;
  /** V677：该行已下架被跳过改价（success=false、statusCode=null，不计入 failureCount） */
  skipped?: boolean;
}

export interface BatchMerchantSkuPriceResult {
  results: BatchMerchantSkuPriceItemResult[];
  successCount: number;
  failureCount: number;
  /** V677：因已下架被跳过的条数 */
  skippedCount?: number;
}

/** V677 商户端商品下架/上架结果（MerchantSkuShelfResultDto） */
export interface MerchantSkuShelfResult {
  skuId: string;
  scope: string;
  /** OFF_SHELF / ON_SHELF */
  targetState: string;
  /** 本次是否发生实际状态跃迁（false=幂等无操作） */
  changed: boolean;
  alreadyOffShelf: boolean;
  alreadyOnShelf: boolean;
  affectedDeviceIds: string[];
  affectedCount: number;
  message: string;
  /** STORE 是否因账号柜机收窄未覆盖锚点商户全部柜机（true 时文案/提示不得冒充覆盖全店） */
  scopeLimited?: boolean;
}

export interface MerchantMe {
  userId: string;
  phoneNumber?: string;
  displayName?: string;
  merchants: MerchantDto[];
  permissions: string[];
  canEditPricing?: boolean;
  /** 绑定商户功能包并集：field / biz / team */
  enabledPacks?: string[];
  /**
   * 完成补货是否必须上传现场凭证。
   * 来自系统参数 replenishment.complete.require_evidence；缺省 true。
   */
  requireReplenishmentEvidence?: boolean;
  /**
   * 完成补货是否必须先补货开门。
   * 来自系统参数 replenishment.complete.require_door；缺省 true。
   */
  requireReplenishmentDoor?: boolean;
  /**
   * 柜机有坐标时签到是否必须带定位。
   * 来自系统参数 replenishment.check_in.require_location；缺省 true。
   */
  requireReplenishmentCheckInLocation?: boolean;
  /**
   * 签到距柜机最大允许距离（米）；≤0 表示关闭距离校验。
   * 来自系统参数 replenishment.check_in.max_distance_m；缺省 500。
   */
  replenishmentCheckInMaxDistanceM?: number;
}

export interface MerchantWorkbench {
  openDisputes: number;
  offlineDevices: number;
  lowStockItems: number;
  expiryAlerts: number;
  pendingSplits?: number;
  refundOrders?: number;
  actionItems: {
    type: string;
    title: string;
    detail?: string;
    deviceId?: string;
    ticketId?: string;
  }[];
}

export interface MerchantSkuPerformance {
  skuId: string;
  skuName: string;
  qtySold: number;
  revenueCents: number;
  grossMarginCents: number;
  grossMarginRate: number;
  currentStock: number;
  averageDailySales: number;
  daysOfCover?: number | null;
  performanceLevel?: string;
  recommendation?: string;
}

export interface MerchantSkuSales {
  skuId: string;
  skuName: string;
  qtySold: number;
  revenueCents: number;
  cogsCents: number;
  grossMarginCents: number;
}

/** 商品动销/补货点（/merchant/analytics/velocity） */
export interface MerchantSkuVelocity {
  skuId: string;
  skuName: string;
  soldQty7d: number;
  soldQty14d: number;
  avgDailySales: number;
  ropPoint: number;
}

/** 温度历史读数（/merchant/devices/{id}/temperature-history） */
export interface DeviceTemperatureReading {
  deviceId: string;
  tempC: number;
  reportedAt?: string;
}

/** 调价历史（/merchant/pricing/history） */
export interface MerchantSkuPriceChange {
  deviceId?: string;
  skuId: string;
  detail?: string;
  changedAt?: string;
}

/** AI 经营洞察（/merchant/analytics/ai-insight） */
export interface MerchantAiInsight {
  source?: string;
  model?: string;
  insight?: string;
  generatedAt?: string;
  skuPerformance?: MerchantSkuPerformance[];
}

/** 临期摘要（/merchant/analytics/expiry-summary） */
export interface MerchantExpirySummary {
  openPullOffTasks: number;
  writeOffQty30d: number;
  writeOffCostCents30d: number;
}

export interface MerchantAnalyticsOverview {
  days: number;
  revenueCents: number;
  cogsCents: number;
  grossMarginCents: number;
  writeOffCostCents: number;
  topSkus: MerchantSkuSales[];
  /** 区间订单数 */
  orderCount?: number;
  /** 客单价（订单实付合计/订单数） */
  avgOrderValueCents?: number;
  /** 销售件数 */
  itemQtySold?: number;
  /** 件均价（行营收/件数） */
  avgUnitPriceCents?: number;
  /** 上一同等天数窗口营收 */
  prevRevenueCents?: number;
  prevGrossMarginCents?: number;
  /** 营收环比 %；上一窗为 0 且本期有值时为 null */
  revenueChangePct?: number | null;
  marginChangePct?: number | null;
  /** 当前缺货且窗口内有销量的 SKU 数 */
  stockoutSkuCount?: number;
  /** 缺货损失毛利估算（分） */
  stockoutLossEstimateCents?: number;
}

export interface MerchantSettlementOverview {
  pendingAmountCents: number;
  pendingSplitCount: number;
  settledMonthCents: number;
  failedSplitCount: number;
  profitSharing?: ProfitSharingStatus;
  recentFailures?: RevenueSplit[];
}

export interface MerchantDailySettlement {
  date: string;
  orderCount: number;
  grossCents: number;
  platformCents: number;
  merchantCents: number;
  settledCents: number;
  pendingCents: number;
  failedCount: number;
  voidedCents: number;
  failedCents: number;
}

/** 商户账单按日明细（图4 对照，2026-10-15；日粒度无流量费出账） */
export interface MerchantBillDay {
  day: string;
  orderCount: number;
  salesCents: number;
  salesQty: number;
  instantRefundCents: number;
  balanceRefundCents: number;
  profitCents: number;
}

/** 商户账单（月×设备，C3 口径：利润=剩余行销售额（已净退款）−成本−流量费−商户承担券成本；退款展示额不重复减） */
export interface MerchantMonthlyBill {
  month: string;
  deviceId?: string | null;
  deviceName?: string | null;
  orderCount: number;
  salesCents: number;
  salesQty: number;
  instantRefundCents: number;
  balanceRefundCents: number;
  refundedCents: number;
  cogsCents: number;
  dataFeeCents: number;
  /** B4：流量费归集口径——DEVICE=该柜机逐台行合计；MERCHANT=商户级聚合（历史月）；NONE=无费用行。 */
  dataFeeBasis: 'DEVICE' | 'MERCHANT' | 'NONE';
  /** 商户承担券成本（分）；平台承担不扣商户。旧后端可能缺失。 */
  merchantCouponCostCents?: number;
  profitCents: number;
  days: MerchantBillDay[];
}

export interface MerchantSettlementBatch {
  batchNo: string;
  merchantId: string;
  merchantName?: string;
  settleAfter?: string;
  settledAt?: string;
  orderCount: number;
  grossCents: number;
  platformCents: number;
  merchantCents: number;
  settledCents: number;
  pendingCents: number;
  failedCount: number;
  batchStatus: string;
  voidedCents: number;
  failedCents: number;
}

/** 商户月度结算单（V330，CB-020）：merchant×账期月唯一快照，后端幂等重建 */
export interface MerchantSettlementBillDto {
  billNo: string;
  merchantId: string;
  merchantName?: string;
  /** 账期月首日 yyyy-MM-dd（Asia/Shanghai 日历月），UI 只展示 yyyy-MM */
  periodMonth: string;
  /** PENDING / CONFIRMED（V330 枚举） */
  status: string;
  orderCount: number;
  grossCents: number;
  platformCents: number;
  merchantCents: number;
  settledCents: number;
  pendingCents: number;
  failedCount: number;
  computedAt?: string;
  confirmedAt?: string;
  /** 批次3 口径标注：恒为 REVENUE_SPLIT_SETTLEMENT（分账发生额口径） */
  basis?: string;
  /** 数据时点 = 账单快照计算时刻（computedAt），非读取时刻 */
  asOf?: string;
}

export interface AccountDto {
  userId?: string | number;
  phoneNumber?: string;
  /** 实名姓名（实名认证回填；微信用户未实名时后端默认「微信用户」） */
  name?: string;
  /** 微信昵称（用户在「我的」页自助填写，1-20 字符） */
  nickname?: string;
  /** 微信登录用户：phoneNumber 是 openid 占位（如 wx10004），不能当手机号展示 */
  wechatUser?: boolean;
  balanceCents: number;
  /** 开门预授权等冻结金额（分）；与后端 AccountDto 同源 */
  frozenCents: number;
  /** 可用余额 = balance - frozen */
  availableCents: number;
  verified?: boolean;
  operator?: boolean;
  payscoreEnabled?: boolean;
  alipayAgreementEnabled?: boolean;
  passwordFreeReady?: boolean;
}

export interface BalanceTransactionDto {
  transactionId: string;
  userId: string | number;
  businessType: string;
  businessId: string;
  amountCents: number;
  balanceBeforeCents: number;
  balanceAfterCents: number;
  reason?: string;
  createdAt: string;
}

export interface RechargePrepayResponse {
  channel: string;
  orderId: string;
  wxPay?: Record<string, unknown>;
  alipayPay?: AlipayPayParams;
  debugInfo?: Record<string, string>;
}

export interface AlipayPayParams {
  orderId?: string;
  tradeNo?: string;
  payUrl?: string;
  payFormHtml?: string;
}

export interface RechargeOrderDto {
  orderId: string;
  userId: string | number;
  amountCents: number;
  channel: string;
  status: 'PENDING' | 'PAID' | 'CANCELLED' | 'REFUNDED';
  refundedCents?: number;
  createdAt?: string;
  paidAt?: string;
}

export interface BalanceRefundRequestDto {
  requestId: number;
  requestNo: string;
  userId: number;
  amountCents: number;
  status: string;
  reason?: string;
  reviewRemark?: string;
  reviewerId?: number;
  reviewedAt?: string;
  failReason?: string;
  createdAt?: string;
  updatedAt?: string;
  refundedAt?: string;
}

export interface ApplyBalanceRefundRequest {
  amountCents: number;
  reason?: string;
}

export interface VerifyIdentityRequest {
  realName: string;
  /** 完整 18 位身份证号（末位可为 X/x）；仅透传给核验服务商，本地不落库。 */
  idCard: string;
}

export interface PayContractDto {
  channel: string;
  active: boolean;
  contractId: string;
  message: string;
  /** 生产支付宝签约：待异步回调激活 */
  pending?: boolean;
  /** 支付宝内自动提交的签约表单 HTML */
  signFormHtml?: string;
}

export interface DeviceStatusDto {
  deviceId: string;
  deviceName?: string;
  onlineStatus?: string;
  online?: boolean;
  available?: boolean;
  busy?: boolean;
  replenishmentMode?: boolean;
  activeSessionId?: string | null;
  activeSessionState?: string | null;
  /** NONE | SESSION | REPLENISHMENT | LOCKED */
  busyReason?: string;
  message?: string;
  /** 本柜开门预授权门槛（分），与后端 DeviceStatusDto.preauthCents 一致 */
  preauthCents?: number;
}

/** 运营工作台指标（与 OpsWorkbenchDto 对齐） */
export interface OpsWorkbench {
  openDisputes?: number;
  overdueDisputes?: number;
  offlineDevices?: number;
  lowStockItems?: number;
  pendingReplenishments?: number;
  staleSessions?: number;
  /** null = 设备域受限未统计（对账无设备归属），勿当 0 */
  reconciliationMismatches?: number | null;
  splitExceptions?: number;
  inTransitOverdue?: number;
  devicesOnSale?: number;
  devicesSalesLocked?: number;
  pendingUnpaidOrders?: number;
  /** 待处理商户维修申请数；null = 无维修工单查看权限未统计，勿当 0 */
  pendingMerchantRepairRequests?: number | null;
  actionItems?: Array<{
    type: string;
    severity?: string;
    title: string;
    detail?: string;
    deviceId?: string;
    sessionId?: string;
    ticketId?: string;
    skuId?: string;
    taskId?: number | string;
    orderId?: number | string;
    reconDate?: string;
    channel?: string;
    outboundId?: number | string;
    createdAt?: string;
    dueAt?: string;
  }>;
}

/** 默认开门预授权（分）= ¥20，与 CabinetConstants.MIN_BALANCE_CENTS 一致 */
export const DEFAULT_PREAUTH_CENTS = 2000;

export interface DeviceProduct {
  skuId: string;
  skuName: string;
  /** 规格（如「330ml」），与商品档案同源，可为空。 */
  spec?: string;
  /** 计价单位（如「瓶」「罐」）；缺省前端按「件」兜底。 */
  unit?: string;
  priceCents: number;
  quantity?: number;
  category?: string;
  imageUrl?: string;
  /** 商品描述。后端 `DeviceProductDto` 早已下发该字段，此前手写类型漏了它 ⇒ 消费端拿不到、也无法展示。 */
  description?: string;
  /** CB-082：命中的活动价（分，已取最优活动）；无活动为空。结算按服务端同一规则计价。 */
  activityPriceCents?: number | null;
  /** CB-082：命中的活动 id；无活动为空。 */
  activityId?: number | null;
}

export interface FileDisputeRequest {
  sessionId: string;
  reason: string;
  category?: string;
  priority?: string;
  evidenceFileIds?: number[];
}

export interface FileAttachmentDto {
  fileId: number;
  fileName?: string;
  contentType?: string;
  fileSize?: number;
  url?: string;
}

export interface OrderRefundRequest {
  reason: string;
  evidenceFileIds?: number[];
  /** true=退货退款回库；false=仅退款不回库；省略则由服务端推断 */
  restoreInventory?: boolean;
  /** 按行部分退（运营）；空=全额退 */
  lines?: Array<{
    skuId: string;
    quantity: number;
    restoreInventory?: boolean;
    /** 行级退款原因分类码（与生成 schema 对齐） */
    reasonCode?: string;
  }>;
  /** 客户端幂等键（同键重放不重复退款；服务端防重） */
  clientRefundId?: string;
  /** 退款责任方：PLATFORM/MERCHANT/VENDOR/CONSUMER（默认 MERCHANT，与历史口径一致） */
  responsibilityParty?: string;
  /** 退款原因分类码 */
  reasonCode?: string;
}

export interface OrderRefundResultDto {
  orderId: string;
  sessionId?: string;
  ticketId?: string;
  status: string;
  refundedCents: number;
  payChannel?: string;
  message?: string;
  inventoryRestored?: boolean;
  partial?: boolean;
}

export interface DeviceFaultReportRequest {
  issueType: string;
  description?: string;
  /** C-12：结构化联系电话（与 description 分离，便于脱敏与查询）。 */
  contactPhone?: string;
  /** V672 幂等键：同键同载荷回放原单 */
  idempotencyKey?: string;
}

export interface SubmitFeedbackRequest {
  feedbackType: string;
  content: string;
  contactInfo?: string;
  deviceId?: string;
  sessionId?: string;
  rating?: number;
  /** 同草稿重试复用；后端须按 (userId, idempotencyKey) 去重，未认领前仅前端防重 */
  idempotencyKey?: string;
}

export interface UserFeedbackDto {
  feedbackId: number;
  userId: number;
  feedbackType: string;
  content: string;
  contactInfo?: string;
  deviceId?: string;
  sessionId?: string;
  rating?: number;
  status: string;
  handlerId?: number;
  reply?: string;
  handledAt?: string;
  createdAt?: string;
  category?: string;
  slaDueAt?: string;
  overdue?: boolean;
  messages?: import('./generated/openapi').components['schemas']['FeedbackMessageDto'][];
  satisfactionRating?: number;
  satisfactionComment?: string;
}

/** @deprecated 使用 OpenApiAnnouncement（springdoc Announcement） */
export type AnnouncementDto = import('./generated/admin-models').OpenApiAnnouncement;

export type OpenApiRiskEventDto =
  import('./generated/openapi').components['schemas']['RiskEventDto'];
export type OpenApiUserBlacklistDto =
  import('./generated/openapi').components['schemas']['UserBlacklistDto'];

export type OpenApiReplenishmentRouteDto =
  import('./generated/openapi').components['schemas']['ReplenishmentRouteDto'];
export type OpenApiWarehouseDto =
  import('./generated/openapi').components['schemas']['WarehouseDto'];
// 2026-12-25：控制器改为返回 DisplayEnrichedDtos.*Enriched（补展示字段）；
// 旧 WarehouseOutboundDto/WarehouseTransferDto 不再出现在 OpenAPI components，
// 别名同步指到新 schema（无消费者直接引用旧名，保留导出以免外部编译断）。
export type OpenApiWarehouseOutboundDto =
  import('./generated/openapi').components['schemas']['WarehouseOutboundEnriched'];
export type OpenApiWarehouseTransferDto =
  import('./generated/openapi').components['schemas']['WarehouseTransferEnriched'];
export type OpenApiWarehouseBinDto =
  import('./generated/openapi').components['schemas']['WarehouseBinDto'];
export type OpenApiPurchaseOrderDto =
  import('./generated/openapi').components['schemas']['PurchaseOrderDto'];

/** @deprecated 使用 OpenApiCouponDefinitionDto（springdoc CouponDefinitionDto） */
export type CouponDefinitionDto = import('./generated/admin-models').OpenApiCouponDefinitionDto;

/** @deprecated 使用 OpenApiPromotionActivityDto（springdoc PromotionActivityDto） */
export type PromotionActivityDto = import('./generated/admin-models').OpenApiPromotionActivityDto;

export interface DisputeTicketDto {
  ticketId: string;
  sessionId?: string;
  deviceId?: string;
  deviceName?: string;
  /**
   * 服务端签发的可播地址：旧边缘 MinIO 预签名，或将邑柜机台账兜底（将邑柜机不写
   * shopping_session.video_uri，CB-030）。运营侧争议工作台据此播放录像。
   */
  videoPreviewUrl?: string;
  /**
   * 2026-12-24：后端下发的录像核验判据（与 validateVideoReviewGate 同源：旧边缘
   * shopping_session.video_uri 非空，或将邑视频台账 jiangyi_order_video 该订单有非空
   * video_urls）。true ⇒ 必须勾 videoReviewed；false ⇒ 必须勾 noVideoAck；null ⇒ 未知。
   */
  videoReviewRequired?: boolean | null;
  /**
   * 会话登记的录像 URI（shopping_session.video_uri）；将邑柜机恒为空，仅有参考展示意义，
   * 核验闸判定请用 videoReviewRequired。
   */
  videoUri?: string;
  reason?: string;
  status: string;
  createdAt?: string;
  resolvedAt?: string;
  closedAt?: string;
  orderId?: string;
  billedAmountCents?: number;
  /** 关联订单累计已退（分） */
  refundedAmountCents?: number;
  /** 建议行金额合计（分） */
  claimedAmountCents?: number;
  suggestedItems?: OrderLineDto[];
  resolutionItems?: OrderLineDto[];
  category?: string;
  priority?: string;
  operatorNote?: string;
  slaDueAt?: string;
  slaOverdue?: boolean;
  slaHoursRemaining?: number;
  evidence?: FileAttachmentDto[];
  /** LOW_CONF | EMPTY | UNMAPPED | NEED_REVIEW | WHITELIST */
  reviewCode?: string;
  detectedClasses?: string[];
  /** 处理人展示名（结案写入） */
  assignee?: string;
  /** 后端派生：消费者状态行（含金额） */
  consumerStatusLabel?: string;
  consumerReviewTitle?: string;
  consumerReviewDetail?: string;
  /** 后端派生：识别参考 vs 实扣差额说明 */
  amountDiffNote?: string;
  /**
   * 消费者撤回口径（仅 OPEN 有值）：true=已付清撤回不动钱；false=未付清撤回按确认账单扣款；
   * null/缺失=当前不可自助撤回，前端不展示撤回入口。
   */
  billPaid?: boolean | null;
  /** 未付撤回将扣金额（分）；已付为 0。实扣可因会员/优惠抵扣更低，以账单为准。 */
  withdrawChargeAmountCents?: number | null;
}

export interface SessionCartRequest {
  items: { skuId: string; qty: number }[];
}

/** 开门中第三方识别实时购物车（仅展示） */
export interface LiveCartDto {
  sessionId: string;
  items: Array<{
    skuId: string;
    skuName?: string;
    quantity: number;
    unitPriceCents: number;
    lineAmountCents: number;
  }>;
  totalQty: number;
  totalAmountCents: number;
}

/** 消费者附近柜机 */
export interface NearbyDeviceDto {
  deviceId: string;
  deviceName?: string;
  address?: string;
  latitude?: number;
  longitude?: number;
  distanceMeters: number;
  onlineStatus?: string;
  available: boolean;
  sellableSkuCount: number;
  sellableItemCount: number;
  previewSkus?: Array<{
    skuId: string;
    skuName?: string;
    quantity: number;
    unitPriceCents: number;
  }>;
}

export interface SessionDto {
  sessionId: string;
  deviceId: string;
  deviceName?: string;
  state: string;
  orderId?: string;
  failureReason?: string;
  failReason?: string;
  createdAt?: string;
  updatedAt?: string;
  /** 关门时间（识别计时起点） */
  closeTime?: string;
  openTime?: string;
  sessionKind?: string;
  entryChannel?: string;
  payChannel?: string;
  preauthCents?: number;
  preauthStatus?: string;
  shoppingDurationMs?: number;
  recognitionDurationMs?: number;
}

export interface OrderLineDto {
  skuId: string;
  skuName?: string;
  quantity: number;
  unitPriceCents: number;
  lineAmountCents: number;
  batchNo?: string;
  slotId?: string;
  /** 商品图（sku_catalog.image_url，相对路径）；无图时前端用首字占位 */
  imageUrl?: string;
  /** 商品单位（sku_catalog.unit，如 罐/瓶/件） */
  unit?: string;
}

export interface OrderDetailDto {
  orderId: string;
  sessionId?: string;
  deviceId?: string;
  deviceName?: string;
  merchantId?: string;
  merchantName?: string;
  status: string;
  payChannel?: string;
  payTime?: string;
  /** 支付完成时间（与 payTime 同义，后端 OrderDto.paidAt） */
  paidAt?: string;
  paymentOperationId?: string;
  payTradeNo?: string;
  balanceBeforeCents?: number;
  balanceAfterCents?: number;
  totalAmountCents: number;
  couponDiscountCents?: number;
  memberDiscountCents?: number;
  /** CB-082：活动价优惠合计（分）；活动优先禁券，与券抵扣不会同时非零 */
  activityDiscountCents?: number;
  originalAmountCents?: number;
  /**
   * MA-023②/024：全部优惠前毛额（分，后端列 `gross_amount_cents`）。
   * 订单详情据此摊出「会员/活动/券」三档，保证 合计 − 各档 = 实付 可自证。
   */
  grossAmountCents?: number;
  lines?: OrderLineDto[];
  createdAt?: string;
  refundedAt?: string;
  refundedCents?: number;
  inventoryDeducted?: boolean;
  /** 柜机生效退款策略：AUTO_REFUND | DISPUTE_ONLY */
  refundPolicy?: string;
  /** 分账状态；无分账记录为空 */
  splitStatus?: string;
}
