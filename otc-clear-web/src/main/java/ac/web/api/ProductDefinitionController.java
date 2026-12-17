package ac.web.api;

import ac.core.service.product.FieldRequest;
import ac.core.service.product.ProductDefinitionService;
import ac.core.service.product.ProductFieldCompareService;
import ac.core.service.product.ProductFieldUpdate;
import ac.core.service.product.ProductSearchService;
import ac.core.service.product.QuickFieldImportService;
import ac.core.service.product.ProductViews.BaseFieldView;
import ac.core.service.product.ProductViews.BaseProductDetail;
import ac.core.service.product.ProductViews.BaseProductSummary;
import ac.core.service.product.ProductViews.ProductGroupView;
import ac.core.service.product.ProductViews.ProductDetail;
import ac.core.service.product.ProductViews.ProductFieldView;
import ac.core.service.product.ProductViews.ProductSummary;
import ac.core.common.ApiException;
import ac.web.config.TenantProvider;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * Product definition endpoints: product group to base product to concrete product.
 *
 * <p>These endpoints edit the definition tables; {@code /api/products} exposes the resolved schemas.
 */
@RestController
@RequestMapping("/api/catalog")
public class ProductDefinitionController {

    private final ProductDefinitionService definitions;
    private final ProductSearchService search;
    private final ProductFieldCompareService fieldCompare;
    private final QuickFieldImportService quickFields;
    private final TenantProvider tenantProvider;

    public ProductDefinitionController(ProductDefinitionService definitions, ProductSearchService search,
            ProductFieldCompareService fieldCompare, QuickFieldImportService quickFields,
            TenantProvider tenantProvider) {
        this.definitions = definitions;
        this.search = search;
        this.fieldCompare = fieldCompare;
        this.quickFields = quickFields;
        this.tenantProvider = tenantProvider;
    }

    // ---------------------------------------------------------------- catalogue

    @GetMapping
    public List<ProductGroupView> groups() {
        return definitions.groups(tenantId());
    }

    /** Global search, optionally limited to one product group, across base products, products and fields. */
    @GetMapping("/search")
    public ProductSearchService.Result searchCatalog(@RequestParam("q") String query,
            @RequestParam(value = "group", required = false) String group) {
        return search.search(tenantId(), group, query);
    }

    /** Every base product and product, the options of the field comparison picker. */
    @GetMapping("/compare/sources")
    public List<ProductFieldCompareService.Source> compareSources() {
        return fieldCompare.sources(tenantId());
    }

    /**
     * Compares the field definitions of two catalogue entries.
     *
     * <p>Either side may be a base product or a product, in any combination. The comparison is
     * read-only and answers the resolved rows with their differences.
     */
    @PostMapping("/compare")
    public ProductFieldCompareService.Result compareFields(
            @RequestBody ProductFieldCompareService.Request request) {
        return fieldCompare.compare(tenantId(), request);
    }

    /**
     * Creates a base product in a product group.
     *
     * @param groupId value of the built-in product group dictionary the base product belongs to
     */
    @PostMapping("/groups/{groupId}/base-products")
    public BaseProductSummary createBaseProduct(@PathVariable String groupId,
            @RequestBody BaseProductRequest request) {
        return definitions.createBaseProduct(tenantId(), groupId, request.name(), request.nickName(),
                request.description(), request.fieldMode());
    }

    // ------------------------------------------------------------- base products

    @GetMapping("/base-products/{id}")
    public BaseProductDetail baseProduct(@PathVariable String id) {
        return definitions.baseProductDetail(tenantId(), id);
    }

    @PatchMapping("/base-products/{id}")
    public BaseProductDetail updateBaseProduct(@PathVariable String id,
            @RequestBody BaseProductUpdate request) {
        definitions.updateBaseProduct(tenantId(), id, request.name(), request.nickName(),
                request.description(), request.sortOrder());
        return definitions.baseProductDetail(tenantId(), id);
    }

    @DeleteMapping("/base-products/{id}")
    public Map<String, Object> deleteBaseProduct(@PathVariable String id) {
        definitions.deleteBaseProduct(tenantId(), id);
        return Map.of("deleted", true);
    }

    @PostMapping("/base-products/{id}/fields")
    public BaseFieldView addField(@PathVariable String id, @RequestBody FieldRequest request) {
        return definitions.addBaseField(tenantId(), id, request);
    }

    /** Creates one business field per file header; returns the created field keys. */
    @PostMapping("/base-products/{id}/fields/from-headers")
    public Map<String, Object> importFieldsFromHeaders(@PathVariable String id,
            @RequestBody HeaderImportRequest request) {
        List<String> created = definitions.importBaseFieldsFromHeaders(tenantId(), id, request.headers());
        return Map.of("created", created);
    }

    /**
     * Creates one business field per CSV column, using the first row of the file as headers.
     *
     * <p>Columns matching an existing field are skipped; the fields are created as text, business,
     * required, in file order.
     *
     * @param id   base product identifier
     * @param file delimited file whose first row holds the column names
     */
    @PostMapping(value = "/base-products/{id}/fields/from-csv",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Map<String, Object> importFieldsFromCsv(@PathVariable String id,
            @RequestParam("file") MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw ApiException.invalid("Choose a CSV file to read the column names from");
        }
        try {
            List<String> headers = definitions.readCsvHeaders(file.getInputStream(),
                    file.getOriginalFilename());
            List<String> created = definitions.importBaseFieldsFromHeaders(tenantId(), id, headers);
            return Map.of("created", created, "headers", headers.size());
        } catch (java.io.IOException e) {
            throw ApiException.invalid("The uploaded file could not be read");
        }
    }

    /**
     * Analyses a file for the quick field dialog of a base product without creating anything.
     *
     * @param id      base product identifier
     * @param file    delimited or Excel file
     * @param options header row, column range, data row window, required mode and scan options
     */
    @PostMapping(value = "/base-products/{id}/fields/inspect",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public QuickFieldImportService.Analysis inspectBaseFields(@PathVariable String id,
            @RequestParam("file") MultipartFile file, @RequestParam Map<String, String> options) {
        return quickFields.inspectBase(tenantId(), id, contentOf(file), file.getOriginalFilename(),
                quickFieldOptions(options));
    }

    /** Returns one page of the quick field data preview of a base product. */
    @PostMapping(value = "/base-products/{id}/fields/rows",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public QuickFieldImportService.Page quickFieldRows(@PathVariable String id,
            @RequestParam("file") MultipartFile file, @RequestParam Map<String, String> options) {
        return quickFields.rowsBase(tenantId(), id, contentOf(file), file.getOriginalFilename(),
                quickFieldOptions(options));
    }

    /** Returns the last row and last column with content for the read window of a base product. */
    @PostMapping(value = "/base-products/{id}/fields/bounds",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public QuickFieldImportService.Bounds quickFieldBounds(@PathVariable String id,
            @RequestParam("file") MultipartFile file, @RequestParam Map<String, String> options) {
        definitions.baseFieldHeaders(tenantId(), id);
        return quickFields.bounds(tenantId(), contentOf(file), file.getOriginalFilename(),
                quickFieldOptions(options));
    }

    /**
     * Creates the reviewed columns on the base product, skipping headers it already defines.
     *
     * @param id      base product identifier
     * @param request column list with the required flag and value type chosen in the dialog
     */
    @PostMapping("/base-products/{id}/fields/from-columns")
    public Map<String, Object> importBaseFieldsFromColumns(@PathVariable String id,
            @RequestBody QuickFieldRequest request) {
        List<String> created = quickFields.createBase(tenantId(), id, request.fieldsOrEmpty());
        return Map.of("created", created);
    }

    @PatchMapping("/base-products/{id}/fields/{fieldId}")
    public BaseFieldView updateField(@PathVariable String id, @PathVariable String fieldId,
            @RequestBody FieldRequest request) {
        return definitions.updateBaseField(tenantId(), id, fieldId, request);
    }

    @DeleteMapping("/base-products/{id}/fields/{fieldId}")
    public Map<String, Object> deleteField(@PathVariable String id, @PathVariable String fieldId) {
        return Map.of("removedProductFields",
                definitions.deleteBaseField(tenantId(), id, fieldId));
    }

    @PostMapping("/base-products/{id}/fields/reorder")
    public BaseProductDetail reorderFields(@PathVariable String id,
            @RequestBody ReorderRequest request) {
        definitions.reorderBaseFields(tenantId(), id, request.fieldIds());
        return definitions.baseProductDetail(tenantId(), id);
    }

    /**
     * Marks one base product field as the key of the definition.
     *
     * @param id      base product identifier
     * @param request field to mark, {@code null} clears the marking
     */
    @PutMapping("/base-products/{id}/key-field")
    public BaseProductDetail setKeyField(@PathVariable String id, @RequestBody KeyFieldRequest request) {
        return definitions.setBaseKeyField(tenantId(), id, request.fieldId());
    }

    @PostMapping("/base-products/{id}/products")
    public ProductSummary createProduct(@PathVariable String id, @RequestBody ProductCreateRequest request) {
        return definitions.createProduct(tenantId(), id, request.name(), request.nickName(),
                request.description(), request.excludedFieldKeys());
    }

    // ------------------------------------------------------------------ products

    @GetMapping("/products/{id}")
    public ProductDetail product(@PathVariable String id) {
        return definitions.productDetail(tenantId(), id);
    }

    @PatchMapping("/products/{id}")
    public ProductDetail updateProduct(@PathVariable String id, @RequestBody ProductUpdate request) {
        definitions.updateProduct(tenantId(), id, request.name(), request.nickName(),
                request.description(), request.strictMatch());
        return definitions.productDetail(tenantId(), id);
    }

    @DeleteMapping("/products/{id}")
    public Map<String, Object> deleteProduct(@PathVariable String id) {
        definitions.deleteProduct(tenantId(), id);
        return Map.of("deleted", true);
    }

    /**
     * Defines one field inside a product of a standalone base product.
     *
     * @param id      product identifier
     * @param request complete field definition, as for a base product field
     */
    @PostMapping("/products/{id}/fields")
    public ProductFieldView addProductField(@PathVariable String id, @RequestBody FieldRequest request) {
        return definitions.addProductField(tenantId(), id, request);
    }

    /** Creates one field per CSV column inside a product of a standalone base product. */
    @PostMapping("/products/{id}/fields/from-headers")
    public Map<String, Object> importProductFieldsFromHeaders(@PathVariable String id,
            @RequestBody HeaderImportRequest request) {
        List<String> created = definitions.importProductFieldsFromHeaders(tenantId(), id, request.headers());
        return Map.of("created", created);
    }

    /**
     * Creates one field per CSV column inside a product of a standalone base product, using the first
     * row of the file as headers.
     *
     * @param id   product identifier
     * @param file delimited file whose first row holds the column names
     */
    @PostMapping(value = "/products/{id}/fields/from-csv",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Map<String, Object> importProductFieldsFromCsv(@PathVariable String id,
            @RequestParam("file") MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw ApiException.invalid("Choose a CSV file to read the column names from");
        }
        try {
            List<String> headers = definitions.readCsvHeaders(file.getInputStream(),
                    file.getOriginalFilename());
            List<String> created = definitions.importProductFieldsFromHeaders(tenantId(), id, headers);
            return Map.of("created", created, "headers", headers.size());
        } catch (java.io.IOException e) {
            throw ApiException.invalid("The uploaded file could not be read");
        }
    }

    /** Analyses a file for the quick field dialog of a product, without creating anything. */
    @PostMapping(value = "/products/{id}/fields/inspect",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public QuickFieldImportService.Analysis inspectProductFields(@PathVariable String id,
            @RequestParam("file") MultipartFile file, @RequestParam Map<String, String> options) {
        return quickFields.inspectProduct(tenantId(), id, contentOf(file), file.getOriginalFilename(),
                quickFieldOptions(options));
    }

    /** Returns one page of the quick field data preview of a product. */
    @PostMapping(value = "/products/{id}/fields/rows",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public QuickFieldImportService.Page quickFieldRowsOfProduct(@PathVariable String id,
            @RequestParam("file") MultipartFile file, @RequestParam Map<String, String> options) {
        return quickFields.rowsProduct(tenantId(), id, contentOf(file), file.getOriginalFilename(),
                quickFieldOptions(options));
    }

    /** Returns the last row and last column with content for the read window of a product. */
    @PostMapping(value = "/products/{id}/fields/bounds",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public QuickFieldImportService.Bounds quickFieldBoundsOfProduct(@PathVariable String id,
            @RequestParam("file") MultipartFile file, @RequestParam Map<String, String> options) {
        definitions.productFieldHeaders(tenantId(), id);
        return quickFields.bounds(tenantId(), contentOf(file), file.getOriginalFilename(),
                quickFieldOptions(options));
    }

    /** Creates the reviewed columns inside a product of a standalone base product. */
    @PostMapping("/products/{id}/fields/from-columns")
    public Map<String, Object> importProductFieldsFromColumns(@PathVariable String id,
            @RequestBody QuickFieldRequest request) {
        List<String> created = quickFields.createProduct(tenantId(), id, request.fieldsOrEmpty());
        return Map.of("created", created);
    }

    @PatchMapping("/products/{id}/fields/{fieldId}")
    public ProductFieldView updateProductField(@PathVariable String id, @PathVariable String fieldId,
            @RequestBody ProductFieldUpdateRequest request) {
        return definitions.updateProductField(tenantId(), id, fieldId, request.toUpdate());
    }

    @DeleteMapping("/products/{id}/fields/{fieldId}")
    public Map<String, Object> deleteProductField(@PathVariable String id, @PathVariable String fieldId) {
        definitions.deleteProductField(tenantId(), id, fieldId);
        return Map.of("deleted", true);
    }

    @PostMapping("/products/{id}/fields/reorder")
    public ProductDetail reorderProductFields(@PathVariable String id, @RequestBody ReorderRequest request) {
        return definitions.reorderProductFields(tenantId(), id, request.fieldIds());
    }

    @PostMapping("/products/{id}/sync")
    public ProductDetail syncProduct(@PathVariable String id,
            @RequestBody(required = false) SyncRequest request) {
        boolean addMissing = request != null && request.addMissing();
        return definitions.syncProduct(tenantId(), id, addMissing);
    }

    /**
     * Marks one field of a standalone product as the key of the product.
     *
     * @param id      product identifier
     * @param request field to mark, {@code null} clears the marking
     */
    @PutMapping("/products/{id}/key-field")
    public ProductDetail setProductKeyField(@PathVariable String id,
            @RequestBody KeyFieldRequest request) {
        return definitions.setProductKeyField(tenantId(), id, request.fieldId());
    }

    private String tenantId() {
        return tenantProvider.tenantId();
    }

    /**
     * Header import payload.
     *
     * @param headers column headers read from the first row of a CSV file
     */
    /** Reads the uploaded file, rejecting the request when the browser sent an empty part. */
    private static InputStream contentOf(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw ApiException.invalid("Choose a file to read the column names from");
        }
        try {
            return file.getInputStream();
        } catch (IOException e) {
            throw ApiException.invalid("The uploaded file could not be read");
        }
    }

    /** Maps the multipart form fields of the quick field dialog onto the service options. */
    private static QuickFieldImportService.Options quickFieldOptions(Map<String, String> params) {
        Map<String, String> values = params == null ? Map.of() : params;
        return new QuickFieldImportService.Options(
                integer(values.get("sheetIndex")), integer(values.get("headerRow")),
                integer(values.get("dataStartRow")), integer(values.get("dataEndRow")),
                integer(values.get("startColumn")), integer(values.get("endColumn")),
                bool(values.get("skipEmptyRows")), bool(values.get("trim")),
                headerCase(values.get("headerCase")), bool(values.get("ignoreBlankColumns")),
                integer(values.get("offset")), integer(values.get("limit")));
    }

    private static Integer integer(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Integer.valueOf(value.trim());
        } catch (NumberFormatException e) {
            throw ApiException.invalid("'" + value + "' is not a whole number");
        }
    }

    private static Boolean bool(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String text = value.trim();
        return "true".equalsIgnoreCase(text) || "on".equalsIgnoreCase(text) || "1".equals(text) ? Boolean.TRUE
                : "false".equalsIgnoreCase(text) || "off".equalsIgnoreCase(text) || "0".equals(text)
                        ? Boolean.FALSE : null;
    }

    private static QuickFieldImportService.HeaderCase headerCase(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return QuickFieldImportService.HeaderCase.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw ApiException.invalid("Unknown header case '" + value + "'");
        }
    }

    /**
     * Reviewed column list of the quick field dialog.
     *
     * @param fields column name, required flag and value type per field, in file order
     */
    public record QuickFieldRequest(List<QuickFieldItem> fields) {

        List<ProductDefinitionService.QuickField> fieldsOrEmpty() {
            if (fields == null || fields.isEmpty()) {
                throw ApiException.invalid("At least one column is required");
            }
            List<ProductDefinitionService.QuickField> mapped = new ArrayList<>(fields.size());
            for (QuickFieldItem item : fields) {
                if (item == null) {
                    continue;
                }
                mapped.add(new ProductDefinitionService.QuickField(item.header(), item.required(),
                        item.valueTypeId(), item.format(), Boolean.TRUE.equals(item.blankColumn())));
            }
            return mapped;
        }
    }

    /**
     * One reviewed column.
     *
     * @param header      column name
     * @param required    required flag chosen in the dialog
     * @param valueTypeId value type chosen in the dialog, {@code null} keeps text
     * @param format      value format spec chosen in the dialog, {@code null} keeps automatic recognition
     * @param blankColumn true when the column carries no header name and was numbered {@code $colN};
     *                    the field keeps the mark and holds the definition in strict matching mode
     */
    public record QuickFieldItem(String header, boolean required, String valueTypeId, String format,
            Boolean blankColumn) {
    }

    public record HeaderImportRequest(List<String> headers) {

        public HeaderImportRequest {
            headers = headers == null ? List.of() : List.copyOf(headers);
        }
    }

    /**
     * New base product payload.
     *
     * @param name        display name, unique per product group
     * @param nickName    optional alias, unique per product group
     * @param description free form note
     * @param fieldMode   {@code INHERIT} (default) when the base product defines the fields its products
     *                    inherit, {@code STANDALONE} when every product defines its own fields
     */
    public record BaseProductRequest(String name, String nickName, String description, String fieldMode) {
    }

    /**
     * Base product update payload.
     *
     * @param name        display name
     * @param nickName    optional alias
     * @param description free form note
     * @param sortOrder   display order within the product group
     */
    public record BaseProductUpdate(String name, String nickName, String description, Integer sortOrder) {
    }

    /**
     * New product payload.
     *
     * @param code               globally unique product code
     * @param name               display name
     * @param description        free form note
     * @param excludedFieldKeys  base field keys skipped while copying
     */
    public record ProductCreateRequest(String name, String nickName, String description,
            List<String> excludedFieldKeys) {

        public ProductCreateRequest {
            excludedFieldKeys = excludedFieldKeys == null ? List.of() : List.copyOf(excludedFieldKeys);
        }
    }

    /**
     * Product field update payload.
     *
     * @param required    required flag
     * @param sortOrder   display order inside the product
     * @param tags        tag ids
     * @param remark      product specific note
     * @param validationExpr validation expression, {@code null} keeps the stored one
     * @param fieldKey    internal key, only for a field the product defines itself
     * @param header      column header, only for a field the product defines itself
     * @param aliases     alternative headers, only for a field the product defines itself
     * @param valueTypeId value type id, only for a field the product defines itself
     * @param roleId      role type id, only for a field the product defines itself
     * @param format      value format spec, only for a field the product defines itself
     */
    public record ProductFieldUpdateRequest(boolean required, int sortOrder, List<String> tags,
            String remark, String validationExpr, String fieldKey, String header, List<String> aliases,
            String valueTypeId, String roleId, String format) {

        ProductFieldUpdate toUpdate() {
            return new ProductFieldUpdate(required, sortOrder, tags, remark, validationExpr, fieldKey,
                    header, aliases, valueTypeId, roleId, format);
        }
    }

    /**
     * Product update payload.
     *
     * @param name        display name; unchanged when blank
     * @param description free form note; unchanged when {@code null}
     * @param strictMatch strict field order matching on import; unchanged when {@code null}
     */
    public record ProductUpdate(String name, String nickName, String description, Boolean strictMatch) {
    }

    /**
     * Field reorder payload.
     *
     * @param fieldIds field ids in the new order
     */
    public record ReorderRequest(List<String> fieldIds) {

        public ReorderRequest {
            fieldIds = fieldIds == null ? List.of() : List.copyOf(fieldIds);
        }
    }

    /**
     * Sync payload.
     *
     * @param addMissing true to append base product fields missing from the product
     */
    public record SyncRequest(boolean addMissing) {
    }

    /**
     * Key field payload.
     *
     * @param fieldId field to mark as the key, {@code null} or blank clears the marking
     */
    public record KeyFieldRequest(String fieldId) {
    }
}
