package com.aicabinet.trade.service.support;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * 对账导出中文化（第六轮路C）：商户 CSV 的唯一格式化口径。
 *
 * <p>金额：元列（2 位小数）+ 分列并存——元给人看、分给系统勾稽，表头写明单位，
 * 不再裸出 {@code *Cents} 英文列让商户把分当元。枚举一律中文，未知码原样透出并保留原码列时由调用方决定。
 * 截断必须显式：导出行数达到上限且总数更多时，文件尾加「已截断」标记行（上限/总数/已导出）。
 */
public final class ReconciliationCsv {

    private static final DateTimeFormatter TS = DateTimeFormatter
            .ofPattern("yyyy-MM-dd HH:mm:ss")
            .withZone(ZoneId.of("Asia/Shanghai"));

    private ReconciliationCsv() {
    }

    /** 分 → 元字符串（2 位小数，负数带负号）；整数分运算，不走浮点。 */
    public static String yuan(long cents) {
        long abs = Math.abs(cents);
        return (cents < 0 ? "-" : "") + (abs / 100) + "." + String.format("%02d", abs % 100);
    }

    public static String timestamp(Instant instant) {
        return instant == null ? "" : TS.format(instant);
    }

    /** 截断标记行：未截断返回空串。首列以「#已截断」开头，Excel 打开一眼可见、程序可识别。 */
    public static String truncationNote(long totalRows, long exportedRows, long limit) {
        if (totalRows <= exportedRows) {
            return "";
        }
        return "#已截断：共" + totalRows + "行，本文件仅导出前" + exportedRows
                + "行（单次上限" + limit + "行），请缩小筛选范围后重新导出\n";
    }

    /** 订单状态中文（与商户端字典 replenishment/order 状态文案同义，未知码原样）。 */
    public static String orderStatusLabel(String status) {
        if (status == null || status.isBlank()) {
            return "未知";
        }
        return switch (status.trim().toUpperCase()) {
            case "PAID" -> "已支付";
            case "COMPLETED" -> "已完成";
            case "PARTIAL_REFUNDED" -> "部分退款";
            case "REFUNDED" -> "已退款";
            case "PENDING", "UNPAID", "CREATED" -> "待支付";
            case "CANCELLED", "CANCELED" -> "已取消";
            case "FAILED" -> "支付失败";
            case "EXPIRED" -> "已过期";
            case "DISPUTED" -> "争议中";
            default -> status.trim();
        };
    }

    /** 分账状态中文。 */
    public static String splitStatusLabel(String status) {
        if (status == null || status.isBlank()) {
            return "未知";
        }
        return switch (status.trim().toUpperCase()) {
            case "SUCCESS", "SETTLED", "COMPLETED" -> "已结算";
            case "PENDING", "PROCESSING", "CREATED" -> "待结算";
            case "FAILED" -> "结算失败";
            case "LEDGER_ONLY" -> "仅记账（已入钱包）";
            case "REFUNDED", "RETURNED" -> "已退回";
            case "CANCELLED", "CANCELED" -> "已取消";
            default -> status.trim();
        };
    }

    /** 销售报表维度中文。 */
    public static String salesDimLabel(String dim) {
        if (dim == null || dim.isBlank()) {
            return "商品";
        }
        return switch (dim.trim().toUpperCase()) {
            case "CABINET", "DEVICE" -> "货柜";
            case "MERCHANT" -> "商户";
            case "CHANNEL", "PAY_CHANNEL" -> "支付渠道";
            case "CATEGORY" -> "品类";
            case "MARGIN" -> "商品（按毛利）";
            default -> "商品";
        };
    }
}
