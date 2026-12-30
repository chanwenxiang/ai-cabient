/**
 * 消费端小程序高频端点集中定义（debt-tracker C2）。
 * 新调用优先从此处取路径；pages/composables 禁止再散落试点字面量。
 * 与后端 `ApiVersions.PATH_PREFIX` 对齐（当前 v2）。
 *
 * ## 前缀约定
 * | 前缀 | 用途 |
 * |------|------|
 * | `/api/v2/auth/*` | 登录登出（见 `AuthEndpoints`） |
 * | `/api/v2/sessions/*` | 开门会话 / 购物车 |
 * | `/api/v2/orders/*` | 订单 / 支付 / 视频 |
 * | `/api/v2/devices/*` | 柜机状态 / 商品 / 广告 |
 * | `/api/v2/account*`、`/payment/*` | 账户 / 充值 |
 * | `/api/v2/disputes*` | 消费者争议 |
 * | `/api/v2/member/*` | 会员 / 积分 / 通知 |
 * | `/api/v2/marketing/*`、`/coupons*`、`/announcements*` | 营销 |
 * | `/api/v2/public/*` | 无鉴权公开配置 |
 * | `/api/v2/dicts/*` | 运行时字典 |
 *
 * 门禁：`scripts/check-consumer-endpoints.mjs` 扫 pages/composables + `CONSUMER_ENDPOINT_PILOT_LITERALS`。
 * `utils/consumer-api.ts`：C2b 已迁 auth/account/payment/orders/sessions/disputes；
 * C2c 已迁 devices/account-invoices/public/feedback/member/marketing/coupons/announcements；余 → C2d。
 */
export const API_PREFIX = '/api/v2' as const;

/** 鉴权相关（与 ConsumerEndpoints 并列）。 */
export const AuthEndpoints = {
  serverBoot: `${API_PREFIX}/auth/server-boot`,
  passwordLogin: `${API_PREFIX}/auth/password-login`,
  login: `${API_PREFIX}/auth/login`,
  wxLogin: `${API_PREFIX}/auth/wx-login`,
  alipayLogin: `${API_PREFIX}/auth/alipay/login`,
  wxH5Login: `${API_PREFIX}/auth/wx-h5-login`,
  captcha: `${API_PREFIX}/auth/captcha`,
  smsCode: (query: string) => `${API_PREFIX}/auth/sms-code?${query}`,
  logout: `${API_PREFIX}/auth/logout`
} as const;

export const ConsumerEndpoints = {
  /** 运行时字典 */
  dictsRuntime: `${API_PREFIX}/dicts/runtime`,
  /** 账户 / 充值（实名采集 2026-11-20 归位商户端，C 端不再调用 /account/verify） */
  account: `${API_PREFIX}/account`,
  accountNickname: `${API_PREFIX}/account/nickname`,
  accountTransactions: (page: number, size: number) =>
    `${API_PREFIX}/account/transactions?page=${page}&size=${size}`,
  payscoreSign: `${API_PREFIX}/account/payscore/sign`,
  alipayAgreementSign: `${API_PREFIX}/account/alipay-agreement/sign`,
  /** MA-407：微信免确认收款授权（商家转账提现） */
  wechatPayoutAuthorization: `${API_PREFIX}/payout/wechat/authorization`,
  wechatPayoutAuthorizationClose: `${API_PREFIX}/payout/wechat/authorization/close`,
  payContractUnsign: `${API_PREFIX}/account/pay-contract/unsign`,
  accountDelete: `${API_PREFIX}/account/delete-account`,
  /** A5 首次绑定手机号（须登录态，占位号账号） */
  accountPhoneBind: `${API_PREFIX}/account/phone-bind`,
  accountPhoneBindSendCode: `${API_PREFIX}/account/phone-bind/send-code`,
  /** V604 手机号换绑（须登录态） */
  accountPhoneRebind: `${API_PREFIX}/account/phone-rebind`,
  accountPhoneRebindSendCode: `${API_PREFIX}/account/phone-rebind/send-code`,
  balanceRefunds: `${API_PREFIX}/account/balance-refunds`,
  /** 批次2 退余额撤回：仅 PENDING_REVIEW */
  balanceRefundWithdraw: (requestId: number | string) =>
    `${API_PREFIX}/account/balance-refunds/${encodeURIComponent(String(requestId))}/withdraw`,
  rechargePrepay: `${API_PREFIX}/payment/recharge/prepay`,
  rechargeOrder: (orderId: string) =>
    `${API_PREFIX}/payment/recharge/${encodeURIComponent(orderId)}`,
  rechargeCancel: (orderId: string) =>
    `${API_PREFIX}/payment/recharge/${encodeURIComponent(orderId)}/cancel`,
  recharges: (page: number, size: number) =>
    `${API_PREFIX}/payment/recharges?page=${page}&size=${size}`,
  mockRechargeSuccess: (orderId: string) =>
    `${API_PREFIX}/dev/payment/recharge/${encodeURIComponent(orderId)}/mock-success`,
  /** 会话 */
  sessions: `${API_PREFIX}/sessions`,
  sessionsActive: `${API_PREFIX}/sessions/active`,
  session: (sessionId: string) => `${API_PREFIX}/sessions/${encodeURIComponent(sessionId)}`,
  sessionCancel: (sessionId: string) =>
    `${API_PREFIX}/sessions/${encodeURIComponent(sessionId)}/cancel`,
  sessionCart: (sessionId: string) =>
    `${API_PREFIX}/sessions/${encodeURIComponent(sessionId)}/cart`,
  sessionDemoClose: (sessionId: string) =>
    `${API_PREFIX}/sessions/${encodeURIComponent(sessionId)}/demo-close`,
  sessionOrder: (sessionId: string) =>
    `${API_PREFIX}/sessions/${encodeURIComponent(sessionId)}/order`,
  sessionLiveCart: (sessionId: string) =>
    `${API_PREFIX}/sessions/${encodeURIComponent(sessionId)}/live-cart`,
  /** 订单 */
  orders: (page: number, size: number) => `${API_PREFIX}/orders?page=${page}&size=${size}`,
  ordersPendingCount: `${API_PREFIX}/orders/pending-count`,
  orderDetail: (orderId: string) => `${API_PREFIX}/orders/${encodeURIComponent(orderId)}`,
  orderPay: (orderId: string) => `${API_PREFIX}/orders/${encodeURIComponent(orderId)}/pay`,
  orderRefund: (orderId: string) => `${API_PREFIX}/orders/${encodeURIComponent(orderId)}/refund`,
  /** MA-512：按行退款只读预估（与写侧同口径，仅用于确认弹窗展示） */
  orderRefundEstimate: (orderId: string) =>
    `${API_PREFIX}/orders/${encodeURIComponent(orderId)}/refund/estimate`,
  orderInvoice: (orderId: string) => `${API_PREFIX}/orders/${encodeURIComponent(orderId)}/invoice`,
  /** 争议 */
  disputes: `${API_PREFIX}/disputes`,
  disputesEvidence: `${API_PREFIX}/disputes/evidence`,
  disputesMine: `${API_PREFIX}/disputes/mine`,
  disputesMineDetail: (query?: string) =>
    query ? `${API_PREFIX}/disputes/mine/detail?${query}` : `${API_PREFIX}/disputes/mine/detail`,
  /** 第六轮售后：争议结案满意度评价（后端并行新增 /consumer 前缀口径） */
  disputeRating: (ticketId: string) =>
    `${API_PREFIX}/consumer/disputes/${encodeURIComponent(ticketId)}/rating`,
  /** 柜机 */
  deviceStatus: (deviceId: string) =>
    `${API_PREFIX}/devices/${encodeURIComponent(deviceId)}/status`,
  deviceProducts: (deviceId: string) =>
    `${API_PREFIX}/devices/${encodeURIComponent(deviceId)}/products`,
  deviceScreenContent: (deviceId: string) =>
    `${API_PREFIX}/devices/${encodeURIComponent(deviceId)}/screen-content`,
  deviceAdPlay: (deviceId: string) =>
    `${API_PREFIX}/devices/${encodeURIComponent(deviceId)}/ad-play`,
  deviceFaultReport: (deviceId: string) =>
    `${API_PREFIX}/devices/${encodeURIComponent(deviceId)}/fault-report`,
  /** V666 本人报修进度列表 */
  deviceFaultReportsMine: `${API_PREFIX}/devices/fault-reports/mine`,
  /** V666 撤回报修：仅待处理 */
  deviceFaultReportWithdraw: (reportId: number | string) =>
    `${API_PREFIX}/devices/fault-reports/${encodeURIComponent(String(reportId))}/withdraw`,
  /** 争议补充证据/说明：仅本人 OPEN 工单 */
  disputeSupplementEvidence: (ticketId: string) =>
    `${API_PREFIX}/disputes/${encodeURIComponent(ticketId)}/supplement-evidence`,
  /** 争议撤回：仅本人 OPEN；已付不动钱，未付按确认账单扣款 */
  disputeWithdraw: (ticketId: string) =>
    `${API_PREFIX}/disputes/${encodeURIComponent(ticketId)}/withdraw`,
  /** 账户发票（AccountController /invoices） */
  accountInvoices: `${API_PREFIX}/account/invoices`,
  /** 批次2 开票撤回：仅 PENDING */
  accountInvoiceWithdraw: (invoiceId: number | string) =>
    `${API_PREFIX}/account/invoices/${encodeURIComponent(String(invoiceId))}/withdraw`,
  /** 公开配置（无鉴权） */
  publicConsumerConfig: `${API_PREFIX}/public/consumer-config`,
  publicHelp: `${API_PREFIX}/public/help`,
  /** 公开条款（PublicConfigController /policies，public-legal.json） */
  publicPolicies: `${API_PREFIX}/public/policies`,
  /** V611 首次开门录像单独同意（GET 查状态 / POST 记录勾选） */
  videoRecordingConsent: `${API_PREFIX}/consents/video-recording`,
  /** 录像同意撤回（POST 无 body，只撤登录态本人；撤回后开门门禁判未同意） */
  videoRecordingConsentWithdraw: `${API_PREFIX}/consents/video-recording/withdraw`,
  /** 反馈 */
  feedback: `${API_PREFIX}/feedback`,
  feedbackMine: `${API_PREFIX}/feedback/mine`,
  /** 批次2 反馈撤回：仅 PENDING */
  feedbackWithdraw: (feedbackId: number | string) =>
    `${API_PREFIX}/feedback/${encodeURIComponent(String(feedbackId))}/withdraw`,
  /** 反馈追问：仅已回复，追问后回待处理 */
  feedbackFollowUp: (feedbackId: number | string) =>
    `${API_PREFIX}/feedback/${encodeURIComponent(String(feedbackId))}/follow-up`,
  /** 反馈满意度评价主路径：2026-12-28 新增 ConsumerFeedbackController
   * /api/v2/feedback/{id}/rating（HANDLED/REPLIED 可评，只评一次）。 */
  feedbackRating: (feedbackId: string) =>
    `${API_PREFIX}/feedback/${encodeURIComponent(feedbackId)}/rating`,
  /** 旧后端回退口：ConsumerCustomerServiceController /api/v2/consumer/feedback/{id}/rating
   * 自 2026-12-24 起就存在（并非不存在），灰度/回滚到 12-28 前后端时主路径 404、只有此口可用；
   * 旧口仅 HANDLED/CLOSED 可评（REPLIED 会 409 如实报错），同写 satisfaction_* 列。
   * 仅主路径 404/405 时用，见 consumer-api postSatisfactionRating。 */
  feedbackRatingLegacy: (feedbackId: string) =>
    `${API_PREFIX}/consumer/feedback/${encodeURIComponent(feedbackId)}/rating`,
  /** 会员 / 积分 / 通知 */
  memberProfile: `${API_PREFIX}/member/profile`,
  memberPoints: `${API_PREFIX}/member/points`,
  memberPointsLog: (limit: number) => `${API_PREFIX}/member/points/log?limit=${limit}`,
  memberRedeemItems: `${API_PREFIX}/member/redeem/items`,
  memberRedeem: `${API_PREFIX}/member/redeem`,
  memberNotifications: (limit: number) => `${API_PREFIX}/member/notifications?limit=${limit}`,
  memberNotificationsUnreadCount: `${API_PREFIX}/member/notifications/unread-count`,
  memberNotificationRead: (id: number) =>
    `${API_PREFIX}/member/notifications/${encodeURIComponent(String(id))}/read`,
  memberNotificationsReadAll: `${API_PREFIX}/member/notifications/read-all`,
  memberNotificationPrefs: `${API_PREFIX}/member/notifications/prefs`,
  memberOfficialAccountBindTicket: `${API_PREFIX}/member/notifications/official-account/bind-ticket`,
  memberOfficialAccountStatus: `${API_PREFIX}/member/notifications/official-account/status`,
  memberOfficialAccountUnbind: `${API_PREFIX}/member/notifications/official-account/unbind`,
  /** 营销 */
  marketingBanners: `${API_PREFIX}/marketing/banners`,
  /** P3-6：小程序轮播位曝光/点击留痕（须登录） */
  marketingAdEvent: (campaignId: number) =>
    `${API_PREFIX}/marketing/ads/${encodeURIComponent(String(campaignId))}/events`,
  /** 批次 S：展示位打点（首页 banner / 开门前 / 关门后共用一条口，主体取登录态） */
  marketingPlacementEvent: `${API_PREFIX}/marketing/placement-events`,
  marketingPopups: (position: string, deviceId?: string) =>
    deviceId
      ? `${API_PREFIX}/marketing/popups?position=${encodeURIComponent(position)}&deviceId=${encodeURIComponent(deviceId)}`
      : `${API_PREFIX}/marketing/popups?position=${encodeURIComponent(position)}`,
  marketingCampaignsActive: `${API_PREFIX}/marketing/campaigns/active`,
  marketingCampaignClaim: (activityId: number) =>
    `${API_PREFIX}/marketing/campaigns/${encodeURIComponent(String(activityId))}/claim`,
  /** 券 */
  coupons: (status?: string) =>
    status ? `${API_PREFIX}/coupons?status=${encodeURIComponent(status)}` : `${API_PREFIX}/coupons`,
  couponsCount: `${API_PREFIX}/coupons/count`,
  couponsUnused: `${API_PREFIX}/coupons?status=UNUSED`,
  /** 公告 */
  announcements: `${API_PREFIX}/announcements`,
  announcement: (id: number) => `${API_PREFIX}/announcements/${encodeURIComponent(String(id))}`
} as const;

/**
 * 试点：pages/composables 不得再出现这些字面量前缀。
 * 扩表时同步把对应路径迁入 ConsumerEndpoints（见 C2b）。
 */
export const CONSUMER_ENDPOINT_PILOT_LITERALS = [
  '/api/v2/orders',
  '/api/v2/sessions',
  '/api/v2/devices/',
  '/api/v2/auth/',
  '/api/v2/account',
  '/api/v2/disputes',
  '/api/v2/payment/recharge',
  '/api/v2/payout/',
  '/api/v2/coupons',
  '/api/v2/member/',
  '/api/v2/public/consumer-config',
  '/api/v2/public/help',
  '/api/v2/public/policies',
  '/api/v2/dicts/runtime',
  '/api/v2/marketing/',
  '/api/v2/feedback',
  '/api/v2/announcements'
] as const;
