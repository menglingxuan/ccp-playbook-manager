package ac.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * The case table shows two freely chosen columns plus up to four preview fields instead of the fixed
 * test case id / trade id columns.
 *
 * <p>Every cell carries the original text of the field, a managed field reads its stored value, and
 * the derived test case id is a column of its own rather than the value of a {@code _TestCaseId}
 * column.
 */
class CaseTableColumnsTest extends AbstractIntegrationTest {

    private static final String HEADER =
            "_TestCaseId,_Remarks,Trade ID,Trade Date,Notional";

    private static final List<String> KEEP_FIELDS =
            List.of("testCaseId", "remarks", "tradeId", "tradeDate", "notional");

    @Test
    void theRequestedColumnsCarryTheOriginalTextOfTheField() {
        String batchId = importBatch("col_text", """
                TC-1,first,  TD-1  ,2026-01-02,"1,500,000.00"
                TC-2,second,TD-2,2026-01-03,2000
                """);

        JsonNode items = cases(batchId, "f:tradeId,f:notional");
        assertThat(items).hasSize(2);

        JsonNode first = items.get(0).get("cells");
        assertThat(first).hasSize(2);
        assertThat(first.get(0).get("key").asString()).isEqualTo("f:tradeId");
        // the original cell text, padding included, is what the table shows
        assertThat(first.get(0).get("value").asString()).isEqualTo("  TD-1  ");
        assertThat(first.get(0).get("formula").asBoolean()).isFalse();
        assertThat(first.get(1).get("value").asString()).isEqualTo("1,500,000.00");
        assertThat(items.get(1).get("cells").get(1).get("value").asString()).isEqualTo("2000");
    }

    @Test
    void theTestCaseIdIsDerivedAndNoLongerBoundToTheColumn() {
        String batchId = importBatch("col_tc", """
                TC-1,first,TD-1,2026-01-02,1000
                """);

        JsonNode item = cases(batchId, "sys:testCaseId,f:testCaseId").get(0);
        String derived = item.get("testCaseId").asString();
        assertThat(derived).startsWith("TC-").hasSize(15);

        JsonNode cells = item.get("cells");
        // the system column answers with the derived code ...
        assertThat(cells.get(0).get("key").asString()).isEqualTo("sys:testCaseId");
        assertThat(cells.get(0).get("value").asString()).isEqualTo(derived);
        // ... while _TestCaseId stays an ordinary managed field with its own value
        assertThat(cells.get(1).get("value").asString()).isEqualTo("TC-1");
    }

    @Test
    void aManagedFieldIsReadFromItsStoredValue() {
        String batchId = importBatch("col_managed", """
                TC-1,first note,TD-1,2026-01-02,1000
                """);

        JsonNode cells = cases(batchId, "f:remarks").get(0).get("cells");
        assertThat(cells.get(0).get("value").asString()).isEqualTo("first note");
    }

    @Test
    void anEmptySelectionAndUnknownTokensAreIgnored() {
        String batchId = importBatch("col_tokens", """
                TC-1,first,TD-1,2026-01-02,1000
                """);

        // without the parameter the table keeps working, it just carries no cells
        assertThat(cases(batchId, null).get(0).get("cells")).isEmpty();

        JsonNode cells = cases(batchId, "f:missing,f:tradeId,f:tradeId,sys:testCaseId")
                .get(0).get("cells");
        assertThat(cells).hasSize(2);
        assertThat(cells.get(0).get("key").asString()).isEqualTo("f:tradeId");
        assertThat(cells.get(1).get("key").asString()).isEqualTo("sys:testCaseId");
    }

    @Test
    void freeTextSearchMatchesTheInternalDataId() {
        String batchId = importBatch("col_search", """
                TC-1,first,TD-SEARCH,2026-01-02,1000
                """);
        String derived = cases(batchId, null).get(0).get("testCaseId").asString();

        // the console shows the derived code as $internal_data_id, so the search finds it
        assertThat(cases(batchId, null, derived)).hasSize(1);
        assertThat(cases(batchId, null, derived.toLowerCase())).hasSize(1);
        // the field values still match
        assertThat(cases(batchId, null, "TD-SEARCH")).hasSize(1);
        // the file column of the same name is just a management field, it is no longer the case code
        assertThat(cases(batchId, null, "TC-1")).hasSize(1);
    }

    // ------------------------------------------------------------------ helpers

    private JsonNode cases(String batchId, String columns) {
        return cases(batchId, columns, null);
    }

    private JsonNode cases(String batchId, String columns, String query) {
        StringBuilder url = new StringBuilder("/api/batches/").append(batchId).append("/cases?size=50");
        if (columns != null) {
            url.append("&columns=").append(URLEncoder.encode(columns, StandardCharsets.UTF_8));
        }
        if (query != null) {
            url.append("&q=").append(URLEncoder.encode(query, StandardCharsets.UTF_8));
        }
        var response = api.get(url.toString());
        assertThat(response.ok()).as(response.body()).isTrue();
        return response.json().get("items");
    }

    private String importBatch(String fileNamePrefix, String rows) {
        String suffix = UUID.randomUUID().toString().substring(0, 6);
        String productId = productWithFields("MW", "IRS", KEEP_FIELDS);
        String csv = HEADER + "\n" + rows;
        var upload = api.upload("/api/uploads", fileNamePrefix + "_" + suffix + ".csv",
                csv.getBytes(StandardCharsets.UTF_8));
        assertThat(upload.ok()).as(upload.body()).isTrue();
        var imported = api.post("/api/imports", api.toJson(Map.of(
                "uploadId", upload.json().get("uploadId").asString(), "force", false,
                "sheets", List.of(Map.of("sheetIndex", 0, "productId", productId)))));
        assertThat(imported.ok()).as(imported.body()).isTrue();
        return imported.json().get("batches").get(0).get("batchId").asString();
    }
}
