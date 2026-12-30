package com.aicabinet.trade.reconciliation;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;

/**
 * 平台账单单行。CB-020③：{@code feeCents} 为渠道<b>实收手续费</b>（分），
 * 来源于微信交易账单「手续费」列（0 基第 22 列，官方 27 列 ALL 型账单）。
 * <p>{@code null} = 该通道账单不提供手续费（支付宝解析器未映射、Mock 账单为账本模拟无费用概念），
 * 上层据此区分「无手续费数据」与「手续费为 0」，不做估算兜底污染。
 */
public record PlatformBillLine(
        String platformTradeNo,
        String merchantOrderNo,
        long amountCents,
        Instant tradeTime,
        String tradeType,
        Long feeCents,
        String rawDetail,
        /**
         * 渠道退款单号（微信账单「微信退款单号」列）；非退款行为 {@code null}。
         *
         * <p>2026-12-12：唯一键 {@code (recon_id, platform_trade_no)} 会撞「同一笔交易当日退款」——
         * 微信退款行的「微信订单号」沿用<b>原支付单号</b>（生产账单实证：11-24 支付行与 11-27
         * 退款行同号），支付行与退款行同号 ⇒ 整个对账事务回滚且重跑必再失败。退款单号是账单
         * 自带的天然区分维度（多笔部分退款也各不相同），故纳入唯一键。
         */
        String platformRefundNo
) {
    private static final ObjectMapper JSON = new ObjectMapper();

    /** 兼容 7 参构造（历史调用点/测试）：非退款行没有退款单号。 */
    public PlatformBillLine(String platformTradeNo, String merchantOrderNo, long amountCents,
                            Instant tradeTime, String tradeType, Long feeCents, String rawDetail) {
        this(platformTradeNo, merchantOrderNo, amountCents, tradeTime, tradeType, feeCents, rawDetail, null);
    }

    /**
     * 结构化明细摘要（不存账单原文：原文含用户标识/对方账户/备注 PII，
     * 单号金额已有结构化列，原文进库/日志无对账价值只有泄露面）。
     */
    public static String jsonRawDetail(String rawLine) {
        return JSON.valueToTree(rawLine).toString();
    }

    public static String structuredDetail(String channel, String platformTradeNo,
                                          String merchantOrderNo, long amountCents,
                                          Long feeCents, String tradeType) {
        var node = JSON.createObjectNode();
        node.put("source", channel);
        node.put("platformTradeNo", platformTradeNo);
        node.put("merchantOrderNo", merchantOrderNo);
        node.put("amountCents", amountCents);
        if (feeCents != null) {
            node.put("feeCents", feeCents);
        }
        node.put("tradeType", tradeType);
        return node.toString();
    }

    /**
     * WA-035：读侧反解 {@link #jsonRawDetail} 写入的 JSON 字符串字面量，还原账单 CSV 原文。
     *
     * <p>写侧 {@code raw_detail} 是 JSONB，存的是 JSON 字符串字面量（{@code "\"…\""}），
     * 否则 CSV 原文塞不进 JSONB —— 这一半保持不变，正确性由
     * {@code PaymentPlatformBillLineJsonSqlIT} 真库往返钉住。但读回直接展示时
     * 运营看到的是带引号转义的字符串，肉眼比对可读性差。本方法在展示/比对消费点
     * 把字面量反解回原始 CSV 行：</p>
     * <ul>
     *   <li>{@code stored} 首尾都是 {@code "} 时按 JSON 字符串字面量反解
     *       （{@code ObjectMapper.readValue(stored, String.class)}）；</li>
     *   <li>不以引号开头结尾（历史数据/已反解值）或 null/空串 → 原样返回；</li>
     *   <li>以引号开头结尾但不是合法 JSON 字符串字面量 → 不抛、原样返回
     *       （本方法只服务展示，宁可露出原文也不让对账页炸掉）。</li>
     * </ul>
     */
    public static String unwrapRawDetail(String stored) {
        if (stored == null || stored.length() < 2
                || !stored.startsWith("\"") || !stored.endsWith("\"")) {
            return stored;
        }
        try {
            return JSON.readValue(stored, String.class);
        } catch (Exception e) {
            return stored;
        }
    }
}
