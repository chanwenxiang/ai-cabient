package com.aicabinet.trade.service;

import com.aicabinet.trade.support.AuditPiiMask;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 通用数据管理的服务层：表白名单 + 主键自动识别 + 列校验 + 参数化 SQL + 审计。
 * 排除账号/角色/权限树/审计日志表——这些走各自的管理页，且删错会锁死系统。
 *
 * <p>🔴 **类型绑定（2026-09-23 修）**：本通道的 id 来自 URL、列值来自 JSON，两者都以
 * Java 侧的值进入 {@link org.springframework.jdbc.core.JdbcTemplate}。PGJDBC 的
 * {@code setString} 会把参数**声明成 varchar**，于是与强类型列相遇时 PG 连算子都找不到：</p>
 * <pre>
 *   DELETE FROM repair_ticket WHERE ticket_id = ?   -- $1 声明为 varchar
 *   → ERROR: operator does not exist: bigint = character varying   (SQLSTATE 42883)
 *   → BadSqlGrammarException → 兜底 500「系统繁忙」
 * </pre>
 * <p>受害面（实测）：
 * <ul>
 *   <li>{@code repair_ticket} / {@code user_account}（bigint 主键）——**任何** id 都 500，
 *       两个页面的「删除数据」「编辑数据」长期不可用；varchar 主键的表恰好正常，所以一直没被发现。</li>
 *   <li>任何含 int / timestamptz / boolean / jsonb 列的表——值必须是 JSON 原生类型才行，
 *       字符串值（金额、时间戳、布尔）一律 500。</li>
 * </ul>
 * <p>修法：按列的**真实类型**给每个占位符加显式 {@code CAST(? AS <udt_name>)}。
 * 类型名取自 {@code information_schema}（单 token，不是用户输入），故不引入注入面；
 * 显式 CAST 让 varchar→bigint / varchar→timestamptz / varchar→bool 等转换成为合法请求。</p>
 */
@Service
public class AdminDataManageService {

    private static final Logger log = LoggerFactory.getLogger(AdminDataManageService.class);

    /**
     * 禁止通过通用通道增删改的表 —— **显式清单**部分。
     *
     * <p>🔴 **2026-09-23 修（fail-open）**：本清单原是纯枚举 7 张，同族的
     * {@code ops_user_department} / {@code ops_user_device_scope} /
     * {@code ops_user_device_scope_pref} / {@code ops_user_merchant} /
     * {@code ops_user_route_scope}（{@code ops_user_role} 之外的整族）与
     * {@code ops_2fa_recovery_code} 全部漏在保护外，另有 {@code system_config} /
     * {@code user_account} 同类漏项 —— 实测库里 157 张表，
     * 命中「后台权限 / 凭据 / 资金」语义却有 **9** 张不在名单里，全部可被通用通道
     * 增删改。失效形态是 **fail-open**：新增一张敏感表，没有任何东西会提醒你补清单，
     * 而 enumerate 式清单**必漂**（与 {@link #deleteProtectedTables()} 的「由 schema 推导、
     * 不手写清单」同一教训）。</p>
     *
     * <p>现改为「**整族前缀（{@link #EXCLUDED_PREFIXES}）+ 本清单**」：同族表用前缀覆盖，
     * 新增同族表自动生效；前缀表达不了的才逐张列出。规则由
     * {@code AdminDataManageTablePolicyTest}（源码侧）与
     * {@code AdminDataManageColumnContractTest}（库内 schema 侧）**双向扫**钉住。</p>
     */
    private static final Set<String> EXCLUDED_TABLES = Set.of(
            // 迁移历史：被改会让 Flyway 校验失败、服务起不来
            "flyway_schema_history",
            // 审计 / 操作日志：有各自的管理页
            "admin_audit_log",
            // 权限树
            "ops_permission",
            // 两步验证恢复码（user_id + code_hash）：改写即可绕过或锁死 2FA
            "ops_2fa_recovery_code",
            // 系统配置：含 balance.refund.max_cents / checkout.preauth_cents 等资金风控参数与业务开关
            "system_config",
            // 资金账户（balance_cents / frozen_cents）：经此通道改余额不经过任何业务校验
            "user_account",
            // ↓ 安全修复路1（2026-12-24）身份/凭据相邻表全盘点：整表排除（读写删皆禁）。
            //   此前这些表可经通用通道读出/改写——短信码可读出直接登录、提现账户
            //   account_no 密文可被替换成攻击者账号、设备凭据 hash 可换成自知钥匙。
            "sms_verification_code",      // 短信验证码（phone + code/code_hash）：读=接管登录
            "phone_verify_log",           // 手机号验证留痕（user + phone）
            "payout_account",             // 提现收款账户（account_no 密文/户名/税号）
            "settlement_payee_account",   // 结算收款账户（account_no_cipher/户名）
            "merchant_tax_profile",       // 商户税务档案（tax_no/银行账号/电话）
            "device_mqtt_credential",     // 设备 MQTT 凭据（secret 密文）
            "device_http_credential",     // 设备面 HTTP 凭据（原仅写保护，读仍露 hash/salt 形态）
            "device_settlement_credential", // 设备结算凭据（同上）
            "account_deletion_record",    // 注销身份哈希：删行即绕过重注册冷却期
            "system_config_history",      // 配置历史值（与 system_config 同级敏感）
            "system_config_change_request", // 危险配置双人复核单（old/new 原值，改单即绕过复核）
            "data_change_log");           // 数据变更日志（old/new 值快照，审计类）

    /**
     * 整族排除的表名前缀 —— 后台账号 / 角色绑定体系。
     *
     * <p>用前缀而不用逐张枚举：这些表的共同点是「人一多就会长出新子表」
     * （设备可见范围、偏好、商户绑定、路由范围各自一张）。枚举时漏掉任何一张，
     * 后果都是**权限边界被从通用通道改写**（实测 {@code ops_2fa_recovery_code}
     * 就是被这样漏掉的）。</p>
     *
     * <p>⚠️ 刻意**不**用裸 {@code ops_} 前缀：{@code ops_exception}（异常单）、
     * {@code ops_department} / {@code ops_device_org} / {@code ops_org_node}（组织架构）
     * 是**业务表**，运营本来就该能订正。</p>
     */
    private static final List<String> EXCLUDED_PREFIXES = List.of("ops_user", "ops_role");

    /**
     * 凭据 / 密钥类**列名子串**：禁止经通用通道**读或写**。
     *
     * <p>🔴 **2026-09-23 修**：表级排除挡不住「**同一张表里混着业务列与凭据列**」——
     * 最典型的是 {@code user_info}：它既是运营要订正的用户资料，又存着
     * {@code password_hash} 与 {@code totp_secret}。而 {@code ops_user_role.user_id}
     * 外键指向 {@code user_info} ⇒ **后台管理员账号就在这张表里**。后果：</p>
     * <ul>
     *   <li>**读**：{@code rowDetail} 把整行 {@code ::text} 回吐 ⇒ 拿到 {@code totp_secret}
     *       即可**直接生成该管理员的一次性密码**，拿到 {@code password_hash} 可离线爆破；</li>
     *   <li>**写**：{@code updateRow} 可改 {@code password_hash} ⇒ **接管任意账号、自我提权**。</li>
     * </ul>
     * <p>故表级白名单之外必须再加一道**列级**判据（两者正交，缺一不可）。</p>
     */
    private static final List<String> CREDENTIAL_COLUMN_PATTERNS = List.of(
            "password", "passwd", "pwd", "secret", "token", "credential", "salt", "pepper",
            // ↓ 安全修复路1：身份标识列与凭据同级（读写皆禁）。open_id/union_id 是
            //   第三方身份主键，改写即把他人微信身份绑到自己账号；phone/mobile 是
            //   登录标识 + PII，通用通道订正走业务接口（带验证），不走裸表通道；
            //   account_no/bank_account/tax_no/id_card 是证件/账号，cipher 是密文列。
            "open_id", "openid", "union_id", "phone", "mobile",
            "account_no", "bank_account", "tax_no", "id_card", "cipher",
            // 第11轮：未来凭据列形态防漂移（api_key/access_key 等此前可经通用通道读写）
            "api_key", "apikey", "access_key", "private_key", "signing",
            "authorization", "cookie", "jwt", "otp", "totp",
            // 脱敏车道：webhook 地址含签名令牌、receiver_id 是收款身份标识，
            // 此前可经通用通道读出/改写（与 AuditPiiMask 判据对齐）。
            "webhook", "receiver_id");

    /**
     * 哈希类后缀。取值是单向摘要、**不可能**是需要人工订正的业务数据，
     * 故整类禁改（实测库内命中 {@code code_hash} / {@code request_hash}，均属安全相关，无误伤）。
     */
    private static final String CREDENTIAL_COLUMN_SUFFIX = "_hash";

    /**
     * 模式表达不了的精确列名：{@code session_key}（历史 wechat_binding 的微信会话密钥，
     * 表已于 V431 删除；保留列名黑名单，防止未来同名凭据列）。⚠️ 刻意**不**用裸 {@code _key} 后缀 —— 那会误伤
     * {@code task_key}/{@code dept_key}/{@code role_key}/{@code config_key}/{@code dedup_key}
     * 等一大批**业务标识**列（都是运营订正数据的正常对象）。
     */
    private static final Set<String> CREDENTIAL_COLUMNS = Set.of(
            "session_key",
            // ↓ 安全修复路1 精确列名（子串会误伤业务列，故逐个登记）：
            "code",               // sms_verification_code.code 明文码（整表已排除，列级再兜底）
            "verification_code", "sms_code",
            "account_type",       // user_info.account_type 改写=消费者升运营；payout 账户类型同理
            "email", "contact_email",
            "legal_person",       // 商户法人姓名（自然人 PII）
            // 脱敏车道：联系人姓名/反馈联系方式/头像/证照号与图/回调地址此前可经
            // 通用通道明文读出（*_email 另在 isCredentialColumn 按后缀兜底）。
            "contact_name", "alert_contact_name", "account_name", "payee_name",
            "real_name", "holder_name", "contact_info", "avatar_url",
            "business_license_no", "food_business_license_no", "license_image_url",
            "callback_url", "notify_url",
            "business_license_url", // 执照图 fileId 指针：读=枚举入口，写=换执照
            "storage_path",       // file_attachment 对象存储路径（绕过媒体归属校验直达文件）
            "alipay_user_id", "alipay_agreement_id", "payscore_contract_id",
            "wx_consumer_app_id", "wx_merchant_app_id", "wx_official_app_id");

    /**
     * 派生列：由业务侧同步，单表直写会造成「两份真相」漂移，故本通道**读写两侧都排除**。
     *
     * <p>{@code warehouse.manager_user_id} = {@code warehouse_manager} 集合的主责人派生列
     * （V412 多人负责人）。若放开，运营在「数据管理」改这一列会改出「派生列说 A、集合说 B」，
     * 而权限判据读集合 ⇒ 改完不生效且无人察觉。前置条件已由「仓库概览」弹窗承接
     * （那里同时写集合与派生列，并记审计）。</p>
     *
     * <p>对账原文列同理读写皆排除：{@code payment_platform_bill_line.raw_detail} 是渠道
     * 账单整行原文（含用户标识/对方账户/备注 PII），{@code payment_reconciliation.detail}
     * 含错误摘要/账单预览——对账页出口已脱敏，通用通道若可读原文等于绕过脱敏、可写等于
     * 篡改对账留证。运营核对走对账页（脱敏后仍可比对金额/状态）。</p>
     */
    private static final Map<String, Set<String>> DERIVED_COLUMNS = Map.ofEntries(
            Map.entry("warehouse", Set.of("manager_user_id")),
            Map.entry("payment_platform_bill_line", Set.of("raw_detail")),
            Map.entry("payment_reconciliation", Set.of("detail")));

    /** 该表不可经本通道读写的派生列；无则空集。包级可见：可被纯逻辑单测直接钉住。 */
    static Set<String> derivedColumns(String table) {
        if (table == null || table.isBlank()) {
            return Set.of();
        }
        return DERIVED_COLUMNS.getOrDefault(table.trim().toLowerCase(), Set.of());
    }

    /** 该列是否属于凭据/密钥（读写皆禁）。包级可见：策略可被纯逻辑单测直接钉住。 */
    static boolean isCredentialColumn(String column) {
        if (column == null) {
            return true;
        }
        String c = column.toLowerCase();
        if (CREDENTIAL_COLUMNS.contains(c) || c.endsWith(CREDENTIAL_COLUMN_SUFFIX)
                // alert_contact_email 等 *_email 此前漏判（只认 email/contact_email 精确名）
                || c.endsWith("_email")) {
            return true;
        }
        return CREDENTIAL_COLUMN_PATTERNS.stream().anyMatch(c::contains);
    }

    private final JdbcTemplate jdbc;
    private final AdminAuditService auditService;

    /** 删除受保护表集合的懒缓存（schema 在运行期不变，算一次即可） */
    private volatile Set<String> deleteProtectedCache;

    public AdminDataManageService(JdbcTemplate jdbc, AdminAuditService auditService) {
        this.jdbc = jdbc;
        this.auditService = auditService;
    }

    public List<String> listManagedTables() {
        List<String> tables = jdbc.queryForList(
                "SELECT table_name FROM information_schema.tables "
                        + "WHERE table_schema = current_schema() AND table_type = 'BASE TABLE' "
                        + "ORDER BY table_name",
                String.class);
        return tables.stream().filter(t -> !isExcluded(t)).toList();
    }

    /**
     * R22-5（四端审计 2026-11-12）：资金/账本类表<b>不开放删除</b>——schema 推导只认外键
     * RESTRICT/CASCADE，而 {@code recharge_order}（无子表引用，UI 常驻删除按钮）、
     * {@code payment_operation}/{@code wallet_ledger} 等资金凭证没有下游 FK，却被递归 CTE
     * 判为「可删」：删掉后会员累计充值（实时 SUM）、超退检测上限、退款对账对象全部静默消失，
     * 而余额↔流水一致性检查照常绿（无告警）。按语义后缀（零误伤，实库取证 2026-11-12）
     * + 点名清单保护；删除仍不可行时走本集合拦截。
     *
     * <p>刻意**不**保护 {@code ad_revenue_daily}/{@code device_availability_kpi_daily}
     * （KPI 聚合表可重算，非资金凭证）——前缀一刀切会误伤。</p>
     */
    private static final Set<String> FUNDS_LEDGER_SUFFIXES =
            Set.of("_ledger", "_bill", "_split", "_clawback", "_points_log", "_operation");
    private static final Set<String> FUNDS_LEDGER_TABLES = Set.of(
            "recharge_order", "balance_refund_request", "balance_refund_allocation",
            "line_commission_daily", "staff_commission_daily");

    /**
     * P0-2（2026-12-04 复核补漏）：**写通道专用**保护表 —— 「改一格就是改钱」的余额/金额主表。
     *
     * <p><b>为什么不能只靠 {@link #FUNDS_LEDGER_TABLES}</b>：那份清单是 R22-5 为「**删除**」设计的
     * ——它要解决的是「无下游 FK、删掉后对账对象静默消失」的表，所以按语义后缀 + 点名枚举。
     * 但「写」的风险面完全不同：删除怕的是**账本凭证消失**，写入怕的是**余额/金额被直接改写**。
     * 余额主表 {@code wallet_account}（{@code balance_cents}，V544 外键的父表）既没有匹配后缀、
     * 也不在那份清单里，于是上一版 {@link #requireWritable} 修完之后，
     * <b>{@code wallet_account.balance_cents} 仍然可以经通用通道改成任意值</b>——
     * 与该方法 javadoc 里举的头号危害例证自相矛盾。
     *
     * <p><b>为什么单独一份清单而不并进 {@link #FUNDS_LEDGER_TABLES}</b>：那份同时被
     * {@link #deleteProtectedTables()} 消费，已随 R22-5 在实库取证验证过；把写面风险表混进去
     * 会让删除路径的语义一起漂移（删除已由 schema 外键图递归推导，另有判据）。
     * 两份清单分开，各自演进、互不掩护。
     *
     * <p><b>清单边界（对应审查报告 §15.2「谁算资金表要签字」）</b>：本清单是**技术侧当前认定**，
     * 不是业务签字结果。判据是「该表的错会直接变成钱，且有独立业务接口可走」：
     * <ul>
     *   <li>{@code wallet_account} / {@code platform_fund_account}：余额主表，改一格即资损。
     *       前者正是 V544 外键的父表，也是 P0-2 上一版漏掉的那张</li>
     *   <li>{@code platform_fund_flow} / {@code refund_flow}：资金流水，即账本事实本身</li>
     *   <li>{@code cabinet_order_line}：{@code line_amount_cents} 是分账、退款分摊、结算的共同分母</li>
     *   <li>{@code member}：{@code total_spent} 参与会员等级与累计口径（净额回收，MA-284）</li>
     *   <li>{@code finance_margin_daily_lock}：日毛利固化值，历史日只读不回算（P1-39）</li>
     * </ul>
     *
     * <p>⚠️ <b>{@code cabinet_order} 刻意不在本清单里</b>：它虽然带 {@code total_amount_cents} /
     * {@code refunded_cents}（改一格就是改资金事实），但 {@code AdminDataManageTablePolicyTest}
     * 的 {@code MUST_STAY_MANAGED} 已把它登记为「运营本来就该能订正的业务表」。
     * <b>这是一个待签字的冲突，不要单方面在代码里推翻既有决策</b>——要么 §15.2 签字把它移出
     * {@code MUST_STAY_MANAGED} 并加进本清单，要么承认它经通用通道订正是可接受的业务需要。
     * 在那之前本清单不碰它，避免「代码悄悄改了运营的操作流而无人知晓」。
     *
     * <p>制度签字后若某表确定可经通用通道订正，从本清单移除并留记录；**不要**因为「运营一直在用」
     * 就默认它可以写——那正是 P0-2 的成因。
     */
    private static final Set<String> WRITE_PROTECTED_TABLES = Set.of(
            "wallet_account", "platform_fund_account", "platform_fund_flow",
            "cabinet_order_line", "member",
            "finance_margin_daily_lock", "refund_flow",
            // ↓ 报告 §17.2 补漏（2026-12-04）：外审拿实库 information_schema 扫出 73 张带金额列基表，
            // 40 张仍可经本通道直改，其中 20 张「改了就是改钱」。以下 9 张是纯资金账本/交易记录，
            // 运营没有订正需求（核对走只读），且都有独立业务接口可走。
            "order_split_return_leg", "merchant_settlement_bill_adjustment",
            "line_withdraw_request", "merchant_withdraw_request",
            "consumer_preauth_hold", "device_rental_deposit",
            "supplier_payable", "supplier_payment", "payscore_order",
            // ↓ 实库盘点补漏（2026-12-04）：纯事件流水，运营无订正需求（无 status 列，
            // 只有 event_type / amount_cents / reason / operator_id / created_at）。
            "device_rental_deposit_event",
            // ↓ 同批：账本/快照类，运营只能读（对账走只读页）
            "supplier_payable_entry", // 供应商应付**分录**（流水）
            "warehouse_monthly_close_line", // 月结差异行（盘点快照）
            "sku_delist_review", // 下架评审（营收快照）
            // ↓ 外部同步 / 聚合事实（2026-12-04）：运营改这些等于伪造事实，不是订正。
            //    external_* 由 OpsExternalImportController 从渠道导入；ad_revenue_daily 是聚合结果
            //    （全仓无写接口）；jiangyi_recognition_report 是将邑上报的第三方金额。
            "external_product", "external_channel_flow",
            "ad_revenue_daily", "jiangyi_recognition_report",
            // ↓ 2026-12-23 混合模式：盘盈调整单/仓库手工入库审批单审批通过即改动可售/仓库库存，
            //   运营只能经审批接口变更，通用数据通道禁止直改 status/payload。
            "inventory_adjustment", "warehouse_inbound_adjustment",
            // ↓ 2026-12-24 P2：结算凭据表（盐+哈希）只能经签发/轮换/吊销接口变更，
            //   通用通道直改 hash 等于给任意柜机换一把自己知道的结算钥匙。
            "device_settlement_credential",
            // ↓ 2026-12-31 P1 批次1：商品库条目/模板行含 price_cents（可决定铺货写入的
            //   设备覆盖价），通用数据通道禁止绕过商品库/模板业务接口直改价格与归属。
            "product_library_item", "distribution_template_item",
            "product_library_org", "distribution_template",
            "distribution_price_application",
            // ↓ 2026-12-24 服务商分账指令（V611）：直改等于伪造分账/回退事实。
            "provider_profit_sharing_instruction",
            // ↓ 2026-12-24 服务商分账退款事件幂等台账（V630）：直改等于伪造退款回退事实。
            "provider_profit_sharing_refund_event",
            // ↓ 2026-12-24 补登记：设备面 HTTP 凭据表（V367）此前漏登记，风险同上——
            //   通用通道直改 hash 等于给任意柜机换一把自己知道的设备面钥匙（OTA/屏显/广告）。
            "device_http_credential",
            // ↓ 2026-12-24：前端异常聚合表由上报端点 upsert 维护，通用通道直改
            //   等于伪造/抹除异常事实，运营核对走只读。
            "client_error_report",
            // ↓ 2026-12-24 第四轮 C2：库存真值表整表写保护。device_sku_lot（批次量/效期）、
            //   device_sku_inventory（柜汇总量）、warehouse_inventory（仓批次量/效期）此前不在
            //   清单内，通用通道可直改 quantity/expiry_date 绕过盘点审批、FEFO 与库存流水，
            //   甚至把过期批次效期改成未来「洗」成新货。订正一律走盘点/盘盈审批/报损/调拨等
            //   业务接口；本通道只保留读。warehouse_bin_stock 是货位维度同一真值，同理挡。
            "device_sku_lot", "device_sku_inventory",
            "warehouse_inventory", "warehouse_bin_stock",
            // ↓ V617 调拨在途资产账：发出/在途/收货占用真值，直改等于伪造在途资产。
            "warehouse_transfer_in_transit",
            // ↓ V621：积分溯源/增长台账/召回实验表整表写保护（growth_cost_ledger 已命中
            //   _ledger 后缀删除保护，这里显式登记写保护；直改等于伪造负债/成本/对照组事实）。
            "points_redeem_lot_allocation", "growth_cost_ledger",
            "growth_cost_share_config", "recall_batch", "recall_target",
            "member_points_lot",
            // ↓ 安全修复路1：审批体系直改 status/assignee 即绕过 maker-checker
            //   （自批自审）；黑名单直改 expires_at 即自我解封；附件直改
            //   ref_type/ref_id/storage_path 即把私有文件挂到公开命名空间。
            //   三者保留读（运营排障），写一律走业务接口。
            "approval_definition", "approval_instance", "approval_node", "approval_task",
            "user_blacklist", "file_attachment",
            // ↓ V625 第六轮：客服动钱台账/待审批与反馈追加消息整表写保护——
            //   通用通道直改 status/amount 等于伪造审批通过或抹除客服回复事实，
            //   变更一律走 CsMoneyGuardService 审批与反馈回复业务接口；本通道只读。
            "cs_money_action", "user_feedback_message",
            // ↓ 2026-12-24 落码自审 A9：V594-V627 新表全盘点补登记（此前漏登记者）。
            //   merchant_incident_alert（V626 商户事件告警台账）直改等于抹除/伪造告警事实；
            //   wechat_kf_message（V627 微信客服消息）直改等于伪造客服会话事实；
            //   device_event_outbox（V596）直改 status/payload 等于伪造或重放设备事件；
            //   merchant_wallet_adjust_hold（V605 调账冻结）/ merchant_debt_recovery（V608
            //   退场债务追偿）直改 amount/status 等于改钱；batch_refund/batch_refund_item
            //   （V614 批量退款）直改等于伪造退款事实；inventory_drift_signal（V614 漂移
            //   信号）与 video_storage_snapshot（V619 存储快照）是系统聚合事实，只读核对。
            //   platform_refund_cost_ledger 已命中 _ledger 后缀判据，这里显式登记求可见。
            "merchant_incident_alert", "wechat_kf_message",
            "device_event_outbox", "merchant_wallet_adjust_hold",
            "merchant_debt_recovery", "batch_refund", "batch_refund_item",
            "inventory_drift_signal", "video_storage_snapshot",
            "platform_refund_cost_ledger",
            // ↓ 2026-12-31 P1 第二批④：订单纠错台账（额外退款/关单/拉黑/催缴），
            //   直改等于伪造退款/纠错事实，通用通道只读核对。
            "merchant_order_correction");

    /**
     * P0-2 补漏（2026-12-04）：**写保护列** —— 只挡写、不挡读。
     *
     * <p><b>为什么不是整表挡</b>：{@code cabinet_order} 被
     * {@code AdminDataManageTablePolicyTest.MUST_STAY_MANAGED} 登记为「运营本来就该能订正」，
     * 整表挡会推翻既有决策、打断运营订正状态/备注的能力。但金额列不一样 ——
     * {@code total_amount_cents} / {@code paid_amount_cents} / {@code refunded_cents} 是
     * 分账、退款上限、结算单、日毛利锁、佣金基数的**共同分母**，改一格等于同时改所有下游口径，
     * 而通用通道没有幂等键、没有流水、没有写前镜像（报告实测：改完巡检照样报绿）。
     *
     * <p><b>为什么读不挡</b>：运营需要**看**金额才能核对。挡住读会让「数据管理」对这张表失去核对价值，
     * 也会逼人绕过本通道去查库。所以判据是「看得见、改不了」，与
     * {@link #DERIVED_COLUMNS}（读写皆排除，因为派生列读了回写就会与集合打架）刻意不同。
     *
     * <p><b>为什么显式拒绝而不是静默跳过</b>：{@code validatedColumns} 对排除列是静默 {@code continue}
     * ——那对派生列是对的（前端不显示，回写时丢弃无感），但对金额列会让运营**以为改成功了**。
     * 这里直接抛 403 并点名被拒的列。
     *
     * <p>清单判据：该列的错会直接变成钱，且有独立业务接口可走。制度签字（§15.2）后可增减。
     *
     * <p><b>为什么这四张表用列级而不是整表挡</b>（报告 §17.2 点名的 20 张「改了就是改钱」里，
     * 16 张是纯资金账本已整表挡；余下 4 张是**业务主表带金额列**，整表挡会打断运营订正非金额列）：
     * <ul>
     *   <li>{@code cabinet_order}：运营要订正状态/备注（既有决策 MUST_STAY_MANAGED）</li>
     *   <li>{@code user_info}：34 列里只有 {@code total_spent_cents} 一个金额列，其余全是用户资料 ——
     *       整表挡等于不让运营改用户信息</li>
     *   <li>{@code invoice_request}：12 列里运营要改的是 {@code title}（抬头）/ {@code tax_no} /
     *       {@code email} / {@code reject_reason}（驳回原因），只有金额不能碰</li>
     *   <li>{@code payment_reconciliation}：{@code platform_total} / {@code ledger_total} /
     *       {@code diff_cents} / {@code channel_fee_cents} 是**系统跑出来的对账结果**，
     *       改了等于伪造对账；但 {@code status} 留给运营标记核对</li>
     * </ul>
     *
     * <p><b>为什么用 {@code Map.ofEntries} 而不是 {@code Map.of}</b>：{@code Map.of} 最多 10 对
     * key-value，而本清单按实库盘点已超过（17 张表）。用 {@code Map.of} 会在编译期就崩。
     *
     * <p><b>列清单以实库 {@code information_schema} 为准，不以迁移文件扫描为准</b>：
     * 迁移扫描会漏「一条 ALTER 加多列」的后续列（V127 的 {@code device_info} 就是），
     * 也会把「建后被 DROP」的表算进来。门禁 {@code check-money-column-registration} 负责增量，
     * 存量口径必须查实库。
     */
    private static final Map<String, Set<String>> WRITE_PROTECTED_COLUMNS = Map.ofEntries(
            Map.entry("cabinet_order", Set.of(
                    "total_amount_cents", "paid_amount_cents", "refunded_cents",
                    "gross_amount_cents", "original_amount_cents",
                    "member_discount_cents", "activity_discount_cents", "coupon_discount_cents",
                    "balance_before_cents", "balance_after_cents")),
            Map.entry("user_info", Set.of("total_spent_cents")),
            Map.entry("invoice_request", Set.of("amount_cents", "red_flush_refund_cents")),
            Map.entry("payment_reconciliation", Set.of(
                    "platform_total", "ledger_total", "diff_cents", "channel_fee_cents")),
            // ↓ 实库盘点补漏（2026-12-04）：运营要订正的是**非金额**业务列
            // （责任方/索赔单号/对账标记/质检状态），金额列一律不可经通用通道改。
            Map.entry("inventory_write_off", Set.of("cost_cents", "claim_amount_cents")),
            // S-07：盘盈按调整单快照写入的库存流水成本金额，通用通道禁止直改
            Map.entry("inventory_movement", Set.of("cost_cents")),
            Map.entry("payment_platform_bill_line", Set.of("amount_cents", "fee_cents")),
            Map.entry("purchase_order_line", Set.of("unit_cost_cents")),
            // ↓ 主表带金额列（10 张）：运营要改的是商品/设备/合同/会话/供应商的业务字段
            Map.entry("device_info", Set.of(
                    "data_fee_cents", "deposit_cents", "rent_cents", "total_sales_cents")),
            Map.entry("shopping_session", Set.of("coupon_discount_cents", "preauth_cents")),
            Map.entry("site_contract", Set.of("monthly_fee_cents")),
            Map.entry("site_rent_split_rule", Set.of("fixed_cents")),
            Map.entry("warehouse_monthly_close", Set.of("loss_amount_cents", "surplus_amount_cents")),
            Map.entry("supplier", Set.of("credit_limit_cents")),
            Map.entry("sku_catalog", Set.of(
                    "price_cents", "max_price_cents", "min_price_cents",
                    "near_expiry_price_cents", "purchase_cost_cents")),
            Map.entry("slot_template_line", Set.of("price_cents")),
            Map.entry("user_coupon", Set.of("discount_cents", "snapshot_denomination_cents", "snapshot_min_spend_cents")),
            Map.entry("warehouse_inbound_line", Set.of("unit_cost_cents", "total_cost_cents")),
            // ↓ 配置值（2026-12-04，§15.2 签字前按常见情况先定）：这些列运营**该配**，
            //    但该走各自的业务页面/接口（券管理、活动管理、定价、点位、线路、等级规则）——
            //    通用通道无业务校验、无幂等、无业务上下文审计，所以挡金额列、留其余列订正能力。
            // cost_bearer 决定让利由谁承担且带范围校验（PromotionCostBearerGuard），通用通道直改可绕过拦截
            Map.entry("coupon_definition", Set.of("denomination_cents", "min_spend_cents", "cost_bearer")),
            Map.entry("promotion_activity", Set.of(
                    "budget_cents", "used_cents", "fixed_price_cents", "reduce_cents", "cost_bearer")),
            Map.entry("merchant_settlement_bill", Set.of(
                    "promotion_discount_cents", "platform_promotion_discount_cents",
                    "merchant_promotion_discount_cents")),
            Map.entry("member_level_rule", Set.of("max_spent", "min_spent")),
            Map.entry("line_route_member", Set.of("commission_per_unit_cents")),
            Map.entry("line_promo_task", Set.of("bounty_cents")),
            Map.entry("machine_position_config", Set.of("electric_amount_cents")),
            Map.entry("device_sku_price", Set.of("price_cents")),
            // V658 经营模式/归属决定盘亏谁承担：通用通道直改可绕过互斥校验与变更审计，
            // 唯一写入口是仓库编辑接口（WarehouseService#applyOwnershipConfig）
            Map.entry("warehouse", Set.of(
                    "operation_mode", "merchant_id", "line_leader_user_id")),
            // V665 工单来源决定商户可否取消与工作台待办口径：通用通道直改可伪造
            // 商户申请/抹除来源，唯一写入口是建单接口（平台/商户），本列只读。
            Map.entry("repair_ticket", Set.of("source")),
            Map.entry("merchant", Set.of("min_settle_amount_cents",
                    "exit_debt_cents", "exit_deposit_balance_cents", "exit_net_cents",
                    "exit_wallet_balance_cents", "exit_wallet_frozen_cents")));

    /** 该表不可经本通道**写入**的列（读不受影响）；无则空集。包级可见：纯逻辑单测可钉。 */
    static Set<String> writeProtectedColumns(String table) {
        if (table == null || table.isBlank()) {
            return Set.of();
        }
        return WRITE_PROTECTED_COLUMNS.getOrDefault(table.trim().toLowerCase(), Set.of());
    }

    /** 写路径拦截：命中写保护列即 403，并点名被拒列（不静默跳过）。 */
    private void requireColumnsWritable(String table, Map<String, Object> columns) {
        if (columns == null || columns.isEmpty()) {
            return;
        }
        Set<String> protectedCols = writeProtectedColumns(table);
        if (protectedCols.isEmpty()) {
            return;
        }
        List<String> hit = columns.keySet().stream()
                .filter(protectedCols::contains)
                .sorted()
                .toList();
        if (!hit.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "金额/资金列不开放通用写通道：" + table + "." + String.join(", ", hit)
                            + "（可读不可改；请走对应业务接口或审批流程）");
        }
    }

    /**
     * P0-2（2026-12-04）：资金/账本表**不开放通用写通道**。
     *
     * <p>此前只有删除路径消费 {@link #isFundsLedgerTable}（见 {@link #deleteProtectedTables()}），
     * 而 {@link #updateRow} / {@link #insertRow} 只做 {@link #requireManaged} + 列白名单，
     * 于是可以直接把 {@code wallet_account.balance_cents} 改成任意值、把
     * {@code payment_operation.status} 拨回 {@code COMPLETED}——而且一致性巡检读的就是同一批表，
     * 改完照样报绿（自证式造假，见 §02 P0-2）。
     *
     * <p>资金数据的更正必须走各自业务接口（带幂等键与流水），或走 §15.2 约定的审批通道；
     * 通用通道只保留「看」的能力。**不要**用「反正有审计日志」为写开绿灯——
     * 有该权限的人同样能改审计，事后记账不如事前禁止。
     */
    private void requireWritable(String table) {
        if (isWriteProtectedTable(table)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "资金/账本表不开放通用写通道：" + table + "（请走对应业务接口或审批流程）");
        }
    }

    /**
     * 写通道保护判定（P0-2）：账本语义表 **或** 余额/金额主表。
     *
     * <p>与 {@link #isFundsLedgerTable} 的关系：后者是删除侧判据，这里是它的超集。
     * 两份清单刻意不合并——删除与写入的风险面不同，合并会让其中一侧的语义漂移。
     */
    static boolean isWriteProtectedTable(String table) {
        return isFundsLedgerTable(table) || WRITE_PROTECTED_TABLES.contains(table);
    }

    /** 资金/账本语义表判定（R22-5）。 */
    static boolean isFundsLedgerTable(String table) {
        if (table == null || FUNDS_LEDGER_TABLES.contains(table)) {
            return table != null;
        }
        return FUNDS_LEDGER_SUFFIXES.stream().anyMatch(table::endsWith);
    }

    /**
     * 「删除可能被挡住」的表集合 —— 由 schema 推导，**不手写清单**（手写清单必漂）。
     *
     * <p>判据：某表 T 若其行删除可能被 RESTRICT / NO ACTION 外键拒绝，或 T 删除时会
     * CASCADE 到这样一张表，则 T 不开放删除。</p>
     *
     * <p>例：{@code shopping_session →CASCADE→ cabinet_order}，而 {@code cabinet_order}
     * 被 {@code order_revenue_split(...RESTRICT)} 等挡住 ⇒ 会话删除同样不可靠。</p>
     */
    public Set<String> deleteProtectedTables() {
        Set<String> cached = deleteProtectedCache;
        if (cached != null) {
            return cached;
        }
        List<String> names = jdbc.queryForList(
                "WITH RECURSIVE cascade_edge AS ("
                        + "  SELECT c.confrelid AS parent, c.conrelid AS child FROM pg_constraint c"
                        + "  WHERE c.contype = 'f' AND c.confdeltype = 'c'),"
                        + " blocker AS ("
                        + "  SELECT DISTINCT c.confrelid AS relid FROM pg_constraint c"
                        + "  WHERE c.contype = 'f' AND c.confdeltype IN ('r', 'a')),"
                        + " unsafe(relid) AS ("
                        + "  SELECT relid FROM blocker"
                        + "  UNION"
                        + "  SELECT e.parent FROM cascade_edge e JOIN unsafe u ON u.relid = e.child)"
                        + " SELECT cl.relname FROM unsafe u"
                        + " JOIN pg_class cl ON cl.oid = u.relid"
                        + " JOIN pg_namespace ns ON ns.oid = cl.relnamespace"
                        + " WHERE cl.relkind = 'r' AND ns.nspname = current_schema()",
                String.class);
        Set<String> set = new java.util.HashSet<>(names);
        set.addAll(FUNDS_LEDGER_TABLES);
        for (String t : listManagedTables()) {
            if (isFundsLedgerTable(t)) {
                set.add(t);
            }
        }
        deleteProtectedCache = Set.copyOf(set);
        return deleteProtectedCache;
    }

    /** 全部受管表的删除能力（表名 → 是否允许删除），供前端一次性拉取 */
    public Map<String, Boolean> deleteCapabilities() {
        Set<String> protectedTables = deleteProtectedTables();
        Map<String, Boolean> out = new LinkedHashMap<>();
        for (String t : listManagedTables()) {
            out.put(t, !protectedTables.contains(t));
        }
        return out;
    }

    /**
     * 单表列元数据：列名 + PG 类型 + 可空 / 有默认值（含 identity）/ 主键 / **必填** / **列注释**。
     *
     * <p>{@code required} 由 SQL 直接算（NOT NULL 且无默认值且非 identity），**不由前端推导** ——
     * 这条规则前端自己推过一版，判成「主键一律不必填」，于是新增模板漏掉主键列
     * （{@code exception_id} 这类**应用侧赋值**的 varchar 主键 NOT NULL 无默认），
     * 保存必 400「缺少必填字段」：又造出一个「必点必失败」的入口。</p>
     *
     * <p>{@code comment} 是 PG 列注释（{@code col_description}）。必须带上：
     * 「新增/编辑数据」的表单要给人看，而**列名是给机器看的** —— 实测库里
     * {@code session_id} 注释是「购物会话ID」、{@code state} 是「状态机状态」，
     * 不带注释的表单等于让人照着数据库字典填空，运营根本没法用。
     * 注释可能为空（不是每张表都写了），前端须有回落（退到列名）。</p>
     */
    public record ColumnMeta(
            String name,
            String type,
            boolean nullable,
            boolean hasDefault,
            boolean primaryKey,
            boolean required,
            String comment) {}

    /**
     * 列元数据 —— 供渲染原始表撰写表单与列清单使用。
     * <p>⚠️ 现状（2026-09-23）：前端入口已撤（写原始列「加上去也没用」），
     * 当前仅 API 与集成测试在使用。</p>
     * 一律现查 {@code information_schema} / {@code pg_description}：手写列清单必漂。
     */
    public List<ColumnMeta> columnMetadata(String table) {
        requireManaged(table);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT c.column_name AS name, c.udt_name AS col_type,"
                        + " (c.is_nullable = 'YES') AS can_be_null,"
                        + " (c.column_default IS NOT NULL OR c.is_identity = 'YES') AS has_default,"
                        + " (pk.column_name IS NOT NULL) AS is_pk,"
                        + " (c.is_nullable = 'NO' AND c.column_default IS NULL"
                        + "  AND c.is_identity = 'NO') AS required,"
                        + " d.description AS col_comment"
                        + " FROM information_schema.columns c"
                        + " LEFT JOIN ("
                        + "   SELECT kcu.column_name FROM information_schema.table_constraints tc"
                        + "   JOIN information_schema.key_column_usage kcu"
                        + "     ON tc.constraint_name = kcu.constraint_name"
                        + "    AND tc.table_schema = kcu.table_schema"
                        + "   WHERE tc.table_schema = current_schema() AND tc.table_name = ?"
                        + "     AND tc.constraint_type = 'PRIMARY KEY'"
                        + " ) pk ON pk.column_name = c.column_name"
                        // 列注释：pg_description 按 (表 oid, 列序号) 存
                        + " LEFT JOIN pg_class cl ON cl.relname = c.table_name"
                        + "   AND cl.relnamespace = current_schema()::regnamespace"
                        + " LEFT JOIN pg_description d ON d.objoid = cl.oid"
                        + "   AND d.objsubid = c.ordinal_position"
                        + " WHERE c.table_schema = current_schema() AND c.table_name = ?"
                        + " ORDER BY c.ordinal_position",
                table, table);
        List<ColumnMeta> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            // 凭据/身份列不进列元数据：表单不该提供「看得见却保存必 403」的列，
            // 与 rowDetail 不回吐、validatedColumns 拒绝写入三侧口径一致。
            if (isCredentialColumn(String.valueOf(r.get("name")))) {
                continue;
            }
            Object comment = r.get("col_comment");
            out.add(new ColumnMeta(
                    String.valueOf(r.get("name")),
                    String.valueOf(r.get("col_type")),
                    Boolean.TRUE.equals(r.get("can_be_null")),
                    Boolean.TRUE.equals(r.get("has_default")),
                    Boolean.TRUE.equals(r.get("is_pk")),
                    Boolean.TRUE.equals(r.get("required")),
                    comment == null ? null : String.valueOf(comment)));
        }
        return out;
    }

    /**
     * 单行**原始列值**：列名 = 数据库列名（snake_case），值统一取 {@code ::text}（NULL 原样为 null）。
     *
     * <p>为什么编辑框必须用数据库列名而不是列表接口的 DTO 字段名：{@link #updateRow} 的列校验走
     * {@code information_schema.columns}，只认 snake_case。前端若把 DTO（camelCase）填进编辑框，
     * 保存时每个键都判「未知列」⇒ 400 —— 即「编辑数据」对**任何**表都必然失败
     * （2026-09-23 实测：{@code PUT {sessionId,…}} → {@code 400 未知列：sessionId}）。</p>
     *
     * <p>值取 text 与写入侧对称：写入侧一律 {@code CAST(? AS <udt>)}，故 text 形态可原样回写，
     * 数字 / 时间戳 / 布尔 / jsonb 都不必在两端各写一套转换规则。</p>
     */
    public Map<String, Object> rowDetail(String table, String id) {
        requireManaged(table);
        PkColumn pk = primaryKey(table);
        StringBuilder select = new StringBuilder();
        for (String col : columnTypes(table).keySet()) {
            // 凭据/身份列与派生列连 SELECT 都不进：不把 secret 读进内存再删键。
            if (isCredentialColumn(col) || derivedColumns(table).contains(col)) {
                continue;
            }
            if (select.length() > 0) {
                select.append(", ");
            }
            select.append(col).append("::text AS ").append(col);
        }
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT " + select + " FROM " + table
                        + " WHERE " + pk.name() + " = " + placeholder(pk.udt()),
                id);
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "记录不存在：" + table + "." + id);
        }
        // 凭据/身份列一律不回吐（SELECT 已排除，这里再删键兜底）：
        // 拿到 totp_secret 就等于拿到该账号的 2FA 一次性密码，拿到 password_hash
        // 可离线爆破；而这张表里就躺着后台管理员账号。
        Map<String, Object> row = new LinkedHashMap<>(rows.get(0));
        row.keySet().removeIf(AdminDataManageService::isCredentialColumn);
        // 派生列不回吐：编辑框没有它 ⇒ 保存时不会把它原样写回（否则「编辑仓库名称」会顺手
        // 用界面读到的旧值覆盖负责人派生列，与集合打架）。
        row.keySet().removeIf(col -> derivedColumns(table).contains(col));
        return row;
    }

    @Transactional
    public void deleteRow(Long operatorId, String table, String id) {
        requireManaged(table);
        // 写保护与 update/insert 同口径：此前删除只查 deleteProtectedTables（资金账本
        // 子集），WRITE_PROTECTED 的余额/金额主表可经删除通道整行删掉，绕过 requireWritable。
        requireWritable(table);
        if (deleteProtectedTables().contains(table)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该表存在可能阻止删除的下游引用，未开放删除：" + table);
        }
        PkColumn pk = primaryKey(table);
        Map<String, String> types = columnTypes(table);
        // R22-5（四端审计 2026-11-12）：删除审计补 before 全值——此前只记 pk=xxx，
        // 事后既不知道删了多少钱、也无法重建（对齐 DATA_UPDATE 的 before/after 口径）。
        // 行取不到时不提前抛 404：继续走删除的原有「0 行 → 404」路径（与 updateRow 同款语义）。
        // before 快照只取非凭据/身份列：此前整行进审计 detail，password_hash/
        // totp_secret/phone/open_id 明文长期留在 admin_audit_log 里。
        java.util.Set<String> beforeCols = new LinkedHashSet<>(types.keySet());
        beforeCols.removeIf(AdminDataManageService::isCredentialColumn);
        Map<String, Object> beforeRow = beforeCols.isEmpty()
                ? null : selectRowAsText(table, pk, id, beforeCols);
        // §05#28（2026-12-06）：带 is_deleted 标记的表（@TableLogic 软删语义，见 V238 基线）改走
        // **软删**（UPDATE is_deleted = true），不再硬 DELETE。硬删会绕过软删除语义并触发级联：
        // 实测危害链是 DELETE user_info → V218 的 member_user_id_fkey **ON DELETE CASCADE**
        // 连坐删 member → member 的积分流水失去主体，留下孤儿流水。软删后父行仍在、级联不触发，
        // 且与业务侧 @TableLogic 的读口径一致（删除后同样查询不可见）。
        // 判据按 information_schema 现查（is_deleted 且类型 bool），不手写表清单——手写清单必漂。
        int rows;
        String mode;
        if ("bool".equals(types.get("is_deleted"))) {
            // A5：软删 user_info 前拦截仍有待办审批的账号（被删者登不进且无法被改派 ⇒ 节点卡死）。
            requireNoPendingApprovalTasksForUser(table, id, "删除");
            rows = jdbc.update(
                    "UPDATE " + table + " SET is_deleted = " + placeholder("bool")
                            + " WHERE " + pk.name() + " = " + placeholder(pk.udt()),
                    true, id);
            mode = "软删(is_deleted=true)";
        } else {
            rows = jdbc.update(
                    "DELETE FROM " + table + " WHERE " + pk.name() + " = " + placeholder(pk.udt()), id);
            mode = "硬删";
        }
        if (rows == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "记录不存在：" + table + "." + id);
        }
        if (rows > 1) {
            // 兜底：主键定位本应至多一行，多行说明主键元数据与实际约束漂移，整事务回滚。
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "主键定位命中多行（" + rows + "），已回滚删除：" + table + "." + id);
        }
        auditService.appendLog(operatorId, "DATA_DELETE", table.toUpperCase(), id,
                "mode=" + mode + "; pk=" + pk.name() + "; before=" + maskedRowDetail(beforeRow));
    }

    @Transactional
    public int updateRow(Long operatorId, String table, String id, Map<String, Object> columns) {
        requireManaged(table);
        requireWritable(table);
        requireColumnsWritable(table, columns);
        Map<String, String> types = columnTypes(table);
        PkColumn pk = primaryKey(table);
        Map<String, Object> safe = validatedColumns(types, columns, excludedForWrite(table, pk.name()));
        if (safe.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "没有可更新的列");
        }
        // A5：编辑通道把 user_info.is_deleted 拨成 true 等价于软删（且不改 status），同样要拦截待办审批。
        if ("user_info".equals(table) && isTruthy(safe.get("is_deleted"))) {
            requireNoPendingApprovalTasksForUser(table, id, "软删");
        }
        // A5 自审补充：把 ACTIVE 账号经编辑通道停用也会让已有待办无人能处理（已停用账号不再解析、登录被拒），
        // 仅「ACTIVE → 非 ACTIVE」的真实状态变化触发，避免已停用账号连改资料也被拦。
        if ("user_info".equals(table) && safe.get("status") != null && id != null && id.matches("\\d+")) {
            String newStatus = String.valueOf(safe.get("status")).trim();
            if (!"ACTIVE".equalsIgnoreCase(newStatus)) {
                String currentStatus = jdbc.queryForObject(
                        "SELECT status FROM user_info WHERE user_id = " + placeholder("int8"),
                        String.class, id);
                if ("ACTIVE".equalsIgnoreCase(currentStatus)) {
                    requireNoPendingApprovalTasksForUser(table, id, "停用");
                }
            }
        }
        // CB-021（2026-10-09）：审计补 before/after。原先 detail 只记列名（columns=a,b,c），
        // 事后无法回答「这条数据被改成了什么」——审计只剩报警价值、没有还原价值。
        // 现改为 UPDATE 前先按主键取旧值（::text，与写入侧 CAST 对称），记 col=old→new。
        // 凭据列在 validatedColumns 已整列拒绝，safe 里不可能出现，故旧值回吐没有凭据泄露面。
        // ⚠️ 旧行取不到时**不**提前抛 404：AdminDataManageBindingTest 钉住「值不可解析 →
        // DataIntegrityViolation(class 22)」用不存在的行作载体，提前 404 会改变错误语义；
        // 继续走 UPDATE 原有「0 行 → 404」路径，绑定类失败照常发生在 UPDATE 上。
        Map<String, Object> oldRow = selectRowAsText(table, pk, id, safe.keySet());
        List<Object> params = new ArrayList<>();
        StringBuilder sql = new StringBuilder("UPDATE ").append(table).append(" SET ");
        for (Map.Entry<String, Object> e : safe.entrySet()) {
            sql.append(e.getKey()).append(" = ").append(placeholder(types, e.getKey())).append(", ");
            params.add(e.getValue());
        }
        sql.setLength(sql.length() - 2);
        sql.append(" WHERE ").append(pk.name()).append(" = ").append(placeholder(types, pk.name()));
        params.add(id);
        int rows = jdbc.update(sql.toString(), params.toArray());
        if (rows == 0) {
            // 并发下旧行在本事务 SELECT 后被删；兜底同 404（异常触发回滚，审计不会落库）
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "记录不存在：" + table + "." + id);
        }
        if (rows > 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "主键定位命中多行（" + rows + "），已回滚更新：" + table + "." + id);
        }
        auditService.appendLog(operatorId, "DATA_UPDATE", table.toUpperCase(), id,
                changeDetail(safe, oldRow == null ? Map.of() : oldRow));
        return rows;
    }

    /**
     * 按主键取指定列的旧值（统一 {@code ::text}，NULL 原样为 null）；行不存在返回 null。
     * 仅用于审计：列名来自 {@link #validatedColumns} 白名单校验后的键集，无注入面。
     */
    private Map<String, Object> selectRowAsText(String table, PkColumn pk, String id, Set<String> columns) {
        StringBuilder select = new StringBuilder();
        for (String col : columns) {
            if (select.length() > 0) {
                select.append(", ");
            }
            select.append(col).append("::text AS ").append(col);
        }
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT " + select + " FROM " + table
                        + " WHERE " + pk.name() + " = " + placeholder(pk.udt()),
                id);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** 单值在审计 detail 里的截断上限：防长文本列撑爆 512 字符的 detail 字段。 */
    private static final int AUDIT_VALUE_MAX = 120;

    /** 审计值形态：先按列名/值形态脱敏 PII（AuditPiiMask），再截断（appendLog 仍有 512 兜底）。 */
    private static String auditValue(String column, Object v) {
        if (v == null) {
            return "null";
        }
        String s = AuditPiiMask.maskColumnValue(column, v);
        return s.length() <= AUDIT_VALUE_MAX ? s : s.substring(0, AUDIT_VALUE_MAX) + "...(截断)";
    }

    /** 删除 before 快照的审计形态：逐列脱敏后拼 col=value，凭据列已在取数侧排除。 */
    static String maskedRowDetail(Map<String, Object> row) {
        if (row == null) {
            return "null";
        }
        StringBuilder sb = new StringBuilder("{");
        for (Map.Entry<String, Object> e : row.entrySet()) {
            if (sb.length() > 1) {
                sb.append(", ");
            }
            sb.append(e.getKey()).append("=").append(auditValue(e.getKey(), e.getValue()));
        }
        return sb.append("}").toString();
    }

    /**
     * 审计 detail：{@code col=old→new} 逗号分隔。包级可见供纯逻辑单测直接钉住格式
     * （不需要起 Spring / 连库即可验证截断与 null 形态）。
     */
    static String changeDetail(Map<String, Object> safe, Map<String, Object> oldRow) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Object> e : safe.entrySet()) {
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(e.getKey()).append("=")
                    .append(auditValue(e.getKey(), oldRow.get(e.getKey()))).append("->")
                    .append(auditValue(e.getKey(), e.getValue()));
        }
        return sb.toString();
    }

    @Transactional
    public int insertRow(Long operatorId, String table, Map<String, Object> columns) {
        requireManaged(table);
        requireWritable(table);
        requireColumnsWritable(table, columns);
        Map<String, String> types = columnTypes(table);
        Map<String, Object> safe = validatedColumns(types, columns, excludedForWrite(table, null));
        if (safe.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "没有可插入的列");
        }
        List<Object> params = new ArrayList<>();
        StringBuilder cols = new StringBuilder();
        StringBuilder marks = new StringBuilder();
        for (Map.Entry<String, Object> e : safe.entrySet()) {
            cols.append(e.getKey()).append(", ");
            marks.append(placeholder(types, e.getKey())).append(", ");
            params.add(e.getValue());
        }
        cols.setLength(cols.length() - 2);
        marks.setLength(marks.length() - 2);
        // §05#27（2026-12-06）：审计定位键改取**主键**。旧实现取「第一个提交列的值」——
        // 提交列序与主键无关，审计里的定位键既可能张冠李戴、也可能命中凭据列形态，
        // 事后无法按它定位到新插入的行。现在用 INSERT ... RETURNING 主键列取真实主键：
        // 应用侧赋值 / identity / 默认生成三种形态都能拿回；表无主键时记 null 并注明。
        PkColumn pk = findPrimaryKey(table);
        int rows;
        String auditKey;
        if (pk != null) {
            auditKey = jdbc.queryForObject(
                    "INSERT INTO " + table + " (" + cols + ") VALUES (" + marks + ") RETURNING " + pk.name(),
                    (rs, i) -> rs.getString(1),
                    params.toArray());
            rows = 1;
        } else {
            rows = jdbc.update(
                    "INSERT INTO " + table + " (" + cols + ") VALUES (" + marks + ")",
                    params.toArray());
            auditKey = "null";
        }
        auditService.appendLog(operatorId, "DATA_INSERT", table.toUpperCase(), auditKey,
                "columns=" + String.join(",", safe.keySet()) + "; pk="
                        + (pk == null ? "null（该表无主键，审计定位键缺失）" : pk.name()));
        return rows;
    }

    /**
     * A5：user_info 软删前检查待办审批。被软删账号无法登录，而 completeApproved/completeRejected
     * 要求 actor 必须等于节点的 PENDING 处理人，且没有改派入口 ⇒ 其待办无人能处理，
     * 唯一处理人 / ALL 会签节点永久卡死。这里 fail-closed：宁可拒绝删除，也不制造卡死审批。
     */
    private void requireNoPendingApprovalTasksForUser(String table, String id, String action) {
        if (!"user_info".equals(table) || id == null || !id.matches("\\d+")) {
            return;
        }
        Long pending = jdbc.queryForObject(
                "SELECT COUNT(*) FROM approval_task t"
                        + " JOIN approval_instance i ON i.instance_id = t.instance_id"
                        + " WHERE t.assignee_user_id = " + placeholder("int8")
                        + " AND t.status = 'PENDING' AND i.status = 'PENDING'",
                Long.class, id);
        if (pending != null && pending > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该用户仍有 " + pending + " 条待处理审批任务，无法" + action
                            + "（删除后审批将永久卡死）；请先完成或处理相关审批");
        }
    }

    static boolean isTruthy(Object v) {
        if (v == null) {
            return false;
        }
        if (v instanceof Boolean b) {
            return b;
        }
        // 与 PG boolean 文本转换口径对齐（true/t/1/yes/on 皆为真）；未知值按 fail-closed 当真，
        // 防止用 "1"/"t" 之类的合法布尔写法绕过软删前的待办审批检查。
        String s = String.valueOf(v).trim().toLowerCase(java.util.Locale.ROOT);
        return switch (s) {
            case "", "false", "f", "0", "no", "off" -> false;
            default -> true;
        };
    }

    // —— 校验 ————————————————————————————————————————————

    /**
     * 该表是否禁止经通用通道操作：**显式清单 ∪ 前缀规则**。
     *
     * <p>包级可见是**有意的**：让策略本身可以被纯逻辑单测直接钉住
     * （不需要起 Spring / Docker 就能验证「新增同族表是否自动被挡」），
     * 避免判据只能靠「连库跑一遍」才发现规则漏了。</p>
     */
    static boolean isExcluded(String table) {
        if (table == null) {
            return true;
        }
        if (EXCLUDED_TABLES.contains(table)) {
            return true;
        }
        return EXCLUDED_PREFIXES.stream().anyMatch(table::startsWith);
    }

    private void requireManaged(String table) {
        if (table == null || !table.matches("[a-z0-9_]+") || isExcluded(table)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "该表不允许通过通用数据管理通道操作");
        }
        Integer exists = jdbc.queryForObject(
                "SELECT COUNT(*) FROM information_schema.tables "
                        + "WHERE table_schema = current_schema() AND table_name = ?",
                Integer.class, table);
        if (exists == null || exists == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "表不存在：" + table);
        }
    }

    /** 主键列：列名 + PG 类型名（{@code udt_name}）。类型名用于给占位符加显式 CAST。 */
    private record PkColumn(String name, String udt) {}

    private PkColumn primaryKey(String table) {
        java.util.List<PkColumn> pks = findPrimaryKeys(table);
        if (pks.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "该表没有主键，不支持按行操作：" + table);
        }
        if (pks.size() > 1) {
            // 复合主键：API 只传单个 id，此前只取第一列做 WHERE ⇒ 更新/删除/详情
            // 会命中同第一列的多行（多行误改/误删）。无复合键编码协议前 fail-closed，
            // 请走对应业务接口；insertRow 不经此处，不受影响。
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "该表为复合主键（" + pks.stream().map(PkColumn::name)
                            .collect(java.util.stream.Collectors.joining(", "))
                            + "），通用数据管理不支持按单值定位行：" + table);
        }
        return pks.get(0);
    }

    /**
     * 主键列；表**没有主键时返回 null** 而不是抛错 —— 供 {@link #insertRow} 的审计定位键
     * 区分「无主键 ⇒ 记 null 并注明」与「有主键 ⇒ 取值」两种形态（§05#27）。
     */
    private PkColumn findPrimaryKey(String table) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT kcu.column_name AS name, col.udt_name AS udt "
                        + "FROM information_schema.table_constraints tc "
                        + "JOIN information_schema.key_column_usage kcu "
                        + "ON tc.constraint_name = kcu.constraint_name AND tc.table_schema = kcu.table_schema "
                        + "JOIN information_schema.columns col "
                        + "ON col.table_schema = kcu.table_schema AND col.table_name = kcu.table_name "
                        + "AND col.column_name = kcu.column_name "
                        + "WHERE tc.table_schema = current_schema() AND tc.table_name = ? "
                        + "AND tc.constraint_type = 'PRIMARY KEY' ORDER BY kcu.ordinal_position",
                table);
        if (rows.isEmpty()) {
            return null;
        }
        Map<String, Object> row = rows.get(0);
        return new PkColumn(String.valueOf(row.get("name")), String.valueOf(row.get("udt")));
    }

    /** 全部主键列（ordinal 序）；复合主键判定用，单列形态见 {@link #findPrimaryKey}。 */
    private java.util.List<PkColumn> findPrimaryKeys(String table) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT kcu.column_name AS name, col.udt_name AS udt "
                        + "FROM information_schema.table_constraints tc "
                        + "JOIN information_schema.key_column_usage kcu "
                        + "ON tc.constraint_name = kcu.constraint_name AND tc.table_schema = kcu.table_schema "
                        + "JOIN information_schema.columns col "
                        + "ON col.table_schema = kcu.table_schema AND col.table_name = kcu.table_name "
                        + "AND col.column_name = kcu.column_name "
                        + "WHERE tc.table_schema = current_schema() AND tc.table_name = ? "
                        + "AND tc.constraint_type = 'PRIMARY KEY' ORDER BY kcu.ordinal_position",
                table);
        return rows.stream()
                .map(row -> new PkColumn(String.valueOf(row.get("name")), String.valueOf(row.get("udt"))))
                .toList();
    }

    /** 列名 → PG 类型名（{@code udt_name}），用于给每个占位符加上与该列一致的显式 CAST。 */
    private Map<String, String> columnTypes(String table) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT column_name AS name, udt_name AS udt FROM information_schema.columns "
                        + "WHERE table_schema = current_schema() AND table_name = ?",
                table);
        Map<String, String> out = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) {
            out.put(String.valueOf(r.get("name")), String.valueOf(r.get("udt")));
        }
        return out;
    }

    /** 数组类型的 {@code udt_name} 形如 `_int4`，CAST 目标须写作 `int4[]`。 */
    private static String castType(String udt) {
        return udt.startsWith("_") ? udt.substring(1) + "[]" : udt;
    }

    private static String placeholder(String udt) {
        return "CAST(? AS " + castType(udt) + ")";
    }

    private static String placeholder(Map<String, String> types, String column) {
        return placeholder(types.get(column));
    }

    /** 写/读时须排除的列：主键（写） + 派生列（读写皆排除，见 {@link #DERIVED_COLUMNS}）。 */
    private static Set<String> excludedForWrite(String table, String pkColumn) {
        Set<String> out = new LinkedHashSet<>(derivedColumns(table));
        if (pkColumn != null && !pkColumn.isBlank()) {
            out.add(pkColumn);
        }
        return out;
    }

    /** 列名必须真实存在（防注入），返回有序副本；排除列（如主键/审计列）单独传入 */
    private Map<String, Object> validatedColumns(
            Map<String, String> types, Map<String, Object> columns, Set<String> excluded) {
        if (columns == null || columns.isEmpty()) {
            return new java.util.HashMap<>();
        }
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : columns.entrySet()) {
            String col = e.getKey();
            if (excluded.contains(col)) {
                continue;
            }
            if (!types.containsKey(col)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "未知列：" + col);
            }
            if (isCredentialColumn(col)) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                        "该列属于凭据/密钥，禁止经通用数据管理通道写入：" + col);
            }
            out.put(col, e.getValue());
        }
        return out;
    }

    /** 外键违约文案里被引用的约束 / 表（PG 固定形如：constraint "x" on table "y"） */
    private static final Pattern FK_DETAIL = Pattern.compile("constraint \"([^\"]+)\" on table \"([^\"]+)\"");

    /** 外键冲突等数据库约束错误 → 可读 4xx（不回吐 PG 原文，避免泄露内部结构） */
    public ResponseStatusException translateIntegrity(DataIntegrityViolationException e) {
        Throwable root = e.getMostSpecificCause();
        String detail = root != null ? String.valueOf(root.getMessage()) : "";
        // DB 错误只以脱敏形态进日志：duplicate key 的 Detail 带列值
        // （Key (phone_number)=(138...)），原样落日志等于把 PII 写进日志系统。
        // 不打堆栈——堆栈的 cause message 同样带未脱敏 Detail。
        log.warn("data manage integrity violation: {}", AuditPiiMask.maskText(detail));
        String state = root instanceof SQLException se ? se.getSQLState() : null;
        Matcher m = FK_DETAIL.matcher(detail);
        if (m.find()) {
            return new ResponseStatusException(HttpStatus.CONFLICT,
                    "存在下游引用，已拒绝该操作（被引用于表 " + m.group(2) + "，约束 " + m.group(1) + "）");
        }
        if (state != null) {
            if (state.startsWith("22")) {
                // 22xxx = data exception：值无法按目标列的类型解析
                // （22P02 文本不合法 / 22003 超范围 / 22007-22008 日期时间格式…）⇒ 调用方的输入问题
                return new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "字段值或主键格式不合法：数据库无法按目标列的类型解析该值");
            }
            if ("23502".equals(state)) {
                return new ResponseStatusException(HttpStatus.BAD_REQUEST, "缺少必填字段（该列不允许为空）");
            }
            if ("23505".equals(state)) {
                return new ResponseStatusException(HttpStatus.CONFLICT, "唯一约束冲突（该值已存在）");
            }
            if ("23503".equals(state)) {
                return new ResponseStatusException(HttpStatus.CONFLICT, "外键约束拒绝该操作（引用的上游记录不存在）");
            }
        }
        return new ResponseStatusException(HttpStatus.CONFLICT, "数据库约束拒绝该操作（存在违反约束的数据）");
    }
}
