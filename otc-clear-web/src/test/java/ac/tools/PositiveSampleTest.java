package ac.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import ac.domain.product.FieldCodec;
import ac.domain.product.FieldDef;
import ac.domain.product.FieldRole;
import ac.domain.table.ExcelTableReader;
import ac.domain.table.RawTable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Guards the samples: the sizes the acceptance criteria ask for, the seven value types in several
 * spellings each, the four kinds of empty cells, and — for every cell that is not empty — that it is
 * a value the import accepts.
 */
class PositiveSampleTest {

    @TempDir
    static Path directory;

    private static Path workbook;
    private static Path csv;

    @BeforeAll
    static void generate() throws IOException {
        PositiveSampleGenerator.generate(directory);
        workbook = directory.resolve(PositiveSampleGenerator.WORKBOOK_FILE);
        csv = directory.resolve(PositiveSampleGenerator.CSV_FILE);
    }

    @Test
    void workbookCarriesTheSmallMediumAndLargeBlocks() throws IOException {
        try (var read = org.apache.poi.ss.usermodel.WorkbookFactory.create(workbook.toFile())) {
            assertThat(read.getNumberOfSheets()).isEqualTo(4);
            assertThat(sheetNames(read)).containsExactly(PositiveSampleGenerator.SMALL_SHEET,
                    PositiveSampleGenerator.MEDIUM_SHEET, PositiveSampleGenerator.LARGE_SHEET,
                    PositiveSampleGenerator.MULTI_SHEET);

            assertBlock(read, PositiveSampleGenerator.SMALL_SHEET, PositiveSampleGenerator.SMALL_COLUMNS,
                    PositiveSampleGenerator.SMALL_ROWS);
            assertBlock(read, PositiveSampleGenerator.MEDIUM_SHEET, PositiveSampleGenerator.MEDIUM_COLUMNS,
                    PositiveSampleGenerator.MEDIUM_ROWS);
            assertBlock(read, PositiveSampleGenerator.LARGE_SHEET, PositiveSampleGenerator.LARGE_COLUMNS,
                    PositiveSampleGenerator.LARGE_ROWS);
        }
    }

    @Test
    void theKeyColumnIsNotCalledTradeIdEverywhere() {
        assertThat(PositiveSampleGenerator.sheetColumns(PositiveSampleGenerator.SMALL_SHEET).getFirst().header())
                .isEqualTo(PositiveSampleGenerator.TRADE_ID);
        assertThat(PositiveSampleGenerator.sheetColumns(PositiveSampleGenerator.MEDIUM_SHEET).getFirst().header())
                .isEqualTo(PositiveSampleGenerator.TRADE_ID);
        assertThat(PositiveSampleGenerator.sheetColumns(PositiveSampleGenerator.LARGE_SHEET).getFirst().header())
                .isEqualTo(PositiveSampleGenerator.POSITION_ID);

        List<PositiveSampleGenerator.Block> blocks = PositiveSampleGenerator.multiProductBlocks();
        Set<String> blockKeys = new LinkedHashSet<>();
        for (PositiveSampleGenerator.Block block : blocks) {
            blockKeys.add(block.columns().getFirst().header());
        }
        assertThat(blockKeys).as("key header per block").hasSize(blocks.size());
        assertThat(PositiveSampleGenerator.csvColumns().getFirst().header())
                .as("the CSV keeps the trade id").isEqualTo(PositiveSampleGenerator.TRADE_ID);
    }

    @Test
    void everyWorkbookCellIsAcceptedForItsColumnType() throws IOException {
        List<String> texts = new ArrayList<>();
        for (int index = 0; index < 3; index++) {
            texts.addAll(assertSheetIsReadable(index));
        }
        assertThat(texts).as("cells read from the three sized blocks").isNotEmpty();
    }

    @Test
    void theWorkbookCarriesTheFourKindsOfEmptyCells() throws IOException {
        for (int index = 0; index < 3; index++) {
            String sheetName = sheetNames().get(index);
            PositiveSampleGenerator.Gap[][] gaps = PositiveSampleGenerator.gaps(sheetName);
            List<PositiveSampleGenerator.Gap> kinds = new ArrayList<>();
            for (PositiveSampleGenerator.Gap[] row : gaps) {
                for (PositiveSampleGenerator.Gap gap : row) {
                    if (gap != null) {
                        kinds.add(gap);
                    }
                }
            }
            assertThat(kinds).as(sheetName + " gap kinds")
                    .contains(PositiveSampleGenerator.Gap.BLANK,
                            PositiveSampleGenerator.Gap.EMPTY_TEXT, PositiveSampleGenerator.Gap.SPACES);

            // a column with a header but not one value below it
            Set<Integer> missing = PositiveSampleGenerator.missingColumns(sheetName);
            if (!missing.isEmpty()) {
                int column = missing.iterator().next();
                boolean allEmpty = true;
                for (PositiveSampleGenerator.Gap[] row : gaps) {
                    allEmpty &= row[column] != null;
                }
                assertThat(allEmpty).as(sheetName + " missing column " + column).isTrue();
                assertThat(PositiveSampleGenerator.columnHasGaps(sheetName, column)).isTrue();
            }

            // a contiguous block of empty cells and single cells spread over the sheet
            PositiveSampleGenerator.Rect block = PositiveSampleGenerator.blockGaps(sheetName).getFirst();
            for (int row = block.firstRow(); row <= block.lastRow(); row++) {
                for (int column = block.firstColumn(); column <= block.lastColumn(); column++) {
                    assertThat(gaps[row][column]).as(sheetName + " block cell").isEqualTo(block.gap());
                }
            }
            int scattered = 0;
            for (int row = 0; row < gaps.length; row++) {
                for (int column = 0; column < gaps[row].length; column++) {
                    if (gaps[row][column] != null && !block.holds(row, column)
                            && !missing.contains(column)) {
                        scattered++;
                    }
                }
            }
            assertThat(scattered).as(sheetName + " scattered gaps").isGreaterThan(3);
        }
    }

    @Test
    void theWorkbookCarriesEmptyCellsOfEveryShape() throws IOException {
        int index = 1;
        String sheetName = sheetNames().get(index);
        RawTable table = ExcelTableReader.readSheet(workbook, index, 10_000);
        PositiveSampleGenerator.Gap[][] gaps = PositiveSampleGenerator.gaps(sheetName);
        int blank = 0;
        int emptyText = 0;
        int spaces = 0;
        int[] blankAt = null;
        int[] emptyTextAt = null;
        int[] spacesAt = null;
        for (int row = 0; row < gaps.length; row++) {
            for (int column = 0; column < gaps[row].length; column++) {
                PositiveSampleGenerator.Gap gap = gaps[row][column];
                if (gap == null) {
                    continue;
                }
                String text = table.text(row + 1, column);
                switch (gap) {
                    case BLANK -> {
                        assertThat(text).as("cell %d/%d not written", row, column).isEmpty();
                        blank++;
                        blankAt = blankAt == null ? new int[] {row, column} : blankAt;
                    }
                    case EMPTY_TEXT -> {
                        assertThat(text).as("cell %d/%d empty string", row, column).isEmpty();
                        emptyText++;
                        emptyTextAt = emptyTextAt == null ? new int[] {row, column} : emptyTextAt;
                    }
                    case SPACES -> {
                        assertThat(text).as("cell %d/%d spaces", row, column).isEqualTo("   ");
                        spaces++;
                        spacesAt = spacesAt == null ? new int[] {row, column} : spacesAt;
                    }
                }
            }
        }
        assertThat(blank).as("blank cells").isPositive();
        assertThat(emptyText).as("empty string cells").isPositive();
        assertThat(spaces).as("space only cells").isPositive();

        try (var read = org.apache.poi.ss.usermodel.WorkbookFactory.create(workbook.toFile())) {
            var sheet = read.getSheet(sheetName);
            assertThat(cellOf(sheet, blankAt)).as("a blank cell holds no cell at all").isNull();
            assertThat(cellOf(sheet, emptyTextAt).getStringCellValue()).isEmpty();
            assertThat(cellOf(sheet, spacesAt).getStringCellValue()).isEqualTo("   ");
        }
    }

    private static org.apache.poi.ss.usermodel.Cell cellOf(org.apache.poi.ss.usermodel.Sheet sheet,
            int[] at) {
        org.apache.poi.ss.usermodel.Row row = sheet.getRow(at[0] + 1);
        return row == null ? null : row.getCell(at[1]);
    }

    @Test
    void theMultiProductSheetHoldsSeveralParseableBlocks() throws IOException {
        int index = 3;
        RawTable table = ExcelTableReader.readSheet(workbook, index, 10_000);
        for (PositiveSampleGenerator.Block block : PositiveSampleGenerator.multiProductBlocks()) {
            List<String> headers = new ArrayList<>();
            for (int column = 0; column < block.columns().size(); column++) {
                headers.add(table.text(block.headerRow(), block.startColumn() + column).trim());
            }
            assertThat(headers).as("block headers on row %d", block.headerRow() + 1)
                    .containsExactlyElementsOf(block.columns().stream()
                            .map(PositiveSampleGenerator.Column::header).toList());
            for (int row = 0; row < block.rows(); row++) {
                int rowIndex = block.headerRow() + 1 + row;
                for (int column = 0; column < block.columns().size(); column++) {
                    PositiveSampleGenerator.Column spec = block.columns().get(column);
                    String text = table.text(rowIndex, block.startColumn() + column);
                    assertPositive(spec, text, "row " + (rowIndex + 1) + " / " + spec.header());
                }
            }
        }
    }

    @Test
    void theSamplesCarryALongAndAMultiLineRemark() throws IOException {
        List<String> remarks = remarks();

        assertThat(remarks).as("long remark of about a hundred characters")
                .anyMatch(value -> value.length() >= 90 && value.indexOf('\n') < 0);
        assertThat(remarks).as("multi line remark")
                .anyMatch(value -> value.lines().count() >= 3);
        assertThat(remarks).as("plain remark")
                .anyMatch(value -> value.contains(",") && value.contains("\""));
    }

    /** The remark column of the three sized sheets and of the CSV, in reading order. */
    private static List<String> remarks() throws IOException {
        List<String> remarks = new ArrayList<>();
        for (int index = 0; index < 3; index++) {
            String sheetName = sheetNames().get(index);
            List<PositiveSampleGenerator.Column> specs = PositiveSampleGenerator.sheetColumns(sheetName);
            RawTable table = ExcelTableReader.readSheet(workbook, index, 10_000);
            int column = columnOf(specs, "Remark");
            for (int row = 1; row < table.rowCount(); row++) {
                remarks.add(table.text(row, column));
            }
        }
        List<PositiveSampleGenerator.Column> csvColumns = PositiveSampleGenerator.csvColumns();
        int column = columnOf(csvColumns, "Remark");
        List<List<String>> rows = parseCsv(Files.readString(csv, StandardCharsets.UTF_8));
        for (int row = 1; row < rows.size(); row++) {
            remarks.add(rows.get(row).get(column));
        }
        return remarks;
    }

    private static int columnOf(List<PositiveSampleGenerator.Column> columns, String header) {
        for (int index = 0; index < columns.size(); index++) {
            if (header.equals(columns.get(index).header())) {
                return index;
            }
        }
        throw new IllegalArgumentException("The samples carry no " + header + " column");
    }

    @Test
    void theWorkbookCarriesFormulasOfSeveralKinds() throws IOException {
        Set<String> formulas = new LinkedHashSet<>();
        for (int index = 0; index < 3; index++) {
            RawTable table = ExcelTableReader.readSheet(workbook, index, 10_000);
            for (int row = 1; row < table.rowCount(); row++) {
                for (int column = 0; column < table.columnCount(); column++) {
                    String formula = table.row(row).formula(column);
                    if (formula != null) {
                        formulas.add(formula.replaceAll("\\d+", "#"));
                    }
                }
            }
        }
        assertThat(formulas).as("formula shapes").anyMatch(value -> value.matches("=[A-Z]+#"));
        assertThat(formulas).anyMatch(value -> value.contains("*"));
        assertThat(formulas).anyMatch(value -> value.startsWith("=SUM("));
        assertThat(formulas).anyMatch(value -> value.startsWith("=ROUND("));
        assertThat(formulas).anyMatch(value -> value.startsWith("=IF("));
        assertThat(formulas).anyMatch(value -> value.contains("&"));
        assertThat(formulas).anyMatch(value -> value.startsWith("=UPPER("));
        assertThat(formulas).anyMatch(value -> value.startsWith("=LEN("));
        assertThat(formulas).anyMatch(value -> value.startsWith("=AND("));
        assertThat(formulas).anyMatch(value -> value.equals("=TODAY()"));
        assertThat(formulas).anyMatch(value -> value.startsWith("=VLOOKUP("));
        assertThat(formulas).anyMatch(value -> value.startsWith("=INDEX(") && value.contains("MATCH("));
        assertThat(formulas).anyMatch(value -> value.startsWith("=CONCATENATE("));
        assertThat(formulas).anyMatch(value -> value.startsWith("=TEXT("));
        assertThat(formulas).anyMatch(value -> value.startsWith("=YEAR("));
        assertThat(formulas).anyMatch(value -> value.startsWith("=EOMONTH("));
        assertThat(formulas).as("nested IF")
                .anyMatch(value -> value.startsWith("=IF(") && value.indexOf("IF(") != value.lastIndexOf("IF("));
        assertThat(formulas).as("cross sheet reference")
                .anyMatch(value -> value.contains("'" + PositiveSampleGenerator.SMALL_SHEET + "'!"));
        assertThat(formulas).anyMatch(value -> value.startsWith("=COUNTIF("));
    }

    @Test
    void everyTypeIsSpelledInTheRequiredFormats() throws IOException {
        List<String> values = new ArrayList<>();
        for (int index = 0; index < 4; index++) {
            values.addAll(allTexts(index));
        }
        values.addAll(csvValues());

        assertThat(values).anyMatch(value -> value.matches("\\d{4}"));
        assertThat(values).as("signed integer").anyMatch(value -> value.matches("[+-]\\d+"));
        assertThat(values).as("thousands integer").anyMatch(value -> value.matches("\\d{1,3}(,\\d{3})+"));
        assertThat(values).as("plain decimal").anyMatch(value -> value.matches("\\d+\\.\\d{2,}"));
        assertThat(values).as("signed decimal").anyMatch(value -> value.matches("[+-]\\d+\\.\\d+"));
        assertThat(values).as("thousands decimal")
                .anyMatch(value -> value.matches("\\d{1,3}(,\\d{3})+\\.\\d{2}"));
        assertThat(values).as("iso date").anyMatch(value -> value.matches("\\d{4}-\\d{2}-\\d{2}"));
        assertThat(values).as("slash date").anyMatch(value -> value.matches("\\d{2}/\\d{2}/\\d{4}"));
        assertThat(values).as("second precision time").anyMatch(value -> value.matches("\\d{2}:\\d{2}:\\d{2}"));
        assertThat(values).as("millisecond time")
                .anyMatch(value -> value.matches("\\d{2}:\\d{2}:\\d{2}\\.\\d{3}"));
        assertThat(values).as("datetime with a space")
                .anyMatch(value -> value.matches("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}"));
        assertThat(values).as("iso datetime")
                .anyMatch(value -> value.matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}"));
        assertThat(values).as("boolean 0/1").anyMatch(value -> value.equals("0") || value.equals("1"));
        assertThat(values).contains("TRUE", "FALSE", "true", "false");
    }

    @Test
    void theCsvIsAMediumPositiveBlock() throws IOException {
        List<List<String>> rows = parseCsv(Files.readString(csv, StandardCharsets.UTF_8));
        assertThat(rows).hasSize(PositiveSampleGenerator.CSV_ROWS + 1);
        List<PositiveSampleGenerator.Column> columns = PositiveSampleGenerator.csvColumns();
        assertThat(columns).hasSize(PositiveSampleGenerator.CSV_COLUMNS);
        assertThat(rows.get(0)).containsExactlyElementsOf(columns.stream()
                .map(PositiveSampleGenerator.Column::header).toList());
        for (int row = 1; row < rows.size(); row++) {
            assertThat(rows.get(row)).as("row %d", row).hasSameSizeAs(columns);
            for (int column = 0; column < columns.size(); column++) {
                assertPositive(columns.get(column), rows.get(row).get(column),
                        "row " + row + " / " + columns.get(column).header());
            }
        }
        // the quoted formats survive a round trip
        assertThat(rows.get(1)).anyMatch(value -> value.contains(","));
        assertThat(rows.get(1)).anyMatch(value -> value.contains("\""));
    }

    // ------------------------------------------------------------------ helpers

    private static void assertBlock(org.apache.poi.ss.usermodel.Workbook read, String name, int columns,
            int rows) {
        var sheet = read.getSheet(name);
        assertThat(sheet).as(name).isNotNull();
        assertThat(sheet.getRow(0).getLastCellNum()).as(name + " columns").isEqualTo((short) columns);
        assertThat(sheet.getLastRowNum()).as(name + " last row index").isEqualTo(rows);
        List<PositiveSampleGenerator.Column> specs = PositiveSampleGenerator.sheetColumns(name);
        assertThat(specs).hasSize(columns).hasSize(columns);
        for (int column = 0; column < columns; column++) {
            assertThat(sheet.getRow(0).getCell(column).getStringCellValue())
                    .as(name + " header " + (column + 1)).isEqualTo(specs.get(column).header());
        }
    }

    /** Reads every data cell of one sized sheet: empty where the generator says so, else parseable. */
    private static List<String> assertSheetIsReadable(int sheetIndex) throws IOException {
        String name = sheetNames().get(sheetIndex);
        List<PositiveSampleGenerator.Column> specs = PositiveSampleGenerator.sheetColumns(name);
        PositiveSampleGenerator.Gap[][] gaps = PositiveSampleGenerator.gaps(name);
        RawTable table = ExcelTableReader.readSheet(workbook, sheetIndex, 10_000);
        assertThat(table.rowCount()).as(name + " rows").isEqualTo(gaps.length + 1);
        List<String> texts = new ArrayList<>();
        for (int row = 1; row < table.rowCount(); row++) {
            for (int column = 0; column < specs.size(); column++) {
                PositiveSampleGenerator.Column spec = specs.get(column);
                String text = table.text(row, column);
                String where = name + " row " + (row + 1) + " / " + spec.header();
                PositiveSampleGenerator.Gap gap = gaps[row - 1][column];
                if (gap != null) {
                    assertThat(text).as("%s must be empty (%s)", where, gap).isEqualTo(gap.raw());
                    continue;
                }
                assertThat(text).as("%s must not be empty", where).isNotBlank();
                assertThatCode(() -> FieldCodec.parse(fieldOf(spec, where), text))
                        .as("%s: '%s' must parse as %s", where, text, spec.type())
                        .doesNotThrowAnyException();
                texts.add(text);
            }
        }
        return texts;
    }

    private static List<String> allTexts(int sheetIndex) throws IOException {
        RawTable table = ExcelTableReader.readSheet(workbook, sheetIndex, 10_000);
        List<String> texts = new ArrayList<>();
        for (int row = 0; row < table.rowCount(); row++) {
            for (int column = 0; column < table.columnCount(); column++) {
                String text = table.text(row, column);
                if (!text.isEmpty()) {
                    texts.add(text);
                }
            }
        }
        return texts;
    }

    private static List<String> csvValues() throws IOException {
        List<String> values = new ArrayList<>();
        for (List<String> row : parseCsv(Files.readString(csv, StandardCharsets.UTF_8))) {
            values.addAll(row);
        }
        return values;
    }

    private static void assertPositive(PositiveSampleGenerator.Column spec, String text, String where) {
        assertThat(text).as("%s must not be empty", where).isNotBlank();
        assertThatCode(() -> FieldCodec.parse(fieldOf(spec, where), text))
                .as("%s: '%s' must parse as %s", where, text, spec.type()).doesNotThrowAnyException();
        assertThat(FieldCodec.parse(fieldOf(spec, where), text)).as("%s parsed value", where).isNotNull();
    }

    private static FieldDef fieldOf(PositiveSampleGenerator.Column spec, String where) {
        return FieldDef.of("f" + where.hashCode(), 1, spec.header(), List.of(), spec.type(),
                FieldRole.BUSINESS, true, false, spec.formatSpec(), null, 1);
    }

    private static List<String> sheetNames() throws IOException {
        try (var read = org.apache.poi.ss.usermodel.WorkbookFactory.create(workbook.toFile())) {
            return sheetNames(read);
        }
    }

    private static List<String> sheetNames(org.apache.poi.ss.usermodel.Workbook read) {
        List<String> names = new ArrayList<>();
        for (int index = 0; index < read.getNumberOfSheets(); index++) {
            names.add(read.getSheetName(index));
        }
        return names;
    }

    /** Minimal RFC 4180 reader: the samples quote values that carry a comma or a quote. */
    static List<List<String>> parseCsv(String text) {
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder value = new StringBuilder();
        boolean quoted = false;
        for (int index = 0; index < text.length(); index++) {
            char current = text.charAt(index);
            if (quoted) {
                if (current == '"' && index + 1 < text.length() && text.charAt(index + 1) == '"') {
                    value.append('"');
                    index++;
                } else if (current == '"') {
                    quoted = false;
                } else {
                    value.append(current);
                }
                continue;
            }
            switch (current) {
                case '"' -> quoted = true;
                case ',' -> {
                    row.add(value.toString());
                    value.setLength(0);
                }
                case '\n' -> {
                    row.add(value.toString());
                    value.setLength(0);
                    rows.add(List.copyOf(row));
                    row.clear();
                }
                case '\r' -> {
                    // line endings are normalized away
                }
                default -> value.append(current);
            }
        }
        if (value.length() > 0 || !row.isEmpty()) {
            row.add(value.toString());
            rows.add(List.copyOf(row));
        }
        return rows;
    }
}
