package ac.domain.export;

import ac.domain.table.CsvParseOptions;
import ac.domain.table.CsvTableReader;
import ac.domain.table.RawTable;
import ac.domain.table.TableLimits;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;

/**
 * Rewrites the header record of a stored CSV without touching the rest of the file.
 *
 * <p>A blank column is exported under the numbered name the product definition gives it, which is
 * what the browser, the diff panels and the field lists need. The file a user downloads should look
 * like the file the data came from, so the header names of those columns are cleared again in the
 * download stream. Everything else stays byte identical: only the first record is replaced, and the
 * data records are streamed straight from the stored file.
 */
public final class CsvHeaderRewriter {

    /** UTF-8 byte order mark a stored file may start with. */
    private static final byte[] BOM = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};

    private CsvHeaderRewriter() {
    }

    /**
     * Replacement header record of one download.
     *
     * @param head       bytes that take the place of the stored header record, byte order mark included
     * @param restOffset offset in the stored file where the data records start
     */
    public record Rewritten(byte[] head, int restOffset) {
    }

    /**
     * Clears the given column names in the header record of a stored CSV file.
     *
     * <p>The stored record is expected to be exactly what the writer renders for the column names the
     * file holds; when it is not (a file written by an older release or edited by hand), nothing is
     * rewritten and the caller streams the file unchanged.
     *
     * @param file         stored CSV file
     * @param options      options the file was written with: delimiter, quoting, record separator, BOM
     * @param blankHeaders header texts to write as an empty field
     * @return the replacement header record, {@code null} when the file carries none of the names or
     *         its header record cannot be replaced safely
     * @throws IOException when the file cannot be read
     */
    public static Rewritten rewrite(Path file, CsvFormatOptions options, Collection<String> blankHeaders)
            throws IOException {
        if (blankHeaders == null || blankHeaders.isEmpty()) {
            return null;
        }
        List<String> headers = headerCells(file, options);
        if (headers.isEmpty()) {
            return null;
        }
        List<String> cleared = new ArrayList<>(headers.size());
        boolean changed = false;
        for (String header : headers) {
            boolean blank = header != null && blankHeaders.contains(header);
            cleared.add(blank ? "" : header);
            changed |= blank;
        }
        if (!changed) {
            return null;
        }
        byte[] bom = options.bom() ? BOM : new byte[0];
        byte[] stored = CsvWriter.record(options, headers).getBytes(StandardCharsets.UTF_8);
        if (!storedHeaderMatches(file, bom.length, stored)) {
            return null;
        }
        byte[] record = CsvWriter.record(options, cleared).getBytes(StandardCharsets.UTF_8);
        byte[] head = new byte[bom.length + record.length];
        System.arraycopy(bom, 0, head, 0, bom.length);
        System.arraycopy(record, 0, head, bom.length, record.length);
        return new Rewritten(head, bom.length + stored.length);
    }

    /** Column names of the first record of the file, empty when the file has no record at all. */
    private static List<String> headerCells(Path file, CsvFormatOptions options) {
        CsvParseOptions parse = CsvParseOptions.of(String.valueOf(options.delimiter()),
                options.lineEnding());
        RawTable table = CsvTableReader.readLimited(file, 1, TableLimits.DEFAULT, parse);
        if (table.rowCount() == 0) {
            return List.of();
        }
        return table.headerTexts(0);
    }

    /** True when the file carries exactly the header record the writer renders for those cells. */
    private static boolean storedHeaderMatches(Path file, int offset, byte[] expected) throws IOException {
        long size = Files.size(file);
        if (size < offset + expected.length) {
            return false;
        }
        byte[] actual = new byte[expected.length];
        try (InputStream in = Files.newInputStream(file)) {
            in.skipNBytes(offset);
            int read = in.readNBytes(actual, 0, actual.length);
            return read == actual.length && Arrays.equals(actual, expected);
        }
    }
}
