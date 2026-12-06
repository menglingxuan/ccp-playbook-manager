package ac.core.service.meta;

import ac.domain.ids.Hashing;
import ac.domain.product.FieldType;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Meta values the application itself relies on.
 *
 * <p>The value types and roles below map to the internal {@code FieldType} / {@code FieldRole}
 * enumerations, so they must always exist and must never be renamed, disabled or deleted. Their ids
 * are fixed, so a restored backup and a fresh install agree on them. Everything else in the
 * dictionaries is data the user may maintain freely.
 *
 * <p>{@link #SETS} holds the system sets: the application owns both the set and its values, so the
 * whole set is read only. {@link #BUILT_IN_SETS} holds the sets that always exist but whose values
 * belong to the user: they start empty, allow any number of values, and only the set itself is fixed.
 */
public final class RequiredMeta {

    /** One required value of a built-in set. */
    public record ItemDef(String id, String label, FieldType fieldType, String refSetId, String remark) {
    }

    /** One built-in set with its required values. */
    public record SetDef(String id, String name, String description, List<ItemDef> items) {
    }

    /** One built-in set the user fills: it always exists, its values are ordinary data. */
    public record OwnedSetDef(String id, String name, String description) {
    }

    /** One predefined value format: fixed id, display label, spec and explanation. */
    public record FormatDef(String id, String label, String spec, String remark) {
    }

    public static final String VALUE_TYPE_SET_ID = "10000000-0000-4000-8000-000000000001";
    public static final String FIELD_ROLE_SET_ID = "10000000-0000-4000-8000-000000000002";
    /** The tag dictionary the seed creates; it stays ordinary data the user may rename or delete. */
    public static final String FIELD_TAG_SET_ID = "10000000-0000-4000-8000-000000000003";
    /** Value types the user adds; they extend the system value types but carry no parser of their own. */
    public static final String FIELD_VALUE_TYPE_SET_ID = "10000000-0000-4000-8000-000000000004";
    /** Grouping values for base products, kept empty until the catalogue starts using them. */
    public static final String BASE_PRODUCT_GROUP_SET_ID = "10000000-0000-4000-8000-000000000005";
    /** The value formats the application supports, read only. */
    public static final String VALUE_FORMAT_SET_ID = "10000000-0000-4000-8000-000000000006";
    /**
     * Grouping values for the meta sets the user created: a member names a group and carries the
     * prefix its sets are stored with.
     */
    public static final String META_SET_GROUP_SET_ID = "10000000-0000-4000-8000-000000000008";

    public static final String TEXT_ID = "20000000-0000-4000-8000-000000000001";
    public static final String INTEGER_ID = "20000000-0000-4000-8000-000000000002";
    public static final String DECIMAL_ID = "20000000-0000-4000-8000-000000000003";
    public static final String DATE_ID = "20000000-0000-4000-8000-000000000004";
    public static final String TIME_ID = "20000000-0000-4000-8000-000000000005";
    public static final String DATETIME_ID = "20000000-0000-4000-8000-000000000006";
    public static final String BOOLEAN_ID = "20000000-0000-4000-8000-000000000007";
    /** Epoch timestamps: the text is a number of seconds or milliseconds since 1970-01-01T00:00:00Z. */
    public static final String TIMESTAMP_ID = "20000000-0000-4000-8000-000000000008";

    public static final String BUSINESS_ID = "30000000-0000-4000-8000-000000000001";
    public static final String MANAGED_ID = "30000000-0000-4000-8000-000000000002";

    public static final List<SetDef> SETS = List.of(
            new SetDef(VALUE_TYPE_SET_ID, "$FIELD_VALUE_TYPE", "系统集合：字段取值的类型，应用依赖，只读", List.of(
                    new ItemDef(TEXT_ID, "TEXT", FieldType.TEXT, null,
                            "不存归一化副本，行体积最小；原文即值"),
                    new ItemDef(INTEGER_ID, "INTEGER", FieldType.INTEGER, null,
                            "存整数归一化副本，用于数值排序、范围筛选与稳定哈希"),
                    new ItemDef(DECIMAL_ID, "DECIMAL", FieldType.DECIMAL, null,
                            "存定点小数归一化副本（去尾零），用于精确比较与排序"),
                    new ItemDef(DATE_ID, "DATE", FieldType.DATE, null,
                            "存 ISO 日期归一化副本，用于按日期排序与范围筛选"),
                    new ItemDef(TIME_ID, "TIME", FieldType.TIME, null,
                            "存 ISO 时间归一化副本，用于按时间排序与比较"),
                    new ItemDef(DATETIME_ID, "DATETIME", FieldType.DATETIME, null,
                            "存 ISO 日期时间归一化副本，用于排序与范围筛选"),
                    new ItemDef(TIMESTAMP_ID, "TIMESTAMP", FieldType.TIMESTAMP, null,
                            "纪元时间：文本是秒数或毫秒数，归一化副本换算成 UTC 日期时间，用于排序与范围筛选"),
                    new ItemDef(BOOLEAN_ID, "BOOLEAN", FieldType.BOOLEAN, null,
                            "存布尔归一化副本，统一 TRUE/FALSE 等写法"))),
            new SetDef(FIELD_ROLE_SET_ID, "$FIELD_ROLE_TYPE", "系统集合：字段在交易块中的角色，应用依赖，只读", List.of(
                    new ItemDef(BUSINESS_ID, "BUSINESS", FieldType.TEXT, null, null),
                    new ItemDef(MANAGED_ID, "MANAGED", FieldType.TEXT, null, null))),
            new SetDef(VALUE_FORMAT_SET_ID, "$FIELD_VALUE_FORMAT",
                    "系统集合：字段值格式，成员内容写 TYPE|pattern，应用依赖，只读", List.of()));

    /** Built-in sets the user fills; the seed creates them empty and never touches their values. */
    public static final List<OwnedSetDef> BUILT_IN_SETS = List.of(
            new OwnedSetDef(FIELD_VALUE_TYPE_SET_ID, "_FIELD_VALUE_TYPE",
                    "内置集合：自定义字段值类型，与 $FIELD_VALUE_TYPE 合并成产品字段的值类型总集"),
            new OwnedSetDef(BASE_PRODUCT_GROUP_SET_ID, "_BASE_PRODUCT_GROUP",
                    "内置集合：基产品分组，供产品定义归类使用"),
            new OwnedSetDef(META_SET_GROUP_SET_ID, "_META_SET_GROUP",
                    "内置集合：元数据集合分组，成员内容写分组前缀（前缀自动补下划线，拼在其集合名称前面）"));

    /**
     * The value formats the application ships: display label, {@code TYPE|pattern} spec and note. The
     * specs come from {@link ac.domain.product.FieldFormats}, so the parsers and the dictionary can
     * never disagree; the id is derived from the spec, keeping it stable across releases.
     */
    public static final List<FormatDef> VALUE_FORMATS = ac.domain.product.FieldFormats.groups().stream()
            .flatMap(group -> group.formats().stream())
            .map(format -> new FormatDef(formatId(format.spec()), format.label(), format.spec(),
                    format.note()))
            .toList();

    /** Fixed id of a predefined format, derived from its spec so it never moves. */
    private static String formatId(String spec) {
        return "40000000-0000-4000-8000-"
                + Hashing.prefix(Hashing.sha256Hex(spec), 12).toUpperCase(Locale.ROOT);
    }

    private RequiredMeta() {
    }

    /** Definition of one built-in set. */
    public static Optional<SetDef> set(String setId) {
        return SETS.stream().filter(def -> def.id().equals(setId)).findFirst();
    }

    /** Definition of one set the user fills. */
    public static Optional<OwnedSetDef> ownedSet(String setId) {
        return BUILT_IN_SETS.stream().filter(def -> def.id().equals(setId)).findFirst();
    }

    /** True when the set always exists, so it can never be deleted. */
    public static boolean isFixedSet(String setId) {
        return set(setId).isPresent() || ownedSet(setId).isPresent();
    }

    /** True when the values of the set belong to the user even though the set itself is fixed. */
    public static boolean isOwnedSet(String setId) {
        return ownedSet(setId).isPresent();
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
