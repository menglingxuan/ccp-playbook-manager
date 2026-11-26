package ac.core.service.importflow;

/**
 * One sheet selected in the import wizard.
 *
 * @param sheetIndex       zero based sheet index
 * @param productId        product id
 * @param headerRow        1-based header row, 0 or null means auto detect
 * @param tradeStartColumn 1-based trade block start, 0 or null means auto detect
 * @param tradeEndColumn   1-based last column to read, 0 or null means "until the last one"
 * @param dataStartRow     1-based first data row, 0 or null means header row plus one
 * @param dataEndRow       1-based last data row, 0 or null means "until the end of the sheet"
 */
public record ImportSelection(
        Integer sheetIndex,
        String productId,
        Integer headerRow,
        Integer tradeStartColumn,
        Integer tradeEndColumn,
        Integer dataStartRow,
        Integer dataEndRow) {

    /** Backwards compatible constructor without the end column. */
    public ImportSelection(Integer sheetIndex, String productId, Integer headerRow,
            Integer tradeStartColumn, Integer dataStartRow, Integer dataEndRow) {
        this(sheetIndex, productId, headerRow, tradeStartColumn, null, dataStartRow, dataEndRow);
    }

    public int resolvedSheetIndex() {
        return sheetIndex == null || sheetIndex < 0 ? 0 : sheetIndex;
    }

    public int headerRowOrAuto() {
        return headerRow == null ? 0 : headerRow;
    }

    public int tradeStartColumnOrAuto() {
        return tradeStartColumn == null ? 0 : tradeStartColumn;
    }

    public int tradeEndColumnOrAuto() {
        return tradeEndColumn == null ? 0 : tradeEndColumn;
    }

    public int dataStartRowOrAuto() {
        return dataStartRow == null ? 0 : dataStartRow;
    }

    public int dataEndRowOrAuto() {
        return dataEndRow == null ? 0 : dataEndRow;
    }
}
