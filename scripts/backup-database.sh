#!/usr/bin/env bash
# AU-189（2026-10-18 批次 7）：Linux 服务器侧数据库备份（替代 backup-database.ps1 的生产职责）。
#
# ⚠️ 本仓现在有**两份** bash 备份脚本，语义不同（P3-r19-29，2026-11-12 实证）：
#   · scripts/backup-postgres.sh  ← **生产实际安装的那份**（cron 02:30，见
#     docs/production-launch-checklist.md）。平铺目录 + 内建同机 MinIO 流式副本（非异地）+
#     64KB 下限 + 失败/新鲜度告警（BACKUP_ALERT_CMD）。
#   · scripts/backup-database.sh  ← 本文件，AU-189 的通用实现：按时间戳分子目录、
#     1KB 下限、异地归档走外部 BACKUP_REMOTE_CMD 钩子。
# 改备份行为前先确认改的是**哪一份**——只改本文件不会影响生产（这是最容易踩的坑）。
# 若要收敛成一份，须先核对服务器 crontab 实际指哪个脚本，再删另一个并同步本文档。
# 旧 Windows 脚本三大缺陷（第三路审计 AU-189）：① Windows-only 与 Linux 生产错配；
# ② pg_dump 失败仅 Write-Warning 不查退出码 ⇒ 可能长期「零备份」而显示成功；
# ③ 'wal' 分支只打印配置提示。
#
# 本脚本纪律：
#   - 任何一步失败立即非零退出（set -Eeuo pipefail + 显式判据）；
#   - pg_dump 产物先落临时文件并验证非空/可 gzip，成功才挪到目标目录（原子换名）；
#   - MinIO/wal-g 归属部署侧配置（BACKUP_REMOTE_CMD 钩子），未配置时告警但不静默假装成功；
#   - cron 示例：10 2 * * * /opt/ai-cabinet/scripts/backup-database.sh >> /var/log/aicabinet-backup.log 2>&1
#
# 环境变量（均可被 env 覆盖；默认与 infra compose 对齐）：
#   PG_CONTAINER   容器名（默认 ai-cabinet-postgres-1）
#   PG_USER        数据库用户（默认 aicabinet）
#   PG_DB          数据库（默认 aicabinet）
#   BACKUP_DIR     备份目录（默认 /var/backups/aicabinet）
#   KEEP_DAYS      本地保留天数（默认 7）
#   BACKUP_REMOTE_CMD  远端归档钩子（可选；收到的参数 = 本地备份文件路径）
set -Eeuo pipefail
umask 077

PG_CONTAINER="${PG_CONTAINER:-ai-cabinet-postgres-1}"
PG_USER="${PG_USER:-aicabinet}"
PG_DB="${PG_DB:-aicabinet}"
BACKUP_DIR="${BACKUP_DIR:-/var/backups/aicabinet}"
KEEP_DAYS="${KEEP_DAYS:-7}"
BACKUP_REMOTE_CMD="${BACKUP_REMOTE_CMD:-}"
STATE_FILE="${STATE_FILE:-}"
STALE_HOURS="${STALE_HOURS:-30}"
ALERTED=0

STAMP="$(date +%Y%m%d-%H%M%S)"
TARGET_DIR="$BACKUP_DIR/$STAMP"
TMP_FILE="$TARGET_DIR/${PG_DB}.dump.tmp"
FINAL_FILE="$TARGET_DIR/${PG_DB}.dump"

log() { echo "[$(date '+%F %T')] $*"; }
die() { log "ERROR: $*"; exit 1; }
alert() {
  local level="$1"; shift
  local msg="$*"
  echo "[$(date '+%F %T')] ALERT[$level] $msg" >&2
  if [ -n "${BACKUP_ALERT_CMD:-}" ]; then
    # shellcheck disable=SC2086
    $BACKUP_ALERT_CMD "$level" "$msg" || echo "[$(date '+%F %T')] WARN: BACKUP_ALERT_CMD 执行失败" >&2
  fi
}
on_exit() {
  local code=$?
  if [ "$code" -ne 0 ] && [ "$ALERTED" -eq 0 ]; then
    alert CRITICAL "数据库备份失败（exit=$code，目录=$BACKUP_DIR）—— 本次没有完整异地备份"
  fi
  exit "$code"
}
trap on_exit EXIT

mkdir -p "$TARGET_DIR"
[ -n "$STATE_FILE" ] || STATE_FILE="$BACKUP_DIR/.last-success-epoch"
if [ -f "$STATE_FILE" ]; then
  LAST="$(cat "$STATE_FILE" 2>/dev/null || echo 0)"
  case "$LAST" in ''|*[!0-9]*) LAST=0 ;; esac
  if [ "$LAST" -gt 0 ]; then
    NOW_S="$(date +%s)"
    AGE_H=$(( (NOW_S - LAST) / 3600 ))
    if [ "$AGE_H" -gt "$STALE_HOURS" ]; then
      alert WARN "距上次完整备份已 ${AGE_H} 小时（阈值 ${STALE_HOURS}h）—— 请查前几日 cron 日志"
    fi
  fi
fi

log "pg_dump db=$PG_DB -> $FINAL_FILE"
# MA-448（2026-12-05）：DB_URL 直连优先（托管 PG 场景）。容器模式保留为默认回退。
if [ -n "${DB_URL:-}" ]; then
  command -v pg_dump >/dev/null 2>&1 || die "设了 DB_URL 但宿主无 pg_dump，无法直连备份"
  pg_dump "$DB_URL" -Fc --no-owner > "$TMP_FILE" \
    || die "pg_dump(DB_URL) exited non-zero —— 备份未生成（严禁吞错继续）"
else
  docker exec "$PG_CONTAINER" pg_dump -U "$PG_USER" -d "$PG_DB" -Fc --no-owner > "$TMP_FILE" \
    || die "pg_dump exited non-zero —— 备份未生成（严禁吞错继续）"
fi

SIZE="$(stat -c%s "$TMP_FILE" 2>/dev/null || stat -f%z "$TMP_FILE")"
[ "$SIZE" -ge 1024 ] || die "pg_dump 产物仅 ${SIZE} 字节，疑似空库/失败 —— 拒绝入库备份集"
# 完整性校验：旧写法 gzip -t 对 -Fc 产物恒失败又被 || true 吞掉，是死校验（假绿）。
# 改 pg_restore --list 解析归档目录，校验不过拒绝入库。
if [ -n "${DB_URL:-}" ]; then
  if command -v pg_restore >/dev/null 2>&1; then
    pg_restore --list "$TMP_FILE" >/dev/null || die "pg_restore --list 校验失败，dump 不可恢复 —— 拒绝入库备份集"
  else
    log "WARN: 宿主无 pg_restore，跳过 dump 完整性校验"
  fi
else
  docker exec -i "$PG_CONTAINER" pg_restore --list < "$TMP_FILE" >/dev/null \
    || die "pg_restore --list 校验失败，dump 不可恢复 —— 拒绝入库备份集"
fi
mv "$TMP_FILE" "$FINAL_FILE"
log "local backup ok size=${SIZE}B file=$FINAL_FILE"

if [ -n "$BACKUP_REMOTE_CMD" ]; then
  case "$BACKUP_REMOTE_CMD" in
    *[[:space:]]*) die "BACKUP_REMOTE_CMD 必须是单个脚本路径，不能带内联参数；请用包装脚本" ;;
  esac
  [ -f "$BACKUP_REMOTE_CMD" ] || die "远端归档钩子不存在: $BACKUP_REMOTE_CMD"
  log "remote archive: $BACKUP_REMOTE_CMD $FINAL_FILE"
  if [ -x "$BACKUP_REMOTE_CMD" ]; then
    "$BACKUP_REMOTE_CMD" "$FINAL_FILE" || die "远端归档失败（本地备份已保留，但异地副本缺失）"
  else
    log "WARN: 钩子不可执行，改用 /bin/bash 调用（部署链仍会尝试修正权限）"
    /bin/bash "$BACKUP_REMOTE_CMD" "$FINAL_FILE" || die "远端归档失败（本地备份已保留，但异地副本缺失）"
  fi
else
  ALERTED=1
  alert CRITICAL "BACKUP_REMOTE_CMD 未配置 —— 仅有本机副本，单机故障即备份全失"
  exit 1
fi

# 本地保留窗口：原子完成才清理，失败不影响本次备份有效性
find "$BACKUP_DIR" -maxdepth 1 -mindepth 1 -type d -name '20*' -mtime "+$KEEP_DAYS" -exec rm -rf {} + 2>/dev/null \
  || log "WARN: 旧备份清理失败（不影响本次备份）"

date +%s > "$STATE_FILE"
log "backup finished dir=$TARGET_DIR state=$STATE_FILE"
