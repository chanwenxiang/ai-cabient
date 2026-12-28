# 发票受理与手机号换绑（V609，2026-12-24；原 V604 撞号收口改号）

## 发票状态语义

| 状态 | 对用户文案 | 含义 |
|---|---|---|
| `PENDING` | 已受理，待开具 | 申请已受理，承诺 5 个工作日内交付 |
| `ISSUED` | 开具已受理，交付处理中 | 运营已受理开具，**票面尚未交付** |
| `DELIVERED` | 已交付 | 运营确认票面已交付（未来由通道回执驱动） |
| `REJECTED` | 已驳回 | 驳回后可重新申请 |
| `RED_FLUSH_PENDING` | 订单已退款，发票待红冲 | 已开具/已交付后订单退款，待税控红冲 |
| `RED_FLUSHED` | 已红冲，可按剩余金额重新申请开票 | V618 红冲终态；运营在开票申请页待红冲行点「确认红冲完成」（`POST /api/v2/ops/admin/invoices/{id}/red-flush`，`ops:invoice:edit`）登记，终态释放订单开票名额 |
| `WITHDRAWN` | 已撤回 | 消费者撤回未受理申请（V643） |

- 企业抬头（`title_type=ENTERPRISE`）强制纳税人识别号，格式 15–20 位数字或大写字母；个人抬头税号选填。
- `promised_deliver_at` = 受理后第 5 个工作日 23:59:59（Asia/Shanghai，周一至周五；法定节假日历未接入，接入后只改 `InvoiceService.promisedDeliverAt`）。
- 超期未交付：`OpsExceptionScannerService` 建 `INVOICE_DELIVERY_OVERDUE` 异常卡（dedup=invoiceId）。
- 退款待红冲：同一扫描器对账 `cabinet_order.refunded_cents`，已开具/已交付申请自动标记 `RED_FLUSH_PENDING` 并建 `INVOICE_RED_FLUSH_PENDING` 卡。退款入口多路（争议退款/部分退款/免单/运营处置），扫描对账为统一接入点，覆盖全部路径与历史存量。受理后、开具前退款的，运营受理开具时服务层按未退金额校验并拒绝，须驳回后按未退金额重新申请。

## 税控对接接口约定（未接入，排期项）

接入方需提供通道适配（航信/百望/诺诺等或邮件通道），建议接口：

```java
interface InvoiceTaxChannel {
    /** 开具：入参为已受理申请，返回通道票号与票面文件地址；失败抛异常保持 ISSUED 待重试。 */
    ChannelIssueResult issue(InvoiceRequest request);
    /** 红冲：入参为 RED_FLUSH_PENDING 申请与退款金额，成功后置 RED_FLUSHED 终态（V618 已有，现由运营人工确认登记）。 */
    ChannelIssueResult redFlush(InvoiceRequest request, int refundCents);
}
```

接入时：运营「受理开具」改调用 `issue` 并落通道票号/文件地址（需新增列）；交付回执（邮件发送成功/用户下载）驱动 `ISSUED→DELIVERED` 并写 `delivered_at`，替代当前人工「确认交付」；合并开票、专票字段（地址电话/开户行账号）另行排期。

## 手机号换绑

- 入口：`POST /api/v2/account/phone-rebind/send-code`（`target=OLD|NEW`）、`POST /api/v2/account/phone-rebind`，均须登录态。
- 旧号证明二选一：旧号短信验证码，或微信 `getPhoneNumber` 授权码（服务端换取手机号须等于旧号）；新号始终短信验证码。
- 新号已被其他账号占用：409 拒绝并提示联系客服合并，不做静默账号合并。
- 成功后 bump 会话纪元作废全部旧会话，返回新 token；审计落 `phone_verify_log`（`channel=PHONE_REBIND`）。
- 运营/商户账号与未绑定真实手机号（游客占位符）账号不可自助换绑。
