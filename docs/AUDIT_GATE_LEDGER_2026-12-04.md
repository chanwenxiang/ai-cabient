# 审计缺陷门禁可行性台账（2026-12-04）

> 面向 `docs/CODE_REVIEW_2026-12.html`（13:29 版）。回答一个问题：**这 199 条里哪些能落门禁、怎么落、哪些落不了。**
> 本台账按「族」组织 —— 同族缺陷共用一条判据，199 条不需要 199 个门禁。

## 0. 基线：先说 199 这个数

独立清点 HTML 正文（不是数编号，P2/P3 大多只有表格行）：

| 级别 | 报告声称 | 正文可清点 | 差异 |
|---|---|---|---|
| P0 | 4 | **4** | — |
| P1 | 38 | **38** | 39 条 − P1-7（实测降 P2） |
| P2 | 90 | **89** | 少 1（§13 声称 +8，正文 7） |
| P3 | 67 | **58** | 少 9（§9.5 少 2、§13 少 2、§14 正文无清单少 5） |
| 合计 | 199 | **189** | **10 条对不上账** |

**两个结构问题，比数字差 10 更挡路：**

1. 🔴 **P2/P3 无全局唯一编号** —— 「P2-5」在报告里至少三义（§04 表第 5 条 / §10.3 表第 5 条 / §14.3 表第 5 条）；§14.6 引用的「P2-2/P2-6/P2-7」是 §14.3 行号，§13.1 引用的「见 P2-5」又指回 §04。**没法登记台账，也没法追踪闭环。**
2. **约 30 条 P3 只有一句话概括、无文件:行号**（§10 的 6+7、§11 的 6、§12 的 3、§13 的 3、§14 的 5）—— 修不了，也写不出判据。

⇒ **本台账按族给判据，不做逐条一对一映射**；逐条闭环需要审计方先补全定位与全局编号。

## 1. 门禁四分类

| 类 | 含义 | 判据形态 | 失败成本 |
|---|---|---|---|
| **A 静态门禁** | 扫源码 / XML / 配置 / 迁移文本即可判定 | `scripts/check-*.mjs` + 真实文件注入自检 | 低，可进 CI |
| **B 运行时断言** | 需要真库 / 并发 / 渠道桩 | 集成测试（`*IT`）或巡检项 | 中，需夹具 |
| **C 需制度前置** | 代码怎么改取决于业务签字 | 会议纪要 + 清单签字 | 阻塞项 |
| **D 不可门禁** | 仓库外 / 厂商侧 / 需压测 / 纯风格 | 人工评审或一次性修 | — |

**A 类的硬门槛（教训 #84①）：** 扫源码前必须 `maskComments()`（等长空格保行号）；判据贴真实责任边界而非 grep 关键字；自检必须用**真实文件注入**而非手写小样本。本仓机械 grep 假阳性率 >90%（报告 §13.4 自证）。

## 2. 族台账

### G1 资金表 / 权限闸一致性 —— **A 类，已落 2 条**

| 覆盖 | 状态 |
|---|---|
| P0-1 运营 2FA 绕过 | ✅ 已修 + `check-p0-invariants` 规则 1 |
| P0-2 通用通道可改资金表 | ✅ 已修 + 规则 2（含 `wallet_account` 缺口已补） |
| P1-36 `replaceUserRoles` 无目标超管保护 | ✅ 已修 + `OpsRbacSuperAdminProtectionTest`（8 条） |
| P1-27 租金账单无设备范围校验 | 待修 |
| P1-35 调整单审批按钮无 `v-hasPermi` | ✅ 已修（按钮加指令 + 确认框补齐毛额/平台/商户三项） |
| P2-13 月结单「生成」零权限门闩 | 待修 |

**判据草案（一条门禁钉整族）：**
- 任何签发运营会话的登录入口，方法体内必须出现 `OperatorAuth.isOperator` / `requireOperator`。
- 任何带设备/仓库维度的账单服务，构造函数必须注入 `MerchantScopeService`（P1-27 靠这条）。
- 角色变更的三条同级入口（`replaceUserRoles` / `doDisableOperator` / `resetOperatorPassword`）必须共用同一个「目标超管不可被非超管改写」断言 —— 报告已证前两条有、第三条漏。
- 前端写按钮：先收口三套权限表达（`v-hasPermi` / `hasPerm` / `CrudTable action.perm`），再上 lint；**不收口就上门禁必然假红**（报告实测 164 候选 → 真实空白仅 1 处）。

**已有范本：** `check-ledger-immutability`（钉 `deleteRow` 推导式保护）、`check-admin-write-perm-codes`、`check-permission-matrix`、`check-ops-device-scope`。

### G2 口径单源（营收 / 收益 / 销量 / 退款）—— **A 类，性价比最高**

| 覆盖 | 状态 |
|---|---|
| P1-38 商户收益不排 `VOIDED` | ✅ 审计方已修 + `check-revenue-split-status-single-source` |
| P1-24 营收四套口径 | 待修（需先定 `RevenueCaliber`） |
| P1-39 日毛利锁固化不可回溯 | 随 P1-24（加 `formula_version`） |
| P1-30 销量无状态过滤 | 待修 |
| §14.3 七条 P2、§14.4 七组「两套写法」 | 待修 |

**判据草案：** 同一语义的多处 `SUM`/`CASE` 必须引用同一常量或同一 SQL 片段；历史无状态入口必须连同 Java 接口一起删除（删口径必须删入口，教训 #62）。

**已有范本（两个，都验证过能红）：** `check-payment-net-types-single-source`（258 行，教训 #326）、`check-revenue-split-status-single-source`（审计方新写，含反例自检）。

**🔴 负面结论：跨口径运行时断言现在做不了。** 「收益口径 == 结算单合计」会恒假 —— `MerchantSettlementBillService:182-186` 只计 `LEDGER_ONLY`，与收益口径**合法不等**；硬上会让巡检长期误报。必须先定 `RevenueCaliber`（P1-24 第 1 步）才能加。报告 §14.8 已自行论证，与本判断一致。

### G3 幂等键 —— **A（键形态）+ B（并发）**

覆盖：P0-3（✅ 已修，仅单测）、§04-17 `CommandTracker` 归属、§04-18 门磁去重先看后写、§10.2-2 争议改单无幂等键、§11.2-5 `warehouse_movement` 无幂等键、§10.3-3 渠道费键含随机段。

**判据草案：** 幂等键不得仅由单一不可变 ID 派生 —— 必须含「意图指纹」（金额 / 切片号 / 客户端请求号）之一。键形态可静态扫；「同键是否真去重」需 IT。

**已有范本：** `check-charge-idem-session-scoped`、`check-retry-window`、`check-window-limit-honesty`。
**⚠️ 已有反例：** `PaymentServiceTest:303-304` 曾把缺陷键钉成期望值 —— 门禁判据要能识别「测试替缺陷背书」这种形态。

### G4 事务 / 锁边界 —— **A 部分（已有门禁）+ B**

覆盖：P1-3 一致性修复 `@Transactional` 包渠道退款、P1-22 订单先 PAID 后扣款、P1-23 演示零元结案自锁、P1-37 锁在提交前释放、§04-1/2/5 事务先开锁后取、§13.1 三条（`selectList(null)` 全表扫、已发布公告静默改写、分布式锁事务内释放）。

**判据草案：**
- 渠道 HTTP / 远程调用不得出现在 `@Transactional` 方法体内 —— **已有 `check-tx-boundary-channel-call`**。
- 分布式锁 `unlock` 必须在 `afterCompletion` / `TransactionSynchronization` 内 —— **可扩 `check-charge-trace-after-commit`**。
- `@Transactional` 内不得出现 `selectList(null)`（无 WHERE 全表扫）。
- 状态写入必须走条件 `UPDATE ... WHERE status=<快照态>`（教训 #87）—— **已有 `check-status-cas` / `check-status-write-cas`**。

**只能 IT 的：** P1-22（charge 抛 502 → 断言无 PAID 且有 FAILED 痕迹）、P1-23（报告承认未在真库复现）、P1-37（并发申诉撞主键）。

### G5 迁移纪律 —— **A 类，全族可扫**

覆盖：P1-6 V344 生产整表 DELETE、P2-8 `out-of-order` + 编号倒挂、P2-9 `MIGRATION_KIND` 覆盖率 0%、§10.3-6 唯一键被降级为普通索引、P3-1 空壳迁移、P3-2 改已应用迁移、P3-7 引用了从未落地的 seed-guard-scope 门禁、P3-8 文档数字漂移。

**判据草案：** 迁移禁 `DELETE FROM <表>` 无 WHERE；新迁移号必须 = max+1；每个迁移头必须有 `TABLES` / `COMPETITOR_REF` / `ROLLBACK`；迁移正文引用的 `check:*` 脚本必须真实存在。

**已有范本：** `check-migration-number-order`、`check-migration-immutable`、`check-mysql-isms-in-migrations`、`check-competitor-benchmark`。
**已核实：** 报告 P3-7 属实 —— `scripts/` 下**没有** `check-seed-guard-scope.mjs`，`package.json` 也无对应命令；`V497:18` 引用的这个门禁从未落地（要么补脚本，要么删掉这条治理承诺）。

### G6 配置 / 密钥 / 部署 —— **A 部分 / D 部分**

| A 类可门禁 | D 类不可门禁 |
|---|---|
| N2 脚本开头必须 `flock` | N1 部署失败自动回滚（需流程/蓝绿决策） |
| N3 禁 IP 字面量 + `StrictHostKeyChecking=yes` | N4 宿主 vhost 与 TLS（不在仓库） |
| Redis 口令进容器 argv、xxl-job 口令进命令行、MinIO root 凭据 | 镜像 digest 传递（需改构建链） |
| `.dockerignore` 与 `.gitignore` 口径必须一致 | 换机重建被 gitignore 文件卡死（需运维流程） |
| N6 模拟器禁把 token 打进 stdout | N5 模拟器与真机不同源（厂商固件行为） |

**已有范本：** `check:prod-env-secrets`、`check:env-placeholders`、`check-compose-image-tags`、`check-deploy-compose-chain`、`check:htpasswd-untracked`、`check:backup-offsite`。

### G7 前端资金类按钮 —— **A 类，但有前置**

覆盖：P1-33/34/35、§12.1 十二条 P2、§13.2 两条局部风险。

**判据草案：** 批量资金动作的确认框必须含合计金额（`ElMessageBox.confirm` 模板里出现 `totalCents` / 合计）；写按钮必须有权限表达；金额输入必须有 min/max/精度。

**🔴 前置：** 报告实测「权限表达三套并行」是 164 个假阳性的全部来源。**先收口成一套，再上门禁**，否则门禁一上线就红一片然后被人关掉。

### G8 会话 / 认证 —— **A 部分 / B / D**

覆盖：P1-9 会话无绝对上限、P1-10 改密封禁不吊销会话、P1-11 内部 API 单钥 + 空 CIDR、§04-13 换绑无 step-up、§04-14 TOTP 可重放、§04-15 登录锁定可定向锁死他人。

- A：`§04-14` TOTP 必须持久化 `last_used_step`；`§04-13` 敏感操作必须 step-up。
- B：P1-10 改密后旧 token 必须 401；P1-9 断言存在绝对上限。
- D：登录 IP 限流（网关层，仓库外）。

### G9 设备接入 —— **B 为主 / D**

覆盖：P1-12 设备令牌仅凭 SN、P1-13 依赖不可用当认证失败、P1-14 WS 无入站限流、P1-15 `SingleInstanceGuard.renew` 语义反、§04-16~20（OSS 预签名越权、CommandTracker 归属、门磁去重、MQTT cleanSession、消息体无上限）。

- A：MQTT / WS 必须显式设消息体上限；发布端必须 `cleanSession(true)`；`renew` 必须用「仅当持有时续期」的 Lua 语义。
- B：P1-12 令牌签发必须校验「已绑定 + 已激活」；P1-13 mock trade 500 断言不踢连接。
- D：真机固件行为。

### G10 库存 / 仓库 —— **A 部分 / B**

覆盖：P1-28 盘点差量基准错位、P1-29 盘点自审自批、P1-30 销量口径、P1-31 `warehouseId` 空白回退、P1-32 建议→任务不防重、§11.2 十条 P2。

**判据草案：**
- 空白 `warehouseId` 必须 fail-closed，不得回退「任意 ACTIVE 仓」。
- 盘点「完成」与「过账」必须不同人，domain 必须有 `approved_by`。
- 库存数量变更必须写流水（**已有 `check-inventory-sku-ledger`、`check-warehouse-movement-dict`、`check-stocktake-chain`、`check-outbound-remainder-ledger`**）。
- B：P1-28 需 IT（建单 → 期间发货 → 过账，断言总账等于实物）。

### G11 渠道「结果不确定」—— **B 类**

覆盖：P1-1 渠道退款 UNKNOWN 当已退、P1-2 支付宝异常无条件回补、P1-4 退款无上限校验、P1-5 微信分账 UNKNOWN 当失败。

**判据草案：** 渠道返回 UNKNOWN / 2xx 缺 status 时不得记账。只能 IT（渠道桩）+ 已有 `check-callback-endpoint-contract`、`check-charge-trace-after-commit`、`check-channel-id-stability` 辅助。

### G12 纯风格 / 文档 / 一次性修 —— **A 可扫但低价值**

覆盖：§05 十八条 P3、§9.5 十五条 P3、§10 十三条、§11 六条、§12 三条、§13 三条、§14 五条（约 63 条）。

多数可静态扫（组件行数、`test:ci` 是否含 vitest、文档数字漂移、镜像未钉 digest），但**收益远低于前 11 族**。建议：只挑「会导致误判」的少数几条（`test:ci` 不含 vitest ⇒ 本地误判「测过了」；文档数字漂移 ⇒ 误导后续审查），其余一次性修。

## 3. 明确落不了门禁的

| 项 | 为什么 |
|---|---|
| §15.2 资金表清单签字 / 独立权限点 / 双人确认 / 审计不可变 | 业务签字，代码没有验收标准 |
| N4 宿主 nginx vhost、TLS/HSTS、云安全组 | 不在仓库 |
| N5 模拟器与真机不同源、将邑固件行为 | 厂商侧 |
| 运行态并发（锁序、死锁窗口） | 需压测，且不应在环境内做写操作 |
| `cabinet_order` 是否该写保护 | **与既有 `MUST_STAY_MANAGED` 决策冲突**，待签字（见 G1） |
| proto 字段漂移 | 门禁只比 oneof 名集合；要钉字段需先定契约策略 |

## 4. 落地顺序（按性价比）

1. **G2 口径单源** —— 范本已有两个、判据最清晰、报告已实测出 500 分差额。P1-24 定 `RevenueCaliber` 后一次性收口。
2. **G5 迁移纪律** —— 全族可静态扫，成本最低，且防的是「上线当场炸」。
3. **G1 资金表/权限闸** —— P0 已落，继续吃掉 P1-36 / P1-27 / P1-35 / P2-13。
4. **G4 事务/锁边界** —— 大部分已有门禁，扩判据即可。
5. **G7 前端资金按钮** —— 收益高（多数是补一行模板），但必须先收口权限表达。
6. **G3 / G8 / G9 / G10 / G11** —— B 类为主，按修复节奏配套。
7. **G12** —— 只挑会造成误判的几条。

## 5. 已落地（本轮）

| 门禁 | 覆盖 | 验证 |
|---|---|---|
| `scripts/check-p0-invariants.mjs` | P0-1 / P0-2 / P0-4 | 正向绿；**真实文件注入 7 个反例全部判红**（含注释假绿、单列外键、写闸退回删除判据、`wallet_account` 移出清单、字面量骗判据） |
| `AdminDataManageWritePolicyTest` | P0-2 写保护边界 | 6 条，双向对账（该挡的挡住 / 不该挡的不误伤） |
| `OpsRbacSuperAdminProtectionTest` | P1-36 目标超管保护 | 8 条，反射直调 private 方法避开 20 依赖链路；含「非超管授予 ADMIN 仍 403」防回归 |
| `RiskControlAutoBlacklistLockScopeTest` | P1-37 锁释放时机 | 5 条；**注入缺陷（还原成方法结束即释放）后主判据判红**，已还原并 md5 校验一致 |
| `check-revenue-split-status-single-source.mjs`（审计方） | P1-38 | 已接 CI 两段 + 聚合链 |

**已修复（14:3x，我方接手审计方未提交的改动并补完）：** P1-33 / P1-34 / P1-35（前端三个资金按钮，确认框补合计与三项金额、审批按钮补 `v-hasPermi`）、P1-36（角色变更目标超管保护）、P1-37（锁释放挂 `afterCompletion`）。前端 `vue-tsc --noEmit` 通过。

**门禁纪律（本轮踩过的坑）：**
- 不 mask 注释 ⇒ 守卫注释掉仍报绿（已实测）。
- `methodBody` 用「4 空格缩进的 `}`」截断 ⇒ 缩进一变就退化成截到文件尾，判据被同文件其他方法掩护（已改为花括号配平）。
- mask 字符串字面量后，表名字面量查不到 ⇒ 需按判据类型分「只 mask 注释」与「mask 注释+字符串」两个视图。
- 自检注入用 `.replace` 非全局 ⇒ 只替换了注释里的第一处，SQL 语句原封不动，判据假绿（已改全局）。
