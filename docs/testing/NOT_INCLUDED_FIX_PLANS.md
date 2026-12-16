# 未纳入项修复方案（N-001 / N-002 / N-003）

> 对应测试计划 `docs/testing/PRE_PRODUCTION_TEST_PLAN_2026-12.md` §21。
> 三项都**不是从零开发**：先给核实结论，再给真实缺口与方案。所有方案在写代码前必须走
> `competitor-benchmark-before-code`（结论写入 `docs/COMPETITOR_BENCHMARK.md`，新表迁移头带
> `-- COMPETITOR_REF: CB-xxx` / `MIGRATION_KIND` / `LOCK_RISK` / `TABLES`）与
> `money-state-change-discipline`（同族入口对齐 / 共享原语反查 / 防 rollback-only / 二轮反假绿测试）。

## 0. 核实纠正（先看这段，避免重复开发）

| 评审假设 | 实际代码 | 结论 |
|---|---|---|
| N-001「只有预警，没有自动停售」 | `InventoryLotService.scanExpiryAlerts()` L670-737：过期→`BLOCKED`、临期→`NEAR_EXPIRY`，并幂等建 OPEN 下架任务；可售口径只认 `ON_SALE/NEAR_EXPIRY` | **自动停售已实现**；2026-12-15 已按 A 方案补自动报废过账 + 闭环告警（默认停用） |
| N-003「需要新建单笔挂账台账表」 | `ops_exception` + `OpsExceptionService`（report/hasOpen/list/claim/resolve/archive）已接入 `RefundRetryScheduler.alertStaleInitiated()`（type `REFUND_INITIATED_UNRESOLVED`，HIGH，dedup=operation_id） | **台账已存在**，缺的是失败路径覆盖与对账关联 |
| N-002「券成本归属完全没有」 | 订单侧已有 `couponId` / `couponDiscountCents`；分账基数单源 `CommissionBaseCalc.netCents` | 缺的是**承担方字段 + 快照 + 分账重算** |

---

## N-001 效期自动停售 / 报废

### 已实现（不要重做）

- 过期扫描：`InventoryLotService.scanExpiryAlerts()`（L670-737）
  - 过期 → `lotRepository.updateStatusAndSlotById(lotId, BLOCKED, null)`（**专用 UPDATE，不碰 quantity**，防与并发扣减竞争）
  - 临期 → `NEAR_EXPIRY`
  - 两者都 `createPullOffTaskIfAbsent`（唯一索引 `uk_pull_off_task_lot_open` 保证同批次只有一条 OPEN）
- 可售口径：`ON_SALE / NEAR_EXPIRY`（`DeviceSkuInventoryMapper` / `DeviceSkuLotMapper` / `DataConsistencyService.LOT_ON_SALE_STATUSES`）⇒ `BLOCKED` 即不可售
- 提前禁售：`sku_catalog.block_sale_days_before_expiry`（`InventoryLotService` L898 起用于可售判定）
- 下架闭环：`ReplenishmentService.createTaskFromPullOff`（运营从 OPEN 下架任务建补货/下架任务）
- 报废过账能力：`InventoryOpsService.writeOff(operatorId, request)`，reason ∈ `EXPIRED / DAMAGED / THEFT / OTHER`，落 `inventory_write_off`（含 V311 责任字段、`bin_id`）
- 调度入口：`@XxlJob("expiryAlertJob")` → `runKey("expiry-alert")`，受 `scheduled_task.enabled` 控制

### 真实缺口

1. **过期批次不自动报废过账**：扫描只置 `BLOCKED` + 建下架任务，报废要人工 `writeOff`；下架与报废未强关联 ⇒ 可能长期挂账（柜内已不可售、账面仍在）。
2. **OPEN 下架任务无超时告警**（`countOpenPullOffTasks()` 已有计数，可直接挂告警）。
3. **无批次账本的 SKU 效期不受控**：可售回落 `device_sku_inventory.quantity`，过期风险不可见。
4. BLOCKED 后三端（消费端 / 商户端 / 后台）展示与库存口径需回归。

### 方案

- **A（推荐）**：新增 `expiryAutoWriteOffJob`（**默认停用**，登记进 §12.8 开关台账），对「已过期 + `BLOCKED` + `quantity > 0` + 下架任务已 RESOLVED 或超 N 天」的批次自动生成 `inventory_write_off`（reason=`EXPIRED`）+ `inventory_movement`，幂等键 `EXPIRY_WRITEOFF:<lotId>`；与人工 `writeOff` 共用同一原语，不另起写入路径。
- **B（最小改动）**：不自动报废，只加「过期未报废超 N 天」告警 + 运营待办。
- 配套：OPEN 下架任务超时告警接 `OpsAlertDispatcher` / `ops_exception`；无批次 SKU 先做效期提示告警（不自动停售）。

### 验收判据

- 过期批次：`status=BLOCKED`、消费端不可售、三端一致。
- 自动报废后：`device_sku_lot.quantity=0`、`device_sku_inventory.quantity` 同步减少、`inventory_write_off` 与 `inventory_movement` 各一条。
- 幂等：重复执行不重复报废；并发扣减不被覆盖（沿用专用 UPDATE）。
- 测试：新增 `InventoryLotExpiryAutoWriteOffTest`（幂等 / 并发 / 数量方向）+ 负向夹具（重复 job 不双报废）。

### 落地记录（2026-12-15，方案 A）

- **调度入口**：`ExpiryAutoWriteOffScheduler`（task key `expiry-auto-writeoff`，Spring 常驻，每小时一轮，`@Scheduled` 默认延迟 2 分钟首跑）；已登记 `ScheduledTaskRegistry`、`ScheduledTaskStaleMonitor.SPRING_RESIDENT_TASK_KEYS`、`ScheduleZones.MAX_SILENCE_BY_TASK`（3 小时）。
- **默认停用**：V575 种子行 `scheduled_task.enabled = FALSE`（同 `refund-retry` / V376 / DC-29 口径，含零残留 fail-loud 断言）；运营台「定时任务」可一键启停或立即执行。已登记测试计划 §12.8 开关台账。
- **候选查询**：`DeviceSkuLotMapper.selectExpiredBlockedForAutoWriteOff`（XML）：`UPPER(status)='BLOCKED'` + `quantity > 0` + `expiry_date < today(Asia/Shanghai)`，且该批次不存在「OPEN 且 `created_at > openCutoff`」的下架任务（即下架任务已 RESOLVED，或 OPEN 已超 `aicabinet.expiry.auto-writeoff.open-pull-off-days` 默认 7 天）；键集游标 `(expiry_date, lot_id)` 连续追平。
- **自动报废原语**：`InventoryOpsService.autoWriteOffExpiredLot(lotId, today, idempotencyKey)`：设备锁内复核批次仍满足条件 → 检查 `inventory_movement.ref_type='WRITE_OFF' AND ref_id='EXPIRY_WRITEOFF:<lotId>'` 幂等 → 复用 `InventoryLotService.writeOffLots`（按 `(device,sku,batch)` 唯一行原子扣减 + WRITE_OFF 流水 + 汇总同步）→ 写 `inventory_write_off`（`reason=EXPIRED`、`reason_category=EXPIRED`、`cost_cents=unitCost×qty`、`operator_id=NULL`，责任字段走同一 `applyV311LiabilityFields`）。不另起扣减/流水/写单路径。
- **配套告警（落 `ops_exception`）**：
  - `PULL_OFF_TASK_OVERDUE`（MEDIUM，dedup `task:<taskId>`）：OPEN 下架任务超时未处理，detail 带 task/device/sku/batch/lot/qty/reason/createdAt；
  - `EXPIRY_UNTRACKED_SKU`（LOW，GLOBAL 聚合）：有货 + 配了保质期但该柜该 SKU 无批次账本；仅提示**不自动停售**，归零自动 `resolveSystem` 结案。
  - 两者已同步 `SysDictBootstrap` + `clients/merchant-mp/src/utils/todo-list.test.ts` 快照；`report` 失败只 warn，不打断已完成报废。
- **测试与门禁**：新增 `InventoryOpsExpiryAutoWriteOffTest`（5 例）、`ExpiryAutoWriteOffServiceTest`（6 例）、`ExpiryAutoWriteOffSchedulerTest`（4 例）；与原 `InventoryOpsConcurrencyTest` / `InventoryLotExpiryScanR18Test` 共 25 例通过。`check-scheduled-task-seed/trybegin/watched`、`check-xxl-job-wiring`、`check-exception-type-dict`、`check-todo-type-coverage`、`check-migration-safety`、`check-competitor-benchmark`、`check-mybatis-null-clear`、`check-line-endings`、`check-bare-localdate`、`check-mapper-tz-timezone` 均 PASS；merchant-mp todo-list 快照 34 例通过。
- **未做**：不改过期停售/可售口径；无批次 SKU 不自动停售；部署后需实测启用一轮再纳入 v1.1 B21。

---

## N-002 券成本归属

### 落地状态（2026-12-15，按 A 案已实现，待部署实测）

**产品口径（2026-12-15 用户拍板，覆盖上文「决策点」与建议方案）**：

1. 平台券**只投自营柜机**，通过既有券/活动范围（选商户/柜机）控制；**不加**「仅自营」配置校验字段。
2. 自营柜机用券后，分账/月结继续按**券后实付**（例：100−10=90），现有 `CommissionBaseCalc` /
   `RevenueSplitService` / 钱包 / 微信分账 / 月结**完全不动**；平台把 10 元记作「平台券成本/营销费用」。
3. 非自营券/活动由商户自行承担（现有券后结算即如此），不补商户、不改抽佣、不改月结口径。
4. 历史订单保持现行为，**不回溯补录**台账。
5. 落地方式：落**平台券成本台账**（表 + 写入点 + 报表接口），不做承担方字段与分账重算。

**已实现**：

- 迁移 `V576__platform_coupon_cost_ledger.sql`：新表 `platform_coupon_cost_ledger`，一行一单
  （`uk_platform_coupon_cost_order(order_id)`），字段：订单/券实例/券定义/活动/柜机/商户/合作模式快照 +
  `cost_type=PLATFORM_COUPON` + `original_cost_cents` / `current_cost_cents` / `refunded_cost_cents` +
  `occurred_at`（取订单成交时点 `created_at`，按 Asia/Shanghai 归日）。表名以 `_ledger` 结尾，自动落入
  `AdminDataManageService` 删除/写保护。
- 实体/Mapper：`PlatformCouponCostLedger`、`PlatformCouponCostLedgerMapper`（`insertIgnore` 走
  `ON CONFLICT (order_id) DO NOTHING` 幂等；`updateCost` 按订单单行同步；聚合查询按活动×券定义）。
- 服务 `PlatformCouponCostLedgerService`：
  - `recordOnCollected(order)`：仅「已实收（`OrderCollectionGate.collected`）+ 有 couponId 且抵扣>0 +
    柜机 `coop_mode=SELF`」入账；入账时快照 `coupon_def_id/activity_id/device_id/merchant_id`。
  - `syncCostForOrder(order)`：按订单当前 `coupon_discount_cents` 同步 `current_cost_cents`，
    `refunded_cost_cents = max(original − current, 0)`；无台账行（历史单/非自营/无券）跳过。
  - `summary(from,to)`：按活动×券定义汇总订单数/原始成本/当前成本/已冲回成本；`ledger(from,to,page,size)` 明细分页。
- 写入接线：
  - 实收确认点（4 个）落 `recordOnCollected`：`SettlementOrderFinalizeService.finalizePaidSettlement`、
    `PayScoreOrderNotifyService.handlePaid`、`UnpaidOrderService.closeNetCovered`、`UnpaidOrderService.finalizeCollected`
    （支付分/欠款结算时 PENDING 被 `OrderCollectionGate` 跳过，到账/补缴成功才记）。
  - 成本同步点（3 个）落 `syncCostForOrder`：`SettlementPartialRefundService.preparePartialRefund`（部分退/退完所有行）、
    `SettlementWaiveRefundService.finalizeWaiveRefund`（全额退）、
    `SettlementConfirmDisputeService.finalizeConfirmDispute`（争议改单重算券抵扣）。
- 接口（复用 `ops:marketing-roi:view`，GET 只读）：
  - `GET /api/v2/ops/admin/growth/marketing-roi/coupon-cost/summary?from=&to=`
  - `GET /api/v2/ops/admin/growth/marketing-roi/coupon-cost/ledger?from=&to=&page=&size=`
- 未改：`CommissionBaseCalc` / `RevenueSplitService` / 钱包 / 微信分账 / 月结；
  历史订单无回填；未加「仅自营」配置校验（范围复用既有 `scope_type`/`device_scope`）。
- 后续（2026-12-16 CB-106）：`coupon_definition` 仅新增可空列 `scope_manager_ids BIGINT[]` 以支持
  「按线长」投放范围，`promotion_activity` 复用 `rule_config.lineManagerIds`；台账成本归属、分账与月结口径不变。

**验证**：单测 `PlatformCouponCostLedgerServiceTest`（自营入账/非自营跳过/无券跳过/PENDING 跳过/幂等入账方法/
部分退同步/全额退归零/无台账行跳过/不变不更新/汇总聚合/分页富化/非法日期区间 11 例）；定向 Maven 测试通过（含受影响结算/退款/支付分/补缴 13 个测试类共 104 例全绿）。

---

## N-002 券成本归属（原始评审记录，保留历史）

### 现状

- `CouponDefinition` **无承担方字段**（仅 denomination / minSpend / discountPercent / validityDays / maxIssueCount / issuedCount / scopeType / scopeMerchantId / scopeDeviceIds / status）。
- 订单侧已有 `couponId`、`couponDiscountCents`（另有 `activityDiscountCents` / `memberDiscountCents` / `grossAmountCents` / `originalAmountCents`）。
- 分账基数单源 `CommissionBaseCalc.netCents`（冻结毛额 `paidAmountCents` − `refundedCents`）；`RevenueSplitService` 的记录 / 重算 / 部分退 / 全额退 / 月结调整 / 分账回退腿全部走它。
- ⇒ **当前等价于：券成本由商户承担，且平台按净额少抽佣**。

### 决策点（必须先拍板，未拍板不写代码）

1. 平台券 / 商户券 / 共同承担（比例）？
2. 平台承担时是「平台补商户」还是「平台少抽佣」？是否改变微信分账金额与月结口径？
3. 历史订单是否保持现行为（默认商户承担）？

### 方案

- 数据：
  - `coupon_definition.cost_bearer VARCHAR(16) NOT NULL DEFAULT 'MERCHANT'`（回填历史 = 现行为，**零行为变化**）
  - `cabinet_order.coupon_bearer VARCHAR(16)`（下单快照，防止后续改券影响历史单）
  - 可选 `coupon_bearer_ratio_bps INT`（共同承担）
- 计算：新增共享原语 `CouponCostCalc`，在 `RevenueSplitService` **所有入口**统一调用；平台承担部分同步影响：钱包入账/冲正（`creditIfAbsent` / `debitIfAbsentGuarded` / `reverseCreditAllowNegativeIfPresent`）、`settlementBillAdjustmentService.recordOrderChange`、分账回退腿 `returnLegService`、月结调整单。
- 纪律：这是资金面改动，必须满足同族入口对齐、共享原语反查（`CommissionBaseCalc` 不动，新增原语被全部入口引用）、异常不得穿 `@Transactional` 代理边界（防 rollback-only）、二轮反假绿测试（存量恰为 0 时恒绿）。

### 验收判据

- 三种 bearer 各造一单：订单金额不变；分账 / 钱包 / 月结 / 退款冲正按 bearer 正确。
- 改券定义后历史单金额与分账不变（快照生效）。
- 退款后成本按比例回退；并发与重试不双记。
- 对账恒等式仍成立（`gross − member − activity − coupon = total` 以实体列名为准，DB 列名以迁移为准）。

---

## N-003 单笔退款挂账台账

### 落地状态（2026-12-15，按 A 方案已实现，待部署实测）

- 新增 `RefundFailedManualReport`（trade-service）：统一构造 type=`REFUND_FAILED_MANUAL`（20 字符）、severity=HIGH、refs=`(deviceId=null, sessionId=null, orderId, userId)`、dedupScope=`operationId`、title=`渠道退款失败待人工处置`、detail 含 `opId / orderId / channel / amountCents / outRefundNo / 渠道状态 / 原因` + `payment_reconciliation recon_date=<Asia/Shanghai 今日> channel=<channel>` 对账指引 + `claim → resolve` 处置路径。
- 只在 `REFUND_FAILED` 写库成功的那一拍调用一次（重复任务不重复报、resolve 后不复活）：
  - `OrderPaymentService.markRefundFailed`：`failIfInitiated` 返回 >0；
  - `OrderPaymentService.finalizeLiveOrderRefund`：`PROCESSING` 行 `finishProcessingRefund(..., "REFUND_FAILED")` 返回 >0；
  - `OrderPaymentService.recordRefundFailed`：新建 `:ABNORMAL` 痕迹行时；
  - `WeChatRefundReconciler`：`REFUND_PROCESSING` + ABNORMAL/CLOSED 且 `finishProcessingRefund` 返回 >0；`handleRefundNotFound` 同条件。
- 字典：`SysDictBootstrap.exception_type` 加 `REFUND_FAILED_MANUAL`；merchant-mp `todo-list.test.ts` 的 `DICT_TYPES` 快照同步（`check:exception-type-dict` / `check:todo-type-coverage` 通过）。
- 单测：`OrderPaymentRefundRetryTraceTest`、`WeChatRefundReconcilerTest` 各新增挂账/幂等/未得手不报用例（29 例全绿）。
- 未改：无迁移、无新表、无资金口径变更（CB-053 的「耗尽只置 REFUND_FAILED、不自动冲账」不变）。

### 已实现（不要新建表）

- 单笔痕迹：`payment_operation`（`operation_type` / `status` / `idempotency_key` 唯一 / `gateway_trade_no` / `reason`；V52 加 `user_id` / `balance_before_cents` / `balance_after_cents`）。
- 挂账台账：`ops_exception`（`exception_type VARCHAR(32)` / `severity` / `status` / `order_id` / `user_id` / `dedup_key` 唯一(OPEN/PROCESSING) / `assignee` / `resolution`）+ `OpsExceptionService`（`report` / `hasOpen` / `list` / `claim` / `resolve` / `archive`）。
- 已接入：`RefundRetryScheduler.alertStaleInitiated()` 每分钟（`refund-query`）对「`REFUND_INITIATED` 超 30 分钟无终态」报 `REFUND_INITIATED_UNRESOLVED`（HIGH，dedup=operation_id，按 operation_id 轮转分页防饿死）；`OrderPaymentService.markRefundFailed` 置 `REFUND_FAILED` + HIGH 告警转人工。
- 策略：`refund-retry` 默认停用（DC-29 / V376）⇒ 不自动重发、不自动转人工，只告警。

### 真实缺口

1. 「渠道明确失败（`REFUND_FAILED`）」是否同样落 `ops_exception`（当前只在 INITIATED 超时路径报）。
2. 挂账与日×渠道对账（`payment_reconciliation.diff_cents`，`UNIQUE(recon_date, channel)`）无关联指引。
3. 新增异常类型必须先校验长度 ≤ 32（已有教训：超长会让整条任务失败且无告警）。
4. `refund-retry` 默认停用是策略选择，需在 §12.8 开关台账登记「谁有权开、开后怎么验证」。

### 方案

- **A（推荐，不新建表）**：复用 `ops_exception` 作为单笔挂账台账
  - 补 `REFUND_FAILED` 路径 report，type `REFUND_FAILED_MANUAL`（21 字符 ≤ 32）
  - detail 带 opId / orderId / channel / amount / 渠道返回码 + 当日 `payment_reconciliation` 的 `recon_date` / `channel` 指引
  - 运营在异常页 `claim` → `resolve`（必须填处置结论与凭证）
- **B**：新建独立 `refund_hang_ledger`（仅当产品要求与 `ops_exception` 分离时）。

### 验收判据

- 制造「渠道退款失败」与「INITIATED 超时」各一笔：各产生一条 `ops_exception`，重复任务不重复报（dedup 生效）。
- 异常详情可定位到 `payment_operation` 行；`resolve` 后为终态且不复活。
- 对账差异可从异常指引到 `payment_reconciliation` 对应行。

---

## 共同交付与门禁

- 迁移：按规则写头；`flyway validate` 无漂移；prod `seed_env: none` 生效。
- 测试：单测 + 集成 + 二轮反假绿（fixture 必须有非零余额/库存/流水）。
- 门禁：新增 `scripts/check-*.mjs` 必须同批接 `package.json` + `check:audit-gates` + CI + 负向夹具。
- 文档：结论写入 `docs/COMPETITOR_BENCHMARK.md`；`PROJECT_KNOWLEDGE.md` Changelog；测试计划 §21 状态更新。

## 建议实施顺序

1. **N-003**（纯观测、不动钱，改动最小）
2. **N-001**（库存面，不动钱）
3. **N-002**（资金面，必须先有产品口径拍板，最后做）
