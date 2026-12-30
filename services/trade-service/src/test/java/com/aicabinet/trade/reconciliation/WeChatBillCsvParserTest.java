package com.aicabinet.trade.reconciliation;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class WeChatBillCsvParserTest {

    /** 微信官方交易账单（ALL 型）27 列表头——列序以官方文档为准，手续费=0 基第 22 列（CB-020③）。 */
    private static final String OFFICIAL_HEADER =
            "交易时间,公众账号ID,商户号,特约商户号,设备号,微信订单号,商户订单号,用户标识,交易类型,交易状态,"
                    + "付款银行,货币种类,应结订单金额,代金券金额,微信退款单号,商户退款单号,退款金额,充值券退款金额,"
                    + "退款类型,退款状态,商品名称,商户数据包,手续费,费率,订单金额,申请退款金额,费率备注";

    @Test
    void parse_weChatCsv_extractsMerchantOrderAndAmount() {
        String[] cols = new String[25];
        Arrays.fill(cols, "");
        cols[5] = "4200001234";
        cols[6] = "ORD-001";
        cols[12] = "3.50";
        String csv = "交易时间,微信订单号,商户订单号,...\n" + String.join(",", cols);

        List<PlatformBillLine> lines = WeChatBillCsvParser.parse(csv, LocalDate.of(2024, 1, 15));

        assertEquals(1, lines.size());
        assertEquals("ORD-001", lines.get(0).merchantOrderNo());
        assertEquals("4200001234", lines.get(0).platformTradeNo());
        assertEquals(350, lines.get(0).amountCents());
    }

    @Test
    void parse_official27Cols_extractsFeeFromColumn22() {
        // 官方列序真实样例（字段前带反引号，parser 需剥除）：手续费 ¥1.20 = 120 分
        String csv = OFFICIAL_HEADER + "\n"
                + "`2024-01-15 10:00:00,`wxappid,`1900000001,`1900000002,`"
                + ",`4200001234,`ORD-001,`oX-abc,`JSAPI,`SUCCESS,`ICBC_CREDIT,`CNY,`3.50,`0.00"
                + ",`0,`0,`0.00,`0.00,`,`,`测试商品,`{},`1.20,`0.60%,`3.50,`0.00,`";

        List<PlatformBillLine> lines = WeChatBillCsvParser.parse(csv, LocalDate.of(2024, 1, 15));

        assertEquals(1, lines.size());
        assertEquals("ORD-001", lines.get(0).merchantOrderNo());
        assertEquals(350, lines.get(0).amountCents());
        assertEquals(120L, lines.get(0).feeCents());
    }

    @Test
    void parse_official27Cols_refundLineKeepsZeroFee() {
        // 退款行：手续费列明确 0.00 → fee=0（非 null——账单提供了数据，与「未提供」语义不同）
        String csv = OFFICIAL_HEADER + "\n"
                + "`2024-01-15 11:00:00,`wxappid,`1900000001,`1900000002,`"
                + ",`4200005678,`ORD-REFUND,`oX-abc,`JSAPI,`REFUND,`ICBC_CREDIT,`CNY,`0.00,`0.00"
                + ",`4200005678-REF,`ORD-REFUND,`2.00,`0.00,`FULL,`SUCCESS,`测试商品,`{},`0.00,`0.60%,`2.00,`2.00,`";

        List<PlatformBillLine> lines = WeChatBillCsvParser.parse(csv, LocalDate.of(2024, 1, 15));

        assertEquals(1, lines.size());
        assertEquals(-200L, lines.get(0).amountCents());
        assertEquals(0L, lines.get(0).feeCents());
    }

    /**
     * 2026-12-12 回归钉：退款行必须带「微信退款单号」。
     *
     * <p>退款行的「微信订单号」沿用<b>原支付单号</b>（生产账单实证），同一笔交易当日退款会与支付行
     * 撞 {@code (recon_id, platform_trade_no)} 唯一键 ⇒ 整日对账回滚且重跑必再失败。
     * 退款单号是账单自带的区分维度，写入侧必须落库。
     */
    @Test
    void parse_official27Cols_refundLineCarriesRefundNo() {
        String csv = OFFICIAL_HEADER + "\n"
                + "`2024-01-15 11:00:00,`wxappid,`1900000001,`1900000002,`"
                + ",`4200005678,`ORD-REFUND,`oX-abc,`JSAPI,`REFUND,`ICBC_CREDIT,`CNY,`0.00,`0.00"
                + ",`4200005678-REF,`ORD-REFUND,`2.00,`0.00,`FULL,`SUCCESS,`测试商品,`{},`0.00,`0.60%,`2.00,`2.00,`";

        List<PlatformBillLine> lines = WeChatBillCsvParser.parse(csv, LocalDate.of(2024, 1, 15));

        assertEquals(1, lines.size());
        assertEquals("4200005678", lines.get(0).platformTradeNo(), "退款行沿用原支付单号（撞键的根因）");
        assertEquals("4200005678-REF", lines.get(0).platformRefundNo());
    }

    /** 支付行的「微信退款单号」列是占位 0 ⇒ 必须归一为 null（不能进唯一键当区分维度）。 */
    @Test
    void parse_official27Cols_paymentLineHasNoRefundNo() {
        String csv = OFFICIAL_HEADER + "\n"
                + "`2024-01-15 10:00:00,`wxappid,`1900000001,`1900000002,`"
                + ",`4200001234,`ORD-001,`oX-abc,`JSAPI,`SUCCESS,`ICBC_CREDIT,`CNY,`3.50,`0.00"
                + ",`0,`0,`0.00,`0.00,`,`,`测试商品,`{},`1.20,`0.60%,`3.50,`0.00,`";

        List<PlatformBillLine> lines = WeChatBillCsvParser.parse(csv, LocalDate.of(2024, 1, 15));

        assertEquals(1, lines.size());
        assertNull(lines.get(0).platformRefundNo());
    }

    @Test
    void parse_shortLineWithoutFeeColumn_feeIsNull() {
        // 22 列（无手续费列）⇒ fee=null 而非 0——上层据此走估算兜底
        String[] cols = new String[22];
        Arrays.fill(cols, "");
        cols[5] = "4200009999";
        cols[6] = "ORD-SHORT";
        cols[12] = "1.00";
        String csv = OFFICIAL_HEADER + "\n" + String.join(",", cols);

        List<PlatformBillLine> lines = WeChatBillCsvParser.parse(csv, LocalDate.of(2024, 1, 15));

        assertEquals(1, lines.size());
        assertEquals(100, lines.get(0).amountCents());
        assertNull(lines.get(0).feeCents());
    }

    @Test
    void parse_summaryLineStopsParsing_evenWithFeeColumn() {
        // 汇总行「总交易单数」必须在数据行后终止解析，且其「手续费总金额」不进逐行集合
        String[] cols = new String[27];
        Arrays.fill(cols, "");
        cols[5] = "4200001234";
        cols[6] = "ORD-001";
        cols[12] = "3.50";
        cols[22] = "1.20";
        String csv = OFFICIAL_HEADER + "\n" + String.join(",", cols)
                + "\n总交易单数,应结订单总金额,退款总金额,充值券退款总金额,手续费总金额,订单总金额,申请退款总金额"
                + "\n`1,`3.50,`0.00,`0.00,`1.20,`3.50,`0.00";

        List<PlatformBillLine> lines = WeChatBillCsvParser.parse(csv, LocalDate.of(2024, 1, 15));

        assertEquals(1, lines.size());
        assertEquals(120L, lines.get(0).feeCents());
    }

    @Test
    void parse_amountWithThreeDecimals_skipsOnlyBadLine() {
        // 🔴 金额列 scale>2：YuanFen 拒收（不静默降级成错账）。坏行必须被丢弃且**可见**
        //    （parse 内已改 WARN + skipped 计数，静态门禁 check-wechat-bill-skip-visibility 钉住），
        //    同时不得影响同一账单里的其它正常行——旧式 catch(Exception)+log.debug 会把这类
        //    失败变成「整行无声消失」，对账侧表现为 PLATFORM_ONLY 假差异。
        String[] good = new String[25];
        Arrays.fill(good, "");
        good[5] = "4200001111";
        good[6] = "ORD-OK";
        good[12] = "3.50";
        String[] bad = new String[25];
        Arrays.fill(bad, "");
        bad[5] = "4200002222";
        bad[6] = "ORD-BAD";
        bad[12] = "1.005";
        String csv = OFFICIAL_HEADER + "\n" + String.join(",", good) + "\n" + String.join(",", bad);

        // 解析丢行 fail-closed：残缺账单整份拒绝，不返回部分结果假平账。
        assertThrows(IllegalStateException.class,
                () -> WeChatBillCsvParser.parse(csv, LocalDate.of(2024, 1, 15)));
    }

    @Test
    void parse_rawDetail_isStructuredWithoutBillText() throws Exception {
        String[] cols = new String[25];
        Arrays.fill(cols, "");
        cols[5] = "4200001234";
        cols[6] = "ORD-JSON";
        cols[12] = "3.50";
        String rawLine = "`" + String.join(",`", cols) + "`";
        String csv = "交易时间,微信订单号,商户订单号,...\n" + rawLine;

        List<PlatformBillLine> lines = WeChatBillCsvParser.parse(csv, LocalDate.of(2024, 1, 15));

        assertEquals(1, lines.size());
        String rawDetail = lines.get(0).rawDetail();
        // 账单原文不进库：只存结构化摘要（单号/金额），原文行不得出现。
        assertTrue(new ObjectMapper().readTree(rawDetail).isObject());
        assertFalse(rawDetail.contains(rawLine));
        assertEquals("ORD-JSON",
                new ObjectMapper().readTree(rawDetail).path("merchantOrderNo").asText());
    }

    @Test
    void parse_shortLine_doesNotSwallowFollowingRows() {
        // 短行（<13 列）同样记入 skipped 并 WARN，且不能把后续正常行一起吞掉
        String shortLine = "a,b,c";
        String[] good = new String[25];
        Arrays.fill(good, "");
        good[5] = "4200003333";
        good[6] = "ORD-AFTER-SHORT";
        good[12] = "2.00";
        String csv = OFFICIAL_HEADER + "\n" + shortLine + "\n" + String.join(",", good);

        assertThrows(IllegalStateException.class,
                () -> WeChatBillCsvParser.parse(csv, LocalDate.of(2024, 1, 15)));
    }

    /** 交易时间必须取首列真实时间（线上实证：落库全是账单日 00:00，明细页无法定位）。 */
    @Test
    void parse_official27Cols_tradeTimeFromFirstColumn() {
        String csv = OFFICIAL_HEADER + "\n"
                + "`2024-01-15 17:18:56,`wxappid,`1900000001,`1900000002,`"
                + ",`4200001234,`ORD-001,`oX-abc,`JSAPI,`SUCCESS,`ICBC_CREDIT,`CNY,`3.50,`0.00"
                + ",`0,`0,`0.00,`0.00,`,`,`测试商品,`{},`1.20,`0.60%,`3.50,`0.00,`";

        List<PlatformBillLine> lines = WeChatBillCsvParser.parse(csv, LocalDate.of(2024, 1, 15));

        assertEquals(1, lines.size());
        assertEquals(LocalDateTime.of(2024, 1, 15, 17, 18, 56)
                        .atZone(ZoneId.of("Asia/Shanghai")).toInstant(),
                lines.get(0).tradeTime());
    }

    /** 非法交易时间：回落账单日零点（不丢行），失败由 WARN 留痕。 */
    @Test
    void parse_invalidTradeTime_fallsBackToBillDateStart() {
        String[] cols = new String[25];
        Arrays.fill(cols, "");
        cols[0] = "not-a-time";
        cols[5] = "4200001234";
        cols[6] = "ORD-BADTIME";
        cols[12] = "3.50";
        String csv = OFFICIAL_HEADER + "\n" + String.join(",", cols);

        List<PlatformBillLine> lines = WeChatBillCsvParser.parse(csv, LocalDate.of(2024, 1, 15));

        assertEquals(1, lines.size());
        assertEquals(LocalDate.of(2024, 1, 15).atStartOfDay(ZoneId.of("Asia/Shanghai")).toInstant(),
                lines.get(0).tradeTime());
    }

    /**
     * 自由文本（商品名称，0 基第 20 列）含逗号且带引号时，金额（第 12 列）与手续费（第 22 列）
     * 仍须读对——朴素逗号切分会把手续费列读错位（recordDailyFee 落错手续费、费率异常误报）。
     */
    @Test
    void parse_quotedFreeTextWithComma_keepsAmountAndFeeColumns() {
        String csv = OFFICIAL_HEADER + "\n"
                + "`2024-01-15 10:00:00,`wxappid,`1900000001,`1900000002,`"
                + ",`4200001234,`ORD-QUOTED,`oX-abc,`JSAPI,`SUCCESS,`ICBC_CREDIT,`CNY,`3.50,`0.00"
                + ",`0,`0,`0.00,`0.00,`,`,`\"汽水,大瓶\",`{},`1.20,`0.60%,`3.50,`0.00,`";

        List<PlatformBillLine> lines = WeChatBillCsvParser.parse(csv, LocalDate.of(2024, 1, 15));

        assertEquals(1, lines.size());
        assertEquals(350, lines.get(0).amountCents());
        assertEquals(120L, lines.get(0).feeCents());
    }

    /**
     * 列数不符（退款行缺「退款金额」列）：整行跳过并计数，**不得**抛出越界异常把整份账单解析带崩，
     * 也不得把错位列位当成金额读进来。
     */
    @Test
    void parse_refundRowMissingAmountColumn_isSkippedWithoutMisalignedAmount() {
        String[] shortRefund = new String[13];
        Arrays.fill(shortRefund, "");
        shortRefund[5] = "4200005678";
        shortRefund[6] = "ORD-REFUND-SHORT";
        shortRefund[9] = "REFUND";
        shortRefund[12] = "0.00";
        String[] good = new String[25];
        Arrays.fill(good, "");
        good[5] = "4200001234";
        good[6] = "ORD-AFTER";
        good[12] = "2.00";
        String csv = OFFICIAL_HEADER + "\n" + String.join(",", shortRefund) + "\n" + String.join(",", good);

        assertThrows(IllegalStateException.class,
                () -> WeChatBillCsvParser.parse(csv, LocalDate.of(2024, 1, 15)));
    }

    /**
     * 🔴 2026-12-15 fail-closed（与支付宝同口径）：空内容不再返回空列表。
     *
     * <p>空列表会被对账侧落 {@code EMPTY}、调度任务记 {@code SUCCESS}，与「当天真的没有流水」
     * 完全不可区分；零交易日的正路是 provider 的 {@code NO_STATEMENT_EXIST} 分支。</p>
     */
    @Test
    void parse_emptyContent_throws() {
        assertThrows(IllegalStateException.class,
                () -> WeChatBillCsvParser.parse("", LocalDate.of(2024, 1, 15)));
        assertThrows(IllegalStateException.class,
                () -> WeChatBillCsvParser.parse("   \n  ", LocalDate.of(2024, 1, 15)));
        assertThrows(IllegalStateException.class,
                () -> WeChatBillCsvParser.parse(null, LocalDate.of(2024, 1, 15)));
    }

    /** 认不出表头（下载到错误页/别的文件/格式变更）⇒ 抛错，且消息带内容摘要便于诊断。 */
    @Test
    void parse_unrecognizedHeader_throwsWithPreview() {
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> WeChatBillCsvParser.parse(
                        "<html><body>502 Bad Gateway</body></html>\n1,2,3\n",
                        LocalDate.of(2024, 1, 15)));

        assertFalse(ex.getMessage().contains("502 Bad Gateway"),
                "异常不得带账单/响应原文，实际=" + ex.getMessage());
    }

    /** 🔴 反假绿边界：表头认得出、只是没有数据行 = 合法零交易日，仍返回空列表（不抛错）。 */
    @Test
    void parse_headerOnlyZeroRows_returnsEmpty() {
        List<PlatformBillLine> lines = WeChatBillCsvParser.parse(
                OFFICIAL_HEADER + "\n", LocalDate.of(2024, 1, 15));

        assertTrue(lines.isEmpty(), "表头在、零数据行 = 当天无交易，不得抛错");
    }

    @Test
    void parse_summaryAmountMismatch_throws() {
        String[] cols = new String[27];
        Arrays.fill(cols, "");
        cols[5] = "4200001234";
        cols[6] = "ORD-001";
        cols[12] = "3.50";
        cols[22] = "0.02";
        String csv = OFFICIAL_HEADER + "\n" + String.join(",", cols)
                + "\n总交易单数,应结订单总金额,退款总金额,充值券退款总金额,手续费总金额,订单总金额,申请退款总金额"
                + "\n`1,`9.99,`0.00,`0.00,`0.02,`3.50,`0.00";
        assertThrows(IllegalStateException.class,
                () -> WeChatBillCsvParser.parse(csv, LocalDate.of(2024, 1, 15)));
    }

    @Test
    void parse_negativeAmountOnNonRefundLine_throws() {
        String[] cols = new String[25];
        Arrays.fill(cols, "");
        cols[5] = "4200001234";
        cols[6] = "ORD-NEG";
        cols[9] = "SUCCESS";
        cols[12] = "-3.50";
        String csv = OFFICIAL_HEADER + "\n" + String.join(",", cols);
        assertThrows(IllegalStateException.class,
                () -> WeChatBillCsvParser.parse(csv, LocalDate.of(2024, 1, 15)));
    }
}
