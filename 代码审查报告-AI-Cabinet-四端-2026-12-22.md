# AI Cabinet 四端代码审查报告

- 审查日期：2026-12-22
- 审查范围：**后台**（`clients/admin-vue` + `services/*` 后端）· **消费者小程序（微信）** · **商户小程序（微信）** · **支付宝小程序**（`clients/consumer-mp` 的 `mp-alipay` 构建，**不是** `clients/alipay-mp-shell` 那个审核壳）
- 审查方式：按业务模块逐文件精读，跨端契约回读后端实现；四条模块线并行审查后由主审合并、复核关键结论；全程只读，未修改任何源码
- 前序成果复用：`代码审查报告-AI-Cabinet-后台-2026-12-18.md`（后台与后端全覆盖审查），本轮对后台做**增量复核**，对三个小程序做**首轮全模块审查**
- 代码基线：提交 `cc95af23`（2026-12-21）

---

## 一、总体结论

**四个端的"钱 + 状态"主链路整体是可信的，没有发现可直接远程利用或可稳定复现的资金盗损漏洞。** 已加固的地方很多且是真的：幂等键 TTL 与后端 409 回放闸对齐、金额全链路以分为单位整数运算、提现 requestNo 跨重试复用、分账 bps 尾差方向、退款金额只信服务端、争议证据走鉴权头而非 URL token、密码类入口统一 bump 会话纪元、审批资金类型集中 fail-closed。

本轮 69 条问题里，**真正需要排期修的是 20 条（1 条上线阻断 + 19 条中危）**，其余 49 条是低危与建议项。风险集中在四个地方：

1. **支付宝端能不能用**：登录换 user_id 的 app_id 选择存疑（依赖部署 env），加上支付产品未开通、余额不共享、充值入口按配置隐藏 —— 支付宝端目前实际上"登录 → 开门"这条最短路径是断的。
2. **会话轮询的边界**：消费者端 10 分钟封顶后无法恢复、单拍缺会话代际守卫，会让用户"卡在购物中"且同柜机再也开不了门。
3. **数量与单位的静默改写**：商户端补货数量清空变 0（该 SKU 从清单消失）、临时补货无容量上限、采购成本列的单位在两条后端链路相反 —— 都影响真实库存或账面金额。
4. **信息不足的确认面**：争议"按识别清单结案"不展示金额就落账、结算页没有冲正/失败金额桶，商户在看不到钱的情况下点了不可逆动作。

后台方面：上一轮的两项结论**都已修复**（N1 折扣 bps 方向、N2 资金审批空节点回退提交人），本轮增量在 `cc95af23` 新引入的多柜同步异步任务上发现 3 条中危 + 1 条运营风险。

---

## 二、问题统计

| 端 | 🔴 严重 | 🟠 中 | 🟡 低 | ℹ️ 建议 | 合计 |
|---|---|---|---|---|---|
| 消费者小程序（微信）交易链路 | 0 | 3 | 8 | 4 | 15 |
| 消费者小程序 资金账户 + 支付宝端 | 1 | 3 | 8 | 3 | 15 |
| 商户小程序 补货/盘点/设备 | 0 | 7 | 10 | 2 | 19 |
| 商户小程序 资金/采购/争议/团队 | 0 | 3 | 9 | 4 | 16 |
| 后台 + 后端（本轮增量） | 0 | 3 | 1 | 0 | 4 |
| **合计** | **1** | **19** | **36** | **13** | **69** |

严重度口径：🔴 = 上线阻断或可造成真实资损；🟠 = 条件触发的资金/数据错误、安全缺口或可稳定复现的功能失效；🟡 = 体验/一致性/边界缺陷；ℹ️ = 改进建议。

---

## 三、问题总表

### 3.1 支付宝端 + 消费者资金账户（F 系列）

| 编号 | 严重度 | 端 | 结论 | 证据 |
|---|---|---|---|---|
| F-01 | 🔴 待确认 | 支付宝 | 支付宝 `my.getAuthCode` 的码由**小程序应用**签发，服务端 `executeOauthToken(code)` 却用**单值** `properties.appId()`（网页应用）；两者分开配时换 user_id 必失败，前端只显示"无法支付宝授权" | `AlipayOpenApiClient.java:126-128`、`AlipayOauthClient.java:35`、`application.yml:392,413-415`、`consumer-api.ts:703-709` |
| F-02 | 🟠 | 支付宝 | 支付未开通态下，开门准备抽屉把"开通免密"写成推荐（无入口），第二条建议"充值"在 release 按 `alipayPayLive` 隐藏 ⇒ 用户无自助开门路径 | `utils/account.ts:181-184`、`open-prep-drawer.vue:85,117,305`、`recharge.vue:122-127` |
| F-03 | 🟠 | 支付宝 | `build:mp-alipay` 未接 `validate-miniapp-env.mjs`（微信链有），API 基址可在"全绿构建"中落成空串 | `clients/consumer-mp/package.json`、`shared-uni/api-base.ts:12-15` |
| F-04 | 🟠 | 支付宝 | 支付宝余额只能来自运营调账，"申请退余额"表单照常展示，提交必被"可原路退回的充值不足"拒 | `recharge.vue:196-253`、`BalanceRefundService.java:205-215` |
| F-05 | 🟡 | 支付宝 | 退余额确认弹窗在支付宝端仍露出"微信充值"文案 | `recharge.vue:452` |
| F-06 | 🟡 | 支付宝 | "体验充值"固定 `channel:WECHAT`，支付宝端记录被记成微信渠道 | `consumer-api.ts:816-821` |
| F-07 | 🟡 | 支付宝 | 昵称编辑依赖 `my.prompt`，缺失时静默 return 无反馈 | `mine.vue:446-476` |
| F-08 | 🟡 待确认 | 支付宝 | `my.tradePay` 的 fail 一律判未支付并清 pending，与 8000/6002 的"结果未知"口径不一致 | `recharge.ts:251-257,303-308` |
| F-09 | 🟡 | 双端 | 结算渠道过滤单向：支付宝端不剔除 WECHAT 选项，调用方传 other 而非 alipay | `pay-channel.ts:59-63`、`use-order-pay.ts:44-46` |
| F-10 | 🟡 待确认 | 支付宝 | 幂等键熵源依赖 `my.getSecureRandom`，仓库无该 API 存在性核实；缺失退化为 Math.random+时间戳 | `secure-id.ts:70-83` |
| F-11 | 🟡 | 双端 | 活动起止日期用字符串截取（UTC 日段）显示，跨日会差一天 | `marketing/index.vue:320-335` |
| F-12 | 🟡 待确认 | 支付宝 | 分享生命周期未按平台裁剪，微信分享卡逻辑进支付宝包 | `marketing/index.vue:151-158` |
| F-13 | ℹ️ | 支付宝 | 支付宝包静态排除清单只覆盖 `static/payscore` 一项 | `clean-alipay-mp-static-excludes.mjs` |
| F-14 | ℹ️ | 支付宝 | 隐私授权监听只在用户点"同意并继续"时注册 | `privacy-consent.ts:42-50` |
| F-15 | ℹ️ | 支付宝 | 支付宝端隐藏自绘返回键、依赖原生返回，栈底无兜底 | `app-nav-bar.vue:70-72` |

### 3.2 消费者交易链路（C 系列）

| 编号 | 严重度 | 结论 | 证据 |
|---|---|---|---|
| C-01 | 🟠 | 会话轮询单拍缺"会话代际"守卫：迟到旧响应会覆盖新会话状态，finish 分支用**当前** sessionId 配**旧** state 结算/清理 | `index.vue:2656-2682`（同族 `:2358-2385`） |
| C-02 | 🟠 | 轮询 10 分钟封顶后无法恢复：手动刷新同被封顶判据拦截，按钮只挂 `pollError`，页面永久停在"购物中"，同柜机再开门判"购物进行中"，只能杀进程自愈 | `use-session-poll.ts:118-121,149-153`、`index.vue:2686` |
| C-03 | 🟠 | 订单列表 `toSummary` 未过支付流水账本，详情 `toDto` 已过 ⇒ 列表与详情金额/状态可能不一致，"隐藏零元单"随之误判 | `OrderService.java:107-113` vs `:129`、`SettlementOrderSupport.java:347-356` |
| C-04 | 🟡 | 结果页 180s 计时器从 onLoad 起算，与自动刷新窗口（onShow 重置）分离，文案可能与实况相反 | `result.vue:338-345,603-610` |
| C-05 | 🟡 | createSession 在途时"取消开门"按钮整块隐藏，`cancelOpening` 静默 return，最长约 25s 无反馈 | `index.vue:2139-2145`、模板 `:337-349` |
| C-06 | 🟡 | 补缴响应丢失后重试命中 409，前端统一报"支付失败" | `use-order-pay.ts:66-75`、`order-detail.vue:1047-1059` |
| C-07 | 🟡 支付宝 | 演示态购物车把"微信支付分"当自己的支付方式展示 | `index.vue:1161-1171`、`live-cart-sheet.vue:52-58` |
| C-08 | 🟡 | 订单页"扫码购物"直接删 `active_session_id`，内存态未同步 | `orders.vue:672-675` |
| C-09 | 🟡 | 结果页静默刷新 `catch {}` 全吞，401/5xx 长停"账单生成中" | `result.vue:739-752` |
| C-10 | 🟡 | 会话接管串在商品请求后，门已开仍最长 20s 停"正在开门"，期间取消不可用 | `index.vue:1653-1666` |
| C-11 | 🟡 | 商品加载失败只清 products 不清 selected，购物车件数与金额脱节 | `index.vue:1454-1463,2324-2338` |
| C-12 | ℹ️ | 报修页把手机号拼进 description 明码提交 | `report.vue:176-182` |
| C-13 | ℹ️ | 登录成功后 `authPromptVisible` 未复位 | `index.vue:1627-1635` |
| C-14 | ℹ️ | 争议详情每 8s 重拉静态订单 | `dispute/detail.vue:386-420` |
| C-15 | ℹ️ | 订单详情"全额退款"不带 `clientRefundId`，与结果页口径不一致 | `order-detail.vue:1212-1220` |

### 3.3 商户补货/盘点/设备（R 系列）

| 编号 | 严重度 | 结论 | 证据 |
|---|---|---|---|
| R-01 | 🟠 | 补货行数量清空/负数静默落 0，该 SKU 从提交清单消失（后端 delete+rebuild ⇒ 行被物理删） | `ReplenishLinesSection.vue:126-129`、`useReplenishmentFulfillment.ts:346-355`、`ReplenishmentService.java:902-907` |
| R-02 | 🟠 | 临时补货数量前端封 9999、后端只封 1000/5000，无容量比对 ⇒ 可超 capacity 上柜，之后 room 恒 0 | `self-replenish-submit.ts:212-220`、`MerchantReplenishmentService.java:511-528` |
| R-03 | 🟠 | 签到/确认清单/完成不校验任务负责人（仅开门校验）⇒ 同商户其他账号可代办，效率报表失真 | `ReplenishmentService.java:739-787,1063-1091`、`DeviceValidationService.java:214-217` |
| R-04 | 🟠 | 后端"完成"不校验清单已确认，可跳过核对直接入柜 | `ReplenishmentService.java:1063-1091` |
| R-05 | 🟠 | 已完成任务仍渲染可点"确认全部上架"，点击必弹"尚未开门"并再调完成接口 | `replenishment.vue:422-431`、`ReplenishActionDock.vue:3-21` |
| R-06 | 🟠 | 改价乐观锁 version 写回入参本身、永不 +1 ⇒ 409 几乎不触发，并发改价静默覆盖 | `MerchantSkuPricingService.java:349-378` |
| R-07 | 🟠 | 柜机盘点单人即可调账（含清零），与仓库盘点"过账必须换人"不一致 | `MerchantDevicePortalService.java:233-291` |
| R-08 | 🟡 | 门仍开时"再次开门"必然 409，开门无幂等复用 | `replenishment.vue:358-365`、`DeviceValidationService.java:268-284` |
| R-09 | 🟡 待确认 | 签到只比 500m 圆心，不校验定位精度/来源，H5 可伪造坐标 | `useReplenishmentFulfillment.ts:22-50` |
| R-10 | 🟡 | 设备详情在线/门状态只在进页取一次，无 onShow/轮询 | `device-detail.vue:537-553` |
| R-11 | 🟡 | 凭证下载失败回退鉴权相对路径，图片加载不出且无提示 | `replenishment-evidence.ts:17-25` |
| R-12 | 🟡 | "清单已确认"非服务端状态，关掉详情回退到第 3 步 | `useReplenishmentDetail.ts:130` |
| R-13 | 🟡 | AFTER_QTY 配置只当提示，提交口径仍是补充数量 ⇒ 按补后数入口径多补 | `ReplenishLinesSection.vue:107-117` |
| R-14 | 🟡 | 扫码加量被门禁拦下仍提示"已扫 X"成功 | `useReplenishmentScan.ts:173-201` |
| R-15 | 🟡 | 仓库盘点详情"提交待复核"不按 canRequest，页面无 canView 前置 | `warehouse-stocktake.vue:303-334` |
| R-16 | 🟡 | 改价只靠 blur 提交，onShow 重置草稿 ⇒ 未失焦离页即静默丢失 | `pricing.vue:229-231,336-345` |
| R-17 | ℹ️ | self-replenish 首次进入触发两次 loadDraft | `self-replenish.vue:218-220,249-250` |
| R-18 | ℹ️ | 商品采集上传前无本地大小预检 | `jiangyi-capture.vue:284-289` |
| R-19 | 🟡 | 补货任务列表硬顶 100 条无分页，历史单挤掉待办 | `MerchantInventoryPortalService.java:319-324` |

### 3.4 商户资金/采购/争议/团队（M 系列）

| 编号 | 严重度 | 结论 | 证据 |
|---|---|---|---|
| M-1 | 🟠 | `sku_catalog.purchase_cost_cents` 在采购链被当"每件价"（除以 packQty 得每支），在报损/成本链被当"每支价"（直接乘支数）⇒ 账面成本必有一侧错 packQty 倍 | `ProcurementService.java:594-595,631`、`InventoryOpsService.java:135,184`、`purchase.vue:293-298` |
| M-2 | 🟠 | 结算页"已结+待分"恒小于"商户所得"：冲正(VOIDED/REVERSED)与失败(WECHAT_FAILED/FAILED)金额既不计已结也不计待分，页面无此金额桶 | `settlements.vue:66-79,362-379`、`OrderRevenueSplitMapper.xml:41-52` |
| M-3 | 🟠 | 争议"按识别清单结案"确认框不展示清单与金额，前端不传 items 时后端用"识别建议清单"补全并扣款 | `disputes.vue:723-741`、`dispute-list.ts:109-117`、`DisputeService.java:1333-1343,831-837` |
| M-4 | 🟡 | 免单结案(WAIVE)确认文案语义错乱，却是不逆退款唯一确认面 | `dispute-list.ts:113-115` |
| M-5 | 🟡 | 月度结算单固定近 12 个月，不随日期区间变化，与同屏日汇总口径不同 | `settlements.vue:533,171-206`、`MerchantFinanceService.java:551-552` |
| M-6 | 🟡 | 单柜"利润额"未扣流量费(dataFee=0)，说明文字仍写"扣流量费" | `bills.vue:52-73`、`MerchantFinanceService.java:409-437` |
| M-7 | 🟡 | 税号页清空地址/电话服务端不落空（updateById 跳 null），前端已重置基线 ⇒ 假成功；前端 18 位强校验严于后端 | `business-tax.ts:33-63`、`InvoiceService.java:199-209` |
| M-8 | 🟡 | 忘记密码发码区分"未注册/非运营号/已发送"且该分支不要求图形码 ⇒ 可枚举手机号 | `AuthController.java:67-80`、`AuthService.java:139-147` |
| M-9 | 🟡 | 分账失败页签逐页合并两状态源，跨页顺序错乱 | `splits.vue:181-218,319-342` |
| M-10 | 🟡 | 结算明细无请求序号守卫，快速切 Tab 结果串页 | `settlement-detail.vue:144-208` |
| M-11 | 🟡 | 团队"重置密码"无二次确认（影响他人凭证的不可逆动作） | `team.vue:151-157` |
| M-12 | 🟡 | 备货汇总单位缺省回落"件"，其他备货页回落"支" ⇒ 数量含义放大 packQty 倍 | `prep-summary.vue:135` |
| M-13 | ℹ️ | 批量备货页注释与实现相反 | `prep-generate.vue:88-99` |
| M-14 | ℹ️ | 线长钱包页无前端权限门，与商户钱包页不一致 | `line-wallet.vue:1-19` |
| M-15 | ℹ️ | 备货清单多页导出中途失败不提示已存页 | `prep-summary.vue:379-408` |
| M-16 | ℹ️ | 采购明细把目录采购价标成"成本"，与"1 件=N 支"同屏无单位标注，放大 M-1 误读 | `purchase.vue:57-67` |

### 3.5 后台 + 后端增量（B 系列，均为 `cc95af23` 引入）

| 编号 | 严重度 | 结论 | 证据 |
|---|---|---|---|
| B-1 | 🟠 | 多柜同步上架任务状态只存内存 `ConcurrentHashMap`：多实例/滚动部署后轮询落空(404)，前端 3 次失败报错，而提交动作已真实下发到柜机 ⇒ 运营会重复提交 | `JiangyiMultiShelfService.java`（`jobs`/`getShelfJob`）、`JiangyiMultiShelfDialog.vue:147-180` |
| B-2 | 🟠 | 任务在**单线程**执行器串行且无超时：任一柜机厂商接口 hang 会阻塞后续所有多柜任务（含其他运营的） | `JiangyiMultiShelfService.java`（`newJobExecutor`/`runShelfJob`） |
| B-3 | 🟠 | `pruneJobs` 只清 COMPLETED；达到 50 上限时也只删 completed ⇒ 卡在 RUNNING 的任务永不回收，上限失效 | `JiangyiMultiShelfService.java`（`pruneJobs`） |
| B-4 | 🟠 运营 | 支付宝审核壳与消费者支付宝端使用**同一 appid** `2021007118617439`：真实端一旦发布上线会覆盖壳的线上版本，芝麻先享守约页(`pages/orders/orders`)失效 | `clients/alipay-mp-shell/mini.project.json`、`clients/consumer-mp/.env.development.local`、`docs/PROJECT_KNOWLEDGE.md:1048` |

---

## 四、中危以上问题详述

### 4.1 F-01（🔴 待确认·上线阻断）：支付宝 oauth 用错 app_id

**事实**：客户端 `my.getAuthCode({scopes:'auth_base'})` 拿到的 code 由**小程序应用**（`ALIPAY_MP_APP_ID=2021007118617439`）签发；服务端 `AlipayOauthClient:35` → `AlipayOpenApiClient:126-128` 固定用 `properties.appId()`，即 `ALIPAY_APP_ID`。而 `infra/docker-compose.apps.yml:246-248` 明确写"网页应用 2021007112617393 的 wap.pay"与"小程序应用不是同一个，密钥可共用"。

**触发条件与影响**：若部署按注释把两者分开配（`ALIPAY_APP_ID`=网页应用），则 `alipay.system.oauth.token` 必然拒绝小程序 code → `consumer-api.ts:703-709` 把异常吞成 `false`，登录页只显示"当前环境无法支付宝授权"，支付宝端无法建档、无法开门。若部署把 `ALIPAY_APP_ID` 也设成小程序 appid，则 oauth 通了，但 wap.pay 用的是另一套应用，需另行验证。

**为什么定"待确认"**：仓库里没有部署实际 env 值；`docs/ALIPAY_PAYMENT_AUDIT_2026-11-28.md:226` 又建议"ALIPAY_APP_ID 填小程序 AppID"，与注释口径相反。**这是两端口径互相矛盾的配置项**，不是纯代码 bug。

**修复方向**：① 让 oauth 显式使用 `AlipayMiniProperties.appId()`（新增 `executeOauthToken(appId, privateKey, code)` 的调用方传小程序 appId），与 wap 支付解耦；② 上线前用体验版真机跑一次"扫码→登录→建档"，把部署 env 取值写进上线清单；③ `consumer-api.ts` 的 `catch { return false; }` 至少要上报一次可诊断的失败原因（现在是静默吞）。

### 4.2 F-02 / F-03 / F-04（支付宝端可用性与构建闸）

- **F-02**：支付产品未开通时，`account.ts:181-184` 返回"请开通支付宝免密代扣（推荐）"，但全端没有签约入口（仅 H5 有）；同一抽屉 `:305` 又写"暂未开通"；第二条"充值"在 release 按 `alipayPayLive` 隐藏。新账号余额 0 → 开门前置 412。**修复**：把文案改成"请联系现场运营协助开门"的确定性兜底，并去掉"推荐"；或开放运营调账入口给白名单账号。
- **F-03**：`build:mp-alipay` 链没有 `validate-miniapp-env.mjs`。`.env.production.local` 被 gitignore，CI 未注入 `VITE_API_BASE_URL` 时 `api-base.ts` 得空串，构建全绿但请求全废，症状会被误判成"域名白名单没配"。**修复**：把该脚本接进 alipay 构建链，release 缺基址直接红。
- **F-04**：支付宝余额只能来自 `ADMIN_ADJUST`，没有充值腿 ⇒ `BalanceRefundService` 的"可原路退回的充值不足"必拒。表单照常展示等于给用户一个必然失败的入口。**修复**：支付宝端按渠道隐藏"申请退余额"，或允许按 ADMIN_ADJUST 原路退回运营调账。

### 4.3 C-01 / C-02（消费者"卡在购物中"）

- **C-02 可复现路径**：`use-session-poll.ts:118-121` 到达 `SESSION_POLL_MAX_DURATION_MS`(10min) 后停止轮询并置 `pollError`；`:149-153` 的手动刷新同样先判封顶直接返回；模板 `:330` 的刷新按钮只挂在 `pollError` 上，而封顶不置该变量 ⇒ **页面上没有任何恢复入口**。此时本地 `active_session_id`/内存会话仍在，同柜机再次开门被后端判"购物进行中"。用户唯一出路是杀掉小程序。
- **C-01**：`index.vue:2656-2682` 的轮询回调没有"本次请求对应的 sessionId 是否仍是当前会话"的守卫；`finish` 分支用**当前** `sessionId` 搭配**旧** `state` 去结算/清理，最坏情况是把新开门会话的本地指针清掉、关门不再被识别。
- **修复方向**：C-02 在封顶时置一个独立的 `pollExpired` 并渲染"继续等待 / 去订单页"按钮，或允许再次开门；C-01 每个响应先比对 `sessionId === activeSessionId.value` 再落状态，finish 分支的 sessionId 取自响应而非当前值。

### 4.4 C-03（列表与详情金额口径不一致）

`OrderService.toSummary:107-113` 调 `assemble(...)`，`getMyOrder:129` 走 `settlementService.getOrderBySession` → `toDto` → `applyPaymentLedger`（`SettlementOrderSupport:347-356`）。即**列表不过支付流水账本，详情过**。结果是部分退款/补缴场景下列表可能仍显示"已完成/原实付"，"隐藏零元单"也会把已退单误判。漂移幅度取决于线上是否存在"订单状态未同步但流水已变"的数据，**需用真实数据确认**。修复在后端：`toSummary` 补账本，且要批量聚合避免 N+1。

### 4.5 R-01 / R-02 / R-03（补货数量与归属）

- **R-01（已复核源码，成立）**：`ReplenishLinesSection.vue:126-129` 的注释写"空值回落到当前数量，不写入 0"，实现是 `Number(e.detail.value)` —— `Number('')` = `0`，`Number.isFinite(0)` 为真，于是把 0 交给 `setLineQty`；`setLineQty` 只挡 `!Number.isFinite`，`Math.max(0, 0)` 仍为 0。后端 `ReplenishmentService:902-907` 先 `deleteByTaskIdAndAppliedFalse` 再按入参重建 ⇒ 该行被物理删除。**实物已上柜、账面不动**。修复：空串/非法值显式 `return`，负数钳到当前值而不是 0，并在提交前做"行数减少"的二次确认。
- **R-02**：临时补货只封单笔 9999、单品 1000、同 SKU 5000，**没有一条与 `device_sku_inventory.capacity` 比对**；完成后 `doAddRestock` 只累加。结果 `quantity > capacity`，此后 `room` 恒 0，该 SKU 正规补货永久"台账已满"。修复：临时补货复用 `assertDoorCabinetHeadroom` 同源校验。
- **R-03**：`requireScopedTask` 只判权限+功能包，签到/完成均无 assignee 判据（只有开门有）。任务列表又按设备范围返回、不按 assignee 过滤 ⇒ B 账号可代办 A 的任务，签到坐标/改量/完成都记在 B 名下。修复：签到与完成统一加 `assignee == operator || 管理员` 判据。

### 4.6 R-06（改价乐观锁失效）

`MerchantSkuPricingService:349-378` 的 `version` 写回的是**入参里的 version**，不是"读到的 version + 1"，所以 CAS 永不失败。并发改价（小程序 + 后台）静默后写覆盖。修复：`update ... set version = version + 1 where version = #{expected}`，命中 0 行即 409。

### 4.7 M-1（`purchase_cost_cents` 单位相反）

**已复核**：
- 采购侧（`ProcurementService:594-595`）注释明确"unitCostCents 为**每件**成本，除以件装数得每支"；收货入账用 `unitCostPerPiece`；供应商应付 `= deltaCases * unitCostCents`（`:631`）。
- 报损侧（`InventoryOpsService:135,184`）直接 `purchaseCostCents * quantity`，而 `quantity` 以**支**计 ⇒ 若该列是每件价，报损成本被高估 packQty 倍。
- 订单行 `unit_cost_cents` 是收货时按支写入的快照（`receivePurchaseStock` 传 `unitCostPerPiece`），因此 `CabinetOrderLineMapper:363` 的 `quantity × unit_cost_cents` **是自洽的**，不在此问题范围内。

**结论**：矛盾在 `sku_catalog.purchase_cost_cents` 这一列的语义。**修复前必须先定口径**（建议：`purchase_cost_cents` 只定义"每件价"，另加 `unit_cost_cents` 派生每支），否则两个方向都会改动真实金额。这是本报告唯一一条"不能由工程单方面决定"的问题。

### 4.8 M-2 / M-3（商户看不到钱的确认面）

- **M-2**：`OrderRevenueSplitMapper.xml:41-52` 已结集合为 SUCCESS/SETTLED/LEDGER_ONLY，待分集合为 PENDING/ACCRUED/WECHAT_SUBMITTED/SUBMITTED；VOIDED/REVERSED/WECHAT_FAILED/FAILED **两边都不在**，但金额仍计入 gross/merchant。前端只展示两个桶和失败**笔数**，于是"已结+待分 ≠ 商户所得"且无解释。修复：加"已冲正""失败"两个金额桶，或在页脚给守恒公式。
- **M-3**：`disputes.vue:723-741` 的确认框只有"确认按识别清单结案？"，不渲染 items 与金额；`DisputeService:1335-1343` 在 `items` 为空时**自动用识别建议清单补全**，`:831-837` 真实扣款。识别结果正是争议对象 ⇒ 商户在看不到金额的情况下点了不可逆扣款。修复：确认框必须展示将被确认的行与合计金额，并要求显式回传 items。

### 4.9 B-1 ~ B-4（后台增量）

- **B-1**：`jobs` 是进程内 `ConcurrentHashMap`。`docs/CLUSTER_READINESS.md` 存在说明集群/滚动部署是既定路线 ⇒ 提交落到实例 A、轮询落到实例 B 即 404；前端 `jobFailCount>=3` 停止轮询并报错（`JiangyiMultiShelfDialog.vue:147-180`），而**已下发到柜机的提交不会回滚**，运营看到"失败"会再点一次。修复：任务状态落 Redis/DB，或至少按实例粘性 + 失败时提示"任务可能已提交，请到柜机核实"。
- **B-2**：`newJobExecutor` 是单线程，`runShelfJob` 内逐柜调 `restockService.preview/submit`，无超时。任一柜机接口 hang ⇒ 后续所有任务（含其他运营的）永久排队。修复：单任务超时 + 线程池化（按柜机串行、跨任务并行）。
- **B-3**：`pruneJobs` 仅清 COMPLETED，且到达 50 上限时也只删 completed ⇒ 全为 RUNNING 时继续增长。修复：对 RUNNING 加 `createdAtMs` 超时强制标记 FAILED 后再回收。
- **B-4**：壳与真实端共用 appid。支付宝小程序一 appid 只有一条线上版本线，真实端发布后壳的两个页面（about/orders）不复存在，芝麻先享守约链接失效。修复：给真实端单独申请小程序 appid，或把守约页并入真实端后再下线壳，并在上线清单里写明顺序。

---

## 五、跨端共性问题

1. **共享请求层的错误语义被上层压平**：`request.ts` 已能区分 401/403/业务码/超时，但多处 `catch { return false }` / `catch {}`（`consumer-api.ts:703-709`、`result.vue:739-752`、`recharge.ts:251-257`）把可诊断信息丢掉，用户只看到"失败"。建议统一一个 `reportApiFailure` 口径。
2. **UTC vs 本地时间**：F-11（活动日期字符串截取）、M-5（月度结算窗口）都是同类问题；后端 mapper 已大量使用 `AT TIME ZONE 'Asia/Shanghai'`（`CabinetOrderLineMapper.xml` 注释详述过这个坑），前端展示侧还没对齐。
3. **"确认面信息不足"反复出现**：M-3（争议结案）、M-11（团队重置密码）、R-05（已完成任务仍可点确认）都是"不可逆动作只给一句标题式确认"。建议把金额/影响行数/对象纳入统一确认组件。
4. **前后端同一字段两种单位**：M-1（采购成本）、M-12（备货单位"件/支"）、F-06（充值渠道）都是"字段语义靠注释维持"。建议在契约层（`shared-types`/DTO）把单位写进字段名。
5. **异步任务的内存态**：B-1~B-3 是新引入的模式问题，与项目已有的"先锁后事务、CAS、稳定幂等键"纪律不一致。

---

## 六、修复优先级建议

| 优先级 | 条目 | 理由 |
|---|---|---|
| P0（本周） | F-01 核实并修正 appid 选择；F-03 构建闸；B-1/B-2 异步任务可用性 | 直接决定支付宝端能否上线、后台新功能会不会"看着成功其实已重复提交" |
| P0（本周） | C-02 封顶后恢复入口；C-01 会话代际守卫 | 可稳定复现的"卡死"，影响线下真实开门 |
| P1（两周） | R-01/R-02/R-03/R-06、M-1 定口径、M-2/M-3 | 真实库存与账面金额，且修复面清楚 |
| P1 | B-4 支付宝 appid 拆分（上线顺序问题） | 一旦真实端发布就触发，属不可逆的运营事故 |
| P2 | C-03（后端补账本）、F-02/F-04（支付宝可用性文案与入口）、R-04/R-05/R-07 | 需要一点产品决策或后端改动 |
| P3 | 其余 🟡 / ℹ️ | 体验、一致性、边界 |

---

## 七、未覆盖与待确认

- **未做运行期验证**：本轮全部为静态审查，未跑构建、未跑单测、未连真机/模拟器。以下需真机确认：`my.tradePay` 的 fail 时序（F-08）、`my.getSecureRandom` 是否存在（F-10）、支付宝分享生命周期（F-12）、微信支付分回跳、live-cart 生产方。
- **待确认的部署取值**：`ALIPAY_APP_ID` 与 `ALIPAY_MP_APP_ID` 实际是否分开配（F-01）；设备坐标基准 gcj02/wgs84（R-09）；H5 构建是否对客（R-09 定级）。
- **需产品/运营定口径**：`purchase_cost_cents` 的权威单位（M-1）；C-02 封顶后的产品口径（允许再开门 vs 引导去订单页）；C-03 列表金额是否要实时过账本。
- **未深入**：`device-service` 开门指令去重、`edge/device-simulator`、视觉识别链路（`jiangyi-gateway` 端侧推理）、admin-vue 全部视觉与交互细节（已在 12-18 报告覆盖，本轮只做增量）。

---

## 八、附录：子报告与证据索引

| 报告 | 覆盖范围 | 条目 |
|---|---|---|
| `.dumate/review/consumer-trade.md` | 消费者交易主链路（index/result/order-detail/orders/dispute + composables + utils） | C-01 ~ C-15 + 已回收 6 项 |
| `.dumate/review/consumer-fund-alipay.md` | 消费者登录/充值/余额/提现/券/积分/营销 + **支付宝端 25 个条件编译文件全覆盖** | F-01 ~ F-15 + 条件编译核对表 + 平台能力缺口表 |
| `.dumate/review/merchant-replenishment.md` | 商户补货/临时补货/柜机盘点/仓库盘点/设备/定价/采集 | R-01 ~ R-19 + 已回收 11 项 |
| `.dumate/review/merchant-money.md` | 商户结算/分账/账单/钱包/税务/采购/备货单/争议/团队/登录 | M-01 ~ M-16 + 已回收 12 项 |
| `代码审查报告-AI-Cabinet-后台-2026-12-18.md` | 后台 + 后端全模块（上一轮） | N1、N2（**均已修复**）+ 低危项 |

**复核记录（主审本轮亲自回读源码确认）**：
- N1 已修：`clients/admin-vue/src/utils/display.ts:148-157`；N2 已修：`ApprovalWorkflowService.java:66-72`。
- 密码类入口同族对齐：`AuthService:252/283`、`MerchantTeamAdminService:223/263`、`OpsRbacService:597/631` 均先 bump 会话纪元再改密。
- `FundBillService.prorateCents` 用 BigInteger 交叉相乘，方向与 `Math.round` 一致 —— 已回收为正确。
- F-01：`AlipayOauthClient:35` 唯一的 oauth 调用点是单值 appId 重载，确认代码层存在选择缺陷（非子代理臆测）。
- M-1：`ProcurementService` 与 `InventoryOpsService` 对同一列的单位相反，确认；`CabinetOrderLineMapper` 的订单行成本快照不在此问题内（修正子代理原表述）。
- R-01：`Number('')`=`0` 通过 `Number.isFinite` 守卫，确认可复现。

---

*本报告由主审合并四条模块线结论，并对 F-01/M-1/R-01/C-03/B 系列回读源码复核后定稿。*
