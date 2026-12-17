package ac.core.service.product;

import java.util.List;

/** Read models used by the product definition screens. */
public final class ProductViews {

    private ProductViews() {
    }

    /**
     * Product group with its base products.
     *
     * <p>A group is a value of the built-in set {@code _BASE_PRODUCT_GROUP}. {@code id} is
     * {@code null} for the group of the base products whose group value no longer exists.
     */
    public record ProductGroupView(String id, String name, List<BaseProductSummary> baseProducts) {

        public ProductGroupView {
            baseProducts = List.copyOf(baseProducts);
        }
    }

    /**
     * Base product summary.
     *
     * @param fieldMode {@code INHERIT} when the base product owns the field definitions, {@code
     *                  STANDALONE} when every product defines its own fields
     */
    public record BaseProductSummary(String id, String groupId, String groupName, String fieldMode,
            String name,
            String nickName, String description, int sortOrder, long fieldCount, long productCount,
            String schemaHash) {
    }

    /**
     * Base product field.
     *
     * @param blankColumn true when the field was created from a column without a header name: the
     *                    field list marks it and a definition holding one stays in strict mode
     */
    public record BaseFieldView(String id, String fieldKey, String header, String displayName,
            List<String> aliases, String valueTypeId, String valueTypeLabel, String valueType,
            String roleId, String roleLabel, List<String> tags, boolean required, boolean keyField,
            int sortOrder, String remark, String validationExpr, String format, boolean blankColumn) {

        public BaseFieldView {
            aliases = List.copyOf(aliases);
            tags = List.copyOf(tags);
        }
    }

    /** Concrete product summary. */
    /**
     * Concrete product summary.
     *
     * @param blankColumns true when the product holds a field created from a column without a header
     *                     name; such a product stays in strict matching mode
     */
    public record ProductSummary(String id, String baseProductId, String name,
            String nickName, String description, String status, boolean strictMatch, int fieldCount,
            long caseCount, String schemaHash, boolean definitionValid, boolean blankColumns) {
    }

    /**
     * Product field with inheritance information.
     *
     * @param sortOrder       order inside the product, maintained by the product itself
     * @param baseSortOrder   order of the owning base product field, shown as the parent number
     */
    public record ProductFieldView(String id, String baseFieldId, String fieldKey, String header,
            String displayName, List<String> aliases, String valueTypeId, String valueTypeLabel,
            String valueType, String roleId, String roleLabel, List<String> tags, boolean required,
            boolean requiredFromBase, boolean keyField, int sortOrder, int baseSortOrder, String remark,
            String validationExpr, String format, boolean blankColumn) {

        public ProductFieldView {
            aliases = List.copyOf(aliases);
            tags = List.copyOf(tags);
        }
    }

    /** Base product detail. */
    public record BaseProductDetail(BaseProductSummary baseProduct, List<BaseFieldView> fields,
            List<ProductSummary> products) {

        public BaseProductDetail {
            fields = List.copyOf(fields);
            products = List.copyOf(products);
        }
    }

    /** Product detail. */
    public record ProductDetail(ProductSummary product, List<ProductFieldView> fields) {

        public ProductDetail {
            fields = List.copyOf(fields);
        }
    }
}
