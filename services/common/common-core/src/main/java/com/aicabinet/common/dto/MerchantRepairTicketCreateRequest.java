package com.aicabinet.common.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 商户端提交维修申请（POST /api/v2/merchant/repair-tickets）。
 * faultType 白名单（DOOR/COOLING/NETWORK/PAYMENT/VISION/POWER/OTHER）与
 * title trim 后 2..100 字的最终判定在 RepairTicketService 商户方法内，
 * 本 DTO 只做入参形态校验（注解按原始字符串计长，trim 后口径服务层复核）。
 * priority 可空，空/非法按现有 service 口径归一 NORMAL。
 */
public record MerchantRepairTicketCreateRequest(
        @NotBlank(message = "设备编号必填") @Size(max = 64, message = "设备编号最长 64 字") String deviceId,
        @NotBlank(message = "维修标题必填") @Size(max = 100, message = "维修标题最长 100 字") String title,
        @NotBlank(message = "故障类型必填") @Size(max = 32, message = "故障类型不合法") String faultType,
        @Size(max = 16, message = "优先级不合法") String priority,
        @Size(max = 500, message = "备注最长 500 字") String remark,
        // V672 客户端幂等键（同创建人同键同载荷回放原单、异载荷 409）；
        // 超长 400 由 service 层 IdempotencyKeys 判定（与 V668 同口径），此处不加 @Size 免双口径。
        String idempotencyKey
) {
    public MerchantRepairTicketCreateRequest(String deviceId, String title, String faultType,
                                             String priority, String remark) {
        this(deviceId, title, faultType, priority, remark, null);
    }
}
