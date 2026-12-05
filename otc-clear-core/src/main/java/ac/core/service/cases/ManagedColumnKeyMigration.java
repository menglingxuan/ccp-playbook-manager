package ac.core.service.cases;

import ac.core.common.JsonSupport;
import ac.core.common.TimeProvider;
import ac.core.persistence.ProductRepository;
import ac.core.persistence.SettingRepository;
import ac.core.persistence.TestCaseRecord;
import ac.core.persistence.TestCaseRepository;
import ac.core.service.meta.RequiredMeta;
import ac.domain.layout.ManagedColumnKeys;
import ac.domain.product.HeaderNormalizer;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * Rewrites the stored keys of managed columns once, from the fixed keys of the first releases to the
 * header each field declares.
 *
 * <p>The first releases named the storage key after the meaning of the column, so a column called
 * {@code Remarks}, {@code Remark}, {@code Note} or {@code Comment} was stored under one fixed key and a
 * column called {@code Case Id} or {@code Test Case Id} under another. Managed columns are now keyed by
 * their header, so rows stored before that change carry keys the readers no longer ask for. The rewrite
 * is idempotent and runs once per tenant, guarded by {@link #SETTING_KEY}.
 */
@Component
public class ManagedColumnKeyMigration implements ApplicationRunner {

    /** Version of the storage key rule, stored per tenant so the rewrite runs once. */
    static final String VERSION = "header-keys-v1";

    static final String SETTING_KEY = "identity.managedKeysVersion";

    private static final Logger log = LoggerFactory.getLogger(ManagedColumnKeyMigration.class);

    private static final int CHUNK = 500;

    /** Column names of the first releases, kept only to find the rows that still use their keys. */
    private static final Set<String> LEGACY_TESTCASE_ID_NAMES =
            Set.of("testcaseid", "testcase", "caseid");
    private static final Set<String> LEGACY_REMARKS_NAMES =
            Set.of("remarks", "remark", "comment", "comments", "note", "notes");
    private static final String LEGACY_TESTCASE_ID_KEY = "_TestCaseId";
    private static final String LEGACY_REMARKS_KEY = "_Remarks";

    private final ProductRepository productRepository;
    private final TestCaseRepository caseRepository;
    private final SettingRepository settings;
    private final JsonSupport json;
    private final TimeProvider time;

    public ManagedColumnKeyMigration(ProductRepository productRepository,
            TestCaseRepository caseRepository, SettingRepository settings, JsonSupport json,
            TimeProvider time) {
        this.productRepository = productRepository;
        this.caseRepository = caseRepository;
        this.settings = settings;
        this.json = json;
        this.time = time;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            int updated = migrateAll();
            if (updated > 0) {
                log.info("Rewrote the managed column keys of {} case rows", updated);
            }
        } catch (RuntimeException e) {
            // never block the startup: the rewrite runs again on the next start
            log.warn("Managed column key migration failed: {}", e.getMessage());
        }
    }

    /** Runs the rewrite for every tenant that has not been migrated yet; returns the rows touched. */
    public int migrateAll() {
        int total = 0;
        for (String tenantId : caseRepository.listTenantIds()) {
            if (VERSION.equals(settings.find(tenantId, SETTING_KEY).orElse(""))) {
                continue;
            }
            total += migrate(tenantId);
            settings.put(tenantId, SETTING_KEY, VERSION, time.nowUtc());
        }
        return total;
    }

    /** Runs the rewrite for one tenant regardless of the stored version; returns the rows touched. */
    public int migrate(String tenantId) {
        int updated = 0;
        for (ProductRepository.ProductRow product : productRepository.listActive(tenantId)) {
            Map<String, String> renames = renames(productRepository.listFields(tenantId, product.id()));
            if (renames.isEmpty()) {
                continue;
            }
            String afterId = "";
            while (true) {
                List<TestCaseRecord> chunk = caseRepository.pageByProduct(tenantId, product.id(), afterId,
                        CHUNK);
                if (chunk.isEmpty()) {
                    break;
                }
                for (TestCaseRecord row : chunk) {
                    afterId = row.id();
                    updated += rewrite(row, renames);
                }
            }
        }
        return updated;
    }

    /**
     * Old storage key to declared header for the managed fields of one product.
     *
     * <p>Both algorithms deduplicate in declaration order, so the second column of a duplicated name
     * still lines up with the same column after the rename.
     */
    static Map<String, String> renames(List<ProductRepository.ProductFieldRow> fields) {
        Map<String, String> renames = new LinkedHashMap<>();
        Set<String> legacyUsed = new LinkedHashSet<>();
        Set<String> headerUsed = new LinkedHashSet<>();
        for (ProductRepository.ProductFieldRow field : fields) {
            if (!RequiredMeta.isManagedRole(field.roleId())) {
                continue;
            }
            String legacyKey = legacyStorageKey(field.header(), legacyUsed);
            legacyUsed.add(legacyKey);
            String headerKey = ManagedColumnKeys.storageKey(field.header(), headerUsed);
            headerUsed.add(headerKey);
            if (!legacyKey.equals(headerKey)) {
                renames.put(legacyKey, headerKey);
            }
        }
        return renames;
    }

    /** Storage key the first releases gave a managed column, with the same {@code #n} deduplication. */
    static String legacyStorageKey(String header, Set<String> usedKeys) {
        String normalized = HeaderNormalizer.normalize(header);
        String base = LEGACY_TESTCASE_ID_NAMES.contains(normalized) ? LEGACY_TESTCASE_ID_KEY
                : LEGACY_REMARKS_NAMES.contains(normalized) ? LEGACY_REMARKS_KEY
                : header == null || header.isBlank() ? "Column" : header.trim();
        String candidate = base;
        int suffix = 2;
        while (usedKeys.contains(candidate)) {
            candidate = base + "#" + suffix;
            suffix++;
        }
        return candidate;
    }

    /** Renames the keys of one value map, keeping the order and every key that does not move. */
    static Map<String, String> renamed(Map<String, String> values, Map<String, String> renames) {
        Map<String, String> result = new LinkedHashMap<>();
        values.forEach((key, value) -> result.put(renames.getOrDefault(key, key), value));
        return result;
    }

    /** Rewrites the stored documents of one row; returns 1 when the row changed. */
    private int rewrite(TestCaseRecord row, Map<String, String> renames) {
        Map<String, String> managed = textMap(json.toMapOrEmpty(row.managedJson()));
        Map<String, String> renamedManaged = renamed(managed, renames);
        String managedJson = renamedManaged.equals(managed) ? null : json.toJson(renamedManaged);

        Map<String, Object> raw = json.toMapOrEmpty(row.rawJson());
        boolean rawChanged = renameNested(raw.get("managed"), renames);

        Map<String, Object> formulas = json.toMapOrEmpty(row.formulaJson());
        boolean formulasChanged = renameNested(formulas.get("managed"), renames);

        if (managedJson == null && !rawChanged && !formulasChanged) {
            return 0;
        }
        return caseRepository.rewriteManagedKeys(row.tenantId(), row.id(), managedJson,
                rawChanged ? json.toJson(raw) : null,
                formulasChanged ? json.toJson(formulas) : null);
    }

    private static Map<String, String> textMap(Map<String, Object> source) {
        Map<String, String> result = new LinkedHashMap<>();
        source.forEach((key, value) -> result.put(key, value == null ? null : String.valueOf(value)));
        return result;
    }

    /**
     * Renames the keys of one nested JSON object in place.
     *
     * <p>The target is written from a copy, so a rename that moves a value onto a key another value
     * leaves behind cannot lose either value.
     */
    private static boolean renameNested(Object node, Map<String, String> renames) {
        if (!(node instanceof Map<?, ?> source) || source.isEmpty()) {
            return false;
        }
        Map<String, Object> target = new LinkedHashMap<>();
        boolean changed = false;
        for (Map.Entry<?, ?> entry : source.entrySet()) {
            String key = String.valueOf(entry.getKey());
            String renamed = renames.getOrDefault(key, key);
            changed |= !renamed.equals(key);
            target.put(renamed, entry.getValue());
        }
        if (!changed) {
            return false;
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> mutable = (Map<String, Object>) node;
        mutable.clear();
        mutable.putAll(target);
        return true;
    }
}
