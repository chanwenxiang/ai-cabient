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
import com.aicabinet.trade.mapper.SystemConfigHistoryMapper;
import com.aicabinet.trade.mapper.SystemConfigMapper;
import com.aicabinet.trade.support.CommissionParamBounds;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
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
    public static final String DISPUTE_AUTO_OPEN = "dispute.auto_open";
    public static final String REFUND_DEFAULT_POLICY = "refund.default_policy";
    public static final String REFUND_SELF_MAX_HOURS = "refund.self.max_hours";
    /** 单笔自助退款上限（分）；默认 ¥5000。DC-6：上限型键不允许 0=不限制（同 {@link #RECHARGE_MAX_CENTS}）。 */
    public static final String REFUND_SELF_MAX_CENTS = "refund.self.max_cents";
    public static final String REFUND_SELF_MAX_DAILY = "refund.self.max_daily";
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
    public static final String DISPUTE_SLA_HOURS = "dispute.sla.hours";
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
    /** 需要升级的告警类型白名单（逗号分隔），空 = 全类型都升级。 */
    public static final String OPS_ALERT_ESCALATION_TYPES = "ops.alert.escalation_types";
    /** 值班表 JSON（见 {@link OnCallRoster}）；留空 ⇒ 无值班人 ⇒ 不升级（fail-closed）。 */
    public static final String OPS_ALERT_ONCALL_ROSTER = "ops.alert.oncall_roster";
    /** 升级链一级：短信网关 Webhook（留空则跳过该级）。 */
    public static final String OPS_ALERT_ESCALATION_SMS_WEBHOOK = "ops.alert.escalation_sms_webhook";
    /** 升级链二级：电话外呼网关 Webhook（留空则跳过该级）。 */
    public static final String OPS_ALERT_ESCALATION_PHONE_WEBHOOK = "ops.alert.escalation_phone_webhook";
    public static final String OPS_SCAN_DOOR_OPEN_MINUTES = "ops.scan.door_open_minutes";
    public static final String OPS_SCAN_RECOGNITION_STUCK_MINUTES = "ops.scan.recognition_stuck_minutes";
    public static final String OPS_SCAN_SETTLEMENT_STUCK_MINUTES = "ops.scan.settlement_stuck_minutes";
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
     * 语义：本键为全局默认；商户列 {@code platform_rate_bps > 0} 时按商户覆盖（特批商户）。
     * 单源判据在 {@code RevenueSplitService#resolvePlatformRateBps}。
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
     * 签到距柜机最大允许距离（米）。≤0 表示关闭距离校验。
     */
    public static final String REPLENISHMENT_CHECK_IN_MAX_DISTANCE_M =
            "replenishment.check_in.max_distance_m";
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
    /** 运营台是否显示「演示数据」横幅。⚠️ 原先只有代码里读、没 seed ⇒ 运营台看不到（本次补齐）。 */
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
    /** 运营告警：升级链短信级直连阿里云的模板 CODE（空=未启用，回退 sms_webhook 网关）。 */
    public static final String OPS_ALERT_ESCALATION_SMS_ALIYUN_TEMPLATE =
            "ops.alert.escalation_sms_aliyun_template";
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
            PLATFORM_COMMISSION_RATE_BPS);

    /**
     * DC-6（2026-10-19 拍板）：上限型资金键——<b>0 不再表示「不限制」</b>。
     * 这些键的语义是「必须存在的天花板」：写侧拒绝 0（400），读侧走 {@link #getPositiveLimit}
     * 回落默认。与 {@link #FUND_GUARDED_KEYS} 其余成员的差别：下限/手续费/审核阈值类键的 0
     * 有合法语义（免收、全部人工审核等，多为 2026-10-16 拍板），不在本集合。
     */
    static final java.util.Set<String> FUND_POSITIVE_LIMIT_KEYS = java.util.Set.of(
            RECHARGE_MAX_CENTS, BALANCE_REFUND_MAX_CENTS, REFUND_SELF_MAX_CENTS);

    /**
     * S12 扩面（2026-11-14 拍板，docs/PENDING_DECISIONS_R23_2026-11-14.md ⑧）：资金键<b>天花板</b>——
     * 手填值超天花板写侧 400、读侧 {@link #getPositiveLimit} 回落默认（存量行双保险）。
     * 与 {@link #FUND_POSITIVE_LIMIT_KEYS}（下限防线，防「0=不限制」）互补：这里防「上限被配成
     * 荒谬值」。常量单源在 {@link CommissionParamBounds}；按商户费率前缀形态
     * {@code merchant.withdraw.fee_bps.{merchantId}} 不在本 Map（前缀无法穷举），
     * 由 {@link #validateFundKeyValue} 的前缀分支单独挂同一天花板。
     */
    static final java.util.Map<String, Long> FUND_KEY_CEILINGS = java.util.Map.of(
            MERCHANT_WITHDRAW_FEE_BPS, (long) CommissionParamBounds.WITHDRAW_FEE_BPS_MAX,
            LINE_WITHDRAW_FEE_BPS, (long) CommissionParamBounds.WITHDRAW_FEE_BPS_MAX,
            BALANCE_REFUND_MAX_CENTS, (long) CommissionParamBounds.REFUND_LIMIT_CENTS_CEILING,
            BALANCE_REFUND_MIN_CENTS, (long) CommissionParamBounds.REFUND_LIMIT_CENTS_CEILING,
            CHECKOUT_PREAUTH_CENTS, (long) CommissionParamBounds.PREAUTH_CENTS_CEILING,
            // MA-389：百分数，>100 无意义（接收方拿不回超过订单毛额）
            PROFIT_SHARING_RECEIVER_MAX_PERCENT, 100L,
            // 2026-12-07：bps 上限 10000 = 100%，超了等于平台拿走全部，属荒谬值
            PLATFORM_COMMISSION_RATE_BPS, 10_000L);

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
            DISPUTE_AUTO_WAIVE_ENABLED, RISK_MAX_DISPUTES_PER_7_DAYS);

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
     * 2026-12-09 复审 #3：这里原先是 {@code @Transactional} + {@code ensureDefaults()} ——
     * 一个只读 GET 会在用户打开「系统配置」页时把 {@code platform_commission_rate_bps}
     * 的默认值 1000（10%）写进库，于是全平台费率从「未配置」静默变成 10%，
     * {@code merchant.platform_rate_bps} 的商户特批从此失效。
     *
     * <p>默认值落库只应发生在写入口或迁移里，不在只读路径。本次改为纯读：
     * 未配置即返回 {@code 哨兵 < 0}，费率按 {@code RevenueSplitService.resolvePlatformRateBps}
     * 回落商户列（这与 2026-12-07 拍板前的行为一致）。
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
        return runWithConfigLock(key, () -> doUpsert(key, value, description, operatorId));
    }

    private SystemConfigDto doUpsert(String key, String value, String description, Long operatorId) {
        // CONCURRENCY: 外层 Redis 同键锁串行化，行内 findByIdForUpdate 再保护并发覆盖与审计旧值。
        // AU-048：资金阈值键写侧校验——放在任何写副作用之前，违规零落库。
        // S12 扩面：按商户费率覆盖键 merchant.withdraw.fee_bps.{merchantId} 不在
        // FUND_GUARDED_KEYS（前缀无法穷举），按前缀命中同一校验（含 S12 天花板）。
        if (FUND_GUARDED_KEYS.contains(key) || key.startsWith(MERCHANT_WITHDRAW_FEE_BPS_PREFIX)) {
            validateFundKeyValue(key, value);
        }
        if (RISK_MAX_DISPUTES_PER_7_DAYS.equals(key)) {
            validateRiskMaxDisputes(value);
        }
        java.util.Optional<SystemConfig> existing = repository.findByIdForUpdate(key);
        // 覆盖前先留旧值：这才是「版本」的全部信息量（写入后旧值即不可追）。
        String oldValue = existing.map(SystemConfig::getConfigValue).orElse(null);
        boolean created = existing.isEmpty();
        SystemConfig config = existing.orElseGet(SystemConfig::new);
        config.setConfigKey(key);
        // 敏感键：列表接口下发的是掩码；前端原样回传掩码表示「不修改」。
        String incoming = value == null ? "" : value;
        if (isSensitiveKey(key) && MASKED_VALUE.equals(incoming)) {
            incoming = oldValue == null ? "" : oldValue;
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
        return saved;
    }

    @Transactional
    public void delete(String configKey) {
        delete(configKey, null);
    }

    /** 带操作人的删除重载；删除同样留一条历史（newValue 为 null）。 */
    @Transactional
    public void delete(String configKey, Long operatorId) {
        if (configKey == null || configKey.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "配置键不能为空");
        }
        runWithConfigLock(configKey, () -> {
            SystemConfig existing = repository.findByIdForUpdate(configKey)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "参数不存在"));
            repository.deleteById(configKey);
            configCache.remove(configKey); // P3-7：删除后精准失效
            recordChangeIfEnabled(configKey, existing.getConfigValue(), null,
                    operatorId, CONFIG_ACTION_DELETE);
            return null;
        });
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
        boolean on = self.getBoolean(OPS_CONFIG_AUDIT_ENABLED, true);
        if (!on && !FUND_GUARDED_KEYS.contains(key) && !AUDIT_FORCED_SWITCH_KEYS.contains(key)) {
            return;
        }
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

    private void ensureDefaults() {
        // CONCURRENCY: config_key 主键唯一约束；existsById 仅避免覆盖，并发重复插入由唯一键拒绝。
        // MA-027：客服电话种子从 V55 的占位号 400-888-0018 换成**已通过微信支付客服电话认证**的
        // 实号 4000182992（见 docs/figures/payscore-form-fill-pack.md §55，账单详情页已展示该号；
        // 同一份 public-legal.json 的协议/隐私政策正文三处也写它）。
        // 占位号此前只在「帮助中心 + 公开配置」这一侧，导致协议里的号与实际可拨的号不是同一个。
        upsertIfAbsent(CONSUMER_SERVICE_PHONE, "4000182992", "C端客服电话");
        upsertIfAbsent(MARKETING_INVITE_ENABLED, "false",
                "邀请拉新开关（营销 2）：2026-11-23 产品下线，默认关闭；保留开关仅用于临时回开");
        upsertIfAbsent(REPLENISH_AUTO_TASK_ENABLED, "true",
                "缺货自动建补货任务（按台账阈值/补货点触发，同柜已有进行中任务即跳过）");
        upsertIfAbsent(MERCHANT_SERVICE_PHONE, "4000182992", "商户端客服电话");
        upsertIfAbsent(OPS_SUPPORT_EMAIL, "cwx@easygovm.com",
                "运营支持邮箱（下发 C 端公开配置 supportEmail）");
        upsertIfAbsent(SETTLEMENT_MIN_CONFIDENCE, "0.72",
                "自动结算最低整体识别置信度（低于则触发人工审；单品另看 SKU 扣款阈值）");
        upsertIfAbsent(SETTLEMENT_EMPTY_AUTO_COMPLETE, FALSE,
                "识别为空是否自动零结（未取货/拿了又放回）；默认 false 进争议");
        upsertIfAbsent(UNPAID_CALL_MIN_CENTS, "0",
                "人工电话催收待办的金额门槛（分）。0 = 只要有欠款就提示（默认），由客服判断是否电话");
        upsertIfAbsent(UNPAID_CALL_AFTER_MINUTES, "1440", "欠款多久后提示人工电话催收（分钟，默认 24h）");
        upsertIfAbsent(UNPAID_SMS_THROTTLE_MINUTES, "720",
                "欠款催缴短信重发间隔（默认 720=12h）：配合 delay=720 ⇒ 12h 首条、24h 第二条");
        upsertIfAbsent(UNPAID_SMS_DELAY_MINUTES, "720",
                "欠款催缴：当场只发订阅消息，超过该分钟数仍未付再发催缴短信（默认 720=12h；测试可设 2）");
        upsertIfAbsent(PLATFORM_COMMISSION_RATE_BPS, "1000",
                "平台分成比例（bps，万分比；1000=10%，上限 10000）。全局默认，商户 platform_rate_bps>0 时覆盖");
        // 2026-12-07 催付三段式：两个模板键 seed 空串=未配置（运行时 getValue 空 ⇒ 优雅跳过该渠道）。
        // 注册表登记见 feature-flags.json（R3 读取点→注册表；空 seed 满足 R5，无需动门禁 runtimeFallback 白名单）
        upsertIfAbsent("wechat.official.unpaid_template", "",
                "公众号欠款催付模板ID（服务号模板 thing6/character_string1/amount2/time4）。空=跳过公众号渠道");
        upsertIfAbsent("wechat.consumer.unpaid_template", "",
                "消费者小程序欠款订阅消息模板ID。空=跳过订阅消息渠道");
        upsertIfAbsent(DISPUTE_AUTO_OPEN, "true",
                "识别低置信是否自动开争议工单；false 时仍结算但记日志（空车/超时等安全路径不受影响）");
        upsertIfAbsent(REFUND_DEFAULT_POLICY, "AUTO_REFUND",
                "全局默认退款策略: AUTO_REFUND=自助退款, DISPUTE_ONLY=仅申诉");
        upsertIfAbsent(REFUND_SELF_MAX_HOURS, "24", "消费者自助退款时限（下单后小时数）");
        upsertIfAbsent(REFUND_SELF_MAX_CENTS, "5000", "消费者自助单笔退款上限（分），0=不限制");
        upsertIfAbsent(REFUND_SELF_MAX_DAILY, "3", "消费者每日自助退款次数上限，0=不限制");
        upsertIfAbsent(REFUND_SELF_PARTIAL_ENABLED, "true", "是否允许消费者按行自助部分退");
        upsertIfAbsent("debt.block_open_on_pending", "true", "有待支付订单时是否禁止开门");
        upsertIfAbsent(UNPAID_AUTO_CANCEL_HOURS, "48", "待支付订单超时自动关单小时数, 0=关闭");
        upsertIfAbsent(UNPAID_AUTO_BLACKLIST, FALSE, "待支付超时关单时是否自动拉黑用户");
        upsertIfAbsent(RECHARGE_AUTO_CANCEL_MINUTES, "30", "待支付充值单超时自动取消分钟数, 0=关闭");
        upsertIfAbsent(RECHARGE_MAX_CENTS, "500000", "单次充值上限（分），默认 ¥5000；不允许 0，确需放宽请配置正数上限");
        // ── 提现参数（V307）：seed 值刻意对齐旧系统 easygo 与行业惯例 ──
        upsertIfAbsent(MERCHANT_WITHDRAW_MIN_CENTS, "1000",
                "商户提现单笔下限（分），默认 ¥10（对齐旧系统 easygo 的 amount<1000 拒）；0=不限制");
        upsertIfAbsent(MERCHANT_WITHDRAW_MAX_CENTS, "1000000",
                "商户提现单笔上限（分），默认 ¥10000（对齐旧系统 easygo）；0=不限制");
        upsertIfAbsent(MERCHANT_WITHDRAW_DAILY_LIMIT_CENTS, "4000000",
                "商户提现单日累计上限（分），默认 ¥40000（对齐旧系统 easygo 的 4000000）；0=不限制");
        upsertIfAbsent(MERCHANT_WITHDRAW_REVIEW_THRESHOLD_CENTS, "50000",
                "商户提现免审自动通过阈值（分），默认 ¥500；0=全部转人工审核");
        upsertIfAbsent(MERCHANT_WITHDRAW_FEE_CENTS, "0",
                "商户提现手续费固定额（分），与比例叠加；0=不收固定费（2026-10-16 拍板：只按比例收）");
        upsertIfAbsent(MERCHANT_WITHDRAW_FEE_BPS, "60",
                "商户提现手续费比例（万分比，60=6‰，2026-10-16 拍板对齐老系统标准档）；"
                        + "个别商户可用 merchant.withdraw.fee_bps.{商户号} 覆盖；0=免收");
        upsertIfAbsent("feebill.site_rent.auto_generate.enabled", "true",
                "场地租金月结自动出账（MA-278 拆开关：与流量费月结出账互不门控；租期校验由 MA-273 把关）");
        upsertIfAbsent("feebill.auto_generate.enabled", "false",
                "流量费月度自动出账开关：日扣模式下默认停用（避免重复计费）；true=回退人工月结模式");
        upsertIfAbsent("device.rental.monthly_bill.enabled", "false",
                "租金月度应收出账开关：日扣模式下默认停用（避免重复计费）；true=回退月结出账");
        upsertIfAbsent("merchant.overdue.lock_days", "7",
                "商户费用欠缴锁柜账龄阈值（天）：未结清费用里最老一行满该天数即锁柜，结清自动复机"
                        + "（2026-10-16 拍板：替代旧的金额阈值 lock_months；对标阿里云「欠费满 7 个自然日停服」）");
        upsertIfAbsent("merchant.wallet_arrears.alert_after_days", "90",
                "商户钱包欠款账龄告警阈值（天），0=关闭：负余额连续满该天数 ⇒ 日结执行记录 + 运营群告警。"
                        + "只读探针，不改余额/提现/柜机锁售（CB-086；默认 90 与佣金冲正 90 天追溯窗同尺）");
        upsertIfAbsent("merchant.wallet_arrears.lock_after_days", "90",
                "商户钱包欠款锁柜阈值（天），0=关闭锁柜（告警可独立保留）：负余额连续满该天数 ⇒ 名下"
                        + "未锁柜机停售（只锁未锁设备，不接管费用欠费锁），余额回到非负且无未结费用自动复机（CB-086）");
        upsertIfAbsent("line_route.chief_manager_ids", "0",
                "总线路负责人（user_info.userId，多个用英文逗号分隔，如 1001,1002）；0=未指定，可随时改指");
        upsertIfAbsent(MERCHANT_WITHDRAW_FEE_CAP_CENTS, "0",
                "商户提现手续费单笔封顶（分），0=不封顶（2026-10-16 拍板留 0：单笔上限 ¥10000/单日 ¥40000 "
                        + "已是天花板，6‰ 最多 ¥60，配 ¥25/¥50 封顶几乎永不触发=死参数；日后抬上限再配）");
        upsertIfAbsent(MERCHANT_WITHDRAW_SETTLE_UNLOCK_HOUR, "0",
                "商户 T+1 可提现解锁时刻（小时 0-23），默认 0=次日零点起可提。只影响提现闸门，不影响入账与账单展示；配 8 即次日 8 点起才可提");
        upsertIfAbsent(LINE_WITHDRAW_MIN_CENTS, "1000",
                "线长提现单笔下限（分），默认 ¥10；0=不限制");
        upsertIfAbsent(LINE_WITHDRAW_REVIEW_THRESHOLD_CENTS, "50000",
                "线长提现免审自动通过阈值（分），默认 ¥500；0=全部转人工审核");
        upsertIfAbsent(LINE_WITHDRAW_FEE_CENTS, "0", "线长提现手续费固定额（分）；0=免手续费");
        upsertIfAbsent(LINE_WITHDRAW_FEE_BPS, "0",
                "线长提现手续费比例（万分比，如 50=0.5%）；0=免手续费");
        upsertIfAbsent(LINE_WITHDRAW_MAX_CENTS, "1000000",
                "线长提现单笔上限（分），默认 ¥10000；0=不限制");
        upsertIfAbsent(LINE_WITHDRAW_DAILY_LIMIT_CENTS, "4000000",
                "线长提现单日累计上限（分），默认 ¥40000；0=不限制");
        upsertIfAbsent(LINE_WITHDRAW_FEE_CAP_CENTS, "0",
                "线长提现手续费单笔封顶（分），0=不封顶。行业参照：支付宝余额提现封顶 ¥25、拉卡拉提现封顶 ¥50");
        upsertIfAbsent(RECHARGE_BONUS_PERCENT, "0",
                "充值赠送比例（百分比，充 100 送 10 即填 10），0=关闭（不赠送）；赠送额按分向下取整");
        // ── 平台资金池（CB-033）：日检备付缓冲与归集核对容差 ──
        upsertIfAbsent(PLATFORM_FUND_PLAN_BUFFER_YUAN, "500",
                "平台资金池日检：备付缓冲（元）；余额 < 在途待付 + 该缓冲即告警「备付金缺口」");
        upsertIfAbsent(PLATFORM_FUND_RECON_TOLERANCE_YUAN, "10",
                "平台资金池日检：归集核对容差（元）；本月平台分成 vs 归集登记差异超过该值即告警");
        // ── 分账接收方上限（MA-389）：超过即不发微信分账请求，fail-closed ──
        upsertIfAbsent(PROFIT_SHARING_RECEIVER_MAX_PERCENT, "30",
                "微信分账单接收方比例上限（百分数，1-100）；商户分成占订单超过该比例时拒绝提交分账"
                        + "（服务商分账口径，CB-032 的 30% 待微信书面确认后可在此调整）；0/越界按 30 处理");
        // ── 设备租赁（CB-034）：欠租锁柜宽限天数 ──
        upsertIfAbsent(DEVICE_RENTAL_OVERDUE_LOCK_DAYS, "15",
                "租赁日检：租金账期结束后宽限天数，超过即自动欠租锁柜；0=账期结束即锁");
        upsertIfAbsent(BALANCE_REFUND_MAX_CENTS, "500000", "单次余额退款申请上限（分），默认 ¥5000；不允许 0，确需放宽请配置正数上限");
        upsertIfAbsent(BALANCE_REFUND_MIN_CENTS, "100", "单次余额退款申请下限（分），默认 ¥1；必须大于 0 且不超过当前上限");
        upsertIfAbsent(REFUND_AUTO_APPROVE_MAX_CENTS, "0",
                "余额退款自动审批上限（分），0=关闭（全部人工审核）；≤该上限的申请提交后由系统账号立即审批并原路退款，不进入审批流");
        upsertIfAbsent(FUND_CHANNEL_FEE_BPS, "60",
                "资金看板与无账单费用列时的通道费估算费率（万分比，60=0.6%）；账单实结优先，取值 0-1000，超界回落 60");
        upsertIfAbsent(PRICING_TIME_WINDOW_ENABLED, "false",
                "时段折扣总开关（默认关闭）；开启后指定时段内成交按比例打折");
        upsertIfAbsent(PRICING_TIME_WINDOW_START_HOUR, "0",
                "时段折扣起始小时（0-23，含）；与结束小时相同视为空窗口⇒不生效");
        upsertIfAbsent(PRICING_TIME_WINDOW_END_HOUR, "0",
                "时段折扣结束小时（0-23，不含）；小于起始小时表示跨零点窗口");
        upsertIfAbsent(PRICING_TIME_WINDOW_DISCOUNT_PERCENT, "0",
                "时段折扣比例（1-99）；0 或 ≥100 视为不生效（不白送）");
        upsertIfAbsent(PRICING_CLEARANCE_ENABLED, "false",
                "库存清仓折扣总开关（默认关闭）；开启后滞销库存按比例清仓");
        upsertIfAbsent(PRICING_CLEARANCE_STOCK_AGE_DAYS, "0",
                "滞销判定天数（>0 生效）；最早可售批次入库满该天数视为滞销，0 或负数=不生效");
        upsertIfAbsent(PRICING_CLEARANCE_DISCOUNT_PERCENT, "0",
                "清仓折扣比例（1-99）；0 或 ≥100 视为不生效；与时段折扣取更深者不叠加");
        upsertIfAbsent(DEVICE_OFFLINE_AUTO_LOCK_MINUTES, "10", "设备离线超时自动锁机分钟数, 0=关闭");
        // 字面写 "2" 而非 String.valueOf(...)：门禁 R0 要求 NUMBER 型注册表默认值是整数、
        // R5 要求 seed 字面与注册表 default 逐字相等 ⇒ 这里只能用字面量（与
        // DEFAULT_DEVICE_OFFLINE_THRESHOLD_MINUTES 保持一致，改动要同步两处）。
        upsertIfAbsent(DEVICE_OFFLINE_THRESHOLD_MINUTES, "2",
                "心跳超时判定离线的分钟数（默认 2，上限 30）；0/越界按默认 2 处理"
                        + "——注意与「离线自动锁机分钟数」是两件事");
        upsertIfAbsent(DEVICE_OFFLINE_MANUAL_UNLOCK_GRACE_MINUTES, "45",
                "人工解锁后离线自动锁机宽限分钟数, 0=无宽限");
        upsertIfAbsent(DEVICE_STABLE_ONLINE_AUTO_UNLOCK_ENABLED, FALSE,
                "设备恢复稳定在线后是否自动解锁起售（默认关闭）");
        upsertIfAbsent(DEVICE_STABLE_ONLINE_AUTO_UNLOCK_MINUTES,
                String.valueOf(DEFAULT_DEVICE_STABLE_ONLINE_AUTO_UNLOCK_MINUTES),
                "自动解锁前需保持稳定在线分钟数（默认 5）, 0=关闭");
        upsertIfAbsent(OTA_PROGRESS_ENABLED, "false",
                "OTA 升级进度上报（默认关闭）；开启后设备侧的下载/安装进度写入 ota_device_report");
        upsertIfAbsent(OPS_CONFIG_AUDIT_ENABLED, "true",
                "系统配置变更审计（默认开启）；每次改配置留版本历史与审计日志，可回滚。"
                        + "置 false 只关非资金键，资金阈值键族无视开关强制留痕");
        upsertIfAbsent(MERCHANT_INCIDENT_NOTIFY_COOLDOWN_MINUTES, "30",
                "柜机离线/停售即时通知冷却分钟数（同柜同类型），0=不冷却");
        upsertIfAbsent(DISPUTE_SLA_HOURS, "48", "争议工单 SLA 处理时限（小时）");
        upsertIfAbsent(DISPUTE_SLA_REMINDER_HOURS, "12", "争议 SLA 到期前提醒提前量（小时）");
        upsertIfAbsent(DISPUTE_SLA_WEBHOOK, "", "争议 SLA 提醒/逾期推送 Webhook URL（留空不推送）");
        // P3-4 争议超时自动免单：调参与总开关都在本页（即时生效），env 只作兜底默认。
        // 🔴 seed 用**小写字面量** "false" 而非 FALSE 常量，才能与注册表 default 逐字对齐并保持 type=BOOLEAN（门禁 R5）。
        upsertIfAbsent(DISPUTE_AUTO_WAIVE_ENABLED, "false",
                "争议超时自动免单总开关：false=仍照常扫描但一律不免单（台账记「候选 N/免单 0」）；"
                        + "true=按下方阈值自动免单。与「系统→定时任务」的 dispute-auto-waive 开关分工："
                        + "那边关掉=整个任务不跑（无扫描无留痕），这边关掉=跑但不放钱");
        upsertIfAbsent(DISPUTE_AUTO_WAIVE_HOURS, "72",
                "争议超时自动免单：OPEN 未认领超时单免单阈值（小时）");
        upsertIfAbsent(DISPUTE_AUTO_WAIVE_MAX_PER_ROUND, "50",
                "争议超时自动免单：单轮最多免单张数");
        upsertIfAbsent(DISPUTE_AUTO_WAIVE_PER_USER_MAX, "3",
                "争议超时自动免单：滚动窗口内单用户自动免单次数上限");
        upsertIfAbsent(DISPUTE_AUTO_WAIVE_PER_USER_WINDOW_DAYS, "7",
                "争议超时自动免单：单用户防薅统计滚动窗口（天）");
        upsertIfAbsent(OPS_ALERT_FEISHU_WEBHOOK, "",
                "运营告警：飞书自定义机器人 Webhook URL（留空不推送）");
        upsertIfAbsent(OPS_ALERT_FEISHU_SIGN_SECRET, "",
                "运营告警：飞书机器人签名密钥（仅勾选「签名校验」时必填，留空则不签名）");
        upsertIfAbsent(OPS_ALERT_DINGTALK_WEBHOOK, "", "运营告警：钉钉机器人 Webhook URL（留空不推送）");
        upsertIfAbsent(OPS_ALERT_WECOM_WEBHOOK, "", "运营告警：企业微信机器人 Webhook URL（留空不推送）");
        upsertIfAbsent(OPS_ALERT_WEBHOOK, "", "运营告警：通用 JSON Webhook URL（留空不推送）");
        upsertIfAbsent(OPS_ALERT_ESCALATION_ENABLED, FALSE,
                "P0 告警升级链开关（聊天渠道未送达时改打短信/电话给值班人）；默认关");
        upsertIfAbsent(OPS_ALERT_ESCALATION_TYPES,
                "DISPUTE_SLA_OVERDUE,PAYSCORE_ORDER_REFUND_REQUIRED,WECHAT_REFUND_ABNORMAL,"
                        + "PROFIT_SHARING_RETURN_FAILED,INVOICE_FULL_REFUND_RED_INVERSE",
                "需要升级的告警类型（逗号分隔），留空表示全类型；仅对投递失败的告警生效");
        // ⚠️ 示例里的姓名/手机号用**占位符**而非具体人名（原为「张三 / 138...」）：
        //    该描述会直接渲染在「告警规则」页的字段说明上，假人名会让运营误以为已配好值班人。
        //    🔴 upsertIfAbsent 只补「全新安装」缺的行；既有环境该行描述不会自动更新
        //    ⇒ 必须**同时**用 refreshDescriptionIfPresent 纠历史库（这就是它的用途，
        //       先例见下方 ops.log_retention.points_months「把历史库里那条误导性描述刷成已废弃」）。
        upsertIfAbsent(OPS_ALERT_ONCALL_ROSTER, "",
                "值班表 JSON：[{\"name\":\"值班人姓名\",\"phone\":\"手机号\",\"days\":[1,2,3,4,5],"
                        + "\"startHour\":9,\"endHour\":18}]；留空=无值班人=不升级");
        refreshDescriptionIfPresent(OPS_ALERT_ONCALL_ROSTER,
                "值班表 JSON：[{\"name\":\"值班人姓名\",\"phone\":\"手机号\",\"days\":[1,2,3,4,5],"
                        + "\"startHour\":9,\"endHour\":18}]；留空=无值班人=不升级");
        upsertIfAbsent(OPS_ALERT_ESCALATION_SMS_WEBHOOK, "",
                "告警升级一级：短信网关 Webhook URL（留空跳过；载荷 phoneNumber/message）");
        upsertIfAbsent(OPS_ALERT_ESCALATION_PHONE_WEBHOOK, "",
                "告警升级二级：电话外呼网关 Webhook URL（留空跳过；短信失败后才会走到这里）");
        upsertIfAbsent("ops.log_retention.notify_months", "6", "通知日志保留月数，0=不清理");
        upsertIfAbsent("ops.log_retention.temperature_days", "90",
                "设备温度读数日志保留天数，0=不清理（GrowthLogArchiveScheduler 读取）");
        upsertIfAbsent("ops.log_retention.points_months", "12",
                "【已废弃·请勿使用】积分流水是账本组成部分，禁止删除（见 GrowthLogArchiveScheduler）");
        // 扩展功能域（默认全关 = 维持现状）。🔴 seed 用**小写字面量**而非 FALSE 常量：
        // 门禁的 R5 比的是「解析出的真值」，而 `FALSE` 是 private 常量、解析会退化成原文 "FALSE"，
        // 那样注册表就得写成 type=TEXT / default="FALSE" 才不红（既有 settlement.empty_auto_* 就是这种
        // 历史形态）。用字面量才能保持 type=BOOLEAN（运营台渲染成开关而不是文本框）。
        upsertIfAbsent(CONSUMER_ORDER_SEARCH_ENABLED, "false",
                "消费端：订单列表关键字搜索入口（默认关闭）");
        upsertIfAbsent(CONSUMER_COUPON_ENTRY_ENABLED, "false",
                "消费端：券包入口前置到首页（默认关闭；关闭时仅「我的」页有入口）");
        upsertIfAbsent(MERCHANT_CHARTS_ENABLED, "false",
                "商户端：经营分析趋势/构成图（默认关闭；关闭时维持纯数字与列表）");
        upsertIfAbsent(CONSUMER_PRODUCT_DETAIL_ENABLED, "false",
                "消费端：本柜商品详情弹层（默认关闭；关闭时仅展示商品卡片摘要）");
        upsertIfAbsent(CONSUMER_AD_BANNER_ENABLED, "false",
                "消费端：首页推广位（默认关闭；关闭时首页不渲染该位置。开启后按 自有投放 → 腾讯广告 → 占位图 渲染）");
        upsertIfAbsent(CONSUMER_WX_AD_ENABLED, "false",
                "消费端：首页推广位接腾讯流量主广告（默认关闭；需先开通流量主并创建广告位）");
        upsertIfAbsent(CONSUMER_WX_AD_UNIT_ID, "",
                "消费端：腾讯流量主广告单元 ID（adunit- 开头；留空则不渲染广告）");
        upsertIfAbsent(CONSUMER_PAY_CHANNEL_SELECT_ENABLED, "false",
                "消费端：结算页主动选择支付方式（默认关闭；关闭时「去支付」直接补缴，渠道由服务端自动决策）");
        upsertIfAbsent(OPS_SCAN_DOOR_OPEN_MINUTES, "10", "柜门开启超时告警分钟数");
        upsertIfAbsent(OPS_SCAN_RECOGNITION_STUCK_MINUTES, "3", "识别卡点告警分钟数");
        upsertIfAbsent(OPS_SCAN_SETTLEMENT_STUCK_MINUTES, "3", "结算卡点告警分钟数");
        upsertIfAbsent(OPS_BRAND_TITLE, "AI开门柜", "运营后台品牌标题（登录页主标题）");
        upsertIfAbsent(OPS_BRAND_SUBTITLE, "运营管理系统", "运营后台副标题（登录页副文案）");
        upsertIfAbsent(OPS_BRAND_SIDEBAR_TITLE, "AI开门柜运营", "侧栏展开时的品牌文案");
        upsertIfAbsent(OPS_BRAND_LOGO_URL, "", "品牌标志图片地址（留空则用标题末字）");
        upsertIfAbsent(REPLENISHMENT_COMPLETE_REQUIRE_EVIDENCE, "true",
                "商户端完成补货是否必须上传现场凭证照片；false=可跳过（仍可上传）");
        upsertIfAbsent(REPLENISHMENT_CHECK_IN_REQUIRE_LOCATION, "true",
                "柜机已配置坐标时签到是否必须带定位；false=允许空定位签到");
        upsertIfAbsent(REPLENISHMENT_CHECK_IN_MAX_DISTANCE_M, "500",
                "签到距柜机最大允许距离（米）；≤0=关闭距离校验");
        upsertIfAbsent(REPLENISHMENT_COMPLETE_REQUIRE_DOOR, "true",
                "商户端完成补货是否必须先补货开门；false=可跳过");
        // ── 可观测性（P0-6）：追踪的运行期开关与端点。留空=跟随/不用，零行为变化 ──
        upsertIfAbsent(OPS_OBSERVABILITY_TRACING_ENABLED, "",
                "分布式追踪运行期开关: true/1=强制开, false/0=强制关(压过 OTLP_ENDPOINT), 留空=跟随端点");
        upsertIfAbsent(OPS_OBSERVABILITY_OTLP_ENDPOINT, "",
                "OTLP 导出端点，如 http://tempo:4318/v1/traces（容器间走服务名）；留空回退环境变量 OTLP_ENDPOINT");
        // ── 补齐原先「代码里读、却没 seed」的键：不补则运营台看不到，等于假可配置 ──
        upsertIfAbsent(OPS_DEMO_DATA_BANNER, "true", "运营台是否显示「演示数据」横幅（仅 mock 支付模式生效）");
        upsertIfAbsent(RISK_AUTO_CLEAR_INFO_HOURS, "72",
                "风控自动处置：INFO 级事件超该小时数自动清除, 0=关闭");
        upsertIfAbsent(RISK_AUTO_ACK_WARN_HOURS, "168",
                "风控自动处置：WARN 级事件超该小时数自动转待确认(ACK), 0=关闭");
        // 兼容旧默认值中的英文 OPS / 损坏的副标题（历史编码写成 ??????）
        repository.findById(OPS_BRAND_SIDEBAR_TITLE).ifPresent(row -> {
            if ("AI开门柜 OPS".equals(row.getConfigValue())) {
                row.setConfigValue("AI开门柜运营");
                row.setDescription("侧栏展开时的品牌文案");
                row.setUpdatedAt(Instant.now());
                repository.save(row);
                configCache.remove(OPS_BRAND_SIDEBAR_TITLE); // P3-7：bootstrap 写后失效，避免 30s TTL 内读到旧值
            }
        });
        repository.findById(OPS_BRAND_SUBTITLE).ifPresent(row -> {
            String v = row.getConfigValue();
            if (v != null && !v.isBlank() && v.chars().allMatch(c -> c == '?')) {
                row.setConfigValue("运营管理系统");
                row.setDescription("运营后台副标题（登录页副文案）");
                row.setUpdatedAt(Instant.now());
                repository.save(row);
                configCache.remove(OPS_BRAND_SUBTITLE); // P3-7：bootstrap 写后失效，避免 30s TTL 内读到旧值
            }
        });
        repository.findById(OPS_BRAND_LOGO_URL).ifPresent(row -> {
            if (row.getDescription() != null && row.getDescription().contains("Logo URL")) {
                row.setDescription("品牌标志图片地址（留空则用标题末字）");
                row.setUpdatedAt(Instant.now());
                repository.save(row);
                configCache.remove(OPS_BRAND_LOGO_URL); // P3-7：bootstrap 写后失效，避免 30s TTL 内读到旧值
            }
        });
        refreshDescriptionIfPresent(REPLENISHMENT_CHECK_IN_REQUIRE_LOCATION,
                "柜机已配置坐标时签到是否必须带定位；false=允许空定位签到");
        refreshDescriptionIfPresent(REPLENISHMENT_CHECK_IN_MAX_DISTANCE_M,
                "签到距柜机最大允许距离（米）；≤0=关闭距离校验");
        refreshDescriptionIfPresent(REPLENISHMENT_COMPLETE_REQUIRE_DOOR,
                "商户端完成补货是否必须先补货开门；false=可跳过");
        upsertIfAbsent(CHECKOUT_PREAUTH_CENTS,
                String.valueOf(com.aicabinet.common.constants.CabinetConstants.MIN_BALANCE_CENTS),
                "消费者开门预授权冻结金额(分)");
        refreshDescriptionIfPresent(OPS_SUPPORT_EMAIL,
                "运营支持邮箱（下发 C 端公开配置 supportEmail）");
        refreshDescriptionIfPresent(SETTLEMENT_MIN_CONFIDENCE,
                "自动结算最低整体识别置信度（低于则触发人工审；单品另看 SKU 扣款阈值）");
        refreshDescriptionIfPresent(DISPUTE_AUTO_OPEN,
                "识别低置信是否自动开争议工单；false 时仍结算但记日志（空车/超时等安全路径不受影响）");
        // 把历史库里那条误导性描述刷成「已废弃」：原描述承诺的「积分日志清理」永远不会发生，
        // 与 GrowthLogArchiveScheduler「积分流水禁止 DELETE」的账本约束冲突。
        refreshDescriptionIfPresent("ops.log_retention.points_months",
                "【已废弃·请勿使用】积分流水是账本组成部分，禁止删除（见 GrowthLogArchiveScheduler）");
        // 2026-10-16 F-2 拍板：欠费锁柜判据从「金额阈值（月费×倍数）」改为「账龄天数」，
        // 旧 key 不再被读取（判据见 MerchantDailyIncomeNotifyScheduler#lockDaysThreshold）。
        refreshDescriptionIfPresent("merchant.overdue.lock_months",
                "【已废弃·请勿使用】欠费锁柜判据已改为账龄天数 merchant.overdue.lock_days（默认 7 天）");
        // 2026-10-20 消息触达渠道开关进运营台（原 NOTIFY_* 环境变量口径退役，环境变量仅在
        // seed 尚未落库的极端窗口作兜底——见 NotifyChannelSwitchService）。
        upsertIfAbsent(NOTIFY_WECHAT_ENABLED, "false",
                "微信订阅消息通知总开关（消费者/商户端订阅消息）。用户需已授权订阅才收得到；"
                        + "取代环境变量 NOTIFY_WECHAT_ENABLED");
        upsertIfAbsent(NOTIFY_SMS_ENABLED, "false",
                "🔴 欠款催缴短信总闸（V326）：三道门全开才发（① 本开关 ② 模板 channels 含 SMS "
                        + "③ 该模板在 notification_template.aliyun_template_code 登记了阿里云 CODE）");
        upsertIfAbsent(NOTIFY_ASYNC_ENABLED, "false",
                "通知异步派发（Kafka）；关闭时同步发送，会占用请求线程");
        // 短信到达率巡检（C 档）：默认关（阿里云回执仅保留最近几天 + 当前无真实发送量）。
        // 🔴 seed 字面量必须与 ops/feature-flags.json 的 default 逐字相等（门禁 R5），
        // 且 NUMBER 型的 default 必须是整数串（R0）——所以阈值用「百分比整数 20」而不是 0.2。
        upsertIfAbsent(SMS_DELIVERY_PROBE_ENABLED, "false",
                "短信到达率巡检总开关：开=每小时按 (号码,发送日) 拉阿里云 QuerySendDetails，"
                        + "聚合送达/发送中/失败并超阈值告警；关=不外呼、不判定。"
                        + "与「系统→定时任务」的 sms-delivery-probe 开关分工：那边关掉=整个任务不跑（无执行记录），"
                        + "这边关掉=任务跑但不查询");
        upsertIfAbsent(SMS_DELIVERY_PROBE_FAIL_ALERT_PERCENT, "20",
                "失败占比告警阈值（整数百分比）：聚合失败占比严格大于该值才告警"
                        + "（判定用精确比率，20.83% 取整成 20% 会漏报）；受 min_sample 保护");
        upsertIfAbsent(SMS_DELIVERY_PROBE_LOOKBACK_DAYS, "3",
                "回查窗口（天）：代码夹在 1..6，超过阿里云回执保留期查不到东西");
        upsertIfAbsent(SMS_DELIVERY_PROBE_MIN_SAMPLE, "5",
                "最小样本量：窗口内回执行数低于该值本轮不判定（避免 1 条失败＝100% 的噪音告警）");
        // 2026-10-20 邮件告警渠道（SMTP 手写客户端，零依赖）：enabled 只控制参与分发，
        // host/user/pass/to 四项全非空才算配置完成；授权码=邮箱「三方客户端安全密码」。
        upsertIfAbsent(OPS_ALERT_EMAIL_ENABLED, "false",
                "运营告警邮件渠道开关：开=有告警时向 ops.alert.email.to 发邮件（与飞书/钉钉/企微/webhook 并存）");
        upsertIfAbsent(OPS_ALERT_EMAIL_SMTP_HOST, "smtp.qiye.aliyun.com",
                "告警邮件 SMTP 服务器：阿里企业邮箱 smtp.qiye.aliyun.com，个人 @aliyun.com 用 smtp.aliyun.com");
        upsertIfAbsent(OPS_ALERT_EMAIL_SMTP_PORT, "465",
                "告警邮件 SMTP 端口（SSL 直连，465）");
        upsertIfAbsent(OPS_ALERT_EMAIL_USERNAME, "",
                "告警邮件发件账号（同时作为 MAIL FROM），如 dengwu.wang@easygovm.com");
        upsertIfAbsent(OPS_ALERT_EMAIL_PASSWORD, "",
                "告警邮件 SMTP 授权码=邮箱「三方客户端安全密码」（敏感：非登录密码，泄露可在邮箱设置里删除重生成）");
        upsertIfAbsent(OPS_ALERT_EMAIL_TO, "",
                "告警收件邮箱（多个英文逗号分隔，如 oncall@easygovm.com,dengwu.wang@easygovm.com）");
        upsertIfAbsent(OPS_ALERT_ESCALATION_SMS_ALIYUN_TEMPLATE, "",
                "P0 升级短信级：直连阿里云的模板 CODE（留空=不启用，回退 escalation_sms_webhook 网关）。"
                        + "模板变量须为 title(事项,20字内)/time(时间)，发送侧自动截断");
    }

    private void refreshDescriptionIfPresent(String key, String description) {
        repository.findById(key).ifPresent(row -> {
            if (description.equals(row.getDescription())) {
                return;
            }
            row.setDescription(description);
            row.setUpdatedAt(Instant.now());
            repository.save(row);
            configCache.remove(key); // P3-7：bootstrap 写后失效
        });
    }

    private void upsertIfAbsent(String key, String value, String description) {
        if (!repository.existsById(key)) {
            SystemConfig config = new SystemConfig();
            config.setConfigKey(key);
            config.setConfigValue(value);
            config.setDescription(description);
            config.setUpdatedAt(Instant.now());
            repository.save(config);
            configCache.remove(key); // P3-7：bootstrap 写后失效
        }
    }

    /** 敏感配置的脱敏占位：查询返回它；写入收到它表示保持原值。 */
    public static final String MASKED_VALUE = "******";

    /** 密码/密钥/令牌类键：这些值不得经列表接口或审计历史明文外泄。 */
    static boolean isSensitiveKey(String key) {
        if (key == null) return false;
        String k = key.toLowerCase(java.util.Locale.ROOT);
        return k.contains("password")
                || k.contains("secret")
                || k.contains("token")
                || k.contains("access_key")
                || k.contains("private_key")
                || k.contains("webhook");
    }

    static String maskValue(String key, String value) {
        return isSensitiveKey(key) && value != null && !value.isBlank() ? MASKED_VALUE : value;
    }

    private static SystemConfigDto toDto(SystemConfig config) {
        return new SystemConfigDto(
                config.getConfigKey(),
                maskValue(config.getConfigKey(), config.getConfigValue()),
                config.getDescription(),
                config.getUpdatedAt()
        );
    }
}
