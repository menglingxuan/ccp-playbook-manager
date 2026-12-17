package ac.core.service.definition;

import ac.core.common.ApiException;
import ac.core.common.Ids;
import ac.core.common.TimeProvider;
import ac.core.persistence.BaseProductRepository;
import ac.core.persistence.MetaRepository;
import ac.core.persistence.ProductRepository;
import ac.core.service.audit.AuditModule;
import ac.core.service.audit.AuditService;
import ac.core.service.product.MetaLookup;
import ac.core.service.product.ProductDefinitionService;
import ac.core.service.meta.MetaSetNames;
import ac.core.service.meta.MetaSetType;
import ac.core.service.meta.RequiredMeta;
import ac.core.service.product.ProductSchemaMapper;
import ac.core.service.product.SchemaRefresher;
import ac.domain.product.FieldFormats;
import ac.domain.product.FieldType;
import ac.domain.validation.RuleSyntaxException;
import ac.domain.validation.ValidationRule;
import ac.domain.validation.ValidationRuleType;
import ac.domain.validation.ValidationSeverity;
import java.io.InputStream;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Previews and applies a definition workbook, which is the restore path of an export.
 *
 * <p>A preview never writes. It classifies every row of the file as an addition, a conflict with the
 * stored definition, an unchanged row or an invalid row, and keeps the parsed bundle until the
 * operator decides. Applying the plan then follows the selected mode:
 * <ul>
 *   <li>{@code MERGE_OVERWRITE} writes additions and overwrites conflicts;</li>
 *   <li>{@code MERGE_SKIP} writes additions only and keeps conflicting definitions as they are;</li>
 *   <li>{@code FULL_RESTORE} clears the scope first (keeping the values the application requires)
 *       and then writes everything the file defines.</li>
 * </ul>
 * Invalid rows are never written and carry the reason, so a partially broken file still restores
 * everything that is sound.
 */
@Service
public class DefinitionImportService {

    /** How long a previewed plan stays usable. */
    static final Duration PLAN_TTL = Duration.ofMinutes(30);

    /** Upper bound of stored plans; keeps a long session from growing without end. */
    static final int MAX_PLANS = 20;

    /** How a row of the file relates to the stored definition. */
    public enum Status {

        /** Not stored yet, will be created. */
        ADD,

        /** Stored with different content; overwritten or skipped depending on the mode. */
        CONFLICT,

        /** Stored with identical content, nothing to do. */
        UNCHANGED,

        /** Cannot be written; the messages explain why. */
        INVALID
    }

    /** Handling selected by the operator. */
    public enum ImportMode {

        /** Add new rows and overwrite conflicting ones. */
        MERGE_OVERWRITE,

        /** Add new rows only, keep every stored definition as it is. */
        MERGE_SKIP,

        /** Clear the scope first, then write the file. */
        FULL_RESTORE;

        /** Parses the requested mode, defaulting to {@link #MERGE_OVERWRITE}. */
        public static ImportMode of(String value) {
            if (value == null || value.isBlank()) {
                return MERGE_OVERWRITE;
            }
            try {
                return valueOf(value.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw ApiException.invalid("Unknown import mode '" + value + "'");
            }
        }
    }

    /**
     * One classified row.
     *
     * @param table    table the row belongs to (worksheet name)
     * @param key      business key, e.g. {@code MW/IRS/tradeId}
     * @param status   classification
     * @param messages reasons for a conflict or an invalid row
     */
    public record PlanItem(String table, String key, Status status, List<String> messages) {
        public PlanItem {
            messages = List.copyOf(messages);
        }
    }

    /**
     * A previewed import, kept until the operator applies or abandons it.
     *
     * @param planId    identifier of the plan
     * @param scope     product definitions or meta dictionary
     * @param fileName  name of the uploaded workbook
     * @param createdAt creation timestamp, plans expire after {@link #PLAN_TTL}
     * @param counts    rows per status
     * @param rows      classified rows in write order
     * @param notes     remarks about the file itself
     */
    public record Plan(String planId, DefinitionScope scope, String fileName, Instant createdAt,
            Map<String, Integer> counts, List<PlanItem> rows, List<String> notes) {

        public Plan {
            counts = Map.copyOf(counts);
            rows = List.copyOf(rows);
            notes = List.copyOf(notes);
        }
    }

    /**
     * Outcome of an applied plan.
     *
     * @param created rows inserted
     * @param updated stored rows overwritten
     * @param skipped conflicting rows left untouched
     * @param invalid rows that could not be written
     * @param deleted rows removed by a full restore
     * @param notes   remarks worth showing, e.g. protected values kept
     */
    public record Result(String scope, String mode, int created, int updated, int skipped, int invalid,
            int deleted, List<String> notes) {

        public Result {
            notes = List.copyOf(notes);
        }
    }

    private final MetaRepository meta;
    private final BaseProductRepository bases;
    private final ProductRepository products;
    private final ProductSchemaMapper schemaMapper;
    private final MetaLookup metaLookup;
    private final AuditService audit;
    private final TimeProvider time;
    private final SchemaRefresher schemas;
    private final Map<String, Stored> plans = new ConcurrentHashMap<>();

    public DefinitionImportService(MetaRepository meta, BaseProductRepository bases,
            ProductRepository products, ProductSchemaMapper schemaMapper, MetaLookup metaLookup,
            AuditService audit, TimeProvider time, SchemaRefresher schemas) {
        this.meta = meta;
        this.bases = bases;
        this.products = products;
        this.schemaMapper = schemaMapper;
        this.metaLookup = metaLookup;
        this.audit = audit;
        this.time = time;
        this.schemas = schemas;
    }

    /** A plan together with the parsed workbook it came from. */
    private record Stored(Plan plan, DefinitionBundle bundle) {
    }

    /**
     * Parses and classifies a workbook without writing anything.
     *
     * @param tenantId tenant the definitions belong to
     * @param scope    product definitions or meta dictionary
     * @param fileName name shown in the panel
     * @param content  workbook content
     */
    public Plan preview(String tenantId, DefinitionScope scope, String fileName, InputStream content) {
        DefinitionBundle bundle = DefinitionExcel.read(scope, content, tenantId);
        Evaluation evaluation = evaluate(tenantId, bundle);
        String planId = "plan-" + Ids.newId();
        Plan plan = new Plan(planId, scope, fileName, Instant.now(), counts(evaluation.items()),
                evaluation.items(), evaluation.notes());
        store(new Stored(plan, bundle));
        return plan;
    }

    /** Returns a stored plan; unknown or expired plans answer 404. */
    public Plan require(String planId) {
        return requireStored(planId).plan();
    }

    /** Forgets a previewed plan. */
    public void discard(String planId) {
        plans.remove(planId);
    }

    /**
     * Applies a previewed plan.
     *
     * @param tenantId tenant the definitions belong to
     * @param planId   identifier returned by {@link #preview}
     * @param mode     handling of conflicting rows
     */
    @Transactional
    public Result apply(String tenantId, String planId, ImportMode mode) {
        Stored stored = requireStored(planId);
        // re-classify against the current database, it may have changed since the preview
        Evaluation evaluation = evaluate(tenantId, stored.bundle());
        List<String> notes = new ArrayList<>(evaluation.notes());
        int deleted = mode == ImportMode.FULL_RESTORE ? clear(tenantId, stored.plan().scope(), notes) : 0;

        Writer writer = new Writer(tenantId);
        int skipped = 0;
        boolean cleared = mode == ImportMode.FULL_RESTORE;
        for (Classified classified : evaluation.rows()) {
            if (classified.item().status() == Status.INVALID) {
                continue;
            }
            if (cleared) {
                // everything was deleted, so even an unchanged row has to be written again
                writer.create(classified);
                continue;
            }
            if (classified.item().status() == Status.UNCHANGED) {
                continue;
            }
            if (classified.item().status() == Status.CONFLICT && mode == ImportMode.MERGE_SKIP) {
                skipped++;
                notes.add(classified.item().key() + "：保留现有定义");
                continue;
            }
            if (classified.existing() == null) {
                writer.create(classified);
            } else {
                writer.update(classified);
            }
        }
        // the grouping of the sets is not a column of the file: it is read back from the prefixes
        writer.regroupMetaSets();
        writer.enforceBlankColumnStrictness();
        writer.refreshSchemaHashes();

        Result result = new Result(stored.plan().scope().name(), mode.name(), writer.created, writer.updated,
                skipped, evaluation.invalidCount(), deleted, notes);
        audit.record(tenantId,
                stored.plan().scope() == DefinitionScope.META ? AuditModule.META_DICTIONARY
                        : AuditModule.PRODUCT_DEFINITION,
                stored.plan().scope().name(), stored.plan().fileName(), "IMPORT",
                Map.of("created", result.created(), "updated", result.updated(), "skipped", result.skipped(),
                        "invalid", result.invalid(), "deleted", result.deleted(), "mode", mode.name()));
        discard(planId);
        return result;
    }

    private Stored requireStored(String planId) {
        Stored stored = plans.get(planId);
        if (stored == null) {
            throw ApiException.notFound("The import preview " + planId + " is unknown, upload the file again");
        }
        if (stored.plan().createdAt().isBefore(Instant.now().minus(PLAN_TTL))) {
            plans.remove(planId);
            throw ApiException.notFound("The import preview " + planId + " expired, upload the file again");
        }
        return stored;
    }

    private void store(Stored stored) {
        String tenantId = stored.bundle().tenantId();
        Instant cutoff = Instant.now().minus(PLAN_TTL);
        plans.entrySet().removeIf(entry -> entry.getValue().plan().createdAt().isBefore(cutoff));
        // the cap is per tenant: a busy operator can never push another operator's preview out
        long tenantPlans = plans.values().stream()
                .filter(value -> tenantId.equals(value.bundle().tenantId())).count();
        while (tenantPlans >= MAX_PLANS) {
            Optional<Stored> oldest = plans.values().stream()
                    .filter(value -> tenantId.equals(value.bundle().tenantId()))
                    .min(java.util.Comparator.comparing(value -> value.plan().createdAt()));
            if (oldest.isEmpty()) {
                break;
            }
            plans.remove(oldest.get().plan().planId());
            tenantPlans--;
        }
        plans.put(stored.plan().planId(), stored);
    }

    private static Map<String, Integer> counts(List<PlanItem> items) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (Status status : Status.values()) {
            counts.put(status.name(), (int) items.stream().filter(item -> item.status() == status).count());
        }
        counts.put("TOTAL", items.size());
        return counts;
    }

    // ------------------------------------------------------------------ classification

    /** One row with its classification and the stored row it refers to. */
    private record Classified(DefinitionTable table, DefinitionBundle.Row row, PlanItem item, Object existing) {
    }

    private record Evaluation(List<Classified> rows, List<PlanItem> items, List<String> notes,
            int invalidCount) {
    }

    /** Stored definitions a classification compares against, plus what the file will add. */
    private record Snapshot(Map<String, MetaRepository.MetaItemRow> productGroups,
            Map<String, MetaRepository.MetaSetRow> sets,
            Map<String, MetaRepository.MetaItemRow> items,
            Map<String, BaseProductRepository.BaseProductRow> baseProducts,
            Map<String, BaseProductRepository.BaseFieldRow> baseFields,
            Map<String, ProductRepository.ProductRow> products,
            Map<String, ProductRepository.ProductFieldRow> productFields,
            Set<String> valueTypes, Set<String> roles,
            Map<String, String> valueTypeLabelOwners) {
    }

    private Evaluation evaluate(String tenantId, DefinitionBundle bundle) {
        Snapshot snapshot = snapshot(tenantId);
        List<Classified> rows = new ArrayList<>();
        List<String> notes = new ArrayList<>();

        Map<String, String> setTypes = new LinkedHashMap<>();
        snapshot.sets().forEach((id, row) -> setTypes.put(id, row.setType()));
        for (DefinitionBundle.Row row : bundle.rows(DefinitionTable.META_SET)) {
            setTypes.put(row.get("id"), row.get("type", "VALUE").toUpperCase(Locale.ROOT));
        }
        Set<String> plannedGroups = new LinkedHashSet<>(snapshot.productGroups().keySet());
        Set<String> plannedGroupNames = new LinkedHashSet<>();
        snapshot.productGroups().values().forEach(group -> plannedGroupNames.add(groupKey(group.label())));
        for (DefinitionBundle.Row row : bundle.rows(DefinitionTable.PRODUCT_GROUP)) {
            plannedGroups.add(row.get("id"));
            plannedGroupNames.add(groupKey(row.get("name")));
        }
        Set<String> plannedSets = new LinkedHashSet<>(snapshot.sets().keySet());
        bundle.rows(DefinitionTable.META_SET).forEach(row -> plannedSets.add(row.get("id")));
        Set<String> plannedBases = new LinkedHashSet<>(snapshot.baseProducts().keySet());
        bundle.rows(DefinitionTable.BASE_PRODUCT).forEach(row -> plannedBases.add(row.get("id")));
        // the file may describe the base products as well, so its field modes win over the stored ones
        Map<String, String> fieldModes = new LinkedHashMap<>();
        snapshot.baseProducts().forEach((id, base) -> fieldModes.put(id, base.fieldMode()));
        for (DefinitionBundle.Row row : bundle.rows(DefinitionTable.BASE_PRODUCT)) {
            fieldModes.put(row.get("id"), fieldMode(row.get("field_mode")));
        }
        Set<String> plannedBaseFields = new LinkedHashSet<>(snapshot.baseFields().keySet());
        bundle.rows(DefinitionTable.BASE_FIELD).forEach(row -> plannedBaseFields.add(
                row.get("base_id") + "/" + row.get("field_key")));
        Set<String> plannedProducts = new LinkedHashSet<>(snapshot.products().keySet());
        bundle.rows(DefinitionTable.PRODUCT).forEach(row -> plannedProducts.add(row.get("id")));
        Map<String, String> ruleOwners = ruleOwners(snapshot, bundle, setTypes);

        for (DefinitionTable table : bundle.tables().keySet()) {
            Set<String> seen = new HashSet<>();
            for (DefinitionBundle.Row row : bundle.rows(table)) {
                String key = DefinitionKeys.describe(table, row);
                List<String> problems = new ArrayList<>();
                if (!seen.add(key)) {
                    problems.add("该键在文件中重复出现");
                }
                Checked checked;
                try {
                    checked = switch (table) {
                        case PRODUCT_GROUP -> checkProductGroup(row, snapshot, problems);
                        case BASE_PRODUCT -> checkBaseProduct(row, snapshot, plannedGroups,
                                plannedGroupNames, problems);
                        case BASE_FIELD -> checkBaseField(row, snapshot, plannedBases, problems);
                        case PRODUCT -> checkProduct(row, snapshot, plannedBases, problems);
                        case PRODUCT_FIELD -> checkProductField(row, snapshot, plannedBaseFields,
                                plannedProducts, fieldModes, problems);
                        case META_SET -> checkMetaSet(row, snapshot, problems);
                        case META_ITEM -> checkMetaItem(row, snapshot, plannedSets, setTypes, ruleOwners, problems);
                    };
                    readNumericCells(table, row);
                } catch (IllegalArgumentException e) {
                    // a cell that cannot be read invalidates only its own row, never the whole file
                    problems.add(e.getMessage() == null ? "该行存在无法解析的单元格" : e.getMessage());
                    checked = new Checked(null, false);
                }
                Status status;
                if (!problems.isEmpty()) {
                    status = Status.INVALID;
                } else if (checked.existing() == null) {
                    status = Status.ADD;
                } else if (checked.differs()) {
                    status = Status.CONFLICT;
                } else {
                    status = Status.UNCHANGED;
                }
                PlanItem item = new PlanItem(table.sheet(), key, status, problems);
                rows.add(new Classified(table, row, item, checked.existing()));
            }
        }
        validateKeyFlags(rows, bundle, snapshot);
        validateMetaReferenceCycles(rows, bundle, snapshot);
        List<PlanItem> items = rows.stream().map(Classified::item).toList();
        int invalid = (int) items.stream().filter(item -> item.status() == Status.INVALID).count();
        if (bundle.rows(DefinitionTable.BASE_FIELD).isEmpty()
                && bundle.tables().containsKey(DefinitionTable.BASE_FIELD)) {
            notes.add("文件中没有 BASE_FIELD 行，产品的字段不会被定义");
        }
        return new Evaluation(rows, items, notes, invalid);
    }

    /**
     * Enforces the two rules of {@code key_flag} that the database cannot express: one key column per
     * definition, and a text column. A violation marks the row invalid here, so a file can never store
     * a definition that the schema assembler refuses to load.
     */
    private void validateKeyFlags(List<Classified> rows, DefinitionBundle bundle, Snapshot snapshot) {
        Map<String, String> valueTypeLabels = new LinkedHashMap<>();
        snapshot.items().values().forEach(item -> valueTypeLabels.put(item.id(), item.label()));
        // the file may add value types of its own, and a key field may use one of them
        for (DefinitionBundle.Row row : bundle.rows(DefinitionTable.META_ITEM)) {
            if (isValueTypeSet(row.get("set_id"))) {
                valueTypeLabels.put(row.get("id"), row.get("label"));
            }
        }
        Map<String, List<Integer>> keyedOwners = new LinkedHashMap<>();
        for (int index = 0; index < rows.size(); index++) {
            Classified row = rows.get(index);
            if (row.item().status() == Status.INVALID || !row.row().getBoolean("key_flag", false)) {
                continue;
            }
            String label = valueTypeLabels.get(row.row().get("value_type_id"));
            if (label == null || !FieldType.TEXT.name().equalsIgnoreCase(label.trim())) {
                rows.set(index, invalid(row, "key_flag 只能标在 TEXT 类型的字段上"));
                continue;
            }
            String owner = keyOwner(row);
            if (owner != null) {
                keyedOwners.computeIfAbsent(owner, key -> new ArrayList<>()).add(index);
            }
        }
        for (List<Integer> indices : keyedOwners.values()) {
            if (indices.size() < 2) {
                continue;
            }
            for (int index : indices) {
                rows.set(index, invalid(rows.get(index), "同一产品定义只能有一列主键（key_flag）"));
            }
        }
    }

    /** Base fields are owned by their base product, product fields by their product. */
    private static String keyOwner(Classified row) {
        return switch (row.table()) {
            case BASE_FIELD -> "BASE_FIELD/" + row.row().get("base_id");
            case PRODUCT_FIELD -> "PRODUCT_FIELD/" + row.row().get("product_id");
            default -> null;
        };
    }

    /**
     * Refuses imports that would leave a loop between dictionaries.
     *
     * <p>The file wins over the stored rows, so the planned graph is the stored one with every
     * {@code META_ITEM} row of the file replacing or adding its own reference. Rows whose reference
     * takes part in a loop are marked invalid, which keeps an imported bundle from storing a state the
     * meta editor itself refuses.
     */
    private void validateMetaReferenceCycles(List<Classified> rows, DefinitionBundle bundle,
            Snapshot snapshot) {
        Map<String, String> planned = new LinkedHashMap<>();
        snapshot.items().forEach((key, item) -> planned.put(key, item.refSetId()));
        for (DefinitionBundle.Row row : bundle.rows(DefinitionTable.META_ITEM)) {
            planned.put(row.get("set_id") + "/" + row.get("id"), row.get("ref_set_id"));
        }
        Map<String, Set<String>> edges = new LinkedHashMap<>();
        planned.forEach((key, ref) -> {
            if (ref != null && !ref.isBlank()) {
                int slash = key.indexOf('/');
                edges.computeIfAbsent(key.substring(0, slash), code -> new LinkedHashSet<>()).add(ref);
            }
        });
        for (int index = 0; index < rows.size(); index++) {
            Classified row = rows.get(index);
            if (row.item().status() == Status.INVALID || row.table() != DefinitionTable.META_ITEM) {
                continue;
            }
            String from = row.row().get("set_id");
            String to = row.row().get("ref_set_id");
            if (to == null || to.isBlank() || from == null) {
                continue;
            }
            if (reaches(edges, to, from)) {
                rows.set(index, invalid(row, "引用集合不能形成循环引用（" + from + " → " + to + " 会绕回 "
                        + from + "）"));
            }
        }
    }

    /** Tells whether {@code from} reaches {@code target} by following the reference edges. */
    private static boolean reaches(Map<String, Set<String>> edges, String from, String target) {
        List<String> pending = new ArrayList<>(edges.getOrDefault(from, Set.of()));
        Set<String> visited = new LinkedHashSet<>();
        while (!pending.isEmpty()) {
            String next = pending.remove(pending.size() - 1);
            if (next.equals(target)) {
                return true;
            }
            if (visited.add(next)) {
                pending.addAll(edges.getOrDefault(next, Set.of()));
            }
        }
        return false;
    }

    private static boolean isValueTypeSet(String setId) {
        return RequiredMeta.VALUE_TYPE_SET_ID.equals(setId)
                || RequiredMeta.FIELD_VALUE_TYPE_SET_ID.equals(setId);
    }

    /** Same row with one more problem and the invalid status. */
    private static Classified invalid(Classified row, String problem) {
        PlanItem item = row.item();
        List<String> messages = new ArrayList<>(item.messages());
        messages.add(problem);
        return new Classified(row.table(), row.row(),
                new PlanItem(item.table(), item.key(), Status.INVALID, messages), row.existing());
    }

    /** Classification of one row: the stored counterpart and whether it differs. */
    private record Checked(Object existing, boolean differs) {
    }

    /**
     * Reads the numeric columns of a row, so a text cell is reported at preview time instead of
     * failing when the row is written.
     */
    private static void readNumericCells(DefinitionTable table, DefinitionBundle.Row row) {
        if (table.columns().contains("sort_order")) {
            row.getInt("sort_order", 0);
        }
    }

    private Snapshot snapshot(String tenantId) {
        Map<String, MetaRepository.MetaItemRow> productGroups = new LinkedHashMap<>();
        meta.items(tenantId, RequiredMeta.BASE_PRODUCT_GROUP_SET_ID)
                .forEach(row -> productGroups.put(row.id(), row));
        Map<String, MetaRepository.MetaSetRow> sets = new LinkedHashMap<>();
        meta.sets(tenantId).forEach(row -> sets.put(row.id(), row));
        Map<String, MetaRepository.MetaItemRow> items = new LinkedHashMap<>();
        meta.allItems(tenantId).forEach(row -> items.put(row.setId() + "/" + row.id(), row));
        Map<String, BaseProductRepository.BaseProductRow> baseProducts = new LinkedHashMap<>();
        bases.listAll(tenantId).forEach(row -> baseProducts.put(row.id(), row));
        Map<String, BaseProductRepository.BaseFieldRow> baseFields = new LinkedHashMap<>();
        for (BaseProductRepository.BaseProductRow base : baseProducts.values()) {
            for (BaseProductRepository.BaseFieldRow field : bases.listFields(tenantId, base.id())) {
                baseFields.put(base.id() + "/" + field.fieldKey(), field);
            }
        }
        Map<String, ProductRepository.ProductRow> products = new LinkedHashMap<>();
        this.products.listAll(tenantId).forEach(row -> products.put(row.id(), row));
        Map<String, ProductRepository.ProductFieldRow> productFields = new LinkedHashMap<>();
        for (ProductRepository.ProductRow product : products.values()) {
            for (ProductRepository.ProductFieldRow field : this.products.listFields(tenantId, product.id())) {
                productFields.put(product.id() + "/" + field.fieldKey(), field);
            }
        }
        Set<String> valueTypes = new LinkedHashSet<>();
        Set<String> roles = new LinkedHashSet<>();
        // value type labels are unique across both value type sets, so the owner tells a rename from a clash
        Map<String, String> valueTypeLabelOwners = new LinkedHashMap<>();
        for (MetaRepository.MetaItemRow item : items.values()) {
            if (RequiredMeta.VALUE_TYPE_SET_ID.equals(item.setId())
                    || RequiredMeta.FIELD_VALUE_TYPE_SET_ID.equals(item.setId())) {
                    valueTypes.add(item.id());
                    valueTypeLabelOwners.putIfAbsent(groupKey(item.label()), item.id());
                } else if (RequiredMeta.FIELD_ROLE_SET_ID.equals(item.setId())) {
                    roles.add(item.id());
            }
        }
        return new Snapshot(productGroups, sets, items, baseProducts, baseFields, products, productFields,
                valueTypes, roles, valueTypeLabelOwners);
    }

    private List<ProductRepository.ProductRow> products(String tenantId) {
        return products.listAll(tenantId);
    }

    /** Rule code to the validation set that owns it, stored rows first and file rows on top. */
    private Map<String, String> ruleOwners(Snapshot snapshot, DefinitionBundle bundle,
            Map<String, String> setTypes) {
        Map<String, String> owners = new LinkedHashMap<>();
        for (MetaRepository.MetaItemRow item : snapshot.items().values()) {
            String type = setTypes.get(item.setId());
            if (MetaSetType.VALIDATION.name().equals(type)) {
                owners.put(item.id(), item.setId());
            }
        }
        for (DefinitionBundle.Row row : bundle.rows(DefinitionTable.META_ITEM)) {
            String type = setTypes.get(row.get("set_id"));
            if (MetaSetType.VALIDATION.name().equals(type)) {
                owners.putIfAbsent(row.get("id"), row.get("set_id"));
            }
        }
        return owners;
    }

    private Checked checkProductGroup(DefinitionBundle.Row row, Snapshot snapshot, List<String> problems) {
        requireColumns(row, List.of("id", "name"), problems);
        MetaRepository.MetaItemRow stored = snapshot.productGroups().get(row.get("id"));
        boolean differs = problems.isEmpty() && stored != null && productGroupDiffers(stored, row);
        return new Checked(stored, differs);
    }

    private Checked checkBaseProduct(DefinitionBundle.Row row, Snapshot snapshot, Set<String> plannedGroups,
            Set<String> plannedGroupNames, List<String> problems) {
        requireColumns(row, List.of("id", "name"), problems);
        // the groups travel with the file, so a base product may name the group instead of its id
        if (row.get("group_id") == null && row.get("group_name") == null) {
            problems.add("缺少必填列值 group_id 或 group_name");
        }
        String groupId = row.get("group_id");
        String groupName = row.get("group_name");
        boolean knownGroup = (groupId != null && plannedGroups.contains(groupId))
                || (groupName != null && plannedGroupNames.contains(groupKey(groupName)));
        if (!knownGroup) {
            problems.add("产品组 " + (groupName == null ? groupId : groupName) + " 不存在");
        }
        if (row.get("field_mode") != null && fieldMode(row.get("field_mode")) == null) {
            problems.add("field_mode 必须是 INHERIT 或 STANDALONE");
        }
        BaseProductRepository.BaseProductRow stored = snapshot.baseProducts().get(row.get("id"));
        boolean differs = problems.isEmpty() && stored != null && baseProductDiffers(stored, row);
        return new Checked(stored, differs);
    }

    private Checked checkBaseField(DefinitionBundle.Row row, Snapshot snapshot, Set<String> plannedBases,
            List<String> problems) {
        requireColumns(row, List.of("base_id", "field_key", "header"), problems);
        String baseKey = row.get("base_id");
        if (!plannedBases.contains(baseKey)) {
            problems.add("基产品 " + baseKey + " 不存在");
        }
        requireDictionary(row, snapshot, problems);
        BaseProductRepository.BaseFieldRow stored = snapshot.baseFields().get(baseKey + "/" + row.get("field_key"));
        boolean differs = problems.isEmpty() && stored != null && baseFieldDiffers(stored, row);
        return new Checked(stored, differs);
    }

    private Checked checkProduct(DefinitionBundle.Row row, Snapshot snapshot, Set<String> plannedBases,
            List<String> problems) {
        requireColumns(row, List.of("base_id", "id", "name"), problems);
        String baseKey = row.get("base_id");
        if (!plannedBases.contains(baseKey)) {
            problems.add("基产品 " + baseKey + " 不存在");
        }
        ProductRepository.ProductRow stored = snapshot.products().get(row.get("id"));
        if (stored != null && !stored.baseProductId().equals(row.get("base_id"))) {
            problems.add("产品 " + row.get("name") + " 已挂在基产品 " + stored.baseProductId()
                    + "，不能改挂其他基产品");
        }
        boolean differs = problems.isEmpty() && stored != null && productDiffers(stored, row);
        return new Checked(stored, differs);
    }

    private Checked checkProductField(DefinitionBundle.Row row, Snapshot snapshot,
            Set<String> plannedBaseFields, Set<String> plannedProducts, Map<String, String> fieldModes,
            List<String> problems) {
        requireColumns(row, List.of("product_id", "field_key", "header"), problems);
        ProductRepository.ProductRow product = snapshot.products().get(row.get("product_id"));
        if (product == null && !plannedProducts.contains(row.get("product_id"))) {
            problems.add("产品 " + row.get("product_id") + " 不存在");
        }
        String baseKey = product == null ? null : product.baseProductId();
        // a standalone base product defines no field, so its products carry the complete definition
        if (baseKey != null && !isStandalone(fieldModes.get(baseKey))
                && !plannedBaseFields.contains(baseKey + "/" + row.get("field_key"))) {
            problems.add("基产品 " + baseKey + " 未定义字段 " + row.get("field_key"));
        }
        requireDictionary(row, snapshot, problems);
        ProductRepository.ProductFieldRow stored =
                snapshot.productFields().get(row.get("product_id") + "/" + row.get("field_key"));
        boolean differs = problems.isEmpty() && stored != null && productFieldDiffers(stored, row);
        return new Checked(stored, differs);
    }

    private Checked checkMetaSet(DefinitionBundle.Row row, Snapshot snapshot, List<String> problems) {
        requireColumns(row, List.of("id", "name", "type"), problems);
        String type = row.get("type", "VALUE").toUpperCase(Locale.ROOT);
        try {
            MetaSetType.of(type);
        } catch (IllegalArgumentException e) {
            problems.add("集合类型必须是 VALUE / FORMULA / TAG / VALIDATION");
        }
        // a system set is marked by the '$' prefix, a built-in set by '_', an ordinary set by a letter
        boolean system = MetaSetType.SYSTEM.name().equals(type);
        MetaRepository.MetaSetRow stored = snapshot.sets().get(row.get("id"));
        boolean builtIn = (stored != null && stored.builtIn()) || RequiredMeta.isOwnedSet(row.get("id"));
        String name = row.get("name");
        boolean validName = system ? MetaSetNames.isSystemName(name)
                : builtIn ? MetaSetNames.isBuiltInName(name) : MetaSetNames.isValid(name);
        if (!validName) {
            problems.add(system
                    ? "系统集合名称必须以 $ 开头，且只能使用字母、数字、下划线或 $（最多 "
                            + MetaSetNames.MAX_LENGTH + " 字符）：" + name
                    : builtIn
                            ? "内置集合名称必须以 _ 开头，且只能使用字母、数字、下划线或 $（最多 "
                                    + MetaSetNames.MAX_LENGTH + " 字符）：" + name
                            : "集合名称只能使用字母、数字、下划线或 $，且必须以字母开头（$ 与 _ 前缀分别保留给系统集合与内置集合，最多 "
                                    + MetaSetNames.MAX_LENGTH + " 字符）：" + name);
        }
        // a built-in set keeps its stored kind: it is composed into the value types or the catalogue
        if (stored != null && stored.builtIn() && !stored.setType().equals(type)) {
            problems.add("内置集合 " + stored.name() + " 的内容类型不可修改");
        }
        boolean differs = problems.isEmpty() && stored != null && metaSetDiffers(stored, row);
        return new Checked(stored, differs);
    }

    private Checked checkMetaItem(DefinitionBundle.Row row, Snapshot snapshot, Set<String> plannedSets,
            Map<String, String> setTypes, Map<String, String> ruleOwners, List<String> problems) {
        requireColumns(row, List.of("set_id", "id", "label"), problems);
        String setCode = row.get("set_id");
        if (!plannedSets.contains(setCode)) {
            problems.add("集合 " + setCode + " 不存在");
        }
        String refSet = row.get("ref_set_id");
        if (refSet != null && !plannedSets.contains(refSet)) {
            problems.add("引用集合 " + refSet + " 不存在");
        }
        if (refSet != null && refSet.equals(setCode)) {
            problems.add("取值不能引用自己所在的集合");
        }
        // only a custom dictionary can be referenced; the application owns the system and built-in ones
        MetaRepository.MetaSetRow refTarget = refSet == null ? null : snapshot.sets().get(refSet);
        if (refTarget != null && ("SYSTEM".equals(refTarget.setType()) || refTarget.builtIn()
                || RequiredMeta.isFixedSet(refTarget.id()))) {
            problems.add("只能引用自定义集合：" + refTarget.name() + " 不是自定义集合");
        }
        // and the two dictionaries must hold the same kind of members
        String ownType = setTypes.get(setCode);
        String refType = setTypes.get(refSet);
        if (refSet != null && ownType != null && refType != null && !ownType.equals(refType)) {
            problems.add("引用集合必须是同类型集合：" + setCode + " 是 " + ownType + "，" + refSet + " 是 " + refType);
        }
        requireRule(row, setTypes.get(setCode), ruleOwners, problems);
        // a value type of the built-in set must not reuse a name of another value type
        String label = row.get("label");
        boolean builtInValueType = RequiredMeta.FIELD_VALUE_TYPE_SET_ID.equals(setCode);
        String labelOwner = label == null ? null : snapshot.valueTypeLabelOwners().get(groupKey(label));
        if (builtInValueType && labelOwner != null && !labelOwner.equals(row.get("id"))) {
            problems.add("值类型 " + label + " 已被其它值类型使用");
        }
        // a member referencing a set is the link of that set's "as field value type" switch
        if (builtInValueType && refSet != null) {
            problems.add("内置值类型集合的成员不能引用集合，请在该集合上打开「作为字段值类型」");
        }
        MetaRepository.MetaItemRow stored = snapshot.items().get(setCode + "/" + row.get("id"));
        if (builtInValueType && stored != null && stored.refSetId() != null && !stored.refSetId().isBlank()
                && metaItemDiffers(stored, row, setTypes.get(setCode))) {
            problems.add("链接成员由集合的「作为字段值类型」开关维护，不能修改");
            return new Checked(stored, false);
        }
        boolean differs = problems.isEmpty() && stored != null
                && metaItemDiffers(stored, row, setTypes.get(setCode));
        if (differs && RequiredMeta.isProtected(setCode, row.get("id"))) {
            problems.add("必须取值不可修改（应用依赖该取值）");
            return new Checked(stored, false);
        }
        return new Checked(stored, differs);
    }

    private static void requireColumns(DefinitionBundle.Row row, List<String> columns, List<String> problems) {
        for (String column : columns) {
            if (row.get(column) == null) {
                problems.add("缺少必填列值 " + column);
            }
        }
    }

    private static void requireDictionary(DefinitionBundle.Row row, Snapshot snapshot, List<String> problems) {
        String valueType = row.get("value_type_id");
        if (valueType != null && !snapshot.valueTypes().contains(valueType)) {
            problems.add("值类型 " + valueType + " 不存在");
        }
        String role = row.get("role_id");
        if (role != null && !snapshot.roles().contains(role)) {
            problems.add("角色类型 " + role + " 不存在");
        }
    }

    private static void requireRule(DefinitionBundle.Row row, String setType, Map<String, String> ruleOwners,
            List<String> problems) {
        if (!MetaSetType.VALIDATION.name().equals(setType)) {
            return;
        }
        String ruleType = row.get("rule_type");
        if (ruleType == null) {
            problems.add("校验规则需要填写 rule_type（REGEX / WILDCARD）");
        } else {
            try {
                ValidationRuleType.of(ruleType);
            } catch (IllegalArgumentException e) {
                problems.add("rule_type 必须是 REGEX 或 WILDCARD");
            }
        }
        String severity = row.get("severity");
        if (severity != null && !severity.isBlank()) {
            String level = severity.trim().toUpperCase(Locale.ROOT);
            if (!ValidationSeverity.WARN.name().equals(level)
                    && !ValidationSeverity.ERROR.name().equals(level)) {
                problems.add("severity 必须是 WARN 或 ERROR");
            }
        }
        String content = row.get("content");
        if (content == null) {
            problems.add("校验规则需要填写表达式（content）");
        } else if (ruleType != null) {
            try {
                ValidationRule.compile(row.get("id"), row.get("label"), ruleType, content,
                        ValidationSeverity.of(severity));
            } catch (RuleSyntaxException e) {
                problems.add("校验表达式无效：" + e.getMessage());
            }
        }
        String owner = ruleOwners.get(row.get("id"));
        if (owner != null && !owner.equals(row.get("set_id"))) {
            problems.add("该规则已属于集合 " + owner);
        }
    }

    // ------------------------------------------------------------------ field comparison

    /** Normalized field mode of a cell, {@code null} when the cell names no mode. */
    private static String fieldMode(String raw) {
        if (raw == null || raw.isBlank()) {
            return ProductDefinitionService.FIELD_MODE_INHERIT;
        }
        String mode = raw.trim().toUpperCase(Locale.ROOT);
        return ProductDefinitionService.FIELD_MODE_STANDALONE.equals(mode)
                || ProductDefinitionService.FIELD_MODE_INHERIT.equals(mode) ? mode : null;
    }

    private static boolean isStandalone(String fieldMode) {
        return ProductDefinitionService.FIELD_MODE_STANDALONE.equals(fieldMode);
    }

    private static boolean productGroupDiffers(MetaRepository.MetaItemRow stored, DefinitionBundle.Row row) {
        return !sameText(stored.label(), row.get("name"))
                || stored.sortOrder() != row.getInt("sort_order", 0)
                || stored.enabled() != row.getBoolean("enabled", true);
    }

    /** Groups are matched by name ignoring case, the way the definition screens show them. */
    private static String groupKey(String name) {
        return name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
    }

    private static boolean baseProductDiffers(BaseProductRepository.BaseProductRow stored,
            DefinitionBundle.Row row) {
        return !sameText(stored.fieldMode(), fieldMode(row.get("field_mode")))
                || !sameText(stored.name(), row.get("name"))
                || !sameText(stored.nickName(), row.get("nick_name"))
                || !sameText(stored.description(), row.get("description"))
                || stored.sortOrder() != row.getInt("sort_order", 0);
    }

    /**
     * Format of a row of the file: the declared spec, or the default of its value type.
     *
     * <p>A definition file written before formats existed carries an empty column; the field it
     * produces still parses with the default of its type, so the default is what gets stored and
     * what a comparison has to expect.
     */
    private static String formatHint(DefinitionBundle.Row row) {
        String stored = row.get("format_hint");
        return RequiredMeta.valueTypeKind(row.get("value_type_id"))
                .map(type -> FieldFormats.effective(type, stored))
                .orElse(stored == null ? "" : stored);
    }

    private static boolean baseFieldDiffers(BaseProductRepository.BaseFieldRow stored, DefinitionBundle.Row row) {
        return !sameText(stored.header(), row.get("header"))
                || !sameText(stored.displayName(), row.get("display_name"))
                || !stored.aliases().equals(row.getList("aliases"))
                || !sameText(stored.valueTypeId(), row.get("value_type_id"))
                || !sameText(stored.roleId(), row.get("role_id"))
                || !stored.tags().equals(row.getList("tags"))
                || stored.required() != row.getBoolean("required", false)
                || stored.businessKey() != row.getBoolean("business_key", true)
                || stored.keyFlag() != row.getBoolean("key_flag", false)
                || stored.blankColumn() != row.getBoolean("blank_column", false)
                || stored.sortOrder() != row.getInt("sort_order", 0)
                || !sameText(stored.remark(), row.get("remark"))
                || !sameText(stored.formatHint(), formatHint(row))
                || !sameText(stored.clonePattern(), row.get("clone_pattern"))
                || !sameText(stored.validationExpr(), row.get("validation_expr"));
    }

    private static boolean productDiffers(ProductRepository.ProductRow stored, DefinitionBundle.Row row) {
        return !sameText(stored.name(), row.get("name"))
                || !sameText(stored.nickName(), row.get("nick_name"))
                || !sameText(stored.description(), row.get("description"))
                || stored.strictMatch() != row.getBoolean("strict_match", false);
    }

    private static boolean productFieldDiffers(ProductRepository.ProductFieldRow stored,
            DefinitionBundle.Row row) {
        return !sameText(stored.header(), row.get("header"))
                || !sameText(stored.displayName(), row.get("display_name"))
                || !stored.aliases().equals(row.getList("aliases"))
                || !sameText(stored.valueTypeId(), row.get("value_type_id"))
                || !sameText(stored.roleId(), row.get("role_id"))
                || !stored.tags().equals(row.getList("tags"))
                || stored.required() != row.getBoolean("required", false)
                || stored.businessKey() != row.getBoolean("business_key", true)
                || stored.keyFlag() != row.getBoolean("key_flag", false)
                || stored.blankColumn() != row.getBoolean("blank_column", false)
                || stored.sortOrder() != row.getInt("sort_order", 0)
                || !sameText(stored.remark(), row.get("remark"))
                || !sameText(stored.formatHint(), formatHint(row))
                || !sameText(stored.clonePattern(), row.get("clone_pattern"))
                || !sameText(stored.validationExpr(), row.get("validation_expr"));
    }

    private static boolean metaSetDiffers(MetaRepository.MetaSetRow stored, DefinitionBundle.Row row) {
        return !sameText(stored.name(), row.get("name"))
                || !sameText(stored.nickName(), row.get("nick_name"))
                || !sameText(stored.description(), row.get("description"))
                || stored.sortOrder() != row.getInt("sort_order", 0)
                || !sameText(stored.setType(), row.get("type", "VALUE"));
    }

    private static boolean metaItemDiffers(MetaRepository.MetaItemRow stored, DefinitionBundle.Row row,
            String setType) {
        return !sameText(stored.label(), row.get("label"))
                || !sameText(stored.nickName(), row.get("nick_name"))
                || !sameText(stored.refSetId(), row.get("ref_set_id"))
                || stored.sortOrder() != row.getInt("sort_order", 0)
                || stored.enabled() != row.getBoolean("enabled", true)
                || !sameText(stored.remark(), row.get("remark"))
                || !sameText(stored.content(), storedContent(stored.setId(), setType, row.get("content")))
                || !sameText(stored.ruleType(), row.get("rule_type"))
                || !ValidationSeverity.of(stored.severity()).name()
                        .equals(ValidationSeverity.of(row.get("severity")).name());
    }

    /**
     * Content kept for an item of the given set: a formula, a rule expression and the prefix of a set
     * group are what the member means, while the name of a value or tag item is the value itself.
     *
     * @param setId   set the member belongs to
     * @param setType content type of that set
     * @param content content cell of the row
     */
    private static String storedContent(String setId, String setType, String content) {
        String text = content == null ? "" : content.trim();
        if (text.isEmpty()) {
            return null;
        }
        return MetaSetType.FORMULA.name().equals(setType) || MetaSetType.VALIDATION.name().equals(setType)
                || RequiredMeta.META_SET_GROUP_SET_ID.equals(setId) ? text : null;
    }

    /** Blank and null are the same value, everything else compares as trimmed text. */
    private static boolean sameText(String left, String right) {
        return (left == null ? "" : left.trim()).equals(right == null ? "" : right.trim());
    }

    // ------------------------------------------------------------------ writing

    /** Clears the scope, keeping the meta values the application itself relies on. */
    private int clear(String tenantId, DefinitionScope scope, List<String> notes) {
        int deleted = 0;
        if (scope == DefinitionScope.PRODUCT) {
            for (ProductRepository.ProductRow product : products.listAll(tenantId)) {
                for (ProductRepository.ProductFieldRow field : products.listFields(tenantId, product.id())) {
                    products.deleteField(field.id());
                    deleted++;
                }
                products.delete(product.id());
                deleted++;
            }
            for (BaseProductRepository.BaseProductRow base : bases.listAll(tenantId)) {
                for (BaseProductRepository.BaseFieldRow field : bases.listFields(tenantId, base.id())) {
                    bases.deleteField(field.id());
                    deleted++;
                }
                bases.delete(base.id());
                deleted++;
            }
            return deleted;
        }
        Set<String> protectedSets = new HashSet<>();
        RequiredMeta.SETS.forEach(def -> protectedSets.add(def.id()));
        // a built-in set always exists: a full restore replaces its values but never the set itself
        RequiredMeta.BUILT_IN_SETS.forEach(def -> protectedSets.add(def.id()));
        for (MetaRepository.MetaItemRow item : meta.allItems(tenantId)) {
            if (RequiredMeta.isProtected(item.setId(), item.id())) {
                notes.add("保留必须取值 " + item.label());
                continue;
            }
            meta.deleteItem(tenantId, item.setId(), item.id());
            deleted++;
        }
        for (MetaRepository.MetaSetRow set : meta.sets(tenantId)) {
            if (protectedSets.contains(set.id())) {
                continue;
            }
            meta.deleteSet(tenantId, set.id());
            deleted++;
        }
        return deleted;
    }

    /** Writes the classified rows and refreshes the schema hashes afterwards. */
    private final class Writer {

        private final String tenantId;
        private final LocalDateTime now = time.nowUtc();
        private int created;
        private int updated;

        private Writer(String tenantId) {
            this.tenantId = tenantId;
        }

        private void create(Classified classified) {
            DefinitionBundle.Row row = classified.row();
            switch (classified.table()) {
                // a product group is a value of a built-in dictionary: a full restore keeps the
                // dictionary values, so the row may already be there and is brought up to date
                case PRODUCT_GROUP -> {
                    var stored = meta.item(tenantId, RequiredMeta.BASE_PRODUCT_GROUP_SET_ID, row.get("id"));
                    if (stored.isPresent()) {
                        MetaRepository.MetaItemRow current = stored.get();
                        meta.updateItem(tenantId, current.setId(), current.id(),
                                row.get("name", current.label()), current.nickName(), null,
                                row.getInt("sort_order", current.sortOrder()),
                                row.getBoolean("enabled", current.enabled()), current.remark(), null, null,
                                ValidationSeverity.of(current.severity()).name(), now);
                    } else {
                        meta.insertItem(tenantId, groupRow(row), now);
                    }
                }
                case BASE_PRODUCT -> bases.insert(baseProductRow(row));
                case BASE_FIELD -> bases.insertField(baseFieldRow(row));
                case PRODUCT -> products.insert(productRow(row));
                case PRODUCT_FIELD -> products.insertField(productFieldRow(row), now);
                // a full restore keeps the values the application requires, so those rows still exist
                case META_SET -> {
                    if (meta.setExists(tenantId, row.get("id"))) {
                        meta.updateSet(tenantId, row.get("id"), row.get("name", ""), row.get("nick_name"), row.get("description"),
                                row.getInt("sort_order", 0),
                                row.get("type", "VALUE").toUpperCase(Locale.ROOT), null, now);
                    } else {
                        meta.insertSet(tenantId, metaSetRow(row), now);
                    }
                }
                case META_ITEM -> {
                    String setType = setTypeOf(row.get("set_id"));
                    if (meta.item(tenantId, row.get("set_id"), row.get("id")).isPresent()) {
                        meta.updateItem(tenantId, row.get("set_id"), row.get("id"), row.get("label", ""), row.get("nick_name"),
                                row.get("ref_set_id"), row.getInt("sort_order", 0),
                                row.getBoolean("enabled", true), row.get("remark"),
                                storedContent(row.get("set_id"), setType, row.get("content")),
                                row.get("rule_type"), ValidationSeverity.of(row.get("severity")).name(), now);
                    } else {
                        meta.insertItem(tenantId, metaItemRow(row, setType), now);
                    }
                }
            }
            created++;
        }

        private void update(Classified classified) {
            DefinitionBundle.Row row = classified.row();
            switch (classified.table()) {
                case PRODUCT_GROUP -> {
                    MetaRepository.MetaItemRow stored = (MetaRepository.MetaItemRow) classified.existing();
                    meta.updateItem(tenantId, stored.setId(), stored.id(),
                            row.get("name", stored.label()), stored.nickName(), null,
                            row.getInt("sort_order", stored.sortOrder()),
                            row.getBoolean("enabled", stored.enabled()), stored.remark(), null, null,
                            ValidationSeverity.of(stored.severity()).name(), now);
                }
                case BASE_PRODUCT -> {
                    BaseProductRepository.BaseProductRow stored =
                            (BaseProductRepository.BaseProductRow) classified.existing();
                    bases.update(stored.id(), row.get("name", stored.name()), row.get("nick_name", stored.nickName()), row.get("description"),
                            row.getInt("sort_order", stored.sortOrder()), now);
                }
                case BASE_FIELD -> {
                    BaseProductRepository.BaseFieldRow stored =
                            (BaseProductRepository.BaseFieldRow) classified.existing();
                    bases.updateField(baseFieldRow(stored.id(), stored.baseProductId(), row), now);
                }
                case PRODUCT -> {
                    ProductRepository.ProductRow stored = (ProductRepository.ProductRow) classified.existing();
                    products.update(stored.id(), row.get("name", stored.name()),
                            row.get("nick_name", stored.nickName()), row.get("description"),
                            row.getBoolean("strict_match", false), now);
                }
                case PRODUCT_FIELD -> {
                    ProductRepository.ProductFieldRow stored =
                            (ProductRepository.ProductFieldRow) classified.existing();
                    products.updateField(productFieldRow(stored.id(), stored.productId(), row, true), now);
                }
                case META_SET -> {
                    MetaRepository.MetaSetRow stored = (MetaRepository.MetaSetRow) classified.existing();
                    meta.updateSet(tenantId, stored.id(), row.get("name", stored.name()), row.get("nick_name", stored.nickName()),
                            row.get("description"), row.getInt("sort_order", stored.sortOrder()),
                            row.get("type", stored.setType()).toUpperCase(Locale.ROOT), stored.groupId(), now);
                }
                case META_ITEM -> {
                    MetaRepository.MetaItemRow stored = (MetaRepository.MetaItemRow) classified.existing();
                    meta.updateItem(tenantId, stored.setId(), stored.id(), row.get("label", stored.label()), row.get("nick_name", stored.nickName()),
                            row.get("ref_set_id"), row.getInt("sort_order", stored.sortOrder()),
                            row.getBoolean("enabled", stored.enabled()), row.get("remark"),
                            storedContent(stored.setId(), setTypeOf(stored.setId()), row.get("content")), row.get("rule_type"),
                            ValidationSeverity.of(row.get("severity")).name(), now);
                }
            }
            updated++;
        }

        private MetaRepository.MetaItemRow groupRow(DefinitionBundle.Row row) {
            return new MetaRepository.MetaItemRow(RequiredMeta.BASE_PRODUCT_GROUP_SET_ID, row.get("id"),
                    row.get("name", ""), null, null, row.getInt("sort_order", 0),
                    row.getBoolean("enabled", true), null, null, null, null);
        }

        /**
         * Group of a base product row: the stored group its id names, or the stored group carrying its
         * name, or a new group created from that name. The file has to name a group either way.
         */
        private String resolveGroup(DefinitionBundle.Row row) {
            String groupId = row.get("group_id");
            if (groupId != null && !groupId.isBlank()
                    && meta.item(tenantId, RequiredMeta.BASE_PRODUCT_GROUP_SET_ID, groupId).isPresent()) {
                return groupId;
            }
            String name = row.get("group_name");
            if (name == null || name.isBlank()) {
                throw ApiException.invalid("基产品 " + row.get("id") + " 未指定产品组");
            }
            List<MetaRepository.MetaItemRow> groups =
                    meta.items(tenantId, RequiredMeta.BASE_PRODUCT_GROUP_SET_ID);
            for (MetaRepository.MetaItemRow group : groups) {
                if (groupKey(group.label()).equals(groupKey(name))) {
                    return group.id();
                }
            }
            String created = Ids.newId();
            meta.insertItem(tenantId, new MetaRepository.MetaItemRow(
                    RequiredMeta.BASE_PRODUCT_GROUP_SET_ID, created, name.trim(), null, null,
                    groups.size() + 1, true, null, null, null, null), now);
            return created;
        }

        private BaseProductRepository.BaseProductRow baseProductRow(DefinitionBundle.Row row) {
            return new BaseProductRepository.BaseProductRow(row.get("id"), tenantId, resolveGroup(row),
                    fieldMode(row.get("field_mode")), row.get("name", ""), row.get("nick_name"), row.get("description"),
                    row.get("status", "ACTIVE"), row.getInt("sort_order", 0), null, now, now);
        }

        private BaseProductRepository.BaseFieldRow baseFieldRow(DefinitionBundle.Row row) {
            String baseId = requireBase(tenantId, row.get("base_id")).id();
            return baseFieldRow(Ids.newId(), baseId, row);
        }

        private BaseProductRepository.BaseFieldRow baseFieldRow(String id, String baseId,
                DefinitionBundle.Row row) {
            return new BaseProductRepository.BaseFieldRow(id, tenantId, baseId, row.get("field_key"),
                    row.get("header", ""), row.get("display_name"), row.getList("aliases"),
                    row.get("value_type_id"), row.get("role_id"), row.getList("tags"),
                    row.getBoolean("required", false), row.getBoolean("business_key", true),
                    row.getBoolean("key_flag", false), row.getInt("sort_order", 0), row.get("remark"),
                    formatHint(row), row.get("clone_pattern"), row.get("validation_expr"),
                    row.getBoolean("blank_column", false));
        }

        private ProductRepository.ProductRow productRow(DefinitionBundle.Row row) {
            BaseProductRepository.BaseProductRow base = requireBase(tenantId, row.get("base_id"));
            // the file keeps the identifiers, so the rows that point at the product stay valid
            return new ProductRepository.ProductRow(row.get("id"), tenantId, base.id(),
                    row.get("name", ""), row.get("nick_name"), row.get("description"),
                    row.get("status", "ACTIVE"), row.getBoolean("strict_match", false), null, now, now);
        }

        /** Stored base product, failing with a readable message when the file points nowhere. */
        private BaseProductRepository.BaseProductRow requireBase(String tenantId, String baseId) {
            return bases.findById(tenantId, baseId)
                    .orElseThrow(() -> ApiException.invalid("基产品 " + baseId + " 不存在"));
        }

        private ProductRepository.ProductFieldRow productFieldRow(DefinitionBundle.Row row) {
            ProductRepository.ProductRow product =
                    products.findById(tenantId, row.get("product_id"))
                            .orElseThrow(() -> ApiException.invalid(
                                    "产品 " + row.get("product_id") + " 不存在"));
            String baseFieldId = findBaseFieldId(product, row.get("field_key"));
            return productFieldRow(Ids.newId(), product.id(), baseFieldId, row);
        }

        private ProductRepository.ProductFieldRow productFieldRow(String id, String productId, String baseFieldId,
                DefinitionBundle.Row row) {
            return new ProductRepository.ProductFieldRow(id, tenantId, productId, baseFieldId,
                    row.get("field_key"), row.get("header", ""), row.get("display_name"),
                    row.getList("aliases"), row.get("value_type_id"), row.get("role_id"), row.getList("tags"),
                    row.getBoolean("required", false), row.getBoolean("business_key", true),
                    row.getBoolean("key_flag", false), row.getInt("sort_order", 0), row.get("remark"),
                    formatHint(row), row.get("clone_pattern"), row.get("validation_expr"),
                    row.getBoolean("blank_column", false));
        }

        /** Field row of an update: the base field of the same key may have been re-created. */
        private ProductRepository.ProductFieldRow productFieldRow(String id, String productId,
                DefinitionBundle.Row row, boolean refreshBaseField) {
            ProductRepository.ProductRow product = products.findById(tenantId, productId)
                    .orElseThrow(() -> ApiException.invalid("产品 " + productId + " 不存在"));
            String baseFieldId = refreshBaseField
                    ? findBaseFieldId(product, row.get("field_key")) : null;
            return productFieldRow(id, productId, baseFieldId, row);
        }

        /**
         * Base field a product field was copied from.
         *
         * @return the base field id, or {@code null} when the base product is standalone and the product
         *         therefore owns the complete definition
         */
        private String findBaseFieldId(ProductRepository.ProductRow product, String fieldKey) {
            BaseProductRepository.BaseProductRow base = requireBase(tenantId, product.baseProductId());
            if (isStandalone(base.fieldMode())) {
                return null;
            }
            for (BaseProductRepository.BaseFieldRow field : bases.listFields(tenantId, product.baseProductId())) {
                if (field.fieldKey().equals(fieldKey)) {
                    return field.id();
                }
            }
            throw ApiException.invalid("基产品 " + product.baseProductId() + " 未定义字段 " + fieldKey);
        }

        private MetaRepository.MetaSetRow metaSetRow(DefinitionBundle.Row row) {
            return new MetaRepository.MetaSetRow(row.get("id"), row.get("name", ""), row.get("nick_name"), row.get("description"),
                    row.getBoolean("built_in", false), row.getInt("sort_order", 0),
                    row.get("type", "VALUE").toUpperCase(Locale.ROOT), null);
        }

        private MetaRepository.MetaItemRow metaItemRow(DefinitionBundle.Row row, String setType) {
            return new MetaRepository.MetaItemRow(row.get("set_id"), row.get("id"), row.get("label", ""), row.get("nick_name"),
                    row.get("ref_set_id"), row.getInt("sort_order", 0), row.getBoolean("enabled", true),
                    row.get("remark"), storedContent(row.get("set_id"), setType, row.get("content")), row.get("rule_type"),
                    ValidationSeverity.of(row.get("severity")).name());
        }

        /** Kind of a set written earlier in the same import (or already stored), null when unknown. */
        private String setTypeOf(String setId) {
            return meta.set(tenantId, setId).map(MetaRepository.MetaSetRow::setType).orElse(null);
        }

        /**
         * Restores the grouping of the sets from the prefixes the group dictionary holds.
         *
         * <p>A stored set name carries the prefix of its group, so the grouping survives an export and
         * import without extra columns; the pass runs after every row was written, because a group may
         * be created by a row that sorts behind the sets it groups.
         */
        private void regroupMetaSets() {
            Map<String, String> prefixes = new LinkedHashMap<>();
            for (MetaRepository.MetaItemRow group : meta.items(tenantId,
                    RequiredMeta.META_SET_GROUP_SET_ID)) {
                prefixes.put(group.id(), MetaSetNames.normalizePrefix(group.content()));
            }
            if (prefixes.isEmpty()) {
                return;
            }
            for (MetaRepository.MetaSetRow set : meta.sets(tenantId)) {
                if (set.builtIn() || MetaSetType.SYSTEM.name().equals(set.setType())) {
                    continue;
                }
                // the longest matching prefix wins, so a group named CFG_ beats one named C_
                String best = null;
                int bestLength = 0;
                for (Map.Entry<String, String> entry : prefixes.entrySet()) {
                    String prefix = entry.getValue();
                    if (prefix.length() > bestLength
                            && set.name().toLowerCase(Locale.ROOT).startsWith(prefix.toLowerCase(Locale.ROOT))
                            && set.name().length() > prefix.length()) {
                        best = entry.getKey();
                        bestLength = prefix.length();
                    }
                }
                if (best != null && !best.equals(set.groupId())) {
                    meta.updateSet(tenantId, set.id(), set.name(), set.nickName(), set.description(),
                            set.sortOrder(), set.setType(), best, now);
                }
            }
        }

        /**
         * Re-reads the restored definitions and keeps the strict matching invariant: a product that
         * holds a field created from a column without a header name has to stay strict.
         */
        private void enforceBlankColumnStrictness() {
            for (ProductRepository.ProductRow product : products.listAll(tenantId)) {
                if (product.strictMatch()) {
                    continue;
                }
                boolean blank = products.listFields(tenantId, product.id()).stream()
                        .anyMatch(ProductRepository.ProductFieldRow::blankColumn);
                if (blank) {
                    products.update(product.id(), product.name(), product.nickName(),
                            product.description(), true, now);
                }
            }
        }

        /** Recomputes the fingerprints of every definition, meta values influence them as well. */
        private void refreshSchemaHashes() {
            schemas.refreshAll(tenantId);
        }
    }
}
