package ac.web;

import static org.assertj.core.api.Assertions.assertThat;

import ac.core.service.meta.RequiredMeta;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * A member may only reference a custom dictionary, and the custom dictionaries must stay acyclic.
 *
 * <p>The system and built-in dictionaries are composed into the product schema by the application, so
 * pointing a member at them would tie user data to an internal structure; and two dictionaries that
 * reference each other would make the enumeration unresolvable.
 */
class MetaReferenceTest extends AbstractIntegrationTest {

    private static String unique(String prefix) {
        return prefix + "_" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
    }

    /** Removes the dictionaries a test created, members first so their references are released. */
    private void drop(String... setIds) {
        for (int index = setIds.length - 1; index >= 0; index--) {
            String setId = setIds[index];
            for (var entry : api.get("/api/meta/sets").json()) {
                if (!setId.equals(entry.get("set").get("id").asString())) {
                    continue;
                }
                for (var item : entry.get("items")) {
                    api.delete("/api/meta/sets/" + setId + "/items/" + item.get("id").asString());
                }
            }
            api.delete("/api/meta/sets/" + setId);
        }
    }

    @Test
    void systemAndBuiltInSetsCannotBeReferenced() {
        String holder = createMetaSet(Map.of("name", unique("REF_HOLDER"), "type", "VALUE"));
        // system dictionaries: value types, field roles and the value format dictionary
        for (String fixed : new String[] {RequiredMeta.VALUE_TYPE_SET_ID, RequiredMeta.FIELD_ROLE_SET_ID,
            RequiredMeta.VALUE_FORMAT_SET_ID}) {
            assertThat(api.post("/api/meta/sets/" + holder + "/items", api.toJson(Map.of(
                    "label", unique("Sys"), "refSetId", fixed))).status()).isEqualTo(400);
        }
        // built-in dictionaries: the value type extension and the product group list
        for (String fixed : new String[] {RequiredMeta.FIELD_VALUE_TYPE_SET_ID,
            RequiredMeta.BASE_PRODUCT_GROUP_SET_ID}) {
            assertThat(api.post("/api/meta/sets/" + holder + "/items", api.toJson(Map.of(
                    "label", unique("Built"), "refSetId", fixed))).status()).isEqualTo(400);
        }
        drop(holder);
    }

    @Test
    void onlyASetOfTheSameKindCanBeReferenced() {
        String valueSet = createMetaSet(Map.of("name", unique("REF_VALUE"), "type", "VALUE"));
        String otherValueSet = createMetaSet(Map.of("name", unique("REF_VALUE2"), "type", "VALUE"));
        String tagSet = createMetaSet(Map.of("name", unique("REF_TAG"), "type", "TAG"));
        String ruleSet = createMetaSet(Map.of("name", unique("REF_RULE"), "type", "VALIDATION"));
        String otherRuleSet = createMetaSet(Map.of("name", unique("REF_RULE2"), "type", "VALIDATION"));

        // a value member cannot point at a tag or a rule dictionary
        for (String other : new String[] {tagSet, ruleSet}) {
            var wrongKind = api.post("/api/meta/sets/" + valueSet + "/items", api.toJson(Map.of(
                    "label", unique("Wrong"), "refSetId", other)));
            assertThat(wrongKind.status()).isEqualTo(400);
            assertThat(wrongKind.body()).contains("same kind");
        }
        // and a rule member cannot point at a value dictionary
        assertThat(api.post("/api/meta/sets/" + ruleSet + "/items", api.toJson(Map.of(
                "label", unique("Rule"), "content", "^[A-Z]+$", "ruleType", "REGEX",
                "refSetId", valueSet))).status()).isEqualTo(400);

        // the same kind is accepted on both sides
        assertThat(createMetaItem(valueSet, Map.of("label", "ToValue", "refSetId", otherValueSet)))
                .isNotBlank();
        assertThat(createMetaItem(ruleSet, Map.of("label", "ToRule", "content", "^[A-Z]+$",
                "ruleType", "REGEX", "refSetId", otherRuleSet))).isNotBlank();

        drop(valueSet, otherValueSet, tagSet, ruleSet, otherRuleSet);
    }

    @Test
    void customSetsCanReferenceEachOtherButNeverInALoop() {
        String left = createMetaSet(Map.of("name", unique("REF_LEFT"), "type", "VALUE"));
        String right = createMetaSet(Map.of("name", unique("REF_RIGHT"), "type", "VALUE"));
        String third = createMetaSet(Map.of("name", unique("REF_THIRD"), "type", "VALUE"));
        String leftItem = createMetaItem(left, Map.of("label", "ToRight", "refSetId", right));
        createMetaItem(right, Map.of("label", "ToThird", "refSetId", third));
        String solo = createMetaItem(right, Map.of("label", "Solo", "sortOrder", 2));

        // third -> left would close the loop left -> right -> third
        var closing = api.post("/api/meta/sets/" + third + "/items",
                api.toJson(Map.of("label", "ToLeft", "refSetId", left)));
        assertThat(closing.status()).isEqualTo(409);
        assertThat(closing.body()).contains("Circular reference");

        // editing a stored member into a loop is refused as well: left already reaches right
        var editLoop = api.patch("/api/meta/sets/" + right + "/items/" + solo,
                api.toJson(Map.of("label", "Solo", "refSetId", left)));
        assertThat(editLoop.status()).isEqualTo(409);

        // a target the set cannot reach is still accepted, so ordinary references keep working
        assertThat(api.patch("/api/meta/sets/" + left + "/items/" + leftItem, api.toJson(Map.of(
                "label", "ToRight", "refSetId", third))).ok()).isTrue();

        drop(left, right, third);
    }
}
