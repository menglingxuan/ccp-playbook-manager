package ac.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * The import wizard reads a file without a header row: every column is treated as a blank column and
 * read by position, so a strict product still maps the file while a non strict one cannot.
 */
class ImportIncludeHeadersTest extends AbstractIntegrationTest {

    /** Two data rows, no header row at all. */
    private static final String CSV = """
            R-1,gap-1,100
            R-2,gap-2,200
            """;

    private static String suffix() {
        return UUID.randomUUID().toString().substring(0, 6).toUpperCase();
    }

    @AfterEach
    void removeCreatedBaseProducts() {
        for (JsonNode group : api.get("/api/catalog").json()) {
            String groupName = group.get("name").asString();
            if (!"CFETS".equals(groupName) && !"MW".equals(groupName)) {
                continue;
            }
            for (JsonNode base : group.get("baseProducts")) {
                String name = base.get("name").asString();
                if (!name.startsWith("Headerless ")) {
                    continue;
                }
                String baseId = base.get("id").asString();
                // a base product still holding products cannot be deleted, so its products go first
                for (JsonNode product : api.get("/api/catalog/base-products/" + baseId).json()
                        .get("products")) {
                    api.delete("/api/catalog/products/" + product.get("id").asString());
                }
                api.delete("/api/catalog/base-products/" + baseId);
            }
        }
    }

    /** Product with three optional fields; strict matching is switched on when asked. */
    private String newProduct(boolean strict) {
        String baseId = createBaseProduct("CFETS", Map.of("name", "Headerless " + suffix()))
                .get("id").asString();
        List<String> headers = List.of("Trade Ref", "Mid", "Notional");
        for (int index = 0; index < headers.size(); index++) {
            var created = api.post("/api/catalog/base-products/" + baseId + "/fields", api.toJson(Map.of(
                    "header", headers.get(index),
                    "valueTypeId", valueType("TEXT"),
                    "roleId", role("BUSINESS"),
                    "required", false,
                    "sortOrder", index + 1)));
            assertThat(created.ok()).as(created.body()).isTrue();
        }
        String productId = api.post("/api/catalog/base-products/" + baseId + "/products",
                api.toJson(Map.of("name", "HEADERLESS " + suffix()))).json().get("id").asString();
        if (strict) {
            assertThat(api.patch("/api/catalog/products/" + productId,
                    api.toJson(Map.of("strictMatch", true))).ok()).isTrue();
        }
        return productId;
    }

    private JsonNode preview(String uploadId, String productId, boolean includeHeaders) {
        var response = api.post("/api/uploads/" + uploadId + "/preview", api.toJson(Map.of(
                "sheetIndex", 0, "productId", productId, "includeHeaders", includeHeaders,
                // the blank column rule stays checked on purpose: it cannot apply without a header row
                "ignoreBlankColumns", true)));
        assertThat(response.ok()).as(response.body()).isTrue();
        return response.json().get("preview");
    }

    private static List<JsonNode> assignmentsOf(JsonNode preview) {
        List<JsonNode> items = new ArrayList<>();
        preview.get("layout").get("assignments").forEach(items::add);
        return items;
    }

    @Test
    void aStrictProductReadsAHeaderlessFileByPosition() {
        String productId = newProduct(true);
        var upload = api.upload("/api/uploads", "headerless_" + suffix() + ".csv",
                CSV.getBytes(StandardCharsets.UTF_8));
        assertThat(upload.ok()).as(upload.body()).isTrue();
        String uploadId = upload.json().get("uploadId").asString();

        JsonNode preview = preview(uploadId, productId, false);
        assertThat(preview.get("valid").asBoolean()).as(preview.get("issues").toString()).isTrue();
        assertThat(preview.get("layout").get("headerRow").asInt()).isZero();
        assertThat(preview.get("layout").get("dataStartRow").asInt()).isEqualTo(1);
        List<JsonNode> columns = assignmentsOf(preview);
        assertThat(columns).hasSize(3);
        assertThat(columns).allSatisfy(column -> {
            assertThat(column.get("kind").asString()).isEqualTo("TRADE");
            assertThat(column.get("blank").asBoolean()).isTrue();
        });
        assertThat(columns.get(0).get("fieldKey").asString()).isEqualTo("tradeRef");
        assertThat(columns.get(1).get("fieldKey").asString()).isEqualTo("mid");
        assertThat(columns.get(2).get("fieldKey").asString()).isEqualTo("notional");
        assertThat(preview.get("stats").get("mappedTradeColumns").asInt()).isEqualTo(3);
        assertThat(preview.get("stats").get("dataRows").asInt()).isEqualTo(2);
        assertThat(preview.get("sampleRows").get(0).get("rawTexts").get("data").get("tradeRef")
                .asString()).isEqualTo("R-1");

        // the first row is data, so the file is imported completely
        var imported = api.post("/api/imports", api.toJson(Map.of(
                "uploadId", uploadId, "force", false, "ignoreBlankColumns", true,
                "includeHeaders", false,
                "sheets", List.of(Map.of("sheetIndex", 0, "productId", productId)))));
        assertThat(imported.ok()).as(imported.body()).isTrue();
        assertThat(imported.json().get("status").asString()).isEqualTo("SUCCEEDED");
        assertThat(imported.json().get("totalRows").asInt()).isEqualTo(2);
        String batchId = imported.json().get("batches").get(0).get("batchId").asString();
        JsonNode cases = api.get("/api/batches/" + batchId + "/cases?page=1&size=50").json();
        String caseId = cases.get("items").get(0).get("id").asString();
        assertThat(api.get("/api/cases/" + caseId).json().get("values").get("tradeRef").asString())
                .isEqualTo("R-1");
        assertThat(api.get("/api/cases/" + caseId).json().get("values").get("notional").asString())
                .isEqualTo("100");
    }

    @Test
    void aNonStrictProductCannotReadAHeaderlessFile() {
        String productId = newProduct(false);
        var upload = api.upload("/api/uploads", "headerless_" + suffix() + ".csv",
                CSV.getBytes(StandardCharsets.UTF_8));
        assertThat(upload.ok()).as(upload.body()).isTrue();

        JsonNode preview = preview(upload.json().get("uploadId").asString(), productId, false);
        assertThat(preview.get("valid").asBoolean()).isFalse();
        assertThat(preview.get("layout").isNull()).isTrue();
        assertThat(preview.get("issues").toString()).contains("no header row");
    }
}
