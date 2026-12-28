package com.aicabinet.trade.service;

import com.aicabinet.trade.client.JiangyiMerchantClient;
import com.aicabinet.trade.domain.JiangyiDevice;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.JiangyiDeviceMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.time.Instant;
import java.util.Objects;

/**
 * 将邑设备入驻（CB-022，方案 §6.1）：登记 → setDomain 绑定 → 退役。
 *
 * <p>一期入驻流程（真机联调日 1 执行）：</p>
 * <ol>
 *   <li>{@link #register}：登记 jiangyi_device（status=UNBOUND），deviceId 与 device_info
 *       同域（我方业务域柜机 ID）；</li>
 *   <li>{@link #bindDomain}：调将邑 setDomain（tenantId+secret，env-only）把设备的
 *       domain/socketUrl 指向我方 → 取 identifier（setDomain 返回值存疑，缺失时
 *       getIdentifier 兜底）→ status=BOUND；</li>
 *   <li>设备侧 modifyAffiliationTenant 由本服务一并执行（新设备还需 confirmActivate，
 *       V16 §5.4.10——一期测试柜已在将邑平台实验过，无需激活，暂不实现）。</li>
 * </ol>
 *
 * <p>RETIRED 设备拒绝一切上报与路由（gateway 校验 status）。</p>
 */
@Service
public class JiangyiOnboardingService {

    private static final Logger log = LoggerFactory.getLogger(JiangyiOnboardingService.class);

    private final JiangyiDeviceMapper jiangyiDeviceMapper;
    private final DeviceInfoMapper deviceInfoMapper;
    private final JiangyiMerchantClient jiangyiMerchantClient;
    private final JiangyiDeviceDirectory jiangyiDeviceDirectory;
    private final SystemConfigService systemConfigService;
    private final AdminAuditService auditService;
    private final MerchantScopeService merchantScopeService;
    private final long tenantId;
    private final String secret;

    public JiangyiOnboardingService(JiangyiDeviceMapper jiangyiDeviceMapper,
                                    DeviceInfoMapper deviceInfoMapper,
                                    JiangyiMerchantClient jiangyiMerchantClient,
                                    JiangyiDeviceDirectory jiangyiDeviceDirectory,
                                    SystemConfigService systemConfigService,
                                    AdminAuditService auditService,
                                    MerchantScopeService merchantScopeService,
                                    @Value("${JIANGYI_TENANT_ID:0}") long tenantId,
                                    @Value("${JIANGYI_SECRET:}") String secret) {
        this.jiangyiDeviceMapper = jiangyiDeviceMapper;
        this.deviceInfoMapper = deviceInfoMapper;
        this.jiangyiMerchantClient = jiangyiMerchantClient;
        this.jiangyiDeviceDirectory = jiangyiDeviceDirectory;
        this.systemConfigService = systemConfigService;
        this.auditService = auditService;
        this.merchantScopeService = merchantScopeService;
        this.tenantId = tenantId;
        this.secret = secret;
    }

    /** 登记设备（幂等：按 deviceSn 判存；deviceId 冲突视为配置错误直接报错）。 */
    public JiangyiDevice register(String deviceId, String deviceSn, String modelName) {
        if (deviceId == null || deviceId.isBlank()) {
            throw new IllegalArgumentException("deviceId 不能为空");
        }
        if (deviceSn == null || deviceSn.isBlank()) {
            throw new IllegalArgumentException("设备 SN 不能为空");
        }
        deviceId = deviceId.trim();
        deviceSn = deviceSn.trim();
        JiangyiDevice existing = jiangyiDeviceMapper.findByDeviceSn(deviceSn);
        if (existing != null) {
            if (!existing.getDeviceId().equals(deviceId)) {
                throw new IllegalStateException("设备 SN 已登记为其他柜机 deviceSn=" + deviceSn
                        + " existingDeviceId=" + existing.getDeviceId());
            }
            if ("RETIRED".equals(existing.getStatus())) {
                // 已退役行不能当「登记成功」返回：前端会提示继续绑定，绑定又必失败
                throw new IllegalStateException(
                        "该设备已退役，不能重新登记接入；如需复用请联系平台管理员处理退役档案：deviceId="
                                + deviceId);
            }
            if (modelName != null && !modelName.isBlank()
                    && !modelName.trim().equals(existing.getModelName())) {
                existing.setModelName(modelName.trim());
                existing.setUpdatedAt(Instant.now());
                jiangyiDeviceMapper.updateById(existing);
                jiangyiDeviceDirectory.evict(deviceId);
            }
            return existing;
        }
        JiangyiDevice byId = jiangyiDeviceMapper.selectById(deviceId);
        if (byId != null) {
            throw new IllegalStateException("该柜机已登记其他 SN（" + byId.getDeviceSn()
                    + "），请先核对铭牌或在未绑定态修改 SN：deviceId=" + deviceId);
        }
        Instant now = Instant.now();
        JiangyiDevice device = new JiangyiDevice();
        device.setDeviceId(deviceId);
        device.setDeviceSn(deviceSn);
        device.setModelName(modelName);
        device.setStatus("UNBOUND");
        device.setTokenVersion(0L);
        device.setCreatedAt(now);
        device.setUpdatedAt(now);
        jiangyiDeviceMapper.insert(device);
        jiangyiDeviceDirectory.evict(deviceId);
        log.info("jiangyi device registered deviceId={} deviceSn={} status=UNBOUND", deviceId, deviceSn);
        return device;
    }

    /**
     * setDomain 绑定：将设备 domain/socketUrl 指向我方并落 identifier，status=BOUND。
     * domain/socketUrl 由部署侧提供（nginx 公网 HTTPS/WSS 地址）。
     */
    public JiangyiDevice bindDomain(String deviceSn, String domain, String socketUrl) {
        if (tenantId <= 0 || secret == null || secret.isBlank()) {
            throw new IllegalStateException("将邑租户凭据未配置（JIANGYI_TENANT_ID/JIANGYI_SECRET）");
        }
        JiangyiDevice device = jiangyiDeviceMapper.findByDeviceSn(deviceSn);
        if (device == null) {
            throw new IllegalStateException("设备未登记，请先 register：deviceSn=" + deviceSn);
        }
        if ("RETIRED".equals(device.getStatus())) {
            throw new IllegalStateException("设备已退役，禁止绑定：deviceSn=" + deviceSn);
        }
        // 成因注释（2026-10-19 实证）：将邑云 setDomain 的 socketUrl 为必填（缺省报
        // status=503「socketUrl不能为空」），而 UI 一直宣传「默认自动生成」但后端从未
        // 实现（原样透传 null）——此处补齐：为空时按 V16 §4.2.2 惯例从 domain 推导
        // https://host → wss://host/websocket
        String d = normalizeDomain(domain);
        String effectiveSocketUrl = socketUrl == null || socketUrl.isBlank()
                ? deriveSocketUrl(d)
                : requireSocketUrl(socketUrl);
        log.info("jiangyi setDomain socketUrl resolved domain={} provided={} effective={}",
                d, socketUrl == null ? "null" : "blank→derived", effectiveSocketUrl);
        // ① setDomain（将邑侧把设备指向我方）；返回 identifier 存疑（文档笔误），有则采纳
        String identifier = jiangyiMerchantClient
                .setDomain(tenantId, secret, d, effectiveSocketUrl)
                // ② 兜底：getIdentifier（SN → 将邑签发编码，如 CQYB11253）
                .or(() -> jiangyiMerchantClient.getIdentifier(deviceSn))
                .orElseThrow(() -> new IllegalStateException(
                        "setDomain/getIdentifier 均未返回 identifier，deviceSn=" + deviceSn));
        // ③ 设备绑租户（幂等；已在租户下时重复执行无害）
        jiangyiMerchantClient.modifyAffiliationTenant(deviceSn, tenantId);

        device.setIdentifier(identifier);
        device.setStatus("BOUND");
        device.setUpdatedAt(Instant.now());
        jiangyiDeviceMapper.updateById(device);
        jiangyiDeviceDirectory.evict(device.getDeviceId());
        log.info("jiangyi device bound deviceId={} deviceSn={} identifier={} status=BOUND",
                device.getDeviceId(), deviceSn, identifier);
        return device;
    }

    /**
     * 租户级 setDomain（2026-10-20，系统参数设置「将邑接入」区块的落点）。
     *
     * <p><b>为什么是全局</b>：{@code /platform/tenant/setDomain} 参数只有
     * tenantId+secret+domain+socketUrl——作用域是<b>云侧租户账号</b>（不是我方商户），
     * 一次调用覆盖该账号下全部设备，与单台柜机无关。设备卡的 bind 流程（{@link #bindDomain}）保留给首次入驻，
     * 但 BOUND 设备的卡片不再显示接入表单 ⇒ 本方法是唯一「重新下发」入口。</p>
     *
     * <p><b>成因注释</b>：2026-10-20 WS 停摆复盘发现 setDomain 正道从未被调用过
     * （trade 日志 30h 计数=0），唯一生效的写入是商户后台 offnet 表单（无网络兜底缓存语义）；
     * 且设备卡接入表单 v-if=UNBOUND，BOUND 态无法补发。故增设本全局入口。</p>
     *
     * <p>成功后把最近下发值落 SystemConfig（jiangyi.tenant.domain / socketUrl / pushedAt），
     * 供参数设置页回显。这是对厂商云<b>共享状态</b>的写：租户下所有设备都会受影响。</p>
     *
     * <p>🔴 <b>此处的「租户」是将邑云侧的账号（env {@code JIANGYI_TENANT_ID} 单例），不是我方商户</b>：
     * 一次调用会把全平台所有将邑柜的上报地址与 WS 目标一起切走。MA-315（2026-11-17 对抗验证轮）：
     * 本方法原来只靠 {@code ops:device:edit} 功能码，而 {@code OpsDeviceScopeInterceptor} 只拦
     * 路径里有 {@code {deviceId}} 的端点 ⇒ 域受限运营（role 2 持有该码，V118/V8 实证）可绕过
     * 数据范围把别人的柜机整体改指到任意域名。判据改为**平台全局账号**（与拦截器同口径的
     * {@link MerchantScopeService#isGlobalScope}）才能下发，null 操作者一并拒绝。</p>
     */
    public TenantDomainView setTenantDomain(Long operatorId, String domain, String socketUrl) {
        if (operatorId == null || !merchantScopeService.isGlobalScope(operatorId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "租户级 setDomain 会切走全部将邑柜的上报与 WS 目标，仅平台全局账号可操作");
        }
        if (tenantId <= 0 || secret == null || secret.isBlank()) {
            throw new IllegalStateException("将邑租户凭据未配置（JIANGYI_TENANT_ID/JIANGYI_SECRET）");
        }
        String d = normalizeDomain(domain);
        String effectiveSocketUrl = socketUrl == null || socketUrl.isBlank()
                ? deriveSocketUrl(d)
                : requireSocketUrl(socketUrl);
        log.info("jiangyi tenant setDomain domain={} providedSocketUrl={} effectiveSocketUrl={}",
                d, socketUrl == null ? "null" : "blank→derived", effectiveSocketUrl);
        // data 形态不定（实测 200 时 data:null）——identifier 语义属单设备绑定，这里不采纳
        jiangyiMerchantClient.setDomain(tenantId, secret, d, effectiveSocketUrl);
        String pushedAt = Instant.now().toString();
        systemConfigService.upsert("jiangyi.tenant.domain", d, "将邑接入：设备请求http地址（租户级，最近一次 setDomain 下发值）");
        systemConfigService.upsert("jiangyi.tenant.socketUrl", effectiveSocketUrl, "将邑接入：websocket地址（租户级，最近一次 setDomain 下发值）");
        systemConfigService.upsert("jiangyi.tenant.pushedAt", pushedAt, "将邑接入：最近一次 setDomain 下发时间");
        log.info("jiangyi tenant setDomain done domain={} socketUrl={}", d, effectiveSocketUrl);
        // MA-117：这是对**厂商云共享状态**的写——租户下所有设备的上报/WS 目标随之切换，
        // 出事必须能回答「谁切的、切到哪」，此前零归因。
        auditService.appendLog(operatorId, "JIANGYI_TENANT_DOMAIN_SET", "JIANGYI_TENANT",
                String.valueOf(tenantId), "domain=" + d + ",socketUrl=" + effectiveSocketUrl);
        return new TenantDomainView(d, effectiveSocketUrl, pushedAt);
    }

    /** setTenantDomain 的返回视图（最近一次全局下发的实际生效值）。 */
    public record TenantDomainView(String domain, String socketUrl, String pushedAt) {
    }

    /**
     * socketUrl 缺省推导（V16 §4.2.2 组装规则：「地址+设备编号+token，这里只需要设置前面的地址，
     * 设备号和 token 在代码中组装」）。正确前缀到 /websocket/device/ 为止（§4.3.1 完整地址示例反推）。
     * <p>成因注释（2026-10-19 晚，logcat 二次实证）：只取 scheme+authority，**剥离 path**——
     * 将邑云 sendDeviceDomain 下发的 msgContent 实测带 path（{@code https://lingshouapi.hunanjysmart.com/device}，
     * device-log.txt 10-08 15:02:00 明文），若 path 带进 wss 前缀会拼出
     * {@code wss://host/device/websocket/device/} 非法路径。现网我方 domain 无 path，此修幂等。
     */
    /**
     * domain 统一校验（租户级与单设备 bind 共用同一厂商接口，口径必须一致）：
     * 我方 nginx 只把 /jiangyi/* 路由到网关，domain 必须带尾段，否则设备过来全 404。
     */
    private static String normalizeDomain(String domain) {
        String d = domain == null ? "" : domain.trim();
        while (d.endsWith("/")) {
            d = d.substring(0, d.length() - 1);
        }
        if (!d.endsWith("/jiangyi/api")) {
            throw new IllegalArgumentException("domain 必须含 /jiangyi/api 尾段，如 https://host/jiangyi/api");
        }
        return d;
    }

    private static String requireSocketUrl(String socketUrl) {
        String url = socketUrl.trim();
        if (!url.startsWith("wss://") && !url.startsWith("ws://")) {
            throw new IllegalArgumentException("socketUrl 必须以 wss:// 或 ws:// 开头");
        }
        return url;
    }

    private static String deriveSocketUrl(String domain) {
        String d = domain.trim();
        URI uri = URI.create(d.contains("://") ? d : "https://" + d);
        String authority = uri.getRawAuthority();
        if (authority == null || authority.isBlank()) {
            throw new IllegalArgumentException("domain 缺 authority，无法推导 socketUrl: " + domain);
        }
        boolean secure = "https".equalsIgnoreCase(uri.getScheme())
                || "wss".equalsIgnoreCase(uri.getScheme())
                || uri.getScheme() == null;
        return (secure ? "wss://" : "ws://") + authority + "/websocket/device/";
    }

    /** 退役：拒绝一切后续路由与上报（gateway 校验 status）。 */
    public JiangyiDevice retire(Long operatorId, String deviceId) {
        JiangyiDevice device = jiangyiDeviceMapper.selectById(deviceId);
        if (device == null) {
            throw new IllegalStateException("将邑设备不存在：deviceId=" + deviceId);
        }
        boolean alreadyRetired = "RETIRED".equals(device.getStatus());
        Instant now = Instant.now();
        device.setStatus("RETIRED");
        device.setUpdatedAt(now);
        jiangyiDeviceMapper.updateById(device);
        // 纵深防御：退役同时关 token 签发并 bump 版本，已发 token 即刻失效，
        // 不只靠 gateway 的 status=BOUND 校验（存量已退役但仍激活的行也一并收口）
        device.setAuthEnabled(false);
        jiangyiDeviceMapper.setAuthEnabled(deviceId, false, now);
        jiangyiDeviceMapper.bumpTokenVersion(deviceId, now);
        jiangyiDeviceDirectory.evict(deviceId);
        if (alreadyRetired) {
            log.info("jiangyi device retire idempotent deviceId={}", deviceId);
            return jiangyiDeviceMapper.selectById(deviceId);
        }
        // MA-117：退役=拒绝一切后续路由与上报（gateway 校验 status），不可逆；operatorId 为 null
        // 表示内部通道（JiangyiInternalController）触发，如实记为 system 归因。
        auditService.appendLog(operatorId, "JIANGYI_DEVICE_RETIRE", "JIANGYI_DEVICE", deviceId,
                operatorId == null ? "by=system(internal)" : "by=ops");
        log.info("jiangyi device retired deviceId={}", deviceId);
        return device;
    }

    /**
     * token 签发激活开关（审计 A1/P0-3，2026-10-15 拍板块 B）：SN 为出厂可枚举标识，
     * 仅凭「已登记+BOUND」无法防仿冒——运营台逐台激活后方可领 token。
     * 关闭时同步 bump token_version：已发 token（exp 7 天）即刻失效，不能只关开关。
     */
    public JiangyiDevice setDeviceAuthEnabled(String deviceId, boolean enabled) {
        JiangyiDevice device = jiangyiDeviceMapper.selectById(deviceId);
        if (device == null) {
            throw new IllegalStateException("将邑设备不存在：deviceId=" + deviceId);
        }
        if ("RETIRED".equals(device.getStatus())) {
            throw new IllegalStateException("已退役设备不能变更激活状态：deviceId=" + deviceId);
        }
        Instant now = Instant.now();
        jiangyiDeviceMapper.setAuthEnabled(deviceId, enabled, now);
        if (!enabled) {
            jiangyiDeviceMapper.bumpTokenVersion(deviceId, now);
        }
        jiangyiDeviceDirectory.evict(deviceId);
        log.info("jiangyi device auth {} deviceId={} tokenVersion={}",
                enabled ? "ACTIVATED" : "DEACTIVATED+REVOKED", deviceId, device.getTokenVersion());
        return jiangyiDeviceMapper.selectById(deviceId);
    }

    // ---------- 运营后台入口（CB-022 收尾：登记/绑定从手工 SQL 升级为后台 UI） ----------

    /** 按我方柜机 ID 查绑定档案；null = 未登记（后台展示「未接入」态）。 */
    public JiangyiDevice findByDeviceId(String deviceId) {
        return deviceId == null || deviceId.isBlank() ? null : jiangyiDeviceMapper.selectById(deviceId);
    }

    /**
     * 后台登记：前置校验柜机档案存在（防对不存在的 deviceId 造出孤儿绑定），
     * 再走幂等 register（按 SN 判存）。
     */
    public JiangyiDevice registerForDevice(String deviceId, String deviceSn, String modelName) {
        if (deviceId == null || deviceId.isBlank()) {
            throw new IllegalArgumentException("deviceId 不能为空");
        }
        if (deviceInfoMapper.selectById(deviceId) == null) {
            throw new IllegalArgumentException("柜机不存在，请先在设备管理创建柜机档案：" + deviceId);
        }
        return register(deviceId, deviceSn, modelName);
    }

    /**
     * 后台绑定：deviceId → 已登记 SN → setDomain（将邑租户凭据 env-only）。
     *
     * <p>🔴 与 {@link #setTenantDomain} 同一厂商接口、同一租户级作用域：一次调用切走
     * 全平台柜机的上报/WS 目标。MA-315 只给租户级入口加了全局账号闸，单设备 bind
     * 若只靠 ops:device:edit + 单设备数据范围，域受限运营借自己一台柜即可绕过——
     * 故此处同口径要求平台全局账号。</p>
     */
    public JiangyiDevice bindForDevice(Long operatorId, String deviceId, String domain,
                                       String socketUrl) {
        if (operatorId == null || !merchantScopeService.isGlobalScope(operatorId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "接入绑定调用的是租户级 setDomain，会切走全部将邑柜的上报与 WS 目标，"
                            + "仅平台全局账号可操作；域受限运营请联系平台管理员完成首次接入");
        }
        JiangyiDevice device = findByDeviceId(deviceId);
        if (device == null) {
            throw new IllegalStateException("设备未登记，请先登记将邑 SN：deviceId=" + deviceId);
        }
        return bindDomain(device.getDeviceSn(), domain, socketUrl);
    }

    /**
     * 后台修改 SN（2026-10-19）：登记时 SN 抄错（铭牌 J/1、O/0 易混）的纠正入口。
     * 仅限 UNBOUND——BOUND 设备的 identifier 与将邑侧 setDomain 指向都跟 SN 走，
     * 直接改 SN 会造成 identifier 悬空，须退役后重新登记+接入。
     */
    public JiangyiDevice updateDeviceSn(String deviceId, String newSn) {
        Objects.requireNonNull(newSn, "newSn");
        String sn = newSn.trim();
        if (sn.isEmpty()) {
            throw new IllegalArgumentException("设备 SN 不能为空");
        }
        JiangyiDevice device = jiangyiDeviceMapper.selectById(deviceId);
        if (device == null) {
            throw new IllegalStateException("将邑设备不存在：deviceId=" + deviceId);
        }
        if ("RETIRED".equals(device.getStatus())) {
            throw new IllegalStateException("已退役设备不能修改 SN：deviceId=" + deviceId);
        }
        if (!"UNBOUND".equals(device.getStatus())) {
            throw new IllegalStateException(
                    "已绑定设备不能直接修改 SN（identifier 跟 SN 走），请先退役再重新登记接入：deviceSn="
                            + device.getDeviceSn());
        }
        if (sn.equals(device.getDeviceSn())) {
            return device; // 幂等：SN 未变化
        }
        JiangyiDevice conflict = jiangyiDeviceMapper.findByDeviceSn(sn);
        if (conflict != null) {
            throw new IllegalStateException("该 SN 已登记为其他柜机：deviceSn=" + sn
                    + " existingDeviceId=" + conflict.getDeviceId());
        }
        String oldSn = device.getDeviceSn();
        device.setDeviceSn(sn);
        device.setUpdatedAt(Instant.now());
        jiangyiDeviceMapper.updateById(device);
        jiangyiDeviceDirectory.evict(device.getDeviceId());
        log.info("jiangyi device sn updated deviceId={} oldSn={} newSn={}", deviceId, oldSn, sn);
        return device;
    }

    /**
     * 登记工控机机型（将邑原值 "76"/"88"）：模型预生成与下发时按与厂商模型文件的
     * industrialControlModel 字符串相等校验，登记错会导致 model-sync/model-push 全部拒绝。
     */
    public JiangyiDevice setIndustrialControlModel(String deviceId, String industrialControlModel) {
        String value = industrialControlModel == null ? "" : industrialControlModel.trim();
        if (value.isEmpty()) {
            throw new IllegalArgumentException("工控机机型不能为空");
        }
        if (value.length() > 16) {
            throw new IllegalArgumentException("工控机机型过长（最多 16 字符）：" + value);
        }
        JiangyiDevice device = jiangyiDeviceMapper.selectById(deviceId);
        if (device == null) {
            throw new IllegalStateException("将邑设备不存在：deviceId=" + deviceId);
        }
        if ("RETIRED".equals(device.getStatus())) {
            throw new IllegalStateException("已退役设备不能登记工控机机型：deviceId=" + deviceId);
        }
        if (value.equals(device.getIndustrialControlModel())) {
            return device; // 幂等：机型未变化
        }
        jiangyiDeviceMapper.updateIndustrialControlModel(deviceId, value, Instant.now());
        jiangyiDeviceDirectory.evict(deviceId);
        log.info("jiangyi device industrial control model updated deviceId={} oldValue={} newValue={}",
                deviceId, device.getIndustrialControlModel(), value);
        return jiangyiDeviceMapper.selectById(deviceId);
    }

    /**
     * 将邑侧激活（V16 §5.4.10 confirmActivate，2026-10-19）：出厂未入库设备在将邑云查无
     * SN（getIdentifier 报「设备sn获取设备为空」），须先用铭牌「设备号」confirmActivate
     * 入库。identifier 缺失时由本方法入参补录（铭牌手工核对），传了就落库。
     */
    public JiangyiDevice activateAtJiangyi(String deviceId, String identifier, String deviceName,
                                           String deviceAddress, boolean hasScreen) {
        JiangyiDevice device = jiangyiDeviceMapper.selectById(deviceId);
        if (device == null) {
            throw new IllegalStateException("将邑设备不存在：deviceId=" + deviceId);
        }
        if ("RETIRED".equals(device.getStatus())) {
            throw new IllegalStateException("已退役设备不能激活：deviceId=" + deviceId);
        }
        String effectiveIdentifier = identifier == null || identifier.isBlank()
                ? device.getIdentifier()
                : identifier.trim();
        if (effectiveIdentifier == null || effectiveIdentifier.isBlank()) {
            throw new IllegalStateException(
                    "缺少设备编码（identifier）：请对照柜体铭牌「设备号」（CQYBxxxxx）填入");
        }
        jiangyiMerchantClient.confirmActivate(effectiveIdentifier, device.getDeviceSn(),
                deviceName, deviceAddress, hasScreen ? "has" : "no");
        if (!effectiveIdentifier.equals(device.getIdentifier())) {
            device.setIdentifier(effectiveIdentifier);
            device.setUpdatedAt(Instant.now());
            jiangyiDeviceMapper.updateById(device);
            jiangyiDeviceDirectory.evict(device.getDeviceId());
        }
        log.info("jiangyi device activated at vendor deviceId={} identifier={} deviceSn={}",
                deviceId, effectiveIdentifier, device.getDeviceSn());
        return device;
    }
}
