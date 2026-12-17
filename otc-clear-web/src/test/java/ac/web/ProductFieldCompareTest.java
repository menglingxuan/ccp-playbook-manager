package ac.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * Field comparison of two catalogue entries.
 *
 * <p>Either side may be a base product or a product, so the same endpoint serves base to product,
 * base to base and product to product comparisons. The result is read-only and lists the fields of
 * both definitions with the attributes that differ.
 */
class ProductFieldCompareTest extends AbstractIntegrationTest {

    private static String suffix() {
        return UUID.randomUUID().toString().substring(0, 6).toUpperCase();
    }

    /** Field payload with an explicit value type and required flag. */
    private Map<String, Object> field(String header, String valueType, boolean required, int sortOrder) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("header", header);
        payload.put("displayName", header);
        payload.put("aliases", List.of());
        payload.put("valueTypeId", valueType(valueType));
        payload.put("roleId", role("BUSINESS"));
        payload.put("tags", List.of());
        payload.put("required", required);
        payload.put("sortOrder", sortOrder);
        return payload;
    }

    private JsonNode compare(String leftType, String leftId, String rightType, String rightId,
            Map<String, Object> extra) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("leftType", leftType);
        payload.put("leftId", leftId);
        payload.put("rightType", rightType);
        payload.put("rightId", rightId);
        payload.putAll(extra);
        var response = api.post("/api/catalog/compare", api.toJson(payload));
        assertThat(response.ok()).as(response.body()).isTrue();
        return response.json();
    }

    private static JsonNode row(JsonNode result, String leftHeader) {
        for (JsonNode field : result.get("fields")) {
            JsonNode left = field.get("leftHeader");
            if (left != null && !left.isNull() && leftHeader.equals(left.asString())) {
                return field;
            }
        }
        throw new IllegalStateException("Field " + leftHeader + " not in " + result.get("fields"));
    }

    @Test
    void theComparedFieldsCarryTheKeyAndBlankColumnMarksOfBothSides() {
        String name = "CMP_" + suffix();
        String leftBase = createBaseProduct("MW", Map.of("name", "L " + name)).get("id").asString();
        assertThat(api.post("/api/catalog/base-products/" + leftBase + "/fields/from-columns",
                api.toJson(Map.of("fields", List.of(
                        Map.of("header", "$col1", "blankColumn", true),
                        Map.of("header", "Trade Ref"))))).ok()).isTrue();
        JsonNode leftFields = api.get("/api/catalog/base-products/" + leftBase).json().get("fields");
        for (JsonNode field : leftFields) {
            if ("Trade Ref".equals(field.get("header").asString())) {
                assertThat(api.put("/api/catalog/base-products/" + leftBase + "/key-field",
                        api.toJson(Map.of("fieldId", field.get("id").asString()))).ok()).isTrue();
            }
        }
        String rightBase = createBaseProduct("MW", Map.of("name", "R " + name)).get("id").asString();
        assertThat(api.post("/api/catalog/base-products/" + rightBase + "/fields/from-columns",
                api.toJson(Map.of("fields", List.of(
                        Map.of("header", "$col1"),
                        Map.of("header", "Trade Ref"))))).ok()).isTrue();

        JsonNode result = compare("BASE", leftBase, "BASE", rightBase, Map.of());
        JsonNode blank = row(result, "$col1");
        assertThat(blank.get("leftBlankColumn").asBoolean()).isTrue();
        assertThat(blank.get("leftKeyField").asBoolean()).isFalse();
        assertThat(blank.get("rightBlankColumn").asBoolean()).isFalse();
        JsonNode key = row(result, "Trade Ref");
        assertThat(key.get("leftKeyField").asBoolean()).isTrue();
        assertThat(key.get("leftBlankColumn").asBoolean()).isFalse();
        assertThat(key.get("rightKeyField").asBoolean()).isFalse();

        assertThat(api.delete("/api/catalog/base-products/" + leftBase).ok()).isTrue();
        assertThat(api.delete("/api/catalog/base-products/" + rightBase).ok()).isTrue();
    }

    @Test
    void baseProductCanBeComparedWithOneOfItsProducts() {
        String name = "CMP_" + suffix();
        String baseId = createBaseProduct("MW", Map.of("name", name)).get("id").asString();
        assertThat(api.post("/api/catalog/base-products/" + baseId + "/fields",
                api.toJson(field("Amount", "DECIMAL", false, 1))).ok()).isTrue();
        assertThat(api.post("/api/catalog/base-products/" + baseId + "/fields",
                api.toJson(field("Currency", "TEXT", false, 2))).ok()).isTrue();
        String productId = api.post("/api/catalog/base-products/" + baseId + "/products",
                api.toJson(Map.of("name", "P " + name))).json().get("id").asString();

        // a fresh copy differs in nothing
        JsonNode same = compare("BASE", baseId, "PRODUCT", productId, Map.of());
        assertThat(same.get("summary").get("fieldsCompared").asInt()).isEqualTo(2);
        assertThat(same.get("summary").get("fieldsDifferent").asInt()).isZero();
        assertThat(same.get("left").get("type").asString()).isEqualTo("BASE");
        assertThat(same.get("right").get("type").asString()).isEqualTo("PRODUCT");
        assertThat(same.get("right").get("baseName").asString()).isEqualTo(name);

        // tightening the required flag on the copy is a difference of that field
        String fieldId = row(same, "Amount").get("rightFieldKey").asString();
        String productFieldId = null;
        for (JsonNode field : api.get("/api/catalog/products/" + productId).json().get("fields")) {
            if (fieldId.equals(field.get("fieldKey").asString())) {
                productFieldId = field.get("id").asString();
            }
        }
        assertThat(productFieldId).isNotNull();
        Map<String, Object> tighten = new LinkedHashMap<>();
        tighten.put("required", true);
        tighten.put("sortOrder", 1);
        tighten.put("tags", List.of());
        var tightened = api.patch("/api/catalog/products/" + productId + "/fields/" + productFieldId,
                api.toJson(tighten));
        assertThat(tightened.ok()).as(tightened.body()).isTrue();

        // a required / optional difference is ignored by default, so the tightened copy still matches
        JsonNode ignored = compare("BASE", baseId, "PRODUCT", productId, Map.of());
        assertThat(ignored.get("options").get("ignoreRequired").asBoolean()).isTrue();
        assertThat(ignored.get("summary").get("fieldsDifferent").asInt()).isZero();
        assertThat(row(ignored, "Amount").get("status").asString()).isEqualTo("SAME");

        // asking for the flag turns it back into a difference of that field
        JsonNode changed = compare("BASE", baseId, "PRODUCT", productId,
                Map.of("ignoreRequired", false));
        assertThat(changed.get("summary").get("fieldsDifferent").asInt()).isEqualTo(1);
        JsonNode amount = row(changed, "Amount");
        assertThat(amount.get("status").asString()).isEqualTo("DIFFERENT");
        assertThat(amount.get("attributes")).hasSize(1);
        assertThat(amount.get("attributes").get(0).get("attribute").asString())
                .isEqualTo("required");
        assertThat(amount.get("attributes").get(0).get("leftValue").asString()).isEqualTo("false");
        assertThat(amount.get("attributes").get(0).get("rightValue").asString()).isEqualTo("true");

        assertThat(api.delete("/api/catalog/products/" + productId).ok()).isTrue();
        assertThat(api.delete("/api/catalog/base-products/" + baseId).ok()).isTrue();
    }

    @Test
    void droppedFieldsAndOrderFollowTheOptions() {
        String name = "CMP_" + suffix();
        String baseId = createBaseProduct("MW", Map.of("name", name)).get("id").asString();
        String keep = api.post("/api/catalog/base-products/" + baseId + "/fields",
                api.toJson(field("Keep", "TEXT", false, 1))).json().get("fieldKey").asString();
        api.post("/api/catalog/base-products/" + baseId + "/fields",
                api.toJson(field("Drop", "TEXT", false, 2)));
        api.post("/api/catalog/base-products/" + baseId + "/fields",
                api.toJson(field("Managed", "TEXT", false, 3)));
        // the managed column is declared as such, so the option has something to exclude
        for (JsonNode field : api.get("/api/catalog/base-products/" + baseId).json().get("fields")) {
            if ("Managed".equals(field.get("header").asString())) {
                Map<String, Object> payload = field("Managed", "TEXT", false, 3);
                payload.put("roleId", role("MANAGED"));
                assertThat(api.patch("/api/catalog/base-products/" + baseId + "/fields/"
                        + field.get("id").asString(), api.toJson(payload)).ok()).isTrue();
            }
        }
        String productId = api.post("/api/catalog/base-products/" + baseId + "/products",
                api.toJson(Map.of("name", "P " + name, "excludedFieldKeys", List.of("drop"))))
                .json().get("id").asString();

        // the product dropped one field, so the base side reports it as left only
        JsonNode dropped = compare("BASE", baseId, "PRODUCT", productId, Map.of());
        assertThat(dropped.get("summary").get("fieldsLeftOnly").asInt()).as(dropped.toString())
                .isEqualTo(1);
        assertThat(dropped.get("summary").get("fieldsRightOnly").asInt()).isZero();

        // excluding the managed columns leaves the two business fields only
        JsonNode withoutManaged = compare("BASE", baseId, "PRODUCT", productId,
                Map.of("excludeManaged", true));
        assertThat(withoutManaged.get("options").get("excludeManaged").asBoolean()).isTrue();
        assertThat(withoutManaged.get("summary").get("managedExcluded").asInt()).isEqualTo(1);
        for (JsonNode field : withoutManaged.get("fields")) {
            assertThat(field.get("managed").asBoolean()).isFalse();
        }

        // moving a field is only a difference when the order is compared
        List<String> fieldIds = new ArrayList<>();
        for (JsonNode field : api.get("/api/catalog/base-products/" + baseId).json().get("fields")) {
            if (!keep.equals(field.get("fieldKey").asString())) {
                fieldIds.add(field.get("id").asString());
            }
        }
        String keepId = null;
        for (JsonNode field : api.get("/api/catalog/base-products/" + baseId).json().get("fields")) {
            if (keep.equals(field.get("fieldKey").asString())) {
                keepId = field.get("id").asString();
            }
        }
        // the kept field moves behind the others, the product keeps the inherited order
        List<String> order = new ArrayList<>(fieldIds);
        order.add(keepId);
        assertThat(api.post("/api/catalog/base-products/" + baseId + "/fields/reorder",
                api.toJson(Map.of("fieldIds", order))).ok()).isTrue();

        JsonNode withoutOrder = compare("BASE", baseId, "PRODUCT", productId,
                Map.of("excludeManaged", true));
        assertThat(withoutOrder.get("summary").get("fieldsMoved").asInt()).isZero();
        assertThat(withoutOrder.get("summary").get("orderDifferent").asBoolean()).isFalse();

        JsonNode withOrder = compare("BASE", baseId, "PRODUCT", productId,
                Map.of("excludeManaged", true, "compareOrder", true));
        assertThat(withOrder.get("summary").get("orderDifferent").asBoolean()).isTrue();
        assertThat(withOrder.get("summary").get("fieldsMoved").asInt()).isEqualTo(1);
        assertThat(row(withOrder, "Keep").get("status").asString()).isEqualTo("MOVED");

        assertThat(api.delete("/api/catalog/products/" + productId).ok()).isTrue();
        assertThat(api.delete("/api/catalog/base-products/" + baseId).ok()).isTrue();
    }

    @Test
    void aDifferentValueFormatCountsAsADifference() {
        String suffix = suffix();
        String leftBase = createBaseProduct("MW", Map.of("name", "CMPF_" + suffix)).get("id").asString();
        Map<String, Object> leftField = field("Amount", "DECIMAL", false, 1);
        leftField.put("format", "DECIMAL|0.00");
        api.post("/api/catalog/base-products/" + leftBase + "/fields", api.toJson(leftField));

        String rightBase = createBaseProduct("MW", Map.of("name", "CMPG_" + suffix)).get("id").asString();
        Map<String, Object> rightField = field("Amount", "DECIMAL", false, 1);
        rightField.put("format", "DECIMAL|#,##0.00");
        api.post("/api/catalog/base-products/" + rightBase + "/fields", api.toJson(rightField));

        // the format decides how a cell is parsed, so a different one is a definition difference
        JsonNode different = compare("BASE", leftBase, "BASE", rightBase, Map.of());
        assertThat(different.get("summary").get("fieldsDifferent").asInt()).isEqualTo(1);
        JsonNode amount = row(different, "Amount");
        assertThat(amount.get("status").asString()).isEqualTo("DIFFERENT");
        assertThat(amount.get("attributes")).hasSize(1);
        assertThat(amount.get("attributes").get(0).get("attribute").asString()).isEqualTo("format");
        assertThat(amount.get("attributes").get(0).get("leftValue").asString()).isEqualTo("1000.00");
        assertThat(amount.get("attributes").get(0).get("rightValue").asString()).isEqualTo("1,000.00");

        // a field without a spec is read with the default of its type, so it equals the explicit default
        String defaultBase = createBaseProduct("MW", Map.of("name", "CMPH_" + suffix)).get("id").asString();
        api.post("/api/catalog/base-products/" + defaultBase + "/fields",
                api.toJson(field("Amount", "DECIMAL", false, 1)));
        String explicitBase = createBaseProduct("MW", Map.of("name", "CMPI_" + suffix)).get("id").asString();
        Map<String, Object> explicitDefault = field("Amount", "DECIMAL", false, 1);
        explicitDefault.put("format", "DECIMAL|#,##0.*");
        api.post("/api/catalog/base-products/" + explicitBase + "/fields", api.toJson(explicitDefault));

        JsonNode same = compare("BASE", defaultBase, "BASE", explicitBase, Map.of());
        assertThat(same.get("summary").get("fieldsDifferent").asInt()).as(same.toString()).isZero();

        for (String baseId : List.of(leftBase, rightBase, defaultBase, explicitBase)) {
            assertThat(api.delete("/api/catalog/base-products/" + baseId).ok()).isTrue();
        }
    }

    @Test
    void productsOfDifferentBaseProductsCanBeCompared() {
        String suffix = suffix();
        String leftBase = createBaseProduct("MW", Map.of("name", "CMPL_" + suffix)).get("id").asString();
        api.post("/api/catalog/base-products/" + leftBase + "/fields",
                api.toJson(field("Trade ID", "TEXT", true, 1)));
        String leftProduct = api.post("/api/catalog/base-products/" + leftBase + "/products",
                api.toJson(Map.of("name", "PL " + suffix))).json().get("id").asString();

        String rightBase = createBaseProduct("CFETS", Map.of("name", "CMPR_" + suffix)).get("id").asString();
        api.post("/api/catalog/base-products/" + rightBase + "/fields",
                api.toJson(field("Notional", "DECIMAL", false, 1)));
        String rightProduct = api.post("/api/catalog/base-products/" + rightBase + "/products",
                api.toJson(Map.of("name", "PR " + suffix))).json().get("id").asString();

        JsonNode result = compare("PRODUCT", leftProduct, "PRODUCT", rightProduct, Map.of());
        assertThat(result.get("summary").get("fieldsCompared").asInt()).isZero();
        assertThat(result.get("summary").get("fieldsLeftOnly").asInt()).isEqualTo(1);
        assertThat(result.get("summary").get("fieldsRightOnly").asInt()).isEqualTo(1);
        // fields are only paired by column name, which the options echo back
        assertThat(result.get("options").has("matchBy")).isFalse();

        assertThat(api.delete("/api/catalog/products/" + leftProduct).ok()).isTrue();
        assertThat(api.delete("/api/catalog/products/" + rightProduct).ok()).isTrue();
        assertThat(api.delete("/api/catalog/base-products/" + leftBase).ok()).isTrue();
        assertThat(api.delete("/api/catalog/base-products/" + rightBase).ok()).isTrue();
    }

    @Test
    void caseDifferencesFollowTheIgnoreCaseOption() {
        String suffix = suffix();
        String leftBase = createBaseProduct("MW", Map.of("name", "CIA_" + suffix)).get("id").asString();
        Map<String, Object> leftField = field("Trade Amount", "TEXT", false, 1);
        leftField.put("remark", "Check");
        assertThat(api.post("/api/catalog/base-products/" + leftBase + "/fields",
                api.toJson(leftField)).ok()).isTrue();

        String upperBase = createBaseProduct("MW", Map.of("name", "CIB_" + suffix)).get("id").asString();
        Map<String, Object> upperField = field("trade amount", "TEXT", false, 1);
        upperField.put("remark", "check");
        assertThat(api.post("/api/catalog/base-products/" + upperBase + "/fields",
                api.toJson(upperField)).ok()).isTrue();

        // ignoring case is the default: the two column names and remarks match
        JsonNode loose = compare("BASE", leftBase, "BASE", upperBase, Map.of());
        assertThat(loose.get("options").get("ignoreCase").asBoolean()).isTrue();
        assertThat(loose.get("summary").get("fieldsCompared").asInt()).isEqualTo(1);
        assertThat(loose.get("summary").get("fieldsDifferent").asInt()).isZero();
        assertThat(row(loose, "Trade Amount").get("status").asString()).isEqualTo("SAME");

        // with the option off the names no longer pair, so both sides report their own column
        JsonNode strict = compare("BASE", leftBase, "BASE", upperBase, Map.of("ignoreCase", false));
        assertThat(strict.get("options").get("ignoreCase").asBoolean()).isFalse();
        assertThat(strict.get("summary").get("fieldsCompared").asInt()).isZero();
        assertThat(strict.get("summary").get("fieldsLeftOnly").asInt()).isEqualTo(1);
        assertThat(strict.get("summary").get("fieldsRightOnly").asInt()).isEqualTo(1);

        // the same header with a differently cased remark is only a difference without the option
        String shiftedBase = createBaseProduct("MW", Map.of("name", "CIC_" + suffix)).get("id").asString();
        Map<String, Object> shiftedField = field("Trade Amount", "TEXT", false, 1);
        shiftedField.put("remark", "CHECK");
        assertThat(api.post("/api/catalog/base-products/" + shiftedBase + "/fields",
                api.toJson(shiftedField)).ok()).isTrue();

        JsonNode remarkLoose = compare("BASE", leftBase, "BASE", shiftedBase, Map.of());
        assertThat(remarkLoose.get("summary").get("fieldsDifferent").asInt()).isZero();
        JsonNode remarkStrict = compare("BASE", leftBase, "BASE", shiftedBase, Map.of("ignoreCase", false));
        assertThat(remarkStrict.get("summary").get("fieldsDifferent").asInt()).isEqualTo(1);
        JsonNode remark = row(remarkStrict, "Trade Amount");
        assertThat(remark.get("attributes")).hasSize(1);
        assertThat(remark.get("attributes").get(0).get("attribute").asString()).isEqualTo("remark");

        for (String baseId : List.of(leftBase, upperBase, shiftedBase)) {
            assertThat(api.delete("/api/catalog/base-products/" + baseId).ok()).isTrue();
        }
    }

    @Test
    void compareSourcesOfferBothKindsAndInvalidRequestsAreRejected() {
        JsonNode sources = api.get("/api/catalog/compare/sources").json();
        assertThat(sources.size()).isGreaterThan(1);
        List<String> types = new ArrayList<>();
        sources.forEach(source -> types.add(source.get("type").asString()));
        assertThat(types).contains("BASE", "PRODUCT");
        assertThat(sources.get(0).get("type").asString()).isEqualTo("BASE");

        String baseId = sources.get(0).get("id").asString();
        // the same definition on both sides compares nothing
        assertThat(api.post("/api/catalog/compare", api.toJson(Map.of(
                "leftType", "BASE", "leftId", baseId, "rightType", "BASE", "rightId", baseId)))
                .status()).isEqualTo(400);
        // an unknown kind and an unknown id are rejected
        assertThat(api.post("/api/catalog/compare", api.toJson(Map.of(
                "leftType", "SOMETHING", "leftId", baseId, "rightType", "BASE", "rightId", baseId)))
                .status()).isEqualTo(400);
        assertThat(api.post("/api/catalog/compare", api.toJson(Map.of(
                "leftType", "BASE", "leftId", UUID.randomUUID().toString(),
                "rightType", "BASE", "rightId", baseId))).status()).isEqualTo(404);
    }
}
