package ac.core.service.product;

import ac.core.common.Ids;
import ac.core.common.TimeProvider;
import ac.core.config.AppProperties;
import ac.core.persistence.BaseProductRepository;
import ac.core.persistence.BaseProductRepository.BaseFieldRow;
import ac.core.persistence.BaseProductRepository.BaseProductRow;
import ac.core.persistence.MetaRepository;
import ac.core.persistence.ProductRepository;
import ac.core.persistence.ProductRepository.ProductFieldRow;
import ac.core.persistence.ProductRepository.ProductRow;
import ac.core.persistence.SettingRepository;
import ac.core.service.meta.MetaService;
import ac.core.service.meta.MetaSetType;
import ac.core.service.meta.RequiredMeta;
import ac.domain.product.BaseProductCode;
import ac.domain.product.ColumnNames;
import ac.domain.product.FieldFormats;
import ac.domain.product.ProductSchema;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Prepares the definitions of one tenant.
 *
 * <p>A new database always receives the metadata the application depends on: the system sets with
 * their required values and the built-in sets, which start empty. The sample catalogue — the two
 * sample dictionaries, the product groups and the starter products with their fields — is only
 * created when {@code app.seed.sample-catalogue} asks for it, so a freshly initialized tenant
 * contains metadata only. The marker in {@code app_setting} prevents re-seeding after the user
 * deletes entries.
 */
@Slf4j
@Component
public class ProductDefinitionSeeder implements ApplicationRunner {

    static final String MARKER_KEY = "product.seed.version";
    static final String MARKER_VALUE = "8";

    /** Product groups of the starter catalogue: values of the built-in product group dictionary. */
    static final String GROUP_MW = "MW";
    static final String GROUP_CFETS = "CFETS";

    /** Name of the seeded tag dictionary, the only place the starter fields find their tags. */
    static final String FIELD_TAG_NAME = "FIELD_TAG";

    /** Name of the sample enumeration dictionary the starter value type references. */
    static final String CONV_METHOD_SET_NAME = "CONV_METHOD";

    /** Label of each seed tag key, so a starter field can resolve the stored tag id. */
    static final Map<String, String> SEED_TAG_LABELS = Map.of(
            "CLEARING", "清算", "REPORT", "报文", "RISK", "风险", "CHECK", "核对");

    /** Products whose name carries this word ship the full field set, duplicates included. */
    private static final String STANDARD_NAME = "Standard";

    /** Deliberately invalid starter product used to exercise the definition validation. */
    /** Name of the invalid starter product. */
    private static final String DRAFT_PRODUCT_NAME = "IRS Duplicate Draft";

    /** System managed columns every starter product declares, mirroring the CCSIRS template. */
    private static final List<SeedField> SYSTEM_MANAGED_FIELDS = List.of(
            SeedField.managed("testCaseId", "_TestCaseId"),
            SeedField.managed("remarks", "_Remarks"));

    /**
     * Reporting timestamp of the MW/IRS template. It is a business column and the first one inside
     * the trade block, so the columns that follow keep their relative order.
     */
    private static final SeedField REPORT_TIMESTAMP_FIELD =
            SeedField.trade("reportTimestamp", "Report Timestamp", "TEXT", true);

    private static boolean isManagedRole(String roleId) {
        return RequiredMeta.isManagedRole(roleId);
    }

    private final MetaRepository metaRepository;
    private final BaseProductRepository baseRepository;
    private final ProductRepository productRepository;
    private final SettingRepository settings;
    private final ProductSchemaMapper schemaMapper;
    private final MetaLookup metaLookup;
    private final AppProperties properties;
    private final TimeProvider time;

    public ProductDefinitionSeeder(MetaRepository metaRepository, BaseProductRepository baseRepository,
            ProductRepository productRepository, SettingRepository settings, ProductSchemaMapper schemaMapper,
            MetaLookup metaLookup, AppProperties properties, TimeProvider time) {
        this.metaRepository = metaRepository;
        this.baseRepository = baseRepository;
        this.productRepository = productRepository;
        this.settings = settings;
        this.schemaMapper = schemaMapper;
        this.metaLookup = metaLookup;
        this.properties = properties;
        this.time = time;
    }

    /** One seeded field: key, header, value type, role, required, aliases, tags. */
    private record SeedField(String key, String header, String valueTypeCode, String roleCode,
            boolean required, List<String> aliases, List<String> tags, boolean keyFlag) {

        static SeedField keyField() {
            return new SeedField("tradeId", "Trade ID", "TEXT", "BUSINESS", true,
                    List.of("TradeID", "Trade Ref"), List.of(), true);
        }

        /** Business column with an explicit value type. */
        static SeedField trade(String key, String header, String type, boolean required,
                String... aliases) {
            return new SeedField(key, header, type, "BUSINESS", required, List.of(aliases), List.of(), false);
        }

        /** Business column carrying a single tag. */
        static SeedField tradeTagged(String key, String header, String type, boolean required,
                String tag) {
            return new SeedField(key, header, type, "BUSINESS", required, List.of(), List.of(tag), false);
        }

        /** Managed column: declared by the product, kept outside the trade block and optional. */
        static SeedField managed(String key, String header) {
            return new SeedField(key, header, "TEXT", "MANAGED", false, List.of(), List.of(), false);
        }
    }

    private static final List<SeedField> IRS_FIELDS = List.of(
            SeedField.managed("testCaseId", "_TestCaseId"),
            SeedField.managed("remarks", "_Remarks"),
            REPORT_TIMESTAMP_FIELD,
            SeedField.keyField(),
            SeedField.trade("tradeDate", "Trade Date", "DATE", true),
            SeedField.trade("effectiveDate", "Effective Date", "DATE", true),
            SeedField.trade("maturityDate", "Maturity Date", "DATE", true),
            SeedField.trade("notional", "Notional", "DECIMAL", true),
            SeedField.trade("notionalCurrency", "Notional Currency", "TEXT", true, "CCY"),
            SeedField.trade("fixedRate", "Rate", "DECIMAL", true),
            SeedField.trade("floatingRate", "Rate", "DECIMAL", true, "Floating Rate"),
            SeedField.trade("fixedFrequency", "Fixed Frequency", "TEXT", true),
            SeedField.trade("floatingFrequency", "Floating Frequency", "TEXT", true),
            SeedField.trade("dayCount", "Day Count", "TEXT", true, "Day Count Convention"),
            SeedField.trade("businessDayConvention", "BDC", "TEXT", true, "Business Day Convention"),
            SeedField.trade("paymentCalendar", "Calendar", "TEXT", true, "Payment Calendar"),
            SeedField.tradeTagged("clearingHouse", "Clearing House", "TEXT", true, "CLEARING"),
            SeedField.tradeTagged("clearingMember", "Clearing Member", "TEXT", true, "CLEARING"),
            SeedField.trade("account", "Account", "TEXT", true),
            SeedField.trade("counterparty", "Counterparty", "TEXT", true),
            SeedField.trade("direction", "Direction", "TEXT", true, "Trade Direction"),
            SeedField.tradeTagged("upi", "UPI", "TEXT", true, "REPORT"),
            SeedField.tradeTagged("reportingParty", "Reporting Party", "TEXT", true, "REPORT"),
            SeedField.trade("tradeState", "Trade State", "TEXT", true, "Status"),
            SeedField.trade("novationDate", "Novation Date", "DATE", true),
            SeedField.trade("portfolio", "Portfolio", "TEXT", true),
            SeedField.trade("usPerson", "US Person", "BOOLEAN", true));

    private static final List<SeedField> OIS_FIELDS = List.of(
            SeedField.managed("testCaseId", "_TestCaseId"),
            SeedField.managed("remarks", "_Remarks"),
            SeedField.keyField(),
            SeedField.trade("tradeDate", "Trade Date", "DATE", true),
            SeedField.trade("effectiveDate", "Effective Date", "DATE", true),
            SeedField.trade("maturityDate", "Maturity Date", "DATE", true),
            SeedField.trade("notional", "Notional", "DECIMAL", true),
            SeedField.trade("notionalCurrency", "Notional Currency", "TEXT", true, "CCY"),
            SeedField.trade("overnightRate", "Rate", "DECIMAL", true, "Overnight Rate"),
            SeedField.trade("compoundingMethod", "Compounding", "TEXT", true, "Compounding Method"),
            SeedField.trade("paymentFrequency", "Payment Frequency", "TEXT", true),
            SeedField.trade("dayCount", "Day Count", "TEXT", true),
            SeedField.trade("businessDayConvention", "BDC", "TEXT", true, "Business Day Convention"),
            SeedField.trade("paymentCalendar", "Calendar", "TEXT", true, "Payment Calendar"),
            SeedField.tradeTagged("clearingHouse", "Clearing House", "TEXT", true, "CLEARING"),
            SeedField.tradeTagged("clearingMember", "Clearing Member", "TEXT", true, "CLEARING"),
            SeedField.trade("account", "Account", "TEXT", true),
            SeedField.trade("counterparty", "Counterparty", "TEXT", true),
            SeedField.trade("direction", "Direction", "TEXT", true),
            SeedField.tradeTagged("upi", "UPI", "TEXT", true, "REPORT"),
            SeedField.trade("tradeState", "Trade State", "TEXT", true, "Status"),
            SeedField.trade("portfolio", "Portfolio", "TEXT", true));

    /**
     * MW/CCSIRS ships a complete 70 column template: 4 managed columns plus 66 business columns,
     * of which the first 50 are required.
     */
    private static final List<SeedField> CCSIRS_FIELDS = List.of(
            SeedField.managed("testCaseId", "_TestCaseId"),
            SeedField.managed("remarks", "_Remarks"),
            SeedField.managed("scenarioGroup", "Scenario Group"),
            SeedField.managed("priority", "Priority"),
            SeedField.keyField(),
            SeedField.trade("tradeDate", "Trade Date", "DATE", true),
            SeedField.trade("effectiveDate", "Effective Date", "DATE", true),
            SeedField.trade("maturityDate", "Maturity Date", "DATE", true),
            SeedField.trade("notional", "Notional", "DECIMAL", true),
            SeedField.trade("notionalCurrency", "Notional Currency", "TEXT", true, "CCY"),
            SeedField.trade("notional2", "Notional 2", "DECIMAL", true, "Second Notional"),
            SeedField.trade("notionalCurrency2", "Notional Currency 2", "TEXT", true, "CCY 2"),
            SeedField.trade("direction", "Direction", "TEXT", true, "Trade Direction"),
            SeedField.trade("fixedRate", "Fixed Rate", "DECIMAL", true, "Rate"),
            SeedField.trade("floatingRate", "Floating Rate", "DECIMAL", true, "Rate"),
            SeedField.trade("basisSpread", "Basis Spread", "DECIMAL", true),
            SeedField.trade("fixedFrequency", "Fixed Frequency", "TEXT", true),
            SeedField.trade("floatingFrequency", "Floating Frequency", "TEXT", true),
            SeedField.trade("fixedDayCount", "Fixed Day Count", "TEXT", true, "Day Count"),
            SeedField.trade("floatingDayCount", "Floating Day Count", "TEXT", true),
            SeedField.trade("paymentCalendar", "Payment Calendar", "TEXT", true, "Calendar"),
            SeedField.trade("resetCalendar", "Reset Calendar", "TEXT", true),
            SeedField.trade("paymentBdc", "Payment BDC", "TEXT", true, "BDC", "Business Day Convention"),
            SeedField.trade("resetBdc", "Reset BDC", "TEXT", true),
            SeedField.trade("tradeState", "Trade State", "TEXT", true, "Status"),
            SeedField.tradeTagged("clearingHouse", "Clearing House", "TEXT", true, "CLEARING"),
            SeedField.tradeTagged("clearingMember", "Clearing Member", "TEXT", true, "CLEARING"),
            SeedField.tradeTagged("account", "Account", "TEXT", true, "CLEARING"),
            SeedField.trade("counterparty", "Counterparty", "TEXT", true),
            SeedField.trade("counterpartyLei", "Counterparty LEI", "TEXT", true),
            SeedField.tradeTagged("reportingParty", "Reporting Party", "TEXT", true, "REPORT"),
            SeedField.tradeTagged("upi", "UPI", "TEXT", true, "REPORT"),
            SeedField.tradeTagged("uti", "UTI", "TEXT", true, "REPORT"),
            SeedField.trade("portfolio", "Portfolio", "TEXT", true),
            SeedField.trade("tradeType", "Trade Type", "TEXT", true),
            SeedField.trade("product", "Product", "TEXT", true),
            SeedField.trade("swapSubType", "Swap Sub Type", "TEXT", true),
            SeedField.trade("settlementCurrency", "Settlement Currency", "TEXT", true),
            SeedField.trade("settlementDate", "Settlement Date", "DATE", true),
            SeedField.trade("fixedLegPayer", "Fixed Leg Payer", "TEXT", true),
            SeedField.trade("floatingLegPayer", "Floating Leg Payer", "TEXT", true),
            SeedField.trade("fixedLegNotional", "Fixed Leg Notional", "DECIMAL", true),
            SeedField.trade("floatingLegNotional", "Floating Leg Notional", "DECIMAL", true),
            SeedField.trade("initialExchangeRate", "Initial Exchange Rate", "DECIMAL", true),
            SeedField.trade("finalExchangeRate", "Final Exchange Rate", "DECIMAL", true),
            SeedField.trade("exchangeRateSource", "Exchange Rate Source", "TEXT", true),
            SeedField.tradeTagged("valuationDate", "Valuation Date", "DATE", true, "CHECK"),
            SeedField.trade("collateralType", "Collateral Type", "TEXT", true),
            SeedField.trade("marginAgreement", "Margin Agreement", "TEXT", true),
            SeedField.trade("bookingSystem", "Booking System", "TEXT", true),
            SeedField.trade("executionVenue", "Execution Venue", "TEXT", true),
            SeedField.tradeTagged("confirmationMethod", "Confirmation Method", "TEXT", true, "CHECK"),
            SeedField.trade("reportable", "Reportable", "BOOLEAN", true),
            SeedField.trade("usPerson", "US Person", "BOOLEAN", true),
            SeedField.trade("terminationDate", "Termination Date", "DATE", false),
            SeedField.trade("novationDate", "Novation Date", "DATE", false),
            SeedField.trade("compressionDate", "Compression Date", "DATE", false),
            SeedField.trade("amendmentDate", "Amendment Date", "DATE", false),
            SeedField.trade("platform", "Platform", "TEXT", false),
            SeedField.trade("broker", "Broker", "TEXT", false),
            SeedField.trade("trader", "Trader", "TEXT", false),
            SeedField.trade("salesPerson", "Sales Person", "TEXT", false),
            SeedField.trade("strategy", "Strategy", "TEXT", false),
            SeedField.tradeTagged("hedgeType", "Hedge Type", "TEXT", false, "RISK"),
            SeedField.tradeTagged("riskClass", "Risk Class", "TEXT", false, "RISK"),
            SeedField.trade("comment", "Comment", "TEXT", false),
            SeedField.trade("externalReference", "External Reference", "TEXT", false),
            SeedField.trade("settlementMethod", "Settlement Method", "TEXT", false),
            SeedField.trade("nettingSet", "Netting Set", "TEXT", false),
            SeedField.trade("regulatoryRegime", "Regulatory Regime", "TEXT", false));
    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        String tenantId = properties.getTenant().getId();
        boolean sampleCatalogue = properties.getSeed().isSampleCatalogue();
        Optional<String> marker = settings.find(tenantId, MARKER_KEY);
        if (marker.isEmpty()) {
            // a new database only receives the metadata the application depends on; the sample
            // catalogue is a deployment decision, so a fresh tenant starts without any product
            seedRequiredMetadata(tenantId);
            if (sampleCatalogue) {
                seedSampleDictionaries(tenantId);
                seedGroups(tenantId);
                seedCatalogue(tenantId);
            }
            settings.put(tenantId, MARKER_KEY, MARKER_VALUE, time.nowUtc());
            log.info("Seeded {} for tenant {}", sampleCatalogue
                    ? "the metadata and the sample catalogue" : "the metadata", tenantId);
            return;
        }
        // an existing database keeps its catalogue, but the values the application needs are restored
        ensureBuiltInSets(tenantId);
        ensureRequiredMeta(tenantId);
        if (MARKER_VALUE.equals(marker.get())) {
            return;
        }
        // an older database already carries the sample catalogue, so it is brought up to date even
        // when a fresh database would no longer seed one
        upgradeToCurrentVersion(tenantId, marker.get());
        settings.put(tenantId, MARKER_KEY, MARKER_VALUE, time.nowUtc());
    }

    /**
     * Creates what every tenant needs and nothing else: the system sets with their required values
     * and the built-in sets, whose values belong to the user and start empty.
     */
    private void seedRequiredMetadata(String tenantId) {
        ensureRequiredMeta(tenantId);
        ensureBuiltInSets(tenantId);
    }

    /**
     * Creates the built-in sets the user fills ({@link RequiredMeta#BUILT_IN_SETS}) when they are
     * missing. Their values are never touched: they start empty and belong to the user.
     */
    private void ensureBuiltInSets(String tenantId) {
        for (RequiredMeta.OwnedSetDef def : RequiredMeta.BUILT_IN_SETS) {
            if (metaRepository.set(tenantId, def.id()).isPresent()) {
                continue;
            }
            // like a set the user creates, a new built-in set is appended to the end of the sidebar
            int order = metaRepository.sets(tenantId).stream()
                    .mapToInt(MetaRepository.MetaSetRow::sortOrder).max().orElse(0) + 1;
            metaRepository.insertSet(tenantId, new MetaRepository.MetaSetRow(def.id(), def.name(), null,
                    def.description(), true, order, MetaSetType.VALUE.name()), time.nowUtc());
            log.info("Created built-in meta set {} for tenant {}", def.name(), tenantId);
        }
    }

    /**
     * Restores the meta values the application depends on ({@link RequiredMeta}) when they are
     * missing, so a fresh or manually trimmed database never misses a value type or role.
     *
     * <p>Existing entries are left untouched: their labels and order belong to the user.
     */
    private void ensureRequiredMeta(String tenantId) {
        for (RequiredMeta.SetDef def : RequiredMeta.SETS) {
            if (metaRepository.set(tenantId, def.id()).isEmpty()) {
                // a system set leads the sidebar, so it takes the next free position
                int setOrder = metaRepository.sets(tenantId).stream()
                        .mapToInt(MetaRepository.MetaSetRow::sortOrder).max().orElse(0) + 1;
                metaRepository.insertSet(tenantId, new MetaRepository.MetaSetRow(def.id(), def.name(), null,
                        def.description(), true, setOrder, MetaSetType.SYSTEM.name()), time.nowUtc());
                log.info("Created required meta set {} for tenant {}", def.name(), tenantId);
            }
            int order = metaRepository.items(tenantId, def.id()).size();
            for (RequiredMeta.ItemDef item : def.items()) {
                if (metaRepository.item(tenantId, def.id(), item.id()).isPresent()) {
                    continue;
                }
                order++;
                metaRepository.insertItem(tenantId, new MetaRepository.MetaItemRow(def.id(), item.id(),
                        item.label(), null, item.refSetId(), order, true, item.remark(), null, null, null),
                        time.nowUtc());
                log.info("Restored required meta value {} for tenant {}", item.label(), tenantId);
            }
        }
        ensureValueFormats(tenantId);
    }

    /**
     * Restores the predefined value formats ({@link RequiredMeta#VALUE_FORMATS}) in the read-only
     * format set, so a restored backup or a trimmed database always ends up with the formats the
     * parsers of {@code FieldFormats} understand.
     *
     * <p>The order is rewritten on every start: the list is a property of the code, and the first
     * format of a value type is the one its fields are read with, so the default has to lead.
     */
    private void ensureValueFormats(String tenantId) {
        int order = 0;
        for (RequiredMeta.FormatDef format : RequiredMeta.VALUE_FORMATS) {
            order++;
            var existing = metaRepository.item(tenantId, RequiredMeta.VALUE_FORMAT_SET_ID, format.id());
            if (existing.isEmpty()) {
                metaRepository.insertItem(tenantId, new MetaRepository.MetaItemRow(
                        RequiredMeta.VALUE_FORMAT_SET_ID, format.id(), format.label(), null, null, order, true,
                        format.remark(), format.spec(), null, null), time.nowUtc());
                continue;
            }
            if (existing.get().sortOrder() != order) {
                metaRepository.updateItemOrder(tenantId, RequiredMeta.VALUE_FORMAT_SET_ID, format.id(), order,
                        time.nowUtc());
            }
        }
    }

    /**
     * Brings an existing catalogue up to the current seed version without touching user data: the
     * field roles are collapsed to business/managed, the MW/CCSIRS template is replaced when the
     * catalogue still carries the v1 definition and the example business fields become required.
     */
    private void upgradeToCurrentVersion(String tenantId, String fromVersion) {
        ensureRoleItems(tenantId);
        if ("1".equals(fromVersion)) {
            replaceCcsirsFields(tenantId);
        }
        ensureSystemManagedFields(tenantId);
        ensureReportTimestampField(tenantId);
        applyColumnMatchingRules(tenantId);
        requireExampleBusinessFields(tenantId);
        log.info("Upgraded product definitions of tenant {} from seed version {}", tenantId, fromVersion);
    }

    /**
     * Seed version 7: a base field now caps the required flag of its derived copies, so the example
     * business fields of {@code MW/IRS} and {@code MW/OIS} are marked required to keep the strictness
     * the previous releases enforced on every derived product. Both the base definition and the
     * existing copies are aligned, and the schema hashes are recomputed because the flag is part of
     * the canonical definition.
     */
    private void requireExampleBusinessFields(String tenantId) {
        for (BaseProductCode code : List.of(BaseProductCode.IRS, BaseProductCode.OIS)) {
            findBase(tenantId, GROUP_MW, code.displayName()).ifPresent(base -> {
                LocalDateTime now = time.nowUtc();
                boolean changed = false;
                for (BaseFieldRow field : baseRepository.listFields(tenantId, base.id())) {
                    if (isManagedRole(field.roleId()) || field.required()) {
                        continue;
                    }
                    baseRepository.updateField(requireValue(field), now);
                    changed = true;
                }
                if (!changed) {
                    return;
                }
                ProductSchema schema = schemaMapper.toBaseSchema(base,
                        baseRepository.listFields(tenantId, base.id()), metaLookup.load(tenantId));
                baseRepository.updateSchemaHash(base.id(), schema.schemaHash(), now);
                for (ProductRow product : productRepository.listByBaseProduct(tenantId, base.id())) {
                    for (ProductFieldRow field : productRepository.listFields(tenantId, product.id())) {
                        if (isManagedRole(field.roleId()) || field.required()) {
                            continue;
                        }
                        productRepository.updateField(requireValue(field), now);
                    }
                    refreshSchemaHash(tenantId, product);
                }
                log.info("Required the example business fields of {}/{}", GROUP_MW, code);
            });
        }
    }

    /** Same base field with the required flag set. */
    private static BaseFieldRow requireValue(BaseFieldRow field) {
        return new BaseFieldRow(field.id(), field.tenantId(), field.baseProductId(), field.fieldKey(),
                field.header(), field.displayName(), field.aliases(), field.valueTypeId(), field.roleId(),
                field.tags(), true, field.businessKey(), field.keyFlag(), field.sortOrder(), field.remark(),
                field.formatHint(), field.clonePattern(), field.validationExpr());
    }

    /** Same product field with the required flag set. */
    private static ProductFieldRow requireValue(ProductFieldRow field) {
        return new ProductFieldRow(field.id(), field.tenantId(), field.productId(), field.baseFieldId(),
                field.fieldKey(), field.header(), field.displayName(), field.aliases(),
                field.valueTypeId(), field.roleId(), field.tags(), true, field.businessKey(),
                field.keyFlag(), field.sortOrder(), field.remark(), field.formatHint(),
                field.clonePattern(), field.validationExpr());
    }

    /**
     * Adds the reporting timestamp to the MW/IRS template of an existing catalogue. The column is the
     * first business column, so every field from that position on moves one place to the right.
     */
    private void ensureReportTimestampField(String tenantId) {
        findBase(tenantId, GROUP_MW, BaseProductCode.IRS.displayName())
                .ifPresent(base -> {
                    List<BaseFieldRow> existing = baseRepository.listFields(tenantId, base.id());
                    if (hasHeader(existing.stream().map(BaseFieldRow::header).toList(),
                            REPORT_TIMESTAMP_FIELD.header())) {
                        return;
                    }
                    LocalDateTime now = time.nowUtc();
                    int position = leadingManagedCount(existing) + 1;
                    for (BaseFieldRow field : existing) {
                        if (field.sortOrder() >= position) {
                            baseRepository.updateFieldOrder(field.id(), field.sortOrder() + 1, now);
                        }
                    }
                    BaseFieldRow inserted = writeSingleField(tenantId, base.id(), REPORT_TIMESTAMP_FIELD,
                            position);
                    ProductSchema schema = schemaMapper.toBaseSchema(base,
                            baseRepository.listFields(tenantId, base.id()), metaLookup.load(tenantId));
                    baseRepository.updateSchemaHash(base.id(), schema.schemaHash(), now);
                    for (ProductRow product : productRepository.listByBaseProduct(tenantId, base.id())) {
                        List<ProductFieldRow> fields = productRepository.listFields(tenantId, product.id());
                        if (hasHeader(fields.stream().map(ProductFieldRow::header).toList(),
                                REPORT_TIMESTAMP_FIELD.header())) {
                            continue;
                        }
                        for (ProductFieldRow field : fields) {
                            if (field.sortOrder() >= position) {
                                productRepository.updateFieldOrder(field.id(), field.sortOrder() + 1, now);
                            }
                        }
                        insertProductField(tenantId, product.id(), inserted, position);
                        refreshSchemaHash(tenantId, product);
                    }
                    log.info("Added the {} column to {}/{}", REPORT_TIMESTAMP_FIELD.header(),
                            GROUP_MW, base.name());
                });
    }

    /** Number of managed columns declared before the first business column. */
    private static int leadingManagedCount(List<BaseFieldRow> fields) {
        int count = 0;
        for (BaseFieldRow field : fields) {
            if (!isManagedRole(field.roleId())) {
                break;
            }
            count++;
        }
        return count;
    }

    /** Writes one seed field of a base product at the given position. */
    private BaseFieldRow writeSingleField(String tenantId, String baseProductId, SeedField field, int order) {
        String valueTypeId = seedValueTypeId(field.valueTypeCode());
        BaseFieldRow row = new BaseFieldRow(Ids.newId(), tenantId, baseProductId, field.key(), field.header(),
                field.header(), field.aliases(), valueTypeId,
                seedRoleId(field.roleCode()), tagIds(tenantId, field.tags()),
                field.required(), true, field.keyFlag(), order, null, seedFormat(valueTypeId), "", null);
        baseRepository.insertField(row);
        return row;
    }

    /** Copies one base field into a derived product; the required flag follows the base definition. */
    private void insertProductField(String tenantId, String productId, BaseFieldRow baseField, int order) {
        productRepository.insertField(new ProductFieldRow(Ids.newId(), tenantId, productId, baseField.id(),
                baseField.fieldKey(), baseField.header(), baseField.displayName(), baseField.aliases(),
                baseField.valueTypeId(), baseField.roleId(), baseField.tags(),
                baseField.required(), baseField.businessKey(),
                baseField.keyFlag(), order, baseField.remark(), baseField.formatHint(),
                baseField.clonePattern(), baseField.validationExpr()), time.nowUtc());
    }

    /**
     * Adds the two system managed columns to the IRS/OIS base products of an existing catalogue so
     * those columns are declared, just like the CCSIRS template does. Derived products inherit them.
     */
    private void ensureSystemManagedFields(String tenantId) {
        for (BaseProductCode code : List.of(BaseProductCode.IRS, BaseProductCode.OIS)) {
            findBase(tenantId, GROUP_MW, code.displayName()).ifPresent(base -> {
                List<BaseFieldRow> existing = baseRepository.listFields(tenantId, base.id());
                if (hasHeader(existing.stream().map(BaseFieldRow::header).toList(),
                        SYSTEM_MANAGED_FIELDS.get(0).header())) {
                    return;
                }
                LocalDateTime now = time.nowUtc();
                for (BaseFieldRow field : existing) {
                    baseRepository.updateFieldOrder(field.id(), field.sortOrder() + SYSTEM_MANAGED_FIELDS.size(),
                            now);
                }
                List<BaseFieldRow> inserted = writeLeadingManagedFields(tenantId, base.id());
                ProductSchema schema = schemaMapper.toBaseSchema(base,
                        baseRepository.listFields(tenantId, base.id()), metaLookup.load(tenantId));
                baseRepository.updateSchemaHash(base.id(), schema.schemaHash(), now);
                for (ProductRow product : productRepository.listByBaseProduct(tenantId, base.id())) {
                    List<ProductFieldRow> fields = productRepository.listFields(tenantId, product.id());
                    if (hasHeader(fields.stream().map(ProductFieldRow::header).toList(),
                            SYSTEM_MANAGED_FIELDS.get(0).header())) {
                        continue;
                    }
                    for (ProductFieldRow field : fields) {
                        productRepository.updateFieldOrder(field.id(),
                                field.sortOrder() + SYSTEM_MANAGED_FIELDS.size(), now);
                    }
                    copyLeadingManagedFields(tenantId, product.id(), inserted);
                    refreshSchemaHash(tenantId, product);
                }
                log.info("Added {} system managed columns to {}/{}", SYSTEM_MANAGED_FIELDS.size(),
                        GROUP_MW, base.name());
            });
        }
    }

    private static boolean hasHeader(List<String> headers, String header) {
        return headers.stream().anyMatch(value -> ColumnNames.same(value, header));
    }

    /** Writes the system managed columns as the first fields of a base product. */
    private List<BaseFieldRow> writeLeadingManagedFields(String tenantId, String baseProductId) {
        int order = 0;
        List<BaseFieldRow> inserted = new ArrayList<>();
        for (SeedField field : SYSTEM_MANAGED_FIELDS) {
            order++;
            String valueTypeId = seedValueTypeId(field.valueTypeCode());
            BaseFieldRow row = new BaseFieldRow(Ids.newId(), tenantId, baseProductId, field.key(), field.header(),
                    field.header(), field.aliases(), valueTypeId,
                    seedRoleId(field.roleCode()), tagIds(tenantId, field.tags()),
                    field.required(), true, field.keyFlag(), order, null, seedFormat(valueTypeId), "", null);
            baseRepository.insertField(row);
            inserted.add(row);
        }
        return inserted;
    }

    /** Copies the given base fields as the first fields of a derived product. */
    private void copyLeadingManagedFields(String tenantId, String productId, List<BaseFieldRow> baseFields) {
        LocalDateTime now = time.nowUtc();
        int order = 0;
        for (BaseFieldRow field : baseFields) {
            order++;
            productRepository.insertField(new ProductFieldRow(Ids.newId(), tenantId, productId, field.id(),
                    field.fieldKey(), field.header(), field.displayName(), field.aliases(),
                    field.valueTypeId(), field.roleId(), field.tags(), field.required(),
                    field.businessKey(), field.keyFlag(), order, field.remark(), field.formatHint(),
                    field.clonePattern(), field.validationExpr()), now);
        }
    }

    /**
     * Aligns existing products with the column matching rules: standard products declare duplicated
     * column names on purpose and therefore use strict matching, every other product keeps a single
     * column per name.
     */
    private void applyColumnMatchingRules(String tenantId) {
        for (ProductRow product : productRepository.listAll(tenantId)) {
            if (!"ACTIVE".equals(product.status())) {
                continue;
            }
            List<ProductFieldRow> fields = productRepository.listFields(tenantId, product.id());
            boolean standard = product.name() != null && product.name().contains(STANDARD_NAME);
            List<ProductFieldRow> duplicates = dropDuplicateTradeColumns(fields);
            boolean strict = standard && !duplicates.isEmpty();
            if (!standard && !duplicates.isEmpty()) {
                for (ProductFieldRow field : duplicates) {
                    productRepository.deleteField(field.id());
                }
            }
            if (strict != product.strictMatch()) {
                productRepository.update(product.id(), product.name(), product.nickName(),
                        product.description(), strict, time.nowUtc());
            }
            refreshSchemaHash(tenantId, product);
        }
        ensureDraftProduct(tenantId);
    }

    /** Creates the invalid starter product when the catalogue does not carry it yet. */
    private void ensureDraftProduct(String tenantId) {
        findBase(tenantId, GROUP_MW, BaseProductCode.IRS.displayName())
                .ifPresent(base -> {
                    if (productRepository.findByName(tenantId, base.id(), DRAFT_PRODUCT_NAME).isPresent()) {
                        return;
                    }
                    insertDraftProduct(tenantId, base);
                    log.info("Created invalid starter product {}", DRAFT_PRODUCT_NAME);
                });
    }

    /** Fields that repeat a column name of an earlier field, ignoring managed columns. */
    private static List<ProductFieldRow> dropDuplicateTradeColumns(List<ProductFieldRow> fields) {
        Set<String> seen = new LinkedHashSet<>();
        List<ProductFieldRow> duplicated = new ArrayList<>();
        for (ProductFieldRow field : fields) {
            if (isManagedRole(field.roleId())) {
                continue;
            }
            if (!seen.add(ColumnNames.key(field.header()))) {
                duplicated.add(field);
            }
        }
        return duplicated;
    }

    private static boolean hasDuplicateBaseColumns(List<BaseFieldRow> fields) {
        Set<String> seen = new LinkedHashSet<>();
        for (BaseFieldRow field : fields) {
            if (isManagedRole(field.roleId())) {
                continue;
            }
            if (!seen.add(ColumnNames.key(field.header()))) {
                return true;
            }
        }
        return false;
    }

    /** Recomputes and stores the schema hash of a product definition. */
    private void refreshSchemaHash(String tenantId, ProductRow product) {
        ProductSchema schema = schemaMapper.toSchema(product,
                productRepository.listFields(tenantId, product.id()), metaLookup.load(tenantId));
        productRepository.updateSchemaHash(product.id(), schema.schemaHash(), time.nowUtc());
    }

    /** Collapses TRADE/KEY into BUSINESS and keeps MANAGED, matching the current role set. */
    private void ensureRoleItems(String tenantId) {
        upsertRoleItem(tenantId, RequiredMeta.BUSINESS_ID, "BUSINESS", 1);
        upsertRoleItem(tenantId, RequiredMeta.MANAGED_ID, "MANAGED", 2);
    }

    private void upsertRoleItem(String tenantId, String id, String label, int sortOrder) {
        if (metaRepository.item(tenantId, RequiredMeta.FIELD_ROLE_SET_ID, id).isPresent()) {
            metaRepository.updateItem(tenantId, RequiredMeta.FIELD_ROLE_SET_ID, id, label, null, null,
                    sortOrder, true, null, null, null, null, time.nowUtc());
            return;
        }
        metaRepository.insertItem(tenantId, new MetaRepository.MetaItemRow(RequiredMeta.FIELD_ROLE_SET_ID, id,
                label, null, null, sortOrder, true, null, null, null, null), time.nowUtc());
    }

    private void replaceCcsirsFields(String tenantId) {
        findBase(tenantId, GROUP_MW, BaseProductCode.CCSIRS.displayName())
                .ifPresent(base -> {
                    List<BaseFieldRow> existing = baseRepository.listFields(tenantId, base.id());
                    if (existing.size() == CCSIRS_FIELDS.size()) {
                        return;
                    }
                    for (BaseFieldRow field : existing) {
                        baseRepository.deleteField(field.id());
                    }
                    writeBaseFields(tenantId, base.id(), CCSIRS_FIELDS);
                    ProductSchema schema = schemaMapper.toBaseSchema(base,
                            baseRepository.listFields(tenantId, base.id()), metaLookup.load(tenantId));
                    baseRepository.updateSchemaHash(base.id(), schema.schemaHash(), time.nowUtc());
                    for (ProductRow product : productRepository.listByBaseProduct(tenantId, base.id())) {
                        for (ProductFieldRow field : productRepository.listFields(tenantId, product.id())) {
                            productRepository.deleteField(field.id());
                        }
                        copyBaseFields(tenantId, product.id(), baseRepository.listFields(tenantId, base.id()));
                        ProductSchema productSchema = schemaMapper.toSchema(product,
                                productRepository.listFields(tenantId, product.id()),
                                metaLookup.load(tenantId));
                        productRepository.updateSchemaHash(product.id(), productSchema.schemaHash(),
                                time.nowUtc());
                    }
                    log.info("Replaced MW/CCSIRS with {} predefined fields", CCSIRS_FIELDS.size());
                });
    }

    private void writeBaseFields(String tenantId, String baseProductId, List<SeedField> fields) {
        LocalDateTime now = time.nowUtc();
        int order = 0;
        for (SeedField field : fields) {
            order++;
            String valueTypeId = seedValueTypeId(field.valueTypeCode());
            baseRepository.insertField(new BaseFieldRow(Ids.newId(), tenantId, baseProductId, field.key(),
                    field.header(), field.header(), field.aliases(), valueTypeId,
                    seedRoleId(field.roleCode()), tagIds(tenantId, field.tags()), field.required(), true,
                    field.keyFlag(), order, null, seedFormat(valueTypeId), "", null));
        }
        log.debug("Wrote {} fields for base product {}", order, baseProductId);
    }

    private void copyBaseFields(String tenantId, String productId, List<BaseFieldRow> baseFields) {
        LocalDateTime now = time.nowUtc();
        int order = 0;
        for (BaseFieldRow field : baseFields) {
            order++;
            productRepository.insertField(new ProductFieldRow(Ids.newId(), tenantId, productId, field.id(),
                    field.fieldKey(), field.header(), field.displayName(), field.aliases(),
                    field.valueTypeId(), field.roleId(), field.tags(), field.required(),
                    field.businessKey(), field.keyFlag(), order, field.remark(), field.formatHint(),
                    field.clonePattern(), field.validationExpr()), now);
        }
    }

    /**
     * Creates the product groups the starter catalogue uses. They are ordinary values of the built-in
     * group dictionary, so a tenant that already maintains its own grouping keeps it.
     */
    private void seedGroups(String tenantId) {
        int order = metaRepository.items(tenantId, RequiredMeta.BASE_PRODUCT_GROUP_SET_ID).size();
        for (String name : List.of(GROUP_MW, GROUP_CFETS)) {
            if (groupId(tenantId, name).isPresent()) {
                continue;
            }
            order++;
            metaRepository.insertItem(tenantId, new MetaRepository.MetaItemRow(
                    RequiredMeta.BASE_PRODUCT_GROUP_SET_ID, Ids.newId(), name, null, null, order, true,
                    null, null, null, null), time.nowUtc());
        }
    }

    /**
     * Id of a starter product group, resolved through the group dictionary of the tenant: the groups
     * are ordinary values, so a tenant may have renamed them.
     */
    private Optional<String> groupId(String tenantId, String name) {
        return metaRepository.items(tenantId, RequiredMeta.BASE_PRODUCT_GROUP_SET_ID).stream()
                .filter(item -> item.label().equalsIgnoreCase(name))
                .map(MetaRepository.MetaItemRow::id)
                .findFirst();
    }

    /** Base product of a starter group, empty when the group or the base product is gone. */
    private Optional<BaseProductRow> findBase(String tenantId, String groupName, String baseName) {
        return groupId(tenantId, groupName)
                .flatMap(id -> baseRepository.findByName(tenantId, id, baseName));
    }

    /**
     * Creates the two sample dictionaries the templates refer to. They are ordinary values the user
     * may rename, extend or delete, so they are only created together with the sample catalogue.
     */
    private void seedSampleDictionaries(String tenantId) {
        LocalDateTime now = time.nowUtc();
        if (metaRepository.set(tenantId, RequiredMeta.FIELD_TAG_SET_ID).isEmpty()) {
            seedSet(tenantId, new MetaRepository.MetaSetRow(RequiredMeta.FIELD_TAG_SET_ID, FIELD_TAG_NAME, null,
                    "用于分类与检索的标签", false, 3, "VALUE"), now,
                    List.of(
                            item(Ids.newId(), "清算"),
                            item(Ids.newId(), "报文"),
                            item(Ids.newId(), "风险"),
                            item(Ids.newId(), "核对")));
        }
        if (metaRepository.setByName(tenantId, CONV_METHOD_SET_NAME).isEmpty()) {
            seedSet(tenantId, new MetaRepository.MetaSetRow(Ids.newId(), CONV_METHOD_SET_NAME, null,
                    "业务日调整方式示例枚举", false, 4, "VALUE"), now, List.of(
                    item(Ids.newId(), "Modified Following"),
                    item(Ids.newId(), "Flowing"),
                    item(Ids.newId(), "Preceding")));
        }
    }

    private MetaRepository.MetaItemRow item(String id, String label) {
        return item(id, label, null);
    }

    private MetaRepository.MetaItemRow item(String id, String label, String remark) {
        return new MetaRepository.MetaItemRow(null, id, label, null, null, 0, true, remark, null, null, null);
    }

    private void seedSet(String tenantId, MetaRepository.MetaSetRow set, LocalDateTime now,
            List<MetaRepository.MetaItemRow> items) {
        metaRepository.insertSet(tenantId, set, now);
        int order = 0;
        for (MetaRepository.MetaItemRow item : items) {
            order++;
            String refSetId = item.refSetId() == null ? null
                    : metaRepository.setByName(tenantId, item.refSetId()).map(MetaRepository.MetaSetRow::id)
                            .orElse(null);
            metaRepository.insertItem(tenantId, new MetaRepository.MetaItemRow(set.id(),
                    item.id(), item.label(), null, refSetId, order, true, item.remark(), item.content(),
                    item.ruleType(), item.severity()), now);
        }
    }

    /** Id of a seed value type key; unknown keys fall back to text. */
    private static String seedValueTypeId(String key) {
        String normalized = key == null ? "" : key.trim().toUpperCase(java.util.Locale.ROOT);
        return switch (normalized) {
            case "INTEGER" -> RequiredMeta.INTEGER_ID;
            case "DECIMAL" -> RequiredMeta.DECIMAL_ID;
            case "DATE" -> RequiredMeta.DATE_ID;
            case "TIME" -> RequiredMeta.TIME_ID;
            case "DATETIME" -> RequiredMeta.DATETIME_ID;
            case "BOOLEAN" -> RequiredMeta.BOOLEAN_ID;
            default -> RequiredMeta.TEXT_ID;
        };
    }

    /** Format a seeded field starts with: the default of its value type, none for text. */
    private static String seedFormat(String valueTypeId) {
        return RequiredMeta.valueTypeKind(valueTypeId).map(FieldFormats::defaultSpec).orElse("");
    }

    private String requireGroupId(String tenantId, String name) {
        return groupId(tenantId, name)
                .orElseThrow(() -> new IllegalStateException("Product group " + name + " is missing"));
    }

    /** Id of a seed role key. */
    private static String seedRoleId(String key) {
        return "MANAGED".equalsIgnoreCase(key == null ? "" : key.trim())
                ? RequiredMeta.MANAGED_ID : RequiredMeta.BUSINESS_ID;
    }

    /** Stored ids of the seeded tag keys, resolved through the tag dictionary of the tenant. */
    private List<String> tagIds(String tenantId, List<String> keys) {
        if (keys == null || keys.isEmpty()) {
            return List.of();
        }
        Map<String, String> byLabel = new LinkedHashMap<>();
        metaRepository.setByName(tenantId, FIELD_TAG_NAME).ifPresent(set -> metaRepository
                .items(tenantId, set.id()).forEach(item -> byLabel.put(item.label(), item.id())));
        List<String> ids = new ArrayList<>();
        for (String key : keys) {
            String id = byLabel.get(SEED_TAG_LABELS.getOrDefault(key, key));
            if (id != null) {
                ids.add(id);
            }
        }
        return ids;
    }

    private void seedCatalogue(String tenantId) {
        String mwGroup = requireGroupId(tenantId, GROUP_MW);
        String cfetsGroup = requireGroupId(tenantId, GROUP_CFETS);
        List<BaseProductRow> mwBases = new ArrayList<>();
        int order = 0;
        for (BaseProductCode code : BaseProductCode.all()) {
            order++;
            List<SeedField> fields = switch (code) {
                case IRS -> IRS_FIELDS;
                case OIS -> OIS_FIELDS;
                case CCSIRS -> CCSIRS_FIELDS;
                default -> List.of();
            };
            mwBases.add(insertBase(tenantId, mwGroup, code, order, fields));
        }

        insertBase(tenantId, cfetsGroup, BaseProductCode.IRS, 1, List.of());
        insertBase(tenantId, cfetsGroup, BaseProductCode.NDS, 2, List.of());
        insertBase(tenantId, cfetsGroup, BaseProductCode.CNYNDS, 3, List.of());

        for (BaseProductRow base : mwBases) {
            switch (base.name()) {
                case "Interest Rate Swap" -> {
                    insertProduct(tenantId, base, "IRS Standard", "Full IRS field set", Set.of());
                    insertProduct(tenantId, base, "IRS Simple",
                            "Derived from IRS, drops reporting and portfolio fields",
                            Set.of("upi", "reportingParty", "portfolio", "usPerson", "novationDate",
                                    "counterparty"));
                    insertDraftProduct(tenantId, base);
                }
                case "Overnight Index Swap" ->
                        insertProduct(tenantId, base, "OIS Standard", "Full OIS field set", Set.of());
                case "Cross Currency Swap" -> insertProduct(tenantId, base, "CCSIRS Standard",
                        "Full CCSIRS field set", Set.of());
                default -> {
                    // no starter product for the remaining base products
                }
            }
        }
    }

    private BaseProductRow insertBase(String tenantId, String groupId, BaseProductCode code, int sortOrder,
            List<SeedField> fields) {
        LocalDateTime now = time.nowUtc();
        BaseProductRow row = new BaseProductRow(Ids.newId(), tenantId, groupId,
                ProductDefinitionService.FIELD_MODE_INHERIT, code.displayName(),
                null, null, "ACTIVE", sortOrder, null, now, now);
        baseRepository.insert(row);
        int order = 0;
        for (SeedField field : fields) {
            order++;
            String valueTypeId = seedValueTypeId(field.valueTypeCode());
            baseRepository.insertField(new BaseFieldRow(Ids.newId(), tenantId, row.id(), field.key(),
                    field.header(), field.header(), field.aliases(), valueTypeId,
                    seedRoleId(field.roleCode()), tagIds(tenantId, field.tags()), field.required(), true,
                    field.keyFlag(), order, null, seedFormat(valueTypeId), "", null));
        }
        ProductSchema schema = schemaMapper.toBaseSchema(row,
                baseRepository.listFields(tenantId, row.id()), metaLookup.load(tenantId));
        baseRepository.updateSchemaHash(row.id(), schema.schemaHash(), now);
        return baseRepository.findById(tenantId, row.id()).orElseThrow();
    }

    private void insertProduct(String tenantId, BaseProductRow base, String name,
            String description, Set<String> excludedFieldKeys) {
        List<BaseFieldRow> source = selectProductFields(tenantId, base, excludedFieldKeys, name);
        boolean strict = name.contains(STANDARD_NAME) && hasDuplicateBaseColumns(source);
        insertProductRow(tenantId, base, name, null, description, source, strict);
    }

    /** Starter product that keeps duplicated column names and therefore stays invalid on purpose. */
    private void insertDraftProduct(String tenantId, BaseProductRow base) {
        List<BaseFieldRow> source = new ArrayList<>(baseRepository.listFields(tenantId, base.id()));
        insertProductRow(tenantId, base, DRAFT_PRODUCT_NAME, null,
                "Non strict product that keeps duplicated column names, used to verify the invalid state",
                source, false);
    }

    /**
     * Picks the base fields inherited by a new product. A standard product keeps every column,
     * duplicates included, because strict matching tells them apart; any other product keeps a
     * single column per name.
     */
    private List<BaseFieldRow> selectProductFields(String tenantId, BaseProductRow base,
            Set<String> excludedFieldKeys, String name) {
        boolean standard = name.contains(STANDARD_NAME);
        Set<String> seen = new LinkedHashSet<>();
        List<BaseFieldRow> selected = new ArrayList<>();
        for (BaseFieldRow field : baseRepository.listFields(tenantId, base.id())) {
            if (excludedFieldKeys.contains(field.fieldKey())) {
                continue;
            }
            boolean managed = isManagedRole(field.roleId());
            boolean firstWithName = seen.add(ColumnNames.key(field.header()));
            if (managed || firstWithName || standard) {
                selected.add(field);
            }
        }
        return selected;
    }

    private void insertProductRow(String tenantId, BaseProductRow base, String name, String nickName,
            String description, List<BaseFieldRow> fields, boolean strictMatch) {
        LocalDateTime now = time.nowUtc();
        ProductRow product = new ProductRow(Ids.newId(), tenantId, base.id(),
                name, nickName, description, "ACTIVE", strictMatch, null, now, now);
        productRepository.insert(product);
        int order = 0;
        for (BaseFieldRow field : fields) {
            order++;
            productRepository.insertField(new ProductFieldRow(Ids.newId(), tenantId, product.id(), field.id(),
                    field.fieldKey(), field.header(), field.displayName(), field.aliases(),
                    field.valueTypeId(), field.roleId(), field.tags(), field.required(),
                    field.businessKey(), field.keyFlag(), order, field.remark(), field.formatHint(),
                    field.clonePattern(), field.validationExpr()), now);
        }
        refreshSchemaHash(tenantId, product);
    }
}
