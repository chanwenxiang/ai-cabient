#!/usr/bin/env bash
# 生产/测试环境 PostgreSQL 定时备份（pg_dump 自定义格式）。
#
# 用法：
#   bash scripts/backup-postgres.sh                 # 默认写 /data/backups，保留 7 天
#   BACKUP_DIR=/data/backups KEEP_DAYS=14 bash ...  # 覆盖
#
# 约定：
#   · 容器名可用 PG_CONTAINER 覆盖（默认 ai-cabinet-postgres-1）
#   · 先写 .tmp 再 mv：避免 dump 中途失败留下半个文件被当成可用备份
#   · 文件小于 64KB 视为异常（空库也应有 schema），保留 .tmp 并退出非零
#   · 同机 MinIO 副本（**非异地**）：检测到同机 MinIO 容器时自动流式上传（mc pipe），失败退出非零；
#     真正的异地归档不在本脚本里（配外部 BACKUP_REMOTE_CMD 或另一台机器）；
#     MINIO_CONTAINER / MINIO_BUCKET / OFFSITE_KEEP_DAYS 可覆盖
#
# P2-r19-28（2026-11-12）备份告警与新鲜度：
#   此前本脚本失败只写 stderr ⇒ cron 若没配 MAILTO，失败就是**完全静默**。
#   连续失败 7 天后旧备份被 retention 清空，结果是「零备份」而无人知晓——
#   这是最贵的假绿（比没备份更危险，因为所有人都以为有）。
#   现在：
#     · 任何非零退出都走 alert()，默认打印 stderr，配 BACKUP_ALERT_CMD 即接告警通道
#       （钩子签名：<cmd> <LEVEL> <MESSAGE>；钩子自身失败不影响备份结论）
#     · 每次成功写 .last-success-epoch；开场若距上次成功超过 STALE_HOURS（默认 30h，
#       容忍「晚点跑」不误报），先发 WARN —— 让「昨天就没成功」在今晚失败前就被看见
set -euo pipefail
# dump 含手机号/订单等全量业务数据：产物默认 600、目录新建 700（此前靠宿主 umask，
# 常见 022 ⇒ 备份文件全机可读）。2026-12-26 第18轮审查。
umask 077

PG_CONTAINER="${PG_CONTAINER:-ai-cabinet-postgres-1}"
PG_USER="${PG_USER:-aicabinet}"
PG_DB="${PG_DB:-aicabinet}"
BACKUP_DIR="${BACKUP_DIR:-/data/backups}"
KEEP_DAYS="${KEEP_DAYS:-7}"
MIN_BYTES=$((64 * 1024))
MINIO_CONTAINER="${MINIO_CONTAINER:-ai-cabinet-minio-1}"
MINIO_BUCKET="${MINIO_BUCKET:-db-backups}"
OFFSITE_KEEP_DAYS="${OFFSITE_KEEP_DAYS:-30}"
STATE_FILE="${STATE_FILE:-}"
STALE_HOURS="${STALE_HOURS:-30}"
ALERTED=0

# 2026-12-12：/etc/cron.d 那条备份任务没有 source 备份 env（root crontab 那条有）
# ⇒ BACKUP_ALERT_CMD 为空、失败只写日志无人知晓；7 天 retention 清空后就是「零备份」。
# 这里只从 env 文件取告警钩子，不覆盖本脚本其它变量（cron 显式传参优先）。
if [ -z "${BACKUP_ALERT_CMD:-}" ] && [ -r /etc/aicabinet-backup.env ]; then
  BACKUP_ALERT_CMD="$(sed -n 's/^[[:space:]]*\(export[[:space:]]\+\)\?BACKUP_ALERT_CMD=//p' /etc/aicabinet-backup.env \
    | tail -n1 | sed -e 's/^"\(.*\)"$/\1/' -e "s/^'\(.*\)'\$/\1/")"
  export BACKUP_ALERT_CMD
fi
# 异地钩子同理：此前本脚本根本不读 BACKUP_REMOTE_CMD，env 里配了异地也静默不传
# （只有 backup-database.sh 那条 cron 在传），运维以为双份落地实则单份。
if [ -z "${BACKUP_REMOTE_CMD:-}" ] && [ -r /etc/aicabinet-backup.env ]; then
  BACKUP_REMOTE_CMD="$(sed -n 's/^[[:space:]]*\(export[[:space:]]\+\)\?BACKUP_REMOTE_CMD=//p' /etc/aicabinet-backup.env \
    | tail -n1 | sed -e 's/^"\(.*\)"$/\1/' -e "s/^'\(.*\)'\$/\1/")"
  export BACKUP_REMOTE_CMD
fi

# 告警出口：默认只写 stderr（cron 有 MAILTO 时会邮件）；配了钩子就交给平台。
# 钩子失败**不**改变备份结论——监控链路不通不应掩盖「备份本身成没成」。
alert() {
  local level="$1"; shift
  local msg="$*"
  echo "[backup] ALERT[$level] $msg" >&2
  if [ -n "${BACKUP_ALERT_CMD:-}" ]; then
    # shellcheck disable=SC2086
    "$BACKUP_ALERT_CMD" "$level" "$msg" || echo "[backup] WARN: BACKUP_ALERT_CMD 执行失败" >&2
  fi
}

on_exit() {
  local code=$?
  if [ "$code" -ne 0 ] && [ "$ALERTED" -eq 0 ]; then
    alert CRITICAL "数据库备份失败（exit=$code，目录=$BACKUP_DIR）—— 本次没有可用备份"
  fi
  exit "$code"
}
trap on_exit EXIT

mkdir -p "$BACKUP_DIR"
[ -n "$STATE_FILE" ] || STATE_FILE="$BACKUP_DIR/.last-success-epoch"

# 开场新鲜度检查：昨晚就没成功的话，今晚失败前先叫一声。
if [ -f "$STATE_FILE" ]; then
  LAST="$(cat "$STATE_FILE" 2>/dev/null || echo 0)"
  case "$LAST" in ''|*[!0-9]*) LAST=0 ;; esac
  if [ "$LAST" -gt 0 ]; then
    NOW_S="$(date +%s)"
    AGE_H=$(( (NOW_S - LAST) / 3600 ))
    if [ "$AGE_H" -gt "$STALE_HOURS" ]; then
      ALERTED=1
      alert WARN "距上次成功备份已 ${AGE_H} 小时（阈值 ${STALE_HOURS}h）—— 请查前几日 cron 日志"
      ALERTED=0
    fi
  fi
fi

TS="$(date +%Y%m%d-%H%M%S)"
OUT="$BACKUP_DIR/aicabinet-$TS.dump"
TMP="$OUT.tmp"

# MA-448（2026-12-05）：支持托管 PG / 直连模式。
#   DB_URL=postgresql://user:pass@host:5432/db 时用宿主 pg_dump 直连（不依赖本机 docker/容器名），
#   这是切到云托管 PG 后唯一可行的路径——原实现固定 docker exec 本机容器，托管形态直接失效。
#   密码含特殊字符时不要写进 URL，改用 PGPASSWORD 环境变量。
if [ -n "${DB_URL:-}" ]; then
  command -v pg_dump >/dev/null 2>&1 \
    || { alert CRITICAL "设了 DB_URL 但宿主无 pg_dump，无法直连备份"; exit 1; }
  pg_dump "$DB_URL" -Fc --no-owner > "$TMP"
else
  docker exec "$PG_CONTAINER" pg_dump -U "$PG_USER" -d "$PG_DB" -Fc > "$TMP"
fi

SIZE=$(wc -c < "$TMP")
if [ "$SIZE" -lt "$MIN_BYTES" ]; then
  ALERTED=1
  alert CRITICAL "dump 仅 $SIZE 字节（阈值 ${MIN_BYTES}B），保留 $TMP 待查"
  exit 1
fi

# 完整性校验：大小够不等于能恢复（截断/损坏的 -Fc 产物大小也可能过线）。
# pg_restore --list 能解析归档目录才算可用备份；校验不过保留 .tmp 并失败。
if [ -n "${DB_URL:-}" ]; then
  if command -v pg_restore >/dev/null 2>&1; then
    pg_restore --list "$TMP" >/dev/null || { ALERTED=1; alert CRITICAL "pg_restore --list 校验失败，dump 不可恢复，保留 $TMP 待查"; exit 1; }
  else
    echo "[backup] WARN: 宿主无 pg_restore，跳过 dump 完整性校验" >&2
  fi
else
  docker exec -i "$PG_CONTAINER" pg_restore --list < "$TMP" >/dev/null \
    || { ALERTED=1; alert CRITICAL "pg_restore --list 校验失败，dump 不可恢复，保留 $TMP 待查"; exit 1; }
fi

mv "$TMP" "$OUT"
echo "[backup] ok $OUT ($((SIZE / 1024)) KB)"

DELETED=$(find "$BACKUP_DIR" -maxdepth 1 -type f -name 'aicabinet-*.dump' -mtime "+$KEEP_DAYS" -print -delete | wc -l)
echo "[backup] retention=${KEEP_DAYS}d deleted=$DELETED"

# 同机 MinIO 副本（**非异地**）：MinIO 在本机（卷不同、可被单独备份/同步）；容器不在则明确告警跳过。
# 单机故障会同时丢掉 PG 与这份副本——真正的异地副本必须另配 BACKUP_REMOTE_CMD。
if docker inspect "$MINIO_CONTAINER" >/dev/null 2>&1; then
  MU="$(docker exec "$MINIO_CONTAINER" printenv MINIO_ROOT_USER)"
  MP="$(docker exec "$MINIO_CONTAINER" printenv MINIO_ROOT_PASSWORD)"
  docker exec "$MINIO_CONTAINER" mc alias set backup-local http://127.0.0.1:9000 "$MU" "$MP" >/dev/null
  docker exec "$MINIO_CONTAINER" mc mb --ignore-existing "backup-local/$MINIO_BUCKET" >/dev/null
  NAME="$(basename "$OUT")"
  if docker exec -i "$MINIO_CONTAINER" mc pipe "backup-local/$MINIO_BUCKET/$NAME" < "$OUT" >/dev/null; then
    echo "[backup] minio-copy ok（同机，非异地） minio://$MINIO_BUCKET/$NAME"
  else
    ALERTED=1
    alert CRITICAL "本机备份已生成（$OUT），但同机 MinIO 副本上传失败 —— 无异地副本，单机故障即全失"
    exit 1
  fi
  docker exec "$MINIO_CONTAINER" mc rm --recursive --force --older-than "${OFFSITE_KEEP_DAYS}d"     "backup-local/$MINIO_BUCKET/" >/dev/null 2>&1 || true
else
  echo "[backup] WARN: 未发现 $MINIO_CONTAINER，跳过同机 MinIO 副本" >&2
  if [ -z "${BACKUP_REMOTE_CMD:-}" ]; then
    ALERTED=1
    alert CRITICAL "无同机 MinIO 副本且未配 BACKUP_REMOTE_CMD —— 本次只有本机一份备份，单机故障即全失"
    exit 1
  fi
fi

# 真异地归档（可选钩子，签名与 backup-database.sh 一致：<cmd> <本地备份文件>）。
# 配了就必须成功；没配只 WARN（异地可能由另一条 cron 承担），不假装已异地。
if [ -n "${BACKUP_REMOTE_CMD:-}" ]; then
  if [ -x "$BACKUP_REMOTE_CMD" ]; then
    "$BACKUP_REMOTE_CMD" "$OUT" || { ALERTED=1; alert CRITICAL "异地归档失败（本机备份已生成 $OUT）"; exit 1; }
  else
    /bin/bash "$BACKUP_REMOTE_CMD" "$OUT" || { ALERTED=1; alert CRITICAL "异地归档失败（本机备份已生成 $OUT）"; exit 1; }
  fi
  echo "[backup] remote archive ok: $BACKUP_REMOTE_CMD $OUT"
else
  echo "[backup] WARN: 未配 BACKUP_REMOTE_CMD，本脚本不做真异地归档（同机 MinIO 非异地）" >&2
fi

# 只有真正走完全部步骤才更新时间戳：新鲜度检查据此判断「昨天到底成没成」。
date +%s > "$STATE_FILE"
echo "[backup] finished, state=$STATE_FILE"
