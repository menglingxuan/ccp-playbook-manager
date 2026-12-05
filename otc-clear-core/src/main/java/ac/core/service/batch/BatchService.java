package ac.core.service.batch;

import ac.core.common.ApiException;
import ac.core.common.ErrorCode;
import ac.core.common.Notes;
import ac.core.common.PageResult;
import ac.core.common.TimeProvider;
import ac.core.persistence.BatchFilter;
import ac.core.persistence.CaseFilter;
import ac.core.persistence.ImportBatchRepository;
import ac.core.persistence.ImportBatchRow;
import ac.core.persistence.TestCaseRepository;
import ac.core.service.cases.CaseSummary;
import ac.core.service.cases.CaseService;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Batch level queries and mutations. */
@Service
public class BatchService {

    /** Upper bound of the user tags of one batch. */
    public static final int MAX_TAGS = 10;
    /** Upper bound of a single tag. */
    public static final int MAX_TAG_LENGTH = 32;
    /** Upper bound of a batch name, matching the task name limit. */
    public static final int MAX_NAME_LENGTH = 256;

    private final ImportBatchRepository batchRepository;
    private final TestCaseRepository caseRepository;
    private final CaseService caseService;
    private final ac.core.persistence.ImportTaskRepository taskRepository;
    private final ac.core.service.baseline.BaselineStore baselines;
    private final TimeProvider time;

    public BatchService(ImportBatchRepository batchRepository, TestCaseRepository caseRepository,
            CaseService caseService, ac.core.persistence.ImportTaskRepository taskRepository,
            ac.core.service.baseline.BaselineStore baselines, TimeProvider time) {
        this.batchRepository = batchRepository;
        this.caseRepository = caseRepository;
        this.caseService = caseService;
        this.taskRepository = taskRepository;
        this.baselines = baselines;
        this.time = time;
    }

    public PageResult<ImportBatchRow> search(String tenantId, BatchFilter filter) {
        BatchQuery query = BatchQuery.parse(filter.query());
        if (query.advanced()) {
            List<ImportBatchRow> matched = matchingRows(tenantId, filter.withQuery(null), query);
            int size = filter.page().size();
            int from = Math.min(filter.page().offset(), matched.size());
            int to = Math.min(from + size, matched.size());
            return new PageResult<>(matched.subList(from, to), filter.page().page(), size, matched.size());
        }
        var items = batchRepository.search(tenantId, filter);
        long total = batchRepository.count(tenantId, filter);
        return new PageResult<>(items, filter.page().page(), filter.page().size(), total);
    }

    /**
     * Rows matching a scoped expression. The conditions span several columns, so the batch is read
     * once (with every other filter applied by SQL) and filtered here; batches per tenant are few,
     * and the repository keeps the requested order, so the page slice is a plain subList.
     *
     * @param tenantId bound tenant
     * @param filter   filters and sort without the expression
     * @param query    parsed expression
     * @return matching rows in the requested order
     */
    private List<ImportBatchRow> matchingRows(String tenantId, BatchFilter filter, BatchQuery query) {
        return batchRepository.listAll(tenantId, filter).stream()
                .filter(row -> query.matches(BatchQuery.of(row)))
                .toList();
    }

    /**
     * Counters shown next to the console filters. Every dimension is counted with the other filters
     * applied, so the numbers always add up to the list the user would get by clicking them.
     */
    public BatchFacets facets(String tenantId, BatchFilter filter) {
        BatchQuery query = BatchQuery.parse(filter.query());
        if (query.advanced()) {
            return scopedFacets(tenantId, filter.withQuery(null), query);
        }
        BatchFilter unpolarized = filter.withFavorite(null).withPinned(null);
        long total = batchRepository.count(tenantId, unpolarized);
        long favorite = batchRepository.count(tenantId, unpolarized.withFavorite(Boolean.TRUE));
        long pinned = batchRepository.count(tenantId, unpolarized.withPinned(Boolean.TRUE));
        List<FacetCount> products = toCounts(batchRepository.countByColumn(tenantId, filter, "product"));
        List<FacetCount> kinds = toCounts(batchRepository.countByColumn(tenantId, filter, "kind"));
        List<FacetCount> statuses = toCounts(batchRepository.countByColumn(tenantId, filter, "status"));
        List<FacetCount> tags = tagCounts(batchRepository.tagColumn(tenantId, filter));
        return new BatchFacets(total, favorite, pinned, products, kinds, statuses, tags);
    }

    /** Facet counters of a scoped expression: the same dimensions, counted over the matching rows. */
    private BatchFacets scopedFacets(String tenantId, BatchFilter base, BatchQuery query) {
        BatchFilter unpolarized = base.withFavorite(null).withPinned(null);
        long total = matchingRows(tenantId, unpolarized, query).size();
        long favorite = matchingRows(tenantId, unpolarized.withFavorite(Boolean.TRUE), query).size();
        long pinned = matchingRows(tenantId, unpolarized.withPinned(Boolean.TRUE), query).size();
        List<FacetCount> products = toCounts(countBy(matchingRows(tenantId, base.withProduct(null), query),
                ImportBatchRow::productName));
        List<FacetCount> kinds = toCounts(countBy(matchingRows(tenantId, base.withKind(null), query),
                ImportBatchRow::kind));
        List<FacetCount> statuses = toCounts(countBy(matchingRows(tenantId, base.withStatus(null), query),
                ImportBatchRow::status));
        List<FacetCount> tags = tagCounts(matchingRows(tenantId, base.withTags(null), query).stream()
                .map(ImportBatchRow::tags).toList());
        return new BatchFacets(total, favorite, pinned, products, kinds, statuses, tags);
    }

    /** Counts of one text column over the given rows, same order rules as the SQL facet query. */
    private static Map<String, Long> countBy(List<ImportBatchRow> rows,
            java.util.function.Function<ImportBatchRow, String> column) {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (ImportBatchRow row : rows) {
            String value = column.apply(row);
            counts.merge(value == null ? "" : value, 1L, Long::sum);
        }
        return counts;
    }

    /** Batches of the dock chips: pinned ones first, then the most recent ones. */
    public List<ImportBatchRow> dock(String tenantId, int limit, boolean includeDeleted) {
        int size = Math.max(1, Math.min(limit, 30));
        return batchRepository.dock(tenantId, size, includeDeleted);
    }

    public ImportBatchRow require(String tenantId, String batchId) {
        return batchRepository.find(tenantId, batchId)
                .filter(row -> !"DELETED".equals(row.status()))
                .orElseThrow(() -> ApiException.notFound("Batch " + batchId + " does not exist"));
    }

    public PageResult<CaseSummary> cases(String tenantId, String batchId, CaseFilter filter) {
        return cases(tenantId, batchId, filter, List.of());
    }

    /**
     * Cases of one batch plus the values of the columns the case table asked for.
     *
     * @param columns column tokens in display order, see {@link CaseService#search}
     */
    public PageResult<CaseSummary> cases(String tenantId, String batchId, CaseFilter filter,
            List<String> columns) {
        require(tenantId, batchId);
        return caseService.search(tenantId, filter, columns);
    }

    /**
     * Record ids that repeat inside one batch, used to flag rows in the case table.
     *
     * @param business record ids seen more than once
     * @param core     core business record ids seen more than once
     */
    public record CaseDuplicates(List<String> business, List<String> core) {
        public CaseDuplicates {
            business = List.copyOf(business);
            core = List.copyOf(core);
        }
    }

    /** Duplicates of both record ids inside one batch; informational only, nothing is enforced. */
    public CaseDuplicates caseDuplicates(String tenantId, String batchId) {
        require(tenantId, batchId);
        return new CaseDuplicates(caseRepository.duplicateBusinessRecordIds(tenantId, batchId),
                caseRepository.duplicateCoreBusinessRecordIds(tenantId, batchId));
    }

    /** Case counters of one batch, used by the sidebar summary. */    public Map<String, Object> caseSummary(String tenantId, String batchId, String query, Boolean hasFormula) {
        require(tenantId, batchId);
        // the counters describe the same window the case list shows, evaluated with its expression
        Map<String, Long> counts = caseService.caseCounters(tenantId, batchId, query);
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("total", counts.get("total"));
        summary.put("withFormula", counts.get("withFormula"));
        return summary;
    }

    public void updateNote(String tenantId, String batchId, String note) {
        require(tenantId, batchId);
        batchRepository.updateNote(tenantId, batchId, note, time.nowUtc());
    }

    /**
     * Renames a batch; the name stays unique inside the tenant and is capped at 256 characters.
     *
     * @param rawName name typed by the user
     * @return the stored (trimmed) name
     */
    @Transactional
    public String rename(String tenantId, String batchId, String rawName) {
        ImportBatchRow batch = require(tenantId, batchId);
        String name = rawName == null ? "" : rawName.trim();
        if (name.isEmpty()) {
            throw ApiException.invalid("Batch name must not be empty");
        }
        if (name.length() > MAX_NAME_LENGTH) {
            throw ApiException.invalid("Batch name must be at most " + MAX_NAME_LENGTH + " characters");
        }
        if (name.equals(batch.name())) {
            return name;
        }
        if (batchRepository.nameExists(tenantId, batch.taskId(), name)) {
            throw new ApiException(ErrorCode.CONFLICT, "Batch name '" + name + "' already exists",
                    Map.of("name", name));
        }
        batchRepository.rename(tenantId, batchId, name);
        return name;
    }

    /**
     * Updates the console metadata of one batch; missing fields keep their stored value.
     *
     * <p>The note shares the storage and the rules of the inline batch remark, so both editors show
     * the same text.
     *
     * @param name     new name, {@code null} to keep the current one
     * @param favorite new favorite flag, {@code null} to keep the current one
     * @param pinned   new pinned flag, {@code null} to keep the current one
     * @param tags     replacement tag list, {@code null} to keep the current tags
     * @param note     replacement note, {@code null} to keep the current note
     */
    @Transactional
    public ImportBatchRow updateMeta(String tenantId, String batchId, String name, Boolean favorite,
            Boolean pinned, List<String> tags, String note) {
        ImportBatchRow current = require(tenantId, batchId);
        if (name != null) {
            rename(tenantId, batchId, name);
        }
        boolean newFavorite = favorite == null ? current.favorite() : favorite;
        boolean newPinned = pinned == null ? current.pinned() : pinned;
        String newNote = note == null ? current.note() : Notes.normalize(note);
        String newTags = tags == null ? current.tags() : encodeTags(tags);
        batchRepository.updateMeta(tenantId, batchId, newNote, newFavorite, newPinned, newTags, time.nowUtc());
        return batchRepository.find(tenantId, batchId).orElse(current);
    }

    @Transactional
    public void delete(String tenantId, String batchId) {
        ImportBatchRow batch = require(tenantId, batchId);
        LocalDateTime now = time.nowUtc();
        caseRepository.softDeleteByBatch(tenantId, batchId, now);
        batchRepository.softDelete(tenantId, batchId, now);
        // the batch no longer counts towards its task (clones are part of that list as well)
        taskRepository.adjustBatchCount(tenantId, batch.taskId(), -1);
        // the workbook baseline cannot be reached any more, so it must not stay on disk
        baselines.delete(tenantId, batchId);
    }

    public int activeCaseCount(String tenantId, String batchId) {
        return caseRepository.countByBatch(tenantId, batchId);
    }

    /**
     * Normalizes tags: trimmed, case preserved, duplicates removed, at most {@link #MAX_TAGS} tags of
     * {@link #MAX_TAG_LENGTH} characters.
     */
    static String encodeTags(List<String> tags) {
        if (tags == null || tags.isEmpty()) {
            return "";
        }
        List<String> normalized = new ArrayList<>();
        for (String raw : tags) {
            if (raw == null) {
                continue;
            }
            String tag = raw.trim();
            if (tag.isEmpty()) {
                continue;
            }
            if (tag.indexOf(',') >= 0) {
                throw ApiException.invalid("A tag must not contain a comma: '" + tag + "'");
            }
            if (tag.length() > MAX_TAG_LENGTH) {
                throw ApiException.invalid("A tag must be at most " + MAX_TAG_LENGTH + " characters");
            }
            boolean duplicate = normalized.stream().anyMatch(tag::equalsIgnoreCase);
            if (!duplicate) {
                normalized.add(tag);
            }
        }
        if (normalized.size() > MAX_TAGS) {
            throw ApiException.invalid("A batch may carry at most " + MAX_TAGS + " tags");
        }
        return normalized.isEmpty() ? "" : "," + String.join(",", normalized) + ",";
    }

    private static List<FacetCount> toCounts(Map<String, Long> counts) {
        return counts.entrySet().stream()
                .filter(entry -> !entry.getKey().isBlank())
                .filter(entry -> !"EXTERNAL_OUTPUT".equals(entry.getKey()))
                .map(entry -> new FacetCount(entry.getKey(), entry.getValue()))
                .toList();
    }

    private static List<FacetCount> tagCounts(List<String> tagColumns) {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (String column : tagColumns) {
            if (column == null || column.isBlank()) {
                continue;
            }
            for (String tag : column.split(",")) {
                String value = tag.trim();
                if (!value.isEmpty()) {
                    counts.merge(value, 1L, Long::sum);
                }
            }
        }
        return counts.entrySet().stream()
                .sorted((left, right) -> Long.compare(right.getValue(), left.getValue()) == 0
                        ? left.getKey().compareToIgnoreCase(right.getKey())
                        : Long.compare(right.getValue(), left.getValue()))
                .map(entry -> new FacetCount(entry.getKey(), entry.getValue()))
                .toList();
    }

    /**
     * Facet counters of the console.
     *
     * @param total    batches matching the filters, ignoring the favorite/pinned toggles
     * @param favorite batches of that set which are favorites
     * @param pinned   batches of that set which are pinned
     */
    public record BatchFacets(long total, long favorite, long pinned, List<FacetCount> products,
            List<FacetCount> kinds, List<FacetCount> statuses, List<FacetCount> tags) {

        public BatchFacets {
            products = List.copyOf(products);
            kinds = List.copyOf(kinds);
            statuses = List.copyOf(statuses);
            tags = List.copyOf(tags);
        }
    }

    /**
     * One facet value with its count.
     *
     * @param value raw value ({@code null} values are dropped)
     * @param count number of batches carrying it
     */
    public record FacetCount(String value, long count) {
    }
}
