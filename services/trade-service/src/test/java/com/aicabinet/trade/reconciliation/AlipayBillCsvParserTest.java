package com.aicabinet.trade.reconciliation;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import java.io.ByteArrayOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class AlipayBillCsvParserTest {

    /**
     * 支付宝交易账单（业务明细）官方表头 25 列——含「退款批次号/请求号」（退款行的区分维度）。
     * 解析器按表头名映射列位，不依赖固定列序。
     */
    private static final String OFFICIAL_HEADER =
            "支付宝交易号,商户订单号,业务类型,商品名称,创建时间,完成时间,门店编号,门店名称,操作员,终端号,对方账户,"
                    + "订单金额（元）,商家实收（元）,支付宝红包（元）,集分宝（元）,支付宝优惠（元）,商家优惠（元）,"
                    + "券核销金额（元）,券名称,商家红包消费金额（元）,卡消费金额（元）,退款批次号/请求号,服务费（元）,分润（元）,备注";

    @Test
    void parseCsv_extractsAlipayTradeLines() throws Exception {
        String csv = """
                #支付宝业务明细查询
                #类型：业务明细
                支付宝交易号,商户订单号,业务类型,商品名称,创建时间,完成时间,门店编号,门店名称,操作员,终端号,对方账户,订单金额（元）,商家实收（元）
                2024011522001234567890,ORD-ALIPAY-1,交易,汽水,2024-01-15 10:00:00,2024-01-15 10:00:01,,,,,,3.50,3.50
                """;

        List<PlatformBillLine> lines = AlipayBillCsvParser.parseCsv(csv, LocalDate.of(2024, 1, 15));

        assertEquals(1, lines.size());
        assertEquals("ORD-ALIPAY-1", lines.get(0).merchantOrderNo());
        assertEquals(350, lines.get(0).amountCents());
        // tradeType 与微信同口径为 PAY/REFUND/ADJUST，渠道标识在 rawDetail 内
        assertEquals("PAY", lines.get(0).tradeType());
        assertTrue(lines.get(0).rawDetail().contains("ALIPAY"));
        String rawDetail = lines.get(0).rawDetail();
        assertTrue(new ObjectMapper().readTree(rawDetail).isObject());
        assertEquals("ORD-ALIPAY-1",
                new ObjectMapper().readTree(rawDetail).path("merchantOrderNo").asText());
    }

    @Test
    void parseZip_readsCsvFromArchive() throws Exception {
        String csv = """
                支付宝交易号,商户订单号,业务类型,商品名称,创建时间,完成时间,门店编号,门店名称,操作员,终端号,对方账户,订单金额（元）,商家实收（元）
                202401152200999,ORD-ZIP-1,交易,苹果,2024-01-15 11:00:00,2024-01-15 11:00:02,,,,,,5.00,5.00
                """;
        byte[] zip = zipSingleEntry("bill.csv", csv.getBytes(StandardCharsets.UTF_8));

        List<PlatformBillLine> lines = AlipayBillCsvParser.parseDownloadedBytes(zip, LocalDate.of(2024, 1, 15));

        assertEquals(1, lines.size());
        assertEquals("ORD-ZIP-1", lines.get(0).merchantOrderNo());
        assertEquals(500, lines.get(0).amountCents());
    }

    /** 2026-12-30：Content-Encoding gzip 未被 HTTP 层解压时按魔数识别，内层 zip 照常解析。 */
    @Test
    void parseDownloadedBytes_gzipWrappedZip_parses() throws Exception {
        String csv = "支付宝交易号,商户订单号,商家实收（元）,完成时间\n"
                + "2024011522001,ORD-GZIP-1,5.00,2024-01-15 10:00:01\n";
        byte[] zip = zipSingleEntry("bill.csv", csv.getBytes(StandardCharsets.UTF_8));
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (java.util.zip.GZIPOutputStream gz = new java.util.zip.GZIPOutputStream(baos)) {
            gz.write(zip);
        }

        List<PlatformBillLine> lines = AlipayBillCsvParser.parseDownloadedBytes(
                baos.toByteArray(), LocalDate.of(2024, 1, 15),
                "httpStatus=200;contentType=application/zip;contentEncoding=gzip");

        assertEquals(1, lines.size());
        assertEquals("ORD-GZIP-1", lines.get(0).merchantOrderNo());
        assertEquals(500, lines.get(0).amountCents());
    }

    /** 2026-12-30：zip 条目名为 GBK 中文名时 UTF-8 解名 malformed，整包以 GBK 重试。 */
    @Test
    void parseDownloadedBytes_gbkZipEntryName_parsesViaGbkRetry() throws Exception {
        String csv = "支付宝交易号,商户订单号,商家实收（元）,完成时间\n"
                + "2024011522001,ORD-GBKZIP-1,5.00,2024-01-15 10:00:01\n";
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(
                baos, java.nio.charset.Charset.forName("GBK"))) {
            zos.putNextEntry(new ZipEntry("支付宝账单明细.csv"));
            zos.write(csv.getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }

        List<PlatformBillLine> lines = AlipayBillCsvParser.parseDownloadedBytes(
                baos.toByteArray(), LocalDate.of(2024, 1, 15));

        assertEquals(1, lines.size());
        assertEquals("ORD-GBKZIP-1", lines.get(0).merchantOrderNo());
    }

    /** 多文件 + 子目录条目：只读 .csv，非 csv 条目跳过。 */
    @Test
    void parseDownloadedBytes_zipMultiEntrySubdir_readsCsvOnly() throws Exception {
        String csv = "支付宝交易号,商户订单号,商家实收（元）,完成时间\n"
                + "2024011522001,ORD-MULTI-1,5.00,2024-01-15 10:00:01\n";
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(baos)) {
            zos.putNextEntry(new ZipEntry("readme.txt"));
            zos.write("ignore".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("detail/bill.csv"));
            zos.write(csv.getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }

        List<PlatformBillLine> lines = AlipayBillCsvParser.parseDownloadedBytes(
                baos.toByteArray(), LocalDate.of(2024, 1, 15));

        assertEquals(1, lines.size());
        assertEquals("ORD-MULTI-1", lines.get(0).merchantOrderNo());
    }

    /** 损坏 zip 的错误须带诊断元数据（状态/类型/字节/魔数），不带账单内容。 */
    @Test
    void parseDownloadedBytes_corruptZip_errorCarriesDiagnostic() {
        byte[] corrupt = new byte[] {'P', 'K', 3, 4, 1, 2, 3};

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> AlipayBillCsvParser.parseDownloadedBytes(corrupt, LocalDate.of(2024, 1, 15),
                        "httpStatus=200;contentType=application/zip;bytes=7"));

        assertTrue(ex.getMessage().contains("httpStatus=200"), ex.getMessage());
        assertTrue(ex.getMessage().contains("contentType=application/zip"), ex.getMessage());
        assertTrue(ex.getMessage().contains("magic=504b0304"), ex.getMessage());
    }

    /**
     * #25 修（2026-12-10）：GBK 账单在 UTF-8 下连表头都认不出，现在回退 GBK 解码后正常解析。
     * 修复前这里返回空列表 —— 与「当天无流水」不可区分，对账侧看不到任何行还报 MATCHED。
     */
    @Test
    void parseDownloadedBytes_gbkEncodedBill_decodesViaGbkFallback() {
        String csv = "支付宝交易号,商户订单号,商家实收（元）,完成时间\n"
                + "2024011522001234567890,ORD-GBK-1,3.50,2024-01-15 10:00:01\n";
        byte[] gbk = csv.getBytes(java.nio.charset.Charset.forName("GBK"));

        List<PlatformBillLine> lines = AlipayBillCsvParser.parseDownloadedBytes(gbk, LocalDate.of(2024, 1, 15));

        assertEquals(1, lines.size(), "GBK 账单须回退 GBK 后解析出 1 行");
        assertEquals("ORD-GBK-1", lines.get(0).merchantOrderNo());
        assertEquals(350, lines.get(0).amountCents());
    }

    /**
     * #25 修（2026-12-15 改 fail-closed）：两种编码都认不出表头 ⇒ 抛错，绝不返回空列表。
     *
     * <p>原实现（2026-12-10）只记 WARN 返回空，把「账单没读懂」伪装成「当天无流水」——
     * 对账侧落 {@code EMPTY}、调度任务 SUCCESS，运营端无从发现。此处钉死不再回退。</p>
     */
    @Test
    void parseDownloadedBytes_unrecognizedHeader_throws() {
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> AlipayBillCsvParser.parseDownloadedBytes(
                        "garbage,header\n1,2\n".getBytes(StandardCharsets.UTF_8), LocalDate.of(2024, 1, 15)));

        assertTrue(ex.getMessage().contains("header"), "异常须说明表头认不出，实际=" + ex.getMessage());
    }

    /** 空响应体（下载失败/网关返回空）与「当天无流水」不可区分 ⇒ 必须 fail-closed。 */
    @Test
    void parseDownloadedBytes_emptyBody_throws() {
        assertThrows(IllegalStateException.class,
                () -> AlipayBillCsvParser.parseDownloadedBytes(new byte[0], LocalDate.of(2024, 1, 15)));
        assertThrows(IllegalStateException.class,
                () -> AlipayBillCsvParser.parseDownloadedBytes(null, LocalDate.of(2024, 1, 15)));
    }

    /**
     * 下载到的是错误响应体（JSON）而不是账单 ⇒ 抛错。异常只带元数据诊断（日期/字节/魔数），
     * 不带响应体摘要：认不出表头的内容可能就是账单原文，摘要会把账单内容泄进
     * FAILED detail/审计（与损坏 zip 用例同口径）。
     */
    @Test
    void parseDownloadedBytes_jsonErrorBody_throwsWithMetadataOnly() {
        String body = "{\"code\":\"ACQ.BILL_NOT_EXIST\",\"msg\":\"账单不存在\"}";
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> AlipayBillCsvParser.parseDownloadedBytes(bytes, LocalDate.of(2024, 1, 15)));

        assertTrue(ex.getMessage().contains("header unrecognized"), "异常须说明表头认不出，实际=" + ex.getMessage());
        assertTrue(ex.getMessage().contains("bytes=" + bytes.length), "异常须带字节数诊断，实际=" + ex.getMessage());
        assertTrue(ex.getMessage().contains("magic=7b22636f"), "异常须带魔数诊断，实际=" + ex.getMessage());
        assertFalse(ex.getMessage().contains("ACQ.BILL_NOT_EXIST"),
                "异常不得带响应体内容（防账单原文泄进 FAILED detail/审计），实际=" + ex.getMessage());
    }

    /** 压缩包里一个 CSV 都没有 ⇒ 下载到的不是账单，抛错（不得当空账单）。 */
    @Test
    void parseDownloadedBytes_zipWithoutCsv_throws() throws Exception {
        byte[] zip = zipSingleEntry("readme.txt", "not a bill".getBytes(StandardCharsets.UTF_8));

        assertThrows(IllegalStateException.class,
                () -> AlipayBillCsvParser.parseDownloadedBytes(zip, LocalDate.of(2024, 1, 15)));
    }

    /**
     * 2026-12-15：HTML 错误页 = 平台没给账单（零交易日），要能与「账单格式坏了」区分开。
     *
     * <p>生产实测：支付宝无账单时返回 25 字节 {@code <h1>Error</h1> <p>}。若按解析失败处理，
     * 零支付宝交易的日子会天天落 FAILED + 每天 2 封告警；若当空账单静默过，又回到假绿。
     * ⇒ 单独抛 {@link PlatformBillNotProvidedException}，由对账服务按「平台侧无数据」处理。</p>
     */
    @Test
    void parseDownloadedBytes_htmlErrorPage_throwsNotProvided() {
        byte[] body = "<h1>Error</h1> <p>".getBytes(StandardCharsets.UTF_8);

        PlatformBillNotProvidedException ex = assertThrows(PlatformBillNotProvidedException.class,
                () -> AlipayBillCsvParser.parseDownloadedBytes(body, LocalDate.of(2024, 1, 15)));

        assertTrue(ex.preview().contains("Error"), "须保留原始摘要便于回溯，实际=" + ex.preview());
        assertTrue(ex instanceof IllegalStateException, "仍属 fail-closed，既有契约断言不变");
    }

    /** 网关错误页（HTML 但不是平台无账单极简页）必须 fail-closed，不能被当成零交易日。 */
    @Test
    void parseDownloadedBytes_gatewayErrorPage_staysParseFailure() {
        byte[] body = ("<html><head><title>502 Bad Gateway</title></head>"
                + "<body><h1>502 Bad Gateway</h1><p>nginx/1.24.0</p></body></html>")
                .getBytes(StandardCharsets.UTF_8);

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> AlipayBillCsvParser.parseDownloadedBytes(body, LocalDate.of(2024, 1, 15)));

        assertFalse(ex instanceof PlatformBillNotProvidedException,
                "网关错误页不是平台无账单，必须 fail-closed 让对账落 FAILED");
    }

    /** 普通 CSV 认不出表头（格式变更/损坏）仍是解析失败，不能算「平台未提供账单」。 */
    @Test
    void parseDownloadedBytes_plainCsvNoHeader_staysParseFailure() {
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> AlipayBillCsvParser.parseDownloadedBytes(
                        "garbage,header\n1,2\n".getBytes(StandardCharsets.UTF_8), LocalDate.of(2024, 1, 15)));

        assertFalse(ex instanceof PlatformBillNotProvidedException,
                "普通 CSV 读不懂 = 格式问题，不能被当成零交易日放过");
    }

    /**
     * 🔴 反假绿边界：表头认得出、只是没有数据行 = 合法零交易日，仍返回空列表（不算失败）。
     *
     * <p>fail-closed 只针对「读不懂」，不能把真零交易日的对账打成 FAILED。</p>
     */
    @Test
    void parseCsv_headerOnlyZeroRows_returnsEmpty() {
        String csv = OFFICIAL_HEADER + "\n";

        List<PlatformBillLine> lines = AlipayBillCsvParser.parseCsv(csv, LocalDate.of(2024, 1, 15));

        assertTrue(lines.isEmpty(), "表头在、零数据行 = 当天无交易，不得抛错");
    }

    /** #25 修：单行金额非法只跳过该行并计入汇总，不影响同账单其它行（原实现 debug 静默吞）。 */
    @Test
    void parseCsv_badAmountLine_isSkippedOthersIntact() {
        String csv = """
                支付宝交易号,商户订单号,商家实收（元）,完成时间
                2024011522001,ORD-OK-1,3.50,2024-01-15 10:00:01
                2024011522002,ORD-BAD,not-a-number,2024-01-15 10:00:02
                2024011522003,ORD-OK-2,1.00,2024-01-15 10:00:03
                """;

        // 解析丢行 fail-closed：残缺账单整份拒绝。
        assertThrows(IllegalStateException.class,
                () -> AlipayBillCsvParser.parseCsv(csv, LocalDate.of(2024, 1, 15)));
    }

    private static byte[] zipSingleEntry(String name, byte[] content) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(baos)) {
            zos.putNextEntry(new ZipEntry(name));
            zos.write(content);
            zos.closeEntry();
        }
        return baos.toByteArray();
    }

    /**
     * 退款行：填 {@code platformRefundNo}（支付宝「退款批次号/请求号」），金额符号为负；
     * 支付行退款单号必须为 null（唯一键 (recon_id, platform_trade_no, COALESCE(refund_no,'')) 的区分维度）。
     */
    @Test
    void parseCsv_refundLine_carriesRefundNoAndNegativeAmount() {
        String[] pay = new String[25];
        Arrays.fill(pay, "");
        pay[0] = "2024011522001234567890";
        pay[1] = "ORD-ALIPAY-1";
        pay[2] = "交易";
        pay[3] = "汽水";
        pay[4] = "2024-01-15 10:00:00";
        pay[5] = "2024-01-15 10:00:01";
        pay[11] = "3.50";
        pay[12] = "3.50";

        String[] refund = new String[25];
        Arrays.fill(refund, "");
        // 退款行沿用原支付单号（撞键根因），靠退款单号区分
        refund[0] = "2024011522001234567890";
        refund[1] = "ORD-ALIPAY-1";
        refund[2] = "退款";
        refund[3] = "汽水";
        refund[4] = "2024-01-15 12:00:00";
        refund[5] = "2024-01-15 12:00:01";
        refund[11] = "2.00";
        refund[12] = "2.00";
        refund[21] = "R202401150001";

        String csv = OFFICIAL_HEADER + "\n" + String.join(",", pay) + "\n" + String.join(",", refund);

        List<PlatformBillLine> lines = AlipayBillCsvParser.parseCsv(csv, LocalDate.of(2024, 1, 15));

        assertEquals(2, lines.size());
        assertEquals(350, lines.get(0).amountCents());
        assertNull(lines.get(0).platformRefundNo(), "支付行不得带退款单号");
        assertEquals(-200, lines.get(1).amountCents());
        assertEquals("R202401150001", lines.get(1).platformRefundNo());
    }

    /** 自由文本（商品名称/备注）含逗号且带引号：金额列仍须读对（朴素切分会读错列 ⇒ 假差异/假平账）。 */
    @Test
    void parseCsv_quotedFreeTextWithComma_keepsAmountColumn() {
        String[] row = new String[25];
        Arrays.fill(row, "");
        row[0] = "2024011522001234567890";
        row[1] = "ORD-ALIPAY-QUOTED";
        row[2] = "交易";
        row[3] = "\"汽水,大瓶\"";
        row[4] = "2024-01-15 10:00:00";
        row[5] = "2024-01-15 10:00:01";
        row[11] = "3.50";
        row[12] = "3.50";
        row[24] = "\"备注,含逗号\"";

        String csv = OFFICIAL_HEADER + "\n" + String.join(",", row);

        List<PlatformBillLine> lines = AlipayBillCsvParser.parseCsv(csv, LocalDate.of(2024, 1, 15));

        assertEquals(1, lines.size());
        assertEquals("ORD-ALIPAY-QUOTED", lines.get(0).merchantOrderNo());
        assertEquals(350, lines.get(0).amountCents());
    }

    /** 列数与表头不符（自由文本逗号未加引号）：整行 WARN + 计数，不产出错位金额，同账单其它行不受影响。 */
    @Test
    void parseCsv_columnCountMismatch_skipsRowWithoutMisalignedAmount() {
        String[] good = new String[25];
        Arrays.fill(good, "");
        good[0] = "2024011522001234567890";
        good[1] = "ORD-ALIPAY-OK";
        good[2] = "交易";
        good[3] = "汽水";
        good[4] = "2024-01-15 10:00:00";
        good[5] = "2024-01-15 10:00:01";
        good[11] = "3.50";
        good[12] = "3.50";
        String goodRow = String.join(",", good);
        String badRow = goodRow.replace("ORD-ALIPAY-OK", "ORD-ALIPAY-BAD").replace("汽水", "汽水,大瓶");

        String csv = OFFICIAL_HEADER + "\n" + goodRow + "\n" + badRow;

        assertThrows(IllegalStateException.class,
                () -> AlipayBillCsvParser.parseCsv(csv, LocalDate.of(2024, 1, 15)));
    }

    @Test
    void parseCsv_blankPlatformTradeNo_fallsBackToMerchantOrderNo() {
        String[] row = new String[25];
        Arrays.fill(row, "");
        row[0] = "";
        row[1] = "ORD-ALIPAY-BLANK";
        row[2] = "交易";
        row[5] = "2024-01-15 10:00:01";
        row[11] = "3.50";
        row[12] = "3.50";
        String csv = OFFICIAL_HEADER + "\n" + String.join(",", row) + "\n";

        List<PlatformBillLine> lines = AlipayBillCsvParser.parseCsv(csv, LocalDate.of(2024, 1, 15));

        assertEquals(1, lines.size());
        assertEquals("ORD-ALIPAY-BLANK", lines.get(0).platformTradeNo(),
                "平台交易号为空时回退商户单号，空串会在下游唯一键碰撞");
    }

    @Test
    void parseCsv_netOnlyWithFee_grossesUpAndKeepsSignedFee() {
        String csv = """
                支付宝交易号,商户订单号,业务类型,商家实收（元）,服务费（元）,完成时间
                2024011522001,ORD-NET,交易,3.48,0.02,2024-01-15 10:00:01
                2024011522001,ORD-NET,退款,-3.48,-0.02,2024-01-15 11:00:01
                """;
        List<PlatformBillLine> lines = AlipayBillCsvParser.parseCsv(csv, LocalDate.of(2024, 1, 15));
        assertEquals(350, lines.get(0).amountCents(), "实收+服务费=毛额，防手续费双扣");
        assertEquals(2L, lines.get(0).feeCents());
        // 退款毛额同样 = 实收+带符号服务费（-348 + -2 = -350），与支付毛额对称
        assertEquals(-350, lines.get(1).amountCents());
        assertEquals(-2L, lines.get(1).feeCents(), "退款服务费带符号净额");
    }

    @Test
    void parseCsv_negativeAdjustRow_notClassifiedRefund() {
        String csv = """
                支付宝交易号,商户订单号,业务类型,订单金额（元）,完成时间
                2024011522009,ORD-ADJ,扣费,-1.00,2024-01-15 10:00:01
                """;
        List<PlatformBillLine> lines = AlipayBillCsvParser.parseCsv(csv, LocalDate.of(2024, 1, 15));
        assertEquals(-100, lines.get(0).amountCents());
        assertNull(lines.get(0).platformRefundNo());
        assertTrue(lines.get(0).rawDetail().contains("ADJUST"));
    }
}
