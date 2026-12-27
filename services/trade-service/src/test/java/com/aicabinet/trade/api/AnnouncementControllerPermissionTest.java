package com.aicabinet.trade.api;

import com.aicabinet.trade.auth.RequiresPermissions;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * 公告权限接线钉死：单条创建只认 create，整批导入只认 import。
 * 此前 create 为 create OR import，只持 import 码（V106 起仅 admin 持有、operator
 * 不授导入）者可绕过单条创建权限逐条灌公告，且绕开 /import 的整批事务与
 * 「含已发布行另需 publish」双重校验。前端新建/复制按钮只认 create、导入按钮
 * 只认 import，后端须与之一致。
 */
class AnnouncementControllerPermissionTest {

    @Test
    void create_requiresCreateOnly_notImport() throws Exception {
        Method create = AnnouncementController.class.getMethod(
                "create", HttpServletRequest.class, Map.class);
        RequiresPermissions perm = create.getAnnotation(RequiresPermissions.class);
        assertNotNull(perm);
        assertArrayEquals(new String[]{"ops:announcement:create"}, perm.value(),
                "单条创建不得被 import 码放宽");
        assertEquals(RequiresPermissions.Logical.AND, perm.logical());
    }

    @Test
    void importBatch_requiresImportOnly() throws Exception {
        Method importBatch = AnnouncementController.class.getMethod(
                "importBatch", HttpServletRequest.class,
                AnnouncementController.ImportRequest.class);
        RequiresPermissions perm = importBatch.getAnnotation(RequiresPermissions.class);
        assertNotNull(perm);
        assertArrayEquals(new String[]{"ops:announcement:import"}, perm.value());
        // ImportRequest 形状钉死：rows 为 ImportItem 列表，整批入口不退化为单条 Map
        assertEquals(List.of("rows"),
                java.util.Arrays.stream(AnnouncementController.ImportRequest.class
                                .getRecordComponents())
                        .map(java.lang.reflect.RecordComponent::getName)
                        .toList());
    }
}
