package ac.tools;

import static org.assertj.core.api.Assertions.assertThat;

import ac.domain.table.CsvTableReader;
import ac.domain.table.RawTable;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Guards the negative samples: the row and column counts they promise, the blank header names that
 * make them useful, and that no sheet carries a formula.
 */
class NegativeSampleTest {

    @TempDir
    static Path directory;

    private static Path emptyColsCsv;
    private static Path noHeadersCsv;
    private static Path workbookFile;

    @BeforeAll
    static void generate() throws IOException {
        NegativeSampleGenerator.generate(directory);
        emptyColsCsv = directory.resolve(NegativeSampleGenerator.EMPTY_COLS_CSV);
        noHeadersCsv = directory.resolve(NegativeSampleGenerator.NO_HEADERS_CSV);
        workbookFile = directory.resolve(NegativeSampleGenerator.WORKBOOK_FILE);
    }

    @Test
    void theEmptyColumnCsvCarriesBlankHeaderNamesWithValuesUnderThem() {
        RawTable table = CsvTableReader.read(emptyColsCsv, 100);
        assertThat(table.rowCount()).as("header row plus the data rows")
                .isEqualTo(NegativeSampleGenerator.EMPTY_COLS_CSV_ROWS + 1);
        assertThat(table.columnCount()).isEqualTo(NegativeSampleGenerator.EMPTY_COLS_HEADER.size());
        assertThat(table.headerTexts(0))
                .containsExactlyElementsOf(NegativeSampleGenerator.EMPTY_COLS_HEADER);
        for (int column : NegativeSampleGenerator.EMPTY_COLS_BLANKS) {
            String value = table.text(1, column);
            assertThat(value).as("value of the blank column " + (column + 1)).isNotBlank();
        }
        assertThat(table.text(1, 1)).isEqualTo("NEG-E-2026-0001");
        assertThat(table.text(NegativeSampleGenerator.EMPTY_COLS_CSV_ROWS, 1))
                .isEqualTo("NEG-E-2026-0030");
    }

    @Test
    void theEmptyColumnCsvLeavesEverySeventhCommentEmptySoItIsOptional() {
        RawTable table = CsvTableReader.read(emptyColsCsv, 100);
        int comment = NegativeSampleGenerator.EMPTY_COLS_HEADER.indexOf("Comment");
        List<String> empty = new ArrayList<>();
        for (int row = 1; row < table.rowCount(); row++) {
            if (table.text(row, comment).isBlank()) {
                empty.add(table.text(row, 1));
            }
        }
        assertThat(empty).as("rows without a comment").containsExactly(
                "NEG-E-2026-0007", "NEG-E-2026-0014", "NEG-E-2026-0021", "NEG-E-2026-0028");
    }

    @Test
    void theNoHeaderCsvStartsWithDataInEveryRow() {
        RawTable table = CsvTableReader.read(noHeadersCsv, 100);
        assertThat(table.rowCount()).isEqualTo(NegativeSampleGenerator.NO_HEADERS_CSV_ROWS);
        assertThat(table.columnCount()).isEqualTo(NegativeSampleGenerator.NO_HEADERS_COLUMNS);
        // the first row is data: nothing in the file looks like a row of column names
        assertThat(table.text(0, 0)).isEqualTo("NEG-N-2026-1001");
        assertThat(table.text(0, 1)).isEqualTo("2026-01-05");
        assertThat(table.text(table.rowCount() - 1, 0)).isEqualTo("NEG-N-2026-1066");
        for (int row = 0; row < table.rowCount(); row++) {
            assertThat(table.row(row).texts()).as("row " + (row + 1)).hasSize(5);
            assertThat(table.text(row, 0)).as("id of row " + (row + 1)).startsWith("NEG-N-");
        }
    }

    @Test
    void theWorkbookCarriesTheTwoNegativeSheets() throws IOException {
        try (Workbook book = WorkbookFactory.create(workbookFile.toFile())) {
            assertThat(sheetNames(book)).containsExactly(
                    NegativeSampleGenerator.EMPTY_COLS_SHEET, NegativeSampleGenerator.NO_HEADERS_SHEET);

            Sheet empty = book.getSheet(NegativeSampleGenerator.EMPTY_COLS_SHEET);
            assertThat(empty.getLastRowNum() + 1).as("header row plus the data rows")
                    .isEqualTo(NegativeSampleGenerator.EMPTY_COLS_SHEET_ROWS + 1);
            // the trailing blank name has no cell at all, so the header row is one column narrower
            // than the data rows — which is what keeps the last column out of the default range
            assertThat((int) empty.getRow(0).getLastCellNum()).isEqualTo(7);
            assertThat((int) empty.getRow(1).getLastCellNum())
                    .isEqualTo(NegativeSampleGenerator.EMPTY_COLS_HEADER.size());
            assertThat(blankHeaderColumns(empty.getRow(0))).containsExactly(0, 3, 5);
            Row first = empty.getRow(1);
            for (int column : NegativeSampleGenerator.EMPTY_COLS_BLANKS) {
                assertThat(cellText(first.getCell(column))).as("blank column " + (column + 1))
                        .isNotBlank();
            }

            Sheet none = book.getSheet(NegativeSampleGenerator.NO_HEADERS_SHEET);
            assertThat(none.getLastRowNum() + 1)
                    .isEqualTo(NegativeSampleGenerator.NO_HEADERS_SHEET_ROWS);
            assertThat((int) none.getRow(0).getLastCellNum())
                    .isEqualTo(NegativeSampleGenerator.NO_HEADERS_COLUMNS);
            assertThat(none.getRow(0).getCell(0).getStringCellValue()).isEqualTo("NEG-N-2026-1001");
            assertThat(none.getRow(NegativeSampleGenerator.NO_HEADERS_SHEET_ROWS - 1).getCell(0)
                    .getStringCellValue()).isEqualTo("NEG-N-2026-1045");
        }
    }

    @Test
    void neitherWorkbookSheetHoldsAFormula() throws IOException {
        try (Workbook book = WorkbookFactory.create(workbookFile.toFile())) {
            for (String name : sheetNames(book)) {
                Sheet sheet = book.getSheet(name);
                List<String> formulas = new ArrayList<>();
                for (Row row : sheet) {
                    for (Cell cell : row) {
                        if (cell.getCellType() == CellType.FORMULA) {
                            formulas.add(cell.getAddress().toString());
                        }
                    }
                }
                assertThat(formulas).as("formulas of " + name).isEmpty();
            }
        }
    }

    private static List<String> sheetNames(Workbook book) {
        List<String> names = new ArrayList<>();
        for (int index = 0; index < book.getNumberOfSheets(); index++) {
            names.add(book.getSheetName(index));
        }
        return names;
    }

    /** Zero based column indexes whose header cell is missing or blank. */
    private static List<Integer> blankHeaderColumns(Row header) {
        List<Integer> blanks = new ArrayList<>();
        for (int column = 0; column < header.getLastCellNum(); column++) {
            if (cellText(header.getCell(column)).isBlank()) {
                blanks.add(column);
            }
        }
        return blanks;
    }

    private static String cellText(Cell cell) {
        if (cell == null) {
            return "";
        }
        return CellType.STRING.equals(cell.getCellType()) ? cell.getStringCellValue()
                : cell.toString();
    }
}
