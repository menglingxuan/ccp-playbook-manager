package ac.core.service.export;

import ac.core.common.ApiException;
import ac.core.common.TimeProvider;
import ac.core.persistence.ExportJobRepository;
import ac.core.persistence.ExportJobRow;
import ac.core.persistence.ImportBatchRepository;
import ac.core.persistence.ImportBatchRow;
import ac.core.persistence.TestCaseRecord;
import ac.core.persistence.TestCaseRepository;
import ac.core.service.cases.CaseJsonCodec;
import ac.core.service.product.ProductCatalog;
import ac.domain.casefile.CellTexts;
import ac.domain.product.FieldDef;
import ac.domain.product.ProductSchema;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;

/**
 * Read-only comparison of one stored export record with another export record or with an imported
 * batch.
 *
 * <p>Both sides are reduced to the same shape: a list of columns keyed by their header (the normalized
 * header plus its occurrence, so a repeated header stays addressable) and one cell text per column and
 * row. An export side is read back from its CSV through
 * {@link ExportService#preview(String, String, int)}; a batch side takes the cells from the stored case
 * texts, the same texts the batch comparison works on. Nothing is persisted.
 *
 * <p>Export rows carry no case identity, so the only alignments are the row number and a column chosen
 * per side; there is no {@code $internal_data_id} alignment here.
 */
@Service
public class ExportCompareService {

    /** Comparison mode. */
    public enum Mode {
        /** Compare the header lists only (presence, and order when requested). */
        FIELDS,
        /** Compare the header lists and every cell. */
        VALUES;

        static Mode of(String raw) {
            if (raw == null || raw.isBlank()) {
                return VALUES;
            }
            try {
                return valueOf(raw.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw ApiException.invalid("Compare mode must be FIELDS or VALUES");
            }
        }
    }

    /** How the data rows of the two records are matched. */
    public enum Align {
        /** Match by the row number. */
        ROW,
        /**
         * Match by a column chosen per side, falling back to the row number when the cell is blank.
         * The two sides may name different columns, so a renamed column still pairs the rows.
         */
        COLUMN;

        static Align of(String raw) {
            if (raw == null || raw.isBlank()) {
                return ROW;
            }
            try {
                return valueOf(raw.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw ApiException.invalid("Align must be ROW or COLUMN");
            }
        }
    }

    /** Rows compared per side; {@link ExportService} caps the preview at the same number. */
    static final int MAX_ROWS = 500;

    /**
     * One requested comparison.
     *
     * @param rightExportId export record compared against the one in the path, exclusive with
     *                      {@code rightBatchId}
     * @param rightBatchId  imported batch compared against the export record in the path
     * @param mode          {@code FIELDS} or {@code VALUES}, {@code null} means {@code VALUES}
     * @param align         {@code ROW} or {@code COLUMN}, {@code null} means {@code ROW}
     * @param compareOrder  true when header and row order differences count as differences
     * @param leftFieldKey  column of the left record used by {@code COLUMN} alignment
     * @param rightFieldKey column of the right side used by {@code COLUMN} alignment
     */
    public record Request(String rightExportId, String rightBatchId, String mode, String align,
            Boolean compareOrder, String leftFieldKey, String rightFieldKey) {
    }

    /**
     * Header of one side.
     *
     * @param kind        {@code EXPORT} or {@code BATCH}
     * @param id          export or batch id
     * @param fileName    stored file name, or the batch name for a batch side
     * @param productName product of the record, {@code null} when unknown
     * @param rowCount    data rows of the side
     * @param createdAt   export or import time, already formatted for display
     */
    public record Side(String kind, String id, String fileName, String productName, int rowCount,
            String createdAt) {
    }

    /**
     * Column the rows of one side were aligned by.
     *
     * @param key    column key, the normalized header plus its occurrence
     * @param header header as written in the file
     */
    public record AlignField(String key, String header) {
    }

    /**
     * One column of the union of both headers.
     *
     * @param fieldKey    column key, stable across both sides
     * @param leftHeader  header on the left, {@code null} when missing
     * @param rightHeader header on the right, {@code null} when missing
     * @param leftIndex   1-based position on the left, 0 when missing
     * @param rightIndex  1-based position on the right, 0 when missing
     * @param status      {@code SAME}, {@code LEFT_ONLY}, {@code RIGHT_ONLY} or {@code MOVED}
     */
    public record FieldDiff(String fieldKey, String leftHeader, String rightHeader, int leftIndex,
            int rightIndex, String status) {
    }

    /**
     * One differing cell of a matched row.
     *
     * @param fieldKey   column key
     * @param header     header shown to the user
     * @param leftValue  text on the left, {@code null} when the column is missing
     * @param rightValue text on the right, {@code null} when the column is missing
     */
    public record ValueDiff(String fieldKey, String header, String leftValue, String rightValue) {
    }

    /**
     * One compared pair of rows.
     *
     * @param key      alignment key of the row
     * @param leftRow  row number on the left, 0 when the row only exists on the right
     * @param rightRow row number on the right, 0 when the row only exists on the left
     * @param status   {@code SAME}, {@code DIFFERENT}, {@code MOVED}, {@code LEFT_ONLY} or {@code RIGHT_ONLY}
     * @param values   differing cells, empty when the row matches
     */
    public record RowDiff(String key, int leftRow, int rightRow, String status, List<ValueDiff> values) {
        public RowDiff {
            values = List.copyOf(values);
        }
    }

    /**
     * Comparison result.
     *
     * @param left            left record header
     * @param right           right record header
     * @param mode            resolved mode
     * @param align           resolved alignment
     * @param leftAlignField  column the left rows were aligned by, {@code null} unless {@code COLUMN}
     * @param rightAlignField column the right rows were aligned by, {@code null} unless {@code COLUMN}
     * @param compareOrder    whether order differences were reported
     * @param fields          union of the columns
     * @param rows            compared rows, empty in {@code FIELDS} mode
     * @param summary         counters shown at the top of the panel
     * @param truncated       true when only the first {@value #MAX_ROWS} rows were compared
     */
    public record Result(Side left, Side right, String mode, String align, AlignField leftAlignField,
            AlignField rightAlignField, boolean compareOrder, List<FieldDiff> fields, List<RowDiff> rows,
            Summary summary, boolean truncated) {
        public Result {
            fields = List.copyOf(fields);
            rows = List.copyOf(rows);
        }
    }

    /**
     * Counters of one comparison.
     *
     * @param fieldsCompared  columns present on both sides
     * @param fieldsDifferent columns that differ (moved or only on one side)
     * @param fieldsLeftOnly  columns only the left record holds
     * @param fieldsRightOnly columns only the right record holds
     * @param rowsCompared    matched rows
     * @param rowsSame        matched rows without differences
     * @param rowsDifferent   matched rows with at least one difference
     * @param rowsLeftOnly    rows only the left record holds
     * @param rowsRightOnly   rows only the right record holds
     * @param orderDifferent  true when the compared sequence of keys differs
     */
    public record Summary(int fieldsCompared, int fieldsDifferent, int fieldsLeftOnly, int fieldsRightOnly,
            int rowsCompared, int rowsSame, int rowsDifferent, int rowsLeftOnly, int rowsRightOnly,
            boolean orderDifferent) {
    }

    /** One side after reading it: header, columns and rows. */
    private record Loaded(Side side, List<Column> columns, List<List<String>> rows, boolean truncated) {
    }

    /**
     * One column of one side.
     *
     * @param key     normalized header plus its occurrence, {@code header#2} for a repeated header
     * @param header  header as shown to the user
     * @param index   0-based position in the row
     * @param source  field key of a batch column, the managed storage key for a managed column,
     *                {@code null} for an export column
     * @param managed true when the column is a managed column of a batch
     */
    private record Column(String key, String header, int index, String source, boolean managed) {
    }

    private final ExportService exports;
    private final ExportJobRepository jobs;
    private final ImportBatchRepository batches;
    private final TestCaseRepository cases;
    private final ProductCatalog products;
    private final CaseJsonCodec codec;
    private final ac.core.common.JsonSupport json;

    public ExportCompareService(ExportService exports, ExportJobRepository jobs,
            ImportBatchRepository batches, TestCaseRepository cases, ProductCatalog products,
            CaseJsonCodec codec, ac.core.common.JsonSupport json) {
        this.exports = exports;
        this.jobs = jobs;
        this.batches = batches;
        this.cases = cases;
        this.products = products;
        this.codec = codec;
        this.json = json;
    }

    /** Compares an export record with another record or a batch; nothing is stored. */
    public Result compare(String tenantId, String leftExportId, Request request) {
        if (request == null) {
            throw ApiException.invalid("Choose the side to compare against");
        }
        boolean byExport = request.rightExportId() != null && !request.rightExportId().isBlank();
        boolean byBatch = request.rightBatchId() != null && !request.rightBatchId().isBlank();
        if (byExport == byBatch) {
            throw ApiException.invalid("Choose one export record or one batch to compare against");
        }
        if (byExport && leftExportId.equals(request.rightExportId())) {
            throw ApiException.invalid("Choose two different export records");
        }
        Mode mode = Mode.of(request.mode());
        Align align = Align.of(request.align());
        boolean compareOrder = Boolean.TRUE.equals(request.compareOrder());

        Loaded left = loadExport(tenantId, leftExportId);
        Loaded right = byBatch
                ? loadBatch(tenantId, request.rightBatchId())
                : loadExport(tenantId, request.rightExportId());
        Column leftAlign = align == Align.COLUMN ? requireColumn(left, request.leftFieldKey(), "left") : null;
        Column rightAlign = align == Align.COLUMN ? requireColumn(right, request.rightFieldKey(), "right") : null;

        List<FieldDiff> fields = fields(left.columns(), right.columns(), compareOrder);
        List<RowDiff> rows = mode == Mode.FIELDS
                ? List.of()
                : rows(left, right, align, leftAlign, rightAlign, compareOrder);
        return new Result(left.side(), right.side(), mode.name(), align.name(),
                alignField(leftAlign), alignField(rightAlign), compareOrder, fields, rows,
                summary(fields, rows, compareOrder), left.truncated() || right.truncated());
    }

    /** Reads one export record: its job header, its columns keyed by header and occurrence, its rows. */
    private Loaded loadExport(String tenantId, String exportId) {
        ExportJobRow job = jobs.find(tenantId, exportId)
                .orElseThrow(() -> ApiException.notFound("Export record " + exportId + " does not exist"));
        ExportService.ExportPreview preview = exports.preview(tenantId, exportId, MAX_ROWS);
        List<Column> columns = csvColumns(preview.headers());
        Side side = new Side("EXPORT", job.id(), job.fileName(),
                blankToNull(job.productName()), job.rowCount(), display(job.createdAt()));
        return new Loaded(side, columns, preview.rows(), preview.truncated());
    }

    /**
     * Reads one imported batch: its columns come from the product definition plus the managed columns
     * the file carried, the cells are the same original texts the batch comparison uses.
     */
    private Loaded loadBatch(String tenantId, String batchId) {
        ImportBatchRow batch = batches.find(tenantId, batchId)
                .orElseThrow(() -> ApiException.notFound("Batch " + batchId + " does not exist"));
        ProductSchema schema = products.require(tenantId, batch.productId());
        List<TestCaseRecord> records = cases.listForExport(tenantId, batchId);
        boolean truncated = records.size() > MAX_ROWS;
        if (truncated) {
            records = records.subList(0, MAX_ROWS);
        }
        List<Column> columns = new ArrayList<>();
        Map<String, Integer> seen = new LinkedHashMap<>();
        for (FieldDef field : schema.fields()) {
            columns.add(new Column(nextKey(seen, field.header()), header(field), columns.size(),
                    field.key(), false));
        }
        // the managed columns live in managed_json under their storage key, such as _TestCaseId
        Set<String> managedKeys = new LinkedHashSet<>();
        for (TestCaseRecord record : records) {
            managedKeys.addAll(json.toMapOrEmpty(record.managedJson()).keySet());
        }
        for (String storageKey : managedKeys) {
            columns.add(new Column(nextKey(seen, storageKey), storageKey, columns.size(), storageKey, true));
        }
        List<List<String>> rows = new ArrayList<>(records.size());
        for (TestCaseRecord record : records) {
            CellTexts texts = codec.texts(record);
            List<String> cells = new ArrayList<>(columns.size());
            for (Column column : columns) {
                cells.add(column.managed() ? texts.managedValue(column.source()) : texts.trade(column.source()));
            }
            rows.add(cells);
        }
        Side side = new Side("BATCH", batch.id(), batch.name(), blankToNull(schema.name()),
                records.size(), display(batch.createdAt()));
        return new Loaded(side, columns, rows, truncated);
    }

    private static String header(FieldDef field) {
        return field.header() == null ? "" : field.header();
    }

    /** Column key of one header: the normalized text plus the occurrence of that text. */
    private static String nextKey(Map<String, Integer> seen, String header) {
        String normalized = header == null ? "" : header.trim().toLowerCase(Locale.ROOT);
        return normalized + "#" + seen.merge(normalized, 1, Integer::sum);
    }

    private static List<Column> csvColumns(List<String> headers) {
        List<Column> columns = new ArrayList<>(headers.size());
        Map<String, Integer> seen = new LinkedHashMap<>();
        for (int index = 0; index < headers.size(); index++) {
            String header = headers.get(index) == null ? "" : headers.get(index);
            columns.add(new Column(nextKey(seen, header), header, index, null, false));
        }
        return columns;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static String display(java.time.LocalDateTime value) {
        return value == null ? null : TimeProvider.display(value);
    }

    /** Column of one side used by {@code COLUMN} alignment; it must exist in that file. */
    private static Column requireColumn(Loaded side, String fieldKey, String label) {
        if (fieldKey == null || fieldKey.isBlank()) {
            throw ApiException.invalid("Choose the " + label + " column to align the rows by");
        }
        return side.columns().stream()
                .filter(column -> column.key().equals(fieldKey.trim()))
                .findFirst()
                .orElseThrow(() -> ApiException.invalid(
                        "Column '" + fieldKey.trim() + "' does not exist in " + side.side().fileName()));
    }

    private static AlignField alignField(Column column) {
        return column == null ? null : new AlignField(column.key(), column.header());
    }

    /** Union of both header lists: left order first, right-only columns appended. */
    private static List<FieldDiff> fields(List<Column> left, List<Column> right, boolean compareOrder) {
        Map<String, Column> leftByKey = index(left);
        Map<String, Column> rightByKey = index(right);
        Set<String> keys = new LinkedHashSet<>();
        left.forEach(column -> keys.add(column.key()));
        right.forEach(column -> keys.add(column.key()));
        List<FieldDiff> diffs = new ArrayList<>(keys.size());
        for (String key : keys) {
            Column leftColumn = leftByKey.get(key);
            Column rightColumn = rightByKey.get(key);
            int leftIndex = leftColumn == null ? 0 : leftColumn.index() + 1;
            int rightIndex = rightColumn == null ? 0 : rightColumn.index() + 1;
            String status;
            if (leftColumn == null) {
                status = "RIGHT_ONLY";
            } else if (rightColumn == null) {
                status = "LEFT_ONLY";
            } else if (compareOrder && leftIndex != rightIndex) {
                status = "MOVED";
            } else {
                status = "SAME";
            }
            diffs.add(new FieldDiff(key,
                    leftColumn == null ? null : leftColumn.header(),
                    rightColumn == null ? null : rightColumn.header(),
                    leftIndex, rightIndex, status));
        }
        return diffs;
    }

    private static Map<String, Column> index(List<Column> columns) {
        Map<String, Column> byKey = new LinkedHashMap<>();
        columns.forEach(column -> byKey.put(column.key(), column));
        return byKey;
    }

    private List<RowDiff> rows(Loaded left, Loaded right, Align align, Column leftAlign, Column rightAlign,
            boolean compareOrder) {
        // one key per row, computed once: the alignment column is a cell of that row
        List<String> leftKeys = alignKeys(left, align, leftAlign);
        List<String> rightKeys = alignKeys(right, align, rightAlign);
        Map<String, Integer> rightByKey = new LinkedHashMap<>();
        for (int index = 0; index < rightKeys.size(); index++) {
            rightByKey.putIfAbsent(rightKeys.get(index), index);
        }

        Map<String, Column> leftByKey = index(left.columns());
        Map<String, Column> rightByKeyColumns = index(right.columns());
        Set<String> keys = new LinkedHashSet<>();
        left.columns().forEach(column -> keys.add(column.key()));
        right.columns().forEach(column -> keys.add(column.key()));

        List<RowDiff> diffs = new ArrayList<>();
        Set<String> matched = new LinkedHashSet<>();
        Set<String> listed = new LinkedHashSet<>();
        for (int index = 0; index < leftKeys.size(); index++) {
            String key = leftKeys.get(index);
            Integer rightIndex = rightByKey.get(key);
            if (rightIndex == null) {
                diffs.add(new RowDiff(key, index + 1, 0, "LEFT_ONLY", List.of()));
                continue;
            }
            matched.add(key);
            listed.add(key);
            List<ValueDiff> values = values(left.rows().get(index), right.rows().get(rightIndex),
                    keys, leftByKey, rightByKeyColumns);
            String status;
            if (!values.isEmpty()) {
                status = "DIFFERENT";
            } else if (compareOrder && rightIndex != index) {
                status = "MOVED";
            } else {
                status = "SAME";
            }
            diffs.add(new RowDiff(key, index + 1, rightIndex + 1, status, values));
        }
        for (int index = 0; index < rightKeys.size(); index++) {
            String key = rightKeys.get(index);
            if (!matched.contains(key) && listed.add(key)) {
                diffs.add(new RowDiff(key, 0, index + 1, "RIGHT_ONLY", List.of()));
            }
        }
        return diffs;
    }

    /** Alignment key of every row, {@code #rowNo} when the chosen cell is blank. */
    private static List<String> alignKeys(Loaded side, Align align, Column column) {
        List<String> keys = new ArrayList<>(side.rows().size());
        for (int index = 0; index < side.rows().size(); index++) {
            String key = align == Align.ROW || column == null ? null : cell(side.rows().get(index), column.index());
            keys.add(key == null || key.isBlank() ? "#" + (index + 1) : key.trim());
        }
        return keys;
    }

    /** Header-wise diff of one pair of rows; cells are compared as the exact stored text. */
    private static List<ValueDiff> values(List<String> leftRow, List<String> rightRow, Set<String> keys,
            Map<String, Column> leftColumns, Map<String, Column> rightColumns) {
        List<ValueDiff> diffs = new ArrayList<>();
        for (String key : keys) {
            Column leftColumn = leftColumns.get(key);
            Column rightColumn = rightColumns.get(key);
            if (leftColumn == null && rightColumn == null) {
                continue;
            }
            String leftValue = leftColumn == null ? null : cell(leftRow, leftColumn.index());
            String rightValue = rightColumn == null ? null : cell(rightRow, rightColumn.index());
            if (leftValue != null && leftValue.equals(rightValue)) {
                continue;
            }
            Column shown = leftColumn != null ? leftColumn : rightColumn;
            diffs.add(new ValueDiff(key, shown.header(), leftValue, rightValue));
        }
        return diffs;
    }

    private static String cell(List<String> row, int index) {
        return row == null || index < 0 || index >= row.size() ? null : row.get(index);
    }

    private static Summary summary(List<FieldDiff> fields, List<RowDiff> rows, boolean compareOrder) {
        int fieldsCompared = 0;
        int fieldsDifferent = 0;
        int fieldsLeftOnly = 0;
        int fieldsRightOnly = 0;
        for (FieldDiff field : fields) {
            switch (field.status()) {
                case "LEFT_ONLY" -> fieldsLeftOnly++;
                case "RIGHT_ONLY" -> fieldsRightOnly++;
                default -> fieldsCompared++;
            }
            if (!"SAME".equals(field.status())) {
                fieldsDifferent++;
            }
        }
        int rowsCompared = 0;
        int rowsSame = 0;
        int rowsDifferent = 0;
        int rowsLeftOnly = 0;
        int rowsRightOnly = 0;
        boolean orderDifferent = false;
        for (RowDiff row : rows) {
            switch (row.status()) {
                case "LEFT_ONLY" -> rowsLeftOnly++;
                case "RIGHT_ONLY" -> rowsRightOnly++;
                default -> rowsCompared++;
            }
            if ("SAME".equals(row.status())) {
                rowsSame++;
            } else if (!"LEFT_ONLY".equals(row.status()) && !"RIGHT_ONLY".equals(row.status())) {
                rowsDifferent++;
            }
            if ("MOVED".equals(row.status())) {
                orderDifferent = true;
            }
        }
        return new Summary(fieldsCompared, fieldsDifferent, fieldsLeftOnly, fieldsRightOnly, rowsCompared,
                rowsSame, rowsDifferent, rowsLeftOnly, rowsRightOnly, compareOrder && orderDifferent);
    }
}
