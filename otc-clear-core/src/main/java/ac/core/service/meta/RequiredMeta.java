package ac.core.service.meta;

import ac.domain.product.FieldType;
import java.util.List;
import java.util.Optional;

/**
 * Meta values the application itself relies on.
 *
 * <p>The value types and roles below map to the internal {@code FieldType} / {@code FieldRole}
 * enumerations, so they must always exist and must never be renamed, disabled or deleted. Their ids
 * are fixed, so a restored backup and a fresh install agree on them. Everything else in the
 * dictionaries is data the user may maintain freely.
 */
public final class RequiredMeta {

    /** One required value of a built-in set. */
    public record ItemDef(String id, String label, FieldType fieldType, String refSetId) {
    }

    /** One built-in set with its required values. */
    public record SetDef(String id, String name, String description, List<ItemDef> items) {
    }

    public static final String VALUE_TYPE_SET_ID = "10000000-0000-4000-8000-000000000001";
    public static final String FIELD_ROLE_SET_ID = "10000000-0000-4000-8000-000000000002";
    /** The tag dictionary the seed creates; it stays ordinary data the user may rename or delete. */
    public static final String FIELD_TAG_SET_ID = "10000000-0000-4000-8000-000000000003";

    public static final String TEXT_ID = "20000000-0000-4000-8000-000000000001";
    public static final String INTEGER_ID = "20000000-0000-4000-8000-000000000002";
    public static final String DECIMAL_ID = "20000000-0000-4000-8000-000000000003";
    public static final String DATE_ID = "20000000-0000-4000-8000-000000000004";
    public static final String TIME_ID = "20000000-0000-4000-8000-000000000005";
    public static final String DATETIME_ID = "20000000-0000-4000-8000-000000000006";
    public static final String BOOLEAN_ID = "20000000-0000-4000-8000-000000000007";

    public static final String BUSINESS_ID = "30000000-0000-4000-8000-000000000001";
    public static final String MANAGED_ID = "30000000-0000-4000-8000-000000000002";

    public static final List<SetDef> SETS = List.of(
            new SetDef(VALUE_TYPE_SET_ID, "$FIELD_VALUE_TYPE", "系统集合：字段取值的类型，应用依赖，只读", List.of(
                    new ItemDef(TEXT_ID, "TEXT", FieldType.TEXT, null),
                    new ItemDef(INTEGER_ID, "INTEGER", FieldType.INTEGER, null),
                    new ItemDef(DECIMAL_ID, "DECIMAL", FieldType.DECIMAL, null),
                    new ItemDef(DATE_ID, "DATE", FieldType.DATE, null),
                    new ItemDef(TIME_ID, "TIME", FieldType.TIME, null),
                    new ItemDef(DATETIME_ID, "DATETIME", FieldType.DATETIME, null),
                    new ItemDef(BOOLEAN_ID, "BOOLEAN", FieldType.BOOLEAN, null))),
            new SetDef(FIELD_ROLE_SET_ID, "$FIELD_ROLE_TYPE", "系统集合：字段在交易块中的角色，应用依赖，只读", List.of(
                    new ItemDef(BUSINESS_ID, "业务字段", FieldType.TEXT, null),
                    new ItemDef(MANAGED_ID, "管理字段", FieldType.TEXT, null))));

    private RequiredMeta() {
    }

    /** Definition of one built-in set. */
    public static Optional<SetDef> set(String setId) {
        return SETS.stream().filter(def -> def.id().equals(setId)).findFirst();
    }

    /** True when the value belongs to a built-in set and therefore must not change. */
    public static boolean isProtected(String setId, String itemId) {
        return set(setId).map(def -> def.items().stream()
                .anyMatch(item -> item.id().equals(itemId))).orElse(false);
    }

    /** Parser kind of a built-in value type, empty for the items the user defined. */
    public static Optional<FieldType> valueTypeKind(String itemId) {
        return set(VALUE_TYPE_SET_ID).flatMap(def -> def.items().stream()
                .filter(item -> item.id().equals(itemId)).map(ItemDef::fieldType).findFirst());
    }

    /** True when the role is the managed one. */
    public static boolean isManagedRole(String roleId) {
        return MANAGED_ID.equals(roleId);
    }
}
