package ac.domain.layout;

import ac.domain.product.FieldDef;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Builds the {@code managed_json} storage keys of a product's managed columns.
 *
 * <p>A managed column is simply a field with the managed role: its storage key is the header the user
 * declared, so the import layout, the export, the comparison and the validation all address it by the
 * same name. Duplicated headers get a {@code #n} suffix so no value is silently dropped.
 */
public final class ManagedColumnKeys {

    private ManagedColumnKeys() {
    }

    /** Storage key of one managed column, unique among {@code usedKeys}. */
    public static String storageKey(String header, Set<String> usedKeys) {
        String base = header == null || header.isBlank() ? "Column" : header.trim();
        String candidate = base;
        int suffix = 2;
        while (usedKeys.contains(candidate)) {
            candidate = base + "#" + suffix;
            suffix++;
        }
        return candidate;
    }

    /**
     * Field key to {@code managed_json} storage key for every managed field of the product, in
     * declaration order so duplicated headers get the same {@code #n} suffix as the import layout.
     */
    public static Map<String, String> storageKeys(List<FieldDef> fields) {
        Map<String, String> keys = new LinkedHashMap<>();
        Set<String> used = new LinkedHashSet<>();
        for (FieldDef field : fields) {
            if (!field.isManaged()) {
                continue;
            }
            String storageKey = storageKey(field.header(), used);
            used.add(storageKey);
            keys.put(field.key(), storageKey);
        }
        return keys;
    }
}
