package ac.core.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** SQL access for the platform catalogue and the field meta information. */
@Repository
public class MetaRepository {

    private final JdbcClient jdbc;

    public MetaRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Platform reference row. */
    public record PlatformRow(String code, String name, String description, int sortOrder, boolean enabled) {
    }

    /** Meta set row; {@code setType} is {@code VALUE}, {@code FORMULA}, {@code TAG} or {@code VALIDATION}. */
    public record MetaSetRow(String id, String name, String nickName, String description, boolean builtIn,
            int sortOrder, String setType) {
    }

    /**
     * Meta item row; {@code refSetId} turns the item into a reference to another set, {@code content}
     * holds the value text (VALUE sets), the formula (FORMULA sets) or the pattern (VALIDATION sets),
     * {@code ruleType} is {@code REGEX} or {@code WILDCARD} for that pattern and {@code severity} is
     * {@code WARN} or {@code ERROR} for a rule that rejects a value.
     */
    public record MetaItemRow(String setId, String id, String label, String nickName, String refSetId,
            int sortOrder, boolean enabled, String remark, String content, String ruleType, String severity) {
    }

    public void upsertPlatform(PlatformRow row) {
        int updated = jdbc.sql("""
                        UPDATE platform SET name = :name, description = :description,
                            sort_order = :sortOrder, enabled = :enabled
                        WHERE code = :code
                        """)
                .param("name", row.name()).param("description", row.description())
                .param("sortOrder", row.sortOrder()).param("enabled", row.enabled())
                .param("code", row.code()).update();
        if (updated == 0) {
            jdbc.sql("""
                            INSERT INTO platform (code, name, description, sort_order, enabled)
                            VALUES (:code, :name, :description, :sortOrder, :enabled)
                            """)
                    .param("code", row.code()).param("name", row.name())
                    .param("description", row.description()).param("sortOrder", row.sortOrder())
                    .param("enabled", row.enabled()).update();
        }
    }

    public List<PlatformRow> platforms() {
        return jdbc.sql("SELECT code, name, description, sort_order, enabled FROM platform ORDER BY sort_order, code")
                .query((rs, rowNum) -> new PlatformRow(rs.getString("code"), rs.getString("name"),
                        rs.getString("description"), rs.getInt("sort_order"), rs.getBoolean("enabled")))
                .list();
    }

    public Optional<PlatformRow> platform(String code) {
        return jdbc.sql("SELECT code, name, description, sort_order, enabled FROM platform WHERE code = :code")
                .param("code", code)
                .query((rs, rowNum) -> new PlatformRow(rs.getString("code"), rs.getString("name"),
                        rs.getString("description"), rs.getInt("sort_order"), rs.getBoolean("enabled")))
                .optional();
    }

    // ------------------------------------------------------------------ meta sets

    public void insertSet(String tenantId, MetaSetRow row, LocalDateTime now) {
        jdbc.sql("""
                        INSERT INTO meta_set (id, tenant_id, name, nick_name, description, built_in,
                            sort_order, set_type, created_at, updated_at)
                        VALUES (:id, :tenantId, :name, :nickName, :description, :builtIn, :sortOrder,
                            :setType, :now, :now)
                        """)
                .param("id", row.id()).param("tenantId", tenantId).param("name", row.name())
                .param("nickName", row.nickName())
                .param("description", row.description()).param("builtIn", row.builtIn())
                .param("sortOrder", row.sortOrder()).param("setType", row.setType())
                .param("now", now).update();
    }

    public void updateSet(String tenantId, String setId, String name, String nickName, String description,
            int sortOrder, String setType, LocalDateTime now) {
        jdbc.sql("""
                        UPDATE meta_set SET name = :name, nick_name = :nickName, description = :description,
                            sort_order = :sortOrder, set_type = :setType, updated_at = :now
                        WHERE tenant_id = :tenantId AND id = :setId
                        """)
                .param("name", name).param("nickName", nickName).param("description", description)
                .param("sortOrder", sortOrder).param("setType", setType).param("now", now)
                .param("tenantId", tenantId).param("setId", setId).update();
    }

    public void deleteSet(String tenantId, String setId) {
        jdbc.sql("DELETE FROM meta_item WHERE tenant_id = :tenantId AND set_id = :setId")
                .param("tenantId", tenantId).param("setId", setId).update();
        jdbc.sql("DELETE FROM meta_set WHERE tenant_id = :tenantId AND id = :setId")
                .param("tenantId", tenantId).param("setId", setId).update();
    }

    public List<MetaSetRow> sets(String tenantId) {
        return jdbc.sql("""
                        SELECT id, name, nick_name, description, built_in, sort_order, set_type FROM meta_set
                        WHERE tenant_id = :tenantId ORDER BY sort_order, name
                        """)
                .param("tenantId", tenantId)
                .query(this::mapSet).list();
    }

    public Optional<MetaSetRow> set(String tenantId, String setId) {
        return jdbc.sql("""
                        SELECT id, name, nick_name, description, built_in, sort_order, set_type FROM meta_set
                        WHERE tenant_id = :tenantId AND id = :setId
                        """)
                .param("tenantId", tenantId).param("setId", setId)
                .query(this::mapSet).optional();
    }

    public Optional<MetaSetRow> setByName(String tenantId, String name) {
        return jdbc.sql("""
                        SELECT id, name, nick_name, description, built_in, sort_order, set_type FROM meta_set
                        WHERE tenant_id = :tenantId AND LOWER(name) = LOWER(:name)
                        """)
                .param("tenantId", tenantId).param("name", name)
                .query(this::mapSet).optional();
    }

    /** True when another set of the tenant already carries the nickname. */
    public boolean setNickNameTaken(String tenantId, String nickName, String excludeId) {
        return jdbc.sql("""
                        SELECT COUNT(*) FROM meta_set
                        WHERE tenant_id = :tenantId AND LOWER(nick_name) = LOWER(:nickName)
                            AND (:excludeId IS NULL OR id <> :excludeId)
                        """)
                .param("tenantId", tenantId).param("nickName", nickName).param("excludeId", excludeId)
                .query(Long.class).single() > 0;
    }

    public boolean setExists(String tenantId, String setId) {
        return jdbc.sql("SELECT COUNT(*) FROM meta_set WHERE tenant_id = :tenantId AND id = :setId")
                .param("tenantId", tenantId).param("setId", setId).query(Long.class).single() > 0;
    }

    // ------------------------------------------------------------------ meta items

    public void insertItem(String tenantId, MetaItemRow row, LocalDateTime now) {
        jdbc.sql("""
                        INSERT INTO meta_item (id, tenant_id, set_id, label, nick_name, ref_set_id,
                            sort_order, enabled, remark, content, rule_type, severity, created_at, updated_at)
                        VALUES (:id, :tenantId, :setId, :label, :nickName, :refSetId, :sortOrder,
                            :enabled, :remark, :content, :ruleType, :severity, :now, :now)
                        """)
                .param("id", row.id()).param("tenantId", tenantId).param("setId", row.setId())
                .param("label", row.label()).param("nickName", row.nickName())
                .param("refSetId", row.refSetId())
                .param("sortOrder", row.sortOrder()).param("enabled", row.enabled())
                .param("remark", row.remark()).param("content", row.content())
                .param("ruleType", row.ruleType())
                .param("severity", row.severity() == null ? "WARN" : row.severity())
                .param("now", now).update();
    }

    public void updateItem(String tenantId, String setId, String itemId, String label, String nickName,
            String refSetId, int sortOrder, boolean enabled, String remark, String content,
            String ruleType, String severity, LocalDateTime now) {
        jdbc.sql("""
                        UPDATE meta_item SET label = :label, nick_name = :nickName,
                            ref_set_id = :refSetId, sort_order = :sortOrder,
                            enabled = :enabled, remark = :remark, content = :content, rule_type = :ruleType,
                            severity = :severity, updated_at = :now
                        WHERE tenant_id = :tenantId AND set_id = :setId AND id = :itemId
                        """)
                .param("label", label).param("nickName", nickName).param("refSetId", refSetId)
                .param("sortOrder", sortOrder)
                .param("enabled", enabled).param("remark", remark).param("content", content)
                .param("ruleType", ruleType).param("severity", severity)
                .param("now", now).param("tenantId", tenantId).param("setId", setId)
                .param("itemId", itemId).update();
    }

    public void deleteItem(String tenantId, String setId, String itemId) {
        jdbc.sql("DELETE FROM meta_item WHERE tenant_id = :tenantId AND set_id = :setId AND id = :itemId")
                .param("tenantId", tenantId).param("setId", setId).param("itemId", itemId).update();
    }

    public List<MetaItemRow> items(String tenantId, String setId) {
        return jdbc.sql("""
                        SELECT set_id, id, label, nick_name, ref_set_id, sort_order, enabled, remark, content,
                            rule_type, severity FROM meta_item
                        WHERE tenant_id = :tenantId AND set_id = :setId ORDER BY sort_order, label
                        """)
                .param("tenantId", tenantId).param("setId", setId)
                .query(this::mapItem).list();
    }

    public List<MetaItemRow> allItems(String tenantId) {
        return jdbc.sql("""
                        SELECT set_id, id, label, nick_name, ref_set_id, sort_order, enabled, remark, content,
                            rule_type, severity FROM meta_item
                        WHERE tenant_id = :tenantId ORDER BY set_id, sort_order, label
                        """)
                .param("tenantId", tenantId)
                .query(this::mapItem).list();
    }

    public Optional<MetaItemRow> item(String tenantId, String setId, String itemId) {
        return jdbc.sql("""
                        SELECT set_id, id, label, nick_name, ref_set_id, sort_order, enabled, remark, content,
                            rule_type, severity FROM meta_item
                        WHERE tenant_id = :tenantId AND set_id = :setId AND id = :itemId
                        """)
                .param("tenantId", tenantId).param("setId", setId).param("itemId", itemId)
                .query(this::mapItem).optional();
    }

    public Optional<MetaItemRow> itemById(String tenantId, String itemId) {
        return jdbc.sql("""
                        SELECT set_id, id, label, nick_name, ref_set_id, sort_order, enabled, remark, content,
                            rule_type, severity FROM meta_item
                        WHERE tenant_id = :tenantId AND id = :itemId
                        """)
                .param("tenantId", tenantId).param("itemId", itemId)
                .query(this::mapItem).optional();
    }

    public Optional<MetaItemRow> itemByLabel(String tenantId, String setId, String label) {
        return jdbc.sql("""
                        SELECT set_id, id, label, nick_name, ref_set_id, sort_order, enabled, remark, content,
                            rule_type, severity FROM meta_item
                        WHERE tenant_id = :tenantId AND set_id = :setId AND LOWER(label) = LOWER(:label)
                        """)
                .param("tenantId", tenantId).param("setId", setId).param("label", label)
                .query(this::mapItem).optional();
    }

    /** True when another item of the same set already carries the nickname. */
    public boolean itemNickNameTaken(String tenantId, String setId, String nickName, String excludeId) {
        return jdbc.sql("""
                        SELECT COUNT(*) FROM meta_item
                        WHERE tenant_id = :tenantId AND set_id = :setId
                            AND LOWER(nick_name) = LOWER(:nickName)
                            AND (:excludeId IS NULL OR id <> :excludeId)
                        """)
                .param("tenantId", tenantId).param("setId", setId).param("nickName", nickName)
                .param("excludeId", excludeId).query(Long.class).single() > 0;
    }

    public long itemCount(String tenantId, String setId) {
        return jdbc.sql("SELECT COUNT(*) FROM meta_item WHERE tenant_id = :tenantId AND set_id = :setId")
                .param("tenantId", tenantId).param("setId", setId).query(Long.class).single();
    }

    public Map<String, Long> itemCounts(String tenantId) {
        Map<String, Long> counts = new LinkedHashMap<>();
        jdbc.sql("""
                        SELECT set_id, COUNT(*) AS total FROM meta_item WHERE tenant_id = :tenantId
                        GROUP BY set_id
                        """)
                .param("tenantId", tenantId)
                .query(rs -> {
                    while (rs.next()) {
                        counts.put(rs.getString("set_id"), rs.getLong("total"));
                    }
                    return counts;
                });
        return counts;
    }

    private MetaSetRow mapSet(ResultSet rs, int rowNum) throws SQLException {
        return new MetaSetRow(rs.getString("id"), rs.getString("name"), rs.getString("nick_name"),
                rs.getString("description"), rs.getBoolean("built_in"), rs.getInt("sort_order"),
                rs.getString("set_type"));
    }

    private MetaItemRow mapItem(ResultSet rs, int rowNum) throws SQLException {
        return new MetaItemRow(rs.getString("set_id"), rs.getString("id"), rs.getString("label"),
                rs.getString("nick_name"), rs.getString("ref_set_id"), rs.getInt("sort_order"),
                rs.getBoolean("enabled"), rs.getString("remark"), rs.getString("content"),
                rs.getString("rule_type"), rs.getString("severity"));
    }
}
