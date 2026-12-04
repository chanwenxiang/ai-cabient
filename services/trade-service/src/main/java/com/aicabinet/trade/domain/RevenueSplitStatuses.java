package com.aicabinet.trade.domain;

import java.util.List;

/**
 * {@code order_revenue_split} 状态口径的<b>单一事实源</b>。
 *
 * <p><b>为什么需要它（P1-38 / 教训 #326 第三例）</b>：同一份「商户收益」在仓库里由多条 SQL 各自取数，
 * 其中 {@code OrderRevenueSplitMapper.xml} 的「今日收益 / 累计收益」两条<b>不带任何状态过滤</b>，
 * 而冲正（全额退款）只把状态改成 {@code VOIDED}、<b>金额列保留</b>（见
 * {@code RevenueSplitService#doVoidSplitOnFullRefund}：改状态前先 hold 原金额生成调整单，MA-487）。
 * 于是已退给用户的钱继续被算成商户收益：隔离环境实测 {@code SUM(merchant_cents)} = 1050 分
 * （LEDGER_ONLY 550 + VOIDED 500），而结算单口径只有 550，<b>虚高 500 = 两张全额退款单</b>。
 *
 * <p><b>为什么是「正向枚举」而不是「NOT IN (VOIDED, REVERSED)」</b>：负向写法在新增状态时默认计入，
 * 下一次误计入仍不可见；正向枚举则要求新增状态<b>必须在本类里被分类</b>一次，漏分类会直接体现为
 * 报表金额下降，是能被看见的失败。两者都不完美，但本仓的选择是「漏算可见 &gt; 虚高静默」。
 *
 * <p><b>状态域取证（2026-12-04）</b>：DDL 默认 {@code ACCRUED}；代码写入
 * {@code LEDGER_ONLY}（{@code RevenueSplitService:220}）、{@code ACCRUED}（{@code :222/:224}）、
 * {@code VOIDED}（{@code :269/:439}）、{@code WECHAT_FAILED}（{@code WeChatProfitSharingService:651}）、
 * {@code WECHAT_SUBMITTED}/{@code WECHAT_FAILED}（迁移 {@code V418}）。
 * 微信直连分账成功态 {@code SUCCESS} 亦为真实写入态（{@code RevenueSplitService:399/497/573}），
 * 只是当前隔离环境 4 单未走到——<b>不能因为它当下不出现就判为死谓词</b>。
 *
 * <p><b>本类只管「收益口径」。</b>{@code 待分账}（{@code MerchantWorkbenchQueryService#PENDING_SPLIT_STATUSES}）
 * 与 {@code 结算单实收}（{@code MerchantSettlementBillService} 只计 {@code LEDGER_ONLY}）是另外两个
 * 合法口径，<b>不允许用本类的集合去替换它们</b>——口径不同不是缺陷，未声明才是（P1-24 收敛）。
 */
public final class RevenueSplitStatuses {

    /** 支付分腿等待中（{@code RevenueSplitService:181}）：分账尚未成立，不计入收益。 */
    public static final String PENDING = "PENDING";
    /** 应计未入账（DDL 默认值）：已产生分成但钱还没进商户钱包。 */
    public static final String ACCRUED = "ACCRUED";
    /** 仅记台账已入钱包（不走渠道分账）：钱已经给商户。 */
    public static final String LEDGER_ONLY = "LEDGER_ONLY";
    /** 微信直连分账：已提交、等待回调。 */
    public static final String WECHAT_SUBMITTED = "WECHAT_SUBMITTED";
    /** 微信直连分账：渠道确认成功。 */
    public static final String SUCCESS = "SUCCESS";
    /** 已结算。 */
    public static final String SETTLED = "SETTLED";
    /** 全额退款冲正（WA-061）。金额列<b>保留</b>原值，读路径必须排除。 */
    public static final String VOIDED = "VOIDED";
    /** 渠道侧冲正退回（AU-141）。 */
    public static final String REVERSED = "REVERSED";
    /** 微信分账失败。 */
    public static final String WECHAT_FAILED = "WECHAT_FAILED";
    /** 分账失败（通用态）。 */
    public static final String FAILED = "FAILED";
    /** 提交态（历史别名，与 WECHAT_SUBMITTED 同义）。 */
    public static final String SUBMITTED = "SUBMITTED";

    /**
     * <b>收益口径</b>：已产生、且未被冲正、且不是失败终态的商户分成。
     *
     * <p>用于「今日收益 / 累计收益」这类「我赚了多少」的展示与汇总。
     * <b>不含</b> {@link #PENDING}（分账未成立）、{@link #VOIDED}/{@link #REVERSED}（已退回用户）、
     * {@link #FAILED}/{@link #WECHAT_FAILED}（渠道失败，钱没到）。
     */
    public static final List<String> EARNED = List.of(
            ACCRUED, LEDGER_ONLY, WECHAT_SUBMITTED, SUBMITTED, SUCCESS, SETTLED
    );

    /**
     * <b>不构成收益</b>的状态集，与 {@link #EARNED} 互补且不重叠。
     *
     * <p>单独给出是为了让门禁能断言两集合的<b>并集等于状态域、交集为空</b>——
     * 这样新增状态时必然触发一次分类，而不是静默落进某一侧。
     */
    public static final List<String> NOT_EARNED = List.of(
            PENDING, VOIDED, REVERSED, FAILED, WECHAT_FAILED
    );

    private RevenueSplitStatuses() {}
}