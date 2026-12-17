package ac.core.service.product;

import ac.core.common.ApiException;
import ac.core.persistence.BaseProductRepository;
import ac.core.persistence.BaseProductRepository.BaseFieldRow;
import ac.core.persistence.BaseProductRepository.BaseProductRow;
import ac.core.persistence.MetaRepository;
import ac.core.persistence.ProductRepository;
import ac.core.persistence.ProductRepository.ProductFieldRow;
import ac.core.persistence.ProductRepository.ProductRow;
import ac.core.service.meta.RequiredMeta;
import ac.domain.product.ColumnNames;
import ac.domain.product.FieldFormats;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;

/**
 * Read-only comparison of the field definitions of two catalogue entries.
 *
 * <p>Either side may be a base product or a product: the fields are compared as definitions, so a base
 * product can be compared with a product derived from it, with another base product or with a product of
 * another base product. Nothing is persisted.
 *
 * <p>Fields are matched by column name, ignoring surrounding whitespace and the case. Duplicated column
 * names are paired in declaration order, the same way an import tells them apart.
 */
@Service
public class ProductFieldCompareService {

    /** Kind of one compared side. */
    public static final String TYPE_BASE = "BASE";
    public static final String TYPE_PRODUCT = "PRODUCT";

    /** Attribute names reported by {@link AttributeDiff#attribute()}. */
    private static final String ATTR_HEADER = "header";
    private static final String ATTR_VALUE_TYPE = "valueType";
    private static final String ATTR_FORMAT = "format";
    private static final String ATTR_ROLE = "role";
    private static final String ATTR_REQUIRED = "required";
    private static final String ATTR_TAGS = "tags";
    private static final String ATTR_ALIASES = "aliases";
    private static final String ATTR_REMARK = "remark";
    private static final String ATTR_VALIDATION = "validationExpr";

    /**
     * One comparable entry of the catalogue.
     *
     * @param type      {@code BASE} or {@code PRODUCT}
     * @param id        internal id
     * @param name      display name
     * @param groupName product group of the base product
     * @param baseName  owning base product name, {@code null} for a base product
     * @param fieldCount declared fields
     */
    public record Source(String type, String id, String name, String groupName, String baseName,
            int fieldCount) {
    }

    /**
     * One compared entry.
     *
     * @param type      {@code BASE} or {@code PRODUCT}
     * @param id        internal id
     * @param name      display name
     * @param groupName product group of the base product
     * @param baseName  owning base product name, {@code null} for a base product
     * @param fieldCount declared fields, before any option is applied
     */
    public record Side(String type, String id, String name, String groupName, String baseName,
            int fieldCount) {
    }

    /**
     * Applied comparison options.
     *
     * @param compareOrder   true when a different position counts as a difference
     * @param excludeManaged true when the managed columns are left out
     * @param ignoreCase     true when text attributes and column names compare case insensitively
     * @param ignoreRequired true when a required / optional difference is not reported
     */
    public record Options(boolean compareOrder, boolean excludeManaged, boolean ignoreCase,
            boolean ignoreRequired) {
    }

    /**
     * One differing attribute of a matched field.
     *
     * @param attribute  {@code header}, {@code valueType}, {@code role}, {@code required}, {@code tags},
     *                   {@code aliases}, {@code remark} or {@code validationExpr}
     * @param leftValue  readable left value
     * @param rightValue readable right value
     */
    public record AttributeDiff(String attribute, String leftValue, String rightValue) {
    }

    /**
     * One field of the union of both sides.
     *
     * @param key           the matched column key
     * @param leftFieldKey  field key on the left, {@code null} when the field is right only
     * @param rightFieldKey field key on the right, {@code null} when the field is left only
     * @param leftHeader    column header on the left, {@code null} when missing
     * @param rightHeader   column header on the right, {@code null} when missing
     * @param leftIndex     1-based position on the left, 0 when missing
     * @param rightIndex    1-based position on the right, 0 when missing
     * @param managed       true when either side declares the field as a managed column
     * @param status        {@code SAME}, {@code DIFFERENT}, {@code MOVED}, {@code LEFT_ONLY} or
     *                      {@code RIGHT_ONLY}
     * @param attributes    differing attributes, empty unless the field matched and differs
     */
    public record FieldRow(String key, String leftFieldKey, String rightFieldKey, String leftHeader,
            String rightHeader, int leftIndex, int rightIndex, boolean managed, boolean leftKeyField,
            boolean leftBlankColumn, boolean rightKeyField, boolean rightBlankColumn, String status,
            List<AttributeDiff> attributes) {

        public FieldRow {
            attributes = List.copyOf(attributes);
        }
    }

    /**
     * Counters shown at the top of the panel.
     *
     * @param fieldsCompared  fields matched on both sides
     * @param fieldsSame      matched fields without any difference
     * @param fieldsDifferent matched fields with a differing attribute
     * @param fieldsMoved     matched fields that only changed position
     * @param fieldsLeftOnly  fields only the left side declares
     * @param fieldsRightOnly fields only the right side declares
     * @param managedExcluded distinct fields left out by the exclude option, counted once per name
     * @param orderDifferent  true when at least one matched field changed position
     */
    public record Summary(int fieldsCompared, int fieldsSame, int fieldsDifferent, int fieldsMoved,
            int fieldsLeftOnly, int fieldsRightOnly, int managedExcluded, boolean orderDifferent) {
    }

    /**
     * Comparison result.
     *
     * @param left    left side
     * @param right   right side
     * @param options applied options
     * @param fields  union of the fields, left order first
     * @param summary counters
     */
    public record Result(Side left, Side right, Options options, List<FieldRow> fields, Summary summary) {

        public Result {
            fields = List.copyOf(fields);
        }
    }

    private final BaseProductRepository bases;
    private final ProductRepository products;
    private final MetaRepository meta;
    private final MetaLookup metaLookup;

    public ProductFieldCompareService(BaseProductRepository bases, ProductRepository products,
            MetaRepository meta, MetaLookup metaLookup) {
        this.bases = bases;
        this.products = products;
        this.meta = meta;
        this.metaLookup = metaLookup;
    }

    /**
     * Entries the compare dialog offers: every base product first, then every product of the tenant.
     *
     * <p>Either side of a comparison may be any of them, so a base product can be compared with a
     * product, with another base product, or two products of different base products with each other.
     */
    public List<Source> sources(String tenantId) {
        Map<String, String> groupNames = groupNames(tenantId);
        List<Source> sources = new ArrayList<>();
        for (BaseProductRow base : bases.listAll(tenantId)) {
            sources.add(new Source(TYPE_BASE, base.id(), base.name(),
                    groupNames.getOrDefault(base.groupId(), ""), null,
                    bases.listFields(tenantId, base.id()).size()));
            for (ProductRow product : products.listByBaseProduct(tenantId, base.id())) {
                sources.add(new Source(TYPE_PRODUCT, product.id(), product.name(),
                        groupNames.getOrDefault(base.groupId(), ""), base.name(),
                        products.listFields(tenantId, product.id()).size()));
            }
        }
        return List.copyOf(sources);
    }

    /**
     * Compares the field definitions of two catalogue entries.
     *
     * @param request both sides and the comparison options
     */
    public Result compare(String tenantId, Request request) {
        if (request == null) {
            throw ApiException.invalid("Choose the definitions to compare");
        }
        String left = requireType(request.leftType());
        String right = requireType(request.rightType());
        String leftId = request.leftId();
        String rightId = request.rightId();
        if (leftId == null || leftId.isBlank() || rightId == null || rightId.isBlank()) {
            throw ApiException.invalid("Choose the definition to compare on both sides");
        }
        if (left.equals(right) && leftId.equals(rightId)) {
            throw ApiException.invalid("Choose two different definitions");
        }
        // ignoring case is the default: a column named "Trade ID" and "trade id" are the same column
        boolean ignoreCase = request.ignoreCase() == null || request.ignoreCase();
        // a derived product may tighten required on its own, so that difference is ignored by default
        boolean ignoreRequired = request.ignoreRequired() == null || request.ignoreRequired();
        Options options = new Options(Boolean.TRUE.equals(request.compareOrder()),
                Boolean.TRUE.equals(request.excludeManaged()), ignoreCase, ignoreRequired);

        MetaLookup.Lookup lookup = metaLookup.load(tenantId);
        Loaded leftSide = load(tenantId, left, leftId);
        Loaded rightSide = load(tenantId, right, rightId);

        // one excluded column counts once even though it was dropped on both sides
        Set<String> excludedKeys = new LinkedHashSet<>();
        List<SideField> leftFields = sideFields(leftSide, lookup, options.excludeManaged(), ignoreCase,
                excludedKeys);
        List<SideField> rightFields = sideFields(rightSide, lookup, options.excludeManaged(), ignoreCase,
                excludedKeys);

        List<FieldRow> rows = new ArrayList<>();
        int compared = 0;
        int same = 0;
        int different = 0;
        int moved = 0;
        int leftOnly = 0;
        int rightOnly = 0;

        // duplicated column names are paired in declaration order, so a repeated header stays aligned
        Map<String, Deque<SideField>> pending = new LinkedHashMap<>();
        for (SideField field : rightFields) {
            pending.computeIfAbsent(field.matchKey(ignoreCase), key -> new ArrayDeque<>())
                    .add(field);
        }
        Set<SideField> matched = new LinkedHashSet<>();
        for (SideField field : leftFields) {
            Deque<SideField> queue = pending.get(field.matchKey(ignoreCase));
            SideField counterpart = queue == null ? null : queue.poll();
            String rowKey = field.matchKey(ignoreCase);
            if (counterpart == null) {
                leftOnly++;
                rows.add(new FieldRow(rowKey, field.key(), null, field.header(), null,
                        field.index(), 0, field.managed(), field.keyField(), field.blankColumn(),
                        false, false, "LEFT_ONLY", List.of()));
                continue;
            }
            matched.add(counterpart);
            compared++;
            List<AttributeDiff> attributes = differences(field, counterpart, ignoreCase,
                    options.ignoreRequired());
            boolean orderDiffers = options.compareOrder() && field.index() != counterpart.index();
            String status;
            if (!attributes.isEmpty()) {
                different++;
                status = "DIFFERENT";
            } else if (orderDiffers) {
                moved++;
                status = "MOVED";
            } else {
                same++;
                status = "SAME";
            }
            rows.add(new FieldRow(rowKey, field.key(), counterpart.key(), field.header(),
                    counterpart.header(), field.index(), counterpart.index(),
                    field.managed() || counterpart.managed(), field.keyField(), field.blankColumn(),
                    counterpart.keyField(), counterpart.blankColumn(), status, attributes));
        }
        for (SideField field : rightFields) {
            if (matched.contains(field)) {
                continue;
            }
            rightOnly++;
            rows.add(new FieldRow(field.matchKey(ignoreCase), null, field.key(), null,
                    field.header(), 0, field.index(), field.managed(), false, false, field.keyField(),
                    field.blankColumn(), "RIGHT_ONLY", List.of()));
        }

        return new Result(leftSide.side(), rightSide.side(), options, rows,
                new Summary(compared, same, different, moved, leftOnly, rightOnly, excludedKeys.size(),
                        moved > 0));
    }

    /**
     * Comparison request.
     *
     * @param leftType       {@code BASE} or {@code PRODUCT}
     * @param leftId         internal id of the left entry
     * @param rightType      {@code BASE} or {@code PRODUCT}
     * @param rightId        internal id of the right entry
     * @param compareOrder   true when a different position counts as a difference
     * @param excludeManaged true when the managed columns are left out
     * @param ignoreCase     true (default) when text attributes and column names compare case
     *                       insensitively; {@code null} keeps the default
     * @param ignoreRequired true (default) when a required / optional difference is not reported;
     *                       {@code null} keeps the default
     */
    public record Request(String leftType, String leftId, String rightType, String rightId,
            Boolean compareOrder, Boolean excludeManaged, Boolean ignoreCase, Boolean ignoreRequired) {
    }

    /** One loaded side: the header shown in the panel plus the raw rows. */
    private record Loaded(Side side, int fieldCount, BaseProductRow base, ProductRow product,
            List<BaseFieldRow> baseFields, List<ProductFieldRow> productFields) {
    }

    private Loaded load(String tenantId, String type, String id) {
        if (TYPE_BASE.equals(type)) {
            BaseProductRow row = bases.findById(tenantId, id)
                    .orElseThrow(() -> ApiException.notFound("Base product " + id + " does not exist"));
            List<BaseFieldRow> fields = bases.listFields(tenantId, row.id());
            return new Loaded(new Side(TYPE_BASE, row.id(), row.name(),
                    groupNames(tenantId).getOrDefault(row.groupId(), ""), null, fields.size()),
                    fields.size(), row, null, fields, List.of());
        }
        ProductRow row = products.findById(tenantId, id)
                .orElseThrow(() -> ApiException.notFound("Product " + id + " does not exist"));
        BaseProductRow base = bases.findById(tenantId, row.baseProductId()).orElse(null);
        List<ProductFieldRow> fields = products.listFields(tenantId, row.id());
        return new Loaded(new Side(TYPE_PRODUCT, row.id(), row.name(),
                base == null ? "" : groupNames(tenantId).getOrDefault(base.groupId(), ""),
                base == null ? null : base.name(), fields.size()),
                fields.size(), base, row, List.of(), fields);
    }

    private Map<String, String> groupNames(String tenantId) {
        Map<String, String> names = new LinkedHashMap<>();
        for (MetaRepository.MetaItemRow group : meta.items(tenantId, RequiredMeta.BASE_PRODUCT_GROUP_SET_ID)) {
            names.put(group.id(), group.label());
        }
        return names;
    }

    /** One field of one side, already resolved into the values the panel shows. */
    private record SideField(String key, String header, String valueTypeId, String valueTypeLabel,
            String format, String formatLabel, String roleId, String roleLabel, boolean required,
            List<String> aliases, List<String> tagLabels, String remark, String validationExpr, int index,
            boolean managed, boolean keyField, boolean blankColumn) {

        /**
         * Identity used to pair the field with its counterpart: the column name, optionally ignoring
         * the surrounding whitespace and the case.
         *
         * @param ignoreCase true when the surrounding whitespace and the case are ignored
         */
        String matchKey(boolean ignoreCase) {
            return ignoreCase ? ColumnNames.key(header) : header.strip();
        }
    }

    private List<SideField> sideFields(Loaded side, MetaLookup.Lookup lookup, boolean excludeManaged,
            boolean ignoreCase, Set<String> excludedKeys) {
        List<SideField> fields = new ArrayList<>();
        int index = 0;
        if (side.product() == null) {
            for (BaseFieldRow field : side.baseFields()) {
                index++;
                addSideField(fields, excludedKeys, ignoreCase, excludeManaged,
                        sideField(field.fieldKey(), field.header(), field.valueTypeId(), field.roleId(),
                                field.required(), field.aliases(), field.tags(), field.remark(),
                                field.validationExpr(), field.formatHint(), index, field.keyFlag(),
                                field.blankColumn(), lookup));
            }
            return fields;
        }
        for (ProductFieldRow field : side.productFields()) {
            index++;
            addSideField(fields, excludedKeys, ignoreCase, excludeManaged,
                    sideField(field.fieldKey(), field.header(), field.valueTypeId(), field.roleId(),
                            field.required(), field.aliases(), field.tags(), field.remark(),
                            field.validationExpr(), field.formatHint(), index, field.keyFlag(),
                            field.blankColumn(), lookup));
        }
        return fields;
    }

    private static void addSideField(List<SideField> fields, Set<String> excludedKeys,
            boolean ignoreCase, boolean excludeManaged, SideField field) {
        if (excludeManaged && field.managed()) {
            excludedKeys.add(field.matchKey(ignoreCase));
            return;
        }
        fields.add(field);
    }

    private static SideField sideField(String key, String header, String valueTypeId, String roleId,
            boolean required, List<String> aliases, List<String> tagIds, String remark,
            String validationExpr, String formatHint, int index, boolean keyField, boolean blankColumn,
            MetaLookup.Lookup lookup) {
        List<String> tagLabels = tagIds == null ? List.of()
                : tagIds.stream().map(lookup::tagLabel).toList();
        // a field without a spec is read with the default of its type, so both sides compare that
        String format = FieldFormats.effective(lookup.valueType(valueTypeId).fieldType(), formatHint);
        String formatLabel = format.isEmpty() ? ""
                : FieldFormats.bySpec(format).map(FieldFormats.Definition::label)
                        .orElse(FieldFormats.patternOf(format));
        return new SideField(key, header == null ? "" : header, valueTypeId,
                lookup.valueType(valueTypeId).label(), format, formatLabel, roleId,
                lookup.roleLabels().getOrDefault(roleId, roleId), required,
                aliases == null ? List.of() : List.copyOf(aliases), tagLabels,
                remark == null ? "" : remark, validationExpr == null ? "" : validationExpr,
                index, RequiredMeta.isManagedRole(roleId), keyField, blankColumn);
    }

    /** Attribute differences of a matched pair, in the order the panel shows them. */
    private static List<AttributeDiff> differences(SideField left, SideField right, boolean ignoreCase,
            boolean ignoreRequired) {
        List<AttributeDiff> diffs = new ArrayList<>();
        add(diffs, ATTR_HEADER, left.header(), right.header(),
                !sameHeader(left.header(), right.header(), ignoreCase));
        add(diffs, ATTR_VALUE_TYPE, left.valueTypeLabel(), right.valueTypeLabel(),
                !left.valueTypeId().equals(right.valueTypeId()));
        add(diffs, ATTR_FORMAT, left.formatLabel(), right.formatLabel(),
                !left.format().equals(right.format()));
        add(diffs, ATTR_ROLE, left.roleLabel(), right.roleLabel(),
                !left.roleId().equals(right.roleId()));
        // a derived product may tighten required on its own, so the flag is optional in the diff
        if (!ignoreRequired) {
            add(diffs, ATTR_REQUIRED, yesNo(left.required()), yesNo(right.required()),
                    left.required() != right.required());
        }
        add(diffs, ATTR_TAGS, join(left.tagLabels()), join(right.tagLabels()),
                !sameText(join(left.tagLabels()), join(right.tagLabels()), ignoreCase));
        add(diffs, ATTR_ALIASES, join(left.aliases()), join(right.aliases()),
                !sameText(join(left.aliases()), join(right.aliases()), ignoreCase));
        add(diffs, ATTR_REMARK, left.remark(), right.remark(),
                !sameText(left.remark(), right.remark(), ignoreCase));
        add(diffs, ATTR_VALIDATION, left.validationExpr(), right.validationExpr(),
                !sameText(left.validationExpr(), right.validationExpr(), ignoreCase));
        return diffs;
    }

    /** Column names equal once the surrounding whitespace is dropped, and the case when asked. */
    private static boolean sameHeader(String left, String right, boolean ignoreCase) {
        return ignoreCase ? ColumnNames.key(left).equals(ColumnNames.key(right))
                : strip(left).equals(strip(right));
    }

    private static String strip(String text) {
        return text == null ? "" : text.strip();
    }

    private static void add(List<AttributeDiff> diffs, String attribute, String left, String right,
            boolean differs) {
        if (differs) {
            diffs.add(new AttributeDiff(attribute, left, right));
        }
    }

    private static String yesNo(boolean value) {
        return value ? "true" : "false";
    }

    private static String join(List<String> values) {
        return values == null || values.isEmpty() ? "" : String.join(", ", values);
    }

    private static boolean sameText(String left, String right, boolean ignoreCase) {
        String l = left == null ? "" : left;
        String r = right == null ? "" : right;
        return ignoreCase ? l.equalsIgnoreCase(r) : l.equals(r);
    }

    private static String requireType(String raw) {
        String type = raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT);
        if (TYPE_BASE.equals(type) || TYPE_PRODUCT.equals(type)) {
            return type;
        }
        throw ApiException.invalid("Compare type must be " + TYPE_BASE + " or " + TYPE_PRODUCT);
    }
}
