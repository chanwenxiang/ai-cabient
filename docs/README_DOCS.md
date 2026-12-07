# AI Cabinet 文档索引

> **现行真源**：日常开发/测试先读 [MASTER_TEST_PLAN.md](MASTER_TEST_PLAN.md)（测试总真源）+ [CODEBASE_FOUNDATION.md](CODEBASE_FOUNDATION.md)（全仓底稿）+ [STARTUP_REFERENCE.md](STARTUP_REFERENCE.md)（端口/账号速查）。  
> 本文原为 2026-07 上线执行索引，已于 2026-09 收敛；历史分析见 `archive/`。

## 台账纪律（2026-11-12 起，门禁 `check:ledger-evidence` 兜底）

1. **锚点必须真实**：活文档反引号里写的 `check:*` 脚本名、`scripts/`·`docs/`·`.cursor/` 路径、Flyway 迁移/种子文件名，都会被门禁校验存在性——不存在即 CI 红。写「已验证/已落地」必须带锚点；没有锚点就老实写「未核实」。
2. **候选名不是锚点**：还没落地的门禁候选、计划中的文件，用普通文字书写（不加反引号），落地后再改成真名锚点。
3. **一次性报告用完即归档**：`git mv` 进 `archive/`（git 历史天然可追溯），活台账留在 docs 根；归档后引用方同步改路径（门禁会抓断链）。
4. **台账三元组（建议）**：状态 | 证据锚点（反引号书写）| 最后核实日期（仅人读，门禁**不**做日期过期校验——日期驱动门禁会到期自爆）。

---

## 现行文档（优先）

| 文档 | 说明 |
|------|------|
| [MASTER_TEST_PLAN.md](MASTER_TEST_PLAN.md) | **测试总真源 v2.1**：业务/UI/资金/权限/一致性/安全/性能/回归自动化/上线门槛；页面基线、**§2.7 UI/UX PR 最短验收**、改动→必跑映射（§7.0）、Playwright 纪律（§7.3）、CI 对照（§2.3）。**与其他测试文档冲突时以本文为准** |
| [CODEBASE_FOUNDATION.md](CODEBASE_FOUNDATION.md) | **全仓底稿**：架构、关键链路、测试资产、优化热点、验证矩阵 |
| [CODEBASE_INVENTORY.md](CODEBASE_INVENTORY.md) | **文件级清单**：Controller/端点/God 类/页面/测试包（精确测试点名） |
| [pass-notes/PASS_3A_MONEY.md](pass-notes/PASS_3A_MONEY.md) | **Pass 3A**：金钱链路分支表与补测清单 |
| [pass-notes/PASS_3B_DISPUTE.md](pass-notes/PASS_3B_DISPUTE.md) | **Pass 3B**：争议结案/退款/三端权限与补测清单 |
| [pass-notes/PASS_3C_MQTT.md](pass-notes/PASS_3C_MQTT.md) | **Pass 3C**：MQTT 开门/门事件/去重/ACK 与补测清单 |
| [pass-notes/PASS_3D_INVENTORY.md](pass-notes/PASS_3D_INVENTORY.md) | **Pass 3D**：库存/FEFO/货道实测/回库与补测清单 |
| [pass-notes/PASS_3E_MERCHANT_WALLET.md](pass-notes/PASS_3E_MERCHANT_WALLET.md) | **Pass 3E**：分账/钱包/提现/微信回退与补测清单 |
| [pass-notes/PASS_3F_OPS_GOD_CLASSES.md](pass-notes/PASS_3F_OPS_GOD_CLASSES.md) | **Pass 3F**：运营/商户神类切片；Ops Controller 按域拆分与 Facade 删除已落地 |
| [STARTUP_REFERENCE.md](STARTUP_REFERENCE.md) | 端口 / 账号 / 启动模式速查 |
| [LOCAL_SETUP.md](LOCAL_SETUP.md) | 本地联调完整说明 |
| [MODULES.md](MODULES.md) | 模块路径与职责 |
| [ARCHITECTURE.md](ARCHITECTURE.md) | 架构边界与识别策略 |
| [P3_EVALUATIONS_WALLET_AND_MARKETING_2026-10-01.md](P3_EVALUATIONS_WALLET_AND_MARKETING_2026-10-01.md) | **P3-1/P3-2 评估报告**：双钱包 9 方法×2 同构量化与 C/B/A 分级建议（巡检立即/提现编排下迭代/泛型账本观望）；营销三轨=三类业务不收敛（关闭） |
| [P3_4_DISPUTE_AUTO_WAIVE_DESIGN.md](P3_4_DISPUTE_AUTO_WAIVE_DESIGN.md) | **P3-4 超时争议自动免单设计稿（待评审）**：零资金移动论证、门控与防薅护栏、XXL 接线成本、三个待拍板问题 |
| [SYSTEM_COMPARISON_EASYGO_VS_AICABINET_2026-10-01.md](SYSTEM_COMPARISON_EASYGO_VS_AICABINET_2026-10-01.md) | **新旧系统全面对比**：前海易购弹簧柜（D:\ideaCode\easygo）vs 本仓——仓储三域（采购入库/盘点/补货）+ 核心业务域（订单支付争议/钱包分账/营销/设备/对账）+ 客户端（旧 6 触点 vs 双小程序）逐域对比；P1/P2/P3 分级建议（批次后置收货、盘点口径合一、在途单向化、双钱包抽公共账本等）与「明确不抄」红线；含旧系统 M8=第一代开门柜的血缘论证 |
| [DEMO_ACCOUNTS.md](DEMO_ACCOUNTS.md) | 演示账号矩阵 |
| [BUSINESS_FULL_TEST_MATRIX.md](BUSINESS_FULL_TEST_MATRIX.md) | **全业务测试矩阵 v1.2**：页面+L3 挂钩+权限/字典/边界；含 **P0 子集/证据/环境/H5≠小程序/自动化对照** |
| [BROWSER_MIN_UAT.md](archive/BROWSER_MIN_UAT.md)（已归档） | 最小浏览器 UAT（抽样） |
| [BROWSER_FULL_UAT_PLAN.md](archive/BROWSER_FULL_UAT_PLAN.md)（已归档） | 全量 UAT 计划（抽样场景编排） |
| [PRODUCTION.md](PRODUCTION.md) | 生产部署 |
| [VISION_QUECTEL_INTEGRATION.md](VISION_QUECTEL_INTEGRATION.md) | 端侧识别对接（替代已删除的云端 YOLO 文档） |
| [DEVOPS.md](DEVOPS.md) | 监控 / Sonar / Runner |
| [ADMIN_QUERY_CONVENTIONS.md](ADMIN_QUERY_CONVENTIONS.md) | 运营后台查询规范（统计类默认当天等约定） |
| [ADMIN_CRUD_TABLE.md](ADMIN_CRUD_TABLE.md) | CrudTable 统一表格壳（排序/多选/操作列/导入导出） |

---

## 上线与历史规划

| 文档 | 说明 |
|------|------|
| [GO_LIVE_EXECUTION_PLAN.md](GO_LIVE_EXECUTION_PLAN.md) | 2026-07 上线主计划（**含过时 YOLO 叙述**，文首有勘误） |
| [CODE_FIX_CHECKLIST.md](CODE_FIX_CHECKLIST.md) | 代码修复清单 |
| [production-launch-checklist.md](production-launch-checklist.md) | 上线门禁清单 |
| [PROD_ACCEPTANCE_PLAN_2026-12-03.md](PROD_ACCEPTANCE_PLAN_2026-12-03.md) | **上线收口总清单（现行验收真源，12-07 修订）**：单 SKU + ¥0.1 预授权 + 真支付真短信下的四端全场景收口；含四端矩阵、三层基线、真金预算、将邑识别双路径、UI 截图专项、多副本并发、跨天/跨月测法、支付宝分层阻塞；**§0.0 = 12-07 代码变更修订补丁（会话寿命/盘点双人复核/负余额合法/内部面白名单/2FA）**；上线前除两种免密外全收口 |
| [CODE_REVIEW_2026-12-CHECKLIST.md](CODE_REVIEW_2026-12-CHECKLIST.md) | **2026-12 代码审计清单（141 fixed / 0 open / 2 touched）**：P0~P3 域内修复状态与证据 |
| [three-end-full-audit-2026-09-15.md](three-end-full-audit-2026-09-15.md) | **2026-09-15 三端全面审查（现行审计真源，13 章）** |

### 历史 P0（2026-07 快照，供对照）

| 阻塞项 | 现行状态（2026-09） |
|--------|---------------------|
| 无营业执照 | 仍属行政阻塞 |
| Mock 支付 | 仍需真实商户号；dev 可 mock |
| 未对接硬件 | edge/android + 模拟器；真柜协议持续联调 |
| 通用 YOLO 模型 | **策略已变**：不做云端自研 YOLO，改端侧识别 |

---

## 快速导航

| 角色 | 推荐阅读 |
|------|----------|
| 开发 / 测试 | **MASTER_TEST_PLAN（测试总入口）** → CODEBASE_FOUNDATION → STARTUP_REFERENCE → BUSINESS_FULL_TEST_MATRIX（明细分册）→ BROWSER_MIN_UAT |
| 后端 | CODEBASE_FOUNDATION §3–§5 → ARCHITECTURE → VISION_QUECTEL |
| 前端 | CODEBASE_FOUNDATION §6 → BUSINESS_FULL_TEST_MATRIX → BROWSER_* → MODULES |
| 运维 | PRODUCTION → DEVOPS → production-launch-checklist |
| 项目经理 | GO_LIVE（勘误后）→ CODE_FIX_CHECKLIST |

---

## 历史归档

已归档至 [docs/archive/](archive/)：

- `ANALYSIS_*`（各端 2026-07 分析）
- `BROWSER_FULL_UAT_REPORT` / `TRACKING` / `REGRESSION_TRACKING`
- `TEST_REPORT_2026-08-13.md`、`THREE_END_DATA_VALIDATION_REPORT.md`（点状验收报告）
- `superpowers/`（设计会话）
- `uat-screenshots/`（旧截图证据）
- **2026-09-15 归档的迭代稿**（同主题多轮修订，仅保留末版结论，正文交叉引用组内自洽）：
  - `final-audit-2026-09-13.md`（被 `three-end-full-audit-2026-09-15.md` 取代）
  - `ui-audit-2026-09-12{,-r2}.md`、`ui-audit-r3-2026-09-12.md`、`ui-audit-r3-verify-2026-09-12.md`、`ui-audit-merged-2026-09-12.md`（UI 五轮审计 5 份）
  - `audit-fix-verification-2026-09-15.md`、`audit-fix-verification-{r2,r3,r4}-2026-09-15.md`（整改核验 R1~R4 共 4 份）

**已删除（勿再引用）**：`OPEN_CABINET_DATA_COLLECTION.md`、`VISION_SKU_MODEL.md`、`VISION_YOLO_TEST.md`、verify-vision-model.ps1 及一批一次性 Sonar/编码修复脚本。

---

**索引更新日期**: 2026-12-03
