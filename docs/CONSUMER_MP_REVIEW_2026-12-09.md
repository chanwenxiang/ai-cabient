# 消费者小程序（微信 / 支付宝）产物复审 · 2026-12-09

审查对象：`clients/consumer-mp` 的两份发布产物 ——
微信端 `dist/build/mp-weixin`、支付宝端 `dist/build/mp-alipay`。
基线 dev `e785c0f0`。分两阶段：**复审阶段（17:40–19:35）全程只读**；**修复阶段（19:40–19:56）**按用户指示改代码并重建双端产物。

方法：产物结构/体积/配置静态判据 + 40 条门禁实跑 + `vue-tsc` + 全量单测 + prettier + 两端差异比对 + 源码回溯定位根因。

## 结论

**两端产物均具备可上线形态**：修复后主包 741.3KB / 916.9KB、分包 216.9KB / 268.2KB，配置注入真 appid 与生产基址，无活路径上的跨平台 API 误用，无悬空静态资源、无微信专属组件残留、微信端已无支付宝入口。

复审共发现 **1 项仓库级阻断**（门禁链 2 条红，均由 merchant-mp 改造后夹具未同步引起）、**4 项产物级 P2**、**2 项 P3**。其中 **F1–F5 已修完并重建双端产物**（见「修复记录」），**P1 两条门禁红已由 `2dccafb2`（20:22「补货描述回退对齐锚点 + 负向夹具改指向 bills」）修复，本次 20:26 复跑两门禁均 exit 0**。

## 问题清单

| 级别 | 问题 | 证据 | 影响与建议 |
|---|---|---|---|
| P1 阻断 | `check:audit-gates` 链红 2 条，当前分支不能推 | ① `check:selfpickup-copy` exit 1：`[check-selfpickup-copy] FAIL: merchant-nav 里找不到「缺啥补啥」发起补货描述`（判据 `scripts/check-selfpickup-copy.mjs:296-298`）；② `check:mp-gate-negative` exit 1：`ENOENT ... clients/merchant-mp/src/pages/cabinet-reports/cabinet-reports.vue`（该目录已被 `28048707`「销售报表并入经营分析」删除）。二者均列在 `package.json` 的 `check:audit-gates` 链内 | 今日两笔 merchant-mp 改造（`ce384737` 补货改名、`28048707` 删页）改了被判对象却没同步门禁夹具 ⇒ 任何推送/CI 必红。**虽不属这两个消费者产物**，但同链断言失败意味着「门禁全绿」不能作为本次上线依据。建议：① 锚点改新文案「提交补货/去临时补货」；② 负向夹具换现存页面（如 `pages/bills`） |
| P2 | 支付宝产物没有「发布包」身份标记，也不在发布包门禁覆盖内 | `dist/build/.build-kind` 只有一条记录：`{"kind":"release","distDir":"dist/build/mp-weixin"}`；`scripts/check-mp-release-bundle.mjs` 的 `DEFAULT_ROOTS` 仅含 `clients/consumer-mp/.../mp-weixin` 与 `clients/merchant-mp/.../mp-weixin`；而 `build:mp-alipay:dev`（`uni build -p mp-alipay --mode development`）与 release 共用 `dist/build/mp-alipay` | 与 2026-11-19 微信端「dev 包直传线上」事故同型风险，在支付宝端**无门禁可拦**。本次人工核验该产物确为 release（基址 `https://cabinet.easygovm.com`、双侧无 `http(s)://127.0.0.1|localhost` 带 scheme 地址），但这一结论无法被门禁复现。建议 `build:mp-alipay` 末尾同样跑 `mark-mp-build-kind.mjs` + `check-mp-release-bundle.mjs`（脚本已支持按 distDir 参数化）。**本次已修复（F2）** |
| P2 | 支付宝产物打进微信支付分品牌组件与官方 logo，渲染闸门只靠账号字段 | `dist/build/mp-alipay` 内存在 `packages/shared-uni/src/components/pay-score-tag.js`、`static/payscore/payscore-logo{,@2x,@3x}.png`（合计约 20KB），且在 `pages/index/index.json`、`pages/order-detail/order-detail.json`、`components/live-cart-sheet.axml` 中注册/引用；可见性判据为 `order-detail.vue:857`（`payChannel==='WECHAT'`）、`index.vue:1118-1124`（`channel==='ALIPAY'` 直接 false） | 当前静态不可见；但一旦后端把 `payscoreEnabled`/`payChannel` 串台置真，支付宝端就会渲染「微信支付分」官方标识 —— 项目自己的注释（`index.vue:1116`、`order-detail.vue:101-103`）已写明「支付宝侧品牌体系不同，不得套用微信支付分 logo，评审会判支付渠道标识错用」。建议按 `#ifdef MP-WEIXIN` 裁掉该组件注册与 `static/payscore`。**本次已修复（F1）**：四处用法改 `#ifndef MP-ALIPAY`，组件与引用已不在支付宝产物内（`static/payscore` 20KB 仍随 static 目录复制，属剩余优化项） |
| P2 | 微信产物保留支付宝侧死入口，裁剪方向与支付宝端不对称 | `dist/build/mp-weixin/pages/verify/verify.wxml` 含「支付宝免密」状态行与「↑ 点这里开通支付宝免密」；`components/open-prep-drawer.wxml` 的渠道选择器同时渲染「微信」「支付宝」两个 chip。点击后必落 `open-prep-drawer.vue:353-356`、`verify.vue:299-300` 的「支付宝免密暂未开放」兜底 | 支付宝产物对「微信支付分」是 `#ifndef MP-ALIPAY` 裁掉的，微信端却留着支付宝按钮 ⇒ 同族处理不一致（本项目反复出现的「一端修一端漏」形态）。若资质未开通前不放量，建议微信端同口径隐藏，或仅当 `entryChannel==='ALIPAY'` 时展示。**已按用户指示修复（F5，微信端删除支付宝入口）** |
| P2 | 整包单测并发下 1 例超时，CI 有抖动风险 | 全量 `vitest run`：37 文件 / 260 例，`src/utils/consumer-api-delete-account.test.ts` 的 409 用例 `Test timed out in 5000ms`，连续 2 次复现（17:46 两次全量跑）；单文件跑 535ms 全通过（该用例 489ms） | 根因是 `vi.resetModules()` + `import('./consumer-api')` 的模块装载在并行满载下放大，不是逻辑错误；CI 机器更慢则可能红。建议该用例显式 `{ timeout: 15000 }`（或把 consumer-api 的重模块依赖拆薄）。**本次已修复（F3）**：全量跑 260/260 通过 |
| P3 | release 包内带开发期提示文案 | `mp-weixin/common/vendor.js`（117.9KB）与 `mp-alipay/common/vendor.js`（207.9KB）均含「把 VITE_API_BASE_URL 改成电脑局域网 IP（如 http://192.168.1.8）」分支 | release 下基址不含回环，该分支不可达，属包体与文案噪音（微信「敏感信息」扫描关注点）。可考虑用 `import.meta.env.DEV` 包裹。**本次已修复（F4）**：双端产物 grep 该文案已为空 |
| P3 | 支付宝产物构建时间早于 HEAD 提交 1 分钟 | `mp-alipay` 产物 12:55 vs HEAD `75905d45` 12:56:07（CB-085 服务号解绑）；核对：该提交只动微信端服务号卡，`mp-alipay/pages/messages` 产物无「服务号/解绑」字样 | 无实质滞后；但缺 P2 那条标记，未来无法自证「产物 = 当前源码」。建议补标记后以门禁而非人眼核对 |

## 已核查通过（可复核）

- **结构**：微信 24 页（主包 6 + 15 个分包 18 页）、支付宝 22 页（主包 6 + 14 个分包 16 页）；`pages/payout-authorization`、`pages/messages/official-account-bind` 仅微信侧，符合平台能力分流；逐页 `.js/.wxml(.axml)/.json` 齐全，**0 缺件**。
- **体积**：微信主包 743.9KB、分包 216.9KB、总计 960.8KB；支付宝主包 921.6KB、分包 268.9KB、总计 1190.4KB（微信主包上限 2MB）；`static` 268.2KB，最大三项 `bg-cooler.jpg` 100.1KB、`bg-shop-indoor.jpg` 79.6KB、`share-card.jpg` 31.2KB。
- **配置注入**：微信 `project.config.json` appid `wx6dacefb3671de630`、`urlCheck:true`、`libVersion 3.10.3`；`app.json` 含 `lazyCodeLoading:requiredComponents`，`preloadRule` 指向的分包均存在。支付宝 `mini.project.json` appid `2021007118617439`（非 touristappid）、`component2`/`enableAppxNg` 开启。
- **基址与残留**：两端基址均为 `https://cabinet.easygovm.com`；双侧 grep 无带 scheme 的回环地址；无 `.map/.ts/.vue/.env/.scss` 残留；无 dev 目录混入。
- **资源**：模板/样式引用 `/static` 0 悬空；tabBar 6 个图标全部存在。
- **隐私**：`consumer-mp` 未调用需 `requiredPrivateInfos` 的接口（仅 `getPhoneNumber` + `agreePrivacyAuthorization`），故 `app.json` 无该字段**不构成缺口**；`check:miniapp-privacy-declaration` 绿（2 个 app、2 处调用全声明）。
- **平台 API**：支付宝产物含 `my.getAuthCode` + `consumerAlipayLogin` 活路径，`uni.login({provider:'weixin'})` 为死代码；微信产物无 `my.*` 活路径（源码中 `my.` 均限 `MP-ALIPAY` 分支）。
- **质量门禁**：30 条实跑 28 绿（清单见附表 A）；`vue-tsc --noEmit` exit 0；prettier 全绿；`check:mp-defect-classes` 293 文件 × 20 类零命中；a11y 435/435 + 34/34；触热棘轮 0 超标；令牌回退 103/103；两端 scoped 哈希成对。

## 附表 A：门禁实跑（exit code）

| 门禁 | exit | 门禁 | exit |
|---|---|---|---|
| consumer-endpoints | 0 | miniapp-privacy-declaration | 0 |
| mp-defect-classes | 0 | alipay-mp-wiring | 0 |
| mp-a11y | 0 | alipay-mp-leak | 0 |
| mp-css-token-fallback | 0 | alipay-shell-gate | 0 |
| mp-pull-refresh | 0 | consumer-template-and-tx-scope | 0 |
| mp-tabs-layout | 0 | shopping-action-bar | 0 |
| mp-touch-target-ratchet | 0 | subscribe-banner | 0 |
| mp-emoji-icon | 0 | member-level-rules | 0 |
| mp-unit-tests-wired | 0 | wx-phone-bind | 0 |
| consumer-mp-extract-leftover | 0 | wx-subscribe-state | 0 |
| mp-scoped-hash | 0 | mp-payscore-authorize-params | 0 |
| mp-release-bundle | 0 | mp-payscore-copywriting | 0 |
| ui-barehex-ratchet | 0 | shared-uni-asset-consistency | 0 |
| ui-spacing-ratchet | 0 | ui-review-202612-contracts | 0 |
| selfpickup-copy | **0**（`2dccafb2` 后复跑） | mp-gate-negative | **0**（同上） |

## 附表 B：两端产物对照

| 维度 | 微信 `mp-weixin` | 支付宝 `mp-alipay` |
|---|---|---|
| 页面 | 24（主 6 + 分包 18） | 22（主 6 + 分包 16） |
| 平台专属页 | payout-authorization、messages/official-account-bind | —（按平台裁掉） |
| 主包 / 分包 | 741.3KB / 216.9KB | 916.9KB / 268.2KB |
| appid | wx6dacefb3671de630 | 2021007118617439 |
| 发布包标记 | `.build-kind` entries `mp-weixin` | `.build-kind` entries `mp-alipay`（F2 起） |
| 生产基址 | https://cabinet.easygovm.com | https://cabinet.easygovm.com |
| 微信品牌资产 | 支付分组件 + logo（应有） | 已裁（组件与引用均不在包内；`static/payscore` 20KB 仍随 static 复制） |

## 附表 C：通知通道（服务号 / 订阅消息）双端核查

| 能力 | 微信 `mp-weixin` | 支付宝 `mp-alipay` |
|---|---|---|
| 小程序订阅消息 | **活路径**：`requestOrderSubscribe` 在开门前置（`index.vue:1671/1828/1856`）、结算（`result.vue:498`）、充值（`recharge.vue:656`）、消息中心（`messages.vue:331`，入口 `isMpWeixin && ...`）调用 | **无**：`canSubscribeMessage()` 判据为 `typeof uni.requestSubscribeMessage === 'function'`（`packages/shared-uni/src/notify.ts:99-101`），编译进支付宝包后恒 false ⇒ `requestSubscribe` 直接返回 `skipped`（`notify.ts:147`），`showSubscribeFeedback` 对全 skipped 静默（`notify.ts:239-241`，注释即「2026-12-09 支付宝端真机反馈」） |
| 模板 ID 来源 | 编译期 `VITE_WX_SUBSCRIBE_TMPL_IDS` + 运行期后端公共配置 `wechatSubscribeTemplateId`（`index.vue:1735`、`messages.vue:290`、`result.vue:486`） | 无对应字段；支付宝产物里仍是微信模板字段，只能落空 |
| 服务号 / 官方号 | `messages.vue:29` 官方号卡片 `isMpWeixin && officialConfigured`，CB-085 加了解绑；专属页 `pages/messages/official-account-bind` 仅微信 app.json | 不渲染（同上条件），无对应页；支付宝侧对应载体是**生活号**，本项目未接入 |
| 后端发送实现 | `wechat/WeChatMiniAppClient`、`wechat/WeChatOfficialAccountClient` 两条通道 | 无：`services` 下 grep `alipay.open.app|templatemsg|templateMessage|subscribeMessage` 为空 |

结论：**支付宝端通知是「静默缺失」而非「已接入未测」**。用户在支付宝端只会看到站内消息（消息中心自取），催缴/订单/充值/退款/售后/券临期均无推送。若产品预期两端一致，这是一处功能缺口（支付宝平台提供 `my.requestSubscribeMessage`、生活号、卡包会员消息三条能力，当前一条都没接）；若维持「支付宝只做白名单内部试用」，则应在 `docs/ALIPAY_MINI_APP_LAUNCH.md` 明写「无通知能力」，避免运营侧按微信口径承诺提醒。

附带观察：`requestOpenSubscribe()` 的三个调用点没有平台门控，支付宝端每次开门仍会走一遍取配置 + 合并模板 ID 的死调用（最终静默 skipped），成本可接受但属无效执行。

## 修复记录（2026-12-09 19:40–19:56）

| 项 | 改动 | 落点 | 验证 |
|---|---|---|---|
| F1 裁掉支付宝包内微信专属组件 | `pay-score-tag` 四处用法（首页商品卡 / 订单详情免密方式 / 购物抽屉支付方式 / 开通完成标语）包 `#ifndef MP-ALIPAY`；`WxAdSlot` 的模板用法与 import 同口径包；`wxAdAvailable` 改 `let` + `#ifndef MP-ALIPAY` 赋值（避免 `promoSource==='wxAd'` 命中后渲染空占位） | `pages/index/index.vue:190`、`pages/order-detail/order-detail.vue:104`、`components/live-cart-sheet.vue:51`、`pages/verify/verify.vue:115`、`components/device-ad-banner.vue:56/68/86` | 重建后支付宝产物 `components/` 已无 `pay-score-tag`/`wx-ad-slot`，全包 grep 零引用；`check:alipay-mp-wiring`、`check:alipay-mp-leak` 绿 |
| F2 支付宝纳入发布包门禁 | `mark-mp-build-kind` 改 entries 映射（自动迁移旧单条格式）；`check-mp-release-bundle` 增加 `mini.project.json` 判据、`.axml/.acss` 扫描、`DEFAULT_ROOTS` 补 alipay；`build:mp-alipay(:dev)` 末尾接 mark + check | `scripts/mark-mp-build-kind.mjs`、`scripts/check-mp-release-bundle.mjs`、`clients/consumer-mp/package.json:11-12` | 双端构建日志均 `[check-mp-release-bundle] OK`；夹具 13 项断言全过（新增 3 条支付宝用例）；`dist/build/.build-kind` 现同时登记 `mp-weixin` / `mp-alipay` |
| F3 单测超时 | 409 用例显式 `15000ms` 并注明成因 | `src/utils/consumer-api-delete-account.test.ts:63-75` | 全量 `vitest run` 37 文件 / **260 通过**（修复前全量跑 2/2 超时） |
| F4 release 包开发期文案 | localhost / 局域网 IP 提示改 `import.meta.env.DEV` 门控 | `packages/shared-uni/src/request.ts:218` | 双端产物 grep `192.168.1.8` / `VITE_API_BASE_URL` 均为空 |
| F5 微信端删除支付宝入口 | `verify.vue` 的「支付宝免密」状态行、开通按钮（含脉冲提示）与 card-desc 里的支付宝文案包 `#ifndef MP-WEIXIN`；`open-prep-drawer.vue` 的渠道选择器整块与「开通支付宝免密」按钮同口径裁掉，`payDesc` 增加 `!isMpWeixin` 兜底；`account.ts` 新增纯函数 `resolveEntryChannelForUi`（微信端把扫码带来的 `ALIPAY` 归一为 `WECHAT`），`index.vue` 三处调用改走它；`pay-channel.ts` 的渠道列表按 `platform` 参数过滤，`order-detail.vue` 传 `weixin` | `pages/verify/verify.vue`、`components/open-prep-drawer.vue`、`utils/account.ts`（+`account.test.ts` 2 例）、`utils/pay-channel.ts`（+`pay-channel.test.ts` 1 例）、`pages/index/index.vue`、`pages/order-detail/order-detail.vue` | 重建后微信产物 `verify.wxml` / `open-prep-drawer.wxml` / `recharge.wxml` / `mine.wxml` grep「支付宝免密」「开通支付宝免密」「本次扫码渠道」全为空；支付宝产物仍保留「↑ 点这里开通支付宝免密」；单测 37 文件 / **263 通过** |
| 重建产物 | `build:mp-weixin`（20:25 全链）、`build:mp-alipay`（20:26，含 appid 注入） | `dist/build/mp-weixin`、`dist/build/mp-alipay` | 主包 741.3 / 916.9KB、分包 216.9 / 268.2KB；`vue-tsc` exit 0；prettier 全绿；14 条门禁（含 `mp-release-bundle` 及夹具、`mp-defect-classes`、`mp-a11y`、`mp-template-comments`、`mp-scoped-hash`、`alipay-mp-leak/wiring`、`selfpickup-copy`、`mp-gate-negative`、`ui-*` 棘轮）全绿 |

未修 / 待定：无。原 P1（`selfpickup-copy` / `mp-gate-negative`）已由 `2dccafb2` 修复，本次复跑均 exit 0。

## 未覆盖与限制

- 未在微信/支付宝开发者工具做真机或模拟器实测（本机无 IDE 自动化能力），页面渲染与真机行为**无画面证据**。
- 复审阶段未重跑构建（本机 node `v22.22.3` 低于 `engines` 要求，且重跑会覆盖被审产物）；**修复阶段已用官方脚本重跑双端构建**，产物与当前源码同批。真机/模拟器实测仍缺。
- 支付宝支付/充值链路因平台资质未开通，未实测；服务端接口行为不在本次客户端产物范围。
- 附加说明：支付宝壳小程序 `clients/alipay-mp-shell` 已按用户澄清移出范围（其门禁 check:alipay-shell-gate 当时顺手跑过一次，exit 0；壳与该门禁现已整批删除，2026-12-30 核实，本条为历史记录）。