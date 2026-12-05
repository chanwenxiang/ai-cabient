#!/usr/bin/env bash
# restore-drill-postgres.sh — 备份可恢复性演练（MA-448，2026-12-05）
#
# 为什么需要它：备份「每晚都成功」不代表「能恢复」。此前仓库里没有任何自动恢复链，
# 唯一的验证方式是出事时手工 pg_restore —— 而那正是最不该首次试错的时刻。
#
# 做法：把一份真实 dump 恢复到一个**隔离库**（默认 aicabinet_restore_drill，演练完即删），
# 然后验收三件事，任一不满足即非零退出：
#   ① restore 自身无错误（--exit-on-error）
#   ② 表数量与 dump 内的 TABLE DATA 条目数一致（少表 = 恢复不完整）
#   ③ 资金守恒不变式成立：分账行 platform_cents + merchant_cents = gross_cents，
#      且 wallet_ledger / payment_operation / cabinet_order 非空（空库也能「恢复成功」）
# 同时输出 RTO（本次恢复耗时）与 RPO（dump 生成时刻到现在的时间差）。
#
# 用法：
#   scripts/restore-drill-postgres.sh                       # 取 /data/backups 最新 dump
#   scripts/restore-drill-postgres.sh /path/to/xxx.dump     # 指定 dump
#   PG_CONTAINER=... PG_USER=... DRILL_DB=... 可覆盖
#
# 前置：可在能访问 PG 的机器上跑（默认走 docker exec 容器；设 DB_URL 则走宿主 pg_restore 直连）。
# 安全性：只操作 DRILL_DB（drop/create），不触碰业务库；演练结束无论成败都清理。
set -euo pipefail

DUMP="${1:-}"
PG_CONTAINER="${PG_CONTAINER:-ai-cabinet-postgres-1}"
PG_USER="${PG_USER:-aicabinet}"
DRILL_DB="${DRILL_DB:-aicabinet_restore_drill}"
DB_URL="${DB_URL:-}"
BACKUP_DIR="${BACKUP_DIR:-/data/backups}"

log() { echo "[drill $(date '+%F %T')] $*"; }
die() { log "FAIL: $*"; exit 1; }

if [ -z "$DUMP" ]; then
  DUMP="$(ls -1t "$BACKUP_DIR"/aicabinet-*.dump 2>/dev/null | head -1 || true)"
  [ -n "$DUMP" ] || die "未指定 dump 且 $BACKUP_DIR 下没有 aicabinet-*.dump"
fi
[ -f "$DUMP" ] || die "dump 不存在: $DUMP"
[ -s "$DUMP" ] || die "dump 为空文件: $DUMP"

# 统一的 psql 执行器：容器模式或 DB_URL 直连模式
if [ -n "$DB_URL" ]; then
  psql_run() { psql "$DB_URL" -v ON_ERROR_STOP=1 -tA -c "$1"; }
  psql_admin() { psql "${DB_URL%/*}/postgres" -v ON_ERROR_STOP=1 -tA -c "$1"; }
else
  psql_run() { docker exec -i "$PG_CONTAINER" psql -U "$PG_USER" -d "$DRILL_DB" -v ON_ERROR_STOP=1 -tA -c "$1"; }
  psql_admin() { docker exec -i "$PG_CONTAINER" psql -U "$PG_USER" -d postgres -v ON_ERROR_STOP=1 -tA -c "$1"; }
fi

cleanup() {
  psql_admin "DROP DATABASE IF EXISTS \"$DRILL_DB\" WITH (FORCE)" >/dev/null 2>&1 || \
    log "WARN: 清理演练库 $DRILL_DB 失败，请手工删除"
}
trap cleanup EXIT

RPO_MIN=$(( ( $(date +%s) - $(stat -c %Y "$DUMP") ) / 60 ))
log "dump=$DUMP（$(du -h "$DUMP" | cut -f1)），RPO≈${RPO_MIN} 分钟"

# 期望表数：dump 里 TABLE DATA 条目数（pg_restore -l 的目录清单，不需要连库）
if command -v pg_restore >/dev/null 2>&1; then
  EXPECTED_TABLES=$(pg_restore -l "$DUMP" 2>/dev/null | grep -c 'TABLE DATA' || true)
else
  docker cp "$DUMP" "$PG_CONTAINER:/tmp/drill.dump" >/dev/null
  EXPECTED_TABLES=$(docker exec -i "$PG_CONTAINER" pg_restore -l /tmp/drill.dump 2>/dev/null | grep -c 'TABLE DATA' || true)
fi
[ "${EXPECTED_TABLES:-0}" -gt 0 ] || die "无法从 dump 目录清单读出 TABLE DATA 条目（dump 损坏？）"

log "期望表数据条目数=$EXPECTED_TABLES，开始恢复……"
START=$(date +%s)

psql_admin "DROP DATABASE IF EXISTS \"$DRILL_DB\" WITH (FORCE)" >/dev/null
psql_admin "CREATE DATABASE \"$DRILL_DB\"" >/dev/null

if [ -n "$DB_URL" ]; then
  pg_restore -d "$DB_URL" --no-owner --no-privileges --exit-on-error "$DUMP"
else
  docker exec -i "$PG_CONTAINER" pg_restore -U "$PG_USER" -d "$DRILL_DB" \
    --no-owner --no-privileges --exit-on-error < "$DUMP"
fi

RTO_SEC=$(( $(date +%s) - START ))
log "restore 完成，RTO=${RTO_SEC}s"

# ① 表数量
ACTUAL_TABLES=$(psql_run "select count(*) from information_schema.tables where table_schema='public'")
log "恢复后 public 表数=$ACTUAL_TABLES（dump 内 TABLE DATA 条目=$EXPECTED_TABLES）"
[ "$ACTUAL_TABLES" -ge "$EXPECTED_TABLES" ] \
  || die "表数少于 dump 条目（$ACTUAL_TABLES < $EXPECTED_TABLES），恢复不完整"

# ② 关键表非空
for t in cabinet_order payment_operation wallet_ledger order_revenue_split; do
  n=$(psql_run "select count(*) from $t")
  log "  $t = $n 行"
  [ "$n" -gt 0 ] || die "$t 在恢复库中为空 —— 备份/恢复链路有问题"
done

# ③ 资金守恒不变式（分账行三方相等）。允许 0 违规；有违规即说明 dump 时刻数据已破或恢复损坏。
BAD=$(psql_run "select count(*) from order_revenue_split where platform_cents + merchant_cents <> gross_cents")
log "分账守恒违规行数=$BAD"
[ "$BAD" -eq 0 ] || die "分账不变式在恢复库中不成立（$BAD 行），停止验收"

log "PASS：RTO=${RTO_SEC}s，RPO≈${RPO_MIN}min，表数=$ACTUAL_TABLES，资金守恒 ✓"
