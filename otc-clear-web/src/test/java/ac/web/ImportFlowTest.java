package ac.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** Upload, preview, import, browse, clone and export through the real HTTP API. */
class ImportFlowTest extends AbstractIntegrationTest {

    private static final String CSV_TEMPLATE = """
            _TestCaseId,_Remarks,Trade ID,Trade Date,Maturity Date,Notional,Notional Currency,Rate,Direction,Extra Ref
            TC-1,first,%s,2026-01-02,2031-01-02,"1,500,000.00",USD,0.0325,BUY,ref-1
            TC-2,second,%s-B,2026-02-03,2031-02-03,2000000,EUR,0.025,SELL,ref-2
            """;

    @Test
    void importsClonesAndExports() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String tradeId = "IRS-" + suffix;
        String csv = CSV_TEMPLATE.formatted(tradeId, tradeId);
        String productCode = productWithFields("MW", "IRS", List.of("testCaseId", "remarks", "tradeId", "tradeDate", "maturityDate",
                "notional", "notionalCurrency", "fixedRate", "direction"));

        var upload = api.upload("/api/uploads", "irs_" + suffix + ".csv",
                csv.getBytes(StandardCharsets.UTF_8));
        assertThat(upload.ok()).as(upload.body()).isTrue();
        JsonNode uploadJson = upload.json();
        String uploadId = uploadJson.get("uploadId").asString();
        assertThat(uploadJson.get("sheets")).hasSize(1);

        var preview = api.post("/api/uploads/" + uploadId + "/preview",
                api.toJson(Map.of("sheetIndex", 0, "productId", productCode)));
        assertThat(preview.ok()).as(preview.body()).isTrue();
        JsonNode previewJson = preview.json().get("preview");
        assertThat(previewJson.get("valid").asBoolean()).isTrue();
        assertThat(previewJson.get("layout").get("headerRow").asInt()).isEqualTo(1);
        assertThat(previewJson.get("layout").get("tradeStartColumn").asInt()).isEqualTo(3);
        assertThat(previewJson.get("stats").get("mappedTradeColumns").asInt()).isEqualTo(7);
        assertThat(previewJson.get("stats").get("managedColumns").asInt()).isEqualTo(2);
        JsonNode firstSample = previewJson.get("sampleRows").get(0);
        assertThat(firstSample.get("values").get("fixedRate").decimalValue().toPlainString()).isEqualTo("0.0325");

        var importResponse = api.post("/api/imports", api.toJson(Map.of(
                "uploadId", uploadId,
                "force", false,
                "sheets", List.of(Map.of("sheetIndex", 0, "productId", productCode, "headerRow", 1,
                        "tradeStartColumn", 3, "dataStartRow", 2)))));
        assertThat(importResponse.ok()).as(importResponse.body()).isTrue();
        JsonNode importJson = importResponse.json();
        assertThat(importJson.get("status").asString()).isEqualTo("SUCCEEDED");
        assertThat(importJson.get("totalRows").asInt()).isEqualTo(2);
        String taskId = importJson.get("taskId").asString();
        String batchId = importJson.get("batches").get(0).get("batchId").asString();

        var task = api.get("/api/tasks/" + taskId);
        assertThat(task.ok()).isTrue();
        assertThat(task.json().get("task").get("sourceName").asString()).startsWith("irs_");
        // the file content hash is recorded at import time and shown on the task page
        assertThat(task.json().get("task").get("sourceMd5").asString())
                .isEqualTo(md5(csv.getBytes(StandardCharsets.UTF_8)));

        var cases = api.get("/api/batches/" + batchId + "/cases?page=1&size=50");
        assertThat(cases.ok()).isTrue();
        JsonNode caseItems = cases.json().get("items");
        assertThat(caseItems).hasSize(2);
        JsonNode firstCase = caseItems.get(0);
        assertThat(firstCase.get("testCaseId").asString()).startsWith("TC-").hasSize(15);
        assertThat(firstCase.get("keyValue").asString()).isEqualTo(tradeId);
        String caseId = firstCase.get("id").asString();

        var vertical = api.get("/api/cases/" + caseId + "/vertical");
        assertThat(vertical.ok()).isTrue();
        // the vertical view labels the case with its product name
        assertThat(vertical.json().get("productName").asString()).isEqualTo(productName(productCode));
        JsonNode sections = vertical.json().get("sections");
        JsonNode tradeSection = null;
        for (JsonNode section : sections) {
            if ("trade".equals(section.get("code").asString())) {
                tradeSection = section;
            }
        }
        assertThat(tradeSection).isNotNull();
        assertThat(tradeSection.get("rows")).hasSize(7);

        var clonePreview = api.post("/api/clones/preview", api.toJson(Map.of(
                "caseIds", List.of(caseId), "copies", 2, "template", "{base}-C{seq:02}", "note", "it")));
        assertThat(clonePreview.ok()).as(clonePreview.body()).isTrue();
        assertThat(clonePreview.json().get("totalRows").asInt()).isEqualTo(2);

        var clone = api.post("/api/clones", api.toJson(Map.of(
                "caseIds", List.of(caseId), "copies", 2, "template", "{base}-C{seq:02}", "note", "it")));
        assertThat(clone.ok()).as(clone.body()).isTrue();
        assertThat(clone.json().get("created").asInt()).isEqualTo(2);
        String cloneBatchId = clone.json().get("batchId").asString();

        // a clone belongs to the task of its parent, so both batches are listed under the task
        JsonNode taskDetail = api.get("/api/tasks/" + taskId).json();
        List<String> taskBatchIds = new java.util.ArrayList<>();
        taskDetail.get("batches").forEach(item -> taskBatchIds.add(item.get("id").asString()));
        assertThat(taskBatchIds).contains(batchId, cloneBatchId);
        JsonNode cloneRow = null;
        for (JsonNode item : taskDetail.get("batches")) {
            if (cloneBatchId.equals(item.get("id").asString())) {
                cloneRow = item;
            }
        }
        assertThat(cloneRow).as("clone listed under the task").isNotNull();
        assertThat(cloneRow.get("taskId").asString()).isEqualTo(taskId);
        assertThat(cloneRow.get("parentBatchId").asString()).isEqualTo(batchId);
        assertThat(cloneRow.get("kind").asString()).isEqualTo("CLONE");

        // and the task counter counts it
        JsonNode taskPage = api.get("/api/tasks?q=" + taskId).json();
        assertThat(taskPage.get("items").get(0).get("batchCount").asInt()).isEqualTo(2);

        Map<String, Object> exportRequest = Map.of(
                "batchId", batchId,
                "caseIds", List.of(),
                "options", Map.of("delimiter", ";", "quoteAll", true, "includeHeader", true,
                        "lineEnding", "\r\n", "bom", false, "managedColumns", "ALL",
                        "formulaAsValue", true));
        var precheck = api.post("/api/exports/precheck", api.toJson(exportRequest));
        assertThat(precheck.ok()).as(precheck.body()).isTrue();
        assertThat(precheck.json().get("valid").asBoolean()).isTrue();
        JsonNode headers = precheck.json().get("headers");
        assertThat(headers).hasSize(9);
        assertThat(headers.get(7).asString()).isEqualTo("Rate");

        var export = api.post("/api/exports", api.toJson(exportRequest));
        assertThat(export.ok()).as(export.body()).isTrue();
        JsonNode exportJson = export.json();
        assertThat(exportJson.get("rowCount").asInt()).isEqualTo(2);

        String csvText = new String(api.getBytes("/api/exports/" + exportJson.get("exportId").asString()
                + "/download"), StandardCharsets.UTF_8);
        assertThat(csvText).startsWith("\"_TestCaseId\";");
        // the export writes the original cell text, not a type-normalized rendering
        assertThat(csvText).contains("\"1,500,000.00\"");
        assertThat(csvText.split("\r\n")).hasSize(3);
    }

    @Test
    void reimportingTheSameFileStartsAFreshBatch() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String productCode = productWithFields("MW", "IRS", List.of("testCaseId", "remarks", "tradeId",
                "tradeDate", "maturityDate", "notional", "notionalCurrency", "fixedRate", "direction"));
        String csv = """
                _TestCaseId,_Remarks,Trade ID,Trade Date,Maturity Date,Notional,Notional Currency,Rate,Direction,Extra Ref
                AGAIN-%s,note,AGAIN-%s,2026-01-02,2031-01-02,1000000,USD,0.03,BUY,ref-1
                """.formatted(suffix, suffix);

        var first = importFile(csv, "again1_" + suffix + ".csv", productCode);
        assertThat(first.json().get("status").asString()).isEqualTo("SUCCEEDED");
        var second = importFile(csv, "again2_" + suffix + ".csv", productCode);

        assertThat(second.json().get("status").asString()).isEqualTo("SUCCEEDED");
        assertThat(second.json().get("batchCount").asInt()).isEqualTo(1);
        assertThat(second.json().get("issues").toString())
                .doesNotContain("DUPLICATE_IMPORT")
                .doesNotContain("KEY_DUPLICATE");
        // wizard level column notes are not repeated in the import result
        assertThat(second.json().get("issues").toString())
                .doesNotContain("UNMAPPED_TRADE_COLUMN")
                .doesNotContain("DUPLICATE_HEADER_MAPPING");
    }

    @Test
    void submittingTheSameUploadTwiceIsReportedAsDuplicate() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String productCode = productWithFields("MW", "IRS", List.of("testCaseId", "remarks", "tradeId",
                "tradeDate", "maturityDate", "notional", "notionalCurrency", "fixedRate", "direction"));
        String csv = """
                Trade ID,Trade Date,Maturity Date,Notional,Notional Currency,Rate,Direction
                TWICE-%s,2026-01-02,2031-01-02,1000000,USD,0.03,BUY
                """.formatted(suffix);
        var upload = api.upload("/api/uploads", "twice_" + suffix + ".csv", csv.getBytes(StandardCharsets.UTF_8));
        String uploadId = upload.json().get("uploadId").asString();
        Map<String, Object> payload = Map.of("uploadId", uploadId, "force", false,
                "sheets", List.of(Map.of("sheetIndex", 0, "productId", productCode)));

        assertThat(api.post("/api/imports", api.toJson(payload)).json().get("status").asString())
                .isEqualTo("SUCCEEDED");
        var again = api.post("/api/imports", api.toJson(payload));

        assertThat(again.json().get("issues").toString()).contains("DUPLICATE_IMPORT");
    }

    @Test
    void repeatedTradeIdInsideTheSheetIsReported() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String productCode = productWithFields("MW", "IRS", List.of("testCaseId", "remarks", "tradeId",
                "tradeDate", "maturityDate", "notional", "notionalCurrency", "fixedRate", "direction"));
        String csv = """
                Trade ID,Trade Date,Maturity Date,Notional,Notional Currency,Rate,Direction
                SAME-%s,2026-01-02,2031-01-02,1000000,USD,0.03,BUY
                SAME-%s,2026-01-03,2031-01-03,2000000,USD,0.04,SELL
                """.formatted(suffix, suffix);

        var imported = importFile(csv, "samekey_" + suffix + ".csv", productCode);

        assertThat(imported.json().get("status").asString()).isEqualTo("SUCCEEDED");
        assertThat(imported.json().get("issues").toString())
                .contains("KEY_DUPLICATE")
                .contains("appears 2 times in the sheet")
                .doesNotContain("already exists");
    }

    @Test
    void dataEndRowLimitsTheImportedRows() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String productCode = productWithFields("MW", "IRS", List.of("testCaseId", "remarks", "tradeId",
                "tradeDate", "maturityDate", "notional", "notionalCurrency", "fixedRate", "direction"));
        String csv = """
                Trade ID,Trade Date,Maturity Date,Notional,Notional Currency,Rate,Direction
                END-%s-1,2026-01-02,2031-01-02,1000000,USD,0.03,BUY
                END-%s-2,2026-01-03,2031-01-03,2000000,USD,0.04,SELL
                END-%s-3,2026-01-04,2031-01-04,3000000,USD,0.05,BUY
                """.formatted(suffix, suffix, suffix);
        var upload = api.upload("/api/uploads", "endrow_" + suffix + ".csv",
                csv.getBytes(StandardCharsets.UTF_8));
        String uploadId = upload.json().get("uploadId").asString();

        // header row 1, data starts at row 2: ending at row 3 keeps the first two data rows
        var preview = api.post("/api/uploads/" + uploadId + "/preview", api.toJson(Map.of(
                "sheetIndex", 0, "productId", productCode, "dataStartRow", 2, "dataEndRow", 3)));
        assertThat(preview.ok()).as(preview.body()).isTrue();
        JsonNode sheet = preview.json().get("preview");
        assertThat(sheet.get("stats").get("dataRows").asInt()).isEqualTo(2);
        assertThat(sheet.get("sampleRows")).hasSize(2);

        var imported = api.post("/api/imports", api.toJson(Map.of(
                "uploadId", uploadId, "force", false,
                "sheets", List.of(Map.of("sheetIndex", 0, "productId", productCode,
                        "dataStartRow", 2, "dataEndRow", 3)))));
        assertThat(imported.ok()).as(imported.body()).isTrue();
        assertThat(imported.json().get("totalRows").asInt()).isEqualTo(2);
    }

    @Test
    void dataEndRowAboveTheStartRowIsRejected() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String productCode = productWithFields("MW", "IRS", List.of("testCaseId", "remarks", "tradeId",
                "tradeDate", "maturityDate", "notional", "notionalCurrency", "fixedRate", "direction"));
        var upload = api.upload("/api/uploads", "badrange_" + suffix + ".csv", ("""
                Trade ID,Trade Date,Maturity Date,Notional,Notional Currency,Rate,Direction
                BAD-%s,2026-01-02,2031-01-02,1000000,USD,0.03,BUY
                """.formatted(suffix)).getBytes(StandardCharsets.UTF_8));

        var preview = api.post("/api/uploads/" + upload.json().get("uploadId").asString() + "/preview",
                api.toJson(Map.of("sheetIndex", 0, "productId", productCode,
                        "dataStartRow", 5, "dataEndRow", 3)));

        assertThat(preview.json().get("preview").get("valid").asBoolean()).isFalse();
        assertThat(preview.body()).contains("INVALID_DATA_RANGE");
    }

    /** Uploads and imports the CSV, returning the import response. */
    private ApiClient.Response importFile(String csv, String fileName, String productCode) {
        var upload = api.upload("/api/uploads", fileName, csv.getBytes(StandardCharsets.UTF_8));
        assertThat(upload.ok()).as(upload.body()).isTrue();
        return api.post("/api/imports", api.toJson(Map.of(
                "uploadId", upload.json().get("uploadId").asString(),
                "force", false,
                "sheets", List.of(Map.of("sheetIndex", 0, "productId", productCode)))));
    }

    @Test
    void importOptionsControlManagedAndUnmappedColumns() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String productCode = productWithFields("MW", "IRS", List.of("testCaseId", "remarks", "tradeId",
                "tradeDate", "maturityDate", "notional", "notionalCurrency", "fixedRate", "direction"));
        String csv = """
                _TestCaseId,_Remarks,Trade ID,Trade Date,Maturity Date,Notional,Notional Currency,Rate,Direction,Extra Ref
                OPT-%s,note,OPT-%s,2026-01-02,2031-01-02,1000000,USD,0.03,BUY,ref-1
                """.formatted(suffix, suffix);

        JsonNode withoutExtras = importCase(csv, "opt_" + suffix + ".csv", productCode, Map.of());
        assertThat(withoutExtras.get("managed").get("_TestCaseId").asString()).isEqualTo("OPT-" + suffix);
        assertThat(withoutExtras.get("extras").size()).isZero();

        JsonNode withExtras = importCase(csv, "opt2_" + suffix + ".csv", productCode,
                Map.of("includeUnmappedColumns", true));
        assertThat(withExtras.get("managed").get("_Remarks").asString()).isEqualTo("note");
        assertThat(withExtras.get("extras").get("Extra Ref").asString()).isEqualTo("ref-1");

        JsonNode withoutManaged = importCase(csv, "opt3_" + suffix + ".csv", productCode,
                Map.of("includeManagedColumns", false));
        assertThat(withoutManaged.get("managed").size()).isZero();
        // dropping the managed columns does not change the derived test case id contract
        assertThat(withoutManaged.get("testCaseId").asString()).startsWith("TC-").hasSize(15);
    }

    /** Imports the CSV with the given extra request flags and returns the first case detail. */
    private JsonNode importCase(String csv, String fileName, String productCode, Map<String, Object> flags) {
        return importCase(csv, fileName, productCode, flags, Map.of());
    }

    /** Imports the CSV with a narrowed sheet window and returns the first case detail. */
    private JsonNode importCase(String csv, String fileName, String productCode, Map<String, Object> flags,
            Map<String, Object> sheetWindow) {
        var upload = api.upload("/api/uploads", fileName, csv.getBytes(StandardCharsets.UTF_8));
        assertThat(upload.ok()).as(upload.body()).isTrue();
        Map<String, Object> payload = new java.util.LinkedHashMap<>(flags);
        payload.put("uploadId", upload.json().get("uploadId").asString());
        payload.put("force", false);
        Map<String, Object> sheet = new java.util.LinkedHashMap<>(sheetWindow);
        sheet.put("sheetIndex", 0);
        sheet.put("productId", productCode);
        payload.put("sheets", List.of(sheet));
        var imported = api.post("/api/imports", api.toJson(payload));
        assertThat(imported.ok()).as(imported.body()).isTrue();
        String batchId = imported.json().get("batches").get(0).get("batchId").asString();
        var cases = api.get("/api/batches/" + batchId + "/cases?page=1&size=5");
        String caseId = cases.json().get("items").get(0).get("id").asString();
        return api.get("/api/cases/" + caseId).json();
    }

    @Test
    void anEndColumnLimitsTheImportedColumns() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String productCode = productWithFields("MW", "IRS", List.of("testCaseId", "remarks", "tradeId",
                "tradeDate", "maturityDate", "notional", "notionalCurrency", "fixedRate", "direction"));
        String csv = """
                _TestCaseId,_Remarks,Trade ID,Trade Date,Maturity Date,Notional,Notional Currency,Rate,Direction,Extra Ref
                ENDCOL-%s,note,ENDCOL-%s,2026-01-02,2031-01-02,1000000,USD,0.03,BUY,ref-1
                """.formatted(suffix, suffix);

        // the trailing column sits outside the window: it is neither matched nor imported
        JsonNode narrowed = importCase(csv, "endcol_" + suffix + ".csv", productCode,
                Map.of("includeUnmappedColumns", true), Map.of("tradeEndColumn", 9));
        assertThat(narrowed.get("extras").size()).isZero();
        assertThat(narrowed.get("values").get("tradeId").asString()).isEqualTo("ENDCOL-" + suffix);

        JsonNode widened = importCase(csv, "endcol2_" + suffix + ".csv", productCode,
                Map.of("includeUnmappedColumns", true), Map.of("tradeEndColumn", 10));
        assertThat(widened.get("extras").get("Extra Ref").asString()).isEqualTo("ref-1");
    }

    @Test
    void sampleLimitGrowsThePreviewedRows() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String productCode = productWithFields("MW", "IRS", List.of("testCaseId", "remarks", "tradeId",
                "tradeDate", "maturityDate", "notional", "notionalCurrency", "fixedRate", "direction"));
        StringBuilder csv = new StringBuilder(
                "Trade ID,Trade Date,Maturity Date,Notional,Notional Currency,Rate,Direction\n");
        for (int i = 0; i < 30; i++) {
            csv.append("SMP-%s-%d,2026-01-02,2031-01-02,1000,USD,0.03,BUY%n".formatted(suffix, i));
        }
        var upload = api.upload("/api/uploads", "sample_" + suffix + ".csv",
                csv.toString().getBytes(StandardCharsets.UTF_8));
        String uploadId = upload.json().get("uploadId").asString();

        JsonNode firstPage = api.post("/api/uploads/" + uploadId + "/preview",
                api.toJson(Map.of("sheetIndex", 0, "productId", productCode))).json().get("preview");
        assertThat(firstPage.get("sampleRows")).hasSize(20);
        assertThat(firstPage.get("stats").get("dataRows").asInt()).isEqualTo(30);

        JsonNode secondPage = api.post("/api/uploads/" + uploadId + "/preview",
                api.toJson(Map.of("sheetIndex", 0, "productId", productCode, "sampleLimit", 40)))
                .json().get("preview");
        assertThat(secondPage.get("sampleRows")).hasSize(30);
    }

    @Test
    void previewFlagsValuesWithSurroundingSpaces() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String productCode = productWithFields("MW", "IRS", List.of("testCaseId", "remarks", "tradeId",
                "tradeDate", "maturityDate", "notional", "notionalCurrency", "fixedRate", "direction"));
        String csv = """
                _Remarks,Trade ID,Trade Date,Maturity Date,Notional,Notional Currency,Rate,Direction
                note,SPC-%s-1 ,2026-01-02,2031-01-02,1000,USD,0.03,BUY
                note,SPC-%s-2,2026-01-02,2031-01-02, 2000,USD,0.03,BUY
                """.formatted(suffix, suffix);
        var upload = api.upload("/api/uploads", "space_" + suffix + ".csv",
                csv.getBytes(StandardCharsets.UTF_8));
        String uploadId = upload.json().get("uploadId").asString();

        JsonNode preview = api.post("/api/uploads/" + uploadId + "/preview",
                api.toJson(Map.of("sheetIndex", 0, "productId", productCode))).json().get("preview");
        assertThat(preview.get("sampleRows").get(0).get("padded").toString()).contains("tradeId");
        assertThat(preview.get("sampleRows").get(1).get("padded").toString()).contains("notional");
        assertThat(preview.get("issues").toString()).contains("SURROUNDING_SPACE");
        // the stray space is only flagged, the imported value stays the text of the file
        var imported = api.post("/api/imports", api.toJson(Map.of(
                "uploadId", uploadId, "force", false,
                "sheets", List.of(Map.of("sheetIndex", 0, "productId", productCode)))));
        assertThat(imported.ok()).as(imported.body()).isTrue();
        assertThat(imported.json().get("status").asString()).isEqualTo("SUCCEEDED");
    }

    @Test
    void stopAtFirstErrorEndsTheImportAtTheBrokenRow() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String productCode = productWithFields("MW", "IRS", List.of("testCaseId", "remarks", "tradeId",
                "tradeDate", "maturityDate", "notional", "notionalCurrency", "fixedRate", "direction"));
        String csv = """
                Trade ID,Trade Date,Maturity Date,Notional,Notional Currency,Rate,Direction
                STOP-%s-1,2026-01-02,2031-01-02,1000,USD,0.03,BUY
                STOP-%s-2,2026-01-03,2031-01-03,not-a-number,USD,0.04,SELL
                STOP-%s-3,2026-01-04,2031-01-04,3000,USD,0.05,BUY
                """.formatted(suffix, suffix, suffix);

        JsonNode stopped = importSheet(csv, "stop_" + suffix + ".csv", productCode,
                Map.of("stopAtFirstError", true));
        assertThat(stopped.get("totalRows").asInt()).isEqualTo(1);
        assertThat(stopped.get("invalidRows").asInt()).isZero();
        assertThat(stopped.get("issues").toString())
                .contains("IMPORT_STOPPED")
                .contains("TYPE_MISMATCH");

        JsonNode continued = importSheet(csv, "stop2_" + suffix + ".csv", productCode,
                Map.of("stopAtFirstError", false));
        assertThat(continued.get("totalRows").asInt()).isEqualTo(3);
        assertThat(continued.get("invalidRows").asInt()).isEqualTo(1);
    }

    @Test
    void stopAtEmptyRowEndsTheImportAtTheBlankLine() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String productCode = productWithFields("MW", "IRS", List.of("testCaseId", "remarks", "tradeId",
                "tradeDate", "maturityDate", "notional", "notionalCurrency", "fixedRate", "direction"));
        String csv = """
                Trade ID,Trade Date,Maturity Date,Notional,Notional Currency,Rate,Direction
                BLANK-%s-1,2026-01-02,2031-01-02,1000,USD,0.03,BUY
                ,,,,,,
                BLANK-%s-2,2026-01-04,2031-01-04,3000,USD,0.05,BUY
                """.formatted(suffix, suffix);

        JsonNode stopped = importSheet(csv, "blank_" + suffix + ".csv", productCode,
                Map.of("stopAtEmptyRow", true));
        assertThat(stopped.get("totalRows").asInt()).isEqualTo(1);

        JsonNode continued = importSheet(csv, "blank2_" + suffix + ".csv", productCode,
                Map.of("stopAtEmptyRow", false));
        assertThat(continued.get("totalRows").asInt()).isEqualTo(2);
    }

    @Test
    void longProductNamesFitTheBatchAndCaseColumns() {
        // the product name is the label every batch and case row keeps
        String suffix = UUID.randomUUID().toString().substring(0, 6).toUpperCase(java.util.Locale.ROOT);
        String name = "LONG_" + suffix + "X".repeat(53);
        assertThat(name).hasSize(64);
        String productId = productWithFields("MW", "IRS", List.of("testCaseId", "remarks", "tradeId",
                "tradeDate", "maturityDate", "notional", "notionalCurrency", "fixedRate", "direction"), name);
        String csv = CSV_TEMPLATE.formatted("LONG-" + suffix, "LONG-" + suffix);

        JsonNode result = importSheet(csv, "long_" + suffix + ".csv", productId, Map.of());

        assertThat(result.get("batchCount").asInt()).isEqualTo(1);
        assertThat(result.get("totalRows").asInt()).isEqualTo(2);
        String batchId = result.get("batches").get(0).get("batchId").asString();
        assertThat(api.get("/api/batches/" + batchId).json().get("productName").asString())
                .isEqualTo(name);
        assertThat(api.get("/api/batches/" + batchId + "/cases").json().get("items").get(0)
                .get("productName").asString()).isEqualTo(name);
    }

    /** Uploads and imports the CSV with extra top level request flags, returning the import response. */
    private JsonNode importSheet(String csv, String fileName, String productCode, Map<String, Object> flags) {
        var upload = api.upload("/api/uploads", fileName, csv.getBytes(StandardCharsets.UTF_8));
        assertThat(upload.ok()).as(upload.body()).isTrue();
        Map<String, Object> payload = new java.util.LinkedHashMap<>(flags);
        payload.put("uploadId", upload.json().get("uploadId").asString());
        payload.put("force", false);
        payload.put("sheets", List.of(Map.of("sheetIndex", 0, "productId", productCode)));
        var imported = api.post("/api/imports", api.toJson(payload));
        assertThat(imported.ok()).as(imported.body()).isTrue();
        return imported.json();
    }

    @Test
    void taskListFiltersByCreationDateAndExposesTheSourcePath() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String productCode = productWithFields("MW", "IRS", List.of("testCaseId", "remarks", "tradeId",
                "tradeDate", "maturityDate", "notional", "notionalCurrency", "fixedRate", "direction"));
        String csv = CSV_TEMPLATE.formatted("PATH-" + suffix, "PATH-" + suffix);
        var upload = api.upload("/api/uploads", "path_" + suffix + ".csv", csv.getBytes(StandardCharsets.UTF_8));
        assertThat(upload.ok()).as(upload.body()).isTrue();
        var imported = api.post("/api/imports", api.toJson(Map.of(
                "uploadId", upload.json().get("uploadId").asString(), "force", false,
                "sheets", List.of(Map.of("sheetIndex", 0, "productId", productCode)))));
        assertThat(imported.ok()).as(imported.body()).isTrue();
        String taskId = imported.json().get("taskId").asString();

        String today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).toString();
        JsonNode todayPage = api.get("/api/tasks?q=" + taskId + "&from=" + today + "&to=" + today).json();
        assertThat(todayPage.get("total").asInt()).isEqualTo(1);
        JsonNode item = todayPage.get("items").get(0);
        assertThat(item.get("id").asString()).isEqualTo(taskId);
        assertThat(item.get("sourcePath").asString())
                .contains("/uploads/").contains(upload.json().get("uploadId").asString()).endsWith(".csv");
        assertThat(item.get("sourceExists").asBoolean()).isTrue();
        assertThat(item.get("baseProducts").toString()).contains("Interest Rate Swap");
        assertThat(item.get("name").asString()).isNotEmpty();

        String tomorrow = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).plusDays(1).toString();
        assertThat(api.get("/api/tasks?q=" + taskId + "&from=" + tomorrow).json().get("total").asInt())
                .as("a future start date excludes the task").isZero();

        // the product filter works on base products, so any derivative of IRS matches
        String irs = java.net.URLEncoder.encode(seedBaseName("IRS"), StandardCharsets.UTF_8);
        assertThat(api.get("/api/tasks?q=" + taskId + "&product=" + irs).json().get("total").asInt())
                .isEqualTo(1);
        String ois = java.net.URLEncoder.encode(seedBaseName("OIS"), StandardCharsets.UTF_8);
        assertThat(api.get("/api/tasks?q=" + taskId + "&product=" + ois).json().get("total").asInt()).isZero();

        // the free text search also matches the task name
        String taskName = item.get("name").asString();
        assertThat(api.get("/api/tasks?q=" + java.net.URLEncoder.encode(taskName, StandardCharsets.UTF_8))
                .json().get("total").asInt()).as("the task name is searchable").isGreaterThanOrEqualTo(1);
    }

    @Test
    void taskNameIsUniqueAndCanBeRenamed() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String productCode = productWithFields("MW", "IRS", List.of("testCaseId", "remarks", "tradeId",
                "tradeDate", "maturityDate", "notional", "notionalCurrency", "fixedRate", "direction"));
        String first = importCsv("name_a_" + suffix + ".csv", CSV_TEMPLATE.formatted("N1-" + suffix, "N1-" + suffix),
                productCode);
        String second = importCsv("name_b_" + suffix + ".csv", CSV_TEMPLATE.formatted("N2-" + suffix, "N2-" + suffix),
                productCode);
        String firstName = taskItem(first).get("name").asString();
        String secondName = taskItem(second).get("name").asString();
        assertThat(firstName).isNotBlank();
        assertThat(secondName).as("default names stay unique").isNotEqualTo(firstName);

        String unique = "Renamed " + suffix;
        assertThat(api.patch("/api/tasks/" + first + "/name", api.toJson(Map.of("name", "  " + unique + "  "))).ok())
                .isTrue();
        assertThat(taskItem(first).get("name").asString()).isEqualTo(unique);

        var duplicate = api.patch("/api/tasks/" + second + "/name", api.toJson(Map.of("name", unique)));
        assertThat(duplicate.status()).isEqualTo(409);
        assertThat(duplicate.json().get("code").asString()).isEqualTo("CONFLICT");

        var blank = api.patch("/api/tasks/" + second + "/name", api.toJson(Map.of("name", "   ")));
        assertThat(blank.status()).isEqualTo(400);

        var tooLong = api.patch("/api/tasks/" + second + "/name",
                api.toJson(Map.of("name", "x".repeat(257))));
        assertThat(tooLong.status()).isEqualTo(400);
    }

    @Test
    void taskListSortsByNameBatchCountAndCreationTime() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8).toLowerCase();
        List<String> keep = List.of("testCaseId", "remarks", "tradeId", "tradeDate", "maturityDate",
                "notional", "notionalCurrency", "fixedRate", "direction");
        String firstProduct = productWithFields("MW", "IRS", keep);
        String secondProduct = productWithFields("MW", "IRS", keep);
        String older = importCsv("sort_a_" + suffix + ".csv",
                CSV_TEMPLATE.formatted("SA-" + suffix, "SA-" + suffix), firstProduct);
        // created_at is stored per second, so keep the two tasks in different seconds
        Thread.sleep(1100);
        String newer = importCsvWithTwoBatches("sort_b_" + suffix + ".csv",
                CSV_TEMPLATE.formatted("SB-" + suffix, "SB-" + suffix), firstProduct, secondProduct);
        rename(older, "Sort-" + suffix + "-a");
        rename(newer, "Sort-" + suffix + "-z");
        String q = "Sort-" + suffix;

        assertThat(taskItem(newer).get("batchCount").asInt()).as("one batch per submitted sheet").isEqualTo(2);

        assertThat(taskIds("/api/tasks?q=" + q + "&sort=created_asc"))
                .as("ascending creation time").containsExactly(older, newer);
        assertThat(taskIds("/api/tasks?q=" + q + "&sort=created_desc")).containsExactly(newer, older);
        assertThat(taskIds("/api/tasks?q=" + q)).as("the default order is newest first")
                .containsExactly(newer, older);

        assertThat(taskIds("/api/tasks?q=" + q + "&sort=name_asc")).containsExactly(older, newer);
        assertThat(taskIds("/api/tasks?q=" + q + "&sort=name_desc")).containsExactly(newer, older);

        assertThat(taskIds("/api/tasks?q=" + q + "&sort=batches_asc")).containsExactly(older, newer);
        assertThat(taskIds("/api/tasks?q=" + q + "&sort=batches_desc")).containsExactly(newer, older);
    }

    private void rename(String taskId, String name) {
        var response = api.patch("/api/tasks/" + taskId + "/name", api.toJson(Map.of("name", name)));
        assertThat(response.ok()).as(response.body()).isTrue();
    }

    private List<String> taskIds(String path) {
        JsonNode page = api.get(path).json();
        List<String> ids = new java.util.ArrayList<>();
        page.get("items").forEach(item -> ids.add(item.get("id").asString()));
        return ids;
    }

    private String importCsvWithTwoBatches(String fileName, String csv, String firstProduct,
            String secondProduct) {
        var upload = api.upload("/api/uploads", fileName, csv.getBytes(StandardCharsets.UTF_8));
        assertThat(upload.ok()).as(upload.body()).isTrue();
        var imported = api.post("/api/imports", api.toJson(Map.of(
                "uploadId", upload.json().get("uploadId").asString(), "force", false,
                "sheets", List.of(Map.of("sheetIndex", 0, "productId", firstProduct),
                        Map.of("sheetIndex", 0, "productId", secondProduct)))));
        assertThat(imported.ok()).as(imported.body()).isTrue();
        return imported.json().get("taskId").asString();
    }

    private JsonNode taskItem(String taskId) {
        JsonNode page = api.get("/api/tasks?q=" + taskId).json();
        assertThat(page.get("total").asInt()).isEqualTo(1);
        return page.get("items").get(0);
    }

    private String importCsv(String fileName, String csv, String productCode) {
        var upload = api.upload("/api/uploads", fileName, csv.getBytes(StandardCharsets.UTF_8));
        assertThat(upload.ok()).as(upload.body()).isTrue();
        var imported = api.post("/api/imports", api.toJson(Map.of(
                "uploadId", upload.json().get("uploadId").asString(), "force", false,
                "sheets", List.of(Map.of("sheetIndex", 0, "productId", productCode)))));
        assertThat(imported.ok()).as(imported.body()).isTrue();
        return imported.json().get("taskId").asString();
    }

    @Test
    void importsIntoAnExistingTaskWhenANameIsGiven() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String productCode = productWithFields("MW", "IRS", List.of("testCaseId", "remarks", "tradeId",
                "tradeDate", "maturityDate", "notional", "notionalCurrency", "fixedRate", "direction"));
        String taskName = "合并任务 " + suffix;

        // the requested name is used for the task created by the first import
        JsonNode first = importNamed("join_a_" + suffix, "JTA-" + suffix, productCode, taskName);
        assertThat(first.get("status").asString()).isEqualTo("SUCCEEDED");
        assertThat(first.get("joined").asBoolean()).isFalse();
        assertThat(first.get("taskName").asString()).isEqualTo(taskName);
        String taskId = first.get("taskId").asString();

        JsonNode taskAfterFirst = api.get("/api/tasks/" + taskId).json().get("task");
        assertThat(taskAfterFirst.get("name").asString()).isEqualTo(taskName);
        assertThat(taskAfterFirst.get("batchCount").asInt()).isEqualTo(1);
        int rowsAfterFirst = taskAfterFirst.get("totalRows").asInt();

        // the second import with the same name appends to that task instead of creating a new one
        JsonNode second = importNamed("join_b_" + suffix, "JTB-" + suffix, productCode, taskName);
        assertThat(second.get("status").asString()).isEqualTo("SUCCEEDED");
        assertThat(second.get("joined").asBoolean()).isTrue();
        assertThat(second.get("taskId").asString()).isEqualTo(taskId);

        JsonNode taskAfterSecond = api.get("/api/tasks/" + taskId).json().get("task");
        assertThat(taskAfterSecond.get("batchCount").asInt()).isEqualTo(2);
        assertThat(taskAfterSecond.get("totalRows").asInt()).isEqualTo(rowsAfterFirst * 2);
        // appending must not leave the task behind in RUNNING: it keeps a real, final status
        assertThat(taskAfterSecond.get("status").asString()).isEqualTo("SUCCEEDED");
        assertThat(taskAfterSecond.get("finishedAt").asString()).isNotBlank();
        assertThat(api.get("/api/tasks/" + taskId).json().get("batches")).hasSize(2);
        assertThat(api.get("/api/tasks?q=" + URLEncoder.encode(taskName, StandardCharsets.UTF_8))
                .json().get("total").asInt()).isEqualTo(1);

        // a task id works as well and resolves to the same task
        JsonNode byId = importNamed("join_d_" + suffix, "JTD-" + suffix, productCode, taskId);
        assertThat(byId.get("joined").asBoolean()).isTrue();
        assertThat(byId.get("taskId").asString()).isEqualTo(taskId);
        assertThat(byId.get("taskName").asString()).isEqualTo(taskName);
        assertThat(api.get("/api/tasks/" + taskId).json().get("task").get("batchCount").asInt()).isEqualTo(3);

        // an unknown id is reported instead of being turned into a task name
        var unknownUpload = upload("join_e_" + suffix, "JTE-" + suffix, productCode);
        var unknown = api.post("/api/imports", api.toJson(Map.of(
                "uploadId", unknownUpload, "force", false,
                "taskName", "00000000-0000-0000-0000-000000000000",
                "sheets", List.of(Map.of("sheetIndex", 0, "productId", productCode)))));
        assertThat(unknown.status()).isEqualTo(404);

        // deleting a task removes it for good, so its name is free again
        api.delete("/api/tasks/" + taskId);
        assertThat(api.get("/api/tasks/" + taskId).status()).isEqualTo(404);
        var uploadId = upload("join_c_" + suffix, "JTC-" + suffix, productCode);
        var reused = api.post("/api/imports", api.toJson(Map.of(
                "uploadId", uploadId, "force", true, "taskName", taskName,
                "sheets", List.of(Map.of("sheetIndex", 0, "productId", productCode)))));
        assertThat(reused.ok()).as(reused.body()).isTrue();
        assertThat(reused.json().get("joined").asBoolean()).isFalse();
        assertThat(reused.json().get("taskId").asString()).isNotEqualTo(taskId);
        api.delete("/api/tasks/" + reused.json().get("taskId").asString());
    }

    @Test
    void aSuccessfulAppendClearsTheFailureSummaryOfItsTask() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String productCode = productWithFields("MW", "IRS", List.of("testCaseId", "remarks", "tradeId",
                "tradeDate", "maturityDate", "notional", "notionalCurrency", "fixedRate", "direction"));
        String taskName = "重试任务 " + suffix;

        // a sheet whose headers match no field fails without creating a batch
        var blockedUpload = api.upload("/api/uploads", "retry_blocked_" + suffix + ".csv",
                "Alpha,Beta\r\n1,2\r\n".getBytes(StandardCharsets.UTF_8));
        var blocked = api.post("/api/imports", api.toJson(Map.of(
                "uploadId", blockedUpload.json().get("uploadId").asString(), "force", false,
                "taskName", taskName,
                "sheets", List.of(Map.of("sheetIndex", 0, "productId", productCode)))));
        assertThat(blocked.ok()).as(blocked.body()).isTrue();
        assertThat(blocked.json().get("status").asString()).isEqualTo("FAILED");
        String taskId = blocked.json().get("taskId").asString();
        JsonNode failed = api.get("/api/tasks/" + taskId).json().get("task");
        assertThat(failed.get("status").asString()).isEqualTo("FAILED");
        assertThat(failed.get("message").asString()).contains("No sheet could be imported");
        assertThat(api.get("/api/tasks/" + taskId).json().get("issues")).as(blocked.body()).isNotEmpty();

        // importing under the same name appends to that task; the failure summary must not survive
        JsonNode joined = importNamed("retry_" + suffix, "RT-" + suffix, productCode, taskName);
        assertThat(joined.get("joined").asBoolean()).isTrue();
        assertThat(joined.get("taskId").asString()).isEqualTo(taskId);
        JsonNode taskDetail = api.get("/api/tasks/" + taskId).json();
        JsonNode task = taskDetail.get("task");
        assertThat(task.get("status").asString()).isEqualTo("SUCCEEDED");
        assertThat(task.get("batchCount").asInt()).isEqualTo(1);
        JsonNode message = task.path("message");
        assertThat(message.isNull() || message.isMissingNode()).as(message.toString()).isTrue();
        // the problem list follows the status: a clean task keeps no stale error of the failed attempt
        assertThat(taskDetail.get("issues")).isEmpty();
        api.delete("/api/tasks/" + taskId);
    }

    /** Imports the CSV under the given task name and returns the import response. */
    private JsonNode importNamed(String fileName, String tradeId, String productCode, String taskName) {
        var imported = api.post("/api/imports", api.toJson(Map.of(
                "uploadId", upload(fileName, tradeId, productCode), "force", false, "taskName", taskName,
                "sheets", List.of(Map.of("sheetIndex", 0, "productId", productCode)))));
        assertThat(imported.ok()).as(imported.body()).isTrue();
        return imported.json();
    }

    private String upload(String fileName, String tradeId, String productCode) {
        String csv = CSV_TEMPLATE.formatted(tradeId, tradeId);
        var upload = api.upload("/api/uploads", fileName + ".csv", csv.getBytes(StandardCharsets.UTF_8));
        assertThat(upload.ok()).as(upload.body()).isTrue();
        String uploadId = upload.json().get("uploadId").asString();
        assertThat(api.post("/api/uploads/" + uploadId + "/preview",
                api.toJson(Map.of("sheetIndex", 0, "productId", productCode))).ok()).isTrue();
        return uploadId;
    }

    @Test
    void invalidParamsReturnProblemDetail() {
        var response = api.post("/api/uploads/00000000-0000-0000-0000-000000000000/preview",
                api.toJson(Map.of("sheetIndex", 0)));
        assertThat(response.status()).isEqualTo(404);
        assertThat(response.json().get("code").asString()).isEqualTo("NOT_FOUND");
    }

    @Test
    void deletingTaskCascades() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String csv = CSV_TEMPLATE.formatted("DEL-" + suffix, "DEL-" + suffix);
        String productCode = productWithFields("MW", "IRS", List.of("testCaseId", "remarks", "tradeId", "tradeDate", "maturityDate",
                "notional", "notionalCurrency", "fixedRate", "direction"));
        var upload = api.upload("/api/uploads", "del_" + suffix + ".csv", csv.getBytes(StandardCharsets.UTF_8));
        String uploadId = upload.json().get("uploadId").asString();
        var importResponse = api.post("/api/imports", api.toJson(Map.of(
                "uploadId", uploadId,
                "force", false,
                "sheets", List.of(Map.of("sheetIndex", 0, "productId", productCode)))));
        assertThat(importResponse.ok()).as(importResponse.body()).isTrue();
        String batchId = importResponse.json().get("batches").get(0).get("batchId").asString();
        String taskId = importResponse.json().get("taskId").asString();

        var delete = api.delete("/api/tasks/" + taskId);
        assertThat(delete.ok()).as(delete.body()).isTrue();
        assertThat(api.get("/api/tasks/" + taskId).status()).isEqualTo(404);
        assertThat(api.get("/api/batches/" + batchId).status()).isEqualTo(404);
    }

    /** Lower case hex MD5 of the given bytes. */    private static String md5(byte[] content) {
        try {
            return java.util.HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("MD5").digest(content));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
