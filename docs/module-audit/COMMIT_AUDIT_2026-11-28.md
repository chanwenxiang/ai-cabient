# 本周提交审计（2026-11-21 ~ 2026-11-29 终版）

> **性质**：只读审计，只记录不修复。本文件为新增报告，不改动任何现有代码/登记。
> **审计时点**：首版 2026-11-28（164 提交 + 工作树快照）；2026-11-29 终版增补（94b375b3..HEAD 74 提交复审 + P2/P3 存活矩阵）。
> **方法**：164 个提交全量清点 → 59 个实质 feat/fix 按四路并行深审（资金/退款对账生产/通知/设备营销基建）→ 主线对可疑点亲自复核 + CI 实跑核验（不采信任何提交信息自报绿）；11-29 增补=18 个资金/安全新提交专路深审 + 主线亲验存活矩阵。
> **编号**：发现用 WA-xxx（Weekly Audit）临时编号，避免与 ISSUES.md 的 MA 注册号冲突；是否正式登记 MA 由用户拍板后另行收口。

---

## 0. 一句话总评

首审窗口（11-21~27，164 提交）**无 P1**；资金写入普遍落到「行锁/幂等键/DB 唯一索引 + 条件 UPDATE（CAS）」三层，掉单窗口有 payment_operation 痕迹行 + 分钟级扫描兜底，多个初版资金裁决雷在本周内自查自修（§6）。11-29 增补确认 MA-488（P1）/MA-487（P2）/WA-002 大头/WA-033 四条已修复闭环，但新发现 **P2×3**（冻结闸波及共享原语、退款冲正 412 死循环、设备命令巡检自杀）。**终版开账：P2×7 / P3×29**（明细见 §10.5）。

---

## 1. 提交全景

- 首审区间：2026-11-21 14:21（a26f2a60）→ 2026-11-27 21:16（74814cf4），共 **164 个提交**。
- 增补区间：2026-11-27 17:46（94e6d529）→ 2026-11-29 17:51（1c0acda5），**74 个提交**（另一条线：MA-467~488 审计登记与修复、供应商付款 P1×4、支付宝证书统一+下线银行/网页充值、第三方收款方、微信退款未受理闭环、Redis fencing、迁移号两轮平移至 V532）。
- 构成：实质 feat/fix 约 59+18 个；其余为门禁登记/prettier/docs/验收记录/admin 产物同步。

---

## 2. CI 实况（gh 实查，不采信自报）

| 提交 | run | 结论 | 说明 |
|---|---|---|---|
| 74814cf4（首审 HEAD） | 46011011377 | build FAIL | 红因=`check-payment-callback-silent-trace` 门禁未随 `send→sendAfterCommit` 改名同步；f84a82c3 修复 |
| 7353fb87 / d2395385 | 45855037981 / 45849251878 | e2e-h5 FAIL | 已被 88052136 后续推送修复绿 |
| c650652c | 45733745817 | build FAIL | 已被 dff4bf5b 修复绿 |
| f84a82c3 / 94b375b3（11-28） | — | success | 迁移重编号+门禁修复落地，首审红点解除 |
| **1c0acda5（11-29 HEAD）** | — | **success** | **当前 CI 绿**（0ec73ed3 docs 提交的 failure 已被后续覆盖） |

**结论**：窗口内所有红点均有后续修复闭环；当前 HEAD CI 绿。

---

## 3. 工作树未提交改动审计（11-28 快照；11-29 已全部落地为 f84a82c3+94b375b3，结论适用于这两个提交）

### 3.1 迁移重编号（ISSUES.md 登记 MA-495 P1，处置链核验通过）

- 根因：另一会话经**本地分支** `fix/door-open-semantics`（origin 无此分支）把 `V516__shopping_session_physical_open_confirmed.sql` 热修部署到测试服（checksum=313295881）；本批通知三迁移（V516-518）未应用 → 顺延 V519/520/521，热修文件原样补回仓库。
- 门禁改造：`check-migration-immutable` 新增精确 from/to 例外表（`scripts/migration-renumber-exceptions.json`）+ 逐字内容比对；`check-migration-number-order` 对已应用低号开放精确例外。
- **主线实测**：七门禁 + 2 自测文件**全绿**（silent-trace/immutable/number-order/safety/seed-separation/fix-batch-coverage/notification-reliability）。
- 残余风险：①「服务器未应用 V517/518」为人类断言，部署时 Flyway validate 是最后防线；② dev 消费代码在未合入的 `fix/door-open-semantics`（7cd871e7），合入前列休眠无风险，但谱系收口依赖分支合入/删除。
- 11-29 更新：迁移号又两轮平移（0050223b/bc925d82），现至 V532；测试服部署干净（§10.4）。

### 3.2 其余工作树改动（11-28 快照）

- `order-detail.vue` + `money-ui-contracts`：退款范围 UI 改造（全额/按行二选一），独立于 CI 红，进行中。
- `ISSUES.md` MA-489–494 登记 fixed / MA-495 登记——与审计实况一致。

---

## 4. 发现清单（P2，首审 + 11-29 复验状态）

### WA-001 [P2] 转账回调收口路径事务失效：`handleTransferNotify` 裸调 `finalizeFromChannel` 绕过 Spring 代理
- 引入：da9b5de6（沿用至 f094beda）｜位置：`MerchantWithdrawService.java`（11-29 HEAD 回调路径 :1005/1007 仍裸调；@Transactional 在 :870；查单路径 :1057/1060 正确用 `self.`，本仓自留注释即防这条）
- 后果：状态先独立提交、冻结消费后执行；钱包步中途失败→微信重投→状态已非 PAYING→重投 skipped→**冻结悬挂**；FAILED 分支同理（状态已 FAILED、冻结未释放），后续重试 `markPaying` 会**再冻结一次**（虚增）。CAS 保证不双账，但需人工修账。
- 状态：**仍存在（11-29 复验）**｜置信：高
- 修法（一行）：回调路径改 `self.finalizeFromChannel(...)`。

### WA-002 [P2] 退款通知幂等键不含金额/次数：同单第二笔部分退款的通知被整体吞掉
- 引入：45971670｜位置：`NotificationDispatchOutboxService.idempotencyKey`、`NotificationService`
- **11-29 状态：部分修复**——热修批（b1a87bff 合并的退款/通知修复）改 `notifyRefundAfterCommit(notificationKey)`：全额=`FULL:orderId`、部分=`PARTIAL:orderId:行集指纹`、余额=`BALANCE_REFUND:requestNo`，outbox 对 refund_success 优先用 clientMsgId；已随 11-29 测试服部署上线。
- **残留（降级为新 P3 WA-063）**：指纹=SHA256(skuId:quantity) 不含金额/轮次（同一行集第二轮部分退仍吞）；`OrderPaymentService.java:1163-1166` refundOrder 通用路径仍 `FULL:orderId`。

### WA-003 [P2] Kafka 渠道级失败约 2 秒重试后进 DLT，DLT 无消费者无告警 → 通知永久丢失
- 位置：`ExternalNotificationDispatcher.java:104-106`、`config/KafkaErrorHandlingConfig.java:33-39`；outbox 在 publish 成功时已 markSent 不再重试；站内信兜底仍在。
- **11-29 复验：仍存在**（全仓仍无 DLT 消费者/监控规则）｜置信：高

### WA-004 [P2] access_token 失效不逐出缓存，最长约 2 小时服务号发送全灭
- 位置：`WeChatOfficialAccountClient.java`（发送 errcode≠0 只 log+return false，不逐出 token 缓存）；生产 compose 默认 `NOTIFY_ASYNC_ENABLED=false` 可自愈，属缓解非根治。
- **11-29 复验：仍存在**（无 40001/42001/evict 逻辑）｜置信：高

### WA-005 [P2] `forms=[]` 直接零结信任设备协议语义，存在少收窗口；二次上报不补结算
- 位置：`DeviceReportController`（explicitEmpty 判定）+ `SettlementRecognitionService.trySettleEmptyRecognition`（explicitEmpty 无条件 return true，绕过空车策略）；二次上报有商品时 `existingOrder.isPresent()` 提前返回不补结算；控制器注释与设计文档对「二次甄别」口径矛盾。
- **11-29 复验：仍存在**（explicitEmpty 逻辑未动）｜状态：疑似需实跑｜置信：中

---

## 5. 发现清单（P3，首审，标注 11-29 存活状态）

### 资金/提现
- **WA-010** 授权结果通知把 openid 拼进 admin_audit_log detail（`WechatPayoutNotifyController.java:68`）。仍存在，高。
- **WA-011** 确认模式建单缺「≥¥2000 需加密姓名」本地闸（仅 `WeChatTransferClient.java:147` 免确认路径有）；当前被渠道单笔 ¥200 限额遮住。仍存在，高。
- **WA-012** `applyIdemKey` javadoc 仍是旧形态 `MW:<requestId>`（`MerchantWithdrawService.java:602`）。仍存在，高。
- **WA-013** 分账上限默认 30% vs 接收方 95% ⇒ 默认配置分账全不发、商户分成停留 ACCRUED 仅 failure_reason（107ac5a1 已声明属拍板）。需运营知情+建议 ACCRUED 主动告警。高。

### 通知
- **WA-020** 多角色绑定唯一约束实际失效：`uk_user_wx_official_binding ON (user_id, wx_official_app_id)` 中 user_id 是主键，`catch (DuplicateKeyException)` 不可达（`WeChatOfficialAccountBindingService.java:87`，11-29 复验仍在）。仍存在，高。
- **WA-021** BUSY 判定把 PROCESSING(5min TTL) 期间重投打进 DLT，与真实失败叠加可丢通知。仍存在，中。
- **WA-022** outbox 重试无上限、退避 360 分钟封顶为死代码（实际封顶 64 分钟），FAILED 行无限重试无终态无告警（11-29 复验 `:152` 未变）。仍存在，高。
- **WA-023** 模板种子 R 迁移 `ON CONFLICT DO UPDATE`：部署会静默还原运营手改（11-29 复验仍在）。仍存在，高。
- **WA-024** alreadySent 查后发非原子，并发同键可双发（兜底=Redis claim+微信 client_msg_id 去重）。仍存在，中。
- **WA-025** 服务号卡片失败原因归一化为「其他原因」（`MerchantWithdrawService.java:977`），47003 省略字段恢复后不自动补回。仍存在，高。
- **WA-026** 金额转元两套实现并存（`MerchantWithdrawService.java:227/581/1159/1163` double 除法 vs 仓内标准 BigDecimal）；`PayScoreOrderNotifyService` 的 stripTrailingZeros 会把 20.00 发成 "20"。仍存在，高。
- **WA-027** 商户日报直连渠道不走 outbox，失败当日不补发。仍存在，中。
- **WA-028** listener 释放失败日志对已哈希 key 再 sha256（可读性小疵）。仍存在，高。

### 对账/结算/退款
- **WA-030** V507 并行撞号、合并 ac303fa0 静默丢文件（HEAD 已无 V507__platform_fund_payout_idempotency 这一合并丢弃的历史迁移文件，其内容后以 V509 重落——文件名按 R3 锚点规则不带 .sql 后缀：它不是现存文件）。测试服 11-29 部署已干净消化；**生产部署前仍需核验** prod flyway_schema_history 有无 507=platform_fund_payout 行。
- **WA-031** 充值退款 reason 的 contains 早退分支：reason 恰含完整单号且总长 >128 时截断后无 `#orderId` 尾缀 → PROCESSING 行查单静默跳过。11-29 部分改善（非 contains 路径已先留 suffix 空间），**contains 早退分支仍在**（`PaymentService.rechargeRefundReasonWithOrderId`）。仍存在（收窄），中。
- **WA-032** 对账改 10:30 后月结调度注释仍写「01:30 之后」（`MerchantSettlementBillScheduler.java:14-15`）。仍存在，高。
- **WA-033** ~~运营资金对账调账无行锁~~ → **11-29 已修复**：`applyRecon` 改 `findByIdForUpdate` + 锁内幂等重查。
- **WA-034** 备付恢复自动重试无次数上限（`payout_retry_count` 只增无闸），渠道长期 NOT_ENOUGH 时每小时循环。仍存在，高。
- **WA-035** 账单 rawDetail 读回带 JSON 引号转义（`PlatformBillLine.java:23-25`），运营肉眼比对可读性下降；正确性由真库往返 IT 钉住。仍存在，高。

### 迁移/基建
- **WA-040** V520 在 user_info 热表建局部唯一索引未用 CONCURRENTLY（迁移头自声明 LOCK_RISK: high 须低峰执行）。**生产部署窗口注意事项**。仍存在，高。

### 设备/营销/商户/基建
- **WA-050** 商户端设温把将邑 501 明确拒绝吞成笼统文案（`MerchantDevicePortalService.java:355-364`，11-29 复验仍在）；admin 出口已按 MA-403 精神透出真实原因，商户出口漏改。仍存在，高。
- **WA-051**（涉券资金）邀请下线 Step 1 半下线残留：新人券补发路径不挂总开关（`MemberInviteService.summary → repairInviteeCouponIfMissing`，11-29 复验仍不检查 `enabled()`）；当前仅靠券模板 INACTIVE 挡住，运营改回 ACTIVE 即触发补发 ¥5 券。仍存在，高。
- **WA-052**（涉券资金）邀请人奖励券独立事务先提交、外层回滚 ⇒ 下一单重复发券；11-29 重组为 FirstOrderInviteSettler（不碰 member 行）但幂等仍靠外层 invite_settled_at，**结构未变**（`MemberService.settleInviteRewardIfNeeded:246-264`）。仍存在，中。
- **WA-053** 漂移检测同柜去重是 JVM 内语义，trade 双副本下同柜可各拉一次 classes.txt（正确性由条件撤戳保证，仅 OSS 负载翻倍）。仍存在，高。
- **WA-054** 部署同 SHA 同大小跳过上传无内容校验（自动化路径安全，仅人工预传极端场景）。仍存在，高（风险低）。
- **WA-055** 营业执照上传信任声明 Content-Type、解码失败走「原样保留」宽容路径（无 XSS 无越权，仅台账脏数据；注释自认设计取舍）。仍存在，高。
- **WA-056** `gatePayout` 对三注册通道之外渠道字符串 400 硬拒（历史脏数据渠道会中断打款；当前被 PayoutChannelRegistry 常量约束实际不可达）。仍存在，中。

---

## 6. 首审窗口「引入 → 本周自修」闭环（肯定面）

1. CANCELING 当终态 → f094beda 白名单唯一真值源 + 门禁全仓禁入。
2. ALREADY_EXISTS 归 definiteFail 直接释冻 → da9b5de6 查单裁决。
3. 幂等键 `MW:<id>` 含冒号必 PARAM_ERROR → da9b5de6 `MW%010d` + 断言（B5 真打款实证）。
4. 线长确认模式「建单后才拒」→ da9b5de6 建单前预拒。
5. 回调落账失败不还 nonce → da9b5de6 两端点 catch 归还。
6. 门禁 `__selftest` 拼写空转 → f094beda 修复。
7. 82dcfa84 嵌套 afterCommit/随机 UUID → 21c1c1ef + 45971670 收口。
8. f10adf1e 响应体含 openid hint 入日志 → 0d0da625 mask。

---

## 7. 主线亲审「核实无问题」否定性结论

- 9ffec7bd 手续费借贷方向/差额幂等正确 + advisory 锁；e33b6648 金额口径正确；8549e6b8 退款四态 UNKNOWN 有 payment_operation 兜底+分钟级推进、采购退货 fail-closed、月结 sheet 全行锁；9294d141 中间件面无绕过；V520 身份分列与代码配对成立（消费 ID 生成硬上限 <1e8）；MA-489–494 关键断言与 HEAD 一致。
- 11-29 增补：密钥扫描（源码面）零提交密钥；V501 窗口内二次改动（补头注）发生在首次部署前无 checksum 风险；dom4j 旧依赖排除实锤（pom exclusions 在位）。

---

## 8. 流程/纪律观察

1. 45971670 改 send→sendAfterCommit 未同步门禁判据，推送后 CI 才暴露（11-28 已修复）。
2. `fix/door-open-semantics` 仅本地分支部署测试服，谱系收口依赖合入。
3. 两个版本号时序假设（V515 复用/V507 撞号）——并行会话各自推进迁移号，需部署前 flyway_schema_history 核对兜底；测试服已消化，生产核验项保留。
4. 迁移例外表=人类 attest + 负向用例防误用，每次使用应留服务器实测记录（MA-495 有）。
5. **4b4993c6 冻结闸改共享原语未在提交信息披露波及面**（日扣费/佣金/租赁语义一起变了）——共享原语改动需全调用方披露（→ WA-060）。
6. 本审计报告首版文件曾被并行会话工作区清理误删、`cat >>` 重建只剩 §10，11-29 用 Write 全量重建——共享工作区未跟踪文件同样会被误清理，重要产出应及时提交或落 ISSUES.md。

---

## 9. 建议后续动作（本审计不执行，待拍板）

1. **生产部署前必查**：prod flyway_schema_history 有无 507=platform_fund_payout 行（WA-030）；支付宝证书三件套 env 已配齐与否（86fef513 依赖）。
2. **WA-060/061 一起收**（同一原语）：冻结闸从 `WalletEngine` 共享方法挪到提现/冲正专用路径，或保留闸但退款冲正撞冻结时转告警+人工单而非 412 重试循环；同步修正 javadoc 与 `RevenueSplitService:313-317` 矛盾注释。
3. **WA-062**：`expireCommands` 任务体包 try/catch（或改自管调度线程），防 Redis 瞬断永久取消巡检。
4. **WA-001** 一行修：回调路径改 `self.finalizeFromChannel`。
5. 通知可靠性：DLT 消费/告警（WA-003）、token 40001/42001 逐出（WA-004）、WA-063 指纹补金额/轮次维度 + refundOrder 通用路径改 PARTIAL 键。
6. WA-005 需真机实跑判定「先 [] 后有货」场景后拍板（二次上报补结算或明确协议禁二次）。
7. WA-010 openid 出审计日志；WA-034 备付重试上限；WA-022 outbox 终态+告警；WA-051 补发路径挂开关（营销 Step 2 一并）。
8. 是否把 WA-xxx 正式登记进 ISSUES.md（MA 续号）由用户拍板。

---

## 10. 11-29 终版增补明细（94b375b3..HEAD，74 提交复审）

### 10.1 已确认修复闭环（对比首版）

- **MA-488（P1 余额退款在途切片双退）**：60b9e415 真闭环——冲回额扣除 processing（`BalanceRefundService.java:707`）、在途片保持 PROCESSING、申请保持 PROCESSING、回调确认只认 PROCESSING、UNKNOWN 归在途，附两切片「S1 PROCESSING + S2 FAILED」钉测。
- **MA-487（P2 CONFIRMED 月结无调整单）**：50f3a0ea 实现独立调整单（V529，DB 触发器禁改禁删、审批链复用+禁自审、仅 APPROVED 计入汇总、退款/补差链在 split 变更前挂 PENDING 调整）。
- **WA-002（P2）**：部分修复（残留降级 WA-063，见 §4/§5）。
- **WA-033（P3）**：已修（行锁+锁内幂等重查）。

### 10.2 新发现（终版新账，与 §4/§5 同源）

- **[P2] WA-060 冻结闸进入共享负向挂账原语，日扣费/佣金冲正/租赁扣费被静默挡死** | 4b4993c6 | `WalletEngine.java:188-205`（javadoc 仍写「无余额校验」）| `debitIfAbsentAllowNegative` 内加 `requireBalanceNotBelowFrozen`（412），波及 `MerchantDailyIncomeNotifyScheduler.java:646`（DAILY_FEE，:634-638 注释明确「余额可负=欠费挂账」为 2026-10-14 拍板口径、:258-264 catch 后当日不补扣）、`CommissionClawbackService.java:160,226`、`DeviceRentalService.java:169,204` | 提现冻结窗口内商户日费漏收且不自动补；提交信息未披露波及面 | 仍存在，高
- **[P2] WA-061 冻结余额商户的退款冲正永久 412 循环、无专项告警** | aa223de6/4b4993c6 | `WalletEngine.java:292` + `RevenueSplitService.java:577-595`（reverseWalletCredit 不捕获；:313-317 旧注释「退款冲正不得被余额闸卡死」与新闸直接矛盾）| frozen>balance-amount 时冲正 412 → 退款 finalize 回滚 → 反复重试反复失败，无人工单/告警；防资损方向正确但缺 liveness | 仍存在，高
- **[P2] WA-062 严格模式 Redis 瞬断令设备命令超时巡检周期任务永久自杀** | 24bf86b6 | `DeviceCommandTracker.java:118`（scheduleWithFixedDelay）+ `:253-263`（prod/staging Redis 异常 throw）| JDK 契约：任务抛异常后周期执行被永久取消 ⇒ 一次 Redis 抖动后命令永不过期、超时不回调 trade，无恢复路径 | 仍存在，高
- **[P3] WA-063 WA-002 残留：部分退通知指纹不含金额/轮次 + refundOrder 通用路径仍 FULL:orderId** | `SettlementPartialRefundService.java:133-146`、`OrderPaymentService.java:1163-1166` | 同行集第二轮部分退通知仍被吞 | 仍存在，高
- **[P3] WA-064 退款查单 404 对 CHANNEL_FINALIZED 单只改 reason 不移出扫描集，告警可重复** | beb9357a | `WeChatRefundReconciler.java:168-205` + `PaymentOperationMapper.java:31-48` | 仍存在，中
- **[P3] WA-065 支付宝客户端每次调用重建 DefaultAlipayClient（每请求重读三份证书）** | 86fef513 | `AlipayOpenApiClient.java:161-175`、`AlipayTransferClient.java:146-160` | chargeOrder 事务内同步链路延迟 | 仍存在，高

### 10.3 其余 12 个新提交核实结论（均闭环无新 P2）

f6e41263（供应商付款幂等键必填+insertIfAbsent 原子兜底+重放校验+已付款禁退货）、5367a437（货位账全链带 binId+FOR UPDATE 非负）、fd9022bb（第三方收款方：AES-256-GCM 密文落库只回掩码、付款三入口强制 payee+voucher+paidAt、重放 409、V531/532 权限种子）、6d9da547（退款跨期匹配+空账单集合判定）、0a1a8bb8/beb9357a（退款未受理 404 闭环）、86fef513（支付宝证书模式全链迁移+证书私钥全走 env+仓内无密钥文件+wap 下线 fail-closed；BANK 通道注销、历史列保留）、80cdfd08（银行死代码清理无悬空）、aeba6634（风控独立权限 V530）、82355ee6/9f9ab987（通知枚举/模板字段对齐）、3d5d6211（超时不误建未扣款争议）。

### 10.4 环境实况（11-29）

- 测试服已部署 56cad3d6（Flyway V532 失败迁移 0、trade 全量 3725/3725、V516 已回对齐、preflight 190/190、部署前新鲜备份已验）；迁移号两轮平移后至 V532；CI 当前 HEAD 1c0acda5 **绿**。
- 在途工作树（未审，移动目标）：通知模板字段小修（ExternalNotificationDispatcher/UnpaidOrderService + 测试）。

### 10.5 终版总账

**开 P2×7**：WA-001（回调事务失效）、WA-003（DLT 无消费）、WA-004（token 不逐出）、WA-005（forms=[] 零结）、**WA-060（冻结闸波及共享原语）**、**WA-061（退款冲正 412 死循环）**、**WA-062（巡检周期任务自杀）**。
**开 P3×29**：存活 26（WA-010/011/012/013、020~028、030/031/032/034/035、040、050~056）+ 新 3（WA-063/064/065）。
**已修复闭环 4 条**：MA-488（P1）、MA-487（P2）、WA-002 大头、WA-033。全窗无 P1。
最优先建议：WA-060/061 一起收（同一原语）；WA-062 包 try/catch；WA-001 一行改 `self.`。
