# AI Cabinet 代码审查（2026-12-04）

## 任务要求

### 用户原始 QUERY
> 那你先审查这个文件夹下 的代码，只做审查不做修改

### 明确调整
- 2026-12-04 14:16 用户：「你审查 bug 代码更好一点，我让他修你发现的问题；你先不修了，继续审查没覆盖的代码」→ 新增 r17：**恢复纯审查模式**（不改任何业务代码），本轮扫「营收/金额取数点全集」这一未覆盖横切面，产出可定位清单与口径分歧。
  → 交付：报告新增章节 + 对话结论；发现的问题交给他方修复。
- 2026-12-04 14:12 用户转来外审意见（P0-2 漏 `wallet_account`、门禁三处假绿、8 处缩进顶格），要求：**先核实、成立则不由我修（交接给他方），我只继续审查代码**。新增 r16。
  → r2 重新收紧：**恢复只审查不修改**（本轮未动任何业务代码，仅写报告）。
- 2026-12-04 14:08 用户「按上面 1-3 继续」→ 新增 r15：修 P1-36（RBAC 目标超管保护）、P1-37（拉黑锁早于提交）、P1-33/34/35（前端合计与权限），并为可静态判定的补门禁。
- 2026-12-04 13:46 用户「好的，按照你的推荐做吧」→ 新增 r14：同批修 **P0-3**（充值直退路径固定幂等键）+ 同步修正 `PaymentServiceTest` 中把该缺陷写为期望值的断言，并补一条回归测试（不同金额的部分退款必须产生不同幂等键）。
- 2026-12-04 13:33 用户「好的做吧」→ **r2（只审查不改代码）在本次范围内解除**：授权落地 P1-38 第 1 步（收益查询加有效状态集、提成单源常量）+ 防复发门禁。新增 r13。
  → 范围边界：**不动 P1-39**（日毛利锁需等 P1-24 的 RevenueCaliber）、不重构其他 mapper、不改业务语义。
  → 交付：改后回归报告与工作文档，并在库上做只读自证（收益 1050 → 550）。
- 2026-12-04 13:23 用户「三件事审查 你的推荐呢」→ 新增 r12：对 P2-14（.tmp 凭据）/ P0-1·P0-2 制度前置 / 测试体系三件做定向复核，并给处置推荐（写入报告 §15，仍不改代码）。
- 2026-12-04 13:17 用户「按你的推荐做，还有需要补充审查的吗」→ 新增 r10：把 P1-38 / P1-39 的修复方案与执行顺序固化到报告（**补丁方案形式，仍不落盘代码**）；新增 r11：判断剩余需补审面并给结论。
  → r2 依旧有效：仅交付文档性修改（§14.7 / §14.8），未动任何业务代码。
- 2026-12-04 12:13 用户同意按建议补审：**结算与账单域**（建议 ①），沿用同方法：先证版本一致 → 代码深审 → 回数据库核事实。
  → 新增 r9：补审结算与账单域（settlement bill / platform fund / fee ledger / payee 及其 Controller）。
  → 交付载体不变：更新同一份 HTML 报告（新增章节）并重新导出。
- 2026-12-04 12:08 用户要求：① 把剩下三个待确认项收口；② 给出「是否还需再审查其他未覆盖项」的判断。
  → 新增 r7：收口 `member.total_spent` 口径 / EMQX 运行态 ACL / 关键字 IP 限流。
  → 新增 r8：基于现有覆盖度，给出继续审查的建议与优先级（不是全量续审）。
- 2026-12-04 11:51 用户补充：① 要求把报告中“未覆盖/待确认”的部分尽量补上；② 授权连接数据库；③ 告知代码在服务器上，该环境被称为“模拟生产的测试环境”。
  → 新增 r5：补齐未覆盖项（未审模块、更低级别问题的抽样）。
  → 新增 r6：可连接服务器数据库做**只读**验证，用于坐实 P0/P1 的“是否已发生”与量化偏差。
  → r2 仍然有效：依旧不修改任何代码。

### 需求清单
- r1（must / content_quality）：对当前工作目录 `D:\ai-generated code\ai-cabinet` 下的代码做代码审查，产出可定位到文件与行号的问题清单，覆盖正确性、安全、并发/事务、性能、可维护性。
- r2（must / delivery）：**只审查，不修改任何代码**。不得编辑、格式化、重命名、删除工作区文件（除本审查文档与报告产物外）。
- r3（must / content_quality）：审查结论须有源码证据支撑，区分"确认问题"与"待确认/推测"。
- r4（ideal / content_quality）：给出按严重级别排序的问题分级与修复建议。

## 环境理解

- 仓库：多模块 monorepo。Java 17 / Spring Boot 3.5.16（services）+ pnpm workspace 前端（clients/packages）。
- 规模（排除 node_modules/target/.pnpm-store）：Java 2157 文件（main 1491，test 602+），trade-service 约 259k 行、common 约 10k 行、jiangyi-gateway 约 9.3k 行、device-service 约 4.3k 行；TS 330、Vue 232、JS 148、Python 70、SQL 557。
- 模块：services/{trade-service, device-service, jiangyi-gateway, common}；clients/{admin-vue, consumer-mp, merchant-mp, alipay-mp-shell}；packages/shared-*；edge/device-simulator；proto/cabinet.proto；infra；scripts（门禁脚本）。
- 工作区 git 状态：干净（`git status --short` 无输出），HEAD = 4ecf9c4c。
- **服务器环境（已实测确认）**：`120.25.246.179`，SSH root + `~/.ssh/aicabinet-prod.pem`，部署目录 `/data/apps/ai-cabinet`，部署包命名 `prod-src-{sha}.tar.gz`。
- **审查对象与部署代码一致性（已证）**：最新部署包为 `prod-src-4ecf9c4c7d766675f283ce3c62bd48a0ea9e3d2a.tar.gz`，与本地 HEAD 同 SHA；抽取 5 个关键文件比对，其中 4 个 Java 文件去 CR 后 md5 与服务器逐一致（本地 CRLF 导致原始 md5 不同），SQL 文件 md5 直接一致。→ 本报告的结论可直接映射到该环境。
- **数据库可达（已证）**：服务器 `ai-cabinet-postgres-1` 为 PostgreSQL 16.16，可用 `docker exec ... psql -U aicabinet -d aicabinet` 本地管道连接，无需密码。
- 运行形态：trade-service 双实例 + trade-lb、jiangyi-gateway、device-service、EMQX、MinIO、Redis、xxl-job、Prometheus/Grafana/Loki/Tempo 均在运行；主机 4 核，load ~0.8（审查时恰好有一次部署，容器刚重启）。
- 本地另有 docker 开发栈（postgres 15433 / trade-service 18080），非本次验证对象。
- 已知约定：仓库自带 .cursor 规则（资金/状态机纪律、CI 门禁、竞品对标、活文档）。

## 规划及进度

### 当前计划
- [x] 探查仓库结构与规模，确认审查范围可分层
- [x] 架构与工程配置审查（模块边界、依赖与版本、CI/门禁脚本、启动校验、配置安全）
- [x] 资金与交易链路深审（trade-service：支付、分账、提现、券、一致性、状态机、事务）
- [x] 设备与接入链路深审（device-service MQTT、jiangyi-gateway token/WS/OSS、幂等与并发）
- [x] SQL 迁移与数据一致性审查（实际 534 个 Flyway 脚本，非 557）
- [x] 前端审查（admin-vue、consumer-mp/merchant-mp、shared 包）
- [x] 横切安全审查（认证鉴权、越权、CORS、输入校验、敏感信息）
- [x] 汇总分级问题清单，产出审查报告（HTML）
- [x] 验证服务器部署代码与审查对象同版本
- [x] 数据侧只读验证（已完成，含 1 条自查纠错）
- [x] 补齐未覆盖模块：vision-service 与 android-app 已退役（无需审）、device-simulator、infra/部署、proto、测试有效性

### 未解决项与下一步
- **当前状态（2026-12-04 14:05）**：P0-1 / P0-2 / P0-4 已修并配门禁；P0-3 只修了幂等键一半（状态机三件事未动）；P1 38 / P2 90 / P3 67 未动。报告新增 §16 记录本轮落地与验收。
- **待用户决定/未做**：① 本次改动**未提交 git、未发布**；② P0-3 后半需先补三条回归测试再动状态机；③ P2-14 与 §15.2 需人工决策。P1-38 第 1 步已落地并在库上自证（`unfiltered=1050` → `earned=550` = 结算单口径），编译与 4 条单测通过，新门禁正反用例均绿；报告已更新至 §15 并导出。
- **待用户决定/未做**：① 本次改动**未提交 git、未发布**（工作区：5 改 + 4 新文件），需确认提交信息与发布窗口；② P1-39 随 P1-24；③ P0-1/P0-2/P0-3 未动（P0-2 需先定制度）；④ `.tmp/` 凭据未清理（需人工轮换决策）。
- **发布后必须回看**：商户工作台「累计收益」应从 1050 变 550；「本月已结算」仍可能为 0（`SUCCESS` 单态口径，属 P1-24 范围，不是本次引入）。
- 本阶段已完成：环境一致性已证、数据侧只读验证已做、四个模块已补审、报告已更新至 §09 版。
- 三项待确认**已全部收口**：total_spent = 净额口径无偏差（P1-7 降 P2）；EMQX 运行态 ACL 与仓库逐字节一致（撤销疑虑）；网关与应用层均无 IP 限流（坐实）。
- 继续审查建议已写入报告 §9.9：不主张全量续审，建议补三处（结算/账单域、仓库/补货域、前端资金类按钮），首推结算与账单域。
- 第四轮（结算与账单域）已完成，结果写入报告 §10。
- 2026-12-04 13:00 用户要求：扫 `resources/mapper/*.xml` 里的 SUM / CASE WHEN 口径（上一轮判定为「唯一未被任何一轮覆盖的横切面」）。
  → 新增 r13：全量扫 Mapper XML 的聚合口径，重点判「同一语义多套 SUM/CASE」与「Java 侧手写副本与 XML 是否一致」，产出可定位到 XML 行号的清单。
- 2026-12-04 12:44 用户要求：「继续往更边缘扫」，并由其他 AI 改代码。
  → 新增 r12：对剩余边缘面（未读业务服务、67 个 admin 页面、tools/testdata、全库横切模式）做**广度扫描**，以「模式 × 命中数 × 代表位置」呈现，不逐个深审、不堆长清单。
  → r2 继续有效：本轮仍不修改任何代码；补丁方案只作为交付物，由其他执行方落地。
- 2026-12-04 12:28 用户回复「按你的推荐继续」：沿用上轮推荐顺序 → ① 先把 P1-22 / P1-24 的处理方案做到可执行粒度（**仅出补丁方案，不落盘**，因 r2 仍有效）；② 继续审建议 ②（仓库/补货域）与建议 ③（前端资金类按钮）。
  → 新增 r10：为 P1-22 / P1-24 给出最小改动补丁方案（文件:行号 + 改法 + 回归点），不修改工作区代码。
  → 新增 r11：补审仓库与补货域、前端资金类按钮。
- 第六轮（广度扫描）已完成并写入报告 §13：剩余 311 个业务服务、87 个前端页面、tools/testdata/.tmp、全库横切 grep。
- 结论：边缘面**未发现新 P0**；四类高危模式（SUM 无状态过滤、事务内远程、缺幂等创建、敏感日志）全零命中。新增 P1 2 条（RBAC 目标超管无保护、拉黑锁早于提交）、P2 8 条、P3 5 条。
- 方法学发现：机械 grep 在本仓假阳性率 >90%（命中 94/115/24 多为注释与 import）；子代理报的「金额浮点 6 处」至少 2 处是正确实现（`AdRevenueSyncService:195` 是正面样板）。已写入 §13.4。
- **最重的一条与代码无关**：`.tmp/` 存 15 份生产源码包(3.88GB) + 可能仍有效的会话 cookie/JWT + 完整 pg_dump，无访问控制（P2-14）。
- 第七轮（Mapper XML 口径）已完成并写入报告 §14：80 个 XML 中 **9 个含聚合**（7 个含 `SUM`/`CASE WHEN`、2 个仅 `COUNT`：DisputeTicket、ShoppingSession），**合计 974 行**逐行读完 + Java 侧 @Select 对照 + 回库量化。
  - 2026-12-04 13:1x 复核修正：报告原写「8 个含聚合、855 行」为计数错误，已按机械清点（`grep -cE 'SUM\\(|CASE WHEN'` 逐文件）改为 9 个 / 974 行；同处「其余 72 个 mapper」随之改为 71 个。
  - 复核确认原结论仍成立：全仓 XML 中 `payment_operation` 仅出现 1 次，是 `CabinetOrderMapper.xml:117-124` 的 `cabinet_order.payment_operation_id` 回填列，**无任何聚合以 `payment_operation` 为数据源**（已 grep 全部 80 个文件）。
- **巡检正交（新证，写入 §14.7）**：20 项巡检全是「同一口径内部守恒 + 存在性」，无一项校验「该口径排除了什么」；`finance_margin` 在巡检代码中零命中；`checkRevenueSplitSumConsistency`（`DataConsistencyService.java:952-960`）自身也排除 `VOIDED`（`:957`）。→ P1-38/P1-39 属「永远不会变红」类，与巡检设计目标正交。
- **第 8 类（Java 内联 SQL）定向抽验：干净（写入 §14.6 边界）**：27 个含 `@Select` 文件里 6 个带聚合，逐一看：`PaymentOperationMapper`（净现金流/渠道费/充值退款三条均 `status='COMPLETED'` + 带符号 CASE）、`PlatformFundFlowMapper:22,26`、`OrderSplitReturnLegMapper:62,69`（SUCCESS 与 open 互补）、`PurchaseOrderLineMapper:21`（`o.status IN ('CREATED','PARTIAL_RECEIVED')`）、`WarehouseInventoryMapper:90`（`quantity > 0`）——**无口径缺陷，Java 侧比 XML 侧干净**。
- **跨服务口径不存在（边界收窄）**：`device-service` / `jiangyi-gateway` 的 Java 源码中无任何 SQL 字符串（无 mapper、无 `JdbcTemplate`），取数全经 trade-service API。`JdbcTemplate` 只出现在 trade-service 的 9 个服务类（`AdminDataManageService` / `DataConsistencyService` / `DeviceIdRenameService` / `DisputeAutoWaiveScheduler` / `GrowthLogArchiveScheduler` / `OpsAuditQueryService` / `SmsDeliveryProbeScheduler` / `SysDictBootstrap` / `TallyLedgerService`）。
- **P1-38 爆炸半径确认**：`sumMerchantCentsByMerchantIdIn` / `...Since` 的调用点只有 `MerchantWorkbenchQueryService.java:141,143`（商户工作台「今日/累计收益」）；正确口径的 `sumSuccessMerchantCentsByMerchantIdInSince` 被 `MerchantFinanceService.java:210` 与 `MerchantWorkbenchQueryService.java:151` 使用。→ **同屏两个卡片口径冲突，展示层矛盾、非资金错误**。
- **P2-14 被推翻（重要纠错，已改写 §13.4 与新增 §15.1）**：17 个 token 文件的 JWT `exp` **全部早于当前**（最晚 2026-12-02 02:33）；`db-dev-20261201*.sql.gz` 是 **dev 库**（2 份×1.5 MB）非生产；源码包 18 个非 15 个。→ 定性从「活凭据可冒用」降为「过期票据 + 信息暴露」。上一版依据只是文件 mtime，未解码 `exp`。
- **未确认项**：`.tmp/admin-auth.json` 存 `cookies`/`origins` 数组，是否含 7 天宽限 refresh 票据无法用 `exp` 判定；且 P1-10 已证改密/封禁均不吊销会话 → **唯一有效下线手段是轮换会话签名密钥**。
- **制度前置证据**：`AdminDataManageController.java:31` 挂 `/api/v2/ops/admin/data`，`:77` DELETE / `:86` PUT，**控制层无权限注解**；`isFundsLedgerTable()`（`AdminDataManageService.java:193`）只被 `deleteProtectedTables()`（`:209`）消费，`:233/:243/:363` 全在删除路径 → **写路径无任何一层知道「这是资金表」**。
- **测试体系重评 3/10 → 5/10**：正面资产 `.github/workflows/ci.yml:317-347` 有「有源码无 surefire 报告 ⇒ 假绿」检测（抓 `@Testcontainers(disabledWithoutDocker=true)` 整类静默禁用）；52 个 `*IT` 分层清楚。缺口：`VOIDED` 在 `MerchantFinanceServiceTest`/`DataConsistencyServiceTest` 零命中、`finance_margin` 全测试零命中 → P1-38/39 修完无回归网。`PaymentServiceTest:303-304` 已核实把固定资损键 `recharge-refund:R-PART` 钉为期望值。
- **状态域已取证（定单源常量的依据）**：DDL 默认 `ACCRUED`；代码写入 `LEDGER_ONLY`（`RevenueSplitService:220`）、`ACCRUED`（`:222/:224`）、`VOIDED`（`:269/:439`）、`WECHAT_FAILED`（`WeChatProfitSharingService:651`）；迁移 `V418` 写入 `WECHAT_SUBMITTED`/`WECHAT_FAILED`。库内现值域：`LEDGER_ONLY` 2 行 550 分、`VOIDED` 2 行 500 分。既有分组常量：`PENDING_SPLIT_STATUSES`/`FAILED_SPLIT_STATUSES`（`MerchantWorkbenchQueryService:54-60`）。
- **`SUCCESS` 状态不是死谓词（纠正推测）**：它在 `RevenueSplitService` 里是真实写入态（`:399/:497/:539/:573`，微信直连分账完成），只是本环境 4 单未走到，不能判为“永不匹配”。
- **跨口径运行时断言暂不落地（证据说话）**：原计划的“收益口径 == 结算单合计”会恒假——`MerchantSettlementBillService:182-186` 只计 `LEDGER_ONLY`，与收益口径合法不等；硬上会让巡检长期误报（正是 §14.7 说的“先定口径才能跨口径比对”，那属于 P1-24）。改为静态单源门禁 + 回归测试。
- **无关键字隐式聚合已补验（§14.6 边界关闭）**：`FILTER (WHERE` / `OVER (PARTITION` 全仓共 4 处：`CabinetOrderLineMapper.xml:138,169`（退款聚合子查询里「有过退款的订单数」，语义正确）、`AdPlayEventMapper:33-36`（按 event_type 数曝光/点击，非金额）、`DataConsistencyService:917`（`LAG(...) OVER` 即余额链校验）。→ 「COUNT FILTER / 窗口函数漏扫」这一项**不再成立**。
- **冲正路径不可清零（写入 §14.8）**：`RevenueSplitService.java:260-272` 先 `recordOrderChange(...)` 再 `setStatus(VOIDED)`，注释「必须在改 split 前捕获原金额」，清列会使调整单记 0 元。

- **P0-3 修复设计（已取证）**：直退路径 `PaymentService.java:1454` 用固定键 `"recharge-refund:"+orderId`；同语义切片路径 `:1172` 用 `"RECHARGE-REFUND:"+orderId+":"+refundCents+":"+refundNo`；`fullRefundNo(order)`（`:853-855`）注释明写「由不可变订单号派生 ⇒ 重试同号」，即 `RF-FULL-{orderId}` 确定性可重入。

- **外审四条核实结论（2026-12-04 14:1x）：全部成立。**
  - ① P0-2 漏 `wallet_account`：`EXCLUDED_TABLES`（`AdminDataManageService.java:65-77`）含 `user_account` 但**不含** `wallet_account`；`isFundsLedgerTable`（`:193`）= 5 张点名表 + 6 个后缀（`_ledger/_bill/_split/_clawback/_points_log/_operation`），`wallet_account` 两者都不命中 → `requireWritable` 放行。**我写的 javadoc 与实现自相矛盾。**
  - ② 门禁假绿：用 `runChecks` 真实注入（注释掉 `requireWritable(table);` / `if (OperatorAuth.isOperator(user))`、V544 改单列 FK）→ **0 问题**。缺 `maskComments()`；且未断言 FK 为**复合键** `(domain, owner_id)`（`wallet_account` 主键是复合键，单列 FK 根本建不出来）。
  - ③ `methodBody` 脆弱：当前 `updateRow` 提取 1982 字符、结尾 `return rows;`，靠 `\n    }` 截断；一旦方法尾括号顶格即退化为“截到文件尾”。
  - ④ 8 处缩进顶格：实测 `AdminDataManageService:402/487`、`AuthService:128`、`PaymentService:1171/1475`、`PaymentServiceTest:223/274/309` 的 `indent=0`。
- **修正结论**：P0-2 应读作「**部分修**」（只挡了已知删除清单，没挡余额主表）；门禁仅对「未被注释掉的形态」有效。
- **新审查产物（供修正方使用）**：实库 `information_schema` 扫描出 **73 张带金额列的基表**，与现有黑名单比对后仍有约 30 张可经通用通道直改（清单见报告 §17.2），其中高影响：`wallet_account`、`cabinet_order`、`order_revenue_split`（已挡）、`refund_flow`、`platform_fund_account/flow`、`finance_margin_daily_lock`、`merchant_withdraw_request`、`line_withdraw_request`、`merchant_settlement_bill_adjustment`、`member`、`user_info`、`order_split_return_leg`。

### P0-1 / P0-2 / P0-4 落地（2026-12-04 14:0x，代码已改）
- **P0-1**：`AuthService.loginByPassword` 加 `OperatorAuth.isOperator(user)` 守卫 → 403（运营必走 `adminLogin` 的 TOTP 挑战）。
- **P0-2**：`AdminDataManageService` 新增 `requireWritable(table)`（命中 `isFundsLedgerTable` → 403），挂在 `updateRow` / `insertRow`；删除路径不变。
- **P0-4**：新增迁移 `V544__wallet_ledger_account_fk.sql`：`fk_wallet_ledger_account(domain, owner_id) → wallet_account(domain, owner_id) ON DELETE RESTRICT`，前面加 `DO` 断言无孤儿行（有则上线当场失败）。
- **门禁**：新增 `scripts/check-p0-invariants.mjs`（三条规则 + `--self-test` 反例命中 5 条），已接 `check:audit-gates` 与 `ci.yml` 两段。
- **验收**：`mvn -o -pl services/trade-service -am compile` exit 0；`AuthServicePhoneAndTwoFactorTest` / `AdminDataManageBindingTest` / `AdminDataManageColumnContractTest` exit 0；`check-p0-invariants`（含 self-test）、`check-migration-number-order`（基线 V543→新增 1、无倒挂）、`check-migration-safety`、`check-mysql-isms-in-migrations` 均 exit 0。

### 第十轮：营收取数点全集（2026-12-04 14:2x，只审查，已写入 §18）
- 扫全库 `SUM(...金额列...)`：**89 处命中，54 处不带 status 谓词**。但逐条读完后分类：无状态列 6 类、巡检判据 4 处、已声明口径 1 处（`CabinetOrderMapper.java:443` ROI 毛额，有产品决策留痕）、已文档化但未声明为临时 4 处、**未声明口径 3 处**。
- **新增 P2-91**：设备毛利由「含退款营收 − 含损耗成本」算出——`FinanceReportService:52-71/150-159`、`FundBillService:441-446/497-506` 用 `sumTotalAmount*` 减 `sumCogsByDeviceIds*`；`MerchantAnalyticsService:96-113` 用 `sumRevenueByDeviceIdsSince`（`line_amount_cents`，无状态过滤也不减退款）作为销售额。与 `MerchantFinanceService` 的净额口径冲突且两边都无声明。
- **新增 P3-68**：`AdminDeviceDailyRevenueDto:5` 把「不过滤状态」写成文档契约（已被 `CabinetOrderMapper.java:164-171`、`OpsDeviceAdminService:356` 等 4 处复制），后来者会读成「这是规定」。
- **关键结论（写给收敛方）**：P1-24 的清单 4 处 → 实际 **7 处**（+设备毛利 3 处），按清单改会漏设备线，必须全库枚举。
- **方法学**：「SUM 不带 status」不能当判据。54 个里真缺陷 3 处，其余 51 处要么表无状态列（**已用实库 `information_schema` 列验证**：`supplier_payment` / `inventory_write_off` 均无 status）、要么口径已声明、要么是守恒判据本身。判据应是「① 表有无可排行；② 口径有无声明」。
- 统计更新：**P0 4 / P1 38 / P2 91 / P3 68**（顶部数字已同步）。本轮未改任何业务代码。

### 第十一轮：定时任务与异步链路（2026-12-04 14:2x，只审查，已写入 §19）
- 范围：59 个调度相关类（调度基础设施 ScheduledTaskService/Registry/XxlJobHandler/StaleMonitor/SchedulingPoolCapacitySelfCheck/XxlJobManagedTasks/ScheduleZones ＋ 40 个托管任务体 ＋ 12 个 Spring 常驻）＋ Kafka 通知消费者 2 个 ＋ `infra/xxl-job/seed_aicabinet_jobs.sql` 40 行全部。
- **执行守卫全覆盖（无缺陷）**：40 托管 + 12 常驻任务全部 `tryBegin`/`finish` 配对；异常分支两种写法（catch→finish(FAILED)→throw / →return）都能落 FAILED；ArchUnit `scheduledMustCallTryBegin` 堵住「藏进 helper」。cron 全部带 zone，资金类任务无裸 `LocalDate.now()`。
- **新增 P2-92（容量盲区）**：`SchedulingPoolCapacitySelfCheck` 判据只覆盖 @Scheduled 侧（8×2=16≤20 绿），类注释明写「XXL JobThread 未计入」。按 seed cron 逐秒推演：每分钟第 0 秒 10 个 job、每 5 分钟 13 个、每 15 分钟 19 个、整点 21 个、02:00 22 个；按自检自己的 2 连接/任务口径，峰值 20/26/38/42/44 vs 连接池 20 → 每 5 分钟即超限。DB_POOL_SIZE 默认 20（`infra/docker-compose.prod-managed.yml:45`）。
- **新增 P2-93（事务边界自相矛盾）**：`CompensationTaskScheduler.java:90` `@Transactional processTask` 内含微信 HTTP（`:136 refreshPendingReturn` → `:352 queryReturnOutcome`；`:142 retryFailedReturnLegs` → `:470` 查单 + `:475 returnMerchantShare`）；而同仓 `WeChatProfitSharingService.java:485-489` 明写「applyReturnOutcome 短事务不含任何渠道 HTTP」、`ProfitSharingRetryScheduler.java:48-51` 明写「调度入口不加事务，外层事务会让微信 HTTP 又被包进 DB 事务」。长事务持连接 + 持 compensation_task 行锁跨 HTTP；HTTP 后段异常会回滚已成功的落库（下轮幂等自愈）。
- **新增 P3-69**：`markSkipped`（`ScheduledTaskService.java:321-333`）无条件写 SKIPPED 覆盖上一轮 FAILED 原因；handler skip 分支 `:271-281` 直接 handleSuccess。手动触发与定时重叠时失败痕迹丢失。
- **新增 P3-70**：`ChargePendingReconciler.java:116-135` 首次告警窗口 `15 ≤ age < 17` 分钟，任务 fixedDelay 120s → 恰好一次机会；该轮 lock busy 或整批异常即永久错过（仅剩 60 分钟升级）。
- **新增 P3-71**：`LineCommissionJob.java:173-178` 查重口径是 device-day，但 `V133__line_manager_wallet.sql:139-140` 唯一键仍是 `(manager_id, biz_date, device_id)` → 换绑后 DB 层不拦，只靠应用层查询。对照 V379「幂等不能只活在代码里」。
- **新增 P3-72**：`SessionExpireService.java:97/134/198/205/243/287` 与 `CompensationTaskScheduler.java:85` 用 `CabinetConstants.ORDER_STATUS_FAILED`（="FAILED"）当 finish 结果码（值恰同，语义混用）；`OpsExceptionScannerService.java:45-48` 开关关闭时 `return` → finally 记 SUCCESS，与 F1（`ReconciliationScheduler:57-66` 已改 SKIPPED）相反。
- **新增 P3-73（观察项）**：`NotificationDispatchListener.java:169-175` dispatch 成功后 markDone 失败 → `:177-186` release 删槽 → Kafka 重投 → 再 dispatch（重复发送）；依赖渠道 SENT 日志兜底，**待确认** `ExternalNotificationDispatcher` 对微信订阅消息/短信两条通道的 SENT 幂等。
- **核销的错误假设**：曾怀疑 `StaffWalletService.creditIfAbsent` 的 refId `bizDate|deviceId` 跨 staff 冲突 → 回读 `WalletEngine.creditIfAbsent:133-144` 与 `V379` 唯一索引，幂等键作用域是 `(ownerId, ref_type, ref_id)`，**不同补货员互不影响，撤销**。
- **做得好**：租约心跳三态（LOST/TRANSIENT + 标志消失/线程已死分开）、skip 不推进 last_run_at、退款查单/重发分频 + BR4 先查渠道、分账冲回单行独立事务。
- 第十一轮结束时统计：P0 4 / P1 38 / P2 93 / P3 73。

### 第十二轮：核 XXL 运行态（2026-12-04 14:5x，只读，已写入 §19.2 更正 + §19.7）
- **核实结论①：活库配置与 seed 逐条一致**。`xxl_job_info` 共 44 行 = 40 条业务（id 101~146）+ 4 条 XXL 自带示例（id 1~4，`trigger_status=0`）；40 条业务全部启用、路由 FAILOVER、阻塞 SERIAL_EXECUTION、timeout 与 fail_retry_count 与 seed 一字不差 → **P2-92 的静态前提成立**。
- **核实结论②：P2-92 降级为 P3-74（实测反证）**。① 线上是 2 副本（`trade-service-1/-2`），XXL FAILOVER 单选派发 → 同秒 22 个 job 是分摊两台，上一版按单实例算，结论放大约一倍；② 「2 连接/任务」是上界口径、非实际占用。实测 `xxl_job_log`：业务 job 近 7 天 **63,454 次执行，handle_code=200 全部成功、500（执行失败）0 次**；调度→执行延迟 max 2ms、gt1s 0 条。按 2 副本重算每实例 10/13/19/21/22 条需求，仅整点与 02:00 在完美均分下触到 20。保留「同秒排期过密」为观察项，建议错开秒，**不主张调 DB_POOL_SIZE**（PG max_connections=100，实测活跃 14；两副本 DB_POOL_SIZE 均未覆盖，取默认 20）。
- **新增 P2-94（活库实测的真实缺陷）：调度台 39/40 个任务名是 mojibake**。`HEX(job_desc) id=101` = `C3A6C593C2AA…`（「未」的 E69CAA 被当 latin1 逐字节解释再存 utf8mb4），`CHAR_LENGTH=24` vs 实际 8 字 = 3 倍。40 条业务里 39 条首字符落 C3 段。**根因不在文件**（seed 为正确 UTF-8、无 BOM），在导入客户端字符集：seed 头注释推荐的升级命令无 `--default-character-set=utf8mb4`，容器 LANG 为 C/POSIX 时按 latin1 发送 → 按文档步骤重跑一次就复现一次。影响限于 xxl-job-admin 页面（运营台读 PG `scheduled_task.name` 不受影响），但那是值班排查第一现场。修法：seed 首行加 `SET NAMES utf8mb4;` + 库内 CONVERT 修数 + 注释命令补字符集参数。
- **自我更正记录**：这是本次审查第三次同类失误（前两次：wallet_ledger 冻结行、member.total_spent 净额）。共同点是「拿未经验证的口径直接算数下结论」。对策：出结论前先找实测支持（本轮先查 xxl_job_log 才定级）。
- **仍不可覆盖**：`ExternalNotificationDispatcher` 的渠道 SENT 幂等（P3-73 待确认）；真实并发压测（不在生产做写操作）。原「XXL 运行态未读活库」已补齐。
- **第二部分核实（14:59）：P3-73 撑销——渠道 SENT 幂等确实存在**。`ExternalNotificationDispatcher` 在 `WECHAT_OFFICIAL`(:150)、`WECHAT_SUBSCRIBE`(:205)、`SMS`(:436) 三处发送前都先调 `alreadySent`(:502-508)，按 `client_msg_id + channel + status=SENT` 查 `notification_log`，命中即跳过；另有 Redis SETNX 声明锁（WA-024，:516）补「查后发」竞态窗口，busy 抛 `NotifyClaimBusyException` 而不静默记成功。生产唯一构造点 `NotificationService.java:146-152` 里 `clientMsgId` 先被算成非空（`idempotencyKey` 派生），故写入(:619) 与查询(:504) 同源。重投时第二次 dispatch 命中 SENT 直接跳过——**不会重复发送**。DLT 侧也对 outbox 行 SENT 不改终态。残留缝隙：写入未 trim、查询带 trim，调用方传前后空格则不匹配（观察项）。
- **本轮两条「待确认」已全部收口**：XXL 运行态已读活库（§19.7）、SENT 幂等已核实（P3-73 撑销）。
- **2026-12-04 15:08 用户「开始」→ 新增 r19：走第三条建议——扫 87 个 admin 页面里的**写操作型**页面（提交/审核/批量/状态流转），查二次确认、权限指令与后端权限码对应、提交防重、金额输入校验。仍只审查不改代码。**
- 统计更新（第十三轮前）：P0 4 / P1 38 / P2 93 / P3 73。

### 第十三轮：admin 写操作型页面（2026-12-04 15:1x，只审查，已写入 §20）
- 识别口径：① 正则找真发写请求 → **11 页**；② 按「危险动作按钮」关键词找（删除/作废/审核/通过/驳回/退款/打款/冻结/解冻/重置/禁用/批量/生成/撤销/调整/下发/核销/扣款/入账/调价/停用）→ **44 页**。按资金相邻度与不可逆性抽 6 页逐行回读。
- **新增 P3-75**：`WarehouseMonthlyCloseSheetsView.vue` 全文件零权限判断，三个写按钮（生成 `:56-63`、处置 `:379-390`、编辑 `:391-398`）均无 `v-hasPermi`；处置按钮未见 `:loading="disposing"`、编辑按钮未见 `:loading="editLineSaving"`（函数内部设了变量但未绑）；`confirmDispose:809` 无二次确认复述（弹窗标题自写「不可逆」）。
- **收口 §13 待确认**：该页后端四个写端点均要求 `ops:warehouse:edit`（`OpsWarehouseController.java:415/443/456/474`）→ 定性从「可能越权」收敛为「可用性 + 防误触」，定 P3 而非 P1。
- **正面**：`BalanceRefundView` 按 P1-34 已带合计金额与「扣减用户余额」提示且批量串行（决策 C）；`ScheduledTaskView` 四处操作均 confirm 并复述任务名；`WarehouseView` 用 `v-hasPermi` + 8 个 `canXxx` 双轨；`ReconciliationView` 走专用弹窗（选日期+渠道）。
- **方法学结论（最重要）**：本仓权限表达三套并行（`v-hasPermi` 指令 / `auth.hasPerm()` 计算属性 / `canEdit|canReview|canRun` 变量），机械扫描的 17 个 NO-PERM 候选抽验 6 个有 **5 个假阳**；`WarehouseView` 的 4 处「写调用」实为 `Set.delete()`；`ReplenishmentStaffView` 的 2 个「危险按钮」实为查询/重置。**正确判据是四段链：按钮 → handler → `AdminEndpoints.*` → 后端 `@RequiresPermissions`。**
- 第十三轮首段统计：P0 4 / P1 38 / P2 93 / P3 74。

### 第十四轮：剩余页面四段链补全（2026-12-04 15:2x，脚本化，已写入 §20.6 / §20.7）
- 方法：把「按钮 → handler → `AdminEndpoints.*` → 后端 `@RequiresPermissions`」脚本化，覆盖 87 页；数据源 `endpoints.ts`（393 个 ops 域端点）与 `trade-service/api/*.java`（101 Controller、644 条权限注解，537 条成功配对 Mapping）。
- **结果：28 页存在「前端确实发写请求 + 后端确有权限注解」的端点对，其中 2 页零权限判断**（`users/PhoneVerifyView` = P3-76 新、`warehouse/WarehouseMonthlyCloseSheetsView` = P3-75 已记）；另 16 页只有 GET，其「写端点」为扫描假象。
- **新增 P3-76**：`users/PhoneVerifyView.vue` 三个写入口（POST `phoneVerifyLogs` 登记、PUT/DELETE `phoneVerifyLog(id)`）后端均要求 `ops:phone-verify:edit`，页面零权限判断；删除有 `ElMessageBox.confirm`(:269)、保存有 `:loading="saving"`(:129)，缺的只是权限提示。
- **脚本口径自我修正（最重要）**：第一版按「页面引用了哪些端点 key」判定，把 `print/PrintView` 误判为写页（它引用 `AdminEndpoints.skus` 而后端 `POST /skus` 带 `ops:sku:edit`）；回读发现该页全为 `'GET'`（:200/217/220/225/236/239/246）。改为「按 `api.request(url,'METHOD')` 的 method 字面量匹配」后假阳性消失。**页面引用写端点 ≠ 页面会发写请求。**
- **未覆盖要写明**：644 条注解中 6 条写法不可解析、101 条未能与 Mapping 配对（跨行/被其他注解隔开）→ 这些端点未参与匹配；26 个「有权限判断」页面未逐按钮穷举；经 `CrudTable`/composable 封装的写操作不在脚本匹配范围内。
- 定性：这批缺口均为「后端已挡住、前端没提示」的可用性问题（点了才 403），非越权、非资损，全部定 P3 不升 P1。
- 统计更新：**P0 4 / P1 38 / P2 93 / P3 75**（顶部统计卡已同步）；HTML 新增 §20.6 / §20.7，标签全平衡、栈 0 未闭合。
- 仍不可逐页覆盖：44 个含危险按钮页面中只深读了 6 个，其余 38 个仅到「按钮×确认×权限表达存在性」机械层。

### P0-3 落地（2026-12-04 13:5x，代码已改）
- `PaymentService.java:1452-1468`：扣款幂等键 `"recharge-refund:" + orderId` → `rechargeRefundDebitIdempotencyKey(orderId, refundCents, fullRefundNo(order))`。
- 新增 `rechargeRefundDebitIdempotencyKey`（紧邻 `rechargeRefundIdempotencyKey`）：`RECHARGE-REFUND:{orderId}:{cents}:{refundNo}:DEBIT`；单号取 `fullRefundNo(order)` = `RF-FULL-{orderId}`（`:853-855` 注释自证「由不可变订单号派生 ⇒ 重试同号」）。
  - 尾部 `:DEBIT` 不可省：余额行与渠道行是两行不同事实，共键会让 `recordRechargeRefundOperation:1285-1295` 复用余额行、`gateway_trade_no` 不落库、查单器找不到退款（R22-1）。
  - 键形保持 `recharge-refund:` 前缀 ⇒ `MockPlatformBillProvider.rechargeOrderIdFromIdempotency:134-147` 仍能解析回 orderId，对账不断链。
  - **已知残留**：同单两次退款额完全相同时仍撞键；本路径每次退完剩余本金，实际不可达（类注释已写明修法：退款意图先持久化再派生单号）。
- `PaymentServiceTest`：3 条既有断言原先把固定键写为期望值（§15.3 所说的假保护），改为 `ArgumentCaptor` 断言键形；新增 `debitForRechargeRefund_differentAmounts_produceDifferentIdempotencyKeys` 回归（两次不同金额 → 键必不同）。
- **验收**：`mvn -o -pl services/trade-service test -Dtest=PaymentServiceTest` **42/42 通过**；首轮 3 条 `InvalidUseOfMatchers`（raw + matcher 混用）已全量改 `eq(...)` 后转绿；`check:payment-net-types-single-source` / `check:test-mockito-pitfalls` / `check-revenue-split-status-single-source` 均 exit 0。
- **未做（有意，需单独排期）**：② `REFUND_FAILED → COMPLETED` 受控迁移、③ `COMPENSATED` 终态与 `changeTracked` 的 `applied` 校验 → **P0-3 的「失败→回补→重试」链条仍在**，本轮只消除了「同单第二次退款不扣款」。

### P1-38 第 1 步落地（2026-12-04 13:4x，代码已改）
- 新增单源：`domain/RevenueSplitStatuses.java`（11 个状态常量 + `EARNED` 6 个 / `NOT_EARNED` 5 个，两集合互补不交；正向枚举，理由与取证写在类注释）。
- `OrderRevenueSplitMapper.xml`：删除无状态过滤的 `sumMerchantCentsByMerchantIdInSince` / `sumMerchantCentsByMerchantIdIn`（⇒ 1050 的根因），新增 `sumMerchantCentsByMerchantIdInAndStatusInSince`（`statuses` foreach + `created_at`）；文件头加口径注释。
- `OrderRevenueSplitMapper.java`：同步删两个声明（留下线注释，铁律 62）、新增带 `statuses`+`since` 的声明。
- `MerchantWorkbenchQueryService.java:141-147`：今日/累计收益改传 `RevenueSplitStatuses.EARNED`（收入今天是 `...AndStatusInSince`，累计是 `...AndStatusIn`）。
- 新增门禁 `scripts/check-revenue-split-status-single-source.mjs`：① `sum*` 且含 `merchant_cents` 必带 `status` 谓词；② 历史两个入口不得复现；③ 调用方必须用 `RevenueSplitStatuses.EARNED` 且不回退。`--self-test` 反例必须命中 ≥4 条。已接入 `package.json`（两条脚本 + `check:audit-gates` 链）与 `ci.yml`（两段 step）。
- 新增单测 `RevenueSplitStatusesTest`（4 条：排除冲正/失败/待定、包含已产生态、两集合不交且并集 = 11）。
- **验收实测**：`unfiltered=1050` / `earned=550` / `结算单口径=550`（服务器只读 SQL）；`mvn -o -pl services/trade-service -am -DskipTests compile` **exit 0**；`mvn -o ... test -Dtest=RevenueSplitStatusesTest` **4/4 通过**；`check-mapper-xml-binding` 通过（80 XML statement 对齐）；新门禁正反用例均 exit 0（坏样本命中 10 条）。
- **未做（有意）**：① P1-39 未动（等 P1-24 RevenueCaliber）；② 运行时跨口径断言未加（结算单仅 `LEDGER_ONLY`，与收益口径合法不等，硬比恒假）；③ `sumSuccessMerchantCentsByMerchantIdInSince`（`SUCCESS` 单态）未改——“本月已结算”与结算单的差异属 P1-24 范围。
- **残留**：`services/trade-service/target/classes/mapper/OrderRevenueSplitMapper.xml` 仍是旧副本（构建产物，重新编译即覆盖，不入库）。
- 同时修掉一处过期统计注：§9.7 原写「顶部统计（P0 4 / P1 21 / P2 38 / P3 35）」已与顶部实际统计（4/38/90/67）矛盾，改为完整累加链（七轮 + P1-7 降级）。
- 仍不可逐行覆盖：一档 23 类中只深读 10 个，二档抽样 6 个，三档 ~280 个只做结构判断。

## 关键证据及证据分析

### 数据侧实测（服务器 120.25.246.179 / PostgreSQL 16.16，只读，2026-12-04）
- Flyway：541 行记录全部 success，最新版本 V543（2026-12-03 09:32）。
- 巡检在跑：`scheduled_task.data-consistency` enabled，last_run 2026-12-04 04:00，SUCCESS「巡检通过，无不一致」；`data_consistency_record` 的 `n_tup_ins = 0` → 从未产出 FAIL。
- 钱包账本自洽：`Σ(wallet_ledger.amount_cents 剔除 WITHDRAW_FREEZE/RELEASE) = 350 = wallet_account.balance_cents`。**前一版「差 200 分」是我查询未剔除冻结类流水所致，已纠正，不存在资金差异**。
- 充值退款无资损：3 笔 RECHARGE_REFUND(COMPLETED) 10/90/100 与对应订单 refunded_cents 一致；另有 1 笔 REFUND_FAILED(BR5-S1) 已被 `BALANCE_REFUND_REVERSAL` 冲回。
- P0-2 未被利用：`admin_audit_log` 中 `DATA_%` 命中资金表 0 次（全库无任何 DATA_UPDATE/DATA_INSERT 记录）。
- P0-1 可利用面：运营号 2 个，开启 TOTP 0 个 → 当前「无 2FA 可绕」，缺陷形态为「一旦启用即失效」。
- schema 硬证据：`wallet_ledger` 只有 PK + CHECK(domain)，无指向 `wallet_account` 的 FK（P0-4 坐实）；53 个 integer 金额列；大量 CHECK 约束为 NOT VALID（order_revenue_split/device_info/shopping_session 各 2 等）。
- 未发生项：无孤儿流水、无超额退款、无重复手机号。

### 三项收口结论（2026-12-04 12:1x）
- **A. member.total_spent = 净额口径，无偏差**。user 1：4 单共 1050 分，其中 2 单全额退款（各 250），`total_spent = 550` 分 = `sum(总额) - sum(已退) = 550`，各口径交叉验证均得 550。代码侧印证：`MemberService.java:427/484/503` 明确「按净额回收，全额退款后归零」。**上一版「差 5.00 元」是我第二次口径错误（拿全额 1050 比净额 550），已纠**。P1-7 降为纯设计问题（元/分双口径、无巡检项）。
- **B. EMQX ACL = 未分叉（已定论）**：`emqx ctl conf show authorization` 显示生效 `sources` 仅 `{type=file, path=/opt/emqx/etc/aicabinet-acl.conf}`，其 md5 `aadac6a2…` 与仓库文件**逐字节相同**；容器内 `/opt/emqx/etc/acl.conf`（149 行）首行 `%%------ Default ACL rules`，是 EMQX 自带默认模板，不是 Dashboard 产物。另：`no_match=deny`、`deny_action=disconnect`。→ 该疑虑**撤销**，仅保留文档级建议「ACL 变更无门禁比对」。
- **C. 网关与应用层均无 IP 限流（已定论）**：宿主 nginx 1.18.0，`sites-enabled/cabinet.easygovm.com` 仅一个 `location /` → `proxy_pass 127.0.0.1:8180`，`client_max_body_size 100m`，443 ssl(Certbot)+80；全配置 `limit_req`/`limit_conn` **零命中**。应用层 `assertIpAllowed` 全仓仅 1 处调用（`CabinetOpenLandingController.java:55`）；业务小时配额（券 20/h、下单 30/h、开柜 30/h）不构成 IP 级防护。网络层仅 `iptables -P INPUT DROP` + 云安全组（封端口，不限频）。→ P2-15 与「登录无 IP 限流」坐实。
- **最终统计**：P1-7 因实测无偏差降为 P2；加第四轮结算账单域（+6/+14/+13）、第五轮（仓库补货 +5/+10/+6、前端 +3/+12/+3）、第六轮广扫（+2/+8/+5）与第七轮 XML 口径（+2/+7/+5）→ 总计 **P0 4 / P1 38 / P2 90 / P3 67**。
- **两次口径错误的共同根因**：拿两个不同口径的数直接相减（冻结未剔除 / 全额对净额）。已在报告正文两处就地标注更正。
- 第二轮新增 P1 6 条：部署无回滚（`deploy-prod.sh:226-231`）、服务器侧无部署互斥（`:78-126`）、CI 目标主机硬编码 root@IP 且 accept-new（`:29-30/44`）、仓库内无 TLS/HSTS（`nginx-full.conf:26`）、模拟器与真机不同源、模拟器把 device token 打 stdout（`JiangyiDeviceSimulator.java:191-192/210/228`）。

### 结论修正（重要）
- P0-3 精化：直退路径 `PaymentService.java:1454` 用固定键 `"recharge-refund:" + orderId`；而同一语义的切片路径 `PaymentService.java:1172` 用 `"RECHARGE-REFUND:" + orderId + ":" + refundCents + ":" + refundNo`（正确范式）。**同一业务两套键规范并存**是更准确的描述；该环境实际走切片路径，固定键未被触发。
- 新增环境定性：`scripts/deploy-prod.sh:40` 自述「使用内置默认目标（当前为测试服务器）」→ 120.25.246.179 属模拟生产的测试环境，与用户口径一致；上轮 P1-3 的环境歧义消除。

### 新增覆盖结论
- `vision-service/` 已随 d83a9380（2026-10-17）整目录删除，`edge/android-app` 已随 47188717（2026-10-18）退役 → 上轮「未覆盖 vision/android」是错误预设，无需再审；android 只剩 794 个 build 产物（旧 manifest `allowBackup=true`、明文 dev 口令常量）。
- device-simulator 与真机不同源：仅覆盖 5/57 设备面路径，不发心跳、不发 `*Sure` 回执、零重连 → 联调绿灯不代表真机可用。
- proto 与实现大面积字段漂移，门禁只校验 oneof 名集合。
- infra/部署：无 P0；4 个 P1（部署无回滚、无服务器侧部署互斥、CI 目标主机硬编码 root@IP 且 accept-new、TLS/HSTS 在仓库外）。
- 测试体系对「钉住资金与鉴权缺陷」评 3/10；最刺眼：`PaymentServiceTest.java:303-304` 把固定资损键写成了期望值。

### 第四轮：结算与账单域（已并入报告 §10）
- 范围：结算主线 18 类约 3900 行 + 平台资金与账单 17 类约 4300 行 + 20 个 Controller/domain/mapper，两份独立子代理报告合并。**无新增 P0**。
- 新增 P1 6 条（已回读核实前两条）：
  - P1-22 订单先写 PAID 后扣款：`SettlementOrderFinalizeService.java:195-197`（置 PAID 落库）/`:104-116`（扣款在后，非余额异常直接 throw）/`:176-179`（重试早退）→ 渠道硬失败留下无流水 PAID 单，重试被坐实为 COMPLETED。
  - P1-23 演示零元结案遮死：REQUIRES_NEW 写外层 FOR UPDATE 锁住的会话行，PG 不报死锁而是挂死（静态推断，环境无数据）。
  - P1-24 营收四套口径：实测 1050（SUM total，无状态过滤）vs 550（净额），差 500 = 两张全额退款单。
  - P1-25 财务日报历史日读全局毛利快照、忽略 operatorId：`FinanceReportService.java:126-142` / `FundBillService.java:517-522`。
  - P1-26 租金批量出账整批回滚：`SiteRentBillService.java:92-119`。
  - P1-27 租金账单 markPaid/voidBill 无设备范围校验：构造函数无 `MerchantScopeService`（已 grep 核实）。
- 关键结构发现：**`CONFIRMED` 月结单全仓无写入点**（结算单侧全为读，仅 Jiangyi 部署状态有写），且库里也只有 PENDING 单 → 调整单链路在应用内不可达。已核实。
- 实测守恒：分账 4 行 0 破；结算单 settled+pending=merchant 成立；平台资金 balance=Σflow 成立（单账户 0 流水）；`LEDGER_ONLY` 为实际在用状态（2 行）→ 口径冲突非理论问题。
- 空表无法实证：`site_rent_bill` / `machine_payee_bill` / `merchant_fee_ledger` / `device_data_fee_bill` 均无数据，对应 P2 只能到代码级。
- 口径纪律：本轮先查列语义再算数（`platform_fund_flow` 无冻结类可直接比；`wallet_ledger` 有 FREEZE/RELEASE 必须剔除）。

### 第五轮：仓库仓库与补货域 + 前端资金类按钮（已并入报告 §11 / §12）
- 仓库域 **无 P0**；5 条 P1：P1-28 盘点差量基准错位（`WarehouseService.java:356/374-397`，抵消两次 → 静默虚增且巡检查不出）；P1-29 盘点自审自批；P1-30 销量无状态过滤污染 ROP（与 P1-24 同源）；P1-31 仓库 ID 空白回退任意 ACTIVE 仓；P1-32 建议→任务显式不防重。另 10 条 P2（移库无流水、调拨损耗无台账、盘点差异无金额、ROP 两套公式、movement 无幂等键、盘点不比对预留、整仓盘点大事务、仓库域无范围下推、设备台账可直写数量、货值取目录价而非批次进价）。
- 前端 3 条 P1（**均为放大风险**，非独立资损路径）：P1-33 线长批量打款确认框无合计；P1-34 余额退款批量无合计（会扣用户余额）；P1-35 调整单审批无金额且按钮无 `v-hasPermi`（路由 `:list` vs 后端 `:review`）。另 12 条 P2 + 6 项防护矩阵。
- P1-22 / P1-24 的补丁方案已写入报告 §10.6（四步 / 三步，未落盘）：P1-22 靠「失败回退 + 早退健全性检查 + 佣金基数条件 + 两条回归测试」；P1-24 靠「口径常量 → 切三处取数 → 固化表加 formula_version」，顺序不可反。

### 第六轮：广度扫描（已并入报告 §13）
- 规模修正：trade-service 实为 **311 个服务类 / 103 个 Controller**（原先估「40 余个」偏低）。
- 四类高危模式零命中；Controller 写端点 106 条「无权限注解」抽验 8 条**全为误报**（跨行注解 / javadoc 隔断 / 控制器内辅助校验）。
- 新增 P1：P1-36 `OpsRbacService.java:608-622` replaceUserRoles 只校验「授予 ADMIN 需 actor 为 ADMIN」，**未保护目标超管**（清空分支直接删）；同类 `doDisableOperator:519`/`resetOperatorPassword:545` 都有目标保护 → 非超管可把超管摘成权限真空。已核。
- 新增 P1：P1-37 `RiskControlService.java:225-242` 自动拉黑在锁内 save、finally 解锁，而调用方 `DisputeService:568` 仍在外层事务 → 第二个线程读不到未提交行、save 撞主键 → 申诉 500（代码形态已核，调用方事务边界待确认）。
- 单说三条：`DeviceRentalService:589/701` `selectList(null)` 全表扫描并逐台下发（:701 无 WHERE）；`AnnouncementService:181-208` 已发布公告可静默改写、审计不记新旧差异；分布式锁在事务内释放是横切模式（`InvoiceService:303/314/325`、`CouponService:203-296`）。
- 前端 87 页：v-html/eval 0 命中；定时器泄漏 0 处；金额浮点 23 处全为展示；按钮缺权限指令 164 候选→**真实空白仅 1 处**（月结单「生成」）。权限表达三套并行是假阳性根源。16 个 >1200 行组件。
- tools/testdata：被跟踪文件无真实密钥（均为 dev 默认值/假号）；**真凭据在 `.tmp/` 与 `将邑对接资料/`（gitignore，不进 tar）**；`deploy-prod.sh:29` 默认目标即生产且无二次确认（与 N3 同源，不重复计数）。

### 第七轮：Mapper XML 的 SUM/CASE WHEN 口径（已并入报告 §14）
- **XML 与 Java 不同源（已证）**：`PaymentOperationTypes` 只覆盖 `payment_operation` 净额；9 个含聚合的 mapper 无一以 `payment_operation` 为数据源（全仓 XML 中该词只出现 1 次，是 `cabinet_order.payment_operation_id` 回填列），金额聚合分散在 `cabinet_order`/`cabinet_order_line`/`order_revenue_split`/`recharge_order`，件数类在 `device_sku_lot`/`device_sku_inventory`/`warehouse_outbound_line`。共 7 组「两套写法」。
- **新增 P1-38（已核 + 实测）**：`OrderRevenueSplitMapper.xml:7-17` 两条「今日/累计收益」无 status 过滤，而同 Mapper :20/:27 两带过滤、Java `OrderRevenueSplitMapper.java:197-199` 明确排除 VOIDED/REVERSED。实测：SUM(merchant_cents)=1050（LEDGER_ONLY 550 + VOIDED 500） vs 结算单 550，**虚高 500 = 两张全额退款单**。
- **新增 P1-39（已核）**：`FundBillService.java:441-446` 用 `sumTotalAmountBetween`（无状态过滤、不减退款）算营收，`FinanceMarginLockScheduler:28-38` cron 0 5 0 * * * 固化入 `finance_margin_daily_lock`，`FinanceReportService:126-138` 历史日只读锁定值不回算 → 口径不可回溯。实测固化值 1050 vs 净额 550。
- 新增 P2 7 条：营收两套互斥口径、商户账单只排 FAILED、销量三类无状态过滤、CASE 将 VOIDED 归入「非 SUCCESS」、批次状态大小写（XML 裸 IN vs 巡检 UPPER(COALESCE)；**库内全大写，当前未触发**）、退款按行分摊分母被摊薄、`status <> 'PENDING'` 补集写法。
- 新增 P3 5 条：累计成本两套实现、MAX() 当取值、生命周期 CASE 静默兜底 DEPLOYED、SKU 毛利榜缺退款列、c0/c1 列名不自解释。
- 正面样板：`DataConsistencyService` 已把历史 4 处手写净额副本改为调 `netCaseSql`，并有 258 行门禁钉住；`DeviceSkuLotMapper` 把运营/消费者两个可售口径拆成两个方法并注释理由。

### 仍不可覆盖（边界）
宿主 nginx vhost/TLS 证书/云安全组（不在仓库）、EMQX 生产 auth-bootstrap CSV（gitignore）、将邑固件行为（厂商侧）、GitHub production environment 的 required reviewers（仓库设置）、运行态并发（需压测且不应在环境内做写操作）。

### P0（均经主流程回读源码复核）
- P0-1 运营 2FA 可绕过：`AuthService.java:122-133` loginByPassword 无 requireOperator/无 isTotpEnabled；运营判据为 `userId >= OPERATOR_USER_ID_START`（`PermissionService.java:56-58` 已核）。
- P0-2 通用数据管理改资金表：`AdminDataManageService.java:382-415` updateRow 仅 requireManaged+validatedColumns，`isFundsLedgerTable` 只被 `deleteProtectedTables()`（:231-236）消费（已核）。
- P0-3 充值退款幂等键固定：`PaymentService.java:1453-1455 / 1020-1032 / 1285-1295 / 1484-1502`（已核读 1290-1550 区间）。
- P0-4 wallet_account 可删且无 FK：`V388:22-46`、`DataConsistencyService.java:835-843`（已核）。

### 关键 P1 证据
- 渠道退款 UNKNOWN 记账：`OrderPaymentService.java:1460-1476 / 1641-1647`。
- 支付宝异常无条件回补：`PaymentService.java:776-797`。
- 一致性修复 @Transactional 包住渠道退款：`DataConsistencyService.java:1503 / 1569-1590 / 1549-1567`（已核读 1490-1600）。
- V344 生产整表 DELETE：`V344:142-146`，事故自述见 `V497:1-18`。
- 内部 API 单钥 + 空 CIDR 仅 prod 强制：`ProductionStartupValidator.java:219-222`（已核）。

### 已排除的误报
- SQL 注入：AdminDataManage 表白名单+information_schema 校验+列校验+CAST 类型取元数据，未发现注入面（逐行读）。
- 生产默认密钥：`ProductionStartupValidator.java:85-86` 已硬拒 dev 默认 JWT/INTERNAL key，mock 在 prod/staging 硬拒（:136-150）。属做得好的一侧。
- 前端越权：路由守卫 fail-closed、权限不从 localStorage 恢复、生产构建拒绝 JWT 落 Storage（auth-storage.ts:129-135）。

## 工具使用与问题反馈
- 已用能力：并行 5 个 general 子代理分区深审 + 主流程自查架构配置，主流程回读复核全部 P0。
- 规模判断：557 个 SQL 实为 534 个 V*.sql（22,649 行），已按实际数修正结论。
- 前端脚本统计与前序口径差异（文件数 255 vs 297）源于统计是否包含 .ts/.js，不影响结论。
- 已连库（服务器只读，2026-12-04）：数据侧结论以实测为准；曾出现一次查询口径错误（未剔除冻结类流水导致误算差额 200 分），已自查纠正并写进报告。
- 未跑测试与门禁；并发结论仍为静态推理。

## 中间产物与文档
- 审查文档：`docs/CODE_REVIEW_2026-12.md`（本文件）
- 报告产物：`docs/CODE_REVIEW_2026-12.html`（交付件；§01–§08 主审查 + §09 服务器实测 + §10 结算账单域 + §11 仓库补货 + §12 前端资金按钮 + §13 广度扫描 + §14 Mapper XML 口径）
- 只读查询脚本（临时）：`/tmp/q1..q9.sql`，经 `ssh + docker exec psql -f -` 管道执行，未在服务器落盘、未写库。