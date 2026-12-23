# 业务逻辑检查工具调研（2026-12-23）

> 只读调研，未改代码/配置；基线 HEAD `03e22961` + 未提交改动。**实测**与**推测**分开标注。

## 一句话结论

**先跑已有资产（0 安装），再上 PIT 变异测试；Schemathesis 排第二梯队、只在隔离环境跑只读接口；jqwik 补不变量，ArchUnit 补规则；TLA+/Alloy、Stryker、Pact 现阶段不做。** 若只允许引入一个新工具，选 **PIT**：直接验证「4481 个测试到底能不能抓钱算错」，且无运行环境、无资损风险。

推荐顺序：① 已有巡检/证据闭环 → ② PIT（money 纯函数 5 类）→ ③ jqwik 属性（分摊/尾差/守恒）→ ④ Schemathesis（GET 白名单）→ ⑤ ArchUnit 补事务规则 → 长期可选项。

## 对比表

| 工具/方法 | 能发现哪类 bug | 本仓现状（实测，file:line） | 试点成本/范围 | 级别 |
|---|---|---|---|---|
| 既有巡检+证据 | 资金恒等式、分账/退款/钱包/库存/券口径已发生的不一致；不防新规则 | `DataConsistencyService.java:277-311` 约 30 项（`REVENUE_SPLIT_SUM:93`、`PLATFORM_FUND_IDENTITY:104`、`WALLET_LEDGER_CHAIN:117`）；`verify-test-evidence` 实测 exit 1、1068 缺口（916 条 API 全 UNPROCESSED） | 0 安装；PG:15433/Redis:6379 已起，trade 未起 | **P0** |
| PIT 变异 | 断言弱/漏断言（边界改反、删调用仍绿）；不证明预期本身对，不覆盖并发/跨入口 | 根/子 pom 无 pitest；本地仓库无 pitest；纯逻辑测试极快（`SettlementPartialRefundMathTest` 0.007s） | 加 plugin 块+联网；5 类约 5–15 分钟（推测） | **P1 主推** |
| jqwik/属性+模型 | 尾差、取整、分摊 sum 守恒、比例/上限、非法状态迁移 | 无 jqwik 依赖；候选：`SettlementPartialRefundMath`、`WithdrawFeeCalculator`、`CommissionBaseCalc`、`RefundInventoryPolicy`、`RefundFlowService` | 新增测试+test 依赖；小 | P2 |
| Schemathesis | 500、契约/校验不一致、部分 IDOR；业务不变量要自写 check，状态序列弱 | OpenAPI 3.1、762 paths/850 ops/1081 schemas、无 securitySchemes；`servers` 含生产域名（`.tmp/live-openapi.json` 未入库）；`/api/v2/**` 默认 Bearer（`WebConfig.java:100-102`） | 起服务+token+隔离库+白名单；中高 | P2（仅受控） |
| RESTler | 有状态依赖序列、资源泄漏 | 未安装、需 .NET；spec 为 3.1 且无 links；全局 skill 可用 | 高 | P3 |
| ArchUnit | 事务边界、controller 直调 mapper、包依赖；不查计算正确性 | **已有** `archunit-junit5:1.3.0`（trade pom:148-152）；`TradeArchitectureTest` 6 条规则今日实测 14.9s 全过 | 只加规则；极低 | **P1** |
| JaCoCo/变更覆盖 | 未执行代码、diff 未覆盖；不证明断言质量 | 根 pom 已配 0.8.12（:50,:322-339）；实测行覆盖 63.6%（43281/68081）；CI 只验报告存在（`sonar.yml:92-106`），无阈值 | 低；diff-cover 需另装 | P1 参考 |
| TLA+/Alloy | 状态机/并发/提现/分账的深层设计矛盾；不连代码 | 无；无团队使用证据 | 高（学习+模型漂移） | 不推荐（长期可选） |
| 规则/AI 审查 | 模式化错误、多入口遗漏；不证明正确、会漏 | 270 个 `check:*`、257 步聚合；四端报告自述「未运行测试」（报告:209），广告/券叠加「未深核」（:203） | 中 | P2 补漏 |
| PG 约束/pgTAP/Pact/Stryker | 不变量兜底、跨端契约、前端逻辑变异 | 583 个迁移（CHECK/UNIQUE 各命中 203/166 行）；无 Pact/Stryker；admin 仅 31 个测试文件 | 高 | 暂不做 |

## Top 落地（实测 / 需安装 / 仅建议）

**0）今天就能跑（已实测）**
- `node scripts/testing/verify-test-evidence.mjs` 当前 **FAIL：1068 缺口**；916 条 API 登记全 `UNPROCESSED`，mainline 为 104 PASS/5 BLOCKED/12 UNPROCESSED——`output/testing/local-run-2026-12-19` 等证据目录存在（639 文件）却未回填登记。先补登，而不是再买工具。
- 起 trade 后调 `POST /api/v2/ops/admin/consistency/run`（`DataConsistencyController.java:43`）。**指标核对（已复核）**：`cabinet_reconciliation_total{status="MISMATCH"}` 不是死告警——`CabinetMetrics.java:55` 用 `registry.counter("cabinet.reconciliation","status","MISMATCH")` 注册，`ReconciliationService.java:364,458` 调用 `recordReconciliationMismatch()`，与 `infra/prometheus/alert_rules.yml:220` 对得上；先前“全仓 grep 无 emitter”是只搜了字面量、漏了 Micrometer 驼峰/点号命名，**该条已撤回**。真正要确认的是 `DataConsistencyService`（30 项巡检）本身没有接 `CabinetMetrics`/告警（grep 0 命中），其结果目前只走 API 返回；若希望自动告警，需要另接指标或看板。

**1）PIT 试点（需安装/联网；本次未改 pom）**
- 现状：`pom.xml`、`services/trade-service/pom.xml` 均无 pitest；`D:\devTools\repository` 无 `org/pitest`；实测 Maven Central/aliyun/PyPI 可达（HEAD 200）。Maven 3.9.11 + JDK 17.0.17，项目 `java.version=17`（非 21）。全量 surefire 报告 626 份、4481 测试、0 失败、5 跳过、累计 445s；52 个 `*IT` 由 CI 独立 integration job 跑（`ci.yml:573`）。
- 版本：`pitest-maven 1.31.1` + `pitest-junit5-plugin 1.2.3`（Maven Central 元数据实测）。JUnit 5 必须把插件放进 pitest-maven 的 `<dependencies>`；仅 CLI 不生效 ⇒ 需一次最小 pom 变更（或临时 pom 副本，由执行者改，不在本次范围）。
- 候选（glob 已核对存在）：`SettlementPartialRefundMath`、`WithdrawFeeCalculator`、`CommissionBaseCalc`、`RefundInventoryPolicy`、`RefundFlowService`；对应测试 8/11/5/4/7 个、合计 <0.2s（surefire 实测），首选。`RevenueSplitService`（56.9KB、已有 `RevenueSplitServiceTest` 38 个）体量大，`SettlementService`/`WalletEngine` 未见同名直接单测、需先圈定测试，均放第二轮。
- pom 片段（加到 `services/trade-service/pom.xml` 的 `<build><plugins>`）：

```xml
<plugin>
  <groupId>org.pitest</groupId><artifactId>pitest-maven</artifactId><version>1.31.1</version>
  <dependencies>
    <dependency><groupId>org.pitest</groupId><artifactId>pitest-junit5-plugin</artifactId><version>1.2.3</version></dependency>
  </dependencies>
  <configuration>
    <targetClasses><param>com.aicabinet.trade.service.SettlementPartialRefundMath</param><param>com.aicabinet.trade.service.WithdrawFeeCalculator</param><param>com.aicabinet.trade.service.CommissionBaseCalc</param><param>com.aicabinet.trade.service.RefundInventoryPolicy</param><param>com.aicabinet.trade.service.RefundFlowService</param></targetClasses>
    <targetTests><param>com.aicabinet.trade.service.SettlementPartialRefundMathTest</param><param>com.aicabinet.trade.service.SettlementPartialRefundTest</param><param>com.aicabinet.trade.service.WithdrawFeeCalculatorTest</param><param>com.aicabinet.trade.service.CommissionBaseCalcFrozenGrossTest</param><param>com.aicabinet.trade.service.RefundInventoryPolicyTest</param><param>com.aicabinet.trade.service.RefundFlowServiceTest</param></targetTests>
    <outputFormats><param>HTML</param><param>XML</param></outputFormats>
    <timestampedReports>false</timestampedReports>
  </configuration>
</plugin>
```

- 运行（只跑 `targetTests`，不跑全量；PIT 由插件自行拉起测试）：

```powershell
mvn -pl services/trade-service -am test-compile
cd services/trade-service
mvn org.pitest:pitest-maven:1.31.1:mutationCoverage
```

- 产出：`services/trade-service/target/pit-reports/`（`index.html`、`mutations.xml`）+ `target/` 编译物 + 本地仓库缓存；**不改源码**。**推测**首轮 5–15 分钟。看 `SURVIVED`/`NO_COVERAGE`，先补金额边界、取整、比例、上限断言；`mutationThreshold` 先用类基线、逐次抬高，不要一上来设 80%。风险：plugin 1.2.3 对 JUnit 5.12 平台兼容性未实测，先单跑 `SettlementPartialRefundMath` 验证能杀 mutant 再扩围。

**2）Schemathesis（需安装/联网+起服务；仅建议，不先做）**
- `pip install schemathesis`（PyPI 最新 4.36.5，要求 Python≥3.11；本机 3.13.12 ✓，未安装）。输入用 `.tmp/live-openapi.json` 或起服务后 `http://127.0.0.1:8080/v3/api-docs`（`gen-openapi-types.mjs:95`；Docker 全栈 :18080）。
- 起步：起 trade（Docker 目前仅 postgres/redis；`docs/STARTUP_REFERENCE.md:13-15`）→ **显式指定本地 base URL**（spec `servers` 含 `https://api.aicabinet.com`，别让它按 spec 打线上）→ 用测试账号取运营/商户/消费者 Bearer（登录失败 2 次后要验证码，`AuthController.java:40,56-62`；无 security scheme，只能 `-H "Authorization: Bearer $TOKEN"`）→ 先只跑 GET（402 个）并排除 `/api/v2/ops/admin/consistency/**`、`/dev/**`、`notify`、payout/refund/withdraw/review 等写/资损端点 → 用**独立测试库**，绝不对生产/共享库跑。
- 增量价值：850 个 operation 的 500/契约/校验一致性是 270 门禁与单测的盲区；但项目主要缺陷是「多入口口径/状态机/退款回滚」，Schemathesis 不会自动知道「Σ分账=订单净额」，须写 custom check；spec 无 `links`、无 securitySchemes，有状态序列发现能力打折。**推测** GET 首轮 30–60 分钟；写端点前必须白名单+隔离。
- RESTler：需 .NET、对 3.1 spec 支持存疑，暂不做；保留 `performing-api-fuzzing-with-restler` skill，待 spec 降到 3.0 且登录可脚本化后再评估。

**3）jqwik 属性/模型（仅建议；需新增 test 依赖）**
- 只加测试：`SettlementPartialRefundMath` 断言 `Σ分摊 == 目标`、每份≥0、`分摊和 ≤ 实付`、全退=全额/零退=0；`WithdrawFeeCalculator` 断言 `0 ≤ fee ≤ amount`、`fee ∈ [min,max]`、`net = amount − fee`；`CommissionBaseCalc` 断言 `base = gross − refunded ≥ 0`；把 `RevenueSplitServiceTest` 扩展为 `Σ各分账 = 订单净额`；`RefundInventoryPolicy` 断言退货量不超过销量；状态机用 jqwik 生成合法动作序列 + 手写模型 Oracle（`RefundFlow`/`MerchantWithdrawRequest` 状态），比 TLA+ 落地。
- 优惠叠加四端报告明示未深核（:203）：先把规则写成表/纯函数，再属性测试。

**4）ArchUnit 补规则（仅建议，成本最低）**
- 已有 6 条（`TradeArchitectureTest.java:31-35,52-55,104-108`）；可加：`@Transactional` 只在 `..service..`、controller 不得标 `@Transactional`、`..service..` 不得依赖 `..api..`、事件发布/监听收口到 `..event..`。每条新规则先拿全量代码跑一遍并写显式豁免清单，避免一次全开假红。

**5）长期/不做**
- TLA+/Alloy：只对「提现两阶段+Redis 锁+DB 事务」「分账退款回滚」这类并发协议有价值；但团队无使用证据、模型与代码漂移维护贵，列 6–12 个月可选；优先把状态机写成表驱动单测+属性测试。
- JaCoCo 已有，不做门禁；可后续接 `diff-cover` 对变更行设软阈值；63.6% 行覆盖不能证明业务正确（四端报告亦自述判断依据不是覆盖率）。
- StrykerJS（Vue/TS）：admin 仅 31 个测试文件、无 Stryker 依赖，变异成本高；前端 bug 主要靠 Playwright，暂不做。Pact：同仓多端直连 trade、无独立消费者发布链，暂不需要。
- 规则/AI：Semgrep/CodeQL 自定义规则可补 270 门禁的盲区，但本质是模式匹配；子代理四端审查产出高（69 条中已修 62）但自述未跑测试、存在抽样（:209-210）；两者不能替代测试/变异/巡检。

## 如果只做一件事

- **只引入一个新工具 → PIT 试点**：5 个 money 纯函数、1 个 plugin 块、预计 5–15 分钟，先回答「测试能不能抓到算错」。
- **今天不引入任何工具 → 先清零 `verify-test-evidence` 的 1068 缺口 + 起 trade 跑一次 `DataConsistency` 巡检 + 确认 `DataConsistencyService` 的失败结果是否有人看 / 是否要接指标**：0 成本，直接对应已发生资损风险，是真正的 P0。`ReconciliationService` 的 `cabinet.reconciliation{status=MISMATCH}` 指标与告警已核实是通的（`CabinetMetrics.java:55`、`ReconciliationService.java:364,458`、`alert_rules.yml:220`），不用改。

---

## PIT 变异测试 · 试点实测（2026-12-23 已跑通，非推测）

> 本节是本报告唯一**已实际执行**的新工具；其余条目仍为调研建议。

### 运行方式（已固化进 `services/trade-service/pom.xml` 的 `pit` profile）

默认构建不激活该 profile，日常 / 离线构建均**不解析** pitest 插件（实测 `mvn -o -f services/trade-service/pom.xml validate` exit 0）。

```powershell
# 1) 编译（profile 内已覆盖 surefire argLine）
mvn -f services/trade-service/pom.xml -Ppit -Dskip.admin.build=true test-compile
# 2) 变异测试（需联网首次下载 pitest 1.31.1 + junit5-plugin 1.2.3）
mvn -f services/trade-service/pom.xml -Ppit -Dskip.admin.build=true org.pitest:pitest-maven:mutationCoverage
```

产出：`services/trade-service/target/pit-reports/{index.html,mutations.xml}`。实跑约 **39 秒**（32s 测试 + 分析），远低于预估 5–15 分钟。

### 实测结果（5 个资金类，159 个变异体）

| 指标 | 实测值 |
|---|---|
| 生成变异体 | **159** |
| 杀死 | **124（78%）** |
| 存活 | **31** |
| 无覆盖 | **4** |
| 测试强度 | **80%** |
| 变异类行覆盖 | 166/177（**94%**） |
| 执行测试数 | 592（3.72 测试/变异体） |

对照组：`WithdrawFeeCalculator` 单类 46 变异体杀 45（98%）——说明 78% 的差距不是工具口径问题，而是**这几类的断言确实弱**。

### 🔴 必踩的坑：`@{argLine}` 被当成 `@argfile`

根 pom 的 `pluginManagement` 给 surefire 配了 JaCoCo late-binding 模板 `<argLine>@{argLine}</argLine>`。PIT 解析后把 `@{argLine}` 当 **Java 9+ 的 `@argfile` 语法**去读名为 `{argLine}` 的文件 → `java.nio.file.NoSuchFileException: {argLine}`。

- ❌ 无效：`-DargLine=`、模块级空元素 `<argLine/>`（配置合并不覆盖父值）、`-DparseSurefireArgLine=false`
- ✅ 有效：模块级给**非 `@` 开头的字面值** `<argLine>-Dpit.pilot=true</argLine>`

### 存活变异体分级（已逐条回源码核对，区分真缺口与等价变异体）

**P1-A 剩余行字段复制无断言（真缺口，金额风险）** — `SettlementPartialRefundMath#buildRemainingLines`
`setSkuName / setUnitPriceCents / setConfidence / setBatchNo / setSlotId / setUnitCostCents` 6 处被删仍全绿。其中 `unitPriceCents`、`unitCostCents` 直接决定剩余行金额与成本——**删掉后剩余行金额按 0 结算，测试抓不到**。同族 `copyLine`（5 处）、`copyOrderForPartialRefundEstimate`（8 处）同样只断言了部分字段。
值得注意：该类注释标注的审计关键项 `activityId` / `activityDiscountCents`（`L140-146`，争议改单按行留档冻结活动价）**已被覆盖**——说明关键项有测试、周边字段漏了，属「只测了主线没测完整映射」。

**P1-B 佣金状态口径只在聚合层断言（真缺口，多发佣金风险）** — `CommissionBaseCalc#countable`
`return status != null && COUNTABLE_STATUSES.contains(...)` 被整体替换为 `true` 仍存活。原因：现有测试只断言 `netGmv`，而 `REFUNDED` 用例的 `refunded == paid`，导致「漏排除」与「排除」都得 0 —— **聚合断言掩盖了状态口径**。若出现 `REFUNDED` 但 `refundedCents < paidAmountCents`（退款手续费/改单降价后再全额退）的订单，会被计入基数 → 超额发佣。
同时 `countableCount`（`L59`）**零覆盖**，而它是 `LineCommissionJob:183` 发佣单数的直接输入，`CommissionClawbackService:299` 冲正也用它。

**P2 退款是否回库的默认分支零覆盖（真缺口）** — `RefundInventoryPolicy#resolve` `L20`
`reason` 为空时返回 `defaultIfUnknown` 的分支**一个测试都没跑到**（现有 4 条断言全是显式传 reason）。该方法被 `DisputeService:411,459,826,1068` 四处调用，其中两处 `defaultIfUnknown=true`——即「不填原因默认回库」这条口径**没有任何回归保护**。

**P2 退款流水落库字段无断言（真缺口）** — `RefundFlowService#record`
- `setRefundMethod` 被删仍全绿 → `refund_flow.refund_method` 落 null 无人发现（按渠道对账/审计会失真）
- `refundedAt == null` 时默认 `Instant.now()` 的分支未覆盖（现有测试都显式传时间）
- `cumulative <= 0`（调用方漏推进累计额）的兜底幂等键分支未覆盖；此处边界被改会使不同金额退款**共用同一 idemKey** 而被 `insertIgnore` 静默吞掉

**⚪ 等价变异体（非缺陷，不要误改）**
- `WithdrawFeeCalculator:31` `amount <= 0` 边界：`amount=0` 时改装后仍会被 `fee >= amountCents`（0≥0）拒绝，行为一致（仅错误文案不同）
- `RefundFlowService:99` `inserted > 0`：`inserted=0` 时 `row.getFlowId()` 本就为 null，返回值不变
- `SettlementPartialRefundMath:114`：变异点在异常消息文本内（`quantity - already` → `+`），只影响提示文案
- `SettlementPartialRefundMath:159` `totalQty <= 0` 守卫：唯一调用方传 `Math.max(1, quantity)`，恒 ≥1，故不可达

### 结论与下一步

- 工具有效且便宜：**39 秒**换来 4 类真实测试盲区；建议纳入「资金类改动」的本地自查（不进 CI 卡点，避免拖慢 27–34 分钟的流水线）。
- 先**补断言**（不改生产逻辑）：为上述 P1/P2 各加 1–3 条断言即可把存活变异体杀掉，成本远低于改代码。
- `78%` 不宜直接设门禁阈值：先把等价变异体标记掉（`@SuppressMutation`/排除清单），再以「不低于基线 78%」做棘轮。

---

## 附录：完整变异体清单（供修复核对，2026-12-23 基线 HEAD 于 17:21 实跑）

> **「4 类」只是归类，实际条目 = 35 条**：31 个存活（SURVIVED）+ 4 个未覆盖（NO_COVERAGE）。
> 逐条已回源码核对（`SettlementPartialRefundMath.java` / `CommissionBaseCalc.java` / `RefundInventoryPolicy.java` / `RefundFlowService.java` / `WithdrawFeeCalculator.java`）。
> 行号为**该次运行**行号；修复后请以重跑结果为准。

### A. 真缺口 —— 应补断言（共 29 条）

#### A1. `SettlementPartialRefundMath#copyOrderForPartialRefundEstimate`（8 条，预估副本丢字段）

| 行 | 被删的赋值 | 漏测后果 |
|---|---|---|
| 23 | `setOrderId` | 预估对象无单号，日志/追溯断链 |
| 25 | `setOriginalAmountCents` | **原价丢失 → 部分退款预估金额错**（原价是折扣前基数） |
| 28 | `setMemberDiscountCents` | 会员折扣丢失 → 预估多退 |
| 34 | `line.setSkuName` | 行名丢失，小票/审计文案降级 |
| 38 | `line.setBatchNo` | **批次丢失，追溯断链** |
| 39 | `line.setSlotId` | 货道丢失，补货/盘点对不上 |
| 40 | `line.setUnitCostCents` | **成本丢失 → 毛利/亏损口径失真** |
| 41 | `line.setConfidence` | 识别置信度丢失，争议取证缺证 |

#### A2. `SettlementPartialRefundMath#buildRemainingLines`（6 条，剩余行丢字段 → 改单/结算金额风险）

| 行 | 被删的赋值 | 漏测后果 |
|---|---|---|
| 132 | `setSkuName` | 剩余行无名 |
| 134 | `setUnitPriceCents` | **剩余行单价变 0 → 后续改单/结算按 0 计** |
| 136 | `setConfidence` | 置信度丢失 |
| 137 | `setBatchNo` | 批次丢失 |
| 138 | `setSlotId` | 货道丢失 |
| 139 | `setUnitCostCents` | **成本变 0 → 毛利虚高** |

> 注：该类注释标注的审计关键项 `activityId` / `activityDiscountCents`（L140-146）**已被测试覆盖**（不在存活清单内）——属「主线测了、映射字段没测全」。

#### A3. `SettlementPartialRefundMath#copyLine`（5 条，同 SKU 合并的副本丢字段）

L84 `setSkuName`、L88 `setBatchNo`、L89 `setSlotId`、L90 `setUnitCostCents`、L91 `setConfidence`。
`copyLine` 是 `mergeLinesBySku` 的副本来源（防就地污染，见 L52-60 的 2026-12-10 #10 注释），丢字段会让合并链路缺批次/成本/置信度。

#### A4. `SettlementPartialRefundMath#validatePartialRefundQuantities`（1 条真 + 1 条等价）

- **L102 `req.quantity() <= 0` 边界**：改成 `< 0` 后，**数量为 0 的退款行不再被拒**，会静默 `put` 一个不推进数量的 SKU 项。
- ⚪ L114 等价：变异点在异常消息文本内（`quantity - already` → `+`），只影响提示文案。

#### A5. `CommissionBaseCalc`（1 存活 + 1 无覆盖 ⇒ 佣金基数口径）

- **L33 `countable` 整体被替换为 `true` 仍存活**：现有测试只断言 `netGmv`，而 `REFUNDED` 用例 `refunded == paid`，使「漏排除」与「排除」都得 0。**必须直接断言 `countable(...)` 真假**，并补一条 `REFUNDED` 但 `refunded < paid`（退款带手续费/改单降价后再退）的用例，否则 `LineCommissionJob:182-183` 会超额发佣。
- **L59 `countableCount` 零覆盖**：`LineCommissionJob:183`（发佣单数）、`CommissionClawbackService:299`（冲正）直接依赖。

#### A6. `RefundInventoryPolicy#resolve`（2 条无覆盖 ⇒ 退款是否回库）

**L20 零覆盖**（`return true` 与 `return false` 两个变异体都存活）：`reason` 为空时返回 `defaultIfUnknown` 的分支**没有任何测试**。该方法被 `DisputeService:411,459,826,1068` 四处调用（两处默认 `true`），即「不填原因默认回库」无回归保护。

#### A7. `RefundFlowService`（3 条真 + 1 条无覆盖）

| 行 | 变异 | 漏测后果 |
|---|---|---|
| 92 | 删除 `setRefundMethod` | **`refund_flow.refund_method` 落 null 无人发现**，按渠道对账/审计失真 |
| 95 | 否定 `refundedAt == null ? now : refundedAt` | 未传时间时应默认 `now()`，该分支零覆盖 |
| 75 | `cumulative <= 0` 边界 | 调用方漏推进累计额时的**兜底幂等键**路径未测；键改坏会让不同金额退款共用 `idemKey`，被 `insertIgnore` 静默吞掉 |
| 104 | `truncate` 的 `s == null` 分支（NO_COVERAGE） | `reason` 为空时返回 null 未验证 |
| 107 | `t.length() <= max` 边界 | `length == max` 未覆盖；另注意 `max - 8` 实际后缀 `...[截断]` 为 7 字符，会多截 1 字符（安全方向，可不改） |

### B. ⚪ 等价变异体 —— **不要为此改生产代码**（6 条）

| 位置 | 为何等价 |
|---|---|
| `WithdrawFeeCalculator:31` `amountCents <= 0` | `amount=0` 时改装后仍被 `fee >= amountCents`（0≥0）拒绝，行为一致，仅文案不同 |
| `RefundFlowService:99` `inserted > 0` | `inserted=0` 时 `row.getFlowId()` 本就为 `null`，返回值不变 |
| `SettlementPartialRefundMath:114` | 变异点在异常消息字符串内，只改文案 |
| `SettlementPartialRefundMath:159` `amountCents<=0` / `leftQty<=0` | 0 值下 `scaled=0`，结果恒 0，与提前返回一致 |

> `SettlementPartialRefundMath:159` 的第三个变异（`totalQty <= 0` → `< 0` 导致除零）**不可达但建议补一条守卫测试**：唯一调用方传 `Math.max(1, quantity)`，但方法是包内可见 `static`，未来新调用方可能传 0。

### C. 修复后如何自证（必做，别只跑单测）

```powershell
mvn -f services/trade-service/pom.xml -Ppit -Dskip.admin.build=true test-compile
mvn -f services/trade-service/pom.xml -Ppit -Dskip.admin.build=true org.pitest:pitest-maven:mutationCoverage
# 看 target/pit-reports/mutations.xml 里 status='SURVIVED' 的条数
```

验收口径：A 段 29 条应全部转为 `KILLED`（+ `L159 totalQty` 守卫 1 条 = 30 条闭合）；B 段等价变异体允许继续存活，但需在报告里显式登记为等价，避免后来者反复"修"。目标：变异杀除率从 **78% → ≥95%**，测试强度 **80% → ≥95%**。（实测达成，见 §E）

### D. 本次扫描的边界（别把 78% 当成全仓结论）

只跑了 **5 个类 / 6 个测试类**：`SettlementPartialRefundMath`、`WithdrawFeeCalculator`、`CommissionBaseCalc`、`RefundInventoryPolicy`、`RefundFlowService`。
**未扫描**的资金/状态机大类：`SettlementService`、`WalletEngine`、`RevenueSplitService`、`RefundFlowService` 之外的退款链路、`DisputeService`、`CommissionClawbackService`、`LineCommissionJob`、`MachinePayeeBillService`。
需要扩面时改 `services/trade-service/pom.xml` 的 `pit` profile 里 `<targetClasses>` 即可（注意 `SettlementService` / `WalletEngine` 体量大且缺直接单测，建议第二轮单独跑）。

---

### E. 修复复跑结果（2026-12-23 17:48 实跑，只补测试断言，未改任何生产逻辑）

改动文件（仅 4 个测试类）：

| 测试类 | 新增断言/用例 | 对应变异体 |
|---|---|---|
| `SettlementPartialRefundMathTest` | +5 用例：预估副本全字段、剩余行全字段+金额按剩余数量缩放、`copyLine` 全字段、数量 `<=0`/空 SKU/空元素拒绝、`scaleByQuantity` `totalQty<=0` 守卫 | A1 8 条 + A2 6 条 + A3 5 条 + A4 1 条 + B 段除零守卫 |
| `CommissionBaseCalcFrozenGrossTest` | +3 用例：`countable` 状态真值表（含 `REFUNDED` 且 `refunded<paid` 直接断言 false）、该类订单净 GMV=0、`countableCount` 精确计数 | A5 2 条 |
| `RefundInventoryPolicyTest` | +1 用例：null/空串/纯空白原因 × 默认 true/false 双方向断言 | A6 2 条（零覆盖消除） |
| `RefundFlowServiceTest` | 原首用例补 `refundMethod` 与给定 `refundedAt` 断言；+5 用例：`refundedAt=null` 默认 now 时间窗、累计=0 兜底键含金额、不同金额兜底键不同不撞键、`reason=null` 落 null、`length==500` 不截断 | A7 4 条 + `length==max` 边界（共 5 个变异点） |

复跑命令（同 §C）后 `target/pit-reports/index.html` 与 `mutations.xml` 实测：

| 指标 | 基线（17:21） | 修复后（17:48） |
|---|---|---|
| 变异体总数 | 159 | 159 |
| KILLED | 124（78%） | **154（96.9%）** |
| SURVIVED | 31 | **5（全部为下表登记的等价变异体）** |
| NO_COVERAGE | 4 | **0** |
| 行覆盖率 / Mutation Coverage / Test Strength（PIT HTML 口径） | — | 96%（170/177）/ 97% / 97% |

**A 段全部条目均已转为 KILLED**（比基线新击杀 30 个变异体，124→154；`NO_COVERAGE` 4→0；剩余 5 个 `SURVIVED` 经逐条核对全部属于下方 B 段等价清单，无一条来自附录 A。附录 A 标题写 27 条，按表内逐行列出的行号计为 29 个位置，均已被杀）。

**等价变异体登记（这 5 个允许继续存活，后续不要再为此改生产代码）**：

| 类 | 行（本次） | Mutator | 等价原因 |
|---|---|---|---|
| `WithdrawFeeCalculator` | L31 | ConditionalsBoundaryMutator | `amount=0` 时即使进分支，`fee >= amountCents` 仍拒绝，仅提示文案不同 |
| `RefundFlowService` | L99 | ConditionalsBoundaryMutator | `inserted=0` 时 `row.getFlowId()` 本就为 `null`，返回值恒一致 |
| `SettlementPartialRefundMath` | L114 | MathMutator（消息内 `−`→`+`） | 位于异常消息字符串拼接内，只改提示文案 |
| `SettlementPartialRefundMath` | L159（`amountCents<=0` 与 `leftQty<=0` 共 2 个） | ConditionalsBoundaryMutator | 0 值下 `scaled=0` 结果恒 0，与提前返回等价；同行第三个变异 `totalQty<=0`（除零）已被新守卫测试杀死 |

边界声明不变：本次仍只扫这 5 个类，**78%/97% 都不是全仓结论**（`SettlementService`、`WalletEngine`、`RevenueSplitService`、`DisputeService`、`LineCommissionJob` 等未扫，见 §D）。

---

## 复验 + 全仓结论（2026-12-23 17:52，修复后重跑）

### 1. 第一轮修复已闭合：78% → **97%**

修复方只改测试（4 个测试文件 +281 行，**未动生产代码**），重跑同一组 5 类：

| 指标 | 修复前 | 修复后 |
|---|---|---|
| 生成变异体 | 159 | 159 |
| 杀死 | 124（78%） | **154（97%）** |
| 存活 | 31 | **5** |
| 无覆盖 | 4 | **0** |
| 测试强度 | 80% | **97%** |
| 变异类行覆盖 | 94% | **96%** |

**剩余 5 个全部是预判的等价变异体**，与附录 B 段完全吻合：

| 位置 | 变异 | 为何等价 |
|---|---|---|
| `SettlementPartialRefundMath:159` ×2 | `amountCents <= 0` / `leftQty <= 0` 边界 | 0 值下 `scaled=0`，结果恒 0，与提前返回一致 |
| `SettlementPartialRefundMath:114` | `quantity - already` → `+` | 变异在异常消息字符串内，仅改文案 |
| `RefundFlowService:99` | `inserted > 0` 边界 | `inserted=0` 时 `getFlowId()` 本就 null |
| `WithdrawFeeCalculator:31` | `amountCents <= 0` 边界 | `amount=0` 仍被 `fee >= amountCents`（0≥0）拒绝 |

> 附录 B 段第 6 条（`L159` 的 `totalQty <= 0` → 除零）**已被杀死** —— 说明「补守卫测试而非改代码」的建议被采纳，且有效。
> **结论：这一轮已收口，不要为了这 5 条再改代码。** 97% 是这批类的实际天花板（等价变异体不可杀）。

### 2. 全仓底账（静态扫，`services` + `edge` 全部模块）

| 模块 | main | test | 测试/主 |
|---|---|---|---|
| services/trade-service | 1025 | 681 | 0.66 |
| **services/common/common-core** | **477** | **0** | **0.00** |
| services/jiangyi-gateway | 30 | 23 | 0.77 |
| services/device-service | 17 | 13 | 0.76 |
| edge/device-simulator | 3 | 1 | 0.33 |
| **合计** | **1552** | **718** | **0.46** |

逻辑类（排除 DTO/VO/Request/Config/常量）：**287 个，其中 134 个（47%）没有同名 Test/IT**。

`trade-service` service 包内**资金/订单/库存语义类 102 个**，按「测试触达」分三档：

| 档位 | 数量 | 代表类（行数） | 含义 |
|---|---|---|---|
| 有直接 Test/IT | 49 | `PaymentService` 2088L、`CouponService` 1347L、`InventoryLotService` 1174L、`RevenueSplitService` 979L、`FundBillService` 697L、`ReconciliationService` 566L | **PIT 可直接选靶** |
| 仅被间接引用 | 44 | `OrderPaymentService` 2458L、`DisputeService` 1859L、`MerchantWithdrawService` 1844L、`UnpaidOrderService` 1092L、`BalanceRefundService` 1012L、`LineWithdrawService` 894L、`WalletEngine` 617L | 业务最重、断言最薄：**先补直接测试，再 PIT** |
| 任何测试都未引用 | 9 | `MerchantSettlementBillScheduler`、`WeChatPayoutAuthorizationService`、`RefundFailedManualReport`、`UnpaidOrderScheduler`、`DepositMonthlyRefundJob` 等 | PIT 只会报 NO_COVERAGE，**先写测试** |

### 3. 全仓结论（三条，按可执行性排序）

1. **第一轮方法有效且便宜**：39 秒/次，一轮就把 5 个资金类的断言从 78% 拉到 97%，且修复只加测试、零生产风险。**建议纳入资金类改动的本地自查**（不进 CI 卡点，避免拖慢 27–34 分钟的流水线）。
2. **第二轮 PIT 选靶建议**（有直接测试、逻辑重、规模适中，预计分钟级跑完）：
   `RevenueSplitService`（979L，分账恒等式 Σ分账=订单净额）、`ReconciliationService`（566L，对账）、`FundBillService`（697L，资金账单）、`SiteRentBillService`（576L）、`InventoryService`（382L，15 个测试引用）。
   ⚠️ **不要**现在对 `OrderPaymentService` / `DisputeService` / `MerchantWithdrawService` 上 PIT：1800–2500 行且无直接测试，变异体数量巨大、大量 NO_COVERAGE，性价比极低——它们是「先补测试」的靶子，不是「先 PIT」的靶子。
3. **最大空白不在断言质量，而在「有没有测试」**：
   - `common-core` 477 个 main 类 **0 个测试**（占全仓 main 的 31%）——不过多为 DTO，真正含逻辑的是常量/工具/枚举，适合用静态门禁而非 PIT 覆盖。
   - `trade-service` 有 44 个资金类**只靠间接引用**（业务最重的 `OrderPaymentService`/`DisputeService`/`MerchantWithdrawService` 全在这一档）。这类「大服务类」的正确路径是**先拆纯函数**（像 `SettlementPartialRefundMath` 那样），再对纯函数做 PIT——`DisputeService:1859` 行本身就是拆分信号。

### 4. 口径提醒（避免对外误报）

- **97% 只代表这 5 个类**，不是全仓变异覆盖率；全仓 PIT 尚未跑（成本高，需分批）。
- 「有同名 Test」≠「断言强」：`WithdrawFeeCalculator` 有 11 个测试仍曾被 `L31` 打穿；反之间接引用可能很强。**唯一可信口径是 PIT 实跑**。

---

## §F PIT 第二轮实测（2026-12-23 晚，5 个资金/账单类，仅测未改生产代码）

**运行方式**：为不改动共享 `services/trade-service/pom.xml`（其 `pit` profile 为并行会话未提交改动），复制临时 `pom-pit-r2.xml`（gitignore 已覆盖 `**/pom-pit*.xml`），分批替换 `<targetClasses>`/`<targetTests>` 后执行 `mvn -o -f services/trade-service/pom-pit-r2.xml -Ppit -Dskip.admin.build=true org.pitest:pitest-maven:mutationCoverage`，**临时 POM 跑完已删除**。

> **口径双列（务必一起看）**：`kill/gen` = 杀死数 / 生成变异总数（含无覆盖）；`kill/cov`（PIT 的 Test Strength）= 杀死数 /（杀死+存活），**不含无覆盖**。只看 `kill/cov` 会被「测试面极窄但杀得很干净」误导——`SiteRentBillService` 就是活例（97.6% 强度下 74% 变异无覆盖）。

| 类 | 生成变异 | 杀死 | 存活 | 无覆盖 | kill/gen | kill/cov（强度） |
|---|---:|---:|---:|---:|---:|---:|
| `InventoryService` | 94 | 57 | 11 | 26 | 60.6% | 83.8% |
| `ReconciliationService` | 166 | 80 | 37 | 49 | 48.2% | 68.4% |
| `SiteRentBillService` | 159 | 41 | **1** | **117** | **25.8%** | **97.6%** |
| `FundBillService` | 194 | 33 | 24 | 137 | 17.0% | 57.9% |
| `RevenueSplitService` | 303 | 205 | 62 | 36 | 67.7% | 76.8% |
| **合计（仅这 5 类）** | **916** | **416** | **135** | **365** | **45.4%** | **75.5%** |

明细 CSV（全部 500 条未杀死项：类/状态/方法/行号/mutator/描述）：`docs/PIT_ROUND2_SURVIVORS_2026-12-23.csv`。**以上数字仅代表这 5 个类，不是全仓指标。**

### 逐类根因判断与补测方向（按优先级，仍未改生产代码）

1. **P0 `RevenueSplitService`（62 存活集中在分账写库字段与重算边界）**
   - 真缺口：`resyncSubmittedSplitAfterPartialRefund`（L486–513，10 个存活：`setGrossCents`/`setPlatformCents`/`setRateBps`/`setFailureReason` 被删无人发现，L486/502/505 边界）；`clawbackWalletDelta`（L384–421，追回钱包差额条件否定/边界、`setFailureReason` 与 `OpsAlertDispatcher.sendAfterCommit` 被删无人发现）；`doRecordSplit`（L236–252，`setDeviceId`/`setRateBps`/`setSettleAfter`/`setSettlementBatchNo`/`setStatus` 被删无人发现）。
   - 根因推断：测试多用 `verify(mapper).save(any())` 或只断言返回成功，未用 `ArgumentCaptor` 校验落库实体字段与金额差；部分场景样例金额为 0 导致边界等价。
   - 建议：补 3 组捕获实体断言 + 非零金额样例（部分退后 gross/platform 按比例或净额变化的精确期望值）+ `verify(alertDispatcher, times(1)).sendAfterCommit(...)` / `never()`。
2. **P0 `SiteRentBillService`（74% 变异无覆盖，核心收付状态机完全没测）**
   - 唯一 1 个存活是 `blankToNull`（低价值）；真正的空白是 NO_COVERAGE：`markPaid`（32 个变异未覆盖，收款核销）、`doGenerateForContract`（23，按合同生成账单金额）、`generateAllInternal`（9）、`voidBill`（9，作废）、`isEffectiveInMonth`（7，纯日期判断）。
   - 建议：优先补 `isEffectiveInMonth`（纯函数：月初/月末/跨界/月中退租）、`markPaid`（正常核销→PAID、重复核销幂等/拒绝、金额不匹配拒绝）、`doGenerateForContract`（非零租金+优惠/免租期金额断言）、`voidBill`（状态白名单）。
3. **P0 `FundBillService`（毛利固化字段未断言 + 尾差/费率纯函数零覆盖）**
   - `doSolidifyMargin`（L520–531，11 存活）：`revenue - cogs` 改 `+` 存活、`setRevenueCents/setCogsCents/setMarginCents` 删除存活。根因明确：**现有测试没把成本 mock 成非零值**（未打桩的 `sumCogsCountable` 默认返回 0，`revenue-0 == revenue+0`），且没对 `marginLockMapper.save` 的入参做字段断言。注意口径：毛利=`revenue-cogs`，`writeOff` 是独立字段不混入该减法（改生产口径前先确认财务公式）。
   - 纯函数零覆盖（NO_COVERAGE）：`distributeActualFeeRemainder`（16 个变异，手续费尾差分摊——钱账对账关键）、`prorateCents`（7，比例摊金额）、`resolveChannelFeeBps`（8，费率配置解析）；查询侧 `listDailyBills`（26）/ `listLedger`（17）未测。
   - 建议：先测纯函数 `distributeActualFeeRemainder`（尾差总和守恒、多人整除正负向）、`prorateCents`（四舍五入边界），再补 `doSolidifyMargin` 非零成本 ArgumentCaptor 断言（含 P1-39 不同 `formulaVersion` 重跑返回 409）。
4. **P1 `ReconciliationService`（差异分类与渠道费率异常阈值断言弱）**
   - `classifyMismatch`（L476–485）：`>0`/`!=0` 边界、条件否定、`return Collections.emptyMap()` **替换返回值存活** → 说明测试根本没断言差异分类 Map 内容。
   - `checkChannelFeeAnomaly`（L445–459）：`×10_000d / platformTotal` 乘除互换、`absDiff >` 阈值边界、`&&` 条件否定存活 → 用例没构造「倍数互换后跨过告警阈值」的费率样例，或只 `verify(dispatcher, any()).send(anyString())` 未校验触发/不触发与文案中的 `actualFeeBps`。
   - NO_COVERAGE：`recordFailedRun` / `registerFailedRunAfterTx`（10+3，对账失败独立事务留痕）、`matchesReconKeyword`（9）。
   - 建议：`classifyMismatch` 用 `ReflectionTestUtils` 或直接对 `doReconcile` 输出断言 Map 精确键值（空/PLATFORM_ONLY/LEDGER_ONLY/正负 diff 各方向）；`checkChannelFeeAnomaly` 构造实际 bps 偏差在阈值两侧的具体数字断言 `alertDispatcher.send` 调用次数与内容含 `actualFeeBps=`。
5. **P2 `InventoryService`（多数存活为返回值未消费等价；仅退款留档有小缺口）**
   - 3 个 `restoreSingleItem` 存活中 2 个是 `restoreToBatch(...)` 返回值被替换为 `""`——调用方 `restoreForOrder` 循环**不消费**该方法返回值（`InventoryService.java:167`），当前调用链下行为不变，属等价/低价值。
   - 真小缺口：`doRecordRefundKeptGoods`（仅退款不回库审计流水留档，11 个 NO_COVERAGE）→ 补 1 条用例断言 `REFUND_KEPT` 流水 `deltaQty=0` 且带 `orderId` ref_id 即可。

### 边界再提醒
第二轮未跑 `OrderPaymentService`/`DisputeService`/`MerchantWithdrawService`（1800–2500 行，直接同名测试少，按预期应继续走「补特征测试 → 拆纯函数」路线）；它们的场景测试存在（见 §E 后讨论），并非零测试。
