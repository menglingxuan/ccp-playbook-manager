package ac.domain.layout;

import ac.domain.product.ColumnNames;
import ac.domain.product.FieldDef;
import ac.domain.product.ProductSchema;
import ac.domain.table.RawTable;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Classifies every column of a sheet against the product definition.
 *
 * <p>Only the definition decides what a column is: a column is a trade column or a managed column
 * when it matches a declared field, everything else is unmapped. Column names must be equal after
 * trimming and ignoring case; aliases never match.
 *
 * <ul>
 *   <li><b>Strict products</b> compare the definition region position by position. The region starts
 *       at the trade start column and spans one column per declared field, business and managed
 *       fields in their declared order. Columns beyond the region are unmapped.</li>
 *   <li><b>Non strict products</b> match business fields by name from the trade start column on, and
 *       managed fields by name anywhere in the row. Columns matching neither are unmapped.</li>
 * </ul>
 *
 * <p>A column whose header is empty is a blank column. When blank columns are ignored they map to
 * nothing and stay out of the import ({@link ColumnKind#IGNORED}); when they are read, strict
 * products match them by position ? the name of the column cannot matter there ? while non strict
 * products match by name and leave them unmapped, because a nameless column matches no name.
 */
public final class ColumnLayoutResolver {

    private ColumnLayoutResolver() {
    }

    public static SheetLayout resolve(ProductSchema schema, RawTable table, int headerRow,
            int tradeStartColumn) {
        return resolve(schema, table, headerRow, tradeStartColumn, 0, true);
    }

    /**
     * Classifies the columns of a sheet inside an optional window.
     *
     * @param schema           product definition
     * @param table            sheet holding the header row
     * @param headerRow        1-based header row
     * @param tradeStartColumn 1-based first column of the trade block
     * @param tradeEndColumn   1-based last column the wizard reads, {@code 0} or less means "until the
     *                         last column that carries a header"
     * @return layout of the window, columns without a header name stay out of the import
     */
    public static SheetLayout resolve(ProductSchema schema, RawTable table, int headerRow,
            int tradeStartColumn, int tradeEndColumn) {
        return resolve(schema, table, headerRow, tradeStartColumn, tradeEndColumn, true);
    }

    /**
     * Classifies the columns of a sheet inside an optional window, deciding what happens to columns
     * without a header name.
     *
     * @param ignoreBlankColumns true when a column without a header name stays out of the import;
     *                           when false it is read ? a strict product matches it by position,
     *                           the name of the column cannot matter there, while a non strict
     *                           product matches by name and leaves it unmapped
     * @return layout of the window
     */
    public static SheetLayout resolve(ProductSchema schema, RawTable table, int headerRow,
            int tradeStartColumn, int tradeEndColumn, boolean ignoreBlankColumns) {
        return resolve(schema, table, headerRow, tradeStartColumn, tradeEndColumn, ignoreBlankColumns,
                true);
    }

    /**
     * Classifies the columns of a sheet that may have no header row at all.
     *
     * @param includeHeaders true when the file carries a header row; when false every column of the
     *                       sheet is a nameless column that is read, the layout reports header row
     *                       {@code 0} and the data starts at row 1, so the blank column rule and the
     *                       header row number do not apply
     * @return layout of the window
     */
    public static SheetLayout resolve(ProductSchema schema, RawTable table, int headerRow,
            int tradeStartColumn, int tradeEndColumn, boolean ignoreBlankColumns,
            boolean includeHeaders) {
        if (table.rowCount() == 0) {
            throw new LayoutException("NO_DATA_ROWS", "Sheet '" + table.sheetName() + "' is empty");
        }
        List<String> headers;
        int layoutHeaderRow;
        int lastColumnIndex;
        boolean readBlankColumns = ignoreBlankColumns;
        if (includeHeaders) {
            int headerIndex = headerRow - 1;
            if (headerIndex < 0 || headerIndex >= table.rowCount()) {
                throw new LayoutException("INVALID_HEADER_ROW",
                        "Header row " + headerRow + " is outside the sheet range");
            }
            headers = table.headerTexts(headerIndex);
            int headerEnd = table.lastNonBlankColumn(headerIndex);
            if (headerEnd < 0) {
                throw new LayoutException("INVALID_HEADER_ROW", "Header row " + headerRow + " is empty");
            }
            // a blank column can only be read when the window reaches it: a delimited file counts its
            // trailing empty fields, a workbook stops at the last cell of the header row
            lastColumnIndex = ignoreBlankColumns ? headerEnd : Math.max(headerEnd, headers.size() - 1);
            layoutHeaderRow = headerRow;
        } else {
            // no header row: every column is nameless and is read, the range ends at the last column
            // that carries content
            int width = table.lastNonBlankColumn() + 1;
            if (width <= 0) {
                throw new LayoutException("NO_DATA_ROWS",
                        "Sheet '" + table.sheetName() + "' holds no data");
            }
            headers = new ArrayList<>(width);
            for (int column = 0; column < width; column++) {
                headers.add("");
            }
            lastColumnIndex = width - 1;
            readBlankColumns = false;
            layoutHeaderRow = 0;
        }
        int startIndex = tradeStartColumn - 1;
        if (startIndex < 0 || startIndex > lastColumnIndex) {
            throw new LayoutException("TRADE_START_OUT_OF_RANGE",
                    "Trade start column " + tradeStartColumn + " is outside the header range");
        }
        // the wizard may narrow the window; the end can never reach past the last header
        int endIndex = tradeEndColumn > 0 ? Math.min(tradeEndColumn - 1, lastColumnIndex) : lastColumnIndex;
        if (endIndex < startIndex) {
            throw new LayoutException("TRADE_END_OUT_OF_RANGE",
                    "Trade end column " + (endIndex + 1) + " is left of the trade start column "
                            + tradeStartColumn);
        }
        List<FieldDef> fields = schema.fields();
        if (fields.isEmpty()) {
            throw new LayoutException("TRADE_BLOCK_NOT_FOUND",
                    "The product defines no field to match against");
        }

        if (!includeHeaders && !schema.strictMatch()) {
            // without a header row there is no column name to match, and a non strict product matches
            // columns by name only: it cannot read such a file at all
            throw new LayoutException("TRADE_BLOCK_NOT_FOUND",
                    "The file has no header row, so no column can match a field by name; choose a strict"
                            + " product or turn the header row back on");
        }
        return schema.strictMatch()
                ? resolveStrict(schema, headers, fields, layoutHeaderRow, startIndex, endIndex,
                        readBlankColumns)
                : resolveByName(schema, headers, fields, layoutHeaderRow, startIndex, endIndex,
                        readBlankColumns);
    }

    private static SheetLayout resolveStrict(ProductSchema schema, List<String> headers,
            List<FieldDef> fields, int headerRow, int startIndex, int lastColumnIndex,
            boolean ignoreBlankColumns) {
        int endIndex = Math.min(lastColumnIndex, startIndex + fields.size() - 1);
        Map<Integer, FieldDef> matched = new LinkedHashMap<>();
        Set<Integer> blankMatched = new LinkedHashSet<>();
        int width = endIndex - startIndex + 1;
        for (int offset = 0; offset < width; offset++) {
            FieldDef field = fields.get(offset);
            int column = startIndex + offset;
            String header = headers.get(column);
            if (ColumnNames.same(header, field.header())) {
                matched.put(column, field);
            } else if (!ignoreBlankColumns && header.isBlank()) {
                // strict mode is defined by the order of the fields, so a column without a header
                // name matches the field of its position whatever that field is called
                matched.put(column, field);
                blankMatched.add(column);
            }
        }

        Set<String> usedManagedKeys = new HashSet<>();
        List<ColumnAssignment> assignments = new ArrayList<>(lastColumnIndex + 1);
        for (int column = 0; column <= lastColumnIndex; column++) {
            String header = headers.get(column);
            FieldDef field = matched.get(column);
            if (field != null) {
                ColumnAssignment assignment = assignment(column, header, field, usedManagedKeys);
                assignments.add(blankMatched.contains(column) ? assignment.withBlank() : assignment);
            } else if (header.isBlank()) {
                // a nameless column that matched no field stays out of the import, listed so the
                // preview can show which columns are skipped
                assignments.add(ColumnAssignment.ignored(column, header));
            } else {
                assignments.add(ColumnAssignment.unmapped(column, header));
            }
        }
        boolean contiguous = width == fields.size() && matched.size() == fields.size();
        return new SheetLayout(headerRow, headerRow + 1, startIndex + 1, endIndex + 1,
                lastColumnIndex + 1, assignments, missingFields(fields, matched), contiguous);
    }

    private static SheetLayout resolveByName(ProductSchema schema, List<String> headers,
            List<FieldDef> fields, int headerRow, int startIndex, int lastColumnIndex,
            boolean ignoreBlankColumns) {
        Map<String, Deque<FieldDef>> businessByName = queueByName(schema.tradeFields());
        Map<String, Deque<FieldDef>> managedByName = queueByName(schema.managedFields());
        Set<String> usedManagedKeys = new HashSet<>();
        List<ColumnAssignment> assignments = new ArrayList<>(lastColumnIndex + 1);
        Map<Integer, FieldDef> matched = new LinkedHashMap<>();
        int firstTradeColumn = -1;
        int lastTradeColumn = -1;

        for (int column = 0; column <= lastColumnIndex; column++) {
            String header = headers.get(column);
            if (header.isBlank()) {
                // name matching cannot pair a nameless column with anything: it is read as an
                // unmapped column so the wizard can report it, or left out entirely
                assignments.add(ignoreBlankColumns ? ColumnAssignment.ignored(column, header)
                        : ColumnAssignment.unmapped(column, header).withBlank());
                continue;
            }
            String name = ColumnNames.key(header);
            // Business fields only start at the configured trade start column.
            FieldDef businessField = column >= startIndex ? poll(businessByName, name) : null;
            if (businessField != null) {
                assignments.add(ColumnAssignment.trade(column, header, businessField.key()));
                matched.put(column, businessField);
                if (firstTradeColumn < 0) {
                    firstTradeColumn = column;
                }
                lastTradeColumn = column;
                continue;
            }
            FieldDef managedField = poll(managedByName, name);
            if (managedField != null) {
                assignments.add(assignment(column, header, managedField, usedManagedKeys));
                matched.put(column, managedField);
                continue;
            }
            assignments.add(ColumnAssignment.unmapped(column, header));
        }

        if (firstTradeColumn < 0) {
            throw new LayoutException("TRADE_BLOCK_NOT_FOUND",
                    "No trade column matched the product definition from column " + (startIndex + 1));
        }
        int regionStart = firstTradeColumn;
        int regionEnd = lastTradeColumn;
        boolean contiguous = assignments.stream()
                .noneMatch(item -> item.kind() == ColumnKind.UNMAPPED
                        && item.column() >= regionStart && item.column() <= regionEnd);
        return new SheetLayout(headerRow, headerRow + 1, firstTradeColumn + 1, lastTradeColumn + 1,
                lastColumnIndex + 1, assignments, missingFields(fields, matched), contiguous);
    }

    private static ColumnAssignment assignment(int column, String header, FieldDef field,
            Set<String> usedManagedKeys) {
        if (!field.isManaged()) {
            return ColumnAssignment.trade(column, header, field.key());
        }
        String storageKey = ManagedColumnKeys.storageKey(field.header(), usedManagedKeys);
        usedManagedKeys.add(storageKey);
        return ColumnAssignment.managed(column, header, storageKey);
    }

    private static Map<String, Deque<FieldDef>> queueByName(List<FieldDef> fields) {
        Map<String, Deque<FieldDef>> index = new LinkedHashMap<>();
        for (FieldDef field : fields) {
            index.computeIfAbsent(ColumnNames.key(field.header()), key -> new ArrayDeque<>()).add(field);
        }
        return index;
    }

    private static FieldDef poll(Map<String, Deque<FieldDef>> index, String name) {
        Deque<FieldDef> candidates = index.get(name);
        return candidates == null || candidates.isEmpty() ? null : candidates.poll();
    }

    private static List<String> missingFields(List<FieldDef> fields, Map<Integer, FieldDef> matched) {
        Set<String> matchedKeys = new LinkedHashSet<>();
        matched.values().forEach(field -> matchedKeys.add(field.key()));
        return fields.stream()
                .filter(field -> !matchedKeys.contains(field.key()))
                .map(FieldDef::key)
                .toList();
    }
}
