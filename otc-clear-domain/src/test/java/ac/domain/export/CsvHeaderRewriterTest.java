package ac.domain.export;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Rewriting the header record of a stored CSV: only the named columns are cleared. */
class CsvHeaderRewriterTest {

    @TempDir
    Path directory;

    private static CsvFormatOptions options(boolean quoteAll, boolean bom) {
        return new CsvFormatOptions(',', quoteAll, true, "\r\n", bom, ManagedColumnScope.ALL, true,
                List.of());
    }

    private Path write(String name, CsvFormatOptions options, List<String> headers, List<List<String>> rows)
            throws IOException {
        StringWriter writer = new StringWriter();
        CsvWriter.write(writer, options, headers, rows);
        Path file = directory.resolve(name);
        Files.writeString(file, writer.toString(), StandardCharsets.UTF_8);
        return file;
    }

    /** The replacement head followed by the untouched rest of the file. */
    private static String rewritten(Path file, CsvHeaderRewriter.Rewritten replacement) throws IOException {
        byte[] content = Files.readAllBytes(file);
        byte[] rest = java.util.Arrays.copyOfRange(content, replacement.restOffset(), content.length);
        byte[] combined = new byte[replacement.head().length + rest.length];
        System.arraycopy(replacement.head(), 0, combined, 0, replacement.head().length);
        System.arraycopy(rest, 0, combined, replacement.head().length, rest.length);
        return new String(combined, StandardCharsets.UTF_8);
    }

    @Test
    void clearsOnlyTheNamedHeaderNames() throws IOException {
        CsvFormatOptions format = options(false, false);
        Path file = write("blank.csv", format, List.of("$col1", "Trade Id", "$col3"),
                List.of(List.of("REF-1", "T-1", "aux-1")));

        CsvHeaderRewriter.Rewritten replacement = CsvHeaderRewriter.rewrite(file, format,
                List.of("$col1", "$col3"));

        assertThat(rewritten(file, replacement)).isEqualTo(",Trade Id,\r\nREF-1,T-1,aux-1\r\n");
    }

    @Test
    void keepsTheQuoteAllStyleAndTheByteOrderMark() throws IOException {
        CsvFormatOptions format = options(true, true);
        Path file = write("quoted.csv", format, List.of("$col1", "Trade Id"),
                List.of(List.of("REF-1", "T-1")));

        CsvHeaderRewriter.Rewritten replacement = CsvHeaderRewriter.rewrite(file, format, List.of("$col1"));

        String text = rewritten(file, replacement);
        assertThat(text).startsWith("\uFEFF");
        assertThat(text).isEqualTo("\uFEFF\"\",\"Trade Id\"\r\n\"REF-1\",\"T-1\"\r\n");
    }

    @Test
    void returnsNothingWhenNoHeaderNameIsNamedOrTheRecordIsNotOurs() throws IOException {
        CsvFormatOptions format = options(false, false);
        Path file = write("plain.csv", format, List.of("Trade Id", "Notional"),
                List.of(List.of("T-1", "100")));

        assertThat(CsvHeaderRewriter.rewrite(file, format, List.of("$col1"))).isNull();

        // a hand written file whose header record is not what the writer renders is left alone
        Path handWritten = directory.resolve("hand.csv");
        Files.writeString(handWritten, "\"$col1\",Trade Id\r\nREF-1,T-1\r\n", StandardCharsets.UTF_8);
        assertThat(CsvHeaderRewriter.rewrite(handWritten, format, List.of("$col1"))).isNull();
    }
}
