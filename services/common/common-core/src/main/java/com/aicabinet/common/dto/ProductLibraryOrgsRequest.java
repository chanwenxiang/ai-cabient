package com.aicabinet.common.dto;

import java.util.List;

/** 平台共享商品关联组织（空列表=清空关联=全平台共享可见）。 */
public record ProductLibraryOrgsRequest(List<String> merchantIds) {}
