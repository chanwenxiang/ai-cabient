package com.aicabinet.common.dto;

import java.util.List;

/** 模板一键铺货到多柜请求（设备 ID 列表，最多 50 台；逐台过数据范围闸）。 */
public record DistributeTemplateRequest(List<String> deviceIds) {}
