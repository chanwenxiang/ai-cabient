# AI Cabinet 上线阻塞清单（2026-12-30，收口上线模式）

> 基线：12-28 四端审查报告 `代码审查报告-四端最终审查-2026-12-28.md`（基线 `a90e9789`，82 条：高 0/中 36/低 46）。
> 核查口径：已提交代码以 GitHub `dev` 头 `81afe55d`（12-29 已部署测试服）逐文件读码取证；PC 工作树 `D:\ai-generated code\ai-cabinet` 只读核查在途状态。未读 `.env`/密钥，未改业务代码，未提交/推送/部署，未点提现单 #1 重试。
> 计数更正：报告 §7 的 P0 按组合计 5 组、逐条实为 **6 条**（1-1、1-2、W-1、W-2、M-3、A-3）；P1 按组合计约 11 组、逐条实为 **12 条**（6-1、W-4、5-1、3-1、2-1、4-2、W-3、M-1、M-5、A-1、A-4、8-1）。闸门共 **18 条**，P2/P3 backlog **64 条**，合计 82 条，与报告总数对齐。

## 0. 结论先行

**未达到上线候选。** 82 条中代码闸门本身基本闭环，但还有 3 类未闭环项挡上线：

| 类别 | 未闭环数 | 明细 |
|---|---|---|
| P0（6 条） | **0** | 6 条全部已修且已随 `81afe55d` 部署测试服 |
| P1（12 条） | **1** | A-1 支付宝新用户路径：代码 fail-closed 已在位，卡在部署环境证书是否已配（外部，见 §4 E-1）；其余 11 条已修已部署 |
| 新增 P1（分流进闸门） | **1** | N-1 商户提现备付 gate 不覆盖重试路径（12-29 验收实证：提现单 #1 ¥0.10 在台账 ¥0.00 时重试直达微信转账 403 NO_AUTH，未出款；修复前禁止再点重试）。与 5-1（线长）同族不同入口，按资金纪律同族对齐原则进闸门 |
| 流程闸门 | **1 批** | 12-30 在途大批（迁移 V663–V674、商户维修链、闭环补齐、104 项审查修复等）未提交、未部署；红项修复已落码但未在 PC 复跑（16:07 已下发 WorkBuddy 复跑指令，执行中）。在途批未过本地验证+CI+部署复验前，不得以它为上线版本；若以 `81afe55d` 为上线版本，须先确认在途批整体不带入 |
| 外部阻塞 | **10 项** | 见 §4，与代码闸门分开计数 |
| Backlog（P2/P3） | **64 条中 62 已修、2 未修** | 未修 2 条：2-4、M-19，均不挡上线（见 §3） |
| 建议不采纳待拍板 | **0** | 本轮无建议不采纳项；2-3 原「设计取舍」已实际落码修复，不再需要拍板 |

一句话：**P0 清零、P1 剩 A-1（外部证书）+ 新增 N-1（提现重试 gate）+ 在途批未验证未部署，外部阻塞 10 项未清，未达到上线候选。**

## 1. P0 闸门（6 条，全部已修已部署）

| 条目 | 状态 | 证据（dev `81afe55d` 已提交代码） |
|---|---|---|
| 1-1 退款/争议不下发 responsibilityParty | 已修 | `clients/admin-vue/src/utils/money-ui-contracts.ts` 新增 `REFUND_RESPONSIBILITY_OPTIONS`，`buildOrderRefundBody` 必填 `responsibilityParty` 并透传 |
| 1-2 单笔退款不传 reasonCode、强制不回库失效 | 已修 | 同文件 `REFUND_REASON_CODE_OPTIONS`（DAMAGED/EXPIRED/SPOILED/FOREIGN_OBJECT `neverRestore:true`），`buildOrderRefundBody` 以原因映射覆盖回库开关，与后端 `RefundInventoryPolicy` 同序 |
| W-1 补缴 ASYNC 腿未收款置 PAID | 已修（可达性已确认） | 可达条件：`OrderPaymentService.java:348-353` `shouldCompleteWeChatPayScore` 需真实支付分渠道就绪（`wechatRealChannelReady`）且会话有 OPEN 支付分单——真实环境可达，非误报。修复：`UnpaidOrderService.java:836-863` ASYNC 腿只发起完结、订单保持 PENDING，净实收覆盖应付才收口；`finalizeCollected:914-920` 自带实收证据断言 fail-closed |
| W-2 显式选渠道被支付分静默覆盖 | 已修 | `OrderPaymentService.java:225-233`（resolveChargePlan）与 `:308-314`（chargeOrderUnderLock）同序：显式选非 WECHAT 渠道不走支付分腿 |
| M-3 商户订单详情/录像绕过货柜范围 | 已修 | `MerchantFinanceService.java:861-871`：有快照验快照归属+`requireDeviceCabinetScopeOnly`，无快照回退 `requireDevicePack` |
| A-3 支付宝壳客服电话死绑定 | 已修（按用户口径关闭） | 用户已拍板「支付宝壳不用」：已提交 `clients/alipay-mp-shell/pages/about/about.axml:29-30` 死绑定与「点击拨打」假承诺已去除、号码仅展示，`orders.axml:51,61` 无 callService 绑定；`docs/ALIPAY_MINI_APP_LAUNCH.md:3-5` 壳弃用口径。PC 在途已整目录删除壳（`clients/` 下仅 admin-vue/consumer-mp/merchant-mp），删除随在途批提交 |

## 2. P1 闸门（12 条，11 已修、1 外部）+ 新增 N-1

| 条目 | 状态 | 证据 |
|---|---|---|
| 6-1 限领>1 领券锁在事务内可超发 | 已修 | `ConsumerMarketingService.java:333-352` 确定性 sourceRef 幂等、`:376-401` 锁释放延到事务提交后（unlockAfterTx） |
| W-4 领券无幂等连点多领 | 已修 | `clients/consumer-mp/src/pages/marketing/index.vue:316-354` claimIntentKey 持久化意图键 + `:348` 按活动上锁 |
| 5-1 线长提现绕过备付校验 | 已修 | `LineWithdrawService.java:506-535` executePayout 在 markPaying 前走 `platformFundService.gateLinePayout`，守卫未装配 fail-closed（`:513-520`） |
| 3-1 报损台账越权读全平台 | 已修 | `WriteOffClaimLedgerService.java:47-48,80-108,158-173` operatorId→pushdownDeviceIds，空集返回空页，汇总同口径 |
| 2-1 行内调价整行回写冲掉召回 | 已修 | `OpsCatalogAdminService.java:295-298` RECALL 商品整行回写改 ACTIVE 一律 409 fail-closed |
| 4-2 租赁账单作废后无法重出账 | 已修 | `DeviceRentalService.java:708-731` VOID 行 CAS 回 UNPAID 就地重算；`:776-805` generateAll 逐柜 REQUIRES_NEW+逐柜捕获，不再整批回滚 |
| W-3 支付成功只凭 2xx | 已修 | `clients/consumer-mp/src/composables/use-order-pay.ts:38-52,130-165` 按返回 status 分类，PAID/COMPLETED/DISPUTED 才报成功，PENDING 报已受理 |
| M-1 订单导出忽略 merchantId | 已修 | `MerchantPortalController.java:690-698` exportOrders 接 merchantId 并透传 `exportOrdersCsv`，与列表同范围 |
| M-5 多商户消息只看第一个 | 已修 | `MerchantNotificationController.java:41-85` 传 merchantId 只看该商户（校验绑定集）、不传聚合全部绑定商户 |
| A-1 支付宝新用户无可走路径 | **未闭环（外部）** | 代码侧：`AlipayOauthClient.java:35-47` 未配证书 fail-closed 503、配齐走小程序 app_id。结论：不是代码缺陷，是部署环境证书配置问题——证书是否已配无法在不读密钥的前提下核实，列外部阻塞 E-1，上线前须在部署环境实测新用户登录路径 |
| A-4 壳与真实端共用 appid | 已修（用户已拍板） | `docs/ALIPAY_MINI_APP_LAUNCH.md:51,129-132`：`2021007118617439` 归消费者真实端、壳弃用，真实端发布覆盖壳为预期，注入脚本 release 配异值 fail-closed。发布顺序问题随壳弃用消解 |
| 8-1 换绑手机号不要密码 | 已修 | `OpsRbacService.java:1274-1292` verifyActorCurrentPassword：缺失/哈希缺失/不匹配一律 400 fail-closed |
| **N-1（新增）商户提现备付 gate 不覆盖重试路径** | **未修，进闸门** | 12-29 验收实证（非静态推断）：提现单 #1 ¥0.10 重试时台账 ¥0.00 仍直达微信转账并返 403 NO_AUTH，未出款。5-1 只补了线长入口，商户重试入口同族漏 gate。修复前禁止再点 #1 重试；修法与 5-1 同构（重试入口 markPaying 前补 gate+fail-closed），须补二轮重试回归测试 |

## 3. P2/P3 Backlog（64 条：62 已修、2 未修，不挡上线）

状态均为已提交 dev `81afe55d` 读码取证；「已修」指代码已在已部署版本中，不代表本轮重跑了对应测试（见 §5）。

### 后台（17 条）

| 条目 | 状态 | 证据 |
|---|---|---|
| 1-3 取消购物中会话 rollback-only 500 | 已修 | `OpsSessionOrderQueryService.java:288-304` 不再 catch 内层事务降级，失败整体回滚、会话仍 SHOPPING 可重试，建单幂等 |
| 1-4 异常重试失败后同 key 假成功 | 已修 | `OpsExceptionController.java:192-202` alreadyProcessed 只认成功动作标记，尝试标记不算已处理 |
| 2-2 下架物理删库存行不验在柜量 | 已修 | `AdminDashboardService.java:583-598` quantity>0 或批次未清 409，条件删除 quantity=0 防并发 |
| 2-3 设备整行 save 覆盖心跳/锁机 | 已修 | `OpsDeviceAdminService.java:513-514,562-563` 指定列更新+行锁，不回写 online_status/sales_locked（原设计取舍已落码，不需拍板） |
| 2-4 识别映射页权限码不对齐 | **未修（backlog）** | `clients/admin-vue/src/config/menu.ts:177-182` 仍 `ops:device:list` 入场，SKU 下拉 `/ops/skus` 认 sku/replenishment/warehouse/procurement（`AdminDashboardController.java:537-538`）不含 device 码。结论：纯设备角色仍可能「能进不能选」；是否真实存在该生产角色未确认，不挡上线，上线后按生产角色配置决定补专用下拉或调整授权 |
| 3-2 仓库盘亏不进索赔台账 | 已修（用户口径已落地） | `WarehouseStocktakeService.java:56,381,451,481,511,524-527` 按用户拍板：直营线长承担/非自营商户承担，过账写 inventory_write_off 含责任方 |
| 3-3 打印页采购角色加载失败 | 已修 | `AdminDashboardController.java:537-538` `/ops/skus` OR 码补 `ops:procurement:list` |
| 4-1 租金分账生效期不可用 | 已修 | `SiteRentSplitService.java:117-119,147-159` 保存侧按生效边界分段校验每段子集=10000bps（提交 `eb2f3fe1` 租金分段） |
| 4-3 机器账单无分页 | 已修 | `OpsMachinePayeeBillController.java:40-47` PageResult 分页 |
| 4-4 商户治理 approve 缺省当驳回 | 已修 | `MerchantGovernanceController.java:46-57` 非显式 true/false 一律 400 |
| 5-2 费用台账无服务端分页 | 已修 | `MerchantFeeLedgerService.java:54-121` listPage 服务端分页 selectPage |
| 5-3 收款方列表 N+1+无分页 | 已修 | `SettlementPayeeService.java:80-113` listPage + 账户一次 IN 批量分组 |
| 5-4 收款方变更审计只记 status | 已修 | `SettlementPayeeService.java:209-218` 审计含 contactName/contactPhone（脱敏）before→after |
| 5-5 收款账户缺 ownerId NPE | 已修 | `OpsPayoutAccountController.java:60-98` @Valid + ownerType/ownerId 必填 400 |
| 5-6 资金池幂等重放重复审计 | 已修 | `OpsPlatformFundController.java:95,109` 首次 PLATFORM_FUND_*、回放 *_REPLAY 分开记 |
| 6-2 会员等级改码权益静默失效 | 已修 | `MemberLevelAdminService.java:115-126` 改码同事务迁移 member_level/benefit_level 引用，迁移器缺失 409 回滚 |
| 6-3 用户导出列序与页面不一致 | 已修 | `UserListView.vue:227` 导出表头抽常量 `USER_LIST_EXPORT_HEADERS` 与页面同源（提交 `d8a84883` 列头/导出抽常量） |
| 6-4 手机验证改挂审计无 before | 已修 | `CompetitiveGapService.java:1218` 行锁内读现值写 before，改挂 userId 留原挂靠 |
| 7-1 大屏营收毛额/趋势净额无标注 | 已修 | `BigScreenView.vue:51,416-421` 趋势标净额、KPI 标「今日营业额（毛额）·未扣退款」 |
| 7-2 趋势/渠道全量订单入 JVM | 已修 | `OpsAnalyticsQueryService.java:79-89,107-114` 按日/渠道 SQL 聚合 |
| 7-3 柜机营收报表 N+1+内存分页 | 已修 | `OpsDeviceAdminService.java:281-343` 分页下推 SQL，只预取本页关联数据 |
| 7-4 毛利日报按天循环查询 | 已修 | `FinanceReportService.java:121,171-188` dailyAggregates 三组批量聚合 |
| 7-5 销售报表内存假分页 | 已修 | `CompetitiveGapService.java:760-805` 真 SQL 分页 GROUP BY+LIMIT/OFFSET |
| 7-6 单柜 P&L 全量聚合内存分页 | 已修 | `CabinetMonthlyPnlService.java:75-95` 公式/排序/LIMIT 全下推 SQL |
| 7-7 客流统计无 until 上界 | 已修 | `FootfallAnalyticsService.java:92-107,130` 统一 [since, until) |
| 8-2 运营账号列表 N+1 | 已修 | `OpsRbacService.java:543-547,1360-1404` 整页关系批量预载 selectBatchIds |
| 8-3 审批定义热改无版本冻结 | 已修 | `ApprovalWorkflowService.java:70-82,294,759-763` 发起时全量快照 definition_snapshot_json，在途只读快照（提交 `eb2f3fe1` 审批定义快照） |

### 微信消费者（7 条，W-1~W-4 在闸门）

| 条目 | 状态 | 证据 |
|---|---|---|
| W-5 会员等级模板残留 `}}` | 已修 | `pages/member/index.vue:119-122` 模板已无字面 `}}` |
| W-6 read-all 只读最近 100 条 | 已修 | `NotificationService.java:576` 全量置已读与未读计数同口径 |
| W-7 免密收款授权无状态/解约入口 | 已修 | `pages/payout-authorization/authorization.vue:20-21,84-97` GET 状态对账+可解除，只认返回状态 |
| W-8 会话 403/订单 404 可探测 | 已修 | `SessionService.java:275,319-321,622` 他人会话统一 404 SESSION_NOT_FOUND |
| W-9 开门失败抛内部文案 | 已修 | `SessionService.java:205-220` 对外文案「开门指令下发失败，请稍后重试或联系客服」，无 device-service 字样 |
| W-10 全额退款确认金额取总额 | 已修 | `order-detail.vue:74,537-558,1428` 按 remainingGrossCents 剩余可退展示 |
| W-11 争议评价回退端点不存在 | 已修 | `utils/consumer-api.ts:1159-1160` 删回退只走主端点 |
| W-12 退出不清待确认充值单 | 已修 | `utils/consumer-api.ts:167-170,833-858` 退出/注销清 pending_recharge storage |
| W-13 角标口径不一致 | 已修 | 提交 `d8a84883` 消息页未读改服务端 totalUnread，与「我的」同源 |
| W-14 未读接口失败静默清红点 | 已修 | `utils/tab-badge.ts:8,74-83` 失败保留同账号上次计数，换号不串号 |

### 支付宝端（8 条，A-1/A-3/A-4 在闸门）

| 条目 | 状态 | 证据 |
|---|---|---|
| A-2 支付宝包渲染微信文案 | 已修 | `utils/bill-copy.ts:39-53` 支付宝端微信渠道中性表述+条件编译；`scripts/check-alipay-mp-leak.mjs:29-40` 门禁扩到字典驱动文案。注：12-30 在途批另有支付宝泄漏 11 处改条件编译（未提交），随在途批验证 |
| A-5 体验充值默认 WECHAT 渠道 | 已修 | `utils/recharge.ts:667-676` runMockRecharge 必传 channel；`mine.vue:1014` 按端传 ALIPAY/WECHAT |
| A-6 支付宝端重复充值入口/文案不符 | 已修 | `mine.vue:309-341` 支付宝充值入口与体验入口互斥（A6 注释） |
| A-7 退余额文案与实际到账渠道不符 | 已修 | `pages/recharge/recharge.vue:277-279,669-670` 文案改为按原充值渠道逐笔原路退回 |
| A-8 leak 门禁只扫 axml | 已修 | `scripts/check-alipay-mp-leak.mjs:29-46` 扩扫全部页面 json defaultTitle+源码字典文案 |
| A-9 免密已开通跨渠道误报 | 已修 | `mine.vue:668,820-822` passwordFreeReady 按本端渠道判定 |
| A-10 verify 页标题口径不一致 | 已修 | `pages.json:53-69` 支付宝端标题「支付宝免密暂未开通」与页内同口径 |
| A-11 生产校验不查支付宝配置 | 已修 | `ProductionStartupValidator.java:141-156,202-203` 支付宝配置不完整告警/校验，入口按 alipayAuthLive 隐藏 |

### 商户端（17 条，M-1/M-3/M-5 在闸门）

| 条目 | 状态 | 证据 |
|---|---|---|
| M-2 自助改价开关按任一商户放行 | 已修 | `MerchantSelfServiceGate.java:42` 起按目标柜机所属商户判定开关 |
| M-4 柜间对比批次判据读成 0 | 已修 | `MerchantAnalyticsService.java:321-342` 按 SKU 级 lotLedgerSkuIds 判据 |
| M-6 补货/备货备注被服务端丢弃 | 已修 | `MerchantReplenishmentService.java:707-709,745` notes=标记+商户备注落库；`MerchantPrepOrderService.java:493` 备货备注带入任务 |
| M-7 采购写操作只挂只读权限码 | 已修（结论：漏挂，已对齐） | `MerchantPortalController.java:487-496` 新建/收货改 `merchant:replenishment:request`，读接口仍 view |
| M-8 温控可经设备设置下发 | 已修 | `MerchantDevicePortalService.java:510-554` targetTempC 入口忽略不落库、响应明示 |
| M-9 将邑绑定判定不验柜机归属 | 已修 | `MerchantDevicePortalService.java:170-171,270-271` 先 requireDevicePack 再判将邑 |
| M-10 无范围月账单假 0 | 已修 | `MerchantFinanceService.java:444-457` 无 BIZ 范围 fail-closed 403 |
| M-11 非法日期 500 | 已修 | `MerchantFinanceService.java:379-380,406,611,680` 日期/月份先验一律 400 |
| M-12 非法月份静默回落 | 已修 | `MerchantFinanceService.java:323,439-444` 月份先验 400，不被空结果吞掉 |
| M-13 商户消息已读全商户共享 | 已修 | `NotificationService.java:588,631-637` 已读按人判定 merchant_notification_read（提交 `eb2f3fe1` 商户已读） |
| M-14 实名号段死循环 | 已修（结论：触发条件真实存在，已消除） | `pages/realname/realname.vue:11-14,70-92` 不再按 userId≥1亿隐藏表单，按 verified 状态渲染 |
| M-15 邀请成员绑定全部商户 | 已修（结论：与按店授权预期不符，已收窄） | `MerchantTeamAdminService.java:311-318` 传 merchantId 校验归属只绑该商户 |
| M-16 停用/启用权限不对称 | 已修 | `MerchantTeamAdminService.java:217,243-244` 启用与停用同 `merchant:users:disable` |
| M-17 分账列表逐行查柜名 | 已修 | `MerchantFinanceService.java:922-943` selectBatchIds 批量回填 |
| M-18 补货计数只统计首屏 100 条 | 已修 | `useReplenishmentList.ts:80-81` 计数为下限、页头 N+ 呈现不冒充总数 |
| M-19 备货单页头注释旧模型 | **未修（backlog）** | `pages/prep-list/prep-list.vue:32` 注释仍写「确认量可下调」旧模型，与实现不符。纯注释，不挡上线 |
| M-20 批量生成 submitting 卡死 | 已修 | `pages/prep-generate/prep-generate.vue:399-412` 双跳转失败复位 submitting |
| M-21 备货全量替换并发互删 | 已修（结论：缺陷，已加保护） | `MerchantPrepOrderService.java:379` 起全量替换并发保护（版本/冲突校验） |
| M-22 complete-and-adjust 下线返 403 | 已修 | `MerchantWarehouseStocktakeController.java:136-149` 端点已恢复为完成并过账正式入口（request 权限+审计），不再是下线 403 |

Backlog 小计：后台 27 条（25 已修/2 未修中的 2-4）+ 微信 10 + 支付宝 8 + 商户 19（18 已修/M-19 未修）= **64 条，62 已修、2 未修**。与 §1+§2 闸门 18 条合计 82 条。

## 4. 外部阻塞区（10 项，不混进代码闸门计数）

| # | 阻塞 | 现状与下一步 |
|---|---|---|
| E-1 | 支付宝真实链路/证书（A-1） | 代码 fail-closed 已在位；部署环境证书是否配齐、新用户登录路径是否通，未实测。上线前在部署环境实测支付宝新用户建档+登录 |
| E-2 | 支付分/免密资质 | 微信支付分真实环境、支付宝免密（芝麻先享）资质未确认；W-1 代码已 fail-closed，但真实扣款回调链未在真实渠道验证 |
| E-3 | 真实进件 | 系统内登记已通，真实渠道进件未接（待办 `真实进件与真实分账待办-2026-12-28.md`） |
| E-4 | 真实分账 | 注册/台账已通，真实渠道分账未接；平台抽成现按 0 配置 |
| E-5 | 告警电话网关/值班表 | 升级开关仍关、双人复核阻断已验、飞书测试已送达；电话网关/值班表/超管兜底未接 |
| E-6 | 高德 key | 服务端 key 缺失/无效，地图相关功能上线前须配齐并实测 |
| E-7 | 小程序审核 | 微信消费者/商户、支付宝消费者三端提审与审核结果未完成（壳已弃用，不提审壳） |
| E-8 | 真机扫码开门/登录/支付 | 三端均无真机验收（模拟器已过不算）；须真机扫码开门→取货→结算→支付全链 |
| E-9 | 支付宝隐私同意真机 | 模拟器中隐私同意弹窗未消退，真机复核未做 |
| E-10 | 支付宝对账链路 | 手动重跑两次仍 500，审计错误 `failed to unzip alipay bill`，需服务器日志定位下载状态/内容；自动对账大概率仍失败。属渠道对接问题，与代码闸门分开，但上线后资金对账不可用须知情 |

另有上线前数据/配置纠正项（非阻塞计数，须在上线清单执行）：支付宝资金池测试台账 ID2 ¥0.00 非真实数据、深圳仓非自营+测试商户配置复核真实归属、资金池余额与渠道现实差 35 天未同步、测试服 Flyway V660–V662 历史表行缺直接证据。

## 5. 验证证据与未完成项

**本轮实跑/实查：**
- 读 AGENTS.md、docs/PROJECT_KNOWLEDGE.md §0–§4/§7/§10（无独立 §9 标题）、`.cursor/rules/money-state-change-discipline.mdc` 与 `pre-push-ci-green.mdc`。
- GitHub dev 头核实 `81afe55d`，与任务背景一致；82 条逐条读已提交代码取证（文件:行见上表），修复批次提交 `eb2f3fe1`（82 条主批）、`798d9c45`、`d8a84883` 等。
- PC 只读核查：`clients/` 已无 alipay-mp-shell（在途删除）；迁移最大 V674（`V674__repair_fault_idempotency_index_subject_not_null.sql`，12-30 07:45Z 落盘）；本清单写入前 docs/ 无 GO_LIVE_BLOCKERS 文件。

**没跑的（不冒充已验）：**
- 本轮未在 PC 跑任何测试/门禁/构建（与 16:07 WorkBuddy 复跑指令不冲突，只读核查）。上一轮本地验证（后端单测 1079 跑 1036 过 43 失败、三端静态红、audit-gates 271 中 21 红、支付宝泄漏 7 处）及随后红项落码修复，均未在本轮复跑确认，以 WorkBuddy 复跑回执为准。
- 82 条「已修」为代码在位证据，未逐条重跑对应单测；12-29 部署后验收 28 项 20 通过/6 部分/2 失败的残留（含 N-1、E-10）仍有效。
- 真机、真实渠道、部署环境证书均未验（E-1/E-2/E-8/E-9）。

**未完成项（剩什么/卡在谁/下一步）：**
1. N-1 商户提现重试 gate——卡代码修复+回归测试；下一步落码（与 5-1 同构）后随在途批验证部署，期间禁止点提现单 #1 重试。
2. 在途批（V663–V674 等）——卡 WorkBuddy 复跑回执（后端单测/三端静态/audit-gates/支付宝泄漏）；全绿后提交→CI 绿→部署→测试服复验，再谈上线版本。若决定以 `81afe55d` 上线，须明确在途批整体不带入并冻结。
3. A-1/E-1 支付宝证书——卡部署环境配置与实测，须用户/运维在部署环境确认（不读密钥内容，只验新用户路径通断）。
4. 外部 10 项——分别卡渠道资质（E-2/E-3/E-4）、运维配置（E-5/E-6）、平台审核（E-7）、真机（E-8/E-9）、对账日志定位（E-10）。
5. Backlog 未修 2 条（2-4、M-19）——上线后处理，不挡上线。

**提交/部署状态：** 本清单为新增文档，未提交、未推送、未部署；业务代码零改动。已部署版本仍为 dev `81afe55d`（12-29）。
