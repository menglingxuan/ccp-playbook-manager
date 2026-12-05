package ac.core.service.product;

import ac.core.common.TimeProvider;
import ac.core.config.AppProperties;
import ac.core.persistence.MetaRepository;
import ac.core.persistence.SettingRepository;
import ac.core.service.meta.MetaSetType;
import ac.core.service.meta.RequiredMeta;
import java.time.LocalDateTime;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Prepares the definitions of one tenant.
 *
 * <p>A new database always receives the metadata the application depends on: the system sets with
 * their required values and the built-in sets, which start empty. No product definition lives in the
 * code: the sample catalogue is a separate database ({@code seed/sample-catalogue.mv.db}) that the
 * launcher copies into a fresh tenant when {@code app.seed.sample-catalogue} asks for it, so a fresh
 * tenant without the switch starts with metadata only either way.
 *
 * <p>The marker in {@code app_setting} records that the metadata was written once, so user deletions
 * are not undone on the next start.
 */
@Slf4j
@Component
public class ProductDefinitionSeeder implements ApplicationRunner {

    static final String MARKER_KEY = "product.seed.version";
    static final String MARKER_VALUE = "8";

    private final MetaRepository metaRepository;
    private final SettingRepository settings;
    private final AppProperties properties;
    private final TimeProvider time;

    public ProductDefinitionSeeder(MetaRepository metaRepository, SettingRepository settings,
            AppProperties properties, TimeProvider time) {
        this.metaRepository = metaRepository;
        this.settings = settings;
        this.properties = properties;
        this.time = time;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        initialize(properties.getTenant().getId());
    }

    /**
     * Restores the metadata a tenant depends on, creating the built-in sets and the required values
     * that are missing. Safe to call again at any time: existing entries, including the ones the user
     * edited, are left alone.
     *
     * <p>The archive feature calls this after the database was emptied, so a reset tenant is exactly
     * the tenant {@code --init-database} leaves behind.
     *
     * @param tenantId tenant scope
     */
    public void initialize(String tenantId) {
        Optional<String> marker = settings.find(tenantId, MARKER_KEY);
        if (marker.isEmpty()) {
            seedRequiredMetadata(tenantId);
            settings.put(tenantId, MARKER_KEY, MARKER_VALUE, time.nowUtc());
            log.info("Seeded the required metadata for tenant {}", tenantId);
            return;
        }
        // an existing database keeps its catalogue, but the values the application needs are restored
        ensureBuiltInSets(tenantId);
        ensureRequiredMeta(tenantId);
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
}
