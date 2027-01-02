package com.aicabinet.common.dto;

import java.time.Instant;
import java.util.List;

/** 滞销商品分页结果（含当前生效阈值配置与数据时点）。 */
public record SlowMoverPageDto(
        List<SlowMoverRowDto> items,
        int page,
        int size,
        long total,
        SlowMoverConfigDto config,
        Instant asOf
) {}
