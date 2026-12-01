# 支付宝支付与提现核对（2026-11-28）

## 1. 本次确认的业务范围

主能力保留 5 种：

1. 微信免密支付
2. 支付宝免密支付
3. 微信提现
4. 支付宝提现
5. 微信余额充值

支付宝小程序余额充值保留代码和配置，但默认关闭、不纳入本轮上线验收。支付宝网页应用与 H5 网页充值退役。银行代付不再作为活跃通道。

**当前事实：支付宝免密、充值、提现均尚未完成一次真实成功验收。** 代码已完成证书模式迁移，但“代码已迁移”不等于“链路已验证”；仍须按顺序完成真实验收后再逐项开启。

支付宝提现使用独立配置：

- `ALIPAY_PAYOUT_APP_ID`
- `ALIPAY_PAYOUT_PRIVATE_KEY`
- `ALIPAY_PAYOUT_CERT_PATH`
- `ALIPAY_PAYOUT_ALIPAY_PUBLIC_CERT_PATH`
- `ALIPAY_PAYOUT_ROOT_CERT_PATH`

目的是避免提现证书/私钥与其它应用混用；同一小程序应用下，`ALIPAY_PAYOUT_PRIVATE_KEY` 与 `ALIPAY_PAYOUT_*_CERT_PATH` 可留空，自动回退 `ALIPAY_PRIVATE_KEY` / `ALIPAY_CERT_*`。

## 2. 核对结论

### P0：同一支付宝应用切换证书模式后，现有 OpenAPI 客户端不兼容

**状态：已修复。** `AlipayOpenApiClient` 已统一证书模式，回调已改证书验签，网页应用已退役。

**修复前证据**
- 现有 `AlipayOpenApiClient` 仍手工组装 `app_id/method/sign_type=RSA2`，用 `AlipaySignUtil.signRsa2` 签名，没有证书 SN/证书模式处理：`services/trade-service/src/main/java/com/aicabinet/trade/payment/AlipayOpenApiClient.java:57-77`
- 网页支付、协议签约、OAuth、账单下载都复用该客户端：`AlipayOpenApiClient.java:83-108,156-182`
- 回调验签仍使用普通 `ALIPAY_PUBLIC_KEY`：`services/trade-service/src/main/java/com/aicabinet/trade/payment/AlipayNotifyService.java:35-44`

**影响**

如果把芝麻免密小程序 `2021007118617439` 切成证书模式用于提现，则现有支付宝免密签约、OAuth、小程序支付、网页支付、账单下载和回调验签都可能因签名/验签模式不一致而失败。支付宝官方说明公钥模式与证书模式不能混用；升级证书后旧加签方式通常有 7 天窗口，但必须在该窗口内完成所有客户端迁移，否则旧方式会被拦截。

**建议**

二选一：

1. **提现单独使用另一个支付宝应用**，不影响现有免密/支付链；或
2. 在切换证书模式前，把现有 `AlipayOpenApiClient`、`AlipayNotifyService`、`AlipayOauthClient`、`AlipayPayClient`、`AlipayPlatformBillProvider` 全部迁移到证书模式 SDK，并做真实回调/查单回归。

本轮若不准备完整迁移，建议提现使用独立应用，避免把现有免密链一起置于风险中。

### P1：支付宝小程序 OAuth 仍使用网页应用 AppID

**状态：配置已收敛。** 网页应用退役后，`ALIPAY_APP_ID` 必须填写小程序应用 AppID；`ALIPAY_MP_APP_ID` 可空并回退主应用。若未来再引入第二个独立应用，需给 OAuth 增加显式场景参数。

**证据**

- `AlipayOauthClient.resolveUserId` 调用 `openApiClient.executeOauthToken(code)`：`services/trade-service/src/main/java/com/aicabinet/trade/payment/AlipayOauthClient.java:26-40`
- `executeOauthToken` 固定使用 `properties.appId()`：`AlipayOpenApiClient.java:83-97`

**影响**

当 `ALIPAY_APP_ID`（网页应用）与 `ALIPAY_MP_APP_ID`（小程序应用）不同时，支付宝小程序授权码换 token 会使用错误 AppID，可能直接失败。该问题在当前小程序支付未启用时属于潜伏缺陷。

**建议**

OAuth 接口增加场景/AppID 参数，小程序场景使用 `ALIPAY_MP_APP_ID`，网页场景使用 `ALIPAY_APP_ID`；签名私钥也必须与 AppID 属于同一应用。

### P1：小程序支付复用网页应用私钥，且被网页配置门控

**状态：同一应用下已统一。** 当前主应用即小程序应用，统一使用 `ALIPAY_PRIVATE_KEY` 与 `ALIPAY_CERT_*`；若未来再拆成多个独立应用，需增加小程序独立私钥/证书配置。

**证据**

- `AlipayPayClient.isMiniConfigured()` 要求 `properties.isConfigured()`（网页应用配置完整）：`services/trade-service/src/main/java/com/aicabinet/trade/payment/AlipayPayClient.java:34-36`
- `createMiniPay` 使用 `miniProperties.appId()` 调 `executeAs`：`AlipayPayClient.java:53-67`
- `executeAs` 统一使用 `properties.privateKey()` 签名：`AlipayOpenApiClient.java:57-65`

**影响**

如果网页应用和小程序应用不是同一把私钥，小程序支付会验签失败；如果网页应用未配置，小程序支付即使配置了 `ALIPAY_MP_APP_ID` 也不能用。

**建议**

为小程序支付增加独立 `ALIPAY_MP_PRIVATE_KEY`（或统一迁移证书模式客户端），不要假设两个应用可以共用私钥。

### P1：支付宝回调只放行网页应用 AppID

**状态：已修复。** 证书验签后同时允许 `ALIPAY_APP_ID` 与 `ALIPAY_MP_APP_ID`，并继续校验 seller_id、金额、商户单号。

**证据**

- `AlipayNotifyService.assertAppIdMatches` 只与 `properties.appId()` 比较：`services/trade-service/src/main/java/com/aicabinet/trade/payment/AlipayNotifyService.java:87-96`

**影响**

小程序支付通知的 `app_id` 与网页应用不同，会被判为非法通知，导致钱已付但本地订单不推进。

**建议**

允许回调 AppID 集合为 `{ALIPAY_APP_ID, ALIPAY_MP_APP_ID}`，并继续校验 seller_id、金额、商户单号。

### P2：提现就绪判断只检查配置字符串，不检查证书文件

**状态：已修复（2026-11-29）。** `AlipayTransferClient.isReady()` 现在要求三份证书均为可读普通文件，并实际初始化一次证书模式客户端；缺文件、路径指向目录、无读取权限或初始化失败都会返回未就绪，不再向运营台展示“可用”。

**证据**

- `AlipayTransferClient.isReady()` 只判断 AppID、私钥、网关和三份证书路径非空：`services/trade-service/src/main/java/com/aicabinet/trade/payout/AlipayTransferClient.java:46-50`
- 真正读取证书发生在 `new DefaultAlipayClient(request)`：`AlipayTransferClient.java:123-134`

**影响**

证书路径写错、文件未挂载、权限不足时，后台仍显示“支付宝提现已就绪”，直到真实打款才失败。

**建议**

在 `isReady()` 中检查三份证书文件存在且可读；初始化失败要给出明确配置错误，不能显示可用。

### P2：线长支付宝提现的 PAYING 单据没有自动查单收口

**状态：已修复（2026-11-29）。** 线长 PAYING 超时扫描已改为事务外先查渠道单，命中 `SUCCESS/FAIL/REFUND` 后与立即打款共用 `finalizeFromChannel` 的条件 UPDATE 汇聚点；查不到、`DEALING` 或查单异常保持 PAYING，不释放冻结。CAS 抢败时整条放弃钱包动作。

**证据**

- 商户侧已有通用 `queryBill` 闭包：`MerchantWithdrawService` 的定时查单/巡检链复用 `PayoutChannel.queryBill`
- 线长侧 `failStalePayingWithdraws` 只对真实渠道转人工，不调用 `queryBill`：`services/trade-service/src/main/java/com/aicabinet/trade/service/LineWithdrawService.java:507-560`

**影响**

线长支付宝提现如果同步响应丢失，单据会长期停留 `PAYING`，需要人工查支付宝，不会像商户侧一样自动推进终态。

**建议**

给线长侧增加与商户侧同形的查单闭包，命中 `SUCCESS/FAIL/REFUND` 后复用统一 finalize 入口；查不到仍保持 `PAYING`。

### P2：支付宝提尚无回调入口，当前完全依赖查单

**证据**

- 仓库只有微信提现回调 `/api/v2/payout/wechat/transfer-notify`
- `AlipayTransferClient` 只实现 `transfer` 与 `queryBill`，没有 `alipay.fund.trans.order.changed` 控制器

**影响**

当前可用，但回调场景缺失；如果查单任务停跑，提现终态只能人工处理。

**建议**

上线前至少保证商户侧查单任务可用；后续补支付宝提现回调时，必须验签、防重放、校验 AppID/商户单号/金额，并复用现有 CAS finalize。

### P3：银行下线后仍有注释和测试夹具使用 BANK

**证据**

- `MerchantWithdrawPayoutService.java:29` 已改为微信/支付宝
- `MerchantWithdrawChannelLimitTest.java:261` 已去掉银行说明
- 多个提现测试仍用 `BANK` 造对公账户，作为历史数据兼容夹具

**影响**

不影响当前资金路径，但容易让后续维护误以为银行通道仍活跃。

**建议**

把活跃通道说明统一改为 WECHAT/ALIPAY；BANK 只保留历史数据兼容测试，并明确标注。

### P3：线长提现的支付宝订单标题固定为“商户提现”

**状态：已修复（2026-12-01）。** 标题改由 `transferSceneName` 推导：`佣金报酬` ⇒「线长佣金提现」，`业务结算` ⇒「商户提现」，未识别场景 ⇒ 中性「提现」（不冒充任一方业务）。场景名同步收成常量 `SCENE_MERCHANT_SETTLEMENT` / `SCENE_LINE_COMMISSION`，与 `transferSceneReportInfos` 共用一份，避免魔法串双源。

**证据（修复前）**

- `AlipayTransferClient.java:69` 固定 `model.setOrderTitle("商户提现")`

**影响**

线长出款时支付宝账单标题不够准确，仅展示问题。

**建议**

由 `PayoutCommand.remark` 或新增业务类型推导标题。

## 2.1 本轮已落地

- 支付宝网页应用与 H5 网页充值下线，`alipay.trade.wap.pay` 入口移除。
- `AlipayOpenApiClient` 全部改为 `CertAlipayRequest + DefaultAlipayClient.certificateExecute/pageExecute`，不再手工普通公钥签名。
- `AlipayNotifyService` 改为 `AlipaySignature.certVerifyV1` 证书验签，并允许主应用与小程序应用 AppID。
- `AlipaySignUtil` 删除；`ALIPAY_PUBLIC_KEY` 配置退役，改为 `ALIPAY_CERT_PATH` / `ALIPAY_ALIPAY_PUBLIC_CERT_PATH` / `ALIPAY_ROOT_CERT_PATH`。
- 支付宝小程序充值保留，H5/微信端入口移除，仅 `MP-ALIPAY` 编译可见。
- 新增 `AlipayOpenApiClientTest`，钉死调用 `certificateExecute` 且业务模型按 snake_case 映射。
- `payout_account` 活跃代码移除银行参数、对公校验、提现快照银行字段与线长表单银行字段；数据库银行列、实体历史映射和 `BANK` 常量保留。第三方公司/私人银行卡付款不套用提现模型，后续如需应独立建设点位/供应商收款方与结算付款模块。

## 2.2 2026-11-29 P2 修复验证

- `AlipayTransferClientTest` 12/12：覆盖正常就绪、主应用证书回退、缺文件、路径指向目录、客户端初始化失败，以及转账/查单既有状态映射。
- `LineWithdrawTimeoutSweepTest` 8/8 + `LineWithdrawConcurrencyTest` 9/9：覆盖支付宝查单成功/失败/处理中/异常、CAS 抢败不碰钱包、立即打款与扫描并发只落一次终态。
- trade-service `clean test` 全量 3736/3736，0 failure / 0 error；最终树增量全量复跑同为 3736/3736。
- 聚合审计门禁 190/190；相关单项门禁通过：`check:tx-boundary-channel-call`、`check:status-write-cas`（摘除两条已修复旧豁免）、`check:concurrency-declaration`、`check:channel-id-stability`、`check:competitor-benchmark`。
- 真实 ¥1 提现仍未验收；本批只证明代码与自动化资金语义，不证明支付宝商家转账产品已开通。

## 2.3 2026-11-30 新小程序应用接入补洞

- **SDK 版本不兼容 openid**：`4.34.14.ALL` 实测返回 `unsupported-sdk-version`；升级官方最新 `4.40.1097.ALL` 后，同一无效授权码返回 `isv.code-invalid / 授权码code无效`，证明证书、签名与 openid 协议已通过。
- **HTTP 依赖安全**：排除支付宝 SDK 的旧 `okhttp 3.12.13`/`okio 1.15.0`，复用 MinIO 已带入的 `okhttp-jvm 5.1.0`/`okio-jvm 3.15.0`；真实探针验证二进制兼容，OSV 审计无新增已知漏洞。
- **查单必填参数缺失**：原实现只传 `out_biz_no`，实测返回 `INVALID_PARAMETER / product_code:不能为空`；补齐 `product_code=TRANS_ACCOUNT_NO_PWD` 与 `biz_scene=DIRECT_TRANSFER` 后返回 `ORDER_NOT_EXIST`，证明 IP 白名单与查询契约生效。
- **收款身份类型与后台口径不一致**：后台要求填写 16 位支付宝 UID，代码却固定发送 `ALIPAY_LOGON_ID`；已改为 `ALIPAY_USER_ID`，与官方推荐及页面输入一致。新增/通道出口双重校验 `2088` 开头 16 位 UID，手机号、邮箱及历史非 UID 账户会在发起渠道前明确失败。
- **新商户转账场景必填**：按用户确认口径，商户提现传 `transfer_scene_name=业务结算` + `结算款项名称/商户货款结算`，线长提现传 `佣金报酬` + `佣金报酬说明/线长佣金分成`。
- **负向真接口验证**：使用无效 UID 调用 `alipay.fund.trans.uni.transfer`，返回 `PAYEE_NOT_EXIST`，证明产品权限、证书、SDK 与 IP 白名单通过；该请求在收款方校验阶段即被拒，**不能证明转账场景已申报**。未发生资金划转。
- 测试服公网出口 IP `120.25.246.179` 已加入该应用的部分接口白名单，仅勾选 `alipay.fund.trans.uni.transfer`。

## 2.4 2026-11-30 OpenID 真实 ¥1 与场景阻塞

- OAuth 拿到的是 `ALIPAY_OPEN_ID`，不是 `2088` UID；收款账户与转账出口已兼容 OpenID，且 OpenID 转账不发送未确认姓名。
- 真实 ¥1 请求返回 `TRANSFER_SCENE_NAME_ILLEGAL`；官方查单返回 `ORDER_NOT_EXIST`，证明支付宝未受理、未出款。测试单已审计取消解冻，临时下限、备款与默认账户均已还原。
- `alipay.fund.trans.scene.query`（`product_code=MERCHANT_TRANSFER`、`biz_scene=SCENE_MANAGE`）返回成功但场景列表为空；需在商家平台申报并生效「业务结算」。代码侧将 `TRANSFER_SCENE_NAME_BLANK/ILLEGAL` 归为明确拒绝，避免无谓卡 `PAYING`；trade 全量 3812/3812 通过。

## 2.5 2026-12-01 P3 账单标题按业务类型区分

- 标题由 `transferSceneName` 推导：`佣金报酬` ⇒「线长佣金提现」，`业务结算` ⇒「商户提现」，未识别场景 ⇒ 中性「提现」（不冒充任一方业务）。
- 场景名收成常量 `SCENE_MERCHANT_SETTLEMENT` / `SCENE_LINE_COMMISSION`，标题与 `transferSceneReportInfos` 共用同一份口径，避免两处硬编码各自漂移。
- `AlipayTransferClientTest` 20/20：新增 `transfer_lineCommissionUsesLineOrderTitle`（走真实 `transfer` 断言模型标题与场景上报项）、`orderTitleFor_unknownSceneIsNeutral`（null/空/未知场景均走中性标题）。
- 负向：把标题改回硬编码「商户提现」⇒ `transfer_lineCommissionUsesLineOrderTitle` 精确失败（`expected: <线长佣金提现> but was: <商户提现>`），20 条中只挂这 1 条；还原后 md5 一致、20/20 复绿。

## 3. 当前建议

1. **代码已统一证书模式，可以复用芝麻免密小程序应用**；`ALIPAY_APP_ID` 填写小程序 AppID `2021007118617439`，并配置匹配的私钥与三份证书。
2. 按顺序验收：证书初始化 → OAuth 登录 → 免密签约 → 免密扣款/回调 → ¥1 提现/查单 → 小程序余额充值。
3. 支付宝小程序余额充值保留但默认关闭，等核心链路全部通过后再开启。
4. 提现上线前仍须在支付宝商家平台申报并生效「业务结算」场景，再完成真实 ¥1 验收；2026-11-30 已完成 OAuth、查单与无效 UID 转账的负向真接口验证，但真实出款被场景未申报阻塞。
5. 后续若再引入第二个独立支付宝应用，必须为 OAuth、小程序支付、回调和提现分别配置 AppID/私钥/证书，不能继续共用一套密钥。

## 4. 官方依据

- [支付宝接入准备：公钥证书模式](https://opendocs.alipay.com/open/02hyxt)
- [支付宝官方说明：公钥模式与证书模式不能混用](https://aipay.alipay.com/article/3432)
- [支付宝官方说明：小程序 JSAPI 公钥证书不存在排查](https://aipay.alipay.com/article/4025)
- [支付宝单笔转账接口](https://opendocs.alipay.com/open-v3/26a22ad7_alipay.fund.trans.uni.transfer)
- [支付宝转账单据查询接口](https://opendocs.alipay.com/apis/api_28/alipay.fund.trans.common.query)
