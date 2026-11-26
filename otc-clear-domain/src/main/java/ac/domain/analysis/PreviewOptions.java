package ac.domain.analysis;

/**
 * Wizard parameters. A value of {@code 0} means "detect automatically".
 *
 * @param headerRow        1-based row holding column names
 * @param tradeStartColumn 1-based first column of the trade block
 * @param tradeEndColumn   1-based last column the wizard reads, {@code 0} means "until the last
 *                         column that carries data"; columns beyond it stay outside the window
 * @param dataStartRow     1-based first data row
 * @param dataEndRow       1-based last data row, {@code 0} means "until the end of the sheet"
 */
public record PreviewOptions(int headerRow, int tradeStartColumn, int tradeEndColumn, int dataStartRow,
        int dataEndRow) {

    public static final PreviewOptions AUTO = new PreviewOptions(0, 0, 0, 0, 0);

    /** Options without an explicit column window, meaning the whole width of the sheet. */
    public PreviewOptions(int headerRow, int tradeStartColumn, int dataStartRow, int dataEndRow) {
        this(headerRow, tradeStartColumn, 0, dataStartRow, dataEndRow);
    }

    /** Options without an explicit end row, meaning the whole sheet below the data start row. */
    public PreviewOptions(int headerRow, int tradeStartColumn, int dataStartRow) {
        this(headerRow, tradeStartColumn, 0, dataStartRow, 0);
    }
}
