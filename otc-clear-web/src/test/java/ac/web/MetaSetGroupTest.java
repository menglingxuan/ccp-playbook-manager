package ac.web;

import static org.assertj.core.api.Assertions.assertThat;

import ac.core.service.meta.RequiredMeta;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * The meta sets may be filed under a group: a member of the built-in {@code _META_SET_GROUP}
 * dictionary whose content is the prefix the stored names of the group carry.
 *
 * <p>The page shows the short name without the prefix, so two groups may hold a set of the same name;
 * the prefix itself is unique across the groups, changing it renames the whole group, and a group that
 * still holds a set cannot be dropped.
 */
class MetaSetGroupTest extends AbstractIntegrationTest {

    private static String unique(String prefix) {
        return prefix + "_" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
    }

    /** Random letters, so the token can serve as a group prefix as well as a name. */
    private static String letters(int length) {
        StringBuilder text = new StringBuilder();
        java.util.concurrent.ThreadLocalRandom random = java.util.concurrent.ThreadLocalRandom.current();
        for (int index = 0; index < length; index++) {
            text.append((char) ('A' + random.nextInt(26)));
        }
        return text.toString();
    }

    /** Creates a group and returns the id of its dictionary value. */
    private String createGroup(String name, String prefix) {
        ApiClient.Response created = api.post("/api/meta/sets/" + RequiredMeta.META_SET_GROUP_SET_ID + "/items",
                api.toJson(Map.of("label", name, "content", prefix)));
        if (!created.ok()) {
            throw new IllegalStateException("Cannot create meta set group: " + created.body());
        }
        return created.json().get("id").asString();
    }

    /** Deletes a set with its members, so a group holding it can be dropped afterwards. */
    private void dropSet(String setId) {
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

    /** One set of the dictionary list, {@code null} when it is gone. */
    private JsonNode setOf(String setId) {
        for (JsonNode entry : api.get("/api/meta/sets").json()) {
            if (setId.equals(entry.get("set").get("id").asString())) {
                return entry.get("set");
            }
        }
        return null;
    }

    @Test
    void aSetInAGroupIsStoredWithThePrefixOfTheGroup() {
        String suffix = letters(4);
        String group = createGroup("Group " + suffix, "gr" + suffix);
        String name = unique("GRP_SET");
        String setId = createMetaSet(Map.of("name", name, "type", "VALUE", "groupId", group));

        JsonNode stored = setOf(setId);
        assertThat(stored).isNotNull();
        assertThat(stored.get("name").asString()).isEqualTo(name);
        assertThat(stored.get("storedName").asString()).isEqualTo("gr" + suffix + "_" + name);
        assertThat(stored.get("groupId").asString()).isEqualTo(group);
        assertThat(stored.get("groupPrefix").asString()).isEqualTo("gr" + suffix + "_");

        dropSet(setId);
        api.delete("/api/meta/sets/" + RequiredMeta.META_SET_GROUP_SET_ID + "/items/" + group);
    }

    @Test
    void twoGroupsMayHoldASetOfTheSameName() {
        String suffix = letters(4);
        String first = createGroup("First " + suffix, "fa" + suffix);
        String second = createGroup("Second " + suffix, "se" + suffix);
        String name = unique("SHARED");
        String firstSet = createMetaSet(Map.of("name", name, "type", "VALUE", "groupId", first));
        String secondSet = createMetaSet(Map.of("name", name, "type", "VALUE", "groupId", second));

        assertThat(setOf(firstSet).get("storedName").asString()).isEqualTo("fa" + suffix + "_" + name);
        assertThat(setOf(secondSet).get("storedName").asString()).isEqualTo("se" + suffix + "_" + name);

        dropSet(firstSet);
        dropSet(secondSet);
        api.delete("/api/meta/sets/" + RequiredMeta.META_SET_GROUP_SET_ID + "/items/" + first);
        api.delete("/api/meta/sets/" + RequiredMeta.META_SET_GROUP_SET_ID + "/items/" + second);
    }

    @Test
    void aPrefixIsUniqueAcrossTheGroups() {
        String suffix = letters(4);
        String group = createGroup("Unique " + suffix, "un" + suffix);
        assertThat(api.post("/api/meta/sets/" + RequiredMeta.META_SET_GROUP_SET_ID + "/items",
                api.toJson(Map.of("label", unique("Other"), "content", "un" + suffix))).status())
                .as("the same prefix twice").isEqualTo(409);
        api.delete("/api/meta/sets/" + RequiredMeta.META_SET_GROUP_SET_ID + "/items/" + group);
    }

    @Test
    void aGroupHoldingSetsCannotBeDropped() {
        String suffix = letters(4);
        String group = createGroup("Held " + suffix, "he" + suffix);
        String setId = createMetaSet(Map.of("name", unique("HELD"), "type", "VALUE", "groupId", group));

        assertThat(api.delete("/api/meta/sets/" + RequiredMeta.META_SET_GROUP_SET_ID + "/items/" + group)
                .status()).as("a group still holding a set").isEqualTo(409);

        dropSet(setId);
        assertThat(api.delete("/api/meta/sets/" + RequiredMeta.META_SET_GROUP_SET_ID + "/items/" + group)
                .status()).as("an empty group").isIn(200, 204);
    }

    @Test
    void anotherPrefixRenamesTheSetsOfTheGroup() {
        String suffix = letters(4);
        String group = createGroup("Rename " + suffix, "ra" + suffix);
        String name = unique("RENAMED");
        String setId = createMetaSet(Map.of("name", name, "type", "VALUE", "groupId", group));

        assertThat(api.patch("/api/meta/sets/" + RequiredMeta.META_SET_GROUP_SET_ID + "/items/" + group,
                api.toJson(Map.of("label", "Rename " + suffix, "content", "rb" + suffix))).ok()).isTrue();

        JsonNode stored = setOf(setId);
        assertThat(stored.get("name").asString()).as("the short name is kept").isEqualTo(name);
        assertThat(stored.get("storedName").asString()).isEqualTo("rb" + suffix + "_" + name);

        dropSet(setId);
        api.delete("/api/meta/sets/" + RequiredMeta.META_SET_GROUP_SET_ID + "/items/" + group);
    }

    @Test
    void aGroupPrefixHoldsLettersOnly() {
        assertThat(api.post("/api/meta/sets/" + RequiredMeta.META_SET_GROUP_SET_ID + "/items",
                api.toJson(Map.of("label", unique("Bad"), "content", "BAD-1"))).status())
                .as("a prefix with a dash").isEqualTo(400);
        assertThat(api.post("/api/meta/sets/" + RequiredMeta.META_SET_GROUP_SET_ID + "/items",
                api.toJson(Map.of("label", unique("Bad"), "content", "TOOLONGPRFIXVALUE"))).status())
                .as("a prefix longer than fifteen letters").isEqualTo(400);
    }

    @Test
    void theGroupListCountsTheSetsOfEachGroup() {
        String suffix = letters(4);
        String group = createGroup("Counted " + suffix, "co" + suffix);
        String setId = createMetaSet(Map.of("name", unique("COUNTED"), "type", "VALUE", "groupId", group));

        List<String> counts = new ArrayList<>();
        for (JsonNode row : api.get("/api/meta/set-groups").json()) {
            if (group.equals(row.get("id").asString())) {
                counts.add(row.get("name").asString());
                assertThat(row.get("prefix").asString()).isEqualTo("co" + suffix + "_");
                assertThat(row.get("setCount").asInt()).isEqualTo(1);
            }
        }
        assertThat(counts).containsExactly("Counted " + suffix);

        dropSet(setId);
        api.delete("/api/meta/sets/" + RequiredMeta.META_SET_GROUP_SET_ID + "/items/" + group);
    }

    @Test
    void aSetCannotBeMovedToAnUnknownGroup() {
        String setId = createMetaSet(Map.of("name", unique("ORPHAN"), "type", "VALUE"));
        assertThat(api.patch("/api/meta/sets/" + setId,
                api.toJson(Map.of("name", setOf(setId).get("name").asString(), "type", "VALUE",
                        "groupId", UUID.randomUUID().toString()))).status())
                .as("an unknown group").isEqualTo(400);
        dropSet(setId);
    }

    @Test
    void theStoredNameHasToBeUniqueAcrossTheTenant() {
        String suffix = letters(4);
        String group = createGroup("Stored " + suffix, "st" + suffix);
        String name = unique("STATUS");
        String setId = createMetaSet(Map.of("name", name, "type", "VALUE", "groupId", group));

        // the same name in the same group repeats the stored name
        assertThat(api.post("/api/meta/sets",
                api.toJson(Map.of("name", name, "type", "VALUE", "groupId", group))).status())
                .as("the same name in the same group").isEqualTo(409);
        // the comparison ignores the case, exactly like the name rule does
        assertThat(api.post("/api/meta/sets",
                api.toJson(Map.of("name", name.toLowerCase(Locale.ROOT), "type", "VALUE",
                        "groupId", group))).status())
                .as("the same name in another case").isEqualTo(409);
        // a set outside any group may not carry the prefix of the group itself
        assertThat(api.post("/api/meta/sets",
                api.toJson(Map.of("name", "st" + suffix + "_" + name, "type", "VALUE"))).status())
                .as("a name that already carries the prefix").isEqualTo(409);
        // renaming another set onto the stored name is refused as well
        String plain = createMetaSet(Map.of("name", unique("PLAIN"), "type", "VALUE"));
        assertThat(api.patch("/api/meta/sets/" + plain,
                api.toJson(Map.of("name", "st" + suffix + "_" + name, "type", "VALUE"))).status())
                .as("renaming onto a stored name").isEqualTo(409);
        // the same display name in a second group stays free
        String other = createGroup("Stored2 " + suffix, "su" + suffix);
        assertThat(api.post("/api/meta/sets",
                api.toJson(Map.of("name", name, "type", "VALUE", "groupId", other))).ok())
                .as("the same name in another group").isTrue();

        for (JsonNode set : api.get("/api/meta/sets").json()) {
            if (other.equals(set.get("set").get("groupId").asString())) {
                dropSet(set.get("set").get("id").asString());
            }
        }
        dropSet(plain);
        dropSet(setId);
        api.delete("/api/meta/sets/" + RequiredMeta.META_SET_GROUP_SET_ID + "/items/" + other);
        api.delete("/api/meta/sets/" + RequiredMeta.META_SET_GROUP_SET_ID + "/items/" + group);
    }

    @Test
    void theStoredNameKeepsTheLengthLimitOfASetName() {
        String suffix = letters(4);
        String group = createGroup("Long " + suffix, "lo" + suffix);
        String name = "A".repeat(60);
        assertThat(api.post("/api/meta/sets",
                api.toJson(Map.of("name", name, "type", "VALUE", "groupId", group))).status())
                .as("prefix plus name exceeds the limit").isEqualTo(400);
        api.delete("/api/meta/sets/" + RequiredMeta.META_SET_GROUP_SET_ID + "/items/" + group);
    }
}
