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
        String rawDetail
) {
    private static final ObjectMapper JSON = new ObjectMapper();

    public static String jsonRawDetail(String rawLine) {
        return JSON.valueToTree(rawLine).toString();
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
