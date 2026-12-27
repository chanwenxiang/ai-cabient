package com.aicabinet.trade.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 全局错误响应契约：第18轮审查发现约 954 个 operation 只有 200 响应、无错误契约。
 * 不逐个注解端点（大 diff 且易漏），在此统一注入标准错误响应，描述层与运行时一致：
 *
 * <ul>
 *   <li>错误包体即统一包 {@code com.aicabinet.common.dto.ApiResponse} 的错误形态
 *       {@code {code, message, data}}（data 为 null），由 {@link GlobalExceptionHandler}
 *       以 {@code ApiResponse.error(HTTP 状态码, 话术)} 产出；401/403/429 等经
 *       {@code ResponseStatusException}（AuthInterceptor / PermissionAspect / 限流）
 *       同样汇入该处理器，包体一致。追踪号不在包体内，在 {@code X-Trace-Id} 响应头。
 *   <li>当前<b>没有</b>独立的稳定业务错误码表（无 ErrorCode 枚举/常量）：code 等于
 *       HTTP 状态码（成功为 0），message 为净化后的用户话术。本契约如实标注，
 *       不新造码表、不改运行时行为；客户端不得按 message 文案分支。
 *   <li>状态码集按处理器实际产出裁剪：全端点注入 400/401/403/404/409/429/500/503；
 *       413 仅注入 multipart 上传端点（文件超限只可能发生在那里）。处理器另产出的
 *       405（方法不对，属路径而非本 operation）、406/415（内容协商）、412（余额不足，
 *       仅资金端点）、502（将邑上游凭据问题）是端点/框架特定语义，不全局注入，
 *       避免契约声称每个端点都会返回它们；需要时在具体端点显式注解。
 *   <li>小程序兼容模式（请求头 {@code X-Error-Mode: 200-json}）下 400/409/413/429
 *       等业务驳回包装为 HTTP 200 + 包体 code=原状态码（见 GlobalExceptionHandler），
 *       契约按真实状态码描述，mp 客户端按 code!=0 还原。
 *   <li>已有显式错误响应的 operation 不覆盖（putIfAbsent），显式注解优先于全局默认。
 * </ul>
 */
@Component
public class ErrorResponseOpenApiCustomizer implements OpenApiCustomizer {

    static final String ERROR_SCHEMA = "ApiErrorResponse";
    static final String TRACE_HEADER = GlobalExceptionHandler.TRACE_HEADER;

    /** 全端点标准错误响应：状态码 -> 描述（与 GlobalExceptionHandler 产出语义对齐）。 */
    private static final Map<String, String> STANDARD_ERRORS = new LinkedHashMap<>();

    static {
        STANDARD_ERRORS.put("400", "请求不合法：参数校验/绑定失败、请求体格式错误、缺少参数或请求头");
        STANDARD_ERRORS.put("401", "未登录或令牌无效");
        STANDARD_ERRORS.put("403", "无权限：角色/权限不足、CSRF 标记缺失或首登强制改密未完成");
        STANDARD_ERRORS.put("404", "资源不存在");
        STANDARD_ERRORS.put("409", "状态冲突：当前状态不允许此操作、数据唯一性/完整性冲突或乐观锁冲突，请刷新后重试");
        STANDARD_ERRORS.put("429", "请求过于频繁（限流），请稍后重试");
        STANDARD_ERRORS.put("500", "系统繁忙：服务端未预期错误，message 为通用话术（可能附追踪号），请凭 X-Trace-Id 定位日志");
        STANDARD_ERRORS.put("503", "服务暂不可用或请求处理超时，请稍后重试");
    }

    private static final String PAYLOAD_TOO_LARGE = "413";
    private static final String PAYLOAD_TOO_LARGE_DESCRIPTION = "文件过大，请压缩后重试（仅 multipart 上传端点）";

    @Override
    public void customise(OpenAPI openApi) {
        if (openApi == null) {
            return;
        }
        Components components = openApi.getComponents();
        if (components == null) {
            components = new Components();
            openApi.setComponents(components);
        }
        registerErrorSchema(components);
        registerReusableResponses(components);

        if (openApi.getPaths() == null) {
            return;
        }
        for (PathItem pathItem : openApi.getPaths().values()) {
            if (pathItem == null) {
                continue;
            }
            for (Operation operation : pathItem.readOperations()) {
                injectErrorResponses(operation);
            }
        }
    }

    private static void injectErrorResponses(Operation operation) {
        ApiResponses responses = operation.getResponses();
        if (responses == null) {
            responses = new ApiResponses();
            operation.setResponses(responses);
        }
        for (String status : STANDARD_ERRORS.keySet()) {
            // 显式注解的错误响应优先，全局默认只补缺
            responses.putIfAbsent(status, reusableRef(status));
        }
        if (isMultipart(operation)) {
            responses.putIfAbsent(PAYLOAD_TOO_LARGE, reusableRef(PAYLOAD_TOO_LARGE));
        }
    }

    private static ApiResponse reusableRef(String status) {
        return new ApiResponse().$ref("#/components/responses/" + responseName(status));
    }

    private static String responseName(String status) {
        return "ApiError" + status;
    }

    private static boolean isMultipart(Operation operation) {
        if (operation.getRequestBody() == null || operation.getRequestBody().getContent() == null) {
            return false;
        }
        return operation.getRequestBody().getContent().keySet().stream()
                .anyMatch(mediaType -> mediaType != null && mediaType.startsWith("multipart/form-data"));
    }

    @SuppressWarnings("rawtypes")
    private static void registerErrorSchema(Components components) {
        if (components.getSchemas() != null && components.getSchemas().containsKey(ERROR_SCHEMA)) {
            return;
        }
        Map<String, Schema> properties = new LinkedHashMap<>();
        properties.put("code", new IntegerSchema().format("int32")
                .description("成功为 0；错误时等于 HTTP 状态码。当前无独立业务错误码表，"
                        + "GlobalExceptionHandler 以 ApiResponse.error(状态码, 话术) 产出；"
                        + "X-Error-Mode: 200-json 兼容模式下业务驳回为 HTTP 200 + code=原状态码"));
        properties.put("message", new StringSchema()
                .description("用户可见话术（经 ApiMessages.sanitizeForClient 净化，内部诊断不外泄；"
                        + "5xx 为通用话术，可能附追踪号）。文案非稳定契约，客户端不得按文案分支"));
        Schema<?> data = new Schema<>().nullable(true)
                .description("错误时为 null（统一包 ApiResponse 的 data 字段）");
        properties.put("data", data);

        Schema<?> schema = new Schema<>().type("object")
                .description("统一错误包体（ApiResponse 错误形态），由 GlobalExceptionHandler 产出；"
                        + "追踪号在 X-Trace-Id 响应头，不在包体内")
                .properties(properties)
                .required(List.of("code", "message"));
        components.addSchemas(ERROR_SCHEMA, schema);
    }

    private static void registerReusableResponses(Components components) {
        Map<String, String> all = new LinkedHashMap<>(STANDARD_ERRORS);
        all.put(PAYLOAD_TOO_LARGE, PAYLOAD_TOO_LARGE_DESCRIPTION);
        for (Map.Entry<String, String> entry : all.entrySet()) {
            String name = responseName(entry.getKey());
            if (components.getResponses() != null && components.getResponses().containsKey(name)) {
                continue;
            }
            ApiResponse response = new ApiResponse()
                    .description(entry.getValue())
                    .content(new Content().addMediaType("application/json",
                            new MediaType().schema(new Schema<>().$ref("#/components/schemas/" + ERROR_SCHEMA))))
                    .addHeaderObject(TRACE_HEADER, new Header()
                            .description("请求追踪号，与服务端日志对照（GlobalExceptionHandler 在有追踪号时下发）")
                            .schema(new StringSchema()));
            components.addResponses(name, response);
        }
    }
}
