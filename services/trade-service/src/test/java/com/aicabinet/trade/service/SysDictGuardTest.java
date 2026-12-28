package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.SysDictData;
import com.aicabinet.trade.mapper.SysDictDataMapper;
import com.aicabinet.trade.mapper.SysDictTypeMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

/** 字典守卫：状态严格校验、空状态保持、内置项不可硬删。 */
@ExtendWith(MockitoExtension.class)
class SysDictGuardTest {

    @Mock private SysDictTypeMapper typeRepository;
    @Mock private SysDictDataMapper dataRepository;
    @Mock private PermissionService permissionService;
    @Mock private DistributedLockService distributedLockService;

    private SysDictService service;

    @BeforeEach
    void setUp() {
        service = new SysDictService(typeRepository, dataRepository, permissionService, null,
                distributedLockService);
    }

    @Test
    void normalizeStatus_blankKeepsExistingAndInvalidRejected() {
        assertEquals("INACTIVE", SysDictService.normalizeStatus("", "INACTIVE"));
        assertEquals("ACTIVE", SysDictService.normalizeStatus(null, null));
        assertEquals("INACTIVE", SysDictService.normalizeStatus("inactive", "ACTIVE"));
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> SysDictService.normalizeStatus("DISABLED", "ACTIVE"));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
    }

    @Test
    void builtinDictItem_seedOnly() {
        assertTrue(SysDictBootstrap.isBuiltinDictItem("session_state", "CREATED"));
        assertTrue(SysDictBootstrap.isBuiltinDictType("SESSION_STATE"));
        assertFalse(SysDictBootstrap.isBuiltinDictItem("session_state", "MY_CUSTOM"));
        assertFalse(SysDictBootstrap.isBuiltinDictItem("my_type", "CREATED"));
    }

    @Test
    void deleteItem_builtinRejectedWithConflict() {
        SysDictData entity = new SysDictData();
        entity.setDictDataId(9L);
        entity.setDictType("session_state");
        entity.setDictValue("CREATED");
        entity.setDictLabel("已创建");
        when(distributedLockService.tryLock(SysDictService.dictDataIdLockKey(9L), 60L, 5L))
                .thenReturn(true);
        when(dataRepository.findByIdForUpdate(9L)).thenReturn(Optional.of(entity));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.deleteItem(1L, 9L));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }
}
