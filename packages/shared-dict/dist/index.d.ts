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
/**
 * 运营可配字典：下拉以运行时 ACTIVE 为准；拉成功但**无 ACTIVE 项**时回落内置 baseline
 * （V404 起——此前是空列表；category_code 的 baseline 本就是空表 ⇒ 行为不变，而
 * device_scene_type 借此获得「字典被清空/未种时不瘫下拉」的兜底）。
 * 系统状态枚举不要加入此集合。
 */
export declare const OPS_MANAGED_DICT_TYPES: ReadonlySet<string>;
export declare function isOpsManagedDict(type: string): boolean;
/**
 * 标签钉死 baseline、运行时覆盖不生效的字典类型（2026-12-30 中危）。
 * pay_channel / verify_channel 是资金/验证渠道事实标签：运营在字典管理把
 * WECHAT 改成「支付宝」之类覆盖会让账单/退款/验证流水的渠道被误读，
 * 且支付宝端中性化收口（pay-channel-label）也建立在 baseline 语义上。
 * 渠道增删走代码 + 后端 PayChannels 同步，不走字典覆盖。
 */
export declare const PINNED_LABEL_DICT_TYPES: ReadonlySet<string>;
export declare function isPinnedLabelDict(type: string): boolean;
export declare function isRuntimeDictLoaded(): boolean;
export type SetDictOverridesOptions = {
    /** 是否标记本次为成功拉取的 runtime；默认 true（传入 map 时）。clear 请用 clearDictOverrides。 */
    loaded?: boolean;
};
export declare function setDictOverrides(map: Record<string, Record<string, string>> | null | undefined, options?: SetDictOverridesOptions): void;
export declare function clearDictOverrides(): void;
/** /api/v2/dicts/runtime 响应体（仅取 ACTIVE 项）。 */
export type RuntimeDictPayload = {
    itemsByType?: Record<string, {
        dictValue?: string;
        dictLabel?: string;
        status?: string;
    }[]>;
};
/** 将 runtime 字典转为 setDictOverrides 可用的 value→label 映射。 */
export declare function buildOverridesFromRuntime(payload: RuntimeDictPayload | null | undefined): Record<string, Record<string, string>>;
export declare const DICT: {
    readonly device_type: {
        readonly AI_CABINET_V1: "AI智能柜 V1";
    };
    readonly session_state: {
        readonly CREATED: "已创建";
        readonly OPENING: "开门中";
        readonly SHOPPING: "购物中";
        readonly RECOGNIZING: "识别商品中";
        readonly WAITING_UPLOAD: "录像上传中";
        readonly SETTLING: "结算中";
        readonly COMPLETED: "已完成";
        readonly DISPUTED: "待审核";
        readonly FAILED: "失败";
        readonly CANCELLED: "已取消";
    };
    readonly upload_status: {
        readonly NONE: "无需上传";
        readonly LOCAL_QUEUED: "待上传";
        readonly UPLOADING: "上传中";
        readonly UPLOADED: "已上传";
        readonly FAILED: "上传失败";
    };
    readonly dispute_status: {
        readonly OPEN: "待审核";
        readonly RESOLVED: "已结案";
        readonly CLOSED: "已关闭";
    };
    readonly dispute_resolution: {
        readonly KEEP: "维持原账单";
        readonly WAIVE: "免单并退款";
        readonly CONFIRM: "按识别清单结案";
        readonly ADJUST: "按调整明细落账";
    };
    readonly dispute_category: {
        readonly USER_APPEAL: "用户申诉";
        readonly RECOGNITION: "识别争议";
        readonly VIDEO_MISSING: "录像缺失";
        readonly PAYMENT: "支付相关";
        readonly INVENTORY: "库存相关";
        readonly BILL: "账单争议";
        readonly OTHER: "其他";
    };
    readonly dispute_priority: {
        readonly LOW: "低";
        readonly NORMAL: "普通";
        readonly HIGH: "高";
        readonly URGENT: "紧急";
    };
    readonly pay_channel: {
        readonly WECHAT: "微信";
        readonly ALIPAY: "支付宝";
        readonly PAYSCORE: "微信支付分";
        readonly MOCK: "其他";
        readonly BALANCE: "余额";
        readonly UNKNOWN: "未知";
    };
    /** 手机验证流水 · 验证渠道（与 pay_channel 不同，含 SMS 等） */
    readonly verify_channel: {
        readonly SMS: "短信验证码";
        readonly SMS_RESET: "短信重置密码";
        readonly WECHAT: "微信";
        readonly ALIPAY: "支付宝";
    };
    /** 站内信 / notification_log.biz_type */
    readonly notification_biz_type: {
        readonly ORDER: "订单";
        readonly RECHARGE: "充值";
        readonly REPLENISHMENT: "补货";
        readonly DISPUTE: "争议/售后";
        readonly COUPON: "优惠券";
        readonly POINTS: "积分";
        readonly RECALL: "用户召回";
        readonly MERCHANT: "商户通知";
        readonly SETTLEMENT: "结算";
        readonly SESSION: "购物会话";
        readonly OPS_MANUAL: "运营手工";
        readonly DAILY_INCOME: "日结收入";
        readonly FEE_REMINDER: "欠费提醒";
        readonly REFUND: "退款";
        readonly BALANCE_REFUND: "余额退款";
        readonly WITHDRAW_SUCCESS: "提现成功";
        readonly WITHDRAW_FAILED: "提现失败";
        readonly MERCHANT_QUALIFICATION: "商户资质审核";
    };
    /** 设备租赁账单状态（V436，MA-131）：词表与 site_rent_bill_status 同族对齐 */
    readonly device_rental_bill_status: {
        readonly UNPAID: "待付";
        readonly PAID: "已付";
        readonly VOID: "已作废";
    };
    readonly recharge_status: {
        readonly CREATED: "已创建";
        readonly PENDING: "待支付";
        readonly PAID: "已支付";
        readonly SUCCESS: "成功";
        readonly FAILED: "失败";
        readonly REFUNDED: "已退款";
        readonly CANCELLED: "已取消";
        readonly CLOSED: "已关闭";
    };
    readonly risk_event_type: {
        readonly MULTI_DEVICE: "多设备异常";
        readonly HIGH_FREQUENCY: "高频开门";
        readonly DISPUTE_SPIKE: "争议激增";
        readonly PAYMENT_FAIL: "支付失败聚集";
        readonly BLACKLIST_HIT: "黑名单命中";
        readonly MALICIOUS_OPEN: "高频恶意开门";
        readonly DISPUTE_CREATED: "用户发起争议";
        readonly FREQUENT_DISPUTE: "频繁发起争议";
        readonly BLACKLIST_ADD: "人工加入黑名单";
        readonly BLACKLIST_AUTO: "自动加入黑名单";
        readonly FRAUD: "欺诈嫌疑";
        readonly ABNORMAL: "异常行为";
    };
    readonly risk_severity: {
        readonly INFO: "提示";
        readonly WARN: "警告";
        readonly BLOCK: "已拦截";
        readonly HIGH: "高风险";
        readonly CRITICAL: "严重";
    };
    readonly feedback_type: {
        readonly COMPLAINT: "投诉";
        readonly SUGGESTION: "建议";
        readonly BUG: "缺陷";
        readonly PRAISE: "表扬";
    };
    /** 消费者故障报修 · 问题类型（运营可在字典管理调整文案/增删选项） */
    readonly device_fault_issue: {
        readonly DOOR_OPEN: "打不开门";
        readonly DOOR_WONT_OPEN: "打不开门";
        readonly DOOR_CLOSE: "门关不上";
        readonly DOOR_WONT_CLOSE: "门关不上";
        readonly PRODUCT: "商品异常";
        readonly PAYMENT: "扣款问题";
        readonly OTHER: "其他";
    };
    readonly feedback_status: {
        readonly PENDING: "待处理";
        readonly HANDLED: "已回复";
        readonly CLOSED: "已关闭";
        readonly WITHDRAWN: "已撤回";
    };
    /** V666 消费者故障报修状态（运营异常卡领取/结案回流） */
    readonly device_fault_report_status: {
        readonly PENDING: "待处理";
        readonly PROCESSING: "处理中";
        readonly HANDLED: "已处理";
        readonly WITHDRAWN: "已撤回";
    };
    readonly split_status: {
        readonly PENDING: "待处理";
        readonly LEDGER_ONLY: "仅记账";
        readonly ACCRUED: "待分账";
        readonly WECHAT_SUBMITTED: "已提交";
        readonly WECHAT_FAILED: "失败";
        readonly SUCCESS: "成功";
        readonly SETTLED: "已完结";
        readonly VOIDED: "已冲正";
    };
    readonly merchant_status: {
        readonly ACTIVE: "正常";
        readonly INACTIVE: "停用";
        readonly PENDING: "待审核";
    };
    readonly online_status: {
        readonly ONLINE: "在线";
        readonly OFFLINE: "离线";
        readonly UNKNOWN: "未知";
    };
    /** V675：device_info.power_supply_status 三方对齐，与 SysDictBootstrap 同步（NULL=无电源信号不入族）。 */
    readonly device_power_supply_status: {
        readonly MAINS: "市电供电";
        readonly BATTERY: "备用电池";
    };
    readonly device_lifecycle: {
        readonly IDLE: "未投放";
        readonly INBOUND: "入库";
        readonly DEPLOYED: "投放";
        readonly RETURNING: "返厂中";
        readonly RETIRED: "退役";
    };
    readonly device_coop_mode: {
        readonly SELF: "自营";
        readonly FRANCHISE: "加盟";
        readonly CONSIGN: "联营";
    };
    readonly device_scene_type: {
        readonly OFFICE: "写字楼/办公室";
        readonly CAMPUS: "校园";
        readonly FACTORY: "工厂";
        readonly HOSPITAL: "医院";
        readonly TRANSIT: "交通枢纽";
        readonly MALL: "商场";
        readonly RESIDENCE: "社区/公寓";
        readonly HOTEL: "酒店";
        readonly GYM: "健身房";
    };
    readonly repair_ticket_status: {
        readonly OPEN: "待处理";
        readonly IN_PROGRESS: "处理中";
        readonly DONE: "已完成";
        readonly CANCELLED: "已取消";
    };
    readonly repair_ticket_source: {
        readonly OPS: "平台创建";
        readonly MERCHANT: "商户申请";
    };
    readonly line_manager_status: {
        readonly ACTIVE: "启用";
        readonly DISABLED: "停用";
    };
    readonly announcement_status: {
        readonly DRAFT: "草稿";
        readonly PUBLISHED: "已发布";
        readonly ARCHIVED: "已归档";
        readonly DELETED: "已删除";
    };
    readonly balance_refund_status: {
        readonly PENDING_REVIEW: "待审核";
        readonly REFUNDED: "已退款";
        readonly REJECTED: "已驳回";
        readonly FAILED: "失败";
        readonly PROCESSING: "处理中";
        readonly PARTIAL: "部分退款";
        readonly WITHDRAWN: "已撤回";
    };
    readonly announcement_audience: {
        readonly ALL: "全部用户";
        readonly MERCHANT: "商户";
        readonly CONSUMER: "消费者";
    };
    readonly user_role: {
        readonly CONSUMER: "消费者";
        readonly OPERATOR: "运营账号";
        readonly MERCHANT: "商户";
        readonly OPS: "运营";
    };
    readonly promotion_type: {
        readonly FULL_REDUCE: "满减";
        readonly DISCOUNT: "折扣";
        readonly BUY_GIFT: "买赠";
        readonly SECOND_HALF: "第二件半价";
        readonly NEW_USER: "新客";
        readonly POINTS: "积分";
        readonly SKU_REDUCE: "商品立减";
        readonly SKU_DISCOUNT: "商品折扣";
        readonly SKU_FIXED_PRICE: "一口价";
    };
    /** 活动展示位（CB-082）：banner 必选，两个弹窗位互斥 */
    readonly promotion_placement_position: {
        readonly BANNER: "轮播横幅";
        readonly POPUP_BEFORE_OPEN: "开门前弹窗";
        readonly POPUP_AFTER_CLOSE: "关门后弹窗";
    };
    readonly coupon_type: {
        readonly AMOUNT_OFF: "满减券";
        readonly PERCENT_OFF: "折扣券";
        readonly FREE_SHIPPING: "免运费";
        readonly EXCHANGE: "兑换券";
    };
    /**
     * 通用启用态（优惠券/活动等）+ **一型两义**：PromotionsView 用同一型渲染营销活动状态，
     * DRAFT/STOPPED 只服务于后者（`PromotionService` 建单即写 DRAFT、`stop()` 写 STOPPED）。
     * 库/种子只有 ACTIVE/INACTIVE/ENDED ⇒ 运行时下拉不出这两项，但 `displayLabel` 靠基线兜底译名；
     * **删这两键会把「草稿/已停止」洗成「未知」**（MA-146 复核订正，勿顺手对齐）。
     */
    readonly enable_status: {
        readonly ACTIVE: "启用";
        readonly INACTIVE: "停用";
        readonly ENDED: "已结束";
        readonly DRAFT: "草稿";
        readonly STOPPED: "已停止";
    };
    /** R20 P3-1：纯启用/停用通用族（仅 ACTIVE/INACTIVE）。与 enable_status 分离：enable_status 因 MA-146
     *  一型两义 DRAFT/STOPPED 别名导致两端口键集不相等，门禁跨端对齐会红，故启用停用列另起此族。 */
    readonly active_inactive_status: {
        readonly ACTIVE: "启用";
        readonly INACTIVE: "停用";
    };
    /** R20 P3-1 第 11 批：user_info 账号状态专用三值族。DELETED=AU-149 账号注销匿名化
     *  （AccountService 写入，AuthService 登录闸门拒绝）；不入 active_inactive_status 通用族——
     *  通用族仅两值，硬塞会把「注销」与「停用」混进同一语义池。 */
    readonly user_account_status: {
        readonly ACTIVE: "正常";
        readonly INACTIVE: "停用";
        readonly DELETED: "已注销";
    };
    /** R20 P3-1 第 13 批：审批链两列域不同（instance 无 SKIPPED）必须分族；V663 cancelPending 写 CANCELLED，族与 CHECK 同步扩域。 */
    readonly approval_instance_status: {
        readonly PENDING: "待审批";
        readonly APPROVED: "已通过";
        readonly REJECTED: "已驳回";
        readonly CANCELLED: "已取消";
    };
    readonly approval_task_status: {
        readonly PENDING: "待审批";
        readonly APPROVED: "已通过";
        readonly SKIPPED: "已跳过";
        readonly REJECTED: "已驳回";
    };
    /** R20 P3-1 第 13 批：用户券状态（发放/核销/过期；V621 退款冻结未用券 FROZEN）。 */
    readonly coupon_status: {
        readonly UNUSED: "待使用";
        readonly USED: "已使用";
        readonly EXPIRED: "已过期";
        readonly FROZEN: "已冻结";
        readonly REVOKED: "已撤销";
    };
    /** R20 P3-1 第 14 批：OTA 发布/设备升级进度（升级域=OtaService ALLOWED_PROGRESS_STATUS 白名单，
     *  normalizeProgressStatus 对白名单外 fail-closed）；通知发送域单值 SENT（全仓写点恒 SENT，零 FAILED）。 */
    readonly ota_release_status: {
        readonly DRAFT: "草稿";
        readonly PUBLISHED: "已发布";
        readonly UNPUBLISHED: "已下架";
    };
    readonly ota_upgrade_status: {
        readonly IDLE: "未开始";
        readonly DOWNLOADING: "下载中";
        readonly INSTALLING: "安装中";
        readonly SUCCESS: "成功";
        readonly FAILED: "失败";
    };
    readonly notification_log_status: {
        readonly SENT: "已发送";
        readonly FAILED: "投递失败";
        readonly CLOSED: "已关闭";
    };
    /** R20 P3-1 第 15 批：线路链（V133/V358 重建后模型）。line_device {ACTIVE,INACTIVE} 复用
     *  active_inactive_status 通用族；读侧遗留 BOUND 为旧表死值容忍（无写点）。 */
    readonly line_route_status: {
        readonly ACTIVE: "启用中";
        readonly ARCHIVED: "已归档";
    };
    readonly line_route_member_status: {
        readonly ACTIVE: "在册";
    };
    readonly warehouse_inbound_status: {
        readonly COMPLETED: "已完成";
    };
    /** H-03/H-04（V647）：调拨单 / 危险配置复核单状态族，与 SysDictBootstrap 同步新增；
     *  PARTIALLY_RECEIVED / BREAK_GLASS_PENDING 此前无标签且超 VARCHAR(16) 写不进库。 */
    readonly warehouse_transfer_status: {
        readonly DRAFT: "草稿";
        readonly SHIPPED: "已发运";
        readonly PARTIALLY_RECEIVED: "部分收货";
        readonly RECEIVED: "已收货";
        readonly CANCELLED: "已取消";
    };
    readonly system_config_change_status: {
        readonly PENDING: "待复核";
        readonly APPROVED: "已批准";
        readonly REJECTED: "已驳回";
        readonly EXPIRED: "已过期";
        readonly WITHDRAWN: "已撤回";
        readonly BREAK_GLASS_PENDING: "破窗待生效";
    };
    /** L-15（V649）：月结调整单 / 调拨在途账状态族，与 SysDictBootstrap 同步新增。 */
    readonly settlement_bill_adjustment_status: {
        readonly PENDING: "待审批";
        readonly APPROVED: "已通过";
        readonly REJECTED: "已驳回";
        readonly CANCELLED: "已取消";
    };
    readonly warehouse_transfer_in_transit_status: {
        readonly IN_TRANSIT: "在途";
        readonly PARTIALLY_RECEIVED: "部分收货";
        readonly RECEIVED: "已收货";
        readonly CLOSED: "已结清";
    };
    /** R20 P3-1 第 19 批（CI 红灯 V651）：10 份存量迁移 13 个状态列纳入三方对齐，与 SysDictBootstrap 同步。 */
    readonly notification_dispatch_outbox_status: {
        readonly PENDING: "待投递";
        readonly FAILED: "失败退避";
        readonly SENT: "已投递";
        readonly DEAD: "重试超限";
        readonly CLOSED: "已关闭停投";
    };
    readonly settlement_payee_status: {
        readonly ACTIVE: "启用";
        readonly DISABLED: "停用";
    };
    readonly settlement_payee_account_status: {
        readonly ACTIVE: "启用";
        readonly DISABLED: "停用";
    };
    readonly device_settlement_credential_status: {
        readonly ACTIVE: "生效";
        readonly REVOKED: "已吊销";
    };
    readonly device_event_outbox_status: {
        readonly PENDING: "待投递";
        readonly FAILED: "失败退避";
        readonly SENT: "已投递";
        readonly DEAD: "重试超限";
    };
    readonly merchant_wallet_adjust_hold_status: {
        readonly HELD: "冻结待审";
        readonly RELEASED: "已解冻";
        readonly REVERSED: "已冲正";
    };
    readonly merchant_qualification_status: {
        readonly PENDING: "待审核";
        readonly APPROVED: "已通过";
        readonly REJECTED: "已驳回";
    };
    readonly merchant_exit_status: {
        readonly NONE: "未退出";
        readonly EXIT_FROZEN: "退出冻结";
        readonly EXIT_OBSERVING: "退出观察期";
        readonly EXIT_SETTLED: "已清算";
        readonly EXIT_COMPLETED: "已退出";
    };
    readonly merchant_debt_recovery_status: {
        readonly OPEN: "待追偿";
        readonly RECOVERED: "已追回";
        readonly WRITTEN_OFF: "已核销";
    };
    readonly provider_profit_sharing_instruction_status: {
        readonly PENDING: "待提交";
        readonly SUBMITTED: "已提交";
        readonly RETURN_PENDING: "回退待处理";
        readonly RETURNED: "已回退";
        readonly FAILED: "失败";
    };
    readonly recall_target_status: {
        readonly ISSUED: "已发券";
        readonly CONTROL_HELD: "对照组";
        readonly SKIPPED_COOLDOWN: "冷却跳过";
    };
    readonly cs_money_action_status: {
        readonly RESERVED: "已预留";
        readonly PENDING_APPROVAL: "待审批";
        readonly APPROVED: "已批准";
        readonly REJECTED: "已驳回";
        readonly EXECUTED: "已执行";
        readonly RELEASED: "已释放";
    };
    readonly merchant_incident_alert_status: {
        readonly PENDING: "待通知";
        readonly SENT: "已通知";
        readonly ACKED: "已确认";
        readonly RESOLVED: "已解决";
    };
    /** R20 P3-1 第 16 批：杂项尾批 7 族。pull_off_task 零运行时写点（恒 DDL 默认 OPEN）单值族；
     *  preauth 域与 V141:13 DDL COMMENT 同口径；user_realname_auth.auth_status 设计性恒 0 行排除不入族。 */
    readonly invoice_request_status: {
        readonly PENDING: "待开票";
        readonly ISSUED: "已开票";
        readonly REJECTED: "已驳回";
        readonly DELIVERED: "已交付";
        readonly RED_FLUSH_PENDING: "待红冲";
        readonly RED_FLUSHED: "已红冲";
        readonly WITHDRAWN: "已撤回";
    };
    readonly external_import_status: {
        readonly PARSED: "已解析";
        readonly COMMITTED: "已入库";
    };
    readonly device_rental_deposit_status: {
        readonly HELD: "已收取";
        readonly SETTLED: "已结算";
        readonly VOIDED: "已作废";
    };
    readonly device_mqtt_credential_status: {
        readonly ACTIVE: "生效中";
        readonly REVOKED: "已吊销";
    };
    readonly pull_off_task_status: {
        readonly OPEN: "待下柜";
        readonly RESOLVED: "已处理";
    };
    readonly preauth_status: {
        readonly NONE: "无预授权";
        readonly FROZEN: "已冻结";
        readonly CAPTURED: "已扣款";
        readonly RELEASED: "已释放";
    };
    readonly quality_status: {
        readonly PENDING: "待验收";
        readonly PASSED: "验收通过";
    };
    /** MA-018：货位状态（原 enable_status.DISABLED 的归属，避免同名「停用」出现在同一字典里） */
    readonly bin_status: {
        readonly ACTIVE: "启用";
        readonly DISABLED: "停用";
    };
    /** 商户/线长钱包流水 · 关联业务类型 */
    readonly sku_operation_scope: {
        readonly DIRECT: "直营";
        readonly NON_DIRECT: "非直营";
    };
    readonly ops_fee_type: {
        readonly SITE_RENT: "场地租金";
        readonly DATA_FEE: "流量费";
    };
    readonly device_fault_code: {
        readonly OFFLINE_TIMEOUT: "离线超时";
        readonly TEMP_ABNORMAL: "温度异常";
        readonly DOOR_STUCK: "门锁异常";
        readonly CAMERA_FAULT: "摄像头故障";
        readonly NETWORK_UNSTABLE: "网络不稳";
        readonly POWER_FAULT: "供电异常";
    };
    readonly risk_disposition_status: {
        readonly OPEN: "待处置";
        readonly AUTO_CLEARED: "自动结清";
        readonly ACKED: "已确认";
    };
    readonly wallet_ref_type: {
        readonly ORDER: "订单";
        readonly WITHDRAW: "提现";
        readonly OPS_ADJUST: "运营调账";
        readonly COMMISSION_DAILY: "日结佣金";
        readonly SPLIT: "分账";
        readonly SPLIT_PARTIAL: "分账增额";
        readonly SPLIT_PARTIAL_REV: "分账增额冲正";
        readonly SPLIT_REV: "分账冲正";
        readonly RECHARGE: "充值";
        readonly REFUND: "退款";
        readonly SEED: "演示初始";
    };
    readonly sku_enrollment_status: {
        readonly DRAFT: "草稿";
        readonly MAPPING: "映射中";
        readonly TESTED: "已测试";
        readonly PRODUCTION: "生产";
    };
    readonly fund_ledger_type: {
        readonly ORDER_PAYMENT: "订单支付";
        readonly PLATFORM_FEE: "平台抽成";
        readonly CHANNEL_FEE: "通道费";
        readonly MERCHANT_CREDIT: "商户入账";
    };
    /** 商户/线长钱包流水类型 */
    readonly wallet_ledger_type: {
        readonly MERCHANT_CREDIT: "商户入账";
        readonly LINE_COMMISSION: "线长佣金";
        readonly WITHDRAW_FREEZE: "提现冻结";
        readonly WITHDRAW_RELEASE: "提现解冻";
        readonly WITHDRAW_PAID: "提现打款";
        readonly ADJUST: "调账";
        readonly REVERSE: "冲正";
        readonly SPLIT_CREDIT: "分账入账";
        readonly SPLIT_PARTIAL_CREDIT: "分账增额入账";
        readonly SPLIT_REVERSE: "分账冲正";
        readonly SPLIT_PARTIAL_REVERSE: "分账增额冲正";
    };
    readonly fund_direction: {
        readonly IN: "收入";
        readonly OUT: "支出";
    };
    readonly device_ops_event: {
        readonly OFFLINE: "离线";
        readonly NO_SALES: "无销售";
        readonly UNLOCK: "开锁";
        readonly FAULT: "故障/锁机";
        readonly AISLE_AUDIT: "盘点巡检";
        readonly MAINBOARD: "主板";
    };
    readonly repair_fault_type: {
        readonly DOOR: "门锁";
        readonly COOLING: "制冷";
        readonly NETWORK: "网络";
        readonly PAYMENT: "支付";
        readonly VISION: "识别";
        readonly POWER: "供电";
        readonly OTHER: "其他";
    };
    readonly line_withdraw_status: {
        readonly PENDING_REVIEW: "待审核";
        readonly APPROVED: "已通过";
        readonly PAYING: "打款中";
        readonly PAID: "已打款";
        readonly REJECTED: "已驳回";
        readonly FAILED: "失败";
        readonly CANCELLED: "已取消";
    };
    readonly merchant_withdraw_status: {
        readonly PENDING_REVIEW: "待审核";
        readonly APPROVED: "已通过";
        readonly PAYING: "打款中";
        readonly PAID: "已打款";
        readonly REJECTED: "已驳回";
        readonly FAILED: "失败";
        readonly CANCELLED: "已取消";
    };
    readonly supplier_status: {
        readonly ACTIVE: "启用";
        readonly INACTIVE: "停用";
    };
    readonly purchase_order_status: {
        readonly PENDING_APPROVAL: "待审批";
        readonly CREATED: "待收货";
        readonly PARTIAL_RECEIVED: "部分收货";
        readonly RECEIVED: "已收货";
        readonly REJECTED: "已驳回";
        readonly CANCELLED: "已取消";
    };
    readonly warehouse_status: {
        readonly ACTIVE: "正常";
        readonly INACTIVE: "停用";
    };
    readonly warehouse_outbound_status: {
        readonly DRAFT: "待拣货";
        readonly PICKED: "已拣货";
        readonly SHIPPED: "已领出";
        readonly CANCELLED: "已取消";
    };
    readonly handover_status: {
        readonly PENDING: "未交接";
        readonly READY: "已拣待领";
        readonly IN_TRANSIT: "已领未上柜";
        readonly PARTIAL: "部分上柜";
        readonly RECEIVED: "已上柜";
        readonly CANCELLED: "已取消";
    };
    readonly in_transit_status: {
        readonly IN_TRANSIT: "未结清";
        readonly RECEIVED: "已结清";
        readonly CANCELLED: "已取消";
        readonly LOST: "丢失";
        readonly DAMAGED: "破损";
    };
    readonly warehouse_movement_type: {
        readonly PURCHASE_RECEIVE: "采购收货";
        readonly PURCHASE_RETURN: "采购退货";
        readonly MANUAL_INBOUND: "手工入库";
        readonly OUTBOUND: "出库";
        readonly OUTBOUND_SHIP: "领货出库";
        readonly OUTBOUND_CANCEL: "领货撤销回库";
        readonly RETURN: "退回";
        readonly ADJUSTMENT: "库存调整";
        readonly STOCKTAKE: "盘点调整";
        readonly BIN_STOCK: "货位变动";
        readonly BIN_MOVE_OUT: "货位移出";
        readonly BIN_MOVE_IN: "货位移入";
        readonly TRANSFER_LOSS: "调拨损耗核销";
        readonly TRANSFER_LOSS_ARRIVAL: "调拨损耗到账对冲";
        readonly PURCHASE_RETURN_VOID: "采购退货作废";
        readonly PULL_OFF_RETURN: "下架退回";
    };
    readonly business_reference_type: {
        readonly PURCHASE_ORDER: "采购单";
        readonly PURCHASE_RETURN: "采购退货";
        readonly OUTBOUND_ORDER: "出库单";
        readonly WAREHOUSE_INBOUND: "仓库入库";
        readonly WAREHOUSE_OUTBOUND: "仓库出库";
        readonly REPLENISHMENT_TASK: "补货任务";
        readonly INVENTORY_ADJUSTMENT: "库存调整";
        readonly MANUAL: "人工操作";
        readonly DEMO_SEED: "演示播种期初";
        readonly OPENING_BACKFILL: "建账补记";
        readonly WRITE_OFF: "报损核销";
        readonly GUEST_WATER: "客情用水";
        readonly STOCKTAKE: "盘点单";
        readonly BIN_INBOUND: "货位入库";
        readonly TRANSFER_OUT: "调拨出库";
        readonly TRANSFER_IN: "调拨入库";
        readonly BIN_MOVE: "货位间移库";
        readonly TRANSFER: "调拨单";
        readonly TRANSFER_RETURN_IN: "调拨退回入库";
        readonly REPLENISH: "补货";
    };
    /** 审批待办 / approval_instance.biz_type（与 sys_dict approval_biz_type 对齐） */
    readonly approval_biz_type: {
        readonly MERCHANT_REPLEN_REQUEST: "商户要货";
        readonly PURCHASE_ORDER: "采购单";
        readonly MERCHANT_WITHDRAW: "商户提现";
        readonly LINE_WITHDRAW: "线长提现";
        readonly BALANCE_REFUND: "余额退款";
        readonly MERCHANT_WALLET_ADJUST: "商户调账";
        readonly MERCHANT_ONBOARD: "商户进件";
        readonly INVENTORY_LOSS_ADJUSTMENT: "盘亏/仓库报损";
        readonly WAREHOUSE_STOCKTAKE_DIFF: "仓库盘点差异";
        readonly PULL_OFF: "柜机下架";
        readonly SETTLEMENT_BILL_ADJUSTMENT: "月结调整单";
    };
    readonly replenishment_route_status: {
        readonly PLANNED: "待执行";
        readonly IN_PROGRESS: "执行中";
        readonly COMPLETED: "已完成";
        readonly CANCELLED: "已取消";
    };
    readonly replenishment_task_status: {
        readonly PENDING: "待处理";
        readonly IN_PROGRESS: "进行中";
        readonly COMPLETED: "已完成";
        readonly CANCELLED: "已取消";
    };
    readonly replenishment_request_status: {
        readonly SUBMITTED: "待审核";
        readonly ACCEPTED: "已接单";
        readonly REJECTED: "已驳回";
        readonly COMPLETED: "已完成";
    };
    readonly inventory_lot_status: {
        readonly ON_SALE: "在售";
        readonly NEAR_EXPIRY: "临期";
        readonly BLOCKED: "已冻结";
        readonly DEPLETED: "已耗尽";
    };
    readonly pull_off_reason: {
        readonly EXPIRED: "已过期";
        readonly NEAR_EXPIRY: "临期";
    };
    readonly exception_severity: {
        readonly CRITICAL: "紧急";
        readonly HIGH: "高";
        readonly MEDIUM: "中";
        readonly LOW: "低";
    };
    readonly exception_status: {
        readonly OPEN: "待处理";
        readonly PROCESSING: "处理中";
        readonly RESOLVED: "已解决";
        readonly CLOSED: "已关闭";
    };
    readonly exception_type: {
        readonly DISPUTE: "消费争议";
        readonly LOW_STOCK: "低库存";
        readonly EXPIRY: "临期商品";
        readonly REPLENISHMENT_REQUIRED: "待补货";
        readonly DEVICE_OFFLINE: "设备离线";
        readonly DEVICE_FAULT: "设备故障";
        readonly DOOR_OPEN_TOO_LONG: "长时间未关门";
        readonly OPEN_TIMEOUT: "开门超时";
        readonly UPLOAD_STUCK: "录像上传滞留";
        readonly RECOGNITION_STUCK: "识别滞留";
        readonly RECOGNITION_TIMEOUT: "识别超时";
        readonly RECOGNITION_FAILED: "识别存疑需人工审核";
        readonly RECOGNITION_UNAVAILABLE: "识别服务不可用";
        readonly BALANCE_INSUFFICIENT: "余额不足";
        readonly SETTLEMENT_FAILED: "结算失败";
        readonly SETTLEMENT_STUCK: "结算滞留";
        readonly SETTLEMENT_FINALIZE_PENDING: "已扣款结算收尾未完成";
        readonly INVENTORY_MISMATCH: "库存差异";
        readonly SLOT_DISCREPANCY: "货道账实差异";
        readonly JIANGYI_CLASS_MAPPING_MISS: "将邑识别映射未命中";
        readonly TEMP_ABNORMAL: "温度异常";
        readonly RESTOCK_SESSION_TIMEOUT: "补货会话超时";
        readonly RESTOCK_RECOGNITION_TIMEOUT: "补货识别超时";
        readonly RESTOCK_TASK_TIMEOUT: "补货任务超时";
        readonly FAILED_SESSION_HOLD_CLEAR: "会话预授权悬挂已清扫";
        readonly DISPUTE_ADJUST_MISMATCH: "争议补差账实漂移";
        readonly DISPUTE_FINALIZE_FAILED: "争议资金已处理但工单收尾失败";
        readonly COUPON_MARKUSED_FAILED: "券核销失败";
        readonly CHARGE_PENDING_STALE: "渠道扣款回执超时";
        readonly UNPAID_CANCEL_NET_BLOCKED: "待支付净入账阻断取消";
        readonly SCHEDULED_TASK_STALE: "定时任务停摆";
        readonly ALERT_CHANNEL_UNCONFIGURED: "运营告警渠道未配置";
        readonly SCHEDULING_POOL_CAPACITY_RISK: "调度并发超连接池上限";
        readonly XXL_JOB_WIRING_BROKEN: "XXL-JOB 执行器接线异常";
        readonly SPLIT_EXCEPTION: "分账待跟进";
        readonly VISION_ANOMALY: "视觉异常（端侧）";
        readonly WRITE_OFF_UNDETERMINED: "报损责任待认定";
        readonly APPROVAL_TIMEOUT: "审批超时未处理";
        readonly SETTLEMENT_ANOMALY: "结算异常";
        readonly DEVICE_EMPTY_ORDER_RATE: "柜机空单率异常";
        readonly PAYSCORE_RECONCILE_STUCK: "支付分查单对账连续失败";
        readonly RECOGNITION_CONTRADICTION: "终态后收到矛盾识别结果";
        readonly INVENTORY_DRIFT_DEVICE: "柜机库存/识别漂移异常";
        readonly RECOGNITION_SKU_DRIFT: "SKU识别率漂移异常";
        readonly INVOICE_DELIVERY_OVERDUE: "发票交付逾期";
        readonly CABINET_PNL_NEGATIVE_3M: "单柜连续3月P&L为负";
        readonly RESTOCK_TASK_OVERDUE: "补货任务逾期未处理";
        readonly WH_TRANSFER_OVERDUE: "仓间调拨逾期未处理";
        readonly POINTS_REFUND_MEMBER_ABSENT: "积分退回会员不存在";
        readonly SUPPLIER_CREDENTIAL: "供应商资质证照异常";
        readonly TRANSFER_IN_TRANSIT_OVERDUE: "调拨在途超时未收货";
        readonly BAD_CABINET_SUSPECT: "坏柜嫌疑";
        readonly DEVICE_EVENT_OUTBOX_DEAD: "设备事件投递死信";
        readonly INVOICE_RED_FLUSH_PENDING: "已开票订单退款待红冲";
        readonly NOTIFICATION_DEAD: "通知重试达上限未送达";
        readonly WITHDRAW_PAYING_MANUAL: "商户提现打款中待核对";
        readonly LINE_WITHDRAW_PAYING_MANUAL: "线长提现打款中待核对";
        readonly PLATFORM_FUND_PAYOUT_MISSING: "提现已打款但资金池无出款流水";
        readonly DISPUTE_WITHDRAW_FINALIZE_FAILED: "消费者撤回争议已扣款但工单收尾失败";
        readonly LINE_WITHDRAW_TICKET_MISSING: "线长提现待确认但票据存储未装配";
    };
    readonly ops_exception_action: {
        readonly OPS_EXCEPTION_CLAIM: "领取异常";
        readonly OPS_EXCEPTION_TRANSFER: "转派异常";
        readonly OPS_EXCEPTION_NOTE: "添加备注";
        readonly OPS_EXCEPTION_RETRY: "重试识别/结算";
        readonly OPS_EXCEPTION_RETRY_SUCCESS: "重试成功";
        readonly OPS_EXCEPTION_CANCEL_SESSION: "取消会话并释放设备";
        readonly OPS_EXCEPTION_MANUAL_RESOLVE: "人工处置（确认商品/免单）";
        readonly OPS_EXCEPTION_RESOLVE: "标记已解决";
        readonly OPS_EXCEPTION_AUTO_RESOLVE: "系统自动解决";
        readonly MERCHANT_OPS_EXCEPTION_RESOLVE: "商家处理异常";
    };
    readonly reconciliation_status: {
        readonly MATCHED: "已平账";
        readonly MISMATCH: "存在差异";
        readonly EMPTY: "无交易";
        readonly PENDING: "待处理";
        readonly FAILED: "失败";
    };
    /** 对账平台账单行 trade_type（mock 为 PAY/RECHARGE；渠道账单偶发写入渠道码） */
    readonly platform_bill_trade_type: {
        readonly PAY: "支付";
        readonly RECHARGE: "充值";
        readonly REFUND: "退款";
        readonly WECHAT: "微信支付";
        readonly ALIPAY: "支付宝支付";
    };
    readonly settlement_batch_status: {
        readonly PENDING: "待结算";
        readonly PROCESSING: "结算中";
        readonly SETTLED: "已结算";
        readonly PAID: "已支付";
        readonly FAILED: "失败";
        readonly PARTIAL_FAILED: "部分失败";
        readonly COMPLETED: "已完成";
        readonly VOIDED: "已冲正";
        readonly PARTIAL_VOIDED: "部分冲正";
    };
    /** 商户月度结算单状态（V330，CB-020），与 settlement_batch_status 是两套枚举 */
    readonly merchant_settlement_bill_status: {
        readonly PENDING: "待确认";
        readonly CONFIRMED: "已确认";
        readonly VOIDED: "已作废";
    };
    readonly sku_status: {
        readonly ACTIVE: "在售";
        readonly INACTIVE: "停用";
        readonly DISABLED: "禁售";
    };
    readonly sku_unit: {
        readonly 件: "件";
        readonly 瓶: "瓶";
        readonly 罐: "罐";
        readonly 盒: "盒";
        readonly 袋: "袋";
        readonly 桶: "桶";
        readonly 个: "个";
    };
    readonly sku_brand: {};
    readonly order_status: {
        readonly PENDING: "待支付";
        readonly PROCESSING: "处理中";
        readonly PAID: "已支付";
        readonly COMPLETED: "已完成";
        readonly DISPUTED: "争议中";
        readonly REFUNDED: "已退款";
        readonly PARTIAL_REFUNDED: "部分退款";
        readonly FAILED: "处理失败";
        readonly CANCELLED: "已取消";
    };
    /** 备货单状态（V678 ops prep order，P1 第一批）：后台备货单页共用，勿与 order_status 混用 */
    readonly prep_order_status: {
        readonly DRAFT: "待确认";
        readonly LOCKED: "已生成";
        readonly COMPLETED: "已完成";
        readonly CANCELLED: "已撤销";
    };
    readonly route_code: {
        readonly R01: "路线 R01";
        readonly 'R-DEMO-01': "演示路线 01";
        readonly 'R-DEMO-02': "演示路线 02";
        readonly 'R-DEMO-X': "演示路线 X";
    };
    readonly scheduled_task_group: {
        readonly DEVICE: "设备";
        readonly TRADE: "交易";
        readonly OPS: "运维";
        readonly SYSTEM: "系统";
        readonly WAREHOUSE: "仓储";
        readonly MERCHANT: "商户";
        readonly FINANCE: "财务";
        readonly MARKETING: "营销";
    };
    readonly wallet_entry_type: {
        readonly ADJUST: "运营调整";
        readonly COMMISSION: "佣金入账";
        readonly COMMISSION_DAILY: "日结佣金";
        readonly BOUNTY: "地推赏金";
        readonly WITHDRAW_FREEZE: "提现冻结";
        readonly WITHDRAW_RELEASE: "提现解冻";
        readonly WITHDRAW_PAID: "提现打款";
        readonly SPLIT_CREDIT: "分账入账";
        readonly SPLIT_PARTIAL_CREDIT: "分账增额入账";
        readonly SPLIT_REVERSE: "分账冲正";
        readonly SPLIT_PARTIAL_REVERSE: "分账增额冲正";
        readonly RECHARGE: "充值";
        readonly RECHARGE_REFUND: "充值退款";
        readonly BALANCE_REFUND: "余额退款";
        readonly BALANCE_REFUND_FREEZE: "退款申请冻结";
        readonly BALANCE_REFUND_RELEASE: "退款申请解冻";
        readonly REFUND: "退款";
        readonly SETTLE: "结算入账";
        readonly PAYOUT: "打款";
        readonly FEE: "手续费";
        readonly COMMISSION_CLAWBACK: "佣金冲回";
        readonly WITHDRAW_FEE: "提现手续费";
        readonly WITHDRAW_PAYOUT: "提现出账";
        readonly ARREARS_WRITEOFF: "欠款核销";
    };
    readonly session_kind: {
        readonly CONSUMER: "消费";
        readonly RESTOCK: "补货";
        readonly OPS: "运维";
        readonly STOCKTAKE: "盘点";
    };
    readonly restock_line_type: {
        readonly RESTOCK: "上架";
        readonly PULL_OFF: "下架";
    };
    readonly ops_alert_type: {
        readonly DISPUTE: "账单争议";
        readonly DEVICE_OFFLINE: "设备离线";
        readonly SALES_LOCKED: "柜机停售";
        readonly UPLOAD_STUCK: "录像滞留";
        readonly SESSION_STALE: "会话超时";
        readonly LOW_STOCK: "库存不足";
        readonly REPLENISHMENT: "补货任务";
        readonly RECON_MISMATCH: "对账差异";
        readonly SPLIT_EXCEPTION: "分账异常";
        readonly PROFIT_SHARING_RETURN_FAILED: "分账回退失败";
        readonly PROFIT_SHARING_MANUAL_SUPPLEMENT: "分账需人工补账";
        readonly PROFIT_SHARING_RETURN_SUBMIT_FAILED: "分账回退提交失败";
        readonly XXL_JOB_WIRING_BROKEN: "XXL-JOB 执行器接线异常";
        readonly SCHEDULED_TASK_STALE: "定时任务停摆";
        readonly ALERT_CHANNEL_UNCONFIGURED: "运营告警渠道未配置";
        readonly VISION_ANOMALY: "视觉异常告警";
        readonly IN_TRANSIT_OVERDUE: "未上柜超时";
    };
    readonly ad_asset_type: {
        readonly IMAGE: "图片";
        readonly VIDEO: "视频";
        readonly H5: "H5";
    };
    readonly ad_campaign_status: {
        readonly DRAFT: "草稿";
        readonly RUNNING: "投放中";
        readonly STOPPED: "已停止";
    };
    readonly consistency_check_type: {
        readonly ORDER_AMOUNT: "订单金额";
        readonly PAYMENT_AMOUNT: "支付净额";
        readonly PAID_GROSS_MISMATCH: "冻结毛额入账";
        readonly INVENTORY_MISMATCH: "库存汇总";
        readonly INVENTORY_ORPHAN_LOT: "孤儿批次";
        readonly INVENTORY_NO_LOT_LEDGER: "无批次账本";
        readonly POINTS_BALANCE: "积分余额";
        readonly POINTS_IDENTITY: "积分恒等式";
        readonly COUPON_ISSUED: "发券数量";
        readonly COUPON_OVER_QUOTA: "发券超配额";
        readonly WALLET_BALANCE: "用户钱包";
        readonly MERCHANT_WALLET: "商户钱包";
        readonly LINE_WALLET: "线路钱包";
        readonly STAFF_WALLET: "补货员钱包";
        readonly MERCHANT_WALLET_LEDGER_SUM: "商户钱包流水合计";
        readonly LINE_WALLET_LEDGER_SUM: "线长钱包流水合计";
        readonly STAFF_WALLET_LEDGER_SUM: "补货员钱包流水合计";
        readonly WALLET_LEDGER_CHAIN: "钱包流水链断裂";
        readonly REFUND_AMOUNT: "退款金额";
        readonly ORDER_LINE_SUM: "订单行金额";
        readonly COUPON_USED_LINK: "券核销关联";
        readonly REVENUE_SPLIT_SUM: "分账金额";
        readonly REVENUE_SPLIT_MISSING: "分账缺失";
        readonly SLOT_SKU_MISMATCH: "货道SKU";
        readonly SLOT_CAPACITY: "货道容量";
        readonly SLOT_PHYSICAL: "货道盘点";
        readonly WAREHOUSE_NEGATIVE: "仓存负库存";
        readonly CROSS_LINK: "关联投影";
    };
    /** 一致性巡检「基准/对照」列：内部诊断码 → 中文（勿把 SALE_OK 等直接露出） */
    readonly consistency_diag_code: {
        readonly SALE_OK: "应有销售扣库流水";
        readonly MISSING_SALE: "缺少销售扣库流水";
        readonly INVENTORY_FLAG: "未标记已扣库";
        readonly REFUND_OR_KEPT: "应有退款/留货库存流水";
        readonly MISSING: "缺少退款/留货库存流水";
        readonly LINKED: "应有关联订单";
    };
    /** 一致性巡检「表」列：英文表名 → 中文（原表名保留在 title 悬浮供排查） */
    readonly consistency_table_name: {
        readonly cabinet_order: "订单表";
        readonly cabinet_order_line: "订单明细表";
        readonly payment_operation: "支付流水表";
        readonly user_account: "用户账户表";
        readonly wallet_account: "钱包账户表";
        readonly wallet_ledger: "钱包流水表";
        readonly member: "会员表";
        readonly device_sku_inventory: "柜机库存汇总表";
        readonly device_sku_lot: "柜机库存批次表";
        readonly inventory_movement: "库存流水表";
        readonly warehouse_inventory: "仓存表";
        readonly warehouse_outbound_line: "仓库出库明细表";
        readonly coupon_definition: "优惠券定义表";
        readonly user_coupon: "用户优惠券表";
        readonly dispute_ticket: "争议工单表";
        readonly recharge_order: "充值订单表";
        readonly refund_flow: "退款流水表";
        readonly order_revenue_split: "订单分账表";
        readonly platform_fund_account: "平台资金池账户表";
    };
    readonly sku_perf_level: {
        readonly BEST_SELLER: "畅销";
        readonly NORMAL: "正常";
        readonly SLOW_MOVER: "慢销";
        readonly NO_SALES: "无销量";
    };
    readonly sku_review_status: {
        readonly PENDING: "待评审";
        readonly RECOMMEND_DELIST: "建议下架";
        readonly DELISTED: "已下架";
        readonly KEPT: "已保留";
    };
    readonly member_level: {
        readonly NORMAL: "普通";
        readonly SILVER: "白银";
        readonly GOLD: "黄金";
        readonly PLATINUM: "铂金";
        readonly DIAMOND: "钻石";
    };
    readonly site_contract_status: {
        readonly ACTIVE: "有效";
        readonly EXPIRING: "临期";
        readonly EXPIRED: "已到期";
    };
    /** 场地租金账单状态（V255 / SiteRentBillService，值同 CabinetConstants.FEE_BILL_STATUS_*） */
    readonly site_rent_bill_status: {
        readonly UNPAID: "待付";
        readonly PAID: "已付";
        readonly VOID: "已作废";
    };
    /** 柜机流量费账单状态（V256 / DeviceDataFeeBillService，值同 FEE_BILL_STATUS_*） */
    readonly device_data_fee_bill_status: {
        readonly UNPAID: "待付";
        readonly PAID: "已付";
        readonly VOID: "已作废";
    };
    /** 场地租金分账角色（SiteRentSplitService.PARTIES） */
    readonly site_rent_party_type: {
        readonly LANDLORD: "场地主";
        readonly PLATFORM: "平台";
        readonly MERCHANT: "商户";
        readonly FRANCHISE: "加盟";
        readonly OTHER: "其他";
    };
    readonly device_env_type: {
        readonly HUMIDITY: "湿度";
        readonly VOLTAGE: "电压";
        readonly POWER: "功耗";
    };
    readonly device_lifecycle_action: {
        readonly BIND: "绑定商户";
        readonly UNBIND: "解绑";
        readonly DEPLOY: "投放";
        readonly UNDEPLOY: "撤回未投放";
        readonly RETURN: "返厂";
        readonly RETIRE: "退役";
        readonly INBOUND: "入库";
    };
    readonly stock_health_dim: {
        readonly STOCKOUT: "断货";
        readonly LOW: "低库存";
        readonly NEAR_EXPIRY: "临期";
    };
    readonly expiry_urgency: {
        readonly EXPIRED: "已过期";
        readonly URGENT: "紧急（≤7天）";
        readonly SOON: "临近（≤30天）";
        readonly NORMAL: "正常";
    };
    readonly close_sheet_status: {
        readonly DRAFT: "未审批";
        readonly APPROVED: "已审批";
        readonly VOIDED: "已作废";
    };
    readonly close_sheet_opening_source: {
        readonly PERIOD_CLOSE: "上期实盘结转";
        readonly BOOK: "账面结转";
    };
    readonly close_sheet_disposition: {
        readonly PENDING: "待认定";
        readonly CLAIM: "已索赔";
        readonly NORMAL_LOSS: "正常损耗";
        readonly SURPLUS: "盘盈待查";
    };
    readonly purchase_suggestion_reason: {
        readonly SALES_DRIVEN: "销量驱动";
        readonly TREND_FORECAST: "趋势预测";
        readonly LOW_STOCK: "库存不足";
    };
    readonly supplier_payable_status: {
        readonly UNPAID: "未付";
        readonly PARTIAL: "部分付款";
        readonly PAID: "已付";
        readonly CLOSED: "已关闭";
    };
    readonly compensation_task_status: {
        readonly PENDING: "待执行";
        readonly PROCESSING: "执行中";
        readonly COMPLETED: "已完成";
        readonly FAILED: "失败";
    };
    readonly stocktake_mode: {
        readonly BLIND: "盲盘";
        readonly OPEN: "明盘";
    };
    readonly stocktake_status: {
        readonly DRAFT: "草稿";
        readonly IN_PROGRESS: "盘点中";
        readonly COMPLETED: "已完成";
        readonly ADJUSTED: "已调整";
        readonly CANCELLED: "已取消";
    };
    readonly stocktake_line_status: {
        readonly PENDING: "未盘";
        readonly MATCHED: "相符";
        readonly DIFF: "有差异";
        readonly ADJUSTED: "已调整";
    };
    readonly merchant_alert_type: {
        readonly LOW_STOCK: "低库存";
        readonly EXPIRY: "临期";
        readonly REPLENISHMENT_REQUIRED: "需补货";
        readonly REPLENISHMENT: "补货任务";
        readonly DEVICE_OFFLINE: "柜机离线";
        readonly DEVICE_FAULT: "柜机故障";
        readonly DISPUTE: "消费争议";
        readonly SETTLEMENT_FAILED: "结算失败";
        readonly RECOGNITION_FAILED: "识别结果需人工审核";
        readonly RECOGNITION_TIMEOUT: "识别超时";
        readonly RECOGNITION_NEEDS_REVIEW: "识别需人工审核";
        readonly UPLOAD_STUCK: "视频上传滞留";
        readonly SALES_LOCKED: "柜机停售";
        readonly DOOR_OPEN_TOO_LONG: "长时间未关门";
        readonly OPEN_TIMEOUT: "开门超时";
        readonly RESTOCK_TASK_TIMEOUT: "补货任务超时";
        readonly SLOT_DISCREPANCY: "货道账实差异";
        readonly INVENTORY_MISMATCH: "库存差异";
        readonly BALANCE_INSUFFICIENT: "余额不足";
        readonly JIANGYI_AUTO_RESTOCK_SYNC_FAIL: "商品上架同步失败";
        readonly JIANGYI_MULTI_SHELF_FAIL: "多柜商品上架失败";
        readonly DISPUTE_WITHDRAW_FINALIZE_FAILED: "消费者撤回争议已扣款但工单收尾失败";
        readonly LINE_WITHDRAW_TICKET_MISSING: "线长提现待确认但票据存储未装配";
    };
    /** 商品类目：运营在字典管理维护；runtime 为准 */
    readonly category_code: Record<string, string>;
    /** 组织类型（ops_org_node.node_type）：运营可增删；后端 OrgService 以其为写入白名单 */
    readonly org_node_type: {
        readonly HQ: "总部";
        readonly REGION: "区域";
        readonly BRANCH: "分公司";
    };
};
export type DictType = keyof typeof DICT;
export type DictTagType = 'success' | 'warning' | 'danger' | 'info' | 'primary';
export declare function dictLabel(type: DictType | string, code: string | null | undefined): string;
/** 一致性巡检「基准/对照」展示：枚举码中文化；金额/数量保留可读数值 */
export declare function formatConsistencyValue(checkType: string, role: 'expected' | 'actual', raw: string | null | undefined, checkKey?: string | null): string;
/** 一致性巡检「表」列中文名；未知表名不外露英文，统一「其他表」（原名走 title 悬浮）。 */
export declare function formatConsistencyTableName(tableName: string | null | undefined): string;
/**
 * 一致性巡检「说明」清洗：存量记录的说明里混有英文表名/字段名/渠道码与字面 null，
 * 展示与 CSV 导出统一中文化（新记录后端已写中文，此为存量兜底）。
 */
export declare function formatConsistencyMessage(message: string | null | undefined): string;
export declare function displayLabel(type: DictType | string, code: string | null | undefined, empty?: string): string;
/** 手机号脱敏：138****1234；非 11 位也只露头尾，绝不回吐全号。 */
export declare function maskActorPhone(phone: string): string;
/**
 * 操作人展示：系统任务 / 无姓名时可读。
 * 中危（2026-12-30）：无姓名时原回退**全手机号**，审计/理货/盘点列表把
 * 操作人手机号整号暴露给所有可见角色；现一律脱敏，姓名本身是手机号时同理。
 */
export declare function actorDisplayName(input: {
    name?: string | null;
    phone?: string | null;
    userId?: number | null;
    operatorId?: number | null;
}): string;
export declare function dictOptions(type: DictType | string): {
    value: string;
    label: string;
}[];
export declare function dictTagType(code: string | null | undefined): DictTagType;
/** 审计动作 → 中文（运营后台审计日志筛选项/表格共用） */
export declare const AUDIT_ACTION_LABELS: Record<string, string>;
/** 审计对象类型 → 中文 */
export declare const AUDIT_TARGET_LABELS: Record<string, string>;
export declare function auditActionLabel(action?: string | null): string;
export declare function auditTargetLabel(type?: string | null): string;
/** 运营异常 detail：兼容历史枚举码与英文键值，转为中文说明 */
export declare function formatExceptionDetail(detail: string | null | undefined): string;
/** 风控事件 detail：JSON 或键值对 → 中文说明 */
export declare function formatRiskEventDetail(detail: string | null | undefined): string;
/** 审计/异常操作 detail：英文键值对 → 中文说明 */
export declare function formatOpsActionDetail(detail: string | null | undefined): string;
/** @deprecated 使用 formatOpsActionDetail；保留别名便于审计页语义 */
export declare const formatAuditDetail: typeof formatOpsActionDetail;
