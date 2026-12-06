package ac.web.api;

import ac.core.service.meta.MetaSearchService;
import ac.core.service.meta.MetaService;
import ac.web.config.TenantProvider;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Field meta information endpoints: the enumerations backing the field definition dimensions.
 *
 * <p>Sets other than the built-in ones can be added freely; a set may reference another set so a
 * value type can point at an enumeration such as {@code CONV_METHOD}.
 */
@RestController
@RequestMapping("/api/meta")
public class MetaController {

    private final MetaService meta;
    private final MetaSearchService metaSearch;
    private final TenantProvider tenantProvider;

    public MetaController(MetaService meta, MetaSearchService metaSearch, TenantProvider tenantProvider) {
        this.meta = meta;
        this.metaSearch = metaSearch;
        this.tenantProvider = tenantProvider;
    }

    /** All sets with their items, ordered by the set sort order. */
    @GetMapping("/sets")
    public List<SetWithItems> sets() {
        String tenantId = tenantProvider.tenantId();
        return meta.sets(tenantId).stream()
                .map(set -> new SetWithItems(set, meta.items(tenantId, set.id())))
                .toList();
    }

    /** Value type, role and tag options used by the field editor selects. */
    @GetMapping("/options")
    public MetaService.FieldOptions options() {
        return meta.options(tenantProvider.tenantId());
    }

    /** Value formats offered for each normalized value type, grouped by value type id. */
    @GetMapping("/field-formats")
    public List<MetaService.FormatGroup> fieldFormats() {
        return meta.valueFormats(tenantProvider.tenantId());
    }

    /**
     * Predefined tags gathered from every {@code TAG} set, used as batch tag suggestions.
     *
     * <p>Set names are irrelevant here: the batch editor offers the values of all tag sets at once and
     * still accepts free tags.
     */
    @GetMapping("/tags")
    public List<String> tags() {
        return meta.tagOptions(tenantProvider.tenantId());
    }

    /** Items of one set, used by the bulk update dialog when a set is picked. */
    @GetMapping("/sets/{setId}/items")
    public List<MetaService.ItemView> items(@PathVariable String setId) {
        return meta.items(tenantProvider.tenantId(), setId);
    }

    @PostMapping("/sets")
    public MetaService.SetView createSet(@RequestBody SetRequest request) {
        return meta.createSet(tenantProvider.tenantId(), request.name(), request.nickName(),
                request.description(), request.sortOrder(), request.type(), request.asValueType(),
                request.groupId());
    }

    @PatchMapping("/sets/{setId}")
    public List<MetaService.SetView> updateSet(@PathVariable String setId, @RequestBody SetRequest request) {
        meta.updateSet(tenantProvider.tenantId(), setId, request.name(), request.nickName(),
                request.description(), request.sortOrder(), request.type(), request.asValueType(),
                request.groupId());
        return meta.sets(tenantProvider.tenantId());
    }

    /** Groups of the meta sets: the values of the built-in {@code _META_SET_GROUP} dictionary. */
    @GetMapping("/set-groups")
    public List<MetaService.SetGroupView> setGroups() {
        return meta.setGroups(tenantProvider.tenantId());
    }

    /**
     * Searches the dictionaries by set name, member name or member remark.
     *
     * @param q search expression, may carry the {@code name:}, {@code member:} and {@code remark:} scopes
     */
    @GetMapping("/search")
    public MetaSearchService.Result search(@RequestParam("q") String query) {
        return metaSearch.search(tenantProvider.tenantId(), query);
    }

    @DeleteMapping("/sets/{setId}")
    public Map<String, Object> deleteSet(@PathVariable String setId) {
        meta.deleteSet(tenantProvider.tenantId(), setId);
        return Map.of("deleted", true);
    }

    @PostMapping("/sets/{setId}/items")
    public MetaService.ItemView createItem(@PathVariable String setId, @RequestBody ItemRequest request) {
        return meta.createItem(tenantProvider.tenantId(), setId, request.label(), request.nickName(),
                request.refSetId(), request.sortOrder(), request.remark(), request.content(),
                request.ruleType(), request.severity());
    }

    /**
     * Adds one member per pasted line, skipping the names the set already holds.
     *
     * <p>Value and tag sets only: their member name is the value, so a name is all a line needs. The
     * response lists what was created and what was skipped, which the page shows as one summary.
     *
     * @param setId   set receiving the members
     * @param request pasted text, one member per line
     * @return created and skipped member labels
     */
    @PostMapping("/sets/{setId}/items/batch")
    public MetaService.BulkCreateResult createItems(@PathVariable String setId,
            @RequestBody BulkItemRequest request) {
        return meta.createItems(tenantProvider.tenantId(), setId, request.text());
    }

    @PatchMapping("/sets/{setId}/items/{itemId}")
    public MetaService.ItemView updateItem(@PathVariable String setId, @PathVariable String itemId,
            @RequestBody ItemRequest request) {
        meta.updateItem(tenantProvider.tenantId(), setId, itemId, request.label(), request.nickName(),
                request.refSetId(), request.sortOrder(), request.enabled(), request.remark(),
                request.content(), request.ruleType(), request.severity());
        return meta.items(tenantProvider.tenantId(), setId).stream()
                .filter(item -> item.id().equals(itemId))
                .findFirst()
                .orElseThrow();
    }

    /**
     * Rewrites the order of the items of a set, used by the drag &amp; drop list.
     *
     * @param setId  set to reorder
     * @param request every stored item id in the new order
     * @return the items in their new order
     */
    @PostMapping("/sets/{setId}/items/reorder")
    public List<MetaService.ItemView> reorderItems(@PathVariable String setId,
            @RequestBody ItemOrderRequest request) {
        return meta.reorderItems(tenantProvider.tenantId(), setId, request.itemIds());
    }

    /**
     * Every enabled validation rule of the tenant, used by the field editors as suggestions.
     *
     * <p>A field expression references the rule ids, so the editor inserts them by clicking the rule.
     */
    @GetMapping("/rules")
    public List<MetaService.ItemView> rules() {
        return meta.ruleOptions(tenantProvider.tenantId());
    }

    /**
     * Compiles and tests one rule expression against a sample value.
     *
     * @param request expression and sample text
     */
    @PostMapping("/rules/test")
    public MetaService.RuleTest testExpression(@RequestBody RuleTestRequest request) {
        return meta.testExpression(tenantProvider.tenantId(), request.expression(), request.text());
    }

    /**
     * Compiles one pattern rule and matches it against a sample value, used by the rule editor.
     *
     * @param request rule type, pattern and sample text
     */
    @PostMapping("/rules/match")
    public MetaService.PatternTest testPattern(@RequestBody PatternMatchRequest request) {
        return meta.testPattern(request.ruleType(), request.expression(), request.text());
    }

    @DeleteMapping("/sets/{setId}/items/{itemId}")
    public Map<String, Object> deleteItem(@PathVariable String setId, @PathVariable String itemId) {
        meta.deleteItem(tenantProvider.tenantId(), setId, itemId);
        return Map.of("deleted", true);
    }

    /**
     * A meta set together with its items.
     *
     * @param set   set header
     * @param items items of the set
     */
    public record SetWithItems(MetaService.SetView set, List<MetaService.ItemView> items) {

        public SetWithItems {
            items = List.copyOf(items);
        }
    }

    /**
     * Meta set payload.
     *
     * @param name        display name, unique inside its group
     * @param description free form note
     * @param sortOrder   display order; {@code null} appends the set at the end
     * @param type        {@code VALUE}, {@code FORMULA} or {@code TAG}; {@code null} keeps the stored
     *                    type and new sets default to {@code VALUE}
     * @param asValueType true offers the set as a selectable field value type, which adds a member
     *                    referencing it to the built-in value type set; {@code null} keeps the stored
     *                    link state
     * @param groupId     group of the dictionary the set belongs to, {@code null} keeps the stored
     *                    group and a blank value clears it; the group prefix is prepended to the
     *                    stored name
     */
    public record SetRequest(String name, String nickName, String description, Integer sortOrder,
            String type, Boolean asValueType, String groupId) {
    }

    /**
     * Meta item payload.
     *
     * @param label       display label
     * @param refSetId    set referenced by this item, used by value types
     * @param sortOrder   display order; {@code null} appends the item at the end
     * @param enabled     whether the item can be selected; {@code null} keeps the stored value and new
     *                    items are enabled by default
     * @param remark      free form note
     * @param content     value text of a VALUE or TAG set, the formula of a FORMULA set or the pattern
     *                    of a VALIDATION set
     * @param ruleType    {@code REGEX} or {@code WILDCARD} for the pattern of a VALIDATION set
     * @param severity    {@code WARN} or {@code ERROR} for a rule that rejects a value; {@code null}
     *                    keeps the stored level and new rules warn
     */
    public record ItemRequest(String label, String nickName, String refSetId, Integer sortOrder,
            Boolean enabled, String remark, String content, String ruleType, String severity) {
    }

    /**
     * Item reorder payload.
     *
     * @param itemIds every stored item id of the set, in the new order
     */
    public record ItemOrderRequest(List<String> itemIds) {
        public ItemOrderRequest {
            itemIds = itemIds == null ? List.of() : List.copyOf(itemIds);
        }
    }

    /**
     * Batch add payload.
     *
     * @param text pasted text, one member per line; blank lines and repeats are dropped
     */
    public record BulkItemRequest(String text) {
    }

    /**
     * Rule test payload.
     *
     * @param expression rule ids combined with AND / OR / NOT and parentheses
     * @param text       sample value
     */
    public record RuleTestRequest(String expression, String text) {
    }

    /**
     * Request of the pattern test endpoint.
     *
     * @param ruleType   {@code REGEX} or {@code WILDCARD}
     * @param expression the pattern text
     * @param text       sample value
     */
    public record PatternMatchRequest(String ruleType, String expression, String text) {
    }
}
