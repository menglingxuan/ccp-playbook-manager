package ac.domain.table;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Delimiter and record separator options of the delimited file reader. */
class CsvParseOptionsTest {

    @TempDir
    Path directory;

    private Path file(String name, String content) throws IOException {
        Path path = directory.resolve(name);
        Files.writeString(path, content, StandardCharsets.UTF_8);
        return path;
    }

    @Test
    void aChosenDelimiterWinsOverTheDetection() throws IOException {
        // the detection would count the commas inside the values and pick another column layout
        Path path = file("semicolon.csv", "Trade Ref;Remark\nTR-1;has, a comma\nTR-2;plain\n");

        RawTable chosen = CsvTableReader.readPreview(path, 10, "sheet", TableLimits.DEFAULT,
                CsvParseOptions.of(";", "AUTO"));

        assertThat(chosen.columnCount()).isEqualTo(2);
        assertThat(chosen.row(0).texts()).containsExactly("Trade Ref", "Remark");
        assertThat(chosen.row(1).texts()).containsExactly("TR-1", "has, a comma");
    }

    @Test
    void aFixedRecordSeparatorKeepsTheOtherLineBreakInTheCell() throws IOException {
        // records end with CRLF while the second value carries a lone LF, unquoted
        Path path = file("crlf.csv", "Ref,Note\r\nTR-1,first line\nsecond line\r\nTR-2,plain\r\n");

        RawTable detected = CsvTableReader.readPreview(path, 10, "sheet", TableLimits.DEFAULT);
        assertThat(detected.declaredRowCount()).isEqualTo(4);

        RawTable chosen = CsvTableReader.readPreview(path, 10, "sheet", TableLimits.DEFAULT,
                CsvParseOptions.of("AUTO", "CRLF"));
        assertThat(chosen.declaredRowCount()).isEqualTo(3);
        assertThat(chosen.row(0).texts()).containsExactly("Ref", "Note");
        assertThat(chosen.row(1).texts()).containsExactly("TR-1", "first line\nsecond line");
        assertThat(chosen.row(2).texts()).containsExactly("TR-2", "plain");
    }

    @Test
    void aQuotedRecordSeparatorNeverSplitsAnything() throws IOException {
        // the quoted cell holds a CRLF of its own: only the separator outside quotes ends a record
        Path path = file("quoted.csv", "Ref,Note\nTR-1,\"a\r\nb\"\nTR-2,plain\n");

        RawTable table = CsvTableReader.readPreview(path, 10, "sheet", TableLimits.DEFAULT,
                CsvParseOptions.of(",", "LF"));

        assertThat(table.declaredRowCount()).isEqualTo(3);
        assertThat(table.row(1).texts()).containsExactly("TR-1", "a\r\nb");
    }

    @Test
    void aDoubledQuoteStaysInsideTheValue() {
        assertThat(CsvTableReader.splitFields("a,\"say \"\"hi\"\"\",b", ','))
                .containsExactly("a", "say \"hi\"", "b");
        // a quoted value keeps the delimiter it holds, and an empty trailing field is kept
        assertThat(CsvTableReader.splitFields("a;\"x,y\";", ';'))
                .containsExactly("a", "x,y", "");
    }

    @Test
    void theBoundsFollowTheChosenOptions() throws IOException {
        Path path = file("bounds.csv", "Ref,Note\r\nTR-1,first line\nsecond line\r\nTR-2,plain\r\n");

        assertThat(CsvTableReader.bounds(path, TableLimits.DEFAULT, CsvParseOptions.of(",", "CRLF")))
                .containsExactly(3, 2);
        assertThat(CsvTableReader.bounds(path, TableLimits.DEFAULT, CsvParseOptions.of(",", "AUTO")))
                .containsExactly(4, 2);
    }

    @Test
    void theOptionsRejectUnsupportedTexts() {
        assertThat(catchThrowable(() -> CsvParseOptions.of("::", null)))
                .hasMessageContaining("Unsupported delimiter");
        assertThat(catchThrowable(() -> CsvParseOptions.of(",", "PIPE")))
                .hasMessageContaining("Unsupported line ending");
        assertThat(CsvParseOptions.of("", "").cacheKey()).isEqualTo(CsvParseOptions.DEFAULT.cacheKey());
    }
}
