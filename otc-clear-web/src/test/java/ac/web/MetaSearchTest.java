package ac.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * The dictionary search of the meta page: {@code name:}, {@code member:} and {@code remark:} narrow a
 * word to one attribute, a word without a qualifier matches any of them, and {@code !} / {@code not:}
 * excludes a word.
 */
class MetaSearchTest extends AbstractIntegrationTest {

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

    private static String encode(String query) {
        return URLEncoder.encode(query, StandardCharsets.UTF_8);
    }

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

    @Test
    void aQualifierNarrowsAWordToASingleAttribute() {
        String marker = UUID.randomUUID().toString().substring(0, 5).toUpperCase();
        String setName = unique("SRCH" + marker);
        String setId = createMetaSet(Map.of("name", setName, "type", "VALUE"));
        createMetaItem(setId, Map.of("label", "ITEM" + marker, "remark", "NOTE" + marker));

        var byName = api.get("/api/meta/search?q=" + encode("name:" + marker));
        assertThat(byName.ok()).as(byName.body()).isTrue();
        JsonNode sets = byName.json().get("sets");
        assertThat(sets).hasSize(1);
        assertThat(sets.get(0).get("setId").asString()).isEqualTo(setId);
        assertThat(sets.get(0).get("matchedIn").asString()).isEqualTo("name");
        assertThat(byName.json().get("members")).isEmpty();

        var byMember = api.get("/api/meta/search?q=" + encode("member:ITEM" + marker));
        assertThat(byMember.ok()).as(byMember.body()).isTrue();
        assertThat(byMember.json().get("members")).hasSize(1);
        assertThat(byMember.json().get("members").get(0).get("setId").asString()).isEqualTo(setId);
        assertThat(byMember.json().get("members").get(0).get("matchedIn").asString()).isEqualTo("member");

        var byRemark = api.get("/api/meta/search?q=" + encode("remark:NOTE" + marker));
        assertThat(byRemark.ok()).as(byRemark.body()).isTrue();
        assertThat(byRemark.json().get("members")).hasSize(1);
        assertThat(byRemark.json().get("members").get(0).get("matchedIn").asString()).isEqualTo("remark");

        // a set name qualifier never reaches a member
        var bySetNameOnly = api.get("/api/meta/search?q=" + encode("name:" + marker));
        assertThat(bySetNameOnly.json().get("members")).isEmpty();

        dropSet(setId);
    }

    @Test
    void aWordWithoutAQualifierMatchesAnyAttribute() {
        String marker = UUID.randomUUID().toString().substring(0, 5).toUpperCase();
        String setId = createMetaSet(Map.of("name", unique("ANY" + marker), "type", "VALUE"));
        createMetaItem(setId, Map.of("label", "PLAIN" + marker));

        var any = api.get("/api/meta/search?q=" + encode(marker));
        assertThat(any.ok()).as(any.body()).isTrue();
        assertThat(any.json().get("total").asInt()).isEqualTo(2);
        assertThat(any.json().get("sets")).hasSize(1);
        assertThat(any.json().get("members")).hasSize(1);

        dropSet(setId);
    }

    @Test
    void aWordMayBeNegated() {
        String marker = UUID.randomUUID().toString().substring(0, 5).toUpperCase();
        String setId = createMetaSet(Map.of("name", unique("NEG" + marker), "type", "VALUE"));
        createMetaItem(setId, Map.of("label", "KEEP" + marker, "remark", "obsolete"));
        createMetaItem(setId, Map.of("label", "DROP" + marker, "remark", "retired"));

        var hits = api.get("/api/meta/search?q=" + encode("member:" + marker + " !remark:obsolete"));
        assertThat(hits.ok()).as(hits.body()).isTrue();
        assertThat(hits.json().get("members")).hasSize(1);
        assertThat(hits.json().get("members").get(0).get("label").asString()).isEqualTo("DROP" + marker);

        var notPrefixed = api.get("/api/meta/search?q="
                + encode("member:" + marker + " not:remark:obsolete"));
        assertThat(notPrefixed.json().get("members")).hasSize(1);

        dropSet(setId);
    }

    @Test
    void aSetHitCarriesTheNameWithoutThePrefixOfItsGroup() {
        String suffix = letters(4);
        var group = api.post("/api/meta/sets/10000000-0000-4000-8000-000000000008/items",
                api.toJson(Map.of("label", "Search " + suffix, "content", "sq" + suffix)));
        assertThat(group.ok()).as(group.body()).isTrue();
        String groupId = group.json().get("id").asString();
        String name = unique("PREFIXED");
        String setId = createMetaSet(Map.of("name", name, "type", "VALUE", "groupId", groupId));

        var hits = api.get("/api/meta/search?q=" + encode("name:" + name));
        assertThat(hits.ok()).as(hits.body()).isTrue();
        assertThat(hits.json().get("sets")).hasSize(1);
        assertThat(hits.json().get("sets").get(0).get("name").asString()).isEqualTo(name);
        assertThat(hits.json().get("sets").get(0).get("storedName").asString())
                .isEqualTo("sq" + suffix + "_" + name);
        assertThat(hits.json().get("sets").get(0).get("groupName").asString())
                .isEqualTo("Search " + suffix);

        dropSet(setId);
        api.delete("/api/meta/sets/10000000-0000-4000-8000-000000000008/items/" + groupId);
    }

    @Test
    void aBlankQueryAnswersNothing() {
        var blank = api.get("/api/meta/search?q=");
        assertThat(blank.ok()).as(blank.body()).isTrue();
        assertThat(blank.json().get("total").asInt()).isZero();
    }
}
