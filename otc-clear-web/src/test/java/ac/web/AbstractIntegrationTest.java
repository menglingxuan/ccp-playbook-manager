package ac.web;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import ac.core.service.meta.RequiredMeta;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;

/** Shared end to end test base: real HTTP server, in-memory database, isolated data root. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:ottest;DB_CLOSE_DELAY=-1",
        "app.data-root=build/test-data",
        "app.tenant.id=default"
})
public abstract class AbstractIntegrationTest {

    @LocalServerPort
    private int port;

    protected ApiClient api;

    private static final Map<String, String> CREATED_PRODUCTS = new ConcurrentHashMap<>();

    /** Display name of each seeded base product key, so fixtures may keep using {@code IRS} style keys. */
    private static final Map<String, String> SEED_BASE_NAMES = Map.ofEntries(
            Map.entry("IRS", "Interest Rate Swap"),
            Map.entry("OIS", "Overnight Index Swap"),
            Map.entry("BSW", "Basis Swap"),
            Map.entry("BWOIS", "Basis Overnight Index Swap"),
            Map.entry("CCSIRS", "Cross Currency Swap"),
            Map.entry("CCBSW", "Cross Currency Basis Swap"),
            Map.entry("NDS", "Non-Deliverable Swap"),
            Map.entry("CNYNDS", "CNY Non-Deliverable Swap"));

    /** Fixed ids of the built-in sets, so a test that renames a dictionary cannot break the others. */
    private static final Map<String, String> SEED_SET_IDS = Map.of(
            "VALUE_TYPE", RequiredMeta.VALUE_TYPE_SET_ID,
            "FIELD_ROLE", RequiredMeta.FIELD_ROLE_SET_ID,
            "FIELD_TAG", RequiredMeta.FIELD_TAG_SET_ID);

    /** Fixed ids of the value types and roles the application relies on. */
    private static final Map<String, String> SEED_ITEM_IDS = Map.ofEntries(
            Map.entry("TEXT", RequiredMeta.TEXT_ID),
            Map.entry("INTEGER", RequiredMeta.INTEGER_ID),
            Map.entry("DECIMAL", RequiredMeta.DECIMAL_ID),
            Map.entry("DATE", RequiredMeta.DATE_ID),
            Map.entry("TIME", RequiredMeta.TIME_ID),
            Map.entry("DATETIME", RequiredMeta.DATETIME_ID),
            Map.entry("BOOLEAN", RequiredMeta.BOOLEAN_ID),
            Map.entry("BUSINESS", RequiredMeta.BUSINESS_ID),
            Map.entry("MANAGED", RequiredMeta.MANAGED_ID));

    /** Label of each seeded tag, keyed by the name the tests know. */
    private static final Map<String, String> SEED_TAG_LABELS = Map.of(
            "CLEARING", "清算",
            "REPORT", "报文",
            "RISK", "风险",
            "CHECK", "核对");

    @BeforeEach
    void setUpClient() {
        if (api == null) {
            api = new ApiClient(port);
        }
    }

    /**
     * Id of a meta set by its name.
     *
     * @param name display name of the set
     * @return generated set id
     */
    protected String setId(String name) {
        for (JsonNode entry : api.get("/api/meta/sets").json()) {
            JsonNode set = entry.get("set");
            if (name.equals(set.get("name").asString())) {
                return set.get("id").asString();
            }
        }
        throw new IllegalStateException("Meta set '" + name + "' not found");
    }

    /** Id of a set the seed created, given its seed key such as {@code VALUE_TYPE}. */
    protected String seedSetId(String key) {
        String fixed = SEED_SET_IDS.get(key);
        if (fixed != null) {
            return fixed;
        }
        for (JsonNode entry : api.get("/api/meta/sets").json()) {
            JsonNode set = entry.get("set");
            if ("CONV_METHOD".equals(key) && "Conversion Method".equals(set.get("name").asString())) {
                return set.get("id").asString();
            }
        }
        throw new IllegalStateException("Meta set " + key + " not found");
    }

    /**
     * Id of a meta item inside a set, looked up by its label.
     *
     * @param setKey seed key of the owning set
     * @param label  item label
     * @return item id
     */
    protected String metaItemId(String setKey, String label) {
        for (JsonNode item : api.get("/api/meta/sets/" + seedSetId(setKey) + "/items").json()) {
            if (label.equals(item.get("label").asString())) {
                return item.get("id").asString();
            }
        }
        throw new IllegalStateException("Meta item '" + label + "' not found in " + setKey);
    }

    /** Id of a value type by its seed key, e.g. {@code TEXT}. */
    protected String valueType(String key) {
        String fixed = SEED_ITEM_IDS.get(key);
        if (fixed != null) {
            return fixed;
        }
        // the sample enumeration type carries no fixed id, it is the only value type with a reference
        for (JsonNode item : api.get("/api/meta/sets/" + RequiredMeta.VALUE_TYPE_SET_ID + "/items").json()) {
            if (item.get("refSetId") != null && !item.get("refSetId").isNull()) {
                return item.get("id").asString();
            }
        }
        throw new IllegalStateException("Value type " + key + " not found");
    }

    /** Display name of a seeded base product, given the key the fixtures use. */
    protected static String seedBaseName(String key) {
        return SEED_BASE_NAMES.getOrDefault(key, key);
    }

    /** Id of a field role by its seed key, e.g. {@code BUSINESS}. */
    protected String role(String key) {
        String fixed = SEED_ITEM_IDS.get(key);
        if (fixed != null) {
            return fixed;
        }
        throw new IllegalStateException("Unknown role " + key);
    }

    /** Ids of tag values by their seed keys, e.g. {@code CLEARING}. */
    protected List<String> tagIds(String... keys) {
        List<String> ids = new ArrayList<>(keys.length);
        for (String key : keys) {
            ids.add(metaItemId("FIELD_TAG", SEED_TAG_LABELS.getOrDefault(key, key)));
        }
        return ids;
    }

    /**
     * Creates a derived product that keeps only the given base fields.
     *
     * <p>A derived product inherits the base field definitions, so partial import fixtures need a
     * product whose field set matches the file.
     *
     * @return product code of the new product
     */
    protected String productWithFields(String platformCode, String baseCode, List<String> keepFieldKeys) {
        return productWithFields(platformCode, baseCode, keepFieldKeys,
                baseCode + "_" + UUID.randomUUID().toString().substring(0, 8).toUpperCase());
    }

    /**
     * Creates a derived product with an explicit code, so a test can exercise the length limits of the
     * columns that copy it.
     *
     * @return product code of the new product
     */
    protected String productWithFields(String platformCode, String baseCode, List<String> keepFieldKeys,
            String code) {
        String baseName = SEED_BASE_NAMES.getOrDefault(baseCode, baseCode);
        String baseId = null;
        for (JsonNode platform : api.get("/api/catalog").json()) {
            if (!platformCode.equals(platform.get("code").asString())) {
                continue;
            }
            for (JsonNode base : platform.get("baseProducts")) {
                if (baseName.equals(base.get("name").asString())) {
                    baseId = base.get("id").asString();
                }
            }
        }
        if (baseId == null) {
            throw new IllegalStateException("Base product " + platformCode + "/" + baseName + " not found");
        }
        List<String> excluded = new ArrayList<>();
        for (JsonNode field : api.get("/api/catalog/base-products/" + baseId).json().get("fields")) {
            String fieldKey = field.get("fieldKey").asString();
            if (!keepFieldKeys.contains(fieldKey)) {
                excluded.add(fieldKey);
            }
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("code", code);
        payload.put("name", code);
        payload.put("excludedFieldKeys", excluded);
        var created = api.post("/api/catalog/base-products/" + baseId + "/products", api.toJson(payload));
        if (!created.ok()) {
            throw new IllegalStateException("Cannot create product: " + created.body());
        }
        CREATED_PRODUCTS.put(code, created.json().get("id").asString());
        return code;
    }

    /** Id of the base product of a platform, looked up by its seed key such as {@code IRS}. */
    protected String baseProductId(String platformCode, String baseCode) {
        String baseName = SEED_BASE_NAMES.getOrDefault(baseCode, baseCode);
        for (JsonNode platform : api.get("/api/catalog").json()) {
            if (!platformCode.equals(platform.get("code").asString())) {
                continue;
            }
            for (JsonNode base : platform.get("baseProducts")) {
                if (baseName.equals(base.get("name").asString())) {
                    return base.get("id").asString();
                }
            }
        }
        throw new IllegalStateException("Base product " + platformCode + "/" + baseName + " not found");
    }

    /**
     * Creates a metadata set through the API.
     *
     * @param payload request body without the id, which the server generates
     * @return the generated set id
     */
    protected String createMetaSet(Map<String, Object> payload) {
        ApiClient.Response created = api.post("/api/meta/sets", api.toJson(payload));
        if (!created.ok()) {
            throw new IllegalStateException("Cannot create meta set: " + created.body());
        }
        return created.json().get("id").asString();
    }

    /**
     * Creates a metadata item inside a set.
     *
     * @param setId owning set id
     * @param payload request body without the id, which the server generates
     * @return the generated item id
     */
    protected String createMetaItem(String setId, Map<String, Object> payload) {
        ApiClient.Response created = api.post("/api/meta/sets/" + setId + "/items", api.toJson(payload));
        if (!created.ok()) {
            throw new IllegalStateException("Cannot create meta item: " + created.body());
        }
        return created.json().get("id").asString();
    }

    /**
     * Creates a base product through the API.
     *
     * @param platformCode owning platform code
     * @param payload request body without the code, which the server generates
     * @return the created base product node, including the generated code
     */
    protected JsonNode createBaseProduct(String platformCode, Map<String, Object> payload) {
        ApiClient.Response created =
                api.post("/api/catalog/platforms/" + platformCode + "/base-products", api.toJson(payload));
        if (!created.ok()) {
            throw new IllegalStateException("Cannot create base product: " + created.body());
        }
        return created.json();
    }

    /** Id of a product created through {@link #productWithFields}. */
    protected String productIdOf(String productCode) {
        String id = CREATED_PRODUCTS.get(productCode);
        if (id == null) {
            throw new IllegalStateException("Product " + productCode + " was not created by this test");
        }
        return id;
    }
}
