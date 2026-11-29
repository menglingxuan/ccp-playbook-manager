package ac.core.service.cases;

import java.util.List;

/**
 * Compact case representation for tables.
 *
 * @param id                case id
 * @param batchId           owning batch
 * @param productId         product id
 * @param productName       product name
 * @param origin            {@code IMPORT}, {@code CLONE} or {@code EXTERNAL_OUTPUT}
 * @param rowNo             position inside the batch
 * @param testCaseId        test case id
 * @param originalRecordId  original record id
 * @param businessRecordId  business record id
 * @param coreBusinessRecordId business record id restricted to the business (trade) fields
 * @param keyValue          unique field value
 * @param formulaCount      number of captured formulas
 * @param version           optimistic lock version
 * @param preview           a few leading trade fields for the table
 * @param cells             values of the columns the table asked for, in the requested order
 */
public record CaseSummary(
        String id,
        String batchId,
        String productId,
        String productName,
        String origin,
        int rowNo,
        String testCaseId,
        String originalRecordId,
        String businessRecordId,
        String coreBusinessRecordId,
        String keyValue,
        int formulaCount,
        int version,
        List<PreviewField> preview,
        List<Cell> cells) {

    public CaseSummary {
        preview = List.copyOf(preview);
        cells = List.copyOf(cells);
    }

    /** Summary without the requested table columns. */
    public CaseSummary(String id, String batchId, String productId, String productName, String origin,
            int rowNo, String testCaseId, String originalRecordId, String businessRecordId,
            String coreBusinessRecordId, String keyValue, int formulaCount, int version,
            List<PreviewField> preview) {
        this(id, batchId, productId, productName, origin, rowNo, testCaseId, originalRecordId,
                businessRecordId, coreBusinessRecordId, keyValue, formulaCount, version, preview, List.of());
    }

    /**
     * One preview cell.
     *
     * @param header  field header
     * @param value   display value
     * @param formula true when the source cell held a formula
     */
    public record PreviewField(String header, String value, boolean formula) {
    }

    /**
     * One value of a column chosen in the case table.
     *
     * @param key     column token the value answers ({@code sys:testCaseId} or {@code f:<fieldKey>})
     * @param value   original text of the field, empty when the row carries no value
     * @param formula true when the source cell held a formula
     */
    public record Cell(String key, String value, boolean formula) {
    }
}
