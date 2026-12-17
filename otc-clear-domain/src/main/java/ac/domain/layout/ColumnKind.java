package ac.domain.layout;

/** Classification of a single source column. */
public enum ColumnKind {
    /** Column mapped to a product trade field. */
    TRADE,
    /** Column outside the trade block, kept as a managed value. */
    MANAGED,
    /** Column inside the trade block that matched no field; stored as extra data. */
    UNMAPPED,
    /**
     * Column without a header name that stays out of the import: it maps to nothing, stores nothing
     * and is only listed so the preview can show which columns are skipped.
     */
    IGNORED
}
