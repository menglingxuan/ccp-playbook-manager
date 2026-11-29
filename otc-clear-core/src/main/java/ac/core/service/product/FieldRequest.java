package ac.core.service.product;

import java.util.List;

/**
 * Field definition request shared by base product and product editing.
 *
 * @param fieldKey      internal key; generated from the header when blank
 * @param header        column header
 * @param displayName   internal display name (not shown in the list)
 * @param aliases       alternative headers
 * @param valueTypeId   id of a VALUE_TYPE meta item
 * @param roleId        id of a FIELD_ROLE meta item
 * @param tags          ids of the tag values
 * @param required      whether the value must be present
 * @param remark        free form note
 * @param sortOrder     1-based order; appended when {@code null}
 * @param validationExpr rule ids combined with {@code AND}, {@code OR}, {@code NOT} and parentheses;
 *                       blank clears the binding
 * @param format        value format spec ({@code TYPE|pattern}) or blank for automatic recognition
 */
public record FieldRequest(
        String fieldKey,
        String header,
        String displayName,
        List<String> aliases,
        String valueTypeId,
        String roleId,
        List<String> tags,
        boolean required,
        String remark,
        Integer sortOrder,
        String validationExpr,
        String format) {

    public FieldRequest {
        aliases = aliases == null ? List.of() : List.copyOf(aliases);
        tags = tags == null ? List.of() : List.copyOf(tags);
    }
}
