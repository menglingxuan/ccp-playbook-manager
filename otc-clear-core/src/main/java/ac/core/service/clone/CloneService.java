package ac.core.service.clone;

import ac.core.common.ApiException;
import ac.core.common.Ids;
import ac.core.common.JsonSupport;
import ac.core.common.TimeProvider;
import ac.core.config.AppProperties;
import ac.core.persistence.ImportBatchRepository;
import ac.core.persistence.ImportBatchRow;
import ac.core.persistence.ImportTaskRepository;
import ac.core.persistence.TestCaseRecord;
import ac.core.persistence.TestCaseRepository;
import ac.core.service.cases.CaseJsonCodec;
import ac.core.service.cases.CaseService;
import ac.core.service.product.ProductCatalog;
import ac.domain.casefile.TestCaseIdSource;
import ac.domain.clone.NamingTemplate;
import ac.domain.product.FieldCodec;
import ac.domain.product.FieldDef;
import ac.domain.product.ProductSchema;
import ac.domain.casefile.CellTexts;
import ac.domain.casefile.Formulas;
import ac.domain.casefile.RecordIdGenerator;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Copies selected cases into a new batch and rewrites the key fields. */
@Slf4j
@Service
public class CloneService {

    private static final int MAX_TOTAL_ROWS = 2000;
    private static final int INSERT_CHUNK = 500;

    private final CaseService caseService;
    private final TestCaseRepository caseRepository;
    private final ImportBatchRepository batchRepository;
    private final ImportTaskRepository taskRepository;
    private final ProductCatalog products;
    private final CaseJsonCodec codec;
    private final JsonSupport json;
    private final TimeProvider time;
    private final AppProperties properties;

    public CloneService(CaseService caseService, TestCaseRepository caseRepository,
            ImportBatchRepository batchRepository, ImportTaskRepository taskRepository,
            ProductCatalog products, CaseJsonCodec codec, JsonSupport json, TimeProvider time, AppProperties properties) {
        this.caseService = caseService;
        this.caseRepository = caseRepository;
        this.batchRepository = batchRepository;
        this.taskRepository = taskRepository;
        this.products = products;
        this.codec = codec;
        this.json = json;
        this.time = time;
        this.properties = properties;
    }

    public ClonePreview preview(String tenantId, CloneRequest request) {
        Plan plan = plan(tenantId, request);
        List<ClonePreview.PlannedRow> sample = plan.rows().stream().limit(5)
                .map(row -> new ClonePreview.PlannedRow(row.source().id(), row.source().testCaseId(),
                        row.testCaseId(), row.data().get(plan.schema().uniqueField().key()) == null
                                ? null
                                : FieldCodec.canonical(plan.schema().uniqueField(),
                                        row.data().get(plan.schema().uniqueField().key())),
                        row.originalRecordId()))
                .toList();
        return new ClonePreview(plan.schema().id(), plan.sourceCount(), request.copies(),
                plan.rows().size(), sample, plan.conflicts());
    }

    @Transactional
    public CloneResult execute(String tenantId, CloneRequest request) {
        Plan plan = plan(tenantId, request);
        if (!plan.conflicts().isEmpty()) {
            throw new ApiException(ac.core.common.ErrorCode.CONFLICT,
                    "Duplicate key values would be created",
                    Map.of("conflicts", plan.conflicts()));
        }
        LocalDateTime now = time.nowUtc();
        String batchId = Ids.newId();
        // the clone belongs to the same task as its parent, so the task lists both batches
        String taskId = batchRepository.find(tenantId, plan.parentBatchId())
                .map(ImportBatchRow::taskId)
                .orElse(null);
        ImportBatchRow batch = new ImportBatchRow(batchId, tenantId, taskId,
                batchRepository.nextDefaultName(tenantId, taskId), null, "CLONE", plan.parentBatchId(),
                plan.schema().id(), plan.schema().name(), "clone-" + plan.schema().name(), null, "CLONE",
                null, 0, 0, 0, null, null,
                plan.schema().schemaHash(), "ACTIVE", plan.rows().size(), 0, request.note(), false, false, null,
                "system", now, now, null);
        batchRepository.insert(batch);
        taskRepository.adjustBatchCount(tenantId, taskId, 1);

        List<TestCaseRecord> records = new ArrayList<>(plan.rows().size());
        int rowNo = 0;
        for (PlannedRow row : plan.rows()) {
            rowNo++;
            TestCaseRecord source = row.source();
            records.add(new TestCaseRecord(Ids.newId(), tenantId, batchId, plan.schema().id(),
                plan.schema().name(), "CLONE",
                    rowNo, source.sourceRow(), row.testCaseId(), TestCaseIdSource.CLONE.name(),
                    row.originalRecordId(), row.businessRecordId(), row.coreBusinessRecordId(), row.keyValue(),
                    codec.dataJson(plan.schema(), row.data()),
                    source.managedJson(), codec.rawJson(row.texts()), source.formulaJson(),
                    source.extrasJson(),
                    source.formulaCount(), buildSearchText(plan.schema(), row), "ACTIVE", 0, source.id(), now,
                    now));
        }
        for (int start = 0; start < records.size(); start += INSERT_CHUNK) {
            caseRepository.insertAll(records.subList(start, Math.min(records.size(), start + INSERT_CHUNK)));
        }

        return new CloneResult(batchId, records.size());
    }

    private Plan plan(String tenantId, CloneRequest request) {
        if (request.caseIds().isEmpty()) {
            throw ApiException.invalid("Select at least one case to clone");
        }
        int maxCopies = properties.getLimits().getMaxCloneCount();
        if (request.copies() < 1 || request.copies() > maxCopies) {
            throw ApiException.invalid("Copies must be between 1 and " + maxCopies);
        }
        if ((long) request.caseIds().size() * request.copies() > MAX_TOTAL_ROWS) {
            throw ApiException.limit("A single clone run is limited to " + MAX_TOTAL_ROWS + " rows");
        }

        List<TestCaseRecord> sources = caseService.requireAll(tenantId, request.caseIds());
        Set<String> productIds = new LinkedHashSet<>();
        sources.forEach(source -> productIds.add(source.productId()));
        if (productIds.size() != 1) {
            throw ApiException.invalid("Selected cases must belong to the same product");
        }
        ProductSchema schema = products.require(tenantId, productIds.iterator().next());
        FieldDef keyField = schema.uniqueField();
        if (keyField == null) {
            throw ApiException.invalid("Product " + schema.name() + " has no unique field to rewrite");
        }

        String template = resolveTemplate(request.template(), keyField);
        NamingTemplate.validate(template);
        String uuid = Ids.newId().replace("-", "");
        LocalDate today = LocalDate.now(TimeProvider.DISPLAY_ZONE);

        String parentBatchId = sources.stream().map(TestCaseRecord::batchId).distinct().count() == 1
                ? sources.get(0).batchId() : null;

        List<PlannedRow> rows = new ArrayList<>(sources.size() * request.copies());
        Set<String> plannedKeys = new HashSet<>();
        for (TestCaseRecord source : sources) {
            CellTexts sourceTexts = codec.texts(source);
            Map<String, Object> baseData = new LinkedHashMap<>();
            json.toMap(source.dataJson()).forEach((key, value) -> {
                FieldDef field = schema.byKey().get(key);
                if (field != null && field.type().normalized() && value != null) {
                    baseData.put(key, value);
                }
            });
            String baseKeyText = sourceTexts.trade(keyField.key()) == null
                    ? "" : sourceTexts.trade(keyField.key());
            for (int sequence = 1; sequence <= request.copies(); sequence++) {
                NamingTemplate.Context context = new NamingTemplate.Context(baseKeyText, sequence, uuid, today,
                        batchIdOf(source));
                String newKey = NamingTemplate.render(template, context);
                Map<String, Object> data = new LinkedHashMap<>(baseData);
                if (keyField.type().normalized()) {
                    data.put(keyField.key(), newKey);
                }
                String testCaseId = NamingTemplate.render(template,
                        new NamingTemplate.Context(source.testCaseId(), sequence, uuid, today, "clone"));
                String originalRecordId = RecordIdGenerator.cloneOriginalId(source.originalRecordId(), sequence,
                        properties.getIds().getHashLength());
                Map<String, String> formulas = codec.tradeFormulas(source.formulaJson());
                Map<String, String> rawData = new LinkedHashMap<>(sourceTexts.data());
                rawData.put(keyField.key(), newKey);
                CellTexts texts = new CellTexts(rawData,
                        new LinkedHashMap<>(sourceTexts.managed()));
                Map<String, String> hashFormulas = properties.getIds().isNormalizeFormulaRefs()
                        ? Formulas.normalized(formulas) : formulas;
                String businessRecordId = RecordIdGenerator.businessId(schema, texts, hashFormulas,
                        properties.getIds().getHashLength());
                String coreBusinessRecordId = RecordIdGenerator.coreBusinessId(schema, texts, hashFormulas,
                        properties.getIds().getHashLength());
                rows.add(new PlannedRow(source, data, texts, testCaseId, originalRecordId, businessRecordId,
                        coreBusinessRecordId, newKey));
                plannedKeys.add(newKey);
            }
        }

        List<String> conflicts = new ArrayList<>();
        String keyLabel = "Key field '" + keyField.header() + "'";
        List<String> existing = caseRepository.existingKeys(tenantId, schema.id(), plannedKeys);
        existing.stream().limit(20)
                .forEach(key -> conflicts.add(keyLabel + " value '" + key + "' already exists"));
        if (plannedKeys.size() < rows.size()) {
            Set<String> seen = new HashSet<>();
            for (PlannedRow row : rows) {
                if (!seen.add(row.keyValue())) {
                    conflicts.add("Generated value '" + row.keyValue() + "' of " + keyLabel
                            + " appears more than once, use a template with {seq} or {uuid}");
                    break;
                }
            }
        }
        return new Plan(schema, parentBatchId, sources.size(), rows, conflicts);
    }

    private String batchIdOf(TestCaseRecord source) {
        return Ids.shortId(source.batchId());
    }

    private static String resolveTemplate(String requested, FieldDef keyField) {
        if (requested != null && !requested.isBlank()) {
            return requested.trim();
        }
        if (keyField.clonePattern() != null && !keyField.clonePattern().isBlank()) {
            return keyField.clonePattern();
        }
        return "{base}-{seq:02}";
    }

    private String buildSearchText(ProductSchema schema, PlannedRow row) {
        StringBuilder sb = new StringBuilder();
        append(sb, row.keyValue());
        row.texts().data().values().forEach(value -> append(sb, value));
        row.texts().managed().values().forEach(value -> append(sb, value));
        return sb.toString();
    }

    private static void append(StringBuilder sb, String value) {
        if (value == null || value.isBlank()) {
            return;
        }
        if (sb.length() > 0) {
            sb.append(' ');
        }
        sb.append(value);
    }

    private record PlannedRow(TestCaseRecord source, Map<String, Object> data, CellTexts texts,
            String testCaseId, String originalRecordId, String businessRecordId, String coreBusinessRecordId,
            String keyValue) {
    }

    private record Plan(ProductSchema schema, String parentBatchId, int sourceCount, List<PlannedRow> rows,
            List<String> conflicts) {
    }
}
