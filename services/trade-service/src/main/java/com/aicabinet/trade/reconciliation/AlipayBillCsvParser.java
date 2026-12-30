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
    private static final long MAX_TOTAL_UNCOMPRESSED_BYTES = 64L * 1024 * 1024;

    private AlipayBillCsvParser() {}

    /**
     * 解析下载到的账单字节（zip 或裸 CSV）。
     *
     * <p>🔴 2026-12-15 fail-closed：空响应体、压缩包里没有 CSV、两种编码都认不出表头，
     * 一律抛 {@link IllegalStateException}——它们与「当天真的没有流水」在下游
     * （{@code ReconciliationService} 落 {@code EMPTY} + 调度任务 SUCCESS）完全不可区分，
     * 静默返回空列表等于把「账单没读懂」伪装成「核对通过」。显性失败会由
     * {@code runDaily} 落 {@code FAILED} 行并告警，运营看得见。
     * 「表头认得出但零数据行」仍然是合法空账单（当天无交易），照常返回空列表。</p>
     */
    public static List<PlatformBillLine> parseDownloadedBytes(byte[] data, LocalDate billDate) {
        return parseDownloadedBytes(data, billDate, null);
    }

    /**
     * @param diagnostic 下载侧诊断（HTTP 状态/Content-Type/Content-Encoding/字节数），
     *                   只允许这类元数据，绝不传下载 URL（query 含 token）或账单内容；
     *                   拼进异常消息后落对账 FAILED detail/审计，运营可定位是渠道给了什么。
     */
    public static List<PlatformBillLine> parseDownloadedBytes(byte[] data, LocalDate billDate,
                                                              String diagnostic) {
        String diag = diagnostic == null || diagnostic.isBlank() ? "" : " [" + diagnostic + "]";
        if (data == null || data.length == 0) {
            throw new IllegalStateException("alipay bill download is empty for date=" + billDate + diag
                    + " — 空响应体与「当天无流水」不可区分，拒绝冒充空账单");
        }
        // gzip 魔数 1f 8b：渠道/CDN 以 Content-Encoding: gzip 返回而 HTTP 层未自动解压时，
        // 此前整包被当 CSV/错误页解析。按魔数识别（不信 Content-Type），限长解压后递归
        // （内层可能是 zip 或裸 CSV）。
        if (data.length >= 2 && (data[0] & 0xFF) == 0x1F && (data[1] & 0xFF) == 0x8B) {
            byte[] inflated = gunzipBounded(data, billDate, diag);
            return parseDownloadedBytes(inflated, billDate,
                    (diagnostic == null ? "" : diagnostic + ";") + "gzipInflatedBytes=" + inflated.length);
        }
        if (data.length >= 2 && data[0] == 'P' && data[1] == 'K') {
            return parseZip(data, billDate, diag);
        }
        // 2026-12-15：平台没给账单（零交易日/账单未生成）与「账单格式坏了 / 网关错误页」分开。
        // 实测支付宝无账单时返回 25 字节 `<h1>Error</h1> <p>`；若按解析失败处理，零支付宝交易的
        // 日子会天天落 FAILED + 告警（每天 2 封），真问题被噪音埋掉。
        // 🔴 2026-12-15 技术债收口：原实现把所有 HTML/XML 都判成「平台未提供账单」，
        // 网关 502/认证失败等错误页也会被当成零交易日 EMPTY 静默放过（假绿）。现只认
        // 支付宝实测的极简无账单页（短小 + 去标签后正文就是 Error）；其它 HTML/XML 仍 fail-closed。
        String text = new String(data, StandardCharsets.UTF_8);
        if (looksLikeAlipayNoBillPage(text, data.length)) {
            throw new PlatformBillNotProvidedException(
                    "alipay bill download is platform no-bill page for date=" + billDate
                            + " bytes=" + data.length, preview(text));
        }
        if (looksLikeMarkup(text)) {
            throw new IllegalStateException("alipay bill download is markup (gateway error page / not a bill): date="
                    + billDate + " bytes=" + data.length + diag + " preview=" + preview(text));
        }
        return parseCsvBytes(data, billDate, diag);
    }

    /** 支付宝「当日无账单」实测响应：25 字节极简页，去标签后正文只有 Error。 */
    private static final int MAX_NO_BILL_PAGE_BYTES = 128;

    /**
     * 是否支付宝「平台未提供账单」的极简页。
     *
     * <p>判据刻意收紧（只看字节上限 + 可见正文 == error）：网关/代理错误页（502 Bad Gateway、
     * nginx、认证失败页等）同样是 HTML，但内容更长或正文不是 Error，必须落回
     * {@link IllegalStateException} 由对账服务记 FAILED 并告警，不能被当成零交易日。</p>
     */
    private static boolean looksLikeAlipayNoBillPage(String text, int byteLength) {
        if (!looksLikeMarkup(text) || byteLength > MAX_NO_BILL_PAGE_BYTES) {
            return false;
        }
        String visible = text.replaceAll("<[^>]*>", " ")
                .replace("&nbsp;", " ")
                .trim();
        return visible.equalsIgnoreCase("error");
    }

    /** 下载到的内容是否像 HTML/XML（错误页、网关提示页），而不是账单 CSV。 */
    private static boolean looksLikeMarkup(String text) {
        if (text == null) {
            return false;
        }
        String t = text.trim().toLowerCase(Locale.ROOT);
        if (t.isEmpty()) {
            return false;
        }
        return t.startsWith("<") || t.contains("<html") || t.contains("<h1") || t.contains("<?xml");
    }

    static List<PlatformBillLine> parseZip(byte[] zipBytes, LocalDate billDate) {
        return parseZip(zipBytes, billDate, "");
    }

    /**
     * 解 zip（多文件/子目录条目均可，只读 .csv）。
     *
     * <p>2026-12-30 验收：审计只有一句 {@code failed to unzip alipay bill}，无从定位。
     * ① 条目名编码：ZipInputStream 默认 UTF-8，支付宝 zip 条目名若为 GBK 中文名，
     * getNextEntry 抛 IllegalArgumentException（malformed）——先 UTF-8、失败整包以 GBK 重试；
     * ② 失败消息带 date/bytes/魔数/条目计数/cause 类型 + 下载诊断（状态/Content-Type），
     * 不带条目名、下载 URL 与账单内容。</p>
     */
    static List<PlatformBillLine> parseZip(byte[] zipBytes, LocalDate billDate, String diag) {
        try {
            return parseZipWithCharset(zipBytes, billDate, diag, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException malformedEntryName) {
            log.warn("alipay bill zip entry name not UTF-8, retry GBK date={} bytes={}",
                    billDate, zipBytes.length);
            try {
                return parseZipWithCharset(zipBytes, billDate, diag, GBK);
            } catch (IllegalArgumentException e) {
                throw unzipFailure(zipBytes, billDate, diag, e);
            }
        }
    }

    private static IllegalStateException unzipFailure(byte[] zipBytes, LocalDate billDate,
                                                      String diag, Exception cause) {
        return new IllegalStateException("failed to unzip alipay bill date=" + billDate
                + " bytes=" + zipBytes.length + " magic=" + magicHex(zipBytes)
                + " cause=" + cause.getClass().getSimpleName() + diag, cause);
    }

    private static String magicHex(byte[] data) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(4, data.length); i++) {
            sb.append(String.format("%02x", data[i] & 0xFF));
        }
        return sb.toString();
    }

    private static byte[] gunzipBounded(byte[] data, LocalDate billDate, String diag) {
        try (java.util.zip.GZIPInputStream gz = new java.util.zip.GZIPInputStream(
                new ByteArrayInputStream(data))) {
            byte[] inflated = gz.readNBytes((int) MAX_TOTAL_UNCOMPRESSED_BYTES + 1);
            if (inflated.length > MAX_TOTAL_UNCOMPRESSED_BYTES) {
                throw new IllegalStateException("alipay bill gzip exceeds size limit date="
                        + billDate + diag);
            }
            return inflated;
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("failed to gunzip alipay bill date=" + billDate
                    + " bytes=" + data.length + " magic=" + magicHex(data)
                    + " cause=" + e.getClass().getSimpleName() + diag, e);
        }
    }

    private static List<PlatformBillLine> parseZipWithCharset(
            byte[] zipBytes, LocalDate billDate, String diag, java.nio.charset.Charset entryNameCharset) {
        List<PlatformBillLine> all = new ArrayList<>();
        int csvEntries = 0;
        int entryCount = 0;
        long totalUncompressed = 0;
        try (ZipInputStream zis = new ZipInputStream(
                new ByteArrayInputStream(zipBytes), entryNameCharset)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                entryCount++;
                if (entryCount > MAX_ZIP_ENTRIES) {
                    throw new IllegalStateException("alipay bill zip has too many entries date="
                            + billDate + " bytes=" + zipBytes.length + diag);
                }
                String name = entry.getName() == null ? "" : entry.getName().replace('\\', '/');
                if (!name.contains("..") && !name.startsWith("/") && !entry.isDirectory()
                        && name.toLowerCase(Locale.ROOT).endsWith(".csv")) {
                    csvEntries++;
                    // 单条目上限之外再限总量：32 条目 × 32MB 仍可撑爆内存。
                    long remaining = MAX_TOTAL_UNCOMPRESSED_BYTES - totalUncompressed;
                    if (remaining <= 0) {
                        throw new IllegalStateException("alipay bill zip exceeds total size limit date="
                                + billDate + diag);
                    }
                    byte[] csvBytes = readZipEntryBounded(zis,
                            Math.min(MAX_ENTRY_UNCOMPRESSED_BYTES, remaining));
                    totalUncompressed += csvBytes.length;
                    all.addAll(parseCsvBytes(csvBytes, billDate, diag));
                }
            }
        } catch (IllegalStateException | IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("failed to unzip alipay bill date=" + billDate
                    + " bytes=" + zipBytes.length + " magic=" + magicHex(zipBytes)
                    + " entries=" + entryCount + " csvEntries=" + csvEntries
                    + " cause=" + e.getClass().getSimpleName() + diag, e);
        }
        // 多 CSV（业务明细+账务明细等）同一交易可能在两份文件重复出现：
        // 完全相同的行去重，键同金额异则整包拒绝，防重复计入平台总额。
        java.util.Map<String, PlatformBillLine> deduped = new java.util.LinkedHashMap<>();
        for (PlatformBillLine line : all) {
            String key = String.valueOf(line.platformTradeNo()) + "|"
                    + String.valueOf(line.platformRefundNo()) + "|"
                    + String.valueOf(line.merchantOrderNo());
            PlatformBillLine prior = deduped.putIfAbsent(key, line);
            if (prior != null && prior.amountCents() != line.amountCents()) {
                throw new IllegalStateException("alipay bill duplicate line amount conflict date="
                        + billDate + " merchantOrderNo=" + line.merchantOrderNo());
            }
        }
        all = new ArrayList<>(deduped.values());
        if (csvEntries == 0) {
            // 压缩包里一个 CSV 都没有（或 PK 开头但根本不是 zip/截断）⇒ 不是账单，不是「当天无流水」。
            throw new IllegalStateException("alipay bill zip has no csv entry for date=" + billDate
                    + " bytes=" + zipBytes.length + " magic=" + magicHex(zipBytes)
                    + " entries=" + entryCount + diag
                    + " — 压缩包内没有账单明细文件，拒绝冒充空账单");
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

    /**
     * 解析账单 CSV 文本。
     *
     * <p>🔴 表头认不出时抛 {@link IllegalStateException}（2026-12-15 起）：认不出表头说明
     * 这份文件不是账单（格式变更/损坏/错误响应体），继续当空账单会让对账落 {@code EMPTY}。
     * 「表头认得出、只是没有数据行」才是合法的零交易日。</p>
     */
    static List<PlatformBillLine> parseCsv(String csv, LocalDate billDate, String encoding) {
        String[] lines = csv.replace("\uFEFF", "").split("\n");
        CsvHeader header = locateHeader(lines);
        if (header == null) {
            // 表头认不出：整份账单会被当成空账单，与「当天无流水」不可区分（#25 假绿根因）
            log.warn("alipay bill header not found encoding={} lines={}", encoding, lines.length);
            throw new IllegalStateException("alipay bill header not recognized (encoding=" + encoding
                    + ", lines=" + lines.length + ")"
                    + " — 认不出表头与「当天无流水」不可区分，拒绝冒充空账单");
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
                log.warn("skip alipay bill line (column count mismatch): billDate={}, lineNo={}, cols={}, headerCols={}",
                        billDate, i + 1, cols.length, header.columnCount());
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
        if (failed > 0 || columnMismatch > 0 || skipped > 0) {
            // 解析丢行 fail-closed：残缺账单继续对账可抵消台账差额假 MATCHED。
            throw new IllegalStateException("alipay bill parse incomplete encoding=" + encoding
                    + " date=" + billDate + " rows=" + dataRows + " parsed=" + result.size()
                    + " skipped=" + skipped + " failed=" + failed
                    + " columnMismatch=" + columnMismatch + " — 拒绝用残缺账单对账");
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
     * 🔴 两种编码都认不出表头时抛错（2026-12-15 起，原实现记 WARN 后返回空列表）：
     * 账单格式变更/文件损坏/下载到错误响应体时，空列表会被对账侧当成「当天无流水」落
     * {@code EMPTY}，与真零交易日完全不可区分。</p>
     */
    private static List<PlatformBillLine> parseCsvBytes(byte[] data, LocalDate billDate, String diag) {
        String utf8Csv = new String(data, StandardCharsets.UTF_8);
        if (hasHeader(utf8Csv)) {
            return parseCsv(utf8Csv, billDate, "UTF-8");
        }
        String gbkCsv = new String(data, GBK);
        if (!hasHeader(gbkCsv)) {
            log.warn("alipay bill header unrecognized in UTF-8 and GBK date={} bytes={}", billDate, data.length);
            // 不带 preview：认不出表头的内容可能就是账单原文，错误信息只带元数据诊断。
            throw new IllegalStateException("alipay bill header unrecognized in UTF-8 and GBK date=" + billDate
                    + " bytes=" + data.length + " magic=" + magicHex(data) + diag
                    + " — 认不出表头与「当天无流水」不可区分，拒绝冒充空账单");
        }
        List<PlatformBillLine> gbkLines = parseCsv(gbkCsv, billDate, "GBK");
        log.warn("alipay bill decoded as GBK date={} lines={}", billDate, gbkLines.size());
        return gbkLines;
    }

    /** 异常消息里的响应体摘要：压成单行、截断，便于运营从日志/FAILED 行看出下载到的到底是什么。 */
    private static String preview(String csv) {
        if (csv == null) {
            return "(null)";
        }
        String flat = csv.replaceAll("\\s+", " ").trim();
        return flat.length() <= 200 ? flat : flat.substring(0, 200) + "…";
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
        int feeCol = -1;
        int netAmountCol = -1;
        String[] headers = splitCsvLine(line);
        for (int c = 0; c < headers.length; c++) {
            String h = headers[c].trim();
            if (h.contains("支付宝交易号")) {
                platformCol = c;
            } else if (h.contains("商户订单号")) {
                merchantCol = c;
            } else if (h.contains("商家实收")) {
                // 实收是扣费后净额：作平台总额会与台账毛额差出手续费，
                // 再记渠道费等于双扣。只作无毛额列时的回落（毛额=实收+服务费）。
                netAmountCol = c;
            } else if (h.contains("订单金额") || h.contains("交易金额")) {
                amountCol = c;
            } else if (h.contains("服务费") || h.contains("手续费")) {
                feeCol = c;
            } else if (h.contains("完成时间")) {
                finishCol = c;
            } else if (h.contains("业务类型")) {
                bizTypeCol = c;
            } else if (h.contains("退款批次号") || h.contains("退款请求号")) {
                refundNoCol = c;
            }
        }
        // 无金额列的表头不是可对账账单：旧实现 amountCol=-1 时每行金额按 0 解析，
        // 台账也为 0 时会假平账。认不出金额列即认不出表头，fail-closed。
        if (merchantCol < 0 || (amountCol < 0 && netAmountCol < 0)) {
            return null;
        }
        return new CsvHeader(headerIdx, platformCol, merchantCol, amountCol, finishCol,
                bizTypeCol, refundNoCol, headers.length, feeCol, netAmountCol);
    }

private static PlatformBillLine parseDataLine(String line, String[] cols, CsvHeader header,
                                              LocalDate billDate, int lineNo) {
        String merchantOrderNo = cols[header.merchantCol()].trim();
        if (merchantOrderNo.isEmpty()) {
            return null;
        }
        String platformCell = header.platformCol() >= 0 ? cols[header.platformCol()].trim() : "";
        // 平台交易号列存在但单元格为空同样回退商户单号：空串会让多行在下游
        // 唯一键上互相碰撞/误判重复。
        String platformTradeNo = platformCell.isEmpty() ? merchantOrderNo : platformCell;
        // 服务费带符号保留：退款行服务费为负（退回），取绝对值会把日手续费
        // 总额虚增、与实结双扣。支付行正、退款行负，聚合自然净额。
        Long feeCents = header.feeCol() >= 0 && !cols[header.feeCol()].isBlank()
                ? parseYuan(cols[header.feeCol()].trim()) : null;
        long amountCents;
        if (header.amountCol() >= 0) {
            amountCents = parseYuan(cols[header.amountCol()].trim());
        } else {
            // 只有商家实收列：毛额 = 实收 + 服务费（服务费缺失时实收即毛额口径并置 fee null 走估算）。
            // 退款行实收/服务费同为负（如实收 -99.40、服务费 -0.60），毛额 -100.00 同样
            // = 实收+服务费；旧实现负行不加服务费，退款毛额恒少算手续费额、恒 MISMATCH。
            long net = parseYuan(cols[header.netAmountCol()].trim());
            amountCents = net + (feeCents == null ? 0L : feeCents);
        }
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
            log.warn("alipay refund line without refund no: billDate={}, lineNo={}, platformTradeNo={}",
                    billDate, lineNo, platformTradeNo);
        }
        return new PlatformBillLine(
                platformTradeNo, merchantOrderNo, amountCents, tradeTime,
                refund ? "REFUND" : (amountCents < 0 ? "ADJUST" : "PAY"), feeCents,
                PlatformBillLine.structuredDetail("ALIPAY", platformTradeNo, merchantOrderNo,
                        amountCents, feeCents,
                        refund ? "REFUND" : (amountCents < 0 ? "ADJUST" : "PAY")),
                platformRefundNo
        );
    }

    /**
     * 退款行判据：「业务类型」列存在时只认其含「退款」——负数调整/扣费行
     * 不是退款，误分类会挂退款单号语义并污染退款口径（金额符号本身保留）。
     * 无业务类型列的老账单才以负号兜底判退款。
     */
    private static boolean isRefundRow(String[] cols, CsvHeader header, long amountCents) {
        if (header.bizTypeCol() >= 0) {
            return cols[header.bizTypeCol()].contains("退款");
        }
        return amountCents < 0;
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
                             int bizTypeCol, int refundNoCol, int columnCount,
                             int feeCol, int netAmountCol) {}

    private static long parseYuan(String yuan) {
        if (yuan == null || yuan.isBlank()) {
            // 空金额按 0 解析会产出 0 元假行抵消差异：抛错走丢行 fail-closed。
            throw new IllegalArgumentException("alipay bill amount cell blank");
        }
        return YuanFen.toCents(new BigDecimal(yuan.trim()));
    }
}
