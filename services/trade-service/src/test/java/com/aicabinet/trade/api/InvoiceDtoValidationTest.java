package com.aicabinet.trade.api;

import com.aicabinet.common.dto.CreateInvoiceRequest;
import com.aicabinet.common.dto.MerchantTaxProfileDto;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T-02（2026-12-23 审查）：发票申请与商户税号资料的税号/邮箱格式校验。
 * 约束挂在 DTO 上由控制器 {@code @Valid} 生效，这里直接断言 Validator 判定结果。
 */
class InvoiceDtoValidationTest {

    private static ValidatorFactory factory;
    private static Validator validator;

    @BeforeAll
    static void setUp() {
        factory = Validation.buildDefaultValidatorFactory();
        validator = factory.getValidator();
    }

    @AfterAll
    static void tearDown() {
        factory.close();
    }

    // ── CreateInvoiceRequest（消费者开票申请）───────────────────────────────

    @Test
    void createInvoice_titleRequired() {
        assertThat(validator.validate(new CreateInvoiceRequest("  ", null, null)))
                .anyMatch(v -> "title".equals(v.getPropertyPath().toString()));
        assertThat(validator.validate(new CreateInvoiceRequest("抬头", null, null))).isEmpty();
    }

    @Test
    void createInvoice_taxNoOptional_butWhenPresentMustBe15to20AlnumUpper() {
        assertThat(validator.validate(new CreateInvoiceRequest("抬头", null, null))).isEmpty();
        assertThat(validator.validate(new CreateInvoiceRequest("抬头", "", null))).isEmpty();
        assertThat(validator.validate(new CreateInvoiceRequest("抬头", "123456789012345", null))).isEmpty();
        assertThat(validator.validate(new CreateInvoiceRequest("抬头", "91330100MA27X8BJ0X", null))).isEmpty();
        assertThat(validator.validate(new CreateInvoiceRequest("抬头", "12345678901234567890", null))).isEmpty();

        assertThat(validator.validate(new CreateInvoiceRequest("抬头", "T1", null)))
                .anyMatch(v -> "taxNo".equals(v.getPropertyPath().toString())
                        && v.getMessage().contains("15-20 位数字或大写字母"));
        assertThat(validator.validate(new CreateInvoiceRequest("抬头", "91330100ma27x8bj0x", null)))
                .anyMatch(v -> "taxNo".equals(v.getPropertyPath().toString()));
        assertThat(validator.validate(new CreateInvoiceRequest("抬头", "9133-0100-MA27X8BJ", null)))
                .anyMatch(v -> "taxNo".equals(v.getPropertyPath().toString()));
    }

    @Test
    void createInvoice_emailOptional_butWhenPresentMustBeValid() {
        assertThat(validator.validate(new CreateInvoiceRequest("抬头", null, null))).isEmpty();
        assertThat(validator.validate(new CreateInvoiceRequest("抬头", null, ""))).isEmpty();
        assertThat(validator.validate(new CreateInvoiceRequest("抬头", null, "finance@example.com"))).isEmpty();

        assertThat(validator.validate(new CreateInvoiceRequest("抬头", null, "not-an-email")))
                .anyMatch(v -> "email".equals(v.getPropertyPath().toString())
                        && v.getMessage().contains("邮箱格式不正确"));
    }

    // ── MerchantTaxProfileDto（商户端税号资料，与前端 business-tax.ts 同口径）────

    @Test
    void taxProfile_taxNoFormatValidated() {
        assertThat(validator.validate(new MerchantTaxProfileDto(
                "M1", "某公司", "91330100MA27X8BJ0X", null, null, null, null))).isEmpty();

        assertThat(validator.validate(new MerchantTaxProfileDto(
                "M1", "某公司", "91330100ma27x8bj0x", null, null, null, null)))
                .anyMatch(v -> "taxNo".equals(v.getPropertyPath().toString())
                        && v.getMessage().contains("15-20 位数字或大写字母"));
        assertThat(validator.validate(new MerchantTaxProfileDto(
                "M1", "某公司", "T1", null, null, null, null)))
                .anyMatch(v -> "taxNo".equals(v.getPropertyPath().toString()));
        assertThat(validator.validate(new MerchantTaxProfileDto(
                "M1", "某公司", " ", null, null, null, null)))
                .anyMatch(v -> "taxNo".equals(v.getPropertyPath().toString()));
    }
}
