package ac.core.service.importflow;

import ac.domain.table.CsvParseOptions;
import java.util.List;

/**
 * Import submission.
 *
 * @param uploadId               upload identifier
 * @param sheets                 sheets to import
 * @param force                  continue when the same file and sheet were imported before
 * @param includeManagedColumns  store the values of declared managed columns; defaults to true
 * @param includeUnmappedColumns store the values of columns that match no field; defaults to false
 * @param stopAtEmptyRow         stop at the first empty row instead of skipping it; defaults to false
 * @param stopAtFirstError       stop before the first row with import errors; defaults to true
 * @param taskName               optional task name or task id: an existing task is looked up by id
 *                               first, then by name, and receives the new batches; otherwise a task
 *                               with that name is created; blank keeps the default task naming
 * @param delimiter              field separator of a delimited file, blank or {@code AUTO} to detect it
 * @param lineEnding             record separator of a delimited file, blank or {@code AUTO} for any
 * @param ignoreBlankColumns     leave out the columns whose header is empty; defaults to true, when
 *                               off a strict product matches them by position while a non strict
 *                               product cannot match them at all
 * @param includeHeaders         whether the file carries a header row; defaults to true, when off
 *                               every column is treated as a nameless column and the data starts at
 *                               row 1
 */
public record ImportCommitRequest(String uploadId, List<ImportSelection> sheets, boolean force,
        Boolean includeManagedColumns, Boolean includeUnmappedColumns, Boolean stopAtEmptyRow,
        Boolean stopAtFirstError, String taskName, String delimiter, String lineEnding,
        Boolean ignoreBlankColumns, Boolean includeHeaders) {

    public ImportCommitRequest {
        sheets = sheets == null ? List.of() : List.copyOf(sheets);
        delimiter = delimiter == null || delimiter.isBlank() ? null : delimiter;
        lineEnding = lineEnding == null || lineEnding.isBlank() ? null : lineEnding;
    }

    /** Backwards compatible constructor without the delimited file options. */
    public ImportCommitRequest(String uploadId, List<ImportSelection> sheets, boolean force,
            Boolean includeManagedColumns, Boolean includeUnmappedColumns, Boolean stopAtEmptyRow,
            Boolean stopAtFirstError, String taskName) {
        this(uploadId, sheets, force, includeManagedColumns, includeUnmappedColumns, stopAtEmptyRow,
                stopAtFirstError, taskName, null, null, null, null);
    }

    /** Backwards compatible constructor without the header row option. */
    public ImportCommitRequest(String uploadId, List<ImportSelection> sheets, boolean force,
            Boolean includeManagedColumns, Boolean includeUnmappedColumns, Boolean stopAtEmptyRow,
            Boolean stopAtFirstError, String taskName, String delimiter, String lineEnding,
            Boolean ignoreBlankColumns) {
        this(uploadId, sheets, force, includeManagedColumns, includeUnmappedColumns, stopAtEmptyRow,
                stopAtFirstError, taskName, delimiter, lineEnding, ignoreBlankColumns, null);
    }

    /** Backwards compatible constructor without the blank column option. */
    public ImportCommitRequest(String uploadId, List<ImportSelection> sheets, boolean force,
            Boolean includeManagedColumns, Boolean includeUnmappedColumns, Boolean stopAtEmptyRow,
            Boolean stopAtFirstError, String taskName, String delimiter, String lineEnding) {
        this(uploadId, sheets, force, includeManagedColumns, includeUnmappedColumns, stopAtEmptyRow,
                stopAtFirstError, taskName, delimiter, lineEnding, null, null);
    }

    /** True when columns without a header name stay out of the import, the default. */
    public boolean ignoreBlankColumnsEnabled() {
        return ignoreBlankColumns == null || ignoreBlankColumns;
    }

    /** True when the file carries a header row, the default. */
    public boolean includeHeadersEnabled() {
        return includeHeaders == null || includeHeaders;
    }

    /** Delimited file options of this submission, defaults when the wizard sent none. */
    public CsvParseOptions csvOptions() {
        return CsvParseOptions.of(delimiter, lineEnding);
    }

    public boolean managedColumnsEnabled() {
        return includeManagedColumns == null || includeManagedColumns;
    }

    public boolean unmappedColumnsEnabled() {
        return includeUnmappedColumns != null && includeUnmappedColumns;
    }

    public boolean stopAtEmptyRowEnabled() {
        return stopAtEmptyRow != null && stopAtEmptyRow;
    }

    public boolean stopAtFirstErrorEnabled() {
        return stopAtFirstError == null || stopAtFirstError;
    }

    /** Requested task name without surrounding blanks, empty when the default naming applies. */
    public String requestedTaskName() {
        return taskName == null ? "" : taskName.trim();
    }
}
