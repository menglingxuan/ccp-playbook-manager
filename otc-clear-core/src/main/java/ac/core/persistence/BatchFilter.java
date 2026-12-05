package ac.core.persistence;

import ac.core.common.PageQuery;
import java.time.LocalDate;

/**
 * Import batch search filter used by the batch console.
 *
 * @param product         product code filter
 * @param query           search expression: bare text across every column, or scoped conditions such
 *                        as {@code name:}, {@code file:}, {@code sheet:} and {@code desc:}
 * @param kind            batch kind filter ({@code IMPORT}, {@code CLONE}, {@code EXTERNAL_OUTPUT})
 * @param status          explicit status filter ({@code ACTIVE}, {@code DELETED}); {@code null} hides
 *                        deleted batches unless {@code includeDeleted} is set
 * @param tags            comma separated user tags to keep; blank for no tag filter
 * @param tagMode         {@code ANY} (default) keeps batches carrying at least one of the tags,
 *                        {@code ALL} only those carrying every tag
 * @param favorite        {@code true} only favorites, {@code false} only non favorites
 * @param pinned          {@code true} only pinned batches, {@code false} only unpinned ones
 * @param from            earliest creation date (inclusive, display zone)
 * @param to              latest creation date (inclusive, display zone)
 * @param sort            {@code created|rows}, optionally {@code _asc}/{@code _desc}; anything else
 *                        falls back to the creation order
 * @param includeDeleted  whether soft deleted batches are listed as well
 * @param includeExternal whether external output batches are included
 * @param page            page request
 */
public record BatchFilter(String product, String query, String kind, String status, String tags,
        String tagMode, Boolean favorite, Boolean pinned, LocalDate from, LocalDate to, String sort,
        boolean includeDeleted, boolean includeExternal, PageQuery page) {

    public BatchFilter {
        sort = sort == null || sort.isBlank() ? "created" : sort.trim();
    }

    /** Tags requested by this filter, without blanks or duplicates. */
    public java.util.List<String> tagList() {
        if (tags == null || tags.isBlank()) {
            return java.util.List.of();
        }
        return java.util.Arrays.stream(tags.split(","))
                .map(String::trim)
                .filter(tag -> !tag.isEmpty())
                .distinct()
                .toList();
    }

    /** True when every requested tag has to be present, the "AND" mode of the console. */
    public boolean tagsRequireAll() {
        return "ALL".equalsIgnoreCase(tagMode == null ? "" : tagMode.trim());
    }

    /** Filter without a kind constraint, keeping the older call sites unchanged. */
    public BatchFilter(String product, String query, boolean includeExternal, PageQuery page) {
        this(product, query, null, null, null, null, null, null, null, null, "created", false,
                includeExternal, page);
    }

    /** Filter with a kind but no console specific constraint. */
    public BatchFilter(String product, String query, String kind, boolean includeExternal, PageQuery page) {
        this(product, query, kind, null, null, null, null, null, null, null, "created", false, includeExternal,
                page);
    }

    public BatchFilter withFavorite(Boolean value) {
        return new BatchFilter(product, query, kind, status, tags, tagMode, value, pinned, from, to, sort,
                includeDeleted, includeExternal, page);
    }

    public BatchFilter withPinned(Boolean value) {
        return new BatchFilter(product, query, kind, status, tags, tagMode, favorite, value, from, to, sort,
                includeDeleted, includeExternal, page);
    }

    public BatchFilter withPage(PageQuery value) {
        return new BatchFilter(product, query, kind, status, tags, tagMode, favorite, pinned, from, to, sort,
                includeDeleted, includeExternal, value);
    }

    /** Same filter without a search expression: the row source of the scoped search. */
    public BatchFilter withQuery(String value) {
        return new BatchFilter(product, value, kind, status, tags, tagMode, favorite, pinned, from, to, sort,
                includeDeleted, includeExternal, page);
    }

    /** Same filter without a product constraint, used to count the product facet. */
    public BatchFilter withProduct(String value) {
        return new BatchFilter(value, query, kind, status, tags, tagMode, favorite, pinned, from, to, sort,
                includeDeleted, includeExternal, page);
    }

    /** Same filter without a kind constraint, used to count the kind facet. */
    public BatchFilter withKind(String value) {
        return new BatchFilter(product, query, value, status, tags, tagMode, favorite, pinned, from, to, sort,
                includeDeleted, includeExternal, page);
    }

    /** Same filter without a status constraint, used to count the status facet. */
    public BatchFilter withStatus(String value) {
        return new BatchFilter(product, query, kind, value, tags, tagMode, favorite, pinned, from, to, sort,
                includeDeleted, includeExternal, page);
    }

    /** Same filter without a tag constraint, used to count the tag facet. */
    public BatchFilter withTags(String value) {
        return new BatchFilter(product, query, kind, status, value, tagMode, favorite, pinned, from, to, sort,
                includeDeleted, includeExternal, page);
    }
}
