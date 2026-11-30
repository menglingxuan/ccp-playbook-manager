package ac.domain.analysis;

import ac.domain.casefile.CellTexts;
import ac.domain.casefile.ValidationIssue;
import java.util.List;
import java.util.Map;

/**
 * One converted sample row shown in the wizard preview.
 *
 * @param padded keys of the cells whose original text carries leading or trailing spaces, empty when
 *               the row is clean; the wizard highlights those cells and the sheet reports them once
 */
public record SampleRow(
        int row,
        Map<String, Object> values,
        Map<String, String> formulas,
        Map<String, String> managed,
        Map<String, String> extras,
        CellTexts rawTexts,
        List<ValidationIssue> issues,
        boolean valid,
        List<String> padded) {

    public SampleRow {
        values = Map.copyOf(values);
        formulas = Map.copyOf(formulas);
        managed = Map.copyOf(managed);
        extras = Map.copyOf(extras);
        rawTexts = rawTexts == null ? CellTexts.EMPTY : rawTexts;
        issues = List.copyOf(issues);
        padded = padded == null ? List.of() : List.copyOf(padded);
    }

    /** Row without the space detection, used where the original text is not shown. */
    public SampleRow(int row, Map<String, Object> values, Map<String, String> formulas,
            Map<String, String> managed, Map<String, String> extras, CellTexts rawTexts,
            List<ValidationIssue> issues, boolean valid) {
        this(row, values, formulas, managed, extras, rawTexts, issues, valid, List.of());
    }

    /** Texts of this row: original cell texts first, typed values as the fallback. */
    public CellTexts texts() {
        return CellTexts.of(values, managed, rawTexts);
    }

    /** True when the cell of the given key had surrounding spaces in the file. */
    public boolean isPadded(String key) {
        return key != null && padded.contains(key);
    }
}
