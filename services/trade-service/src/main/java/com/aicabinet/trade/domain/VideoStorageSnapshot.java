package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.Instant;
import java.time.LocalDate;
import lombok.Getter;
import lombok.Setter;

/**
 * 录像存储每日占用快照（V619，第五轮路A）：一行一个业务日（Asia/Shanghai），
 * 供增速/预计满盘天数告警。字节数只覆盖本平台 MinIO 桶（可枚举）；
 * 将邑 OSS 对象 trade 不持凭据、无法枚举字节，只记台账行数——两口径分开存，
 * 不拼一个假装精确的总字节。
 */
@TableName("video_storage_snapshot")
@Getter
@Setter
public class VideoStorageSnapshot {

    @TableId(type = IdType.AUTO)
    private Long snapshotId;

    private LocalDate snapshotDate;

    /** jiangyi_order_video 台账行数（OSS 对象数代理，无字节口径）。 */
    private long jiangyiRowCount;

    /** shopping_session 仍挂录像字段的会话数。 */
    private long sessionVideoCount;

    /** MinIO 桶对象数（扫描上限内；truncated 时为下限）。 */
    private long minioObjectCount;

    /** MinIO 桶总字节（扫描上限内；truncated 时为下限，-1=枚举失败未知）。 */
    private long minioBytes;

    private boolean scanTruncated;

    private Instant createdAt;

    private Instant updatedAt;
}
