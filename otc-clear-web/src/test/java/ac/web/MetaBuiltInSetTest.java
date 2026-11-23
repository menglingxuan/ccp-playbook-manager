package ac.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * Only the dictionaries the application itself needs are built in.
 *
 * <p>{@code VALUE_TYPE} and {@code FIELD_ROLE} map to the internal enums and stay protected;
 * {@code FIELD_TAG} and {@code CONV_METHOD} were created as sample data by the first seed, so the user
 * may maintain them like any other set. Removing a value that a field still references must stay
 * impossible, otherwise the field would carry a dangling code.
 */
class MetaBuiltInSetTest extends AbstractIntegrationTest {

    private JsonNode setOf(String key) {
        String id = seedSetId(key);
        for (JsonNode entry : api.get("/api/meta/sets").json()) {
            if (id.equals(entry.get("set").get("id").asString())) {
                return entry.get("set");
            }
        }
        throw new IllegalStateException("Meta set " + key + " not found");
    }

    @Test
    void sampleDictionariesAreNotBuiltIn() {
        // the value types and the field roles are system sets: maintained by the application
        assertThat(setOf("VALUE_TYPE").get("type").asString()).isEqualTo("SYSTEM");
        assertThat(setOf("FIELD_ROLE").get("type").asString()).isEqualTo("SYSTEM");
        assertThat(setOf("VALUE_TYPE").get("name").asString()).isEqualTo("$FIELD_VALUE_TYPE");
        assertThat(setOf("FIELD_ROLE").get("name").asString()).isEqualTo("$FIELD_ROLE_TYPE");
        // sample data of the templates: editable and deletable like a user created set
        assertThat(setOf("FIELD_TAG").get("builtIn").asBoolean()).isFalse();
        assertThat(setOf("CONV_METHOD").get("builtIn").asBoolean()).isFalse();
        assertThat(setOf("FIELD_TAG").get("type").asString()).isEqualTo("VALUE");
    }

    @Test
    void systemSetsAreReadOnlyAndNeverReferenced() {
        String suffix = UUID.randomUUID().toString().substring(0, 6).toUpperCase();
        String systemSet = seedSetId("VALUE_TYPE");
        // the set cannot be renamed, retyped or deleted
        assertThat(api.patch("/api/meta/sets/" + systemSet, api.toJson(Map.of("name", "$FIELD_VALUE_TYPE",
                "description", "x", "sortOrder", 1, "type", "VALUE"))).status()).isEqualTo(409);
        assertThat(api.delete("/api/meta/sets/" + systemSet).status()).isEqualTo(400);
        // and its values cannot be added, edited or removed
        assertThat(api.post("/api/meta/sets/" + systemSet + "/items", api.toJson(Map.of("label", "X")))
                .status()).isEqualTo(409);
        assertThat(api.patch("/api/meta/sets/" + systemSet + "/items/" + valueType("TEXT"),
                api.toJson(Map.of("label", "Text"))).status()).isEqualTo(409);
        assertThat(api.delete("/api/meta/sets/" + systemSet + "/items/" + valueType("TEXT")).status())
                .isEqualTo(409);
        // the type is not user selectable and the system set cannot be referenced
        assertThat(api.post("/api/meta/sets", api.toJson(Map.of("name", "SYS_TRY_" + suffix, "type", "SYSTEM")))
                .status()).isEqualTo(400);
        String valueSet = createMetaSet(Map.of("name", "REFS_SYS_" + suffix));
        assertThat(api.post("/api/meta/sets/" + valueSet + "/items", api.toJson(Map.of(
                "label", "Ref", "refSetId", systemSet))).status()).isEqualTo(400);
        assertThat(api.delete("/api/meta/sets/" + valueSet).ok()).isTrue();
    }

    @Test
    void targetDictionariesCanBeEdited() {
        // renaming is allowed now, so the sample sets are ordinary data
        var renamed = api.patch("/api/meta/sets/" + seedSetId("FIELD_TAG"), api.toJson(Map.of("name", "FIELD_TAG_CUSTOM",
                "description", "用于分类与检索的标签", "sortOrder", 3, "type", "VALUE")));
        assertThat(renamed.ok()).as(renamed.body()).isTrue();
        assertThat(setOf("FIELD_TAG").get("name").asString()).isEqualTo("FIELD_TAG_CUSTOM");
        api.patch("/api/meta/sets/" + seedSetId("FIELD_TAG"), api.toJson(Map.of("name", "FIELD_TAG",
                "description", "用于分类与检索的标签", "sortOrder", 3, "type", "VALUE")));
    }

    @Test
    void valueInUseCannotBeRemoved() {
        // the seeded fields carry the CLEARING tag, so its definition is still referenced
        var deleteUsedTag = api.delete("/api/meta/sets/" + seedSetId("FIELD_TAG") + "/items/" + tagIds("CLEARING").get(0));
        assertThat(deleteUsedTag.status()).isEqualTo(409);
        assertThat(deleteUsedTag.body()).contains("field definition");

        // a tag nothing uses can be removed, and the same goes for its set once it is empty of usage
        String temporary = createMetaItem(seedSetId("FIELD_TAG"), Map.of("label", "Temporary", "sortOrder", 90));
        assertThat(api.delete("/api/meta/sets/" + seedSetId("FIELD_TAG") + "/items/" + temporary).ok()).isTrue();

        // the set itself is referenced by those tags, so the whole dictionary stays
        assertThat(api.delete("/api/meta/sets/" + seedSetId("FIELD_TAG")).status()).isEqualTo(409);
        // a dictionary stays while a value of another set references it
        String referenceHolder = createMetaSet(Map.of("name", "REFERS_CONV_" + UUID.randomUUID().toString()
                .substring(0, 6).toUpperCase()));
        String referenceItem = createMetaItem(referenceHolder, Map.of("label", "Ref",
                "refSetId", seedSetId("CONV_METHOD"), "sortOrder", 1));
        assertThat(api.delete("/api/meta/sets/" + seedSetId("CONV_METHOD")).status()).isEqualTo(409);
        assertThat(api.delete("/api/meta/sets/" + referenceHolder + "/items/" + referenceItem).ok()).isTrue();
        assertThat(api.delete("/api/meta/sets/" + referenceHolder).ok()).isTrue();
    }

    @Test
    void deletingAFreeSetIsPossible() {
        String suffix = UUID.randomUUID().toString().substring(0, 6).toUpperCase();
        String code = createMetaSet(Map.of("name", "FREE_SET_" + suffix, "type", "VALUE"));
        String item = createMetaItem(code, Map.of("label", "Value A", "sortOrder", 1));

        assertThat(api.delete("/api/meta/sets/" + code + "/items/" + item).ok()).isTrue();
        assertThat(api.delete("/api/meta/sets/" + code).ok()).isTrue();
        assertThat(api.get("/api/meta/sets/" + code + "/items").status()).isEqualTo(404);
    }

    @Test
    void tagsStaySelectableForTheFieldEditor() {
        // the tag dictionary still feeds the field editor, it is just no longer protected
        JsonNode options = api.get("/api/meta/options").json();
        List<String> tagIds = options.get("tags").valueStream()
                .map(node -> node.get("id").asString()).toList();
        assertThat(tagIds).containsAll(tagIds("CLEARING", "REPORT"));
        assertThat(api.get("/api/meta/sets/" + seedSetId("FIELD_TAG") + "/items").ok()).isTrue();
    }
}
