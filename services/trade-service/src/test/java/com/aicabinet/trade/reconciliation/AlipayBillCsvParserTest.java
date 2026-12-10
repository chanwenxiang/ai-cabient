package com.aicabinet.trade.reconciliation;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import java.io.ByteArrayOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class AlipayBillCsvParserTest {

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
        assertEquals("ALIPAY", lines.get(0).tradeType());
        String rawDetail = lines.get(0).rawDetail();
        assertTrue(new ObjectMapper().readTree(rawDetail).isTextual());
        assertEquals("2024011522001234567890,ORD-ALIPAY-1,交易,汽水,2024-01-15 10:00:00,2024-01-15 10:00:01,,,,,,3.50,3.50",
                new ObjectMapper().readTree(rawDetail).asText());
    }

    @Test
    void parseZip_readsCsvFromArchive() throws Exception {
        String csv = """
                支付宝交易号,商户订单号,业务类型,商品名称,创建时间,完成时间,门店编号,门店名称,操作员,终端号,对方账户,订单金额（元）,商家实收（元）
                202401152200999,ORD-ZIP-1,交易,苹果,2024-01-15 11:00:00,2024-01-15 11:00:02,,,,,,5.00,5.00
                """;
        byte[] zip = zipSingleCsv("bill.csv", csv.getBytes(StandardCharsets.UTF_8));

        List<PlatformBillLine> lines = AlipayBillCsvParser.parseDownloadedBytes(zip, LocalDate.of(2024, 1, 15));

        assertEquals(1, lines.size());
        assertEquals("ORD-ZIP-1", lines.get(0).merchantOrderNo());
        assertEquals(500, lines.get(0).amountCents());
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

    /** #25 修：两种编码都认不出表头时仍返回空（由 WARN 留痕），不得抛错影响对账主流程。 */
    @Test
    void parseDownloadedBytes_unrecognizedHeader_returnsEmpty() {
        List<PlatformBillLine> lines = AlipayBillCsvParser.parseDownloadedBytes(
                "garbage,header\n1,2\n".getBytes(StandardCharsets.UTF_8), LocalDate.of(2024, 1, 15));

        assertTrue(lines.isEmpty());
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

        List<PlatformBillLine> lines = AlipayBillCsvParser.parseCsv(csv, LocalDate.of(2024, 1, 15));

        assertEquals(2, lines.size());
        assertEquals("ORD-OK-1", lines.get(0).merchantOrderNo());
        assertEquals("ORD-OK-2", lines.get(1).merchantOrderNo());
    }

    private static byte[] zipSingleCsv(String name, byte[] content) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(baos)) {
            zos.putNextEntry(new ZipEntry(name));
            zos.write(content);
            zos.closeEntry();
        }
        return baos.toByteArray();
    }
}
