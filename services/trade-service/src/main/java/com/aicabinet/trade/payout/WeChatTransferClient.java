package com.aicabinet.trade.payout;

import com.aicabinet.trade.config.WeChatPayProperties;
import com.aicabinet.trade.config.WeChatTransferProperties;
import com.aicabinet.trade.payment.WeChatPayV3Client;
import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 微信「商家转账」API 客户端（MA-407，用户授权免确认模式）。
 *
 * <p>三个动作：① {@link #requestAuthorization} 发起免确认授权（返回 package_info 供小程序拉起）；
 * ② {@link #transfer} 授权后转账（state=SUCCESS 为终态）；③ {@link #queryByOutBillNo} 查单兜底。
 *
 * <p>🔴 <b>幂等纪律</b>（官方 4014399371）：HTTP 非 200 / 未知错误码时，<b>绝不能换商户单号重试</b>——
 * 必须原 out_bill_no 原参数重试或先查单确认失败，否则重复出款。故本类把「结果不确定」统一抛
 * {@link PayoutChannel.PayoutPendingException}，由上层保持 PAYING 转人工/查单推进，绝不返回 success。
 *
 * <p>🔴 <b>敏感字段纪律</b>：B5/生产提现额 < ¥2000，不传 user_name（官方文档：≥2000 才强制姓名校验），
 * 因此无需微信公钥加密敏感字段；一旦将来要传姓名，必须补 Wechatpay-Serial 头 + RSA/OAEP 加密，
 * 否则接口会拒。本类 fail-closed：金额 ≥2000 且姓名缺失时直接拒绝，不静默少传。
 */
@Component
public class WeChatTransferClient {

    private static final Logger log = LoggerFactory.getLogger(WeChatTransferClient.class);

    /** 授权申请：待用户确认（一次性，24h 内有效）。 */
    public static final String AUTH_WAIT = "WAIT_USER_CONFIRM";
    /** 授权生效：长期有效，可反复转账。 */
    public static final String AUTH_EFFECTIVE = "TAKING_EFFECT";

    private final WeChatPayV3Client v3;
    private final WeChatPayProperties payProperties;
    private final WeChatTransferProperties properties;

    public WeChatTransferClient(WeChatPayV3Client v3, WeChatPayProperties payProperties,
                                WeChatTransferProperties properties) {
        this.v3 = v3;
        this.payProperties = payProperties;
        this.properties = properties;
    }

    public boolean isConfigured() {
        return properties.enabled() && payProperties.isConfigured();
    }

    /** 发起免确认收款授权。返回 package_info（供小程序 JSAPI 拉起授权页）。 */
    public AuthorizationRequest requestAuthorization(String openid, String displayName,
                                                      String outAuthorizationNo) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("out_authorization_no", outAuthorizationNo);
        body.put("appid", payProperties.appId());
        body.put("openid", openid);
        body.put("transfer_scene_id", properties.sceneId());
        body.put("user_display_name", displayName);
        if (properties.userRecvPerception() != null && !properties.userRecvPerception().isBlank()) {
            body.put("user_recv_perception", properties.userRecvPerception().trim());
        }
        // 🔴 官方 4015901167：authorization_notify_url 是**必填**（公网 HTTPS、不能带 query）。
        // 之前按「选填」处理 ⇒ 微信直接 400 PARAM_ERROR，且错误码被 post() 吞掉，现场只看到
        // 「POST ... failed」。这里 fail-closed 并说清缺哪个配置，别让运维去猜。
        String notifyUrl = properties.authorizationNotifyUrl();
        if (notifyUrl == null || notifyUrl.isBlank()) {
            throw new IllegalStateException(
                    "微信免确认收款授权缺少回调地址：请配置 aicabinet.wechat-transfer.authorization-notify-url"
                            + "（环境变量 WECHAT_PAYOUT_AUTH_NOTIFY_URL，必须是公网 HTTPS 且不带参数）");
        }
        body.put("authorization_notify_url", notifyUrl.trim());
        log.info("wechat transfer authorization request outAuthorizationNo={}", outAuthorizationNo);
        // 🔴 必须走 postWithStatus：`post` 把 4xx/5xx 吞成 IllegalStateException，微信错误码
        // （如 4015901167 商户未开通免确认、4012711988 appid 未开通商家转账）全部丢失——
        // 2026-11-23 B5 首跑实测只能看到「POST ... failed」一句，无法定位，线上同样不可接受。
        WeChatPayV3Client.HttpResult result =
                v3.postWithStatus("/v3/fund-app/mch-transfer/user-confirm-authorization", body);
        if (!result.is2xx()) {
            log.warn("wechat transfer authorization failed: outAuthorizationNo={}, status={}, code={}, message={}",
                    outAuthorizationNo, result.status(), result.code(), result.message());
            throw new AuthorizationRejected(result.status(), result.code(), result.message());
        }
        JsonNode resp = result.body();
        String state = resp.path("state").asText(null);
        String packageInfo = resp.path("package_info").asText(null);
        return new AuthorizationRequest(outAuthorizationNo, state, packageInfo, resp.toString());
    }

    /** 授权申请被微信拒绝（商户未开通产品 / appid 未绑定 / 参数不合规）。错误码必须原样上抛，否则无法排障。 */
    public static class AuthorizationRejected extends RuntimeException {
        private final int status;
        private final String code;

        public AuthorizationRejected(int status, String code, String message) {
            super("微信免确认授权申请被拒（HTTP " + status + "，code="
                    + (code == null ? "unknown" : code) + "，"
                    + (message == null ? "" : message) + "）");
            this.status = status;
            this.code = code;
        }

        public int status() {
            return status;
        }

        public String code() {
            return code;
        }
    }

    public record AuthorizationRequest(String outAuthorizationNo, String state,
                                        String packageInfo, String rawResponse) {
        public boolean isWaitingUserConfirm() {
            return AUTH_WAIT.equals(state);
        }
    }

    public static final String AUTH_CLOSED = "CLOSED";
    /** 本地合成态：微信侧查无此授权单（从未发起或记录已过期清理），非渠道原值。 */
    public static final String AUTH_NOT_FOUND = "NOT_FOUND";

    public record AuthorizationStatus(String outAuthorizationNo, String state, String closeReason) {}

    /**
     * W-7：商户单号查询授权结果（官方 4014399423，
     * GET /v3/fund-app/mch-transfer/user-confirm-authorization/out-authorization-no/{no}）。
     * state：WAIT_USER_CONFIRM / TAKING_EFFECT / CLOSED；查无单据返回 NOT_FOUND，
     * 其它失败抛 AuthorizationRejected 带错误码，不伪装未开通。
     */
    public AuthorizationStatus queryAuthorization(String outAuthorizationNo) {
        String path = "/v3/fund-app/mch-transfer/user-confirm-authorization/out-authorization-no/"
                + outAuthorizationNo;
        WeChatPayV3Client.HttpResult result;
        try {
            result = v3.getWithStatus(path);
        } catch (RuntimeException e) {
            // 网络/签名异常不是状态证据：统一成带码失败，上层明示查询失败不假报。
            throw new AuthorizationRejected(0, "CHANNEL_UNREACHABLE", e.getMessage());
        }
        if (result.is2xx()) {
            AuthorizationStatus status = toAuthorizationStatus(outAuthorizationNo, result.body());
            // W-7 fail-closed：2xx 但 state 缺失/未知不是「未开通」证据，抛错让上层
            // 明示查询失败，不得把空状态透传给前端猜（猜成已关闭/已开通都假报）。
            if (!isKnownAuthState(status.state())) {
                log.warn("wechat transfer authorization query unknown state={} outAuthorizationNo={}",
                        status.state(), outAuthorizationNo);
                throw new AuthorizationRejected(result.status(), "UNKNOWN_STATE",
                        "授权状态未知：" + status.state());
            }
            return status;
        }
        if (result.status() == 404 || "NOT_FOUND".equals(result.code())) {
            return new AuthorizationStatus(outAuthorizationNo, AUTH_NOT_FOUND, null);
        }
        log.warn("wechat transfer authorization query failed: outAuthorizationNo={}, status={}, code={}",
                outAuthorizationNo, result.status(), result.code());
        throw new AuthorizationRejected(result.status(), result.code(), result.message());
    }

    /**
     * W-7：解除免确认收款授权（POST .../out-authorization-no/{no}/close，无请求体参数，
     * 单号在路径）。返回解除后的授权状态；失败抛 AuthorizationRejected，不假报已解约。
     */
    public AuthorizationStatus closeAuthorization(String outAuthorizationNo) {
        String path = "/v3/fund-app/mch-transfer/user-confirm-authorization/out-authorization-no/"
                + outAuthorizationNo + "/close";
        WeChatPayV3Client.HttpResult result;
        try {
            result = v3.postWithStatus(path, Map.of());
        } catch (RuntimeException e) {
            // 应答丢失时渠道可能已解除：回查确认 CLOSED 才报已解约，否则明确未确认。
            AuthorizationStatus current = queryQuietly(outAuthorizationNo);
            if (current != null && isClosedState(current.state())) {
                return current;
            }
            throw new AuthorizationRejected(0, "CHANNEL_UNREACHABLE", e.getMessage());
        }
        if (!result.is2xx()) {
            // W-7 幂等：重复解约/授权本就不存在时渠道可能报错——回查确认已是
            // CLOSED/NOT_FOUND 才按已解约返回；回查仍生效或查不清，一律抛原错不假报。
            AuthorizationStatus current = queryQuietly(outAuthorizationNo);
            if (current != null && isClosedState(current.state())) {
                log.info("wechat transfer authorization close idempotent: outAuthorizationNo={} state={}",
                        outAuthorizationNo, current.state());
                return current;
            }
            log.warn("wechat transfer authorization close failed: outAuthorizationNo={}, status={}, code={}",
                    outAuthorizationNo, result.status(), result.code());
            throw new AuthorizationRejected(result.status(), result.code(), result.message());
        }
        AuthorizationStatus status = toAuthorizationStatus(outAuthorizationNo, result.body());
        // 应答缺 state 时不编造 CLOSED：回查一次以渠道状态为准。
        if (status.state() == null || status.state().isBlank()) {
            status = queryAuthorization(outAuthorizationNo);
        }
        // W-7 fail-closed：close 应答/回查不是 CLOSED（或查无授权）就不是已解约，
        // 抛错让上层明示未解除；重试解约走上方幂等回查，不会重复生效。
        if (!isClosedState(status.state())) {
            log.warn("wechat transfer authorization close not confirmed: outAuthorizationNo={} state={}",
                    outAuthorizationNo, status.state());
            throw new AuthorizationRejected(result.status(), "CLOSE_NOT_CONFIRMED",
                    "解除后授权状态仍为 " + status.state());
        }
        return status;
    }

    private AuthorizationStatus queryQuietly(String outAuthorizationNo) {
        try {
            return queryAuthorization(outAuthorizationNo);
        } catch (RuntimeException e) {
            log.warn("wechat transfer authorization requery failed: outAuthorizationNo={} err={}",
                    outAuthorizationNo, e.getMessage());
            return null;
        }
    }

    public static boolean isKnownAuthState(String state) {
        return AUTH_WAIT.equals(state) || AUTH_EFFECTIVE.equals(state) || AUTH_CLOSED.equals(state);
    }

    public static boolean isClosedState(String state) {
        return AUTH_CLOSED.equals(state) || AUTH_NOT_FOUND.equals(state);
    }

    private static AuthorizationStatus toAuthorizationStatus(String outAuthorizationNo, JsonNode resp) {
        if (resp == null) {
            return new AuthorizationStatus(outAuthorizationNo, null, null);
        }
        String closeReason = resp.path("close_info").path("close_reason").asText(null);
        return new AuthorizationStatus(outAuthorizationNo,
                resp.path("state").asText(null), closeReason);
    }

    /**
     * 用户授权后转账。outAuthorizationNo 用商户侧授权单号（与 authorization_id 二选一）。
     *
     * @return 转账应答（state=SUCCESS 为终态）
     */
    public TransferResponse transfer(String outBillNo, String openid, long netCents,
                                     String remark, String outAuthorizationNo) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("appid", payProperties.appId());
        body.put("out_bill_no", outBillNo);
        body.put("transfer_scene_id", properties.sceneId());
        body.put("transfer_amount", netCents);
        body.put("transfer_remark", remark);
        body.put("out_authorization_no", outAuthorizationNo);
        // 佣金报酬场景固定两条报备（官方 4013774590：info_type 固定值，不可重复）
        List<Map<String, String>> reportInfos = new ArrayList<>();
        reportInfos.add(report("岗位类型", properties.reportJobType()));
        reportInfos.add(report("报酬说明", properties.reportRewardNote()));
        body.put("transfer_scene_report_infos", reportInfos);
        if (properties.userRecvPerception() != null && !properties.userRecvPerception().isBlank()) {
            body.put("user_recv_perception", properties.userRecvPerception().trim());
        }
        // 🔴 金额 >= ¥2000 必须传加密姓名；本实现不支持敏感字段加密 ⇒ fail-closed 拒绝
        //    §05#34：闸值取 {@link WeChatPayoutChannel#ENCRYPTED_PAYEE_NAME_REQUIRED_CENTS} 单源，
        //    与渠道单笔额度（SINGLE_LIMIT_CENTS）是两个不同语义，别混用。
        if (netCents >= WeChatPayoutChannel.ENCRYPTED_PAYEE_NAME_REQUIRED_CENTS) {
            throw new PayoutChannel.PayeeIncompatibleException(
                    "微信转账单笔 ≥ ¥2000 需传加密收款人姓名（本通道尚未接入敏感字段加密），拒绝出款");
        }
        log.info("wechat transfer request outBillNo={}, amountCents={}", outBillNo, netCents);
        WeChatPayV3Client.HttpResult result =
                v3.postWithStatus("/v3/fund-app/mch-transfer/transfer-bills/transfer", body);
        if (!result.is2xx()) {
            classifyError("transfer", outBillNo, result.status(), result.code(), result.message());
        }
        return toResponse(result.body());
    }

    /**
     * 🔴 错误码分类（官方 4014399371 / 4012716434）——决定「释放冻结」还是「保持 PAYING 转人工」：
     * <ul>
     *   <li>确定失败（可 rejected）：NOT_ENOUGH / USER_ERROR / ORDER_CLOSED / ALREADY_EXISTS；</li>
     *   <li><b>请求未被受理</b>（同样确定没出款，可 rejected）：NO_AUTH（产品未开通/无权限）、
     *       PARAM_ERROR、SIGN_ERROR。这三类是**我方配置或参数错**，微信在校验阶段就拒了，
     *       不会产生任何单据；若按「结果不确定」处理，单据会永久卡 PAYING 且冻结不释放
     *       （2026-11-23 实测：免确认授权 403 NO_AUTH「产品权限未开通」）；</li>
     *   <li>结果不确定（必须 Pending，原单重试/查单）：429 频率 / 5xx / SYSTEM_ERROR /
     *       INVALID_REQUEST（可能是「单据已存在」等状态类冲突）/ 未知码。</li>
     * </ul>
     * 仍保留官方铁律：<b>非 200 绝不换单号重试</b>，换单会重复出款。
     */
    private void classifyError(String action, String outBillNo, int status, String code, String message) {
        String codeSafe = code == null ? "" : code;
        String msgSafe = message == null ? "" : message;
        log.warn("wechat transfer {} error: outBillNo={}, status={}, code={}, message={}",
                action, outBillNo, status, codeSafe, msgSafe);
        boolean definiteFail = switch (codeSafe) {
            case "NOT_ENOUGH", "USER_ERROR", "ORDER_CLOSED", "ALREADY_EXISTS",
                 "NO_AUTH", "PARAM_ERROR", "SIGN_ERROR" -> true;
            default -> false;
        };
        String detail = "微信转账失败（HTTP " + status + "，code=" + codeSafe + "，" + msgSafe + "）";
        if ("NO_AUTH".equals(codeSafe)) {
            detail = "微信商家转账不可用（" + status + " NO_AUTH " + msgSafe
                    + "）——商户平台「产品中心→商家转账」未开通或权限被处罚，请先开通产品";
        }
        if (definiteFail) {
            throw new DefiniteFailure(detail, codeSafe);
        }
        // 429/5xx/SYSTEM_ERROR/未知码 ⇒ 结果不确定，绝不当失败（会释放冻结造成双重支出）
        throw new PayoutChannel.PayoutPendingException(detail, outBillNo);
    }

    /** 确定的渠道业务失败——由通道层转 PayoutResult.rejected（释放冻结）。 */
    public static class DefiniteFailure extends RuntimeException {
        /** 微信错误码（如 ALREADY_EXISTS）；分类判据要按码分流，不能只靠 message 文本。 */
        private final String code;

        public DefiniteFailure(String message) {
            this(message, null);
        }

        public DefiniteFailure(String message, String code) {
            super(message);
            this.code = code;
        }

        public String code() {
            return code;
        }

        /** 「该单号已存在」——渠道侧**确实有这笔单**，绝不可当「没出款」处理（会释放冻结造成重复出款）。 */
        public boolean alreadyExists() {
            return "ALREADY_EXISTS".equals(code);
        }
    }

    /** 查单兜底（商户单号）。用于回调丢失 / 状态不确定时确认终态。 */
    public TransferResponse queryByOutBillNo(String outBillNo) {
        String path = "/v3/fund-app/mch-transfer/transfer-bills/out-bill-no/" + outBillNo;
        log.debug("wechat transfer query outBillNo={}", outBillNo);
        JsonNode resp = v3.get(path);
        return toResponse(resp);
    }

    /**
     * 用户确认收款模式：创建转账单（官方 4012716434，{@code POST /transfer-bills}）。
     *
     * <p>与免确认的差别：
     * <ul>
     *   <li>收款人用 {@code openid} 定位（免确认用 out_authorization_no）；</li>
     *   <li>成功后<b>资金已被锁定但未到账</b>，返回 {@code WAIT_USER_CONFIRM} + {@code package_info}，
     *       必须由用户在微信里确认才到账（24h 不确认自动关闭退回）；</li>
     *   <li>因此本方法的返回<b>不是终态</b>，调用方必须把「待用户确认」与「已到账」分开表达。</li>
     * </ul>
     *
     * <p>🔴 {@code notify_url} 官方标为选填，但我们**必须**配上：不配就只能靠定时查单收口
     * （用户确认后到账，本地要等下一轮扫描才认账，商户端体验与对账都差一截）。
     * 未配时记 WARN 而不是静默：这是可观测性红线，不是可选项。
     */
    public ConfirmBillResponse createConfirmBill(String outBillNo, String openid, long netCents, String remark) {
        // 🔴 与 transfer() 同一条 fail-closed 闸：金额 >= ¥2000 微信要求加密收款人姓名，
        //    本实现不传姓名字段 ⇒ 一旦渠道单笔限额上调，确认收款通道同样会被微信 PARAM_ERROR 拒。
        //    与类头 javadoc「金额 ≥2000 且姓名缺失直接拒绝」的承诺对齐，别让文档说一套代码做一套。
        //    §05#34：闸值单源在 WeChatPayoutChannel，语义是加密要求而非额度。
        if (netCents >= WeChatPayoutChannel.ENCRYPTED_PAYEE_NAME_REQUIRED_CENTS) {
            throw new PayoutChannel.PayeeIncompatibleException(
                    "微信转账单笔 ≥ ¥2000 需传加密收款人姓名（本通道尚未接入敏感字段加密），拒绝出款");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("appid", payProperties.appId());
        body.put("out_bill_no", outBillNo);
        body.put("transfer_scene_id", properties.sceneId());
        body.put("openid", openid);
        body.put("transfer_amount", netCents);
        body.put("transfer_remark", remark);
        List<Map<String, String>> reportInfos = new ArrayList<>();
        reportInfos.add(report("岗位类型", properties.reportJobType()));
        reportInfos.add(report("报酬说明", properties.reportRewardNote()));
        body.put("transfer_scene_report_infos", reportInfos);
        if (properties.userRecvPerception() != null && !properties.userRecvPerception().isBlank()) {
            body.put("user_recv_perception", properties.userRecvPerception().trim());
        }
        String notifyUrl = properties.transferNotifyUrl();
        if (notifyUrl == null || notifyUrl.isBlank()) {
            log.warn("wechat transfer notify_url 未配置，转账结果只能靠定时查单收口（WECHAT_PAYOUT_TRANSFER_NOTIFY_URL）");
        } else {
            body.put("notify_url", notifyUrl.trim());
        }
        log.info("wechat transfer-bills create outBillNo={}, amountCents={}", outBillNo, netCents);
        WeChatPayV3Client.HttpResult result =
                v3.postWithStatus("/v3/fund-app/mch-transfer/transfer-bills", body);
        if (!result.is2xx()) {
            classifyError("transfer-bills", outBillNo, result.status(), result.code(), result.message());
        }
        JsonNode resp = result.body();
        return new ConfirmBillResponse(resp.path("state").asText(null),
                resp.path("transfer_bill_no").asText(null),
                resp.path("package_info").asText(null),
                resp.toString());
    }

    /** 查单（带 HTTP 语义）：404/NOT_FOUND 代表「该商户单号在微信侧没有单据」。 */
    public QueryOutcome queryOutcome(String outBillNo) {
        String path = "/v3/fund-app/mch-transfer/transfer-bills/out-bill-no/" + outBillNo;
        WeChatPayV3Client.HttpResult result = v3.getWithStatus(path);
        if (result.is2xx()) {
            return new QueryOutcome(true, toResponse(result.body()), null);
        }
        boolean notFound = result.status() == 404
                || "NOT_FOUND".equals(result.code()) || "ORDER_NOT_EXIST".equals(result.code());
        if (notFound) {
            return new QueryOutcome(false, null, "NOT_FOUND");
        }
        log.warn("wechat transfer query failed: outBillNo={}, status={}, code={}, message={}",
                outBillNo, result.status(), result.code(), result.message());
        return new QueryOutcome(false, null, "QUERY_FAILED:" + result.status() + ":" + result.code());
    }

    /** 查单结果：found=false 且 reason=NOT_FOUND ⇒ 渠道侧确定没有这笔单据。 */
    public record QueryOutcome(boolean found, TransferResponse bill, String reason) {
        public boolean billNotFound() {
            return !found && "NOT_FOUND".equals(reason);
        }
    }

    /**
     * 渠道单据状态的<b>唯一真值源</b>（官方 4012716434「发起转账」state 说明，2026-11-24 逐字核对）：
     * <ul>
     *   <li>终态成功：{@code SUCCESS}；</li>
     *   <li>终态失败：{@code FAIL}、{@code CANCELLED}；</li>
     *   <li>非终态（保持 PAYING，<b>绝不释放冻结</b>）：{@code ACCEPTED / PROCESSING / WAIT_USER_CONFIRM /
     *       TRANSFERING / CANCELING}（原文「转账撤销中……需查单确认撤销的转账单据状态（非终态）」），
     *       以及<b>任何未知或缺失</b>的 state。</li>
     * </ul>
     *
     * <p>🔴 MA-409：终态必须用<b>白名单</b>判定。此前「终态失败」这条判据有三份手抄副本
     * （查单应答判失败 / 建单应答判终态 / 回调收口里的字面量），其中两份把 {@code CANCELING} 当终态
     * ⇒ 渠道还在撤销中，本地就已释放冻结。凡要判渠道状态一律走这两个方法，不得再抄字面量。
     */
    public static boolean isSuccessState(String state) {
        return "SUCCESS".equals(state);
    }

    public static boolean isTerminalFailState(String state) {
        return "FAIL".equals(state) || "CANCELLED".equals(state);
    }

    /** 确认模式建单应答（非终态）。 */
    public record ConfirmBillResponse(String state, String transferBillNo, String packageInfo,
                                      String rawResponse) {
        public boolean awaitingUserConfirm() {
            return "WAIT_USER_CONFIRM".equals(state) || "ACCEPTED".equals(state);
        }

        public boolean isSuccess() {
            return isSuccessState(state);
        }

        public boolean isTerminalFail() {
            return isTerminalFailState(state);
        }
    }

    private TransferResponse toResponse(JsonNode resp) {
        String state = resp.path("state").asText(null);
        String billNo = resp.path("transfer_bill_no").asText(null);
        String failReason = resp.path("fail_reason").asText(null);
        Long amountCents = resp.path("transfer_amount").isNumber()
                ? resp.path("transfer_amount").asLong() : null;
        String openid = resp.path("openid").asText(null);
        return new TransferResponse(state, billNo, failReason, resp.toString(), amountCents, openid);
    }

    private Map<String, String> report(String type, String content) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("info_type", type);
        m.put("info_content", content);
        return m;
    }

    /**
     * 转账/查单应答。success=终态成功；pending=非终态（保持 PAYING）；
     * rejected=确定失败（可释放冻结）；failReason 为渠道失败原因。
     *
     * <p>三个谓词互斥且并集为全集：{@link #isSuccess()} 与 {@link #isTerminalFail()} 是白名单，
     * 其余一律 {@link #isPending()} —— 未知/缺失 state 按「结果未定」处理（MA-409）。
     */
    public record TransferResponse(String state, String transferBillNo, String failReason,
                                    String rawResponse, Long transferAmountCents, String openid) {
        /** 兼容构造：建单应答等无金额/收款人场景为 null。 */
        public TransferResponse(String state, String transferBillNo, String failReason,
                                String rawResponse) {
            this(state, transferBillNo, failReason, rawResponse, null, null);
        }
        public boolean isSuccess() {
            return isSuccessState(state);
        }

        /** 渠道终态失败（FAIL / CANCELLED）——<b>只有它</b>才允许上层释放冻结。 */
        public boolean isTerminalFail() {
            return isTerminalFailState(state);
        }

        /** 非终态：既非成功也非终态失败（含 CANCELING 与未知/缺失 state）⇒ 结果未定，保持 PAYING。 */
        public boolean isPending() {
            return !isSuccess() && !isTerminalFail();
        }

        public Optional<String> describeFail() {
            if (isTerminalFail()) {
                return Optional.of("微信转账终态=" + state
                        + (failReason != null ? "，原因=" + failReason : ""));
            }
            return Optional.empty();
        }
    }
}
