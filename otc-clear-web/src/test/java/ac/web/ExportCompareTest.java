package ac.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * Export record comparison: read-only diff of two stored CSV records, nothing is stored.
 *
 * <p>The rows of an export carry no case identity, so only the row number and a column chosen per side
 * can align them.
 */
class ExportCompareTest extends AbstractIntegrationTest {

    @Test
    void comparesColumnsAndCellsByRowNumber() {
        String batchId = probeBatch("ec_a");
        String left = exportRecord(batchId);
        String right = exportRecord(batchId);

        JsonNode result = compare(left, Map.of("rightExportId", right, "mode", "VALUES", "align", "ROW"));
        assertThat(result.get("mode").asString()).isEqualTo("VALUES");
        assertThat(result.get("align").asString()).isEqualTo("ROW");
        assertThat(result.get("leftAlignField").isNull()).isTrue();
        // the same batch exported twice: identical columns and identical cells
        assertThat(result.get("summary").get("fieldsDifferent").asInt()).isZero();
        assertThat(result.get("summary").get("fieldsCompared").asInt()).isPositive();
        assertThat(result.get("summary").get("rowsDifferent").asInt()).isZero();
        assertThat(result.get("summary").get("rowsSame").asInt()).isPositive();
        assertThat(result.get("rows").get(0).get("key").asString()).isEqualTo("#1");

        // columns only: no row comparison at all
        JsonNode fields = compare(left, Map.of("rightExportId", right, "mode", "FIELDS"));
        assertThat(fields.get("mode").asString()).isEqualTo("FIELDS");
        assertThat(fields.get("rows")).isEmpty();
        assertThat(fields.get("fields")).isNotEmpty();
    }

    @Test
    void alignsRowsByAColumnChosenPerSide() {
        String batchId = probeBatch("ec_col");
        String left = exportRecord(batchId);
        String right = exportRecord(batchId);

        // both sides pair by the "Trade ID" column, the first header of the CSV
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("rightExportId", right);
        payload.put("mode", "VALUES");
        payload.put("align", "COLUMN");
        payload.put("leftFieldKey", "trade id#1");
        payload.put("rightFieldKey", "trade id#1");
        JsonNode result = compare(left, payload);
        assertThat(result.get("align").asString()).isEqualTo("COLUMN");
        assertThat(result.get("leftAlignField").get("key").asString()).isEqualTo("trade id#1");
        assertThat(result.get("leftAlignField").get("header").asString()).isEqualTo("Trade ID");
        assertThat(result.get("summary").get("rowsCompared").asInt()).isPositive();
        assertThat(result.get("summary").get("rowsLeftOnly").asInt()).isZero();
        assertThat(result.get("summary").get("rowsRightOnly").asInt()).isZero();
        // the alignment key is the cell text, not the row number
        assertThat(result.get("rows").get(0).get("key").asString()).doesNotStartWith("#");
    }

    @Test
    void comparesAnExportWithAnImportedBatch() {
        String batchId = probeBatch("ec_batch");
        String export = exportRecord(batchId);

        // the same data: the CSV holds the original texts, so both sides must agree
        JsonNode same = compare(export, Map.of("rightBatchId", batchId, "mode", "VALUES", "align", "ROW"));
        assertThat(same.get("right").get("kind").asString()).isEqualTo("BATCH");
        assertThat(same.get("left").get("kind").asString()).isEqualTo("EXPORT");
        assertThat(same.get("summary").get("fieldsDifferent").asInt()).isZero();
        assertThat(same.get("summary").get("rowsDifferent").asInt()).isZero();

        // aligning by a column of the product works across the two side kinds
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("rightBatchId", batchId);
        payload.put("mode", "VALUES");
        payload.put("align", "COLUMN");
        payload.put("leftFieldKey", "trade id#1");
        payload.put("rightFieldKey", "trade id#1");
        JsonNode byColumn = compare(export, payload);
        assertThat(byColumn.get("align").asString()).isEqualTo("COLUMN");
        assertThat(byColumn.get("rightAlignField").get("header").asString()).isEqualTo("Trade ID");
        assertThat(byColumn.get("summary").get("rowsCompared").asInt()).isEqualTo(2);
    }

    @Test
    void compareRejectsBadInput() {
        String batchId = probeBatch("ec_bad");
        String left = exportRecord(batchId);
        String right = exportRecord(batchId);

        assertThat(api.post("/api/exports/" + left + "/compare",
                api.toJson(Map.of("rightExportId", left))).status())
                .as("comparing a record with itself").isEqualTo(400);
        assertThat(api.post("/api/exports/" + left + "/compare",
                api.toJson(Map.of("rightExportId", "no-such-export"))).status()).isEqualTo(404);
        assertThat(api.post("/api/exports/" + left + "/compare",
                api.toJson(Map.of("rightExportId", right, "mode", "NOPE"))).status()).isEqualTo(400);
        // TESTCASE alignment does not exist for export rows
        assertThat(api.post("/api/exports/" + left + "/compare",
                api.toJson(Map.of("rightExportId", right, "align", "TESTCASE"))).status()).isEqualTo(400);
        assertThat(api.post("/api/exports/" + left + "/compare",
                api.toJson(Map.of("rightExportId", right, "align", "COLUMN"))).status()).isEqualTo(400);
        assertThat(api.post("/api/exports/" + left + "/compare",
                api.toJson(Map.of("rightExportId", right, "align", "COLUMN",
                        "leftFieldKey", "no such column", "rightFieldKey", "position id#1"))).status())
                .isEqualTo(400);
        assertThat(api.post("/api/exports/" + left + "/compare", api.toJson(Map.of())).status())
                .isEqualTo(400);
        // exactly one side to compare against
        assertThat(api.post("/api/exports/" + left + "/compare",
                api.toJson(Map.of("rightExportId", right, "rightBatchId", "some-batch"))).status())
                .isEqualTo(400);
        assertThat(api.post("/api/exports/" + left + "/compare",
                api.toJson(Map.of("rightBatchId", "no-such-batch"))).status()).isEqualTo(404);
    }

    private JsonNode compare(String left, Map<String, Object> payload) {
        var response = api.post("/api/exports/" + left + "/compare", api.toJson(payload));
        assertThat(response.ok()).as(response.body()).isTrue();
        return response.json();
    }

    /** Records created by the current test, removed afterwards so other export tests stay independent. */
    private final List<String> created = new java.util.ArrayList<>();

    @org.junit.jupiter.api.AfterEach
    void removeCreatedRecords() {
        for (String exportId : created) {
            api.delete("/api/exports/" + exportId);
        }
        created.clear();
    }

    /** Small batch of two rows, used as the source of the compared export records. */
    private String probeBatch(String prefix) {
        String suffix = java.util.UUID.randomUUID().toString().substring(0, 6);
        String product = productWithFields("MW", "IRS",
                List.of("tradeId", "tradeDate", "notional", "notionalCurrency"));
        String header = "Trade ID,Trade Date,Notional,Notional Currency";
        String csv = header + "\n"
                + "EC-" + suffix + "-1,2026-01-02,1000,USD\n"
                + "EC-" + suffix + "-2,2026-02-03,2000,EUR\n";
        var upload = api.upload("/api/uploads", prefix + "_" + suffix + ".csv",
                csv.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertThat(upload.ok()).as(upload.body()).isTrue();
        var imported = api.post("/api/imports", api.toJson(Map.of(
                "uploadId", upload.json().get("uploadId").asString(), "force", false,
                "sheets", List.of(Map.of("sheetIndex", 0, "productId", product)))));
        assertThat(imported.ok()).as(imported.body()).isTrue();
        return imported.json().get("batches").get(0).get("batchId").asString();
    }

    /** Exports the batch once and returns the new record id. */
    private String exportRecord(String batchId) {
        var createdResponse = api.post("/api/exports", api.toJson(Map.of(
                "scopeType", "BATCH", "batchId", batchId, "delimiter", ",", "quoteAll", false,
                "managedColumns", "NONE", "bom", false, "lineEnding", "CRLF",
                "forceFormulaErrors", true)));
        assertThat(createdResponse.ok()).as(createdResponse.body()).isTrue();
        String exportId = createdResponse.json().get("exportId").asString();
        created.add(exportId);
        return exportId;
    }
}
