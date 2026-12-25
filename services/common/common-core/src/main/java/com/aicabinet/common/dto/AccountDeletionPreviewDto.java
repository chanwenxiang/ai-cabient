package com.aicabinet.common.dto;

import java.util.List;

/**
 * 注销前资产作废提示（第二轮审查 #13）：注销页先调本接口列明将作废资产与阻断项，
 * 再调 POST /account/delete-account。blockers 非空时注销会被服务端 409 拒绝
 * （与 AccountService.deleteOwnAccount 守卫同口径）；warnings 为注销即作废、不可恢复项。
 * 金额一律整数分。
 */
public record AccountDeletionPreviewDto(
        long balanceCents,
        long frozenCents,
        int availablePoints,
        int totalPoints,
        String memberLevel,
        long unusedCouponCount,
        int newcomerCooldownDays,
        boolean canDelete,
        List<String> blockers,
        List<String> warnings) {
}
