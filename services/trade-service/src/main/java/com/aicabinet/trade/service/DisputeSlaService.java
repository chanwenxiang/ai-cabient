package com.aicabinet.trade.service;

import com.aicabinet.trade.config.DisputeSlaProperties;
import com.aicabinet.trade.mapper.DisputeTicketMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

@Service
public class DisputeSlaService {

    private final DisputeTicketMapper disputeRepository;
    private final DisputeSlaProperties disputeSlaProperties;
    private final SystemConfigService systemConfigService;

    public DisputeSlaService(DisputeTicketMapper disputeRepository,
                             DisputeSlaProperties disputeSlaProperties,
                             SystemConfigService systemConfigService) {
        this.disputeRepository = disputeRepository;
        this.disputeSlaProperties = disputeSlaProperties;
        this.systemConfigService = systemConfigService;
    }

    @Transactional(readOnly = true)
    public long countOverdue() {
        return countOverdue(null);
    }

    /** 第15轮范围版：deviceIds=null 全平台，空集 0，非空只计本域设备工单。 */
    @Transactional(readOnly = true)
    public long countOverdue(java.util.Collection<String> deviceIds) {
        if (deviceIds == null) {
            return disputeRepository.countOverdue(Instant.now());
        }
        if (deviceIds.isEmpty()) {
            return 0L;
        }
        return disputeRepository.countOverdueByDeviceIds(Instant.now(), deviceIds);
    }

    @Transactional(readOnly = true)
    public long countNearSla() {
        return countNearSla(null);
    }

    /** 第15轮范围版：语义同 {@link #countOverdue(java.util.Collection)}。 */
    @Transactional(readOnly = true)
    public long countNearSla(java.util.Collection<String> deviceIds) {
        Instant now = Instant.now();
        Instant threshold = now.plus(
                systemConfigService.getInt(SystemConfigService.DISPUTE_SLA_REMINDER_HOURS,
                        disputeSlaProperties.reminderHoursBefore()),
                ChronoUnit.HOURS);
        if (deviceIds == null) {
            return disputeRepository.countNearSla(now, threshold);
        }
        if (deviceIds.isEmpty()) {
            return 0L;
        }
        return disputeRepository.countNearSlaByDeviceIds(now, threshold, deviceIds);
    }

    @Transactional(readOnly = true)
    /** 无已解决样本时返回 null（未统计），禁止假 0%/100%（批次3 去假值）。 */
    public Double slaComplianceRate24h() {
        Instant since = Instant.now().minus(24, ChronoUnit.HOURS);
        long resolved = disputeRepository.countResolvedSince(since);
        if (resolved == 0) {
            return null;
        }
        long within = disputeRepository.countResolvedWithinSlaSince(since);
        return (double) within / resolved;
    }
}
