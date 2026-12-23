# AI Cabinet · AI 工具链（插件 / MCP / Skill）审查与推荐

> 日期：2026-12-23 ｜ 审查基线：`dev` HEAD `03e22961` + 并发未提交改动 ｜ 运行环境：DSH 0.3.0-rc.4（desktop profile，Web GUI `http://127.0.0.1:13020`）
>
> 方式：只读。三个并行子审查分别核对「日常工作流 / MCP / Skills」，主审做 DSH 运行时探测（`cordis_inspect`、`plugin_manager`）、`gh` / `docker` / `psql` 实测并复核关键证据。**本轮没有改任何代码、配置、依赖或插件状态，也没有安装或启动任何服务。**
>
> 口径说明：`.workbuddy/memory/2026-12-23.md` 同时记录了另一个易购 / dvm 项目的服务器换配；本文只取 AI Cabinet 相关内容，未把「生产换配」纳入本项目推荐。
>
> **执行更新（2026-12-23 晚）**：用户确认后已按本报告落地第一批（`.dsh/skills` 接入、Playwright / Postgres 只读 MCP、持久终端 / 会话搜索 / worktree 插件、3 个新 skill、关键 skill DSH 改写）。**初版 §3.2 的 `customSkillDirs` 方案经实测不生效**（desktop profile 由 preset 自有 `skill-filesystem`），实际采用项目 `.dsh/skills`；实测结果、偏差与遗留项见文末 **§9 实施记录**。

## 0. 结论先看

今天 DSH 里最能提效的不是继续加工具，而是把已有资产接进来：

| 顺序 | 动作 | 为什么现在做 | 成本 |
|---|---|---|---|
| 1 | **把仓库 21 个 skill 接进 DSH**（先用 profile 指向 `.cursor/skills` 验证，再把项目专属 skill 落到 `.dsh/skills`） | DSH 当前只加载了全局 845 个 skill，**仓库自己的 21 个一个都没加载**；`.cursor/rules/*.mdc` 也不会自动注入（只读 `AGENTS.md` / `CLAUDE.md`）。`ai-cabinet-dev-test`、`pre-push-ci-preflight`、`money-state-change-discipline` 等目前对 DSH 形同隐藏 | 5–30 分钟 |
| 2 | **接 MCP：Playwright + Postgres 只读 + Context7** | DSH 当前 **0 个 MCP**；Cursor 里已配 12 个。项目高频的「浏览器验收 / DB 取证 / 版本化 API 文档」三类刚需 | Playwright、Context7 已装可复用；Postgres 需建只读角色 |
| 3 | **启 DSH 插件：持久终端 → 会话搜索 → Change requests & worktrees** | 日常要跑长驻 dev watcher / compose / 全量测试；多会话、多 worktree、慢 CI（近期 push run 约 27–34 分钟）需要隔离与 CI 可见性 | 点启用 / 重启 |
| 4 | **补 3 个高价值 skill**：`money-state-change-discipline`、`gate-authoring`、`flyway-migration` | 这 3 类规则目前只有 `.mdc` / `AGENTS.md`，没有 skill 承载；而 270 个 `check:*`、583 个迁移仍在快速增长 | 每个 1–2 小时 |

**不建议现在上**：Sentry MCP（全仓未接入 SDK / DSN）、Apifox MCP（OAS 同步 + smoke 脚本已覆盖，且 `.idea` 里有明文 token 待治理）、sequential-thinking / memory / fetch（与 DSH 自带能力重复）、Docker / Chrome DevTools MCP（CLI / Playwright 已覆盖）、Ralph loops（资金类代码不宜无人值守反复改）。

**顺手清理**：`dsh-pet@0.3.8` 处于 enabled 但报 `incompatible-version`（要求 0.2.x，当前 0.3.0-rc.4），建议禁用 / 卸载；desktop profile 的 `cordis.patch.yml` 里 `im-qqbot.appSecret` 为明文，建议迁移到凭据（`${credential:...}`）与设置页。

---

## 1. 项目画像：为什么是这些推荐

决定工具选型的不是技术栈本身，而是这个仓库的工作方式：

- **钱 + 状态 + 库存是核心风险面**：会话状态机、结算 / 分账、退款、钱包、冻结、库存三层账；每次改动都要横向找同族入口、跑二轮反假绿。依据：`docs/PROJECT_KNOWLEDGE.md:74-95`、`.cursor/rules/money-state-change-discipline.mdc`。
- **门禁极重且持续增长**：`package.json` 有 306 个 scripts、270 个 `check:*`；`scripts/` 下 240 个 `check-*.mjs` 实现（另有大量 `.test.mjs` 自测）；12 月新增 48 个迁移、51 个 check 脚本（`docs/PROJECT_KNOWLEDGE.md:33-49`、`scripts/run-audit-gates.mjs:4-12`）。
- **迁移密集**：Flyway 源迁移 583 个，最新 `V593`；`V*__*.sql` 的编号、头注释、不可变性、幂等 / 回填都有门禁。
- **四端 + 产物链**：admin-vue / consumer-mp / merchant-mp / 后端；改 admin 后要重建 `static/admin`（近 300 个 commit 里 17 次「重建 static/admin」）；改 API 要重建容器后 `OPENAPI_IGNORE_CACHE=1 pnpm gen:api-types`（`scripts/pre-push-ci-preflight.mjs:184-244`）。
- **双小程序验收以 mp-weixin 为唯一权威**：`docs/PROJECT_KNOWLEDGE.md:85`；Playwright 只覆盖 admin / H5，小程序仍需微信开发者工具 + `miniprogram-automator`（`scripts/ui-screenshot-runner.mjs:1-16`）。
- **慢 CI + 多会话并发**：`gh run list` 实测近期 CI push run 约 27–34 分钟；工作区审查时已有百余项未提交改动；`.worktrees/` 下 47 个残留目录、`git worktree list` 多个注册 worktree。本地 preflight **不覆盖** e2e-h5 / mvn verify / 真 Docker IT（`scripts/pre-push-ci-preflight.mjs:102,299-300`）。
- **人在回路的审查 / 修复循环占大头**：近 300 commit 中 fix 66 / chore 58 / docs 29 / test 23 / feat 12；12-22 → 12-23 四端审查从 69 条到新增 17 条、逐条复核。子审查曾遇 403 / 超时，说明需要「有界子代理 + 统一台账 + 可回查的历史会话」。

**高频工作流与最合适形态（摘要）**

| 工作流 | 当前痛点 | 最合适形态 |
|---|---|---|
| 四端审查 / 复核 | 子审查易超时 / 额度失败；结论散落在多份报告与 `.dumate/review/` | 已有 `code-review` 等 skill + 会话搜索；可选新 skill `four-end-review` |
| 新增门禁 / 负向验证 | 270 个 `check:*`；要同时改 package/聚合链/CI/preflight，Windows 上易假红 / 假绿 | **新 skill `gate-authoring`** + 持久终端跑长链 |
| 资金 / 状态 / 库存改动 | 六纪律靠 `.mdc`，DSH 不自动注入；全量 trade 测试 4500+ 例 | **新 skill `money-state-change-discipline`** + 持久终端 |
| Flyway 迁移 | 编号 / 头注释 / 不可变 / repair；一次一天 V589–V593 | **新 skill `flyway-migration`** + Postgres 只读 MCP |
| admin 重建 / OpenAPI 重生成 | 容器重建、缓存、产物比对、干净检出 | 持久终端 + 已有 `pre-push-ci-preflight` skill（后续可拆 `admin-release`） |
| 小程序 UI / 文案 | mp-weixin 权威；需要开发者工具 | 维持真机 / devtools + `ui-style-guide`；不要指望 Playwright 全覆盖 |
| CI 失败定位 | 5 个 job、30 分钟级、preflight 覆盖不到 e2e / IT | Change requests & worktrees 跟 checks + `gh` CLI；GitHub MCP 可选 |
| DB 取证 / 数据核对 | `docker exec psql`、`BEGIN…ROLLBACK`、落 `.tmp/` | **Postgres 只读 MCP**（dev / 测试库） |
| 浏览器验收 | 规则要求 Playwright 优先，但 DSH 当前没有 MCP / 浏览器 skill | **Playwright MCP** + 已有 `browser-real-testing` skill |

---

## 2. 现状盘点（2026-12-23 实测）

| 维度 | 现状 |
|---|---|
| DSH 版本 / profile | 0.3.0-rc.4；当前 `DSH_PROFILE=desktop`；Web GUI `127.0.0.1:13020` |
| DSH MCP | **0 个**。`mcp-manager` 行存在，`servers` 为空；当前工具列表没有 `mcp__*`；`~/.dsh/profiles/{desktop,web}/cordis.patch.yml` 均无 MCP 条目 |
| DSH Skills | 本会话 catalog **845 条**（描述合计约 31.6 万字符）；来自用户级 `~/.agents/skills`（847 目录 / 838 个 SKILL.md；其中 9 个常用通用目录为空：systematic-debugging、TDD、verification-before-completion、brainstorming、frontend-design、api-backend-development、fullstack-web-development、ui-implementation、browser-real-testing） |
| 仓库自己的 Skills | **21 个**（项目专属 12 + 通用 9）；**一个都没进 DSH catalog** |
| 仓库规则 | **21 条 `.cursor/rules/*.mdc`**；DSH 只自动读 `AGENTS.md` / `CLAUDE.md`，`.mdc` **不会自动注入**（`alwaysApply` 在 DSH 无效） |
| DSH 官方可选插件 | 全部 `enabled:false`（持久终端、会话搜索、forge/worktrees、timeline、auto-resume、Connectors 等都在，可随时启） |
| 第三方 profile 插件 | `@tencent-connect/dsh-qqbot` 启用；`dsh-pet@0.3.8` 启用但 **incompatible-version**；`dsh-dafeiyu-pet` 禁用 |
| Cursor 基线 | `~/.cursor/mcp.json` 有 **12 个** MCP：apifox、playwright、context7、github、sentry、Sanity、openclaw、sequential-thinking、fetch、memory、media-context、sonarqube |
| 本机可复用 | Node 24.18 / pnpm 9.15.9 / Docker 29.3.1 / gh 2.96.0（已登录，repo scope）/ glab 未装（不需要）；Chromium 已装；PG16 healthy @ 127.0.0.1:15433（dev 库 190 张 public 表、`flyway_schema_history` 578 行） |
| 其它事实 | 仓库 remote：`github.com:chanwenxiang/ai-cabient.git`；PR 有合并记录；SonarQube 文档已给 MCP 配法但本机 SQ 未启动；Apifox 项目 8780097 在用；全仓未发现 Sentry SDK 接入 |

---

## 3. 推荐一（P0）：把 Skills 接进来，再补 3 个新 skill

### 3.1 为什么仓库 skill 没被 DSH 加载

`@deepseek-ai/dsh-skill-filesystem` 只扫描这些根（`lib/index.js:106-112,488-516`）：

1. 项目 `<repo>/.dsh/skills`（rank 100）
2. 项目 `<repo>/.agents/skills`（rank 200）
3. `customSkillDirs`（配置项，rank 300）
4. `~/.dsh/skills`（rank 400）
5. `~/.agents/skills`（rank 500）
6. bundled（rank 600）

**没有 `.cursor/skills`**，所以仓库 21 个 skill 全部落空；这不是 profile 没启用 `skill-filesystem`。同名的低 rank 覆盖高 rank（项目版可覆盖全局版）。

### 3.2 接入方案（⚠️ A 已实测不生效；采用 B 项目级 `.dsh/skills`）

> **实测更正（2026-12-23）**：`dsh-web-app` 已把 host 级 `skill-filesystem` 行禁用，改由 `standard` preset 内嵌的 `skill-filesystem` 负责本地发现；因此对 host 行写 `customSkillDirs`（即下面的 A 方案）**不会影响当前会话**（已试，`skill` 查不到仓库 skill）。实际采用 **B**：把 skill 放进项目 `.dsh/skills/` 后，新会话 `available_skills` 立刻出现项目 skill（已实测，含 21 个原有 + 3 个新增）。A 段保留仅作诊断记录。

**A. 原方案（不生效，勿用）** — 在 `C:\Users\cwx\.dsh\profiles\desktop\cordis.patch.yml` 追加（保留原内容）：

```yaml
- id: skill-filesystem
  name: "@deepseek-ai/dsh-skill-filesystem"
  config:
    customSkillDirs: ["D:/ai-generated code/ai-cabinet/.cursor/skills"]
```

- 该行 config 是整行替换，原有默认值仍在；路径用绝对路径。
- 副作用：全 profile 可见（仅本项目 task 会触发）；仓库版 `web-design-guidelines` 会覆盖全局版（43 行 vs 39 行）。
- 验证：重启 DSH / 新开会话，`available_skills` 应出现 `ai-cabinet-dev-test`、`pre-push-ci-preflight` 等。

**B. 长期（项目级、随仓库生效，推荐）** — 新建 `D:\ai-generated code\ai-cabinet\.dsh\skills\<name>\SKILL.md`：

- `.dsh` 未被 `.gitignore` 忽略，可随仓库提交；`.agents/` 在 `.gitignore:107`，只能作为本机方案（也可做 `.agents/skills` → `.cursor/skills` 的 junction 临时桥接）。
- 本次实际落地：把 `.cursor/skills` 的 21 个 skill 复制到 `.dsh/skills/`（仅 `.md/.txt/.py`，避免新增未跟踪源文件）；其中 11 个含 Cursor 专有引用的 skill 先改写 2 个最关键者（`ai-cabinet-dev-test`、`browser-real-testing`），其余待逐批改写。另新建 3 个 skill。`.cursor/skills` 保留为 Cursor 源，建议加一个轻量同步校验脚本。
- 注意：`.cursor/skills` 里有 11 个 skill 引用了 Cursor 专有工具（`ai-cabinet-dev-test:30,42,44,52-54`、`browser-real-testing:14-15,21,28-30`、`read-video:13,17,22,29`、`security-scan:12`、`ui-implementation:12,21,27`、`api-backend-development:10-11,27`、`fullstack-web-development:19,23,30`、`code-review:55`、`web-design-guidelines:21,36`、`encapsulate-solved-problem:59,66`、`solved-problems-playbook:117,129`）。移植时把 Context7 / Sentry / media-context / cursor-ide-browser 等改成 DSH 工具或删掉。
- 规则冲突：`.cursor/rules/builtin-browser-only.mdc:8,12`（仅 Cursor 内置浏览器）与 `playwright-ui-testing.mdc:8-14` / `dev-test-toolchain.mdc:32` 冲突；**旧规则不要迁**，并在源文件标注废止。
- `.mdc` 的 frontmatter `alwaysApply` / `globs` 在 DSH 被忽略；DSH 只认 `name` / `description` / `whenToUse` / `disable-model-invocation` / `user-invocable`。所以规则类内容应改写为 skill 的触发式描述。

**可选：压一下上下文开销。** 当前 845 条 skill 的描述约 31.6 万字符；可在 `tool-skill` 行设置 `catalogDescriptionMaxLength`（默认 500，最小 3）与 `excludedSkills`（精确名黑名单）来压缩 / 排除无关的安全类 skill（`@deepseek-ai/dsh-tool-skill/README.md:46-49`）。建议接完项目 skill 后再做，避免误伤。

### 3.3 最值得新建 / 移植的 5 个 skill

| 优先级 | Skill | 类型 | 触发 | 核心大纲 |
|---|---|---|---|---|
| P0 | **`ai-cabinet-dev-test`** | 移植改写 | 任何写代码 / 改 UI / 联调 / 验收前 | 开工顺序（读活文档 → 匹配 skill → 工具取事实 → 改 → 验证 → 补 Changelog/lessons）；DSH 工具映射（`skill` / `read` / `pwsh` / Playwright MCP / `ego-browser` / `web_fetch`；删 Context7-未接 / Sentry / media-context / cursor-ide-browser）；验收入口与端口；场景路由；冲突仲裁与禁止项 |
| P0 | **`pre-push-ci-preflight`** | 移植（几乎原样） | 任何 `git push` 前 | 必须 `node scripts/pre-push-ci-preflight.mjs` 退出码 0；默认 / `--quick` / `--full`；失败修法；诚实边界（不含 e2e-h5 / mvn verify / 真 Docker IT）；push 后看 Actions；`git add` 显式路径防上次会话残留 |
| P0 | **`money-state-change-discipline`** | 新建（`.mdc` 升格） | 钱包 / 退款 / 结算 / 佣金 / 冻结 / 状态迁移 / 库存账 | 六条红线；同族入口横向 grep；共享原语反查调用方；事务内 try/catch 禁 `REQUIRED`；多轮 / 累计×增量 / 时区；二轮 + 异常 + 真实入口反假绿；CAS 收口与资源对称释放（`.cursor/rules/money-state-change-discipline.mdc:10-59`） |
| P0 | **`gate-authoring`** | 新建 | 新增 `scripts/check-*.mjs` / 夹具 / `check:audit-gates` 报红 / 封装可机检教训 | 同批登记 `package.json` 的 `check:*`、`check:audit-gates:part1` / `part2`、`ci.yml`、preflight；读 `check-audit-gates-wiring.mjs:16-43` 规则 1–6（可达闭包、负向夹具、豁免 CI 锚点）；自测三形态 + `MIN_FILES` 锚点；**先负向红再正绿**；抄 `PROJECT_KNOWLEDGE.md` §10.1 实例 |
| P1 | **`flyway-migration`** | 新建 | 新增 `V*__*.sql` / 新业务表 / 改表 | `V{next}__short_snake.sql`、已发布不可改、编号顺序；业务表头 `-- COMPETITOR_REF: CB-xxx`（≥3 家、≥1 官方一手）或 N/A≥12 字；`migration-safety` / `flyway-seed-separation` / `mysql-isms` / `unconditional-delete` / `unique-index-nullable`；RBAC 种子 + DTO；preflight 收尾（`.cursor/rules/java-backend.mdc:24-25`、`.cursor/rules/competitor-benchmark-before-code.mdc:27-29,74-86`） |

**第 6 候选**：

- `competitor-benchmark-before-code`（105 行规则，无 skill；CB 头可并入 flyway，业务评审可并入 code-review）
- `admin-release`（重建 `static/admin` + 干净检出比对；近 300 commit 出现 17 次）
- `openapi-live-regen`（起临时 PG/Redis + 新 jar 抓 spec 再生成类型）
- `four-end-review`（有界子代理、统一编号台账、复核矩阵）

### 3.4 直接复用

- **仓库已有、移植即可**：`project-knowledge`、`solved-problems-playbook`、`encapsulate-solved-problem`、`ui-style-guide`、`browser-real-testing`（改工具段）、`code-review`（改 L55）、`zhipu-ui-acceptance`、`read-video`。
- **DSH 全局已有**：`dsh-doc`、`writing-skills`、`using-superpowers`、`writing-plans` / `executing-plans`、`requesting-code-review` / `receiving-code-review`、`web-design-guidelines`、`ego-browser`、`computer-use`、`video-understand`、`devops-operations`、`office`。
- **从 `.cursor/skills` 补回全局（`~/.agents` 同名目录为空）**：`systematic-debugging`、`test-driven-development`、`verification-before-completion`、`brainstorming`、`frontend-design`。

---

## 4. 推荐二（P0/P1）：MCP 只接真正用的上的

DSH 的 MCP 统一由 `mcp-manager` 管理；配置写在 `~/.dsh/profiles/desktop/cordis.patch.yml`（运行时是 desktop profile）。要点（`@deepseek-ai/dsh-mcp-manager/README.md:52-74`）：

- `servers` 是**整表替换**；后续增量可改用 `@deepseek-ai/dsh-mcp-manager/server` 的独立行，或在 Settings 里改。
- 密钥写 `${credential:REF}`（do **not** 明文落盘）；stdio 子进程会清洗环境变量里的 KEY / PASSWORD / SECRET / TOKEN，必须显式列在 `env`。
- 建议 `toolLoading: on-demand` 控上下文；当前 servers 为空，可先用下面的最小配置。

### 4.1 推荐清单

| 优先级 | MCP | 解决什么 | 现状 / 前提 | 配置要点 |
|---|---|---|---|---|
| **P0** | **Playwright MCP** | admin / H5 页面验收、交互回归、console / network 取证、截图；项目规则要求 UI 优先 Playwright，禁止 curl / 日志冒充 | `@playwright/mcp@0.0.79` 已装在 `C:\Users\cwx\.cursor\mcp-servers`；Chromium 已装。**不覆盖 mp-weixin**（仍需微信开发者工具 + automator） | stdio，Node 指向 `~/.cursor/mcp-servers/node_modules/@playwright/mcp/cli.js`；建议 `--browser=chromium --headless --isolated`；用独立 profile，别登生产 |
| **P0** | **Postgres 只读（DBHub）** | Flyway 状态、表结构、MyBatis 映射核对、三层库存 / 账本数据取证；替代纯 `docker exec psql` | PG16 healthy @ `127.0.0.1:15433`，dev 库 190 表 / 578 迁移行。需 `npm i @bytebase/dbhub@2.4.0`（Node ≥ 22.5，本机 24.18）+ **只读角色**；`readonly=true` 只是护栏不是权限边界 | DBHub stdio + TOML 数据源；dsn 用只读角色；**只连 dev / 测试库，不连生产**；`execute_sql` readonly + `search_objects` |
| P1（实测暂不可用） | **Context7** | Spring Boot 3 / MyBatis-Plus / uni-app / Vue 3 等版本化 API 文档；规则要求不靠训练记忆 | `@upstash/context7-mcp@4.0.2` 已装；零密钥（可选 `CONTEXT7_API_KEY`）；也可 streamable-http `https://mcp.context7.com/mcp`。**2026-12-23 实测：MCP 能连上，但 `resolve-library-id` 调 `fetch` 失败、`context7.com` HEAD 20s 超时 → 已先 `enabled:false`，待网络可达再开** | stdio 指向已装 `dist/index.js`；查询不要带内部代码 / 凭据 |
| P2 | **SonarQube MCP** | 质量门禁 / issue / 覆盖率 triage；仓库有真实 SonarQube 25.12 与 `sonar-project.properties` | `docs/SONARLINT.md:14-33` 已给 `mcp/sonarqube` 配法；本机 SQ 当前未启动（`docker-up.ps1 -DevOps` 可起）；需低权限 token | Docker `mcp/sonarqube`；`SONARQUBE_URL=http://host.docker.internal:19002`；锁 digest，去掉 `--pull=always`；最小权限用户 |
| P2 | **GitHub MCP** | PR / Issue / Actions 失败日志；repo 在 GitHub，`gh` 已登录，CI 27–34 分钟 | 优先官方 Go 版 `ghcr.io/github/github-mcp-server --read-only`（细粒度只读 PAT）；**不要复用已 deprecated 的 npm `@modelcontextprotocol/server-github@2025.4.8`** | 若已装「Change requests & worktrees」插件 + `gh` CLI，可先不接 GitHub MCP |

### 4.2 暂不推荐 / 以后再说

| 候选 | 判断 |
|---|---|
| **Sentry MCP** | 仓库没有 Sentry SDK / DSN 接入；先用 Sentry 接入并产生数据再谈 MCP |
| **Apifox MCP** | 项目确在用（`scripts/sync-apifox-oas.ps1`、`scripts/apifox-smoke-scenario.ps1`、`docs/APIFOX_MOCK_SCENARIO.md:1-5`），但脚本 + OAS 已覆盖；Cursor 的 0.0.17 落后（npm 1.0.1）；`.idea/ApifoxUploaderProjectSetting.xml` 有明文 API token（已 gitignore）→ 先轮换 / 迁入凭据存储，再接 |
| **sequential-thinking / memory / fetch** | DSH 自带推理、`web_fetch`、仓库文档与 skills；边际价值低 |
| **Docker MCP Gateway / Chrome DevTools MCP** | Docker CLI 已够用；Playwright 已覆盖 admin / H5；多一层镜像 / 工具膨胀 / 攻击面 |
| **media-context / Sanity / openclaw** | 与当前项目无关（录屏抽帧已有 `read-video` skill / `video-understand`） |

### 4.3 最小配置示例（桌面 profile）

```yaml
# C:\Users\cwx\.dsh\profiles\desktop\cordis.patch.yml —— 追加以下条目
# 注意：servers 是整表替换；当前为空，后续增量建议改用 mcp-manager/server 独立行或 Settings。
- id: mcp-manager
  config:
    servers:
      playwright:
        transport: stdio
        command: C:/nvm4w/nodejs/node.exe
        args:
          - C:/Users/cwx/.cursor/mcp-servers/node_modules/@playwright/mcp/cli.js
          - --browser=chromium
          - --headless
          - --isolated
        toolLoading: on-demand
      context7:
        transport: stdio
        command: C:/nvm4w/nodejs/node.exe
        args:
          - C:/Users/cwx/.cursor/mcp-servers/node_modules/@upstash/context7-mcp/dist/index.js
        toolLoading: on-demand
```

Postgres 只读角色（**只建议在 dev / 测试库执行；本报告未执行**）：

```sql
CREATE ROLE ai_ro LOGIN PASSWORD '<请用密码管理器生成>';
GRANT CONNECT ON DATABASE aicabinet TO ai_ro;
GRANT USAGE ON SCHEMA public TO ai_ro;
GRANT SELECT ON ALL TABLES IN SCHEMA public TO ai_ro;
ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT SELECT ON TABLES TO ai_ro;
```

DBHub 示例（装好后）：

```toml
# mcp-servers/dbhub.toml
[[sources]]
id = "aicabinet"
dsn = "postgres://ai_ro:${PG_RO_PASSWORD}@127.0.0.1:15433/aicabinet"

[[tools]]
name = "execute_sql"
source = "aicabinet"
readonly = true

[[tools]]
name = "search_objects"
source = "aicabinet"
```

```yaml
# mcp-manager -> servers 里追加（记得把密码放进凭据，不要明文）
      postgres:
        transport: stdio
        command: C:/nvm4w/nodejs/node.exe
        args:
          - C:/Users/cwx/.cursor/mcp-servers/node_modules/@bytebase/dbhub/dist/index.js
          - --transport=stdio
          - --config=C:/Users/cwx/.cursor/mcp-servers/dbhub.toml
        env:
          PG_RO_PASSWORD: "${credential:PG_RO_PASSWORD}"
        toolLoading: on-demand
```

> 说明：`execute_sql` 的 `readonly=true` 只是工具层护栏；真正边界是 `ai_ro` 只被授予 `SELECT`。若只是偶尔查数，先用 `docker exec psql` 也没问题，不必为了用 MCP 而用。

---

## 5. 推荐三：DSH 插件（按本项目的收益排序）

所有官方可选插件当前都未启用。按「这个仓库的日常」排序：

| 优先级 | 插件（catalog 名称） | 对本项目的价值 | 注意 |
|---|---|---|---|
| **P0** | **Persistent terminals**（`@deepseek-ai/dsh-experimental-terminal-bundle`） | 长驻 `dev:mp-weixin` watcher（watcher 独占、改完要确认 dist mtime）、`dev:admin`、`docker compose` 日志、`mvn` 全量测试、preflight 长链——可在侧栏看、可接管；比一次性后台命令更适合「跑起来、稍后看输出」 | 实验性；Windows 依赖已具备 |
| **P0/P1** | **Session search**（`@deepseek-ai/dsh-experimental-session-search`） | 同一 workspace 有多个历史 DSH 会话；找「上次这个门禁怎么修的 / 上次为什么改回」；补 `.workbuddy`（gitignored）与长期 docs 搜不到的过程知识 | 实验性；本机 SQLite 索引；与会话日志同源 |
| **P1** | **Change requests & worktrees**（`@deepseek-ai/dsh-experimental-forge-bundle`） | 47 个 `.worktrees` 残留 + 多会话并发 + 30 分钟 CI：PR checks / reviews / diff 直接看；隔离每个任务的 worktree；`gh` 已登录、PR 有合并记录 | GitHub 功能需 `gh` 已登录（已满足）；`glab` 未装但不影响；worktree 用完要清 |
| P2 | **Timeline**（`@deepseek-ai/dsh-timeline`） | 长时间审查 / 修复批（「69 条 → 17 条 → 复验 20 条」）用任务树 + 进度条替代 Todo | 已有 Todo 与 Agent Teams；按需 |
| P2 | **Session auto-resume**（`@deepseek-ai/dsh-session-auto-resume`） | 长任务期间桌面端重启 / 退出后继续 | 会再用模型调用；退出后自动续跑 |
| P2 | **Auto authorization review**（`@deepseek-ai/dsh-experimental-auto-review`） | 权限模式为 Auto 时，每个工具调用先过模型审查；资金类仓库多一层护栏 | 只对 Auto 模式有用；增加延迟与成本；当前 `danger-full-access` 不适用 |
| P2 | **Connectors**（`@deepseek-ai/dsh-client-ui-connectors`） | 在 Plugins 页可视化查看 / 管理自定义 MCP（不想手改 patch 时） | 与手写 `cordis.patch.yml` 二选一；若走配置可跳过 |
| — | 不建议 | `dsh-experimental-inspector-profile`（只调 DSH 自身）、`plugin-market`（再发现更多插件）、`ralph`（无人值守反复改，不适合资金代码）、`liveshare`（当前无协作场景）、`office preview`、`voice-input`、`read-aloud`、`cot-translation`、`session-titles`、`badge-skill` | 与本项目当前痛点无关 |

**现状清理建议（非工具推荐）**

- `dsh-pet@0.3.8`：`enabled:true` 但 `incompatible-version`（要求 0.2.x）；建议在 Plugins 页禁用 / 卸载，避免每次启动报错。
- `im-qqbot.appSecret` 在 desktop profile 的 patch 文件中明文：建议用 `${credential:...}` 引用凭据；顺手把 `cordis.patch.yml` 中其它第三方凭据一并迁走。**不要把该文件提交到仓库或贴进对话。**

---

## 6. 落地顺序与验收

**第 1 天（≈30–60 分钟）** —— 实际执行结果见 §9；其中第 2 步已被 `.dsh/skills` 替代，Context7 因网络不可达暂缓。

1. 备份 `~/.dsh/profiles/desktop/cordis.patch.yml`。
2. 把 `.cursor/skills` 复制到项目 `.dsh/skills/`（**不要**写 `customSkillDirs`，实测不生效）→ 新会话 `available_skills` 立刻出现 `ai-cabinet-dev-test` 等项目 skill（已实测）。
3. 追加 `mcp-manager` 的 Playwright + Postgres 只读（Context7 待网络可达后再开，见 §4.1）→ HMR/重启 → 实测 `mcp__playwright__browser_navigate`、`mcp__postgres__execute_sql`。
4. 建 dev 只读角色 + DBHub；用 `SELECT count(*) FROM flyway_schema_history` 与 `information_schema.tables` 验证只读边界（写入应被拒）。
5. 启用 **Persistent terminals**、**Session search**、**Change requests & worktrees**；试一次：起 `dev:admin` 或 `dev:mp-weixin` watcher，切回后读输出。

**第 1 周**

6. 启用 **Change requests & worktrees**；用一个真实的小修复走 PR + worktree；确认 `gh` checks 能读。
7. 把 `.cursor/skills` 中的项目专属 skill 按 DSH 规范落到 `.dsh/skills/`（先 `ai-cabinet-dev-test`、`pre-push-ci-preflight`、`project-knowledge`、`solved-problems-playbook`、`ui-style-guide`、`browser-real-testing`、`code-review`）。
8. 新建 `money-state-change-discipline`、`gate-authoring`、`flyway-migration` 三个 skill；用一次真实任务验证：触发 → 读 SKILL → 跑门禁 → 负向注入变红 → 还原变绿。
9. 视 Sonar 使用频率启 SonarQube + MCP；给 GitHub 建只读细粒度 PAT；处理 Apifox 明文 token。
10. 调 `tool-skill.catalogDescriptionMaxLength` / `excludedSkills`（先测再调），降低 845 条 skill catalog 的固定上下文成本。

**验收（不要看「已启用」就当成功）**

- Skills：新会话 `available_skills` 含 `ai-cabinet-dev-test`；调用 `skill` 返回正文；`/name` 可用。
- MCP：`mcp__playwright__*` / `mcp__context7__*` 出现在工具列表并能完成一次真实工具调用；Postgres 写入必须失败。
- 插件：重启 DSH 后，插件条目状态正常（无 `error`）；终端里起的进程在下一轮仍存活；会话搜索能命中历史会话。
- 回滚：`cordis.patch.yml` 恢复备份即可；插件可在 Plugins 页关闭。

---

## 7. 风险与边界

1. **权限**：Postgres MCP 只连 dev / 测试库，用独立只读角色；不要连生产库；`readonly=true` 不是安全边界。Playwright 用独立浏览器 profile / `--isolated`，不要登录生产后台；`--allowed-origins` 不是安全边界。
2. **凭据**：`${credential:VAR}` 优于明文；不要将 token 粘贴到对话 / 报告 / 提交；Cursor 的 MCP 配置文件、desktop profile patch 都有凭据字段，需轮换与收敛；建议清理 `.idea` 下 Apifox 明文 token。
3. **第三方 MCP 供应链**：优先官方 / 已装包，锁定版本；不要把 MCP 设为自动写操作；SonarQube token 用最小权限账号。
4. **覆盖边界**：Playwright ≠ 小程序验收；mp-weixin 仍以微信开发者工具 + 真机为准（`docs/PROJECT_KNOWLEDGE.md:85`）。**不要**用浏览器截图替代小程序验收。
5. **Skill 漂移**：`.cursor/skills` 与 `.dsh/skills` 双份会漂；要么只保留一份真源 + 同步脚本，要么只迁项目专属。`web-design-guidelines` 会被项目版覆盖，需确认是否接受。
6. **上下文成本**：全局 845 条 skill 描述约 31.6 万字符；加项目 skill 前先看预算，必要时压描述 / 排除无关安全类。
7. **规则一致性**：DSH 不读 `.mdc`；仅把规则转成 skill 仍可能漏掉「alwaysApply」场景。最稳妥的是把关键红线（资金六纪律、门禁接线、竞品检索、Flyway）同时保有 skill + `AGENTS.md` 提醒。
8. **验证范围**：初版建议为只读推荐；2026-12-23 晚已实际执行并验证的项见 **§9**。`customSkillDirs` 方案已证伪；`.dsh/skills` 实测生效；`dsh-pet` 已禁用。`im-qqbot.appSecret` 仍在 desktop profile 明文（且本轮一次本地读取误将值打印进了会话记录），**建议立即轮换**。上述 profile 改动都在个人 `~/.dsh`，不在项目仓库内。

---

## 8. 关键证据索引

- DSH skill 根：`@deepseek-ai/dsh-skill-filesystem/lib/index.js:106-112,488-516`；`@deepseek-ai/dsh-tool-skill/README.md:46-49`。
- DSH 规则注入：`@deepseek-ai/dsh-agent-instructions/README.md:34,67`；`AGENTS.md` 为仓库入口。
- DSH MCP 配置：`@deepseek-ai/dsh-mcp-manager/README.md:52-74`；`@deepseek-ai/dsh-mcp-client/README.md`（环境变量清洗）。
- 项目的事实：`docs/PROJECT_KNOWLEDGE.md:33-49,74-95`；`scripts/pre-push-ci-preflight.mjs:102,184-244,299-300`；`docs/SONARLINT.md:14-33`；`docs/APIFOX_MOCK_SCENARIO.md:1-5`；`.cursor/rules/use-skills-and-mcp.mdc:26-34`；`.cursor/rules/money-state-change-discipline.mdc`；`.cursor/rules/playwright-ui-testing.mdc`。
- 运行时实测（2026-12-23）：DSH `plugin_manager`（全部官方可选插件 enabled:false；`dsh-pet` incompatible-version）；`cordis_inspect`（mcp-manager 存在、skill-filesystem 根）；`gh auth status` / `gh run list` / `gh pr list`；`docker ps`（PG16 healthy）；`docker exec ... psql`（190 表 / 578 迁移行）；`package.json` 306 scripts / 270 `check:*`；仓库 21 skills / 21 rules；`.worktrees` 47 目录。
- 初版未核实、现已验证（见 §9）：`.dsh/skills` 项目根加载（实测生效）；`@bytebase/dbhub@2.4.0` 安装与只读查询（实测通过）；Playwright 真实浏览器调用（实测通过）。仍待验证：SonarQube 启动后的 MCP；GitHub 官方 MCP 镜像拉取；Context7 网络可达性。

---

## 9. 实施记录（2026-12-23 晚，用户确认「按推荐做」后）

> 范围：只动个人 DSH profile / 凭据 / MCP 包与本报告、新 skill 文档；**未改业务源码、未改 `.cursor` 源 skill、未 git 提交**。
> 备份：`C:\Users\cwx\.dsh\backups\ai-cabinet-20261223\`（`cordis.patch.yml.bak`、`.credentials.yaml.bak`、`package.json.bak`）。

### 9.1 已完成并实测

| 项 | 结果 | 实测证据 |
|---|---|---|
| 插件：Persistent terminals | 启用 | 工具 `terminal_open/send/read/list/close` 出现（用户点卡片启用） |
| 插件：Session search | 启用 | `session_search` / `session_event_search` 等工具出现 |
| 插件：Change requests & worktrees | 启用 | `enter_worktree` / `exit_worktree` 工具出现 |
| 插件：dsh-pet 禁用 | 已从 profile bundles 移除 | `plugin_manager` `set_bundle enabled:false`；package.json 不再含 dsh-pet |
| Skills 接入 | 21 个复制到 `.dsh/skills/`；新会话 catalog 立即出现 `ai-cabinet-dev-test`、`project-knowledge`、`ui-style-guide` 等 | `available_skills` 热更新；`skill` 工具可加载 |
| 新 skill ×3 | `money-state-change-discipline`（121 行）、`gate-authoring`（122 行）、`flyway-migration`（118 行）已写入并进入 catalog | frontmatter 校验，name=目录名，仅 name/description |
| 改写关键 skill ×2 | `ai-cabinet-dev-test`（98 行）、`browser-real-testing`（91 行）改为 DSH 工具映射（Playwright MCP / 持久终端 / session_search；无 Cursor Browser / Sentry / media-context） | 已进入 catalog |
| MCP: Playwright | 已配置并连通；`browser_navigate` 实测可驱动真实 Chromium（访问 `http://127.0.0.1:13020/` 得 401 并生成 snapshot/console 文件） | `mcp__playwright__load_tools` + `browser_navigate` |
| MCP: Postgres（只读） | 已配置并连通；`mcp__postgres__execute_sql` 返回 `ai_ro / 578 flyway rows / 190 public tables`；写尝试被 DBHub 拒绝 `READONLY_VIOLATION` | 见 §9.2 |
| MCP: Context7 | **已配置但禁用**：MCP 能连上，但 `resolve-library-id` 调 `fetch` 失败，`context7.com` HEAD 20s 超时；已设 `enabled:false` | 待网络可达后再开 |
| 凭据 | 新生成 `ai_ro` 只读角色密码（24B base64url）存 `~/.dsh/.credentials.yaml` 的 `PG_RO_PASSWORD`；MCP 配置用 `${credential:PG_RO_PASSWORD}` | `execute_sql` 成功证明模板展开正常 |

### 9.2 Postgres 只读边界（实测）

- 角色：`ai_ro`（LOGIN；无 SUPERUSER / CREATEDB）；`GRANT CONNECT`、`USAGE ON SCHEMA public`、`SELECT ON ALL TABLES`、`ALTER DEFAULT PRIVILEGES ... SELECT`。
- 直连测试：`ai_ro` 查询 578 / 190 成功；`BEGIN; CREATE TABLE _ai_ro_probe(x int); ROLLBACK;` → `permission denied for schema public`。
- DBHub 测试：`delete from flyway_schema_history where version='0'` → `READONLY_VIOLATION`。
- DBHub 配置：`C:\Users\cwx\.cursor\mcp-servers\dbhub-aicabinet.toml`；`execute_sql` `readonly=true` + `max_rows=200`；只指 `127.0.0.1:15433/aicabinet`。

### 9.3 Profile 变更

- `~/.dsh/profiles/desktop/cordis.patch.yml` 新增 `mcp-manager`（playwright / postgres；context7 为 `enabled:false`）。
- 未保留 host 级 `skill-filesystem.customSkillDirs`（无效，已删除）。
- `~/.dsh/profiles/desktop/package.json` bundles：+ terminal、+ session-search、+ forge；− dsh-pet。
- 备份路径见上。

### 9.4 仍未做 / 需你决定

- **证据门禁**：`node scripts/testing/verify-test-evidence.mjs` 当前仍 FAIL（1068 缺口；916 条 API 登记全 UNPROCESSED）。属存量，不是本轮配置引入；建议下一步专门开一轮回填。
- **PIT 变异测试**：需改 `services/trade-service/pom.xml` 加 `pitest-maven 1.31.1 + pitest-junit5-plugin 1.2.3`；本次未改 pom（调研报告 `docs/BUSINESS_LOGIC_CHECK_TOOLS_2026-12-23.md` 已给片段与 5 个候选类，注意项目 Java 版本是 17）。
- **Context7**：网络可达后把 `enabled:false` 改回 `true`（或改走代理）。
- **SonarQube / GitHub MCP**：按报告 P2 暂缓；SonarQube 未启动，GitHub 先由 forge + gh CLI 覆盖。
- **Sentry / Apifox MCP**：按报告不接（Sentry 未接入；Apifox token 待轮换）。
- **`im-qqbot.appSecret`**：仍在 desktop profile patch 明文；且本轮一次本地读取意外把值打印进了会话记录，**建议立即轮换并改为 `${credential:...}` 引用**（若该插件支持模板）或移除。
- **Skill 漂移**：`.cursor/skills` 与 `.dsh/skills` 双份；11 个旧 skill 仍含 Cursor 工具引用，本轮只改写了 2 个，其余待逐批改写 / 同步。
- **业务逻辑工具**：详见 `docs/BUSINESS_LOGIC_CHECK_TOOLS_2026-12-23.md`（结论：先清证据缺口 + 跑巡检；新工具首选 PIT；Schemathesis 仅隔离只读；ArchUnit 已有可补规则）。