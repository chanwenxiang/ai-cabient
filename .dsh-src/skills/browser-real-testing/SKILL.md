---
name: browser-real-testing
description: >-
  AI Cabinet 三端 UI 真实验收：admin / H5 用 Playwright MCP（或 Playwright CLI）
  驱动真实浏览器，mp-weixin 用微信开发者工具 + miniprogram-automator；要求
  console / network / 截图三类证据。Use when testing UI, acceptance, smoke tests,
  visual checks, page behavior, or when asked to open/verify a local or remote web
  app in the browser.
---

# 真实浏览器验收（DSH）
本文件是 DSH 运行时专用覆盖层（唯一源：`.dsh-src/skills/browser-real-testing/SKILL.md`），与 `.cursor/skills/` 的 Cursor 版同名 Skill 按运行时分别维护；修改后执行 `node scripts/sync-dsh-skills.mjs` 同步到 `.dsh/skills/`（勿直接改生成物）。

**铁律**：UI 结论只能来自真实运行面——admin / H5 的真实浏览器，mp-weixin 的微信开发者工具模拟器（`miniprogram-automator`）。curl / API / 日志 / 代码推理只能辅助，**不得单独作为 UI 通过证据**；纯后端无 UI 除外（health / curl 即可）。

## 1. 先分面，再选工具

| 面 | 首选 | 降级 / 备选 | 证据要求 | 不能被谁替代 |
|----|------|------------|---------|-------------|
| 运营后台 admin | Playwright MCP（`mcp__playwright__*`） | Playwright CLI → 仓库 scripts → `ego-browser` → `cua_run_code` | console + network + 截图 + 实际 DOM / 文本 | curl / 日志 |
| 消费者 H5（`:3002`）/ 商户 H5（`:3001`） | Playwright MCP | 同上 | 同上 | 不能替代小程序验收 |
| 微信小程序 mp-weixin（consumer / merchant） | 微信开发者工具 + `miniprogram-automator` | `node scripts/ui-screenshot-runner.mjs --surface=consumer-mp` / `--surface=merchant-mp`（automator 分支）→ 开发者工具手动复核 | 模拟器截图 + automator 读到的文本 / 页面状态 + 控制台 | **H5 / 浏览器结果 ≠ 小程序结果** |

**降级顺序（浏览器面）**：
1. **Playwright MCP**：当前会话暴露 `mcp__playwright__*` 时首选；必要时先 `mcp__playwright__load_tools` 加载（如 `browser_navigate`、`browser_snapshot`、`browser_click`、`browser_take_screenshot`、`browser_console_messages`、`browser_network_requests`，以实际加载为准）。
2. **Playwright CLI / 仓库脚本**：`node_modules/.bin/playwright`（仓库已装 `playwright` 1.55）；或 `node` 脚本 `import { chromium } from 'playwright'`；或现成脚本（见 §4）。
3. **`ego-browser` Skill**（先加载该 Skill；Chromium，适合需要用户登录态/交互的场景）。
4. **`cua_run_code`**（Computer Use；调用前先加载 `computer-use` Skill）。

- 没有 IDE 内置浏览器；不要等待、调用或编造不存在的浏览器工具。
- 降级时在报告写明「用了哪层、为何降级」；不要用未实际打开的页面描述「正常」。

## 2. 可验证入口（先确认服务在跑）

- **模式二选一**（`docs/PROJECT_KNOWLEDGE.md` §5）：A = IDEA + 仅 infra（`docker compose -p ai-cabinet -f infra/docker-compose.yml up -d`），trade `:8080`；B = 全栈 Docker `.\docker-up.ps1`，trade `:18080`。**禁止 A/B 混开双 trade**。
- admin：`http://localhost/admin/index.html`（Gateway）；仅 IDEA trade：`http://localhost:8080/admin/index.html`；本地 vite dev：`http://127.0.0.1:3000/admin/`（`pnpm --filter @aicabinet/admin-vue dev`）。
- admin 构建产物：`node scripts/build-admin.mjs` → `services/trade-service/src/main/resources/static/admin`。**验证 Gateway / 端口上的构建产物时先 build；验证 :3000 dev 时直接刷新**——报告写明验的是哪个入口，别把 dev 结果当构建产物结果。
- H5：消费者 `http://127.0.0.1:3002`、商户 `http://127.0.0.1:3001`（`pnpm --filter @aicabinet/consumer-mp dev:h5` / `@aicabinet/merchant-mp dev:h5`）。
- 小程序：`clients/consumer-mp/dist/dev/mp-weixin`、`clients/merchant-mp/dist/dev/mp-weixin`（watcher 独占；改 `src/` 后确认 **dist mtime 新鲜**）；一次性 / 发布构建看 `clients/<mp>/dist/build/mp-weixin`（`pnpm --filter @aicabinet/<mp> build:mp-weixin`）。
- 小程序自动化前置：微信开发者工具导入对应 `dist/dev/mp-weixin` 并开启服务端口；开发者工具 CLI（`cli.bat auto --project <dist/dev/mp-weixin> --auto-port 942x`，路径按本机安装）起 automator 端点；`ui-screenshot-runner` 连 `ws://127.0.0.1:9421`（consumer）/ `9420`（merchant）。
- 账号 / 验证码 / 授权：**只引用 `docs/STARTUP_REFERENCE.md`**；不在 Skill / 报告 / 截图文件名里复制口令、验证码、token、密钥；不登录生产或真实用户账号。需要扫码 / 人工验证码 / 权限时交还用户。

## 3. 验收流程（每个面）

1. **明确目标**：页面 / 流程 / 预期；读相关 `docs/uat/*.md` 或 `docs/uat/OVERVIEW_FULL_BROWSER_UAT.md` 取判据。
2. **到达检查**：打开目标 URL，确认非白屏 / 非异常跳转。若 dev server 出现 `504 Outdated Optimize Dep` / 动态 import 失败，先重启 vite（或 `--force`），记为环境问题而非页面缺陷。
3. **登录**：按 `docs/STARTUP_REFERENCE.md` 取测试账号与验证码；验证码由脚本读 Redis 或用户接管，不编造「已登录」。
4. **走用户路径**：navigate → snapshot（结构）→ click / fill / type → 重新 snapshot / screenshot；每次有意义的状态变化后重新取证（等骨架屏消失，不把加载态当结果）。
5. **采证（三类必须齐全）**：
   - **console**：`error` / `pageerror` / 关键 warn；出现 error 不得宣称通过，先判断是否环境噪音并在报告写明。
   - **network**：关键业务请求的 URL、方法、状态码、失败响应；不能只看页面「像正常」。
   - **screenshot**：关键节点 ≥1 张；配对 DOM / 文本断言（实际 vs 预期）。
   - 存档到 `.tmp/`（gitignored；`ui-screenshot-runner` 基线在 `.tmp/ui-baseline/`），把路径写进报告；不要提交截图 / 日志到仓库。
6. **对照预期**：通过 / 失败 / 阻断；未覆盖路径与残余风险照实写。
7. **有头优先**：用户要看过程时用 headed；headless 须在报告注明。不得用 headless / 脚本结果冒充用户可见界面的验收。

## 4. 仓库现成脚本（真实存在，按需用）

| 命令 | 用途 | 备注 |
|------|------|------|
| `node scripts/ui-screenshot-runner.mjs --surface=admin` | admin 各页截图 + console error 检查 + 与基线像素对比 | 需 admin dev server；`ADMIN_APP` 默认 `http://127.0.0.1:3100/admin`，按实际覆盖（PowerShell：`$env:ADMIN_APP='http://127.0.0.1:3000/admin'`）；`--theme=dark`、`--mode=check`、`--promote`（人工确认改动后再更新基线） |
| `node scripts/ui-screenshot-runner.mjs --surface=consumer-mp` / `--surface=merchant-mp` | 小程序模拟器截图 + 骨架屏 / 空屏判定 + 基线对比 | 需微信开发者工具 `cli.bat auto --auto-port 9420/9421`；**不覆盖 network**，需另补证 |
| `node scripts/smoke-admin-a11y.mjs` | admin a11y 冒烟（Playwright + API mock，无需后端；可自动起 vite） | 检查跳过链接、锚点、深浅色对比、登录表单、KPI、多业务页；`ADMIN_BASE` 可覆盖 |
| `node scripts/smoke-admin-list-race.mjs` | 订单列表翻页竞态冒烟（Playwright + API mock，可自动起 vite） | `HEADED=1` 有头 |
| `node scripts/pre-push-ci-preflight.mjs` | 推送前预检（不含 e2e-h5 与全量 `mvn verify`） | **不替代**真实浏览器验收 |

## 5. 停止条件（不要硬撑）

- 同一动作约 4 次失败且无新证据 → 停，保留最近截图 / console / network，写清阻塞点。
- 需要登录密码 / 扫码 / 图形验证码 / 人工权限 / 真实支付确认 → 交还用户，不绕过、不用生产凭证。
- 服务未起 / 依赖 504 / 数据缺失 → 先修环境，或如实记 SKIP / 阻断，不冒充通过。
- 页面有 console error、关键请求 4xx/5xx、白屏、骨架屏不消失 → **不宣称通过**。

## 6. 报告格式（缺证据 = 未验收）

```markdown
## UI 验收：<页面 / 流程>
- 面 / 环境：admin | consumer H5 | merchant H5 | consumer-mp | merchant-mp；模式 A/B；入口 URL；账号引用（不写口令）
- 工具层：Playwright MCP / Playwright CLI / 仓库 scripts / ego-browser / cua_run_code / 微信开发者工具 + automator（是否降级及原因；headed/headless）
- 步骤：打开 → 登录 → 操作 → 状态变化（关键步骤与结果）
- 证据：console（error / warn 摘要）、network（关键请求 + 状态码）、截图路径（`.tmp/...`）、DOM / 文本断言
- 实际 vs 预期：通过 / 失败项；未覆盖路径与残余风险；阻断项（验证码 / 数据 / 环境）
```

## 7. 禁止

- 只用 curl / API / 日志 / 代码推理声称 UI 通过；未真实打开、操作页面却描述「页面正常」。
- Playwright 可用时故意跳过浏览器；用 H5 / 浏览器结果冒充 mp-weixin 通过；不核对 dist 新鲜度就宣称小程序已生效。
- 未记录 console / network / 截图就下结论；隐瞒 console error 或失败请求。
- 在报告 / Skill / 截图说明中写入真实口令、验证码、token、密钥；用生产账号或真实支付做验收。
- 调用已下线 / 不存在的浏览器工具；把旧「仅内置浏览器」约定当现役规则（现行规则：Playwright 优先，见 `playwright-ui-testing` / `dev-test-toolchain`）。
- 用第三方浏览器 harness 替代 Playwright（除非用户当场指定；`ego-browser` / `cua_run_code` 仅作降级）。
