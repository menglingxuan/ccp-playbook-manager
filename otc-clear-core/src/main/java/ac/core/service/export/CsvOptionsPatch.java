package ac.core.service.export;

import ac.domain.export.CsvFormatOptions;
import ac.domain.export.ManagedColumnScope;
import java.util.List;
import java.util.Locale;

/**
 * CSV options as sent by a client.
 *
 * <p>Every field is optional: absent fields fall back to the stored tenant defaults, so a partial
 * payload can never produce a file with a NUL delimiter, a missing header row or a broken record
 * separator.
 *
 * @param delimiter      field separator, {@code ","}, {@code ";"}, {@code "TAB"}, {@code "|"} or a
 *                       single character
 * @param quoteAll       quote every field
 * @param includeHeader  write the header row
 * @param lineEnding     {@code "\n"} / {@code "LF"} or {@code "\r\n"} / {@code "CRLF"}
 * @param bom            write a UTF-8 byte order mark
 * @param managedColumns column scope: {@code ALL}, {@code MANAGED}, {@code BUSINESS} or {@code CUSTOM}
 *                       (the values of the previous releases, {@code NONE} and {@code KNOWN}, still parse
 *                       as {@code BUSINESS})
 * @param formulaAsValue export the cached value instead of the formula text
 * @param columns        ordered field keys of {@code CUSTOM}, ignored for the other scopes
 * @param blankHeaders   true (the default) when the numbered names of the blank columns are cleared
 *                       again on download, false to keep them in the downloaded file
 */
public record CsvOptionsPatch(String delimiter, Boolean quoteAll, Boolean includeHeader,
        String lineEnding, Boolean bom, String managedColumns, Boolean formulaAsValue,
        List<String> columns, Boolean blankHeaders) {

    /** Patch without the blank column option, which defaults to enabled. */
    public CsvOptionsPatch(String delimiter, Boolean quoteAll, Boolean includeHeader,
            String lineEnding, Boolean bom, String managedColumns, Boolean formulaAsValue,
            List<String> columns) {
        this(delimiter, quoteAll, includeHeader, lineEnding, bom, managedColumns, formulaAsValue,
                columns, null);
    }

    /** True when the remembered names of the blank columns are cleared again on download. */
    public boolean blankHeadersEnabled() {
        return blankHeaders == null || blankHeaders;
    }

    /** Resolves this patch against the stored defaults. */
    public CsvFormatOptions merge(CsvFormatOptions defaults) {
        CsvFormatOptions base = defaults == null ? CsvFormatOptions.DEFAULT : defaults;
        return new CsvFormatOptions(
                delimiter == null || delimiter.isBlank()
                        ? base.delimiter() : CsvFormatOptions.parseDelimiter(delimiter),
                quoteAll == null ? base.quoteAll() : quoteAll,
                includeHeader == null ? base.includeHeader() : includeHeader,
                lineEnding(lineEnding, base.lineEnding()),
                bom == null ? base.bom() : bom,
                scope(managedColumns, base.managedColumns()),
                formulaAsValue == null ? base.formulaAsValue() : formulaAsValue,
                columns == null ? base.columns() : columns);
    }

    /** Only LF and CRLF are real record separators; anything else would break the file layout. */
    private static String lineEnding(String requested, String fallback) {
        if (requested == null || requested.isBlank()) {
            return fallback;
        }
        if ("\n".equals(requested) || requested.equalsIgnoreCase("LF")) {
            return "\n";
        }
        if ("\r\n".equals(requested) || requested.equalsIgnoreCase("CRLF")) {
            return "\r\n";
        }
        throw new IllegalArgumentException("Unsupported line ending: " + requested.replace("\r", "\\r")
                .replace("\n", "\\n"));
    }

    private static ManagedColumnScope scope(String requested, ManagedColumnScope fallback) {
        return ManagedColumnScope.parse(requested, fallback);
    }
}
