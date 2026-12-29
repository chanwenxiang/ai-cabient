package com.aicabinet.trade.service;

import com.aicabinet.common.dto.SystemConfigDto;
import com.aicabinet.trade.config.AlipayMiniProperties;
import com.aicabinet.trade.config.AlipayProperties;
import com.aicabinet.trade.config.PayScoreProperties;
import com.aicabinet.trade.config.QrProperties;
import com.aicabinet.trade.config.SecurityProperties;
import com.aicabinet.trade.config.WeChatMiniAppProperties;
import com.aicabinet.trade.config.WeChatPayProperties;
import com.aicabinet.trade.config.WeChatWebProperties;
import com.aicabinet.trade.domain.SystemConfig;
import com.aicabinet.trade.mapper.SystemConfigHistoryMapper;
import com.aicabinet.trade.mapper.SystemConfigMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.lenient;

/**
 * 敏感配置脱敏口径（2026-11-02；第9轮残留补齐后端 DTO 掩码 + valueSet + 占位保留）：
 * 列表/DTO 只下发掩码、历史/审计按敏感键脱敏，避免 webhook/签名密钥/SMTP 密码
 * 经接口或「配置版本」回读；更新回传掩码占位不覆盖原值。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class SystemConfigSensitiveMaskTest {

    @Mock private SystemConfigMapper repository;
    @Mock private SystemConfigHistoryMapper historyRepository;
    @Mock private AdminAuditService auditService;
    @Mock private DistributedLockService distributedLockService;

    private final Map<String, SystemConfig> db = new HashMap<>();

    private SystemConfigService service(boolean mockEnabled) {
        SystemConfigService service = new SystemConfigService(
                repository,
                historyRepository,
                auditService,
                new SecurityProperties(mockEnabled),
                new AlipayProperties(false, "", "", "", "", "", "", "", "", "", "", "", ""),
                new AlipayMiniProperties(false, ""),
                new WeChatPayProperties(false, "", "", "", "", "", "", "", true),
                new PayScoreProperties(false, false, 550, false, "", "", "", ""),
                new WeChatWebProperties(false, "", ""),
                new WeChatMiniAppProperties(false, "", "", "", "", "", "", "", "", "", "", "formal"),
                new QrProperties("", "", "", "", ""),
                com.aicabinet.trade.config.MerchantDailyReportProperties.disabled(),
                distributedLockService,
                null);
        ReflectionTestUtils.setField(service, "self", service);
        lenient().when(repository.findAll()).thenAnswer(inv -> List.copyOf(db.values()));
        lenient().when(repository.findById(anyString()))
                .thenAnswer(inv -> Optional.ofNullable(db.get(inv.getArgument(0))));
        lenient().when(repository.findByIdForUpdate(anyString()))
                .thenAnswer(inv -> Optional.ofNullable(db.get(inv.getArgument(0))));
        // BaseTradeMapper.save 是接口 default 方法：when(repository.save(any())) 会先执行真实
        // default 方法（传 null 触发 extractId NPE）；用 doAnswer 才能正确拦截。
        doAnswer(inv -> {
            SystemConfig c = inv.getArgument(0);
            db.put(c.getConfigKey(), c);
            return c;
        }).when(repository).save(any());
        lenient().when(distributedLockService.tryLock(anyString(), anyLong(), anyLong()))
                .thenReturn(true);
        return service;
    }

    private void seed(String key, String value) {
        SystemConfig c = new SystemConfig();
        c.setConfigKey(key);
        c.setConfigValue(value);
        db.put(key, c);
    }

    @Test
    void sensitiveKeysAreMasked() {
        assertThat(SystemConfigService.isSensitiveKey("ops.alert.email.password")).isTrue();
        assertThat(SystemConfigService.isSensitiveKey("ops.alert.feishu_webhook")).isTrue();
        assertThat(SystemConfigService.isSensitiveKey("ops.alert.feishu_sign_secret")).isTrue();
        assertThat(SystemConfigService.isSensitiveKey("ops.alert.dingtalk_webhook")).isTrue();
        assertThat(SystemConfigService.isSensitiveKey("ops.alert.wecom_webhook")).isTrue();
        assertThat(SystemConfigService.isSensitiveKey("ops.alert.webhook")).isTrue();
        assertThat(SystemConfigService.isSensitiveKey("dispute.sla.webhook")).isTrue();
        assertThat(SystemConfigService.isSensitiveKey("ops.alert.escalation_phone_webhook")).isTrue();
        assertThat(SystemConfigService.isSensitiveKey("ops.alert.escalation_sms_webhook")).isTrue();
        assertThat(SystemConfigService.isSensitiveKey("ops.wechat.app_secret")).isTrue();
        assertThat(SystemConfigService.isSensitiveKey("oss.access_key")).isTrue();
        assertThat(SystemConfigService.maskValue("ops.alert.email.password", "VEOi6c...")).isEqualTo("******");
    }

    @Test
    void nonSensitiveAndBlankValuesAreNotMasked() {
        assertThat(SystemConfigService.isSensitiveKey("ops.alert.email.to")).isFalse();
        assertThat(SystemConfigService.isSensitiveKey("consumer.service_phone")).isFalse();
        assertThat(SystemConfigService.maskValue("ops.alert.email.to", "a@b.com")).isEqualTo("a@b.com");
        assertThat(SystemConfigService.maskValue("ops.alert.email.password", "")).isEmpty();
        assertThat(SystemConfigService.maskValue("ops.alert.email.password", null)).isNull();
    }

    @Test
    void listAllReturnsMaskWithValueSetAndNeverRawSecret() {
        seed(SystemConfigService.OPS_ALERT_FEISHU_WEBHOOK, "https://example.invalid/hook?token=raw");
        seed(SystemConfigService.OPS_ALERT_FEISHU_SIGN_SECRET, "raw-sign-secret");
        seed(SystemConfigService.OPS_ALERT_EMAIL_PASSWORD, "raw-smtp-password");
        seed("ops.alert.dingtalk_webhook", "");
        seed("ops.alert.email.to", "a@b.com");

        List<SystemConfigDto> rows = service(false).listAll();

        assertThat(rows).allSatisfy(row -> assertThat(row.configValue())
                .doesNotContain("raw"));
        assertThat(rows).filteredOn(r -> r.configKey().endsWith("webhook")
                        || r.configKey().endsWith("sign_secret")
                        || r.configKey().endsWith("password"))
                .allSatisfy(row -> {
                    if (row.valueSet()) {
                        assertThat(row.configValue()).isEqualTo(SystemConfigService.MASKED_VALUE);
                    } else {
                        assertThat(row.configValue()).isEmpty();
                    }
                });
        assertThat(rows).filteredOn(r -> r.configKey().equals("ops.alert.dingtalk_webhook"))
                .singleElement().satisfies(row -> assertThat(row.valueSet()).isFalse());
        assertThat(rows).filteredOn(r -> r.configKey().equals("ops.alert.email.to"))
                .singleElement().satisfies(row -> {
                    assertThat(row.configValue()).isEqualTo("a@b.com");
                    assertThat(row.valueSet()).isTrue();
                });
    }

    @Test
    void upsertMaskedPlaceholderKeepsOriginalSecret() {
        seed(SystemConfigService.OPS_ALERT_EMAIL_PASSWORD, "raw-smtp-password");
        SystemConfigService service = service(false);

        SystemConfigDto saved = service.upsert(SystemConfigService.OPS_ALERT_EMAIL_PASSWORD,
                SystemConfigService.MASKED_VALUE, "改说明不改密码", 1L);

        assertThat(db.get(SystemConfigService.OPS_ALERT_EMAIL_PASSWORD).getConfigValue())
                .isEqualTo("raw-smtp-password");
        assertThat(saved.configValue()).isEqualTo(SystemConfigService.MASKED_VALUE);
        assertThat(saved.valueSet()).isTrue();

        // 输入新值才覆盖，且回包仍只给掩码
        SystemConfigDto replaced = service.upsert(SystemConfigService.OPS_ALERT_EMAIL_PASSWORD,
                "new-smtp-password", "轮换", 1L);
        assertThat(db.get(SystemConfigService.OPS_ALERT_EMAIL_PASSWORD).getConfigValue())
                .isEqualTo("new-smtp-password");
        assertThat(replaced.configValue()).isEqualTo(SystemConfigService.MASKED_VALUE);
    }

    @Test
    void upsertMaskedPlaceholderKeepsOriginalSuperAdminPhone() {
        // H-05：前端曾把超管回落手机号当密钥回填 ******，保存覆盖落库致值班回落失效；
        // 掩码占位对 phone 键同样表示不修改，脱敏号原样回传亦然，部分编辑星号拒绝。
        seed(SystemConfigService.OPS_ALERT_SUPER_ADMIN_PHONE, "13812341234");
        SystemConfigService service = service(false);

        SystemConfigDto saved = service.upsert(SystemConfigService.OPS_ALERT_SUPER_ADMIN_PHONE,
                SystemConfigService.MASKED_VALUE, "改说明不改号码", 1L);
        assertThat(db.get(SystemConfigService.OPS_ALERT_SUPER_ADMIN_PHONE).getConfigValue())
                .isEqualTo("13812341234");
        assertThat(saved.configValue()).isEqualTo("138****1234");
        assertThat(saved.valueSet()).isTrue();

        service.upsert(SystemConfigService.OPS_ALERT_SUPER_ADMIN_PHONE, "138****1234", "脱敏号回传", 1L);
        assertThat(db.get(SystemConfigService.OPS_ALERT_SUPER_ADMIN_PHONE).getConfigValue())
                .isEqualTo("13812341234");

        assertThatThrownBy(() -> service.upsert(SystemConfigService.OPS_ALERT_SUPER_ADMIN_PHONE,
                "139****1234", "部分编辑脱敏号", 1L))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(e -> assertThat(((ResponseStatusException) e).getStatusCode())
                        .isEqualTo(HttpStatus.BAD_REQUEST));
        assertThat(db.get(SystemConfigService.OPS_ALERT_SUPER_ADMIN_PHONE).getConfigValue())
                .isEqualTo("13812341234");

        // 填完整新号才覆盖，回包仍只给脱敏号
        SystemConfigDto replaced = service.upsert(SystemConfigService.OPS_ALERT_SUPER_ADMIN_PHONE,
                "13912345678", "换号", 1L);
        assertThat(db.get(SystemConfigService.OPS_ALERT_SUPER_ADMIN_PHONE).getConfigValue())
                .isEqualTo("13912345678");
        assertThat(replaced.configValue()).isEqualTo("139****5678");
    }

    @Test
    void demoBannerCannotBeTurnedOffWhileMockEnabled() {
        seed(SystemConfigService.OPS_DEMO_DATA_BANNER, "true");
        SystemConfigService mockService = service(true);

        assertThatThrownBy(() -> mockService.upsert(
                SystemConfigService.OPS_DEMO_DATA_BANNER, "false", "关横幅"))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(e -> assertThat(((ResponseStatusException) e).getStatusCode())
                        .isEqualTo(HttpStatus.CONFLICT));
        assertThat(db.get(SystemConfigService.OPS_DEMO_DATA_BANNER).getConfigValue())
                .isEqualTo("true");

        // mock 关闭后可正常调整
        service(false).upsert(SystemConfigService.OPS_DEMO_DATA_BANNER, "false", "生产关横幅");
        assertThat(db.get(SystemConfigService.OPS_DEMO_DATA_BANNER).getConfigValue())
                .isEqualTo("false");
    }

    @Test
    void upsertRosterMaskedPhoneEdited_rejectedAndOriginalKept() {
        String roster = "[{\"name\":\"张三\",\"phone\":\"13812341234\","
                + "\"startHour\":0,\"endHour\":24}]";
        seed(SystemConfigService.OPS_ALERT_ONCALL_ROSTER, roster);
        SystemConfigService service = service(false);

        // 脱敏 JSON 原样回传 = 不修改
        service.upsert(SystemConfigService.OPS_ALERT_ONCALL_ROSTER,
                SystemConfigService.maskValue(SystemConfigService.OPS_ALERT_ONCALL_ROSTER, roster),
                "改说明", 1L);
        assertThat(db.get(SystemConfigService.OPS_ALERT_ONCALL_ROSTER).getConfigValue())
                .isEqualTo(roster);

        // 只改姓名保留脱敏号：此前会把整表号码覆盖成脱敏号，必须拒绝
        String editedMasked = "[{\"name\":\"李四\",\"phone\":\"138****1234\","
                + "\"startHour\":0,\"endHour\":24}]";
        assertThatThrownBy(() -> service.upsert(
                SystemConfigService.OPS_ALERT_ONCALL_ROSTER, editedMasked, "改名", 1L))
                .isInstanceOf(ResponseStatusException.class);
        assertThat(db.get(SystemConfigService.OPS_ALERT_ONCALL_ROSTER).getConfigValue())
                .isEqualTo(roster);
    }

    @Test
    void alertDestinationKeysAreDangerousAndNullOperatorRejected() {
        assertThat(SystemConfigService.isDangerousKey(
                SystemConfigService.OPS_ALERT_FEISHU_WEBHOOK)).isTrue();
        assertThat(SystemConfigService.isDangerousKey(
                SystemConfigService.OPS_ALERT_SUPER_ADMIN_PHONE)).isTrue();
        assertThat(SystemConfigService.isDangerousKey(
                SystemConfigService.OPS_ALERT_EMAIL_TO)).isTrue();
        assertThat(SystemConfigService.isDangerousKey(
                SystemConfigService.OPS_ALERT_ESCALATION_ENABLED)).isTrue();
        seed(SystemConfigService.OPS_ALERT_FEISHU_WEBHOOK, "https://example.com/hook");
        SystemConfigService service = service(false);
        // null 操作者不得直写/删除危险键（此前被当系统任务放行绕过双人复核）
        assertThatThrownBy(() -> service.upsert(SystemConfigService.OPS_ALERT_FEISHU_WEBHOOK,
                "https://example.com/other", "改目的地"))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(e -> assertThat(((ResponseStatusException) e).getStatusCode())
                        .isEqualTo(HttpStatus.FORBIDDEN));
        assertThatThrownBy(() -> service.delete(SystemConfigService.OPS_ALERT_FEISHU_WEBHOOK))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(e -> assertThat(((ResponseStatusException) e).getStatusCode())
                        .isEqualTo(HttpStatus.FORBIDDEN));
        assertThat(db.get(SystemConfigService.OPS_ALERT_FEISHU_WEBHOOK).getConfigValue())
                .isEqualTo("https://example.com/hook");
    }

    @Test
    void alertConfigValues_validatedOnWrite() {
        // 开关拼错、阈值非数值/越界、手机号/值班表/模式/升级类型/收件人非法一律 400
        assertThatThrownBy(() -> SystemConfigService.validateAlertConfigValue(
                SystemConfigService.OPS_ALERT_EMAIL_ENABLED, "ture"))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> SystemConfigService.validateAlertConfigValue(
                SystemConfigService.DEVICE_OFFLINE_THRESHOLD_MINUTES, "abc"))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> SystemConfigService.validateAlertConfigValue(
                SystemConfigService.DEVICE_OFFLINE_THRESHOLD_MINUTES, "31"))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> SystemConfigService.validateAlertConfigValue(
                SystemConfigService.OPS_ALERT_EMAIL_SMTP_PORT, "99999"))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> SystemConfigService.validateAlertConfigValue(
                SystemConfigService.OPS_ALERT_SUPER_ADMIN_PHONE, "12345"))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> SystemConfigService.validateAlertConfigValue(
                SystemConfigService.OPS_ALERT_ONCALL_ROSTER, "{not json"))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> SystemConfigService.validateAlertConfigValue(
                SystemConfigService.OPS_EXCEPTION_ALERT_LOW_MODE, "SOMETIMES"))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> SystemConfigService.validateAlertConfigValue(
                SystemConfigService.OPS_ALERT_ESCALATION_TYPES, "设备离线，DEVICE_OFFLINE"))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> SystemConfigService.validateAlertConfigValue(
                SystemConfigService.OPS_ALERT_EMAIL_TO, "not-an-email"))
                .isInstanceOf(ResponseStatusException.class);

        // 合法值与清空（停用/回落默认）放行
        SystemConfigService.validateAlertConfigValue(
                SystemConfigService.OPS_ALERT_EMAIL_ENABLED, "true");
        SystemConfigService.validateAlertConfigValue(
                SystemConfigService.DEVICE_OFFLINE_THRESHOLD_MINUTES, "2");
        SystemConfigService.validateAlertConfigValue(
                SystemConfigService.OPS_ALERT_ONCALL_ROSTER, "[]");
        SystemConfigService.validateAlertConfigValue(
                SystemConfigService.OPS_ALERT_SUPER_ADMIN_PHONE, "");
        SystemConfigService.validateAlertConfigValue(
                SystemConfigService.OPS_ALERT_ESCALATION_TYPES, "DEVICE_OFFLINE,OPS_EXCEPTION_CREATED");
    }
}
