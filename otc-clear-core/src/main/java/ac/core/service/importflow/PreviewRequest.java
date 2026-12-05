package ac.core.service.importflow;

import ac.domain.table.ColumnSelection;
import ac.domain.table.CsvParseOptions;

/**
 * Wizard preview request.
 *
 * @param sheetIndex       zero based sheet index, {@code null} means 0
 * @param productId        product id, {@code null} means auto detect
 * @param headerRow        1-based header row, {@code null} or 0 means auto detect
 * @param tradeStartColumn 1-based trade block start, {@code null} or 0 means auto detect
 * @param tradeEndColumn   1-based last column to read, {@code null} or 0 means "until the last one"
 * @param dataStartRow     1-based first data row, {@code null} or 0 means header row plus one
 * @param dataEndRow       1-based last data row, {@code null} or 0 means "until the end of the sheet"
 * @param sampleLimit      page size of the row preview, {@code null} or 0 means the server default
 * @param sampleOffset     zero based offset of the first row of the page, used by the pager
 * @param delimiter        field separator of a delimited file, blank or {@code AUTO} to detect it
 * @param lineEnding       record separator of a delimited file, blank or {@code AUTO} for any
 * @param columns          comma separated 1-based source columns the preview reads, in the order to
 *                         show them; blank reads every column
 */
public record PreviewRequest(
        Integer sheetIndex,
        String productId,
        Integer headerRow,
        Integer tradeStartColumn,
        Integer tradeEndColumn,
        Integer dataStartRow,
        Integer dataEndRow,
        Integer sampleLimit,
        Integer sampleOffset,
        String delimiter,
        String lineEnding,
        String columns) {

    /** Upper bound for one preview page. */
    public static final int MAX_SAMPLE_ROWS = 500;

    public PreviewRequest {
        delimiter = delimiter == null || delimiter.isBlank() ? null : delimiter;
        lineEnding = lineEnding == null || lineEnding.isBlank() ? null : lineEnding;
        columns = columns == null || columns.isBlank() ? null : columns;
    }

    /** Backwards compatible constructor without the column selection. */
    public PreviewRequest(Integer sheetIndex, String productId, Integer headerRow,
            Integer tradeStartColumn, Integer tradeEndColumn, Integer dataStartRow, Integer dataEndRow,
            Integer sampleLimit, Integer sampleOffset, String delimiter, String lineEnding) {
        this(sheetIndex, productId, headerRow, tradeStartColumn, tradeEndColumn, dataStartRow,
                dataEndRow, sampleLimit, sampleOffset, delimiter, lineEnding, null);
    }

    /** Backwards compatible constructor without the delimited file options. */
    public PreviewRequest(Integer sheetIndex, String productId, Integer headerRow,
            Integer tradeStartColumn, Integer tradeEndColumn, Integer dataStartRow, Integer dataEndRow,
            Integer sampleLimit, Integer sampleOffset) {
        this(sheetIndex, productId, headerRow, tradeStartColumn, tradeEndColumn, dataStartRow,
                dataEndRow, sampleLimit, sampleOffset, null, null, null);
    }

    /** Backwards compatible constructor without the end column. */
    public PreviewRequest(Integer sheetIndex, String productId, Integer headerRow,
            Integer tradeStartColumn, Integer dataStartRow, Integer dataEndRow, Integer sampleLimit,
            Integer sampleOffset) {
        this(sheetIndex, productId, headerRow, tradeStartColumn, null, dataStartRow, dataEndRow,
                sampleLimit, sampleOffset, null, null, null);
    }

    /** Delimited file options of this request, defaults when the wizard sent none. */
    public CsvParseOptions csvOptions() {
        return CsvParseOptions.of(delimiter, lineEnding);
    }

    /** Columns the preview reads, every column when the wizard set no custom list. */
    public ColumnSelection columnSelection() {
        return ColumnSelection.parse(columns);
    }

    public int resolvedSheetIndex() {
        return sheetIndex == null || sheetIndex < 0 ? 0 : sheetIndex;
    }

    /** Requested page size clamped to the readable range; 0 means "server default". */
    public int resolvedSampleLimit() {
        return sampleLimit == null || sampleLimit <= 0 ? 0 : Math.min(sampleLimit, MAX_SAMPLE_ROWS);
    }

    public int resolvedSampleOffset() {
        return sampleOffset == null || sampleOffset < 0 ? 0 : sampleOffset;
    }
}
