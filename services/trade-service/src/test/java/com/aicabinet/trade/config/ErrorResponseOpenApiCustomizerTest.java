package com.aicabinet.trade.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.RequestBody;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 锁定全局错误响应契约注入：标准集齐全、显式响应不覆盖、413 仅 multipart、包体字段与运行时一致。 */
class ErrorResponseOpenApiCustomizerTest {

    private static final Set<String> STANDARD = Set.of("400", "401", "403", "404", "409", "429", "500", "503");

    @Test
    void injectsStandardErrorsAndErrorSchemaWithoutTouchingSuccess() {
        Operation operation = operationWith(new ApiResponses()
                .addApiResponse("200", new ApiResponse().description("ok")));
        OpenAPI openApi = openApiWith("/api/v2/demo", new PathItem().get(operation));

        new ErrorResponseOpenApiCustomizer().customise(openApi);

        assertEquals("ok", operation.getResponses().get("200").getDescription());
        for (String status : STANDARD) {
            ApiResponse ref = operation.getResponses().get(status);
            assertNotNull(ref, "missing standard error " + status);
            assertEquals("#/components/responses/ApiError" + status, ref.get$ref());
        }
        // 非 multipart 端点不声称 413
        assertFalse(operation.getResponses().containsKey("413"));

        // 可复用响应：JSON 内容指向统一错误包体 + X-Trace-Id 头
        ApiResponse badRequest = openApi.getComponents().getResponses().get("ApiError400");
        assertNotNull(badRequest);
        assertNotNull(badRequest.getDescription());
        assertEquals("#/components/schemas/ApiErrorResponse",
                badRequest.getContent().get("application/json").getSchema().get$ref());
        assertTrue(badRequest.getHeaders().containsKey("X-Trace-Id"));

        // 错误包体字段与运行时 ApiResponse{code,message,data} 一致，无编造的 traceId 字段
        Schema<?> schema = openApi.getComponents().getSchemas().get("ApiErrorResponse");
        assertNotNull(schema);
        assertEquals(Set.of("code", "message", "data"), schema.getProperties().keySet());
        assertEquals(List.of("code", "message"), schema.getRequired());
        assertTrue(schema.getProperties().get("code").getDescription().contains("HTTP"),
                "code 描述须如实标注等于 HTTP 状态码、无独立业务码表");
    }

    @Test
    void doesNotOverwriteExplicitErrorResponse() {
        Operation operation = operationWith(new ApiResponses()
                .addApiResponse("200", new ApiResponse().description("ok"))
                .addApiResponse("400", new ApiResponse().description("端点专属校验话术")));
        OpenAPI openApi = openApiWith("/api/v2/demo", new PathItem().post(operation));

        new ErrorResponseOpenApiCustomizer().customise(openApi);

        assertEquals("端点专属校验话术", operation.getResponses().get("400").getDescription());
        assertNotNull(operation.getResponses().get("500"), "其余标准错误仍应补齐");
    }

    @Test
    void injects413OnlyForMultipartUpload() {
        Operation upload = operationWith(new ApiResponses()
                .addApiResponse("200", new ApiResponse().description("ok")));
        upload.setRequestBody(new RequestBody().content(new Content()
                .addMediaType("multipart/form-data", new MediaType())));
        Operation json = operationWith(new ApiResponses()
                .addApiResponse("200", new ApiResponse().description("ok")));
        json.setRequestBody(new RequestBody().content(new Content()
                .addMediaType("application/json", new MediaType())));
        OpenAPI openApi = new OpenAPI().components(new Components()).paths(new Paths()
                .addPathItem("/api/v2/upload", new PathItem().post(upload))
                .addPathItem("/api/v2/json", new PathItem().post(json)));

        new ErrorResponseOpenApiCustomizer().customise(openApi);

        assertEquals("#/components/responses/ApiError413", upload.getResponses().get("413").get$ref());
        assertFalse(json.getResponses().containsKey("413"));
        assertNotNull(openApi.getComponents().getResponses().get("ApiError413"));
    }

    @Test
    void idempotentAndToleratesMissingComponentsPathsAndResponses() {
        // 无 components/paths：只注册契约组件，不抛
        OpenAPI bare = new OpenAPI();
        ErrorResponseOpenApiCustomizer customizer = new ErrorResponseOpenApiCustomizer();
        customizer.customise(bare);
        assertNotNull(bare.getComponents().getSchemas().get("ApiErrorResponse"));

        // operation 无 responses：新建并注入；重复 customise 不重复/不覆盖
        Operation operation = new Operation();
        OpenAPI openApi = openApiWith("/api/v2/demo", new PathItem().get(operation));
        customizer.customise(openApi);
        int sizeAfterFirst = operation.getResponses().size();
        customizer.customise(openApi);
        assertEquals(STANDARD.size(), sizeAfterFirst);
        assertEquals(sizeAfterFirst, operation.getResponses().size());
    }

    private static Operation operationWith(ApiResponses responses) {
        return new Operation().responses(responses);
    }

    private static OpenAPI openApiWith(String path, PathItem item) {
        return new OpenAPI().components(new Components())
                .paths(new Paths().addPathItem(path, item));
    }
}
