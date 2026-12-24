package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.VideoStorageSnapshot;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.time.LocalDate;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface VideoStorageSnapshotMapper extends BaseTradeMapper<VideoStorageSnapshot> {

    default Optional<VideoStorageSnapshot> findBySnapshotDate(LocalDate date) {
        return Optional.ofNullable(selectOne(Wrappers.<VideoStorageSnapshot>lambdaQuery()
                .eq(VideoStorageSnapshot::getSnapshotDate, date)));
    }

    /** 指定日期之前最近一份快照（增速对比基准；跨天停机时按实际间隔折算日均增速）。 */
    default Optional<VideoStorageSnapshot> findLatestBefore(LocalDate date) {
        return Optional.ofNullable(selectOne(Wrappers.<VideoStorageSnapshot>lambdaQuery()
                .lt(VideoStorageSnapshot::getSnapshotDate, date)
                .orderByDesc(VideoStorageSnapshot::getSnapshotDate)
                .last("LIMIT 1")));
    }
}
