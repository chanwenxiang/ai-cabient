package com.aicabinet.common.dto;

/**
 * 新建运营账号的结果。临时密码只在本次建号响应里出现一次（供后台一次性回显 / 短信下发），
 * 不入库明文、不进列表与详情接口，避免通过 {@link OpsOperatorDto} 泄漏。
 */
public record CreateOperatorResult(
        OpsOperatorDto operator,
        /** 服务端随机生成的临时密码；用户首登必须修改。短信通道未就绪时由后台回显给管理员转达。 */
        String tempPassword
) {}
