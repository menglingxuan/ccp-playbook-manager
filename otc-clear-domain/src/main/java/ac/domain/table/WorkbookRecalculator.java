package ac.domain.table;

import ac.domain.product.FieldCodec;
import ac.domain.product.FieldDef;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.CellValue;
import org.apache.poi.ss.usermodel.CreationHelper;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.FormulaError;
import org.apache.poi.ss.usermodel.FormulaEvaluator;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;

/**
 * Recalculates the formulas of an imported sheet after the current case values have been written
 * back onto it.
 *
 * <p>Export uses this so the CSV carries freshly calculated values instead of the cached values the
 * source workbook happened to carry when it was imported. Cells the evaluator cannot compute keep
 * their stored value and are reported as warnings; nothing is silently dropped.
 */
public final class WorkbookRecalculator {

    /** Excel keeps 15 significant digits, which also hides binary floating point noise. */
    private static final MathContext EXCEL_CONTEXT = new MathContext(15, RoundingMode.HALF_UP);

    /** Text written for a cell whose formula failed without an Excel error code. */
    public static final String UNKNOWN_ERROR_TEXT = "!ERR";

    private WorkbookRecalculator() {
    }

    /**
     * One cell to write back.
     *
     * @param column        1-based column number
     * @param key           value key returned in the result map
     * @param field         field definition used to restore the native cell type; {@code null} writes text
     * @param canonicalText stored value in canonical text form, ignored when {@code formula} is set
     * @param formula       formula text (with or without a leading {@code =}), {@code null} for plain values
     */
    public record CellTarget(int column, String key, FieldDef field, String canonicalText, String formula) {
    }

    /**
     * One imported row.
     *
     * @param caseId    case identifier returned in the result map
     * @param sourceRow 1-based row number inside the sheet
     * @param cells     mapped cells of that row
     */
    public record CaseTarget(String caseId, int sourceRow, List<CellTarget> cells) {

        public CaseTarget {
            cells = List.copyOf(cells);
        }
    }

    /**
     * One formula cell the evaluator could not compute.
     *
     * @param caseId case the cell belongs to
     * @param key    value key of the cell (field key or managed key)
     * @param header column header, empty when the field is unknown
     * @param column 1-based column number
     * @param row    1-based row number inside the sheet
     * @param formula the formula the cell carried when it failed, with a leading {@code =}, empty
     *               when the evaluator could not read it back
     * @param error  text written into the CSV for that cell, an Excel error code such as
     *               {@code #VALUE!} or {@link #UNKNOWN_ERROR_TEXT} when the evaluator gave no code
     * @param reason human readable explanation
     */
    public record FailedCell(String caseId, String key, String header, int column, int row,
            String formula, String error, String reason) {
    }

    /**
     * Recalculation outcome.
     *
     * @param values   case id to field key to recalculated canonical text
     * @param evaluated number of formula cells that were computed
     * @param failed   number of formula cells that could not be computed
     * @param warnings human readable reasons, capped by the caller if needed
     * @param failures the cells behind {@code failed}, with the error text to export instead
     */
    public record Result(Map<String, Map<String, String>> values, int evaluated, int failed,
            List<String> warnings, List<FailedCell> failures) {

        public Result {
            values = values == null ? Map.of() : values;
            warnings = warnings == null ? List.of() : List.copyOf(warnings);
            failures = failures == null ? List.of() : List.copyOf(failures);
        }

        public Result(Map<String, Map<String, String>> values, int evaluated, int failed,
                List<String> warnings) {
            this(values, evaluated, failed, warnings, List.of());
        }

        public static Result empty() {
            return new Result(Map.of(), 0, 0, List.of(), List.of());
        }
    }

    public static Result recalculate(Path workbookFile, String sheetName, List<CaseTarget> cases) {
        if (workbookFile == null || !Files.isRegularFile(workbookFile) || cases.isEmpty()) {
            return Result.empty();
        }
        // POI rewrites the file it opened, so work on a throw-away copy: the baseline must stay
        // byte identical, which is what the hash check of the next export relies on.
        Path working = null;
        try {
            working = Files.createTempFile("recalc-", "-" + workbookFile.getFileName());
            Files.copy(workbookFile, working, StandardCopyOption.REPLACE_EXISTING);
            try (Workbook workbook = WorkbookFactory.create(working.toFile(), null, false)) {
                Sheet sheet = resolveSheet(workbook, sheetName);
                if (sheet == null) {
                    return new Result(Map.of(), 0, 0,
                            List.of("Sheet '" + sheetName + "' is missing from the baseline"));
                }
                return evaluate(workbook, sheet, cases);
            }
        } catch (IOException | RuntimeException e) {
            return new Result(Map.of(), 0, 0,
                    List.of("Cannot recalculate the baseline workbook: " + e.getMessage()));
        } finally {
            if (working != null) {
                try {
                    Files.deleteIfExists(working);
                } catch (IOException ignored) {
                    // a leftover temp file is harmless
                }
            }
        }
    }

    private static Sheet resolveSheet(Workbook workbook, String sheetName) {
        if (sheetName == null || sheetName.isBlank()) {
            return workbook.getNumberOfSheets() > 0 ? workbook.getSheetAt(0) : null;
        }
        Sheet byName = workbook.getSheet(sheetName);
        return byName != null ? byName : workbook.getNumberOfSheets() > 0 ? workbook.getSheetAt(0) : null;
    }

    private static Result evaluate(Workbook workbook, Sheet sheet, List<CaseTarget> cases) {
        Map<String, Map<String, String>> values = new LinkedHashMap<>();
        List<ValidationTarget> formulaCells = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        List<FailedCell> failures = new ArrayList<>();
        int evaluated = 0;
        int failed = 0;

        for (CaseTarget target : cases) {
            Row row = sheet.getRow(target.sourceRow() - 1);
            if (row == null) {
                row = sheet.createRow(target.sourceRow() - 1);
            }
            Map<String, String> caseValues = new LinkedHashMap<>();
            for (CellTarget cellTarget : target.cells()) {
                Cell cell = row.getCell(cellTarget.column() - 1, Row.MissingCellPolicy.CREATE_NULL_AS_BLANK);
                if (cellTarget.formula() != null && !cellTarget.formula().isBlank()) {
                    if (writeFormula(cell, cellTarget)) {
                        formulaCells.add(new ValidationTarget(target.caseId(), cellTarget.key(),
                                cellTarget.field(), cell));
                        continue;
                    }
                    warnings.add(locate(cellTarget, target.sourceRow())
                            + " could not be restored: '" + cellTarget.formula() + "' is not a formula"
                            + " this exporter can evaluate");
                } else {
                    writeValue(cell, cellTarget);
                }
            }
            // only computed cells replace the stored text; every other column keeps the original text
            values.put(target.caseId(), caseValues);
        }

        if (formulaCells.isEmpty()) {
            return new Result(values, 0, 0, warnings, failures);
        }
        CreationHelper helper = workbook.getCreationHelper();
        FormulaEvaluator evaluator = helper.createFormulaEvaluator();
        evaluator.clearAllCachedResultValues();
        for (ValidationTarget target : formulaCells) {
            try {
                CellValue computed = evaluator.evaluate(target.cell());
                String text = text(target.cell(), target.field(), computed);
                if (text == null) {
                    failed++;
                    String error = errorText(computed);
                    String message = locate(target, target.cell().getRowIndex() + 1)
                            + " evaluated to " + error;
                    warnings.add(message);
                    failures.add(failure(target, error, message));
                    continue;
                }
                putIfNotEmpty(values.get(target.caseId()), target.fieldKey(), text);
                evaluated++;
            } catch (RuntimeException e) {
                failed++;
                String message = locate(target, target.cell().getRowIndex() + 1)
                        + " is not supported: " + reason(e);
                warnings.add(message);
                failures.add(failure(target, UNKNOWN_ERROR_TEXT, message));
            }
        }
        return new Result(values, evaluated, failed, warnings, failures);
    }

    /** Failure entry of one formula cell, positioned the way the warning text reports it. */
    private static FailedCell failure(ValidationTarget target, String error, String reason) {
        return new FailedCell(target.caseId(), target.fieldKey(),
                target.field() == null ? "" : target.field().header(),
                target.cell().getColumnIndex() + 1, target.cell().getRowIndex() + 1,
                formulaText(target.cell()), error, reason);
    }

    /** Formula the cell carries, prefixed with {@code =} the way a spreadsheet shows it. */
    private static String formulaText(Cell cell) {
        try {
            String formula = cell.getCellFormula();
            return formula == null || formula.isBlank() ? "" : "=" + formula;
        } catch (RuntimeException e) {
            // a cell whose formula cannot be read back still yields a useful failure entry
            return "";
        }
    }

    /** Excel error code of a computed error cell, for instance {@code #VALUE!}. */
    private static String errorText(CellValue value) {
        return FormulaError.forInt((byte) value.getErrorValue()).getString();
    }

    /**
     * Deepest message of a failed evaluation: POI wraps the real reason (unknown function, numeric
     * coercion over a text cell, missing sheet) in generic "Error evaluating cell" exceptions.
     */
    private static String reason(Throwable error) {
        Throwable root = error;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        String message = root.getMessage();
        return message == null || message.isBlank() ? root.getClass().getSimpleName() : message;
    }

    /** Human readable position of a formula cell, including the field header when known. */
    private static String locate(CellTarget target, int row) {
        return locate(target.column(), row, target.field());
    }

    private static String locate(ValidationTarget target, int row) {
        return locate(target.cell().getColumnIndex() + 1, row, target.field());
    }

    private static String locate(int column, int row, FieldDef field) {
        return "Formula of column " + column + " in row " + row
                + (field == null ? "" : " (" + field.header() + ")");
    }

    private static boolean writeFormula(Cell cell, CellTarget target) {
        String formula = target.formula().trim();
        if (formula.startsWith("=")) {
            formula = formula.substring(1);
        }
        try {
            cell.setCellFormula(formula);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Restores the native Excel type so following formulas see numbers and dates, not text. */
    private static void writeValue(Cell cell, CellTarget target) {
        Object value;
        try {
            value = target.field() == null
                    ? blankToNull(target.canonicalText()) : FieldCodec.parse(target.field(), target.canonicalText());
        } catch (RuntimeException e) {
            cell.setCellValue(target.canonicalText() == null ? "" : target.canonicalText());
            return;
        }
        if (value == null) {
            cell.setBlank();
        } else if (value instanceof BigDecimal decimal) {
            cell.setCellValue(decimal.doubleValue());
        } else if (value instanceof Integer integer) {
            cell.setCellValue(integer.doubleValue());
        } else if (value instanceof LocalDate date) {
            cell.setCellValue(date);
        } else if (value instanceof LocalDateTime dateTime) {
            cell.setCellValue(dateTime);
        } else if (value instanceof Boolean flag) {
            cell.setCellValue(flag);
        } else {
            cell.setCellValue(String.valueOf(value));
        }
    }

    /** Canonical text of a computed cell, or {@code null} when the formula produced an error. */
    private static String text(Cell cell, FieldDef field, CellValue value) {
        CellType type = value.getCellType();
        return switch (type) {
            case STRING -> value.getStringValue();
            case NUMERIC -> numberText(cell, field, value.getNumberValue());
            // Excel displays boolean results as TRUE / FALSE
            case BOOLEAN -> value.getBooleanValue() ? "TRUE" : "FALSE";
            case ERROR -> null;
            default -> "";
        };
    }

    /**
     * Formats a computed number. A date field wins over the cell style, because a formula cell that
     * carries no date format would otherwise be exported as a raw serial number.
     */
    private static String numberText(Cell cell, FieldDef field, double raw) {
        boolean date = field != null && field.type() == ac.domain.product.FieldType.DATE
                || DateUtil.isCellDateFormatted(cell);
        if (date) {
            LocalDateTime value = DateUtil.getLocalDateTime(raw);
            if (value == null) {
                return "";
            }
            return value.toLocalTime().equals(LocalTime.MIDNIGHT)
                    ? value.toLocalDate().toString() : value.toString();
        }
        return new BigDecimal(raw).round(EXCEL_CONTEXT).stripTrailingZeros().toPlainString();
    }

    private static void putIfNotEmpty(Map<String, String> values, String key, String text) {
        if (values != null && text != null && !text.isEmpty()) {
            values.put(key, text);
        }
    }

    private static String blankToNull(String text) {
        return text == null || text.isBlank() ? null : text;
    }

    private record ValidationTarget(String caseId, String fieldKey, FieldDef field, Cell cell) {
    }
}
