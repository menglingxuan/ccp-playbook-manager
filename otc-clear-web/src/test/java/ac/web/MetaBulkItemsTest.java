package ac.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * Batch add of members: one pasted line per member, the names the set already holds are skipped.
 *
 * <p>The paste is forgiving on purpose — a blank line, a repeated line or a name that already exists is
 * reported instead of failing the request, so a user can paste a list right out of a document. Sets
 * whose members carry a content (formulas, rules, formats) are refused: a name alone cannot fill them.
 */
class MetaBulkItemsTest extends AbstractIntegrationTest {

    private static String suffix() {
        return UUID.randomUUID().toString().substring(0, 6).toUpperCase();
    }

    private JsonNode sets() {
        return api.get("/api/meta/sets").json();
    }

    private List<String> labelsOf(String setId) {
        List<String> labels = new ArrayList<>();
        api.get("/api/meta/sets/" + setId + "/items").json()
                .forEach(item -> labels.add(item.get("label").asString()));
        return labels;
    }

    @Test
    void pastedLinesBecomeMembersAndExistingNamesAreSkipped() {
        String setId = createMetaSet(Map.of("name", "BULK_" + suffix(), "type", "VALUE"));
        createMetaItem(setId, Map.of("label", "CASH"));

        // the paste carries a blank line, a stray space, a repeated line and a name that already exists
        String text = "CASH\n  LOAN  \n\nNOTE\nloan\n";
        var added = api.post("/api/meta/sets/" + setId + "/items/batch", api.toJson(Map.of("text", text)));
        assertThat(added.ok()).as(added.body()).isTrue();
        assertThat(labels(added.json().get("created"))).containsExactly("LOAN", "NOTE");
        assertThat(labels(added.json().get("skipped"))).containsExactly("CASH", "loan");

        // the new members are appended in pasted order, after the one that was already there
        assertThat(labelsOf(setId)).containsExactly("CASH", "LOAN", "NOTE");
        JsonNode items = api.get("/api/meta/sets/" + setId + "/items").json();
        assertThat(items.get(1).get("sortOrder").asInt()).isEqualTo(2);
        assertThat(items.get(2).get("sortOrder").asInt()).isEqualTo(3);
        assertThat(items.get(1).get("enabled").asBoolean()).isTrue();

        // pasting the same text again adds nothing and reports every line as skipped
        var again = api.post("/api/meta/sets/" + setId + "/items/batch", api.toJson(Map.of("text", text)));
        assertThat(again.ok()).as(again.body()).isTrue();
        assertThat(again.json().get("created")).isEmpty();
        assertThat(again.json().get("skipped")).hasSize(4);
        assertThat(labelsOf(setId)).containsExactly("CASH", "LOAN", "NOTE");
    }

    @Test
    void tagSetsTakeABatchWhileContentSetsAndSystemSetsDoNot() {
        String tagSet = createMetaSet(Map.of("name", "BULKTAG_" + suffix(), "type", "TAG"));
        var tagAdded = api.post("/api/meta/sets/" + tagSet + "/items/batch",
                api.toJson(Map.of("text", "OPS\nFINANCE")));
        assertThat(tagAdded.ok()).as(tagAdded.body()).isTrue();
        assertThat(labelsOf(tagSet)).containsExactly("OPS", "FINANCE");

        String formulaSet = createMetaSet(Map.of("name", "BULKF_" + suffix(), "type", "FORMULA"));
        var formulaAdded = api.post("/api/meta/sets/" + formulaSet + "/items/batch",
                api.toJson(Map.of("text", "DOUBLE")));
        assertThat(formulaAdded.status()).isEqualTo(400);

        // the value type dictionary is maintained by the application, like the other system sets
        var systemAdded = api.post("/api/meta/sets/" + seedSetId("VALUE_TYPE") + "/items/batch",
                api.toJson(Map.of("text", "EXTRA")));
        assertThat(systemAdded.status()).isEqualTo(409);
    }

    @Test
    void emptyPasteAndOversizedPasteAreRejected() {
        String setId = createMetaSet(Map.of("name", "BULKE_" + suffix(), "type", "VALUE"));

        assertThat(api.post("/api/meta/sets/" + setId + "/items/batch",
                api.toJson(Map.of("text", "   \n\n"))).status()).isEqualTo(400);

        StringBuilder many = new StringBuilder();
        for (int i = 1; i <= 501; i++) {
            many.append("M").append(i).append('\n');
        }
        var oversized = api.post("/api/meta/sets/" + setId + "/items/batch",
                api.toJson(Map.of("text", many.toString())));
        assertThat(oversized.status()).isEqualTo(413);
        assertThat(labelsOf(setId)).isEmpty();
    }

    private static List<String> labels(JsonNode array) {
        List<String> labels = new ArrayList<>();
        array.forEach(node -> labels.add(node.asString()));
        return labels;
    }
}
