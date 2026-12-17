package ac.tools;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

/**
 * Writes the negative sample files: {@code samples/negative_empty_cols.csv},
 * {@code samples/negative_no_headers.csv} and {@code samples/negative.xlsx}.
 *
 * <p>The files exist to exercise the two read options of the quick field dialog that make a file
 * awkward: columns without a header name, and files without a header row at all.
 *
 * <ul>
 *   <li>{@code negative_empty_cols.csv} carries a header row with four blank names (a leading, two
 *       middle and a trailing one) and values underneath every one of them, so toggling "ignore blank
 *       columns" moves them between ignored and {@code $colN} fields — a delimited file allows a
 *       blank name at every position.
 *   <li>{@code negative_no_headers.csv} has no header row: its first row is already data, so the same
 *       file reads as one row of column names when "include headers" is on and as five
 *       {@code $colN} columns when it is off.
 *   <li>{@code negative.xlsx} holds both shapes as two sheets, {@code empty_cols} and
 *       {@code no_headers}. The sheet keeps a blank name at the first and the last column on purpose:
 *       a workbook only recognises blank columns in the middle of the range, so those two stay
 *       ignored whatever the option says while the middle ones become {@code $colN} fields.
 * </ul>
 *
 * <p>Everything in these files is plain data — no formulas, no merged cells — so the files stay
 * readable for every reader of the dialog. The empty column values count on being <em>present</em>:
 * a blank name with values below it is what makes the column worth numbering.
 */
public final class NegativeSampleGenerator {

    public static final String EMPTY_COLS_CSV = "negative_empty_cols.csv";
    public static final String NO_HEADERS_CSV = "negative_no_headers.csv";
    public static final String WORKBOOK_FILE = "negative.xlsx";

    /** Data row counts; the header row of the empty column files is not counted. */
    public static final int EMPTY_COLS_CSV_ROWS = 30;
    public static final int NO_HEADERS_CSV_ROWS = 66;
    public static final int EMPTY_COLS_SHEET_ROWS = 12;
    public static final int NO_HEADERS_SHEET_ROWS = 45;

    public static final String EMPTY_COLS_SHEET = "empty_cols";
    public static final String NO_HEADERS_SHEET = "no_headers";

    /** Columns of the files without a header row: every one of them is numbered {@code $colN}. */
    public static final int NO_HEADERS_COLUMNS = 5;

    /**
     * Header row of the empty column files: the empty strings are the blank column names, at the
     * first, the fourth, the sixth and the last position.
     */
    public static final List<String> EMPTY_COLS_HEADER = List.of(
            "", "Trade Id", "Counterparty", "", "Notional", "", "Comment", "");

    /** Zero based positions of the columns whose header name is blank. */
    public static final List<Integer> EMPTY_COLS_BLANKS = List.of(0, 3, 5, 7);

    private static final String[] COUNTERPARTIES = {"ACME", "Globex", "Initech", "Umbrella", "Soylent"};

    private static final long NOTIONAL_BASE = 1_000_000L;
    private static final long NOTIONAL_STEP = 2_500L;
    private static final LocalDate BASE_DATE = LocalDate.of(2026, 1, 5);

    private NegativeSampleGenerator() {
    }

    public static void main(String[] args) throws IOException {
        Path output = Path.of(args.length > 0 ? args[0] : "samples");
        generate(output);
        System.out.println("Negative samples (blank columns and missing headers) written to "
                + output.toAbsolutePath());
    }

    /** Writes the three sample files into {@code output}, creating the directory when needed. */
    public static void generate(Path output) throws IOException {
        Files.createDirectories(output);
        Files.writeString(output.resolve(EMPTY_COLS_CSV), emptyColsCsv(), StandardCharsets.UTF_8);
        Files.writeString(output.resolve(NO_HEADERS_CSV), noHeadersCsv(), StandardCharsets.UTF_8);
        writeWorkbook(output.resolve(WORKBOOK_FILE));
    }

    /** Text of {@code negative_empty_cols.csv}: one header row plus the data rows. */
    public static String emptyColsCsv() {
        List<List<String>> rows = new ArrayList<>();
        rows.add(EMPTY_COLS_HEADER);
        for (int row = 1; row <= EMPTY_COLS_CSV_ROWS; row++) {
            rows.add(cells(emptyColumnsRow(row)));
        }
        return csv(rows);
    }

    /** Text of {@code negative_no_headers.csv}: the data rows only, the first one included. */
    public static String noHeadersCsv() {
        List<List<String>> rows = new ArrayList<>();
        for (int row = 1; row <= NO_HEADERS_CSV_ROWS; row++) {
            rows.add(cells(noHeadersRow(row)));
        }
        return csv(rows);
    }

    /**
     * Values of one data row of the empty column files, in column order.
     *
     * @param row 1-based number of the data row
     */
    static List<Object> emptyColumnsRow(int row) {
        String comment = row % 7 == 0 ? "" : "第 " + row + " 批，批量录入";
        List<Object> values = new ArrayList<>(EMPTY_COLS_HEADER.size());
        values.add(String.format(Locale.ROOT, "REF-%04d", row));
        values.add(String.format(Locale.ROOT, "NEG-E-2026-%04d", row));
        values.add(COUNTERPARTIES[(row - 1) % COUNTERPARTIES.length]);
        values.add("GROUP-" + ((row - 1) % 3 + 1));
        values.add(NOTIONAL_BASE + row * NOTIONAL_STEP);
        values.add(row % 2 == 0 ? "leg-B" : "leg-A");
        values.add(comment);
        values.add(String.format(Locale.ROOT, "TAG-%04d", row));
        return values;
    }

    /**
     * Values of one data row of the files without a header row, in column order.
     *
     * @param row 1-based number of the data row
     */
    static List<Object> noHeadersRow(int row) {
        return List.of(
                String.format(Locale.ROOT, "NEG-N-2026-%04d", 1000 + row),
                BASE_DATE.plusDays(row - 1L).toString(),
                (long) (row % 5 + 1),
                COUNTERPARTIES[(row - 1) % COUNTERPARTIES.length],
                NOTIONAL_BASE + row * NOTIONAL_STEP);
    }

    private static void writeWorkbook(Path file) throws IOException {
        try (Workbook workbook = new XSSFWorkbook(); OutputStream out = Files.newOutputStream(file)) {
            writeEmptyColsSheet(workbook.createSheet(EMPTY_COLS_SHEET));
            writeNoHeadersSheet(workbook.createSheet(NO_HEADERS_SHEET));
            workbook.write(out);
        }
    }

    private static void writeEmptyColsSheet(Sheet sheet) {
        Row header = sheet.createRow(0);
        for (int column = 0; column < EMPTY_COLS_HEADER.size(); column++) {
            String name = EMPTY_COLS_HEADER.get(column);
            if (!name.isEmpty()) {
                header.createCell(column).setCellValue(name);
            }
        }
        for (int row = 1; row <= EMPTY_COLS_SHEET_ROWS; row++) {
            writeRow(sheet.createRow(row), emptyColumnsRow(row));
        }
    }

    private static void writeNoHeadersSheet(Sheet sheet) {
        for (int row = 0; row < NO_HEADERS_SHEET_ROWS; row++) {
            writeRow(sheet.createRow(row), noHeadersRow(row + 1));
        }
    }

    private static void writeRow(Row row, List<Object> values) {
        for (int column = 0; column < values.size(); column++) {
            Object value = values.get(column);
            Cell cell = row.createCell(column);
            if (value instanceof Number number) {
                cell.setCellValue(number.doubleValue());
            } else if (!String.valueOf(value).isEmpty()) {
                cell.setCellValue(String.valueOf(value));
            }
        }
    }

    private static List<String> cells(List<Object> values) {
        List<String> texts = new ArrayList<>(values.size());
        for (Object value : values) {
            texts.add(String.valueOf(value));
        }
        return texts;
    }

    private static String csv(List<List<String>> rows) {
        StringBuilder out = new StringBuilder();
        for (List<String> row : rows) {
            StringBuilder line = new StringBuilder();
            for (int index = 0; index < row.size(); index++) {
                if (index > 0) {
                    line.append(',');
                }
                line.append(quote(row.get(index)));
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
