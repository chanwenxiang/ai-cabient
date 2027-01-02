/**
 * Shared dict labels (compile-time baseline + optional runtime overrides).
 *
 * Contract:
 * - Dict = display metadata (labels, filter options, tags). Not capability switches.
 * - Payment / feature ability stays in Java constants (e.g. PayChannels) + env flags
 *   (ALIPAY_ENABLED, PAYSCORE_*). Disabling a dict item must not block checkout.
 * - New business enum codes: add in backend first, then seed here + SysDictBootstrap.
 * - Clients load GET /api/v2/dicts/runtime when logged in; on failure keep DICT defaults
 *   (runtimeLoaded stays false — do not wipe options).
 *
 * Options resolution (dictOptions):
 * - OPS_MANAGED types (e.g. route_code): after successful runtime load, ACTIVE items only;
 *   zero ACTIVE → empty list (ops is source of truth). Before load / on failure → DICT seed.
 * - System enum types: non-empty runtime map replaces options; otherwise DICT seed
 *   (cannot empty a status dropdown by clearing all items).
 *
 * Labels (dictLabel): always override → DICT → readable fallback (historical rows still show).
 */
/** Runtime overrides from ops dict admin (value -> label per type). */
let runtimeOverrides = {};
/** True only after a successful /dicts/runtime response in this session. */
let runtimeLoaded = false;
/**
 * 运营可配字典：下拉以运行时 ACTIVE 为准；拉成功但**无 ACTIVE 项**时回落内置 baseline
 * （V404 起——此前是空列表；category_code 的 baseline 本就是空表 ⇒ 行为不变，而
 * device_scene_type 借此获得「字典被清空/未种时不瘫下拉」的兜底）。
 * 系统状态枚举不要加入此集合。
 */
export const OPS_MANAGED_DICT_TYPES = new Set([
    'route_code',
    'category_code',
    // 商品建档枚举：单位/品牌由运营在字典管理维护（CB-026）
    'sku_unit',
    'sku_brand',
    // 组织类型：运营可在字典管理增删（后端 OrgService 同样以其为写入白名单，两端口径须一致）
    'org_node_type',
    // 投放场景（V404，2026-10-25 用户拍板）：字典 ACTIVE 为权威（前后端同门），
    // baseline=静态 9 值仅作 runtime 未加载/为空的兜底；后端 SkuSceneLimitService 同步以
    // sys_dict_data 判定（isKnownDictValue，空字典回落 KNOWN_SCENES）
    'device_scene_type'
]);
export function isOpsManagedDict(type) {
    return OPS_MANAGED_DICT_TYPES.has(type);
}
/**
 * 标签钉死 baseline、运行时覆盖不生效的字典类型（2026-12-30 中危）。
 * pay_channel / verify_channel 是资金/验证渠道事实标签：运营在字典管理把
 * WECHAT 改成「支付宝」之类覆盖会让账单/退款/验证流水的渠道被误读，
 * 且支付宝端中性化收口（pay-channel-label）也建立在 baseline 语义上。
 * 渠道增删走代码 + 后端 PayChannels 同步，不走字典覆盖。
 */
export const PINNED_LABEL_DICT_TYPES = new Set([
    'pay_channel',
    'verify_channel',
    // 对账账单 trade_type 里的 WECHAT/ALIPAY 同为渠道事实，覆盖改名同样误读渠道
    'platform_bill_trade_type'
]);
export function isPinnedLabelDict(type) {
    return PINNED_LABEL_DICT_TYPES.has(type);
}
export function isRuntimeDictLoaded() {
    return runtimeLoaded;
}
export function setDictOverrides(map, options) {
    runtimeOverrides = map || {};
    runtimeLoaded = options?.loaded ?? true;
}
export function clearDictOverrides() {
    runtimeOverrides = {};
    runtimeLoaded = false;
}
/** 将 runtime 字典转为 setDictOverrides 可用的 value→label 映射。 */
export function buildOverridesFromRuntime(payload) {
    const map = {};
    for (const [type, rows] of Object.entries(payload?.itemsByType || {})) {
        map[type] = {};
        for (const row of rows || []) {
            if (row.status && row.status !== 'ACTIVE')
                continue;
            if (!row.dictValue)
                continue;
            map[type][row.dictValue] = row.dictLabel || row.dictValue;
        }
    }
    return map;
}
function entriesToOptions(map) {
    return Object.entries(map || {}).map(([value, label]) => ({ value, label }));
}
export const DICT = {
    device_type: { AI_CABINET_V1: 'AI智能柜 V1' },
    session_state: {
        CREATED: '已创建',
        OPENING: '开门中',
        SHOPPING: '购物中',
        RECOGNIZING: '识别商品中',
        WAITING_UPLOAD: '录像上传中',
        SETTLING: '结算中',
        COMPLETED: '已完成',
        DISPUTED: '待审核',
        FAILED: '失败',
        CANCELLED: '已取消'
    },
    upload_status: {
        NONE: '无需上传',
        LOCAL_QUEUED: '待上传',
        UPLOADING: '上传中',
        UPLOADED: '已上传',
        FAILED: '上传失败'
    },
    dispute_status: { OPEN: '待审核', RESOLVED: '已结案', CLOSED: '已关闭' },
    dispute_resolution: {
        KEEP: '维持原账单',
        WAIVE: '免单并退款',
        CONFIRM: '按识别清单结案',
        ADJUST: '按调整明细落账'
    },
    dispute_category: {
        USER_APPEAL: '用户申诉',
        RECOGNITION: '识别争议',
        VIDEO_MISSING: '录像缺失',
        PAYMENT: '支付相关',
        INVENTORY: '库存相关',
        BILL: '账单争议',
        OTHER: '其他'
    },
    dispute_priority: {
        LOW: '低',
        NORMAL: '普通',
        HIGH: '高',
        URGENT: '紧急'
    },
    pay_channel: {
        WECHAT: '微信',
        ALIPAY: '支付宝',
        PAYSCORE: '微信支付分',
        MOCK: '其他',
        BALANCE: '余额',
        UNKNOWN: '未知'
    },
    /** 手机验证流水 · 验证渠道（与 pay_channel 不同，含 SMS 等） */
    verify_channel: {
        SMS: '短信验证码',
        SMS_RESET: '短信重置密码',
        WECHAT: '微信',
        ALIPAY: '支付宝'
    },
    /** 站内信 / notification_log.biz_type */
    // MA-142：DISPUTE 在 consumer 端展示「售后」、merchant 端展示「争议」是**有意**的受众话术差异
    // （双方对同一业务的惯用词不同），对齐口径时以此为据，不要当缺陷改；活动触达复用营销组值。
    notification_biz_type: {
        ORDER: '订单',
        RECHARGE: '充值',
        REPLENISHMENT: '补货',
        DISPUTE: '争议/售后',
        COUPON: '优惠券',
        POINTS: '积分',
        RECALL: '用户召回',
        MERCHANT: '商户通知',
        SETTLEMENT: '结算',
        SESSION: '购物会话',
        OPS_MANUAL: '运营手工',
        // V436（MA-135）：每日批量落库的两个高频值，缺它们 admin 站内信页整片「未知」
        DAILY_INCOME: '日结收入',
        FEE_REMINDER: '欠费提醒',
        REFUND: '退款',
        BALANCE_REFUND: '余额退款',
        WITHDRAW_SUCCESS: '提现成功',
        WITHDRAW_FAILED: '提现失败',
        MERCHANT_QUALIFICATION: '商户资质审核'
    },
    /** 设备租赁账单状态（V436，MA-131）：词表与 site_rent_bill_status 同族对齐 */
    device_rental_bill_status: { UNPAID: '待付', PAID: '已付', VOID: '已作废' },
    recharge_status: {
        CREATED: '已创建',
        PENDING: '待支付',
        PAID: '已支付',
        SUCCESS: '成功',
        FAILED: '失败',
        REFUNDED: '已退款',
        CANCELLED: '已取消',
        CLOSED: '已关闭'
    },
    risk_event_type: {
        MULTI_DEVICE: '多设备异常',
        HIGH_FREQUENCY: '高频开门',
        DISPUTE_SPIKE: '争议激增',
        PAYMENT_FAIL: '支付失败聚集',
        BLACKLIST_HIT: '黑名单命中',
        MALICIOUS_OPEN: '高频恶意开门',
        DISPUTE_CREATED: '用户发起争议',
        FREQUENT_DISPUTE: '频繁发起争议',
        BLACKLIST_ADD: '人工加入黑名单',
        BLACKLIST_AUTO: '自动加入黑名单',
        FRAUD: '欺诈嫌疑',
        ABNORMAL: '异常行为'
    },
    risk_severity: {
        INFO: '提示',
        WARN: '警告',
        BLOCK: '已拦截',
        HIGH: '高风险',
        CRITICAL: '严重'
    },
    feedback_type: {
        COMPLAINT: '投诉',
        SUGGESTION: '建议',
        BUG: '缺陷',
        PRAISE: '表扬'
    },
    /** 消费者故障报修 · 问题类型（运营可在字典管理调整文案/增删选项） */
    device_fault_issue: {
        DOOR_OPEN: '打不开门',
        DOOR_WONT_OPEN: '打不开门',
        DOOR_CLOSE: '门关不上',
        DOOR_WONT_CLOSE: '门关不上',
        PRODUCT: '商品异常',
        PAYMENT: '扣款问题',
        OTHER: '其他'
    },
    feedback_status: {
        PENDING: '待处理',
        HANDLED: '已回复',
        CLOSED: '已关闭',
        WITHDRAWN: '已撤回'
    },
    /** V666 消费者故障报修状态（运营异常卡领取/结案回流） */
    device_fault_report_status: {
        PENDING: '待处理',
        PROCESSING: '处理中',
        HANDLED: '已处理',
        WITHDRAWN: '已撤回'
    },
    split_status: {
        PENDING: '待处理',
        LEDGER_ONLY: '仅记账',
        ACCRUED: '待分账',
        WECHAT_SUBMITTED: '已提交',
        WECHAT_FAILED: '失败',
        SUCCESS: '成功',
        SETTLED: '已完结',
        VOIDED: '已冲正'
    },
    merchant_status: { ACTIVE: '正常', INACTIVE: '停用', PENDING: '待审核' },
    online_status: { ONLINE: '在线', OFFLINE: '离线', UNKNOWN: '未知' },
    /** V675：device_info.power_supply_status 三方对齐，与 SysDictBootstrap 同步（NULL=无电源信号不入族）。 */
    device_power_supply_status: { MAINS: '市电供电', BATTERY: '备用电池' },
    device_lifecycle: {
        IDLE: '未投放',
        INBOUND: '入库',
        DEPLOYED: '投放',
        RETURNING: '返厂中',
        RETIRED: '退役'
    },
    device_coop_mode: {
        SELF: '自营',
        FRANCHISE: '加盟',
        CONSIGN: '联营'
    },
    // 投放场景（CB-049）：设备档案打标，同行把场景当运营第一分类维度；空=未分类
    device_scene_type: {
        OFFICE: '写字楼/办公室',
        CAMPUS: '校园',
        FACTORY: '工厂',
        HOSPITAL: '医院',
        TRANSIT: '交通枢纽',
        MALL: '商场',
        RESIDENCE: '社区/公寓',
        HOTEL: '酒店',
        GYM: '健身房'
    },
    repair_ticket_status: {
        OPEN: '待处理',
        IN_PROGRESS: '处理中',
        DONE: '已完成',
        CANCELLED: '已取消'
    },
    repair_ticket_source: {
        OPS: '平台创建',
        MERCHANT: '商户申请'
    },
    line_manager_status: {
        ACTIVE: '启用',
        DISABLED: '停用'
    },
    announcement_status: {
        DRAFT: '草稿',
        PUBLISHED: '已发布',
        ARCHIVED: '已归档',
        DELETED: '已删除'
    },
    balance_refund_status: {
        PENDING_REVIEW: '待审核',
        REFUNDED: '已退款',
        REJECTED: '已驳回',
        FAILED: '失败',
        PROCESSING: '处理中',
        PARTIAL: '部分退款',
        WITHDRAWN: '已撤回'
    },
    announcement_audience: {
        ALL: '全部用户',
        MERCHANT: '商户',
        CONSUMER: '消费者'
    },
    user_role: {
        CONSUMER: '消费者',
        OPERATOR: '运营账号',
        MERCHANT: '商户',
        OPS: '运营'
    },
    promotion_type: {
        FULL_REDUCE: '满减',
        DISCOUNT: '折扣',
        BUY_GIFT: '买赠',
        SECOND_HALF: '第二件半价',
        NEW_USER: '新客',
        POINTS: '积分',
        // v1 可执行的 SKU 级活动（CB-082）
        SKU_REDUCE: '商品立减',
        SKU_DISCOUNT: '商品折扣',
        SKU_FIXED_PRICE: '一口价'
    },
    /** 活动展示位（CB-082）：banner 必选，两个弹窗位互斥 */
    promotion_placement_position: {
        BANNER: '轮播横幅',
        POPUP_BEFORE_OPEN: '开门前弹窗',
        POPUP_AFTER_CLOSE: '关门后弹窗'
    },
    coupon_type: {
        AMOUNT_OFF: '满减券',
        PERCENT_OFF: '折扣券',
        FREE_SHIPPING: '免运费',
        EXCHANGE: '兑换券'
    },
    /**
     * 通用启用态（优惠券/活动等）+ **一型两义**：PromotionsView 用同一型渲染营销活动状态，
     * DRAFT/STOPPED 只服务于后者（`PromotionService` 建单即写 DRAFT、`stop()` 写 STOPPED）。
     * 库/种子只有 ACTIVE/INACTIVE/ENDED ⇒ 运行时下拉不出这两项，但 `displayLabel` 靠基线兜底译名；
     * **删这两键会把「草稿/已停止」洗成「未知」**（MA-146 复核订正，勿顺手对齐）。
     */
    enable_status: {
        ACTIVE: '启用',
        INACTIVE: '停用',
        ENDED: '已结束',
        DRAFT: '草稿',
        STOPPED: '已停止'
    },
    /** R20 P3-1：纯启用/停用通用族（仅 ACTIVE/INACTIVE）。与 enable_status 分离：enable_status 因 MA-146
     *  一型两义 DRAFT/STOPPED 别名导致两端口键集不相等，门禁跨端对齐会红，故启用停用列另起此族。 */
    active_inactive_status: {
        ACTIVE: '启用',
        INACTIVE: '停用'
    },
    /** R20 P3-1 第 11 批：user_info 账号状态专用三值族。DELETED=AU-149 账号注销匿名化
     *  （AccountService 写入，AuthService 登录闸门拒绝）；不入 active_inactive_status 通用族——
     *  通用族仅两值，硬塞会把「注销」与「停用」混进同一语义池。 */
    user_account_status: {
        ACTIVE: '正常',
        INACTIVE: '停用',
        DELETED: '已注销'
    },
    /** R20 P3-1 第 13 批：审批链两列域不同（instance 无 SKIPPED）必须分族；V663 cancelPending 写 CANCELLED，族与 CHECK 同步扩域。 */
    approval_instance_status: {
        PENDING: '待审批',
        APPROVED: '已通过',
        REJECTED: '已驳回',
        CANCELLED: '已取消'
    },
    approval_task_status: {
        PENDING: '待审批',
        APPROVED: '已通过',
        SKIPPED: '已跳过',
        REJECTED: '已驳回'
    },
    /** R20 P3-1 第 13 批：用户券状态（发放/核销/过期；V621 退款冻结未用券 FROZEN）。 */
    coupon_status: {
        UNUSED: '待使用',
        USED: '已使用',
        EXPIRED: '已过期',
        FROZEN: '已冻结',
        REVOKED: '已撤销'
    },
    /** R20 P3-1 第 14 批：OTA 发布/设备升级进度（升级域=OtaService ALLOWED_PROGRESS_STATUS 白名单，
     *  normalizeProgressStatus 对白名单外 fail-closed）；通知发送域单值 SENT（全仓写点恒 SENT，零 FAILED）。 */
    ota_release_status: {
        DRAFT: '草稿',
        PUBLISHED: '已发布',
        UNPUBLISHED: '已下架'
    },
    ota_upgrade_status: {
        IDLE: '未开始',
        DOWNLOADING: '下载中',
        INSTALLING: '安装中',
        SUCCESS: '成功',
        FAILED: '失败'
    },
    notification_log_status: {
        SENT: '已发送',
        FAILED: '投递失败',
        CLOSED: '已关闭'
    },
    /** R20 P3-1 第 15 批：线路链（V133/V358 重建后模型）。line_device {ACTIVE,INACTIVE} 复用
     *  active_inactive_status 通用族；读侧遗留 BOUND 为旧表死值容忍（无写点）。 */
    line_route_status: {
        ACTIVE: '启用中',
        ARCHIVED: '已归档'
    },
    line_route_member_status: {
        ACTIVE: '在册'
    },
    warehouse_inbound_status: {
        COMPLETED: '已完成'
    },
    /** H-03/H-04（V647）：调拨单 / 危险配置复核单状态族，与 SysDictBootstrap 同步新增；
     *  PARTIALLY_RECEIVED / BREAK_GLASS_PENDING 此前无标签且超 VARCHAR(16) 写不进库。 */
    warehouse_transfer_status: {
        DRAFT: '草稿',
        SHIPPED: '已发运',
        PARTIALLY_RECEIVED: '部分收货',
        RECEIVED: '已收货',
        CANCELLED: '已取消'
    },
    system_config_change_status: {
        PENDING: '待复核',
        APPROVED: '已批准',
        REJECTED: '已驳回',
        EXPIRED: '已过期',
        WITHDRAWN: '已撤回',
        BREAK_GLASS_PENDING: '破窗待生效'
    },
    /** L-15（V649）：月结调整单 / 调拨在途账状态族，与 SysDictBootstrap 同步新增。 */
    settlement_bill_adjustment_status: {
        PENDING: '待审批',
        APPROVED: '已通过',
        REJECTED: '已驳回',
        CANCELLED: '已取消'
    },
    warehouse_transfer_in_transit_status: {
        IN_TRANSIT: '在途',
        PARTIALLY_RECEIVED: '部分收货',
        RECEIVED: '已收货',
        CLOSED: '已结清'
    },
    /** R20 P3-1 第 19 批（CI 红灯 V651）：10 份存量迁移 13 个状态列纳入三方对齐，与 SysDictBootstrap 同步。 */
    notification_dispatch_outbox_status: {
        PENDING: '待投递',
        FAILED: '失败退避',
        SENT: '已投递',
        DEAD: '重试超限',
        CLOSED: '已关闭停投'
    },
    settlement_payee_status: {
        ACTIVE: '启用',
        DISABLED: '停用'
    },
    settlement_payee_account_status: {
        ACTIVE: '启用',
        DISABLED: '停用'
    },
    device_settlement_credential_status: {
        ACTIVE: '生效',
        REVOKED: '已吊销'
    },
    device_event_outbox_status: {
        PENDING: '待投递',
        FAILED: '失败退避',
        SENT: '已投递',
        DEAD: '重试超限'
    },
    merchant_wallet_adjust_hold_status: {
        HELD: '冻结待审',
        RELEASED: '已解冻',
        REVERSED: '已冲正'
    },
    merchant_qualification_status: {
        PENDING: '待审核',
        APPROVED: '已通过',
        REJECTED: '已驳回'
    },
    merchant_exit_status: {
        NONE: '未退出',
        EXIT_FROZEN: '退出冻结',
        EXIT_OBSERVING: '退出观察期',
        EXIT_SETTLED: '已清算',
        EXIT_COMPLETED: '已退出'
    },
    merchant_debt_recovery_status: {
        OPEN: '待追偿',
        RECOVERED: '已追回',
        WRITTEN_OFF: '已核销'
    },
    provider_profit_sharing_instruction_status: {
        PENDING: '待提交',
        SUBMITTED: '已提交',
        RETURN_PENDING: '回退待处理',
        RETURNED: '已回退',
        FAILED: '失败'
    },
    recall_target_status: {
        ISSUED: '已发券',
        CONTROL_HELD: '对照组',
        SKIPPED_COOLDOWN: '冷却跳过'
    },
    cs_money_action_status: {
        RESERVED: '已预留',
        PENDING_APPROVAL: '待审批',
        APPROVED: '已批准',
        REJECTED: '已驳回',
        EXECUTED: '已执行',
        RELEASED: '已释放'
    },
    merchant_incident_alert_status: {
        PENDING: '待通知',
        SENT: '已通知',
        ACKED: '已确认',
        RESOLVED: '已解决'
    },
    /** R20 P3-1 第 16 批：杂项尾批 7 族。pull_off_task 零运行时写点（恒 DDL 默认 OPEN）单值族；
     *  preauth 域与 V141:13 DDL COMMENT 同口径；user_realname_auth.auth_status 设计性恒 0 行排除不入族。 */
    invoice_request_status: {
        PENDING: '待开票',
        ISSUED: '已开票',
        REJECTED: '已驳回',
        DELIVERED: '已交付',
        RED_FLUSH_PENDING: '待红冲',
        RED_FLUSHED: '已红冲',
        WITHDRAWN: '已撤回'
    },
    external_import_status: {
        PARSED: '已解析',
        COMMITTED: '已入库'
    },
    device_rental_deposit_status: {
        HELD: '已收取',
        SETTLED: '已结算',
        VOIDED: '已作废'
    },
    device_mqtt_credential_status: {
        ACTIVE: '生效中',
        REVOKED: '已吊销'
    },
    pull_off_task_status: {
        OPEN: '待下柜',
        RESOLVED: '已处理'
    },
    preauth_status: {
        NONE: '无预授权',
        FROZEN: '已冻结',
        CAPTURED: '已扣款',
        RELEASED: '已释放'
    },
    quality_status: {
        PENDING: '待验收',
        PASSED: '验收通过'
    },
    /** MA-018：货位状态（原 enable_status.DISABLED 的归属，避免同名「停用」出现在同一字典里） */
    bin_status: {
        ACTIVE: '启用',
        DISABLED: '停用'
    },
    /** 商户/线长钱包流水 · 关联业务类型 */
    // MA-144：DB（V349）有、基线无——runtime 未加载时 SkuListView 首屏闪「未知」
    sku_operation_scope: {
        DIRECT: '直营',
        NON_DIRECT: '非直营'
    },
    ops_fee_type: {
        SITE_RENT: '场地租金',
        DATA_FEE: '流量费'
    },
    device_fault_code: {
        OFFLINE_TIMEOUT: '离线超时',
        TEMP_ABNORMAL: '温度异常',
        DOOR_STUCK: '门锁异常',
        CAMERA_FAULT: '摄像头故障',
        NETWORK_UNSTABLE: '网络不稳',
        POWER_FAULT: '供电异常'
    },
    risk_disposition_status: {
        OPEN: '待处置',
        AUTO_CLEARED: '自动结清',
        ACKED: '已确认'
    },
    wallet_ref_type: {
        ORDER: '订单',
        WITHDRAW: '提现',
        OPS_ADJUST: '运营调账',
        COMMISSION_DAILY: '日结佣金',
        SPLIT: '分账',
        SPLIT_PARTIAL: '分账增额',
        SPLIT_PARTIAL_REV: '分账增额冲正',
        // MA-140：RevenueSplitService 冲正实际写入的 ref_type，基线缺项=两端显示「关联/未知」
        SPLIT_REV: '分账冲正',
        RECHARGE: '充值',
        REFUND: '退款',
        SEED: '演示初始'
    },
    sku_enrollment_status: {
        DRAFT: '草稿',
        MAPPING: '映射中',
        TESTED: '已测试',
        PRODUCTION: '生产'
    },
    fund_ledger_type: {
        ORDER_PAYMENT: '订单支付',
        PLATFORM_FEE: '平台抽成',
        CHANNEL_FEE: '通道费',
        MERCHANT_CREDIT: '商户入账'
    },
    /** 商户/线长钱包流水类型 */
    wallet_ledger_type: {
        MERCHANT_CREDIT: '商户入账',
        LINE_COMMISSION: '线长佣金',
        WITHDRAW_FREEZE: '提现冻结',
        WITHDRAW_RELEASE: '提现解冻',
        WITHDRAW_PAID: '提现打款',
        ADJUST: '调账',
        REVERSE: '冲正',
        SPLIT_CREDIT: '分账入账',
        SPLIT_PARTIAL_CREDIT: '分账增额入账',
        SPLIT_REVERSE: '分账冲正',
        SPLIT_PARTIAL_REVERSE: '分账增额冲正'
    },
    fund_direction: {
        IN: '收入',
        OUT: '支出'
    },
    device_ops_event: {
        OFFLINE: '离线',
        NO_SALES: '无销售',
        UNLOCK: '开锁',
        FAULT: '故障/锁机',
        AISLE_AUDIT: '盘点巡检',
        MAINBOARD: '主板'
    },
    repair_fault_type: {
        DOOR: '门锁',
        COOLING: '制冷',
        NETWORK: '网络',
        PAYMENT: '支付',
        VISION: '识别',
        POWER: '供电',
        OTHER: '其他'
    },
    line_withdraw_status: {
        PENDING_REVIEW: '待审核',
        APPROVED: '已通过',
        PAYING: '打款中',
        PAID: '已打款',
        REJECTED: '已驳回',
        FAILED: '失败',
        CANCELLED: '已取消' // R6-F3：cancelFailedLocked 的真实终态（与 bootstrap/V455 同值）
    },
    merchant_withdraw_status: {
        PENDING_REVIEW: '待审核',
        APPROVED: '已通过',
        PAYING: '打款中',
        PAID: '已打款',
        REJECTED: '已驳回',
        FAILED: '失败',
        CANCELLED: '已取消'
    },
    supplier_status: { ACTIVE: '启用', INACTIVE: '停用' },
    purchase_order_status: {
        PENDING_APPROVAL: '待审批',
        CREATED: '待收货',
        PARTIAL_RECEIVED: '部分收货',
        RECEIVED: '已收货',
        REJECTED: '已驳回',
        CANCELLED: '已取消'
    },
    warehouse_status: { ACTIVE: '正常', INACTIVE: '停用' },
    warehouse_outbound_status: {
        DRAFT: '待拣货',
        PICKED: '已拣货',
        SHIPPED: '已领出',
        CANCELLED: '已取消'
    },
    // 铁律 80 / CB-074（2026-10-29）：分仓→柜这段是自提自送，没有「发运/在途/签收」三段物流。
    // 口径改成「领货（出分仓）→ 上柜（现场实收）」；「已领未上柜」就是差额，不是运输状态。
    // CANCELLED 由 WarehouseService（:920/:989/:997/:1017 出库单撤销）与 InTransitService:134 真实写入，
    // 缺了它后台/小程序会显示「未知」（dictLabel 对未登记的 SCREAMING_SNAKE 码兜底成「未知」）。
    handover_status: {
        PENDING: '未交接',
        READY: '已拣待领',
        IN_TRANSIT: '已领未上柜',
        PARTIAL: '部分上柜',
        RECEIVED: '已上柜',
        CANCELLED: '已取消'
    },
    in_transit_status: {
        IN_TRANSIT: '未结清',
        RECEIVED: '已结清',
        CANCELLED: '已取消',
        LOST: '丢失',
        DAMAGED: '破损'
    },
    // 后 3 个是「代码在写、字典没有」的补集（D28-B11）：盘点调整 / 货位增减 / 撤销领货回库。
    // 新增值不需要迁移：SysDictBootstrap 启动时 ensureMissingDictItems 会给已存在的库补种。
    warehouse_movement_type: {
        PURCHASE_RECEIVE: '采购收货',
        PURCHASE_RETURN: '采购退货',
        MANUAL_INBOUND: '手工入库',
        OUTBOUND: '出库',
        OUTBOUND_SHIP: '领货出库',
        OUTBOUND_CANCEL: '领货撤销回库',
        RETURN: '退回',
        ADJUSTMENT: '库存调整',
        STOCKTAKE: '盘点调整',
        BIN_STOCK: '货位变动',
        // 审计 2026-12 §11 P2 #1/#2：货位间移库（净和 0）与调拨在途损耗（核销+到账对冲）。
        BIN_MOVE_OUT: '货位移出',
        BIN_MOVE_IN: '货位移入',
        TRANSFER_LOSS: '调拨损耗核销',
        TRANSFER_LOSS_ARRIVAL: '调拨损耗到账对冲',
        // 批次2 作废/下架退回（第10轮批次3 治理收口）：采购退货作废回库 / 下架退回仓库
        PURCHASE_RETURN_VOID: '采购退货作废',
        PULL_OFF_RETURN: '下架退回'
    },
    business_reference_type: {
        PURCHASE_ORDER: '采购单',
        PURCHASE_RETURN: '采购退货',
        OUTBOUND_ORDER: '出库单',
        WAREHOUSE_INBOUND: '仓库入库',
        WAREHOUSE_OUTBOUND: '仓库出库',
        REPLENISHMENT_TASK: '补货任务',
        INVENTORY_ADJUSTMENT: '库存调整',
        MANUAL: '人工操作',
        DEMO_SEED: '演示播种期初',
        OPENING_BACKFILL: '建账补记',
        WRITE_OFF: '报损核销',
        GUEST_WATER: '客情用水',
        // 库存流水「关联业务」列会取这几个码（盘点单/货位/调拨出进），缺一个就在流水页显示「未知」。
        STOCKTAKE: '盘点单',
        BIN_INBOUND: '货位入库',
        TRANSFER_OUT: '调拨出库',
        TRANSFER_IN: '调拨入库',
        // 审计 2026-12 §11 P2 #1/#2：货位间移库 / 调拨在途损耗流水的关联业务码。
        BIN_MOVE: '货位间移库',
        TRANSFER: '调拨单',
        TRANSFER_RETURN_IN: '调拨退回入库',
        // 下架退回仓库流水的关联业务类型（ReplenishmentService 下架任务回库）
        REPLENISH: '补货'
    },
    /** 审批待办 / approval_instance.biz_type（与 sys_dict approval_biz_type 对齐） */
    approval_biz_type: {
        MERCHANT_REPLEN_REQUEST: '商户要货',
        PURCHASE_ORDER: '采购单',
        MERCHANT_WITHDRAW: '商户提现',
        LINE_WITHDRAW: '线长提现',
        BALANCE_REFUND: '余额退款',
        MERCHANT_WALLET_ADJUST: '商户调账',
        MERCHANT_ONBOARD: '商户进件',
        INVENTORY_LOSS_ADJUSTMENT: '盘亏/仓库报损',
        WAREHOUSE_STOCKTAKE_DIFF: '仓库盘点差异',
        PULL_OFF: '柜机下架',
        SETTLEMENT_BILL_ADJUSTMENT: '月结调整单'
    },
    replenishment_route_status: {
        PLANNED: '待执行',
        IN_PROGRESS: '执行中',
        COMPLETED: '已完成',
        CANCELLED: '已取消'
    },
    replenishment_task_status: {
        PENDING: '待处理',
        IN_PROGRESS: '进行中',
        COMPLETED: '已完成',
        CANCELLED: '已取消'
    },
    replenishment_request_status: {
        SUBMITTED: '待审核',
        ACCEPTED: '已接单',
        REJECTED: '已驳回',
        COMPLETED: '已完成'
    },
    inventory_lot_status: {
        ON_SALE: '在售',
        NEAR_EXPIRY: '临期',
        BLOCKED: '已冻结',
        DEPLETED: '已耗尽'
    },
    pull_off_reason: {
        EXPIRED: '已过期',
        NEAR_EXPIRY: '临期'
    },
    exception_severity: { CRITICAL: '紧急', HIGH: '高', MEDIUM: '中', LOW: '低' },
    exception_status: { OPEN: '待处理', PROCESSING: '处理中', RESOLVED: '已解决', CLOSED: '已关闭' },
    exception_type: {
        DISPUTE: '消费争议',
        LOW_STOCK: '低库存',
        EXPIRY: '临期商品',
        REPLENISHMENT_REQUIRED: '待补货',
        DEVICE_OFFLINE: '设备离线',
        DEVICE_FAULT: '设备故障',
        DOOR_OPEN_TOO_LONG: '长时间未关门',
        OPEN_TIMEOUT: '开门超时',
        UPLOAD_STUCK: '录像上传滞留',
        RECOGNITION_STUCK: '识别滞留',
        RECOGNITION_TIMEOUT: '识别超时',
        RECOGNITION_FAILED: '识别存疑需人工审核',
        RECOGNITION_UNAVAILABLE: '识别服务不可用',
        BALANCE_INSUFFICIENT: '余额不足',
        SETTLEMENT_FAILED: '结算失败',
        SETTLEMENT_STUCK: '结算滞留',
        SETTLEMENT_FINALIZE_PENDING: '已扣款结算收尾未完成',
        INVENTORY_MISMATCH: '库存差异',
        // 货道账实差异：批 3b 第十一刀停产者（V445 置 INACTIVE），键**保留**作历史行兜底译名，勿删
        SLOT_DISCREPANCY: '货道账实差异',
        // MA-143：以下 14 值此前只在 DB/Bootstrap（G7 §7.27 补集 + 将邑码），
        // runtime 未加载时 admin 首屏落「未知」——三源对齐
        JIANGYI_CLASS_MAPPING_MISS: '将邑识别映射未命中',
        TEMP_ABNORMAL: '温度异常',
        RESTOCK_SESSION_TIMEOUT: '补货会话超时',
        RESTOCK_RECOGNITION_TIMEOUT: '补货识别超时',
        RESTOCK_TASK_TIMEOUT: '补货任务超时',
        FAILED_SESSION_HOLD_CLEAR: '会话预授权悬挂已清扫',
        DISPUTE_ADJUST_MISMATCH: '争议补差账实漂移',
        DISPUTE_FINALIZE_FAILED: '争议资金已处理但工单收尾失败',
        COUPON_MARKUSED_FAILED: '券核销失败',
        CHARGE_PENDING_STALE: '渠道扣款回执超时',
        UNPAID_CANCEL_NET_BLOCKED: '待支付净入账阻断取消',
        SCHEDULED_TASK_STALE: '定时任务停摆',
        ALERT_CHANNEL_UNCONFIGURED: '运营告警渠道未配置',
        SCHEDULING_POOL_CAPACITY_RISK: '调度并发超连接池上限',
        XXL_JOB_WIRING_BROKEN: 'XXL-JOB 执行器接线异常',
        SPLIT_EXCEPTION: '分账待跟进',
        VISION_ANOMALY: '视觉异常（端侧）',
        WRITE_OFF_UNDETERMINED: '报损责任待认定',
        APPROVAL_TIMEOUT: '审批超时未处理',
        SETTLEMENT_ANOMALY: '结算异常',
        DEVICE_EMPTY_ORDER_RATE: '柜机空单率异常',
        // 2026-12-24 本轮新异常卡：标签取各 report 站点 title 原文，与 SysDictBootstrap 对齐
        PAYSCORE_RECONCILE_STUCK: '支付分查单对账连续失败',
        RECOGNITION_CONTRADICTION: '终态后收到矛盾识别结果',
        INVENTORY_DRIFT_DEVICE: '柜机库存/识别漂移异常',
        RECOGNITION_SKU_DRIFT: 'SKU识别率漂移异常',
        INVOICE_DELIVERY_OVERDUE: '发票交付逾期',
        CABINET_PNL_NEGATIVE_3M: '单柜连续3月P&L为负',
        RESTOCK_TASK_OVERDUE: '补货任务逾期未处理',
        WH_TRANSFER_OVERDUE: '仓间调拨逾期未处理',
        // 2026-12-24 批次B补字典：过期退积分会员缺失 / 供应商证照异常 / 调拨在途超时
        POINTS_REFUND_MEMBER_ABSENT: '积分退回会员不存在',
        SUPPLIER_CREDENTIAL: '供应商资质证照异常',
        TRANSFER_IN_TRANSIT_OVERDUE: '调拨在途超时未收货',
        BAD_CABINET_SUSPECT: '坏柜嫌疑',
        DEVICE_EVENT_OUTBOX_DEAD: '设备事件投递死信',
        INVOICE_RED_FLUSH_PENDING: '已开票订单退款待红冲',
        // 与 SysDictBootstrap exception_type 同步：此前前端缺项，异常台类型列落英文/未知
        NOTIFICATION_DEAD: '通知重试达上限未送达',
        WITHDRAW_PAYING_MANUAL: '商户提现打款中待核对',
        LINE_WITHDRAW_PAYING_MANUAL: '线长提现打款中待核对',
        PLATFORM_FUND_PAYOUT_MISSING: '提现已打款但资金池无出款流水',
        // 2026-12-30 新异常卡：标签与 SysDictBootstrap exception_type 对齐（runtime 未加载时不落「未知」）
        DISPUTE_WITHDRAW_FINALIZE_FAILED: '消费者撤回争议已扣款但工单收尾失败',
        LINE_WITHDRAW_TICKET_MISSING: '线长提现待确认但票据存储未装配'
    },
    ops_exception_action: {
        OPS_EXCEPTION_CLAIM: '领取异常',
        OPS_EXCEPTION_TRANSFER: '转派异常',
        OPS_EXCEPTION_NOTE: '添加备注',
        OPS_EXCEPTION_RETRY: '重试识别/结算',
        OPS_EXCEPTION_RETRY_SUCCESS: '重试成功',
        OPS_EXCEPTION_CANCEL_SESSION: '取消会话并释放设备',
        OPS_EXCEPTION_MANUAL_RESOLVE: '人工处置（确认商品/免单）',
        OPS_EXCEPTION_RESOLVE: '标记已解决',
        OPS_EXCEPTION_AUTO_RESOLVE: '系统自动解决',
        MERCHANT_OPS_EXCEPTION_RESOLVE: '商家处理异常'
    },
    reconciliation_status: {
        MATCHED: '已平账',
        MISMATCH: '存在差异',
        EMPTY: '无交易',
        PENDING: '待处理',
        FAILED: '失败'
    },
    /** 对账平台账单行 trade_type（mock 为 PAY/RECHARGE；渠道账单偶发写入渠道码） */
    platform_bill_trade_type: {
        PAY: '支付',
        RECHARGE: '充值',
        REFUND: '退款',
        WECHAT: '微信支付',
        ALIPAY: '支付宝支付'
    },
    settlement_batch_status: {
        PENDING: '待结算',
        PROCESSING: '结算中',
        SETTLED: '已结算',
        PAID: '已支付',
        FAILED: '失败',
        PARTIAL_FAILED: '部分失败',
        COMPLETED: '已完成',
        // CB-098（2026-12-08）：退款冲正批次的展示口径——不得再显示「已结算」
        VOIDED: '已冲正',
        PARTIAL_VOIDED: '部分冲正'
    },
    /** 商户月度结算单状态（V330，CB-020），与 settlement_batch_status 是两套枚举 */
    merchant_settlement_bill_status: {
        PENDING: '待确认',
        CONFIRMED: '已确认',
        VOIDED: '已作废'
    },
    sku_status: { ACTIVE: '在售', INACTIVE: '停用', DISABLED: '禁售' },
    // 商品建档枚举字段走字典维护（CB-026，采纳银豹「单位/分类先维护再选择」范式）：
    // sku_unit 基线给常见单位兜底，运营可在「字典管理」增删；sku_brand 是开放集，基线为空、完全由运营维护。
    sku_unit: {
        件: '件',
        瓶: '瓶',
        罐: '罐',
        盒: '盒',
        袋: '袋',
        桶: '桶',
        个: '个'
    },
    sku_brand: {},
    order_status: {
        PENDING: '待支付',
        PROCESSING: '处理中',
        PAID: '已支付',
        COMPLETED: '已完成',
        DISPUTED: '争议中',
        REFUNDED: '已退款',
        PARTIAL_REFUNDED: '部分退款',
        FAILED: '处理失败',
        CANCELLED: '已取消'
    },
    /** 备货单状态（V678 ops prep order，P1 第一批）：后台备货单页共用，勿与 order_status 混用 */
    prep_order_status: {
        DRAFT: '待确认',
        LOCKED: '已生成',
        COMPLETED: '已完成',
        CANCELLED: '已撤销'
    },
    route_code: {
        R01: '路线 R01',
        'R-DEMO-01': '演示路线 01',
        'R-DEMO-02': '演示路线 02',
        'R-DEMO-X': '演示路线 X'
    },
    scheduled_task_group: {
        DEVICE: '设备',
        TRADE: '交易',
        OPS: '运维',
        SYSTEM: '系统',
        WAREHOUSE: '仓储',
        MERCHANT: '商户',
        FINANCE: '财务',
        MARKETING: '营销'
    },
    wallet_entry_type: {
        ADJUST: '运营调整',
        COMMISSION: '佣金入账',
        COMMISSION_DAILY: '日结佣金',
        BOUNTY: '地推赏金',
        WITHDRAW_FREEZE: '提现冻结',
        WITHDRAW_RELEASE: '提现解冻',
        WITHDRAW_PAID: '提现打款',
        SPLIT_CREDIT: '分账入账',
        SPLIT_PARTIAL_CREDIT: '分账增额入账',
        SPLIT_REVERSE: '分账冲正',
        SPLIT_PARTIAL_REVERSE: '分账增额冲正',
        RECHARGE: '充值',
        RECHARGE_REFUND: '充值退款',
        BALANCE_REFUND: '余额退款',
        BALANCE_REFUND_FREEZE: '退款申请冻结',
        BALANCE_REFUND_RELEASE: '退款申请解冻',
        REFUND: '退款',
        SETTLE: '结算入账',
        PAYOUT: '打款',
        FEE: '手续费',
        // V436（MA-132/133）：后端真实写入但字典缺项（佣金冲回 / 提现手续费 / 补货员出账）
        COMMISSION_CLAWBACK: '佣金冲回',
        WITHDRAW_FEE: '提现手续费',
        WITHDRAW_PAYOUT: '提现出账',
        // CB-086：平台兜底核销（欠款清零流水）
        ARREARS_WRITEOFF: '欠款核销'
    },
    session_kind: {
        CONSUMER: '消费',
        RESTOCK: '补货',
        OPS: '运维',
        STOCKTAKE: '盘点'
    },
    restock_line_type: {
        RESTOCK: '上架',
        PULL_OFF: '下架'
    },
    ops_alert_type: {
        DISPUTE: '账单争议',
        DEVICE_OFFLINE: '设备离线',
        SALES_LOCKED: '柜机停售',
        UPLOAD_STUCK: '录像滞留',
        SESSION_STALE: '会话超时',
        LOW_STOCK: '库存不足',
        REPLENISHMENT: '补货任务',
        RECON_MISMATCH: '对账差异',
        SPLIT_EXCEPTION: '分账异常',
        PROFIT_SHARING_RETURN_FAILED: '分账回退失败',
        PROFIT_SHARING_MANUAL_SUPPLEMENT: '分账需人工补账',
        PROFIT_SHARING_RETURN_SUBMIT_FAILED: '分账回退提交失败',
        XXL_JOB_WIRING_BROKEN: 'XXL-JOB 执行器接线异常',
        SCHEDULED_TASK_STALE: '定时任务停摆',
        ALERT_CHANNEL_UNCONFIGURED: '运营告警渠道未配置',
        VISION_ANOMALY: '视觉异常告警',
        IN_TRANSIT_OVERDUE: '未上柜超时'
    },
    ad_asset_type: { IMAGE: '图片', VIDEO: '视频', H5: 'H5' },
    ad_campaign_status: { DRAFT: '草稿', RUNNING: '投放中', STOPPED: '已停止' },
    consistency_check_type: {
        ORDER_AMOUNT: '订单金额',
        PAYMENT_AMOUNT: '支付净额',
        PAID_GROSS_MISMATCH: '冻结毛额入账',
        INVENTORY_MISMATCH: '库存汇总',
        INVENTORY_ORPHAN_LOT: '孤儿批次',
        INVENTORY_NO_LOT_LEDGER: '无批次账本',
        POINTS_BALANCE: '积分余额',
        POINTS_IDENTITY: '积分恒等式',
        COUPON_ISSUED: '发券数量',
        COUPON_OVER_QUOTA: '发券超配额',
        WALLET_BALANCE: '用户钱包',
        MERCHANT_WALLET: '商户钱包',
        LINE_WALLET: '线路钱包',
        STAFF_WALLET: '补货员钱包',
        MERCHANT_WALLET_LEDGER_SUM: '商户钱包流水合计',
        LINE_WALLET_LEDGER_SUM: '线长钱包流水合计',
        STAFF_WALLET_LEDGER_SUM: '补货员钱包流水合计',
        WALLET_LEDGER_CHAIN: '钱包流水链断裂',
        REFUND_AMOUNT: '退款金额',
        ORDER_LINE_SUM: '订单行金额',
        COUPON_USED_LINK: '券核销关联',
        REVENUE_SPLIT_SUM: '分账金额',
        REVENUE_SPLIT_MISSING: '分账缺失',
        SLOT_SKU_MISMATCH: '货道SKU',
        SLOT_CAPACITY: '货道容量',
        SLOT_PHYSICAL: '货道盘点',
        WAREHOUSE_NEGATIVE: '仓存负库存',
        CROSS_LINK: '关联投影'
    },
    /** 一致性巡检「基准/对照」列：内部诊断码 → 中文（勿把 SALE_OK 等直接露出） */
    consistency_diag_code: {
        SALE_OK: '应有销售扣库流水',
        MISSING_SALE: '缺少销售扣库流水',
        INVENTORY_FLAG: '未标记已扣库',
        REFUND_OR_KEPT: '应有退款/留货库存流水',
        MISSING: '缺少退款/留货库存流水',
        LINKED: '应有关联订单'
    },
    /** 一致性巡检「表」列：英文表名 → 中文（原表名保留在 title 悬浮供排查） */
    consistency_table_name: {
        cabinet_order: '订单表',
        cabinet_order_line: '订单明细表',
        payment_operation: '支付流水表',
        user_account: '用户账户表',
        wallet_account: '钱包账户表',
        wallet_ledger: '钱包流水表',
        member: '会员表',
        device_sku_inventory: '柜机库存汇总表',
        device_sku_lot: '柜机库存批次表',
        inventory_movement: '库存流水表',
        warehouse_inventory: '仓存表',
        warehouse_outbound_line: '仓库出库明细表',
        coupon_definition: '优惠券定义表',
        user_coupon: '用户优惠券表',
        dispute_ticket: '争议工单表',
        recharge_order: '充值订单表',
        refund_flow: '退款流水表',
        order_revenue_split: '订单分账表',
        platform_fund_account: '平台资金池账户表'
    },
    sku_perf_level: {
        BEST_SELLER: '畅销',
        NORMAL: '正常',
        SLOW_MOVER: '慢销',
        NO_SALES: '无销量'
    },
    sku_review_status: {
        PENDING: '待评审',
        RECOMMEND_DELIST: '建议下架',
        DELISTED: '已下架',
        KEPT: '已保留'
    },
    member_level: {
        NORMAL: '普通',
        SILVER: '白银',
        GOLD: '黄金',
        PLATINUM: '铂金',
        DIAMOND: '钻石'
    },
    site_contract_status: { ACTIVE: '有效', EXPIRING: '临期', EXPIRED: '已到期' },
    /** 场地租金账单状态（V255 / SiteRentBillService，值同 CabinetConstants.FEE_BILL_STATUS_*） */
    site_rent_bill_status: { UNPAID: '待付', PAID: '已付', VOID: '已作废' },
    /** 柜机流量费账单状态（V256 / DeviceDataFeeBillService，值同 FEE_BILL_STATUS_*） */
    device_data_fee_bill_status: { UNPAID: '待付', PAID: '已付', VOID: '已作废' },
    /** 场地租金分账角色（SiteRentSplitService.PARTIES） */
    site_rent_party_type: {
        LANDLORD: '场地主',
        PLATFORM: '平台',
        MERCHANT: '商户',
        FRANCHISE: '加盟',
        OTHER: '其他'
    },
    device_env_type: { HUMIDITY: '湿度', VOLTAGE: '电压', POWER: '功耗' },
    device_lifecycle_action: {
        BIND: '绑定商户',
        UNBIND: '解绑',
        DEPLOY: '投放',
        UNDEPLOY: '撤回未投放',
        RETURN: '返厂',
        RETIRE: '退役',
        INBOUND: '入库'
    },
    stock_health_dim: { STOCKOUT: '断货', LOW: '低库存', NEAR_EXPIRY: '临期' },
    // 🔴 近效期预警的紧急度分档（后端 WarehouseExpiryAlert.urgency 的唯一展示口径）。
    //    阈值在后端（<0 已过期 / <=7 紧急 / <=30 临近 / 其余正常），**前端不得自行改文案**，
    //    否则同一状态在不同页面显示不一致（V320 遗留的硬编码 '正常' 被 lint 门禁判红，见 ESlint local/no-hardcoded-status-label）。
    expiry_urgency: {
        EXPIRED: '已过期',
        URGENT: '紧急（≤7天）',
        SOON: '临近（≤30天）',
        NORMAL: '正常'
    },
    // 月结单状态（V327 两步法 CB-017：DRAFT 可反复重生成，APPROVED 锁单）。
    //    与 warehouse_outbound_status 的 DRAFT 不同义，故单列一个类型，避免跨页串用。
    close_sheet_status: { DRAFT: '未审批', APPROVED: '已审批', VOIDED: '已作废' },
    // 月结期初来源：PERIOD_CLOSE=上一账期实盘结转（可信）/ BOOK=账面流水结转（须人工核对）
    close_sheet_opening_source: { PERIOD_CLOSE: '上期实盘结转', BOOK: '账面结转' },
    // 月结差异处置（后端 WarehouseCloseSheetLineDto.gapDisposition）
    close_sheet_disposition: {
        PENDING: '待认定',
        CLAIM: '已索赔',
        NORMAL_LOSS: '正常损耗',
        SURPLUS: '盘盈待查'
    },
    purchase_suggestion_reason: {
        SALES_DRIVEN: '销量驱动',
        TREND_FORECAST: '趋势预测',
        LOW_STOCK: '库存不足'
    },
    supplier_payable_status: { UNPAID: '未付', PARTIAL: '部分付款', PAID: '已付', CLOSED: '已关闭' },
    // P3-10（2026-11-12）：补偿任务状态此前只有库/dict 表、没进前端字典，客服查单只能看裸码。
    // 取值来源：CompensationTaskScheduler（PENDING/PROCESSING/COMPLETED/FAILED）。
    compensation_task_status: {
        PENDING: '待执行',
        PROCESSING: '执行中',
        COMPLETED: '已完成',
        FAILED: '失败'
    },
    // P3-10：V453 已把遗留码 VISIBLE 清掉、后端权威是 OPEN（SysDictBootstrap「盘点方式」），
    // 前端漏同步 ⇒ displayLabel('stocktake_mode','OPEN') 回落「未知」。此处对齐后端。
    stocktake_mode: { BLIND: '盲盘', OPEN: '明盘' },
    stocktake_status: {
        DRAFT: '草稿',
        IN_PROGRESS: '盘点中',
        COMPLETED: '已完成',
        ADJUSTED: '已调整',
        CANCELLED: '已取消'
    },
    stocktake_line_status: { PENDING: '未盘', MATCHED: '相符', DIFF: '有差异', ADJUSTED: '已调整' },
    merchant_alert_type: {
        LOW_STOCK: '低库存',
        EXPIRY: '临期',
        REPLENISHMENT_REQUIRED: '需补货',
        REPLENISHMENT: '补货任务',
        DEVICE_OFFLINE: '柜机离线',
        DEVICE_FAULT: '柜机故障',
        DISPUTE: '消费争议',
        SETTLEMENT_FAILED: '结算失败',
        RECOGNITION_FAILED: '识别结果需人工审核',
        RECOGNITION_TIMEOUT: '识别超时',
        RECOGNITION_NEEDS_REVIEW: '识别需人工审核',
        UPLOAD_STUCK: '视频上传滞留',
        SALES_LOCKED: '柜机停售',
        // MA-031（2026-11-02 R9）：待办四源能产出的类型必须全在此表内，否则行首渲染成「未知」。
        // 🔴 DOOR_OPEN_TOO_LONG 让位成「长时间未关门」（与 exception_type 同义），
        //    把「开门超时」留给真正的 OPEN_TIMEOUT —— 否则撞 DictLabelUniquenessIT（同 type 禁重名）。
        DOOR_OPEN_TOO_LONG: '长时间未关门',
        OPEN_TIMEOUT: '开门超时',
        RESTOCK_TASK_TIMEOUT: '补货任务超时',
        // 货道账实差异：批 3b 第十一刀停产者（V445 置 INACTIVE），键**保留**作历史行兜底译名，勿删
        SLOT_DISCREPANCY: '货道账实差异',
        INVENTORY_MISMATCH: '库存差异',
        // 历史存量告警类型：缺字典会在商户端行首渲染成「未知」，标签与 exception_type 对齐
        BALANCE_INSUFFICIENT: '余额不足',
        JIANGYI_AUTO_RESTOCK_SYNC_FAIL: '商品上架同步失败',
        JIANGYI_MULTI_SHELF_FAIL: '多柜商品上架失败',
        // 2026-12-30：撤回争议收尾失败带 deviceId 会进商户待办（按柜机 scope 下发），
        // 缺标签行首落「未知」；线长票据缺失无 device 不下发商户，一并登记防 scope 变化时漏译。
        DISPUTE_WITHDRAW_FINALIZE_FAILED: '消费者撤回争议已扣款但工单收尾失败',
        LINE_WITHDRAW_TICKET_MISSING: '线长提现待确认但票据存储未装配'
    },
    /** 商品类目：运营在字典管理维护；runtime 为准 */
    category_code: {},
    /** 组织类型（ops_org_node.node_type）：运营可增删；后端 OrgService 以其为写入白名单 */
    org_node_type: {
        HQ: '总部',
        REGION: '区域',
        BRANCH: '分公司'
    }
};
const STATUS_TAGS = {
    ACTIVE: 'success',
    ONLINE: 'success',
    COMPLETED: 'success',
    RECEIVED: 'success',
    SUCCESS: 'success',
    ON_SALE: 'success',
    MATCHED: 'success',
    RESOLVED: 'success',
    CLOSED: 'success',
    CREATED: 'info',
    DRAFT: 'info',
    PENDING: 'info',
    SUBMITTED: 'info',
    OPEN: 'warning',
    PROCESSING: 'warning',
    LOW: 'info',
    MEDIUM: 'warning',
    PARTIAL_RECEIVED: 'warning',
    PICKED: 'warning',
    IN_PROGRESS: 'warning',
    IN_TRANSIT: 'warning',
    NEAR_EXPIRY: 'warning',
    PARTIAL: 'warning',
    HIGH: 'warning',
    INACTIVE: 'danger',
    OFFLINE: 'danger',
    FAILED: 'danger',
    REJECTED: 'danger',
    CANCELLED: 'danger',
    BLOCKED: 'danger',
    LOST: 'danger',
    DAMAGED: 'danger',
    CRITICAL: 'danger',
    MISMATCH: 'danger'
};
export function dictLabel(type, code) {
    const key = String(code || '').toUpperCase();
    // 渠道标签钉死 baseline：运行时覆盖不得改渠道事实（见 PINNED_LABEL_DICT_TYPES）
    const override = isPinnedLabelDict(String(type))
        ? undefined
        : (runtimeOverrides[type]?.[key] ?? runtimeOverrides[type]?.[String(code || '')]);
    if (override)
        return override;
    const map = DICT[type];
    if (!map) {
        // 无字典类型时，避免把 SCREAMING_SNAKE 英文码直接露出给用户
        if (code && /^[A-Z][A-Z0-9_]*$/.test(String(code)))
            return '未知';
        return code || '暂无';
    }
    const hit = map[key] ?? map[code];
    if (hit)
        return hit;
    if (code && /^[A-Z][A-Z0-9_]*$/.test(String(code)))
        return '未知';
    return code ?? '暂无';
}
/**
 * 三端 UI 展示用：优先字典中文，绝不把英文枚举码当文案回退（避免 `|| status` 露出 OPEN/PAID）。
 */
const CONSISTENCY_MONEY_TYPES = new Set([
    'ORDER_AMOUNT',
    'PAYMENT_AMOUNT',
    'REFUND_AMOUNT',
    'ORDER_LINE_SUM',
    'COUPON_USED_LINK',
    'WALLET_BALANCE',
    'MERCHANT_WALLET',
    'LINE_WALLET',
    'REVENUE_SPLIT_SUM',
    'REVENUE_SPLIT_MISSING'
]);
/** 一致性巡检「基准/对照」展示：枚举码中文化；金额/数量保留可读数值 */
export function formatConsistencyValue(checkType, role, raw, checkKey) {
    if (raw == null || String(raw).trim() === '' || String(raw).trim() === 'null')
        return '暂无';
    const v = String(raw).trim();
    // 归属快照为空时后端可能拼出字面 null，勿外露（仅整值/斜杠分隔段，防误伤含 null 的编号）
    if (v.split('/').every((seg) => seg.trim() === 'null' || seg.trim() === ''))
        return '暂无';
    if (checkType === 'CROSS_LINK' && checkKey) {
        if (checkKey.startsWith('DSP|')) {
            if (role === 'expected')
                return displayLabel('consistency_diag_code', 'LINKED', '应有关联订单');
            const [ticket, order] = v.split('/', 2);
            const ticketLabel = displayLabel('dispute_status', ticket, ticket === 'null' ? '无' : ticket);
            const orderLabel = order === 'null' || order === '' ? '无订单' : displayLabel('order_status', order, order);
            return `争议 ${ticketLabel} / 订单 ${orderLabel}`;
        }
        if (checkKey.startsWith('ODV|')) {
            return role === 'expected' ? `柜机归属 ${v}` : `订单快照 ${v}`;
        }
    }
    if (checkType === 'INVENTORY_ORPHAN_LOT' && role === 'expected' && v === '0')
        return '无汇总行';
    if (checkType === 'REVENUE_SPLIT_MISSING' && role === 'actual' && v === '0')
        return '无分账记录';
    if (checkType === 'WAREHOUSE_NEGATIVE' && role === 'expected' && v === '0')
        return '应 ≥ 0';
    if (/^-?\d+$/.test(v)) {
        if (CONSISTENCY_MONEY_TYPES.has(checkType)) {
            const cents = Number(v);
            const yuan = (Math.abs(cents) / 100).toFixed(2);
            return (cents < 0 ? '-' : '') + `¥${yuan}`;
        }
        if (checkType === 'POINTS_BALANCE' || checkType === 'POINTS_IDENTITY')
            return `${v} 积分`;
        if (checkType === 'INVENTORY_MISMATCH' ||
            checkType === 'INVENTORY_ORPHAN_LOT' ||
            checkType === 'SLOT_CAPACITY' ||
            checkType === 'SLOT_PHYSICAL') {
            return `${v} 件`;
        }
        if (checkType === 'COUPON_ISSUED' || checkType === 'COUPON_OVER_QUOTA')
            return `${v} 张`;
        return v;
    }
    const diag = displayLabel('consistency_diag_code', v, '');
    if (diag)
        return diag;
    if (/^[A-Z][A-Z0-9_]*$/.test(v))
        return '未知';
    return v;
}
/** 一致性巡检「表」列中文名；未知表名不外露英文，统一「其他表」（原名走 title 悬浮）。 */
export function formatConsistencyTableName(tableName) {
    if (tableName == null || String(tableName).trim() === '')
        return '暂无';
    const name = String(tableName).trim();
    // displayLabel 对小写未知码会原样回退（dictLabel 只拦 SCREAMING_SNAKE），须先判存在性：
    // 未收录表名统一「其他表」不外露英文；runtime 覆盖新增的表名仍按覆盖 label 展示。
    const known = Object.prototype.hasOwnProperty.call(DICT.consistency_table_name, name) ||
        Object.prototype.hasOwnProperty.call(runtimeOverrides.consistency_table_name ?? {}, name);
    if (!known)
        return '其他表';
    return displayLabel('consistency_table_name', name, '其他表');
}
/**
 * 一致性巡检「说明」清洗：存量记录的说明里混有英文表名/字段名/渠道码与字面 null，
 * 展示与 CSV 导出统一中文化（新记录后端已写中文，此为存量兜底）。
 */
export function formatConsistencyMessage(message) {
    if (message == null || String(message).trim() === '')
        return '暂无';
    const text = String(message);
    // 长名优先 + 标识符边界单趟替换：cabinet_order 不能先吃掉 cabinet_order_line 的前缀，
    // member 也不能截断未收录的 member_level_rule（下划线是标识符字符）；中文/标点紧邻仍替换。
    const entries = Object.entries(DICT.consistency_table_name).sort((a, b) => b[0].length - a[0].length);
    const isIdentChar = (ch) => ch != null && /[A-Za-z0-9_]/.test(ch);
    let out = '';
    for (let i = 0; i < text.length;) {
        const hit = entries.find(([en]) => text.startsWith(en, i) && !isIdentChar(text[i - 1]) && !isIdentChar(text[i + en.length]));
        if (hit) {
            out += hit[1];
            i += hit[0].length;
        }
        else {
            out += text[i];
            i += 1;
        }
    }
    return (out
        .replace(/\border_id\b/g, '订单号')
        .replace(/\bBALANCE\b/g, '余额渠道')
        .replace(/\bbalance_after\b/g, '流水后余额')
        .replace(/\bnull\b/g, '暂无')
        // 英文 token 与中文之间的分隔空格在中文化后多余（BALANCE 流水 → 余额渠道流水），仅删中文-中文间空格
        .replace(/([\u4e00-\u9fff]) +(?=[\u4e00-\u9fff])/g, '$1'));
}
export function displayLabel(type, code, empty = '暂无') {
    if (code == null || String(code).trim() === '')
        return empty;
    const label = dictLabel(type, code);
    if (!label || label === '-' || label === '—')
        return empty;
    if (/^[A-Z][A-Z0-9_]*$/.test(label))
        return empty === '暂无' || empty === '-' ? '未知' : empty;
    return label;
}
/** 手机号脱敏：138****1234；非 11 位也只露头尾，绝不回吐全号。 */
export function maskActorPhone(phone) {
    const p = String(phone || '').trim();
    if (/^1\d{10}$/.test(p))
        return `${p.slice(0, 3)}****${p.slice(7)}`;
    if (p.length > 6)
        return `${p.slice(0, 2)}****${p.slice(-2)}`;
    return p ? '****' : '';
}
/**
 * 操作人展示：系统任务 / 无姓名时可读。
 * 中危（2026-12-30）：无姓名时原回退**全手机号**，审计/理货/盘点列表把
 * 操作人手机号整号暴露给所有可见角色；现一律脱敏，姓名本身是手机号时同理。
 */
export function actorDisplayName(input) {
    const name = input.name != null ? String(input.name).trim() : '';
    // 姓名里嵌手机号（「张三138…」/+86 前缀）同样脱敏，不只认整串是手机号
    if (name)
        return name.replace(/(?<!\d)1\d{10}(?!\d)/g, (m) => maskActorPhone(m));
    const phone = input.phone != null ? String(input.phone).trim() : '';
    if (phone)
        return maskActorPhone(phone);
    const id = input.operatorId ?? input.userId;
    if (id == null || id <= 0)
        return '系统';
    return `账号 ${id}`;
}
/**
 * 下拉选项要排除的**历史别名值**（MA-018，2026-10-31 用户拍板 B 案）。
 *
 * 背景：`SysDictBootstrap` 为历史数据保留了两套词表（如 `feedback_status` 的
 * HANDLED/REPLIED 都叫「已回复」），导致筛选下拉出现同名两项。
 * 处理：**只收敛选项列表**，不动字典数据 —— `displayLabel()` 仍能渲染历史值的标签。
 * 新增别名请连带迁移说明；`enable_status` 刻意不在此表（账号类/通用类两套词表都仍在使用）。
 */
const DICT_OPTION_EXCLUDED_VALUES = {
    feedback_status: ['REPLIED'],
    ops_alert_type: ['RECONCILIATION_MISMATCH'],
    restock_line_type: ['PULL', 'REMOVE'],
    session_kind: ['SHOPPING'],
    split_status: ['FAILED', 'SUBMITTED'],
    warehouse_movement_type: ['INBOUND_MANUAL'],
    // DISABLED 已拆到 bin_status；enable_status 下拉不再提供（baseline 仍保留标签用于历史渲染）
    enable_status: ['DISABLED']
};
export function dictOptions(type) {
    const baseline = DICT[type];
    // 渠道下拉同钉 baseline：覆盖不得增删/改名渠道选项
    if (isPinnedLabelDict(String(type))) {
        return withoutAliases(type, entriesToOptions(baseline));
    }
    const override = runtimeOverrides[type];
    // 运营可配：runtime 拉成功且**有 ACTIVE 项** ⇒ 以字典为准；否则回落内置 baseline
    // （V404：此前「拉成功即用（可为空列表）」——device_scene_type 需要空字典兜底，且
    // category_code 的 baseline 是空表，本变更对其行为无影响）
    if (isOpsManagedDict(type)) {
        if (runtimeLoaded && override && Object.keys(override).length > 0) {
            return withoutAliases(type, entriesToOptions(override));
        }
        return withoutAliases(type, entriesToOptions(baseline));
    }
    // 系统枚举：runtime 已成功且该类型有 ACTIVE 覆盖 → 只用覆盖（停用项立即从下拉消失）
    if (runtimeLoaded && override && Object.keys(override).length) {
        return withoutAliases(type, entriesToOptions(override));
    }
    if (override && Object.keys(override).length) {
        return withoutAliases(type, entriesToOptions(override));
    }
    return withoutAliases(type, entriesToOptions(baseline));
}
/** 剔除该 type 配置的历史别名值（只影响下拉选项，不影响 label 解析）。 */
function withoutAliases(type, options) {
    const excluded = DICT_OPTION_EXCLUDED_VALUES[String(type)];
    if (!excluded || excluded.length === 0)
        return options;
    return options.filter((o) => !excluded.includes(o.value));
}
export function dictTagType(code) {
    return STATUS_TAGS[String(code || '').toUpperCase()] || 'info';
}
/** 审计动作 → 中文（运营后台审计日志筛选项/表格共用） */
export const AUDIT_ACTION_LABELS = {
    BALANCE_ADJUST: '余额调整',
    SESSION_CANCEL: '取消会话',
    USER_VERIFY: '用户实名通过',
    USER_UNVERIFY: '撤销用户实名',
    RECHARGE_REFUND: '充值退款',
    BALANCE_REFUND_APPROVE: '余额退款通过',
    BALANCE_REFUND_REJECT: '余额退款驳回',
    SKU_CREATE: '新建商品',
    SKU_UPDATE: '更新商品',
    DEVICE_CREATE: '新建设备',
    DEVICE_UPDATE: '更新设备',
    DEVICE_LOCK: '设备锁机',
    DEVICE_UNLOCK: '设备解锁',
    DEVICE_REBOOT: '设备重启',
    DEVICE_SET_TEMP: '设置目标温度',
    DEVICE_REMOTE_OPEN: '运维远程开门',
    DEVICE_LIFECYCLE: '设备生命周期变更',
    DEVICE_POLICY: '设备策略变更',
    DEVICE_AUTO_LOCK_OFFLINE: '离线超时自动锁机',
    DICT_TYPE_CREATE: '新建字典类型',
    DICT_TYPE_UPDATE: '更新字典类型',
    DICT_DATA_CREATE: '新建字典项',
    DICT_DATA_UPDATE: '更新字典项',
    DICT_DATA_DELETE: '删除字典项',
    SKU_VISION_ENROLL_CREATE: '识别建档',
    SKU_VISION_ENROLL_UPDATE: '更新识别建档',
    SKU_VISION_STATUS: '识别状态变更',
    SKU_VISION_ADVANCE: '推进识别入驻',
    VISION_YOLO_UPSERT: '更新 YOLO 映射',
    VISION_YOLO_DELETE: '删除 YOLO 映射',
    VISION_ALIYUN_UPSERT: '更新阿里云映射',
    VISION_ALIYUN_DELETE: '删除阿里云映射',
    ORDER_REMIND: '催收待支付订单',
    ORDER_CANCEL_UNPAID: '关闭待支付订单',
    ORDER_COLLECT_UNPAID: '代收待支付订单',
    ORDER_AUTO_CANCEL_UNPAID: '超时自动关单',
    ORDER_REFUND_OPS: '运营退款',
    ORDER_REFUND_CONSUMER: '用户退款',
    DISPUTE_CLOSE: '关闭争议',
    DISPUTE_REOPEN: '重开争议',
    DISPUTE_WAIVE: '争议免单',
    DISPUTE_KEEP_BILL: '争议维持原单',
    DISPUTE_RESOLVE: '争议结案',
    DISPUTE_SYNC_FROM_OPS_EXCEPTION: '异常同步争议',
    MERCHANT_DISPUTE_REPLY: '商户回复争议',
    MERCHANT_CREATE: '新建商户',
    MERCHANT_UPDATE: '更新商户',
    MERCHANT_PROFILE_UPDATE: '商户资料更新',
    MERCHANT_DEVICE_SETTINGS: '商户设备设置',
    MERCHANT_SKU_PRICE: '商户改价',
    MERCHANT_USER_CREATE: '新建商户账号',
    MERCHANT_USER_UPDATE: '更新商户账号',
    MERCHANT_USER_DISABLE: '停用商户账号',
    MERCHANT_USER_ENABLE: '启用商户账号',
    MERCHANT_USER_RESET_PASSWORD: '重置商户密码',
    MERCHANT_REPLENISHMENT_CHECK_IN: '补货签到',
    MERCHANT_REPLENISHMENT_CONFIRM_LINES: '确认补货明细',
    MERCHANT_REPLENISHMENT_COMPLETE: '完成补货任务',
    MERCHANT_REPLENISHMENT_OPEN_DOOR: '补货开门',
    MERCHANT_REPLEN_REQUEST: '提交补货申请',
    MERCHANT_REPLEN_ACCEPT: '接单补货申请',
    MERCHANT_REPLEN_REJECT: '驳回补货申请',
    MERCHANT_REPAIR_TICKET_CREATE: '商户提交维修申请',
    MERCHANT_REPAIR_TICKET_CANCEL: '商户取消维修申请',
    REPAIR_TICKET_CREATE: '新建维修工单',
    REPAIR_TICKET_UPDATE: '更新维修工单',
    REPAIR_TICKET_BATCH_ASSIGN: '批量指派维修工单',
    REPAIR_TICKET_TRANSITION: '维修工单状态流转',
    REPAIR_TICKET_CANCEL: '取消维修工单',
    PROFIT_SHARING_SUBMIT: '提交分账',
    PROFIT_SHARING_REFRESH: '刷新分账',
    SPLIT_LEDGER_CONFIRM: '确认分账入账',
    OPS_USER_DEVICE_SCOPE: '用户设备范围',
    /** G2-11 ⑦：商户范围授权/召回（detail 为 merchants=旧->新） */
    OPS_USER_MERCHANT_ASSIGN: '商户范围授权',
    OPS_USER_MERCHANT_REVOKE: '回收商户授权',
    OPS_EXCEPTION_CLAIM: '领取异常',
    OPS_EXCEPTION_TRANSFER: '转派异常',
    OPS_EXCEPTION_NOTE: '异常备注',
    OPS_EXCEPTION_RETRY: '重试识别/结算',
    OPS_EXCEPTION_RETRY_SUCCESS: '重试成功',
    OPS_EXCEPTION_CANCEL_SESSION: '取消会话并释放设备',
    OPS_EXCEPTION_MANUAL_RESOLVE: '人工处置异常',
    OPS_EXCEPTION_RESOLVE: '标记异常已解决',
    OPS_EXCEPTION_RESOLVE_WITH_REPAIR: '异常结案并建维修单',
    OPS_EXCEPTION_AUTO_RESOLVE: '系统自动解决异常',
    OPS_EXCEPTION_SYNC_FROM_DISPUTE: '争议同步异常',
    MERCHANT_OPS_EXCEPTION_RESOLVE: '商家处理异常',
    WAREHOUSE_MANAGER: '分仓负责人变更',
    JIANGYI_MULTI_SHELF_SUBMIT: '多柜同步上架提交',
    /** G2-11 ⑤：授权配置类越权拒绝（白名单两原因）落 admin_audit_log 的动作 */
    ACCESS_DENIED: '越权访问（配置类拒绝）',
    SCHEDULED_TASK_CREATE: '新建定时任务',
    SCHEDULED_TASK_UPDATE: '更新定时任务',
    SCHEDULED_TASK_DELETE: '删除定时任务',
    SCHEDULED_TASK_ENABLE: '启用定时任务',
    SCHEDULED_TASK_DISABLE: '停用定时任务',
    SCHEDULED_TASK_REMARK: '定时任务备注',
    SCHEDULED_TASK_RUN: '手动执行定时任务',
    ANNOUNCEMENT_CREATE: '新建公告',
    ANNOUNCEMENT_UPDATE: '更新公告',
    ANNOUNCEMENT_PUBLISH: '发布公告',
    ANNOUNCEMENT_ARCHIVE: '归档公告',
    ANNOUNCEMENT_DELETE: '删除公告',
    ANNOUNCEMENT_RESTORE: '恢复公告',
    ANNOUNCEMENT_IMPORT: '导入公告',
    DEVOPS_SONAR_SCAN_TRIGGER: '触发代码质量扫描',
    EXPORT: '导出数据',
    DATA_UPDATE: '数据直改（更新）',
    DATA_DELETE: '数据直改（删除）',
    DATA_INSERT: '数据直改（新增）'
};
/** 审计对象类型 → 中文 */
export const AUDIT_TARGET_LABELS = {
    USER: '用户',
    SESSION: '会话',
    ORDER: '订单',
    SKU: '商品',
    DEVICE: '设备',
    DICT_TYPE: '字典类型',
    DICT_DATA: '字典项',
    OPS_EXCEPTION: '运营异常',
    DISPUTE: '争议单',
    MERCHANT: '商户',
    SPLIT: '分账',
    RECHARGE: '充值单',
    VISION: '识别映射',
    SKU_PRICE: '商品定价',
    REPLENISHMENT_TASK: '补货任务',
    REPAIR_TICKET: '维修工单',
    REPLEN_REQUEST: '补货申请',
    WAREHOUSE: '分仓',
    JIANGYI_SKU: '将邑商品',
    SCHEDULED_TASK: '定时任务',
    ANNOUNCEMENT: '公告',
    DEVOPS: '运维中心'
};
const AUDIT_DETAIL_KEY_LABELS = {
    minutes: '分钟',
    hours: '小时',
    deviceid: '设备',
    device: '设备',
    sessionid: '会话',
    orderid: '订单',
    commandid: '指令编号',
    targettempc: '目标温度',
    notifyedge: '是否下发柜机',
    blacklist: '是否拉黑',
    assignee: '接收人',
    reason: '原因',
    result: '结果',
    name: '名称',
    idempotencykey: '幂等键',
    from: '原状态',
    to: '新状态',
    provider: '识别来源',
    confidence: '置信度',
    taskid: '任务编号',
    splitid: '分账单号',
    merchantid: '商户',
    outreturnno: '回退单号',
    repairticketid: '维修工单',
    pendingreturncents: '待回退金额',
    retrycount: '重试次数',
    onlinestatus: '在线状态',
    lifecycle: '生命周期',
    lifecyclestatus: '生命周期',
    issuetype: '问题类型',
    // 分仓负责人：两条写通道（分仓管理弹窗 / 通用数据管理）的 detail 都用这个列名，同一标签同时生效
    manager_user_id: '分仓负责人'
};
const DEVICE_FAULT_ISSUE_ALIASES = {
    DOOR_WONT_OPEN: 'DOOR_OPEN',
    DOOR_WONT_CLOSE: 'DOOR_CLOSE',
    DOOR: 'DOOR_OPEN'
};
function faultIssueLabel(code) {
    const upper = code.trim().toUpperCase();
    const key = DEVICE_FAULT_ISSUE_ALIASES[upper] ?? upper;
    return displayLabel('device_fault_issue', key, '其他');
}
export function auditActionLabel(action) {
    if (!action)
        return '暂无';
    const hit = AUDIT_ACTION_LABELS[action];
    if (hit)
        return hit;
    const ops = DICT.ops_exception_action[action];
    if (ops)
        return ops;
    if (/^[A-Z][A-Z0-9_]*$/.test(action))
        return '其他操作';
    return action;
}
export function auditTargetLabel(type) {
    if (!type)
        return '暂无';
    const hit = AUDIT_TARGET_LABELS[type];
    if (hit)
        return hit;
    if (/^[A-Z][A-Z0-9_]*$/.test(type))
        return '其他对象';
    return type;
}
/** 运营异常 detail：兼容历史枚举码与英文键值，转为中文说明 */
export function formatExceptionDetail(detail) {
    if (!detail)
        return '暂无';
    let text = detail.trim();
    if (!text)
        return '暂无';
    const faultLegacy = text.match(/^问题类型\s*=\s*([A-Za-z_]+)\s*[,;]\s*(.*)$/s);
    if (faultLegacy) {
        const label = faultIssueLabel(faultLegacy[1]);
        const rest = faultLegacy[2]?.trim();
        text = rest ? `问题类型：${label}；补充说明：${rest}` : `问题类型：${label}`;
    }
    else {
        text = text.replace(/问题类型\s*=\s*([A-Za-z_]+)/g, (_, code) => {
            return `问题类型：${faultIssueLabel(code)}`;
        });
    }
    text = text.replace(/补充说明\s*=/g, '补充说明：');
    text = text.replace(/^provider\s*=\s*(\S+)\s+confidence\s*=\s*([\d.]+)(?:\s*\|\s*(.*))?$/i, (_full, provider, conf, extra) => {
        const prov = provider.toLowerCase() === 'unknown' ? '未知' : provider;
        let s = `识别来源：${prov}；置信度：${conf}`;
        if (extra?.trim())
            s += `；补充说明：${extra.trim()}`;
        return s;
    });
    text = text.replace(/故障码\s+OFFLINE_TIMEOUT/g, '故障码：离线超时');
    if (/^[a-zA-Z]+\s*=\s*[A-Z0-9_]+$/.test(text)) {
        const eq = text.indexOf('=');
        const key = text.slice(0, eq).trim();
        const val = text.slice(eq + 1).trim();
        const keyLabels = {
            onlineStatus: '在线状态',
            lifecycle: '生命周期',
            lifecycleStatus: '生命周期'
        };
        const keyLabel = keyLabels[key] || key;
        let valLabel = val;
        if (key === 'onlineStatus')
            valLabel = dictLabel('online_status', val) || val;
        else if (key === 'lifecycle' || key === 'lifecycleStatus')
            valLabel = dictLabel('device_lifecycle', val) || val;
        text = `${keyLabel}：${valLabel}`;
    }
    return formatOpsActionDetail(text);
}
/** 风控事件 detail：JSON 或键值对 → 中文说明 */
export function formatRiskEventDetail(detail) {
    if (!detail)
        return '暂无';
    const text = detail.trim();
    if (!text)
        return '暂无';
    if (text.startsWith('{')) {
        try {
            const obj = JSON.parse(text);
            const parts = [];
            if (obj.reason != null && String(obj.reason).trim()) {
                parts.push(`原因：${String(obj.reason).trim()}`);
            }
            if (obj.count != null)
                parts.push(`次数：${obj.count}`);
            if (obj.sessionId != null && String(obj.sessionId).trim()) {
                parts.push(`会话：${String(obj.sessionId).trim()}`);
            }
            if (obj.by != null)
                parts.push(`操作人：${obj.by}`);
            if (parts.length)
                return parts.join('；');
        }
        catch {
            /* fall through */
        }
    }
    return formatExceptionDetail(text);
}
/** 审计/异常操作 detail：英文键值对 → 中文说明 */
export function formatOpsActionDetail(detail) {
    if (!detail)
        return '暂无';
    let text = detail.trim();
    if (!text)
        return '暂无';
    text = text.replace(/\bsales-lock\b/gi, '营业锁');
    text = text.replace(/\bops collect\b/gi, '运营代收');
    text = text.replace(/^idempotencyKey=([^;]+);\s*/i, '幂等键：$1；');
    text = text.replace(/\bassignee=(\d+)/gi, '接收人：用户 $1');
    text = text.replace(/\breason=/gi, '原因：');
    text = text.replace(/\bresult=/gi, '结果：');
    text = text.replace(/人工免单，退回余额 (\d+) 分/g, (_, cents) => `人工免单，退回余额 ¥${(+cents / 100).toFixed(2)}`);
    text = text.replace(/原金额=(\d+) 分，最终金额=(\d+) 分，差额=(-?\d+) 分/g, (_, orig, final, adj) => `原金额 ¥${(+orig / 100).toFixed(2)}，最终金额 ¥${(+final / 100).toFixed(2)}，差额 ¥${(+adj / 100).toFixed(2)}`);
    // minutes=10 / deviceId=CAB-001,sessionId=... / key=value;key=value
    text = text.replace(/([A-Za-z][A-Za-z0-9_]*)\s*=\s*([^,;]+)/g, (full, key, raw) => {
        const k = String(key).toLowerCase();
        const value = String(raw).trim();
        const label = AUDIT_DETAIL_KEY_LABELS[k];
        if (!label)
            return full;
        if (k === 'minutes')
            return `离线超过 ${value} 分钟自动锁机`;
        if (k === 'hours')
            return `超时 ${value} 小时`;
        if (k === 'blacklist' || k === 'notifyedge') {
            const on = /^(true|1|yes)$/i.test(value);
            return `${label}：${on ? '是' : '否'}`;
        }
        if (k === 'targettempc')
            return `${label}：${value}℃`;
        if (k === 'onlinestatus')
            return `${label}：${dictLabel('online_status', value) || value}`;
        if (k === 'lifecycle' || k === 'lifecyclestatus') {
            return `${label}：${dictLabel('device_lifecycle', value) || value}`;
        }
        if (k === 'issuetype')
            return `${label}：${faultIssueLabel(value)}`;
        if (k === 'provider' && value.toLowerCase() === 'unknown')
            return `${label}：未知`;
        return `${label}：${value}`;
    });
    text = text.replace(/;\s*/g, '；').replace(/,\s*/g, '，');
    if (/^[A-Z_]+$/.test(text)) {
        return dictLabel('exception_type', text);
    }
    return text;
}
/** @deprecated 使用 formatOpsActionDetail；保留别名便于审计页语义 */
export const formatAuditDetail = formatOpsActionDetail;
