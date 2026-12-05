package ac.core.service.archive;

import ac.core.common.TimeProvider;
import ac.core.persistence.SettingRepository;
import ac.core.service.DataLayout;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Remembers which archive the current tenant data came from, so the shell can show it.
 *
 * <p>The marker is written to {@code app_setting} after a load, which means it survives restarts but
 * disappears with {@code --init-database} and with archiving (both drop every table). Three keys
 * describe it: the archive id, a stamp of the data the load produced, and the token of the run that
 * wrote it.
 *
 * <p>Within one run the marker is always trusted: after importing more rows the tenant is still
 * "based on" that archive, which is what the operator wants to see. A marker written by an earlier
 * run is only trusted while the data stamp still matches, so a restart clears the indicator as soon
 * as anything changed since the load.
 */
@Service
public class LoadedArchiveService {

    static final String ID_KEY = "archive.loaded.id";
    static final String STAMP_KEY = "archive.loaded.stamp";
    static final String RUN_KEY = "archive.loaded.run";

    /** Columns the stamp ignores: the marker itself lives here and would invalidate every stamp. */
    private static final List<String> STAMP_TABLES;

    static {
        LinkedHashSet<String> tables = new LinkedHashSet<>(ArchiveService.BUSINESS_TABLES);
        tables.addAll(ArchiveService.DEFINITION_TABLES);
        tables.add("audit_log");
        STAMP_TABLES = List.copyOf(tables);
    }

    private final SettingRepository settings;
    private final JdbcClient jdbc;
    private final DataLayout layout;
    private final ArchiveStore store;
    private final TimeProvider time;

    /** Identifies this JVM run; a marker carrying another token comes from an earlier start. */
    private final String runToken = UUID.randomUUID().toString();

    public LoadedArchiveService(SettingRepository settings, JdbcClient jdbc, DataLayout layout,
            ArchiveStore store, TimeProvider time) {
        this.settings = settings;
        this.jdbc = jdbc;
        this.layout = layout;
        this.store = store;
        this.time = time;
    }

    /**
     * Archive the tenant data came from, empty when the tenant holds no archive data.
     *
     * @param tenantId tenant scope
     * @return manifest of the loaded archive, when one is still in effect
     */
    public Optional<ArchiveManifest> current(String tenantId) {
        Optional<String> id = settings.find(tenantId, ID_KEY).filter(value -> !value.isBlank());
        if (id.isEmpty()) {
            return Optional.empty();
        }
        Optional<String> run = settings.find(tenantId, RUN_KEY);
        if (run.isPresent() && runToken.equals(run.get())) {
            return readManifest(tenantId, id.get());
        }
        // written by an earlier run: the indicator only holds while nothing changed since the load
        Optional<String> stamp = settings.find(tenantId, STAMP_KEY);
        if (stamp.isEmpty() || !stamp.get().equals(dataStamp(tenantId))) {
            forget(tenantId);
            return Optional.empty();
        }
        Optional<ArchiveManifest> manifest = readManifest(tenantId, id.get());
        if (manifest.isPresent()) {
            markLoaded(tenantId, id.get());
        }
        return manifest;
    }

    /** Id of the loaded archive, empty when there is none. */
    public Optional<String> currentId(String tenantId) {
        return current(tenantId).map(ArchiveManifest::id);
    }

    /** True when the given archive is the one the tenant data came from. */
    public boolean isLoaded(String tenantId, String archiveId) {
        return archiveId != null && currentId(tenantId).filter(archiveId::equals).isPresent();
    }

    /** Records a completed load together with the stamp of the data it produced. */
    public void markLoaded(String tenantId, String archiveId) {
        String stamp = dataStamp(tenantId);
        settings.put(tenantId, ID_KEY, archiveId, time.nowUtc());
        settings.put(tenantId, STAMP_KEY, stamp, time.nowUtc());
        settings.put(tenantId, RUN_KEY, runToken, time.nowUtc());
    }

    /** Drops the marker; archiving and a reset both leave the tenant without archive data. */
    public void forget(String tenantId) {
        settings.delete(tenantId, ID_KEY);
        settings.delete(tenantId, STAMP_KEY);
        settings.delete(tenantId, RUN_KEY);
    }

    /**
     * Fingerprint of the tenant data: row counts and newest timestamps of the tracked tables plus the
     * tenant files. A restart compares it with the stamp recorded at load time.
     *
     * @param tenantId tenant scope
     * @return hex digest of the fingerprint
     */
    public String dataStamp(String tenantId) {
        StringBuilder text = new StringBuilder();
        for (String table : STAMP_TABLES) {
            text.append(table).append(':').append(count(tenantId, table)).append(':')
                    .append(newest(tenantId, table)).append(';');
        }
        long files = 0L;
        long bytes = 0L;
        for (String area : layout.dataDirectories()) {
            var path = layout.tenantRoot(tenantId).resolve(area);
            files += store.countFiles(path);
            bytes += store.sizeOf(path);
        }
        text.append("files:").append(files).append(':').append(bytes);
        return digest(text.toString());
    }

    private Optional<ArchiveManifest> readManifest(String tenantId, String archiveId) {
        Optional<ArchiveManifest> manifest = store.read(tenantId, archiveId);
        if (manifest.isEmpty()) {
            // the folder was removed by hand, so the indicator would point at nothing
            forget(tenantId);
        }
        return manifest;
    }

    private long count(String tenantId, String table) {
        try {
            return jdbc.sql("select count(*) from " + table + " where tenant_id = :tenant")
                    .param("tenant", tenantId).query(Long.class).single();
        } catch (RuntimeException e) {
            return 0L;
        }
    }

    /** Newest timestamp of a table, preferring the update time; blank when it has neither column. */
    private String newest(String tenantId, String table) {
        for (String column : List.of("updated_at", "created_at")) {
            try {
                return jdbc.sql("select cast(max(" + column + ") as varchar) from " + table
                        + " where tenant_id = :tenant")
                        .param("tenant", tenantId).query(String.class).optional().orElse("");
            } catch (RuntimeException e) {
                // the table keeps no such column, try the next one
            }
        }
        return "";
    }

    private static String digest(String text) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(hash.length * 2);
            for (byte value : hash) {
                hex.append(Character.forDigit((value >> 4) & 0xf, 16))
                        .append(Character.forDigit(value & 0xf, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 is part of every JDK, so this only guards against a broken runtime
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }

    /** Tables the stamp covers, exposed for the tests and the documentation. */
    static List<String> stampTables() {
        return new ArrayList<>(STAMP_TABLES);
    }
}
