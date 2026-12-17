package ac.core.persistence;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** SQL access for {@code base_product} and {@code base_product_field}. */
@Repository
public class BaseProductRepository {

    private final JdbcClient jdbc;

    public BaseProductRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Base product row.
     *
     * @param groupId   value of the built-in product group set the base product belongs to
     * @param fieldMode {@code INHERIT} when the base product defines the fields its products inherit,
     *                  {@code STANDALONE} when its products carry their own field definitions
     */
    public record BaseProductRow(String id, String tenantId, String groupId, String fieldMode, String name,
            String nickName, String description, String status, int sortOrder, String schemaHash,
            LocalDateTime createdAt, LocalDateTime updatedAt) {
    }

    /**
     * Base product field row; {@code valueTypeId} and {@code roleId} point at meta values.
     *
     * @param blankColumn true when the field was created from a column that carries no header name,
     *                    the mark that keeps the definition in strict matching mode
     */
    public record BaseFieldRow(String id, String tenantId, String baseProductId, String fieldKey, String header,
            String displayName, List<String> aliases, String valueTypeId, String roleId, List<String> tags,
            boolean required, boolean businessKey, boolean keyFlag, int sortOrder, String remark,
            String formatHint, String clonePattern, String validationExpr, boolean blankColumn) {
    }

    private static final String BASE_COLUMNS = """
            id, tenant_id, group_id, field_mode, name, nick_name, description, status, sort_order,
            schema_hash, created_at, updated_at
            """;

    private static final String FIELD_COLUMNS = """
            id, tenant_id, base_product_id, field_key, header, display_name, aliases, value_type_id,
            role_id, tags, required_flag, business_key, key_flag, sort_order, remark, format_hint,
            clone_pattern, validation_expr, blank_column
            """;

    public void insert(BaseProductRow row) {
        jdbc.sql("""
                        INSERT INTO base_product (id, tenant_id, group_id, field_mode, name, nick_name,
                            description, status, sort_order, schema_hash, created_at, updated_at)
                        VALUES (:id, :tenantId, :groupId, :fieldMode, :name, :nickName, :description,
                            :status, :sortOrder, :schemaHash, :createdAt, :updatedAt)
                        """)
                .param("id", row.id()).param("tenantId", row.tenantId())
                .param("groupId", row.groupId()).param("fieldMode", row.fieldMode())
                .param("name", row.name())
                .param("nickName", row.nickName())
                .param("description", row.description()).param("status", row.status())
                .param("sortOrder", row.sortOrder()).param("schemaHash", row.schemaHash())
                .param("createdAt", row.createdAt()).param("updatedAt", row.updatedAt()).update();
    }

    public void update(String id, String name, String nickName, String description, int sortOrder,
            LocalDateTime updatedAt) {
        jdbc.sql("""
                        UPDATE base_product SET name = :name, nick_name = :nickName,
                            description = :description, sort_order = :sortOrder, updated_at = :updatedAt
                        WHERE id = :id
                        """)
                .param("name", name).param("nickName", nickName).param("description", description)
                .param("sortOrder", sortOrder)
                .param("updatedAt", updatedAt).param("id", id).update();
    }

    /** True when another base product of the group already carries the name. */
    public boolean nameTaken(String tenantId, String groupId, String name, String excludeId) {
        return jdbc.sql("""
                        SELECT COUNT(*) FROM base_product
                        WHERE tenant_id = :tenantId AND group_id = :groupId
                            AND LOWER(name) = LOWER(:name)
                            AND (:excludeId IS NULL OR id <> :excludeId)
                        """)
                .param("tenantId", tenantId).param("groupId", groupId).param("name", name)
                .param("excludeId", excludeId).query(Long.class).single() > 0;
    }

    /** True when another base product of the group already carries the nickname. */
    public boolean nickNameTaken(String tenantId, String groupId, String nickName, String excludeId) {
        return jdbc.sql("""
                        SELECT COUNT(*) FROM base_product
                        WHERE tenant_id = :tenantId AND group_id = :groupId
                            AND LOWER(nick_name) = LOWER(:nickName)
                            AND (:excludeId IS NULL OR id <> :excludeId)
                        """)
                .param("tenantId", tenantId).param("groupId", groupId).param("nickName", nickName)
                .param("excludeId", excludeId).query(Long.class).single() > 0;
    }

    public void updateSchemaHash(String id, String schemaHash, LocalDateTime updatedAt) {
        jdbc.sql("UPDATE base_product SET schema_hash = :schemaHash, updated_at = :updatedAt WHERE id = :id")
                .param("schemaHash", schemaHash).param("updatedAt", updatedAt).param("id", id).update();
    }

    public void delete(String id) {
        jdbc.sql("DELETE FROM base_product_field WHERE base_product_id = :id").param("id", id).update();
        jdbc.sql("DELETE FROM base_product WHERE id = :id").param("id", id).update();
    }

    public Optional<BaseProductRow> findById(String tenantId, String id) {
        return jdbc.sql("SELECT " + BASE_COLUMNS + " FROM base_product WHERE tenant_id = :tenantId AND id = :id")
                .param("tenantId", tenantId).param("id", id).query(this::mapBase).optional();
    }

    public Optional<BaseProductRow> findByName(String tenantId, String groupId, String name) {
        return jdbc.sql("SELECT " + BASE_COLUMNS + """
                         FROM base_product
                         WHERE tenant_id = :tenantId AND group_id = :groupId
                             AND LOWER(name) = LOWER(:name)
                        """)
                .param("tenantId", tenantId).param("groupId", groupId).param("name", name)
                .query(this::mapBase).optional();
    }

    public List<BaseProductRow> listByGroup(String tenantId, String groupId) {
        return jdbc.sql("SELECT " + BASE_COLUMNS + """
                         FROM base_product
                         WHERE tenant_id = :tenantId AND group_id = :groupId
                         ORDER BY sort_order, name
                        """)
                .param("tenantId", tenantId).param("groupId", groupId)
                .query(this::mapBase).list();
    }

    public List<BaseProductRow> listAll(String tenantId) {
        return jdbc.sql("SELECT " + BASE_COLUMNS + """
                         FROM base_product WHERE tenant_id = :tenantId ORDER BY group_id, sort_order, name
                        """)
                .param("tenantId", tenantId).query(this::mapBase).list();
    }

    /** Number of base products of a group, used to keep the order and to refuse deleting a used group. */
    public long countByGroup(String tenantId, String groupId) {
        return jdbc.sql("""
                        SELECT COUNT(*) FROM base_product
                        WHERE tenant_id = :tenantId AND group_id = :groupId
                        """)
                .param("tenantId", tenantId).param("groupId", groupId)
                .query(Long.class).single();
    }

    public void insertField(BaseFieldRow row) {
        jdbc.sql("""
                        INSERT INTO base_product_field (id, tenant_id, base_product_id, field_key, header,
                            display_name, aliases, value_type_id, role_id, tags, required_flag, business_key,
                            key_flag, sort_order, remark, format_hint, clone_pattern, validation_expr,
                            blank_column, created_at, updated_at)
                        VALUES (:id, :tenantId, :baseProductId, :fieldKey, :header, :displayName, :aliases,
                            :valueTypeId, :roleId, :tags, :required, :businessKey, :keyFlag, :sortOrder,
                            :remark, :formatHint, :clonePattern, :validationExpr, :blankColumn, :now, :now)
                        """)
                .param("id", row.id()).param("tenantId", row.tenantId())
                .param("baseProductId", row.baseProductId()).param("fieldKey", row.fieldKey())
                .param("header", row.header()).param("displayName", row.displayName())
                .param("aliases", TagCodec.encodeAliases(row.aliases()))
                .param("valueTypeId", row.valueTypeId()).param("roleId", row.roleId())
                .param("tags", TagCodec.encode(row.tags())).param("required", row.required())
                .param("businessKey", row.businessKey()).param("keyFlag", row.keyFlag())
                .param("sortOrder", row.sortOrder())
                .param("remark", row.remark()).param("formatHint", row.formatHint())
                .param("clonePattern", row.clonePattern())
                .param("validationExpr", row.validationExpr())
                .param("blankColumn", row.blankColumn())
                .param("now", LocalDateTime.now(java.time.ZoneOffset.UTC)).update();
    }

    public void updateField(BaseFieldRow row, LocalDateTime updatedAt) {
        jdbc.sql("""
                        UPDATE base_product_field SET field_key = :fieldKey, header = :header,
                            display_name = :displayName, aliases = :aliases, value_type_id = :valueTypeId,
                            role_id = :roleId, tags = :tags, required_flag = :required,
                            business_key = :businessKey, key_flag = :keyFlag, sort_order = :sortOrder,
                            remark = :remark, format_hint = :formatHint, clone_pattern = :clonePattern,
                            validation_expr = :validationExpr, blank_column = :blankColumn,
                            updated_at = :updatedAt
                        WHERE id = :id
                        """)
                .param("fieldKey", row.fieldKey()).param("header", row.header())
                .param("displayName", row.displayName()).param("aliases", TagCodec.encodeAliases(row.aliases()))
                .param("valueTypeId", row.valueTypeId()).param("roleId", row.roleId())
                .param("tags", TagCodec.encode(row.tags())).param("required", row.required())
                .param("businessKey", row.businessKey()).param("keyFlag", row.keyFlag())
                .param("blankColumn", row.blankColumn())
                .param("sortOrder", row.sortOrder())
                .param("remark", row.remark()).param("formatHint", row.formatHint())
                .param("clonePattern", row.clonePattern()).param("validationExpr", row.validationExpr())
                .param("updatedAt", updatedAt)
                .param("id", row.id()).update();
    }

    public void updateFieldOrder(String id, int sortOrder, LocalDateTime updatedAt) {
        jdbc.sql("UPDATE base_product_field SET sort_order = :sortOrder, updated_at = :updatedAt WHERE id = :id")
                .param("sortOrder", sortOrder).param("updatedAt", updatedAt).param("id", id).update();
    }

    /**
     * Marks one field as the key of the base product, clearing the flag on its siblings.
     *
     * @param fieldId field to mark, {@code null} leaves the base product without a key field
     */
    public void setKeyField(String tenantId, String baseProductId, String fieldId, LocalDateTime updatedAt) {
        jdbc.sql("""
                        UPDATE base_product_field SET key_flag = FALSE, updated_at = :updatedAt
                        WHERE tenant_id = :tenantId AND base_product_id = :baseProductId AND key_flag = TRUE
                        """)
                .param("tenantId", tenantId).param("baseProductId", baseProductId)
                .param("updatedAt", updatedAt).update();
        if (fieldId == null || fieldId.isBlank()) {
            return;
        }
        jdbc.sql("""
                        UPDATE base_product_field SET key_flag = TRUE, updated_at = :updatedAt
                        WHERE tenant_id = :tenantId AND base_product_id = :baseProductId AND id = :id
                        """)
                .param("tenantId", tenantId).param("baseProductId", baseProductId).param("id", fieldId)
                .param("updatedAt", updatedAt).update();
    }

    public void deleteField(String id) {
        jdbc.sql("DELETE FROM base_product_field WHERE id = :id").param("id", id).update();
    }

    public List<BaseFieldRow> listFields(String tenantId, String baseProductId) {
        return jdbc.sql("SELECT " + FIELD_COLUMNS + """
                         FROM base_product_field
                         WHERE tenant_id = :tenantId AND base_product_id = :baseProductId
                         ORDER BY sort_order, field_key
                        """)
                .param("tenantId", tenantId).param("baseProductId", baseProductId)
                .query(this::mapField).list();
    }

    public Optional<BaseFieldRow> findField(String tenantId, String baseProductId, String fieldId) {
        return jdbc.sql("SELECT " + FIELD_COLUMNS + """
                         FROM base_product_field
                         WHERE tenant_id = :tenantId AND base_product_id = :baseProductId AND id = :id
                        """)
                .param("tenantId", tenantId).param("baseProductId", baseProductId).param("id", fieldId)
                .query(this::mapField).optional();
    }

    public boolean fieldKeyExists(String baseProductId, String fieldKey) {
        return jdbc.sql("""
                        SELECT COUNT(*) FROM base_product_field
                        WHERE base_product_id = :baseProductId AND field_key = :fieldKey
                        """)
                .param("baseProductId", baseProductId).param("fieldKey", fieldKey)
                .query(Long.class).single() > 0;
    }

    public int maxFieldOrder(String baseProductId) {
        Integer max = jdbc.sql("SELECT COALESCE(MAX(sort_order), 0) FROM base_product_field WHERE base_product_id = :id")
                .param("id", baseProductId).query(Integer.class).single();
        return max == null ? 0 : max;
    }

    private BaseProductRow mapBase(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        return new BaseProductRow(rs.getString("id"), rs.getString("tenant_id"),
                rs.getString("group_id"), rs.getString("field_mode"), rs.getString("name"),
                rs.getString("nick_name"), rs.getString("description"), rs.getString("status"),
                rs.getInt("sort_order"), rs.getString("schema_hash"),
                rs.getObject("created_at", LocalDateTime.class),
                rs.getObject("updated_at", LocalDateTime.class));
    }

    private BaseFieldRow mapField(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        return new BaseFieldRow(rs.getString("id"), rs.getString("tenant_id"),
                rs.getString("base_product_id"), rs.getString("field_key"), rs.getString("header"),
                rs.getString("display_name"), TagCodec.splitAliases(rs.getString("aliases")),
                rs.getString("value_type_id"), rs.getString("role_id"), TagCodec.decode(rs.getString("tags")),
                rs.getBoolean("required_flag"), rs.getBoolean("business_key"), rs.getBoolean("key_flag"),
                rs.getInt("sort_order"), rs.getString("remark"), rs.getString("format_hint"),
                rs.getString("clone_pattern"), rs.getString("validation_expr"),
                rs.getBoolean("blank_column"));
    }
}
