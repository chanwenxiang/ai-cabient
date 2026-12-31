package com.aicabinet.trade.service;

import com.aicabinet.common.dto.OpsBrandDto;
import com.aicabinet.common.dto.SystemConfigDto;
import com.aicabinet.common.dto.UpsertSystemConfigRequest;
import com.aicabinet.trade.config.AlipayMiniProperties;
import com.aicabinet.trade.config.AlipayProperties;
import com.aicabinet.trade.config.MerchantDailyReportProperties;
import com.aicabinet.trade.config.PayScoreProperties;
import com.aicabinet.trade.config.QrProperties;
import com.aicabinet.trade.config.SecurityProperties;
import com.aicabinet.trade.config.WeChatPayProperties;
import com.aicabinet.trade.config.WeChatWebProperties;
import com.aicabinet.trade.config.WeChatMiniAppProperties;
import com.aicabinet.trade.domain.SystemConfig;
import com.aicabinet.trade.domain.SystemConfigHistory;
import com.aicabinet.trade.domain.SystemConfigChangeRequest;
import com.aicabinet.trade.mapper.SystemConfigChangeRequestMapper;
import com.aicabinet.trade.mapper.SystemConfigHistoryMapper;
import com.aicabinet.trade.mapper.SystemConfigMapper;
import com.aicabinet.trade.support.CommissionParamBounds;
import com.aicabinet.trade.util.OutboundUrlGuard;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class SystemConfigService {
    private static final Logger log = LoggerFactory.getLogger(SystemConfigService.class);
    private static final String FALSE = "false";


    public static final String CONSUMER_SERVICE_PHONE = "consumer.service_phone";
    /** CB-018④：商户端客服热线（merchantPublicConfig 下发 servicePhone；与 C 端分开可独立改号）。 */
    public static final String MERCHANT_SERVICE_PHONE = "merchant.service_phone";
    public static final String OPS_SUPPORT_EMAIL = "ops.support_email";
    public static final String SETTLEMENT_MIN_CONFIDENCE = "settlement.min_confidence";
    /** 识别异常熔断：单笔目录价合计上限（分），默认 20000=¥200，超限进争议先不扣（2026-12-25 放宽，V638）。 */
    public static final String SETTLEMENT_ANOMALY_MAX_AMOUNT_CENTS = "settlement.anomaly.max_amount_cents";
    /** 识别异常熔断：单次总件数上限，默认 20，超限进争议先不扣（2026-12-25 放宽，V638）。 */
    public static final String SETTLEMENT_ANOMALY_MAX_ITEMS = "settlement.anomaly.max_items";
    public static final String DISPUTE_AUTO_OPEN = "dispute.auto_open";
    public static final String REFUND_DEFAULT_POLICY = "refund.default_policy";
    public static final String REFUND_SELF_MAX_HOURS = "refund.self.max_hours";
    /** 单笔自助退款上限（分）；默认 5000=¥50（2026-12-25 拍板维持，读取侧回落值与 V635 种子一致）。DC-6：上限型键不允许 0=不限制（同 {@link #RECHARGE_MAX_CENTS}）。 */
    public static final String REFUND_SELF_MAX_CENTS = "refund.self.max_cents";
    /** 每日自助退款次数上限；默认 3 次（2026-12-25 拍板维持，读取侧回落值与 V635 种子一致），0/负数回落默认。 */
    public static final String REFUND_SELF_MAX_DAILY = "refund.self.max_daily";
    /** 自助退款风控窗口（天），默认 30。 */
    public static final String REFUND_SELF_RISK_WINDOW_DAYS = "refund.self.risk_window_days";
    /** 窗口内退款次数达到该值转人工，默认 5。 */
    public static final String REFUND_SELF_RISK_MAX_COUNT = "refund.self.risk_max_count";
    /** 窗口内退款金额占消费金额百分比超过该值转人工，默认 30。 */
    public static final String REFUND_SELF_RISK_MAX_RATIO_PERCENT = "refund.self.risk_max_ratio_percent";
    /**
     * 单次充值上限（分）；默认 ¥5000。DC-6（2026-10-19 拍板）：<b>上限型键不允许「0=不限制」</b>——
     * 配 0/负数读取侧回落默认值（fail-safe），写侧直接 400；确需调整就配一个足够大的正数（上限必须存在）。
     */
    public static final String RECHARGE_MAX_CENTS = "recharge.max_cents";
    /**
     * 充值赠送比例（百分比，充 100 送 10 即填 10）；默认 0 = 关闭（不赠送）。
     *
     * <p>大于 0 时，充值到账按 {@code 金额 × 比例 / 100} 向下取整赠送等额余额，
     * 落一条 {@code RECHARGE_BONUS} 流水（幂等键 {@code recharge-bonus:&lt;orderId&gt;}，
     * 故与主充值一样可安全重试，不会重复赠送）。
     */
    public static final String RECHARGE_BONUS_PERCENT = "recharge.bonus.percent";
    /** 单次余额退款申请上限（分）；默认 ¥5000。DC-6：上限型键不允许 0=不限制（同 {@link #RECHARGE_MAX_CENTS}）。 */
    public static final String BALANCE_REFUND_MAX_CENTS = "balance.refund.max_cents";
    /** 单次余额退款申请下限（分）；默认 ¥1，必须大于 0 且不超过当前上限。 */
    public static final String BALANCE_REFUND_MIN_CENTS = "balance.refund.min_cents";
    /**
     * 余额退款自动审批上限（分）；默认 0 = 关闭（全部转人工审核）。
     * 大于 0 时，申请金额不超过该阈值的退款申请提交后立即由系统账号审批并执行原路退款，
     * 不进入人工审批流（也不创建审批实例）。
     */
    public static final String REFUND_AUTO_APPROVE_MAX_CENTS = "refund.auto_approve.max_cents";
    public static final String REFUND_SELF_PARTIAL_ENABLED = "refund.self.partial_enabled";
    /**
     * 资金看板与无账单费用列时的「通道费」估算费率（万分比/bps）；默认 60 = 0.6%。
     * V309：原先硬编码在 {@code FundBillService}，运营无法按实际签约费率校正。
     * ⚠️ 账单提供手续费时以实结为准；无费用列才用此值估算，上界 1000bps 由代码钳制。
     */
    public static final String FUND_CHANNEL_FEE_BPS = "fund.channel_fee_bps";
    /** 待支付订单超时自动关单小时数, 0=关闭自动关单. */
    public static final String UNPAID_AUTO_CANCEL_HOURS = "order.unpaid.auto_cancel_hours";
    /** 超时关单时是否自动拉黑用户. */
    public static final String UNPAID_AUTO_BLACKLIST = "order.unpaid.auto_blacklist";
    /** 待支付充值单超时自动取消分钟数, 0=关闭. */
    public static final String RECHARGE_AUTO_CANCEL_MINUTES = "recharge.pending.auto_cancel_minutes";
    /** 设备离线超过该分钟数后自动锁机停售, 0=不自动锁机. */
    public static final String DEVICE_OFFLINE_AUTO_LOCK_MINUTES = "device.offline.auto_sales_lock_minutes";
    /**
     * 心跳超时判定「离线」的分钟数（设备 #11 / MA-390）。此前是 {@code DevicePresenceService}
     * 里的 {@code private static final long OFFLINE_AFTER_MINUTES = 2}，改一次要发版。
     *
     * <p>⚠️ 本键与 {@link #DEVICE_OFFLINE_AUTO_LOCK_MINUTES} 是**两件事**：这里是「多久没心跳
     * 就算离线」（状态判定），那边是「离线多久后自动停售」（业务动作）。调大这里会让死机
     * 长时间显示在线 ⇒ 读取侧 0/越界一律回落 {@link #DEFAULT_DEVICE_OFFLINE_THRESHOLD_MINUTES}。
     */
    public static final String DEVICE_OFFLINE_THRESHOLD_MINUTES = "device.offline.threshold_minutes";
    /**
     * 邀请拉新总开关（营销 2 / V501）。2026-11-23 产品下线，默认关；关闭后：绑定接口直接拒、
     * 首单结算不再发券，**已发出的券不回收**（券是已生效的资产，回收会变成用户侧纠纷）。
     */
    public static final String MARKETING_INVITE_ENABLED = "marketing.invite.enabled";
    /** 人工/策略解锁后，离线自动锁机宽限分钟数, 0=无宽限. */
    public static final String DEVICE_OFFLINE_MANUAL_UNLOCK_GRACE_MINUTES =
            "device.offline.manual_unlock_grace_minutes";
    public static final String DEVICE_STABLE_ONLINE_AUTO_UNLOCK_ENABLED = "device.offline.auto_unlock_enabled";
    public static final String DEVICE_STABLE_ONLINE_AUTO_UNLOCK_MINUTES = "device.offline.auto_unlock_stable_minutes";
    /**
     * OTA 升级进度上报开关（O2）；默认 false = 关闭。
     *
     * <p>关闭时设备侧的进度上报**不落库**（返回空），
     * 即 {@code ota_device_report} 保持与接入前一致的「零写入」状态（fail-closed）。
     */
    public static final String OTA_PROGRESS_ENABLED = "ota.progress.enabled";

    // ── F1 动态定价 · 时段折扣 ───────────────────────────────────────────────
    //    这四个键由 MerchantSkuPricingService.loadPromoPolicy() 一次读成快照，
    //    调用方（商品目录 / 结算）在循环外读一次、循环内复用，避免 N×DB。
    /**
     * 时段折扣总开关；默认 false = 关闭 ⇒ 价格与接入前**逐字节一致**（fail-closed）。
     *
     * <p>开启后，位于 {@code start_hour}（含）至 {@code end_hour}（不含）之间的成交按
     * {@code discount_percent} 打折；跨零点窗口（start &gt; end）按「或」判定。
     * 折扣**不叠加于临期价**：命中临期批次时仍按人工设定的临期价成交。
     */
    public static final String PRICING_TIME_WINDOW_ENABLED = "pricing.time_window.enabled";
    /** 时段折扣起始小时（0-23，含）。start == end 视为空窗口 ⇒ 不生效。 */
    public static final String PRICING_TIME_WINDOW_START_HOUR = "pricing.time_window.start_hour";
    /** 时段折扣结束小时（0-23，不含）。 */
    public static final String PRICING_TIME_WINDOW_END_HOUR = "pricing.time_window.end_hour";
    /**
     * 时段折扣比例（1-99）。0 与 ≥100 一律视为「不生效」：100% 折扣不是合法折扣，
     * 宁可原价也不要白送（fail-closed）。
     */
    public static final String PRICING_TIME_WINDOW_DISCOUNT_PERCENT =
            "pricing.time_window.discount_percent";

    // ── F1 动态定价 · 库存清仓折扣 ───────────────────────────────────────────
    //    与时段折扣共用同一份快照（PricingPromoPolicy），两个维度各自独立归一化：
    //    「时段配错」不会连坐「清仓」，反之亦然。
    /**
     * 库存清仓折扣总开关；默认 false = 关闭 ⇒ 价格与接入前**逐字节一致**（fail-closed）。
     *
     * <p>语义（可验证）：某设备上某 SKU 的**可售批次中最早入库的那一批**，
     * 其入库（{@code device_sku_lot.created_at}）至今的天数 ≥ {@code stock_age_days}
     * 时，判定为**滞销库存**，该 SKU 按 {@code discount_percent} 清仓。
     * 即「清仓 = 清滞销」：与「临期」（按 {@code expiry_date}）是两个不同维度，
     * 临期批次本身不会被算成清仓。
     *
     * <p>叠加规则：清仓**不叠加于临期价**（临期价是人工绝对促销价，优先，同 C 端可预期性）；
     * 清仓与时段折扣**取更深者**，不做折上折 —— 否则商户无法预知最终售价。
     */
    public static final String PRICING_CLEARANCE_ENABLED = "pricing.clearance.enabled";
    /**
     * 人工电话催收待办的金额门槛（分）。2026-12-07 用户拍板：**默认 0 = 有欠款就提示**，
     * 把"要不要打电话"的选择权交给客服（系统只负责别漏掉任何一笔欠款）。
     */
    public static final String UNPAID_CALL_MIN_CENTS = "unpaid.call.min_cents";

    /** 欠款多久之后提示人工电话催收（分钟，默认 1440=24h）。 */
    public static final String UNPAID_CALL_AFTER_MINUTES = "unpaid.call.after_minutes";

    /**
     * 欠款催缴短信的**重发间隔**分钟数（2026-12-07 用户拍板：12h 首条 → 24h 第二条）。
     * 原实现写死 24h 节流（REMIND_INTERVAL_HOURS），会导致「12h 首条 + 24h 第二条」里
     * 第二条被节流吃掉（实际要到 36h 才发）。
     */
    public static final String UNPAID_SMS_THROTTLE_MINUTES = "unpaid.sms.throttle_minutes";

    /**
     * 欠款催缴短信的延后**分钟数**（2026-12-07 用户拍板）。
     *
     * <p>策略：欠款**当场**只发小程序订阅消息（免费、不打扰）；若仍未支付，超过本值后再发
     * <b>催缴短信</b>（短信有成本且是强打扰，属第二道）。≤0 按默认 12 处理，上限 43200（30 天）。
     */
    public static final String UNPAID_SMS_DELAY_MINUTES = "unpaid.sms.delay_minutes";

    /** 滞销判定天数阈值（&gt;0 生效）；最早可售批次入库满该天数即视为滞销。0 或负数 = 不生效。 */
    public static final String PRICING_CLEARANCE_STOCK_AGE_DAYS = "pricing.clearance.stock_age_days";
    /**
     * 清仓折扣比例（1-99）。0 与 ≥100 一律视为「不生效」（fail-closed，绝不白送）。
     */
    public static final String PRICING_CLEARANCE_DISCOUNT_PERCENT =
            "pricing.clearance.discount_percent";

    /**
     * {@link #DEVICE_STABLE_ONLINE_AUTO_UNLOCK_MINUTES} 的**兜底默认值**（分钟）。
     *
     * <p>只在配置行缺失时生效；运行时以运营台「系统配置」里的值为准（可改）。
     * 2026-09-17 产品定稿：15 → 5 分钟。已有配置行的值由 Flyway `V276` **一次性**迁移，
     * 刻意不写成启动期「值等于 15 就覆盖」——否则运营台把它改回 15 会被反复刷掉，
     * 配置项会退化成「假可配置」。</p>
     */
    public static final int DEFAULT_DEVICE_STABLE_ONLINE_AUTO_UNLOCK_MINUTES = 5;
    /**
     * {@link #DEVICE_OFFLINE_THRESHOLD_MINUTES} 的兜底默认值（分钟），与改造前的硬编码 2 一致。
     *
     * <p>读取侧把 0/负数/超过 {@code MAX_DEVICE_OFFLINE_THRESHOLD_MINUTES} 的值都视为非法并回落本值：
     * 阈值被填成 0 或极大值时，「离线」要么永不成立、要么形同虚设 —— 两种都是 fail-open。
     */
    public static final int DEFAULT_DEVICE_OFFLINE_THRESHOLD_MINUTES = 2;
    /** 离线判定阈值上限（分钟）：超过它基本等于关掉离线检测（心跳通常秒级），一律回落默认。 */
    public static final int MAX_DEVICE_OFFLINE_THRESHOLD_MINUTES = 30;
    /** 柜机离线/停售即时通知冷却分钟数（同柜同类型），0=不冷却. */
    public static final String MERCHANT_INCIDENT_NOTIFY_COOLDOWN_MINUTES =
            "merchant.notify.incident_cooldown_minutes";
    /** P0 事件（离线/停售）未确认短信兜底延迟分钟（V626）：读侧钳制 30..60，0=关闭兜底。 */
    public static final String MERCHANT_INCIDENT_SMS_FALLBACK_MINUTES =
            "merchant.incident.sms_fallback_minutes";
    /** 同一 P0 事件两条兜底短信最小间隔分钟（V626，默认 120，防短信刷屏/成本失控）。 */
    public static final String MERCHANT_INCIDENT_SMS_INTERVAL_MINUTES =
            "merchant.incident.sms_interval_minutes";
    /** 同一 P0 事件兜底短信上限条数（V626，默认 2；商户确认后立即停）。 */
    public static final String MERCHANT_INCIDENT_SMS_MAX_PER_INCIDENT =
            "merchant.incident.sms_max_per_incident";
    /** P0 兜底短信总开关（V626，默认 true；仍须配模板码 + 阿里云通道才真发）。 */
    public static final String MERCHANT_INCIDENT_SMS_ENABLED =
            "merchant.incident.sms_enabled";
    /** P0 兜底短信阿里云通知模板 CODE（V626，变量 device/title/detail/time；空=不发只留痕）。 */
    public static final String MERCHANT_INCIDENT_SMS_TEMPLATE_CODE =
            "merchant.incident.sms_template_code";
    /** 滞销待办覆盖天数阈值（V626，默认 30：柜×SKU 覆盖超阈生成待办；0=关闭阈值腿，效期腿不受影响）。 */
    public static final String MERCHANT_SLOW_MOVER_COVER_DAYS =
            "merchant.slow_mover.cover_days_threshold";
    /** 滞销判定观察窗口天数（CB-110，默认 14 天含今日；1-90，越界回落默认）。 */
    public static final String SLOW_MOVER_WINDOW_DAYS = "slow_mover.window_days";
    /** 滞销判定覆盖天数阈值（CB-110，默认 30 天；0=关闭覆盖天数腿）。 */
    public static final String SLOW_MOVER_COVER_DAYS = "slow_mover.cover_days_threshold";
    /** 滞销判定窗口内销量阈值（CB-110，默认 0：窗口内零销量即判滞销；-1=关闭销量腿）。 */
    public static final String SLOW_MOVER_MAX_SOLD_QTY = "slow_mover.max_sold_qty";
    /** 旧统一 SLA 小时数：V625 起仅作未知优先级兜底，现行分档 P0 4h/P1 24h/P2 48h/P3 72h。 */
    public static final String DISPUTE_SLA_HOURS = "dispute.sla.hours";
    /** 客服动钱单笔免审批额度（分，默认 10000=¥100，V637 放宽）。 */
    public static final String CS_MONEY_SINGLE_LIMIT_CENTS = "cs.money.single_limit_cents";
    /** 客服动钱单日累计免审批额度（分，默认 100000=¥1000，Asia/Shanghai 自然日，V637 放宽）。 */
    public static final String CS_MONEY_DAILY_LIMIT_CENTS = "cs.money.daily_limit_cents";
    /** V637 客服动钱平台担责小额免审上限（分，默认 3000=¥30；免审记台账，单笔/日额度仍约束）。 */
    public static final String CS_MONEY_PLATFORM_EXEMPT_MAX_CENTS =
            "cs.money.platform_exempt_max_cents";
    /** V625 坏柜嫌疑阈值：同柜 7 天争议单数（默认 5）。 */
    public static final String CS_BAD_CABINET_DISPUTE_THRESHOLD_7D = "cs.bad_cabinet.dispute_threshold_7d";
    /** V625 争议 RESOLVED 超 N 天自动 CLOSED（默认 7，使录像可删）。 */
    public static final String CS_DISPUTE_AUTO_CLOSE_DAYS = "cs.dispute.auto_close_days";
    /** 消费者申诉窗口（天，自订单/会话创建起），默认 30，与录像保留期对齐（2026-12-24 拍板）。 */
    public static final String DISPUTE_APPEAL_WINDOW_DAYS = "dispute.appeal.window_days";
    /** 申诉结案后可重开一次的窗口（天），默认 7。 */
    public static final String DISPUTE_APPEAL_REOPEN_DAYS = "dispute.appeal.reopen_days";
    /** 未结争议会话达到该笔数禁止开门，默认 3（2026-12-25 放宽，V638）；0=关闭该闸。 */
    public static final String DISPUTE_OPEN_BLOCK_THRESHOLD = "dispute.open_block_threshold";
    public static final String DISPUTE_AUTO_WAIVE_ENABLED = "dispute.auto_waive.enabled";
    public static final String DISPUTE_AUTO_WAIVE_HOURS = "dispute.auto_waive.hours";
    public static final String DISPUTE_AUTO_WAIVE_MAX_PER_ROUND = "dispute.auto_waive.max_per_round";
    public static final String DISPUTE_AUTO_WAIVE_PER_USER_MAX = "dispute.auto_waive.per_user_max";
    public static final String DISPUTE_AUTO_WAIVE_PER_USER_WINDOW_DAYS = "dispute.auto_waive.per_user_window_days";
    public static final String DISPUTE_SLA_REMINDER_HOURS = "dispute.sla.reminder_hours";
    public static final String DISPUTE_SLA_WEBHOOK = "dispute.sla.webhook";
    public static final String OPS_ALERT_FEISHU_WEBHOOK = "ops.alert.feishu_webhook";
    public static final String OPS_ALERT_FEISHU_SIGN_SECRET = "ops.alert.feishu_sign_secret";
    public static final String OPS_ALERT_DINGTALK_WEBHOOK = "ops.alert.dingtalk_webhook";
    public static final String OPS_ALERT_WECOM_WEBHOOK = "ops.alert.wecom_webhook";
    public static final String OPS_ALERT_WEBHOOK = "ops.alert.webhook";
    /**
     * P0 告警升级链（O3）：聊天渠道没送达时，改用短信/电话叫值班人。总开关默认关（零行为变化）。
     * ⚠️ 键名必须保持 `ops.alert.` 前缀 —— `check-ops-alert-channels` 的 R5/R6 按该前缀
     * 自动要求「seed + 运营台可见」，换前缀就会绕过那两道守卫。
     */
    public static final String OPS_ALERT_ESCALATION_ENABLED = "ops.alert.escalation_enabled";
    /** 需要升级的告警类型白名单（逗号分隔）；空 = 不升级任何类型（2026-12-30 收紧，防夜间误呼），开启升级链时必填。 */
    public static final String OPS_ALERT_ESCALATION_TYPES = "ops.alert.escalation_types";
    /** 值班表 JSON（见 {@link OnCallRoster}）；留空 ⇒ 无值班人 ⇒ 不升级（fail-closed）。 */
    public static final String OPS_ALERT_ONCALL_ROSTER = "ops.alert.oncall_roster";
    /** V637 P0 告警回落超管手机号：值班表为空/无人当班时打此号，留空不升级（列表脱敏）。 */
    public static final String OPS_ALERT_SUPER_ADMIN_PHONE = "ops.alert.super_admin_phone";
    /** 升级链（CB-102 起只剩电话一级）：电话外呼网关 Webhook（留空则跳过升级）。 */
    public static final String OPS_ALERT_ESCALATION_PHONE_WEBHOOK = "ops.alert.escalation_phone_webhook";
    /** 告警规则页自定义分组映射（内部 JSON，只由告警页读写）；须注册否则新环境首次写分组被白名单拒绝。 */
    public static final String OPS_ALERT_RULE_GROUPS_JSON = "ops.alert.rule_groups_json";
    public static final String OPS_SCAN_DOOR_OPEN_MINUTES = "ops.scan.door_open_minutes";
    public static final String OPS_SCAN_RECOGNITION_STUCK_MINUTES = "ops.scan.recognition_stuck_minutes";
    public static final String OPS_SCAN_SETTLEMENT_STUCK_MINUTES = "ops.scan.settlement_stuck_minutes";
    /** V620 路B：异常卡建卡告警总开关（默认开；CRITICAL/HIGH 即时，其余按 low 模式）。 */
    public static final String OPS_EXCEPTION_ALERT_ENABLED = "ops.exception.alert.enabled";
    /** V620 路B：MEDIUM/LOW 告警模式 DIGEST（摘要聚合）/OFF（不发）/IMMEDIATE（即时）。 */
    public static final String OPS_EXCEPTION_ALERT_LOW_MODE = "ops.exception.alert.low_severity_mode";
    /** V620 路B：异常卡 SLA 临期提醒提前分钟数。 */
    public static final String OPS_EXCEPTION_SLA_REMINDER_MINUTES = "ops.exception.sla.reminder_minutes";
    /** V620 路B：异常卡超时周期催办间隔小时数。 */
    public static final String OPS_EXCEPTION_SLA_REMIND_INTERVAL_HOURS = "ops.exception.sla.remind_interval_hours";
    /** V620 路B：未关闭异常卡积压告警阈值（0=关闭）。 */
    public static final String OPS_EXCEPTION_BACKLOG_THRESHOLD = "ops.exception.backlog.threshold";
    /** V620 路B：危险配置双人复核开关（默认开；关它本身也是危险变更、需另一人批准）。 */
    public static final String OPS_CONFIG_DUAL_REVIEW_ENABLED = "ops.config.dual_review.enabled";
    /** V606 注销重注册新人冷却天数（默认 180）；删行后须可重建，故在此注册（落码自审 B4）。 */
    public static final String ACCOUNT_DELETE_NEWCOMER_COOLDOWN_DAYS =
            "account.delete.newcomer_cooldown_days";
    // V606 客服赔付标准 compensation.*：键常量单源在此注册（删行可重建、入危险族校验+复核），
    // CompensationPolicyService.KEY_* 仅作别名引用本处，禁止再写字面量分叉。
    public static final String COMPENSATION_MISCHARGE_FULL_REFUND =
            "compensation.mischarge.full_refund";
    public static final String COMPENSATION_MISCHARGE_COUPON_CENTS =
            "compensation.mischarge.coupon_cents";
    public static final String COMPENSATION_EXPIRED_ITEM_MULTIPLIER =
            "compensation.expired_item.multiplier";
    public static final String COMPENSATION_EXPIRED_ITEM_CAP_CENTS =
            "compensation.expired_item.cap_cents";
    public static final String COMPENSATION_DISPUTE_OVERDUE_HOURS =
            "compensation.dispute_overdue.hours";
    public static final String COMPENSATION_DISPUTE_OVERDUE_COUPON_CENTS =
            "compensation.dispute_overdue.coupon_cents";
    public static final String COMPENSATION_APPROVAL_AUTO_MAX_CENTS =
            "compensation.approval.auto_max_cents";
    public static final String COMPENSATION_APPROVAL_SUPERVISOR_MAX_CENTS =
            "compensation.approval.supervisor_max_cents";
    // V637 库存/仓库阈值键：键常量单源在此注册（删行可重建、入危险族校验+复核+天花板），
    // InventoryAdjustmentService.KEY_* / WarehouseInboundApprovalService.KEY_* 须与此同值。
    /** 盘亏放宽档单笔审批阈值（分，默认 50000=¥500）。 */
    public static final String INVENTORY_LOSS_SINGLE_THRESHOLD_CENTS =
            "inventory.loss.single_threshold_cents";
    /** 盘亏放宽档单日累计审批阈值（分，默认 200000=¥2000）。 */
    public static final String INVENTORY_LOSS_DAILY_THRESHOLD_CENTS =
            "inventory.loss.daily_threshold_cents";
    /** 盘亏严档单笔审批阈值（分，默认 20000=¥200，THEFT/OTHER/无批次证据过期）。 */
    public static final String INVENTORY_LOSS_STRICT_SINGLE_THRESHOLD_CENTS =
            "inventory.loss.strict_single_threshold_cents";
    /** 盘亏严档单日累计审批阈值（分，默认 50000=¥500）。 */
    public static final String INVENTORY_LOSS_STRICT_DAILY_THRESHOLD_CENTS =
            "inventory.loss.strict_daily_threshold_cents";
    /** 盘盈小额免审单笔总成本上限（分，默认 20000=¥200）。 */
    public static final String INVENTORY_GAIN_AUTO_APPROVE_MAX_CENTS =
            "inventory.gain.auto_approve_max_cents";
    /** 盘盈免审单日累计上限（分，默认 50000=¥500，防拆单）。 */
    public static final String INVENTORY_GAIN_AUTO_APPROVE_DAILY_MAX_CENTS =
            "inventory.gain.auto_approve_daily_max_cents";
    /** 仓库入库小额免审单笔总成本上限（分，默认 20000=¥200）。 */
    public static final String WAREHOUSE_INBOUND_AUTO_APPROVE_MAX_CENTS =
            "warehouse.inbound.auto_approve_max_cents";
    /** 仓库入库免审单日累计上限（分，默认 50000=¥500，防拆单）。 */
    public static final String WAREHOUSE_INBOUND_AUTO_APPROVE_DAILY_MAX_CENTS =
            "warehouse.inbound.auto_approve_daily_max_cents";
    /** V636 单人模式自批上限（分，默认 500000=¥5000；提现/余额退款类适用）。 */
    public static final String APPROVAL_SELF_APPROVE_MAX_CENTS =
            "approval.self_approve.max_cents";
    /** 运营后台品牌标题（登录页主标题 / 浏览器标题前缀）。 */
    public static final String OPS_BRAND_TITLE = "ops.brand.title";
    /** 运营后台副标题（登录页副文案）。 */
    public static final String OPS_BRAND_SUBTITLE = "ops.brand.subtitle";
    /** 侧栏展开时品牌文案。 */
    public static final String OPS_BRAND_SIDEBAR_TITLE = "ops.brand.sidebar_title";
    /** 品牌 Logo URL（空则用标题首字占位）。 */
    public static final String OPS_BRAND_LOGO_URL = "ops.brand.logo_url";
    /** 消费者开门预授权冻结金额(分), 优先于配置文件, 柜机押金可覆盖. */
    public static final String CHECKOUT_PREAUTH_CENTS = "checkout.preauth_cents";
    /**
     * 平台分成比例（bps，万分比），1000 = 10%。
     *
     * <p>2026-12-07 用户拍板：平台抽成从「商户资料 {@code merchant.platform_rate_bps}」升为<b>系统配置</b>——
     * 原来商户列配 0 就恒 0 抽成（{@code platform_cents} 永远 0），运营无法在不改商户档案的前提下调整。
     * 语义（以 {@code RevenueSplitService#resolvePlatformRateBps} 为准）：本键存在（含显式 0）即全局生效并
     * 覆盖商户列；仅当本键缺失/为空或为负（-1 哨兵）时回落 {@code merchant.platform_rate_bps}。
     * 运营要让商户特批生效，必须删除本配置行或设为 -1。
     */
    public static final String PLATFORM_COMMISSION_RATE_BPS = "platform.commission.rate_bps";
    /** 识别为空时是否自动零结（未取货/拿了又放回）；默认 false 进争议。键名随 V385 去重力化。 */
    public static final String SETTLEMENT_EMPTY_AUTO_COMPLETE =
            "settlement.empty_auto_complete";
    /** 平台资金池日检：备付缓冲（元），余额 < 在途待付 + 该缓冲即告警（CB-033）。 */
    public static final String PLATFORM_FUND_PLAN_BUFFER_YUAN = "platform.fund.plan.buffer_yuan";
    /** 平台资金池日检：归集核对容差（元），本月平台分成 vs 归集登记差异超该值告警。 */
    public static final String PLATFORM_FUND_RECON_TOLERANCE_YUAN = "platform.fund.recon.tolerance_yuan";
    /** 租赁账单日检：租金账期结束后宽限天数，超过即自动欠租锁柜（CB-034），0=账期结束即锁。 */
    public static final String DEVICE_RENTAL_OVERDUE_LOCK_DAYS = "device.rental.overdue_lock_days";
    /**
     * 微信分账「单接收方」比例上限（百分数）——服务商分账口径（资金 #13 / MA-389）。
     *
     * <p>CB-032 记的默认 30% 目前只有 ⚪ 旁证、提额真实性未与微信书面确认，故做成<b>运行期可调</b>：
     * 拿到确认后改这一行即可，不必发版。判据单源在 {@code ProfitSharingCapPolicy}，
     * 禁止各处手写「merchantCents × 100 > gross × N」。
     *
     * <p>⚠️ 与提现族「0=不限制」**语义相反**：本键 0 或越界一律回落默认 30（fail-closed）——
     * 把闸填成 0 等于关掉闸门，那正是要防的。
     */
    public static final String PROFIT_SHARING_RECEIVER_MAX_PERCENT =
            "fund.profit_sharing.receiver_max_percent";
    // 结算识别方式键（settlement.recognition_mode）已随重力/云识别链退役删除：DC-27 批2，识别只认端侧上报。
    /**
     * 商户端完成补货任务是否必须上传现场凭证照片。
     * true=至少 1 张；false=可跳过（仍允许上传，便于抽检）。
     */
    public static final String REPLENISHMENT_COMPLETE_REQUIRE_EVIDENCE =
            "replenishment.complete.require_evidence";
    /**
     * 柜机已配置坐标时，签到是否必须带定位。
     * true=缺定位拒签；false=允许空定位（仍可带坐标并受距离校验）。
     */
    public static final String REPLENISHMENT_CHECK_IN_REQUIRE_LOCATION =
            "replenishment.check_in.require_location";
    /**
     * 签到距柜机最大允许距离（米）。默认 500（V267 种子，参数配置页可调）；
     * 0 表示关闭距离校验；写侧校验范围 0~{@link #CHECK_IN_MAX_DISTANCE_CEILING_M} 米
     * （批次3：此前任意非数值/负数/荒谬大值可直写，读侧 getInt 炸或静默关闸）。
     */
    public static final String REPLENISHMENT_CHECK_IN_MAX_DISTANCE_M =
            "replenishment.check_in.max_distance_m";

    /** 签到距离配置天花板（米）：超此值等于不设防，须改代码评审而非在线直填。 */
    static final int CHECK_IN_MAX_DISTANCE_CEILING_M = 5000;

    /** 签到距离默认值（米），与 V267 种子/商户端兜底一致，单源于此。 */
    public static final int CHECK_IN_MAX_DISTANCE_DEFAULT_M = 500;
    /**
     * 商户端完成补货是否必须先补货开门。
     * true=须有补货开门会话；false=可跳过（运营后台代完成本就不拦）。
     */
    public static final String REPLENISHMENT_COMPLETE_REQUIRE_DOOR =
            "replenishment.complete.require_door";

    // ── 可观测性（P0-6）：链路追踪的**运行期**开关 ──────────────────────────
    /**
     * 链路追踪总开关，**运行期生效**（运营台改完即生效，不用重启）。
     *
     * <p>它决定本服务**要不要把 span 发出去**。而 Loki / Tempo **容器在不在跑**由
     * {@code infra/observability.ps1} 管 —— 系统配置存在 PG 里，它拉不起容器，两件事别混。</p>
     *
     * <p>三态语义（seed 为<b>空串</b>＝未表态）：</p>
     * <ul>
     *   <li>{@code true} ⇒ 强制开（需要端点，见 {@link #OPS_OBSERVABILITY_OTLP_ENDPOINT}）</li>
     *   <li>{@code false} ⇒ 强制关，**压过** Spring 属性 {@code tracing.otlp.endpoint}</li>
     *   <li>空 ⇒ 跟随属性：属性有端点就开、没有就关（保证「纯 env 部署」行为不变）</li>
     * </ul>
     */
    public static final String OPS_OBSERVABILITY_TRACING_ENABLED = "ops.observability.tracing_enabled";
    /**
     * OTLP HTTP 导出端点，如 {@code http://tempo:4318/v1/traces}（容器间走服务名）。
     * 留空则回退 Spring 属性 {@code tracing.otlp.endpoint}。
     */
    public static final String OPS_OBSERVABILITY_OTLP_ENDPOINT = "ops.observability.otlp_endpoint";
    /**
     * 运营台「演示数据」横幅开关（兼容存量键）。⚠️ mock/演示数据存在时不可关（doUpsert 守卫），
     * 且 dataScope 恒以 mock 为准、关值不生效——演示数字绝不标「生产口径」。
     */
    public static final String OPS_DEMO_DATA_BANNER = "ops.demo_data_banner";
    /** 风控自动处置：信息类工单多少小时后自动清除。⚠️ 原先只有代码里读、没 seed（本次补齐）。 */
    public static final String RISK_AUTO_CLEAR_INFO_HOURS = "risk.auto_clear_info_hours";
    /** 风控自动处置：待确认工单超多少小时告警。⚠️ 原先只有代码里读、没 seed（本次补齐）。 */
    public static final String RISK_AUTO_ACK_WARN_HOURS = "risk.auto_ack_warn_hours";
    /** 近 7 天纠纷自动拉黑阈值；后台值优先，缺行回落 RiskControlProperties（环境变量/代码默认）。 */
    public static final String RISK_MAX_DISPUTES_PER_7_DAYS = "risk.max_disputes_per_7_days";

    // ── 扩展功能域（路线图功能的总闸，2026-09-20 第二十七轮）────────────────────
    // 🔴 语义：每个开关都控制一个**已接入的真实行为**（入口可见性），默认 false = 维持现状（零行为变化）。
    //    ⚠️ 门禁 R2 会把「注册了却没有 Java 消费者的键」判成**死开关**，故这些键一律在
    //    consumerPublicConfig() / merchantPublicConfig() 里被读取并下发给客户端；
    //    新增同族开关时**必须同时接入一个真实读取点**，否则门禁红——这是刻意的。
    /** 消费端：订单关键字搜索（订单列表顶部搜索框）。 */
    public static final String CONSUMER_ORDER_SEARCH_ENABLED = "consumer.order_search.enabled";
    /** 消费端：券包入口前置（首页显示券包入口；关闭时仅「我的」页有）。 */
    public static final String CONSUMER_COUPON_ENTRY_ENABLED = "consumer.coupon_entry.enabled";
    /** 商户端：经营分析图表（趋势/构成图；关闭时维持纯数字与列表）。 */
    public static final String MERCHANT_CHARTS_ENABLED = "merchant.charts.enabled";
    /** 消费端：本柜商品详情（商品卡片可点开详情弹层；关闭时仅展示卡片摘要，与接入前一致）。 */
    public static final String CONSUMER_PRODUCT_DETAIL_ENABLED = "consumer.product_detail.enabled";
    /** 消息触达：微信订阅消息总开关（消费者/商户端订阅消息；取代 NOTIFY_WECHAT_ENABLED 环境变量）。 */
    public static final String NOTIFY_WECHAT_ENABLED = "notify.wechat.enabled";
    /** 缺货自动建补货任务总开关（AutoReplenishmentTaskService；默认开，按阈值触发、同柜幂等）。 */
    public static final String REPLENISH_AUTO_TASK_ENABLED = "replenishment.auto_task.enabled";
    /** 消息触达：欠款催缴短信总闸（V326；取代 NOTIFY_SMS_ENABLED 环境变量）。 */
    public static final String NOTIFY_SMS_ENABLED = "notify.sms.enabled";
    /** 消息触达：通知异步派发（Kafka；取代 NOTIFY_ASYNC_ENABLED 环境变量）。 */
    public static final String NOTIFY_ASYNC_ENABLED = "notify.async.enabled";
    /**
     * 消息触达：短信到达率巡检总闸（C 档修订形态）。🔴 默认 false —— 阿里云回执只留最近几天，
     * 无真实发送量时自动外呼没有意义（fail-closed）。
     */
    public static final String SMS_DELIVERY_PROBE_ENABLED = "sms.delivery_probe.enabled";
    /** 失败占比告警阈值（整数百分比；NUMBER 注册表要求 default 为整数串，故不用小数）。 */
    public static final String SMS_DELIVERY_PROBE_FAIL_ALERT_PERCENT = "sms.delivery_probe.fail_alert_percent";
    /** 回查窗口（天）：受阿里云保留期约束，代码内再夹到 1..6。 */
    public static final String SMS_DELIVERY_PROBE_LOOKBACK_DAYS = "sms.delivery_probe.lookback_days";
    /** 最小样本量：低于该数不判定（1 条失败＝100%，会把人训练成忽略告警）。 */
    public static final String SMS_DELIVERY_PROBE_MIN_SAMPLE = "sms.delivery_probe.min_sample";
    // 注：原 notify.sms.dunning_template 已随 V441 搬进 notification_template.aliyun_template_code
    //（模板 ↔ 阿里云 CODE 一一对应；单一来源，不再有全局默认值）。
    /** 运营告警：邮件渠道开关（SMTP；与 webhook 类渠道并存，任一配置即参与分发）。 */
    public static final String OPS_ALERT_EMAIL_ENABLED = "ops.alert.email.enabled";
    /** 运营告警：SMTP 服务器（阿里企业邮箱 smtp.qiye.aliyun.com / 个人 smtp.aliyun.com）。 */
    public static final String OPS_ALERT_EMAIL_SMTP_HOST = "ops.alert.email.smtp_host";
    /** 运营告警：SMTP 端口（SSL 465）。 */
    public static final String OPS_ALERT_EMAIL_SMTP_PORT = "ops.alert.email.smtp_port";
    /** 运营告警：发件账号（同时作为 MAIL FROM）。 */
    public static final String OPS_ALERT_EMAIL_USERNAME = "ops.alert.email.username";
    /** 运营告警：SMTP 授权码（三方客户端安全密码；敏感，仅运营台可见）。 */
    public static final String OPS_ALERT_EMAIL_PASSWORD = "ops.alert.email.password";
    /** 运营告警：收件邮箱（多个英文逗号分隔）。 */
    public static final String OPS_ALERT_EMAIL_TO = "ops.alert.email.to";
    /**
     * 消费端：结算页**主动选择支付方式**（F6，见 {@code docs/COMPETITOR_BENCHMARK_AND_ROADMAP_2026-09-17.md} F6）。
     *
     * <p>**关闭（默认）**：订单详情的「去支付」维持原样 —— 直接补缴，渠道由服务端自动决策
     * （用户偏好 → 扫码入口 → 已签约渠道 → 余额兜底），即接入前行为。
     * **开启**：若用户有 ≥2 个可用渠道，先弹出渠道选择（余额 / 微信免密 / 支付宝免密），
     * 选定后随 `POST /api/v2/orders/{orderId}/pay` 的 body 上送；服务端**只按所选渠道扣款、不降级**，
     * 未就绪返回 412 让用户改选。
     *
     * <p>⚠️ 本开关只影响「结算那一刻要不要问用户」；渠道是否就绪由账号状态决定，
     * 与 {@link #CONSUMER_PRODUCT_DETAIL_ENABLED} 等展示类开关无关。
     */
    public static final String CONSUMER_PAY_CHANNEL_SELECT_ENABLED = "consumer.pay_channel_select.enabled";
    /**
     * 消费端：首页推广位（S1，见 {@code docs/AD_MONETIZATION_DESIGN.md}）。
     *
     * <p><b>关闭（默认）＝ 首页不渲染该位置</b>，与接入前逐字节一致（fail-closed）。
     * 开启后按下列优先级渲染（同一时刻只渲染一种来源）：
     * <ol>
     *   <li>该柜有生效中的投放计划 ⇒ 渲染自有素材（我们自己的活动/推广；曝光/完播/点击照常上报）；</li>
     *   <li>没有自有内容、且 {@link #CONSUMER_WX_AD_ENABLED} 开且广告单元 ID 非空
     *       ⇒ 渲染**腾讯流量主广告**（微信原生广告组件，自带「广告」标识）；</li>
     *   <li>都没有 ⇒ 渲染**占位图**，且**不上报任何事件**（占位不是广告，不该产生计量数据）。</li>
     * </ol>
     *
     * <p>🔴 本开关只负责「位置可见性」，与「腾讯广告位」是两个独立维度；
     * 广告收益对账/入账属 F4 后续切片，不在本开关语义内（现在的默认关＝只站位，不产生任何资金行为）。
     */
    public static final String CONSUMER_AD_BANNER_ENABLED = "consumer.ad_banner.enabled";

    /**
     * 消费端：在首页推广位接**腾讯流量主广告**（微信原生广告组件）。
     *
     * <p>我们是**流量主**（收腾讯分成），不是媒体主（不向第三方卖广告位）——
     * 广告由微信广告平台投放与结算，我们只负责把广告组件放在页面上。
     *
     * <p>🔴 默认 false：小程序 appid / 流量主开户 / 广告位创建尚未就绪，且广告组件在
     * H5 端不存在 ⇒ 关闭时前端不渲染任何广告节点，与接入前逐字节一致。
     * 开启后仍需 {@link #CONSUMER_WX_AD_UNIT_ID} 非空才会真正渲染（双保险 fail-closed）。
     */
    public static final String CONSUMER_WX_AD_ENABLED = "consumer.wx_ad.enabled";

    /**
     * 消费端：腾讯流量主**广告单元 ID**（`adunit-` 开头，在公众平台「流量主 → 广告位管理」创建）。
     *
     * <p>做成配置而非常量：广告位 ID 属账号资产（换账号/换广告位不该发版），
     * 且**默认空串 ⇒ 不渲染**，避免「开关开了但没配 ID」时前端拿到空 unit-id 触发组件报错。
     *
     * <p>⚠️ 这是**公开值**（会随 {@code consumerPublicConfig()} 下发给客户端），
     * 因此**不得**在此放任何凭据 —— 收益对账用的 AppSecret 走环境变量，不入库、不下发。
     */
    public static final String CONSUMER_WX_AD_UNIT_ID = "consumer.wx_ad.unit_id";

    // ── F1 动态定价 · 策略版本与审计 ─────────────────────────────────────────
    /**
     * 系统配置变更审计开关；<b>默认开启</b>（AU-048 由「默认关」翻转——单权限 ops:config:edit
     * 即可改资金阈值且此前默认零留痕，事后无从追溯）。
     *
     * <p>显式置 false 只关闭<b>非资金键</b>的留痕；{@link #FUND_GUARDED_KEYS} 键族
     * <b>无视开关强制留痕</b>（fail-open：要改资金阈值就必然留下版本+审计日志）。
     *
     * <p>开启后，每次配置写操作（upsert / delete）留**两份**记录：
     * <ol>
     *   <li>{@code system_config_history} —— 结构化版本（old_value / new_value / operator / 时间），
     *       某键的全部历史行按时间倒序即版本序列，可回滚到任一条的 oldValue；</li>
     *   <li>{@code admin_audit_log}（{@code action=CONFIG_UPSERT|CONFIG_DELETE}）—— 统一审计视图。</li>
     * </ol>
     *
     * <p>刻意<b>只读侧不受开关影响</b>：关掉开关只是「不再新增版本」，不该让已记录的历史不可见
     * ——否则运营为了查历史就得先开写权限。seed 初始化（{@code upsertIfAbsent}）不经
     * {@code doUpsert}，天然不产生历史（初始化不是「变更」）。
     */
    public static final String OPS_CONFIG_AUDIT_ENABLED = "ops.config.audit.enabled";

    // ── 商户/线长提现参数（V307）────────────────────────────────────────────
    // 语义：默认取 application.yml 的同名配置（启动期可改），运营台改后**运行期生效**（免重启）。
    // 取值优先级：SystemConfig（运营台）> application.yml > 代码兜底默认。
    // 提现族 0=不限制（2026-10-16 拍板保留）；上限型资金键例外见 FUND_POSITIVE_LIMIT_KEYS（DC-6）。
    /** 商户提现单笔下限（分）。0=不限制。 */
    public static final String MERCHANT_WITHDRAW_MIN_CENTS = "merchant.withdraw.min_cents";
    /** 商户提现单笔上限（分）。0=不限制。对齐旧系统 easygo 的 ¥10000。 */
    public static final String MERCHANT_WITHDRAW_MAX_CENTS = "merchant.withdraw.max_cents";
    /** 商户提现单日累计上限（分）。0=不限制。旧系统为 ¥40000，本项目原默认 ¥5000 过紧。 */
    public static final String MERCHANT_WITHDRAW_DAILY_LIMIT_CENTS = "merchant.withdraw.daily_limit_cents";
    /** 商户提现免审自动通过阈值（分）；超过则进人工审核。0=全部人工审核。 */
    public static final String MERCHANT_WITHDRAW_REVIEW_THRESHOLD_CENTS =
            "merchant.withdraw.review_threshold_cents";
    /** 商户提现手续费固定额（分），可与 fee_bps 叠加。0=免收固定费（2026-10-16 拍板：只按比例收）。 */
    public static final String MERCHANT_WITHDRAW_FEE_CENTS = "merchant.withdraw.fee_cents";
    /**
     * 商户提现手续费万分比（60 = 6‰）。0=免收。
     *
     * <p>🔴 2026-10-16 用户拍板：默认按<b>老系统标准档 6‰</b> 收取
     *（{@code ConstantUtils.DEDUCTION_PER_MILLAGE_RATE=6}）。扣法本就与老系统同形：
     * 申请额全额出账（{@code consumeFrozenSplit} 一次扣 net+fee），到账=申请额−手续费，
     * 差额留平台侧记 {@code WITHDRAW_FEE} 收入。与老系统的差异只在<b>入账口径</b>
     *（我们 {@code order_revenue_split.merchant_cents} 是分账后净额，老系统入账毛额），
     * 不是「分账 + 提现费」对同一笔钱重复收费。</p>
     *
     * <p>个别商户降档/免收：sys_config key {@code merchant.withdraw.fee_bps.{merchantId}}
     *（读路径 {@code WithdrawPolicyResolver#merchantFeeBpsFor}），运营台提现页可直接配。</p>
     */
    public static final String MERCHANT_WITHDRAW_FEE_BPS = "merchant.withdraw.fee_bps";
    /**
     * 商户提现手续费<b>单笔封顶</b>（分）。0=不封顶。
     *
     * <p>🔴 2026-10-16 拍板留 0=不封顶：本仓已有<b>单笔下限 ¥10 / 单笔上限 ¥10000 / 单日 ¥40000</b>
     * 三重天花板，6‰ 在 ¥10000 上最多 ¥60 —— 配 ¥25/¥50 封顶几乎永不触发，是死参数。
     * 封顶能力保留（若日后抬上限或改高费率，这里立刻可用）。</p>
     *
     * <p>业界参照：支付宝余额提现 0.1%、最低 ¥1、最高 ¥25；拉卡拉提现 0.1%、最高 ¥50 ——
     * 它们没有单笔上限，所以才必须封顶；我们有。</p>
     */
    public static final String MERCHANT_WITHDRAW_FEE_CAP_CENTS = "merchant.withdraw.fee_cap_cents";
    /** 按商户覆盖提现费率的 key 前缀（完整 key = 前缀 + merchantId）。 */
    public static final String MERCHANT_WITHDRAW_FEE_BPS_PREFIX = "merchant.withdraw.fee_bps.";
    /**
     * 商户 T+1 可提现<b>解锁时刻</b>（小时，0–23）。默认 0 = 次日零点起可提。
     *
     * <p>只影响「什么时候<b>能提</b>」这一个闸门（CB-035），不影响日结/入账/账单展示——
     * 销售款仍实时入钱包、账面实时可见，settleAfter 仍=T+1。公司要求「次日 8 点起可提」
     * 时改配 8：0–8 点间前一天的销售款仍锁定，8 点后自动解冻。边界归属：恰在第 N 小时
     * 起的整点（now.getHour() >= unlockHour）即视为已解锁。</p>
     */
    public static final String MERCHANT_WITHDRAW_SETTLE_UNLOCK_HOUR =
            "merchant.withdraw.settle_unlock_hour";
    /** 线长提现单笔下限（分）。0=不限制。 */
    public static final String LINE_WITHDRAW_MIN_CENTS = "line.withdraw.min_cents";
    /** 线长提现免审自动通过阈值（分）；超过则进人工审核。0=全部人工审核。 */
    public static final String LINE_WITHDRAW_REVIEW_THRESHOLD_CENTS =
            "line.withdraw.review_threshold_cents";
    /** 线长提现手续费固定额（分）。0=免手续费。 */
    public static final String LINE_WITHDRAW_FEE_CENTS = "line.withdraw.fee_cents";
    /** 线长提现手续费万分比（如 50=0.5%）。0=免手续费。 */
    public static final String LINE_WITHDRAW_FEE_BPS = "line.withdraw.fee_bps";
    /** 线长提现单笔上限（分）。0=不限制。 */
    public static final String LINE_WITHDRAW_MAX_CENTS = "line.withdraw.max_cents";
    /** 线长提现单日累计上限（分）。0=不限制。 */
    public static final String LINE_WITHDRAW_DAILY_LIMIT_CENTS = "line.withdraw.daily_limit_cents";
    /** 线长提现手续费单笔封顶（分）。0=不封顶。语义同 {@link #MERCHANT_WITHDRAW_FEE_CAP_CENTS}。 */
    public static final String LINE_WITHDRAW_FEE_CAP_CENTS = "line.withdraw.fee_cap_cents";

    // ── 第五轮路A：全局刹车 + 活动门禁 + 短信配额 + 识别图保留 ──
    /**
     * 全局停售开关（默认关）：开启后消费者建会话/开门一律 503 拒绝，补货/盘点不受影响。
     * 刻意不入 {@link #AUDIT_FORCED_SWITCH_KEYS}（危险键族）：危险键变更走双人复核，
     * 而紧急刹车必须单人即时生效；审计不受影响——C1 后所有配置变更恒留痕，
     * 开启时另有公告草稿 + SALES_GLOBAL_STOP_ENABLED 审计（GlobalSalesStopService）。
     */
    public static final String SALES_GLOBAL_STOP = "sales.global_stop";
    /** 全局停售原因（开启前先填；进拒绝文案后缀与公告草稿正文）。 */
    public static final String SALES_GLOBAL_STOP_REASON = "sales.global_stop.reason";
    /** ALL 范围 SKU_DISCOUNT 活动折扣幅度上限（bps，5000=五折）；超限须两限必填。 */
    public static final String PROMOTION_ALL_SCOPE_MAX_DISCOUNT_BPS =
            "promotion.all_scope.max_discount_bps";
    /** SKU 定价活动日折扣额熔断阈值（分/活动/日）；默认 500000，0=关闭熔断。 */
    public static final String PROMOTION_DAILY_DISCOUNT_CAP_CENTS =
            "promotion.daily_discount.cap_cents";
    /** 短信全局日配额（条/日）；默认 10000，0=关闭。 */
    public static final String SMS_GLOBAL_DAILY_LIMIT = "sms.global.daily_limit";
    /** 短信单 IP 小时上限（条）；默认 20，0=关闭。 */
    public static final String SMS_IP_HOURLY_LIMIT = "sms.ip.hourly_limit";
    /** 短信单 IP 日上限（条）；默认 50，0=关闭。 */
    public static final String SMS_IP_DAILY_LIMIT = "sms.ip.daily_limit";
    /** 短信全局配额预警百分比；默认 80。 */
    public static final String SMS_QUOTA_WARN_PERCENT = "sms.quota.warn_percent";
    /** 识别图保留天数；默认 90。 */
    public static final String RECOGNITION_IMAGE_RETENTION_DAYS =
            "recognition.image.retention_days";
    /** 识别图到期清理开关（默认关，骨架双闸之一；开启属删证据动作，入危险键族）。 */
    public static final String RECOGNITION_IMAGE_PURGE_ENABLED =
            "recognition.image.purge_enabled";
    /** 识别图 MinIO 对象前缀（默认 recognition/；为空/根路径拒绝执行防误清桶）。 */
    public static final String RECOGNITION_IMAGE_PREFIX = "recognition.image.prefix";

    /**
     * 资金阈值键族（AU-048）：写侧受两道守卫——
     * ① 值必须是 [0, Integer.MAX_VALUE] 的整数（读取侧走 {@code getInt}，超范围或非数值会当场炸读取；
     * 0 语义按键而异：提现族=不限制（2026-10-16 拍板），上限型键（{@link #FUND_POSITIVE_LIMIT_KEYS}，
     * DC-6）=写侧直接拒绝）；② <b>无视审计开关强制留痕</b>——改这些键必然落版本历史与审计日志。
     */
    static final java.util.Set<String> FUND_GUARDED_KEYS = java.util.Set.of(
            REFUND_SELF_MAX_CENTS, RECHARGE_MAX_CENTS,
            BALANCE_REFUND_MAX_CENTS, BALANCE_REFUND_MIN_CENTS, REFUND_AUTO_APPROVE_MAX_CENTS,
            MERCHANT_WITHDRAW_MIN_CENTS, MERCHANT_WITHDRAW_MAX_CENTS,
            MERCHANT_WITHDRAW_DAILY_LIMIT_CENTS, MERCHANT_WITHDRAW_REVIEW_THRESHOLD_CENTS,
            MERCHANT_WITHDRAW_FEE_CENTS, MERCHANT_WITHDRAW_FEE_BPS, MERCHANT_WITHDRAW_FEE_CAP_CENTS,
            LINE_WITHDRAW_MIN_CENTS, LINE_WITHDRAW_MAX_CENTS,
            LINE_WITHDRAW_DAILY_LIMIT_CENTS, LINE_WITHDRAW_REVIEW_THRESHOLD_CENTS,
            LINE_WITHDRAW_FEE_CENTS, LINE_WITHDRAW_FEE_BPS, LINE_WITHDRAW_FEE_CAP_CENTS,
            // S12 扩面（2026-11-14 拍板）：此前完全无写侧校验的预授权键入守卫族（0 仍合法=关闭）。
            CHECKOUT_PREAUTH_CENTS,
            // MA-389：分账接收方上限决定「钱走分账还是走钱包」——资金路由键，必须留痕且可审计。
            PROFIT_SHARING_RECEIVER_MAX_PERCENT,
            // 2026-12-07：平台分成比例直接决定每单平台/商户切分，属资金路由键，必须留痕。
            PLATFORM_COMMISSION_RATE_BPS,
            // C1（第四轮审查）：充值赠送比例此前无上限（误填 1000=充 100 送 1000）、
            // 清仓/时段折扣 99 即时全平台生效——同入守卫族（整数校验+天花板+强制留痕）。
            RECHARGE_BONUS_PERCENT,
            PRICING_CLEARANCE_DISCOUNT_PERCENT, PRICING_CLEARANCE_STOCK_AGE_DAYS,
            PRICING_TIME_WINDOW_DISCOUNT_PERCENT,
            PRICING_TIME_WINDOW_START_HOUR, PRICING_TIME_WINDOW_END_HOUR,
            // 退款风控比例/通道费率同为百分比型危险键，一并收口。
            REFUND_SELF_RISK_MAX_RATIO_PERCENT, FUND_CHANNEL_FEE_BPS,
            SMS_DELIVERY_PROBE_FAIL_ALERT_PERCENT,
            // 第五轮路A：活动折扣敞口/短信配额/识别图保留同为危险数值键（整数校验+天花板+留痕）。
            PROMOTION_ALL_SCOPE_MAX_DISCOUNT_BPS, PROMOTION_DAILY_DISCOUNT_CAP_CENTS,
            SMS_GLOBAL_DAILY_LIMIT, SMS_IP_HOURLY_LIMIT, SMS_IP_DAILY_LIMIT,
            SMS_QUOTA_WARN_PERCENT, RECOGNITION_IMAGE_RETENTION_DAYS,
            // 第六轮路A：P0 短信兜底条数/间隔直接决定短信成本，滞销阈值决定待办量，同入守卫族。
            MERCHANT_INCIDENT_SMS_FALLBACK_MINUTES, MERCHANT_INCIDENT_SMS_INTERVAL_MINUTES,
            MERCHANT_INCIDENT_SMS_MAX_PER_INCIDENT, MERCHANT_SLOW_MOVER_COVER_DAYS,
            // 落码自审 B3 补漏：客服动钱免审批额度——调大即单人可动大额，必须校验+双人复核。
            CS_MONEY_SINGLE_LIMIT_CENTS, CS_MONEY_DAILY_LIMIT_CENTS,
            CS_MONEY_PLATFORM_EXEMPT_MAX_CENTS,
            // V637/V636 阈值键：调大即免审/自批敞口放大，必须校验+双人复核+天花板。
            INVENTORY_LOSS_SINGLE_THRESHOLD_CENTS, INVENTORY_LOSS_DAILY_THRESHOLD_CENTS,
            INVENTORY_LOSS_STRICT_SINGLE_THRESHOLD_CENTS,
            INVENTORY_LOSS_STRICT_DAILY_THRESHOLD_CENTS,
            INVENTORY_GAIN_AUTO_APPROVE_MAX_CENTS, INVENTORY_GAIN_AUTO_APPROVE_DAILY_MAX_CENTS,
            WAREHOUSE_INBOUND_AUTO_APPROVE_MAX_CENTS,
            WAREHOUSE_INBOUND_AUTO_APPROVE_DAILY_MAX_CENTS,
            APPROVAL_SELF_APPROVE_MAX_CENTS,
            // 自助退款多维闸（单笔上限/风险比例已在族内）：时限/日次数/风控窗口与次数同族。
            REFUND_SELF_MAX_HOURS, REFUND_SELF_MAX_DAILY,
            REFUND_SELF_RISK_WINDOW_DAYS, REFUND_SELF_RISK_MAX_COUNT,
            // 识别异常熔断阈值：调大即异常大额直接扣款，属资金闸。
            SETTLEMENT_ANOMALY_MAX_AMOUNT_CENTS, SETTLEMENT_ANOMALY_MAX_ITEMS,
            // 自动免单数值闸（开关已在 AUDIT_FORCED_SWITCH_KEYS）：小时数调小/额度调大即放钱。
            DISPUTE_AUTO_WAIVE_HOURS, DISPUTE_AUTO_WAIVE_MAX_PER_ROUND,
            DISPUTE_AUTO_WAIVE_PER_USER_MAX, DISPUTE_AUTO_WAIVE_PER_USER_WINDOW_DAYS,
            // V606 赔付标准数值键（布尔键在 AUDIT_FORCED_SWITCH_KEYS）+ 注销冷却天数。
            COMPENSATION_MISCHARGE_COUPON_CENTS, COMPENSATION_EXPIRED_ITEM_MULTIPLIER,
            COMPENSATION_EXPIRED_ITEM_CAP_CENTS, COMPENSATION_DISPUTE_OVERDUE_HOURS,
            COMPENSATION_DISPUTE_OVERDUE_COUPON_CENTS, COMPENSATION_APPROVAL_AUTO_MAX_CENTS,
            COMPENSATION_APPROVAL_SUPERVISOR_MAX_CENTS,
            ACCOUNT_DELETE_NEWCOMER_COOLDOWN_DAYS);

    /**
     * DC-6（2026-10-19 拍板）：上限型资金键——<b>0 不再表示「不限制」</b>。
     * 这些键的语义是「必须存在的天花板」：写侧拒绝 0（400），读侧走 {@link #getPositiveLimit}
     * 回落默认。与 {@link #FUND_GUARDED_KEYS} 其余成员的差别：下限/手续费/审核阈值类键的 0
     * 有合法语义（免收、全部人工审核等，多为 2026-10-16 拍板），不在本集合。
     */
    static final java.util.Set<String> FUND_POSITIVE_LIMIT_KEYS = java.util.Set.of(
            RECHARGE_MAX_CENTS, BALANCE_REFUND_MAX_CENTS, REFUND_SELF_MAX_CENTS,
            // 落码自审 B3：0 在这些键上不是合法关闭语义——异常熔断 0=全量进争议（假配置）、
            // 自动免单小时 0=立即免单（放钱）、窗口 0=防薅窗口失效、赔付键读侧 ≤0 回落默认
            // （写 0 以为关了其实没关）。一律写侧拒绝；确需停用走各自总开关。
            SETTLEMENT_ANOMALY_MAX_AMOUNT_CENTS, SETTLEMENT_ANOMALY_MAX_ITEMS,
            DISPUTE_AUTO_WAIVE_HOURS, DISPUTE_AUTO_WAIVE_PER_USER_WINDOW_DAYS,
            COMPENSATION_MISCHARGE_COUPON_CENTS, COMPENSATION_EXPIRED_ITEM_MULTIPLIER,
            COMPENSATION_EXPIRED_ITEM_CAP_CENTS, COMPENSATION_DISPUTE_OVERDUE_HOURS,
            COMPENSATION_DISPUTE_OVERDUE_COUPON_CENTS, COMPENSATION_APPROVAL_AUTO_MAX_CENTS,
            COMPENSATION_APPROVAL_SUPERVISOR_MAX_CENTS,
            // V637/V636：读侧 ≤0 一律回落默认（写 0 以为关闭其实没关），写侧拒绝。
            CS_MONEY_PLATFORM_EXEMPT_MAX_CENTS,
            INVENTORY_LOSS_SINGLE_THRESHOLD_CENTS, INVENTORY_LOSS_DAILY_THRESHOLD_CENTS,
            INVENTORY_LOSS_STRICT_SINGLE_THRESHOLD_CENTS,
            INVENTORY_LOSS_STRICT_DAILY_THRESHOLD_CENTS,
            INVENTORY_GAIN_AUTO_APPROVE_MAX_CENTS, INVENTORY_GAIN_AUTO_APPROVE_DAILY_MAX_CENTS,
            WAREHOUSE_INBOUND_AUTO_APPROVE_MAX_CENTS,
            WAREHOUSE_INBOUND_AUTO_APPROVE_DAILY_MAX_CENTS,
            APPROVAL_SELF_APPROVE_MAX_CENTS);

    /**
     * S12 扩面（2026-11-14 拍板，docs/PENDING_DECISIONS_R23_2026-11-14.md ⑧）：资金键<b>天花板</b>——
     * 手填值超天花板写侧 400、读侧 {@link #getPositiveLimit} 回落默认（存量行双保险）。
     * 与 {@link #FUND_POSITIVE_LIMIT_KEYS}（下限防线，防「0=不限制」）互补：这里防「上限被配成
     * 荒谬值」。常量单源在 {@link CommissionParamBounds}；按商户费率前缀形态
     * {@code merchant.withdraw.fee_bps.{merchantId}} 不在本 Map（前缀无法穷举），
     * 由 {@link #validateFundKeyValue} 的前缀分支单独挂同一天花板。
     */
    static final java.util.Map<String, Long> FUND_KEY_CEILINGS = java.util.Map.ofEntries(
            java.util.Map.entry(MERCHANT_WITHDRAW_FEE_BPS, (long) CommissionParamBounds.WITHDRAW_FEE_BPS_MAX),
            java.util.Map.entry(LINE_WITHDRAW_FEE_BPS, (long) CommissionParamBounds.WITHDRAW_FEE_BPS_MAX),
            java.util.Map.entry(BALANCE_REFUND_MAX_CENTS, (long) CommissionParamBounds.REFUND_LIMIT_CENTS_CEILING),
            java.util.Map.entry(BALANCE_REFUND_MIN_CENTS, (long) CommissionParamBounds.REFUND_LIMIT_CENTS_CEILING),
            java.util.Map.entry(CHECKOUT_PREAUTH_CENTS, (long) CommissionParamBounds.PREAUTH_CENTS_CEILING),
            // MA-389：百分数，>100 无意义（接收方拿不回超过订单毛额）
            java.util.Map.entry(PROFIT_SHARING_RECEIVER_MAX_PERCENT, 100L),
            // 2026-12-07：bps 上限 10000 = 100%，超了等于平台拿走全部，属荒谬值
            java.util.Map.entry(PLATFORM_COMMISSION_RATE_BPS, 10_000L),
            // C1：充值赠送比例上限 100%（充 100 最多送 100），超限拒绝保存；存量超限 V616 回落 0
            java.util.Map.entry(RECHARGE_BONUS_PERCENT, 100L),
            // C1：折扣比例 0=关闭、1-99 生效，>=100 拒绝保存（100% 折扣=白送，fail-closed）
            java.util.Map.entry(PRICING_CLEARANCE_DISCOUNT_PERCENT, 99L),
            java.util.Map.entry(PRICING_TIME_WINDOW_DISCOUNT_PERCENT, 99L),
            java.util.Map.entry(PRICING_CLEARANCE_STOCK_AGE_DAYS, 3650L),
            java.util.Map.entry(PRICING_TIME_WINDOW_START_HOUR, 23L),
            java.util.Map.entry(PRICING_TIME_WINDOW_END_HOUR, 23L),
            java.util.Map.entry(REFUND_SELF_RISK_MAX_RATIO_PERCENT, 100L),
            // 通道费估算费率：注释口径上界 1000bps，写侧同界
            java.util.Map.entry(FUND_CHANNEL_FEE_BPS, 1000L),
            java.util.Map.entry(SMS_DELIVERY_PROBE_FAIL_ALERT_PERCENT, 100L),
            // 第五轮路A天花板：折扣幅度 bps <10000；日折扣熔断/短信配额防手填荒谬值放大敞口
            java.util.Map.entry(PROMOTION_ALL_SCOPE_MAX_DISCOUNT_BPS, 9_999L),
            java.util.Map.entry(PROMOTION_DAILY_DISCOUNT_CAP_CENTS, 100_000_000L),
            java.util.Map.entry(SMS_GLOBAL_DAILY_LIMIT, 1_000_000L),
            java.util.Map.entry(SMS_IP_HOURLY_LIMIT, 10_000L),
            java.util.Map.entry(SMS_IP_DAILY_LIMIT, 100_000L),
            java.util.Map.entry(SMS_QUOTA_WARN_PERCENT, 100L),
            java.util.Map.entry(RECOGNITION_IMAGE_RETENTION_DAYS, 3650L),
            // 第六轮路A天花板：兜底延迟读侧另钳 30..60；间隔/条数防手填放大短信成本。
            java.util.Map.entry(MERCHANT_INCIDENT_SMS_FALLBACK_MINUTES, 1440L),
            java.util.Map.entry(MERCHANT_INCIDENT_SMS_INTERVAL_MINUTES, 10080L),
            java.util.Map.entry(MERCHANT_INCIDENT_SMS_MAX_PER_INCIDENT, 10L),
            java.util.Map.entry(MERCHANT_SLOW_MOVER_COVER_DAYS, 3650L),
            // 落码自审 B3 天花板（防手填多一个 0 放大敞口；均为宽松上限，超限须改代码评审）：
            java.util.Map.entry(CS_MONEY_SINGLE_LIMIT_CENTS, 1_000_000L),
            java.util.Map.entry(CS_MONEY_DAILY_LIMIT_CENTS, 10_000_000L),
            java.util.Map.entry(REFUND_SELF_MAX_HOURS, 8760L),
            java.util.Map.entry(REFUND_SELF_MAX_DAILY, 1000L),
            java.util.Map.entry(REFUND_SELF_RISK_WINDOW_DAYS, 3650L),
            java.util.Map.entry(REFUND_SELF_RISK_MAX_COUNT, 1000L),
            java.util.Map.entry(SETTLEMENT_ANOMALY_MAX_AMOUNT_CENTS, 10_000_000L),
            java.util.Map.entry(SETTLEMENT_ANOMALY_MAX_ITEMS, 1000L),
            java.util.Map.entry(DISPUTE_AUTO_WAIVE_HOURS, 8760L),
            java.util.Map.entry(DISPUTE_AUTO_WAIVE_MAX_PER_ROUND, 10_000L),
            java.util.Map.entry(DISPUTE_AUTO_WAIVE_PER_USER_MAX, 1000L),
            java.util.Map.entry(DISPUTE_AUTO_WAIVE_PER_USER_WINDOW_DAYS, 3650L),
            java.util.Map.entry(COMPENSATION_MISCHARGE_COUPON_CENTS, 10_000_000L),
            java.util.Map.entry(COMPENSATION_EXPIRED_ITEM_MULTIPLIER, 100L),
            java.util.Map.entry(COMPENSATION_EXPIRED_ITEM_CAP_CENTS, 10_000_000L),
            java.util.Map.entry(COMPENSATION_DISPUTE_OVERDUE_HOURS, 8760L),
            java.util.Map.entry(COMPENSATION_DISPUTE_OVERDUE_COUPON_CENTS, 10_000_000L),
            java.util.Map.entry(COMPENSATION_APPROVAL_AUTO_MAX_CENTS, 10_000_000L),
            java.util.Map.entry(COMPENSATION_APPROVAL_SUPERVISOR_MAX_CENTS, 10_000_000L),
            java.util.Map.entry(ACCOUNT_DELETE_NEWCOMER_COOLDOWN_DAYS, 3650L),
            // V637/V636 天花板（防手填多一个 0 放大免审/自批敞口；宽松上限，超限改代码评审）：
            java.util.Map.entry(CS_MONEY_PLATFORM_EXEMPT_MAX_CENTS, 100_000L),
            java.util.Map.entry(INVENTORY_LOSS_SINGLE_THRESHOLD_CENTS, 10_000_000L),
            java.util.Map.entry(INVENTORY_LOSS_DAILY_THRESHOLD_CENTS, 10_000_000L),
            java.util.Map.entry(INVENTORY_LOSS_STRICT_SINGLE_THRESHOLD_CENTS, 10_000_000L),
            java.util.Map.entry(INVENTORY_LOSS_STRICT_DAILY_THRESHOLD_CENTS, 10_000_000L),
            java.util.Map.entry(INVENTORY_GAIN_AUTO_APPROVE_MAX_CENTS, 1_000_000L),
            java.util.Map.entry(INVENTORY_GAIN_AUTO_APPROVE_DAILY_MAX_CENTS, 10_000_000L),
            java.util.Map.entry(WAREHOUSE_INBOUND_AUTO_APPROVE_MAX_CENTS, 1_000_000L),
            java.util.Map.entry(WAREHOUSE_INBOUND_AUTO_APPROVE_DAILY_MAX_CENTS, 10_000_000L),
            java.util.Map.entry(APPROVAL_SELF_APPROVE_MAX_CENTS, 10_000_000L));

    /**
     * MA-179：元单位资金键（元字符串，可带 ≤2 位小数）——不能进 {@link #FUND_GUARDED_KEYS}
     * （那边是 Long.parseLong 整数校验，"500.50" 会被 400）。写侧单独校验：形态
     * {@code ^\d+(\.\d{1,2})?$} 且换算分后不超天花板。读侧 {@code YuanFen.toCents} 已是
     * 唯一消费面（8c4e7981），超两位小数在写侧被拦后读侧不再抛。
     */
    static final java.util.Map<String, Long> FUND_YUAN_KEYS = java.util.Map.of(
            PLATFORM_FUND_PLAN_BUFFER_YUAN, 10_000_000L,   // 备付计划额，天花板 ¥100,000
            PLATFORM_FUND_RECON_TOLERANCE_YUAN, 1_000_000L); // 对账容差，天花板 ¥10,000

    /**
     * 「开关即资金动作」的非数值键：不能塞进 {@link #FUND_GUARDED_KEYS}——那个集合同时挂
     * {@link #validateFundKeyValue} 的**整数**校验，布尔值会被当场 400。
     *
     * <p>但它们同样必须**无视审计总开关留痕**：{@code ops.config.audit.enabled} 一旦被关掉
     * （dev 实测就是 false），非资金族键的写入既没有 {@code system_config_history} 也没有
     * {@code admin_audit_log} ⇒ 「谁把自动免单打开了」无从追。登记在这里的键走强制留痕（MA-068）。</p>
     */
    static final java.util.Set<String> AUDIT_FORCED_SWITCH_KEYS = java.util.Set.of(
            DISPUTE_AUTO_WAIVE_ENABLED, RISK_MAX_DISPUTES_PER_7_DAYS,
            // C1：关审计开关本身强制留痕、不可关——此前把 ops.config.audit.enabled 置 false
            // 的那一次写入因「新值已生效」零留痕，谁关的审计无从追。
            OPS_CONFIG_AUDIT_ENABLED,
            // C1：清仓/时段折扣总开关一开即全平台改价，同属危险开关。
            PRICING_CLEARANCE_ENABLED, PRICING_TIME_WINDOW_ENABLED,
            REFUND_SELF_PARTIAL_ENABLED, DISPUTE_AUTO_OPEN,
            // 第五轮路A：识别图清理一开即删证据对象，属危险开关（双人复核+删除确认）。
            // 全局停售刻意不在此集（紧急刹车须即时生效，见 SALES_GLOBAL_STOP 注释）。
            RECOGNITION_IMAGE_PURGE_ENABLED,
            // 落码自审 B1：双人复核开关本身入危险族——关闭它必须经另一人复核，
            // 单人改 false/拼错值不得全量直写（与 V620 种子描述对齐）。
            OPS_CONFIG_DUAL_REVIEW_ENABLED,
            // V606 误扣全额退开关：关掉即误扣不全退，属资金开关。
            COMPENSATION_MISCHARGE_FULL_REFUND);

    /**
     * 写侧必须做布尔形态校验的危险开关（落码自审 B1/B3）：拼错值读侧 getBoolean 按 false
     * 处理，对双人复核/自动免单等开关等于单人静默关闭守卫。只收录无空串三态语义的开关；
     * 带空串=未表态的键（如 tracing）不在此集，避免误伤存量三态。
     */
    static final java.util.Set<String> BOOLEAN_SWITCH_KEYS = java.util.Set.of(
            OPS_CONFIG_DUAL_REVIEW_ENABLED, OPS_CONFIG_AUDIT_ENABLED,
            DISPUTE_AUTO_WAIVE_ENABLED, DISPUTE_AUTO_OPEN, REFUND_SELF_PARTIAL_ENABLED,
            COMPENSATION_MISCHARGE_FULL_REFUND,
            PRICING_CLEARANCE_ENABLED, PRICING_TIME_WINDOW_ENABLED,
            SALES_GLOBAL_STOP, RECOGNITION_IMAGE_PURGE_ENABLED);

    /**
     * C1 已注册配置键白名单：本类全部 {@code public static final String} 键常量
     * + 历史迁移种子中未在本类声明的键（V562 核对清单）。任意新键名写入一律拒绝——
     * 拼错键名此前会静默落一行无人读的配置，运营以为改了其实没改；真要新增键先在
     * 此注册（代码评审）。存量已落库的未注册键仍可编辑/删除（grandfather，见
     * doUpsert），不因白名单锁死存量。
     * <p>橙项A：键常量判据收紧为「public static final + 值全串匹配小写蛇形点分」
     * （{@link #CONFIG_KEY_PATTERN}）。旧判据仅要求含 '.' 且不以 '.' 结尾，本类今后
     * 新增的 URL/描述/版本号等含点常量会被误纳为可写配置键；审计 action/掩码/
     * 前缀常量（以 '.' 结尾）同样被全串匹配排除。存量键常量均符合该形态。
     */
    static final java.util.regex.Pattern CONFIG_KEY_PATTERN =
            java.util.regex.Pattern.compile("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+");

    static final java.util.Set<String> REGISTERED_KEYS = buildRegisteredKeys();

    /** 值是否为配置键形态（全串小写蛇形点分）；URL/描述/版本串一律不是。 */
    static boolean isConfigKeyConstant(String value) {
        return value != null && CONFIG_KEY_PATTERN.matcher(value).matches();
    }

    private static java.util.Set<String> buildRegisteredKeys() {
        java.util.Set<String> keys = new java.util.HashSet<>(java.util.Set.of(
                // V562 种子键中未在本类声明者（2026-12-24 核对）
                "debt.block_open_on_pending", "device.rental.monthly_bill.enabled",
                "feebill.auto_generate.enabled", "feebill.site_rent.auto_generate.enabled",
                "line_route.chief_manager_ids", "merchant.overdue.lock_days",
                "merchant.wallet_arrears.alert_after_days", "merchant.wallet_arrears.lock_after_days",
                "ops.alert.escalation_sms_aliyun_template", "ops.alert.escalation_sms_webhook",
                "ops.log_retention.notify_months", "ops.log_retention.points_months",
                "ops.log_retention.temperature_days", "ops.log_retention.sms_code_days",
                "wechat.consumer.unpaid_template",
                "wechat.official.unpaid_template"));
        for (java.lang.reflect.Field f : SystemConfigService.class.getFields()) {
            if (f.getType() == String.class
                    && java.lang.reflect.Modifier.isStatic(f.getModifiers())
                    && java.lang.reflect.Modifier.isFinal(f.getModifiers())) {
                try {
                    String v = (String) f.get(null);
                    if (isConfigKeyConstant(v)) {
                        keys.add(v);
                    }
                } catch (IllegalAccessException ignored) {
                    // public 常量不会不可达；跳过即可
                }
            }
        }
        return java.util.Set.copyOf(keys);
    }

    /** 是否已注册键（含按商户费率前缀形态 merchant.withdraw.fee_bps.{merchantId}）。 */
    static boolean isRegisteredKey(String key) {
        return key != null && (REGISTERED_KEYS.contains(key)
                || (key.startsWith(MERCHANT_WITHDRAW_FEE_BPS_PREFIX)
                    && key.substring(MERCHANT_WITHDRAW_FEE_BPS_PREFIX.length()).matches("[A-Za-z0-9_-]{1,64}")));
    }

    /**
     * 告警目的地键：改 webhook/收件人/值班表/超管号/升级开关可静默或重定向资金告警，
     * 与资金键同等危险（双人复核 + 删除确认）。
     */
    static final java.util.Set<String> ALERT_DESTINATION_KEYS = java.util.Set.of(
            OPS_ALERT_FEISHU_WEBHOOK, OPS_ALERT_FEISHU_SIGN_SECRET, OPS_ALERT_DINGTALK_WEBHOOK,
            OPS_ALERT_WECOM_WEBHOOK, OPS_ALERT_WEBHOOK, DISPUTE_SLA_WEBHOOK,
            OPS_ALERT_ESCALATION_ENABLED, OPS_ALERT_ESCALATION_TYPES, OPS_ALERT_ONCALL_ROSTER,
            OPS_ALERT_SUPER_ADMIN_PHONE, OPS_ALERT_ESCALATION_PHONE_WEBHOOK,
            "ops.alert.escalation_sms_webhook", OPS_ALERT_RULE_GROUPS_JSON,
            OPS_EXCEPTION_ALERT_ENABLED,
            OPS_ALERT_EMAIL_ENABLED, OPS_ALERT_EMAIL_SMTP_HOST, OPS_ALERT_EMAIL_SMTP_PORT,
            OPS_ALERT_EMAIL_USERNAME, OPS_ALERT_EMAIL_PASSWORD, OPS_ALERT_EMAIL_TO);

    /** 危险键：删除需显式确认、预览标注影响（资金守卫族 + 强制审计开关 + 元单位资金键 + 告警目的地）。 */
    static boolean isDangerousKey(String key) {
        return key != null && (FUND_GUARDED_KEYS.contains(key)
                || AUDIT_FORCED_SWITCH_KEYS.contains(key)
                || FUND_YUAN_KEYS.containsKey(key)
                || ALERT_DESTINATION_KEYS.contains(key)
                || key.startsWith(MERCHANT_WITHDRAW_FEE_BPS_PREFIX));
    }

    /**
     * 写侧是否须走 {@link #validateFundKeyValue}。落码自审 B2：元单位键不在
     * {@link #FUND_GUARDED_KEYS}（整数校验会误杀小数），此前调用点只判守卫族+前缀，
     * 元键分支永不触发（死代码）；所有调用点统一走本判据，元键校验才真生效。
     */
    static boolean requiresFundValidation(String key) {
        return key != null && (FUND_GUARDED_KEYS.contains(key)
                || FUND_YUAN_KEYS.containsKey(key)
                || key.startsWith(MERCHANT_WITHDRAW_FEE_BPS_PREFIX));
    }

    /**
     * 资金键值校验：非负整数且不超 int（读取侧 getInt 的硬约束）；S12 扩面追加<b>天花板</b>校验
     * （{@link #FUND_KEY_CEILINGS} + 按商户费率前缀形态）。违规抛 400。
     */
    private static void validateFundKeyValue(String key, String value) {
        if (FUND_YUAN_KEYS.containsKey(key)) {
            // MA-179：元单位键（可 ≤2 位小数）单独校验，不落整数分支
            String v = value == null ? "" : value.trim();
            if (!v.matches("\\d+(\\.\\d{1,2})?")) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "资金配置 " + key + " 必须是元（可带 ≤2 位小数），当前值非法：" + value);
            }
            long cents = com.aicabinet.trade.util.YuanFen.toCents(new java.math.BigDecimal(v));
            long ceiling = FUND_YUAN_KEYS.get(key);
            if (cents < 0 || cents > ceiling) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "资金配置 " + key + " 超出允许范围（0~" + ceiling + " 分 = ¥"
                                + ceiling / 100 + "）：" + value);
            }
            return;
        }
        long parsed;
        try {
            parsed = Long.parseLong(value == null ? "" : value.trim());
        } catch (NumberFormatException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "资金阈值配置 " + key + " 必须是整数（分），当前值非法：" + value);
        }
        if (parsed < 0 || parsed > Integer.MAX_VALUE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "资金阈值配置 " + key + " 超出允许范围（0~" + Integer.MAX_VALUE + "，0=不限制）");
        }
        if (parsed == 0 && BALANCE_REFUND_MIN_CENTS.equals(key)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "退款下限配置 " + key + " 必须大于 0");
        }
        if (parsed == 0 && FUND_POSITIVE_LIMIT_KEYS.contains(key)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "资金上限配置 " + key + " 不允许 0（DC-6：上限必须存在，不允许关闭）。"
                            + "如需放宽请配置一个足够大的正数");
        }
        Long ceiling = FUND_KEY_CEILINGS.get(key);
        if (ceiling == null && key.startsWith(MERCHANT_WITHDRAW_FEE_BPS_PREFIX)) {
            ceiling = (long) CommissionParamBounds.WITHDRAW_FEE_BPS_MAX;
        }
        if (ceiling != null && parsed > ceiling) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "资金配置 " + key + " 超出天花板 " + ceiling + "（S12 扩面 2026-11-14 拍板："
                            + "防手填荒谬值；如确需更高上限先改代码评审，勿在线上直填）");
        }
    }

    /** 签到距离必须是 0~天花板的整数米（0=关闭校验）；负数/非数值/荒谬大值写侧拒绝。 */
    static void validateCheckInMaxDistance(String value) {
        int parsed;
        try {
            parsed = Integer.parseInt(value == null ? "" : value.trim());
        } catch (NumberFormatException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "签到最大距离必须是整数米（0 表示关闭距离校验，默认 "
                            + CHECK_IN_MAX_DISTANCE_DEFAULT_M + "）");
        }
        if (parsed < 0 || parsed > CHECK_IN_MAX_DISTANCE_CEILING_M) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "签到最大距离超出允许范围 0~" + CHECK_IN_MAX_DISTANCE_CEILING_M
                            + " 米：" + value);
        }
    }

    /** 纠纷自动拉黑阈值必须是正整数；0/负数会在读取侧回落，写侧直接拒绝。 */
    private static void validateRiskMaxDisputes(String value) {
        try {
            if (Integer.parseInt(value == null ? "" : value.trim()) <= 0) {
                throw new NumberFormatException();
            }
        } catch (NumberFormatException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "风控纠纷阈值必须是大于 0 的整数");
        }
    }

    /** 配置审计的 {@code admin_audit_log.target_type} 取值（运营台审计页据此过滤）。 */
    public static final String CONFIG_AUDIT_TARGET_TYPE = "system_config";
    public static final String CONFIG_ACTION_UPSERT = "CONFIG_UPSERT";
    public static final String CONFIG_ACTION_DELETE = "CONFIG_DELETE";
    /**
     * 无鉴权上下文（定时任务 / 内部调用）的操作人。
     * 与 V221 预置的「系统」账号一致，也是 {@code BalanceRefundService.AUTO_REVIEWER_ID} 的取值。
     */
    public static final long SYSTEM_OPERATOR_ID = 0L;

    private final SystemConfigMapper repository;
    private final SystemConfigHistoryMapper historyRepository;
    private final AdminAuditService auditService;
    private final SecurityProperties securityProperties;
    private final AlipayProperties alipayProperties;
    private final AlipayMiniProperties alipayMiniProperties;
    private final WeChatPayProperties weChatPayProperties;
    private final PayScoreProperties payScoreProperties;
    private final WeChatWebProperties weChatWebProperties;
    private final WeChatMiniAppProperties weChatMiniAppProperties;
    private final QrProperties qrProperties;
    private final MerchantDailyReportProperties merchantDailyReportProperties;
    private final DistributedLockService distributedLockService;
    private final SystemConfigService self;
    /**
     * V620 路B 双人复核单 Mapper：setter 注入以免改动既有构造器（存量单测手工构造）。
     * 生产由 Spring 注入；为 null 时（纯单测）危险键走旧直写路径——上线前须确认注入在位。
     */
    private SystemConfigChangeRequestMapper changeRequestRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setChangeRequestRepository(SystemConfigChangeRequestMapper changeRequestRepository) {
        this.changeRequestRepository = changeRequestRepository;
    }

    /**
     * 第五轮路A 全局停售跃变钩子（公告草稿+审计）：setter 注入避免构造器循环
     * （GlobalSalesStopService 构造依赖本服务）。为 null 时（纯单测）开关仍生效、
     * 仅不生成公告草稿——生产由 Spring 注入，上线前须确认在位。
     */
    private GlobalSalesStopService globalSalesStopService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setGlobalSalesStopService(@Lazy GlobalSalesStopService globalSalesStopService) {
        this.globalSalesStopService = globalSalesStopService;
    }

    /** 布尔开关写侧校验：拼错值（如 ture）读侧 getBoolean 会按 false 处理，刹车假生效比不生效更危险。 */
    private static void validateBooleanSwitch(String key, String value) {
        String v = value == null ? "" : value.trim().toLowerCase(java.util.Locale.ROOT);
        if (!v.equals("true") && !v.equals("false") && !v.equals("1") && !v.equals("0")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "开关配置 " + key + " 必须是 true/false，当前值非法：" + value);
        }
    }

    private static boolean parseBooleanSwitch(String value) {
        String v = value == null ? "" : value.trim();
        return "true".equalsIgnoreCase(v) || "1".equals(v);
    }

    /**
     * P3-7：配置读缓存（进程内 TTL）。
     * <p>配置是结算 / 计价链路的极热读（每单结算读 ≥7 次，见 {@code MerchantSkuPricingService#loadPromoPolicy}），
     * 但写极稀（运营改配置）。用 30s TTL 兜底 + 写时精准失效：</p>
     * <ul>
     *   <li>TTL 防「新增键未预热」的陈旧空值（缺失键也缓存为 null 哨兵）；</li>
     *   <li>失效保证 admin 改值后最差 30s 内对全实例可见——配置不需要强一致。</li>
     * </ul>
     * <p>不引入 Spring Cache 依赖：本类单测是纯 Mockito 构造，手写缓存更轻、更易断言命中。</p>
     */
    private static final long CONFIG_CACHE_TTL_MS = 30_000L;
    private final Map<String, ConfigCacheEntry> configCache = new ConcurrentHashMap<>();

    /** 缓存项：value 允许为 null（表示「库里没有该键」），用 expireAt 判存活。 */
    private record ConfigCacheEntry(String value, long expireAt) {
        boolean alive(long now) {
            return now < expireAt;
        }
    }

    public SystemConfigService(SystemConfigMapper repository,
                               SystemConfigHistoryMapper historyRepository,
                               AdminAuditService auditService,
                               SecurityProperties securityProperties,
                               AlipayProperties alipayProperties,
                               AlipayMiniProperties alipayMiniProperties,
                               WeChatPayProperties weChatPayProperties,
                               PayScoreProperties payScoreProperties,
                               WeChatWebProperties weChatWebProperties,
                               WeChatMiniAppProperties weChatMiniAppProperties,
                               QrProperties qrProperties,
                               // MA-377：商户每日经营日报模板 id 随 public config 下发
                               MerchantDailyReportProperties merchantDailyReportProperties,
                               DistributedLockService distributedLockService,
                               @Lazy SystemConfigService self) {
        this.repository = repository;
        this.historyRepository = historyRepository;
        this.auditService = auditService;
        this.securityProperties = securityProperties;
        this.alipayProperties = alipayProperties;
        this.alipayMiniProperties = alipayMiniProperties;
        this.weChatPayProperties = weChatPayProperties;
        this.payScoreProperties = payScoreProperties;
        this.weChatWebProperties = weChatWebProperties;
        this.weChatMiniAppProperties = weChatMiniAppProperties;
        this.qrProperties = qrProperties;
        this.merchantDailyReportProperties = merchantDailyReportProperties;
        this.distributedLockService = distributedLockService;
        this.self = self;
    }

    @Transactional(readOnly = true)
    public String getValue(String key, String defaultValue) {
        String v = loadConfigCached(key);
        if (v == null || v.isBlank()) {
            return defaultValue;
        }
        return v;
    }

    /**
     * P3-7：带进程内 TTL 缓存的底层读。所有 {@code getXxx} 都经此汇聚，
     * 命中缓存即不碰 DB——把「每单 N 次查库」压到首读一次、余下走内存。
     */
    private String loadConfigCached(String key) {
        long now = System.currentTimeMillis();
        ConfigCacheEntry hit = configCache.get(key);
        if (hit != null && hit.alive(now)) {
            return hit.value;
        }
        String v = repository.findById(key)
                .map(SystemConfig::getConfigValue)
                .orElse(null);
        configCache.put(key, new ConfigCacheEntry(v, now + CONFIG_CACHE_TTL_MS));
        return v;
    }

    @Transactional(readOnly = true)
    public int getInt(String key, int defaultValue) {
        String raw = self.getValue(key, null);
        if (raw == null || raw.isBlank()) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    /**
     * DC-6（2026-10-19 拍板）：资金<b>上限型</b>键的读取口径——fail-safe。
     *
     * <p>与 {@link #getInt} 的差别：配置值 ≤0（旧口径「0=不限制」，或历史遗留脏数据）时
     * <b>回落默认上限</b>并 WARN，而不是放开限制。上限必须存在；确需调整就配一个足够大的正数
     *（写侧 {@link #FUND_POSITIVE_LIMIT_KEYS} 已直接拒绝 0 值，读侧回落是对存量行的双保险）。</p>
     *
     * <p>S12 扩面（2026-11-14 拍板）追加<b>天花板</b>分支：配置值超过
     * {@link #FUND_KEY_CEILINGS} 的键上界时同样回落默认并 WARN——写侧 400 只拦新写入，
     * 存量行的荒谬值由这里兜底（fail-safe 语义与 DC-6 一致：宁可回落也不放大资金乘数）。</p>
     */
    @Transactional(readOnly = true)
    public int getPositiveLimit(String key, int fallbackDefault) {
        int value = getInt(key, fallbackDefault);
        if (value <= 0) {
            log.warn("CONFIG limit key {} has non-positive value {}; falling back to default {} "
                    + "(DC-6: upper-limit keys cannot disable the limit)", key, value, fallbackDefault);
            return fallbackDefault;
        }
        Long ceiling = FUND_KEY_CEILINGS.get(key);
        if (ceiling != null && value > ceiling) {
            log.warn("CONFIG limit key {} has value {} above ceiling {}; falling back to default {} "
                    + "(S12: hand-entered ceiling breach; write side already rejects, "
                    + "this guards legacy rows)", key, value, ceiling, fallbackDefault);
            return fallbackDefault;
        }
        return value;
    }

    /**
     * C1：充值赠送比例读侧夹取 [0,100]——写侧已拒绝超限、V616 已回落存量超限值，
     * 这里再兜一层直改 DB 的脏值：超限/负数一律按 0（不赠送，fail-closed），不夹到 100。
     */
    @Transactional(readOnly = true)
    public int getRechargeBonusPercent() {
        int value = getInt(RECHARGE_BONUS_PERCENT, 0);
        if (value < 0 || value > 100) {
            log.warn("CONFIG {} has out-of-range value {}; treating as 0 (C1 guard)",
                    RECHARGE_BONUS_PERCENT, value);
            return 0;
        }
        return value;
    }

    @Transactional(readOnly = true)
    public int getBalanceRefundMinCents() {
        int maxCents = getPositiveLimit(BALANCE_REFUND_MAX_CENTS, 500_000);
        int minCents = getInt(BALANCE_REFUND_MIN_CENTS, 100);
        if (minCents <= 0 || minCents > maxCents) {
            log.warn("CONFIG {} has invalid minimum {} (max={}); falling back to {}",
                    BALANCE_REFUND_MIN_CENTS, minCents, maxCents, Math.min(100, maxCents));
            return Math.min(100, maxCents);
        }
        return minCents;
    }

    @Transactional(readOnly = true)
    public boolean getBoolean(String key, boolean defaultValue) {
        String raw = self.getValue(key, null);
        if (raw == null || raw.isBlank()) {
            return defaultValue;
        }
        return "true".equalsIgnoreCase(raw.trim()) || "1".equals(raw.trim());
    }

    @Transactional(readOnly = true)
    public double getDouble(String key, double defaultValue) {
        String raw = self.getValue(key, null);
        if (raw == null || raw.isBlank()) {
            return defaultValue;
        }
        try {
            return Double.parseDouble(raw.trim());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    @Transactional(readOnly = true)
    public Map<String, String> consumerPublicConfig() {
        Map<String, String> map = new LinkedHashMap<>();
        // 2026-10-27 用户拍板：客服电话不写死——未配置=不下发，前端整组不渲染（fail-closed 同商户端）
        map.put("servicePhone", self.getValue(CONSUMER_SERVICE_PHONE, "").trim());
        map.put("supportEmail", self.getValue(OPS_SUPPORT_EMAIL, "").trim());
        boolean wechatSubscribeOk = weChatMiniAppProperties.isConfigured()
                && weChatMiniAppProperties.resolveConsumerTemplateId() != null
                && !weChatMiniAppProperties.resolveConsumerTemplateId().isBlank();
        map.put("wechatSubscribeEnabled", String.valueOf(wechatSubscribeOk));
        map.put("wechatSubscribeTemplateId",
                wechatSubscribeOk ? weChatMiniAppProperties.resolveConsumerTemplateId() : "");
        map.put("mockEnabled", String.valueOf(securityProperties.mockEnabled()));
        // 第五轮路A：全局停售仅由后端闸判定（建会话/开门 503 + 原因文案）；C 端零消费方，
        // 不下发死键（check:feature-flags R6：下发却无人读＝白送字段）。前端要提前展示横幅时连同消费方一起加。
        // S12/DC-6：上限型资金键的下发必须与判定侧同源。成因：此前两处用裸 getInt，
        // 存量荒谬值（超天花板）与非正值（旧口径「0=不限制」）会原样下发给客户端，
        // 而判定侧走 getPositiveLimit 已回落默认 ⇒ 展示值与真实上限分叉（复核轻项 3）。
        map.put("rechargeMaxCents",
                String.valueOf(self.getPositiveLimit(RECHARGE_MAX_CENTS, 500_000)));
        map.put("balanceRefundMaxCents",
                String.valueOf(self.getPositiveLimit(BALANCE_REFUND_MAX_CENTS, 500_000)));
        map.put("balanceRefundMinCents", String.valueOf(self.getBalanceRefundMinCents()));
        // 小程序支付必须同时满足主应用证书配置与小程序应用开关；主应用配置只代表 OAuth/提现可用，
        // 不能据此向用户展示小程序充值入口。
        boolean alipayMiniLive = alipayProperties.isConfigured() && alipayMiniProperties.isConfigured();
        boolean alipayOk = alipayMiniLive
                || (securityProperties.mockEnabled() && alipayProperties.enabled());
        map.put("alipayRechargeEnabled", String.valueOf(alipayOk));
        // 微信: 已完整配置走 live; 未配置但开启 mock 时允许微信模拟预下单+确认
        boolean wechatOk = weChatPayProperties.isConfigured() || securityProperties.mockEnabled();
        map.put("wechatRechargeEnabled", String.valueOf(wechatOk));
        map.put("wechatPayLive", String.valueOf(weChatPayProperties.isConfigured()));
        map.put("alipayPayLive", String.valueOf(alipayMiniLive));
        // A1：支付宝授权登录可用性与小程序支付分开下发——证书未配时 oauth 必 503，
        // 登录页据此直接展开手机号验证码降级路径，新用户不撞死胡同。
        // mock 环境 oauth 走 mock 建档，同样算可用。
        map.put("alipayAuthLive",
                String.valueOf(alipayProperties.isConfigured() || securityProperties.mockEnabled()));
        // 支付分开门: 显式开启或 mock 时前端展示一键开通
        map.put("payScoreSignEnabled",
                String.valueOf(payScoreProperties.enabled() || securityProperties.mockEnabled()));
        // refund.default_policy 是设备级退款策略（RefundPolicyService 后端自用），不对 C 端下发
        map.put("paymentModeHint", securityProperties.mockEnabled()
                ? "模拟支付(无真实进件), 充值可一键到账, 订单退款退回余额"
                : "真实/沙箱支付");
        // H5 微信网页授权：已配置公众号密钥时下发真实 OAuth 跳转 URL；dev mock 下前端直连 wx-h5-login
        boolean webOauthConfigured = weChatWebProperties.isConfigured();
        boolean webOauthOk = webOauthConfigured
                || (securityProperties.mockEnabled() && weChatWebProperties.enabled());
        map.put("wechatH5OauthEnabled", String.valueOf(webOauthOk));
        if (webOauthConfigured) {
            map.put("wechatH5OauthUrl", buildWechatH5OauthUrl());
        }
        map.put("preauthCents", self.getValue(CHECKOUT_PREAUTH_CENTS,
                String.valueOf(com.aicabinet.common.constants.CabinetConstants.MIN_BALANCE_CENTS)));
        // 扩展功能域开关：关闭时客户端不显示对应入口（默认关 = 与接入前完全一致）
        map.put("orderSearchEnabled",
                String.valueOf(self.getBoolean(CONSUMER_ORDER_SEARCH_ENABLED, false)));
        map.put("couponEntryEnabled",
                String.valueOf(self.getBoolean(CONSUMER_COUPON_ENTRY_ENABLED, false)));
        map.put("productDetailEnabled",
                String.valueOf(self.getBoolean(CONSUMER_PRODUCT_DETAIL_ENABLED, false)));
        // 结算页主动选择支付方式（F6）：默认关 ⇒ 「去支付」直接补缴，与接入前一致
        map.put("payChannelSelectEnabled",
                String.valueOf(self.getBoolean(CONSUMER_PAY_CHANNEL_SELECT_ENABLED, false)));
        // 首页推广位（S1）：默认关 ⇒ 渲染分支与接入前一致
        map.put("adBannerEnabled",
                String.valueOf(self.getBoolean(CONSUMER_AD_BANNER_ENABLED, false)));
        // 首页推广位「腾讯流量主广告」来源：开关 + 广告单元 ID（空串 ⇒ 前端不渲染，fail-closed）
        map.put("wxAdEnabled", String.valueOf(self.getBoolean(CONSUMER_WX_AD_ENABLED, false)));
        map.put("wxAdUnitId", self.getValue(CONSUMER_WX_AD_UNIT_ID, "").trim());
        return map;
    }

    /**
     * 商户端配置下发（对称于 {@link #consumerPublicConfig()}）。
     * <p>只下发**非敏感的 UI 开关与公开业务参数**（无凭据）；商户端请求本身带鉴权，
     * 但该端点与 C 端配置同样放在匿名 {@code /api/v2/public/**} 下以便首屏取用。</p>
     */
    @Transactional(readOnly = true)
    public Map<String, String> merchantPublicConfig() {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("chartsEnabled",
                String.valueOf(self.getBoolean(MERCHANT_CHARTS_ENABLED, false)));
        String merchantWithdrawMin = nonNegativeIntConfig(MERCHANT_WITHDRAW_MIN_CENTS);
        if (merchantWithdrawMin != null) {
            map.put("merchantWithdrawMinCents", merchantWithdrawMin);
        }
        String lineWithdrawMin = nonNegativeIntConfig(LINE_WITHDRAW_MIN_CENTS);
        if (lineWithdrawMin != null) {
            map.put("lineWithdrawMinCents", lineWithdrawMin);
        }
        // 第四轮 B13：提现手续费预览参数（固定分/万分比/封顶分）。
        // 只在固定费与万分比都在 sys_config 显式配置时才整组下发：任一缺失时后端会回落
        // properties 默认，下发半组会让前端算出错误预览；缺失即不下发，前端不展示预览。
        // 封顶无 properties 回落（默认 0=不封顶），缺失按 0 下发。个别商户覆盖费率不在此列，
        // 前端预览文案须标预估。
        putWithdrawFeeParams(map, "merchant", MERCHANT_WITHDRAW_FEE_CENTS,
                MERCHANT_WITHDRAW_FEE_BPS, MERCHANT_WITHDRAW_FEE_CAP_CENTS);
        putWithdrawFeeParams(map, "line", LINE_WITHDRAW_FEE_CENTS,
                LINE_WITHDRAW_FEE_BPS, LINE_WITHDRAW_FEE_CAP_CENTS);
        // CB-018④：商户端客服触点（「我的」页帮助与客服入口；空串 ⇒ 前端不渲染该入口，fail-closed）
        map.put("servicePhone", self.getValue(MERCHANT_SERVICE_PHONE, "").trim());
        map.put("supportEmail", self.getValue(OPS_SUPPORT_EMAIL, "").trim());
        String merchantTmpl = weChatMiniAppProperties.subscribeTemplateId();
        boolean tmplOk = merchantTmpl != null && !merchantTmpl.isBlank();
        map.put("wechatSubscribeEnabled",
                String.valueOf(weChatMiniAppProperties.subscribeConfigured()));
        map.put("wechatSubscribeTemplateId", tmplOk ? merchantTmpl.trim() : "");
        // MA-377：日报模板 id 也下发——商户端「开启提醒」要一次性请求多个模板
        // （微信单次最多 3 个），少了这个 id 商户就永远授不了日报的权，页面却显示「已开启」。
        String dailyReportTmpl = merchantDailyReportProperties.configured()
                ? merchantDailyReportProperties.resolveTemplateId() : "";
        map.put("wechatDailyReportTemplateId", dailyReportTmpl);
        return map;
    }

    private void putWithdrawFeeParams(Map<String, String> map, String prefix,
                                      String flatKey, String bpsKey, String capKey) {
        String flat = nonNegativeIntConfig(flatKey);
        String bps = nonNegativeIntConfig(bpsKey);
        if (flat == null || bps == null) {
            return;
        }
        String cap = nonNegativeIntConfig(capKey);
        map.put(prefix + "WithdrawFeeCents", flat);
        map.put(prefix + "WithdrawFeeBps", bps);
        map.put(prefix + "WithdrawFeeCapCents", cap == null ? "0" : cap);
    }

    private String nonNegativeIntConfig(String key) {
        String raw = self.getValue(key, null);
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            long value = Long.parseLong(raw.trim());
            return value >= 0 && value <= Integer.MAX_VALUE ? String.valueOf(value) : null;
        } catch (NumberFormatException ignored) {
            // 非法存量值不在公开面伪造默认；前端交给后端权威判定。
            return null;
        }
    }

    /** 运营后台品牌（登录页无需鉴权）。 */
    @Transactional(readOnly = true)
    public OpsBrandDto opsBrandPublic() {
        String title = self.getValue(OPS_BRAND_TITLE, "AI开门柜");
        String subtitle = self.getValue(OPS_BRAND_SUBTITLE, "运营管理系统");
        String sidebar = self.getValue(OPS_BRAND_SIDEBAR_TITLE, title + "运营");
        String logoUrl = self.getValue(OPS_BRAND_LOGO_URL, "");
        return new OpsBrandDto(title, subtitle, sidebar, logoUrl == null ? "" : logoUrl);
    }

    private String buildWechatH5OauthUrl() {
        String redirect = qrProperties.normalizedConsumerH5Base();
        try {
            return "https://open.weixin.qq.com/connect/oauth2/authorize"
                    + "?appid=" + java.net.URLEncoder.encode(weChatWebProperties.appId(),
                            java.nio.charset.StandardCharsets.UTF_8)
                    + "&redirect_uri=" + java.net.URLEncoder.encode(redirect,
                            java.nio.charset.StandardCharsets.UTF_8)
                    + "&response_type=code&scope=snsapi_base&state=wechat#wechat_redirect";
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * 2026-12-09 复审 #3：只读路径不写库。原 {@code ensureDefaults()} 已由 V562 迁移承接并删除，
     * 避免再次把 {@code platform.commission.rate_bps} 默认 1000 静默写库——该键缺失时
     * {@code RevenueSplitService.resolvePlatformRateBps} 回落商户列 {@code merchant.platform_rate_bps}。
     *
     * <p>默认值落库只应发生在写入口或迁移里；未配置即返回 {@code 哨兵 < 0}。
     */
    @Transactional(readOnly = true)
    public List<SystemConfigDto> listAll() {
        List<SystemConfigDto> out = new ArrayList<>();
        for (SystemConfig config : repository.findAll()) {
            out.add(toDto(config));
        }
        out.sort(Comparator.comparing(SystemConfigDto::configKey));
        return out;
    }

    @Transactional
    public SystemConfigDto upsert(UpsertSystemConfigRequest request) {
        return self.upsert(request.configKey(), request.configValue(), request.description(), null);
    }

    /** 带操作人的重载：运营台写入走这条，审计/版本记录里才有「谁改的」。 */
    @Transactional
    public SystemConfigDto upsert(UpsertSystemConfigRequest request, Long operatorId) {
        return self.upsert(request.configKey(), request.configValue(), request.description(), operatorId);
    }

    @Transactional
    public SystemConfigDto upsert(String key, String value, String description) {
        return self.upsert(key, value, description, null);
    }

    @Transactional
    public SystemConfigDto upsert(String key, String value, String description, Long operatorId) {
        return runWithConfigLock(key,
                () -> doUpsert(key, value, description, operatorId, false, null, false));
    }

    /**
     * V620 路B：双人复核批准后生效入口（仅 SystemConfigChangeReviewService 调用）。
     * approved=true 跳过复核拦截，其余校验/留痕与普通 upsert 完全同源。
     */
    @Transactional
    public SystemConfigDto applyApprovedChange(String key, String value, String description,
                                               Long approverId) {
        return runWithConfigLock(key,
                () -> doUpsert(key, value, description, approverId, true, null, false));
    }

    /**
     * 双人复核批准生效（验旧值版，落码自审 B 路 P1）：在同键锁内、落库前核对当前值仍等于
     * 申请时的 oldValue；期间已被他人改过 ⇒ 409 陈旧批准拒绝覆盖新配置，复核单因同事务
     * 回滚仍为 PENDING，须驳回后按新旧值重提。
     */
    @Transactional
    public SystemConfigDto applyApprovedChange(String key, String value, String description,
                                               Long approverId, String expectedOldValue) {
        return runWithConfigLock(key,
                () -> doUpsert(key, value, description, approverId, true, expectedOldValue, true));
    }

    /** 双人复核批准删除（验旧值版）：锁内核对当前值仍等于申请时 oldValue 才删。 */
    @Transactional
    public void applyApprovedDelete(String key, Long approverId, String expectedOldValue) {
        runWithConfigLock(key, () -> {
            SystemConfig existing = repository.findByIdForUpdate(key)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT,
                            "危险配置 " + key + " 已不存在，复核单已陈旧，请驳回后重新提交"));
            if (!java.util.Objects.equals(expectedOldValue, existing.getConfigValue())) {
                throw staleChangeRequest(key);
            }
            deleteExistingLocked(key, existing, approverId);
            return null;
        });
    }

    private static ResponseStatusException staleChangeRequest(String key) {
        return new ResponseStatusException(HttpStatus.CONFLICT,
                "危险配置 " + key + " 当前值已不同于复核单申请时的旧值，"
                        + "陈旧批准不得覆盖新配置，请驳回该单后重新提交");
    }

    /** 双人复核单时效：超期未审结的批准一律拒绝（须重新提交），防陈旧意图隔月生效。 */
    public static final java.time.Duration CHANGE_REQUEST_TTL = java.time.Duration.ofHours(72);

    static boolean isChangeRequestExpired(SystemConfigChangeRequest req, Instant now) {
        return req.getCreatedAt() == null
                || !req.getCreatedAt().plus(CHANGE_REQUEST_TTL).isAfter(now);
    }

    /**
     * 双人复核总开关读侧（fail-closed）：缺行/空串默认开；只有显式 false/0 才关；
     * 拼错值（如 ture）按开处理——存量脏值不得等同于单人关闭守卫（落码自审 B1）。
     */
    boolean dualReviewEnabled() {
        String raw = getValue(OPS_CONFIG_DUAL_REVIEW_ENABLED, null);
        if (raw == null || raw.isBlank()) {
            return true;
        }
        String v = raw.trim().toLowerCase(java.util.Locale.ROOT);
        return !v.equals(FALSE) && !v.equals("0");
    }

    /** 危险键 + 真人操作 + 复核开启 + Mapper 在位 ⇒ 必须走待复核（系统账号/内部任务不拦）。 */
    boolean requiresDualReview(String key, Long operatorId) {
        return requiresDualReview(key, operatorId, null);
    }

    /**
     * 带新值的复核判据：把双人复核开关本身写成关闭态（false/0）恒须复核——即使当前已关
     * 或存量值拼错（读侧按开），把关闭正式落库也必须有第二人批准，单人不可关闭（B1）。
     */
    boolean requiresDualReview(String key, Long operatorId, String incomingValue) {
        if (changeRequestRepository == null
                || operatorId == null || operatorId <= SYSTEM_OPERATOR_ID
                || !isDangerousKey(key)) {
            return false;
        }
        if (OPS_CONFIG_DUAL_REVIEW_ENABLED.equals(key) && incomingValue != null
                && !parseBooleanSwitch(incomingValue)) {
            return true;
        }
        return dualReviewEnabled();
    }

    /**
     * 落待复核单（独立事务）：随后调用方抛 409 回滚外层写事务，待审单不能被连带回滚。
     * 预览快照存脱敏文本；old/new 存原值供批准生效，展示侧脱敏。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public long createChangeRequest(String key, String action, String oldValue, String newValue,
                                    String description, String reason, Long requesterId) {
        // 去重（落码自审 B 路 P1）：同键同动作至多一张未审结单（PENDING 或
        // BREAK_GLASS_PENDING，DB 部分唯一索引兜底）。同申请人同旧/新值的重复提交
        // 幂等返回已有单号；意图不同则 409 指向已有单（破窗单须等生效/撤回/过期，
        // 普通单须先审结/驳回），禁止多张待审单互相覆盖生效顺序。超期单先置 EXPIRED。
        Instant now = Instant.now();
        java.util.Optional<SystemConfigChangeRequest> pending =
                changeRequestRepository.findPendingByKeyAction(key, action);
        if (pending.isPresent()) {
            SystemConfigChangeRequest existingReq = pending.get();
            boolean breakGlassPending = "BREAK_GLASS_PENDING".equals(existingReq.getStatus());
            if (isChangeRequestExpired(existingReq, now)) {
                if (breakGlassPending) {
                    changeRequestRepository.expireBreakGlassPending(
                            existingReq.getRequestId(), now);
                } else {
                    changeRequestRepository.expirePending(existingReq.getRequestId(), now);
                }
            } else if (java.util.Objects.equals(existingReq.getRequesterId(), requesterId)
                    && java.util.Objects.equals(existingReq.getOldValue(), oldValue)
                    && java.util.Objects.equals(existingReq.getNewValue(), newValue)) {
                return existingReq.getRequestId();
            } else if (breakGlassPending) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "危险配置 " + key + " 已有破窗待生效单（requestId="
                                + existingReq.getRequestId() + "，预计 "
                                + existingReq.getEffectiveAt()
                                + " 生效），须等其生效、由申请人撤回或过期后才能提交新的变更");
            } else {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "危险配置 " + key + " 已有待复核单（requestId=" + existingReq.getRequestId()
                                + "），须先由另一管理员批准/驳回后才能提交新的变更");
            }
        }
        SystemConfigChangeRequest req = new SystemConfigChangeRequest();
        req.setConfigKey(key);
        req.setAction(action);
        req.setOldValue(oldValue);
        req.setNewValue(newValue);
        req.setDescription(description);
        req.setReason(reason);
        req.setPreviewSnapshot("old=" + maskValue(key, oldValue)
                + ", new=" + maskValue(key, newValue)
                + ", impact=" + impactDescription(key, newValue));
        req.setRequesterId(requesterId);
        req.setStatus("PENDING");
        req.setCreatedAt(now);
        try {
            changeRequestRepository.insert(req);
        } catch (org.springframework.dao.DuplicateKeyException ex) {
            // 并发提交撞部分唯一索引：已有未审结单（待复核或破窗待生效）在先，本次拒绝。
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "危险配置 " + key + " 已有待复核或破窗待生效单，须先审结/生效/撤回后才能提交新的变更");
        }
        auditService.appendLog(requesterId, "CONFIG_CHANGE_REQUEST", CONFIG_AUDIT_TARGET_TYPE, key,
                "危险配置变更待复核 requestId=" + req.getRequestId()
                        + " " + describeChange(maskValue(key, oldValue), maskValue(key, newValue)));
        return req.getRequestId();
    }

    private SystemConfigDto doUpsert(String key, String value, String description, Long operatorId,
                                     boolean approved, String expectedOldValue,
                                     boolean checkExpectedOldValue) {
        if (key == null || key.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "配置键不能为空");
        }
        if (!approved && isDangerousKey(key) && (operatorId == null || operatorId < 0)) {
            // null/负操作者此前被 requiresDualReview 当系统任务放行直写危险键；
            // 申请人为空无法走双人复核，只能拒绝。系统账号 0 内部任务口径保留。
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "危险配置 " + key + " 变更须有明确操作人并走双人复核");
        }
        // CONCURRENCY: 外层 Redis 同键锁串行化，行内 findByIdForUpdate 再保护并发覆盖与审计旧值。
        // AU-048：资金阈值键写侧校验——放在任何写副作用之前，违规零落库。
        // S12 扩面：按商户费率覆盖键 merchant.withdraw.fee_bps.{merchantId} 不在
        // FUND_GUARDED_KEYS（前缀无法穷举），按前缀命中同一校验（含 S12 天花板）。
        if (requiresFundValidation(key)) {
            validateFundKeyValue(key, value);
        }
        if (RISK_MAX_DISPUTES_PER_7_DAYS.equals(key)) {
            validateRiskMaxDisputes(value);
        }
        if (REPLENISHMENT_CHECK_IN_MAX_DISTANCE_M.equals(key)) {
            validateCheckInMaxDistance(value);
        }
        if (BOOLEAN_SWITCH_KEYS.contains(key)) {
            validateBooleanSwitch(key, value);
        }
        validateWebhookValueIfNeeded(key, value);
        // 第9轮残留：演示/mock 数据存在时不许关演示横幅——关掉会让演示数字标成「生产口径」。
        // 读侧 dataScope 亦恒以 mock 为准（存量已关值/直改 DB 也不标生产），此为写侧第一道。
        if (OPS_DEMO_DATA_BANNER.equals(key) && securityProperties.mockEnabled()
                && !parseBooleanSwitch(value)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "演示/mock 数据存在时不可关闭演示数据横幅（ops.demo_data_banner）："
                            + "演示数字不得标为生产口径；请先关闭 mock 再调整");
        }
        java.util.Optional<SystemConfig> existing = repository.findByIdForUpdate(key);
        // C1 白名单：未注册的新键名拒绝写入（防拼错键静默落行、任意键名污染）；
        // 存量已落库键 grandfather 可继续编辑。新增键须先在 SystemConfigService 注册。
        if (!isRegisteredKey(key) && existing.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "未注册的配置键拒绝写入：" + key + "（新增配置项须先在代码中注册键常量并评审）");
        }
        // 覆盖前先留旧值：这才是「版本」的全部信息量（写入后旧值即不可追）。
        String oldValue = existing.map(SystemConfig::getConfigValue).orElse(null);
        boolean created = existing.isEmpty();
        SystemConfig config = existing.orElseGet(SystemConfig::new);
        config.setConfigKey(key);
        // 敏感键：列表接口下发的是掩码；前端原样回传掩码表示「不修改」。
        String incoming = value == null ? "" : value;
        // H-05：掩码占位 ****** 对任何键都表示「不修改」，不限敏感键——前端曾把
        // ops.alert.super_admin_phone 当密钥回填 ******，后端 phone 键只认脱敏号
        // 回传，字面量 ****** 被覆盖落库，P0 值班回落号码失效。占位永不是合法配置值。
        if (MASKED_VALUE.equals(incoming.trim())) {
            if (oldValue == null) {
                // 导出文件里的掩码导入到缺键环境：拒绝而非造一行空值报导入成功
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "配置 " + key + " 尚未配置，掩码占位不是合法值，请填写真实值");
            }
            incoming = oldValue;
        }
        if (oldValue != null && incoming.indexOf('*') >= 0 && incoming.equals(maskValue(key, oldValue))) {
            incoming = oldValue;
        }
        // 脱敏手机号被部分编辑（如 139****1234）含星号但不等于原脱敏值：落库即成
        // 打不通的假号码，拒绝并要求填完整号码（H-05 同类）。值班表 oncall_roster
        // 同理：列表下发的是脱敏 JSON，只改姓名保留脱敏号保存，此前会把整表号码
        // 覆盖成 138****1234，升级链全打不通——含星号一律拒绝（原样回传已在上方
        // 按「等于脱敏原值」识别为不修改）。
        if (isPhoneBearingKey(key) && !isSensitiveKey(key) && incoming.indexOf('*') >= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "配置 " + key + " 含脱敏星号，请填写完整手机号（值班表请填完整号码的 JSON），"
                            + "或保持脱敏值不变表示不修改");
        }
        validateAlertConfigValue(key, incoming);
        // 升级链跨项校验（防误开）：须在双人复核建单之前，缺项连复核单都不建
        validateEscalationCrossConfig(key, incoming);
        if (checkExpectedOldValue && !java.util.Objects.equals(expectedOldValue, oldValue)) {
            throw staleChangeRequest(key);
        }
        if (!approved && OPS_CONFIG_DUAL_REVIEW_ENABLED.equals(key)
                && operatorId != null && operatorId > SYSTEM_OPERATOR_ID
                && !parseBooleanSwitch(incoming)
                && !java.util.Objects.equals(oldValue, incoming)
                && changeRequestRepository == null) {
            // 复核单存储未就绪时关闭守卫一律拒绝（fail-closed），不得退化为单人直写关闭。
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "双人复核单存储未就绪，拒绝单人关闭危险配置双人复核");
        }
        if (!approved && requiresDualReview(key, operatorId, incoming)
                && !java.util.Objects.equals(oldValue, incoming)) {
            long requestId = self.createChangeRequest(key, "UPSERT", oldValue, incoming,
                    description, description, operatorId);
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "危险配置 " + key + " 已提交双人复核（requestId=" + requestId
                            + "），须另一管理员批准后才生效");
        }
        config.setConfigValue(incoming);
        if (description != null && !description.isBlank()) {
            config.setDescription(description);
        } else if (config.getDescription() == null) {
            config.setDescription("");
        }
        config.setUpdatedAt(Instant.now());
        SystemConfigDto saved = toDto(repository.save(config));
        configCache.remove(key); // P3-7：写后精准失效，避免读到 30s TTL 内的旧值
        recordChangeIfEnabled(key, created ? null : oldValue, saved.configValue(),
                operatorId, CONFIG_ACTION_UPSERT);
        // 第五轮路A：全局停售跃变钩子（开启自动生成公告草稿+审计；独立事务，失败不回滚刹车）
        if (SALES_GLOBAL_STOP.equals(key) && globalSalesStopService != null) {
            boolean wasStopped = parseBooleanSwitch(oldValue);
            boolean nowStopped = parseBooleanSwitch(saved.configValue());
            if (!wasStopped && nowStopped) {
                globalSalesStopService.onStopEnabled(operatorId);
            } else if (wasStopped && !nowStopped) {
                globalSalesStopService.onStopDisabled(operatorId);
            }
        }
        return saved;
    }

    @Transactional
    public void delete(String configKey) {
        delete(configKey, null);
    }

    /**
     * C1：危险键删除须显式确认——删除后读取侧回落代码默认值，等于一次未声明的改值。
     * 非危险键删除恒留痕（recordChangeIfEnabled），confirmed 不作要求。
     */
    @Transactional
    public void delete(String configKey, Long operatorId, boolean confirmed) {
        if (isDangerousKey(configKey) && (operatorId == null || operatorId < 0)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "危险配置 " + configKey + " 删除须有明确操作人并走双人复核");
        }
        if (isDangerousKey(configKey) && !confirmed) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "危险配置 " + configKey + " 删除后将回落代码默认值，须显式确认（confirm=true）后删除");
        }
        if (requiresDualReview(configKey, operatorId)) {
            String oldValue = repository.findById(configKey)
                    .map(SystemConfig::getConfigValue)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "参数不存在"));
            long requestId = self.createChangeRequest(configKey, "DELETE", oldValue, null,
                    null, "删除危险配置", operatorId);
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "危险配置 " + configKey + " 删除已提交双人复核（requestId=" + requestId
                            + "），须另一管理员批准后才生效");
        }
        delete(configKey, operatorId);
    }

    /** 带操作人的删除重载；删除同样留一条历史（newValue 为 null）。 */
    @Transactional
    public void delete(String configKey, Long operatorId) {
        if (configKey == null || configKey.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "配置键不能为空");
        }
        if (isDangerousKey(configKey) && (operatorId == null || operatorId < 0)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "危险配置 " + configKey + " 删除须有明确操作人并走双人复核");
        }
        runWithConfigLock(configKey, () -> {
            SystemConfig existing = repository.findByIdForUpdate(configKey)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "参数不存在"));
            deleteExistingLocked(configKey, existing, operatorId);
            return null;
        });
    }

    /** 持同键锁删除已锁定行：删行 + 缓存失效 + 恒留痕（普通删除与复核批准删除共用）。 */
    private void deleteExistingLocked(String configKey, SystemConfig existing, Long operatorId) {
        // 升级链开启时删必填项 = 清空必填项，同样 fail-closed（删开关本身除外，删后回落默认关）
        if (!OPS_ALERT_ESCALATION_ENABLED.equals(configKey)) {
            validateEscalationCrossConfig(configKey, null);
        }
        repository.deleteById(configKey);
        configCache.remove(configKey); // P3-7：删除后精准失效
        recordChangeIfEnabled(configKey, existing.getConfigValue(), null,
                operatorId, CONFIG_ACTION_DELETE);
    }

    /**
     * C1 影响预览（简版）：保存前返回旧值/新值/是否危险/受影响说明，不落库。
     * 校验与 doUpsert 同源（危险键范围、白名单），预览通过不等于已保存。
     * 灰度/分批生效未做（待办：配置无版本分发通道，现为全平台即时生效，靠守卫+留痕兜底）。
     */
    @Transactional(readOnly = true)
    public java.util.Map<String, Object> previewChange(String key, String value) {
        if (key == null || key.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "配置键不能为空");
        }
        if (requiresFundValidation(key)) {
            validateFundKeyValue(key, value);
        }
        if (BOOLEAN_SWITCH_KEYS.contains(key)) {
            validateBooleanSwitch(key, value);
        }
        if (REPLENISHMENT_CHECK_IN_MAX_DISTANCE_M.equals(key)) {
            validateCheckInMaxDistance(value);
        }
        validateWebhookValueIfNeeded(key, value);
        // 预览与保存同源校验（掩码占位/脱敏号原样预览不误报，见 validateAlertConfigValue）
        if (value == null || !MASKED_VALUE.equals(value.trim())
                && !(isPhoneBearingKey(key) && value.indexOf('*') >= 0)) {
            validateAlertConfigValue(key, value);
        }
        java.util.Optional<SystemConfig> existing = repository.findById(key);
        if (!isRegisteredKey(key) && existing.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "未注册的配置键拒绝写入：" + key);
        }
        java.util.Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("configKey", key);
        out.put("oldValue", maskValue(key, existing.map(SystemConfig::getConfigValue).orElse(null)));
        out.put("newValue", maskValue(key, value));
        out.put("registered", isRegisteredKey(key));
        out.put("dangerous", isDangerousKey(key));
        out.put("requiresConfirmOnDelete", isDangerousKey(key));
        out.put("requiresDualReview", isDangerousKey(key)
                && (dualReviewEnabled()
                    || (OPS_CONFIG_DUAL_REVIEW_ENABLED.equals(key)
                        && !parseBooleanSwitch(value))));
        out.put("impact", impactDescription(key, value));
        out.put("audit", "保存后恒留痕（system_config_history + admin_audit_log），审计开关不可关闭");
        return out;
    }

    /** 危险键影响说明（预览用；未登记的键给通用说明）。 */
    static String impactDescription(String key, String value) {
        if (RECHARGE_BONUS_PERCENT.equals(key)) {
            return "全平台充值赠送比例即时变为 " + value + "%（充 100 送 " + value
                    + "），上限 100；已到账赠送不回收";
        }
        if (PRICING_CLEARANCE_DISCOUNT_PERCENT.equals(key) || PRICING_CLEARANCE_ENABLED.equals(key)) {
            return "清仓折扣即时对全平台滞销 SKU 生效（临期价不叠加）；折扣上限 99%";
        }
        if (PRICING_TIME_WINDOW_DISCOUNT_PERCENT.equals(key) || PRICING_TIME_WINDOW_ENABLED.equals(key)) {
            return "时段折扣即时对全平台生效（临期价不叠加）；折扣上限 99%";
        }
        if (OPS_CONFIG_DUAL_REVIEW_ENABLED.equals(key)) {
            return parseBooleanSwitch(value)
                    ? "开启后危险配置变更须另一管理员批准才生效"
                    : "关闭后危险配置可单人直写；关闭本身须另一管理员批准，单人不可关闭";
        }
        if (OPS_CONFIG_AUDIT_ENABLED.equals(key)) {
            return "审计开关已不可关闭配置变更留痕；本次变更本身恒留痕";
        }
        if (PLATFORM_COMMISSION_RATE_BPS.equals(key)) {
            return "平台分成比例即时影响此后每单平台/商户切分";
        }
        if (SALES_GLOBAL_STOP.equals(key)) {
            return parseBooleanSwitch(value)
                    ? "开启后全平台消费者立即无法建会话/开门（补货不受影响），并自动生成公告草稿；紧急刹车即时生效不走双人复核"
                    : "关闭后恢复消费者开门销售";
        }
        if (PROMOTION_DAILY_DISCOUNT_CAP_CENTS.equals(key)) {
            return "SKU 定价活动单日折扣额达到 " + value + " 分即自动暂停活动（0=关闭熔断）";
        }
        if (SMS_GLOBAL_DAILY_LIMIT.equals(key)) {
            return "短信验证码全局日配额变为 " + value + " 条（0=关闭），超限当日拒绝发码";
        }
        if (isDangerousKey(key)) {
            return "资金/危险配置，保存后全平台即时生效并恒留痕；删除须显式确认并回落默认值";
        }
        return "保存后全平台即时生效（最差 30s 缓存可见）并恒留痕";
    }

    /**
     * 配置写操作的留痕（F1 策略版本与审计）：受 {@link #OPS_CONFIG_AUDIT_ENABLED} 控制，
     * <b>缺行视为开启</b>（AU-048 默认改开）。
     *
     * <p>{@link #FUND_GUARDED_KEYS} <b>无视开关强制留痕</b>；
     * 其余键显式置 false 才零写入。
     * 留痕落两处：结构化的 {@code system_config_history}（版本）与
     * {@code admin_audit_log}（统一审计视图，运营台审计页按 target_type 可过滤）。
     *
     * <p>在分布式锁内执行（调用方持锁），故「读开关 → 写历史」与真正的配置写入同锁同事务，
     * 不会出现「值改了但历史没记」的中间态。
     */
    private void recordChangeIfEnabled(String key, String oldValue, String newValue,
                                      Long operatorId, String action) {
        // C1（第四轮审查）：所有 sys_config 变更恒留痕（谁/旧值/新值/时间），
        // ops.config.audit.enabled 不再能关闭配置变更审计——此前关开关本身零留痕，
        // 且非资金键可在关审计后任意改。开关键保留仅为兼容存量配置行/前端展示，
        // 对本方法无节制作用（改它本身同样留痕）。
        long op = operatorId == null ? SYSTEM_OPERATOR_ID : operatorId;
        SystemConfigHistory history = new SystemConfigHistory();
        history.setConfigKey(key);
        // 敏感键的历史同样脱敏：授权码/令牌不能借「版本对比」页面回读。
        history.setOldValue(maskValue(key, oldValue));
        history.setNewValue(maskValue(key, newValue));
        history.setOperatorId(op);
        history.setCreatedAt(Instant.now());
        historyRepository.save(history);
        auditService.appendLog(op, action, CONFIG_AUDIT_TARGET_TYPE, key,
                describeChange(maskValue(key, oldValue), maskValue(key, newValue)));
    }

    /** 变更摘要（仅用于审计 detail，会被 appendLog 截到 512 字符）。 */
    static String describeChange(String oldValue, String newValue) {
        String before = oldValue == null ? "（未配置）" : oldValue;
        String after = newValue == null ? "（已删除）" : newValue;
        return before + " → " + after;
    }

    static String systemConfigLockKey(String configKey) {
        return "sys:config:" + configKey.trim();
    }

    private <T> T runWithConfigLock(String configKey, java.util.function.Supplier<T> action) {
        String key = systemConfigLockKey(configKey);
        if (!distributedLockService.tryLock(key, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "系统配置处理中，请稍后重试");
        }
        try {
            return action.get();
        } finally {
            distributedLockService.unlock(key);
        }
    }

    /** 敏感配置的脱敏占位：查询返回它；写入收到它表示保持原值。 */
    public static final String MASKED_VALUE = "******";

    /**
     * 告警族配置写侧校验（2026-12-27 告警汇总/规则审查）：此前告警开关、阈值、
     * 手机号、值班表、SMTP 端口/收件人均可任意直写——拼错开关读侧按关、非数值阈值
     * 读侧回落默认、坏值班表解析为空表，页面却报「已保存并生效」，等于假就绪。
     * 空串恒允许（清空渠道/回落代码默认）；非空必须形态合法。
     */
    static void validateAlertConfigValue(String key, String value) {
        if (key == null || value == null || value.isBlank()
                || MASKED_VALUE.equals(value.trim())) {
            return;
        }
        String v = value.trim();
        java.util.Set<String> booleanKeys = java.util.Set.of(
                OPS_ALERT_ESCALATION_ENABLED, OPS_ALERT_EMAIL_ENABLED,
                DEVICE_STABLE_ONLINE_AUTO_UNLOCK_ENABLED, UNPAID_AUTO_BLACKLIST,
                OPS_EXCEPTION_ALERT_ENABLED);
        if (booleanKeys.contains(key)) {
            validateBooleanSwitch(key, v);
            return;
        }
        java.util.Map<String, int[]> numericRanges = java.util.Map.ofEntries(
                java.util.Map.entry(DEVICE_OFFLINE_THRESHOLD_MINUTES,
                        new int[] {1, MAX_DEVICE_OFFLINE_THRESHOLD_MINUTES}),
                java.util.Map.entry(DEVICE_OFFLINE_AUTO_LOCK_MINUTES, new int[] {0, 10080}),
                java.util.Map.entry(DEVICE_OFFLINE_MANUAL_UNLOCK_GRACE_MINUTES,
                        new int[] {0, 10080}),
                java.util.Map.entry(DEVICE_STABLE_ONLINE_AUTO_UNLOCK_MINUTES,
                        new int[] {0, 10080}),
                java.util.Map.entry(DISPUTE_SLA_HOURS, new int[] {0, 8760}),
                java.util.Map.entry(DISPUTE_SLA_REMINDER_HOURS, new int[] {0, 8760}),
                java.util.Map.entry(OPS_SCAN_DOOR_OPEN_MINUTES, new int[] {0, 10080}),
                java.util.Map.entry(OPS_SCAN_RECOGNITION_STUCK_MINUTES, new int[] {0, 10080}),
                java.util.Map.entry(OPS_SCAN_SETTLEMENT_STUCK_MINUTES, new int[] {0, 10080}),
                java.util.Map.entry(UNPAID_AUTO_CANCEL_HOURS, new int[] {0, 8760}),
                java.util.Map.entry(RECHARGE_AUTO_CANCEL_MINUTES, new int[] {0, 10080}),
                java.util.Map.entry(OPS_ALERT_EMAIL_SMTP_PORT, new int[] {1, 65535}),
                java.util.Map.entry(OPS_EXCEPTION_SLA_REMINDER_MINUTES, new int[] {0, 10080}),
                java.util.Map.entry(OPS_EXCEPTION_SLA_REMIND_INTERVAL_HOURS,
                        new int[] {1, 8760}),
                java.util.Map.entry(OPS_EXCEPTION_BACKLOG_THRESHOLD, new int[] {0, 1000000}));
        int[] range = numericRanges.get(key);
        if (range != null) {
            int parsed;
            try {
                parsed = Integer.parseInt(v);
            } catch (NumberFormatException ex) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "告警配置 " + key + " 必须是整数（" + range[0] + "~" + range[1]
                                + "），当前值非法：" + value);
            }
            if (parsed < range[0] || parsed > range[1]) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "告警配置 " + key + " 超出允许范围 " + range[0] + "~" + range[1]
                                + "：" + value);
            }
            return;
        }
        if (OPS_ALERT_SUPER_ADMIN_PHONE.equals(key)) {
            if (!v.matches("1[3-9]\\d{9}")) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "超管回落手机号必须是 11 位手机号（留空表示不回落）");
            }
            return;
        }
        if (OPS_ALERT_ONCALL_ROSTER.equals(key)) {
            // [] = 显式清空值班表（回落超管号）；其余必须至少解析出一条可用值班人，
            // 坏 JSON/脱敏号/时段非法此前保存成功但升级时解析为空表、静默不升级。
            if (!"[]".equals(v) && OnCallRoster.parse(v).isEmpty()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "值班表不是可用的 JSON 数组（每条需 name、11 位 phone，"
                                + "days 为 1~7、startHour/endHour 为 0~24 且不相等）；"
                                + "清空请填 [] 或留空");
            }
            return;
        }
        if (OPS_EXCEPTION_ALERT_LOW_MODE.equals(key)) {
            String mode = v.toUpperCase(java.util.Locale.ROOT);
            if (!java.util.Set.of("DIGEST", "OFF", "IMMEDIATE").contains(mode)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "异常卡低级告警模式只能是 DIGEST（摘要）/OFF（不发）/IMMEDIATE（即时）");
            }
            return;
        }
        if (OPS_ALERT_ESCALATION_TYPES.equals(key)) {
            // 读侧逐字相等匹配告警类型；中文逗号/小写/中文词永远匹配不上等于静默不升级
            for (String token : v.split(",")) {
                if (!token.trim().matches("[A-Z][A-Z0-9_]*")) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "触发升级的告警类型须为英文大写类型码、英文逗号分隔"
                                    + "（留空=不升级任何类型，开启升级链时必填），非法项：" + token.trim());
                }
            }
            return;
        }
        if (OPS_ALERT_EMAIL_TO.equals(key)) {
            for (String addr : v.split(",")) {
                if (!addr.trim().matches("[^@\\s<>]+@[^@\\s<>]+\\.[^@\\s<>]+")) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "邮件告警收件人须为邮箱地址、英文逗号分隔，非法项：" + addr.trim());
                }
            }
            return;
        }
        if (OPS_ALERT_EMAIL_SMTP_HOST.equals(key)) {
            try {
                OutboundUrlGuard.requirePublicHostSyntax(v);
            } catch (IllegalArgumentException e) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "邮件告警 SMTP 服务器非法：" + e.getMessage());
            }
        }
    }

    /** 升级链跨项校验涉及的键族（任一键写入/删除都要按生效后整链状态判定）。 */
    static final java.util.Set<String> ESCALATION_FAMILY_KEYS = java.util.Set.of(
            OPS_ALERT_ESCALATION_ENABLED, OPS_ALERT_ESCALATION_TYPES, OPS_ALERT_ONCALL_ROSTER,
            OPS_ALERT_SUPER_ADMIN_PHONE, OPS_ALERT_ESCALATION_PHONE_WEBHOOK);

    /**
     * 升级链开启状态下缺失的必填项（纯判定，供单测与写侧共用）。
     * 2026-12-30 防误开：此前开关可单独存成开，而电话网关/值班表/超管回落号全空
     * （假就绪，P0 时无人可打），且白名单留空=全部类型都打电话（夜间误呼）。
     * 口径收紧：白名单为空不再表示全部——开启时必须显式列类型（种子已有默认 P0 名单，
     * 运营保留或按需改），运行时空名单同样不升级（OpsAlertDispatcher）。
     * 开关关时返回空：允许先逐项补配置、最后开开关。
     */
    static java.util.List<String> escalationMissingRequirements(
            String enabled, String types, String roster, String superAdminPhone,
            String phoneWebhook) {
        if (!parseBooleanSwitch(enabled)) {
            return java.util.List.of();
        }
        java.util.List<String> missing = new java.util.ArrayList<>();
        if (phoneWebhook == null || phoneWebhook.isBlank()
                || MASKED_VALUE.equals(phoneWebhook.trim())) {
            missing.add("电话外呼网关（" + OPS_ALERT_ESCALATION_PHONE_WEBHOOK + "）");
        }
        boolean rosterUsable = roster != null && !roster.isBlank()
                && !OnCallRoster.parse(roster).isEmpty();
        boolean superPhoneUsable = superAdminPhone != null
                && superAdminPhone.trim().matches("1[3-9]\\d{9}");
        if (!rosterUsable && !superPhoneUsable) {
            missing.add("值班表（" + OPS_ALERT_ONCALL_ROSTER + "，至少一名可用值班人）"
                    + "或超管回落手机号（" + OPS_ALERT_SUPER_ADMIN_PHONE + "）");
        }
        if (types == null || types.isBlank()) {
            missing.add("触发升级的告警类型白名单（" + OPS_ALERT_ESCALATION_TYPES
                    + "，留空不再表示全部类型，须显式列出）");
        }
        return missing;
    }

    /**
     * 写侧跨项校验：以「本次写入生效后」的整链状态判定，缺项 fail-closed 拒绝并点名。
     * 在双人复核建单之前调用（不完整开启连复核单都不建）；批准生效时 doUpsert 再跑一遍，
     * 防申请后其它必填项被清空、批准时整链已断。删除路径传 incoming=null 表示删后为空。
     */
    private void validateEscalationCrossConfig(String key, String incoming) {
        if (!ESCALATION_FAMILY_KEYS.contains(key)) {
            return;
        }
        java.util.function.Function<String, String> effective = k ->
                k.equals(key) ? incoming
                        : repository.findById(k)
                                .map(SystemConfig::getConfigValue).orElse(null);
        java.util.List<String> missing = escalationMissingRequirements(
                effective.apply(OPS_ALERT_ESCALATION_ENABLED),
                effective.apply(OPS_ALERT_ESCALATION_TYPES),
                effective.apply(OPS_ALERT_ONCALL_ROSTER),
                effective.apply(OPS_ALERT_SUPER_ADMIN_PHONE),
                effective.apply(OPS_ALERT_ESCALATION_PHONE_WEBHOOK));
        if (!missing.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "告警升级链开启前必须补齐：" + String.join("；", missing)
                            + "。补齐前拒绝开启/清空（fail-closed，防假就绪与夜间误呼）；"
                            + "如需清空必填项，请先关闭升级链开关");
        }
    }

    /**
     * 第11轮 SSRF 写时校验：webhook 类键只收公网 http/https 地址（语法+字面 IP 层，
     * 不做 DNS）；发送时由 OpsAlertDispatcher 再做 DNS 全量校验，覆盖存量值。
     * 掩码占位回传（不修改）与清空（关闭渠道）不校验。
     */
    static void validateWebhookValueIfNeeded(String key, String value) {
        if (key == null || value == null || value.isBlank() || MASKED_VALUE.equals(value.trim())) {
            return;
        }
        if (!key.toLowerCase(java.util.Locale.ROOT).contains("webhook")) {
            return;
        }
        try {
            OutboundUrlGuard.requirePublicHttpUrlSyntax(value);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "webhook 配置 " + key + " 非法：" + e.getMessage()
                            + "（只允许公网 http/https 地址；内网网关如确有需要请走显式 allowlist 立项）");
        }
    }

    /** 密码/密钥/令牌类键：这些值不得经列表接口或审计历史明文外泄。 */
    static boolean isSensitiveKey(String key) {
        if (key == null) return false;
        String k = key.toLowerCase(java.util.Locale.ROOT);
        return k.contains("password")
                || k.contains("secret")
                || k.contains("token")
                || k.contains("access_key")
                || k.contains("private_key")
                || k.contains("webhook")
                // 第11轮：未来键形态防漂移（api_key/credential 等此前会明文下发）
                || k.contains("api_key")
                || k.contains("apikey")
                || k.contains("credential")
                || k.contains("authorization")
                || k.contains("cookie")
                || k.contains("jwt")
                || k.contains("signing")
                || k.contains("cert");
    }

    /** V620 路B：含手机号的配置（值班表 oncall_roster 等）——列表/历史/预览必须脱敏手机号。 */
    static boolean isPhoneBearingKey(String key) {
        if (key == null) return false;
        String k = key.toLowerCase(java.util.Locale.ROOT);
        return k.contains("oncall") || k.contains("roster")
                || k.contains("phone") || k.contains("mobile");
    }

    private static final java.util.regex.Pattern PHONE_PATTERN =
            java.util.regex.Pattern.compile("1[3-9]\\d{9}");

    /** 手机号脱敏：138****1234，保留结构可辨认值班人尾号，不外泄全号。 */
    static String maskPhones(String value) {
        if (value == null) return null;
        return PHONE_PATTERN.matcher(value).replaceAll(m ->
                m.group().substring(0, 3) + "****" + m.group().substring(7));
    }

    static String maskValue(String key, String value) {
        if (value == null || value.isBlank()) return value;
        if (isSensitiveKey(key)) return MASKED_VALUE;
        if (isPhoneBearingKey(key)) return maskPhones(value);
        return value;
    }

    private static SystemConfigDto toDto(SystemConfig config) {
        String raw = config.getConfigValue();
        return new SystemConfigDto(
                config.getConfigKey(),
                // 敏感键只下发掩码占位，绝不下发原值（webhook/签名密钥/SMTP 密码等）
                maskValue(config.getConfigKey(), raw),
                config.getDescription(),
                config.getUpdatedAt(),
                // 是否已设置按原值判定：掩码后前端靠此标识区分已配置/未配置
                raw != null && !raw.isBlank()
        );
    }
}
