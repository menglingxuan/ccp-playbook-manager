package ac.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * The quick field dialog turns the columns of a CSV or Excel file into field definitions.
 *
 * <p>The analysis reads a window of the sheet (sheet, header row, column range, data rows), suggests a
 * required flag per column from the blank cells it finds and pages through the data rows lazily.
 * Creating the fields posts the reviewed column list, which carries the required flag and the value type
 * of every column, so the dialog can override both.
 */
class QuickFieldImportTest extends AbstractIntegrationTest {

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
                if (name.startsWith("Quick file ") || name.startsWith("Quick standalone ")
                        || name.startsWith("Quick inherit ")) {
                    api.delete("/api/catalog/base-products/" + base.get("id").asString());
                }
            }
        }
    }

    private String newBaseProduct() {
        return createBaseProduct("CFETS", Map.of("name", "Quick file " + suffix())).get("id").asString();
    }

    private static Map<String, String> options(String... pairs) {
        Map<String, String> options = new LinkedHashMap<>();
        for (int index = 0; index < pairs.length; index += 2) {
            options.put(pairs[index], pairs[index + 1]);
        }
        return options;
    }

    private static byte[] csv(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    /** Builds a workbook whose sheets are plain cell texts, first row included, in insertion order. */
    private static byte[] workbook(Map<String, List<List<String>>> sheets) throws Exception {
        try (XSSFWorkbook book = new XSSFWorkbook();
                ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            sheets.forEach((name, rows) -> {
                Sheet sheet = book.createSheet(name);
                for (int rowIndex = 0; rowIndex < rows.size(); rowIndex++) {
                    Row row = sheet.createRow(rowIndex);
                    List<String> values = rows.get(rowIndex);
                    for (int column = 0; column < values.size(); column++) {
                        if (!values.get(column).isEmpty()) {
                            row.createCell(column).setCellValue(values.get(column));
                        }
                    }
                }
            });
            book.write(out);
            return out.toByteArray();
        }
    }

    private JsonNode fields(String baseId) {
        return api.get("/api/catalog/base-products/" + baseId).json().get("fields");
    }

    private static Map<String, Boolean> requiredByHeader(JsonNode fields) {
        Map<String, Boolean> required = new LinkedHashMap<>();
        for (JsonNode field : fields) {
            required.put(field.get("header").asString(), field.get("required").asBoolean());
        }
        return required;
    }

    private static Map<String, Boolean> requiredByColumn(JsonNode analysis) {
        Map<String, Boolean> required = new LinkedHashMap<>();
        for (JsonNode column : analysis.get("columns")) {
            required.put(column.get("header").asString(), column.get("required").asBoolean());
        }
        return required;
    }

    /** Column list as the dialog posts it, taking the required flag from the analysis. */
    private static List<Map<String, Object>> columnsFrom(JsonNode analysis) {
        List<Map<String, Object>> fields = new ArrayList<>();
        for (JsonNode column : analysis.get("columns")) {
            Map<String, Object> field = new LinkedHashMap<>();
            field.put("header", column.get("header").asString());
            field.put("required", column.get("required").asBoolean());
            fields.add(field);
        }
        return fields;
    }

    @Test
    void theReviewedColumnsBecomeFieldsWithTheChosenRequiredFlag() {
        String baseId = newBaseProduct();
        String path = "/api/catalog/base-products/" + baseId;
        byte[] file = csv("Trade Ref,Trade Date,Notional\nR-1,2026-01-02,1000000\nR-2,,2000000\n");

        var analysis = api.upload(path + "/fields/inspect", "columns.csv", file);
        assertThat(analysis.ok()).as(analysis.body()).isTrue();
        assertThat(analysis.json().get("columns")).hasSize(3);
        // the suggested flag follows the blank cells of the scan
        assertThat(requiredByColumn(analysis.json())).containsEntry("Trade Ref", true)
                .containsEntry("Trade Date", false)
                .containsEntry("Notional", true);
        // text is the default type of every column
        String textTypeId = null;
        for (JsonNode type : analysis.json().get("valueTypes")) {
            if ("TEXT".equals(type.get("label").asString())) {
                textTypeId = type.get("id").asString();
            }
        }
        assertThat(textTypeId).isEqualTo(valueType("TEXT"));
        assertThat(analysis.json().get("defaultValueTypeId").asString()).isEqualTo(textTypeId);

        // the dialog may flip the flag of a column before creating it
        List<Map<String, Object>> reviewed = columnsFrom(analysis.json());
        reviewed.get(0).put("required", false);
        var created = api.post(path + "/fields/from-columns", api.toJson(Map.of("fields", reviewed)));
        assertThat(created.ok()).as(created.body()).isTrue();
        assertThat(created.json().get("created")).hasSize(3);
        assertThat(requiredByHeader(fields(baseId)))
                .containsEntry("Trade Ref", false)
                .containsEntry("Trade Date", false)
                .containsEntry("Notional", true);

        // the same list again only finds existing columns and creates nothing
        var again = api.post(path + "/fields/from-columns", api.toJson(Map.of("fields", reviewed)));
        assertThat(again.ok()).as(again.body()).isTrue();
        assertThat(again.json().get("created")).isEmpty();
    }

    @Test
    void theValueTypeChosenForAColumnIsAppliedToTheField() {
        String baseId = newBaseProduct();
        String path = "/api/catalog/base-products/" + baseId;
        byte[] file = csv("Trade Date,Comment\n2026-01-02,first\n");
        var analysis = api.upload(path + "/fields/inspect", "columns.csv", file);
        assertThat(analysis.ok()).as(analysis.body()).isTrue();
        assertThat(analysis.json().get("valueTypes")).isNotEmpty();

        List<Map<String, Object>> reviewed = columnsFrom(analysis.json());
        reviewed.get(0).put("valueTypeId", valueType("DATE"));
        reviewed.get(1).put("valueTypeId", analysis.json().get("defaultValueTypeId").asString());
        assertThat(api.post(path + "/fields/from-columns", api.toJson(Map.of("fields", reviewed))).ok())
                .isTrue();

        JsonNode fields = fields(baseId);
        assertThat(fields.get(0).get("valueTypeId").asString()).isEqualTo(valueType("DATE"));
        assertThat(fields.get(1).get("valueTypeId").asString()).isEqualTo(valueType("TEXT"));

        // a value type nothing defines is refused instead of being stored as text
        String otherBaseId = newBaseProduct();
        Map<String, Object> bad = new LinkedHashMap<>();
        bad.put("header", "Nope");
        bad.put("required", true);
        bad.put("valueTypeId", UUID.randomUUID().toString());
        assertThat(api.post("/api/catalog/base-products/" + otherBaseId + "/fields/from-columns",
                api.toJson(Map.of("fields", List.of(bad)))).status()).isEqualTo(400);
        assertThat(fields(otherBaseId)).isEmpty();
    }

    @Test
    void theWindowDecidesHeaderRowColumnRangeAndBlankRows() {
        String baseId = newBaseProduct();
        String path = "/api/catalog/base-products/" + baseId;
        // a title above the header, an index column outside the range and a fully blank row
        byte[] file = csv("Report\nRates\nNo,trade ref,trade date,Notional\n1,R-1,2026-01-02,1000000\n,\n"
                + "2,R-2,2026-01-03,\n");

        var analysis = api.upload(path + "/fields/inspect", "columns.csv", file,
                options("headerRow", "3", "startColumn", "2", "endColumn", "4", "headerCase", "UPPER"));
        assertThat(analysis.ok()).as(analysis.body()).isTrue();
        JsonNode body = analysis.json();
        assertThat(body.get("headerRow").asInt()).isEqualTo(3);
        assertThat(body.get("dataStartRow").asInt()).isEqualTo(4);
        assertThat(body.get("totalRows").asInt()).isEqualTo(2);
        assertThat(body.get("columns")).hasSize(3);
        assertThat(body.get("columns").get(0).get("header").asString()).isEqualTo("TRADE REF");
        assertThat(body.get("columns").get(0).get("number").asInt()).isEqualTo(2);
        assertThat(requiredByColumn(body)).containsEntry("NOTIONAL", false)
                .containsEntry("TRADE REF", true);

        // stopping before the row with the empty cell keeps every column required
        var bounded = api.upload(path + "/fields/inspect", "columns.csv", file,
                options("headerRow", "3", "startColumn", "2", "endColumn", "4",
                        "dataStartRow", "4", "dataEndRow", "4"));
        assertThat(bounded.json().get("totalRows").asInt()).isEqualTo(1);
        assertThat(requiredByColumn(bounded.json())).containsEntry("Notional", true);

        var created = api.post(path + "/fields/from-columns",
                api.toJson(Map.of("fields", columnsFrom(bounded.json()))));
        assertThat(created.ok()).as(created.body()).isTrue();
        assertThat(fields(baseId)).hasSize(3);
        assertThat(fields(baseId).get(0).get("header").asString()).isEqualTo("trade ref");
    }

    @Test
    void theChosenSheetOfAWorkbookIsRead() throws Exception {
        String baseId = newBaseProduct();
        String path = "/api/catalog/base-products/" + baseId;
        Map<String, List<List<String>>> sheets = new LinkedHashMap<>();
        sheets.put("First", List.of(List.of("Skip Me", "Also Skip"), List.of("a", "b")));
        sheets.put("Second", List.of(List.of("Trade Ref", "Notional"), List.of("R-1", "1000000"),
                List.of("R-2", "")));
        byte[] file = workbook(sheets);

        var analysis = api.upload(path + "/fields/inspect", "sheets.xlsx", file,
                options("sheetIndex", "1"));
        assertThat(analysis.ok()).as(analysis.body()).isTrue();
        assertThat(analysis.json().get("sheetNames").get(1).asString()).isEqualTo("Second");
        assertThat(analysis.json().get("sheetName").asString()).isEqualTo("Second");
        assertThat(analysis.json().get("columns").get(0).get("header").asString())
                .isEqualTo("Trade Ref");
        assertThat(requiredByColumn(analysis.json())).containsEntry("Notional", false);

        assertThat(api.post(path + "/fields/from-columns",
                api.toJson(Map.of("fields", columnsFrom(analysis.json())))).ok()).isTrue();
        assertThat(requiredByHeader(fields(baseId))).containsEntry("Trade Ref", true)
                .containsEntry("Notional", false);

        // a sheet that is not in the workbook is refused
        assertThat(api.upload(path + "/fields/inspect", "sheets.xlsx", file,
                options("sheetIndex", "4")).status()).isEqualTo(400);
    }

    @Test
    void theTrimOptionDecidesWhetherCellValuesKeepTheirSpaces() {
        String baseId = newBaseProduct();
        String path = "/api/catalog/base-products/" + baseId;
        byte[] file = csv("  Trade Ref  ,Comment\n  R-1  ,  padded  \n");

        var trimmed = api.upload(path + "/fields/inspect", "trim.csv", file);
        assertThat(trimmed.ok()).as(trimmed.body()).isTrue();
        // the header names the field, so it is trimmed whether or not the option is on
        assertThat(trimmed.json().get("columns").get(0).get("header").asString()).isEqualTo("Trade Ref");
        assertThat(trimmed.json().get("rows").get(0).get(0).asString()).isEqualTo("R-1");
        assertThat(trimmed.json().get("rows").get(0).get(1).asString()).isEqualTo("padded");

        var raw = api.upload(path + "/fields/inspect", "trim.csv", file, options("trim", "false"));
        assertThat(raw.ok()).as(raw.body()).isTrue();
        assertThat(raw.json().get("columns").get(0).get("header").asString()).isEqualTo("Trade Ref");
        assertThat(raw.json().get("rows").get(0).get(0).asString()).isEqualTo("  R-1  ");
        assertThat(raw.json().get("rows").get(0).get(1).asString()).isEqualTo("  padded  ");
    }

    @Test
    void theBoundsEndpointReportsTheLastRowAndColumn() throws Exception {
        String baseId = newBaseProduct();
        String path = "/api/catalog/base-products/" + baseId;

        // blank lines at the end do not extend the last row of a delimited file
        byte[] text = csv("Trade Ref,Notional,Comment\nR-1,1000,a\nR-2,2000,b\n\n\n");
        var csvBounds = api.upload(path + "/fields/bounds", "bounds.csv", text);
        assertThat(csvBounds.ok()).as(csvBounds.body()).isTrue();
        assertThat(csvBounds.json().get("lastRow").asInt()).isEqualTo(3);
        assertThat(csvBounds.json().get("lastColumn").asInt()).isEqualTo(3);

        Map<String, List<List<String>>> sheets = new LinkedHashMap<>();
        sheets.put("First", List.of(List.of("A", "B"), List.of("1", "2")));
        sheets.put("Second", List.of(List.of("Trade Ref", "Notional", "Comment"),
                List.of("R-1", "1000", "a"), List.of("R-2", "2000", "b")));
        var xlsxBounds = api.upload(path + "/fields/bounds", "bounds.xlsx", workbook(sheets),
                options("sheetIndex", "1"));
        assertThat(xlsxBounds.ok()).as(xlsxBounds.body()).isTrue();
        assertThat(xlsxBounds.json().get("sheetName").asString()).isEqualTo("Second");
        assertThat(xlsxBounds.json().get("lastRow").asInt()).isEqualTo(3);
        assertThat(xlsxBounds.json().get("lastColumn").asInt()).isEqualTo(3);

        // the bounds follow the selected sheet, not the workbook
        var firstSheet = api.upload(path + "/fields/bounds", "bounds.xlsx", workbook(sheets),
                options("sheetIndex", "0"));
        assertThat(firstSheet.json().get("sheetName").asString()).isEqualTo("First");
        assertThat(firstSheet.json().get("lastRow").asInt()).isEqualTo(2);
        assertThat(firstSheet.json().get("lastColumn").asInt()).isEqualTo(2);
    }

    @Test
    void theDataPreviewPagesThroughTheWindowLazily() {
        String baseId = newBaseProduct();
        String path = "/api/catalog/base-products/" + baseId;
        StringBuilder text = new StringBuilder("Trade Ref,Notional\n");
        for (int row = 1; row <= 45; row++) {
            text.append("R-").append(row).append(',').append(row * 1000).append('\n');
            if (row % 15 == 0) {
                // a blank row after every 15 records, the window skips it
                text.append(",\n");
            }
        }
        byte[] file = csv(text.toString());

        var first = api.upload(path + "/fields/inspect", "rows.csv", file, options("limit", "20"));
        assertThat(first.ok()).as(first.body()).isTrue();
        JsonNode analysis = first.json();
        assertThat(analysis.get("totalRows").asInt()).isEqualTo(45);
        assertThat(analysis.get("rows")).hasSize(20);
        assertThat(analysis.get("rows").get(0).get(0).asString()).isEqualTo("R-1");
        assertThat(analysis.get("hasMore").asBoolean()).isTrue();

        var second = api.upload(path + "/fields/rows", "rows.csv", file,
                options("limit", "20", "offset", "20"));
        assertThat(second.ok()).as(second.body()).isTrue();
        assertThat(second.json().get("rows")).hasSize(20);
        assertThat(second.json().get("rows").get(0).get(0).asString()).isEqualTo("R-21");
        assertThat(second.json().get("hasMore").asBoolean()).isTrue();

        var last = api.upload(path + "/fields/rows", "rows.csv", file,
                options("limit", "20", "offset", "40"));
        assertThat(last.json().get("rows")).hasSize(5);
        assertThat(last.json().get("rows").get(4).get(0).asString()).isEqualTo("R-45");
        assertThat(last.json().get("hasMore").asBoolean()).isFalse();

        // the page size is capped so one request cannot pull the whole window
        assertThat(api.upload(path + "/fields/rows", "rows.csv", file,
                options("limit", "5000")).json().get("limit").asInt()).isEqualTo(200);
    }

    @Test
    void theWindowRejectsRangesThatCannotBeReadAndUnknownFileTypes() {
        String baseId = newBaseProduct();
        String path = "/api/catalog/base-products/" + baseId;
        byte[] file = csv("Trade Ref,Notional\nR-1,1000000\n");

        assertThat(api.upload(path + "/fields/inspect", "notes.txt", file,
                options("headerRow", "1")).status()).isEqualTo(415);
        assertThat(api.upload(path + "/fields/inspect", "columns.csv", file,
                options("headerRow", "2", "dataStartRow", "2")).status()).isEqualTo(400);
        assertThat(api.upload(path + "/fields/inspect", "columns.csv", file,
                options("startColumn", "3", "endColumn", "1")).status()).isEqualTo(400);

        // a start column past the last one is reported like an empty window, not as a bad request
        var pastColumn = api.upload(path + "/fields/inspect", "columns.csv", file,
                options("startColumn", "9"));
        assertThat(pastColumn.ok()).as(pastColumn.body()).isTrue();
        assertThat(pastColumn.json().get("issue").asString()).contains("no column names");

        // creating without any reviewed column is refused
        assertThat(api.post(path + "/fields/from-columns", api.toJson(Map.of("fields", List.of())))
                .status()).isEqualTo(400);
        assertThat(fields(baseId)).isEmpty();
    }

    @Test
    void aWindowWithoutColumnNamesReportsTheReasonInsteadOfFailing() {
        String baseId = newBaseProduct();
        String path = "/api/catalog/base-products/" + baseId;
        byte[] file = csv("Trade Ref,Notional\nR-1,1000000\n");

        var beyond = api.upload(path + "/fields/inspect", "columns.csv", file,
                options("headerRow", "9"));
        assertThat(beyond.ok()).as(beyond.body()).isTrue();
        assertThat(beyond.json().get("columns")).isEmpty();
        assertThat(beyond.json().get("issue").asString()).contains("Row 9");

        byte[] gap = csv("Trade Ref,,Notional\nR-1,1000000,x\n");
        var onlyBlank = api.upload(path + "/fields/inspect", "gap.csv", gap,
                options("startColumn", "2", "endColumn", "2"));
        assertThat(onlyBlank.ok()).as(onlyBlank.body()).isTrue();
        assertThat(onlyBlank.json().get("columns")).isEmpty();
        assertThat(onlyBlank.json().get("issue").asString()).contains("column range");
        // the ignored blank column is still part of the data preview
        assertThat(onlyBlank.json().get("previewColumns")).hasSize(1);
        assertThat(onlyBlank.json().get("previewColumns").get(0).get("blankState").asString())
                .isEqualTo("IGNORED");
        assertThat(fields(baseId)).isEmpty();

        // recognised instead of ignored, the very same window becomes a $col2 field
        var recognized = api.upload(path + "/fields/inspect", "gap.csv", gap,
                options("startColumn", "2", "endColumn", "2", "ignoreBlankColumns", "false"));
        assertThat(recognized.ok()).as(recognized.body()).isTrue();
        assertThat(recognized.json().get("issue").isNull()).isTrue();
        assertThat(recognized.json().get("columns")).hasSize(1);
        assertThat(recognized.json().get("columns").get(0).get("header").asString())
                .isEqualTo("$col2");
        assertThat(recognized.json().get("columns").get(0).get("blankState").asString())
                .isEqualTo("RECOGNIZED");
    }

    @Test
    void theIgnoreOptionDecidesWhetherABlankColumnOfCsvBecomesAField() {
        String baseId = newBaseProduct();
        String path = "/api/catalog/base-products/" + baseId;
        // a delimited file accepts a blank column name anywhere, leading and trailing included
        byte[] file = csv(",Trade Ref,\nlead,R-1,tail\n");

        var ignored = api.upload(path + "/fields/inspect", "blank.csv", file);
        assertThat(ignored.ok()).as(ignored.body()).isTrue();
        JsonNode ignoredBody = ignored.json();
        assertThat(ignoredBody.get("columns")).hasSize(1);
        assertThat(ignoredBody.get("columns").get(0).get("header").asString()).isEqualTo("Trade Ref");
        assertThat(ignoredBody.get("previewColumns")).hasSize(3);
        assertThat(ignoredBody.get("previewColumns").get(0).get("blankState").asString())
                .isEqualTo("IGNORED");
        assertThat(ignoredBody.get("previewColumns").get(1).get("blankState").asString())
                .isEqualTo("NONE");
        assertThat(ignoredBody.get("previewColumns").get(2).get("blankState").asString())
                .isEqualTo("IGNORED");
        // the data preview keeps every column of the window, blank ones included
        assertThat(ignoredBody.get("rows").get(0)).hasSize(3);
        assertThat(ignoredBody.get("rows").get(0).get(0).asString()).isEqualTo("lead");
        assertThat(ignoredBody.get("rows").get(0).get(1).asString()).isEqualTo("R-1");
        assertThat(ignoredBody.get("rows").get(0).get(2).asString()).isEqualTo("tail");

        var recognized = api.upload(path + "/fields/inspect", "blank.csv", file,
                options("ignoreBlankColumns", "false"));
        assertThat(recognized.ok()).as(recognized.body()).isTrue();
        JsonNode recognizedBody = recognized.json();
        assertThat(recognizedBody.get("columns")).hasSize(3);
        assertThat(recognizedBody.get("columns").get(0).get("header").asString()).isEqualTo("$col1");
        assertThat(recognizedBody.get("columns").get(1).get("header").asString())
                .isEqualTo("Trade Ref");
        assertThat(recognizedBody.get("columns").get(2).get("header").asString()).isEqualTo("$col3");
        assertThat(recognizedBody.get("columns").get(0).get("blankState").asString())
                .isEqualTo("RECOGNIZED");
        assertThat(recognizedBody.get("columns").get(1).get("blankState").asString())
                .isEqualTo("NONE");
        // every data row stays aligned with the whole window
        assertThat(recognizedBody.get("rows").get(0)).hasSize(3);
        assertThat(recognizedBody.get("rows").get(0).get(0).asString()).isEqualTo("lead");

        var created = api.post(path + "/fields/from-columns",
                api.toJson(Map.of("fields", columnsFrom(recognizedBody))));
        assertThat(created.ok()).as(created.body()).isTrue();
        assertThat(fields(baseId)).hasSize(3);
        assertThat(fields(baseId).get(0).get("header").asString()).isEqualTo("$col1");
        assertThat(fields(baseId).get(2).get("header").asString()).isEqualTo("$col3");
    }

    @Test
    void aWorkbookOnlyRecognisesBlankColumnsInTheMiddleOfTheRange() throws Exception {
        String baseId = newBaseProduct();
        String path = "/api/catalog/base-products/" + baseId;
        Map<String, List<List<String>>> sheets = new LinkedHashMap<>();
        // the first column has no header name, the middle one neither
        sheets.put("S", List.of(List.of("", "Trade Ref", "", "Notional"),
                List.of("lead", "R-1", "gap", "1000000")));
        byte[] file = workbook(sheets);

        var recognized = api.upload(path + "/fields/inspect", "blank.xlsx", file,
                options("ignoreBlankColumns", "false"));
        assertThat(recognized.ok()).as(recognized.body()).isTrue();
        JsonNode body = recognized.json();
        assertThat(body.get("previewColumns")).hasSize(4);
        // the leading column of a workbook has to carry a name, the middle one may stay nameless
        assertThat(body.get("previewColumns").get(0).get("blankState").asString())
                .isEqualTo("IGNORED");
        assertThat(body.get("previewColumns").get(2).get("blankState").asString())
                .isEqualTo("RECOGNIZED");
        assertThat(body.get("columns")).hasSize(3);
        assertThat(body.get("columns").get(0).get("header").asString()).isEqualTo("Trade Ref");
        assertThat(body.get("columns").get(1).get("header").asString()).isEqualTo("$col3");
        assertThat(body.get("columns").get(1).get("blankState").asString()).isEqualTo("RECOGNIZED");
        assertThat(body.get("columns").get(2).get("header").asString()).isEqualTo("Notional");
        assertThat(body.get("rows").get(0)).hasSize(4);
        assertThat(body.get("rows").get(0).get(2).asString()).isEqualTo("gap");

        // with the option on both nameless columns stay out of the field list
        var ignored = api.upload(path + "/fields/inspect", "blank.xlsx", file);
        assertThat(ignored.ok()).as(ignored.body()).isTrue();
        assertThat(ignored.json().get("columns")).hasSize(2);
        assertThat(ignored.json().get("previewColumns").get(0).get("blankState").asString())
                .isEqualTo("IGNORED");
        assertThat(ignored.json().get("previewColumns").get(2).get("blankState").asString())
                .isEqualTo("IGNORED");
    }

    @Test
    void aWindowWithoutAHeaderRowNumbersEveryColumn() {
        String baseId = newBaseProduct();
        String path = "/api/catalog/base-products/" + baseId;
        // no column names anywhere: the first row is data as well
        byte[] file = csv("R-1,1000000\nR-2,2000000\n");

        var analysis = api.upload(path + "/fields/inspect", "no-header.csv", file,
                options("headerRow", "0"));
        assertThat(analysis.ok()).as(analysis.body()).isTrue();
        JsonNode body = analysis.json();
        assertThat(body.get("headerRow").asInt()).isEqualTo(0);
        // without a header row the first row of the file is data
        assertThat(body.get("dataStartRow").asInt()).isEqualTo(1);
        assertThat(body.get("totalRows").asInt()).isEqualTo(2);
        assertThat(body.get("columns")).hasSize(2);
        assertThat(body.get("columns").get(0).get("header").asString()).isEqualTo("$col1");
        assertThat(body.get("columns").get(1).get("header").asString()).isEqualTo("$col2");
        assertThat(body.get("columns").get(0).get("blankState").asString()).isEqualTo("RECOGNIZED");
        assertThat(body.get("columns").get(1).get("blankState").asString()).isEqualTo("RECOGNIZED");
        assertThat(body.get("columns").get(0).get("sample").asString()).isEqualTo("R-1");
        // the ignore option is about blank names inside a header row, it cannot drop every column
        assertThat(requiredByColumn(body)).containsEntry("$col1", true).containsEntry("$col2", true);
        assertThat(body.get("rows").get(0)).hasSize(2);
        assertThat(body.get("rows").get(0).get(0).asString()).isEqualTo("R-1");

        var created = api.post(path + "/fields/from-columns",
                api.toJson(Map.of("fields", columnsFrom(body))));
        assertThat(created.ok()).as(created.body()).isTrue();
        assertThat(fields(baseId)).hasSize(2);
        assertThat(fields(baseId).get(0).get("header").asString()).isEqualTo("$col1");
        assertThat(fields(baseId).get(1).get("header").asString()).isEqualTo("$col2");

        // a negative header row is still refused, a range past the data has nothing to number
        assertThat(api.upload(path + "/fields/inspect", "no-header.csv", file,
                options("headerRow", "-1")).status()).isEqualTo(400);
        var pastColumn = api.upload(path + "/fields/inspect", "no-header.csv", file,
                options("headerRow", "0", "startColumn", "9"));
        assertThat(pastColumn.ok()).as(pastColumn.body()).isTrue();
        assertThat(pastColumn.json().get("columns")).isEmpty();
        assertThat(pastColumn.json().get("issue").asString()).contains("column range");
    }

    @Test
    void aWorkbookWithoutAHeaderRowEndsAtItsLastFilledColumn() throws Exception {
        String baseId = newBaseProduct();
        String path = "/api/catalog/base-products/" + baseId;
        Map<String, List<List<String>>> sheets = new LinkedHashMap<>();
        // the second row reaches one column further than the first one
        sheets.put("S", List.of(List.of("R-1", "1000000"), List.of("R-2", "2000000", "extra")));
        byte[] file = workbook(sheets);

        var analysis = api.upload(path + "/fields/inspect", "no-header.xlsx", file,
                options("headerRow", "0"));
        assertThat(analysis.ok()).as(analysis.body()).isTrue();
        JsonNode body = analysis.json();
        assertThat(body.get("headerRow").asInt()).isEqualTo(0);
        assertThat(body.get("dataStartRow").asInt()).isEqualTo(1);
        assertThat(body.get("totalRows").asInt()).isEqualTo(2);
        // the range is resolved from the content, not from a header row: three columns hold a value
        assertThat(body.get("previewColumns")).hasSize(3);
        assertThat(body.get("columns")).hasSize(3);
        assertThat(body.get("columns").get(2).get("header").asString()).isEqualTo("$col3");
        assertThat(body.get("columns").get(2).get("blankState").asString()).isEqualTo("RECOGNIZED");
        assertThat(body.get("rows").get(0)).hasSize(3);
        assertThat(body.get("rows").get(0).get(2).asString()).isEmpty();
        assertThat(body.get("rows").get(1).get(2).asString()).isEqualTo("extra");
    }

    @Test
    void aProductOfAStandaloneBaseProductGetsTheSameFileImport() throws Exception {
        String name = "Quick standalone " + suffix();
        String baseId = createBaseProduct("MW", Map.of("name", name, "fieldMode", "STANDALONE"))
                .get("id").asString();
        String productId = api.post("/api/catalog/base-products/" + baseId + "/products",
                api.toJson(Map.of("name", "P " + name))).json().get("id").asString();
        Map<String, List<List<String>>> sheets = new LinkedHashMap<>();
        sheets.put("Only", List.of(List.of("Trade Ref", "Comment"), List.of("R-1", "")));
        byte[] file = workbook(sheets);

        var analysis = api.upload("/api/catalog/products/" + productId + "/fields/inspect",
                "fields.xlsx", file);
        assertThat(analysis.ok()).as(analysis.body()).isTrue();
        assertThat(requiredByColumn(analysis.json())).containsEntry("Comment", false);

        var created = api.post("/api/catalog/products/" + productId + "/fields/from-columns",
                api.toJson(Map.of("fields", columnsFrom(analysis.json()))));
        assertThat(created.ok()).as(created.body()).isTrue();
        JsonNode productFields = api.get("/api/catalog/products/" + productId).json().get("fields");
        assertThat(productFields).hasSize(2);
        assertThat(requiredByHeader(productFields)).containsEntry("Trade Ref", true)
                .containsEntry("Comment", false);

        // an inheriting product still refuses the quick field import
        String inheritBaseId = createBaseProduct("MW", Map.of("name", "Quick inherit " + suffix()))
                .get("id").asString();
        String inheritProductId = api.post("/api/catalog/base-products/" + inheritBaseId + "/products",
                api.toJson(Map.of("name", "IP " + name))).json().get("id").asString();
        assertThat(api.upload("/api/catalog/products/" + inheritProductId + "/fields/inspect",
                "fields.xlsx", file).status()).isEqualTo(400);
    }
}
