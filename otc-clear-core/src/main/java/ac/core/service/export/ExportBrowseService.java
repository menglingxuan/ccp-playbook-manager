package ac.core.service.export;

import ac.core.common.ApiException;
import ac.core.common.JsonSupport;
import ac.core.persistence.ExportJobRow;
import ac.core.service.cases.CaseQuery;
import ac.core.service.product.ProductCatalog;
import ac.domain.product.FieldDef;
import ac.domain.product.ProductSchema;
import ac.domain.table.CsvParseOptions;
import ac.domain.table.CsvTableReader;
import ac.domain.table.RawRow;
import ac.domain.table.TableLimits;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;

/**
 * Row browsing of a stored export record.
 *
 * <p>A record is a CSV file on disk, so the expression language of the batch console
 * ({@link CaseQuery}) is answered here by walking the file once instead of by a query: the conditions
 * are evaluated against the cells as they stream by, only the requested window is kept, and the number
 * of matches is counted on the way. A window without an expression stops as soon as the page is filled,
 * so page {@code n} of a large file costs one walk up to that page and nothing more.
 *
 * <p>Column names come from the header row of the file; the product of the record supplies the field
 * key, the display form and the aliases, so the expression can name a column the way the field editor
 * shows it. The delimiter and the record separator are the ones the file was written with, so a
 * {@code ;} separated or {@code CRLF} terminated file browses like any other.
 *
 * <p>A bare (unscoped) word searches the product key only, and nothing at all when the file has no key
 * column, so a stray word never matches a value by accident; the scopes ({@code id:}, {@code key:},
 * {@code value:}, {@code field:}) reach everything else.
 */
@Service
public class ExportBrowseService {

    /** Default number of rows of one window. */
    public static final int DEFAULT_WINDOW = 50;
    /** Upper bound of a window, so one request never materializes a whole large file. */
    public static final int MAX_WINDOW = 200;
    /** Name prefix of the columns of a file exported without a header row. */
    private static final String ANONYMOUS_COLUMN = "$col";
    /** Managed column carrying the case id of the exported row. */
    private static final String CASE_ID_COLUMN = "$internal_data_id";

    private final ExportService exports;
    private final ProductCatalog products;
    private final JsonSupport json;

    public ExportBrowseService(ExportService exports, ProductCatalog products, JsonSupport json) {
        this.exports = exports;
        this.products = products;
        this.json = json;
    }

    /**
     * Which rows of a record the console lists.
     *
     * <p>The recalculation is optional and may fail on single cells, so the row list can be narrowed
     * to the rows that carry a formula at all or to the rows where a formula failed; a record without
     * a recalculation answers no rows for both, which is what the console shows.
     */
    public enum RowFilter {

        /** Every data row of the file. */
        ALL,
        /** Rows with at least one recalculated formula. */
        FORMULA,
        /** Rows with at least one formula that failed to recalculate. */
        ERROR;

        /**
         * Filter named by the request.
         *
         * @param text {@code all}, {@code formula} or {@code error}, blank for {@link #ALL}
         * @return the filter, {@link #ALL} for an unknown name
         */
        public static RowFilter parse(String text) {
            if (text == null || text.isBlank()) {
                return ALL;
            }
            return switch (text.trim().toLowerCase(Locale.ROOT)) {
                case "formula" -> FORMULA;
                case "error" -> ERROR;
                default -> ALL;
            };
        }
    }

    /** One data row of a stored export, addressed by its one based position in the file. */
    public record BrowseRow(int rowNo, List<String> cells, Map<String, String> formulas) {

        public BrowseRow {
            cells = List.copyOf(cells);
            formulas = Map.copyOf(formulas);
        }

        public BrowseRow(int rowNo, List<String> cells) {
            this(rowNo, cells, Map.of());
        }
    }

    /**
     * One window of the rows of a stored export.
     *
     * @param headers column names, synthesized when the file carries no header row
     * @param rows    rows of the window, {@code rowNo} being the position in the whole file
     * @param from    zero based index of the first row of the window among the matches
     * @param size    requested window size, after the cap
     * @param total   data rows of the whole file
     * @param matched rows matching the expression, equal to {@code total} for an empty expression
     */
    public record Browse(String exportId, String fileName, List<String> headers, List<BrowseRow> rows,
            int from, int size, long total, long matched) {

        public Browse {
            headers = List.copyOf(headers);
            rows = List.copyOf(rows);
        }
    }

    /**
     * One window of the rows of an export record, filtered by an expression and a row filter.
     *
     * @param tenantId  bound tenant
     * @param exportId  record to browse
     * @param queryText expression of the search box, blank for every row
     * @param from      zero based index of the first row to return among the matches
     * @param size      rows per window, capped at {@value #MAX_WINDOW}
     * @param sort      {@code row} (default, file order), {@code key_asc} or {@code key_desc}
     * @param filter    {@code all} (default), {@code formula} or {@code error}, see {@link RowFilter}
     * @return window plus the counters the pager needs
     */
    public Browse browse(String tenantId, String exportId, String queryText, Integer from, Integer size,
            String sort, String filter) {
        ExportJobRow job = exports.requireJob(tenantId, exportId);
        Path path = exports.requireFile(tenantId, exportId);
        int offset = Math.max(0, from == null ? 0 : from);
        int window = Math.max(1, Math.min(size == null ? DEFAULT_WINDOW : size, MAX_WINDOW));
        CsvParseOptions options = parseOptions(job);
        CaseQuery query = CaseQuery.parse(queryText);
        // the header row is one only when the file was written with one; an old record does not say,
        // so the recorded row count decides
        boolean withHeader = includeHeader(job, path, options);
        Names names = new Names(schema(tenantId, job));
        Set<Integer> kept = filterRows(tenantId, job, RowFilter.parse(filter));
        boolean keySort = "key_asc".equalsIgnoreCase(sort) || "key_desc".equalsIgnoreCase(sort);
        if (keySort) {
            return sortedBrowse(tenantId, exportId, job, path, options, withHeader, query, names, kept,
                    offset, window, !"key_desc".equalsIgnoreCase(sort));
        }
        Walk state = new Walk(window, offset, query.isEmpty() && kept == null);

        CsvTableReader.walk(path, options, TableLimits.DEFAULT, (rowNumber, row) -> {
            if (withHeader && rowNumber == 1) {
                names.readHeader(List.of(row.texts()));
                rejectUnknownFields(query, names);
                return true;
            }
            state.dataRows++;
            if (kept != null && !kept.contains((int) state.dataRows)) {
                return true;
            }
            List<String> cells = cellsOf(row, names);
            if (!query.isEmpty() && !query.matches(rowOf(cells, names))) {
                return true;
            }
            state.matched++;
            if (state.matched > offset && state.rows.size() < window) {
                state.rows.add(new BrowseRow((int) state.dataRows, cells));
            }
            // without an expression only the page is needed, so the rest of the file stays unread
            return !state.plain || state.matched < (long) offset + window;
        });
        if (!withHeader) {
            rejectUnknownFields(query, names);
        }
        List<String> columns = names.columns();
        List<BrowseRow> rows = attachFormulas(tenantId, job, state.complete(columns));
        return new Browse(exportId, job.fileName(), columns, rows, offset, window,
                job.rowCount(), state.plain ? job.rowCount() : state.matched);
    }

    /**
     * Window of the rows ordered by the product key.
     *
     * <p>A delimited file has no index and no order to page through, so the keys of the matching rows
     * are collected in one walk (they are small), the window is picked after sorting them, and only the
     * rows of that window are read again in a second walk. Memory stays proportional to the number of
     * matches times the key length, never to the size of the file.
     */
    private Browse sortedBrowse(String tenantId, String exportId, ExportJobRow job, Path path,
            CsvParseOptions options, boolean withHeader, CaseQuery query, Names names, Set<Integer> kept,
            int offset, int window, boolean ascending) {
        List<int[]> order = new ArrayList<>(); // {rowNo, index into keys}
        List<String> keys = new ArrayList<>();
        CsvTableReader.walk(path, options, TableLimits.DEFAULT, (rowNumber, row) -> {
            if (withHeader && rowNumber == 1) {
                names.readHeader(List.of(row.texts()));
                rejectUnknownFields(query, names);
            } else {
                int dataRow = rowNumber - (withHeader ? 1 : 0);
                List<String> cells = cellsOf(row, names);
                if ((kept == null || kept.contains(dataRow))
                        && (query.isEmpty() || query.matches(rowOf(cells, names)))) {
                    order.add(new int[]{dataRow});
                    keys.add(keyOf(cells, names));
                }
            }
            return true;
        });
        if (!withHeader) {
            rejectUnknownFields(query, names);
        }
        java.util.Comparator<Integer> comparator = (left, right) -> {
            int byKey = String.CASE_INSENSITIVE_ORDER.compare(keys.get(left), keys.get(right));
            if (byKey == 0) {
                byKey = Integer.compare(order.get(left)[0], order.get(right)[0]);
            }
            return ascending ? byKey : -byKey;
        };
        List<Integer> indexes = new ArrayList<>();
        for (int index = 0; index < order.size(); index++) {
            indexes.add(index);
        }
        indexes.sort(comparator);
        int start = Math.min(offset, indexes.size());
        int end = Math.min(start + window, indexes.size());
        Map<Integer, Integer> wanted = new LinkedHashMap<>();
        for (int position = start; position < end; position++) {
            wanted.put(order.get(indexes.get(position))[0], position - start);
        }
        List<BrowseRow> rows = new ArrayList<>(java.util.Collections.nCopies(wanted.size(),
                (BrowseRow) null));
        if (!wanted.isEmpty()) {
            CsvTableReader.walk(path, options, TableLimits.DEFAULT, (rowNumber, row) -> {
                if (withHeader && rowNumber == 1) {
                    return true;
                }
                Integer position = wanted.get(rowNumber - (withHeader ? 1 : 0));
                if (position != null) {
                    rows.set(position, new BrowseRow(rowNumber - (withHeader ? 1 : 0), cellsOf(row, names)));
                }
                return rows.stream().anyMatch(java.util.Objects::isNull);
            });
        }
        return new Browse(exportId, job.fileName(), names.columns(),
                attachFormulas(tenantId, job, rows.stream().filter(java.util.Objects::nonNull).toList()),
                offset, window, job.rowCount(), indexes.size());
    }

    /**
     * Adds the formulas of the recalculation to the rows of a window.
     *
     * <p>The CSV holds the computed values only, so the formulas travel in the side file the export
     * wrote; a record without one (no recalculation, an export from before the file existed) simply
     * answers no formulas and the console shows none.
     *
     * @param tenantId bound tenant
     * @param job      record being browsed
     * @param rows     rows of the window
     * @return the same rows, carrying the formula of every column that had one
     */
    private List<BrowseRow> attachFormulas(String tenantId, ExportJobRow job, List<BrowseRow> rows) {
        if (rows.isEmpty()) {
            return rows;
        }
        Map<Integer, Map<String, String>> formulas = formulasOf(tenantId, job,
                rows.stream().map(BrowseRow::rowNo).collect(java.util.stream.Collectors.toSet()));
        if (formulas.isEmpty()) {
            return rows;
        }
        List<BrowseRow> annotated = new ArrayList<>(rows.size());
        for (BrowseRow row : rows) {
            annotated.add(new BrowseRow(row.rowNo(), row.cells(),
                    formulas.getOrDefault(row.rowNo(), Map.of())));
        }
        return annotated;
    }

    /**
     * Formulas of the requested rows, keyed by row number and then by lower case column header.
     *
     * <p>The side file has one tab separated line per formula cell and is ordered by row, so only the
     * lines of the window are kept; a file that cannot be read costs the column, never the browse.
     */
    private Map<Integer, Map<String, String>> formulasOf(String tenantId, ExportJobRow job,
            java.util.Set<Integer> wanted) {
        Path file = exports.recalcFormulasFile(tenantId, job);
        if (file == null || wanted.isEmpty()) {
            return Map.of();
        }
        Map<Integer, Map<String, String>> formulas = new LinkedHashMap<>();
        try (java.util.stream.Stream<String> lines = java.nio.file.Files.lines(file,
                java.nio.charset.StandardCharsets.UTF_8)) {
            for (String line : (Iterable<String>) lines::iterator) {
                int first = line.indexOf('\t');
                int second = first < 0 ? -1 : line.indexOf('\t', first + 1);
                if (first <= 0 || second < 0) {
                    continue;
                }
                int rowNo;
                try {
                    rowNo = Integer.parseInt(line.substring(0, first).trim());
                } catch (NumberFormatException e) {
                    continue;
                }
                if (!wanted.contains(rowNo)) {
                    continue;
                }
                String header = line.substring(first + 1, second).trim().toLowerCase(Locale.ROOT);
                String formula = line.substring(second + 1).trim();
                if (!header.isEmpty() && !formula.isEmpty()) {
                    formulas.computeIfAbsent(rowNo, key -> new LinkedHashMap<>()).put(header, formula);
                }
            }
        } catch (java.io.IOException | RuntimeException e) {
            return Map.of();
        }
        return formulas;
    }

    /**
     * Rows a filter keeps, as one based data row numbers.
     *
     * @param tenantId bound tenant
     * @param job      record being browsed
     * @param filter   filter of the row list
     * @return the rows to keep, {@code null} when every row passes
     */
    private Set<Integer> filterRows(String tenantId, ExportJobRow job, RowFilter filter) {
        return switch (filter) {
            case ALL -> null;
            case FORMULA -> formulaRows(tenantId, job);
            case ERROR -> errorRows(job);
        };
    }

    /**
     * Data rows carrying at least one recalculated formula.
     *
     * <p>The side file lists one line per formula cell, so the first column of every line is the row;
     * a record without the file (no recalculation) keeps no row.
     */
    private Set<Integer> formulaRows(String tenantId, ExportJobRow job) {
        Path file = exports.recalcFormulasFile(tenantId, job);
        if (file == null) {
            return Set.of();
        }
        Set<Integer> rows = new java.util.HashSet<>();
        try (java.util.stream.Stream<String> lines = java.nio.file.Files.lines(file,
                java.nio.charset.StandardCharsets.UTF_8)) {
            for (String line : (Iterable<String>) lines::iterator) {
                int tab = line.indexOf('\t');
                if (tab <= 0) {
                    continue;
                }
                try {
                    rows.add(Integer.parseInt(line.substring(0, tab).trim()));
                } catch (NumberFormatException e) {
                    // a damaged line costs that row, never the filter
                }
            }
        } catch (java.io.IOException | RuntimeException e) {
            return Set.of();
        }
        return rows;
    }

    /**
     * Data rows with at least one formula that failed to recalculate.
     *
     * <p>The failures are stored with the record, each with the CSV row it was written to; a failure
     * of a case the export no longer contains carries no row and is ignored.
     */
    private Set<Integer> errorRows(ExportJobRow job) {
        Object stored = json.toMapOrEmpty(job.optionsJson()).get("formulaErrors");
        if (!(stored instanceof Collection<?> failures)) {
            return Set.of();
        }
        Set<Integer> rows = new java.util.HashSet<>();
        for (Object failure : failures) {
            if (failure instanceof Map<?, ?> map) {
                Object row = map.get("exportRow");
                if (row instanceof Number number && number.intValue() > 0) {
                    rows.add(number.intValue());
                } else if (row instanceof String text && !text.isBlank()) {
                    try {
                        rows.add(Integer.parseInt(text.trim()));
                    } catch (NumberFormatException e) {
                        // a malformed row number is no row
                    }
                }
            }
        }
        return rows;
    }

    /** Cells of one record, widened to the column count of the file. */
    private static List<String> cellsOf(RawRow row, Names names) {
        List<String> cells = new ArrayList<>(row.texts().length);
        for (String text : row.texts()) {
            cells.add(text == null ? "" : text);
        }
        names.widen(cells.size());
        while (cells.size() < names.width()) {
            cells.add("");
        }
        return cells;
    }

    /** Sort key of one row: the product key column, or the first cell when the file has none. */
    private static String keyOf(List<String> cells, Names names) {
        int column = names.keyColumnIndex();
        if (column < 0 || column >= cells.size()) {
            column = 0;
        }
        String text = cells.isEmpty() ? "" : String.valueOf(cells.get(column));
        return text == null ? "" : text.trim();
    }

    /** Mutable state of one walk over the file. */
    private static final class Walk {

        private final int window;
        private final int offset;
        /** True when no expression filters the rows, which allows stopping at the end of the page. */
        private final boolean plain;
        private final List<BrowseRow> rows = new ArrayList<>();
        private long dataRows;
        private long matched;

        Walk(int window, int offset, boolean plain) {
            this.window = window;
            this.offset = offset;
            this.plain = plain;
        }

        /** Rows of the window, padded to the column count of the file. */
        private List<BrowseRow> complete(List<String> columns) {
            List<BrowseRow> padded = new ArrayList<>(rows.size());
            for (BrowseRow row : rows) {
                List<String> cells = new ArrayList<>(row.cells());
                while (cells.size() < columns.size()) {
                    cells.add("");
                }
                padded.add(new BrowseRow(row.rowNo(), cells));
            }
            return padded;
        }

    }

    /** One record seen through the expression language of the case list. */
    private static CaseQuery.Row rowOf(List<String> cells, Names names) {
        String idColumn = names.idColumn();
        String keyColumn = names.keyColumn();
        List<String> columns = names.columns();
        return new CaseQuery.Row() {

            @Override
            public String testCaseId() {
                return value(idColumn);
            }

            @Override
            public String keyValue() {
                return value(keyColumn);
            }

            @Override
            public String value(String fieldKey) {
                if (fieldKey == null) {
                    return null;
                }
                int column = columns.indexOf(fieldKey);
                return column >= 0 && column < cells.size() ? cells.get(column) : null;
            }

            @Override
            public String normalized(String fieldKey) {
                return null;
            }

            @Override
            public String formula(String fieldKey) {
                return null;
            }

            @Override
            public Collection<String> fieldKeys() {
                return columns;
            }

            @Override
            public Collection<String> formulas() {
                return List.of();
            }

            @Override
            public Collection<String> plainTexts() {
                // a bare word searches the key only, never every cell of the row
                return List.of();
            }

            @Override
            public boolean plainMatchesId() {
                return false;
            }

            @Override
            public String resolveField(String name) {
                return names.lookup(name);
            }
        };
    }

    /**
     * Column names of one file and the names the expression may use for them.
     *
     * <p>A column is identified by its header text; the product adds the field key, the display form
     * and the aliases of the field that carries that header, so
     * {@code [Notional]:decimal:>1000} and {@code f(notional):decimal:>1000} name the same column.
     */
    private static final class Names {

        private final ProductSchema schema;
        private final Map<String, String> aliases = new LinkedHashMap<>();
        private List<String> columns = List.of();

        Names(ProductSchema schema) {
            this.schema = schema;
        }

        /** Registers the column names read from the header row of the file. */
        void readHeader(List<String> headers) {
            columns = List.copyOf(headers);
            for (String header : columns) {
                register(header, header);
            }
            if (schema == null) {
                return;
            }
            for (FieldDef field : schema.fields()) {
                String column = columnOf(field.header());
                if (column == null) {
                    continue;
                }
                register(field.key(), column);
                register(field.header(), column);
                register(field.displayHeader(), column);
                field.aliases().forEach(alias -> register(alias, column));
            }
        }

        /** Grows the synthesized column names of a headerless file to the given width. */
        void widen(int width) {
            if (width <= columns.size()) {
                return;
            }
            List<String> grown = new ArrayList<>(columns);
            for (int index = columns.size(); index < width; index++) {
                String name = ANONYMOUS_COLUMN + (index + 1);
                grown.add(name);
                register(name, name);
            }
            columns = List.copyOf(grown);
        }

        private void register(String name, String column) {
            if (name != null && !name.isBlank()) {
                aliases.putIfAbsent(name.trim().toLowerCase(Locale.ROOT), column);
            }
        }

        /** Header of the column carrying a field, {@code null} when the field was not exported. */
        private String columnOf(String header) {
            if (header == null) {
                return null;
            }
            for (String column : columns) {
                if (column.trim().equalsIgnoreCase(header.trim())) {
                    return column;
                }
            }
            return null;
        }

        String lookup(String name) {
            return name == null ? null : aliases.get(name.trim().toLowerCase(Locale.ROOT));
        }

        List<String> columns() {
            return columns;
        }

        int width() {
            return columns.size();
        }

        /** Column of the product key, taken from the field the product marked as unique. */
        String keyColumn() {
            if (schema == null || schema.uniqueField() == null) {
                return null;
            }
            return columnOf(schema.uniqueField().header());
        }

        /** Column holding the case id, {@code null} when the export did not write it. */
        String idColumn() {
            return columnOf(CASE_ID_COLUMN);
        }

        /** Position of the product key column, {@code -1} when the file has none. */
        int keyColumnIndex() {
            String key = keyColumn();
            return key == null ? -1 : columns.indexOf(key);
        }
    }

    /** Rejects a field name the file does not have, so a typo answers an error instead of no rows. */
    private static void rejectUnknownFields(CaseQuery query, Names names) {
        List<String> unknown = query.fieldNames().stream()
                .filter(name -> names.lookup(name) == null)
                .toList();
        if (!unknown.isEmpty()) {
            throw ApiException.invalid("Unknown column in the search: " + String.join(", ", unknown));
        }
    }

    /** Product of the record; a record whose product is gone browses without the field aliases. */
    private ProductSchema schema(String tenantId, ExportJobRow job) {
        if (job.productId() == null || job.productId().isBlank()) {
            return null;
        }
        try {
            return products.require(tenantId, job.productId());
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Delimiter and record separator the file was written with. */
    private CsvParseOptions parseOptions(ExportJobRow job) {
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
     * True when the file starts with a header row.
     *
     * <p>New records say so in their options; a record written before that field was stored is measured
     * against its recorded row count, which is one less than the record count of the file.
     */
    private boolean includeHeader(ExportJobRow job, Path path, CsvParseOptions options) {
        Object stored = json.toMapOrEmpty(job.optionsJson()).get("includeHeader");
        if (stored instanceof Boolean value) {
            return value;
        }
        try {
            return CsvTableReader.bounds(path, TableLimits.DEFAULT, options)[0] > job.rowCount();
        } catch (RuntimeException e) {
            return true;
        }
    }
}
