package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.domain.Announcement;
import com.aicabinet.trade.service.AnnouncementService;
import com.aicabinet.trade.service.PermissionService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v2/ops/announcements")
public class AnnouncementController {

    private final AnnouncementService announcementService;
    private final PermissionService permissionService;

    public AnnouncementController(AnnouncementService announcementService,
                                  PermissionService permissionService) {
        this.announcementService = announcementService;
        this.permissionService = permissionService;
    }

    @RequiresPermissions("ops:announcement:list")
    @GetMapping
    public ApiResponse<PageResult<Announcement>> list(
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "priority", required = false) String priority,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return ApiResponse.ok(announcementService.listPage(q, status, priority, page, size));
    }

    // AU-125（批次 11）：原 /published 孤儿端点已删——无权限码（任意登录者可拉全量公告含
    // 未按 audience 过滤的 DTO），admin 前端 endpoints 零引用，三端消费各自走
    // Consumer/Merchant/（运营台走带码的 list）。listPublished() service 方法保留
    // （内部/未来带 audience 的面可用）。
    // 单条创建只认 create（与前端新建/复制按钮一致）：import 码只开整批 /import 入口
    // （含已发布行另需 publish 的双重校验），不得借 import 码绕过单条创建权限。
    @RequiresPermissions("ops:announcement:create")
    @PostMapping
    public ApiResponse<Announcement> create(
            HttpServletRequest request,
            @RequestBody Map<String, String> body) {
        Long opId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        if (body == null) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST, "请求体不能为空");
        }
        return ApiResponse.ok(announcementService.create(
                body.get("title"), body.get("content"),
                body.get("targetScope"), body.get("priority"), opId));
    }

    /**
     * CSV 批量导入：整批事务（任一行不合法整批拒绝）。入口权限与前端导入按钮一致
     * （ops:announcement:import）；含已发布行时另需 publish 权限，服务层整批校验。
     */
    @RequiresPermissions("ops:announcement:import")
    @PostMapping("/import")
    public ApiResponse<List<Announcement>> importBatch(
            HttpServletRequest request,
            @RequestBody ImportRequest body) {
        Long opId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        boolean canPublish = permissionService.hasPermission(opId, "ops:announcement:publish");
        return ApiResponse.ok(announcementService.importBatch(
                body == null ? null : body.rows(), opId, canPublish));
    }

    public record ImportRequest(List<AnnouncementService.ImportItem> rows) {
    }

    @RequiresPermissions("ops:announcement:edit")
    @PutMapping("/{id}")
    public ApiResponse<Announcement> update(
            HttpServletRequest request,
            @PathVariable("id") Long id,
            @RequestBody Map<String, String> body) {
        Long opId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        if (body == null) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST, "请求体不能为空");
        }
        boolean canPublish = permissionService.hasPermission(opId, "ops:announcement:publish");
        return ApiResponse.ok(announcementService.update(
                opId, id,
                body.get("title"), body.get("content"),
                body.get("targetScope"), body.get("priority"), canPublish));
    }

    @RequiresPermissions("ops:announcement:publish")
    @PostMapping("/{id}/publish")
    public ApiResponse<Announcement> publish(HttpServletRequest request, @PathVariable("id") Long id) {
        return ApiResponse.ok(announcementService.publish(
                (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID), id));
    }

    @RequiresPermissions("ops:announcement:edit")
    @PostMapping("/{id}/delete")
    public ApiResponse<Announcement> delete(HttpServletRequest request, @PathVariable("id") Long id) {
        return ApiResponse.ok(announcementService.delete(
                (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID), id));
    }

    @RequiresPermissions("ops:announcement:edit")
    @PostMapping("/{id}/restore")
    public ApiResponse<Announcement> restore(HttpServletRequest request, @PathVariable("id") Long id) {
        return ApiResponse.ok(announcementService.restore(
                (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID), id));
    }

    @RequiresPermissions("ops:announcement:edit")
    @PostMapping("/{id}/archive")
    public ApiResponse<Announcement> archive(HttpServletRequest request, @PathVariable("id") Long id) {
        return ApiResponse.ok(announcementService.archive(
                (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID), id));
    }
}
