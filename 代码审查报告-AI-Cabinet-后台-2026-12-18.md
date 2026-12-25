# AI Cabinet 后台代码审查报告

- 审查日期：2026-12-18
- 审查范围：后台「前端 admin-vue + 后端 services（trade-service / device-service / common-core / jiangyi-gateway）+ 共享包 shared-api / shared-rbac / shared-dict」配对审查
- 审查维度：功能正确性 + 潜在 Bug（含前后端/第三方口径对接、资金计算、状态机、幂等、并发、权限、竞态、单位/量纲）
- 审查方式：按子系统逐文件读（带 `file:line`），并对跨站模式做对拍扫描（`10000 - x` 取反、元↔分、bps/percent、JSON.parse、空 catch、宽松相等、分页 0/1-based）
- 不在本轮范围：`consumer-mp` / `merchant-mp` 小程序（约 6 万行，另列）；`alipay-mp-shell`（薄壳，仅看与主工程衔接）

---

## 一、总体结论

这是一套**工程纪律显著高于平均**的系统。几乎所有「钱 + 状态」的接缝都已加固：先锁后事务、CAS / `FOR UPDATE`、稳定幂等键、金额分单位整数 + `Math.addExact`、竞态代际守卫、fail-closed 默认、方向/单位/守恒单源校验，并留有大量审计编号（MA- / CB- / R- / S- / F- / P1- / §05# 等），说明这些坑是被逐个踩过并固化的。

**真正需要修的只有 2 项**，且都是「单点约定被漏改」型，而非系统性问题：

| 编号 | 严重度 | 端 | 一句话 |
|---|---|---|---|
| **N1** | 🔴 严重 | 前↔后 | 促销 `discountBps` 前端发「实付万分比」、后端读「减掉万分比」，方向相反 → 8.5 折实际按 1.5 折收款 |
| **N2** | 🟠 中·安全 | 后端 | 审批节点无有效审批人时**回退给提交人自审**，资金类仅 `BALANCE_REFUND` 纳入 fail-closed，漏了 `MERCHANT_SETTLEMENT_BILL` 等 |

其余为 1 个中危一致性问题 + 若干低危（详见第四节）。

- 已审子系统：orders / devices / disputes / skus / merchants / system-RBAC / finance 提现打款链 / promotions-coupons / warehouse-replenishment-vision / sessions-settlement-reconciliation-balanceRefund-platformFund-deposit / payment-gateway / approval-task-config / device-door-session / observability-devops-audit-dict
- 已回收（初判为问题、复核后确认安全）1 项：全额退款幂等（后端确定性键已保证，见 §4.附）

---

## 二、N1（严重）：促销 SKU_DISCOUNT 折扣口径前后端相反

### 证据

前端 `clients/admin-vue/src/utils/display.ts:139-154`：
```ts
/** 活动折扣：万分比 → 折（8500 ⇒ 8.5）。 */
export function discountBpsToZhe(bps) { return Number(bps) / 1000; }   // pay-rate 口径
/** 活动折扣：折 → 万分比（8.5 ⇒ 8500）。 */
export function zheToDiscountBps(zhe) { return Math.round(Number(zhe) * 1000); }
```
后端 `services/trade-service/.../PromotionPricingService.java:163-164`：
```java
case "SKU_DISCOUNT" -> Math.max(MIN_PRICE_CENTS,
        (int) ((long) base * (10_000 - a.getDiscountBps()) / 10_000));   // discountBps = 减掉的万分比
```
后端单测 `PromotionPricingServiceTest.java`：`discountBps=1500 ⇒ 999 → 849`（付 85%，即 8.5 折）——**钉死 `discountBps` 是「减掉比例」**。

API 边界无补偿转换：`PromotionService.java:64/143` 直接 `a.setDiscountBps(request.discountBps())` 透传。

前端自己的输入提示（`PromotionsView.vue:691`）：「如 8.5 表示 8.5 折（**原价 15% 优惠**）」——即输入 8.5 意为「付 85%」，对应正确的 `discountBps` 应为 **1500**，而代码发出的是 **8500**。

### 影响（对每一笔 SKU_DISCOUNT 成交生效）

| 运营输入 | 意图 | 前端发出 bps | 后端实付比例 | 实际折扣（中国口径） |
|---|---|---|---|---|
| 8.5 | 付 85% | 8500 | `base*(10000-8500)/10000 = 15%` | **1.5 折** ❌ |
| 9.5 | 付 95% | 9500 | 5% | **0.5 折** ❌ |
| 5 | 付 50% | 5000 | 50% | 5 折（恰在中点，巧合对） |
| 3 | 付 30% | 3000 | 70% | **7 折** ❌ |

列表/编辑回显因两端都用「实付口径」自洽（8500→显示 8.5），**从 UI 看不出破绽**，只有真实收款按 `(10−输入)` 折结算才暴露——即典型的商户资金损失（>5 折的常规打折都会过度让利）。

### 修复

1. 改前端 `display.ts`（后端 + 单测 + 校验文案为权威）：
```ts
export function discountBpsToZhe(bps) {
  const n = Number(bps);
  return Number.isFinite(n) ? 10 - n / 1000 : 0;          // 1500 → 8.5
}
export function zheToDiscountBps(zhe) {
  const n = Number(zhe);
  return Number.isFinite(n) ? Math.round((10 - n) * 1000) : 0;  // 8.5 → 1500
}
```
2. `PromotionsView.vue`：手动路径（`onSubmit` 约 1019）与 **CSV 导入路径（约 1315，现用 `Math.round(zhe*1000)` 同错）都改**；两条路径统一校验输入 `0 < 折 ≤ 10`，结果 `0 < bps < 10000` 才允许 POST。
3. **历史数据订正**（关键）：把经由该前端路径写入的 SKU_DISCOUNT 活动翻转回来：
```sql
UPDATE promotion_activity
   SET discount_bps = 10000 - discount_bps
 WHERE activity_type = 'SKU_DISCOUNT';
```
   ⚠️ **需回后端确认写入面**：先核对是否所有 `SKU_DISCOUNT` 行都由 admin 前端创建（种子数据 / 迁移脚本 / 其它服务直连若有以「减掉」语义写入的行，整体翻转会把这些改错）。建议先按 `created_by` / `source` 或建表时间分批、抽样验证后再执行，并保留回滚快照。
4. **回归防护**：补前后端联合断言（`zhe → zheToDiscountBps → priceOf` 实付 == 预期折），防止再次分叉。可仿 `MerchantSplitsView` 对 `platformRateBps` 正确使用 `(10000 - rate)` 的做法加注释锚点。

---

## 三、N2（中·安全/职责分离）：审批空节点「回退提交人自审」未覆盖全部资金类型

### 证据

后端 `ApprovalWorkflowService.createTasksForNode:653-677`：
```java
if ("BALANCE_REFUND".equals(instance.getBizType())) {
    assignees.removeIf(id -> id == null || id < OPERATOR_USER_ID_START); // 剔除非运营
}
if (assignees.isEmpty() && submitterId != null
        && !"BALANCE_REFUND".equals(instance.getBizType())) {
    log.warn("... fallback to submitter ...");
    assignees.add(submitterId);      // ← 非 BALANCE_REFUND：节点没人 → 提交人自己审
}
if (assignees.isEmpty()) { throw CONFLICT; }  // 仅 BALANCE_REFUND 会 fail-closed 到这
```
- 团队**已意识到** maker-checker 资金闸风险，但只对 `BALANCE_REFUND` 一个类型 fail-closed。
- 漏掉的资金类型：`MerchantSettlementBillAdjustmentService.java:182` 用 `startManual(..., "MERCHANT_SETTLEMENT_BILL", ...)`——**改结算账单金额（动钱）**，不在特判内。
- 更广：`ApprovalController.startInstance:104-111` 的 `bizType` 直接取请求体 `body.get("bizType")`，是**任意字符串**——任何新资金审批类型默认都落进「回退提交人」分支。

### 影响

只要某资金单据的审批节点被配成空审批人（对应 PERM/ROLE/DEPT 无成员、运营离职未补位、定义误配），系统会**静默把提交人设为审批人**并放行，只 `log.warn` 不告警不阻断——「自己改结算金额、自己批」，前面已确认的守恒校验（`platform+merchant==gross`）此时形同虚设。属**条件触发**（需空节点），故定中危。

### 修复

1. 把「资金类 bizType」抽成显式集合，统一 fail-closed + `opsAlert`：
```java
private static final Set<String> MONEY_BIZ_TYPES = Set.of(
    "BALANCE_REFUND", "MERCHANT_SETTLEMENT_BILL" /* + 其余动钱类型 */);
...
if (assignees.isEmpty() && submitterId != null && !MONEY_BIZ_TYPES.contains(bizType)) {
    // 仅非资金流程才允许回退；且建议回退到显式默认运营，而非提交人
    assignees.add(defaultOpsId(...));
}
if (assignees.isEmpty()) {
    if (MONEY_BIZ_TYPES.contains(bizType)) alertOnEmptyApprover(bizType, bizId, node);
    throw new ResponseStatusException(CONFLICT, ...);
}
```
2. `ApprovalController.startInstance`：对 `bizType` 做**白名单校验**（只允许已登记且启用的审批定义），杜绝任意字符串。
3. 「按 bizType 逐个特判」是易漏模式——建议改为「默认 fail-closed，只有显式登记的非资金类型才允许回退」。

---

## 四、其它发现（按严重度）

### [中] 前端批量循环「首错即停、无 per-item 计数」

- `MerchantSplitsView.vue:1729 batchConfirmLedger`、`PromotionsView.vue:1096 batchDisable`、`CouponsView.vue:505 batchDisable`：`for` 在**外层 try** 内，第 N 条抛错即中断，剩余条目一条不发；catch 里报「已成功 N 笔」只是崩溃前计数，易让运营误以为整批完成。资金类批量尤其不能中途静默停摆。
- **正解已在仓库内**：`DictManageView.vue:417 onImportRows` 与 `SkuListView.vue:1097 batchDelist` 都用**内层 try 逐行计 ok/fail**。
- 建议：抽 `runSequentialBatch(items, worker, label)` 到 `money-ui-contracts.ts`（该文件已有 `runFundReviewBatch` 单源），全站批量循环统一走它，保证「已成功 X / 失败 Y：具体原因」透明反馈。

### [中低] 深链 focus 抽屉/工单「关不掉」重复弹出

- `OrderListView.vue:894`：`maybeOpenFocusedOrder` 在 **`fetchPage` 内部**调用，而 `focusOrderId`（来自路由 `?orderId=`）打开后**从不清空** → 带参进入后任何翻页/查询/刷新都会重开详情抽屉。
- `DisputeListView.vue:1571 openFocusedTicket`：虽有 `detailVisible` 守卫且只在 search/activate 调用（比订单页好），但同样**打开后不清 `focusDisputeId`** → 关抽屉后再次 search 仍会重开。
- 建议：命中后清 `focusOrderId/focusDisputeId`（或用一次性 flag）；订单页把该调用移出 `fetchPage`、改到显式首查处。

### [低] 其余

| 位置 | 问题 | 建议 |
|---|---|---|
| `PromotionsView.vue:1291 onImportRows` | CSV 导入非原子：中途 `throw` 时前 N−1 条已 POST + 已 launch | 先全量校验再落库；或错误消息说清「前 M 条已建，第 N 条起未处理」 |
| `PromotionsView.vue:1314` | CSV 折扣列缺上限校验（只 `zhe>0 && isFinite`），手动路径有 0/10 边界 | 与 N1 一并补齐 |
| `OrderListView.vue:1601 reset()` | 重置把 `statusTab='ALL'` 但**不回写** `ops_order_status_tab` localStorage，刷新后回到重置前页签 | reset 内同步 `localStorage.setItem` |
| `DeviceDetailView.vue:1219` | 商品卡片按 `sku.createdAt`（建档时间）排序，与「上架顺序」预期不符；无 createdAt 的排最前 | 后端返回柜×SKU 绑定时间，或字段/注释明确「按建档时间」 |
| `DisputeListView.vue:1365 classifyKeyword` | 仅 `/^O/i` 就判 orderId，过宽（OBS*/OPEN* 等被误判、回退前已清筛选） | 与订单号规则做严格前缀+长度校验 |
| `SkuListView.vue:1077` | `crud.selectedKeys.map(String).includes(...)` 与全站 `pickSelected(items)` 约定不一致 | 统一 `pickSelected` |
| `RoleManageView.vue:388/439/446` | 批量导入分支结束后未 `auth.refreshPermissions()`（单条保存路径有）→ 改到自己所属角色时导航滞后 | 批量结束后补刷新 |
| `MerchantWithdrawView.vue:1395` / `LineManagerView.vue:1822` | 提现确认文案「打款 ¥amountCents」，实际付收款方为 `net = amount − fee` | 文案补「（扣手续费后实付 ¥net）」 |
| `WarehouseMonthlyCloseMath.java:123` | `applyInMonth` 默认分支：未知 `movementType` 静默按 delta 正负落 purchaseIn/transferOut | fail-loud：未知类型 `log.warn` 或抛错，与全站 fail-closed 风格一致 |
| `AdminAuditService.java:54` | detail 按 UTF-16 `substring(0,512)` 截断，极端可切坏 emoji 代理对 | 仅日志美观，可忽略；洁癖用 codePoint 边界 |
| `MerchantWithdrawController` 等 `@RequestParam(defaultValue="1")` | 后端 `PageQuery` 为 0-based；仅当调用方**省略 page** 时默认值给成 1 → 跳过首页 | 默认值统一 `0`（admin 路径因总是显式传 0-based page，无碍） |

### §4.附：已回收项（复核确认安全，勿再当 bug）

- **全额退款缺前端 `clientRefundId`**（`OrderListView:1302` / `money-ui-contracts.ts:30`）：后端 `OrderPaymentService.prepareOrderRefund` 用确定性键 `REFUND:orderId:keyAmount` + resume `FULL:orderId`（`RefundResumeService:123`），`isCompleted(idemKey)` 命中短路——**重试不会双退**，前端不传 clientRefundId 无碍。
- **分页 0/1-based**：`useCrudTable` 传 `fetchPage` 的 `params.page` 是 **0-based**（`page.value-1`），前端切片 `start=params.page*size` 为正确写法，非 off-by-one。

---

## 五、已排查确认干净的区域（避免重复怀疑）

- **前端骨架**：`shared-api/ApiClient`（GET/HEAD 才重试、超时 Abort、401 分类静默刷新 transient 不杀会话 R15-K2、单飞 + Web Locks 跨标签串行刷新 R15-K1、403 带 status R5-A3、CSRF 双提交、PII 走表单体 §05#36）；`useCrudTable`（在途计数、非静默丢旧 selection、失败回退 shownPage）；`useAutoRefresh`/`createLoadSeq`/`useTableSelection`；`money-ui-contracts`；`sort-by-pk`/`normalize-list-page`/`admin-list-pager`。
- **前后端权限**：`shared-rbac.matchPermission` 与 `PermissionService.permMatchesCode` 分段通配/`ops:admin` 禁跨域/null-realm 处理**逐条一致**（手工同步契约当前成立）；空 code 与商户 feature-pack 差异均为安全方向。
- **支付/网关外部边界**：`WeChatPayNotifyService.parseAndVerify`（**先验签后占 nonce** H12、时间戳 ±300s、nonce Redis `setIfAbsent` 10min、AES-256-GCM、mchid 匹配、失败 `releaseNonce` MA-314）；充值/退款/PayScore/打款各回调（不信任回调金额、超额拦、终态防复活、幂等）；设备 JWT 网关（绑定 identifier/sn、token 版本吊销、握手后二次鉴权 WA-004、无 secret fail-closed）。
- **内部服务互信**：`InternalApiAuthInterceptor`（P1-11 缺省 deny、常量时间比 key、trusted-proxy 后采信 XFF M08）+ `CidrAllowlist`（正则+可解析双校验，顺带堵掉 Java `inet_aton` 十/十六进制 IP 绕过）。
- **资金后端数学**：`WithdrawFeeCalculator`（分单位、溢出保护、封顶取小、手续费≥金额拒绝）、`SettlementPartialRefundMath`（HALF_UP 按件分摊、末件吃残差、合并行用副本防污染）、`BalanceRefundService`（分片 `BR{id}-S{n}` 稳定幂等、部分成功保 PARTIAL）、`DeviceRentalService.runMonthlyRefunds`（末月退余额防超退、先扣台账后入账）、`PlatformFundBillReconciler`（按日幂等、回溯期末、带符号调整+告警）、`CouponService` 退款返还（预算释放留档、CAS 核销）。
- **状态机**：`SessionState.canTransitionTo` 集中守门（禁裸 setState）；`SessionDoorService`（`runWithSessionLifeLock`+FOR UPDATE、orphan-close/late-open/幂等 ALREADY_HANDLED）；`MerchantWithdrawService`/`LineWithdrawService`（先锁后事务、requestNo 归属+金额去重、`claimForPayout` 行级 CAS、渠道拒绝禁同号重打、F3 仅 MOCK 超时自动失败）。
- **其它前端扫描**：`JSON.parse` 全部有 try/catch 或本就 stringify；`parseInt/Float` 带基数；无吞异常空 catch；`== null` 均为有意 nullish；图表量纲往返一致；除法有除零守卫；Observability/DevOpsHub/AuditLog/DictManage 四个低危页（含 §05#37 openExternal 协议白名单、DictManage CSV 逐行隔离、suppressTypeClear 竞态防护）均干净。

---

## 六、修复优先级建议

1. **P0 — N1**：改 `display.ts` 两函数 + PromotionsView 手动/CSV 校验 → 补前后端 round-trip 单测 → 回后端核对写入面后执行历史数据订正 SQL（保留回滚）。
2. **P1 — N2**：资金类 bizType 抽集合统一 fail-closed + 空节点告警；`ApprovalController.startInstance` bizType 白名单。
3. **P2 — finding 2（批量首错即停）**：抽 `runSequentialBatch` 并替换三处资金/状态批量循环。
4. **P3 — 中低/低**：focus 抽屉重复弹出、CSV 非原子/上限、页签持久化、提现文案、未知流水 fail-open、`defaultValue="1"` 等，按迭代节奏穿插。

---

## 七、方法学备注与局限

- 「前后端配对」是本轮关键：N1 单看任一侧都自洽（前端显示↔存储闭环、后端↔后端单测闭环），只有把 `zhe↔discountBps↔priceOf` 串起来看才暴露方向反转；这与团队在 `platformRateBps` 上正确使用 `(10000−rate)` 形成对照，进一步佐证 N1 是孤立漏改。
- 严重级结论（N1/N2）已在本轮逐字回读代码 + 后端单测复核。N1 写入面已用代码穷举**核实为 admin-only**（`discount_bps` 列自 V419 起存在、仅 ADD COLUMN 未回填；V419 之后无迁移写它；服务层唯一写入口 `PromotionService.create/update`）⇒ 全量翻转非空 `SKU_DISCOUNT` 行安全；破坏性 SQL 已做成幂等可重跑 runbook，仍待 DBA 在维护窗口手动执行（见 §十一）。
- 本报告覆盖后台前后端主要资金/状态/权限面；admin 个别只读/展示型子视图与 `shared-dict`/`shared-types` 的纯数据表未逐行，`common-core` 其它共享件（如 `OutboundHttp`）未深审。
- 小程序端 `consumer-mp` / `merchant-mp` 已在后续轮次纳入（见 §八/§九）。

---

## 八、`merchant-mp` 商户端审查（前后端配对）

151 文件 / ~3.5 万行。覆盖：骨架（`merchant-api` + 共用 `shared-uni/request` + endpoints）、资金域（提现/定价/争议门闩/自主补货）、补货履约 + 盘点（设备/仓库）、首页工作台、订单详情、结算/分账/账单/经营、登录/实名/团队。后端配到 `MerchantReplenishmentService` / `MerchantSkuPricingService` / `MerchantWithdrawService` / `WarehouseStocktakeService` 等。

**结论：未发现严重/中危 bug。** 与 admin 同级（甚至更外显地记录团队已修的严重缺陷族）：

- `shared-uni/request.ts`：单飞刷新 R15-K4、401 分档不误杀 CB-070、GET 退避重试、5xx 保幂等键 R5-B8、X-Error-Mode 200-json 还原、结构化错误码。
- 提现 `submitWithdraw`：MA-543/MA-514 在途与错误分类、§12#97 确认后置、幂等键跨重试保留+按分类清理。
- 自主补货 `self-replenish-submit.ts`：P0-3/R2-B1/V401 幂等键×改量×快照竞态，指纹+实时复查+fail-closed。
- 设备盘点 `device-stocktake`：**P1-2'** 空值不按 0 提交（防库存清零）+ **P2** 带 `expectedQuantity` 后端锁内 CAS。
- 结算 `settlements.summarizeDays`：对后端逐日已给值求和（聚合非重算），`avgOrder` 除零守卫，§7#3 汇总不随过滤漂移。
- 订单详情 `order-detail`：**MA-128** 用恒等式（`received=totalAmountCents`、`charged=received+refund`）不用被后端重写的 `originalAmountCents`。
- `login`：不持久化密码（A6⑥，连历史明文手机号一并清）、demo 双门控、失败触发图形码；`realname`：身份证格式校验、PII 只进请求体不落库不写日志、mock 不盲判通过。
- **N1 未泄漏**：全端 0 引用 `discountBps/折` 换算（促销是 admin 专属，商户端只读后端价）。

---

## 九、`consumer-mp` 消费者端审查（前后端配对）

~1.7 万行页面 + 大量带 `.test.ts` 的纯逻辑。覆盖：骨架（`consumer-api`/auth-session/open-attempt）、开门会话主流程（`landing-session`/`session-bill`）、支付充值（`use-order-pay`/`recharge`/`money-ui-contracts`）、退款/争议/会员兑换（`money-ui-contracts`/`redeem-idempotency`）。

**结论：未发现严重/中危 bug；发现 1 个低危。**

- `landing-session.ts`：ACTIVE/TERMINAL 态集合与后端 `SessionState` 对齐；**P0-4** 幂等回放 409「会话已结束」→作废旧键重试；孤儿开门宽限 C-2、轮询 10min 封顶、`settleWithin` vs `withTimeout` 语义区分。
- `money-ui-contracts.ts`：可退状态单源在 `shared-uni`(P2-7)；**退款金额一律不前端自算**（MA-512 用后端预估、全额用后端净实付）；`refundRouteText` 拒绝推断组合单到账账户；余额退款幂等键 V343。
- `session-bill.ts`：**MA-321/§14P3** 空串/缺字段判 null 不当 0（防「本次未消费」与资金事实相反）。
- `redeem-idempotency.ts`：三轮审计修「在途键被误清扫→换新键→服务端幂等失效→重复扣积分发券」，索引命中/读空均不误删。
- **低危 §9.1（已修）**：`recharge.vue` 的 `onRefundYuan`/`onCustomAmount` 原「`Math.round(yuan*100)` 预检 + `yuanToCents` 存储、后者不再复检边界」双重换算 → 统一为只经 `yuanToCents` 一次换算并复用同一结果做校验与存储（含科学计数法/溢出拒绝）。

---

## 十、`consumer-mp` 构建产物平台语法符合性

对 `dist/build/mp-alipay` 与 `mp-weixin`：

- 支付宝包：`.axml/.acss` 36+37，**0 个 `.wxml/.wxss`**；`a:if/a:for/onTap` 正常，**0 个 `wx:if/bindtap`**；JS **0 个 `wx.`**；登录 `getRuntimeApi('my').getAuthCode({scopes:'auth_base'})`、支付 `getRuntimeApi('my').tradePay({tradeNO})` + resultCode(9000/6001/8000·6002) 正确；充值有幂等键 + pending 落盘续查。
- 微信包：`.wxml/.wxss` 48+49、`project.config.json` 齐备，走 `getRuntimeApi('wx')`/`requestPayment`，**0 个 `.axml/.acss` 泄漏**。
- 两处非问题观察：`secure-id.js` 微信包出现 `getRuntimeApi('my').getSecureRandom` 系**跨端安全随机数有意兜底链**（有 typeof 守卫，微信包内不触发，无害；如需洁癖可 `#ifdef MP-ALIPAY` 隔离）；`mini.project.json` 有冗余键 `comileType`（uni-app 生成的 `compileType` typo 重复项，IDE 忽略）。

---

## 十一、修复执行记录（本轮已完成，均本地提交、未 push）

| commit | 内容 | 验证 |
|---|---|---|
| `b193db75` | N1 `display.ts` 折扣口径反转修复 + CSV 单源/范围校验/逐行隔离 + `display-discount.test.ts` | vitest 全绿（含新增 5） |
| `109767be` | N2 `ApprovalWorkflowService` 资金类 `MONEY_BIZ_TYPES` fail-closed + `ApprovalMoneyFailClosedTest` | mvn test 全绿 |
| `534a8617` | 一致性：`MerchantSplitsView`/`CouponsView` 批量复用 `runFundReviewBatch` 逐条隔离 | tsc 通过 |
| `451cc854` | 低危：focus 一次性消费(Order/Dispute)、页签持久化、提现「扣费后实付」文案、月结未知流水 fail-loud | tsc + 相关测试 |
| `6b1a128c` | 重建 `static/admin` 产物（含上述前端改动） | 空目录全量重生成 |
| `6eb688e6` | consumer `recharge.vue` 金额单源换算 | vue-tsc EXIT=0、vitest **430 通过** |
| `250650c7` | **N2 正解版**：`approval_definition` 加 `no_self_approval` 列（V582 迁移+存量资金定义回填）、实体/DTO/映射贯通、`createTasksForNode` 读该列或 `MONEY_BIZ_TYPES` 兜底、admin 定义表单加「禁止提交人自审」开关、新增 flag 路径单测 | 后端 reactor 编译 + 审批测试 **19 全绿**、admin vue-tsc 通过 |
| `4d2f4111` | 重建 `static/admin` 产物（含审批禁止自审开关） | build 成功 |

> N2 已从「硬编码 `MONEY_BIZ_TYPES` 特判」升级为**定义级开关**（V582 迁移）：新资金流程只需在后台勾选「禁止提交人自审」，不再依赖改代码；`MONEY_BIZ_TYPES` 保留作存量兜底。**V582 迁移随部署自动执行**（Flyway），与 N1 那条数据订正 SQL（需 DBA 手动）性质不同。

**未做 / 待人工**：
- N1 历史数据订正 SQL（`manual-n1-discount-bps-fix.sql`）：写入面已核实、脚本已幂等化+含回滚，但**未在实时库执行**——由 DBA 在维护窗口按 §十一 顶部说明手动跑（备份→dry-run 抽样→UPDATE→校验→提交）。
- 复核更正：早期列的「`RoleManageView` 批量导入后未刷权限」经复核为**误报**（该 CSV 只创建角色定义、不改角色→权限映射），未改。
- 「全额退款缺 clientRefundId」经后端核对为**已回收**（确定性幂等键保证，无需前端 key）。
