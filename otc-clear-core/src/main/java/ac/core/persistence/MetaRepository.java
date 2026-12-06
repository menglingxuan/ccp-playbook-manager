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

/** SQL access for the meta dictionaries and the field meta information. */
@Repository
public class MetaRepository {

    private final JdbcClient jdbc;

    public MetaRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Meta set row; {@code setType} is {@code VALUE}, {@code FORMULA}, {@code TAG} or {@code VALIDATION},
     * {@code groupId} is the {@code _META_SET_GROUP} value the set belongs to, {@code null} outside any
     * group and always {@code null} for the system and built-in sets.
     */
    public record MetaSetRow(String id, String name, String nickName, String description, boolean builtIn,
            int sortOrder, String setType, String groupId) {

        /** A row that belongs to no group, which is the state of every set without a grouping. */
        public MetaSetRow(String id, String name, String nickName, String description, boolean builtIn,
                int sortOrder, String setType) {
            this(id, name, nickName, description, builtIn, sortOrder, setType, null);
        }

        /** Same row inside another group. */
        public MetaSetRow withGroup(String newGroupId) {
            return new MetaSetRow(id, name, nickName, description, builtIn, sortOrder, setType, newGroupId);
        }

        /** Same row under another stored name. */
        public MetaSetRow withName(String newName) {
            return new MetaSetRow(id, newName, nickName, description, builtIn, sortOrder, setType, groupId);
        }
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

    // ------------------------------------------------------------------ meta sets

    public void insertSet(String tenantId, MetaSetRow row, LocalDateTime now) {
        jdbc.sql("""
                        INSERT INTO meta_set (id, tenant_id, name, nick_name, description, built_in,
                            sort_order, set_type, group_id, created_at, updated_at)
                        VALUES (:id, :tenantId, :name, :nickName, :description, :builtIn, :sortOrder,
                            :setType, :groupId, :now, :now)
                        """)
                .param("id", row.id()).param("tenantId", tenantId).param("name", row.name())
                .param("nickName", row.nickName())
                .param("description", row.description()).param("builtIn", row.builtIn())
                .param("sortOrder", row.sortOrder()).param("setType", row.setType())
                .param("groupId", row.groupId())
                .param("now", now).update();
    }

    public void updateSet(String tenantId, String setId, String name, String nickName, String description,
            int sortOrder, String setType, String groupId, LocalDateTime now) {
        jdbc.sql("""
                        UPDATE meta_set SET name = :name, nick_name = :nickName, description = :description,
                            sort_order = :sortOrder, set_type = :setType, group_id = :groupId,
                            updated_at = :now
                        WHERE tenant_id = :tenantId AND id = :setId
                        """)
                .param("name", name).param("nickName", nickName).param("description", description)
                .param("sortOrder", sortOrder).param("setType", setType).param("groupId", groupId)
                .param("now", now)
                .param("tenantId", tenantId).param("setId", setId).update();
    }

    /** Writes only the stored name, used when a group prefix changes for every set of the group. */
    public void updateSetName(String tenantId, String setId, String name, LocalDateTime now) {
        jdbc.sql("UPDATE meta_set SET name = :name, updated_at = :now WHERE tenant_id = :tenantId AND id = :setId")
                .param("name", name).param("now", now)
                .param("tenantId", tenantId).param("setId", setId).update();
    }

    public void deleteSet(String tenantId, String setId) {
        jdbc.sql("DELETE FROM meta_item WHERE tenant_id = :tenantId AND set_id = :setId")
                .param("tenantId", tenantId).param("setId", setId).update();
        jdbc.sql("DELETE FROM meta_set WHERE tenant_id = :tenantId AND id = :setId")
                .param("tenantId", tenantId).param("setId", setId).update();
    }

    /**
     * Sets of one tenant, grouped by owner: the system sets first, then the built-in sets the user
     * fills, then the sets the user created; each group keeps its own order.
     */
    public List<MetaSetRow> sets(String tenantId) {
        return jdbc.sql("""
                        SELECT id, name, nick_name, description, built_in, sort_order, set_type, group_id
                        FROM meta_set
                        WHERE tenant_id = :tenantId
                        ORDER BY CASE WHEN set_type = 'SYSTEM' THEN 0 WHEN built_in = TRUE THEN 1 ELSE 2 END,
                            sort_order, name
                        """)
                .param("tenantId", tenantId)
                .query(this::mapSet).list();
    }

    public Optional<MetaSetRow> set(String tenantId, String setId) {
        return jdbc.sql("""
                        SELECT id, name, nick_name, description, built_in, sort_order, set_type, group_id
                        FROM meta_set
                        WHERE tenant_id = :tenantId AND id = :setId
                        """)
                .param("tenantId", tenantId).param("setId", setId)
                .query(this::mapSet).optional();
    }

    public Optional<MetaSetRow> setByName(String tenantId, String name) {
        return jdbc.sql("""
                        SELECT id, name, nick_name, description, built_in, sort_order, set_type, group_id
                        FROM meta_set
                        WHERE tenant_id = :tenantId AND LOWER(name) = LOWER(:name)
                        """)
                .param("tenantId", tenantId).param("name", name)
                .query(this::mapSet).optional();
    }

    /** Sets that belong to one group of the dictionary. */
    public List<MetaSetRow> setsInGroup(String tenantId, String groupId) {
        return jdbc.sql("""
                        SELECT id, name, nick_name, description, built_in, sort_order, set_type, group_id
                        FROM meta_set
                        WHERE tenant_id = :tenantId AND group_id = :groupId
                        ORDER BY sort_order, name
                        """)
                .param("tenantId", tenantId).param("groupId", groupId)
                .query(this::mapSet).list();
    }

    /** Number of sets that belong to one group, used before a group may go away. */
    public long countSetsInGroup(String tenantId, String groupId) {
        return jdbc.sql("SELECT COUNT(*) FROM meta_set WHERE tenant_id = :tenantId AND group_id = :groupId")
                .param("tenantId", tenantId).param("groupId", groupId).query(Long.class).single();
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

    /** Writes only the order of one item; used when a set is reordered as a whole. */
    public void updateItemOrder(String tenantId, String setId, String itemId, int sortOrder,
            LocalDateTime now) {
        jdbc.sql("""
                        UPDATE meta_item SET sort_order = :sortOrder, updated_at = :now
                        WHERE tenant_id = :tenantId AND set_id = :setId AND id = :itemId
                        """)
                .param("sortOrder", sortOrder).param("now", now)
                .param("tenantId", tenantId).param("setId", setId).param("itemId", itemId).update();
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
                rs.getString("set_type"), rs.getString("group_id"));
    }

    private MetaItemRow mapItem(ResultSet rs, int rowNum) throws SQLException {
        return new MetaItemRow(rs.getString("set_id"), rs.getString("id"), rs.getString("label"),
                rs.getString("nick_name"), rs.getString("ref_set_id"), rs.getInt("sort_order"),
                rs.getBoolean("enabled"), rs.getString("remark"), rs.getString("content"),
                rs.getString("rule_type"), rs.getString("severity"));
    }
}
