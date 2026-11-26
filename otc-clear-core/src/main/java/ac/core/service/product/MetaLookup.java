package ac.core.service.product;

import ac.core.persistence.MetaRepository;
import ac.core.service.meta.RequiredMeta;
import ac.domain.product.FieldType;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * Resolves the field meta information into the values used by field definitions.
 *
 * <p>Value types are fully meta driven: an item either names a built-in parser kind (the fixed
 * {@link RequiredMeta} ids for text, numbers, dates and booleans) or references another meta set,
 * turning the field into an enumerated value.
 */
@Component
public class MetaLookup {

    private final MetaRepository meta;

    public MetaLookup(MetaRepository meta) {
        this.meta = meta;
    }

    /**
     * Resolved value type.
     *
     * @param id         meta item id
     * @param label      display label
     * @param fieldType  parser kind used at import time
     * @param enumValues allowed values for {@link FieldType#ENUM}, empty otherwise
     */
    public record ValueTypeSpec(String id, String label, FieldType fieldType, List<String> enumValues) {

        public ValueTypeSpec {
            enumValues = List.copyOf(enumValues);
        }
    }

    /**
     * Snapshot of the meta information needed to map product rows.
     *
     * @param valueTypes value type id to specification
     * @param roleLabels role id to label
     * @param tagLabels  tag id to label
     */
    public record Lookup(Map<String, ValueTypeSpec> valueTypes, Map<String, String> roleLabels,
            Map<String, String> tagLabels) {

        public ValueTypeSpec valueType(String id) {
            ValueTypeSpec spec = valueTypes.get(id);
            return spec == null ? new ValueTypeSpec(id, id, FieldType.TEXT, List.of()) : spec;
        }

        public boolean hasValueType(String id) {
            return valueTypes.containsKey(id);
        }

        /** Display label of a tag, falling back to the raw id of a value nothing defines. */
        public String tagLabel(String id) {
            return tagLabels.getOrDefault(id, id);
        }
    }

    public Lookup load(String tenantId) {
        List<MetaRepository.MetaItemRow> allItems = meta.allItems(tenantId);
        Map<String, List<MetaRepository.MetaItemRow>> bySet = new LinkedHashMap<>();
        for (MetaRepository.MetaItemRow item : allItems) {
            bySet.computeIfAbsent(item.setId(), key -> new ArrayList<>()).add(item);
        }

        Map<String, List<String>> enumValues = new LinkedHashMap<>();
        bySet.forEach((setId, items) -> enumValues.put(setId,
                items.stream().filter(MetaRepository.MetaItemRow::enabled)
                        .map(MetaRepository.MetaItemRow::label).toList()));

        Map<String, ValueTypeSpec> valueTypes = new LinkedHashMap<>();
        // the system values keep their parser kind, the values of the built-in set are plain text
        for (String valueTypeSet : List.of(RequiredMeta.VALUE_TYPE_SET_ID,
                RequiredMeta.FIELD_VALUE_TYPE_SET_ID)) {
            for (MetaRepository.MetaItemRow item : bySet.getOrDefault(valueTypeSet, List.of())) {
                if (!item.enabled()) {
                    continue;
                }
                if (item.refSetId() != null && !item.refSetId().isBlank()) {
                    valueTypes.put(item.id(), new ValueTypeSpec(item.id(), item.label(), FieldType.ENUM,
                            enumValues.getOrDefault(item.refSetId(), List.of())));
                } else {
                    valueTypes.put(item.id(), new ValueTypeSpec(item.id(), item.label(),
                            RequiredMeta.valueTypeKind(item.id()).orElse(FieldType.TEXT), List.of()));
                }
            }
        }

        Map<String, String> roleLabels = labels(bySet.getOrDefault(RequiredMeta.FIELD_ROLE_SET_ID, List.of()));
        Map<String, String> tagLabels = new LinkedHashMap<>();
        tagLabels.putAll(labels(bySet.getOrDefault(RequiredMeta.FIELD_TAG_SET_ID, List.of())));
        for (MetaRepository.MetaSetRow set : meta.sets(tenantId)) {
            if (!"TAG".equalsIgnoreCase(set.setType())
                    || RequiredMeta.FIELD_TAG_SET_ID.equals(set.id())) {
                continue;
            }
            tagLabels.putAll(labels(bySet.getOrDefault(set.id(), List.of())));
        }
        return new Lookup(valueTypes, roleLabels, tagLabels);
    }

    private static Map<String, String> labels(List<MetaRepository.MetaItemRow> items) {
        Map<String, String> labels = new LinkedHashMap<>();
        for (MetaRepository.MetaItemRow item : items) {
            if (item.enabled()) {
                labels.put(item.id(), item.label());
            }
        }
        return labels;
    }

    /** Parser kind of a built-in value type id; everything else is text until its item is resolved. */
    public static FieldType baseType(String itemId) {
        return RequiredMeta.valueTypeKind(itemId).orElse(FieldType.TEXT);
    }
}
