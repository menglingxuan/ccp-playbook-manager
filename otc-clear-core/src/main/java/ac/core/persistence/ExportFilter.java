package ac.core.persistence;

import ac.core.common.PageQuery;
import java.time.LocalDate;
import java.util.List;

/**
 * Export history filter used by the export management panel and the export browser.
 *
 * @param query   scoped search expression, see {@link ExportQuery}
 * @param product product name or id filter
 * @param batchId restrict to one batch
 * @param tags    tag filter; with {@code tagMode} {@code ALL} a record must carry every tag
 * @param tagMode {@code ANY} (default) or {@code ALL}
 * @param favorite {@code TRUE} keeps only starred records, {@code null} keeps every record
 * @param from    earliest creation date (inclusive, display zone)
 * @param to      latest creation date (inclusive, display zone)
 * @param sort    {@code created|rows|size}, optionally {@code _asc}/{@code _desc} (default newest first)
 * @param page    page request
 */
public record ExportFilter(String query, String product, String batchId, List<String> tags, String tagMode,
        Boolean favorite,
        LocalDate from, LocalDate to, String sort, PageQuery page) {

    public ExportFilter {
        sort = sort == null || sort.isBlank() ? "created" : sort.trim();
        tags = tags == null ? List.of() : List.copyOf(tags);
        tagMode = tagMode == null || tagMode.isBlank()
                ? "ANY" : tagMode.trim().toUpperCase(java.util.Locale.ROOT);
    }

    /** Filter without tags, used by the plain list call sites. */
    public ExportFilter(String query, String product, String batchId, LocalDate from, LocalDate to,
            String sort, PageQuery page) {
        this(query, product, batchId, List.of(), "ANY", null, from, to, sort, page);
    }

    /** Filter with the default order, used by simple call sites. */
    public ExportFilter(PageQuery page) {
        this(null, null, null, List.of(), "ANY", null, null, null, "created", page);
    }
}