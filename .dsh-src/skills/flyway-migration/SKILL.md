---
name: flyway-migration
description: >-
  新增或修改 Flyway 迁移（V*.sql / R__seed_*.sql）、建表/加列/回填/权限与字典配置、审批流数据、
  唯一索引或并发防重设计时触发；也用于处理迁移编号倒挂、checksum/只增不改、MySQL→PostgreSQL 方言、
  种子分离、COMPETITOR_REF 头注释与提交前迁移门禁/preflight 报红。
---

# Flyway 迁移（AI Cabinet / PostgreSQL）
唯一源：`.dsh-src/skills/flyway-migration/SKILL.md`（DSH 专有 Skill，由 `node scripts/sync-dsh-skills.mjs` 同步到 `.dsh/skills/`，请勿直接改生成物）。

> 依据：`.cursor/rules/java-backend.mdc`、`.cursor/rules/competitor-benchmark-before-code.mdc`、
> `docs/MIGRATION_SAFETY.md`、`services/trade-service/src/main/resources/db/seed/README.md`、
> `docs/PROJECT_KNOWLEDGE.md` 迁移相关 Changelog、近期迁移（V589/V590/V591/V592/V593）与 `scripts/check-migration-safety.mjs`、`scripts/check-flyway-seed-separation.mjs`、`scripts/check-migration-immutable.mjs`、`scripts/check-migration-number-order.mjs`、`scripts/check-mysql-isms-in-migrations.mjs`、`scripts/check-migration-unconditional-delete.mjs`、`scripts/check-unique-index-nullable.mjs`。
> 业务库只有 PostgreSQL；结构/数据只许走 Flyway。不明白的业务口径先问用户。

## 1. 触发场景

- 新建表、加列/改列、加索引/约束、回填/数据修复、权限/菜单/字典/审批定义配置、新建业务表的审批流。
- 写新 `V*.sql`、改/删 `R__seed_*.sql`、迁移 checksum/编号/方言门禁报红、推前预检失败。

## 2. 位置、命名与编号

| 类型 | 位置 | 规则 |
|---|---|---|
| 结构/一次性数据修复 | `services/trade-service/src/main/resources/db/migration/V{next}__short_snake.sql` | 一次性、checksum 不可变；`V{next}` 必须 > 基线（`origin/dev`）已发布最大号 |
| 可重复种子 | `services/trade-service/src/main/resources/db/seed/R__seed_<用途>.sql` | checksum 变即重跑 ⇒ 必须幂等；`spring.flyway.locations` 已含 `classpath:db/seed` |
| 回滚说明 | 写进迁移头 `ROLLBACK:`；`db/rollback/` 仅存量 `V202_V252_rollback_notes.sql` | 单迁移回滚方案进头注释，不新建回滚脚本目录约定 |

- 先查基线最大号再定号：`git ls-tree origin/dev -- services/trade-service/src/main/resources/db/migration`（或看目录实况）；**新增号必须严格大于基线最大号**（`check:migration-number-order`）。截至 2026-12-23 最大 V593，下一号 V594（写前再核一次，别人可能已加）。
- 同版本号重复（两份 `V301` 等）`check:migration-safety` 红。历史倒挂 V398/V399/V401 < V400/V402 已存在；`spring.flyway.out-of-order: true` 常开（`check:flyway-seed-separation` 钉锚点）是兜底，**不是**新号可倒挂的许可。
- 已发布的号**不要改名/重排/改内容**：已应用旧号的库会报 `Detected applied migration not resolved locally`；改内容 = checksum 漂移。`FLYWAY_OUT_OF_ORDER: <理由>` 仅已发布倒挂兜底，命中仍打日志。

## 3. 头注释模板（照 V589/V590/V593 真实格式）

```sql
-- MIGRATION_KIND: schema            -- 纯 DDL；含数据写必须 backfill（见 §4）
-- MIGRATION_REVIEWED: yes（2026-12-23 审查事项/人：……）
-- LOCK_RISK: low                    -- low|medium|high；high 必须写 NOTES
-- ROLLBACK: 可逆——…… / 不可逆——……  -- 写清怎么回退或为何不能
-- TABLES: 表名（+1 列/新建/更新 N 行配置；不涉及业务表结构）
-- COMPETITOR_REF: CB-017, CB-091   -- 新建业务表/MIGRATION_KIND: feature 必填；或 N/A(≥12 字理由)
-- NOTES: 成因、口径、幂等门、边界（不回溯编造/历史行保持 NULL 等）
```

- `COMPETITOR_REF`：引用的 `CB-xxx` 必须真实存在于 `docs/COMPETITOR_BENCHMARK.md`；`N/A(<理由>)` 理由 ≥12 字，且文件名/内容含业务词（order/payment/refund/risk/member/coupon/inventory…）时 N/A 一律判红；每条 N/A 会打印、不静默（`check:competitor-benchmark` R5–R7）。建业务表前按 `.cursor/rules/competitor-benchmark-before-code.mdc` 先查 ≥3 家（≥1 官方一手源；台账每条含竞品做法/对照主体/证据 URL/取证日期/我们的结论）。
- `MIGRATION_REVIEWED: yes` 若命中高风险 DDL（`DROP COLUMN`、热表 `ALTER COLUMN`/`TYPE`/`SET NOT NULL`、热表非 `CONCURRENTLY` 建索引），**必须同时**有 `LOCK_RISK`、非空 `NOTES`、非空 `TABLES`；空头 `MIGRATION_REVIEWED: yes` 会被拒。热表清单（脚本内）：`cabinet_order`、`cabinet_order_line`、`shopping_session`、`payment_operation`、`device_info`、`user_account`、`user_info`、`inventory_lot`、`dispute_ticket`。
- 破坏滚动兼容的 DDL（`DROP COLUMN`/`DROP TABLE`/`TRUNCATE`/`RENAME`/`ALTER COLUMN ... TYPE`）必须 `-- ROLLING_COMPAT: breaking`，并在 NOTES 写停旧副本/兼容方案（滚动替换要求迁移先于旧副本退出仍可读）。
- 大表/危险 DDL 先过 `docs/MIGRATION_SAFETY.md` §1–§3：评估行数、在线 DDL、staging 锁等待、回滚、停写窗口；大表索引用 `CREATE INDEX CONCURRENTLY`（单独迁移，不可与事务型语句混写）；禁关 `spring.flyway.enabled` 手工并行；Flyway 在 PG 上用 advisory lock。

## 4. 只增不改 / checksum / 回填与幂等

- **已合入基线（`origin/dev`）的 `V*` 与 `R__*`**：不可删、不可改名、不可改内容（`check:migration-immutable`）。修复走新迁移。删除已应用 `R__` 的真实事故：2026-10-21 删 `R__seed_consumer_ad_banner.sql`，trade-service 崩环约 4 分钟；正解=**墓碑文件**（保留文件，内容改幂等清理 + `seed_env` 守卫，如现版 `R__seed_consumer_ad_banner.sql`）；`V134/V135` 也是改 `SELECT 1;` 而非删。
- 内容修改豁免 `-- MIGRATION_IMMUTABLE_EXEMPT: <理由>` **仅 M 开放**（须以测试库重建/flyway repair 消化 checksum 为前提，生产不适用）；D/R 硬红；未应用迁移纯重排只认 `scripts/migration-renumber-exceptions.json` 精确登记。不要用 `flyway repair` 掩盖漂移。
- **`MIGRATION_KIND` 规则**（`check:flyway-seed-separation`）：含数据写（`INSERT INTO`/`UPDATE … SET`/`DELETE FROM`/`TRUNCATE`）的 V 必须 `backfill`；声明 `schema` 却写数据 ⇒ 红；声明 `seed` ⇒ 红（种子走 `db/seed/R__seed_*.sql`）；无声明却写数据 ⇒ 红。带别名的 `UPDATE tbl alias SET` 当前正则会漏检（V591 先例），**不得依赖漏检**——有数据写就写 `backfill`。
- **幂等写法**：`INSERT ... ON CONFLICT (...) DO NOTHING/DO UPDATE`；`INSERT ... SELECT ... WHERE NOT EXISTS`（V589/V590 的审批定义/节点/字典配置）；`UPDATE` 带旧值锚点（V592：`AND dict_label='旧'`）；回填带 `NOT EXISTS(ref_type=…)` 幂等门（V413）；并发防重用部分唯一索引 + `ON CONFLICT DO NOTHING`（V590 `payload_hash`）。
- **禁止**：V 里写演示锚点（`MCH-DEFAULT`/`SKU-DEMO-*`/`WH-DEMO-*`/`CAB-001`/`1380013800[01]` 等，演示数据进 `R__seed_*`，生产 `seed_env:none` 自动跳过）；`DELETE FROM <t>;`/`TRUNCATE` 无条件整表删除（`check:migration-unconditional-delete`，基线 V545 之后；V344 清空功能配置表致会员等级回退/对账痕迹丢失）；删除前先断言并 `RAISE EXCEPTION`（V375 范例）。
- 回填 SQL 必须与 Java 取数同构；快照/回填类改动用真库 IT 或 `BEGIN…ROLLBACK` 沙箱先验行数；分批 backfill，不搞长事务。
- 新种子 `R__seed_<用途>.sql` 必须幂等（至少 `ON CONFLICT` 或 `WHERE NOT EXISTS`），禁 `TRUNCATE`/无条件 `DELETE FROM`；文件命名必须 `R__seed_<用途>.sql`。

## 5. RBAC / seed / 审批流要点

- 权限/菜单变更同步 RBAC 种子（`.cursor/rules/java-backend.mdc`：参考 `V9x__*perm*.sql`）。新增字典值：改 `packages/shared-dict/src` → 重建 tracked `dist` → `SysDictBootstrap` 同值同标签（`check:shared-dist-fresh`）；**只有改已存在行的标签才写迁移**，且每条 UPDATE 带旧值锚点（V592/V415，lessons #355/#357）。
- 审批流（V589/V590/V591）：`approval_definition` 的 `no_self_approval=TRUE`（maker-checker，禁止自审）；默认节点挂审批待办权限 `ops:approval:list`（V591 修正：原挂提交权限会在单运营时提交即 409 空审批人）；提交权限与审批权限分离；提交只落 PENDING 单，**审批通过后才落账**，驳回/未通过前库存不变；同一柜×SKU 只允许一张 PENDING 盘盈单（`uk_inventory_adjustment_pending_sku` 部分唯一索引）；货位入库同仓同内容只允许一张 PENDING 单（`uq_warehouse_inbound_bin_pending` + `ON CONFLICT DO NOTHING`）；`AdminDataManageService` 写保护表要登记新审批单表，堵通用数据管理直改 `status/payload` 绕过审批。
- 种子与结构分离只向前生效：历史 V 不动；新 `R__seed_*` 必须幂等（见 §4）。

## 6. MySQL → PostgreSQL 语法陷阱（`check:migration-mysql-isms` 全扫 `db/`）

| MySQL 写法 | PostgreSQL 写法 |
|---|---|
| `ADD COLUMN x INT COMMENT '…'` | `ADD COLUMN x INT` + `COMMENT ON COLUMN tbl.x IS '…'` |
| 反引号 `` `col` `` | 去掉；仅保留字/大小写用 `"col"` |
| `AUTO_INCREMENT`、`ENGINE=InnoDB DEFAULT CHARSET=…` | `BIGSERIAL`/`GENERATED … AS IDENTITY`；删表尾选项 |
| `ON UPDATE CURRENT_TIMESTAMP` | `BEFORE UPDATE` 触发器 |
| `ON DUPLICATE KEY UPDATE` / `REPLACE INTO` / `INSERT IGNORE` | `ON CONFLICT (键) DO UPDATE SET … / DO NOTHING` |
| `IFNULL` / `GROUP_CONCAT(… SEPARATOR ',')` / `DATE_FORMAT` / `CURDATE` | `COALESCE` / `string_agg(…, ',')` / `to_char` / `CURRENT_DATE` |
| `TINYINT(1)` / `INT(11) UNSIGNED` / `DATETIME` / `MEDIUMTEXT` / 裸 `DOUBLE` | `boolean` / `int` / `timestamp` / `text` / `double precision`（`numeric(10,2)` 合法） |
| `ADD COLUMN x … AFTER y` | 删 `AFTER`（PG 不支持列顺序） |
| `LIMIT 10, 20` | `LIMIT 20 OFFSET 10` |
| `IF(cond,a,b)` | `CASE WHEN cond THEN a ELSE b END` |
| `DELIMITER //` | `DO $$ … $$;` |
| `FORCE INDEX` / `ALGORITHM=INPLACE, LOCK=NONE` | 去掉；在线建索引 `CREATE INDEX CONCURRENTLY` |
| `ALTER TABLE … ADD CONSTRAINT IF NOT EXISTS` | 直接 `ADD CONSTRAINT`，或查 `pg_constraint` 后 `DO` 块条件执行 |

- 真实事故：V395 行内 `COMMENT` ⇒ 纯 Mockito 单测全绿，56 个 `@SpringBootTest` 在 Flyway `syntax error at or near "COMMENT"` 集体 error（lessons #328）。门禁先剥 `--`/`/* */` 注释、整段匹配（`ADD COLUMN … AFTER` 跨行）、`MIN_SQL_FILES` 防零命中假绿；`infra/xxl-job/*.sql` 是 MySQL，刻意不扫；Mapper XML/`@Select` 不在此门禁。

## 7. 唯一索引 / 并发 / 审批

- **PG 唯一索引里 NULL ≠ NULL**：可空列必须 `COALESCE(col, …)` 归一，或在部分索引 `WHERE col IS NOT NULL` 中排除；否则主流 NULL 路径完全不防重。教训：V552 `bin_id` 可空且既无 COALESCE 也不在 WHERE；V556 同型 ⇒ V565/V566 修（`check:unique-index-nullable`，扫描面=相对基线新增/改动的 `CREATE UNIQUE INDEX`）。可空性查不到证据 ⇒ fail-closed；豁免写 `scripts/unique-index-exemptions.json`（键 `<迁移文件名>::<索引名>`，`why` 非空，条目失效红）。
- 部分唯一索引谓词必须与 `ON CONFLICT` 条件**逐字一致**（含 `IS NOT NULL` 等），否则真库报无匹配索引（lessons #397）。
- 唯一索引只保证"不重复"，保证不了"余额与流水同生共死"：余额调整与流水写同一独立事务；`ON CONFLICT DO NOTHING` 后同事务查回赢家校验；不要 `catch (DuplicateKeyException)` 再查（PG 25P02）。
- 审批并发双单：`status='PENDING'` 部分唯一索引 + `ON CONFLICT DO NOTHING`（V589/V590）；`payload_hash` 用 SHA-256；审批落账前在设备锁内复核库存行仍在售（运营盘点新 SKU 除外）。
- 迁移中的 `INSERT ... SELECT` 若涉及审批节点，必须 `NOT EXISTS` 防重复插节点（V589/V590 的 `approval_node` 写法）。

## 8. 提交前必跑门禁与 preflight（命令已对照 `package.json`/脚本）

| 门禁 | 命令 | 覆盖 / 接线 |
|---|---|---|
| 迁移安全 | `pnpm check:migration-safety`（或 `node scripts/check-migration-safety.mjs`） | 新增 V 的高风险 DDL/评审头/重复号；preflight + CI build 早段；**不在聚合链** |
| 种子分离 | `pnpm check:flyway-seed-separation` | 新增 V/R 的 `MIGRATION_KIND`、幂等、演示锚点、`out-of-order` 锚点；preflight + CI；**不在聚合链** |
| 不可变 | `pnpm check:migration-immutable` | 基线 V/R 的 M/D/R；preflight + CI；**不在聚合链** |
| 编号顺序 | `pnpm check:migration-number-order` | 新增号 > 基线最大号；preflight + CI；**不在聚合链** |
| MySQL 方言 | `pnpm check:migration-mysql-isms` | 全 `db/` 方言；聚合链 `part1` + CI 早段 |
| 无条件删除 | `pnpm check:migration-unconditional-delete`（+`-negative`） | V545 后 `DELETE FROM <t>;`/`TRUNCATE`；聚合链 `part1` |
| 唯一索引可空 | `pnpm check:unique-index-nullable` | 新增/改动 `CREATE UNIQUE INDEX` 的可空列；聚合链 `part2` |
| 竞品引用 | `pnpm check:competitor-benchmark` | 新表/feature 的 `COMPETITOR_REF` 与台账结构；聚合链 `part1` |
| 全链 | `pnpm check:audit-gates`（本机 `pnpm check:audit-gates:local`） | 以上聚合项 + 其余门禁 |
| 推前预检 | `node scripts/pre-push-ci-preflight.mjs`（`pnpm preflight`） | 默认档含 migration-safety / flyway-seed-separation / migration-immutable / migration-number-order + 聚合链；不跑 `mvn`/e2e |

- 基线 diff 门禁默认 `MIGRATION_BASE_REF=origin/dev`（`check-migration-number-order`/`-immutable` 会回退 `origin/main`/`dev`）；先 `git fetch` 让 `origin/dev` 新鲜。CI push 事件 `origin/dev==HEAD` ⇒ 变更集空，真正的咬合点是推前预检；不要因 CI 绿就认为编号/不可变已验。
- 本机可逐条 `node scripts/check-*.mjs` 直跑（避开本机 pnpm 的 script-shell 问题）；先跑测试/夹具：`node scripts/check-migration-safety.test.mjs`、`node scripts/check-flyway-seed-separation.test.mjs`、`node scripts/check-migration-number-order.test.mjs`、`node scripts/check-mysql-isms-in-migrations.test.mjs`、`node scripts/check-unique-index-nullable.test.mjs`。
- 提交前清单：
  - [ ] 号 > 基线最大号；未改任何已合入基线的 V/R；无重复号。
  - [ ] 头注释齐全：`MIGRATION_KIND`（有写=backfill）、`MIGRATION_REVIEWED`、`LOCK_RISK`、`ROLLBACK`、`TABLES`、`COMPETITOR_REF`、`NOTES`；高风险 DDL 已配齐并有 staging 锁等待证据。
  - [ ] 回填幂等（`ON CONFLICT`/`WHERE NOT EXISTS`/旧值锚点）；无演示锚点、无条件删除/TRUNCATE；种子走 `R__seed_*` 且幂等。
  - [ ] 无 MySQL 方言；可空列唯一索引已 `COALESCE` 或 `IS NOT NULL`；`ON CONFLICT` 与索引谓词一致。
  - [ ] 审批定义 `no_self_approval=TRUE`、节点权限分离、新审批表进写保护；RBAC/字典/审批配置 seed 与迁移不重复。
  - [ ] 已跑：对应门禁 + `pnpm check:audit-gates`（或 local）+ `node scripts/pre-push-ci-preflight.mjs`；需要真库验证时跑对应 `*SqlIT`/空库 Flyway 重建（`mvn -B verify -pl services/trade-service -am`，需 Docker）。
