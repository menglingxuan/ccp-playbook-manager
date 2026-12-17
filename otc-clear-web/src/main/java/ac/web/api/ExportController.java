package ac.web.api;

import ac.core.common.PageQuery;
import ac.core.persistence.ExportFilter;
import ac.core.service.export.ExportCompareService;
import ac.core.service.export.ExportPrecheck;
import ac.core.service.export.ExportRequest;
import ac.core.service.export.ExportResult;
import ac.core.service.export.ExportService;
import ac.core.service.meta.RequiredMeta;
import ac.core.service.validation.ValidationService;
import ac.domain.validation.ValidationOptions;
import ac.web.config.TenantProvider;
import ac.web.dto.ViewMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** CSV export endpoints. */
@RestController
@RequestMapping("/api/exports")
public class ExportController {

    private final ExportService exportService;
    private final ac.core.service.export.ExportBrowseService browseService;
    private final ExportCompareService compareService;
    private final ValidationService validationService;
    private final ac.core.persistence.ProductRepository productRepository;
    private final ac.core.persistence.BaseProductRepository baseRepository;
    private final ac.core.persistence.MetaRepository metaRepository;
    private final TenantProvider tenantProvider;
    private final ac.core.common.JsonSupport json;

    public ExportController(ExportService exportService,
            ac.core.service.export.ExportBrowseService browseService,
            ExportCompareService compareService,
            ValidationService validationService,
            ac.core.persistence.ProductRepository productRepository,
            ac.core.persistence.BaseProductRepository baseRepository,
            ac.core.persistence.MetaRepository metaRepository,
            TenantProvider tenantProvider,
            ac.core.common.JsonSupport json) {
        this.exportService = exportService;
        this.browseService = browseService;
        this.compareService = compareService;
        this.validationService = validationService;
        this.productRepository = productRepository;
        this.baseRepository = baseRepository;
        this.metaRepository = metaRepository;
        this.tenantProvider = tenantProvider;
        this.json = json;
    }

    @PostMapping("/precheck")
    public ExportPrecheck precheck(@RequestBody ExportRequest request) {
        return exportService.precheck(tenantProvider.tenantId(), request);
    }

    @PostMapping
    public ExportResult export(@RequestBody ExportRequest request) {
        return exportService.export(tenantProvider.tenantId(), request);
    }

    @GetMapping
    public Map<String, Object> history(@RequestParam(required = false, name = "q") String query,
            @RequestParam(required = false) String product,
            @RequestParam(required = false) String batchId,
            @RequestParam(required = false) String tags,
            @RequestParam(required = false, name = "tag") String legacyTag,
            @RequestParam(required = false) String tagMode,
            @RequestParam(required = false) Boolean favorite,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) String sort,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        String tenantId = tenantProvider.tenantId();
        List<String> tagList = new java.util.ArrayList<>();
        for (String raw : (tags != null ? tags : legacyTag == null ? "" : legacyTag).split(",")) {
            if (!raw.isBlank()) {
                tagList.add(raw.trim());
            }
        }
        ExportFilter filter = new ExportFilter(query, product, batchId, tagList, tagMode, favorite,
                parseDate(from), parseDate(to), sort, PageQuery.of(page, size));
        var result = exportService.history(tenantId, filter);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("items", result.items().stream().map(job -> view(tenantId, job)).toList());
        body.put("page", result.page());
        body.put("size", result.size());
        body.put("total", result.total());
        body.put("totalPages", result.totalPages());
        return body;
    }

    /** One stored export record, in the shape the list and the browser page use. */
    @GetMapping("/{id}")
    public Map<String, Object> detail(@PathVariable String id) {
        String tenantId = tenantProvider.tenantId();
        return view(tenantId, exportService.requireJob(tenantId, id));
    }

    /**
     * One window of the stored rows of a record, filtered by the expression language of the batch
     * console.
     *
     * @param q    expression such as {@code [Notional]:decimal:&gt;1000} or bare text, blank for every row
     * @param from zero based index of the first row of the window among the matches
     * @param size rows of the window, capped at {@value ac.core.service.export.ExportBrowseService#MAX_WINDOW}
     * @param sort {@code row} (file order), {@code key_asc} or {@code key_desc} by the product key
     * @param filter {@code all} (default), {@code formula} or {@code error} rows only
     */
    @GetMapping("/{id}/rows")
    public ac.core.service.export.ExportBrowseService.Browse rows(@PathVariable String id,
            @RequestParam(required = false, name = "q") String query,
            @RequestParam(required = false) Integer from,
            @RequestParam(required = false) Integer size,
            @RequestParam(required = false) String sort,
            @RequestParam(required = false) String filter) {
        return browseService.browse(tenantProvider.tenantId(), id, query, from, size, sort, filter);
    }

    /** Stars or unstars one record, the favorites panel of the browser reads them back. */
    @PatchMapping("/{id}/favorite")
    public Map<String, Object> favorite(@PathVariable String id, @RequestBody Map<String, Object> body) {
        Object value = body == null ? null : body.get("favorite");
        boolean favorite = value instanceof Boolean flag ? flag : Boolean.parseBoolean(String.valueOf(value));
        boolean stored = exportService.updateFavorite(tenantProvider.tenantId(), id, favorite);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", id);
        result.put("favorite", stored);
        return result;
    }

    /** Replaces the tags of one record; an empty list clears them. */
    @PatchMapping("/{id}/tags")
    public Map<String, Object> tags(@PathVariable String id, @RequestBody Map<String, Object> body) {
        List<String> raw = new java.util.ArrayList<>();
        Object value = body == null ? null : body.get("tags");
        if (value instanceof List<?> list) {
            list.forEach(item -> raw.add(item == null ? null : String.valueOf(item)));
        }
        List<String> stored = exportService.updateTags(tenantProvider.tenantId(), id, raw);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", id);
        result.put("tags", stored);
        return result;
    }

    /**
     * Tag counters of the records the filter selects, so the browser can offer a tag filter without
     * loading every record first.
     *
     * @param q       scoped search expression, as the list takes it
     * @param product product filter
     */
    @GetMapping("/tags")
    public Map<String, Object> tagFacets(@RequestParam(required = false, name = "q") String query,
            @RequestParam(required = false) String product) {
        ExportFilter filter = new ExportFilter(query, product, null, null, null, null,
                PageQuery.of(1, 1));
        return Map.of("items", exportService.tagFacets(tenantProvider.tenantId(), filter));
    }

    /** List view of one record: the stored columns plus what the page can offer for it. */
    private Map<String, Object> view(String tenantId, ac.core.persistence.ExportJobRow job) {
        Map<String, Object> view = new LinkedHashMap<>(ViewMapper.exportJob(job));
        view.put("options", json.toMapOrEmpty(job.optionsJson()));
        view.put("favorite", job.favorite());
        view.put("tags", job.tagList());
        view.put("fileExists", exportService.fileExists(tenantId, job));
        view.put("downloadUrl", "/api/exports/" + job.id() + "/download");
        // the base product and its group label the record the way the batch console labels a batch
        productMeta(tenantId, job.productId()).forEach(view::putIfAbsent);
        // the workbook the recalculation kept, offered next to the CSV for tracing a formula
        ExportService.KeptFile workbook = exportService.recalcWorkbook(job);
        view.put("recalcWorkbook", workbook == null ? null : Map.of(
                "fileName", workbook.fileName(),
                "size", workbook.size(),
                "exists", exportService.recalcWorkbookExists(tenantId, job),
                "downloadUrl", "/api/exports/" + job.id() + "/recalc-workbook"));
        // the formulas the run worked on; the row browser reads them to show a formula per cell
        ExportService.KeptFile formulas = exportService.recalcFormulas(job);
        view.put("recalcFormulas", formulas == null ? null : Map.of(
                "fileName", formulas.fileName(),
                "size", formulas.size(),
                "exists", exportService.recalcFormulasFile(tenantId, job) != null));
        return view;
    }

    /**
     * Base product and product group names of one product.
     *
     * @param productId product of the record, may be null
     * @return map with {@code baseProductName} and {@code productGroupName}, either may be missing
     */
    private Map<String, Object> productMeta(String tenantId, String productId) {
        Map<String, Object> meta = new LinkedHashMap<>();
        if (productId == null || productId.isBlank()) {
            return meta;
        }
        productRepository.findById(tenantId, productId)
                .flatMap(product -> baseRepository.findById(tenantId, product.baseProductId()))
                .ifPresent(base -> {
                    meta.put("baseProductName", base.name());
                    if (base.groupId() != null && !base.groupId().isBlank()) {
                        metaRepository.item(tenantId, RequiredMeta.BASE_PRODUCT_GROUP_SET_ID, base.groupId())
                                .ifPresent(group -> meta.put("productGroupName", group.label()));
                    }
                });
        return meta;
    }

    /** Removes one stored export together with its file. */
    @DeleteMapping("/{id}")
    public Map<String, Object> delete(@PathVariable String id) {
        exportService.delete(tenantProvider.tenantId(), id);
        return Map.of("deleted", true);
    }

    /**
     * Compares this export record with another one of the tenant; the result is returned only and
     * never stored.
     *
     * @param body {@code rightExportId}, {@code mode} ({@code FIELDS} / {@code VALUES}), {@code align}
     *             ({@code ROW} / {@code COLUMN}) with {@code leftFieldKey} and {@code rightFieldKey}
     *             for {@code COLUMN}, and {@code compareOrder}
     */
    @PostMapping("/{id}/compare")
    public ExportCompareService.Result compare(@PathVariable String id,
            @RequestBody ExportCompareService.Request body) {
        return compareService.compare(tenantProvider.tenantId(), id, body);
    }

    private static java.time.LocalDate parseDate(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return java.time.LocalDate.parse(value.trim());
        } catch (java.time.format.DateTimeParseException e) {
            throw ac.core.common.ApiException.invalid("Invalid date '" + value + "', expected yyyy-MM-dd");
        }
    }

    /** Sets or clears the free text remark of an export record. */
    @PatchMapping("/{id}/note")
    public Map<String, Object> note(@PathVariable String id, @RequestBody Map<String, String> body) {
        String note = exportService.updateNote(tenantProvider.tenantId(), id, body.get("note"));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", id);
        result.put("note", note);
        return result;
    }

    /**
     * Renames one export record.
     *
     * <p>A blank name restores the default, which is the stored file name.
     */
    @PatchMapping("/{id}/name")
    public Map<String, Object> name(@PathVariable String id, @RequestBody Map<String, String> body) {
        String name = exportService.updateName(tenantProvider.tenantId(), id, body.get("name"));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", id);
        result.put("name", name);
        return result;
    }

    /** Preview of a stored export: header row plus the first data rows. */
    @GetMapping("/{id}/preview")    public ExportService.ExportPreview preview(@PathVariable String id,
            @RequestParam(required = false, name = "limit", defaultValue = "100") int limit) {
        return exportService.preview(tenantProvider.tenantId(), id, limit);
    }

    /**
     * Validates the rows of one stored export record against the field rules of its product; nothing is
     * stored and nothing is blocked.
     *
     * @param row        1-based data row to check, omitted checks the whole record
     * @param ignoreCase match values case-insensitively, default {@code false}
     * @param skipBlank  leave blank values unchecked, default {@code true}
     */
    @GetMapping("/{id}/validation")
    public ValidationService.Result validation(@PathVariable String id,
            @RequestParam(required = false, name = "row") Integer row,
            @RequestParam(required = false, defaultValue = "false") boolean ignoreCase,
            @RequestParam(required = false, defaultValue = "true") boolean skipBlank) {
        return validationService.validateExport(tenantProvider.tenantId(), id, row,
                new ValidationOptions(ignoreCase, skipBlank));
    }

    @GetMapping("/{id}/download")
    public ResponseEntity<Resource> download(@PathVariable String id) {
        var job = exportService.requireJob(tenantProvider.tenantId(), id);
        // the stored file keeps the numbered names of the blank columns; the download clears them
        Resource body = exportService.downloadCsv(tenantProvider.tenantId(), id);
        ContentDisposition disposition = ContentDisposition.attachment()
                .filename(job.fileName(), StandardCharsets.UTF_8)
                .build();
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .contentType(MediaType.parseMediaType("text/csv; charset=UTF-8"))
                .body(body);
    }

    /**
     * Downloads the workbook the formula recalculation of this export kept.
     *
     * <p>It holds the case values written back onto the batch baseline, the restored formulas and a
     * comment on every cell that could not be computed, so a failed formula can be traced by hand.
     */
    @GetMapping("/{id}/recalc-workbook")
    public ResponseEntity<Resource> recalcWorkbook(@PathVariable String id) {
        String tenantId = tenantProvider.tenantId();
        var job = exportService.requireJob(tenantId, id);
        Path path = exportService.requireRecalcWorkbook(tenantId, id);
        var kept = exportService.recalcWorkbook(job);
        String fileName = kept == null ? "recalc.xlsx" : kept.fileName();
        ContentDisposition disposition = ContentDisposition.attachment()
                .filename(fileName, StandardCharsets.UTF_8)
                .build();
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .contentType(MediaType.parseMediaType(
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .body(new FileSystemResource(path));
    }
}
