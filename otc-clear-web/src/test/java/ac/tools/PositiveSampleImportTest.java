package ac.tools;

import static org.assertj.core.api.Assertions.assertThat;

import ac.core.service.meta.RequiredMeta;
import ac.domain.product.FieldType;
import ac.web.AbstractIntegrationTest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.IntPredicate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;

/**
 * Imports the samples through the real pipeline.
 *
 * <p>The values are all parseable, so with one field per column (value type taken from the column
 * format) and the empty cells announced as optional the preview reports no issue at all and the
 * import succeeds with every row written — which is what makes the files useful as a manual fixture.
 */
class PositiveSampleImportTest extends AbstractIntegrationTest {

    @TempDir
    Path directory;

    @Test
    void theCsvImportsWithoutAnIssue() throws IOException {
        PositiveSampleGenerator.generate(directory);
        String productId = productOf(PositiveSampleGenerator.csvColumns(), index -> true);
        byte[] content = Files.readAllBytes(directory.resolve(PositiveSampleGenerator.CSV_FILE));

        var upload = api.upload("/api/uploads", "positive_medium.csv", content);
        assertThat(upload.ok()).as(upload.body()).isTrue();
        String uploadId = upload.json().get("uploadId").asString();

        JsonNode preview = api.post("/api/uploads/" + uploadId + "/preview", api.toJson(Map.of(
                "sheetIndex", 0, "productId", productId))).json().get("preview");
        assertThat(preview.get("issues").toString()).as("preview issues").isEqualTo("[]");
        assertThat(preview.get("valid").asBoolean()).isTrue();
        assertThat(preview.get("stats").get("dataRows").asInt())
                .isEqualTo(PositiveSampleGenerator.CSV_ROWS);

        var imported = api.post("/api/imports", api.toJson(Map.of("uploadId", uploadId, "force", false,
                "sheets", List.of(Map.of("sheetIndex", 0, "productId", productId)))));
        assertThat(imported.ok()).as(imported.body()).isTrue();
        assertThat(imported.json().get("status").asString()).isEqualTo("SUCCEEDED");
        assertThat(imported.json().get("issues").toString()).as("import issues").isEqualTo("[]");
        assertThat(imported.json().get("totalRows").asInt())
                .isEqualTo(PositiveSampleGenerator.CSV_ROWS);
    }

    @Test
    void everyWorkbookSheetImportsWithoutAnIssue() throws IOException {
        PositiveSampleGenerator.generate(directory);
        byte[] content = Files.readAllBytes(directory.resolve(PositiveSampleGenerator.WORKBOOK_FILE));
        var upload = api.upload("/api/uploads", "all_positive.xlsx", content);
        assertThat(upload.ok()).as(upload.body()).isTrue();
        String uploadId = upload.json().get("uploadId").asString();

        String[][] sheets = {
                {PositiveSampleGenerator.SMALL_SHEET, String.valueOf(PositiveSampleGenerator.SMALL_ROWS)},
                {PositiveSampleGenerator.MEDIUM_SHEET, String.valueOf(PositiveSampleGenerator.MEDIUM_ROWS)},
                {PositiveSampleGenerator.LARGE_SHEET, String.valueOf(PositiveSampleGenerator.LARGE_ROWS)}};
        for (int index = 0; index < sheets.length; index++) {
            String sheetName = sheets[index][0];
            int rows = Integer.parseInt(sheets[index][1]);
            String productId = productOf(PositiveSampleGenerator.sheetColumns(sheetName),
                    column -> !PositiveSampleGenerator.columnHasGaps(sheetName, column));

            JsonNode preview = api.post("/api/uploads/" + uploadId + "/preview", api.toJson(Map.of(
                    "sheetIndex", index, "productId", productId))).json().get("preview");
            assertThat(preview.get("issues").toString()).as(sheetName + " preview issues").isEqualTo("[]");
            assertThat(preview.get("valid").asBoolean()).as(sheetName).isTrue();
            assertThat(preview.get("stats").get("dataRows").asInt()).as(sheetName).isEqualTo(rows);

            var imported = api.post("/api/imports", api.toJson(Map.of("uploadId", uploadId, "force", false,
                    "sheets", List.of(Map.of("sheetIndex", index, "productId", productId)))));
            assertThat(imported.ok()).as(imported.body()).isTrue();
            assertThat(imported.json().get("status").asString()).as(sheetName).isEqualTo("SUCCEEDED");
            assertThat(imported.json().get("totalRows").asInt()).as(sheetName).isEqualTo(rows);

            // export recalculates every formula of the baseline: the sample must come out clean
            String batchId = imported.json().get("batches").get(0).get("batchId").asString();
            JsonNode precheck = api.post("/api/exports/precheck", api.toJson(Map.of("batchId", batchId)))
                    .json();
            assertThat(precheck.get("issues").toString()).as(sheetName + " export precheck issues")
                    .doesNotContain("FORMULA_RECALC_FAILED", "FORMULA_RECALC_SKIPPED");
            assertThat(precheck.get("valid").asBoolean()).as(sheetName + " export precheck").isTrue();
        }
    }

    @Test
    void theEmptyCellsAreReportedWhenEveryFieldIsRequired() throws IOException {
        PositiveSampleGenerator.generate(directory);
        byte[] content = Files.readAllBytes(directory.resolve(PositiveSampleGenerator.WORKBOOK_FILE));
        var upload = api.upload("/api/uploads", "all_positive.xlsx", content);
        assertThat(upload.ok()).as(upload.body()).isTrue();
        String uploadId = upload.json().get("uploadId").asString();

        String sheetName = PositiveSampleGenerator.MEDIUM_SHEET;
        // the same product as above, but now every column is a required field
        String productId = productOf(PositiveSampleGenerator.sheetColumns(sheetName), index -> true);
        JsonNode preview = api.post("/api/uploads/" + uploadId + "/preview", api.toJson(Map.of(
                "sheetIndex", 1, "productId", productId))).json().get("preview");

        assertThat(preview.get("sampleRows").toString()).as("sample row issues")
                .contains("MISSING_REQUIRED_FIELD");
        assertThat(preview.get("stats").get("sampleInvalidRows").asInt()).as("invalid sample rows")
                .isPositive();
    }

    /**
     * Creates a base product whose fields are exactly the sample columns, then a product inheriting
     * all of them. A column that carries empty cells becomes an optional field, so the sample imports
     * without a single issue.
     *
     * @param required whether the column at the given index is a required field
     * @return id of the created product
     */
    private String productOf(List<PositiveSampleGenerator.Column> columns, IntPredicate required) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        var created = api.post("/api/catalog/groups/" + groupId("MW") + "/base-products",
                api.toJson(Map.of("name", "Positive Sample " + suffix, "fieldMode", "INHERIT")));
        assertThat(created.ok()).as(created.body()).isTrue();
        String baseId = created.json().get("id").asString();

        List<Map<String, Object>> fields = new ArrayList<>(columns.size());
        for (int index = 0; index < columns.size(); index++) {
            PositiveSampleGenerator.Column column = columns.get(index);
            Map<String, Object> field = new LinkedHashMap<>();
            field.put("header", column.header());
            field.put("required", required.test(index));
            field.put("valueTypeId", valueTypeOf(column.type()));
            field.put("format", column.formatSpec());
            fields.add(field);
        }
        var createdFields = api.post("/api/catalog/base-products/" + baseId + "/fields/from-columns",
                api.toJson(Map.of("fields", fields)));
        assertThat(createdFields.ok()).as(createdFields.body()).isTrue();
        assertThat(createdFields.json().get("created").size()).isEqualTo(columns.size());

        var product = api.post("/api/catalog/base-products/" + baseId + "/products",
                api.toJson(Map.of("name", "Positive Product " + suffix, "excludedFieldKeys", List.of())));
        assertThat(product.ok()).as(product.body()).isTrue();
        return product.json().get("id").asString();
    }

    private static String valueTypeOf(FieldType type) {
        return switch (type) {
            case TEXT -> RequiredMeta.TEXT_ID;
            case INTEGER -> RequiredMeta.INTEGER_ID;
            case DECIMAL -> RequiredMeta.DECIMAL_ID;
            case DATE -> RequiredMeta.DATE_ID;
            case TIME -> RequiredMeta.TIME_ID;
            case DATETIME -> RequiredMeta.DATETIME_ID;
            case TIMESTAMP -> RequiredMeta.TIMESTAMP_ID;
            case BOOLEAN -> RequiredMeta.BOOLEAN_ID;
            case ENUM -> throw new IllegalArgumentException("The samples carry no enum column");
        };
    }

    /** Guards the sample bytes are read as UTF-8 like the importer does. */
    @Test
    void theCsvHeaderIsUtf8() throws IOException {
        PositiveSampleGenerator.generate(directory);
        String header = new String(Files.readAllBytes(directory.resolve(PositiveSampleGenerator.CSV_FILE)),
                StandardCharsets.UTF_8).lines().findFirst().orElse("");
        assertThat(header).contains(PositiveSampleGenerator.TRADE_ID, PositiveSampleGenerator.QUANTITY);
    }
}
