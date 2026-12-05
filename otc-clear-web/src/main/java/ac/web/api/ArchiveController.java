package ac.web.api;

import ac.core.service.archive.ArchiveManifest;
import ac.core.service.archive.ArchiveService;
import ac.core.service.archive.LoadedArchiveService;
import ac.web.config.TenantProvider;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Data archiving: snapshot the tenant, list and inspect the archives, load one back and delete one.
 *
 * <p>Every call works on the archive folder only, except {@code POST /api/archives} (snapshot then
 * reset) and {@code POST /api/archives/{id}/load} (replace the tenant with the archive), which run
 * behind the maintenance gate.
 */
@RestController
@RequestMapping("/api/archives")
public class ArchiveController {

    private final ArchiveService archives;
    private final LoadedArchiveService loadedArchives;
    private final TenantProvider tenantProvider;

    public ArchiveController(ArchiveService archives, LoadedArchiveService loadedArchives,
            TenantProvider tenantProvider) {
        this.archives = archives;
        this.loadedArchives = loadedArchives;
        this.tenantProvider = tenantProvider;
    }

    /**
     * Archive list.
     *
     * @param q    matches the name, the description or the id (case insensitive)
     * @param sort {@code createdAt} (default), {@code name} or {@code size}
     * @param dir  {@code desc} (default) or {@code asc}
     */
    @GetMapping
    public List<ArchiveManifest> list(@RequestParam(required = false, name = "q") String query,
            @RequestParam(defaultValue = "createdAt") String sort,
            @RequestParam(defaultValue = "desc") String dir) {
        return filter(archives.list(tenantProvider.tenantId()), query, sort, dir);
    }

    /** State of the tenant database: clean, counts and versions. */
    @GetMapping("/state")
    public ArchiveService.State state() {
        return archives.state(tenantProvider.tenantId());
    }

    /** One archive with everything the detail page shows, including its folder. */
    @GetMapping("/{id}")
    public ArchiveService.Detail detail(@PathVariable String id) {
        return archives.detail(tenantProvider.tenantId(), id);
    }

    /**
     * Archive the tenant data came from, so the shell can show which archive is in effect.
     *
     * @return the loaded archive with its folder, or {@code {manifest: null, path: null}}
     */
    @GetMapping("/loaded")
    public LoadedArchive loaded() {
        String tenantId = tenantProvider.tenantId();
        return loadedArchives.current(tenantId)
                .map(manifest -> new LoadedArchive(manifest,
                        archives.detail(tenantId, manifest.id()).path()))
                .orElse(new LoadedArchive(null, null));
    }

    /**
     * Which archive is loaded, if any.
     *
     * @param manifest manifest of the loaded archive, {@code null} when the tenant is not based on one
     * @param path     absolute path of its folder, {@code null} together with {@code manifest}
     */
    public record LoadedArchive(ArchiveManifest manifest, String path) {
    }

    /** Compatibility and clean-state checks of one archive. */
    @GetMapping("/{id}/precheck")
    public ArchiveService.Precheck precheck(@PathVariable String id) {
        return archives.precheck(tenantProvider.tenantId(), id);
    }

    /**
     * Archives the current data and resets the tenant.
     *
     * @param request name, description and the optional "keep" switches
     * @return manifest of the new archive
     */
    @PostMapping
    public ArchiveManifest archive(@RequestBody ArchiveRequest request) {
        return archives.archive(tenantProvider.tenantId(), request.name(), request.description(),
                Boolean.TRUE.equals(request.keepMetadata()),
                Boolean.TRUE.equals(request.keepDefinition()));
    }

    /**
     * Body of {@code POST /api/archives}.
     *
     * @param name           archive name, required
     * @param description    free text, optional
     * @param keepMetadata   keep the current metadata dictionary after archiving; default off
     * @param keepDefinition keep the metadata and the product catalogue; implies {@code keepMetadata}
     */
    public record ArchiveRequest(String name, String description, Boolean keepMetadata,
            Boolean keepDefinition) {
    }

    /** Replaces the tenant data with the archive. */
    @PostMapping("/{id}/load")
    public ArchiveService.LoadResult load(@PathVariable String id) {
        return archives.load(tenantProvider.tenantId(), id);
    }

    /** Deletes an archive permanently. */
    @DeleteMapping("/{id}")
    public Map<String, Object> delete(@PathVariable String id) {
        archives.delete(tenantProvider.tenantId(), id);
        return Map.of("deleted", id);
    }

    /** Applies the query filter and the sort order to the manifests of the tenant. */
    private static List<ArchiveManifest> filter(List<ArchiveManifest> manifests, String query, String sort,
            String dir) {
        String needle = query == null ? "" : query.strip().toLowerCase(java.util.Locale.ROOT);
        List<ArchiveManifest> filtered = needle.isEmpty() ? new java.util.ArrayList<>(manifests)
                : manifests.stream().filter(manifest -> matches(manifest, needle)).toList();
        java.util.Comparator<ArchiveManifest> order = switch (sort == null ? "" : sort) {
            case "name" -> java.util.Comparator.comparing(manifest -> manifest.name() == null ? ""
                    : manifest.name().toLowerCase(java.util.Locale.ROOT));
            case "size" -> java.util.Comparator.comparingLong(ArchiveManifest::totalBytes);
            default -> java.util.Comparator.comparing(ArchiveManifest::createdAt);
        };
        if (!"asc".equalsIgnoreCase(dir)) {
            order = order.reversed();
        }
        List<ArchiveManifest> result = new java.util.ArrayList<>(filtered);
        result.sort(order);
        return result;
    }

    private static boolean matches(ArchiveManifest manifest, String needle) {
        return contains(manifest.name(), needle) || contains(manifest.description(), needle)
                || contains(manifest.id(), needle);
    }

    private static boolean contains(String value, String needle) {
        return value != null && value.toLowerCase(java.util.Locale.ROOT).contains(needle);
    }
}
