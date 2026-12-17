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
 * The import wizard reads the columns of a file through the "ignore blank columns" option: a strict
 * product matches a column without a header name by position, a non strict one cannot match it at all.
 */
class ImportBlankColumnTest extends AbstractIntegrationTest {

    /** A header row with a nameless column between two named ones. */
    private static final String CSV = """
            Trade Ref,,Notional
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
                if (!name.startsWith("Blank column ") && !name.startsWith("Blank import ")) {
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

    /** Base product with three optional fields and one product of it, both left non strict. */
    private String newProduct() {
        String baseId = createBaseProduct("CFETS", Map.of("name", "Blank import " + suffix()))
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
        return api.post("/api/catalog/base-products/" + baseId + "/products",
                api.toJson(Map.of("name", "BLANK IMPORT " + suffix()))).json().get("id").asString();
    }

    private JsonNode preview(String uploadId, String productId, boolean ignoreBlankColumns) {
        var response = api.post("/api/uploads/" + uploadId + "/preview", api.toJson(Map.of(
                "sheetIndex", 0, "productId", productId, "ignoreBlankColumns", ignoreBlankColumns)));
        assertThat(response.ok()).as(response.body()).isTrue();
        return response.json().get("preview");
    }

    private static List<JsonNode> assignmentsOf(JsonNode preview) {
        List<JsonNode> items = new ArrayList<>();
        preview.get("layout").get("assignments").forEach(items::add);
        return items;
    }

    @Test
    void aStrictProductMatchesABlankColumnByPosition() {
        String productId = newProduct();
        assertThat(api.patch("/api/catalog/products/" + productId,
                api.toJson(Map.of("strictMatch", true))).ok()).isTrue();
        var upload = api.upload("/api/uploads", "blank_" + suffix() + ".csv",
                CSV.getBytes(StandardCharsets.UTF_8));
        assertThat(upload.ok()).as(upload.body()).isTrue();
        String uploadId = upload.json().get("uploadId").asString();

        // ignored by default: the blank column is listed but left out, which breaks the strict order
        JsonNode ignored = preview(uploadId, productId, true);
        List<JsonNode> ignoredColumns = assignmentsOf(ignored);
        assertThat(ignoredColumns).hasSize(3);
        assertThat(ignoredColumns.get(1).get("kind").asString()).isEqualTo("IGNORED");
        assertThat(ignoredColumns.get(1).get("blank").asBoolean()).isTrue();
        assertThat(ignored.get("valid").asBoolean()).isFalse();
        assertThat(ignored.get("issues").toString()).contains("STRICT_ORDER_MISMATCH");

        // read instead: the nameless column takes the field of its position, whatever it is called
        JsonNode read = preview(uploadId, productId, false);
        List<JsonNode> readColumns = assignmentsOf(read);
        assertThat(readColumns).hasSize(3);
        assertThat(readColumns.get(1).get("kind").asString()).isEqualTo("TRADE");
        assertThat(readColumns.get(1).get("fieldKey").asString()).isEqualTo("mid");
        assertThat(readColumns.get(1).get("blank").asBoolean()).isTrue();
        assertThat(read.get("valid").asBoolean()).as(read.get("issues").toString()).isTrue();
        assertThat(read.get("stats").get("mappedTradeColumns").asInt()).isEqualTo(3);
        assertThat(read.get("sampleRows").get(0).get("rawTexts").get("data").get("mid").asString())
                .isEqualTo("gap-1");

        var imported = api.post("/api/imports", api.toJson(Map.of(
                "uploadId", uploadId, "force", false, "ignoreBlankColumns", false,
                "sheets", List.of(Map.of("sheetIndex", 0, "productId", productId)))));
        assertThat(imported.ok()).as(imported.body()).isTrue();
        assertThat(imported.json().get("status").asString()).isEqualTo("SUCCEEDED");
        assertThat(imported.json().get("totalRows").asInt()).isEqualTo(2);
        assertThat(imported.json().get("issues").toString()).as("import issues").isEqualTo("[]");
    }

    @Test
    void aNonStrictProductCannotMatchABlankColumnToAnyName() {
        String productId = newProduct();
        var upload = api.upload("/api/uploads", "blank_" + suffix() + ".csv",
                CSV.getBytes(StandardCharsets.UTF_8));
        assertThat(upload.ok()).as(upload.body()).isTrue();
        String uploadId = upload.json().get("uploadId").asString();

        // ignored by default: the blank column is shown but stays out of the import
        JsonNode ignored = preview(uploadId, productId, true);
        assertThat(assignmentsOf(ignored).get(1).get("kind").asString()).isEqualTo("IGNORED");
        assertThat(ignored.get("valid").asBoolean()).isTrue();
        assertThat(ignored.get("stats").get("mappedTradeColumns").asInt()).isEqualTo(2);

        // read: name matching pairs nothing with a nameless column, it stays unmapped
        JsonNode read = preview(uploadId, productId, false);
        JsonNode blank = assignmentsOf(read).get(1);
        assertThat(blank.get("kind").asString()).isEqualTo("UNMAPPED");
        assertThat(blank.get("blank").asBoolean()).isTrue();
        assertThat(blank.get("fieldKey").isNull()).isTrue();
        assertThat(read.get("valid").asBoolean()).isTrue();
        assertThat(read.get("stats").get("mappedTradeColumns").asInt()).isEqualTo(2);
        assertThat(read.get("issues").toString()).contains("UNMAPPED_TRADE_COLUMN");

        Map<String, Object> commit = new LinkedHashMap<>();
        commit.put("uploadId", uploadId);
        commit.put("force", false);
        commit.put("includeUnmappedColumns", true);
        commit.put("ignoreBlankColumns", false);
        commit.put("sheets", List.of(Map.of("sheetIndex", 0, "productId", productId)));
        var imported = api.post("/api/imports", api.toJson(commit));
        assertThat(imported.ok()).as(imported.body()).isTrue();
        assertThat(imported.json().get("status").asString()).isEqualTo("SUCCEEDED");
        assertThat(imported.json().get("totalRows").asInt()).isEqualTo(2);
        String batchId = imported.json().get("batches").get(0).get("batchId").asString();
        String caseId = api.get("/api/batches/" + batchId + "/cases?page=1&size=50").json()
                .get("items").get(0).get("id").asString();
        JsonNode detail = api.get("/api/cases/" + caseId).json();
        // the nameless column has no header to be stored under, so it lands under ColumnN
        assertThat(detail.get("extras").get("Column2").asString()).isEqualTo("gap-1");
    }
}
