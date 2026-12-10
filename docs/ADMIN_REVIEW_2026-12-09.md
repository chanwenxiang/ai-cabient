# 后台（admin-vue）复审报告 · 2026-12-09

审查对象：`clients/admin-vue`（后台管理端），基线 dev `c2302822`，工作区干净。
方法：静态判据脚本 + 本地门禁实跑 + 上轮缺陷类型横向复查 + 路由/菜单/权限结构比对。全程只读，未改代码。

## 结论

**1 项阻断（CI 门禁已红）**、**2 项一致性问题**、**1 项数据默认值偏差**、**1 组非阻断 WARN**。
功能与基础质量门禁全部通过：类型检查 0 错、单测 166/166、prettier 全绿、端点/权限/页头等 20 余条门禁 OK。
上轮三类修复（时区显示、remote 选择器、HelpTip 掉行）经横向复查未发现同类残留。

## 问题清单

| 级别 | 问题 | 证据 | 影响与建议 |
|---|---|---|---|
| P1 阻断 | 30 条后台路由 `meta.group` 仍是旧组名（仓储 / 履约仓储 / 财务商户），不在 `NAV_GROUPS` 内 | `scripts/check-admin-route-name-group.mjs` 退出码 1，逐条列出 30 个 path（明细见附表）；`clients/admin-vue/src/router/index.ts` | 该门禁在 `check:audit-gates` 链内（`package.json:52`），CI 的 "Audit regression gates" 必跑 ⇒ 推送必红；当前面包屑因 `findNavByPath` 优先未受影响，但门禁判据正是"声明必须自洽，不能靠兜底"。建议按附表把 30 处 `meta.group` 改为新组名，并重建 `static/admin` 产物（`meta` 会打进 bundle，产物字节必变） |
| P2 一致性 | 侧栏 9 个可见菜单缺图标映射，全部回退为文档图标 `Document` | `clients/admin-vue/src/config/sidebar.ts` 的 `PATH_ICONS`（46–118 行） | `/platform-fund`、`/device-rental`、`/settlement-bill-adjustments`、`/machine-payee-bills`、`/settlement-payees`、`/line-routes`、`/jiangyi-products`、`/warehouse/monthly-close-sheets`、`/warehouse/reconciliation` 与同组金币/钱包图标混排，观感不一致。建议补 Coin / Wallet / Goods 等映射（同类问题此前为 `/warehouse/claims` 单点补过 Money） |
| P2 一致性 | 后端 RBAC 目录名与前端分组名仍对不上：V558 把 `ops:nav:ops` 改为「财务与商户」，前端却拆成「财务结算」「商户管理」两组 | `services/trade-service/src/main/resources/db/migration/V558__nav_group_rename.sql`；`src/config/menu.ts` 的 `NAV_GROUPS` | 菜单管理页"运营侧栏"按后端目录树展示，目录名「财务与商户」与侧栏两个组名不一致；V558 注释自称"与前端对齐"，实际未对齐。属 7 目录 vs 8 组的结构取舍，建议要么统一文案（如「财务与商户（结算 / 商户）」），要么在页面加一句口径说明 |
| P3 偏差 | 线路与提成页默认月份取 UTC 月份：每月 1 日 00:00–07:59（北京时间）打开会落到上个月 | `src/views/finance/LineRoutesView.vue:354` `new Date().toISOString().slice(0, 7)` | 影响"月合计（财务对账）"默认查询范围。同仓库 `WarehouseView.vue:1308` 已有 `now - getTimezoneOffset()*60000` 的正确写法，建议照此修正 |
| WARN 已清零 | 16 处金额语义列未挂 `col-money`（15:38 全部补齐） | 原 `check-admin-table-align` 输出：LineRoutesView 9 处、DeviceJiangyiCapturePanel 1、DeviceJiangyiRestockPanel 1、WarehouseMonthlyCloseTab 1、MachinePayeeBillsView 2、MerchantFeeLedgerView 1、SettlementBillAdjustmentsView 1 | 现输出 `money-label without col-money: 0`，`STRICT_MONEY=1` 亦通过；`WarehouseMonthlyCloseTab` 原挂的无效类 `col-num` 一并换成 `col-money` |

## 附表：30 条 `meta.group` 映射（router/index.ts）

| 现值 | 应改为 | path（行号） |
|---|---|---|
| 财务商户 | 财务结算 | fund-bills(67)、settlement-bill-adjustments(75)、platform-fund(83)、device-rental(89)、machine-payee-bills(203)、settlement-payees(216)、merchant-fee-ledgers(222)、reconciliation(234)、consistency(240)、recharges(309)、balance-refunds(315) |
| 财务商户 | 商户管理 | merchants(185)、line-managers(191)、line-routes(197)、merchant-withdraw(228)、invoices(321)、merchant-onboarding(327)、users(333) |
| 仓储 | 仓储履约 | warehouse/master(257)、procurement(263)、claims(270)、monthly-close-sheets(277)、reconciliation(284)、expiry-alerts(291)、stock(297)、fulfillment(303) |
| 履约仓储 | 仓储履约 | replenishment(179)、ota(357)、sla(363)、replenishment-staff(503) |

另有 `/print`（569 行）同为「履约仓储」，但该页在 `bizChildren` 之外、不进门禁判据，建议一并改掉以免下次踩空。

## 已核查通过（证据复用）

- 类型检查：`npx vue-tsc --noEmit` 退出码 0。
- 单测：`npx vitest run` 26 个文件 / 166 例全部通过（含 sidebar 重组、nav-access 权限判定用例）。
- 格式：`npx prettier --check "src/**/*.{ts,vue}"` 全部符合。
- 门禁 OK：admin-endpoints、admin-endpoint-paths（431 条引用全部命中后端路由）、menu-permissions（82 个菜单码可溯源）、nav-perms、admin-menu-perm-type、admin-write-page-perm（87 页）、admin-write-perm-codes、frontend-perm-codes、admin-header-help（85 个页头无双显/无超长说明）、admin-anti-jitter、admin-banner-ratchet、ui-spacing-ratchet、admin-page-size、admin-dialog-a11y、admin-token-storage、admin-csv-escape、money-column-registration、admin-artifact-pairing、ui-review-202612-contracts、audit-gates-wiring、preflight-wiring。
- 上轮缺陷横向复查：
  - 时区显示：`ReplenishmentStaffView.formatTallyTime` 已统一走 `formatDateTimeMinute`，注释写明 UTC 陷阱，未见同类 `replace('T',' ').slice` 直显。
  - 远程选择器：3 处 remote+filterable（ExternalChannelImportTab、SettlementBillAdjustmentsView、JiangyiProductsView）均已带 `remote-show-suffix`，无遗漏。
  - HelpTip 掉行：全库 61 处 HelpTip 扫描，仅 DeviceDetailView 一处位于 `page-head-meta` 层级，且 abeb6b16 已移入 `.page-title-row`；其余均在标题行内联。

## 未覆盖与限制

- CI 失败日志两次读取返回 EOF，未能取得 "Audit regression gates" 的字面失败行；以本地同门禁复现失败作为证据。若需逐字确认，可在网络正常时重取 run 48248295312 日志。
- 浏览器实机视觉核对未做（本地 18080 需登录凭据）；admin 产物字节级 fidelity 构建受本机 node 22 限制未跑，依赖 CI `admin-artifacts`（最新 run 该 job success）。
## 补充：tab 切换"还会抖"的根因（2026-12-09 15:24 用户实测）

上一版本把 480px 下限判为"设计取舍、不登记"，**该结论错误，现予修正**。实测仍抖是结构性的，分三层：

1. **480px 只是下限，不是固定高度**。`main.css:1700` 给 `.el-tabs__content` 设的 `min-height: 480px`：短 pane 被撑到 480，长 pane（700+）仍随内容向下伸展，回切时又缩回 480，落差 = 长 − 480。代码注释自述"落差从 ~400px 压到 ~150px 内"，即设计上只做缓解、从未打算消除。
2. **部分页面连下限都没吃到**。规则要求 el-tabs 位于 `.page-card > .el-card__body` 直层且不带 `status-tabs`：
   - `LineRoutesView.vue:2` 根是 `div.line-routes-page > el-card.page-card`，多包一层 ⇒ `.layout-main-scroll > .page-card` 与 `.page-fill > .page-card` 两条规则都不命中；
   - `DeviceDetailView.vue:415` 的 `detail-tabs` 位于 `div.device-ops` 的卡片序列中间，同样不在 page-card 直层。
3. **`status-tabs` 页面被 `:not(.status-tabs)` 主动排除**。但这类页面的 pane 是自闭合空 pane（`DeviceListView.vue:94`、`OrderListView.vue:28` 的状态筛选，内容在 tabs 之外），本就不产生 pane 高度差，排除它们是对的，不是抖动源。

真正会抖的是"pane 内容异构"的页面：`MerchantSplitsView`（组织树约 200px vs 商户表 700px+）、`WarehouseView`、`LineRoutesView`、`DeviceDetailView`、`FundBillView`、`DeviceRentalView`、`MerchantWithdrawView`、`OrgSitesView`、`RiskView`、`ReplenishmentView`、`VisionMappingView`。这些页面即使命中 480 下限，落差仍存在。

修复方向（待选）：
- **A 全局高度稳定器**：新增一个 Vue 指令（约 40 行），切 tab 时测量各 pane 自然高度取最大值写回 content 的 `min-height`，异构建页面加一个属性即可；零抖动、不动现有 DOM 结构与 Element Plus 的显隐逻辑。
- **B 改 page-fill + 固定高内滚**：异构建页面统一改成表格页既有的 `page-fill` 模式，各 pane 撑满同一可用高度、表格内部滚动；视觉变化明显、改动面大。
- **C 只堵结构漏**：仅修 `LineRoutesView` 包裹层与 `DeviceDetailView` 层级，让它们吃到 480 下限；治标，落差约 150px 仍在。

## 补充：`col-money` 是什么（16 处 WARN）

- **定义**：表格列的语义 class，挂在 `<el-table-column class-name="col-money">`（表体）/`label-class-name`（表头）上。`main.css:840` 给它加 `text-align:center`、`white-space:nowrap`、`overflow:hidden`、`text-overflow:ellipsis`、`font-variant-numeric: tabular-nums`（等宽数字），`main.css:915` 再补一次 `tabular-nums`。
- **作用**：金额列数字等宽 + 不换行，保证千分位、小数点逐行对齐，列宽不随内容跳动。
- **门禁口径**：`scripts/check-admin-table-align.mjs` 用 label 正则（元|金额|余额|毛利|营收|成本|单价|小计|抽成|手续费）判定，列 label 命中但未挂 `col-money` 就计入 `moneyUnpaired`。2026-12-09 15:44 起改为**默认严格**（`STRICT_MONEY=0` 才放宽），本地与 CI 口径一致。
- **16 处明细**：`LineRoutesView` 9 处（70/73/76/84/87/104/162/260/263）、`DeviceJiangyiCapturePanel:217`、`DeviceJiangyiRestockPanel:205`、`WarehouseMonthlyCloseTab:232`、`MachinePayeeBillsView:59/62`、`MerchantFeeLedgerView:67`、`SettlementBillAdjustmentsView:349`。
- **风险**：仅观感（小数位不齐、列宽跳动），无功能与数据风险。
- **已补齐（15:38）**：16 处全部补 `class-name="col-money"` + `label-class-name="col-money"`；`WarehouseMonthlyCloseTab` 的"单价"列原挂 `col-num`，该 class 在 main.css 无任何定义（无效类），一并换成 `col-money`。`check-admin-table-align` 现输出 `money-label without col-money: 0`。

## 补充：抖动修复已实施（方案 A，`v-stable-tabs`）

按用户选定的 A 方案落地：

- **新增** `clients/admin-vue/src/directives/stableTabs.ts`：挂载时一次性测量全部 pane（隐藏 pane 临时 block 化、测完恢复），取最大值写入 `.el-tabs__content` 的内联 `min-height`，首次进入即不抖；之后采用"只增不减"——切 tab 或内容尺寸变化时只读当前可见 pane 高度并记录历史最大值。上限默认 900px（`v-stable-tabs="{ max: 720 }"` 可覆盖），防止极端长表把短 pane 撑出整屏空白。
- **为什么先测后建观察器**：隐藏 pane 的 `scrollHeight` 恒为 0，必须临时改样式才能测；若在 ResizeObserver / MutationObserver 生效期间反复改样式，会形成反向回调循环。一次性测量放在观察器建立之前、之后只读不写 DOM，从结构上避免环。
- **注册**：`main.ts` 新增 `setupStableTabs(app)`；`panes < 2` 的页面不接管。
- **接入 11 个 pane 异构页**：MerchantSplitsView、WarehouseView、LineRoutesView、DeviceDetailView、FundBillView、DeviceRentalView、MerchantWithdrawView、OrgSitesView、RiskView、ReplenishmentView、VisionMappingView。`status-tabs` 的 8 个状态筛选页不接入（pane 是空 pane，本就不抖）。
- **单测**：`stableTabs.test.ts` 5 例（取最大、忽略 0/负数/NaN、全无效返回 0、上限夹紧、自定义上限）。
- **验证**：`vue-tsc` 退出码 0；`vitest` 27 文件 / 171 例全绿；`eslint` 0 error（WarehouseView 两条 `no-unused-vars` warning 为既有，与本次改动无关）；`check-admin-anti-jitter`、`check-ui-spacing-ratchet`、`check-admin-header-help`、`check-frontend-perm-codes` 均 OK；prettier 全绿。
- **未验证**：视觉上的"零抖动"需重建 `static/admin` 产物后在浏览器实测（本机 node 22 低于 admin 构建要求的 24，且后台需登录态）。产物重建与 V559 生产执行仍为待办。

## 补充：严格模式改为默认开（2026-12-09 15:44）

- **脚本**：`scripts/check-admin-table-align.mjs` 的 `STRICT_MONEY` 由 `=== '1'`（需显式开启）改为 `!== '0'`（默认严格，显式 0 才放宽）；头注释与输出标签（FAIL / WARN）同步。
- **为什么不加命令前缀**：`STRICT_MONEY=1 pnpm ...` 这种前缀在 Windows 本地（cmd/pnpm）不生效，只有 CI 的 Linux 生效，靠它对齐本地与 CI 不可行。改判据后 `package.json` 与 CI 链都无需改动，两端一致。
- **引用面核对**：`scripts/`、`.github/workflows/` 无其它地方引用 `STRICT_MONEY`；`gate-fixture-registry.json` 的 `exempt` 已登记该门禁（无夹具要求），`check-audit-gates-wiring` 仍 OK。
- **负向验证**（临时目录构造一个未挂 `col-money` 的金额列）：默认 → `FAIL` + EXIT=1；`STRICT_MONEY=0` → `WARN` + EXIT=0。
- **顺带补 `.col-num`**：该 class 在 `WarehouseMonthlyCloseTab`（上期/采购入库/调入/退货/调出共 6 列）与 `ExternalChannelImportTab`（数量 3 列）上挂了 9 处，但 `main.css` 一直没有任何定义（无效类）。现补 `white-space: nowrap` + `font-variant-numeric: tabular-nums`，对齐仍交给全表居中规则，视觉不变、列宽不跳。
- **门禁复查**：`check-admin-table-align`（默认与放宽两种模式）、`check-audit-gates-wiring`、`check-ui-spacing-ratchet`、`check-admin-anti-jitter`、`check-vue-style-src-inline`、`admin-table-gate`、`prettier` 全部 OK。