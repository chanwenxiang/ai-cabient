package com.aicabinet.trade.service;
import com.aicabinet.common.constants.CabinetConstants;

import com.aicabinet.trade.domain.SysDictData;
import com.aicabinet.trade.domain.SysDictType;
import com.aicabinet.trade.mapper.SysDictDataMapper;
import com.aicabinet.trade.mapper.SysDictTypeMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Seeds sys_dict_* from the same baseline as packages/shared-dict when empty.
 */
@Component
public class SysDictBootstrap implements ApplicationRunner {
    private static final String DEVICE_OFFLINE = "DEVICE_OFFLINE";
    private static final String STATUS_IN_PROGRESS = "IN_PROGRESS";
    private static final String PROCESSING = "PROCESSING";
    private static final String STATUS_COMPLETED = "COMPLETED";
    private static final String STATUS_CANCELLED = "CANCELLED";
    private static final String LOW_STOCK = "LOW_STOCK";
    private static final String INACTIVE = "INACTIVE";
    private static final String RECEIVED = "RECEIVED";
    private static final String STATUS_REJECTED = "REJECTED";
    private static final String STATUS_PENDING = "PENDING";
    private static final String CREATED = "CREATED";
    private static final String DISPUTE = "DISPUTE";
    private static final String PAYMENT = "PAYMENT";
    private static final String STATUS_CLOSED = "CLOSED";
    private static final String STATUS_NORMAL = "NORMAL";
    private static final String OTHER = "OTHER";


    private static final Logger log = LoggerFactory.getLogger(SysDictBootstrap.class);

    private final SysDictTypeMapper typeRepository;
    private final SysDictDataMapper dataRepository;
    private final JdbcTemplate jdbcTemplate;

    public SysDictBootstrap(SysDictTypeMapper typeRepository, SysDictDataMapper dataRepository,
                            JdbcTemplate jdbcTemplate) {
        this.typeRepository = typeRepository;
        this.dataRepository = dataRepository;
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        jdbcTemplate.queryForList(
                "SELECT pg_advisory_xact_lock(hashtext('aicabinet:sys_dict_bootstrap'))");
        if (typeRepository.count() == 0) {
            int sort = 1;
            for (Map.Entry<String, SeedType> entry : seedCatalog().entrySet()) {
                SysDictType type = new SysDictType();
                type.setDictType(entry.getKey());
                type.setDictName(entry.getValue().name());
                type.setStatus(CabinetConstants.PROMOTION_STATUS_ACTIVE);
                type.setSortOrder(sort++);
                typeRepository.save(type);
                int itemSort = 1;
                for (Map.Entry<String, String> item : entry.getValue().items().entrySet()) {
                    SysDictData data = new SysDictData();
                    data.setDictType(entry.getKey());
                    data.setDictValue(item.getKey());
                    data.setDictLabel(item.getValue());
                    data.setSortOrder(itemSort++);
                    data.setStatus(CabinetConstants.PROMOTION_STATUS_ACTIVE);
                    dataRepository.save(data);
                }
            }
            log.info("Seeded {} dict types", typeRepository.count());
        }
        // Incremental: new types/items after first seed (keep DB in sync with shared-dict baseline).
        for (String dictType : seedCatalog().keySet()) {
            ensureMissingDictType(dictType);
            ensureMissingDictItems(dictType);
        }
    }

    private void ensureMissingDictType(String dictType) {
        if (typeRepository.findByDictType(dictType).isPresent()) {
            return;
        }
        SeedType seed = seedCatalog().get(dictType);
        if (seed == null) {
            return;
        }
        int sort = (int) typeRepository.count() + 1;
        SysDictType type = new SysDictType();
        type.setDictType(dictType);
        type.setDictName(seed.name());
        type.setStatus(CabinetConstants.PROMOTION_STATUS_ACTIVE);
        type.setSortOrder(sort);
        typeRepository.save(type);
        int itemSort = 1;
        for (Map.Entry<String, String> item : seed.items().entrySet()) {
            SysDictData data = new SysDictData();
            data.setDictType(dictType);
            data.setDictValue(item.getKey());
            data.setDictLabel(item.getValue());
            data.setSortOrder(itemSort++);
            data.setStatus(CabinetConstants.PROMOTION_STATUS_ACTIVE);
            dataRepository.save(data);
        }
        log.info("Seeded missing dict type {}", dictType);
    }

    private void ensureMissingDictItems(String dictType) {
        SeedType seed = seedCatalog().get(dictType);
        if (seed == null) {
            return;
        }
        int added = 0;
        int sort = (int) dataRepository.countByDictType(dictType) + 1;
        for (Map.Entry<String, String> item : seed.items().entrySet()) {
            if (dataRepository.findByDictTypeAndDictValue(dictType, item.getKey()).isPresent()) {
                continue;
            }
            SysDictData data = new SysDictData();
            data.setDictType(dictType);
            data.setDictValue(item.getKey());
            data.setDictLabel(item.getValue());
            data.setSortOrder(sort++);
            data.setStatus(CabinetConstants.PROMOTION_STATUS_ACTIVE);
            dataRepository.save(data);
            added++;
        }
        if (added > 0) {
            log.info("Added {} missing dict items for {}", added, dictType);
        }
    }

    private record SeedType(String name, Map<String, String> items) {}

    /** MA-079：代码内置字典类型（OrgService 等以它为写入白名单），运营台不得硬删。 */
    public static boolean isBuiltinDictType(String dictType) {
        return dictType != null && seedCatalog().containsKey(dictType.trim().toLowerCase());
    }

    /**
     * 代码内置字典项（种子基线）：运营台不得硬删——删了重启也会被 ensureMissingDictItems
     * 以 ACTIVE 复活（假删除），且历史数据标签/白名单随之丢失；确需下线请改状态为停用。
     */
    public static boolean isBuiltinDictItem(String dictType, String dictValue) {
        if (dictType == null || dictValue == null) {
            return false;
        }
        SeedType seed = seedCatalog().get(dictType.trim().toLowerCase());
        return seed != null && seed.items().containsKey(dictValue.trim().toUpperCase());
    }

    private static Map<String, SeedType> seedCatalog() {
        Map<String, SeedType> map = new LinkedHashMap<>();
        map.put("device_type", t("设备类型", m("AI_CABINET_V1", "AI智能柜 V1")));
        map.put("session_state", t("会话状态", m(
                CREATED, "已创建", "OPENING", "开门中", "SHOPPING", "购物中",
                "RECOGNIZING", "识别商品中", "WAITING_UPLOAD", "录像上传中", "SETTLING", "结算中",
                STATUS_COMPLETED, "已完成", "DISPUTED", "待审核", CabinetConstants.ORDER_STATUS_FAILED, "失败", STATUS_CANCELLED, "已取消")));
        map.put("upload_status", t("上传状态", m(
                "NONE", "无需上传", "LOCAL_QUEUED", "待上传", "UPLOADING", "上传中",
                "UPLOADED", "已上传", CabinetConstants.ORDER_STATUS_FAILED, "上传失败")));
        map.put("dispute_status", t("争议状态", m("OPEN", "待审核", "RESOLVED", "已结案", STATUS_CLOSED, "已关闭")));
        map.put("dispute_category", t("争议分类", m(
                "USER_APPEAL", "用户申诉", "RECOGNITION", "识别争议", "VIDEO_MISSING", "录像缺失",
                PAYMENT, "支付相关", "INVENTORY", "库存相关", "BILL", "账单争议", OTHER, "其他")));
        map.put("dispute_priority", t("争议优先级", m(
                "LOW", "低", STATUS_NORMAL, "普通", "HIGH", "高", "URGENT", "紧急")));
        map.put("pay_channel", t("支付渠道", m(
                "WECHAT", "微信", "ALIPAY", "支付宝", "PAYSCORE", "微信支付分", "MOCK", "其他", "BALANCE", "余额", "UNKNOWN", "未知")));
        map.put("split_status", t("分账状态", m(
                STATUS_PENDING, "待处理", "LEDGER_ONLY", "仅记账", "ACCRUED", "待分账",
                "WECHAT_SUBMITTED", "已提交", "WECHAT_FAILED", "失败",
                "SUCCESS", "成功", "SETTLED", "已完结", "VOIDED", "已冲正")));
        map.put("merchant_status", t("商户状态", m(CabinetConstants.PROMOTION_STATUS_ACTIVE, "正常", INACTIVE, "停用", STATUS_PENDING, "待审核")));
        map.put("online_status", t("在线状态", m("ONLINE", "在线", "OFFLINE", "离线", "UNKNOWN", "未知")));
        // V675：device_info.power_supply_status 纳入三方对齐（NULL=无电源信号，不入字典族）。
        map.put("device_power_supply_status", t("设备供电状态", m("MAINS", "市电供电", "BATTERY", "备用电池")));
        map.put("device_lifecycle", t("设备生命周期", m(
                "IDLE", "未投放", "INBOUND", "入库", "DEPLOYED", "投放", "RETURNING", "返厂中", "RETIRED", "退役")));
        map.put("device_coop_mode", t("设备合作方式", m(
                "SELF", "自营", "FRANCHISE", "加盟", "CONSIGN", "联营")));
        // 无 CLOSED：RepairTicketService 状态机写不出 CLOSED，该值是后台筛选里的幽灵选项（MA-146，V438 删库行）
        map.put("repair_ticket_status", t("维修工单状态", m(
                "OPEN", "待处理", STATUS_IN_PROGRESS, "处理中", "DONE", "已完成",
                STATUS_CANCELLED, "已取消")));
        map.put("repair_ticket_source", t("维修工单来源", m(
                "OPS", "平台创建", "MERCHANT", "商户申请")));
        map.put("line_manager_status", t("线长状态", m(CabinetConstants.PROMOTION_STATUS_ACTIVE, "启用", CabinetConstants.SKU_STATUS_DISABLED, "停用")));
        map.put("announcement_status", t("公告状态", m(
                CabinetConstants.PROMOTION_STATUS_DRAFT, "草稿", "PUBLISHED", "已发布", "ARCHIVED", "已归档",
                "DELETED", "已删除")));
        map.put("announcement_audience", t("公告受众", m(
                "ALL", "全部用户", "MERCHANT", "商户", "CONSUMER", "消费者")));
        map.put("promotion_type", t("营销活动类型", m(
                "FULL_REDUCE", "满减", "DISCOUNT", "折扣", "BUY_GIFT", "买赠", "SECOND_HALF", "第二件半价",
                "NEW_USER", "新客", "POINTS", "积分",
                // CB-082 v1：SKU 级活动（定价引擎可执行）
                "SKU_REDUCE", "商品立减", "SKU_DISCOUNT", "商品折扣", "SKU_FIXED_PRICE", "一口价")));
        map.put("promotion_placement_position", t("活动展示位", m(
                "BANNER", "轮播横幅", "POPUP_BEFORE_OPEN", "开门前弹窗", "POPUP_AFTER_CLOSE", "关门后弹窗")));
        map.put("coupon_type", t("优惠券类型", m(
                "AMOUNT_OFF", "满减券", "PERCENT_OFF", "折扣券",
                "FREE_SHIPPING", "免运费", "EXCHANGE", "兑换券")));
        map.put("enable_status", t("启用状态", m(
                CabinetConstants.PROMOTION_STATUS_ACTIVE, "启用", INACTIVE, "停用", "ENDED", "已结束")));
        // R20 P3-1：纯启用/停用通用族（仅 ACTIVE/INACTIVE，不含 ENDED 别名），供无专用族的启用停用列复用；
        // 不能复用 enable_status（MA-146 一型两义 DRAFT/STOPPED 别名导致两端口键集不相等，门禁会红）。
        map.put("active_inactive_status", t("启用/停用", m(
                CabinetConstants.PROMOTION_STATUS_ACTIVE, "启用", INACTIVE, "停用")));
        // R20 P3-1 第 11 批：user_info 账号状态专用三值族。DELETED=AU-149 账号注销匿名化（AccountService 写入，
        // AuthService 登录闸门拒绝）；不入 active_inactive_status 通用族——通用族仅两值，硬塞会把「注销」与「停用」混进同一语义池。
        map.put("user_account_status", t("账号状态", m(
                CabinetConstants.PROMOTION_STATUS_ACTIVE, "正常", INACTIVE, "停用", "DELETED", "已注销")));
        // R20 P3-1 第 13 批：审批链两列域不同（instance 无 SKIPPED，task 有）——R2 要求 CHECK 与族字面相等，必须分族，不为凑数放宽。
        // V663：cancelPending 新增 CANCELLED 写点（业务单作废同步取消待审批实例），族与 CHECK 同步扩域；
        // 此前族/CHECK 均无 CANCELLED，待审批采购单取消必撞约束回滚且只回泛化校验文案。
        map.put("approval_instance_status", t("审批单状态", m(
                STATUS_PENDING, "待审批", "APPROVED", "已通过", "REJECTED", "已驳回",
                STATUS_CANCELLED, "已取消")));
        map.put("approval_task_status", t("审批任务状态", m(
                STATUS_PENDING, "待审批", "APPROVED", "已通过", "SKIPPED", "已跳过", "REJECTED", "已驳回")));
        // R20 P3-1 第 13 批：用户券状态（发放 UNUSED / 核销 USED / 过期任务 EXPIRED / 退款回滚 UNUSED；
        // V621 原单退款冻结积分兑出的未用券 FROZEN，不可核销）。
        map.put("coupon_status", t("用户券状态", m(
                CabinetConstants.COUPON_STATUS_UNUSED, "待使用", CabinetConstants.COUPON_STATUS_USED, "已使用", CabinetConstants.COUPON_STATUS_EXPIRED, "已过期",
                "FROZEN", "已冻结", "REVOKED", "已撤销")));
        // R20 P3-1 第 14 批：OTA 发布/设备升级进度（升级域=OtaService ALLOWED_PROGRESS_STATUS 白名单，
        // normalizeProgressStatus 对白名单外 fail-closed 抛错，设备自由文本入不了库）；通知发送域含投递失败留痕。
        map.put("ota_release_status", t("OTA 发布状态", m(
                "DRAFT", "草稿", "PUBLISHED", "已发布", "UNPUBLISHED", "已下架")));
        map.put("ota_upgrade_status", t("OTA 升级状态", m(
                "IDLE", "未开始", "DOWNLOADING", "下载中", "INSTALLING", "安装中", "SUCCESS", "成功", "FAILED", "失败")));
        map.put("notification_log_status", t("通知发送状态", m(
                "SENT", "已发送", "FAILED", "投递失败", "CLOSED", "已关闭")));
        // R20 P3-1 第 15 批：线路链（V133/V358 重建后的新模型）。line_device {ACTIVE,INACTIVE} 恰等
        // active_inactive_status 通用族（bind=ACTIVE/unbind=INACTIVE）直接复用；读侧遗留 BOUND 为 V129 前旧表
        // 死值容忍（无写点，CHECK 不影响读）。
        map.put("line_route_status", t("线路状态", m(
                "ACTIVE", "启用中", "ARCHIVED", "已归档")));
        map.put("line_route_member_status", t("线路成员状态", m(
                "ACTIVE", "在册")));
        map.put("warehouse_inbound_status", t("入库单状态", m(
                "COMPLETED", "已完成")));
        // H-03/H-04（V647）：调拨单 / 危险配置复核单状态此前无字典族，前端借别族标签、
        // PARTIALLY_RECEIVED / BREAK_GLASS_PENDING 显示裸码；且两列 VARCHAR(16) 写不进长值。
        // 扩列宽 + CHECK 后纳入 status-enum-parity 三方对齐，防再漂移。
        map.put("warehouse_transfer_status", t("调拨单状态", m(
                CabinetConstants.PROMOTION_STATUS_DRAFT, "草稿", "SHIPPED", "已发运",
                "PARTIALLY_RECEIVED", "部分收货", RECEIVED, "已收货", STATUS_CANCELLED, "已取消")));
        map.put("system_config_change_status", t("配置复核单状态", m(
                STATUS_PENDING, "待复核", "APPROVED", "已批准", "REJECTED", "已驳回",
                "EXPIRED", "已过期", "WITHDRAWN", "已撤回", "BREAK_GLASS_PENDING", "破窗待生效")));
        // L-15（V649）：月结调整单（V640 CHECK 未登记）/ 调拨在途账（V617 无状态 CHECK）
        // 此前无字典族，纳入 status-enum-parity 三方对齐防再漂移。
        map.put("settlement_bill_adjustment_status", t("月结调整单状态", m(
                STATUS_PENDING, "待审批", "APPROVED", "已通过", "REJECTED", "已驳回",
                STATUS_CANCELLED, "已取消")));
        map.put("warehouse_transfer_in_transit_status", t("调拨在途账状态", m(
                "IN_TRANSIT", "在途", "PARTIALLY_RECEIVED", "部分收货",
                RECEIVED, "已收货", "CLOSED", "已结清")));
        // R20 P3-1 第 19 批（CI 红灯）：10 份存量迁移的 13 个状态列 CHECK 最后定义未登记，
        // 三方对齐全盲；V651 同值域 NOT VALID 前向重建后纳入，文案取自各迁移 COMMENT。
        map.put("notification_dispatch_outbox_status", t("通知下发队列状态", m(
                STATUS_PENDING, "待投递", "FAILED", "失败退避", "SENT", "已投递", "DEAD", "重试超限",
                "CLOSED", "已关闭停投")));
        map.put("settlement_payee_status", t("收款方状态", m(
                "ACTIVE", "启用", "DISABLED", "停用")));
        map.put("settlement_payee_account_status", t("收款方账户状态", m(
                "ACTIVE", "启用", "DISABLED", "停用")));
        map.put("device_settlement_credential_status", t("设备结算凭据状态", m(
                "ACTIVE", "生效", "REVOKED", "已吊销")));
        map.put("device_event_outbox_status", t("设备事件队列状态", m(
                STATUS_PENDING, "待投递", "FAILED", "失败退避", "SENT", "已投递", "DEAD", "重试超限")));
        map.put("merchant_wallet_adjust_hold_status", t("商户调账冻结单状态", m(
                "HELD", "冻结待审", "RELEASED", "已解冻", "REVERSED", "已冲正")));
        map.put("merchant_qualification_status", t("商户资质审核状态", m(
                STATUS_PENDING, "待审核", "APPROVED", "已通过", "REJECTED", "已驳回")));
        map.put("merchant_exit_status", t("商户退出状态", m(
                "NONE", "未退出", "EXIT_FROZEN", "退出冻结", "EXIT_OBSERVING", "退出观察期",
                "EXIT_SETTLED", "已清算", "EXIT_COMPLETED", "已退出")));
        map.put("merchant_debt_recovery_status", t("商户欠款追偿状态", m(
                "OPEN", "待追偿", "RECOVERED", "已追回", "WRITTEN_OFF", "已核销")));
        map.put("provider_profit_sharing_instruction_status", t("服务商分账指令状态", m(
                STATUS_PENDING, "待提交", "SUBMITTED", "已提交", "RETURN_PENDING", "回退待处理",
                "RETURNED", "已回退", "FAILED", "失败")));
        map.put("recall_target_status", t("召回目标状态", m(
                "ISSUED", "已发券", "CONTROL_HELD", "对照组", "SKIPPED_COOLDOWN", "冷却跳过")));
        map.put("cs_money_action_status", t("客服动钱动作状态", m(
                "RESERVED", "已预留", "PENDING_APPROVAL", "待审批", "APPROVED", "已批准",
                "REJECTED", "已驳回", "EXECUTED", "已执行", "RELEASED", "已释放")));
        map.put("merchant_incident_alert_status", t("商户事件告警状态", m(
                STATUS_PENDING, "待通知", "SENT", "已通知", "ACKED", "已确认", "RESOLVED", "已解决")));
        // R20 P3-1 第 16 批：杂项尾批 7 族。pull_off_task 零运行时写点（恒 DDL 默认 OPEN）单值族；
        // preauth 域与 V141:13 DDL COMMENT 同口径；user_realname_auth.auth_status 设计性恒 0 行（WithdrawEligibilityService:24）排除不入族。
        map.put("invoice_request_status", t("开票申请状态", m(
                "PENDING", "待开票", "ISSUED", "已开票", "REJECTED", "已驳回",
                "DELIVERED", "已交付", "RED_FLUSH_PENDING", "待红冲", "RED_FLUSHED", "已红冲",
                "WITHDRAWN", "已撤回")));
        map.put("external_import_status", t("外部渠道导入批次状态", m(
                "PARSED", "已解析", "COMMITTED", "已入库")));
        map.put("device_rental_deposit_status", t("设备押金状态", m(
                "HELD", "已收取", "SETTLED", "已结算", "VOIDED", "已作废")));
        map.put("device_mqtt_credential_status", t("设备MQTT凭证状态", m(
                "ACTIVE", "生效中", "REVOKED", "已吊销")));
        map.put("pull_off_task_status", t("下柜任务状态", m(
                "OPEN", "待下柜", "RESOLVED", "已处理")));
        map.put("preauth_status", t("支付分预授权状态", m(
                "NONE", "无预授权", "FROZEN", "已冻结", "CAPTURED", "已扣款", "RELEASED", "已释放")));
        map.put("quality_status", t("采购验收状态", m(
                "PENDING", "待验收", "PASSED", "验收通过")));
        // MA-018：货位状态独立成 bin_status（DISABLED 只在这里用），避免与 enable_status 的「停用」同名
        map.put("bin_status", t("货位状态", m(
                CabinetConstants.PROMOTION_STATUS_ACTIVE, "启用", CabinetConstants.SKU_STATUS_DISABLED, "停用")));
        map.put("sku_enrollment_status", t("商品识别入驻状态", m(
                CabinetConstants.PROMOTION_STATUS_DRAFT, "草稿", "MAPPING", "映射中", "TESTED", "已测试", "PRODUCTION", "生产")));
        map.put("fund_ledger_type", t("资金账务类型", m(
                "ORDER_PAYMENT", "订单支付", "PLATFORM_FEE", "平台抽成",
                "CHANNEL_FEE", "通道费", "MERCHANT_CREDIT", "商户入账")));
        map.put("fund_direction", t("资金收支方向", m("IN", "收入", "OUT", "支出")));
        map.put("scheduled_task_group", t("定时任务分组", m(
                "DEVICE", "设备", "TRADE", "交易", "OPS", "运维", "SYSTEM", "系统",
                "WAREHOUSE", "仓储", "MERCHANT", "商户", "FINANCE", "财务", "MARKETING", "营销")));
        map.put("wallet_entry_type", t("钱包流水类型", m(
                "ADJUST", "运营调整", "COMMISSION", "佣金入账", "COMMISSION_DAILY", "日结佣金",
                "BOUNTY", "地推赏金",
                "WITHDRAW_FREEZE", "提现冻结", "WITHDRAW_RELEASE", "提现解冻", "WITHDRAW_PAID", "提现打款",
                "SPLIT_CREDIT", "分账入账", "SPLIT_REVERSE", "分账冲正",
                "RECHARGE", "充值", "RECHARGE_REFUND", "充值退款", "REFUND", "退款",
                "SETTLE", "结算入账", "PAYOUT", "打款", "FEE", "手续费",
                // V436（MA-132/133）：后端真实写入但字典缺项，补种必须与迁移同步
                "COMMISSION_CLAWBACK", "佣金冲回", "WITHDRAW_FEE", "提现手续费",
                "WITHDRAW_PAYOUT", "提现出账",
                // CB-086：平台兜底核销（欠款清零流水，只由 MerchantArrearsWriteOffService 写）
                "ARREARS_WRITEOFF", "欠款核销")));
        // V436（MA-135）：notification_log.biz_type 此前根本不在自愈目录里
        // （V225 只种了 11 值，DAILY_INCOME/FEE_REMINDER 是后来调度器新增的下发值）
        // ⇒ ensureMissingDictItems 连「该类型存在」都不知道，永远补不出来。
        map.put("notification_biz_type", t("站内信业务类型", m(
                "ORDER", "订单", "RECHARGE", "充值", "REPLENISHMENT", "补货",
                "DISPUTE", "争议/售后", "COUPON", "优惠券", "POINTS", "积分",
                "RECALL", "用户召回", "MERCHANT", "商户通知", "SETTLEMENT", "结算",
                "SESSION", "购物会话", "OPS_MANUAL", "运营手工",
                "DAILY_INCOME", "日结收入", "FEE_REMINDER", "欠费提醒",
                "MERCHANT_QUALIFICATION", "商户资质审核"))); 
        // V436（MA-131）：设备租赁账单状态此前无字典，admin 自造 map 把作废写成 VOIDED
        // 而后端常量是 VOID ⇒ 状态裸码 +「已作废」筛选恒空。词表对齐同族 site_rent_bill_status。
        map.put("device_rental_bill_status", t("设备租赁账单状态", m(
                "UNPAID", "待付", "PAID", "已付", "VOID", "已作废")));
        map.put("session_kind", t("会话类型", m(
                "CONSUMER", "消费", "RESTOCK", "补货", "OPS", "运维", "STOCKTAKE", "盘点")));
        map.put("restock_line_type", t("补货行类型", m(
                "RESTOCK", "上架", "PULL_OFF", "下架")));
        map.put("ops_alert_type", t("运维告警类型", m(
                DISPUTE, "账单争议", DEVICE_OFFLINE, "设备离线",
                "SALES_LOCKED", "柜机停售",
                "UPLOAD_STUCK", "录像滞留", "SESSION_STALE", "会话超时",
                LOW_STOCK, "库存不足", "REPLENISHMENT", "补货任务",
                "RECON_MISMATCH", "对账差异",
                "SPLIT_EXCEPTION", "分账异常", "PROFIT_SHARING_RETURN_FAILED", "分账回退失败",
                "PROFIT_SHARING_MANUAL_SUPPLEMENT", "分账需人工补账",
                // M06+M07：后端实际会发出但此前未 seed 的告警类型，补齐与 shared-dict 对齐
                "PROFIT_SHARING_RETURN_SUBMIT_FAILED", "分账回退提交失败",
                "XXL_JOB_WIRING_BROKEN", "XXL-JOB 执行器接线异常",
"SCHEDULED_TASK_STALE", "定时任务停摆",
                // 2026-12-08：告警渠道全空时落的一条可见异常（AlertChannelGuard），避免「看护在跑但等于哑的」
                "ALERT_CHANNEL_UNCONFIGURED", "运营告警渠道未配置",
                "VISION_ANOMALY", "视觉异常告警",
                "IN_TRANSIT_OVERDUE", "未上柜超时")));
        map.put("ad_asset_type", t("广告素材类型", m(
                "IMAGE", "图片", "VIDEO", "视频", "H5", "H5")));
        map.put("ad_campaign_status", t("投放计划状态", m(
                CabinetConstants.PROMOTION_STATUS_DRAFT, "草稿", "RUNNING", "投放中", "STOPPED", "已停止")));
        map.put("consistency_check_type", t("一致性检查类型", m(
                "ORDER_AMOUNT", "订单金额", "PAYMENT_AMOUNT", "支付净额",
                "PAID_GROSS_MISMATCH", "冻结毛额入账",
                "INVENTORY_MISMATCH", "库存汇总", "INVENTORY_ORPHAN_LOT", "孤儿批次",
                "INVENTORY_NO_LOT_LEDGER", "无批次账本",
                "POINTS_BALANCE", "积分余额", "POINTS_IDENTITY", "积分恒等式",
                "COUPON_ISSUED", "发券数量", "COUPON_OVER_QUOTA", "发券超配额",
                "WALLET_BALANCE", "用户钱包", "MERCHANT_WALLET", "商户钱包", "LINE_WALLET", "线路钱包",
                "STAFF_WALLET", "补货员钱包",
                "MERCHANT_WALLET_LEDGER_SUM", "商户钱包流水合计",
                "LINE_WALLET_LEDGER_SUM", "线长钱包流水合计",
                "STAFF_WALLET_LEDGER_SUM", "补货员钱包流水合计",
                "WALLET_LEDGER_CHAIN", "钱包流水链断裂",
                "REFUND_AMOUNT", "退款金额",
                "ORDER_LINE_SUM", "订单行金额", "COUPON_USED_LINK", "券核销关联",
                "REVENUE_SPLIT_SUM", "分账金额", "REVENUE_SPLIT_MISSING", "分账缺失",
                "REFUND_SYNC_NOT_ADVANCED", "退款同步未推进单据",
                "REVENUE_SPLIT_REFUND_STALE", "分账未按净额回算", "REFUND_FLOW_VS_ORDER_MISMATCH", "退款流水与订单聚合不一致",
                "WAREHOUSE_NEGATIVE", "仓存负库存",
                "CROSS_LINK", "关联投影")));
        map.put("sku_perf_level", t("选品表现等级", m(
                "BEST_SELLER", "畅销", STATUS_NORMAL, "正常", "SLOW_MOVER", "慢销", "NO_SALES", "无销量")));
        map.put("sku_review_status", t("选品评审状态", m(
                STATUS_PENDING, "待评审", "RECOMMEND_DELIST", "建议下架",
                "DELISTED", "已下架", "KEPT", "已保留")));
        map.put("member_level", t("会员等级", m(
                STATUS_NORMAL, "普通", "SILVER", "白银", "GOLD", "黄金",
                "PLATINUM", "铂金", "DIAMOND", "钻石")));
        map.put("site_contract_status", t("点位合同状态", m(
                CabinetConstants.PROMOTION_STATUS_ACTIVE, "有效", "EXPIRING", "临期", "EXPIRED", "已到期")));
        map.put("site_rent_bill_status", t("场地租金账单状态", m(
                "UNPAID", "待付", "PAID", "已付", "VOID", "已作废")));
        map.put("device_data_fee_bill_status", t("柜机流量费账单状态", m(
                "UNPAID", "待付", "PAID", "已付", "VOID", "已作废")));
        map.put("ops_fee_type", t("运营周期费用类型", m(
                "SITE_RENT", "场地租金", "DATA_FEE", "流量费")));
        map.put("site_rent_party_type", t("场地租金分账角色", m(
                "LANDLORD", "场地主", "PLATFORM", "平台", "MERCHANT", "商户",
                "FRANCHISE", "加盟", "OTHER", "其他")));
        map.put("device_env_type", t("设备环境指标类型", m(
                "HUMIDITY", "湿度", "VOLTAGE", "电压", "POWER", "功耗")));
        map.put("device_lifecycle_action", t("设备生命周期操作", m(
                "BIND", "绑定商户", "UNBIND", "解绑", "DEPLOY", "投放",
                "UNDEPLOY", "撤回未投放", "RETURN", "返厂", "RETIRE", "退役", "INBOUND", "入库")));
        map.put("stock_health_dim", t("库存健康维度", m(
                "STOCKOUT", "断货", "LOW", "低库存", "NEAR_EXPIRY", "临期")));
        map.put("purchase_suggestion_reason", t("补货建议原因", m(
                "SALES_DRIVEN", "销量驱动", "TREND_FORECAST", "趋势预测", LOW_STOCK, "库存不足")));
        map.put("supplier_payable_status", t("供应商应付状态", m(
                "UNPAID", "未付", "PARTIAL", "部分付款", "PAID", "已付", STATUS_CLOSED, "已关闭")));
        // P3-10（2026-11-12）：补偿任务状态此前只在库里（V72 建表，DEFAULT 'PENDING'），
        // 字典表无此族 ⇒ 运维/客服查 compensation_task 只能看到裸码。
        // 取值权威在 CompensationTaskScheduler（PENDING→PROCESSING→COMPLETED/FAILED）。
        map.put("compensation_task_status", t("补偿任务状态", m(
                STATUS_PENDING, "待执行", "PROCESSING", "执行中", STATUS_COMPLETED, "已完成",
                CabinetConstants.ORDER_STATUS_FAILED, "失败")));
        map.put("stocktake_mode", t("盘点方式", m(
                "OPEN", "明盘", "BLIND", "盲盘")));
        map.put("stocktake_status", t("盘点单状态", m(
                CabinetConstants.PROMOTION_STATUS_DRAFT, "草稿", STATUS_IN_PROGRESS, "盘点中", STATUS_COMPLETED, "已完成",
                "ADJUSTED", "已调整", STATUS_CANCELLED, "已取消")));
        map.put("stocktake_line_status", t("盘点行状态", m(
                STATUS_PENDING, "未盘", "MATCHED", "相符", "DIFF", "有差异", "ADJUSTED", "已调整")));
        map.put("merchant_alert_type", t("商户告警类型", m(
                LOW_STOCK, "低库存", "EXPIRY", "临期", "REPLENISHMENT_REQUIRED", "需补货",
                "REPLENISHMENT", "补货任务",
                DEVICE_OFFLINE, "柜机离线", "DEVICE_FAULT", "柜机故障",
                "SALES_LOCKED", "柜机停售",
                DISPUTE, "消费争议", "SETTLEMENT_FAILED", "结算失败",
                // MA-031：待办三源（exceptions / actionItems / expiry）能产出的类型
                // 必须全在此表内，否则商户端待办行首渲染成「未知」。
                // 🔴 DOOR_OPEN_TOO_LONG 改「长时间未关门」把「开门超时」让给 OPEN_TIMEOUT
                //    （同一 dict_type 禁重名，由 DictLabelUniquenessIT 钉住）。
                "DOOR_OPEN_TOO_LONG", "长时间未关门", "OPEN_TIMEOUT", "开门超时",
                "RESTOCK_TASK_TIMEOUT", "补货任务超时",
                "INVENTORY_MISMATCH", "库存差异",
                // 存量告警类型：缺字典会在商户端告警行首渲染成「未知」，标签与 exception_type 对齐
                "BALANCE_INSUFFICIENT", "余额不足",
                "JIANGYI_AUTO_RESTOCK_SYNC_FAIL", "商品上架同步失败",
                "JIANGYI_MULTI_SHELF_FAIL", "多柜商品上架失败",
                // 2026-12-30：撤回争议收尾失败带 deviceId 进商户待办，缺标签行首落「未知」；
                // 线长票据缺失无 device 不下发商户，一并登记与 shared-dict merchant_alert_type 对齐。
                "DISPUTE_WITHDRAW_FINALIZE_FAILED", "消费者撤回争议已扣款但工单收尾失败",
                "LINE_WITHDRAW_TICKET_MISSING", "线长提现待确认但票据存储未装配")));
        map.put("device_ops_event", t("设备运维事件", m(
                "OFFLINE", "离线", "NO_SALES", "无销售", "UNLOCK", "开锁",
                "FAULT", "故障/锁机", "AISLE_AUDIT", "盘点巡检", "MAINBOARD", "主板")));
        map.put("repair_fault_type", t("维修故障类型", m(
                "DOOR", "门锁", "COOLING", "制冷", "NETWORK", "网络",
                PAYMENT, "支付", "VISION", "识别", "POWER", "供电", OTHER, "其他")));
        map.put("device_fault_issue", t("报修问题类型", m(
                "DOOR_OPEN", "打不开门", "DOOR_CLOSE", "门关不上",
                "PRODUCT", "商品异常", PAYMENT, "扣款问题", OTHER, "其他")));
        map.put("line_withdraw_status", t("线长提现状态", m(
                "PENDING_REVIEW", "待审核", "APPROVED", "已通过", "PAYING", "打款中",
                "PAID", "已打款", STATUS_REJECTED, "已驳回", CabinetConstants.ORDER_STATUS_FAILED, "失败",
                // R6-F3：cancelFailedLocked 的真实终态（R5-D-新1 前端终态数组已收编）
                STATUS_CANCELLED, "已取消")));
        map.put("merchant_withdraw_status", t("商户提现状态", m(
                "PENDING_REVIEW", "待审核", "APPROVED", "已通过", "PAYING", "打款中",
                "PAID", "已打款", STATUS_REJECTED, "已驳回", CabinetConstants.ORDER_STATUS_FAILED, "失败",
                STATUS_CANCELLED, "已取消")));
        map.put("supplier_status", t("供应商状态", m(CabinetConstants.PROMOTION_STATUS_ACTIVE, "启用", INACTIVE, "停用")));
        map.put("purchase_order_status", t("采购单状态", m(
                // V436（MA-134）：PENDING_APPROVAL/REJECTED 是 ProcurementService 在写的值，
                // 目录缺它们 ⇒ 自愈补不出来，admin「待审批」与 mp「待审核」两词并存
                CREATED, "待收货", "PARTIAL_RECEIVED", "部分收货", RECEIVED, "已收货",
                STATUS_CANCELLED, "已取消", "PENDING_APPROVAL", "待审批",
                STATUS_REJECTED, "已驳回")));
        map.put("warehouse_status", t("仓库状态", m(CabinetConstants.PROMOTION_STATUS_ACTIVE, "正常", INACTIVE, "停用")));
        map.put("warehouse_outbound_status", t("出库单状态", m(
                CabinetConstants.PROMOTION_STATUS_DRAFT, "待拣货", "PICKED", "已拣货", "SHIPPED", "已领出", STATUS_CANCELLED, "已取消")));
        // 铁律 80 / CB-074：分仓→柜是自提自送，口径统一成「领货 → 上柜」，不再讲「发运/在途/签收」。
        // 标签真值在 packages/shared-dict（运行时字典可覆盖），改这里要同步改 V415 的 UPDATE。
        map.put("handover_status", t("上柜交接状态", m(
                STATUS_PENDING, "未交接", "READY", "已拣待领", "IN_TRANSIT", "已领未上柜", "PARTIAL", "部分上柜", RECEIVED, "已上柜",
                STATUS_CANCELLED, "已取消")));
        map.put("in_transit_status", t("领货未结状态", m(
                "IN_TRANSIT", "未结清", RECEIVED, "已结清", STATUS_CANCELLED, "已取消", "LOST", "丢失", "DAMAGED", "破损")));
        map.put("warehouse_movement_type", t("库存变动类型", m(
                "PURCHASE_RECEIVE", "采购收货", "PURCHASE_RETURN", "采购退货",
                "MANUAL_INBOUND", "手工入库",
                "OUTBOUND", "出库", "OUTBOUND_SHIP", "领货出库", "RETURN", "退回", "ADJUSTMENT", "库存调整",
                // D28-B11：这三类流水一直在写（盘点 / 货位增减 / 撤销领货回库），字典缺 ⇒ 流水页显示「未知」。
                "STOCKTAKE", "盘点调整", "BIN_STOCK", "货位变动", "OUTBOUND_CANCEL", "领货撤销回库",
                // 审计 2026-12 §11 P2 #1/#2：移库流水（净和 0，OUT/IN 互指对方货位）
                // 与调拨在途损耗流水（LOSS 核销 + ARRIVAL 按发运数到账的对冲行）。
                "BIN_MOVE_OUT", "货位移出", "BIN_MOVE_IN", "货位移入",
                "TRANSFER_LOSS", "调拨损耗核销", "TRANSFER_LOSS_ARRIVAL", "调拨损耗到账对冲",
                "PURCHASE_RETURN_VOID", "采购退货作废", "PULL_OFF_RETURN", "下架退回")));
        map.put("business_reference_type", t("业务关联类型", m(
                "PURCHASE_ORDER", "采购单", "PURCHASE_RETURN", "采购退货", "OUTBOUND_ORDER", "出库单",
                "WAREHOUSE_INBOUND", "仓库入库", "WAREHOUSE_OUTBOUND", "仓库出库",
                "REPLENISHMENT_TASK", "补货任务",
                "INVENTORY_ADJUSTMENT", "库存调整", "MANUAL", "人工操作",
                "DEMO_SEED", "演示播种期初", "OPENING_BACKFILL", "建账补记",
                "WRITE_OFF", "报损核销", "GUEST_WATER", "客情用水",
                // D28-B11：流水「关联业务」列的码——盘点单 / 货位 / 调拨进出（调拨行的 movement_type 是 BIN_STOCK，
                // 区分进出只看这里，缺了就是「未知」）。
                "STOCKTAKE", "盘点单", "BIN_INBOUND", "货位入库", "TRANSFER_OUT", "调拨出库", "TRANSFER_IN", "调拨入库",
                // 审计 2026-12 §11 P2 #1/#2：货位间移库 / 调拨在途损耗流水的关联业务码。
                "BIN_MOVE", "货位间移库", "TRANSFER", "调拨单",
                "TRANSFER_RETURN_IN", "调拨退回入库", "REPLENISH", "补货")));
        map.put("replenishment_route_status", t("补货路线状态", m(
                "PLANNED", "待执行", STATUS_IN_PROGRESS, "执行中", STATUS_COMPLETED, "已完成", STATUS_CANCELLED, "已取消")));
        map.put("replenishment_task_status", t("补货任务状态", m(
                STATUS_PENDING, "待处理", STATUS_IN_PROGRESS, "进行中", STATUS_COMPLETED, "已完成", STATUS_CANCELLED, "已取消")));
        map.put("replenishment_request_status", t("补货申请状态", m(
                "SUBMITTED", "待审核", "ACCEPTED", "已接单", STATUS_REJECTED, "已驳回", STATUS_COMPLETED, "已完成")));
        map.put("inventory_lot_status", t("批次状态", m(
                "ON_SALE", "在售", "NEAR_EXPIRY", "临期", "BLOCKED", "已冻结", "DEPLETED", "已耗尽")));
        map.put("exception_severity", t("异常级别", m(
                "CRITICAL", "紧急", "HIGH", "高", "MEDIUM", "中", "LOW", "低")));
        map.put("exception_status", t("异常状态", m(
                "OPEN", "待处理", PROCESSING, "处理中", "RESOLVED", "已解决", STATUS_CLOSED, "已关闭")));
        map.put("feedback_type", t("反馈类型", m(
                "COMPLAINT", "投诉", "SUGGESTION", "建议", "BUG", "缺陷", "PRAISE", "表扬")));
        map.put("feedback_status", t("反馈状态", m(
                STATUS_PENDING, "待处理", "HANDLED", "已回复", STATUS_CLOSED, "已关闭",
                "WITHDRAWN", "已撤回")));
        map.put("device_fault_report_status", t("报修状态", m(
                STATUS_PENDING, "待处理", PROCESSING, "处理中", "HANDLED", "已处理",
                "WITHDRAWN", "已撤回")));
        map.put("exception_type", t("异常类型", m(
                DISPUTE, "消费争议", LOW_STOCK, "低库存", "EXPIRY", "临期商品",
                "REPLENISHMENT_REQUIRED", "待补货", DEVICE_OFFLINE, "设备离线", "DEVICE_FAULT", "设备故障",
                "DOOR_OPEN_TOO_LONG", "长时间未关门", "OPEN_TIMEOUT", "开门超时", "UPLOAD_STUCK", "录像上传滞留",
                "RECOGNITION_STUCK", "识别滞留", "RECOGNITION_TIMEOUT", "识别超时",
                "RECOGNITION_FAILED", "识别存疑需人工审核",
                // DC-27 vision 链删除后 VisionResultIngestService 仍写 LATE_RECOGNITION
                //（识别晚到落库）——check:exception-type-dict 钉住「代码会写则字典必须有」
                "LATE_RECOGNITION", "识别结果晚到",
                "JIANGYI_CLASS_MAPPING_MISS", "将邑识别映射未命中",
                "JIANGYI_PARAMS_NOT_READY", "识别参数未就绪",
                // R22-3（2026-11-12）：补货后自动同步将邑货道失败的运营留痕（此前只有 warn 日志）
                "JIANGYI_AUTO_RESTOCK_SYNC_FAIL", "商品上架同步失败",
                "JIANGYI_MULTI_SHELF_FAIL", "多柜商品上架失败",
                "RECOGNITION_UNAVAILABLE", "识别服务不可用", "BALANCE_INSUFFICIENT", "余额不足",
                "SETTLEMENT_FAILED", "结算失败", "SETTLEMENT_STUCK", "结算滞留",
                "SETTLEMENT_FINALIZE_PENDING", "已扣款结算收尾未完成",
                "INVENTORY_MISMATCH", "库存差异",
                // R20 支付分契约（PayScoreOrderNotifyService）：回调 DONE 但订单已终态的资金异常
                "PAYSCORE_DONE_ON_TERMINAL_ORDER", "支付分扣款到账但订单已终态",
                // 2026-12-29：扣款失败但订单已 PAID 且无实收证据（原 42 字符超 varchar(32)，缩为 31 字符）
                "PAYSCORE_ORDER_PAID_NO_EVIDENCE", "支付分单已支付但无实收证据",
                // 以下 14 类是代码真会写、但字典此前缺项的类型（G7 §7.27 FS-G7-5）：异常台按
                // exception_type 渲染标签，缺项 ⇒ 行落了后台显示不出类型。标签取各 report 站点的 title 原文。
                // 门禁 check:exception-type-dict 守住「report 字面量 ⊆ 本内置集」，新类型漏登记即红。
                "TEMP_ABNORMAL", "温度异常", "RESTOCK_SESSION_TIMEOUT", "补货会话超时",
                "RESTOCK_RECOGNITION_TIMEOUT", "补货识别超时", "RESTOCK_TASK_TIMEOUT", "补货任务超时",
                "FAILED_SESSION_HOLD_CLEAR", "会话预授权悬挂已清扫", "DISPUTE_ADJUST_MISMATCH", "争议补差账实漂移",
                "DISPUTE_FINALIZE_FAILED", "争议资金已处理但工单收尾失败",
                "COUPON_MARKUSED_FAILED", "券核销失败", "CHARGE_PENDING_STALE", "渠道扣款回执超时", "REFUND_SYNC_NOT_ADVANCED", "退款同步未推进单据", "REFUND_SYNC_NOT_ADVANCED", "退款同步未推进单据",
                "CHARGE_PENDING_UNRESOLVED", "渠道扣款结果未确认", "CHARGE_SETTLED_NOT_BOOKED", "渠道已扣款但本地未记账",
                "PAYSCORE_ORDER_UNLINKED", "支付分单长期未关联订单", "CHARGE_PENDING_RECONCILE_MANUAL", "渠道扣款成功无法自动收口",
                // 2026-12-24 批次B：支付分渠道取消失败/已扣款待退款落运营异常卡（标签取 report title 原文）
                "PAYSCORE_CANCEL_FAILED", "支付分订单渠道取消失败待人工处置",
                "PAYSCORE_REFUND_REQUIRED", "支付分已扣款待渠道退款",
                // 2026-12-24 单柜月度 P&L：连续 3 月为负预警卡（CabinetMonthlyPnlService）
                "CABINET_PNL_NEGATIVE_3M", "单柜连续3月P&L为负",
                "UNPAID_CANCEL_NET_BLOCKED", "待支付净入账阻断取消", "SCHEDULED_TASK_STALE", "定时任务停摆",
                // 2026-12-07 催付三段式：48h 关单守卫改挂账（不关单）+ 24h 起待电话催收（客服跟进）
                "UNPAID_DEBT_HOLD", "欠款挂账不关单", "UNPAID_CALL_REQUIRED", "待电话催收",
                // 2026-12-15（V572 标记列 + 第六轮复核）：催缴动作失败（通道异常/建卡失败）升级成卡，
                // 否则这些单滑出 1 小时动作窗口后永久漏催而无人知晓
                "UNPAID_DUNNING_ACTION_FAILED", "催缴动作失败",
                "SCHEDULING_POOL_CAPACITY_RISK", "调度并发超连接池上限", "XXL_JOB_WIRING_BROKEN", "XXL-JOB 执行器接线异常",
                "SPLIT_EXCEPTION", "分账待跟进", "VISION_ANOMALY", "视觉异常告警",
                // C 档短信到达率巡检（SmsDeliveryProbeScheduler#alert），标签取告警标题原文
                "SMS_DELIVERY_FAILURE_HIGH", "短信到达率异常",
                // 2026-12-02（三审 P1）：真实渠道提现卡在 PAYING 转人工异常卡点
                "WITHDRAW_PAYING_MANUAL", "商户提现打款中待核对",
                "LINE_WITHDRAW_PAYING_MANUAL", "线长提现打款中待核对",
                // 2026-12-08：告警渠道全空时 AlertChannelGuard 写站内 WARN（此前字典缺项 ⇒ 异常台渲染不出类型）
                "ALERT_CHANNEL_UNCONFIGURED", "运营告警渠道未配置",
                // 2026-12-14：通知重试到上限转 DEAD 时必须落运营待办（此前只 log.error 就沉底，
                // 用户一条都没收到却无人知晓；生产实证 outbox id=25「用户无手机号」9 次后 DEAD）
                "NOTIFICATION_DEAD", "通知重试达上限未送达",
                // 2026-12-10 复审：#6 对账差异落运营台账写 RECON_MISMATCH（此前该串只在 ops_alert_type 分类里，
                // 异常台渲染不出）；#4 已确认账期迟到分账检测写 SETTLEMENT_LATE_SPLIT。标签取 report 站点 title 原文。
                "RECON_MISMATCH", "对账差异待处置",
                "SETTLEMENT_LATE_SPLIT", "已确认月结单与源头重算不一致（迟到分账）",
                // 2026-12-12 第二轮审查：退款链路「没人收口」的三类新卡点（标签取 report 站点 title 原文）
                "REFUND_INITIATED_UNRESOLVED", "退款痕迹超 30 分钟无终态",
                "WECHAT_REFUND_STATUS_UNHANDLED", "微信退款渠道状态未自动收口",
                // 2026-12-15 N-003：渠道退款落 REFUND_FAILED 终态的单笔挂账（复用 ops_exception，标签取 report 站点 title 原文）
                "REFUND_FAILED_MANUAL", "渠道退款失败待人工处置",
                // 2026-12-31 P1-5：历史无流水已付单退款（只有冻结实收，拆不出渠道/余额腿）
                // 不再静默 skipped，落 HIGH 异常转人工（标签取 report 站点 title 原文）
                "REFUND_HISTORICAL_NO_LEDGER", "历史无流水已付单退款需人工处置",
                // 2026-12-31 复审 P1-2/P1-3：收口证据不足（少收/未物化基数）与免单里退不回去的冻结基数
                "FINALIZE_PAID_BASE_UNVERIFIED", "收口证据不足：冻结实收含未物化基数，需人工核验",
                // 2027-01-02 A1：混合未物化基数单在**扣款前**拦截（一分未扣 + HIGH 卡转人工）
                "CHARGE_BLOCKED_UNMAT_BASE", "扣款前拦截：冻结实收含未物化基数，需人工核验",
                // 2027-01-02 复审 A2 残留3：支付分 DONE 到账净额不足应付（未置 PAID，走差额补收）
                "PAYSCORE_DONE_UNDERPAID", "支付分扣款到账净额不足应付",
                "FINALIZE_UNDERPAID", "收口证据不足：独立来源实收少于应付",
                "WAIVE_UNREFUNDABLE_BASE", "免单含无法原路退的冻结基数，需人工处置",
                // 2026-12-15 N-001：过期批次自动报废配套告警（OPEN 下架任务超时 / 无批次账本效期提示，标签取 report 站点 title 原文）
                "PULL_OFF_TASK_OVERDUE", "下架任务超期未处理",
                "EXPIRY_UNTRACKED_SKU", "有货 SKU 无批次账本（效期不可控）",
                "SPLIT_REVERSAL_FROZEN_STUCK", "分账冲回欠账连续冻结未推进",
                // 2026-12-15 审查：清扫任务逐会话隔离后新增的两类卡点（标签取 report 站点 title 原文）
                "SWEEP_PREAUTH_RELEASE_FAILED", "清扫后预授权释放失败",
                "NOTIFICATION_NO_CARRIER", "外部通知无载体已丢弃",
                "PLATFORM_FUND_PAYOUT_MISSING", "提现已打款但资金池无出款流水",
                // 2026-12-24 本轮新异常卡：标签取各 report 站点 title 原文，与 shared-dict 对齐；
                // ensureMissingDictItems 启动自愈补入 sys_dict_data，无需迁移种子。
                // WRITE_OFF_UNDETERMINED 等 4 值此前只在 shared-dict，一并补齐三源。
                "PAYSCORE_RECONCILE_STUCK", "支付分查单对账连续失败",
                "RECOGNITION_CONTRADICTION", "终态后收到矛盾识别结果",
                "INVENTORY_DRIFT_DEVICE", "柜机库存/识别漂移异常",
                "RECOGNITION_SKU_DRIFT", "SKU识别率漂移异常",
                "INVOICE_DELIVERY_OVERDUE", "发票交付逾期",
                "RESTOCK_TASK_OVERDUE", "补货任务逾期未处理",
                "WH_TRANSFER_OVERDUE", "仓间调拨逾期未处理",
                "POINTS_REFUND_MEMBER_ABSENT", "积分退回会员不存在",
                "SUPPLIER_CREDENTIAL", "供应商资质证照异常",
                "TRANSFER_IN_TRANSIT_OVERDUE", "调拨在途超时未收货",
                "BAD_CABINET_SUSPECT", "坏柜嫌疑",
                "DEVICE_EVENT_OUTBOX_DEAD", "设备事件投递死信",
                "INVOICE_RED_FLUSH_PENDING", "已开票订单退款待红冲",
                "WRITE_OFF_UNDETERMINED", "报损责任待认定",
                "APPROVAL_TIMEOUT", "审批超时未处理",
                "SETTLEMENT_ANOMALY", "结算异常",
                "DEVICE_EMPTY_ORDER_RATE", "柜机空单率异常",
                // 2026-12-30 消费者撤回争议/线长确认票据两类新卡（标签取 report title 原文；
                // 类型码均 ≤32，ensureMissingDictItems 启动自愈补入，无需迁移种子）
                "DISPUTE_WITHDRAW_FINALIZE_FAILED", "消费者撤回争议已扣款但工单收尾失败",
                "LINE_WITHDRAW_TICKET_MISSING", "线长提现待确认但票据存储未装配"))); 
        map.put("device_fault_code", t("设备故障码", m(
                "OFFLINE_TIMEOUT", "离线超时", "TEMP_ABNORMAL", "温度异常",
                "DOOR_STUCK", "门锁异常", "CAMERA_FAULT", "摄像头故障",
                "NETWORK_UNSTABLE", "网络不稳", "POWER_FAULT", "供电异常")));
        map.put("ops_exception_action", t("异常操作", m(
                "OPS_EXCEPTION_CLAIM", "领取异常", "OPS_EXCEPTION_TRANSFER", "转派异常",
                "OPS_EXCEPTION_NOTE", "添加备注", "OPS_EXCEPTION_RETRY", "重试识别/结算",
                "OPS_EXCEPTION_RETRY_SUCCESS", "重试成功", "OPS_EXCEPTION_CANCEL_SESSION", "取消会话并释放设备",
                "OPS_EXCEPTION_MANUAL_RESOLVE", "人工处置（确认商品/免单）", "OPS_EXCEPTION_RESOLVE", "标记已解决",
                "OPS_EXCEPTION_AUTO_RESOLVE", "系统自动解决", "MERCHANT_OPS_EXCEPTION_RESOLVE", "商家处理异常")));
        map.put("reconciliation_status", t("对账状态", m(
                "MATCHED", "已平账", "MISMATCH", "存在差异", "EMPTY", "无交易",
                STATUS_PENDING, "待处理", CabinetConstants.ORDER_STATUS_FAILED, "失败")));
        map.put("sku_status", t("商品状态", m(CabinetConstants.PROMOTION_STATUS_ACTIVE, "在售", INACTIVE, "停用", CabinetConstants.SKU_STATUS_DISABLED, "禁售")));
        map.put("order_status", t("订单状态", m(
                STATUS_PENDING, "待支付", PROCESSING, "处理中", "PAID", "已支付", STATUS_COMPLETED, "已完成",
                "DISPUTED", "争议中", "REFUNDED", "已退款", "PARTIAL_REFUNDED", "部分退款",
                CabinetConstants.ORDER_STATUS_FAILED, "处理失败", STATUS_CANCELLED, "已取消")));
        map.put("recharge_status", t("充值状态", m(
                CREATED, "已创建", STATUS_PENDING, "待支付", "PAID", "已支付", "SUCCESS", "成功",
                CabinetConstants.ORDER_STATUS_FAILED, "失败", "REFUNDED", "已退款", STATUS_CANCELLED, "已取消", STATUS_CLOSED, "已关闭")));
        map.put("risk_event_type", t("风控事件类型", m(
                "MULTI_DEVICE", "多设备异常", "HIGH_FREQUENCY", "高频开门", "DISPUTE_SPIKE", "争议激增",
                "PAYMENT_FAIL", "支付失败聚集", "BLACKLIST_HIT", "黑名单命中", "MALICIOUS_OPEN", "高频恶意开门",
                "DISPUTE_CREATED", "用户发起争议", "FREQUENT_DISPUTE", "频繁发起争议",
                "BLACKLIST_ADD", "人工加入黑名单", "BLACKLIST_AUTO", "自动加入黑名单",
                "FRAUD", "欺诈嫌疑", "ABNORMAL", "异常行为")));
        map.put("risk_severity", t("风控处置", m(
                "INFO", "提示", "WARN", "警告", "BLOCK", "已拦截", "HIGH", "高风险", "CRITICAL", "严重")));
        map.put("risk_disposition_status", t("风控处置状态", m(
                "OPEN", "待处置", "AUTO_CLEARED", "自动结清", "ACKED", "已确认")));
        map.put("settlement_batch_status", t("结算批次状态", m(
                STATUS_PENDING, "待结算", PROCESSING, "结算中", "SETTLED", "已结算", "PAID", "已支付",
                CabinetConstants.ORDER_STATUS_FAILED, "失败", "PARTIAL_FAILED", "部分失败", STATUS_COMPLETED, "已完成")));
        map.put("route_code", t("路线编码", m(
                "R01", "路线 R01", "R-DEMO-01", "演示路线 01", "R-DEMO-02", "演示路线 02", "R-DEMO-X", "演示路线 X")));
        // 组织类型（ops_org_node.node_type）：OrgService 以其为写入白名单，缺 seed 会降级放行
        map.put(SysDictService.ORG_NODE_TYPE, t("组织类型", m(
                "HQ", "总部", "REGION", "区域", "BRANCH", "分公司")));
        // 类目以运营字典为准；种子仅保证类型存在（项由运营后台维护）
        map.put("category_code", t("类目", m()));
        // MA-145：以下 10 个类型此前只在 shared-dict 基线（前端产物直接吃基线），
        // DB/Bootstrap 均缺席 → 字典管理不可见、runtime 常态性缺类型。词条与基线逐字对齐。
        map.put("balance_refund_status", t("余额退款状态", m(
                "PENDING_REVIEW", "待审核", "REFUNDED", "已退款",
                "REJECTED", "已驳回", "FAILED", "失败",
                "PROCESSING", "处理中", "PARTIAL", "部分退款", "WITHDRAWN", "已撤回")));
        map.put("user_role", t("用户角色", m(
                "CONSUMER", "消费者", "OPERATOR", "运营账号", "MERCHANT", "商户", "OPS", "运营")));
        map.put("wallet_ref_type", t("钱包关联类型", m(
                "ORDER", "订单", "WITHDRAW", "提现", "OPS_ADJUST", "运营调账",
                "COMMISSION_DAILY", "日结佣金", "SPLIT", "分账", "SPLIT_PARTIAL", "分账增额",
                "SPLIT_PARTIAL_REV", "分账增额冲正", "SPLIT_REV", "分账冲正",
                "RECHARGE", "充值", "REFUND", "退款", "SEED", "演示初始")));
        map.put("wallet_ledger_type", t("钱包账务类型", m(
                "MERCHANT_CREDIT", "商户入账", "LINE_COMMISSION", "线长佣金",
                "WITHDRAW_FREEZE", "提现冻结", "WITHDRAW_RELEASE", "提现解冻",
                "WITHDRAW_PAID", "提现打款", "ADJUST", "调账", "REVERSE", "冲正",
                "SPLIT_CREDIT", "分账入账", "SPLIT_PARTIAL_CREDIT", "分账增额入账",
                "SPLIT_REVERSE", "分账冲正", "SPLIT_PARTIAL_REVERSE", "分账增额冲正")));
        map.put("consistency_diag_code", t("一致性诊断码", m(
                "SALE_OK", "应有 SALE 扣库流水", "MISSING_SALE", "缺少 SALE 扣库流水",
                "INVENTORY_FLAG", "未标记已扣库", "REFUND_OR_KEPT", "应有退款/留货库存流水",
                "MISSING", "缺少退款/留货库存流水", "LINKED", "应有关联订单")));
        map.put("merchant_settlement_bill_status", t("商户结算单状态", m(
                "PENDING", "待确认", "CONFIRMED", "已确认", "VOIDED", "已作废")));
        map.put("close_sheet_status", t("月结单状态", m(
                "DRAFT", "未审批", "APPROVED", "已审批", "VOIDED", "已作废")));
        map.put("close_sheet_opening_source", t("月结期初来源", m(
                "PERIOD_CLOSE", "上期实盘结转", "BOOK", "账面结转")));
        map.put("close_sheet_disposition", t("月结差异处置", m(
                "PENDING", "待认定", "CLAIM", "已索赔",
                "NORMAL_LOSS", "正常损耗", "SURPLUS", "盘盈待查")));
        map.put("expiry_urgency", t("临期紧急度", m(
                "EXPIRED", "已过期", "URGENT", "紧急（≤7天）",
                "SOON", "临近（≤30天）", "NORMAL", "正常")));
        return map;
    }

    private static SeedType t(String name, Map<String, String> items) {
        return new SeedType(name, items);
    }

    private static Map<String, String> m(String... kv) {
        Map<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            map.put(kv[i], kv[i + 1]);
        }
        return map;
    }
}
