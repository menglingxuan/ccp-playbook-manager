package ac.core.service.cases;

import ac.core.common.JsonSupport;
import ac.core.common.TimeProvider;
import ac.core.persistence.BaseProductRepository;
import ac.core.persistence.ProductRepository;
import ac.core.persistence.SettingRepository;
import ac.core.persistence.TestCaseRecord;
import ac.core.persistence.TestCaseRepository;
import ac.core.service.product.ProductCatalog;
import ac.domain.product.ProductSchema;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * Renames the managed columns the sample catalogue shipped with to their current names.
 *
 * <p>The first releases of the sample definitions named the two managed columns {@code _TestCaseId}
 * and {@code _Remarks}. Managed columns are stored under their header, so renaming a column also has
 * to move the stored values of every case that was imported before the rename. The rewrite is
 * idempotent and runs once per tenant, guarded by {@link #SETTING_KEY}; a definition that already has
 * a field with the target header is left untouched, so a column the user named deliberately never
 * collides.
 */
@Component
public class LegacyManagedHeaderMigration implements ApplicationRunner {

    /** Version of this rename, stored per tenant so the rewrite runs once. */
    static final String VERSION = "case-id-remark-v1";

    static final String SETTING_KEY = "identity.legacyHeadersVersion";

    /** Old sample header to the name the sample definitions use now. */
    static final Map<String, String> RENAMES = Map.of(
            "_TestCaseId", "Case Id",
            "_Remarks", "Remark");

    private static final Logger log = LoggerFactory.getLogger(LegacyManagedHeaderMigration.class);

    private static final int CHUNK = 500;

    private final BaseProductRepository baseRepository;
    private final ProductRepository productRepository;
    private final TestCaseRepository caseRepository;
    private final SettingRepository settings;
    private final ProductCatalog catalog;
    private final JsonSupport json;
    private final TimeProvider time;

    public LegacyManagedHeaderMigration(BaseProductRepository baseRepository,
            ProductRepository productRepository, TestCaseRepository caseRepository,
            SettingRepository settings, ProductCatalog catalog, JsonSupport json, TimeProvider time) {
        this.baseRepository = baseRepository;
        this.productRepository = productRepository;
        this.caseRepository = caseRepository;
        this.settings = settings;
        this.catalog = catalog;
        this.json = json;
        this.time = time;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            int updated = migrateAll();
            if (updated > 0) {
                log.info("Renamed {} field rows of the legacy sample columns", updated);
            }
        } catch (RuntimeException e) {
            // never block the startup: the rename runs again on the next start
            log.warn("Legacy managed header migration failed: {}", e.getMessage());
        }
    }

    /** Runs the rename for every tenant that has not been migrated yet; returns the rows touched. */
    public int migrateAll() {
        int total = 0;
        for (String tenantId : productRepository.listTenantIds()) {
            if (VERSION.equals(settings.find(tenantId, SETTING_KEY).orElse(""))) {
                continue;
            }
            total += migrate(tenantId);
            settings.put(tenantId, SETTING_KEY, VERSION, time.nowUtc());
        }
        return total;
    }

    /** Runs the rename for one tenant regardless of the stored version; returns the rows touched. */
    public int migrate(String tenantId) {
        int updated = renameBaseFields(tenantId);
        updated += renameOwnProductFields(tenantId);
        updated += rewriteCases(tenantId);
        if (updated > 0) {
            refreshHashes(tenantId);
        }
        return updated;
    }

    /** Renames the base fields and their copies in the derived products. */
    private int renameBaseFields(String tenantId) {
        int updated = 0;
        for (BaseProductRepository.BaseProductRow base : baseRepository.listAll(tenantId)) {
            List<BaseProductRepository.BaseFieldRow> fields = baseRepository.listFields(tenantId, base.id());
            Map<String, String> renames = renames(fields.stream()
                    .map(BaseProductRepository.BaseFieldRow::header).toList());
            if (renames.isEmpty()) {
                continue;
            }
            for (BaseProductRepository.BaseFieldRow field : fields) {
                String target = renames.get(field.header());
                if (target == null) {
                    continue;
                }
                baseRepository.updateField(new BaseProductRepository.BaseFieldRow(field.id(), field.tenantId(),
                        field.baseProductId(), field.fieldKey(), target,
                        displayName(field.displayName(), field.header(), target),
                        field.aliases(), field.valueTypeId(), field.roleId(), field.tags(), field.required(),
                        field.businessKey(), field.keyFlag(), field.sortOrder(), field.remark(),
                        field.formatHint(), field.clonePattern(), field.validationExpr(),
                        field.blankColumn()), time.nowUtc());
                updated++;
                updated += renameCopies(tenantId, field.id(), field.header(), target);
            }
        }
        return updated;
    }

    /** Renames the copies of one base field inside every derived product. */
    private int renameCopies(String tenantId, String baseFieldId, String oldHeader, String target) {
        int updated = 0;
        for (ProductRepository.ProductRow product : productRepository.listActive(tenantId)) {
            for (ProductRepository.ProductFieldRow copy : productRepository.listFields(tenantId, product.id())) {
                if (!baseFieldId.equals(copy.baseFieldId()) || target.equals(copy.header())) {
                    continue;
                }
                productRepository.updateField(new ProductRepository.ProductFieldRow(copy.id(), copy.tenantId(),
                        copy.productId(), copy.baseFieldId(), copy.fieldKey(), target,
                        displayName(copy.displayName(), oldHeader, target), copy.aliases(), copy.valueTypeId(),
                        copy.roleId(), copy.tags(), copy.required(), copy.businessKey(), copy.keyFlag(),
                        copy.sortOrder(), copy.remark(), copy.formatHint(), copy.clonePattern(),
                        copy.validationExpr(), copy.blankColumn()), time.nowUtc());
                updated++;
            }
        }
        return updated;
    }

    /** Renames the fields a product defines itself, which a standalone base product leaves to it. */
    private int renameOwnProductFields(String tenantId) {
        int updated = 0;
        for (ProductRepository.ProductRow product : productRepository.listActive(tenantId)) {
            List<ProductRepository.ProductFieldRow> fields = productRepository.listFields(tenantId, product.id());
            Map<String, String> renames = renames(fields.stream()
                    .map(ProductRepository.ProductFieldRow::header).toList());
            if (renames.isEmpty()) {
                continue;
            }
            for (ProductRepository.ProductFieldRow field : fields) {
                String target = renames.get(field.header());
                if (target == null || field.baseFieldId() != null) {
                    continue;
                }
                productRepository.updateField(new ProductRepository.ProductFieldRow(field.id(), field.tenantId(),
                        field.productId(), field.baseFieldId(), field.fieldKey(), target,
                        displayName(field.displayName(), field.header(), target), field.aliases(),
                        field.valueTypeId(), field.roleId(), field.tags(), field.required(), field.businessKey(),
                        field.keyFlag(), field.sortOrder(), field.remark(), field.formatHint(),
                        field.clonePattern(), field.validationExpr(), field.blankColumn()), time.nowUtc());
                updated++;
            }
        }
        return updated;
    }

    /**
     * Old header to the name it gets now, for one definition.
     *
     * <p>A header is only renamed when the definition does not already declare the target name, so a
     * column the user created with that name keeps its own meaning.
     */
    static Map<String, String> renames(List<String> headers) {
        Map<String, String> present = headers.stream()
                .filter(header -> header != null && !header.isBlank())
                .collect(Collectors.toMap(Function.identity(), Function.identity(), (left, right) -> left,
                        LinkedHashMap::new));
        Map<String, String> renames = new LinkedHashMap<>();
        present.keySet().forEach(header -> {
            String target = RENAMES.get(header);
            if (target != null && !present.containsKey(target)) {
                renames.put(header, target);
            }
        });
        return renames;
    }

    /** The display name follows the header only when it echoed it, a custom one is kept. */
    private static String displayName(String displayName, String oldHeader, String target) {
        return displayName == null || displayName.isBlank() || displayName.equals(oldHeader)
                ? target : displayName;
    }

    /** Rewrites the managed keys of every stored case document; returns the rows touched. */
    private int rewriteCases(String tenantId) {
        int updated = 0;
        for (ProductRepository.ProductRow product : productRepository.listActive(tenantId)) {
            String afterId = "";
            while (true) {
                List<TestCaseRecord> chunk = caseRepository.pageByProduct(tenantId, product.id(), afterId, CHUNK);
                if (chunk.isEmpty()) {
                    break;
                }
                for (TestCaseRecord row : chunk) {
                    afterId = row.id();
                    updated += rewrite(row);
                }
            }
        }
        return updated;
    }

    /** Rewrites the stored documents of one row; returns 1 when the row changed. */
    private int rewrite(TestCaseRecord row) {
        Map<String, String> managed = textMap(json.toMapOrEmpty(row.managedJson()));
        Map<String, String> renamedManaged = renamed(managed);
        String managedJson = renamedManaged.equals(managed) ? null : json.toJson(renamedManaged);

        Map<String, Object> raw = json.toMapOrEmpty(row.rawJson());
        boolean rawChanged = renameNested(raw.get("managed"));

        Map<String, Object> formulas = json.toMapOrEmpty(row.formulaJson());
        boolean formulasChanged = renameNested(formulas.get("managed"));

        if (managedJson == null && !rawChanged && !formulasChanged) {
            return 0;
        }
        return caseRepository.rewriteManagedKeys(row.tenantId(), row.id(), managedJson,
                rawChanged ? json.toJson(raw) : null,
                formulasChanged ? json.toJson(formulas) : null);
    }

    private static Map<String, String> renamed(Map<String, String> values) {
        Map<String, String> result = new LinkedHashMap<>();
        values.forEach((key, value) -> result.put(RENAMES.getOrDefault(key, key), value));
        return result;
    }

    private static Map<String, String> textMap(Map<String, Object> source) {
        Map<String, String> result = new LinkedHashMap<>();
        source.forEach((key, value) -> result.put(key, value == null ? null : String.valueOf(value)));
        return result;
    }

    /** Renames the keys of one nested JSON object in place, from a copy so no value is lost. */
    private static boolean renameNested(Object node) {
        if (!(node instanceof Map<?, ?> source) || source.isEmpty()) {
            return false;
        }
        Map<String, Object> target = new LinkedHashMap<>();
        boolean changed = false;
        for (Map.Entry<?, ?> entry : source.entrySet()) {
            String key = String.valueOf(entry.getKey());
            String renamed = RENAMES.getOrDefault(key, key);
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

    /** Recomputes the definition fingerprints of every base product and product of one tenant. */
    private void refreshHashes(String tenantId) {
        catalog.invalidate(tenantId);
        for (BaseProductRepository.BaseProductRow base : baseRepository.listAll(tenantId)) {
            ProductSchema schema = catalog.baseSchema(tenantId, base.id());
            baseRepository.updateSchemaHash(base.id(), schema.schemaHash(), time.nowUtc());
        }
        for (ProductRepository.ProductRow product : productRepository.listActive(tenantId)) {
            ProductSchema schema = catalog.require(tenantId, product.id());
            productRepository.updateSchemaHash(product.id(), schema.schemaHash(), time.nowUtc());
        }
        catalog.invalidate(tenantId);
    }
}
