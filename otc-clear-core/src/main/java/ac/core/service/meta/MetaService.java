package ac.core.service.meta;

import ac.core.common.ApiException;
import ac.core.common.ErrorCode;
import ac.core.common.Ids;
import ac.core.common.TimeProvider;
import ac.core.persistence.BaseProductRepository;
import ac.core.persistence.MetaRepository;
import ac.core.persistence.ProductRepository;
import ac.core.service.audit.AuditModule;
import ac.core.service.audit.AuditService;
import ac.core.service.product.MetaLookup;
import ac.core.service.product.SchemaRefresher;
import ac.domain.product.FieldFormats;
import ac.domain.product.FieldType;
import ac.domain.validation.RuleExpression;
import ac.domain.validation.RuleSyntaxException;
import ac.domain.validation.ValidationOutcome;
import ac.domain.validation.ValidationRule;
import ac.domain.validation.ValidationRuleType;
import ac.domain.validation.ValidationSeverity;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Field meta information: named enumerations used by the field definition dimensions. */
@Service
public class MetaService {

    private static final int CONTENT_LENGTH = 512;
    private static final int NICK_NAME_LENGTH = 128;
    /** Longest member name accepted by the dictionary, matching the column of {@code meta_item}. */
    private static final int LABEL_LENGTH = 200;
    /** Lines one batch add request accepts; a paste beyond this asks for a smaller batch. */
    private static final int MAX_BULK_ITEMS = 500;
    /** Sample values accepted by the rule test endpoint. */
    private static final int MAX_SAMPLE_TEXT_LENGTH = 4_000;

    private final MetaRepository meta;
    private final BaseProductRepository baseProducts;
    private final ProductRepository products;
    private final MetaLookup lookup;
    private final TimeProvider time;
    private final AuditService audit;
    private final SchemaRefresher schemas;

    public MetaService(MetaRepository meta, BaseProductRepository baseProducts, ProductRepository products,
            MetaLookup lookup, TimeProvider time, AuditService audit, SchemaRefresher schemas) {
        this.meta = meta;
        this.baseProducts = baseProducts;
        this.products = products;
        this.lookup = lookup;
        this.time = time;
        this.audit = audit;
        this.schemas = schemas;
    }

    /**
     * Meta set summary.
     *
     * @param id          generated id, immutable and never typed by the user
     * @param name        display name
     * @param nickName    optional alias, unique inside the tenant
     * @param description description
     * @param builtIn     true for the sets the application relies on
     * @param sortOrder   display order
     * @param type        {@code VALUE}, {@code FORMULA}, {@code TAG}, {@code VALIDATION} or {@code SYSTEM}
     * @param kind        kind shown as the set type: the stored type, or {@code VALUE} for a system set,
     *                    which holds plain values whatever the internal marker is
     * @param itemCount   number of items
     * @param valueTypeLinked true when the set is offered as a field value type, which the built-in
     *                    value type set holds as a member referencing this set
     * @param valueTypeUsage  number of field definitions using that linked value type, so the switch
     *                    can be locked while the value type is in use
     * @param name        name shown to the user, without the prefix of its group
     * @param storedName  name actually stored, which carries the group prefix
     * @param groupId     group the set belongs to, {@code null} when it is not grouped
     * @param groupName   name of that group, {@code null} when it is not grouped
     * @param groupPrefix prefix of that group, {@code null} when it is not grouped
     */
    public record SetView(String id, String name, String storedName, String nickName, String description,
            boolean builtIn, int sortOrder, String type, String kind, long itemCount, boolean valueTypeLinked,
            long valueTypeUsage, String groupId, String groupName, String groupPrefix) {
    }

    /**
     * One group of the meta sets: a member of the built-in {@code _META_SET_GROUP} dictionary.
     *
     * @param id        id of the dictionary value that names the group
     * @param name      group name shown in the tree
     * @param prefix    prefix prepended to the stored name of every set of the group
     * @param sortOrder display order of the group
     * @param enabled   false for a group that can no longer take new sets
     * @param setCount  number of sets currently grouped here
     */
    public record SetGroupView(String id, String name, String prefix, int sortOrder, boolean enabled,
            long setCount) {
    }

    /**
     * Meta item view.
     *
     * @param id         generated id stored on fields and referenced by rule expressions
     * @param label      display label
     * @param nickName   optional alias, unique inside the set
     * @param refSetId   referenced set when the item acts as an enumeration reference
     * @param sortOrder  display order
     * @param enabled    only enabled items are selectable
     * @param remark     free form note
     * @param content    value text of a VALUE set, the formula of a FORMULA set or the pattern of a
     *                   VALIDATION set
     * @param ruleType   {@code REGEX} or {@code WILDCARD} for the pattern of a VALIDATION set
     * @param severity   {@code WARN} or {@code ERROR} for a rule that rejects a value
     * @param readonly   true when the application requires this value, so it cannot be edited or deleted
     */
    public record ItemView(String id, String label, String nickName, String refSetId, int sortOrder,
            boolean enabled, String remark, String content, String ruleType, String severity,
            boolean readonly) {
    }

    /**
     * Outcome of one batch add: the members it created and the names it left alone because the set
     * already held them (or the same paste repeated them), both in pasted order.
     *
     * @param created added member labels
     * @param skipped labels that already existed
     */
    public record BulkCreateResult(List<String> created, List<String> skipped) {
        public BulkCreateResult {
            created = List.copyOf(created);
            skipped = List.copyOf(skipped);
        }
    }

    /** One selectable option list of the field editor. */
    public record OptionSet(String id, String name, String type, List<ItemView> items) {

        public OptionSet {
            items = List.copyOf(items);
        }
    }

    /**
     * Options of the field editor.
     *
     * @param valueTypes the built-in value type set
     * @param roles      the built-in role set
     * @param tags       every enabled value of the {@code TAG} sets
     */
    public record FieldOptions(OptionSet valueTypes, OptionSet roles, List<ItemView> tags) {

        public FieldOptions {
            tags = List.copyOf(tags);
        }
    }

    public List<SetView> sets(String tenantId) {
        Map<String, Long> counts = meta.itemCounts(tenantId);
        Map<String, MetaRepository.MetaItemRow> links = valueTypeLinks(tenantId);
        // the usage is only read when a set is offered as a value type, and is read once for all sets
        Map<String, Long> usage = links.isEmpty() ? Map.of() : fieldUsage(tenantId);
        Map<String, String> prefixes = groupPrefixes(tenantId);
        Map<String, String> groupNames = groupNames(tenantId);
        List<SetView> views = new ArrayList<>();
        for (MetaRepository.MetaSetRow row : meta.sets(tenantId)) {
            MetaRepository.MetaItemRow link = links.get(row.id());
            // only a set the user created can be grouped, so a system or built-in set never shows one
            String groupId = row.builtIn() || isSystemSet(row) ? null : row.groupId();
            String prefix = groupId == null ? null : prefixes.get(groupId);
            views.add(new SetView(row.id(), MetaSetNames.displayName(row.name(), prefix), row.name(),
                    row.nickName(), row.description(), row.builtIn(), row.sortOrder(), row.setType(),
                    displayKind(row), counts.getOrDefault(row.id(), 0L), link != null,
                    link == null ? 0L : usageOf(usage, link.id(), false), groupId,
                    groupId == null ? null : groupNames.get(groupId), prefix));
        }
        return views;
    }

    /**
     * Groups of the meta sets, in dictionary order.
     *
     * <p>Only values of the built-in {@code _META_SET_GROUP} dictionary are groups; their content is
     * the prefix every set of the group is stored with.
     */
    public List<SetGroupView> setGroups(String tenantId) {
        List<SetGroupView> groups = new ArrayList<>();
        for (MetaRepository.MetaItemRow item : meta.items(tenantId, RequiredMeta.META_SET_GROUP_SET_ID)) {
            groups.add(new SetGroupView(item.id(), item.label(), MetaSetNames.normalizePrefix(item.content()),
                    item.sortOrder(), item.enabled(),
                    meta.countSetsInGroup(tenantId, item.id())));
        }
        return groups;
    }

    /** Group id to the prefix its sets are stored with. */
    private Map<String, String> groupPrefixes(String tenantId) {
        Map<String, String> prefixes = new LinkedHashMap<>();
        for (MetaRepository.MetaItemRow item : meta.items(tenantId, RequiredMeta.META_SET_GROUP_SET_ID)) {
            prefixes.put(item.id(), MetaSetNames.normalizePrefix(item.content()));
        }
        return prefixes;
    }

    /** Group id to its name. */
    private Map<String, String> groupNames(String tenantId) {
        Map<String, String> names = new LinkedHashMap<>();
        for (MetaRepository.MetaItemRow item : meta.items(tenantId, RequiredMeta.META_SET_GROUP_SET_ID)) {
            names.put(item.id(), item.label());
        }
        return names;
    }

    /**
     * Resolves the group a set is created in or moved to.
     *
     * @param groupId requested group, must name a value of the group dictionary
     * @return the group id, or {@code null} when the set stays outside any group
     * @throws ApiException invalid when the group does not exist
     */
    private MetaRepository.MetaItemRow requireGroup(String tenantId, String groupId) {
        if (groupId == null || groupId.isBlank()) {
            return null;
        }
        return meta.item(tenantId, RequiredMeta.META_SET_GROUP_SET_ID, groupId.trim())
                .orElseThrow(() -> ApiException.invalid("Meta set group does not exist"));
    }

    /** Stored name of a set the user named, with the prefix of its group in front. */
    private static String storedSetName(String displayName, MetaRepository.MetaItemRow group) {
        String prefix = group == null ? null : MetaSetNames.normalizePrefix(group.content());
        String stored = MetaSetNames.storedName(displayName, prefix);
        if (stored.length() > MetaSetNames.MAX_LENGTH) {
            throw ApiException.invalid("The set name with its group prefix exceeds "
                    + MetaSetNames.MAX_LENGTH + " characters: " + stored);
        }
        return stored;
    }

    public List<ItemView> items(String tenantId, String setId) {
        MetaRepository.MetaSetRow set = requireSet(tenantId, setId);
        // a system set is read-only as a whole, so every one of its values is read-only too
        boolean readOnly = isSystemSet(set);
        return meta.items(tenantId, setId).stream().map(item -> toView(item, readOnly)).toList();
    }

    /** Options of the field editor: value types, roles and the tag values. */
    public FieldOptions options(String tenantId) {
        List<MetaRepository.MetaSetRow> sets = meta.sets(tenantId);
        Map<String, Boolean> readOnlySets = new LinkedHashMap<>();
        for (MetaRepository.MetaSetRow set : sets) {
            readOnlySets.put(set.id(), isSystemSet(set));
        }
        Map<String, List<ItemView>> bySet = new LinkedHashMap<>();
        for (MetaRepository.MetaItemRow item : meta.allItems(tenantId)) {
            if (!item.enabled()) {
                continue;
            }
            bySet.computeIfAbsent(item.setId(), key -> new ArrayList<>())
                    .add(toView(item, readOnlySets.getOrDefault(item.setId(), false)));
        }
        // the value type list of the field editor is the union of the system set and the built-in set
        // the user fills, system values first so the well known parsers stay at the top
        String valueTypeName = sets.stream().filter(set -> RequiredMeta.VALUE_TYPE_SET_ID.equals(set.id()))
                .map(MetaRepository.MetaSetRow::name).findFirst().orElse("");
        List<ItemView> valueTypeItems = new ArrayList<>(
                bySet.getOrDefault(RequiredMeta.VALUE_TYPE_SET_ID, List.of()));
        valueTypeItems.addAll(bySet.getOrDefault(RequiredMeta.FIELD_VALUE_TYPE_SET_ID, List.of()));
        OptionSet valueTypes = new OptionSet(RequiredMeta.VALUE_TYPE_SET_ID, valueTypeName,
                MetaSetType.VALUE.name(), valueTypeItems);
        OptionSet roles = sets.stream().filter(set -> RequiredMeta.FIELD_ROLE_SET_ID.equals(set.id()))
                .findFirst()
                .map(set -> new OptionSet(set.id(), set.name(), set.setType(),
                        bySet.getOrDefault(set.id(), List.of())))
                .orElse(new OptionSet(RequiredMeta.FIELD_ROLE_SET_ID, "", MetaSetType.VALUE.name(), List.of()));
        List<ItemView> tags = new ArrayList<>();
        tags.addAll(bySet.getOrDefault(RequiredMeta.FIELD_TAG_SET_ID, List.of()));
        for (MetaRepository.MetaSetRow set : sets) {
            if (MetaSetType.TAG.name().equals(set.setType())
                    && !RequiredMeta.FIELD_TAG_SET_ID.equals(set.id())) {
                tags.addAll(bySet.getOrDefault(set.id(), List.of()));
            }
        }
        return new FieldOptions(valueTypes, roles, tags);
    }

    /**
     * Creates a set the user maintains.
     *
     * @param groupId     group of the dictionary the set belongs to, {@code null} leaves it ungrouped;
     *                    the group prefix is prepended to the stored name
     * @param asValueType true links the new set as a selectable field value type, which adds a member
     *                    referencing it to the built-in value type set
     */
    @Transactional
    public SetView createSet(String tenantId, String name, String nickName, String description,
            Integer sortOrder, String type, Boolean asValueType, String groupId) {
        String label = requireSetName(name);
        MetaRepository.MetaItemRow group = requireGroup(tenantId, groupId);
        String stored = storedSetName(label, group);
        requireFreeSetName(tenantId, stored, null);
        String nick = normalizeNickName(nickName);
        if (nick != null && meta.setNickNameTaken(tenantId, nick, null)) {
            throw new ApiException(ErrorCode.CONFLICT,
                    "Nickname '" + nick + "' is already used by another set");
        }
        String id = Ids.newId();
        int order = sortOrder == null || sortOrder <= 0 ? meta.sets(tenantId).size() + 1 : sortOrder;
        String setType = requireSetType(type).name();
        // the value type member is created first, so a rejected name leaves no half created set behind;
        // its label is the name the user typed, so the field editor lists sets without their prefix
        MetaRepository.MetaItemRow link = Boolean.TRUE.equals(asValueType)
                ? linkValueType(tenantId, id, label, setType) : null;
        meta.insertSet(tenantId, new MetaRepository.MetaSetRow(id, stored, nick, description, false, order,
                setType, group == null ? null : group.id()), time.nowUtc());
        audit.record(tenantId, AuditModule.META_DICTIONARY, AuditService.ENTITY_META_SET, id, "CREATE",
                Map.of("name", stored, "type", setType, "valueType", link != null));
        schemas.refreshAll(tenantId);
        return new SetView(id, label, stored, nick, description, false, order, setType, setType, 0,
                link != null, 0, group == null ? null : group.id(),
                group == null ? null : group.label(),
                group == null ? null : MetaSetNames.normalizePrefix(group.content()));
    }

    /**
     * Updates a set; {@code null} type keeps the stored kind and {@code null} value type flag keeps the
     * current link state.
     *
     * @param groupId     group to move the set into, blank clears the grouping, {@code null} keeps it;
     *                    moving a set rewrites its stored name with the prefix of its new group
     * @param asValueType true links the set as a field value type, false removes the link
     */
    @Transactional
    public void updateSet(String tenantId, String setId, String name, String nickName, String description,
            Integer sortOrder, String type, Boolean asValueType, String groupId) {
        MetaRepository.MetaSetRow row = requireSet(tenantId, setId);
        requireEditableSet(row);
        String label = requireSetName(name, setId);
        MetaRepository.MetaItemRow group;
        MetaRepository.MetaItemRow currentGroup = row.groupId() == null ? null
                : meta.item(tenantId, RequiredMeta.META_SET_GROUP_SET_ID, row.groupId()).orElse(null);
        if (groupId == null) {
            group = currentGroup;
        } else {
            group = requireGroup(tenantId, groupId);
            if (row.builtIn() || isSystemSet(row)) {
                if (group != null) {
                    throw ApiException.invalid("A system or built-in meta set cannot be grouped");
                }
                group = null;
            }
        }
        String stored = storedSetName(label, group);
        requireFreeSetName(tenantId, stored, setId);
        String nick = normalizeNickName(nickName);
        if (nick != null && meta.setNickNameTaken(tenantId, nick, setId)) {
            throw new ApiException(ErrorCode.CONFLICT,
                    "Nickname '" + nick + "' is already used by another set");
        }
        int order = sortOrder == null || sortOrder <= 0 ? row.sortOrder() : sortOrder;
        String setType = type == null || type.isBlank() ? row.setType() : requireSetType(type).name();
        // a built-in set keeps its kind: the application composes it into the value types or the
        // catalogue, so only the name, description and order stay under user control
        if (isBuiltInSet(row) && !setType.equals(row.setType())) {
            throw ApiException.invalid("The content type of built-in meta set '" + row.name()
                    + "' cannot be changed");
        }
        MetaRepository.MetaItemRow link = valueTypeLinks(tenantId).get(setId);
        if (link != null && !setType.equals(row.setType())) {
            throw new ApiException(ErrorCode.CONFLICT,
                    "Meta set '" + row.name()
                            + "' is offered as a field value type; turn that off before changing its content type",
                    Map.of("setId", setId));
        }
        meta.updateSet(tenantId, setId, stored, nick, description, order, setType,
                group == null ? null : group.id(), time.nowUtc());
        if (link == null) {
            if (Boolean.TRUE.equals(asValueType)) {
                linkValueType(tenantId, setId, label, setType);
            }
        } else if (Boolean.FALSE.equals(asValueType)) {
            requireUnusedValueTypeLink(tenantId, label, link);
            meta.deleteItem(tenantId, RequiredMeta.FIELD_VALUE_TYPE_SET_ID, link.id());
        } else if (!link.label().equals(label)) {
            // the member carries the name the user typed, so a rename keeps both in step
            requireFreeValueTypeName(tenantId, label, link.id());
            meta.updateItem(tenantId, RequiredMeta.FIELD_VALUE_TYPE_SET_ID, link.id(), label, link.nickName(),
                    setId, link.sortOrder(), link.enabled(), link.remark(), null, null,
                    normalizedSeverity(link.severity()), time.nowUtc());
        }
        audit.record(tenantId, AuditModule.META_DICTIONARY, AuditService.ENTITY_META_SET, row.id(), "UPDATE",
                Map.of("name", stored, "type", setType, "valueType", link != null || Boolean.TRUE.equals(asValueType)));
        schemas.refreshAll(tenantId);
    }

    @Transactional
    public void deleteSet(String tenantId, String setId) {
        MetaRepository.MetaSetRow row = requireSet(tenantId, setId);
        if (isSystemSet(row)) {
            throw ApiException.invalid("System meta set '" + row.name() + "' cannot be deleted");
        }
        if (isBuiltInSet(row)) {
            throw ApiException.invalid("Built-in meta set '" + row.name() + "' cannot be deleted");
        }
        // the member of the built-in value type set is the link of this set, so it is removed with it
        MetaRepository.MetaItemRow link = valueTypeLinks(tenantId).get(setId);
        List<String> referencing = new ArrayList<>();
        for (MetaRepository.MetaItemRow item : meta.allItems(tenantId)) {
            if (setId.equals(item.refSetId()) && (link == null || !link.id().equals(item.id()))) {
                referencing.add(item.label());
            }
        }
        if (!referencing.isEmpty()) {
            throw new ApiException(ErrorCode.CONFLICT,
                    "Meta set '" + row.name() + "' is referenced by " + String.join(", ", referencing),
                    Map.of("referencing", referencing));
        }
        if (link != null) {
            requireUnusedValueTypeLink(tenantId, row.name(), link);
        }
        List<String> used = new ArrayList<>();
        Map<String, Long> usageMap = fieldUsage(tenantId);
        boolean byRule = isValidationSet(tenantId, setId);
        for (MetaRepository.MetaItemRow item : meta.items(tenantId, setId)) {
            long usage = usageOf(usageMap, item.id(), byRule);
            if (usage > 0) {
                used.add(item.label() + " (" + usage + ")");
            }
        }
        if (!used.isEmpty()) {
            // validation rules are referenced by field expressions, so deleting the set would leave them dangling
            throw new ApiException(ErrorCode.CONFLICT,
                    "Meta set '" + row.name() + "' is used by field definitions: " + String.join(", ", used),
                    Map.of("usage", used));
        }
        if (link != null) {
            meta.deleteItem(tenantId, RequiredMeta.FIELD_VALUE_TYPE_SET_ID, link.id());
        }
        meta.deleteSet(tenantId, setId);
        audit.record(tenantId, AuditModule.META_DICTIONARY, AuditService.ENTITY_META_SET, setId, "DELETE",
                Map.of("name", row.name()));
        schemas.refreshAll(tenantId);
    }

    /**
     * Creates one member of a set.
     *
     * <p>A member of the group dictionary also carries the prefix its sets are stored with, so two
     * groups can never share a prefix: the stored names would collide.
     */
    @Transactional
    public ItemView createItem(String tenantId, String setId, String label, String nickName, String refSetId,
            Integer sortOrder, String remark, String content, String ruleType, String severity) {
        MetaRepository.MetaSetRow set = requireSet(tenantId, setId);
        requireEditableSet(set);
        String text = requireText(label, "Item label");
        requireFreeItemLabel(tenantId, setId, text, null);
        requireFreeValueTypeLabel(tenantId, setId, text, null);
        String nick = normalizeNickName(nickName);
        if (nick != null && meta.itemNickNameTaken(tenantId, setId, nick, null)) {
            throw new ApiException(ErrorCode.CONFLICT,
                    "Nickname '" + nick + "' is already used by another item of this set");
        }
        String id = Ids.newId();
        String ref = normalizeRef(tenantId, refSetId, set);
        requireLinkableValueType(set, ref);
        String itemContent = requireContent(set, content);
        requireFreeGroupPrefix(tenantId, setId, itemContent, null);
        String type = requireRuleType(set, itemContent, ruleType);
        String level = requireSeverity(set, severity);
        int order = sortOrder == null || sortOrder <= 0
                ? meta.items(tenantId, setId).size() + 1 : sortOrder;
        requireFreeOrder(tenantId, setId, order, null);
        meta.insertItem(tenantId, new MetaRepository.MetaItemRow(setId, id, text, nick, ref, order, true,
                remark, itemContent, type, level), time.nowUtc());
        audit.record(tenantId, AuditModule.META_DICTIONARY, AuditService.ENTITY_META_ITEM, id, "CREATE",
                Map.of("label", text, "setName", set.name()));
        schemas.refreshAll(tenantId);
        return new ItemView(id, text, nick, ref, order, true, remark, itemContent, type, level,
                false);
    }

    /**
     * Adds one member per pasted line, skipping the names the set already holds.
     *
     * <p>Only sets whose member name <em>is</em> the value are supported (value and tag sets); a
     * formula, rule or format member carries a content that a bare name cannot fill. Lines are
     * trimmed, blank lines are dropped, a name repeated inside the request is added once, and a name
     * the set already holds (case insensitive) is reported as skipped instead of failing the batch.
     * The new members are appended in the pasted order.
     *
     * @param tenantId tenant of the set
     * @param setId    set receiving the members
     * @param text     pasted text, one member per line
     * @return the added labels and the labels that were skipped, both in pasted order
     * @throws ApiException invalid when the text is empty or holds more lines than one batch allows,
     *                      conflict when the set is a system set
     */
    @Transactional
    public BulkCreateResult createItems(String tenantId, String setId, String text) {
        MetaRepository.MetaSetRow set = requireSet(tenantId, setId);
        requireEditableSet(set);
        if (!isNameOnlySet(set) || RequiredMeta.META_SET_GROUP_SET_ID.equals(setId)) {
            throw ApiException.invalid("Batch add is only available for value and tag sets; set '"
                    + set.name() + "' holds rich members");
        }
        List<String> lines = splitLines(text);
        if (lines.isEmpty()) {
            throw ApiException.invalid("Paste at least one member, one per line");
        }
        if (lines.size() > MAX_BULK_ITEMS) {
            throw new ApiException(ErrorCode.LIMIT_EXCEEDED, "Batch add is limited to "
                    + MAX_BULK_ITEMS + " lines per request", Map.of("lines", lines.size()));
        }
        List<MetaRepository.MetaItemRow> existing = meta.items(tenantId, setId);
        Set<String> taken = existing.stream()
                .map(row -> row.label().toLowerCase(Locale.ROOT))
                .collect(Collectors.toCollection(LinkedHashSet::new));
        int order = existing.stream().mapToInt(MetaRepository.MetaItemRow::sortOrder).max().orElse(0);
        List<String> created = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        LocalDateTime now = time.nowUtc();
        for (String label : lines) {
            if (taken.contains(label.toLowerCase(Locale.ROOT))) {
                skipped.add(label);
                continue;
            }
            requireFreeValueTypeLabel(tenantId, setId, label, null);
            String id = Ids.newId();
            order++;
            meta.insertItem(tenantId, new MetaRepository.MetaItemRow(setId, id, label, null, null, order,
                    true, null, null, null, null), now);
            taken.add(label.toLowerCase(Locale.ROOT));
            created.add(label);
            audit.record(tenantId, AuditModule.META_DICTIONARY, AuditService.ENTITY_META_ITEM, id, "CREATE",
                    Map.of("label", label, "setName", set.name(), "bulk", true));
        }
        if (!created.isEmpty()) {
            schemas.refreshAll(tenantId);
        }
        return new BulkCreateResult(created, skipped);
    }

    /**
     * Splits pasted text into member names: one per line, trimmed, blank lines dropped. A repeated name
     * is kept here so the caller can report it as skipped instead of silently dropping it.
     *
     * @param text pasted text, may be {@code null}
     * @return the names in pasted order
     * @throws ApiException invalid when a line exceeds the label length
     */
    private static List<String> splitLines(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        List<String> lines = new ArrayList<>();
        for (String line : text.split("\\r?\\n|\\r")) {
            String label = line.trim();
            if (label.isEmpty()) {
                continue;
            }
            if (label.length() > LABEL_LENGTH) {
                throw ApiException.invalid("Member name exceeds " + LABEL_LENGTH + " characters: "
                        + label.substring(0, 40) + "...");
            }
            lines.add(label);
        }
        return lines;
    }

    /** Tells whether the member name of a set is the value itself, so a name-only batch fits. */
    private static boolean isNameOnlySet(MetaRepository.MetaSetRow set) {
        String type = set.setType();
        return MetaSetType.VALUE.name().equals(type) || MetaSetType.TAG.name().equals(type);
    }

    /**
     * Updates an item; {@code null} order or enable flag keeps the stored value.
     */
    @Transactional
    public void updateItem(String tenantId, String setId, String itemId, String label, String nickName,
            String refSetId, Integer sortOrder, Boolean enabled, String remark, String content,
            String ruleType, String severity) {
        MetaRepository.MetaSetRow set = requireSet(tenantId, setId);
        requireEditableSet(set);
        MetaRepository.MetaItemRow row = meta.item(tenantId, setId, itemId)
                .orElseThrow(() -> ApiException.notFound(
                        "Item '" + itemId + "' does not exist in set '" + set.name() + "'"));
        requireEditable(setId, itemId);
        requireNotValueTypeLink(row);
        String text = requireText(label, "Item label");
        requireFreeItemLabel(tenantId, setId, text, itemId);
        requireFreeValueTypeLabel(tenantId, setId, text, itemId);
        String nick = normalizeNickName(nickName);
        if (nick != null && meta.itemNickNameTaken(tenantId, setId, nick, itemId)) {
            throw new ApiException(ErrorCode.CONFLICT,
                    "Nickname '" + nick + "' is already used by another item of this set");
        }
        String ref = normalizeRef(tenantId, refSetId, set);
        requireLinkableValueType(set, ref);
        int order = sortOrder == null || sortOrder <= 0 ? row.sortOrder() : sortOrder;
        requireFreeOrder(tenantId, setId, order, itemId);
        boolean on = enabled == null ? row.enabled() : enabled;
        if (!on) {
            requireUnusedGroup(tenantId, setId, itemId);
        }
        String itemContent = requireContent(set, content);
        requireFreeGroupPrefix(tenantId, setId, itemContent, itemId);
        String type = requireRuleType(set, itemContent, ruleType == null ? row.ruleType() : ruleType);
        String level = severity == null || severity.isBlank()
                ? normalizedSeverity(row.severity()) : requireSeverity(set, severity);
        meta.updateItem(tenantId, setId, itemId, text, nick, ref, order, on,
                remark, itemContent, type, level, time.nowUtc());
        // a new prefix renames every set of the group: their stored name carries it
        if (RequiredMeta.META_SET_GROUP_SET_ID.equals(setId)) {
            applyGroupPrefix(tenantId, itemId, row.content(), itemContent);
        }
        audit.record(tenantId, AuditModule.META_DICTIONARY, AuditService.ENTITY_META_ITEM, row.id(), "UPDATE",
                Map.of("label", text, "enabled", on, "setName", set.name()));
        schemas.refreshAll(tenantId);
    }

    /**
     * Rejects a prefix another group already uses: the stored set names are unique on their own, so two
     * groups sharing a prefix could not hold a set of the same name.
     *
     * @throws ApiException conflict when the prefix belongs to another group of the dictionary
     */
    private void requireFreeGroupPrefix(String tenantId, String setId, String prefix, String currentItemId) {
        if (!RequiredMeta.META_SET_GROUP_SET_ID.equals(setId) || prefix == null) {
            return;
        }
        for (MetaRepository.MetaItemRow other : meta.items(tenantId, setId)) {
            if (currentItemId != null && currentItemId.equals(other.id())) {
                continue;
            }
            if (prefix.equalsIgnoreCase(other.content())) {
                throw new ApiException(ErrorCode.CONFLICT,
                        "Prefix '" + prefix + "' is already used by group '" + other.label() + "'",
                        Map.of("itemId", other.id()));
            }
        }
    }

    /**
     * Rewrites the stored name of every set of a group whose prefix changed, keeping the name the user
     * sees.
     *
     * @param oldPrefix prefix before the edit, may be {@code null} for a member created without one
     * @param newPrefix prefix after the edit
     * @throws ApiException conflict when a rewritten name would collide with another set
     */
    private void applyGroupPrefix(String tenantId, String groupId, String oldPrefix, String newPrefix) {
        if (newPrefix == null || newPrefix.equalsIgnoreCase(oldPrefix)) {
            return;
        }
        String from = oldPrefix == null || oldPrefix.isBlank() ? null : oldPrefix;
        List<MetaRepository.MetaSetRow> sets = meta.setsInGroup(tenantId, groupId);
        if (sets.isEmpty()) {
            return;
        }
        List<String> planned = new ArrayList<>();
        for (MetaRepository.MetaSetRow set : sets) {
            String shortName = MetaSetNames.displayName(set.name(), from);
            String stored = MetaSetNames.storedName(shortName, newPrefix);
            meta.setByName(tenantId, stored).ifPresent(existing -> {
                if (!existing.id().equals(set.id())) {
                    throw new ApiException(ErrorCode.CONFLICT,
                            "Prefix '" + newPrefix + "' would make set '" + stored + "' collide with '"
                                    + existing.name() + "'");
                }
            });
            planned.add(stored);
        }
        for (int index = 0; index < sets.size(); index++) {
            meta.updateSetName(tenantId, sets.get(index).id(), planned.get(index), time.nowUtc());
        }
    }

    /**
     * Refuses edits of the values the application itself relies on.
     *
     * @throws ApiException conflict when the value is one of {@link RequiredMeta}
     */
    private void requireEditable(String setId, String itemId) {
        if (RequiredMeta.isProtected(setId, itemId)) {
            throw new ApiException(ErrorCode.CONFLICT,
                    "This value is required by the product definition and cannot be edited or deleted",
                    Map.of("setId", setId, "itemId", itemId));
        }
    }

    /**
     * Refuses deleting or disabling a grouping value that sets or base products still belong to: the
     * dictionary is the only place the grouping is read from, so they would lose it.
     *
     * @throws ApiException conflict when sets or base products of the tenant point at the value
     */
    private void requireUnusedGroup(String tenantId, String setId, String itemId) {
        if (RequiredMeta.META_SET_GROUP_SET_ID.equals(setId)) {
            long sets = meta.countSetsInGroup(tenantId, itemId);
            if (sets > 0) {
                throw new ApiException(ErrorCode.CONFLICT,
                        "This meta set group holds " + sets + " set(s); move them to another group first",
                        Map.of("usage", sets));
            }
            return;
        }
        if (!RequiredMeta.BASE_PRODUCT_GROUP_SET_ID.equals(setId)) {
            return;
        }
        long bases = baseProducts.countByGroup(tenantId, itemId);
        if (bases > 0) {
            throw new ApiException(ErrorCode.CONFLICT,
                    "This product group holds " + bases + " base product(s); move them first",
                    Map.of("usage", bases));
        }
    }

    /**
     * Refuses a value type name another value type already uses: the two value type sets are offered as
     * one list, so a duplicated name would make the choice ambiguous.
     *
     * @throws ApiException conflict when the label exists in either value type set
     */
    private void requireFreeValueTypeName(String tenantId, String label, String currentItemId) {
        for (String valueTypeSet : List.of(RequiredMeta.VALUE_TYPE_SET_ID,
                RequiredMeta.FIELD_VALUE_TYPE_SET_ID)) {
            for (MetaRepository.MetaItemRow item : meta.items(tenantId, valueTypeSet)) {
                if (item.label().equalsIgnoreCase(label) && !item.id().equals(currentItemId)) {
                    throw new ApiException(ErrorCode.CONFLICT,
                            "Value type '" + label + "' is already defined", Map.of("label", label));
                }
            }
        }
    }

    /** Refuses a value type name the value type sets already use, whatever set the item belongs to. */
    private void requireFreeValueTypeLabel(String tenantId, String setId, String label, String currentItemId) {
        if (!RequiredMeta.FIELD_VALUE_TYPE_SET_ID.equals(setId)) {
            return;
        }
        requireFreeValueTypeName(tenantId, label, currentItemId);
    }

    /**
     * Value type members of the built-in set are offered as field value types, so a member referencing a
     * set is the link of that set's "as field value type" switch: it is created, renamed and removed
     * through the switch, never as an ordinary member.
     *
     * @throws ApiException conflict when the stored member is such a link
     */
    private static void requireNotValueTypeLink(MetaRepository.MetaItemRow row) {
        if (RequiredMeta.FIELD_VALUE_TYPE_SET_ID.equals(row.setId()) && row.refSetId() != null
                && !row.refSetId().isBlank()) {
            throw new ApiException(ErrorCode.CONFLICT,
                    "Value type '" + row.label()
                            + "' is linked to a meta set; turn the switch off on that set instead",
                    Map.of("itemId", row.id()));
        }
    }

    /**
     * Refuses a value type that references a set: that reference is the link of the set's own switch.
     *
     * @throws ApiException invalid when a member of the built-in value type set would reference a set
     */
    private static void requireLinkableValueType(MetaRepository.MetaSetRow set, String refSetId) {
        if (refSetId != null && RequiredMeta.FIELD_VALUE_TYPE_SET_ID.equals(set.id())) {
            throw ApiException.invalid("Value type '" + set.name()
                    + "' cannot reference another set; turn on the value type switch of that set instead");
        }
    }

    /** Value types of the tenant that are links to a set, keyed by the set they reference. */
    private Map<String, MetaRepository.MetaItemRow> valueTypeLinks(String tenantId) {
        Map<String, MetaRepository.MetaItemRow> links = new LinkedHashMap<>();
        for (MetaRepository.MetaItemRow item : meta.items(tenantId, RequiredMeta.FIELD_VALUE_TYPE_SET_ID)) {
            if (item.refSetId() != null && !item.refSetId().isBlank()) {
                links.putIfAbsent(item.refSetId(), item);
            }
        }
        return links;
    }

    /**
     * Offers a value set as a field value type by adding a member that references it to the built-in
     * value type set; a field definition stores that member as its value type.
     *
     * @return the created member
     * @throws ApiException invalid when the set is not a value set
     * @throws ApiException conflict when the name is already used by another value type
     */
    private MetaRepository.MetaItemRow linkValueType(String tenantId, String setId, String label,
            String setType) {
        if (!MetaSetType.VALUE.name().equals(setType)) {
            throw ApiException.invalid("Only a set of the value kind can be offered as a field value type");
        }
        requireFreeValueTypeName(tenantId, label, null);
        List<MetaRepository.MetaItemRow> members = meta.items(tenantId, RequiredMeta.FIELD_VALUE_TYPE_SET_ID);
        int order = members.stream().mapToInt(MetaRepository.MetaItemRow::sortOrder).max().orElse(0) + 1;
        MetaRepository.MetaItemRow link = new MetaRepository.MetaItemRow(
                RequiredMeta.FIELD_VALUE_TYPE_SET_ID, Ids.newId(), label, null, setId, order, true,
                "由集合的「作为字段值类型」开关生成，成员名称随集合名称同步", null, null, null);
        meta.insertItem(tenantId, link, time.nowUtc());
        return link;
    }

    /**
     * Refuses removing a value type that field definitions still use.
     *
     * @throws ApiException conflict when fields reference the linked value type
     */
    private void requireUnusedValueTypeLink(String tenantId, String setName, MetaRepository.MetaItemRow link) {
        long usage = usageOf(fieldUsage(tenantId), link.id(), false);
        if (usage > 0) {
            throw new ApiException(ErrorCode.CONFLICT,
                    "Meta set '" + setName + "' is the value type of " + usage
                            + " field definition(s); remove those references first",
                    Map.of("usage", usage));
        }
    }

    /** Rejects an order already used by another item of the same set. */
    private void requireFreeOrder(String tenantId, String setId, int sortOrder, String currentItemId) {
        for (MetaRepository.MetaItemRow item : meta.items(tenantId, setId)) {
            if (item.sortOrder() == sortOrder && !item.id().equals(currentItemId)) {
                throw new ApiException(ErrorCode.CONFLICT,
                        "Order " + sortOrder + " is already used by another item",
                        Map.of("sortOrder", sortOrder));
            }
        }
    }

    /**
     * Rewrites the order of every item of a set.
     *
     * @param tenantId tenant scope
     * @param setId    set to reorder
     * @param itemIds  every stored item id in the new order
     * @return the items in their new order
     */
    @Transactional
    public List<ItemView> reorderItems(String tenantId, String setId, List<String> itemIds) {
        MetaRepository.MetaSetRow set = requireSet(tenantId, setId);
        requireEditableSet(set);
        List<MetaRepository.MetaItemRow> rows = meta.items(tenantId, setId);
        Set<String> known = new LinkedHashSet<>();
        rows.forEach(row -> known.add(row.id()));
        if (itemIds == null || !new LinkedHashSet<>(itemIds).equals(known)) {
            throw ApiException.invalid("Item list does not match the items of set '" + set.name() + "'");
        }
        LocalDateTime now = time.nowUtc();
        int order = 0;
        for (String itemId : itemIds) {
            order++;
            meta.updateItemOrder(tenantId, setId, itemId, order, now);
        }
        audit.record(tenantId, AuditModule.META_DICTIONARY, AuditService.ENTITY_META_SET, setId, "UPDATE",
                Map.of("name", set.name(), "reordered", itemIds.size()));
        // a value type lists its members in the set order, so the fingerprints follow it
        schemas.refreshAll(tenantId);
        return items(tenantId, setId);
    }

    @Transactional
    public void deleteItem(String tenantId, String setId, String itemId) {
        MetaRepository.MetaSetRow set = requireSet(tenantId, setId);
        requireEditableSet(set);
        requireEditable(setId, itemId);
        long usage = countFieldUsage(tenantId, itemId);
        if (usage > 0) {
            throw new ApiException(ErrorCode.CONFLICT,
                    "This value is used by " + usage + " field definition(s)",
                    Map.of("usage", usage));
        }
        requireUnusedGroup(tenantId, setId, itemId);
        meta.deleteItem(tenantId, setId, itemId);
        audit.record(tenantId, AuditModule.META_DICTIONARY, AuditService.ENTITY_META_ITEM, itemId, "DELETE",
                Map.of("setName", set.name()));
        schemas.refreshAll(tenantId);
    }

    public MetaRepository.MetaSetRow requireSet(String tenantId, String setId) {
        String key = setId == null ? "" : setId.trim();
        return meta.set(tenantId, key)
                .orElseThrow(() -> ApiException.notFound("Meta set '" + setId + "' does not exist"));
    }

    public boolean itemEnabled(String tenantId, String setId, String itemId) {
        return meta.item(tenantId, setId, itemId).filter(MetaRepository.MetaItemRow::enabled).isPresent();
    }

    /** True when the id names an enabled value of a {@code TAG} set or of the seeded tag dictionary. */
    public boolean tagItemEnabled(String tenantId, String itemId) {
        if (itemId == null || itemId.isBlank()) {
            return false;
        }
        return meta.itemById(tenantId, itemId.trim())
                .filter(MetaRepository.MetaItemRow::enabled)
                .map(item -> RequiredMeta.FIELD_TAG_SET_ID.equals(item.setId())
                        || meta.set(tenantId, item.setId())
                                .map(set -> MetaSetType.TAG.name().equals(set.setType()))
                                .orElse(false))
                .orElse(false);
    }

    /**
     * Name of the meta set each value type references, keyed by value type id.
     *
     * <p>A field whose value type references a set is already validated against that set by the type
     * layer, so the rule screens count it as covered instead of reporting it as unruled. The whole set
     * is read at once, because the callers ask for every field of a product. The name is returned
     * instead of the id because it is shown as the rule expression ({@code SET:<name>}).
     *
     * <p>Both value type sets are scanned: the system one and the built-in one, which holds the
     * members a set's "use as field value type" switch creates. The field editor offers their union,
     * so a field may carry either id.
     */
    public Map<String, String> valueTypeSetNames(String tenantId) {
        Map<String, String> names = new LinkedHashMap<>();
        Map<String, String> prefixes = groupPrefixes(tenantId);
        for (MetaRepository.MetaSetRow set : meta.sets(tenantId)) {
            // the marker shows the name the user sees, so a grouped set loses its prefix here
            String prefix = set.groupId() == null ? null : prefixes.get(set.groupId());
            names.put(set.id(), MetaSetNames.displayName(set.name(), prefix));
        }
        Map<String, String> sets = new LinkedHashMap<>();
        for (String valueTypeSet : List.of(RequiredMeta.VALUE_TYPE_SET_ID,
                RequiredMeta.FIELD_VALUE_TYPE_SET_ID)) {
            for (MetaRepository.MetaItemRow item : meta.items(tenantId, valueTypeSet)) {
                if (item.refSetId() != null && !item.refSetId().isBlank()) {
                    sets.put(item.id(), names.getOrDefault(item.refSetId(), item.refSetId()));
                }
            }
        }
        return sets;
    }

    /**
     * One value format a field may declare.
     *
     * @param label display label of the dictionary entry
     * @param spec  stored spec, {@code TYPE|pattern}; the field keeps it as its own property
     * @param note  remark of the entry, shown after the label in the option
     */
    public record FormatOption(String label, String spec, String note) {
    }

    /**
     * Formats that fit one value type.
     *
     * @param type        value type id, matched against the value type of a field
     * @param label       value type label, shown as the option group
     * @param defaultSpec format a field of this type is read with when it carries none
     * @param formats     options in display order
     */
    public record FormatGroup(String type, String label, String defaultSpec, List<FormatOption> formats) {

        public FormatGroup {
            formats = List.copyOf(formats);
        }
    }

    /**
     * Value formats the field dialogs may offer, grouped by value type.
     *
     * <p>The options come from the read-only dictionary {@code $FIELD_VALUE_FORMAT}, which the seed
     * fills with the formats the parsers of {@link FieldFormats} understand; adding a format is a code
     * change there and in the parser, so the two can never disagree. Only the types that store a
     * normalized copy are returned, because the others keep their raw text. A type whose dictionary is
     * empty falls back to the formats compiled into the code, so the dialog works on a database that
     * was trimmed by hand.
     */
    public List<FormatGroup> valueFormats(String tenantId) {
        List<MetaRepository.MetaItemRow> items = meta.items(tenantId, RequiredMeta.VALUE_FORMAT_SET_ID);
        MetaLookup.Lookup resolved = lookup.load(tenantId);
        List<FormatGroup> groups = new ArrayList<>();
        for (MetaLookup.ValueTypeSpec valueType : resolved.valueTypes().values()) {
            FieldType type = valueType.fieldType();
            if (!FieldFormats.supports(type)) {
                continue;
            }
            List<FormatOption> formats = new ArrayList<>();
            for (MetaRepository.MetaItemRow item : items) {
                if (item.enabled() && item.content() != null
                        && FieldFormats.typeOf(item.content()).filter(type::equals).isPresent()
                        && FieldFormats.problemOf(type, item.content()).isEmpty()) {
                    formats.add(new FormatOption(item.label(), item.content().trim(), item.remark()));
                }
            }
            if (formats.isEmpty()) {
                FieldFormats.of(type).forEach(definition -> formats
                        .add(new FormatOption(definition.label(), definition.spec(), definition.note())));
            }
            groups.add(new FormatGroup(valueType.id(), valueType.label(), FieldFormats.defaultSpec(type),
                    formats));
        }
        return groups;
    }

    private long countFieldUsage(String tenantId, String itemId) {
        return usageOf(fieldUsage(tenantId), itemId, isRule(tenantId, itemId));
    }

    private boolean isRule(String tenantId, String itemId) {
        return meta.itemById(tenantId, itemId)
                .map(item -> isValidationSet(tenantId, item.setId()))
                .orElse(false);
    }

    /** Reference count of one item inside an already computed usage map. */
    private static long usageOf(Map<String, Long> usage, String itemId, boolean byRule) {
        Long direct = usage.get(itemId);
        return direct == null ? 0 : direct;
    }

    private boolean isValidationSet(String tenantId, String setId) {
        return meta.set(tenantId, setId)
                .map(row -> MetaSetType.VALIDATION.name().equals(row.setType()))
                .orElse(false);
    }

    /**
     * Field references of every meta item of a tenant, keyed by meta item id.
     *
     * <p>One pass over all base and product fields serves the whole request: the set/item delete paths
     * check every item they hold, and a per item scan multiplied the field reads by the item count.
     */
    private Map<String, Long> fieldUsage(String tenantId) {
        Map<String, Long> usage = new LinkedHashMap<>();
        List<FieldReference> fields = new ArrayList<>();
        for (BaseProductRepository.BaseProductRow base : baseProducts.listAll(tenantId)) {
            for (BaseProductRepository.BaseFieldRow field : baseProducts.listFields(tenantId, base.id())) {
                fields.add(new FieldReference(field.valueTypeId(), field.roleId(), field.tags(),
                        field.validationExpr()));
            }
        }
        for (ProductRepository.ProductRow product : products.listAll(tenantId)) {
            for (ProductRepository.ProductFieldRow field : products.listFields(tenantId, product.id())) {
                fields.add(new FieldReference(field.valueTypeId(), field.roleId(), field.tags(),
                        field.validationExpr()));
            }
        }
        for (FieldReference field : fields) {
            if (field.valueTypeId() != null) {
                usage.merge(field.valueTypeId(), 1L, Long::sum);
            }
            if (field.roleId() != null) {
                usage.merge(field.roleId(), 1L, Long::sum);
            }
            // a tag lives only on the field, so removing its value would leave the field with a tag that
            // no longer exists and can no longer be saved
            for (String tag : field.tags()) {
                usage.merge(tag, 1L, Long::sum);
            }
            if (field.validationExpr() == null || field.validationExpr().isBlank()) {
                continue;
            }
            try {
                for (String referenced : RuleExpression.parse(field.validationExpr()).codes()) {
                    usage.merge(referenced, 1L, Long::sum);
                }
            } catch (RuleSyntaxException e) {
                // a broken expression cannot reference anything reliably
            }
        }
        return usage;
    }

    /** Values of a field that can reference a meta item. */
    private record FieldReference(String valueTypeId, String roleId, List<String> tags,
            String validationExpr) {
    }

    /**
     * Validates the set a member points at: the reference has to be a custom dictionary of the same
     * kind, and adding it must not close a loop between dictionaries.
     *
     * @param tenantId tenant of both sets
     * @param refSetId requested reference, may be blank for "no reference"
     * @param ownSet   set holding the member
     * @return the trimmed reference, or null when the member references nothing
     * @throws ApiException invalid when the set does not exist, is a system or built-in one, is the
     *                      member's own set, or holds another kind of members; conflict when the
     *                      reference would create a cycle
     */
    private String normalizeRef(String tenantId, String refSetId, MetaRepository.MetaSetRow ownSet) {
        if (refSetId == null || refSetId.isBlank()) {
            return null;
        }
        String ref = refSetId.trim();
        if (ref.equals(ownSet.id())) {
            throw ApiException.invalid("A meta item cannot reference its own set");
        }
        MetaRepository.MetaSetRow target = meta.set(tenantId, ref)
                .orElseThrow(() -> ApiException.invalid("Referenced meta set does not exist"));
        if (isSystemSet(target)) {
            throw ApiException.invalid("A system meta set cannot be referenced by another set");
        }
        if (isBuiltInSet(target)) {
            throw ApiException.invalid("A built-in meta set cannot be referenced by another set");
        }
        requireSameType(ownSet, target);
        requireAcyclicReference(tenantId, ownSet.id(), ref);
        return ref;
    }

    /**
     * A reference only makes sense inside one kind of dictionary: a value member points at a value set,
     * a rule member at a rule set. Anything else would offer values of the wrong shape.
     *
     * @throws ApiException invalid when the two sets hold different kinds of members
     */
    private static void requireSameType(MetaRepository.MetaSetRow ownSet, MetaRepository.MetaSetRow target) {
        if (!ownSet.setType().equals(target.setType())) {
            throw ApiException.invalid("A meta set can only reference a set of the same kind: '"
                    + ownSet.name() + "' holds " + ownSet.setType() + " members while '" + target.name()
                    + "' holds " + target.setType());
        }
    }

    /**
     * Refuses a reference that would close a loop: a dictionary may point at another one, but the
     * referenced chain must never come back to the starting set.
     *
     * @throws ApiException conflict when the target already reaches the referencing set
     */
    private void requireAcyclicReference(String tenantId, String fromSetId, String toSetId) {
        Map<String, List<String>> edges = new LinkedHashMap<>();
        for (MetaRepository.MetaItemRow item : meta.allItems(tenantId)) {
            if (item.refSetId() != null && !item.refSetId().isBlank()) {
                edges.computeIfAbsent(item.setId(), key -> new ArrayList<>()).add(item.refSetId());
            }
        }
        List<String> pending = new ArrayList<>(edges.getOrDefault(toSetId, List.of()));
        Set<String> visited = new LinkedHashSet<>();
        while (!pending.isEmpty()) {
            String next = pending.remove(pending.size() - 1);
            if (!visited.add(next)) {
                continue;
            }
            if (next.equals(fromSetId)) {
                throw new ApiException(ErrorCode.CONFLICT,
                        "Circular reference: the target set already points back to this one",
                        Map.of("setId", fromSetId, "refSetId", toSetId));
            }
            pending.addAll(edges.getOrDefault(next, List.of()));
        }
    }

    /** Tells whether the set is one of the dictionaries the application maintains itself. */
    private static boolean isSystemSet(MetaRepository.MetaSetRow set) {
        return MetaSetType.SYSTEM.name().equals(set.setType());
    }

    /** True for a set that always exists and cannot be deleted, system or built-in. */
    private static boolean isBuiltInSet(MetaRepository.MetaSetRow set) {
        return set.builtIn() || RequiredMeta.isFixedSet(set.id());
    }

    /**
     * Kind shown as the set type. A system set is marked {@link MetaSetType#SYSTEM} internally but
     * still holds plain values, so the screens keep reporting {@code VALUE} for it; the value format
     * dictionary is reported as {@link MetaSetType#FORMAT}, because its items carry a spec instead of
     * a value.
     */
    private static String displayKind(MetaRepository.MetaSetRow set) {
        if (RequiredMeta.VALUE_FORMAT_SET_ID.equals(set.id())) {
            return MetaSetType.FORMAT.name();
        }
        return isSystemSet(set) ? MetaSetType.VALUE.name() : set.setType();
    }

    /**
     * Refuses every change of a system set: the value types and field roles belong to the
     * application, so their names, values and ordering are not user data.
     *
     * @throws ApiException invalid when the set is a system set
     */
    private void requireEditableSet(MetaRepository.MetaSetRow set) {
        if (isSystemSet(set)) {
            throw new ApiException(ErrorCode.CONFLICT, "System meta set '" + set.name() + "' is read-only");
        }
    }

    private ItemView toView(MetaRepository.MetaItemRow row, boolean readOnlySet) {
        return new ItemView(row.id(), row.label(), row.nickName(), row.refSetId(), row.sortOrder(),
                row.enabled(), row.remark(), row.content(), row.ruleType(), normalizedSeverity(row.severity()),
                readOnlySet || RequiredMeta.isProtected(row.setId(), row.id()));
    }

    /**
     * Validates the severity of a rule; any other set stores the default.
     *
     * <p>Only a rule of a {@link MetaSetType#VALIDATION} set can reject a value, so the level is
     * meaningless elsewhere and is normalised away.
     */
    private String requireSeverity(MetaRepository.MetaSetRow set, String severity) {
        if (!MetaSetType.VALIDATION.name().equals(set.setType())
                || severity == null || severity.isBlank()) {
            return ValidationSeverity.WARN.name();
        }
        String level = severity.trim().toUpperCase(Locale.ROOT);
        if (!ValidationSeverity.WARN.name().equals(level) && !ValidationSeverity.ERROR.name().equals(level)) {
            throw ApiException.invalid("Severity must be WARN or ERROR");
        }
        return level;
    }

    private static String normalizedSeverity(String severity) {
        return ValidationSeverity.of(severity).name();
    }

    /**
     * Parses the requested set type, rejecting unknown codes with a 400.
     *
     * <p>{@link MetaSetType#SYSTEM} and {@link MetaSetType#FORMAT} are not user selectable: the value
     * formats come with the code and their dictionary is a system set created by the seed.
     */
    public static MetaSetType requireSetType(String value) {
        MetaSetType type;
        try {
            type = MetaSetType.of(value);
        } catch (IllegalArgumentException e) {
            throw ApiException.invalid("Set type must be VALUE, FORMULA, TAG or VALIDATION");
        }
        if (type.isSystem() || type == MetaSetType.FORMAT) {
            throw ApiException.invalid("Set type must be VALUE, FORMULA, TAG or VALIDATION");
        }
        return type;
    }

    /**
     * Distinct tag values of every tag set, ignoring the set they belong to.
     *
     * <p>Batch editing offers these as suggestions; free tags stay allowed. A tag set is a
     * {@link MetaSetType#TAG} set or the seeded tag dictionary, which predates that kind. Only enabled
     * items are returned and the tag text is the item content when present, otherwise its label.
     */
    public List<String> tagOptions(String tenantId) {
        Map<String, String> byKey = new LinkedHashMap<>();
        for (MetaRepository.MetaSetRow set : meta.sets(tenantId)) {
            if (!isTagSet(set)) {
                continue;
            }
            for (MetaRepository.MetaItemRow item : meta.items(tenantId, set.id())) {
                if (!item.enabled()) {
                    continue;
                }
                String tag = tagText(item);
                if (!tag.isEmpty()) {
                    byKey.putIfAbsent(tag.toLowerCase(Locale.ROOT), tag);
                }
            }
        }
        return List.copyOf(byKey.values());
    }

    /** True when the set holds tags: a {@code TAG} set, or the seeded tag dictionary. */
    private static boolean isTagSet(MetaRepository.MetaSetRow set) {
        return RequiredMeta.FIELD_TAG_SET_ID.equals(set.id())
                || MetaSetType.TAG.name().equals(set.setType());
    }

    /** Tag text of one item: its content, falling back to the label. */
    private static String tagText(MetaRepository.MetaItemRow item) {
        for (String candidate : new String[] {item.content(), item.label()}) {
            if (candidate != null && !candidate.isBlank()) {
                return candidate.trim();
            }
        }
        return "";
    }

    /**
     * Normalizes the content of an item.
     *
     * <p>Only formulas and rule expressions keep a content: the name of a value or tag item is the
     * value itself, so any content sent for those sets is dropped.
     */
    private static String requireContent(MetaRepository.MetaSetRow set, String content) {
        // a group of the meta sets carries the prefix its sets are stored with
        if (RequiredMeta.META_SET_GROUP_SET_ID.equals(set.id())) {
            return MetaSetNames.normalizePrefix(content);
        }
        String text = content == null ? "" : content.trim();
        String type = set.setType();
        if (text.isEmpty()) {
            return null;
        }
        if (MetaSetType.FORMULA.name().equals(type)) {
            if (!text.startsWith("=")) {
                throw ApiException.invalid("A formula of set '" + set.name() + "' must start with '='");
            }
            if (text.length() > CONTENT_LENGTH) {
                throw ApiException.invalid("The formula exceeds " + CONTENT_LENGTH + " characters");
            }
            return text;
        }
        if (MetaSetType.FORMAT.name().equals(type)) {
            if (text.length() > CONTENT_LENGTH) {
                throw ApiException.invalid("The format exceeds " + CONTENT_LENGTH + " characters");
            }
            var valueType = ac.domain.product.FieldFormats.typeOf(text)
                    .orElseThrow(() -> ApiException.invalid("A format of set '" + set.name()
                            + "' must look like 'TYPE|pattern', for example DATE|yyyy.MM.dd"));
            ac.domain.product.FieldFormats.problemOf(valueType, text)
                    .ifPresent(problem -> {
                        throw ApiException.invalid(problem);
                    });
            return text;
        }
        if (!MetaSetType.VALIDATION.name().equals(type)) {
            return null;
        }
        return text.length() > CONTENT_LENGTH ? text.substring(0, CONTENT_LENGTH) : text;
    }

    /**
     * Validates the pattern of a rule item and normalizes its type.
     *
     * @return {@code null} outside validation sets, otherwise {@code REGEX} or {@code WILDCARD}
     */
    private static String requireRuleType(MetaRepository.MetaSetRow set, String content, String ruleType) {
        if (!MetaSetType.VALIDATION.name().equals(set.setType())) {
            return null;
        }
        String normalized = ValidationRuleType.of(ruleType).name();
        try {
            ValidationRule.compile("rule", null, normalized, content);
        } catch (RuleSyntaxException e) {
            throw ApiException.invalid(e.getMessage());
        }
        return normalized;
    }

    /**
     * Validates a set name: an ordinary set starts with a letter, a built-in set with {@code _}, then
     * letters, digits, {@code _} or {@code $}, at most {@value MetaSetNames#MAX_LENGTH} characters. The
     * name doubles as the identifier shown in rule expressions ({@code SET:<name>}), so it cannot hold
     * spaces or other punctuation.
     *
     * @param name  candidate name
     * @param setId id of the set being renamed, null when it is being created
     */
    private String requireSetName(String name, String setId) {
        String text = requireText(name, "Set name");
        if (!MetaSetNames.isValidFor(text, setId)) {
            throw ApiException.invalid(RequiredMeta.isOwnedSet(setId)
                    ? MetaSetNames.builtInMessage(text) : MetaSetNames.message(text));
        }
        return text;
    }

    /** Validates the name of a new set, which always starts with a letter. */
    private String requireSetName(String name) {
        String text = requireText(name, "Set name");
        if (!MetaSetNames.isValid(text)) {
            throw ApiException.invalid(MetaSetNames.message(text));
        }
        return text;
    }

    /** Rejects a second set with the same name inside the tenant. */
    private void requireFreeSetName(String tenantId, String name, String currentId) {
        meta.setByName(tenantId, name).ifPresent(existing -> {
            if (!existing.id().equals(currentId)) {
                throw new ApiException(ErrorCode.CONFLICT, "Meta set '" + name + "' already exists");
            }
        });
    }

    /** Rejects a second item with the same label inside the set. */
    private void requireFreeItemLabel(String tenantId, String setId, String label, String currentId) {
        meta.itemByLabel(tenantId, setId, label).ifPresent(existing -> {
            if (!existing.id().equals(currentId)) {
                throw new ApiException(ErrorCode.CONFLICT,
                        "Item '" + label + "' already exists in this set");
            }
        });
    }

    /** Trims an optional nickname, rejecting one that is too long. */
    public static String normalizeNickName(String value) {
        if (value == null) {
            return null;
        }
        String text = value.trim();
        if (text.isEmpty()) {
            return null;
        }
        if (text.length() > NICK_NAME_LENGTH) {
            throw ApiException.invalid("Nickname is limited to " + NICK_NAME_LENGTH + " characters");
        }
        return text;
    }

    /**
     * Compiles every enabled rule of the tenant, keyed by rule id.
     *
     * <p>A rule that no longer compiles is skipped: the field that references it then reports the
     * value as failing instead of breaking the page.
     */
    public Map<String, ValidationRule> rules(String tenantId) {
        Map<String, ValidationRule> rules = new LinkedHashMap<>();
        for (MetaRepository.MetaSetRow set : meta.sets(tenantId)) {
            if (!MetaSetType.VALIDATION.name().equals(set.setType())) {
                continue;
            }
            for (MetaRepository.MetaItemRow item : meta.items(tenantId, set.id())) {
                if (!item.enabled()) {
                    continue;
                }
                try {
                    rules.put(item.id(), ValidationRule.compile(item.id(), item.label(),
                            item.ruleType(), item.content(), ValidationSeverity.of(item.severity())));
                } catch (RuleSyntaxException e) {
                    // ignore a broken definition, the field level check reports the value
                }
            }
        }
        return rules;
    }

    /**
     * Checks one field expression against the stored rules.
     *
     * @param expression rule ids combined with {@code AND}, {@code OR}, {@code NOT} and parentheses
     * @param text       value to check
     * @return {@code valid} for the expression syntax, {@code matched} for the value
     */
    public RuleTest testExpression(String tenantId, String expression, String text) {
        RuleExpression parsed;
        try {
            parsed = RuleExpression.parse(expression);
        } catch (RuleSyntaxException e) {
            return new RuleTest(false, false, e.getMessage(), List.of());
        }
        Map<String, ValidationRule> rules = rules(tenantId);
        List<String> unknown = parsed.codes().stream().filter(id -> !rules.containsKey(id)).toList();
        if (!unknown.isEmpty()) {
            return new RuleTest(false, false, "Unknown rule(s): " + String.join(", ", unknown),
                    unknown);
        }
        ValidationOutcome outcome = ValidationOutcome.evaluate(parsed, text, rules);
        return new RuleTest(true, outcome.passed(), null, outcome.failedRules());
    }

    /**
     * Result of testing one expression.
     *
     * @param valid    true when the expression parses and every referenced rule exists
     * @param matched  true when the tested value satisfies the expression
     * @param message  error text when {@code valid} is false
     * @param problems failing (or unknown) rule ids
     */
    public record RuleTest(boolean valid, boolean matched, String message, List<String> problems) {        public RuleTest {
            problems = problems == null ? List.of() : List.copyOf(problems);
        }
    }

    /**
     * Compiles one pattern rule and matches it against a sample text, used by the rule editor so the
     * user sees whether the pattern is valid and what it accepts before saving.
     *
     * @param ruleType   {@code REGEX} or {@code WILDCARD}
     * @param expression the pattern text
     * @param text       sample value, {@code null} is treated as an empty value
     */
    public PatternTest testPattern(String ruleType, String expression, String text) {
        ValidationRule rule;
        try {
            rule = ValidationRule.compile("_TEST", null, ruleType, expression);
        } catch (RuleSyntaxException e) {
            return new PatternTest(false, false, e.getMessage());
        }
        if (text == null || text.isBlank()) {
            return new PatternTest(true, false, "blank values are skipped by validation");
        }
        if (text.length() > MAX_SAMPLE_TEXT_LENGTH) {
            // the editor is a sandbox: a huge sample must not turn into minutes of matcher time
            return new PatternTest(true, false, "Sample text is limited to " + MAX_SAMPLE_TEXT_LENGTH
                    + " characters; the value shown here would be " + text.length());
        }
        return new PatternTest(true, rule.matches(text), null);
    }

    /**
     * Result of testing one pattern.
     *
     * @param valid   true when the pattern compiles
     * @param matched true when the sample text matches the whole pattern
     * @param message hint or error text
     */
    public record PatternTest(boolean valid, boolean matched, String message) {
    }

    /** Suggestions for the field editor: every enabled rule of the tenant. */
    public List<ItemView> ruleOptions(String tenantId) {
        List<ItemView> options = new ArrayList<>();
        for (MetaRepository.MetaSetRow set : meta.sets(tenantId)) {
            if (!MetaSetType.VALIDATION.name().equals(set.setType())) {
                continue;
            }
            for (MetaRepository.MetaItemRow item : meta.items(tenantId, set.id())) {
                if (item.enabled()) {
                    options.add(toView(item, false));
                }
            }
        }
        return options;
    }

    public static String requireText(String value, String what) {
        if (value == null || value.isBlank()) {
            throw ApiException.invalid(what + " is required");
        }
        return value.trim();
    }

    /** Timestamp used by the definition service as well. */
    public LocalDateTime now() {
        return time.nowUtc();
    }
}
