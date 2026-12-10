# 后端资金链路复审（trade-service）· 2026-12-09

审查对象：`services/trade-service`（HEAD `b831314b`；工作区仅 4 处未提交改动：`mapper/ShoppingSessionMapper.java`、`service/RiskControlService.java`、两个 e2e 测试、新增 `RiskOpenQuotaCountTest.java`，均不在本轮资金面主路径）。
基线：`docs/CODE_REVIEW_2026-12.md`（2026-12-04，13 轮全仓审查；CHECKLIST open=0 / touched 4 条均属仓库域）。
方法：4 路并行静态子审查（提现 / 结算分润 / 支付退款 / 对账账单）+ 主流程横切（接口契约、截断、金额单位）+ 实跑（资金域单测、10 条后端门禁）。全程只读，未改任何代码。
行号均为当前工作区版本；`…/` = `services/trade-service/src/main/java/com/aicabinet/trade/`，`…/xml/` = `src/main/resources/mapper/`。

## 结论

**资金写入原语这一层是扎实的**：单笔守恒（`platform = gross*bps/10000`、余数归商户）、幂等键与唯一索引、出款 CAS（`WHERE status=?`）、钱包冻结/放款行锁与快照链、对账主表唯一索引、退款腿确定性单号 + `ON CONFLICT DO NOTHING` 都有实现与用例支撑；资金域 **670 例单测全过**，10 条后端门禁 exit 0。

**6 项 P1**，集中在「跨侧口径」「期间归属」「失败分支终态」三处——都是单笔正确、但多主体/跨期/异常路径下才暴露的问题：

1. 提现的**渠道日额度**只统计商户表，而同仓 `PayoutAccountService:248-249` 明写「商户侧与线长侧都必须走本方法」——实现与契约自相矛盾；
2. **单收款人日额度**同样只算商户侧，线长表的同名聚合（`LineWithdrawRequestMapper:119`）**零调用者**；
3. **平台费率**：只读的配置列表接口会写默认 10%（`ensureDefaults`），且退款重算用「当前」费率——历史 0% 订单被回溯抽成（"配置优先"本身是 2026-12-07 产品拍板，不计为缺陷，只报副作用与回溯）；
4. **跨月落账**的分账行永久漏结：重建只跑「上月+本月」，且 `CONFIRMED` 账单被 upsert 冻结；
5. **充值退款**扣款幂等键含退款单号、回补键固定 `orderId` ⇒ 回补后再退可命中幂等不扣款（资金重复退回，前提待渠道确认）；
6. **对账差异**不落账、无处置闭环：`MISMATCH` 只有告警，运营端点只有 list/detail/run。

**P2 约 20 项**，其中「月结单 `settled_cents` 结构性恒 0（`SUCCESS` 无写入点）」「待结算用负向谓词把失败额并进待结算」「日结与月结归期口径不同」三条会让商户端两屏对不上，属口径类必修。

**一个横切形态**：资金域列表接口的**静默截断**是系统性的——全仓 147 处 `.last(...)`，多个资金列表直接返回 `List`、不带 `total`/`hasMore`（钱包流水、商户费用明细、月结调整）；小程序端此前只给「费用明细」补了提示，**调整记录 tab 至今无提示**。

## 问题清单

### P1 阻断

| # | 问题 | 证据 | 影响与建议 |
|---|---|---|---|
| 1 | 提现渠道日额度只统计商户表，漏算线长侧，可突破微信 ¥5 万/日共享池 | `…/service/MerchantWithdrawService.java:1455` `long channelUsed = withdrawMapper.sumAmountByChannelSince(payeeAccount.getChannel(), dayStart);`；契约在同仓 `…/service/PayoutAccountService.java:251-256` 的联合实现 + `:248-249` 注释「商户侧与线长侧都必须走本方法，不可各自查自己那张表」 | 商户+线长同一商户号合计越限 ⇒ 校验通过后渠道硬拒，钱已冻结、单进 `PAYING` 转人工。建议商户侧改调 `payoutAccountService.sumPaidAmountByChannelSince(...)`，并加门禁禁止直连 `withdrawMapper.sumAmountByChannelSince` |
| 2 | 单收款人日额度同样只算商户侧，线长表聚合零调用 | `…/service/MerchantWithdrawService.java:1446` 直查 `withdrawMapper.sumAmountByPayeeSince`；`…/service/PayoutAccountService.java:237-239` 的「联合」方法只 `return withdrawMapper.sumAmountByPayeeSince(...)`；`…/mapper/LineWithdrawRequestMapper.java:119` 定义后**全仓无调用**（grep 仅定义点） | 同一 openid 既收货款又收佣金时，微信「单用户单日 ¥2000」两侧各算一半 ⇒ 超额被拒。建议联合方法补线长项，商户侧改为调它 |
| 3 | 平台费率的两个副作用：只读列表触发默认 10%、退款重算用当前费率 | `…/service/SystemConfigService.java:977-979` `@Transactional listAll(){ ensureDefaults(); … }`（被 `api/SystemConfigController` 的 GET 调用，`:1146` 写默认 `"1000"`）；`…/service/RevenueSplitService.java:111-115` `if (fromConfig >= 0) return fromConfig;`；退款重算 `:789-803` `int rateBps = resolvePlatformRateBps(merchant); … clawbackWalletDelta(...)` | ① 仓库无该键迁移种子 ⇒ **打开一次系统配置页**就把全局费率从"缺省"变成 10%，商户特批（`merchant.platform_rate_bps`）随之失效；② 12-07 前按 0% 入账的订单一旦部分退款，会按 10% 重算并实扣商户钱包（回溯抽成）。建议：`ensureDefaults` 从只读入口移除（改迁移/启动种子）；分账行落库时固化当时的 `rate_bps`，重算只用行上费率。**"配置优先"是 2026-12-07 拍板的产品决策，不在本条内** |
| 4 | 跨月落账的分账行永久漏结，且无任意月重建入口 | `…/service/MerchantSettlementBillScheduler.java:51-54` 只 `rebuildMonth(previous) + rebuildMonth(current)`，无月份参数（`ScheduledTaskRegistry` 的"立即执行"同入口）；`…/mapper/MerchantSettlementBillMapper.java:34-43` `ON CONFLICT … DO UPDATE … WHERE merchant_settlement_bill.status <> 'CONFIRMED'` | 11 月订单在 12-02 后补缴（`UnpaidOrderService:767`）或支付分跨月 DONE（`PayScoreOrderNotifyService:249`）才落分账行 ⇒ `order.created_at` 落在 11 月，而 11 月已停止重建、又无调整单生成点 ⇒ 商户永久少结且无告警；若 11 月已 CONFIRMED 则不可逆。建议重建覆盖「存在未确认/待补行」的月份，或提供按月重建入口；`recordSplit` 在所属月已 CONFIRMED 时补一条 SUPPLEMENT 调整单 |
| 5 | 充值退款：扣款幂等键含退款单号、回补键固定 `orderId`，回补后再退会命中幂等不扣款 | 扣款 `…/service/PaymentService.java:1539-1541` `rechargeRefundDebitIdempotencyKey(orderId, refundCents, fullRefundNo(order))`；回补 `:1577-1580` 键 `"recharge-refund-compensate:" + orderId`（固定，不作废上面那条 DEBIT）；回补发生在渠道查单 `NOT_FOUND` 分支 `:784-790`，随后抛异常、订单仍 `PAID`；第二次进入只由状态守卫 `:1507`（`PAID` 放行） | 第 1 次：扣 100 → 渠道未受理 → 回补 100（余额复原、DEBIT 行保留）→ 运营再点退款：余额与单号同上 ⇒ `change()` 幂等命中**不再扣款** → 若渠道此次受理，则钱退给用户而钱包未扣。**待确认**：微信对「首次未受理的 `out_refund_no` 再次提交」是否受理（渠道若同样幂等拒绝，则退化为哑失败、不资损）。建议回补成对抵消（作废原 DEBIT 或键带轮次），并给 `REFUND_FAILED → COMPLETED` 加受控迁移 |
| 6 | 对账差异不落账、无终态、无人工处置入口，重跑直接覆盖原差异 | `…/service/ReconciliationService.java:236-241` 状态仅 `EMPTY/MATCHED/MISMATCH`，`:242-257` 差异只 `alertDispatcher.send("RECON_MISMATCH", …)` + metric；`…/api/OpsFinanceController.java` 端点仅 `GET /reconciliation`、`POST /reconciliation/run`、`GET /reconciliation/{reconId}`（无 claim/resolve/close）；重跑 `ReconciliationService:122-142` 先 `deleteByReconId` 再重写 | `diffCents` 不进入任何账务事实（`PaymentOperationTypes` 无差异类型；`payment_reconciliation` 表无 assignee/resolution 列）⇒ 修完重跑即覆盖，「当天差多少、谁查过」只剩审计日志一行；`LEDGER_ONLY` 侧只把前 50 个单号塞进 detail JSON（`:271`）。建议 MISMATCH 写 `ops_exception`（复用现有 OPEN→RESOLVED→ARCHIVED 台账，`ChargePendingReconciler:127` 已在用），未处置前禁止覆盖 diff |

### P2 应修

| # | 问题 | 证据 | 影响与建议 |
|---|---|---|---|
| 7 | 月结单 `settled_cents` 结构性恒 0：`SUCCESS` 全仓无写入点 | `…/service/MerchantSettlementBillService.java:293-297` 只认 `"SUCCESS"` 进 settled；`…/payment/WeChatProfitSharingService.java:708-711` 把微信 `FINISHED` 映射为 `WECHAT_SUBMITTED`；`grep -rn 'setStatus("SUCCESS")'` **零命中** | 零抽成模式下全部分账为 `LEDGER_ONLY`（钱已进可提现钱包）⇒ 资金日账单显示"已入账"、月结单显示"待结算/已结算=0"，商户两屏对不上。建议 `buildRows` 改用 `RevenueSplitStatuses.MERCHANT_CREDITED`，或补齐 `SUCCESS` 写入点 |
| 8 | 「待结算」用负向谓词，把 `FAILED/WECHAT_FAILED` 的商户分成也算进待结算 | `…/xml/OrderRevenueSplitMapper.xml:48`（c6）与 `:70`（c9）`CASE WHEN s.status <> 'SUCCESS' AND s.status NOT IN ('VOIDED','REVERSED')`；同文件 `:49` 又把同批行计入 `failedCount` | 一笔失败分账同时出现在"待结算金额"与"失败笔数"，待结算虚高且这笔钱永不到账。建议改正向枚举 `PENDING_SETTLE`，失败额单列 |
| 9 | 日结按 `split.created_at` 归期、月结按 `order.created_at` 归期 | `…/xml/OrderRevenueSplitMapper.xml:52` `AND s.created_at >= #{from} …`；`…/mapper/OrderRevenueSplitMapper.java:25` 结算单窗口用 `o.created_at` | 11 月订单 12 月落账：日结算 12 月、月结算 11 月，商户按日汇总无法与月结单对平（与 #4 同批数据的两个面）。建议商户可见报表统一到订单时间或明确标注归属口径 |
| 10 | 按行部分退：`mergeLinesBySku` 就地改行 + 写侧基数取**未去重**列表，同 SKU 多行时基数重复计入 | `…/service/SettlementPartialRefundMath.java:55-59` `bySku.merge(... a.setQuantity(a.getQuantity()+b.getQuantity()) ...)`（改的是仍在 `order.getLines()` 里的对象）；`…/service/SettlementPartialRefundService.java:292-296` 先 partition 去重、再用 `order.getLines().stream()` 求 `oldSubtotal`；预估侧 `:479` 用的是 `bySku.values()` | 同 SKU 两行时 `oldSubtotal` 偏大 ⇒ 折扣缩得偏小 ⇒ 剩余应付偏高、`refundCents` 偏小，与预估（渠道实退额）不一致，违反同处注释的"铁律 51：预估与写侧一致"。建议 merge 返回副本，基数改 `bySku.values()` 求和。**待确认**：识别结果是否会在同 SKU 产出两行 |
| 11 | 冲回重放调度：`IDEMPOTENT_SKIP` 被当成"仍冻结"，固定 `LIMIT 50` 按 `splitId` 升序，无重试计数与终态 | `…/service/SplitReversalReplayScheduler.java:129-141` `if (outcome != WalletMutationOutcome.APPLIED) { … return "FROZEN"; }`；扫描 `:69-73` `gt(walletReversalPendingCents,0) … orderByAsc(splitId).last("LIMIT 50")`；`WalletEngine:324-331` 还会返回 `IDEMPOTENT_SKIP` | ① 无需重放的行被误判冻结 ⇒ 欠账永不清零且日志误导；② 无法处理的最老 50 条会永久占住槽位，后续欠账永不进本轮，运营看不到积压。建议区分 `FROZEN_DEFERRED` 与 `IDEMPOTENT_SKIP`，加 `retry_count/last_attempt_at` 与转人工终态，扫描按 `updated_at` 轮转 |
| 12 | 商户/线长提现的 `pay_channel` 落库不一致：商户侧实际通道从不落库，线长侧失败分支把它写成 NULL | 商户 `…/mapper/MerchantWithdrawRequestMapper.java:57-68` `finalizeIfPaying` 无 `payChannel` 参数（`MerchantWithdrawService:942` 只改内存）；线长 `…/mapper/LineWithdrawRequestMapper.java:44` `.set(LineWithdrawRequest::getPayChannel, payChannel)`，而 `…/service/LineWithdrawService.java:454` 传 `null` | 商户单"实际走了 MOCK 还是真实转账"库里答不出来（对账/审计要靠 `payout_message` 猜）；线长单在"账户停用/未绑"分支清空申请时快照的渠道，运营台与按渠道筛报表出现空值。建议商户侧补 `payChannel` 写入；线长侧仅当非 null 才 set |
| 13 | 日限额「0=不限制」的语义在实现里反转成「0=全禁」 | `…/service/WithdrawPolicyResolver.java:24` 注释「0 一律视为不限制」、`:89` 返回配置值 0；`…/service/MerchantWithdrawService.java:1403` `if (used + amountCents > policy.merchantDailyLimitCents())`；线长同构 `…/service/LineWithdrawService.java:724` | 运营按提示把日限额填 0 ⇒ 该侧全部提现被拒。单笔上限 `:1385` 有 `> 0 &&` 守卫，日限额漏了。建议两处改为 `limit > 0 && used + amount > limit` |
| 14 | 备付拦截后的自动重试/收尾只扫 `WECHAT`，ALIPAY 单被拦即永久悬挂 | `…/mapper/MerchantWithdrawRequestMapper.java:232`、`:244` 均 `.eq(MerchantWithdrawRequest::getPayChannel, "WECHAT")`；`…/service/PlatformFundService.java:222-245` 的 `gatePayout` 不区分通道都可能 blocked | ALIPAY 单停在 `APPROVED/FAILED`+冻结，既不被重试捞起也不会被收尾 ⇒ 无终态、无自动解冻，只能人工。**待确认**：`platform_fund_account` 是否登记了 ALIPAY 账户。建议查询去掉通道字面量过滤 |
| 15 | 线长提现打款成功不登记平台资金池流出，资金池口径只读商户表 | 商户侧 `…/service/MerchantWithdrawService.java:737-741`、`:1079-1082` 有 `platformFundService.recordPayoutQuietly(...)`；线长 `…/service/LineWithdrawService.java:458` 直接 `finalizePayout`，构造器 `:84-118` 无 `PlatformFundService`；口径 `…/service/PlatformFundService.java:233`、`:340` 只读 `withdrawMapper.sumNetPendingByChannel` | 线长出款不进 `platform_fund_flow` ⇒ 台账余额恒高于渠道真实余额 ⇒ 商户侧备付校验放行、渠道 `NOT_ENOUGH`，落进 #14 的重试循环；日检缺口结论偏乐观。建议线长同样登记 `PAYOUT`（独立 `refType` 避免与商户 `requestId` 撞键），pending 口径扩到线长表 |
| 16 | 打款前置异常（解密失败/通道未注册）逃逸为 500，单据停 `PAYING` 后无合法出口 | `…/service/MerchantWithdrawService.java:734` `PayoutResult result = payoutService.payout(paying, merchant, account);`（`markPaying` 已提交）；异常源 `…/service/PayoutAccountService.java:197` `cipher.decrypt(...)`、`…/service/MerchantWithdrawPayoutService.java:120-122` `PayeeIncompatibleException`；出口 `payout()` 只认 `APPROVED/FAILED`（`:493`）、`cancelFailed` 只认 `FAILED`（`:531-532`） | 密钥轮换/历史密文不匹配、或收款账户指向已下线通道时，单子永久 `PAYING`（真实渠道 `mayAutoFailOnPayingTimeout` 恒 false，`:1341` 转人工），冻结只能改库释放；线长同构。建议把"确定未出款"的前置异常在 `executePayout` 内收敛为 `finalizeFromChannel(false, …)` |
| 17 | 退款「下游续跑」扫描永久饥饿：查询不带下游状态谓词 + 升序 + LIMIT | `…/service/RefundResumeService.java:230` `eq(operationType,"REFUND").eq(status,"COMPLETED").isNotNull(refundContextJson).orderByAsc(createdAt)`，DONE 过滤只在 Java 侧 `:238`；DONE 行永不删除 | 累计 20 条带上下文的 COMPLETED 退款后，最老的 20 条永为 DONE ⇒ 真正待补跑的行永不捞出，"同步成功但进程崩溃"的分钟级兜底实际失效且无告警。建议把下游状态下推到 SQL（`refund_context_json->>'downstreamStatus'='PENDING'`，`PaymentOperationMapper:39-43` 已有范式） |
| 18 | 支付分 `DONE` 回写订单无 CAS/无锁，整行 `updateById` 覆盖 `refunded_cents`，且终态白名单不含 `DISPUTED` | `…/service/PayScoreOrderNotifyService.java:37` 白名单仅 `REFUNDED/PARTIAL_REFUNDED/CANCELLED`；`:239` `cabinetOrderMapper.updateById(order)`；`…/domain/CabinetOrder.java:61` `private int refundedCents;`（primitive 必写）；`DISPUTED` 真实写入 `…/service/DisputeService.java:340` | ① 争议中（`DISPUTED`）收到迟到 DONE 会被改写 `PAID`，争议去重判据失效、单可再退；② 并发窗口下 `refunded_cents=0` 覆盖回去，与 `payment_operation` REFUND 行永久分叉。**待确认**：并发窗口实际频率。建议改条件更新（`where order_id=? and status='PENDING'`）、`refunded_cents` 改增量 SQL、白名单并入 `DISPUTED` |
| 19 | 充值退款把渠道 HTTP 包进外层 DB 事务，行锁跨渠道调用 | `…/service/OpsMemberFinanceAdminService.java:197` `@Transactional public RechargeOrderDto refundRecharge(...)`；内部 `…/service/PaymentService.java:1179` 在同一事务内 `weChatPayClient.createRefund(...)`，`queryRefund` 二次探测同样在事务内（`:1184`） | 慢渠道/超时把 `user_account` 行锁与连接钉在事务里（该用户所有余额操作串行阻塞），退款失败还连带回滚已落账步骤；与本类自述纪律 `:760`「不可把 HTTP 退款包进同一事务」矛盾。建议改为"短事务准备 → 事务外 HTTP → 短事务落库" |
| 20 | 微信资金账单把 404 / 无 `download_url` 一律当"未就绪空账单"，账实核查可被静默跳过 | `…/reconciliation/WeChatFundBillService.java:40-53` `if (result.status()==404 || NOT_READY_CODES…) return parse("", date);` / `if (downloadUrl blank) return parse("", date);`；对照交易账单 fail-closed `…/reconciliation/WeChatPlatformBillProvider.java:60-69` | 空账单 ⇒ `endingBalanceCents==null` ⇒ `…/service/PlatformFundBillReconciler.java:66-71` 直接跳过余额核对，任务仍记 SUCCESS（仅摘要一行）。网关 404/路由错配与"当天真没流水"不可区分。建议只有 `NO_STATEMENT_EXIST/STATEMENT_CREATING` 算未就绪，跳过时任务记 SKIPPED 并在运营台可见 |
| 21 | 平台资金差异自动改余额抹平（无人工确认），且账单汇总行不校验 | `…/service/PlatformFundBillReconciler.java:85-105` `long diff = billEndingBalanceCents - localEndingBalance; if (!accountMapper.adjustBalance(accountId, diff)) …` + 写 `TYPE_ADJUST` 流水；`…/reconciliation/WeChatFundBillCsvParser.java:31-37` 把"总笔数/收入/支出"整行丢弃，`net` 只用于日志（`:51-58`） | ① 差异不论性质（漏记 PAYOUT/漏记充值/D/D+1 时序差）直接并入 `balance_cents`，`DataConsistencyService:1400-1425` 只验 `balance == Σflow`（adjust 后必然成立）⇒ 账实偏差从此不可见；② 时序差写成反向 ADJUST 噪音；③ 半截下载的账单会触发错误巨额调整。建议超阈值不自动 adjust，落差异单待人工；解析用汇总行做完整性断言 |
| 22 | 账本按本地 `created_at` 入窗、渠道按交易日入窗 ⇒ 跨零点回调必然产生双向当日假差异 | `…/service/ReconciliationService.java:165-168` 窗口 `[D 00:00, D+1 00:00)` 后 `sumLedger`；`…/mapper/PaymentOperationMapper.java:265-273` 过滤列为 `created_at`；同账本内充值却按 `paid_at` 归日（`…/xml/RechargeOrderMapper.xml:19-22`）；账单侧 `…/reconciliation/WeChatBillCsvParser.java:34` 恒取 `billDate.atStartOfDay` | 23:5x 支付、次日 0 点后落库 ⇒ D 日 `PLATFORM_ONLY`、D+1 日 `LEDGER_ONLY`，两条假差异都要人工看；同一账本两套时钟。建议窗口改按业务时间，或加"T+1 二次匹配"，账单解析保留真实交易时间 |
| 23 | 账单明细表无唯一键，且分布式锁在事务提交前释放，并发重跑可重复导入 | `…/src/main/resources/db/migration/V86__production_enhancements.sql:21-36` 只有 `idx_platform_bill_recon`，无 `(recon_id, platform_trade_no)` 唯一约束；`…/service/ReconciliationService.java:122` 方法级 `@Transactional`，锁在方法内 `finally` 释放（`:142` 附近），删除 `:132` / 插入 `:217-228` | 定时任务与运营"立即对账"重叠时，第二执行体可在"锁已释放、事务未提交"窗口进入：`deleteByReconId` 看不到未提交明细 ⇒ 两份明细共存（明细页重复、matched 翻倍）；若当日无主行则撞 `(recon_date, channel)` 唯一索引直接 500。建议改 `pg_advisory_xact_lock`（随事务释放）或把锁提到事务外层，并补唯一索引 |
| 24 | 对账"日缺口"不可见：失败日整行回滚无记录、跳过分支仍记 SUCCESS、CHECK 里允许的 `FAILED` 永不写入 | `…/service/ReconciliationService.java:238-241` 只写 `EMPTY/MATCHED/MISMATCH`；`…/db/migration/V493__reconciliation_status_empty.sql:13` CHECK 含 `'FAILED'` 无写入点；`…/service/ReconciliationScheduler.java:68-75` 资金账单未就绪只拼 summary，任务仍 SUCCESS | 账单 500/解析失败时整个事务回滚 ⇒ 对账页只显示"有行的那几天"，运营看不出"12-07 没对过"。建议失败时用 REQUIRES_NEW 写一行 `FAILED` + 错误摘要，运营台加"应有日期 vs 已有行"缺口提示 |
| 25 | 支付宝账单解析静默丢行、表头失配返回空、空金额按 0、固定 UTF-8，且无 T+1 前置 | `…/reconciliation/AlipayBillCsvParser.java:168-171` `catch (Exception e) { log.debug(...); return null; }`（逐行丢）；`:88-90` 找不到表头 `return new ArrayList<>()`；`:185-190` 金额空串返回 0；`:42/:59` 固定 UTF-8；`…/reconciliation/AlipayPlatformBillProvider.java:37-46` 无当天拦截（对照 `WeChatPlatformBillProvider:50-54`） | 与微信侧已改的"不得静默丢行"（`WeChatBillCsvParser:47-81` 逐行 WARN + 汇总计数）口径不一致：丢行制造 `LEDGER_ONLY/PLATFORM_ONLY` 假差异，两侧都空时还会记 EMPTY 假绿。**待确认**：支付宝历史账单是否 GBK（拿真实文件验证）。建议与微信侧对齐 + 编码探测 + T+1 前置 |
| 26 | 自动对账只对微信：支付宝交易账单与支付宝/银行资金台账无账实核对入口 | `…/service/ReconciliationScheduler.java:70` `reconciliationService.runDaily(null, yesterday, "WECHAT")`；`…/service/PlatformFundBillReconciler.java:58-61` 只查微信账户；台账侧支持三渠道 `…/service/PlatformFundService.java:394-404`；`AlipayPlatformBillProvider` 全仓仅 `PlatformBillProviderRegistry:35` 引用 | `ALIPAY_ENABLED` 当前默认 false（`application.yml:387`），一旦开启只能人工"立即对账"；支付宝/银行的 `platform_fund_account` 永远无法与渠道对账。建议按"已启用渠道"遍历，对无账单 API 的渠道提供人工登记入口 |
| 27 | 流量费按「当前商户名下设备 + 当前费率」计历史日：换绑后补算会同柜同日双扣 | `…/service/MerchantDailyIncomeNotifyScheduler.java:688-689` 设备集合来自**当前** `merchantId`；`:717-719` 幂等键只有 `(merchant, date)`；补算入口 `:463-465` `rerunDailyFees(D)`；`…/service/DeviceDataFeeBillService.java:187` 账单商户取设备当前归属、`:214-226` 金额按 `deviceId` 全月台账合计 | 设备月中 A→B 换绑后补算：A 当日已扣、B 再扣一次（幂等键按商户隔离）⇒ 同柜同日双收；日扣也按当前归属记账；月结账单金额含 A 付过的部分但商户写 B ⇒ 商户"费用明细"与钱包实扣对不上。建议日扣以"设备当日归属快照"为计费主体，月结按 `merchant_id` 分组取台账 |
| 28 | 机器账单：退款不冲减已出账单，出账读"当前配置"而非账期时点 | `…/service/MachinePayeeBillService.java:127-144` 用当前 `bps` × 账号 GMV 一次算死，`:155-176` 已存在 `PENDING/SETTLED` 即跳过（只有 VOID 才重算）；类注释 `:26-27` 声明"改动只影响后续账期" | 上月订单本月退款时分成已出账不可重算 ⇒ 场地方按虚高 GMV 分成；作废重出又会按当前配置整月重算，纠错引入新偏差；上月账未出时改配置则反向污染。建议出账把 `share_bps/电费/费率版本` 快照进账单行，并提供"退款冲减"（负向调整行） |
| 29 | 契约：资金列表接口缺 `total`/截断提示——商户端「调整记录」tab 至今无提示 | 后端 `…/service/MerchantFinanceService.java:254`、`:292` 两处 `.last("limit 200")`（`listFeeLedgers` / `listSettlementAdjustments`）；前端 `clients/merchant-mp/src/pages/settlement-detail/settlement-detail.vue:40` 提示仅 `v-if="tab === 'fee'"`，`:64-81` 调整分支无任何上限提示；`…/api/MerchantWalletController.java:57-58`、`…/api/OpsStaffWalletController.java:53` 直接返回 `List`（`WalletLedgerMapper:42/47` 静默 clamp 200） | 月结调整同样按 200 条硬截断且前端不传月份（`endpoints.ts:79` 无参数）⇒ 与已修的"费用明细"同型缺陷仍在。建议：后端对这两处返回 `total`/`truncated`（或 `PageResult`），前端调整 tab 补同款提示；钱包流水接口一并补 `hasMore` |

### P3 建议

| # | 问题 | 证据 | 建议 |
|---|---|---|---|
| 30 | 佣金冲回逐次整数除法截断，多次小额退款累计少冲 | `…/service/CommissionClawbackService.java:143`、`:212` `long gross = credited * gmvDelta / gmvBase;` | 改"按基数算目标冲回额取整一次"的累计式 `target - already` |
| 31 | 行级活动优惠按数量缩放、订单头按小计缩放，两套取整 | `…/service/SettlementPartialRefundMath.java:112-113`（`scaleByQuantity`）；`…/service/SettlementOrderSupport.java:260-261`（`Math.round(double)`） | 统一缩放函数，或展示层标注允许差 1 分 |
| 32 | 月结确认/调整复用"提现审核"权限位 | `…/service/MerchantSettlementBillService.java:196`、`…/service/MerchantSettlementBillAdjustmentService.java:69/198` 均 `"ops:merchant-withdraw:review"` | 拆 `ops:settlement-bill:confirm` / `:adjust` |
| 33 | 分账终态无统一守卫：`SETTLED` 可直改 `VOIDED` 且保留 `settled_at` | `…/service/RevenueSplitService.java:812-816` 重算路径改状态，未清 `settledAt`；`:296`、`:773` 只早退 `VOIDED/REVERSED` | 在 `RevenueSplitStatuses` 旁加显式迁移表，回退时清 `settled_at` + 审计 |
| 34 | 提现单无申请人字段，无法做申请≠审核 | `…/domain/MerchantWithdrawRequest.java:17-42` 只有 `reviewerId`；申请人仅审计日志（`MerchantWithdrawService:626-629`）；同仓已有 maker-checker 先例 `…/service/ApprovalWorkflowService.java:660-666` | 加 submitter 列并拒绝自审。**待确认**是否为合规要求 |
| 35 | 手续费舍入口径未显式化，溢出保护在除法之后 | `…/service/WithdrawFeeCalculator.java:36` `long fee = flat + amountCents * bps / 10_000L;`，`:38-40` 溢出判断在除法后 | 改显式 `Math.floorDiv` + 乘法前短路保护 + 单测钉方向 |
| 36 | 微信交易账单手工 `split(",")`，手续费列（22 基）可被含逗号字段顶位 | `…/reconciliation/WeChatBillCsvParser.java:32` `line.replace("\`","").split(",")`，手续费取 `cols[22]`（`:91-96`）；同包资金账单解析器已带引号感知 `WeChatFundBillCsvParser:61-83` | 复用带引号感知的切分，或按表头列名定位 |
| 37 | 分成金额向下截断，与通道费 `Math.round` 口径不一致 | `…/service/MachinePayeeBillService.java:140` `gmv * bps / 10_000L` vs `…/service/FundBillService.java:150-155` `Math.round(...)` | 统一半进位并注明尾差处理 |
| 38 | 平台资金日检"归集核对"按自然月比对两侧流量，跨月归集必然误报 | `…/service/PlatformFundService.java:357-372` `sumPlatformCentsBetween(monthStart, now)` vs `sumAmountByTypeBetween(TYPE_SWEEP, monthStart, now)` | 改累计差额或让 SWEEP 带所属账期 |
| 39 | Mock 账单忽略 `channel` 参数，用聚合账单对单渠道账本 | `…/reconciliation/PlatformBillProviderRegistry.java:30-32` mock 分支不看 `ch`；`…/service/ReconciliationService.java:358-371` 账本仍按 channel 过滤 | mock 按请求渠道过滤，或账本 scope 同样放开 |
| 40 | 运营台"执行对账"默认今天是今天，而微信账单 T+1 | 前端 `clients/admin-vue/src/views/reconciliation/ReconciliationView.vue:427-430`；后端 `WeChatPlatformBillProvider:50-54` 当天直接拒 | 默认 `today-1`，禁用今天及以后 |
| 41 | 支付宝"已入账通知"重复投递回 400 而非 success | `…/payment/AlipayNotifyService.java:72` 重复 `notify_id` 抛 `IllegalArgumentException`；`…/config/GlobalExceptionHandler.java:118` 映射 400 | 命中占位且已入账时回 `success` 幂等退出 |
| 42 | 每日自助退款次数按"流水行"计数，拆腿与未完成行各占额度 | `…/mapper/PaymentOperationMapper.java:140` 计数不区分状态与腿；组合单退款落两行（`OrderPaymentService:1367`、`:1494`） | 只计 `COMPLETED` 并按退款意图去重 |
| 43 | 部分退款后充值单置 `REFUNDED`，剩余可退本金移出可退集合 | `…/service/PaymentService.java:1566`（调用 `:832`）；`…/mapper/RechargeOrderMapper.java:87` 可退集合只收 `PAID`；`…/service/BalanceRefundService.java:824` 依赖该集合 | 可退集合改判 `refunded_cents < amount_cents` |
| 44 | 支付分入账金额与订单应付无一致性校验/告警 | `…/service/PayScoreOrderNotifyService.java:202` 直接用 `actualAmountCents`，无与 `totalAmountCents` 比对分支（对照充值侧 `PaymentService:1788-1793`） | 不一致落 HIGH `ops_exception`，按实收为准转人工 |
| 45 | 线长打款在途未映射 202，运营看到 500 更易重复点击 | `…/service/LineWithdrawService.java:848-851` 直接 500；对照商户侧已映射 `…/service/MerchantWithdrawService.java:1715-1723` | 线长补 `PayoutPendingException → 202` |
| 46 | 线长分→元用 `double`，与商户侧 BigDecimal 口径不一致 | `…/service/LineWithdrawService.java:779-780` `String.format("%.2f", cents / 100.0)`；对照 `MerchantWithdrawService:1470-1472` | 改 `BigDecimal.valueOf(cents,2).toPlainString()` |
| 47 | 注释自相矛盾：`resolvePlatformRateBps` 声明"系统配置优先"又称"商户列 >0 时按商户覆盖" | `…/service/RevenueSplitService.java:105-109` | 按实际行为改写注释，避免下一个人按注释改错 |

## 附表 A：实跑证据（2026-12-09 21:57–22:10）

| 项 | 命令 | 结果 |
|---|---|---|
| 资金域单测 | `mvn -B -o -pl services/trade-service -am test -Dtest='*Withdraw*,*Wallet*,*Settlement*,*Fee*,*Payment*,*RevenueSplit*,*Recon*,*FundBill*,*Arrear*' -Dsurefire.failIfNoSpecifiedTests=false` | **BUILD SUCCESS，670 例 0 失败 0 错误**（含 `WalletArrearsLockSqlIT` 19.9s、`WeChatRefundReconcilerTest` 8 例、`WithdrawEligibilityServiceTest` 13 例等） |
| 后端门禁（10 条） | `node scripts/check-*.mjs` | 全 **exit 0**：money-column-registration、money-yuan-prefix、migration-immutable、migration-safety、migration-unconditional-delete、flyway-seed-separation、migration-number-order、mysql-isms-in-migrations、merchant-endpoints、consumer-endpoints |

**环境事实（供复现）**：Java 17.0.17 / Maven 3.9.11，无 wrapper。`trade-service` 依赖 `common-core`，**必须在仓库根以 `-pl services/trade-service -am` 构建**；直接进 `services/trade-service` 跑 `mvn` 会因缺 `com.aicabinet.common.dto.PageResult` / `RefundEstimateDto` 而编译失败（非代码缺陷，是构建入口问题）。

## 附表 B：审查覆盖范围

| 路径 | 覆盖类 | 结论条数 |
|---|---|---|
| 提现 | `MerchantWithdrawService`、`WithdrawFeePolicy`、`WithdrawFeeCalculator`、`WithdrawEligibilityService`、`WithdrawPayoutPolicy`、`WalletEngine`、`payout/`（10 个）、`MerchantWithdrawRequestMapper`、`LineWithdrawRequestMapper`、`WalletLedgerMapper` | P1×2、P2×5、P3×8；无问题清单 16 项 |
| 结算分润 | `SettlementOrderFinalizeService`、`SessionSettleService`、`RevenueSplitService`、`SettlementPartialRefundMath`、`SplitReversalReplayScheduler`、`MerchantSettlementBillService`、`MerchantSettlementBillAdjustmentService`、`CommissionClawbackService`、`RevenueSplitStatuses`、相关 Mapper XML | P1×2、P2×5、P3×4；无问题 12 项 |
| 支付/退款 | `PaymentService`、`OrderPaymentService`、`payment/`（回调、支付分）、`ChargePendingReconciler`、`RefundResumeService`、`RefundRetryScheduler`、`BalanceRefundService`、`PaymentOperationMapper`、`PayScoreOrderMapper`、`BalanceRefund*Mapper` | P1×1、P2×3、P3×4；无问题 16 项 |
| 对账账单 | `reconciliation/`（微信交易/资金账单、支付宝、Mock、注册表）、`PlatformFundBillReconciler`、`FundBillService`、`ReconciliationService/Scheduler`、`DeviceDataFeeBillService`、`MachinePayeeBillService`、`PlatformFundService` | P1×1、P2×9、P3×5；无问题 16 项 |
| 主流程横切 | 147 处 `.last(...)` 全量清点；接口返回 `List` vs `PageResult`；金额单位（`YuanFen`、primitive 分、`double` 残留）；前端提示对应关系 | #29 及逐项核对 |

## 已核查无问题（择要）

- **单笔守恒**：`platform = gross*rateBps/10000`、`merchant = gross - platform`，余数固定归商户（`RevenueSplitService:225/476/529/795`）。
- **结算单内部守恒**：`settled + pending = merchant`（同一批非冲正行二分，`MerchantSettlementBillService:288-300`）。
- **出款 CAS 单向**：`WHERE status=?` → `PAYING`；终态 `WHERE status='PAYING'`（`MerchantWithdrawRequestMapper:41-49`、`:57-69`）。
- **余额不足判断与扣减同事务同行锁**：`WalletEngine:362-377` 在 `reload()`（FOR UPDATE）后重算可用额（`WalletAccountMapper.xml:12-16`）。
- **冻结→放款守恒 + 按单自证**：`gross = net + fee`，快照链 `balance+fee` 连续，`held = ΣFREEZE − ΣRELEASE − Σ(PAID+FEE)`（`WalletEngine:441-531`）。
- **退款腿幂等**：`out_return_no` 确定性 + `ON CONFLICT DO NOTHING` + `status <> 'SUCCESS'` 条件更新（`RevenueSplitService:481/563`、`OrderSplitReturnLegMapper:76-94`）。
- **回调验签链**：微信先验签后消费 nonce、时间戳偏斜 300s、金额不等抛 409 不消耗占位（`WeChatPayNotifyService:50-97`、`PaymentService:415-422/1788-1793`）。
- **同订单并发扣款**：`order:payment:{orderId}` 分布式锁 + 心跳续租 + 渠道前落 `CHARGE_PENDING`（`OrderPaymentService:2204-2243`、`:518-551`）。
- **渠道结果未知的收敛**：`CHARGE_PENDING` 2 分钟后查单，UNKNOWN 告警、15 分钟起 HIGH（`ChargePendingReconciler:68-136`）。
- **余额退款三段式**：`FOR UPDATE` 重查 + 申请 CAS + 切片行级 CAS + 分配守恒 `Σ切片 = 申请额`（`BalanceRefundService:529-570/757-807/819-859`）。
- **对账主表 `(recon_date, channel)` 唯一索引**兜底重复主行（`V9__commercial_ops.sql:73`）；两侧皆 0 记 `EMPTY` 不冒充 `MATCHED`（`ReconciliationService:236-241`）。
- **日渠道手续费幂等**：`pg_advisory_xact_lock` 串行 + 只补差额 + 不删已落账痕迹（`ChannelFeeLedgerService:48-68`）。
- **平台资金账户读后写先 `FOR UPDATE`**，余额可负并作为显式信号（`PlatformFundAccountMapper:112-126`）。
- **租金逐日 floor 的余数按日序分摊**，月合计恰等于月额（`MerchantDailyIncomeNotifyScheduler:692-700`）。

## 五处「待确认」的定论（2026-12-10 补测）

审查阶段把这 5 条挂在「待联调」，实际其中 4 条可用本地测试直接定论、1 条有官方文档，都不需要真实渠道：

| 项 | 结论 | 证据 |
| --- | --- | --- |
| #5 同号二次提交 | **资损成立**，不必等联调 | 微信官方文档：`out_refund_no`「同一退款单号多次请求只退一笔」，且「一笔退款失败后重新提交，请不要更换退款单号，请使用原商户退款单号」（[申请退款](https://pay.weixin.qq.com/doc/global/v3/zh/4012354681)）。代码侧：回补不改 `refunded_cents`、余额复原、`fullRefundNo` 由订单号派生 ⇒ 幂等键逐字相同 ⇒ 第二次被去重不扣款。新增 `PaymentServiceTest.debitForRechargeRefund_afterCompensate_sameAmountReusesDebitKey_andSkipsSecondDebit` |
| #10 同 SKU 多行 | **成立** | `mergeLinesBySku` 的合并 lambda 直接改写**入参对象**（非副本），新增 `SettlementPartialRefundMathTest.mergeLinesBySku_mutatesSourceLines_doubleCountsWhenSummedAfterMerge`：merge 后对源列表求和 500，正确应为 300；且 `SettlementOrderSupport.applyItemsToOrder:119-190` 逐 item 建行、不做 SKU 去重 ⇒ 同 SKU 两行可发生 |
| #14 ALIPAY 账户 | **默认未登记**（修法不变） | 全仓迁移零 `INSERT INTO platform_fund_account`（`V341__platform_fund_pool.sql` 仅建表）⇒ `gatePayout` 走软启动放行；新增 `PlatformFundServiceTest.gatePayout_alipayNotRegistered_softStartAllows`。但一旦登记，`MerchantWithdrawRequestMapper:248` 的硬编码 `payChannel="WECHAT"` 就让 ALIPAY 单永久悬挂 |
| #18 并发窗口 | **窗口存在已证**（频率仍需线上） | `PayScoreOrderNotifyTest.doneEvent_onDisputedOrder_rewritesPaidAndBreaksDisputeDedup`：`DISPUTED` 不在终态白名单 ⇒ 争议中被改写 `PAID`；`doneEvent_wholeRowUpdate_writesBackRefundedCentsWithoutCas`：整行 `updateById` 把实体携带的 `refunded_cents` 原样写回（无 CAS、非增量） |
| #25 支付宝账单编码 | **GBK ⇒ 静默空账单** | 新增 `AlipayBillCsvParserTest.parseDownloadedBytes_gbkEncodedBill_isSilentlyEmpty`：GBK 字节被按 UTF-8 解码 ⇒ 中文表头认不出 ⇒ 返回空列表，与「当天无流水」不可区分 |

实测：`SettlementPartialRefundMathTest` 7 例 / `AlipayBillCsvParserTest` 3 例 / `PlatformFundServiceTest` 24 例 / `PayScoreOrderNotifyTest` 18 例 = **52 例 0 失败**；`PaymentServiceTest` **43 例 0 失败**；均 BUILD SUCCESS。

对修复的影响：#5 按「回补成对抵消」修（不等渠道确认）；#10 按「merge 返回副本 + 基数改 `bySku.values()` 求和」修；#14 去掉通道字面量；#18 改条件更新 + `refunded_cents` 增量 SQL + 白名单并入 `DISPUTED`；#25 与微信侧对齐（逐行 WARN + 汇总计数）+ 编码探测 + T+1 前置。

## 五处修复的落地（2026-12-10）

按上文定论五条全部落地，改法与验证如下：

| 项 | 改动 | 验证 |
| --- | --- | --- |
| #5 退款轮次化 | 本地幂等键加 `:A{attempt}`（扣款 / 赠送冲销 / 失败回补三处共用同一轮次）；`nextRechargeRefundAttempt` 以「已落库的回补键」推导轮次，上限 50 对齐渠道单笔退款次数 | `PaymentServiceTest` 43 例；回补后再退取 `:A2`，不再被幂等吃掉 |
| #10 合并副本 | `mergeLinesBySku` 返回副本（源行不再被就地改写，合并时累加 `activityDiscountCents`）；写侧基数改 `bySku.values()`，与预估侧 `:479` 同源 | `SettlementPartialRefundMathTest` 8 例、`SettlementPartialRefundTest` 16 例 |
| #14 通道放开 | 两处 `findFundingRetry*` 由 `payChannel='WECHAT'` 改 `IN ('WECHAT','ALIPAY')`（只放开已有出款通道，不放开未知值） | `MerchantWithdrawFundingRetryTest` 14 例、`PlatformFundServiceTest` 24 例 |
| #18 条件更新 | `updateById(order)` 退役，改 `CabinetOrderMapper.markPaidFromPayScore`：只写 `status / pay_trade_no / paid_amount_cents`（`GREATEST` 只增不减），`WHERE status NOT IN ('PAID','REFUNDED','PARTIAL_REFUNDED','CANCELLED','DISPUTED')`，0 行重读判定（已 PAID 幂等退出、否则抛错还 nonce）；`DISPUTED` 并入终态白名单 | `PayScoreOrderNotifyTest` 18 例 |
| #25 编码与告警 | UTF-8 认不出表头时回退 GBK（两种编码都认不出记 WARN、不冒充空账单）；逐行失败 `debug`→`WARN` + 汇总计数；`AlipayPlatformBillProvider` 补 T+1 前置（对齐微信侧） | `AlipayBillCsvParserTest` 5 例 |

过程中修掉两处连带断裂：`refundRecharge_withBonus...` 的旧断言（`recharge-bonus-revoke:R010`）按新口径改 `:A1`；`ReconciliationConcurrencyTest` 两例补 `tryLockDailyRecon` 的 `lenient` stub（批次四新增的首步事务锁，未 stub 时 mock 返 `null` ⇒ 一律 409）。

全范围回归（`*Withdraw*,*Wallet*,*Settlement*,*Fee*,*Payment*,*RevenueSplit*,*Recon*,*FundBill*,*Arrear*,*MerchantFinance*,*PlatformFund*,*RefundResume*,*PayScore*,*SettlementPartialRefund*,*AlipayBill*,*Refund*`）：**843 例 0 失败 0 错误 BUILD SUCCESS**（两处断裂修复后复跑）。

## #4 跨月补结的落地（2026-12-10 执行，用户确认）

原方案三条落地，其中一条按实际表结构做了有据调整：

| 环节 | 改动 | 依据 / 验证 |
| --- | --- | --- |
| 重建窗口 | `MerchantSettlementBillService.rebuildWindowMonths(extraMonths)` = 本月 + 最近 N 个「仍有未确认账单」的账期；跨过已全确认月继续往前找，探测上限 `MAX_REBUILD_WINDOW_MONTHS = 12` | 新增 `MerchantSettlementBillMapper.existsUnconfirmedByPeriod`；窗口用例 2 例 |
| 调度接线 | `MerchantSettlementBillScheduler` 窗口读 `aicabinet.settlement-bill.rebuild-window-months`（默认 3），逐月 `rebuildMonth` 后接 `detectConfirmedBillDrift` | 原「上月 + 本月」写死逻辑已移除 |
| 迟到分账 | CONFIRMED 月**不重建**（`upsertSnapshot` 的 `WHERE status <> 'CONFIRMED'` 不变），改**只读重算对比**：笔数/毛额/商户分成/已结算任一项不一致 ⇒ `ops_exception`（`SETTLEMENT_LATE_SPLIT`、HIGH、dedup=`settle:商户:账期`） | 漂移用例 2 例（命中 + 不命中）；明细带两侧数值，注明「差额走月结调整单、勿改原行」 |

**对原方案的一处偏离（有据）**：原拟用 `split.updated_at > bill.computed_at` 做探测器，但 `order_revenue_split` **没有 `updated_at` 列**（V15 建表只有 `created_at`，V17/V34/V203 均未加）。只用 `created_at` 能覆盖「延迟插入」、却漏「`PENDING_SETTLE → MERCHANT_CREDITED` 的状态迟到变更」。改判据为「源头重算 vs 已确认账单」比对，两种迟到都覆盖，且纯函数可单测。

**收敛口径**：迟到分账只落待办、不自动建调整单——自动建单需要系统名义申请人，与「审批人 ≠ 申请人」的审批约束冲突，容易造出无人敢批的单。

验证：`MerchantSettlementBillRebuildTest` 15 例（窗口 2 + 漂移 3）+ `MerchantSettlementBillAdjustmentServiceTest` 13 例 = **28 例 0 失败**；结算域回归（`*Settlement*,*MerchantFinance*,*Wallet*,*RevenueSplit*`）**270 例 0 失败 0 错误 BUILD SUCCESS**（改前基线 269 例，多出的 1 例即本轮新增的全确认月检测用例）。

**实现期踩到的坑（已修，用例钉住）**：`detectConfirmedBillDrift` 初版复用了 `rebuildWindowMonths`，而那个窗口刻意**排除**全确认月——恰恰是检测的唯一对象，复用会让检测形同虚设。改为独立枚举最近 N+1 个月（含全确认月），并补 `detectConfirmedBillDrift_fullyConfirmedHistoryMonth_isStillChecked`。另一处首轮红是新增用例把 title/detail 参数位置写反（`contains("迟到分账")` 断言落在 detail 上），非产品缺陷。

## 外部审查的复核与 P1 修复（2026-12-10，用户确认归属后执行）

同工作区另一会话复审了本轮的 #5/#10/#18/#25 与 #4 改动，报 1 条 P1、3 条 P2 与 1 条格式问题。逐条复核结果：**P1 成立且是本轮 #5 引入的回归，已修**；P2 三条中 1 条成立（设计权衡，未改）、1 条不成立（有建表事实可证）、1 条待确认。

### P1：回补幂等被破坏 —— 成立，已修

`confirmRechargeChannelRefund` 对 `REFUND_FAILED` 没有一次性守卫（CAS `finishProcessingRefund` 只在 `REFUND_PROCESSING` 时生效），而 #5 把回补键从固定键改成 `A{attempt}`：

| 环节 | 事实 |
| --- | --- |
| 守卫缺口 | `current.status` 已是 `REFUND_FAILED` 时跳过 CAS，`targetStatus.equals(current.getStatus())` 成立 ⇒ 继续执行回补 |
| 无标记路径 | `parsed.isEmpty()`（无 `refund_context_json` 的老流水）失败分支直接调 `compensateRechargeRefundDebit`，全程不写本地标记 ⇒ 下一轮再进就再补 |
| 键变动的后果 | attempt = 「第一个没有回补记录的轮次」⇒ 第二次进入必然 A2（新键）⇒ `BalanceLedgerService.doChangeTracked` 幂等不命中 ⇒ **余额重复入账**。改前固定键靠「同键即空操作」挡住，这层保护被 #5 拿掉 |
| 可达性 | `WeChatRefundReconciler.handleRefundNotFound:195` 的扫描臂明确包含 `REFUND_FAILED`，且该分支不调 `markRechargeRefundContextDone`（只有 COMPLETED 分支调）⇒ 每日对账每轮重扫 |

**比原判断更严重的路径**：`refundRecharge` 的 `NOT_FOUND` 分支（`PaymentService:789`）先补一次（此时 `context.localStatus` 仍是 `PENDING`），随后查单器进 `confirmRechargeChannelRefund` 走 context 路径，`CHANNEL_FAILED != PENDING` ⇒ **再补一次**。即「首次退款渠道未受理」这条**常规**路径也会双重回补，不只是无 context 的老流水。

**修法**：回补键从「计数器」改为绑定触发它的那次退款操作。

| 改动 | 内容 |
| --- | --- |
| `compensateRechargeRefundDebit` | 新增 5 参重载（多 `opRef`），键 `recharge-refund-compensate:{orderId}[:{opRef}]`；赠送键共用同后缀。4 参旧签名保留并委托 `opRef=null`（等价固定键，兼容既有调用） |
| `confirmRechargeChannelRefund` | 无 context 分支传 `"op:" + current.getOperationId()`；`applyRechargeRefundCompensation` 增 `current` 入参、同后缀（兼作跨入口重复的双保险） |
| `refundRecharge` NOT_FOUND 分支 | `recordRechargeRefundOperation` 改为返回 `PaymentOperation`，回补传同一 opRef ⇒ 与查单器完全同口径 |
| `nextRechargeRefundAttempt` | 改 3 参**查扣款键**（`...:A{n}:DEBIT`）：扣款才是轮次消费的真实记录；回补键不再带 `A{n}`，继续用它推导会让每轮都返回 1、扣款键撞车 —— 那正是 #5 要修的「渠道退了钱、钱包没扣」 |

不采用「把键改回固定」：固定键会让多轮退款的第二轮回补命中首轮键 ⇒ 扣了不补。#5 的两个目标（同 op 幂等、不同 op 各自回补）由 op 绑定同时满足。

验证：`PaymentServiceTest` 新增 2 例（`compensateRechargeRefundDebit_sameOpRetried_reusesKey_andNeverDoubleCredits`、`..._differentOps_produceDifferentKeys`），既有 `debitForRechargeRefund_afterCompensate_nextRoundUsesNewKey` 的 stub 由回补键改为扣款键。定向 73 例 0 失败 0 错误（`PaymentServiceTest` 45 + `PayScoreOrderNotifyTest` 18 + `WeChatRefundReconcilerTest` 8 + `ReconciliationConcurrencyTest` 2），BUILD SUCCESS；资金域回归（`PaymentService*,*Refund*,*Recharge*,*Balance*,*Settlement*,*MerchantFinance*,*Wallet*,*RevenueSplit*,PlatformFund*`）**501 例 0 失败 0 错误 BUILD SUCCESS**。

### P2 三条

| 指控 | 复核 | 依据 |
| --- | --- | --- |
| 已确认账期漂移检测成本（每天 4 次整月重算） | **成立**，属设计权衡，本轮未改 | `detectConfirmedBillDrift` 每月 `findByOrderCreatedAtBetween` 整月拉内存重算；调度 10:30 与 14:30 各一次 ⇒ 每日 2 次，每次最多 4 个月（默认窗口 3）。实际量级 = 月分账行数 × 月数。降频或缩窗属业务取舍，需运营确认检测时效要求后再定 |
| `existsUnconfirmedByPeriod` 用 `.ne(status,"CONFIRMED")`，NULL 会被当已确认 | **不成立** | `V330__merchant_settlement_bill.sql:23` 建表即 `status VARCHAR(24) NOT NULL DEFAULT 'PENDING'`，NULL 不可能出现（V465 仅追加 CHECK，不是唯一来源）。原判断是只看了 V465 的 CHECK、未找到建表迁移 |
| 支付宝账单尾部汇总行会刷 WARN | **待确认**，非必然 | `parseCsv` 对 `line.startsWith("#")` 的行直接 `continue`，支付宝对账单合计段通常以 `#` 开头；只有「汇总段不带 # 且列数少于商户订单号列位」时才会命中 `parseDataLine` 的「列数不足」抛错并计入 failed。本机无真实账单样本，无法定论 |

### 格式问题

报告指出多处缩进被打成顶格（`PaymentService`、`MerchantSettlementBillScheduler`、`MerchantSettlementBillMapper`、`AlipayBillCsvParser`、`PayScoreOrderNotifyService`）。**确认存在**，是编辑工具误伤；仓库无 Java 格式门禁故不会红。本轮新增/改写的段落已按正常缩进写入。

## 未覆盖与限制

- 全程静态只读，**未连数据库**：涉及"线上是否已发生""数据分布""唯一索引是否实际生效"的判断仍停留在代码级。上述 5 条已用测试与官方文档定论（见上一节），但 #18 的**实际发生频率**、`V561` 唯一索引在真实历史数据上是否建得起来，仍需线上确认。
- 未做真实渠道联调（微信/支付宝沙箱），渠道侧行为以代码注释与契约为准。
- 基线 `CODE_REVIEW_2026-12` 已修项（133+）未复核回归，仅在本轮路径上顺手验证了其中 3 处（冻结自证、出款 CAS、对账主表唯一索引），仍成立。
- 资金面以外的链路（设备/库存/权限/媒体）不在本轮范围。

## 修复建议顺序

1. **先修不会引起数据迁移的判定类**（各 1–3 行）：#1 #2（渠道/单收款人额度改走联合方法）、#13（日限额 0 语义）、#8（待结算改正向枚举）——直接消除越限与口径虚高。
2. **再修资金安全分支**：#16（打款前置异常收敛为失败）、#17（续跑扫描下推 SQL）、#12（`pay_channel` 落库）、#15（线长 payout 登记）。
3. **需要设计决策的三项**，建议单独过一遍业务口径再动手：#3（`ensureDefaults` 位置 + 费率快照）、#4（跨月重建/补 SUPPLEMENT 调整单）、#7（`SUCCESS` 语义与月结口径）。
4. **对账闭环**一次性做：#6（差异写 `ops_exception`）、#23（advisory xact lock + 唯一索引）、#24（失败日落 `FAILED` 行）、#20（资金账单 fail-closed）。
5. **契约层收尾**：#29（两处 `limit 200` 补 `total`/提示，商户端调整 tab 补文案）——与小程序端已修的提示同批交付更省事。

## 修复记录（2026-12-09 23:00 – 2026-12-10 07:20）

按上面顺序落地了第 1、2、5 步，并完成第 3 步中口径明确的两项。**第 4 步（对账闭环）与 #4 跨月补结、#3 的「费率快照」未做**——两项都要改历史口径或加列/迁移，需先定业务口径。

| 批次 | 项 | 改动 | 验证 |
|---|---|---|---|
| 一 | #1 渠道日额度 | `MerchantWithdrawService.validateChannelLimits` 改调 `payoutAccountService.sumPaidAmountByChannelSince`（商户单+线长单） | 116 例全过 |
| 一 | #2 单收款人额度 | `PayoutAccountService.sumPaidAmountByAccountSince` 补线长项，商户侧改调该联合方法 | 同上 |
| 一 | #13 日限额 0 | 商户/线长两处加 `limit > 0 &&` 守卫（0 = 不限制） | 同上 |
| 一 | #8 待结算负向谓词 | `OrderRevenueSplitMapper.xml` 的 c5/c6/c8/c9 改正向枚举（待结算 = PENDING/ACCRUED/WECHAT_SUBMITTED/SUBMITTED；已结算 = MERCHANT_CREDITED） | 同上 |
| 二 | #16 前置异常逃逸 | 商户/线长 `executePayout` 的 `resolveSnapshotAccount` 包 try/catch → `finalizeFromChannel(false, …)` 失败落账，不再停在 `PAYING` | 237 例全过 |
| 二 | #17 续跑扫描饥饿 | `RefundResumeService` 把 DONE 过滤下推 SQL（`refund_context_json NOT LIKE '%"downstreamStatus":"DONE"%'`），选出真正 PENDING 的行 | 同上 |
| 二 | #12 `pay_channel` | 商户侧新增 `markPayChannel` 条件 UPDATE 补写（不动 `finalizeIfPaying` 签名）；线长 mapper 改 `set(payChannel != null, …)`，停用分支保留申请时快照 | 同上 |
| 二 | #15 线长打款不入台账 | 新 `FLOW_REF_LINE_WITHDRAW` + `recordLinePayoutQuietly`；在途口径 `pendingNetByChannel` 纳入线长（新增 `LineWithdrawRequestMapper.sumNetPendingByChannel`，可选 setter 注入不改构造器） | 同上 |
| 三 | #3 只读 GET 写默认值 | `SystemConfigService.listAll()` 移除 `ensureDefaults()` 并改 `@Transactional(readOnly = true)` | 同上 |
| 三 | #7 月结 `settled_cents` 恒 0 | `MerchantSettlementBillService.buildRows` 改用 `RevenueSplitStatuses.MERCHANT_CREDITED` / `FAILED_SETTLE` + 状态大小写归一 | 同上（用例断言同步 900/630 → 1350/180） |
| 五 | #29 截断契约 | `MerchantFinanceService` 两方法返回 `PageResult`(items,total)；`MerchantPortalController` 同步；前端 `merchant-api` 解包 `items`/`total`；页面以 `total > 已返回条数` 判截断（两 tab 共用提示，删掉原「已到 200 条上限」块） | 后端 105 例 + 前端 `vue-tsc` exit 0；重建筑包 **37 页 / 主包 977.5KB / 总 1398.2KB**；产物 `settlement-detail.wxml` 命中提示文案 |

**#3 方案 A（2026-12-10 执行，用户批准）**：迁移 `V560__revenue_split_rate_snapshot.sql` 给 `order_revenue_split` 加 `rate_bps`，用存量 `platform_cents / gross_cents` 反推回填（`gross_cents = 0` 置 0，幂等可重放）；`OrderRevenueSplit.rateBps`；`RevenueSplitService` 四条路径（生成 + 部分退款 / 改单增额 / 本地重算）改读本行快照，`null` 回落当前配置并写回。验证：7 条迁移门禁 exit 0（首轮 `check-migration-safety` 报 `TABLES`/`NOTES` 缺失，已补后通过）、`mvn compile` exit 0、`*RevenueSplit*,*Settlement*,*Wallet*,*MerchantSettlementBill*,*Commission*,*Refund*` **402 例 0 失败 BUILD SUCCESS**。

**批次四·对账闭环（2026-12-10 执行，用户批准）**：

- **#20 资金账单 fail-closed**：`WeChatFundBillService` 的 404 与「有账单却缺 `download_url`」改为抛异常（`NOT_READY_CODES` 仍当空账单）。旧口径把网关错配当「当天没有流水」⇒ 余额核对被静默跳过而任务仍记 SUCCESS。
- **#23 并发窗口**：新增 `V561__platform_bill_line_unique.sql` 唯一索引 `(recon_id, platform_trade_no)`（刻意不自动删重复行——建索引失败即可见，比迁移静默删对账证据安全）；`PaymentReconciliationMapper.lockDailyRecon` 用 `pg_advisory_xact_lock`（随事务提交/回滚释放），在 `runDaily` 进入分布式锁前先拿，堵住「锁已释放、事务未提交」窗口。
- **#24 失败留痕**：`recordFailedRun`（`REQUIRES_NEW` 独立事务）在 `runWithDailyLock` 失败时写一行 `FAILED` + 错误摘要 + 告警；当天已有行则只记审计、不动原状态（保留处置痕迹）。`FAILED` 此前写在 V493 的 CHECK 白名单里，全仓却没有任何写入点。
- **#6 差异落台账**：MISMATCH 上报 `ops_exception`（`type=RECON_MISMATCH`、`dedup=recon:date:channel`，已存在 OPEN 卡复用），detail 带两侧总额、未匹配数与 LEDGER_ONLY 数量；`OpsExceptionService` 用可选 setter 注入（未装配时行为与修复前一致）。

验证：7 条迁移门禁 exit 0；`mvn compile` exit 0；`WeChatFundBillServiceTest` + `Reconciliation*Test` + `PlatformFundBillReconcilerTest` + `FundBill*Test` **45 例 0 失败**；随后全范围回归 `*Recon*,*FundBill*,*Payment*,*RevenueSplit*,*Settlement*` **434 例 0 失败 0 错误，BUILD SUCCESS**（5 分 25 秒）。过程中修两处：`lockDailyRecon` 返回 `void` 被 MyBatis 拒（`No constructor found in void`）→ 改 `String`（照 `PaymentOperationMapper.lockChannelFeeDay:297` 先例）；两条资金账单用例的旧断言（404/缺 `download_url` ⇒ 空账单）按新口径改为断言 fail-closed。

**修复后全量回归**：资金域 `mvn -B -o -pl services/trade-service -am test -Dtest='*Withdraw*,*Wallet*,*Settlement*,*Fee*,*Payment*,*RevenueSplit*,*Recon*,*FundBill*,*Arrear*,*MerchantFinance*,*PlatformFund*,*RefundResume*'` → **714 例 0 失败 0 错误，BUILD SUCCESS**（修前同口径 670 例通过；本次扩了 `*MerchantFinance*`/`*PlatformFund*`/`*RefundResume*` 三组）。

**过程中踩到的契约断裂（已修，留作教训）**：给 `finalizeIfPaying` 加参数导致 5 处打款测试桩失效 → 改为新增 `markPayChannel` 旁路；3 参 `recordPayout` 内部委托 4 参导致 `verify` 失败 → 恢复原实现体。结论：**资金链路优先「新增旁路方法」，不改既有签名**。

**仍未做**：仅 **#4 跨月补结**（策略待定：补记的分账行并入次月还是回补原月）。第 4 步对账闭环 4 项已于 2026-12-10 完成并回归通过（见上）。