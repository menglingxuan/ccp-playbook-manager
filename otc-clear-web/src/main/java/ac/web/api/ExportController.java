package ac.web.api;

import ac.core.common.PageQuery;
import ac.core.persistence.ExportFilter;
import ac.core.service.export.ExportCompareService;
import ac.core.service.export.ExportPrecheck;
import ac.core.service.export.ExportRequest;
import ac.core.service.export.ExportResult;
import ac.core.service.export.ExportService;
import ac.core.service.validation.ValidationService;
import ac.domain.validation.ValidationOptions;
import ac.web.config.TenantProvider;
import ac.web.dto.ViewMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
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
    private final ExportCompareService compareService;
    private final ValidationService validationService;
    private final TenantProvider tenantProvider;
    private final ac.core.common.JsonSupport json;

    public ExportController(ExportService exportService, ExportCompareService compareService,
            ValidationService validationService, TenantProvider tenantProvider,
            ac.core.common.JsonSupport json) {
        this.exportService = exportService;
        this.compareService = compareService;
        this.validationService = validationService;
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
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) String sort,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        String tenantId = tenantProvider.tenantId();
        ExportFilter filter = new ExportFilter(query, product, batchId, parseDate(from), parseDate(to), sort,
                PageQuery.of(page, size));
        var result = exportService.history(tenantId, filter);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("items", result.items().stream().map(job -> {
            Map<String, Object> view = new LinkedHashMap<>(ViewMapper.exportJob(job));
            view.put("options", json.toMapOrEmpty(job.optionsJson()));
            view.put("fileExists", exportService.fileExists(tenantId, job));
            view.put("downloadUrl", "/api/exports/" + job.id() + "/download");
            return view;
        }).toList());
        body.put("page", result.page());
        body.put("size", result.size());
        body.put("total", result.total());
        body.put("totalPages", result.totalPages());
        return body;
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
        Path path = exportService.requireFile(tenantProvider.tenantId(), id);
        ContentDisposition disposition = ContentDisposition.attachment()
                .filename(job.fileName(), StandardCharsets.UTF_8)
                .build();
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .contentType(MediaType.parseMediaType("text/csv; charset=UTF-8"))
                .body(new FileSystemResource(path));
    }
}
