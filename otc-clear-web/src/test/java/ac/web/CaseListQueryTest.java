package ac.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** Advanced search of one batch's case list: field references plus the operators of query.js. */
class CaseListQueryTest extends AbstractIntegrationTest {

    private static final String HEADER =
            "Case Id,Remark,Trade ID,Trade Date,Maturity Date,Notional,Notional Currency,Rate,Direction";

    private static final List<String> KEEP_FIELDS = List.of("testCaseId", "remarks", "tradeId", "tradeDate",
            "maturityDate", "notional", "notionalCurrency", "fixedRate", "direction");

    private String importRows(String prefix, String rows) {
        String product = productWithFields("MW", "IRS", KEEP_FIELDS);
        String csv = HEADER + "\n" + rows;
        var upload = api.upload("/api/uploads", prefix + ".csv", csv.getBytes(StandardCharsets.UTF_8));
        assertThat(upload.ok()).as(upload.body()).isTrue();
        var imported = api.post("/api/imports", api.toJson(Map.of(
                "uploadId", upload.json().get("uploadId").asString(), "force", false,
                "sheets", List.of(Map.of("sheetIndex", 0, "productId", product)))));
        assertThat(imported.ok()).as(imported.body()).isTrue();
        return imported.json().get("batches").get(0).get("batchId").asString();
    }

    private String sampleBatch() {
        String suffix = UUID.randomUUID().toString().substring(0, 6);
        return importRows("query_" + suffix, """
                TC-1,first,SF-%s-1,2026-01-02,2031-01-02,1000,USD,0.03,BUY
                TC-2,second,SF-%s-2,2026-11-09,2031-01-02,"2,000",USD,0.04,SELL
                TC-3,,SF-%s-3,2026-12-31,2031-01-02,3000,EUR,0.05,BUY
                """.formatted(suffix, suffix, suffix));
    }

    /** One page of the case list of a batch for the given expression. */
    private JsonNode page(String batchId, String query, String extra) {
        String url = "/api/batches/" + batchId + "/cases?size=20&q="
                + URLEncoder.encode(query, StandardCharsets.UTF_8);
        return api.get(extra == null ? url : url + "&" + extra).json();
    }

    private static List<String> keys(JsonNode page) {
        return java.util.stream.StreamSupport.stream(page.get("items").spliterator(), false)
                .map(item -> item.get("keyValue").asString())
                .toList();
    }

    @Test
    void fieldReferencesFilterTheWholeBatch() {
        String batchId = sampleBatch();

        JsonNode notional = page(batchId, "[Notional]:decimal:>1500", null);
        assertThat(notional.get("total").asInt()).isEqualTo(2);
        assertThat(keys(notional)).hasSize(2);

        // the same condition through the function spelling and the short field spelling
        assertThat(keys(page(batchId, "f(\"Direction\"):eq:SELL", null))).hasSize(1);
        assertThat(keys(page(batchId, "Direction:BUY", null))).hasSize(2);

        // dates compare through the normalized copy, so 2026-11 covers the whole month
        assertThat(page(batchId, "[Trade Date]:date:2026-11", null).get("total").asInt()).isEqualTo(1);
        assertThat(page(batchId, "[Maturity Date]:date:>=2031-01-01", null).get("total").asInt())
                .isEqualTo(3);

        // several conditions all have to hold
        JsonNode combined = page(batchId, "[Direction]:eq:BUY [Notional]:decimal:>1500", null);
        assertThat(combined.get("total").asInt()).isEqualTo(1);
        assertThat(keys(combined).get(0)).endsWith("-3");
    }

    @Test
    void scopesReachValuesFormulasIdsAndKeys() {
        String batchId = sampleBatch();

        assertThat(page(batchId, "value:contains:EUR", null).get("total").asInt()).isEqualTo(1);
        assertThat(page(batchId, "value:eq:USD", null).get("total").asInt()).isEqualTo(2);
        // every case carries an empty direction? no: only the remark of the third row is blank
        assertThat(page(batchId, "[Remark]:blank:", null).get("total").asInt()).isEqualTo(1);
        assertThat(page(batchId, "id:startswith:TC-", null).get("total").asInt()).isEqualTo(3);
        assertThat(page(batchId, "key:endswith:-2", null).get("total").asInt()).isEqualTo(1);
        assertThat(page(batchId, "formula:empty:false", null).get("total").asInt()).isZero();

        // a bare word still means the case id and the key, exactly like before
        assertThat(page(batchId, "SF-", null).get("total").asInt()).isEqualTo(3);
        assertThat(page(batchId, "USD", null).get("total").asInt()).isZero();
    }

    @Test
    void advancedSearchPagesAndSortsTheMatches() {
        String batchId = sampleBatch();

        String sized = "size=20&q=" + URLEncoder.encode("value:contains:USD", StandardCharsets.UTF_8);
        JsonNode first = api.get("/api/batches/" + batchId + "/cases?page=1&size=1&q="
                + URLEncoder.encode("value:contains:USD", StandardCharsets.UTF_8)).json();
        assertThat(first.get("total").asInt()).isEqualTo(2);
        assertThat(first.get("items")).hasSize(1);

        JsonNode second = api.get("/api/batches/" + batchId + "/cases?page=2&size=1&q="
                + URLEncoder.encode("value:contains:USD", StandardCharsets.UTF_8)).json();
        assertThat(second.get("items")).hasSize(1);
        assertThat(second.get("items").get(0).get("rowNo").asInt())
                .isNotEqualTo(first.get("items").get(0).get("rowNo").asInt());

        // sorting is applied after the filter, mirroring the SQL order
        JsonNode sorted = page(batchId, "value:contains:USD", "sort=key_desc");
        assertThat(keys(sorted).get(0)).endsWith("-2");
        assertThat(sized).isNotBlank();
    }

    @Test
    void unknownFieldAndBadBatchScopeAnswerErrors() {
        String batchId = sampleBatch();
        var unknown = api.get("/api/batches/" + batchId + "/cases?q="
                + URLEncoder.encode("[Nope]:x", StandardCharsets.UTF_8));
        assertThat(unknown.ok()).isFalse();
        assertThat(unknown.body()).contains("Unknown field");

        // the summary counters of the sidebar follow the same expression
        JsonNode list = api.get("/api/batches/" + batchId + "/cases?withSummary=true&q="
                + URLEncoder.encode("[Direction]:eq:BUY", StandardCharsets.UTF_8)).json();
        assertThat(list.get("summary").get("total").asInt()).isEqualTo(2);
    }

    @Test
    void bulkUpdateUsesTheSameExpression() {
        String batchId = sampleBatch();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("fieldKey", "direction");
        payload.put("mode", "VALUE");
        payload.put("value", "HOLD");
        payload.put("scope", "FILTER");
        payload.put("query", "[Direction]:eq:BUY");
        payload.put("dryRun", true);
        var result = api.post("/api/batches/" + batchId + "/cases/bulk-update", api.toJson(payload));
        assertThat(result.ok()).as(result.body()).isTrue();
        assertThat(result.json().get("matched").asInt()).isEqualTo(2);
    }
}
