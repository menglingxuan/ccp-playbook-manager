package ac.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.CreationHelper;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * Export recalculates the workbook formulas of the batch: the CSV carries the freshly computed value
 * instead of the cached value the source workbook carried at import time.
 */
class ExportRecalcTest extends AbstractIntegrationTest {

    private static final String[] HEADER = {"Trade ID", "Trade Date", "Maturity Date", "Notional",
            "Notional Currency", "Rate", "Direction"};

    @Test
    void exportRecalculatesFormulasFromTheCurrentCaseValues() throws IOException {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String productCode = productWithFields("MW", "IRS", List.of("tradeId", "tradeDate", "maturityDate",
                "notional", "notionalCurrency", "fixedRate", "direction"));
        byte[] workbook = workbook("RATE-" + suffix);
        String uploadId = api.upload("/api/uploads", "recalc_" + suffix + ".xlsx", workbook)
                .json().get("uploadId").asString();

        assertThat(api.post("/api/uploads/" + uploadId + "/preview", api.toJson(Map.of(
                "sheetIndex", 0, "productId", productCode))).ok()).isTrue();
        var imported = api.post("/api/imports", api.toJson(Map.of(
                "uploadId", uploadId, "force", false,
                "sheets", List.of(Map.of("sheetIndex", 0, "productId", productCode)))));
        assertThat(imported.ok()).as(imported.body()).isTrue();
        String batchId = imported.json().get("batches").get(0).get("batchId").asString();
        String caseId = firstCaseId(batchId);

        // the workbook was written without evaluating, so the imported value is the stale cache
        assertThat(caseValue(caseId, "fixedRate")).isEqualTo("0");

        assertThat(rateOf(export(batchId, null))).isEqualTo("1");
        assertThat(rateOf(export(batchId, false))).isEqualTo("0");

        // editing an input field is reflected because the current values are written back first
        JsonNode detail = api.get("/api/cases/" + caseId).json();
        api.patch("/api/cases/" + caseId, api.toJson(Map.of(
                "version", detail.get("version").asInt(),
                "values", Map.of("notional", "2500000"))));
        assertThat(rateOf(export(batchId, null))).isEqualTo("2.5");
    }

    /**
     * Rate is a formula over the notional column, so it is recomputed on export; the recalculated
     * workbook stays with the record, holding the written back values, the formula and no comment
     * because every cell computed.
     */
    @Test
    void theRecalculatedWorkbookStaysWithTheRecord() throws IOException {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String productCode = productWithFields("MW", "IRS", List.of("tradeId", "tradeDate", "maturityDate",
                "notional", "notionalCurrency", "fixedRate", "direction"));
        String uploadId = api.upload("/api/uploads", "kept_" + suffix + ".xlsx", workbook("KEPT-" + suffix))
                .json().get("uploadId").asString();
        assertThat(api.post("/api/uploads/" + uploadId + "/preview", api.toJson(Map.of(
                "sheetIndex", 0, "productId", productCode))).ok()).isTrue();
        var imported = api.post("/api/imports", api.toJson(Map.of(
                "uploadId", uploadId, "force", false,
                "sheets", List.of(Map.of("sheetIndex", 0, "productId", productCode)))));
        assertThat(imported.ok()).as(imported.body()).isTrue();
        String batchId = imported.json().get("batches").get(0).get("batchId").asString();

        // without recalculation no workbook is kept: the record only holds the CSV
        String plainId = exportId(batchId, false);
        assertThat(record(plainId).get("recalcWorkbook").isNull()).as("no recalculation, no workbook").isTrue();

        String exportId = exportId(batchId, true);
        JsonNode kept = record(exportId).get("recalcWorkbook");
        assertThat(kept).as("the recalculation keeps its workbook").isNotNull();
        assertThat(kept.get("fileName").asString()).endsWith(".recalc.xlsx");
        assertThat(kept.get("exists").asBoolean()).isTrue();
        assertThat(kept.get("size").asLong()).isPositive();

        // the sidebar narrows the row list to the rows the recalculation touched
        assertThat(api.get("/api/exports/" + exportId + "/rows?from=0&size=50&filter=formula")
                .json().get("matched").asLong()).as("the row carries a recalculated formula").isEqualTo(1);
        assertThat(api.get("/api/exports/" + plainId + "/rows?from=0&size=50&filter=formula")
                .json().get("matched").asLong()).as("no recalculation, no formula row").isZero();

        byte[] bytes = api.getBytes("/api/exports/" + exportId + "/recalc-workbook");
        try (Workbook workbook = new XSSFWorkbook(new java.io.ByteArrayInputStream(bytes))) {
            Sheet sheet = workbook.getSheet("IRS");
            assertThat(sheet).as("the baseline sheet is kept").isNotNull();
            Row row = sheet.getRow(1);
            assertThat(row.getCell(3).getNumericCellValue()).as("the case value was written back")
                    .isEqualTo(1_000_000d);
            assertThat(row.getCell(5).getCellFormula()).as("the formula is restored").isEqualTo("D2/1000000");
            assertThat(row.getCell(5).getNumericCellValue())
                    .as("the workbook shows the value that was exported, not the cached one")
                    .isEqualTo(1d);
            assertThat(row.getCell(5).getCellComment()).as("nothing failed, so no comment").isNull();
        }

        // deleting the record removes the workbook as well
        assertThat(api.delete("/api/exports/" + exportId).ok()).isTrue();
        assertThat(api.get("/api/exports/" + exportId + "/recalc-workbook").status()).isEqualTo(404);
    }

    /**
     * A cell that cannot be computed is written into the kept workbook the way the CSV carries it:
     * the error text is visible, the cell is filled in red and a comment keeps the formula and reason.
     *
     * <p>The failing formula comes from a transient override, so the batch itself stays importable.
     */
    @Test
    void aFailedFormulaIsVisibleInTheKeptWorkbook() throws IOException {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String productCode = productWithFields("MW", "IRS", List.of("tradeId", "tradeDate", "maturityDate",
                "notional", "notionalCurrency", "fixedRate", "direction"));
        String uploadId = api.upload("/api/uploads", "broken_" + suffix + ".xlsx", workbook("BROKEN-" + suffix))
                .json().get("uploadId").asString();
        assertThat(api.post("/api/uploads/" + uploadId + "/preview", api.toJson(Map.of(
                "sheetIndex", 0, "productId", productCode))).ok()).isTrue();
        var imported = api.post("/api/imports", api.toJson(Map.of(
                "uploadId", uploadId, "force", false,
                "sheets", List.of(Map.of("sheetIndex", 0, "productId", productCode)))));
        assertThat(imported.ok()).as(imported.body()).isTrue();
        String batchId = imported.json().get("batches").get(0).get("batchId").asString();

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("batchId", batchId);
        payload.put("caseIds", List.of());
        payload.put("recalculateFormulas", true);
        payload.put("forceFormulaErrors", true);
        payload.put("overrides", List.of(Map.of("fieldKey", "fixedRate", "mode", "FORMULA",
                "formula", "=D2/0")));
        payload.put("options", Map.of("delimiter", ",", "quoteAll", false, "includeHeader", true,
                "lineEnding", "\r\n", "bom", false, "managedColumns", "NONE", "formulaAsValue", true));
        var response = api.post("/api/exports", api.toJson(payload));
        assertThat(response.ok()).as(response.body()).isTrue();
        assertThat(response.json().get("formulaErrorCount").asInt()).isEqualTo(1);
        String exportId = response.json().get("exportId").asString();

        // the failed formula marks its row for both row filters
        assertThat(api.get("/api/exports/" + exportId + "/rows?from=0&size=50&filter=error")
                .json().get("matched").asLong()).as("the row carries the failed formula").isEqualTo(1);

        byte[] bytes = api.getBytes("/api/exports/" + exportId + "/recalc-workbook");
        try (Workbook workbook = new XSSFWorkbook(new java.io.ByteArrayInputStream(bytes))) {
            org.apache.poi.ss.usermodel.Cell cell = workbook.getSheet("IRS").getRow(1).getCell(5);
            assertThat(cell.getCellFormula()).as("the formula stays for tracing").isEqualTo("D2/0");
            assertThat(cell.getCachedFormulaResultType())
                    .as("the workbook shows the error the CSV carries")
                    .isEqualTo(org.apache.poi.ss.usermodel.CellType.ERROR);
            assertThat(cell.getErrorCellValue())
                    .isEqualTo((byte) org.apache.poi.ss.usermodel.FormulaError.DIV0.getCode());
            assertThat(cell.getCellStyle().getFillPattern())
                    .as("the cell is highlighted")
                    .isEqualTo(org.apache.poi.ss.usermodel.FillPatternType.SOLID_FOREGROUND);
            assertThat(cell.getCellComment()).as("the reason is attached").isNotNull();
            assertThat(cell.getCellComment().getString().getString())
                    .contains("#DIV/0!").contains("D2/0");
        }
    }

    /**
     * A date column written back as text makes every formula that reads it fail, so the write back has
     * to keep the type of the source cell: {@code YEAR} over a text date is {@code #VALUE!}.
     */
    @Test
    void aDateColumnStaysADateWhenTheFormulasReadIt() throws IOException {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String productCode = productWithFields("MW", "IRS", List.of("tradeId", "tradeDate", "maturityDate",
                "notional", "notionalCurrency", "fixedRate", "direction"));
        String uploadId = api.upload("/api/uploads", "dated_" + suffix + ".xlsx", dateWorkbook(suffix))
                .json().get("uploadId").asString();
        assertThat(api.post("/api/uploads/" + uploadId + "/preview", api.toJson(Map.of(
                "sheetIndex", 0, "productId", productCode))).ok()).isTrue();
        var imported = api.post("/api/imports", api.toJson(Map.of(
                "uploadId", uploadId, "force", false,
                "sheets", List.of(Map.of("sheetIndex", 0, "productId", productCode)))));
        assertThat(imported.ok()).as(imported.body()).isTrue();
        String batchId = imported.json().get("batches").get(0).get("batchId").asString();

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("batchId", batchId);
        payload.put("caseIds", List.of());
        payload.put("recalculateFormulas", true);
        payload.put("options", Map.of("delimiter", ",", "quoteAll", false, "includeHeader", true,
                "lineEnding", "\r\n", "bom", false, "managedColumns", "NONE", "formulaAsValue", true));
        var response = api.post("/api/exports", api.toJson(payload));
        assertThat(response.ok()).as(response.body()).isTrue();
        assertThat(response.json().get("warnings")).as("a date input must not turn into text").isEmpty();
        assertThat(response.json().get("formulaErrorCount").asInt()).isZero();
        String csv = new String(api.getBytes("/api/exports/"
                + response.json().get("exportId").asString() + "/download"), StandardCharsets.UTF_8);
        assertThat(rateOf(csv)).as("YEAR over the date column").isEqualTo("2026");
    }

    /** Same shape as {@link #workbook(String)}, with the trade date as a real date cell. */
    private byte[] dateWorkbook(String suffix) throws IOException {
        try (Workbook workbook = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = workbook.createSheet("IRS");
            Row header = sheet.createRow(0);
            for (int index = 0; index < HEADER.length; index++) {
                header.createCell(index).setCellValue(HEADER[index]);
            }
            CellStyle dateStyle = workbook.createCellStyle();
            dateStyle.setDataFormat(workbook.getCreationHelper().createDataFormat().getFormat("yyyy-mm-dd"));
            Row row = sheet.createRow(1);
            row.createCell(0).setCellValue("DATED-" + suffix);
            row.createCell(1).setCellValue(LocalDate.of(2026, 1, 2));
            row.getCell(1).setCellStyle(dateStyle);
            row.createCell(2).setCellValue(LocalDate.of(2031, 1, 2));
            row.getCell(2).setCellStyle(dateStyle);
            row.createCell(3).setCellValue(1000000);
            row.createCell(4).setCellValue("USD");
            // reads the date column, so the cell has to stay a date for the formula to compute
            row.createCell(5).setCellFormula("YEAR(B2)");
            row.createCell(6).setCellValue("BUY");
            workbook.write(out);
            return out.toByteArray();
        }
    }

    /** One record of the export history. */
    private JsonNode record(String exportId) {
        for (JsonNode item : api.get("/api/exports?page=1&size=50").json().get("items")) {
            if (exportId.equals(item.get("id").asString())) {
                return item;
            }
        }
        throw new AssertionError("Export " + exportId + " is missing from the history");
    }

    /**
     * The formulas of the run are kept next to the CSV: the CSV holds the computed value only, so the
     * record browser reads the formula of every exported cell from the side file. A record exported
     * without recalculation keeps none, and deleting the record removes the side file with it.
     */
    @Test
    void theFormulasOfTheRunStayWithTheRecord() throws IOException {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String productCode = productWithFields("MW", "IRS", List.of("tradeId", "tradeDate", "maturityDate",
                "notional", "notionalCurrency", "fixedRate", "direction"));
        String uploadId = api.upload("/api/uploads", "formulas_" + suffix + ".xlsx", workbook("FORM-" + suffix))
                .json().get("uploadId").asString();
        assertThat(api.post("/api/uploads/" + uploadId + "/preview", api.toJson(Map.of(
                "sheetIndex", 0, "productId", productCode))).ok()).isTrue();
        var imported = api.post("/api/imports", api.toJson(Map.of(
                "uploadId", uploadId, "force", false,
                "sheets", List.of(Map.of("sheetIndex", 0, "productId", productCode)))));
        assertThat(imported.ok()).as(imported.body()).isTrue();
        String batchId = imported.json().get("batches").get(0).get("batchId").asString();

        String plainId = exportId(batchId, false);
        assertThat(record(plainId).get("recalcFormulas").isNull())
                .as("no recalculation, so no formulas to show").isTrue();

        String exportId = exportId(batchId, true);
        JsonNode kept = record(exportId).get("recalcFormulas");
        assertThat(kept).as("the run keeps its formulas").isNotNull();
        assertThat(kept.get("fileName").asString()).endsWith(".formulas.tsv");
        assertThat(kept.get("size").asLong()).isPositive();

        JsonNode page = api.get("/api/exports/" + exportId + "/rows?from=0&size=10").json();
        JsonNode formulas = page.get("rows").get(0).get("formulas");
        assertThat(formulas.get("rate").asString()).as("the formula of the rate column")
                .isEqualTo("=D2/1000000");
        assertThat(formulas.has("notional")).as("a plain value has no formula").isFalse();

        assertThat(api.delete("/api/exports/" + exportId).ok()).isTrue();
    }

    /** Rate is a formula over the notional column, so it is recomputed on export. */
    private byte[] workbook(String tradeId) throws IOException {
        try (Workbook workbook = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = workbook.createSheet("IRS");
            Row header = sheet.createRow(0);
            for (int index = 0; index < HEADER.length; index++) {
                header.createCell(index).setCellValue(HEADER[index]);
            }
            CreationHelper helper = workbook.getCreationHelper();
            CellStyle dateStyle = workbook.createCellStyle();
            dateStyle.setDataFormat(helper.createDataFormat().getFormat("yyyy-mm-dd"));

            Row row = sheet.createRow(1);
            row.createCell(0).setCellValue(tradeId);
            row.createCell(1).setCellValue(LocalDate.of(2026, 1, 2));
            row.getCell(1).setCellStyle(dateStyle);
            row.createCell(2).setCellValue(LocalDate.of(2031, 1, 2));
            row.getCell(2).setCellStyle(dateStyle);
            row.createCell(3).setCellValue(1000000);
            row.createCell(4).setCellValue("USD");
            row.createCell(5).setCellFormula("D2/1000000");
            row.createCell(6).setCellValue("BUY");
            workbook.write(out);
            return out.toByteArray();
        }
    }

    private String firstCaseId(String batchId) {
        return api.get("/api/batches/" + batchId + "/cases?page=1&size=10").json()
                .get("items").get(0).get("id").asString();
    }

    private String caseValue(String caseId, String fieldKey) {
        return api.get("/api/cases/" + caseId).json().get("data").get(fieldKey).asString();
    }

    /** Runs an export and returns the CSV text. */
    private String export(String batchId, Boolean recalculate) {
        String exportId = exportId(batchId, recalculate);
        return new String(api.getBytes("/api/exports/" + exportId + "/download"), StandardCharsets.UTF_8);
    }

    /** Runs an export and returns its record id. */
    private String exportId(String batchId, Boolean recalculate) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("batchId", batchId);
        payload.put("caseIds", List.of());
        payload.put("options", Map.of("delimiter", ",", "quoteAll", false, "includeHeader", true,
                "lineEnding", "\r\n", "bom", false, "managedColumns", "NONE",
                "formulaAsValue", true));
        if (recalculate != null) {
            payload.put("recalculateFormulas", recalculate);
        }
        var response = api.post("/api/exports", api.toJson(payload));
        assertThat(response.ok()).as(response.body()).isTrue();
        assertThat(response.json().get("warnings")).as(response.body()).isEmpty();
        return response.json().get("exportId").asString();
    }

    private String rateOf(String csv) {
        List<String> lines = new ArrayList<>(List.of(csv.split("\r\n")));
        List<String> header = splitCsv(lines.get(0));
        int column = header.indexOf("Rate");
        assertThat(column).as("Rate column in %s", header).isGreaterThanOrEqualTo(0);
        return splitCsv(lines.get(1)).get(column);
    }

    /** Minimal splitter: the fixture has no quoted values. */
    private List<String> splitCsv(String line) {
        return List.of(line.split(",", -1));
    }
}
