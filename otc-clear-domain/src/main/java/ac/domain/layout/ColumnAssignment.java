package ac.domain.layout;

/**
 * Assignment of one source column.
 *
 * @param column     0-based column index inside the sheet
 * @param header     header text as found in the source file, blank when the column has no name
 * @param kind       trade, managed, unmapped or ignored
 * @param fieldKey   product field key for {@link ColumnKind#TRADE} columns
 * @param managedKey storage key inside {@code managed_json}, the declared header of a managed column
 * @param blank      true when the column carries no header name: a strict product matches such a
 *                   column by position, a non strict one cannot match it at all
 */
public record ColumnAssignment(
        int column,
        String header,
        ColumnKind kind,
        String fieldKey,
        String managedKey,
        boolean blank) {

    /** Assignment of a named column, the shape every column has when it carries a header name. */
    public ColumnAssignment(int column, String header, ColumnKind kind, String fieldKey,
            String managedKey) {
        this(column, header, kind, fieldKey, managedKey, false);
    }

    public static ColumnAssignment trade(int column, String header, String fieldKey) {
        return new ColumnAssignment(column, header, ColumnKind.TRADE, fieldKey, null, false);
    }

    public static ColumnAssignment unmapped(int column, String header) {
        return new ColumnAssignment(column, header, ColumnKind.UNMAPPED, null, null, false);
    }

    public static ColumnAssignment managed(int column, String header, String managedKey) {
        return new ColumnAssignment(column, header, ColumnKind.MANAGED, null, managedKey, false);
    }

    /** Column without a header name that stays out of the import, listed for the preview only. */
    public static ColumnAssignment ignored(int column, String header) {
        return new ColumnAssignment(column, header, ColumnKind.IGNORED, null, null, true);
    }

    /** The same assignment marked as a column without a header name. */
    public ColumnAssignment withBlank() {
        return new ColumnAssignment(column, header, kind, fieldKey, managedKey, true);
    }

    public int columnNumber() {
        return column + 1;
    }

    /** Key the extras of a row carry this column under: its header, or {@code ColumnN} without one. */
    public String extrasKey() {
        return header == null || header.isBlank() ? "Column" + columnNumber() : header.trim();
    }
}
