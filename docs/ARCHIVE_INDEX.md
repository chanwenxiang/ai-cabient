# 历史报告归档索引（ARCHIVE_INDEX）

> 建立：2026-12-24（批次 C 活文档拆分归档·保守版第一步）
> 定位：本文件只做**索引与失效标注**，不移动、不删除、不改写任何历史报告正文——移动会断链接与门禁引用，须逐份核引用后另行处理（方案见文末）。

## 阅读纪律（先读这段）

- 本索引收录的文档均为**历史快照**：结论截至其标注日期，**可能已失效、已被后续修复或被更新的报告取代**。
- 判断「项目现在如何」时，权威顺序：**代码与实测 > [PROJECT_KNOWLEDGE.md](PROJECT_KNOWLEDGE.md) 现行章节（§0–§8、§10、§11）与最新 Changelog > 本索引所列历史报告**。
- 历史报告的价值在**追溯**：当时发现了什么、为什么这样决策、修复编号（MA-/CB-/WA- 等）从哪来。引用其中的问题结论前，必须回代码复核是否仍成立。
- 文件名日期为报告时点；无日期者以目录归属与主题判断年代，标注「日期见正文」。
- 新增审计/审查报告时：文件名带日期，并同步在本索引登记一行；报告结论被后续工作推翻时，在本索引对应行追加「已被 X 取代」，不要改报告正文。

## 一、docs 根目录：审计 / 审查报告（未归档，最高误读风险）

这些报告与活文档同处根目录，最容易被当成现状。全部按历史快照对待。

| 日期 | 文件 | 一句话主题 |
|---|---|---|
| 2026-10-13 | [AUDIT_LEDGER_2026-10-13.md](AUDIT_LEDGER_2026-10-13.md) | 审计台账总册（252KB），早期问题登记与处置状态 |
| 2026-10-16 | [AUDIT_DECISION_BRIEF_2026-10-16.md](AUDIT_DECISION_BRIEF_2026-10-16.md) | 审计决策简报，待拍板项汇总 |
| 2026-10-16 | [AUDIT_B1_EXTENDED_FUND_2026-10-16.md](AUDIT_B1_EXTENDED_FUND_2026-10-16.md) | B1 资金域扩展审计 |
| 2026-10-16 | [AUDIT_F2_F3_F4_DECISION_BRIEF_2026-10-16.md](AUDIT_F2_F3_F4_DECISION_BRIEF_2026-10-16.md) | F2/F3/F4 决策简报 |
| 2026-11-09 | [AUDIT_FOUR_END_2026-11-09.md](AUDIT_FOUR_END_2026-11-09.md) | 四端审计（R 系列前身） |
| 2026-11-10 | [AUDIT_FOUR_END_R3_2026-11-10.md](AUDIT_FOUR_END_R3_2026-11-10.md) | 四端审计 R3 轮 |
| 2026-11-10 | [AUDIT_FOUR_END_R4_2026-11-10.md](AUDIT_FOUR_END_R4_2026-11-10.md) | 四端审计 R4 轮 |
| 2026-11-10 | [AUDIT_OVERNIGHT_STATE_2026-11-10.md](AUDIT_OVERNIGHT_STATE_2026-11-10.md) | 通宵审计批次状态记录 |
| 2026-11-11 | [AUDIT_FOUR_END_OVERNIGHT_FINAL_2026-11-11.md](AUDIT_FOUR_END_OVERNIGHT_FINAL_2026-11-11.md) | 四端通宵审计终版（11-11） |
| 2026-11-12 | [AUDIT_FOUR_END_OVERNIGHT_FINAL_2026-11-12.md](AUDIT_FOUR_END_OVERNIGHT_FINAL_2026-11-12.md) | 四端通宵审计终版（11-12，取代 11-11 版） |
| 2026-11-12 | [AUDIT_FOUR_END_R20_2026-11-12.md](AUDIT_FOUR_END_R20_2026-11-12.md) | 四端审计 R20 轮（204KB） |
| 2026-11-12 | [AUDIT_FOUR_END_R22_2026-11-12.md](AUDIT_FOUR_END_R22_2026-11-12.md) | 四端审计 R22 轮 |
| 2026-11-12 | [AUDIT_STRUCTURAL_BACKLOG_2026-11-12.md](AUDIT_STRUCTURAL_BACKLOG_2026-11-12.md) | 结构性积压清单 |
| 2026-11-12 | [AUDIT_FIX_QUALITY_VERIFICATION_2026-11-12.md](AUDIT_FIX_QUALITY_VERIFICATION_2026-11-12.md) | 审计修复质量核验 |
| 2026-11-12 | [AUDIT_R18_R22_FIX_QUALITY_2026-11-12.md](AUDIT_R18_R22_FIX_QUALITY_2026-11-12.md) | R18–R22 修复质量核验 |
| 2026-11-12 | [AUDIT_R23_PLAN_2026-11-12.md](AUDIT_R23_PLAN_2026-11-12.md) | R23 审计计划 |
| 2026-11-15 | [AUDIT_R23_COMBINED_2026-11-15.md](AUDIT_R23_COMBINED_2026-11-15.md) | R23 合并审计报告 |
| 2026-11-15 | [AUDIT_R23_INDEPENDENT_2026-11-15.md](AUDIT_R23_INDEPENDENT_2026-11-15.md) | R23 独立审计报告 |
| 2026-11-15 | [AUDIT_R23_CROSSCHECK_2026-11-15.md](AUDIT_R23_CROSSCHECK_2026-11-15.md) | R23 交叉核对 |
| 2026-11-15 | [AUDIT_FOUR_END_R23_2026-11-15.md](AUDIT_FOUR_END_R23_2026-11-15.md) | 四端审计 R23 轮 |
| 2026-11-28 | [ALIPAY_PAYMENT_AUDIT_2026-11-28.md](ALIPAY_PAYMENT_AUDIT_2026-11-28.md) | 支付宝支付审计 |
| 2026-12-04 | [AUDIT_GATE_LEDGER_2026-12-04.md](AUDIT_GATE_LEDGER_2026-12-04.md) | 审计门禁台账（门禁现状以 scripts/ 与 CI 为准） |
| 2026-12-09 | [TRADE_FINANCE_REVIEW_2026-12-09.md](TRADE_FINANCE_REVIEW_2026-12-09.md) | 交易/财务审查 |
| 2026-12-09 | [CONSUMER_MP_REVIEW_2026-12-09.md](CONSUMER_MP_REVIEW_2026-12-09.md) | 消费者小程序审查（12-09） |
| 2026-12-09 | [MERCHANT_MP_REVIEW_2026-12-09.md](MERCHANT_MP_REVIEW_2026-12-09.md) | 商户小程序审查 |
| 2026-12-09 | [ADMIN_REVIEW_2026-12-09.md](ADMIN_REVIEW_2026-12-09.md) | 运营后台审查 |
| 2026-12-10 | [CONSUMER_MP_REVIEW_2026-12-10.md](CONSUMER_MP_REVIEW_2026-12-10.md) | 消费者小程序审查（12-10，174KB，取代 12-09 版） |
| 2026-12 | [CODE_REVIEW_2026-12.md](CODE_REVIEW_2026-12.md) / [.html](CODE_REVIEW_2026-12.html) | 12 月代码审查（md 与 html 同内容双格式） |
| 2026-12 | [CODE_REVIEW_2026-12-CHECKLIST.md](CODE_REVIEW_2026-12-CHECKLIST.md) | 12 月代码审查清单 |
| 2026-12 | [UI_REVIEW_2026-12.md](UI_REVIEW_2026-12.md) / [.html](UI_REVIEW_2026-12.html) | 12 月 UI 审查（md 与 html 双格式） |
| 2026-12 | [UI_ACCEPTANCE_2026-12.html](UI_ACCEPTANCE_2026-12.html) | 12 月 UI 验收页 |

## 二、docs 根目录：带日期的快照 / 决策 / 计划类

非审计报告，但同样是时点快照；其中决策类文档的结论可能已落地或被推翻，引用前查 PROJECT_KNOWLEDGE Changelog。

| 日期 | 文件 | 一句话主题 |
|---|---|---|
| 2026-09-17 | [COMPETITOR_BENCHMARK_AND_ROADMAP_2026-09-17.md](COMPETITOR_BENCHMARK_AND_ROADMAP_2026-09-17.md) | 竞品基准与路线图（现行台账为 COMPETITOR_BENCHMARK.md） |
| 2026-10-01 | [SYSTEM_COMPARISON_EASYGO_VS_AICABINET_2026-10-01.md](SYSTEM_COMPARISON_EASYGO_VS_AICABINET_2026-10-01.md) | 旧系统 EasyGo 与本系统对比 |
| 2026-10-01 | [P3_EVALUATIONS_WALLET_AND_MARKETING_2026-10-01.md](P3_EVALUATIONS_WALLET_AND_MARKETING_2026-10-01.md) | 钱包与营销 P3 评估 |
| 2026-10-11 | [JIANGYI_ONLY_FINAL_VERDICT_2026-10-11.md](JIANGYI_ONLY_FINAL_VERDICT_2026-10-11.md) | 将邑独占路线终局裁决 |
| 2026-10-15 | [TRI_CLIENT_BACKLOG_2026-10-15.md](TRI_CLIENT_BACKLOG_2026-10-15.md) | 三端积压清单 |
| 2026-10-16 | [OLD_EASYGO_MONEY_LOGIC_2026-10-16.md](OLD_EASYGO_MONEY_LOGIC_2026-10-16.md) | 旧系统资金逻辑记录（对照参考，非本系统口径） |
| 2026-10-18 | [POINTS_IDENTITY_DECISION_BRIEF_2026-10-18.md](POINTS_IDENTITY_DECISION_BRIEF_2026-10-18.md) | 积分恒等式决策简报（已落地，见 PROJECT_KNOWLEDGE §10 G10） |
| 2026-10-26 | [PASSWORD_FREE_ONBOARDING_EMAILS_2026-10-26.md](PASSWORD_FREE_ONBOARDING_EMAILS_2026-10-26.md) | 免密开通往来邮件汇编（122KB） |
| 2026-10-26 | [PAYSCORE_INTERACTION_SPEC_2026-10-26.md](PAYSCORE_INTERACTION_SPEC_2026-10-26.md) | 支付分交互规格快照 |
| 2026-11-13 | [PENDING_DECISIONS_5_2026-11-13.md](PENDING_DECISIONS_5_2026-11-13.md) | 五项待决策清单 |
| 2026-11-14 | [PENDING_DECISIONS_R23_2026-11-14.md](PENDING_DECISIONS_R23_2026-11-14.md) | R23 待决策清单 |
| 2026-11-22 | [BUSINESS_GAP_RECHECK_2026-11-22.md](BUSINESS_GAP_RECHECK_2026-11-22.md) | 业务缺口复核 |
| 2026-11-22 | [GO_LIVE_ACCEPTANCE_2026-11-22.md](GO_LIVE_ACCEPTANCE_2026-11-22.md) | 上线验收快照（尚无生产环境，勿当现行上线状态） |
| 2026-12-03 | [PROD_ACCEPTANCE_PLAN_2026-12-03.md](PROD_ACCEPTANCE_PLAN_2026-12-03.md) | 生产验收计划快照 |
| 2026-12-04 | [P0_FIX_PLAN_2026-12-04.md](P0_FIX_PLAN_2026-12-04.md) | P0 修复计划 |
| 2026-12-06 | [DISPUTE_UAT_SEED_FIX_2026-12-06.md](DISPUTE_UAT_SEED_FIX_2026-12-06.md) | 争议 UAT 种子数据修复记录 |
| 2026-12-23 | [AI_TOOLCHAIN_RECOMMENDATION_2026-12-23.md](AI_TOOLCHAIN_RECOMMENDATION_2026-12-23.md) | AI 工具链推荐 |
| 2026-12-23 | [BUSINESS_LOGIC_CHECK_TOOLS_2026-12-23.md](BUSINESS_LOGIC_CHECK_TOOLS_2026-12-23.md) | 业务逻辑检查工具盘点 |
| 2026-12-23 | [PIT_ROUND2_SURVIVORS_2026-12-23.csv](PIT_ROUND2_SURVIVORS_2026-12-23.csv) | PIT 变异测试第二轮存活明细数据 |

## 三、docs/archive/（已归档，40 份文件 + 4 个子目录）

已明确归档的历史材料，默认不作为现状依据。代表性文件（全量以目录为准）：

- 审计类：`final-audit-2026-09-13.md`、`ui-audit-2026-09-12*.md`（5 份）、`AUDIT_FULL_SWEEP_2026-10-18.md`、`AUDIT_THREE_END_FULL_2026-10-18.md`（+附录）、`AUDIT_DEV_DRIFT_RECONCILIATION_2026-10-16.md`、`audit-fix-verification*-2026-09-15.md`（4 份）
- 分析类：`ANALYSIS_*.md`（后端/消费者/商户/admin/硬件 5 份）、`BUSINESS_GAP_ANALYSIS_2026-10-06.md`、`OLD_EASYGO_VS_AICABINET_DIFF_2026-10-15.md`
- 决策类：`ROADMAP_DECISIONS_2026-09-21.md`、`WALLET_UNIFY_DECISION_BRIEF_2026-10-18.md`、`EMPTY_TABLES_DISPOSITION_2026-11-02.md`、`OPS_SLOT_LEGACY_2026-11-05.md`
- 报告类：`TEST_REPORT_2026-08-13.md`（108KB，最早一份）、`CONSUMER_MP_OPTIMIZATION_REPORT_2026-09-24.md`、`THREE_END_DATA_VALIDATION_REPORT.md`、`BROWSER_*_UAT*.md`（7 份浏览器 UAT 计划/跟踪/报告）
- 指南类（时点操作指南，可能已过期）：`PAYSCORE_*_2026-10-27.md`（2 份）、`EASYGO_SITES_EXPORT_GUIDE_2026-10-27.md`、`WECHATPAY_BACKSTONE_SCREENSHOT_GUIDE_2026-10-27.md`
- 子目录：`archive/audit/`（见下节）、`archive/ops/`、`archive/superpowers/`、`archive/uat-screenshots/`

## 四、docs/archive/audit/（23 份，2026-09 ~ 2026-10 审计批次）

- 大报告：`three-end-full-audit-2026-09-15.md`（313KB）、`THREE_END_FULL_REVIEW_2026-09-27.md`、`CODE_AUDIT_REPORT_2026-10-05.md` 与 `_FULL` 版
- 2026-10-13 分轨审计 13 份：`AUDIT_TRACK_A/B1–B9/C/D/E/F1_*_2026-10-13.md`（三端缺口、资金/会话/结算/将邑/商户/仓储营销/鉴权/运营 API、admin 流程、旧系统差异、将邑接口缺口、配置卫生）
- 其他：`audit-backlog-verification-2026-09-18.md`、`FIX_QUEUE_2026-10-05.md`、`JIANGYI_MIGRATION_AUDIT_2026-10-11.md`、`SECURITY_BEST_PRACTICES_REPORT.md`、`README.md`（该目录自有索引）

## 五、docs/module-audit/（模块审计工作区，半活文档）

- `ISSUES.md`（657KB，2026-12-21 仍在更新）：问题台账，**open 项仍有参考价值，closed 项为历史**；引用前看条目状态，不要整份当现状。
- `COMMIT_AUDIT_2026-11-28.md`、`T0-INBOX-2026-11-02.md`：时点审计快照。
- `PLAN.md`、`AUTO-RUN-HANDOFF.md`、`regression-index.md`、`README.md`：审计流程与索引，流程口径以现行门禁/CI 为准。
- 子目录 `evidence/`、`R23/`、`rounds/`、`seeds/`、`templates/`：取证与模板，历史证据不回改。

## 六、其他目录（不逐份登记）

- `docs/evidence/`、`docs/uat/`、`docs/uat-screenshots/`、`docs/consumer-mp-verify-2026-09-24/`、`docs/pass-notes/`、`docs/plans/`、`docs/recovery/`、`docs/sql/`、`docs/testing/`、`docs/figures/`：取证、验收、计划与截图材料，均为时点产物；其中 `docs/uat/UAT-REVIEW-FINDINGS.md`、`docs/uat/AUDIT_FULL_BROWSER_UAT.md` 属审查类，同样按历史快照对待。
- 活文档不在本索引范围：PROJECT_KNOWLEDGE、MODULES、ARCHITECTURE、LOCAL_SETUP、STARTUP_REFERENCE、DEPLOYMENT_CHECKLIST、PRODUCTION、DEVOPS、JIANGYI_*（设计/清单）、engineering/lessons-learned 等以「无日期文件名 + 持续更新」为特征，现状以其最新内容与代码实测互证。

## 后续拆分方案（未执行，待逐项核引用后分批做）

保守版只做了索引与标注。真正的拆分/移动按以下顺序，每步一个 PR、同步改引用、跑文档门禁：

1. **PROJECT_KNOWLEDGE 瘦身**（832KB/4064 行，其中 §12 Changelog 占约 3360 行、230 个按日条目）：
   - §12 Changelog 按月拆为 docs/changelog 目录下的 YYYY-MM.md 月文件（2026-09 ~ 2026-12，拟建），主文件只留最近一个月 + 链接；拆前先全文搜 `PROJECT_KNOWLEDGE` 与 `§12` 的引用点（AGENTS.md、README、.cursor/rules、skills、门禁脚本），锚点链接逐个改。
   - §8 已解决问题领域地图（约 344 行）拆为 docs 下的 SOLVED_PROBLEMS_MAP.md（拟建），主文件留索引行。
   - 目标：主文件 <100KB，只留 §0–§7、§10、§11 与近月 Changelog。
2. **根目录历史报告移入 `docs/archive/audit/`**：本索引第一、二节共约 50 份。移动前逐份搜文件名引用（代码注释、门禁、其他文档）；有门禁钉住路径的（如竞品台账类）先改门禁再移。移后在本索引更新路径，保留原文件名不变以便追溯。
3. **ISSUES.md / lessons-learned.md 按状态拆**：open 留活文档，closed 按季度归档 `docs/archive/`；拆前确认编号引用（lessons #N 被大量代码注释与文档引用，编号不得变）。
4. **COMPETITOR_BENCHMARK.md（645KB）**：先确认是否仍在维护（有门禁 `check:competitor-benchmark`），若停更则整体标注归档并同步改门禁口径。
5. **加轻门禁**（与批次 C 门禁分级合并考虑）：活文档体积上限、docs 根目录新增带日期报告必须登记本索引、内部链接有效性。先人工执行一轮再固化为门禁，避免新门禁一上来全红。

## 维护

- 本索引与 PROJECT_KNOWLEDGE 头部导航互链；任一处更新归档口径时同步另一处。
- 数字口径（2026-12-24 实测）：docs 共 549 个 md、根目录 121 个条目；本索引登记根目录历史报告 50 份（第一节 31 份含双格式、第二节 19 份），archive/ 40 份文件，archive/audit/ 23 份。
