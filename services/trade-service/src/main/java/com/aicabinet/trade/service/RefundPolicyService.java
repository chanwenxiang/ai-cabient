package com.aicabinet.trade.service;

import com.aicabinet.common.enums.RefundPolicy;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.PaymentOperationMapper;
import org.springframework.http.HttpStatus;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;

@Service
public class RefundPolicyService {

    public static final String DEFAULT_POLICY_KEY = SystemConfigService.REFUND_DEFAULT_POLICY;
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final DeviceInfoMapper deviceRepository;
    private final SystemConfigService systemConfigService;
    private final PaymentOperationMapper paymentOperationMapper;
    /** 经 Spring 代理调用本类 @Transactional 方法，避免自调用失效。 */
    private final RefundPolicyService self;

    public RefundPolicyService(DeviceInfoMapper deviceRepository,
                               SystemConfigService systemConfigService,
                               PaymentOperationMapper paymentOperationMapper, @Lazy RefundPolicyService self) {
        this.deviceRepository = deviceRepository;
        this.systemConfigService = systemConfigService;
        this.paymentOperationMapper = paymentOperationMapper;
        this.self = self;
    }

    @Transactional(readOnly = true)
    public RefundPolicy globalDefault() {
        return RefundPolicy.fromOrDefault(
                systemConfigService.getValue(DEFAULT_POLICY_KEY, RefundPolicy.AUTO_REFUND.name()),
                RefundPolicy.AUTO_REFUND);
    }

    @Transactional(readOnly = true)
    public RefundPolicy resolveForDevice(String deviceId) {
        if (deviceId != null && !deviceId.isBlank()) {
            DeviceInfo device = deviceRepository.findById(deviceId.trim()).orElse(null);
            if (device != null) {
                RefundPolicy override = RefundPolicy.from(device.getRefundPolicy());
                if (override != null) {
                    return override;
                }
            }
        }
        return self.globalDefault();
    }

    @Transactional(readOnly = true)
    public boolean allowsAutoRefund(String deviceId) {
        return self.resolveForDevice(deviceId) == RefundPolicy.AUTO_REFUND;
    }

    @Transactional(readOnly = true)
    public boolean allowsConsumerPartialRefund() {
        return systemConfigService.getBoolean(SystemConfigService.REFUND_SELF_PARTIAL_ENABLED, true);
    }

    /**
     * 消费者自助退款限额：柜机策略 + 时限 + 单笔上限 + 日次数。
     */
    @Transactional(readOnly = true)
    public void assertConsumerSelfRefundAllowed(CabinetOrder order, int refundCents, boolean partial) {
        if (order == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "订单无效");
        }
        if (!self.allowsAutoRefund(order.getDeviceId())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该柜机未开启自助退款，请提交账单申诉，由运营审核后处理");
        }
        if (partial && !self.allowsConsumerPartialRefund()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "暂未开放按行自助退款，请全额退款或联系客服");
        }
        int maxHours = systemConfigService.getInt(SystemConfigService.REFUND_SELF_MAX_HOURS, 24);
        if (maxHours > 0 && order.getCreatedAt() != null
                && order.getCreatedAt().isBefore(Instant.now().minus(maxHours, ChronoUnit.HOURS))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "已超过自助退款时限（" + maxHours + " 小时），请提交申诉");
        }
        // DC-6：上限型键 fail-safe——0/负数回落默认（不再有「不限制」形态）；
        // 默认 ¥50/每日 3 次（2026-12-25 用户拍板维持，不收紧至 ¥30/2 次，与 V635 种子一致）
        int maxCents = systemConfigService.getPositiveLimit(SystemConfigService.REFUND_SELF_MAX_CENTS, 5000);
        if (refundCents > maxCents) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "单笔自助退款上限为 ¥" + String.format("%.2f", maxCents / 100.0) + "，请减少退款金额或联系客服");
        }
        int maxDaily = systemConfigService.getPositiveLimit(SystemConfigService.REFUND_SELF_MAX_DAILY, 3);
        if (maxDaily > 0 && order.getUserId() != null) {
            Instant dayStart = Instant.now().atZone(ZONE).toLocalDate().atStartOfDay(ZONE).toInstant();
            long used = paymentOperationMapper.countRefundsSince(order.getUserId(), dayStart);
            if (used >= maxDaily) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "今日自助退款次数已达上限（" + maxDaily + " 次），请明日再试或联系客服");
            }
        }
        assertSelfRefundRiskAllowed(order, refundCents);
    }

    /**
     * 自助退款风控（2026-12-24 拍板）：近 N 天退款次数或退款金额占消费比例超线转人工。
     * 次数口径复用 countRefundsSince（全部 REFUND 流水，含运营退款——运营代退同样占用
     * 自助额度是刻意的保守口径）；金额口径只算 COMPLETED，含本次申请金额。
     */
    private void assertSelfRefundRiskAllowed(CabinetOrder order, int refundCents) {
        if (order.getUserId() == null) {
            return;
        }
        int windowDays = systemConfigService.getPositiveLimit(
                SystemConfigService.REFUND_SELF_RISK_WINDOW_DAYS, 30);
        Instant since = Instant.now().minus(windowDays, ChronoUnit.DAYS);
        int maxCount = systemConfigService.getPositiveLimit(
                SystemConfigService.REFUND_SELF_RISK_MAX_COUNT, 5);
        long refundCount = paymentOperationMapper.countRefundsSince(order.getUserId(), since);
        if (refundCount >= maxCount) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "近 " + windowDays + " 天退款次数已达 " + refundCount
                            + " 次，自助退款已转人工审核，请提交账单申诉");
        }
        int maxRatioPercent = systemConfigService.getPositiveLimit(
                SystemConfigService.REFUND_SELF_RISK_MAX_RATIO_PERCENT, 30);
        long chargeCents = paymentOperationMapper.sumCompletedChargeCentsSince(order.getUserId(), since);
        if (chargeCents > 0) {
            long refundCentsTotal = paymentOperationMapper
                    .sumCompletedRefundCentsSince(order.getUserId(), since) + refundCents;
            if (refundCentsTotal * 100L > chargeCents * (long) maxRatioPercent) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "近 " + windowDays + " 天退款金额占消费比例过高，自助退款已转人工审核，请提交账单申诉");
            }
        }
    }

    public static String normalizeStored(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String v = raw.trim().toUpperCase();
        if ("INHERIT".equals(v) || "DEFAULT".equals(v) || "NULL".equals(v) || "-".equals(v)) {
            return null;
        }
        RefundPolicy p = RefundPolicy.from(v);
        return p != null ? p.name() : null;
    }
}
