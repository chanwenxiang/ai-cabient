package com.aicabinet.trade.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.StringHttpMessageConverter;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.http.converter.json.MappingJackson2YamlHttpMessageConverter;

/**
 * 钉住 WebConfig 只保留 JSON 内容协商（2026-12-27 未登录实测：springdoc 传递
 * 依赖带入 YAML 转换器后，Accept: application/yaml 可让全部 API 以 YAML 返回）。
 */
class WebConfigMessageConvertersTest {

    @Test
    void yamlConverterRemovedJsonAndStringKept() {
        // extendMessageConverters 不使用构造注入字段，传 null 即可
        WebConfig config = new WebConfig(null, null, null, null, null, null, null);
        List<HttpMessageConverter<?>> converters = new ArrayList<>(List.of(
                new MappingJackson2HttpMessageConverter(),
                new MappingJackson2YamlHttpMessageConverter(),
                new StringHttpMessageConverter()));

        config.extendMessageConverters(converters);

        assertEquals(2, converters.size());
        assertTrue(converters.stream()
                .noneMatch(MappingJackson2YamlHttpMessageConverter.class::isInstance));
        assertTrue(converters.stream()
                .anyMatch(MappingJackson2HttpMessageConverter.class::isInstance));
    }
}
