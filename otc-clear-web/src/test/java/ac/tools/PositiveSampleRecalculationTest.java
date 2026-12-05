package ac.tools;

import static org.assertj.core.api.Assertions.assertThat;

import ac.domain.product.FieldDef;
import ac.domain.product.FieldRole;
import ac.domain.table.WorkbookRecalculator;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Recalculates the sample formulas the way export does.
 *
 * <p>Export writes the imported values back on the baseline sheet and evaluates every formula cell
 * again, so a formula that only worked on the spelling the generator cached (a text date, for
 * instance) fails exactly there — not while the file is created. The samples are the manual fixture
 * of that path, so they must come out of it without a single failure.
 */
class PositiveSampleRecalculationTest {

    @TempDir
    Path directory;

    @Test
    void everyFormulaOfTheSizedSheetsRecalculates() throws Exception {
        PositiveSampleGenerator.generate(directory);
        Path file = directory.resolve(PositiveSampleGenerator.WORKBOOK_FILE);
        try (Workbook workbook = WorkbookFactory.create(file.toFile(), null, false)) {
            List<String> sizes = List.of(PositiveSampleGenerator.SMALL_SHEET,
                    PositiveSampleGenerator.MEDIUM_SHEET, PositiveSampleGenerator.LARGE_SHEET);
            for (String sheetName : sizes) {
                WorkbookRecalculator.Result result = WorkbookRecalculator.recalculate(file, sheetName,
                        cases(workbook.getSheet(sheetName)));
                assertThat(result.warnings().stream().filter(warning -> warning.contains("could not be"))
                        .toList()).as("%s restore warnings", sheetName).isEmpty();
                assertThat(result.failed()).as("%s failed formulas: %s", sheetName, result.failures())
                        .isZero();
                assertThat(result.evaluated()).as("%s evaluated formulas", sheetName).isPositive();
            }
        }
    }

    /**
     * The rows and cells import would hand to the recalculator: one target per mapped cell, carrying
     * the cached value as canonical text and the formula text when the cell is a formula.
     */
    private static List<WorkbookRecalculator.CaseTarget> cases(Sheet sheet) {
        String name = sheet.getSheetName();
        List<PositiveSampleGenerator.Column> columns = PositiveSampleGenerator.sheetColumns(name);
        PositiveSampleGenerator.Gap[][] gaps = PositiveSampleGenerator.gaps(name);
        List<WorkbookRecalculator.CaseTarget> cases = new ArrayList<>();
        for (int rowIndex = 0; rowIndex < PositiveSampleGenerator.rowCountOf(name); rowIndex++) {
            Row row = sheet.getRow(rowIndex + 1);
            if (row == null) {
                continue;
            }
            List<WorkbookRecalculator.CellTarget> cells = new ArrayList<>();
            for (int columnIndex = 0; columnIndex < columns.size(); columnIndex++) {
                Cell cell = row.getCell(columnIndex);
                if (cell == null || gaps[rowIndex][columnIndex] != null) {
                    continue;
                }
                PositiveSampleGenerator.Column column = columns.get(columnIndex);
                String key = "f" + columnIndex;
                boolean formula = cell.getCellType() == CellType.FORMULA;
                cells.add(new WorkbookRecalculator.CellTarget(columnIndex + 1, key,
                        FieldDef.of(key, 1, column.header(), List.of(), column.type(), FieldRole.BUSINESS,
                                false, false, column.formatSpec(), null, 1),
                        text(cell), formula ? "=" + cell.getCellFormula() : null));
            }
            cases.add(new WorkbookRecalculator.CaseTarget("row-" + rowIndex, rowIndex + 2, cells));
        }
        return cases;
    }

    /** Cell text the way import reads it: the cached formula result, or the plain value. */
    private static String text(Cell cell) {
        CellType type = cell.getCellType() == CellType.FORMULA
                ? cell.getCachedFormulaResultType() : cell.getCellType();
        return switch (type) {
            case STRING -> cell.getStringCellValue();
            case NUMERIC -> DateUtil.isCellDateFormatted(cell)
                    ? DateUtil.getLocalDateTime(cell.getNumericCellValue()).toLocalDate().toString()
                    : cell.getNumericCellValue() == Math.rint(cell.getNumericCellValue())
                            ? String.valueOf((long) cell.getNumericCellValue())
                            : String.valueOf(cell.getNumericCellValue());
            case BOOLEAN -> cell.getBooleanCellValue() ? "TRUE" : "FALSE";
            default -> "";
        };
    }
}
