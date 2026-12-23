package com.aicabinet.common.dto;

/**
 * 新建运营账号 / 重置临时密码的结果。临时密码只在本次响应里出现一次（供后台一次性回显 / 短信下发），
 * 不入库明文、不进列表与详情接口，避免通过 {@link OpsOperatorDto} 泄漏。
 */
public record CreateOperatorResult(
        OpsOperatorDto operator,
        /** 服务端随机生成的临时密码；用户首登必须修改。短信通道未就绪时由后台回显给管理员转达。 */
        String tempPassword,
        /** C-02：临时密码短信是否已成功派发；null=未尝试（服务层内部返回），true=已发送，false=未发送。 */
        Boolean smsDispatched
) {
    public CreateOperatorResult(OpsOperatorDto operator, String tempPassword) {
        this(operator, tempPassword, null);
    }
}
