package com.aicabinet.common.dto;

/**
 * 营销投放范围使用的线长精简选项。
 *
 * <p>刻意不返回手机号、佣金参数、钱包余额等财务/个人信息：只有券或活动配置权限、
 * 但没有线长管理/财务权限的运营也需要选择线长。
 */
public record LineManagerOptionDto(
        String managerId,
        String managerName,
        String orgName,
        String status
) {}
