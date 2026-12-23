---
name: money-state-change-discipline
description: >-
  改动资金/钱包/余额冻结、退款/分账/提现/结算、库存扣减与回补、订单/会话/审批状态机、
  事务边界、幂等键、CAS 或金额单位时触发；也用于排查 rollback-only 毒化、同族入口漏改、
  二轮重入/历史态假绿、库存与补货一致性缺陷，以及提交前选择回归测试与门禁。
---

# 资金与状态机改动纪律（AI Cabinet）
唯一源：`.dsh-src/skills/money-state-change-discipline/SKILL.md`（DSH 专有 Skill，由 `node scripts/sync-dsh-skills.mjs` 同步到 `.dsh/skills/`，请勿直接改生成物）。

> 全局强制，写业务代码与修缺陷全程适用。依据：`.cursor/rules/money-state-change-discipline.mdc` 六条纪律、
> `.cursor/rules/test-and-commit-standards.mdc`、`docs/PROJECT_KNOWLEDGE.md` §4/§6、`docs/engineering/lessons-learned.md`。
> 铁律：不明白的业务语义先停下问用户，禁止猜着写。

## 1. 触发场景

- 改资金守卫/扣款/退款/分账/提现/结算/钱包/冻结/预算/优惠券核销/积分；改金额字段、单位、换算、比例分摊。
- 改订单、会话、支付、退款、审批、库存、补货、盘点、出库、调拨的状态迁移或终态收口。
- 改共享原语（`WalletEngine`、`OrderPaymentService`、`CommissionBaseCalc`、`CouponService`、`OpsExceptionService`、`InventoryLotService` 等）的约束、副作用或返回值。
- 改事务边界、`@Transactional` 传播、afterCommit、幂等键、唯一索引、CAS/行锁、并发定时任务。
- 修“单测全绿但线上/二轮/真库仍错”的资金或状态缺陷。

## 2. 开工前必查（逐项给结论与证据，不凭记忆）

### 2.1 同族入口横向对齐（禁止单点打补丁）

修改资金守卫、状态迁移、毛额冻结、数据范围（`MerchantScopeService`）、幂等凭据、失败留痕前，先 `grep` 同域**全部镜像入口**并逐条核对：

- [ ] 手动入口 vs 定时/自动入口（手动关单 vs 超时自动关单；手动出账 vs 月批出账）。
- [ ] 同步通道 vs 异步回调/定时查单（同步退款 vs 对账确认；关门主结算 vs 支付分回调）。
- [ ] 首轮 vs 二轮续跑/重放（首笔部分退 vs 二次部分退；首次 `insert` vs 次日 `update`）。
- [ ] 同服务全套方法（列表/结清/配置加了设备范围，批量出账/导出/详情是否漏加）。
- [ ] 同一动作的旁路入口（后台通用数据管理、旧直连落账入口、审批通过后的落账原语）。

### 2.2 改共享原语：反查全量调用方 + 下游不变量

- [ ] `grep` 所有调用方与同链下游；把“旧不变量”和“新不变量”逐条对读。
- [ ] 放开上游守卫（如允许 `balance < frozen` 挂负扣费）必须同步检查下游消费/收尾（如 `consumeFrozenSplit`）是否仍以旧不变量阻断真实已出款交易。
- [ ] 改支付层落账时点（如提前累加 `refundedCents`）必须核对下游重试/早退公式是否变成恒真短路。
- [ ] 同一口径禁止在兄弟路径各算一遍：收敛成单源原语（如 `remainingChargeCents`、`PaymentOperationTypes`），再 grep 旧副本。

### 2.3 事务边界（防 `rollback-only` 毒化）

- [ ] 严禁在 `@Transactional` 方法内用 `try/catch` 降级时直接调用默认 `Propagation.REQUIRED` 的 `@Transactional` Bean：内层抛 `RuntimeException` 会在进入 `catch` 前把共享物理事务标 `rollback-only`，提交时炸 `UnexpectedRollbackException`，主资金落库与 `catch` 留痕一起回滚。
- [ ] 二选一：挪到主事务提交之后（afterCommit）执行；或被调方法显式 `Propagation.REQUIRES_NEW`，并确认不与外层已持行锁互等。
- [ ] 编程式 `TransactionTemplate` 同样会标 `rollback-only`；`noRollbackFor` 对参与事务的回调不生效。业务信号须在事务边界内被收下，出锁/出事务后再抛。
- [ ] 纯只读元数据查询（如查 `device_info.merchant_id`）禁止调用 `*ForUpdate*` 加排他行锁。
- [ ] 事务方法经代理调用才生效：同类自调用（裸调 `finalizeFromChannel`）会绕过事务；用 `self.` 或拆 Bean。
- [ ] 回归断言：同一 `PlatformTransactionManager` 上 `commit` 被调用、`rollback` 从未被调用；不能只断言“抛了异常”。

### 2.4 幂等键、CAS 与并发

- [ ] 幂等键只由不变业务要素构成（单号+金额+类型/行集指纹）；禁随机尾缀、禁含 `reason` 等可变字段；渠道 `outRefundNo`/`outReturnNo`/`outRequestNo` 等稳定协议键不得改用随机/时间源。
- [ ] 一动作多副作用（退款→积分扣回/通知/分账）时，键由**发起方单一来源透传**，下游不得自己另拼同义键（否则同单同额两笔按行退只扣第一笔）。
- [ ] 算最坏键长 vs 数据库列宽（`VARCHAR(n)`）；不够优先放宽列，禁止截断（截断会把两笔又压回同一键）。
- [ ] 并发幂等用唯一索引 + `INSERT ... ON CONFLICT ... DO NOTHING`；0 行时同事务查回赢家并校验。禁止 `catch (DuplicateKeyException)` 后再查——PG 事务已中止（25P02）。
- [ ] 终态推进必须 CAS：`UPDATE ... WHERE status=<快照态>`，0 行即放弃并重读；禁止裸 `updateById` 全字段覆盖终态。快照级早退挡不住读后写（TOCTOU），迟到回调可把 `CANCELLED` 覆盖回 `PAID`。
- [ ] 行锁 + 锁内重读 + CAS + 唯一索引/幂等键按场景组合；锁内复核库存行仍在售、状态未变。

### 2.5 多轮历史、累计/增量、时区

- [ ] 读“已完成”显式按状态过滤（`SUCCEEDED`），不得把历史 `FAILED` 计入已完成。
- [ ] 结案按业务守恒量（如 `无在途 && ΣSUCCEEDED >= amountCents`），禁用会被历史 `FAILED` 永久卡死的 `allMatch(SUCCEEDED)`；终态只 CAS `PROCESSING → SUCCEEDED`，保留历史 `FAILED` 留痕。
- [ ] 累计值入参 → `update` 覆写而非 `+=`；归一化后的枚举/字符串（`trim().toUpperCase()`）直接落库，不丢弃后存原始入参。
- [ ] 幂等凭据先于一切早退落账：扣回/回滚/冲正须在 `amount<=0`、`actual<=0`、余额不足等所有早退 `return` 之前落 0 值流水作凭据。
- [ ] 释放/回滚金额取真值（原核销折扣/原占用额），禁硬编码 `0` 使 `Math.min(reserved, 0)` 恒为无操作。
- [ ] 账期/日期边界显式传 `ScheduleZones.ZONE`；禁裸 `LocalDate.now(clock)`/`YearMonth.now()`；未结束的当月不得提前锁账。

### 2.6 状态机收口与关单

- [ ] 禁止只加字段/setter/注释而漏调用点；看门狗/登记态多阶段（`OPEN → CLOSE → DOING`）跃迁时成对注销旧阶段，防旧定时器提前误杀或终态重复触发。
- [ ] 关单/取消入口先守卫已发生资金事实（净实收 > 0、在途 `CHARGE_PENDING`），通过后对称释放该单占用的全部资源：库存、预授权、已核销优惠券与活动预算。
- [ ] 库存/补货类：可售库存只允许来自采购/调拨入库、原单退款回库、经审批的盘盈凭据；原语层对绕过入口 fail-closed；退款回库按原扣减批次与“原扣减 − 已回库”余量还原，不向新批次凭空加货。

### 2.7 金额单位（分）

- [ ] DB 列、Java/DTO 字段、HTTP JSON 一律**分**（整数、字段名带 `Cents`）；展示走各端唯一函数：admin `yuanText/yuanTextZero/yuanTextNone`，双小程序 `fmtMoney`/`centsToYuanDigits`；表单元 → `yuanToCents` 转分。
- [ ] 仅两处“元”例外：会员域 `member.total_spent` 等 `DECIMAL(12,2)` 元；平台资金 `platform.fund.plan.buffer_yuan`、`platform.fund.recon.tolerance_yuan`。不得“顺手对齐”。
- [ ] 金额运算用整数（`long`/`BigInteger` 交叉相乘 + 半入，如 `prorateCents`），禁 double 算钱；库存数量增加用 `Math.addExact`，溢出转 400。

## 3. 必须回归的测试与门禁（脚本名已对照 `package.json`）

| 改动面 | 定向回归（至少） | 相关门禁（`pnpm` 脚本，均已定义） |
|---|---|---|
| 支付/退款/分账/提现/钱包 | `OrderPaymentIdempotencyTest`、`OrderPaymentChargeInvariantTest`、`SettlementPartialRefundTest`、`MerchantWithdrawFundingRetryTest`、`BalanceLedgerServiceTest` | `check:status-cas`、`check:status-write-cas`、`check:tx-boundary-channel-call`、`check:charge-trace-after-commit`、`check:charge-idem-session-scoped`、`check:ledger-immutability`、`check:ledger-status-liveness`、`check:settlement-split`、`check:balance-hold-types`、`check:preauth-zero-semantics`、`check:settle-charge-failure-downgrade` |
| 库存/补货/盘点/出库 | `ReplenishmentDoorCabinetCompleteTest`、`ReplenishmentSubmitLinesQuantityGateTest`、`ReplenishmentServiceSuggestTaskTest`、`MerchantSelfReplenishTest`、`InventoryAdjustmentServiceTest` | `check:inventory-sku-ledger`、`check:outbound-remainder-ledger`、`check:stocktake-chain`、`check:warehouse-movement-dict`、`check:replenishment-checkin-contract` |
| 幂等/键形/并发 | `WalletRefIdempotencySqlIT`、`PlatformFundPayoutIdempotencySqlIT`、`SupplierFundingSafetySqlIT`、`SettlementComboMatrixE2ETest` | `check:idempotency-key-shape`、`check:channel-id-stability`、`check:concurrency-declaration`、`check:p0-invariants` |
| 金额单位/展示 | 前端金额相关单测 | `check:yuan-to-cents`、`check:no-inline-money-math`、`check:money-yuan-prefix`、`check:money-column-registration` |
| 留痕/审计 | 对应服务单测 + 真库 IT | `check:ledger-evidence`、`check:write-action-attribution`、`check:tx-remote-call`、`check:readonly-tx-write-call` |

- [ ] **后端全量**：`mvn verify -DskipITs -pl services/trade-service -am`（CI build 作业同参；改共享判据/构造器后必须跑，不能只跑相邻子集）。
- [ ] **真库 IT**：`*SqlIT` 需 Docker，CI integration job 跑 `mvn -B verify -pl services/device-service,services/trade-service,services/jiangyi-gateway -am`；列宽、唯一索引、事务回滚、并发抢占只有真库能证。
- [ ] **全量门禁**：`pnpm check:audit-gates`（本机跑不动聚合链时用 `pnpm check:audit-gates:local` 或 `node scripts/run-audit-gates.mjs`）。
- [ ] **推前预检**：`node scripts/pre-push-ci-preflight.mjs`（或 `pnpm preflight`）。⚠️ 预检**不跑** `mvn` 与 e2e；“preflight 绿”≠“构建绿”（lessons #436）。
- [ ] 前端涉及：`pnpm --filter @aicabinet/admin-vue test`、`pnpm test:mp`；共享包改动：`pnpm check:shared`。

## 4. 二轮反假绿方法（资金/状态缺陷必做）

1. **测第二轮与历史态**：不能只测首笔（`PAID` 首退、首次 `insert`）。补：`PARTIAL_REFUNDED` 二次退、含 `FAILED` 切片续退再失败、已有台账行二次 `updateById`、历史 `FAILED` 不得计入完成。
2. **从真实外层入口测**：不反射内部子方法、不手传“已过滤”的假参数绕过外层编排；至少一条从 Controller/Service 公开入口走完整链路。
3. **钉失败/边界分支**：收尾路径钉 `CAS == 0`；归一化字段传小写含空白并串后续精确比对；异常/降级分支断言主资金仍提交、留痕仍存在。
4. **钉关系而非“调用过”**：同单同额两笔不同行集 → 断言两个不同幂等键各被调一次；只断言 `verify(called)` 会漏掉“两键相等”这一维。
5. **反向对照证明测试有牙**：并发/锁/幂等类 IT 先撤掉防护（或退回缺陷形态）跑一次必须红，再还原并 `md5`/`cmp` 证明源文件逐字节还原、残留为 0（lessons #396）。
6. **真库 IT 自播主体**：不依赖演示种子；用 `ON CONFLICT DO NOTHING` 自建 device/sku/warehouse/user；断言“恰 1 成功 + 恰 1 个 409”这类与分布有关的结论。
7. **共享夹具必须还原**：用例对共享夹具的写放 `@AfterEach`；幂等 helper 记下“本次是否真插过”，只撤自己插的行；清缓存（lessons #353）。
8. **假绿信号（任一命中即重做）**：只跑定向/相邻子集；只测首笔；只断言调用过；mock 掉客户端导致字段名自造；测试夹具与生产同错；注释里的锚点/正则；把 `preflight` 绿当 `mvn` 绿；只看自报 `[x]`。

## 5. 交付前自检清单

- [ ] 六条纪律逐条有结论（不是“应该没问题”）：同族入口清单、共享原语调用方清单、事务边界、幂等键与最坏键长、状态机 CAS/收口、时区与金额单位。
- [ ] 新增/修改的回归用例覆盖：二轮/历史态、真实入口、失败分支、键关系；必要的真库 IT 与反向对照已做。
- [ ] 对应模块全量单测 + `pnpm check:audit-gates` + `node scripts/pre-push-ci-preflight.mjs` 已跑；`mvn` 类改动另跑构建命令。
- [ ] 未把失败洗成成功：管道后不取 `tail` 的退出码；后台任务读日志里的 `BUILD SUCCESS/FAILURE`；不把 `exit=null`/EBUSY 当业务失败或成功。
- [ ] 关键节点 INFO 带 `traceId/deviceId/orderId`，异常 ERROR 带完整堆栈；提交遵循 Conventional Commits。

## 6. 三个真实案例（短）

- **2026-12-23 库存/补货 P0 收口**：`completeTask` 对 `outboundId=null` 直接返回却仍给柜机加库存，无采购/无出库单也能上架售卖（生产 3 个已完任务）。单点补 `completeTask` 不够：同族入口 `selfInitiateTask`/`createTaskFromSuggestion`/`createTaskFromPullOff`/`doSubmitTaskLines`/`upsertInventory` 全部要求出库来源；`InventoryLotService.stocktakeAdjust` 对正差额 fail-closed；新增 `inventory_adjustment`（V589）与 `warehouse_inbound_adjustment`（V590）审批（maker-checker、`no_self_approval`、`payload_hash` 部分唯一索引 + `ON CONFLICT DO NOTHING` 防双单）；退款回库改按原扣减批次余量还原；`AdminDataManageService` 写保护表补登记。回归：`MerchantSelfReplenishTest`、`ReplenishmentServiceSuggestTaskTest`、`ReplenishmentDoorCabinetCompleteTest`、`ReplenishmentSubmitLinesQuantityGateTest`。
- **`rollback-only` 第三例（lessons #383）**：`BalanceLedgerService.change` 用编程式 `TransactionTemplate`，账本抛 412 `ResponseStatusException`；`chargeOrder` 只声明 `noRollbackFor = BalanceInsufficientException`，跨代理边界仍标脏 ⇒ 争议 CONFIRM 给欠款用户生成订单必 500、整链回滚。修法：业务信号在事务边界内收下，出锁出事务后再抛；判据=同一 `PlatformTransactionManager` 上 `commit` 被调、`rollback` 从未被调（`BalanceLedgerServiceTest` 两例）。
- **二轮键漂移（lessons #435/#436）**：积分扣回由 `OrderPaymentService` 自拼 `REFUND:<orderId>:<cents>`，抹平了 payment 层“行集指纹”维度 ⇒ 同单同额两笔按行退只扣第一笔；改成透传 `prep.idemKey()` 后键长超 `member_points_log.source_id VARCHAR(64)`，定向单测与 preflight 全绿，真库 `SettlementComboMatrixE2ETest` 报 22001。修法：键单源透传 + 最坏长度核列宽（放宽列、不截断）+ 真库 E2E 钉住。
