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
 * Fields created from columns without a header name: they carry the mark, the definition keeps its
 * products in strict matching mode and renaming the field clears the mark again.
 */
class BlankColumnFieldTest extends AbstractIntegrationTest {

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

    private String newBaseProduct() {
        return createBaseProduct("CFETS", Map.of("name", "Blank column " + suffix())).get("id").asString();
    }

    private static byte[] csv(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static Map<String, String> options(String... pairs) {
        Map<String, String> options = new LinkedHashMap<>();
        for (int index = 0; index < pairs.length; index += 2) {
            options.put(pairs[index], pairs[index + 1]);
        }
        return options;
    }

    /** Reviewed columns as the dialog posts them: a numbered blank column keeps its mark. */
    private static List<Map<String, Object>> columnsOf(JsonNode analysis) {
        List<Map<String, Object>> fields = new ArrayList<>();
        for (JsonNode column : analysis.get("columns")) {
            Map<String, Object> field = new LinkedHashMap<>();
            field.put("header", column.get("header").asString());
            field.put("required", column.get("required").asBoolean());
            field.put("blankColumn", "RECOGNIZED".equals(column.get("blankState").asString()));
            fields.add(field);
        }
        return fields;
    }

    private static JsonNode field(JsonNode fields, String header) {
        for (JsonNode field : fields) {
            if (header.equals(field.get("header").asString())) {
                return field;
            }
        }
        throw new IllegalStateException("Field " + header + " not found");
    }

    private static String text(JsonNode node, String name) {
        JsonNode value = node.get(name);
        return value == null || value.isNull() ? null : value.asString();
    }

    /** Edit request that only replaces the header, keeping every other attribute of the field. */
    private static Map<String, Object> rename(JsonNode field, String header) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("fieldKey", field.get("fieldKey").asString());
        request.put("header", header);
        request.put("displayName", text(field, "displayName"));
        request.put("aliases", List.of());
        request.put("valueTypeId", field.get("valueTypeId").asString());
        request.put("roleId", field.get("roleId").asString());
        request.put("tags", List.of());
        request.put("required", field.get("required").asBoolean());
        request.put("sortOrder", field.get("sortOrder").asInt());
        request.put("format", text(field, "format"));
        return request;
    }

    @Test
    void quickFieldsKeepTheBlankColumnMarkAndForceStrictMode() {
        String baseId = newBaseProduct();
        byte[] file = csv(",Trade Ref,\nREF-1,R-1,aux-1\nREF-2,R-2,aux-2\n");

        var analysis = api.upload("/api/catalog/base-products/" + baseId + "/fields/inspect",
                "blank.csv", file, options("ignoreBlankColumns", "false"));
        assertThat(analysis.ok()).as(analysis.body()).isTrue();
        assertThat(analysis.json().get("columns")).hasSize(3);

        var created = api.post("/api/catalog/base-products/" + baseId + "/fields/from-columns",
                api.toJson(Map.of("fields", columnsOf(analysis.json()))));
        assertThat(created.ok()).as(created.body()).isTrue();

        JsonNode fields = api.get("/api/catalog/base-products/" + baseId).json().get("fields");
        assertThat(fields).hasSize(3);
        assertThat(field(fields, "$col1").get("blankColumn").asBoolean()).isTrue();
        assertThat(field(fields, "Trade Ref").get("blankColumn").asBoolean()).isFalse();
        assertThat(field(fields, "$col3").get("blankColumn").asBoolean()).isTrue();

        // a product created afterwards starts strict, because its definition holds a blank column
        String productId = api.post("/api/catalog/base-products/" + baseId + "/products",
                api.toJson(Map.of("name", "BLANK PRODUCT " + suffix()))).json().get("id").asString();
        JsonNode product = api.get("/api/catalog/products/" + productId).json();
        assertThat(product.get("product").get("strictMatch").asBoolean()).isTrue();
        assertThat(product.get("product").get("blankColumns").asBoolean()).isTrue();
        JsonNode productFields = product.get("fields");
        assertThat(fieldByKey(productFields, "col1").get("blankColumn").asBoolean()).isTrue();
        assertThat(fieldByHeader(productFields, "Trade Ref").get("blankColumn").asBoolean()).isFalse();

        // strict mode cannot be switched off while a blank column field is there
        var refused = api.patch("/api/catalog/products/" + productId,
                api.toJson(Map.of("strictMatch", false)));
        assertThat(refused.status()).isEqualTo(409);
        assertThat(refused.body()).contains("header name");

        // saving the unchanged name keeps the mark ...
        String col1 = field(fields, "$col1").get("id").asString();
        var same = api.patch("/api/catalog/base-products/" + baseId + "/fields/" + col1,
                api.toJson(rename(field(fields, "$col1"), "$col1")));
        assertThat(same.ok()).as(same.body()).isTrue();
        assertThat(same.json().get("blankColumn").asBoolean()).isTrue();

        // ... renaming drops it
        var renamed = api.patch("/api/catalog/base-products/" + baseId + "/fields/" + col1,
                api.toJson(rename(field(fields, "$col1"), "Ref No")));
        assertThat(renamed.ok()).as(renamed.body()).isTrue();
        assertThat(renamed.json().get("blankColumn").asBoolean()).isFalse();
        assertThat(renamed.json().get("header").asString()).isEqualTo("Ref No");

        // one blank column is left, so the lock stays
        assertThat(api.patch("/api/catalog/products/" + productId,
                api.toJson(Map.of("strictMatch", false))).status()).isEqualTo(409);

        String col3 = field(fields, "$col3").get("id").asString();
        var second = api.patch("/api/catalog/base-products/" + baseId + "/fields/" + col3,
                api.toJson(rename(field(fields, "$col3"), "Aux No")));
        assertThat(second.ok()).as(second.body()).isTrue();
        assertThat(second.json().get("blankColumn").asBoolean()).isFalse();

        // every blank column is gone: the product may be switched to name matching again
        var allowed = api.patch("/api/catalog/products/" + productId,
                api.toJson(Map.of("strictMatch", false)));
        assertThat(allowed.ok()).as(allowed.body()).isTrue();
        assertThat(api.get("/api/catalog/products/" + productId).json().get("product")
                .get("strictMatch").asBoolean()).isFalse();
    }

    @Test
    void aQuickFieldImportSwitchesTheExistingProductsToStrictMode() {
        String baseId = newBaseProduct();
        String productId = api.post("/api/catalog/base-products/" + baseId + "/products",
                api.toJson(Map.of("name", "BLANK EXISTING " + suffix()))).json().get("id").asString();
        assertThat(api.get("/api/catalog/products/" + productId).json().get("product")
                .get("strictMatch").asBoolean()).isFalse();

        byte[] file = csv("Trade Ref,,Notional\nR-1,gap-1,100\n");
        var analysis = api.upload("/api/catalog/base-products/" + baseId + "/fields/inspect",
                "blank.csv", file, options("ignoreBlankColumns", "false"));
        assertThat(analysis.ok()).as(analysis.body()).isTrue();
        var created = api.post("/api/catalog/base-products/" + baseId + "/fields/from-columns",
                api.toJson(Map.of("fields", columnsOf(analysis.json()))));
        assertThat(created.ok()).as(created.body()).isTrue();

        JsonNode product = api.get("/api/catalog/products/" + productId).json().get("product");
        assertThat(product.get("strictMatch").asBoolean()).isTrue();
        assertThat(product.get("blankColumns").asBoolean()).isTrue();
    }

    @Test
    void aStandaloneProductWithABlankColumnIsLockedToStrictMode() {
        String baseName = "Blank column S " + suffix();
        String baseId = createBaseProduct("MW", Map.of("name", baseName, "fieldMode", "STANDALONE"))
                .get("id").asString();
        String productId = api.post("/api/catalog/base-products/" + baseId + "/products",
                api.toJson(Map.of("name", "P " + baseName))).json().get("id").asString();

        byte[] file = csv("Ref,,Amount\nR-1,gap-1,10\n");
        var analysis = api.upload("/api/catalog/products/" + productId + "/fields/inspect",
                "blank.csv", file, options("ignoreBlankColumns", "false"));
        assertThat(analysis.ok()).as(analysis.body()).isTrue();
        var created = api.post("/api/catalog/products/" + productId + "/fields/from-columns",
                api.toJson(Map.of("fields", columnsOf(analysis.json()))));
        assertThat(created.ok()).as(created.body()).isTrue();

        JsonNode product = api.get("/api/catalog/products/" + productId).json();
        assertThat(product.get("product").get("strictMatch").asBoolean()).isTrue();
        assertThat(product.get("product").get("blankColumns").asBoolean()).isTrue();
        assertThat(api.patch("/api/catalog/products/" + productId,
                api.toJson(Map.of("strictMatch", false))).status()).isEqualTo(409);

        // renaming the blank field clears the mark and with it the lock
        JsonNode blank = fieldByHeader(product.get("fields"), "$col2");
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("required", blank.get("required").asBoolean());
        request.put("sortOrder", blank.get("sortOrder").asInt());
        request.put("tags", List.of());
        request.put("fieldKey", blank.get("fieldKey").asString());
        request.put("header", "Middle");
        request.put("aliases", List.of());
        request.put("valueTypeId", blank.get("valueTypeId").asString());
        request.put("roleId", blank.get("roleId").asString());
        request.put("format", text(blank, "format"));
        var renamed = api.patch("/api/catalog/products/" + productId + "/fields/"
                + blank.get("id").asString(), api.toJson(request));
        assertThat(renamed.ok()).as(renamed.body()).isTrue();
        assertThat(renamed.json().get("blankColumn").asBoolean()).isFalse();

        var allowed = api.patch("/api/catalog/products/" + productId,
                api.toJson(Map.of("strictMatch", false)));
        assertThat(allowed.ok()).as(allowed.body()).isTrue();
    }

    @Test
    void theRuntimeSchemaVerticalViewAndValidationCarryTheMarks() {
        String baseId = newBaseProduct();
        byte[] file = csv(",Trade Ref,Notional\nREF-1,R-1,100\n");
        var analysis = api.upload("/api/catalog/base-products/" + baseId + "/fields/inspect",
                "blank.csv", file, options("ignoreBlankColumns", "false"));
        assertThat(analysis.ok()).as(analysis.body()).isTrue();
        var created = api.post("/api/catalog/base-products/" + baseId + "/fields/from-columns",
                api.toJson(Map.of("fields", columnsOf(analysis.json()))));
        assertThat(created.ok()).as(created.body()).isTrue();
        String tradeRefId = field(api.get("/api/catalog/base-products/" + baseId).json()
                .get("fields"), "Trade Ref").get("id").asString();
        var keyed = api.put("/api/catalog/base-products/" + baseId + "/key-field",
                api.toJson(Map.of("fieldId", tradeRefId)));
        assertThat(keyed.ok()).as(keyed.body()).isTrue();

        String productId = api.post("/api/catalog/base-products/" + baseId + "/products",
                api.toJson(Map.of("name", "BLANK MARKS " + suffix()))).json().get("id").asString();

        // the runtime schema behind the import wizard, the export browser and the vertical view
        JsonNode schema = api.get("/api/products/" + productId).json().get("fields");
        assertThat(fieldByHeader(schema, "$col1").get("blankColumn").asBoolean()).isTrue();
        assertThat(fieldByHeader(schema, "$col1").get("keyField").asBoolean()).isFalse();
        assertThat(fieldByHeader(schema, "Trade Ref").get("blankColumn").asBoolean()).isFalse();
        assertThat(fieldByHeader(schema, "Trade Ref").get("keyField").asBoolean()).isTrue();

        var upload = api.upload("/api/uploads", "marks_" + suffix() + ".csv", file);
        assertThat(upload.ok()).as(upload.body()).isTrue();
        var imported = api.post("/api/imports", api.toJson(Map.of(
                "uploadId", upload.json().get("uploadId").asString(), "force", false,
                "ignoreBlankColumns", false,
                "sheets", List.of(Map.of("sheetIndex", 0, "productId", productId)))));
        assertThat(imported.ok()).as(imported.body()).isTrue();
        assertThat(imported.json().get("status").asString()).isEqualTo("SUCCEEDED");
        String batchId = imported.json().get("batches").get(0).get("batchId").asString();
        String caseId = api.get("/api/batches/" + batchId + "/cases?page=1&size=50").json()
                .get("items").get(0).get("id").asString();

        // the vertical view of the case marks the two fields the same way
        JsonNode vertical = api.get("/api/cases/" + caseId + "/vertical").json();
        JsonNode blankRow = verticalRow(vertical, "col1");
        assertThat(blankRow.get("blankColumn").asBoolean()).isTrue();
        assertThat(blankRow.get("key").asBoolean()).isFalse();
        JsonNode keyRow = verticalRow(vertical, "tradeRef");
        assertThat(keyRow.get("blankColumn").asBoolean()).isFalse();
        assertThat(keyRow.get("key").asBoolean()).isTrue();

        // the validation report carries the marks in its field table
        JsonNode validation = api.get("/api/batches/" + batchId + "/validation").json();
        assertThat(statOf(validation, "col1").get("blankColumn").asBoolean()).isTrue();
        assertThat(statOf(validation, "col1").get("keyField").asBoolean()).isFalse();
        assertThat(statOf(validation, "tradeRef").get("blankColumn").asBoolean()).isFalse();
        assertThat(statOf(validation, "tradeRef").get("keyField").asBoolean()).isTrue();

        // the batch holds the product, so it goes first and the cleanup of the definition can follow
        assertThat(api.delete("/api/batches/" + batchId).ok()).isTrue();
    }

    private static JsonNode verticalRow(JsonNode vertical, String fieldKey) {
        for (JsonNode section : vertical.get("sections")) {
            for (JsonNode row : section.get("rows")) {
                if (fieldKey.equals(row.get("fieldKey").asString())) {
                    return row;
                }
            }
        }
        throw new IllegalStateException("Vertical row " + fieldKey + " not found");
    }

    private static JsonNode statOf(JsonNode validation, String fieldKey) {
        for (JsonNode stat : validation.get("fields")) {
            if (fieldKey.equals(stat.get("fieldKey").asString())) {
                return stat;
            }
        }
        throw new IllegalStateException("Field stat " + fieldKey + " not found");
    }

    private static JsonNode fieldByKey(JsonNode fields, String key) {
        for (JsonNode field : fields) {
            if (key.equals(field.get("fieldKey").asString())) {
                return field;
            }
        }
        throw new IllegalStateException("Field key " + key + " not found");
    }

    private static JsonNode fieldByHeader(JsonNode fields, String header) {
        for (JsonNode field : fields) {
            if (header.equals(field.get("header").asString())) {
                return field;
            }
        }
        throw new IllegalStateException("Field " + header + " not found");
    }
}
