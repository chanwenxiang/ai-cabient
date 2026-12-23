---
name: ai-cabinet-dev-test
description: >-
  AI Cabinet 本仓库写代码 / 改 UI / 联调 / 验收 / 调试时的 DSH 总路由：先读活文档，
  按场景加载 Skill，再用 DSH 真实工具取证、改动与验收。Trigger when developing,
  testing, fixing bugs, verifying admin/H5/mini-program, or when the user asks
  to use skills/MCP for 测试改代码开发.
---

# AI Cabinet 开发与测试总路由（DSH）
本文件是 DSH 运行时专用覆盖层（唯一源：`.dsh-src/skills/ai-cabinet-dev-test/SKILL.md`），与 `.cursor/skills/` 的 Cursor 版同名 Skill 按运行时分别维护；修改后执行 `node scripts/sync-dsh-skills.mjs` 同步到 `.dsh/skills/`（勿直接改生成物）。

开工先读本 Skill，再按「必读 → 路由 → 工具取证 → 改 → 验证 → 收尾」执行。
**项目规则优先**：`AGENTS.md` 与仓库 `.mdc` 规则 > 本 Skill / 通用 Skill；冲突仲裁见 §6。

## 1. 必读顺序（不可跳）

1. `read docs/PROJECT_KNOWLEDGE.md`：至少 §0–§4、§7、§9；**测试前必读 §5「本地两种模式」**（A：IDEA + 仅 infra，trade `:8080`；B：全栈 Docker `.\docker-up.ps1`，trade `:18080`；**禁止 A/B 混开双 trade**）。
2. `read .workbuddy/memory/MEMORY.md` + 最新 `YYYY-MM-DD.md`（gitignored，本机可读，只当线索）；按需读 `docs/STARTUP_REFERENCE.md`、`docs/engineering/lessons-learned.md`、`docs/COMPETITOR_BENCHMARK.md`。
3. 用 `grep` / `glob` / `read` 核对当前源码与配置；历史会话用 `session_search`（`session_search_tools` 按需）检索本工作区。
4. 匹配 §3/§4 路由 → 用 `skill` 工具加载命中 Skill 正文 → 取事实 → 动手。
5. 宣称完成前走 `verification-before-completion`：**重跑相关命令并贴证据**；不采信文档的 `[x]` / 自报绿。逻辑不明先停下来问用户，禁止猜着写（`critical-judgment`）。

## 2. 四类推荐（每类选一个，优先项目内 Skill）

| 类别 | 选用 | 何时用 |
|------|------|--------|
| 安全 / 漏洞扫描 | `security-scan` → `security-best-practices` | 改鉴权、API、登录、支付、密钥；提交前 |
| 代码质量审查 | `code-review` | 大 diff（>200 行）、跨模块、PR / 提交前 |
| 浏览器真实验收 | `browser-real-testing` | admin / H5 可见改动、冒烟、回归；分层见该 Skill |
| UI 规范 / 设计 | `ui-style-guide`（项目规范优先）+ `web-design-guidelines` + `frontend-design` | 写/改页面、组件、a11y、表单、动效 |

## 3. DSH 工具与能力（按实况，不假设）

- **文件 / 执行**：`read`、`write`、`edit`、`apply_patch`、`glob`、`grep`、`pwsh`（Windows PowerShell；勿用 bash 语法）。长驻进程（vite / compose / `dev:mp-weixin` watcher）放后台或持久终端，回读输出。脚本用 `node` 直调（如 `node scripts/build-admin.mjs`），避免 Windows 下 `pnpm` script-shell 假绿 / 失败。
- **浏览器**：Playwright MCP（`mcp__playwright__*`，配置完成后为 admin/H5 首选；必要时先 `mcp__playwright__load_tools`，以当前会话工具列表为准）→ Playwright CLI / 仓库 `scripts/` → `ego-browser` Skill → `cua_run_code`（先加载 `computer-use`）。**mp-weixin 不用浏览器替代**：微信开发者工具 + `miniprogram-automator`。
- **文档**：Context7 MCP（`mcp__context7__*`，配置完成后优先；先 `resolve-library-id` 再 `query-docs`，必要时 `mcp__context7__load_tools`）→ 不可用时 `web_fetch` / `web_search` + 锁定版本源码。本仓 `docs/`、`.workbuddy/memory/`；外部资料 `web_fetch` / `web_search`（引用 URL）。
- **搜索 / 隔离**：`session_search`（工作区历史会话）；worktree 工具（Change requests & worktrees 插件，若当前会话提供 `worktree_*` 或同类工具）用于隔离并行任务，没有就避开他人写区。
- **新技能**（以 `.dsh/skills` 实装与加载为准）：`money-state-change-discipline`（资金 / 状态机改动）、`gate-authoring`（新增门禁 / 夹具）、`flyway-migration`（Flyway 迁移）。
- **不可用 / 勿假设**：没有 IDE 内置浏览器；没有媒体理解类 MCP；**无 Sentry 类线上错误追踪 MCP**；旧文档中已下线的工具不要调用。线上排障走服务日志、health、`docs/TROUBLESHOOTING_GUIDE.md`。

## 4. 场景 → Skill → 工具

| 场景 | Skill | 工具 / 入口 |
|------|-------|------------|
| 开工路由 | **本 Skill** + `project-knowledge` | `read docs/PROJECT_KNOWLEDGE.md`、`.workbuddy/memory/` |
| 套用已解决问题 | `solved-problems-playbook` | `read` |
| 修完封装记录 | `encapsulate-solved-problem` | `read` / `edit` 活文档、lessons、门禁 |
| **git push 前** | `pre-push-ci-preflight` | `node scripts/pre-push-ci-preflight.mjs`（`--quick` / `--full`） |
| 安全扫描 / SQLi / XSS | `security-scan` → `security-best-practices` | `read` / `grep` + `pwsh` |
| 提交 / PR 前审查 | `code-review` | `git diff` + `read` / `grep`；CI 用 `gh`（可用时） |
| 运营后台 UI 验收 | `browser-real-testing` | Playwright MCP（`mcp__playwright__*`）→ Playwright CLI / `scripts/` |
| 消费者 / 商户 H5 验收 | `browser-real-testing` | Playwright MCP → CLI；**H5 通过 ≠ mp-weixin 通过** |
| 小程序 UI / 冒烟 | `ui-style-guide` → `ui-implementation`；二审 `zhipu-ui-acceptance` | 微信开发者工具 + `miniprogram-automator`；核对 dist mtime |
| UI 规范 / a11y | `ui-style-guide` + `web-design-guidelines` | `read` + `node scripts/check-*.mjs`（如 `check-ui-barehex-ratchet`、`check-admin-anti-jitter`） |
| 视觉方向 | `frontend-design` | `read` |
| 全栈联调 | `fullstack-web-development` | Context7 MCP + Playwright + 持久终端 |
| Bug / 异常 | `systematic-debugging` | `grep` / `read` / `pwsh`、`session_search`、服务日志 |
| 可测改动 | `test-driven-development` | Vitest（`pnpm --filter @aicabinet/admin-vue test`）；Maven `mvn -pl services/trade-service -am test -Dtest=<Test>`（不带 `-am` 易用旧 JAR 假红） |
| 宣称完成前 | `verification-before-completion` | 重跑验收命令 + 证据 |
| 后端 API | `api-backend-development` | Context7 MCP + `pwsh` |
| 库 / 框架 API | — | Context7 MCP（`mcp__context7__*`）；不可用则 `web_fetch` / `web_search` |
| 资金 / 状态机改动 | `money-state-change-discipline`（若已加载） | 先读该 Skill；同族入口横向 `grep` + 二轮反假绿 |
| 新增门禁 / 夹具 | `gate-authoring`（若已加载） | `scripts/check-*.mjs` 与 `*.test.mjs` 同批接入 `package.json`、`run-audit-gates`、CI、preflight |
| Flyway 迁移 | `flyway-migration`（若已加载） | 迁移脚本 + `node scripts/flyway-drift-check.mjs` 等门禁 |
| 录屏 / 页面切换动效 | `read-video` | 抽帧后 `read` 图片（无媒体理解 MCP） |
| 外部资料 | — | `web_fetch` / `web_search`（引用 URL） |
| 生产报错 | 无 Sentry 类 MCP | 服务日志 / health / `docs/TROUBLESHOOTING_GUIDE.md` |
| 并行任务隔离 | — | worktree 工具（若可用）；写入前对齐范围 |

## 5. 本仓库验收入口（先选模式，再起服务）

| 面 | URL / 命令 / 说明 |
|----|------------------|
| 模式选择 | A：`docker compose -p ai-cabinet -f infra/docker-compose.yml up -d` + IDEA（trade/device）→ trade `:8080`；B：`.\docker-up.ps1` → trade `:18080`；**二选一** |
| 运营后台 | `http://localhost/admin/index.html`（Gateway `:80`）；仅 IDEA trade 时 `http://localhost:8080/admin/index.html`；admin dev：`http://127.0.0.1:3000/admin/`（`pnpm --filter @aicabinet/admin-vue dev`，vite 端口 3000） |
| Admin 构建 | 根目录 `node scripts/build-admin.mjs`（type-check + vite build + 运行时配置 → `services/trade-service/src/main/resources/static/admin`）；也可 `pnpm build:admin`，以 node 直调为准；验证 Gateway / 端口上的构建产物前先 build（dev `:3000` 热更可直接刷新） |
| Gateway | `http://localhost`（`/admin/index.html`、`/api/...`）；health 以实际服务为准 |
| 消费者 H5 | `pnpm --filter @aicabinet/consumer-mp dev:h5` → `http://127.0.0.1:3002` |
| 商户 H5 | `pnpm --filter @aicabinet/merchant-mp dev:h5` → `http://127.0.0.1:3001` |
| 微信小程序 | 开发者工具导入 `clients/consumer-mp/dist/dev/mp-weixin`、`clients/merchant-mp/dist/dev/mp-weixin`（watcher 独占；`dev:mp-weixin` 时才是新鲜产物，**确认 dist mtime**）；一次性 / 发布构建看 `clients/<mp>/dist/build/mp-weixin`（`pnpm --filter @aicabinet/<mp> build:mp-weixin`） |
| 浏览器脚本 | `node scripts/ui-screenshot-runner.mjs --surface=admin`、`--surface=consumer-mp`、`--surface=merchant-mp`（`ADMIN_APP` 默认 `http://127.0.0.1:3100/admin`，按实际地址覆盖）；`node scripts/smoke-admin-a11y.mjs`、`node scripts/smoke-admin-list-race.mjs`（admin，API mock，可无后端） |
| 账号 / 验证码 | 仅引用 `docs/STARTUP_REFERENCE.md`；不把口令、验证码、token、密钥写入 Skill / 报告 / 截图说明 |
| 预检 | `node scripts/pre-push-ci-preflight.mjs`（默认档；`--quick` 仅 md 小改，`--full` 含 admin 产物 / OpenAPI 校验；不替代 e2e-h5 与全量 `mvn verify`） |

## 6. 仲裁（项目规则优先）

- `AGENTS.md` + 仓库 `.mdc` 规则 > 本 Skill / 通用 Skill；本 Skill 与项目规则冲突时，按项目规则。
- 项目规则互相冲突（如旧「仅内置浏览器」约定 vs 现行 Playwright 优先）：以**较新、可验证、与当前工具能力一致**的规则为准（`playwright-ui-testing`、`dev-test-toolchain` 与 `browser-real-testing`）；仍不明确时先问用户（`critical-judgment`）。
- 用户当场指令与安全 / 资金 / 门禁铁律冲突：先谏言；用户知情确认后执行并留痕。
- 旧版工具链说明只作历史线索，不再作为调用依据；以当前会话真实工具列表为准。

## 7. 禁止

- 未读 `PROJECT_KNOWLEDGE.md` / 命中 Skill 就大段实现或宣称通过。
- 只用 curl / API / 日志 / 代码推理冒充 UI 验收；Playwright 可用时跳过真实浏览器；把 H5 通过当 mp-weixin 通过；不确认 dist 新鲜就宣称小程序生效。
- 调用不存在的工具（IDE 内置浏览器、媒体理解 MCP、Sentry 类线上错误 MCP 等）；或把旧规则里的已下线工具当现役能力。
- 不重跑验证就宣称完成；采信文档 `[x]` / 自报绿；隐瞒未测路径。
- 提交密钥 / 真实口令 / token；未确认归属就改他人文件；`git push` 前不跑 preflight。
