# 自托管 Runner 硬化方案（P1-2 / 批次B）

现状（`infra/docker-compose.devops.yml` 的 `github-runner`）：挂载 `/var/run/docker.sock`
（读写，等价宿主机 root）+ 仓库根目录，注入 classic PAT（repo 作用域），常驻非 ephemeral。
任一 workflow 被污染（恶意 PR / 供应链脚本）即可接管宿主机并操作仓库。

已落地（配置层，不打断 CI）：
- `security_opt: no-new-privileges:true`
- `EPHEMERAL` 环境开关（默认 false，行为不变；开启前看下方注意事项）

## 分步根治（按顺序，每步单独验证 CI）

### 1. 触发面收敛（先做，零基础设施变更）
- 仓库 Settings → Actions：fork PR 需批准才跑；自托管 runner 只接 `dev`/受信分支的
  workflow（`runs-on` 标签已是 `self-hosted,linux,ai-cabinet`，核对 workflow 里
  `pull_request` 是否会落到自托管 runner——会则改云端 runner 或加分支条件）。
- 确认 runner 与业务/测试服务是否同机；同机时本步优先级最高。

### 2. PAT 最小化
- classic PAT（repo 全权）换 fine-grained PAT：仅本仓库、仅
  `Administration: read/write`（注册 runner 所需）+ `Metadata: read`，设短过期并轮换。
- 或 GitHub App：镜像 entrypoint 支持 `APP_ID`/`APP_PRIVATE_KEY`（与 ACCESS_TOKEN 互斥，
  见 compose 注释），App 私钥按 secret 挂载、权限只给 runner 注册。
- 注意：不要改传一次性 `RUNNER_TOKEN`（1 小时过期，2026-09-19 实测无限重启）。

### 3. docker.sock → socket-proxy
- 引入 `tecnativa/docker-socket-proxy`（先实测 digest 再钉版，登记
  `infra/image-digest-allowlist.json` 流程）：只开 CI 实际用到的 API
  （`CONTAINERS/IMAGES/NETWORKS/VOLUMES/POST` 按需，`EXEC` 默认关、确需再开）。
- runner 改 `DOCKER_HOST=tcp://docker-socket-proxy:2375`，去掉 sock 直挂；
  proxy 本身是唯一挂 sock 的容器且不跑任何 workflow 代码。
- 验证：全量 CI（构建镜像、起 compose 栈的 job）逐个过；`docker compose` 插件经
  proxy 的兼容性要实测，不行则退回并记录。

### 4. Ephemeral 一次性 runner
- `GITHUB_RUNNER_EPHEMERAL=true` + `restart: "no"` + 外部编排（宿主机计划任务/脚本）
  循环拉起新容器；工作目录卷每轮清理，防上一 job 残留污染下一 job。
- 前置：确认没有 job 依赖 runner 本地缓存的跨轮状态（Maven 仓库挂载是宿主机目录，
  不受影响；`runner_work` 卷可改为 tmpfs）。

### 5. 分机
- 终局：runner 独立机器/VM，不与业务数据、测试服同机；网络只出站到 GitHub 与镜像源。

## 未做及原因
- `cap_drop: ALL` / `read_only`：会打断构建工具链（写缓存、起子容器），未加。
- 直接切 ephemeral/socket-proxy：会改变 CI 运行方式，须在能看 CI 结果的窗口逐步切，
  本批只把开关与方案落仓。
