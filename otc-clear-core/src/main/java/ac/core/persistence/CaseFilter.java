package ac.core.persistence;

import ac.core.common.PageQuery;

/**
 * Test case search filter.
 *
 * @param batchId    batch scope, {@code null} for all batches
 * @param query      free text matched against the stored search text, or against the key value and
 *                   the case id when {@code keySearch} is set
 * @param hasFormula only cases with captured formulas when true
 * @param sort       {@code row|testcase|key|formulas|updated}, optionally {@code _asc}/{@code _desc}
 * @param page       page request
 * @param keySearch  when true the query only matches the product key column and the case id, which is
 *                   what the batch case list offers: a product without a key field stays searchable
 *                   by its case id alone
 */
public record CaseFilter(String batchId, String query, Boolean hasFormula, String sort, PageQuery page,
        boolean keySearch) {

    public CaseFilter {
        sort = sort == null || sort.isBlank() ? "row" : sort.trim();
    }

    /** Every stored value matches, keeping the older call sites unchanged. */
    public CaseFilter(String batchId, String query, Boolean hasFormula, String sort, PageQuery page) {
        this(batchId, query, hasFormula, sort, page, false);
    }

    /** Filter on the natural row order, keeping the older call sites unchanged. */
    public CaseFilter(String batchId, String query, Boolean hasFormula, PageQuery page) {
        this(batchId, query, hasFormula, "row", page, false);
    }

    /** Same filter restricted to one batch. */
    public CaseFilter forBatch(String newBatchId) {
        return new CaseFilter(newBatchId, query, hasFormula, sort, page, keySearch);
    }

    /** Same filter, but the query only matches the key value and the case id. */
    public CaseFilter byKeyOnly() {
        return new CaseFilter(batchId, query, hasFormula, sort, page, true);
    }
}
