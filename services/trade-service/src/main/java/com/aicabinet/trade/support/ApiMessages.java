package com.aicabinet.trade.support;

import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 面向用户/API 的中文错误文案。服务层优先直接使用常量；遗留英文消息经 {@link #translate(String)} 转换。
 */
public final class ApiMessages {

    private ApiMessages() {}

    // 认证
    public static final String MISSING_TOKEN = "请先登录";
    public static final String INVALID_TOKEN = "登录已失效，请重新登录";
    /** CB-070：refresh 被拒要按成因分档，别再让「超过宽限期」「被下线」「会话纪元重置」共用一句。 */
    public static final String REFRESH_GRACE_EXPIRED = "登录已超过有效期，请重新登录";
    public static final String SESSION_REVOKED_ELSEWHERE = "该登录已退出或被管理员下线，请重新登录";
    public static final String SESSION_EPOCH_RESET = "系统会话已重置，请重新登录";
    /**
     * P1-9：会话达到**绝对**寿命（不是单 token 过期，也不是宽限期耗尽）。
     *
     * <p>文案必须与另外两句区分开：宽限期是「闲置太久」，纪元重置是「服务端主动踢」，
     * 这一句是「登录太久、必须重新验证身份」—— 用户看到的是「每隔一段时间要重输一次密码」，
     * 而不是「我明明刚用过怎么掉线了」。
     */
    public static final String SESSION_LIFETIME_EXCEEDED = "登录时间过长，请重新登录以继续使用";
    /**
     * P1-10：该用户的会话纪元已变（改密 / 管理员重置 / 封禁 / 注销）。
     *
     * <p>与 {@link #SESSION_REVOKED_ELSEWHERE} 的区别：那句是「这次登录被单独踢掉」，
     * 这句是「账号本身发生了安全事件，全部登录一并作废」—— 用户需要知道要去查密码/账号状态。
     */
    public static final String SESSION_EPOCH_USER_CHANGED = "账号安全设置已变更（密码修改/账号状态变化），请重新登录";
    public static final String INVALID_PHONE = "手机号格式不正确";
    public static final String INVALID_CODE = "验证码错误或已过期";
    public static final String SMS_SEND_TOO_FREQUENT = "验证码发送过于频繁，请稍后再试";
    public static final String SMS_SEND_LIMIT = "验证码发送次数过多，请稍后再试";
    /** 第五轮路A：全局/IP 短信配额超限（与单号限流文案区分，客户端可提示明日再试）。 */
    public static final String SMS_QUOTA_EXCEEDED = "短信发送配额已达上限，请稍后再试";
    public static final String INVALID_CREDENTIALS = "密码错误";
    public static final String CREDENTIAL_NOT_SET = "该账号未设置密码，请使用验证码或联系管理员";
    /** 首登强制改密：临时密码会话在改密前仅能访问改密端点（登录/登出等在 /auth/** 免登录区）。 */
    public static final String PASSWORD_CHANGE_REQUIRED = "首次登录须先修改密码";
    public static final String WX_NOT_BOUND = "微信未绑定账号，请先使用手机号登录后再绑定";
    public static final String USER_NOT_VERIFIED = "请先完成实名认证";
    public static final String IDENTITY_VERIFY_FAILED = "实名信息核验未通过";
    public static final String IDENTITY_VERIFY_UNAVAILABLE = "实名核验服务暂不可用";
    /** vendor checkresult=3「库无」：户籍迁移未更新/现役军人/新证未入库存等（2026-10-20 二要素接入）。 */
    public static final String IDENTITY_VERIFY_NO_RECORD =
            "未查询到证件信息：若近期迁移过户口或补办身份证，请稍后再试，或到派出所核实";
    /** vendor checkresult=110：同一身份证号一天内最多核验 10 次。 */
    public static final String IDENTITY_VERIFY_RATE_LIMITED = "该证件今日核验次数已达上限，请明日再试";
    public static final String OPERATOR_REQUIRED = "需要运营账号权限";
    public static final String PERMISSION_DENIED = "无权限执行此操作";
    public static final String CONSUMER_CANNOT_USE_ADMIN = "当前账号为消费者，请使用运营账号登录后台";
    public static final String ACCESS_DENIED = "无权访问该资源";

    // 用户/账户
    public static final String USER_NOT_FOUND = "用户不存在";
    public static final String ACCOUNT_NOT_FOUND = "账户不存在";
    public static final String BALANCE_TOO_LOW = "余额不足，请先充值（至少保留 5 元）";
    public static final String BALANCE_NEGATIVE = "余额不能为负数";
    public static final String BALANCE_TOO_LARGE = "余额超出允许范围";
    public static final String CANNOT_ADJUST_OPERATOR_BALANCE = "不能调整运营账号余额";

    // 设备/会话
    public static final String DEVICE_NOT_FOUND = "设备不存在，请检查设备编号";
    public static final String DEVICE_BUSY = "设备使用中，请稍后再试";
    /** 补货开门时已有未结束会话（含购物/补货） */
    public static final String RESTOCK_DOOR_SESSION_BUSY = "柜机有未结束的开门会话，请先关门或等待结束后再开";
    public static final String DEVICE_OFFLINE = "设备离线，暂不可开门";
    /** 第五轮路A：全局停售拒绝文案，带稳定错误码前缀供客户端识别（503）。 */
    public static final String SALES_GLOBAL_STOPPED = "SALES_GLOBAL_STOP: 平台暂停销售，暂时无法开门购物";
    public static final String MERCHANT_NOT_ACTIVE = "所属商户未启用，暂不可开门购物";
    public static final String REPLENISHMENT_IN_PROGRESS = "设备补货中，暂不能购物或结算";
    public static final String REPLENISHMENT_TASK_NOT_FOUND = "补货任务不存在";
    public static final String REPLENISHMENT_TASK_MISMATCH = "补货任务与设备不匹配";
    public static final String REPLENISHMENT_TASK_FINISHED = "补货任务已结束";
    public static final String REPLENISHMENT_TASK_ASSIGNEE = "仅任务负责人可执行此补货操作";
    public static final String REPLENISHMENT_CHECK_IN_REQUIRED = "请先到店签到后再补货开门";
    public static final String REPLENISHMENT_COMPLETE_CHECK_IN_REQUIRED = "请先到店签到后再完成补货上架";
    /** 商户端完成任务前须至少上传一张现场凭证（可由系统参数关闭） */
    public static final String REPLENISHMENT_COMPLETE_EVIDENCE_REQUIRED = "请先上传现场凭证照片后再完成补货";
    /** 商户端完成任务前须通过本任务下发过补货开门 */
    public static final String REPLENISHMENT_COMPLETE_DOOR_REQUIRED = "请先补货开门后再完成上架";
    public static final String REPLENISHMENT_OUTBOUND_NOT_IN_TRANSIT =
            "该出库单还没有领货出库，请先在仓库页完成领货出库后再确认上架";
    /** 扫码/手输柜机不在当前账号管辖范围 */
    public static final String REPLENISHMENT_DEVICE_OUT_OF_SCOPE = "柜机不在您的管辖范围，无法操作";
    public static final String REPLENISHMENT_TASK_ALREADY_COMPLETED = "补货任务已完成，无需重复操作";
    public static final String REPLENISHMENT_NO_GAP = "当前无补货缺口";
    public static final String REPLENISHMENT_ROUTE_NOT_FOUND = "补货路线不存在";
    /**
     * 已有已应用（上架/下架）明细的任务不可取消：库存真值已动，取消回滚会造假账。
     * 未上架（含已签收未上柜）可取消并回仓；已上架商品后续处理走报损或柜机盘点。
     */
    public static final String REPLENISHMENT_CANCEL_NOT_EMPTY =
            "任务已有上架记录，不能取消；已上架商品如需处理请走报损或柜机盘点";
    public static final String REPLENISHMENT_ROUTE_CANCEL_BLOCKED =
            "路线下仍有不可取消的任务（已有上架记录），已上架商品请走报损或柜机盘点处理后再取消路线";
    /** 无任务行且出库无明细时禁止签到，避免空任务签到后冻柜又无法 cancel-empty */
    public static final String REPLENISHMENT_CHECK_IN_NO_LINES =
            "任务暂无可履约明细，请先在仓库页领货出库或录入上架清单后再签到";
    public static final String WAREHOUSE_OUTBOUND_CANCEL_BLOCKED =
            "出库单已有上柜/部分上柜记录，不能整单作废回仓";
    public static final String REPLENISHMENT_WAREHOUSE_STOCK_INSUFFICIENT = "仓库可用库存不足，未生成出库明细";
    public static final String REPLENISHMENT_HOME_WAREHOUSE_REQUIRED = "请先给柜机指定所属仓库，不能从无主默认仓出库";
    public static final String REPLENISHMENT_HOME_WAREHOUSE_MIXED = "同一路线的柜机必须归属同一仓库";
    public static final String REPLENISHMENT_WAREHOUSE_UNMANAGED = "该仓库未指定负责人，不能作为日常出库仓";
    /** 补货员侧采购：当前账号不是任何 ACTIVE 分仓负责人 */
    public static final String SATELLITE_WAREHOUSE_REQUIRED = "没有已指定您为负责人的分仓，请先在仓库概览绑定后再采购入库";
    public static final String SATELLITE_WAREHOUSE_MISMATCH = "只能向本人负责的分仓采购";
    /** %1$d=实际距离米；%2$d=系统允许上限米（replenishment.check_in.max_distance_m） */
    public static final String REPLENISHMENT_CHECK_IN_TOO_FAR =
            "签到位置距柜机约 %d 米，超出 %d 米范围，请到柜前再签到";
    /** 柜机已配置坐标且 require_location=true 时，签到必须带经纬度 */
    public static final String REPLENISHMENT_CHECK_IN_LOCATION_REQUIRED =
            "请开启定位后到柜前签到（本柜已配置坐标，不可跳过定位）";
    /**
     * 无坐标拒签：柜机自己没有点位坐标时，签到**不能**默默跳过围栏。
     * 旧逻辑在 deviceHasCoords=false 时直接放行，等价于「建柜时漏填坐标 ⇒ 该柜永久免定位」。
     */
    public static final String REPLENISHMENT_CHECK_IN_DEVICE_LOCATION_MISSING =
            "本柜尚未录入点位坐标，无法校验签到位置，请先在运营后台补录柜机经纬度";
    public static final String REPLENISHMENT_SLOT_CAPACITY =
            "货道 %s 容量不足（上限 %d，已有 %d，本次再补 %d），请调低数量或换货道";
    public static final String SLOT_QTY_OVER_CAPACITY =
            "货道 %s 不能超过容量上限 %d（当前 %d）";
    public static final String DEVICE_MISMATCH = "设备与会话不匹配";
    /**
     * 坐标必填：柜机「绑定商户即部署」，部署前必须完成点位建档。
     * 竞品（无人零售）都把「标点位」（在地图上标记每个点位坐标）作为补货路线优化的第一步，
     * 坐标属于点位主数据而非可选备注。
     */
    public static final String DEVICE_LOCATION_REQUIRED =
            "请填写点位经纬度：柜机绑定商户前必须完成点位建档，否则补货签到无法做地理围栏";
    /** 坐标范围非法（纬度 -90~90，经度 -180~180） */
    public static final String DEVICE_LOCATION_INVALID =
            "点位经纬度超出合法范围（纬度 -90~90，经度 -180~180）";
    public static final String SESSION_NOT_FOUND = "购物会话不存在";
    public static final String SESSION_FINISHED = "会话已结束，无法取消";
    public static final String SESSION_STATE_INVALID = "当前会话状态不允许此操作";

    // 风控
    public static final String USER_BLACKLISTED = "账号受限，请联系客服";
    public static final String TOO_MANY_OPENS = "开门过于频繁，请稍后再试";
    public static final String TOO_MANY_COUPON_CLAIMS = "领券过于频繁，请稍后再试";
    public static final String TOO_MANY_ORDER_PAYS = "支付请求过于频繁，请稍后再试";
    public static final String TOO_MANY_SESSION_CREATES = "开柜请求过于频繁，请稍后再试";
    public static final String TOO_MANY_FAULT_REPORTS = "报修过于频繁，请稍后再试";

    // 订单/支付/争议
    public static final String ORDER_NOT_FOUND = "订单不存在";
    public static final String ORDER_ACCESS_DENIED = "无权查看该订单";
    public static final String ORDER_NOT_PENDING = "订单状态不是待支付";
    public static final String ORDER_ALREADY_PAID = "订单已支付";
    public static final String ORDER_NOT_PAID = "订单未支付，无法退款";
    public static final String INSUFFICIENT_BALANCE = "余额不足";
    /**
     * 结算页显式选择的支付方式未就绪（未签约支付分 / 无有效支付宝协议 / 环境不支持该渠道）。
     * <p>刻意**不降级**成别的渠道：用户选了免密却被扣余额，比直接报错更糟。
     */
    public static final String PAY_CHANNEL_NOT_READY = "所选支付方式当前不可用，请重新选择或先完成开通";
    public static final String INSUFFICIENT_REFUND = "余额不足，无法退款";
    public static final String WECHAT_PAY_NOT_CONFIGURED = "微信支付未配置";
    public static final String ALIPAY_PAY_NOT_CONFIGURED = "支付宝未配置";
    /** 小程序内支付需要**小程序应用**的 app_id（与网页应用不是同一个），未配即不可用。 */
    public static final String ALIPAY_MINI_NOT_CONFIGURED =
            "支付宝小程序支付未配置（需小程序应用 appId 与「小程序支付」产品签约）";
    /** alipay.trade.create 必须带 buyer_id ⇒ 必须先走过支付宝授权登录。 */
    public static final String ALIPAY_BUYER_NOT_BOUND = "请先在支付宝内授权登录后再支付";
    public static final String WX_OPENID_NOT_BOUND = "请先绑定微信后再支付";
    public static final String TICKET_NOT_FOUND = "争议工单不存在";
    public static final String TICKET_ALREADY_RESOLVED = "工单已处理";
    public static final String DISPUTE_ALREADY_EXISTS = "该会话已有申诉工单";
    /** 已结案 / 已关闭后消费者再次申诉。 */
    public static final String DISPUTE_APPEAL_CLOSED = "本单已结案，不可再申诉";
    public static final String DISPUTE_ITEMS_REQUIRED = "请至少选择一件商品";
    public static final String DISPUTE_RESOLUTION_TYPE_REQUIRED = "请指定结案方式（KEEP/WAIVE/CONFIRM/ADJUST）";
    /**
     * R20 P2-3：非消费者会话（补货/运维远程/盘点）不得进入争议与结算扣款链。
     * 这些会话是商户自己人开的门，柜里的货不是「卖出去的」，确认改单扣的是补货员余额。
     */
    public static final String NON_CONSUMER_SESSION_NOT_SETTLEABLE =
            "该会话是补货/运维/盘点开门，不是消费者购物会话，不能建单扣款或发起消费申诉";
    public static final String ORDER_ALREADY_REFUNDED = "订单已退款";

    // 商品/运营
    public static final String SKU_NOT_FOUND = "商品不存在";
    public static final String SKU_EXISTS = "SKU ID 已存在";
    public static final String SKU_ID_NUMERIC = "SKU ID 须为纯数字";
    public static final String SKU_BARCODE_EXISTS = "条码已存在，请勿重复录入";
    public static final String SKU_NAME_EXISTS = "同一名称+规格已存在，请勿重复录入";
    public static final String DEVICE_EXISTS = "设备编号已存在";
    public static final String ROLE_NOT_FOUND = "角色不存在";
    public static final String NOT_OPERATOR_ACCOUNT = "不是运营账号";
    public static final String CANNOT_MODIFY_ADMIN_ROLE = "不能修改管理员角色权限";
    public static final String CANNOT_ASSIGN_ADMIN_ROLE = "仅超级管理员可授予「超级管理员」角色";
    public static final String ACCOUNT_DISABLED = "账号已停用";
    public static final String PHONE_ALREADY_EXISTS = "该手机号已注册";
    public static final String CANNOT_DISABLE_SELF = "不能停用当前登录账号";
    public static final String CANNOT_RESET_OWN_PASSWORD = "不能重置当前登录账号的密码，请使用个人中心修改";
    public static final String DEVICE_IDS_REQUIRED = "请指定设备列表";
    public static final String BIND_OPENID_DISABLED = "生产环境不允许绑定微信 OpenID";
    public static final String WECHAT_MINIAPP_NOT_CONFIGURED = "微信小程序未配置";
    public static final String WECHAT_WEB_NOT_CONFIGURED = "微信公众号网页授权未配置";
    public static final String CSRF_HEADER_REQUIRED = "请求缺少安全校验头，请刷新页面重试";
    public static final String RECONCILIATION_NOT_FOUND = "对账记录不存在";
    public static final String MISSING_OUT_TRADE_NO = "缺少商户订单号";
    public static final String UNSUPPORTED_CHANNEL = "不支持的支付渠道";
    public static final String INVALID_WECHAT_NOTIFY = "微信支付回调签名校验失败";
    public static final String WECHAT_NOTIFY_EXPIRED = "微信支付回调已过期";
    public static final String WECHAT_NOTIFY_REPLAY = "微信支付回调重复提交";
    public static final String ALIPAY_NOTIFY_REPLAY = "支付宝回调重复提交";
    public static final String INVALID_ALIPAY_NOTIFY = "支付宝回调签名校验失败";

    // 通用
    public static final String INTERNAL_ERROR = "系统繁忙，请稍后重试";
    public static final String INVALID_REQUEST = "请求参数无效";
    /** 乐观锁 / 并发写冲突（HTTP 409）。 */
    public static final String OPTIMISTIC_LOCK_CONFLICT = "他人已修改，请刷新";
    public static final String EXPECTED_VERSION_REQUIRED = "请提供版本号后重试";

    private static final Pattern BALANCE_MIN_PATTERN = Pattern.compile(
            "balance below minimum (\\d+) cents", Pattern.CASE_INSENSITIVE);
    private static final Pattern BLACKLIST_PATTERN = Pattern.compile(
            "user blacklisted:\\s*(.+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern TRANSITION_PATTERN = Pattern.compile(
            "cannot transition from (\\w+) to (\\w+)", Pattern.CASE_INSENSITIVE);

    private static final Map<String, String> EXACT_TRANSLATIONS = Map.ofEntries(
            Map.entry("missing token", MISSING_TOKEN),
            Map.entry("invalid token", INVALID_TOKEN),
            Map.entry("invalid phone", INVALID_PHONE),
            Map.entry("invalid code", INVALID_CODE),
            Map.entry("invalid userid", INVALID_REQUEST),
            Map.entry("user not found", USER_NOT_FOUND),
            Map.entry("user not verified", USER_NOT_VERIFIED),
            Map.entry("account not found", ACCOUNT_NOT_FOUND),
            Map.entry("access denied", ACCESS_DENIED),
            Map.entry("operator permission required", OPERATOR_REQUIRED),
            Map.entry("permission denied", PERMISSION_DENIED),
            Map.entry("device not found", DEVICE_NOT_FOUND),
            Map.entry("task not found", REPLENISHMENT_TASK_NOT_FOUND),
            Map.entry("task already completed", REPLENISHMENT_TASK_ALREADY_COMPLETED),
            Map.entry("device has active session", DEVICE_BUSY),
            Map.entry("device mismatch", DEVICE_MISMATCH),
            Map.entry("session not found", SESSION_NOT_FOUND),
            Map.entry("session already finished", SESSION_FINISHED),
            Map.entry("order not found", ORDER_NOT_FOUND),
            Map.entry("order access denied", ORDER_ACCESS_DENIED),
            Map.entry("order not pending", ORDER_NOT_PENDING),
            Map.entry("order already paid", ORDER_ALREADY_PAID),
            Map.entry("order not paid", ORDER_NOT_PAID),
            Map.entry("insufficient balance", INSUFFICIENT_BALANCE),
            Map.entry("insufficient balance for refund", INSUFFICIENT_REFUND),
            Map.entry("insufficient balance.", INSUFFICIENT_BALANCE),
            Map.entry("wechat pay not configured", WECHAT_PAY_NOT_CONFIGURED),
            Map.entry("wx openid not bound", WX_OPENID_NOT_BOUND),
            Map.entry("ticket not found", TICKET_NOT_FOUND),
            Map.entry("ticket already resolved", TICKET_ALREADY_RESOLVED),
            Map.entry("sku not found", SKU_NOT_FOUND),
            Map.entry("sku already exists", SKU_EXISTS),
            Map.entry("device already exists", DEVICE_EXISTS),
            Map.entry("role not found", ROLE_NOT_FOUND),
            Map.entry("not an operator account", NOT_OPERATOR_ACCOUNT),
            Map.entry("cannot modify admin role permissions", CANNOT_MODIFY_ADMIN_ROLE),
            Map.entry("deviceids required", DEVICE_IDS_REQUIRED),
            Map.entry("bind-openid disabled in production", BIND_OPENID_DISABLED),
            Map.entry("wechat miniapp not configured", WECHAT_MINIAPP_NOT_CONFIGURED),
            Map.entry("reconciliation not found", RECONCILIATION_NOT_FOUND),
            Map.entry("missing out_trade_no", MISSING_OUT_TRADE_NO),
            Map.entry("balance cannot be negative", BALANCE_NEGATIVE),
            Map.entry("balance too large", BALANCE_TOO_LARGE),
            Map.entry("cannot adjust operator balance", CANNOT_ADJUST_OPERATOR_BALANCE),
            Map.entry("internal error", INTERNAL_ERROR),
            Map.entry("too many door open attempts, please try later", TOO_MANY_OPENS));

    /** 将 Bean Validation 字段错误格式化为用户可读中文（避免 phoneNumber: 不能为空）。 */
    public static String formatValidationFieldError(String field, String defaultMessage) {
        String label = validationFieldLabel(field);
        if (defaultMessage != null) {
            String trimmed = defaultMessage.trim();
            if (containsCjk(trimmed) && !isGenericValidationMessage(trimmed)
                    && (field == null || !trimmed.contains(field))) {
                return trimmed;
            }
        }
        if (defaultMessage == null || defaultMessage.isBlank() || isGenericValidationMessage(defaultMessage.trim())) {
            return label + "不能为空";
        }
        String trimmed = defaultMessage.trim();
        // 🔴 2026-10-23 实证（生产）：@Min/@Max 在英文 locale 下的默认消息（如 "must be greater
        // than or equal to 100"）不含 CJK，曾落入末尾兜底被误报成「xxx不能为空」——用户输 0.1 元
        // 退余额（低于 @Min(100)）看到的是「amountCents不能为空」，完全误导。范围类约束先行翻译。
        java.util.regex.Matcher min = RANGE_MIN_PATTERN.matcher(trimmed);
        if (min.matches()) {
            return label + "不能低于" + min.group(1);
        }
        java.util.regex.Matcher max = RANGE_MAX_PATTERN.matcher(trimmed);
        if (max.matches()) {
            return label + "不能高于" + max.group(1);
        }
        // MA-126：@Positive 默认消息（must be greater than 0，无 "or equal to"）此前不匹配上面
        // 两个 Pattern，落兜底被误报成「xxx不能为空」——R17 活栈实测提现 amountCents=0/-500 即此。
        if ("must be greater than 0".equals(trimmed)) {
            return label + "必须大于0";
        }
        if (trimmed.startsWith(label)) {
            return trimmed;
        }
        if (containsCjk(trimmed)) {
            return label + trimmed;
        }
        return label + "不能为空";
    }

    /** 英文 locale 下 @Min 的默认消息（Hibernate Validator：must be greater than or equal to {value}）。 */
    private static final java.util.regex.Pattern RANGE_MIN_PATTERN =
            java.util.regex.Pattern.compile("must be greater than or equal to (-?[\\d,.]+)");
    /** 英文 locale 下 @Max 的默认消息（Hibernate Validator：must be less than or equal to {value}）。 */
    private static final java.util.regex.Pattern RANGE_MAX_PATTERN =
            java.util.regex.Pattern.compile("must be less than or equal to (-?[\\d,.]+)");

    private static boolean isGenericValidationMessage(String message) {
        if (message == null || message.isBlank()) {
            return true;
        }
        String msg = message.trim();
        return "不能为空".equals(msg)
                || "不能为null".equalsIgnoreCase(msg)
                || "must not be blank".equalsIgnoreCase(msg)
                || "must not be empty".equalsIgnoreCase(msg);
    }

    private static String validationFieldLabel(String field) {
        if (field == null || field.isBlank()) {
            return "参数";
        }
        return switch (field) {
            case "phoneNumber" -> "手机号";
            case "password" -> "密码";
            case "code" -> "验证码";
            case "deviceId" -> "设备编号";
            case "sessionId" -> "会话编号";
            case "skuId" -> "商品编号";
            case "reason" -> "原因";
            default -> field;
        };
    }

    /** 内部诊断报文特征（小写比对）：MyBatis/SQL/堆栈/内部服务名不得回落客户端（W-9）。 */
    private static final java.util.List<String> INTERNAL_DETAIL_MARKERS = java.util.List.of(
            "### the error may", "### sql:", "### cause:", "sql state [", "nested exception",
            "org.springframework", "java.sql", "mapper.java", "cause: ", "stacktrace",
            "duplicate key", "violates unique constraint", "violates check constraint",
            "device-service", "trade-service", "jiangyi-gateway", "com.aicabinet",
            "java.lang.", "nullpointerexception");

    /**
     * 把任意异常报文收敛成可回给客户端的文案（第18轮）：内部诊断（SQL/约束名/堆栈特征）
     * 一律换成 fallback，业务话术经 {@link #translate(String)} 后原样保留。
     * 批量接口逐项失败、4xx 包装等绕过 GlobalExceptionHandler 净化的出口统一走这里。
     */
    public static String sanitizeForClient(String raw, String fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String lower = raw.toLowerCase(Locale.ROOT);
        if (INTERNAL_DETAIL_MARKERS.stream().anyMatch(lower::contains)) {
            return fallback;
        }
        return translate(raw);
    }

    /** 将英文或混合消息转为用户可读中文；已是中文则原样返回。 */
    public static String translate(String raw) {
        if (raw == null || raw.isBlank()) {
            return INTERNAL_ERROR;
        }
        if (containsCjk(raw)) {
            return raw.trim();
        }
        String msg = raw.trim();
        String lower = msg.toLowerCase(Locale.ROOT);

        String exact = EXACT_TRANSLATIONS.get(lower);
        if (exact != null) {
            return exact;
        }
        return translatePattern(msg, lower);
    }

    private static String translatePattern(String msg, String lower) {
        String byPrefix = translateByPrefix(lower);
        if (byPrefix != null) {
            return byPrefix;
        }
        String byRegex = translateByRegex(msg);
        if (byRegex != null) {
            return byRegex;
        }
        if (lower.contains("balance") && lower.contains("insufficient")) {
            return INSUFFICIENT_BALANCE;
        }
        if (lower.contains("unauthorized") || lower.contains("forbidden")) {
            return ACCESS_DENIED;
        }
        if (lower.contains("not found")) {
            return "资源不存在";
        }
        return msg;
    }

    private static String translateByPrefix(String lower) {
        if (lower.startsWith("unsupported channel:")) {
            return UNSUPPORTED_CHANNEL;
        }
        if (lower.startsWith("invalid wechat notify signature")) {
            return INVALID_WECHAT_NOTIFY;
        }
        if (lower.startsWith("invalid permissionid:") || lower.startsWith("invalid roleid:")) {
            return INVALID_REQUEST;
        }
        if (lower.startsWith("sku not found:")) {
            return SKU_NOT_FOUND;
        }
        if (lower.startsWith("unknown device:")) {
            return DEVICE_NOT_FOUND;
        }
        if (lower.startsWith("check-in too far from device")) {
            var m = Pattern.compile("(\\d{1,6})\\s{0,4}m").matcher(lower);
            int distM = m.find() ? Integer.parseInt(m.group(1)) : 500;
            return String.format(REPLENISHMENT_CHECK_IN_TOO_FAR, distM, 500);
        }
        if (lower.startsWith("permission denied:")) {
            return PERMISSION_DENIED;
        }
        return null;
    }

    private static String translateByRegex(String msg) {
        var blacklist = BLACKLIST_PATTERN.matcher(msg);
        if (blacklist.find()) {
            String reason = blacklist.group(1).trim();
            return USER_BLACKLISTED + (reason.isEmpty() ? "" : "：" + reason);
        }
        if (BALANCE_MIN_PATTERN.matcher(msg).find()) {
            return BALANCE_TOO_LOW;
        }
        if (TRANSITION_PATTERN.matcher(msg).find()) {
            return SESSION_STATE_INVALID;
        }
        return null;
    }

    private static boolean containsCjk(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (Character.UnicodeScript.of(s.charAt(i)) == Character.UnicodeScript.HAN) {
                return true;
            }
        }
        return false;
    }
}
