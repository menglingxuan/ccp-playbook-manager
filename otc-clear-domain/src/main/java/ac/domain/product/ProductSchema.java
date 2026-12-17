package ac.domain.product;

import ac.domain.ids.Hashing;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Resolved product schema: ordered fields plus lookup helpers.
 *
 * @param id              product id, the identity of the definition inside the tenant
 * @param name            display name
 * @param description     free form description shown in the UI
 * @param strictMatch     when true, imports must match the business field order exactly
 * @param fields          fields ordered by {@link FieldDef#order()}
 * @param byKey           field lookup by internal key
 * @param uniqueField     field flagged as the business key, may be {@code null}
 * @param valueTypeLabels field key to the label of its value type ({@code $FIELD_VALUE_TYPE} and
 *                        {@code _FIELD_VALUE_TYPE} merged), empty for schemas built without meta data
 * @param schemaHash      deterministic fingerprint of the definition
 */
public record ProductSchema(
        String id,
        String name,
        String description,
        boolean strictMatch,
        List<FieldDef> fields,
        Map<String, FieldDef> byKey,
        FieldDef uniqueField,
        Map<String, String> valueTypeLabels,
        String schemaHash) {

    public ProductSchema {
        fields = List.copyOf(fields);
        byKey = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(byKey));
        valueTypeLabels = java.util.Collections.unmodifiableMap(
                new java.util.LinkedHashMap<>(valueTypeLabels == null ? Map.of() : valueTypeLabels));
    }

    /**
     * Builds a schema from unordered field definitions: sorts by order, resolves duplicate header
     * occurrences, validates keys and computes the schema hash.
     *
     * @throws IllegalStateException when keys or the business key field are invalid
     */
    public static ProductSchema assemble(String id, String name, String description,
            List<FieldDef> rawFields) {
        return assemble(id, name, description, false, rawFields);
    }

    /**
     * Builds a schema, including the strict matching flag used by imports.
     *
     * @throws IllegalStateException when keys or the business key field are invalid
     */
    public static ProductSchema assemble(String id, String name, String description, boolean strictMatch,
            List<FieldDef> rawFields) {
        return assemble(id, name, description, strictMatch, rawFields, Map.of());
    }

    /**
     * Builds a schema together with the value type labels of its fields.
     *
     * @param valueTypeLabels field key to value type label, may be empty
     * @throws IllegalStateException when keys or the business key field are invalid
     */
    public static ProductSchema assemble(String id, String name, String description, boolean strictMatch,
            List<FieldDef> rawFields, Map<String, String> valueTypeLabels) {
        if (id == null || id.isBlank()) {
            throw new IllegalStateException("Product id is required");
        }
        List<FieldDef> sorted = new ArrayList<>(rawFields == null ? List.of() : rawFields);
        sorted.sort(Comparator.comparingInt(FieldDef::order));

        Set<String> keys = new LinkedHashSet<>();
        Map<String, Integer> headerCounts = new HashMap<>();
        List<FieldDef> resolved = new ArrayList<>(sorted.size());
        FieldDef uniqueField = null;

        for (FieldDef field : sorted) {
            if (!keys.add(field.key())) {
                throw new IllegalStateException("Duplicate field key '" + field.key() + "' in " + id);
            }
            int occurrence = headerCounts.merge(ColumnNames.key(field.header()), 1, Integer::sum);

            FieldDef def = new FieldDef(field.key(), field.order(), field.header(), field.aliases(),
                    field.type(), field.role(), field.required(), field.businessKey(), field.keyField(),
                    field.format(), field.clonePattern(), occurrence, field.tags(), field.enumValues(),
                    field.blankColumn());

            if (def.isKey()) {
                if (uniqueField != null) {
                    throw new IllegalStateException("Product " + id + " declares more than one key field");
                }
                if (def.type() != FieldType.TEXT) {
                    throw new IllegalStateException("Key field '" + def.key() + "' must be TEXT in " + id);
                }
                uniqueField = def;
            }
            resolved.add(def);
        }

        Map<String, FieldDef> byKey = new LinkedHashMap<>();
        for (FieldDef def : resolved) {
            byKey.put(def.key(), def);
        }
        return new ProductSchema(id, name, description, strictMatch, resolved, byKey, uniqueField,
                valueTypeLabels,
                Hashing.sha256Hex(canonicalForm(id, name, strictMatch, resolved)));
    }

    private static String canonicalForm(String id, String name, boolean strictMatch,
            List<FieldDef> fields) {
        StringBuilder sb = new StringBuilder();
        sb.append(id).append('|').append(name).append('|').append(strictMatch).append('\n');
        for (FieldDef field : fields) {
            sb.append(field.key()).append('|')
                    .append(field.order()).append('|')
                    .append(field.header()).append('|')
                    .append(String.join(",", field.aliases())).append('|')
                    .append(field.type()).append('|')
                    .append(field.role()).append('|')
                    .append(field.required()).append('|')
                    .append(field.businessKey()).append('|')
                    .append(field.keyField()).append('|')
                    .append(field.format()).append('|')
                    .append(field.clonePattern()).append('|')
                    .append(String.join(",", field.tags())).append('|')
                    .append(String.join(",", field.enumValues())).append('\n');
        }
        return sb.toString();
    }

    public Optional<FieldDef> field(String key) {
        return Optional.ofNullable(byKey.get(key));
    }

    public FieldDef requireField(String key) {
        FieldDef def = byKey.get(key);
        if (def == null) {
            throw new IllegalArgumentException("Unknown field '" + key + "' for product " + id);
        }
        return def;
    }

    /**
     * Label of the value type a field uses, e.g. {@code TEXT} or a type the user added to
     * {@code _FIELD_VALUE_TYPE}.
     *
     * @param key      field key
     * @param fallback label used when the schema carries no meta information for the field
     * @return label of the value type, or the fallback
     */
    public String valueTypeLabel(String key, String fallback) {
        String label = valueTypeLabels.get(key);
        return label == null || label.isBlank() ? fallback : label;
    }

    public List<FieldDef> businessFields() {
        return fields.stream().filter(FieldDef::businessKey).toList();
    }

    /** Fields that build the trade block; managed columns are excluded. */
    public List<FieldDef> tradeFields() {
        return fields.stream().filter(field -> field.role() != FieldRole.MANAGED).toList();
    }

    /** Managed columns declared by the product. */
    public List<FieldDef> managedFields() {
        return fields.stream().filter(field -> field.role() == FieldRole.MANAGED).toList();
    }

    /** Required trade fields; managed columns never block an import. */
    public List<FieldDef> requiredFields() {
        return fields.stream()
                .filter(field -> field.required() && field.role() != FieldRole.MANAGED)
                .toList();
    }

    public boolean hasDuplicateHeaders() {
        return fields.stream().anyMatch(FieldDef::hasDuplicateHeader);
    }

    /** True when two trade fields declare the same column name. */
    public boolean hasDuplicateTradeHeaders() {
        return tradeFields().stream().anyMatch(FieldDef::hasDuplicateHeader);
    }

    /** Distinct column names declared more than once by trade fields, in declaration order. */
    public List<String> duplicateTradeHeaders() {
        return tradeFields().stream()
                .filter(FieldDef::hasDuplicateHeader)
                .map(FieldDef::header)
                .distinct()
                .toList();
    }

    /**
     * A product can only be imported when its definition maps every column to a single field.
     *
     * <p>Strict mode matches by position and therefore tolerates duplicated column names; the
     * name based mode of a non strict product cannot tell two equally named columns apart.
     */
    public boolean definitionValid() {
        return strictMatch || !hasDuplicateTradeHeaders();
    }

    public List<String> headers() {
        return fields.stream().map(FieldDef::header).toList();
    }

    public List<String> tradeHeaders() {
        return tradeFields().stream().map(FieldDef::header).toList();
    }
}
