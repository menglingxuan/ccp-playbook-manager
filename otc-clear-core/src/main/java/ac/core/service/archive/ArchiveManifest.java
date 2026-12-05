package ac.core.service.archive;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Metadata of one archive, stored as {@code manifest.json} inside the archive folder.
 *
 * <p>Nothing about an archive lives in the tenant database: archiving replaces that database, so the
 * manifest is the only thing that survives and describes it.
 *
 * @param id             archive instance id, also the folder name
 * @param tenantId       tenant the archive belongs to
 * @param name           name the operator gave the archive
 * @param description    free text, may be long and may contain line breaks
 * @param createdAt      creation time, ISO-8601 in UTC; sorts lexicographically
 * @param createdAtText  creation time as the UI shows it, in the display zone
 * @param appVersion     application version that produced the dump
 * @param schemaVersion  highest Flyway version contained in the dump
 * @param dataVersion    layout version of the dump, see {@link ArchiveService#DATA_VERSION}
 * @param keepMetadata   the tenant kept its metadata dictionary after this archive was taken
 * @param keepDefinition the tenant also kept the product catalogue; {@code null} on manifests
 *                       written before the option existed, which always reset the tenant
 * @param dumpBytes      size of the compressed dump
 * @param dumpRawBytes   size of the dump before compression
 * @param fileBytes      size of the tenant files moved into the archive
 * @param fileCount      number of tenant files moved into the archive
 * @param summary        row and file counts the detail page shows, keys are stable
 */
public record ArchiveManifest(String id, String tenantId, String name, String description,
        String createdAt, String createdAtText, String appVersion, String schemaVersion,
        int dataVersion, Boolean keepMetadata, Boolean keepDefinition, long dumpBytes,
        long dumpRawBytes, long fileBytes, long fileCount, Map<String, Long> summary) {

    public ArchiveManifest {
        summary = summary == null ? Map.of() : Map.copyOf(new LinkedHashMap<>(summary));
    }

    /** Same manifest with another summary, used while the archive is still being written. */
    public ArchiveManifest withSummary(Map<String, Long> counts) {
        return new ArchiveManifest(id, tenantId, name, description, createdAt, createdAtText, appVersion,
                schemaVersion, dataVersion, keepMetadata, keepDefinition, dumpBytes, dumpRawBytes,
                fileBytes, fileCount, counts);
    }

    /** Copy with the final sizes, filled in once the dump and the files are in the archive folder. */
    public ArchiveManifest withSizes(long dump, long rawDump, long files, long count) {
        return new ArchiveManifest(id, tenantId, name, description, createdAt, createdAtText, appVersion,
                schemaVersion, dataVersion, keepMetadata, keepDefinition, dump, rawDump, files, count,
                summary);
    }

    /** Total size of the archive: dump plus moved files. */
    public long totalBytes() {
        return dumpBytes + fileBytes;
    }
}
