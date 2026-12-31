package com.aicabinet.common.dto;

import java.time.Instant;
import java.util.List;

/** 风险货柜分页结果（含当前滞销阈值配置与数据时点）。 */
public record RiskCabinetPageDto(
        List<RiskCabinetRowDto> items,
        int page,
        int size,
        long total,
        SlowMoverConfigDto config,
        Instant asOf
) {}
