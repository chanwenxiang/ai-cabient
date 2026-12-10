# 商户端微信小程序复审 · 2026-12-09

审查对象：`clients/merchant-mp` 及其发布产物 `clients/merchant-mp/dist/build/mp-weixin`（构建于 2026-12-09 20:01:43，`.build-kind` entries `mp-weixin` = release）。
基线 dev `b831314b`；`clients/merchant-mp` 工作区无改动。全程只读，未改代码、未重跑构建。

方法：产物结构/体积/配置/资源核对 + 24 条门禁实跑 + `vue-tsc` + 全量单测 + 近批提交（补货改名 / 采购入库 / 报表合并 / 费用明细）与产物一致性比对。

## 结论

**产物具备可上线形态**：38 页（主包 6 + 30 个分包 32 页）、主包 1039.1KB / 分包 423.5KB，真 appid + 生产基址 + release 标记齐备，导航 20 个跳转零死链，新功能（费用明细 / 月结调整）已在包内。

**1 项 P2（已修）**：`dist/build/` 下残留两个 11-04 的旧产物目录，其中一个是 **dev 包**（回环/局域网基址）—— 已删除，并把该判据写进门禁（17 项断言）。**1 项 P3（未达成）**：echarts 在主包 vendor（583.9KB / 主包 56%）；按用户要求尝试分包优化，但 **当前 uni-app 工具链不支持**（开 `optimization.subPackages` 后产物字节完全一致），已回退无效配置并留下三条可选路径。

**第三轮深挖（20:52–21:12）** 又补跑 16 条商户门禁（全绿），新增 **1 项 P2 + 4 项 P3**：费用明细服务端 `limit 200` 却无任何截断提示（静默截断）、`pages/password-change` 成孤立页且死接口随包发布、截图巡检清单与导航权限映射仍登记已删的 `cabinet-reports`、登录页背景图 92.1KB。

**第四批修复（21:18–21:26，N1–N5 全部落地并重建验证）**：上述 1 项 P2 + 4 项 P3 已全部修复；重建后 **37 页**（主包 6 + 分包 29 根 / 31 页）、主包 **977.5KB** / 分包 **420.7KB** / 总 **1398.2KB**（较复审时 1462.6KB 降 64.4KB），`vue-tsc` exit 0、41 文件 **304 例单测全过**、release 门禁串（含 `check-mp-release-bundle`）exit 0。未达成项仅剩 echarts 主包 vendor 583.9KB（M2，受工具链限制）。

## 问题清单

| 级别 | 问题 | 证据 | 影响与建议 |
|---|---|---|---|
| P2 | `dist/build/` 残留 11-04 旧产物目录，其中 `.mp-weixin-old-1104` 是 **dev 包** | `du -sh`：`.mp-weixin-old-1104` 2.0M、`.mp-weixin-prod-1104` 2.0M；`old` 的 `common/vendor.js` 含 `http://127.0.0.1` 与 `http://192.168.1.8`，`prod` 含 `192.168.1.8`；两者 `project.config.json` 都是真 appid `wxf7de3625991a6431` | 开发者工具导入/上传时按目录名很容易挑错，错传 `old` 就是 2026-11-19 事故同型（线上请求打回环）。`check:mp-release-bundle` 的 `DEFAULT_ROOTS` 只覆盖 `dist/build/mp-weixin`（+ 两端 consumer），**扫不到这两个目录**。建议：删除两目录（或移到 `dist/archive/`），并把门禁扩为「`dist/build/` 下存在非 `mp-weixin` 的产物目录即红」。**已修复（M1）**：两目录已删除；`check-mp-release-bundle` 新增 `evaluateStrayDirs` 判据 + 2 条夹具用例（17 项断言全过） |
| P3 | 主包 `common/vendor.js` 583.9KB，echarts/zrender 被提到主包 | 主包体积 top1 = `common/vendor.js` 583.9KB（占主包 1039.1KB 的 56%），其中命中 `zrender`/`echarts` 标识；唯一图表使用方 `pages/business/business.js` 仅 9.4KB（分包）；`utils/echarts-setup.ts` 已做按需引入 | 首包下载与首屏冷启动被无谓拉长（商户端常在弱网/柜机现场用）。尝试路径已实测：`manifest.json` 加 `mp-weixin.optimization.subPackages: true` 后重建，产物**字节完全一致**（主包 1039.1KB / 分包 423.5KB / vendor 583.9KB 三项不变），`uni-cli-shared` 与 `vite-plugin-uni` 均为 `3.0.0-4010520240507001`、源码中无 `subPackages` 分包优化实现 ⇒ **本工具链不支持**，已回退该配置。后续三选一：① 升级 uni-app（跨 2024-05 → 新版，风险大，需独立排期）；② 图表改为服务端出图 / 轻量 canvas，把 echarts 从主包摘掉；③ 接受现状（主包 1039.1KB 仍低于 2MB 上限） |

## 已核查通过（可复核）

- **结构**：38 页 = 主包 6（home/devices/alerts/mine/login/password-change）+ 30 个分包根 32 页；逐页 `.js/.wxml/.json` 齐全，**0 缺件**；tabBar 4 页（工作台/柜机/待办/我的）均在主包，6 个图标全部存在；新页 `pages/settlement-detail` 已注册在分包。
- **体积**：总计 1462.6KB，主包 1039.1KB，分包 423.5KB（微信主包上限 2MB）；`static` 129.8KB，模板/CSS 字面引用 0 悬空（`menu/*` 由 `menuIcon()` 动态拼接、`bg-vending-night.jpg` 由登录页 import）。
- **配置**：`project.config.json` appid `wxf7de3625991a6431`、`urlCheck:true`；`app.json` `lazyCodeLoading:requiredComponents`、`preloadRule` 4 项均指向主包 tab 页；`.build-kind` = release。
- **基址**：`https://cabinet.easygovm.com`；`192.168.1.8` / `VITE_API_BASE_URL` 在产物中 **0 命中**（与 consumer 端 F4 修复同口径）。
- **产物新鲜度**：产物 20:01:43 已包含 20:01:52 提交 `0c3e98d0`（商户端可查费用明细与月结调整）的内容 —— `pages/settlement-detail/settlement-detail.js`、`pages/bills/bills.wxml`（「费用明细」入口）、`pages/settlements/settlements.wxml` 三处落地，**与当前源码同批**。
- **一致性**：`merchant-nav.ts` 的 20 个 `url` 全部命中产物页面（**0 死链**）；此前「发起补货 → 临时补货」改名与「销售报表并入经营分析」在产物内已收敛（残留文案均为注释或账单口径描述）。
- **质量**：`vue-tsc --noEmit` exit 0；单测 **41 文件 / 304 例全过**；门禁 24 条全绿（清单见附表 A）。

## 附表 A：门禁实跑（exit code）

| 门禁 | exit | 门禁 | exit |
|---|---|---|---|
| merchant-endpoints | 0 | mp-a11y | 0 |
| replenishment-checkin-contract | 0 | mp-emoji-icon | 0 |
| notification-template-seeded | 0 | mp-touch-target-ratchet | 0 |
| mp-tabs-layout | 0 | mp-scoped-hash | 0 |
| mp-pull-refresh | 0 | mp-release-bundle | 0 |
| mp-css-token-fallback | 0 | csv-escape | 0 |
| mp-unit-tests-wired | 0 | menu-permissions | 0 |
| mp-defect-classes（294 文件） | 0 | frontend-perm-codes | 0 |
| shared-component-sync | 0 | mp-template-comments | 0 |
| selfpickup-copy | 0 | mp-gate-negative | 0 |
| miniapp-privacy-declaration | 0 | ui-barehex-ratchet | 0 |
| ui-spacing-ratchet | 0 | consumer-endpoints（口径对照） | 0 |

第三轮补跑 16 条（全部 exit 0）：`merchant-nav-guard`、`merchant-me-gated-load`(+negative)、`ops-device-scope`(+negative)、`permission-matrix`(+negative)、`settlement-split`、`revenue-split-status-single-source`、`warehouse-movement-dict`(+gate-negative)、`device-code-input`、`nav-perms`、`merchant-daily-report`、`merchant-report-lifecycle`、`money-yuan-prefix`。

## 附表 B：产物结构

| 维度 | 复审时（20:01 产物） | 修复后（21:24 重建） |
|---|---|---|
| 页面 | 38（主包 6 + 分包 30 根 / 32 页） | **37**（主包 6 + 分包 29 根 / 31 页） |
| 主包 / 分包 | 1039.1KB / 423.5KB（总 1462.6KB） | **977.5KB / 420.7KB（总 1398.2KB）** |
| 最大文件 | `common/vendor.js` 583.9KB、`static/bg-vending-night.jpg` 92.1KB、`utils/merchant-api.js` 17.4KB | `common/vendor.js` 583.9KB、`static/bg-vending-night.jpg` **30.7KB**、`utils/merchant-api.js` 17.4KB |
| appid / 基址 | wxf7de3625991a6431 / https://cabinet.easygovm.com |
| tabBar | 工作台 · 柜机 · 待办 · 我的 |

## 第三轮深挖（2026-12-09 20:52–21:12）

补跑 16 条商户相关门禁（全绿，清单见附表 A 末行），并逐页做了「入口可达性 / 静默截断 / 陈旧夹具 / 大资产」四类扫描，新增 **1 项 P2 + 4 项 P3**：

| 级别 | 问题 | 证据 | 建议 |
|---|---|---|---|
| P2 | 费用明细**静默截断**：服务端硬性 `limit 200`，页面无任何上限提示 | `MerchantFinanceService.listFeeLedgers`（`services/.../MerchantFinanceService.java:245-254`）末尾 `.last("limit 200")`；`pages/settlement-detail/settlement-detail.vue` 全文 grep「最近 / 上限 / 仅 / 最多」**0 命中**，列表无分页、无加载更多、无尾部提示 | 本页正是为解决「商户被扣费看不到逐条依据」而建，超过 200 条后又回到「看不全却不知道」的老问题（项目 G 类缺陷）。建议：tab 顶部加「仅显示最近 200 条（按日期倒序）」，列表底部到上限时出「更早记录请在运营后台导出」；或后端响应补 `total`/`truncated` 字段由前端展示 |
| P3 | `pages/password-change` 成**孤立页**（38 页中唯一无任何跳转引用），且死接口随包发布 | `git log -S` 定位：`b825f47f`（今日 11:23）「我的页删『修改密码』『关于』——改密移交后台账号管理…死代码清理…包重建产物零残留」只删了 `mine.vue` 的入口与 handlers；`pages/password-change`（4 个文件）仍在产物内，`merchantPasswordChange` 仍留在 `api/endpoints.ts:197`、`utils/merchant-api.ts:605`；全仓无 `navigateTo` 指向该路由 | 按该提交的既定方向删页 + 删死函数（含单测引用），或明确恢复入口；当前状态是「不可达但随包发」 |
| P3 | 截图巡检清单仍登记已删页面 | `scripts/ui-screenshot-pages.json:129-130` 有 `name: cabinet-reports` / `path: /pages/cabinet-reports/cabinet-reports`；该清单由 `scripts/ui-screenshot-runner.mjs` 读取 | 该页已被 `28048707` 删除 ⇒ 巡检跑到这一项必 FAIL。删除该条目 |
| P3 | 导航权限映射残留已删页面 | `scripts/check-nav-perms.mjs:86` `'cabinet-reports': 'biz'` | 陈旧条目，无功能影响；顺手删 |
| P3 | 主包大图偏重 | `static/bg-vending-night.jpg` **92.1KB**（占主包 1039.1KB 的 8.9%），仅登录页背景使用（`pages/login/login.vue:140` import） | 压到 ~30KB（1600px、q80）可省 60KB 首包 |

## 修复记录（2026-12-09 20:43–21:05）

| 项 | 改动 | 落点 | 验证 |
|---|---|---|---|
| M1 删旧产物目录 | 删除 `dist/build/.mp-weixin-old-1104`（dev 包）与 `.mp-weixin-prod-1104` | `clients/merchant-mp/dist/build/` | 目录只剩 `mp-weixin` + `.build-kind` |
| M1 门禁加固 | `check-mp-release-bundle` 新增 `ALLOWED_BUNDLE_DIRS` + `evaluateStrayDirs`，内联（构建末尾）与聚合链两处调用；夹具新增 2 条用例 | `scripts/check-mp-release-bundle.mjs`、`check-mp-release-bundle.test.mjs` | 夹具 **17 项断言全过**；聚合门禁输出「3 个产物均为 release 包，dist/build/ 无残留旧包」；consumer 两端同受该判据保护 |
| M2 分包优化（未达成） | 试开 `mp-weixin.optimization.subPackages: true` → 重建产物**字节完全一致**；工具链（uni-cli-shared / vite-plugin-uni `3.0.0-4010520240507001`）无该实现 ⇒ 回退配置 | `clients/merchant-mp/src/manifest.json`（回退后与 HEAD 一致） | 主包 1039.1KB / 分包 423.5KB / vendor 583.9KB 三项不变；38 页 0 缺件；`mp-scoped-hash`、`mp-defect-classes`、`mp-a11y`、`mp-template-comments`、`merchant-endpoints`、`mp-release-bundle`、`ui-*` 棘轮全绿 |

## 修复记录（第四批 N1–N5，2026-12-09 21:18–21:26）

| 项 | 改动 | 落点 | 验证 |
|---|---|---|---|
| N1 费用明细截断提示（P2） | tab 内容顶部加「仅显示最近 200 条（按扣费日倒序）；更早记录请在运营后台导出」；fee 列表到上限时尾部加「已到 200 条上限…」；常量 `FEE_LIMIT = 200` 与后端 `.last("limit 200")` 同源注释；复用既有 `class="meta"`，不新增 CSS 类（规避 hex/token 棘轮） | `clients/merchant-mp/src/pages/settlement-detail/settlement-detail.vue` | 产物 `pages/settlement-detail/settlement-detail.wxml` grep 命中「仅显示最近」「条上限」；typecheck 0、304 例单测全过 |
| N2 删孤立改密页（P3） | 删 `pages/password-change/` 4 文件；`pages.json` 注销该分包块；删 `api/endpoints.ts` 的 `merchantPasswordChange`、`utils/merchant-api.ts` 的 `changePassword`；`pages/team/team.vue` 两处注释去掉「对齐 password-change.vue」措辞 | `clients/merchant-mp/src/pages/password-change/`（删）、`pages.json`、`api/endpoints.ts`、`utils/merchant-api.ts`、`pages/team/team.vue` | 产物 38 → **37 页**；`grep -r password-change dist/build/mp-weixin` **0 命中**；全仓 src 无残留引用 |
| N3 清截图巡检清单（P3） | 删 `cabinet-reports` 条目 | `scripts/ui-screenshot-pages.json` | `prettier --check` 通过；清单剩余条目路径均可解析 |
| N4 清导航权限陈旧映射（P3） | 删 `'cabinet-reports': 'biz'` | `scripts/check-nav-perms.mjs` | `check:nav-perms` exit 0 |
| N5 登录背景图瘦身（P3） | 经 `dumate-mediakit-image` 压到 1600px 长边、q80，**92.1KB → 30.7KB**（省 61.4KB）；`login.vue:140` import 路径不变 | `clients/merchant-mp/src/static/bg-vending-night.jpg` | 产物内 `static/bg-vending-night.jpg` 30.7KB；主包 1039.1 → 977.5KB |

**N6 验收**：`vue-tsc --noEmit` exit 0；`vitest run` **41 文件 / 304 例全过**；`npm run build:mp-weixin` exit 0（`validate-miniapp-env` 通过、`inject-miniapp-env` appid `wxf7de3625991a6431` + `urlCheck=true`、`mp-scoped-hash` 成对、`mark-mp-build-kind` release、`check-mp-release-bundle` OK）；`prettier --check` 全部通过；`dist/build/` 仍只有 `mp-weixin` + `.build-kind`。体积：主包 **977.5KB**、分包 **420.7KB**、总 **1398.2KB**（-64.4KB）。**未重建的部分**：consumer 两端包未受本批改动影响，无需重建。

## 未覆盖与限制

- 未在微信开发者工具真机/模拟器实测：图表渲染、导出、拍照留证、开门联动等真机行为无画面证据。
- **构建覆盖范围**：复审阶段（20:01 产物）未重跑构建，以产物取证；第四批修复后已重建（21:24），37 页 / 总 1398.2KB 为修复后实测值。本机 node `v22.22.3` 仍低于包 `engines` 要求 `>=24.18.0`（`uni build` 可跑通）。
- 后端接口（费用明细/调整记录的口径与权限）不在本次客户端产物范围；仅核对了前端调用点与页面落地。