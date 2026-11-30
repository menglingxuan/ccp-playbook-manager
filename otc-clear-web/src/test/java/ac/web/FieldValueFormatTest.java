package ac.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * Value formats declared on a field.
 *
 * <p>A format is a self describing spec ({@code TYPE|pattern}), so the dictionary only offers the
 * options: the field keeps the spec itself and the importer parses its text strictly with it. Every
 * normalized type always has a format — the default of its type when the request carries none — so
 * there is no automatic recognition left to fall back on.
 */
class FieldValueFormatTest extends AbstractIntegrationTest {

    private static String suffix() {
        return UUID.randomUUID().toString().substring(0, 6).toUpperCase();
    }

    @AfterEach
    void removeCreatedBaseProducts() {
        for (JsonNode group : api.get("/api/catalog").json()) {
            if (!"CFETS".equals(group.get("name").asString())) {
                continue;
            }
            for (JsonNode base : group.get("baseProducts")) {
                if (base.get("name").asString().startsWith("Format base ")) {
                    api.delete("/api/catalog/base-products/" + base.get("id").asString());
                }
            }
        }
    }

    private String newBaseProduct() {
        return createBaseProduct("CFETS", Map.of("name", "Format base " + suffix())).get("id").asString();
    }

    private Map<String, Object> field(String header, String valueTypeCode, String format) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("header", header);
        payload.put("displayName", header);
        payload.put("aliases", List.of());
        payload.put("valueTypeId", valueType(valueTypeCode));
        payload.put("roleId", role("BUSINESS"));
        payload.put("tags", List.of());
        payload.put("required", true);
        if (format != null) {
            payload.put("format", format);
        }
        return payload;
    }

    private JsonNode fields(String baseId) {
        return api.get("/api/catalog/base-products/" + baseId).json().get("fields");
    }

    private JsonNode fieldByKey(String baseId, String fieldKey) {
        for (JsonNode field : fields(baseId)) {
            if (fieldKey.equals(field.get("fieldKey").asString())) {
                return field;
            }
        }
        throw new IllegalStateException("Field " + fieldKey + " not found");
    }

    @Test
    void theChosenFormatIsStoredOnTheField() {
        String baseId = newBaseProduct();
        String path = "/api/catalog/base-products/" + baseId + "/fields";
        var created = api.post(path, api.toJson(field("Trade Date", "DATE", "DATE|dd/MM/yyyy")));
        assertThat(created.ok()).as(created.body()).isTrue();
        assertThat(created.json().get("format").asString()).isEqualTo("DATE|dd/MM/yyyy");
        assertThat(fieldByKey(baseId, "tradeDate").get("format").asString()).isEqualTo("DATE|dd/MM/yyyy");

        // a request without a format gets the default of the type, text keeps none
        var plain = api.post(path, api.toJson(field("Maturity Date", "DATE", null)));
        assertThat(plain.ok()).as(plain.body()).isTrue();
        assertThat(plain.json().get("format").asString()).isEqualTo("DATE|yyyy-MM-dd");
        var comment = api.post(path, api.toJson(field("Comment", "TEXT", null)));
        assertThat(comment.ok()).as(comment.body()).isTrue();
        assertThat(comment.json().get("format").asString()).isEmpty();
    }

    @Test
    void aFormatThatDoesNotFitTheValueTypeIsRejected() {
        String baseId = newBaseProduct();
        String path = "/api/catalog/base-products/" + baseId + "/fields";

        var wrongType = api.post(path, api.toJson(field("Trade Date", "DATE", "DECIMAL|0.00")));
        assertThat(wrongType.ok()).isFalse();
        assertThat(wrongType.status()).isEqualTo(400);
        assertThat(wrongType.body()).contains("DECIMAL").contains("DATE");

        var badPattern = api.post(path, api.toJson(field("Trade Date", "DATE", "DATE|'unclosed")));
        assertThat(badPattern.status()).isEqualTo(400);

        assertThat(fields(baseId)).isEmpty();
    }

    @Test
    void theDefaultFormatIsReplacedWhenTheValueTypeChanges() {
        String baseId = newBaseProduct();
        String path = "/api/catalog/base-products/" + baseId + "/fields";
        assertThat(api.post(path, api.toJson(field("Trade Date", "DATE", "DATE|dd/MM/yyyy"))).ok()).isTrue();
        JsonNode stored = fieldByKey(baseId, "tradeDate");

        Map<String, Object> update = new LinkedHashMap<>();
        update.put("fieldKey", stored.get("fieldKey").asString());
        update.put("header", stored.get("header").asString());
        update.put("displayName", stored.get("displayName").asString());
        update.put("aliases", List.of());
        update.put("valueTypeId", valueType("DECIMAL"));
        update.put("roleId", stored.get("roleId").asString());
        update.put("tags", List.of());
        update.put("required", true);
        update.put("sortOrder", stored.get("sortOrder").asInt());
        // the format is untouched by the request, so the switch to decimals brings its own default
        var patched = api.patch(path + "/" + stored.get("id").asString(), api.toJson(update));
        assertThat(patched.ok()).as(patched.body()).isTrue();
        assertThat(patched.json().get("format").asString()).isEqualTo("DECIMAL|#,##0.*");
    }

    @Test
    void theImportParsesWithTheDeclaredFormat() {
        String baseName = "Format base " + suffix();
        String baseId = createBaseProduct("CFETS", Map.of("name", baseName)).get("id").asString();
        String path = "/api/catalog/base-products/" + baseId + "/fields";
        assertThat(api.post(path, api.toJson(field("Trade Ref", "TEXT", null))).ok()).isTrue();
        assertThat(api.post(path, api.toJson(field("Trade Date", "DATE", "DATE|dd/MM/yyyy"))).ok()).isTrue();
        assertThat(api.post(path, api.toJson(field("Notional", "DECIMAL", "DECIMAL|#,##0.00"))).ok()).isTrue();
        String productId = api.post("/api/catalog/base-products/" + baseId + "/products",
                api.toJson(Map.of("name", "FP " + baseName))).json().get("id").asString();
        JsonNode productFields = api.get("/api/catalog/products/" + productId).json().get("fields");
        for (JsonNode productField : productFields) {
            assertThat(productField.get("format").asString())
                    .as("format of %s", productField.get("header").asString())
                    .isEqualTo(switch (productField.get("header").asString()) {
                        case "Trade Date" -> "DATE|dd/MM/yyyy";
                        case "Notional" -> "DECIMAL|#,##0.00";
                        default -> "";
                    });
        }

        String good = "FMT-" + suffix();
        String bad = "FMT-" + suffix();
        String csv = """
                Trade Ref,Trade Date,Notional
                %s,03/11/2026,"1,000.00"
                %s,2026-11-03,2000
                """.formatted(good, bad);

        var upload = api.upload("/api/uploads", "format_" + suffix() + ".csv",
                csv.getBytes(StandardCharsets.UTF_8));
        assertThat(upload.ok()).as(upload.body()).isTrue();
        String uploadId = upload.json().get("uploadId").asString();
        assertThat(api.post("/api/uploads/" + uploadId + "/preview", api.toJson(Map.of(
                "sheetIndex", 0, "productId", productId))).ok()).isTrue();
        var imported = api.post("/api/imports", api.toJson(Map.of(
                "uploadId", uploadId,
                "force", false,
                "stopAtFirstError", false,
                "sheets", List.of(Map.of("sheetIndex", 0, "productId", productId)))));
        assertThat(imported.ok()).as(imported.body()).isTrue();
        JsonNode task = imported.json();
        // the ISO row breaks the declared day/month/year format, so only one row survives
        assertThat(task.get("totalRows").asInt()).isEqualTo(2);
        assertThat(task.get("invalidRows").asInt()).as(task.toString()).isEqualTo(1);
        assertThat(task.get("issues").toString()).contains("TYPE_MISMATCH");

        String batchId = task.get("batches").get(0).get("batchId").asString();
        JsonNode cases = api.get("/api/batches/" + batchId + "/cases?page=1&size=10").json().get("items");
        JsonNode goodDetail = null;
        for (JsonNode item : cases) {
            JsonNode detail = api.get("/api/cases/" + item.get("id").asString()).json();
            if (good.equals(detail.get("values").get("tradeRef").asString())) {
                goodDetail = detail;
            }
        }
        assertThat(goodDetail).as("case of %s", good).isNotNull();
        // the raw text is kept, the normalized copy follows the declared format
        assertThat(goodDetail.get("values").get("tradeDate").asString()).isEqualTo("03/11/2026");
        assertThat(goodDetail.get("data").get("tradeDate").asString()).isEqualTo("2026-11-03");
        assertThat(goodDetail.get("data").get("notional").decimalValue()).isEqualByComparingTo("1000");
    }

    @Test
    void theDefaultDecimalFormatKeepsEveryPrecision() {
        String baseName = "Format base " + suffix();
        String baseId = createBaseProduct("CFETS", Map.of("name", baseName)).get("id").asString();
        String path = "/api/catalog/base-products/" + baseId + "/fields";
        assertThat(api.post(path, api.toJson(field("Trade Ref", "TEXT", null))).ok()).isTrue();
        assertThat(api.post(path, api.toJson(field("Rate", "DECIMAL", null))).ok()).isTrue();
        assertThat(fieldByKey(baseId, "rate").get("format").asString()).isEqualTo("DECIMAL|#,##0.*");
        String productId = api.post("/api/catalog/base-products/" + baseId + "/products",
                api.toJson(Map.of("name", "FP " + baseName))).json().get("id").asString();

        String csv = """
                Trade Ref,Rate
                DEF-%s,-0.0325
                """.formatted(suffix());
        var upload = api.upload("/api/uploads", "default_" + suffix() + ".csv",
                csv.getBytes(StandardCharsets.UTF_8));
        String uploadId = upload.json().get("uploadId").asString();
        var imported = api.post("/api/imports", api.toJson(Map.of(
                "uploadId", uploadId,
                "force", false,
                "sheets", List.of(Map.of("sheetIndex", 0, "productId", productId)))));
        assertThat(imported.ok()).as(imported.body()).isTrue();
        assertThat(imported.json().get("issues").toString()).isEqualTo("[]");
    }

    @Test
    void theQuickFieldDialogCanSetAFormatPerColumn() {
        String baseId = newBaseProduct();
        String path = "/api/catalog/base-products/" + baseId;
        byte[] file = "Trade Ref,Trade Date,Notional\nR-1,2026-01-02,1000000\n"
                .getBytes(StandardCharsets.UTF_8);
        var analysis = api.upload(path + "/fields/inspect", "columns.csv", file);
        assertThat(analysis.ok()).as(analysis.body()).isTrue();

        List<Map<String, Object>> reviewed = new java.util.ArrayList<>();
        for (JsonNode column : analysis.json().get("columns")) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("header", column.get("header").asString());
            entry.put("required", true);
            if ("Trade Date".equals(column.get("header").asString())) {
                entry.put("valueTypeId", valueType("DATE"));
                entry.put("format", "DATE|yyyy/MM/dd");
            } else if ("Notional".equals(column.get("header").asString())) {
                entry.put("valueTypeId", valueType("DECIMAL"));
                entry.put("format", "DECIMAL|#,##0.00");
            }
            reviewed.add(entry);
        }
        var created = api.post(path + "/fields/from-columns", api.toJson(Map.of("fields", reviewed)));
        assertThat(created.ok()).as(created.body()).isTrue();
        assertThat(created.json().get("created")).hasSize(3);

        assertThat(fieldByKey(baseId, "tradeDate").get("format").asString()).isEqualTo("DATE|yyyy/MM/dd");
        assertThat(fieldByKey(baseId, "notional").get("format").asString()).isEqualTo("DECIMAL|#,##0.00");
        assertThat(fieldByKey(baseId, "tradeRef").get("format").asString()).isEmpty();
    }

    @Test
    void anEpochTimestampIsNormalizedToUtc() {
        String baseName = "Format base " + suffix();
        String baseId = createBaseProduct("CFETS", Map.of("name", baseName)).get("id").asString();
        String path = "/api/catalog/base-products/" + baseId + "/fields";
        assertThat(api.post(path, api.toJson(field("Trade Ref", "TEXT", null))).ok()).isTrue();
        assertThat(api.post(path, api.toJson(field("Booked At", "TIMESTAMP", null))).ok()).isTrue();
        // the type is new, so its default format is the first one it offers
        assertThat(fieldByKey(baseId, "bookedAt").get("format").asString()).isEqualTo("TIMESTAMP|s");
        String productId = api.post("/api/catalog/base-products/" + baseId + "/products",
                api.toJson(Map.of("name", "FP " + baseName))).json().get("id").asString();

        String csv = """
                Trade Ref,Booked At
                TS-%s,1794256440
                """.formatted(suffix());
        var upload = api.upload("/api/uploads", "epoch_" + suffix() + ".csv",
                csv.getBytes(StandardCharsets.UTF_8));
        String uploadId = upload.json().get("uploadId").asString();
        var imported = api.post("/api/imports", api.toJson(Map.of(
                "uploadId", uploadId,
                "force", false,
                "sheets", List.of(Map.of("sheetIndex", 0, "productId", productId)))));
        assertThat(imported.ok()).as(imported.body()).isTrue();
        assertThat(imported.json().get("issues").toString()).as(imported.body()).isEqualTo("[]");

        String batchId = imported.json().get("batches").get(0).get("batchId").asString();
        JsonNode cases = api.get("/api/batches/" + batchId + "/cases?page=1&size=10").json().get("items");
        JsonNode detail = api.get("/api/cases/" + cases.get(0).get("id").asString()).json();
        // the text stays an epoch, the normalized copy is the UTC date time it names
        assertThat(detail.get("values").get("bookedAt").asString()).isEqualTo("1794256440");
        assertThat(detail.get("data").get("bookedAt").asString()).isEqualTo("2026-11-09T20:34:00");
    }

    @Test
    void theVerticalViewCarriesTheNormalizedCopyForTheValueFilter() {
        String baseName = "Format base " + suffix();
        String baseId = createBaseProduct("CFETS", Map.of("name", baseName)).get("id").asString();
        String path = "/api/catalog/base-products/" + baseId + "/fields";
        assertThat(api.post(path, api.toJson(field("Trade Ref", "TEXT", null))).ok()).isTrue();
        assertThat(api.post(path, api.toJson(field("Value Date", "DATE", "DATE|dd.MM.yyyy"))).ok()).isTrue();
        assertThat(api.post(path, api.toJson(field("Booked At", "TIMESTAMP", null))).ok()).isTrue();
        String productId = api.post("/api/catalog/base-products/" + baseId + "/products",
                api.toJson(Map.of("name", "VF " + baseName))).json().get("id").asString();

        String csv = """
                Trade Ref,Value Date,Booked At
                VF-%s,09.11.2026,1794256440
                """.formatted(suffix());
        var upload = api.upload("/api/uploads", "vertical_" + suffix() + ".csv",
                csv.getBytes(StandardCharsets.UTF_8));
        var imported = api.post("/api/imports", api.toJson(Map.of(
                "uploadId", upload.json().get("uploadId").asString(),
                "force", false,
                "sheets", List.of(Map.of("sheetIndex", 0, "productId", productId)))));
        assertThat(imported.ok()).as(imported.body()).isTrue();
        assertThat(imported.json().get("issues").toString()).as(imported.body()).isEqualTo("[]");

        String batchId = imported.json().get("batches").get(0).get("batchId").asString();
        String caseId = api.get("/api/batches/" + batchId + "/cases?page=1&size=10").json()
                .get("items").get(0).get("id").asString();
        JsonNode vertical = api.get("/api/cases/" + caseId + "/vertical").json();
        Map<String, JsonNode> rows = new LinkedHashMap<>();
        vertical.get("sections").get(0).get("rows").forEach(row -> rows.put(row.get("fieldKey").asString(), row));

        // the cell keeps what the user typed, the copy is the ISO text a date: filter compares against
        assertThat(rows.get("valueDate").get("value").asString()).isEqualTo("09.11.2026");
        assertThat(rows.get("valueDate").get("normalized").asString()).isEqualTo("2026-11-09");
        // a timestamp is filtered by its epoch text, but the copy still allows date / datetime tags
        assertThat(rows.get("bookedAt").get("value").asString()).isEqualTo("1794256440");
        assertThat(rows.get("bookedAt").get("normalized").asString()).isEqualTo("2026-11-09T20:34:00");
        // text keeps no copy at all, so the filter falls back to the original text alone
        assertThat(rows.get("tradeRef").path("normalized").isNull()
                || rows.get("tradeRef").path("normalized").isMissingNode()).isTrue();
    }

    @Test
    void theCatalogueGroupsTheFormatsByValueType() {
        JsonNode groups = api.get("/api/meta/field-formats").json();
        assertThat(groups).isNotEmpty();
        for (JsonNode group : groups) {
            assertThat(group.get("type").asString()).isNotEmpty();
            assertThat(group.get("label").asString()).isNotEmpty();
            assertThat(group.get("defaultSpec").asString()).isNotEmpty();
            assertThat(group.get("formats")).isNotEmpty();
        }
        JsonNode date = null;
        for (JsonNode group : groups) {
            if (valueType("DATE").equals(group.get("type").asString())) {
                date = group;
            }
            // text and enumerated values keep their raw text, so they offer no format
            assertThat(group.get("type").asString()).isNotEqualTo(valueType("TEXT"));
        }
        assertThat(date).isNotNull();
        assertThat(date.get("defaultSpec").asString()).isEqualTo("DATE|yyyy-MM-dd");
        boolean isoOffered = false;
        for (JsonNode format : date.get("formats")) {
            if ("DATE|yyyy-MM-dd".equals(format.get("spec").asString())) {
                isoOffered = true;
                assertThat(format.get("label").asString()).isEqualTo("yyyy-MM-dd");
                // the note is the remark of the dictionary entry and is shown after the label
                assertThat(format.get("note").asString()).isEqualTo("ISO 日期");
            }
        }
        assertThat(isoOffered).isTrue();
    }
}
