package ac.core.service.archive;

import ac.core.common.ApiException;
import ac.core.common.JsonSupport;
import ac.core.service.DataLayout;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * File system side of the archive feature.
 *
 * <p>Layout of one archive: {@code <dataRoot>/archives/<tenantId>/<archiveId>/} holding
 * {@code manifest.json}, {@code data.sql.gz} and a {@code files/} folder with the tenant file areas.
 * Every access goes through {@link DataLayout}, so an id from a request cannot escape the folder.
 */
@Slf4j
@Component
public class ArchiveStore {

    /** Metadata file of one archive. */
    public static final String MANIFEST_FILE = "manifest.json";

    /** Compressed H2 script holding schema and data. */
    public static final String DUMP_FILE = "data.sql.gz";

    /** Folder with the tenant file areas moved into the archive. */
    public static final String FILES_FOLDER = "files";

    /** Prefix of every generated archive id. */
    static final String ID_PREFIX = "ARC-";

    private final DataLayout layout;
    private final JsonSupport json;

    public ArchiveStore(DataLayout layout, JsonSupport json) {
        this.layout = layout;
        this.json = json;
    }

    /** Archive folder of one id. */
    public Path folder(String tenantId, String archiveId) {
        return layout.archiveFolder(tenantId, archiveId);
    }

    /** Compressed dump of one archive. */
    public Path dump(String tenantId, String archiveId) {
        return folder(tenantId, archiveId).resolve(DUMP_FILE);
    }

    /** Folder holding the moved tenant file areas. */
    public Path filesRoot(String tenantId, String archiveId) {
        return folder(tenantId, archiveId).resolve(FILES_FOLDER);
    }

    /** Creates the folder of a new archive; the caller owns the id. */
    public Path create(String tenantId, String archiveId) {
        Path folder = folder(tenantId, archiveId);
        if (Files.exists(folder)) {
            throw ApiException.conflict("Archive " + archiveId + " already exists");
        }
        try {
            Files.createDirectories(folder.resolve(FILES_FOLDER));
            return folder;
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot create the archive folder " + folder, e);
        }
    }

    /** Writes the manifest, replacing the previous content. */
    public void write(ArchiveManifest manifest) {
        Path file = folder(manifest.tenantId(), manifest.id()).resolve(MANIFEST_FILE);
        try {
            Files.writeString(file, json.toPrettyJson(manifest), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot write " + file, e);
        }
    }

    /** Reads one manifest, empty when the archive does not exist. */
    public Optional<ArchiveManifest> read(String tenantId, String archiveId) {
        Path file = layout.archiveFolder(tenantId, archiveId).resolve(MANIFEST_FILE);
        if (!Files.isRegularFile(file)) {
            return Optional.empty();
        }
        try {
            return Optional.of(json.read(Files.readString(file, StandardCharsets.UTF_8),
                    ArchiveManifest.class));
        } catch (IOException e) {
            log.warn("Unreadable archive manifest {}: {}", file, e.toString());
            return Optional.empty();
        }
    }

    /** Manifest of an existing archive, {@code 404} when it is gone. */
    public ArchiveManifest require(String tenantId, String archiveId) {
        return read(tenantId, archiveId)
                .orElseThrow(() -> ApiException.notFound("Archive " + archiveId + " does not exist"));
    }

    /** All readable manifests of a tenant, newest first; broken folders are skipped with a warning. */
    public List<ArchiveManifest> list(String tenantId) {
        Path root = layout.archivesRoot(tenantId);
        List<ArchiveManifest> manifests = new ArrayList<>();
        try (Stream<Path> entries = Files.list(root)) {
            entries.filter(Files::isDirectory)
                    .map(path -> read(tenantId, path.getFileName().toString()))
                    .flatMap(Optional::stream)
                    .forEach(manifests::add);
        } catch (IOException e) {
            log.warn("Cannot list the archives of tenant {}: {}", tenantId, e.toString());
        }
        manifests.sort(Comparator.comparing(ArchiveManifest::createdAt).reversed());
        return manifests;
    }

    /** Removes an archive folder permanently. */
    public void delete(String tenantId, String archiveId) {
        Path folder = layout.archiveFolder(tenantId, archiveId);
        if (!Files.exists(folder)) {
            throw ApiException.notFound("Archive " + archiveId + " does not exist");
        }
        deleteRecursively(folder);
    }

    /** Total size of the files below one path, zero when it does not exist. */
    public long sizeOf(Path path) {
        if (!Files.exists(path)) {
            return 0L;
        }
        try (Stream<Path> paths = Files.walk(path)) {
            return paths.filter(Files::isRegularFile).mapToLong(file -> {
                try {
                    return Files.size(file);
                } catch (IOException e) {
                    return 0L;
                }
            }).sum();
        } catch (IOException e) {
            return 0L;
        }
    }

    /** Number of regular files below one path. */
    public long countFiles(Path path) {
        if (!Files.exists(path)) {
            return 0L;
        }
        try (Stream<Path> paths = Files.walk(path)) {
            return paths.filter(Files::isRegularFile).count();
        } catch (IOException e) {
            return 0L;
        }
    }

    /** Deletes a folder tree, tolerating paths that are already gone. */
    public void deleteRecursively(Path path) {
        if (!Files.exists(path)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(path)) {
            List<Path> ordered = paths.sorted(Comparator.reverseOrder()).toList();
            for (Path entry : ordered) {
                Files.deleteIfExists(entry);
            }
        } catch (IOException e) {
            throw new java.io.UncheckedIOException("Cannot delete " + path, e);
        }
    }
}
