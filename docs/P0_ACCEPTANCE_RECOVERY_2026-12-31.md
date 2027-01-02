# P0/P1 验收缺陷修复与受损数据恢复手册（2026-12-31）

> 批次：`fix/p0-acceptance-20261231`（独立 worktree `ai-cabinet-wt-p0-fix`，基线 `dev` `13a2eb18`）。
> **本手册中的修复 SQL 均未执行**（不改测试服数据库）；代码修复已随本批提交待审。
> 迁移号：**本批无新增迁移**（优先无迁移代码修复）。
>
> 术语（全文统一）：
> - **流水净额** = `payment_operation` 中 COMPLETED 的 `CHARGE/ADJUST_CHARGE/PREAUTH_CAPTURE` 之和 − `REFUND` 之和。
> - **冻结实收** = `cabinet_order.paid_amount_cents`（F-9 冻结毛额，只增不减）。
> - **有效实收** = `max(0, max(流水毛额, 冻结实收) − 已退总额)`，其中已退总额 = `max(流水退款合计, cabinet_order.refunded_cents)`（唯一口径 `effectivePaidNetCents`，取 max 不取 sum；**必须扣订单列已退的 excess**）。
> - **受损单** = 2026-12-31 验收中 P0-1 影响的那张月结单；**异常单** = P0-2 影响的那张订单。

## 1. 代码修复一览

| 编号 | 缺陷 | 根因 | 修复 |
|---|---|---|---|
| P0-1 | M20 月结确认把金额/单数清零 | `new MerchantSettlementBill()` primitive 字段默认 0 经 MP `update(entity, wrapper)` 非空更新写库 | `doConfirm`/`voidBill` 改 `update(null, UpdateWrapper)` 仅 `set("status"/"confirmed_at")` 目标列；确认/作废 CAS 与审计不变 |
| P0-2 | C13 历史已付单撤回错置 PENDING，`/pay` 再扣风险 | `alignOrderStatusAfterDisputeResolve` 只看流水净额 | 有效实收单源 `effectivePaidNetCents`（`OrderPaymentLedgerService`）：`prepare`/`remainingChargeCents`/`align`/`withdrawQuote`/`finalizeCollected`/ASYNC 复检/关单守卫/催缴金额/免单退款金额全部改用它 |
| P1-1 | M11 成本未知报损审批 500 NPE | `saveWriteOffLedger` 嵌套三元混 null 与 `(int)` 拆箱 | 显式 if/else 保持 `costCents=null`（未知不伪造 0）；未知成本仍强制审批 |
| P1-1' | 历史部分已付单补差额「钱扣单不收口」 | `finalizeCollected` 只认流水净额；`freezePaidAmount` 用 `max(paid, gross)` 覆盖历史冻结基数 | `frozenPaidAfter(paid, gross, total)` 叠加历史基数（400+600=1000）并以上限钳制；收口证据改有效实收 |
| P1-2 | 有效实收四套口径 ⇒ 多扣/误催/误关单 | 各入口各写一套净额口径 | 收口到 `effectivePaidNetCents` 单源（取 max 不取 sum），并补「流水+冻结并存」用例钉住 |
| P1-3 | 部分支付 + 部分退款落 `PARTIAL_REFUNDED`，差额收不回 | 只判 `refunded>0 && net<total` | `align` 增「毛额付足证据」（`max(chargedCompletedCents, paid_amount_cents) ≥ 应付`）才落该态，否则保持 `PENDING` 保留补缴入口 |
| P1-4 | 支付分 ASYNC 全额完结不扣已付 | ASYNC 腿按应付全额完结渠道单 | `resolveChargePlan` 与 `tryCompleteWeChatPayScore` 增有效实收守卫：已收过钱（有效实收>0）不得走全额完结，回落差额腿 |
| P1-5 | 历史无流水退款静默 skipped | `prepareOrderRefund` 在 `netCompletedCents<=0` 时直接返回 skipped，调用方按「已退 0」收口 | 冻结实收（扣已退）>0 ⇒ 落 HIGH 异常 `REFUND_HISTORICAL_NO_LEDGER`（已入字典）+ 409 转人工；免单退款金额也改有效实收，不再静默 0 |
| P1-6 | 门禁漏形态 / 假绿 | 逐行扫描、80 行窗口、无内联 new/saveOrUpdate/别名；primitive 识别无锚点 | `scripts/check-primitive-patch-clear.mjs` 改全文本事件流扫描（内联 new、`saveOrUpdate`/`saveOrUpdateBatch`、跨行、别名、作用域回收）；main 增锚点类 + 数量下限 + 文件数下限；负夹具真跑 `buildPrimitiveClassMap` / `scanRepo` |
| P1-7 | 恢复手册缺幂等守卫与全列真值 | — | 本文 §2/§3：审计 INSERT 幂等守卫（0 行即 RAISE EXCEPTION 中止）、10 个 primitive 列逐列期望值、余额/分账期望值 |
| P1-8 | 测试假绿 | IT 只断言四列；确认未断言 wrapper SET 列；重建冻结未真库验证 | IT 逐列断言 `settled/pending/failed/promotion_*`、真库 `upsertSnapshot` CONFIRMED 冻结 + PENDING 对照；商户确认断言 `update(null, wrapper)` 的 SET 列；跨租户 403 与审批推进 verify 已有 |

## 2. P0-1 受损月结单恢复（`SB202611-203734920585`）

### 2.1 现状（2026-12-31 验收记录）

- `merchant_settlement_bill`：`status=CONFIRMED`，`gross_cents=0, platform_cents=0, merchant_cents=0, order_count=0`
  （confirmed_at `2026-12-31T05:41:10Z`）。
- 原正确值（验收截图 / 审计 1257）：`gross_cents=1300, platform_cents=10, merchant_cents=550, order_count=2`。
- 受损原因是 0 覆盖了**全部 10 个 primitive 列**（见 §2.2 ⑥ 逐列清单，含 `settled_cents / pending_cents /
  failed_count / promotion_*`），这些列必须一并以分账台账重算，不得凭印象填 0。

### 2.2 前置核对（只读，必须全部先跑）

```sql
-- ① 受损行全列快照（10 个 primitive 列 + computed_at/confirmed_at 一列不漏）
SELECT merchant_id, period_month, bill_no, status, order_count, gross_cents, platform_cents,
       merchant_cents, settled_cents, pending_cents, failed_count,
       promotion_discount_cents, platform_promotion_discount_cents, merchant_promotion_discount_cents,
       computed_at, confirmed_at
FROM merchant_settlement_bill
WHERE bill_no = 'SB202611-203734920585';

-- ② 原审计快照（应含 merchantCents=550）
SELECT log_id, operator_id, action, target_id, detail, created_at
FROM admin_audit_log
WHERE target_type = 'MERCHANT_SETTLEMENT_BILL'
  AND target_id = 'SB202611-203734920585'
ORDER BY created_at;

-- ③ 按分账台账重算 2026-11（订单 created_at 归月，排除冲正 VOIDED/REVERSED）
--    状态集与 RevenueSplitStatuses 单源一致：
--      settled = SUCCESS/SETTLED/LEDGER_ONLY（MERCHANT_CREDITED）
--      pending = PENDING/ACCRUED/WECHAT_SUBMITTED/SUBMITTED（PENDING_SETTLE）
--      failed  = WECHAT_FAILED/FAILED（FAILED_SETTLE）
SELECT COUNT(*) AS order_count,
       COALESCE(SUM(s.gross_cents), 0) AS gross_cents,
       COALESCE(SUM(s.platform_cents), 0) AS platform_cents,
       COALESCE(SUM(s.merchant_cents), 0) AS merchant_cents,
       COALESCE(SUM(CASE WHEN UPPER(COALESCE(s.status,'')) IN ('SUCCESS','SETTLED','LEDGER_ONLY')
                         THEN s.merchant_cents ELSE 0 END), 0) AS settled_cents,
       COALESCE(SUM(CASE WHEN UPPER(COALESCE(s.status,'')) IN
                              ('PENDING','ACCRUED','WECHAT_SUBMITTED','SUBMITTED')
                         THEN s.merchant_cents ELSE 0 END), 0) AS pending_cents,
       COALESCE(SUM(CASE WHEN UPPER(COALESCE(s.status,'')) IN ('WECHAT_FAILED','FAILED')
                         THEN 1 ELSE 0 END), 0) AS failed_count
FROM order_revenue_split s
JOIN cabinet_order o ON o.order_id = s.order_id
WHERE s.merchant_id = '203734920585'
  AND o.created_at >= TIMESTAMPTZ '2026-11-01 00:00:00+08'
  AND o.created_at <  TIMESTAMPTZ '2026-12-01 00:00:00+08'
  AND UPPER(COALESCE(s.status,'')) NOT IN ('VOIDED', 'REVERSED');

-- ④ 促销让利三列真值（口径 = MerchantSettlementBillMapper.sumPromotionDiscountByMerchant，
--    订单 created_at 归月 + 只算有非冲正分账的订单 + 承担方缺省按 MERCHANT）
SELECT COALESCE(SUM(COALESCE(o.activity_discount_cents, 0) + COALESCE(o.coupon_discount_cents, 0)), 0)
           AS promotion_discount_cents,
       COALESCE(SUM(
           CASE WHEN UPPER(COALESCE(pa.cost_bearer, 'MERCHANT')) = 'PLATFORM'
                THEN COALESCE(o.activity_discount_cents, 0) ELSE 0 END
         + CASE WHEN UPPER(COALESCE(cd.cost_bearer, 'MERCHANT')) = 'PLATFORM'
                THEN COALESCE(o.coupon_discount_cents, 0) ELSE 0 END), 0)
           AS platform_promotion_discount_cents
FROM cabinet_order o
LEFT JOIN promotion_activity pa ON pa.activity_id = o.promotion_id
LEFT JOIN user_coupon uc ON uc.coupon_id = o.coupon_id
LEFT JOIN coupon_definition cd ON cd.coupon_def_id = uc.coupon_def_id
WHERE o.created_at >= TIMESTAMPTZ '2026-11-01 00:00:00+08'
  AND o.created_at <  TIMESTAMPTZ '2026-12-01 00:00:00+08'
  AND o.merchant_id = '203734920585'
  AND EXISTS (SELECT 1 FROM order_revenue_split s
              WHERE s.order_id = o.order_id
                AND UPPER(COALESCE(s.status, '')) NOT IN ('VOIDED', 'REVERSED'));
-- merchant_promotion_discount_cents = promotion_discount_cents − platform_promotion_discount_cents

-- ⑤ 该单无月结调整单（有调整则先把调整额纳入核对，勿直接回填原值）
SELECT COUNT(*) FROM merchant_settlement_bill_adjustment
WHERE bill_no = 'SB202611-203734920585';

-- ⑥ 执行人账号存在性（admin_audit_log.operator_id 有 user_info 外键，缺行会让审计 INSERT 失败）
SELECT user_id, name FROM user_info WHERE user_id = <执行人工号>;
```

### 2.3 逐列期望值清单（10 个 primitive 列，逐列比真值，禁止「只填四列」）

| 列 | 期望值 | 来源 |
|---|---|---|
| `order_count` | 2 | 验收记录 / 2.2③ `order_count` |
| `gross_cents` | 1300 | 验收记录 / 2.2③ |
| `platform_cents` | 10 | 验收记录 / 2.2③ |
| `merchant_cents` | 550 | 验收记录 / 审计 1257 / 2.2③ |
| `settled_cents` | `<2.2③ settled_cents>` | 2.2③ |
| `pending_cents` | `<2.2③ pending_cents>` | 2.2③ |
| `failed_count` | `<2.2③ failed_count>` | 2.2③ |
| `promotion_discount_cents` | `<2.2④ promotion_discount_cents>` | 2.2④ |
| `platform_promotion_discount_cents` | `<2.2④ platform_promotion_discount_cents>` | 2.2④ |
| `merchant_promotion_discount_cents` | `<2.2④ 合计 − 平台份额>` | 2.2④ |

判定门槛（全部满足才允许执行 §2.4）：
① 行确为 `CONFIRMED` 且 10 个 primitive 列全 0、`confirmed_at` 与记录一致；
③ 汇总必须命中 `order_count=2 / gross=1300 / platform=10 / merchant=550`；
⑤ 调整单数必须为 0；⑥ 执行人 `user_info` 行存在。任一不符即**停手转人工**。

### 2.4 可审计恢复 SQL（**唯一入口：脚本 `scripts/sql/p0_acceptance_recovery_20261231.sql` §A**）

> **不再在本手册内联 SQL**（复审第三轮 H：内联与脚本双轨会漂移）。恢复逻辑只有一份实现：
> `scripts/sql/p0_acceptance_recovery_20261231.sql` 的 **§A 段**；真库回归见 `AcceptanceP0RecoverySqlIT`。
> 本手册只给**执行顺序**（与脚本段标记一一对应，照抄即可执行）：
>
> ```
> BEGIN;
>   -- ① [A-1]：执行脚本 [A-1] 的 CREATE TEMP TABLE（必须在 INSERT 之前；与恢复同一事务，ON COMMIT DROP）
>   -- ② [A-2]：把脚本 [A-2] 注释掉的 INSERT 打开，填 §2.3 的 10 列期望值 + 执行人工号（**恰 1 行**）
>   -- ③ [A-3]：执行脚本 [A-3] 的 DO 块（恢复）
> COMMIT;
> ```
>
> - **§A 与 §B 互不阻断**：两段各自 `CREATE TEMP` 自己的期望表、各自只校验自己的期望表；
>   只跑 §A 时**不要**执行 §B 的 DO 块（反之亦然）——按需只贴要跑那一段的
>   `[X-1] CREATE → [X-2] INSERT → [X-3] DO` 三段即可。
> - **前置校验（§A 的 DO 内）**：`p0_recovery_expect` **恰 1 行**（0 行/多行即中止，钉住单一目标）；
>   行锁 `FOR UPDATE`；`status='CONFIRMED'` 且 **`confirmed_at` 非空**（空=状态可疑转人工）；
>   商户/账期与期望一致；**`merchant_settlement_bill_adjustment` 调整单数必须为 0**（有调整链先人工核对）。
> - **DO 内复算真值**（按分账台账 + 促销口径重算 10 列）并与期望 10 列**逐列**比对 ——
>   预检过期/数据变化一律 `RAISE EXCEPTION` 整笔回滚。
> - **状态分支**：10 列全 0（受损）→ CAS 回填（命中 ≠ 1 行即中止）；已是期望真值 → 只补审计（幂等）；
>   其它状态 → 中止（不覆盖未知状态）。
> - **审计** `INSERT ... WHERE NOT EXISTS(action + target_type + target_id + operator_id + detail)` 幂等守卫；
>   0 行且确实不存在 → 中止。
> - **幂等重跑门槛**（每次重跑都按同一份期望值重新 `[A-1] CREATE → [A-2] INSERT` 后重跑 `[A-3]`）：
>   首次=受损零值→回填+审计；重跑（审计缺失/回滚残留）=已是真值→只补审计；重跑（已成功）=数据与审计都在→
>   no-op 不重复写；其它任何状态（半残值/未知）→ 中止。
> - **回滚**（只在**已执行 [A-3] 且确实要撤回**时跑；与 §A 同一事务、同一份 `p0_recovery_expect`）。
>   执行顺序（照抄，`<bill_no>` 换成受损单号）：
>   ```
>   BEGIN;
>     -- ① 必须的显式确认（不跑这一行，[A-4] 直接 RAISE 中止 —— 防「恢复段+回滚段整段误贴」）
>     SELECT set_config('p0.rollback_ack', '<bill_no>', true);
>     -- ② [A-1] CREATE TEMP（同一份期望表）→ [A-2] INSERT 期望（10 列 + 执行人工号，恰 1 行）
>     -- ③ [A-4]：执行脚本 [A-4] 的 DO 块
>   COMMIT;
>   ```
>   [A-4] 的三道守卫（2027-01-02 复审 H，缺一即中止、**不清零不写审计**）：
>   1. **显式确认** `p0.rollback_ack = <bill_no>`（事务内 `set_config(..., true)`）；缺 ⇒ 中止；
>   2. **绑定恢复审计**：`admin_audit_log` 必须已有本账单的
>      `RECOVERY_P0_1_SETTLEMENT_BILL_RESTORE`（同 target_type/target_id/operator_id）——
>      **对「从未受损、本就正确的 CONFIRMED 单」跑 [A-4] 会被拒**（不会把真值清零）；
>   3. **DO 内复算真值**（与 [A-3] 同一段复算 SQL）：期望 10 列 == 复算真值 == 当前 10 列 才允许 CAS 清零，
>      任一不符（预检过期/恢复后数据又变了）⇒ 中止。
>   之后才写审计 `RECOVERY_P0_1_ROLLBACK`（`WHERE NOT EXISTS` 幂等守卫，0 行且不存在 ⇒ 中止）。

恢复后复核（只读）：再跑 2.2① 应看到 `CONFIRMED / 2 / 1300 / 10 / 550 / <settled,pending,failed> /
<promotion 三列>`；后台月结页与候选接口金额一致；因 `CONFIRMED` 冻结，重建不覆盖（`upsertSnapshot`
的 `WHERE status NOT IN ('CONFIRMED','VOIDED')`）。
回滚预案：执行前把 2.2① 结果整行 JSON 留档；如需回滚**走脚本 [A-4] 段**（显式确认 `p0.rollback_ack`
+ 已存在的恢复审计 + DO 内复算真值三道守卫 → 脚本化 CAS → 审计 `RECOVERY_P0_1_ROLLBACK`；只允许命中
本行，勿碰其它账单），不要手工拼 UPDATE。

## 3. P0-2 异常订单恢复（`1796702067410215761351`）

### 3.1 现状（验收记录）

- 订单：`status=PENDING, total_amount_cents=300, paid_amount_cents=300, refunded_cents=0`；
  `payment_operation` 无记录；已有分账记录；争议 `1798696200623886532678` 已 RESOLVED
  （`operatorNote=CONSUMER_WITHDRAWN:PAID`）。
- **禁止调用 `/pay` 或点击支付**；**不点提现单 #1 重试**。

### 3.2 前置核对（只读）

```sql
SELECT order_id, user_id, status, total_amount_cents, paid_amount_cents, refunded_cents,
       payment_operation_id, pay_channel, created_at
FROM cabinet_order WHERE order_id = '1796702067410215761351';

SELECT COUNT(*) AS charge_ops FROM payment_operation
WHERE order_id = '1796702067410215761351' AND status = 'COMPLETED';

SELECT ticket_id, status, operator_note FROM dispute_ticket
WHERE ticket_id = '1798696200623886532678';

SELECT order_id, status, merchant_cents, gross_cents, platform_cents FROM order_revenue_split
WHERE order_id = '1796702067410215761351';

-- 余额期望：该用户（验收记录里的「用户 20」）余额恢复前后必须一字不差
SELECT user_id, balance_cents FROM user_account WHERE user_id = <异常单 user_id>;
```

### 3.3 期望值（恢复只改订单状态，余额与分账必须一字不动）

| 对象 | 恢复前期望 | 恢复后期望 |
|---|---|---|
| `cabinet_order.status` | `PENDING` | `PAID` |
| `cabinet_order.paid_amount_cents` | 300 | 300（不变） |
| `cabinet_order.refunded_cents` | 0 | 0（不变） |
| `cabinet_order.total_amount_cents` | 300 | 300（不变） |
| `payment_operation`（COMPLETED 行） | 0 行 | **1 行 `HISTORICAL_BASE` 300 分**（幂等键 `HISTORICAL_BASE:<orderId>`；不进任何金额口径，流水毛额仍 0） |
| `user_account.balance_cents`（该用户，验收记录 1000 分） | 1000 | **1000（不变）** |
| `order_revenue_split`（该单行数/金额/状态） | 原值（已有 1 条非冲正分账） | **原值（不变，不新增不冲正）** |
| `dispute_ticket`（`1798696200623886532678`） | `RESOLVED` / `CONSUMER_WITHDRAWN:PAID` | 不变 |
| 该用户 `/orders/pending-count` | 1（异常单计入） | 0 |

门槛：订单为 PENDING 且 `total=paid=300, refunded=0`；`charge_ops=0`；争议 RESOLVED /
`CONSUMER_WITHDRAWN:PAID`；余额与分账行取值按上表留档。任一不符停手。

### 3.4 可审计恢复 SQL（**唯一入口：脚本 `scripts/sql/p0_acceptance_recovery_20261231.sql` §B**）

> **不再在本手册内联 SQL**（第三轮 H/I）。恢复逻辑只有一份实现：脚本 **§B 段**
> （真库回归：`AcceptanceP0RecoverySqlIT` 的 `orderRecovery_*` 用例）。
>
> 执行顺序（与脚本段标记一一对应，同一事务内；**§B 与 §A 互不阻断**，可单独执行）：
>
> ```
> BEGIN;
>   -- ① [B-1]：执行脚本 [B-1] 的 CREATE TEMP TABLE p0_order_recovery_expect（必须在 INSERT 之前）
>   -- ② [B-2]：打开脚本 [B-2] 的 INSERT，填（订单号 / 争议单号 / total=paid=300 / refunded=0 /
>   --          base_cents=300 / 期望余额 1000 / 分账行数 1、gross 300、platform 30、merchant 270、
>   --          状态集 'ACCRUED' / 执行人工号）——**恰 1 行**
>   -- ③ [B-3]：执行脚本 [B-3] 的 DO 块（恢复）
> COMMIT;
> ```
>
> 幂等重跑门槛：与 §A 同形（首次=PENDING→PAID+标记行+审计；重跑=已 PAID→只补标记行/审计；已成功→no-op；
> 其它状态→中止）。所有复核都在 DO 内（**不信任外部预检**），任一不符即 `RAISE EXCEPTION` 整笔回滚。
>
> 脚本 §B 做的事（**全部在事务内复核，任一不符即 RAISE EXCEPTION 整笔回滚**）：
> 1. 行锁 `FOR UPDATE`；校验订单 `total/paid/refunded` 与期望一致；
> 2. **争议复核**：`dispute_ticket` 必须 `RESOLVED` 且 `operator_note` 含 `CONSUMER_WITHDRAWN:PAID`；
> 3. **既有流水复核（全 type/status 分类）**：该订单**任何非 `HISTORICAL_BASE`** 的 `payment_operation`
>    记录都中止——`CHARGE/COMPLETED`、`CHARGE/CHARGE_PENDING`（在途）、`CHARGE/FINALIZED`（渠道已扣
>    本地无账）、`REFUND/COMPLETED|REFUND_INITIATED|REFUND_PROCESSING|REFUND_FAILED|FINALIZED` ……
>    （再写 `HISTORICAL_BASE` 会与渠道流水双算：独立毛额 600、有效实收超应付、还可再退 300）；
>    `HISTORICAL_BASE` 行**任何幂等键至多 1 行**（异键第二行会把基数累加成 600），且全字段与期望一致；
> 4. **余额复核**：`user_account.balance_cents` 必须等于期望值（恢复不得动余额）；
> 5. **分账复核**：`order_revenue_split` 非冲正行数/毛额/平台额/商户额/状态集必须等于期望值（不新增不冲正）；
> 6. **状态分支**：`PENDING` → CAS 恢复 `PAID`（命中 ≠ 1 行即中止）；已是 `PAID` → 幂等（只补标记行/审计）；
>    其它状态 → 中止；
> 7. **物化 `HISTORICAL_BASE` 标记行**：`payment_operation` 写一条 `operation_type='HISTORICAL_BASE'`、
>    `amount_cents=300`、`channel='HISTORICAL'`、`status='COMPLETED'`、幂等键 `HISTORICAL_BASE:<orderId>`；
>    已存在则必须与期望完全一致（同键异额即中止）。该行**不进任何金额口径**
>    （`netCompletedCents`/`chargedCompletedCents`/`refundedCompletedCents` 都按显式类型集合过滤），
>    只作「无流水的已付基数」的显式来源，让后续 finalize 收口不再靠冻结实收自证；
> 8. 审计 `RECOVERY_P0_2_ORDER_PAID_FACT`：`WHERE NOT EXISTS` 幂等守卫；0 行且确实不存在 → 中止。

恢复后复核：订单详情为 PAID、实付 ¥3.00、无「去支付」；`/orders/pending-count` 恢复 0；
`order_revenue_split` 与 `user_account` 取值与 §3.3 留档一致（**余额 1000 分、分账行数金额不变**）；
`payment_operation` 多出 1 条 `HISTORICAL_BASE`（300 分），流水毛额口径仍为 0。
备选入口说明：本批未新增后台改单入口（避免绕过资金审计）；若后续需要可复用「运营异常处置」加专用
修复接口，同样必须 CAS + 审计。

## 4. 部署后复验清单（含造数方法与恢复）

> 部署新镜像后执行；所有负向与写操作在**专用测试数据**上，不碰生产/不提现单 #1、不对异常单调 `/pay`。

### 4.1 M20 月结确认（P0-1）

1. 造数：用测试商户在已结束账期（如 2026-11）造 2 条非冲正 `order_revenue_split`，或直接种子
   `merchant_settlement_bill` PENDING 行（10 个 primitive 列全给非零真值，例如
   `order_count=2, gross=1300, platform=10, merchant=550, settled=300, pending=250, failed=1,
   promotion=120/40/80`）。
2. 负向：错额 `expectedMerchantCents=551` → 409；本月（未结束账期）单确认 → 409。
3. 正向：`expectedMerchantCents=550` 确认 200 → 查 DB `status=CONFIRMED` 且 **10 列 primitive 全部保持
   确认前快照**（逐列比真值，重点看 `settled/pending/failed/promotion_*`），`confirmed_at` 非空，
   审计 detail 含 550。
4. 重复：同额再确认走既有幂等（200 不重复写、不改 `confirmed_at`/金额）；异额 409。
5. 作废：另一张 PENDING 单 `voidBill` → `VOIDED` 且 10 列金额/单数不变。
6. 重建：对已确认单跑一次月结重建 → 金额不变（CONFIRMED 冻结）。
7. 恢复：复验用测试商户/账单测后删除或置测试保留；生产受损单按 §2 另行审批恢复。

### 4.2 C13 撤回状态对齐与文案（P0-2 / P2-1）

1. 造数：准备一张历史已付单形态（`total=300, paid_amount_cents=300, refunded_cents=0`，
   无 `payment_operation` 行）的测试订单，挂一张 OPEN 争议单（`session.state=DISPUTED`）。
2. 正向：消费者撤回 → 200、`chargeCents=0`、订单状态 `PAID`（不得 PENDING）、
   `/orders/pending-count` 不增加；撤回响应 `consumerStatusLabel="已结案 · 未扣款"`、
   `consumerReviewDetail` 不含「扣款 ¥3.00」。
3. 负向/防护：另造一张同形态足额已付单，调用 `/pay` → 拒绝（409 或直接幂等收口且**余额不变**）；
   真未付 PENDING 单仍走补缴；部分支付单（`paid_amount_cents=400,total=1000`）仍允许补差额；
   部分支付 + 部分退款单（毛额未付足）结案后保持 PENDING（可继续补缴）。
4. 幂等：重复撤回 200 短路，不再审计/通知/扣款。
5. 恢复：测试单测后清理/回滚；异常单 `1796702067410215761351` 按 §3 恢复，**不要调 `/pay`**。

### 4.3 M11 报损审批（P1-1）

1. 造数：选取批次成本未知的 SKU（如 100015 无批次成本）提交商户报损 1 件（`costCents=null`），
   单据 PENDING。
2. 正向：审批通过 → 200（非 500）、调整单 `APPROVED`、审批实例 `APPROVED`、设备库存减 1、
   `inventory_write_off` 新增 1 行且 `cost_cents IS NULL`（不伪造 0）、责任方待认定时落异常卡。
3. 回归：已知成本报损审核通过金额按成本写入台账；驳回不改库存/不写台账；已处理单重复审批 409。
4. 恢复：测试库存如被扣减，按既有回库/调整流程补回；原 `IL1798695488195801976547` 已 REJECTED
   无需恢复，修复后重新提交验证即可。

## 5. 冲突文件提示（与盘点批可能重叠）

- `InventoryAdjustmentService.java`（P1-1 仅改 `saveWriteOffLedger` 的 costCents 计算，不改审批/库存
  主流程；与盘点批同文件需合并注意）。
- 本批未触及 `inventory_adjustment` 迁移与盘点服务其它文件。

## 6. P2/P3 处置回执（逐项）

| 项 | 内容 | 处置 | 依据 / 下一步 |
|---|---|---|---|
| P2-1 | C13 已付单撤回（实扣 0）结案文案误报「扣款 ¥3.00」 | **本批已修**：`DisputeConsumerCopy.withdrawnNoChargeCopy()` + `withdrawQuote` 实扣 0 分支下发「已撤回争议 / 未产生扣款」；`statusLabel(0)` =「已结案 · 未扣款」；单测 `DisputeConsumerCopyTest` / `DisputeWithdrawByConsumerTest` 钉住（detail 不含 `¥3.00`） | 本批 diff；部署后按 §4.2 复验 |
| P2-2 | Q04/Q05 消费者优惠券页 503/初始化失败显「暂无可用优惠券」假空且无重试 | **进 backlog（未在本批改）**：`clients/consumer-mp/src/pages/coupons/coupons.vue` `onShow` 的 `await ensureConsumerAuth()` 未 try/catch 置 `loadError`，失败落入 empty-state。修法：onShow 包 try/catch + 失败置 `loadError` 走与订单页同形的「加载失败/重试」error-state；并复核冷失败 tab 徒标计数 | 不在本批（资金红线批）改动面内；已登记为 consumer-mp 待办，交后续 UI 批修 |
| P3-1 | 微信订单页加载失败时顶部 tab 计数显 0 | **进 backlog**（同一 error-state 收口批：失败态不渲染计数，显「—」） | 轻微假 0 倾向，非阻断 |
| P3-2 | 后台工作台冷失败时告警面板仍显「分区显示 0 待办」 | **进 backlog**（失败态不渲染分区计数） | 同上 |
| P3-3 | 商户 MP `pages/settlements/settlements` automator 导航不落页 | **工具/页面观察，不改代码**；后端三月结/日结接口 <100ms 返回 200，下次复验用真机/人工路径补上 | 已在验收报告标「页面未走通」，未冒充通过 |

## 7. 复审第二轮修复（2026-12-31 P1 11 项，未提交/未部署）

| 项 | 根因 | 修复 |
|---|---|---|
| 1 HIGH 回滚吞异常 | HIGH `report(...)` 与主事务同事务，随后抛错/回滚把卡一并吞掉 | 新增 `OpsExceptionService.reportHighIndependent(...)`（REQUIRES_NEW + 失败隔离 + 同 dedup_key 复用）；`REFUND_HISTORICAL_NO_LEDGER` / `DISPUTE_WITHDRAW_FINALIZE_FAILED` / `DISPUTE_FINALIZE_FAILED` / `UNPAID_CANCEL_NET_BLOCKED`×2 / `CHARGE_PENDING_RECONCILE_MANUAL` 全部切换 |
| 2 冻结基数来源 + finalize 自证 | `frozenPaidAfter` 推断式叠加分不清来源；finalize 先 freeze 再读同一结果自证足额 | 只认**显式来源**：流水毛额 + `HISTORICAL_BASE` 标记行（`recordHistoricalBase`，幂等键 `HISTORICAL_BASE:<orderId>`，不进任何金额口径）；finalize 足额证据改 `independentNetReceivedCents`（独立来源），少收/未物化基数保持 PENDING 并落 HIGH `FINALIZE_PAID_BASE_UNVERIFIED` / `FINALIZE_UNDERPAID` |
| 3 混合形态退款 + 免单虚假 refunded | 免单把「有效实收」整笔当退款额，`refunded_cents` 写成含无流水基数的虚数 | `refundableCents`（流水毛额 − 已退总额）作应退总额；`WaiveRefundPrep.waivedCents` 单独列免除额并落 HIGH `WAIVE_UNREFUNDABLE_BASE`；`refunded_cents` 只写实际退回的流水部分 |
| 4 ASYNC/align 只看净额 | 全额退款后净额 0 被当「没付过」⇒ 可再扣 / 再走支付分全额完结 | 新增 `fullyRefunded(order)`（毛额收过且已退 ≥ 毛额）；`resolveChargePlan`/`chargeOrderUnderLock`/`tryCompleteWeChatPayScore` 一律拒绝；`align` 落 REFUNDED 不落 PENDING；`remainingChargeCents` 归 0 |
| 5 withdrawQuote 毛额不扣已退 | 用毛额当「已付证据」，部分退款后少收 | 改净额口径：已全额退/净实收≥应付 ⇒ 已付；否则报价 = 应付 − 净实收（clamp ≥0、≤应付）；非 PENDING 的自助补缴给明确 409 转人工 |
| 6 门禁作用域 persist 假绿 | 按名字记「已持久化」、无作用域链、条件分支内 insert 也算数、重赋值不失效 | `check-primitive-patch-clear.mjs` 改块作用域链（`scopeIndex`/`inScope`）+ 条件分支标记（`conditionalAt`）+ 重赋值失效 + 别名继承；夹具覆盖重赋值/兄弟方法/条件分支/无关对象/未声明 + 合法正例 |
| 7 三元只认声明赋值 | 正则只匹配「类型 变量 = …;」 | 改语句级三元树解析（`findNestedNullCastTernary`）：赋值/return/实参/字段初始化/条件分支内全覆盖；独立并列三元与单层 `cond ? null : (int)x`（javac 实证不拆箱）不误报 |
| 8 文本块掩码 + 类表假绿 | 无文本块状态机；类表解析跳过畸形文件 | `maskJavaSource` 支持 `"""` 文本块，未闭合字符串/注释/文本块 ⇒ `unparseable-source` fail-closed；`parseTypeDecl` 对无类型声明/类名错位/花括号不配平/未闭合字面量一律抛错（main 捕错判红） |
| 9 恢复 DO 只查 4 列 | 初版 WHERE 只比 order_count/gross/platform/merchant | 脚本 10 列逐列核对（期望 vs 复算真值、期望 vs 当前值、CAS 10 列全 0）；`AcceptanceP0RecoverySqlIT` 参数化 10 个列位各错一次都阻断 |
| 10 审计幂等回滚后卡死 | 数据已恢复但审计缺失时 CAS 0 行 ⇒ 永久卡死 | 状态分支：受损零值→回填+审计；已是真值→只补审计（幂等）；其它→中止。IT 覆盖回滚后重试、已恢复缺审计补审计、重复执行只 1 条审计 |
| 11 预检过期 + DO 内不复算 | DO 直接信外部预检字面量 | DO 内按分账台账 + 促销口径重算并与期望 10 列逐列比对，不一致即 `RAISE EXCEPTION`；IT 覆盖预检后新增分账 ⇒ 阻断 |

## 8. 复审第三轮修复（2026-12-31 P0 批复审残留 9 组 A–I，未提交/未部署）

| 项 | 根因 | 修复 |
|---|---|---|
| A 有效实收不扣 excess 已退 | 旧式 `max(流水净额, 毛额基准−已退)` 里「流水净额」不扣订单列已退（流水 CHARGE 1000、`refunded_cents=300`、流水无 REFUND 行 ⇒ 误算 1000） | 单一公式 `max(0, max(流水毛额, 冻结实收) − max(流水退款, 订单列已退))`；报价/催缴/免单/退款预估同源；`OrderPaymentLedgerServiceTest`、`DisputeWithdrawByConsumerTest`、`UnpaidOrderConcurrencyTest`、`SettlementWaiveInventoryTest` 各补负向用例 |
| B HIGH 独立事务 FK 死锁丢卡 | `ops_exception.order_id/session_id/device_id/user_id` 都有外键；外层主事务持 `FOR UPDATE` 行锁时，独立事务 INSERT 的外键检查要拿父行 FOR KEY SHARE ⇒ 内层等锁、外层等内层（PG 检测不到，请求挂死、卡丢失） | `OpsExceptionService.reportIndependentBounded`（独立事务内 `set_config('lock_timeout','250ms',true)`）快速失败 → 降级「去外键列」独立上报（同一 dedup_key，标识写 detail）；真 PG 持锁 IT `AcceptanceP0SettlementBillSqlIT.highReport_whenOuterTxHoldsRowLock_doesNotDeadlock_andStillLands` |
| C 门禁不确定上下文洗白 | 无花括号条件 / lambda 体 / 匿名类体里的 insert 被当作「已持久化」 | `unsafeAt` 逐位置标记三类不确定上下文，其内 persist 不计入 |
| D 同名变量遮蔽 | 变量表按名字单槽，内层遮蔽顶替外层 | 变量记录改**栈**（`pushVar`/`lookup`/`prune`），遮蔽与作用域退出各自独立 |
| E 集合实参漏检 | 只看 `updateById(x)` 单参 | `updateBatchById(List.of(x))` / `Arrays.asList` / 列表变量按元素展开判 |
| F 来源 fail-closed 宣称与实现矛盾 | 解析不到声明时 `continue` 静默跳过（形参 patch / builder / 跨方法返回都漏） | 来源分类：patch（new/builder/helper 返回 new）/ safe（仓储读、Optional.get 链、helper 返回仓储读、for-each 仓储结果、同方法 insert 或 if-else upsert、形参所在方法体有仓储读或调用点实参有证据）/ unknown ⇒ **判红** |
| G 类表漏包私有字段与继承 | 只认带修饰符的字段；不看 `extends` | 包私有字段计入；record 组件/构造器形参/局部变量不计；`buildPrimitiveClassMap` 做继承闭包 |
| H 手册与脚本双轨 | §2.4/§3.4 内联 SQL 与脚本两份实现 | 删内联恢复 SQL，只引用脚本 §A/§B（只读预检 SQL 保留） |
| I 订单恢复段脚本化 | 原 §3.4 仅一段内联 CAS，未物化基数、未复核争议/余额/分账 | 脚本 **§B**：状态分支（PENDING→PAID / 已 PAID 幂等 / 其它中止）+ 写 `HISTORICAL_BASE` 标记行（幂等键 `HISTORICAL_BASE:<orderId>`，不进任何金额口径）+ 争议/余额/分账事务内复核 + 审计幂等；IT `orderRecovery_*` 8 个 |
