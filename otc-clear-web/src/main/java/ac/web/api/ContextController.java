package ac.web.api;

import ac.core.config.AppProperties;
import ac.core.service.archive.ArchiveService;
import ac.core.service.archive.LoadedArchiveService;
import ac.core.service.product.ProductCatalog;
import ac.core.service.settings.SettingsService;
import ac.core.service.stats.DatabaseInfoProvider;
import ac.domain.export.CsvFormatOptions;
import ac.web.config.TenantProvider;
import ac.web.dto.ContextView;
import ac.web.dto.ProductView;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Runtime context and product definitions. */
@RestController
@RequestMapping("/api")
public class ContextController {

    private final TenantProvider tenantProvider;
    private final AppProperties properties;
    private final ProductCatalog products;
    private final SettingsService settings;
    private final DatabaseInfoProvider databaseInfo;
    private final Environment environment;
    private final ArchiveService archives;
    private final LoadedArchiveService loadedArchives;
    private final String version;

    public ContextController(TenantProvider tenantProvider, AppProperties properties, ProductCatalog products,
            SettingsService settings, DatabaseInfoProvider databaseInfo, Environment environment,
            ArchiveService archives, LoadedArchiveService loadedArchives,
            @Value("${app.version:0.1.0}") String version) {
        this.tenantProvider = tenantProvider;
        this.properties = properties;
        this.products = products;
        this.settings = settings;
        this.databaseInfo = databaseInfo;
        this.environment = environment;
        this.archives = archives;
        this.loadedArchives = loadedArchives;
        this.version = version;
    }

    @GetMapping("/context")
    public ContextView context() {
        String tenantId = tenantProvider.tenantId();
        ArchiveService.Versions versions = archives.versions();
        CsvFormatOptions options = settings.exportOptions(tenantId);
        Map<String, Object> exportDefaults = new LinkedHashMap<>();
        exportDefaults.put("delimiter", String.valueOf(options.delimiter()));
        exportDefaults.put("quoteAll", options.quoteAll());
        exportDefaults.put("includeHeader", options.includeHeader());
        exportDefaults.put("lineEnding", options.lineEnding().equals("\n") ? "LF" : "CRLF");
        exportDefaults.put("bom", options.bom());
        exportDefaults.put("managedColumns", options.managedColumns().name());
        exportDefaults.put("columns", options.columns());
        exportDefaults.put("formulaAsValue", options.formulaAsValue());

        return new ContextView(properties.getMode().name(), tenantId, properties.getUi().isShowTenant(),
                properties.getDataRoot(), version, versions.schemaVersion(), versions.dataVersion(),
                databaseInfo.info().display(), activeProfiles(),
                properties.getAudit().isEnabled(),
                new ContextView.LimitsView(properties.getLimits().getMaxFileSizeBytes(),
                        properties.getLimits().getMaxCloneCount(),
                        properties.getLimits().getMaxBulkDelete(),
                        properties.getLimits().getMaxRowsPerSheet()),
                new ContextView.UiPreferences(settings.issueInlineLimit(tenantId),
                        properties.getUi().getIssuePreviewRows()),
                exportDefaults,
                products.allWithBase(tenantId).stream().map(ProductView::of).toList(),
                loadedArchives.current(tenantId).orElse(null));
    }

    /** Explicitly activated profiles, or the configured defaults when none was activated. */
    private List<String> activeProfiles() {
        String[] active = environment.getActiveProfiles();
        return List.of(active.length > 0 ? active : environment.getDefaultProfiles());
    }
}
