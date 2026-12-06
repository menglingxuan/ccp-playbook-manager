package ac.domain.table;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;

/**
 * Reads a delimited text file into a {@link RawTable}. The delimiter is detected from the first
 * records so that both comma and semicolon exports work without extra configuration.
 */
public final class CsvTableReader {

    private static final char[] CANDIDATES = {',', ';', '\t', '|'};

    private CsvTableReader() {
    }

    public static RawTable read(Path file, int maxRows) {
        return read(file, maxRows, null);
    }

    /**
     * Reads a delimited file.
     *
     * @param file      source file
     * @param maxRows   maximum number of rows
     * @param sheetName logical sheet name; when {@code null} the file name is used
     */
    public static RawTable read(Path file, int maxRows, String sheetName) {
        return read(file, maxRows, sheetName, TableLimits.DEFAULT);
    }

    /** Reads a delimited file with explicit size guards. */
    public static RawTable read(Path file, int maxRows, String sheetName, TableLimits limits) {
        return read(file, maxRows, sheetName, limits, true);
    }

    /**
     * Reads at most {@code maxRows} rows of a delimited file and silently drops the rest.
     *
     * <p>Used for previews, where a truncated result is expected instead of an error.
     *
     * @param file    source file
     * @param maxRows maximum number of rows to keep
     * @return table with at most {@code maxRows} rows
     */
    public static RawTable readLimited(Path file, int maxRows) {
        return read(file, maxRows, null, TableLimits.DEFAULT, false);
    }

    /** Truncating read with explicit size guards. */
    public static RawTable readLimited(Path file, int maxRows, TableLimits limits) {
        return read(file, maxRows, null, limits, false);
    }

    /**
     * Reads a preview of a delimited file: only the first {@code keepRows} rows are kept, the record
     * count of the whole file is reported through {@link RawTable#declaredRowCount()}.
     *
     * <p>The file is streamed, so a large export never has to fit into memory for a preview.
     */
    public static RawTable readPreview(Path file, int keepRows, String sheetName, TableLimits limits) {
        return read(file, keepRows, sheetName, limits, false);
    }

    private static RawTable read(Path file, int maxRows, String sheetName, TableLimits limits,
            boolean failOnOverflow) {
        return readWindow(file, 0, maxRows, sheetName, limits, failOnOverflow, CsvParseOptions.DEFAULT);
    }

    /**
     * Reads one window of a delimited file: the first {@code skipRows} records are consumed and
     * dropped, the next {@code keepRows} are returned.
     *
     * <p>Used by the wizard pager: it can walk the whole file while only one page is in memory. The
     * record count of the whole file is still reported through {@link RawTable#declaredRowCount()}.
     */
    public static RawTable readPage(Path file, int skipRows, int keepRows, String sheetName,
            TableLimits limits) {
        return readPage(file, skipRows, keepRows, sheetName, limits, CsvParseOptions.DEFAULT);
    }

    /** Window read with explicit delimiter and record separator. */
    public static RawTable readPage(Path file, int skipRows, int keepRows, String sheetName,
            TableLimits limits, CsvParseOptions options) {
        return readWindow(file, Math.max(skipRows, 0), keepRows, sheetName, limits, false,
                options == null ? CsvParseOptions.DEFAULT : options);
    }

    /** Preview read with explicit delimiter and record separator. */
    public static RawTable readPreview(Path file, int keepRows, String sheetName, TableLimits limits,
            CsvParseOptions options) {
        return readWindow(file, 0, keepRows, sheetName, limits, false,
                options == null ? CsvParseOptions.DEFAULT : options);
    }

    /** Truncating read with explicit delimiter and record separator. */
    public static RawTable readLimited(Path file, int maxRows, TableLimits limits,
            CsvParseOptions options) {
        return readWindow(file, 0, maxRows, null, limits, false,
                options == null ? CsvParseOptions.DEFAULT : options);
    }

    /** Full read with explicit delimiter and record separator; overflow is an error. */
    public static RawTable read(Path file, int maxRows, String sheetName, TableLimits limits,
            CsvParseOptions options) {
        return readWindow(file, 0, maxRows, sheetName, limits, true,
                options == null ? CsvParseOptions.DEFAULT : options);
    }

    /** Visitor of one record of a delimited file, called in file order. */
    @FunctionalInterface
    public interface RowVisitor {

        /**
         * @param rowNumber one based record number, so the header row is {@code 1}
         * @param row       cells of the record
         * @return {@code false} to stop walking, which is how a caller that already has what it needs
         *         avoids reading the rest of a large file
         */
        boolean visit(int rowNumber, RawRow row);
    }

    /**
     * Walks the records of a delimited file without keeping them.
     *
     * <p>Used to filter and count a stored file in one pass: the rows are handed to the visitor and
     * dropped, so even a file of a hundred thousand rows costs one row of memory. The delimiter and the
     * record separator follow the given options, exactly like {@link #readPage}; the size guards are the
     * ones of the tabular reads.
     *
     * @param file    source file
     * @param options delimiter and record separator the file was written with
     * @param limits  size guards of the file
     * @param visitor callback of every record, header row included
     * @return number of records visited
     * @throws TableReadException when the file is missing, cannot be read or breaks a guard
     */
    public static int walk(Path file, CsvParseOptions options, TableLimits limits, RowVisitor visitor) {
        if (file == null || !Files.isRegularFile(file)) {
            throw new TableReadException("The source file is no longer available");
        }
        CsvParseOptions parse = options == null ? CsvParseOptions.DEFAULT : options;
        TableLimits guards = limits == null ? TableLimits.DEFAULT : limits;
        String name = sheetName(file);
        Charset charset = CharsetDetector.detect(file);
        try (BufferedReader reader = open(file, charset)) {
            char delimiter = parse.delimiter() == null
                    ? detectDelimiter(readHead(file, charset)) : parse.delimiter();
            if (parse.fixedLineEnding()) {
                StringBuilder buffer = new StringBuilder();
                String record;
                int records = 0;
                while ((record = nextRecord(reader, parse.separator(), buffer)) != null) {
                    records++;
                    String[] texts = splitFields(record, delimiter);
                    check(name, records, texts, guards);
                    if (!visitor.visit(records, RawRow.plain(texts))) {
                        break;
                    }
                }
                return records;
            }
            CSVFormat format = CSVFormat.Builder.create()
                    .setDelimiter(delimiter)
                    .setQuote('"')
                    .setIgnoreSurroundingSpaces(false)
                    .setAllowMissingColumnNames(true)
                    .setRecordSeparator('\n')
                    .get();
            int records = 0;
            try (CSVParser parser = CSVParser.parse(reader, format)) {
                for (CSVRecord record : parser) {
                    records++;
                    guards.checkColumns(name, records, record.size());
                    String[] texts = new String[record.size()];
                    for (int column = 0; column < record.size(); column++) {
                        texts[column] = record.get(column);
                        guards.checkCell(name, records, column + 1, texts[column]);
                    }
                    if (!visitor.visit(records, RawRow.plain(texts))) {
                        break;
                    }
                }
            }
            return records;
        } catch (IOException e) {
            throw new TableReadException("Cannot read the delimited file: " + e.getMessage(), e);
        } catch (java.io.UncheckedIOException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            throw new TableReadException("Cannot parse CSV content: " + cause.getMessage(), cause);
        }
    }

    /** Applies the width and cell guards of one already split record. */
    private static void check(String sheetName, int rowNumber, String[] texts, TableLimits limits) {
        limits.checkColumns(sheetName, rowNumber, texts.length);
        for (int column = 0; column < texts.length; column++) {
            limits.checkCell(sheetName, rowNumber, column + 1, texts[column]);
        }
    }

    private static RawTable readWindow(Path file, int skipRows, int keepRows, String sheetName,
            TableLimits limits, boolean failOnOverflow) {
        return readWindow(file, skipRows, keepRows, sheetName, limits, failOnOverflow,
                CsvParseOptions.DEFAULT);
    }

    private static RawTable readWindow(Path file, int skipRows, int keepRows, String sheetName,
            TableLimits limits, boolean failOnOverflow, CsvParseOptions options) {
        if (file == null || !Files.isRegularFile(file)) {
            throw new TableReadException("The source file is no longer available");
        }
        TableLimits guards = limits == null ? TableLimits.DEFAULT : limits;
        Charset charset = CharsetDetector.detect(file);
        String name = sheetName == null || sheetName.isBlank() ? sheetName(file) : sheetName;
        try (BufferedReader reader = open(file, charset)) {
            char delimiter = options.delimiter() == null
                    ? detectDelimiter(readHead(file, charset)) : options.delimiter();
            return parseReader(reader, delimiter, name, skipRows, keepRows, guards, failOnOverflow,
                    options.separator());
        } catch (IOException e) {
            throw new TableReadException("Cannot read the delimited file: " + e.getMessage(), e);
        }
    }

    /**
     * Row count and width of a delimited file, streamed without keeping the cells.
     *
     * <p>Used to resolve the last data row and the last column of a file: a delimited file has no
     * index, so the records have to be walked once, but nothing is materialised on the way.
     *
     * @return {@code [rows, columns]}, both zero for an empty file
     */
    public static int[] bounds(Path file, TableLimits limits) {
        return bounds(file, limits, CsvParseOptions.DEFAULT);
    }

    /** Bounds with explicit delimiter and record separator, so the window matches the parsing. */
    public static int[] bounds(Path file, TableLimits limits, CsvParseOptions options) {
        if (file == null || !Files.isRegularFile(file)) {
            throw new TableReadException("The source file is no longer available");
        }
        CsvParseOptions parse = options == null ? CsvParseOptions.DEFAULT : options;
        TableLimits guards = limits == null ? TableLimits.DEFAULT : limits;
        Charset charset = CharsetDetector.detect(file);
        try (BufferedReader reader = open(file, charset)) {
            char delimiter = parse.delimiter() == null
                    ? detectDelimiter(readHead(file, charset)) : parse.delimiter();
            CSVFormat format = CSVFormat.Builder.create()
                    .setDelimiter(delimiter)
                    .setQuote('"')
                    .setIgnoreSurroundingSpaces(false)
                    .setAllowMissingColumnNames(true)
                    .setRecordSeparator('\n')
                    .get();
            if (parse.fixedLineEnding()) {
                int[] size = new int[]{0, 0};
                StringBuilder buffer = new StringBuilder();
                String record;
                while ((record = nextRecord(reader, parse.separator(), buffer)) != null) {
                    size[0]++;
                    int columns = splitFields(record, delimiter).length;
                    size[1] = Math.max(size[1], columns);
                    guards.checkColumns(sheetName(file), size[0], columns);
                }
                return size;
            }
            try (CSVParser parser = CSVParser.parse(reader, format)) {
                int records = 0;
                int columns = 0;
                for (CSVRecord record : parser) {
                    records++;
                    columns = Math.max(columns, record.size());
                    guards.checkColumns(sheetName(file), records, record.size());
                }
                return new int[]{records, columns};
            }
        } catch (IOException e) {
            throw new TableReadException("Cannot read the delimited file: " + e.getMessage(), e);
        } catch (java.io.UncheckedIOException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            throw new TableReadException("Cannot parse CSV content: " + cause.getMessage(), cause);
        }
    }

    public static RawTable parse(String content, char delimiter, String sheetName, int maxRows) {
        return parse(content, delimiter, sheetName, maxRows, TableLimits.DEFAULT, true);
    }

    private static RawTable parse(String content, char delimiter, String sheetName, int maxRows,
            TableLimits limits, boolean failOnOverflow) {
        String text = content != null && !content.isEmpty() && content.charAt(0) == '\uFEFF'
                ? content.substring(1) : content;
        try (BufferedReader reader = new BufferedReader(new StringReader(text == null ? "" : text))) {
            return parseReader(reader, delimiter, sheetName, 0, maxRows,
                    limits == null ? TableLimits.DEFAULT : limits, failOnOverflow);
        } catch (IOException e) {
            throw new TableReadException("Cannot parse the delimited content: " + e.getMessage(), e);
        }
    }

    private static RawTable parseReader(BufferedReader reader, char delimiter, String sheetName,
            int skipRows, int keepRows, TableLimits limits, boolean failOnOverflow) {
        return parseReader(reader, delimiter, sheetName, skipRows, keepRows, limits, failOnOverflow,
                null);
    }

    /**
     * Parses one reader into rows.
     *
     * @param separator record separator to split at; {@code null} lets the CSV parser decide, which is
     *                  the fast streaming path and what every file written by this application uses
     */
    private static RawTable parseReader(BufferedReader reader, char delimiter, String sheetName,
            int skipRows, int keepRows, TableLimits limits, boolean failOnOverflow, String separator) {
        CSVFormat format = CSVFormat.Builder.create()
                .setDelimiter(delimiter)
                .setQuote('"')
                .setIgnoreSurroundingSpaces(false)
                .setAllowMissingColumnNames(true)
                .setRecordSeparator('\n')
                .get();
        if (separator != null) {
            return parseWithSeparator(reader, delimiter, separator, sheetName, skipRows, keepRows,
                    limits, failOnOverflow);
        }
        try (CSVParser parser = CSVParser.parse(reader, format)) {
            RawTable.Builder builder = RawTable.builder(sheetName);
            int records = 0;
            int kept = 0;
            for (CSVRecord record : parser) {
                records++;
                if (records <= skipRows) {
                    continue;
                }
                if (kept >= keepRows) {
                    if (failOnOverflow) {
                        throw new TableReadException(
                                "File has more than " + (skipRows + keepRows) + " rows");
                    }
                    // keep counting so the caller still sees the real row number
                    continue;
                }
                limits.checkColumns(sheetName, records, record.size());
                String[] texts = new String[record.size()];
                for (int column = 0; column < record.size(); column++) {
                    texts[column] = record.get(column);
                    limits.checkCell(sheetName, records, column + 1, texts[column]);
                }
                builder.addRow(RawRow.plain(texts));
                kept++;
            }
            return builder.declaredRowCount(records).build();
        } catch (IOException e) {
            throw new TableReadException("Cannot parse CSV content: " + e.getMessage(), e);
        } catch (java.io.UncheckedIOException e) {
            // iterating the parser rethrows malformed quoting as an unchecked wrapper; that is a
            // file problem, not a server failure, so it has to surface as an invalid request
            Throwable cause = e.getCause() == null ? e : e.getCause();
            throw new TableReadException("Cannot parse CSV content: " + cause.getMessage(), cause);
        }
    }

    /**
     * Parses a file whose record separator is fixed: only that separator ends a record, so a line
     * break of the other kind stays inside the cell. The record is then split into fields here, because
     * the CSV parser would treat that line break as the end of the record.
     */
    private static RawTable parseWithSeparator(BufferedReader reader, char delimiter,
            String separator, String sheetName, int skipRows, int keepRows, TableLimits limits,
            boolean failOnOverflow) {
        RawTable.Builder builder = RawTable.builder(sheetName);
        StringBuilder buffer = new StringBuilder();
        int records = 0;
        int kept = 0;
        try {
            String record;
            while ((record = nextRecord(reader, separator, buffer)) != null) {
                records++;
                if (records <= skipRows) {
                    continue;
                }
                if (kept >= keepRows) {
                    if (failOnOverflow) {
                        throw new TableReadException(
                                "File has more than " + (skipRows + keepRows) + " rows");
                    }
                    continue;
                }
                String[] texts = splitFields(record, delimiter);
                limits.checkColumns(sheetName, records, texts.length);
                for (int column = 0; column < texts.length; column++) {
                    limits.checkCell(sheetName, records, column + 1, texts[column]);
                }
                builder.addRow(RawRow.plain(texts));
                kept++;
            }
            return builder.declaredRowCount(records).build();
        } catch (IOException e) {
            throw new TableReadException("Cannot parse CSV content: " + e.getMessage(), e);
        }
    }

    /**
     * Splits one record at the delimiter, honouring double quotes and their {@code ""} escape.
     *
     * <p>The quote characters themselves are not part of the value, so a quoted cell keeps whatever it
     * holds, including the delimiter and line breaks of the other kind.
     */
    static String[] splitFields(String record, char delimiter) {
        List<String> fields = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean quoted = false;
        for (int index = 0; index < record.length(); index++) {
            char c = record.charAt(index);
            if (c == '"') {
                if (quoted && index + 1 < record.length() && record.charAt(index + 1) == '"') {
                    field.append('"');
                    index++;
                    continue;
                }
                quoted = !quoted;
                continue;
            }
            if (c == delimiter && !quoted) {
                fields.add(field.toString());
                field.setLength(0);
                continue;
            }
            field.append(c);
        }
        fields.add(field.toString());
        return fields.toArray(String[]::new);
    }

    /**
     * Reads the next record, ending it only at {@code separator} seen outside double quotes.
     *
     * <p>A {@code CR} left in front of a {@code LF} separator (and the other way round) is dropped, so
     * choosing {@code LF} for a {@code CRLF} file still reads the values without a stray carriage
     * return, while a line break of the other kind inside a cell is kept.
     *
     * @return record text without its separator, {@code null} at the end of the stream
     */
    private static String nextRecord(BufferedReader reader, String separator, StringBuilder buffer)
            throws IOException {
        buffer.setLength(0);
        boolean quoted = false;
        while (true) {
            int read = reader.read();
            if (read < 0) {
                return buffer.isEmpty() ? null : buffer.toString();
            }
            char c = (char) read;
            if (c == '"') {
                // a doubled quote is part of the value; toggling twice leaves the state unchanged
                quoted = !quoted;
                buffer.append(c);
                continue;
            }
            if (!quoted && startsWith(reader, separator, c)) {
                return trimRemnant(buffer, separator);
            }
            buffer.append(c);
        }
    }

    /** True when {@code first} plus the following characters spell the separator. */
    private static boolean startsWith(BufferedReader reader, String separator, char first)
            throws IOException {
        if (separator.charAt(0) != first) {
            return false;
        }
        if (separator.length() == 1) {
            return true;
        }
        reader.mark(separator.length());
        StringBuilder seen = new StringBuilder().append(first);
        for (int index = 1; index < separator.length(); index++) {
            int read = reader.read();
            if (read < 0) {
                reader.reset();
                return false;
            }
            seen.append((char) read);
        }
        if (seen.toString().equals(separator)) {
            return true;
        }
        reader.reset();
        return false;
    }

    /** Drops the newline that belongs to the separator but has the other kind. */
    private static String trimRemnant(StringBuilder buffer, String separator) {
        if (buffer.isEmpty()) {
            return "";
        }
        char last = buffer.charAt(buffer.length() - 1);
        if (("\n".equals(separator) && last == '\r') || ("\r".equals(separator) && last == '\n')) {
            buffer.setLength(buffer.length() - 1);
        }
        return buffer.toString();
    }

    /** Opens the file and skips a leading byte order mark. */
    private static BufferedReader open(Path file, Charset charset) throws IOException {
        BufferedReader reader = Files.newBufferedReader(file, charset);
        reader.mark(1);
        int first = reader.read();
        if (first >= 0 && first != '\uFEFF') {
            reader.reset();
        }
        return reader;
    }

    /** First characters of the file, used for delimiter detection only. */
    private static String readHead(Path file, Charset charset) {
        StringBuilder head = new StringBuilder(4096);
        try (BufferedReader reader = open(file, charset)) {
            char[] buffer = new char[4096];
            int read;
            while (head.length() < 8192 && (read = reader.read(buffer)) > 0) {
                head.append(buffer, 0, read);
            }
        } catch (IOException e) {
            return "";
        }
        return head.toString();
    }

    static char detectDelimiter(String content) {
        List<String> lines = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new StringReader(content))) {
            String line;
            while ((line = reader.readLine()) != null && lines.size() < 5) {
                if (!line.isBlank()) {
                    lines.add(line);
                }
            }
        } catch (IOException e) {
            return ',';
        }
        if (lines.isEmpty()) {
            return ',';
        }
        char best = ',';
        int bestScore = 0;
        for (char candidate : CANDIDATES) {
            int minimum = Integer.MAX_VALUE;
            int total = 0;
            for (String line : lines) {
                int count = countOutsideQuotes(line, candidate);
                minimum = Math.min(minimum, count);
                total += count;
            }
            int score = minimum > 0 ? minimum * 100 + total : total;
            if (score > bestScore) {
                bestScore = score;
                best = candidate;
            }
        }
        return best;
    }

    private static int countOutsideQuotes(String line, char candidate) {
        int count = 0;
        boolean quoted = false;
        for (int index = 0; index < line.length(); index++) {
            char c = line.charAt(index);
            if (c == '"') {
                quoted = !quoted;
            } else if (c == candidate && !quoted) {
                count++;
            }
        }
        return count;
    }

    private static String sheetName(Path file) {
        String name = file.getFileName().toString();
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }
}
