package ac.domain.export;

import java.util.Locale;

/**
 * Which columns an export writes.
 *
 * <p>The dialog labels the group "导出列": {@code ALL} takes the whole record, {@code MANAGED} and
 * {@code BUSINESS} take one role only and {@code CUSTOM} takes the ordered list the user picked.
 */
public enum ManagedColumnScope {
    /**
     * Every column of the record. A record of one batch is written in the source file order (left
     * managed columns, trade fields, right managed columns and the unmapped columns in between);
     * without a batch it is trade fields followed by the managed columns.
     */
    ALL,
    /** Only the managed columns of the product, in product order. */
    MANAGED,
    /** Only the business (trade) fields of the product, in product order. */
    BUSINESS,
    /** The columns named by {@link CsvFormatOptions#columns()}, in that order. */
    CUSTOM;

    /**
     * Parses a requested or stored scope.
     *
     * <p>The values of the previous releases are still accepted so a stored setting never makes an
     * export fail: {@code NONE} (trade fields only) and {@code KNOWN} (trade fields plus
     * {@code _TestCaseId}) both mean {@link #BUSINESS} now, and picking {@code _TestCaseId} is done
     * with {@link #ALL} or {@link #CUSTOM}.
     *
     * @param requested text sent by a client or read from the stored settings
     * @param fallback  scope used when the text is blank
     * @return scope the text names
     * @throws IllegalArgumentException when the text names no scope
     */
    public static ManagedColumnScope parse(String requested, ManagedColumnScope fallback) {
        if (requested == null || requested.isBlank()) {
            return fallback;
        }
        String text = requested.trim().toUpperCase(Locale.ROOT);
        return switch (text) {
            case "NONE", "KNOWN" -> BUSINESS;
            default -> {
                try {
                    yield valueOf(text);
                } catch (IllegalArgumentException e) {
                    throw new IllegalArgumentException("Unsupported column scope: " + requested, e);
                }
            }
        };
    }
}

