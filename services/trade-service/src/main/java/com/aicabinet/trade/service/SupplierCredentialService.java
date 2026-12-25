package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.Supplier;
import com.aicabinet.trade.mapper.SupplierMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;

/**
 * V612 供应商证照闸：营业执照号 + 食品经营许可证号 + 有效期齐全且未过期才算有效证照。
 * <ul>
 *   <li>有效但 30 天内到期 → 异常卡告警，不拦；</li>
 *   <li>无证照/已过期但在存量宽限期（credential_grace_until，迁移回填 +30 天）内 → 告警不拦；</li>
 *   <li>无证照/已过期且无宽限或宽限已过 → 采购收货（入库）硬拦 409。</li>
 * </ul>
 * 手工入库无供应商维度，不在此闸内（最小接入=采购收货，见 ProcurementService）。
 */
@Service
public class SupplierCredentialService {

    private static final Logger log = LoggerFactory.getLogger(SupplierCredentialService.class);
    static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    static final int EXPIRY_WARN_DAYS = 30;
    static final String EXCEPTION_TYPE = "SUPPLIER_CREDENTIAL";

    public enum Verdict { OK, EXPIRING_SOON, GRACE_WARN, BLOCKED }

    private final SupplierMapper supplierMapper;
    private final OpsExceptionService opsExceptionService;

    public SupplierCredentialService(SupplierMapper supplierMapper,
                                     OpsExceptionService opsExceptionService) {
        this.supplierMapper = supplierMapper;
        this.opsExceptionService = opsExceptionService;
    }

    static boolean hasCredential(Supplier s) {
        return s != null
                && notBlank(s.getBusinessLicenseNo())
                && notBlank(s.getFoodBusinessLicenseNo())
                && s.getLicenseValidUntil() != null;
    }

    /** 纯判定（单测入口）：today 以 Asia/Shanghai 自然日计。 */
    public static Verdict evaluate(Supplier s, LocalDate today) {
        if (hasCredential(s) && !s.getLicenseValidUntil().isBefore(today)) {
            long days = ChronoUnit.DAYS.between(today, s.getLicenseValidUntil());
            return days <= EXPIRY_WARN_DAYS ? Verdict.EXPIRING_SOON : Verdict.OK;
        }
        if (s != null && s.getCredentialGraceUntil() != null
                && !s.getCredentialGraceUntil().isBefore(today)) {
            return Verdict.GRACE_WARN;
        }
        return Verdict.BLOCKED;
    }

    /** 入库前闸：BLOCKED 抛 409；告警类落异常卡后放行。 */
    public void assertInboundAllowed(Supplier supplier) {
        LocalDate today = LocalDate.now(ZONE);
        Verdict verdict = evaluate(supplier, today);
        if (verdict == Verdict.BLOCKED) {
            warn(supplier, verdict, today);
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "供应商证照无效（缺营业执照/食品经营许可证或已过期），禁止入库："
                            + (supplier == null ? "未知供应商" : supplier.getSupplierName()));
        }
        if (verdict != Verdict.OK) {
            warn(supplier, verdict, today);
        }
    }

    /** 供应商保存/每日扫描共用：非 OK 落异常卡（dedup 按供应商+证照状态，去重不刷屏）。 */
    public void warnIfNeeded(Supplier supplier) {
        LocalDate today = LocalDate.now(ZONE);
        Verdict verdict = evaluate(supplier, today);
        if (verdict != Verdict.OK) {
            warn(supplier, verdict, today);
        }
    }

    /** 每日扫描全部 ACTIVE 供应商，返回告警数。 */
    public int scanAll() {
        List<Supplier> all = supplierMapper.selectList(
                Wrappers.<Supplier>lambdaQuery().eq(Supplier::getStatus, "ACTIVE"));
        int warned = 0;
        LocalDate today = LocalDate.now(ZONE);
        for (Supplier s : all == null ? List.<Supplier>of() : all) {
            Verdict verdict = evaluate(s, today);
            if (verdict != Verdict.OK) {
                warn(s, verdict, today);
                warned++;
            }
        }
        return warned;
    }

    private void warn(Supplier s, Verdict verdict, LocalDate today) {
        if (s == null || opsExceptionService == null) {
            return;
        }
        String title;
        String detail;
        String severity;
        switch (verdict) {
            case EXPIRING_SOON -> {
                severity = "MEDIUM";
                title = "供应商证照即将到期";
                detail = "供应商「" + s.getSupplierName() + "」食品经营许可证将于 "
                        + s.getLicenseValidUntil() + " 到期（30 天内），请及时续证并在供应商档案更新有效期。";
            }
            case GRACE_WARN -> {
                severity = "HIGH";
                title = "供应商证照缺失/过期（宽限期内）";
                detail = "供应商「" + s.getSupplierName() + "」证照不完整或已过期，存量宽限至 "
                        + s.getCredentialGraceUntil() + "，宽限期内入库只告警不拦截，过期后将禁止采购入库。请尽快补录营业执照号/食品经营许可证号/有效期。";
            }
            default -> {
                severity = "HIGH";
                title = "供应商证照无效，入库已拦截";
                detail = "供应商「" + s.getSupplierName() + "」证照不完整或已过期且无宽限，采购收货已被拦截。请补录营业执照号/食品经营许可证号/有效期后重试。";
            }
        }
        try {
            // dedupScope 带证照状态指纹：续证/过期/宽限变化后能生成新卡，同状态不重复刷。
            String scope = s.getSupplierId() + ":" + verdict + ":" + s.getLicenseValidUntil()
                    + ":" + s.getCredentialGraceUntil();
            opsExceptionService.report(EXCEPTION_TYPE, severity,
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(null, null, null, null),
                    scope, title, detail);
        } catch (Exception e) {
            // 告警失败不阻断业务主流程（BLOCKED 的拦截由调用方抛错保证）。
            log.warn("supplier credential alert failed supplierId={} verdict={}",
                    s.getSupplierId(), verdict, e);
        }
    }

    private static boolean notBlank(String v) {
        return v != null && !v.isBlank();
    }
}
