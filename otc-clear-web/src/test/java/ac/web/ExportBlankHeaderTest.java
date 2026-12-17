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
 * Exports of a definition that holds blank columns remember their numbered names and clear them
 * again in the downloaded file, so the CSV matches the shape of the source.
 */
class ExportBlankHeaderTest extends AbstractIntegrationTest {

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
                if (!name.startsWith("Blank export ")) {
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

    /** Batch of a product whose definition holds two blank columns, imported so they map by position. */
    private String importedBatch() {
        String baseId = createBaseProduct("CFETS", Map.of("name", "Blank export " + suffix()))
                .get("id").asString();
        var created = api.post("/api/catalog/base-products/" + baseId + "/fields/from-columns",
                api.toJson(Map.of("fields", List.of(
                        Map.of("header", "$col1", "blankColumn", true),
                        Map.of("header", "Trade Ref"),
                        Map.of("header", "$col3", "blankColumn", true)))));
        assertThat(created.ok()).as(created.body()).isTrue();
        String productId = api.post("/api/catalog/base-products/" + baseId + "/products",
                api.toJson(Map.of("name", "BLANK EXPORT " + suffix()))).json().get("id").asString();

        byte[] csv = ",Trade Ref,\nREF-1,R-1,aux-1\nREF-2,R-2,aux-2\n".getBytes(StandardCharsets.UTF_8);
        var upload = api.upload("/api/uploads", "blank_export_" + suffix() + ".csv", csv);
        assertThat(upload.ok()).as(upload.body()).isTrue();
        var imported = api.post("/api/imports", api.toJson(Map.of(
                "uploadId", upload.json().get("uploadId").asString(), "force", false,
                "ignoreBlankColumns", false,
                "sheets", List.of(Map.of("sheetIndex", 0, "productId", productId)))));
        assertThat(imported.ok()).as(imported.body()).isTrue();
        assertThat(imported.json().get("status").asString()).isEqualTo("SUCCEEDED");
        return imported.json().get("batches").get(0).get("batchId").asString();
    }

    private Map<String, Object> payload(String batchId, Map<String, Object> options) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("batchId", batchId);
        payload.put("caseIds", List.of());
        payload.put("options", options);
        payload.put("overrides", List.of());
        return payload;
    }

    private Map<String, Object> options() {
        Map<String, Object> options = new LinkedHashMap<>();
        options.put("delimiter", ",");
        options.put("quoteAll", false);
        options.put("includeHeader", true);
        options.put("lineEnding", "\r\n");
        options.put("bom", false);
        options.put("managedColumns", "ALL");
        options.put("formulaAsValue", true);
        return options;
    }

    private String download(String exportId) {
        return new String(api.getBytes("/api/exports/" + exportId + "/download"),
                StandardCharsets.UTF_8);
    }

    private static List<String> texts(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(node -> values.add(node.asString()));
        return values;
    }

    @Test
    void theDownloadedFileClearsTheBlankColumnNamesUnlessTheOptionIsOff() {
        String batchId = importedBatch();

        // the option is on by default: the numbered names are remembered on the record
        var created = api.post("/api/exports", api.toJson(payload(batchId, options())));
        assertThat(created.ok()).as(created.body()).isTrue();
        String exportId = created.json().get("exportId").asString();
        JsonNode record = api.get("/api/exports/" + exportId).json();
        assertThat(record.get("options").get("blankHeaders").asBoolean()).isTrue();
        assertThat(texts(record.get("options").get("blankColumnHeaders")))
                .containsExactly("$col1", "$col3");

        // the download matches the source file, while the stored record keeps the names
        assertThat(download(exportId)).isEqualTo(",Trade Ref,\r\nREF-1,R-1,aux-1\r\nREF-2,R-2,aux-2\r\n");
        assertThat(texts(api.get("/api/exports/" + exportId + "/preview").json().get("headers")))
                .containsExactly("$col1", "Trade Ref", "$col3");
        assertThat(texts(api.get("/api/exports/" + exportId + "/rows?from=0&size=5").json()
                .get("headers"))).containsExactly("$col1", "Trade Ref", "$col3");

        // switching the option off keeps the names in the download as well
        Map<String, Object> keepNames = options();
        keepNames.put("blankHeaders", false);
        var kept = api.post("/api/exports", api.toJson(payload(batchId, keepNames)));
        assertThat(kept.ok()).as(kept.body()).isTrue();
        String keptId = kept.json().get("exportId").asString();
        JsonNode keptRecord = api.get("/api/exports/" + keptId).json();
        assertThat(keptRecord.get("options").get("blankHeaders").asBoolean()).isFalse();
        assertThat(keptRecord.get("options").has("blankColumnHeaders")).isFalse();
        assertThat(download(keptId)).startsWith("$col1,Trade Ref,$col3\r\n");

        // a record without a header row has nothing to clear
        Map<String, Object> noHeader = options();
        noHeader.put("includeHeader", false);
        var headerless = api.post("/api/exports", api.toJson(payload(batchId, noHeader)));
        assertThat(headerless.ok()).as(headerless.body()).isTrue();
        assertThat(download(headerless.json().get("exportId").asString()))
                .isEqualTo("REF-1,R-1,aux-1\r\nREF-2,R-2,aux-2\r\n");

        for (String id : List.of(exportId, keptId, headerless.json().get("exportId").asString())) {
            api.delete("/api/exports/" + id);
        }
        // the batch holds the product, so it goes first and the definition cleanup can follow
        assertThat(api.delete("/api/batches/" + batchId).ok()).isTrue();
    }
}
