#!/usr/bin/env bash
# 生产一键部署：本地与 GitHub Actions deploy-prod workflow 共用同一条路径。
#
# 流程（2026-10-13 实战验证版）：
#   1. git archive HEAD 打源码归档（工作区未提交内容不会进部署，先检查干净）
#   2. scp 上传 → 服务器原地解包（目录 bind mount inode 不变，无需重建 gateway）
#   3. 清理 admin 陈旧哈希资产（解包不删文件，历次部署会积攒旧 js）
#   3b. [4/7] Flyway checksum 漂移对账 + [4b/7] 存量数据预检真扫目标库（红=中止，
#       见 scripts/devops/pre-deploy-data-precheck.sql，V660/V662/V668-V671）
#   4. 服务器现场按 SHA 构建 trade/device/jiangyi → 按副本数重建并逐个验镜像与健康
#   5. 重建 gateway/HAProxy → 验证 admin 与业务可达
#
# 铁律防护：
#   - 只动应用与网关，绝不重建 postgres/redis/minio（memory 铁律 69）
#   - 单文件 bind mount 改动必须 force-recreate，reload 无效（铁律家族）
#   - 工作区必须干净（archive 只打包 HEAD，脏工作区会造成「部署的不是你以为的代码」）
#
# 用法：
#   bash scripts/deploy-prod.sh                 # 部署本地 HEAD
#   DEPLOY_HOST=1.2.3.4 DEPLOY_USER=root bash ... # 覆盖目标（§09#52 规范入口；PROD_HOST/PROD_USER 亦兼容）
# 环境变量：DEPLOY_HOST / DEPLOY_USER（规范）/ PROD_HOST / PROD_USER（兼容别名）/ PROD_DIR / PROD_SSH_KEY / PROD_PORT
#           TRADE_REPLICAS / DEVICE_REPLICAS / JIANGYI_REPLICAS（默认 trade=2，其余 1）
#           trade 默认必须是 2：HAProxy 靠多副本才成立，缩成 1 则重启即中断、XXL 执行器只剩一个。
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

PROD_HOST_EXPLICIT="${PROD_HOST:-}"
PROD_USER_EXPLICIT="${PROD_USER:-}"
# §09#52（2026-12-06）：目标主机/账号改为 env 显式传入——DEPLOY_HOST/DEPLOY_USER 是规范入口
# （与既有 PROD_HOST/PROD_USER 等价，两者任传其一即可）。
# ⚠️ 内置默认 root@120.25.246.179 是**测试服务器**的凭据，**待轮换**：生产部署必须显式传
# DEPLOY_HOST/DEPLOY_USER（缺失时下方有醒目告警，不得把默认值当生产地址）；CI 侧应改用
# environment secret 注入。默认值轮换/下线只改下面两行。
PROD_HOST="${PROD_HOST:-${DEPLOY_HOST:-120.25.246.179}}"
PROD_USER="${PROD_USER:-${DEPLOY_USER:-root}}"
PROD_DIR="${PROD_DIR:-/data/apps/ai-cabinet}"
# 🔴 自托管 runner 的 job 环境可能**不带 HOME**（systemd 服务未注入），`set -u` 下 $HOME 会直接
# 报 `unbound variable`（2026-12-11 CI 实测：line 38）。用 passwd 兜底，再退 /root。
HOME_DIR="${HOME:-$(getent passwd "$(id -un)" 2>/dev/null | cut -d: -f6)}"
HOME_DIR="${HOME_DIR:-/root}"
PROD_SSH_KEY="${PROD_SSH_KEY:-$HOME_DIR/.ssh/aicabinet-prod.pem}"
PROD_SSH_KEY="${PROD_SSH_KEY/#\~/$HOME_DIR}"   # Actions 场景传 ~ 开头路径，变量内不会自动展开
PROD_PORT="${PROD_PORT:-22}"
TRADE_REPLICAS="${TRADE_REPLICAS:-2}"
DEVICE_REPLICAS="${DEVICE_REPLICAS:-2}"
JIANGYI_REPLICAS="${JIANGYI_REPLICAS:-1}"

if [ -z "$PROD_HOST_EXPLICIT" ] || [ -z "$PROD_USER_EXPLICIT" ]; then
  echo "⚠️ 使用内置默认目标 ${PROD_USER}@${PROD_HOST}（当前为测试服务器）。生产部署必须显式传 PROD_HOST/PROD_USER；生产口径定案前不得把默认值当生产地址。"
fi

# 注意：ssh 端口是小写 -p，scp 是大写 -P（scp -p=保留时间戳，端口会被当成本地文件）
SSH_OPTS=(-i "$PROD_SSH_KEY" -o ConnectTimeout=15 -o StrictHostKeyChecking=accept-new -o BatchMode=yes)
SSH_CMD=("$PROD_USER@$PROD_HOST")

# ── §09#51：服务器侧部署互斥 + §09#50：失败自动回滚（2026-12-06）──
# CI 的 concurrency 只串行 Actions 自己；人工部署与 CI 并发时，两个 SHA 会交替解包同一目录。
# 哨兵文件 $PROD_DIR/.deploying：部署开始置位，30 分钟内的新部署直接拒绝；超时视为
# 异常退出残留自动覆盖（自愈，不需要人工清）。哨兵由 EXIT trap 兜底释放（含 Ctrl-C/失败路径）。
DEPLOY_MUTEX=0    # 已持有互斥哨兵 → EXIT 时释放
DEPLOY_OK=0       # 部署完整走完 → 置 1；否则 EXIT 时尝试自动回滚
release_deploy_mutex() {
  [ "$DEPLOY_MUTEX" = "1" ] || return 0
  if ssh "${SSH_OPTS[@]}" -p "$PROD_PORT" "${SSH_CMD[0]}" "rm -f '$PROD_DIR/.deploying'" 2>/dev/null; then
    echo "✅ 部署互斥哨兵已释放（$PROD_DIR/.deploying）"
  else
    # fail-safe：清理失败不阻断退出；哨兵 30 分钟自动过期兜底
    echo "⚠️ 互斥哨兵 $PROD_DIR/.deploying 清理失败（30 分钟后自动过期；也可手动 rm）"
  fi
  return 0
}
rollback_on_failure() {
  [ "$DEPLOY_MUTEX" = "1" ] || return 0
  [ "$DEPLOY_OK" = "0" ] || return 0
  echo "⚠️ 部署中途失败：尝试自动回滚到上一版本（fail-safe：回滚失败只告警，不掩盖部署失败）…"
  # 回滚脚本内部刻意不用 set -e：每一步尽力而为，任何一步失败都继续后面的步骤。
  if ssh "${SSH_OPTS[@]}" -p "$PROD_PORT" "${SSH_CMD[0]}" bash -s -- "$PROD_DIR" << 'ROLLBACK'
set -uo pipefail
DIR="$1"
case "$DIR" in /data/apps/*) ;; *) echo "⚠️ 部署目录异常（$DIR），拒绝自动回滚"; exit 0 ;; esac
SNAP="$DIR.prev-deploy"
if [ -f "$DIR/.deploy-rollback-arm" ] && [ -d "$SNAP" ]; then
  # 形态校验：两边都必须像部署树，才允许 rm -rf 现树（防误删）
  if [ -d "$SNAP/infra" ] && [ -d "$DIR/infra" ]; then
    rm -rf "$DIR"
    mv "$SNAP" "$DIR"
    echo "✅ 已恢复部署前源码树（源码与 infra compose 链回到上一版本状态）"
  else
    echo "⚠️ 快照/现树形态校验不过（缺 infra/），拒绝 rm -rf；请人工核对 $SNAP"
  fi
else
  echo "（失败发生在解包/快照之前，服务器源码树未破坏，无需恢复）"
  rm -f "$DIR/.deploy-rollback-arm" 2>/dev/null || true
  exit 0
fi
PREV=""
[ -f "$DIR/.last-deployed-sha" ] && PREV="$(cat "$DIR/.last-deployed-sha")"
if [ -n "$PREV" ] && [ -d "$DIR/infra" ]; then
  echo "尝试用上一版本镜像重建应用容器（IMAGE_TAG=$PREV，best-effort）…"
  C=(docker compose -p ai-cabinet --env-file "$DIR/infra/.env.production"
    -f "$DIR/infra/docker-compose.yml" -f "$DIR/infra/docker-compose.apps.yml"
    -f "$DIR/infra/docker-compose.production.yml" -f "$DIR/infra/docker-compose.prod-server.yml"
    -f "$DIR/infra/docker-compose.xxljob.yml" --profile apps)
  if IMAGE_TAG="$PREV" "${C[@]}" up -d --no-deps --force-recreate trade-service device-service jiangyi-gateway trade-lb gateway; then
    echo "✅ 应用容器已回滚到上一版本镜像"
  else
    echo "⚠️ 容器回滚失败：请人工按本脚本尾部口径 B 处置（旧容器若仍在跑旧镜像，服务可能未断）"
  fi
else
  echo "⚠️ 未知上一版本 SHA（服务器无 .last-deployed-sha），容器未自动回滚；请人工确认在跑镜像版本"
fi
ROLLBACK
  then
    :
  else
    echo "⚠️ 自动回滚 SSH 执行失败：请人工按脚本尾部 A/B/C 口径处置（回滚失败不掩盖部署失败）"
  fi
  return 0
}
on_exit_cleanup() {
  [ -n "${APPLIED_TMP:-}" ] && rm -f "$APPLIED_TMP" 2>/dev/null
  rollback_on_failure
  release_deploy_mutex
  return 0
}
trap on_exit_cleanup EXIT

# WA-054：本地内容哈希。GNU coreutils 优先（Linux/Actions runner），macOS 回退 shasum。
# 两个都没有时输出空（调用方据此回退重新上传，fail-safe）。
sha256_of() {
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$1" | cut -d' ' -f1
  elif command -v shasum >/dev/null 2>&1; then
    shasum -a 256 "$1" | cut -d' ' -f1
  else
    return 1
  fi
}

echo "── [0/7] 前置检查 ──"
[ -f "$PROD_SSH_KEY" ] || { echo "❌ SSH 私钥不存在: $PROD_SSH_KEY"; exit 1; }
# AU-185：compose 链引用的每个 -f 文件必须已入库（2026-10-13 部署时 prod-server.yml
# 只存在于服务器，仓内缺失导致不可复现；现为入库文件，此处校验防回归）
for f in docker-compose.yml docker-compose.apps.yml docker-compose.production.yml docker-compose.prod-server.yml; do
  [ -f "infra/$f" ] || { echo "❌ compose 链文件缺失: infra/$f（deploy-prod.sh 引用了它）"; exit 1; }
done
DIRTY="$(git status --porcelain | grep -v '^??' || true)"
if [ -n "$DIRTY" ]; then
  echo "❌ 工作区有未提交改动（archive 只打包 HEAD，部署的会不是你看到的代码）："
  echo "$DIRTY"
  echo "   先 commit（或 stash）再部署。"
  exit 1
fi
# 未跟踪的新迁移/种子不在 git archive HEAD 里：上面的脏检查排除了 ??，
# 新写未 add 的 V*.sql 会被静默漏部署且脚本报干净（2026-12-29 修复）。
UNTRACKED_MIGRATIONS="$(git ls-files --others --exclude-standard -- \
  services/trade-service/src/main/resources/db/migration \
  services/trade-service/src/main/resources/db/seed || true)"
if [ -n "$UNTRACKED_MIGRATIONS" ]; then
  echo "❌ 存在未跟踪的迁移/种子文件（不会进 archive，部署将漏跑）："
  echo "$UNTRACKED_MIGRATIONS"
  echo "   先 git add + commit 再部署。"
  exit 1
fi
SHA="$(git rev-parse HEAD)"
SHA_SHORT="$(git rev-parse --short HEAD)"
# 本次 HEAD 期望的 Flyway 最高版本（migration+seed 两 locations 同源）：
# [6/7] 与库中水位严格比对，只验「有成功记录」验不出新迁移没跑。
FLYWAY_EXPECTED="$(git ls-tree -r --name-only HEAD -- \
    services/trade-service/src/main/resources/db/migration \
    services/trade-service/src/main/resources/db/seed \
  | sed -n 's|.*/V\([0-9][0-9.]*\)__.*|\1|p' | sort -t. -k1,1n -k2,2n | tail -1)"
[ -n "$FLYWAY_EXPECTED" ] || { echo "❌ HEAD 树内未找到 Flyway 迁移，无法校验期望水位"; exit 1; }
echo "Flyway 期望水位（HEAD 最高迁移）= V$FLYWAY_EXPECTED"
# 2026-12-12：CI 复用工作区（clean:false）后，checkout 若没把 HEAD 推到目标提交，
# `git archive HEAD` 会静默打包**上一个** SHA 并把它记进 .last-deployed-sha。
# 调用方显式传 DEPLOY_EXPECTED_SHA 时这里 fail-closed 断言二者一致（CI 传 gate 的 target_sha）。
EXPECTED_SHA="${DEPLOY_EXPECTED_SHA:-}"
if [ -n "$EXPECTED_SHA" ] && [ "$EXPECTED_SHA" != "$SHA" ]; then
  echo "❌ HEAD ($SHA) 与期望部署的提交 ($EXPECTED_SHA) 不一致：checkout 没有推进到目标提交。"
  echo "   拒绝部署——否则会把上一个 SHA 静默发到生产并记进 .last-deployed-sha。"
  exit 1
fi
echo "✅ 工作区干净，部署 HEAD = $SHA_SHORT ($SHA)"

echo "── [0b/7] 部署互斥（服务器哨兵，§09#51） ──"
ssh "${SSH_OPTS[@]}" -p "$PROD_PORT" "${SSH_CMD[0]}" bash -s -- "$PROD_DIR" "$SHA" << 'MUTEX'
set -euo pipefail
DIR="$1"; SHA="$2"
S="$DIR/.deploying"
if [ -f "$S" ]; then
  MTIME="$(stat -c %Y "$S" 2>/dev/null || echo 0)"
  AGE=$(( $(date +%s) - MTIME ))
  if [ "$AGE" -lt 1800 ]; then
    echo "❌ 已有部署在进行：哨兵 $S（持有者 SHA=$(cat "$S")，已开始 ${AGE}s）。"
    echo "   30 分钟内拒绝新部署；如确认是残留（上次部署已人工确认死亡）可 rm 后重试。"
    exit 3
  fi
  echo "⚠️ 哨兵 $S 已存在 ${AGE}s（>30 分钟），视为上次异常退出的残留，覆盖"
fi
printf '%s\n' "$SHA" > "$S"
echo "✅ 部署互斥哨兵已持有（$S）"
MUTEX
DEPLOY_MUTEX=1

echo "── [1/7] 打源码归档 ──"
TARBALL=".tmp/prod-src-${SHA}.tar.gz"
mkdir -p .tmp
git archive --format=tar.gz -o "$TARBALL" HEAD
echo "✅ $(du -h "$TARBALL" | cut -f1) → $TARBALL"

echo "── [2/7] 上传 ${PROD_HOST} ──"
# 2026-11-22：GitHub runner→服务器路由偶发劣化到 ~16KB/s（271MB 包 50 分钟只传 18%，
# deploy job 撞 50min 超时被取消，孤儿 scp 残留）。加「同 SHA 同大小⇒跳过上传」：
# 服务器已有完整同尺寸包（如人工从本机预传/上次部署残留完整包）时直接复用；
# 尺寸不符（半截包）则覆盖重传，fail-closed 不认残包。
# WA-054（2026-11-29）：同字节数 ≠ 同内容——人工预传极端场景可能同尺寸但内容损坏/被换。
# 「同 SHA 同大小」仍是跳过上传的前置；满足前置后**追加内容校验**：本地/远端各算 sha256，
# 一致才跳过；不一致或任一侧算不了哈希 ⇒ 回退重新上传覆盖（不 fail 整个部署——本地包由
# git archive 现打、重传总能得到真包，fail-safe 而非 fail-closed）。
LOCAL_SHA="$(sha256_of "$TARBALL" 2>/dev/null || true)"
# §09#58（2026-12-06）：`stat -c` 是 GNU 语法，macOS（BSD stat）不认 ⇒ 从 macOS 发部署直接挂。
# `wc -c <` 两端语义一致（BSD/GNU 都支持），输出空白统一剥掉再比较。
REMOTE_SIZE=$(ssh "${SSH_OPTS[@]}" -p "$PROD_PORT" "${SSH_CMD[0]}" "wc -c < /data/apps/prod-src-${SHA}.tar.gz 2>/dev/null | tr -d '[:space:]' || echo 0")
LOCAL_SIZE=$(wc -c < "$TARBALL" | tr -d '[:space:]')
SKIP_UPLOAD=0
if [ "$REMOTE_SIZE" = "$LOCAL_SIZE" ] && [ "$LOCAL_SIZE" != "0" ]; then
  if [ -z "$LOCAL_SHA" ]; then
    echo "⚠️ 本地无 sha256 工具（sha256sum/shasum），无法内容校验，回退重新上传"
  else
    REMOTE_SHA=$(ssh "${SSH_OPTS[@]}" -p "$PROD_PORT" "${SSH_CMD[0]}" \
      "sha256sum /data/apps/prod-src-${SHA}.tar.gz 2>/dev/null | cut -d' ' -f1 || true")
    if [ -z "$REMOTE_SHA" ]; then
      echo "⚠️ 服务器无法计算内容哈希（无 sha256sum 或文件不可读），回退重新上传"
    elif [ "$REMOTE_SHA" = "$LOCAL_SHA" ]; then
      echo "✅ 服务器已有同 SHA 同大小同内容（sha256=${LOCAL_SHA:0:12}…，${LOCAL_SIZE} 字节）的源码包，跳过上传"
      SKIP_UPLOAD=1
    else
      echo "⚠️ 服务器同尺寸包内容不符（本地 ${LOCAL_SHA:0:12}… / 远端 ${REMOTE_SHA:0:12}…），重新上传覆盖"
    fi
  fi
else
  echo "（尺寸不符：本地 ${LOCAL_SIZE} / 服务器 ${REMOTE_SIZE}）"
fi
if [ "$SKIP_UPLOAD" != "1" ]; then
  echo "上传 ${LOCAL_SIZE} 字节…"
  scp "${SSH_OPTS[@]}" -P "$PROD_PORT" "$TARBALL" "${SSH_CMD[0]}:/data/apps/prod-src-${SHA}.tar.gz"
  echo "✅ 上传完成"
fi

echo "── [3/7] 服务器解包 + 清理陈旧 admin 资产 ──"
ADMIN_REL="services/trade-service/src/main/resources/static/admin"
ssh "${SSH_OPTS[@]}" -p "$PROD_PORT" "${SSH_CMD[0]}" bash -s -- "$SHA" "$PROD_DIR" << 'REMOTE'
set -euo pipefail
SHA="$1"; DIR="$2"
cd "$DIR"
# §09#50（2026-12-06）：解包前先留**回滚快照**。cp -al 是硬链接拷贝——秒级、近零额外空间
# （部署期间只改源码/infra 文件，不动数据卷），失败时回滚 =「rm 现树 + mv 快照回来」。
# .deploy-rollback-arm 是回滚武装标记：本地 EXIT trap 据此判断失败是否发生在「已可能破坏
# 旧版」之后（上传/drift-check 失败时无标记 → 不做任何恢复动作）。
SNAP="$DIR.prev-deploy"
rm -rf "$SNAP"
cp -al "$DIR" "$SNAP"
rm -f "$SNAP/.deploying" "$SNAP/.deploy-rollback-arm"
touch "$DIR/.deploy-rollback-arm"
echo "✅ 回滚快照就绪：$SNAP（硬链接拷贝）"
tar -xzf "/data/apps/prod-src-${SHA}.tar.gz"
ADMIN_REL="services/trade-service/src/main/resources/static/admin"
tar -tzf "/data/apps/prod-src-${SHA}.tar.gz" "${ADMIN_REL}/" \
  | sed "s#^${ADMIN_REL}/##" | grep -v '^$' | sort > /tmp/admin-keep.txt
cd "$ADMIN_REL"
find . -type f | sed 's#^\./##' | sort > /tmp/admin-have.txt
STALE=$(comm -23 /tmp/admin-have.txt /tmp/admin-keep.txt | wc -l)
if [ "$STALE" -gt 0 ]; then
  comm -23 /tmp/admin-have.txt /tmp/admin-keep.txt | xargs -d '\n' rm -f
  echo "已清理 ${STALE} 个陈旧 admin 资产"
fi
rm -f /tmp/admin-keep.txt /tmp/admin-have.txt
echo "✅ 解包完成，admin 资产 $(find . -type f | wc -l) 个文件"
# 2026-10-14 教训：解包只叠加，上一版部署遗留的旧 .java/.sql 会进服务器编译
# （本次：要货下线删掉的旧测试文件让现场 mvn 编译挂）。按 tar 清单清理源码树残留。
# 2026-11-02 修：不要依赖 comm 的目录/排序；逐文件 grep -Fxq，兼容空格文件名。
# 🔴 2026-11-06 修：上面 admin 清理把 cwd 切到了 $ADMIN_REL 且**从没切回来** ⇒ 本段 find 在
#    static/admin 里找 services/clients/… 一颗都不命中（stderr 又被 2>/dev/null 吞掉），
#    于是「陈旧源码清理」自 10-14 加入以来一直静默空转：本次 23 个货道退场孤儿让现场 mvn 编译失败。
cd "$DIR"
tar -tzf "/data/apps/prod-src-${SHA}.tar.gz" | grep -v '/$' | grep -v '^$' | sort -u > /tmp/src-keep.txt
find services clients packages scripts edge proto -type f \( -name '*.java' -o -name '*.sql' -o -name '*.xml' -o -name '*.ts' -o -name '*.vue' -o -name '*.mjs' -o -name '*.py' \) -print0 2>/dev/null > /tmp/src-scan.bin
SRC_SCANNED=$(tr -cd '\0' < /tmp/src-scan.bin | wc -c)
# 扫到 0 个文件 = cwd/根目录写错，必须红：否则「清理干净」与「根本没扫」长得一模一样
if [ "$SRC_SCANNED" -eq 0 ]; then
  echo "❌ 源码树清理扫到 0 个文件（cwd=$(pwd)）——拒绝把空转当完成"
  exit 1
fi
SRC_STALE=0
while IFS= read -r -d '' f; do
  if grep -Fxq -- "$f" /tmp/src-keep.txt; then
    :
  else
    echo "陈旧源码: $f"
    rm -f -- "$f"
    SRC_STALE=$((SRC_STALE + 1))
  fi
done < /tmp/src-scan.bin
rm -f /tmp/src-keep.txt /tmp/src-scan.bin
[ "$SRC_STALE" -gt 0 ] && echo "已清理 ${SRC_STALE} 个陈旧源码文件（扫描 ${SRC_SCANNED} 个）"
echo "✅ 服务器源码就绪（扫描 ${SRC_SCANNED} 个源文件）"
# Windows 检出的 Git 工作区可能不保留 executable bit；服务器钩子必须可执行，且部署后自检。
chmod +x scripts/backup-database.sh scripts/backup-offsite-oss.sh
test -x scripts/backup-database.sh
test -x scripts/backup-offsite-oss.sh
echo "✅ 备份钩子可执行权限已校验"
REMOTE
echo "✅ 服务器源码就绪"

echo "── [4/7] Flyway checksum 漂移对账（红=中止）──"
# 为什么要这一步：`check:migration-immutable` 允许「带理由豁免」去改**已应用**的迁移，
# 而部署链此前没有任何 repair 环节 ⇒ 目标库 flyway_schema_history 存旧 checksum，
# 容器起来即 `Migration checksum mismatch ... Validate failed` 拒服。
# 2026-11-13 dev 库实测 8 条漂移（V165/182/200/201/217/459/465/479）就是这么来的。
#
# 分工：服务器只导出四列（凭据留在 postgres 容器自己的 env 里，不打印不落盘），
# 比对在本地仓内迁移文件上做——服务器既没有 node 也没有 JDK（现场构建全在 Docker 里），
# 而这里必须在 `compose build` **之前**判掉，不能让 19 分钟的构建白跑。
# 临时文件放仓内 .tmp/ 而不是 mktemp：Windows git-bash 的 mktemp 返回 /tmp/xxx，
# 被驱动成 C:/... 后收尾 rm 触发 safe-delete 的 "embedded drive prefix" 假红（铁律 89 家族），
# 且与 CODEBUDDY_SAFE_DELETE_ENABLED=0 的绕过在同一台机器上不稳定复现。
mkdir -p .tmp
APPLIED_TMP=".tmp/flyway-applied-$$.txt"
: > "$APPLIED_TMP"
# 临时文件清理由顶部统一 EXIT trap（on_exit_cleanup）承担，这里不再另设/清除 trap——
# 否则互斥哨兵释放与失败自动回滚（§09#50/#51）会在中段被 `trap - EXIT` 摘掉。
ssh "${SSH_OPTS[@]}" -p "$PROD_PORT" "${SSH_CMD[0]}" bash -s -- "$PROD_DIR" > "$APPLIED_TMP" << 'DRIFT'
set -euo pipefail
DIR="$1"
cd "$DIR"
C="docker compose -p ai-cabinet --env-file infra/.env.production -f infra/docker-compose.yml -f infra/docker-compose.apps.yml -f infra/docker-compose.production.yml -f infra/docker-compose.prod-server.yml -f infra/docker-compose.xxljob.yml --profile apps"
# SQL 里刻意不用任何单引号（heredoc + sh -c 双层引号嵌套是这里最容易踩的坑）：
# 用 where version is not null 直接排除 R__ 可重复迁移，NULL checksum 由 psql -tA 打成空串。
$C exec -T postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -At -F"|" -c "select installed_rank, version, type, checksum from flyway_schema_history where version is not null order by installed_rank"'
DRIFT
APPLIED_LINES=$(grep -c '|' "$APPLIED_TMP" || true)
if [ "${APPLIED_LINES:-0}" -lt 50 ]; then
  # 导出几乎为空 = 采集失败（库名/容器/compose 任一不对），绝不能当成"没有漂移"放行
  echo "❌ 目标库导出仅 ${APPLIED_LINES} 行，不足以判定漂移（fail-closed，中止部署）"
  exit 1
fi
if ! node scripts/flyway-drift-check.mjs --applied-file "$APPLIED_TMP"; then
  echo "❌ 目标库存在 checksum 漂移：先对该库执行 flyway repair"
  echo "   （scripts/devops/flyway-repair/README.md；🔴 locations 必须同时含 db/migration 与 db/seed，"
  echo "     只指 migration 会把 3 条已应用 R__ 种子误标成已删除），VALIDATE=PASS 后重跑本部署"
  exit 1
fi
rm -f "$APPLIED_TMP"
echo "✅ 目标库 checksum 与本次部署的迁移文件逐条一致"

echo "── [4b/7] 部署前存量数据预检（真扫目标库，红=中止）──"
# 2026-12-30 残留第 5 项：V660 唯一索引 / V662 sku 回填 / V669-V671 新 CHECK 与
# VALIDATE 此前只在迁移头注释里写「部署前扫描」，从未真扫，存量脏数据要到 trade
# 启动跑 Flyway 才失败（或 V662 静默写错品类快照）。这里在构建前真扫目标库：
# 脚本只读（READ ONLY 事务）、样本脱敏、阻断项 >0 非零退出。刻意不设跳过开关——
# 有 BLOCKER 先按脚本输出人工处置（合并双档/改号/订正脏值，脚本不自动修数据），
# 重跑预检 PASS 后再部署。SQL 从本地 HEAD 喂入（与刚解包的服务器树同源），
# 凭据留在 postgres 容器 env 内，与 [4/7] 同一通道。
PRECHECK_SQL="scripts/devops/pre-deploy-data-precheck.sql"
if ! git ls-files --error-unmatch "$PRECHECK_SQL" >/dev/null 2>&1; then
  echo "❌ 预检脚本 $PRECHECK_SQL 未被 git 跟踪（不会进部署包，本地与服务器口径会漂移）"
  echo "   先 git add + commit 再部署。"
  exit 1
fi
REMOTE_PRECHECK="cd '$PROD_DIR' && docker compose -p ai-cabinet --env-file infra/.env.production -f infra/docker-compose.yml -f infra/docker-compose.apps.yml -f infra/docker-compose.production.yml -f infra/docker-compose.prod-server.yml -f infra/docker-compose.xxljob.yml --profile apps exec -T postgres sh -c 'psql -U \"\$POSTGRES_USER\" -d \"\$POSTGRES_DB\" -v ON_ERROR_STOP=1'"
if ! ssh "${SSH_OPTS[@]}" -p "$PROD_PORT" "${SSH_CMD[0]}" "$REMOTE_PRECHECK" < "$PRECHECK_SQL"; then
  echo "❌ 部署前存量预检未通过（见上方 BLOCKER 样本）：禁止部署。"
  echo "   按 scripts/devops/pre-deploy-data-precheck.sql 头注释的处置路径人工处理，"
  echo "   重跑预检至 PRECHECK PASS 后再重新部署；不得跳过本步强行构建。"
  exit 1
fi
echo "✅ 部署前存量预检 PASS（WARN 如有，须在部署记录留痕）"

echo "── [5/7] 构建 SHA 镜像 + 按副本数重建应用 ──"
ssh "${SSH_OPTS[@]}" -p "$PROD_PORT" "${SSH_CMD[0]}" bash -s -- \
  "$PROD_DIR" "$SHA" "$TRADE_REPLICAS" "$DEVICE_REPLICAS" "$JIANGYI_REPLICAS" << 'REMOTE2'
set -euo pipefail
DIR="$1"; SHA="$2"; TRADE_REPLICAS="$3"; DEVICE_REPLICAS="$4"; JIANGYI_REPLICAS="$5"
cd "$DIR"
[ -f infra/docker-compose.prod-server.yml ] || { echo "❌ 服务器缺 infra/docker-compose.prod-server.yml（解包异常？）"; exit 1; }
sha256sum infra/docker-compose.yml infra/docker-compose.apps.yml infra/docker-compose.production.yml infra/docker-compose.prod-server.yml infra/docker-compose.xxljob.yml
bash scripts/check-prod-env-secrets.sh infra/.env.production
C=(docker compose -p ai-cabinet --env-file infra/.env.production
  -f infra/docker-compose.yml -f infra/docker-compose.apps.yml
  -f infra/docker-compose.production.yml -f infra/docker-compose.prod-server.yml
  -f infra/docker-compose.xxljob.yml --profile apps)
export IMAGE_TAG="$SHA"
# tar 解包会替换 bind-mount 文件 inode；监控容器必须重建才能挂到新规则/模板。
"${C[@]}" up -d --no-deps --force-recreate prometheus alertmanager 2>&1 | tail -3
"${C[@]}" build trade-service device-service jiangyi-gateway 2>&1 | tail -5

# ── A1 治因（2026-12-17）：trade-service 逐副本滚动替换 ─────────────────────
# 不能用 --force-recreate：compose v2 无原生滚动，会把 $TRADE_REPLICAS 个副本同时重建。
# 实测（2026-12-17 16:01 部署）：旧副本优雅退出会立即向调度中心 /api/registryRemove 摘除自身，
# 新副本 Spring 启动约 37s 后才重新注册 ⇒ 中间 ~45-65s「执行器地址列表为空」，
# 窗口内所有 cron 触发都是 trigger_code=500（当日累计 142 条）；admin 3.4.2 的
# JobRegistryHelper 在 registry/remove 时即时刷新内存地址表，所以只要任一时刻至少有 1 个
# 副本在线，FAILOVER 就会把触发路由到存活副本（不再出现空列表窗口）。
# TRADE_REPLICAS<=1 时无滚动余量，退化为单副本重建（窗口不可避免，靠重启补跑器兜底）。
roll_update_trade() {
  local init id old_id round i ok healthy_new is_old replaced
  local old_image_id="" old_image_ref="" rollback_tag="${SHA}-rollback" rollback_repo=""
  local -a ids initial_ids
  # 单副本无滚动余量（换哪个都清空地址表）；首次部署 / 副本数变更属少数场景，
  # 一律退回原来的整体 force-recreate（行为与改动前一致，靠 C 层补跑兜底）。
  if [ "$TRADE_REPLICAS" -le 1 ]; then
    "${C[@]}" up -d --no-deps --force-recreate --scale "trade-service=$TRADE_REPLICAS" trade-service 2>&1 | tail -3
    return 0
  fi
  # 按「初始容器 ID 快照」区分新旧，而不是按镜像 ID：纯配置/环境变量变更或重跑同一 SHA 时
  # 构建出的镜像 ID 可能与旧容器完全相同，按镜像 ID 会误判为「全是新副本」而跳过重建
  # （原 --force-recreate 在同样场景会重建并应用新配置 → 行为退化）。
  mapfile -t initial_ids < <("${C[@]}" ps -aq trade-service 2>/dev/null || true)
  if [ "${#initial_ids[@]}" -ne "$TRADE_REPLICAS" ]; then
    echo "  ↻ trade-service 现有副本数(${#initial_ids[@]}) 与目标($TRADE_REPLICAS) 不一致，退回整体重建"
    "${C[@]}" up -d --no-deps --force-recreate --scale "trade-service=$TRADE_REPLICAS" trade-service 2>&1 | tail -3
    return 0
  fi
  replaced=0
  for round in $(seq 1 "$TRADE_REPLICAS"); do
    old_id=""
    mapfile -t ids < <("${C[@]}" ps -aq trade-service 2>/dev/null || true)
    for id in "${ids[@]}"; do
      [ -n "$id" ] || continue
      for init in "${initial_ids[@]}"; do
        if [ "$id" = "$init" ]; then
          old_id="$id"
          break
        fi
      done
      [ -n "$old_id" ] && break
    done
    [ -n "$old_id" ] || break
    replaced=$((replaced + 1))
    # 首次替换前记下旧镜像 ID / 引用，供失败时回滚（旧容器随后会被 rm，无法原样恢复）。
    if [ -z "$old_image_id" ]; then
      old_image_id="$(docker inspect --format '{{.Image}}' "$old_id" 2>/dev/null || true)"
      old_image_ref="$(docker inspect --format '{{.Config.Image}}' "$old_id" 2>/dev/null || true)"
      rollback_repo="${old_image_ref%:*}"
      if [ -z "$rollback_repo" ] || [ "$rollback_repo" = "$old_image_ref" ]; then
        rollback_repo="ai-cabinet/trade-service"
      fi
    fi
    echo "  ↻ 滚动替换 trade-service 副本 $replaced/$TRADE_REPLICAS（旧容器 ${old_id:0:12}）"
    # 优雅停止：让执行器 destroy() 发 registryRemove（SIGKILL 会留死地址到 90s 心跳超时）
    docker stop -t 30 "$old_id" >/dev/null 2>&1 || true
    docker rm -f "$old_id" >/dev/null 2>&1 || true
    "${C[@]}" up -d --no-deps --no-recreate --scale "trade-service=$TRADE_REPLICAS" trade-service 2>&1 | tail -3
    ok=0
    for i in $(seq 1 40); do
      healthy_new=0
      mapfile -t ids < <("${C[@]}" ps -aq trade-service 2>/dev/null || true)
      for id in "${ids[@]}"; do
        is_old=0
        for init in "${initial_ids[@]}"; do
          if [ "$id" = "$init" ]; then
            is_old=1
            break
          fi
        done
        if [ "$is_old" -eq 0 ] \
          && [ "$(docker inspect --format '{{.State.Health.Status}}' "$id" 2>/dev/null || true)" = "healthy" ]; then
          healthy_new=$((healthy_new + 1))
        fi
      done
      if [ "$healthy_new" -ge "$replaced" ]; then ok=1; break; fi
      sleep 10
    done
    if [ "$ok" -ne 1 ]; then
      echo "❌ trade-service 滚动替换第 $replaced 个副本未在 400s 内 healthy"
      mapfile -t ids < <("${C[@]}" ps -aq trade-service 2>/dev/null || true)
      for id in "${ids[@]}"; do
        docker inspect --format '{{.Name}} image={{.Image}} health={{.State.Health.Status}}' "$id" || true
        docker logs "$id" --tail 20 2>&1 || true
      done
      # 替换失败回滚：用旧镜像 ID 打临时 tag，按同一 compose 配置把 trade-service 全量拉起为旧镜像，
      # 避免「trade 新旧混合 / device 仍是旧版」的半部署状态；回滚成功后脚本仍返回 1 中止部署。
      if [ -n "$old_image_id" ] \
        && docker tag "$old_image_id" "${rollback_repo}:${rollback_tag}" >/dev/null 2>&1; then
        echo "  ↩ 回滚 trade-service 到旧镜像 ${old_image_id:0:12}（${rollback_repo}:${rollback_tag}）"
        if IMAGE_TAG="$rollback_tag" "${C[@]}" up -d --no-deps --force-recreate \
            --scale "trade-service=$TRADE_REPLICAS" trade-service 2>&1 | tail -3; then
          echo "  ✅ trade-service 已回滚为旧镜像（部署中止，device-service 等未变更）"
        else
          echo "  ❌ trade-service 自动回滚失败，请人工执行：docker tag ${old_image_id} ${rollback_repo}:${rollback_tag} && IMAGE_TAG=${rollback_tag} docker compose up -d --no-deps --force-recreate trade-service"
        fi
      else
        echo "  ⚠️ 未取得可回滚的旧镜像，请人工检查 trade-service 状态"
      fi
      return 1
    fi
  done
  return 0
}
roll_update_trade

"${C[@]}" up -d --no-deps --force-recreate --scale "device-service=$DEVICE_REPLICAS" device-service 2>&1 | tail -3
# 2026-12-12：jiangyi-gateway 是**单实例**——Redis 单实例锁（TTL=30s / 续租 10s）+ 设备 WS 会话是
# JVM 本地态。直接 force-recreate 会让新容器在旧实例还没释放锁时启动 ⇒ 新实例 fail-loud 拒绝启动
# 并崩一次（2026-12-11 部署实测 RestartCount=1，设备 WS 连接随之掉线）。
# 先停、等旧容器真正退出，再等锁 TTL 过期，才起新实例。
"${C[@]}" stop jiangyi-gateway 2>&1 | tail -2
for i in $(seq 1 40); do
  [ -z "$("${C[@]}" ps -q jiangyi-gateway)" ] && break
  sleep 1
done
sleep 35
"${C[@]}" up -d --no-deps --force-recreate --scale "jiangyi-gateway=$JIANGYI_REPLICAS" jiangyi-gateway 2>&1 | tail -3
"${C[@]}" up -d --no-deps --force-recreate trade-lb 2>&1 | tail -3

# XXL-JOB 调度中心：生产必须存在。XXL_JOB_ENABLED=true 时内置 @Scheduled 会**无条件让位**，
# 调度中心起不来 = 全部托管任务静默停跑（shouldYieldToXxlJob 只看配置项，不探测 admin 可达性），
# 所以顺序不可颠倒：先起调度库并等 healthy，再起 admin。
# 刻意不加 --force-recreate：调度库/调度中心无版本变更时保持不动，
# 避免每次业务部署都重启调度中心（会导致在跑的任务被中断、执行器重连抖动）。
"${C[@]}" up -d --no-deps xxl-job-mysql 2>&1 | tail -3
"${C[@]}" up -d --no-deps xxl-job-admin 2>&1 | tail -3

wait_healthy() {
  local service="$1" expected="$2" image="$3"
  local i id actual expected_id all
  local -a ids
  if [ -n "$image" ]; then
    expected_id="$(docker image inspect "$image" --format '{{.Id}}')"
  else
    expected_id=""
  fi
  for i in $(seq 1 40); do
    mapfile -t ids < <("${C[@]}" ps -q "$service")
    if [ "${#ids[@]}" -eq "$expected" ]; then
      all=1
      for id in "${ids[@]}"; do
        actual="$(docker inspect --format '{{.Image}}' "$id")"
        if [ -n "$expected_id" ] && [ "$actual" != "$expected_id" ]; then all=0; fi
        if [ "$(docker inspect --format '{{.State.Health.Status}}' "$id")" != "healthy" ]; then all=0; fi
      done
      if [ "$all" -eq 1 ]; then
        echo "✅ $service ${expected}/${expected} healthy，镜像 $image"
        return 0
      fi
    fi
    sleep 10
  done
  echo "❌ $service 未在 400s 内达到 ${expected}/${expected} healthy 或镜像不匹配"
  mapfile -t ids < <("${C[@]}" ps -q "$service")
  for id in "${ids[@]}"; do
    docker inspect --format '{{.Name}} image={{.Image}} health={{.State.Health.Status}}' "$id"
    docker logs "$id" --tail 30 2>&1 || true
  done
  return 1
}

wait_healthy trade-service "$TRADE_REPLICAS" "ai-cabinet/trade-service:$SHA"
wait_healthy device-service "$DEVICE_REPLICAS" "ai-cabinet/device-service:$SHA"
wait_healthy jiangyi-gateway "$JIANGYI_REPLICAS" "ai-cabinet/jiangyi-gateway:$SHA"
wait_healthy trade-lb 1 "haproxy:2.9-alpine@sha256:3e29449a6beed63262e36104adf531b4e41b359f61937303f5ea8607987b3748"

# xxl-job-admin 镜像不自带 healthcheck（只有 mysql 有），只能用 HTTP 探针判就绪。
# ⚠️ 3.x 的 context-path 是 "/"，不能带 /xxl-job-admin 前缀（实测该路径 404；
# 与 docker-compose.apps.yml：admin-addresses 不带前缀是同一条约束）。
# 根路径 302 跳 /toLogin 即视为就绪，故用 2xx/3xx 匹配而非 curl -f。
wait_xxl_admin() {
  local i port code
  port="${XXL_JOB_ADMIN_PORT:-18090}"
  for i in $(seq 1 48); do
    code="$(curl -s -o /dev/null -w '%{http_code}' "http://127.0.0.1:${port}/" 2>/dev/null || echo 000)"
    case "$code" in
      2??|3??)
        echo "✅ xxl-job-admin ready（127.0.0.1:${port}，HTTP ${code}）"
        return 0
        ;;
    esac
    sleep 5
  done
  echo "❌ xxl-job-admin 未在 240s 内就绪（调度中心不可用时托管任务会全部让位停跑）"
  docker logs ai-cabinet-xxl-job-admin-1 --tail 40 2>&1 || true
  return 1
}

wait_healthy xxl-job-mysql 1 "mysql:8.0"
wait_xxl_admin

# XXL 排期种子同步（2026-12-29 验收 #2 治因）：seed 只挂 docker-entrypoint-initdb.d，
# 仅数据卷首次初始化执行；存量调度库新增排期（如 2026-12-24 A3 的 id 147-158）
# 不重跑就永不存在，而 XXL_JOB_ENABLED=true 时 @Scheduled 无条件让位 ⇒
# merchant-incident-alert-retry / payscore-order-reconcile 等新托管任务永不触发，
# 只剩超期看护在宽限期后报 NEVER_RUN。每次部署幂等重跑种子
# （ON DUPLICATE KEY UPDATE 不覆盖 trigger_status，运营手动停掉的 job 不会被悄悄启用），
# 并逐 handler 对账：种子里有、活库没有 ⇒ fail-loud 中止部署，不许带病上线。
# 本步骤由 scripts/check-deploy-compose-chain.mjs 规则 D 静态守护，摘除即门禁红。
sync_xxl_job_seed() {
  local seed="infra/xxl-job/seed_aicabinet_jobs.sql"
  [ -f "$seed" ] || { echo "❌ 缺 $seed（解包异常？）"; return 1; }
  # 密码只在容器内 env 展开（MYSQL_PWD 不进 argv），不打印不落盘；
  # --default-character-set=utf8mb4 不可省（P2-94，省了 job_desc 双重编码乱码）
  "${C[@]}" exec -T xxl-job-mysql sh -c \
    'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -uroot --default-character-set=utf8mb4 xxl_job' \
    < "$seed"
  local expected actual missing
  expected="$(grep -oE "'[A-Za-z][A-Za-z0-9]*Job'," "$seed" | tr -d "'," | sort -u)"
  actual="$("${C[@]}" exec -T xxl-job-mysql sh -c \
    'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -uroot --default-character-set=utf8mb4 -N -B xxl_job -e "SELECT executor_handler FROM xxl_job_info WHERE job_group = 10"' \
    | sort -u)"
  missing="$(comm -23 <(printf '%s\n' "$expected") <(printf '%s\n' "$actual"))"
  if [ -n "$missing" ]; then
    echo "❌ XXL 排期种子同步后活库仍缺 handler（托管任务将让位无触发）："
    printf '%s\n' "$missing"
    return 1
  fi
  echo "✅ XXL 排期种子已同步到存量调度库（$(printf '%s\n' "$expected" | wc -l) 个 handler 逐一对账齐全）"
}
sync_xxl_job_seed

wait_monitoring() {
  local i
  for i in $(seq 1 30); do
    if curl -fsS http://127.0.0.1:9090/devops/prometheus/-/ready >/dev/null 2>&1 \
      && curl -fsS http://127.0.0.1:9090/devops/prometheus/api/v1/rules | grep -q 'ScheduledTaskRecordedFailure' \
      && curl -fsS http://127.0.0.1:19093/-/ready >/dev/null 2>&1; then
      echo "✅ prometheus/alertmanager ready，ScheduledTaskRecordedFailure 已加载"
      return 0
    fi
    sleep 2
  done
  echo "❌ 监控栈未就绪或新告警规则未加载"
  docker logs ai-cabinet-prometheus-1 --tail 30 2>&1 || true
  docker logs ai-cabinet-alertmanager-1 --tail 30 2>&1 || true
  return 1
}
wait_monitoring
REMOTE2

echo "── [5b/7] recreate gateway（校验文件挂载）──"
# gateway 无 build；recreate 让新 conf、trade-lb 上游与 mp-verify 挂载生效。
ssh "${SSH_OPTS[@]}" -p "$PROD_PORT" "${SSH_CMD[0]}" bash -s -- "$PROD_DIR" << 'REMOTE4'
set -euo pipefail
DIR="$1"
cd "$DIR"
C=(docker compose -p ai-cabinet --env-file infra/.env.production
  -f infra/docker-compose.yml -f infra/docker-compose.apps.yml
  -f infra/docker-compose.production.yml -f infra/docker-compose.prod-server.yml
  -f infra/docker-compose.xxljob.yml --profile apps)
for f in infra/gateway/mp-verify/aHNmrbOhxm.txt infra/gateway/mp-verify/859bd3a9053ea8be5fbfae876b4a709f.html infra/gateway/trade-lb.cfg; do
  [ -f "$f" ] || { echo "❌ 网关文件缺失: $f"; exit 1; }
done
"${C[@]}" up -d --no-deps --force-recreate gateway 2>&1 | tail -3
echo "✅ gateway 已 recreate（新 conf/trade-lb/mp-verify 生效）"
REMOTE4
echo "✅ jiangyi-gateway 已重建"

echo "── [6/7] 部署后验证 ──"
ssh "${SSH_OPTS[@]}" -p "$PROD_PORT" "${SSH_CMD[0]}" bash -s -- "$PROD_DIR" "$SHA" "$FLYWAY_EXPECTED" << 'REMOTE3'
set -euo pipefail
DIR="$1"; SHA="$2"; FLYWAY_EXPECTED="$3" 
cd "$DIR"
# 2026-10-20 修正：宿主 nginx 接管 80/443（easygovm vhost）后，gateway 容器改发布在
# 127.0.0.1:8180——探针必须打 8180 直连 gateway，打 80 会被宿主 nginx 默认 server 404
# （当次部署实际成功，仅探针口径过时造成假失败）。
GW="http://127.0.0.1:8180"
IDX_JS=$(curl -sf "$GW/admin/" | grep -o 'index-[^"]*\.js' | head -1) || true
[ -n "$IDX_JS" ] || { echo "❌ $GW/admin/ 未返回 index.html"; exit 1; }
CODE=$(curl -s -o /dev/null -w '%{http_code}' "$GW/admin/assets/$IDX_JS")
[ "$CODE" = "200" ] || { echo "❌ admin 入口资产 $IDX_JS → $CODE"; exit 1; }
API=$(curl -s -o /dev/null -w '%{http_code}' "$GW/api/v2/auth/captcha")
[ "$API" = "200" ] || { echo "❌ 业务 API /auth/captcha → $API"; exit 1; }
# 校验文件探针（MA-362/365 巡检项）：/o/ 与根路径都必须 200 直出（404=微信可回查取消发布）
OTXT=$(curl -s -o /dev/null -w '%{http_code}' "$GW/o/aHNmrbOhxm.txt")
[ "$OTXT" = "200" ] || { echo "❌ 微信校验文件 /o/aHNmrbOhxm.txt → $OTXT"; exit 1; }
OHTML=$(curl -s -o /dev/null -w '%{http_code}' "$GW/859bd3a9053ea8be5fbfae876b4a709f.html")
[ "$OHTML" = "200" ] || { echo "❌ 支付宝校验文件（根路径）→ $OHTML"; exit 1; }
# jiangyi-gateway 探针带重试（Spring Boot 启动 30-60s；nginx upstream 未就绪=502/504）
JY=000
for i in $(seq 1 18); do
  JY=$(curl -s -o /dev/null -w '%{http_code}' -X POST -H 'Content-Type: application/json' -d '{}' "$GW/jiangyi/api/domainConfig/getConfigStatusByIdentifier" || echo 000)
  if [ "$JY" != "000" ] && [ "$JY" != "502" ] && [ "$JY" != "504" ]; then break; fi
  sleep 5
done
case "$JY" in
  200|400|401|403) : ;;  # 401=路由通、待设备 token（历史口径）
  *) echo "❌ jiangyi-gateway 探针 = $JY，最近日志："
     docker logs ai-cabinet-jiangyi-gateway-1 --tail 20 2>&1 | tail -10
     exit 1 ;;
esac
echo "✅ admin 入口 $IDX_JS = 200；业务 API = 200；校验文件 /o = $OTXT、根 = $OHTML；jiangyi 探针 = $JY"
# 部署证据（2026-12-29 补）：此前 [6/7] 只探 HTTP，Flyway 是否真跑到新水位、
# 容器实际镜像/健康只散在日志里，事后无法回答「V657-V659 应用了没、跑的哪个 SHA」。
# 这里回查 flyway_schema_history 水位与失败数（任一异常硬失败，触发自动回滚口径），
# 并把 SHA/时间/Flyway 水位/容器清单落 $DIR/.deploy-evidence.txt 供事后核对。
C="docker compose -p ai-cabinet --env-file infra/.env.production -f infra/docker-compose.yml -f infra/docker-compose.apps.yml -f infra/docker-compose.production.yml -f infra/docker-compose.prod-server.yml -f infra/docker-compose.xxljob.yml --profile apps"
FLYWAY_HEAD=$($C exec -T postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -At -F"|" -c "select version, success from flyway_schema_history where version is not null order by installed_rank desc limit 1"')
FLYWAY_FAILED=$($C exec -T postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -At -c "select count(*) from flyway_schema_history where success = false"')
[ -n "$FLYWAY_HEAD" ] || { echo "❌ flyway_schema_history 无版本记录（采集失败，fail-closed）"; exit 1; }
case "$FLYWAY_HEAD" in *"|t"|*"|true") : ;; *) echo "❌ Flyway 最新迁移未成功：$FLYWAY_HEAD"; exit 1 ;; esac
[ "$FLYWAY_FAILED" = "0" ] || { echo "❌ flyway_schema_history 存在 $FLYWAY_FAILED 条失败记录"; exit 1; }
FLYWAY_HEAD_VERSION="${FLYWAY_HEAD%%|*}"
[ "$FLYWAY_HEAD_VERSION" = "$FLYWAY_EXPECTED" ] || {
  echo "❌ Flyway 水位不一致：库中最新=V$FLYWAY_HEAD_VERSION，HEAD 期望=V$FLYWAY_EXPECTED（新迁移未应用或库超前于代码）"
  exit 1
}
# 逐版本硬证据（2026-12-30 补）：只验水位回答不了中间版本各自应用了没、何时应用的。
# 回查最近 10 条 version|success|installed_on 逐条落证据，断言每条 success 且含期望水位。
# 只读查询，不含敏感信息（无连接串/口令/业务数据）。
FLYWAY_RECENT=$($C exec -T postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -At -F"|" -c "select version, success, installed_on from flyway_schema_history where version is not null order by installed_rank desc limit 10"')
[ -n "$FLYWAY_RECENT" ] || { echo "❌ flyway_schema_history 最近版本回查为空（采集失败，fail-closed）"; exit 1; }
if grep -qvE '^[0-9][0-9.]*\|(t|true)\|' <<<"$FLYWAY_RECENT"; then
  echo "❌ Flyway 最近 10 条存在未成功或格式异常记录："
  printf '%s\n' "$FLYWAY_RECENT"
  exit 1
fi
grep -qE "^${FLYWAY_EXPECTED//./\\.}\|(t|true)\|" <<<"$FLYWAY_RECENT" || {
  echo "❌ Flyway 最近记录不含期望水位 V$FLYWAY_EXPECTED 的成功行"
  exit 1
}
{
  echo "sha=$SHA"
  echo "deployed_at_utc=$(date -u +%Y-%m-%dT%H:%M:%SZ)"
  echo "flyway_expected=$FLYWAY_EXPECTED"
  echo "flyway_head=$FLYWAY_HEAD"
  echo "flyway_failed=$FLYWAY_FAILED"
  echo "flyway_recent_version_success_installed_on:"
  printf '%s\n' "$FLYWAY_RECENT"
  echo "containers:"
  docker ps --filter name=ai-cabinet- --format '{{.Names}} {{.Image}} {{.Status}}'
} > "$DIR/.deploy-evidence.txt"
# 历史追加：.deploy-evidence.txt 每部署覆盖，事后查某次部署证据会被下一次冲掉
{ echo "---"; cat "$DIR/.deploy-evidence.txt"; } >> "$DIR/.deploy-evidence-history.txt"
echo "✅ 部署证据已落 $DIR/.deploy-evidence.txt："
cat "$DIR/.deploy-evidence.txt"
REMOTE3

echo "── [6b/7] 公网端到端探针（宿主 nginx 层，硬失败）──"
# 宿主 nginx vhost 自 2026-12-05 起入库：infra/gateway/host-nginx-cabinet.easygovm.com.conf
# （MA-446）。本段从 warn-only 改为**硬失败**：公网入口是用户实际访问的那一层，
# 它坏了却「部署成功」会让人误以为已经上线可用。
PUB="https://cabinet.easygovm.com"
PUB_HDR=$(curl -sI --max-time 15 "$PUB/o/aHNmrbOhxm.txt" 2>/dev/null || true)
PUB_CODE=$(curl -s -o /dev/null -w '%{http_code}' --max-time 15 "$PUB/o/aHNmrbOhxm.txt" || echo 000)
[ "$PUB_CODE" = "200" ] || { echo "❌ 公网 $PUB/o/aHNmrbOhxm.txt → $PUB_CODE（容器层已 200，宿主 nginx 层失败；核对 vhost）"; exit 1; }
# HSTS 缺失 = 浏览器可能退回不可升级的明文会话；版本号泄露 = 给攻击者省一步指纹识别。
echo "$PUB_HDR" | grep -qi '^strict-transport-security:' || { echo "❌ 公网缺 Strict-Transport-Security（vhost 未加载或安全头被删）"; exit 1; }
# CSP 分阶段强制（2026-12-25）：/admin/ 必须带强制 Content-Security-Policy（非 Report-Only）
# 且含 report-uri 落点；缺失 = 宿主 vhost 未更新到分阶段版本或 /admin/ location 被删。
PUB_ADMIN_HDR=$(curl -sI --max-time 15 "$PUB/admin/" 2>/dev/null || true)
echo "$PUB_ADMIN_HDR" | grep -qi '^content-security-policy:.*report-uri /api/csp-report' || { echo "❌ 公网 /admin/ 缺强制 Content-Security-Policy/report-uri（宿主 vhost 未同步分阶段 CSP）"; exit 1; }
if echo "$PUB_HDR" | grep -qi '^server: nginx/[0-9]'; then
  echo "❌ 公网响应泄露 nginx 版本（server_tokens 未关）"; exit 1
fi
echo "✅ 公网校验文件 = 200，HSTS 在位，server_tokens 已关"

# §09#50：所有健康检查/探针全绿后即视为部署成功——DEPLOY_OK 置 1 必须在 [7/7] 收尾**之前**，
# 这样 finalize（清快照）失败只告警，不会触发回滚把一次已成功的部署整个退回去。
DEPLOY_OK=1

echo "── [7/7] 完成 ──"
# §09#50：部署成功后收尾——清除回滚武装标记、丢弃上一版本快照、记录本次 SHA
# （.last-deployed-sha 供下次失败时自动回滚到「这一个」版本；文件随源码树一起被打进快照）。
ssh "${SSH_OPTS[@]}" -p "$PROD_PORT" "${SSH_CMD[0]}" bash -s -- "$PROD_DIR" "$SHA" << 'FINALIZE'
set -euo pipefail
DIR="$1"; SHA="$2"
rm -rf "$DIR.prev-deploy" "$DIR/.deploy-rollback-arm"
printf '%s\n' "$SHA" > "$DIR/.last-deployed-sha"
# 2026-12-12：清服务器源码归档——/data/apps 曾积到 15 个 prod-src-*.tar.gz 共 2.5G（脚本从不删）。
# 归档只是上传载体：回滚走 $DIR.prev-deploy 快照，同 SHA 重部署会重新上传，删掉不影响任何路径。
rm -f /data/apps/prod-src-*.tar.gz
echo "✅ 回滚快照已清理，.last-deployed-sha = ${SHA:0:12}；服务器源码归档已清"
FINALIZE
# 本地 .tmp 归档同样只在本轮用一次：成功即删，避免自托管 runner 工作区（clean:false 后不再被清）
# 每部署一次涨 ~270MB。
rm -f "$TARBALL" 2>/dev/null || true
echo "✅ 生产已部署 $SHA_SHORT；本地 .tmp 归档与服务器归档均已清理"
# 🔴 MA-318（2026-11-17）：旧文案写「git checkout <旧SHA> && 重新跑本脚本」是**错的**，
# 照做会在 §[4/7] 的 flyway-drift-check 直接红（库里已应用的新迁移在旧树里不存在，
# 报「applied not resolved locally」），而且本仓没有任何 down 迁移可回退 schema。
echo "   回滚（三选一，按是否含迁移决定）："
echo "   A. 仅代码回退（本次部署**没有**新迁移时）：git checkout <旧SHA> && bash $0"
echo "      —— drift-check 此时不会红，因为库与旧树的迁移集一致。"
echo "   B. 有新迁移：只回退**镜像**，库保持新水位（迁移只向前）："
echo "      docker compose -p ai-cabinet -f infra/docker-compose.yml -f infra/docker-compose.apps.yml \\"
echo "        -f infra/docker-compose.production.yml -f infra/docker-compose.prod-server.yml -f infra/docker-compose.xxljob.yml --profile apps"
echo "      up -d --no-deps trade-service   # 用上一个 tag 的镜像；新列/新索引对旧代码必须兼容"
echo "      前提：本次迁移是加列/加索引类（本仓约定），旧 jar 的 INSERT 不依赖它们。"
echo "   C. 破坏性迁移（改类型/删列/重建约束）无法向前兼容 ⇒ 只能恢复部署前快照："
echo "      pg_dump 已按每日 02:30 落盘（scripts/backup-postgres.sh），事故时按时间点位恢复；"
echo "      ⚠️ 恢复到点位会丢掉点位之后的业务数据，需与运营确认后再执行。"
# CI 证据入口：Actions 页面 Step Summary 直接可见本次 SHA 与服务器证据文件位置，
# 不必翻完整日志找 Flyway 水位（本地手动部署无此变量，自动跳过）。
if [ -n "${GITHUB_STEP_SUMMARY:-}" ]; then
  {
    echo "## deploy-prod evidence"
    echo "- SHA: $SHA"
    echo "- Server evidence file: $PROD_DIR/.deploy-evidence.txt (sha / deployed_at_utc / flyway_head / flyway_failed / containers; also printed in the [6/7] log)"
    echo "- Server last-deployed marker: $PROD_DIR/.last-deployed-sha"
  } >> "$GITHUB_STEP_SUMMARY"
fi
