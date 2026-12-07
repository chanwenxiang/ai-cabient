# 争议 UAT 种子修复（2026-12-06）

## 任务要求

### 用户原始 QUERY
> 我先看一眼这两处的实际判据和成本，再给你明确结论。
> （上一轮结论）争议 UAT 0 断言建议单独立项修；read_only 根文件系统建议单独窗口做。
> 我的建议：**先做争议种子那一批**……你说要哪个，我按这个顺序做。 是吗修吧

### 明确调整
- 用户确认“修吧”，按上一轮建议顺序执行：先修争议种子（恢复 CI 对争议 UI 的验证能力）；`read_only` 留待加固窗口。

### 需求清单
- r1（must, delivery）：新增 DB 种子夹具，直接插入争议工单 + 关联会话/订单，覆盖：运营 OPEN 工单、消费者终态“纯扣款”与“含退款”工单、商户可见终态工单。
- r2（must, delivery）：CI 在争议 UAT 前应用该夹具，消除 `dispute UAT` 与 `imp-dispute-copy` 两条 0 断言 annotation。
- r3（must, content_quality）：夹具幂等（ON CONFLICT / WHERE NOT EXISTS），生产 `seed_env=none` 时跳过，不碰业务配置表。
- r4（must, content_quality）：UAT 优先读夹具单号；夹具缺失时保持现有 SKIP/exit 2 语义，不伪造通过。

## 环境理解

- 争议 UAT：`clients/admin-vue/tests/three-end-dispute-ui-uat.mjs`，读 `.tmp/open-dispute.json`（gitignore，CI 不存在）→ exit 2。
- `imp-dispute-copy`：`clients/consumer-mp/tests/imp-dispute-copy-uat.mjs`，从 `/api/v2/disputes/mine` 发现式取终态工单，无则全 SKIP → 0 断言。
- 现有造种脚本 `scripts/create-open-dispute.ps1` 走模拟器+MQTT，CI 无此链路；云端识别引擎已退役，无 REST 等价路径。
- 后端启动时 Flyway 自动跑 `db/migration` + `db/seed`（`application.yml`），CI e2e 空库会应用 `R__seed_*.sql`；`seed_env` 在 CI 落 `local`（放行），prod 为 `none`。
- 演示账号：消费者 10001/13800138000，商户 100000002/13800138001→MCH-DEFAULT，运营 100000001/13900000001。
- 演示设备：`CAB-001`（V2，无 merchant_id）、`CAB-OTHER`（MCH-OTHER）。需为夹具设备补 MCH-DEFAULT 归属。

## 规划及进度

### 当前计划
- [x] 定位 CI 两条 annotation 根因与现有 seed 机制
- [x] 设计并落地争议夹具种子（会话/订单/工单，含 amount/refund 组合）
- [x] CI 生成 `.tmp/open-dispute.json`（或 UAT 读固定单号）并接入步骤
- [x] 本地/静态验证种子 SQL 与脚本行为
- [x] 更新 CI 注释与文档，消除误导性“无解”说明

### 未解决项与下一步
- 待 CI 实际跑一轮确认端到端（本地无法复现 e2e-h5 的 runner 环境）；若首次 CI 与预期偏差，只按实测校准基线，不上调。
- `read_only` 加固**已由他人承接**（2026-12-06 用户确认），不在本批范围、也不在本任务剩余事项内。

## 关键证据及证据分析

- CI annotation 出处：`.github/workflows/ci.yml` 第 1199、1245 行。
- 争议 UI 断言：`three-end-dispute-ui-uat.mjs` D-A03 需 OPEN 行可点详情、D-A04 需“免单并退款”按钮。
- 消费者文案断言：`imp-dispute-copy-uat.mjs` TC-IMP-025 需 `billed>0, refunded=0` 终态；TC-IMP-025b 需 `refunded>0`；TC-IMP-032 需商户可见 RESOLVED/CLOSED。
- 金额来源：`DisputeService.resolveBilledAmountCents` 优先 `payment_operation` CHARGE 完成额，回落订单金额；`resolveRefundedAmountCents` 优先退款流水，回落 `refunded_cents`。

## 工具使用与问题反馈

- 种子落点：`services/trade-service/src/main/resources/db/seed/R__seed_dispute_uat_fixture.sql`（Flyway 可重复种子，固定 ID）。
- 保护：只在 `seed_env=uat` 生效；CI e2e job 显式 `SEED_ENV: uat`。测试 profile/本地默认 local ⇒ 跳过，避免污染 IT/E2E 计数断言。
- 产物：CI 在 imp-dispute-copy 步骤固定夹具单号；dispute UAT 步骤注入 `OPEN_DISPUTE_TICKET/OPEN_DISPUTE_SESSION`；UAT 脚本支持 env 优先、`.tmp/open-dispute.json` 兜底，缺失仍 exit 2。
- 证据：seed 在真实 dev schema 上以事务方式先删后插（uat 守卫）→ 1 设备/3 会话/2 订单/2 明细/3 流水/3 工单全部成功，ROLLBACK 无残留；local 守卫下全部 0 行。
- 证据：落库后经真实接口验证 —— 商户 `/api/v2/merchant/disputes` 见 3 单（350/无退款、500/退 200）；消费者 `/api/v2/disputes/mine` 文案为「已结案：最终扣款 ¥3.50」与「已结案：扣款 ¥5.00，已退 ¥2.00」。
- 门禁：`check-flyway-seed-separation`、`check-seed-guard-scope` 均 OK；ci.yml 经 js-yaml 解析通过；两个 UAT 脚本 `node --check` 通过。
- 未跑：完整 `mvn test` 与 CI e2e-h5（环境依赖）。

## 中间产物与文档

- 本工作文档。