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

/**
 * 商户小程序商品库 + 铺货模板（CB-109）。
 *
 * <p>商户归属与组织范围 fail-closed：只能看/改自己组织（merchantScope）的条目与模板；
 * 平台共享商品/模板只读；商户修改绝不改 sku_catalog 全局状态；铺货只到本人数据范围内柜机。</p>
 */
@RestController
@RequestMapping("/api/v2/merchant")
public class MerchantProductLibraryController {

    private final ProductLibraryService productLibraryService;

    public MerchantProductLibraryController(ProductLibraryService productLibraryService) {
        this.productLibraryService = productLibraryService;
    }

    // ── 商品库 ──────────────────────────────────────────────────────────────

    @RequiresPermissions("merchant:product-library:view")
    @GetMapping("/product-library")
    public ApiResponse<PageResult<ProductLibraryItemDto>> listItems(
            HttpServletRequest request,
            @RequestParam(name = "keyword", required = false) String keyword,
            @RequestParam(name = "ownerType", required = false) String ownerType,
            @RequestParam(name = "merchantId", required = false) String merchantId,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return ApiResponse.ok(productLibraryService.merchantListItems(
                userId(request), keyword, ownerType, merchantId, page, size));
    }

    @RequiresPermissions("merchant:product-library:edit")
    @PostMapping("/product-library")
    public ApiResponse<ProductLibraryItemDto> createItem(
            HttpServletRequest request, @RequestBody ProductLibraryItemSaveRequest body) {
        return ApiResponse.ok(productLibraryService.merchantCreateItem(userId(request), body));
    }

    @RequiresPermissions("merchant:product-library:edit")
    @PutMapping("/product-library/{itemId}")
    public ApiResponse<ProductLibraryItemDto> updateItem(
            HttpServletRequest request, @PathVariable Long itemId,
            @RequestBody ProductLibraryItemSaveRequest body) {
        return ApiResponse.ok(productLibraryService.merchantUpdateItem(userId(request), itemId, body));
    }

    @RequiresPermissions("merchant:product-library:edit")
    @DeleteMapping("/product-library/{itemId}")
    public ApiResponse<Void> deleteItem(HttpServletRequest request, @PathVariable Long itemId) {
        productLibraryService.merchantDeleteItem(userId(request), itemId);
        return ApiResponse.ok(null);
    }

    @RequiresPermissions(value = {"merchant:product-library:export", "merchant:product-library:view"},
            logical = RequiresPermissions.Logical.AND)
    @GetMapping(value = "/product-library/export", produces = "text/csv")
    public ResponseEntity<byte[]> exportItems(
            HttpServletRequest request,
            @RequestParam(name = "keyword", required = false) String keyword,
            @RequestParam(name = "ownerType", required = false) String ownerType,
            @RequestParam(name = "merchantId", required = false) String merchantId) {
        byte[] csv = productLibraryService.merchantExportItemsCsv(
                userId(request), keyword, ownerType, merchantId);
        return csvResponse(csv, "product-library-items.csv");
    }

    // ── 铺货模板 ────────────────────────────────────────────────────────────

    @RequiresPermissions("merchant:product-library:view")
    @GetMapping("/distribution-templates")
    public ApiResponse<PageResult<DistributionTemplateDto>> listTemplates(
            HttpServletRequest request,
            @RequestParam(name = "keyword", required = false) String keyword,
            @RequestParam(name = "ownerType", required = false) String ownerType,
            @RequestParam(name = "merchantId", required = false) String merchantId,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return ApiResponse.ok(productLibraryService.merchantListTemplates(
                userId(request), keyword, ownerType, merchantId, page, size));
    }

    @RequiresPermissions("merchant:product-library:view")
    @GetMapping("/distribution-templates/{templateId}")
    public ApiResponse<DistributionTemplateDetailDto> templateDetail(
            HttpServletRequest request, @PathVariable Long templateId) {
        return ApiResponse.ok(productLibraryService.merchantTemplateDetail(userId(request), templateId));
    }

    @RequiresPermissions("merchant:product-library:edit")
    @PostMapping("/distribution-templates")
    public ApiResponse<DistributionTemplateDto> createTemplate(
            HttpServletRequest request, @RequestBody DistributionTemplateSaveRequest body) {
        return ApiResponse.ok(productLibraryService.merchantCreateTemplate(userId(request), body));
    }

    @RequiresPermissions("merchant:product-library:edit")
    @PutMapping("/distribution-templates/{templateId}")
    public ApiResponse<DistributionTemplateDto> updateTemplate(
            HttpServletRequest request, @PathVariable Long templateId,
            @RequestBody DistributionTemplateSaveRequest body) {
        return ApiResponse.ok(productLibraryService.merchantUpdateTemplate(userId(request), templateId, body));
    }

    @RequiresPermissions("merchant:product-library:edit")
    @DeleteMapping("/distribution-templates/{templateId}")
    public ApiResponse<Void> deleteTemplate(HttpServletRequest request, @PathVariable Long templateId) {
        productLibraryService.merchantDeleteTemplate(userId(request), templateId);
        return ApiResponse.ok(null);
    }

    @RequiresPermissions("merchant:product-library:edit")
    @PostMapping("/distribution-templates/{templateId}/items")
    public ApiResponse<DistributionTemplateDetailDto> addTemplateItem(
            HttpServletRequest request, @PathVariable Long templateId,
            @RequestBody DistributionTemplateItemRequest body) {
        return ApiResponse.ok(productLibraryService.merchantAddTemplateItem(
                userId(request), templateId, body));
    }

    @RequiresPermissions("merchant:product-library:edit")
    @PutMapping("/distribution-templates/{templateId}/items/{itemId}")
    public ApiResponse<DistributionTemplateDetailDto> updateTemplateItem(
            HttpServletRequest request, @PathVariable Long templateId, @PathVariable Long itemId,
            @RequestBody DistributionTemplateItemRequest body) {
        return ApiResponse.ok(productLibraryService.merchantUpdateTemplateItem(
                userId(request), templateId, itemId, body));
    }

    @RequiresPermissions("merchant:product-library:edit")
    @DeleteMapping("/distribution-templates/{templateId}/items/{itemId}")
    public ApiResponse<DistributionTemplateDetailDto> removeTemplateItem(
            HttpServletRequest request, @PathVariable Long templateId, @PathVariable Long itemId) {
        return ApiResponse.ok(productLibraryService.merchantRemoveTemplateItem(
                userId(request), templateId, itemId));
    }

    @RequiresPermissions(value = {"merchant:product-library:edit", "merchant:devices:edit",
            "merchant:pricing:edit"}, logical = RequiresPermissions.Logical.AND)
    @PostMapping("/distribution-templates/{templateId}/distribute")
    public ApiResponse<DistributeTemplateResultDto> distribute(
            HttpServletRequest request, @PathVariable Long templateId,
            @RequestBody DistributeTemplateRequest body) {
        return ApiResponse.ok(productLibraryService.merchantDistribute(userId(request), templateId, body));
    }

    @RequiresPermissions(value = {"merchant:product-library:export", "merchant:product-library:view"},
            logical = RequiresPermissions.Logical.AND)
    @GetMapping(value = "/distribution-templates/export", produces = "text/csv")
    public ResponseEntity<byte[]> exportTemplates(
            HttpServletRequest request,
            @RequestParam(name = "keyword", required = false) String keyword,
            @RequestParam(name = "ownerType", required = false) String ownerType,
            @RequestParam(name = "merchantId", required = false) String merchantId) {
        byte[] csv = productLibraryService.merchantExportTemplatesCsv(
                userId(request), keyword, ownerType, merchantId);
        return csvResponse(csv, "distribution-templates.csv");
    }

    private static ResponseEntity<byte[]> csvResponse(byte[] csv, String filename) {
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(csv);
    }

    private static Long userId(HttpServletRequest request) {
        return (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
    }
}
