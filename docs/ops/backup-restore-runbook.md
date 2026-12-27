# 备份与恢复演练手册

> 2026-12-26 第18轮审查补：此前恢复演练只有上线清单里的一次性记录
> （2026-11-02 PG 临时库恢复、Redis/MinIO/EMQX 各一次），没有可重复执行的
> 手册与周期。备份没演练过恢复 = 不知道能不能恢复。

## 备份面与脚本对照

| 数据 | 脚本 | 本地 | 异地 | 完整性校验 |
| --- | --- | --- | --- | --- |
| PostgreSQL（生产 cron 02:30） | `scripts/backup-postgres.sh` | `/data/backups` 平铺，保留 7 天 | 同机 MinIO `db-backups`（非异地）+ `BACKUP_REMOTE_CMD` 钩子（配了才传） | 大小 ≥64KB + `pg_restore --list` |
| PostgreSQL（02:10 双份落地） | `scripts/backup-database.sh` | 按时间戳子目录，保留 7 天 | `BACKUP_REMOTE_CMD` 必配，缺配判失败 | 大小 ≥1KB + `pg_restore --list` |
| 异地归档实现 | `scripts/backup-offsite-oss.sh` | — | 阿里云 OSS，上传后 stat 字节数比对 | 远端字节数一致 |
| xxl-job MySQL / MinIO 桶 / Redis RDB / 配置密钥 | `scripts/backup-auxiliary.sh` | `/data/backups-aux`，保留 7 天 | 归档包走 `BACKUP_REMOTE_CMD`；密钥明文只留本机，加密后才随包上传 | gzip/tar 校验、BGSAVE 状态校验 |

两份 PG 脚本语义不同，改备份行为前先确认服务器 crontab 实际指哪一份
（见 `backup-database.sh` 头注释）。失败告警走 `BACKUP_ALERT_CMD`，
成功写 `.last-success-epoch`，开场距上次成功超 30h 先 WARN。

## 恢复演练（每季度至少一次，上线前必做）

演练只用临时库/临时实例，绝不覆盖生产。记录：日期、备份文件、恢复耗时、
校验结果、执行人，追加到本文末尾「演练记录」。

### 1. PostgreSQL

```bash
# 容器名与 scripts/backup-postgres.sh 同口径：PG_CONTAINER 可覆盖，默认 ai-cabinet-postgres-1
PG_CONTAINER="${PG_CONTAINER:-ai-cabinet-postgres-1}"
# 取最新一份（本地或从 OSS 拉回），先校验可解析。
# L-14：校验在 PG 容器内跑（与 backup-postgres.sh 的完整性校验同形态），
# 宿主机未必装 pg_restore，且宿主版本与容器 PG 大版本不一致时 --list 可能误判；
# 仅 DB_URL 直连（托管 PG）模式才用宿主 pg_restore（脚本同口径）。
docker exec -i "$PG_CONTAINER" pg_restore --list \
  < /data/backups/aicabinet-<TS>.dump | head
# 恢复到临时库
docker exec "$PG_CONTAINER" psql -U aicabinet -d postgres \
  -c "CREATE DATABASE restore_drill;"
docker exec -i "$PG_CONTAINER" pg_restore -U aicabinet \
  -d restore_drill --no-owner < /data/backups/aicabinet-<TS>.dump
# 校验：表数、Flyway 版本、关键表行数与生产同口径抽样比对
docker exec "$PG_CONTAINER" psql -U aicabinet -d restore_drill -c \
  "SELECT count(*) FROM information_schema.tables WHERE table_schema='public';"
docker exec "$PG_CONTAINER" psql -U aicabinet -d restore_drill -c \
  "SELECT version FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 1;"
# 清理临时库
docker exec "$PG_CONTAINER" psql -U aicabinet -d postgres \
  -c "DROP DATABASE restore_drill;"
```

### 2. 异地副本可用性

从 OSS 拉回最近一份到临时目录，字节数与本地同名文件比对后按上节恢复。
只验本地不验异地 = 异地那份可能早已损坏而无人知晓。

### 3. 辅助数据

- xxl-job：`gunzip -c xxl-job.sql.gz` 导入临时 MySQL，核对任务定义行数。
- MinIO：`tar -tzf minio.tar.gz` 后抽一个对象回读 sha256 与源桶比对。
- Redis：临时实例加载 `redis-dump.rdb`，探针键可读。
- 配置密钥：确认 `config-secrets.tar.gz` 权限 600、文件清单齐全
  （只列文件名，不打印内容）；加密模式另验解密私钥在服务器外可用。

### 4. 告警链路

演练时顺带验证：故意让一次备份失败（如临时改错 `PG_CONTAINER`），
确认 `BACKUP_ALERT_CMD` 真收到 CRITICAL；Prometheus 侧确认
`ServiceDown`/`MinioDown` 规则在评估（Grafana 告警页或
`/api/v1/rules`），而不是只看配置文件存在。

## 已知残留（2026-12-26）

- 密钥归档默认只留本机（解密私钥未出服务器前不上传，见
  `backup-auxiliary.sh` 头注释的用户拍板）；宿主全失时密钥靠人工重配。
- MinIO 与 PG 同机，异地只是备份副本，不是故障切换；RTO/RPO 与跨主机
  切换演练仍在上线清单未完成项。
- OSS 上传凭据经命令行参数传给 ossutil（进程列表可见），待改配置文件方式。

## 演练记录

| 日期 | 范围 | 备份文件 | 结果 | 耗时 | 执行人 |
| --- | --- | --- | --- | --- | --- |
| 2026-11-02 | PG 临时库恢复（179 表、抽样行数一致） | 当日 dump | 通过 | 2s | 见上线清单 |
| 2026-11-18 | OSS 异地字节数比对 | `backups/aicabinet/*` | 通过 | — | 见上线清单 |
