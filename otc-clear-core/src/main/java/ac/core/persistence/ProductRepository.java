package ac.core.persistence;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** SQL access for {@code product} and {@code product_field}. */
@Repository
public class ProductRepository {

    private final JdbcClient jdbc;

    public ProductRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Concrete product row derived from a base product. */
    public record ProductRow(String id, String tenantId, String baseProductId,
            String name, String nickName, String description, String status,
            boolean strictMatch, String schemaHash, LocalDateTime createdAt, LocalDateTime updatedAt) {
    }

    /**
     * Product field row.
     *
     * @param baseFieldId inherited definition the row was copied from, {@code null} for a field the
     *                    product defines itself (a product of a standalone base product)
     * @param blankColumn true when the field was created from a column that carries no header name,
     *                    the mark that keeps the product in strict matching mode
     */
    public record ProductFieldRow(String id, String tenantId, String productId, String baseFieldId,
            String fieldKey, String header, String displayName, List<String> aliases, String valueTypeId,
            String roleId, List<String> tags, boolean required, boolean businessKey, boolean keyFlag,
            int sortOrder, String remark, String formatHint, String clonePattern, String validationExpr,
            boolean blankColumn) {
    }

    private static final String PRODUCT_COLUMNS = """
            id, tenant_id, base_product_id, name, nick_name, description, status,
            strict_match, schema_hash, created_at, updated_at
            """;

    private static final String FIELD_COLUMNS = """
            id, tenant_id, product_id, base_field_id, field_key, header, display_name, aliases,
            value_type_id, role_id, tags, required_flag, business_key, key_flag, sort_order, remark,
            format_hint, clone_pattern, validation_expr, blank_column
            """;

    public void insert(ProductRow row) {
        jdbc.sql("""
                        INSERT INTO product (id, tenant_id, base_product_id,
                            name, nick_name, description, status, strict_match, schema_hash,
                            created_at, updated_at)
                        VALUES (:id, :tenantId, :baseProductId,
                            :name, :nickName, :description, :status, :strictMatch, :schemaHash,
                            :createdAt, :updatedAt)
                        """)
                .param("id", row.id()).param("tenantId", row.tenantId())
                .param("baseProductId", row.baseProductId())
                .param("name", row.name()).param("nickName", row.nickName())
                .param("description", row.description()).param("status", row.status())
                .param("strictMatch", row.strictMatch())
                .param("schemaHash", row.schemaHash()).param("createdAt", row.createdAt())
                .param("updatedAt", row.updatedAt()).update();
    }

    public void update(String id, String name, String nickName, String description, boolean strictMatch,
            LocalDateTime updatedAt) {
        jdbc.sql("""
                        UPDATE product SET name = :name, nick_name = :nickName, description = :description,
                            strict_match = :strictMatch, updated_at = :updatedAt
                        WHERE id = :id
                        """)
                .param("name", name).param("nickName", nickName).param("description", description)
                .param("strictMatch", strictMatch)
                .param("updatedAt", updatedAt).param("id", id).update();
    }

    public void updateSchemaHash(String id, String schemaHash, LocalDateTime updatedAt) {
        jdbc.sql("UPDATE product SET schema_hash = :schemaHash, updated_at = :updatedAt WHERE id = :id")
                .param("schemaHash", schemaHash).param("updatedAt", updatedAt).param("id", id).update();
    }

    /**
     * Turns strict matching on for every product of one base product.
     *
     * <p>Used when the base definition gains a column without a header name: a definition holding one
     * stays in strict mode, so its products have to follow.
     *
     * @return number of products that were not strict before
     */
    public int setStrictMatchByBaseProduct(String tenantId, String baseProductId, LocalDateTime updatedAt) {
        return jdbc.sql("""
                        UPDATE product SET strict_match = TRUE, updated_at = :updatedAt
                        WHERE tenant_id = :tenantId AND base_product_id = :baseProductId
                            AND strict_match = FALSE
                        """)
                .param("tenantId", tenantId).param("baseProductId", baseProductId)
                .param("updatedAt", updatedAt).update();
    }

    public void delete(String id) {
        jdbc.sql("DELETE FROM product_field WHERE product_id = :id").param("id", id).update();
        jdbc.sql("DELETE FROM product WHERE id = :id").param("id", id).update();
    }

    public Optional<ProductRow> findById(String tenantId, String id) {
        return jdbc.sql("SELECT " + PRODUCT_COLUMNS + " FROM product WHERE tenant_id = :tenantId AND id = :id")
                .param("tenantId", tenantId).param("id", id).query(this::mapProduct).optional();
    }

    public Optional<ProductRow> findByName(String tenantId, String baseProductId, String name) {
        return jdbc.sql("SELECT " + PRODUCT_COLUMNS + """
                         FROM product
                         WHERE tenant_id = :tenantId AND base_product_id = :baseProductId
                             AND LOWER(name) = LOWER(:name) AND status = 'ACTIVE'
                        """)
                .param("tenantId", tenantId).param("baseProductId", baseProductId).param("name", name)
                .query(this::mapProduct).optional();
    }

    public List<ProductRow> listByBaseProduct(String tenantId, String baseProductId) {
        return jdbc.sql("SELECT " + PRODUCT_COLUMNS + """
                         FROM product WHERE tenant_id = :tenantId AND base_product_id = :baseProductId
                         ORDER BY name
                        """)
                .param("tenantId", tenantId).param("baseProductId", baseProductId)
                .query(this::mapProduct).list();
    }

    /**
     * Tenants that own at least one base product or product.
     *
     * <p>The startup migrations walk these tenants; a definition-only tenant has no cases, so the
     * case table cannot be used to discover it.
     */
    public List<String> listTenantIds() {
        return jdbc.sql("""
                        SELECT tenant_id FROM base_product
                        UNION
                        SELECT tenant_id FROM product
                        ORDER BY tenant_id
                        """)
                .query(String.class).list();
    }

    public List<ProductRow> listActive(String tenantId) {
        return jdbc.sql("SELECT " + PRODUCT_COLUMNS + """
                         FROM product WHERE tenant_id = :tenantId AND status = 'ACTIVE'
                         ORDER BY base_product_id, name
                        """)
                .param("tenantId", tenantId).query(this::mapProduct).list();
    }

    public List<ProductRow> listAll(String tenantId) {
        return jdbc.sql("SELECT " + PRODUCT_COLUMNS + """
                         FROM product WHERE tenant_id = :tenantId
                         ORDER BY base_product_id, name
                        """)
                .param("tenantId", tenantId).query(this::mapProduct).list();
    }

    public long countByBaseProduct(String baseProductId) {
        return jdbc.sql("SELECT COUNT(*) FROM product WHERE base_product_id = :id")
                .param("id", baseProductId).query(Long.class).single();
    }

    /** True when another product of the base product already carries the name. */
    /** True when the product already declares the field key, used for the fields it defines itself. */
    public boolean fieldKeyExists(String productId, String fieldKey) {
        return jdbc.sql("""
                        SELECT COUNT(*) FROM product_field
                        WHERE product_id = :productId AND field_key = :fieldKey
                        """)
                .param("productId", productId).param("fieldKey", fieldKey)
                .query(Long.class).single() > 0;
    }

    public boolean nameTaken(String tenantId, String baseProductId, String name, String excludeId) {
        return jdbc.sql("""
                        SELECT COUNT(*) FROM product
                        WHERE tenant_id = :tenantId AND base_product_id = :baseProductId
                            AND LOWER(name) = LOWER(:name)
                            AND (:excludeId IS NULL OR id <> :excludeId)
                        """)
                .param("tenantId", tenantId).param("baseProductId", baseProductId).param("name", name)
                .param("excludeId", excludeId).query(Long.class).single() > 0;
    }

    /** True when another product of the base product already carries the nickname. */
    public boolean nickNameTaken(String tenantId, String baseProductId, String nickName, String excludeId) {
        return jdbc.sql("""
                        SELECT COUNT(*) FROM product
                        WHERE tenant_id = :tenantId AND base_product_id = :baseProductId
                            AND LOWER(nick_name) = LOWER(:nickName)
                            AND (:excludeId IS NULL OR id <> :excludeId)
                        """)
                .param("tenantId", tenantId).param("baseProductId", baseProductId)
                .param("nickName", nickName).param("excludeId", excludeId)
                .query(Long.class).single() > 0;
    }

    public void insertField(ProductFieldRow row, LocalDateTime now) {
        jdbc.sql("""
                        INSERT INTO product_field (id, tenant_id, product_id, base_field_id, field_key, header,
                            display_name, aliases, value_type_id, role_id, tags, required_flag, business_key,
                            key_flag, sort_order, remark, format_hint, clone_pattern, validation_expr,
                            blank_column, created_at, updated_at)
                        VALUES (:id, :tenantId, :productId, :baseFieldId, :fieldKey, :header, :displayName,
                            :aliases, :valueTypeId, :roleId, :tags, :required, :businessKey, :keyFlag,
                            :sortOrder, :remark, :formatHint, :clonePattern, :validationExpr, :blankColumn,
                            :now, :now)
                        """)
                .param("id", row.id()).param("tenantId", row.tenantId()).param("productId", row.productId())
                .param("baseFieldId", row.baseFieldId()).param("fieldKey", row.fieldKey())
                .param("header", row.header()).param("displayName", row.displayName())
                .param("aliases", TagCodec.encodeAliases(row.aliases()))
                .param("valueTypeId", row.valueTypeId()).param("roleId", row.roleId())
                .param("tags", TagCodec.encode(row.tags())).param("required", row.required())
                .param("businessKey", row.businessKey()).param("keyFlag", row.keyFlag())
                .param("blankColumn", row.blankColumn())
                .param("sortOrder", row.sortOrder())
                .param("remark", row.remark()).param("formatHint", row.formatHint())
                .param("clonePattern", row.clonePattern()).param("validationExpr", row.validationExpr())
                .param("now", now).update();
    }

    public void updateField(ProductFieldRow row, LocalDateTime updatedAt) {
        jdbc.sql("""
                        UPDATE product_field SET header = :header, display_name = :displayName,
                            aliases = :aliases, value_type_id = :valueTypeId, role_id = :roleId,
                            tags = :tags, required_flag = :required, business_key = :businessKey,
                            key_flag = :keyFlag, blank_column = :blankColumn, sort_order = :sortOrder,
                            remark = :remark, format_hint = :formatHint, clone_pattern = :clonePattern,
                            validation_expr = :validationExpr, updated_at = :updatedAt
                        WHERE id = :id
                        """)
                .param("header", row.header()).param("displayName", row.displayName())
                .param("aliases", TagCodec.encodeAliases(row.aliases()))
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
        jdbc.sql("UPDATE product_field SET sort_order = :sortOrder, updated_at = :updatedAt WHERE id = :id")
                .param("sortOrder", sortOrder).param("updatedAt", updatedAt).param("id", id).update();
    }

    /**
     * Marks one field as the key of the product, clearing the flag on its siblings.
     *
     * @param fieldId field to mark, {@code null} leaves the product without a key field
     */
    public void setKeyField(String tenantId, String productId, String fieldId, LocalDateTime updatedAt) {
        jdbc.sql("""
                        UPDATE product_field SET key_flag = FALSE, updated_at = :updatedAt
                        WHERE tenant_id = :tenantId AND product_id = :productId AND key_flag = TRUE
                        """)
                .param("tenantId", tenantId).param("productId", productId)
                .param("updatedAt", updatedAt).update();
        if (fieldId == null || fieldId.isBlank()) {
            return;
        }
        jdbc.sql("""
                        UPDATE product_field SET key_flag = TRUE, updated_at = :updatedAt
                        WHERE tenant_id = :tenantId AND product_id = :productId AND id = :id
                        """)
                .param("tenantId", tenantId).param("productId", productId).param("id", fieldId)
                .param("updatedAt", updatedAt).update();
    }

    public void deleteField(String id) {
        jdbc.sql("DELETE FROM product_field WHERE id = :id").param("id", id).update();
    }

    /** Removes every product copy of a base field; returns the number of affected rows. */
    public int deleteFieldsByBaseField(String baseFieldId) {
        return jdbc.sql("DELETE FROM product_field WHERE base_field_id = :baseFieldId")
                .param("baseFieldId", baseFieldId).update();
    }

    public List<ProductFieldRow> listFields(String tenantId, String productId) {
        return jdbc.sql("SELECT " + FIELD_COLUMNS + """
                         FROM product_field WHERE tenant_id = :tenantId AND product_id = :productId
                         ORDER BY sort_order, field_key
                        """)
                .param("tenantId", tenantId).param("productId", productId)
                .query(this::mapField).list();
    }

    public Optional<ProductFieldRow> findField(String tenantId, String productId, String fieldId) {
        return jdbc.sql("SELECT " + FIELD_COLUMNS + """
                         FROM product_field
                         WHERE tenant_id = :tenantId AND product_id = :productId AND id = :id
                        """)
                .param("tenantId", tenantId).param("productId", productId).param("id", fieldId)
                .query(this::mapField).optional();
    }

    private ProductRow mapProduct(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        return new ProductRow(rs.getString("id"), rs.getString("tenant_id"),
                rs.getString("base_product_id"), rs.getString("name"), rs.getString("nick_name"),
                rs.getString("description"), rs.getString("status"),
                rs.getBoolean("strict_match"), rs.getString("schema_hash"),
                rs.getObject("created_at", LocalDateTime.class),
                rs.getObject("updated_at", LocalDateTime.class));
    }

    private ProductFieldRow mapField(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        return new ProductFieldRow(rs.getString("id"), rs.getString("tenant_id"), rs.getString("product_id"),
                rs.getString("base_field_id"), rs.getString("field_key"), rs.getString("header"),
                rs.getString("display_name"), TagCodec.splitAliases(rs.getString("aliases")),
                rs.getString("value_type_id"), rs.getString("role_id"), TagCodec.decode(rs.getString("tags")),
                rs.getBoolean("required_flag"), rs.getBoolean("business_key"), rs.getBoolean("key_flag"),
                rs.getInt("sort_order"), rs.getString("remark"), rs.getString("format_hint"),
                rs.getString("clone_pattern"), rs.getString("validation_expr"),
                rs.getBoolean("blank_column"));
    }
}
