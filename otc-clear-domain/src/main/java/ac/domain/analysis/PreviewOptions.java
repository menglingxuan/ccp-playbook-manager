package ac.domain.analysis;

/**
 * Wizard parameters. A value of {@code 0} means "detect automatically".
 *
 * @param headerRow          1-based row holding column names
 * @param tradeStartColumn   1-based first column of the trade block
 * @param tradeEndColumn     1-based last column the wizard reads, {@code 0} means "until the last
 *                           column that carries data"; columns beyond it stay outside the window
 * @param dataStartRow       1-based first data row
 * @param dataEndRow         1-based last data row, {@code 0} means "until the end of the sheet"
 * @param ignoreBlankColumns true when columns without a header name stay out of the import; when
 *                           false they are read — a strict product matches them by position, a non
 *                           strict one cannot match them at all
 * @param includeHeaders     true when the file carries a header row; when false every column is a
 *                           nameless column that is read by position and the data starts at row 1,
 *                           which makes the header row and the blank column rule meaningless
 */
public record PreviewOptions(int headerRow, int tradeStartColumn, int tradeEndColumn, int dataStartRow,
        int dataEndRow, boolean ignoreBlankColumns, boolean includeHeaders) {

    public static final PreviewOptions AUTO = new PreviewOptions(0, 0, 0, 0, 0, true, true);

    /** Options of a file with a header row, the default. */
    public PreviewOptions(int headerRow, int tradeStartColumn, int tradeEndColumn, int dataStartRow,
            int dataEndRow, boolean ignoreBlankColumns) {
        this(headerRow, tradeStartColumn, tradeEndColumn, dataStartRow, dataEndRow, ignoreBlankColumns,
                true);
    }

    /** Options without an explicit column window, meaning the whole width of the sheet. */
    public PreviewOptions(int headerRow, int tradeStartColumn, int dataStartRow, int dataEndRow) {
        this(headerRow, tradeStartColumn, 0, dataStartRow, dataEndRow, true);
    }

    /** Options without an explicit end row, meaning the whole sheet below the data start row. */
    public PreviewOptions(int headerRow, int tradeStartColumn, int dataStartRow) {
        this(headerRow, tradeStartColumn, 0, dataStartRow, 0, true);
    }

    /** Options of a window that decides the blank column rule for itself. */
    public PreviewOptions(int headerRow, int tradeStartColumn, int tradeEndColumn, int dataStartRow,
            int dataEndRow) {
        this(headerRow, tradeStartColumn, tradeEndColumn, dataStartRow, dataEndRow, true);
    }

    /** The same options with the blank column rule replaced. */
    public PreviewOptions withIgnoreBlankColumns(boolean ignore) {
        return new PreviewOptions(headerRow, tradeStartColumn, tradeEndColumn, dataStartRow, dataEndRow,
                ignore, includeHeaders);
    }
}
