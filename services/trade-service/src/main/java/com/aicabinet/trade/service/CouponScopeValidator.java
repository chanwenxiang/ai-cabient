package com.aicabinet.trade.service;

import com.aicabinet.common.constants.CouponScopeType;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * V319 券可用范围判定（E10 / 缺口 #10）。
 *
 * <p>🔴 <b>这个类存在的意义</b>：迁移前 {@code device_scope} 是<b>死字段</b> ——
 * CouponService 不读、mapper 不筛，运营改了用户侧毫无变化。
 * 本类把范围变成<b>可执行的判定</b>，并在唯一拦截点
 * （{@code CouponService.evaluateCoupon}）被调用。
 *
 * <p>⚠️ <b>刻意做成无状态静态类</b>，与生产代码同一份：
 * 测试若自己抄一份判定逻辑，改实现就不会变红 —— 那是假测试。
 */
public final class CouponScopeValidator {

    private CouponScopeValidator() {
    }

    /**
     * 判断某张券在「当前这台柜机」上是否可用。
     *
     * @param scopeType       范围类型（null/空白按 ALL 处理）
     * @param scopeDeviceIds  {@code scope_type=DEVICE} 时的柜机集合（null/空 = 配置不完整，fail-closed 不可用）
     * @param scopeMerchantId {@code scope_type=MERCHANT} 时的商户 ID
     * @param currentDeviceId 当前操作的柜机 ID（null = 无柜机上下文，受限范围 fail-closed 不可用）
     * @param deviceMerchantId 当前柜机所属商户（null = 查不到，MERCHANT 范围 fail-closed）
     * @return true = 该券在此柜机可用
     */
    public static boolean allowsDevice(
            String scopeType,
            String[] scopeDeviceIds,
            String scopeMerchantId,
            String currentDeviceId,
            String deviceMerchantId) {
        return allowsDevice(scopeType, scopeDeviceIds, scopeMerchantId, null,
                currentDeviceId, deviceMerchantId, null);
    }

    /** CB-106：带当前柜机有效线长集合的判定。线长范围在缺上下文时 fail-closed。 */
    public static boolean allowsDevice(
            String scopeType,
            String[] scopeDeviceIds,
            String scopeMerchantId,
            Long[] scopeManagerIds,
            String currentDeviceId,
            String deviceMerchantId,
            java.util.Set<Long> currentManagerIds) {

        String type = normalizeQuietly(scopeType);

        if (CouponScopeType.LINE_MANAGER.equals(type)) {
            if (currentDeviceId == null || currentDeviceId.isBlank()) {
                return false;
            }
            return MarketingLineScopeService.allows(
                    scopeManagerIds == null ? java.util.List.of() : Arrays.asList(scopeManagerIds),
                    currentManagerIds);
        }

        if (CouponScopeType.DEVICE.equals(type)) {
            Set<String> allowed = normalizeIds(scopeDeviceIds);
            // 第10轮批次3拍板 fail-closed：声明 DEVICE 却没配柜机 = 配置不完整，
            // 不再退化为 ALL 放行（限柜券变全场券是资损口径）；运营补配柜机后恢复。
            if (allowed.isEmpty()) {
                return false;
            }
            if (currentDeviceId == null || currentDeviceId.isBlank()) {
                // 无柜机上下文无法证明在范围内 ⇒ 不可用（预览亦然，宁可少选不可错选）。
                return false;
            }
            return allowed.contains(currentDeviceId.trim().toUpperCase(Locale.ROOT));
        }

        if (CouponScopeType.MERCHANT.equals(type)) {
            if (scopeMerchantId == null || scopeMerchantId.isBlank()) {
                // fail-closed：声明 MERCHANT 却没填商户 = 配置不完整，不放行成全场券。
                return false;
            }
            if (deviceMerchantId == null || deviceMerchantId.isBlank() || currentDeviceId == null) {
                return false; // 无法判定商户归属 ⇒ 不可用
            }
            return scopeMerchantId.trim().equalsIgnoreCase(deviceMerchantId.trim());
        }

        // ALL（含 null/空白存量默认）不限；未知范围类型 fail-closed 不可用，
        // 不再按 ALL 放行（脏配置/新类型未识别时宁可不可用）。
        if (scopeType == null || scopeType.isBlank()
                || CouponScopeType.ALL.equalsIgnoreCase(scopeType.trim())) {
            return true;
        }
        return false;
    }

    /**
     * 校验「范围配置是否自洽」——在<b>建券/改券时</b>调用（fail fast，给运营可读消息）。
     *
     * <p>🔴 与 {@link #allowsDevice} 的宽松不同：<b>写入时必须严格</b>。
     * 判定时宽松是为了不让既有流程突然失败；写入时严格是为了不让错误配置溜进来。
     *
     * @return null 表示合法；否则返回可读的错误原因
     */
    public static String validate(String scopeType,
                                  String[] scopeDeviceIds,
                                  String scopeMerchantId) {
        return validate(scopeType, scopeDeviceIds, scopeMerchantId, null);
    }

    /** 配置自洽校验；线长存在性/状态由 {@link MarketingLineScopeService} 再查库校验。 */
    public static String validate(String scopeType,
                                  String[] scopeDeviceIds,
                                  String scopeMerchantId,
                                  Long[] scopeManagerIds) {
        if (!CouponScopeType.isValid(scopeType)) {
            return "可用范围类型非法";
        }
        String type = normalizeQuietly(scopeType);
        if (CouponScopeType.DEVICE.equals(type)) {
            Set<String> ids = normalizeIds(scopeDeviceIds);
            for (String id : ids) {
                if (id.length() > 64) {
                    return "柜机 ID 长度超限：" + id;
                }
            }
            if (ids.isEmpty()) {
                return "范围类型选了「指定柜机」，但没有选择柜机";
            }
        }
        if (CouponScopeType.MERCHANT.equals(type)) {
            if (scopeMerchantId == null || scopeMerchantId.isBlank()) {
                return "范围类型选了「指定商户」，但没有选择商户";
            }
        }
        if (CouponScopeType.LINE_MANAGER.equals(type)
                && (scopeManagerIds == null || scopeManagerIds.length == 0)) {
            return "按线长投放时请至少选择一位线长";
        }
        return null;
    }

    private static String normalizeQuietly(String raw) {
        if (raw == null || raw.isBlank()) {
            return CouponScopeType.ALL;
        }
        String v = raw.trim().toUpperCase(Locale.ROOT);
        return CouponScopeType.ALLOWED.contains(v) ? v : CouponScopeType.ALL;
    }

    private static Set<String> normalizeIds(String[] ids) {
        if (ids == null || ids.length == 0) {
            return Collections.emptySet();
        }
        Set<String> out = new LinkedHashSet<>();
        for (String id : Arrays.asList(ids)) {
            if (id != null && !id.isBlank()) {
                out.add(id.trim().toUpperCase(Locale.ROOT));
            }
        }
        return out;
    }
}
