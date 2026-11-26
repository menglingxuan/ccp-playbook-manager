package ac.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * A value set may offer itself as a field value type.
 *
 * <p>The offer is stored as a member of the built-in value type set that references the set, which is
 * exactly what the field definitions store: the member cannot be edited by hand, removing it turns the
 * switch off, and a value type still used by a field cannot be withdrawn.
 */
class MetaValueTypeLinkTest extends AbstractIntegrationTest {

    private static String suffix() {
        return UUID.randomUUID().toString().substring(0, 6).toUpperCase();
    }

    private JsonNode setEntry(String setId) {
        for (JsonNode entry : api.get("/api/meta/sets").json()) {
            if (setId.equals(entry.get("set").get("id").asString())) {
                return entry;
            }
        }
        throw new IllegalStateException("Meta set " + setId + " not found");
    }

    /** Member of the built-in value type set that references the given set, or null. */
    private JsonNode linkMember(String setId) {
        for (JsonNode item : api.get("/api/meta/sets/" + setId("_FIELD_VALUE_TYPE") + "/items").json()) {
            JsonNode ref = item.get("refSetId");
            if (ref != null && !ref.isNull() && setId.equals(ref.asString())) {
                return item;
            }
        }
        return null;
    }

    @Test
    void valueSetCanBeOfferedAsFieldValueType() {
        String name = "VT_" + suffix();
        var created = api.post("/api/meta/sets", api.toJson(Map.of("name", name, "type", "VALUE",
                "asValueType", true)));
        assertThat(created.ok()).as(created.body()).isTrue();
        String setId = created.json().get("id").asString();
        assertThat(created.json().get("valueTypeLinked").asBoolean()).isTrue();

        JsonNode member = linkMember(setId);
        assertThat(member).as("value type member of " + name).isNotNull();
        assertThat(member.get("label").asString()).isEqualTo(name);

        // the set list reports the link, and the field editor offers the member as a value type
        JsonNode entry = setEntry(setId);
        assertThat(entry.get("set").get("valueTypeLinked").asBoolean()).isTrue();
        assertThat(entry.get("set").get("valueTypeUsage").asLong()).isZero();
        List<String> labels = new ArrayList<>();
        api.get("/api/meta/options").json().get("valueTypes").get("items")
                .forEach(item -> labels.add(item.get("label").asString()));
        assertThat(labels).contains(name);

        // a field can use it, and the values of the set are what the type allows
        JsonNode base = createBaseProduct("MW", Map.of("name", "VT base " + name));
        var field = api.post("/api/catalog/base-products/" + base.get("id").asString() + "/fields",
                api.toJson(Map.of("header", "Linked", "valueTypeId", member.get("id").asString(),
                        "roleId", role("BUSINESS"), "required", false, "sortOrder", 1)));
        assertThat(field.ok()).as(field.body()).isTrue();
        assertThat(field.json().get("valueTypeLabel").asString()).isEqualTo(name);
        assertThat(setEntry(setId).get("set").get("valueTypeUsage").asLong()).isEqualTo(1);

        // a used value type cannot be withdrawn, and the set cannot be deleted while it is in use
        assertThat(api.patch("/api/meta/sets/" + setId, api.toJson(Map.of("name", name, "type", "VALUE",
                "asValueType", false))).status()).isEqualTo(409);
        assertThat(api.delete("/api/meta/sets/" + setId).status()).isEqualTo(409);

        assertThat(api.delete("/api/catalog/base-products/" + base.get("id").asString()).ok()).isTrue();
        assertThat(api.delete("/api/meta/sets/" + setId).ok()).isTrue();
        assertThat(linkMember(setId)).isNull();
    }

    @Test
    void linkMemberCannotBeEditedButCanBeRemovedToTurnTheSwitchOff() {
        String name = "VT_" + suffix();
        String setId = createMetaSet(Map.of("name", name, "type", "VALUE", "asValueType", true));
        JsonNode member = linkMember(setId);
        assertThat(member).isNotNull();
        String valueTypes = setId("_FIELD_VALUE_TYPE");

        // the member is maintained by the switch, so an edit is refused while a removal is not
        assertThat(api.patch("/api/meta/sets/" + valueTypes + "/items/" + member.get("id").asString(),
                api.toJson(Map.of("label", name + "_X", "sortOrder", 1, "enabled", true))).status())
                .isEqualTo(409);
        // and a member of that set cannot reference a set by hand
        assertThat(api.post("/api/meta/sets/" + valueTypes + "/items", api.toJson(Map.of(
                "label", "MANUAL_" + suffix(), "refSetId", setId))).status()).isEqualTo(400);

        assertThat(api.delete("/api/meta/sets/" + valueTypes + "/items/" + member.get("id").asString()).ok())
                .isTrue();
        assertThat(setEntry(setId).get("set").get("valueTypeLinked").asBoolean()).isFalse();
        assertThat(api.delete("/api/meta/sets/" + setId).ok()).isTrue();
    }

    @Test
    void valueTypeNamesStayUniqueAcrossBothValueTypeSets() {
        String name = "VT_" + suffix();
        String valueTypes = setId("_FIELD_VALUE_TYPE");
        createMetaItem(valueTypes, Map.of("label", name, "sortOrder", 90));

        // the offer would duplicate the name of an existing value type
        var refused = api.post("/api/meta/sets", api.toJson(Map.of("name", name, "type", "VALUE",
                "asValueType", true)));
        assertThat(refused.status()).isEqualTo(409);
        assertThat(setIdOrNull(name)).isNull();

        // without the offer the same name is fine, it is only a dictionary
        String setId = createMetaSet(Map.of("name", name, "type", "VALUE"));
        assertThat(setEntry(setId).get("set").get("valueTypeLinked").asBoolean()).isFalse();
        // turning the offer on later hits the same clash
        assertThat(api.patch("/api/meta/sets/" + setId, api.toJson(Map.of("name", name, "type", "VALUE",
                "asValueType", true))).status()).isEqualTo(409);
        assertThat(api.delete("/api/meta/sets/" + setId).ok()).isTrue();

        // a name the system value types own is refused as well
        assertThat(api.post("/api/meta/sets", api.toJson(Map.of("name", "TEXT", "type", "VALUE",
                "asValueType", true))).status()).isEqualTo(409);
    }

    @Test
    void switchFollowsTheSetNameAndLocksTheContentType() {
        String name = "VT_" + suffix();
        String setId = createMetaSet(Map.of("name", name, "type", "VALUE", "asValueType", true));
        String renamed = name + "_B";
        assertThat(api.patch("/api/meta/sets/" + setId, api.toJson(Map.of("name", renamed,
                "type", "VALUE"))).ok()).isTrue();
        assertThat(linkMember(setId).get("label").asString()).isEqualTo(renamed);

        // a linked set keeps its kind: the member would otherwise offer a value type of another kind
        assertThat(api.patch("/api/meta/sets/" + setId, api.toJson(Map.of("name", renamed,
                "type", "FORMULA"))).status()).isEqualTo(409);

        // turning the switch off removes the member
        assertThat(api.patch("/api/meta/sets/" + setId, api.toJson(Map.of("name", renamed,
                "type", "VALUE", "asValueType", false))).ok()).isTrue();
        assertThat(linkMember(setId)).isNull();
        assertThat(setEntry(setId).get("set").get("valueTypeLinked").asBoolean()).isFalse();

        // only a value set can be offered
        String formula = "VT_" + suffix();
        var refused = api.post("/api/meta/sets", api.toJson(Map.of("name", formula, "type", "FORMULA",
                "asValueType", true)));
        assertThat(refused.status()).isEqualTo(400);
        assertThat(setIdOrNull(formula)).isNull();

        assertThat(api.delete("/api/meta/sets/" + setId).ok()).isTrue();
    }

    private String setIdOrNull(String name) {
        for (JsonNode entry : api.get("/api/meta/sets").json()) {
            if (name.equals(entry.get("set").get("name").asString())) {
                return entry.get("set").get("id").asString();
            }
        }
        return null;
    }
}
