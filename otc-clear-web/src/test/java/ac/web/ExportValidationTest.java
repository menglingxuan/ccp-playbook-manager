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
 * Rule validation of a stored export record: the rows are read back from the CSV archive, so a formula
 * column is checked on the value the file carries and nothing is stored.
 */
class ExportValidationTest extends AbstractIntegrationTest {

    /** Records created by the current test, removed afterwards so other export tests stay independent. */
    private final List<String> createdExports = new ArrayList<>();

    @AfterEach
    void removeCreatedExports() {
        for (String exportId : createdExports) {
            api.delete("/api/exports/" + exportId);
        }
        createdExports.clear();
    }

    @Test
    void validatesEveryRowOfAnExportRecord() {
        String product = productWithRule("tradeId", "TD-*");
        String batchId = importCsv(product, "exp_val", "Trade ID,Trade Date,Notional\n"
                + "TD-" + suffix() + ",2026-01-02,1000\nBAD-" + suffix() + ",2026-01-02,1000\n");
        String exportId = exportRecord(batchId);

        JsonNode result = api.get("/api/exports/" + exportId + "/validation").json();
        assertThat(result.get("scope").asString()).isEqualTo("EXPORT");
        assertThat(result.get("targetId").asString()).isEqualTo(exportId);
        assertThat(result.get("productId").asString()).isEqualTo(product);
        assertThat(result.get("rowsChecked").asInt()).isEqualTo(2);
        assertThat(result.get("rowsFailed").asInt()).isEqualTo(1);
        assertThat(result.get("rowsBlocked").asInt()).isZero();
        assertThat(result.get("truncated").asBoolean()).isFalse();
        JsonNode failure = result.get("failures").get(0);
        assertThat(failure.get("rowNo").asInt()).as("second data row").isEqualTo(2);
        assertThat(failure.get("failures").get(0).get("fieldKey").asString()).isEqualTo("tradeId");
        // the fields without a rule are reported the same way the case and batch panels report them
        assertThat(headers(result.get("unruledFields"))).contains("Notional").doesNotContain("Trade ID");
    }

    @Test
    void validatesOneRowOfAnExportRecord() {
        String product = productWithRule("tradeId", "TD-*");
        String batchId = importCsv(product, "exp_row", "Trade ID,Trade Date,Notional\n"
                + "TD-" + suffix() + ",2026-01-02,1000\nBAD-" + suffix() + ",2026-01-02,1000\n");
        String exportId = exportRecord(batchId);

        JsonNode passing = api.get("/api/exports/" + exportId + "/validation?row=1").json();
        assertThat(passing.get("rowsChecked").asInt()).isEqualTo(1);
        assertThat(passing.get("rowsFailed").asInt()).isZero();
        assertThat(passing.get("failures")).isEmpty();

        JsonNode failing = api.get("/api/exports/" + exportId + "/validation?row=2").json();
        assertThat(failing.get("rowsChecked").asInt()).isEqualTo(1);
        assertThat(failing.get("rowsFailed").asInt()).isEqualTo(1);
        assertThat(failing.get("failures").get(0).get("rowNo").asInt()).isEqualTo(2);
        assertThat(failing.get("failures").get(0).get("failures").get(0).get("value").asString())
                .startsWith("BAD-");

        // the switches of the shared panel are honoured here as well
        JsonNode ignoreCase = api.get("/api/exports/" + exportId + "/validation?row=2&ignoreCase=true").json();
        assertThat(ignoreCase.get("ignoreCase").asBoolean()).isTrue();
    }

    @Test
    void formulaCellsAreNotChecked() {
        String product = productWithRule("notional", "1000*");
        String batchId = importCsv(product, "exp_formula", "Trade ID,Trade Date,Notional\n"
                + "TD-" + suffix() + ",2026-01-02,1000\n");
        JsonNode probe = api.get("/api/batches/" + batchId + "/cases").json().get("items").get(0);
        String caseId = probe.get("id").asString();

        // a stored value that breaks the rule is reported: the check itself works on export cells
        assertThat(api.patch("/api/cases/" + caseId, api.toJson(Map.of(
                "version", probe.get("version").asInt(),
                "values", Map.of("notional", "5")))).ok()).isTrue();
        String storedExport = exportRecord(batchId);
        assertThat(api.get("/api/exports/" + storedExport + "/preview").json()
                .get("rows").get(0).get(2).asString()).isEqualTo("5");
        JsonNode storedResult = api.get("/api/exports/" + storedExport + "/validation").json();
        assertThat(storedResult.get("rowsFailed").asInt()).isEqualTo(1);
        assertThat(storedResult.get("formulaCells").asInt()).isZero();

        // the same value produced by a formula is left alone: a rule is written for the stored value
        JsonNode current = api.get("/api/cases/" + caseId).json();
        assertThat(api.patch("/api/cases/" + caseId, api.toJson(Map.of(
                "version", current.get("version").asInt(),
                "formulas", Map.of("notional", "=5")))).ok()).isTrue();
        String formulaExport = exportRecord(batchId);
        assertThat(api.get("/api/exports/" + formulaExport + "/preview").json()
                .get("rows").get(0).get(2).asString()).isEqualTo("5");
        JsonNode formulaResult = api.get("/api/exports/" + formulaExport + "/validation").json();
        assertThat(formulaResult.get("rowsFailed").asInt()).isZero();
        assertThat(formulaResult.get("failures")).isEmpty();
        assertThat(formulaResult.get("formulaCells").asInt()).isEqualTo(1);
        // the field still counts as ruled, it just carries nothing this run could check
        JsonNode notional = null;
        for (JsonNode stat : formulaResult.get("fields")) {
            if ("notional".equals(stat.get("fieldKey").asString())) {
                notional = stat;
            }
        }
        assertThat(notional).isNotNull();
        assertThat(notional.get("ruled").asBoolean()).isTrue();
        assertThat(notional.get("checked").asInt()).isZero();
    }

    @Test
    void unknownRecordOrRowAnswersNotFound() {        assertThat(api.get("/api/exports/no-such-export/validation").status()).isEqualTo(404);
        String product = productWithRule("tradeId", "TD-*");
        String exportId = exportRecord(importCsv(product, "exp_404", "Trade ID,Trade Date,Notional\n"
                + "TD-" + suffix() + ",2026-01-02,1000\n"));
        // one data row only, so row 2 does not exist
        assertThat(api.get("/api/exports/" + exportId + "/validation?row=2").status()).isEqualTo(404);
        assertThat(api.get("/api/exports/" + exportId + "/validation?row=1").status()).isEqualTo(200);
    }

    private static String suffix() {
        return UUID.randomUUID().toString().substring(0, 6);
    }

    /** Product of the MW/IRS base with three columns, one field bound to a wildcard rule. */
    private String productWithRule(String fieldKey, String pattern) {
        String setCode = createRuleSet();
        String rule = createRule(setCode, "EXPORT_PREFIX_" + suffix().toUpperCase(), "WILDCARD", pattern);
        String product = productWithFields("MW", "IRS", List.of("tradeId", "tradeDate", "notional"));
        bindRule(product, fieldKey, rule);
        return product;
    }

    private String createRuleSet() {
        String suffix = UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        return createMetaSet(Map.of("name", "VALIDATION_" + suffix, "type", "VALIDATION"));
    }

    private String createRule(String setCode, String label, String ruleType, String content) {
        return createMetaItem(setCode, Map.of("label", label, "content", content, "ruleType", ruleType));
    }

    private void bindRule(String productId, String fieldKey, String expression) {
        for (JsonNode field : api.get("/api/catalog/products/" + productId).json().get("fields")) {
            if (!fieldKey.equals(field.get("fieldKey").asString())) {
                continue;
            }
            var patched = api.patch("/api/catalog/products/" + productId + "/fields/"
                    + field.get("id").asString(), api.toJson(Map.of(
                    "required", field.get("required").asBoolean(),
                    "sortOrder", field.get("sortOrder").asInt(),
                    "validationExpr", expression)));
            assertThat(patched.ok()).as(patched.body()).isTrue();
            return;
        }
        throw new IllegalStateException("Field " + fieldKey + " not found on product " + productId);
    }

    private String importCsv(String productId, String fileNamePrefix, String csv) {
        var upload = api.upload("/api/uploads", fileNamePrefix + "_" + suffix() + ".csv",
                csv.getBytes(StandardCharsets.UTF_8));
        assertThat(upload.ok()).as(upload.body()).isTrue();
        var imported = api.post("/api/imports", api.toJson(Map.of(
                "uploadId", upload.json().get("uploadId").asString(), "force", false,
                "sheets", List.of(Map.of("sheetIndex", 0, "productId", productId)))));
        assertThat(imported.ok()).as(imported.body()).isTrue();
        return imported.json().get("batches").get(0).get("batchId").asString();
    }

    private String exportRecord(String batchId) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("scopeType", "BATCH");
        payload.put("batchId", batchId);
        payload.put("delimiter", ",");
        payload.put("quoteAll", false);
        payload.put("managedColumns", "NONE");
        payload.put("bom", false);
        payload.put("lineEnding", "CRLF");
        payload.put("forceFormulaErrors", true);
        var created = api.post("/api/exports", api.toJson(payload));
        assertThat(created.ok()).as(created.body()).isTrue();
        String exportId = created.json().get("exportId").asString();
        createdExports.add(exportId);
        return exportId;
    }

    private static List<String> headers(JsonNode texts) {
        List<String> result = new ArrayList<>();
        texts.forEach(node -> result.add(node.asString()));
        return result;
    }
}
