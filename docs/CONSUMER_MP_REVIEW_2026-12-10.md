# 消费者小程序（微信 / 支付宝同源）审查与 P0+P1+P2+P3 修复 · 2026-12-10

审查对象：`clients/consumer-mp`（`@aicabinet/consumer-mp`）——同一套源码构建微信 `mp-weixin` 与支付宝 `mp-alipay` 两端产物。
范围外：`clients/alipay-mp-shell`（芝麻先享审核载体，用户已澄清非本次对象）、`clients/merchant-mp`、`clients/admin-vue`；后端仅在判断客户端行为是否成立时回读（`AuthService`、`ConsumerNotificationController`）。

方法：**只读静态审查**（逐文件通读主链路脚本 + 共享请求层/轮询壳），关键结论回读后端实现交叉验证。**本轮无真机/模拟器实测，无画面证据。**

## 1. 结论

代码整体成熟度高：平台裁剪用 `#ifdef` 成对处理、资金口径收敛在 `money-ui-contracts`、错误态分型统一、37→39 个单测文件、无 `TODO/any/console.log` 残留。本轮问题集中在三类：

1. 登录后的**隐式身份切换**（P0，唯一涉及资金可见性）；
2. 轮询调度壳的**并发边界**（P1，可让核心购物流程卡死且无自救入口）;
3. 支付宝端缺少与微信端**对称的收口**（P1×2；微信端 2026-12-09 F5 做了归一，支付宝端没有对应动作）。

共定位 **1 项 P0、3 项 P1、6 项 P2、6 项 P3**。P0 + P1 四项先行落地（§2），随后 P2/P3 十二项全部修复（§4）。

## 2. 本轮修复（已落地）

| 项 | 级别 | 问题 | 根因与证据 | 修复 | 验证 |
|---|---|---|---|---|---|
| F1 | P0 | 手机号登录后被静默切号 | `login.vue` 的 `performPhoneLogin` 成功后无条件调 `bindWeixinIfPossible()` → `consumerWxLogin(wxCode)`（**不带 phoneCode**）。后端 `AuthService.loginOrCreateByOpenId(openId, null)`：openid 已存在 ⇒ 返回该 openid 账号 token；不存在 ⇒ `createWxConsumer` 新建游客号。`applyTokenSession` 随即覆盖 `consumer_token`/`consumer_user_id` ⇒ 有余额/订单的手机号账号被换成另一个账号，异常被 `catch {}` 吞掉 | 删除整段静默绑定（客户端只带 code 做不到「绑定」，只会「切号」；手机号与 openid 的关联由 `onWxPhoneLogin` 的 `phoneCode` → `bindAuthorizedPhone` 完成） | 新增 `src/pages/login/login-phone-login.test.ts`（3 例源码契约：不得定义/调用该函数、`performPhoneLogin` 内无微信登录、微信一键登录路径仍在位） |
| F2 | P1 | 会话轮询会被手动刷新打死 | `use-session-poll.ts`：`scheduleLoop` 在 `tickPoll` 返回 `false` 时直接 `return`，而 `pollInFlight` 去重跳过正是返回 `false`；`refreshSessionNow` 与在途 tick 并发一次，循环退出且**无人重启** ⇒ 关门永不识别、不弹账单。同时 `refreshSessionNow` 被跳过时仍弹「状态已更新」（假绿） | `tickPoll` 改三态返回（`ran`/`skipped`/`stopped`）：`skipped` 时循环**继续**；新增 `pollGeneration` 代数互斥防双循环；成功 toast 只在真正跑了一拍时弹 | `use-session-poll.test.ts` +3 例（并发刷新后循环仍在跑 / 被跳过不弹成功 / 连续 start 只保留一个循环）。已用「还原旧判据」实验确认这两例对旧行为**判红**（`expected 2 to be greater than 3`、`spy 实际被调用 1 次`），对修复后判绿 |
| F3 | P1 | 支付宝端入口渠道未做对称归一 | `resolveEntryChannelForUi` 只在 `platform==='weixin'` 收口；支付宝端原样透传扫码渠道。`parseCabinetScan` 对 `weixin://`/`servicewechat.com`/带 `channel=WECHAT` 的链接返回 `WECHAT` ⇒ 支付宝端：上送后端渠道错；抽屉 `showWechatSign` 被 `#ifndef MP-ALIPAY` 裁掉、`showAlipaySign` 又因渠道非 ALIPAY 为假 ⇒ **一个签约按钮都没有**；`payReadyHint` 露出「微信支付分」（违反本项目跨端品牌口径） | `resolveEntryChannelForUi` 增加 `alipay` 平台分支（WECHAT→ALIPAY）；`index.vue` 的 `uiPlatform` 按编译期常量分三档；抽屉 `entryChannel` computed 在支付宝端不再信任 props（第二道保险） | `account.test.ts` +2 例（支付宝端归一 / 两端互不越界），32 例全绿 |
| F4 | P1 | 支付宝小程序内充值成功后不刷新余额（可致重复充值） | `runAlipayMiniRecharge` 是 `my.tradePay` + `pollRechargePaid` **轮询到 PAID 之后**才返回 `mode:'live'`；但抽屉/我的/充值页三处仍按「H5 跳收银台、到账靠异步通知」处理：提示「已跳转支付宝」后直接 `return`，不刷新账户 ⇒ 抽屉 `payReady` 仍 false，用户会再点一次 | `runAlipayRecharge` 返回值新增 `settled: boolean`（MP 内恒 true）；三处调用方按「已到账」刷新 account/余额/记录并给正确文案 | 新增 `src/utils/recharge.test.ts`（4 例：live settled / mock settled / 用户取消清 pending / 轮询 CANCELLED 抛错） |

### 验证汇总（修复后实跑）

- `npx vue-tsc --noEmit`：exit 0
- `npx vitest run`（consumer-mp）：**39 文件 / 275 例全绿**（本轮前 37 文件 / 263 例）
- 门禁：`check-consumer-endpoints` 0、`check-mp-defect-classes` 0（295 文件 × 20 类零命中）、`check-mp-a11y-coverage` 0（437/437、34/34）、`check-alipay-mp-wiring` 0、`check-alipay-mp-leak` 0、`check-mp-template-comments` 0、`check-mp-css-token-fallback` 0、`check-consumer-template-and-tx-scope` 0、`check-mp-unit-tests-wired` 0（consumer-mp 39 个测试文件）、`check-shopping-action-bar` 0、`check-mp-touch-target-ratchet` 0（小热区 0/0、不可验 261/261）

## 3. 未落地（已拍板）

**F2 的第三步「恢复 live 购物态兜底入口」——用户 2026-12-10 拍板：不恢复。**

计划里写的是在 `HomeCartBar` 恢复一行小字「关门后没出账单？」（复用 `onLiveNeedHelp`）。实测与既有门禁冲突：

- `scripts/check-shopping-action-bar.mjs` 把 2026-12-08 用户拍板的删除**反向钉死**：源码出现「刷新状态」/「未出账单？」即判红（`aria-label` 命中「刷新状态」），且该门禁还禁止 `HomeCartBar` 出现裸色值回退（`var(--text-muted, #5f6b66)` 命中）。
- 「购物页常驻求助/刷新入口」是用户 12-08 明确删掉的（当时的判据是「轮询本就自动刷新」）。

现状：改动已回退，`HomeCartBar.vue` 与 HEAD 逐字节一致，门禁转绿。F2 的**根因**（循环被并发刷新打死）已修——循环现在只会在「无会话 / 时长封顶 / 鉴权失效」时退出，不再因一次并发刷新停摆。

## 3.1 双端产物（已重建，含 P2/P3 批）

| 产物 | 结果 |
|---|---|
| `dist/build/mp-weixin` | `build:mp-weixin` 全链绿：`check-mp-scoped-hash` OK、`inject-miniapp-env` release（appid `wx6dacefb3671de630`、urlCheck=true）、`mark-mp-build-kind` release（`2026-12-10T08:14:17Z`）、`check-mp-release-bundle` OK；1.5M |
| `dist/build/mp-alipay` | `build:mp-alipay` 全链绿：`inject-alipay-mp-env` release（appid `2021007118617439`）、`mark-mp-build-kind` release（`2026-12-10T08:14:55Z`）、`check-mp-release-bundle` OK、`check-alipay-mp-leak` OK（36 个 .axml + app.json 零竞品字样泄漏）；1.6M |

产物已与 P2/P3 修复后的源码同批。重建后抽检：两端 `result.js` 含「去支付」、`orders.js` 含「支付中…」与「已自动翻到第」、`index.js` 含「需要相机权限」、`orders.wxml/axml` 含 `pay-cta`。

✅ 已收口（2026-12-10 续）：`mine.vue` 的微信副标题从「运行时三元」改为**条件编译赋值**，支付宝产物里连字面量都不存在（重建后实测：`mp-alipay/pages/mine/mine.js` 中「微信登录 · 可扫码开门」= 0 处、中性文案 1 处；微信包仍保留原文案 1 处）。用赋值而非两个 `return`，避免给 `vue-tsc` 造不可达代码告警。

⚠️ 同形态残留（未处理，判断为可接受）：`login.js`（3 处）、`index.js`、`open-prep-drawer.js`、`utils/account.js`、`feedback.js` 里仍有 `isMpAlipay ? 支付宝文案 : 微信文案` 的运行时三元 ⇒ 微信字面量仍在支付宝包内，但**运行时恒不渲染**；`check-alipay-mp-leak` 只扫 `.axml` + `app.json`（绿）。政策/帮助页里同时提及两端渠道的文案（如「微信/支付宝渠道退款」）属正当表述。

## 4. P2/P3 批次（2026-12-10 续修，12 项全部落地）

上一轮登记的 6 项 P2 + 6 项 P3 已全部修复；下表为落地形态与验证。

### P2（6 项）

| 项 | 问题 | 修复 | 验证 |
|---|---|---|---|
| P2-1 | 开通微信支付分后抽屉不刷新（`openBusinessView` 之后**立刻**拉 account，授权页未确认 ⇒ 必然旧态） | 抽屉新增 `waitPayScoreSettled()`（6 × 1.5s 短轮询，就绪即停）+ `refreshAccount()`；不再在拉起授权页后立刻拉；首页 `onShow` 在抽屉可见时调 `refreshPrepAccount()`（prepAccount → props 同步进抽屉）作双保险 | `vue-tsc` 绿；抽屉/首页改动未新增可点类（热区棘轮 261/261 未动） |
| P2-2 | 待支付单无「去支付」：结果页只有返回本柜/查看订单/帮助，订单卡只有「查看详情」，而 toast 已提示「待支付 ¥x」 | 新增 `src/composables/use-order-pay.ts`：**与订单详情页同源**——开关 `consumer.pay_channel_select.enabled` 关（fail-closed）或可用渠道 < 2 ⇒ 直接 `payOrder(orderId)`；开关开且 ≥2 渠道 ⇒ 不替用户选渠道，跳订单详情页（渠道选择弹层只保留一处）。结果页加主按钮、订单卡加「去支付」（整卡仍可点进详情） | 新增 `use-order-pay.test.ts` 6 例（开关关直付 / 两渠道不扣款 / 单渠道直付 / 账号取不到退回直付 / 失败不回调 / 在途幂等）；热区按「视觉小字 + 伪元素负 inset」扩到 88rpx |
| P2-3 | `prepAccount` 仅在「未就绪」分支赋值 ⇒ 已开通免密的用户永远看不到支付分标签与正确支付方式文案 | `ensureCanOpenDoor` 改为**无条件**赋值 `prepAccount`（就绪分支也赋） | `vue-tsc` 绿；标签/文案同源读 `prepAccount` |
| P2-4 | 订单筛选是「已加载 20 条内过滤」，消息中心「待支付」深链可能落到空列表 | `orders.vue` 新增 `ensureFilteredMatchesLoaded()`：命中为空且还有下一页时自动续页（上限 10 页，防整库拉完），筛选/时间/零元/关键字变化与加载结束后各判一次；到上限仍未命中时空态文案改为说明「已自动翻到第 N 页仍未命中」 | `vue-tsc` 绿；`check-mp-defect-classes`（含 A 分页死锁 / H 翻页污染）零命中 |
| P2-5 | 支付宝 `tradePay` 8000（处理中）/6002（网络异常）被当失败清 pending，失去自动到账兜底 | `invokeAlipayTradePay` 返回值改为 `paid / pending / cancelled / failed`：8000/6002 ⇒ `pending`（保留 pending 走轮询兜底，轮询超时不清 pending，由 `resumePendingRechargeIfAny` 接着确认）；6001 取消与 `fail` 回调仍清 pending 抛错 | `recharge.test.ts` +3 例（8000 轮询期间 pending 仍在 / 6002 走轮询 / fail 回调仍清 pending） |
| P2-6 | 扫码失败原因被丢弃（仍在用 `safeScanCode`）⇒ 相机权限被拒只提示「扫码取消或失败」 | `onScan` 改用 `safeScanCodeWithReason` + `scanCodeErrorMessage`；`denied` 时弹「去设置 / 手动输入」（口径与 `showSubscribeRejectGuide` 同族：有 `uni.openSetting` 才给「去设置」），`unsupported`/H5 落手动输入 | `safe-uni-call.test.ts` 既有判据在位；`vue-tsc` 绿 |

### P3（6 项）

| 项 | 问题 | 修复 | 验证 |
|---|---|---|---|
| P3-1 | 支付宝端也请求 `wechatOfficialStatus`（`Promise.all` 6 个请求，任一失败整页失败） | 声明一次 + `#ifdef MP-WEIXIN` 内赋值，支付宝端传 `Promise.resolve(null)` | `vue-tsc` 绿（双声明会 TS2451，故用条件编译内赋值） |
| P3-2 | `partial_refund_request:<orderId>` storage 只在退款成功后清（只增不减） | 改「有界索引」：只保留最近 20 个订单的键，超出按最早写入淘汰；首次访问顺手扫掉历史孤儿键 | `vue-tsc` 绿；幂等语义不变（同一次按行退款意图仍复用同一个键） |
| P3-3 | 小程序端无 `crypto` 全局 ⇒ `secureRandomToken` 走时间戳兜底（幂等键可预测/同毫秒碰撞） | 模块加载时预取平台 CSPRNG 池（微信 `wx.getRandomValues` / 支付宝 `my.getSecureRandom`），同步取用、不足时异步补池；池未就绪才落时间戳兜底 | `secure-id.test.ts` +3 例（微信池 / 支付宝池 / 平台接口 fail 仍兜底）；另修掉本项遗留的 `vue-tsc` TS2322（`pool` 显式标注 `Uint8Array`） |
| P3-4 | 支付宝端可能露出「微信登录 · 可扫码开门」 | 支付宝端改中性文案「已登录 · 可扫码开门」（账号可能是微信建档后迁移过来的，写哪个渠道名都不对） | `check-alipay-mp-leak` / `check-mp-payscore-copywriting` 绿 |
| P3-5 | `showDeviceCatalog` 失败后仍停在购物页空态并继续轮询；`markOpenFailed` 未清 products | 失败且无进行中会话时回退落地页（清 scanned/deviceId/名称/状态/商品 + `stopDevicePoll()`）；`markOpenFailed` 同步清商品与目录筛选 | `vue-tsc` 绿 |
| P3-6 | live 模式商品卡仍可点且带 `role="button"`/「选择 X」，无可见反馈 | 新增 `productCellInteractive`（仅 mock 演示态可点）：不可点时不给 `role`/`aria-label`，`addProduct`/`removeProduct` 直接短路 | `check-mp-a11y-coverage` 439/439、34/34 |

### 验证汇总（本批修复后实跑）

- `npx vue-tsc --noEmit`：exit 0（含修掉 P3-3 遗留的 TS2322）
- `npx vitest run`（consumer-mp）：**40 文件 / 287 例全绿**（本批前 39 文件 / 278 例）
- 门禁全绿：`check-consumer-endpoints`、`check-mp-defect-classes`（297 文件 × 20 类零命中）、`check-mp-a11y-coverage`（439/439、34/34）、`check-alipay-mp-wiring`、`check-alipay-mp-leak`、`check-mp-template-comments`、`check-mp-css-token-fallback`、`check-consumer-template-and-tx-scope`、`check-mp-unit-tests-wired`（consumer-mp 40 个测试文件）、`check-shopping-action-bar`、`check-mp-touch-target-ratchet`（小热区 0/0、不可验 261/261）、`check-ui-spacing-ratchet`、`check-mp-emoji-icon`、`check-mp-payscore-copywriting`、`check-mp-pull-refresh`、`check-consumer-mp-extract-leftover`、`check-no-inline-money-math`、`check-money-yuan-prefix`、`check-ui-review-202612-contracts`
- `check-ui-barehex-ratchet`：该门禁**在 HEAD（a752df8d）即已红**（mp.hex6 195<199、mp.hex3 7<8，属「存量已减但未锁进基线」，已用 `git worktree` 在干净 HEAD 上复现，与本批改动无关）。2026-12-10 按门禁自身要求**重冻结基线**（mp hex6 199→195、hex3 8→7，脚本内已注明实测来源）⇒ 现为绿（全部指标恰好等于冻结基线）；`check-audit-gates-wiring` 同跑绿。

## 5. 未覆盖与限制

- 未在微信/支付宝开发者工具做真机或模拟器实测；F1–F4 与本批 P2/P3 的端上表现（抽屉按钮、余额刷新、支付分授权返回、扫码权限引导、去支付入口）均需真机复测确认。
- 双端产物已随本批重建（见 §3.1，`2026-12-10T08:14`）；**重建只证明「产物 = 当前源码」**，不等于端上行为已验证。
- 支付宝支付/充值链路因平台资质未开通，未实测；服务端接口行为不在本次客户端范围。

## 6. 真机复测清单（本轮全部结论均为源码级 + 产物级，无端上证据）

按下列顺序走，每条记录：**端（微信 / 支付宝）+ 基础库版本 + 截图 + 是否与预期一致**。
产物入口：`clients/consumer-mp/dist/build/mp-weixin`、`dist/build/mp-alipay`（`release`，2026-12-10T22:05 重建；§30 已抽检确认 §27 / §29 改动进包）。

| # | 复测点 | 操作 | 预期 | 对应项 |
|---|---|---|---|---|
| 1 | 登录不切号 | 微信端用**有余额/有订单**的手机号登录（短信或密码） | 登录后「我的」余额、订单与登录前账号一致；不出现被换成另一个账号的静默切号；微信一键登录入口仍在 | F1（P0） |
| 2 | 扫码失败分型 | ① 拒绝相机权限后点扫码；② 扫码中途取消；③ H5/不支持环境 | ① 弹「需要相机权限 / 去设置 / 手动输入」；② 提示「已取消扫码」；③ 落手动输入柜机编号 | P2-6 |
| 3 | 支付分授权返回 | 微信端在抽屉点「开通微信支付分」→ 在授权页确认后返回 | 抽屉自动刷新为已就绪并关闭（不再停在未就绪、不需重复点）；最多约 9s 内生效 | P2-1 |
| 4 | 支付宝端渠道收口 | 支付宝端扫带 `channel=WECHAT` 的码 / `weixin://` 链接 | 抽屉出现支付宝**充值**按钮与「支付宝免密（芝麻先享）暂未开通」的如实说明（签约按钮已按 §15 / §23 收窄为仅 H5，不再出现）；页面无「微信支付分」字样；上送后端渠道为 ALIPAY | F3（P1）+ §23 |
| 5 | 支付宝充值到账 | 支付宝小程序内充值一笔 | 余额与充值记录**立即**刷新、抽屉可继续开门（不需再点一次）；弱网/处理中（8000/6002）不清 pending，后续进页自动确认 | F4（P1）+ P2-5 |
| 6 | 轮询不被刷新打死 | 弱网下在 live 购物态点「刷新会话状态」，随后关门 | 关门仍被识别并弹账单；被并发跳过的那次**不**弹「状态已更新」 | F2（P1） |
| 7 | 待支付去支付 | 制造一笔待支付单 → 看结果页与订单列表 | 结果页有「去支付」主按钮；订单卡有「去支付」（整卡仍可进详情）；开关开且 ≥2 渠道时跳详情页选渠道，不替用户扣款 | P2-2 |
| 8 | 订单筛选不假空 | 让待支付单落在第 20 条之后，从消息中心「待支付」深链进订单页 | 列表自动续页直到命中，不再出现「当前筛选暂无订单」；到 10 页上限仍无命中时文案说明已自动翻页 | P2-4 |
| 9 | 已开通用户的标签与文案 | 用已开通免密的账号扫码进商品页 | 商品页支付分标签与购物车「支付方式」文案正确（不再恒为「账户余额」） | P2-3 |
| 10 | live 商品卡语义 | live 购物态点商品卡 | 无任何状态变化，读屏不播报「选择 X」；mock 演示态仍可加购 | P3-6 |
| 11 | 支付宝端我的页 | 支付宝端用微信建档账号登录后看「我的」 | 副标题为「已登录 · 可扫码开门」，不出现「微信登录」 | P3-4 |
| 12 | 目录失败回退 | 断网/接口失败时进入柜机商品目录 | 回退落地页并停止该柜机轮询，不停在空购物页；下一台柜机不会渲染上一台的价目 | P3-5 |
| 13 | 幂等键随机性 | 无需人工：核对真机日志中幂等键不再出现同毫秒重复 | `secureRandomToken` 走平台 CSPRNG 池（微信 `wx.getRandomValues` / 支付宝 `my.getSecureRandom`） | P3-3 |
| 14 | 授权页文字颜色 | 双端进入「提现授权」页，看两处次要文字（原 `#666` / `#555`） | 统一为 `--text-secondary`（`#6b7280`），观感正常、不突兀、与页面其它次要文字一致 | §29 令牌收编 |
| 15 | 余额页口径与有界 | 余额页看余额区；退余额入口看列表 | 余额区分「可用余额」与「冻结」；退余额申请列表仅显示最近 50 条（有界），不无限拉 | §27 |
| 16 | CSS 兜底收口无退化 | 双端逐页过一遍主要色块与文字（首页 / 商品页 / 余额 / 订单 / 我的 / 授权） | 与改前观感一致：page 背景、卡片背景、边框、成功 / 失败色、次要文字均正常；**无**因删兜底导致的样式丢失（如文字变白不可见、色块透明） | §29（删 478 处死兜底 + 收编 6 令牌） |

## 7. 待办台账（2026-12-10 定向抽检发现）

> **后续**：本节 2 项 P3 已于 §12 修复；P2（积分兑换无幂等凭据）按用户拍板**单独立项**，不在小程序批次内。

抽检范围：资金/资产相关的 5 个此前未审页面（`balance`、`payout-authorization`、`points/redeem`、`coupons`、`member`）。**不是完整审查**。

| 级别 | 问题 | 证据 | 影响 | 建议修法 |
|---|---|---|---|---|
| P2 | **积分兑换无幂等凭据** | `consumer-api.ts:1112` `redeemPoints(itemId)` 只传 itemId；`MemberController.redeem` 无幂等参数；`PointsRedeemService.redeem` 只有分布式锁 + 行锁 + 库存 CAS，**无幂等键、无唯一约束**（`V166` 的唯一索引是 `WHERE source_type='ORDER'` 的**部分索引**，覆盖不到 `REDEEM`） | 请求层只重试 GET/HEAD，所以不是自动重试；但「响应丢失 → 用户看到失败 → 再点一次」会**重复扣积分 + 重复发券** | 客户端带 `idempotencyKey`（`secureRandomToken`），服务端按 key 去重；注意 `sourceId = "REDEEM-" + itemId` 不含用户/尝试维度，直接加唯一约束会先挡住正常复兑，须先改 sourceId 口径。**要动后端 + openapi 同步，超出小程序范围** |
| P3 | 会员页为算一个数全量拉券 | `member/index.vue` 的 `load()` 同时打 `memberProfile()` + `couponCount()` + `myCoupons()`（全量列表），后者只为算「7 天内到期」数量 | 券多时是全量拉取；`myCoupons` 失败已 `softFallback`，但请求放大是常态 | 后端加「即将到期数量」接口，或前端复用已有 count 口径 |
| P3 | 余额页 onShow 刷新会被翻页闩丢弃 | `balance.vue` 的 `onShow → refreshAll()` 不受 `useAutoRefresh.canRefresh`（`page === 0`）约束，而 `loadTransactions` 入口有 `loading` 闩 | 翻页途中返回页面，reset 被丢弃；翻过页后自动轮询又已禁用，列表要等用户下拉才刷新 | 与 `orders.vue` 同款取舍（翻页后不自动刷新）；若要修，给 onShow 的 reset 加优先级（中断在途 append） |

已排除的疑似问题（**不是**缺陷）：`payout-authorization`（入口有 `authed && canUsePayoutAuthorization` 门控，文案是商户语境，正确）；`balance.vue` 分页（去重 + hasMore + 错误分型都在位）；`coupons.vue`（有 `loadSeq` 守卫）。

## 8. 本轮新增门禁（防回归）

| 门禁 | 覆盖 | 判据要点 | 接线 |
|---|---|---|---|
| `check:consumer-scan-reason` | P2-6 | consumer-mp 源码（去注释）不得出现 `safeScanCode`（丢失败原因）；全树必须有 `safeScanCodeWithReason`；扫描文件数 < 50 即红 | `scripts/check-consumer-scan-reason.mjs` + `.test.mjs`（9 断言） |
| `check:alipay-recharge-settled` | F4 | 每个 `await runAlipayRecharge(` 调用点必须解构 `settled`；同文件不得再有 `if (mode === 'live')` 早退；必须有 `if (!settled)` 分支；调用点 < 3 即红 | `scripts/check-alipay-recharge-settled.mjs` + `.test.mjs`（9 断言） |
| `check:pending-order-pay-cta` | P2-2 | `use-order-pay.ts` 必须存在/导出 `useOrderPay`/调用 `payOrder`；`result.vue` 与 `orders.vue` 必须引用它、**模板区**有「去支付」、脚本调 `payNow`、判据同时覆盖 `'PENDING'` 与 `'UNPAID'`；文件缺失即红 | `scripts/check-pending-order-pay-cta.mjs` + `.test.mjs`（8 断言） |

三者均已接入 `package.json` 与 `check:audit-gates` 聚合链；`check-audit-gates-wiring` 复跑绿（222 引用 / 315 个 check-*.mjs 全接线 / 233 个 check:* 中 231 可达）。

未做门禁的修复（行为型，静态判据易假绿/假红）：P2-3（prepAccount 赋值）、P2-4（筛选自动续页）、P3-5（目录失败回退）、P3-6（live 商品卡语义）——保持单测 + 人工评审。

## 9. 续审结论（2026-12-10，未审页面第一轮）

范围：`dispute/detail`(812)、`marketing/index`(608)、`points/points`(339)、`HomeLanding`(946)、`announcements`×2、`feedback`(448)、`help`(479)、`policy/detail`(404)、`report`(298)、`messages/official-account-bind`(72)，以及组件 `device-ad-banner`、`marketing-ad-banner`、`wx-ad-slot`、`order-appeal-sheet`。**本轮为定向审查（脚本区通读 + 缺陷类模式扫描），不是逐行完整审查。**

### 新发现（5 项均已于 §12 修复）

| 级别 | 问题 | 证据 | 影响 | 建议修法 |
|---|---|---|---|---|
| P3 | **未找到审核单时轮询空转** | `dispute/detail.vue` 的 `shouldContinue` 只看 `ticket.value?.status`；`ticket=null`（404/已归档）时 status 为空 ⇒ 判定「未终态」继续轮询到 300s 上限，且每拍 detail 失败后还会回退 `listMyDisputes()` | 约 37 拍 × 2 请求的无效流量；用户看到错误态却仍在后台轮询 | `shouldContinue` 加 `!!ticket.value`，或 not-found 时置终态标志 |
| P3 | 同一 orderId 发两次 `getOrder` | `applyFoundTicket` 里 `loadOrderDiscount(found.orderId)` 与 `loadRefundChannel(found.orderId)` 各拉一次 | 每次进页/每拍轮询多一倍订单请求 | 合并成一次拉取后分发给两个展示口径 |
| P3 | `onShow` 每次都打 `consumerPublicConfig()` | `dispute/detail.vue:loadServicePhone`、`help.vue:onShow` 直接调 `consumerApi.consumerPublicConfig()`，未走 `loadConsumerFlags()` 缓存 | 每次切回页面一次配置请求（其它页已走缓存） | 改用 `loadConsumerFlags()` + `seedConsumerFlags` |
| P3 | `marketing/index` 的 `load()` 无代际守卫 | `onShow(() => load())` 无 `loadSeq`；`coupons`/`orders`/`messages` 都有 | 快速切页时旧响应可覆盖新结果（活动/横幅错位） | 补 `++loadSeq` + `if (seq !== loadSeq) return` |
| P3 | 服务号绑定页在支付宝端是死代码 | 入口 `onOfficialBind` 与卡片均有 `isMpWeixin` 门控（支付宝端不可达），但 `official-account-bind.vue` 仍无条件调 `consumerApi.wechatOfficialStatus()` 并会被打进支付宝包 | 支付宝包内保留微信端点调用（与 P3-1 同类，只是不可达） | `#ifdef MP-WEIXIN` 包住调用，或支付宝端不注册该页 |

### 已核实**不是**问题（避免重复怀疑）

- `points/points`：接口一次性返回 100 条无游标分页，但**已显式说明**「仅显示最近 100 条积分记录」（审计 M5 已处理）⇒ 不算静默截断。
- `HomeLanding`(946)：纯展示组件（props/emits，无 API 调用），平台条件编译成对；a11y 与热区由门禁覆盖。
- `feedback` / `report`：防重闩在 `ensureConsumerAuth` **之前**置位（2026-10-23 H1 已修）；`report` 的 auth reject 不会把 `submitting` 卡死。两者无幂等键，但属低价值写操作（响应丢失可能产生重复单），未列 P2。
- `announcements`：列表走共享 `useAnnouncementsList`；`expireHint` 用 `new Date(expireAt)` 本地时区解析（后端若给无时区串，剩余天数可能差几小时）——低风险，未列级。
- `device-ad-banner` / `marketing-ad-banner` / `wx-ad-slot` / `order-appeal-sheet`：展示与埋点上报类，ad 组件有 `loadSeq` 守卫；无资金/状态写操作。
- 政策/帮助页同时提及两端渠道的文案（如「微信/支付宝渠道退款」）属正当表述。

### 仍未审（下一轮）

`dispute/detail` 的模板区与样式、`marketing/index` 模板区、`policy/detail` 全文（404 行）、`help` 全文（479 行）、`announcements/detail`、`report` 模板区；以及 `packages/shared-uni` 中与小程序相关的 utils（本轮只按调用链顺带核对）。

## 10. 续审结论（第二轮：模板区 + 共享层）

范围：`dispute/detail` / `marketing/index` / `report` / `announcements/detail` / `policy/detail` / `help` 的模板区与脚本全文；`packages/shared-uni` 中 consumer-mp 实际引用的 26 个模块（按风险优先：format / request / order-refund-policy / announcements / announcement-read / product-image / runtime-api / app-guards / dict-runtime / safe-uni-call / auto-refresh / notify）。

### 新发现（5 项均已于 §12 修复）

| 级别 | 问题 | 证据 | 影响 | 建议修法 |
|---|---|---|---|---|
| P3 | `product-image.ts` 的 `thumbUrl(url)` 不传宽高会拼出**畸形 OSS 参数** | `appendOssProcess` 在 `width`/`height` 都为空时产出 `x-oss-process=image/resize,m_lfit,`（尾逗号、无尺寸）；已实测复现 | OSS 大概率返回 400 ⇒ 裂图。当前所有调用点都传了宽度（400/200），属**潜在陷阱**而非现网缺陷；共享实现，merchant-mp 同样受益 | 无宽高时直接返回原 URL（不追加参数）+ 补单测 |
| P3 | `dispute/detail` 附图在本地路径未就绪时渲染空 `src` 且仍可点 | `evidenceSrc(img)` 返回 `''` 时 `<image>` 仍带 `role="button"` + `@click`，`previewEvidence` 静默 return；另 `:key="img.fileId"` 在 fileId 缺失（`evidenceKey` 会回退 url）时可能重复 | 用户看到空白可点区域、点击无反应；key 重复可能引渲染告警 | `v-if="evidenceSrc(img)"` 或给占位；key 改用 `evidenceKey(img)` |
| P3 | `policy/detail` 内置兜底内容的版本号/更新日期硬编码 | `metaText` 在远端失败时回落 `更新日期：2026-08-08 · 版本 V1.2` | 远端 `/public/policies` 不可用时展示的版本号可能与实际法审版本漂移（备案敏感页） | 兜底版本号与内置内容一起纳入同步脚本校验，或从内置内容常量读取 |
| P3 | `help` FAQ 文案与配置耦合 | 支付宝端 FAQ 写死「支付宝小程序暂未开通在线充值」，而实际能力由 `consumer.alipay_pay_live` 配置决定（抽屉/我的/充值页按配置渲染入口） | 配置开启后帮助文案不会变，用户被误导「不能充值」 | 文案改为「是否可充值以页面入口为准」或由配置下发 |
| P3 | `useAnnouncementsList.load()` 无代际守卫 | `packages/shared-uni/src/announcements.ts`（consumer + merchant 共用），`onShow` 触发 | 与 `marketing/index` 同类：快速切页时旧响应可覆盖新列表 | 在共享 composable 里补 `++seq` + `if (seq !== seqLatest) return`（一次修两端） |

### 已核实**不是**问题

- `format.ts`：`fmtMoney` 整数拆分不碰浮点、返回值自带 `¥`（模板不再叠符号）；`shanghaiClock` 固定东八区；`displayBizNo` 的 MA-006「不兜底取数字」修正已在位；`shortBizNo`（@deprecated）在 consumer-mp **零引用**。
- `request.ts`：只对 `GET`/`HEAD` 重试（写操作不自动重试）；401 重放、`retried` 二次 401 才登出、匿名接口 401 不清会话、刷新失败（弱网）不误杀会话——判据齐备且有单测。
- `order-refund-policy.ts`：三口径（admin / 消费者详情 / 结果页）单一源，差异有业务理由并写明。
- `announcement-read.ts`：已读表有界（200 条，按最久淘汰）。
- `marketing/index` 模板：无问题（`remainText` 被 `v-if` + 插值各调一次，属微优化）。
- `announcements/detail`：走共享 `useAnnouncementDetail`，`missingId` / `notFound` 分型正确；正文用 `<text>` 纯文本渲染，无富文本/XSS 面。
- `report` / `feedback`：见 §9（防重闩位置正确）。

### 仍未逐行审（低风险，建议后续批量过一遍）

`shared-uni` 剩余模块：`query`、`status-bar`、`api-base`、`session-labels`、`runtime-flags`、`upload-limits`、`use-network-status`、`update-prompt`、`h5-hash-history`、`navigate-back`、`polyfills`、`privacy-consent`、`use-privacy-consent`、`menu-icon`、`ui-copy`、`theme.css`。本轮只按调用链抽检了与资金/请求/时间/图片相关的部分。

## 11. 续审结论（第三轮：`shared-uni` 剩余 16 个模块，逐行）

范围：`query`、`api-base`、`session-labels`、`runtime-flags`、`upload-limits`、`menu-icon`、`ui-copy`、`navigate-back`、`h5-hash-history`、`status-bar`、`use-network-status`、`update-prompt`、`polyfills`、`privacy-consent`、`use-privacy-consent`、`theme.css`（共 1151 行，全部读完）。

### 结论：**无现网缺陷**。两条潜在陷阱（都不影响当前行为）**已于 §12 补齐规范语义**

| 级别 | 问题 | 证据 | 影响 | 建议 |
|---|---|---|---|---|
| P3（潜在） | `polyfills.ts` 的 `Promise.prototype.finally` 垫片**不等待回调返回的 thenable** | 规范要求「回调返回 promise 时等它 settle 再透传」；本垫片只同步调用 `onfinally()` 后立即透传原值 | 仅在「无原生 `finally` 的老运行时」+「回调返回 Promise」同时成立时才会出错。已核 14 处 `.finally(` 调用点，**回调均不返回 Promise** ⇒ 现网无影响 | 要么补齐规范语义，要么在文件头写明「回调不得返回 Promise」 |
| P3（潜在） | 同文件的 `String.prototype.replaceAll` 垫片对**非全局正则**不抛 `TypeError` | 规范要求非全局正则直接抛错；本垫片走 `this.replace(search, replacement)`（只替换第一处） | 同上，仅老运行时；当前无调用点传非全局正则 | 加 `if (search instanceof RegExp && !search.global) throw new TypeError(...)` |

### 已核实无问题（逐条留痕，避免以后重复怀疑）

- `query.ts`：`toQuery` 跳过 `null`/`''`、键值都 `encodeURIComponent`；`parseQuery` 处理 `+`→空格、坏段 `try/catch` 跳过。
- `api-base.ts`：生产包**不含**字面量基址（`devFallback` 仅 `DEV`），H5 开发走同源代理；`isH5DevBrowser` 的 UA 判据覆盖微信/支付宝 IDE。
- `runtime-flags.ts`：`resolveMockEnabled` / `resolveSandboxRecharge` 在**生产构建恒 false**；`isDevBuild` 同时认 `DEV` 与 `MODE===development`（注释已说明 `uni build --mode development` 的坑）。
- `session-labels.ts`：状态短标签走 `shared-dict` 单一源；未知状态 `sessionStateHint` 返回空串（不编造引导语）。
- `upload-limits.ts`：取不到 size 时放行交服务端校验（有注释）；与后端 5MB 对齐。
- `menu-icon.ts`：不做入参校验，但**所有调用点都是字面量**（含 `member/index.vue` 的 `b.mark` —— 权益行是本地硬编码，不是后端下发）⇒ 无路径穿越/裂图风险。
- `status-bar.ts`：优先 `getWindowInfo`、回退 `getSystemInfoSync`；`readNavMetrics` 与 `NAV_MIN_HEIGHT_PX` 同源；各分支都有兜底值。
- `use-network-status.ts`：模块级单例 + 引用计数，最后一个观察者才摘监听；`index.vue` 的 start/stop 成对。
- `update-prompt.ts` / `navigate-back.ts` / `h5-hash-history.ts` / `ui-copy.ts`：逻辑简单且都有兜底分支。
- `privacy-consent.ts` / `use-privacy-consent.ts`：端判定与 `request.ts` 的 H5 门禁**共用同一判据**（注释里记录了「两边各拦一半会死锁」的真实事故）；支付宝分支的 `onNeedPrivacyAuthorization` 只在用户已点同意的窗口内注册并及时 `off`；mp 端同意后不重载（拦截仅 H5）。
- `theme.css`：103 个令牌（与 `check-mp-css-token-fallback` 的「103 个令牌」一致），语义色/圆角四档/间距阶/字号 scale 齐备；文件本身是裸色棘轮的豁免定义源。

### 审查收口

至此 consumer-mp（微信 + 支付宝双端）**页面、组件、组合式、utils，以及它实际依赖的 `shared-uni` 全部 26 个模块**均已审过一轮。

审查收口时的累计未修台账是 **P2 ×1 + P3 ×14**（§7 ×2、§9 ×5、§10 ×5、§11 ×2）；**14 项 P3 已在 §12 全部修复**，P2 按用户拍板单独立项。

## 12. P3 台账清零批次（2026-12-10 续修，14 项全部落地）

上一轮收口时的累计未修台账是 **P2 ×1 + P3 ×14**（§7 ×2、§9 ×5、§10 ×5、§11 ×2）。本批把 14 项 P3 全部修完；P2（积分兑换无幂等凭据）按用户拍板**单独立项**，不在小程序批次内。

### §7（2 项）

| 项 | 落地形态 | 验证 |
|---|---|---|
| 会员页为算一个数全量拉券 | `member/index.vue` 的 `load()` 改两步：先并行取 `memberProfile()` + `couponCount()`；可用券数为 0 ⇒ **不再发**券列表请求（到期数直接归零）；> 0 ⇒ 只拉 `myCoupons('UNUSED')`（服务端 `CouponService#listUserCoupons` 按状态过滤并剔除已过期），不再拉已用/已过期那部分 | 新增 `src/pages/member/member-coupon-load.test.ts`（5 例源码契约）；`vue-tsc` 绿 |
| 余额页 onShow 刷新被翻页闩丢弃 | `balance.vue` 的 `loadTransactions` 去掉无条件 `if (loading) return`：reset（onShow / 下拉 / 轮询）**可抢占**在途追加，新增 `txSeq` 代际守卫 —— 迟到的旧响应整拍丢弃（不改列表/页码、不弹错），也不得提前关掉新请求的 `loading`；追加仍受 `hasMore` / `loading` 闩约束。reset 成功后 `page` 回到 0，自动轮询随之恢复 | 新增 `src/pages/balance/balance-onshow-reset.test.ts`（5 例源码契约）；`vue-tsc` 绿 |

### §9（5 项）

| 项 | 落地形态 | 验证 |
|---|---|---|
| 未找到审核单时轮询空转 | `dispute/detail.vue` 新增 `unresolvable` 标志：`shouldContinue` 先判它；`abortReload`（缺参数 / 未登录）与「detail 404 且列表回退也找不到」时置真 ⇒ 直接停表，不再空转 37 拍 × 2 请求 | `vue-tsc` 绿 |
| 同一 orderId 发两次 `getOrder` | 合并为 `loadOrderContext(found)`：**一次** `getOrder` 同时喂「优惠拆解」与「退款渠道」两个展示口径 | `vue-tsc` 绿 |
| `onShow` 每次都打 `consumerPublicConfig()` | `dispute/detail.vue:loadServicePhone` 与 `help.vue:onShow` 改走 `loadConsumerFlags()`（进程内缓存 + 30s 负缓存重试窗口），与其它页同口径 | `vue-tsc` 绿 |
| `marketing/index` 的 `load()` 无代际守卫 | 补 `loadSeq`：`++loadSeq` + 命中即 `return`，覆盖 `couponCount` 子请求与 `loading` 收口（迟到的旧请求不得提前关 loading） | `vue-tsc` 绿 |
| 服务号绑定页在支付宝端是死代码 | `official-account-bind.vue` 用 `// #ifdef MP-WEIXIN` 把 `consumerApi` 的 **import 与 `wechatOfficialStatus()` 调用一起裁掉**（支付宝端不再带该调用），微信端能力不变 | 新增 `src/pages/messages/official-account-bind-platform.test.ts`（4 例源码契约：剥掉微信块后不得残留调用/import）；`vue-tsc` 绿 |

### §10（5 项）

| 项 | 落地形态 | 验证 |
|---|---|---|
| `thumbUrl(url)` 不传宽高拼出畸形 OSS 参数 | `product-image.ts` 的 `appendOssProcess`：宽高都为空时**直接返回原 URL**（不再产出 `x-oss-process=image/resize,m_lfit,`） | 新增 `src/utils/product-image.test.ts`（9 例，含「无宽高 ⇒ 原样返回」「仅宽 / 宽+高 / 已带参数 / 非 OSS 域名 / 相对路径」）；`vue-tsc` 绿 |
| `dispute/detail` 附图空 `src` 仍可点 + key 可能重复 | 新增 `visibleEvidence`（只含本地路径已就绪的图）：未就绪时渲染「图片加载中…」占位、不再渲染空 `src` 的 `role="button"` 图片；`:key` 改用 `evidenceKey(img)`（fileId 缺失回退 url）；`previewEvidence` 复用同一份可见列表 | `vue-tsc` 绿 |
| `policy/detail` 兜底版本号/更新日期硬编码 | 版本元信息收敛到 `BUILTIN_POLICY_META` 常量；远端不可用时改标「**内置副本** · 更新日期 … · 版本 …」，不再让人误以为这就是线上法审版本（同步脚本 `.tmp/sync-policy-legal.mjs` 须一并更新该常量） | `vue-tsc` 绿 |
| `help` FAQ 文案与配置耦合 | `faqs` 由常量数组改 `computed`，「余额怎么充值？」按 `alipayPayLive`（取自 `loadConsumerFlags()`）分支：配置开启后不再说「支付宝小程序暂未开通在线充值」 | `vue-tsc` 绿 |
| `useAnnouncementsList.load()` 无代际守卫 | 共享 composable `packages/shared-uni/src/announcements.ts` 补 `loadSeq`（`++loadSeq` + 命中即 `return` + loading 只由最新一代收口）—— **一次修 consumer + merchant 两端** | `vue-tsc` 绿 |

### §11（2 项，潜在陷阱）

| 项 | 落地形态 | 验证 |
|---|---|---|
| `Promise.prototype.finally` 垫片不等待回调返回的 thenable | 抽出纯函数 `promiseFinallyPolyfill`：按规范 `Promise.resolve(onfinally())` **等它 settle 再透传**原值/原异常（回调 reject ⇒ 之后的链 reject）；非函数回调纯透传 | 新增 `src/utils/polyfills.test.ts`（12 例，直接验导出的纯实现 —— node 有原生 `finally`/`replaceAll`，垫片不会被安装）；`vue-tsc` 绿 |
| `String.prototype.replaceAll` 垫片对非全局正则不抛 `TypeError` | 抽出纯函数 `stringReplaceAllPolyfill`：非全局正则**抛 `TypeError`**（不再静默只替第一处）；全局正则与字符串搜索行为不变 | 同上 |

### 验证汇总（本批修复后实跑）

- `npx vue-tsc --noEmit`（consumer-mp）：exit 0
- `npx vitest run`（consumer-mp）：**45 文件 / 322 例全绿**（本批前 41 文件 / 296 例）
- 门禁（均 exit 0）：`check-mp-defect-classes`（302 文件 × 20 类零命中）、`check-consumer-endpoints`、`check-mp-template-comments`（81 个模板区）、`check-mp-a11y-coverage`（439/439、34/34）、`check-feature-flags`（132 开关）、`check-mp-unit-tests-wired`（consumer-mp 45 个测试文件）、`check-consumer-mp-extract-leftover`、`check-mp-pull-refresh`、`check-alipay-mp-wiring`、`check-line-endings`、`check-shared-uni-asset-consistency`、`check-openapi-regen-required`、`check-audit-gates-wiring`
- ⚠️ `check-shared-dist-fresh` **红**：`shared-dict/dist` 与 src 不同步 —— 与本批无关（本批未改 `shared-dict`），属既有状态，需 `pnpm build:packages` 后连同 dist 一起提交。
- 未做：**双端产物重建**（会覆盖 `dist/build/*`，需单独确认）；**真机复测**（本批全部结论仍为源码级 + 单测级）。

### 残留（下一轮）

| 级别 | 事项 | 说明 |
|---|---|---|
| P2 | 积分兑换无幂等凭据 | 用户拍板**单独立项**：要动后端（幂等键 + `sourceId` 口径）+ openapi 同步，超出小程序范围 |
| P3（残留） | 会员页券列表在「可用券很多」时仍一次拉回全部未使用券 | 接口无分页、无「即将到期数」口径；根治需后端补一个到期数接口（前端已做到：0 张可用 ⇒ 零请求；> 0 ⇒ 只拉 UNUSED） |

## 13. 双端产物重建与产物级抽检（2026-12-10 17:05–17:06）

§12 的 14 项 P3 修复此前**只在源码层**（上一次的产物是 16:18/16:19 构建的，实测 grep「图片加载中」「内置副本」= 0 命中）。本节按用户指示重建两端并抽检。

### 重建结果

| 产物 | 结果 |
|---|---|
| `dist/build/mp-weixin` | `build:mp-weixin` 全链绿：`check-mp-scoped-hash` OK、`inject-miniapp-env` release（appid `wx6dacefb3671de630`、urlCheck=true）、`mark-mp-build-kind` release、`check-mp-release-bundle` OK（无回环基址） |
| `dist/build/mp-alipay` | `build:mp-alipay` 全链绿：`inject-alipay-mp-env` release（appid `2021007118617439`）、`mark-mp-build-kind` release、`check-mp-release-bundle` OK；另跑 `check-alipay-mp-leak` **OK（36 个 .axml + app.json 零竞品字样泄漏）** |

### 抽检：14 项修复是否真落进包

**字符串级（两端均命中）**：`图片加载中`（§10 附图占位）、`内置副本`（§10 政策兜底）、`已自动翻到第`（P2-4）、`需要相机权限`（P2-6）、`replaceAll must be called with a global RegExp`（§11）、会员页 `UNUSED`（§7 券列表）。

**结构级（微信端产物已混淆，标识符不可 grep，故逐段读编译结果）**：

- `mp-weixin/pages/balance/balance.js`：`function h(a=!0){ if(!a&&!E.value)return Promise.resolve(); if(!a&&r.value)return Promise.resolve(); … .then(e=>{ if(t!==m)return …` —— 两条早退都带 `!a`（= `!reset`）+ 代际守卫在位（§7 余额页）。
- `mp-weixin/pages/marketing/index.js`：`if(t!==f)return` 出现 4 处（banner/campaign 后、couponCount 后、catch 内）—— 代际守卫在位（§9）。

**标识符级（支付宝端产物未混淆，全部命中）**：`unresolvable`、`loadSeq`、`txSeq`、`alipayPayLive`、`visibleEvidence`、`evidenceKey`、`promiseFinallyPolyfill`、`stringReplaceAllPolyfill`。

**服务号绑定页（§9）**：支付宝包内**根本没有这一页**（`app.json` 0 引用、`pages/messages/` 无该页文件），微信包保留 `wechatOfficialStatus` 调用 1 处 ⇒ 该项修复属源码级双保险，产物层本就干净。

### 产物层残留（未处理）

- `mp-alipay/static/payscore/payscore-logo{,@2x,@3x}.png` 仍随 `static` 复制进支付宝包（12-09 登记的剩余优化项，组件与引用已裁掉，仅剩约 20KB 图片）。
- 支付宝包内仍有运行时三元留下的微信字面量（`check-alipay-mp-leak` 只扫 `.axml` + `app.json`，故绿）。

## 14. 补审：12 个无留痕 utils + 3 个页面（2026-12-10，逐行）

上一轮收口时文档未点名 29 个源文件，其中 12 个在任何审查文档里都没有留痕。本轮把这 12 个 utils（620 行）与 `order-detail.vue`(1623)、`verify.vue`(569)、`live-cart-sheet.vue`(334) 逐行读完。**本轮只审不修**，新发现登记如下。

### 新发现（登记待办）

| 级别 | 问题 | 证据 | 影响 | 建议修法 |
|---|---|---|---|---|
| **P2（条件触发）** | **支付宝小程序端「开通支付宝免密」没有提交签约表单的路径** | `verify.vue:onSignAlipay` 只在 `#ifdef H5` 分支用 blob 提交 `res.signFormHtml`；MP-ALIPAY 落到 `showConfirm('支付宝免密暂未开放')`。而后端 `PayScoreService.doSignAlipayAgreement` 在**支付宝 OpenAPI 已配置**时返回 `pending + signFormHtml`（并写入 `PENDING:externalNo` 等异步通知） | 当前未配置时后端抛「支付宝代扣未启用」、前端走不到 pending 分支 ⇒ **现网无影响**；但**一旦支付宝代扣真正配置上线**，支付宝小程序用户点签约只会看到「暂未开放」，后端已挂 PENDING 等通知、用户侧无入口完成签约 ⇒ 上线前必须处理 | 支付宝端用 `web-view` 页承载签约表单（可复用 `official-account-bind` 的白名单+桥接页形态），或该端不暴露签约按钮并明确提示「请在支付宝 App 内签约」 |
| P3 | `order-detail` 订单取不到时轮询空转（**与 §9 第 1 项同型，那边修了、这边没修**） | `order-detail.vue` 的 `useAutoRefresh.shouldContinue: () => !isOrderTerminal(order.value?.status)`，而 `isOrderTerminal(undefined)` 按设计返回 `false`（「无订单/缺状态一律视为未终态」）；`canRefresh` 也不看 `loadNotFound` | 订单 404 / 缺 orderId 时 `order` 恒为 null ⇒ 每 3s 轮询到 180s 上限（约 60 次必然 404 的请求），页面停在错误态却仍在后台轮询 | `shouldContinue` 加 `!!order.value && !loadNotFound.value`（与 dispute/detail 的 `unresolvable` 同款） |
| P3 | `order-detail` 每次 onShow 直打公开配置（**§9 第 3 项同族残留**） | `loadSupportPhone()` 每次 `bootstrap`（onLoad / onShow / hashchange）都 `consumerApi.consumerPublicConfig()`；它顺手 `seedConsumerFlags(cfg)`，但没走 `loadConsumerFlags()` 缓存 | 每次切回页面一次配置请求（其它页已走缓存） | 改 `loadConsumerFlags()`（缓存命中即零请求），保留 `seedConsumerFlags` 语义 |
| P3 | `verify` 每次 onShow 直打公开配置（同族） | `verify.vue:onShow` 的 `softFallback(consumerApi.consumerPublicConfig(), null, '公开配置')` | 同上 | 同上 |
| P3 | `tab-badge` 并发刷新返回 0 ⇒ 「我的」页未读数会闪 0 | `tab-badge.ts` 的 `if (refreshing) return 0;`；`mine.vue` 用返回值渲染消息中心未读数（`unreadCount.value = n`），`index.vue` 也会触发同一次刷新 | 首页 onShow 刚发起刷新、用户立刻切到「我的」⇒ 第二次调用命中 `refreshing` 直接返回 0，页面未读数显示 0 / 角标消失，而 tabBar 红点由在途那次点亮 ⇒ 两处口径不一致 | 用在途 Promise 复用替代早退（`inflight` 存 Promise，`finally` 清空），让并发调用方拿到同一个结果 |
| P3（观察） | 打点队列 `flush` 失败后没有重试入口，注释与实现不符 | `placement-event-queue.ts` 注释写「保留队首…下次登录或下次 report 再试」，但 `report` 在已登录时**直发**、不重放 `pending`；`flush` 只在 `applyTokenSession`（登录/续期）被调用 | 弱网下补发失败的事件会滞留到下一次登录/续期（可能数小时），打点丢失；无用户可见影响 | 注释改为「下次登录/续期再试」，或在 `report` 已登录分支前先 `void flush()` |
| P3（观察） | `session-bill` 把空白串当成「真实 0 元」 | `resolveSessionBill`：`raw === ''` 判为未知，但 `'   '`（纯空白）走 `Number('   ') === 0` ⇒ 返回 `0` | 与本模块「未知 ≠ 0 元」的契约相反；后端返回数值时不触发 | `raw.trim() === ''` 一并判未知 |
| P3（观察） | `order-detail` 的 `loadSupportPhone` 命名与注释已与行为不符 | 12-09 删除底部客服链接后，该函数只做「公开配置 → 开关预置 → 渠道拉取」，但函数名与上方「客服电话不写死…」注释仍留着 | 阅读误导，无功能影响 | 改名 `loadPublicConfigFlags` 并删掉客服电话注释 |

### 逐行读过、**无缺陷**（留痕避免以后重复怀疑）

- `bounded-fifo-cache.ts`（同键重写刷新位置、超上限按最早淘汰、构造校验 `max>=1`）；`campaign-path.ts`（`/pages/` 前缀 + 禁空白/反斜杠/协议；tabBar 页走 `switchTab`、其余 `navigateTo` 且 fail 静默）；`consumer-download.ts`（401 单列、2xx+临时路径才算成功）；`consumer-session.ts`（无效/缺失 → 0 不判过期）；`dispute-form.ts`（chip 单选快填、`inferRestoreInventory` 只信显式 chip）；`form-bind.ts`（`eventInputValue` 双形态取值；`readDomFieldValue` 取页面第一个 input —— 已核三个调用页：`report` 第一个 input 就是柜机编号、`feedback` 第一个 input 是联系方式、`login` 第一个 input 是手机号，**都恰好是目标字段**）；`mine-recharge-copy.ts`（文案单源 + 幂等键带 `secureRandomToken`）；`session-ready.ts`（数组注册、取消幂等、广播复制后遍历、单监听器抛错隔离）；`tabbar-skin.ts`（双皮肤 + 平台无实现静默）。
- `live-cart-sheet.vue`：条件编译成对（`#ifndef MP-ALIPAY` / `#ifdef MP-ALIPAY`）、`pay-score-tag` 仅微信端、合计走 `lineAmountCents` 累加、空车与有车两条出口分列、a11y `role`/`aria-label` 齐备 —— 无缺陷。
- `order-detail.vue` 的其余部分：`reload()` 有 `reloadSeq` 代际守卫、`bootstrap` 同 id 并发去重、按行退款带 `clientRefundId` 幂等键（有界索引）、`#ifndef MP-ALIPAY` 包住支付分标签、`v-for` key 用 `skuId+batchNo+idx` —— 无缺陷。`payOrder` 客户端不带幂等键，但服务端 `UnpaidOrderService.collectByUser` 有订单支付锁 + 限流 + 订单状态收敛（本轮未逐行核 `prepareForUser`，登记为待核而非缺陷）。

### 累计未修台账（截至本节）

**P2 ×2**（积分兑换无幂等凭据〔单独立项〕；支付宝小程序端签约无提交路径〔条件触发〕）+ **P3 ×4**（order-detail 轮询空转、order-detail/verify 每次 onShow 直打公开配置〔2 项同族〕、tab-badge 并发返回 0）+ **P3 观察 ×3**（打点队列重试口径、session-bill 空白串、order-detail 命名残留）。

> **后续**：以上 8 项已于 §15 全部修复（用户 2026-12-10 确认**芝麻先享尚未开通**，支付宝端签约入口按「不暴露」处理）。

## 15. §14 新发现修复批次（2026-12-10，8 项全部落地）

**用户拍板前提**：支付宝免密（**芝麻先享**）**尚未开通**。⇒ 支付宝小程序端不再暴露签约入口（按「不暴露 + 如实说明」处理），而不是去补一条 web-view 签约路径。

### 修复明细

| 项 | 级别 | 落地形态 | 验证 |
|---|---|---|---|
| 支付宝小程序端签约无提交路径 | P2（条件触发） | `verify.vue`：签约按钮从 `#ifndef MP-WEIXIN`（支付宝端 + H5）收窄为 **`#ifdef H5`**（仅开发/演示用）；MP-ALIPAY 改为一行如实说明「支付宝免密（芝麻先享）暂未开通，可先充值余额，用余额预授权开门」；`devTools` 提示与 pending 兜底文案同步改为「未开通」口径。微信端仍无支付宝入口（12-09 F5 不回归） | 新增 `src/pages/verify/verify-alipay-sign.test.ts`（6 例源码契约：小程序端不得渲染按钮 / H5 保留 / 支付宝端有说明 / 微信端不回归 / 走 flags 缓存 / 文案一致）；产物抽检：两端 `verify` 模板「开通支付宝免密」= 0，支付宝端「暂未开通」说明 = 1，支付宝端 `verify.js` 无 `onSignAlipay` |
| `order-detail` 取不到订单时轮询空转 | P3 | `shouldContinue` 改为先判 `loadNotFound.value`（404 / 缺 orderId 时停表），再判终态；初次加载中 `loadNotFound` 仍为 false，轮询不受影响 | 新增 `src/pages/order-detail/order-detail-polling.test.ts`（6 例）；产物抽检：微信端编译结果 `shouldContinue:()=>!A.value&&!e.isOrderTerminal(p.value?.status)`（`A` = `loadNotFound`） |
| `order-detail` 每次 onShow 直打公开配置 | P3 | `loadSupportPhone` → **`loadPublicFlags`**（名字与过期注释一并清理），改走 `loadConsumerFlags()` 缓存；不再需要 `seedConsumerFlags` | 同上；产物抽检：两端 `order-detail.js` 的 `consumerPublicConfig` = 0、`loadConsumerFlags` = 1 |
| `verify` 每次 onShow 直打公开配置 | P3 | `softFallback(consumerApi.consumerPublicConfig(), …)` → `loadConsumerFlags()`（缓存命中零请求；取不到 ⇒ 预授权走默认档） | 同上（`verify-alipay-sign.test.ts` 含该判据） |
| `tab-badge` 并发返回 0 | P3 | `refreshing` 闩改为**在途 Promise 复用**（`inflight`）：并发调用方拿到同一个结果，结束后清空；未登录/失败行为不变 | 新增 `src/utils/tab-badge.test.ts`（4 例源码契约）；产物抽检：`utils/tab-badge.js` 含 `inflight` |
| 打点队列 `flush` 失败无重试入口 | P3（观察） | `flush` 抽成 `flushQueue`；**已登录的 `report` 在有积压时先触发一次补发**（自带 `flushing` 互斥与失败即停，不重发），注释与实现对齐 | `placement-event-queue.test.ts` +2 例（补发失败后下一次 report 重放积压 / 无积压不触发） |
| `session-bill` 空白串当 0 元 | P3（观察） | 纯空白串与空串一并判「金额未知」（`raw.trim() === ''`）；`' 0 '` 仍为真实 0 元 | `session-bill.test.ts` +1 例（3 断言） |
| `order-detail` 命名/注释残留 | P3（观察） | 随「公开配置走缓存」一并改名清理（见上） | 同上 |

### 验证汇总（本批修复后实跑）

- `npx vitest run`（consumer-mp）：**48 文件 / 341 例全绿**（本批前 45 / 322）
- `npx vue-tsc --noEmit`：exit 0
- 门禁（均 exit 0）：`check-mp-defect-classes`（305 文件 × 20 类零命中）、`check-consumer-endpoints`、`check-mp-template-comments`（81 个模板区）、`check-mp-a11y-coverage`、`check-feature-flags`（132 开关）、`check-mp-unit-tests-wired`（consumer-mp 48 个测试文件）、`check-alipay-mp-wiring`、`check-mp-pull-refresh`、`check-consumer-mp-extract-leftover`、`check-line-endings`
- **双端产物已重建**（17:17 / 17:18）：`check-mp-scoped-hash` OK、`inject-*-env` release（`wx6dacefb3671de630` / `2021007118617439`）、`mark-mp-build-kind` release、`check-mp-release-bundle` OK、`check-alipay-mp-leak` OK（36 个 .axml + app.json 零泄漏）；抽检见上表。
- 未做：真机复测（本批结论仍为源码级 + 单测级 + 产物级）。

### 累计未修台账（截至本节）

**P2 ×1**：积分兑换无幂等凭据 —— **已于 §16 修复**（复用 `user_coupon.source_ref` 幂等发券口径，无需新迁移）。

**待办（非缺陷）**：芝麻先享开通后，支付宝小程序端需补一个承载签约表单的入口（web-view 形态）—— 上线前必须处理；`mp-alipay/static/payscore` 三个 logo 仍在包内（12-09 登记的剩余优化项）。

## 16. P2 收口：积分兑换幂等凭据（2026-12-10）

台账里最后一条 **P2 ×1**（§7：积分兑换无幂等凭据 ——「响应丢失 → 用户看到失败 → 再点一次」会重复扣积分 + 重复发券）本轮修完。

### 方案：复用既有幂等发券口径，**无需新迁移**

仓内已有 WA-052 的幂等发券机制（`V535`：`user_coupon.source_ref VARCHAR(64)` + 局部唯一索引 `uk_user_coupon_user_source_ref` + `insertWithSourceRefIgnoreConflict` 的 `ON CONFLICT DO NOTHING`）。兑换侧直接复用它，**不需要新增表/列/迁移**：

- 幂等引用：`sourceRef = "REDEEM:" + itemId + ":" + idempotencyKey`（≤ 64，落在 `source_ref VARCHAR(64)` 内）。
- 兑换前按 `(userId, sourceRef)` 预检 —— 命中就**直接返回首次那张券**，不再扣积分 / 不再占库存 / 不再发券。
- 未命中才走原流程，发券时带 `sourceRef`，并发竞态由唯一索引兜住。
- 幂等键与发券、扣积分在**同一事务**里 ⇒ 「券已发出」与「积分已扣」永远同时成立。
- 键为空（老客户端）⇒ 走非幂等老路径，行为与接入前逐字节一致（向后兼容）。
- 积分流水 `sourceId = "REDEEM-" + itemId` **不动**（无唯一约束，不会挡住正常复兑）。

### 改动明细

| 侧 | 文件 | 改动 |
|---|---|---|
| 后端 DTO | `common/dto/PointsRedeemRequest.java`（新增） | `record(itemId @NotNull, idempotencyKey @Size(8..32))` |
| 后端 API | `MemberController.redeem` | body 由 `Map<String, Long>` 改为 `@Valid @RequestBody PointsRedeemRequest`；`itemId` 缺失仍 400 |
| 后端服务 | `PointsRedeemService.redeem(userId, itemId, idempotencyKey)` | 键长度校验（8–32，否则 400，且**在取锁之前**）→ 拼 `sourceRef` → 取锁 → **幂等预检在任何副作用之前** → 原流程，发券带 `sourceRef`；保留 2 参重载（老签名，行为不变） |
| 后端服务 | `CouponService.findIssuedBySourceRef(userId, sourceRef)`（新增） | 只读按 `(user_id, source_ref)` 查已发券，供兑换侧预检 |
| 前端 | `utils/redeem-idempotency.ts`（新增） | 按 `itemId` 落盘复用同一个键（**同一意图重试不换键**），兑换成功才清键；索引有界（20）+ 首次访问扫孤儿键；键 = `secureRandomToken(16)`（32 hex） |
| 前端 | `utils/consumer-api.ts` | `redeemPoints(itemId, idempotencyKey?)` —— 不传即老口径 |
| 前端 | `pages/points/redeem.vue` | 点「立即兑换」取当前意图的键上送；成功后清键 |
| 契约 | `packages/shared-types/src/generated/openapi.ts` | 由补丁后的 spec 重新生成，增量仅两处：新增 `PointsRedeemRequest` schema + `POST /member/redeem` 的 requestBody 改为该 `$ref` |

### 验证

- 后端：`mvn -pl services/trade-service -am test -Dtest=PointsRedeemServiceTest` ⇒ **15 例全绿**（原 11 + 新 4：重放零副作用 / 首次带 sourceRef 发券 / 键长度非法在取锁前 400 / 不带键走老路径）；`compile` 通过。
- 前端：`npx vitest run` ⇒ **49 文件 / 348 例全绿**（新增 `redeem-idempotency.test.ts` 7 例）；`npx vue-tsc --noEmit` exit 0。
- 门禁（均 exit 0）：`check-openapi-types`、`check-openapi-regen-required`（检测到 6 处 API 形状改动，变更集含 openapi.ts）、`check-mp-defect-classes`（307 文件 × 20 类零命中）、`check-consumer-endpoints`、`check-mp-unit-tests-wired`（49 个测试文件）、`check-feature-flags`、`check-line-endings`、`check-shared-dist-fresh`（本轮转绿）、`check-mp-template-comments`、`check-mp-a11y-coverage`。
- **双端产物已重建**（17:32）：`check-mp-scoped-hash` / `inject-*-env` / `mark-mp-build-kind` / `check-mp-release-bundle` / `check-alipay-mp-leak`（36 个 .axml 零泄漏）全绿；抽检：两端包内含 `points_redeem_request` 存储键，支付宝端 `redeemPoints(item.itemId,idempotencyKey)`、微信端 `redeemPoints(a.itemId,o)`（混淆后）均为两参调用。
- 未做：真机复测；**未跑数据库迁移**（本方案不需要）。

### 过程中修掉的一个自伤缺陷（留痕）

首次实现 `redeem-idempotency.ts` 时「先写键、再按**旧**索引清扫孤儿键」，结果**刚写进去的键被当孤儿删掉** ⇒ 第二次取键拿到新键，幂等直接失效（单测「同一意图多次取键返回同一个键」判红）。已改为「先把本次项放进 keep 集合再清扫」，并由单测钉住。

### 残留与注意

- **老客户端不带键 ⇒ 仍非幂等**（服务端兼容老口径）。幂等保护要等小程序发版后才生效。
- `sourceRef` 长度：itemId 很长时拼出来可能超 64 ⇒ 服务端 400（已加校验，正常 itemId 不会触发）。
- 兑换页的「库存不足 / 积分不足」等业务失败**不记幂等键**（服务端只在成功时记），所以失败后复用同一个键是安全的。
- 真机未测；本轮结论为源码级 + 单测级 + 产物级。

### 累计未修台账（截至本节）

**空**（P0/P1/P2/P3 全部收口）。待办只剩两项非缺陷事项：芝麻先享开通后支付宝端需补签约入口（web-view 形态）；`mp-alipay/static/payscore` 三个 logo 仍在包内（12-09 登记的剩余优化项）。

## 17. 补审：最后 12 个无留痕业务文件（2026-12-10，逐行）

上一轮（§14）补的是 12 个 utils + 3 个页面；本轮把**剩下的 12 个业务文件**逐行读完，共 **1241 行**：`composables/use-auto-refresh.ts`(48)、`composables/use-home-catalog.ts`(86)、`utils/consumer-auth-session.ts`(97)、`utils/consumer-open-attempt.ts`(71)、`utils/dispute-copy.ts`(223)、`utils/dispute-evidence.ts`(146)、`utils/landing-session.ts`(311)、`utils/pay-channel.ts`(68)、`utils/popup-seen.ts`(109)、`utils/product-thumb.ts`(30)、`utils/promo-slot.ts`(35)、`utils/soft-fallback.ts`(17)。**本轮只审不修**，新发现登记如下。

### 新发现（登记待办，均为观察级，无现网缺陷）

| 级别 | 问题 | 证据 | 影响 | 建议修法 |
|---|---|---|---|---|
| P3（观察） | `pay-channel.ts` 的微信免密就绪判据**比后端少一环**，且注释与 DTO 不符 | 前端只读 `acc.payscoreEnabled`；`AccountService:95` 直接透传 `user.isPayscoreEnabled()`（`AccountDto` 不带协议号），而后端 `PayScoreService.isChannelUsable:97-101` 还要求 `payscoreContractId` 非空非空白。文件注释写「微信看 `payscoreEnabled`（**含协议号非空**）」与实际不符 | 写入路径成对（签约 `172-173` / 回调激活 `256-257` / 解约 `199-200`、`655+661`）⇒ **现网一致**；但脏数据（flag=true + 协议号空/空白，后端单测 `OrderPaymentSelectedChannelTest:207` 明确覆盖该状态）会让前端给出一个后端必 412 的「扣不动款」选项 | 要么 `AccountDto` 增一个 `wechatAgreementReady`（与 `alipayAgreementEnabled` 同口径），要么把注释改成「与后端同源的前提是写入路径成对」并用单测钉住该前提 |
| P3（观察） | `consumer-auth-session.ts` 的 `serverBootEpoch` 未做有限性校验 | `Number(data.serverBootEpoch)` 对非数字串得 `NaN`，而 `plan.serverBootEpoch != null` 对 `NaN` 判真 ⇒ `consumer-api.ts:189-190` 会 `setStorageSync('consumer_server_boot', NaN)` | 存进去的哨兵失效 ⇒ `bootstrapConsumerSession` 的「服务重启 ⇒ 清会话」保护被绕过（`saved` 变 null/NaN 时 `saved != null` 判假直接跳过）。DTO 类型是 `number \| null` ⇒ 现网不触发 | 加 `Number.isFinite` 判据（非有限值按 `undefined` 处理） |
| P3（观察） | `use-home-catalog` 的 `activeCategory` 在商品刷新后可能指向**已不存在的分类** | 成功分支 `applyProductsResult` 不重置筛选（失败 / 换柜 / 取消开门 / 开门失败分支都调了 `resetCatalogFilter`）；分类 chip 行按 `productCategories` 渲染 | 该分类的 chip 不再出现、激活态不可见，但 `filteredProducts` 仍按它过滤 ⇒ 用户看到空列表。空态卡带「查看全部商品」可恢复，无功能缺陷 | `products` 变化后若 `activeCategory` 不在 `productCategories` 里就清掉 |
| P3（观察） | `dispute-copy.ts` 两处小瑕疵 | ① `resolvedConsumerDetail` 的第三个分支 `if (refunded > 0)` **不可达**（已被前两支 `refunded>0 && billed<=0` / `refunded>0 && billed>0` 覆盖）；② `sumLineAmountCents` 对非数字 `lineAmountCents` 得 `NaN`（`Math.max(0, NaN)`）并会走到 `diff` 分支 | ① 死代码，无影响；② `fmtMoney` 对非有限值返回占位符（`format.ts:95`）⇒ **不会露出 `¥NaN`**，只是文案退化成「识别参考 —，实扣 ¥x（差额 —）」。DTO 类型是 `number` ⇒ 现网不触发 | ① 删掉不可达分支；② `sumLineAmountCents` 里 `Number.isFinite` 归零 |
| P3（观察） | `use-auto-refresh` 的 `stop()` 不清 `inFlight` | 共享实现里 `inFlight` 只在 `load` 的 `finally` 复位；`stop()` 只 `clearInterval` | 页面隐藏瞬间在途的 `load` 未返回时，切回页面的**第一拍**会被 `inFlight` 挡掉（最多延迟一个 `intervalMs`）。无功能影响 | 观察级，可不修 |
| 覆盖建议 | 这批里有 5 个文件**没有对应单测**：`dispute-evidence.ts`(146)、`use-home-catalog.ts`(86)、`use-auto-refresh.ts`(48)、`product-thumb.ts`(30)、`soft-fallback.ts`(17) | `ls src/utils/*.test.ts` 无 `dispute-evidence.test.ts` / `product-thumb.test.ts`；`composables/` 下无测试文件 | `dispute-evidence` 是这批里逻辑最重的一个（选图单航班闸 + 逐张上传/失败回滚 + 下载缓存 + URL 拼接），目前只靠 `order-appeal.test.ts:36` 间接钉住「上传中不得提交」 | `evidenceFileIds` / `absoluteEvidenceUrl` / `previewEvidenceSrc` / `productGlyph` 都是纯函数，可直接补一组单测（`pickAndUploadEvidence` 的单航班闸可用源码契约测） |

### 逐行读过、**无缺陷**（留痕避免以后重复怀疑）

- `use-auto-refresh.ts`：页面钩子（`onShow`/`onHide`/`onUnload`）与组件钩子（`onPageShow`/`onPageHide`）**两套都注册**（注释已记录「组件里的 `onShow` 永远不会被调用」的真实事故）；`start`/`stop`/`dispose` 在共享实现里都幂等（`dispose` 置 `disposed` 后 `start` 直接 return）⇒ 双触发、双 dispose 无副作用。共享 `auto-refresh` 本体已于 §10 审过。
- `use-home-catalog.ts`：`datasetOf` 单点断言收口（消掉 4 份窄类型声明 + 3 处 TS2345），`value == null → ''`；分类 chip 单击切换；`productCategories` 用 `localeCompare('zh-Hans-CN')` 排序。筛选在**所有**换柜/失败/取消分支都被重置（`index.vue:1370/1396/1417/1527/2118/2140`）。
- `consumer-auth-session.ts`：纯函数、无 uni 依赖；`assertLoginExpires` 对 `null`/非有限/`<=0` 一律抛错（`Number('')`=0 也被拦）；H5 + `cookieEnabled`（或已在 Cookie 会话）走 cookie 模式且**不要求 token**，否则缺 token 抛错；四个登录体构造器只做字段映射（`wxLoginBody` 的 `phoneCode` 注释写明服务端不信任客户端明文）。
- `consumer-open-attempt.ts`：键长 `consumer-open-<base36>-<12hex>-<12hex>` ≈ 48 字符，落在后端 `CreateSessionRequest` 的 `@Size(max=128)` 内；「无 `createdAt` 的历史数据按过期」「时间回拨按过期」两条边界都有判据且有注释（否则 `now - undefined = NaN` 会让键永生）；`deviceId` 存取两侧都 `normalizeCabinetId`；409「会话已结束」命中时 `index.vue:1493` 清键换新。
- `dispute-evidence.ts`：选图单航班闸 `pickingEvidence` 在 `finally` 复位；超限 / 拒绝授权 / 空数组三条出口分列且不静默（拒绝授权有端别文案）；单张失败只回滚自己（`lastIndexOf(placeholder)` 对象身份）；`evidenceFileIds` 过滤 `id > 0`；`fetchEvidenceLocalPath` 失败 `resolve('')` 且**不再把 token 拼进 URL**（C-7）。调用侧 `dispute/detail.vue:513-521` 按 `evidenceKey` 去重 + 单次 `Promise.all` ⇒ 同一轮不会重复下载；失败不写负缓存（下次刷新重试）符合设计。
- `landing-session.ts`：`isCabinetIdInvalid` 只认大写形态，但调用点 `beginCabinetEntry` 前已 `normalizeCabinetId`（`index.vue:1660`）⇒ 无小写误判；`deviceStatusLabel` 的未知 reason 落 `inUse`，而后端 `busyReason` 是闭集 `{NONE, OFFLINE, LOCKED, SESSION, REPLENISHMENT}`（`DeviceValidationService:83-91` + DTO 注释）⇒ 五种都被覆盖；`isEndedSessionReplayConflict` 的 `status === 409` 判据**有效**（共享 `request.ts` 非 2xx 分支走 `createMpApiError(msg, res.statusCode)`，后端 `SessionService:558` 抛 `HttpStatus.CONFLICT` + 「该开门请求对应的会话已结束」⇒ 文案锚点对齐，单测 6 例覆盖）；`settleWithin`（失败/超时→null，语义是「放弃等这一次」）与 `withTimeout`（超时 reject，底层仍可在途）刻意不同且都有注释；`classifyPollSessionState` 与 `SESSION_ACTIVE_STATES` / `SESSION_TERMINAL_STATES` 三份口径互相对齐（`DISPUTED` 既是终态也走 `finish`）。
- `pay-channel.ts`：余额恒在列表（不按余额多少过滤，注释写明「够不够由服务端说了算」）；微信端不出现支付宝渠道（12-09 F5）；`shouldAskPayChannel` 单渠道不弹。**支付宝端出现「微信免密」不是缺陷**：后端 `isChannelUsable` 不分端、微信支付分扣款是服务端调 OpenAPI，已签用户在支付宝端可正常扣；未签用户 `payscoreEnabled=false` 不出现。与 F5 的差别在于 F5 的前提是「支付宝端既无开通入口也无扣款能力」，而 §15 之后支付宝端签约入口已不暴露，`alipayAgreementEnabled` 在该端基本恒 false。
- `popup-seen.ts`：两个前缀 `promoPopupSeen:` / `promoPopupAfterCloseSeen:` 互不命中，`mapKey` 有显式 `key === mapKey` 跳过；页内 `todayKey()` 与 `markSeen` 的日期格式一致（都不补零）；淘汰按 `dayOrder` **数值**比较（注释写明字符串排序会把 `2026-11-2` 排到 `2026-11-10` 之后）；迁移结果落回 storage，读路径也迁（避免升级后老用户当天重复看到）。
- `product-thumb.ts`：`productThumb` 只取后台上传地址（本地兜底图 10-24 已下线）；`CATEGORY_GLYPH` 只认无空格分类，命中不了退 `skuName` 首字、再退「品」—— 纯展示兜底。
- `promo-slot.ts`：自有优先 → 腾讯兜底 → 不渲染，三分支纯函数，占位图已按 2026-10-21 拍板移除。
- `soft-fallback.ts`：`isMpAuthFailure`（401/403 + `UNAUTHORIZED`/`FORBIDDEN`）不 toast；其余失败必 toast（禁止 `.catch(() => [])` 静默空列表）；错误文案由 `formatRequestError` 收口（门禁类 D 禁平台英文串进 Error message）。

### 验证（本轮未改代码）

- 相关单测实跑（`npx vitest run`，consumer-mp）：**8 文件 / 54 例全绿** —— `landing-session` 11、`pay-channel` 13、`product-image` 9、`consumer-open-attempt` 5、`promo-slot` 5、`consumer-auth-session` 4、`dispute-copy` 4、`popup-seen` 3。
- 未改代码 ⇒ 未跑 `vue-tsc` / 门禁 / 产物重建。

### 收口口径修正（重要）

本轮之后，consumer-mp 的 **74 个业务源文件**（33 个 `.vue` + 41 个 `.ts`，另有 `vite-env.d.ts` 类型声明）在两份 consumer-mp 审查文档里都有记录。但「逐行过了一遍」这句话有两处需要如实限定：

1. **§9 的 11 个页面 + 4 个组件不是逐行**：该节自己写明「本轮为定向审查（脚本区通读 + 缺陷类模式扫描），**不是逐行完整审查**」（`dispute/detail`、`marketing/index`、`points/points`、`HomeLanding`、`announcements`×2、`feedback`、`help`、`policy/detail`、`report`、`messages/official-account-bind` + `device-ad-banner`、`marketing-ad-banner`、`wx-ad-slot`、`order-appeal-sheet`）。§10 补的是其中 6 个页面的模板区与脚本全文。**✅ 已于 §18 补齐**（5 个页面 + 4 个组件全文 + 6 个页面的样式区，共 4053 行）。
2. **4 个入口/配置文件在两份文档里零留痕**：`App.vue`（脚本 23 行 + CSS 令牌兜底 776 行）、`main.ts`(11)、`api/endpoints.ts`(175)、`config/api.ts`(1)。本轮**顺手读了** `App.vue` 的脚本段、`main.ts`、`config/api.ts`、`api/endpoints.ts` 全文：无缺陷（`App.vue` 只做 `installAppGuards` + `installUpdatePrompt` + `onLaunch` 里的 `ensureConsumerAuth()` → `loadRuntimeDict()`；`ensureConsumerAuth` 全分支 catch 不抛；`endpoints.ts` 所有路径参数都 `encodeURIComponent`，`smsCode(query)` 的 query 由调用方拼）。`App.vue` 的 776 行 CSS 是令牌兜底，由门禁 `check-mp-css-token-fallback`（103 个令牌）覆盖，**未逐行读**。**✅ 已于 §18 补齐**（`App.vue` 799 行含 773 行样式、`main.ts`、`api/endpoints.ts`、`config/api.ts` 全部逐行读完，共 986 行；另修正本条「`ensureConsumerAuth` 全分支 catch 不抛」的措辞——见 §18）。

### 累计未修台账（截至本节）

**缺陷台账仍为空**（无 P0/P1/P2/P3 缺陷）。本轮新增：**P3 观察 ×5**（`pay-channel` 就绪判据少一环、`consumer-auth-session` 的 `serverBootEpoch` 非有限值、`use-home-catalog` 分类筛选残留、`dispute-copy` 不可达分支 + 非数字金额、`use-auto-refresh` 的 `inFlight` 残留）+ **测试覆盖建议 ×1**（5 个文件无单测，`dispute-evidence` 优先）。

**待办（非缺陷，沿用 §16）**：芝麻先享开通后支付宝端需补签约入口（web-view 形态，上线前必须处理）；`mp-alipay/static/payscore` 三个 logo 仍在包内（12-09 登记的剩余优化项）；老客户端不带幂等键 ⇒ 积分兑换仍非幂等（等发版）。

## 18. 补审：收口口径的两处缺口（2026-12-10，逐行）

上一轮（§17）自陈「逐行过了一遍」还差两处口径：§9 的 11 个页面 + 4 个组件不是逐行、4 个入口/配置文件零留痕。本轮把这两处补齐，**只审不修**。

### 范围（本轮实际逐行读完，5039 行）

| 组 | 文件 | 行数 |
|---|---|---|
| §9 未逐行的 5 个页面 | `points/points.vue`(339)、`HomeLanding.vue`(946)、`announcements/announcements.vue`(196)、`feedback/feedback.vue`(448)、`messages/official-account-bind.vue`(79) | 2008 |
| §9 的 4 个组件 | `device-ad-banner.vue`(318)、`marketing-ad-banner.vue`(170)、`wx-ad-slot.vue`(75)、`order-appeal-sheet.vue`(395) | 958 |
| §10 只补了「模板区 + 脚本」的 6 个页面的**样式区** | `dispute/detail`(565–832)、`marketing/index`(341–622)、`report`(162–298)、`announcements/detail`(80–171)、`policy/detail`(329–412)、`help`(270–493) | 1087 |
| 零留痕的 4 个入口/配置文件 | `App.vue`(799 = 脚本 25 + 样式 773)、`main.ts`(11)、`api/endpoints.ts`(175)、`config/api.ts`(1) | 986 |

行数按 `[System.IO.File]::ReadAllLines` 实测；§17 记的「`App.vue` 脚本 23 行 + CSS 776 行」按实际为 **25 + 773**。

### 结论：**无现网缺陷**。新增 5 条 P3 观察（均无资金影响）

| 级别 | 问题 | 证据 | 影响 | 建议修法 |
|---|---|---|---|---|
| P3（观察） | `device-ad-banner` 的 **COMPLETE 可重复上报**，且切走素材时不清挂起定时器 | `scheduleComplete` 触发后 `completeTimers.delete(assetId)` 即失忆（225 行）；`onSwiperChange`(197-204) 与 `handleAdPageShow`(268-271) 都会为当前素材重挂表；`clearCompleteTimers` 只在 reset/load/页面隐藏/卸载时调，**切走时不清上一张** | ① 同一素材可多次上报 COMPLETE（回前台 / 来回滑动后重挂表）；② 手动提前滑走，挂起定时器照常触发 ⇒ 未看满时长也计完播。服务端 `AdPlayEventDeduplicator` 窗口 60s（`AdCampaignService.recordPlayEvent:358-367`），60s 外的重复照单全收 ⇒ 完播率/ROI 偏高（服务端注释自陈 `ad_play_event` 是 ROI 唯一数据来源）。无资金影响 | 加 `completed` Set（与 `impressed` 同款）判重；`onSwiperChange` 先清掉非当前素材的挂起定时器 |
| P3（观察） | `marketing-ad-banner` **加载即对全部 slides 上报 IMPRESSION** | `load()` 成功后 `slides.value.forEach((b) => report(b, 'IMPRESSION'))`(81 行)；与 `device-ad-banner`（只报当前张 + `onChange` 补报）口径不一致 | 用户未等轮播展示就离开时，未展示的素材也计曝光；服务端 60s 窗口只挡重复、不挡「首次就多报」 | 改为只报首张 + `onChange` 补报（与设备位同口径） |
| P3（观察） | `points` / `feedback` 的 load **无代际守卫**（§9 第 4 项、§10 第 5 项同族残留） | `points.vue:126-142`（`onShow` 触发，无 `loadSeq`，`finally` 无条件 `loading=false`）；`feedback.vue:178-196`（`onMineTab` / `onShow` / 提交后三处触发，`historyLoading` 同样会被旧请求提前收口） | 快速切页 / 连点时旧响应可覆盖新结果、旧请求提前关 loading（假空态 / 闪烁）；两处数据同源 ⇒ 不会出错数据 | 补 `++seq` + `if (seq !== latest) return`，loading 只由最新一代收口 |
| P3（观察） | `official-account-bind` 的 `navigateBack` 定时器未随卸载清理 | `onWebviewLoad` 内 `setTimeout(() => uni.navigateBack(), 500)`(37 行)，页面无 `onUnload` 清理 | 500ms 内用户手动返回后定时器仍会再 `navigateBack()` 一次（多弹一页）。仅微信端可达 | 存 timer id 并在 `onUnload` 清；或触发前判 `getCurrentPages().length > 1` |
| P3（观察） | CSS **字面兜底值大面积漂移**（`App.vue` 逐行读的副产品） | 脚本扫 `clients/consumer-mp/src` 全部 `.vue/.ts`：365 处字面兜底中 **189 处**与 page 块 / theme.css 声明值不一致（`--text-muted` 53、`--text-subtle` 41、`--text-primary` 23、`--brand-soft` 21、`--color-border-subtle` 18、`--warning` 13、`--radius-card` 5、`--brand-ink` 3 …）；另有 **9 处**引用了从未声明的令牌（`--text-secondary`×3、`--bg-page`、`--bg-card`、`--text-danger`、`--text-success`、`--border-color`） | 令牌已在 `page` 块声明 ⇒ 189 处兜底**恒不生效**（死兜底，维护陷阱）；将来若从 page 块删令牌或换渲染器，配色会静默跳变。`payout-authorization` 整页用私有色，与品牌色体系脱钩。门禁 `check-mp-css-token-fallback` 只查「page 块覆盖 theme.css 全部令牌」、**不比对值** ⇒ 不红 | 兜底值统一到声明值（或直接删兜底）；`payout-authorization` 的私有令牌收进 theme.css / page 块 |

### 逐行读过、**无缺陷**（留痕避免以后重复怀疑）

- `points/points.vue`：100 条上限已显式说明（审计 M5）；`logPoints` 对缺字段归零；`levelCode` 是纯大写枚举时不外泄原始码；`onShow` 先过 `ensureConsumerAuth` 再加载；无写操作。
- `HomeLanding.vue`：纯展示（props/emits，无 API 调用）；`landingError` / `showManual` / `deviceInput` 三条双向 model 用 `computed` + `emit`（注释已记 uni-mp-vue 3.0 无 `mergeModels`）；条件编译成对（微信端 `pay-score-tag` / 支付宝端「芝麻先享」文案、授权弹层文案）；错误卡动作按 `landingErrorKind` 分型；`prefers-reduced-motion` 停循环动效；热区 88rpx 由门禁覆盖。
- `announcements/announcements.vue`：走共享 `useAnnouncementsList`（§10 已补 `loadSeq`）；`expireHint` 对非有限时间返回空串；`typeLabel` 未识别类型回落原始值。
- `feedback/feedback.vue`：防重闩在 `ensureConsumerAuth` **之前**置位（2026-10-23 H1）；`readDomTextarea` / `readDomFieldValue('input')` 的 DOM 兜底与本页第一个 input（联系方式）一致；`deviceId` 上送前 `toUpperCase()`；`statusLabel` 未知状态回落「—」不编造进度（MA-146）。
- `messages/official-account-bind.vue`：URL 前缀白名单（微信授权页 + 我方同域 `/bridge?ticket=`），`decodeURIComponent` 失败落空态；`wechatOfficialStatus` 的 import 与调用都在 `#ifdef MP-WEIXIN` 内（§9 第 5 项）；地址无效时走共享 `error-state` 且保留原生导航栏（web-view 页必须）。
- `device-ad-banner.vue`：`adLoadSeq` 代际守卫在位；游客态不拉（等 `onConsumerSessionReady` 一次性重拉）；`onHide` / `onPageHide` 两套钩子都注册（注释记录组件级 `onHide` 微信端不触发）；`mediaSrc` 对相对路径补 `API_BASE_URL`；`wxAdAvailable` 用条件编译赋值（支付宝端恒 false）。
- `marketing-ad-banner.vue`：`loadSeq` 声明先于 immediate watch（TDZ 事故已留档）；失败静默清空不打扰首页；打点走 `reportPlacementEvent`（未登录入队）；`ctaPath` 统一走 `openCampaignPath` 校验。
- `wx-ad-slot.vue`：三重合取（平台支持 + 有 unit-id + 未出错）才渲染；错误只改本地状态、不上报不抛；`mpAdSupported` 用赋值避免 `vue-tsc` 重复声明告警。
- `order-appeal-sheet.vue`：证据图的 `previewEvidenceSrc` 输入恒有 `localPath`（`LocalEvidence` 只在 `dispute-evidence.ts:63` 构造，`localPath: path`）⇒ 不会出现 §10 那种空 `src` 可点；`key` 用 `localPath + idx` 不会重复；删除按钮热区用 `::after` 负 inset 扩到 88rpx；提交按钮由父级 `disputeLoading` / `refundLoading` 禁用。
- `App.vue`：`onLaunch` 无 try/catch，但 `ensureConsumerAuth`（`ensureConsumerAuthOnce` 各平台分支都 try/catch，`bootstrapConsumerSession` 三段都有兜底）与 `loadRuntimeDict`（shared 版 catch 不抛）都不会抛 ⇒ 无未捕获 rejection（唯一理论窗口是 uni storage API 自身抛错）。**修正 §17 措辞**：「`ensureConsumerAuth` 全分支 catch 不抛」不准确——`isConsumerLoggedIn()` / `uni.getStorageSync` / `setStorageSync` 在 try 之外，理论上可抛。page 块声明 110 个令牌（覆盖 theme.css 全部 103 个 + 端侧私有 `--brand-ink` / `--nav-bar-bg` 等）；H5 桌面手机框整块在 `#ifdef H5` 内，与小程序端无关。
- `main.ts`：`normalizeH5HashToHistory()` 模块加载即执行（MP 端 no-op），`createSSRApp` 与 uni 约定一致。
- `api/endpoints.ts`：全部路径参数 `encodeURIComponent`；两处「query 由调用方拼」的调用点已核 —— `sendSmsCode` 走 `toQuery` 编码、`getMyDispute` 逐参 `encodeURIComponent`；试点字面量表与门禁 `check-consumer-endpoints` 同源。
- `config/api.ts`：单行 re-export `API_BASE_URL`。
- 6 个页面的样式区：仅令牌兜底 / 间距 / 圆角，无新增裸色值、无 `!important` 滥用；`marketing/index` 的 `.market-actions .app-btn + .app-btn` 死规则已注删改（间距落在 `.market-btn-second`）。

### 收口口径（修正后，仍如实限定）

本轮之后，consumer-mp 的 **74 个业务源文件 + 4 个入口/配置文件**在两份 consumer-mp 审查文档里都有留痕；其中**明确逐行**的是：§11 的 16 个 shared-uni 模块、§14 的 12 个 utils + 3 个页面、§17 的 12 个业务文件、**本节（§18）的 5 个页面 + 4 个组件 + 6 个页面的样式区 + 4 个入口/配置文件**。

仍未逐行（如实登记，不在本轮范围）：

1. **§7 的 5 个资金/资产页面**（`balance` 343、`payout-authorization` 152、`points/redeem` 295、`coupons` 346、`member` 547，共 1683 行）——§7 自陈「定向抽检，**不是完整审查**」，§12 只对 `member` / `balance` 做了定点修复。
2. **第一轮主链路页面**（`index` 3393、`result` 1269、`orders` 829、`mine` 757、`messages` 732、`recharge` 662、`login` 685、`open-prep-drawer` 713、`HomeCartBar` 338）——方法写的是「逐文件通读主链路脚本」，不是逐行。

### 验证（本轮未改代码）

- 未改代码 ⇒ 未跑 `vue-tsc` / 门禁 / 产物重建。
- 交叉核对只读：`AdPlayEventDeduplicator`（60s 窗口）、`AdCampaignService.recordPlayEvent`、`ensureConsumerAuthOnce` / `bootstrapConsumerSession`、shared `loadRuntimeDict`、`sendSmsCode` / `getMyDispute` 的编码路径、`check-mp-css-token-fallback` 判据（只查覆盖、不比对值）。

### 累计未修台账（截至本节）

**缺陷台账仍为空**（无 P0/P1/P2/P3 缺陷）。未修项：**P3 观察 ×10** —— §17 的 5 条（`pay-channel` 就绪判据少一环、`consumer-auth-session` 的 `serverBootEpoch` 非有限值、`use-home-catalog` 分类筛选残留、`dispute-copy` 不可达分支 + 非数字金额、`use-auto-refresh` 的 `inFlight` 残留）+ 本节新增 5 条（`device-ad-banner` 完播重复上报、`marketing-ad-banner` 全量曝光、`points` / `feedback` 无代际守卫、`official-account-bind` 定时器、CSS 兜底值漂移）+ **测试覆盖建议 ×1**（§17 的 5 个文件无单测，`dispute-evidence` 优先）。

> **后续**：以上 10 条观察中的 **8 条 + 覆盖建议**已于 §19 修复；剩 2 条按用户拍板不修/单独立项（`use-auto-refresh` 的 `inFlight`、CSS 兜底值漂移）。

## 19. §17 + §18 观察修复批次（2026-12-10，8 条落地 + 2 条拍板不修）

**用户拍板前提**（2026-12-10）：

1. `pay-channel` 观察走「**改注释 + 单测钉前提**」，不动后端（`AccountDto` 不加字段 ⇒ 无 openapi / 产物影响）；
2. §18 新增的 5 条里**修 4 条行为型**，CSS 兜底值漂移（189 处死兜底）**单独立项**；
3. §7 的 5 个资金页面（1683 行）**另开一轮**逐行。

### 修复明细

| 项 | 级别 | 落地形态 | 验证 |
|---|---|---|---|
| `pay-channel` 微信免密判据注释与 DTO 不符 | P3（观察） | 注释改为如实说明：后端 `isChannelUsable:97-101` 还要求 `payscoreContractId` 非空非空白，而 `AccountDto` **不带协议号**（`AccountService:95` 只透传 flag）⇒ 前端少一环是**有意为之**，两端口径一致**依赖写入路径成对**（签约 `172-173` / 签约申请 `199-200` / 回调激活 `256-257` / 回调关闭 `269-270` / 自助解约 `655+661`）；文件头「必须同源」一句同步加了限定 | `pay-channel.test.ts` +3 例源码契约：代码只读 flag、绝不读协议号字段；注释必须写明「写入路径成对」且不得再出现「（含协议号非空）」；flag=true 即给微信渠道 |
| `consumer-auth-session` 的 `serverBootEpoch` 非有限值 | P3（观察） | `planTokenSessionApply` 改 `Number.isFinite` 判据：非有限值（NaN / 非数字串 / Infinity）按「没给」处理 ⇒ 不再把 `NaN` 写进 `consumer_server_boot`，「服务重启清会话」保护不被绕过 | `consumer-auth-session.test.ts` +1 例（NaN / Infinity / `'abc'` / null / 缺省全部 `undefined`；`0` 与 `9` 原样透传） |
| `use-home-catalog` 分类筛选残留 | P3（观察） | 新增 `watch(productCategories)`：商品刷新后若 `activeCategory` 已不在分类集合里就清掉（分类仍在则保留） | `use-home-catalog.test.ts` +2 例（分类消失被清 / 分类仍在不清） |
| `dispute-copy` 不可达分支 + 非数字金额 | P3（观察） | ① 删掉 `resolvedConsumerDetail` 里被前两支全覆盖的 `if (refunded > 0)`；② `sumLineAmountCents` 逐行 `Number.isFinite` 归零（不再让 NaN 污染整条求和） | `dispute-copy.test.ts` +4 例（不可达分支已删的源码契约 / 已结案三分支语义不变 / 全非数字 ⇒ 空文案 / 混合 ⇒ 只累加合法值且无 NaN、无占位符） |
| `device-ad-banner` 完播可重复上报 | P3（观察） | 新增 `completed` Set（与 `impressed` 同款）：定时器触发即记入，`scheduleComplete` 对已完播素材不再重挂表；`onSwiperChange` 新增 `clearCompleteTimersExcept(item.assetId)` ⇒ 切走即放弃上一张的挂起表（未看满时长不计完播）；`load` / `reset` 同步清 `completed` | 门禁全绿；与服务端 60s 窗口（`AdPlayEventDeduplicator`）交叉核对，未做端上实测 |
| `marketing-ad-banner` 加载即全量报曝光 | P3（观察） | `load()` 成功后只对**首张**上报 IMPRESSION，其余由 `@change` 补报（与 `device-ad-banner` 同口径） | 同上 |
| `points` / `feedback` 无代际守卫 | P3（观察） | 两处各补 `++seq` + `if (seq !== latest) return`：迟到的旧响应整拍丢弃，`loading` / `historyLoading` 只由最新一代收口；`feedback` 的未登录跳转也只在最新一代触发 | `vue-tsc` 绿；门禁全绿 |
| `official-account-bind` 定时器未随卸载清理 | P3（观察） | `backTimer` 存 id，`onUnload` 里 `clearTimeout` ⇒ 500ms 内手动返回后不再多弹一页 | 同上 |
| 覆盖建议：`dispute-evidence` 无单测 | 覆盖 | 新增 `src/utils/dispute-evidence.test.ts`（21 例）：`evidenceFileIds` / `absoluteEvidenceUrl` / `previewEvidenceSrc` / `removeEvidenceAt` 纯函数；`pickAndUploadEvidence` 的单航班闸、满额、拒绝授权、取消、逐张上传与每次回传、单张失败只回滚自己、超限跳过、`finally` 复位；`fetchEvidenceLocalPath` 的空 url、2xx 写缓存（token 只进 header、不进 URL）、非 2xx 不写负缓存、fail 兜底 | 21 例全绿 |

### 拍板不修 / 单独立项（2 条）

| 项 | 处置 | 理由 |
|---|---|---|
| `use-auto-refresh` 的 `stop()` 不清 `inFlight` | **不修** | `inFlight` 在共享原语 `packages/shared-uni/src/auto-refresh.ts`，其设计约束第 4 条明写「串行不叠请求」。在 `stop()` 里清掉它会让「隐藏前在途的 load」与「切回后第一拍」并发，破坏该约束并波及 merchant-mp 同源实现；收益只有「最多省一个 `intervalMs`」。要改须走「在途 Promise 复用 + 恢复后立即补一拍」，属共享原语行为变更，单独立项 |
| CSS 字面兜底值漂移（189 处死兜底 + 9 处未声明令牌） | **单独立项** | 纯视觉、当前恒不生效；改动面跨 20+ 文件，且 `payout-authorization` 的私有令牌要收进 theme.css / page 块，宜与下一次 UI 批次一起做 |

### 验证汇总（本批修复后实跑）

- `npx vitest run`（consumer-mp）：**50 文件 / 379 例全绿**（本批前 49 / 348；新增 `dispute-evidence.test.ts` 21 例，另 4 个文件共 +10 例）
- `npx vue-tsc --noEmit`：exit 0
- 格式与 lint：`npx prettier --check`（14 个改动文件）全绿（过程中 4 个文件按 prettier 规整过）；`npx eslint`（同 14 个文件）exit 0
- 门禁（29 个，均 exit 0）：`check-mp-defect-classes`、`check-consumer-endpoints`、`check-mp-template-comments`、`check-mp-a11y-coverage`、`check-mp-unit-tests-wired`、`check-line-endings`、`check-consumer-mp-extract-leftover`、`check-mp-pull-refresh`、`check-alipay-mp-wiring`、`check-alipay-mp-leak`、`check-mp-css-token-fallback`、`check-ui-barehex-ratchet`、`check-mp-touch-target-ratchet`、`check-consumer-template-and-tx-scope`、`check-mp-emoji-icon`、`check-mp-payscore-copywriting`、`check-ui-review-202612-contracts`、`check-no-inline-money-math`、`check-money-yuan-prefix`、`check-feature-flags`、`check-competitor-benchmark`、`check-openapi-regen-required`、`check-audit-gates-wiring`、`check-ui-spacing-ratchet`、`check-consumer-scan-reason`、`check-alipay-recharge-settled`、`check-pending-order-pay-cta`、`check-shopping-action-bar`、`check-shared-dist-fresh`
- **双端产物已重建并抽检**（见 §20）；未做：**真机复测**（本批结论为源码级 + 单测级 + 产物级）。

### 累计未修台账（截至本节）

**缺陷台账仍为空**（无 P0/P1/P2/P3 缺陷）。未修项：**P3 观察 ×2** —— `use-auto-refresh` 的 `inFlight`（判断为不修，理由见上）、CSS 兜底值漂移（单独立项）。

> **后续**：§21 补审（§7 的 5 个资金页面，1683 行）另新增 **P3 观察 ×9**（其中 1 条属后端侧、客户端无缺陷）+ 轻微 ×4，见该节台账。

**待办（非缺陷）**：芝麻先享开通后支付宝端需补签约入口（web-view 形态，上线前必须处理）；`mp-alipay/static/payscore` 三个 logo 仍在包内（12-09 登记的剩余优化项）；老客户端不带幂等键 ⇒ 积分兑换仍非幂等（等发版）；§7 的 5 个资金页面（1683 行）逐行补审另开一轮。

## 20. 双端产物重建与产物级抽检（2026-12-10 19:46）

§19 的 8 条修复此前**只在源码层**（上一次产物是 17:32 构建的）。本节按用户指示重建两端并抽检。

### 重建结果

| 产物 | 结果 |
|---|---|
| `dist/build/mp-weixin` | `build:mp-weixin` 全链绿：`check-mp-scoped-hash` OK、`inject-miniapp-env` release（appid `wx6dacefb3671de630`、urlCheck=true）、`mark-mp-build-kind` release（`2026-12-10T11:46:09Z`）、`check-mp-release-bundle` OK（无回环基址）；0.94 MB / 279 文件 |
| `dist/build/mp-alipay` | `build:mp-alipay` 全链绿：`inject-alipay-mp-env` release（appid `2021007118617439`）、`mark-mp-build-kind` release（`2026-12-10T11:46:27Z`）、`check-mp-release-bundle` OK；另跑 `check-alipay-mp-leak` **OK（36 个 .axml + app.json 零竞品字样泄漏）**，`verify-alipay-mp-leak` 4 负向 + 基线绿 + 主入口严格档全过；1.17 MB / 231 文件 |

### 抽检：§19 的 8 条修复是否真落进包

**标识符级（支付宝端产物未混淆，全部命中）**：`clearCompleteTimersExcept`（`device-ad-banner` 的 `onSwiperChange` 调用在位）、`completed`（声明 + `load` 里 `clear()` + `scheduleComplete` 的 `completed.has` 判重与定时器内 `completed.add`）、`loadSeq`（`points`）、`historySeq`（`feedback`，含「未登录跳转只在最新一代触发」）、`Number.isFinite`（`consumer-auth-session` 的 `serverBootEpoch`、`dispute-copy` 的 `sumLineAmountCents`）、`use-home-catalog` 的 `watch(productCategories, …)`；`dispute-copy` 里 `已结案：已退款` **0 命中**（不可达分支确已删除）。

**结构级（微信端产物已混淆，逐段读编译结果）**：

- `pages/points/points.js`：`let s=0; async function u(){const a=++s; … if(a!==s)return; … finally{a===s&&(n.value=!1)}}` —— 代际守卫 + loading 只由最新一代收口。
- `pages/feedback/feedback.js`：`const t=++y; … void(t===y&&e.index.navigateTo(…))` / `if(t!==y)return;` / `finally{t===y&&(c.value=!1)}`。
- `components/device-ad-banner.js`：`if(I.has(e.assetId))return;` + 定时器内 `I.add(e.assetId)`；`reset` 里 `f.clear(),I.clear()`；`clearCompleteTimersExcept` 以内联函数形式在 `onSwiperChange` 前定义。
- `components/marketing-ad-banner.js`：`c.value=(a||[]).filter(…); const n=c.value[0]; n&&m(n,"IMPRESSION")` —— 只报首张（不再 `forEach` 全量）。
- `pages/messages/official-account-bind.js`：`o=setTimeout(()=>{o=null,t.index.navigateBack()},500)` + `t.onUnload(()=>{null!==o&&(clearTimeout(o),o=null)})`。
- `utils/consumer-auth-session.js`：`i=null!=e.serverBootEpoch&&Number.isFinite(t)?t:void 0`；`utils/dispute-copy.js`：`t+(Number.isFinite(n)?Math.max(0,n):0)`；`composables/use-home-catalog.js`：`e.watch(o,e=>{a.value&&!e.includes(a.value)&&(a.value="")})`。

**无产物痕迹（仅源码层）**：`pay-channel.ts` 只改注释与单测，产物不含注释 ⇒ 只能靠源码 + 单测钉住（`pay-channel.test.ts` 3 例源码契约）。

### 未做

- 真机复测（§6 的 13 条 + 本轮曝光 / 完播口径）仍未做；本节结论为**产物级**。
- 未提交、未推送。

## 21. 补审：§7 的 5 个资金/资产页面（2026-12-10，逐行）

§7 当轮自陈「定向抽检，**不是完整审查**」，§12 只对 `member` / `balance` 做了定点修复。本轮把这 5 个页面逐行读完，共 **1683 行**：`balance.vue`(343)、`payout-authorization/authorization.vue`(152)、`points/redeem.vue`(295)、`coupons.vue`(346)、`member/index.vue`(547)。**本轮只审不修**。

### 结论：**无现网缺陷**。新增 9 条 P3 观察（1 条属后端侧）+ 4 条轻微

| 级别 | 问题 | 证据 | 影响 | 建议修法 |
|---|---|---|---|---|
| P3（观察） | `balance` 的 `loadAccount()` **无代际守卫**，且 `refreshAll` 三个入口互不互斥 | `canRefresh: () => !loading.value && page.value === 0`，而 `loading` 只在 `loadTransactions` 里置位 ⇒ `loadAccount` 在途期间它仍为 false；`onShow` / 下拉是**直接调用** `refreshAll`，不经轮询器的 `inFlight` ⇒ 慢网下 onShow 那拍未回 + 8s 轮询 tick 可并发两拍 | 账户请求重复，且**旧响应可覆盖新余额**（列表侧有 `txSeq` 保护、账户侧没有）。无资金写操作，仅展示 | `loadAccount` 补 `++seq` + `if (seq !== latest) return`；或让 `refreshAll` 期间置一个共享在途闩并纳入 `canRefresh` |
| P3（观察） | `balance` 账户加载失败**不提示** | `loadAccount` 的 `catch` 只把 `balanceYuan` 置 `--`、`frozenYuan` 置 `¥0.00`；`error-state` 只覆盖流水区 | 用户看到 `--` 却不知道余额没刷新（尤其下拉刷新后） | 失败给一条 toast 或在余额区加一行「余额刷新失败」 |
| P3（观察） | `authorization` 页**无 `ensureConsumerAuth`** | 全页只 import `consumerApi`；其它资金页（balance / redeem / coupons / member）都在 `onShow` 先过登录守卫 | 入口在 `mine.vue:157` 有 `authed && canUsePayoutAuthorization` 双门控，但**深链/扫码直达本页**时未登录只会显示后端 401 文案，不引导登录 | `onShow` 补 `ensureConsumerAuth()`，未登录跳登录页带 redirect |
| P3（观察） | `authorization` 页与后端注释对「拉起授权页的 JSAPI」说法不一致 | 本页用 `wx.requestMerchantTransfer({ mchId, appId, package })`（注释写明「官方 JSAPI 4015930512，无 uni 包装」）；后端 `WechatPayoutAuthorizationController` 注释写「用微信 JSAPI（`wx.openBusinessView`）拉起授权页」 | 实现与本页注释自洽（三参齐备 + `canIUse` 门控），属**文档口径漂移**，易误导后来者 | 统一成实际使用的 `requestMerchantTransfer`（后端注释一并改） |
| P3（观察） | `redeem` 的 `load()` **无代际守卫**（§18 修掉的 `points.vue` 同族残留） | `onShow` 与兑换成功后的 `await load()` 可并发；`finally` 无条件 `loading.value = false` | 旧响应可覆盖新结果、旧请求提前关 loading | 补 `++seq` + `if (seq !== latest) return`，loading 只由最新一代收口 |
| P3（观察） | `coupons` 券列表**无分页 / 无上限** | 后端 `CouponService.listUserCoupons` 走 `findByUserIdAndStatus` / `findByUserIdOrderByCreatedAtDesc`，**都没有 limit**；页面每次切 tab 整库拉取 | 券多的用户每次切 tab 都是全量请求与渲染；与 §12 会员页残留同源 | 后端补分页（或前端只拉首屏 + 触底续页）；与「即将到期数」接口一起做 |
| P3（观察，**后端侧**） | 「已过期」页签取数按**库里** `status='EXPIRED'`，日批没跑时漏已过期券 | `listUserCoupons(userId, "EXPIRED")` → `findByUserIdAndStatus`（库内状态）；而 `effectiveStatus(uc, now)` 才按 `expire_at` 判过期。MA-026 修了读面状态与「未使用」页签过滤，**没修「已过期」页签的取数口径** | 日批（`expireOverdueCoupons`）没跑时，已过期但库里仍是 UNUSED 的券**不出现在「已过期」页签**（只在「全部」里显示为已过期）；客户端无缺陷 | 后端「已过期」取数改为 `status IN (EXPIRED) OR (UNUSED AND expire_at < now)` |
| P3（观察） | `member` 的 `load()` **无代际守卫**（同族残留） | `onShow` 与 `error-state` 重试可并发；`finally` 无收口判据（`load` 无 loading 闩，只有 `loadError`） | 旧响应可覆盖新档案 | 同上补代际守卫 |
| P3（观察） | `member` 的 `priceDiscountPct` 文案易被读成「打 5 折」 | 后端 `applyMemberPriceDiscount`：`factor = 1 - pct/100`（写侧钳 0–90，注释「如 5 → 95 折」）；页面写「会员折扣 {{ pct }}%」/「结算享 {{ pct }}% 会员折扣」 | 语义不算错，但「5% 会员折扣」容易被理解成「打 5 折」，与实际「95 折」相反 | 文案改「立减 5%」或「95 折」 |

**轻微（不列级）**：① `redeem` 库存为 0 时用 `showSuccess('已兑完')`（成功态图标表达「已兑完」）；② `coupons` 的 `fromMsg` 只写不读（模板零引用，深链高亮实际靠 `preferredId` + `displayList` 置顶）；③ `member` 的 `softFallback` 失败返回 `[]` ⇒ 「N 张券即将过期」静默消失而 `couponCount` 仍在（短暂口径不一致）；④ `authorization` 的 `busy` 在 `finally` 复位，而 `requestMerchantTransfer` 是回调式 ⇒ 微信授权页还开着时按钮已恢复可点（授权页模态，实际点不到）。

### 逐行读过、**无缺陷**（留痕避免以后重复怀疑）

- `balance.vue`：§12 修的 `txSeq` 代际守卫在位（reset 可抢占在途追加，追加仍受 `hasMore` / `loading` 闩）；`hasMore` 用 `Math.max(total, 已加载)` 防旧 `total` 把「还有下一页」误判为 false；`isHoldType` 的四类与后端 `BalanceLedgerService.holdSignedAmount`（`PREAUTH_FREEZE` / `BALANCE_REFUND_FREEZE` 负、`PREAUTH_RELEASE` / `BALANCE_REFUND_RELEASE` 正）**逐字一致**，纯冻结/释放不带正负号（避免与并列的「余额 ¥x」互相矛盾）；`formatTransactionAmount` 对 NaN / 0 兜底；`transactionId` = `operationId`（DTO 注释），追加去重不会误丢（`t.transactionId &&` 是纯防御）；轮询 60s 封顶且 `page !== 0` 不轮询（不吞翻页结果）；全页无写操作，金额一律走 `fmtMoney` / `availableCents` 单一源。
- `authorization.vue`：入口双门控（`mine.vue:157` 的 `authed && canUsePayoutAuthorization` + `onPayoutAuthorization` 内再判一次，`canUsePayoutAuthorization` = `account.operator === true`）；后端 openid **只从登录态反查**（`WeChatPayoutAuthorizationService`，不收前端传参）、`displayName` 可选（缺省用昵称）、资金授权有审计留痕（`WECHAT_PAYOUT_AUTHORIZE`）；条件编译成对（支付宝端只渲染说明卡、无按钮；非微信端点按钮给「请在微信中打开本页完成开通」）；`canIUse('requestMerchantTransfer')` 版本门控 + 低版本 `showModal`；`errMsg` 区分 cancel / 其它；`packageInfo` + `mchId` 缺失时抛错不静默。
- `redeem.vue`：§16 的幂等键在位 —— `ensureRedeemIdempotencyKey(itemId)` 同一意图复用同一键、成功才 `clearRedeemIdempotencyKey`、失败不清键（响应丢失后重试不重复扣分 / 发券；服务端 `sourceRef = "REDEEM:" + itemId + ":" + key` 的幂等预检在任何副作用之前）；`redeeming` 单航班闸（兑换中其它按钮全禁用）+ `itemId` 缺失直接拒绝（避免 `/points/redeem/undefined`）+ 库存 / 积分前置校验（服务端仍权威）；`costOf` / `stockOf` 对可选字段按 0 兜底（消掉 `undefined <= 0 === false` 的恒假判断）；券面 / 门槛用 `centsToYuanDigits`（不带 ¥，与「元」字搭配），无内联金额运算；成功后 `await load()` 刷新积分与库存。
- `coupons.vue`：`couponLoadSeq` 代际守卫在位（切 tab 与 `onShow` 并发不串味，loading 只由最新一代收口）；失败时旧 tab 数据仍渲染 ⇒ 弹 toast（避免「tab 高亮与内容错位」被静默）；`preferred_coupon_id` 读取做了 `Number.isFinite && > 0` 校验；`displayList` 只把优先券置顶、其余顺序稳定；「设为优先使用」只对 `UNUSED` 渲染、取消会 `removeStorageSync`；`expireSoon` 只对 UNUSED 且 0–3 天；`formatTime` 取日期部分、空值回落「暂无」；`deviceScopeText` 未知值回落「适用范围 X」不编造。
- `member/index.vue`：**单位口径已核** —— `Member.totalSpent` / `minSpent` / `maxSpent` 是**元**（`Member` 注释明确「等级规则本身就是元」），`spentToNextLevel` 是元向上取整 ⇒ 本页 `formatYuan` 用法正确（不是分）；`pointsRate` 语义与文案一致（后端 `earnPoints` = `rate × 实付分/100` 向下取整 ⇒ 「¥1 = X 分」）；§12 的两步券加载在位（0 张可用 ⇒ 零请求；> 0 ⇒ 只拉 UNUSED，到期数只数 UNUSED 且 `t > now && t - now <= 7d`）；`levelsConfigured` 门控（未配档位时不渲染「已达最高等级」与「等级说明」，不谎报）；`progressWidth` 给 2% 最小可见宽度但不夸大（文案如实）；`formatYuan` 纯字符串实现（注释记录部分微信环境无 `Intl`），千分位 / 两位小数 / 负数都正确；`goOrders` / `goShop` 用 `switchTab`（`pages.json` tabBar 确含 `pages/orders/orders` 与 `pages/index/index`）；`benefits` 由档位规则生成（不再写死营销话术）；`menuIcon(b.mark)` 入参是字面量（§11 结论：无路径穿越风险）；error-state 提示「会员数据可能不是最新」（旧数据保留展示，不谎称最新）。

### 验证（本轮未改代码）

- 未改代码 ⇒ 未跑 `vue-tsc` / 门禁 / 产物重建。
- 交叉核对只读：`BalanceLedgerService.holdSignedAmount`、`BalanceTransactionDto`、`CouponService.listUserCoupons` / `effectiveStatus` / `countAvailable`、`Member` / `MemberProfileDto` / `MemberLevelRuleDto` / `ConsumerMemberFacade.profile` / `MemberService.earnPoints` / `applyMemberPriceDiscount`、`WechatPayoutAuthorizationController` / `WeChatPayoutAuthorizationService`、`mine.vue` 入口门控、`pages.json` tabBar。

### 累计未修台账（截至本节）

**缺陷台账仍为空**（无 P0/P1/P2/P3 缺陷）。未修项：**P3 观察 ×11** —— §19 剩 2 条（`use-auto-refresh` 的 `inFlight`〔判断为不修〕、CSS 兜底值漂移〔单独立项〕）+ 本节 9 条（`balance` 账户无代际守卫、`balance` 账户失败无提示、`authorization` 无登录守卫、`authorization` JSAPI 注释口径、`redeem` load 无代际守卫、`coupons` 列表无分页、`coupons`「已过期」页签取数口径〔**后端侧**〕、`member` load 无代际守卫、`member` 折扣文案易误读）+ 轻微 ×4（见上）。

> **后续**：§22 补审（主链路 9 个页面，实测 **9822 行**）另新增 **P3 观察 ×17** + 轻微 ×8，见该节台账。

**待办（非缺陷）**：芝麻先享开通后支付宝端需补签约入口（web-view 形态，上线前必须处理）；`mp-alipay/static/payscore` 三个 logo 仍在包内（12-09 登记的剩余优化项）；老客户端不带幂等键 ⇒ 积分兑换仍非幂等（等发版）。

## 22. 补审：第一轮主链路 9 个页面（2026-12-10，逐行）

第一轮的方法写的是「逐文件通读主链路脚本」，不是逐行。本轮把这 9 个文件逐行读完，**实测 9822 行**（`[System.IO.File]::ReadAllLines` 口径；§21 按 `Measure-Object` 估的 9378 行偏小）：`index/index.vue`(3575)、`result/result.vue`(1323)、`orders/orders.vue`(864)、`mine/mine.vue`(798)、`messages/messages.vue`(761)、`recharge/recharge.vue`(698)、`login/login.vue`(722)、`components/open-prep-drawer.vue`(739)、`components/HomeCartBar.vue`(342)。**本轮只审不修**。

### 结论：**无现网缺陷**。新增 17 条 P3 观察 + 8 条轻微

| 级别 | 问题 | 证据 | 影响 | 建议修法 |
|---|---|---|---|---|
| P3（观察） | `open-prep-drawer` 每次打开都直打公开配置 | `onMounted` 里 `consumerApi.consumerPublicConfig()`（217 行），未走 `loadConsumerFlags()` 缓存 | 每次开抽屉一次请求（§9 第 3 项同族；`dispute/detail`、`help`、`order-detail`、`verify` 已改） | 改 `loadConsumerFlags()` |
| P3（观察） | `open-prep-drawer` 支付宝端仍渲染「开通支付宝免密」按钮 | `showAlipaySign` + `#ifndef MP-WEIXIN`（61-69 行）；`onSignAlipay` 的 pending 分支只弹「暂未开放」说明 | 与 §15 对 `verify.vue`「支付宝端不暴露签约入口」的拍板不一致；芝麻先享未开通时点击只得后端报错 | 支付宝端按 §15 同口径收窄（不暴露 + 如实说明） |
| P3（观察） | `recharge` 的 `onShow` 链无代际守卫 | `loadConfig` / `loadBalance` / `loadRecords` / `loadRefundRequests` 四个请求都无 `seq`；`recordsLoading` 在 `finally` 无条件收口 | 反复切页时旧响应可覆盖新结果、旧请求提前关 loading | 补 `++seq` + `if (seq !== latest) return` |
| P3（观察） | `recharge` 的 `cancelPendings()` **假成功** | 逐笔 `cancelRecharge` 的异常被 `catch {}` 吞掉（619-621 行），最后无条件 `showSuccess('已清理')` | 部分/全部失败时仍提示「已清理」，用户以为待支付单都清了（与项目教训「批量部分失败必须带原因」相悖） | 统计成功/失败条数，失败带单号提示 |
| P3（观察） | `recharge` 的 `pendingCount` / 清理只覆盖首屏 20 条 | `listRecharges(0, 20)` 无分页；`pendingCount` 从 `records` 算 | 「清理 N 笔待支付」的 N 可能少于实际 | 后端分页或清理接口按状态全量处理 |
| P3（观察） | `recharge` / `login`(H5) / `messages` / `mine` / `index` 仍直打公开配置 | `recharge:514`、`login:478`、`messages:292`、`mine:566`、`index:1761`（后者顺带 `seedConsumerFlags`） | 每次进页/开抽屉一次公开配置请求；`messages` 更把它放进 `Promise.all` 且未 `softFallback` ⇒ 公开配置不可用时**整页消息中心加载失败**（同页 `pendingOrderCount` 已用 softFallback，口径不一致） | 统一走 `loadConsumerFlags()`；`messages` 至少 `softFallback` |
| P3（观察） | `orders` 的 `load()` 把 `await ensureConsumerAuth()` 放在 try 之外 | 698 行在 `try` 之前；`onShow` / 下拉未 catch | 该调用抛错时 `loading` / `booting` 永不复位（卡骨架屏）+ 未捕获 rejection。理论窗口＝uni storage API 抛错（`isConsumerLoggedIn` / `shouldSkipSilentAuth` 在 try 外）；同族：其它页 onShow 链同样无 catch | 把鉴权 await 挪进 try，或 onShow 侧兜底复位 |
| P3（观察） | `messages` 的 `load()` 的 `finally` 未按代际收口 | `finally { loading.value = false }`（311 行）未判 `seq === loadSeq` | 迟到的旧响应可提前关掉新请求的 loading（与 §12 `marketing/index` 的修法不一致） | 加 `if (seq === loadSeq)` |
| P3（观察） | `messages` 的 `unread` ref 只写不读 + 无用请求 | 155 声明、298/418 赋值，模板与 computed 零引用（角标由 `filterCountSuffix` 从 `list` 算）；`notificationUnreadCount()` 仍在 `Promise.all` 里 | 每次进页多一次无人消费的请求；模板顶部注释「`unread` ref 也必须保留…共 8 处引用」已与现状不符 | 删 `unread` 与该请求，或让角标改用它 |
| P3（观察） | `messages` 两处深链参数无人消费 | RECHARGE 分支传 `/pages/recharge/recharge?orderId=`，但 `recharge.vue` 无 `onLoad`；RECALL/CAMPAIGN/MARKETING 传 `/pages/marketing/index?campaignId=`，但 `marketing/index.vue` 的 `onLoad` 只开分享菜单 | 用户点「充值到账 / 活动」消息只是打开页面，看不到那笔单/那个活动（对比 `announcements/detail` 读 `query.id` ✓ 口径正确） | 目标页消费参数（高亮/滚动到该单），或深链去掉无效参数 |
| P3（观察） | `mine` 的 `onShow` 链无代际守卫 | `accountLoading` 有 finally 收口，但并发 `onShow` 时旧 `account()` 响应可覆盖新账户 | 快速切 tab 时余额/支付就绪态可能显示旧值 | 补代际守卫 |
| P3（观察） | `result` 的 `loadBySession` 把所有错误都当成「识别中」 | 内层 `catch { recognizing.value = true }`（655-657 行）吞掉 `getSessionOrder` 的**全部**错误（含 500 / 401） | 非「尚未落单」类错误时页面长期停在「账单生成中」，轮询 180s 封顶后仍无错误态，用户看不到失败原因 | 只把「未落单 / 404」当识别中，其余落错误态 |
| P3（观察） | `result` 的 `submitRefund` 未带 `clientRefundId` | `buildOrderRefundBody` 支持该字段，但本页只传 `reason` / `evidenceFileIds` / `restoreInventory` | 与订单详情页按行退款的幂等键口径不一致；服务端状态守卫兜底，但「响应丢失后重试」缺客户端幂等键 | 与订单详情页同口径带 `clientRefundId` |
| P3（观察） | `index` 死代码 / 死绑定（与 `HomeCartBar` 两侧残留） | `HomeCartBar` 声明 `refresh` / `needHelp` emit 但从不 emit；`index.vue` 仍绑 `@refresh="refreshSessionNow"`（296）与 `@need-help="onLiveNeedHelp"`（297）⇒ `onLiveNeedHelp`（1738-1757）永不可达；`_contactOps`（1728-1735）零调用方；`:poll-refreshing`（285）传进组件但组件未使用 | 与 §3「不恢复求助/刷新入口」的拍板一致，但两侧残留会误导后来者以为入口还在 | 删两侧死声明/死绑定/死函数 |

**轻微（不列级）**：① `open-prep-drawer` 的 `waitPayScoreSettled()` 以 `void` 触发，抽屉关闭/卸载后仍继续轮询最多 9s；② `recharge` 的 `listBalanceRefunds()` 无分页、`amounts` 的 `text` 字段未被使用、「当前余额」用 `balanceCents`（含冻结）与余额页/抽屉的「可用余额」= `availableCents` 用词不一致；③ `orders` 的 `payingOrder` 是全局标记（多张待支付单时任一张支付中会让所有卡显示「支付中…」）、tab 徽标 `countBy` 不含关键词过滤；④ `mine` 的 `onLogout` 未清 `unreadCount`（退出后消息中心行仍显示旧未读数，直到下次 onShow）、`goVerify(channel?)` 的 `channel` 形参无调用方传值、昵称长度（1-20）客户端不校验；⑤ `result` 的 `loadSubscribeTemplateId()` 直打公开配置（`void`，不阻塞主流程）；⑥ `index` 的 `finishSession` 在 `await delay(1200)` 后无条件 `redirectTo`（用户已离开本页时也会跳结果页）、`goReport` 可能带空 `deviceId=`（无害）；⑦ `index` 样式里 `.category-chip::after` 重复声明两次（等价覆盖）；⑧ `index` 末尾非 scoped `<style>` 重复声明 `.landing-host`（与 scoped 版本等价）。

### 逐行读过、**无缺陷**（留痕避免以后重复怀疑）

- `HomeCartBar.vue`：纯展示；live 态只显示「请关门」（2026-12-08 拍板），mock 才显示购物车；金额由父级格式化传入，无内联金额运算；`role="status"` + `aria-live` 齐备；热区 88rpx。
- `open-prep-drawer.vue`：`runWeChatRecharge` live 分支是 `requestPayment` + `pollRechargePaid(20×1.5s)` 到 PAID 才 resolve ⇒ `showSuccess('充值成功')` 非假成功，轮询超时抛错时**不清 pending**（保留 resume 兜底）；`onAlipayRecharge` 按 `settled` 分支（F4）；三个充值都带 `secureRandomToken` 幂等键 + `busy` 单航班闸；`payReady` watch 带 `immediate`（避免初始即就绪时 `done` 永不 emit）；配置失败全 fail-closed；金额全部走 `fmtMoney` / `availableCents` / `preauthYuanLabel`，`quickRechargeCents = preauthCents`（柜机 > 配置 > 默认）；`signFormHtml` 复用为微信 `apply_permissions_token`（`AccountService:191-195` 注释明确）。
- `recharge.vue`：退余额幂等键 V343（`watch(refundAmountCents)` 换键＝新意图，失败保留原键、成功清零触发换键）+ `buildBalanceRefundBody` 收口；金额边界预检用 `Math.round(yuan*100)`、最终值用 `yuanToCents`（拒科学计数法）；`onWeChatRecharge` 先订阅再充值；取消单笔有 confirm + `cancelling` 闩；`goBack` 失败回落 `switchTab`；`visibleRecords` 过滤 CANCELLED 后取 20 条并明示「仅展示最近 20 条」。
- `login.vue`：F1（P0）在位（`performPhoneLogin` 不再发第二次微信登录，一键登录走 `onWxPhoneLogin` 带 `phoneCode`）；`decodeRedirectParam` 强制以 `/` 开头 ⇒ 无开放重定向；`finishLogin` 对 tabBar 页 `switchTab`、其余 `redirectTo` + 失败回落（**当前无调用点给 tabBar 页带 query**，故 `split('?')[0]` 丢 query 暂无影响）；`onWxPhoneLogin` 未复位 `wxMode`，但 `onLogin` 开头会置 false、`runMiniProgramWxLogin` 的 finally 也会复位 ⇒ 无可见影响；图形验证码按需加载 + 密码失败即置 `captchaRequired` 并刷新（一次性消费）；60s 冷却在 onHide 停表 / onShow 续跑 / onUnload 清理；`isAllowedWechatOauthUrl` 域名白名单 + 假授权码仅 dev 构建；演示账号仅 `isDev`。
- `orders.vue`：`loadSeq` 在 load/loadMore 共用，配合 `loading` / `hasMore` / `loadingMore` 闩与「load 入口无条件复位 loadingMore」⇒ 无分页死锁 / 翻页污染；P2-4 自动续页（`ensureFilteredMatchesLoaded` + 10 页上限 + `filterAutoCapped` 文案）在位；60s `ensureConsumerAuth` 节流；`discountCents` 三档（券+会员+活动）同口径、`refundCents` 只信服务端；轮询 10s / 300s 封顶 / `canRefresh` 要求 `pageIndex===0`；`applyPendingFilterFromStorage` 一次性消费；关注区在 issue 档隐藏（避免同一数组渲染两次）。
- `messages.vue`：服务号状态只在微信端拉（P3-1 修复在位）；`onOpen` 先标记已读（失败静默）再跳转，`goByBiz` 按 bizType 分流、DISPUTE 用数字判 ticketId/sessionId；COUPON 深链设 `preferred_coupon_id` + `tab=UNUSED&fromMsg=1`（与 coupons.vue 读取口径一致）；通知偏好乐观更新 + 失败回滚；订阅横幅按本机回执记账；100 条上限明示。
- `mine.vue`：`onShow` 用 try/finally 包住 `accountLoading`（比 orders 的 load 更稳）；解约用后端返回账户整份替换 + 按调用前后 `passwordFreeReady` 差异给文案；三个体验充值走 `mine-recharge-copy` 单源文案 + `mineRechargeIdempotencyKey`；`wechatUserSub` 条件编译赋值（P3-4 产物级收口）；`maskedPhone` 对微信 openid 占位不展示；`goReport` / `goFeedback` 带 `deviceId`（与 report/feedback 的 onLoad 口径一致）；`goPayoutAuthorization` 二次门控；注销 409 文案服务端直出。
- `result.vue`：`onLoad` + `onShow`（`pageShowCount` / `loadedKey` / merged query）分工明确；`bootstrap` 同键短路 + 状态复位、`retryLoad` 先清 `loadedKey`；错误分型（缺参数 / 404 ⇒ 不给「重试」）；`applyOrderSnapshot` 是唯一写入口、终态才弹「关门后」活动窗；轮询 3s / 180s 封顶 / `canRefresh` 排除申诉·退款·支付在途；退款成功后 `await refreshQuietly()` 回读快照（P1-8）、金额全取服务端 `totalAmountCents`；`baseCents` 用 gross（MA-029）；申诉提交后清 `loadedKey` 重拉；关门后弹窗走 `createPopupSeenStore` + `isSafeCampaignPath`。
- `index/index.vue`：`onShow` 的 `showSeq` 代际守卫 + 顺序（配置 → 弹窗 → 鉴权 → `onAuthenticatedShow` → 恢复轮询〔C-1 兜底〕→ 设备轮询仅登录态）；`startShoppingFlow` 全链（断网拦截 → `beginCabinetEntry` 门闩/并发/柜号白名单 → 鉴权 → `ensureCanOpenDoor`〔`prepAccount` 无条件赋值 P2-3〕→ `prepareDeviceForOpen` → `openDeviceSession`）与 finally 复位；`openDeviceSession` 的 `Promise.allSettled` + `withTimeout` 双路；`handleSessionOpenResult` 的 P0-4 旧键 409 → 换新键重开 → `adoptOrphanSession` 宽限期 + 退避（C-2）→ 失败 `markOpenFailed`（清目录/名称/状态 + `resetCatalogFilter`，P3-5）；`rejectEntryWhenSessionActive`（C-3）；`cancelOpening` 的 M25 在途不可取消；`ensureCanOpenDoor` 的 `prepResolve` 挂起/释放成对且二次进入被 busy 门挡住（无悬挂路径）；`applySessionView` 状态/文案/倒计时/离开 OPENING 复位 `opening`；`useSessionPoll` 接线（F2 三态返回在位）；`finishSession` 的 `resolveSessionBill`（金额未知=null 不误报 0 元）+ `showBillToast(金额, 状态)` + `finishingSession` 闩（C-P2-10）；`onScan` 分型（P2-6）；`resolveEntryChannelForUi`（F3）；`showPayScoreTag` / `cartPayChannelText`（P2-3）；`productCellInteractive`（P3-6）；`normalizeProducts`（C-22 丢弃非法库存）+ `clampSelectionToStock`；`refreshDeviceStatus` 未登录不请求、401 停轮询；mock 关门 `closeDoorDemo` 按库存夹取后 `updateSessionCart`（含空列表）再 `demoCloseSession`；演示态金额为前端自算且仅用于 mock 展示（真实扣款以关门识别为准）。

### 验证（本轮未改代码）

- 未改代码 ⇒ 未跑 `vue-tsc` / 门禁 / 产物重建。
- 交叉核对只读：`utils/recharge.ts`（`runWeChatRecharge` / `runAlipayRecharge` / `pollRechargePaid` / `forgetPendingRecharge`）、`AccountService:191-195`（`signFormHtml` 复用口径）、`money-ui-contracts.buildOrderRefundBody` / `canRefundOnResultPage`、`feature-flags.loadConsumerFlags` / `seedConsumerFlags`、`form-bind.readDomPassword`、各深链目标页的 `onLoad`（`recharge` 无、`marketing` 只开分享、`announcements/detail` 读 `query.id`）、`messages.vue` 内 `unread` 的全部引用点。

### 累计未修台账（截至本节）

**缺陷台账仍为空**（无 P0/P1/P2/P3 缺陷）。未修项：**P3 观察 ×28** —— §19 剩 2 条 + §21 的 9 条 + 本节 17 条；**轻微 ×12**（§21 的 4 条 + 本节 8 条）。

**待办（非缺陷）**：芝麻先享开通后支付宝端需补签约入口（web-view 形态，上线前必须处理）；`mp-alipay/static/payscore` 三个 logo 仍在包内（12-09 登记的剩余优化项）；老客户端不带幂等键 ⇒ 积分兑换仍非幂等（等发版）。

> **至此 consumer-mp（微信 + 支付宝双端）的页面、组件、组合式、utils、入口/配置，以及它实际依赖的 `shared-uni` 全部模块，均已逐行审过一轮**（§11 / §14 / §17 / §18 / §21 / §22）。

## 23. §22 高优观察修复批次（2026-12-10，16 条落地）

**用户拍板前提**（2026-12-10）：

1. `open-prep-drawer` 支付宝端「开通支付宝免密」按钮按 **§15 口径收窄**（不暴露 + 如实说明），并同步改 §6 真机复测清单 #4 的预期；
2. `messages` 两处深链参数（`recharge?orderId=` / `marketing?campaignId=`）**去掉无效参数**（目标页不消费；真要定位那笔单 / 那个活动需另做高亮交互）。

### 修复明细

| 项 | 落地形态 | 验证 |
|---|---|---|
| `recharge` 清理待支付**假成功** | `cancelPendings()` 逐笔统计成败：全成功弹「已清理 N 笔待支付」；有失败则 `showLongError` 给「已清理 X 笔，Y 笔失败（单号…）」，失败单号取 `displayBizNo` | 新增 `recharge-cancel-pendings.test.ts`（3 例源码契约） |
| `recharge` `onShow` 链无代际守卫 | 新增 `pageSeq`：`loadConfig` / `loadBalance` / `loadRecords` / `loadRefundRequests` 都带 `seq` 参并判 `seq !== pageSeq`；`recordsLoading` 只由最新一代收口 | 同上 |
| `result` 把所有错误都当「识别中」 | `loadBySession` 内层 catch 改为**只有 404**（后端 `SettlementOrderSupport.getOrderBySession` 的 `ORDER_NOT_FOUND`）才置 `recognizing`，其余落错误态（可重试） | 新增 `result-session-and-refund.test.ts`（3 例） |
| `result` 全额退款缺客户端幂等键 | 新增 `ensureRefundClientId(oid)`：同一订单同一次意图复用同一个键（`oid-时间戳-secureRandomToken(6)`，与后端 `@Size(max=128)` 对齐），`buildOrderRefundBody` 传 `clientRefundId`，成功才清 | 同上 |
| `messages` `finally` 未按代际收口 | `if (seq === loadSeq) loading.value = false`（与 §12 `marketing/index` 同口径） | 新增 `messages-config-unread.test.ts`（4 例） |
| `messages` `unread` 死状态 + 无用请求 | 删 `unread` ref 与 `notificationUnreadCount()` 请求（角标仍由 `filterCountSuffix` 从 `list` 计算），模板顶部注释同步更正 | 同上 |
| `messages` 深链带无人消费的参数 | RECHARGE / RECALL·CAMPAIGN·MARKETING 分支去掉 `?orderId=` / `?campaignId=` | 同上 |
| 7 处直打公开配置（`recharge` / `login`(H5) / `messages` / `mine` / `index` / `open-prep-drawer` / `result`） | 全部改走 `loadConsumerFlags()` 进程内缓存（命中零请求；失败回空表 ⇒ 各 `resolve*` 回落默认，fail-closed 与原 catch 分支同口径）；`index` 不再需要 `seedConsumerFlags`；`messages` 的 `Promise.all` 不再因公开配置失败而整页失败 | 4 个新测试 + 既有 `feature-flags.test.ts` |
| `orders` 鉴权 await 在 try 之外 | `await ensureConsumerAuth()` 包 try/catch，抛错时复位 `loading` / `booting` 并写 `error`（不再卡骨架屏） | 门禁 + `vue-tsc` |
| `mine` `onShow` 链无代际守卫 | 新增 `showSeq`：鉴权 / 配置 / 账户 / resume 后各判一次，未读角标与 `accountLoading` 只由最新一代收口 | 门禁 + `vue-tsc` |
| `index` + `HomeCartBar` 死绑定 / 死代码 | `HomeCartBar` 删 `refresh` / `needHelp` emit 与 `pollRefreshing` prop；首页删 `@refresh` / `@need-help` / `:poll-refreshing` 绑定、`onLiveNeedHelp`、`_contactOps`、`servicePhone` ref、`safeMakePhoneCall` 导入 | 新增 `index-dead-bindings.test.ts`（7 例） |
| `open-prep-drawer` 支付宝端签约入口 | 签约按钮块从 `#ifndef MP-WEIXIN` 收窄为 `#ifdef H5`；`payDesc` 在支付宝端改如实说明「支付宝免密（芝麻先享）暂未开通；可先充值余额，用余额预授权开门」（新增 `isMpAlipay` 编译期标志） | 同上 |

### 本批未修（1 条）

| 项 | 理由 |
|---|---|
| `recharge` 的 `pendingCount` / 清理只覆盖首屏 20 条 | `listRecharges(0, 20)` 无分页，根治需后端分页或「按状态批量取消」接口；本批只修假成功（成败如实提示），不改取数范围 |

### 验证汇总（本批修复后实跑）

- `npx vitest run`（consumer-mp）：**54 文件 / 396 例全绿**（本批前 50 / 379；新增 4 个源码契约测试共 17 例）
- `npx vue-tsc --noEmit`：exit 0
- 格式与 lint：`npx prettier --check`（13 个改动文件）全绿；`npx eslint`（同 13 个文件）exit 0
- 门禁（16 个，均 exit 0）：`check-mp-defect-classes`、`check-mp-unit-tests-wired`、`check-consumer-endpoints`、`check-mp-template-comments`、`check-mp-a11y-coverage`、`check-line-endings`、`check-shopping-action-bar`、`check-consumer-template-and-tx-scope`、`check-ui-barehex-ratchet`、`check-mp-touch-target-ratchet`、`check-alipay-mp-wiring`、`check-feature-flags`、`check-no-inline-money-math`、`check-money-yuan-prefix`、`check-ui-review-202612-contracts`、`check-audit-gates-wiring`
- 过程中自伤一次并已修：新增的 `result-session-and-refund.test.ts` 把断言写成 `import { secureRandomToken } from '@/utils/secure-id'` 字面量，被 `check-mp-defect-classes` 的 J 类（死导入）当成真 import 判红 ⇒ 断言改为 `from '@/utils/secure-id'` 形态后转绿。

### 未做

- **双端产物重建**（`dist/build/*` 仍是 §20 那版，本批 9 个源文件改动未进包；需单独确认后重建 + 抽检）。
- 真机复测（§6 的 13 条，其中 #4 预期已按本批更新）。
- 未提交、未推送。

### 累计未修台账（截至本节）

**缺陷台账仍为空**。未修项：**P3 观察 ×12** —— §19 剩 2 条（`use-auto-refresh` 的 `inFlight`〔判断为不修〕、CSS 兜底值漂移〔单独立项〕）+ §21 的 9 条 + §22 剩 1 条（`recharge` 清理只覆盖首屏 20 条）；**轻微 ×12**（§21 的 4 条 + §22 的 8 条，本批未动）。

> **后续**：其中 **7 条纯客户端已于 §24 修复**；后端 3 条 + 已拍板 2 条维持，见 §24 台账。

**待办（非缺陷）**：芝麻先享开通后支付宝端需补签约入口（web-view 形态，上线前必须处理）；`mp-alipay/static/payscore` 三个 logo 仍在包内；老客户端不带幂等键 ⇒ 积分兑换仍非幂等（等发版）。

## 24. §21 纯客户端观察修复批次（2026-12-10，7 条落地）

**用户拍板前提**（2026-12-10）：本批**只做 7 条纯客户端**（`balance` 账户代际守卫 + 失败提示、`authorization` 登录守卫 + 注释口径、`redeem` / `member` 代际守卫、`member` 折扣文案），**不动后端与 openapi**；需后端的 3 条与此前已拍板的 2 条维持原判。

### 修复明细

| 项 | 落地形态 | 验证 |
|---|---|---|
| `balance` 账户请求无代际守卫 | 新增 `accountSeq`：`loadAccount` 判 `seq !== accountSeq` 整拍丢弃（列表侧早有 `txSeq`，账户侧原先没有）；新增在途标记 `accountLoading` 并纳入 `canRefresh`（`!loading && !accountLoading && page === 0`），轮询 tick 不再与在途 `refreshAll` 叠请求 | 新增 `balance-account-guard.test.ts`（3 例源码契约） |
| `balance` 账户加载失败无提示 | 新增 `accountLoadFailed`：失败时余额区渲染一行「余额刷新失败，请下拉重试」（`.summary-sub.warn`），成功即清；不用 toast，避免 8s 轮询刷屏 | 同上 |
| `authorization` 无登录守卫 | 新增 `onShow` 守卫：未登录跳登录页并带 `redirect`（入口在「我的」有双门控，但深链 / 扫码直达本页时原先只拿后端 401 文案） | 新增 `authorization-auth-guard.test.ts`（2 例） |
| `authorization` JSAPI 注释口径 | 后端 `WechatPayoutAuthorizationController` 的类注释仍写 `wx.openBusinessView`（旧口径），本页实际用 `wx.requestMerchantTransfer`；本批不动后端 ⇒ 在本页文件头把差异写明（含「后端注释本轮未改」） | 同上 |
| `redeem` `load()` 无代际守卫 | 新增 `loadSeq`：`onShow` 与兑换成功后的 `await load()` 并发时，迟到的旧响应整拍丢弃，`loading` 只由最新一代收口 | 新增 `redeem-and-member-load-guard.test.ts`（3 例） |
| `member` `load()` 无代际守卫 | 新增 `loadSeq`：档案 / 券列表 / catch 三处都判（`onShow` 与 error-state 重试并发） | 同上 |
| `member` 折扣文案易误读 | 后端 `priceDiscountPct` 语义是「5 → 95 折」（`applyMemberPriceDiscount`：`factor = 1 - pct/100`，写侧钳 0–90）；页面改「会员价立减 X%」/「结算立减 X%（以商品与活动规则为准）」，不再写「会员折扣 5%」 | 同上 |

### 过程中两处自伤与修复（留痕）

1. 既有 `balance-onshow-reset.test.ts` 的「自动轮询口径未被改动」断言写死 `canRefresh: () => !loading.value && page.value === 0`，新增 `!accountLoading.value` 后判红 ⇒ 同步更新断言（口径「翻页后仍不轮询」不变，额外钉住「在途账户请求也不轮询」）。
2. `authorization.vue` 新增的 `onShow` 登录守卫与 `onAuthorize` 相邻，被 `check-mp-defect-classes` 的 **F3**（门闩置位行往前 12 行内有鉴权 await）误判为「门闩晚于鉴权 await」—— 提交路径里其实没有鉴权 await ⇒ 把 `onShow` 注册移到 `onAuthorize` **之后**（两者都在 setup 期注册，语义不变），并在注释里写明原因，门禁转绿。

### 未修 / 维持原判（6 条）

| 项 | 处置 |
|---|---|
| `coupons`「已过期」页签取数口径 | **后端侧**：`listUserCoupons` 的 EXPIRED 取数按库里 `status`，日批没跑时漏已过期券（`effectiveStatus` 才按 `expire_at` 判）。改查询即可、无 API 形状变化 —— 待后端批次 |
| `coupons` 券列表无分页 / 无上限 | **后端侧**：要改 API 形状（分页）⇒ 需 openapi 重生成 + 后端单测 —— 待后端批次 |
| `recharge`「清理 N 笔待支付」只覆盖首屏 20 条 | **后端侧**：需分页或「按状态批量取消」接口 —— 待后端批次 |
| `authorization` 后端注释仍写 `wx.openBusinessView` | **后端侧**：仅注释（本批已在前端注明差异）—— 待后端批次 |
| `use-auto-refresh` 的 `stop()` 不清 `inFlight` | 维持 §19 判断：**不修**（共享原语「串行不叠请求」约束，改动波及 merchant-mp） |
| CSS 字面兜底值漂移（189 处死兜底 + 9 处未声明令牌） | 维持 §19 判断：**单独立项**（纯视觉、跨 20+ 文件） |

### 验证汇总（本批修复后实跑）

- `npx vitest run`（consumer-mp）：**57 文件 / 404 例全绿**（本批前 54 / 396；新增 3 个源码契约测试共 8 例）
- `npx vue-tsc --noEmit`：exit 0
- 格式与 lint：`npx prettier --check`（8 个改动文件）全绿；`npx eslint`（同 8 个文件）exit 0
- 门禁（12 个，均 exit 0）：`check-mp-defect-classes`、`check-mp-unit-tests-wired`、`check-consumer-endpoints`、`check-mp-template-comments`、`check-mp-a11y-coverage`、`check-line-endings`、`check-mp-touch-target-ratchet`、`check-ui-barehex-ratchet`、`check-ui-review-202612-contracts`、`check-no-inline-money-math`、`check-money-yuan-prefix`、`check-audit-gates-wiring`

### 未做

- **双端产物重建**（`dist/build/*` 仍是 §20 那版，§23 + §24 两批共 13 个源文件改动未进包；需单独确认后重建 + 抽检）。
- 真机复测（§6 的 13 条）。
- 未提交、未推送。

### 累计未修台账（截至本节）

**缺陷台账仍为空**。未修项：**P3 观察 ×6** —— 已拍板 2 条（`use-auto-refresh` 的 `inFlight`〔不修〕、CSS 兜底值漂移〔单独立项〕）+ **后端侧 4 条**（`coupons`「已过期」取数口径、`coupons` 列表分页、`recharge` 清理范围、`authorization` 后端注释口径）；**轻微 ×12**（§21 的 4 条 + §22 的 8 条，两批均未动）。

> **后续**：后端侧 4 条已于 **§25** 收掉（其中 2 条按拍板改为「后端有界上限 + 客户端明示」/「客户端拉全量 PENDING」，均无 API 形状变化）。

**待办（非缺陷）**：芝麻先享开通后支付宝端需补签约入口（web-view 形态，上线前必须处理）；`mp-alipay/static/payscore` 三个 logo 仍在包内；老客户端不带幂等键 ⇒ 积分兑换仍非幂等（等发版）。

## 25. 后端批次：§21/§22 剩余 4 条收口（2026-12-10）

**用户拍板前提**（2026-12-10）：券列表用「**后端有界上限 + 客户端明示**」（不改 API 形状）；充值「清理待支付」用「**客户端拉全量 PENDING**」（`recharges(page,size)` 本已分页，不新增端点）；另两条（`coupons`「已过期」取数口径、后端注释口径）直接改。**本批无 API 形状变化、无新迁移。**

### 修复明细

| 项 | 落地形态 | 验证 |
|---|---|---|
| `coupons`「已过期」页签取数口径 | `CouponService.listUserCoupons`：`statusFilter=EXPIRED` 时改取 **库内 EXPIRED ∪ 库内 UNUSED**（新增 `UserCouponMapper.findByUserIdAndStatusInOrderByExpireAtDesc`，按 `expire_at` 倒序），再由既有 `effectiveStatus` 过滤收敛 —— 与 `useCoupon` / `selectBestCoupon` / `countAvailable` 同一判据；日批没跑时已过期但库里仍 UNUSED 的券不再漏掉 | 新增 `listUserCoupons_expiredTab_includesStaleUnusedRows`（钉住「库内 UNUSED 且已过期必须出现、未过期的 UNUSED 不得混入」+ 取数口径与上限） |
| 券列表无分页 / 无上限 | 新增 `CouponService.LIST_MAX = 200`，三条查询路径全部改走带 `LIMIT` 的 mapper 方法（`findByUserIdOrderByCreatedAtDesc(userId, limit)` / `findByUserIdAndStatusOrderByCreatedAtDesc(userId, status, limit)` / union 方法）；**结算侧 `selectBestCoupon` 仍用无界 `findByUserIdAndStatus`（未改，不受影响）**；前端 `coupons.vue` 在 `list.length >= 200` 时明示「仅显示最近 200 张优惠券」 | 新增 `listUserCoupons_passesBoundedLimit` + 前端新增 `coupons-list-cap.test.ts`（2 例） |
| 充值「清理 N 笔待支付」只覆盖首屏 20 条 | `recharge.vue` 新增 `loadAllPendingOrders()`：按页扫全量 PENDING（上限 10 页 × 20 = 200 条，触顶在确认文案里明示），**确认文案用扫描出的真实数量**（不再用首屏 `pendingCount`）；逐笔成败统计沿用 §23 | `recharge-cancel-pendings.test.ts` +1 例（钉住「先扫全量再确认」「不再用首屏条数」） |
| `authorization` 后端注释口径 | `WechatPayoutAuthorizationController` 类注释由 `wx.openBusinessView` 更正为实际使用的 `wx.requestMerchantTransfer`（小程序端；H5 无此能力），并注明更正原因 | 编译 + 门禁 |

### 已知残留（如实登记）

- 列表有界后，会员页「N 张券即将过期」是基于**最近 200 张未使用券**算的（`myCoupons('UNUSED')` 同样有界）；券量 > 200 时该数可能偏小 —— 根治仍需后端「即将到期数」接口（与 §12 残留同源）。
- 「已过期」页签现按 `expire_at` 倒序（最近过期的在前），被 `LIMIT` 截掉的是最久以前过期的那些。
- 截断提示按「返回条数 ≥ 200」判定；「已过期」页签因后置有效状态过滤，条数可能低于 200 而不显示提示（此时被截掉的是更早过期的券）。

### 验证汇总（本批修复后实跑）

- **后端**：`mvn -pl services/trade-service -am test -Dtest=CouponServiceTest -Dsurefire.failIfNoSpecifiedTests=false` ⇒ **38 例全绿**（本批前 36；新增 2 例；过程中一次 `UnnecessaryStubbing` 已修）
- **前端**：`npx vitest run`（consumer-mp）**58 文件 / 407 例全绿**（新增 `coupons-list-cap.test.ts` 2 例 + recharge 用例 +1）；`npx vue-tsc --noEmit` exit 0；`prettier --check` + `eslint`（4 个改动文件）全绿
- **门禁（16 个，均 exit 0）**：`check-mp-defect-classes`、`check-mp-unit-tests-wired`、`check-consumer-endpoints`、`check-mp-template-comments`、`check-mp-a11y-coverage`、`check-line-endings`、`check-openapi-regen-required`（**无 API 形状变化**）、`check-openapi-types`、`check-java-batch-query-safety`、`check-mapper-xml-binding`、`check-no-inline-money-math`、`check-money-yuan-prefix`、`check-ui-barehex-ratchet`、`check-mp-touch-target-ratchet`、`check-consumer-template-and-tx-scope`、`check-audit-gates-wiring`

### 未做

- **双端产物已重建并抽检**（见 §26；§23 + §24 + §25 三批共 14 个前端源文件改动已全部进包）。
- 真机复测（§6 的 13 条）。
- 未提交、未推送。

### 累计未修台账（截至本节）

**缺陷台账仍为空**。未修项：**P3 观察 ×2** —— 均维持 §19 判断：`use-auto-refresh` 的 `inFlight`（**不修**：共享原语「串行不叠请求」约束，改动波及 merchant-mp）、CSS 字面兜底值漂移（**单独立项**：189 处死兜底 + 9 处未声明令牌，纯视觉、跨 20+ 文件）；**轻微 ×12**（§21 的 4 条 + §22 的 8 条，三批均未动）。

**待办（非缺陷）**：芝麻先享开通后支付宝端需补签约入口（web-view 形态，上线前必须处理）；`mp-alipay/static/payscore` 三个 logo 仍在包内；老客户端不带幂等键 ⇒ 积分兑换仍非幂等（等发版）。

## 26. 双端产物重建与产物级抽检（2026-12-10 20:49）

§23 / §24 / §25 三批改动此前**只在源码层**（上一次产物是 §20 的 19:46 版）。本节按用户指示重建两端并抽检。

### 重建结果

| 产物 | 结果 |
|---|---|
| `dist/build/mp-weixin` | `build:mp-weixin` 全链绿：`check-mp-scoped-hash` OK、`inject-miniapp-env` release（appid `wx6dacefb3671de630`、urlCheck=true）、`mark-mp-build-kind` release（`2026-12-10T12:49:32Z`）、`check-mp-release-bundle` OK（无回环基址）；0.95 MB / 279 文件 |
| `dist/build/mp-alipay` | `build:mp-alipay` 全链绿：`inject-alipay-mp-env` release（appid `2021007118617439`）、`mark-mp-build-kind` release（`2026-12-10T12:49:53Z`）、`check-mp-release-bundle` OK；另跑 `check-alipay-mp-leak` **OK（36 个 .axml + app.json 零竞品字样泄漏）**，`verify-alipay-mp-leak` 4 负向 + 基线绿 + 主入口严格档全过；1.17 MB / 231 文件 |

### 抽检：三批改动是否真落进包

**标识符级（支付宝端产物未混淆）**：`pageSeq`(16) / `loadAllPendingOrders`(2) / `PENDING_SCAN_MAX_PAGES`(3) / `showLongError`（recharge）、`ensureRefundClientId`(2) / `clientRefundId`（result）、`loadConsumerFlags`（messages / mine / index / open-prep-drawer）、`showSeq`(10)（mine）、`accountSeq`(5) / `accountLoadFailed`(5)（balance）、`loadSeq`(5)（redeem / member）、`COUPON_LIST_CAP`(3)（coupons）、`isMpAlipay`(3)（drawer）—— 全部命中。

**应为 0 的都为 0（双端）**：`notificationUnreadCount`、`recharge?orderId=`、`campaignId=`（messages）、`onLiveNeedHelp` / `_contactOps` / `servicePhone` / `seedConsumerFlags` / `safeMakePhoneCall` / 「关门后未出账单」（index）、`pollRefreshing` / `needHelp`（HomeCartBar）、「会员折扣」（member）、「开通支付宝免密」（drawer，两端模板与脚本均为 0 ⇒ `#ifdef H5` 收窄生效）。

**结构级（逐段读编译结果）**：

- `mp-alipay/pages/result/result.js`：`catch(e){if((e==null?void 0:e.status)===404){recognizing.value=true}else{errorUnrecoverable.value=false;error.value=…}}` —— 只有 404 才当「识别中」，其余落错误态（§23）。
- `mp-alipay/pages/messages/messages.js`：`finally{if(seq===loadSeq)loading.value=false}` —— loading 只由最新一代收口（§23）。
- `mp-alipay/pages/recharge/recharge.js`：`loadAllPendingOrders()` 按 `PENDING_SCAN_MAX_PAGES` 逐页扫；`cancelPendings()` **先扫全量再确认**，确认文案用 `pendings.length` 且触顶时带「仅处理最近 200 条记录内的待支付单」（§25）。

**字符串级（模板层 `.axml` / `.wxml`，两端各 1 处）**：「余额刷新失败，请下拉重试」（balance）、「仅显示最近 … 张优惠券」（coupons）、「会员价立减」（member）。

**两条值得记的产物事实**：

1. `pages/payout-authorization` 在 `pages.json` 里本就包在 `// #ifdef MP-WEIXIN … // #endif` 中 ⇒ **支付宝包内没有这一页**（`app.json` 零引用、目录无该文件），§24 给它加的登录守卫只进微信包（微信端 `ensureConsumerAuth` 命中 1 处）。
2. 抽屉的「支付宝免密（芝麻先享）暂未开通」在**微信包内不存在**（`isMpAlipay` 编译期恒 false，分支被摇掉）⇒ 比 §3.1 记录的「运行时三元留字面量」更干净，无需额外处理。

### 未做

- 真机复测（§6 的 13 条，其中 #4 预期已按 §23 更新）。
- 未提交、未推送。

### 累计未修台账（截至本节）

**缺陷台账仍为空**。未修项不变：**P3 观察 ×2**（`use-auto-refresh` 的 `inFlight`〔不修〕、CSS 兜底值漂移〔单独立项〕）+ 轻微 ×12（§21 的 4 条 + §22 的 8 条）。**产物已与 §23–§25 的源码同批**（20:49 release）；§27 又改了 10 个前端源文件，尚未进包。

**待办（非缺陷）**：芝麻先享开通后支付宝端需补签约入口（web-view 形态，上线前必须处理）；`mp-alipay/static/payscore` 三个 logo 仍在包内；老客户端不带幂等键 ⇒ 积分兑换仍非幂等（等发版）。

## 27. 轻微项批次（2026-12-10，12 条中 9 条已收口 + 3 条判定为有意为之/未动）

**用户拍板前提**（2026-12-10）：① `recharge` 余额口径改成「可用余额」（与余额页 / 抽屉 / 我的页一致，冻结额另起一行）；② 退余额申请列表用「客户端有界 + 明示」（最近 50 条）；③ `orders` 的 tab 徽标**维持**（徽标是各档位总数，与搜索关键词无关）。

### 修复明细

| 项 | 落地形态 |
|---|---|
| `redeem` 用成功态图标表达「已兑完」 | 改 `uni.showToast({ title: '已兑完', icon: 'none' })` |
| `coupons` 的 `fromMsg` 死状态 | 删 ref + `onLoad` 读取 + `onShow` 复位；`messages` 的 COUPON 深链同步去掉 `&fromMsg=1` |
| `authorization` 的 `busy` 在 `finally` 立刻复位 | 改为由 JSAPI 的 `success` / `fail` 回调复位（低版本 / 异常分支显式复位）—— 微信授权页开着时按钮保持禁用 |
| `open-prep-drawer` 抽屉关闭后仍轮询 9s | 新增 `payScorePollToken` 取消令牌 + `onBeforeUnmount` 递增，在途循环自行退出 |
| `recharge` 的 `amounts` 死字段 `text` | 去掉 |
| `recharge`「当前余额」口径不一致 | 改「可用余额」= `availableCents`，冻结额另起一行（新增 `.bal-frozen`） |
| `recharge` 退余额列表无分页 | 客户端有界 50（`visibleRefundRequests`）+ 明示「仅显示最近 50 条退余额申请」 |
| `orders` 的 `payingOrder` 全局标记 | 新增 `payingOrderId`，「支付中…」按 orderId 区分（`payingOrder` 仍在途闩，防并发补缴） |
| `mine` 退出登录未清 `unreadCount` | `onLogout` 里清 0 |
| `mine` 的 `goVerify(channel?)` 死参数 | 去掉形参与 query 拼接 |
| `mine` 昵称长度不校验 | 前端按后端 `AccountService.updateNickname` 同判据拦 `> 20`，文案与后端一致 |
| `index` 的 `finishSession` 延迟后无条件 `redirectTo` | 加「当前页仍是首页」守卫（1.2s 内用户已去订单 / 我的时不再替换当前页） |
| `index` 的 `goReport` 带空 `deviceId=` | 仅在有柜号时带参数 |
| `index` 样式 `.category-chip::after` 重复声明 | 去重（保留 `inset: -18rpx 0` 一份） |
| `result` 的 `loadSubscribeTemplateId` 直打公开配置 | 已在 §23 修复，本批无动作 |

### 判定为有意为之 / 未动（3 条）

| 项 | 处置与理由 |
|---|---|
| `member` 的 `softFallback` 失败时「N 张券即将过期」静默消失 | **有意为之**：券列表请求失败已由 `softFallback` 弹 toast，到期数回落 0 属「未知即不显示」，与 `couponCount` 短暂不一致可接受 |
| `orders` 的 tab 徽标不含关键词过滤 | **维持**（用户拍板）：徽标是各档位总数（导航语义），只有列表受关键词过滤 |
| `index` 末尾非 scoped `<style>` 与 scoped 版重复声明 `.landing-host` | **未动**：两份等价，但小程序端样式隔离对链式选择器不可靠，无法在不真机的情况下判定哪一份生效 —— 待真机确认后再去重 |

### 验证汇总（本批修复后实跑）

- `npx vitest run`（consumer-mp）：**59 文件 / 415 例全绿**（新增 `minor-fixes-20261210.test.ts` 8 例）
- `npx vue-tsc --noEmit`：exit 0；`npx prettier --check` + `npx eslint`（11 个改动文件）全绿
- 门禁（13 个，均 exit 0）：`check-mp-defect-classes`、`check-mp-unit-tests-wired`、`check-consumer-endpoints`、`check-mp-template-comments`、`check-mp-a11y-coverage`、`check-line-endings`、`check-mp-touch-target-ratchet`、`check-ui-barehex-ratchet`、`check-ui-review-202612-contracts`、`check-no-inline-money-math`、`check-money-yuan-prefix`、`check-consumer-template-and-tx-scope`、`check-audit-gates-wiring`

### 未做

- **双端产物已重建并抽检**（见 §28；本批 10 个前端源文件改动已全部进包）。
- 真机复测（§6 的 13 条）。
- 未提交、未推送。

### 累计未修台账（截至本节）

**缺陷台账仍为空**。未修项：**P3 观察 ×2**（`use-auto-refresh` 的 `inFlight`〔不修〕、CSS 兜底值漂移〔单独立项〕）+ **轻微 ×3**（`member` 到期数〔有意为之〕、`orders` tab 徽标〔维持〕、`index` 非 scoped `.landing-host` 重复〔未动，待真机〕）。

**待办（非缺陷）**：芝麻先享开通后支付宝端需补签约入口（web-view 形态，上线前必须处理）；`mp-alipay/static/payscore` 三个 logo 仍在包内；老客户端不带幂等键 ⇒ 积分兑换仍非幂等（等发版）。

## 28. 轻微项批次的产物重建与抽检（2026-12-10 21:12）

§27 改的 10 个前端源文件此前只在源码层（产物是 §26 的 20:49 版）。本节重建两端并抽检。

### 重建结果

| 产物 | 结果 |
|---|---|
| `dist/build/mp-weixin` | `build:mp-weixin` 全链绿（`inject-miniapp-env` release、`mark-mp-build-kind` release `2026-12-10T13:12:50.556Z`、`check-mp-release-bundle` OK）；0.95 MB / 279 文件 |
| `dist/build/mp-alipay` | `build:mp-alipay` 全链绿（`inject-alipay-mp-env` release、`mark-mp-build-kind` release `2026-12-10T13:13:09.985Z`、`check-mp-release-bundle` OK）；`check-alipay-mp-leak` **OK（36 个 .axml + app.json 零泄漏）**，`verify-alipay-mp-leak` 4 负向 + 基线绿 + 主入口严格档全过；1.17 MB / 231 文件 |

### 抽检：§27 改动是否真落进包

**标识符级（支付宝端产物未混淆）**：`availableCents`(1)、`frozenYuan`(6)、`visibleRefundRequests`(2)、`REFUND_LIST_CAP`(5)、`payingOrderId`(5)、`unreadCount.value=0`(1)、`goVerify`(2)、`nickname.length>20`(1)、`pages/index/index`(3)、`onBeforeUnmount`(1) —— 全部命中。

**应为 0 的都为 0（双端）**：`showSuccess("已兑完")`、`fromMsg`（coupons / messages）、`text: '10'`（recharge amounts 死字段）、「当前余额」。

**字符串级（模板层 `.axml` / `.wxml`）**：「可用余额」(2/2)、「冻结」(1/1)、「仅显示最近」+「条退余额申请」(各 1/1)。

**结构级（逐段读编译结果）**：

- 微信端 `components/open-prep-drawer.js`：`success:()=>{…async function(){const e=++W;for(let a=0;a<6;a++){if(await z(1500),e!==W)return;if(await L(),e!==W)return;if(S.value||i.value?.payscoreEnabled)return}}()}` + `e.onBeforeUnmount(()=>{W+=1})` —— 取消令牌在位（§27）。
- 微信端 `pages/index/index.wxss`：`.category-chip.data-v-5f284285:after{content:"";position:absolute;top:-18rpx;right:0;bottom:-18rpx;left:0}` **只 1 份**（去重生效，`inset` 被编译展开）。

**三条值得记的产物事实**：

1. 抽屉的支付分短轮询在**支付宝包内完全不存在** —— 唯一调用方在 `#ifdef MP-WEIXIN` 的 `onSignPayScore` 里，编译后整段被摇掉，`onBeforeUnmount` 在支付宝端退化成空函数 `()=>{}`。本批的取消令牌只对**微信端**有意义（微信端已核实）。
2. 退余额截断提示是模板插值（`仅显示最近 {{ REFUND_LIST_CAP }} 条…`），编译后整句被拆开 ⇒ 抽检须按「仅显示最近」/「条退余额申请」命中，按整句会误判为缺失。
3. `index` 文件末尾那份**非 scoped** 的 `.landing-host` 仍在包内（`.landing-host,.landing-host home-landing{…}`），与 §27「未动，待真机判定哪一份生效」一致。

### 未做

- 真机复测（§6 的 13 条）。
- 未提交、未推送。

### 累计未修台账（截至本节）

**缺陷台账仍为空**。未修项不变：**P3 观察 ×2**（`use-auto-refresh` 的 `inFlight`〔不修〕、CSS 兜底值漂移〔单独立项〕）+ **轻微 ×3**（`member` 到期数〔有意为之〕、`orders` tab 徽标〔维持〕、`index` 非 scoped `.landing-host` 重复〔未动，待真机〕）。**产物已与当前源码同批**（21:12 release）。

**待办（非缺陷）**：芝麻先享开通后支付宝端需补签约入口（web-view 形态，上线前必须处理）；`mp-alipay/static/payscore` 三个 logo 仍在包内；老客户端不带幂等键 ⇒ 积分兑换仍非幂等（等发版）。

## 29. CSS 兜底漂移立项收口（2026-12-10）

§18/§19 记的「CSS 字面兜底 189 处与声明值漂移（恒不生效）+ 9 处引用未声明令牌」按用户指示立项做掉。

**用户拍板**（2026-12-10）：① 删掉死兜底（令牌已全局声明 ⇒ 兜底恒不生效）；② 9 处未声明令牌补成真令牌（值不变）；③ `--text-secondary` 三个值统一成 `#6b7280`；④ 新增独立门禁防复发；⑤ merchant-mp 存量按棘轮冻结（本轮只清 consumer-mp）。

### 实测（consumer-mp 全量扫描）

`var()` 共 **1980 处**：带兜底 484（其中 67 处是嵌套 `var(--page-gutter, var(--gap-md))`）、无兜底 1496。
带兜底且令牌**已全局声明** 475 处：兜底 == theme.css 值 148、**!= theme.css 值 327**、**!= App.vue page 块值 292**。
**未声明令牌 9 处**（`--text-secondary`×4、`--bg-page`/`--bg-card`/`--border-color`/`--text-danger`/`--text-success`）—— 这些**兜底是生效的**，不是死代码。
只在 page 块声明、theme.css 没有的令牌 6 处（`--brand-ink`×4、`--radius-btn`×2）。

### 处置

| 项 | 落地 |
|---|---|
| 死兜底 | **删除 478 处**（29 个文件；含 67 处嵌套兜底与收编后的 9 处）→ 裸 `var(--token)` |
| page-only 令牌 | **对齐 4 处**：`--brand-ink` 兜底 `#043f32` → `#0f3f3c`（page 块值）；`--radius-btn` 2 处本就对齐 |
| 9 处未声明令牌 | 收编为 6 个真令牌：`theme.css` `:root` + consumer-mp / merchant-mp 的 `App.vue` page 块（后者只为满足既有门禁「theme ⊆ page 块」判据） |
| `--text-secondary` | 统一 `#6b7280` ⇒ **授权页（微信端独有页）2 处由 `#666` / `#555` 变为 `#6b7280`**（用户拍板），其余值不变 |

### 新增门禁

`scripts/check-mp-css-dead-fallback.mjs` + `scripts/check-mp-css-dead-fallback.test.mjs`（**21 项断言**），三条判据：

- **R1 死兜底**：token ∈ `theme.css` `:root` ⇒ 禁止 `var(--token, …)`（双端都确定已声明）
- **R2 page-only 令牌**：token ∈ 该端 page 块 且 ∉ theme.css ⇒ 兜底必须等于 page 块值（H5 端 `page` 选择器可能不命中，兜底是生效的 —— 不能删，但不许漂移）
- **R3 未声明引用**：token ∉ (theme ∪ 该端 page 块 ∪ 该端任意文件声明过的令牌) ⇒ 禁止（组件局部声明算已声明：CSS 自定义属性沿 DOM 继承）

棘轮：**consumer-mp 零容忍（基线 0/0/0）**；**merchant-mp 存量冻结 625 / 3 / 12**（只减不增，低于基线同样红，与 `check-ui-barehex-ratchet` 同惯例）。
接线：package.json `check:mp-css-dead-fallback`（先跑 `.test.mjs` 再跑门禁）+ `check:audit-gates` 聚合链。

### 验证汇总

- `npx vitest run`（consumer-mp）**59 文件 / 415 例全绿**；`npx vue-tsc --noEmit` exit 0
- 格式与 lint：`prettier --check`（consumer-mp 全部 `.vue`/`.css` + `theme.css` + 两端 `App.vue` + 2 个新脚本 + `package.json`）全绿；`eslint`（2 个新脚本）exit 0
- 门禁：新门禁 + 21 项断言全绿；`check-mp-css-token-fallback` OK（6 个新令牌已在 theme + 两端 page 块）；`check-ui-barehex-ratchet` OK（计数**未变** 195/7/0/158 —— `var()` 兜底本就不计入裸色）；`check-audit-gates-wiring` OK（230 个引用 / 331 个 `check-*.mjs` 全部接线）；`check-shared-dist-fresh`、`check-gate-runtime-hygiene`、`check-doc-commands`、`check-bulk-edit-script-safety`、`check-line-endings`、`check-wxss-no-color-mix`、`check-vue-style-src-inline`、`check-shared-uni-asset-consistency` 均 OK
- **全量聚合链**（`node scripts/run-audit-gates.mjs`）：230 个门禁跑完，**1 个失败**

### 并发声明门禁失败的处理（2026-12-10 追加）

聚合链里 `check:concurrency-declaration` 曾报 `FileAttachmentService` 的 `uploadDeviceStocktakeEvidence`「diff 触碰的写方法改到资金/库存/额度写路径，但无并发策略证据」。核实结论：

- **代码本身已有并发保护**（MA-516，工作区 +65/-3，非本批改动）：入口方法按 `lockKey = "device:stocktake-evidence:" + deviceId` 取分布式锁（`tryLock 60s` / `finally unlock`），内层 `doUploadDeviceStocktakeEvidence` 只做「读配额计数 → 写 insert」；同族 `uploadStocktakeEvidence` / `uploadReplenishmentEvidence` / `uploadDisputeEvidence` 都是「外层加锁 + 内层 `doUpload*`」同一形态（同族入口对齐）。
- 门禁**重跑 5 次全绿**（含补锚点后的 2 次）。按门禁自身的归属逻辑复算：diff 的两个 hunk 分别落在 `requireDeviceStocktakeEvidence`（无写操作，跳过）与 `uploadDeviceStocktakeEvidence`（命中 `tryLock` / `lockKey`）—— 即链上那次红**不可复现**。
- **根因已查明（2026-12-10 21:5x）**：本仓在我工作期间被**并发提交** —— `git reflog` 显示 21:01:49 / 21:02:14 / 21:25:30 / 21:25:57 / **21:49:25** 共 5 个提交（作者 cwx）。21:29 的 `check:ledger-evidence-negative` 与 21:31 的 `check:concurrency-declaration` 两次"瞬态红"都是另一个会话正在改同一批文件所致，**不是门禁抖动**。
- **加固**：给真正做写入的内层方法补了 `// CONCURRENCY:` 锚点（门禁明文支持的「声明进工件」形态），使无论 hunk 归属到外层还是内层都有据可查。该锚点已被 21:49 的并发提交 `2e13e25b` 一并带走（文件现已 clean）。
- 验证：`mvn -pl services/trade-service -am test -Dtest=FileAttachmentConcurrencyTest` ⇒ **BUILD SUCCESS**（该测试钉住「锁忙时 409」等并发行为）；门禁连跑 5 次全绿。

### 当前全量链的唯一失败（**不是本批**，需另一个会话的上下文）

`check:fix-batch-coverage` FAIL：21:49 的提交 `2e13e25b fix(merchant-mp): 商户停售/恢复售卖加归属闸 + 柜机盘点凭证配额只计未引用（MA-515/MA-516）` **未在 `scripts/fix-batch-registry.json` 登记**（也不在 `unregisteredAllowlist`）。登记要求「条目→文件 + `items + notAdopted === totalItems` 对账」，需要那份审计报告的条目清单 —— 本会话没有该上下文，**不猜着写**。

（另：`check:ledger-evidence-negative` 在聚合链并发期间曾失败一次，单独重跑 PASS —— 与上述并发改动同因，非真失败。）

### 未做

- ~~双端产物重建~~ ✅ 已完成（22:05），见 §30。
- 真机复测（授权页 2 处文字颜色由 `#666`/`#555` 统一为 `#6b7280`，需真机确认观感）。
- 未提交、未推送。

### 累计未修台账（截至本节）

**缺陷台账仍为空**。未修项：**P3 观察 ×1**（`use-auto-refresh` 的 `inFlight` —— 维持 §19 判断不修：共享原语「串行不叠请求」约束，改动波及 merchant-mp）+ **轻微 ×3**（`member` 到期数〔有意为之〕、`orders` tab 徽标〔维持〕、`index` 非 scoped `.landing-host` 重复〔未动，待真机〕）。**CSS 兜底漂移已收口**（consumer-mp 0/0/0，merchant-mp 棘轮冻结）。

**待办（非缺陷）**：芝麻先享开通后支付宝端需补签约入口（web-view 形态，上线前必须处理）；~~`mp-alipay/static/payscore` 三个 logo 仍在包内~~ ✅ 已清（见 §30 收尾）；老客户端不带幂等键 ⇒ 积分兑换仍非幂等（等发版）。

## 30、第三次双端重建 + 抽检（22:05）+ 支付宝产物 .js 字样定性

### 重建与泄漏门禁

- `npm run build:mp-weixin` → 全链绿（`check-mp-scoped-hash` OK / `check-mp-release-bundle` OK，appid `wx6dacefb3671de630` urlCheck=true）。
- `npm run build:mp-alipay` → 全链绿（`check-mp-release-bundle` OK，appid `2021007118617439`）。
- 产物时间戳 2026/12/10 22:05；文件数 mp-weixin 279 / mp-alipay 231（与 §28 一致，无异常增减）。
- 两道支付宝泄漏门禁全绿：`verify-alipay-mp-leak`（4 负向挣红 + 基线绿 + 主入口严格档全过，沙箱已清）+ `check-alipay-mp-leak`（36 个 `.axml` + `app.json` 零竞品字样泄漏）。

### 三级抽检（确认 §27 / §29 真落进双端包）

| 维度 | 抽检项 | 结果 |
|---|---|---|
| 标识符（支付宝 `.js` 未混淆） | `availableCents` / `frozenYuan` / `visibleRefundRequests` / `REFUND_LIST_CAP` / `payingOrderId` / `onBeforeUnmount` | 全部命中（16 / 24 / 2 / 5 / 5 / 8） |
| 零命中 | `fromMsg`、`当前余额` | 0 / 0 ✅ |
| 模板字符串（`.axml`） | 可用余额 / 冻结 / 仅显示最近 / 条退余额申请 | 9 / 5 / 4 / 1 ✅ |
| CSS 收口（源码门禁） | consumer-mp 死兜底 / 未对齐 / 未声明 | **0 / 0 / 0**（`check-mp-css-dead-fallback` 绿） |
| CSS 收编 | 6 个新令牌（`--text-secondary` 等）在产物声明 | 6 / 6 命中 ✅ |

**源码残余兜底说明**：consumer-mp/src 有 4 处带 hex 兜底的 `var`，全部是 `var(--brand-ink, #0f3f3c)` —— `--brand-ink` 是 page-only 令牌（仅两端 `App.vue` 的 `page` 块声明，不在 `theme.css :root`），门禁 R2 允许带兜底且值已对齐 page 块值（`#0f3f3c`），判「未对齐 0」正确。产物里残余的兜底（mp-weixin 90 处 / mp-alipay 52 处）**主要来自 `packages/shared-uni` 源码（50 处带 hex 兜底）**，不在本批 §29 清理范围（本轮只清 consumer-mp；shared-uni 清理是波及双端 + admin 的独立立项，见下文待议）。

### 新发现：支付宝产物 .js 的「微信」字样定性（修正 §五-A / C-1 的收益评估）

取证支付宝产物 `.js` 内全部 29 处「微信」字样，逐一定性：

**A. 运行时死字符串（支付宝端运行时不渲染，可清）—— 约 15 处**

- `pages/login/login.js` ×6：`isMpAlipay ? 支付宝文案 : 微信文案` 三元死分支（按钮 / 副标题 / 两处错误文案）；另 ×2：`微信登录失败` / `微信一键登录失败`（`onWxLogin` 路径，支付宝端不触发）。
- `utils/account.js` ×2：`已开通微信支付分` / `请开通微信支付分`（`payscoreEnabled` 分支，支付宝端为 false 不显示）。
- `utils/pay-channel.js` ×1：`{ key:"WECHAT", label:"微信免密" }`（渠道列表项）。
- `components/open-prep-drawer.js` ×1：`c === "WECHAT"` 分支文案。
- `utils/dispute-evidence.js` ×1：相册权限提示三元死分支。
- `pages/index/index.js` ×1：`acc.payscoreEnabled` 分支。
- `pages/feedback/feedback.js` ×1：占位文案三元。

**B. 正当表述（支付宝端用户也要看到，不能清）—— 8 处**

- `pages/policy/detail.js` ×5：隐私政策 / 协议里同时说明微信与支付宝渠道（授权获取 OpenID、扣款、退款）—— §3.1 已判定正当。
- `pages/help/help.js` ×2：帮助页「微信 / 支付宝免密」「微信充值 / 支付宝充值」。
- `pages/recharge/recharge.js` ×1：「原路退回微信 / 支付宝充值」。

**C. 第三方依赖（控不了）—— 4 处**

- `common/vendor.js` ×4：`pay_channel.WECHAT:"微信"` 等枚举字典 + 一条开发环境提示（「微信：详情→本地设置」，release 包是否应剔除待查）。

**对原推荐的修正（重要）**：

1. 即使做掉 A（清 15 处死字符串），支付宝产物 `.js` 仍有 **12 处「微信」**（8 正当 + 4 vendor），**无法做到零微信** —— A 实现不了「支付宝包 .js 零微信」。
2. 现有 `check-alipay-mp-leak.mjs` **故意不扫 `.js`**（文件注释 §15-18 明确：机审基于页面截图 / 标题扫描，不扫 `.js` 文本；`.js` 里是运行时死字符串；全清会破坏双端代码）—— 这是有意识的设计决策。C-1（加 `.js` 字面量门禁）与之冲突，且需放行 policy / help / vendor 的正当表述，误报与白名单成本高。
3. A 的真实收益：消除 15 处死字符串 ≈ 减几百字节包体（可忽略）+ 代码洁癖，**非风险防御**（机审不扫 `.js`；正当表述仍在）。

**结论**：A 的收益 / 代价比低于预期（改 8 文件 15 处 + 双端渲染重测，换不来零微信，且不解决任何现网风险）。建议**维持 §3.1 的「可接受」判定，不做 A**，除非出现「支付宝开始扫 `.js` 文本」的确切信号。C-1 不建议加（违背现有设计决策）。是否仍要做 A，等你拍板。

### 待议（独立立项，非本批）

- `packages/shared-uni` 50 处带 hex 兜底的 `var`：清理波及 consumer-mp + merchant-mp（两端产物兜底主要来源）+ 可能 admin-vue，需单独评估（要保证 H5 / 小程序双端渲染不退化）。
- ~~`vendor.js` 里「微信：详情→本地设置」开发环境提示在 release 包的去留~~ ✅ **已查证**：来自 `packages/shared-uni/src/request.ts:251-262` 的 `fullHint`，其外层判据 `verbose = isDevBuild || isLocalDebugApi(baseUrl)`（L203）在 release 构建恒 false ⇒ 该段**运行时永不执行**，仅字符串字面量未被 tree-shake 掉，与 A 类同质（死字符串、机审不扫 `.js`、不影响功能）。不单独处理；若后续做 shared-uni 兜底清理立项，可一并用条件编译 / `import.meta.env.DEV` 包裹让 release 不打包。

### 累计未修台账（截至 §30）

**缺陷台账仍为空**。未修项：**P3 观察 ×1**（`use-auto-refresh` 的 `inFlight` —— 维持不修：共享原语「串行不叠请求」约束，改动波及 merchant-mp）+ **轻微 ×3**（`member` 到期数〔有意为之〕、`orders` tab 徽标〔维持〕、`index` 非 scoped `.landing-host` 重复〔未动，待真机〕）。**CSS 兜底漂移已收口**（consumer-mp 0/0/0；merchant-mp 棘轮冻结 625/3/12）。**A / C-1 经取证后判定暂不做**（见上「对原推荐的修正」）。

**待办（非缺陷）**：芝麻先享开通后支付宝端需补签约入口（web-view 形态，上线前必须处理）；~~`mp-alipay/static/payscore` 三个 logo 仍在包内~~ ✅ 已清（见下「收尾」）；老客户端不带幂等键 ⇒ 积分兑换仍非幂等（等发版）；**真机复测**（授权页 2 处文字颜色 `#666`/`#555` → `#6b7280` 观感 + §6 的 13 条）。

### 收尾：清支付宝端冗余 payscore logo（2026-12-10，不加门禁）

- **发现**：`src/static/payscore/` 三个 logo 仅被 `pay-score-tag.vue` 的 `#ifdef MP-WEIXIN` 块引用，微信端必须保留；支付宝端条件编译渲染空、产物代码零引用，但 uni-app 默认全量拷贝 `src/static/` ⇒ 支付宝包里冗余 ≈13.7KB。源文件不能删（删了微信端 404）。
- **做法**：新增 `scripts/clean-alipay-mp-static-excludes.mjs`（幂等：目标不存在即跳过），接入 `build:mp-alipay` / `build:mp-alipay:dev` 链，在 `uni build` 之后删 `dist/.../mp-alipay/static/payscore`；源文件不动。不加防回归门禁（纯包体优化，非安全 / 资金，避免过度工程）。
- **验证**：重建双端——mp-alipay 文件数 231→228、产物代码 `payscore-logo` / `static/payscore` 路径引用 0、`check-mp-release-bundle` / `check-alipay-mp-leak` 绿；mp-weixin 三个 logo 全保留（2090 / 4578 / 7090 字节）、`check-mp-scoped-hash` / `check-mp-release-bundle` 绿；`format:check` / `check-mp-css-dead-fallback`（consumer-mp 0/0/0，merchant-mp 棘轮冻结 625/3/12）未退化。

### 收尾二：本批缺陷类固化的 4 个门禁（2026-12-11）

**立项口径**：§23 / §27 修的是**实例**，本批把其中反复出现的**缺陷类**固化成门禁 ——「修实例不修模式，第 N+1 次出现只是时间问题」（与 `check-mp-defect-classes` 同哲学）。原盘点 5 项，用户拍板：**做 4 项、放弃 1 项**。

| 门禁 | 缺陷类原型 | 判据要点 | 实测现状 | 夹具 |
|---|---|---|---|---|
| `check-mp-public-config-cache` | §23 的 7 处页面每次 onShow 直打 `consumerPublicConfig()`（每页多一次请求；公开配置失败时整页挂 —— `messages` 的 `Promise.all` 曾整页失败） | R1 扫双端 `pages/`+`components/`（剥注释），出现 `consumerPublicConfig(` / `merchantPublicConfig(` 即红（合法调用点只有 utils 下的 API 定义 + 缓存层，天然不在扫描范围）；R2 文件数锚点；R3 缓存层必须在位 | 双端 79 文件零直打（consumer 32 / merchant 47），缓存层在位 | 16 断言 |
| `check-mp-dead-emits` | §23 `HomeCartBar` 声明 `refresh` / `needHelp` 且首页绑着 `@refresh` / `@need-help`，但组件**从不 emit** ⇒ 双向死代码（组件白声明 + 父组件白绑定） | R1 声明的事件组件内零 `emit('x')` / `$emit('x')` → 红（**只看「声明 vs 绑定」抓不到它** —— 当时两者都在，坏在「从不 emit」）；R2 声明的事件全仓零 `@x` / `v-on:x` / `v-model:arg` 绑定 → 红；R3 声明数锚点 | 14 组件 / 41 事件声明全部「真被 emit」且「真被绑定」（扫描 81 个 .vue） | 21 断言 |
| `check-mp-deeplink-params` | §23 `messages` 三处深链带目标页根本不读的参数（`recharge?orderId=` / `marketing?campaignId=` / `coupons&fromMsg=1`）⇒ 死参数 + 给用户错误的「有定位能力」预期 | R1 静态深链的目标页必须存在；R2 query 的每个静态键必须被目标页消费（剥注释后键名作为标识符出现）；R3 静态深链数锚点 | 70 条静态深链可达 / 28 个 query 键均被消费；**如实报告 7 处非字面量 `url` 调用静态判不了** | 29 断言 |
| `check-consumer-balance-display` | §27 `recharge` 把「当前余额」展示成 `balanceCents`（账面），与余额页 / 抽屉 / 我的页的「可用余额」口径不一致，冻结中的钱被算进可用 | R1 consumer-mp 的 `pages/`+`components/` 禁直读 `balanceCents`（必须走 `availableCents()`）；R2 凡用 `availableCents(` 展示余额的文件必须同时给出冻结口径；R3 双锚点 | 32 文件零直读 `balanceCents`，5 个余额展示点均给出冻结 | 15 断言 |

**范围与边界（刻意声明，避免读成「全覆盖」）**：

- `check-consumer-balance-display` **只含 consumer-mp** —— merchant-mp 的 `WalletPage.vue` **有意**同时展示可用 / 账面 / 冻结三个数字（CB-086「欠款可见」：后端 `availableCents` 按 0 钳制，负余额只在账面数字里），直读 `balanceCents` 是正确做法，纳入本门禁会误报。
- `check-mp-deeplink-params` 只判**静态可解析**的 url；动态形态（`url: raw` 变量、路径含 `${}`、query 整体动态 `?${q}`）静态判不了，一律跳过并**如实计数**（否则输出「0 条动态跳过」会让人误读成全覆盖）。只判「读没读」，不判「读了有没有用」—— §27 `coupons` 的 `fromMsg` 曾是「读了只写死 ref」形态，属已知漏报。
- `check-mp-dead-emits` 的 R2 按事件名全仓匹配、不做组件标签归属解析 ⇒ 不同组件的同名事件会互相「掩护」（已知漏报）；范围限 consumer-mp + merchant-mp（admin-vue 的声明含嵌套对象 payload `action: [{ key: string; row: any }]`，本解析器会把内层键误当事件名，故不纳入）。

**过程中被实跑抓出的判据漏洞（留痕，证明锚点与夹具有效）**：

1. `check-mp-public-config-cache` 与 `check-consumer-balance-display` 的 **R3 锚点当场抓到路径 bug**（`collectFiles` 内部拼了 `src`，main 又传已含 `src` 的常量 ⇒ 变成 `src/src/pages` 扫到 0 个）—— 没有锚点会**恒绿**；后者同时删除因此不再被引用的 `SRC` 常量（避免 lint 报未使用）。
2. `check-mp-dead-emits` 首跑红 3 条 `update:xxx`，查出四个判据漏洞并修正：① `v-model:arg` 语法糖隐含 `@update:arg` 绑定（本仓 `HomeLanding` 正是此形态）；② 绑定名 camel/kebab 归一化（组件声明 `openCart` ↔ 模板 `@open-cart`）；③ **模板注释里的 `@refresh` 会把死绑定掩护成「有绑定」**（§23 留痕注释正是此形态，不剥注释会漏报）；④ 只扫 `<template>` 段，否则 CSS 的 `@media` 会污染绑定集合。
3. `check-mp-deeplink-params` 初版统计不诚实：输出「0 条动态跳过」，实际 7 处非字面量 `url` 调用根本没进 `links`（既没算静态也没算动态）⇒ 改为 `navCalls - links.length` 如实计数。

**放弃的第 5 项（轮询 / 定时器卸载未清理）—— 判据不可靠，不做**：

§27-4 的原型（`open-prep-drawer` 抽屉关闭后仍轮询 9s）用的是**循环 + Promise + `setTimeout` + 取消令牌**（`payScorePollToken`），不是 `setInterval` —— 静态判不出「循环里是否检查了取消标志」，需语义理解。而能静态判的部分（`setInterval` 必须配 `clearInterval` + 卸载钩子）**现状已全部合规**（`index.vue` 3 个 timer / `login.vue` / `official-account-bind.vue` / `device-ad-banner.vue`），且跨文件清理（composable 提供 `stop` 由页面调用）会误报。判据抓不到它要防的问题、现状已绿、误报风险高 ⇒ 硬做不如不做。

**验证**：`check-audit-gates-wiring` 绿（聚合链 235 引用全有定义、341 个 `check-*.mjs` 全接线、夹具覆盖 170/221，豁免 51/68 只减不增）；`format:check` 4 个门禁的 8 个文件全合规。
