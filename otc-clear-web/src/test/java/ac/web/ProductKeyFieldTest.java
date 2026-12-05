package ac.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** Key field of a field definition: one column, chosen from the field list, display attribute only. */
class ProductKeyFieldTest extends AbstractIntegrationTest {

    private static String suffix() {
        return UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }

    private String addBaseField(String baseId, String header, String valueTypeId, String roleId, int order) {
        var created = api.post("/api/catalog/base-products/" + baseId + "/fields", api.toJson(Map.of(
                "header", header,
                "valueTypeId", valueTypeId,
                "roleId", roleId,
                "required", false,
                "sortOrder", order)));
        assertThat(created.ok()).as(created.body()).isTrue();
        return created.json().get("id").asString();
    }

    private static JsonNode fieldOf(JsonNode fields, String id) {
        for (JsonNode field : fields) {
            if (id.equals(field.get("id").asString())) {
                return field;
            }
        }
        throw new IllegalStateException("Field " + id + " not found");
    }

    private static JsonNode fieldByKey(JsonNode fields, String fieldKey) {
        for (JsonNode field : fields) {
            if (fieldKey.equals(field.get("fieldKey").asString())) {
                return field;
            }
        }
        throw new IllegalStateException("Field key " + fieldKey + " not found");
    }

    private static long keyFieldCount(JsonNode fields) {
        long count = 0;
        for (JsonNode field : fields) {
            count += field.get("keyField").asBoolean() ? 1 : 0;
        }
        return count;
    }

    private ApiClient.Response setBaseKey(String baseId, String fieldId) {
        return api.put("/api/catalog/base-products/" + baseId + "/key-field",
                fieldId == null ? "{}" : api.toJson(Map.of("fieldId", fieldId)));
    }

    @Test
    void theKeyIsChosenOnTheBaseProductAndFollowsIntoItsProducts() {
        String baseId = createBaseProduct("CFETS", Map.of("name", "KEY BASE " + suffix())).get("id").asString();
        String tradeRef = addBaseField(baseId, "Trade Ref", valueType("TEXT"), role("BUSINESS"), 1);
        String counterparty = addBaseField(baseId, "Counterparty", valueType("TEXT"), role("BUSINESS"), 2);
        var product = api.post("/api/catalog/base-products/" + baseId + "/products",
                api.toJson(Map.of("name", "KEY PRODUCT " + suffix())));
        assertThat(product.ok()).as(product.body()).isTrue();
        String productId = product.json().get("id").asString();

        // nothing is marked until the dialog saves a choice
        assertThat(keyFieldCount(api.get("/api/catalog/base-products/" + baseId).json().get("fields")))
                .isZero();

        var chosen = setBaseKey(baseId, tradeRef);
        assertThat(chosen.ok()).as(chosen.body()).isTrue();
        assertThat(fieldOf(chosen.json().get("fields"), tradeRef).get("keyField").asBoolean()).isTrue();
        assertThat(keyFieldCount(chosen.json().get("fields"))).isEqualTo(1);
        assertThat(fieldByKey(api.get("/api/catalog/products/" + productId).json().get("fields"), "tradeRef")
                .get("keyField").asBoolean()).isTrue();

        // choosing another column moves the marking instead of adding a second one
        var moved = setBaseKey(baseId, counterparty);
        assertThat(moved.ok()).as(moved.body()).isTrue();
        assertThat(fieldOf(moved.json().get("fields"), tradeRef).get("keyField").asBoolean()).isFalse();
        assertThat(fieldOf(moved.json().get("fields"), counterparty).get("keyField").asBoolean()).isTrue();
        JsonNode productFields = api.get("/api/catalog/products/" + productId).json().get("fields");
        assertThat(fieldByKey(productFields, "counterparty").get("keyField").asBoolean()).isTrue();
        assertThat(fieldByKey(productFields, "tradeRef").get("keyField").asBoolean()).isFalse();

        var cleared = setBaseKey(baseId, null);
        assertThat(cleared.ok()).as(cleared.body()).isTrue();
        assertThat(keyFieldCount(cleared.json().get("fields"))).isZero();
        assertThat(keyFieldCount(api.get("/api/catalog/products/" + productId).json().get("fields"))).isZero();

        assertThat(api.delete("/api/catalog/products/" + productId).ok()).isTrue();
        assertThat(api.delete("/api/catalog/base-products/" + baseId).ok()).isTrue();
    }

    @Test
    void onlyTextTradeFieldsCanBeTheKey() {
        String baseId = createBaseProduct("CFETS", Map.of("name", "KEY TEXT " + suffix())).get("id").asString();
        String amount = addBaseField(baseId, "Notional", valueType("DECIMAL"), role("BUSINESS"), 1);
        String managed = addBaseField(baseId, "_Remarks", valueType("TEXT"), role("MANAGED"), 2);

        var notText = setBaseKey(baseId, amount);
        assertThat(notText.status()).isEqualTo(400);
        assertThat(notText.body()).contains("TEXT");

        var managedColumn = setBaseKey(baseId, managed);
        assertThat(managedColumn.status()).isEqualTo(400);

        var unknown = setBaseKey(baseId, "00000000-0000-4000-8000-000000000000");
        assertThat(unknown.status()).isEqualTo(404);

        assertThat(api.delete("/api/catalog/base-products/" + baseId).ok()).isTrue();
    }

    @Test
    void aStandaloneProductOwnsItsKeyField() {
        String baseId = createBaseProduct("CFETS", Map.of("name", "KEY OWN " + suffix(),
                "fieldMode", "STANDALONE")).get("id").asString();
        var product = api.post("/api/catalog/base-products/" + baseId + "/products",
                api.toJson(Map.of("name", "KEY OWNED " + suffix())));
        assertThat(product.ok()).as(product.body()).isTrue();
        String productId = product.json().get("id").asString();

        var first = api.post("/api/catalog/products/" + productId + "/fields", api.toJson(Map.of(
                "header", "Deal Id", "valueTypeId", valueType("TEXT"), "roleId", role("BUSINESS"),
                "required", false, "sortOrder", 1)));
        assertThat(first.ok()).as(first.body()).isTrue();
        var second = api.post("/api/catalog/products/" + productId + "/fields", api.toJson(Map.of(
                "header", "Book", "valueTypeId", valueType("TEXT"), "roleId", role("BUSINESS"),
                "required", false, "sortOrder", 2)));
        assertThat(second.ok()).as(second.body()).isTrue();

        var chosen = api.put("/api/catalog/products/" + productId + "/key-field",
                api.toJson(Map.of("fieldId", first.json().get("id").asString())));
        assertThat(chosen.ok()).as(chosen.body()).isTrue();
        assertThat(fieldOf(chosen.json().get("fields"), first.json().get("id").asString())
                .get("keyField").asBoolean()).isTrue();
        assertThat(keyFieldCount(chosen.json().get("fields"))).isEqualTo(1);

        // the base product of a standalone group owns no field, so it cannot hold the marking
        var baseKey = setBaseKey(baseId, first.json().get("id").asString());
        assertThat(baseKey.status()).isEqualTo(400);
    }

    @Test
    void theCaseKeyValueFollowsTheChosenKeyField() {
        String baseId = createBaseProduct("CFETS", Map.of("name", "KEY CASE " + suffix())).get("id").asString();
        String tradeRef = addBaseField(baseId, "Trade Ref", valueType("TEXT"), role("BUSINESS"), 1);
        String book = addBaseField(baseId, "Book", valueType("TEXT"), role("BUSINESS"), 2);
        var product = api.post("/api/catalog/base-products/" + baseId + "/products",
                api.toJson(Map.of("name", "KEY CASES " + suffix())));
        assertThat(product.ok()).as(product.body()).isTrue();
        String productId = product.json().get("id").asString();

        String csv = "Trade Ref,Book\nTR-1,BOOK-A\n";
        var upload = api.upload("/api/uploads", "key_field_" + suffix() + ".csv",
                csv.getBytes(StandardCharsets.UTF_8));
        assertThat(upload.ok()).as(upload.body()).isTrue();
        var imported = api.post("/api/imports", api.toJson(Map.of(
                "uploadId", upload.json().get("uploadId").asString(), "force", false,
                "sheets", List.of(Map.of("sheetIndex", 0, "productId", productId)))));
        assertThat(imported.ok()).as(imported.body()).isTrue();
        String batchId = imported.json().get("batches").get(0).get("batchId").asString();

        // without a key field the case list has no key value to show
        JsonNode before = api.get("/api/batches/" + batchId + "/cases?size=10").json().get("items").get(0);
        assertThat(before.get("keyValue").isNull()).isTrue();

        assertThat(setBaseKey(baseId, tradeRef).ok()).isTrue();
        JsonNode withTradeRef = api.get("/api/batches/" + batchId + "/cases?size=10").json()
                .get("items").get(0);
        assertThat(withTradeRef.get("keyValue").asString()).isEqualTo("TR-1");

        // switching the key rewrites the stored value of the rows that are already imported
        assertThat(setBaseKey(baseId, book).ok()).isTrue();
        JsonNode withBook = api.get("/api/batches/" + batchId + "/cases?size=10").json().get("items").get(0);
        assertThat(withBook.get("keyValue").asString()).isEqualTo("BOOK-A");

        assertThat(setBaseKey(baseId, null).ok()).isTrue();
        JsonNode cleared = api.get("/api/batches/" + batchId + "/cases?size=10").json().get("items").get(0);
        assertThat(cleared.get("keyValue").isNull()).isTrue();
    }
}
