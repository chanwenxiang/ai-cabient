package com.aicabinet.common.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * 消费者积分兑换请求（2026-12-10 审查 P2：兑换原本**无幂等凭据**）。
 *
 * <p>修前形态：客户端只发 {@code itemId}；服务端只有分布式锁 + 行锁 + 库存 CAS，
 * **无幂等键、无唯一约束**（{@code V166} 的唯一索引是 {@code WHERE source_type='ORDER'}
 * 的部分索引，覆盖不到 {@code REDEEM}）。请求层只重试 GET/HEAD，所以不是自动重试；
 * 但「响应丢失 → 用户看到失败 → 再点一次」会**重复扣积分 + 重复发券**。
 *
 * <p>{@code idempotencyKey} 可空 —— 空表示**非幂等路径**（老客户端），行为与接入前逐字节一致。
 * 非空时服务端按 {@code (userId, itemId, idempotencyKey)} 去重（复用 WA-052 的
 * {@code user_coupon.source_ref} 幂等发券口径）：同一意图的重复提交直接返回首次发放的那张券，
 * **不再扣积分、不再占库存、不再发券**。
 *
 * <p>长度上限 32：拼上 {@code REDEEM:<itemId>:} 前缀后仍须落在
 * {@code user_coupon.source_ref VARCHAR(64)} 内。
 */
public record PointsRedeemRequest(
        @NotNull(message = "缺少 itemId") Long itemId,
        @Size(min = 8, max = 32, message = "idempotencyKey 长度需在 8–32 之间") String idempotencyKey
) {}
