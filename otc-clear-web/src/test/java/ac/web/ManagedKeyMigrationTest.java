package ac.web;

import static org.assertj.core.api.Assertions.assertThat;

import ac.core.service.cases.ManagedColumnKeyMigration;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/** The one time rewrite of the managed column keys inside the stored case documents. */
class ManagedKeyMigrationTest extends AbstractIntegrationTest {

    @Autowired
    private ManagedColumnKeyMigration migration;

    @Autowired
    private DataSource dataSource;

    private static String suffix() {
        return UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }

    @Test
    void legacyManagedKeysAreRewrittenToTheDeclaredHeader() throws Exception {
        // a managed column that the first releases stored under their fixed remarks key
        String baseId = createBaseProduct("CFETS",
                Map.of("name", "KEYMIG " + suffix())).get("id").asString();
        var remark = api.post("/api/catalog/base-products/" + baseId + "/fields", api.toJson(Map.of(
                "header", "Remark", "valueTypeId", valueType("TEXT"), "roleId", role("MANAGED"),
                "required", false, "sortOrder", 1)));
        assertThat(remark.ok()).as(remark.body()).isTrue();
        String trade = api.post("/api/catalog/base-products/" + baseId + "/fields", api.toJson(Map.of(
                "header", "Trade Ref", "valueTypeId", valueType("TEXT"), "roleId", role("BUSINESS"),
                "required", false, "sortOrder", 2))).json().get("id").asString();
        assertThat(trade).isNotBlank();
        String productId = api.post("/api/catalog/base-products/" + baseId + "/products",
                api.toJson(Map.of("name", "KEYMIGP " + suffix()))).json().get("id").asString();

        String csv = "Trade Ref,Remark\nTR-9,typed note\n";
        var upload = api.upload("/api/uploads", "keymig_" + suffix() + ".csv",
                csv.getBytes(StandardCharsets.UTF_8));
        assertThat(upload.ok()).as(upload.body()).isTrue();
        var imported = api.post("/api/imports", api.toJson(Map.of(
                "uploadId", upload.json().get("uploadId").asString(), "force", false,
                "sheets", List.of(Map.of("sheetIndex", 0, "productId", productId)))));
        assertThat(imported.ok()).as(imported.body()).isTrue();
        String batchId = imported.json().get("batches").get(0).get("batchId").asString();
        String caseId = api.get("/api/batches/" + batchId + "/cases?size=5").json()
                .get("items").get(0).get("id").asString();
        assertThat(caseDetail(caseId).toString()).contains("typed note");

        // a row stored by a release that still keyed the column as "_Remarks"
        storeLegacyKeys(caseId, """
                {"data":{"tradeRef":"TR-9"},"managed":{"_Remarks":"legacy note"}}
                """, """
                {"fields":{},"managed":{"_Remarks":"=SUM(1)"}}
                """);
        JsonNode before = caseDetail(caseId);
        assertThat(before.get("managed").has("_Remarks")).isTrue();
        assertThat(before.get("managed").has("Remark")).isFalse();

        assertThat(migration.migrate("default")).isGreaterThanOrEqualTo(1);

        JsonNode migrated = caseDetail(caseId);
        assertThat(migrated.get("managed").get("Remark").asString()).isEqualTo("legacy note");
        assertThat(migrated.get("managed").has("_Remarks")).isFalse();
        assertThat(migrated.get("managedFormulas").get("Remark").asString()).isEqualTo("=SUM(1)");
        assertThat(migrated.get("managedFormulas").has("_Remarks")).isFalse();
        assertThat(storedRawJson(caseId)).contains("\"Remark\":\"legacy note\"")
                .doesNotContain("_Remarks");
        // a second run has nothing left to move
        assertThat(migration.migrate("default")).isZero();
    }

    private JsonNode caseDetail(String caseId) {
        var response = api.get("/api/cases/" + caseId);
        assertThat(response.ok()).as(response.body()).isTrue();
        return response.json();
    }

    private String storedRawJson(String caseId) throws Exception {
        try (Connection connection = dataSource.getConnection();
                PreparedStatement statement = connection.prepareStatement(
                        "SELECT raw_json FROM test_case WHERE tenant_id = ? AND id = ?")) {
            statement.setString(1, "default");
            statement.setString(2, caseId);
            try (var rows = statement.executeQuery()) {
                assertThat(rows.next()).isTrue();
                return rows.getString(1);
            }
        }
    }

    /** Writes the stored documents of one row with the keys the first releases used. */
    private void storeLegacyKeys(String caseId, String rawJson, String formulaJson) throws Exception {
        try (Connection connection = dataSource.getConnection();
                PreparedStatement statement = connection.prepareStatement("""
                        UPDATE test_case SET managed_json = ?, raw_json = ?, formula_json = ?
                        WHERE tenant_id = ? AND id = ?
                        """)) {
            statement.setString(1, "{\"_Remarks\":\"legacy note\"}");
            statement.setString(2, rawJson.trim());
            statement.setString(3, formulaJson.trim());
            statement.setString(4, "default");
            statement.setString(5, caseId);
            assertThat(statement.executeUpdate()).isEqualTo(1);
        }
    }
}
