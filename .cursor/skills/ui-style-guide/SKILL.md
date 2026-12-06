---
name: ui-style-guide
description: >-
  AI Cabinet 三端（admin-vue / consumer-mp / merchant-mp）UI 样式与文案规范速查。
  Trigger when 写/改任何三端页面、组件、样式、提示文案、KPI、列表加载态，
  or when reviewing UI diffs for 裸色值/提示层级/热区/文案口径 compliance.
  来源：docs/UI_STYLE_UNIFICATION_PLAN.md（2026-11-03 定稿 v2，Phase 1–4 已实施）。
---

# UI 风格指南（三端各自统一）

方案 = **自绘 + 系统化**：shared-uni 是跨端小程序设计系统（不引第三方组件库），admin 扩展 `main.css` 令牌语义层。**各端内部统一**（admin=工作台密度、consumer=C 端轻松、merchant=B 端工具感），不追求三端同长相。

## 1. 硬规则（新代码违反即返工）

| 规则                     | 说明                                                                                                                                                                                                                                                                            |
| ------------------------ | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| 颜色必用令牌             | 裸 hex 棘轮**只减不增**：`pnpm check:ui-barehex-ratchet`（admin hex6/hex3/hex8/rgba、mp 同四项）。迁完一页就把降下来的数写回脚本基线                                                                                                                                            |
| `var()` 兜底色也算裸 hex | 新组件写 `var(--card-bg)`，**不要** `var(--x, #fff)`——两端 theme.css/App.vue 已保证 95 令牌全量兜底（`check:mp-css-token-fallback`）                                                                                                                                            |
| WXSS 禁 `color-mix()`    | 小程序样式里不许；`color-mix` 只允许出现在 admin `main.css`（`check:wxss-no-color-mix`）                                                                                                                                                                                        |
| 提示四层                 | 见 §3；**规则/口径解释禁止常驻横幅**（admin `check:admin-banner-ratchet` 基线 52，只减不增）                                                                                                                                                                                    |
| 热区 ≥ 88rpx             | 可点元素热区 88rpx，视觉可以更小 = **热区/视觉分离**，两种写法都被门禁接受：① 外层 hit 容器 ≥88rpx + 负边距（参考 `shared-uni/components/help-tip.vue`）；② 本体小但配 `.X::after{content:"";position:absolute;inset:-Nrpx}` 扩到 本体+2N（参考 consumer index `.stepper-btn`） |
| 数字排版                 | 金额/单号/计数一律 `font-variant-numeric: tabular-nums`；KPI 数字 mp=20px/800、admin 走 `.kpi-*` 类                                                                                                                                                                             |
| 单号全量展示             | ❌ 不做「前 6…后 4」缩略（运营核对需要，`f14a8319` 已撤销过一次）                                                                                                                                                                                                               |
| 补货措辞                 | 仓→柜=补货员**自提自送**：界面动词只写「领货 / 上柜」，禁「发运 / 签收 / 在途 / 出库」字样（发运只属于采购）                                                                                                                                                                    |
| 禁彩色 emoji 图标        | mp 渲染内容不许出现彩色 emoji（U+1F300–U+1FAFF / 区域指示符 / VS16）：微信端字体渲染不一致、不能随主题着色、读屏会念符号名。要图标走 `app-icon` CSS 形态或 shared-uni 组件。单色排版符号（`✓ → ★ ☑ ✕ ↑`）允许保留（实测 17 文件 35 个）；门禁 `check:mp-emoji-icon` 基线恒 0    |

## 2. 语义色板与三阶（速查）

**admin `clients/admin-vue/src/styles/main.css`**（亮/暗两套，Element 语义色已接线到 `--el-color-*`）

- `--color-success #059669` 正向/完成 ｜ `--color-warning #d97706` 待处理 ｜ `--color-danger #dc2626` 失败 ｜ `--color-info #0284c7` 中性提示
- 图表数据系列固定 `--chart-1..6`（= DONUT_PALETTE）；**KPI 强调色**：营收=`var(--app-primary)`（随主色换肤）、成本=slate、毛利=amber、率=violet、订单/客单=info（`--kpi-accent-*`）
- 三阶：间距 `--space-1..8`(4..40px)、圆角 card/control/dialog=10/8/12px、阴影 card/dropdown/modal 三档

**mp `packages/shared-uni/src/theme.css`**（一处补两端，App.vue 全局导入）

- `--color-pos`(=success #16a34a) 涨/正向金额 ｜ `--color-neg`(=danger #b91c1c) 跌/负向 ｜ `--color-warning` / `--color-info` 既有别名
- 三阶：`--gap-xs/sm/md/lg`=8/16/24/32rpx、圆角 card/control/dialog=24/16/32rpx、阴影两档（mp 阴影宜轻）

## 3. 提示文本四层 + 现成组件

| 层        | 场景                    | 用什么                                                                                                                             |
| --------- | ----------------------- | ---------------------------------------------------------------------------------------------------------------------------------- |
| L1 常驻   | 字段名 + 值本身         | 就是内容，不额外加样式                                                                                                             |
| L2 按需   | 规则/口径解释           | admin `HelpTip.vue`（el-tooltip + 问号）；mp `shared-uni/components/help-tip.vue`（88rpx 热区 + 32rpx 圆点，点击 `uni.showModal`） |
| L3 时机性 | 空态引导 / 错误修复步骤 | `empty-state` / 文字型错误（必含下一步）                                                                                           |
| L4 兜底   | 一句话 + 跳帮助页       | 通用兜底文案「操作失败，请重试或联系管理员」                                                                                       |

- mp 提示类名**新代码只允许三类**：`hint`（行内）/ `help-tip` / `empty-hint`（空态）。`menu-desc`/`intro-desc`/`order-hint`/`filter-tip` 等是页面语义样式，刻意不批量重命名。
- 加载态两标准：列表=**骨架屏** `shared-uni/components/list-skeleton.vue`（条件 `loading && !list.length`；静默刷新/加载更多不显示骨架）；操作按钮=`app-button :loading` spinner。
- 新增 shared-uni 组件必做三件事：`packages/shared-uni/package.json` 加 export → 两端 `pages.json` easycom → `scripts/patch-mp-weixin-appjson.mjs` 的 `OPTIONAL_SHARED_COMPONENTS`（漏了 build 必红 `usingComponents root-absolute`）。

## 4. 文案口径（Phase 5 审计定稿）

- 错误必含修复步骤；后端已给具体原因时**不叠加**泛化句；内部/技术错误不外露。
- 加载类文案以「…」结尾（「加载中…」「处理中…」）；「处理中」作业务状态时不强加省略号。
- 按钮具体化：确认动作写清楚（确认激活/确认提交/通过/驳回），扫码失败 → 「请重试或手动输入柜机编号」。
- C 端设备原文 = **剥离**（`｜设备原文：` 之后不展示）；争议详情/运营后台保留全量。

## 5. 验收面（不可妥协）

- **小程序只用微信开发者工具**（mp-weixin 产物），H5 不是验收面。consumer 自动化口 9421 / merchant 9420，配方见 memory `reference-mp-automator-verify`。
- admin 用 Playwright headed Chrome，亮/暗都看；`:3100` 起不来用独立端口，**不要杀用户的 dev server**。
- admin 某页只剩「跳到主内容」≈ **vite 依赖预构建缓存过期**（动态 import 回 504 `Outdated Optimize Dep`），不是页面缺陷：让用户重启 dev server，或用 `vite --port <自有端口>` 起一份隔离的。
- 骨架屏/加载态这类瞬时状态可以**冻住再截图**（两端实例都行，2026-11-04 商户端实测 `sk-card=4`）：
  1. `mp.evaluate(() => { wx.__origRequest = wx.request; })` 先存原始函数；
  2. `mp.mockWxMethod('request', function (o) { if (/目标路径/.test(o.url)) return new Promise(() => {}); return new Promise(res => wx.__origRequest(Object.assign({}, o, { success: res }))); })` —— 只挂起目标请求，其余透传（否则页面外壳/权限数据也一起没了）；
  3. 截图后**必须** `mp.restoreWxMethod('request')` 或重开工程，mock 会跨 disconnect 残留。
  4. 先跑对照：静态 mock 全回 599，若列表数据消失说明拦截生效；仍出真实数据 = 没拦到（多为跑的是旧产物/旧基址，先按上面「钉环回 + 清 WeappCompileCache」两条排查）。
- 验收交付 = **只对本次实际改动页面**拍「同会话、同数据快照」前后对比；不做 130+ 全量归档，证据留 `.tmp`（gitignore）。
- 🔴 **开发者工具里验证一律钉环回 `http://127.0.0.1`**（2026-11-04 用户拍板）：写 `clients/{consumer,merchant}-mp/.env.development.local` 的 `VITE_API_BASE_URL=http://127.0.0.1`，再 `build:mp-weixin:dev` 重烤。原因：WLAN IP 会漂（本机一天内 `.26→.199→.26` 来回两次），而 `.env.development` 是 `sync-consumer-mp-api.mjs` 按「当时的 LAN IP」生成的 ⇒ 漂移后请求全挂、列表停在加载态。**只有真机预览/扫码才把该文件临时改成局域网 IP**（手机与电脑同 WLAN），用完改回环回。
  - 判据顺序（别一上来怀疑前端）：① `mp.callWxMethod('request', {url:'http://127.0.0.1/api/v2/auth/server-boot'})` 通不通；② 网关 access log 里有没有模拟器请求；③ 产物烤进的基址 `grep -rho "http://1[0-9.]*" dist/*/mp-weixin/`；④ 都对但页面仍旧 ⇒ 编译缓存陈旧：`cli quit` → 删 `%LOCALAPPDATA%/微信开发者工具/User Data/<hash>/WeappCache/WeappCompileCache` → 重开（`cli cache --clean compile` 对内联常量不够）。
- 🔴 **网络变更后先重烤 mp env**：两端 `.env.development` 由 `scripts/sync-consumer-mp-api.mjs` 烤的是**当时局域网 IP**，且 `clients/*/.env.development.local` 优先级更高。IP 漂移时请求连不到网关 ⇒ 列表永远停在加载态（骨架屏/「加载中…」），极易误判成前端 bug。修法见上一条。
- 🔴 **整页无样式（大字裸排/图标巨物/tabbar 变文字）＝产物被两个生产者混写**，不是样式回归。一条命令判：`pnpm check:mp-scoped-hash`（同页 wxml 的每个 `data-v-*` 必须出现在同名 wxss 里；缺一个即坏，也可手工 grep 单页）。
  成因（2026-11-06 实证订正，比旧记的「拷贝撞车」更硬）：watcher 与一次性 `uni build` 对**同一份未改动的源码**算出的 scoped id 就不同（home.vue 全程没改：build 侧 wxml/wxss 同 `05765592`，watcher 重写的 wxss 是 `0cd09a48`），且 watcher 一次重建会重写全部 wxss、只重写改动那一页的 wxml ⇒ 目录里混过两种产物之后，任何一次重建都成片错位。
  结构修法（已落地）：`dist/dev` 归 `dev:mp-weixin` watcher 独占；一次性 `build:mp-weixin:dev` 只写 `dist/build`（`scripts/sync-mp-weixin-dev-dist.mjs` 已删，别再加回来）。
  处置顺序：① 先查 `clients/*/src` 近 30 分钟是否有人改（有 ⇒ watcher 是在用的，**禁止杀**）；② 把开发者工具指到 `dist/build/mp-weixin` 继续验收；③ 要修 `dist/dev` 只能让 watcher **冷启动一次全量重发**，不要用一次性构建去盖它；④ 只有确认 watcher 是残留的才按旧配方杀进程 + 删两个 dist + 全量重烤 + 清 `WeappCompileCache`。

## 6. 门禁命令（改 UI 后自查）

```bash
pnpm check:ui-barehex-ratchet        # 裸色棘轮（只减不增）
pnpm check:ui-spacing-ratchet        # 间距阶裸值棘轮（admin 856 / mp 0，只减不增）
pnpm check:admin-banner-ratchet      # admin 常驻 el-alert 棘轮（基线 52）
node scripts/check-mp-a11y-coverage.mjs      # mp role/aria 覆盖（阈值 95%）
node scripts/check-mp-touch-target-ratchet.mjs # mp 小热区棘轮（<88rpx，基线 0；--print 看清单）
node scripts/check-mp-emoji-icon.mjs          # mp 渲染内容禁彩色 emoji（基线恒 0）
node scripts/check-mp-css-token-fallback.mjs # 两端 page 块 95 令牌兜底
node scripts/check-wxss-no-color-mix.mjs     # WXSS 无 color-mix
node scripts/sync-shared-uni-components.mjs --check  # shared 组件无本地副本
node scripts/pre-push-ci-preflight.mjs       # 推送前全链（规则 pre-push-ci-green）
node scripts/ui-screenshot-runner.mjs --surface=all   # 三端截图+健康检查（本地用，不进 CI；见 §5 前置）
```

- 截图 runner 判读：`FAIL`=白屏/console error/骨架屏 7s 未复位（真回归，必须修）；`CHANGED`=**像素差异占比 > 0.2%**（数据变化也会触发，交人工看 `current/` vs `baseline/`）；`--promote` 把当前一轮认作新基线；`--selftest` 验判据本身（同图必须 0%、两页互比必须显著，防「永远 SAME」假绿）。页面清单在 `scripts/ui-screenshot-pages.json`（加页面改 JSON，勿硬编码）。

## 7. 已拍板禁区（勿顺手改）

单号缩略 ❌ ｜ 设备原文折叠 ❌（是剥离） ｜ KPI 营收写死颜色 ❌（跟 `--app-primary`） ｜ 全量基线图集 ❌ ｜ 存量颜色一次性 codemod ❌（碰到就迁） ｜ devices 页「常驻柜」筛选 ❌ 已按用户拍板删除（保留设备行 ★ 与「清除常驻」） ｜ mp 彩色 emoji 当图标 ❌ 已拍板禁止（门禁基线 0）；单色排版符号 `✓ → ★` 保留、不批量替换（原「41 文件」含注释标记，实测渲染内容 0 彩色 / 35 单色）。
