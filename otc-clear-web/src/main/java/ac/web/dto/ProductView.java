package ac.web.dto;

import ac.core.service.product.ProductCatalog;
import ac.domain.product.FieldDef;
import ac.domain.product.ProductSchema;
import java.util.List;
import java.util.Map;

/**
 * Runtime product schema view used by import, export and the context banner.
 *
 * @param id                product id
 * @param name              display name
 * @param description       description
 * @param schemaHash        definition fingerprint
 * @param duplicateHeaders  true when the product declares duplicated headers
 * @param definitionValid   true when imports can map every column of the definition
 * @param fields            ordered fields
 * @param baseProductId     base product the product derives from, {@code null} when unknown
 * @param baseProductName   display name of that base product, used to group product pickers
 */
public record ProductView(
        String id,
        String name,
        String description,
        String schemaHash,
        boolean duplicateHeaders,
        boolean definitionValid,
        List<FieldView> fields,
        String baseProductId,
        String baseProductName) {

    public ProductView {
        fields = List.copyOf(fields);
    }

    /** View without the owning base product, for callers that only need the definition. */
    public ProductView(String id, String name, String description, String schemaHash,
            boolean duplicateHeaders, boolean definitionValid, List<FieldView> fields) {
        this(id, name, description, schemaHash, duplicateHeaders, definitionValid, fields, null, null);
    }

    /**
     * One resolved field.
     *
     * @param key           internal key
     * @param order         1-based order
     * @param header        header text
     * @param type          logical value type
     * @param role          trade or key role
     * @param required      whether the value must be present
     * @param businessKey   whether the field contributes to the business id
     * @param keyField      whether the field is the unique key of the product
     * @param duplicate     true when another field shares the header
     * @param tags          field tags
     * @param enumValues      allowed values for an {@code ENUM} field, empty otherwise
     * @param valueTypeLabel  label of the value type the definition picked, blank when unknown
     * @param blankColumn     true when the field was created from a column without a header name
     */
    public record FieldView(
            String key,
            int order,
            String header,
            String type,
            String role,
            boolean required,
            boolean businessKey,
            boolean keyField,
            boolean duplicate,
            List<String> tags,
            List<String> enumValues,
            String valueTypeLabel,
            boolean blankColumn) {

        public FieldView {
            tags = List.copyOf(tags);
            enumValues = List.copyOf(enumValues);
            valueTypeLabel = valueTypeLabel == null ? "" : valueTypeLabel;
        }

        public static FieldView of(FieldDef field, String valueTypeLabel) {
            return new FieldView(field.key(), field.order(), field.header(), field.type().name(),
                    field.role().name(), field.required(), field.businessKey(), field.isKey(),
                    field.hasDuplicateHeader(), field.tags(), field.enumValues(), valueTypeLabel,
                    field.blankColumn());
        }
    }

    public static ProductView of(ProductSchema schema) {
        return new ProductView(schema.id(), schema.name(), schema.description(), schema.schemaHash(),
                schema.hasDuplicateHeaders(), schema.definitionValid(), fieldViews(schema));
    }

    /** View of a product of the catalogue, including the base product it derives from. */
    public static ProductView of(ProductCatalog.ProductWithBase entry) {
        ProductSchema schema = entry.schema();
        return new ProductView(schema.id(), schema.name(), schema.description(), schema.schemaHash(),
                schema.hasDuplicateHeaders(), schema.definitionValid(), fieldViews(schema),
                entry.baseProductId(), entry.baseProductName());
    }

    private static List<FieldView> fieldViews(ProductSchema schema) {
        Map<String, String> labels = schema.valueTypeLabels();
        return schema.fields().stream()
                .map((field) -> FieldView.of(field, labels.get(field.key())))
                .toList();
    }
}
