package com.aicabinet.common.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 商户端取消维修申请（POST /api/v2/merchant/repair-tickets/{ticketId}/cancel），理由必填并落工单事件。 */
public record MerchantRepairTicketCancelRequest(
        @NotBlank(message = "取消理由不能为空") @Size(max = 500, message = "取消理由最长 500 字") String reason
) {}
