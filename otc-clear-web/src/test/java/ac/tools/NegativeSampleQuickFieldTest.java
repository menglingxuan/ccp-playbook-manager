package ac.tools;

import static org.assertj.core.api.Assertions.assertThat;

import ac.web.AbstractIntegrationTest;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;

/**
 * Reads the negative samples through the quick field dialog, which is what they exist for: the blank
 * column names and the missing header row are exactly the two read options of the dialog.
 */
class NegativeSampleQuickFieldTest extends AbstractIntegrationTest {

    @TempDir
    Path directory;

    @AfterEach
    void removeCreatedBaseProducts() {
        for (JsonNode group : api.get("/api/catalog").json()) {
            String groupName = group.get("name").asString();
            if (!"CFETS".equals(groupName) && !"MW".equals(groupName)) {
                continue;
            }
            for (JsonNode base : group.get("baseProducts")) {
                if (base.get("name").asString().startsWith("Negative sample ")) {
                    api.delete("/api/catalog/base-products/" + base.get("id").asString());
                }
            }
        }
    }

    private String newBaseProduct() {
        String name = "Negative sample " + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
        return createBaseProduct("CFETS", Map.of("name", name)).get("id").asString();
    }

    private static Map<String, String> options(String... pairs) {
        Map<String, String> options = new LinkedHashMap<>();
        for (int index = 0; index < pairs.length; index += 2) {
            options.put(pairs[index], pairs[index + 1]);
        }
        return options;
    }

    private JsonNode inspect(String baseId, String fileName, byte[] content,
            Map<String, String> options) {
        var response = api.upload("/api/catalog/base-products/" + baseId + "/fields/inspect",
                fileName, content, options);
        assertThat(response.ok()).as(response.body()).isTrue();
        return response.json();
    }

    private static List<String> headers(JsonNode analysis) {
        List<String> headers = new ArrayList<>();
        for (JsonNode column : analysis.get("columns")) {
            headers.add(column.get("header").asString());
        }
        return headers;
    }

    private static List<String> blankStates(JsonNode analysis) {
        List<String> states = new ArrayList<>();
        for (JsonNode column : analysis.get("previewColumns")) {
            states.add(column.get("blankState").asString());
        }
        return states;
    }

    @Test
    void theEmptyColumnCsvTurnsItsBlankNamesIntoNumberedFields() throws IOException {
        NegativeSampleGenerator.generate(directory);
        byte[] content = Files.readAllBytes(directory.resolve(NegativeSampleGenerator.EMPTY_COLS_CSV));
        String baseId = newBaseProduct();

        // ignored by default: only the four named columns become fields, the preview keeps all eight
        JsonNode ignored = inspect(baseId, NegativeSampleGenerator.EMPTY_COLS_CSV, content, Map.of());
        assertThat(ignored.get("totalRows").asInt())
                .isEqualTo(NegativeSampleGenerator.EMPTY_COLS_CSV_ROWS);
        assertThat(headers(ignored)).containsExactly("Trade Id", "Counterparty", "Notional", "Comment");
        assertThat(blankStates(ignored)).containsExactly(
                "IGNORED", "NONE", "NONE", "IGNORED", "NONE", "IGNORED", "NONE", "IGNORED");
        assertThat(ignored.get("rows").get(0)).hasSize(8);
        assertThat(ignored.get("rows").get(0).get(0).asString()).isEqualTo("REF-0001");

        // a delimited file accepts a blank name at every position, leading and trailing included
        JsonNode kept = inspect(baseId, NegativeSampleGenerator.EMPTY_COLS_CSV, content,
                options("ignoreBlankColumns", "false"));
        assertThat(headers(kept)).containsExactly("$col1", "Trade Id", "Counterparty", "$col4",
                "Notional", "$col6", "Comment", "$col8");
        assertThat(blankStates(kept)).containsExactly(
                "RECOGNIZED", "NONE", "NONE", "RECOGNIZED", "NONE", "RECOGNIZED", "NONE", "RECOGNIZED");
        assertThat(kept.get("rows").get(0).get(7).asString()).isEqualTo("TAG-0001");

        // every seventh row has no comment, so the comment column comes out optional
        JsonNode comment = kept.get("columns").get(6);
        assertThat(comment.get("header").asString()).isEqualTo("Comment");
        assertThat(comment.get("emptyCount").asInt()).isEqualTo(4);
        assertThat(comment.get("required").asBoolean()).isFalse();
    }

    @Test
    void theNoHeaderCsvNeedsTheHeaderOptionOffToNumberItsColumns() throws IOException {
        NegativeSampleGenerator.generate(directory);
        byte[] content = Files.readAllBytes(directory.resolve(NegativeSampleGenerator.NO_HEADERS_CSV));
        String baseId = newBaseProduct();

        // with headers on the first data row becomes the column names — the case the file documents
        JsonNode named = inspect(baseId, NegativeSampleGenerator.NO_HEADERS_CSV, content, Map.of());
        assertThat(headers(named)).containsExactly("NEG-N-2026-1001", "2026-01-05", "2", "ACME",
                "1002500");
        assertThat(named.get("totalRows").asInt())
                .isEqualTo(NegativeSampleGenerator.NO_HEADERS_CSV_ROWS - 1);

        // with headers off every column is numbered and every row counts as data
        JsonNode numbered = inspect(baseId, NegativeSampleGenerator.NO_HEADERS_CSV, content,
                options("headerRow", "0"));
        assertThat(named.get("headerRow").asInt()).isEqualTo(1);
        assertThat(numbered.get("headerRow").asInt()).isEqualTo(0);
        assertThat(numbered.get("dataStartRow").asInt()).isEqualTo(1);
        assertThat(numbered.get("totalRows").asInt())
                .isEqualTo(NegativeSampleGenerator.NO_HEADERS_CSV_ROWS);
        assertThat(headers(numbered)).containsExactly("$col1", "$col2", "$col3", "$col4", "$col5");
        assertThat(numbered.get("rows").get(0).get(0).asString()).isEqualTo("NEG-N-2026-1001");
    }

    @Test
    void theWorkbookSheetsCoverBothNegativeShapes() throws IOException {
        NegativeSampleGenerator.generate(directory);
        byte[] content = Files.readAllBytes(directory.resolve(NegativeSampleGenerator.WORKBOOK_FILE));
        String baseId = newBaseProduct();

        // sheet 0 (`empty_cols`): a workbook only recognises blank names in the middle of the range
        JsonNode empty = inspect(baseId, NegativeSampleGenerator.WORKBOOK_FILE, content,
                options("sheetIndex", "0", "ignoreBlankColumns", "false"));
        assertThat(empty.get("sheetName").asString())
                .isEqualTo(NegativeSampleGenerator.EMPTY_COLS_SHEET);
        assertThat(empty.get("totalRows").asInt())
                .isEqualTo(NegativeSampleGenerator.EMPTY_COLS_SHEET_ROWS);
        assertThat(headers(empty)).containsExactly("Trade Id", "Counterparty", "$col4", "Notional",
                "$col6", "Comment");

        // the leading blank name is inside the range but stays ignored: a workbook needs a name in
        // its first column, and its range ends at the header row — so the trailing blank name, which
        // has no header cell at all, never enters the range, even when the end column asks for it
        JsonNode header = inspect(baseId, NegativeSampleGenerator.WORKBOOK_FILE, content,
                options("sheetIndex", "0", "ignoreBlankColumns", "false"));
        assertThat(blankStates(header)).containsExactly(
                "IGNORED", "NONE", "NONE", "RECOGNIZED", "NONE", "RECOGNIZED", "NONE");
        JsonNode wide = inspect(baseId, NegativeSampleGenerator.WORKBOOK_FILE, content,
                options("sheetIndex", "0", "endColumn", "8", "ignoreBlankColumns", "false"));
        assertThat(blankStates(wide)).hasSize(7);
        assertThat(headers(wide)).containsExactly("Trade Id", "Counterparty", "$col4", "Notional",
                "$col6", "Comment");

        // sheet 1 (`no_headers`): every column is numbered and every row counts as data
        JsonNode numbered = inspect(baseId, NegativeSampleGenerator.WORKBOOK_FILE, content,
                options("sheetIndex", "1", "headerRow", "0"));
        assertThat(numbered.get("sheetName").asString())
                .isEqualTo(NegativeSampleGenerator.NO_HEADERS_SHEET);
        assertThat(numbered.get("totalRows").asInt())
                .isEqualTo(NegativeSampleGenerator.NO_HEADERS_SHEET_ROWS);
        assertThat(headers(numbered)).containsExactly("$col1", "$col2", "$col3", "$col4", "$col5");
        assertThat(numbered.get("rows").get(0).get(0).asString()).isEqualTo("NEG-N-2026-1001");
    }
}
