package ac.core.service.validation;

import ac.core.common.ApiException;
import ac.core.persistence.ExportJobRow;
import ac.core.persistence.ImportBatchRepository;
import ac.core.persistence.ImportBatchRow;
import ac.core.persistence.TestCaseRecord;
import ac.core.persistence.TestCaseRepository;
import ac.core.service.export.ExportService;
import ac.core.service.product.ProductCatalog;
import ac.core.service.cases.CaseJsonCodec;
import ac.domain.casefile.CellTexts;
import ac.domain.layout.ManagedColumnClassifier;
import ac.domain.layout.ManagedKind;
import ac.domain.product.FieldDef;
import ac.domain.product.HeaderNormalizer;
import ac.domain.product.ProductSchema;
import ac.domain.validation.ValidationOptions;
import ac.domain.validation.ValidationSeverity;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;

/**
 * Read-only rule validation of one case, one batch or one stored export record; nothing is stored and
 * nothing is blocked.
 *
 * <p>The screens highlight the failing rows and list the fields that carry no rule at all, so a green
 * result is never mistaken for "fully covered". An export record has no stored case rows, so its cells
 * are read back from the CSV archive and matched to the product fields by header; the values are the
 * ones the file carries (formula columns hold the computed result).
 */
@Service
public class ValidationService {

    /** Upper bound of rows checked in one batch request, keeps the response small. */
    static final int MAX_CASES = 2000;

    /**
     * One checked row of a batch.
     *
     * @param caseId     case id
     * @param rowNo      position inside the batch
     * @param testCaseId test case id
     * @param failures   failing fields, empty when the row passed
     * @param blocked    true when a blocking rule failed, so the row would be rejected by an import
     */
    public record RowResult(String caseId, int rowNo, String testCaseId, List<FieldRules.Failure> failures,
            boolean blocked) {
        public RowResult {
            failures = List.copyOf(failures);
        }
    }

    /**
     * One field of the batch report.
     *
     * @param fieldKey   internal field key
     * @param header     display header
     * @param scope      {@code TRADE} or {@code MANAGED}
     * @param ruled      false when the field carries no rule
     * @param implicit   true when the coverage comes from the value type referencing a meta set
     * @param expression the field expression, {@code null} when unruled
     * @param checked    rows that actually carried a value to check
     * @param failed     rows that failed
     * @param blocked    rows that failed a blocking rule
     */
    public record FieldStat(String fieldKey, String header, String scope, boolean ruled, boolean implicit,
            String expression, int checked, int failed, int blocked) {
    }

    /**
     * One stored value its value type no longer accepts, reported apart from the rule failures.
     *
     * @param caseId     case id
     * @param rowNo      position inside the batch
     * @param testCaseId test case id
     * @param fieldKey   internal field key
     * @param header     display header
     * @param value      stored text of the cell
     * @param setName    name of the set the value type references
     * @param allowed    values the set holds now
     */
    public record EnumMismatch(String caseId, int rowNo, String testCaseId, String fieldKey,
            String header, String value, String setName, List<String> allowed) {
        public EnumMismatch {
            allowed = List.copyOf(allowed);
        }
    }

    /**
     * Validation result of one case or one batch.
     *
     * @param scope         {@code CASE} or {@code BATCH}
     * @param targetId      case id or batch id
     * @param productId     product of the checked rows
     * @param ignoreCase    true when rules were matched case-insensitively
     * @param skipBlank     true when blank values were left unchecked
     * @param rowsChecked   rows inspected
     * @param rowsFailed    rows with at least one failing field
     * @param rowsBlocked   rows with at least one failure of severity {@code ERROR}
     * @param failures      every failing field of every row
     * @param fields        per field counters, ruled and unruled alike
     * @param unruledFields headers of the fields without any rule
     * @param truncated     true when only the first {@link #MAX_CASES} rows were checked
     * @param formulaCells  cells left out because the export wrote a formula result there; a rule is
     *                      written for the stored value, so a computed value is not checked
     * @param enumMismatches values an enumerated field no longer accepts; they do not change the pass or
     *                      block counts, they only show that the dictionary moved after the row was written
     */
    public record Result(String scope, String targetId, String productId, String productName, boolean ignoreCase,
            boolean skipBlank, int rowsChecked, int rowsFailed, int rowsBlocked, List<RowResult> failures,
            List<FieldStat> fields, List<String> unruledFields, boolean truncated, int formulaCells,
            List<EnumMismatch> enumMismatches) {
        public Result {
            failures = List.copyOf(failures);
            fields = List.copyOf(fields);
            unruledFields = List.copyOf(unruledFields);
            enumMismatches = List.copyOf(enumMismatches);
        }
    }

    private final TestCaseRepository cases;
    private final ImportBatchRepository batches;
    private final ProductCatalog products;
    private final FieldRules fieldRules;
    private final CaseJsonCodec codec;
    private final ExportService exports;

    public ValidationService(TestCaseRepository cases, ImportBatchRepository batches, ProductCatalog products,
            FieldRules fieldRules, CaseJsonCodec codec, ExportService exports) {
        this.cases = cases;
        this.batches = batches;
        this.products = products;
        this.fieldRules = fieldRules;
        this.codec = codec;
        this.exports = exports;
    }

    /** Validates one case; unknown cases answer 404. */
    public Result validateCase(String tenantId, String caseId, ValidationOptions options) {
        TestCaseRecord record = cases.find(tenantId, caseId)
                .orElseThrow(() -> ApiException.notFound("Case " + caseId + " does not exist"));
        return validate(tenantId, "CASE", caseId, record.productId(), List.of(record), false, options);
    }

    /** Validates every active case of one batch; unknown batches answer 404. */
    public Result validateBatch(String tenantId, String batchId, ValidationOptions options) {
        ImportBatchRow batch = batches.find(tenantId, batchId)
                .filter(row -> !"DELETED".equals(row.status()))
                .orElseThrow(() -> ApiException.notFound("Batch " + batchId + " does not exist"));
        List<TestCaseRecord> rows = cases.listForExport(tenantId, batchId);
        boolean truncated = rows.size() > MAX_CASES;
        if (truncated) {
            rows = rows.subList(0, MAX_CASES);
        }
        return validate(tenantId, "BATCH", batchId, batch.productId(), rows, truncated, options);
    }

    /**
     * Validates the rows of one stored export record, or a single row of it.
     *
     * <p>The cells come from the CSV archive, so a formula column is checked on the value the file
     * carries, not on its formula. Columns are matched to the product by header, the way the export
     * wrote them; a column the product does not declare is ignored, exactly like an unmapped import
     * column. Unknown records answer 404, an unknown row number as well.
     *
     * @param rowNo 1-based data row to check, {@code null} checks the whole record
     */
    public Result validateExport(String tenantId, String exportId, Integer rowNo, ValidationOptions options) {
        ExportJobRow job = exports.requireJob(tenantId, exportId);
        if (job.productId() == null || job.productId().isBlank()) {
            throw ApiException.invalid("Export " + exportId + " has no product to validate against");
        }
        ProductSchema schema = products.require(tenantId, job.productId());
        ExportService.ExportPreview csv = exports.readRows(tenantId, exportId, MAX_CASES);
        List<ColumnTarget> targets = columnTargets(schema, csv.headers());
        List<Set<String>> formulaKeys = formulaKeys(tenantId, job.batchId());
        List<RowTexts> rows = new ArrayList<>();
        for (int index = 0; index < csv.rows().size(); index++) {
            int number = index + 1;
            if (rowNo != null && rowNo != number) {
                continue;
            }
            CellTexts texts = texts(targets, csv.rows().get(index));
            Set<String> formulas = number <= formulaKeys.size() ? formulaKeys.get(number - 1) : Set.of();
            rows.add(new RowTexts(exportId + "#" + number, number,
                    texts.managedValue(ManagedColumnClassifier.DEFAULT_TESTCASE_ID_KEY), texts, formulas));
        }
        if (rowNo != null && rows.isEmpty()) {
            throw ApiException.notFound("Row " + rowNo + " does not exist in export " + exportId);
        }
        boolean truncated = rowNo == null && csv.truncated();
        return validateRows(tenantId, "EXPORT", exportId, job.productId(), rows, truncated, options);
    }

    /**
     * Fields that carried a formula in each row of the exported batch, in file order.
     *
     * <p>The export has no record of its cells, so the source batch is asked: it knows which fields
     * were formulas, and a formula result must not be validated against a rule written for the stored
     * value. An export built from a loose selection has no such source, so nothing is skipped there.
     *
     * @return one entry per row, empty when the source is unknown
     */
    private List<Set<String>> formulaKeys(String tenantId, String batchId) {
        if (batchId == null || batchId.isBlank()) {
            return List.of();
        }
        List<Set<String>> rows = new ArrayList<>();
        for (TestCaseRecord record : cases.listForExport(tenantId, batchId)) {
            Set<String> keys = new LinkedHashSet<>(codec.tradeFormulas(record.formulaJson()).keySet());
            keys.addAll(codec.managedFormulas(record.formulaJson()).keySet());
            rows.add(keys);
        }
        return rows;
    }

    /** One row to check, whatever the source: stored case, batch row or CSV line of an export. */
    private record RowTexts(String rowId, int rowNo, String testCaseId, CellTexts texts,
            Set<String> formulaKeys) {
    }

    /**
     * One CSV column of an export record and the stored cell it feeds.
     *
     * @param fieldKey   trade field key, {@code null} for a managed column
     * @param managedKey {@code managed_json} storage key, {@code null} for a trade field
     */
    private record ColumnTarget(String fieldKey, String managedKey) {
    }

    /**
     * Matches the header row of an export to the product definition.
     *
     * <p>A managed storage key such as {@code _TestCaseId} wins over a normalized header match, then the
     * trade fields are taken in header order so duplicated headers keep the order the export wrote them
     * in; a header that only looks like a managed column ({@code Remarks}, {@code Case Id}) falls back to
     * the managed field of that kind, which is what the import layout does.
     *
     * @param headers header row of the file, in column order
     * @return one entry per column, {@code null} when the product does not declare it
     */
    private static List<ColumnTarget> columnTargets(ProductSchema schema, List<String> headers) {
        Map<String, String> storageKeys = ManagedColumnClassifier.storageKeys(schema.fields());
        Map<String, String> managedByStorage = new LinkedHashMap<>();
        Map<ManagedKind, String> managedByKind = new LinkedHashMap<>();
        for (FieldDef field : schema.fields()) {
            if (!field.isManaged()) {
                continue;
            }
            String storageKey = storageKeys.getOrDefault(field.key(), field.key());
            managedByStorage.put(storageKey, field.key());
            managedByKind.putIfAbsent(ManagedColumnClassifier.classify(field.header()), field.key());
        }
        Map<String, Deque<FieldDef>> tradeByHeader = new LinkedHashMap<>();
        for (FieldDef field : schema.tradeFields()) {
            tradeByHeader.computeIfAbsent(HeaderNormalizer.normalize(field.header()),
                    key -> new ArrayDeque<>()).addLast(field);
        }
        List<ColumnTarget> targets = new ArrayList<>(headers.size());
        for (String header : headers) {
            String text = header == null ? "" : header.trim();
            String managedField = managedByStorage.get(text);
            if (managedField != null) {
                targets.add(new ColumnTarget(null, storageKeys.getOrDefault(managedField, managedField)));
                continue;
            }
            Deque<FieldDef> queue = tradeByHeader.get(HeaderNormalizer.normalize(text));
            FieldDef trade = queue == null ? null : queue.pollFirst();
            if (trade != null) {
                targets.add(new ColumnTarget(trade.key(), null));
                continue;
            }
            ManagedKind kind = ManagedColumnClassifier.classify(text);
            String fallback = kind == ManagedKind.PLAIN ? null : managedByKind.get(kind);
            targets.add(fallback == null ? null
                    : new ColumnTarget(null, storageKeys.getOrDefault(fallback, fallback)));
        }
        return targets;
    }

    /** Builds the cell texts of one CSV row from the columns its product declares. */
    private static CellTexts texts(List<ColumnTarget> targets, List<String> cells) {
        Map<String, String> data = new LinkedHashMap<>();
        Map<String, String> managed = new LinkedHashMap<>();
        for (int column = 0; column < targets.size() && column < cells.size(); column++) {
            ColumnTarget target = targets.get(column);
            String text = cells.get(column);
            if (target == null || text == null) {
                continue;
            }
            if (target.fieldKey() != null) {
                data.put(target.fieldKey(), text);
            } else if (target.managedKey() != null) {
                managed.put(target.managedKey(), text);
            }
        }
        return new CellTexts(data, managed);
    }

    private Result validate(String tenantId, String scope, String targetId, String productId,
            List<TestCaseRecord> records, boolean truncated, ValidationOptions options) {
        List<RowTexts> rows = new ArrayList<>(records.size());
        for (TestCaseRecord record : records) {
            rows.add(new RowTexts(record.id(), record.rowNo(), record.testCaseId(), codec.texts(record),
                    Set.of()));
        }
        return validateRows(tenantId, scope, targetId, productId, rows, truncated, options);
    }

    private Result validateRows(String tenantId, String scope, String targetId, String productId,
            List<RowTexts> rows, boolean truncated, ValidationOptions options) {
        ValidationOptions effective = options == null ? ValidationOptions.DEFAULT : options;
        ProductSchema schema = products.require(tenantId, productId);
        FieldRules.Plan plan = fieldRules.plan(tenantId, productId, schema);

        Map<String, int[]> counters = new LinkedHashMap<>();
        plan.bindings().forEach(binding -> counters.put(binding.fieldKey(), new int[3]));
        List<RowResult> failures = new ArrayList<>();
        List<EnumMismatch> enumMismatches = new ArrayList<>();
        int failed = 0;
        int blocked = 0;
        int formulaCells = 0;
        for (RowTexts row : rows) {
            CellTexts texts = row.texts();
            List<FieldRules.Check> checks = new ArrayList<>();
            for (FieldRules.Check check : fieldRules.check(plan, schema, texts, effective)) {
                if (row.formulaKeys().contains(check.fieldKey())) {
                    // the export wrote a formula result here; the rule was written for a stored value
                    if (checked(effective, check)) {
                        formulaCells++;
                    }
                    continue;
                }
                checks.add(check);
            }
            for (FieldRules.Check check : checks) {
                int[] counter = counters.get(check.fieldKey());
                if (counter != null && checked(effective, check)) {
                    counter[0]++;
                }
            }
            for (FieldRules.EnumMismatch mismatch : fieldRules.enumMismatches(plan, schema, texts)) {
                if (row.formulaKeys().contains(mismatch.fieldKey())) {
                    continue;
                }
                enumMismatches.add(new EnumMismatch(row.rowId(), row.rowNo(), row.testCaseId(),
                        mismatch.fieldKey(), mismatch.header(), mismatch.value(), mismatch.setName(),
                        mismatch.allowed()));
            }
            List<FieldRules.Failure> rowFailures = fieldRules.failures(checks);
            boolean rowBlocked = false;
            for (FieldRules.Failure failure : rowFailures) {
                int[] counter = counters.get(failure.fieldKey());
                if (counter != null) {
                    counter[1]++;
                    if (failure.severity() == ValidationSeverity.ERROR) {
                        counter[2]++;
                    }
                }
                rowBlocked |= failure.severity() == ValidationSeverity.ERROR;
            }
            if (!rowFailures.isEmpty()) {
                failed++;
                if (rowBlocked) {
                    blocked++;
                }
                failures.add(new RowResult(row.rowId(), row.rowNo(), row.testCaseId(), rowFailures,
                        rowBlocked));
            }
        }

        List<FieldStat> stats = new ArrayList<>();
        for (FieldRules.Check check : fieldRules.check(plan, schema, CellTexts.EMPTY, effective)) {
            int[] counter = counters.getOrDefault(check.fieldKey(), new int[3]);
            stats.add(new FieldStat(check.fieldKey(), check.header(), check.scope(), check.applied(),
                    check.implicit(), check.expression(), counter[0], counter[1], counter[2]));
        }
        List<String> unruled = stats.stream().filter(stat -> !stat.ruled()).map(FieldStat::header).toList();
        return new Result(scope, targetId, productId, schema.name(), effective.ignoreCase(),
                effective.skipBlank(),
                rows.size(), failed, blocked, failures, stats, unruled, truncated, formulaCells,
                enumMismatches);
    }

    /** True when this check carried a value the run actually inspected. */
    private static boolean checked(ValidationOptions options, FieldRules.Check check) {
        if (!check.applied()) {
            return false;
        }
        return !options.skipBlank() || (check.value() != null && !check.value().isBlank());
    }
}
