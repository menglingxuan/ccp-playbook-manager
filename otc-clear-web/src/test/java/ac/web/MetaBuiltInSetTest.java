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

    @Test
    void setListGroupsSystemThenBuiltInThenCustom() {
        JsonNode sets = api.get("/api/meta/sets").json();
        List<String> groups = sets.valueStream().map(entry -> {
            JsonNode set = entry.get("set");
            if ("SYSTEM".equals(set.get("type").asString())) {
                return "SYSTEM";
            }
            return set.get("builtIn").asBoolean() ? "BUILT_IN" : "CUSTOM";
        }).toList();
        // the three groups stay together and keep that order, whatever the stored sort order says
        List<String> collapsed = new java.util.ArrayList<>();
        for (String group : groups) {
            if (collapsed.isEmpty() || !collapsed.get(collapsed.size() - 1).equals(group)) {
                collapsed.add(group);
            }
        }
        assertThat(collapsed).containsExactly("SYSTEM", "BUILT_IN", "CUSTOM");
    }

    @Test
    void builtInSetsOnlyAllowTheUserToEditTheirValues() {
        String valueTypes = setId("_FIELD_VALUE_TYPE");
        String groups = setId("_BASE_PRODUCT_GROUP");
        JsonNode sets = api.get("/api/meta/sets").json();
        for (String id : List.of(valueTypes, groups)) {
            JsonNode found = null;
            for (JsonNode entry : sets) {
                if (id.equals(entry.get("set").get("id").asString())) {
                    found = entry;
                }
            }
            assertThat(found).as(id).isNotNull();
            assertThat(found.get("set").get("builtIn").asBoolean()).isTrue();
            assertThat(found.get("set").get("type").asString()).isEqualTo("VALUE");
            assertThat(api.delete("/api/meta/sets/" + id).status()).isEqualTo(400);
            // the content type is fixed, the name, description and order stay editable
            assertThat(api.patch("/api/meta/sets/" + id, api.toJson(Map.of("name", "_RENAMED_" + id.substring(0, 8),
                    "type", "TAG"))).status()).isEqualTo(400);
            // a built-in name keeps the marker of its kind; a name without it is refused
            assertThat(api.patch("/api/meta/sets/" + id, api.toJson(Map.of("name", "NO_MARKER",
                    "type", "VALUE"))).status()).isEqualTo(400);
        }

        // the value types start empty, the product groups carry the groups of the starter catalogue
        assertThat(api.get("/api/meta/sets/" + valueTypes + "/items").json()).isEmpty();
        List<String> seededGroups = new java.util.ArrayList<>();
        api.get("/api/meta/sets/" + groups + "/items").json()
                .forEach(item -> seededGroups.add(item.get("label").asString()));
        assertThat(seededGroups).containsExactly("MW", "CFETS");

        // renaming is safe: lookups use the fixed id, and the underscore prefix stays mandatory
        var renamed = api.patch("/api/meta/sets/" + groups, api.toJson(Map.of("name", "_BASE_GROUP_TMP",
                "description", "grouping", "sortOrder", 6, "type", "VALUE")));
        assertThat(renamed.ok()).as(renamed.body()).isTrue();
        assertThat(api.patch("/api/meta/sets/" + groups, api.toJson(Map.of("name", "_BASE_PRODUCT_GROUP",
                "description", "内置集合：基产品分组，供产品定义归类使用", "sortOrder", 6, "type", "VALUE"))).ok())
                .isTrue();

        // a set the user creates never starts with one of the reserved markers
        String suffix = UUID.randomUUID().toString().substring(0, 6).toUpperCase();
        assertThat(api.post("/api/meta/sets", api.toJson(Map.of("name", "_USER_SET_" + suffix))).status())
                .isEqualTo(400);
        assertThat(api.post("/api/meta/sets", api.toJson(Map.of("name", "$USER_SET_" + suffix))).status())
                .isEqualTo(400);

        // values can be added, edited and removed even though the set itself is fixed
        String item = createMetaItem(valueTypes, Map.of("label", "CUSTOM_TYPE", "sortOrder", 1));
        assertThat(api.patch("/api/meta/sets/" + valueTypes + "/items/" + item,
                api.toJson(Map.of("label", "CUSTOM_TYPE_2", "sortOrder", 1, "enabled", true))).ok()).isTrue();
        assertThat(api.delete("/api/meta/sets/" + valueTypes + "/items/" + item).ok()).isTrue();
        // the set survives without values
        assertThat(api.get("/api/meta/sets/" + valueTypes + "/items").json()).isEmpty();
    }

    @Test
    void builtInValueTypesExtendTheSystemOnes() {
        String valueTypes = setId("_FIELD_VALUE_TYPE");
        // a name the system set owns cannot be reused, whatever its case
        assertThat(api.post("/api/meta/sets/" + valueTypes + "/items",
                api.toJson(Map.of("label", "TEXT"))).status()).isEqualTo(409);
        assertThat(api.post("/api/meta/sets/" + valueTypes + "/items",
                api.toJson(Map.of("label", "integer"))).status()).isEqualTo(409);

        String suffix = UUID.randomUUID().toString().substring(0, 6).toUpperCase();
        String custom = createMetaItem(valueTypes, Map.of("label", "CUSTOM_" + suffix, "sortOrder", 1));

        // the field editor offers the union, the system values first
        JsonNode valueTypeOptions = api.get("/api/meta/options").json().get("valueTypes");
        List<String> labels = valueTypeOptions.get("items").valueStream()
                .map(node -> node.get("label").asString()).toList();
        assertThat(labels).contains("TEXT", "CUSTOM_" + suffix);
        assertThat(labels.indexOf("TEXT")).isLessThan(labels.indexOf("CUSTOM_" + suffix));

        // a field can use it and it behaves as text
        JsonNode base = createBaseProduct("MW", Map.of("name", "Value type base " + suffix));
        var field = api.post("/api/catalog/base-products/" + base.get("id").asString() + "/fields",
                api.toJson(Map.of("header", "Custom Type Field", "valueTypeId", custom,
                        "roleId", role("BUSINESS"), "required", false, "sortOrder", 1)));
        assertThat(field.ok()).as(field.body()).isTrue();
        assertThat(field.json().get("valueTypeLabel").asString()).isEqualTo("CUSTOM_" + suffix);

        assertThat(api.delete("/api/catalog/base-products/" + base.get("id").asString()).ok()).isTrue();
        assertThat(api.delete("/api/meta/sets/" + valueTypes + "/items/" + custom).ok()).isTrue();
    }

    @Test
    void productGroupOfABaseProductCannotBeRemovedOrDisabled() {
        String groups = setId("_BASE_PRODUCT_GROUP");
        String suffix = UUID.randomUUID().toString().substring(0, 6).toUpperCase();
        String group = createMetaItem(groups, Map.of("label", "GRP_" + suffix, "sortOrder", 90));
        JsonNode base = createBaseProduct("GRP_" + suffix, Map.of("name", "Grouped base " + suffix));
        assertThat(base.get("groupId").asString()).isEqualTo(group);
        assertThat(base.get("groupName").asString()).isEqualTo("GRP_" + suffix);

        // an unknown group is refused: the base product would point at a value that does not exist
        assertThat(api.post("/api/catalog/groups/" + UUID.randomUUID() + "/base-products",
                api.toJson(Map.of("name", "Orphan " + suffix))).status()).isEqualTo(400);

        // a group that still holds base products cannot be removed or switched off
        assertThat(api.delete("/api/meta/sets/" + groups + "/items/" + group).status()).isEqualTo(409);
        assertThat(api.patch("/api/meta/sets/" + groups + "/items/" + group,
                api.toJson(Map.of("label", "GRP_" + suffix, "sortOrder", 90, "enabled", false))).status())
                .isEqualTo(409);

        // the catalogue groups the base products by the dictionary values, in dictionary order
        JsonNode catalog = api.get("/api/catalog").json();
        List<String> names = new java.util.ArrayList<>();
        JsonNode own = null;
        for (JsonNode entry : catalog) {
            names.add(entry.get("name").asString());
            if (("GRP_" + suffix).equals(entry.get("name").asString())) {
                own = entry;
            }
        }
        assertThat(names).contains("MW", "CFETS", "GRP_" + suffix);
        assertThat(own).isNotNull();
        assertThat(own.get("baseProducts").get(0).get("name").asString())
                .isEqualTo("Grouped base " + suffix);

        // renaming the group renames it for the base product as well, the id stays the identity
        assertThat(api.patch("/api/meta/sets/" + groups + "/items/" + group,
                api.toJson(Map.of("label", "GRP2_" + suffix, "sortOrder", 90, "enabled", true))).ok()).isTrue();
        JsonNode renamed = api.get("/api/catalog/base-products/" + base.get("id").asString()).json();
        assertThat(renamed.get("baseProduct").get("groupName").asString()).isEqualTo("GRP2_" + suffix);

        assertThat(api.delete("/api/catalog/base-products/" + base.get("id").asString()).ok()).isTrue();
        assertThat(api.delete("/api/meta/sets/" + groups + "/items/" + group).ok()).isTrue();
    }
}
