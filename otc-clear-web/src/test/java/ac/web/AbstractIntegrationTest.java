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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;

/** Shared end to end test base: real HTTP server, file database holding the sample catalogue. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.data-root=build/test-data",
        "app.tenant.id=default"
})
public abstract class AbstractIntegrationTest {

    /**
     * Points the tests at the shipped sample catalogue database, so the fixtures are exactly what a
     * deployment gets with {@code app.seed.sample-catalogue=true}; the file is copied once per JVM.
     */
    @DynamicPropertySource
    static void sampleDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> SampleCatalogue.url("integration"));
    }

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
            Map.entry("TIMESTAMP", RequiredMeta.TIMESTAMP_ID),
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
            if ("CONV_METHOD".equals(key) && "CONV_METHOD".equals(set.get("name").asString())) {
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
        if (fixed == null) {
            throw new IllegalStateException("Value type " + key + " is not a seeded value type");
        }
        return fixed;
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
     * @return id of the new product
     */
    protected String productWithFields(String groupName, String baseCode, List<String> keepFieldKeys) {
        return productWithFields(groupName, baseCode, keepFieldKeys, "P_" + UUID.randomUUID()
                .toString().substring(0, 8));
    }

    /**
     * Creates a derived product with an explicit name.
     *
     * @return id of the new product
     */
    protected String productWithFields(String groupName, String baseCode, List<String> keepFieldKeys,
            String name) {
        String baseId = baseProductId(groupName, baseCode);
        List<String> excluded = new ArrayList<>();
        for (JsonNode field : api.get("/api/catalog/base-products/" + baseId).json().get("fields")) {
            String fieldKey = field.get("fieldKey").asString();
            if (!keepFieldKeys.contains(fieldKey)) {
                excluded.add(fieldKey);
            }
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("name", name);
        payload.put("excludedFieldKeys", excluded);
        var created = api.post("/api/catalog/base-products/" + baseId + "/products", api.toJson(payload));
        if (!created.ok()) {
            throw new IllegalStateException("Cannot create product: " + created.body());
        }
        return created.json().get("id").asString();
    }

    /** Id of the product group value carrying the given name, such as {@code MW}. */
    protected String groupId(String groupName) {
        for (JsonNode group : api.get("/api/catalog").json()) {
            if (groupName.equals(group.get("name").asString())) {
                return group.get("id").asString();
            }
        }
        throw new IllegalStateException("Product group " + groupName + " not found");
    }

    /** Id of the base product of a product group, looked up by its seed key such as {@code IRS}. */
    protected String baseProductId(String groupName, String baseCode) {
        String baseName = seedBaseName(baseCode);
        String group = groupId(groupName);
        for (JsonNode candidate : api.get("/api/catalog").json()) {
            if (!group.equals(candidate.get("id").asString())) {
                continue;
            }
            for (JsonNode base : candidate.get("baseProducts")) {
                if (baseName.equals(base.get("name").asString())) {
                    return base.get("id").asString();
                }
            }
        }
        throw new IllegalStateException("Base product " + groupName + "/" + baseName + " not found");
    }

    /** Name of a product, read back from its definition. */
    protected String productName(String productId) {
        return api.get("/api/catalog/products/" + productId).json().get("product").get("name").asString();
    }

    /** Id of a product of a base product, looked up by the product name. */
    protected String productId(String groupName, String baseSeed, String productName) {
        String baseId = baseProductId(groupName, baseSeed);
        for (JsonNode product : api.get("/api/catalog/base-products/" + baseId).json().get("products")) {
            if (productName.equals(product.get("name").asString())) {
                return product.get("id").asString();
            }
        }
        throw new IllegalStateException(
                "Product " + productName + " not found on " + groupName + "/" + baseSeed);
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
     * @param groupName name of the product group value that owns the base product
     * @param payload request body without the id, which the server generates
     * @return the created base product node, including the generated id
     */
    protected JsonNode createBaseProduct(String groupName, Map<String, Object> payload) {
        ApiClient.Response created = api.post("/api/catalog/groups/" + groupId(groupName) + "/base-products",
                api.toJson(payload));
        if (!created.ok()) {
            throw new IllegalStateException("Cannot create base product: " + created.body());
        }
        return created.json();
    }

    /** Product id of a product the test already holds, kept for readable call sites. */
    protected String productIdOf(String productId) {
        return productId;
    }
}
