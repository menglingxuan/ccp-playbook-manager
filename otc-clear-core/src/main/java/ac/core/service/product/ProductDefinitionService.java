package ac.core.service.product;

import ac.core.common.ApiException;
import ac.core.common.ErrorCode;
import ac.core.common.Ids;
import ac.core.common.TimeProvider;
import ac.core.persistence.BaseProductRepository;
import ac.core.persistence.BaseProductRepository.BaseFieldRow;
import ac.core.persistence.BaseProductRepository.BaseProductRow;
import ac.core.persistence.ImportBatchRepository;
import ac.core.persistence.MetaRepository;
import ac.core.persistence.ProductRepository;
import ac.core.persistence.ProductRepository.ProductFieldRow;
import ac.core.persistence.ProductRepository.ProductRow;
import ac.core.persistence.TagCodec;
import ac.core.persistence.TestCaseRepository;
import ac.core.service.audit.AuditModule;
import ac.core.service.audit.AuditService;
import ac.core.service.cases.CaseKeyValueService;
import ac.core.service.meta.MetaService;
import ac.core.service.product.ProductViews.BaseFieldView;
import ac.core.service.product.ProductViews.BaseProductDetail;
import ac.core.service.product.ProductViews.BaseProductSummary;
import ac.core.service.product.ProductViews.ProductGroupView;
import ac.core.service.product.ProductViews.ProductDetail;
import ac.core.service.product.ProductViews.ProductFieldView;
import ac.core.service.product.ProductViews.ProductSummary;
import ac.core.service.meta.RequiredMeta;
import ac.domain.product.BaseProductCode;
import ac.domain.product.ColumnNames;
import ac.domain.product.FieldFormats;
import ac.domain.product.FieldType;
import ac.domain.product.ProductSchema;
import ac.domain.table.CsvTableReader;
import ac.domain.table.RawTable;
import ac.domain.table.TableLimits;
import ac.domain.table.TableReadException;
import ac.domain.validation.RuleExpression;
import ac.domain.validation.RuleSyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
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
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Product definition management: product group to base product to concrete product.
 *
 * <p>A base product owns the complete field list; a product inherits it and may only drop fields,
 * extend the required flag, reorder fields and adjust tags or remarks.
 *
 * <p>The base field decides whether a copy may stay optional: a copy can always be required, but a
 * base field marked optional is the only case where a copy may be optional as well. Making a base
 * field required therefore needs every existing copy to be required already, while relaxing a base
 * field leaves the copies untouched.
 */
@Slf4j
@Service
public class ProductDefinitionService {

    private static final Pattern PRODUCT_CODE = Pattern.compile("[A-Z0-9][A-Z0-9_.-]{0,63}");

    /**
     * Shape of a field key: a letter, then letters, digits or underscore.
     *
     * <p>Any letter is accepted, not just ASCII, so a column named {@code 金额} keeps a key its readers
     * recognise; the key only has to be unique inside the product and usable in JSON and URLs.
     */
    private static final Pattern FIELD_KEY = Pattern.compile("[\\p{L}][\\p{L}\\p{N}_]{0,63}");

    /** Base product that owns the field definitions its products inherit. */
    public static final String FIELD_MODE_INHERIT = "INHERIT";
    /** Base product that only gathers products defining their own fields. */
    public static final String FIELD_MODE_STANDALONE = "STANDALONE";

    /** Text value type and business role, the defaults of the quick field import. */
    private static final int VALIDATION_EXPR_LENGTH = 512;

    /**
     * One field of the quick field import.
     *
     * @param header      column name, which also becomes the display name
     * @param required    whether the field starts out required
     * @param valueTypeId value type chosen in the dialog, {@code null} or blank means text
     * @param format      value format spec ({@code TYPE|pattern}), {@code null} or blank means the
     *                    automatic recognition of every supported spelling
     * @param blankColumn true when the column carries no header name and the dialog numbered it
     *                    {@code $colN}: the field keeps the mark until it is renamed and holds the
     *                    definition in strict matching mode
     */
    public record QuickField(String header, boolean required, String valueTypeId, String format,
            boolean blankColumn) {

        /** A field with a name of its own, the shape of every manual field import. */
        public QuickField(String header, boolean required, String valueTypeId, String format) {
            this(header, required, valueTypeId, format, false);
        }
    }

    private final BaseProductRepository baseRepository;
    private final ProductRepository productRepository;
    private final ImportBatchRepository batchRepository;
    private final TestCaseRepository caseRepository;
    private final MetaRepository metaRepository;
    private final MetaService metaService;
    private final MetaLookup metaLookup;
    private final ProductSchemaMapper schemaMapper;
    private final ProductCatalog catalog;
    private final CaseKeyValueService keyValues;
    private final TimeProvider time;
    private final AuditService audit;
    private final ac.core.config.AppProperties properties;

    public ProductDefinitionService(BaseProductRepository baseRepository, ProductRepository productRepository,
            ImportBatchRepository batchRepository, TestCaseRepository caseRepository,
            MetaRepository metaRepository, MetaService metaService, MetaLookup metaLookup,
            ProductSchemaMapper schemaMapper, ProductCatalog catalog, CaseKeyValueService keyValues,
            TimeProvider time, AuditService audit,
            ac.core.config.AppProperties properties) {
        this.baseRepository = baseRepository;
        this.productRepository = productRepository;
        this.batchRepository = batchRepository;
        this.caseRepository = caseRepository;
        this.metaRepository = metaRepository;
        this.metaService = metaService;
        this.metaLookup = metaLookup;
        this.schemaMapper = schemaMapper;
        this.catalog = catalog;
        this.keyValues = keyValues;
        this.time = time;
        this.audit = audit;
        this.properties = properties;
    }

    /**
     * Reads the first row of a delimited file as column headers, in file order.
     *
     * <p>The file is streamed through a temporary file so encoding and quoting are handled by the same
     * reader the import uses; only the first row is materialised.
     *
     * @param content  file content
     * @param fileName original name, used for the logical sheet name and error messages
     * @return trimmed, non blank headers
     */
    public List<String> readCsvHeaders(java.io.InputStream content, String fileName) {
        Path temp = null;
        try {
            temp = Files.createTempFile("quick-fields-", ".csv");
            Files.copy(content, temp, StandardCopyOption.REPLACE_EXISTING);
            TableLimits limits = new TableLimits(properties.getLimits().getMaxColumns(),
                    properties.getLimits().getMaxCellLength());
            RawTable table = CsvTableReader.readPage(temp, 0, 1, null, limits);
            if (table.rowCount() == 0) {
                throw ApiException.invalid("The file has no header row");
            }
            List<String> headers = new ArrayList<>();
            String[] texts = table.row(0).texts();
            for (String text : texts) {
                String header = text == null ? "" : text.trim();
                if (!header.isEmpty()) {
                    headers.add(header);
                }
            }
            if (headers.isEmpty()) {
                throw ApiException.invalid("The first row of '" + fileName + "' has no column names");
            }
            return headers;
        } catch (TableReadException e) {
            throw ApiException.invalid(e.getMessage());
        } catch (java.io.IOException e) {
            log.warn("Cannot read the headers of {}", fileName, e);
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "The file could not be read");
        } finally {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (java.io.IOException e) {
                    log.debug("Cannot remove the temporary header file {}", temp, e);
                }
            }
        }
    }

    // ------------------------------------------------------------------ queries

    /**
     * Product groups with their base products.
     *
     * <p>A group is a value of the built-in dictionary {@code _BASE_PRODUCT_GROUP}, so the screen
     * follows the order and the enabled flag the dictionary keeps. Base products whose group value was
     * removed are collected under a group without an id, named by the screen.
     */
    public List<ProductGroupView> groups(String tenantId) {
        Map<String, List<BaseProductSummary>> byGroup = new LinkedHashMap<>();
        for (BaseProductRow base : baseRepository.listAll(tenantId)) {
            byGroup.computeIfAbsent(base.groupId(), key -> new ArrayList<>())
                    .add(toSummary(tenantId, base));
        }
        List<ProductGroupView> views = new ArrayList<>();
        for (MetaRepository.MetaItemRow group
                : metaRepository.items(tenantId, RequiredMeta.BASE_PRODUCT_GROUP_SET_ID)) {
            if (!group.enabled()) {
                continue;
            }
            List<BaseProductSummary> items = byGroup.remove(group.id());
            views.add(new ProductGroupView(group.id(), group.label(),
                    items == null ? List.of() : items));
        }
        List<BaseProductSummary> ungrouped = new ArrayList<>();
        byGroup.values().forEach(ungrouped::addAll);
        if (!ungrouped.isEmpty()) {
            views.add(new ProductGroupView(null, "", ungrouped));
        }
        return views;
    }

    public BaseProductDetail baseProductDetail(String tenantId, String baseProductId) {
        BaseProductRow base = requireBase(tenantId, baseProductId);
        MetaLookup.Lookup lookup = metaLookup.load(tenantId);
        List<BaseFieldView> fields = baseRepository.listFields(tenantId, baseProductId).stream()
                .map(field -> toBaseFieldView(field, lookup)).toList();
        List<ProductSummary> products = productRepository.listByBaseProduct(tenantId, baseProductId).stream()
                .map(row -> toSummary(tenantId, row)).toList();
        return new BaseProductDetail(toSummary(tenantId, base), fields, products);
    }

    public ProductDetail productDetail(String tenantId, String productId) {
        ProductRow product = requireProduct(tenantId, productId);
        MetaLookup.Lookup lookup = metaLookup.load(tenantId);
        Map<String, BaseFieldRow> baseFields = new LinkedHashMap<>();
        for (BaseFieldRow field : baseRepository.listFields(tenantId, product.baseProductId())) {
            baseFields.put(field.id(), field);
        }
        List<ProductFieldView> fields = productRepository.listFields(tenantId, productId).stream()
                .map(field -> toProductFieldView(field, baseFields.get(field.baseFieldId()), lookup)).toList();
        return new ProductDetail(toSummary(tenantId, product), fields);
    }

    // ------------------------------------------------------------ base products

    /**
     * Creates a base product inside a product group.
     *
     * <p>The user only names it: the internal id is generated, immutable and used by the rows that
     * refer to the base product. The group is a value of the built-in product group dictionary, so the
     * group has to exist there and has to be enabled.
     *
     * @param fieldMode {@code INHERIT} to define the fields the products inherit, {@code STANDALONE}
     *                  to let every product define its own fields; chosen once, it never changes
     */
    @Transactional
    public BaseProductSummary createBaseProduct(String tenantId, String groupId, String name,
            String nickName, String description, String fieldMode) {
        String mode = requireFieldMode(fieldMode);
        MetaRepository.MetaItemRow group = requireGroup(tenantId, groupId);
        String displayName = MetaService.requireText(name, "Base product name");
        if (baseRepository.nameTaken(tenantId, group.id(), displayName, null)) {
            throw new ApiException(ErrorCode.CONFLICT,
                    "Base product '" + displayName + "' already exists in group " + group.label());
        }
        String nick = MetaService.normalizeNickName(nickName);
        if (nick != null && baseRepository.nickNameTaken(tenantId, group.id(), nick, null)) {
            throw new ApiException(ErrorCode.CONFLICT,
                    "Nickname '" + nick + "' is already used in group " + group.label());
        }
        int sortOrder = (int) baseRepository.countByGroup(tenantId, group.id()) + 1;
        LocalDateTime now = time.nowUtc();
        BaseProductRow row = new BaseProductRow(Ids.newId(), tenantId, group.id(), mode, displayName,
                nick, description, "ACTIVE", sortOrder, null, now, now);
        baseRepository.insert(row);
        refreshBaseHash(tenantId, row.id());
        audit.record(tenantId, AuditModule.PRODUCT_DEFINITION, AuditService.ENTITY_BASE_PRODUCT, row.id(), "CREATE",
                Map.of("group", group.label(), "name", displayName, "fieldMode", mode));
        return toSummary(tenantId, requireBase(tenantId, row.id()));
    }

    /**
     * Creates one text/business/required field per file header, appending them in file order.
     * Headers already present on the base product are skipped so the import stays idempotent; a
     * header that appears twice inside the file yields two fields, exactly like the source file.
     *
     * @return field keys that were created
     */
    @Transactional
    public List<String> importBaseFieldsFromHeaders(String tenantId, String baseProductId,
            List<String> headers) {
        return importBaseFields(tenantId, baseProductId, requiredFields(headers));
    }

    /**
     * Creates one text/business field per quick field entry, appending them in file order and using the
     * required flag each entry carries.
     *
     * <p>Headers already present on the base product are skipped so the import stays idempotent; a
     * header that appears twice inside the input yields two fields, exactly like the source file.
     *
     * <p>A column without a header name leaves its mark on the field, and a definition holding such a
     * field must stay in strict matching mode: the products of the base product are switched over
     * together with the import.
     *
     * @return field keys that were created
     */
    @Transactional
    public List<String> importBaseFields(String tenantId, String baseProductId, List<QuickField> fields) {
        Set<String> existing = baseFieldHeaders(tenantId, baseProductId);
        if (fields == null || fields.isEmpty()) {
            throw ApiException.invalid("At least one column header is required");
        }
        MetaLookup.Lookup lookup = metaLookup.load(tenantId);
        int order = baseRepository.maxFieldOrder(baseProductId);
        List<String> created = new ArrayList<>();
        boolean blank = false;
        for (QuickField field : fields) {
            String header = field.header() == null ? "" : field.header().trim();
            if (header.isEmpty() || existing.contains(header.toLowerCase(Locale.ROOT))) {
                continue;
            }
            order++;
            String fieldKey = suggestFieldKey(header,
                    candidate -> baseRepository.fieldKeyExists(baseProductId, candidate));
            String valueTypeId = requireValueType(lookup, field);
            BaseFieldRow row = new BaseFieldRow(Ids.newId(), tenantId, baseProductId, fieldKey, header,
                    header, List.of(), valueTypeId, RequiredMeta.BUSINESS_ID, List.of(),
                    field.required(), true, false, order, null,
                    requireFormat(lookup, valueTypeId, field.format(), ""), "", null,
                    field.blankColumn());
            baseRepository.insertField(row);
            created.add(fieldKey);
            blank = blank || field.blankColumn();
        }
        refreshBaseHash(tenantId, baseProductId);
        if (blank) {
            forceStrictProducts(tenantId, baseProductId);
        }
        audit.record(tenantId, AuditModule.PRODUCT_DEFINITION, AuditService.ENTITY_BASE_PRODUCT, baseProductId, "IMPORT_FIELDS",
                Map.of("headers", fields.size(), "created", created.size()));
        return created;
    }

    /**
     * Switches every product of a base product to strict matching.
     *
     * <p>A base definition that holds a field created from a column without a header name can only be
     * imported position by position, so its products are turned strict as soon as such a field
     * appears — including the products created later, see {@link #createProduct}.
     */
    private void forceStrictProducts(String tenantId, String baseProductId) {
        LocalDateTime now = time.nowUtc();
        if (productRepository.setStrictMatchByBaseProduct(tenantId, baseProductId, now) > 0) {
            for (ProductRow product : productRepository.listByBaseProduct(tenantId, baseProductId)) {
                refreshProductHash(tenantId, product.id());
            }
        }
    }

    /** Wraps plain headers into all required text quick fields, the behaviour of the header import. */
    private static List<QuickField> requiredFields(List<String> headers) {
        if (headers == null) {
            return List.of();
        }
        List<QuickField> fields = new ArrayList<>(headers.size());
        for (String header : headers) {
            fields.add(new QuickField(header, true, null, null));
        }
        return fields;
    }

    /** Value type chosen for a quick field, text when the dialog kept the default. */
    private static String requireValueType(MetaLookup.Lookup lookup, QuickField field) {
        String valueTypeId = field.valueTypeId() == null ? "" : field.valueTypeId().trim();
        if (valueTypeId.isEmpty()) {
            return RequiredMeta.TEXT_ID;
        }
        if (!lookup.hasValueType(valueTypeId)) {
            throw ApiException.invalid("Unknown value type '" + valueTypeId + "' for column '"
                    + field.header() + "'");
        }
        return valueTypeId;
    }

    /** Header texts of the given rows, trimmed and lower cased, for duplicate detection. */
    private static Set<String> normalizedHeaders(List<BaseFieldRow> rows) {
        Set<String> headers = new LinkedHashSet<>();
        for (BaseFieldRow row : rows) {
            headers.add(row.header().trim().toLowerCase(Locale.ROOT));
        }
        return headers;
    }

    private static Set<String> normalizedHeadersProduct(List<ProductFieldRow> rows) {
        Set<String> headers = new LinkedHashSet<>();
        for (ProductFieldRow row : rows) {
            headers.add(row.header().trim().toLowerCase(Locale.ROOT));
        }
        return headers;
    }

    /**
     * Field headers already defined on a base product, trimmed and lower cased.
     *
     * <p>Also checks that the base product exists and still defines the fields its products inherit.
     */
    public Set<String> baseFieldHeaders(String tenantId, String baseProductId) {
        requireInheriting(requireBase(tenantId, baseProductId), "adding fields to the base product");
        return normalizedHeaders(baseRepository.listFields(tenantId, baseProductId));
    }

    /** Field headers already defined on a product, trimmed and lower cased. */
    public Set<String> productFieldHeaders(String tenantId, String productId) {
        requireStandalone(requireBase(tenantId, requireProduct(tenantId, productId).baseProductId()),
                "defining fields on a product");
        return normalizedHeadersProduct(productRepository.listFields(tenantId, productId));
    }

    @Transactional
    public void updateBaseProduct(String tenantId, String baseProductId, String name, String nickName,
            String description, Integer sortOrder) {
        BaseProductRow base = requireBase(tenantId, baseProductId);
        String displayName = MetaService.requireText(name, "Base product name");
        if (baseRepository.nameTaken(tenantId, base.groupId(), displayName, baseProductId)) {
            throw new ApiException(ErrorCode.CONFLICT,
                    "Base product '" + displayName + "' already exists in this product group");
        }
        String nick = MetaService.normalizeNickName(nickName);
        if (nick != null && baseRepository.nickNameTaken(tenantId, base.groupId(), nick,
                baseProductId)) {
            throw new ApiException(ErrorCode.CONFLICT,
                    "Nickname '" + nick + "' is already used in this product group");
        }
        int order = sortOrder == null ? base.sortOrder() : sortOrder;
        baseRepository.update(baseProductId, displayName, nick, description, order, time.nowUtc());
        audit.record(tenantId, AuditModule.PRODUCT_DEFINITION, AuditService.ENTITY_BASE_PRODUCT, baseProductId,
                "UPDATE", Map.of("name", displayName));
    }

    @Transactional
    public void deleteBaseProduct(String tenantId, String baseProductId) {
        requireBase(tenantId, baseProductId);
        long products = productRepository.countByBaseProduct(baseProductId);
        if (products > 0) {
            throw new ApiException(ErrorCode.CONFLICT,
                    "Base product still has " + products + " product(s); delete them first",
                    Map.of("productCount", products));
        }
        baseRepository.delete(baseProductId);
        audit.record(tenantId, AuditModule.PRODUCT_DEFINITION, AuditService.ENTITY_BASE_PRODUCT, baseProductId, "DELETE", Map.of());
    }

    // ---------------------------------------------------------------- base fields

    @Transactional
    public BaseFieldView addBaseField(String tenantId, String baseProductId, FieldRequest request) {
        requireInheriting(requireBase(tenantId, baseProductId), "adding fields to the base product");
        MetaLookup.Lookup lookup = metaLookup.load(tenantId);
        FieldSpec spec = validateField(tenantId, request, lookup, baseProductId, false, null);

        int order = request.sortOrder() == null
                ? baseRepository.maxFieldOrder(baseProductId) + 1 : request.sortOrder();
        requireFreeOrder(tenantId, baseProductId, order, null);
        String normalizedExpr = requireValidationExpr(tenantId, request.validationExpr());
        BaseFieldRow row = new BaseFieldRow(Ids.newId(), tenantId, baseProductId, spec.fieldKey(),
                spec.header(), request.displayName(), spec.aliases(), spec.valueTypeId(), spec.roleId(),
                spec.tags(), request.required(), true, false, order, request.remark(),
                requireFormat(lookup, spec.valueTypeId(), request.format(), ""), "",
                normalizedExpr, false);
        baseRepository.insertField(row);
        refreshBaseHash(tenantId, baseProductId);
        audit.record(tenantId, AuditModule.PRODUCT_DEFINITION, AuditService.ENTITY_BASE_FIELD, row.id(), "CREATE",
                Map.of("baseProductId", baseProductId, "fieldKey", row.fieldKey()));
        return toBaseFieldView(row, lookup);
    }

    @Transactional
    public BaseFieldView updateBaseField(String tenantId, String baseProductId, String fieldId,
            FieldRequest request) {
        requireInheriting(requireBase(tenantId, baseProductId), "editing the fields of the base product");
        BaseFieldRow existing = baseRepository.findField(tenantId, baseProductId, fieldId)
                .orElseThrow(() -> ApiException.notFound("Field " + fieldId + " does not exist"));
        MetaLookup.Lookup lookup = metaLookup.load(tenantId);
        FieldSpec spec = validateField(tenantId, request, lookup, baseProductId, false, existing);
        int order = request.sortOrder() == null ? existing.sortOrder() : request.sortOrder();
        requireFreeOrder(tenantId, baseProductId, order, existing.id());

        String normalizedExpr = requireValidationExpr(tenantId, request.validationExpr());
        if (request.required() && !existing.required()) {
            requireDerivedFieldsRequired(tenantId, baseProductId, existing);
        }
        BaseFieldRow updated = new BaseFieldRow(existing.id(), tenantId, baseProductId, spec.fieldKey(),
                spec.header(), request.displayName(), spec.aliases(), spec.valueTypeId(), spec.roleId(),
                spec.tags(), request.required(), existing.businessKey(), existing.keyFlag(), order,
                request.remark(), requireFormat(lookup, spec.valueTypeId(), request.format(),
                        existing.formatHint()), existing.clonePattern(), normalizedExpr,
                keptBlank(existing.header(), existing.blankColumn(), spec.header()));
        baseRepository.updateField(updated, time.nowUtc());
        propagateBaseField(tenantId, updated, existing.validationExpr());
        refreshBaseHash(tenantId, baseProductId);
        audit.record(tenantId, AuditModule.PRODUCT_DEFINITION, AuditService.ENTITY_BASE_FIELD, fieldId, "UPDATE", Map.of("fieldKey", updated.fieldKey()));
        return toBaseFieldView(updated, lookup);
    }

    @Transactional
    public int deleteBaseField(String tenantId, String baseProductId, String fieldId) {
        requireInheriting(requireBase(tenantId, baseProductId), "deleting a field of the base product");
        BaseFieldRow existing = baseRepository.findField(tenantId, baseProductId, fieldId)
                .orElseThrow(() -> ApiException.notFound("Field " + fieldId + " does not exist"));
        baseRepository.deleteField(fieldId);
        int removedCopies = productRepository.deleteFieldsByBaseField(fieldId);
        for (ProductRow product : productRepository.listByBaseProduct(tenantId, baseProductId)) {
            renumberProductFields(tenantId, product.id());
            refreshProductHash(tenantId, product.id());
        }
        refreshBaseHash(tenantId, baseProductId);
        audit.record(tenantId, AuditModule.PRODUCT_DEFINITION, AuditService.ENTITY_BASE_FIELD, fieldId, "DELETE",
                Map.of("fieldKey", existing.fieldKey(), "productCopies", removedCopies));
        return removedCopies;
    }

    @Transactional
    public void reorderBaseFields(String tenantId, String baseProductId, List<String> fieldIds) {
        requireInheriting(requireBase(tenantId, baseProductId), "reordering the fields of the base product");
        List<BaseFieldRow> fields = baseRepository.listFields(tenantId, baseProductId);
        Set<String> known = new LinkedHashSet<>();
        fields.forEach(field -> known.add(field.id()));
        if (!known.containsAll(fieldIds) || fieldIds.size() != known.size()) {
            throw ApiException.invalid("Field list does not match the base product fields");
        }
        LocalDateTime now = time.nowUtc();
        int order = 0;
        for (String id : fieldIds) {
            order++;
            baseRepository.updateFieldOrder(id, order, now);
        }
        refreshBaseHash(tenantId, baseProductId);
    }

    // ----------------------------------------------------------------- products

    @Transactional
    public ProductSummary createProduct(String tenantId, String baseProductId, String name,
            String nickName, String description, List<String> excludedFieldKeys) {
        BaseProductRow base = requireBase(tenantId, baseProductId);
        String displayName = MetaService.requireText(name, "Product name");
        if (productRepository.nameTaken(tenantId, baseProductId, displayName, null)) {
            throw new ApiException(ErrorCode.CONFLICT,
                    "Product '" + displayName + "' already exists on this base product");
        }
        String nick = MetaService.normalizeNickName(nickName);
        if (nick != null && productRepository.nickNameTaken(tenantId, baseProductId, nick, null)) {
            throw new ApiException(ErrorCode.CONFLICT,
                    "Nickname '" + nick + "' is already used on this base product");
        }
        Set<String> excluded = new LinkedHashSet<>(excludedFieldKeys == null ? List.of() : excludedFieldKeys);

        LocalDateTime now = time.nowUtc();
        List<BaseFieldRow> baseFields = baseRepository.listFields(tenantId, baseProductId);
        // a definition that holds a column without a header name can only be matched positionally
        boolean strict = baseFields.stream().anyMatch(BaseFieldRow::blankColumn);
        ProductRow row = new ProductRow(Ids.newId(), tenantId, base.id(),
                displayName, nick, description, "ACTIVE", strict, null, now, now);
        productRepository.insert(row);

        int order = 0;
        for (BaseFieldRow field : baseFields) {
            if (excluded.contains(field.fieldKey())) {
                continue;
            }
            order++;
            productRepository.insertField(copyOf(tenantId, row.id(), field, order), now);
        }
        refreshProductHash(tenantId, row.id());
        audit.record(tenantId, AuditModule.PRODUCT_DEFINITION, AuditService.ENTITY_PRODUCT, row.id(), "CREATE",
                Map.of("baseProductId", baseProductId, "name", displayName));
        return toSummary(tenantId, requireProduct(tenantId, row.id()));
    }

    @Transactional
    public void updateProduct(String tenantId, String productId, String name, String nickName,
            String description, Boolean strictMatch) {
        ProductRow product = requireProduct(tenantId, productId);
        String newName = name == null || name.isBlank() ? product.name() : name.trim();
        String newDescription = description == null ? product.description() : description;
        boolean strict = strictMatch == null ? product.strictMatch() : strictMatch;
        if (!strict && hasBlankColumn(product)) {
            throw new ApiException(ErrorCode.CONFLICT,
                    "Product '" + product.name() + "' holds a field created from a column without a header"
                            + " name, so it has to stay in strict matching mode; rename those fields first",
                    Map.of("productId", productId, "blankColumns", true));
        }
        if (productRepository.nameTaken(tenantId, product.baseProductId(), newName, productId)) {
            throw new ApiException(ErrorCode.CONFLICT,
                    "Product '" + newName + "' already exists on this base product");
        }
        String newNick = nickName == null ? product.nickName() : MetaService.normalizeNickName(nickName);
        if (newNick != null
                && productRepository.nickNameTaken(tenantId, product.baseProductId(), newNick, productId)) {
            throw new ApiException(ErrorCode.CONFLICT,
                    "Nickname '" + newNick + "' is already used on this base product");
        }
        productRepository.update(productId, MetaService.requireText(newName, "Product name"), newNick,
                newDescription, strict, time.nowUtc());
        refreshProductHash(tenantId, productId);
        audit.record(tenantId, AuditModule.PRODUCT_DEFINITION, AuditService.ENTITY_PRODUCT, productId, "UPDATE",
                Map.of("name", newName, "strictMatch", strict));
    }

    /**
     * Defines one field inside a product of a standalone base product.
     *
     * <p>The row is not copied from a base field, so the product owns its complete definition: the key
     * is unique inside the product and the field participates in the schema fingerprint like any other.
     */
    @Transactional
    public ProductFieldView addProductField(String tenantId, String productId, FieldRequest request) {
        ProductRow product = requireProduct(tenantId, productId);
        requireStandalone(requireBase(tenantId, product.baseProductId()), "defining fields on a product");
        MetaLookup.Lookup lookup = metaLookup.load(tenantId);
        FieldSpec spec = validateField(tenantId, request, lookup, productId, true, null);
        int order = request.sortOrder() == null || request.sortOrder() <= 0
                ? maxProductFieldOrder(tenantId, productId) + 1 : request.sortOrder();
        requireFreeProductOrder(tenantId, productId, order, null);
        String normalizedExpr = requireValidationExpr(tenantId, request.validationExpr());
        ProductFieldRow row = new ProductFieldRow(Ids.newId(), tenantId, productId, null, spec.fieldKey(),
                spec.header(), request.displayName(), spec.aliases(), spec.valueTypeId(), spec.roleId(),
                spec.tags(), request.required(), true, false, order, request.remark(),
                requireFormat(lookup, spec.valueTypeId(), request.format(), ""), "", normalizedExpr,
                false);
        productRepository.insertField(row, time.nowUtc());
        renumberProductFields(tenantId, productId);
        refreshProductHash(tenantId, productId);
        audit.record(tenantId, AuditModule.PRODUCT_DEFINITION, AuditService.ENTITY_PRODUCT_FIELD, row.id(),
                "CREATE", Map.of("productId", productId, "fieldKey", row.fieldKey()));
        return toProductFieldView(row, null, lookup);
    }

    /**
     * Creates one text/business/required field per file header inside a product of a standalone base
     * product, appending them in file order. Headers already present on the product are skipped, so the
     * import stays idempotent.
     *
     * @return field keys that were created
     */
    @Transactional
    public List<String> importProductFieldsFromHeaders(String tenantId, String productId,
            List<String> headers) {
        return importProductFields(tenantId, productId, requiredFields(headers));
    }

    /**
     * Creates one text/business field per quick field entry inside a product of a standalone base
     * product, honouring the required flag of each entry.
     *
     * <p>Headers already present on the product are skipped, so the import stays idempotent. A column
     * without a header name marks its field and switches the product to strict matching, which is the
     * only way such a column can be matched again.
     *
     * @return field keys that were created
     */
    @Transactional
    public List<String> importProductFields(String tenantId, String productId, List<QuickField> fields) {
        Set<String> existing = productFieldHeaders(tenantId, productId);
        if (fields == null || fields.isEmpty()) {
            throw ApiException.invalid("At least one column header is required");
        }
        MetaLookup.Lookup lookup = metaLookup.load(tenantId);
        int order = maxProductFieldOrder(tenantId, productId);
        LocalDateTime now = time.nowUtc();
        List<String> created = new ArrayList<>();
        boolean blank = false;
        for (QuickField field : fields) {
            String header = field.header() == null ? "" : field.header().trim();
            if (header.isEmpty() || existing.contains(header.toLowerCase(Locale.ROOT))) {
                continue;
            }
            order++;
            String fieldKey = suggestFieldKey(header,
                    candidate -> productRepository.fieldKeyExists(productId, candidate));
            productRepository.insertField(new ProductFieldRow(Ids.newId(), tenantId, productId, null,
                    fieldKey, header, header, List.of(), requireValueType(lookup, field),
                    RequiredMeta.BUSINESS_ID, List.of(), field.required(), true, false, order, null,
                    requireFormat(lookup, requireValueType(lookup, field), field.format(), ""), "",
                    null, field.blankColumn()), now);
            created.add(fieldKey);
            blank = blank || field.blankColumn();
        }
        if (blank) {
            ProductRow product = requireProduct(tenantId, productId);
            if (!product.strictMatch()) {
                productRepository.update(productId, product.name(), product.nickName(),
                        product.description(), true, now);
            }
        }
        refreshProductHash(tenantId, productId);
        audit.record(tenantId, AuditModule.PRODUCT_DEFINITION, AuditService.ENTITY_PRODUCT, productId,
                "IMPORT_FIELDS", Map.of("headers", fields.size(), "created", created.size()));
        return created;
    }

    @Transactional
    public void deleteProduct(String tenantId, String productId) {
        ProductRow product = requireProduct(tenantId, productId);
        long batches = batchRepository.countByProduct(tenantId, product.id());
        long cases = caseRepository.countByProduct(tenantId, product.id());
        if (batches > 0 || cases > 0) {
            throw new ApiException(ErrorCode.CONFLICT,
                    "Product '" + product.name() + "' is referenced by " + batches + " batch(es) and "
                            + cases + " case(s)",
                    Map.of("batches", batches, "cases", cases));
        }
        productRepository.delete(productId);
        catalog.invalidate(tenantId, product.id());
        audit.record(tenantId, AuditModule.PRODUCT_DEFINITION, AuditService.ENTITY_PRODUCT, productId, "DELETE",
                Map.of("name", product.name()));
    }

    /**
     * Marks one base product field as the key of the definition, clearing the previous marking.
     *
     * <p>The key is a definition attribute only: it names the column that identifies a row inside
     * the product (the clone naming template and the case title read it) and has no relation to any
     * database key. Derived product copies follow the base flag, and the stored key value of the
     * cases of every product of this base is recomputed.
     *
     * @param fieldId field to mark, {@code null} or blank leaves the definition without a key field
     */
    @Transactional
    public BaseProductDetail setBaseKeyField(String tenantId, String baseProductId, String fieldId) {
        BaseProductRow base = requireBase(tenantId, baseProductId);
        requireInheriting(base, "setting the key field");
        String target = fieldId == null || fieldId.isBlank() ? null : fieldId.trim();
        if (target != null) {
            BaseFieldRow field = baseRepository.findField(tenantId, baseProductId, target)
                    .orElseThrow(() -> ApiException.notFound("Field " + target + " does not exist"));
            requireKeyCandidate(tenantId, field.valueTypeId(), field.roleId());
        }
        baseRepository.setKeyField(tenantId, baseProductId, target, time.nowUtc());
        for (BaseFieldRow field : baseRepository.listFields(tenantId, baseProductId)) {
            propagateBaseField(tenantId, field, field.validationExpr());
        }
        refreshBaseHash(tenantId, baseProductId);
        catalog.invalidate(tenantId);
        audit.record(tenantId, AuditModule.PRODUCT_DEFINITION, AuditService.ENTITY_BASE_PRODUCT, baseProductId,
                "KEY_FIELD", Map.of("fieldId", target == null ? "" : target));
        for (ProductRow product : productRepository.listByBaseProduct(tenantId, baseProductId)) {
            keyValues.refreshProduct(tenantId, product.id());
        }
        return baseProductDetail(tenantId, baseProductId);
    }

    /**
     * Marks one field of a product that defines its own fields as the key of the product.
     *
     * @param fieldId field to mark, {@code null} or blank leaves the product without a key field
     */
    @Transactional
    public ProductDetail setProductKeyField(String tenantId, String productId, String fieldId) {
        ProductRow product = requireProduct(tenantId, productId);
        requireStandalone(requireBase(tenantId, product.baseProductId()), "setting the key field");
        String target = fieldId == null || fieldId.isBlank() ? null : fieldId.trim();
        if (target != null) {
            ProductFieldRow field = productRepository.findField(tenantId, productId, target)
                    .orElseThrow(() -> ApiException.notFound("Field " + target + " does not exist"));
            requireKeyCandidate(tenantId, field.valueTypeId(), field.roleId());
        }
        productRepository.setKeyField(tenantId, productId, target, time.nowUtc());
        refreshProductHash(tenantId, productId);
        catalog.invalidate(tenantId, productId);
        audit.record(tenantId, AuditModule.PRODUCT_DEFINITION, AuditService.ENTITY_PRODUCT, productId,
                "KEY_FIELD", Map.of("fieldId", target == null ? "" : target));
        keyValues.refreshProduct(tenantId, productId);
        return productDetail(tenantId, productId);
    }

    /**
     * Refuses a field that cannot identify a row: a managed column or a value type that normalizes
     * its values, which would make the stored key a parsed copy instead of what the user typed.
     */
    private void requireKeyCandidate(String tenantId, String valueTypeId, String roleId) {
        if (RequiredMeta.isManagedRole(roleId)) {
            throw ApiException.invalid("A managed column cannot be the key field");
        }
        if (metaLookup.load(tenantId).valueType(valueTypeId).fieldType() != FieldType.TEXT) {
            throw ApiException.invalid("The key field must be a TEXT field");
        }
    }

    @Transactional
    public ProductFieldView updateProductField(String tenantId, String productId, String fieldId,
            ProductFieldUpdate update) {
        ProductRow product = requireProduct(tenantId, productId);
        ProductFieldRow existing = productRepository.findField(tenantId, productId, fieldId)
                .orElseThrow(() -> ApiException.notFound("Field " + fieldId + " does not exist"));
        boolean owned = existing.baseFieldId() == null;
        BaseFieldRow baseField = owned ? null
                : baseRepository.findField(tenantId, product.baseProductId(), existing.baseFieldId())
                        .orElse(null);
        if (!owned && update.definesField()) {
            throw ApiException.invalid("Field '" + existing.header()
                    + "' inherits its definition from the base product; only the required flag, tags,"
                    + " remark and validation expression change here");
        }
        if (baseField != null && baseField.required() && !update.required()) {
            throw ApiException.conflict("Field '" + existing.fieldKey()
                    + "' is required by the base product and cannot be relaxed");
        }

        MetaLookup.Lookup lookup = metaLookup.load(tenantId);
        validateTags(tenantId, update.tags());
        int order = update.sortOrder() <= 0 ? existing.sortOrder() : update.sortOrder();
        requireFreeProductOrder(tenantId, productId, order, existing.id());

        String fieldKey = existing.fieldKey();
        String header = existing.header();
        String displayName = existing.displayName();
        List<String> aliases = existing.aliases();
        String valueTypeId = existing.valueTypeId();
        String roleId = existing.roleId();
        if (owned) {
            fieldKey = update.fieldKey() == null || update.fieldKey().isBlank()
                    ? existing.fieldKey()
                    : requireOwnedFieldKey(update.fieldKey().trim(), productId, existing.fieldKey());
            header = MetaService.requireText(
                    update.header() == null || update.header().isBlank() ? existing.header() : update.header(),
                    "Field header");
            displayName = update.header() == null || update.header().isBlank()
                    ? existing.displayName() : header;
            aliases = update.aliases() == null ? existing.aliases() : TagCodec.normalize(update.aliases());
            valueTypeId = requireId(update.valueTypeId() == null || update.valueTypeId().isBlank()
                    ? existing.valueTypeId() : update.valueTypeId(), "Value type");
            if (!lookup.hasValueType(valueTypeId)) {
                throw ApiException.invalid("Unknown value type");
            }
            roleId = requireId(update.roleId() == null || update.roleId().isBlank()
                    ? existing.roleId() : update.roleId(), "Role type");
            if (!lookup.roleLabels().containsKey(roleId)) {
                throw ApiException.invalid("Unknown role type");
            }
        }

        String validationExpr;
        if (update.validationExpr() == null) {
            validationExpr = existing.validationExpr();
        } else {
            // a blank override falls back to the base product so the row always carries the effective rule
            String normalized = requireValidationExpr(tenantId, update.validationExpr());
            validationExpr = normalized != null ? normalized
                    : baseField == null ? null : baseField.validationExpr();
        }

        ProductFieldRow updated = new ProductFieldRow(existing.id(), tenantId, productId,
                existing.baseFieldId(), fieldKey, header, displayName, aliases, valueTypeId, roleId,
                update.tags(), update.required(), existing.businessKey(),
                existing.keyFlag(), order, update.remark(),
                requireFormat(lookup, valueTypeId, update.format(), existing.formatHint()),
                existing.clonePattern(), validationExpr,
                keptBlank(existing.header(), existing.blankColumn(), header));
        productRepository.updateField(updated, time.nowUtc());
        renumberProductFields(tenantId, productId);
        refreshProductHash(tenantId, productId);
        audit.record(tenantId, AuditModule.PRODUCT_DEFINITION, AuditService.ENTITY_PRODUCT_FIELD, fieldId, "UPDATE",
                Map.of("productId", productId, "fieldKey", existing.fieldKey()));
        return toProductFieldView(updated, baseField, lookup);
    }

    @Transactional
    public void deleteProductField(String tenantId, String productId, String fieldId) {
        requireProduct(tenantId, productId);
        ProductFieldRow existing = productRepository.findField(tenantId, productId, fieldId)
                .orElseThrow(() -> ApiException.notFound("Field " + fieldId + " does not exist"));
        productRepository.deleteField(fieldId);
        renumberProductFields(tenantId, productId);
        refreshProductHash(tenantId, productId);
        audit.record(tenantId, AuditModule.PRODUCT_DEFINITION, AuditService.ENTITY_PRODUCT_FIELD, fieldId, "DELETE",
                Map.of("productId", productId, "fieldKey", existing.fieldKey()));
    }

    /**
     * Stores a product specific field order. The product keeps its own numbering; the underlying base
     * product definition is not touched, and the field set remains a subset of the base product.
     */
    @Transactional
    public ProductDetail reorderProductFields(String tenantId, String productId, List<String> fieldIds) {
        ProductRow product = requireProduct(tenantId, productId);
        List<ProductFieldRow> fields = productRepository.listFields(tenantId, productId);
        Set<String> known = new LinkedHashSet<>();
        fields.forEach(field -> known.add(field.id()));
        if (fieldIds == null || !known.containsAll(fieldIds) || fieldIds.size() != known.size()) {
            throw ApiException.invalid("Field list does not match the product fields");
        }
        LocalDateTime now = time.nowUtc();
        int order = 0;
        for (String id : fieldIds) {
            order++;
            productRepository.updateFieldOrder(id, order, now);
        }
        refreshProductHash(tenantId, productId);
        audit.record(tenantId, AuditModule.PRODUCT_DEFINITION, AuditService.ENTITY_PRODUCT, product.id(), "REORDER", Map.of("fieldCount", fieldIds.size()));
        return productDetail(tenantId, productId);
    }

    /**
     * Re-aligns a product with its base product: adds missing base fields when requested, drops copies
     * whose base field no longer exists and refreshes inherited attributes.
     */
    @Transactional
    public ProductDetail syncProduct(String tenantId, String productId, boolean addMissing) {
        ProductRow product = requireProduct(tenantId, productId);
        List<BaseFieldRow> baseFields = baseRepository.listFields(tenantId, product.baseProductId());
        Map<String, ProductFieldRow> byBaseField = new LinkedHashMap<>();
        for (ProductFieldRow field : productRepository.listFields(tenantId, productId)) {
            // a field the product defines itself has no base definition and is never aligned or dropped
            if (field.baseFieldId() != null) {
                byBaseField.put(field.baseFieldId(), field);
            }
        }
        LocalDateTime now = time.nowUtc();
        Set<String> baseIds = new LinkedHashSet<>();
        int order = 0;
        for (ProductFieldRow field : byBaseField.values()) {
            order = Math.max(order, field.sortOrder());
        }
        for (BaseFieldRow baseField : baseFields) {
            baseIds.add(baseField.id());
            ProductFieldRow existing = byBaseField.get(baseField.id());
            if (existing == null) {
                if (addMissing) {
                    order++;
                    productRepository.insertField(copyOf(tenantId, productId, baseField, order), now);
                }
            } else {
                propagateToCopy(existing, baseField, baseField.validationExpr(), now);
            }
        }
        for (Map.Entry<String, ProductFieldRow> entry : byBaseField.entrySet()) {
            if (!baseIds.contains(entry.getKey())) {
                productRepository.deleteField(entry.getValue().id());
            }
        }
        renumberProductFields(tenantId, productId);
        refreshProductHash(tenantId, productId);
        audit.record(tenantId, AuditModule.PRODUCT_DEFINITION, AuditService.ENTITY_PRODUCT, productId, "SYNC", Map.of("addMissing", addMissing));
        return productDetail(tenantId, productId);
    }

    // -------------------------------------------------------------------- helpers

    private record FieldSpec(String fieldKey, String header, List<String> aliases, String valueTypeId,
            String roleId, List<String> tags) {
    }

    /**
     * Keeps the blank column mark of a field when its name did not change, and drops it when it did.
     *
     * <p>The mark says "this field is the numbering of a nameless column"; as soon as the name is
     * replaced the field is an ordinary one, while saving the same name keeps it.
     */
    private static boolean keptBlank(String previousHeader, boolean blankColumn, String newHeader) {
        return blankColumn && ColumnNames.same(previousHeader, newHeader);
    }

    /**
     * Normalizes the value format of a field.
     *
     * <p>Every type that stores a normalized copy carries a format, so a request without one, or with
     * a blank one, gets the default format of the type instead of falling back to guessing the
     * spelling. A spec that does not fit the type is rejected; the spec already stored is kept when the
     * request carries none and it still fits, and dropped when a value type change made it unusable.
     *
     * @param lookup      meta lookup of the tenant, for the value type of the field
     * @param valueTypeId value type the field carries
     * @param format      requested spec, {@code null} keeps {@code stored}
     * @param stored      spec already on the field
     * @return spec to store, empty only for a type without formats
     */
    private static String requireFormat(MetaLookup.Lookup lookup, String valueTypeId, String format,
            String stored) {
        FieldType type = lookup.valueType(valueTypeId).fieldType();
        String requested = format == null ? (stored == null ? "" : stored.trim()) : format.trim();
        if (!FieldFormats.supports(type)) {
            return "";
        }
        if (requested.isEmpty()) {
            return FieldFormats.defaultSpec(type);
        }
        Optional<String> problem = FieldFormats.problemOf(type, requested);
        if (problem.isEmpty()) {
            return requested;
        }
        if (format == null) {
            // the value type was changed and the stored format no longer fits, so the default is used
            return FieldFormats.defaultSpec(type);
        }
        throw ApiException.invalid(problem.get());
    }

    /**
     * Validates a field definition request.
     *
     * @param ownerId      base product that stores the definition, or the product for the fields it defines
     * @param productScoped true when the field lives in a product, so keys are unique inside the product
     */
    private FieldSpec validateField(String tenantId, FieldRequest request, MetaLookup.Lookup lookup,
            String ownerId, boolean productScoped, BaseFieldRow existing) {
        String header = MetaService.requireText(request.header(), "Field header");
        String valueTypeId = requireId(request.valueTypeId(), "Value type");
        String roleId = requireId(request.roleId(), "Role type");
        if (!lookup.hasValueType(valueTypeId)) {
            throw ApiException.invalid("Unknown value type");
        }
        if (!lookup.roleLabels().containsKey(roleId)) {
            throw ApiException.invalid("Unknown role type");
        }
        validateTags(tenantId, request.tags());

        java.util.function.Predicate<String> keyExists = productScoped
                ? candidate -> productRepository.fieldKeyExists(ownerId, candidate)
                : candidate -> baseRepository.fieldKeyExists(ownerId, candidate);
        // An edit keeps the stored key unless the caller spells a new one: rows of every imported batch are
        // keyed by it, so a header rename must not silently orphan them. A new field derives the key.
        String fieldKey = request.fieldKey() == null || request.fieldKey().isBlank()
                ? existing != null ? existing.fieldKey()
                        : suggestFieldKey(header, keyExists)
                : request.fieldKey().trim();
        if (!FIELD_KEY.matcher(fieldKey).matches()) {
            throw ApiException.invalid("Field key must start with a letter and contain only letters, "
                    + "digits and underscore");
        }
        if (existing == null || !fieldKey.equals(existing.fieldKey())) {
            if (keyExists.test(fieldKey)) {
                throw new ApiException(ErrorCode.CONFLICT, "Field key '" + fieldKey + "' already exists");
            }
        }

        return new FieldSpec(fieldKey, header, TagCodec.normalize(request.aliases()), valueTypeId, roleId,
                TagCodec.normalize(request.tags()));
    }

    private void validateTags(String tenantId, List<String> tags) {
        if (tags == null || tags.isEmpty()) {
            return;
        }
        for (String tag : tags) {
            if (!metaService.tagItemEnabled(tenantId, tag)) {
                throw ApiException.invalid("Unknown tag");
            }
        }
    }

    /**
     * Suggests a field key for a column header.
     *
     * <p>A key has to match {@link #FIELD_KEY}: letters, digits and underscore, starting with a letter.
     * The header therefore keeps its letters and digits (any script, so {@code 金额} stays readable as
     * {@code 金额}, and {@code Amount (USD)} becomes {@code amountUsd}); a header that leaves nothing (a
     * pure symbol such as {@code "$"}) falls back to {@code field}, and one that starts with a digit
     * ({@code "2026 Amount"}) gets the same prefix, because an automatically derived key must never be
     * the reason a column cannot be defined.
     */
    private String suggestFieldKey(String header, java.util.function.Predicate<String> keyExists) {
        StringBuilder sb = new StringBuilder();
        boolean upperNext = false;
        for (char c : header.toCharArray()) {
            if (Character.isLetterOrDigit(c)) {
                sb.append(upperNext ? Character.toUpperCase(c) : Character.toLowerCase(c));
                upperNext = false;
            } else {
                upperNext = sb.length() > 0;
            }
        }
        String baseKey = sb.isEmpty() || Character.isDigit(sb.charAt(0))
                ? "field" + sb : sb.toString();
        // the whole key has to stay inside the 64 character limit, keeping room for the suffix
        if (baseKey.length() > 60) {
            baseKey = baseKey.substring(0, 60);
        }
        String candidate = baseKey;
        int suffix = 2;
        while (keyExists.test(candidate)) {
            candidate = baseKey + suffix;
            suffix++;
        }
        return candidate;
    }

    private void propagateBaseField(String tenantId, BaseFieldRow baseField, String previousExpression) {
        for (ProductRow product : productRepository.listByBaseProduct(tenantId, baseField.baseProductId())) {
            for (ProductFieldRow copy : productRepository.listFields(tenantId, product.id())) {
                if (baseField.id().equals(copy.baseFieldId())) {
                    propagateToCopy(copy, baseField, previousExpression, time.nowUtc());
                    refreshProductHash(tenantId, product.id());
                }
            }
        }
    }

    /**
     * Copies the base definition into a derived product field.
     *
     * <p>The required flag only ever moves up: a base field marked required forces the copy to be
     * required, while a copy may stay required after the base field was relaxed. The validation
     * expression is inherited the same way: a copy that still holds the previous base expression (or
     * nothing) follows the base, a copy with its own expression keeps it.
     */
    private void propagateToCopy(ProductFieldRow copy, BaseFieldRow baseField, String previousExpression,
            LocalDateTime now) {
        boolean required = baseField.required() || copy.required();
        boolean inherited = copy.validationExpr() == null || copy.validationExpr().isBlank()
                || copy.validationExpr().equals(previousExpression == null ? "" : previousExpression);
        ProductFieldRow updated = new ProductFieldRow(copy.id(), copy.tenantId(), copy.productId(),
                baseField.id(), baseField.fieldKey(), baseField.header(), baseField.displayName(),
                baseField.aliases(), baseField.valueTypeId(), baseField.roleId(), copy.tags(), required,
                baseField.businessKey(), baseField.keyFlag(), copy.sortOrder(), copy.remark(),
                baseField.formatHint(), baseField.clonePattern(),
                inherited ? baseField.validationExpr() : copy.validationExpr(),
                baseField.blankColumn());
        productRepository.updateField(updated, now);
    }

    private ProductFieldRow copyOf(String tenantId, String productId, BaseFieldRow baseField, int sortOrder) {
        return new ProductFieldRow(Ids.newId(), tenantId, productId, baseField.id(), baseField.fieldKey(),
                baseField.header(), baseField.displayName(), baseField.aliases(), baseField.valueTypeId(),
                baseField.roleId(), baseField.tags(), baseField.required(), baseField.businessKey(),
                baseField.keyFlag(), sortOrder, baseField.remark(), baseField.formatHint(),
                baseField.clonePattern(), baseField.validationExpr(), baseField.blankColumn());
    }

    /**
     * Validates and normalizes a field validation expression.
     *
     * @return {@code null} when the field declares no rule
     */
    private String requireValidationExpr(String tenantId, String raw) {
        String text = raw == null ? "" : raw.trim();
        if (text.isEmpty()) {
            return null;
        }
        if (text.length() > VALIDATION_EXPR_LENGTH) {
            throw ApiException.invalid("The validation expression exceeds " + VALIDATION_EXPR_LENGTH
                    + " characters");
        }
        RuleExpression expression;
        try {
            expression = RuleExpression.parse(text);
        } catch (RuleSyntaxException e) {
            throw ApiException.invalid(e.getMessage());
        }
        Set<String> known = metaService.rules(tenantId).keySet();
        List<String> unknown = expression.codes().stream().filter(code -> !known.contains(code)).toList();
        if (!unknown.isEmpty()) {
            throw ApiException.invalid("Unknown validation rule(s): " + String.join(", ", unknown));
        }
        return text;
    }

    /**
     * A base field can only become required while every derived copy is required already: a copy is
     * never upgraded behind the user's back, the conflict lists the products that still allow an
     * empty value.
     */
    private void requireDerivedFieldsRequired(String tenantId, String baseProductId, BaseFieldRow baseField) {
        List<String> optionalIn = new ArrayList<>();
        for (ProductRow product : productRepository.listByBaseProduct(tenantId, baseProductId)) {
            for (ProductFieldRow copy : productRepository.listFields(tenantId, product.id())) {
                if (baseField.id().equals(copy.baseFieldId()) && !copy.required()) {
                    optionalIn.add(product.name());
                    break;
                }
            }
        }
        if (!optionalIn.isEmpty()) {
            throw new ApiException(ErrorCode.CONFLICT,
                    "Field '" + baseField.header() + "' is still optional in derived products: "
                            + String.join(", ", optionalIn)
                            + "; set those product fields to required first",
                    Map.of("products", optionalIn));
        }
    }

    /** Rejects an order already used by another base product field. */
    private void requireFreeOrder(String tenantId, String baseProductId, int sortOrder, String fieldId) {
        for (BaseFieldRow field : baseRepository.listFields(tenantId, baseProductId)) {
            if (field.sortOrder() == sortOrder && !field.id().equals(fieldId)) {
                throw orderTaken(sortOrder);
            }
        }
    }

    /** Rejects an order already used by another product field. */
    private void requireFreeProductOrder(String tenantId, String productId, int sortOrder, String fieldId) {
        for (ProductFieldRow field : productRepository.listFields(tenantId, productId)) {
            if (field.sortOrder() == sortOrder && !field.id().equals(fieldId)) {
                throw orderTaken(sortOrder);
            }
        }
    }

    private static ApiException orderTaken(int sortOrder) {
        return new ApiException(ErrorCode.CONFLICT, "Order " + sortOrder + " is already used by another field",
                Map.of("sortOrder", sortOrder));
    }

    /** Compacts the product field order to 1..N, keeping the current relative order. */
    private void renumberProductFields(String tenantId, String productId) {
        List<ProductFieldRow> fields = new ArrayList<>(productRepository.listFields(tenantId, productId));
        fields.sort(java.util.Comparator.comparingInt(ProductFieldRow::sortOrder));
        LocalDateTime now = time.nowUtc();
        int order = 0;
        for (ProductFieldRow field : fields) {
            order++;
            if (field.sortOrder() != order) {
                productRepository.updateFieldOrder(field.id(), order, now);
            }
        }
    }

    private void refreshBaseHash(String tenantId, String baseProductId) {
        BaseProductRow base = requireBase(tenantId, baseProductId);
        ProductSchema schema = schemaMapper.toBaseSchema(base,
                baseRepository.listFields(tenantId, baseProductId), metaLookup.load(tenantId));
        baseRepository.updateSchemaHash(baseProductId, schema.schemaHash(), time.nowUtc());
    }

    private void refreshProductHash(String tenantId, String productId) {
        ProductRow product = requireProduct(tenantId, productId);
        ProductSchema schema = schemaMapper.toSchema(product,
                productRepository.listFields(tenantId, productId), metaLookup.load(tenantId));
        productRepository.updateSchemaHash(productId, schema.schemaHash(), time.nowUtc());
        catalog.invalidate(tenantId, product.id());
    }

    private BaseProductRow requireBase(String tenantId, String baseProductId) {
        return baseRepository.findById(tenantId, baseProductId)
                .orElseThrow(() -> ApiException.notFound("Base product " + baseProductId + " does not exist"));
    }

    private ProductRow requireProduct(String tenantId, String productId) {
        return productRepository.findById(tenantId, productId)
                .orElseThrow(() -> ApiException.notFound("Product " + productId + " does not exist"));
    }

    /**
     * Parses the field mode, defaulting to {@link #FIELD_MODE_INHERIT}.
     *
     * @throws ApiException invalid when the value names no mode
     */
    private static String requireFieldMode(String value) {
        String mode = value == null || value.isBlank() ? FIELD_MODE_INHERIT
                : value.trim().toUpperCase(Locale.ROOT);
        if (!FIELD_MODE_INHERIT.equals(mode) && !FIELD_MODE_STANDALONE.equals(mode)) {
            throw ApiException.invalid("Field mode must be " + FIELD_MODE_INHERIT + " or "
                    + FIELD_MODE_STANDALONE);
        }
        return mode;
    }

    /** True when the base product only gathers products that define their own fields. */
    private static boolean isStandalone(BaseProductRow base) {
        return FIELD_MODE_STANDALONE.equals(base.fieldMode());
    }

    /**
     * Refuses a base product field operation on a base product whose products define their own fields.
     *
     * @throws ApiException invalid when the base product is standalone
     */
    private static void requireInheriting(BaseProductRow base, String action) {
        if (isStandalone(base)) {
            throw ApiException.invalid("Base product '" + base.name()
                    + "' gathers products with their own fields; " + action + " is not available");
        }
    }

    /**
     * Refuses a product field operation on a product that inherits its fields from the base product.
     *
     * @throws ApiException invalid when the base product defines the fields
     */
    private static void requireStandalone(BaseProductRow base, String action) {
        if (!isStandalone(base)) {
            throw ApiException.invalid("Base product '" + base.name()
                    + "' defines the fields of its products; " + action
                    + " is only available for a standalone base product");
        }
    }

    /** Validates the key of a field the product defines itself. */
    private String requireOwnedFieldKey(String fieldKey, String productId, String currentKey) {
        if (!FIELD_KEY.matcher(fieldKey).matches()) {
            throw ApiException.invalid("Field key must start with a letter and contain only letters, "
                    + "digits and underscore");
        }
        if (!fieldKey.equals(currentKey) && productRepository.fieldKeyExists(productId, fieldKey)) {
            throw new ApiException(ErrorCode.CONFLICT, "Field key '" + fieldKey + "' already exists");
        }
        return fieldKey;
    }

    /** Highest order of the fields a product stores, whether inherited or owned. */
    private int maxProductFieldOrder(String tenantId, String productId) {
        int max = 0;
        for (ProductFieldRow field : productRepository.listFields(tenantId, productId)) {
            max = Math.max(max, field.sortOrder());
        }
        return max;
    }

    /**
     * The group of a base product is a value of the built-in product group dictionary: it has to exist
     * there and has to be enabled, otherwise the row would point at a group the screens cannot show.
     */
    private MetaRepository.MetaItemRow requireGroup(String tenantId, String groupId) {
        String key = groupId == null ? "" : groupId.trim();
        return metaRepository.item(tenantId, RequiredMeta.BASE_PRODUCT_GROUP_SET_ID, key)
                .filter(MetaRepository.MetaItemRow::enabled)
                .orElseThrow(() -> ApiException.invalid("Product group '" + groupId + "' does not exist"));
    }

    private String groupName(String tenantId, String groupId) {
        if (groupId == null) {
            return "";
        }
        return metaRepository.item(tenantId, RequiredMeta.BASE_PRODUCT_GROUP_SET_ID, groupId)
                .map(MetaRepository.MetaItemRow::label).orElse("");
    }

    /** Normalizes a code and validates it against {@link #PRODUCT_CODE}. */
    private static String requireId(String value, String label) {
        String trimmed = value == null ? "" : value.trim();
        if (trimmed.isEmpty()) {
            throw ApiException.invalid(label + " is required");
        }
        return trimmed;
    }

    /** Normalizes a code and validates it against {@link #PRODUCT_CODE}. */
    private static String requireCode(String value, String label) {
        String normalized = value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
        if (!PRODUCT_CODE.matcher(normalized).matches()) {
            throw ApiException.invalid(label + " must match " + PRODUCT_CODE.pattern());
        }
        return normalized;
    }

    private BaseProductSummary toSummary(String tenantId, BaseProductRow row) {
        long fieldCount = baseRepository.listFields(tenantId, row.id()).size();
        long productCount = productRepository.countByBaseProduct(row.id());
        return new BaseProductSummary(row.id(), row.groupId(), groupName(tenantId, row.groupId()),
                row.fieldMode(), row.name(), row.nickName(),
                row.description(), row.sortOrder(), fieldCount, productCount, row.schemaHash());
    }

    private ProductSummary toSummary(String tenantId, ProductRow row) {
        List<ProductFieldRow> fields = productRepository.listFields(tenantId, row.id());
        long caseCount = caseRepository.countByProduct(tenantId, row.id());
        boolean definitionValid = row.strictMatch() || !hasDuplicateTradeHeaders(fields);
        boolean blankColumns = fields.stream().anyMatch(ProductFieldRow::blankColumn)
                || hasBlankBaseColumn(tenantId, row.baseProductId());
        return new ProductSummary(row.id(), row.baseProductId(), row.name(),
                row.nickName(), row.description(), row.status(), row.strictMatch(), fields.size(),
                caseCount, row.schemaHash(), definitionValid, blankColumns);
    }

    /**
     * True when the definition of a product holds a column without a header name: either one of its
     * own fields carries the mark or its base definition does, which covers an inheriting product
     * whose copies were not synced yet.
     */
    private boolean hasBlankColumn(ProductRow product) {
        return productRepository.listFields(product.tenantId(), product.id()).stream()
                .anyMatch(ProductFieldRow::blankColumn)
                || hasBlankBaseColumn(product.tenantId(), product.baseProductId());
    }

    /** True when the base definition holds a field created from a column without a header name. */
    private boolean hasBlankBaseColumn(String tenantId, String baseProductId) {
        return baseRepository.listFields(tenantId, baseProductId).stream()
                .anyMatch(BaseFieldRow::blankColumn);
    }

    /** True when two non managed fields of the product declare the same column name. */
    private static boolean hasDuplicateTradeHeaders(List<ProductFieldRow> fields) {
        Set<String> seen = new HashSet<>();
        for (ProductFieldRow field : fields) {
            if (RequiredMeta.isManagedRole(field.roleId())) {
                continue;
            }
            if (!seen.add(ColumnNames.key(field.header()))) {
                return true;
            }
        }
        return false;
    }

    private BaseFieldView toBaseFieldView(BaseFieldRow field, MetaLookup.Lookup lookup) {
        MetaLookup.ValueTypeSpec spec = lookup.valueType(field.valueTypeId());
        return new BaseFieldView(field.id(), field.fieldKey(), field.header(), field.displayName(),
                field.aliases(), field.valueTypeId(), spec.label(), spec.fieldType().name(),
                field.roleId(), lookup.roleLabels().getOrDefault(field.roleId(), field.roleId()),
                field.tags(), field.required(), field.keyFlag(), field.sortOrder(), field.remark(),
                field.validationExpr(), field.formatHint(), field.blankColumn());
    }

    private ProductFieldView toProductFieldView(ProductFieldRow field, BaseFieldRow baseField,
            MetaLookup.Lookup lookup) {
        MetaLookup.ValueTypeSpec spec = lookup.valueType(field.valueTypeId());
        int baseSortOrder = baseField == null ? field.sortOrder() : baseField.sortOrder();
        return new ProductFieldView(field.id(), field.baseFieldId(), field.fieldKey(), field.header(),
                field.displayName(), field.aliases(), field.valueTypeId(), spec.label(),
                spec.fieldType().name(), field.roleId(),
                lookup.roleLabels().getOrDefault(field.roleId(), field.roleId()), field.tags(),
                field.required(), baseField != null && baseField.required(), field.keyFlag(),
                field.sortOrder(), baseSortOrder, field.remark(), field.validationExpr(),
                field.formatHint(), field.blankColumn());
    }

    /** Raw meta items, exposed for the definition screens. */
    public List<MetaRepository.MetaItemRow> rawItems(String tenantId) {
        return metaRepository.allItems(tenantId);
    }
}
