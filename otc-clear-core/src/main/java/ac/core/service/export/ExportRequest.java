package ac.core.service.export;

import ac.core.service.cases.FieldOverride;
import java.util.List;

/**
 * Export request.
 *
 * @param batchId             batch scope; mutually exclusive with {@code caseIds}
 * @param caseIds             selection scope
 * @param options             CSV options; {@code null} or a partial object means the tenant defaults
 *                            are used for every field left out
 * @param recalculateFormulas recalculate the workbook formulas before writing; {@code null} keeps
 *                            the default, which is enabled
 * @param forceFormulaErrors  export even when a formula cannot be recalculated, writing its error text
 *                            ({@code #VALUE!}, ...) into that cell; only effective when
 *                            {@code recalculateFormulas} is on, {@code null} means disabled
 * @param overrides           transient field overrides applied while rendering, never persisted
 */
public record ExportRequest(String batchId, List<String> caseIds, CsvOptionsPatch options,
        Boolean recalculateFormulas, Boolean forceFormulaErrors, List<FieldOverride> overrides) {

    public ExportRequest {
        caseIds = caseIds == null ? List.of() : List.copyOf(caseIds);
        overrides = overrides == null ? List.of() : List.copyOf(overrides);
    }

    public ExportRequest(String batchId, List<String> caseIds, CsvOptionsPatch options,
            Boolean recalculateFormulas, List<FieldOverride> overrides) {
        this(batchId, caseIds, options, recalculateFormulas, null, overrides);
    }

    public ExportRequest(String batchId, List<String> caseIds, CsvOptionsPatch options,
            Boolean recalculateFormulas) {
        this(batchId, caseIds, options, recalculateFormulas, null, List.of());
    }

    public ExportRequest(String batchId, List<String> caseIds, CsvOptionsPatch options) {
        this(batchId, caseIds, options, null, null, List.of());
    }

    /** Recalculation is on unless the caller switched it off explicitly. */
    public boolean recalculateEnabled() {
        return recalculateFormulas == null || recalculateFormulas;
    }

    /**
     * True when recalculation errors are written into the CSV instead of blocking the export.
     *
     * <p>Without recalculation there is no formula outcome to ignore, so the flag needs both.
     */
    public boolean forceFormulaErrorsEnabled() {
        return recalculateEnabled() && Boolean.TRUE.equals(forceFormulaErrors);
    }

    /** True when at least one field is overridden for this run only. */
    public boolean hasOverrides() {
        return !overrides.isEmpty();
    }

    /** Same request without the transient overrides, used by the stored-value precheck. */
    public ExportRequest withoutOverrides() {
        return new ExportRequest(batchId, caseIds, options, recalculateFormulas, forceFormulaErrors,
                List.of());
    }

    /** Same request with recalculation switched off, used by the stored-value precheck. */
    public ExportRequest withoutRecalculation() {
        return new ExportRequest(batchId, caseIds, options, Boolean.FALSE, null, overrides);
    }
}
