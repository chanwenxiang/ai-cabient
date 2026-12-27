package com.aicabinet.trade.service;

import com.aicabinet.trade.config.FeeBillProperties;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.time.DateTimeException;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;

/** 周期费用账期解析：请求显式账期优先，否则按配置偏移推算。 */
@Component
public class FeeBillMonthResolver {

    private final FeeBillProperties properties;

    public FeeBillMonthResolver(FeeBillProperties properties) {
        this.properties = properties;
    }

    public ZoneId zoneId() {
        try {
            return ZoneId.of(properties.zone());
        } catch (DateTimeException e) {
            return ZoneId.of("Asia/Shanghai");
        }
    }

    /** 解析账期；blank 时用「今天 + offsetMonths」。 */
    public String resolve(String billMonthOrBlank) {
        if (billMonthOrBlank != null && !billMonthOrBlank.isBlank()) {
            return requireValid(billMonthOrBlank.trim());
        }
        return YearMonth.now(zoneId()).plusMonths(properties.billMonthOffsetMonths()).toString();
    }

    public String requireValid(String billMonth) {
        try {
            return YearMonth.parse(billMonth).toString();
        } catch (DateTimeParseException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "billMonth 须为 YYYY-MM");
        }
    }

    public int clampPageSize(Integer size) {
        int s = size == null ? properties.defaultPageSize() : size;
        return Math.min(properties.maxPageSize(), Math.max(1, s));
    }

    /**
     * 费用账单分页钳制：<b>1-based</b>（下限 1），供 site-rent-bills、
     * device-data-fee-bills 与 device-rental/bills 三处历史例外端点用——与全仓主流 0-based 不同，
     * 勿改下限或复用到新端点。例外清单见 PageResult 类注释。
     */
    public int clampPage(Integer page) {
        return page == null || page < 1 ? 1 : page;
    }
}
