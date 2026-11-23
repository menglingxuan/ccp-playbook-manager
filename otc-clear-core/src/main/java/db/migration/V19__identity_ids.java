package db.migration;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/**
 * Replaces the natural {@code code} keys of the dictionaries and base products with generated ids.
 *
 * <p>Meta sets and meta items get a UUID primary key, every reference (item to set, field to value
 * type and role, field tags, validation expressions, product to base product) is rewritten to point
 * at those ids, and the {@code code} columns are dropped. The values the application itself relies
 * on keep fixed ids, so a restored backup and a fresh install agree on them.
 */
public class V19__identity_ids extends BaseJavaMigration {

    /** Fixed ids of the built-in sets and values, mirrored by {@code ac.core.service.meta.RequiredMeta}. */
    private static final Map<String, String> SET_IDS = new LinkedHashMap<>();

    private static final Map<String, String> ITEM_IDS = new LinkedHashMap<>();

    static {
        SET_IDS.put("VALUE_TYPE", "10000000-0000-4000-8000-000000000001");
        SET_IDS.put("FIELD_ROLE", "10000000-0000-4000-8000-000000000002");
        ITEM_IDS.put("VALUE_TYPE/TEXT", "20000000-0000-4000-8000-000000000001");
        ITEM_IDS.put("VALUE_TYPE/INTEGER", "20000000-0000-4000-8000-000000000002");
        ITEM_IDS.put("VALUE_TYPE/DECIMAL", "20000000-0000-4000-8000-000000000003");
        ITEM_IDS.put("VALUE_TYPE/DATE", "20000000-0000-4000-8000-000000000004");
        ITEM_IDS.put("VALUE_TYPE/TIME", "20000000-0000-4000-8000-000000000005");
        ITEM_IDS.put("VALUE_TYPE/DATETIME", "20000000-0000-4000-8000-000000000006");
        ITEM_IDS.put("VALUE_TYPE/BOOLEAN", "20000000-0000-4000-8000-000000000007");
        ITEM_IDS.put("FIELD_ROLE/BUSINESS", "30000000-0000-4000-8000-000000000001");
        ITEM_IDS.put("FIELD_ROLE/MANAGED", "30000000-0000-4000-8000-000000000002");
    }

    /** Name of the seeded tag dictionary, which keeps a stable id just like the built-in sets. */
    private static final String FIELD_TAG_NAME = "字段标签";

    private static final String FIELD_TAG_SET_ID = "10000000-0000-4000-8000-000000000003";

    /** Type of the sets that hold validation rules. */
    private static final String VALIDATION_TYPE = "VALIDATION";

    @Override
    public void migrate(Context context) throws Exception {
        Connection connection = context.getConnection();
        Map<String, TenantSets> setsByTenant = rewriteMetaSets(connection);
        Map<String, TenantItems> itemsByTenant = rewriteMetaItems(connection, setsByTenant);
        rewriteFields(connection, "base_product_field", itemsByTenant);
        rewriteFields(connection, "product_field", itemsByTenant);
        rewriteExpressions(connection, itemsByTenant);
        dropBaseProductCode(connection);
    }

    /** Sets of one tenant: the generated id and the type of each old set code. */
    private record TenantSets(Map<String, String> ids, Map<String, String> types) {

        String id(String setCode) {
            return ids.get(setCode);
        }

        /** True when the set holds validation rules, whose codes an expression may reference. */
        boolean holdsRules(String setCode) {
            return VALIDATION_TYPE.equals(types.get(setCode));
        }
    }

    /**
     * Items of one tenant.
     *
     * @param bySet generated id of every item, keyed by {@code SET_CODE/ITEM_CODE}
     * @param tags  generated id of every tag item, keyed by the tag code
     * @param rules generated id of every rule item, keyed by the rule code
     */
    private record TenantItems(Map<String, String> bySet, Map<String, String> tags, Map<String, String> rules) {
    }

    // ------------------------------------------------------------------ meta sets

    private Map<String, TenantSets> rewriteMetaSets(Connection connection) throws SQLException {
        execute(connection, "ALTER TABLE meta_set ADD COLUMN id VARCHAR(36)");
        Map<String, TenantSets> byTenant = new LinkedHashMap<>();
        for (String[] row : rows(connection, "SELECT tenant_id, code, name, set_type FROM meta_set")) {
            String tenantId = row[0];
            String code = row[1];
            String fixed = SET_IDS.get(normalize(code));
            if (fixed == null && FIELD_TAG_NAME.equals(row[2] == null ? "" : row[2].trim())) {
                fixed = FIELD_TAG_SET_ID;
            }
            String id = fixed == null ? UUID.randomUUID().toString() : fixed;
            TenantSets sets = byTenant.computeIfAbsent(tenantId,
                    key -> new TenantSets(new LinkedHashMap<>(), new LinkedHashMap<>()));
            sets.ids().put(code, id);
            sets.types().put(code, normalize(row[3]));
            update(connection, "UPDATE meta_set SET id = ? WHERE tenant_id = ? AND code = ?", id, tenantId,
                    code);
        }
        execute(connection, "ALTER TABLE meta_set ALTER COLUMN id SET NOT NULL");
        execute(connection, "ALTER TABLE meta_set DROP CONSTRAINT pk_meta_set");
        execute(connection, "ALTER TABLE meta_set ADD CONSTRAINT pk_meta_set PRIMARY KEY (id)");
        execute(connection, "CREATE INDEX ix_meta_set_tenant ON meta_set (tenant_id, sort_order)");
        execute(connection, "ALTER TABLE meta_set DROP COLUMN code");
        return byTenant;
    }

    // ------------------------------------------------------------------ meta items

    private Map<String, TenantItems> rewriteMetaItems(Connection connection,
            Map<String, TenantSets> setsByTenant) throws SQLException {
        execute(connection, "ALTER TABLE meta_item ADD COLUMN id VARCHAR(36)");
        execute(connection, "ALTER TABLE meta_item ADD COLUMN set_id VARCHAR(36)");
        execute(connection, "ALTER TABLE meta_item ADD COLUMN ref_set_id VARCHAR(36)");
        Map<String, TenantItems> byTenant = new LinkedHashMap<>();
        for (String[] row : rows(connection, "SELECT tenant_id, set_code, code, ref_set_code FROM meta_item")) {
            String tenantId = row[0];
            String setCode = row[1];
            String code = row[2];
            String refSetCode = row[3];
            TenantSets sets = setsByTenant.getOrDefault(tenantId,
                    new TenantSets(Map.of(), Map.of()));
            String setId = sets.id(setCode);
            if (setId == null) {
                throw new IllegalStateException(
                        "meta_item " + tenantId + "/" + setCode + "/" + code + " points at a missing set");
            }
            String fixed = ITEM_IDS.get(key(setCode, code));
            String id = fixed == null ? UUID.randomUUID().toString() : fixed;
            TenantItems items = byTenant.computeIfAbsent(tenantId,
                    key -> new TenantItems(new LinkedHashMap<>(), new LinkedHashMap<>(), new LinkedHashMap<>()));
            items.bySet().put(key(setCode, code), id);
            if (FIELD_TAG_SET_ID.equals(setId)) {
                items.tags().put(normalize(code), id);
            }
            if (sets.holdsRules(setCode)) {
                items.rules().put(normalize(code), id);
            }
            update(connection, """
                    UPDATE meta_item SET id = ?, set_id = ?, ref_set_id = ?
                    WHERE tenant_id = ? AND set_code = ? AND code = ?
                    """, id, setId, refSetCode == null ? null : sets.id(refSetCode), tenantId, setCode, code);
        }
        execute(connection, "ALTER TABLE meta_item ALTER COLUMN id SET NOT NULL");
        execute(connection, "ALTER TABLE meta_item ALTER COLUMN set_id SET NOT NULL");
        // the content of a tag item only mirrored its dropped code, so the label carries the value
        execute(connection, "UPDATE meta_item SET content = NULL WHERE set_id = '" + FIELD_TAG_SET_ID + "'");
        execute(connection, "ALTER TABLE meta_item DROP CONSTRAINT pk_meta_item");
        execute(connection, "ALTER TABLE meta_item ADD CONSTRAINT pk_meta_item PRIMARY KEY (id)");
        execute(connection, "DROP INDEX ix_meta_item_set");
        execute(connection, "CREATE INDEX ix_meta_item_set ON meta_item (tenant_id, set_id, sort_order)");
        return byTenant;
    }

    // ------------------------------------------------------------------ field references

    /** Rewrites the value type, role and tag references of one field table, then drops the old columns. */
    private void rewriteFields(Connection connection, String table,
            Map<String, TenantItems> itemsByTenant) throws SQLException {
        execute(connection, "ALTER TABLE " + table + " ADD COLUMN value_type_id VARCHAR(36)");
        execute(connection, "ALTER TABLE " + table + " ADD COLUMN role_id VARCHAR(36)");
        execute(connection, "ALTER TABLE " + table + " ALTER COLUMN tags SET DATA TYPE VARCHAR(1000)");
        List<String[]> fieldRows = rows(connection,
                "SELECT tenant_id, id, value_type_code, role_code, tags FROM " + table);
        for (String[] row : fieldRows) {
            String tenantId = row[0];
            String fieldId = row[1];
            String valueTypeCode = row[2];
            String roleCode = row[3];
            TenantItems items = itemsByTenant.getOrDefault(tenantId,
                    new TenantItems(Map.of(), Map.of(), Map.of()));
            String valueTypeId = items.bySet().get(key("VALUE_TYPE", valueTypeCode));
            String roleId = items.bySet().get(key("FIELD_ROLE", roleCode));
            if (valueTypeId == null || roleId == null) {
                throw new IllegalStateException(table + " " + fieldId + " references the unknown meta values "
                        + valueTypeCode + " / " + roleCode);
            }
            update(connection, "UPDATE " + table + " SET value_type_id = ?, role_id = ?, tags = ? WHERE id = ?",
                    valueTypeId, roleId, rewriteTagCodes(items.tags(), row[4]), fieldId);
        }
        execute(connection, "ALTER TABLE " + table + " ALTER COLUMN value_type_id SET NOT NULL");
        execute(connection, "ALTER TABLE " + table + " ALTER COLUMN role_id SET NOT NULL");
        execute(connection, "ALTER TABLE " + table + " DROP COLUMN value_type_code");
        execute(connection, "ALTER TABLE " + table + " DROP COLUMN role_code");
        execute(connection,
                "CREATE INDEX ix_" + table + "_value_type ON " + table + " (tenant_id, value_type_id)");
    }

    /** Maps the comma separated tag codes of one field to item ids. */
    private String rewriteTagCodes(Map<String, String> tagIds, String tags) {
        if (tags == null || tags.isBlank()) {
            return null;
        }
        List<String> resolved = new ArrayList<>();
        for (String token : tags.split(",")) {
            String trimmed = token.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            String id = tagIds.get(normalize(trimmed));
            if (id != null && !resolved.contains(id)) {
                resolved.add(id);
            }
        }
        return resolved.isEmpty() ? null : String.join(",", resolved);
    }

    // ------------------------------------------------------------------ validation expressions

    /** Rule codes inside a stored expression become rule ids. */
    private void rewriteExpressions(Connection connection, Map<String, TenantItems> itemsByTenant)
            throws SQLException {
        for (String table : List.of("base_product_field", "product_field")) {
            List<String[]> expressionRows = rows(connection,
                    "SELECT tenant_id, id, validation_expr FROM " + table + " WHERE validation_expr IS NOT NULL");
            for (String[] row : expressionRows) {
                TenantItems items = itemsByTenant.getOrDefault(row[0],
                        new TenantItems(Map.of(), Map.of(), Map.of()));
                String expression = row[2];
                String rewritten = rewriteExpression(items.rules(), expression);
                if (!rewritten.equals(expression)) {
                    update(connection, "UPDATE " + table + " SET validation_expr = ? WHERE id = ?", rewritten,
                            row[1]);
                }
            }
        }
    }

    private String rewriteExpression(Map<String, String> ruleIds, String expression) {
        StringBuilder result = new StringBuilder(expression.length() + 64);
        StringBuilder token = new StringBuilder();
        for (int index = 0; index < expression.length(); index++) {
            char current = expression.charAt(index);
            if (Character.isLetterOrDigit(current) || current == '_' || current == '-' || current == '.') {
                token.append(current);
                continue;
            }
            appendToken(result, ruleIds, token);
            result.append(current);
        }
        appendToken(result, ruleIds, token);
        return result.toString();
    }

    private void appendToken(StringBuilder result, Map<String, String> ruleIds, StringBuilder token) {
        if (token.length() == 0) {
            return;
        }
        String text = token.toString();
        token.setLength(0);
        String upper = normalize(text);
        if ("AND".equals(upper) || "OR".equals(upper) || "NOT".equals(upper)) {
            result.append(text);
            return;
        }
        result.append(ruleIds.getOrDefault(upper, text));
    }

    // ------------------------------------------------------------------ base product code

    private void dropBaseProductCode(Connection connection) throws SQLException {
        execute(connection, "ALTER TABLE product DROP COLUMN base_product_code");
        execute(connection, "ALTER TABLE base_product DROP CONSTRAINT uq_base_product");
        execute(connection, "ALTER TABLE base_product DROP COLUMN code");
        execute(connection,
                "CREATE INDEX ix_base_product_name ON base_product (tenant_id, platform_code, name)");
    }

    // ------------------------------------------------------------------ helpers

    private static String key(String setCode, String code) {
        return normalize(setCode) + "/" + normalize(code);
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private static List<String[]> rows(Connection connection, String sql) throws SQLException {
        List<String[]> rows = new ArrayList<>();
        try (Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery(sql)) {
            int columns = rs.getMetaData().getColumnCount();
            while (rs.next()) {
                String[] row = new String[columns];
                for (int i = 0; i < columns; i++) {
                    row[i] = rs.getString(i + 1);
                }
                rows.add(row);
            }
        }
        return rows;
    }

    private static void update(Connection connection, String sql, Object... params) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                statement.setObject(i + 1, params[i]);
            }
            statement.executeUpdate();
        }
    }
}
