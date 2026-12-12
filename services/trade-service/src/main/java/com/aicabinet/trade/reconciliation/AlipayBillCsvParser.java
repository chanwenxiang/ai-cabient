package com.aicabinet.trade.reconciliation;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.aicabinet.trade.util.YuanFen;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

public final class AlipayBillCsvParser {

    private static final Logger log = LoggerFactory.getLogger(AlipayBillCsvParser.class);
    private static final DateTimeFormatter FINISH_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    /** 支付宝对账 zip：限制条目数与单文件体积，防止 zip bomb / 路径穿越 */
    private static final int MAX_ZIP_ENTRIES = 32;
    private static final long MAX_ENTRY_UNCOMPRESSED_BYTES = 32L * 1024 * 1024;

    private AlipayBillCsvParser() {}

    public static List<PlatformBillLine> parseDownloadedBytes(byte[] data, LocalDate billDate) {
        if (data == null || data.length == 0) {
            return List.of();
        }
        if (data.length >= 2 && data[0] == 'P' && data[1] == 'K') {
            return parseZip(data, billDate);
        }
        return parseCsvBytes(data, billDate);
    }

    static List<PlatformBillLine> parseZip(byte[] zipBytes, LocalDate billDate) {
        List<PlatformBillLine> all = new ArrayList<>();
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
            ZipEntry entry;
            int entryCount = 0;
            while ((entry = zis.getNextEntry()) != null) {
                entryCount++;
                if (entryCount > MAX_ZIP_ENTRIES) {
                    throw new IllegalStateException("alipay bill zip has too many entries");
                }
                String name = entry.getName() == null ? "" : entry.getName().replace('\\', '/');
                if (!name.contains("..") && !name.startsWith("/") && !entry.isDirectory()
                        && name.toLowerCase(Locale.ROOT).endsWith(".csv")) {
byte[] csvBytes = readZipEntryBounded(zis, MAX_ENTRY_UNCOMPRESSED_BYTES);
                    all.addAll(parseCsvBytes(csvBytes, billDate));
                }
            }
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("failed to unzip alipay bill", e);
        }
        return all;
    }

    private static byte[] readZipEntryBounded(ZipInputStream zis, long maxBytes) throws IOException {
        byte[] buf = new byte[8192];
        int read;
        long total = 0;
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        while ((read = zis.read(buf)) >= 0) {
            total += read;
            if (total > maxBytes) {
                throw new IllegalStateException("alipay bill zip entry exceeds size limit");
            }
            out.write(buf, 0, read);
        }
        return out.toByteArray();
    }

/** 支付宝对账单常见编码：新版 UTF-8，历史文件 GBK（中文表头在 UTF-8 下不可读）。 */
    private static final java.nio.charset.Charset GBK = java.nio.charset.Charset.forName("GBK");

    public static List<PlatformBillLine> parseCsv(String csv, LocalDate billDate) {
        return parseCsv(csv, billDate, "UTF-8");
    }

    static List<PlatformBillLine> parseCsv(String csv, LocalDate billDate, String encoding) {
        String[] lines = csv.replace("\uFEFF", "").split("\n");
        CsvHeader header = locateHeader(lines);
        if (header == null) {
            // 表头认不出：整份账单会被当成空账单，与「当天无流水」不可区分（#25 假绿根因）
            log.warn("alipay bill header not found encoding={} lines={}", encoding, lines.length);
            return new ArrayList<>();
        }
        ZoneId zone = ZONE;
        List<PlatformBillLine> result = new ArrayList<>();
        int dataRows = 0;
        int skipped = 0;
        int failed = 0;
        int columnMismatch = 0;
        for (int i = header.headerIdx() + 1; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            dataRows++;
            String[] cols = splitCsvLine(line);
            if (cols.length != header.columnCount()) {
                // 列数与表头不符 ⇒ 列位已不可信，继续解析只会产出错位金额（假差异/假平账）：
                // 整行 WARN + 计数，不产出明细行。
                columnMismatch++;
                log.warn("skip alipay bill line (column count mismatch): billDate={}, lineNo={}, cols={}, headerCols={}, line={}",
                        billDate, i + 1, cols.length, header.columnCount(), line);
                continue;
            }
            try {
                PlatformBillLine parsed = parseDataLine(line, cols, header, billDate, i + 1);
                if (parsed == null) {
                    skipped++;
                } else {
                    result.add(parsed);
                }
            } catch (RuntimeException e) {
                failed++;
                log.warn("skip alipay bill line #{}: {}", i + 1, e.toString());
            }
        }
        if (failed > 0 || columnMismatch > 0) {
            log.warn("alipay bill parse finished with failures encoding={} date={} rows={} parsed={} skipped={} failed={} columnMismatch={}",
                    encoding, billDate, dataRows, result.size(), skipped, failed, columnMismatch);
        } else {
            log.info("alipay bill parsed encoding={} date={} rows={} parsed={} skipped={}",
                    encoding, billDate, dataRows, result.size(), skipped);
        }
        return result;
    }

    /**
     * #25（2026-12-10）：按 UTF-8 解析，表头认不出时回退 GBK。
     *
     * <p>只有「UTF-8 下连表头都找不到」才回退——正常 UTF-8 账单（含零交易日）不会二次解析。
     * 两种编码都认不出表头时记 WARN（账单格式变更/文件损坏），不冒充空账单继续对账。</p>
     */
    private static List<PlatformBillLine> parseCsvBytes(byte[] data, LocalDate billDate) {
        String utf8Csv = new String(data, StandardCharsets.UTF_8);
        List<PlatformBillLine> utf8Lines = parseCsv(utf8Csv, billDate, "UTF-8");
        if (!utf8Lines.isEmpty() || hasHeader(utf8Csv)) {
            return utf8Lines;
        }
        String gbkCsv = new String(data, GBK);
        if (!hasHeader(gbkCsv)) {
            log.warn("alipay bill header unrecognized in UTF-8 and GBK date={} bytes={}", billDate, data.length);
            return utf8Lines;
        }
        List<PlatformBillLine> gbkLines = parseCsv(gbkCsv, billDate, "GBK");
        log.warn("alipay bill decoded as GBK date={} lines={}", billDate, gbkLines.size());
        return gbkLines;
    }

    private static boolean hasHeader(String csv) {
        return locateHeader(csv.replace("\uFEFF", "").split("\n")) != null;
    }

    private static CsvHeader locateHeader(String[] lines) {
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            if (!line.startsWith("#") && !line.isEmpty()
                    && (line.contains("商户订单号") || line.contains("支付宝交易号"))) {
                CsvHeader header = parseHeaderColumns(i, line);
                if (header != null) {
                    return header;
                }
            }
        }
        return null;
    }

    private static CsvHeader parseHeaderColumns(int headerIdx, String line) {
        int platformCol = -1;
        int merchantCol = -1;
        int amountCol = -1;
        int finishCol = -1;
        int bizTypeCol = -1;
        int refundNoCol = -1;
        String[] headers = splitCsvLine(line);
        for (int c = 0; c < headers.length; c++) {
            String h = headers[c].trim();
            if (h.contains("支付宝交易号")) {
                platformCol = c;
            } else if (h.contains("商户订单号")) {
                merchantCol = c;
            } else if (h.contains("商家实收")) {
                amountCol = c;
            } else if (h.contains("订单金额") && amountCol < 0) {
                amountCol = c;
            } else if (h.contains("完成时间")) {
                finishCol = c;
            } else if (h.contains("业务类型")) {
                bizTypeCol = c;
            } else if (h.contains("退款批次号") || h.contains("退款请求号")) {
                refundNoCol = c;
            }
        }
        if (merchantCol < 0) {
            return null;
        }
        return new CsvHeader(headerIdx, platformCol, merchantCol, amountCol, finishCol,
                bizTypeCol, refundNoCol, headers.length);
    }

private static PlatformBillLine parseDataLine(String line, String[] cols, CsvHeader header,
                                              LocalDate billDate, int lineNo) {
        String merchantOrderNo = cols[header.merchantCol()].trim();
        if (merchantOrderNo.isEmpty()) {
            return null;
        }
        String platformTradeNo = header.platformCol() >= 0
                ? cols[header.platformCol()].trim()
                : merchantOrderNo;
        long amountCents = parseYuan(header.amountCol() >= 0 ? cols[header.amountCol()].trim() : "0");
        Instant tradeTime = resolveTradeTime(cols, header.finishCol(), billDate, ZONE);
        // 退款行：账单自带的负号或「业务类型」退款标识任一命中即判退款，金额统一归负（现金流出）。
        boolean refund = isRefundRow(cols, header, amountCents);
        if (refund) {
            amountCents = -Math.abs(amountCents);
        }
        String platformRefundNo = parseRefundNo(cols, header, refund);
        if (refund && platformRefundNo == null) {
            // 与微信同口径：退款单号是 (recon_id, platform_trade_no, COALESCE(refund_no,'')) 唯一键的区分维度，
            // 缺失时同笔交易当日退款会撞键整日回滚，必须可见而不是静默。
            log.warn("alipay refund line without refund no: billDate={}, lineNo={}, platformTradeNo={}, line={}",
                    billDate, lineNo, platformTradeNo, line);
        }
        // CB-020③：支付宝账单手续费列未映射（表头动态），置 null 走估算兜底；接入时在此补列位
        return new PlatformBillLine(
                platformTradeNo, merchantOrderNo, amountCents, tradeTime, "ALIPAY", null,
                PlatformBillLine.jsonRawDetail(line), platformRefundNo
        );
    }

    /** 退款行判据：金额已是负数，或「业务类型」列含「退款」。 */
    private static boolean isRefundRow(String[] cols, CsvHeader header, long amountCents) {
        if (amountCents < 0) {
            return true;
        }
        return header.bizTypeCol() >= 0 && cols[header.bizTypeCol()].contains("退款");
    }

    /** 退款单号（支付宝「退款批次号/请求号」列）；非退款行归一为 null，与微信口径一致。 */
    private static String parseRefundNo(String[] cols, CsvHeader header, boolean refund) {
        if (!refund || header.refundNoCol() < 0) {
            return null;
        }
        String value = cols[header.refundNoCol()].trim();
        return value.isEmpty() ? null : value;
    }

    /**
     * 引号感知切分（RFC4180：字段以引号开头时其内逗号不分隔、{@code ""} 为转义引号）。
     *
     * <p>金额列在商品名称/备注等自由文本之后，朴素逗号切分会让含逗号的自由文本把
     * 金额读错列（假差异/假平账）。自写而非引依赖，保留末尾空列（对齐旧实现）。
     * 引号只在<b>字段开头</b>才当分隔符——字段中间出现的孤立引号按字面处理，避免把后续列整段吞掉。</p>
     */
    private static String[] splitCsvLine(String line) {
        List<String> values = new ArrayList<>();
        StringBuilder value = new StringBuilder();
        boolean quoted = false;
        boolean fieldStart = true;
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (ch == '"' && fieldStart && !quoted) {
                quoted = true;
                fieldStart = false;
            } else if (ch == '"' && quoted) {
                if (i + 1 < line.length() && line.charAt(i + 1) == '"') {
                    value.append('"');
                    i++;
                } else {
                    quoted = false;
                }
            } else if (ch == ',' && !quoted) {
                values.add(value.toString());
                value.setLength(0);
                fieldStart = true;
            } else {
                value.append(ch);
                fieldStart = false;
            }
        }
        values.add(value.toString());
        return values.toArray(new String[0]);
    }

    private static Instant resolveTradeTime(String[] cols, int finishCol, LocalDate billDate, ZoneId zone) {
        Instant tradeTime = billDate.atStartOfDay(zone).toInstant();
        if (finishCol >= 0 && cols.length > finishCol && !cols[finishCol].isBlank()) {
            return LocalDateTime.parse(cols[finishCol].trim(), FINISH_TIME)
                    .atZone(zone).toInstant();
        }
        return tradeTime;
    }

    private record CsvHeader(int headerIdx, int platformCol, int merchantCol, int amountCol, int finishCol,
                             int bizTypeCol, int refundNoCol, int columnCount) {}

    private static long parseYuan(String yuan) {
        if (yuan == null || yuan.isBlank()) {
            return 0L;
        }
        return YuanFen.toCents(new BigDecimal(yuan.trim()));
    }
}
