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
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.CellValue;
import org.apache.poi.ss.usermodel.ClientAnchor;
import org.apache.poi.ss.usermodel.Comment;
import org.apache.poi.ss.usermodel.CreationHelper;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.FormulaError;
import org.apache.poi.ss.usermodel.FormulaEvaluator;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.xssf.usermodel.XSSFCell;
import org.apache.poi.xssf.usermodel.XSSFDrawing;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.openxmlformats.schemas.spreadsheetml.x2006.main.CTCell;
import org.openxmlformats.schemas.spreadsheetml.x2006.main.STCellType;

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

    /** Shapes a cell text may carry for a date, the ISO form first. */
    private static final List<DateTimeFormatter> DATE_FORMATS = List.of(
            DateTimeFormatter.ISO_LOCAL_DATE,
            DateTimeFormatter.ofPattern("yyyy/M/d"),
            DateTimeFormatter.ofPattern("M/d/yyyy"),
            DateTimeFormatter.ofPattern("d.M.yyyy"),
            DateTimeFormatter.ofPattern("yyyy.M.d"),
            DateTimeFormatter.ofPattern("yyyy年M月d日"));

    /** Shapes a cell text may carry for a date and a time. */
    private static final List<DateTimeFormatter> TEMPORAL_FORMATS = List.of(
            DateTimeFormatter.ISO_LOCAL_DATE_TIME,
            DateTimeFormatter.ofPattern("yyyy-M-d H:m:s"),
            DateTimeFormatter.ofPattern("yyyy/M/d H:m:s"),
            DateTimeFormatter.ofPattern("M/d/yyyy H:m:s"));

    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("H:m:s");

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
        return recalculate(workbookFile, sheetName, cases, null);
    }

    /**
     * Recalculates the formulas and, when a target is given, keeps the result as a workbook.
     *
     * <p>The kept workbook holds the case values written back onto the baseline, the restored
     * formulas and a comment on every cell that could not be computed, which makes it the file to
     * hand to someone who has to understand why a formula failed. Spreadsheets recalculate attached
     * formulas when the file is opened, so the values in it are always the ones Excel computes.
     *
     * @param workbookFile baseline workbook
     * @param sheetName    sheet holding the imported rows
     * @param cases        rows to write back and evaluate
     * @param keepCopy     file to write the recalculated workbook to, {@code null} writes nothing
     * @return the evaluated values and the failures
     */
    public static Result recalculate(Path workbookFile, String sheetName, List<CaseTarget> cases,
            Path keepCopy) {
        if (workbookFile == null || !Files.isRegularFile(workbookFile) || cases.isEmpty()) {
            return Result.empty();
        }
        // POI rewrites the file it opened, so work on a throw-away copy: the baseline must stay
        // byte identical, which is what the hash check of the next export relies on.
        Path working = null;
        try {
            working = Files.createTempFile("recalc-", "-" + workbookFile.getFileName());
            Files.copy(workbookFile, working, StandardCopyOption.REPLACE_EXISTING);
            // the computed cells are needed to write their results back into the kept workbook
            List<Computed> computedCells = new ArrayList<>();
            try (Workbook workbook = WorkbookFactory.create(working.toFile(), null, false)) {
                Sheet sheet = resolveSheet(workbook, sheetName);
                if (sheet == null) {
                    return new Result(Map.of(), 0, 0,
                            List.of("Sheet '" + sheetName + "' is missing from the baseline"));
                }
                Result result = evaluate(workbook, sheet, cases, computedCells);
                if (keepCopy != null) {
                    save(workbook, sheet, result, computedCells, keepCopy);
                }
                return result;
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

    /** One formula cell that computed, kept with its result so the workbook can carry the value. */
    private record Computed(Cell cell, String text, CellValue value) {
    }

    /**
     * Clears the header cells that carry the numbered name of a blank column.
     *
     * <p>The kept workbook is a copy of the baseline, whose header cells of a blank column are empty
     * already; a baseline that does spell them out (the numbered names the product definition uses)
     * is brought back to the shape of the source file, so the downloaded workbook and the downloaded
     * CSV show the same header. A workbook that cannot be rewritten is left as it is: the CSV of the
     * export is unaffected.
     *
     * @param workbookFile   kept workbook file
     * @param sheetName      sheet that holds the imported rows
     * @param headerRow      1-based row of the header, {@code 0} or less when unknown
     * @param columnNames    numbered names of the blank columns, ignored when empty
     */
    public static void clearHeaderNames(Path workbookFile, String sheetName, int headerRow,
            Collection<String> columnNames) {
        if (workbookFile == null || headerRow <= 0 || columnNames == null || columnNames.isEmpty()
                || !Files.isRegularFile(workbookFile)) {
            return;
        }
        try (Workbook workbook = WorkbookFactory.create(workbookFile.toFile(), null, false)) {
            Sheet sheet = resolveSheet(workbook, sheetName);
            Row header = sheet == null ? null : sheet.getRow(headerRow - 1);
            if (header == null) {
                return;
            }
            boolean changed = false;
            for (Cell cell : header) {
                if (cell.getCellType() == CellType.STRING
                        && columnNames.contains(cell.getStringCellValue())) {
                    cell.setCellValue("");
                    changed = true;
                }
            }
            if (!changed) {
                return;
            }
            // the workbook is still open on the stored file, so the result goes through a copy
            Path temp = Files.createTempFile("header-", "-" + workbookFile.getFileName());
            try {
                try (var out = Files.newOutputStream(temp)) {
                    workbook.write(out);
                }
                Files.move(temp, workbookFile, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (IOException | RuntimeException e) {
            // the workbook is a tracing aid; the CSV of the export is already written
        }
    }

    /**
     * Writes the evaluated workbook to {@code target}.
     *
     * <p>The file has to look like the sheet the recalculation worked on: every computed formula keeps
     * its formula but carries the value that was exported, and every cell that could not be computed
     * shows the error text the CSV carries, is filled in red and holds a comment with the formula and
     * the reason. Without that the workbook would show whatever the source file cached, which is what
     * makes a kept copy useless for tracing a formula.
     *
     * <p>A workbook that cannot be written is not worth failing the export for: the CSV is already
     * the deliverable, so the copy is just skipped and the caller finds no file.
     */
    private static void save(Workbook workbook, Sheet sheet, Result result, List<Computed> computed,
            Path target) {
        try {
            writeResults(computed);
            markFailures(workbook, sheet, result);
            Files.createDirectories(target.getParent());
            try (var out = Files.newOutputStream(target)) {
                workbook.write(out);
            }
        } catch (IOException | RuntimeException e) {
            try {
                Files.deleteIfExists(target);
            } catch (IOException ignored) {
                // nothing else to do, the CSV of this export is unaffected
            }
        }
    }

    /**
     * Stores the evaluated value as the cached result of its formula cell, so a viewer shows the
     * exported value instead of the value the source workbook happened to carry.
     *
     * <p>The formula stays in place: a spreadsheet still recalculates it when the inputs change.
     */
    private static void writeResults(List<Computed> computed) {
        for (Computed entry : computed) {
            if (entry.text() == null || !(entry.cell() instanceof XSSFCell cell)) {
                continue;
            }
            CTCell ct = cell.getCTCell();
            CellType type = entry.value() == null ? CellType.STRING : entry.value().getCellType();
            switch (type) {
                case NUMERIC -> {
                    // a date or time cell keeps its number format, so the serial value is written
                    ct.setT(STCellType.N);
                    ct.setV(numberText(entry.value().getNumberValue()));
                }
                case BOOLEAN -> {
                    ct.setT(STCellType.B);
                    ct.setV(entry.value().getBooleanValue() ? "1" : "0");
                }
                default -> {
                    ct.setT(STCellType.STR);
                    ct.setV(entry.text());
                }
            }
            if (ct.isSetIs()) {
                ct.unsetIs();
            }
        }
    }

    /** Marks every failed cell: error text, red fill and a comment with the formula and the reason. */
    private static void markFailures(Workbook workbook, Sheet sheet, Result result) {
        if (result.failures().isEmpty() || !(sheet instanceof XSSFSheet xssf)) {
            return;
        }
        XSSFDrawing drawing = xssf.createDrawingPatriarch();
        CreationHelper helper = workbook.getCreationHelper();
        CellStyle errorStyle = null;
        for (FailedCell failed : result.failures()) {
            Row row = sheet.getRow(failed.row() - 1);
            if (row == null) {
                continue;
            }
            Cell cell = row.getCell(failed.column() - 1, Row.MissingCellPolicy.RETURN_BLANK_AS_NULL);
            if (cell == null) {
                continue;
            }
            writeErrorText(cell, failed.error());
            if (errorStyle == null) {
                errorStyle = errorStyle(workbook);
            }
            cell.setCellStyle(errorStyle);
            ClientAnchor anchor = helper.createClientAnchor();
            anchor.setCol1(failed.column() - 1);
            anchor.setRow1(failed.row() - 1);
            Comment comment = drawing.createCellComment(anchor);
            comment.setString(helper.createRichTextString(String.join(System.lineSeparator(),
                    failed.error(), failed.reason(),
                    failed.formula() == null || failed.formula().isBlank() ? "" : failed.formula())));
            comment.setAuthor("Formula recalculation");
            cell.setCellComment(comment);
        }
    }

    /** Writes the error text as the cached result of a formula cell, keeping the formula itself. */
    private static void writeErrorText(Cell cell, String error) {
        if (!(cell instanceof XSSFCell xssfCell)) {
            return;
        }
        String text = error == null || error.isBlank() ? UNKNOWN_ERROR_TEXT : error;
        CTCell ct = xssfCell.getCTCell();
        if (ct.isSetIs()) {
            ct.unsetIs();
        }
        if (ct.isSetV()) {
            ct.unsetV();
        }
        // only a literal Excel error may be stored as an error; "!ERR" is a text of this exporter
        if (text.startsWith("#")) {
            ct.setT(STCellType.E);
        } else {
            ct.setT(STCellType.STR);
        }
        ct.setV(text);
    }

    /** Style of a cell whose formula failed: red bold text over a light red fill. */
    private static CellStyle errorStyle(Workbook workbook) {
        CellStyle style = workbook.createCellStyle();
        Font font = workbook.createFont();
        font.setBold(true);
        font.setColor(IndexedColors.DARK_RED.getIndex());
        style.setFont(font);
        style.setFillForegroundColor(IndexedColors.ROSE.getIndex());
        style.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        return style;
    }

    /** Numeric text of a cell value, without exponent or trailing zeroes. */
    private static String numberText(double value) {
        return BigDecimal.valueOf(value).stripTrailingZeros().toPlainString();
    }

    private static Sheet resolveSheet(Workbook workbook, String sheetName) {
        if (sheetName == null || sheetName.isBlank()) {
            return workbook.getNumberOfSheets() > 0 ? workbook.getSheetAt(0) : null;
        }
        Sheet byName = workbook.getSheet(sheetName);
        return byName != null ? byName : workbook.getNumberOfSheets() > 0 ? workbook.getSheetAt(0) : null;
    }

    private static Result evaluate(Workbook workbook, Sheet sheet, List<CaseTarget> cases,
            List<Computed> computedCells) {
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
                computedCells.add(new Computed(target.cell(), text, computed));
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
        // the source cell decides the type where it can: a date or number written back as text makes
        // every formula that reads it fail (YEAR(<text>) is #VALUE!), and a text field would do so
        if (writeNativeValue(cell, target.canonicalText())) {
            return;
        }
        Object value;
        try {
            value = target.field() == null
                    ? blankToNull(target.canonicalText()) : FieldCodec.parse(target.field(), target.canonicalText());
        } catch (RuntimeException e) {
            cell.setCellValue(target.canonicalText() == null ? "" : target.canonicalText());
            normalizeValueCell(cell);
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
        normalizeValueCell(cell);
    }

    /**
     * Writes the text back in the type the source cell already carries.
     *
     * <p>The type of a cell is what the formulas around it rely on: {@code YEAR(L3)} needs a date
     * serial and {@code D2/2} needs a number, no matter how the field is declared in the product.
     * Only a value that cannot be expressed in that type falls through to the declared field type.
     *
     * @return true when the cell was written
     */
    private static boolean writeNativeValue(Cell cell, String text) {
        if (text == null || text.isBlank() || cell.getCellType() != CellType.NUMERIC) {
            return false;
        }
        // an untouched input needs no write at all, and skipping it keeps every bit of its native
        // type: a date keeps its serial even when the text uses a shape this exporter cannot parse
        if (showsText(cell, text)) {
            return true;
        }
        if (DateUtil.isCellDateFormatted(cell)) {
            Object temporal = parseTemporal(text);
            if (temporal == null) {
                return false;
            }
            if (temporal instanceof LocalDate date) {
                cell.setCellValue(date);
            } else if (temporal instanceof LocalDateTime dateTime) {
                cell.setCellValue(dateTime);
            } else {
                // Excel keeps a time as the fraction of a day
                cell.setCellValue(((LocalTime) temporal).toSecondOfDay() / 86_400d);
            }
            normalizeValueCell(cell);
            return true;
        }
        BigDecimal number = parseNumber(text, cell);
        if (number == null) {
            return false;
        }
        cell.setCellValue(number.doubleValue());
        normalizeValueCell(cell);
        return true;
    }

    /** True when the cell already displays this text, so the value did not change. */
    private static boolean showsText(Cell cell, String text) {
        try {
            String current = new DataFormatter(Locale.ROOT).formatCellValue(cell).trim();
            return current.equals(text.trim());
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Date, date time or time of a cell text, {@code null} when the text is none of them. */
    private static Object parseTemporal(String text) {
        String value = text.trim();
        for (DateTimeFormatter format : TEMPORAL_FORMATS) {
            try {
                return LocalDateTime.parse(value, format);
            } catch (DateTimeParseException ignored) {
                // the next shape may fit
            }
        }
        for (DateTimeFormatter format : DATE_FORMATS) {
            try {
                return LocalDate.parse(value, format);
            } catch (DateTimeParseException ignored) {
                // the next shape may fit
            }
        }
        try {
            return LocalTime.parse(value, TIME_FORMAT);
        } catch (DateTimeParseException ignored) {
            return null;
        }
    }

    /**
     * Number of a cell text: grouping spaces and commas are dropped, a percent sign divides by a
     * hundred and the accounting dash means zero. {@code null} when the text is not a number.
     */
    private static BigDecimal parseNumber(String text, Cell cell) {
        String value = text.trim().replace(" ", "").replace("\u00a0", "").replace(",", "");
        boolean percent = value.endsWith("%");
        if (percent) {
            value = value.substring(0, value.length() - 1);
        } else if ("-".equals(value) && cell.getCellStyle() != null) {
            // accounting formats show a zero as a dash
            return BigDecimal.ZERO;
        }
        try {
            BigDecimal number = new BigDecimal(value);
            return percent ? number.movePointLeft(2) : number;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Cleans up the inline string of a source cell once a value was written into it.
     *
     * <p>POI stores the new value in {@code <v>} but leaves the {@code <is>} element of the source cell
     * behind, which is not a valid cell and hides the written value from a spreadsheet. When the type
     * still says {@code inlineStr} the inline text is the content, so the value is the leftover.
     */
    private static void normalizeValueCell(Cell cell) {
        if (!(cell instanceof XSSFCell xssf)) {
            return;
        }
        CTCell ct = xssf.getCTCell();
        if (!ct.isSetIs()) {
            return;
        }
        if (STCellType.INLINE_STR.equals(ct.getT())) {
            if (ct.isSetV()) {
                ct.unsetV();
            }
        } else {
            ct.unsetIs();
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
