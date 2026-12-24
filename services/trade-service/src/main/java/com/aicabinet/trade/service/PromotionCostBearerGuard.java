package com.aicabinet.trade.service;

import com.aicabinet.common.constants.PromotionCostBearer;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.LineDevice;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.LineDeviceMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * 促销成本承担方 × 投放范围拦截（2026-12-24 拍板）。
 *
 * <p>背景：此前「平台券只投自营」只是运营约定、无校验，误配（平台承担却投到加盟/托管柜）
 * 会静默把让利转嫁商户——券后实付分账口径不变，商户少收的钱无处对账。
 * 本守卫在活动/券的<b>创建、编辑、启用</b>三处写入点统一拦截：</p>
 *
 * <ul>
 *   <li>{@code costBearer=MERCHANT}：不拦（商户承担投自营柜合法，成本归商户是其自愿让利）。</li>
 *   <li>{@code costBearer=PLATFORM}：解析投放范围当前命中的柜机集合，任一非自营
 *       （{@code device_info.coop_mode <> 'SELF'}，含 null 未分类）即 400 拒绝；
 *       范围解析不出任何柜机（商户名下无柜 / 线长无绑定 / 指定柜机不存在）同样拒绝——
 *       无法证明「只投自营」时 fail-closed，不放行一个将来可能命中非自营柜的配置。</li>
 * </ul>
 *
 * <p>自营判定与 {@code PlatformCouponCostLedgerService} 同源：{@code coop_mode='SELF'}。
 * 注意这是<b>保存时点</b>校验：保存后新入网的非自营柜若落入 ALL/MERCHANT/LINE_MANAGER
 * 这类开放范围，不会自动复检——启用（launch / 券重新启用）时会再过一遍本守卫，
 * 但已在投的活动不会因新柜入网被自动停投（需运营巡检，见月结让利行拆分暴露）。</p>
 */
@Service
public class PromotionCostBearerGuard {

    /** 与 PlatformCouponCostLedger.COOP_MODE_SELF 同值；此处不引台账域常量避免跨域耦合。 */
    static final String COOP_MODE_SELF = "SELF";

    private final DeviceInfoMapper deviceInfoMapper;
    private final LineDeviceMapper lineDeviceMapper;

    public PromotionCostBearerGuard(DeviceInfoMapper deviceInfoMapper,
                                    LineDeviceMapper lineDeviceMapper) {
        this.deviceInfoMapper = deviceInfoMapper;
        this.lineDeviceMapper = lineDeviceMapper;
    }

    /**
     * 活动范围校验。scope ∈ ALL / SPECIFIC(deviceIds) / MERCHANT(merchantIds) / LINE_MANAGER(managerIds)。
     */
    public void validateActivityScope(String costBearer, String scope,
                                      Collection<String> deviceIds,
                                      Collection<String> merchantIds,
                                      Collection<Long> managerIds) {
        if (!PromotionCostBearer.isPlatform(costBearer)) {
            return;
        }
        String s = scope == null || scope.isBlank() ? "ALL" : scope.trim().toUpperCase(Locale.ROOT);
        switch (s) {
            case "SPECIFIC" -> assertExplicitDevicesSelfOperated(deviceIds);
            case "MERCHANT" -> assertMerchantDevicesSelfOperated(merchantIds);
            case "LINE_MANAGER" -> assertLineManagerDevicesSelfOperated(managerIds);
            default -> assertNoNonSelfOperatedDeviceExists();
        }
    }

    /**
     * 券范围校验。scopeType ∈ ALL / DEVICE(deviceIds，空=不限制) / MERCHANT(merchantId) / LINE_MANAGER。
     */
    public void validateCouponScope(String costBearer, String scopeType,
                                    Collection<String> deviceIds,
                                    String merchantId,
                                    Collection<Long> managerIds) {
        if (!PromotionCostBearer.isPlatform(costBearer)) {
            return;
        }
        String s = scopeType == null || scopeType.isBlank()
                ? "ALL" : scopeType.trim().toUpperCase(Locale.ROOT);
        switch (s) {
            case "DEVICE" -> {
                if (deviceIds == null || deviceIds.stream().allMatch(id -> id == null || id.isBlank())) {
                    // DEVICE 空集合在判定侧等价 ALL（见 CouponScopeValidator）⇒ 按全平台校验
                    assertNoNonSelfOperatedDeviceExists();
                } else {
                    assertExplicitDevicesSelfOperated(deviceIds);
                }
            }
            case "MERCHANT" -> assertMerchantDevicesSelfOperated(
                    merchantId == null || merchantId.isBlank() ? List.of() : List.of(merchantId.trim()));
            case "LINE_MANAGER" -> assertLineManagerDevicesSelfOperated(managerIds);
            default -> assertNoNonSelfOperatedDeviceExists();
        }
    }

    /** ALL 范围：只要库里存在一台非自营柜，平台承担就必然命中它 ⇒ 拒绝。 */
    private void assertNoNonSelfOperatedDeviceExists() {
        Long nonSelf = deviceInfoMapper.selectCount(Wrappers.<DeviceInfo>lambdaQuery()
                .and(w -> w.isNull(DeviceInfo::getCoopMode)
                        .or().ne(DeviceInfo::getCoopMode, COOP_MODE_SELF)));
        if (nonSelf != null && nonSelf > 0) {
            throw badRequest("平台承担的促销只能投自营柜机：当前投放范围为全部柜机，"
                    + "其中含 " + nonSelf + " 台非自营柜机，请改选指定自营柜机范围或改为商户承担");
        }
    }

    private void assertExplicitDevicesSelfOperated(Collection<String> deviceIds) {
        Set<String> requested = normalizeIds(deviceIds);
        if (requested.isEmpty()) {
            throw badRequest("平台承担的促销请至少指定一台自营柜机");
        }
        // 柜机 ID 大小写：券范围判定侧按大写比对，存量 ID 可能大小写不一，查询带上变体避免误拒
        Set<String> variants = new LinkedHashSet<>();
        for (String id : requested) {
            variants.add(id);
            variants.add(id.toUpperCase(Locale.ROOT));
            variants.add(id.toLowerCase(Locale.ROOT));
        }
        List<DeviceInfo> found = deviceInfoMapper.selectList(Wrappers.<DeviceInfo>lambdaQuery()
                .in(DeviceInfo::getDeviceId, variants));
        Set<String> foundUpper = new LinkedHashSet<>();
        for (DeviceInfo d : found) {
            if (d.getDeviceId() != null) {
                foundUpper.add(d.getDeviceId().trim().toUpperCase(Locale.ROOT));
            }
        }
        List<String> missing = requested.stream()
                .filter(id -> !foundUpper.contains(id.toUpperCase(Locale.ROOT)))
                .toList();
        if (!missing.isEmpty()) {
            throw badRequest("平台承担的促销只能投自营柜机：指定柜机不存在或已删除，无法核实自营属性："
                    + String.join("、", limit(missing)));
        }
        assertAllSelfOperated(found);
    }

    private void assertMerchantDevicesSelfOperated(Collection<String> merchantIds) {
        Set<String> ids = normalizeIds(merchantIds);
        if (ids.isEmpty()) {
            throw badRequest("平台承担的促销按商户投放时请至少选择一个商户");
        }
        List<DeviceInfo> devices = deviceInfoMapper.selectList(Wrappers.<DeviceInfo>lambdaQuery()
                .in(DeviceInfo::getMerchantId, ids));
        if (devices.isEmpty()) {
            throw badRequest("平台承担的促销只能投自营柜机：所选商户名下暂无柜机，无法核实自营属性，"
                    + "请改选指定自营柜机范围");
        }
        assertAllSelfOperated(devices);
    }

    private void assertLineManagerDevicesSelfOperated(Collection<Long> managerIds) {
        if (managerIds == null || managerIds.isEmpty()) {
            throw badRequest("平台承担的促销按线长投放时请至少选择一位线长");
        }
        List<LineDevice> bindings = lineDeviceMapper.selectList(Wrappers.<LineDevice>lambdaQuery()
                .in(LineDevice::getManagerId, managerIds)
                .eq(LineDevice::getStatus, "ACTIVE"));
        Set<String> deviceIds = new LinkedHashSet<>();
        for (LineDevice b : bindings) {
            if (b.getDeviceId() != null && !b.getDeviceId().isBlank()) {
                deviceIds.add(b.getDeviceId().trim());
            }
        }
        if (deviceIds.isEmpty()) {
            throw badRequest("平台承担的促销只能投自营柜机：所选线长当前未绑定柜机，无法核实自营属性，"
                    + "请改选指定自营柜机范围");
        }
        assertExplicitDevicesSelfOperated(deviceIds);
    }

    /** 纯判定（单测直接钉）：任一柜 coop_mode 非 SELF 即拒绝，消息带柜机 ID 便于运营定位。 */
    static void assertAllSelfOperated(Collection<DeviceInfo> devices) {
        List<String> offenders = new ArrayList<>();
        for (DeviceInfo d : devices) {
            String mode = d.getCoopMode() == null ? "" : d.getCoopMode().trim();
            if (!COOP_MODE_SELF.equalsIgnoreCase(mode)) {
                offenders.add(d.getDeviceId() + "(" + (mode.isEmpty() ? "未分类" : mode) + ")");
            }
        }
        if (!offenders.isEmpty()) {
            throw badRequest("平台承担的促销只能投自营柜机：投放范围含非自营柜机 "
                    + String.join("、", limit(offenders))
                    + (offenders.size() > 5 ? " 等 " + offenders.size() + " 台" : "")
                    + "，请缩小投放范围或改为商户承担");
        }
    }

    private static Set<String> normalizeIds(Collection<String> ids) {
        Set<String> out = new LinkedHashSet<>();
        if (ids != null) {
            for (String id : ids) {
                if (id != null && !id.isBlank()) {
                    out.add(id.trim());
                }
            }
        }
        return out;
    }

    private static List<String> limit(List<String> ids) {
        return ids.size() <= 5 ? ids : ids.subList(0, 5);
    }

    private static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
