package com.aicabinet.trade.service;

import com.aicabinet.trade.config.MinioProperties;
import com.aicabinet.trade.domain.DeviceOpsEvent;
import com.aicabinet.trade.domain.FileAttachment;
import com.aicabinet.trade.mapper.DeviceOpsEventMapper;
import com.aicabinet.trade.mapper.FileAttachmentMapper;
import com.aicabinet.trade.storage.MinioVideoService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * MA-516：柜机盘点凭证配额只计「尚未被任何盘点记录引用」的张数。
 *
 * <p>历史缺陷：按 deviceId 累计限 5 张且无清理路径 ⇒ 该柜第 6 张起永久 400；
 * 「盘点必须拍照」打开时该柜盘点被永久阻断。
 */
@ExtendWith(MockitoExtension.class)
class FileAttachmentDeviceStocktakeQuotaTest {

    private static final String DEVICE_ID = "CAB-MA516";

    @Mock private FileAttachmentMapper fileAttachmentMapper;
    @Mock private DeviceOpsEventMapper deviceOpsEventMapper;
    @Mock private MinioVideoService minioVideoService;
    @Mock private MinioProperties minioProperties;
    @Mock private DistributedLockService distributedLockService;

    private FileAttachmentService service;

    @BeforeEach
    void setUp() {
        service = new FileAttachmentService(fileAttachmentMapper, deviceOpsEventMapper, minioVideoService,
                minioProperties, distributedLockService, "./data/attachments");
        // MA-516：配额读改写走分布式锁；只计数的用例不走上传 ⇒ lenient
        org.mockito.Mockito.lenient()
                .when(distributedLockService.tryLock("device:stocktake-evidence:" + DEVICE_ID, 60L, 5L))
                .thenReturn(true);
    }

    private static FileAttachment att(long fileId) {
        FileAttachment row = new FileAttachment();
        row.setFileId(fileId);
        row.setRefType(FileAttachmentService.REF_DEVICE_STOCKTAKE);
        row.setRefId(DEVICE_ID);
        return row;
    }

    private static List<FileAttachment> rows(long from, long toInclusive) {
        List<FileAttachment> list = new ArrayList<>();
        for (long id = from; id <= toInclusive; id++) {
            list.add(att(id));
        }
        return list;
    }

    private static DeviceOpsEvent eventWithEvidence(long fileId) {
        DeviceOpsEvent e = new DeviceOpsEvent();
        e.setDeviceId(DEVICE_ID);
        e.setEventType("AISLE_AUDIT");
        e.setDetail("开门柜盘点 REF-1；凭证=有（/api/v2/merchant/devices/"
                + DEVICE_ID + "/stocktake-evidence/" + fileId + "）");
        return e;
    }

    @Test
    void 已被盘点记录引用的凭证不占配额() {
        when(fileAttachmentMapper.findByRef(FileAttachmentService.REF_DEVICE_STOCKTAKE, DEVICE_ID))
                .thenReturn(rows(1L, 5L));
        when(deviceOpsEventMapper.selectList(any()))
                .thenReturn(List.of(eventWithEvidence(1L), eventWithEvidence(2L), eventWithEvidence(3L),
                        eventWithEvidence(4L), eventWithEvidence(5L)));

        assertEquals(0L, service.countUnreferencedDeviceStocktakeEvidence(DEVICE_ID));
    }

    @Test
    void 引用与未引用混合_只计未引用() {
        when(fileAttachmentMapper.findByRef(FileAttachmentService.REF_DEVICE_STOCKTAKE, DEVICE_ID))
                .thenReturn(rows(1L, 25L));
        List<DeviceOpsEvent> events = new ArrayList<>();
        for (long id = 1L; id <= 20L; id++) {
            events.add(eventWithEvidence(id));
        }
        when(deviceOpsEventMapper.selectList(any())).thenReturn(events);

        assertEquals(5L, service.countUnreferencedDeviceStocktakeEvidence(DEVICE_ID));
    }

    @Test
    void 历史累计超过5张未引用_不再被旧5张上限拦() {
        when(fileAttachmentMapper.findByRef(FileAttachmentService.REF_DEVICE_STOCKTAKE, DEVICE_ID))
                .thenReturn(rows(1L, 6L));
        when(deviceOpsEventMapper.selectList(any())).thenReturn(List.of());

        assertEquals(6L, service.countUnreferencedDeviceStocktakeEvidence(DEVICE_ID));

        // 走到文件校验（file=null）⇒ 说明配额闸已放行，不再是「最多上传 5 张」
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.uploadDeviceStocktakeEvidence(7L, DEVICE_ID, null));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertTrue(ex.getReason() != null && ex.getReason().contains("请选择图片"),
                "应落到文件校验而非旧 5 张配额：" + ex.getReason());
    }

    @Test
    void 未引用满20张_上传被拒() {
        when(fileAttachmentMapper.findByRef(FileAttachmentService.REF_DEVICE_STOCKTAKE, DEVICE_ID))
                .thenReturn(rows(1L, 20L));
        when(deviceOpsEventMapper.selectList(any())).thenReturn(List.of());

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.uploadDeviceStocktakeEvidence(7L, DEVICE_ID, null));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertTrue(ex.getReason() != null && ex.getReason().contains("未提交过的盘点照片已达上限"),
                "实际：" + ex.getReason());
    }

    @Test
    void 配额读改写_锁忙时409_不写库() {
        when(distributedLockService.tryLock("device:stocktake-evidence:" + DEVICE_ID, 60L, 5L))
                .thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.uploadDeviceStocktakeEvidence(7L, DEVICE_ID, null));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        org.mockito.Mockito.verify(fileAttachmentMapper, org.mockito.Mockito.never())
                .findByRef(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString());
    }
}
