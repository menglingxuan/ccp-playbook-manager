package ac.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** Custom preview columns: the wizard reads only the chosen source columns, in the chosen order. */
class PreviewColumnSelectionTest extends AbstractIntegrationTest {

    private static final String CSV_HEADER =
            "Case Id,Trade ID,Trade Date,Maturity Date,Notional,Notional Currency,Rate,Direction";
    private static final List<String> FIELDS = List.of("testCaseId", "tradeId", "tradeDate", "maturityDate",
            "notional", "notionalCurrency", "fixedRate", "direction");

    private static String suffix() {
        return UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }

    private static byte[] csv(String suffix) {
        return (CSV_HEADER + "\n"
                + "TC-1,IRS-" + suffix + "-1,2026-01-02,2031-01-02,1000000,USD,0.0325,BUY\n"
                + "TC-2,IRS-" + suffix + "-2,2026-01-03,2031-01-03,2000000,EUR,0.0300,SELL\n")
                .getBytes(StandardCharsets.UTF_8);
    }

    private String upload(String suffix) {
        var upload = api.upload("/api/uploads", "cols_" + suffix + ".csv", csv(suffix));
        assertThat(upload.ok()).as(upload.body()).isTrue();
        return upload.json().get("uploadId").asString();
    }

    private Map<String, Object> previewBody(String uploadId, String productId, String columns) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("sheetIndex", 0);
        body.put("productId", productId);
        body.put("sampleLimit", 20);
        body.put("sampleOffset", 0);
        body.put("columns", columns);
        return body;
    }

    @Test
    void theRawPreviewKeepsOnlyTheChosenColumnsInTheChosenOrder() {
        String uploadId = upload(suffix());

        var response = api.get("/api/uploads/" + uploadId + "/sheets/0/raw?rows=3&offset=0&columns=2,1");
        assertThat(response.ok()).as(response.body()).isTrue();
        JsonNode header = response.json().get("rows").get(0).get("values");
        assertThat(valuesOf(header)).containsExactly("Trade ID", "Case Id");
        JsonNode firstDataRow = response.json().get("rows").get(1).get("values");
        assertThat(firstDataRow.get(0).asString()).startsWith("IRS-");
        assertThat(firstDataRow.get(1).asString()).isEqualTo("TC-1");
    }

    @Test
    void theDefinitionPreviewMapsOnlyTheChosenColumns() {
        String suffix = suffix();
        String productId = productWithFields("MW", "IRS", FIELDS);
        String uploadId = upload(suffix);

        // trade id and notional only: the other fields are not read, so they are reported as missing
        var response = api.post("/api/uploads/" + uploadId + "/preview",
                api.toJson(previewBody(uploadId, productId, "2,5")));
        assertThat(response.ok()).as(response.body()).isTrue();
        JsonNode preview = response.json().get("preview");
        JsonNode layout = preview.get("layout");
        assertThat(layout.get("assignments")).hasSize(2);
        assertThat(preview.get("stats").get("mappedTradeColumns").asInt()).isEqualTo(2);
        assertThat(missingFieldKeys(layout)).contains("notionalCurrency", "direction");
        assertThat(missingFieldKeys(layout)).doesNotContain("tradeId", "notional");
    }

    @Test
    void everyColumnIsReadWhenTheListIsBlank() {
        String suffix = suffix();
        String productId = productWithFields("MW", "IRS", FIELDS);
        String uploadId = upload(suffix);

        var response = api.post("/api/uploads/" + uploadId + "/preview",
                api.toJson(previewBody(uploadId, productId, null)));
        assertThat(response.ok()).as(response.body()).isTrue();
        JsonNode preview = response.json().get("preview");
        assertThat(preview.get("layout").get("assignments")).hasSize(FIELDS.size());
        assertThat(missingFieldKeys(preview.get("layout"))).isEmpty();
    }

    @Test
    void anUnsupportedColumnListIsRejected() {
        String uploadId = upload(suffix());

        var raw = api.get("/api/uploads/" + uploadId + "/sheets/0/raw?rows=3&offset=0&columns=0");
        assertThat(raw.status()).isEqualTo(400);
        assertThat(raw.body()).contains("Unsupported column number");
    }

    private static List<String> valuesOf(JsonNode values) {
        List<String> texts = new java.util.ArrayList<>();
        values.forEach((value) -> texts.add(value.asString()));
        return texts;
    }

    private static List<String> missingFieldKeys(JsonNode layout) {
        List<String> keys = new java.util.ArrayList<>();
        layout.get("missingFields").forEach((field) -> keys.add(field.asString()));
        return keys;
    }
}
