package ac.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * Export records carry console metadata (tags) the way batches do, and the record search of the
 * browser is a scoped expression: both are served by the export list endpoint.
 */
class ExportTagTest extends AbstractIntegrationTest {

    private static final String[] HEADER = {"Trade ID", "Notional", "Notional Currency"};

    private final List<String> createdExports = new ArrayList<>();

    @AfterEach
    void removeCreatedExports() {
        for (String exportId : createdExports) {
            api.delete("/api/exports/" + exportId);
        }
        createdExports.clear();
    }

    @Test
    void tagsAreStoredCountedAndReturnedWithTheRecord() {
        String exportId = export();
        var patched = api.patch("/api/exports/" + exportId + "/tags", api.toJson(Map.of(
                "tags", List.of(" regression ", "Nightly", "regression"))));
        assertThat(patched.ok()).as(patched.body()).isTrue();
        // trimmed and de-duplicated case insensitively, the written order is kept
        assertThat(texts(patched.json().get("tags"))).containsExactly("regression", "Nightly");

        JsonNode record = api.get("/api/exports/" + exportId).json();
        assertThat(texts(record.get("tags"))).containsExactly("regression", "Nightly");
        // the record view also names the product group and base product of its product
        assertThat(record.get("baseProductName").asString()).isNotBlank();
        assertThat(record.get("productGroupName").asString()).isNotBlank();

        JsonNode facets = api.get("/api/exports/tags").json().get("items");
        Map<String, Long> counts = new LinkedHashMap<>();
        facets.forEach(item -> counts.put(item.get("value").asString(), item.get("count").asLong()));
        assertThat(counts).containsEntry("regression", 1L).containsEntry("Nightly", 1L);

        // clearing works with an empty list, and the record then carries no tag at all
        var cleared = api.patch("/api/exports/" + exportId + "/tags", api.toJson(Map.of("tags", List.of())));
        assertThat(cleared.ok()).as(cleared.body()).isTrue();
        assertThat(api.get("/api/exports/" + exportId).json().get("tags")).isEmpty();
    }

    @Test
    void aTagMustBeFreeOfCommasAndBounded() {
        String exportId = export();
        assertThat(api.patch("/api/exports/" + exportId + "/tags",
                api.toJson(Map.of("tags", List.of("a,b")))).status()).isEqualTo(400);
        assertThat(api.patch("/api/exports/" + exportId + "/tags",
                api.toJson(Map.of("tags", List.of("x".repeat(33))))).status()).isEqualTo(400);
        List<String> many = new ArrayList<>();
        for (int index = 0; index < 11; index++) {
            many.add("tag" + index);
        }
        assertThat(api.patch("/api/exports/" + exportId + "/tags",
                api.toJson(Map.of("tags", many))).status()).isEqualTo(400);
        // an unknown record answers 404 instead of creating one
        assertThat(api.patch("/api/exports/does-not-exist/tags",
                api.toJson(Map.of("tags", List.of("x")))).status()).isEqualTo(404);
    }

    @Test
    void theRecordNameDefaultsToTheFileNameAndCanBeChanged() {
        String exportId = export();
        JsonNode record = api.get("/api/exports/" + exportId).json();
        // an export writes its file name as the default name
        assertThat(record.get("name").asString()).isEqualTo(record.get("fileName").asString());

        var renamed = api.patch("/api/exports/" + exportId + "/name",
                api.toJson(Map.of("name", "  OIS 季度对账  ")));
        assertThat(renamed.ok()).as(renamed.body()).isTrue();
        assertThat(renamed.json().get("name").asString()).isEqualTo("OIS 季度对账");
        assertThat(api.get("/api/exports/" + exportId).json().get("name").asString())
                .isEqualTo("OIS 季度对账");
        // the name is searchable the way the panel shows it
        assertThat(ids(search("name:季度").get("items"))).contains(exportId);
        assertThat(ids(search("季度").get("items"))).contains(exportId);

        // a blank name restores the default instead of clearing it
        assertThat(api.patch("/api/exports/" + exportId + "/name",
                api.toJson(Map.of("name", "   "))).json().get("name").asString())
                .isEqualTo(record.get("fileName").asString());

        assertThat(api.patch("/api/exports/" + exportId + "/name",
                api.toJson(Map.of("name", "x".repeat(257)))).status()).isEqualTo(400);
        assertThat(api.patch("/api/exports/does-not-exist/name",
                api.toJson(Map.of("name", "x"))).status()).isEqualTo(404);
    }

    @Test
    void theRecordSearchAnswersScopesAndTheTagFilter() {
        String tagged = export();
        String plain = export();
        assertThat(api.patch("/api/exports/" + tagged + "/tags", api.toJson(Map.of(
                "tags", List.of("regression")))).ok()).isTrue();
        api.patch("/api/exports/" + plain + "/note", api.toJson(Map.of("note", "keep for audit")));

        // the tag filter narrows the list to the tagged record
        JsonNode byTag = api.get("/api/exports?tags=regression").json();
        assertThat(ids(byTag.get("items"))).containsExactly(tagged);

        // a scoped expression answers the same as the filter
        assertThat(ids(search("tag:regression").get("items"))).containsExactly(tagged);
        assertThat(ids(search("note:audit").get("items"))).containsExactly(plain);
        assertThat(ids(search("file:" + fileName(tagged)).get("items"))).containsExactly(tagged);
        // negation: everything but the tagged record
        assertThat(ids(search("!tag:regression").get("items"))).contains(plain).doesNotContain(tagged);
        // a bare word searches every scope at once
        assertThat(ids(search("audit").get("items"))).contains(plain);
        // an unknown scope is searched as written, so a value with a colon still works
        assertThat(search("10:30").get("total").asLong()).isZero();
    }

    private JsonNode search(String expression) {
        return api.get("/api/exports?q=" + java.net.URLEncoder.encode(expression,
                StandardCharsets.UTF_8)).json();
    }

    private String fileName(String exportId) {
        return api.get("/api/exports/" + exportId).json().get("fileName").asString();
    }

    /** Runs an export of the three row fixture and returns its record id. */
    private String export() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String productCode = productWithFields("MW", "IRS", List.of("tradeId", "notional",
                "notionalCurrency"));
        String uploadId = api.upload("/api/uploads", "tags_" + suffix + ".xlsx", workbook(suffix))
                .json().get("uploadId").asString();
        assertThat(api.post("/api/uploads/" + uploadId + "/preview", api.toJson(Map.of(
                "sheetIndex", 0, "productId", productCode))).ok()).isTrue();
        var imported = api.post("/api/imports", api.toJson(Map.of(
                "uploadId", uploadId, "force", false,
                "sheets", List.of(Map.of("sheetIndex", 0, "productId", productCode)))));
        assertThat(imported.ok()).as(imported.body()).isTrue();
        String batchId = imported.json().get("batches").get(0).get("batchId").asString();

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("batchId", batchId);
        payload.put("caseIds", List.of());
        payload.put("recalculateFormulas", false);
        payload.put("options", Map.of("delimiter", ",", "quoteAll", false, "includeHeader", true,
                "lineEnding", "\r\n", "bom", false, "managedColumns", "BUSINESS",
                "formulaAsValue", true));
        var response = api.post("/api/exports", api.toJson(payload));
        assertThat(response.ok()).as(response.body()).isTrue();
        String exportId = response.json().get("exportId").asString();
        createdExports.add(exportId);
        return exportId;
    }

    private byte[] workbook(String suffix) {
        try (Workbook workbook = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = workbook.createSheet("IRS");
            Row header = sheet.createRow(0);
            for (int index = 0; index < HEADER.length; index++) {
                header.createCell(index).setCellValue(HEADER[index]);
            }
            for (int index = 1; index <= 3; index++) {
                Row row = sheet.createRow(index);
                row.createCell(0).setCellValue("TAG-" + suffix + "-" + index);
                row.createCell(1).setCellValue(index * 1000);
                row.createCell(2).setCellValue("USD");
            }
            workbook.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static List<String> texts(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(node -> values.add(node.asString()));
        return values;
    }

    private static List<String> ids(JsonNode items) {
        List<String> values = new ArrayList<>();
        items.forEach(item -> values.add(item.get("id").asString()));
        return values;
    }
}
