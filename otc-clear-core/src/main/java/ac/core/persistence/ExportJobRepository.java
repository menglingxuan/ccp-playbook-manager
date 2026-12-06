package ac.core.persistence;

import ac.core.common.PageQuery;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** SQL access for {@code export_job}. */
@Repository
public class ExportJobRepository {

    private static final String COLUMNS = """
            e.id, e.tenant_id, e.product_id, e.scope_type, e.batch_id, e.row_count, e.name, e.file_name,
            e.storage_path, e.file_size, e.options_json, e.status, e.message, e.note, e.favorite, e.tags,
            e.created_by,
            e.created_at, p.name AS product_name
            """;

    /** The export row joined with its product, whose name labels the row. */
    private static final String FROM = """
            FROM export_job e
            LEFT JOIN product p ON p.tenant_id = e.tenant_id AND p.id = e.product_id
            """;

    private final JdbcClient jdbc;

    public ExportJobRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(ExportJobRow row) {
        jdbc.sql("""
                        INSERT INTO export_job (id, tenant_id, product_id, scope_type, batch_id, row_count,
                            name, file_name, storage_path, file_size, options_json, status, message, note,
                            favorite, tags, created_by, created_at)
                        VALUES (:id, :tenantId, :productId, :scopeType, :batchId, :rowCount, :name,
                            :fileName, :storagePath, :fileSize, :optionsJson, :status, :message, :note,
                            :favorite, :tags, :createdBy, :createdAt)
                        """)
                .param("id", row.id())
                .param("tenantId", row.tenantId())
                .param("productId", row.productId())
                .param("scopeType", row.scopeType())
                .param("batchId", row.batchId())
                .param("rowCount", row.rowCount())
                .param("name", row.displayName())
                .param("fileName", row.fileName())
                .param("storagePath", row.storagePath())
                .param("fileSize", row.fileSize())
                .param("optionsJson", row.optionsJson())
                .param("status", row.status())
                .param("message", row.message()).param("note", row.note())
                .param("favorite", row.favorite()).param("tags", row.tags())
                .param("createdBy", row.createdBy())
                .param("createdAt", row.createdAt())
                .update();
    }

    public Optional<ExportJobRow> find(String tenantId, String id) {
        return jdbc.sql("SELECT " + COLUMNS + FROM + " WHERE e.tenant_id = :tenantId AND e.id = :id")
                .param("tenantId", tenantId).param("id", id).query(this::map).optional();
    }

    public List<ExportJobRow> page(String tenantId, PageQuery page) {
        return page(tenantId, new ExportFilter(page));
    }

    /** Filtered history of the export management panel. */
    public List<ExportJobRow> page(String tenantId, ExportFilter filter) {
        Map<String, Object> params = new LinkedHashMap<>();
        String where = whereClause(tenantId, filter, params);
        params.put("limit", filter.page().size());
        params.put("offset", filter.page().offset());
        return jdbc.sql("SELECT " + COLUMNS + FROM + where + orderBy(filter.sort())
                + " LIMIT :limit OFFSET :offset").params(params).query(this::map).list();
    }

    public long count(String tenantId) {
        return count(tenantId, new ExportFilter(PageQuery.of(1, 1)));
    }

    public long count(String tenantId, ExportFilter filter) {
        Map<String, Object> params = new LinkedHashMap<>();
        String where = whereClause(tenantId, filter, params);
        return jdbc.sql("SELECT COUNT(*) " + FROM + where).params(params)
                .query(Long.class).single();
    }

    /** Removes one history entry; the stored file is deleted by the service. */
    public void delete(String tenantId, String id) {
        jdbc.sql("DELETE FROM export_job WHERE tenant_id = :tenantId AND id = :id")
                .param("tenantId", tenantId).param("id", id).update();
    }

    /** Every export made from the given batches, used when a task is purged. */
    public List<ExportJobRow> listByBatchIds(String tenantId, Collection<String> batchIds) {
        if (batchIds == null || batchIds.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("SELECT " + COLUMNS + FROM + " WHERE e.tenant_id = :tenantId"
                + " AND e.batch_id IN (:batchIds)")
                .param("tenantId", tenantId).param("batchIds", batchIds)
                .query(this::map).list();
    }

    /** Replaces the free text remark of one export; {@code null} clears it. */
    public void updateNote(String tenantId, String id, String note) {
        jdbc.sql("UPDATE export_job SET note = :note WHERE tenant_id = :tenantId AND id = :id")
                .param("tenantId", tenantId).param("id", id).param("note", note).update();
    }

    /** Stars or unstars one export record. */
    public void updateFavorite(String tenantId, String id, boolean favorite) {
        jdbc.sql("UPDATE export_job SET favorite = :favorite WHERE tenant_id = :tenantId AND id = :id")
                .param("tenantId", tenantId).param("id", id).param("favorite", favorite).update();
    }

    /** Replaces the tags of one export; the encoded form is the one {@link #tags} stores. */
    public void updateTags(String tenantId, String id, String tags) {
        jdbc.sql("UPDATE export_job SET tags = :tags WHERE tenant_id = :tenantId AND id = :id")
                .param("tenantId", tenantId).param("id", id).param("tags", tags).update();
    }

    /** Renames one export record; the caller has already trimmed and bounded the name. */
    public void updateName(String tenantId, String id, String name) {
        jdbc.sql("UPDATE export_job SET name = :name WHERE tenant_id = :tenantId AND id = :id")
                .param("tenantId", tenantId).param("id", id).param("name", name).update();
    }

    /**
     * Encoded tag columns of the tenant, the input of the tag facet counters.
     *
     * <p>The expression and product filter are applied so the facet counts describe the records the
     * panel is showing.
     *
     * @param filter filter whose tag dimension is ignored
     * @return encoded {@code ,a,b,} texts, empty strings included
     */
    public List<String> tagColumns(String tenantId, ExportFilter filter) {
        Map<String, Object> params = new LinkedHashMap<>();
        String where = whereClause(tenantId, filter, params, true);
        return jdbc.sql("SELECT e.tags " + FROM + where).params(params)
                .query(String.class).list();
    }

    private String whereClause(String tenantId, ExportFilter filter, Map<String, Object> params) {
        return whereClause(tenantId, filter, params, false);
    }

    /**
     * Builds the WHERE clause of one list query.
     *
     * @param skipTags true to leave the tag dimension out, which is what the facet counters need
     */
    private String whereClause(String tenantId, ExportFilter filter, Map<String, Object> params,
            boolean skipTags) {
        StringBuilder sql = new StringBuilder("WHERE e.tenant_id = :tenantId");
        params.put("tenantId", tenantId);
        if (filter.product() != null && !filter.product().isBlank()) {
            sql.append(" AND (LOWER(p.name) = LOWER(:product) OR e.product_id = :product)");
            params.put("product", filter.product().trim());
        }
        if (filter.batchId() != null && !filter.batchId().isBlank()) {
            sql.append(" AND e.batch_id = :batchId");
            params.put("batchId", filter.batchId().trim());
        }
        if (Boolean.TRUE.equals(filter.favorite())) {
            sql.append(" AND e.favorite = TRUE");
        }
        if (filter.from() != null) {
            sql.append(" AND e.created_at >= :createdFrom");
            params.put("createdFrom", utcStartOfDay(filter.from()));
        }
        if (filter.to() != null) {
            sql.append(" AND e.created_at < :createdTo");
            params.put("createdTo", utcStartOfDay(filter.to().plusDays(1)));
        }
        ExportQuery.parse(filter.query()).append(sql, params);
        if (!skipTags) {
            ExportQuery.appendTags(sql, params, filter.tags(), filter.tagMode());
        }
        return sql.toString();
    }

    private static java.time.LocalDateTime utcStartOfDay(java.time.LocalDate date) {
        return date.atStartOfDay(ac.core.common.TimeProvider.DISPLAY_ZONE)
                .withZoneSameInstant(java.time.ZoneOffset.UTC).toLocalDateTime();
    }

    private static String orderBy(String sort) {
        String key = sort == null || sort.isBlank() ? "created" : sort.trim().toLowerCase(java.util.Locale.ROOT);
        boolean ascending = key.endsWith("_asc");
        String field = ascending ? key.substring(0, key.length() - 4)
                : key.endsWith("_desc") ? key.substring(0, key.length() - 5) : key;
        String direction = ascending ? " ASC" : " DESC";
        return switch (field) {
            case "rows" -> " ORDER BY e.row_count" + direction + ", e.created_at DESC";
            case "size" -> " ORDER BY e.file_size" + direction + ", e.created_at DESC";
            default -> " ORDER BY e.created_at" + direction + ", e.id";
        };
    }

    private ExportJobRow map(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        return new ExportJobRow(
                rs.getString("id"),
                rs.getString("tenant_id"),
                rs.getString("product_id"),
                rs.getString("product_name"),
                rs.getString("scope_type"),
                rs.getString("batch_id"),
                rs.getInt("row_count"),
                rs.getString("name"),
                rs.getString("file_name"),
                rs.getString("storage_path"),
                rs.getLong("file_size"),
                rs.getString("options_json"),
                rs.getString("status"),
                rs.getString("message"),
                rs.getString("note"),
                rs.getBoolean("favorite"),
                rs.getString("tags"),
                rs.getString("created_by"),
                rs.getObject("created_at", LocalDateTime.class));
    }
}
