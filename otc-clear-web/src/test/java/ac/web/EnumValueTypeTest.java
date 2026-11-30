package ac.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * A custom value set of finite members used as a field value type.
 *
 * <p>The set is the allowed value list: import, preview, batch validation and case edits all read it,
 * and editing the members has to reach the runtime schema at once. The schema is cached per product, so
 * a stale cache would keep validating against the retired list until the next restart; the definition
 * fingerprint has to follow as well, otherwise a batch would not report the definition change.
 */
class EnumValueTypeTest extends AbstractIntegrationTest {

    private static String suffix() {
        return UUID.randomUUID().toString().substring(0, 6).toUpperCase();
    }

    /** A fresh base product with one enumerated column, and a product below it. */
    private record EnumProduct(String baseId, String productId) {
    }

    private EnumProduct productWithEnumField(String setLabel) {
        JsonNode base = createBaseProduct("MW", Map.of("name", "EV_" + setLabel, "fieldMode", "INHERIT"));
        String baseId = base.get("id").asString();
        var field = api.post("/api/catalog/base-products/" + baseId + "/fields", api.toJson(Map.of(
                "header", "Method", "valueTypeId", valueTypeId(setLabel), "roleId", role("BUSINESS"),
                "required", false, "sortOrder", 1)));
        assertThat(field.ok()).as(field.body()).isTrue();
        var product = api.post("/api/catalog/base-products/" + baseId + "/products",
                api.toJson(Map.of("name", "EVP_" + setLabel)));
        assertThat(product.ok()).as(product.body()).isTrue();
        return new EnumProduct(baseId, product.json().get("id").asString());
    }

    /** Id of the value type the "use as field value type" switch created for the set. */
    private String valueTypeId(String label) {
        for (JsonNode item : api.get("/api/meta/options").json().get("valueTypes").get("items")) {
            if (label.equals(item.get("label").asString()) && item.get("refSetId") != null
                    && !item.get("refSetId").isNull()) {
                return item.get("id").asString();
            }
        }
        throw new IllegalStateException("Value type '" + label + "' not found");
    }

    private JsonNode preview(String productId, String csv) {
        var upload = api.upload("/api/uploads", "enum_" + suffix() + ".csv",
                csv.getBytes(StandardCharsets.UTF_8));
        assertThat(upload.ok()).as(upload.body()).isTrue();
        var preview = api.post("/api/uploads/" + upload.json().get("uploadId").asString() + "/preview",
                api.toJson(Map.of("sheetIndex", 0, "productId", productId)));
        assertThat(preview.ok()).as(preview.body()).isTrue();
        return preview.json().get("preview");
    }

    /** Codes of the issues of one preview row. */
    private List<String> rowIssueCodes(JsonNode preview, int index) {
        List<String> codes = new ArrayList<>();
        preview.get("sampleRows").get(index).get("issues").forEach(issue -> codes.add(issue.get("code").asString()));
        return codes;
    }

    /** Stored definition fingerprint of one product, read from the summary of its base product. */
    private String schemaHash(EnumProduct product) {
        for (JsonNode node : api.get("/api/catalog/base-products/" + product.baseId()).json().get("products")) {
            if (product.productId().equals(node.get("id").asString())) {
                return node.get("schemaHash").asString();
            }
        }
        throw new IllegalStateException("Product " + product.productId() + " not listed");
    }

    @Test
    void enumMembersDecideWhatTheImportAcceptsAndEditingThemTakesEffectAtOnce() {
        String label = "ENUM_" + suffix();
        String setId = createMetaSet(Map.of("name", label, "type", "VALUE", "asValueType", true));
        EnumProduct product = null;
        try {
            api.post("/api/meta/sets/" + setId + "/items/batch", api.toJson(Map.of("text", "FIXED\nFLOAT")));
            product = productWithEnumField(label);
            String productId = product.productId();
            String csv = """
                    Method,Remarks
                    fixed,lower case is accepted
                    FLOAT,exact match
                    SWAP,not in the set
                    """;

            // the member list is the allowed values, matched case-insensitively
            JsonNode first = preview(productId, csv);
            assertThat(rowIssueCodes(first, 0)).isEmpty();
            assertThat(rowIssueCodes(first, 1)).isEmpty();
            assertThat(rowIssueCodes(first, 2)).contains("TYPE_MISMATCH");
            assertThat(first.get("sampleRows").get(2).get("issues").get(0).get("message").asString())
                    .contains("FIXED/FLOAT");
            String hashBefore = schemaHash(product);

            // a new member reaches the running schema, so the same file is accepted without a restart
            var added = api.post("/api/meta/sets/" + setId + "/items/batch",
                    api.toJson(Map.of("text", "SWAP")));
            assertThat(added.ok()).as(added.body()).isTrue();
            JsonNode second = preview(productId, csv);
            assertThat(rowIssueCodes(second, 2)).isEmpty();
            // the fingerprint follows the members, so existing batches report the definition change
            assertThat(schemaHash(product)).isNotEqualTo(hashBefore);

            // removing a member takes values away again, the retired value is reported
            assertThat(api.delete("/api/meta/sets/" + setId + "/items/" + itemId(setId, "FLOAT")).ok())
                    .isTrue();
            JsonNode third = preview(productId, csv);
            assertThat(rowIssueCodes(third, 0)).isEmpty();
            assertThat(rowIssueCodes(third, 1)).contains("TYPE_MISMATCH");
            assertThat(third.get("sampleRows").get(1).get("issues").get(0).get("message").asString())
                    .contains("FIXED/SWAP");
        } finally {
            removeProductAndSet(product, setId, null);
        }
    }

    @Test
    void batchValidationCountsTheValueTypeAsCoverageAndRejectsRetiredValuesOnEdit() {
        String label = "ENUMV_" + suffix();
        String setId = createMetaSet(Map.of("name", label, "type", "VALUE", "asValueType", true));
        EnumProduct product = null;
        String taskId = null;
        try {
            api.post("/api/meta/sets/" + setId + "/items/batch", api.toJson(Map.of("text", "FIXED\nFLOAT")));
            product = productWithEnumField(label);
            String productId = product.productId();
            String csv = "Method,Remarks\nFIXED,first\nFIXED,second\n";
            var upload = api.upload("/api/uploads", "enumv_" + suffix() + ".csv",
                    csv.getBytes(StandardCharsets.UTF_8));
            var imported = api.post("/api/imports", api.toJson(Map.of(
                    "uploadId", upload.json().get("uploadId").asString(), "force", false,
                    "sheets", List.of(Map.of("sheetIndex", 0, "productId", productId)))));
            assertThat(imported.ok()).as(imported.body()).isTrue();
            taskId = imported.json().get("taskId").asString();
            String batchId = imported.json().get("batches").get(0).get("batchId").asString();

            // the enumerated column is covered by its value type instead of being reported as unruled
            JsonNode validation = api.get("/api/batches/" + batchId + "/validation").json();
            JsonNode method = fieldStat(validation, "method");
            assertThat(method.get("ruled").asBoolean()).isTrue();
            assertThat(method.get("implicit").asBoolean()).isTrue();
            assertThat(method.get("expression").asString()).isEqualTo("SET:" + label);
            List<String> unruled = new ArrayList<>();
            validation.get("unruledFields").forEach(node -> unruled.add(node.asString()));
            assertThat(unruled).doesNotContain("Method");

            // an edit is checked against the same list: one clear error, no bogus "is empty" beside it
            String caseId = api.get("/api/batches/" + batchId + "/cases").json().get("items").get(0)
                    .get("id").asString();
            JsonNode detail = api.get("/api/cases/" + caseId).json();
            var rejected = api.patch("/api/cases/" + caseId, api.toJson(Map.of(
                    "version", detail.get("version").asInt(), "values", Map.of("method", "SWAP"))));
            assertThat(rejected.status()).isEqualTo(400);
            JsonNode issues = rejected.json().get("details").get("issues");
            assertThat(issues).hasSize(1);
            assertThat(issues.get(0).get("code").asString()).isEqualTo("TYPE_MISMATCH");
            assertThat(issues.get(0).get("fieldKey").asString()).isEqualTo("method");

            // a retired member is rejected the same way once it leaves the set
            assertThat(api.delete("/api/meta/sets/" + setId + "/items/" + itemId(setId, "FIXED")).ok())
                    .isTrue();
            var retired = api.patch("/api/cases/" + caseId, api.toJson(Map.of(
                    "version", detail.get("version").asInt(), "values", Map.of("method", "FIXED"))));
            assertThat(retired.status()).isEqualTo(400);
            assertThat(retired.json().get("details").get("issues").get(0).get("code").asString())
                    .isEqualTo("TYPE_MISMATCH");

            // the rows written before the change are reported apart: the run keeps its pass meaning,
            // and the drifted values are listed with the values the set holds now
            JsonNode afterRetire = api.get("/api/batches/" + batchId + "/validation").json();
            assertThat(afterRetire.get("rowsFailed").asInt()).isZero();
            assertThat(afterRetire.get("rowsBlocked").asInt()).isZero();
            JsonNode drifted = afterRetire.get("enumMismatches");
            assertThat(drifted).hasSize(2);
            assertThat(drifted.get(0).get("fieldKey").asString()).isEqualTo("method");
            assertThat(drifted.get(0).get("value").asString()).isEqualTo("FIXED");
            assertThat(drifted.get(0).get("setName").asString()).isEqualTo(label);
            assertThat(drifted.get(0).get("rowNo").asInt()).isPositive();
            List<String> allowed = new ArrayList<>();
            drifted.get(0).get("allowed").forEach(node -> allowed.add(node.asString()));
            assertThat(allowed).containsExactly("FLOAT");
        } finally {
            removeProductAndSet(product, setId, taskId);
        }
    }

    /**
     * Removes what the test created: the imported rows, the product, its base product and the set.
     *
     * <p>The set cannot be deleted while a field uses it, and its value type link is a member of the
     * built-in value type set, so leaving it behind would be visible to the other tests.
     */
    private void removeProductAndSet(EnumProduct product, String setId, String taskId) {
        if (taskId != null) {
            api.delete("/api/tasks/" + taskId);
        }
        if (product != null) {
            api.delete("/api/catalog/products/" + product.productId());
            api.delete("/api/catalog/base-products/" + product.baseId());
        }
        api.delete("/api/meta/sets/" + setId);
    }

    private JsonNode fieldStat(JsonNode validation, String fieldKey) {
        for (JsonNode field : validation.get("fields")) {
            if (fieldKey.equals(field.get("fieldKey").asString())) {
                return field;
            }
        }
        throw new IllegalStateException("Field '" + fieldKey + "' not reported by the validation");
    }

    private String itemId(String setId, String label) {
        for (JsonNode item : api.get("/api/meta/sets/" + setId + "/items").json()) {
            if (label.equals(item.get("label").asString())) {
                return item.get("id").asString();
            }
        }
        throw new IllegalStateException("Item '" + label + "' not found");
    }
}
