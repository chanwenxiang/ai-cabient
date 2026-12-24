package com.aicabinet.common.dto;

import java.time.LocalDate;

/** C9 盘盈待核批次效期核实放行：录入实物实际生产/到期日（到期必填且须可售）。 */
public record VerifyGainExpiryRequest(LocalDate productionDate, LocalDate expiryDate) {}
