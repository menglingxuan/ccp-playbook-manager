package ac.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** Scoped search of the batch console and the multi tag filter with its AND / OR mode. */
class BatchConsoleQueryTest extends AbstractIntegrationTest {

    private static final String CSV = """
            Case Id,Remark,Trade ID,Trade Date,Maturity Date,Notional,Notional Currency,Rate,Direction
            TC-1,first,%s,2026-01-02,2031-01-02,"1,500,000.00",USD,0.0325,BUY
            TC-2,second,%s-B,2026-02-03,2031-02-03,2000000,EUR,0.025,SELL
            """;

    private static final List<String> KEEP_FIELDS = List.of("testCaseId", "remarks", "tradeId", "tradeDate",
            "maturityDate", "notional", "notionalCurrency", "fixedRate", "direction");

    /** Imports one batch whose source file name carries the given stem. */
    private String importBatch(String fileStem) {
        String product = productWithFields("MW", "IRS", KEEP_FIELDS);
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String csv = CSV.formatted("BQ-" + suffix, "BQ-" + suffix);
        var upload = api.upload("/api/uploads", fileStem + ".csv", csv.getBytes(StandardCharsets.UTF_8));
        assertThat(upload.ok()).as(upload.body()).isTrue();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("uploadId", upload.json().get("uploadId").asString());
        payload.put("force", false);
        payload.put("sheets", List.of(Map.of("sheetIndex", 0, "productId", product)));
        var imported = api.post("/api/imports", api.toJson(payload));
        assertThat(imported.ok()).as(imported.body()).isTrue();
        return imported.json().get("batches").get(0).get("batchId").asString();
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private List<String> batchIds(String path) {
        JsonNode page = api.get(path).json();
        List<String> ids = new ArrayList<>();
        page.get("items").forEach(item -> ids.add(item.get("id").asString()));
        return ids;
    }

    @Test
    void scopedSearchNarrowsEachColumn() {
        String token = UUID.randomUUID().toString().substring(0, 8);
        String first = importBatch("alpha_" + token);
        String second = importBatch("beta_" + token);
        assertThat(api.patch("/api/batches/" + first + "/meta",
                api.toJson(Map.of("name", "Scoped A " + token, "note", "月度 " + token))).ok()).isTrue();
        assertThat(api.patch("/api/batches/" + second + "/meta",
                api.toJson(Map.of("name", "Scoped B " + token, "note", "weekly " + token))).ok()).isTrue();

        // name: only matches the batch name, file: only the source file name
        assertThat(batchIds("/api/batches?size=200&q=" + encode("name:" + token)))
                .containsExactlyInAnyOrder(first, second);
        assertThat(batchIds("/api/batches?size=200&q=" + encode("file:alpha_" + token)))
                .containsExactly(first);
        assertThat(batchIds("/api/batches?size=200&q=" + encode("desc:月度 " + token))).containsExactly(first);
        assertThat(batchIds("/api/batches?size=200&q=" + encode("desc:weekly " + token))).containsExactly(second);

        // several conditions all have to hold, and a negation excludes a match
        assertThat(batchIds("/api/batches?size=200&q="
                + encode("name:Scoped file:" + token + " !file:alpha"))).containsExactly(second);

        // the facet counters describe the same window as the list
        JsonNode facets = api.get("/api/batches/facets?q="
                + encode("name:Scoped file:" + token + " !file:alpha")).json();
        assertThat(facets.get("total").asLong()).isEqualTo(1);
        assertThat(facets.get("products").toString()).contains("P_");
    }

    @Test
    void tagFilterTakesSeveralTagsWithAnyOrAll() {
        String token = UUID.randomUUID().toString().substring(0, 8);
        String both = "both" + token;
        String onlyFirst = "first" + token;
        String batchBoth = importBatch("tags_both_" + token);
        String batchFirst = importBatch("tags_first_" + token);
        assertThat(api.patch("/api/batches/" + batchBoth + "/meta",
                api.toJson(Map.of("tags", List.of(both, onlyFirst)))).ok()).isTrue();
        assertThat(api.patch("/api/batches/" + batchFirst + "/meta",
                api.toJson(Map.of("tags", List.of(both)))).ok()).isTrue();

        // "ANY" (the default) keeps a batch carrying either tag
        assertThat(batchIds("/api/batches?size=200&tags=" + both + "," + onlyFirst))
                .contains(batchBoth, batchFirst);
        // "ALL" needs every tag, so only the batch carrying both survives
        assertThat(batchIds("/api/batches?size=200&tags=" + both + "," + onlyFirst + "&tagMode=ALL"))
                .containsExactly(batchBoth);
        // a single tag behaves like the older single tag parameter
        assertThat(batchIds("/api/batches?size=200&tag=" + both)).contains(batchBoth, batchFirst);
        assertThat(batchIds("/api/batches?size=200&tags=" + onlyFirst)).containsExactly(batchBoth);
        assertThat(batchIds("/api/batches?size=200&tags=" + onlyFirst + "&tagMode=ALL"))
                .containsExactly(batchBoth);
    }
}
