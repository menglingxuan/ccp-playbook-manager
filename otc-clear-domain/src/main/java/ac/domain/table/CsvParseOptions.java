package ac.domain.table;

import ac.domain.export.CsvFormatOptions;
import java.util.Locale;

/**
 * How a delimited file is split into records and fields.
 *
 * <p>Both parts are optional: without a delimiter the reader keeps detecting the most likely one
 * (comma, semicolon, tab or pipe) from the first records, and without a line ending it accepts
 * {@code CRLF}, {@code LF} and {@code CR} as record separators. Fixing the line ending is what makes a
 * file readable when a cell carries a line break of the other kind without quoting: the chosen
 * separator ends a record, every other line break stays inside the cell.
 *
 * @param delimiter  field separator, {@code null} to detect it
 * @param lineEnding record separator, {@code null} to accept any of {@code CRLF} / {@code LF} / {@code CR}
 */
public record CsvParseOptions(Character delimiter, String lineEnding) {

    /** Detect both, which is what a file written by this application needs. */
    public static final CsvParseOptions DEFAULT = new CsvParseOptions(null, null);

    public CsvParseOptions {
        lineEnding = normalizeLineEnding(lineEnding);
    }

    /**
     * Builds the options from the texts a client sends.
     *
     * @param delimiter  empty or {@code AUTO} to detect, otherwise {@code ,} {@code ;} {@code \t} or {@code |}
     * @param lineEnding empty or {@code AUTO} to accept any, otherwise {@code CRLF} / {@code LF} / {@code CR}
     * @throws IllegalArgumentException when a text names no supported value
     */
    public static CsvParseOptions of(String delimiter, String lineEnding) {
        Character parsed = delimiter == null || delimiter.isBlank() || "AUTO".equalsIgnoreCase(delimiter.trim())
                ? null : CsvFormatOptions.parseDelimiter(delimiter.trim());
        return new CsvParseOptions(parsed, lineEnding);
    }

    /** The record separator to split at, {@code null} when every line break ends a record. */
    public String separator() {
        return lineEnding;
    }

    /** True when the reader has to split the records itself instead of letting the CSV parser do it. */
    public boolean fixedLineEnding() {
        return lineEnding != null;
    }

    /** Part of a cache key, so two parses of the same upload never share an entry. */
    public String cacheKey() {
        return (delimiter == null ? "auto" : "d" + (int) delimiter.charValue())
                + "-" + (lineEnding == null ? "auto" : Integer.toHexString(lineEnding.hashCode()));
    }

    /** Accepts {@code AUTO}, {@code CRLF}, {@code LF}, {@code CR} and the separators themselves. */
    private static String normalizeLineEnding(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String text = value.trim();
        return switch (text.toUpperCase(Locale.ROOT)) {
            case "AUTO" -> null;
            case "CRLF", "\\R\\N" -> "\r\n";
            case "LF", "\\N" -> "\n";
            case "CR", "\\R" -> "\r";
            case "\r\n" -> "\r\n";
            case "\n" -> "\n";
            case "\r" -> "\r";
            default -> throw new IllegalArgumentException("Unsupported line ending: " + value);
        };
    }
}
