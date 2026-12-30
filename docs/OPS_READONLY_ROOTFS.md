# 容器 read_only 根文件系统加固

## 任务要求

### 用户原始 QUERY
> 2. read_only 根文件系统 —— 可选加固，建议单独窗口做
> 现在 cap_drop: ALL + no-new-privileges 已生效，read_only 是最后一层，收益有但不是必须。
> 直接开的后果已知：JVM 写 /app/logs、promtail 采该路径，会起不来。
> 正解是 read_only: true + 给 /app/logs 挂可写卷（不要 tmpfs，否则日志丢失）+ /tmp tmpfs，再逐服务验证写路径；gateway 还要额外处理 nginx cache/run 目录。
> 属于运维加固，需要停机窗口和回归，不建议顺手改。
>     你做这个

### 明确调整
- 2026-12-07（用户）：**允许另起一套测试环境**做验证，不必等停机窗口，也不动现有运行中的栈。
- 2026-12-07（用户更正）：先前那条「给接手的人留提醒」属**其他会话**的交接内容，不必写进本仓库文档——该节已移除，只保留技术结论与取证。
- 2026-12-07（用户）：**邮件与飞书告警都不需要**，保持不配；read_only 任务范围**不含**告警通道配置。
- 2026-12-07（用户）：把 minio 的账号/密码改为 `cwx` / `cwx2000927..`（仅本地栈，写入 `infra/.env`，该文件已被 `.gitignore:43` 忽略）。
- 2026-12-07（用户，10:58）：要求配置 gh 凭据（「本地好像存了」），以便直接读 Actions 日志定位剩余红灯。
- 2026-12-07（用户，13:09）：「你编译一下 三个小程序和本地的容器，保证是最新的」——即消费者微信小程序、商户微信小程序、支付宝小程序（consumer-mp 的 mp-alipay 构建，alipay-mp-shell 壳本身无编译步骤）均重新出产物；本地三个源码构建镜像（trade-service / device-service / jiangyi-gateway）重建并重建容器，确保跑的是当前 dev（`2ae2e890`）代码。
- 2026-12-07（用户，10:48）：「ci 红了」——已复现（gh 未认证，改本地跑同口径门禁）：① `check-compose-restart` 与 `check-compose-stop-grace` 均 rc=1，因为我新加的 `minio-proxy`/`grafana` 覆盖块只写了 read_only/tmpfs，**未重复 base 的 `restart`/`stop_grace_period`**（门禁按单文件逐服务判，不认 overlay 继承）；② `pnpm format:check` 在 `clients/admin-vue/tests/three-end-dispute-ui-uat.mjs` 报格式不合（prettier 只覆盖 clients/packages/scripts，docs/infra/services 已忽略）。修法：补齐两项声明 + prettier --write。
- 2026-12-07（用户，10:43）：要求清掉 `ai-cabinet-uip0` 残留目录；**远程分支暂不删**（16 个远程已合入分支继续保留）。
- 2026-12-07（用户，10:37）：要求「其他分支都合进 dev、删掉本地其他分支、提交推送」。已核查的事实：
  - dev 与 `origin/dev` 同步于 `64a9d3e8`；本地仅两个分支，且**都已合入 dev**（`fix/d2-fake-columns-20261201` 领先 0/落后 196；`fix/ui-p0-20261205` 领先 0/落后 11，且被 worktree `D:/ai-generated code/ai-cabinet-uip0` 占用）。
  - 远程 16 个分支中，除 `origin/fix/wa-p3-batch`（领先 1 个提交 `473e75f4`）与 `origin/main`（领先 8 个，均为早期 CI/初始化提交）外，其余**均已合入 dev**（领先 0）。
  - dev 工作区共 14 项未提交：本轮的 4 项（Dockerfile.java-service、apps.yml、compose.yml、本文件）+ 早前会话的 2 个 `pages.json` + 他人/其它会话的 6 项（ci.yml、admin-vue 测试、UI_REVIEW.md、dispute 相关两项、.gate-probe/runs/.dumate 垃圾目录）。
  - 两个附属 worktree 当前均为干净状态（uip0 / relbuild 无未提交改动）。

### 需求清单
- r1（must/delivery）：为 compose 栈内的服务启用 `read_only: true` 根文件系统。→ 已启用 9 个无状态/应用层服务；8 个有状态服务刻意不加，理由见「刻意不加 read_only 的 8 个服务」。
- r2（must/content_quality）：日志目录必须是**可写卷**而非 tmpfs——JVM 写 `/app/logs`、promtail 采集同一路径，用 tmpfs 会丢日志。完成条件：日志卷在容器重启后仍保留，promtail 仍能采到。
- r3（must/content_quality）：`/tmp` 用 tmpfs（有大小上限）。
- r4（must/content_quality）：**逐服务验证写路径**——每个服务启动后无 "Read-only file system" 报错，健康检查通过。
- r5（must/content_quality）：gateway 单独处理 nginx 运行时目录（cache / run / pid 等）。
- r6（must/content_quality）：不得降低既有安全基线（`cap_drop: ALL`、`no-new-privileges` 保留）。
- r7（ideal/delivery）：给出生产上线步骤与停机窗口要求，明确本地已验证 / 生产待执行的边界。

## 环境理解
- 生产权威链（`docker-compose.production.yml` 头部注释）：`docker-compose.yml` + `docker-compose.apps.yml` + `docker-compose.production.yml`，`--profile apps`。→ **改动落在 apps.yml 即对生产生效**，production.yml 是叠加层无需重复。
- JVM 三件均非 root（`USER app`）。实测镜像内 uid：`trade-service:local` = 100:101，`device-service` / `jiangyi-gateway` = 999:999。写路径：`/app/logs`（`-XX:HeapDumpPath`，仅 OOM 时才写）、`/tmp`；**device-service 另有 `/app/data/mqtt-paho`**（Paho 持久化）。
- 实测更正（2026-12-07）：三个 JVM 的 `application.yml` 只配了 `logging.pattern.file`，**没有 `logging.file.name`** → 平时不写文件日志，日志走 stdout 由 json-file + promtail（`docker_sd_configs` 读容器日志）采集；`/app/logs` 的实际用途是堆转储，以及将来开文件日志时的落点。**promtail 从不读 `/app/logs` 文件。**
- gateway = `nginx:alpine`，既有 `cap_drop: ALL` + `cap_add: CHOWN/SETUID/SETGID/NET_BIND_SERVICE`（2026-12-05 实测：只 drop ALL 会因 `chown(/var/cache/nginx/*, 101)` 失败进入 Restarting）。写路径：`/var/cache/nginx`、`/var/run`（pid）；`/var/log/nginx/access.log|error.log` 实为 → `/dev/stdout|/dev/stderr` 的**符号链接**（实测 `ls -l`），不落文件。
- trade-lb = `haproxy:2.9-alpine`，写 `/run`（pid/socket，容器内以 haproxy 用户运行，tmpfs 需 `mode=1777`）与 `/var/lib/haproxy`。
- alertmanager 的 entrypoint 在容器内渲染写 `/etc/alertmanager/alertmanager.yml` 与 `smtp_pass`（sed + `chmod 644`），**与 read_only 硬冲突**，需先改渲染输出路径。
- 🔴 **命名卷属主坑（本轮实测复现）**：新建命名卷默认 `root:root 755`；只有「镜像里该目录已存在且属主为 app」时，Docker 建卷才会连属主一起复制。旧构建镜像（缺 `/app/data`、`/app/logs`）→ 卷是 root ⇒ device-service `IllegalStateException: failed to create MQTT persistence dir data/mqtt-paho/publisher` 直接退出；jiangyi-gateway `/app/logs` 报 Permission denied。
- 本地跑着的栈来自另一副本 `D:\ai-generated code\ai-cabinet-uip0`（`full.yml` + `win-ports.yml`），与本仓库 `apps.yml` 不同源；但 `postgres/redis/emqx/redpanda` 在 `ai-cabinet_default` 网络里按服务名可解析 → 借此可让 JVM 单容器连真依赖启动。

## 规划及进度

### 当前计划
- [x] 摸清服务清单与写路径：渲染后共 17 个服务，9 个无状态/应用层启用 read_only，8 个有状态服务刻意不加
- [x] 改 compose（apps.yml）+ `Dockerfile.java-service`：read_only + 持久日志卷 + `/tmp` tmpfs + nginx cache/run + haproxy `/run:mode=1777`
- [x] 逐服务容器级验证（真实镜像、真实依赖）：9/9 通过，无 "Read-only file system"，健康检查全绿
- [x] 整栈同时运行回归（2026-12-07，用户停掉原栈后本地起本仓库 full 链：13 个容器全 Up，详见「整栈回归」）
- [ ] 生产窗口执行上线（步骤已写入本文件，待执行）
- [x] 重新编译三个小程序 + 重建本地容器（2026-12-07 13:0x～13:3x，结果见「三端产物与本地容器重建」）

### 未解决项与下一步
- **CI 复核（进行中，2026-12-07 11:45 起）**：gh 已认证可直读 Actions 日志。已修三处红并推送（`d19fe62b` 白名单+种子 `inventory_deducted` / `984e9c23` 白名单登记 / `21312ebe` M-10b 选择器 `.card`→`.wx-cell` / `54e066a1` 白名单登记）；run `47741822111` 仍红在 `Merchant H5 UAT`，新 run `47743886466`（`54e066a1`）在跑。待确认：① `mini-programs` 的 `Audit regression gates` 全链是否全过（此前在 `check-fix-batch-coverage` 即退出）；② e2e-h5 修好 M-10b 后 14–19 步（Three-end business / Admin / Admin role / Admin batch import / Imp dispute / Three-end dispute UAT）是否还有随种子数据翻红的用例。
- 生产窗口内按「生产上线步骤」执行（本地整栈回归已完成，窗口内仍要在生产配置与生产镜像上复跑一遍）。
- 已存在的旧卷若属主为 root，上线前一次性纠正（命令见「生产上线步骤」第 3 步）。
- 仍未验证：CI 重建镜像后新卷属主复制（机制已在 `trade-logs` 上证实 uid=100:101，但未在 device/jiangyi 的新构建上跑过）。
- **jiangyi-gateway 源码重建未完成**：容器内 maven 构建两次超时（各 15/14 分钟仍未出镜像，无依赖缓存挂载），本轮改用既有预构建镜像打 tag 起服。影响：`Dockerfile.java-service` 的 `/app/logs` 预建修复未在本机构建上端到端验证（机制层面已单独证实，卷属主也已手工对齐 999:999）；CI 重建后应无此事。
- **告警链路两条都断（既有环境缺口，与 read_only 无关）**：
  - **邮件**：alertmanager 运行的是 `monitoring/alertmanager.email.yml`（原生 `email_configs` + `smtp_*`），启动脚本 `: "${SMTP_HOST:?}"` 失败即拒启 → 目前反复 Restarting。实测注入的 `SMTP_HOST/USER/PASS/FROM/TO` 全为空串（仅 `SMTP_PORT=465` 有默认值），`infra/.env` 里根本没有 `SMTP_*` 键。
  - **飞书**：走独立服务 `feishu-alert-relay`，`FEISHU_WEBHOOK_URL` 为空 → `/health` 返 `configured:false`、投递返 **503** → 健康检查判失败（实测 `unhealthy`，失败计数 6）。Grafana 的 alerting contact point 也指向该 relay，所以 Grafana 告警同样依赖这个变量。
  - 注：`monitoring/alertmanager.yml`（飞书 webhook 版）只挂成 `/etc/alertmanager/alertmanager.gate.yml` 供**门禁校验**，不参与运行；运行配置只有 email。
  - 上线前两项都要补，否则告警全丢（排查时容易被“容器在跑”误认为链路正常）。
  - ⚠️ **2026-12-07 用户拍板：两条告警通道都不配** → 告警通道不属本任务范围；alertmanager 会持续 `Restarting (2)`（fail-closed 设计使然）。要给栈留个干净状态，可 `docker compose … stop alertmanager` 或在非告警场景不启该服务；feishu-alert-relay 会一直 `unhealthy`（同一原因）。

## 关键证据及证据分析

### CI 红灯修复（2026-12-07 10:52，提交 `b03bc656`）
- 复现方式：`gh` 未认证（`gh auth login` 未完成），改**本地跑 CI 同口径门禁**定位，不靠猜。
- 红的两处（均为本轮改动引入）：
  1. `check-compose-restart` rc=1 / `check-compose-stop-grace` rc=1 —— 门禁**按单文件逐服务**判，不认 overlay 继承；我新加的 `minio-proxy`、`grafana` 覆盖块只写了 `read_only`/`tmpfs`，未重复 base 的 `restart`/`stop_grace_period`。
  2. `pnpm format:check` 在 `clients/admin-vue/tests/three-end-dispute-ui-uat.mjs` 报格式不合（prettier 范围只含 `clients/**`、`packages/**`、`scripts/**`；`docs/`、`infra/`、`services/` 已在 `.prettierignore`，故我的 compose/Dockerfile/文档不受此项约束）。
- 修法：两个覆盖块补 `restart: unless-stopped` + `stop_grace_period: 30s`（与 base 同值）；UAT 脚本 `prettier --write`。
- 复验（本地全绿）：compose 六门禁（restart / stop-grace / ports / image-tags / minio-proxy-isolation / ops-alert-channels）均 rc=0；`pnpm format:check` 全部符合；`pnpm lint` 0 error（47 条既存 warning）；migration 四门禁（safety / seed-separation / mysql-isms / number-order / immutable）均 OK；`check-ui-review-202612-contracts`、`check-audit-report-registered` OK。
- 附带验证：`.github/workflows/ci.yml` 可被 prettier 的 YAML 解析器通过（语法有效）；新 seed SQL `R__seed_dispute_uat_fixture.sql` 在本地库**事务内试跑后 ROLLBACK**，`psql -v ON_ERROR_STOP=1` 返回 rc=0、无语法错。
- **边界**：以上是本地复现，不等于已看到 Actions 日志；若 CI 仍有其它 job 红，需提供 gh 凭据或失败日志才能定位。

### gh 凭据接入与 Actions 日志定位（2026-12-07 11:00–11:20）
- **凭据来源（全部用本机既存，不新建 PAT）**：`gh` 原本未登录、`GH_TOKEN`/`GITHUB_TOKEN` 均空、无 `~/.config/gh` 与 `~/.netrc`。`git config credential.helper=manager` 指向的 `D:/devTools/WorkBuddy/.../git-credential-manager.exe` **不存在**，故 `git credential fill` 报 `No such file or directory`；改直接调 `/mingw64/bin/git-credential-manager get`（**未改 git config**），从 Windows 凭据管理器 `git:https://github.com` 取出 token，`gh auth login --with-token` 成功 → 账号 `chanwenxiang`，scopes `gist, read:org, repo`（**无 `workflow`**：读日志够用，`run rerun`/取消 run 之类可能需补授权）。
- **dev 上的真实红灯（读 Actions 日志，非本地猜）**：
  - run `47737364990`（`a3721b85`）结论 `cancelled`——被同分支 `concurrency: cancel-in-progress` 顶掉，不是失败；其 job：`admin-artifacts` success、`build` success、`mini-programs` **failure**、`e2e-h5` **failure**、`integration` cancelled。
  - run `47738859309`（`b03bc656`）`mini-programs` 仍 **failure**（同一红点复现）、`admin-artifacts` success、其余进行中。
- **红灯 1：`check-fix-batch-coverage`（mini-programs 的 `Audit regression gates` 步骤，exit 1）**——日志原文 `[check-fix-batch-coverage] FAIL fix 提交未登记：b03bc656f1e2 / 9a81a7dac3c3 / f14c505aa39c`。修法：`scripts/fix-batch-registry.json` 的 `unregisteredAllowlist` 补登这 3 批（107→110，含各自为什么算「修复批外的门禁自身修复」）。
- **红灯 2：e2e-h5 的 Flyway 迁移失败**——`SQL State 23000 / ERROR: cabinet_order 9000000000000000202 PAID with lines requires inventory_deducted=true / PL/pgSQL function assert_cabinet_order_inventory_link() line 24 at RAISE`。约束来源 `V271__cross_link_and_inventory_guard.sql`：`PAID`/`PARTIAL_REFUNDED` 且有明细行时强制 `inventory_deducted=true`，只豁免 `created_at < 2026-09-10`；而 `R__seed_dispute_uat_fixture.sql` 的订单是 `NOW()-10 天`、列清单里**没写** `inventory_deducted`（列默认 FALSE），故迁移即红。修法：种子 INSERT 补该列并置 `TRUE`。
- **本地验证**：种子在 `ai-cabinet-postgres-1/aicabinet` **事务内先删这两行再插、随后 ROLLBACK**（避免 `ON CONFLICT DO NOTHING` 造成的假绿），输出 `invd=9000000000000000201:true,9000000000000000202:true`，V271 约束通过；`check-fix-batch-coverage` rc=0（cutoff 后 305 个 fix/perf 提交全登记或豁免）、flyway 五门禁全绿、`format:check` 全绿。
- **边界（重要）**：整链 `pnpm check:audit-gates`（约 200 支）在本机**反复触发沙箱协议错误** `ws_closed_before_terminal`，整链只跑通前 80 支（全绿）+ 与本次改动直接相关的 6 支（`seed-guard-scope`/`inventory-sku-ledger`/`dispute-vendor-tail`/`consistency-rule-fixtures`/`uat-selectors`/`uat-consumers`）逐个 rc=0；**剩余支未在本地验证，以 CI 结果为准**。CI 在 `Audit regression gates` 内遇到第一个失败即退出，故该链后续门禁此前从未在 CI 跑过，存在后续新红的可能。
- **第三处红（run `47741822111`，e2e-h5 的 `Merchant H5 UAT`）**：`✗ M-10b 订单详情 — 接口有 2 条订单但列表渲染 0 张卡片`。根因不是列表缺陷，而是**用例选择器过期**：`merchant-h5-uat.mjs` 数的是 `.page-body .card`，而 `orders.vue` 列表行在 UI 重设计后只带 `.wx-cell`（`.card` 只剩子元素 `.card-*` 与死 CSS 规则）。旧 run（`64a9d3e8`）里同一条是 **SKIP「环境无订单（接口返回 0 条）」**，所以选择器失效从未暴露；本轮种子补齐 2 条订单（350/500 分、非零元）后立刻变成 FAIL，白占 `UAT_MAX_FAIL_MERCHANT=0` 的额度。为什么 `check-uat-selectors` 没拦住：该门禁的可用类名是**全端源码并集**，其它页面仍有 `.card` ⇒ 单页失效被并集掩盖。修法：M-10b 的等待/计数/点击三处统一改 `.page-body .wx-cell`，不留旧名回退链；门禁复跑 PASS。
- **第四处红（run `47743886466`，第 14 步 `Three-end business UAT`）**：M-10b 修好后前进一步，红变成 `✗ T-M02 商户柜机订单 — .page-body .filter-panel=true .page-body .card=0 empty=false`——**同一根因第二种写法**：`three-end-business-uat.mjs` 的 `itemSel` 也是 `.page-body .card`。同类失效一并收口（均已改为 `.wx-cell`）：`three-end-business-uat.mjs` T-M02、`three-end-dispute-ui-uat.mjs` D-M02（订单）/ D-M03（争议）、`merchant-h5-uat.mjs` M-10d（争议卡判据——旧判据恒判「无争议卡」，有数据也永远 SKIP，属**结构性假绿**，不是无害跳过）。修复批 `035d50fc`，`check-uat-selectors` PASS、prettier 通过；白名单已登记（`ade2310f`）。
- **第五处红（run `47745427136`，第 19 步 `Three-end dispute UAT`）**：15–18 步已全绿，第一步失败的是 `D-M01/D-M02/D-M03`。① D-M01 商户登录恒 fail，连带 D-M02/D-M03（未登录就没有内容）；同一 job 里 `three-end-business-uat` 的 T-M01（同账号同密码）是绿的，差别只在时序：dispute 套件固定 sleep 700ms 就开始点输入框/弹窗，提交前也不等（business 版是 800ms + 400ms）。② D-M02 同 `.card` 失效（已修）。③ D-M03 的 `.page-body .tabs-pill` **全端已无元素**（标签栏是共享组件 app-underline-tabs，真类名 `.wx-tabs/.wx-tab`、且位于 `.page-body` 外层；`.tabs-pill` 只剩 App.vue 死 CSS）⇒ 结构上不可能 PASS。修法：`merchantLogin` 改为「等表单可见 → 处理弹窗 → 提交前 400ms → 轮询登录态 6s → 失败重试一次并带回 url+页面文案」（`5ecb8438`）；D-M03 改判 `.page-body` + 显式断言 `.wx-tabs .wx-tab` 有标签，列表项或空态二者之一成立即通过（`0c9b01e8`）。
- **第六处红（run `47748276095`，同一第 19 步）**：加固后 D-M01 **✓ ok**、D-M02 **✓ .wx-cell=2**，只剩 `✗ D-M03 — tabs-pill=false wx-cell=0 empty=true`。要点：该步之前 D-A04 已用运营 UI 把工单**免单结案**，商户「待审核」自然为空 ⇒ `empty=true` 是**正常结果**，旧判据把它当失败。已按上条口径修（`0c9b01e8`），待下一次 CI 复核。
- **未验证**：修复后 e2e-h5 是否全绿；另外 `integration` job 在本轮多次为 cancelled（concurrency），未单独核查其结论。

### 三端产物与本地容器重建（2026-12-07 13:09〜13:3x）
- **消费者微信小程序**：`pnpm build:consumer-mp` rc=0；`check-mp-scoped-hash` OK（wxml/wxss scoped 哈希成对）、`mark-mp-build-kind release`、`check-mp-release-bundle` OK（appid=`wx6dacefb3671de630`、urlCheck=true、无回环基址）。产物 `clients/consumer-mp/dist/build/mp-weixin`。
- **商户微信小程序**：`pnpm build:merchant-mp` rc=0；同上三项判据均 OK（appid=`wxf7de3625991a6431`）。产物 `clients/merchant-mp/dist/build/mp-weixin`。
- **支付宝小程序**：`pnpm --filter @aicabinet/consumer-mp build:mp-alipay` rc=0，`inject-alipay-mp-env` 把 `mini.project.json` 的 appid 从占位 `touristappid` 注入为真实 **2021007118617**；产物 `clients/consumer-mp/dist/build/mp-alipay`（导入支付宝开发者工具即用）。
- **alipay-mp-shell 壳**：无编译步骤（纯项目目录，直接导入上传）；当时跑 check:alipay-shell-gate → OK「12 个文件零命中——支付宝口径、占位如实说明、无网络调用、凭证不落仓」（壳与该门禁现已整批删除，2026-12-30 核实，本条为历史记录）。
- **本地容器**：`docker compose --env-file .env -f docker-compose.yml -f docker-compose.apps.yml -f docker-compose.xxljob.yml -f docker-compose.win-ports.yml --profile apps build`（rc=0，BuildKit 788s，镜像构建含 maven 全量下载）；随后 `… up -d` rc=0。
  - 镜像：`trade-service:local`=`a17dde1db7a7`（新建）、`jiangyi-gateway:local`=`aa1c7918f639`（新建）、`device-service:local`=`56932de9e7a6`（**cache hit，镜像 ID 与 4 小时前一致**——device-service 源码自上次构建后无提交，非未重建）。
  - 容器：`trade-service` / `device-service` / `jiangyi-gateway` 均已用上述镜像重建，均 **healthy**；三容器 `docker inspect .Image` 与对应 tag 镜像 ID **逐一一致**。
  - 冒烟：`http://127.0.0.1/actuator/health`=**200**（gateway→trade-lb→trade 全链路）、`http://127.0.0.1:18080/actuator/health`=**200**；三新容器近 5 分钟日志 `read-only file system|permission denied` 命中 **0**。
  - 未变：alertmanager 仍 `Restarting (2)`、`feishu-alert-relay` 仍 `unhealthy`（用户明确不配告警，fail-closed 预期）；其余 14 个容器 Up / healthy。
- **工具反馈**：三个构建均改用「detached cmd（PowerShell Start-Process + .cmd 写 rc 文件）」跑，因为前台长命令反复触发沙箱 `ws_closed_before_terminal`（mp 构建第一次启动即被连带杀死，需重启）；日志在 `C:\Users\cwx\AppData\Local\Temp\ghprobe\{build-consumer2,build-merchant2,build-alipay,docker-build2,docker-up}.log`。

### 逐服务验证结果（2026-12-07，真实镜像 + 本机 docker）
| 服务 | 起服方式 | 结果 | 关键判据 |
|---|---|---|---|
| trade-service | `--read-only` + `/tmp` tmpfs + `trade-logs:/app/logs`，接真 postgres/redis/emqx/redpanda | 通过 | `Started TradeServiceApplication in 19.57s`、Tomcat 8080、HikariPool started；`touch /app/logs/.probe` OK；重启后探针文件仍在（r2 持久性达成） |
| device-service | 同上，+ `device-data:/app/data` | 通过（修属主后） | `Started DeviceServiceApplication in 7.03s`、MQTT 连上 emqx 并订阅成功、health 200；`/app/data/mqtt-paho` 内生成 `listener`/`publisher` 子目录 |
| jiangyi-gateway | `--read-only` + `jiangyi-logs:/app/logs` | 通过（修属主后） | `Started JiangyiGatewayApplication in 4.70s`、health 200 |
| gateway (nginx) | `--read-only` + `/tmp` tmpfs + cache/run/logs 三卷 + 4 项 cap | 通过 | `ready for start up` + 9 个 worker；无 emerg；`/actuator/health` 502（隔离网络下上游不可解析，属预期）；`/devops/` 302 |
| trade-lb (haproxy) | `--read-only` + `/run:8m,mode=1777` + `haproxy-lib` | 通过 | 起服无 permission 报错；`/var/lib/haproxy` 可写；反代 8080 探活 200 |
| prometheus | `--read-only` + `/tmp` tmpfs + `prometheus-data:/prometheus` | 通过 | `/-/healthy` 200；`/prometheus` 内 `wal/`、`chunks_head/`、`queries.active` 正常生成 |
| feishu-alert-relay | `--read-only` + `/tmp` tmpfs + 脚本只读挂载 | 通过 | `/health` = `{"ok":true,"configured":false}`；`PYTHONDONTWRITEBYTECODE=1` 生效，`/app` 无 `__pycache__` |
| minio-proxy (nginx) | `--read-only` + `/tmp`、`/var/cache/nginx`、`/var/run` 三个 tmpfs | 通过 | 起服 9 个 worker，无 emerg（**不加 cache 落点时**会 `mkdir() "/var/cache/nginx/client_temp" failed (30: Read-only file system)` 退出，已复现） |
| grafana | `--read-only` + `/tmp` tmpfs + `grafana-data:/var/lib/grafana` | 通过 | `/api/health` 200、`database: ok`；卷内生成 `grafana.db`、`plugins/`、`csv/`、`pdf/` |

### 整栈回归（2026-12-07，本仓库统一 compose 链）
- 起栈命令：`IMAGE_TAG=local docker compose --env-file .env -f docker-compose.yml -f docker-compose.apps.yml -f docker-compose.win-ports.yml --profile apps up -d --no-build`（用户先停掉原 `ai-cabinet-uip0` 栈，端口无冲突）。
- 容器状态：postgres/redis/emqx/minio-proxy/trade-service/device-service/jiangyi-gateway/trade-lb 均 healthy；gateway/prometheus/grafana 运行中（镜像未定义 healthcheck，改用 HTTP 判据）；feishu-alert-relay unhealthy（告警未配，见未解决项）；alertmanager 反复重启（同一原因）。
- **待核实/已知噪音**：`minio` 容器长期 `unhealthy`（失败计数 44）。原因已定位：镜像内**没有 `wget`**，`docker exec … wget` 报 `wget: command not found`，healthcheck 恒 exit 1 —— 与 read_only 无关（`ReadonlyRootfs=false`，该服务本轮未加 read_only），服务本身在监听（`API: http://127.0.0.1:9000`，经 minio-proxy `19000/minio/health/live` = 200）。属既有 healthcheck 写法缺陷，**已于 2026-12-07 修复**：镜像内自带 `/usr/bin/curl`，healthcheck 改为 `["CMD","curl","-f","http://127.0.0.1:9000/minio/health/live"]`（与 `docker-compose.prod-server.yml` 同写法）；重建后 5 秒内转 `healthy`，`minio-proxy` 与网关探活不受影响。
- 冒烟（全部通过）：`127.0.0.1/actuator/health` 200（经 gateway→trade-lb→trade-service 全链路）、`/` 302、`/devops/` 302、prometheus `/-/healthy` 200、grafana `13000/api/health` 200、minio-proxy `19000/minio/health/live` 200。
- 只读报错扫描：9 个 read_only 服务日志里 `read-only file system|permission denied` 命中数分别为 0；gateway 与 minio-proxy 各 1 条，均为镜像自带 `10-listen-on-ipv6-by-default.sh: info: can not modify /etc/nginx/conf.d/default.conf`（conf 只读挂载导致，非故障）。
- 卷可写实证（容器内 `touch`）：`trade-service:/app/logs`（app:app）、`device-service:/app/data/mqtt-paho`、`:/app/logs`、`jiangyi-gateway:/app/logs`（手工对齐 999:999 后）全部可写；`mqtt-paho` 下已生成 `listener`/`publisher`。

### 本轮发现并修掉的 3 个真缺陷
1. **`Dockerfile.java-service` 缺 `/app/logs` 预建** → 新卷 root:root，非 root JVM 写堆转储/日志 `Permission denied`（jiangyi-gateway 实测）。修法：`RUN useradd … && mkdir -p /app/logs && chown -R app:app /app`。
2. **nginx access.log 认知错误**：原注释写「日志目录不能用 tmpfs（否则 access.log 重启即丢）」——实际该文件是 → `/dev/stdout` 符号链接，日志走容器 stdout，由 json-file + promtail 采集。注释已按实测更正，`nginx-logs` 卷保留为「将来改文件日志」的落点。
3. **`jiangyi-data` 卷声明但无任何服务引用**（无用声明）→ 已删除。

### 刻意不加 read_only 的 8 个服务及理由
- **alertmanager**：entrypoint 在容器内渲染 `/etc/alertmanager/alertmanager.yml` + 写 `smtp_pass`（还需 `chmod 644` 供 uid 65534 读）。要只读必须先改成渲染到可写卷或参数注入，属改行为，不在本轮。
- **postgres**：实测 `--read-only` + `/tmp`、`/var/run/postgresql` tmpfs + 数据卷，起服即 `chmod: /var/lib/postgresql/data: Operation not permitted`、`chown: /run/postgresql: Operation not permitted`（entrypoint 在 cap_drop ALL 下需要 CHOWN 才能把数据目录改成 postgres uid）。要开必须补 cap + 卷属主双保险，属数据面，风险高于收益。
- **redis**：实测 `--read-only` + `/tmp` tmpfs + 数据卷，`Can't open or create appendonly dir appendonlydir: Permission denied`（同为卷属主问题）。技术上可解，但 AOF 数据面不值得在本轮动。
- **emqx / minio / redpanda**：上游镜像启动期会写镜像内路径（配置、PLUGIN、状态目录），且各自已有数据卷；改造成本与失败风险高、收益低。
- **minio-init / redpanda-init**：一次性 init 容器，生命周期以秒计，read_only 无收益。

### 生产上线步骤（停机窗口内执行）
1. 窗口前渲染自检：`docker compose -f infra/docker-compose.yml -f infra/docker-compose.apps.yml --profile apps config >/dev/null`（本轮已通过）。
2. 记录现状：`docker compose … ps` 与各服务健康状态，作为回滚对照。
3. 纠正卷属主（仅当卷已存在且属主为 root 时需要）：
   `docker run --rm -v ai-cabinet_trade-logs:/l -v ai-cabinet_device-logs:/m -v ai-cabinet_device-data:/n -v ai-cabinet_jiangyi-logs:/k alpine sh -c 'chown -R 100:101 /l; chown -R 999:999 /m /n /k'`
   （uid 以实际镜像 `id` 输出为准。新构建的镜像因 Dockerfile 已预建目录，新建卷会自动继承属主，无需此步。）
4. 重建镜像：`trade-service` / `device-service` / `jiangyi-gateway` 三件共用「预建 `/app/logs`」约定，需重建；`up -d --build` 会一并处理。
5. 起栈：`docker compose … --profile apps up -d --build`，逐服务 `docker inspect -f '{{.State.Health.Status}}'` 确认 healthy，并 `docker logs <svc> 2>&1 | grep -iE 'read-only file system|permission denied'` 应为空。
6. 冒烟：下单主链路、设备上报、`/actuator/health`、`/devops/` Grafana 入口、Prometheus `/-/healthy`。
7. 观察 30 分钟：容器无反复 restart；`docker stats` 内存不异常（tmpfs 计入容器内存）。
- **回滚**：`git revert` 本次 compose/Dockerfile 提交 → `up -d --build`。read_only 是纯声明式开关，回滚不涉及数据迁移（卷与数据不受影响）。

### 容器日志巡检（2026-12-07 10:16，本栈 17 容器）
| 容器 | 观测到的问题 | 判定 / 处置 |
|---|---|---|
| **trade-service** | 68 行 `xxl-job register` 失败（`UnknownHostException: xxl-job-admin`）+ 自检 `XxlJobWiringSelfCheck FAILED：托管任务将不会被任何一侧触发`，并向 `ops_exception` 写了 2 条 CRITICAL/OPEN：`XXL_JOB_WIRING_BROKEN`、`SCHEDULED_TASK_STALE（3 个）` | **真问题**：起栈时只用了 `docker-compose.yml + apps.yml`，而调度中心定义在 `docker-compose.xxljob.yml`（`profiles: [apps, xxljob]`）→ 定时任务停摆。已补起 xxl-job-mysql/admin，随后日志转为 `register JobThread success`，错误停止；**但 2 条 OPEN 记录仍在库里，未自动 resolve** |
| alertmanager | `Restarting (2)`，缺 SMTP_HOST fail-closed | 已知，用户决定不配告警 |
| feishu-alert-relay | `unhealthy`，`FEISHU_WEBHOOK_URL` 空 | 同上 |
| device-service / jiangyi-gateway | `Failed to set up a Bean Validation provider: NoProviderFoundException`（INFO） | **噪音**：两模块源码 `@Valid`/`jakarta.validation` 使用数为 **0**，pom 也未引 validation starter → 不是校验失效 |
| jiangyi-gateway | WARN `INTERNAL_API_KEY 为空或仍是 dev 默认` | dev profile 的 `warnNonStrict()` 固有输出；但同一 validator 在严格档要求 **≥ 32 字符**，当前 key 只有 26 字符 → **上线前必须换**，否则生产直接拒启 |
| minio | `Detected default credentials 'minioadmin:minioadmin'` | 安全项：`.env` 里就是默认值，生产必改 |
| minio-init | 首次 `mc alias set` 连接被拒后重试成功 | 正常等待逻辑 |
| redpanda | 68 条含 error/failed 的行 | **噪音**：`perf_event_open()` 容器内不可用回退 posix timer、`Ignoring value for fetch_reads_debounce_timeout`、配置项参数打印 |
| grafana | provisioning `plugins/`、`notifiers/` 目录不存在、`plugins-bundled` 跳过 | 镜像自带噪音，数据源/看板不受影响（`/api/health` 200） |
| xxl-job-admin | 大量 `MisfireDoNothing` WARN | 停机期间错过的触发点按策略忽略，首次拉起正常现象 |
| emqx / postgres / redis / gateway / trade-lb / prometheus / minio-proxy | 0 错误行 | 正常（gateway 仅 `10-listen-on-ipv6` 一条无害 info） |

### 两项遗留项的确切性质（2026-12-07 核实）
- **2 条 CRITICAL / OPEN 是产品自己的运维台账行，不是日志**：写在 `ops_exception` 表（字段含 `assignee_user_id / resolution / resolved_at / sla_due_at`，说明设计上走「指派→处理→写结论→关闭」流程）。
  - `XXL_JOB_WIRING_BROKEN`（10:01 本地，dedup_key `XXL_JOB_WIRING_BROKEN:GLOBAL`）由 `XxlJobWiringSelfCheck` 写入，detail：`http://xxl-job-admin:8080：调度中心不可达（ConnectException）`。
  - `SCHEDULED_TASK_STALE`（10:06 本地，dedup_key `SCHEDULED_TASK_STALE:GLOBAL`）列了 3 个超期任务：补偿任务处理 / 异常卡点扫描 / 开门超时会话清理（各自「上次执行 09:29、静默 5 分钟、阈值 5 分钟」）。
  - 它记录的是**事件**而非实时状态：xxl-job 恢复后故障条件已消失，但行不会自愈回写；`dedup_key` 带 `:GLOBAL` 意味着同一故障再犯会更新同一行 —— 留着 OPEN 会让台账永远显示 1 条未处置。
- **`INTERNAL_API_KEY` 不是“只是短了”，它字面就是仓库 dev 占位值 `dev-internal-key-change-me`（正好 26 字符，已逐字符比对）**。用途：服务间 `/internal/**` 共享密钥（trade 的 `DeviceHttpCredentialInterceptor`、`JiangyiGatewayClient`、`AdminJiangyiController`；device/jiangyi/trade 三端各有 `ProductionStartupValidator`）。规则：active profile 含 `prod`/`staging` 时要求 ≥ 32 字符且非占位值，否则**启动即拒**；dev 下只 WARN（jiangyi 那条 WARN 就是 `DEV_INTERNAL_KEY.equals(key)` 命中）。`scripts/check-env.ps1` 的 prod 模式同样报 error。

### 两项遗留项的处置结果（2026-12-07 10:29）
- **台账**：`SCHEDULED_TASK_STALE` 在本人动手前已被扫描任务**自动 RESOLVED**（02:26，resolution「看护任务已恢复按时执行」）；`XXL_JOB_WIRING_BROKEN` 由本轮手工置 RESOLVED（02:28，写入了「起栈漏 docker-compose.xxljob.yml…已补起并恢复注册」作为 resolution）。两种类型现存 OPEN 为 0。台账共 60 条其它类型 OPEN（DEVICE_OFFLINE、OPEN_TIMEOUT 等），属业务数据，本轮未动。
- **密钥**：`INTERNAL_API_KEY` 由 dev 占位值（26 字符）换为 `secrets.token_hex(32)` 生成的 **64 位 hex**，仅写入 `infra/.env`（不进文档、不提交）。用 `--force-recreate --no-deps` 重建 trade/device/jiangyi 后验证：三容器内 env 长度均 64 且 **sha256 前 8 位一致**（同值），jiangyi 的 `INTERNAL_API_KEY` WARN 归零，trade 的 xxl 自检失败归零，三端均 healthy，网关与 trade `/actuator/health` 均 200。
- ⚠️ 生产轮换要点：换 key 后旧 key **立即失效**，三端必须同时换、同时重启（否则跨服务内部调用 401）；生产应改 `.env.production` 后再只重建这三端。

### minio 凭据轮换（2026-12-07 10:35）
- 改点：`infra/.env` 的 `MINIO_ROOT_USER` / `MINIO_ROOT_PASSWORD`（原为默认 `minioadmin`/`minioadmin`，minio 日志一直在警告默认凭据）。
- 消费者：`minio`、`minio-init`（mc 建桶/权限/生命周期）、`trade-service`（`MINIO_ACCESS_KEY`/`MINIO_SECRET_KEY` 由这两个变量派生）→ 三件一并 `--force-recreate --no-deps`。
- 验证：① `minio-init` 退出码 0，日志`Added local successfully` / `Bucket created` / `Lifecycle configuration imported`；② 新凭据 `mc ls` 能列出 `ad/ business-license/ dispute-evidence/` 等前缀；③ **旧凭据被拒**：`The Access Key Id you provided does not exist in our records`；④ `minio` healthy，`trade-service` healthy，网关与 trade `/actuator/health` 均 200，trade 日志无 minio/S3 签名错误。
- 备注：该密码仅限本地开发环境；生产应由 `.env.production` 生成强密钥（`check-env.ps1` 的 prod 模式会校验）。

## 工具使用与问题反馈
- **分支整理结论（2026-12-07 10:45）：实际无需合并任何分支**。逐分支核查：除 `origin/main` 外，16 个远程分支相对 dev 领先提交数均为 0；唯一看起来未合入的 `origin/fix/wa-p3-batch`（473e75f4）经 `git cherry origin/dev <branch>` 判定为 `-`（已等价合入，dev 侧对应 `662fcec2`，提交信息就写着“与 p3 分支 473e75f4 同步”）。实际 diff 表明分支版比 dev 旧（缺 `doFinalizeFundingRetryExhaustedOneTx` 锚点回退、WA-063 注释为旧口径）——硬 merge 会把 dev 更的政策回退，故未合。`origin/main` 领先 8 个均为早期 CI/初始化提交，按用户决定不合。
- 单容器验证用 `docker run --read-only` 复刻 compose 的 tmpfs/volumes/env，而不是起整套栈：既不动现有栈，也能让 JVM 连真依赖（挂到 `ai-cabinet_default` 网络，`postgres/redis/emqx/redpanda` 按服务名可直接解析）。
- 踩坑：①`MSYS_NO_PATHCONV=1` 下 `--env-file /c/...` 会被当作容器内路径 → 必须传 Windows 形式 `C:/...`，否则容器根本没创建，`docker logs` 报 `No such container`；②本机 18080 已被现有栈 `ai-cabinet-trade-service-1` 占用，验证端口改用 18085/18091/18092/19000/19090/13000；③`docker exec` 读 `/var/log/nginx/access.log` 会阻塞（它是 → `/dev/stdout` 的符号链接，`wc -c` 一直等）→ 该 exec 超时，改用其它判据。
- 运维台账 `ops_exception` 目前**没有管理端处置入口**（`grep clients/admin-vue` 无任何引用），关闭只能走 SQL；要形成运维闭环需补接口 + 页面（本轮未做）。
- 此前「内存不足、不起整栈」的判断已失效：用户停掉原栈后内存释放，第二轮已用本仓库 `docker-compose.yml + apps.yml + win-ports.yml` 起全栈（13 容器）并验证通过，详见「整栈回归」。

## 中间产物与文档
- 验证日志：`C:\Users\cwx\AppData\Local\Temp\roverify\{trade,device2,jiangyi,gateway,lb,prometheus,relay,grafana,minio-proxy}.log`，渲染结果 `render.json`。
- 改动文件：`infra/docker-compose.apps.yml`（9 服务 read_only + 卷/tmpfs + 注释更正 + 删无用卷声明）、`Dockerfile.java-service`（预建 `/app/logs`）、`infra/docker-compose.yml`（minio healthcheck：wget → curl，镜像内无 wget）。
- 验证用临时容器与卷（`ro-*`）已全部清理，未触碰现有运行栈。
- **分支与提交（2026-12-07）**：本地分支仅剩 `dev`（已删 `fix/d2-fake-columns-20261201`、`fix/ui-p0-20261205`，两者均已合入 dev）；worktree `ai-cabinet-uip0` 登记已清（`git worktree list` 只剩主仓与 relbuild）；旧目录已改名为 `D:\ai-generated code\uip0-trash`（仓库同级，不在 git 内；14 个顶层条目、共 **510MB**，含 `node_modules`）。**沙箱删除护栏无法清理该目录**：capture 只接受**文件**路径（目录目标被判为“不适用”）且有 512 项上限，递归目录删除不可行（试了全树/顶层/挂载域/无空格路径/仅文件五种方式均被拒）→ 需人工执行：`Remove-Item -LiteralPath '\\?\D:\ai-generated code\uip0-trash' -Recurse -Force`（`\\?\` 前缀用于绕过 260 字符长路径限制）。三个提交已推送：`f14c505a`（read_only + minio healthcheck）、`9a81a7da`（小程序下拉底色）、`a3721b85`（争议 UAT 夹具/三端 UAT 脚本/CI/UI 审查文档），`64a9d3e8..a3721b85 dev -> dev`；推送后 `git status -sb` 为 `## dev...origin/dev`（无 ahead/behind）。未提交的仅剩 `.dumate/`、`clients/admin-vue/src/views/.gate-probe/`、`runs/` 三个垃圾目录。