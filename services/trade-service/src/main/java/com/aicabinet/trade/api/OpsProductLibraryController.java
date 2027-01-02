package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.common.dto.DistributeTemplateRequest;
import com.aicabinet.common.dto.DistributeTemplateResultDto;
import com.aicabinet.common.dto.DistributionTemplateDetailDto;
import com.aicabinet.common.dto.DistributionTemplateDto;
import com.aicabinet.common.dto.DistributionTemplateItemRequest;
import com.aicabinet.common.dto.DistributionTemplateSaveRequest;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.common.dto.ProductLibraryItemDto;
import com.aicabinet.common.dto.ProductLibraryItemSaveRequest;
import com.aicabinet.common.dto.ProductLibraryOrgsRequest;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.service.ProductLibraryService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * 运营后台商品库 + 铺货模板（CB-109）：商品库增删改/关联组织/导出，
 * 模板增删改/加移除商品/导出/一键铺货到多柜。
 */
@RestController
@RequestMapping("/api/v2/ops/admin/product-library")
public class OpsProductLibraryController {

    private final ProductLibraryService productLibraryService;

    public OpsProductLibraryController(ProductLibraryService productLibraryService) {
        this.productLibraryService = productLibraryService;
    }

    // ── 商品库 ──────────────────────────────────────────────────────────────

    @RequiresPermissions("ops:product-library:list")
    @GetMapping
    public ApiResponse<PageResult<ProductLibraryItemDto>> listItems(
            HttpServletRequest request,
            @RequestParam(name = "keyword", required = false) String keyword,
            @RequestParam(name = "ownerType", required = false) String ownerType,
            @RequestParam(name = "merchantId", required = false) String merchantId,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return ApiResponse.ok(productLibraryService.adminListItems(
                operatorId(request), keyword, ownerType, merchantId, page, size));
    }

    @RequiresPermissions("ops:product-library:edit")
    @PostMapping
    public ApiResponse<ProductLibraryItemDto> createItem(
            HttpServletRequest request, @RequestBody ProductLibraryItemSaveRequest body) {
        return ApiResponse.ok(productLibraryService.adminCreateItem(operatorId(request), body));
    }

    @RequiresPermissions("ops:product-library:edit")
    @PutMapping("/{itemId}")
    public ApiResponse<ProductLibraryItemDto> updateItem(
            HttpServletRequest request, @PathVariable Long itemId,
            @RequestBody ProductLibraryItemSaveRequest body) {
        return ApiResponse.ok(productLibraryService.adminUpdateItem(operatorId(request), itemId, body));
    }

    @RequiresPermissions("ops:product-library:edit")
    @DeleteMapping("/{itemId}")
    public ApiResponse<Void> deleteItem(HttpServletRequest request, @PathVariable Long itemId) {
        productLibraryService.adminDeleteItem(operatorId(request), itemId);
        return ApiResponse.ok(null);
    }

    @RequiresPermissions("ops:product-library:edit")
    @GetMapping("/{itemId}/orgs")
    public ApiResponse<List<String>> getOrgs(
            HttpServletRequest request, @PathVariable Long itemId) {
        return ApiResponse.ok(productLibraryService.adminGetOrgs(operatorId(request), itemId));
    }

    @RequiresPermissions("ops:product-library:edit")
    @PutMapping("/{itemId}/orgs")
    public ApiResponse<ProductLibraryItemDto> setOrgs(
            HttpServletRequest request, @PathVariable Long itemId,
            @RequestBody ProductLibraryOrgsRequest body) {
        return ApiResponse.ok(productLibraryService.adminSetOrgs(operatorId(request), itemId, body));
    }

    @RequiresPermissions(value = {"ops:product-library:export", "ops:product-library:list"},
            logical = RequiresPermissions.Logical.AND)
    @GetMapping(value = "/export", produces = "text/csv")
    public ResponseEntity<byte[]> exportItems(
            HttpServletRequest request,
            @RequestParam(name = "keyword", required = false) String keyword,
            @RequestParam(name = "ownerType", required = false) String ownerType,
            @RequestParam(name = "merchantId", required = false) String merchantId) {
        byte[] csv = productLibraryService.adminExportItemsCsv(
                operatorId(request), keyword, ownerType, merchantId);
        return csvResponse(csv, "product-library-items.csv");
    }

    // ── 铺货模板 ────────────────────────────────────────────────────────────

    @RequiresPermissions("ops:product-library:list")
    @GetMapping("/templates")
    public ApiResponse<PageResult<DistributionTemplateDto>> listTemplates(
            HttpServletRequest request,
            @RequestParam(name = "keyword", required = false) String keyword,
            @RequestParam(name = "ownerType", required = false) String ownerType,
            @RequestParam(name = "merchantId", required = false) String merchantId,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return ApiResponse.ok(productLibraryService.adminListTemplates(
                operatorId(request), keyword, ownerType, merchantId, page, size));
    }

    @RequiresPermissions("ops:product-library:list")
    @GetMapping("/templates/{templateId}")
    public ApiResponse<DistributionTemplateDetailDto> templateDetail(
            HttpServletRequest request, @PathVariable Long templateId) {
        return ApiResponse.ok(productLibraryService.adminTemplateDetail(operatorId(request), templateId));
    }

    @RequiresPermissions("ops:product-library:edit")
    @PostMapping("/templates")
    public ApiResponse<DistributionTemplateDto> createTemplate(
            HttpServletRequest request, @RequestBody DistributionTemplateSaveRequest body) {
        return ApiResponse.ok(productLibraryService.adminCreateTemplate(operatorId(request), body));
    }

    @RequiresPermissions("ops:product-library:edit")
    @PutMapping("/templates/{templateId}")
    public ApiResponse<DistributionTemplateDto> updateTemplate(
            HttpServletRequest request, @PathVariable Long templateId,
            @RequestBody DistributionTemplateSaveRequest body) {
        return ApiResponse.ok(productLibraryService.adminUpdateTemplate(operatorId(request), templateId, body));
    }

    @RequiresPermissions("ops:product-library:edit")
    @DeleteMapping("/templates/{templateId}")
    public ApiResponse<Void> deleteTemplate(HttpServletRequest request, @PathVariable Long templateId) {
        productLibraryService.adminDeleteTemplate(operatorId(request), templateId);
        return ApiResponse.ok(null);
    }

    @RequiresPermissions("ops:product-library:edit")
    @PostMapping("/templates/{templateId}/items")
    public ApiResponse<DistributionTemplateDetailDto> addTemplateItem(
            HttpServletRequest request, @PathVariable Long templateId,
            @RequestBody DistributionTemplateItemRequest body) {
        return ApiResponse.ok(productLibraryService.adminAddTemplateItem(
                operatorId(request), templateId, body));
    }

    @RequiresPermissions("ops:product-library:edit")
    @PutMapping("/templates/{templateId}/items/{itemId}")
    public ApiResponse<DistributionTemplateDetailDto> updateTemplateItem(
            HttpServletRequest request, @PathVariable Long templateId, @PathVariable Long itemId,
            @RequestBody DistributionTemplateItemRequest body) {
        return ApiResponse.ok(productLibraryService.adminUpdateTemplateItem(
                operatorId(request), templateId, itemId, body));
    }

    @RequiresPermissions("ops:product-library:edit")
    @DeleteMapping("/templates/{templateId}/items/{itemId}")
    public ApiResponse<DistributionTemplateDetailDto> removeTemplateItem(
            HttpServletRequest request, @PathVariable Long templateId, @PathVariable Long itemId) {
        return ApiResponse.ok(productLibraryService.adminRemoveTemplateItem(
                operatorId(request), templateId, itemId));
    }

    @RequiresPermissions(value = {"ops:product-library:edit", "ops:device:edit", "ops:pricing:edit"},
            logical = RequiresPermissions.Logical.AND)
    @PostMapping("/templates/{templateId}/distribute")
    public ApiResponse<DistributeTemplateResultDto> distribute(
            HttpServletRequest request, @PathVariable Long templateId,
            @RequestBody DistributeTemplateRequest body) {
        return ApiResponse.ok(productLibraryService.adminDistribute(operatorId(request), templateId, body));
    }

    @RequiresPermissions(value = {"ops:product-library:export", "ops:product-library:list"},
            logical = RequiresPermissions.Logical.AND)
    @GetMapping(value = "/templates/export", produces = "text/csv")
    public ResponseEntity<byte[]> exportTemplates(
            HttpServletRequest request,
            @RequestParam(name = "keyword", required = false) String keyword,
            @RequestParam(name = "ownerType", required = false) String ownerType,
            @RequestParam(name = "merchantId", required = false) String merchantId) {
        byte[] csv = productLibraryService.adminExportTemplatesCsv(
                operatorId(request), keyword, ownerType, merchantId);
        return csvResponse(csv, "distribution-templates.csv");
    }

    private static ResponseEntity<byte[]> csvResponse(byte[] csv, String filename) {
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(csv);
    }

    private static Long operatorId(HttpServletRequest request) {
        return (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
    }
}
