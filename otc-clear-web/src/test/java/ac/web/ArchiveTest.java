package ac.web;

import static org.assertj.core.api.Assertions.assertThat;

import ac.core.common.JsonSupport;
import ac.core.persistence.SettingRepository;
import ac.core.service.DataLayout;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;

/**
 * Archiving, listing, loading and deleting archives.
 *
 * <p>Runs on its own copy of the sample database: archiving empties the tenant, so it must not share
 * the database of the other tests.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.data-root=build/test-data-archive",
        "app.tenant.id=default"
})
class ArchiveTest {

    /** Separate database copy, because an archive resets the tenant it archives. */
    @DynamicPropertySource
    static void sampleDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> SampleCatalogue.url("archive"));
    }

    @LocalServerPort
    private int port;

    @Autowired
    private DataLayout layout;

    @Autowired
    private JsonSupport json;

    @Autowired
    private SettingRepository settings;

    private ApiClient api;

    @BeforeEach
    void setUp() {
        api = new ApiClient(port);
        // a test that loaded an archive leaves a marker that protects it; clearing it first lets the
        // archives of earlier tests be removed, so the list assertions below stay unambiguous
        for (String key : List.of("archive.loaded.id", "archive.loaded.stamp", "archive.loaded.run")) {
            settings.delete("default", key);
        }
        api.get("/api/archives").json().forEach(manifest ->
                api.delete("/api/archives/" + manifest.get("id").asString()));
    }

    /**
     * Id of a product group, adding one when the tenant was archived by an earlier test.
     *
     * <p>Archiving resets the tenant to the state {@code --init-database} leaves behind, which has an
     * empty product group dictionary.
     */
    private String anyProductGroup() {
        JsonNode groups = api.get("/api/catalog").json();
        if (!groups.isEmpty()) {
            return groups.get(0).get("id").asString();
        }
        String label = "MW" + UUID.randomUUID().toString().substring(0, 4).toUpperCase();
        var created = api.post("/api/meta/sets/" + ac.core.service.meta.RequiredMeta.BASE_PRODUCT_GROUP_SET_ID
                + "/items", api.toJson(Map.of("label", label)));
        assertThat(created.ok()).as(created.body()).isTrue();
        return api.get("/api/catalog").json().get(0).get("id").asString();
    }

    @Test
    void archivingResetsTheTenantAndLoadingBringsTheDataBack() {
        String code = "ARC" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
        String groupId = anyProductGroup();
        assertThat(api.post("/api/catalog/groups/" + groupId + "/base-products", api.toJson(Map.of(
                "code", code, "name", code))).ok()).isTrue();

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", "基线 " + code);
        body.put("description", "第一行说明\n第二行说明：包含长文本");
        // earlier tests may have left base products behind, so the expected count comes from the list
        int expectedBases = 0;
        for (JsonNode group : api.get("/api/catalog").json()) {
            expectedBases += group.get("baseProducts").size();
        }
        JsonNode manifest = api.post("/api/archives", api.toJson(body)).json();

        assertThat(manifest.get("id").asString()).startsWith("ARC-");
        assertThat(manifest.get("name").asString()).isEqualTo("基线 " + code);
        assertThat(manifest.get("description").asString()).contains("\n", "第二行说明");
        assertThat(manifest.get("dataVersion").asInt()).isEqualTo(1);
        assertThat(manifest.get("schemaVersion").asString()).isNotEmpty();
        assertThat(manifest.get("summary").get("base_product").asInt()).isEqualTo(expectedBases);
        assertThat(manifest.get("dumpBytes").asLong()).isPositive();
        assertThat(manifest.get("keepMetadata").asBoolean()).isFalse();
        assertThat(manifest.get("keepDefinition").asBoolean()).isFalse();
        String archiveId = manifest.get("id").asString();

        // the tenant is back to the state --init-database leaves behind
        JsonNode state = api.get("/api/archives/state").json();
        assertThat(state.get("clean").asBoolean()).isTrue();
        assertThat(state.get("counts").get("base_product").asLong()).isZero();
        assertThat(state.get("counts").get("import_task").asLong()).isZero();
        assertThat(api.get("/api/catalog").json()).as("no product group is left either").isEmpty();

        // the archive is listed and its precheck passes
        assertThat(api.get("/api/archives").json()).hasSize(1);
        JsonNode precheck = api.get("/api/archives/" + archiveId + "/precheck").json();
        assertThat(precheck.get("allowed").asBoolean()).as(precheck.toString()).isTrue();
        assertThat(precheck.get("checks").toString()).contains("DATA_VERSION", "SCHEMA_VERSION",
                "CLEAN_STATE");

        JsonNode loaded = api.post("/api/archives/" + archiveId + "/load", api.toJson(Map.of())).json();
        assertThat(loaded.get("archive").get("id").asString()).isEqualTo(archiveId);
        assertThat(loaded.get("counts").get("base_product").asLong()).isEqualTo(expectedBases);

        JsonNode restored = api.get("/api/catalog").json().get(0).get("baseProducts");
        assertThat(restored.toString()).as("restored catalogue").contains(code);
        assertThat(api.get("/api/archives/state").json().get("clean").asBoolean()).isFalse();
    }

    @Test
    void loadingIsRefusedWhileTheTenantHasData() throws IOException {
        JsonNode manifest = api.post("/api/archives", api.toJson(Map.of("name", "empty"))).json();
        String archiveId = manifest.get("id").asString();

        // a leftover tenant file blocks the load, because the operator would lose it
        Path uploads = layout.uploadsRoot("default");
        Path leftover = uploads.resolve("precheck-blocker.csv");
        Files.writeString(leftover, "a,b\n1,2\n", StandardCharsets.UTF_8);

        JsonNode precheck = api.get("/api/archives/" + archiveId + "/precheck").json();
        assertThat(precheck.get("allowed").asBoolean()).as(precheck.toString()).isFalse();
        assertThat(precheck.get("checks").toString()).contains("CLEAN_STATE");

        var refused = api.post("/api/archives/" + archiveId + "/load", api.toJson(Map.of()));
        assertThat(refused.status()).isEqualTo(409);
        assertThat(leftover).as("nothing was replaced").exists();

        Files.deleteIfExists(leftover);
    }

    /**
     * Metadata and catalogue edits only warn before a load: the dialog says the archive overwrites
     * them, which is what the operator asked for by pressing the load button.
     */
    @Test
    void metadataEditsWarnButDoNotBlockALoad() {
        JsonNode manifest = api.post("/api/archives", api.toJson(Map.of("name", "warn probe"))).json();
        String archiveId = manifest.get("id").asString();

        String code = "WARN" + UUID.randomUUID().toString().substring(0, 5).toUpperCase();
        assertThat(api.post("/api/meta/sets", api.toJson(Map.of("name", code, "type", "VALUE"))).ok())
                .isTrue();

        JsonNode precheck = api.get("/api/archives/" + archiveId + "/precheck").json();
        assertThat(precheck.get("allowed").asBoolean()).as(precheck.toString()).isTrue();
        assertThat(precheck.get("checks").toString()).contains("DEFINITION_STATE", "\"level\":\"WARN\"");

        assertThat(api.post("/api/archives/" + archiveId + "/load", api.toJson(Map.of())).ok()).isTrue();
        assertThat(api.get("/api/meta/sets").body()).as("the archive replaced the dictionary")
                .doesNotContain(code);
    }

    @Test
    void keepingTheMetadataResetsTheDataButNotTheDictionary() {
        String code = "KEEPM" + UUID.randomUUID().toString().substring(0, 4).toUpperCase();
        String groupId = anyProductGroup();
        assertThat(api.post("/api/meta/sets", api.toJson(Map.of("name", code, "type", "VALUE"))).ok())
                .isTrue();
        assertThat(api.post("/api/catalog/groups/" + groupId + "/base-products", api.toJson(Map.of(
                "code", code, "name", code))).ok()).isTrue();

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", "保留元数据 " + code);
        body.put("keepMetadata", true);
        JsonNode manifest = api.post("/api/archives", api.toJson(body)).json();
        assertThat(manifest.get("keepMetadata").asBoolean()).isTrue();
        assertThat(manifest.get("keepDefinition").asBoolean()).isFalse();
        assertThat(manifest.get("summary").get("meta_set").asLong()).isPositive();

        JsonNode state = api.get("/api/archives/state").json();
        assertThat(state.get("counts").get("base_product").asLong()).as("catalogue was reset").isZero();
        assertThat(state.get("counts").get("import_task").asLong()).isZero();
        assertThat(api.get("/api/meta/sets").body()).as("the dictionary survived").contains(code);

        // the tenant is no longer untouched, but a load is still allowed and overwrites the dictionary
        assertThat(state.get("clean").asBoolean()).isFalse();
        JsonNode precheck = api.get("/api/archives/" + manifest.get("id").asString() + "/precheck").json();
        assertThat(precheck.get("allowed").asBoolean()).as(precheck.toString()).isTrue();
        assertThat(precheck.get("checks").toString()).contains("DEFINITION_STATE");

        assertThat(api.post("/api/archives/" + manifest.get("id").asString() + "/load",
                api.toJson(Map.of())).ok()).isTrue();
        assertThat(api.get("/api/catalog").json().toString()).as("the archive brings the catalogue back")
                .contains(code);
    }

    @Test
    void keepingTheDefinitionKeepsTheMetadataToo() {
        String code = "KEEPD" + UUID.randomUUID().toString().substring(0, 4).toUpperCase();
        String groupId = anyProductGroup();
        assertThat(api.post("/api/catalog/groups/" + groupId + "/base-products", api.toJson(Map.of(
                "code", code, "name", code))).ok()).isTrue();

        // asking for the definition is enough: the metadata it points at is kept as well
        JsonNode manifest = api.post("/api/archives", api.toJson(Map.of("name", "保留定义 " + code,
                "keepDefinition", true))).json();
        assertThat(manifest.get("keepDefinition").asBoolean()).isTrue();
        assertThat(manifest.get("keepMetadata").asBoolean()).as("definition implies metadata").isTrue();

        JsonNode state = api.get("/api/archives/state").json();
        assertThat(state.get("counts").get("import_task").asLong()).as("imported data is gone").isZero();
        assertThat(state.get("counts").get("base_product").asLong()).as("catalogue survived").isPositive();
        assertThat(state.get("counts").get("meta_set").asLong()).isPositive();
        assertThat(state.get("counts").get("meta_item").asLong()).as("dictionary items survived")
                .isPositive();
        assertThat(api.get("/api/catalog").json().toString()).contains(code);
    }

    @Test
    void aManifestWithoutTheKeepFlagsStillReads() throws IOException {        JsonNode manifest = api.post("/api/archives", api.toJson(Map.of("name", "legacy probe"))).json();
        String archiveId = manifest.get("id").asString();
        Path file = layout.archiveFolder("default", archiveId)
                .resolve(ac.core.service.archive.ArchiveStore.MANIFEST_FILE);
        Map<String, Object> stored = new LinkedHashMap<>(json.toMap(Files.readString(file,
                StandardCharsets.UTF_8)));
        stored.remove("keepMetadata");
        stored.remove("keepDefinition");
        Files.writeString(file, json.toJson(stored), StandardCharsets.UTF_8);

        JsonNode legacy = api.get("/api/archives").json().get(0);
        assertThat(legacy.get("id").asString()).isEqualTo(archiveId);
        assertThat(legacy.get("keepMetadata").isNull()).as("older manifests reset the tenant").isTrue();
    }

    @Test
    void anArchiveWithAnotherDataVersionIsRefused() throws IOException {
        JsonNode manifest = api.post("/api/archives", api.toJson(Map.of("name", "version probe"))).json();
        String archiveId = manifest.get("id").asString();
        Path file = layout.archiveFolder("default", archiveId)
                .resolve(ac.core.service.archive.ArchiveStore.MANIFEST_FILE);
        Map<String, Object> tampered = new LinkedHashMap<>(json.toMap(Files.readString(file,
                StandardCharsets.UTF_8)));
        tampered.put("dataVersion", 99);
        tampered.put("schemaVersion", "99999");
        Files.writeString(file, json.toJson(tampered), StandardCharsets.UTF_8);

        JsonNode precheck = api.get("/api/archives/" + archiveId + "/precheck").json();
        assertThat(precheck.get("allowed").asBoolean()).isFalse();
        assertThat(precheck.get("checks").toString()).contains("DATA_VERSION", "SCHEMA_VERSION");
        assertThat(api.post("/api/archives/" + archiveId + "/load", api.toJson(Map.of())).status())
                .isEqualTo(409);
    }

    @Test
    void deletingAnArchiveRemovesItPermanently() {
        JsonNode manifest = api.post("/api/archives", api.toJson(Map.of("name", "throw away"))).json();
        String archiveId = manifest.get("id").asString();
        JsonNode detail = api.get("/api/archives/" + archiveId).json();
        assertThat(detail.get("manifest").get("id").asString()).isEqualTo(archiveId);
        assertThat(detail.get("path").asString()).as("archive folder").contains("archives", archiveId);

        assertThat(api.delete("/api/archives/" + archiveId).ok()).isTrue();

        assertThat(api.get("/api/archives/" + archiveId).status()).isEqualTo(404);
        assertThat(api.get("/api/archives").json()).isEmpty();
        assertThat(layout.archiveFolder("default", archiveId)).doesNotExist();
    }

    @Test
    void theListFiltersAndSorts() {
        api.post("/api/archives", api.toJson(Map.of("name", "alpha 归档", "description", "首批")));
        api.post("/api/archives", api.toJson(Map.of("name", "beta 归档", "description", "第二批")));

        assertThat(api.get("/api/archives?q=alpha").json()).hasSize(1);
        assertThat(api.get("/api/archives?q=alpha").json().get(0).get("name").asString())
                .isEqualTo("alpha 归档");
        assertThat(api.get("/api/archives?q=第二批").json()).hasSize(1);

        JsonNode ascending = api.get("/api/archives?sort=name&dir=asc").json();
        assertThat(ascending.get(0).get("name").asString()).isEqualTo("alpha 归档");
        JsonNode descending = api.get("/api/archives?sort=name&dir=desc").json();
        assertThat(descending.get(0).get("name").asString()).isEqualTo("beta 归档");
    }

    /**
     * The loaded archive is reported by the API, shown in the shell context and protected from
     * deletion; archiving resets the tenant and with it the marker.
     */
    @Test
    void theLoadedArchiveIsReportedAndCannotBeDeleted() {
        JsonNode manifest = api.post("/api/archives", api.toJson(Map.of("name", "loaded probe"))).json();
        String archiveId = manifest.get("id").asString();
        assertThat(api.get("/api/archives/loaded").json().get("manifest").isNull())
                .as("nothing is loaded before a load").isTrue();

        assertThat(api.post("/api/archives/" + archiveId + "/load", api.toJson(Map.of())).ok()).isTrue();

        JsonNode loaded = api.get("/api/archives/loaded").json();
        assertThat(loaded.get("manifest").get("id").asString()).isEqualTo(archiveId);
        assertThat(loaded.get("path").asString()).as("archive folder").contains("archives", archiveId);
        assertThat(api.get("/api/context").json().get("loadedArchive").get("id").asString())
                .as("the shell shows the same archive").isEqualTo(archiveId);

        // the archive behind the current data is protected, and the UI mirrors that
        assertThat(api.delete("/api/archives/" + archiveId).status()).isEqualTo(409);
        assertThat(layout.archiveFolder("default", archiveId)).exists();

        // new data in the same run keeps the indicator: the tenant is still based on that archive
        String code = "AFTER" + UUID.randomUUID().toString().substring(0, 5).toUpperCase();
        assertThat(api.post("/api/meta/sets", api.toJson(Map.of("name", code, "type", "VALUE"))).ok())
                .isTrue();
        assertThat(api.get("/api/archives/loaded").json().get("manifest").get("id").asString())
                .as("still based on the archive").isEqualTo(archiveId);

        // archiving again turns the tenant into a fresh baseline, so the marker goes away
        api.post("/api/archives", api.toJson(Map.of("name", "after load")));
        assertThat(api.get("/api/archives/loaded").json().get("manifest").isNull()).isTrue();
    }

    /**
     * A restart keeps the indicator only while nothing changed since the load. Rewriting the run
     * token of the marker is exactly what a restart looks like to the service.
     */
    @Test
    void theLoadedArchiveSurvivesARestartOnlyWhileNothingChanged() {
        JsonNode manifest = api.post("/api/archives", api.toJson(Map.of("name", "restart probe"))).json();
        String archiveId = manifest.get("id").asString();
        assertThat(api.post("/api/archives/" + archiveId + "/load", api.toJson(Map.of())).ok()).isTrue();

        // a restart: the marker now carries the token of an earlier run
        settings.put("default", "archive.loaded.run", "previous-run", LocalDateTime.now());
        assertThat(api.get("/api/archives/loaded").json().get("manifest").get("id").asString())
                .as("unchanged data keeps the indicator").isEqualTo(archiveId);

        // a definition change after the load makes the tenant no longer "that archive's data"
        String code = "LATER" + UUID.randomUUID().toString().substring(0, 5).toUpperCase();
        assertThat(api.post("/api/meta/sets", api.toJson(Map.of("name", code, "type", "VALUE"))).ok())
                .isTrue();
        settings.put("default", "archive.loaded.run", "previous-run", LocalDateTime.now());
        assertThat(api.get("/api/archives/loaded").json().get("manifest").isNull())
                .as("changed data drops the indicator after a restart").isTrue();
    }
}
