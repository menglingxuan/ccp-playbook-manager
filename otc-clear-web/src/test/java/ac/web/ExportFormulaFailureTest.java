package ac.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

/**
 * A formula that cannot be recalculated refuses the export instead of silently writing the value the
 * source file cached. Switching the recalculation off exports the stored values on purpose.
 */
class ExportFormulaFailureTest extends AbstractIntegrationTest {

    private static final String[] HEADER = {"Trade ID", "Trade State", "Rate"};

    @Test
    void unrecalculableFormulaRefusesTheExportAndTheStoredValueCanBeExported() throws IOException {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String productCode = productWithFields("MW", "IRS", List.of("tradeId", "tradeState", "fixedRate"));
        String uploadId = api.upload("/api/uploads", "formula_" + suffix + ".xlsx", workbook(suffix))
                .json().get("uploadId").asString();
        assertThat(api.post("/api/uploads/" + uploadId + "/preview",
                api.toJson(Map.of("sheetIndex", 0, "productId", productCode))).ok()).isTrue();
        var imported = api.post("/api/imports", api.toJson(Map.of("uploadId", uploadId, "force", false,
                "sheets", List.of(Map.of("sheetIndex", 0, "productId", productCode)))));
        assertThat(imported.ok()).as(imported.body()).isTrue();
        String batchId = imported.json().get("batches").get(0).get("batchId").asString();

        // B2 holds the text "3M", so the arithmetic cannot be evaluated
        Map<String, Object> formula = new LinkedHashMap<>();
        formula.put("fieldKey", "fixedRate");
        formula.put("mode", "FORMULA");
        formula.put("formula", "=WEBSERVICE(\"http://localhost/rates\")");
        formula.put("scope", "BATCH");
        var updated = api.post("/api/batches/" + batchId + "/cases/bulk-update", api.toJson(formula));
        assertThat(updated.ok()).as(updated.body()).isTrue();

        var precheck = api.post("/api/exports/precheck", api.toJson(payload(batchId, null)));
        assertThat(precheck.json().get("valid").asBoolean()).isFalse();
        assertThat(precheck.body()).contains("FORMULA_RECALC_FAILED").contains("Rate");

        var refused = api.post("/api/exports", api.toJson(payload(batchId, null)));
        assertThat(refused.status()).isEqualTo(400);
        assertThat(refused.body()).contains("FORMULA_RECALC_FAILED");

        var exported = api.post("/api/exports", api.toJson(payload(batchId, Boolean.FALSE)));
        assertThat(exported.ok()).as(exported.body()).isTrue();
        String csv = new String(api.getBytes(
                "/api/exports/" + exported.json().get("exportId").asString() + "/download"),
                StandardCharsets.UTF_8);
        assertThat(rateColumn(csv)).as(csv).isEqualTo("0.0325");
    }

    @Test
    void theErrorTextIsExportedAndRecordedWhenTheOverrideIsEnabled() throws IOException {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String productCode = productWithFields("MW", "IRS", List.of("tradeId", "tradeState", "fixedRate"));
        String uploadId = api.upload("/api/uploads", "force_" + suffix + ".xlsx", workbook(suffix))
                .json().get("uploadId").asString();
        assertThat(api.post("/api/uploads/" + uploadId + "/preview",
                api.toJson(Map.of("sheetIndex", 0, "productId", productCode))).ok()).isTrue();
        var imported = api.post("/api/imports", api.toJson(Map.of("uploadId", uploadId, "force", false,
                "sheets", List.of(Map.of("sheetIndex", 0, "productId", productCode)))));
        assertThat(imported.ok()).as(imported.body()).isTrue();
        String batchId = imported.json().get("batches").get(0).get("batchId").asString();

        // 1/0 evaluates to an Excel error, so the cell carries the error code itself
        assertThat(api.post("/api/batches/" + batchId + "/cases/bulk-update",
                api.toJson(formulaUpdate("=1/0"))).ok()).isTrue();
        var precheck = api.post("/api/exports/precheck", api.toJson(payload(batchId, true, true)));
        assertThat(precheck.json().get("valid").asBoolean()).as(precheck.body()).isTrue();

        var forced = api.post("/api/exports", api.toJson(payload(batchId, true, true)));
        assertThat(forced.ok()).as(forced.body()).isTrue();
        assertThat(forced.json().get("formulaErrorCount").asInt()).isEqualTo(1);
        String exportId = forced.json().get("exportId").asString();
        String csv = new String(api.getBytes("/api/exports/" + exportId + "/download"),
                StandardCharsets.UTF_8);
        assertThat(rateColumn(csv)).as(csv).isEqualTo("#DIV/0!");

        var record = api.get("/api/exports?page=1&size=50").json().get("items").get(0);
        assertThat(record.get("id").asString()).isEqualTo(exportId);
        assertThat(record.get("options").get("forceFormulaErrors").asBoolean()).isTrue();
        assertThat(record.get("options").get("formulaErrorCount").asInt()).isEqualTo(1);
        var failure = record.get("options").get("formulaErrors").get(0);
        assertThat(failure.get("header").asString()).isEqualTo("Rate");
        assertThat(failure.get("error").asString()).isEqualTo("#DIV/0!");
        assertThat(failure.get("row").asInt()).isEqualTo(2);
        // the vertical view of the export needs the row of the written file, not the source workbook
        assertThat(failure.get("exportRow").asInt()).isEqualTo(1);
        // the failed formula is recorded verbatim, so the record explains itself later
        assertThat(failure.get("formula").asString()).isEqualTo("=1/0");

        // a formula the evaluator rejects has no error code, so the marker text is written
        assertThat(api.post("/api/batches/" + batchId + "/cases/bulk-update",
                api.toJson(formulaUpdate("=WEBSERVICE(\"http://localhost/rates\")"))).ok()).isTrue();
        var marked = api.post("/api/exports", api.toJson(payload(batchId, true, true)));
        assertThat(marked.ok()).as(marked.body()).isTrue();
        String markedCsv = new String(api.getBytes(
                "/api/exports/" + marked.json().get("exportId").asString() + "/download"),
                StandardCharsets.UTF_8);
        assertThat(rateColumn(markedCsv)).as(markedCsv).isEqualTo("!ERR");
    }

    /** Bulk update that puts one formula on the Rate field of the whole batch. */
    private static Map<String, Object> formulaUpdate(String formula) {
        Map<String, Object> update = new LinkedHashMap<>();
        update.put("fieldKey", "fixedRate");
        update.put("mode", "FORMULA");
        update.put("formula", formula);
        update.put("scope", "BATCH");
        return update;
    }

    /** Value of the Rate column of the first data row, the header decides the position. */
    private static String rateColumn(String csv) {
        String[] lines = csv.split("\r\n");
        int index = List.of(lines[0].split(",")).indexOf("Rate");
        assertThat(index).as(csv).isGreaterThanOrEqualTo(0);
        return lines[1].split(",")[index];
    }

    private Map<String, Object> payload(String batchId, Boolean recalculate) {
        return payload(batchId, recalculate, null);
    }

    private Map<String, Object> payload(String batchId, Boolean recalculate, Boolean forceFormulaErrors) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("batchId", batchId);
        payload.put("caseIds", List.of());
        payload.put("options", Map.of("delimiter", ",", "quoteAll", false, "includeHeader", true,
                "lineEnding", "\r\n", "bom", false, "managedColumns", "NONE", "formulaAsValue", true));
        payload.put("overrides", List.of());
        if (recalculate != null) {
            payload.put("recalculateFormulas", recalculate);
        }
        if (forceFormulaErrors != null) {
            payload.put("forceFormulaErrors", forceFormulaErrors);
        }
        return payload;
    }

    private byte[] workbook(String suffix) throws IOException {
        try (Workbook workbook = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = workbook.createSheet("IRS");
            Row header = sheet.createRow(0);
            for (int index = 0; index < HEADER.length; index++) {
                header.createCell(index).setCellValue(HEADER[index]);
            }
            Row row = sheet.createRow(1);
            row.createCell(0).setCellValue(suffix + "-1");
            row.createCell(1).setCellValue("3M");
            row.createCell(2).setCellValue(0.0325);
            workbook.write(out);
            return out.toByteArray();
        }
    }
}
