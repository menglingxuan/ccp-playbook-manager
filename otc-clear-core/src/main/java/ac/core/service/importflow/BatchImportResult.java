package ac.core.service.importflow;

/** Result of importing one sheet. */
public record BatchImportResult(
        String batchId,
        int sheetIndex,
        String sheetName,
        String productId,
        String productName,
        int totalRows,
        int invalidRows,
        int emptyRows,
        String status) {
}
