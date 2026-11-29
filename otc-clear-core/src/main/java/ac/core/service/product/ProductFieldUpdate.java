package ac.core.service.product;

import java.util.List;

/**
 * Product level field update.
 *
 * <p>A field inherited from the base product only accepts the overrides below; {@code null} definition
 * columns keep the inherited value. A field the product defines itself also accepts the definition, so
 * the same request can rename it or change its value type.
 *
 * @param required  required flag; inherited required fields cannot be relaxed
 * @param sortOrder display order within the product
 * @param tags      tags shown for this product
 * @param remark    product specific note
 * @param validationExpr validation expression override; {@code null} keeps the inherited one, a blank
 *                       string removes the binding
 * @param fieldKey  internal key, only for a field the product defines itself
 * @param header    column header, only for a field the product defines itself
 * @param aliases   alternative headers, only for a field the product defines itself
 * @param valueTypeId value type id, only for a field the product defines itself
 * @param roleId    role type id, only for a field the product defines itself
 * @param format    value format spec, only for a field the product defines itself; {@code null} keeps
 *                  the stored one, a blank string removes it
 */
public record ProductFieldUpdate(boolean required, int sortOrder, List<String> tags, String remark,
        String validationExpr, String fieldKey, String header, List<String> aliases, String valueTypeId,
        String roleId, String format) {

    public ProductFieldUpdate {
        tags = tags == null ? List.of() : List.copyOf(tags);
    }

    /** True when the request also carries the definition, which only an owned field may change. */
    public boolean definesField() {
        return (fieldKey != null && !fieldKey.isBlank()) || (header != null && !header.isBlank())
                || (valueTypeId != null && !valueTypeId.isBlank()) || (roleId != null && !roleId.isBlank())
                || aliases != null || format != null;
    }
}
