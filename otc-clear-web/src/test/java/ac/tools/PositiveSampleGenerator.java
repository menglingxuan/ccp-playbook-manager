package ac.tools;

import ac.domain.product.FieldFormats;
import ac.domain.product.FieldType;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.CreationHelper;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.util.CellReference;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

/**
 * Writes the generic sample files: {@code samples/all_positive.xlsx} and
 * {@code samples/positive_medium.csv}.
 *
 * <p>The file names are historical — the sheets are no longer strictly "all positive". The three
 * sized sheets now carry the four kinds of empty cells a real file shows (a cell that is not
 * written at all, an empty string, a cell filled with spaces, and a column that has a header but no
 * value at all), scattered one by one and gathered in blocks, so the wizard has something to report
 * on. Every value that <em>is</em> present parses as its declared type, so the only findings are the
 * missing ones.
 *
 * <p>Each of the seven value types appears in every sheet, and each type is spelled in several
 * formats so the parsers of {@link ac.domain.product.FieldCodec} are exercised on real files. The key
 * column is not called {@code Trade Id} everywhere: the wide sheet calls it {@code Position Id} and
 * the stacked blocks use {@code Order Id} / {@code Swap Id} / {@code Deal Id} / {@code Contract Id}.
 *
 * <p>The workbook holds four sheets: a small, a medium and a large block (the sizes the acceptance
 * criteria ask for) plus a sheet with several stacked blocks, each a different product sample, to
 * demonstrate header row and column window detection. Formulas are spread over dedicated columns: a
 * plain cell reference, arithmetic, SUM, COUNTIF, ROUND, a nested IF, text concatenation, UPPER,
 * LEN, AND, TODAY(), VLOOKUP, INDEX/MATCH, CONCATENATE, TEXT, YEAR, EOMONTH and a reference to the
 * {@code 少量} sheet.
 */
public final class PositiveSampleGenerator {

    public static final String WORKBOOK_FILE = "all_positive.xlsx";
    public static final String CSV_FILE = "positive_medium.csv";

    /** Sheet names, in workbook order. */
    public static final String SMALL_SHEET = "少量";
    public static final String MEDIUM_SHEET = "中等";
    public static final String LARGE_SHEET = "大量";
    public static final String MULTI_SHEET = "多产品";

    /** Column and row counts of the workbook sheets (the acceptance sizes). */
    public static final int SMALL_COLUMNS = 30;
    public static final int SMALL_ROWS = 8;
    public static final int MEDIUM_COLUMNS = 48;
    public static final int MEDIUM_ROWS = 60;
    public static final int LARGE_COLUMNS = 120;
    public static final int LARGE_ROWS = 150;

    /** Column and row counts of the CSV file: a medium block without formulas. */
    public static final int CSV_COLUMNS = 50;
    public static final int CSV_ROWS = 60;

    /** Headers the formulas refer to. */
    public static final String TRADE_ID = "Trade Id";
    /** Key column of the wide sheet, so not every sheet names its key the same way. */
    public static final String POSITION_ID = "Position Id";
    public static final String COUNTERPARTY = "Counterparty";
    public static final String QUANTITY = "Quantity";
    public static final String NOTIONAL_DEC = "Notional Decimal";
    public static final String FEE_AMOUNT = "Fee Amount";

    private static final LocalDate BASE_DATE = LocalDate.of(2026, 1, 15);

    /** Remark of roughly a hundred characters, so a table cell has to truncate it. */
    static final String LONG_REMARK = "季末集中录入的批量交易，备注里带逗号, 也带\"双引号\"，"
            + "kept for the quarter end reconciliation of the OTC clearing desk, two batches.";

    /** Remark of three lines, so the sample also carries a value with line breaks. */
    static final String MULTILINE_REMARK = """
            第一行：交易对手方要求分两批结算
            第二行：第一批 2026-01-20，第二批 2026-02-03
            第三行：联系人 张伟，电话 +86 21 5555 0100""";

    /** Day of the month used by the slash formats: above 12 so month and day cannot be swapped. */
    private static final int SLASH_DAY = 27;
    private static final DateTimeFormatter MONTH_NAME = DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.ROOT);
    private static final DateTimeFormatter AM_PM = DateTimeFormatter.ofPattern("h:mm a", Locale.ROOT);
    private static final DateTimeFormatter ISO_DATE = DateTimeFormatter.ISO_LOCAL_DATE;
    private static final DateTimeFormatter COMPACT_DATE = DateTimeFormatter.BASIC_ISO_DATE;

    private PositiveSampleGenerator() {
    }

    /** How one column spells its values; the format also decides the field type. */
    public enum Format {

        TEXT_PLAIN, TEXT_CJK, TEXT_QUOTED, TEXT_LEADING_ZERO,
        INT_PLAIN, INT_SIGNED, INT_THOUSANDS, INT_FULLWIDTH,
        DEC_PLAIN, DEC_SIGNED, DEC_THOUSANDS, DEC_SCIENTIFIC,
        DATE_ISO, DATE_SLASH, DATE_COMPACT, DATE_SLASH_YMD, DATE_DOTTED, DATE_MONTH_NAME,
        TIME_HMS, TIME_MILLIS, TIME_SHORT, TIME_AMPM,
        DT_SPACE, DT_ISO_T, DT_MILLIS, DT_SLASH,
        BOOL_BIT, BOOL_UPPER, BOOL_LOWER, BOOL_YES_NO, BOOL_FLAG,
        FORMULA_CELL_REF, FORMULA_DOUBLE, FORMULA_SUM, FORMULA_ROUND, FORMULA_IF,
        FORMULA_CONCAT, FORMULA_UPPER, FORMULA_LEN, FORMULA_AND, FORMULA_TODAY,
        FORMULA_VLOOKUP, FORMULA_INDEX_MATCH, FORMULA_CONCATENATE, FORMULA_TEXT,
        FORMULA_YEAR, FORMULA_EOMONTH, FORMULA_NESTED_IF, FORMULA_CROSS_SHEET, FORMULA_COUNTIF;

        /** Field type a column of this format is read back as. */
        public FieldType type() {
            return switch (this) {
                case TEXT_PLAIN, TEXT_CJK, TEXT_QUOTED, TEXT_LEADING_ZERO,
                        FORMULA_IF, FORMULA_CONCAT, FORMULA_UPPER,
                        FORMULA_VLOOKUP, FORMULA_CONCATENATE, FORMULA_TEXT, FORMULA_NESTED_IF ->
                        FieldType.TEXT;
                case INT_PLAIN, INT_SIGNED, INT_THOUSANDS, INT_FULLWIDTH,
                        FORMULA_DOUBLE, FORMULA_LEN,
                        FORMULA_YEAR, FORMULA_CROSS_SHEET, FORMULA_COUNTIF -> FieldType.INTEGER;
                case DEC_PLAIN, DEC_SIGNED, DEC_THOUSANDS, DEC_SCIENTIFIC,
                        FORMULA_CELL_REF, FORMULA_SUM, FORMULA_ROUND, FORMULA_INDEX_MATCH ->
                        FieldType.DECIMAL;
                case DATE_ISO, DATE_SLASH, DATE_COMPACT, DATE_SLASH_YMD, DATE_DOTTED, DATE_MONTH_NAME,
                        FORMULA_TODAY, FORMULA_EOMONTH -> FieldType.DATE;
                case TIME_HMS, TIME_MILLIS, TIME_SHORT, TIME_AMPM -> FieldType.TIME;
                case DT_SPACE, DT_ISO_T, DT_MILLIS, DT_SLASH -> FieldType.DATETIME;
                case BOOL_BIT, BOOL_UPPER, BOOL_LOWER, BOOL_YES_NO, BOOL_FLAG, FORMULA_AND ->
                        FieldType.BOOLEAN;
            };
        }

        /** True when the cell is written as an Excel formula instead of a plain value. */
        public boolean formula() {
            return name().startsWith("FORMULA_");
        }

        /** True when the value is stored as a native number, so formulas can compute with it. */
        public boolean numericCell() {
            return this == INT_PLAIN || this == DEC_PLAIN;
        }

        /**
         * True when the value is stored as a native date instead of its spelling.
         *
         * <p>{@code Trade Date} is the source of the {@code YEAR} / {@code EOMONTH} formulas: the
         * export recalculation writes the imported value back as a real date, so the sample has to
         * carry a real date as well, otherwise the formula fails there and only there.
         */
        public boolean dateCell() {
            return this == DATE_ISO;
        }

        /**
         * Value format a column of this spelling declares, empty for text.
         *
         * <p>The samples are positive, so each kind of spelling names the format that reads it back;
         * a formula column is read with the default format of its type, because the computed value
         * carries no spelling of its own.
         */
        public String spec() {
            return switch (this) {
                case TEXT_PLAIN, TEXT_CJK, TEXT_QUOTED, TEXT_LEADING_ZERO -> "";
                case INT_PLAIN, INT_SIGNED, INT_FULLWIDTH -> "INTEGER|0";
                case INT_THOUSANDS -> "INTEGER|#,##0";
                case DEC_PLAIN, DEC_SIGNED, DEC_THOUSANDS, DEC_SCIENTIFIC -> "DECIMAL|#,##0.*";
                case DATE_ISO -> "DATE|yyyy-MM-dd";
                case DATE_SLASH -> "DATE|MM/dd/yyyy";
                case DATE_COMPACT -> "DATE|yyyyMMdd";
                case DATE_SLASH_YMD -> "DATE|yyyy/M/d";
                case DATE_DOTTED -> "DATE|yyyy.M.d";
                case DATE_MONTH_NAME -> "DATE|dd MMM yyyy";
                case TIME_HMS -> "TIME|HH:mm:ss";
                case TIME_MILLIS -> "TIME|HH:mm:ss.SSS";
                case TIME_SHORT -> "TIME|H:mm";
                case TIME_AMPM -> "TIME|h:mm a";
                case DT_SPACE -> "DATETIME|yyyy-MM-dd HH:mm:ss";
                case DT_ISO_T -> "DATETIME|yyyy-MM-dd'T'HH:mm:ss";
                case DT_MILLIS -> "DATETIME|yyyy-MM-dd HH:mm:ss.SSS";
                case DT_SLASH -> "DATETIME|d/M/yyyy H:mm";
                case BOOL_BIT -> "BOOLEAN|1;0";
                case BOOL_UPPER, BOOL_LOWER -> "BOOLEAN|true;false";
                case BOOL_YES_NO, BOOL_FLAG -> "BOOLEAN|true,yes,y;false,no,n";
                default -> "";
            };
        }
    }

    /** One column of a sample block. */
    public record Column(String header, Format format) {

        public FieldType type() {
            return format.type();
        }

        /**
         * Value format the column declares.
         *
         * <p>A plain column names the format of its spelling; a formula column is read with the
         * default format of its type, because the computed value has no spelling of its own.
         */
        public String formatSpec() {
            return format.formula() ? FieldFormats.defaultSpec(format.type()) : format.spec();
        }
    }

    /** How a sample leaves a cell empty; the import sees every kind as a missing value. */
    public enum Gap {

        /** Nothing is written: the cell does not exist in the sheet. */
        BLANK,
        /** The cell exists but holds an empty string. */
        EMPTY_TEXT,
        /** The cell holds spaces only, which the import trims down to nothing. */
        SPACES;

        /** Raw cell text of this gap. */
        public String raw() {
            return this == SPACES ? "   " : "";
        }
    }

    /** A rectangle of empty cells, used by the block gaps. */
    public record Rect(int firstRow, int lastRow, int firstColumn, int lastColumn, Gap gap) {

        /** True when the given zero based data cell lies inside the rectangle. */
        public boolean holds(int rowIndex, int columnIndex) {
            return rowIndex >= firstRow && rowIndex <= lastRow
                    && columnIndex >= firstColumn && columnIndex <= lastColumn;
        }
    }

    public static void main(String[] args) throws IOException {
        Path output = Path.of(args.length > 0 ? args[0] : "samples");
        generate(output);
        System.out.println("Samples (values, gaps and formulas) written to " + output.toAbsolutePath());
    }

    /** Writes both sample files into {@code output}, creating the directory when needed. */
    public static void generate(Path output) throws IOException {
        Files.createDirectories(output);
        writeWorkbook(output.resolve(WORKBOOK_FILE));
        Files.writeString(output.resolve(CSV_FILE), csv(csvColumns(), CSV_ROWS), StandardCharsets.UTF_8);
    }

    /** Columns of one workbook sheet, in sheet order. */
    public static List<Column> sheetColumns(String sheetName) {
        return switch (sheetName) {
            case SMALL_SHEET -> columns(core(keyHeaderOf(sheetName)), formulas(3), fillers(0));
            case MEDIUM_SHEET -> columns(core(keyHeaderOf(sheetName)), formulas(6),
                    fillers(MEDIUM_COLUMNS - 27 - 6));
            case LARGE_SHEET -> {
                // the wide sheet carries every formula kind, the narrower ones only the first few
                List<Column> formulaColumns = formulas(Integer.MAX_VALUE);
                yield columns(core(keyHeaderOf(sheetName)), formulaColumns,
                        fillers(LARGE_COLUMNS - 27 - formulaColumns.size()));
            }
            default -> throw new IllegalArgumentException("Unknown sample sheet " + sheetName);
        };
    }

    /** Name of the key column of one sheet: the samples do not all call it {@code Trade Id}. */
    public static String keyHeaderOf(String sheetName) {
        return switch (sheetName) {
            case SMALL_SHEET, MEDIUM_SHEET -> TRADE_ID;
            case LARGE_SHEET -> POSITION_ID;
            default -> throw new IllegalArgumentException("Unknown sample sheet " + sheetName);
        };
    }

    /** Row count of one sized sheet, so callers can walk the data cells of it. */
    public static int rowCountOf(String sheetName) {
        return switch (sheetName) {
            case SMALL_SHEET -> SMALL_ROWS;
            case MEDIUM_SHEET -> MEDIUM_ROWS;
            case LARGE_SHEET -> LARGE_ROWS;
            default -> throw new IllegalArgumentException("Unknown sample sheet " + sheetName);
        };
    }

    /**
     * Columns that are missing as a whole: the header is there, not one value below it. They are the
     * last columns of a sheet, so the type block in front of them stays complete.
     */
    public static Set<Integer> missingColumns(String sheetName) {
        int count = switch (sheetName) {
            case SMALL_SHEET -> 0;
            case MEDIUM_SHEET -> 2;
            case LARGE_SHEET -> 5;
            default -> throw new IllegalArgumentException("Unknown sample sheet " + sheetName);
        };
        int size = sheetColumns(sheetName).size();
        Set<Integer> indices = new LinkedHashSet<>();
        for (int index = size - count; index < size; index++) {
            indices.add(index);
        }
        return Set.copyOf(indices);
    }

    /** Blocks of empty cells: contiguous runs of rows and columns in the middle of a sheet. */
    public static List<Rect> blockGaps(String sheetName) {
        return switch (sheetName) {
            case SMALL_SHEET -> List.of(
                    new Rect(4, 5, 5, 6, Gap.BLANK),
                    new Rect(1, 2, 8, 8, Gap.EMPTY_TEXT),
                    new Rect(6, 7, 9, 9, Gap.SPACES));
            case MEDIUM_SHEET -> List.of(
                    new Rect(12, 17, 33, 35, Gap.BLANK),
                    new Rect(30, 32, 40, 41, Gap.EMPTY_TEXT),
                    new Rect(45, 47, 44, 45, Gap.SPACES));
            case LARGE_SHEET -> List.of(
                    new Rect(40, 49, 60, 64, Gap.BLANK),
                    new Rect(90, 95, 100, 102, Gap.EMPTY_TEXT),
                    new Rect(120, 125, 105, 106, Gap.SPACES));
            default -> throw new IllegalArgumentException("Unknown sample sheet " + sheetName);
        };
    }

    /**
     * Sparse single cell gaps: a fixed modular pattern that hits about three cells in a hundred and
     * never the first column, which the lookups use as their key.
     */
    static boolean scatteredGap(int rowIndex, int columnIndex) {
        return columnIndex > 0 && (rowIndex * 7 + columnIndex * 5 + 3) % 29 == 0;
    }

    /** Gap of every data cell of one sized sheet, indexed by data row and column; {@code null} when present. */
    public static Gap[][] gaps(String sheetName) {
        List<Column> columns = sheetColumns(sheetName);
        int rows = rowCountOf(sheetName);
        Set<Integer> missing = missingColumns(sheetName);
        List<Rect> rects = blockGaps(sheetName);
        Gap[][] gaps = new Gap[rows][columns.size()];
        for (int row = 0; row < rows; row++) {
            for (int column = 0; column < columns.size(); column++) {
                if (missing.contains(column)) {
                    gaps[row][column] = Gap.BLANK;
                } else {
                    for (Rect rect : rects) {
                        if (rect.holds(row, column)) {
                            gaps[row][column] = rect.gap();
                            break;
                        }
                    }
                }
                if (gaps[row][column] == null && scatteredGap(row, column)) {
                    gaps[row][column] = switch ((row + column) % 3) {
                        case 0 -> Gap.BLANK;
                        case 1 -> Gap.EMPTY_TEXT;
                        default -> Gap.SPACES;
                    };
                }
            }
        }
        // second pass: a formula that reads an empty cell has nothing to show either
        Map<String, Integer> positions = positions(columns);
        for (int row = 0; row < rows; row++) {
            for (int column = 0; column < columns.size(); column++) {
                if (gaps[row][column] != null || !columns.get(column).format().formula()) {
                    continue;
                }
                for (String source : sourcesOf(columns.get(column).format(), keyHeaderOf(sheetName))) {
                    if (gaps[row][positions.get(source)] != null) {
                        gaps[row][column] = Gap.BLANK;
                        break;
                    }
                }
            }
        }
        return gaps;
    }

    /**
     * Columns a formula reads: when one of them is empty the formula column is empty as well.
     *
     * @param format    formula format
     * @param keyHeader name of the key column of the sheet, which the lookups read
     */
    static List<String> sourcesOf(Format format, String keyHeader) {
        return switch (format) {
            case FORMULA_CELL_REF, FORMULA_ROUND, FORMULA_TEXT -> List.of(NOTIONAL_DEC);
            case FORMULA_DOUBLE, FORMULA_IF -> List.of(QUANTITY);
            case FORMULA_SUM, FORMULA_AND, FORMULA_NESTED_IF -> List.of(QUANTITY, NOTIONAL_DEC, FEE_AMOUNT);
            case FORMULA_CONCAT, FORMULA_CONCATENATE -> List.of(keyHeader, COUNTERPARTY);
            case FORMULA_UPPER, FORMULA_LEN -> List.of(keyHeader);
            case FORMULA_VLOOKUP -> List.of(keyHeader, "Remark");
            case FORMULA_INDEX_MATCH -> List.of(keyHeader, NOTIONAL_DEC);
            case FORMULA_YEAR, FORMULA_EOMONTH -> List.of("Trade Date");
            case FORMULA_COUNTIF -> List.of(NOTIONAL_DEC);
            case FORMULA_TODAY, FORMULA_CROSS_SHEET -> List.of();
            default -> throw new IllegalArgumentException(format + " is not a formula");
        };
    }

    /** True when at least one cell of the column is empty, so the field cannot be required. */
    public static boolean columnHasGaps(String sheetName, int columnIndex) {
        for (Gap[] row : gaps(sheetName)) {
            if (row[columnIndex] != null) {
                return true;
            }
        }
        return false;
    }

    /** Columns of the CSV file: the same core block, no formulas, padded to a medium width. */
    public static List<Column> csvColumns() {
        return columns(core(TRADE_ID), List.of(), fillers(CSV_COLUMNS - 27));
    }

    private static List<Column> columns(List<Column> core, List<Column> formulas, List<Column> fillers) {
        List<Column> all = new ArrayList<>(core);
        all.addAll(formulas);
        all.addAll(fillers);
        return List.copyOf(all);
    }

    /**
     * The fixed block every sheet starts with: one column per type and format, so any slice of the
     * file already covers the seven value types.
     *
     * @param keyHeader header of the first column, which is the key of that sheet
     */
    private static List<Column> core(String keyHeader) {
        return List.of(
                new Column(keyHeader, Format.TEXT_PLAIN),
                new Column(COUNTERPARTY, Format.TEXT_CJK),
                new Column("Currency", Format.TEXT_LEADING_ZERO),
                new Column("Remark", Format.TEXT_QUOTED),
                new Column(QUANTITY, Format.INT_PLAIN),
                new Column("Quantity Signed", Format.INT_SIGNED),
                new Column("Notional", Format.INT_THOUSANDS),
                new Column(NOTIONAL_DEC, Format.DEC_PLAIN),
                new Column("Rate", Format.DEC_SIGNED),
                new Column("Amount", Format.DEC_THOUSANDS),
                new Column(FEE_AMOUNT, Format.DEC_PLAIN),
                new Column("Trade Date", Format.DATE_ISO),
                new Column("Settlement Date", Format.DATE_SLASH),
                new Column("Booking Date", Format.DATE_COMPACT),
                new Column("Value Date", Format.DATE_SLASH_YMD),
                new Column("Fixing Date", Format.DATE_DOTTED),
                new Column("Notice Date", Format.DATE_MONTH_NAME),
                new Column("Cut Off Time", Format.TIME_HMS),
                new Column("Fixing Time", Format.TIME_MILLIS),
                new Column("Window Start", Format.TIME_SHORT),
                new Column("Window End", Format.TIME_AMPM),
                new Column("Timestamp", Format.DT_SPACE),
                new Column("Iso Timestamp", Format.DT_ISO_T),
                new Column("Precise Timestamp", Format.DT_MILLIS),
                new Column("Local Timestamp", Format.DT_SLASH),
                new Column("Is Cleared", Format.BOOL_UPPER),
                new Column("Is Novated", Format.BOOL_BIT));
    }

    /** Formula columns, in the order the sheets add them. */
    private static List<Column> formulas(int count) {
        List<Column> all = List.of(
                new Column("Notional Copy", Format.FORMULA_CELL_REF),
                new Column("Quantity Doubled", Format.FORMULA_DOUBLE),
                new Column("Total Fees", Format.FORMULA_SUM),
                new Column("Rounded Fee", Format.FORMULA_ROUND),
                new Column("Quantity Band", Format.FORMULA_IF),
                new Column("Trade Reference", Format.FORMULA_CONCAT),
                new Column("Key Value Upper", Format.FORMULA_UPPER),
                new Column("Key Value Length", Format.FORMULA_LEN),
                new Column("Balanced", Format.FORMULA_AND),
                new Column("Report Date", Format.FORMULA_TODAY),
                new Column("Remark Lookup", Format.FORMULA_VLOOKUP),
                new Column("Notional By Trade", Format.FORMULA_INDEX_MATCH),
                new Column("Trade Label", Format.FORMULA_CONCATENATE),
                new Column("Notional Text", Format.FORMULA_TEXT),
                new Column("Trade Year", Format.FORMULA_YEAR),
                new Column("Month End", Format.FORMULA_EOMONTH),
                new Column("Quantity Grade", Format.FORMULA_NESTED_IF),
                new Column("Small Sheet Quantity", Format.FORMULA_CROSS_SHEET),
                new Column("Rows With Quantity", Format.FORMULA_COUNTIF));
        return all.subList(0, Math.min(count, all.size()));
    }

    /**
     * Padding columns: a cycle over the seven types, each cycle spelling the type in another format,
     * so a wide sheet keeps adding value instead of repeating one example.
     */
    private static List<Column> fillers(int count) {
        List<List<Format>> byType = List.of(
                List.of(Format.TEXT_PLAIN, Format.TEXT_QUOTED, Format.TEXT_CJK, Format.TEXT_LEADING_ZERO),
                List.of(Format.INT_PLAIN, Format.INT_THOUSANDS, Format.INT_SIGNED, Format.INT_FULLWIDTH),
                List.of(Format.DEC_PLAIN, Format.DEC_THOUSANDS, Format.DEC_SIGNED, Format.DEC_SCIENTIFIC),
                List.of(Format.DATE_ISO, Format.DATE_SLASH, Format.DATE_SLASH_YMD, Format.DATE_MONTH_NAME),
                List.of(Format.TIME_HMS, Format.TIME_MILLIS, Format.TIME_SHORT, Format.TIME_AMPM),
                List.of(Format.DT_SPACE, Format.DT_ISO_T, Format.DT_MILLIS, Format.DT_SLASH),
                List.of(Format.BOOL_UPPER, Format.BOOL_BIT, Format.BOOL_LOWER, Format.BOOL_YES_NO,
                        Format.BOOL_FLAG));
        List<String> labels = List.of("Text", "Count", "Price", "Date", "Time", "Timestamp", "Flag");
        List<Column> all = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            int slot = index % byType.size();
            int cycle = index / byType.size();
            List<Format> options = byType.get(slot);
            Format format = options.get(cycle % options.size());
            all.add(new Column("%s %02d".formatted(labels.get(slot), cycle + 1), format));
        }
        return all;
    }

    private static void writeWorkbook(Path file) throws IOException {
        try (Workbook workbook = new XSSFWorkbook(); OutputStream out = Files.newOutputStream(file)) {
            CreationHelper helper = workbook.getCreationHelper();
            CellStyle dateStyle = workbook.createCellStyle();
            dateStyle.setDataFormat(helper.createDataFormat().getFormat("yyyy-mm-dd"));

            writeBlock(workbook.createSheet(SMALL_SHEET), sheetColumns(SMALL_SHEET), SMALL_ROWS, dateStyle);
            writeBlock(workbook.createSheet(MEDIUM_SHEET), sheetColumns(MEDIUM_SHEET), MEDIUM_ROWS, dateStyle);
            writeBlock(workbook.createSheet(LARGE_SHEET), sheetColumns(LARGE_SHEET), LARGE_ROWS, dateStyle);
            writeMultiProductSheet(workbook.createSheet(MULTI_SHEET));

            workbook.getCreationHelper().createFormulaEvaluator().evaluateAll();
            workbook.write(out);
        }
    }

    /** Writes one block: the header on row 1, {@code rows} data rows below it. */
    private static void writeBlock(Sheet sheet, List<Column> columns, int rows, CellStyle dateStyle) {
        Row header = sheet.createRow(0);
        for (int index = 0; index < columns.size(); index++) {
            header.createCell(index).setCellValue(columns.get(index).header());
        }
        Map<String, Integer> positions = positions(columns);
        Gap[][] gaps = gaps(sheet.getSheetName());
        for (int rowIndex = 0; rowIndex < rows; rowIndex++) {
            Row row = sheet.createRow(rowIndex + 1);
            for (int index = 0; index < columns.size(); index++) {
                Column column = columns.get(index);
                Gap gap = gaps[rowIndex][index];
                if (gap == Gap.BLANK) {
                    continue;
                }
                Cell cell = row.createCell(index);
                if (gap != null) {
                    cell.setCellValue(gap.raw());
                    continue;
                }
                if (column.format().formula()) {
                    cell.setCellFormula(formula(column.format(), rowIndex + 2, rows + 1,
                            sheet.getSheetName(), positions));
                    if (column.format() == Format.FORMULA_TODAY
                            || column.format() == Format.FORMULA_EOMONTH) {
                        cell.setCellStyle(dateStyle);
                    }
                } else if (column.format().numericCell()) {
                    cell.setCellValue(Double.parseDouble(text(column.format(), rowIndex)));
                } else if (column.format().dateCell()) {
                    cell.setCellValue(LocalDate.parse(text(column.format(), rowIndex), ISO_DATE));
                    cell.setCellStyle(dateStyle);
                } else {
                    cell.setCellValue(valueOf(column, rowIndex));
                }
            }
        }
        sheet.createFreezePane(0, 1);
    }

    /**
     * The sheet with several stacked blocks, one product sample each.
     *
     * <p>Block 1 starts in column A with its header on row 1, block 2 is indented by one column, block
     * 3 carries a title row above its header and block 4 sits further right — together they exercise
     * the header row, start column and end column settings of the wizard.
     */
    private static void writeMultiProductSheet(Sheet sheet) {
        CreationHelper helper = sheet.getWorkbook().getCreationHelper();
        CellStyle dateStyle = sheet.getWorkbook().createCellStyle();
        dateStyle.setDataFormat(helper.createDataFormat().getFormat("yyyy-mm-dd"));
        for (Block block : multiProductBlocks()) {
            int rowIndex = block.headerRow();
            if (block.title() != null) {
                Row titleRow = sheet.getRow(rowIndex - 1) == null
                        ? sheet.createRow(rowIndex - 1) : sheet.getRow(rowIndex - 1);
                titleRow.createCell(block.startColumn()).setCellValue(block.title());
            }
            Row header = sheet.getRow(rowIndex) == null ? sheet.createRow(rowIndex) : sheet.getRow(rowIndex);
            for (int index = 0; index < block.columns().size(); index++) {
                header.createCell(block.startColumn() + index).setCellValue(block.columns().get(index).header());
            }
            for (int dataRow = 0; dataRow < block.rows(); dataRow++) {
                Row row = sheet.getRow(rowIndex + 1 + dataRow) == null
                        ? sheet.createRow(rowIndex + 1 + dataRow) : sheet.getRow(rowIndex + 1 + dataRow);
                for (int index = 0; index < block.columns().size(); index++) {
                    Column column = block.columns().get(index);
                    Cell cell = row.createCell(block.startColumn() + index);
                    if (column.format().dateCell()) {
                        cell.setCellValue(LocalDate.parse(text(column.format(), dataRow), ISO_DATE));
                        cell.setCellStyle(dateStyle);
                    } else {
                        cell.setCellValue(text(column.format(), dataRow));
                    }
                }
            }
        }
    }

    /** One stacked block of the {@code 多产品} sheet. */
    public record Block(String title, int headerRow, int startColumn, int rows, List<Column> columns) {
    }

    /** Blocks of the {@code 多产品} sheet: header row and start column differ per block. */
    public static List<Block> multiProductBlocks() {
        // every block is another product sample, so no two of them name their key column alike
        List<Column> irs = List.of(
                new Column("Order Id", Format.TEXT_PLAIN),
                new Column("Trade Date", Format.DATE_ISO),
                new Column("Notional", Format.INT_THOUSANDS),
                new Column("Fixed Rate", Format.DEC_SIGNED),
                new Column("Direction", Format.TEXT_PLAIN),
                new Column("Is Cleared", Format.BOOL_UPPER));
        List<Column> ois = List.of(
                new Column("Swap Id", Format.TEXT_PLAIN),
                new Column("Start Date", Format.DATE_SLASH),
                new Column("Maturity Date", Format.DATE_COMPACT),
                new Column("Fixed Rate", Format.DEC_THOUSANDS),
                new Column("Day Count", Format.TEXT_PLAIN),
                new Column("Compounding", Format.BOOL_BIT));
        List<Column> fx = List.of(
                new Column("Deal Id", Format.TEXT_PLAIN),
                new Column("Value Date", Format.DATE_SLASH_YMD),
                new Column("Currency Pair", Format.TEXT_PLAIN),
                new Column("Amount", Format.DEC_PLAIN),
                new Column("Rate", Format.DEC_SCIENTIFIC),
                new Column("Settled", Format.BOOL_LOWER));
        List<Column> swap = List.of(
                new Column("Contract Id", Format.TEXT_PLAIN),
                new Column("Trade Date", Format.DATE_MONTH_NAME),
                new Column("Effective Date", Format.DATE_DOTTED),
                new Column("Maturity Date", Format.DATE_ISO),
                new Column("Notional", Format.INT_SIGNED),
                new Column("Fixed Rate", Format.DEC_SIGNED),
                new Column("Floating Rate", Format.DEC_PLAIN),
                new Column("Trade State", Format.TEXT_CJK),
                new Column("Timestamp", Format.DT_SPACE),
                new Column("Is Novated", Format.BOOL_YES_NO));

        List<Block> blocks = new ArrayList<>();
        int row = 0;
        // a title row sits above a header, and every block is followed by two blank rows
        blocks.add(new Block(null, row, 0, 5, irs));
        row += 1 + 5 + 2;
        blocks.add(new Block(null, row, 1, 4, ois));
        row += 1 + 4 + 2;
        blocks.add(new Block("FX Forward sample (title row above the header)", row + 1, 0, 5, fx));
        row += 1 + 1 + 5 + 2;
        blocks.add(new Block(null, row, 2, 6, swap));
        return List.copyOf(blocks);
    }

    private static Map<String, Integer> positions(List<Column> columns) {
        Map<String, Integer> positions = new LinkedHashMap<>();
        for (int index = 0; index < columns.size(); index++) {
            positions.putIfAbsent(columns.get(index).header(), index);
        }
        return positions;
    }

    /** Formula text (without the leading {@code =}) of one formula column. */
    static String formula(Format format, int excelRow, int lastExcelRow, String sheetName,
            Map<String, Integer> positions) {
        String keyHeader = keyHeaderOf(sheetName);
        String quantity = reference(QUANTITY, excelRow, positions);
        String notional = reference(NOTIONAL_DEC, excelRow, positions);
        String fee = reference(FEE_AMOUNT, excelRow, positions);
        String tradeId = reference(keyHeader, excelRow, positions);
        String counterparty = reference(COUNTERPARTY, excelRow, positions);
        String tradeDate = reference("Trade Date", excelRow, positions);
        String tradeIdColumn = columnOf(keyHeader, positions);
        String notionalColumn = columnOf(NOTIONAL_DEC, positions);
        String remarkColumn = columnOf("Remark", positions);
        String lookupRange = "$" + tradeIdColumn + "$2:$" + remarkColumn + "$" + lastExcelRow;
        // exact match lookup over the trade block: the remark of the row the key column names
        int remarkOffset = indexOf("Remark", positions) - indexOf(keyHeader, positions) + 1;
        String lookupList = "$" + tradeIdColumn + "$2:$" + tradeIdColumn + "$" + lastExcelRow;
        return switch (format) {
            // plain cell reference: the copy carries the very value of the source cell
            case FORMULA_CELL_REF -> notional;
            case FORMULA_DOUBLE -> quantity + "*2";
            case FORMULA_SUM -> "SUM(" + notional + "," + fee + ")";
            case FORMULA_ROUND -> "ROUND(" + notional + "*1.05,2)";
            case FORMULA_IF -> "IF(" + quantity + ">1000,\"HIGH\",\"LOW\")";
            case FORMULA_CONCAT -> tradeId + "&\"-\"&" + counterparty;
            case FORMULA_UPPER -> "UPPER(" + tradeId + ")";
            case FORMULA_LEN -> "LEN(" + tradeId + ")";
            case FORMULA_AND -> "AND(" + quantity + ">0," + notional + ">0)";
            case FORMULA_TODAY -> "TODAY()";
            case FORMULA_VLOOKUP -> "VLOOKUP(" + tradeId + "," + lookupRange + "," + remarkOffset
                    + ",FALSE)";
            case FORMULA_INDEX_MATCH -> "INDEX($" + notionalColumn + "$2:$" + notionalColumn + "$"
                    + lastExcelRow + ",MATCH(" + tradeId + "," + lookupList + ",0))";
            case FORMULA_CONCATENATE -> "CONCATENATE(" + tradeId + ",\" / \"," + counterparty + ")";
            case FORMULA_TEXT -> "TEXT(" + notional + ",\"#,##0.00\")";
            // the source column holds a real date, so the date functions accept it as it is
            case FORMULA_YEAR -> "YEAR(" + tradeDate + ")";
            case FORMULA_EOMONTH -> "EOMONTH(" + tradeDate + ",0)";
            case FORMULA_NESTED_IF -> "IF(" + quantity + ">1500,IF(" + notional
                    + ">1234567,\"HIGH NOTIONAL\",\"LOW NOTIONAL\"),\"SMALL\")";
            // the small sheet carries the same type block, so the quantity column letter matches
            case FORMULA_CROSS_SHEET -> "'" + SMALL_SHEET + "'!" + columnOf(QUANTITY, positions) + "2";
            case FORMULA_COUNTIF -> "COUNTIF($" + notionalColumn + "$2:$" + notionalColumn + "$"
                    + lastExcelRow + ",\">0\")";
            default -> throw new IllegalArgumentException(format + " is not a formula");
        };
    }

    private static String columnOf(String header, Map<String, Integer> positions) {
        return CellReference.convertNumToColString(indexOf(header, positions));
    }

    private static int indexOf(String header, Map<String, Integer> positions) {
        Integer index = positions.get(header);
        if (index == null) {
            throw new IllegalStateException("The formula refers to a missing column " + header);
        }
        return index;
    }

    private static String reference(String header, int excelRow, Map<String, Integer> positions) {
        return columnOf(header, positions) + excelRow;
    }

    /** Text of one plain (non formula) cell. */
    public static String text(Format format, int rowIndex) {
        LocalDate date = BASE_DATE.plusDays(rowIndex * 3L);
        LocalDateTime timestamp = date.atTime(LocalTime.of(9, 30, 15)).plusSeconds(rowIndex);
        LocalDateTime precise = timestamp.plusNanos((100 + rowIndex) * 1_000_000L);
        String amount = new BigDecimal(1_234_567L + rowIndex * 137L).setScale(2)
                .toPlainString();
        return switch (format) {
            case TEXT_PLAIN -> "IRS-2026-%04d".formatted(1001 + rowIndex);
            case TEXT_CJK -> "交易对手方-%02d".formatted(1 + rowIndex % 12);
            case TEXT_QUOTED -> "含逗号,%d 与\"引号\"的备注".formatted(rowIndex + 1);
            case TEXT_LEADING_ZERO -> "%06d".formatted(rowIndex + 1);
            case INT_PLAIN -> String.valueOf(1000 + rowIndex);
            case INT_SIGNED -> (rowIndex % 2 == 0 ? "-" : "+") + (2500 + rowIndex);
            case INT_THOUSANDS -> "%,d".formatted(1_250_000L + rowIndex * 13L);
            case INT_FULLWIDTH -> fullWidth(String.valueOf(1200 + rowIndex));
            case DEC_PLAIN -> new BigDecimal("1234.5678").add(new BigDecimal(rowIndex).movePointLeft(4))
                    .toPlainString();
            case DEC_SIGNED -> (rowIndex % 2 == 0 ? "-" : "+") + "0." + "%04d".formatted(325 + rowIndex);
            case DEC_THOUSANDS -> "%,.2f".formatted(new BigDecimal(amount.replace(",", "")));
            case DEC_SCIENTIFIC -> "1.%dE3".formatted(5 + rowIndex % 4);
            case DATE_ISO -> date.format(ISO_DATE);
            case DATE_SLASH -> slashDate(date);
            case DATE_COMPACT -> date.format(COMPACT_DATE);
            case DATE_SLASH_YMD -> "%d/%d/%d".formatted(date.getYear(), date.getMonthValue(),
                    date.getDayOfMonth());
            case DATE_DOTTED -> "%d.%d.%d".formatted(date.getYear(), date.getMonthValue(),
                    date.getDayOfMonth());
            case DATE_MONTH_NAME -> date.withDayOfMonth(SLASH_DAY).format(MONTH_NAME);
            case TIME_HMS -> "09:30:%02d".formatted(15 + rowIndex % 40);
            case TIME_MILLIS -> "09:30:%02d.%03d".formatted(15 + rowIndex % 40, 100 + rowIndex);
            case TIME_SHORT -> "9:%02d".formatted(30 + rowIndex % 20);
            case TIME_AMPM -> timestamp.withSecond(0).format(AM_PM);
            case DT_SPACE -> timestamp.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss",
                    Locale.ROOT));
            case DT_ISO_T -> timestamp.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);
            case DT_MILLIS -> precise.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS",
                    Locale.ROOT));
            case DT_SLASH -> timestamp.format(DateTimeFormatter.ofPattern("d/M/yyyy H:mm", Locale.ROOT));
            case BOOL_BIT -> rowIndex % 2 == 0 ? "1" : "0";
            case BOOL_UPPER -> rowIndex % 2 == 0 ? "TRUE" : "FALSE";
            case BOOL_LOWER -> rowIndex % 2 == 0 ? "true" : "false";
            case BOOL_YES_NO -> rowIndex % 2 == 0 ? "yes" : "no";
            case BOOL_FLAG -> rowIndex % 2 == 0 ? "Y" : "N";
            default -> throw new IllegalArgumentException(format + " is a formula");
        };
    }

    /**
     * Remark of one row: mostly the plain quoted text, with a long one and a multi line one mixed in,
     * so a preview of the file has something to truncate and something to expand.
     */
    static String remark(int rowIndex) {
        return switch (rowIndex % 9) {
            case 1 -> LONG_REMARK;
            case 5 -> MULTILINE_REMARK;
            default -> "含逗号,%d 与\"引号\"的备注".formatted(rowIndex + 1);
        };
    }

    /** Text of one plain cell of a column; only the remark column carries the long and multi line rows. */
    private static String valueOf(Column column, int rowIndex) {
        return "Remark".equals(column.header()) ? remark(rowIndex) : text(column.format(), rowIndex);
    }

    private static String slashDate(LocalDate date) {
        return "%02d/%02d/%d".formatted(date.getMonthValue(), SLASH_DAY, date.getYear());
    }

    private static String fullWidth(String digits) {
        StringBuilder text = new StringBuilder(digits.length());
        for (char digit : digits.toCharArray()) {
            text.append((char) (digit - '0' + '\uFF10'));
        }
        return text.toString();
    }

    /** CSV text of one block; values that contain a delimiter or a quote are quoted. */
    static String csv(List<Column> columns, int rows) {
        StringBuilder out = new StringBuilder();
        out.append(columns.stream().map(Column::header).map(PositiveSampleGenerator::quote)
                .reduce((left, right) -> left + "," + right).orElse("")).append('\n');
        for (int rowIndex = 0; rowIndex < rows; rowIndex++) {
            StringBuilder line = new StringBuilder();
            for (int index = 0; index < columns.size(); index++) {
                if (index > 0) {
                    line.append(',');
                }
                line.append(quote(valueOf(columns.get(index), rowIndex)));
            }
            out.append(line).append('\n');
        }
        return out.toString();
    }

    private static String quote(String value) {
        if (value.indexOf(',') < 0 && value.indexOf('"') < 0 && value.indexOf('\n') < 0) {
            return value;
        }
        return '"' + value.replace("\"", "\"\"") + '"';
    }
}
