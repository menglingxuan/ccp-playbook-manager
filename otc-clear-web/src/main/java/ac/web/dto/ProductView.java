package ac.web.dto;

import ac.core.service.product.ProductCatalog;
import ac.domain.product.FieldDef;
import ac.domain.product.ProductSchema;
import java.util.List;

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
            List<String> tags) {

        public FieldView {
            tags = List.copyOf(tags);
        }

        public static FieldView of(FieldDef field) {
            return new FieldView(field.key(), field.order(), field.header(), field.type().name(),
                    field.role().name(), field.required(), field.businessKey(), field.isKey(),
                    field.hasDuplicateHeader(), field.tags());
        }
    }

    public static ProductView of(ProductSchema schema) {
        return new ProductView(schema.id(), schema.name(), schema.description(), schema.schemaHash(),
                schema.hasDuplicateHeaders(), schema.definitionValid(),
                schema.fields().stream().map(FieldView::of).toList());
    }

    /** View of a product of the catalogue, including the base product it derives from. */
    public static ProductView of(ProductCatalog.ProductWithBase entry) {
        ProductSchema schema = entry.schema();
        return new ProductView(schema.id(), schema.name(), schema.description(), schema.schemaHash(),
                schema.hasDuplicateHeaders(), schema.definitionValid(),
                schema.fields().stream().map(FieldView::of).toList(),
                entry.baseProductId(), entry.baseProductName());
    }
}
