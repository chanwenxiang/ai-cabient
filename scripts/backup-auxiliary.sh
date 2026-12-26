#!/usr/bin/env bash
# 2026-12-12（第二轮审查 MA-636）：PG 之外的「辅助数据」备份。
#
# 为什么需要：生产备份此前只覆盖 PostgreSQL。调度任务定义（xxl-job MySQL）、柜机录像与
# 备份桶（MinIO）、分布式锁/会话（Redis）、生产配置与密钥（微信支付私钥 / JWT / MinIO root 口令）
# 全都没有备份 ⇒ 宿主盘或实例故障时，PG 能从 OSS 恢复，但调度、对象、密钥不可恢复，
# 支付与调度要靠人工重配，长时间不可用。
#
# 覆盖：① xxl-job MySQL 全库 dump ② MinIO 桶镜像 ③ Redis RDB ④ 生产配置与密钥归档（chmod 600）
#       ⑤ xxl-job 日志保留（可选，默认 30 天，顺带压住 1.3G 的日志/binlog 增长）
#
# 纪律与 backup-postgres.sh 一致：
#   · set -euo pipefail，任何一步失败非零退出并走 alert()（不静默假绿）
#   · 产物先落 .tmp 再 mv；备份集按时间戳分目录；本地保留 KEEP_DAYS
#   · 异地归档走 BACKUP_REMOTE_CMD 钩子（签名：<cmd> <本地文件路径>）；未配置时 WARN 但保留本地
#   · cron 建议（错开 PG 的 02:10/02:30）：20 3 * * * cd /data/apps/ai-cabinet && bash scripts/backup-auxiliary.sh >> /var/log/aicabinet-backup.log 2>&1
set -euo pipefail
umask 077

# cron 未必 source 备份 env（/etc/cron.d 那条 PG 备份就是因此静默）⇒ 这里兜底整体 source：
# 异地归档钩子（BACKUP_REMOTE_CMD）依赖其中的 OSS 凭据，只抽两个变量会「找不到凭据」而失败。
# 放在变量默认值之前 ⇒ 显式传入的环境变量仍然优先。
if [ -r /etc/aicabinet-backup.env ]; then
  set -a
  # shellcheck disable=SC1091
  . /etc/aicabinet-backup.env
  set +a
fi

BACKUP_DIR="${BACKUP_DIR:-/data/backups-aux}"
KEEP_DAYS="${KEEP_DAYS:-7}"
XXL_CONTAINER="${XXL_CONTAINER:-ai-cabinet-xxl-job-mysql-1}"
XXL_DB="${XXL_DB:-xxl_job}"
XXL_LOG_KEEP_DAYS="${XXL_LOG_KEEP_DAYS:-30}"
MINIO_CONTAINER="${MINIO_CONTAINER:-ai-cabinet-minio-1}"
MINIO_BUCKETS="${MINIO_BUCKETS:-cabinet-videos}"
REDIS_CONTAINER="${REDIS_CONTAINER:-ai-cabinet-redis-1}"
CONFIG_PATHS="${CONFIG_PATHS:-/data/apps/ai-cabinet/infra/.env.production /data/apps/ai-cabinet/infra/gateway/grafana.htpasswd /data/apps/ai-cabinet/infra/docker/emqx/auth-bootstrap.production.csv /etc/aicabinet-backup.env}"
BACKUP_REMOTE_CMD="${BACKUP_REMOTE_CMD:-}"
REQUIRE_REMOTE="${REQUIRE_REMOTE:-false}"
ALERTED=0

# 异地归档钩子与告警钩子已随上面的 env source 就位（BACKUP_REMOTE_CMD / BACKUP_ALERT_CMD）。
log() { echo "[aux-backup $(date '+%F %T')] $*"; }

alert() {
  local level="$1"; shift
  local msg="$*"
  echo "[aux-backup $(date '+%F %T')] ALERT[$level] $msg" >&2
  if [ -n "${BACKUP_ALERT_CMD:-}" ]; then
    # shellcheck disable=SC2086
    "$BACKUP_ALERT_CMD" "$level" "$msg" || echo "[aux-backup] WARN: BACKUP_ALERT_CMD 执行失败" >&2
  fi
}

on_exit() {
  local code=$?
  if [ "$code" -ne 0 ] && [ "$ALERTED" -eq 0 ]; then
    alert CRITICAL "辅助数据备份失败（exit=$code，目录=$BACKUP_DIR）—— 本次没有完整备份集"
  fi
  exit "$code"
}
trap on_exit EXIT

mkdir -p "$BACKUP_DIR"
STAMP="$(date +%Y%m%d-%H%M%S)"
TARGET_DIR="$BACKUP_DIR/$STAMP"
mkdir -p "$TARGET_DIR"
log "target=$TARGET_DIR"

# ── ① xxl-job MySQL（调度任务定义 + 执行日志）──────────────────────────────
if docker inspect "$XXL_CONTAINER" >/dev/null 2>&1; then
  TMP="$TARGET_DIR/xxl-job.sql.gz.tmp"
  docker exec "$XXL_CONTAINER" sh -c \
    "mysqldump -uroot -p\"\$MYSQL_ROOT_PASSWORD\" --single-transaction --routines --events $XXL_DB" \
    | gzip -c > "$TMP"
  [ "$(wc -c < "$TMP")" -ge 1024 ] || { ALERTED=1; alert CRITICAL "xxl-job dump 产物过小，疑似失败"; exit 1; }
  gzip -t "$TMP" || { ALERTED=1; alert CRITICAL "xxl-job dump gzip 完整性校验失败"; exit 1; }
  mv "$TMP" "$TARGET_DIR/xxl-job.sql.gz"
  log "xxl-job dump ok ($(( $(wc -c < "$TARGET_DIR/xxl-job.sql.gz") / 1024 )) KB)"
else
  ALERTED=1
  alert CRITICAL "未发现 $XXL_CONTAINER —— 调度任务定义无备份"
  exit 1
fi

# ── ② MinIO 桶镜像 ────────────────────────────────────────────────────────
if docker inspect "$MINIO_CONTAINER" >/dev/null 2>&1; then
  docker exec "$MINIO_CONTAINER" sh -c '
    set -e
    mc alias set aux http://127.0.0.1:9000 "$MINIO_ROOT_USER" "$MINIO_ROOT_PASSWORD" >/dev/null
    rm -rf /tmp/aux-mirror && mkdir -p /tmp/aux-mirror
    for b in '"$MINIO_BUCKETS"'; do
      mc mirror --quiet "aux/$b" "/tmp/aux-mirror/$b"
    done'
  docker cp "$MINIO_CONTAINER":/tmp/aux-mirror "$TARGET_DIR/minio" >/dev/null
  docker exec "$MINIO_CONTAINER" sh -c 'rm -rf /tmp/aux-mirror' || true
  tar -czf "$TARGET_DIR/minio.tar.gz" -C "$TARGET_DIR" minio
  rm -rf "$TARGET_DIR/minio"
  log "minio mirror ok ($(( $(wc -c < "$TARGET_DIR/minio.tar.gz") / 1024 )) KB)"
else
  ALERTED=1
  alert CRITICAL "未发现 $MINIO_CONTAINER —— 柜机录像/备份桶无备份"
  exit 1
fi

# ── ③ Redis RDB（分布式锁 / 会话 / 幂等键）────────────────────────────────
if docker inspect "$REDIS_CONTAINER" >/dev/null 2>&1; then
  # 等 BGSAVE 真完成：旧写法只比 LASTSAVE 且超时不判失败，BGSAVE 卡住/失败时
  # 拷走的是旧 RDB 却报 ok。改看 INFO persistence（in_progress/status/last_save_time）。
  BGSAVE_START="$(date +%s)"
  docker exec "$REDIS_CONTAINER" sh -c 'redis-cli ${REDIS_PASSWORD:+-a "$REDIS_PASSWORD"} BGSAVE' >/dev/null
  BGSAVE_OK=0
  STATUS=""
  for _ in $(seq 1 60); do
    INFO="$(docker exec "$REDIS_CONTAINER" sh -c 'redis-cli ${REDIS_PASSWORD:+-a "$REDIS_PASSWORD"} INFO persistence' | tr -d '\r')"
    INPROG="$(printf '%s\n' "$INFO" | sed -n 's/^rdb_bgsave_in_progress://p')"
    STATUS="$(printf '%s\n' "$INFO" | sed -n 's/^rdb_last_bgsave_status://p')"
    LASTSAVE_T="$(printf '%s\n' "$INFO" | sed -n 's/^rdb_last_save_time://p')"
    if [ "$INPROG" = "0" ] && [ -n "$LASTSAVE_T" ] && [ "$LASTSAVE_T" -ge "$BGSAVE_START" ]; then
      [ "$STATUS" = "ok" ] && BGSAVE_OK=1
      break
    fi
    sleep 1
  done
  [ "$BGSAVE_OK" = "1" ] || { ALERTED=1; alert CRITICAL "Redis BGSAVE 未在 60s 内成功完成（status=${STATUS:-?}），拒绝把旧 RDB 当本次备份"; exit 1; }
  REDIS_DIR="$(docker exec "$REDIS_CONTAINER" sh -c 'redis-cli ${REDIS_PASSWORD:+-a "$REDIS_PASSWORD"} CONFIG GET dir' | tr -d '\r' | tail -1)"
  REDIS_FILE="$(docker exec "$REDIS_CONTAINER" sh -c 'redis-cli ${REDIS_PASSWORD:+-a "$REDIS_PASSWORD"} CONFIG GET dbfilename' | tr -d '\r' | tail -1)"
  docker cp "$REDIS_CONTAINER":"${REDIS_DIR%/}/$REDIS_FILE" "$TARGET_DIR/redis-dump.rdb" >/dev/null
  [ -s "$TARGET_DIR/redis-dump.rdb" ] || { ALERTED=1; alert CRITICAL "Redis RDB 为空"; exit 1; }
  log "redis rdb ok ($(( $(wc -c < "$TARGET_DIR/redis-dump.rdb") / 1024 )) KB)"
else
  ALERTED=1
  alert CRITICAL "未发现 $REDIS_CONTAINER —— 锁/会话无备份"
  exit 1
fi

# ── ④ 生产配置与密钥（只列文件名，不打印内容；产物 600）────────────────────
# 🔴 2026-12-12 用户拍板：密钥归档**只留本机、不上传**（默认 SECRETS_UPLOAD_MODE=local）。
#   为什么默认不上传（哪怕加密后）：解密私钥目前还在本机 ⇒ 密文上传到 OSS 后，
#   宿主机一旦故障私钥同亡，异地那份**解不开**＝「看起来有副本、实际恢复不了」的假保障，
#   只多了暴露面。等私钥存到服务器外（密码管理器/离线介质）再切 encrypted。
#   切法：cron 里加 SECRETS_UPLOAD_MODE=encrypted（或写进 /etc/aicabinet-backup.env）。
#   encrypted 模式要求 /etc/aicabinet-backup-gpg.pub 可读且装了 gpg，否则退回只留本机并告警。
SECRETS_UPLOAD_MODE="${SECRETS_UPLOAD_MODE:-local}"
SECRETS_GPG_PUBKEY="${SECRETS_GPG_PUBKEY:-/etc/aicabinet-backup-gpg.pub}"
SECRETS_CIPHER=""
EXISTING=""
MISSING=""
for p in $CONFIG_PATHS; do
  if [ -f "$p" ]; then EXISTING="$EXISTING $p"; else MISSING="$MISSING $p"; fi
done
# 此前只有「全部不存在」才失败：关键配置改名/移走时其余文件照常打包报绿，
# 密钥备份悄悄缺最关键一份。逐个点名告警（不直接失败：个别路径可合法缺席）。
if [ -n "$MISSING" ]; then
  alert WARN "配置/密钥路径缺失，未纳入备份:$MISSING"
fi
if [ -n "$EXISTING" ]; then
  tar -czf "$TARGET_DIR/config-secrets.tar.gz" $EXISTING
  chmod 600 "$TARGET_DIR/config-secrets.tar.gz"
  log "config/secrets archived ($(echo $EXISTING | wc -w) 个文件，权限 600)"
  if [ "$SECRETS_UPLOAD_MODE" = "encrypted" ]; then
    if [ -r "$SECRETS_GPG_PUBKEY" ] && command -v gpg >/dev/null 2>&1; then
      if gpg --batch --yes --trust-model always --recipient-file "$SECRETS_GPG_PUBKEY" \
          --encrypt -o "$TARGET_DIR/config-secrets.tar.gz.gpg" "$TARGET_DIR/config-secrets.tar.gz"; then
        chmod 600 "$TARGET_DIR/config-secrets.tar.gz.gpg"
        SECRETS_CIPHER="config-secrets.tar.gz.gpg"
        log "secrets encrypted with $SECRETS_GPG_PUBKEY（密文随包上传，明文仅留本机）"
      else
        alert WARN "密钥加密失败 —— 本次密钥只留本机、不上传"
      fi
    else
      alert WARN "SECRETS_UPLOAD_MODE=encrypted 但缺 $SECRETS_GPG_PUBKEY 或未安装 gpg —— 密钥只留本机"
    fi
  else
    log "secrets: SECRETS_UPLOAD_MODE=$SECRETS_UPLOAD_MODE —— 密钥只留本机（明文 600，不上传、不加密）"
  fi
else
  ALERTED=1
  alert CRITICAL "配置/密钥路径全部不存在（$CONFIG_PATHS）—— 密钥无备份"
  exit 1
fi

# ── ⑤ xxl-job 日志保留：不在本脚本里做 ────────────────────────────────────
# xxl_job_log 是第三方调度库（xxl-job 自带 MySQL）的表，不在本仓「活表声明集」内，
# check-script-table-set 门禁对脚本里的 DELETE fail-closed ⇒ 日志保留改由**服务器侧独立 cron** 执行
# （见 docs/module-audit/ISSUES.md MA-636 的服务器动作记录），本脚本只做备份。

# ── 异地归档 ───────────────────────────────────────────────────────────────
# 上传包**永远排除明文** config-secrets.tar.gz（含微信支付私钥 / JWT / MinIO root 口令）；
# 只有加密后的 config-secrets.tar.gz.gpg 才随包上传（没有密文时，异地就不含密钥）。
ARCHIVE="$BACKUP_DIR/aux-$STAMP.tar.gz"
tar -czf "$ARCHIVE" -C "$BACKUP_DIR" --exclude="$STAMP/config-secrets.tar.gz" "$STAMP"
tar -tzf "$ARCHIVE" >/dev/null || { ALERTED=1; alert CRITICAL "辅助备份归档 tar 完整性校验失败"; exit 1; }
chmod 600 "$ARCHIVE"
if [ -n "$SECRETS_CIPHER" ]; then
  log "secrets: 明文仅留本机 $TARGET_DIR/config-secrets.tar.gz；密文 $SECRETS_CIPHER 随包上传"
else
  log "secrets kept local only: $TARGET_DIR/config-secrets.tar.gz（本次无密文，异地不含密钥）"
fi
if [ -n "$BACKUP_REMOTE_CMD" ] && [ -f "$BACKUP_REMOTE_CMD" ]; then
  if [ -x "$BACKUP_REMOTE_CMD" ]; then
    "$BACKUP_REMOTE_CMD" "$ARCHIVE" || { ALERTED=1; alert CRITICAL "异地归档失败（本地备份已保留）"; exit 1; }
  else
    /bin/bash "$BACKUP_REMOTE_CMD" "$ARCHIVE" || { ALERTED=1; alert CRITICAL "异地归档失败（本地备份已保留）"; exit 1; }
  fi
  log "remote archive ok: $BACKUP_REMOTE_CMD $ARCHIVE"
elif [ "$REQUIRE_REMOTE" = "true" ]; then
  ALERTED=1
  alert CRITICAL "BACKUP_REMOTE_CMD 未配置 —— 仅有本机副本"
  exit 1
else
  alert WARN "BACKUP_REMOTE_CMD 未配置 —— 辅助备份只有本机副本（REQUIRE_REMOTE=true 可升级为失败）"
fi

# 本地保留窗口（原子完成才清理）
find "$BACKUP_DIR" -maxdepth 1 -mindepth 1 -type d -name '20*' -mtime "+$KEEP_DAYS" -exec rm -rf {} + 2>/dev/null \
  || log "WARN: 旧备份集清理失败（不影响本次备份）"
find "$BACKUP_DIR" -maxdepth 1 -type f -name 'aux-*.tar.gz' -mtime "+$KEEP_DAYS" -delete 2>/dev/null || true

log "finished dir=$TARGET_DIR archive=$ARCHIVE"
