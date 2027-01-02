package com.aicabinet.common.dto;

/** 铺货模板新建/编辑请求（编辑只改 templateName/remark，归属不可改）。 */
public record DistributionTemplateSaveRequest(
        String templateName,
        String ownerType,
        String merchantId,
        String remark
) {}
