package com.aicabinet.trade.reconciliation;

import com.aicabinet.trade.util.YuanFen;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

public final class WeChatBillCsvParser {

    private static final Logger log = LoggerFactory.getLogger(WeChatBillCsvParser.class);
    private static final DateTimeFormatter BILL_DATE = DateTimeFormatter.ofPattern("yyyyMMdd");
    /** 微信账单首列「交易时间」格式（官方 27 列 ALL 型，0 基第 0 列）。 */
    private static final DateTimeFormatter TRADE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private WeChatBillCsvParser() {}

    /**
     * 解析微信交易账单 CSV。
     *
     * <p>🔴 2026-12-15 fail-closed（与 {@code AlipayBillCsvParser} 同口径）：空内容、认不出表头
     * 一律抛 {@link IllegalStateException}。它们与「当天真的没有流水」在下游完全不可区分——
     * 空列表会被 {@code ReconciliationService} 落 {@code EMPTY}、调度任务记 {@code SUCCESS}，
     * 运营端无从分辨「账单没读懂」与「真零交易日」。零交易日的正路是 provider 的
     * {@code NO_STATEMENT_EXIST} 分支（微信明确回「无账单」），不靠解析层猜。</p>
     *
     * <p>「表头认得出 + 零数据行」仍是合法空账单（照常返回空列表）。</p>
     */
    public static List<PlatformBillLine> parse(String csv, LocalDate billDate) {
        if (csv == null || csv.isBlank()) {
            throw new IllegalStateException("wechat bill csv is empty for date=" + billDate
                    + " — 空内容与「当天无流水」不可区分，拒绝冒充空账单");
        }
        String[] lines = csv.replace("\uFEFF", "").split("\n");
        int headerIdx = headerIndex(lines);
        if (headerIdx < 0) {
            log.warn("wechat bill header not recognized date={} lines={}", billDate, lines.length);
            throw new IllegalStateException("wechat bill header not recognized date=" + billDate
                    + " lines=" + lines.length
                    + " — 认不出表头与「当天无流水」不可区分，拒绝冒充空账单");
        }
        List<PlatformBillLine> result = new ArrayList<>();
        int skipped = 0;
        String summaryHeader = null;
        String summaryValues = null;
        // 数据行从表头下一行起：前导空行时表头不在第 0 行，固定 i=1 会把表头当数据行解析失败整份误拒。
        for (int i = headerIdx + 1; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.isEmpty()) {
                // 空行只是分隔：旧实现 break 会把空行之后的整段账单静默截断。
                continue;
            }
            if (line.startsWith("总交易单数")) {
                summaryHeader = line;
                summaryValues = i + 1 < lines.length ? lines[i + 1].trim() : null;
                break;
            }
            String[] cols = splitCsvLine(line.replace("`", ""));
            if (cols.length >= 13) {
                Instant tradeTime = parseTradeTime(cols[0], billDate, i + 1);
                long amountCents;
                boolean refund = "REFUND".equalsIgnoreCase(cols[9].trim());
                int amountColumn = refund ? 16 : 12;
                try {
                    // 成功行读「应结订单金额」；退款行读「退款金额」并记负向现金流出。
                    if (cols.length <= amountColumn) {
                        throw new IllegalArgumentException("missing amount column " + amountColumn);
                    }
                    amountCents = YuanFen.toCents(new BigDecimal(cols[amountColumn].trim()));
                    if (refund) {
                        amountCents = -Math.abs(amountCents);
                    } else if (amountCents < 0) {
                        throw new IllegalArgumentException("negative amount on non-refund line");
                    }
                } catch (RuntimeException e) {
                    // 🔴 不得静默丢行：该单会变成 PLATFORM_ONLY 假差异，与 parseFeeCents
                    //    「费用列异常只置 null 不丢行」是同一原则。保留跳过语义，但必须 WARN + 计数可见。
                    skipped++;
                    log.warn("skip wechat bill line (amount parse failed): billDate={}, lineNo={}, amountCol={}, reason={}", billDate, i + 1, amountCell(cols, amountColumn), e.toString());
                    continue;
                }
                try {
                    String merchantOrderNo = cols[6].trim();
                    String platformTradeNo = cols[5].trim();
                    Long feeCents = parseFeeCents(cols);
                    result.add(new PlatformBillLine(
                            platformTradeNo, merchantOrderNo, amountCents, tradeTime,
                            refund ? "REFUND" : "PAY",
                            feeCents, PlatformBillLine.structuredDetail("WECHAT", platformTradeNo,
                                    merchantOrderNo, amountCents, feeCents, refund ? "REFUND" : "PAY"),
                            parseRefundNo(cols, refund)
                    ));
                } catch (RuntimeException e) {
                    // 非金额异常同样不得静默：旧式 catch(Exception) + log.debug 把整行吞掉且生产不输出
                    skipped++;
                    log.warn("skip wechat bill line (unexpected): billDate={}, lineNo={}, reason={}", billDate, i + 1, e.toString());
                }
            } else {
                // 短行原先连 debug 都没有，属完全无痕丢弃
                skipped++;
                log.warn("skip wechat bill line (short columns): billDate={}, lineNo={}, cols={}",
                        billDate, i + 1, cols.length);
            }
        }
        if (skipped > 0) {
            log.warn("wechat bill parse finished with skipped rows: billDate={}, kept={}, skipped={}",
                    billDate, result.size(), skipped);
            // 解析丢行 fail-closed：部分账单继续对账可与台账差额抵消假 MATCHED，
            // 整份拒绝落 FAILED 由运营处置，不产出残缺明细。
            throw new IllegalStateException("wechat bill parse skipped rows: billDate=" + billDate
                    + " kept=" + result.size() + " skipped=" + skipped
                    + " — 账单解析不完整，拒绝用残缺账单对账");
        }
        validateSummary(summaryHeader, summaryValues, result, billDate);
        return result;
    }

    /**
     * 汇总行校验：总交易单数/总交易额/总退款金额/手续费总金额与明细聚合比对，
     * 不符即整份拒绝（汇总与明细不一致说明账单截断/解析错位，不得假平账）。
     * 无汇总行（部分账单类型不带）不拦截；有汇总头但值行缺失/不可解析则拒绝。
     */
    private static void validateSummary(String header, String values,
                                        List<PlatformBillLine> result, LocalDate billDate) {
        if (header == null) {
            return;
        }
        if (values == null || values.isBlank()) {
            throw new IllegalStateException("wechat bill summary values missing billDate=" + billDate);
        }
        String[] heads = splitCsvLine(header.replace("`", ""));
        String[] vals = splitCsvLine(values.replace("`", ""));
        if (vals.length < heads.length) {
            throw new IllegalStateException("wechat bill summary column mismatch billDate=" + billDate);
        }
        long positive = result.stream().filter(l -> l.amountCents() > 0)
                .mapToLong(PlatformBillLine::amountCents).sum();
        long refundAbs = result.stream().filter(l -> l.amountCents() < 0)
                .mapToLong(l -> -l.amountCents()).sum();
        long feeSum = result.stream().map(PlatformBillLine::feeCents)
                .filter(java.util.Objects::nonNull).mapToLong(Long::longValue).sum();
        boolean allFeePresent = result.stream().allMatch(l -> l.feeCents() != null);
        for (int c = 0; c < heads.length; c++) {
            String h = heads[c].trim();
            String v = vals[c].trim();
            try {
                if (h.contains("总交易单数")) {
                    long count = Long.parseLong(v);
                    if (count != result.size()) {
                        throw new IllegalStateException("wechat bill summary count mismatch billDate="
                                + billDate + " summary=" + count + " parsed=" + result.size());
                    }
                } else if (h.contains("申请退款") || h.contains("充值券退款")) {
                    // 申请口径/充值券口径与实退明细不同源，不参与校验（须在退款总金额前判）
                    continue;
                } else if (h.contains("应结订单总金额") || h.contains("总交易额")) {
                    long total = YuanFen.toCents(new BigDecimal(v));
                    if (total != positive) {
                        throw new IllegalStateException("wechat bill summary amount mismatch billDate="
                                + billDate + " summaryCents=" + total + " parsedCents=" + positive);
                    }
                } else if (h.contains("退款总金额") || h.contains("总退款金额")) {
                    long total = Math.abs(YuanFen.toCents(new BigDecimal(v)));
                    if (total != refundAbs) {
                        throw new IllegalStateException("wechat bill summary refund mismatch billDate="
                                + billDate + " summaryCents=" + total + " parsedCents=" + refundAbs);
                    }
                } else if (h.contains("手续费总金额") && allFeePresent) {
                    long total = YuanFen.toCents(new BigDecimal(v));
                    if (total != feeSum) {
                        throw new IllegalStateException("wechat bill summary fee mismatch billDate="
                                + billDate + " summaryCents=" + total + " parsedCents=" + feeSum);
                    }
                }
            } catch (IllegalStateException e) {
                throw e;
            } catch (RuntimeException e) {
                throw new IllegalStateException("wechat bill summary unparsable billDate=" + billDate
                        + " column=" + h, e);
            }
        }
    }

    /**
     * 表头识别：官方 27 列 ALL 型表头含「交易时间」与「微信订单号／商户订单号」。
     *
     * <p>只认首个非空行（表头必是第一行）；允许前导空行，避免下载文件带空行时误判。
     * 判据刻意宽松到「关键字命中」而非全列比对——列序偶有增减（如 25 列的 {@code SUCCESS} 型），
     * 金额列位仍按 0 基固定，收窄成全列比对会让合法账单被拒。</p>
     */
    private static int headerIndex(String[] lines) {
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i] == null ? "" : lines[i].trim();
            if (line.isEmpty()) {
                continue;
            }
            return line.contains("交易时间")
                    && (line.contains("微信订单号") || line.contains("商户订单号")) ? i : -1;
        }
        return -1;
    }

    /**
     * 交易时间取首列「交易时间」（Asia/Shanghai）；解析失败回落账单日零点并 WARN。
     *
     * <p>回落而不丢行：时间只是明细展示维度，金额对账不依赖它；静默恒为账单日零点会让对账明细页
     * 全天同一时刻（线上实证 4 行全是账单日 00:00），所以失败必须留痕。</p>
     */
    private static Instant parseTradeTime(String value, LocalDate billDate, int lineNo) {
        try {
            return LocalDateTime.parse(value.trim(), TRADE_TIME).atZone(ZONE).toInstant();
        } catch (RuntimeException e) {
            log.warn("wechat bill line trade time unparsable, fallback to bill date start: "
                            + "billDate={}, lineNo={}, value={}, reason={}",
                    billDate, lineNo, value, e.toString());
            return billDate.atStartOfDay(ZONE).toInstant();
        }
    }

    /** 金额列可能整列缺失（列数不符）：日志参数不得越界抛错而把整份账单解析带崩。 */
    private static String amountCell(String[] cols, int index) {
        return index < cols.length ? cols[index] : "(missing column " + index + ")";
    }

    /**
     * 引号感知切分（RFC4180：字段以引号开头时其内逗号不分隔、{@code ""} 为转义引号）。
     *
     * <p>商品名称/商户数据包等自由文本列在金额、手续费列之前，朴素逗号切分会让含逗号的自由文本
     * 把手续费列读错位（{@code channelFeeLedgerService.recordDailyFee} 落错手续费、费率异常误报）。
     * 自写而非引依赖；反引号前缀沿用旧实现先整体剥除。引号只在<b>字段开头</b>才当分隔符——
     * 字段中间出现的孤立引号（如 12" 显示器）按字面处理，避免把后续列整段吞掉。</p>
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

    /**
     * 微信退款单号（官方 27 列 ALL 型账单 0 基第 14 列）。
     *
     * <p>2026-12-12：退款行的「微信订单号」（第 5 列）沿用<b>原支付单号</b>（生产账单实证），
     * 同一笔交易当日退款会与支付行撞 {@code (recon_id, platform_trade_no)} 唯一键 ⇒ 整日对账回滚。
     * 退款单号是账单自带的区分维度；非退款行该列是占位 {@code 0} ⇒ 归一为 null。
     */
    private static String parseRefundNo(String[] cols, boolean refund) {
        if (!refund || cols.length <= 14) {
            return null;
        }
        String value = cols[14].trim();
        return value.isEmpty() || "0".equals(value) ? null : value;
    }

    /**
     * CB-020③：解析「手续费」列——微信官方交易账单 ALL 型 27 列的 0 基第 22 列。
     * <p>独立 try：手续费解析失败<b>只置 null 不丢行</b>——金额对账是主目标，
     * 不能因费用列异常把整行从对账里剔除（否则该单变成 PLATFORM_ONLY 假差异）。
     * 退款行手续费列为 0.00，同样走 {@code YuanFen.toCents}。
     */
    private static Long parseFeeCents(String[] cols) {
        if (cols.length < 23 || cols[22].isBlank()) {
            return null;
        }
        try {
            long fee = YuanFen.toCents(new BigDecimal(cols[22].trim()));
            if (fee < 0) {
                log.warn("wechat bill fee negative, treated as missing");
                return null;
            }
            return fee;
        } catch (Exception e) {
            log.warn("wechat bill fee unparsable, treated as missing");
            return null;
        }
    }

    public static LocalDate parseBillDateParam(String yyyyMMdd) {
        return LocalDate.parse(yyyyMMdd, BILL_DATE);
    }
}
