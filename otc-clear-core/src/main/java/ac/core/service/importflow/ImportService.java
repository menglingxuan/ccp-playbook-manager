package ac.core.service.importflow;

import ac.core.common.ApiException;
import ac.core.common.Ids;
import ac.core.common.JsonSupport;
import ac.core.common.TimeProvider;
import ac.core.config.AppProperties;
import ac.core.persistence.ImportBatchRepository;
import ac.core.persistence.ImportBatchRow;
import ac.core.persistence.ImportTaskRepository;
import ac.core.persistence.ImportTaskRow;
import ac.core.persistence.TestCaseRecord;
import ac.core.persistence.TestCaseRepository;
import ac.core.service.baseline.BaselineStore;
import ac.core.service.cases.CaseJsonCodec;
import ac.core.service.product.ProductCatalog;
import ac.core.service.validation.FieldRules;
import ac.core.service.validation.RowValidation;
import ac.core.service.task.TaskService;
import ac.domain.analysis.ImportStopPolicy;
import ac.domain.analysis.PreviewOptions;
import ac.domain.analysis.SheetAnalysis;
import ac.domain.analysis.SheetAnalyzer;
import ac.domain.casefile.CaseRow;
import ac.domain.casefile.CellTexts;
import ac.domain.casefile.IssueLevel;
import ac.domain.casefile.UnresolvedFormula;
import ac.domain.casefile.ValidationIssue;
import ac.domain.layout.ColumnKind;
import ac.domain.layout.SheetLayout;
import ac.domain.product.FieldDef;
import ac.domain.product.ProductSchema;
import ac.domain.table.RawTable;
import ac.domain.validation.ValidationOptions;
import ac.domain.validation.ValidationSeverity;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Commits a wizard submission as one import task with one batch per sheet. */
@Slf4j
@Service
public class ImportService {

    private static final int INSERT_CHUNK = 500;
    private static final String TASK_KIND = "FILE_UPLOAD";

    /**
     * Layout problems that make the column mapping impossible, so the whole sheet is rejected.
     * Missing values stay row level issues: the sheet is still imported with invalid rows.
     */
    private static final Set<String> BLOCKING_LAYOUT_CODES = Set.of(
            "STRICT_ORDER_MISMATCH",
            "TRADE_BLOCK_NOT_CONTIGUOUS",
            "DUPLICATE_SOURCE_HEADER",
            "DUPLICATE_PRODUCT_HEADER");

    /**
     * Column mapping notes the wizard already shows while previewing; repeating them in the import
     * result only adds noise. Blocking errors with the same code are always kept.
     */
    private static final Set<String> PREVIEW_ONLY_CODES = Set.of(
            "UNMAPPED_TRADE_COLUMN",
            "DUPLICATE_HEADER_MAPPING",
            "TRADE_BLOCK_NOT_CONTIGUOUS");

    private static boolean isBlocking(ac.domain.casefile.ValidationIssue issue) {
        return issue.level() == IssueLevel.ERROR && BLOCKING_LAYOUT_CODES.contains(issue.code());
    }

    private static boolean isPreviewOnly(ac.domain.casefile.ValidationIssue issue) {
        return issue.level() == IssueLevel.WARN && PREVIEW_ONLY_CODES.contains(issue.code());
    }

    private final UploadStore uploadStore;
    private final PreviewService previewService;
    private final SheetCache sheetCache;
    private final ProductCatalog products;
    private final ImportTaskRepository taskRepository;
    private final ImportBatchRepository batchRepository;
    private final TestCaseRepository caseRepository;
    private final CaseJsonCodec codec;
    private final JsonSupport json;
    private final TimeProvider time;
    private final AppProperties properties;
    private final BaselineStore baselineStore;
    private final FieldRules fieldRules;

    public ImportService(UploadStore uploadStore, PreviewService previewService, SheetCache sheetCache,
            ProductCatalog products, ImportTaskRepository taskRepository,
            ImportBatchRepository batchRepository, TestCaseRepository caseRepository, CaseJsonCodec codec, JsonSupport json, TimeProvider time, AppProperties properties,
            BaselineStore baselineStore, FieldRules fieldRules) {
        this.uploadStore = uploadStore;
        this.previewService = previewService;
        this.sheetCache = sheetCache;
        this.products = products;
        this.taskRepository = taskRepository;
        this.batchRepository = batchRepository;
        this.caseRepository = caseRepository;
        this.codec = codec;
        this.json = json;
        this.time = time;
        this.properties = properties;
        this.baselineStore = baselineStore;
        this.fieldRules = fieldRules;
    }

    @Transactional
    public ImportResult commit(String tenantId, ImportCommitRequest request) {
        if (request.sheets().isEmpty()) {
            throw ac.core.common.ApiException.invalid("Select at least one sheet to import");
        }
        StoredUpload upload = uploadStore.require(tenantId, request.uploadId());
        LocalDateTime now = time.nowUtc();
        String requestedTaskName = request.requestedTaskName();
        if (requestedTaskName.length() > TaskService.MAX_NAME_LENGTH) {
            throw ac.core.common.ApiException.invalid(
                    "The task name exceeds " + TaskService.MAX_NAME_LENGTH + " characters");
        }
        Optional<ImportTaskRow> existingTask = requestedTaskName.isEmpty()
                ? Optional.empty()
                : resolveTask(tenantId, requestedTaskName);
        existingTask.filter(task -> "DELETED".equals(task.status())).ifPresent(task -> {
            throw new ApiException(ac.core.common.ErrorCode.CONFLICT,
                    "The task '" + requestedTaskName + "' is deleted, choose another one");
        });
        boolean joined = existingTask.isPresent();
        String taskId = existingTask.map(ImportTaskRow::id).orElseGet(Ids::newId);

        if (joined) {
            // the batches are appended to the existing task; its status and counters are reconciled below
            taskRepository.markRunning(tenantId, taskId, now);
        } else {
            // the task starts as RUNNING: the whole commit runs in one transaction, so a "queued" state
            // would never be observable
            insertTask(tenantId, taskId, upload, request, requestedTaskName, now);
        }

        List<ValidationIssue> issues = new ArrayList<>();
        List<BatchImportResult> batches = new ArrayList<>();
        int totalValid = 0;
        int totalInvalid = 0;
        int failedSheets = 0;
        Set<String> seenSheets = new HashSet<>();

        for (ImportSelection selection : request.sheets()) {
            int sheetIndex = selection.resolvedSheetIndex();
            if (!seenSheets.add(sheetIndex + "|" + selection.productId())) {
                continue;
            }
            try {
                ProductSchema schema = products.requireImportable(tenantId, selection.productId());
                RawTable table = previewService.loadFullSheet(tenantId, upload, sheetIndex,
                        request.csvOptions());
                PreviewOptions options = new PreviewOptions(selection.headerRowOrAuto(),
                        selection.tradeStartColumnOrAuto(), selection.tradeEndColumnOrAuto(),
                        selection.dataStartRowOrAuto(), selection.dataEndRowOrAuto(),
                        request.ignoreBlankColumnsEnabled(), request.includeHeadersEnabled());
                SheetAnalysis analysis = SheetAnalyzer.analyze(schema, table, options, upload.fileName(),
                        properties.getIds().getHashLength(), properties.getIds().isNormalizeFormulaRefs(),
                        new ImportStopPolicy(request.stopAtEmptyRowEnabled(),
                                request.stopAtFirstErrorEnabled()));
                issues.addAll(analysis.issues().stream().filter(issue -> !isPreviewOnly(issue)).toList());

                if (analysis.layout() == null) {
                    failedSheets++;
                    continue;
                }
                if (analysis.issues().stream().anyMatch(issue -> isBlocking(issue))) {
                    failedSheets++;
                    continue;
                }
                if (duplicateImport(tenantId, upload, table, analysis, issues, request.force())) {
                    continue;
                }

                DuplicateFilter duplicateFilter = filterDuplicateKeys(analysis, issues,
                        request.stopAtFirstErrorEnabled(), keyLabel(schema));
                RuleFilter ruleFilter = withRuleIssues(tenantId, schema, duplicateFilter.rows(), issues,
                        request.stopAtFirstErrorEnabled());
                List<CaseRow> rows = ruleFilter.rows();
                String batchId = Ids.newId();
                SheetLayout layout = analysis.layout();
                int invalid = analysis.invalidRows() + duplicateFilter.rejected() + ruleFilter.rejected();
                batchRepository.insert(new ImportBatchRow(batchId, tenantId, taskId,
                        batchRepository.nextDefaultName(tenantId, taskId), upload.uploadId(), "IMPORT",
                        null, schema.id(), schema.name(), upload.fileName(), upload.sha256(), upload.sourceType(),
                        table.sheetName(), layout.headerRow(), layout.tradeStartColumn(),
                        layout.tradeEndColumn(), layoutJson(layout), mappingJson(layout), schema.schemaHash(),
                        "ACTIVE", rows.size(), invalid, null, false, false, null, "system", now, now,
                        null));
                keepBaseline(tenantId, batchId, upload, issues);

                List<TestCaseRecord> records = new ArrayList<>(rows.size());
                for (CaseRow row : rows) {
                    records.add(toRecord(tenantId, batchId, schema, row, now, request));
                    issues.addAll(row.issues());
                }
                for (int start = 0; start < records.size(); start += INSERT_CHUNK) {
                    caseRepository.insertAll(records.subList(start, Math.min(records.size(), start + INSERT_CHUNK)));
                }

                totalValid += rows.size();
                totalInvalid += invalid;
                batches.add(new BatchImportResult(batchId, sheetIndex, table.sheetName(), schema.id(),
                        schema.name(),
                        rows.size(), invalid, analysis.emptyRows(), "ACTIVE"));
            } catch (RuntimeException e) {
                log.warn("Import of sheet {} failed: {}", sheetIndex, e.getMessage());
                failedSheets++;
                issues.add(ValidationIssue.error("IMPORT_FAILED",
                        "Sheet " + sheetIndex + " could not be imported: " + e.getMessage()));
            }
        }

        String status = batches.isEmpty() ? "FAILED"
                : totalInvalid > 0 || failedSheets > 0 ? "PARTIAL" : "SUCCEEDED";
        String message = batches.isEmpty() ? "No sheet could be imported"
                : failedSheets > 0 ? failedSheets + " sheet(s) failed" : null;
        List<ValidationIssue> capped = capIssues(issues);
        if (joined) {
            // the joined task keeps its own source file; only the counters grow, and the status has to be
            // reconciled because the append may have left the task in RUNNING
            taskRepository.addCounts(tenantId, taskId, request.sheets().size(), batches.size(), totalValid,
                    totalInvalid);
            String reconciled = joinedStatus(existingTask.get(), status, batches.size());
            // a task that is clean again also drops the issues of the attempt that failed before, so the
            // problem list never contradicts the status
            String taskIssues = "SUCCEEDED".equals(reconciled)
                    ? issuesJson(capped)
                    : appendIssues(existingTask.get().issuesJson(), capped);
            taskRepository.reconcileStatus(tenantId, taskId, reconciled, message, taskIssues, time.nowUtc());
        } else {
            taskRepository.finish(tenantId, taskId, status, request.sheets().size(), batches.size(), totalValid,
                    totalInvalid, issuesJson(capped), message, time.nowUtc());
        }
        sheetCache.evict(upload.uploadId());

        Map<String, Object> auditDetail = new LinkedHashMap<>();
        auditDetail.put("batches", batches.size());
        auditDetail.put("rows", totalValid);
        auditDetail.put("invalidRows", totalInvalid);

        String taskName = existingTask.map(ImportTaskRow::name).orElse(requestedTaskName);
        return new ImportResult(taskId, taskName, joined, status, totalValid, totalInvalid, batches.size(),
                batches, capped);
    }

    /**
     * Issue list of a task that several imports appended to: the stored history plus this append,
     * trimmed to the newest entries of the configured limit so it cannot grow without bound.
     */
    private String appendIssues(String previousJson, List<ValidationIssue> capped) {
        List<Object> merged = new ArrayList<>();
        try {
            merged.addAll(json.toList(previousJson == null ? "[]" : previousJson));
        } catch (RuntimeException e) {
            // a stored list that no longer parses must not block the append
            log.warn("Stored task issues could not be read: {}", e.getMessage());
        }
        merged.addAll(json.toList(issuesJson(capped)));
        int limit = properties.getLimits().getMaxIssueDetails();
        if (merged.size() > limit) {
            merged = new ArrayList<>(merged.subList(merged.size() - limit, merged.size()));
        }
        return json.toJson(merged);
    }

    private String issuesJson(List<ValidationIssue> issues) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (ValidationIssue issue : issues) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("level", issue.level().name());
            item.put("code", issue.code());
            item.put("message", issue.message());
            item.put("row", issue.row());
            item.put("column", issue.column());
            item.put("header", issue.header());
            item.put("fieldKey", issue.fieldKey());
            items.add(item);
        }
        return json.toJson(items);
    }

    /**
     * Keeps an immutable copy of the imported workbook so export can recalculate its formulas even
     * after the upload itself has been purged. A missing copy only degrades recalculation.
     */
    private void keepBaseline(String tenantId, String batchId, StoredUpload upload,
            List<ValidationIssue> issues) {
        if (!BaselineStore.isWorkbook(upload.sourceType())) {
            return;
        }
        if (baselineStore.save(tenantId, batchId, upload).isEmpty()) {
            issues.add(ValidationIssue.warn("BASELINE_MISSING",
                    "The workbook baseline could not be stored; formula recalculation at export "
                            + "is unavailable for this batch"));
        }
    }

    /**
     * Warns about business keys repeated inside the submitted rows. Keys imported by an earlier batch
     * are not a duplicate: every import creates its own batch and test data is imported repeatedly.
     *
     * <p>Rows whose key already appeared are rejected; with {@code stopAtFirstError} the first such row
     * also ends the sheet, so the rows behind it are neither imported nor counted as invalid.
     */
    private DuplicateFilter filterDuplicateKeys(SheetAnalysis analysis,
            List<ValidationIssue> issues, boolean stopAtFirstError, String keyLabel) {
        List<CaseRow> rows = new ArrayList<>(analysis.rows());
        Map<String, Long> counts = new LinkedHashMap<>();
        for (CaseRow row : rows) {
            if (row.keyValue() != null) {
                counts.merge(row.keyValue(), 1L, Long::sum);
            }
        }
        List<String> repeated = counts.entrySet().stream()
                .filter(entry -> entry.getValue() > 1)
                .map(Map.Entry::getKey)
                .toList();
        if (repeated.isEmpty()) {
            return new DuplicateFilter(rows, 0);
        }
        repeated.stream().limit(10).forEach(key -> issues.add(ValidationIssue.warn("KEY_DUPLICATE",
                keyLabel + " value '" + key + "' appears " + counts.get(key) + " times in the sheet")));
        if (!properties.getImportRules().isRejectDuplicateKey()) {
            return new DuplicateFilter(rows, 0);
        }
        Set<String> seen = new HashSet<>();
        List<CaseRow> filtered = new ArrayList<>(rows.size());
        int rejected = 0;
        CaseRow stoppedAt = null;
        for (CaseRow row : rows) {
            if (row.keyValue() == null || seen.add(row.keyValue())) {
                filtered.add(row);
                continue;
            }
            rejected++;
            if (stopAtFirstError) {
                stoppedAt = row;
                break;
            }
        }
        issues.add(ValidationIssue.error("KEY_DUPLICATE",
                rejected + " row(s) rejected because the " + keyLabel + " value repeats in the sheet"));
        if (stoppedAt != null) {
            issues.add(ValidationIssue.warn("IMPORT_STOPPED",
                    "Import stopped before row " + stoppedAt.sourceRow() + ": the " + keyLabel
                            + " value '" + stoppedAt.keyValue() + "' repeats in the sheet, "
                            + (rows.size() - filtered.size() - 1) + " row(s) not imported"));
        }
        return new DuplicateFilter(filtered, rejected);
    }

    /** Rows kept after the in-sheet duplicate key filter plus how many rows it rejected. */
    private record DuplicateFilter(List<CaseRow> rows, int rejected) {
    }

    /** Names the key column of the product in import messages, so a renamed key column reads right. */
    private static String keyLabel(ProductSchema schema) {
        FieldDef keyField = schema.uniqueField();
        return keyField == null ? "key field" : "key field '" + keyField.header() + "'";
    }

    private boolean duplicateImport(String tenantId, StoredUpload upload, RawTable table, SheetAnalysis analysis,
            List<ValidationIssue> issues, boolean force) {
        if (force || !batchRepository.existsActiveImportForUpload(tenantId, upload.uploadId(),
                table.sheetName())) {
            return false;
        }
        AppProperties.DuplicateAction action = properties.getImportRules().getDuplicateOriginalIdAction();
        if (action == AppProperties.DuplicateAction.IGNORE) {
            return true;
        }
        ValidationIssue issue = ValidationIssue.warn("DUPLICATE_IMPORT",
                "This upload was already imported for sheet '" + table.sheetName() + "'");
        issues.add(issue);
        if (action == AppProperties.DuplicateAction.ERROR) {
            issues.add(ValidationIssue.error("DUPLICATE_IMPORT",
                    "Import cancelled because this upload was already imported").atRow(
                            analysis.layout().headerRow()));
            return true;
        }
        return false;
    }

    private TestCaseRecord toRecord(String tenantId, String batchId, ProductSchema schema, CaseRow row,
            LocalDateTime now, ImportCommitRequest request) {
        Map<String, String> managed = request.managedColumnsEnabled() ? row.managed() : Map.of();
        Map<String, String> extras = request.unmappedColumnsEnabled() ? row.extras() : Map.of();
        Map<String, String> formulas = row.formulas();
        List<UnresolvedFormula> unresolved = row.unresolvedFormulas();
        if (managed.size() != row.managed().size() || extras.size() != row.extras().size()) {
            // Managed and unmapped values are dropped: their formulas must not survive either.
            Set<String> dropped = new HashSet<>();
            if (managed.size() != row.managed().size()) {
                dropped.addAll(row.managed().keySet());
            }
            if (extras.size() != row.extras().size()) {
                dropped.addAll(row.extras().keySet());
            }
            formulas = formulas.entrySet().stream()
                    .filter(entry -> !dropped.contains(entry.getKey()))
                    .collect(java.util.stream.Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue,
                            (left, right) -> left, LinkedHashMap::new));
            unresolved = unresolved.stream()
                    .filter(item -> !dropped.contains(item.key()))
                    .toList();
        }
        String managedJson = managed.isEmpty() ? null : codec.managedJson(managed);
        String extrasJson = extras.isEmpty() ? null : codec.extrasJson(extras);
        String formulaJson = formulas.isEmpty() && unresolved.isEmpty()
                ? null : codec.formulaJson(schema, formulas, unresolved);
        // dropped managed columns must disappear from the stored original texts as well
        CellTexts rawTexts = request.managedColumnsEnabled()
                ? row.rawTexts() : new CellTexts(row.rawTexts().data(), Map.of());
        CellTexts storedTexts = CellTexts.of(row.data(), managed, rawTexts);
        return new TestCaseRecord(Ids.newId(), tenantId, batchId, schema.id(), schema.name(), "IMPORT",
                row.rowNo(),
                row.sourceRow(), row.testCaseId(), row.testCaseIdSource().name(), row.originalRecordId(),
                row.businessRecordId(), row.coreBusinessRecordId(), row.keyValue(), codec.dataJson(schema, row),
                managedJson, codec.rawJson(rawTexts), formulaJson, extrasJson, formulas.size(),
                row.searchText(storedTexts, extras), "ACTIVE", 0, null, now, now);
    }

    /**
     * Records the field rule failures of every row and rejects the rows that fail a blocking rule.
     *
     * <p>A rule of severity {@code WARN} only annotates the row, which is where the analyst sees it
     * after the import completes; a rule of severity {@code ERROR} rejects the row so that an invalid
     * value never reaches the case store.
     */
    private RuleFilter withRuleIssues(String tenantId, ProductSchema schema, List<CaseRow> rows,
            List<ValidationIssue> issues, boolean stopAtFirstError) {
        FieldRules.Plan plan = fieldRules.plan(tenantId, schema.id(), schema);
        if (plan.empty() || rows.isEmpty()) {
            return new RuleFilter(rows, 0);
        }
        Map<Integer, CellTexts> textsByRow = new LinkedHashMap<>();
        for (CaseRow row : rows) {
            textsByRow.put(row.sourceRow(), row.texts());
        }
        Map<Integer, List<FieldRules.Failure>> failures = RowValidation.byRow(
                fieldRules.checkRows(plan, schema, textsByRow, ValidationOptions.SKIP_BLANK));
        if (failures.isEmpty()) {
            return new RuleFilter(rows, 0);
        }
        List<CaseRow> annotated = new ArrayList<>(rows.size());
        int rejected = 0;
        CaseRow stoppedAt = null;
        for (CaseRow row : rows) {
            List<FieldRules.Failure> rowFailures = failures.get(row.sourceRow());
            if (rowFailures == null) {
                annotated.add(row);
                continue;
            }
            List<ValidationIssue> rowIssues = new ArrayList<>(row.issues());
            boolean blocking = false;
            for (FieldRules.Failure failure : rowFailures) {
                boolean error = failure.severity() == ValidationSeverity.ERROR;
                String message = "Value '" + failure.value() + "' of '" + failure.header()
                        + "' does not match the rule " + String.join(", ", failure.failedRules());
                rowIssues.add((error ? ValidationIssue.error("VALIDATION_FAILED", message)
                        : ValidationIssue.warn("VALIDATION_FAILED", message))
                        .atRow(row.sourceRow())
                        .forField(failure.fieldKey()));
                blocking |= error;
            }
            if (!blocking) {
                annotated.add(row.withIssues(rowIssues));
                continue;
            }
            issues.addAll(rowIssues);
            rejected++;
            if (stopAtFirstError) {
                stoppedAt = row;
                break;
            }
        }
        if (rejected > 0) {
            issues.add(ValidationIssue.error("VALIDATION_FAILED",
                    rejected + " row(s) rejected because a value fails a blocking validation rule"));
        }
        if (stoppedAt != null) {
            issues.add(ValidationIssue.warn("IMPORT_STOPPED",
                    "Import stopped before row " + stoppedAt.sourceRow()
                            + ": a value fails a blocking validation rule, "
                            + (rows.size() - annotated.size() - 1) + " row(s) not imported"));
        }
        return new RuleFilter(annotated, rejected);
    }

    /** Rows kept after the blocking rule filter plus how many rows it rejected. */
    private record RuleFilter(List<CaseRow> rows, int rejected) {
    }

    private String layoutJson(SheetLayout layout) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("headerRow", layout.headerRow());
        payload.put("dataStartRow", layout.dataStartRow());
        payload.put("tradeStartColumn", layout.tradeStartColumn());
        payload.put("tradeEndColumn", layout.tradeEndColumn());
        payload.put("lastColumn", layout.lastColumn());
        payload.put("missingFields", layout.missingFields());
        payload.put("blockContiguous", layout.blockContiguous());
        return json.toJson(payload);
    }

    private String mappingJson(SheetLayout layout) {
        List<Map<String, Object>> items = new ArrayList<>();
        // the recorded mapping lists the columns the sheet was read with, skipped ones excluded
        layout.assignments().stream()
                .filter(assignment -> assignment.kind() != ColumnKind.IGNORED)
                .forEach(assignment -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("column", assignment.columnNumber());
            item.put("header", assignment.header());
            item.put("kind", assignment.kind().name());
            item.put("fieldKey", assignment.fieldKey());
            item.put("managedKey", assignment.managedKey());
            items.add(item);
        });
        return json.toJson(items);
    }

    /**
     * Inserts the task row with the requested name, or the first free default name when none was
     * given; a concurrent import that grabbed the same name between the lookup and the insert
     * triggers a retry instead of a failed import.
     *
     * <p>The row is created as {@code RUNNING} because a commit runs as a single transaction: a
     * "queued" status would be invisible to every reader and only survive a crash as garbage.
     */
    private void insertTask(String tenantId, String taskId, StoredUpload upload, ImportCommitRequest request,
            String requestedTaskName, LocalDateTime now) {
        for (int attempt = 1; ; attempt++) {
            ImportTaskRow row = new ImportTaskRow(taskId, tenantId, TASK_KIND, "RUNNING",
                    requestedTaskName.isEmpty() ? taskRepository.nextDefaultName(tenantId) : requestedTaskName,
                    upload.fileName(), upload.sha256(), upload.md5(),
                    request.sheets().size(), 0, 0, 0, paramsJson(request), null, null, null, "system", now,
                    now, null);
            try {
                taskRepository.insert(row);
                return;
            } catch (DuplicateKeyException e) {
                if (attempt >= 3) {
                    throw e;
                }
            }
        }
    }

    /**
     * Resolves the task an import should join from a task id or a task name.
     *
     * <p>The id is tried first so a pasted identifier always wins; a well formed id that matches no
     * task of the tenant is reported instead of being turned into a task name.
     */
    private Optional<ImportTaskRow> resolveTask(String tenantId, String reference) {
        Optional<ImportTaskRow> byId = taskRepository.find(tenantId, reference);
        if (byId.isPresent()) {
            return byId;
        }
        Optional<ImportTaskRow> byName = taskRepository.findByName(tenantId, reference);
        if (byName.isPresent()) {
            return byName;
        }
        if (looksLikeTaskId(reference)) {
            throw ApiException.notFound("Task " + reference + " does not exist");
        }
        return Optional.empty();
    }

    /** True for a 36 character UUID, the shape of every task id. */
    private static boolean looksLikeTaskId(String value) {
        if (value.length() != 36) {
            return false;
        }
        int dashes = 0;
        for (int index = 0; index < value.length(); index++) {
            char c = value.charAt(index);
            if (c == '-') {
                dashes++;
            } else if (Character.digit(c, 16) < 0) {
                return false;
            }
        }
        return dashes == 4;
    }

    /**
     * Status of a task after an import was appended to it.
     *
     * <p>Both sides count: the task stays clean only while every append stayed clean, and it drops back to
     * {@code PARTIAL} as soon as any appended sheet is rejected. A task that ends up without a single
     * batch is {@code FAILED}.
     *
     * @param existing        task row read before the append
     * @param appendedStatus  status of this commit
     * @param appendedBatches batches this commit wrote
     * @return reconciled status
     */
    private static String joinedStatus(ImportTaskRow existing, String appendedStatus, int appendedBatches) {
        if (existing.batchCount() + appendedBatches == 0) {
            return "FAILED";
        }
        boolean previousClean = !"PARTIAL".equals(existing.status());
        return "SUCCEEDED".equals(appendedStatus) && previousClean ? "SUCCEEDED" : "PARTIAL";
    }

    private String paramsJson(ImportCommitRequest request) {        List<Map<String, Object>> items = new ArrayList<>();
        for (ImportSelection selection : request.sheets()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("sheetIndex", selection.resolvedSheetIndex());
            item.put("productId", selection.productId());
            item.put("headerRow", selection.headerRowOrAuto());
            item.put("tradeStartColumn", selection.tradeStartColumnOrAuto());
            item.put("tradeEndColumn", selection.tradeEndColumnOrAuto());
            item.put("dataStartRow", selection.dataStartRowOrAuto());
            item.put("dataEndRow", selection.dataEndRowOrAuto());
            item.put("includeManagedColumns", request.managedColumnsEnabled());
            item.put("includeUnmappedColumns", request.unmappedColumnsEnabled());
            items.add(item);
        }
        return json.toJson(items);
    }

    private List<ValidationIssue> capIssues(List<ValidationIssue> issues) {
        int limit = properties.getLimits().getMaxIssueDetails();
        List<ValidationIssue> sorted = new ArrayList<>(issues);
        sorted.sort((left, right) -> {
            int byLevel = right.level().ordinal() - left.level().ordinal();
            if (byLevel != 0) {
                return byLevel;
            }
            return Integer.compare(left.row() == null ? 0 : left.row(), right.row() == null ? 0 : right.row());
        });
        if (sorted.size() <= limit) {
            return sorted;
        }
        List<ValidationIssue> capped = new ArrayList<>(sorted.subList(0, limit));
        capped.add(ValidationIssue.info("ISSUES_TRUNCATED",
                (sorted.size() - limit) + " more issue(s) were omitted"));
        return capped;
    }
}
