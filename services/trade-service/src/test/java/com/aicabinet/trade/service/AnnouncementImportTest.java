package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.Announcement;
import com.aicabinet.trade.mapper.AnnouncementMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class AnnouncementImportTest {

    @Mock private AnnouncementMapper repository;
    @Mock private DistributedLockService distributedLockService;
    @Mock private AdminAuditService auditService;

    private AnnouncementService service;

    @BeforeEach
    void setUp() {
        service = new AnnouncementService(repository, distributedLockService, auditService);
    }

    private static AnnouncementService.ImportItem item(int rowNo, String scope, String priority, String status) {
        return new AnnouncementService.ImportItem(rowNo, "标题" + rowNo, "正文", scope, priority, status);
    }

    @Test
    void importBatch_validRows_createsDraftAndPublishedWithAudit() {
        List<Announcement> created = service.importBatch(List.of(
                item(2, "MERCHANT", "HIGH", "DRAFT"),
                item(3, "ALL", "NORMAL", "PUBLISHED")), 9001L, true);

        assertEquals(2, created.size());
        assertEquals("DRAFT", created.get(0).getStatus());
        assertNull(created.get(0).getPublishAt());
        assertEquals("PUBLISHED", created.get(1).getStatus());
        assertNotNull(created.get(1).getPublishAt());
        verify(repository, times(2)).save(any(Announcement.class));
        ArgumentCaptor<String> actions = ArgumentCaptor.forClass(String.class);
        verify(auditService, times(3)).appendLog(any(), actions.capture(), any(), any(), any());
        assertEquals(List.of("ANNOUNCEMENT_CREATE", "ANNOUNCEMENT_CREATE", "ANNOUNCEMENT_PUBLISH"),
                actions.getAllValues());
    }

    @Test
    void importBatch_unknownScope_rejectsWholeBatchBeforeAnySave() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.importBatch(List.of(
                        item(2, "MERCHANT", "HIGH", "DRAFT"),
                        item(3, "EVERYONE", "NORMAL", "DRAFT")), 9001L, true));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertTrue(ex.getReason().contains("第 3 行"));
        verify(repository, never()).save(any(Announcement.class));
    }

    @Test
    void importBatch_blankScopePriorityStatus_notSilentlyDefaulted() {
        for (AnnouncementService.ImportItem bad : List.of(
                item(2, "", "NORMAL", "DRAFT"),
                item(2, "ALL", null, "DRAFT"),
                item(2, "ALL", "NORMAL", ""),
                item(2, "ALL", "NORMAL", "ARCHIVED"))) {
            assertThrows(ResponseStatusException.class,
                    () -> service.importBatch(List.of(bad), 9001L, true));
        }
        verify(repository, never()).save(any(Announcement.class));
    }

    @Test
    void importBatch_publishedRowWithoutPublishPerm_rejectsWholeBatch() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.importBatch(List.of(
                        item(2, "ALL", "NORMAL", "DRAFT"),
                        item(3, "ALL", "NORMAL", "PUBLISHED")), 9001L, false));
        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verify(repository, never()).save(any(Announcement.class));
    }

    @Test
    void importBatch_empty_rejected() {
        assertThrows(ResponseStatusException.class,
                () -> service.importBatch(List.of(), 9001L, true));
        assertThrows(ResponseStatusException.class,
                () -> service.importBatch(null, 9001L, true));
        verify(repository, never()).save(any(Announcement.class));
    }
}
