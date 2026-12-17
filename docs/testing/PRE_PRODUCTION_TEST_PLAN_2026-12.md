# AI Cabinet 生产前全量测试计划（2026-12）

> **状态**：待评审（Draft for Review）
> **适用**：生产上线前的全量业务、接口、三端小程序、非功能与上线演练
> **定位**：这是上线放行的主依据，不是"有空跑一下"的参考清单。所有结论以证据为准，不采信口头"已测/已绿"。
> **前身**：[UAT_TEST_PLAN_V3.md](../uat/UAT_TEST_PLAN_V3.md)（按轮次手工计划，实际只稳定执行了 R1 主链）

---

## 0. 文档控制与使用方式

| 项 | 内容 |
|----|------|
| 文档版本 | **v1.0.1（冻结放行基线）**：在 v1.0-final 冻结基线基础上纳入冻结后第十五轮收口（N-002 / CB-106 线长投放口径）与 N-004 对象存储凭证专项测试用例（§D7-04~D7-07）；后续变更走 v1.1，只修订既有条款、不再新增章节；新增场景统一进 §21 未纳入项 |
| 维护人 | 测试负责人 |
| 评审人 | 产品 / 后端 / 前端 / 小程序 / 运维 / DBA / 安全 |
| 适用范围 | 运营后台、后端全部接口、微信消费端、微信商户端、支付宝消费端 |
| 不在范围 | 支付宝壳小程序（仅静态页，做一次文案/页面抽查）、H5（只作辅助排查，不作验收面） |
| 变更记录 | v4 初版；v5 第一轮评审修正 SQL/OpenAPI/费率/库存/将邑/漏项/命令纪律；v6 第二轮评审修正将邑断链、deleteBatchNoNew、消费者流水、paid_amount、漏项端点、DemoData、OTA、XXL 单点、计数；v7 第三轮收口：门禁进 §14.2 前置、P0 计数 11、paid/refunded 基线、端点计数 81；v8 第四轮收口：§1.2 与 §12 对齐；v9 第五轮收口：1000 VU 改「记录拐点/环境天花板」，补结算闭环重跑风控约束；v10 第六轮收口：Controller 118、盘点主线、仅回滚应用、RTO/RPO、开关台账、生产配置基线、渠道净额/券并发/价格快照/押金/通知送达/隐私、两态门槛、容量模型；v11 第七轮收口：压测脚本硬编码前置；v12 第八轮收口：URL 约 904 级、非 REST（WS/Actuator/MQTT）、分层执行；v13 第九轮收口：ACT-C2 改空对象基线 + 非空即重评；v14 第十轮收口：B13–B17/§12.8/§12.9 归属、支付策略组合矩阵、P0 压测前置、开关三列、B18–B23、C8/C9、R16–R18、D-Day 运行手册；v15 第十一轮收口：单实体柜 + device-simulator 策略；v16 第十二轮收口：B21/B23 能力态 N/A、B22 真实入口、B15 并发断言、§5.4 四条基线、阶段/工作流语义、xxljob-handlers.json、soak；v17 第十三轮收口：B19 证据分层、§12.4 三条等式、§18.2 阈值表、soak 链路、基线快照落盘；v18 第十四轮收口：ISSUES 复核手段与复核表、§18.1 补 XXL-JOB/Redis 备份与恢复验证、§12.4 券等式改累计发放口径、P0 补将邑联调窗口、§12.2 补供应链扫描；v1.0-final 冻结：部署 SHA 取证方式、§18.2 与 §18.5 对齐、恢复演练脱敏隔离、拆出放行门禁清单、新增 §21 未纳入项；v1.0.1（冻结后第十五轮收口 + 2026-12-16 勘误）：N-002 平台券成本台账落地，B23 补商户范围/自营与非自营测试口径与台账断言；CB-106 线长投放范围由 N/A 改为 `LINE_MANAGER` 必测口径，并补入 §B15 功能用例与 §15.1 执行流程归属；§21 补登 N-004 并补入 §D7-04~D7-07 对象存储凭证专项用例与 §15.1 执行归属 |

**给其他 AI 评审时，请按 §19 的评审问题清单逐条给意见**；有分歧的地方直接引用章节号，例如"§12.3 性能阈值缺失"。

### 0.1 评审反馈核实记录（避免把别人的错误抄进来）

| 反馈 | 核实结果 | 处理 |
|------|----------|------|
| `cabinet_order.total_cents` / `qty` / `merchant.name` 列名错 | 属实：实际是 `total_amount_cents`、`quantity`、`merchant_name` | 已改 §5.4/§6.2 |
| `wallet_account` 漏消费者余额 | 属实：消费者在 `user_account.balance_cents`；`wallet_account` 是 MERCHANT/LINE/STAFF 三域 | 已改 §5.4/§12.4 |
| 生产不能用 `/v3/api-docs` | 属实：`application-prod.yml` 关闭 springdoc | 已改 §11 |
| `scripts/testing/` 与校验脚本不存在 | 属实：目录和脚本均未创建 | 已标 P0 前置，见 §14.2/§17 |
| 费率默认 `platform_rate_bps=1000` | **部分不实**：V15 初始列默认确为 1000，但 V382 已改为 0 并回填，当前 `Merchant`/`MerchantService` 缺省也是 0 | 计划要求**实测当前库值**并同时覆盖 0 与非 0，见 §B4 |
| 「三层账」含 `sku_catalog` | 不成立：`sku_catalog` 无库存列；柜内真值是 `device_sku_inventory` + 批次账 | 已改 §B3/§12.4 |
| 「出库→在途增加」 | 不成立：分仓→柜是补货员自提自送，无在途段；差额记 `remainder_qty` | 已改 §A8-05/§B1 |
| Controller「81 根路径」 | 实测全 services 精确字面量 **81 个**去重根路径（trade-service 79 个）；Controller 文件共 **118** 个（trade 103 / jiangyi-gateway 14 / device-service 1） | 已按"全 services 81 / trade 79 / 118 文件"表述 |
| 81 根路径被当成端点数 | 实测**方法级映射 901 处**（trade 839 / jiangyi-gateway 58 / device-service 4）；多路径注解展开约 **904 个 URL** | 已区分「81 类级根路径 vs 约 904 URL」，工作量按 URL 算；§11.3 补非 REST 面 |
| B21 只有预警、无自动停售 | 实测只有 `expiryAlertJob`（预警）；无「效期批次自动停售/报废」handler | 已拆成「预警可测」+「自动停售能力态待确认，未实现记 N/A」 |
| B23 券成本归属无字段 | `CouponDefinition` 无成本承担方；`RevenueSplit`/`ProfitSharing` 无 coupon 引用 | 已改为能力态待确认；2026-12-15 N-002 按「只记平台券成本台账、不改分账」落地，见 §B23 与 §21 |
| B19 证据粒度混用 | `payment_reconciliation` 按 `UNIQUE(recon_date, channel)` 聚合（V9），是日×渠道汇总，无法定位单笔 | 已改为「单笔看 `payment_operation` 失败行；对账只证明差异已计入某日某渠道 `diff_cents`」 |
| §12.4 券等式恒真 | 只统计有效持有量时，已用/已过期券不计入，左边永远小于上限 | 已改为累计发放口径（不筛 `status`）+ `issuedCount` 回填值 = 该 count |
| 盘点未进主线 | 属实：柜机 `stocktake-door`/`door-stocktake`/`stocktake-events`/`stocktake-evidence` 5 端点、仓内 `MerchantWarehouseStocktakeController`、商户端 `device-stocktake`/`warehouse-stocktake` 页均存在 | 已补 A8-09、B13 |
| 漏项：PayScore/XXL-JOB/将邑/发票/租赁/OTA/公众号/短信/增长风控 | 属实：均已核实存在 | 已补 §B11/§B12/§9.5/§10.6 |

---

## 1. 测试目标与放行标准

### 1.1 目标

1. 证明从 0 到 1 的开业链路可走通：主数据 → 采购 → 入库 → 补货 → 首单销售 → 分账。
2. 证明日常运营循环可重复：补货 → 销售 → 结算/对账 → 提现 → 退款/争议 → 效率复盘。
3. 证明资金、库存、权限、状态机在真实业务串联下不变量成立。
4. 证明后台 + 三个小程序在真实操作下跨端一致。
5. 证明全量接口面没有明显的 500、越权、参数校验缺失和分页越界。
6. 证明将邑第三方链路可独立跑通、可定位、可隔离。
7. 证明 PayScore、定时任务/XXL-JOB、发票、租赁、场地租金、OTA、公众号、短信、增长风控等生产面可用。
8. 证明上线可回滚、可观测、可清理，不把测试数据带进生产。

### 1.2 硬性放行门槛（全部满足才可放行）

- [ ] 主线 A（开业上线）A0–A9 全部通过。
- [ ] 主线 B（日常运营）B1–B23 全部通过，或按能力态记 N/A 并写明原因（B21 自动停售按开关实测结果判定；B23 已按 N-002 落地，口径见 §B23）；资金/库存不变量全部有证据。
- [ ] 主线 C（异常/并发/负向）C1–C9 全部通过或有明确豁免。
- [ ] 主线 D（将邑全流程）D0–D9 全部通过或有明确豁免。
- [ ] **P0 前置清零**：`docs/module-audit/ISSUES.md` 中标记 `fixing` 的 P0/P1 必须在 P0 阶段逐条复核（源码已改 ≠ 已提交 ≠ 已部署 ≠ 已实测）；未复核完不得进入主线执行。
- [ ] 无未关闭的 P0；P1 要么关闭，要么列入「上线阻塞清单」并由产品/技术负责人签字确认不阻塞本次范围。
- [ ] P2 缺陷有明确豁免记录（影响、规避方式、负责人、后续计划）。
- [ ] 全量 URL 处置率 100%（约 904 个；PASS / FAIL / BLOCKED / N/A），无"未处置"；非 REST 面（WS/Actuator/MQTT）同样 100% 登记。
- [ ] 页面覆盖：消费端 24 页、商户端 39 页、支付宝关键页、后台 80 个菜单路径（实测 80，含 `/profile`；后台按 §15.1 并行/分层抽样，但每个菜单至少有一次可复核证据）。
- [ ] 单实体柜策略确认：写路径/并发/压测优先 `edge/device-simulator`；唯一实体柜只做真机冒烟；数据前缀/快照/清理已就绪。
- [ ] 资金基线对平：消费者余额、三域钱包、订单、分账、对账、库存差额逐笔可解释。
- [ ] 测试数据残留为 0，且负向对照证明清理查询有效。
- [ ] 备份/恢复/回滚演练通过。
- [ ] 监控与告警在测试中真实触发过一次。
- [ ] 安全专项无高危未修复项。
- [ ] 性能：`scripts/perf/run-o8-staged.sh` 分级压测（100/200/400 VU）达判据（P95 ≤ 800ms、错误率 ≤ 0.1%）；上探更高 VU 时记录拐点级别；宿主机/引擎被打崩记为**环境天花板**、不算应用缺陷（除非能证明是应用导致）；开门+结算闭环 10 次全部 code=0，无重复扣款/重复扣库存；无 P0/P1 性能缺陷。**若 §5.3 选 B，按组合矩阵降级并由产品/技术签字，不能直接判不放行。**
- [ ] 可靠性：幂等/超时/重试/降级/锁专项无未关闭 P0/P1；重复回调、重复提交、重复退款、重复提现均有实测证据。
- [ ] 兼容性：微信 iOS/Android 真机、支付宝真机、后台 Chrome/Edge 的关键路径通过；无阻断级兼容问题。
- [ ] 产品 / 技术 / 运维 / 测试负责人签字。

> 任一条不满足，结论只能是「不放行」或「带条件放行」，不能写「基本通过」。
>
> **两态判定**：文档门槛（现在可评）与机检门槛（脚本未就绪时）分开。机检门槛未就绪时，放行结论只能是「不放行：证据门禁未就绪」，不能空着不勾或默认通过。

---

## 2. 范围与边界

### 2.1 In Scope

| 层 | 范围 |
|----|------|
| 后端 | `trade-service`、`device-service`、`jiangyi-gateway` 的公开 API、内部 API、回调、定时任务 |
| 运营后台 | `clients/admin-vue` 全部菜单页与核心弹窗/抽屉 |
| 微信消费端 | `clients/consumer-mp` mp-weixin 全部页面 |
| 微信商户端 | `clients/merchant-mp` mp-weixin 全部页面 |
| 支付宝消费端 | `clients/consumer-mp` mp-alipay 全部关键页面 |
| 数据 | PostgreSQL 业务库、Redis、MQTT/WS、对象存储（按环境实际） |
| 非功能 | 性能、安全、可靠性、数据一致性、可观测性、兼容性、升级/回滚 |

### 2.2 Out of Scope

- 支付宝壳 `clients/alipay-mp-shell` 的完整业务（只有静态页，做页面/文案抽查）。
- H5 作为验收面（项目口径：mp-weixin 是双小程序唯一验收权威）。
- 生产真实用户数据、真实商户资金操作（除非走专用测试租户且用户书面同意）。
- 第三方（微信/支付宝/将邑）自身系统故障的根因排查，只验证我方降级/告警行为。

---

## 3. 质量风险与对策

| # | 风险 | 影响 | 概率 | 对策 | 验证方式 |
|---|------|------|------|------|----------|
| R1 | 生产配置下真实扣款/退款 | 资金损失 | 中 | 默认不真实扣款；真实支付需书面确认单笔上限与退款预案；优先用测试租户/沙箱 | 支付策略确认单 + 首笔小额验证 |
| R2 | 测试污染真实商户/订单/库存 | 生产数据脏 | 高 | 测试商户/SKU + 唯一实体柜（未上线）/`edge/device-simulator`；统一 `TEST-2026-12-` 前缀；禁止对真实数据做写操作 | 前后快照 + 负向对照查询 |
| R3 | 不可逆操作（删除/作废/结算/打款） | 数据无法恢复 | 中 | 逐项列不可逆清单；先备份；能撤销的先测撤销；不能撤销的用测试租户 | 不可逆操作清单 + 备份记录 |
| R4 | 第三方通道（微信/支付宝/将邑）不可用 | 链路阻塞 | 中 | 区分"我方缺陷"与"外部故障"；外部故障记 BLOCKED 并保留证据 | 通道探针 + 错误码记录 |
| R5 | 环境与生产不一致 | 测试结论失真 | 中 | P0 记录构建 SHA、配置项、依赖版本；差异逐项登记 | 环境基线表 |
| R6 | 测试数据清理不彻底 | 残留影响生产 | 中 | 统一前缀 + 级联清理 + 负向对照；清理脚本可重复 | 残留查询归零 |
| R7 | 只测主链，漏分支/异常 | 上线后爆雷 | 高 | 主线 C 专测异常/并发/负向；接口兜底覆盖 UI 到不了的端点 | 场景登记表 100% |
| R8 | 证据造假/口头全绿 | 无法判断真实质量 | 中 | 证据文件 + 机器校验 + 负向对照；缺证据只能记 BLOCKED | `verify-test-evidence.mjs` |
| R9 | 支付宝自动化 PoC 失败 | 支付宝端覆盖不足 | 中 | 先做 PoC；失败则用 minidev + 真机云测覆盖，并显式登记未覆盖交互 | PoC 报告 + 云测报告 |
| R10 | 微信 automator 端口/版本漂移 | 自动化跑不起来 | 中 | 执行前 `netstat` 确认端口；锁定 devtools 版本；失败重连 | 启动日志 + 截图 |
| R11 | 生产 profile 首次真正起栈 | 配置类问题集中爆发 | 中 | `application-prod.yml` 已记录「此前生产从未真正以 prod profile 起过栈」；P0 先做一次受控起栈演练 | 起栈日志 + 健康检查 |
| R12 | 测试面过大（80 后台菜单 + 63 小程序页 + 约 904 个方法级 URL / 81 个类级根路径） | 串行跑不完/抽样失真 | 高 | 按 §15.1 分工作流并行；URL 全量登记，执行按风险分层；核心域不抽样 | 覆盖率报告 |
| R13 | 将邑为第三方代码/协议，团队不熟 | 问题定位慢、误判我方缺陷 | 高 | 单独主线 D；先读 `docs/JIANGYI_GATEWAY_DESIGN.md`；区分我方网关与厂商设备/云 | 主线 D 报告 |
| R14 | 小程序无法回滚（只能重新提审） | 线上问题修复周期不可控 | 中 | 上线前充分回归；保留上一版包；问题出现时先服务端降级/开关止血 | 回滚演练记录 |
| R15 | XXL-JOB 调度库单点（独立 `mysql:8.0`） | 宿主重启后调度中心回不来，资金任务全停 | 中 | 确认 `restart: unless-stopped` + 卷持久化；做重启演练；关键任务有漏跑告警 | 重启演练 + 告警测试 |
| R16 | 压测环境误判（宿主天花板当应用上限） | 性能结论失真 | 中 | 按 §12.1 分级压测；宿主机/引擎崩溃记环境天花板，不记应用缺陷 | 压测报告 + 拐点记录 |
| R17 | 批量导入错价/错单位 | 开业即错账 | 中 | 模板校验 + 失败行报告 + 导入后价格/单位抽查；重复导入幂等 | 批量导入报告 |
| R18 | 证书/密钥到期 | 支付/回调/HTTPS 中断 | 中 | 建立到期清单；提前 30 天告警并实测 | 到期清单 + 告警记录 |
| R19 | 唯一实体柜被并发/压测打坏 | 设备不可用/测试中断 | 中 | 写路径/并发/压测优先 `edge/device-simulator`；物理柜只做低负载冒烟；操作前快照 | 设备状态 + 恢复记录 |

---

## 4. 测试分层

| 层 | 内容 | 主要工具 | 产出 |
|----|------|----------|------|
| L0 静态/构建 | lint、format、type-check、门禁、admin 产物、mp 构建 | `pnpm check:audit-gates`、`mvn verify`、`build-admin.mjs` | 门禁日志 |
| L1 单元/集成 | 后端单测、Testcontainers、前端 vitest | Maven surefire/failsafe、vitest | 测试报告 |
| L2 接口契约 | OpenAPI 全量端点、鉴权、参数、分页、越权 | Node 脚本 + `/v3/api-docs` | 端点登记表 |
| L3 业务主线 | 开业 A、日常 B、异常 C | Playwright、微信 automator、minidev/云测 | 场景报告 + 截图 |
| L4 三端 UI | 后台页面、三端小程序页面 | Playwright、automator、minidev | 页面矩阵 + 截图 |
| L5 非功能 | 性能、安全、可靠性、一致性、可观测性、兼容性 | 脚本 + 浏览器 + 监控 | 专项报告 |
| L6 上线演练 | 备份/恢复、迁移校验、回滚、生产冒烟 | 运维脚本 + 监控 | 演练记录 |

---

## 5. 环境与账号基线

### 5.1 环境信息（执行前填写并留痕）

| 项 | 值 |
|----|----|
| 测试服务器地址 | `TEST_BASE_URL=https://cabinet.easygovm.com`（SSH `ai-cabinet-prod` → `120.25.246.179`，部署目录 `/data/apps/ai-cabinet`） |
| 当前部署 commit SHA | `ff8a5baa37e922166329f6136814bb7cccd2aebe`（`.last-deployed-sha` + 容器镜像 tag；2026-12-17 10:11–10:12 部署，trade 2/2、device 2/2、jiangyi 1/1 healthy，admin 入口/API/将邑探针/公网校验文件全 200）；本次为**纯代码部署、无新增迁移**（Flyway 高水位仍 V578，drift-check 568 行零漂移）。上一版 `e2b41af9` 的增量：`3726ac56` 将邑商品状态字段回归修复 + 收敛 N+1/重复查询、`d866de98` 手动资金登记并发幂等静默成功与唯一键冲突文案修复、`ff8a5baa` 后台报表/理货/设备可用性折线图 |
| 后端 profile | `prod`（`SPRING_PROFILES_ACTIVE=prod`；`AICABINET_MOCK_ENABLED=false`、`RECON_MOCK_ENABLED=false`、`PROFIT_SHARING_MOCK_ENABLED=false`） |
| 数据库 | `aicabinet@ai-cabinet-postgres-1`（SSH 内 `psql -U aicabinet -d aicabinet`，只读查询；Flyway 最新已应用 **V578**） |
| Redis / MQTT / 对象存储 | 服务器容器 `ai-cabinet-redis-1` / `ai-cabinet-emqx-1` / `ai-cabinet-minio-1` + `minio-proxy-1`（均 healthy；OSS 配置项存在） |
| 支付渠道 | 微信 / 支付宝**真实通道**（`WECHAT_PAY_ENABLED=true`、`WECHAT_MINIAPP_ENABLED=true`）；**已选定策略 A 真实小额支付**（见 §5.3：充值 1 元、单笔上限 ¥1、指定商户 `203734920585`） |
| prod profile 起栈历史 | 已以 prod profile 运行（2026-12-16 11:17 部署 `e2643a1f`，trade/device/jiangyi 容器 healthy；`https://cabinet.easygovm.com/actuator/health`=200、`/actuator/info`=`{}`）；2026-12-16 19:45 晚间部署 `e2b41af9` 后 trade/device/jiangyi 容器 healthy、`/actuator/health`=200；**2026-12-17 10:11 部署 `ff8a5baa`（当前）后 trade 2/2、device 2/2、jiangyi 1/1 healthy、trade-lb/xxl-job/监控就绪、容器内与公网端到端探针全 200、HSTS 在位**；§18.1 受控起栈演练记录仍按 P0 补齐 |
| 小程序 appid | 微信消费端 `wx6dacefb3671de630`、微信商户端 `wxf7de3625991a6431`、支付宝 `2021007118617439` |
| 微信开发者工具版本 | `待补` |
| 支付宝开发者工具版本 | `3.10.15`（本机实测） |
| 管理后台地址 | `https://cabinet.easygovm.com/admin/index.html` |
| 证据目录 | `output/testing/<runId>/` |

> 2026-12-16 P0 前置快照：`docs/testing/baseline/2026-12-16-p0-pre.json`（14 条查询，deployedSha=`e2643a1f`，库 `aicabinet@V578`）。
> 2026-12-16 W2 前置快照：`docs/testing/baseline/2026-12-16-w2-pre.json`（14 条查询，deployedSha=`e2b41af9`，库 `aicabinet@V578`；W1 残留已清理、真机测试价 100 分、测试消费者 `user_id=1` 余额 110 分已准备）。

### 5.2 账号矩阵

| 角色 | 账号 | 用途 | 限制 |
|------|------|------|------|
| 运营超管 | `15156276077`（user_id `100000006`，昵称 cwx；role `admin`；部门 `FINANCE`（主）+`MANAGER`；`AICABINET_OPS_ADMIN_PHONE` 同号） | 组织/商户/仓库/线路/柜机/商品/权限 | 仅测试租户；2026-12-16 用户提供可登录密码（不落文档），API 登录验证通过 |
| 运营采购 | `19900000002`（user_id `100000010`，名称「TEST-2026-12-采购」；角色 `test_buyer`（role_id 13，10 项权限：`ops:procurement:list/edit`、`ops:warehouse:list/edit`、`ops:sku:list`、`ops:approval:list` 等最小集）；主部门 `PROCUREMENT`(3)） | 采购/审批/收货 | 仅测试租户；2026-12-16 一次性 SQL 造数（[seed](seeds/2026-12-16-p0-accounts-lines.sql)），密码不落文档 |
| 运营财务 | `19900000003`（user_id `100000011`，名称「TEST-2026-12-财务」；角色 `finance`(4)；主部门 `FINANCE`(2)） | 结算/对账/提现审核 | 只读优先；2026-12-16 一次性 SQL 造数（[seed](seeds/2026-12-16-p0-accounts-lines.sql)），密码不落文档 |
| 商户主账号 | `13900008888`（user_id `100000007`，审核测试商户；角色 `merchant`(商户管理员)+`merchant_store_manager`；绑定商户 `203734920585` 审核测试商户） | 商户端补货/定价/财务/提现 | 测试商户（唯一商户；`platform_rate_bps=60`、`allow_merchant_pricing_edit=true`） |
| 商户补货员 | `19964170038`（user_id `100000008`，昵称「盘点复核(测试号)」；角色 `merchant_replenisher`(商户补货员)+`merchant_store_manager`；绑定同一商户） | 补货任务/现场上架 | 测试商户；与线长共用同一账号 |
| 线长 | `19964170038`（user_id `100000008`，`line_manager.manager_id=1796633000000000001` 名称「测试线长(兼补货员)」，ACTIVE，org_name 深圳线，佣金 100 bps）；已造线路 `line_route` route_id=1「TEST-2026-12-深圳线」ACTIVE、`line_route_member` member_id=1（role=MANAGER，GMV，100 bps）、`line_device` id=1（↔ `EG858564255060`，ACTIVE） | 线路/柜机/提成；CB-106 线长范围 | 测试线路（L1）；B23 所需 L2/停用线长、第二台柜机、第二商户待后续造数 |
| 消费者 | `user_id=1`（wx1，产文祥，微信 openid 已绑，当前余额 110 分；2026-12-16 晚间 W2 前置经 admin adjust +100 分）；备选 `user_id=11`（`17819052316`，余额 0）、`user_id=20`（ali20，余额 1000 分，支付宝） | 扫码/购物/退款/争议 | 策略 A 用 `user_id=1` 充值 1 元；单笔上限 ¥1 |
| 设备/内部 | 设备 `EG858564255060`（设备名 将邑测试机，`jiangyi_device` identifier `CQYB10720`，BOUND、`auth_enabled=t`，当前 ONLINE，2026-12-16 15:13 恢复）；内部接口 `X-Internal-Api-Key` 已配置（值在服务器 env，不落文档） | 开门/识别上报/内部 API | 唯一实体柜当前在线（2026-12-16 15:13 由 OFFLINE 恢复 ONLINE）；可自测部分用 `edge/device-simulator` / `simulator/jiangyi/JiangyiDeviceSimulator` |

> 账号矩阵采样：2026-12-16 服务器只读查询（`user_info`/`user_account`/`ops_user_role`/`ops_user_merchant`/`line_manager`/`line_*`/`merchant`）。
> 2026-12-16 P0 造数（一次性 SQL，记录见 [2026-12-16-p0-accounts-lines.sql](seeds/2026-12-16-p0-accounts-lines.sql)）：新建 `test_buyer`（role_id 13，10 项权限）、运营采购 `100000010`、运营财务 `100000011`、线路 `TEST-2026-12-深圳线`（route_id 1）+ 成员 + `line_device` ACTIVE 绑定 `EG858564255060`。因无超管登录密码未走业务 API，未写 `admin_audit_log`；两个新账号密码哈希本地 `bcrypt.checkpw` 校验匹配，登录接口需图形验证码未做端到端登录。
> 仍待后续造数：B23 所需线长 L2 / 停用线长、第二台柜机、第二商户。密码/验证码从不写入仓库。
> 临时验证账号：`100000012`（`19900000004`，TEST-2026-12-验证管理，admin）仅用于 2026-12-16 P0 开关三连验证，验证后已停用并移除 admin 角色（见 [2026-12-16-p0-temp-admin.sql](seeds/2026-12-16-p0-temp-admin.sql)）。

### 5.3 支付策略（必须三选一）

- **A. 真实小额支付**：用户书面同意 + 单笔上限 + 退款预案 + 指定测试商户。
- **B. 仅测回调/幂等**：真实扣款端点记 BLOCKED；用签名夹具验证回调处理。
- **C. 支付沙箱**：仅当环境确实提供沙箱时可选。

> 🔴 **生产配置下没有支付沙箱**：`infra/docker-compose.production.yml` 把 `AICABINET_MOCK_ENABLED`、`PAYSCORE_MOCK_ENABLED`、`PROFIT_SHARING_MOCK_ENABLED`、提现 mock 全部钉死 `false`，`WECHAT_PAY_ENABLED`/`WECHAT_MINIAPP_ENABLED` 是 `:?` 必填。因此 **C 实际不可用，只能在 A/B 中选**。

**与 §1.2 性能门槛的组合判定**：

| 策略 | 开门+结算闭环 10 次 | 替代验证 | 放行处理 |
|------|----------------------|----------|----------|
| A 真实小额支付 | 必须跑满 10 次、全 `code=0` | — | 正常判定 |
| B 仅回调/幂等 | 记 BLOCKED | 用 mock 桩验证扣款/库存/幂等；若可，补 1 笔小额真实支付 | 产品/技术负责人签字降级，否则不放行 |
| C 沙箱 | 生产不可用 | — | 不适用 |

> 未明确选择前，所有真实扣款/退款/提现写操作一律不得执行。

> **2026-12-16 用户选定：A 真实小额支付（书面同意）**
>
> - 测试用户充值 **1 元**进行测试（库内现有一个消费者账号 `user_id=1`，昵称 产文祥，余额 10 分；`recharge.bonus.percent=5` 存在充值赠送，实际到账以账本为准）。
> - 单笔上限：**¥1**（任何真实扣款/退款单笔不超过 1 元；超出前另行确认）。
> - 指定测试商户：审核测试商户（`merchant_id=203734920585`，名下设备 `EG858564255060`）。
> - 退款预案：测试订单优先走原路退款/余额退款；失败则记人工挂账并在执行报告留痕。
> - 预置核对：`system_config.checkout.preauth_cents=10`（即 ¥0.10 开门预授权，已满足“开门门槛 0.1”）；
>   `sku_catalog` 雪碧（100009）基础价 250 分、设备覆盖价原 300 分，2026-12-16 晚间 W2 前置已调至 100 分（最低限价 1 分、价格须 >0）。
> - **2026-12-16 晚间 W2 前置已执行（部署 `e2b41af9` 后）**：
>   - 设备覆盖价：`PUT /api/v2/ops/admin/devices/EG858564255060/pricing/100009` body `{priceCents:100, enabled:true, expectedVersion:0}` → 成功，effectivePriceCents=100、version=1（基础价仍 250、min=1 max=500）；
>   - 测试消费者 `user_id=1` 充值 1 元：`POST /api/v2/ops/admin/users/1/balance` body `{deltaCents:100, reason:'预生产测试策略A W2前置：测试消费者充值1元', idempotencyKey:'W2-PREP-20261216-USER1-100'}` → 余额 10→110 分（写入 audit `BALANCE_ADJUST`；`/api/v2/account` 复核 balanceCents=110、frozenCents=0、availableCents=110）；
>   - 消费端微信开发者工具模拟器 9421 登录态切至 `user_id=1`（storage 注入短期会话令牌，部署后复核 `/api/v2/account` 仍 200/110）；
>   - W2 尚未发起真实扣款（真机消费者测试按用户指示顺延）。
> - 设备 `EG858564255060` 于 2026-12-16 15:13 恢复 ONLINE（非 2026-12-09 起持续 OFFLINE）；真机开门+结算闭环可执行，按 §15.2 仍优先 `edge/device-simulator` 做写路径/并发。

### 5.4 基线快照

上线前/测试前/测试后各取一次：

```sql
-- 消费者余额（user_account，不是 wallet_account）
SELECT COALESCE(sum(balance_cents),0) FROM user_account;
-- 消费者余额变动流水（不是独立 ledger；payment_operation V52 加 user_id/balance_before/after）
SELECT count(*), COALESCE(sum(balance_after_cents - balance_before_cents),0)
  FROM payment_operation
 WHERE user_id IS NOT NULL
   AND balance_before_cents IS NOT NULL
   AND balance_after_cents IS NOT NULL;
-- 三域钱包（V388：MERCHANT / LINE / STAFF；消费者不在此表）
SELECT domain, count(*), COALESCE(sum(balance_cents),0)
  FROM wallet_account GROUP BY domain;
-- 订单（列名是 total_amount_cents，不是 total_cents；paid 冻结毛额 + refunded 已退）
SELECT count(*), COALESCE(sum(total_amount_cents),0),
       COALESCE(sum(paid_amount_cents),0), COALESCE(sum(refunded_cents),0)
  FROM cabinet_order;
-- 分账
SELECT status, count(*), COALESCE(sum(merchant_cents),0)
  FROM order_revenue_split GROUP BY status;
-- 库存：柜内真值 + 批次账（列名是 quantity；sku_catalog 无库存列）
SELECT count(*), COALESCE(sum(quantity),0) FROM device_sku_inventory;
SELECT count(*), COALESCE(sum(quantity),0) FROM device_sku_lot;
-- 对账
SELECT status, count(*) FROM payment_reconciliation GROUP BY status;
-- 券 / 积分 / 押金 / 余额退款挂账（B15/B16/B19）
SELECT status, count(*) FROM user_coupon GROUP BY status;
SELECT count(*), COALESCE(sum(points),0) FROM member_points_log;
SELECT status, count(*), COALESCE(sum(amount_cents),0), COALESCE(sum(balance_cents),0)
  FROM device_rental_deposit GROUP BY status;
SELECT status, count(*), COALESCE(sum(amount_cents),0)
  FROM balance_refund_request GROUP BY status;
```

> 微信/支付宝直付不经过余额，余额流水只统计有 `balance_before/after_cents` 的行；三域钱包流水在 `wallet_ledger`。具体库名/表名以实际环境为准；线上只允许只读查询。

> 🔴 **快照必须落盘**：每个时点（测试前 / 测试后 / 清理后）保存为 `docs/testing/baseline/<runId>.json`，内容含 runId、时间戳、构建 SHA、环境标识、库名，以及上述每条 SQL 的结果与执行时间；只有 SQL 没有落盘的时点不计入「基线对平」证据。

### 5.5 生产配置基线核对表（A0 前置，放行必签）

| 配置 | 位置 | 核对点 | 2026-12-16 采样/核对 | 签字 |
|------|------|--------|----------------------|------|
| 商户费率/分账比例 | `merchant.platform_rate_bps` / `order_revenue_split` | 默认 0 与显式档位符合合同 | 商户 `203734920585` `platform_rate_bps=60`（非 0 档）；`settlement_cycle=DAILY`、`settlement_day_offset=1`、`min_settle_amount_cents=0`；合同起止 NULL、`audit_status=PENDING` → 与合同一致性待业务确认 | |
| 点位定价 | 点位/柜机定价 | 与合同价一致；消费端显示一致 | 唯一 SKU `100009` 基础价 250 分、设备覆盖价 100 分（enabled，version=1；2026-12-16 晚间 W2 前置由 300 分调低）；无合同价依据，待业务确认 | |
| 押金/月退/到期奖励/装机抵扣 | `device_info.deposit_cents` / `device_rental_deposit` | 四个金额与合同一致；0 与空值区分 | `device_info` 的 `deposit_cents` / `data_fee_cents` / `rent_cents` / `rent_start_ym` 均为 **NULL**（非 0）；`device_rental_deposit` 0 行、`device_rental_bill` 0 行 → 未配置，待业务按合同补 | |
| XXL cron/时区 | `xxl-job` seed / `@XxlJob` | 全部 `Asia/Shanghai`；日结/对账/月结时刻正确 | `xxl_job_info` 40 个业务任务 `trigger_status=1`（另 4 个 demo 任务停用）；`schedule_conf` 与 `ScheduleZones.XXL_CRON_BY_TASK` 一致；`trigger_next_time` 验证按 `Asia/Shanghai` 解释（如 `reconciliation` 下次 = 14:30 CST）；xxl-admin env `TZ=PRC` | |
| 商户结算账户 | `payout_account` / `merchant` | 收款主体/账号正确；不落明文 | `payout_account` 2 行（MERCHANT/203734920585：WECHAT 个人 `****4teo` 默认 ACTIVE；ALIPAY 个人 `****w-s0` 非默认 ACTIVE）；`merchant.bank_account_no`/`bank_account_name`/`wechat_receiver_id` 为空 → 待运维/业务确认 | |
| 平台资金参数 | `platform.fund.*` | buffer/tolerance 单位与数值正确 | `platform.fund.plan.buffer_yuan=500`（¥500）、`platform.fund.recon.tolerance_yuan=10`（¥10）；另 `fund.channel_fee_bps=60`、`fund.profit_sharing.receiver_max_percent=30`；单位按 key 后缀解释，初始化值待运维确认 | |
| 开关 | §12.8 开关台账 | 逐项核对 prod 实际值 | 见 [SWITCH_LEDGER_SIGNOFF](reports/SWITCH_LEDGER_SIGNOFF.md)；2026-12-16 已完成 `checkout.preauth_cents` / `consumer.coupon_entry.enabled` / `merchant_ops_config.photo_stocktake` 的 API 三连，发现多实例配置缓存最长 30s 不一致（**MA-655**，P1 open） | |

### 5.6 单实体柜策略

- 当前只有 **1 台实体柜**，且代码尚未上线、未对消费者开放，可作测试柜。
- **写路径/并发/异常/压测优先用 `edge/device-simulator`**；物理柜只做真机冒烟（开门/识别/结算各一次）。
- 物理柜测试前：切测试商户/SKU、货道快照、库存快照；测试后恢复并做负向对照。
- 多商户/多线路隔离用 simulator 实例 + 逻辑数据隔离，不声称「物理多柜隔离」已验证。

---

## 6. 测试数据管理

### 6.1 命名与前缀

- 商户 / 仓库 / 线路 / 柜机 / SKU / 活动 / 券：统一 `TEST-2026-12-` 前缀。
- 消费者账号：专用测试手机号。
- 设备：**唯一实体柜（当前未上线，可作测试柜）** + `edge/device-simulator`；写路径/并发/压测优先 simulator，物理柜只做真机冒烟。

### 6.2 造数与清理原则

1. 能用业务 API 造的数据，优先用业务 API（同时验证写接口）。
2. 不能走业务 API 的，用一次性 SQL 造数，必须记录 SQL。
3. 清理按前缀级联：先子表后主表，或走业务撤销接口。
4. 清理后必须用负向对照证明查询有效：
   ```sql
   SELECT count(*) FROM merchant WHERE merchant_name LIKE 'TEST-2026-12-%'; -- 前后都应为 0
   ```
5. 测试环境若 `AICABINET_MOCK_ENABLED=true`（dev profile），`DemoDataBootstrap` 每次启动会写回演示数据；清理前要么关闭 mock，要么把「重启后复核」纳入清理步骤，否则残留归零判据失效。
6. 资金类数据不允许物理删除；用业务冲正/撤销，保留审计痕迹。

### 6.3 不可逆操作清单（执行前逐项确认）

- 删除/作废采购单、出库单、备货单
- 结算单确认/月结过账
- 提现打款/退款原路退
- 分账提交/冲正
- 库存报损/盘点过账
- 设备解绑/停用

> 不可逆操作必须使用测试租户，并在操作前做备份/快照。

---

## 7. 主线 A：开业上线（一次性）

> 执行载体：运营后台 Playwright；商户端 automator；消费端 automator/minidev；DB 只读断言。
> 每个场景必须有：前置数据、步骤、预期、实际、证据、清理。

### A0 平台组织与权限

| ID | 场景 | 关键断言 | 证据 |
|----|------|----------|------|
| A0-01 | 新建部门/角色/操作员，分配权限与数据范围 | 新账号可登录；菜单只显示授权项；越权不可见 | 截图 + 菜单对比 |
| A0-02 | 采购/财务/线长/补货员角色分配 | 各角色只能访问对应页面 | 截图 |
| A0-03 | 错误角色访问受限页 | 403/不可见，不泄漏数据 | 请求记录 |

### A1 商户入驻

| ID | 场景 | 关键断言 | 证据 |
|----|------|----------|------|
| A1-01 | 新建商户主体、结算信息、费率（V382 后默认 0） | 列表可见；当前库费率 = 0 | 截图 + DB |
| A1-02 | 创建商户主账号/操作员 | 商户端可登录；只看自己 | 截图 |
| A1-03 | 商户端资料核对 | 与后台一致 | 双端截图 |

### A2 点位、线路与人员

| ID | 场景 | 关键断言 | 证据 |
|----|------|----------|------|
| A2-01 | 新建点位/场地合同 | 列表可见 | 截图 |
| A2-02 | 新建线路 → 绑柜机 → 分配线长 | 线路详情正确；线长只看自己线路 | 截图 |
| A2-03 | 绑定补货员 | 补货员只看负责范围 | 截图 |

### A3 仓库与货位

| ID | 场景 | 关键断言 | 证据 |
|----|------|----------|------|
| A3-01 | 总仓/分仓/货位 | 仓库树正确 | 截图 |
| A3-02 | 仓库负责人 | 分仓可收货/出库 | 截图 |

### A4 柜机部署

| ID | 场景 | 关键断言 | 证据 |
|----|------|----------|------|
| A4-01 | 柜机资产登记 | 详情完整 | 截图 |
| A4-02 | 绑定商户/仓库/线路/点位 | 归属正确；商户端可见 | 截图 |
| A4-03 | 押金/支付/温度参数 | 参数落库；预授权正确 | 截图 + DB |
| A4-04 | 设备上线 | 在线；可远程开门 | 设备状态 + 截图 |

### A5 商品与货道

| ID | 场景 | 关键断言 | 证据 |
|----|------|----------|------|
| A5-01 | 新建 SKU（名称/条码/规格/单位/价格/图片/税率） | 列表可见；条码唯一 | 截图 |
| A5-02 | 上架/下架 | 消费端可见性同步 | 双端截图 |
| A5-03 | 货道绑定 SKU | 货道容量/商品正确 | 截图 |
| A5-04 | 点位定价 | 与后台一致 | 双端截图 |
| A5-05 | 跨端商品一致性 | 名称/价格/单位/图片一致 | 三端截图 |

### A6 供应链准备

| ID | 场景 | 关键断言 | 证据 |
|----|------|----------|------|
| A6-01 | 供应商/采购价 | 采购单可选 | 截图 |
| A6-02 | 收款方/账户 | 付款对象正确 | 截图 |
| A6-03 | 采购审批定义 | 有定义走审批；无定义直过 | 截图 |

### A7 首批采购入库

| ID | 场景 | 关键断言 | 证据 |
|----|------|----------|------|
| A7-01 | 采购单 | 待审批；金额 = 单价 × 数量 | 截图 + DB |
| A7-02 | 审批 | 状态流转；留痕 | 截图 |
| A7-03 | 收货（实收/批次/效期） | 实收可小于要货；批次/效期落库 | 截图 + DB |
| A7-04 | 入库 | 仓库库存增加；批次账/库存流水一致 | DB |
| A7-05 | 应付/付款 | 应付减少；付款幂等 | 截图 + DB |
| A7-06 | 采购退货 | 按规则拒绝或全回滚 | 截图 + DB |

### A8 首次补货上架

| ID | 场景 | 关键断言 | 证据 |
|----|------|----------|------|
| A8-01 | 补货建议 | 数量与库存/ROP 一致 | 截图 |
| A8-02 | 生成备货单（草稿） | 不建任务、不出库 | 截图 + DB |
| A8-03 | 编辑备货单 | 数量/单位正确 | 截图 |
| A8-04 | 锁定 | 创建补货任务 + 出库单 | 截图 + DB |
| A8-05 | 出库 | 仓库减少；补货员自提自送，**无在途段**；未上柜差额记 `remainder_qty` | DB |
| A8-06 | 现场补货 | 柜内库存增加；`applied=true` 才计入 | 截图 + DB |
| A8-07 | 差异/remainder | `remainder_qty` 正确 | DB |
| A8-08 | 撤销（草稿/已锁定） | 任务/出库单同步撤销，无孤儿 | 截图 + DB |
| A8-09 | 仓内盘点 | 创建盘点 → 录入实盘 → 差异过账 → `device_sku_inventory`/`device_sku_lot` 同步调整；取消/凭证上传可用 | 截图 + DB |

### A9 开业校验

| ID | 场景 | 关键断言 | 证据 |
|----|------|----------|------|
| A9-01 | 设备在线/货道有货/商品可售 | 全部满足 | 截图 |
| A9-02 | 消费端商品可见 | 价格/单位/图片正确 | 截图 |
| A9-03 | 三端库存一致 | 后台/商户端/消费端一致 | 三端截图 + DB |
| A9-04 | 预授权/支付配置 | 生效 | 截图 + 支付记录 |

---

## 8. 主线 B：日常运营循环（可重复）

### B1 补货循环

1. 补货建议 → 备货单草稿 → 编辑 → 锁定 → 出库。
2. 到柜补货 → 现场实收 → remainder/差异。
3. 撤销/异常处理。
4. 补货效率：耗时、件数、差异率由真实补货单计算。

**断言**：仓库减少 = 柜内增加 + `remainder_qty`（分仓→柜是补货员自提自送，**没有在途段**）；线路 A/B 数据互不串。

### B2 消费者购物结算

1. 扫码/输入柜机号 → 设备可售。
2. 商品列表 → 开门 → 取货 → 端侧识别上报。
3. 关门 → 结算 → 订单生成 → 扣款/扣库存。
4. 三端订单一致。
5. 低置信/无结果 → DISPUTED，不扣款。

**金额恒等式**：`gross − member − activity − coupon = total`。
**冻结毛额恒等式**：`paid_amount_cents` 在扣款成功时冻结，退款/部分退/争议改单不得改写；净额 = `max(0, paid_amount_cents − refunded_cents)`。`total_amount_cents` 会被结算改单/按行部分退/争议降价就地回写，退款后不能只用 `gross − member − activity − coupon = total` 判断。
**负向**：重复上报幂等、会话归属错误、离线/停售设备不能开门。

### B3 库存扣减与账实一致

- 柜内库存真值只在 `device_sku_inventory`（`quantity`）；`device_sku_lot` 是批次账；`sku_catalog` 是商品主数据，**没有库存列**，不参与库存等式；`device_slot` 是货道配置，不是库存真值。
- 批次/效期扣减符合 FEFO。
- 库存流水与订单行可对平。

### B4 分账与钱包

- **费率以当前库值为准**：V15 初始默认是 1000（10%），但 V382 已把列默认改为 0 并回填存量；当前 `Merchant.platformRateBps` 和 `MerchantService` 缺省也是 0。测试不能假设"永远 0"，要分别覆盖「费率 0」和「费率 > 0」两种商户。
- 费率 0 → `LEDGER_ONLY`，全额归商户；费率 > 0 → 按分账状态机验证。
- 钱包可用余额 = Σ流水（三域：MERCHANT / LINE / STAFF；消费者余额在 `user_account`）。
- 分账金额 = 订单实付 − 平台抽成。

### B5 日结/月结/对账

- 日结/月结金额 = 订单营收 − 抽成。
- 微信/支付宝账单对账：金额/笔数一致；零交易日 EMPTY 不是 FAILED。
- 账单空体/垃圾体必须显式失败，不能标记 SUCCESS。
- **渠道净额恒等式**：渠道到账净额 = Σ订单实付 − 渠道手续费 − 退款 − 提现；我方账 / 渠道账单 / 银行流水三方对平。
- 手续费归属：从谁扣、是否计入分账、退款时手续费退不退，逐项有结论。

### B6 提现

- 商户申请 → 审核 → 打款。
- `CANCELING` 不是终态；`PAYING` 超时不直接解冻；幂等键稳定。

### B7 退款

- 全额/部分/多轮退款。
- 余额退款/原路退款。
- **结算前退款**：分账行 `VOIDED/REVERSED`。
- **结算后退款**：分账冲正、钱包回冲、结算单调整。
- 重复退款/超额退款拒绝。

### B8 争议

- 消费者发起 → 证据图/视频 → 商户回复 → 后台裁决（退款/免单/部分计费/驳回）。
- 裁决后库存/金额/分账一致。
- 三端状态/金额一致。

### B9 补货效率与经营分析

- 补货效率：耗时、件数、差异率。
- 经营分析：营收/毛利/客单，与订单可复算。
- 销售/设备报表与订单/设备数据一致。
- 库存健康：缺货/效期/周转与 `device_sku_inventory` / 批次账一致。

### B10 通知/告警/异常

- 支付成功/退款/提现/售后通知幂等。
- 设备离线/开门超时/低库存告警。
- 单条失败不中断整批。

### B11 支付分（PayScore）全链

> 现状：`/api/v2/payment/payscore`、`PayScoreService`、`WeChatPayScoreClient`、`PayScoreOrder`、订单 `payScoreUsed` 字段、门禁 `check:mp-payscore-*` 均在，但旧计划只写了"预授权"三个字，覆盖不足。

| 场景 | 验证点 |
|------|--------|
| 授权/免密签约 | 授权参数正确；未授权时不能下单；授权状态可查 |
| 支付分下单 | 订单 `payScoreUsed` 正确；金额与订单一致 |
| 扣款/查询 | 扣款成功；查询状态与本地一致；失败可重试 |
| 回调 | 验签；重复回调幂等；金额/单号不一致拒绝 |
| 退款/解约 | 退款后状态正确；解约后不能再扣 |
| 生产开关 | prod `PAYSCORE_MOCK_ENABLED=false`；mock 端点不可用 |

### B12 定时任务 / XXL-JOB 专项

> 现状：实测约 42 个 `@XxlJob` handler（以脚本采集为准），XXL-JOB 3.4.2 刚迁移完，旧 UAT R6/R9 的结论不能直接沿用。

| 场景 | 验证点 |
|------|--------|
| 调度注册 | 每个 handler 在 XXL 调度中心可见、context-path 正确、cron 与代码一致 |
| 双跑幂等 | 同一任务连续触发两次，第二次不双记账/不重复发通知 |
| 停用开关 | `scheduled_task.enabled=false` 时任务不执行；不能被旁路 |
| 多副本 | 多实例只跑一次（分布式锁 `tryBegin` 生效） |
| 时区 | `Asia/Shanghai`；跨日/账期边界归属正确 |
| 漏跑告警 | 任务失败/未执行有告警；不是静默 0 失败 |
| 重点任务 | 日结、对账、月结、佣金、提现超时、离线停售、通知补跑、一致性巡检、效期/补货建议 |

> 门禁：`check:xxl-job-wiring`、`check:scheduled-task-trybegin`、`check:scheduled-task-watched`、`check:scheduled-zone`。

### B13 柜机盘点

| 场景 | 验证点 |
|------|--------|
| 盘点开门 | `POST /merchant/devices/{deviceId}/stocktake-door` 正确开门；盘点期间是否允许消费者开门售卖按产品口径验证 |
| 提交盘点 | `POST /merchant/devices/{deviceId}/door-stocktake` 差异计算正确 |
| 盘点事件 | `GET /devices/{deviceId}/stocktake-events` 可追溯 |
| 盘点凭证 | `POST /stocktake-evidence` 上传 + `GET /stocktake-evidence/{fileId}` 读取；第 6 张起配额限制回归（ISSUES 刚修过「永久 400」） |
| 过账一致 | 盘点差异过账后 `device_sku_inventory` 与 `device_sku_lot` 同步；三端可售状态一致 |

### B14 价格与活动快照

- 下单后改 SKU 价、改活动、改会员价：历史订单金额/明细不得变。
- 退款预估与写侧使用同一快照；改价不能改变历史单的退款额。
- 活动/券过期后历史订单仍可按原价退款。

### B15 券 / 积分 / 会员并发与叠加

- 券 `issuedCount` 并发领取上限：并发数 > 剩余额度时打领取端点，事后 `SELECT count(*) FROM user_coupon WHERE coupon_def_id=?` 必须 ≤ `maxIssueCount`；失败请求必须是明确业务错误，不能是 500。`CouponService.countByCouponDefId` 回填口径需实测。
- 券 + 活动 + 会员叠加互斥：会员价与活动价取优不叠加；禁券活动不叠券。
- 退款后券回退/作废、跨商户券可用性。
- 积分兑换并发扣减不超扣。
- **CB-106 线长投放范围（券 + 活动，必测）**：
  - 后台配置：券/活动「指定线长」多选提交、回显；停用线长回显但禁选；空集合/非法 ID 返回 400；切换范围时清空不适用旧字段；活动仅三种 SKU 定价类型可选线长；选项接口 `GET /api/v2/coupons/definitions/line-managers`、`GET /api/v2/ops/promotions/line-managers` 只返回精简字段（不暴露手机号/佣金/钱包）。
  - 运行时生效：仅所选线长当前 `line_device=ACTIVE` 绑定且 `line_manager=ACTIVE` 的柜机可用券/命中活动；换绑/解绑/停用线长后下一单立即生效、重新启用恢复；不保存柜机快照；活动展示位（banner/弹窗）与定价候选同口径过滤，范围外柜机不可见/不可用。
  - 归属不受影响：线长跨商户不改变设备的 `coop_mode`/`merchant_id`，分账、月结与平台券成本台账仍按设备归属；台账金额断言见 §B23。

### B16 押金 / 预授权 / 月退 / 装机抵扣

- 押金冻结 → 月退 → 到期奖励 → 装机抵扣全链。
- 押金与退款/提现同时发生时的交叉路径：不双扣、不重复退。
- `DeviceRentalDeposit` 本金/月退/奖励/抵扣四列与流水一致。

### B17 通知送达

- 微信订阅消息一次性额度：授权/发送/额度耗尽后的降级。
- 公众号模板报备状态：未报备/审核中时不能发。
- 短信实际到达率、限流触发、失败重试；单条失败不中断整批。

### B18 空单 / 0 元单

- 开门后不取货、识别 0 件：会话超时/取消收尾，不产生 0 元订单或分账行。
- 若产生 0 元单：券是否回退、分账是否 0、库存是否扣减，三端一致。
- 识别低置信 → DISPUTED 与 0 件路径必须区分。

### B19 退款渠道失败挂账

- 渠道退款失败 → 重试 → 最终失败：本地状态、钱包冻结、对账差异、人工挂账。
- 与 B12 退款推进任务联动；重复重试幂等。
- 差异挂账有台账与告警。
- 证据分层（**粒度不同，不能混用**）：
  - **单笔证据**锚定 `payment_operation` 失败行（含退款状态与渠道返回码），用于定位单笔退款失败。
  - **对账证据**只用于证明「差异已计入某日某渠道 `payment_reconciliation.diff_cents`」——该表按 `UNIQUE(recon_date, channel)` 聚合（V9），一行是「日 × 渠道」汇总，**无法定位单笔**。
  - 若要求单笔挂账台账，需新增表，不在本次范围。

### B20 负库存保护

- 销售扣减、补货上架、盘点过账三路并发：`device_sku_inventory.quantity` 不得为负。
- 负库存拒绝/补偿；三端可售状态一致。
- 批次账同样不得为负。

### B21 效期预警与自动停售

- 近效期预警（`expiryAlertJob`）可测：预警生成、展示、处理留痕。
- **能力态待确认**：全仓只有 `expiryAlertJob` 预警，没有「效期批次自动停售/报废过账」handler（`devicePresenceOfflineJob` 是离线停售）。若未实现，本半项移出硬门槛、记 N/A + 原因；实现后再纳入。

### B22 批量导入

- 入口：`OpsExternalImportController`（`/api/v2/ops/admin`）：
  - `GET /external-import/templates`
  - `POST /external-import/preview`（出失败行）
  - `POST /external-import/batches/{batchId}/commit`
  - `GET /external-import/batches`、`GET /external-import/batches/{batchId}`、`DELETE /external-import/batches/{batchId}`
  - `GET /external-import/flows`
- 断言：模板校验、失败行报告、部分成功幂等；重复 `commit` 返回同一批次或明确拒绝；导入后价格/单位/条码/图片抽查。

### B23 券成本归属 / 平台券成本台账（N-002 2026-12-15 已落地 + CB-106 2026-12-16 线长范围，待实测）

- **口径**：平台券只投自营柜机（由 `device_info.coop_mode=SELF` 判定；投放范围复用既有券/活动范围，不加「仅自营」校验字段）；自营用券订单的分账/月结继续按券后实付，现有 `CommissionBaseCalc` / `RevenueSplitService` / 钱包 / 微信分账 / 月结**不变**；平台把券抵扣额记入 `platform_coupon_cost_ledger`（平台券成本/营销费用）；非自营券/活动由商户承担，不入平台台账；历史订单不回溯。
- **投放范围：商户 vs 线长都要有测试数据，但断言不同**：
  - **商户范围（支持，必测）**：券 `scope_type=MERCHANT + scopeMerchantId`；活动 `device_scope=MERCHANT + ruleConfig.merchantIds`。用商户主账号/商户下柜机验证：范围内生效、范围外券不可用/活动不生效；商户内自营+非自营混合柜机时，只有自营订单入台账。
  - **线长范围（CB-106，2026-12-16 已支持，必测）**：券 `scope_type=LINE_MANAGER + scopeManagerIds`（多选）；活动 `device_scope=LINE_MANAGER + ruleConfig.lineManagerIds`（多选，仅三种 SKU 定价活动开放）。运行时按柜机当前 `line_device=ACTIVE` 绑定反查，且要求对应 `line_manager=ACTIVE`；换绑/解绑/停用线长后下一单立即生效，不保存柜机快照。验证：所选线长当前绑定柜机可用、其他线长柜机不可用、停用线长立即不生效、重新启用恢复、编辑回显上次所选（停用线长标记并阻止新选）、空线长集合保存 400；线长跨商户不影响设备自身商户归属、分账与台账归属（仍按 `coop_mode/merchant_id`）。配置与运行时功能用例见 §B15，执行归属见 §15.1。
  - **测试数据**：至少 2 个商户（商户 A 名下自营+非自营混合柜机；商户 B 作范围外对照）+ 2 个线长（线长 L1 绑定 1 台测试柜机、线长 L2 绑定另一台作范围外对照；含 1 个停用线长用于边界验证，并明确该线长账号可登录、只看自己线路）。
- **台账断言**：
  - 实收入口（普通结算 / 支付分到账 / 欠缴补缴 / 净额覆盖）各造 1 单自营用券：台账一行一单（重复回调/补缴幂等不双记），金额=订单券抵扣；PENDING 支付分未到账不入账。
  - 非自营用券不入台账；无券或 0 抵扣不入台账；历史订单不补录。
  - 部分退按订单 `coupon_discount_cents` 比例摊缩同步 `current_cost_cents`；全额退 `current=0`、`refunded=original`；争议改单按重算券抵扣同步。
  - 分账/钱包/微信分账/月结金额与改动前口径一致（仍按券后实付）；报表接口 `GET /api/v2/ops/admin/growth/marketing-roi/coupon-cost/summary` 与 `/coupon-cost/ledger` 只读、需 `ops:marketing-roi:view`，日期按 Asia/Shanghai 归日。

---

## 9. 主线 C：异常 / 并发 / 负向

| ID | 场景 | 验证点 |
|----|------|--------|
| C1 | 并发开门 | 同一柜机并发只成功一次；锁生效 |
| C2 | 重复提交 | 重复支付回调/备货锁定/收货不双记账 |
| C3 | 弱网/超时 | 消费端可恢复提示；不白屏、不崩溃 |
| C4 | 离线停售 | 离线自动停售；恢复后重新可售 |
| C5 | 越权/隔离 | 跨商户/线路/柜机/角色全部拒绝 |
| C6 | 撤销/取消边界 | 各状态撤销规则正确 |
| C7 | 清理与对平 | 测试数据按前缀归零；资金/库存基线对平 |
| C8 | 开关失效/降级 | `§12.8` 开关改→生效→回滚；关键开关失效时系统行为可控 |
| C9 | 隐私数据越权访问 | `§12.9` 手机号/openid/证件/媒体 id 不被越权读取或枚举 |

---

## 9.5 主线 D：将邑全流程专项（第三方代码，单独一轮）

> **为什么单独一轮**：将邑设备/云是外部厂商代码与协议，我方只做 `jiangyi-gateway` 适配；团队对它不熟，混在主链里容易把"厂商行为"误判成"我方缺陷"，也容易漏掉协议边界。
> **前置阅读**：[JIANGYI_GATEWAY_DESIGN.md](../JIANGYI_GATEWAY_DESIGN.md)、[DEPLOYMENT_CHECKLIST.md](../DEPLOYMENT_CHECKLIST.md) §2.1。
> **口径提醒**：将邑柜是**我们自己的柜子**（我方资产、平台托管），将邑只提供中间件/协议适配；不要把它当成第三方商户系统。

### D0 接入配置与 fail-closed

| ID | 场景 | 关键断言 | 证据 |
|----|------|----------|------|
| D0-01 | 未配置 `JIANGYI_JWT_SECRET` | 设备 token 接口 503（fail-closed），不是 200/500 | 请求记录 |
| D0-02 | 配置 tenant/secret/mobile/password | 入驻/setDomain 可用 | 配置 + 日志 |
| D0-03 | 未配置 `JIANGYI_PUBLIC_BASE_URL` | domainConfig 三端点一起 404（预期不启用） | 请求记录 |
| D0-04 | OSS/STS 配置 | 视频上传可用；缺配置时明确失败 | 日志 |

### D1 设备登记与绑定

| ID | 场景 | 关键断言 | 证据 |
|----|------|----------|------|
| D1-01 | 后台登记将邑 SN | 设备记录创建；未登记 SN 返回 404 | 截图 + 请求 |
| D1-02 | setDomain（domain/socketUrl） | `https://<域名>/jiangyi/api`；`wss://<域名>/websocket/device/`（尾段 `/device/` 不能少） | 请求 + 响应 |
| D1-03 | 设备绑定商户/仓库/线路 | 归属正确；后台可见 | 截图 |
| D1-04 | 设备通电后 WS 在线 | `/internal/v1/jiangyi/devices/{id}/routable` 正确 | 日志 |

### D2 token 与 domainConfig 三端点

| ID | 场景 | 关键断言 |
|----|------|----------|
| D2-01 | `getToken` | 合法 SN 返回 token；非法/未登记拒绝 |
| D2-02 | `getConfigStatus` | 按厂商怪形态返回 `status:null,msg:null,data:1`（不要照抄成 200） |
| D2-03 | `getConfigDomain` | 返回我方域名；尾段自动补、幂等 |
| D2-04 | `getConfigSocketUrl` | 返回 `wss://<域名>/websocket/device/` |
| D2-05 | 三端点开关一致性 | 要么全开、要么全 404；不能半开 |

### D3 WS / 心跳 / 在线

| ID | 场景 | 关键断言 |
|----|------|----------|
| D3-01 | WS 连接 | token 鉴权；连接成功 |
| D3-02 | 心跳/PONG | 在线状态刷新；超时离线 |
| D3-03 | 断线重连 | 重连后状态恢复；不重复计在线 |
| D3-04 | 离线自动停售 | 离线后消费端不可开门；恢复后可售 |

### D4 商品库 / 模型 / 回执

| ID | 场景 | 关键断言 |
|----|------|----------|
| D4-01 | getDetail | 柜机详情/货道/商品与后台一致 |
| D4-02 | 模型下发 | `downloadModelNotify` 触发；设备回执 CONFIRMED |
| D4-03 | 商品库同步 | 新增到将邑商品库；分类/主图正确 |
| D4-04 | 模型失败 | 失败可见、可重试，不静默 |

### D5 采集 / 训练 / 识别映射

| ID | 场景 | 关键断言 |
|----|------|----------|
| D5-01 | `jiangyi-capture` 页发起采集 | 采集任务创建；设备可采 |
| D5-02 | commitTraining 回调链（旧学习链已退场，按当前代码回归） | ① 网关 `POST /jiangyi/api/gather-finish-notify` 已删除，应返回 **404**（不再 202）；② trade 无 `/internal/v1/jiangyi/gather-finish-notify`；③ 静态门禁 `check:jiangyi-gather-chain` + `check:gateway-internal-path-contract` 绿（services/ 零残留转发，`deleteBatchNoNew` 零调用点）。历史 MA-654 已于 2026-12-15 fixed；不再断言 `jiangyi_training_ticket` PENDING→FINISHED |
| D5-03 | 识别映射预生成/核对/激活 | 映射与商品绑定正确 |
| D5-04 | 未命中 classId | 转 DISPUTED（fail-closed），不猜测商品 |
| D5-05 | 真实采集链（JiangyiRestockClient） | `/product/lookup|create|status`、`/phoneCapture/policy|submit`、`/cabinetCapture/start|status|list|finish|cancel`、`/image/upload`、`/restock/submit|shelf|progress` 按实际实现走通 |

> ✅ **历史断链已收口（MA-654，2026-12-15 fixed；2026-12-16 以当前代码复核）**：
> - 旧学习链随 §12B.8 整体退场：`GatherNotifyController`、`TradeInternalClient.gatherFinishNotify` 转发、免鉴权白名单与回调登记残留均已删除；
> - 当前 `services/` 全仓检索 `gather-finish-notify` **0 命中**；`check:gateway-internal-path-contract` 绿（网关 25 条内部路径全部命中 trade 映射）；
> - `JiangyiTrainingTicket` 实体/Mapper 仍留存但**无任何调用者**（旧链遗留，不再有写入链）；
> - 因此 D5-02 不再是预期失败；本轮按「旧端点 404 + 无残链 + 门禁绿」回归验证。
>
> 🔴 另：`commitTraining` / `commitTrainingTenantOne` 全仓 **0 命中**；真实采集链是 `services/trade-service/.../client/JiangyiRestockClient.java`（V16 §7 路径），D5 不能按 V1.13 的字面写。

### D6 全链购物（核心）

| ID | 场景 | 关键断言 |
|----|------|----------|
| D6-01 | 开门 | WS 指令送达；门状态正确 |
| D6-02 | 取货 + 端侧识别上报 | `orderNo = sessionId`；会话进入 RECOGNIZING |
| D6-03 | 结算 | 订单生成；扣款/扣库存；分账行正确 |
| D6-04 | 重复上报 | 幂等；不重复扣款/扣库存 |
| D6-05 | 识别失败/低置信 | DISPUTED；三端可见；不扣款 |
| D6-06 | 门未关/超时 | 超时处理正确；不悬挂会话 |

### D7 视频 / 证据

| ID | 场景 | 关键断言 |
|----|------|----------|
| D7-01 | 异常单视频上传 | OSS `jiangyi-video/` 出对象 |
| D7-02 | 预签名读 | 争议详情 `videoPreviewUrl` 可播 |
| D7-03 | 视频缺失 | 明确空态，不 404 崩页 |
| D7-04 | 预签名作用域越界（N-004） | 商户 A/运营账号请求商户 B 或其它柜机订单视频的 `play-url`/`videoPreviewUrl` → 403，不返回签名 URL（`JiangyiOrderVideoService.playUrls`/`listByOrderRedacted` 的 `requireDeviceAccess` 生效）；确认 trade 没有把任意 `ref` 透传给网关 presign 的公开入口 |
| D7-05 | 路径穿越与 ref 解析边界（N-004） | `ref` 含 `..`、前导 `/`、绝对路径、URL 编码 `%2e%2e`、跨前缀 `other-dir/`、本桶其它前缀、畸形 URL → `INVALID`/`UNRESOLVABLE` fail-closed 且不发起签名；别家域名 → `EXTERNAL` 原样返回但不签名；`POST /internal/v1/jiangyi/oss/presign-get` 缺/错 `X-Internal-Api-Key` → 401/403，外部经网关访问 `/internal/**` → 403 |
| D7-06 | 预签名有效期（N-004） | TTL 配置越界被夹在 60–3600s，响应 `expiration` 与 URL `Expires` 一致；等待过期后访问签名 URL 返回 403；不输出可长期复用的链接 |
| D7-07 | 上传凭证与 fail-closed（N-004） | 缺 `JIANGYI_OSS_*` 配置：`getTempUploadToken`/`getTempToken` 返回 `status:500`、`presign-get` 返回 `ok=false,external=false,reason=UNAVAILABLE`（不给半可用凭证/URL）；两上传端点无设备 Bearer JWT → 401；请求 body 传别家 `bucketName`/`dirName` 不被采纳（仍签发设备自身 `dirName/{deviceId}/`）；非法 deviceId 拒绝签发 |

### D8 异常 / 负向 / 厂商边界

| ID | 场景 | 关键断言 |
|----|------|----------|
| D8-01 | token 失效/过期 | 401/403；不误判为业务失败 |
| D8-02 | 未登记 SN | 404；不创建脏设备 |
| D8-03 | 厂商 API 超时/500 | 我方超时/降级/告警；不无限等待 |
| D8-04 | WS 重复消息 | 去重；不重复结算 |
| D8-05 | 域名半开 | 明确失败；不回落到厂商云造成"假在线" |
| D8-06 | `deleteBatchNoNew` | 我方代码**零调用点**（`services/` grep 0 命中）；由静态门禁 `check:jiangyi-gather-chain`（`scripts/check-jiangyi-gather-chain.mjs`，2026-12-16 已建并接入 `check:audit-gates`）证明：`services/` 2893 个源文件零命中 + 出向登记册保持 absent + `gather-finish-notify` 不得悬空；禁止用日志证明（日志证明恒绿） |
| D8-07 | 厂商固件/协议版本差异 | 记录版本；不支持时明确报错 |

### D9 清场与隔离

- 若唯一实体柜为将邑柜，可作将邑专项；否则用将邑测试设备/模拟器；不碰生产在用柜机。
- 测试后解绑/停用测试设备，清理映射/采集/视频测试数据。
- 保留网关日志、WS 帧、请求/响应、设备状态、订单/库存证据。
- 若厂商侧故障导致阻塞，记 BLOCKED 并注明厂商依赖，不算我方 PASS。

**准出**：D0–D9 全部有证据；厂商侧阻塞项单独列表；`deleteBatchNoNew` 零调用由 `check:jiangyi-gather-chain` 静态门禁证明（不用日志）。

---

## 10. 三端页面矩阵

### 10.1 微信消费端（24 页）

从 [pages.json](../../clients/consumer-mp/src/pages.json) 生成清单，逐页登记：
页面路径、tabBar/分包、访问结果、主操作、请求清单、截图。

重点页面：
- 登录、首页、扫码/开门、购物车、结算/结果、订单列表/详情、退款、争议、充值、优惠券、积分、会员、消息、公告、客服、我的。

### 10.2 微信商户端（39 页）

从 [pages.json](../../clients/merchant-mp/src/pages.json) 生成清单。

重点页面：
- 登录、工作台、待办、柜机、补货建议、批量补货、备货单、锁定/撤销、汇总打印、采购、收货、分仓、月结、库存、货道、订单、争议、钱包、结算、分账、提现、团队、权限、报表、税号、经营分析、我的。

### 10.3 支付宝消费端

| 能力 | 用法 | 覆盖 |
|------|------|------|
| 构建校验 | `minidev build` | 编译/分包/产物合法性 |
| 真机预览 | `minidev preview -a <appid>` | 关键页真机打开 |
| 真机调试 | `minidev remote-debug` | DevTools 地址 + 日志 |
| 自动化检测 | IDE 实验室 → 真机云测（快速/深度） | 页面/功能/边界扫描，出报告 |
| 模拟器自定义点击 | Playwright Electron/CDP PoC | 登录/开门/充值/订单/争议 |

执行顺序：
1. `minidev login` → `minidev build` 通过。
2. 提交一次真机云测快速检测，确认报告可下载。
3. Playwright/CDP PoC 附着 IDE 模拟器，跑关键点击。
4. PoC 不通的交互用 `minidev preview` + 云测覆盖；仍覆盖不到的才人工，并写明原因。
5. 无微信品牌泄漏（`check:alipay-mp-leak`）。

### 10.4 运营后台

按 [menu.ts](../../clients/admin-vue/src/config/menu.ts) 的菜单分组逐页登记：概览、交易履约、设备商品、仓储履约、财务结算、商户管理、增长风控、系统。

每页至少验证：页面可打开、数据加载、筛选/分页、核心写操作、权限可见性、空态/错误态。

### 10.5 跨端一致性

同一订单在消费端/商户端/后台的金额、状态、商品行、时间一致；三端请求的端点必须在 §11 登记表中。

### 10.6 其余生产面（旧计划漏项，必须纳入）

| 面 | 现状 | 测试要点 |
|----|------|----------|
| 支付分 PayScore | `/api/v2/payment/payscore`、`PayScoreService`、订单 `payScoreUsed`、`check:mp-payscore-*` | 见 §B11；授权/扣款/回调/退款/解约/生产开关 |
| 定时任务/XXL-JOB | 实测约 42 个 `@XxlJob`，XXL-JOB 3.4.2 | 见 §B12；双跑幂等、停用开关、多副本、时区、漏跑告警 |
| 设备指令 | `LOCK/UNLOCK/REBOOT/SET_TARGET_TEMP/SELF_TEST` 在 edge 端有分支 | 每条指令都要有 ACK/超时/失败提示；不能静默丢弃 |
| 发票 | V190 + `/api/v2/ops/admin/invoices` | 开票申请/状态/金额/红冲；权限 |
| 设备租赁/押金月退 | V342 + `DepositMonthlyRefundJob` | 押金本金/月退/到期奖励/装机抵扣；任务幂等 |
| 场地租金分账/机器账单 | V355/V356 + `/ops/admin/site-contracts/{id}/rent-split-rules`、`machine-payee-bills` | 规则/出账/付款/对账 |
| OTA 固件 | `/api/v2/ops/admin/ota/releases`（根 `/api/v2/ops/admin` + `/ota/releases`）、设备 OTA check | 版本/下发/回执/失败重试 |
| 公众号绑定 | 两端 `official-account-bind` 页、`/api/v2/public/wechat-official-account` | 绑定/解绑/openid 去重/通知送达 |
| 短信 | `/internal/v1/sms`、短信 mock/真实通道 | 验证码/到达率/限流/失败重试 |
| 增长风控 | `/api/v2/ops/admin/growth`、增长风控 11 个菜单 | 规则/名单/风控事件/误伤 |
| 将邑兼容面 | `/jiangyi/api/**`、`/internal/v1/jiangyi` | 见 §9.5 主线 D |
| 提现通道 | `/api/v2/payout/wechat` | 见 §B6；微信转账终态/查单/回调 |
| dev mock | `/api/v2/dev/payment*` | **prod 必须 404**；负向断言必测 |

---

## 11. 全量接口兜底

### 11.1 端点清单来源（生产配置不能直接抓 OpenAPI）

🔴 **生产 profile 关闭了 springdoc**：`application-prod.yml` 里 `springdoc.api-docs.enabled=false`、`swagger-ui.enabled=false`。所以**不能**假设 `https://<生产域名>/v3/api-docs` 可用。

可行来源（按优先级）：

1. 本地/隔离测试实例以非 `prod` profile 启动，抓 `/v3/api-docs`；
2. 从构建产物/源码离线生成 OpenAPI；
3. 临时在隔离测试实例开启 springdoc，抓完立即关闭。

> 三种都不可用时，端点清单记 BLOCKED 并写明原因；禁止用旧文档/猜测代替。
>
> 🔴 采集脚本必须按**方法级注解**展开（`@GetMapping`/`@PostMapping`/`@PutMapping`/`@DeleteMapping`/`@PatchMapping`），多路径注解逐个展开；类级 `@RequestMapping` 只作分组，不能当端点数。

### 11.2 分类与用例组

- 分类：public / consumer / merchant / ops / internal / callback / dev-mock / static / **jiangyi-compat**。
- 端点族必须覆盖（旧表只列了约 1/3）：
  - `/api/v2/auth`、`/api/v2/public`、`/api/v2/public/wechat-official-account`
  - `/api/v2/sessions`、`/orders`、`/devices`、`/account`、`/payment`、`/payment/payscore`、`/payment/wechat`、`/payment/alipay`、`/payout/wechat`、`/disputes`、`/member`、`/coupons`、`/marketing`
  - `/api/v2/announcements`、`/api/v2/dicts`、`/api/v2/feedback`、`/api/v2/media`
  - `/api/v2/merchant/**`
  - `/api/v2/ops/**`、`/api/v2/ops/admin/**`
  - `/internal/v1/{sessions,devices,vision,sms,ops-alerts,demo,jiangyi}`
  - `/jiangyi/api/**`（将邑兼容面）
  - `/api/v2/dev/payment*`（仅测试环境；prod 必须 404）
  - `/admin/**`（静态）
- 每端点用例组：
  - C1 正常调用（合法 token + 合法参数）
  - C2 未认证（401）
  - C3 越权角色（403）
  - C4 参数校验（缺参/非法 id/超大 pageSize）
  - C5 只读端点分页/幂等边界
- 写端点默认只做安全探测；业务写必须进白名单。
- **执行分层（不降低登记）**：每个 URL 必跑 C1 + C2；C3–C5 对写端点、带参端点、权限敏感端点、资金/库存/内部/回调/后台管理全跑；纯只读无参 GET 可复用同一模板，但登记不能为空。
- 断言：HTTP 状态、`ApiResponse.code`、关键字段、无 500、无堆栈/SQL 泄漏。
- **生产负向专项**：`/api/v2/dev/**` 在 prod 必须 404；mock 支付/对账/提现开关必须 false。
- 输出：`api-endpoint-registry.json`，每个 URL 必须有处置结论。
- **端点数量分两层，不能混用**：
  - **类级根路径 81 个**（trade 79 / 全 services 81）；
  - **方法级可调用 URL 约 904 个**（实测方法级映射 901 处：trade 839 / jiangyi-gateway 58 / device-service 4；多路径注解展开后约 904，以脚本展开为准）。
  - **工作量按 URL 算，不按 81 算**：904 × 5 组 ≈ 4500 个用例。

---

### 11.3 非 REST 面（WS / Actuator / MQTT）

这三类抓不到 OpenAPI，必须单列登记；不能因为「端点清单里没有」就漏掉。

#### WebSocket

- 入口：`/websocket/device/{identifier}?token=`（`WebSocketConfig.java:51`；空闲超时 90s）。
- 用例组：
  - WS-C1：合法 token 握手成功；缺失/非法 token 拒绝。
  - WS-C2：未知 identifier 拒绝；跨设备 token 不能复用。
  - WS-C3：心跳/PONG、90s 空闲超时、断线重连。
  - WS-C4：重复消息/乱序/超大帧；不重复结算。
  - WS-C5：网关 `/websocket/` 转发与直连 gateway 行为一致。
- 证据：握手日志、WS 帧、设备状态。

#### Actuator

- `application.yml` 暴露 `health,info,prometheus`；nginx 只放行 `/actuator/health` 与 `/actuator/info`，其余 `/actuator/` 403（`infra/gateway/nginx.compose.conf:169`）。
- 用例组：
  - ACT-C1：`/actuator/health` 200（探针可用）。
  - ACT-C2：`/actuator/info` 200，当前基线应为空对象 `{}`（全仓无 `info.*` 配置、pom 无 `build-info` goal、产物无 `build-info.properties`）。若返回非空，**必须逐字段核对并暂停放行**——这条同时是「新增 info 字段」的回归闸；新增 `info.*` / `build-info` 时必须重评泄露面。
  - ACT-C3：`/actuator/prometheus` 经网关必须 403（即使后端暴露）。
  - ACT-C4：`/actuator/env`、`/actuator/beans`、`/actuator/heapdump` 等必须 403/404。
  - ACT-C5：直连后端端口（若可达）验证 actuator 不裸奔；生产安全组/防火墙不应开放。
- 证据：curl 状态码 + 响应片段。

#### MQTT

- device-service 负责 MQTT 桥；门禁 `check:edge-cloud-mqtt-contract`、拟建的 mqtt-callback-no-blocking-rpc（待建）。
- 用例组：
  - MQTT-C1：设备连接/鉴权；共享账号拒绝。
  - MQTT-C2：门事件/心跳/告警 topic 契约；字段与 edge-cloud 对齐。
  - MQTT-C3：QoS/重复消息去重；离线队列上限；DLT。
  - MQTT-C4：回调线程零阻塞出站 HTTP；队列满留未 ACK 等重投。
  - MQTT-C5：断线重连、设备离线/恢复、命令超时。
- 证据：MQTT 日志、消息计数、设备状态、门禁输出。

> 非 REST 面不纳入 OpenAPI 端点清单，但必须有独立登记表和用例组。

---

## 12. 非功能测试

### 12.1 性能

**容量输入**：柜机数 × 日均单量 × 开业峰值系数（如 3×）→ 目标 TPS/并发；P0 填写实际柜机数与单量后再锁定阈值，否则性能结论无法判断「够不够」。

| 项 | 方法 | 通过标准 |
|----|------|----------|
| 并发开门 | 同一柜机 N 并发 | 只成功一次，无脏状态（硬判据） |
| 轮询/读路径 | `scripts/perf/run-o8-staged.sh` 100/200/400 VU 分级 | P95 ≤ 800ms；错误率 ≤ 0.1%（脚本默认 `P95_MAX=800` / `ERR_MAX=0.001`） |
| 订单读高 VU | `scripts/perf/order_read_scale.jmx` | 100/200/400 VU 无 5xx、响应断言全过；上探 1000 VU 记录拐点；宿主机/引擎崩溃记环境天花板，不作应用容量结论 |
| 开门+结算闭环 | `scripts/perf/open_settle_cycle.jmx` 10 次循环 | 全部 code=0；无重复扣款/重复扣库存 |
| 列表性能 | 大分页/关键词/多条件 | 无内存分页，分页上限生效；P95 ≤ 800ms |
| 页面性能 | 后台/小程序首屏 | 无超时/白屏/崩溃；首屏加载时间记录为基线，阈值由产品/运维在 P0 锁定 |
| 慢查询 | 关键 SQL explain | 无全表扫描（按实际索引） |

> 阈值来源：`run-o8-staged.sh` 默认 `P95_MAX=800`、`ERR_MAX=0.001`；1000 VU 压测会打崩本机 Docker，须按脚本注释区分「应用过载」与「宿主机天花板」。首屏阈值在 P0 与产品/运维锁定，未锁定前按「无超时/无白屏 + 记录基线」执行，不伪造通过。
>
> 🔴 **压测执行前置（当前脚本硬编码 2026-09 开发值，跑前必须核对/替换）**：
> - `run-o8-staged.sh`：登录账号 `13800138000/123456`（脚本内无覆盖入口）、`DEVICE_ID=330449777078`、`BASE_PORT=18080` 都是开发/历史默认；必须改成 §5.2 的测试账号、**唯一实体柜（未上线）或 `edge/device-simulator`**，并对齐测试环境端口。
> - `run-order-read-scale.cmd`：`JMETER_HOME`、账号、`BASE_PORT=18080`、`DEVICE_ID=777740024057`、输出目录 `docs/uat-screenshots/2026-09-12/` 均为硬编码；需改为测试账号/唯一实体柜或 simulator/本次 runId 目录。
> - **压测优先用 `edge/device-simulator`，不要用唯一实体柜跑高并发/闭环压测**；物理柜只做低负载真机冒烟。
> - 两个启动器默认 `DEVICE_ID` 不一致（`330449777078` vs `777740024057`），不能混用。
> - `run-o8-staged.sh` 跑的是 `poll_scale.jmx`（轮询链路），不是 `order_read_scale.jmx`；`order_read_scale` 一次只接受一个 `USERS`，100/200/400 要各跑一次。
>
> 🔴 结算闭环重跑约束：`open_settle_cycle.jmx` 10 次循环会消耗同用户约一半的 20 次/小时会话风控额度，429 会被采样器记成失败。失败重跑必须换测试用户或等风控窗口，否则「重跑失败」与「真实缺陷」分不开。
>
> **Soak（长时间稳定性）**：100 VU 恒定 2h，**只走读/轮询链路（`poll_scale`）**，不跑 `open_settle_cycle`（会耗尽 20 次/小时风控额度）；观察堆占用、DB 连接、MQTT/WS 连接数、队列积压是否单调上升；做不到记 N/A + 原因。

### 12.2 安全

- 认证：未登录 401、过期 token、刷新 token、登出失效。
- 授权：角色/数据范围/跨商户/跨柜机/IDOR。
- 输入：SQL 注入、XSS、命令注入、超长/特殊字符、文件上传。
- 回调：签名校验、重放、金额篡改、来源校验。
- 限流：验证码、短信、支付、开门、报修。
- 敏感数据：手机号/openid/证书/密钥不明文返回；日志脱敏。
- 媒体面：`/api/v2/media/sku-images|ops-brand|ad-assets` 公开 by opaque id；`ops-avatars|business-licenses` 需运营会话。测匿名枚举、越权、自增 id 猜测、未授权访问。
- 管理后台：验证码、2FA、CSRF、cookie、安全头。
- 供应链（L0 静态层）：依赖与镜像漏洞扫描（SCA）、密钥不进镜像/不进 git；接入现有门禁链并在报告里留扫描结论。

### 12.3 可靠性

- 幂等：重复回调/重复提交/重复退款/重复提现。
- 超时：HTTP/DB/Redis/MQTT/WS 超时后的恢复。
- 重试：失败重试不双记账。
- 降级：第三方不可用时的提示/告警/兜底。
- 锁：并发开门/结算/库存/审批。

**通过标准**：上述五类专项均无未关闭 P0/P1；每个断言族至少一个负向对照（重复回调/重复提交/超时必须真实复现并证明不双记账）。

### 12.4 数据一致性

- 订单金额恒等式。
- 消费者余额（`user_account.balance_cents`）= Σ余额变动流水（`payment_operation` 中 `user_id IS NOT NULL` 且 `balance_before/after_cents` 非空的差额；微信/支付宝直付不计入）。三域钱包才用 `wallet_ledger`。
- 三域钱包（MERCHANT/LINE/STAFF）可用余额 = Σ对应域流水。
- 分账状态与金额一致。
- 柜内库存真值 `device_sku_inventory.quantity` 与批次账 `device_sku_lot.quantity` 一致；`sku_catalog` 是商品主数据、无库存列，不参与库存等式；`device_slot` 是货道配置，不是库存真值。
- 对账结果与订单/账单一致。
- 押金：`device_rental_deposit.balance_cents = amount_cents − Σ扣款/月退/抵扣流水`（按合同维度）。
- 积分：`member_points_log` 的 `sum(points)` 与用户积分余额字段（若有）一致；无独立余额字段时以流水为准。
- 券：**累计发放口径**（不筛 `status`，否则已用/已过期的券不计入，等式恒真、抓不住超发）：
  `SELECT count(*) FROM user_coupon WHERE coupon_def_id = ?` ≤ `CouponDefinition.maxIssueCount`；
  且 `issuedCount` 回填值 = 该 count。与 B15 并发断言共用同一口径。
- 通知/审计/流水可追溯。

### 12.5 可观测性

- 关键失败（支付失败、对账不平、设备离线、退款失败）有日志/指标/告警。
- 告警能真实触发一次，且内容可定位。
- 日志不含敏感信息。

### 12.6 兼容性

- 微信开发者工具版本、**iOS/Android 真机微信**（扫码、相机、授权弹窗）。
- 支付宝开发者工具/客户端版本、真机支付宝。
- 后台 Chrome/Edge 主流版本、不同分辨率。
- 弱网/断网/后台切换/杀进程恢复。
- 扫码入口：微信 `q`、支付宝 `qrCode`、普通二维码回退。

**通过标准**：微信 iOS/Android 真机、支付宝真机、后台 Chrome/Edge 的关键路径全部通过；出现阻断级兼容问题即不放行。

### 12.7 升级/迁移/回滚

- Flyway 迁移在空库和存量库都能通过；`flyway validate/info` 无 checksum 漂移。
- **已应用迁移禁止重写**；需要修复时走 `flyway repair` + 重建镜像/容器，不能直接改历史文件。
- prod `seed_env: none`：种子守卫迁移的写语句必须被跳过；`db/seed/R__*.sql` 随 jar 进包时，构建与 `--force-recreate` 分两步验证。
- 备份可恢复；恢复后资金/库存基线对平。
- **RPO ≤ 24h、RTO ≤ 2h**（数值需运维确认，但必须有目标）；从备份恢复到可登录/可下单的分钟数必须实测记录。
- 备份成功 ≠ 可恢复；必须有恢复演练证据（`ISSUES.md` 有备份钩子权限导致异地归档连续失败的先例）。
- 新版本 jar 可回滚到上一版本；回滚后数据兼容。
- 🔴 **只回滚应用、不回滚数据库**：新版本迁移已应用后，回滚上一版 jar，服务能起、`flyway validate` 通过（或明确 `outOfOrder`/`repair` 处置并留痕）、核心读写冒烟通过。这条不通过 = 没有回滚能力。
- 🔴 **小程序无法回滚**：只能重新提审/发版。上线前必须充分回归，并保留上一版包；线上问题优先用服务端开关/降级止血。
- 命令示例（以实际环境为准）：
  ```bash
  mvn -o -pl services/trade-service -am test -Dsurefire.failIfNoSpecifiedTests=false
  # 判据看输出里的 Tests run:，不看退出码
  ```

---

### 12.8 开关与降级面（止血台账）

每个开关必须做一次「改 → 生效 → 回滚」验证，不能只登记名字。表内 `prod 实际值`、`最近变更人/时间` 在 P0 逐项填，并另有签字页（§17）；止血时能回答「谁改的、什么时候改的」。

| 开关/配置 | 默认 | prod 实际值 | 最近变更人/时间 | 验证 |
|-----------|------|-------------|------------------|------|
| `AICABINET_MOCK_ENABLED` | false | **false** | env 文件 `2026-12-08 11:37`（待运维确认） | 待执行：prod 启动校验拒绝 true |
| `AICABINET_SECURITY_MOCK_ENABLED` | false | **false** | env 文件 `2026-12-08 11:37`（待运维确认） | 待执行：prod 启动校验拒绝 true（安全 mock 打开 = 越权风险） |
| `PAYSCORE_MOCK_ENABLED` | false | **false**（另 `PAYSCORE_ENABLED=false`、`PAYSCORE_LIVE_CHARGE_ENABLED=false`，支付分整体关闭） | env 文件 `2026-12-08 11:37`（待运维确认） | 待执行：支付分 mock 端点不可用；支付分链路按关闭态记 N/A/BLOCKED 需产品确认 |
| `PROFIT_SHARING_MOCK_ENABLED` | false | **false**（另 `PROFIT_SHARING_ENABLED=false`，分账未启用） | env 文件 `2026-12-08 11:37`（待运维确认） | 待执行：分账 mock 不生效 |
| `LINE_WITHDRAW_MOCK_ENABLED` / `MERCHANT_WITHDRAW_MOCK_ENABLED` | false | 均为 **false** | env 文件 `2026-12-08 11:37`（待运维确认） | 待执行：提现走真实通道 |
| `RECON_MOCK_ENABLED` | false | **false** | env 文件 `2026-12-08 11:37`（待运维确认） | 待执行：对账不用假账单 |
| `WECHAT_PAY_ENABLED` / `WECHAT_MINIAPP_ENABLED` | 必填 | 均为 **true** | env 文件 `2026-12-08 11:37`（待运维确认） | 待执行负向：不设值启动必须失败，恢复后必须成功（隔离环境） |
| `RECON_SCHEDULED_ENABLED` | true | **true** | env 文件 `2026-12-08 11:37`（待运维确认） | 待执行：对账/退款推进执行与停用生效 |
| `INTERNAL_API_ALLOW_ANY_SOURCE` | false | **false**（三容器一致）；CIDR=`10.0.0.0/8,172.16.0.0/12,127.0.0.0/8` | env 文件 `2026-12-08 11:37`（待运维确认） | 配置已核非裸奔；三连验证待执行 |
| `AUTH_COOKIE_SECURE` | — | **true**（另 `AUTH_COOKIE_ENABLED=true`） | env 文件 `2026-12-08 11:37`（待运维确认） | 待执行：启动校验与 HTTPS Cookie |
| `merchant_ops_config.photo_stocktake` / `photo_replenish` | 按商户 | 商户 `203734920585`：**false / false**（`updated_at 2026-12-01 07:28:51 UTC`） | 无历史表；`updated_at` 2026-12-01（变更人待查） | 待执行：开启后盘点/补货必须拍照，否则阻断，改后回滚 |
| `merchant_ops_config.max_inflight_orders` | 按商户 | 商户 `203734920585`：**1** | `updated_at 2026-12-01 07:28:51 UTC` | 待执行：超限拒绝下单 |
| `scheduled_task.enabled`（含 `refund-retry`） | 按任务；`refund-retry` 默认停用（DC-29 / V376） | 共 **53** 个任务：**3 个停用**（`deposit-monthly-refund`、`expiry-auto-writeoff`、`refund-retry`）、50 个启用（详见 `docs/testing/xxljob-handlers.json`） | `refund-retry` `2026-11-28 08:55:10 UTC`；`deposit-monthly-refund` `2026-10-24 14:32:05 UTC` | 待执行：停用后不执行、不被旁路；开启 `refund-retry` 需运营负责人确认并跑一轮（会置 `REFUND_FAILED` 并报 `REFUND_FAILED_MANUAL`） |
| `scheduled_task.enabled`：`expiry-auto-writeoff`（N-001） | **停用**（V575 种子 `enabled=FALSE`） | **false**（`updated_at 2026-12-16 03:16:53 UTC`，V575 应用） | V575 迁移种子（2026-12-16 部署 `e2643a1f`） | 待执行：停用不报废/不告警；开启前须预发验证一轮并回滚（`EXPIRY_WRITEOFF:<lotId>` 幂等；`PULL_OFF_TASK_OVERDUE`/`EXPIRY_UNTRACKED_SKU`） |
| 离线自动停售 | — | **开启**：`device.offline.auto_sales_lock_minutes=10`、`threshold_minutes=2`、`auto_unlock_enabled=true`、`auto_unlock_stable_minutes=5`、`manual_unlock_grace_minutes=45`；当前设备 `EG858564255060` 已被锁：`sales_locked=t`、原因「离线超时自动停售（超 10 分钟）」 | `device.offline.auto_unlock_enabled` `2026-12-07 07:27:40 UTC` operator `100000006（cwx）` false→true；其余历史初始化（待补审计） | 现状实证：离线已自动停售；「改→生效→回滚」三连待执行 |
| 平台/商户禁售锁 | — | 设备 `EG858564255060`：`sales_locked=t`（离线超时自动停售）、`sale_forbidden=f`、`price_locked=f`、`sku_edit_forbidden=f`、`lifecycle_status=DEPLOYED`；商户 `203734920585`：`allow_merchant_pricing_edit=true`、`allow_merchant_planogram_edit=false`、`pack_*=true` | 采样 2026-12-16（设备 `updated_at` 2026-12-12，变更留痕待复核） | 待执行：锁定后不能下单/开门；商户恢复售卖仅限自有锁（MA-515 回归） |

> 完整采样值、补充配置与签字页见 [docs/testing/reports/SWITCH_LEDGER_SIGNOFF.md](reports/SWITCH_LEDGER_SIGNOFF.md)。采样时间 2026-12-16（只读），未做任何开关改动。

> 🔴 `WECHAT_PAY_ENABLED` / `WECHAT_MINIAPP_ENABLED` 的 `:?` 必填要做成负向验证：临时不设值启动必须失败，恢复后必须成功；不能只写「按上线阶段」。

### 12.9 隐私合规

- 手机号/openid/证件/证书是否加密存储；日志/导出是否脱敏。
- 账号注销/数据删除请求的处理路径与保留期。
- 小程序隐私协议、订阅消息授权、位置/相机权限文案。
- 媒体面公开 id 是否会泄露个人信息（与 §12.2 联动）。

---

## 13. 缺陷管理与回归

### 13.1 严重级别

| 级别 | 定义 | 示例 |
|------|------|------|
| P0 | 资金损失/数据损坏/安全漏洞/生产不可用 | 双扣款、越权拿他人订单、结算错账 |
| P1 | 核心业务阻断，无规避 | 开门失败、支付失败、补货锁定失败 |
| P2 | 部分功能异常，有规避 | 某报表口径错、某筛选失效 |
| P3 | UI/文案/体验问题 | 文案错、样式错位 |
| P4 | 建议/优化 | 交互优化 |

### 13.2 流程

1. 发现 → 登记 MA/TEST 编号（复用 `docs/module-audit/ISSUES.md` 规则）。
2. 定级 → 指派 → 修复 → 复测 → 回归。
3. P0 立即停测，先止血/回滚，再继续。
4. 修复后必须补自动化/门禁（能钉住就钉住）。

### 13.3 回归范围

- 缺陷所在模块的全量用例。
- 同族入口（同服务/同页面/同权限/同资金链）。
- 相关门禁和单测。
- 主线 A/B/C/D 中受影响的场景。

---

## 14. 证据与防假绿

### 14.1 证据规范

- 根目录：`output/testing/<runId>/`。
- 主线：`mainline/A0-01-*.png`、`mainline/B2-03-*.png`。
- 接口：`api/EP-0001.json`。
- 页面：`mp-consumer/<page>.png`、`mp-merchant/<page>.png`、`mp-alipay/<page>.png`。
- 每条证据含：时间、构建 SHA、操作端、请求/响应摘要、截图。

### 14.2 机器校验（P0 前置）

> 2026-12-16 落地状态：`scripts/testing/` 四个脚本（`collect-api-endpoints.mjs`、`collect-mp-pages.mjs`、`run-api-sweep.mjs`、`verify-test-evidence.mjs`）与 `scripts/check-jiangyi-gather-chain.mjs`（含 `.test.mjs`，已接入 `check:audit-gates`）均已创建；`verify-test-evidence.mjs --self-test` 五方向通过，门禁负向注入可红/还原可绿。登记表已生成：端点 **916 URL**（trade 843 / jiangyi-gateway 69 / device-service 4）、页面 **63 页**（消费 24 / 商户 39）、主线场景 **121 条**、非 REST **15 条**、XXL `@XxlJob` **41 个** + seed 40 条 + 托管任务 40 个。**2026-12-16 W1 开始执行**：A0-01 PASS、A0-03 PASS、A0-02 部分完成（采购/财务已测、线长/补货员待小程序环境）记 BLOCKED；证据在 `output/testing/2026-12-16-W1-A0/`。**同日续跑 A1/A3/A6 全部 PASS**：A1-01 商户 657779817718（默认费率 0）/A1-02 商户主账号 100000014 商户端 H5 登录只看到自己/A1-03 双端资料一致；A3-01 分仓 658046461518+货位/A3-02 负责人分仓采购收货入库（出库单生成依赖补货任务留 W2 实测）；A6-01 供应商 712029563046+SKU100009 采购价 200 分/A6-02 收款方 1 绑定供应商且账户密文+掩码/A6-03 PURCHASE_ORDER 有定义走两级审批、临时停用定义后无定义单步直过并恢复；证据在 `output/testing/2026-12-16-W1-A1A3A6/`，造数/清理见 `docs/testing/seeds/2026-12-16-w1-a1a3a6.sql`；其余条目仍 UNPROCESSED，放行校验仍为红（`verify-test-evidence.mjs` 仍有未处置条目）。**2026-12-16 续跑 A2/A4/A5/A7（W1，runId `2026-12-16-W1-A2A4A5A7`）**：共 18 条，**18 PASS**（A4-04 用户开机后补测通过）。A2-01 点位/场地合同、A2-02 线路+绑柜+线长（线长仅见 TEST-2026-12-R1 设备 A）、A2-03 补货员范围（仅见设备 A）均 PASS；A4-01 柜机登记、A4-02 绑商户/仓库/线路/点位（商户端可见 A/B）、A4-03 押金/退款策略/温控计划（`device_info.deposit_cents=500` 预授权 500 分、`target_temp_c=8`）PASS，A4-04 设备上线补测 PASS（用户开机后真机 EG858564255060 于 2026-12-16 15:13:11 CST 上线：API ONLINE、DB online_since=07:13:11 UTC、网关 ws connected+10s 心跳、后台设备详情显示「在线」；将邑协议无运维远程开门，实测 OPEN_DOOR 返回 501「将邑柜不支持运维开门」，前端按协议隐藏该按钮并提示走补货开门/消费者扫码，待 W2 覆盖；另真机 15:03–15:06 曾两次 WS 1006 掉线且离线超 10 分钟自动停售，受 token 限频 2 次/10 分钟影响重连较慢，稳定在线 5 分钟后每 5 分钟任务自动解锁）；A5-01 SKU（条码 6901234567892 唯一、重复 409）PASS（**税率未建模：`sku_catalog` 无税率列，本条税率项记 N/A**）、A5-02 上下架双端可见性同步、A5-03 货道绑定/容量 8/库存 6、A5-04 点位定价 350 分与消费端 ¥3.50 一致、A5-05 三端名称/价格/单位/图片一致 PASS；A7-01 采购单金额 5×150=750 分待审批、A7-02 两级审批留痕、A7-03 分两次收货 3+2 与批次效期落库、A7-04 仓库库存 5 与流水 +3/+2、分配记录一致、A7-05 应付 750 付清且同幂等键幂等/异金额 409、A7-06 已付款退货 409 + 超量 400 全回滚 PASS。本轮按用户纠正**不使用 H5**：小程序证据用微信开发者工具 mp-weixin 产物 + miniprogram-automator（商户 9420/消费 9421，截图 527×1137，含商户端/线长/补货员/消费端），运营后台操作用可见浏览器 Playwright（headless:false）截图；业务造数仍优先走业务 API，消费端账号 100000017 走一次性 SQL，全部记录在 `docs/testing/seeds/2026-12-16-w1-a2a4a5a7.sql`；证据在 `output/testing/2026-12-16-W1-A2A4A5A7/`，登记表 18 条已回填。**2026-12-16 续跑 A8/A9（W1，runId `2026-12-16-W1-A8A9`）**：共 13 条，**13 PASS**。A8-01 建议（低阈值 2→6，qty=6/cap=8 → suggestQty=2 LOW_STOCK、在途 0）；A8-02 生成备货单 14 DRAFT（无 task/outbound、库内无新任务/出库）；A8-03 编辑确认 3 瓶单位瓶（同值锁定进入另一单 16；独立编辑态截图缺口已记入 crossEnd）；A8-04 锁定建 task 1027/outbound 1024（重复锁定幂等；主流程 16→task 1028/outbound 1025），出库行由锁定生成而任务行需签到后提交实收；A8-05 自提自送 complete 同事务 DRAFT→SHIPPED、仓库 5→2、流水 -3、warehouse_in_transit id4 同事务立即 RECEIVED（open 在途=0）；A8-06 签到→提交 RESTOCK 实收 2（applied=f）→上传凭证 fileId 8→require_door=true 离线无开门会话 409「请先补货开门后再完成上架」→临时置 `replenishment.complete.require_door=false` 等双副本 30s 缓存过期后 complete 200（行 applied=t、任务 1028/备货单 16 COMPLETED、柜内 6→8、last_restock_qty=8、批次 B-2026-12-16-4394CD=2；测试后已恢复 true）；A8-07 出库 3 vs 实收 2 → outbound line remainder_qty=1、无 open 在途、账实对平；A8-08 已锁定单 14 撤销 → prep/task 1027/outbound 1024 同步 CANCELLED 无孤儿，草稿 15 直接撤销；A8-09 仓内盘点单 11 行 13（货位 bin2，book2→counted1 盘亏 1 NORMAL_SHRINKAGE）商户完成、超管第二人过账 ADJUSTED（approved_by=100000006，warehouse_inventory 2→1、bin_stock 2→1、movement id10 STOCKTAKE -1、审计 STOCKTAKE_ADJUST），草稿 10 取消，负向自审单 12 超管自行过账 403「盘点过账需第二人复核」（单 12 停 COMPLETED 残留，已记 seed），柜内盘点超管 8→7（version 3→4，lot 6+1=7 一致，审计 REPLENISH_STOCKTAKE_ADJUST），凭证 fileId 9/10/11；夹具：SQL 补货位库存行 id=2 与临时 `warehouse_manager`(manager_id=4) 已删。A9 真机 EG858564255060 将邑测试机（新增测试账号 100000018/19900000011 绑定商户 203734920585）：A9-01 在线 ONLINE/available=true/busyReason=NONE、SKU100009 ACTIVE 250 分覆盖 300 分、库存 2/5；A9-02 消费端商品雪碧 ¥3.00/件 图片/单位/在柜 2 件；A9-03 后台/商户/消费端三端库存一致=2、定价 effective 300 与 base 250、小程序三端截图一致；A9-04 `checkout.preauth_cents=10`、`consumer.pay_channel_select.enabled=true`、支付通道 live、后台参数页截图，支付记录引用真机 2026-12-09 历史 PREAUTH_FREEZE/RELEASE 10 分各 6 对与 300 分已付订单（本轮未新发起真实扣款，crossEnd 已注明）。小程序证据用微信开发者工具 mp-weixin + miniprogram-automator（商户 9422/消费 9421），后台用可见浏览器 Playwright，造数/清理见 `docs/testing/seeds/2026-12-16-w1-a8a9.sql`，证据在 `output/testing/2026-12-16-W1-A8A9/`，登记表 13 条已回填。

必须先完成：

1. 创建 scripts/check-jiangyi-gather-chain.mjs + scripts/check-jiangyi-gather-chain.test.mjs，并**同批**接入 `package.json`、`check:audit-gates`、CI/preflight（`AGENTS.md` 第 7 条；否则 `check-audit-gates-wiring` 判红）。
2. 创建 scripts/testing/collect-api-endpoints.mjs、collect-mp-pages.mjs、run-api-sweep.mjs、verify-test-evidence.mjs。
3. `check-jiangyi-gather-chain` 负向验证：注入一个 `deleteBatchNoNew` 调用点必须红，还原后必须绿，并断言零残留。
4. `verify-test-evidence.mjs --self-test` 跑通「空处置 / PASS 无证据 / 缺端点 / BLOCKED 无原因 / 合法绿」五个方向。
5. 再把它接入执行流程。

校验规则（实现后）：

1. 主线场景登记表每条必须有状态和证据；PASS 必须有截图 + 跨端断言。
2. 端点登记表必须与本次 OpenAPI 清单全量对齐；PASS 必须有 HTTP 状态 + 断言 + 证据。
3. FAIL 必须挂 `MA-xxx` / `TEST-xxx`；BLOCKED 必须写具体原因。
4. 页面清单必须覆盖 `pages.json` 全部页面；PASS 必须有截图。
5. 任一缺口 exit 1，打印缺口行。

### 14.3 负向对照

每个断言族至少一个故意失败样例：
- 错角色必须真 403；
- 错 id 必须真 404；
- 重复提交必须真幂等；
- 不存在页面必须真实报错。

🔴 **fixture 必须给非零存量值**：资金/库存类判据在存量恰为 0 时会恒绿。负向对照必须构造「有余额、有库存、有流水」的数据后再断言，不能拿空库/零值证明。

---

## 15. 执行流程与门禁

| 阶段 | 内容 | 准入 | 准出 |
|------|------|------|------|
| P0 | 环境与安全基线 + 脚本就绪 | — | 环境/账号/测试租户/支付策略确认；registry/校验脚本可运行；**压测前置就绪**（账号替换、唯一实体柜或 `edge/device-simulator`、端口对齐、2–3 个测试用户轮换风控额度）；**将邑对接人 + 联调窗口（日期/时段）已确认**，厂商侧阻塞按 §9.5 D9 登记；ISSUES.md 中 fixing 的 P0/P1 逐条复核（复核表见 §15.2） |
| P1 | 主线 A 开业 | P0 完成 | A0–A9 全过 |
| P2 | 主线 B 日常 | P1 完成 | B1–B23 全过或 N/A 有理由 |
| P3 | 主线 C 异常 | P2 完成 | C1–C9 全过/豁免 |
| P3.5 | 主线 D 将邑专项 | P3 完成 | D0–D9 全过/厂商阻塞登记 |
| P4 | 三端页面矩阵 | P3.5 完成 | 页面覆盖达标 |
| P5 | 接口兜底 | P4 完成 | 端点 100% 处置 |
| P6 | 收口放行 | P5 完成 | 残留 0、基线平、门禁绿、签字 |

> 🔴 **阶段是「准出顺序」，不是「执行顺序」**：工作流可跨阶段并行（如 W6 在 P1 期间跑只读/负向、W7 独立跑），但阶段准出按依赖判定。

**暂停条件**：发现 P0、环境不可用、数据污染风险、关键第三方通道长时间不可用。

**恢复条件**：根因定位/规避方案确认、环境恢复、数据回滚完成。

### 15.1 执行矩阵与并行策略（解决"跑不完"）

测试面很大：后台 **80 个菜单路径**、小程序 **63 页**（消费 24 + 商户 39）、**类级根路径 81 个 / 方法级 URL 约 904 个**（trade 839 / jiangyi 58 / device 4；多路径展开约 904），每 URL 5 组用例 ≈ 4500 个。全串行不现实，按工作流并行：

| 工作流 | 内容 | 依赖 |
|--------|------|------|
| W1 主数据/采购/补货 | 后台 A0–A8、B1 | 无（先跑） |
| W2 消费者交易 | 消费端 B2/B3/B7/B8 | 依赖 W1 完成首铺 |
| W3 商户运营 | 商户端 B1/B4/B6/B9 | 依赖 W1/W2 数据 |
| W4 财务/对账 | 后台 B4–B8 | 依赖 W2/W3 产生订单 |
| W5 支付宝端 | 支付宝 B2/B7/B8 | 依赖 W2 数据 |
| W6a trade REST | 839 方法级 URL | 可早于 W2 并行（只读/负向） |
| W6b jiangyi REST | 58 方法级 URL | 依赖设备/网关 |
| W6c device REST | 4 方法级 URL | 独立 |
| W6d 非 REST | WS / Actuator / MQTT | 依赖设备/网关 |
| W7 将邑专项 | §9.5 D0–D9 | 独立设备，可独立并行 |
| W8 非功能/上线演练 | §12/§18 | 依赖主线稳定后 |

**新增场景归属（不写归属就等于没人跑）**：

| 场景 | 归属工作流 | 前置 |
|------|------------|------|
| B13 柜机盘点 | W1 + W3 | 首铺完成 |
| B14 价格快照 | W2 | 订单数据 |
| B15 券并发 | W2 | 券/活动数据 |
| B15 CB-106 线长范围券/活动 | W2 + W3（台账归属 W4） | 线长 L1/L2/停用线长 + 柜机 ACTIVE 绑定 + 券/活动数据（造数见 §B23） |
| D7-04~D7-07 OSS 凭证专项（N-004） | W7 + W8 | 将邑测试设备 + 两商户/两柜机视频数据 + OSS 已配置/未配置两态 |
| B16 押金/月退 | W4 | 商户/柜机 |
| B17 通知送达 | W3 | 订单/退款 |
| B18–B23 高频场景 | W2 + W4 | 订单/退款/库存数据 |
| §12.8 开关台账 | W8；P0 先做「改→生效→回滚」三连 | 环境 |
| §12.9 隐私合规 | W2 + W6 | 账号/媒体 |

规则：
- **核心域不抽样**：资金、库存、权限、结算、退款、将邑主链全量执行。
- **长尾页面可分层抽样**：后台低频页面至少「可打开 + 数据加载 + 权限可见」；小程序长尾页至少访问 + 截图。
- 所有页面/端点仍要**全量登记**，执行方式可以是抽样，但状态不能空。
- 数据依赖用「主数据脚本 + 快照复用」，避免每个工作流重复建商户/柜机。
- **产出单元**：端点处置、页面证据、主线场景、缺陷复测；按「人力 × 产出单元」在启动会换算，本计划不写死工期。
- **最低可放行子集（不得抽样）**：资金/库存/权限/结算/退款/将邑主链 + 三端登录/开门/购物/订单/退款。

### 15.2 当前已知阻塞项（执行前必须处理）

实测 `docs/module-audit/ISSUES.md`：

- P0 共 11 条：**7 fixed + 4 fixing（MA-513/514/515/516，均标注源码已改未提交/未部署/未实机点验）**；MA-654 已于 2026-12-15 fixed（旧学习链残留清理）；
- P1 共 123 条，其中 **21 条 `fixing`**；
- 多条标注「源码已改，未提交/未部署/未实机验证」。

P0 阶段必须逐条复核：源码是否已提交、是否已部署到测试环境、是否已实测。复核结果写入 §17 的执行报告；未复核完不得进入主线。若用户决定「带条件上线」，必须把未复核项列入阻塞清单并签字。

**复核手段（不允许只看代码）**：

- 找提交：`git log --grep=MA-xxx --oneline`；
- 判断是否进主干：`git branch --contains <sha>`；
- 判断是否已部署：在目标环境查构建 SHA / 镜像 tag，与提交 SHA 对齐；
- 判断是否实测：必须有证据文件路径（`output/testing/<runId>/...`）。

复核表固定列：MA 号 / 提交 SHA / 是否合并主干 / 部署 SHA / 实测证据路径 / 结论，落在 [docs/testing/reports/ISSUES_RECHECK.md](reports/ISSUES_RECHECK.md)（2026-12-16 已生成：25/25 源码已提交并部署 `e2643a1f`，0/25 有实测证据 → 全部维持 `fixing`，列入待实测/上线阻塞清单）。

**部署 SHA 取证方式**：镜像 tag 或容器启动日志首行；**不使用 `/actuator/info`**（该端点基线为空对象，加 `info.*` / `build-info` 需按 §11.3 ACT-C2 重评泄露面）。

补充阻塞项：

- **MA-654（P0，已 fixed 2026-12-15）**：将邑学习完成回调断链已随旧学习链 §12B.8 退场一并清理（网关 `GatherNotifyController` / `TradeInternalClient` 转发 / 白名单 / 登记残留已删）；当前 `services/` 零命中 `gather-finish-notify`。D5-02 按当前代码改为「旧端点 404 + 无残链 + 门禁绿」回归。
- **`deleteBatchNoNew` 假绿**：已由静态门禁 `check:jiangyi-gather-chain`（2026-12-16 创建并接入 `check:audit-gates`）证明 `services/` 零调用点、登记册保持 absent、`gather-finish-notify` 不得悬空。
- **将邑真机当前离线（用户说明：测试时再开机）**：测试服务器唯一实体将邑测试机 `EG858564255060`（identifier `CQYB10720`）`last_ws_online_at=2026-12-09 18:00(+08)`，当前 `OFFLINE` 且被「离线超时自动停售」锁定；服务器侧配置齐全（prod profile、`JIANGYI_PUBLIC_BASE_URL=https://cabinet.easygovm.com`、domainConfig 自钉 pinned、JWT secret 已配、`auth_enabled=t`），`jiangyi:day1-check` 3 条路由门全过（domainConfig 200 / catch-all 401 / WS 401）。**2026-12-16 用户确认：设备是测试前关闭、测试时会开机**，因此真机/厂商配合项（D1-04、D2、D3、D6 真机、D7 真机、D8 厂商向）在真机开机窗口内补测；写路径/并发/压测仍优先用 `edge/device-simulator` / `simulator/jiangyi/JiangyiDeviceSimulator` 覆盖。
- **MA-655（P1，2026-12-16 P0 三连验证实测发现，open）**：多实例 trade-service（当前 2 实例）+ `SystemConfigService` 本地 30s 配置缓存，写接口只失效本实例；改配置/回滚后窗口期内另一实例返回旧值（实测 `consumer.coupon_entry.enabled` 回滚后 6 次公开配置读回 `true,false,true,false,true,false`，35s 后才全回 `false`）。已登记 `docs/module-audit/ISSUES.md`，**处置建议：列为放行前修复项，改为写后跨实例失效（Redis 发布/订阅或共享缓存/版本号）并补回归测试与门禁判据**；修复部署前按阻塞项处理。
- **`DemoDataBootstrap`**：测试环境若 mock=true，启动会写回演示数据；清理前先关 mock 或把重启复核纳入清理。（当前服务器 `AICABINET_MOCK_ENABLED=false`）
- **XXL-JOB 调度库单点**：`infra/docker-compose.xxljob.yml` 用独立 `mysql:8.0` 存调度数据，资金任务全依赖；宿主重启后必须验证调度中心回来（见 §3 R15）。

---

## 16. 角色与职责

| 角色 | 职责 |
|------|------|
| 测试负责人 | 计划、登记表、执行编排、报告、放行建议 |
| 产品 | 业务口径确认、验收标准、P2 豁免决策 |
| 后端 | 接口/资金/库存/定时任务问题定位与修复 |
| 前端/小程序 | 页面/交互/跨端一致性问题定位与修复 |
| 运维/DBA | 环境、备份、回滚、监控、只读账号 |
| 安全 | 安全专项、权限/回调/敏感数据复核 |
| 将邑专项 | 厂商协议/设备联调/网关日志/`deleteBatchNoNew` 红线 |

---

## 17. 交付物

| 交付物 | 位置 | 状态 |
|--------|------|------|
| 本测试计划 | `docs/testing/PRE_PRODUCTION_TEST_PLAN_2026-12.md` | 已有 |
| 主线场景登记表 | docs/testing/mainline-scene-registry.json | **已创建（2026-12-16，121 条；待执行处置）** |
| 端点登记表 | docs/testing/api-endpoint-registry.json | **已创建（2026-12-16，916 URL；待执行处置）** |
| 非 REST 登记表 | docs/testing/non-rest-registry.json | **已创建（2026-12-16，15 条；待执行处置）** |
| 页面清单 | docs/testing/mp-page-inventory.json | **已创建（2026-12-16，63 页；待执行处置）** |
| 证据校验脚本 | scripts/testing/verify-test-evidence.mjs | **已创建（2026-12-16，`--self-test` 5/5 通过）** |
| 将邑采集链静态门禁 | scripts/check-jiangyi-gather-chain.mjs + .test.mjs | **已创建并接入 audit-gates（2026-12-16）** |
| 执行报告 | docs/testing/reports/ | 待生成 |
| 压测报告 | docs/testing/reports/perf/ | 待生成 |
| 开关台账签字页 | docs/testing/reports/SWITCH_LEDGER_SIGNOFF.md | **已创建（2026-12-16：prod 实际值已填；已完成 system_config 2 项 + merchant_ops_config 1 项 API 三连验证并发现 MA-655；其余三连待执行、签字待签）** |
| 定时任务清单 | docs/testing/xxljob-handlers.json（名称/类/方法/cron/是否注册） | **已生成（2026-12-16：@XxlJob 41 / seed 40 / 托管任务 40；调度中心实况待环境核对）** |
| 基线快照 | docs/testing/baseline/<runId>.json（含时间戳/构建 SHA/环境标识/每条 SQL 结果） | **已生成测试前快照（`2026-12-16-p0-pre.json`）**；测试后/清理后待生成 |
| 造数/临时账号 SQL 记录 | `docs/testing/seeds/` | **已有（2026-12-16：账号与线路造数、临时验证管理员；含回滚/停用 SQL）** |
| ISSUES 复核表 | docs/testing/reports/ISSUES_RECHECK.md（MA 号/提交 SHA/是否合并主干/部署 SHA/实测证据路径/结论） | **已生成（2026-12-16；25 条 fixing：源码/部署复核完成，实测证据 0/25）** |
| 证据 | output/testing/<runId>/ | 待生成 |
| 缺陷清单 | `docs/module-audit/ISSUES.md`（MA 编号） | 已有，持续更新 |
| 放行结论 | docs/testing/reports/RELEASE_VERDICT.md | 待生成 |

---

## 18. 生产上线与回滚演练

### 18.1 上线前

- [ ] 备份数据库/对象存储/配置/证书。
- [ ] **备份 XXL-JOB 调度库**：`infra/docker-compose.xxljob.yml` 的独立 `mysql:8.0` + `xxljob-mysql-data` 卷（cron、任务配置、调度日志都在这里；丢了无法恢复）。
- [ ] **备份/确认 Redis**：生产 Redis 承担会话、锁、缓存；确认 RDB/AOF 策略与恢复方式，明确哪些数据可重建、哪些不可。
- [ ] 恢复演练必须验证：**调度中心可登录、约 42 个 handler 的 cron 与代码一致**（与 §17 `xxljob-handlers.json` 对齐）。
- [ ] 恢复演练必须使用**脱敏副本**，或在一次性隔离环境执行、演练后销毁并留痕；禁止把生产真实用户数据直接恢复到测试库（§2.2）。
- [ ] **prod profile 受控起栈演练**：确认 CORS/密钥/支付开关等配置能通过启动校验（`application-prod.yml` 记载此前从未真正以 prod profile 起过栈）。
- [ ] 确认迁移脚本在存量库可执行；`flyway validate/info` 无 checksum 漂移；prod `seed_env: none` 生效。
- [ ] 确认新版本 jar/小程序包已构建并校验。
- [ ] 确认监控/告警规则已加载。

### 18.2 上线

- [ ] 按 §18.5 灰度能力核实结果执行（有灰度路由 → 低权重灰度；无 → 单实例 + 开关 + 快速回滚）。
- [ ] 健康检查、登录、设备在线、商品可读、订单可读。
- [ ] 支付/退款/提现只读探针。
- [ ] 观察错误率、延迟、队列、告警。

**上线观察阈值（数值在 P0 由运维锁定；未锁定不得上线）**：

| 指标 | 触发阈值 | 持续时间 | 动作 |
|------|----------|----------|------|
| 支付成功率 | < 98% | 5 分钟 | 触发 §18.3 回滚评估 |
| 5xx 错误率 | > 1% | 5 分钟 | 同上 |
| 设备在线率 | < 95% | 10 分钟 | 同上 |
| 接口 P95 | > 800ms | 10 分钟 | 降级/限流 |
| 队列积压 | > 500 条 | 10 分钟 | 告警 + 扩容 |

> 阈值已于 2026-12-16 按建议值锁定（用户确认；P95 与 §8 压测口径 `P95_MAX=800` 一致）。运维负责人放行前在签字页/§5.5 补签确认。阈值未锁定前 §18.3 的「支付失败率异常」等表述不成立。

### 18.3 回滚

- [ ] 触发条件：P0、**§18.2 阈值表任一项触发**、结算错账、设备大面积离线。
- [ ] 回滚 jar + 恢复备份（如迁移不可逆）。
- [ ] **只回滚应用、不回滚数据库**：新版本迁移已应用后，回滚上一版 jar，服务能起、`flyway validate` 通过（或明确 `outOfOrder`/`repair` 处置并留痕）、核心读写冒烟通过。
- [ ] **已应用 Flyway 迁移禁止重写**；需要修复走 `flyway repair` + 重建镜像，不能直接改历史 SQL。
- [ ] **小程序无法回滚**：只能重新提审/发版。上线前保留上一版包；线上问题优先用服务端开关/降级止血。
- [ ] 回滚后复跑冒烟 + 资金/库存基线。
- [ ] 记录回滚原因、时间、影响范围。

### 18.4 上线后冒烟

- 消费者扫码→开门→结算（测试柜机）。
- 商户端补货/订单/钱包读取。
- 后台订单/设备/对账读取。
- 三端金额/状态一致。

### 18.5 D-Day 运行手册与资源水位

- **停止权**：明确谁有权喊停（测试负责人/运维负责人/技术负责人），谁有权批准继续。
- **变更冻结**：上线窗口内冻结非紧急变更；紧急变更需谁批准、如何留痕。
- **值班与通知**：值班表、告警通知渠道、升级路径（超时未响应升级）。
- **证书/密钥到期清单**：微信支付 API 证书、HTTPS 证书、小程序密钥、将邑 secret；提前 30 天告警实测。
- **资源水位告警**：磁盘、日志量、JVM、DB 连接、MQTT/WS 连接数；上线首日重点观察。
- **灰度能力核实**：实际有灰度路由才写「低权重灰度」；没有则改为「单实例 + 开关 + 快速回滚」，不假设不存在的机制。

---

## 19. 给其他 AI 的评审问题清单

请逐条给意见，可直接引用章节号：

1. §3 风险矩阵是否漏了关键风险（如数据迁移、第三方回调、并发、权限）？
2. §7–§9 主线 A/B/C/D 是否覆盖所有资金路径和状态机分支？
3. 退款是否同时覆盖「结算前」和「结算后」？分账冲正是否可验证？
4. §10 页面矩阵是否应以 `pages.json` 全量为准？有没有关键页遗漏？
5. §11 全量接口兜底是否应强制 100% 处置？哪些端点可以合法 N/A？
6. §12 非功能测试是否缺少性能阈值、容量、长时间稳定性？
7. §12.2 安全测试是否覆盖 IDOR、越权、回调重放、敏感数据泄漏？
8. §13 缺陷分级是否合理？P2 豁免是否需要产品签字？
9. §14 证据门禁能否真正判红？有没有可能被伪造？
10. §18 回滚演练是否可执行？迁移不可逆时如何恢复？
11. 测试数据清理是否可证明？资金类数据如何处理？
12. 支付宝自动化 PoC 失败时的降级路径是否可接受？
13. §5.4/§12.4 的列名、钱包域（`user_account` vs `wallet_account`）是否还有错？
14. §B4 费率口径：V15 默认 1000 已被 V382 改为 0，计划是否要求「实测当前库值 + 同时覆盖 0 与非 0」？
15. §9.5 将邑 D0–D9 是否覆盖厂商边界（token/domainConfig/WS/上报/视频/禁令）？
16. §B11 PayScore、§B12 XXL-JOB 专项是否足够？还缺哪些回调/任务？
17. §15.1 并行与抽样策略是否可接受？哪些页面/端点必须全量、不能抽样？
18. §14.2 脚本未落地前，放行门槛是否应先标「未就绪」而不是可勾选？
19. §20.1 命令是否已按「Windows pnpm 假绿 / Tests run: / Maven -am」纪律改对？
20. §1.2 与 §12 是否一一对应？性能/可靠性/兼容性门槛是否可执行、阈值是否有来源？
21. §B5 渠道净额/手续费是否覆盖微信/支付宝/银行三方对平？
22. §B13 盘点（柜机+仓内）是否覆盖差异过账、凭证配额、盘点期间能否售卖？
23. §12.8 开关台账、§5.5 生产配置基线、仅回滚应用、RTO/RPO 是否可执行？
24. §11.2 是否已把「81 类级根路径 vs 约 904 个方法级 URL」分清？工作量是否按 URL 算？
25. §11.3 的 WS / Actuator / MQTT 用例组是否覆盖鉴权、负向、重连、去重、泄露？
26. B14–B23 的覆盖面与工作流归属是否清楚？券成本归属、批量导入、负库存、0 元单是否够？
27. §12.9 隐私合规、§18.5 D-Day 运行手册/证书到期/资源水位是否可执行？
28. §5.6 单实体柜策略是否清楚：simulator 与物理柜分工、数据前缀、快照/清理？

---

## 20. 附录

### 20.1 常用命令

```bash
# 后端单测/集成（跨模块必须带 -Dsurefire.failIfNoSpecifiedTests=false）
mvn -o -pl services/trade-service -am test -Dsurefire.failIfNoSpecifiedTests=false
mvn -B verify -pl services/trade-service,services/device-service,services/jiangyi-gateway -am
# 判据看输出里的 Tests run:，不要只看 exit code

# 门禁/预检（Windows 下优先 node 直调，pnpm run 可能空转且 exit 0）
node scripts/pre-push-ci-preflight.mjs
node scripts/run-audit-gates.mjs

# 前端单测（在对应包目录执行；看 vitest 汇总用例数，不只看退出码）
cd clients/admin-vue && node node_modules/vitest/vitest.mjs run
cd clients/consumer-mp && node node_modules/vitest/vitest.mjs run
cd clients/merchant-mp && node node_modules/vitest/vitest.mjs run

# 构建
node scripts/build-admin.mjs
# 小程序构建按 package.json 脚本逐段执行；Windows 优先 node 直调中间脚本
# 支付宝
minidev login
minidev build
minidev preview -a <appid>
minidev remote-debug
# 真机云测：IDE 实验室 → 真机云测

# 微信 automator
cli auto --project clients/consumer-mp/dist/dev/mp-weixin --auto-port <port>
cli auto --project clients/merchant-mp/dist/dev/mp-weixin --auto-port <port>

# 测试基础设施（P0 前置，待创建后可用）
node scripts/testing/collect-api-endpoints.mjs
node scripts/testing/collect-mp-pages.mjs
node scripts/testing/run-api-sweep.mjs --dry-run
node scripts/testing/verify-test-evidence.mjs --self-test
```

> 命令以实际环境/版本为准；执行前先 `--help` 确认参数。

### 20.2 端点分类

| 前缀 | 分类 | 典型角色 |
|------|------|----------|
| `/api/v2/auth` | public | 无 |
| `/api/v2/public`、`/api/v2/public/wechat-official-account` | public | 无 |
| `/api/v2/sessions`、`/orders`、`/devices`、`/account` | consumer | 消费者 |
| `/api/v2/payment`、`/payment/payscore`、`/payment/wechat`、`/payment/alipay` | consumer/callback | 消费者/渠道 |
| `/api/v2/payout/wechat` | callback | 渠道 |
| `/api/v2/disputes`、`/member`、`/coupons`、`/marketing` | consumer | 消费者 |
| `/api/v2/announcements`、`/dicts`、`/feedback`、`/media` | consumer/public | 消费者/公开；`/media` 部分需运营会话 |
| `/api/v2/merchant/**` | merchant | 商户 |
| `/api/v2/ops/**`、`/api/v2/ops/admin/**` | ops | 运营 |
| `/internal/v1/{sessions,devices,vision,sms,ops-alerts,demo,jiangyi}` | internal | 内部 key/设备 |
| `/jiangyi/api/**` | jiangyi-compat | 将邑设备 |
| `/api/v2/dev/payment*` | dev-mock | 仅测试环境；**prod 必须 404** |
| `/admin/**` | static | 运营后台 |

重点运营面（实测存在，旧表漏列）：`/api/v2/ops/admin/invoices`、`/device-rental`、`/machine-payee-bills`、`/site-contracts/{contractId}/rent-split-rules`、`/merchant-withdraws`、`/staff-wallets`、`/growth`。

### 20.3 证据命名

```
output/testing/<runId>/
  mainline/A0-01-org-role.png
  mainline/A7-04-inbound-db.json
  mainline/B2-03-order-three-end.png
  mainline/D6-02-jiangyi-edge-result.json
  api/EP-0001.json
  mp-consumer/pages-index.png
  mp-merchant/pages-home.png
  mp-alipay/pages-index.png
```

### 20.4 关键文档索引

- [PROJECT_KNOWLEDGE.md](../PROJECT_KNOWLEDGE.md)：资金/库存/状态机口径
- [UAT_TEST_PLAN_V3.md](../uat/UAT_TEST_PLAN_V3.md)：历史轮次计划
- [coverage-table.md](../uat/coverage-table.md)：历史覆盖表
- [ci.yml](../../.github/workflows/ci.yml)：现有 CI 测试链
- [check-alipay-mp-wiring.mjs](../../scripts/check-alipay-mp-wiring.mjs)：支付宝接线门禁
- [check-alipay-mp-leak.mjs](../../scripts/check-alipay-mp-leak.mjs)：支付宝品牌泄漏门禁

---

## 21. 未纳入项（待办，不阻塞本版）

本版冻结后，新发现的场景/需求不再插入正文，统一登记在此，由负责人决定是否升到 v1.1。

| 编号 | 事项 | 来源 | 状态 | 处理建议 |
|------|------|------|------|----------|
| N-001 | B21 效期批次自动停售/报废未实现（只有 `expiryAlertJob` 预警） | 评审 | 已落地（2026-12-15，A 方案：自动停售既有 + 新增 `expiry-auto-writeoff` 默认停用自动报废过账 + `PULL_OFF_TASK_OVERDUE`/`EXPIRY_UNTRACKED_SKU` 告警；迁移 V575） | 待部署实测启用一轮后升 v1.1 纳入 B21 |
| N-002 | B23 券成本归属无字段/规则（`CouponDefinition` 无承担方） | 评审 | 已落地（2026-12-15，A 案：不加承担方字段、不改分账/月结；新增 `platform_coupon_cost_ledger` 平台券成本台账 V576，仅自营柜机用券订单入账 + 退款/改单同步 + 营销报表接口；历史单不回溯） | 待部署实测后关闭；详见 `NOT_INCLUDED_FIX_PLANS.md` N-002 |
| N-003 | 单笔退款挂账台账 | 评审 | 已落地（2026-12-15，A 方案：复用 `ops_exception`，新增 `REFUND_FAILED_MANUAL`） | 待部署实测后关闭；B19 断言按「单笔定位 `payment_operation` + 对账汇总 `payment_reconciliation`」不变 |
| N-004 | 对象存储凭证专项未进正文：预签名 GET / 临时上传凭证端点未覆盖三个通用 C1–C5 测不出的风险——**作用域**（`OssPresignController.presignGet` 只判 ref 可解析、不判归属）、**路径穿越**（`resolveRef`）、**预签名有效期**；涉及 `POST /internal/v1/jiangyi/oss/presign-get`、`POST /jiangyi/api/aliYunOss/getTempUploadToken`、`POST /jiangyi/api/aliYunOss/getTempToken` | 评审（第十轮，2026-12-16 复核确认） | 已补测试（2026-12-16 修订，§D7-04~D7-07） | 已补入 §D7-04~D7-07 并归属 W7 + W8：作用域越界/跨租户读取、路径穿越与 ref 解析边界、预签名 TTL/过期失效、无配置 fail-closed；前提已核对：`/jiangyi/api/aliYunOss/**` 不在 `GatewayWebConfig` 免鉴权排除列表，`/internal/**` 走 `internalApiAuthInterceptor`（非裸奔，故按专项测试登记而非放行阻塞） |

**变更规则**：本版为冻结基线。后续修订只允许修改既有条款并在变更记录留痕；新增章节或新增场景必须先进本表，再走 v1.1。

---

> 本计划的核心不是"列了多少条"，而是**每条都有执行人、有状态、有证据、有机器校验**。没有证据的条目只能记 BLOCKED，不能记 PASS。
