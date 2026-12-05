package ac.domain.table;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Custom preview columns: parsing of the request value and projection of a sheet. */
class ColumnSelectionTest {

    @Test
    void aBlankValueKeepsEveryColumn() {
        assertThat(ColumnSelection.parse(null)).isEqualTo(ColumnSelection.ALL);
        assertThat(ColumnSelection.parse("  ")).isEqualTo(ColumnSelection.ALL);
        assertThat(ColumnSelection.parse(" , ")).isEqualTo(ColumnSelection.ALL);
        assertThat(ColumnSelection.ALL.active()).isFalse();
        assertThat(ColumnSelection.ALL.cacheKey()).isEqualTo("all");
    }

    @Test
    void theNumbersAreOneBasedAndKeepTheirOrder() {
        ColumnSelection selection = ColumnSelection.parse("3,1,5");

        assertThat(selection.active()).isTrue();
        assertThat(selection.columns()).containsExactly(2, 0, 4);
        assertThat(selection.cacheKey()).isEqualTo("3,1,5");
    }

    @Test
    void aColumnListedTwiceKeepsItsFirstPosition() {
        assertThat(ColumnSelection.parse("2,1,2").columns()).containsExactly(1, 0);
    }

    @Test
    void unsupportedNumbersAreRejected() {
        assertThat(catchThrowable(() -> ColumnSelection.parse("1,x")))
                .hasMessageContaining("Unsupported column number 'x'");
        assertThat(catchThrowable(() -> ColumnSelection.parse("0")))
                .hasMessageContaining("Unsupported column number '0'");
    }

    @Test
    void theProjectionKeepsTheChosenColumnsInTheChosenOrder() {
        RawTable table = RawTable.builder("sheet")
                .addRow(RawRow.plain(new String[] {"Ref", "Note", "Amount"}))
                .addRow(RawRow.plain(new String[] {"TR-1", "first", "100"}))
                .build();

        RawTable projected = table.selectColumns(ColumnSelection.parse("3,1"));

        assertThat(projected.columnCount()).isEqualTo(2);
        assertThat(projected.declaredRowCount()).isEqualTo(2);
        assertThat(projected.headerTexts(0)).containsExactly("Amount", "Ref");
        assertThat(projected.row(1).texts()).containsExactly("100", "TR-1");
    }

    @Test
    void aColumnTheSheetDoesNotHaveBecomesBlank() {
        RawTable table = RawTable.builder("sheet")
                .addRow(RawRow.plain(new String[] {"Ref"}))
                .build();

        RawTable projected = table.selectColumns(ColumnSelection.parse("1,4"));

        assertThat(projected.columnCount()).isEqualTo(2);
        assertThat(projected.row(0).texts()).containsExactly("Ref", "");
    }

    @Test
    void theProjectionKeepsTheFormulaOfAChosenColumn() {
        RawTable table = RawTable.builder("sheet")
                .addRow(new RawRow(new String[] {"Ref", "100"},
                        new String[] {null, "=50*2"}, new String[] {null, null}))
                .build();

        RawTable projected = table.selectColumns(ColumnSelection.parse("2"));

        assertThat(projected.row(0).formula(0)).isEqualTo("=50*2");
        assertThat(projected.row(0).text(0)).isEqualTo("100");
    }

    @Test
    void aMissingSelectionReturnsTheTableItself() {
        RawTable table = RawTable.builder("sheet")
                .addRow(RawRow.plain(new String[] {"Ref", "Note"}))
                .build();

        assertThat(table.selectColumns(ColumnSelection.ALL)).isSameAs(table);
        assertThat(table.selectColumns(null)).isSameAs(table);
        assertThat(table.selectColumns(ColumnSelection.of(List.of()))).isSameAs(table);
    }
}
