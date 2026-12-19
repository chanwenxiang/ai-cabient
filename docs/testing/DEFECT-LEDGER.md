# 缺陷 / 优化总表（DEFECT LEDGER）· 定案版

> 环境：本地 docker(dev/mock, HEAD 084ed1bb / Flyway V582)。日期 2026-12-19。工具：ego-lite(后台)、miniprogram-automator(商户端)、ddddocr/redis-captcha(登录)、vite build(编译门禁)。
> 归属：**[UI]=布局/样式/文案，已由 QwenWork 改 admin-vue 并复验**；**[LOGIC]=业务/资金/状态机，仅清单，需研发确认**。
> 证据目录：`output/testing/`（ego-admin / local-run / u1-verify / u2-verify / u2-sweep / u3-sweep / flows-invariants / contract / harness）。

## A. 已修复并复验（已提交，dev 分支 3 个 commit）
| ID | 现象 | 修复 | 复验 | commit |
|---|---|---|---|---|
| **U1** | 弹窗内容超视口、底部“保存/确定”被截断（10+ 处） | `main.css`: `.el-dialog{max-height:80vh;flex列}` + `.el-dialog__body{flex:1;overflow-y:auto;min-height:0}` | dev:3000+ego「新建商品」`footerVisible=true` | `4c13e5b2` |
| **U2** | 宽表横向滚动遮挡“操作/关键列” | ConsistencyView 末列 + LineManager/MerchantSplits/WarehouseMonthly 操作列 `fixed="right"` | dev:3000+ego 扫 9 页 `fixedRight≥1`；consistency/risk 有横滚仍钉住 | `3eb54707` |
| **U3** | 长文本/ID 列截断无 Tooltip（普遍） | 52+ 视图 `class-name="col-text"` 列批量 `show-overflow-tooltip` | `vite build ✓`；orders/disputes 由 0→正常渲染 + tooltip | `0e8082a2` |
- 过程中我引入并修复了一个**自闭合标签回归**（正则把 `.../>` 改坏），已 repair 复原并通过 vite build 门禁；教训：**批量模板改写必须过 `vite build`**（vue-tsc 会漏）。

## B. 复核后判定为“非缺陷 / 误判排除”
| 条目 | 初判 | 复核结论 | 依据 |
|---|---|---|---|
| 资金:退款>实付 | 疑似 P0 | **误判**：比错列（应比 `paid_amount_cents` 非净额 `total_amount_cents`）；正确口径全库命中 0 | `flows-invariants REPORT §三` |
| 资金:PAID 带退款额 | 疑似状态不一致 | **设计常态** | `DataConsistencyService.java:1201` |
| 组织树非真树形(merchants/org-sites) | 疑似布局缺陷 | **误判**：本就是 `<el-tree>`，仅根节点少/未展开像列表 | `MerchantSplitsView.vue:49` |
| F1-07 识别→结算 DISPUTED | 疑似 bug | **本地模拟设备无真实识别**，属预期；非缺陷 | flows 报告 |
> 说明：AI 视觉对“多图批处理/黑盒数值/树形”易过度判定，故本轮所有疑似项都回到**代码/DB/语义**核实后才定性。

## C. 需逐项确认（非纯样式，不擅改）[LOGIC/产品]
- 统计卡与筛选信息重复(devices)、0值卡缺“较环比”维度(finance/dashboard) → 需产品定口径。
- 批量/危险按钮未选择应置灰、加载无遮罩/骨架(devices/invoices/争议/补货) → 交互增强，逐页确认。
- 敏感信息脱敏(phone_verify 手机号)、废弃页导航隐藏(vision_mappings) → 产品确认。
- a11y 图标 aria-label / 对比度(U8) → 可分批做，建议纳入 `check:mp-a11y`/新 a11y 门禁。

## D. 接口契约 / 负向（本地）
- 9/9 通过：未授权401 / 非法ID404 / 分页越界不500 / 注入式搜索安全 / 缺参400 / 统一错误信封 / 幂等未500。
- 建议扩：`/v3/api-docs` 端点全量契约表 + 每端点鉴权/分页/错误码，纳入 nightly。

## E. 尚未开始的测试面（诚实）
- 后台：主线A/C（负向/并发/超卖/券互斥/非法状态迁移）、L2 接口全量契约、非功能。
- 小程序：仅商户端 2 模块 PoC；消费端、支付宝端、多页面深测未做（支付宝需 Midscene+Android）。
- 四端联调：未系统化。
- **产物同步**：U1–U3 改了 dev 源码，容器内 `http://localhost/admin/` 需重建 `static/admin` + trade 镜像后才生效（未做）。

## F. 环境改动记录（需你决定去留/清理）
- git：dev 分支新增 3 个本地 commit（**未 push**）。
- `infra/docker-compose.local-internal.yml`：本地 override（**勿提交**，测试用）。
- 本地库：超管 `13900000001` / 商户 `13800138001` 密码重置为 `LocalTest@2026`、`totp_enabled=false`。
- `token.json`（短期 JWT）残留于 `output/testing/admin-login-2026-12-18/`。
- 本地 docker 栈在跑；DevTools 自动化端口 9422 开。

## G. 下一步（按优先级）
1. 需要时 `pnpm --filter @aicabinet/admin-vue build` 重建 `static/admin` + 重建 trade 镜像 → 让线上化产物包含 U1–U3（并纳入常规 CI）。
2. C 段逐项与产品确认后修复；D 段接 nightly 契约回归。
3. 阶段2：商户端+消费端微信 automator 全量；支付宝端评估 Midscene+Android。
4. 阶段3：四端联调回归集（API==DB==UI 三点 + before/after 基线）。
