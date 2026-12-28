package com.aicabinet.trade.payment;

import com.aicabinet.trade.config.ProfitSharingProperties;
import com.aicabinet.trade.config.WeChatPayProperties;
import com.aicabinet.trade.domain.Merchant;
import com.aicabinet.trade.domain.OrderRevenueSplit;
import com.aicabinet.trade.domain.OrderSplitReturnLeg;
import com.aicabinet.trade.mapper.OrderRevenueSplitMapper;
import com.aicabinet.trade.service.OpsAlertDispatcher;
import com.aicabinet.trade.service.ProfitSharingReturnLegService;
import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.Getter;
import lombok.Setter;

/**
 * 微信分账 API v3 骨架。购物订单当前走余额扣款，默认仅记账本（LEDGER_ONLY）；
 * 运营可在绑定微信支付交易号后手动/自动提交分账。
 */
@Service
@Getter
@Setter
public class WeChatProfitSharingService {
    private static final String WECHAT_SUBMITTED = "WECHAT_SUBMITTED";
    /** 渠道**明确**拒绝/关闭且有 fail_reason 时的终态。P1-5 起只由查单结论写入（提交异常不再直接落到这里）。 */
    private static final String WECHAT_FAILED = "WECHAT_FAILED";
    private static final String LEDGER_ONLY = "LEDGER_ONLY";
    private static final String VOIDED = "VOIDED";


    private static final Logger log = LoggerFactory.getLogger(WeChatProfitSharingService.class);

    private final ProfitSharingProperties profitSharingProperties;
    private final WeChatPayProperties weChatPayProperties;
    private final WeChatPayV3Client weChatPayV3Client;
    private final OrderRevenueSplitMapper splitRepository;
    private final ProfitSharingReturnLegService returnLegService;
    private final ProfitSharingCapPolicy capPolicy;
    private final WeChatProfitSharingService self;
    private final OpsAlertDispatcher opsAlertDispatcher;

    public WeChatProfitSharingService(ProfitSharingProperties profitSharingProperties,
                                      WeChatPayProperties weChatPayProperties,
                                      WeChatPayV3Client weChatPayV3Client,
                                      OrderRevenueSplitMapper splitRepository,
                                      ProfitSharingReturnLegService returnLegService,
                                      ProfitSharingCapPolicy capPolicy,
                                      @Lazy WeChatProfitSharingService self,
                                      OpsAlertDispatcher opsAlertDispatcher) {
        this.profitSharingProperties = profitSharingProperties;
        this.weChatPayProperties = weChatPayProperties;
        this.weChatPayV3Client = weChatPayV3Client;
        this.splitRepository = splitRepository;
        this.returnLegService = returnLegService;
        this.capPolicy = capPolicy;
        this.self = self;
        this.opsAlertDispatcher = opsAlertDispatcher;
    }

    public boolean isApiReady() {
        if (!profitSharingProperties.enabled()) {
            return false;
        }
        return profitSharingProperties.mockEnabled() || weChatPayProperties.isConfigured();
    }

    public boolean isMockMode() {
        return profitSharingProperties.enabled() && profitSharingProperties.mockEnabled();
    }

    /**
     * 提交分账（审计 B2，2026-10-16）：三段式编排，HTTP 调用**不在任何 DB 事务内**执行。
     * <ul>
     *   <li>tx1 {@link #prepareSubmit}：校验 + 短路（LEDGER_ONLY / 已提交 / mock）+ 持久化 out_order_no
     *       （先落库再打微信，崩溃后重试仍复用同一 out_order_no，微信侧按其幂等）；</li>
     *   <li>无事务：HTTP POST /v3/profitsharing/orders；</li>
     *   <li>tx2 {@link #finalizeSubmitted} / {@link #finalizeFailed}：落 WECHAT_SUBMITTED / WECHAT_FAILED。</li>
     * </ul>
     * 对外契约不变（调用方与测试均钉此签名）。跨阶段串行化依赖调用方的订单分账分布式锁
     * （MerchantService.runWithOrderSplitLock）；finalize 以 splitId 重读最新行落状态，
     * 避免跨事务持有过期实体。若 tx2 前进程崩溃：微信已受理但本地仍为旧状态，
     * 重试走同一 out_order_no，微信按其去重——与旧实现（事务提交失败）风险面相同。
     */
    public OrderRevenueSplit submitSplit(OrderRevenueSplit split, Merchant merchant, String wxTransactionId) {
        PreparedSubmission prep = self.prepareSubmit(split, merchant, wxTransactionId);
        if (prep.terminal()) {
            return prep.split();
        }
        try {
            JsonNode resp = weChatPayV3Client.post("/v3/profitsharing/orders", prep.body());
            return self.finalizeSubmitted(prep.split(), prep.wxTransactionId(), resp.path("order_id").asText());
        } catch (Exception e) {
            // 🔴 P1-5（2026-12-05）：**结果不确定 ≠ 失败**。
            //
            // 原实现一律 finalizeFailed 落 WECHAT_FAILED。但 post 的异常覆盖了三类语义完全不同的情况：
            // ① 4xx 业务拒绝（确定失败）；② 超时/5xx/连接中断（**微信可能已受理，只是没拿到响应**）。
            // 全落失败会造成：运营看到「失败」改走钱包/转账再付一笔 ⇒ **重复出资**；
            // 且重试时同一 out_order_no 会收到「订单已存在」，再落一次失败 ⇒ 永久卡在 FAILED。
            //
            // 修法：先查单定状态；查不到就**保持原状态**（不落失败终态）+ 写原因 + 告警，交对账收口。
            return self.resolveSubmitUncertainty(prep, e);
        }
    }

    /**
     * P1-5：提交异常后的收口 —— 先查单，查不到结论就保持原状态。
     *
     * <p>为什么用 {@link #refreshSplitStatus} 而不是自己判断异常类型：
     * {@code applyRemoteState} 的状态映射是可靠且保守的（{@code FINISHED}/{@code PROCESSING} →
     * WECHAT_SUBMITTED、{@code CLOSED}+fail_reason → WECHAT_FAILED、**未知 state 不改状态**）；
     * 而按异常类型判断区分不了「网关 502 但微信已受理」这种情况。
     *
     * <p>查单本身失败时 {@code refreshSplitStatus} 只调 {@code persistFailureReason}
     * （只改原因、不改状态），正是我们要的。
     */
    public OrderRevenueSplit resolveSubmitUncertainty(PreparedSubmission prep, Exception cause) {
        OrderRevenueSplit queried = null;
        try {
            queried = self.refreshSplitStatus(prep.split());
        } catch (Exception qe) {
            log.warn("profit sharing query after submit failure also failed splitId={}",
                    prep.split().getSplitId(), qe);
        }
        if (queried != null) {
            String status = queried.getStatus();
            if (WECHAT_SUBMITTED.equals(status) || "SUCCESS".equalsIgnoreCase(status)
                    || WECHAT_FAILED.equalsIgnoreCase(status)) {
                // 查单给出了确定结论（已提交 / 明确失败），直接采信
                log.info("profit sharing submit uncertainty resolved by query splitId={} status={}",
                        queried.getSplitId(), status);
                return queried;
            }
        }
        return self.markSubmitUncertain(prep, cause);
    }

    /**
     * P1-5：把「提交结果未确认」落成**非终态** + 原因标记，绝不写 WECHAT_FAILED。
     *
     * <p>状态保持调用前的值（{@code ACCRUED} 之类），由分账对账任务继续查单推进；
     * {@code failure_reason} 写明「未确认」而不是「失败」，避免运营按失败处置。
     */
    @Transactional
    public OrderRevenueSplit markSubmitUncertain(PreparedSubmission prep, Exception cause) {
        OrderRevenueSplit fresh = splitRepository.findById(prep.split().getSplitId()).orElse(prep.split());
        String freshStatus = fresh.getStatus() == null ? "" : fresh.getStatus().trim().toUpperCase();
        if (!"ACCRUED".equals(freshStatus) && !WECHAT_FAILED.equals(freshStatus)
                && !"FAILED".equals(freshStatus)) {
            return fresh;
        }
        String reason = truncate("分账提交结果未确认（" + cause.getMessage()
                + "）：微信可能已受理，已交分账对账查单收口，**勿按失败处置或重复出资**");
        // 只改原因/交易号且带状态 CAS：整行 save 会把并发退款的 VOIDED 等终态覆盖回去。
        splitRepository.update(null, com.baomidou.mybatisplus.core.toolkit.Wrappers
                .<OrderRevenueSplit>lambdaUpdate()
                .eq(OrderRevenueSplit::getSplitId, fresh.getSplitId())
                .eq(OrderRevenueSplit::getStatus, fresh.getStatus())
                .set(OrderRevenueSplit::getWechatTransactionId, prep.wxTransactionId())
                .set(OrderRevenueSplit::getFailureReason, reason));
        fresh.setWechatTransactionId(prep.wxTransactionId());
        fresh.setFailureReason(reason);
        log.error("wechat profit sharing submit UNCERTAIN (NOT failed) splitId={} orderId={} cause={}",
                fresh.getSplitId(), fresh.getOrderId(), cause.toString());
        return fresh;
    }

    /** tx1：校验、短路、持久化 out_order_no、组装请求体。 */
    @Transactional
    public PreparedSubmission prepareSubmit(OrderRevenueSplit split, Merchant merchant, String wxTransactionId) {
        // 状态白名单（唯一出口）：LEDGER_ONLY 已入钱包、SETTLED/SUCCESS 已完结、VOIDED/REVERSED
        // 已冲正、PENDING 分腿未成立——这些状态再发微信分账都是双付/错付，直调 API 也必须拦。
        String status = split.getStatus() == null ? "" : split.getStatus().trim().toUpperCase();
        if (WECHAT_SUBMITTED.equals(status) || "SUBMITTED".equals(status)) {
            return PreparedSubmission.terminal(split);
        }
        if (!"ACCRUED".equals(status) && !WECHAT_FAILED.equals(status) && !"FAILED".equals(status)) {
            throw new IllegalStateException("当前状态不可提交微信分账：" + split.getStatus());
        }
        if (merchant.getWechatReceiverId() == null || merchant.getWechatReceiverId().isBlank()) {
            throw new IllegalStateException("商户未配置微信分账接收方（wechatReceiverId）");
        }
        if (wxTransactionId == null || wxTransactionId.isBlank()) {
            throw new IllegalStateException("提交微信分账须提供微信交易号");
        }
        if (!isApiReady()) {
            throw new IllegalStateException("微信真实分账未启用或支付配置不完整，当前为仅记账模式");
        }
        if (split.getMerchantCents() <= 0) {
            split.setStatus(LEDGER_ONLY);
            split.setFailureReason(null);
            splitRepository.save(split);
            // M01：updateById 忽略 null 列，清列须 wrapper 显式 set(null)
            splitRepository.update(null, com.baomidou.mybatisplus.core.toolkit.Wrappers.<OrderRevenueSplit>lambdaUpdate()
                    .eq(OrderRevenueSplit::getSplitId, split.getSplitId())
                    .set(OrderRevenueSplit::getFailureReason, null));
            return PreparedSubmission.terminal(split);
        }
        if (split.getPlatformCents() <= 0) {
            // 拍板 2026-10-17「平台分账先不收」：0 抽成的单 merchantCents 就是订单毛额，
            // 全额分账是否被微信服务商允许**未实证**（CB-032 的 30% 单订单上限仅 ⚪ 旁证），
            // 而且这笔钱已由 RevenueSplitService 入商户钱包 ⇒ 再发分账就是双付。
            // 三个入口（改单自动提交 / 运营手工提交 / 失败重试）都汇到这里，闸放在唯一出口上。
            // 状态**不动**：这里没有钱包服务，翻了状态反而把钱留在无人入账的中间态。
            log.warn("profit sharing skipped: platform share is zero (rate 0) splitId={} orderId={} gross={}",
                    split.getSplitId(), split.getOrderId(), split.getGrossCents());
            return PreparedSubmission.terminal(split);
        }

        // MA-389（资金 #13）：单接收方比例上限闸。与上面两道闸同级，且**在 out_order_no 落库之前**——
        // 不发请求的行不该产生幂等键，否则看库会误以为「已尝试提交过」。三个入口（改单自动提交 /
        // 运营手工提交 / 失败重试）全部汇到本方法，闸只设一处。
        // 状态**不动**（仍是 ACCRUED=未提交）：此时还没打渠道，翻成 WECHAT_FAILED 等于谎称「已尝试过」；
        // 原因写 failure_reason，运营台「失败原因」列直接可见、可照着改配置。
        // ⚠️ mock 模式同样受此闸约束（判据不因通道真假而不同，与上面零抽成闸同口径）。
        // 联调要跑通分账流程，别把抽成配 0（那会先被零抽成闸短路成 LEDGER_ONLY），
        // 而是把该商户 platform_rate_bps 配到 ≥7000（接收方 ≤30%），或临时调高本上限。
        if (capPolicy.exceedsCap(split.getMerchantCents(), split.getGrossCents())) {
            String reason = capPolicy.refusalReason(split.getMerchantCents(), split.getGrossCents());
            boolean firstCapBlock = split.getFailureReason() == null || split.getFailureReason().isBlank();
            split.setFailureReason(reason);
            log.warn("profit sharing refused (receiver cap) splitId={} orderId={} gross={} merchant={} cap={}%",
                    split.getSplitId(), split.getOrderId(), split.getGrossCents(),
                    split.getMerchantCents(), capPolicy.maxPercent());
            splitRepository.save(split);
            // WA-013：默认上限 30% vs 现实接收方占比（1−抽成）几乎必然超限 ⇒ 分账会一直停在 ACCRUED。
            // 只在首次被闸时发一次运营告警（重试静默，避免每笔重试都告警刷屏），把「需改配置」顶到运营面前。
            if (firstCapBlock && opsAlertDispatcher != null) {
                opsAlertDispatcher.sendAfterCommit("PROFIT_SHARING_CAP_BLOCKED", "分账接收方占比超上限被拒",
                        "splitId=" + split.getSplitId() + " orderId=" + split.getOrderId()
                                + " 商户分得(分)=" + split.getMerchantCents()
                                + " 订单总额(分)=" + split.getGrossCents()
                                + " 接收方上限=" + capPolicy.maxPercent() + "%；原因=" + reason
                                + "；处置：把该商户 platform_rate_bps 调到 ≥7000，或调高接收方上限后重新提交");
            }
            return PreparedSubmission.terminal(split);
        }

        String outOrderNo = split.getWechatOutOrderNo();
        if (outOrderNo == null || outOrderNo.isBlank()) {
            outOrderNo = split.getSplitId();
            split.setWechatOutOrderNo(outOrderNo);
            // B2：out_order_no 先落库再打微信——重试/崩溃恢复时幂等键不丢
            splitRepository.update(null, com.baomidou.mybatisplus.core.toolkit.Wrappers
                    .<OrderRevenueSplit>lambdaUpdate()
                    .eq(OrderRevenueSplit::getSplitId, split.getSplitId())
                    .set(OrderRevenueSplit::getWechatOutOrderNo, outOrderNo));
        }

        String trimmedWxTxn = wxTransactionId.trim();

        if (profitSharingProperties.mockEnabled()) {
            split.setWechatTransactionId(trimmedWxTxn);
            split.setStatus(WECHAT_SUBMITTED);
            split.setFailureReason(null);
            log.info("mock profit sharing submitted splitId={} orderId={} wxTxn={}",
                    split.getSplitId(), split.getOrderId(), trimmedWxTxn);
            splitRepository.save(split);
            // M01：updateById 忽略 null 列，清列须 wrapper 显式 set(null)
            splitRepository.update(null, com.baomidou.mybatisplus.core.toolkit.Wrappers.<OrderRevenueSplit>lambdaUpdate()
                    .eq(OrderRevenueSplit::getSplitId, split.getSplitId())
                    .set(OrderRevenueSplit::getFailureReason, null));
            return PreparedSubmission.terminal(split);
        }

        Map<String, Object> receiver = new LinkedHashMap<>();
        receiver.put("type", "MERCHANT_ID");
        receiver.put("account", merchant.getWechatReceiverId().trim());
        receiver.put("amount", split.getMerchantCents());
        receiver.put("description", "商户分账-" + split.getOrderId());

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("appid", weChatPayProperties.appId());
        body.put("transaction_id", trimmedWxTxn);
        body.put("out_order_no", outOrderNo);
        body.put("receivers", List.of(receiver));
        body.put("unfreeze_unsplit", true);
        return new PreparedSubmission(split, body, trimmedWxTxn, false);
    }

    /** tx2：微信受理成功，落 WECHAT_SUBMITTED（以 splitId 重读最新行，不携带跨事务旧实体）。 */
    @Transactional
    public OrderRevenueSplit finalizeSubmitted(OrderRevenueSplit prep, String wxTransactionId, String wxOrderId) {
        OrderRevenueSplit fresh = splitRepository.findById(prep.getSplitId()).orElse(prep);
        log.info("wechat profit sharing submitted splitId={} orderId={} wxOrderId={}",
                fresh.getSplitId(), fresh.getOrderId(), wxOrderId);
        // 状态 CAS：HTTP 期间并发退款已把行推进 VOIDED/REVERSED 时不得覆盖回 WECHAT_SUBMITTED。
        int updated = splitRepository.update(null, com.baomidou.mybatisplus.core.toolkit.Wrappers
                .<OrderRevenueSplit>lambdaUpdate()
                .eq(OrderRevenueSplit::getSplitId, fresh.getSplitId())
                .in(OrderRevenueSplit::getStatus, "ACCRUED", WECHAT_FAILED, "FAILED", WECHAT_SUBMITTED)
                .set(OrderRevenueSplit::getStatus, WECHAT_SUBMITTED)
                .set(OrderRevenueSplit::getWechatTransactionId, wxTransactionId)
                .set(OrderRevenueSplit::getFailureReason, null));
        if (updated == 0) {
            return splitRepository.findById(prep.getSplitId()).orElse(fresh);
        }
        fresh.setWechatTransactionId(wxTransactionId);
        fresh.setStatus(WECHAT_SUBMITTED);
        fresh.setFailureReason(null);
        return fresh;
    }

    /** tx2'：微信受理失败，落 WECHAT_FAILED（异常在此消化，不回滚调用方业务）。 */
    @Transactional
    public OrderRevenueSplit finalizeFailed(OrderRevenueSplit prep, String wxTransactionId, Exception cause) {
        OrderRevenueSplit fresh = splitRepository.findById(prep.getSplitId()).orElse(prep);
        fresh.setStatus(WECHAT_FAILED);
        fresh.setWechatTransactionId(wxTransactionId);
        fresh.setFailureReason(truncate(cause.getMessage()));
        log.warn("wechat profit sharing failed splitId={}", fresh.getSplitId(), cause);
        splitRepository.save(fresh);
        return fresh;
    }

    /** prepareSubmit 的产出：terminal=true 表示无需 HTTP（短路/mock 已在 tx1 落库）。 */
    public record PreparedSubmission(OrderRevenueSplit split, Map<String, Object> body,
                                     String wxTransactionId, boolean terminal) {
        static PreparedSubmission terminal(OrderRevenueSplit split) {
            return new PreparedSubmission(split, null, null, true);
        }
    }

    /**
     * 分账回退提交结果。
     */
    public enum ReturnSubmitOutcome {
        SUCCESS, PROCESSING, FAILED
    }

    /**
     * 分账回退：部分退款/全额退款时从接收方回退已分金额。
     * 纯渠道调用，不写库——不要加事务（调用方若在事务内，HTTP 仍会占用该事务，见 P2-7）。
     */
    public ReturnSubmitOutcome returnMerchantShare(OrderRevenueSplit split,
                                                   Merchant merchant,
                                                   long returnCents,
                                                   String outReturnNo,
                                                   String description) {
        if (split == null || merchant == null || returnCents <= 0) {
            return ReturnSubmitOutcome.FAILED;
        }
        if (merchant.getWechatReceiverId() == null || merchant.getWechatReceiverId().isBlank()) {
            log.warn("profit sharing return skipped: merchant missing wechatReceiverId splitId={}", split.getSplitId());
            return ReturnSubmitOutcome.FAILED;
        }
        String outOrderNo = split.getWechatOutOrderNo();
        if (outOrderNo == null || outOrderNo.isBlank()) {
            outOrderNo = split.getSplitId();
        }
        String returnNo = requireStableReturnNo(outReturnNo);
        if (profitSharingProperties.mockEnabled()) {
            log.info("mock profit sharing return splitId={} orderId={} amount={} outReturnNo={}",
                    split.getSplitId(), split.getOrderId(), returnCents, returnNo);
            return ReturnSubmitOutcome.SUCCESS;
        }
        if (!isApiReady()) {
            return ReturnSubmitOutcome.FAILED;
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("out_order_no", outOrderNo);
        body.put("out_return_no", returnNo);
        body.put("return_mchid", merchant.getWechatReceiverId().trim());
        body.put("amount", returnCents);
        body.put("description", truncate(description != null ? description : "分账回退"));
        try {
            JsonNode resp = weChatPayV3Client.post("/v3/profitsharing/return-orders", body);
            ReturnSubmitOutcome outcome = mapReturnResult(resp.path("result").asText(""));
            log.info("wechat profit sharing return submitted splitId={} outReturnNo={} amount={} outcome={}",
                    split.getSplitId(), returnNo, returnCents, outcome);
            return outcome;
        } catch (Exception e) {
            log.warn("wechat profit sharing return failed splitId={} outReturnNo={}",
                    split.getSplitId(), returnNo, e);
            return ReturnSubmitOutcome.FAILED;
        }
    }

    /**
     * 分账回退单号必须由调用方给出并持久化（{@code wechat_pending_return_no}）。
     *
     * <p>缺失即拒绝，<b>不得</b>现场生成（lessons #97/#225）：重试换号会让渠道侧
     * 无法识别为同一笔回退 ⇒ 重复回退窗口。
     */
    static String requireStableReturnNo(String outReturnNo) {
        if (outReturnNo == null || outReturnNo.isBlank()) {
            throw new IllegalArgumentException("缺少稳定分账回退单号（outReturnNo）");
        }
        return outReturnNo.trim();
    }

    /**
     * 查询分账回退单状态。
     */
    public ReturnSubmitOutcome queryReturnOutcome(String outReturnNo) {
        if (outReturnNo == null || outReturnNo.isBlank()) {
            return ReturnSubmitOutcome.FAILED;
        }
        if (profitSharingProperties.mockEnabled()) {
            return ReturnSubmitOutcome.SUCCESS;
        }
        if (!isApiReady()) {
            return ReturnSubmitOutcome.FAILED;
        }
        try {
            String encoded = URLEncoder.encode(outReturnNo.trim(), StandardCharsets.UTF_8);
            JsonNode resp = weChatPayV3Client.get("/v3/profitsharing/return-orders/" + encoded);
            return mapReturnResult(resp.path("result").asText(""));
        } catch (Exception e) {
            log.warn("wechat profit sharing return query failed outReturnNo={}", outReturnNo, e);
            return ReturnSubmitOutcome.FAILED;
        }
    }

    /**
     * 轮询待确认的分账回退：微信查单 HTTP 在事务外，落库走短事务。
     * R20-9 / CB-085：单号与金额只从「腿」读，split 上的两列只是派生投影。
     */
    public boolean refreshPendingReturn(OrderRevenueSplit split, OrderSplitReturnLeg leg) {
        if (split == null || leg == null || !ProfitSharingReturnLegService.isOpen(leg.getStatus())) {
            return false;
        }
        ReturnSubmitOutcome outcome = queryReturnOutcome(leg.getOutReturnNo());
        return self.applyReturnOutcome(split, leg, outcome);
    }

    /** 存量兼容：按 split 取最老一条未完结腿再查单；生产路径一律走带 leg 的重载。 */
    public boolean refreshPendingReturn(OrderRevenueSplit split) {
        if (split == null) {
            return false;
        }
        List<OrderSplitReturnLeg> open = returnLegService.openLegs(split.getSplitId());
        return !open.isEmpty() && refreshPendingReturn(split, open.get(0));
    }

    /** 批量轮询；单条异常只记日志，不能让一条坏行中断整批。 */
    public int pollPendingReturns(List<OrderRevenueSplit> splits) {
        if (!isApiReady() || splits == null || splits.isEmpty()) {
            return 0;
        }
        List<OrderSplitReturnLeg> legs = splits.stream()
                .flatMap(s -> returnLegService.openLegs(s.getSplitId()).stream())
                .toList();
        return pollOpenReturnLegs(legs);
    }

    /** R20-9：定时兜底按腿轮询，一次批量取回全部相关 split（不按腿逐个查库）。 */
    public int pollOpenReturnLegs(List<OrderSplitReturnLeg> legs) {
        if (!isApiReady() || legs == null || legs.isEmpty()) {
            return 0;
        }
        Map<String, OrderRevenueSplit> splits = loadSplitsForLegs(legs);
        int updated = 0;
        for (OrderSplitReturnLeg leg : legs) {
            OrderRevenueSplit split = splits.get(leg.getSplitId());
            if (split == null) {
                continue;
            }
            try {
                if (self.refreshPendingReturn(split, leg)) {
                    updated++;
                }
            } catch (Exception e) {
                log.warn("wechat profit sharing return poll failed splitId={} legId={}",
                        split.getSplitId(), leg.getLegId(), e);
            }
        }
        return updated;
    }

    /** 一次 selectBatchIds + LinkedHashMap 分组，避免按腿 N+1（铁律 88②）。 */
    private Map<String, OrderRevenueSplit> loadSplitsForLegs(List<OrderSplitReturnLeg> legs) {
        Set<String> ids = new LinkedHashSet<>();
        for (OrderSplitReturnLeg leg : legs) {
            if (leg != null && leg.getSplitId() != null) {
                ids.add(leg.getSplitId());
            }
        }
        if (ids.isEmpty()) {
            return new java.util.HashMap<>();
        }
        Map<String, OrderRevenueSplit> byId = new LinkedHashMap<>();
        for (OrderRevenueSplit split : splitRepository.selectBatchIds(ids)) {
            byId.put(split.getSplitId(), split);
        }
        return byId;
    }

    /**
     * 重试失败的分账回退。批方法不加事务：HTTP 在事务外，单条结果由
     * {@link #applyReturnOutcome(OrderRevenueSplit, OrderSplitReturnLeg, ReturnSubmitOutcome)} 短事务落库。
     */
    public int retryFailedReturns(List<OrderRevenueSplit> splits, Map<String, Merchant> merchantsById) {
        if (!isApiReady() || splits == null || splits.isEmpty()) {
            return 0;
        }
        List<OrderSplitReturnLeg> legs = splits.stream()
                .flatMap(s -> returnLegService.openLegs(s.getSplitId()).stream())
                .filter(l -> ProfitSharingReturnLegService.STATUS_FAILED.equals(l.getStatus()))
                .toList();
        return retryFailedReturnLegs(legs, merchantsById);
    }

    /** R20-9：按腿重提，金额与单号都取腿，绝不从 split 单值读。 */
    public int retryFailedReturnLegs(List<OrderSplitReturnLeg> legs, Map<String, Merchant> merchantsById) {
        if (!isApiReady() || legs == null || legs.isEmpty()) {
            return 0;
        }
        Map<String, OrderRevenueSplit> splits = loadSplitsForLegs(legs);
        int retried = 0;
        for (OrderSplitReturnLeg leg : legs) {
            OrderRevenueSplit split = splits.get(leg.getSplitId());
            if (split == null) {
                continue;
            }
            try {
                if (retrySingleFailedReturn(split, leg, merchantsById)) {
                    retried++;
                }
            } catch (Exception e) {
                log.warn("wechat profit sharing return retry failed splitId={} legId={}",
                        split.getSplitId(), leg.getLegId(), e);
            }
        }
        return retried;
    }

    private boolean retrySingleFailedReturn(OrderRevenueSplit split,
                                            OrderSplitReturnLeg leg,
                                            Map<String, Merchant> merchantsById) {
        if (leg == null || !ProfitSharingReturnLegService.isOpen(leg.getStatus()) || leg.getCents() <= 0) {
            return false;
        }
        Merchant merchant = merchantsById.get(split.getMerchantId());
        if (merchant == null) {
            return false;
        }
        // P3-待定③（CB-053 官方口径「先查单、同号重试防重复退款」，拍板材料 2026-11-13）：
        // 重试前先查单——微信侧已受理（PROCESSING/SUCCESS）不再重提，防同号重复回退；
        // 查单 FAILED（真失败或查询通道异常）才走同号重提（同号幂等兜底，outReturnNo 稳定存腿行）。
        ReturnSubmitOutcome queried = queryReturnOutcome(leg.getOutReturnNo());
        if (queried != ReturnSubmitOutcome.FAILED) {
            self.applyReturnOutcome(split, leg, queried);
            return true;
        }
        ReturnSubmitOutcome outcome = self.returnMerchantShare(
                split,
                merchant,
                leg.getCents(),
                leg.getOutReturnNo(),
                leg.getFailureReason() != null ? leg.getFailureReason() : "分账回退重试");
        self.applyReturnOutcome(split, leg, outcome);
        return outcome != ReturnSubmitOutcome.FAILED;
    }

    /** 短事务：只把查单/回退结果落到腿 + 投影，不包含任何渠道 HTTP。 */
    @Transactional
    public boolean applyReturnOutcome(OrderRevenueSplit split,
                                      OrderSplitReturnLeg leg,
                                      ReturnSubmitOutcome outcome) {
        if (split == null || leg == null || outcome == null) {
            return false;
        }
        String legReason = outcome == ReturnSubmitOutcome.FAILED
                ? (leg.getFailureReason() != null ? leg.getFailureReason() : "分账回退未成功需人工处理")
                : null;
        returnLegService.recordOutcome(split, leg.getOutReturnNo(), leg.getCents(), outcome, legReason);
        String splitReason = outcome == ReturnSubmitOutcome.FAILED ? "分账回退未成功需人工处理" : null;
        split.setFailureReason(splitReason);
        // M01：updateById 忽略 null 列，清列须 wrapper 显式 set(null)
        splitRepository.update(null, com.baomidou.mybatisplus.core.toolkit.Wrappers.<OrderRevenueSplit>lambdaUpdate()
                .eq(OrderRevenueSplit::getSplitId, split.getSplitId())
                .set(OrderRevenueSplit::getFailureReason, splitReason));
        if (outcome == ReturnSubmitOutcome.SUCCESS) {
            log.info("profit sharing return confirmed splitId={} legId={} order={}",
                    split.getSplitId(), leg.getLegId(), split.getOrderId());
            return true;
        }
        return outcome == ReturnSubmitOutcome.FAILED;
    }

    /** 存量兼容入口：按 split 的最老开放腿落结果。 */
    @Transactional
    public boolean applyReturnOutcome(OrderRevenueSplit split, ReturnSubmitOutcome outcome) {
        if (split == null || outcome == null) {
            return false;
        }
        List<OrderSplitReturnLeg> open = returnLegService.openLegs(split.getSplitId());
        return !open.isEmpty() && applyReturnOutcome(split, open.get(0), outcome);
    }

    private static ReturnSubmitOutcome mapReturnResult(String result) {
        if (result == null || result.isBlank()) {
            return ReturnSubmitOutcome.PROCESSING;
        }
        return switch (result.toUpperCase()) {
            case "SUCCESS" -> ReturnSubmitOutcome.SUCCESS;
            case "FAIL", "FAILED" -> ReturnSubmitOutcome.FAILED;
            default -> ReturnSubmitOutcome.PROCESSING;
        };
    }

    /**
     * 查询微信分账单状态并同步本地记录：查单 HTTP 在事务外，落库走短事务。
     */
    public OrderRevenueSplit refreshSplitStatus(OrderRevenueSplit split) {
        if (VOIDED.equalsIgnoreCase(split.getStatus()) || "REVERSED".equalsIgnoreCase(split.getStatus())) {
            return split;
        }
        if (!isApiReady()) {
            throw new IllegalStateException("微信真实分账未启用或支付配置不完整，无法刷新分账状态");
        }
        String wxTxn = split.getWechatTransactionId();
        String outOrderNo = split.getWechatOutOrderNo();
        if (wxTxn == null || wxTxn.isBlank() || outOrderNo == null || outOrderNo.isBlank()) {
            throw new IllegalStateException("该分账缺少微信交易号或分账单号，无法查单刷新");
        }
        if (LEDGER_ONLY.equals(split.getStatus()) || split.getMerchantCents() <= 0) {
            return split;
        }
        if (profitSharingProperties.mockEnabled()) {
            log.info("mock profit sharing refreshed splitId={}", split.getSplitId());
            return self.persistRemoteState(split.getOrderId(), "FINISHED", null);
        }
        try {
            String encodedOut = URLEncoder.encode(outOrderNo.trim(), StandardCharsets.UTF_8);
            String path = "/v3/profitsharing/orders/" + encodedOut
                    + "?transaction_id=" + URLEncoder.encode(wxTxn.trim(), StandardCharsets.UTF_8);
            JsonNode resp = weChatPayV3Client.get(path);
            return self.persistRemoteState(split.getOrderId(), resp.path("state").asText(""),
                    resp.path("fail_reason").asText(null));
        } catch (Exception e) {
            log.warn("wechat profit sharing query failed splitId={}", split.getSplitId(), e);
            return self.persistFailureReason(split.getOrderId(), truncate(e.getMessage()));
        }
    }

    /** 短事务：锁内重读当前分账行，只把渠道状态落到当前行，不能覆盖并发退款产生的终态。 */
    @Transactional
    public OrderRevenueSplit persistRemoteState(String orderId, String state, String failReason) {
        OrderRevenueSplit current = splitRepository.findByOrderIdForUpdate(orderId)
                .orElseThrow(() -> new IllegalStateException("profit sharing split disappeared: " + orderId));
        if (VOIDED.equalsIgnoreCase(current.getStatus()) || "REVERSED".equalsIgnoreCase(current.getStatus())) {
            log.info("profit sharing terminal split kept after refresh splitId={} status={}",
                    current.getSplitId(), current.getStatus());
            return current;
        }
        String priorStatus = current.getStatus();
        applyRemoteState(current, state, failReason);
        int updated = splitRepository.update(null, com.baomidou.mybatisplus.core.toolkit.Wrappers
                .<OrderRevenueSplit>lambdaUpdate()
                .eq(OrderRevenueSplit::getSplitId, current.getSplitId())
                .eq(OrderRevenueSplit::getStatus, priorStatus)
                .set(OrderRevenueSplit::getStatus, current.getStatus())
                .set(OrderRevenueSplit::getFailureReason, current.getFailureReason()));
        if (updated == 0) {
            throw new IllegalStateException("profit sharing split state changed during persist: "
                    + current.getSplitId());
        }
        return splitRepository.findByOrderIdForUpdate(orderId).orElse(current);
    }

    /** 查单失败只更新失败原因，绝不能把 HTTP 前的旧状态写回当前行。 */
    @Transactional
    public OrderRevenueSplit persistFailureReason(String orderId, String failureReason) {
        OrderRevenueSplit current = splitRepository.findByOrderIdForUpdate(orderId)
                .orElseThrow(() -> new IllegalStateException("profit sharing split disappeared: " + orderId));
        if (VOIDED.equalsIgnoreCase(current.getStatus()) || "REVERSED".equalsIgnoreCase(current.getStatus())) {
            return current;
        }
        int updated = splitRepository.update(null, com.baomidou.mybatisplus.core.toolkit.Wrappers
                .<OrderRevenueSplit>lambdaUpdate()
                .eq(OrderRevenueSplit::getSplitId, current.getSplitId())
                .eq(OrderRevenueSplit::getStatus, current.getStatus())
                .set(OrderRevenueSplit::getFailureReason, failureReason));
        if (updated == 0) {
            throw new IllegalStateException("profit sharing split state changed during failure persist: "
                    + current.getSplitId());
        }
        return splitRepository.findByOrderIdForUpdate(orderId).orElse(current);
    }

    /**
     * 重试失败分账。B2：不再包整体事务——旧实现把所有重试连在一个事务里，
     * HTTP 也在其中；现在每次 submitSplit 自管三段式事务，单条失败不牵连其它。
     */
    public int retryFailedSplits(List<OrderRevenueSplit> splits, Map<String, Merchant> merchantsById) {
        if (!isApiReady() || splits.isEmpty()) {
            return 0;
        }
        int retried = 0;
        for (OrderRevenueSplit split : splits) {
            // 单条坏行只跳过自己：旧实现让异常冒到调度器，整批回滚且后面的失败分账永不重试。
            try {
                Merchant merchant = merchantsById.get(split.getMerchantId());
                String wxTxn = split.getWechatTransactionId();
                if (merchant != null && wxTxn != null && !wxTxn.isBlank()) {
                    self.submitSplit(split, merchant, wxTxn);
                    retried++;
                } else {
                    log.warn("profit sharing retry skipped splitId={} merchant={} wxTxnBlank={}",
                            split.getSplitId(), split.getMerchantId(), wxTxn == null || wxTxn.isBlank());
                }
            } catch (Exception e) {
                log.warn("profit sharing retry failed splitId={}", split.getSplitId(), e);
            }
        }
        return retried;
    }

    private void applyRemoteState(OrderRevenueSplit split, String state, String failReason) {
        if (state == null || state.isBlank()) {
            return;
        }
        switch (state.toUpperCase()) {
            case "FINISHED", "PROCESSING" -> {
                split.setStatus(WECHAT_SUBMITTED);
                split.setFailureReason(null);
            }
            case "CLOSED" -> {
                if (failReason != null && !failReason.isBlank()) {
                    split.setStatus(WECHAT_FAILED);
                    split.setFailureReason(truncate(failReason));
                } else {
                    split.setStatus(WECHAT_SUBMITTED);
                    split.setFailureReason(null);
                }
            }
            default -> log.debug("unknown wechat profit sharing state={} splitId={}", state, split.getSplitId());
        }
    }

    @Transactional
    public void markLedgerOnly(OrderRevenueSplit split, String reason) {
        split.setStatus(LEDGER_ONLY);
        split.setFailureReason(reason != null ? truncate(reason) : null);
        splitRepository.save(split);
        if (split.getFailureReason() == null) {
            // 审计批次4（M01）：同上，置 null 时补 wrapper 真清列。
            splitRepository.update(null, com.baomidou.mybatisplus.core.toolkit.Wrappers
                    .<OrderRevenueSplit>lambdaUpdate()
                    .eq(OrderRevenueSplit::getSplitId, split.getSplitId())
                    .set(OrderRevenueSplit::getFailureReason, null));
        }
    }

    private static String truncate(String message) {
        if (message == null) {
            return null;
        }
        return message.length() > 500 ? message.substring(0, 500) : message;
    }
}
