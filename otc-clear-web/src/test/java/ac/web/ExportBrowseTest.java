package ac.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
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
 * An export record keeps its rows in a CSV file, so the independent browser page answers the
 * expression language of the batch console by walking the file: the window, the row numbers and the
 * counters all come from that walk.
 */
class ExportBrowseTest extends AbstractIntegrationTest {

    private static final String[] HEADER = {"Trade ID", "Trade Date", "Maturity Date", "Notional",
            "Notional Currency", "Rate", "Direction"};

    /** Export records of the running test, removed so the shared tenant list stays as it was. */
    private final List<String> createdExports = new ArrayList<>();

    @AfterEach
    void removeCreatedExports() {
        for (String exportId : createdExports) {
            api.delete("/api/exports/" + exportId);
        }
        createdExports.clear();
    }

    @Test
    void theBrowserPagesTheFileWithoutLosingTheRowNumbers() {
        String exportId = exportOf(threeRows());

        JsonNode first = browse(exportId, null, 0, 2);
        assertThat(column(first, "Trade ID")).containsExactly("A-1", "A-2");
        assertThat(first.get("total").asLong()).as("data rows of the file").isEqualTo(3);
        assertThat(first.get("matched").asLong()).isEqualTo(3);
        assertThat(rowNumbers(first)).containsExactly(1, 2);
        assertThat(headers(first)).containsExactly(HEADER);

        JsonNode second = browse(exportId, null, 2, 2);
        assertThat(column(second, "Trade ID")).containsExactly("A-3");
        assertThat(rowNumbers(second)).as("row numbers stay those of the file").containsExactly(3);

        JsonNode beyond = browse(exportId, null, 10, 2);
        assertThat(beyond.get("rows")).isEmpty();
        assertThat(beyond.get("total").asLong()).isEqualTo(3);
    }

    @Test
    void theBrowserAnswersTheExpressionLanguageOfTheCaseList() {
        String exportId = exportOf(threeRows());

        // a column named the way the field editor shows it, compared as a number
        JsonNode big = browse(exportId, "[Notional]:decimal:>1500000", 0, 50);
        assertThat(column(big, "Trade ID")).containsExactly("A-3");
        assertThat(big.get("matched").asLong()).isEqualTo(1);
        assertThat(big.get("total").asLong()).as("total is the file, not the matches").isEqualTo(3);
        assertThat(rowNumbers(big)).containsExactly(3);

        // the field key works as well as the header
        assertThat(column(browse(exportId, "f(notional):decimal:>1500000", 0, 50), "Trade ID"))
                .containsExactly("A-3");

        // a bare word searches the product key only, never the values of the row
        assertThat(column(browse(exportId, "A-2", 0, 50), "Trade ID")).containsExactly("A-2");
        assertThat(browse(exportId, "USD", 0, 50).get("matched").asLong())
                .as("a value is not found by a bare word").isZero();

        // a scoped word still reaches the values
        assertThat(column(browse(exportId, "value:eq:USD", 0, 50), "Trade ID"))
                .containsExactly("A-1", "A-2");

        // negation and the shape test of a cell
        assertThat(column(browse(exportId, "!value:eq:USD", 0, 50), "Trade ID")).containsExactly("A-3");
        assertThat(browse(exportId, "[Direction]:empty:", 0, 50).get("matched").asLong()).isZero();
    }

    @Test
    void anUnknownColumnIsRejectedInsteadOfReturningNoRows() {
        String exportId = exportOf(threeRows());
        var response = api.get("/api/exports/" + exportId
                + "/rows?q=" + java.net.URLEncoder.encode("[NoSuchColumn]:contains:A",
                        java.nio.charset.StandardCharsets.UTF_8));
        assertThat(response.status()).as(response.body()).isEqualTo(400);
        assertThat(response.body()).contains("NoSuchColumn");
    }

    /** One record of the history, as the browser page and the list use it. */
    @Test
    void theRecordIsAvailableOnItsOwn() {        String exportId = exportOf(threeRows());
        JsonNode record = api.get("/api/exports/" + exportId).json();
        assertThat(record.get("id").asString()).isEqualTo(exportId);
        assertThat(record.get("rowCount").asInt()).isEqualTo(3);
        assertThat(record.get("options").get("includeHeader").asBoolean()).isTrue();
        assertThat(record.get("downloadUrl").asString()).endsWith("/download");
        assertThat(api.get("/api/exports/does-not-exist").status()).isEqualTo(404);
    }

    /** The file is read with the delimiter and the line ending it was written with. */
    @Test
    void aFileWithAnotherDelimiterBrowsesLikeAnyOther() {
        String exportId = exportOf(threeRows(), Map.of("delimiter", ";", "lineEnding", "\r\n"));
        JsonNode window = browse(exportId, "[Notional Currency]:eq:EUR", 0, 50);
        assertThat(column(window, "Trade ID")).containsExactly("A-3");
        assertThat(headers(window)).containsExactly(HEADER);
        // a value separated by the semicolon must not have swallowed the following columns
        assertThat(column(window, "Direction")).containsExactly("SELL");
    }

    /**
     * The sidebar can order the rows by the product key: a delimited file has no order of its own, so
     * the keys are collected in one walk and only the requested window is read again.
     */
    @Test
    void theRowsCanBeOrderedByTheProductKey() {
        String exportId = exportOf(threeRows());

        JsonNode ascending = browse(exportId, null, 0, 50, "key_asc");
        assertThat(column(ascending, "Trade ID")).containsExactly("A-1", "A-2", "A-3");
        assertThat(rowNumbers(ascending)).as("row numbers stay those of the file").containsExactly(1, 2, 3);

        JsonNode descending = browse(exportId, null, 0, 2, "key_desc");
        assertThat(column(descending, "Trade ID")).containsExactly("A-3", "A-2");
        assertThat(rowNumbers(descending)).containsExactly(3, 2);

        // the second window of the descending order continues where the first one ended
        JsonNode next = browse(exportId, null, 2, 2, "key_desc");
        assertThat(column(next, "Trade ID")).containsExactly("A-1");
        assertThat(next.get("matched").asLong()).isEqualTo(3);

        // an expression and an order combine: only USD rows, biggest key first
        JsonNode filtered = browse(exportId, "[Notional Currency]:eq:USD", 0, 50, "key_desc");
        assertThat(column(filtered, "Trade ID")).containsExactly("A-2", "A-1");
        assertThat(filtered.get("total").asLong()).isEqualTo(3);
    }

    /**
     * The header row can be left out of the file; the preview and the browser then read the first line
     * as data and name the columns the way the console does.
     */
    @Test
    void aHeaderlessExportKeepsItsFirstRowAsData() {
        String exportId = exportOf(threeRows(), Map.of("includeHeader", false));

        JsonNode record = api.get("/api/exports/" + exportId).json();
        assertThat(record.get("options").get("includeHeader").asBoolean()).isFalse();
        assertThat(record.get("rowCount").asInt()).as("the header row is not counted").isEqualTo(3);

        JsonNode preview = api.get("/api/exports/" + exportId + "/preview?limit=10").json();
        assertThat(preview.get("headers").size()).isEqualTo(HEADER.length);
        assertThat(preview.get("headers").get(0).asString()).isEqualTo("$col1");
        assertThat(preview.get("rows").size()).isEqualTo(3);
        assertThat(preview.get("rows").get(0).get(0).asString()).isEqualTo("A-1");

        JsonNode window = browse(exportId, null, 0, 50);
        assertThat(headers(window)).containsExactly(
                "$col1", "$col2", "$col3", "$col4", "$col5", "$col6", "$col7");
        assertThat(column(window, "$col1")).containsExactly("A-1", "A-2", "A-3");
        assertThat(rowNumbers(window)).as("the first data row is row 1").containsExactly(1, 2, 3);
    }

    /**
     * The sidebar narrows the rows to the ones a recalculation touched, so a long file can be read
     * formula by formula without an expression.
     */
    @Test
    void theRowsCanBeNarrowedToTheRecalculatedOnes() {
        String exportId = exportOf(threeRows());

        // no recalculation was written, so neither filter keeps a row
        assertThat(browseOf(exportId, "formula").get("matched").asLong()).isZero();
        assertThat(browseOf(exportId, "error").get("matched").asLong()).isZero();
        assertThat(browseOf(exportId, "all").get("matched").asLong()).isEqualTo(3);
        assertThat(browseOf(exportId, "nonsense").get("matched").asLong())
                .as("an unknown filter is every row").isEqualTo(3);
    }

    /** One window of the row browser with the row filter of the sidebar. */
    private JsonNode browseOf(String exportId, String filter) {
        var response = api.get("/api/exports/" + exportId + "/rows?from=0&size=50&filter=" + filter);
        assertThat(response.ok()).as(response.body()).isTrue();
        return response.json();
    }

    /** Runs an export of the three row workbook with the given options and returns its id. */
    private String exportOf(byte[] workbook) {
        return exportOf(workbook, Map.of());
    }

    private String exportOf(byte[] workbook, Map<String, Object> csvOptions) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String productCode = productWithFields("MW", "IRS", List.of("tradeId", "tradeDate",
                "maturityDate", "notional", "notionalCurrency", "fixedRate", "direction"));
        String uploadId = api.upload("/api/uploads", "browse_" + suffix + ".xlsx", workbook)
                .json().get("uploadId").asString();
        assertThat(api.post("/api/uploads/" + uploadId + "/preview", api.toJson(Map.of(
                "sheetIndex", 0, "productId", productCode))).ok()).isTrue();
        var imported = api.post("/api/imports", api.toJson(Map.of(
                "uploadId", uploadId, "force", false,
                "sheets", List.of(Map.of("sheetIndex", 0, "productId", productCode)))));
        assertThat(imported.ok()).as(imported.body()).isTrue();
        String batchId = imported.json().get("batches").get(0).get("batchId").asString();

        Map<String, Object> options = new LinkedHashMap<>();
        options.put("delimiter", ",");
        options.put("quoteAll", false);
        options.put("includeHeader", true);
        options.put("lineEnding", "\r\n");
        options.put("bom", false);
        options.put("managedColumns", "NONE");
        options.put("formulaAsValue", true);
        options.putAll(csvOptions);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("batchId", batchId);
        payload.put("caseIds", List.of());
        payload.put("options", options);
        payload.put("recalculateFormulas", false);
        var response = api.post("/api/exports", api.toJson(payload));
        assertThat(response.ok()).as(response.body()).isTrue();
        String exportId = response.json().get("exportId").asString();
        createdExports.add(exportId);
        return exportId;
    }

    /** One window of the row browser. */
    private JsonNode browse(String exportId, String query, int from, int size) {
        return browse(exportId, query, from, size, null);
    }

    /** One window of the row browser, optionally ordered by the product key. */
    private JsonNode browse(String exportId, String query, int from, int size, String sort) {
        String path = "/api/exports/" + exportId + "/rows?from=" + from + "&size=" + size
                + (query == null ? "" : "&q=" + java.net.URLEncoder.encode(query,
                        java.nio.charset.StandardCharsets.UTF_8))
                + (sort == null ? "" : "&sort=" + sort);
        var response = api.get(path);
        assertThat(response.ok()).as(response.body()).isTrue();
        return response.json();
    }

    private static List<String> headers(JsonNode window) {
        List<String> headers = new ArrayList<>();
        window.get("headers").forEach(node -> headers.add(node.asString()));
        return headers;
    }

    private static List<Integer> rowNumbers(JsonNode window) {
        List<Integer> numbers = new ArrayList<>();
        window.get("rows").forEach(node -> numbers.add(node.get("rowNo").asInt()));
        return numbers;
    }

    /** One column of the window, taken by its header name. */
    private static List<String> column(JsonNode window, String header) {
        List<String> headers = headers(window);
        int index = headers.indexOf(header);
        assertThat(index).as("column %s in %s", header, headers).isGreaterThanOrEqualTo(0);
        List<String> values = new ArrayList<>();
        window.get("rows").forEach(row -> values.add(row.get("cells").get(index).asString()));
        return values;
    }

    /** Three data rows without formulas, so the CSV holds the stored values as they are. */
    private byte[] threeRows() {
        try (Workbook workbook = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = workbook.createSheet("IRS");
            Row header = sheet.createRow(0);
            for (int index = 0; index < HEADER.length; index++) {
                header.createCell(index).setCellValue(HEADER[index]);
            }
            row(sheet, 1, "A-1", 1000000, "USD", "BUY");
            row(sheet, 2, "A-2", 1200000, "USD", "BUY");
            row(sheet, 3, "A-3", 2000000, "EUR", "SELL");
            workbook.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private void row(Sheet sheet, int index, String tradeId, double notional, String currency,
            String direction) {
        Row row = sheet.createRow(index);
        row.createCell(0).setCellValue(tradeId);
        row.createCell(1).setCellValue("2026-01-0" + index);
        row.createCell(2).setCellValue("2031-01-0" + index);
        row.createCell(3).setCellValue(notional);
        row.createCell(4).setCellValue(currency);
        row.createCell(5).setCellValue("0.01");
        row.createCell(6).setCellValue(direction);
    }
}
