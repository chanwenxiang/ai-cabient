# AI Cabinet 四端 UI / 布局审查（2026-12-04）

## 任务要求

### 用户原始 QUERY
> 接下来我希望 你可以 验证 页面ui，我们有四端，我感觉三个小程序的 页面布局和ui有很大的问题，后台感觉还行，你能审查吗，这个可以新开一个文档进行记录，这个毕竟也不是功能缺陷 ，使用 小程序开发工具进行截图

### 明确调整
- 15:2x 用户「你需要什么可以问我」→ 允许在阻塞点提问，不自行替换取证方式。
- 15:43 用户「你先一个一个来，先查微信的消费者小程序，全量逐页，测试环境，账号」+ 附后台用户列表截图 → **本轮只做 `consumer-mp`，全量逐页，连测试环境**；其余两端后续单独做。
- 15:47 用户纠正产物目录：「`clients/consumer-mp/dist/build/mp-weixin` 应该是这个目录」→ 先前的 `dist/dev` 产物作废。
- 15:47 用户说明登录：「消费者需要扫柜码才能登入，但是最近加了『我的』按钮可以进入，在右上」+「你已经进入了，继续你的就行」→ 授权继续，并说明右上有入口。
- 15:5x 用户：「还有有的页面内容需要下滑，得记下滑再次截图」→ **长页必须滚到底补截一张**。
- 15:5x 用户：「你一直在截同一张图」→ 指出首轮 48 张全为同一页，已全部作废。
- 15:06（本轮）用户：「支付宝的小程序和微信的消费者是同一样的代码，就是去掉了微信特有的和加上了支付宝特有的，你可以看看代码」→ 支付宝端改为**代码同源对照**，不以逐页截图为主取证。
- 15:58 用户「按照你的推荐」→ 执行建议①：**只补 4 张平台外壳实测**（`index` 首屏 + `help` / `policy/detail` / `order-detail` 滚到底），其余问题标注「样式同源、结论复用」。
- 19:43 用户附截图纠正：「在右侧呀，正常显示」→ Lite 窗口**完整可见**（贴屏右侧，手机框与底部「页面路径 `pages/index/index`」「基础库 2.10.15」都在），我先前「窗口锁 491×926、tabBar 被裁」的判断**作废**（`GetWindowRect` 拿到的是错误矩形，不能当真实窗口边界）；子任务改用 **屏幕区域截图 + 鼠标/键盘注入**，靠底部「页面路径」输入框直接换页，不再依赖 tabBar。
- 19:38 用户「是支付宝工具有问题，你用 lite 模式，我打开，你直接用」→ ② 不再走 `dumate-computer-use`（3/3 次 APIError），改为**在用户已打开的 Lite 模式实例上直接操作**；用户负责把工具切到 Lite 模式，我不再自行拉起/重启 IDE。
- 16:03 用户「这个是之前容器关掉了，再试试，我启动了」「你先帮我启动容器吧」→ 先拉起**本地容器栈**（`docker-up.ps1 -NoBuild`，`IMAGE_TAG=local`），再续接 4 张截图。实测：**13 个容器 Up**（trade-service / device-service / postgres / redis / xxl-job-mysql healthy，trade-lb health starting），端口已发布——gateway `127.0.0.1:80`、trade-service `127.0.0.1:18080`，`curl localhost:18080/actuator/health` 与 `curl localhost/admin/index.html` 均 **200**；prometheus/grafana 按脚本设计保持停止。**首次拉起后 8 分钟整栈集体退出**（exit 0/143/137，engine 停过），已重启并复核。

### 需求清单
- **r1（must / content_quality）**：审查四端页面 UI 与布局。
- **r2（must / content_quality）**：重点三小程序，`admin-vue` 抽查即可。
- **r3（must / delivery）**：用小程序开发工具截图取证，不做纯代码推断。
- **r4（must / delivery）**：新开独立文档（本文件，与 `docs/CODE_REVIEW_2026-12.md` 分开）。
- **r5（ideal）**：问题定位到文件/组件/样式类并给改法。
- **r6（must）**：先做微信消费者端 `consumer-mp`，全量逐页，测试环境。
- **r7（must）**：长页下滑补截（首屏 + 滚到底各一张）。

## 环境理解

- 四端：`clients/admin-vue`（Vue3 + Element Plus）、`clients/consumer-mp`、`clients/merchant-mp`（均 uni-app）、`clients/alipay-mp-shell`（支付宝原生，无 package.json）。
- 正确产物：`clients/consumer-mp/dist/build/mp-weixin`（主包 6 页 + 15 分包 = **24 页**；`dist/dev` 已作废）。
- 产物内 API base 已是测试环境 `https://cabinet.easygovm.com`。
- 开发者工具：`D:\devTools\微信web开发者工具\cli.bat`（另有 3.10.15 版在 `D:\devTools\微信开发者工具\`）；用户已登录、服务端口已开。
- 壳工程：`C:\Users\cwx\AppData\Local\Temp\mp-shell-consumer-build`（复制 build 产物 + 最小 `project.config.json`，appid `wx6dacefb3671de630`）。
- 设备参数（automator `systemInfo`）：iPhone 12/13 (Pro) / 390×762 / DPR 3 / SDK 3.18.1。
- **登录态方案（已跑通）**：测试环境 `profile=prod`、`NOTIFY_SMS_ENABLED=false`、验证码存 Redis 不可读 → 走 `/auth/wx-login`：`callWxMethod('login')` 取 code → `POST https://cabinet.easygovm.com/api/v2/auth/wx-login {"code":...}` 得 token（`userId=1`，`expiresInSeconds=1800`）→ `setStorageSync` 写 `consumer_token` / `consumer_user_id` / `consumer_token_expires`。

## 规划及进度

### 当前计划
- [x] 确认四端范围、工具与截图执行方式
- [x] 跑通自动化链路：`cli auto --project <壳> --auto-port 9421` + `miniprogram-automator.connect('ws://127.0.0.1:9421')`
- [x] 解决登录态（wx-login + storage 注入），已验证「我的订单」页显示真实数据
- [x] 全量 24 页截图 —— **交付证据改为 `ui-shots3`（24 页 × 2 = 48 张）**，旧的 `ui-shots` 作废（下条）。
- [x] 截图完整性审计（用户质疑「有重复的和没截完的」→ 已逐页核账，结论见「关键证据」）
- [x] 逐页 UI 审查（适配/安全区、间距栅格、信息密度层级、组件交互、色彩一致性）：已深读 20 页（含本轮补读 coupons / feedback / dispute / points-redeem / order-detail / result）
- [x] `admin-vue` 抽查（静态量化对照，结果入报告第八章）
- [x] `merchant-mp` 逐页审查：**38 页 × 首屏/到底 = 76 张**（首轮 278×599 作废，放大后重跑 527×1137），结果入报告第九章
- [x] **支付宝端审查（已完成，结论入报告第十章）**（用户已定：审 `mp-alipay` 消费者版，**共 **22 页**（主包 6 + 分包 16；微信版是 24 页，支付宝版少了 `payout-authorization` 两页）**）——配置问题已定位 4 条，截图工具链**受阻**（见下）；**15:06 用户改判两端同源，已转代码对照并完成差异量化（见关键证据）**
- [x] 汇总为 UI 审查报告并交付 → **`docs/UI_REVIEW_2026-12.html`**（**10 章、49,064 字节**，2026-12-05 19:3x 末版计数：table 20/20、tr 133/133、td 343/343、th 56/56、h2 10/10、h3 26/26、div 19/19、blockquote 6/6、code 291/291、main 1/1 全平衡；第十章为支付宝端：同源差异 + 3 张平台外壳实测；第七章为未取证清单与四处处置）
- [x] **UI 审查收口（2026-12-05 20:4x，21:0x 因新 P1 顺延）**：MA-501 已随 `e6e71e93` 修复并提交；误输入导致 `mp-alipay/pages/index/index.js` 被覆盖为裸路由串的事故，已用 `npm run build:mp-alipay` 重建恢复（22 页产物 0 缺陷，详见工具节）。**20:49 用户补报支付宝端「返回重叠 + 一层黑色」→ 新增 P1（双返回键叠加）已定位并修复**（见未解决项），故收口条件改为「该 P1 重烤产物 + 用户肉眼复认后收口」；**21:03 用户复认「可以了」，四端 UI 审查正式收口**（md/html 已在结论先行章补入收口状态）。收口时另办两件：① 盘点单 `PD20261205-001` 已于 21:1x 作废（`CANCELLED`）；② 双返回键那处改动**按用户 21:06 指示暂不提交**，留在工作区（`app-nav-bar.vue`），不领号。
- [x] **四端 UI 审查正式收口**（21:03 用户复认后）→ 21:15 用户要求「导出最终验收报告」，已产出独立签核件 `docs/UI_ACCEPTANCE_2026-12.html`（报告编号 UI-ACC-2026-12，8 节：验收判定 / 范围与取证口径 / 缺陷分级与状态 / 修复与验证记录 / 遗留项与验收条件 / 证据索引 / 签署）；17,232 字节、标签全平衡、A4 打印 CSS 就位；数值均与正文一致（页数、141 个 .vue / 2.54 M 字符、25 种 px、94.6% 硬编码、`e6e71e93`、61,461 字节）。

### 未解决项与下一步
- [x] **真实业务态补截（用户 17:42 要求）**：从 API 取真实单号后带参重进，拿到 4 页真实态（`ui-shots4`）：`E1 order-detail PAID`、`E2 order-detail REFUNDED`、`E3 dispute OPEN`、`E4 dispute RESOLVED`。
- [x] **空态页真实态取证已完成**：不再有“只审到空态”的页（`result` 仍无真实态，需支付完成后跳转，见未解决项）
- [x] **④ 盘点明细已取证（2026-12-05 19:33，用户授权建单）**：用测试商户号 `13900008888` 调 `POST /api/v2/merchant/warehouse/stocktakes` 建单 **`PD20261205-001`**（`stocktakeId=3`，深圳仓 `114954265543`，mode OPEN，DRAFT，notes 标注「UI审查取证用单，取证后作废」）；随后 `cli auto --project mp-shell-merchant-build --auto-port 9422` + automator 注入 `merchant_token`，`reLaunch` 仓库盘点页，截图 `ui-shots6/wh-stocktake_1list.png` 与明细 `wh-stocktake_2detail.png`（点 `.st-card` 才打开详情，点内部文本 view 不冒泡）。**明细实测 0 行**、「该仓暂无货批次，无需盘点」、进度「已录入 0/0」⇒ 差异/调整态需真实货批次才能构造，远端深圳仓无库存账本，属数据条件缺口而非页面缺陷。**另记两条待确认线索**：① `0/0` 进度条语义（分母 0 仍画进度）；② 页面写「无需盘点」却仍给「完成并过账」主按钮。**2026-12-05 21:1x 已按用户指示作废**：走远端商户接口 `POST /api/v2/merchant/warehouse/stocktakes/3/cancel` → `status=CANCELLED`（详情回读 `PD20261205-001 / CANCELLED` 与列表复核 `[(3,CANCELLED),(2,CANCELLED)]` 一致）。**踩坑记录**：该单在**远端** `cabinet.easygovm.com`，本地 docker 库里根本没有（本地只有演示单 `PD20261028-001`，`stocktake_id=5`）——先按本地库/本地接口查会误判「单不存在」，且本地与远端账号库也不是一套（同一手机号本地报「密码错误」）；另列表返回的是 `items` 字段且 **`page` 从 0 开始**，传 `page=1` 会翻到空页。
- [x] **未取证四处的处置已定（2026-12-05 19:1x）**：① `result` 真实态 **关闭** → 改代码级取证：该页仅 loading / error / recognizing / order / 空态 5 个分支，字段全部来自同一订单读模型（`totalAmountCents`、`lines`、会员/活动/券抵扣、扣款前后余额、`paidAt`/`refundedAt`），与已用真实 PAID/REFUNDED 单验证过的 `order-detail` 同源，截图增量≈0；页面独有逻辑是「账单生成中」轮询刷新，属柜机结算链路；② 支付宝端 `orderdetail_bottom` **改目标**为「白名单已生效的回归证据」（白名单 2026-12-05 已配）；③ `jiangyi-capture` 第 6–8 拍摄位 **移交**真机验收清单；④ `warehouse-stocktake` 盘点明细 **待授权**造一张盘点单后取证。
- [x] **MA-501 已修复并提交**：`e6e71e93 MA-501: 公告详情 404 不再给死路重试——shared-uni notFound 分型一处修两端`（消费端 `detail.vue` 19 行 / 商户端 35 行 + `announcements.ts` 分型 + 75 行用例）；台账 423 条、`check:ledger-evidence` 262 文档全可解析、`check:audit-report-registered` OK。
- [x] **本轮收口（2026-12-05 20:4x）**：剩余 3 项（② 白名单回归、③ 拍摄位、④ 盘点差异态）均卡在外部条件——体验版 / 真机摄像头 / 远端货批次，不由我推进。
- [x] **新增 P1 已修：支付宝端双返回键叠加（2026-12-05 20:49 用户报「返回重叠了，有一层黑色的」）**：现象为**多页**顶部出现两个 ‹ —— 白色为支付宝原生键、深色为 `app-nav-bar` 自绘键，斜向错位约 2–3px。
  - **根因（平台规则 + 我方叠加）**：支付宝原生标题栏「返回」按钮**始终展示且不支持隐藏**（官方《导航栏使用须知》按钮表：返回 = 展示规则「始终展示」/ 去除或隐藏「不支持」，仅「返回首页」可用 `my.hideBackHome()`）；我方 `page.json` 用 `transparentTitle: always` + `titlePenetrate: YES`，原生栏只是透明但仍存在，`app-nav-bar` 又自绘一枚 ⇒ 必然叠两个。**深色那层就是自绘的** `.app-nav-arrow{color:#0f172a}`。
  - **判据（像素级，同页放大 5 倍）**：微信端仅 1 个深色箭头（`ui-shots3/02_pages_orders_orders_1top.png`）；支付宝端 2 个（`evidence/RUI02-zoom-alipay-5x.png`，整屏 `RUI02-alipay-orders-double-back.png` / `RUI02-alipay-balance-double-back.png`）。用户附图另证 `我的订单`（tab 页）也带原生键，属平台行为、不可去除。
  - **修法**：`packages/shared-uni/src/components/app-nav-bar.vue` 增 `nativeBack`（`#ifdef MP-ALIPAY` 置 true），模板改 `v-if="!hideBack && !nativeBack"` —— 支付宝只留原生键，仍渲染空 `.app-nav-back` 占位维持标题居中；微信链路不变（继续自绘）。
  - **复验**：重烤 `build:mp-alipay` 后组件 axml 条件走 `nativeBack` 分支、js 末值 `nativeBack=true`；`check:alipay-mp-wiring`（19 断言）、`check:alipay-mp-leak`（4 负向 + 基线绿 + 主入口严格档）、`check:shared-uni-asset-consistency`（16 对）、`vue-tsc --noEmit` 全绿。**当时未提交**；2026-12-06 已被其他 AI（ZCode）的修复批 `6ac35a98` 带走入库，登记为 **MA-505（P2/fixed）** —— 本节「未提交」以台账为准作废。

- [x] **2026-12-06 14:0x 核对其他 AI（ZCode）修复批**：隔夜新增 `6ac35a98 fix(ui): 四端 UI 审查修复批——MA-502～510 + 防回潮门禁`，台账另增 `MA-511`（P3/**open**，待产品拍板）、`MA-512`（P3/**open**，需后端按行退款预估接口）。**逐条代码级核验**：MA-502（`.app-nav-holder` + `position: fixed` + `z-index:20`，两端 **55 页**共用，5 个穿透页均在用）/ MA-503（`.total-amount`、`.total-row.pay .total-amount`、`result .amount` 均改 `--text-primary`）/ MA-504（退款按钮 `variant="danger-outline"` + `money-ui-contracts` 确认文案）/ MA-505（`nativeBack`）/ MA-506（`error-state` 落点 **31 处**）/ MA-507（`overdue` class + `reviewStepOverdue`）/ MA-508（标签右缘渐隐 + `pointer-events:none`）/ MA-509（利润额 `--color-neg`、合计与结算主数字 `--text-primary`）/ MA-510（开发者口径文案已消失）——**9 条声明均有代码落点，成立**；MA-501 已于 `e6e71e93` 入库。**未修 / 未全收**：MA-511 的 7 小项（`--space-*` 实测 **0 处**，确未落地，另立项 `UI_STYLE_UNIFICATION_PLAN.md`；orders 到底留白与 19 位单号可读性；merchant messages 日报未按日聚合；business 问号图标无 hover；splits 空态与 mine 头像/红点；balance/recharge 大号余额仍品牌色；登录页微信绿已拍板不改）、MA-512 1 项；**空态形态未全收**（错误态已由 506 收口，但仍有 **27 处**自写空态样式 vs 24 页用 `empty-state`）。另台账记 **3 条反证不成立**（订单详情贴底 / 商户「我的」被 tabBar 压 / 柜机详情 ☆ 无文案），与我原报告结论冲突处以台账为准。
- [x] **2026-12-06 14:50 用户澄清：问的是「代码清单」而非 UI 清单** → 定位到 `docs/CODE_REVIEW_2026-12-CHECKLIST.md`（210 为报告轮次累加计数，**去重后 157 条**：fixed 131 / touched 5 / notAdopted 21 / open 0，与逐行点数一致，最后更新 12-06 14:02 提交 `bf5fd691`）。今早 `68fff90e` 时 open 还为 4，经 `b83a75a9`（§04#1/#2）与 `bf5fd691`（P2-14 及 #3/#10/#11/#30 销号）两批归零。**touched 5 条复核**：#79/#84 处置列已自证前提不成立；#83（仓库域无范围下推）经读码也不成立（`OpsWarehouseAdminService` 已有 `requireWarehouseInScope` / `requireWarehouseRead` / `requireOutboundInScope`）。其中 **#76 实为状态漂移（已修未销号）**：`WarehouseBinService.java:53` 明写「审计 2026-12 §11 P2 #1：移库补写库存流水（净和为 0，只留痕不动账）」，211-214 行注释记下了成因与 refId 互指的语义边界 → 应销号改 fixed。#77 见 MA-106 修复痕迹（未知/不属于本单的 lineId 改 fail-closed，`lossQty`/`lossReason` 落行），但「是否进报损台账/货值」未定性 → **真正待定性仅 #77 1 条**；#79/#84 处置列已自证前提（部分）不成立，#83 经读码证伪 → 这 4 条属「报告前提不成立」，不是未修。
- [x] **2026-12-06 15:0x 复核修复「对不对」+ 回归排查**：结论——MA-502～510 逐条判定**实现正确**：502 顶栏 `fixed`（**支付宝产物 acss 内也是 `position:fixed`**）+ holder 高 = `nav.total`，且 `status-bar.ts` 有 `NAV_MIN_HEIGHT_PX=76` 保底 → 与顶栏 `min-height:76px` 同源，不存在「holder 比顶栏矮→正文被压」；H5 `display:contents` 保文档流；全仓唯一 `position:sticky`（merchant `devices` 筛选栏）偏移取 `readNavMetrics().total` 同源。503/509：合计/实付/商品行 `--text-primary`、**退款额 `--color-pos`**（order-detail:1326）、商户利润额 `--color-neg`。504：`danger-outline` + 确认文案写金额与「原路退回」，按行分支明确不写金额并指向 MA-512。505：`nativeBack` 条件编译在支付宝产物中生效。后端 P0-1（`AuthService:168` 运营账号强制走管理端入口）/ P0-2（`WRITE_PROTECTED_TABLES` 已收 `wallet_account` 等，注释自证上一版漏的那张）均成立。
- [x] **客观验证全绿**：`build:mp-weixin`（scoped hash 成对 + release bundle 无回环基址）、`build:mp-alipay`（编译 + appid 注入）、consumer-mp `vitest` **244/244**（34 文件，含本批新增 `money-ui-contracts` 122 行）、`check:ui-review-202612-contracts`（74 判据）、`check:ui-barehex-ratchet`（mp hex6 205→200 显式调整，与提交说明一致）、`check:shared-uni-asset-consistency`、`check:alipay-mp-wiring`、`check:alipay-mp-leak`。
- [ ] **唯一待实测风险（本批引入）**：`enablePullDownRefresh` 共 8 处（consumer 6 / merchant 2）与 `fixed` 顶栏共存——下拉时页面下移、顶栏钉住，可能在顶栏下缘露出背景断层；需微信端下拉一次看接缝。另 `cabinet_order` 一条**经核实不成立（我前一轮判断错误，2026-12-06 22:5x 更正）**：整表确实仍放行（`AdminDataManageTablePolicyTest.cabinetOrder_isNotWriteProtected_pendingSignature` 钉住「待签字」状态），但**金额列早已列级写保护**——`AdminDataManageService.WRITE_PROTECTED_COLUMNS` 收 `cabinet_order` 的 10 列（`total_amount_cents`/`paid_amount_cents`/`refunded_cents`/`gross_amount_cents`/`original_amount_cents`/三个 `*_discount_cents`/`balance_before_cents`/`balance_after_cents`），写路径 `requireColumnsWritable` 命中即抛 403 并点名列（「金额/资金列不开放通用写通道…可读不可改；请走对应业务接口或审批流程」），`AdminDataManageWritePolicyTest:162` 钉住这 10 列。⇒ **通用通道改不了订单金额，本条无需修、无需签字**；我上一轮只读到「刻意不在整表清单」的注释、未读到列级清单与拦截实现，结论作废。
- [x] **2026-12-06 23:00 下拉刷新接缝实测（结论：工具无法复现手势，机制上不成立）**：壳工程先同步最新 `dist/build/mp-weixin`（22:52 构建，`pages/orders/orders.js` 11265B、app.json 6 页/tabBar 3）再 `cli auto --auto-port 9421`（`autoPort:9421` 就绪）。① `callWxMethod('startPullDownRefresh')` 调用成功，但 150/400/800ms 三帧与基线**字节完全一致**（167642），1500ms 仅时间戳变化（167534）⇒ API 触发不产生页面位移；② 改 `page.scrollTop(1200/4000)` 与 `mp.pageScrollTo(1500/99999)` 均不驱动 uni-app 编译页（`scrollTop` 回读恒为 0，13/14 两图字节一致 167272）⇒ **automator 无 touch 手势能力、滚动 API 对 uni 页面无效**，该风险无法用自动化取证，按「同一失败点只修 1 次」停手。机制判断（未实测、待一次肉眼确认）：微信下拉刷新是 webview 视口整体下移，`position:fixed` 随视口一起位移，不会出现「顶栏钉住、内容下移」的断层；叠加 holder 与顶栏同高同源，正常滚动亦不穿透 ⇒ **该风险降级为「机制上不成立，仅需模拟器鼠标下拉一次目视（可选）」**。证据留存 `%TEMP%/ui-shots-pull/`（01-orders-top / 02-pull-150/400/800/1500ms / 13-scroll-1500 / 14-scroll-bottom）。
- [x] **2026-12-06 23:09 用户实测复现：白色接缝确实存在，我 23:00 的「机制上不成立」判断作废**（fixed 顶栏不随下拉位移，其下露出页面级底色）。截图呈现为**白细带 + 绿色大块两段**断裂。**根因定位**：产物 `app.json` 的 window 里 `backgroundColorTop` 原本就是 `#0d9488`（绿），但 consumer `src/pages.json` 的 **orders 页把它覆盖成 `#ffffff`**（全站唯一一处白覆盖）；merchant 端更广——`globalStyle.backgroundColorTop` 直接写死 `#ffffff`，**24 个下拉页全部会露白**。白带下方那块绿 = 页面根背景，故呈白/绿两段。**修法（已改源码，不动各页内容底色）**：consumer orders 的 `backgroundColorTop` → `#0d9488`；merchant `globalStyle.backgroundColorTop` → `#0d9488`（各页 `backgroundColor` 白/浅灰保留）。修后需重建两端产物并同步到壳工程，由用户在模拟器下拉复验。
- [x] **2026-12-06 23:18 用户复验通过（回复「可以了」）——下拉白带修好；两轮缺陷至此清零**。数据复核：代码清单 157 唯一（210 累加）⇒ `fixed 133 / notAdopted 22 / touched 2`（#79、#84 均前提不成立），**open 0**；UI 台账 `MA-501～512` **全 fixed**（含 `MA-511` 七小项定性、`MA-512` 后端预估端点）。产物侧实测确认：consumer `pages/orders/orders.json` 与 merchant `app.json` window 的 `backgroundColorTop` 均为 `#0d9488`。**唯一待办**：本轮两处 `pages.json` 改动仍在工作区未提交（`git status` 两个 M），提交与否待用户指示。notAdopted 21 条中**缺陷类不采纳仅 5 条**（§04#9、§05#25/#26/#38/#40），其余 16 条为表扬项 7 / 解析伪条目 2 / 方法论与正面结论 5 / 已核实撤销 1 + urlCheck 已由注入脚本接管 1。
- [x] **2026-12-06 19:0x UI 缺陷清单逐条收口**（唯一台账 `docs/module-audit/ISSUES.md` §四端 UI 审查修复批）：MA-501～512 **全部 fixed**；MA-511 的 7 小项中 ②订单页留白/单号、③消息按日聚合/订单卡密度、④问号按下反馈、⑥余额页大号余额中性色 **采纳并落地**（`342b9f8a`），⑤分账空态/头像/红点 **不采纳**（核实不成立），⑦登录页微信绿 **有意不同**（令牌拍板维持），① 间距栅格两端已落地：mp 983 处迁 `--gap-*`、admin 856 处迁 `--space-*`，裸阶值两端归零，`check:ui-spacing-ratchet` 基线 0/0 钉住 ⇒ MA-511 七小项全部定性，整条销号 fixed。空态迁移已完成 19 处；页面级残留少量（余额流水、两端公众号绑定）未并入本批。防回潮 `check-ui-review-202612-contracts` 负向夹具随两批扩到 82 条。
- [x] **CI 红因与修法（2026-12-06 19:0x）**：`502da592` 的 `mini-programs` job 卡在 `Audit regression gates`——`check-admin-artifact-pairing` 认为 MA-512 改的 3 个 `packages/**/src` 文件会进 admin 包却没提交产物。本地已用 `ADMIN_PAIR_PROVE_INERT=1` 重建证明产物逐字节一致，但**持久自证缓存 `scripts/.admin-pairing-inert-ok.json` 留在工作区未提交**，CI 默认模式读不到 ⇒ 红。修法＝把缓存按 HEAD blob sha 一并提交；门禁本身不放宽。
- token 有效期 30 分钟，全量跑完约 6 分钟，一般够用；若中途失效需重新取 code。
- 部分分包页需要业务参数（如 `order-detail` 需订单 id），直接 reLaunch 可能落空或被守卫踢回 → 需在日志里逐页记录 `current` 实际路由。
- **支付宝端范围需重新定义（15:06 澄清）**：支付宝侧实际有**两个**东西——① `clients/consumer-mp/dist/build/mp-alipay`（uni-app 编出的**消费者支付宝版**，24 页，才是用户真正会看到的界面）；② `clients/alipay-mp-shell`（仅 2 页的**芝麻先享审核载体**，README 明写消费者链路不经此处）。用户 15:06 打开的是前者，不是后者。
- **用户 15:12 确认**：① 审 **`mp-alipay` 消费者版**；② 对「支付宝版没有底部导航」的回答是「他们微信的消费者是一样的，只不过他是用来支付宝的」→ 即**支付宝版应与微信版同构**，tabBar 缺失属**漏配，记为缺陷**（不能当平台差异忽略）。
- **支付宝 IDE 能力边界（已实测）**：`D:\devTools\小程序开发者工具`，Electron 应用，`version 3.10.15`，`main=index.js`，**`package.json` 无 `bin`、目录内无 `cli.js/cli.bat`**（唯一可执行件是 `resources/app/kits/mini-pkg-builder.exe`）→ **没有微信那种 `cli auto --auto-port` 自动化入口**，刷不到 942x 自动化端口，不能直接复用 `miniprogram-automator` 链路。
  - **CDP 探测（失败）**：IDE 监听 `127.0.0.1:9128`，但 `/json/version` 与 `/json` 均返回 `{"code":"NOT_FOUND"}`（自研 HTTP 接口，非 Chromium DevTools 协议）；直接查进程命令行确认**未带** `--remote-debugging-port`；又用 `--remote-debugging-port=9223 --user-data-dir=<临时目录>` 起第二实例，9223 仍不监听（单实例锁/标志未生效）。
  - **CDP 复测更正**：`resources/app/modules.asar` 内实测有 `beforeAppReady(){app.commandLine.appendSwitch("remote-debugging-port","0")}`，`DevToolsActivePort` 写入 **13660**（PID 59912 在监听）；但 `/json/version`、`/json/list` 一律 HTTP 500「Host header is specified and is not an IP address or localhost.」（Host 用 127.0.0.1 / localhost / 带端口结果相同），raw socket GET 直接超时 → 端口在监听但拿不到 target 列表。故「进程未带 --remote-debugging-port」作废，「无法自动接管」维持。
  - **桌面操作（受阻）**：改用 `dumate-computer-use` 驱动 IDE 窗口，组件报「电脑操作组件尚未就绪，本次检查无法确认授权状态」——需用户在桌面确认授权提示后回「继续」才能继续。
  - **15:58 复测仍受阻**：`dumate-computer-use` 两次调用均在初始化阶段被拒，原文「电脑操作组件尚未就绪，本次检查无法确认授权状态。如果运行任务的电脑上出现授权提示，请按提示确认后回到本对话回复"继续"。」→ 待用户确认授权后回「继续」再续接 4 张截图。
  - **16:4x 实测结果（电脑操作组件授权后跑通）**：`C:\Users\cwx\AppData\Local\Temp\ui-shots-alipay\` 得 **3 张有效截图**（皆 502×1085，裁框 117,215–619,1300 即模拟器视口，不含 IDE 面板）：`index_top.png` / `help_bottom.png` / `policy_bottom.png`。`_probe.png` 与 `index_top.png` md5 相同（同图），`_pill.png` 为辅助图，均非独立证据。
  - **第 4 张 `orderdetail_bottom.png` 未取证**：① IDE 底部「页面路径」在无障碍树里只有 `ComboBox` + 只读路由文本，`set_value` / Ctrl+A+输入 / 剪贴板粘贴均被控件拒绝，焦点反复落到 `Lyra Simulator`；② 备用路径（订单列表点卡片）不可用：`pages/orders/orders` 与 `pages/announcements` 均显示「加载失败／网络不太稳定」，计数 0、无卡片可点。**原因更正**：子代理结论「后端不可达」不成立——本机 `curl -m 8 https://cabinet.easygovm.com/api/v2/orders` 返回 **401**（可达，仅未鉴权）；小程序内失败属会话态/域名白名单问题，**17:18 已定位为「合法域名校验拦截导致的传输层失败 request:fail」，详见关键证据**。
- **支付宝版页数（已定因：条件编译裁除，非漏编）**：`mp-alipay/app.json` **22 页**（主包 6 + 分包 16），微信版 24 页；少的两页均为微信专属——`src/pages.json:132-147` 把 `payout-authorization` 分包整块、`src/pages.json:226-234` 把 `messages/official-account-bind` 包在 `#ifdef MP-WEIXIN` 里。
- 支付宝 IDE 路径：`D:\devTools\小程序开发者工具`（进程 `resources\app\kits\mini-pkg-builder.exe`）；`D:\devTools` 下另有支付宝证书文件（`alipayCertPublicKey_RSA2.crt`、`appCertPublicKey_2021007118617439.crt`）。自动化端口/CLI **尚未验证**。
- **`merchant-mp` 登录（已解决）**：`POST /api/v2/auth/merchant-password-login`，body `{phoneNumber, password}`，存储 `merchant_token`；测试账号 13900008888（商户 userId 100000007，token 1800s）。
- **`merchant-mp` 首轮截图作废（尺寸不足）**：首轮 38 页只有 **278×599**（消费者端 520×1120）——商户实例模拟器缩放更小，细节无法判读；用户放大后重跑得 **527×1137**，76 张全部重截，旧尺寸版不得引用。

## 关键证据及证据分析

- **截图链路已验证**：`00-current.png`（首页 AI开门柜，扫码开门圆钮、微信支付分提示）与 `LOGIN_orders_1top.png`（我的订单：tabs 全部 4/已完成 2/待支付 0、需要关注卡片、订单卡片「将邑测试机 / 雪碧柠檬味汽水 330ml x1 / ¥3.00 / 已支付」、底部 tabbar 带红点 15）——画面为真实渲染与真实数据，可作为审查证据。
- **首批观察（截图已确认，待与 WXSS 交叉验证）**：① 「我的」页同一余额展示两次（用户卡右上 `¥20.00` + 「可用余额 `¥20.00`」）；② tabbar 红点（15）挂在「我的」而非消息中心；③ 「热门活动」横幅下方仅一个指示点→实际单图，指示器无意义；④ 同页空态并列「扫码购物（实心）+ 去领券（描边）」两个大按钮，与上方「立即查看」「我的优惠券」构成三重行动入口；⑤ 订单详情无参数时只有「订单不存在 / 重试」；⑥ 头像用姓氏字「产」占位；⑦ **「余额充值」页首屏主区块是「申请退余额」**，标题与主动作语义冲突，且底部「返回我的」比吸底「微信支付 ¥20.00」更醒目；⑧ 「会员中心」同一信息重复：`¥1=1分`、`距银卡还差 ¥995.00` 各出现两次；⑨ 会员进度条按 5.50/1000 渲染，视觉上几乎不可见。
- **系统性问题（有代码量化证据）**：① **间距无栅格**——`padding` 取值至少 10 种（`0`×17、`32rpx`×8、`24rpx+safe-area`×8、`24rpx`×6、`8rpx 0`×5、`28rpx`×5、`20rpx`×5、`12rpx 0`×5、`30rpx`×4、`18rpx 0`×4…），未形成 `--space-*` 体系；② **px/rpx 混用**：`rpx` 1255 处 vs `px` 54 处（390pt 设备上 px 不缩放）；③ **字号与圆角反而规范**：`font-size` 340+ 处走 `var(--font-size-*)`，`border-radius` 110 处走 `var(--radius-*)`，仅 ~20 处硬编码 → 问题集中在「间距」而非「字号/圆角」；④ **色彩语义不统一**：`balance` 页扣款用黑色、`points` 页扣分用红色；⑤ **空态组件重复手写**：`marketing` 与 `coupons` 的空态都是「实心主动作 + 描边次动作」双按钮，但文案一个「去领券」一个「看热门活动」；⑥ **行动层级冗余**：`recharge` 首页底部「返回我的」比吸底「微信支付」更靠上且更醒目；`marketing` 与 `coupons` 均存在 3 个以上的进入口。
- **需参数页面**：`order-detail` / `dispute/detail` / `announcements/detail` / `policy/detail` / `report` 直连无参数会呈现空态，属预期，不归为 UI 缺陷。
- **作废证据**：首轮 24 页×2 张共 48 张全部是 `pages/mine/mine`——未登录时 `reLaunch` 任何业务页都被路由守卫踢回 tabbar 页，且 b1 导航报错被 `>/dev/null` 吞掉。这批不纳入审查。
- **截图完整性审计（用户 16:54 质疑「有重复的和没截完的」→ 成立，已修）**：
  - **旧 `ui-shots`（v1，`shot-batch.js`）确有缺陷**：24 页里 **13 页 top 与 bottom 的 md5 完全相同**。根因不是页面短，而是 **只靠 `wx.pageScrollTo` 滚动**：`/pages/orders/orders` 的滚动发生在 `<scroll-view>` 里（`cp.$$('scroll-view')` 返回 1 个），页面级滚动无效 → 两张图一模一样。此前把它当“页面本来短”是**误判**。
  - **修正后的方法（`cap2.js`）**：① 导航与截图仍分两个连接；② 滚动改为 **`wx.pageScrollTo` + 逐个 `scroll-view.scrollTo(0, 999999)` 双通道**，并**反复推进直到画面 md5 不再变化**（最多 3 轮）→ “不再变化”才叫到底；③ 每轮记录 `page.scrollTop()` 和轮数作为证据。
  - **修正后实测（`ui-shots3`，48 张）**：**14 页 DIFF（真有滚动）、10 页 SAME**。10 页 SAME 中：`06 result` / `07 order-detail` / `08 dispute` / `15 points-redeem` / `16 coupons` 是**缺参数空态**（内容不足一屏），`11 payout` / `14 points` / `19 announcements` / `20 announcements-detail` / `24 feedback` 是**真短页**（`rounds=1` 即停止）。`02 orders` 修正后底部确实出现“没有更多了 + 故障报修/帮助与客服”，证实旧图是假底。
  - **`04 login` 旧跑失败的真因**：已登录态下 `reLaunch('/pages/login/login')` 被路由守卫重定向回 `index`（旧跑 `cur=pages/index/index`，那张图其实是首页）→ 必须 `CLEAR=1` 先 `clearStorageSync` 再导航，才截到真登录页。
- **逐页视觉审查（`ui-shots3` 全量 24 页，本轮新增）**：
  - **适配/安全区（新发现，最重）**：`21 help` 与 `22 policy/detail` 滚到底后 **正文直接穿透到状态栏/自定义导航栏区域**，文字被刘海与右上胶囊按钮（…/⊙）遮住（help 的「去反馈」被胶囊压住，policy 的正文行被刘海切断）——自定义导航栏页未给胶囊与状态栏留可滚动区遮罩。
  - **品牌色断层**：`04 login` 主按钮「微信授权登录」用亮绿 `#07C160`（微信品牌绿），全站其余页面均用 teal（雪青绿）——登录页是全站第一屏，色彩体系从这里就断了。
  - **返回图标两套**：`help` / `policy` 用「‹」、`18 official-account-bind` 用「↑」（圆形底），同一个 app 内不统一。
  - **`02 orders` 横向 tab 溢出**：全部/已完成/待支付/「有…」第二个字被右边缘截断，无横向滚动提示；对比 `16 coupons` 四个 tab 均匀铺满——说明是 orders 页 tab 数与宽度未做自适应。
  - **空态规范三套并行**：`16 coupons` = 图标+标题+副文+实心主按钮+描边次按钮；`19 announcements` = 图标+标题+副文，**无任何按钮**（无下一步）；`07 order-detail` = 灰字「订单不存在」+描边「重试」（对「不存在」给「重试」语义无效，且错误文案用浅灰 `#999` 弱色）；`06 result` 标题「账单结果」与内容「缺少订单信息」互斥；`08 dispute` = 红字「缺少审核单参数」+实心「重试」。
  - **`21 help` 层级**：7 项联系客服列表行高偏大（约 80px/行），首屏仅 7 行就占满；底部「账单有疑问？」用米黄底+橙字，游离于全站 teal 体系外，且卡片内再嵌一个全宽实心按钮，与上方同级的「去查看」动作重复。
  - **`22 policy/detail` 层级**：章节标题（「六、退货与退款」）与正文同字号、只靠加粗区分，长文中扫读成本高；底部「相关条款」四个 chip 与正文排版风格脉络不一致。
  - **`15 points/redeem` 信息密度**：一屏仅「我的积分 5 / 明细›」一张卡 + 一行空态，其余 80% 为空白。
- **真实业务态补截的发现（`ui-shots4`，4 页 8 张，本轮新增，最具分量）**：
  - **金额颜色语义错乱（跨页）**：`E1` 商品合计 `¥3.00` 用**正红**、实付用 teal；`E2` 已退款单的「剩余商品合计」`¥0.00` **也是红色**——用红色强调 0 元，会被误读为警示/促销价。
  - **危险操作视觉权重过高**：`E1` 把「立即退款」做成**全宽正红实心**，与 teal 主按钮平级且更刺眼；退款是不可逆资金操作，应为描边/次级，并叠二次确认。
  - **滚动穿透状态栏/胶囊扩大到 4 页**：`E1`/`E2`/`E4` 滚到底后状态栏位置都出现页面正文（`E2` 把导航标题「订单详情」本身裁掉一半；`E4` 胶囊按钮直接浮在审核卡片上）——加上 `help`/`policy`，**已确认 5 页共性缺陷**，不是个案。
  - **`E4` 空标题**：「审核结果」下的「本次未计费商品」只有灰字标题、**下面无任何内容**，紧接「最终扣款 ¥2.50」，形成视觉断裂。
  - **`E3` 紧急信息无警示**：时间线节点「账单审核中」下写「已超时，加急处理中」，但只有纯文字，无颜色/图标区分，SLA 超时在视觉上不可见。
  - **联系客服两套形态**：`E1`/`E2` 的「客服电话 4000182992 ›」是带 chevron 的可点行；`E3`/`E4` 的「联系客服 4000182992 / 邮箱 …」是**纯文本无任何点击标识**，同 app 内同一信息两种交互。
  - **文案同义不同词**：`E1` 主按钮「再去本柜购物」，`E2` 同位置同名按钮视觉一致但 `E2` 少了「提交账单申诉/申请开票」入口（已退款单无申诉入口是否合理待业务确认）；`E2` 支付信息里 label「退款」+ value「已退款 ¥2.50」重复用词。
  - **订单编号可读性**：19 位单号（`1796031889709758861775`）右对齐无分组无干分位，与左侧 label 基线勉强对齐。
  - **`E1` 首屏底部被裁**：首屏「客服电话：4000182992」被底边切掉一半，到底后才完整——底部安全区未留白。

## 工具使用与问题反馈

- **2026-12-05 19:40 Lite 模式接管结果（半成）**：用户切到 Lite 模式后，**不再需要 `dumate-computer-use`** —— 改用 Win32 `PrintWindow(hwnd, hdc, 2)` 直接渲染报警窗口内容，可稳定取到 IDE 画面（`focus-cap3.ps1` / `printwin.ps1` / `scroll-cap.ps1` / `resize-cap.ps1` 四个脚本留在 Temp）。实测画面：Lite 窗口中标着项目 `mp-alipay`、设备 `iPhone 13`、视口「自适应」，模拟器内 `pages/index/index` **正常渲染**（AI 开门柜落地页 + 开门圆钮），时间 19:40→19:42 持续刷新，证明 Lite 模式实例可用。
  - **仍卡在同一个点**：Lite 窗口尺寸被锁在 **491×926**（rect `-7,-7`）——`ShowWindow(SW_MAXIMIZE)` 与 `SetWindowPos(1300×1000)` 均**未生效**（rect 前后不变），模拟器下半截（含底部 tabBar：首页/订单/我的）**被裁在窗口之外**，鼠标滚轮在模拟器区也滚不动布局 → **无法用坐标点到「订单」tab**。
  - **停手理由**：已在同一失败点做了三种变体尝试（激活/最大化/改尺寸），按规则停止循环。**下一步只需用户一个动作**：把 Lite 窗口拉大或滚到能看见底部 tabBar，点开「订单」页；我随后用 `PrintWindow` 立即抓图并给白名单回归结论。
  - **19:45 再试三类输入通道（全失败）**：① 屏幕坐标点「页面路径」输入框（1340,985）＋SendKeys 输 `pages/orders/orders` 回车 → 点击与按键**全落到搭子窗口**（截图里是聊天文本被 Ctrl+A 选中，蓝色高亮），因为 IDE 拿不到前台焦点、`SetForegroundWindow` 被 Windows 前台锁拒绝；② 最小化搭子主窗口（`ShowWindow(SW_MINIMIZE)` on `DuMate`）后再点 → 搭子仍在前（最小化未生效）；③ 绕过 GUI：临时把 `dist/build/mp-alipay/app.json` 的首屏改为 `pages/orders/orders` 等 IDE 重编译 → 6 秒后 `PrintWindow` 抓到仍是 `pages/index/index`（19:44），**IDE 不会因 app.json 变更自动重编**；app.json 已**原样还原**（首屏回 `pages/index/index`）。
  - **结论**：`PrintWindow`（纯读取）可靠，**但任何写入型输入（鼠标/键盘）都因焦点锁而落不到 IDE**，除非用户把它切到前台。
- **2026-12-05 20:12 用户反馈「工具不能全屏、项目还打不开」——当日 IDE 日志定位（`%APPDATA%\小程序开发者工具\log\volans-log-2026-12-5`，148 条 level≥50）**：① `backend.log`：`https://ideservice.alipay.com/ide/login/refresh.json…` **`Failed to fetch`** +「[177]发起请求异常」→ 登录态刷新不到服务端；② `main.log`：**`ENOENT … dynamic_modules_download\volansLocalConfig.json`**（动态模块配置缺失）；③ `main.log` 多次「`Object has been destroyed`」与「`Can only perform operation while paused.`」；④ 现场同时存在 **3 个** `小程序开发者工具` 进程（59912 有窗、11140 / 16104 无标题）→ 多实例 + 单实例锁 + 窗口被销毁，三项叠加最可能造成「项目打不开」；⑤ **不能全屏**与故障无关——Lite 模式窗口尺寸固定，`ShowWindow(SW_MAXIMIZE)`/`SetWindowPos` 均被拒，普通模式才支持缩放。
  - **口径纠正（防误导）**：`dist/build/mp-alipay/app.json` 的 `tabBar` **完好**，共 **3 项**（`pages/index/index` 首页 / `pages/orders/orders` 订单 / `pages/mine/mine` 我的）；它用的是支付宝格式键 **`items`**，不是微信的 `list` —— 我先用 `.get('list')` 检查得出「tabBar=0」是**误判**，已作废。该文件也**不被 git 跟踪**（build 产物），临时改入口页已原样还原（首屏 `pages/index/index`）。
- **2026-12-05 20:14 按用户「按这个顺序救」执行的三步结果**：
  1. **清进程 ✔** —— 结束全部 `小程序开发者工具` + `mini-pkg-builder`（剩 0）；重启用 `Start-Process` 拉起后为**普通模式窗口 1293×936**（PID 43096，title `Mini Program Studio`），停在项目选择页，`mp-alipay` 卡片在列。
  2. **dynamic_modules_download ✔（无对象可删） **—— 实查该目录**根本不存在**（`DIR_NOT_FOUND`，日志里的 ENOENT 由此解释），无需删；重启后 IDE 也**未自动重建**该目录，说明启动链没走到下载环节。
  3. **连通性 ✔** —— `curl https://ideservice.alipay.com/` 返回 **404 / 1.8s**（可达，非网络不通）；DNS 用 `nslookup` 超时但系统解析器可用。
  - **仍卡在�最后一步**：用 `AttachThreadInput` 强制前台成功（`foreground_now=True`）并双击 `mp-alipay` 卡片（屏幕 1297,551），20 秒后 `PrintWindow` 抓图与点击前**逐字节相同**（同内容版本 `d7667209`），且 20:15 之后日志**零 level≥50 记录** → 点击要么未被接收、要么打开项目前需要登录态（先前 `login/refresh.json` 的 `Failed to fetch`）。该步属**账号登录**，我无法代做；②仍按体验版验收（已写入两处文档）。
  - **保留可复用手段**：`ide-status.ps1`（查进程+抓窗）、`open-project.ps1`（强制前台+点击+抓窗）、`printwin.ps1`（纯抓窗）均在 `C:\Users\cwx\AppData\Local\Temp`，比 `dumate-computer-use` 稳定。
- **2026-12-05 20:23 「全屏不了」定因与后续事故（含我的操作失误，必读）**：
  - **真因**：用户 20:23 附图时项目**已成功打开**（DevServer Done，模拟器+调试器都在），但窗口 rect = **(-242,-242) 1725×1067** —— 比主屏 1707×1067 **还大**且左上被推到屏幕外，所以看上去既不是全屏、左边与顶边也被切。这不是故障，是**窗口几何失控**（Lite/普通模式切换 + 多次 SetWindowPos 叠加）。
  - **我的失误①（坐标点击，且实际污染了磁盘——前一版记录已更正）**：窗口几何不可预测时我仍按旧截图坐标点「页面路径」(1210,955)→ 实际落进编辑器，把 `pages/orders/orders` **敲进了 `index.js` 的未保存缓冲区**。**当时记的「磁盘未污染」是错的**：Ctrl+Z 只撤销了缓冲区，**20:31 该缓冲区被保存落盘**，`dist/build/mp-alipay/pages/index/index.js` 变成 **21 字节 / CRLF 单行 `pages/orders/orders`**（mtime 20:31）→ 首页页面脚本被顶掉，这就是用户看到「项目首页没了」的真因。已在 20:44 重建恢复（见下条）。
  - **我的失误②（窗口弄丢）**：我在 `cleanup-window.ps1` 里用 `[Screen]::PrimaryScreen.Bounds` 取宽高，该调用返回空 → `SetWindowPos(0,0,0,0)` 把窗口缩成 0×0，rect 变成 `-21333,-21333 158×26`（最小化态）、`MainWindowHandle` 归 **0**，窗口从我手上丢了。**已 kill 全部 19 个 IDE/mini-pkg-builder 进程并重启**，现停在项目选择页（窗口 1295×938，`mp-alipay` 卡片在列）。
  - **结论与边界**：IDE 窗口几何由它自己管，**不要再从外部用坐标点它内部控件**（命中率不可控）；「全屏」需求只能靠**手动双击标题栏最大化或拖边**，或菜单「窗口」。② 仍按体验版验收，不依赖这个工具。

- **2026-12-05 21:17 PDF 转换链路不可用**：`document_convert` 对 `docs/UI_ACCEPTANCE_2026-12.html` 与临时目录副本两次尝试均返回「沙盒文档文件操作执行失败」（错误原文，非参数问题）；按「同一失败点只修一次」停手，**改以自包含 HTML + `@page A4` 打印样式交付**，用户可直接打印或另存为 PDF。后续如需正式 PDF，需先排查该转换链路的沙盒权限。

- **2026-12-05 20:31 → 20:44 首页产物被覆盖与重建恢复（事故闭环）**：`pages/index/index.js` 于 **20:31** 被保存为 21 字节裸路由串（`pages/orders/orders` + CRLF），IDE 因入口脚本失效而呈现「首页没了」。修复：`npm run build:mp-alipay`（`patch-uni-mp-workspace` → `uni build -p mp-alipay` → `inject-alipay-mp-env --mode release`）重建全产物 → `index.js` 恢复 **61461 字节**，`index.axml` 9852 / `index.acss` 16785 / `index.json` 669 与事故前逐字节一致；全 **22 页**逐个 `node --check` **0 语法错**、四件套（js/axml/json）**0 缺失**。附带收益：`mini.project.json` 由 `unknownConfig.appid` 改为 **顶层 `appid`**（`inject-alipay-mp-env` 显式注入 `2021007118617439`），此前「IDE 视为未配置 APPID」的隐患一并消除。`app.json` 与重建前**逐字节一致**（主包 6 / 分包 14 / tabBar 3）；`.mini-ide/project-ide.json`（`ignoreHttpDomainCheck: false`）重建会被清掉，已从备份还原。门禁复验全绿：`check:alipay-mp-wiring`（19 断言）、`check:alipay-mp-leak`（4 负向 + 基线绿 + 主入口严格档）、`check:shared-uni-asset-consistency`（16 对）、`check:ui-barehex-ratchet`（双向棘轮等于基线）、`check:shared-dist-fresh`、`check:ledger-evidence`（262 文档）、`check:audit-report-registered`（423 条）。**注**：重建后的产物已含 MA-501 修复，故 `RUI01-*` 两张证据图对应的是修复前产物，结论仍有效。

- **2026-12-05 19:2x 支付宝端白名单回归受阻（②项）**：已用 `cmd start` 拉起支付宝 IDE（PID 59912，标题 Mini Program Studio，项目已载入 `mp-alipay`），但 `dumate-computer-use` 子任务**连续三次 APIError 中断**（19:2x 两次：第一次停在「完整工具栏已恢复；现在打开详情」，第二次无任何步骤文本；19:34 你授权重试后的新会话**在初始化阶段直接 APIError**，零步骤、零操作）→ 按「同一失败点最多再修一次」规则停手，未改用裸鼠标坐标硬点（桌面还开着微信开发者工具等窗口，误点风险高于收益）。屏幕截图复核：两次失败未留下弹窗或脏状态（截图内容版本与失败前一致）。**结论：② 改由体验版扫码验证（1 分钟，用户侧）或下次我重试 GUI 链路**。

- **官方能力确认（16:16 首答，16:19 已更正）**：16:16 我只查了「已安装 / 已启用」列表就回答「没有」，**这个结论是错的**——当时没查 Skill Hub。16:19 用 `extension-finder` 走完本地 → 广场 → Hub 三层检索，实测结果：
  - 本地（已安装且已关闭）：**0** 条；MCP 搜索：**0** 条（全平台唯一的 MCP 是「智能会议纪要助手」）。所以「开箱可用的官方小程序自动化 MCP」确实**不存在**。
  - **百度搭子广场**：10 条候选全部不相关（skill 质量 QA、浏览器自动化、E2E Playwright、微博运营、秒哒等），无小程序自动化。
  - **Skill Hub：命中 2 条真正对口的**——① `miniprogram-automator`（WeChat Mini Program Automation SDK，封装腾讯官方同名 npm 包，描述明确写「page navigation, element selection and interaction, data injection, **screenshots**, event listening」）；② `miniprogram-ci`（官方 CI 编译模块，只管上传/预览/云函数，**不含 UI 自动化与截图**）。另有 `miniprogram-development` v1.28.7（构建/调试/预览/测试/发布全流程）。
  - 结论：**平台预置里没有，Skill Hub 里能装**；而腾讯侧真正的官方能力是 npm 包 `miniprogram-automator` + 开发者工具「自动化测试」面板（同一套 API），本轮 `cli auto` + `automator.connect` 走的正是这套官方 SDK，不是自造方案。
  - 教训：判定「能力受限」必须先跑完三层检索，只翻已安装列表就下结论属违规。
- **`cli open --auto-port` 不生效**，必须用 `cli auto --project <路径> --auto-port <端口>`（返回 `{"autoPort":9421}`）。
- **`automator.launch()` 不可用**：报 `Failed to launch wechat web DevTools`（新版 `cli.bat` 是 Electron 包装层，与 automator 的调用约定不兼容）。
- **同一连接内 `reLaunch` 后 `screenshot` 静默失效**（返回 OK 但不写盘）→ 必须**导航与截图分两个独立连接**。
- **git-bash 会把 `/pages/...` 参数改写成本地路径** → 必须 `MSYS2_ARG_CONV_EXCL='*'`。
- **Skill Hub 安装失败（`miniprogram-automator`）**：`install --slug miniprogram-automator --source hub` 返回 `ok=false` / `code=SKILL_005` / `errorType=business_error`：“**missing description in …\.import_skill_unzip_…/SKILL.md**”。即 **Hub 侧这个包的 SKILL.md frontmatter 缺 `description` 字段**，不符合平台技能规范；临时解压目录随后已被清理，无法再读原文取证。`nextAction=inspect` → 停止写操作，**不重试、也不用手工下载解压把文件塞进技能目录绕过**（规则禁止）。替代：直接用 `node_modules/miniprogram-automator`（即官方 SDK 本体），能力与那个封装一致。
- **旧截图脚本的真缺陷（已修）**：`wx.pageScrollTo` 只能滚页面，**滚不动 `<scroll-view>`**；必须补 `scroll-view.scrollTo(0, 999999)`，并以“**画面 md5 不再变化**”作为到底判据，不能以“已发出滚动命令”为准。已登录态下 `reLaunch` 登录页会被守卫踢回首页，必须 `clearStorageSync` 后再导航。

## 中间产物与文档

- 截图目录：**`C:\Users\cwx\AppData\Local\Temp\ui-shots3\`（当前有效证据，48 张）**；`ui-shots\`（v1）与 `ui-shots2\`（v2 单次滚动）均已作废，不得引用。
- 截图脚本：`cap2.js`（收敛式滚动，环境变量 `PAGES=1-24` / `ROUNDS` / `CLEAR=1`）、`relogin.js`（重取 wx-login token 并注入 storage）。
- 日志：`cap2log.txt`（每页 `nav / cur / rounds / st[] / same / size`）；旧日志 `caplog.txt` 作废。
- **真实态补截**：`ui-shots4\`（4 页 × 2 = 8 张，当前有效）；脚本 `cap3.js`（自己调 API 取真实单号后带参重进）、`token.js`（取 token → `token.txt` + 注入 storage）。真实单号：订单 PAID `1796031889709758861775` / REFUNDED `1795763752065479003344`；争议 OPEN `1795765628564149309670` / RESOLVED `1795870347599396547602`。
- **交付报告**：`docs/UI_REVIEW_2026-12.html`（消费端 UI 审查报告：结论先行 → 取证方法与三次纠错 → 系统性问题 → 24 页清单 → 真实态深审 → 修复优先级三步 → 未取证）。24 页清单中的「滚动」列直接取自 `cap2log.txt` 实测值，未凭印象填写。
- **admin-vue 对照量化（报告第八章，已交付）**：`clients/admin-vue/src` 共 141 `.vue` + 112 `.ts` + 2 `.css`，样式文本 2.54 M 字符。① padding/margin **25 种 px 值 / 830 处**（8/12/16/4px 占 64%，6/10/14/18/2px 共 28% 破 4px 网格），**spacing token 0 个**，`gap` 383 处；② font-size 变量 338 / 字面 124（73% 变量，低于前端 94%）；③ **border-radius 字面 155 / 变量 9（94.6% 硬编码，反而比前端差）**；④ 色彩有体系：`--color-success/warning/danger` → `--el-color-*`，含暗色主题第二套值，`var(--el-*)` 540 处；⑤ `type="danger"` 86 处、仅 7 处 plain，但 `ElMessageBox.confirm` 150 处 / 合计 275 处；⑥ 金额列统一 `class-name="col-money"` 右对齐，但**无正负语义类**。
- **对照结论**：后台“感觉还行”主因是 **Element Plus 把差异藏住了**（组件自带间距/圆角），不是自身样式纪律更强；真正领先前端的是「色彩变量体系 + 150 处二次确认」两件。修复方向因此是双向的。
- **口径纪律**：后台 `px` / 前端 `rpx`，**不可比数值大小**；只比「取值种类数、变量化比例、有无栅格体系」三件与单位无关的指标。本仓未构建 `dist`（仅 `output/playwright/role-regression` 旧图 16 张），故后台结论为**静态量化**，不冒充截图取证。
- **商户端截图环境（已就绪）**：appid `wxf7de3625991a6431`；壳工程 `C:\Users\cwx\AppData\Local\Temp\mp-shell-merchant-build`（基于 `clients/merchant-mp/dist/build/mp-weixin`，产物 API base 已是 `https://cabinet.easygovm.com`）；路由清单 `C:\Users\cwx\AppData\Local\Temp\merchant-routes.txt` 共 **38 条**（6 主包 + 32 分包页），tabBar 4 页为 `home` / `devices` / `alerts` / `mine`。
- **商户端截图产物**：`C:\Users\cwx\AppData\Local\Temp\ui-shots-merchant\`（**76 张，527×1137**，当前有效）；脚本 `cap2m.js`（端口 9422、收敛式滚动、`CLEAR=1` 清登录态截登录页）、`login-merchant.js`（密码登录取 token → `token-mp.txt`）；日志 `cap-mp-log.txt`。开发者工具**两个实例并行**：消费者 9421 / 商户 9422。
- **商户端逐页发现（报告第九章）**：① **首屏静态即被遮**（P0）——`home` 三宫格第一格被刘海裁、**第三格「经营分析」被胶囊压住**、「待办事项」红徽标只露一角，不是滚动引起；② `mine` 最后一行被 tabBar 压一半；③ 横向溢出两页（`orders` 筛选行、`messages` 顶部 tab 第五个「订…」）；④ **开发者口径外露**：`orders`「导出仅按「柜机」筛选」、`wallet` 驳回原因「验驳回触发提现失败通知」；⑤ `alerts` 四块统计色无规则（审核红/故障灰/库存橙/临期青）；⑥ `bills` 利润额 `¥0.00` 用红，与 `settlements`/`business` 青绿主数字、`wallet` 黑色余额四套并存；⑦ 信息密度与消费者端相反——`orders` 单卡 6 行、`messages` 一屏 6 条 0.00 元重复日报、`replenishment` 单卡塞任务号+4 标签+履约链。
- **商户端样板页（建议推广）**：`settlements`（主数字 + 待分账/已结算/客单价三小卡 + 按日汇总 + 批次 + 月结，一屏完成「总—分—期」三层）、`prep-list`/`prep-generate`（「当前 2 件 → 配送后 5 件」箭头对比）、`pricing`（基准/可改区间/已覆盖三态并列）、`warehouse-stocktake`（底部固定单数与主操作分离）。
- **商户端真实态补截（`ui-shots-merchant2`，4 页 8 张，报告 9.6）**：用 token 调 `/merchant/devices`、`/merchant/orders`、`/merchant/replenishment/tasks` 取真实主键后带参重进：`device-detail?id=EG858564255060`（M1）、`order-detail?orderId=1796031889709758861775`（M2）、`video?taskId=239&deviceId=EG858564255060`（M3）、`tally-records?deviceId=…&name=将邑测试机`（M4）。首轮 M2 报 `timeout waiting for automator response`（瞬时），重跑一次即成功。
  - **新发现**：① `tally-records` tab 标签把加载占位符直接渲染成 **「盘点 (...)」**（P1，实现瑕疵）；② `order-detail` 同页出现**第三种金额色**（顶块 ¥3.00 青绿 / 「已扣 ¥3.00」灰 / 「实收 ¥3.00」黑），坐实金额语义分裂（P1）；③ `device-detail` 左侧「★」是**纯图标无文案**、与右侧全宽「导航到柜」同高并列，且三数字块单位不齐（「今日销售额(元)」/「今日订单量」/「本月销售额(元)」）、「最近上线=无」与「最近离线=时间」不对等（P2）；④ `order-detail` 顶块把状态与金额堆在一起且金额字号远大于状态，与消费者端同页结构不一致（P2）；⑤ `video` 的「第1段·通道1/2」chip 无内容指引，任务号 239 与柜机号 `EG…` 两套体例并列（P2）。
  - **更正一處旧说法**：先前把 `line-wallet` / `splits` / `announcements/detail` 也归为「缺参数空态」是**错的**——`line-wallet`「未绑定线长身份」是**真实态**（该账号非线长）、`splits`「暂无分账异常」是**真实空态**、`announcements` 接口返回 **0 条**故详情页**无数据可进**。真正靠参数才能看到的只有 4 页，现已全部补齐。
  - **`announcements/detail` 已取证（19:0x，`ui-shots5` 2 页 4 张）**：列表「暂无通知公告」、带参 `detail?id=9900000001` 显示「公告不存在」+「重试」。**判读：空态正确，不是缺陷** —— 小程序连的远端（`https://cabinet.easygovm.com`）公告接口匿名实测 `{"code":0,"message":"ok","data":[]}`，远端就是 0 条；本地 docker 库里的 2 条（`9900000001` PUBLISHED、`1` ARCHIVED）只在**本地环境**，端上本来就看不到。**据此撤回 18:5x 那条「平台 0 条公告已不成立、可补有数据态」的结论**：能截到的只有空态；要截有数据态，得在**远端**管理端发一条公告（需你的账号）。
  - **同时暴露一处小瑕疵（P2）**：`pages/announcements/detail.vue:5-14` 的「重试」只在 `missingId` 时换成指路按钮；带 id 但服务端返回 404（「公告不存在」）时 `missingId=false`，仍给「重试」——点下去还是同一个 404，是不可恢复的死路。MA-035 只收了「没带编号」，漏了「编号不存在 / 已下线」。
- **仍硬阻塞（条件未变）**：`jiangyi-capture` 第 6–8 张拍摄位（需真机摄像头）；`warehouse-stocktake` 盘点明细（现存仅 1 条 `PD20261028-001`，DRAFT / OPEN、`started_at` 为空、9 行明细，**无进行中单**，DRAFT 能否渲染明细未验）。
- **两端同源差异（15:06 代码对照，量化）**：一套 `clients/consumer-mp/src` 双端编译。条件编译共 **77 个顶层完整块**（脚本另报 5 个「未闭合」，逐个追查全为误报：`recharge.vue:529-530`、`login.vue:300`、`consumer-api.ts:677` 是注释正文里出现 `#ifndef` 字样，`verify.vue:100` 是单行内成对写法，`recharge.vue:528/534` 配对正常）→**MP-ALIPAY 44 块（`#ifndef` 30 / `#ifdef` 14）、MP-WEIXIN 19 块（`#ifdef` 16 / `#ifndef` 3）、H5 14 块**，分布在 24 个文件。差异四类：① 文案与通道名（`mine.vue:45/48` 支付宝授权登录 vs 微信授权登录；`verify.vue:28/34` 芝麻信用分 vs 微信支付分；`HomeLanding.vue:166`「芝麻先享 | 550分及以上优享」）；② 支付按钮整块互换（`recharge.vue:109/152`、`open-prep-drawer.vue:79/106`、`mine.vue:246/262`）；③ 能力差异分叉（`mine.vue:448` 支付宝端 `uni.showModal` 不支持 `editable` → 改 `my.prompt`；`recharge.ts:291/294` 走 `my.tradePay`；`open-prep-drawer.vue:303` 微信 `openBusinessView`；`utils/account.ts:24/27` 返回 `WECHAT`/`ALIPAY`）；④ 渲染补丁（`index.vue:3423` 支付宝端 page 高度不参与百分比链 → 落地页显式撑满；`login.page.css:162/169` 两端各一套 `.login-wrap` 安全区）。**抽象层共享**：`uni.*` 有效调用 **231 处 / 27 个 API**（navigateTo 70、getStorageSync 35、setStorageSync 28、switchTab 23、login 3）。
- **安全区差异只能实测**：`getMenuButtonBoundingClientRect` 全仓只出现在 `index.vue:579-580`（有 `typeof` 兜底，支付宝端走降级）；`statusBarHeight` **0 处**；其余 28 处靠 CSS `env(safe-area-inset-*)`。
- **构建配置待核**：`src/manifest.json` 的 `mp-alipay.appid` 是**空串**（`mp-weixin.appid` = `wx6dacefb3671de630`）→ 编出的 `mini.project.json` 只有 `unknownConfig.appid`；IDE 是否读该字段、能否真机预览/上传**待核**。
- **支付宝端配置问题（用户 15:06 反馈「这个好像有问题」→ 已定位，工具本身没坏）**：
  - **打开的不是 `alipay-mp-shell`**：截图里页面路径是 `pages/index/index`，Elements 显示 `<view class="page-root page-fill data-v-0a4b2020 landing">`（Vue 作用域哈希）→ 是 **uni-app 编译产物** `consumer-mp/dist/build/mp-alipay`；而 `alipay-mp-shell` 只有 `pages/orders` + `pages/about` 两页，`grep pages/index/index` 在整个仓库里只命中 `consumer-mp` 的 mp-weixin / mp-alipay 两个产物。
  - **根因一（APPID 写错位置）**：`mp-alipay/mini.project.json` 把 appid 放在 **`unknownConfig`** 里（`{"format":2,"compileOptions":{...},"unknownConfig":{"appid":"2021007118617439",...}}`），而支付宝 IDE 只认**顶层 `app_id`**（对比 `alipay-mp-shell/mini.project.json` 就是顶层 `"app_id": "2021007118617439"`）→ IDE 视为未配置 APPID，真机预览/上传会报错。根子在源码：`consumer-mp/src/manifest.json` 的 **`mp-alipay.appid` 是空字符串**（`mp-weixin.appid` 才是真值 `wx6dacefb3671de630`）。
  - **根因二（tabBar）——已撤回**：本轮复测 `dist/build/mp-alipay/app.json` 的 `tabBar` 有 **3 项**（`pages/index/index` 首页 / `pages/orders/orders` 订单 / `pages/mine/mine` 我的），与 `mp-weixin` **完全一致**；先前「空数组 / 无底部导航」为误读旧产物，结论作废。
  - **旁证**：IDE 底部状态栏基础库 **2.10.15** 偏旧；产物里 `config/*.js` 未扫到 API base 字符串（可能被压缩改写，不能据此断定缺失）。
- **支付宝端「加载失败」根因（17:18 查证）**：页面上的「网络不太稳定，请稍后再试」在全仓只有一个产生点——`packages/shared-uni/src/request.ts:165-209` 的 `formatMpRequestError()`：仅当 `errMsg` 包含 **`request:fail`**（网络层失败，**没有任何 HTTP 响应**）且非 dev/本地调试构建时，才回落成这句通用文案；`timeout` 有单独文案（「请求超时，请稍后重试」），服务端错误走 `localizeApiMessage()`。因此：① 不是后端报错；② 不是 token 过期——`consumer-api.ts:89` 把 401 映射为「登录已失效」，文案不符；③ 不是服务器不可达——本机 `curl https://cabinet.easygovm.com/api/v2/orders` 返回 **401**（域名可解析、TLS 正常）。真正的拦点：产物 `dist/build/mp-alipay/mini.project.json` **没有 `setting.urlCheck`**（只有 `format` / `compileOptions` / `unknownConfig`），而 `clients/alipay-mp-shell/mini.project.json` 明确写 `"setting": {"es6":true,"minified":true,"urlCheck":false}`；同文件 `request.ts:198-205` 的注释也点名了这个场景：「真机 / 开发者工具常见：未勾选「不校验合法域名」」「真机连不上公网 API 的真因是**合法域名校验**」。**未确认**：IDE 项目设置里该开关的实际状态（`%APPDATA%\小程序开发者工具` 下 Preferences 与 Local Storage 中 `urlCheck` 均 0 命中，读不到）。**对照实验（决定性）**：同一份源码、同一个 API 域名，微信壳工程的 `project.config.json` 里 `setting.urlCheck = False`（消费者壳 `mp-shell-consumer-build` 与商户壳 `mp-shell-merchant-build` 实测均为 False）→ 微信端能真实取数（订单页有真实订单）；而支付宝产物 `mini.project.json` 里没有这个字段 → 加载失败。两端差异不在代码，在“域名校验开关”这一层。
- **“域名校验”推论已被推翻（17:5x 后续取证）**：① **服务端访问日志里没有 IDE 的请求**——`docker logs ai-cabinet-gateway-1` 近 4h 只有 **1 次 403（我自己用 evil.example 的 curl）+ 12 次 401 + 1 次 OPTIONS**，失败发生在**请求离开本机之前**，与 CORS/白名单/服务端无关；② 支付宝 IDE 代码里 `urlCheck` **0 命中**（`modules.asar` / `devtools-frontend.asar` 均无），只有 `enableDomainCheck`（`switchSystem.getSwitch` 的远控特性开关，默认 false）和 web-view 用的 `webviewAllowedDomain`——即**支付宝端没有微信那种 `setting.urlCheck` 开关**；③ IDE 在 15:01 把 `mini.project.json` 重写成了 `format:2 + compileOptions + unknownConfig`（把 appid/projectname 挪进 `unknownConfig`），说明它也**不消费** `setting`。→ 原本打算的「产物补 `setting.urlCheck`」修法作废，需换方向。**另已核实**：TLS 证书链正常（`Verify return code: 0`）、base URL 就是 `https://cabinet.easygovm.com`（产物里无 loopback）、CORS 只回显配置过的 Origin（未知 Origin 直接 403）。
- **支付宝端「加载失败」定案（18:2x，控制台原文）**：IDE 调试器 Console 原文——`[API \`my.request\` 未配置域名白名单] 域名白名单中不包含 "cabinet.easygovm.com"。无权访问域名`，并提示本地开发可在「详情 → 项目配置」勾选「忽略 HTTP 请求域名合法性检查」。与三条旁证完全一致：Network 面板零条目、服务端 4h 访问日志零请求、页面只显示 `request:fail` 的通用文案 → **配置故障被伪装成网络抖动**。用户勾选后（子代理实测）：订单页由「加载失败」变为正常空态（全部 0 / 已完成 0 / 待支付 0、「暂无订单」），Console 无新增错误（计数仍为 270 errors / 277 warnings，均为旧记录）。
- **代码修复（本次唯一代码改动）**：`packages/shared-uni/src/request.ts` —— `formatMpRequestError` 前置「域名白名单拒绝」分流（`DOMAIN_WHITELIST_HINTS` = 白名单 / 无权访问 / 域名不合法 / domain whitelist / not allowed domain）：dev 构建给出**域名 + 两条修法**（后台「开发管理 → 服务器域名」／IDE 勾选忽略域名校验），release 构建降级为「服务暂时不可用，请稍后重试」，不再把配置故障说成「网络不太稳定」诱导无限重试；`classifyMpTransportError` **未改**（避免动重试语义）。新增 `clients/consumer-mp/src/utils/mp-request-error.test.ts` 5 条用例，`vitest run` 两个文件 **16/16 通过**。
- **上线前必做（账号层，我无法代做）——✅ 已配置（2026-12-05 用户确认），待真机/体验版回归**：开放平台 → appid `2021007118617439` → 开发管理 → 服务器域名，把 `https://cabinet.easygovm.com` 加入 **HTTP 请求域名白名单**；IDE 里的勾选只对本地模拟器/真机预览生效，正式版仍会被拦。**回归判据**：体验版不依赖 IDE 勾选也能正常取数（订单页不再「加载失败」、Network 面板有请求、服务端访问日志出现该请求）。
- **白名单条目清单（18:5x 收口，结论：只需 1 条）**：产物 `dist/build/mp-alipay` 全量扫 `https?://` 共 **23 处**，去重后**业务域名只有 `https://cabinet.easygovm.com`**（其余为 `www.w3.org` SVG 命名空间 15 处、`cdn2.dcloud.net.cn` 内置资源 4 处、`vuejs.org` 文档链接 1 处、`192.168.1.8` dev 回退 1 处）；`packages/shared-uni` 与 `clients/alipay-mp-shell` 均无 `uploadFile`/`downloadFile`/`connectSocket` 调用 → **上传 / 下载 / WebSocket 域名无需配置**；图片经 `product-image.ts` 补 `API_BASE_URL` 前缀走 `/api/v2/media/...`，**与 API 同域**。→ 平台侧只需在「开发管理 → 服务器域名 → HTTP 请求域名白名单」加 **1 条**，不必逐类补齐。**待核**：若库中存在历史绝对 OSS URL，`<image>` 是否另需下载域名白名单尚未验证（当前链路无此类数据）。
- **第 4 张截图仍未取证（更新）**：订单页恢复后该账号为 **0 单**（全部/已完成/待支付均 0），无卡片可点；IDE「页面路径」输入框仍拒绝合成输入。要补需真实订单或人工手输参数。
- 脚本：`b1.js`（仅导航）、`b2.js`（截图 + 滚动补截）、`login-inject.js`（登录态注入）、`getcode.js`（取 wx code）
- 路由清单：`C:\Users\cwx\AppData\Local\Temp\routes.txt`（24 行）
- 日志：`C:\Users\cwx\AppData\Local\Temp\shotlog.txt`（逐页 nav/截图结果）