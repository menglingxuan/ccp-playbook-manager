package ac.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * Export column scope: 全部 / 仅管理字段 / 仅业务字段 / 自定义.
 *
 * <p>The custom list decides both the columns and their order, and the precheck reports exactly the
 * header the export will write.
 */
class ExportColumnsTest extends AbstractIntegrationTest {

    private static final String HEADER = "_TestCaseId,_Remarks,Trade ID,Trade Date,Notional";

    private final List<String> createdExports = new ArrayList<>();

    /** Product of the current probe batch, so a test can address its fields. */
    private String productId;

    @AfterEach
    void removeCreatedExports() {
        for (String exportId : createdExports) {
            api.delete("/api/exports/" + exportId);
        }
        createdExports.clear();
    }

    @Test
    void customColumnsAreWrittenInTheChosenOrder() {
        String batchId = probeBatch("cols_custom");

        JsonNode precheck = precheck(batchId, "CUSTOM", List.of("notional", "tradeId", "remarks"));
        assertThat(headers(precheck.get("headers"))).containsExactly("Notional", "Trade ID", "_Remarks");
        assertThat(precheck.get("valid").asBoolean()).isTrue();

        String exportId = exportRecord(batchId, "CUSTOM", List.of("notional", "tradeId", "remarks"));
        JsonNode preview = api.get("/api/exports/" + exportId + "/preview").json();
        assertThat(headers(preview.get("headers"))).containsExactly("Notional", "Trade ID", "_Remarks");
        // the first data row keeps the value of every chosen column
        assertThat(preview.get("rows").get(0).get(0).asString()).isEqualTo("1000");
        assertThat(preview.get("rows").get(0).get(1).asString()).startsWith("TC-");

        JsonNode stored = api.get("/api/exports").json().get("items").get(0);
        assertThat(stored.get("options").get("managedColumns").asString()).isEqualTo("CUSTOM");
        assertThat(headers(stored.get("options").get("columns")))
                .containsExactly("notional", "tradeId", "remarks");
    }

    @Test
    void theScopesPickTheRoleOfTheColumns() {
        String batchId = probeBatch("cols_scope");

        String managed = exportRecord(batchId, "MANAGED", List.of());
        assertThat(headers(api.get("/api/exports/" + managed + "/preview").json().get("headers")))
                .containsExactly("_TestCaseId", "_Remarks");

        String business = exportRecord(batchId, "BUSINESS", List.of());
        assertThat(headers(api.get("/api/exports/" + business + "/preview").json().get("headers")))
                .containsExactly("Trade ID", "Trade Date", "Notional");

        // the value of the previous releases still parses and means "business fields only"
        String legacy = exportRecord(batchId, "NONE", List.of());
        assertThat(headers(api.get("/api/exports/" + legacy + "/preview").json().get("headers")))
                .containsExactly("Trade ID", "Trade Date", "Notional");
    }

    @Test
    void customColumnsRejectAnEmptyOrUnknownSelection() {
        String batchId = probeBatch("cols_bad");

        assertThat(api.post("/api/exports/precheck", api.toJson(request(batchId, "CUSTOM", List.of())))
                .status()).as("no column chosen").isEqualTo(400);
        assertThat(api.post("/api/exports", api.toJson(request(batchId, "CUSTOM", List.of())))
                .status()).isEqualTo(400);
        assertThat(api.post("/api/exports/precheck",
                api.toJson(request(batchId, "CUSTOM", List.of("noSuchField")))).status()).isEqualTo(400);
        // an unknown scope is still rejected instead of silently falling back
        assertThat(api.post("/api/exports/precheck",
                api.toJson(request(batchId, "WHATEVER", List.of()))).status()).isEqualTo(400);
    }

    private JsonNode precheck(String batchId, String scope, List<String> columns) {
        var response = api.post("/api/exports/precheck", api.toJson(request(batchId, scope, columns)));
        assertThat(response.ok()).as(response.body()).isTrue();
        return response.json();
    }

    private String probeBatch(String prefix) {
        productId = productWithFields("MW", "IRS",
                List.of("testCaseId", "remarks", "tradeId", "tradeDate", "notional"));
        String suffix = UUID.randomUUID().toString().substring(0, 6);
        String csv = HEADER + "\n"
                + "TC-" + suffix + ",first,TC-" + suffix + ",2026-01-02,1000\n";
        var upload = api.upload("/api/uploads", prefix + "_" + suffix + ".csv",
                csv.getBytes(StandardCharsets.UTF_8));
        assertThat(upload.ok()).as(upload.body()).isTrue();
        var imported = api.post("/api/imports", api.toJson(Map.of(
                "uploadId", upload.json().get("uploadId").asString(), "force", false,
                "sheets", List.of(Map.of("sheetIndex", 0, "productId", productId)))));
        assertThat(imported.ok()).as(imported.body()).isTrue();
        return imported.json().get("batches").get(0).get("batchId").asString();
    }

    private Map<String, Object> request(String batchId, String scope, List<String> columns) {        Map<String, Object> options = new LinkedHashMap<>();
        options.put("delimiter", ",");
        options.put("quoteAll", false);
        options.put("managedColumns", scope);
        options.put("columns", columns);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("batchId", batchId);
        payload.put("options", options);
        payload.put("forceFormulaErrors", true);
        return payload;
    }

    private String exportRecord(String batchId, String scope, List<String> columns) {
        var created = api.post("/api/exports", api.toJson(request(batchId, scope, columns)));
        assertThat(created.ok()).as(created.body()).isTrue();
        String exportId = created.json().get("exportId").asString();
        createdExports.add(exportId);
        return exportId;
    }

    private static List<String> headers(JsonNode values) {
        List<String> result = new ArrayList<>();
        values.forEach(node -> result.add(node.asString()));
        return result;
    }
}
