package ac.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashSet;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;

/**
 * A freshly initialized tenant contains metadata only.
 *
 * <p>{@code app.seed.sample-catalogue} is off here (the default), so the database is prepared exactly
 * the way {@code --init-database} and a brand new tenant are: the system sets with their required
 * values and the two built-in sets, both empty — and nothing else. No products, product fields, tasks,
 * batches, export records or audit entries.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:ottest_metadata_only;DB_CLOSE_DELAY=-1",
        "app.data-root=build/test-data-metadata-only",
        "app.tenant.id=default"
})
class MetadataOnlySeedTest {

    @LocalServerPort
    private int port;

    private ApiClient api;

    @BeforeEach
    void setUp() {
        api = new ApiClient(port);
    }

    @Test
    void onlyTheMetadataIsSeeded() {
        Set<String> names = new LinkedHashSet<>();
        Set<String> types = new LinkedHashSet<>();
        for (JsonNode entry : api.get("/api/meta/sets").json()) {
            names.add(entry.get("set").get("name").asString());
            types.add(entry.get("set").get("type").asString());
        }
        assertThat(names).containsExactlyInAnyOrder("$FIELD_VALUE_TYPE", "$FIELD_ROLE_TYPE",
                "_FIELD_VALUE_TYPE", "_BASE_PRODUCT_GROUP", "_META_SET_GROUP", "$FIELD_VALUE_FORMAT");
        assertThat(types).containsExactlyInAnyOrder("SYSTEM", "VALUE");
        // the sample dictionaries of the sample database are not part of a metadata only tenant
        assertThat(names).doesNotContain("FIELD_TAG", "CONV_METHOD");
    }

    @Test
    void systemSetsKeepTheirRequiredValuesAndTheBuiltInSetsStayEmpty() {
        for (JsonNode entry : api.get("/api/meta/sets").json()) {
            String name = entry.get("set").get("name").asString();
            int items = api.get("/api/meta/sets/" + entry.get("set").get("id").asString() + "/items")
                    .json().size();
            switch (name) {
                case "$FIELD_VALUE_TYPE" -> assertThat(items).as(name).isEqualTo(8);
                case "$FIELD_ROLE_TYPE" -> assertThat(items).as(name).isEqualTo(2);
                // the value formats are metadata: the fields that may use them are missing
                case "$FIELD_VALUE_FORMAT" -> assertThat(items).as(name)
                        .isEqualTo(ac.core.service.meta.RequiredMeta.VALUE_FORMATS.size());
                default -> assertThat(items).as(name).isZero();
            }
        }
    }

    @Test
    void noCatalogueAndNoBusinessData() {
        assertThat(api.get("/api/products").json()).isEmpty();
        for (JsonNode group : api.get("/api/catalog").json()) {
            assertThat(group.get("baseProducts")).as(group.get("name").asString()).isEmpty();
        }
        assertThat(api.get("/api/tasks?page=1&size=10").json().get("total").asInt()).isZero();
        assertThat(api.get("/api/batches?page=1&size=10").json().get("total").asInt()).isZero();
        assertThat(api.get("/api/exports?page=1&size=10").json().get("total").asInt()).isZero();
        assertThat(api.get("/api/audit?page=1&size=10").json().get("total").asInt()).isZero();
    }

    @Test
    void theBuiltInGroupsAreEmptySoTheUserFillsThem() {
        String groupSet = null;
        for (JsonNode entry : api.get("/api/meta/sets").json()) {
            if ("_BASE_PRODUCT_GROUP".equals(entry.get("set").get("name").asString())) {
                groupSet = entry.get("set").get("id").asString();
            }
        }
        assertThat(groupSet).as("built-in product group set").isNotNull();
        assertThat(api.get("/api/meta/sets/" + groupSet + "/items").json()).isEmpty();
    }
}
