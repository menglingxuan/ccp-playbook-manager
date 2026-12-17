package ac.core.service.export;

import ac.core.common.ApiException;
import ac.core.common.Ids;
import ac.core.common.JsonSupport;
import ac.core.common.PageQuery;
import ac.core.common.PageResult;
import ac.core.common.TimeProvider;
import ac.core.persistence.ExportFilter;
import ac.core.persistence.ExportJobRepository;
import ac.core.persistence.ExportJobRow;
import ac.core.persistence.ImportBatchRepository;
import ac.core.persistence.ImportBatchRow;
import ac.core.persistence.TestCaseRecord;
import ac.core.persistence.TestCaseRepository;
import ac.core.service.DataLayout;
import ac.core.service.baseline.BaselineStore;
import ac.core.service.cases.CaseJsonCodec;
import ac.core.service.cases.CaseService;
import ac.core.service.product.ProductCatalog;
import ac.domain.casefile.CellTexts;
import ac.core.service.settings.SettingsService;
import ac.domain.casefile.ValidationIssue;
import ac.domain.export.CsvFormatOptions;
import ac.domain.export.CsvHeaderRewriter;
import ac.domain.export.CsvWriter;
import ac.domain.export.ManagedColumnScope;
import ac.domain.layout.ManagedColumnKeys;
import ac.domain.product.FieldCodec;
import ac.domain.product.FieldDef;
import ac.domain.product.ProductSchema;
import ac.domain.table.CsvParseOptions;
import ac.domain.table.CsvTableReader;
import ac.domain.table.RawRow;
import ac.domain.table.RawTable;
import ac.domain.table.TableLimits;
import ac.domain.table.WorkbookRecalculator;
import java.io.BufferedInputStream;
import java.io.BufferedWriter;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Builds CSV exports with a stable column order, including duplicated headers. */
@Slf4j
@Service
public class ExportService {

    private static final DateTimeFormatter FILE_STAMP = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss");
    /** Upper bound of the rows returned by the preview endpoint. */
    private static final int PREVIEW_MAX_ROWS = 500;
    /** Upper bound of the rows one rule validation run reads back from the CSV. */
    private static final int VALIDATION_MAX_ROWS = 2000;
    /** Failed formula cells stored per export record; the count keeps the full total. */
    private static final int FORMULA_ERROR_LIMIT = 200;
    /** Upper bound of the user tags of one record. */
    private static final int MAX_TAGS = 10;
    /** Upper bound of a single tag. */
    private static final int MAX_TAG_LENGTH = 32;
    /** Upper bound of the display name of a record, matching the column width. */
    private static final int NAME_MAX = 256;

    private final CaseService caseService;
    private final TestCaseRepository caseRepository;
    private final ImportBatchRepository batchRepository;
    private final ProductCatalog products;
    private final CaseJsonCodec codec;
    private final JsonSupport json;
    private final TimeProvider time;
    private final DataLayout dataLayout;
    private final ExportJobRepository exportRepository;
    private final SettingsService settings;
    private final BaselineStore baselines;

    public ExportService(CaseService caseService, TestCaseRepository caseRepository,
            ImportBatchRepository batchRepository, ProductCatalog products, CaseJsonCodec codec,
            JsonSupport json, TimeProvider time, DataLayout dataLayout, ExportJobRepository exportRepository,
            SettingsService settings, BaselineStore baselines) {
        this.caseService = caseService;
        this.caseRepository = caseRepository;
        this.batchRepository = batchRepository;
        this.products = products;
        this.codec = codec;
        this.json = json;
        this.time = time;
        this.dataLayout = dataLayout;
        this.exportRepository = exportRepository;
        this.settings = settings;
        this.baselines = baselines;
    }

    /** Everything a request resolves once: options, output columns, overrides and the batch header. */
    private record ResolvedCase(CsvFormatOptions options, List<Column> columns, Overlay overlay,
            Recalculated recalculated, ImportBatchRow batch) {
    }

    public ExportPrecheck precheck(String tenantId, ExportRequest request) {
        List<ValidationIssue> issues = new ArrayList<>();
        return precheck(tenantId, request, issues);
    }

    /** Precheck that also reports the recalculation warnings it produced. */
    private ExportPrecheck precheck(String tenantId, ExportRequest request, List<ValidationIssue> issues) {
        Selection selection = select(tenantId, request);
        return precheck(request, selection, resolve(tenantId, request, selection, issues, null), issues);
    }

    /**
     * Resolves the request once: settings, columns, overrides, recalculation and the batch row.
     *
     * <p>The batch is looked up once instead of once per exported row, and the tenant export options
     * are read once instead of once per helper.
     *
     * @param recalcWorkbook file the recalculated workbook is kept in, {@code null} keeps nothing
     */
    private ResolvedCase resolve(String tenantId, ExportRequest request, Selection selection,
            List<ValidationIssue> issues, Path recalcWorkbook) {
        CsvFormatOptions options = options(tenantId, request);
        ImportBatchRow batch = request.batchId() == null ? null
                : batchRepository.find(tenantId, request.batchId()).orElse(null);
        List<Column> columns = columns(request, selection, options, batch);
        Overlay overlay = overlay(tenantId, request, selection);
        Recalculated recalculated = recalculate(tenantId, request, selection, overlay, issues,
                recalcWorkbook);
        return new ResolvedCase(options, columns, overlay, recalculated, batch);
    }

    private ExportPrecheck precheck(ExportRequest request, Selection selection, ResolvedCase resolved,
            List<ValidationIssue> issues) {
        Set<String> keys = new LinkedHashSet<>();
        // a required field only matters when it is part of the columns being written
        Set<String> written = new LinkedHashSet<>();
        resolved.columns().forEach(column -> {
            if (column.fieldKey() != null) {
                written.add(column.fieldKey());
            }
        });
        for (TestCaseRecord record : selection.records()) {
            Values values = values(selection.schema(), record, resolved.overlay());
            for (FieldDef required : selection.schema().requiredFields()) {
                if (!written.contains(required.key())) {
                    continue;
                }
                String value = values.texts().trade(required.key());
                if (value == null || value.isBlank()) {
                    issues.add(ValidationIssue.error("REQUIRED_VALUE_MISSING",
                                    "Required field '" + required.header() + "' is empty")
                            .atRow(record.rowNo()).forField(required.key()));
                }
            }
            String keyValue = keyValue(selection.schema(), values.texts());
            if (keyValue != null && !keyValue.isBlank() && !keys.add(keyValue)) {
                issues.add(ValidationIssue.error("KEY_DUPLICATE", "Key field value '" + keyValue
                                + "' appears more than once")
                        .atRow(record.rowNo()));
            }
        }
        ImportBatchRow batch = resolved.batch();
        if (batch != null && batch.schemaHash() != null
                && !batch.schemaHash().equals(selection.schema().schemaHash())) {
            issues.add(ValidationIssue.warn("SCHEMA_HASH_MISMATCH",
                    "The product definition changed since this batch was imported"));
        }

        List<Column> columns = resolved.columns();
        List<String> headers = columns.stream().map(Column::header).toList();
        TestCaseRecord first = selection.records().isEmpty() ? null : selection.records().get(0);
        List<String> sample = List.of();
        if (first != null) {
            Values values = values(selection.schema(), first, resolved.overlay());
            Map<String, String> computed = resolved.recalculated().values().getOrDefault(first.id(), Map.of());
            sample = columns.stream()
                    .map(column -> cellValue(selection.schema(), values.texts(), column, computed))
                    .toList();
        }
        boolean valid = issues.stream().noneMatch(issue -> issue.level() == ac.domain.casefile.IssueLevel.ERROR);
        return new ExportPrecheck(valid && !selection.records().isEmpty(), selection.records().size(),
                headers, sample, issues);
    }

    @Transactional
    public ExportResult export(String tenantId, ExportRequest request) {
        Selection selection = select(tenantId, request);
        if (selection.records().isEmpty()) {
            throw ApiException.invalid("Nothing to export");
        }
        // Precheck only validates stored values; recalculation runs once below, on the real content.
        List<ValidationIssue> precheckIssues = new ArrayList<>();
        ExportRequest storedRequest = new ExportRequest(request.batchId(), request.caseIds(),
                request.options(), Boolean.FALSE, request.overrides());
        ExportPrecheck precheck = precheck(storedRequest, selection,
                resolve(tenantId, storedRequest, selection, precheckIssues, null), precheckIssues);
        if (!precheck.valid()) {
            throw new ApiException(ac.core.common.ErrorCode.INVALID_REQUEST,
                    "Export precheck failed", Map.of("issues", precheck.issues()));
        }

        LocalDate today = LocalDate.now(TimeProvider.DISPLAY_ZONE);
        String fileName = "%s_%s_%s.csv".formatted(fileSlug(selection.schema().name()),
                Ids.shortId(request.batchId() != null ? request.batchId() : Ids.newId()),
                LocalDateTime.now(TimeProvider.DISPLAY_ZONE).format(FILE_STAMP));
        Path directory = dataLayout.exportsDir(tenantId, today);
        // the recalculated workbook is kept next to the CSV, so one folder holds everything of the record
        Path workbook = directory.resolve(fileName.substring(0, fileName.length() - ".csv".length())
                + ".recalc.xlsx");

        List<ValidationIssue> issues = new ArrayList<>();
        ResolvedCase resolved = resolve(tenantId, request, selection, issues, workbook);
        // a formula that cannot be recomputed blocks the run unless the caller asked to accept the
        // error text in the CSV; the precheck above only sees the stored values, so the
        // recalculation errors are checked here, before anything is written
        List<ValidationIssue> recalculationErrors = issues.stream()
                .filter(issue -> issue.level() == ac.domain.casefile.IssueLevel.ERROR)
                .toList();
        if (!recalculationErrors.isEmpty()) {
            // the workbook describes a run that is refused, so it must not survive as a record
            deleteQuietly(workbook);
            throw new ApiException(ac.core.common.ErrorCode.INVALID_REQUEST,
                    "Formulas could not be recalculated",
                    Map.of("issues", recalculationErrors,
                            "hint", "Turn formula recalculation off to export the stored values, or"
                                    + " enable the formula error override to write the error text"));
        }
        CsvContent content = content(selection, resolved);
        List<String> headers = content.headers();
        List<List<String>> rows = content.rows();
        List<ExportResult.ExportOverrideView> overrides = overrideViews(resolved.overlay());
        CsvFormatOptions options = resolved.options();
        // the numbered names of the blank columns are remembered in the record, so a later download
        // can clear them again whatever happened to the product definition in the meantime
        boolean clearBlankNames = request.options() == null || request.options().blankHeadersEnabled();
        List<String> blankColumns = clearBlankNames
                ? blankColumnHeaders(selection, resolved.columns()) : List.of();

        Path temp = directory.resolve(fileName + ".tmp");
        Path target = dataLayout.resolveInside(directory, fileName);
        try (BufferedWriter writer = Files.newBufferedWriter(temp, StandardCharsets.UTF_8)) {
            CsvWriter.write(writer, options, headers, rows);
        } catch (IOException e) {
            deleteQuietly(temp);
            // nothing was recorded, so the workbook of the run must not stay behind either
            deleteQuietly(workbook);
            log.warn("Cannot write export file {}", target, e);
            throw new ApiException(ac.core.common.ErrorCode.INTERNAL_ERROR,
                    "The export file could not be written, check the free space of the data directory");
        }
        try {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            deleteQuietly(temp);
            deleteQuietly(workbook);
            log.warn("Cannot finalize export file {}", target, e);
            throw new ApiException(ac.core.common.ErrorCode.INTERNAL_ERROR,
                    "The export file could not be finalized, check the free space of the data directory");
        }

        long size;
        try {
            size = Files.size(target);
        } catch (IOException e) {
            size = 0;
        }
        String exportId = Ids.newId();
        String scopeBatchId = request.batchId() != null ? request.batchId() : selectionBatchId(selection);
        String relativePath = dataLayout.tenantRoot(tenantId).relativize(target).toString().replace('\\', '/');
        Map<String, Object> storedOptions = new LinkedHashMap<>();
        storedOptions.put("delimiter", String.valueOf(options.delimiter()));
        storedOptions.put("quoteAll", options.quoteAll());
        storedOptions.put("managedColumns", options.managedColumns().name());
        if (options.managedColumns() == ManagedColumnScope.CUSTOM) {
            storedOptions.put("columns", options.columns());
        }
        storedOptions.put("bom", options.bom());
        storedOptions.put("lineEnding", options.lineEnding().equals("\n") ? "LF" : "CRLF");
        // stored so the row browser knows whether the first record of the file is a header
        storedOptions.put("includeHeader", options.includeHeader());
        // whether a download clears the blank column names, and which names those are
        storedOptions.put("blankHeaders", clearBlankNames);
        if (!blankColumns.isEmpty()) {
            storedOptions.put("blankColumnHeaders", blankColumns);
        }
        if (!overrides.isEmpty()) {
            storedOptions.put("overrides", overrides);
        }
        List<WorkbookRecalculator.FailedCell> formulaErrors = resolved.recalculated().failures();
        if (!formulaErrors.isEmpty()) {
            storedOptions.put("forceFormulaErrors", true);
            storedOptions.put("formulaErrorCount", formulaErrors.size());
            storedOptions.put("formulaErrors", formulaErrorViews(formulaErrors, exportRows(selection)));
        }
        // the workbook of the recalculation is kept with the record: it holds the formulas and the
        // values they were computed from, which is what a failed formula has to be traced in
        if (Files.isRegularFile(workbook)) {
            if (!blankColumns.isEmpty() && resolved.batch() != null) {
                WorkbookRecalculator.clearHeaderNames(workbook, resolved.batch().sheetName(),
                        resolved.batch().headerRowIndex(), blankColumns);
            }
            Map<String, Object> kept = new LinkedHashMap<>();
            kept.put("fileName", workbook.getFileName().toString());
            kept.put("storagePath", dataLayout.tenantRoot(tenantId).relativize(workbook).toString()
                    .replace('\\', '/'));
            try {
                kept.put("size", Files.size(workbook));
            } catch (IOException e) {
                kept.put("size", 0L);
            }
            storedOptions.put("recalcWorkbook", kept);
        }
        // the CSV keeps only the values, so the formulas of the run are stored next to it: the record
        // browser shows which formula produced the value of every exported cell
        if (resolved.recalculated().ran()) {
            Path formulas = writeFormulas(directory, fileName, selection, resolved, headers);
            if (formulas != null) {
                Map<String, Object> kept = new LinkedHashMap<>();
                kept.put("fileName", formulas.getFileName().toString());
                kept.put("storagePath", dataLayout.tenantRoot(tenantId).relativize(formulas).toString()
                        .replace('\\', '/'));
                try {
                    kept.put("size", Files.size(formulas));
                } catch (IOException e) {
                    kept.put("size", 0L);
                }
                storedOptions.put("recalcFormulas", kept);
            }
        }
        ExportJobRow job = new ExportJobRow(exportId, tenantId, selection.schema().id(),
                selection.schema().name(),
                request.batchId() != null ? "BATCH" : "SELECTION", scopeBatchId, rows.size(),
                // the name defaults to the file name; the console lets the user rename it later
                fileName, fileName, relativePath, size, json.toJson(storedOptions),
                "COMPLETED", null, null, false, null, "system", time.nowUtc());
        exportRepository.insert(job);

        return new ExportResult(exportId, fileName, rows.size(), size, TimeProvider.display(job.createdAt()),
                issues.stream().map(ValidationIssue::message).toList(), overrides, formulaErrors.size());
    }

    /**
     * One-based data row of every exported case inside the CSV file.
     *
     * <p>A failed formula cell is located in the source workbook, which the vertical view of the
     * export cannot relate to the written file; the row it ended up in has to be recorded instead.
     *
     * @param selection records in export order
     * @return case id to one-based CSV data row
     */
    private static Map<String, Integer> exportRows(Selection selection) {
        Map<String, Integer> rows = new LinkedHashMap<>();
        List<TestCaseRecord> records = selection.records();
        for (int index = 0; index < records.size(); index++) {
            rows.putIfAbsent(records.get(index).id(), index + 1);
        }
        return rows;
    }

    /**
     * Stored view of the failed formula cells, capped so one record cannot grow without bound.
     *
     * @param failures failed cells of this export
     * @param exportRows one-based CSV data row of every exported case
     * @return list of maps ready for the options JSON
     */
    private List<Map<String, Object>> formulaErrorViews(List<WorkbookRecalculator.FailedCell> failures,
            Map<String, Integer> exportRows) {
        return failures.stream().limit(FORMULA_ERROR_LIMIT).map(failure -> {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("caseId", failure.caseId());
            view.put("fieldKey", failure.key());
            view.put("header", failure.header());
            view.put("column", failure.column());
            view.put("row", failure.row());
            Integer exportRow = exportRows.get(failure.caseId());
            if (exportRow != null) {
                // where the cell is in the written CSV, so the vertical view can badge that field
                view.put("exportRow", exportRow);
            }
            // the formula that failed, so the record explains itself without reopening the workbook
            view.put("formula", failure.formula() == null ? "" : failure.formula());
            view.put("error", failure.error());
            return view;
        }).toList();
    }

    public PageResult<ExportJobRow> history(String tenantId, PageQuery page) {
        return history(tenantId, new ExportFilter(page));
    }

    /** Filtered history of the export management panel. */
    public PageResult<ExportJobRow> history(String tenantId, ExportFilter filter) {
        return new PageResult<>(exportRepository.page(tenantId, filter), filter.page().page(),
                filter.page().size(), exportRepository.count(tenantId, filter));
    }

    /** True when the stored CSV of one export is still on disk. */
    public boolean fileExists(String tenantId, ExportJobRow job) {
        try {
            Path path = dataLayout.resolveInside(dataLayout.tenantRoot(tenantId), job.storagePath());
            return Files.isRegularFile(path);
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * One file kept next to the CSV of an export record.
     *
     * @param fileName    name the file was stored with
     * @param storagePath path relative to the tenant directory
     * @param size        size in bytes, zero when it could not be read
     */
    public record KeptFile(String fileName, String storagePath, long size) {
    }

    /**
     * Workbook kept by the recalculation of one export, {@code null} when the export did not
     * recalculate or the file is no longer there.
     */
    public KeptFile recalcWorkbook(ExportJobRow job) {
        return keptFile(job, "recalcWorkbook");
    }

    /**
     * Formulas the recalculation of one export worked on, {@code null} when the run kept none.
     *
     * <p>The formulas cannot be read back from the CSV, so they travel in a small side file next to
     * it: the console shows the formula of every exported cell with the value it produced.
     */
    public KeptFile recalcFormulas(ExportJobRow job) {
        return keptFile(job, "recalcFormulas");
    }

    /** Resolves the side file holding the formulas of one export, {@code null} when it is gone. */
    public Path recalcFormulasFile(String tenantId, ExportJobRow job) {
        KeptFile kept = recalcFormulas(job);
        if (kept == null) {
            return null;
        }
        try {
            Path path = dataLayout.resolveInside(dataLayout.tenantRoot(tenantId), kept.storagePath());
            return Files.isRegularFile(path) ? path : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private KeptFile keptFile(ExportJobRow job, String key) {
        Map<String, Object> options = json.toMapOrEmpty(job.optionsJson());
        Object raw = options.get(key);
        if (!(raw instanceof Map<?, ?> map)) {
            return null;
        }
        Object fileName = map.get("fileName");
        Object storagePath = map.get("storagePath");
        if (fileName == null || storagePath == null) {
            return null;
        }
        long size = map.get("size") instanceof Number number ? number.longValue() : 0L;
        return new KeptFile(String.valueOf(fileName), String.valueOf(storagePath), size);
    }

    /** True when the recalculated workbook of one export is still on disk. */
    public boolean recalcWorkbookExists(String tenantId, ExportJobRow job) {
        KeptFile kept = recalcWorkbook(job);
        if (kept == null) {
            return false;
        }
        try {
            return Files.isRegularFile(dataLayout.resolveInside(dataLayout.tenantRoot(tenantId),
                    kept.storagePath()));
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Resolves the download path of the recalculated workbook and verifies it stays inside. */
    public Path requireRecalcWorkbook(String tenantId, String exportId) {
        ExportJobRow job = requireJob(tenantId, exportId);
        KeptFile kept = recalcWorkbook(job);
        if (kept == null) {
            throw ApiException.notFound("This export kept no recalculated workbook");
        }
        Path path = dataLayout.resolveInside(dataLayout.tenantRoot(tenantId), kept.storagePath());
        if (!Files.isRegularFile(path)) {
            throw ApiException.notFound("The recalculated workbook is no longer available");
        }
        return path;
    }

    /** Removes one history entry together with its stored files. */
    @Transactional
    public void delete(String tenantId, String exportId) {
        ExportJobRow job = requireJob(tenantId, exportId);
        for (KeptFile kept : new KeptFile[] {recalcWorkbook(job), recalcFormulas(job)}) {
            if (kept == null) {
                continue;
            }
            try {
                Files.deleteIfExists(dataLayout.resolveInside(dataLayout.tenantRoot(tenantId),
                        kept.storagePath()));
            } catch (IOException | RuntimeException e) {
                log.warn("Cannot delete the kept file {} of {}: {}", kept.fileName(), exportId, e.toString());
            }
        }
        try {
            Path path = dataLayout.resolveInside(dataLayout.tenantRoot(tenantId), job.storagePath());
            Files.deleteIfExists(path);
        } catch (IOException | RuntimeException e) {
            log.warn("Cannot delete export file of {}: {}", exportId, e.toString());
        }
        exportRepository.delete(tenantId, exportId);
    }

    /** Replaces the remark of one export record; an empty text clears it. */
    @Transactional
    public String updateNote(String tenantId, String exportId, String rawNote) {
        requireJob(tenantId, exportId);
        String note = ac.core.common.Notes.normalize(rawNote);
        exportRepository.updateNote(tenantId, exportId, note);
        return note;
    }

    /**
     * Renames one export record.
     *
     * <p>The name labels the record in the console; a blank name falls back to the stored file name,
     * which is what an export writes when nobody renames it.
     *
     * @param tenantId bound tenant
     * @param exportId record to rename
     * @param rawName  requested name, may be blank to restore the default
     * @return the stored name
     */
    @Transactional
    public String updateName(String tenantId, String exportId, String rawName) {
        ExportJobRow job = requireJob(tenantId, exportId);
        String name = rawName == null ? "" : rawName.trim();
        if (name.isEmpty()) {
            name = job.fileName();
        } else if (name.length() > NAME_MAX) {
            throw ApiException.invalid("The record name is longer than " + NAME_MAX + " characters");
        }
        exportRepository.updateName(tenantId, exportId, name);
        return name;
    }

    /**
     * Stars or unstars one record.
     *
     * @param tenantId bound tenant
     * @param exportId record to star
     * @param favorite {@code true} to keep it in the favorites
     * @return the stored flag
     */
    @Transactional
    public boolean updateFavorite(String tenantId, String exportId, boolean favorite) {
        requireJob(tenantId, exportId);
        exportRepository.updateFavorite(tenantId, exportId, favorite);
        return favorite;
    }

    /**
     * Replaces the tags of one record.
     *
     * <p>Tags are free text the browser groups and filters by, so they are trimmed, de-duplicated
     * case insensitively and bounded like the tags of a batch.
     *
     * @param tenantId bound tenant
     * @param exportId record to tag
     * @param rawTags  replacement list, empty to clear every tag
     * @return stored tags in their written order
     */
    @Transactional
    public List<String> updateTags(String tenantId, String exportId, List<String> rawTags) {
        requireJob(tenantId, exportId);
        List<String> tags = normalizeTags(rawTags);
        exportRepository.updateTags(tenantId, exportId, encodeTags(tags));
        return tags;
    }

    /** Tag counters of the records the filter selects, the biggest count first. */
    public List<Map<String, Object>> tagFacets(String tenantId, ExportFilter filter) {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (String column : exportRepository.tagColumns(tenantId, filter)) {
            if (column == null || column.isBlank()) {
                continue;
            }
            for (String tag : column.split(",")) {
                String trimmed = tag.trim();
                if (!trimmed.isEmpty()) {
                    counts.merge(trimmed, 1L, Long::sum);
                }
            }
        }
        return counts.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed()
                        .thenComparing(Map.Entry.comparingByKey(String.CASE_INSENSITIVE_ORDER)))
                .map(entry -> Map.<String, Object>of("value", entry.getKey(), "count", entry.getValue()))
                .toList();
    }

    private static List<String> normalizeTags(List<String> rawTags) {
        List<String> tags = new ArrayList<>();
        if (rawTags == null) {
            return tags;
        }
        for (String raw : rawTags) {
            if (raw == null) {
                continue;
            }
            String tag = raw.trim();
            if (tag.isEmpty()) {
                continue;
            }
            if (tag.indexOf(',') >= 0) {
                throw ApiException.invalid("A tag must not contain a comma: " + tag);
            }
            if (tag.length() > MAX_TAG_LENGTH) {
                throw ApiException.invalid("A tag must be at most " + MAX_TAG_LENGTH + " characters");
            }
            if (tags.stream().anyMatch(existing -> existing.equalsIgnoreCase(tag))) {
                continue;
            }
            tags.add(tag);
        }
        if (tags.size() > MAX_TAGS) {
            throw ApiException.invalid("An export record may carry at most " + MAX_TAGS + " tags");
        }
        return tags;
    }

    private static String encodeTags(List<String> tags) {
        return tags.isEmpty() ? null : "," + String.join(",", tags) + ",";
    }

    public ExportJobRow requireJob(String tenantId, String exportId) {
        return exportRepository.find(tenantId, exportId)
                .orElseThrow(() -> ApiException.notFound("Export " + exportId + " does not exist"));
    }

    /** Header texts of the exported columns whose field was created from a column without a name. */
    private static List<String> blankColumnHeaders(Selection selection, List<Column> columns) {
        List<String> headers = new ArrayList<>();
        for (Column column : columns) {
            if (column.fieldKey() == null) {
                continue;
            }
            FieldDef field = selection.schema().byKey().get(column.fieldKey());
            if (field != null && field.blankColumn()) {
                headers.add(column.header());
            }
        }
        return headers;
    }

    /** Remembered names of the blank columns of a record, empty when its download keeps them. */
    private List<String> blankHeaderNames(ExportJobRow job) {
        Map<String, Object> stored = json.toMapOrEmpty(job.optionsJson());
        if (Boolean.FALSE.equals(stored.get("blankHeaders"))) {
            return List.of();
        }
        if (!(stored.get("blankColumnHeaders") instanceof List<?> values)) {
            return List.of();
        }
        List<String> names = new ArrayList<>();
        for (Object value : values) {
            if (value != null) {
                names.add(String.valueOf(value));
            }
        }
        return names;
    }

    /**
     * The stored CSV of one record as it is downloaded.
     *
     * <p>A record exported from a definition that holds blank columns keeps their numbered names in
     * its stored file, because the browser and the diff panels need them; the download clears them
     * again so the file matches the shape of the source. Everything after the header record is
     * streamed straight from the stored file.
     *
     * @param tenantId bound tenant
     * @param exportId record to download
     * @return the file resource, rewritten header or not
     */
    public Resource downloadCsv(String tenantId, String exportId) {
        ExportJobRow job = requireJob(tenantId, exportId);
        Path path = requireFile(tenantId, exportId);
        List<String> blank = blankHeaderNames(job);
        CsvFormatOptions format = storedFormat(job);
        if (blank.isEmpty() || !format.includeHeader()) {
            return new FileSystemResource(path);
        }
        try {
            CsvHeaderRewriter.Rewritten rewritten = CsvHeaderRewriter.rewrite(path, format, blank);
            if (rewritten == null) {
                return new FileSystemResource(path);
            }
            InputStream rest = new BufferedInputStream(Files.newInputStream(path));
            rest.skipNBytes(rewritten.restOffset());
            long length = rewritten.head().length + (Files.size(path) - rewritten.restOffset());
            return new RewrittenCsvResource(new SequenceInputStream(
                    new ByteArrayInputStream(rewritten.head()), rest), length);
        } catch (IOException | RuntimeException e) {
            log.warn("Cannot clear the blank column names of export {}: {}", exportId, e.toString());
            return new FileSystemResource(path);
        }
    }

    /** Options a stored file was written with, enough to render its header record again. */
    private CsvFormatOptions storedFormat(ExportJobRow job) {
        Map<String, Object> stored = json.toMapOrEmpty(job.optionsJson());
        CsvParseOptions parse = parseOptions(job);
        char delimiter = parse.delimiter() == null
                ? CsvFormatOptions.DEFAULT.delimiter() : parse.delimiter();
        String lineEnding = parse.lineEnding() == null
                ? CsvFormatOptions.DEFAULT.lineEnding() : parse.lineEnding();
        boolean includeHeader = !(stored.get("includeHeader") instanceof Boolean value) || value;
        return new CsvFormatOptions(delimiter, Boolean.TRUE.equals(stored.get("quoteAll")),
                includeHeader, lineEnding, Boolean.TRUE.equals(stored.get("bom")),
                ManagedColumnScope.ALL, true, List.of());
    }

    /** Stream of a stored CSV whose header record was rewritten; the length is known in advance. */
    private static final class RewrittenCsvResource extends InputStreamResource {

        private final long length;

        RewrittenCsvResource(InputStream source, long length) {
            super(source);
            this.length = length;
        }

        @Override
        public long contentLength() {
            return length;
        }
    }

    /** Resolves the download path and verifies it stays inside the tenant directory. */
    public Path requireFile(String tenantId, String exportId) {
        ExportJobRow job = requireJob(tenantId, exportId);
        Path path = dataLayout.resolveInside(dataLayout.tenantRoot(tenantId), job.storagePath());
        if (!Files.isRegularFile(path)) {
            throw ApiException.notFound("Export file is no longer available");
        }
        return path;
    }

    /**
     * Preview of the stored CSV: the header row plus the first data rows.
     *
     * <p>The file is parsed with the delimiter and quoting it was written with, so the preview always
     * matches the downloadable file. Large exports are truncated instead of being rejected.
     *
     * @param limit maximum number of data rows to return, capped at {@value #PREVIEW_MAX_ROWS}
     */
    public ExportPreview preview(String tenantId, String exportId, int limit) {
        return read(tenantId, exportId, limit, PREVIEW_MAX_ROWS);
    }

    /**
     * Header row plus up to {@code limit} data rows, read for one rule validation run.
     *
     * <p>Same file parsing as {@link #preview}, with a wider cap: validation reports how many rows it
     * inspected, so it needs more than a preview page.
     *
     * @param limit maximum number of data rows to return, capped at {@value #VALIDATION_MAX_ROWS}
     */
    public ExportPreview readRows(String tenantId, String exportId, int limit) {
        return read(tenantId, exportId, limit, VALIDATION_MAX_ROWS);
    }

    private ExportPreview read(String tenantId, String exportId, int limit, int cap) {
        ExportJobRow job = requireJob(tenantId, exportId);
        Path path = requireFile(tenantId, exportId);
        int wanted = Math.max(1, Math.min(limit, cap));
        CsvParseOptions parse = parseOptions(job);
        // a record exported without headers reads its first line as data, so the column names are
        // synthesized the same way the browser console names them
        boolean withHeader = includeHeader(job, path, parse);
        RawTable table;
        try {
            table = CsvTableReader.readLimited(path, wanted + 2, TableLimits.DEFAULT, parse);
        } catch (RuntimeException e) {
            throw new ApiException(ac.core.common.ErrorCode.INTERNAL_ERROR,
                    "Cannot read the export file: " + e.getMessage());
        }
        List<String> headers = headersOf(table, withHeader);
        int firstRow = withHeader ? 1 : 0;
        int available = Math.max(0, table.rowCount() - firstRow);
        int shown = Math.min(available, wanted);
        List<List<String>> rows = new ArrayList<>(shown);
        for (int index = 0; index < shown; index++) {
            RawRow row = table.row(firstRow + index);
            List<String> cells = new ArrayList<>(headers.size());
            for (int column = 0; column < headers.size(); column++) {
                cells.add(row.text(column));
            }
            rows.add(cells);
        }
        return new ExportPreview(exportId, job.fileName(), job.rowCount(), shown, job.rowCount() > shown,
                headers, rows);
    }

    /** Column names of a stored file; a headerless record gets synthesized names like the browser. */
    private static List<String> headersOf(RawTable table, boolean withHeader) {
        if (table.rowCount() == 0) {
            return List.of();
        }
        if (withHeader) {
            return table.headerTexts(0);
        }
        int width = table.row(0).texts().length;
        List<String> headers = new ArrayList<>(width);
        for (int index = 0; index < width; index++) {
            headers.add("$col" + (index + 1));
        }
        return headers;
    }

    /** Delimiter and record separator the stored file was written with. */
    CsvParseOptions parseOptions(ExportJobRow job) {
        Map<String, Object> stored = json.toMapOrEmpty(job.optionsJson());
        Object delimiter = stored.get("delimiter");
        Object lineEnding = stored.get("lineEnding");
        try {
            return CsvParseOptions.of(delimiter == null ? null : String.valueOf(delimiter),
                    lineEnding == null ? null : String.valueOf(lineEnding));
        } catch (IllegalArgumentException e) {
            return CsvParseOptions.DEFAULT;
        }
    }

    /**
     * True when the stored file starts with a header row.
     *
     * <p>New records say so in their options; a record written before that field was stored is measured
     * against its recorded row count, which is one less than the record count of the file.
     */
    boolean includeHeader(ExportJobRow job, Path path, CsvParseOptions parse) {
        Object stored = json.toMapOrEmpty(job.optionsJson()).get("includeHeader");
        if (stored instanceof Boolean value) {
            return value;
        }
        try {
            return CsvTableReader.bounds(path, TableLimits.DEFAULT, parse)[0] > job.rowCount();
        } catch (RuntimeException e) {
            return true;
        }
    }

    /** Preview payload of one export record. */
    public record ExportPreview(String exportId, String fileName, int rowCount, int shownRows,
            boolean truncated, List<String> headers, List<List<String>> rows) {

        public ExportPreview {
            headers = List.copyOf(headers);
            rows = rows.stream().map(cells -> List.copyOf(cells)).toList();
        }
    }

    private CsvFormatOptions options(String tenantId, ExportRequest request) {
        CsvFormatOptions defaults = settings.exportOptions(tenantId);
        return request.options() == null ? defaults : request.options().merge(defaults);
    }

    /**
     * Rendered CSV content without touching the file system.
     *
     * @param headers column headers in output order
     * @param rows    formatted values
     */
    public record CsvContent(List<String> headers, List<List<String>> rows) {

        public CsvContent {
            headers = List.copyOf(headers);
            rows = List.copyOf(rows);
        }
    }

    /**
     * Rendered CSV content, optionally with freshly recalculated formula values.
     */
    public CsvContent content(String tenantId, ExportRequest request, List<ValidationIssue> issues) {
        Selection selection = select(tenantId, request);
        return content(selection, resolve(tenantId, request, selection, issues, null));
    }

    /** Rendered CSV content of an already resolved request. */
    private CsvContent content(Selection selection, ResolvedCase resolved) {
        List<Column> columns = resolved.columns();
        List<String> headers = columns.stream().map(Column::header).toList();
        List<List<String>> rows = new ArrayList<>(selection.records().size());
        for (TestCaseRecord record : selection.records()) {
            Values values = values(selection.schema(), record, resolved.overlay());
            Map<String, String> computed =
                    resolved.recalculated().values().getOrDefault(record.id(), Map.of());
            List<String> row = new ArrayList<>(columns.size());
            for (Column column : columns) {
                row.add(cellValue(selection.schema(), values.texts(), column, computed));
            }
            rows.add(row);
        }
        return new CsvContent(headers, rows);
    }

    public String renderText(CsvContent content, CsvFormatOptions options) {
        return CsvWriter.toText(options, content.headers(), content.rows());
    }

    private Selection select(String tenantId, ExportRequest request) {
        if (request.batchId() != null && !request.caseIds().isEmpty()) {
            throw ApiException.invalid("Choose either a batch or a case selection");
        }
        List<TestCaseRecord> records;
        if (request.batchId() != null) {
            batchRepository.find(tenantId, request.batchId())
                    .orElseThrow(() -> ApiException.notFound("Batch " + request.batchId() + " does not exist"));
            records = caseRepository.listForExport(tenantId, request.batchId());
        } else if (!request.caseIds().isEmpty()) {
            records = caseService.requireAll(tenantId, request.caseIds());
        } else {
            throw ApiException.invalid("Choose a batch or select at least one case");
        }
        Set<String> productIds = new LinkedHashSet<>();
        records.forEach(record -> productIds.add(record.productId()));
        if (productIds.size() > 1) {
            throw ApiException.invalid("Selected cases must belong to the same product");
        }
        ProductSchema schema = products.require(tenantId, productIds.isEmpty()
                ? batchProduct(tenantId, request) : productIds.iterator().next());
        return new Selection(schema, records);
    }

    /** Product id of the batch behind the export, used when no case carries it. */
    private String batchProduct(String tenantId, ExportRequest request) {
        if (request.batchId() == null) {
            throw ApiException.invalid("No cases selected");
        }
        return batchRepository.find(tenantId, request.batchId())
                .map(batch -> batch.productId())
                .orElseThrow(() -> ApiException.notFound("Batch does not exist"));
    }

    /**
     * Batch behind a case selection, {@code null} when the selected cases span several batches.
     *
     * <p>Kept on the record so the export list can link back to the batch it came from.
     */
    private String selectionBatchId(Selection selection) {
        Set<String> batchIds = new LinkedHashSet<>();
        selection.records().forEach(record -> batchIds.add(record.batchId()));
        return batchIds.size() == 1 ? batchIds.iterator().next() : null;
    }

    private List<Column> columns(ExportRequest request, Selection selection, CsvFormatOptions options,
            ImportBatchRow batch) {
        ManagedColumnScope scope = options.managedColumns();
        List<Column> columns = new ArrayList<>();
        if (scope == ManagedColumnScope.ALL) {
            appendSourceOrder(columns, batch, selection);
            return columns;
        }
        if (scope == ManagedColumnScope.MANAGED) {
            Map<String, String> storageKeys = ManagedColumnKeys.storageKeys(selection.schema().fields());
            for (FieldDef field : selection.schema().fields()) {
                if (field.isManaged()) {
                    columns.add(Column.managed(field.header(),
                            storageKeys.getOrDefault(field.key(), field.key())));
                }
            }
            if (columns.isEmpty()) {
                throw ApiException.invalid("The product has no managed column to export");
            }
            return columns;
        }
        if (scope == ManagedColumnScope.CUSTOM) {
            return customColumns(selection.schema(), options.columns());
        }
        for (FieldDef field : selection.schema().tradeFields()) {
            columns.add(Column.trade(field));
        }
        return columns;
    }

    /**
     * Columns of a user defined selection, in the given order.
     *
     * <p>The keys are the ones the field editor shows; a managed field is written under its
     * {@code managed_json} storage key, the same key the batch comparison and the validation use.
     *
     * @param schema  product of the exported rows
     * @param columns ordered field keys, already trimmed and de-duplicated by the options
     */
    private List<Column> customColumns(ProductSchema schema, List<String> columns) {
        if (columns == null || columns.isEmpty()) {
            throw ApiException.invalid("Choose at least one column to export");
        }
        Map<String, String> storageKeys = ManagedColumnKeys.storageKeys(schema.fields());
        List<Column> result = new ArrayList<>(columns.size());
        for (String fieldKey : columns) {
            FieldDef field = schema.byKey().get(fieldKey);
            if (field == null) {
                throw ApiException.invalid("Field '" + fieldKey + "' does not exist in product "
                        + schema.name());
            }
            result.add(field.isManaged()
                    ? Column.managed(field.header(), storageKeys.getOrDefault(field.key(), field.key()))
                    : Column.trade(field));
        }
        return result;
    }

    private void appendSourceOrder(List<Column> columns, ImportBatchRow batch, Selection selection) {
        Map<String, Column> managed = new LinkedHashMap<>();
        Set<String> emitted = new LinkedHashSet<>();
        if (batch != null) {
            for (Object item : json.toList(
                    batch.columnMappingJson() == null ? "[]" : batch.columnMappingJson())) {
                if (item instanceof Map<?, ?> map) {
                    String kind = String.valueOf(map.get("kind"));
                    String header = map.get("header") == null ? "" : String.valueOf(map.get("header"));
                    String managedKey = map.get("managedKey") == null ? null : String.valueOf(map.get("managedKey"));
                    String fieldKey = map.get("fieldKey") == null ? null : String.valueOf(map.get("fieldKey"));
                    if ("MANAGED".equals(kind) && managedKey != null) {
                        columns.add(Column.managed(header.isBlank() ? managedKey : header, managedKey));
                    } else if ("TRADE".equals(kind) && fieldKey != null && emitted.add(fieldKey)) {
                        FieldDef field = selection.schema().byKey().get(fieldKey);
                        if (field != null) {
                            columns.add(Column.trade(field));
                        }
                    }
                }
            }
            if (!columns.isEmpty()) {
                return;
            }
        }
        for (FieldDef field : selection.schema().tradeFields()) {
            columns.add(Column.trade(field));
        }
        for (TestCaseRecord record : selection.records()) {
            json.toMapOrEmpty(record.managedJson()).forEach((key, value) ->
                    managed.computeIfAbsent(key, name -> Column.managed(name, name)));
        }
        columns.addAll(managed.values());
    }

    private Map<String, String> toStringMap(TestCaseRecord record) {
        Map<String, String> result = new LinkedHashMap<>();
        json.toMapOrEmpty(record.managedJson()).forEach((key, value) ->
                result.put(key, value == null ? "" : String.valueOf(value)));
        return result;
    }

    private static void deleteQuietly(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            log.debug("Cannot delete temporary export file {}", file, e);
        }
    }

    private record Selection(ProductSchema schema, List<TestCaseRecord> records) {
    }

    private String cellValue(ProductSchema schema, CellTexts texts, Column column,
            Map<String, String> computed) {
        if (column.managedKey() != null) {
            return nullToEmpty(texts.managedValue(column.managedKey()));
        }
        if (computed.containsKey(column.fieldKey())) {
            return computed.get(column.fieldKey());
        }
        return nullToEmpty(texts.trade(column.fieldKey()));
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    // ---------------------------------------------------------- transient overrides

    /**
     * Resolves the transient overrides of one request against the product of the selection.
     *
     * <p>The same rules as a bulk update apply, plus one export specific guard: overriding the unique
     * key of more than one exported row would produce duplicate trade ids, which is refused up front.
     */
    private Overlay overlay(String tenantId, ExportRequest request, Selection selection) {
        if (!request.hasOverrides()) {
            return Overlay.NONE;
        }
        Map<String, CaseService.ResolvedOverride> byField = new LinkedHashMap<>();
        for (ac.core.service.cases.FieldOverride override : request.overrides()) {
            CaseService.ResolvedOverride resolved = caseService.resolveOverride(tenantId,
                    selection.schema(), override);
            byField.put(resolved.fieldKey(), resolved);
        }
        FieldDef uniqueField = selection.schema().uniqueField();
        if (uniqueField != null && byField.containsKey(uniqueField.key()) && selection.records().size() > 1) {
            CaseService.ResolvedOverride resolved = byField.get(uniqueField.key());
            if (resolved.mode() == ac.core.service.cases.BulkFieldUpdateRequest.Mode.FORMULA) {
                throw new ApiException(ac.core.common.ErrorCode.CONFLICT,
                        "The key field '" + uniqueField.header() + "' cannot hold a formula");
            }
            throw new ApiException(ac.core.common.ErrorCode.CONFLICT,
                    "Overriding the key field '" + uniqueField.header() + "' on "
                            + selection.records().size() + " exported cases would create duplicate keys");
        }
        return new Overlay(List.copyOf(byField.values()));
    }

    /** Case values with the transient overrides applied; nothing here touches the database. */
    private Values values(ProductSchema schema, TestCaseRecord record, Overlay overlay) {
        Map<String, Object> data = new LinkedHashMap<>(json.toMap(record.dataJson()));
        Map<String, String> managed = toStringMap(record);
        Map<String, String> formulas = new LinkedHashMap<>(codec.tradeFormulas(record.formulaJson()));
        formulas.putAll(codec.managedFormulas(record.formulaJson()));
        CellTexts stored = codec.texts(record);
        Map<String, String> rawData = new LinkedHashMap<>(stored.data());
        Map<String, String> rawManaged = new LinkedHashMap<>(stored.managed());
        for (CaseService.ResolvedOverride resolved : overlay.items()) {
            caseService.applyOverride(resolved, schema, data, managed, formulas, rawData, rawManaged);
        }
        return new Values(data, managed, formulas, CellTexts.of(data, managed,
                new CellTexts(rawData, rawManaged)));
    }

    private List<ExportResult.ExportOverrideView> overrideViews(Overlay overlay) {
        return overlay.items().stream()
                .map(resolved -> new ExportResult.ExportOverrideView(resolved.fieldKey(),
                        resolved.field().header(), resolved.mode().name(),
                        caseService.overrideDisplay(resolved), resolved.field().isKey(),
                        resolved.field().blankColumn()))
                .toList();
    }

    private String keyValue(ProductSchema schema, CellTexts texts) {
        FieldDef uniqueField = schema.uniqueField();
        if (uniqueField == null) {
            return null;
        }
        String text = texts.trade(uniqueField.key());
        return text == null || text.isBlank() ? null : FieldCodec.canonical(uniqueField, text);
    }

    /** Resolved overrides of one request, in the order the caller provided them. */
    private record Overlay(List<CaseService.ResolvedOverride> items) {

        static final Overlay NONE = new Overlay(List.of());
    }

    /** In-memory case values after the overrides were applied. */
    private record Values(Map<String, Object> data, Map<String, String> managed,
            Map<String, String> formulas, CellTexts texts) {
    }

    // ------------------------------------------------------------ recalculation

    /**
     * Recalculates the workbook formulas of the batch behind the selection.
     *
     * <p>The baseline workbook of the batch is used as the base layer, so rows and helper columns
     * that were not imported still resolve, while the current case values are written back on top of
     * their cells. Results replace the stored values only for the cells that actually computed. When
     * a target is given, the recalculated workbook is kept there so the record can offer it later.
     */
    private Recalculated recalculate(String tenantId, ExportRequest request, Selection selection,
            Overlay overlay, List<ValidationIssue> issues, Path keepWorkbook) {
        if (!request.recalculateEnabled() || selection.records().isEmpty()) {
            return Recalculated.NONE;
        }
        // an overridden formula must be recalculated even when no stored formula is left on the row
        boolean overrideFormulas = overlay.items().stream().anyMatch(
                resolved -> resolved.mode() == ac.core.service.cases.BulkFieldUpdateRequest.Mode.FORMULA);
        if (!overrideFormulas
                && selection.records().stream().noneMatch(record -> record.formulaCount() > 0)) {
            return Recalculated.NONE;
        }
        Set<String> batchIds = new LinkedHashSet<>();
        selection.records().forEach(record -> batchIds.add(record.batchId()));
        if (batchIds.size() != 1) {
            issues.add(ValidationIssue.warn("FORMULA_RECALC_SKIPPED",
                    "Selected cases come from " + batchIds.size() + " batches, formulas were not recalculated"));
            return Recalculated.NONE;
        }
        String batchId = batchIds.iterator().next();
        ImportBatchRow batch = batchRepository.find(tenantId, batchId).orElse(null);
        if (batch == null || !BaselineStore.isWorkbook(batch.sourceType())) {
            return Recalculated.NONE;
        }
        Path baseline = baselines.find(tenantId, batchId, batch.sourceSha256()).orElse(null);
        if (baseline == null) {
            issues.add(ValidationIssue.warn("FORMULA_RECALC_SKIPPED",
                    "The workbook baseline of this batch is missing, formulas were not recalculated"));
            return Recalculated.NONE;
        }

        List<WorkbookRecalculator.CaseTarget> targets = caseTargets(selection, batch, overlay);
        WorkbookRecalculator.Result result = WorkbookRecalculator.recalculate(baseline,
                batch.sheetName(), targets, keepWorkbook);
        // a formula that cannot be recomputed must not silently fall back to the value cached by the
        // source file: the export is refused instead, unless the caller accepted the error text, in
        // which case the cell carries that text and the messages only warn
        boolean force = request.forceFormulaErrorsEnabled();
        // the messages the recalculator produced also exist as positioned cells, so the precheck list
        // can group a row exactly like the import issue list does
        Map<String, WorkbookRecalculator.FailedCell> failedCells = new LinkedHashMap<>();
        result.failures().forEach(failure -> failedCells.putIfAbsent(failure.reason(), failure));
        result.warnings().stream().limit(20).forEach(message -> {
            ValidationIssue issue = force
                    ? ValidationIssue.warn("FORMULA_RECALC_FAILED", message)
                    : ValidationIssue.error("FORMULA_RECALC_FAILED", message);
            WorkbookRecalculator.FailedCell cell = failedCells.get(message);
            if (cell != null) {
                issue = issue.atRow(cell.row()).atColumn(cell.column(), cell.header()).forField(cell.key());
            }
            issues.add(issue);
        });
        if (force) {
            writeErrorTexts(result);
        }
        if (result.failed() > 0) {
            log.info("{} formula cell(s) of batch {} could not be recalculated", result.failed(), batchId);
        }
        if (result.evaluated() > 0) {
            log.info("Recalculated {} formula cell(s) for batch {}", result.evaluated(), batchId);
        }
        return new Recalculated(result.values(), result.failures(), true);
    }

    /** Puts the error text of every failed formula cell into the value map that feeds the CSV. */
    private void writeErrorTexts(WorkbookRecalculator.Result result) {
        for (WorkbookRecalculator.FailedCell failed : result.failures()) {
            Map<String, String> caseValues = result.values().get(failed.caseId());
            if (caseValues != null && failed.key() != null) {
                caseValues.put(failed.key(), failed.error());
            }
        }
    }

    /** Builds the write-back plan from the batch column mapping and the current case values. */
    private List<WorkbookRecalculator.CaseTarget> caseTargets(Selection selection, ImportBatchRow batch,
            Overlay overlay) {
        List<MappingEntry> mapping = mappingEntries(batch);
        List<WorkbookRecalculator.CaseTarget> targets = new ArrayList<>(selection.records().size());
        for (TestCaseRecord record : selection.records()) {
            if (record.sourceRow() == null) {
                continue;
            }
            Values values = values(selection.schema(), record, overlay);
            Map<String, String> managed = values.managed();
            Map<String, String> formulas = values.formulas();
            CellTexts texts = values.texts();
            List<WorkbookRecalculator.CellTarget> cells = new ArrayList<>(mapping.size());
            for (MappingEntry entry : mapping) {
                String formula = entry.fieldKey == null ? null : formulas.get(entry.fieldKey);
                if (entry.fieldKey != null) {
                    FieldDef field = selection.schema().byKey().get(entry.fieldKey);
                    if (field == null) {
                        continue;
                    }
                    // the text of the row, not the typed value: a text field has no entry in the typed
                    // map, and writing it back blank would break every formula that reads it
                    cells.add(new WorkbookRecalculator.CellTarget(entry.column, entry.fieldKey, field,
                            texts.trade(entry.fieldKey), formula));
                } else if (entry.managedKey != null) {
                    cells.add(new WorkbookRecalculator.CellTarget(entry.column, entry.managedKey, null,
                            managed.get(entry.managedKey), null));
                }
            }
            targets.add(new WorkbookRecalculator.CaseTarget(record.id(), record.sourceRow(), cells));
        }
        return targets;
    }

    private List<MappingEntry> mappingEntries(ImportBatchRow batch) {
        List<MappingEntry> entries = new ArrayList<>();
        if (batch.columnMappingJson() == null) {
            return entries;
        }
        for (Object item : json.toList(batch.columnMappingJson())) {
            if (!(item instanceof Map<?, ?> map)) {
                continue;
            }
            String kind = String.valueOf(map.get("kind"));
            Object column = map.get("column");
            if (column == null || !(column instanceof Number number)) {
                continue;
            }
            String fieldKey = map.get("fieldKey") == null ? null : String.valueOf(map.get("fieldKey"));
            String managedKey = map.get("managedKey") == null ? null : String.valueOf(map.get("managedKey"));
            if ("TRADE".equals(kind) && fieldKey != null) {
                entries.add(new MappingEntry(number.intValue(), fieldKey, null));
            } else if ("MANAGED".equals(kind) && managedKey != null) {
                entries.add(new MappingEntry(number.intValue(), null, managedKey));
            }
        }
        return entries;
    }

    /** Recalculated values keyed by case id, then by field key, plus the cells that failed. */
    private record Recalculated(Map<String, Map<String, String>> values,
            List<WorkbookRecalculator.FailedCell> failures, boolean ran) {

        static final Recalculated NONE = new Recalculated(Map.of(), List.of(), false);
    }

    /**
     * Writes the formulas of the exported rows next to the CSV.
     *
     * <p>One line per formula cell: the exported row, the header of its column and the formula. The
     * file is small compared with the CSV and is the only place the formulas survive an export, since
     * the CSV keeps the computed values only.
     *
     * @param directory folder of the CSV
     * @param fileName  file name of the CSV, the side file takes the same base name
     * @param headers   headers the CSV was written with; a field outside them has no column to show
     * @return the written file, {@code null} when no row carried a formula
     */
    private Path writeFormulas(Path directory, String fileName, Selection selection, ResolvedCase resolved,
            List<String> headers) {
        Map<String, String> columns = new LinkedHashMap<>();
        for (String header : headers) {
            if (header != null && !header.isBlank()) {
                columns.putIfAbsent(header.trim().toLowerCase(java.util.Locale.ROOT), header.trim());
            }
        }
        List<String> lines = new ArrayList<>();
        List<TestCaseRecord> records = selection.records();
        for (int index = 0; index < records.size(); index++) {
            Map<String, String> formulas = values(selection.schema(), records.get(index),
                    resolved.overlay()).formulas();
            if (formulas == null || formulas.isEmpty()) {
                continue;
            }
            for (Map.Entry<String, String> entry : formulas.entrySet()) {
                FieldDef field = selection.schema().byKey().get(entry.getKey());
                String formula = entry.getValue() == null ? null : entry.getValue().trim();
                if (field == null || formula == null || formula.isEmpty()) {
                    continue;
                }
                String column = columns.get(field.header().trim().toLowerCase(java.util.Locale.ROOT));
                if (column == null) {
                    continue;
                }
                lines.add((index + 1) + "\t" + sanitize(column) + "\t"
                        + sanitize(formula.startsWith("=") ? formula : "=" + formula));
            }
        }
        if (lines.isEmpty()) {
            return null;
        }
        Path target = directory.resolve(fileName.substring(0, fileName.length() - ".csv".length())
                + ".formulas.tsv");
        try {
            Files.write(target, lines, StandardCharsets.UTF_8);
            return target;
        } catch (IOException e) {
            log.warn("Cannot write the formulas of export {}: {}", fileName, e.toString());
            deleteQuietly(target);
            return null;
        }
    }

    /** Keeps one field of a formula line free of the separator and of line breaks. */
    private static String sanitize(String text) {
        return text.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ');
    }

    /** Product name reduced to characters that are safe in a file name. */
    private static String fileSlug(String name) {
        if (name == null || name.isBlank()) {
            return "product";
        }
        String slug = name.trim().replaceAll("[^A-Za-z0-9._-]+", "_");
        return slug.length() > 60 ? slug.substring(0, 60) : slug;
    }

    private record MappingEntry(int column, String fieldKey, String managedKey) {
    }

    private record Column(String header, String fieldKey, String managedKey) {

        static Column trade(FieldDef field) {
            return new Column(field.header(), field.key(), null);
        }

        static Column managed(String header, String managedKey) {
            return new Column(header, null, managedKey);
        }
    }
}
