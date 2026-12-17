package ac.core.service.cases;

import ac.core.common.ApiException;
import ac.core.common.ErrorCode;
import ac.core.common.JsonSupport;
import ac.core.common.PageQuery;
import ac.core.common.PageResult;
import ac.core.common.TimeProvider;
import ac.core.config.AppProperties;
import ac.core.persistence.CaseFilter;
import ac.core.persistence.MetaRepository;
import ac.core.persistence.TestCaseRecord;
import ac.core.persistence.TestCaseRepository;
import ac.core.service.meta.MetaSetType;
import ac.core.service.product.ProductCatalog;
import ac.domain.casefile.CaseValidator;
import ac.domain.casefile.Formulas;
import ac.domain.casefile.RecordIdGenerator;
import ac.domain.casefile.ValidationIssue;
import ac.domain.casefile.CellTexts;
import ac.domain.layout.ManagedColumnKeys;
import ac.domain.product.FieldCodec;
import ac.domain.product.FieldDef;
import ac.domain.product.FieldRole;
import ac.domain.product.ProductSchema;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Case queries, vertical view, editing and deletion. */
@Service
public class CaseService {

    private static final int PREVIEW_FIELDS = 4;
    /** Column token of the derived test case id inside the configurable case table. */
    public static final String SYS_TEST_CASE_ID = "sys:testCaseId";
    /** Prefix of a product field column token. */
    public static final String FIELD_TOKEN = "f:";
    /** System columns that never take part in a bulk update. */
    private static final java.util.Set<String> BULK_READ_ONLY_FIELDS = java.util.Set.of("testCaseId",
            "originalRecordId", "businessRecordId", "sourceRow");
    private static final int BULK_SAMPLES = 5;
    private static final int BULK_ISSUES = 20;
    private static final int BULK_FORMULA_LENGTH = 512;

    private final TestCaseRepository repository;
    private final ProductCatalog products;
    private final CaseJsonCodec codec;
    private final JsonSupport json;
    private final TimeProvider time;
    private final AppProperties properties;
    private final ac.core.persistence.MetaRepository metaStore;

    public CaseService(TestCaseRepository repository, ProductCatalog products, CaseJsonCodec codec,
            JsonSupport json, TimeProvider time, AppProperties properties,
            ac.core.persistence.MetaRepository metaStore) {
        this.repository = repository;
        this.products = products;
        this.codec = codec;
        this.json = json;
        this.time = time;
        this.properties = properties;
        this.metaStore = metaStore;
    }

    public PageResult<CaseSummary> search(String tenantId, CaseFilter filter) {
        return search(tenantId, filter, List.of());
    }

    /**
     * Same page of cases, plus the values of the columns the case table asked for.
     *
     * @param columns column tokens in display order: {@code sys:testCaseId} for the derived test
     *                case id, {@code f:<fieldKey>} for a product field; unknown tokens are ignored
     */
    public PageResult<CaseSummary> search(String tenantId, CaseFilter filter, List<String> columns) {
        CaseQuery query = CaseQuery.parse(filter.query());
        if (filter.keySearch() && query.advanced()) {
            return searchByQuery(tenantId, filter, columns, query);
        }
        List<TestCaseRecord> records = repository.page(tenantId, filter);
        long total = repository.count(tenantId, filter);
        List<CaseSummary> items = new ArrayList<>(records.size());
        Map<String, ProductSchema> schemas = new LinkedHashMap<>();
        for (TestCaseRecord record : records) {
            ProductSchema schema = schemas.computeIfAbsent(record.productId(),
                    productId -> products.require(tenantId, productId));
            items.add(toSummary(record, schema, columns));
        }
        return new PageResult<>(items, filter.page().page(), filter.page().size(), total);
    }

    /**
     * One page of the advanced search: the expression spans the stored JSON payloads, so the batch is
     * read once, filtered, sorted and sliced here instead of by SQL.
     *
     * @param tenantId bound tenant
     * @param filter   batch scope, sort, page and the expression in {@code query}
     * @param columns  column tokens of the case table
     * @param query    already parsed expression
     * @return matching page plus the total number of matches
     */
    private PageResult<CaseSummary> searchByQuery(String tenantId, CaseFilter filter, List<String> columns,
            CaseQuery query) {
        String batchId = filter.batchId();
        if (batchId == null || batchId.isBlank()) {
            throw ApiException.invalid("The advanced search needs a batch scope");
        }
        if (filter.page() == null) {
            throw ApiException.invalid("The advanced search needs a page request");
        }
        List<TestCaseRecord> rows = repository.listForBatch(tenantId, batchId,
                Boolean.TRUE.equals(filter.hasFormula()));
        ProductSchema schema = batchSchema(tenantId, batchId, rows);
        RowIndex index = indexOf(schema, rows, query);
        List<TestCaseRecord> matched = filterRows(rows, query, index, Integer.MAX_VALUE);
        sortRecords(matched, filter.sort());
        int size = filter.page().size();
        int from = Math.min(filter.page().offset(), matched.size());
        int to = Math.min(from + size, matched.size());
        List<CaseSummary> items = new ArrayList<>(to - from);
        for (TestCaseRecord record : matched.subList(from, to)) {
            items.add(toSummary(record, schema, columns));
        }
        return new PageResult<>(items, filter.page().page(), size, matched.size());
    }

    /**
     * Case counters of one batch for the given expression: how many cases match, and how many of the
     * matches carry a formula. An expression that needs the rows is evaluated once for both numbers.
     *
     * @param tenantId  bound tenant
     * @param batchId   batch scope
     * @param queryText search expression, may be blank
     * @return {@code total} and {@code withFormula}
     */
    public Map<String, Long> caseCounters(String tenantId, String batchId, String queryText) {
        CaseQuery query = CaseQuery.parse(queryText);
        Map<String, Long> counts = new LinkedHashMap<>();
        if (query.advanced()) {
            List<TestCaseRecord> rows = repository.listForBatch(tenantId, batchId, null);
            ProductSchema schema = batchSchema(tenantId, batchId, rows);
            RowIndex index = indexOf(schema, rows, query);
            List<TestCaseRecord> matched = filterRows(rows, query, index, Integer.MAX_VALUE);
            counts.put("total", (long) matched.size());
            counts.put("withFormula", matched.stream().filter(row -> row.formulaCount() > 0).count());
            return counts;
        }
        PageQuery probe = PageQuery.of(1, 1);
        counts.put("total", repository.count(tenantId,
                new CaseFilter(batchId, queryText, false, "row", probe).byKeyOnly()));
        counts.put("withFormula", repository.count(tenantId,
                new CaseFilter(batchId, queryText, true, "row", probe).byKeyOnly()));
        return counts;
    }

    /**
     * Builds the field lookup of one batch and rejects a field name the product does not have, so a
     * typo answers an error instead of an empty list.
     *
     * @param schema product schema of the batch, may be null for an empty batch
     * @param rows   rows of the batch
     * @param query  parsed expression
     * @return name to key lookup
     */
    private RowIndex indexOf(ProductSchema schema, List<TestCaseRecord> rows, CaseQuery query) {
        RowIndex index = new RowIndex(schema, rows, codec);
        List<String> unknown = query.fieldNames().stream()
                .filter(name -> !index.known(name))
                .toList();
        if (!unknown.isEmpty()) {
            throw ApiException.invalid("Unknown field in the search: " + String.join(", ", unknown));
        }
        return index;
    }

    /**
     * Rows of one batch that satisfy the expression, in natural row order.
     *
     * @param rows rows of the batch
     * @param query parsed expression
     * @param index field lookup of the batch
     * @param cap   stop after that many matches
     * @return matching rows
     */
    private List<TestCaseRecord> filterRows(List<TestCaseRecord> rows, CaseQuery query, RowIndex index,
            int cap) {
        List<TestCaseRecord> matched = new ArrayList<>();
        for (TestCaseRecord record : rows) {
            if (query.matches(new RecordRow(record, index))) {
                matched.add(record);
                if (matched.size() >= cap) {
                    break;
                }
            }
        }
        return matched;
    }

    /** Product schema of a batch, taken from its rows or, for an empty batch, from its product id. */
    private ProductSchema batchSchema(String tenantId, String batchId, List<TestCaseRecord> rows) {
        if (!rows.isEmpty()) {
            return products.require(tenantId, rows.get(0).productId());
        }
        return repository.productIdOfBatch(tenantId, batchId)
                .map(productId -> products.require(tenantId, productId))
                .orElse(null);
    }

    /**
     * Applies the sort of the case list in memory, mirroring the SQL order: the field, then the row
     * number as the tiebreak.
     *
     * @param rows rows to sort in place
     * @param sort {@code row|key|formulas|updated}, optionally with {@code _asc}/{@code _desc}
     */
    private static void sortRecords(List<TestCaseRecord> rows, String sort) {
        String key = sort == null || sort.isBlank() ? "row" : sort.trim().toLowerCase(java.util.Locale.ROOT);
        boolean ascending = key.endsWith("_asc");
        boolean descending = key.endsWith("_desc");
        String field = ascending ? key.substring(0, key.length() - 4)
                : descending ? key.substring(0, key.length() - 5) : key;
        boolean up = ascending || (!descending && "row".equals(field));
        java.util.Comparator<TestCaseRecord> byField = switch (field) {
            case "key" -> java.util.Comparator.comparing(
                    (TestCaseRecord row) -> row.keyValue() == null ? "" : row.keyValue(),
                    String.CASE_INSENSITIVE_ORDER);
            case "formulas" -> java.util.Comparator.comparingInt(TestCaseRecord::formulaCount);
            case "updated" -> java.util.Comparator.comparing(
                    (TestCaseRecord row) -> row.updatedAt() == null ? LocalDateTime.MIN : row.updatedAt());
            default -> java.util.Comparator.comparingInt(TestCaseRecord::rowNo);
        };
        rows.sort((up ? byField : byField.reversed()).thenComparingInt(TestCaseRecord::rowNo));
    }

    /**
     * Name to field key lookup of one batch: the internal key, the header, its display form, the
     * aliases and the keys of the managed columns and unmapped columns all answer.
     */
    private static final class RowIndex {

        private final Map<String, String> keys = new LinkedHashMap<>();

        RowIndex(ProductSchema schema, List<TestCaseRecord> rows, CaseJsonCodec codec) {
            if (schema != null) {
                // a managed column is stored under its header, not under its field key
                Map<String, String> storage = ManagedColumnKeys.storageKeys(schema.fields());
                for (FieldDef field : schema.fields()) {
                    String key = field.isManaged() ? storage.getOrDefault(field.key(), field.key()) : field.key();
                    register(field.key(), key);
                    register(field.header(), key);
                    register(field.displayHeader(), key);
                    field.aliases().forEach(alias -> register(alias, key));
                }
            }
            for (TestCaseRecord record : rows) {
                codec.rawTexts(record.rawJson()).managed().keySet().forEach(key -> register(key, key));
                codec.managedFormulas(record.formulaJson()).keySet().forEach(key -> register(key, key));
            }
        }

        private void register(String name, String key) {
            if (name != null && !name.isBlank()) {
                keys.putIfAbsent(name.trim().toLowerCase(java.util.Locale.ROOT), key);
            }
        }

        boolean known(String name) {
            return keys.containsKey(name.trim().toLowerCase(java.util.Locale.ROOT));
        }

        /** Every internal key of the batch, so the {@code value:} scope can walk all fields. */
        java.util.Set<String> keySet() {
            return new java.util.LinkedHashSet<>(keys.values());
        }

        String key(String name) {
            return keys.get(name.trim().toLowerCase(java.util.Locale.ROOT));
        }
    }

    /** One stored row seen through the expression language; payloads are parsed on first use. */
    private final class RecordRow implements CaseQuery.Row {

        private final TestCaseRecord record;
        private final RowIndex index;
        private CellTexts texts;
        private Map<String, Object> normalized;
        private Map<String, String> extras;
        private Collection<String> keys;
        private List<String> formulas;

        RecordRow(TestCaseRecord record, RowIndex index) {
            this.record = record;
            this.index = index;
        }

        @Override
        public String testCaseId() {
            return record.testCaseId();
        }

        @Override
        public String keyValue() {
            return record.keyValue();
        }

        @Override
        public String value(String fieldKey) {
            CellTexts current = texts();
            String trade = current.trade(fieldKey);
            if (trade != null) {
                return trade;
            }
            String managed = current.managedValue(fieldKey);
            return managed != null ? managed : extras().get(fieldKey);
        }

        @Override
        public String normalized(String fieldKey) {
            Object value = normalized().get(fieldKey);
            return value == null ? null : String.valueOf(value);
        }

        @Override
        public String formula(String fieldKey) {
            String trade = codec.tradeFormulas(record.formulaJson()).get(fieldKey);
            return trade != null ? trade : codec.managedFormulas(record.formulaJson()).get(fieldKey);
        }

        @Override
        public Collection<String> fieldKeys() {
            if (keys == null) {
                java.util.LinkedHashSet<String> collected = new java.util.LinkedHashSet<>(index.keySet());
                collected.addAll(texts().data().keySet());
                collected.addAll(texts().managed().keySet());
                collected.addAll(extras().keySet());
                keys = collected;
            }
            return keys;
        }

        @Override
        public Collection<String> formulas() {
            if (formulas == null) {
                List<String> collected = new ArrayList<>(codec.tradeFormulas(record.formulaJson()).values());
                collected.addAll(codec.managedFormulas(record.formulaJson()).values());
                formulas = collected;
            }
            return formulas;
        }

        @Override
        public String resolveField(String name) {
            return index.key(name);
        }

        private CellTexts texts() {
            if (texts == null) {
                texts = codec.texts(record);
            }
            return texts;
        }

        private Map<String, Object> normalized() {
            if (normalized == null) {
                normalized = json.toMap(record.dataJson());
            }
            return normalized;
        }

        private Map<String, String> extras() {
            if (extras == null) {
                Map<String, String> parsed = new LinkedHashMap<>();
                json.toMapOrEmpty(record.extrasJson()).forEach((key, value) -> {
                    if (value != null) {
                        parsed.put(key, String.valueOf(value));
                    }
                });
                extras = parsed;
            }
            return extras;
        }
    }

    public TestCaseRecord require(String tenantId, String caseId) {
        return repository.find(tenantId, caseId)
                .filter(row -> "ACTIVE".equals(row.status()))
                .orElseThrow(() -> ApiException.notFound("Case " + caseId + " does not exist"));
    }

    public List<TestCaseRecord> requireAll(String tenantId, Collection<String> caseIds) {
        List<TestCaseRecord> records = repository.findByIds(tenantId, caseIds);
        if (records.size() != caseIds.size()) {
            throw ApiException.notFound("Some selected cases no longer exist");
        }
        return records;
    }

    public CaseDetail detail(String tenantId, String caseId) {
        return toDetail(require(tenantId, caseId));
    }

    public CaseDetail toDetail(TestCaseRecord record) {
        CellTexts texts = codec.texts(record);
        return new CaseDetail(record.id(), record.batchId(), record.productId(), record.productName(),
                record.origin(),
                record.rowNo(), record.sourceRow(), record.testCaseId(), record.testCaseIdSource(),
                record.originalRecordId(), record.businessRecordId(), record.coreBusinessRecordId(),
                record.keyValue(), record.version(),
                json.toMap(record.dataJson()), texts.data(),
                texts.managed(),
                codec.tradeFormulas(record.formulaJson()), codec.managedFormulas(record.formulaJson()),
                codec.unresolvedFormulas(record.formulaJson()),
                toStringMap(json.toMapOrEmpty(record.extrasJson())),
                record.createdAt(), record.updatedAt());
    }

    public VerticalView vertical(String tenantId, String caseId) {
        TestCaseRecord record = require(tenantId, caseId);
        ProductSchema schema = products.require(tenantId, record.productId());
        CellTexts texts = codec.texts(record);
        Map<String, String> extras = toStringMap(json.toMapOrEmpty(record.extrasJson()));
        Map<String, String> formulas = codec.tradeFormulas(record.formulaJson());
        Map<String, String> managedFormulas = codec.managedFormulas(record.formulaJson());
        // the normalized copy is what the value filter compares against, so a column written as
        // 09.11.2026 still answers date:>=2026-01-01 without knowing its format
        Map<String, Object> normalized = json.toMap(record.dataJson());

        List<VerticalView.VerticalRow> trade = new ArrayList<>();
        for (FieldDef field : schema.tradeFields()) {
            Object copy = normalized.get(field.key());
            trade.add(new VerticalView.VerticalRow(field.key(), field.displayHeader(),
                    nullToEmpty(texts.trade(field.key())),
                    copy == null ? null : String.valueOf(copy),
                    formulas.get(field.key()),
                    // the column shows the value type, which is the union of $FIELD_VALUE_TYPE and
                    // _FIELD_VALUE_TYPE, so the type filter of the console can reuse the same labels
                    schema.valueTypeLabel(field.key(), field.type().name()),
                    field.isKey(), field.blankColumn()));
        }

        List<VerticalView.VerticalRow> managedRows = new ArrayList<>();
        texts.managed().forEach((key, value) -> managedRows.add(new VerticalView.VerticalRow(key, key, value,
                null, managedFormulas.get(key), "TEXT", false, false)));

        List<VerticalView.VerticalRow> extraRows = new ArrayList<>();
        extras.forEach((key, value) -> extraRows.add(new VerticalView.VerticalRow(key, key, value, null,
                null, "TEXT", false, false)));

        List<VerticalView.VerticalSection> sections = new ArrayList<>();
        sections.add(new VerticalView.VerticalSection("trade", "交易字段", trade));
        if (!managedRows.isEmpty()) {
            sections.add(new VerticalView.VerticalSection("managed", "管理字段", managedRows));
        }
        if (!extraRows.isEmpty()) {
            sections.add(new VerticalView.VerticalSection("extras", "未映射列", extraRows));
        }
        int rowCount = repository.countByBatch(tenantId, record.batchId());
        return new VerticalView(record.id(), record.testCaseId(), record.productId(), schema.name(),
                record.rowNo(), rowCount, sections);
    }

    @Transactional
    public CaseDetail update(String tenantId, String caseId, UpdateCaseRequest request) {
        TestCaseRecord record = require(tenantId, caseId);
        ProductSchema schema = products.require(tenantId, record.productId());
        CaseValidator.CaseValidation validation = CaseValidator.validate(schema, request.values());
        if (!validation.valid()) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "Some values are invalid",
                    Map.of("issues", validation.issues()));
        }

        Map<String, Object> merged = new LinkedHashMap<>(json.toMap(record.dataJson()));
        for (String key : request.values().keySet()) {
            merged.remove(key);
        }
        // only date / time / date time / boolean / numeric fields keep a normalized copy
        Map<String, Object> normalized = new LinkedHashMap<>();
        validation.values().forEach((key, value) -> {
            FieldDef field = schema.byKey().get(key);
            if (field != null && field.type().normalized() && value != null) {
                normalized.put(key, value);
            }
        });
        merged.putAll(normalized);

        Map<String, String> formulas = new LinkedHashMap<>(codec.tradeFormulas(record.formulaJson()));
        formulas.putAll(codec.managedFormulas(record.formulaJson()));
        applyFormulaChanges(schema, formulas, request.formulas());
        Map<String, String> managed = toStringMap(json.toMapOrEmpty(record.managedJson()));
        managed.putAll(request.managed());
        // a blank managed column is dropped, mirroring the bulk update semantics
        managed.entrySet().removeIf(entry -> entry.getValue() == null || entry.getValue().isBlank());

        CellTexts rawTexts = mergeRawTexts(record, request);
        CellTexts texts = CellTexts.of(merged, managed, rawTexts);

        String businessRecordId = RecordIdGenerator.businessId(schema, texts, hashFormulas(formulas),
                properties.getIds().getHashLength());
        String coreBusinessRecordId = RecordIdGenerator.coreBusinessId(schema, texts, hashFormulas(formulas),
                properties.getIds().getHashLength());
        String keyValue = null;
        if (schema.uniqueField() != null) {
            keyValue = keyValue(schema, texts);
        }

        String searchText = buildSearchText(keyValue, texts,
                toStringMap(json.toMapOrEmpty(record.extrasJson())));
        LocalDateTime now = time.nowUtc();
        int updated = repository.updateCase(tenantId, caseId, request.version(),
                codec.dataJson(schema, merged),
                codec.managedJson(managed),
                codec.rawJson(rawTexts),
                codec.formulaJson(schema, formulas, record.formulaJson()),
                formulas.size(), searchText, keyValue,
                businessRecordId.isEmpty() ? record.businessRecordId() : businessRecordId,
                coreBusinessRecordId.isEmpty() ? record.coreBusinessRecordId() : coreBusinessRecordId, now);
        if (updated == 0) {
            throw new ApiException(ErrorCode.CONFLICT,
                    "The case was modified by someone else, reload and try again");
        }
        return detail(tenantId, caseId);
    }

    /**
     * Removes one case for good.
     *
     * <p>Deleting a case is not a reversible soft delete: the row and the references other rows hold on
     * it (clone ancestry, legacy dispatch links) are removed in the same transaction, so no dead id
     * stays behind.
     *
     * @param tenantId tenant scope
     * @param caseId   case to remove
     */
    @Transactional
    public void delete(String tenantId, String caseId) {
        require(tenantId, caseId);
        repository.purgeByIds(tenantId, List.of(caseId));
    }

    /**
     * Removes the selected cases for good, see {@link #delete(String, String)}.
     *
     * @param tenantId tenant scope
     * @param caseIds  cases to remove
     * @return number of removed cases
     */
    @Transactional
    public int bulkDelete(String tenantId, List<String> caseIds) {
        int limit = properties.getLimits().getMaxBulkDelete();
        if (caseIds == null || caseIds.isEmpty()) {
            throw ApiException.invalid("Select at least one case");
        }
        if (caseIds.size() > limit) {
            throw ApiException.limit("At most " + limit + " cases can be deleted at once");
        }
        return repository.purgeByIds(tenantId, caseIds);
    }

    /**
     * Rewrites one field of every case in scope, either with a literal value or with a formula.
     *
     * <p>The scope is the explicit selection, the current filter or the whole batch. Values are
     * parsed once with the field type and then applied to every row; the derived columns (business
     * record id, key value and search text) are recomputed per row. Updates overwrite concurrently
     * edited rows on purpose, so a bulk run is not blocked by a stale version.
     *
     * @param tenantId bound tenant
     * @param batchId  batch whose cases are updated
     * @param request  target field, mode, payload and scope
     * @return matched/updated counters plus a short before/after preview
     */
    @Transactional
    public BulkFieldUpdateResult bulkUpdateField(String tenantId, String batchId,
            BulkFieldUpdateRequest request) {
        BulkFieldUpdateRequest.Mode mode = request.resolveMode();
        String fieldKey = request.fieldKey() == null ? "" : request.fieldKey().trim();
        if (fieldKey.isEmpty()) {
            throw ApiException.invalid("Choose a field to update");
        }
        if (BULK_READ_ONLY_FIELDS.contains(fieldKey)) {
            throw ApiException.invalid("Field '" + fieldKey + "' is read only and cannot be updated in bulk");
        }
        int limit = properties.getLimits().getMaxBulkFieldUpdate();
        List<TestCaseRecord> records = bulkTargets(tenantId, batchId, request, limit);
        if (records.isEmpty()) {
            return new BulkFieldUpdateResult(fieldKey, mode.name(), request.dryRunEnabled(), 0, 0,
                    List.of(), List.of());
        }

        ProductSchema schema = products.require(tenantId, records.get(0).productId());
        FieldDef field = schema.byKey().get(fieldKey);
        if (field == null) {
            throw ApiException.invalid("Field '" + fieldKey + "' does not exist in product "
                    + schema.name());
        }
        Object parsed = null;
        String rawValue = null;
        String formula = null;
        if (mode == BulkFieldUpdateRequest.Mode.VALUE) {
            String raw = resolveValueText(tenantId, request, BulkFieldUpdateRequest.Mode.VALUE);
            CaseValidator.CaseValidation validation = CaseValidator.validate(schema, Map.of(fieldKey, raw));
            if (!validation.valid()) {
                throw new ApiException(ErrorCode.INVALID_REQUEST,
                        "The value does not fit field '" + field.header() + "'",
                        Map.of("issues", validation.issues()));
            }
            parsed = validation.values().get(fieldKey);
            if (field.required() && parsed == null) {
                throw ApiException.invalid("Required field '" + field.header() + "' cannot be cleared in bulk");
            }
            // the submitted text becomes the new original text of every touched row
            rawValue = raw == null || raw.isEmpty() ? null : raw;
        } else if (mode == BulkFieldUpdateRequest.Mode.FORMULA) {
            if (field.role() == FieldRole.MANAGED) {
                throw ApiException.invalid("Managed columns do not support formulas in a bulk update");
            }
            formula = requireFormula(resolveValueText(tenantId, request, BulkFieldUpdateRequest.Mode.FORMULA));
        } else if (request.fromSet()) {
            throw ApiException.invalid("Clearing a field does not use a meta set");
        }

        FieldDef uniqueField = schema.uniqueField();
        if (uniqueField != null && fieldKey.equals(uniqueField.key())) {
            if (mode == BulkFieldUpdateRequest.Mode.FORMULA) {
                throw new ApiException(ErrorCode.CONFLICT,
                        "The key field '" + uniqueField.header() + "' cannot hold a formula");
            }
            if (records.size() > 1) {
                throw new ApiException(ErrorCode.CONFLICT,
                        "Setting the key field '" + uniqueField.header() + "' on " + records.size()
                                + " cases would create duplicate keys");
            }
        }

        boolean dryRun = request.dryRunEnabled();
        String key = storageKey(schema, field);
        List<BulkFieldUpdateResult.Sample> samples = new ArrayList<>();
        List<BulkFieldUpdateResult.Issue> issues = new ArrayList<>();
        int updated = 0;
        for (TestCaseRecord record : records) {
            Map<String, Object> data = new LinkedHashMap<>(json.toMap(record.dataJson()));
            Map<String, String> managed = toStringMap(json.toMapOrEmpty(record.managedJson()));
            Map<String, String> formulas = new LinkedHashMap<>(codec.tradeFormulas(record.formulaJson()));
            formulas.putAll(codec.managedFormulas(record.formulaJson()));
            Map<String, String> rawData = new LinkedHashMap<>(codec.rawTexts(record.rawJson()).data());
            Map<String, String> rawManaged = new LinkedHashMap<>(codec.rawTexts(record.rawJson()).managed());
            String before = bulkDisplay(field, CellTexts.of(data, managed, new CellTexts(rawData, rawManaged)),
                    formulas, key);
            bulkApply(mode, field, data, managed, formulas, key, parsed, formula);
            applyRawText(mode, field, key, rawValue, rawData, rawManaged);
            CellTexts rawTexts = new CellTexts(rawData, rawManaged);
            CellTexts texts = CellTexts.of(data, managed, rawTexts);
            String after = bulkDisplay(field, texts, formulas, key);
            if (samples.size() < BULK_SAMPLES) {
                samples.add(new BulkFieldUpdateResult.Sample(record.id(), record.testCaseId(), record.rowNo(),
                        before, after));
            }
            if (dryRun) {
                continue;
            }

            String businessRecordId = RecordIdGenerator.businessId(schema, texts, hashFormulas(formulas),
                    properties.getIds().getHashLength());
            String coreBusinessRecordId = RecordIdGenerator.coreBusinessId(schema, texts, hashFormulas(formulas),
                    properties.getIds().getHashLength());
            String keyValue = uniqueField == null ? null : keyValue(schema, texts);
            String searchText = buildSearchText(keyValue, texts,
                    toStringMap(json.toMapOrEmpty(record.extrasJson())));
            int changed = repository.updateCase(tenantId, record.id(), null,
                    codec.dataJson(schema, data),
                    codec.managedJson(managed),
                    codec.rawJson(rawTexts),
                    codec.formulaJson(schema, formulas, record.formulaJson()),
                    formulas.size(), searchText, keyValue,
                    businessRecordId.isEmpty() ? record.businessRecordId() : businessRecordId,
                    coreBusinessRecordId.isEmpty() ? record.coreBusinessRecordId() : coreBusinessRecordId,
                    time.nowUtc());
            if (changed == 0) {
                if (issues.size() < BULK_ISSUES) {
                    issues.add(new BulkFieldUpdateResult.Issue(record.id(), record.rowNo(), "ROW_MISSING",
                            "The case no longer exists"));
                }
            } else {
                updated++;
            }
        }
        return new BulkFieldUpdateResult(fieldKey, mode.name(), dryRun, records.size(), updated,
                samples, issues);
    }

    /** Resolves the cases a bulk update touches, honouring the selection / filter / batch scope. */
    private List<TestCaseRecord> bulkTargets(String tenantId, String batchId, BulkFieldUpdateRequest request,
            int limit) {
        BulkFieldUpdateRequest.Scope scope = request.resolveScope();
        if (scope == BulkFieldUpdateRequest.Scope.SELECTION) {
            List<TestCaseRecord> selected = new ArrayList<>();
            for (TestCaseRecord row : repository.findByIds(tenantId, request.caseIds())) {
                if ("ACTIVE".equals(row.status()) && batchId.equals(row.batchId())) {
                    selected.add(row);
                }
            }
            selected.sort(java.util.Comparator.comparingInt(TestCaseRecord::rowNo));
            if (selected.size() > limit) {
                throw ApiException.limit("At most " + limit + " cases can be updated at once");
            }
            return selected;
        }
        // the same expression the case list uses, so "current filter results" means the visible rows
        CaseQuery query = CaseQuery.parse(request.query());
        List<TestCaseRecord> rows;
        if (query.isEmpty()) {
            rows = repository.listForBatch(tenantId, batchId, request.hasFormula());
            if (rows.size() > limit) {
                throw ApiException.limit("This scope matches more than " + limit
                        + " cases, narrow it with a search or a selection");
            }
            return rows;
        }
        List<TestCaseRecord> candidates = repository.listForBatch(tenantId, batchId, request.hasFormula());
        RowIndex index = indexOf(batchSchema(tenantId, batchId, candidates), candidates, query);
        rows = filterRows(candidates, query, index, limit + 1);
        if (rows.size() > limit) {
            throw ApiException.limit("This scope matches more than " + limit
                    + " cases, narrow it with a search or a selection");
        }
        return rows;
    }

    /**
     * Original texts after a single case save: previous texts plus the exact strings the user
     * submitted.
     */
    private CellTexts mergeRawTexts(TestCaseRecord record, UpdateCaseRequest request) {
        CellTexts previous = codec.rawTexts(record.rawJson());
        Map<String, String> rawData = new LinkedHashMap<>(previous.data());
        Map<String, String> rawManaged = new LinkedHashMap<>(previous.managed());
        request.values().forEach((key, value) -> {
            if (value == null || value.isEmpty()) {
                rawData.remove(key);
            } else {
                rawData.put(key, value);
            }
        });
        request.managed().forEach((key, value) -> {
            if (value == null || value.isBlank()) {
                rawManaged.remove(key);
            } else {
                rawManaged.put(key, value);
            }
        });
        return new CellTexts(rawData, rawManaged);
    }

    /**
     * Keeps the original text of the bulk updated field in step with the new value.
     *
     * <p>The submitted text is stored verbatim, so a value typed as {@code 1,500,000.00} stays the
     * original text and the screens keep showing it. The normalized copy is maintained separately by
     * {@link #bulkApply}.
     */
    private void applyRawText(BulkFieldUpdateRequest.Mode mode, FieldDef field, String fieldKey,
            String rawText, Map<String, String> rawData, Map<String, String> rawManaged) {
        if (mode == BulkFieldUpdateRequest.Mode.FORMULA) {
            // the formula text lives in formula_json, the original text stays as it is
            return;
        }
        String text = mode == BulkFieldUpdateRequest.Mode.CLEAR || rawText == null || rawText.isBlank()
                ? null : rawText;
        if (field.role() == FieldRole.MANAGED) {
            if (text == null) {
                rawManaged.remove(fieldKey);
            } else {
                rawManaged.put(fieldKey, text);
            }
            return;
        }
        if (text == null) {
            rawData.remove(fieldKey);
        } else {
            rawData.put(fieldKey, text);
        }
    }

    /** Unique key text of one row, taken from the original text of the key field. */
    private String keyValue(ProductSchema schema, CellTexts texts) {
        FieldDef unique = schema.uniqueField();
        if (unique == null) {
            return null;
        }
        String text = texts.trade(unique.key());
        return text == null || text.isBlank() ? null : FieldCodec.canonical(unique, text);
    }

    /** Current display text of the target field, used for the before/after preview. */
    private String bulkDisplay(FieldDef field, CellTexts texts, Map<String, String> formulas, String key) {
        String formula = formulas.get(key);
        if (formula != null) {
            return "\u0192 " + formula;
        }
        if (field.role() == FieldRole.MANAGED) {
            return nullToEmpty(texts.managedValue(key));
        }
        return nullToEmpty(texts.trade(key));
    }

    /** Applies one mode to the in-memory representation of a single case. */
    private void bulkApply(BulkFieldUpdateRequest.Mode mode, FieldDef field, Map<String, Object> data,
            Map<String, String> managed, Map<String, String> formulas, String key, Object parsed,
            String formula) {
        boolean managedField = field.role() == FieldRole.MANAGED;
        String text = parsed == null ? null : FieldCodec.format(field, parsed);
        switch (mode) {
            case VALUE -> {
                formulas.remove(key);
                if (managedField) {
                    if (text == null) {
                        managed.remove(key);
                    } else {
                        managed.put(key, text);
                    }
                } else if (parsed == null || !field.type().normalized()) {
                    // text and enumerated values live in the original text only
                    data.remove(key);
                } else {
                    data.put(key, parsed);
                }
            }
            case FORMULA -> formulas.put(key, formula);
            case CLEAR -> {
                formulas.remove(key);
                if (managedField) {
                    managed.remove(key);
                } else {
                    data.remove(key);
                }
            }
            default -> throw ApiException.invalid("Unknown update mode " + mode);
        }
    }

    /**
     * Applies the formula edits of a single case save.
     *
     * <p>A blank text removes the formula of that field, a non blank one replaces it. Managed
     * columns and the unique key field never take a formula, matching the bulk update rules.
     */
    private void applyFormulaChanges(ProductSchema schema, Map<String, String> formulas,
            Map<String, String> changes) {
        if (changes == null || changes.isEmpty()) {
            return;
        }
        FieldDef uniqueField = schema.uniqueField();
        for (Map.Entry<String, String> entry : changes.entrySet()) {
            String fieldKey = entry.getKey() == null ? "" : entry.getKey().trim();
            FieldDef field = schema.byKey().get(fieldKey);
            if (field == null) {
                throw ApiException.invalid("Field '" + fieldKey + "' does not exist in product "
                        + schema.name());
            }
            String text = entry.getValue() == null ? "" : entry.getValue().trim();
            if (text.isEmpty()) {
                formulas.remove(fieldKey);
                continue;
            }
            if (field.role() == FieldRole.MANAGED) {
                throw ApiException.invalid("Managed column '" + field.header()
                        + "' does not support formulas");
            }
            if (uniqueField != null && fieldKey.equals(uniqueField.key())) {
                throw new ApiException(ErrorCode.CONFLICT,
                        "The key field '" + uniqueField.header() + "' cannot hold a formula");
            }
            formulas.put(fieldKey, requireFormula(text));
        }
    }

    /** Validates formula text entered by the user before it reaches the workbook recalculator. */
    private static String requireFormula(String raw) {
        String text = raw == null ? "" : raw.trim();
        if (text.isEmpty()) {
            throw ApiException.invalid("Enter the formula, for example =D2*E2");
        }
        if (!text.startsWith("=")) {
            throw ApiException.invalid("A formula must start with '='");
        }
        if (text.length() < 2) {
            throw ApiException.invalid("The formula body is empty");
        }
        if (text.length() > BULK_FORMULA_LENGTH) {
            throw ApiException.invalid("The formula exceeds " + BULK_FORMULA_LENGTH + " characters");
        }
        return text;
    }

    /**
     * Resolves the text of the update, either the raw input or the content of a meta set item.
     *
     * <p>A set is only accepted when its kind matches the mode, so value sets cannot fill a formula
     * and vice versa. The item must exist and be enabled; its content wins over its code.
     */
    private String resolveValueText(String tenantId, BulkFieldUpdateRequest request,
            BulkFieldUpdateRequest.Mode mode) {
        if (!request.fromSet()) {
            return mode == BulkFieldUpdateRequest.Mode.FORMULA ? request.formula() : request.value();
        }
        String setId = request.valueSet().trim();
        MetaRepository.MetaSetRow set = metaStore.set(tenantId, setId)
                .orElseThrow(() -> ApiException.notFound("Meta set '" + setId + "' does not exist"));
        String expected = mode == BulkFieldUpdateRequest.Mode.FORMULA ? MetaSetType.FORMULA.name()
                : MetaSetType.VALUE.name();
        if (!expected.equals(set.setType())) {
            throw ApiException.invalid("Meta set '" + set.name() + "' holds "
                    + set.setType().toLowerCase(java.util.Locale.ROOT) + "s, not "
                    + expected.toLowerCase(java.util.Locale.ROOT) + "s");
        }
        String itemId = request.valueItem() == null ? "" : request.valueItem().trim();
        if (itemId.isEmpty()) {
            throw ApiException.invalid("Choose an item of meta set '" + set.name() + "'");
        }
        MetaRepository.MetaItemRow item = metaStore.item(tenantId, setId, itemId)
                .filter(MetaRepository.MetaItemRow::enabled)
                .orElseThrow(() -> ApiException.invalid(
                        "Item is not an enabled item of meta set '" + set.name() + "'"));
        String content = item.content() == null || item.content().isBlank() ? item.label() : item.content();
        return content;
    }

    private CaseSummary toSummary(TestCaseRecord record, ProductSchema schema) {
        return toSummary(record, schema, List.of());
    }

    private CaseSummary toSummary(TestCaseRecord record, ProductSchema schema, List<String> columns) {
        CellTexts texts = codec.texts(record);
        Map<String, String> formulas = codec.tradeFormulas(record.formulaJson());
        List<CaseSummary.PreviewField> preview = new ArrayList<>();
        for (FieldDef field : schema.tradeFields()) {
            if (preview.size() >= PREVIEW_FIELDS) {
                break;
            }
            preview.add(new CaseSummary.PreviewField(field.displayHeader(),
                    nullToEmpty(texts.trade(field.key())),
                    formulas.containsKey(field.key())));
        }
        return new CaseSummary(record.id(), record.batchId(), record.productId(), record.productName(),
                record.origin(),
                record.rowNo(), record.testCaseId(), record.originalRecordId(), record.businessRecordId(),
                record.coreBusinessRecordId(), record.keyValue(), record.formulaCount(), record.version(),
                preview, cells(record, schema, texts, columns));
    }

    /**
     * Values of the requested table columns, in the requested order.
     *
     * <p>Every value is the original text of the cell, so a column shows exactly what the file held.
     * A managed field is read under its {@code managed_json} storage key. Unknown or duplicated tokens
     * are skipped, which also keeps a malformed bookmark harmless.
     */
    private List<CaseSummary.Cell> cells(TestCaseRecord record, ProductSchema schema, CellTexts texts,
            List<String> columns) {
        if (columns == null || columns.isEmpty()) {
            return List.of();
        }
        Map<String, String> managedKeys = ManagedColumnKeys.storageKeys(schema.fields());
        Map<String, String> managedFormulas = codec.managedFormulas(record.formulaJson());
        Map<String, String> tradeFormulas = codec.tradeFormulas(record.formulaJson());
        List<CaseSummary.Cell> cells = new ArrayList<>(columns.size());
        for (String token : columns) {
            if (token == null || token.isBlank() || cells.stream()
                    .anyMatch(cell -> cell.key().equals(token.trim()))) {
                continue;
            }
            String key = token.trim();
            if (SYS_TEST_CASE_ID.equals(key)) {
                cells.add(new CaseSummary.Cell(key, nullToEmpty(record.testCaseId()), false));
                continue;
            }
            String fieldKey = key.startsWith(FIELD_TOKEN) ? key.substring(FIELD_TOKEN.length()) : "";
            FieldDef field = schema.byKey().get(fieldKey);
            if (field == null) {
                continue;
            }
            if (field.role() == FieldRole.MANAGED) {
                String storageKey = managedKeys.getOrDefault(field.key(), field.key());
                cells.add(new CaseSummary.Cell(key, nullToEmpty(texts.managedValue(storageKey)),
                        managedFormulas.containsKey(storageKey)));
            } else {
                cells.add(new CaseSummary.Cell(key, nullToEmpty(texts.trade(field.key())),
                        tradeFormulas.containsKey(field.key())));
            }
        }
        return cells;
    }

    /** Normalizes formula references only when the configured identity policy asks for it. */
    private Map<String, String> hashFormulas(Map<String, String> formulas) {
        return properties.getIds().isNormalizeFormulaRefs() ? Formulas.normalized(formulas) : formulas;
    }

    private String buildSearchText(String keyValue, CellTexts texts, Map<String, String> extras) {
        StringBuilder sb = new StringBuilder();
        append(sb, keyValue);
        texts.data().values().forEach(value -> append(sb, value));
        texts.managed().values().forEach(value -> append(sb, value));
        extras.values().forEach(value -> append(sb, value));
        return sb.toString();
    }

    private static void append(StringBuilder sb, String value) {
        if (value == null || value.isBlank()) {
            return;
        }
        if (sb.length() > 0) {
            sb.append(' ');
        }
        sb.append(value);
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private static Map<String, String> toStringMap(Map<String, Object> source) {
        Map<String, String> result = new LinkedHashMap<>();
        source.forEach((key, value) -> result.put(key, value == null ? "" : String.valueOf(value)));
        return result;
    }

    /** Re-validates stored values, used by export prechecks. */
    public List<ValidationIssue> validate(String tenantId, TestCaseRecord record) {
        ProductSchema schema = products.require(tenantId, record.productId());
        // the original texts carry every field, the normalized copies only a subset
        CellTexts texts = codec.texts(record);
        Map<String, String> raw = new LinkedHashMap<>(texts.managed());
        raw.putAll(texts.data());
        return CaseValidator.validate(schema, raw).issues();
    }

    // ------------------------------------------------------- transient overrides

    /**
     * Resolved form of a transient override, ready to be applied in memory.
     *
     * @param field   target field definition
     * @param mode    how the field is rewritten
     * @param value   parsed value for {@code VALUE}, otherwise {@code null}
     * @param rawText the text to store as the new original text for {@code VALUE}, otherwise {@code null}
     * @param formula formula text for {@code FORMULA}, otherwise {@code null}
     */
    public record ResolvedOverride(FieldDef field, BulkFieldUpdateRequest.Mode mode, Object value,
            String rawText, String formula) {

        public String fieldKey() {
            return field.key();
        }
    }

    /**
     * Validates one transient override against the product schema without touching the database.
     *
     * <p>The value rules are identical to a bulk update: the payload is parsed with the field type,
     * a set item is only accepted when the set kind matches the mode, and required fields cannot be
     * cleared.
     */
    public ResolvedOverride resolveOverride(String tenantId, ProductSchema schema, FieldOverride override) {
        BulkFieldUpdateRequest request = override.toBulkRequest();
        BulkFieldUpdateRequest.Mode mode = request.resolveMode();
        String fieldKey = request.fieldKey() == null ? "" : request.fieldKey().trim();
        if (fieldKey.isEmpty()) {
            throw ApiException.invalid("Choose a field to override");
        }
        if (BULK_READ_ONLY_FIELDS.contains(fieldKey)) {
            throw ApiException.invalid("Field '" + fieldKey + "' is read only and cannot be overridden");
        }
        FieldDef field = schema.byKey().get(fieldKey);
        if (field == null) {
            throw ApiException.invalid("Field '" + fieldKey + "' does not exist in product " + schema.name());
        }
        Object parsed = null;
        String rawText = null;
        String formula = null;
        if (mode == BulkFieldUpdateRequest.Mode.VALUE) {
            String raw = resolveValueText(tenantId, request, BulkFieldUpdateRequest.Mode.VALUE);
            CaseValidator.CaseValidation validation = CaseValidator.validate(schema, Map.of(fieldKey, raw));
            if (!validation.valid()) {
                throw new ApiException(ErrorCode.INVALID_REQUEST,
                        "The value does not fit field '" + field.header() + "'",
                        Map.of("issues", validation.issues()));
            }
            parsed = validation.values().get(fieldKey);
            if (field.required() && parsed == null) {
                throw ApiException.invalid("Required field '" + field.header() + "' cannot be cleared");
            }
            // the text the caller submitted becomes the new original text of the field
            rawText = raw == null || raw.isEmpty() ? null : raw;
        } else if (mode == BulkFieldUpdateRequest.Mode.FORMULA) {
            if (field.role() == FieldRole.MANAGED) {
                throw ApiException.invalid("Managed columns do not support formulas");
            }
            formula = requireFormula(resolveValueText(tenantId, request, BulkFieldUpdateRequest.Mode.FORMULA));
        } else if (request.fromSet()) {
            throw ApiException.invalid("Clearing a field does not use a meta set");
        }
        return new ResolvedOverride(field, mode, parsed, rawText, formula);
    }

    /**
     * Applies a resolved override to the in-memory maps of one case; nothing is persisted.
     *
     * @param rawData    trade field key to original text
     * @param rawManaged managed storage key to original text
     */
    public void applyOverride(ResolvedOverride resolved, ProductSchema schema, Map<String, Object> data,
            Map<String, String> managed, Map<String, String> formulas, Map<String, String> rawData,
            Map<String, String> rawManaged) {
        String key = storageKey(schema, resolved.field());
        bulkApply(resolved.mode(), resolved.field(), data, managed, formulas, key,
                resolved.value(), resolved.formula());
        applyRawText(resolved.mode(), resolved.field(), key, resolved.rawText(), rawData, rawManaged);
    }

    /**
     * Key used by the value maps: managed columns live under their storage key,
     * trade fields under their field key.
     */
    private static String storageKey(ProductSchema schema, FieldDef field) {
        if (field.role() != FieldRole.MANAGED) {
            return field.key();
        }
        return ManagedColumnKeys.storageKeys(schema.fields())
                .getOrDefault(field.key(), field.key());
    }

    /** Text shown for a resolved override in the export record, for instance {@code ƒ =D2*E2}. */
    public String overrideDisplay(ResolvedOverride resolved) {
        return switch (resolved.mode()) {
            case FORMULA -> "\u0192 " + resolved.formula();
            case CLEAR -> "";
            case VALUE -> resolved.value() == null ? "" : FieldCodec.format(resolved.field(), resolved.value());
        };
    }
}
