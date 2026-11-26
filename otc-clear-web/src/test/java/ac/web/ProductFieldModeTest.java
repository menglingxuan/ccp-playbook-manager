package ac.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * A base product either defines the fields its products inherit, or only gathers products that carry
 * their own definitions.
 *
 * <p>The mode is chosen once: a standalone base product refuses base fields, and the products below it
 * accept a complete field definition of their own, which the definition backup has to round trip.
 */
class ProductFieldModeTest extends AbstractIntegrationTest {

    private static String suffix() {
        return UUID.randomUUID().toString().substring(0, 6).toUpperCase();
    }

    /** Complete field payload, as the base product editor sends it. */
    private Map<String, Object> fieldPayload(String header) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("header", header);
        payload.put("displayName", header);
        payload.put("aliases", List.of());
        payload.put("valueTypeId", valueType("TEXT"));
        payload.put("roleId", role("BUSINESS"));
        payload.put("tags", List.of());
        payload.put("required", false);
        payload.put("sortOrder", 1);
        return payload;
    }

    private static byte[] workbook(Map<String, List<List<String>>> sheets) throws Exception {
        try (XSSFWorkbook book = new XSSFWorkbook();
                java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
            for (Map.Entry<String, List<List<String>>> entry : sheets.entrySet()) {
                Sheet sheet = book.createSheet(entry.getKey());
                List<String> header = ac.core.service.definition.DefinitionTable.bySheet(entry.getKey())
                        .orElseThrow().columns();
                Row head = sheet.createRow(0);
                for (int i = 0; i < header.size(); i++) {
                    head.createCell(i).setCellValue(header.get(i));
                }
                int index = 1;
                for (List<String> values : entry.getValue()) {
                    Row row = sheet.createRow(index++);
                    for (int i = 0; i < values.size(); i++) {
                        if (!values.get(i).isEmpty()) {
                            row.createCell(i).setCellValue(values.get(i));
                        }
                    }
                }
            }
            book.write(out);
            return out.toByteArray();
        }
    }

    private JsonNode createStandaloneBase(String name) {
        JsonNode created = createBaseProduct("MW", Map.of("name", name, "fieldMode", "STANDALONE"));
        assertThat(created.get("fieldMode").asString()).isEqualTo("STANDALONE");
        return created;
    }

    @Test
    void standaloneBaseProductLeavesTheFieldDefinitionToItsProducts() {
        String name = "SA_" + suffix();
        String baseId = createStandaloneBase(name).get("id").asString();
        assertThat(api.get("/api/catalog/base-products/" + baseId).json().get("baseProduct")
                .get("fieldCount").asLong()).isZero();

        // a standalone base product defines no field at all
        assertThat(api.post("/api/catalog/base-products/" + baseId + "/fields",
                api.toJson(fieldPayload("Base Field"))).status()).isEqualTo(400);
        assertThat(api.post("/api/catalog/base-products/" + baseId + "/fields/from-headers",
                api.toJson(Map.of("headers", List.of("A", "B")))).status()).isEqualTo(400);

        JsonNode product = api.post("/api/catalog/base-products/" + baseId + "/products",
                api.toJson(Map.of("name", "SA product " + name))).json();
        String productId = product.get("id").asString();
        assertThat(product.get("fieldCount").asInt()).isZero();

        // the product owns the complete definition
        var created = api.post("/api/catalog/products/" + productId + "/fields",
                api.toJson(fieldPayload("Amount")));
        assertThat(created.ok()).as(created.body()).isTrue();
        assertThat(created.json().get("baseFieldId").isNull()).isTrue();
        assertThat(created.json().get("valueTypeLabel").asString()).isEqualTo("TEXT");
        String fieldId = created.json().get("id").asString();

        Map<String, Object> update = new LinkedHashMap<>();
        update.put("required", true);
        update.put("sortOrder", 1);
        update.put("tags", List.of());
        update.put("remark", "owned");
        update.put("header", "Amount 2");
        update.put("valueTypeId", valueType("INTEGER"));
        update.put("roleId", role("BUSINESS"));
        var renamed = api.patch("/api/catalog/products/" + productId + "/fields/" + fieldId,
                api.toJson(update));
        assertThat(renamed.ok()).as(renamed.body()).isTrue();
        assertThat(renamed.json().get("header").asString()).isEqualTo("Amount 2");
        assertThat(renamed.json().get("valueTypeLabel").asString()).isEqualTo("INTEGER");
        assertThat(renamed.json().get("required").asBoolean()).isTrue();

        // syncing against the base product must not drop a field the product defines itself
        assertThat(api.post("/api/catalog/products/" + productId + "/sync",
                api.toJson(Map.of("addMissing", true))).ok()).isTrue();
        assertThat(api.get("/api/catalog/products/" + productId).json().get("fields")).hasSize(1);

        assertThat(api.delete("/api/catalog/products/" + productId + "/fields/" + fieldId).ok()).isTrue();
        assertThat(api.get("/api/catalog/products/" + productId).json().get("fields")).isEmpty();

        assertThat(api.delete("/api/catalog/products/" + productId).ok()).isTrue();
        assertThat(api.delete("/api/catalog/base-products/" + baseId).ok()).isTrue();
    }

    @Test
    void inheritingProductsKeepTheBaseDefinitionAndTheBaseProductStaysInheriting() {
        String suffix = suffix();
        String baseId = createBaseProduct("MW", Map.of("name", "IN base " + suffix)).get("id").asString();
        assertThat(api.get("/api/catalog/base-products/" + baseId).json().get("baseProduct")
                .get("fieldMode").asString()).isEqualTo("INHERIT");
        assertThat(api.post("/api/catalog/base-products/" + baseId + "/fields",
                api.toJson(fieldPayload("Base Field"))).ok()).isTrue();

        JsonNode product = api.post("/api/catalog/base-products/" + baseId + "/products",
                api.toJson(Map.of("name", "IN product " + suffix))).json();
        String productId = product.get("id").asString();

        // an inheriting product cannot define a field of its own
        assertThat(api.post("/api/catalog/products/" + productId + "/fields",
                api.toJson(fieldPayload("Own Field"))).status()).isEqualTo(400);
        assertThat(api.post("/api/catalog/products/" + productId + "/fields/from-headers",
                api.toJson(Map.of("headers", List.of("X")))).status()).isEqualTo(400);

        // and its copies keep the definition of the base product
        String fieldId = api.get("/api/catalog/products/" + productId).json().get("fields").get(0)
                .get("id").asString();
        Map<String, Object> definitionChange = new LinkedHashMap<>();
        definitionChange.put("required", false);
        definitionChange.put("sortOrder", 1);
        definitionChange.put("tags", List.of());
        definitionChange.put("header", "Renamed on the product");
        assertThat(api.patch("/api/catalog/products/" + productId + "/fields/" + fieldId,
                api.toJson(definitionChange)).status()).isEqualTo(400);

        // an unknown field source is refused when the base product is created
        assertThat(api.post("/api/catalog/groups/" + groupId("MW") + "/base-products",
                api.toJson(Map.of("name", "BAD mode " + suffix, "fieldMode", "SOMETIMES"))).status())
                .isEqualTo(400);

        assertThat(api.delete("/api/catalog/products/" + productId).ok()).isTrue();
        assertThat(api.delete("/api/catalog/base-products/" + baseId).ok()).isTrue();
    }

    @Test
    void productFieldsCanBeCreatedFromFileHeaders() {
        String name = "SA_" + suffix();
        String baseId = createStandaloneBase(name).get("id").asString();
        String productId = api.post("/api/catalog/base-products/" + baseId + "/products",
                api.toJson(Map.of("name", "CSV product " + name))).json().get("id").asString();

        List<String> headers = List.of("Trade Date", "Notional", "Comment");
        var created = api.post("/api/catalog/products/" + productId + "/fields/from-headers",
                api.toJson(Map.of("headers", headers)));
        assertThat(created.ok()).as(created.body()).isTrue();
        assertThat(created.json().get("created")).hasSize(3);
        assertThat(api.get("/api/catalog/products/" + productId).json().get("fields")).hasSize(3);

        // a second run finds every column already defined
        assertThat(api.post("/api/catalog/products/" + productId + "/fields/from-headers",
                api.toJson(Map.of("headers", headers))).json().get("created")).isEmpty();

        assertThat(api.delete("/api/catalog/products/" + productId).ok()).isTrue();
        assertThat(api.delete("/api/catalog/base-products/" + baseId).ok()).isTrue();
    }

    @Test
    void definitionImportCreatesTheFieldsAStandaloneProductOwns() throws Exception {
        String suffix = suffix();
        String baseId = UUID.randomUUID().toString();
        String productId = UUID.randomUUID().toString();
        List<String> baseRow = new ArrayList<>(List.of("", "MW", baseId, "STANDALONE", "Imp base " + suffix,
                "", "", "ACTIVE", "1", ""));
        List<String> productRow = new ArrayList<>(List.of(baseId, productId, "Imp product " + suffix, "", "",
                "ACTIVE", "false", ""));
        List<String> fieldRow = new ArrayList<>(List.of(productId, "notional", "Notional", "Notional", "",
                valueType("DECIMAL"), role("BUSINESS"), "", "true", "true", "false", "1", "", "", "", ""));

        // the sheets are written in dependency order, the reader follows the order of the file
        Map<String, List<List<String>>> sheets = new LinkedHashMap<>();
        sheets.put("BASE_PRODUCT", List.of(baseRow));
        sheets.put("PRODUCT", List.of(productRow));
        sheets.put("PRODUCT_FIELD", List.of(fieldRow));
        byte[] book = workbook(sheets);
        var preview = api.upload("/api/definitions/import/preview?scope=PRODUCT", "definitions.xlsx", book);
        assertThat(preview.ok()).as(preview.body()).isTrue();
        assertThat(preview.json().get("counts").get("INVALID").asInt())
                .as(preview.json().toString()).isZero();


        var applyResponse = api.post(
                "/api/definitions/import/" + preview.json().get("planId").asString(),
                api.toJson(Map.of("mode", "MERGE_OVERWRITE")));
        assertThat(applyResponse.ok()).as(applyResponse.body()).isTrue();
        JsonNode applied = applyResponse.json();
        assertThat(applied.get("created").asInt()).isGreaterThanOrEqualTo(3);

        // the base product stays standalone, and the field belongs to the product
        JsonNode base = api.get("/api/catalog/base-products/" + baseId).json();
        assertThat(base.get("baseProduct").get("fieldMode").asString()).isEqualTo("STANDALONE");
        assertThat(base.get("fields")).isEmpty();
        JsonNode product = api.get("/api/catalog/products/" + productId).json();
        assertThat(product.get("fields")).hasSize(1);
        assertThat(product.get("fields").get(0).get("baseFieldId").isNull()).isTrue();
        assertThat(product.get("fields").get(0).get("valueTypeLabel").asString()).isEqualTo("DECIMAL");

        // the same file now matches the stored definitions
        var second = api.upload("/api/definitions/import/preview?scope=PRODUCT", "definitions.xlsx", book);
        assertThat(second.ok()).as(second.body()).isTrue();
        assertThat(second.json().get("counts").get("ADD").asInt()).as(second.body()).isZero();
        assertThat(second.json().get("counts").get("CONFLICT").asInt()).isZero();
        assertThat(second.json().get("counts").get("INVALID").asInt()).isZero();

        assertThat(api.delete("/api/catalog/products/" + productId).ok()).isTrue();
        assertThat(api.delete("/api/catalog/base-products/" + baseId).ok()).isTrue();
    }
}
