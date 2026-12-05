package ac.core.service.archive;

import ac.core.common.ApiException;
import ac.core.common.TimeProvider;
import ac.core.service.DataLayout;
import ac.core.service.importflow.SheetCache;
import ac.core.service.meta.RequiredMeta;
import ac.core.service.product.ProductCatalog;
import ac.core.service.product.ProductDefinitionSeeder;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import javax.sql.DataSource;
import lombok.extern.slf4j.Slf4j;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Archives the tenant data and restores it later.
 *
 * <p>An archive is a consistent SQL dump of the tenant database plus the file areas of the tenant
 * ({@code uploads}, {@code batches}, {@code exports}, {@code jobs}), stored outside the tenant
 * directory. Archiving therefore also resets the tenant: the dump is taken, the files are moved and
 * the live database is emptied and migrated again, which leaves exactly the state
 * {@code --init-database} produces. Loading does the same in reverse and is only allowed while the
 * tenant is still in that clean state, so nothing the operator created after the archive is lost.
 *
 * <p>Archives outlive releases, so schema and layout changes must keep them loadable: a dump is
 * always restored first and upgraded by Flyway afterwards (migrations may not assume that columns or
 * tables already exist), new business or definition tables belong in {@link #BUSINESS_TABLES} /
 * {@link #DEFINITION_TABLES}, new file areas belong in {@link DataLayout#dataDirectories()}, and any
 * change to the dump layout or manifest semantics has to raise {@link #DATA_VERSION} so that the
 * precheck keeps refusing incompatible archives instead of failing halfway through a load.
 */
@Slf4j
@Service
public class ArchiveService {

    /** Layout version of {@code data.sql.gz}; a dump with another version is not loaded. */
    public static final int DATA_VERSION = 1;

    /** Tables that hold imported data; any row blocks a load. */
    static final List<String> BUSINESS_TABLES = List.of("import_task", "import_batch", "test_case",
            "export_job", "external_job", "external_job_case", "external_output");

    /** Tables that hold the definition catalogue; a load replaces them as well. */
    static final List<String> DEFINITION_TABLES = List.of("base_product", "base_product_field",
            "product", "product_field", "meta_set", "meta_item");

    /** Metadata dictionary written by the seeder; an archive can keep it instead of resetting it. */
    static final List<String> META_TABLES = List.of("meta_set", "meta_item");

    /** Product catalogue, kept together with the metadata it points at. */
    static final List<String> CATALOGUE_TABLES = List.of("base_product", "base_product_field",
            "product", "product_field");

    /** Restore order of the kept tables: parents first, because the catalogue refers to meta items. */
    static final List<String> KEPT_TABLES = concat(META_TABLES, CATALOGUE_TABLES);

    /** Largest accepted name and description, matching the input the dialog offers. */
    static final int MAX_NAME = 120;
    static final int MAX_DESCRIPTION = 4000;

    private static final DateTimeFormatter ID_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private final DataSource dataSource;
    private final JdbcClient jdbc;
    private final Flyway flyway;
    private final ArchiveStore store;
    private final DataLayout layout;
    private final ProductDefinitionSeeder seeder;
    private final ProductCatalog catalog;
    private final SheetCache sheetCache;
    private final TimeProvider time;
    private final MaintenanceGate gate;
    private final LoadedArchiveService loadedArchive;
    private final String appVersion;

    public ArchiveService(DataSource dataSource, JdbcClient jdbc, Flyway flyway, ArchiveStore store,
            DataLayout layout, ProductDefinitionSeeder seeder, ProductCatalog catalog,
            SheetCache sheetCache, TimeProvider time, MaintenanceGate gate,
            LoadedArchiveService loadedArchive,
            @org.springframework.beans.factory.annotation.Value("${app.version:0.1.0}") String appVersion) {
        this.dataSource = dataSource;
        this.jdbc = jdbc;
        this.flyway = flyway;
        this.store = store;
        this.layout = layout;
        this.seeder = seeder;
        this.catalog = catalog;
        this.sheetCache = sheetCache;
        this.time = time;
        this.gate = gate;
        this.loadedArchive = loadedArchive;
        this.appVersion = appVersion;
    }

    /**
     * One precondition of a load.
     *
     * @param code    stable code the UI may translate
     * @param level   {@code OK}, {@code WARN} or {@code BLOCK}
     * @param message human readable explanation
     */
    public record Check(String code, String level, String message) {

        public static Check ok(String code, String message) {
            return new Check(code, "OK", message);
        }

        public static Check warn(String code, String message) {
            return new Check(code, "WARN", message);
        }

        public static Check block(String code, String message) {
            return new Check(code, "BLOCK", message);
        }

        public boolean blocking() {
            return "BLOCK".equals(level);
        }
    }

    /**
     * State of the tenant database, used by the page header and the load preconditions.
     *
     * @param tenantId      tenant scope
     * @param clean         true when the tenant is in the state an archive leaves behind
     * @param counts        row counts of the business and definition tables
     * @param fileCount     files in the tenant file areas
     * @param fileBytes     size of those files
     * @param appVersion    running application version
     * @param schemaVersion current Flyway version
     * @param dataVersion   archive data version this build writes and reads
     */
    public record State(String tenantId, boolean clean, Map<String, Long> counts, long fileCount,
            long fileBytes, String appVersion, String schemaVersion, int dataVersion) {
    }

    /**
     * Result of the checks that precede a load.
     *
     * @param archiveId the archive
     * @param allowed   true when every blocking check passed
     * @param checks    individual checks, in evaluation order
     */
    public record Precheck(String archiveId, boolean allowed, List<Check> checks) {
    }

    /**
     * Result of a completed load.
     *
     * @param archive   manifest of the loaded archive
     * @param counts    row counts of the restored database
     * @param fileCount number of files moved back into the tenant
     */
    public record LoadResult(ArchiveManifest archive, Map<String, Long> counts, long fileCount) {
    }

    /**
     * Archive plus the folder it lives in; the path is resolved on read, so it always points at the
     * current data root instead of the one that was configured when the archive was written.
     *
     * @param manifest metadata of the archive
     * @param path     absolute path of the archive folder
     */
    public record Detail(ArchiveManifest manifest, String path) {
    }

    /** Archives of one tenant, newest first. */
    public List<ArchiveManifest> list(String tenantId) {
        return store.list(tenantId);
    }

    /** Manifest of one archive, {@code 404} when it does not exist. */
    public ArchiveManifest find(String tenantId, String archiveId) {
        return store.require(tenantId, archiveId);
    }

    /** Manifest of one archive together with the folder it is stored in. */
    public Detail detail(String tenantId, String archiveId) {
        ArchiveManifest manifest = store.require(tenantId, archiveId);
        return new Detail(manifest, store.folder(tenantId, archiveId).toAbsolutePath().normalize().toString());
    }

    /**
     * Versions the archive feature compares, also shown on the about page.
     *
     * @param appVersion    running application version
     * @param schemaVersion Flyway version applied to the live database
     * @param dataVersion   archive dump layout version this build reads and writes
     */
    public record Versions(String appVersion, String schemaVersion, int dataVersion) {
    }

    /** Versions of the running build and of the live database. */
    public Versions versions() {
        return new Versions(appVersion(), schemaVersion(), DATA_VERSION);
    }

    /** Row counts and file usage of the tenant, plus whether a load would be allowed. */
    public State state(String tenantId) {
        Map<String, Long> counts = counts(tenantId);
        long fileCount = 0L;
        long fileBytes = 0L;
        for (String area : layout.dataDirectories()) {
            Path path = layout.tenantRoot(tenantId).resolve(area);
            fileCount += store.countFiles(path);
            fileBytes += store.sizeOf(path);
        }
        // kept metadata or catalogue does not block a load, but the tenant is no longer untouched
        boolean clean = businessBlockers(counts, fileCount).isEmpty()
                && definitionDifferences(counts).isEmpty();
        return new State(tenantId, clean, counts, fileCount, fileBytes, appVersion(), schemaVersion(),
                DATA_VERSION);
    }

    /** Compatibility and state checks of one archive, shown before the operator confirms a load. */
    public Precheck precheck(String tenantId, String archiveId) {
        ArchiveManifest manifest = store.require(tenantId, archiveId);
        List<Check> checks = new ArrayList<>();
        checks.addAll(compatibility(manifest));
        checks.addAll(stateChecks(tenantId));
        boolean allowed = checks.stream().noneMatch(Check::blocking);
        return new Precheck(archiveId, allowed, checks);
    }

    /**
     * Archives the tenant data and resets the tenant afterwards.
     *
     * @param tenantId       tenant scope
     * @param name           archive name, required
     * @param description    free text, may be long and multi line, optional
     * @param keepMetadata   keep the current metadata dictionary instead of the seeded baseline
     * @param keepDefinition keep the metadata and the product catalogue; implies {@code keepMetadata}
     * @return manifest of the new archive
     */
    public ArchiveManifest archive(String tenantId, String name, String description,
            boolean keepMetadata, boolean keepDefinition) {
        String archiveName = requireText(name, "Archive name", MAX_NAME);
        String archiveDescription = trimToNull(description);
        if (archiveDescription != null && archiveDescription.length() > MAX_DESCRIPTION) {
            throw ApiException.invalid("Archive description must be at most " + MAX_DESCRIPTION
                    + " characters");
        }
        return gate.run("ARCHIVE", () -> doArchive(tenantId, archiveName, archiveDescription,
                keepMetadata || keepDefinition, keepDefinition));
    }

    /**
     * Replaces the tenant data with the content of one archive.
     *
     * @param tenantId  tenant scope
     * @param archiveId archive to load
     * @return what was restored
     */
    public LoadResult load(String tenantId, String archiveId) {
        return gate.run("LOAD", () -> doLoad(tenantId, archiveId));
    }

    /** Deletes an archive permanently; the archive the data came from is kept. */
    public void delete(String tenantId, String archiveId) {
        ArchiveManifest manifest = store.require(tenantId, archiveId);
        if (loadedArchive.isLoaded(tenantId, archiveId)) {
            throw ApiException.conflict("归档 " + archiveId
                    + " 是当前加载的归档，不能删除；请先归档当前数据或加载其它归档");
        }
        store.delete(tenantId, archiveId);
        log.info("Deleted archive {} ({}) of tenant {}", manifest.id(), manifest.name(), tenantId);
    }

    // ------------------------------------------------------------------ archiving

    private ArchiveManifest doArchive(String tenantId, String name, String description,
            boolean keepMetadata, boolean keepDefinition) {
        String archiveId = newId();
        long started = System.nanoTime();
        Map<String, Long> counts = counts(tenantId);
        Path folder = store.create(tenantId, archiveId);
        Path sql = folder.resolve("data.sql");
        try {
            scriptTo(sql);
            Path dump = store.dump(tenantId, archiveId);
            gzip(sql, dump);
            long rawBytes = Files.size(sql);
            Files.deleteIfExists(sql);

            Path files = store.filesRoot(tenantId, archiveId);
            long[] moved = moveTenantFilesInto(tenantId, files);

            ArchiveManifest manifest = new ArchiveManifest(archiveId, tenantId, name, description,
                    time.now().toString(), TimeProvider.display(time.nowUtc()), appVersion(),
                    schemaVersion(), DATA_VERSION, keepMetadata, keepDefinition, Files.size(dump),
                    rawBytes, moved[0], moved[1], counts);
            store.write(manifest);

            // the kept tables are read before the reset drops them, then written back on top of the
            // freshly migrated schema, so the tenant looks like --init-database plus those tables
            Map<String, TableSnapshot> kept = keepDefinition ? snapshotTables(KEPT_TABLES)
                    : keepMetadata ? snapshotTables(META_TABLES) : Map.of();
            // the seeded baseline is only skipped when the kept tables bring their own metadata
            resetTenant(tenantId, !keepMetadata, kept);
            // archiving turns the tenant into a fresh baseline, so it no longer holds archive data
            loadedArchive.forget(tenantId);
            log.info("Archived tenant {} as {} ({} rows counted, {} bytes, {} files, keepMetadata={},"
                    + " keepDefinition={}) in {} ms", tenantId, archiveId,
                    counts.values().stream().mapToLong(Long::longValue).sum(),
                    manifest.totalBytes(), moved[1], keepMetadata, keepDefinition,
                    (System.nanoTime() - started) / 1_000_000);
            return manifest;
        } catch (IOException e) {
            // an unusable folder would otherwise look like a valid archive in the list
            store.deleteRecursively(folder);
            throw new UncheckedIOException("Cannot archive tenant " + tenantId, e);
        } catch (RuntimeException e) {
            store.deleteRecursively(folder);
            throw e;
        }
    }

    /** Writes the database as an H2 script; the file is plain UTF-8 SQL. */
    private void scriptTo(Path file) {
        String target = sqlLiteral(file);
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute("SCRIPT TO '" + target + "' CHARSET 'UTF-8'");
        } catch (SQLException e) {
            throw ApiException.conflict("Cannot dump the database: " + e.getMessage());
        }
    }

    /**
     * Empties the tenant database and rebuilds it the way {@code --init-database} does, then writes
     * back the tables the operator asked to keep.
     *
     * @param tenantId     tenant scope
     * @param seedMetadata seed the required metadata; skipped when the kept tables bring their own
     * @param kept         rows of the kept tables, empty when nothing is kept
     */
    private void resetTenant(String tenantId, boolean seedMetadata, Map<String, TableSnapshot> kept) {
        dropAllObjects();
        flyway.migrate();
        if (seedMetadata) {
            seeder.initialize(tenantId);
        }
        restoreTables(kept);
        invalidateCaches(tenantId);
    }

    /** Rows of one table together with the column names the insert needs. */
    record TableSnapshot(List<String> columns, List<List<Object>> rows) {
    }

    /** Reads the whole content of the given tables into memory; the kept tables are small. */
    private Map<String, TableSnapshot> snapshotTables(List<String> tables) {
        Map<String, TableSnapshot> snapshot = new LinkedHashMap<>();
        for (String table : tables) {
            try (Connection connection = dataSource.getConnection();
                    Statement statement = connection.createStatement();
                    ResultSet result = statement.executeQuery("select * from " + table)) {
                ResultSetMetaData meta = result.getMetaData();
                int columnCount = meta.getColumnCount();
                List<String> columns = new ArrayList<>(columnCount);
                for (int column = 1; column <= columnCount; column++) {
                    columns.add(meta.getColumnName(column));
                }
                List<List<Object>> rows = new ArrayList<>();
                while (result.next()) {
                    List<Object> row = new ArrayList<>(columnCount);
                    for (int column = 1; column <= columnCount; column++) {
                        row.add(result.getObject(column));
                    }
                    rows.add(row);
                }
                snapshot.put(table, new TableSnapshot(columns, rows));
            } catch (SQLException e) {
                throw ApiException.conflict("Cannot read " + table + ": " + e.getMessage());
            }
        }
        return snapshot;
    }

    /** Writes the kept rows back in the order the snapshot holds them (parents before children). */
    private void restoreTables(Map<String, TableSnapshot> snapshot) {
        for (Map.Entry<String, TableSnapshot> entry : snapshot.entrySet()) {
            TableSnapshot table = entry.getValue();
            if (table.rows().isEmpty()) {
                continue;
            }
            String columns = String.join(", ", table.columns());
            String marks = String.join(", ", Collections.nCopies(table.columns().size(), "?"));
            String insert = "insert into " + entry.getKey() + " (" + columns + ") values (" + marks + ")";
            try (Connection connection = dataSource.getConnection();
                    PreparedStatement statement = connection.prepareStatement(insert)) {
                for (List<Object> row : table.rows()) {
                    for (int column = 0; column < row.size(); column++) {
                        statement.setObject(column + 1, row.get(column));
                    }
                    statement.addBatch();
                }
                statement.executeBatch();
            } catch (SQLException e) {
                throw ApiException.conflict("Cannot restore " + entry.getKey() + ": " + e.getMessage());
            }
            log.info("Restored {} kept rows of {}", table.rows().size(), entry.getKey());
        }
    }

    private void dropAllObjects() {
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute("DROP ALL OBJECTS");
        } catch (SQLException e) {
            throw ApiException.conflict("Cannot reset the database: " + e.getMessage());
        }
    }

    // -------------------------------------------------------------------- loading

    private LoadResult doLoad(String tenantId, String archiveId) {
        ArchiveManifest manifest = store.require(tenantId, archiveId);
        List<Check> checks = new ArrayList<>(compatibility(manifest));
        checks.addAll(stateChecks(tenantId));
        Optional<Check> blocker = checks.stream().filter(Check::blocking).findFirst();
        if (blocker.isPresent()) {
            throw new ApiException(ac.core.common.ErrorCode.INVALID_STATE,
                    "The archive cannot be loaded: " + blocker.get().message(),
                    Map.of("checks", checks));
        }
        Path dump = store.dump(tenantId, archiveId);
        if (!Files.isRegularFile(dump)) {
            throw ApiException.notFound("The dump of archive " + archiveId + " is missing");
        }
        Path sql = null;
        try {
            sql = Files.createTempFile("archive-" + archiveId + "-", ".sql");
            gunzip(dump, sql);
            dropAllObjects();
            runScript(sql);
            // the dump carries the schema of its creation time, so migrations that came later apply now
            flyway.migrate();
            seeder.initialize(tenantId);
            long[] restoredFiles = moveTenantFilesBack(tenantId, store.filesRoot(tenantId, archiveId));
            invalidateCaches(tenantId);
            // the load replaced the whole database, so the marker of the previous archive is gone
            loadedArchive.markLoaded(tenantId, archiveId);
            Map<String, Long> counts = counts(tenantId);
            log.info("Loaded archive {} into tenant {} ({} rows, {} files)", archiveId, tenantId,
                    counts.values().stream().mapToLong(Long::longValue).sum(), restoredFiles[1]);
            return new LoadResult(manifest, counts, restoredFiles[1]);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot load archive " + archiveId, e);
        } finally {
            deleteQuietly(sql);
        }
    }

    private void runScript(Path file) {
        String source = sqlLiteral(file);
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute("RUNSCRIPT FROM '" + source + "' CHARSET 'UTF-8'");
        } catch (SQLException e) {
            throw ApiException.conflict("Cannot restore the archive: " + e.getMessage());
        }
    }

    // --------------------------------------------------------------------- checks

    /** Checks the archive itself: dump layout version and schema version against the running build. */
    private List<Check> compatibility(ArchiveManifest manifest) {
        List<Check> checks = new ArrayList<>();
        if (manifest.dataVersion() == DATA_VERSION) {
            checks.add(Check.ok("DATA_VERSION", "归档数据版本 " + manifest.dataVersion() + " 可用"));
        } else {
            checks.add(Check.block("DATA_VERSION", "归档数据版本 " + manifest.dataVersion()
                    + "，当前版本只支持 " + DATA_VERSION));
        }
        int archive = schemaNumber(manifest.schemaVersion());
        int current = schemaNumber(schemaVersion());
        if (archive <= 0) {
            checks.add(Check.block("SCHEMA_VERSION", "归档结构版本无法识别：" + manifest.schemaVersion()));
        } else if (archive > current) {
            checks.add(Check.block("SCHEMA_VERSION", "归档结构版本 " + manifest.schemaVersion()
                    + " 高于当前版本 " + schemaVersion() + "，请先用更新的版本加载"));
        } else if (archive < current) {
            checks.add(Check.warn("SCHEMA_VERSION", "归档结构版本 " + manifest.schemaVersion()
                    + " 较旧，加载后会由当前版本升级到 " + schemaVersion()));
        } else {
            checks.add(Check.ok("SCHEMA_VERSION", "归档结构版本 " + manifest.schemaVersion() + " 与当前一致"));
        }
        if (manifest.appVersion() != null && !manifest.appVersion().equals(appVersion())) {
            checks.add(Check.warn("APP_VERSION", "归档由版本 " + manifest.appVersion() + " 生成，当前为 "
                    + appVersion()));
        }
        return checks;
    }

    /**
     * Checks that the tenant is still in the state the last archive left behind.
     *
     * <p>Imported data and tenant files still block a load, because the operator would lose them.
     * A metadata dictionary or product catalogue that differs from the factory baseline only
     * produces a warning: loading replaces them with the content of the archive, and the archive
     * dialog can be told to keep them when archiving.
     */
    private List<Check> stateChecks(String tenantId) {
        Map<String, Long> counts = counts(tenantId);
        long fileCount = 0L;
        for (String area : layout.dataDirectories()) {
            fileCount += store.countFiles(layout.tenantRoot(tenantId).resolve(area));
        }
        List<Check> checks = new ArrayList<>();
        List<String> blockers = businessBlockers(counts, fileCount);
        if (blockers.isEmpty()) {
            checks.add(Check.ok("CLEAN_STATE", "没有导入任务、批次、用例、导出与租户文件，可以加载归档"));
        } else {
            blockers.forEach(message -> checks.add(Check.block("CLEAN_STATE", message)));
        }
        List<String> differences = definitionDifferences(counts);
        if (differences.isEmpty()) {
            checks.add(Check.ok("DEFINITION_STATE", "元数据与产品定义仍为初始状态"));
        } else {
            differences.forEach(message -> checks.add(Check.warn("DEFINITION_STATE",
                    message + "，加载会用归档中的内容覆盖")));
        }
        long audit = counts.getOrDefault("audit_log", 0L);
        if (audit > 0) {
            checks.add(Check.warn("AUDIT_TRAIL", "存在 " + audit + " 条审计记录，加载会一并丢弃"));
        }
        return checks;
    }

    /** Human readable reasons that block a load; empty when no imported data is left behind. */
    private List<String> businessBlockers(Map<String, Long> counts, long fileCount) {
        List<String> blockers = new ArrayList<>();
        addBlocker(blockers, counts, "import_task", "个导入任务");
        addBlocker(blockers, counts, "import_batch", "个批次");
        addBlocker(blockers, counts, "test_case", "条用例");
        addBlocker(blockers, counts, "export_job", "条导出记录");
        addBlocker(blockers, counts, "external_output", "条产出记录");
        long external = counts.getOrDefault("external_job", 0L) + counts.getOrDefault("external_job_case", 0L);
        if (external > 0) {
            blockers.add("存在外部任务数据（" + external + " 行）");
        }
        if (fileCount > 0) {
            blockers.add("租户文件区还有 " + fileCount + " 个文件");
        }
        return blockers;
    }

    /** Differences between the current metadata / catalogue and the factory baseline, as warnings. */
    private List<String> definitionDifferences(Map<String, Long> counts) {
        List<String> differences = new ArrayList<>();
        long definitions = counts.getOrDefault("base_product", 0L) + counts.getOrDefault("product", 0L);
        if (definitions > 0) {
            differences.add("当前有 " + definitions + " 个基产品 / 产品");
        }
        long expectedSets = RequiredMeta.SETS.size() + RequiredMeta.BUILT_IN_SETS.size();
        long expectedItems = RequiredMeta.SETS.stream().mapToLong(def -> def.items().size()).sum()
                + RequiredMeta.VALUE_FORMATS.size();
        if (counts.getOrDefault("meta_set", 0L) != expectedSets
                || counts.getOrDefault("meta_item", 0L) != expectedItems) {
            differences.add("元数据字典与初始状态不同（集合 " + counts.getOrDefault("meta_set", 0L) + "/"
                    + expectedSets + "，取值 " + counts.getOrDefault("meta_item", 0L) + "/" + expectedItems + "）");
        }
        return differences;
    }

    private static void addBlocker(List<String> blockers, Map<String, Long> counts, String table,
            String label) {
        long value = counts.getOrDefault(table, 0L);
        if (value > 0) {
            blockers.add("存在 " + value + " " + label);
        }
    }

    // --------------------------------------------------------------------- counts

    /** Row counts of the tables the page shows; missing tables read as zero. */
    public Map<String, Long> counts(String tenantId) {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (String table : new LinkedHashSet<>(concat(BUSINESS_TABLES, DEFINITION_TABLES))) {
            counts.put(table, count(tenantId, table));
        }
        counts.put("audit_log", count(tenantId, "audit_log"));
        counts.put("app_setting", count(tenantId, "app_setting"));
        return counts;
    }

    private long count(String tenantId, String table) {
        try {
            return jdbc.sql("select count(*) from " + table + " where tenant_id = :tenant")
                    .param("tenant", tenantId).query(Long.class).single();
        } catch (RuntimeException e) {
            return 0L;
        }
    }

    private static List<String> concat(List<String> first, List<String> second) {
        List<String> all = new ArrayList<>(first);
        all.addAll(second);
        return all;
    }

    // --------------------------------------------------------------------- files

    /** Moves the tenant file areas into the archive, returning {@code [bytes, files]}. */
    private long[] moveTenantFilesInto(String tenantId, Path target) {
        long bytes = 0L;
        long files = 0L;
        for (String area : layout.dataDirectories()) {
            Path source = layout.tenantRoot(tenantId).resolve(area);
            if (!Files.isDirectory(source)) {
                continue;
            }
            bytes += store.sizeOf(source);
            files += store.countFiles(source);
            Path destination = target.resolve(area);
            deleteQuietly(destination);
            try {
                Files.move(source, destination, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                throw new UncheckedIOException("Cannot move " + source + " into the archive", e);
            }
        }
        return new long[] {bytes, files};
    }

    /** Moves the archived file areas back into the tenant, returning {@code [bytes, files]}. */
    private long[] moveTenantFilesBack(String tenantId, Path source) {
        long bytes = 0L;
        long files = 0L;
        for (String area : layout.dataDirectories()) {
            Path archived = source.resolve(area);
            if (!Files.isDirectory(archived)) {
                continue;
            }
            bytes += store.sizeOf(archived);
            files += store.countFiles(archived);
            Path destination = layout.tenantRoot(tenantId).resolve(area);
            deleteQuietly(destination);
            try {
                Files.move(archived, destination, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                throw new UncheckedIOException("Cannot move " + archived + " back into the tenant", e);
            }
        }
        return new long[] {bytes, files};
    }

    // --------------------------------------------------------------------- misc

    /** Caches that mirror the database content have to be dropped after it was replaced. */
    private void invalidateCaches(String tenantId) {
        sheetCache.clear();
        catalog.invalidate(tenantId);
    }

    /** Current application version, bound from {@code app.version} by the web layer. */
    private String appVersion() {
        return appVersion;
    }

    /** Highest Flyway version applied to the live database. */
    private String schemaVersion() {
        MigrationInfo current = flyway.info().current();
        return current == null || current.getVersion() == null ? "0" : current.getVersion().getVersion();
    }

    /** Numeric form of a Flyway version such as {@code 34} or {@code 34.1}. */
    private static int schemaNumber(String version) {
        if (version == null || version.isBlank()) {
            return 0;
        }
        String head = version.split("\\.")[0].trim();
        try {
            return Integer.parseInt(head);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** Archive id: sortable timestamp plus a short random suffix, safe as a folder name. */
    private String newId() {
        LocalDateTime now = LocalDateTime.ofInstant(time.now(), TimeProvider.DISPLAY_ZONE);
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 6).toUpperCase();
        return ArchiveStore.ID_PREFIX + now.format(ID_TIME) + "-" + suffix;
    }

    private static String requireText(String value, String field, int max) {
        String text = trimToNull(value);
        if (text == null) {
            throw ApiException.invalid(field + " is required");
        }
        if (text.length() > max) {
            throw ApiException.invalid(field + " must be at most " + max + " characters");
        }
        return text;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String text = value.strip();
        return text.isEmpty() ? null : text;
    }

    /** H2 expects a plain path inside single quotes; forward slashes work on every platform. */
    private static String sqlLiteral(Path path) {
        return path.toAbsolutePath().normalize().toString().replace('\\', '/').replace("'", "''");
    }

    private static void gzip(Path source, Path target) {
        try (InputStream in = Files.newInputStream(source);
                OutputStream out = new GZIPOutputStream(Files.newOutputStream(target))) {
            in.transferTo(out);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot compress " + source, e);
        }
    }

    private static void gunzip(Path source, Path target) {
        try (InputStream in = new GZIPInputStream(Files.newInputStream(source));
                OutputStream out = Files.newOutputStream(target)) {
            in.transferTo(out);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot decompress " + source, e);
        }
    }

    private static void deleteQuietly(Path path) {
        if (path == null) {
            return;
        }
        try {
            if (Files.isDirectory(path)) {
                try (var paths = Files.walk(path)) {
                    List<Path> ordered = paths.sorted(Comparator.reverseOrder()).toList();
                    for (Path entry : ordered) {
                        Files.deleteIfExists(entry);
                    }
                }
            } else {
                Files.deleteIfExists(path);
            }
        } catch (IOException e) {
            log.debug("Cannot delete {}", path, e);
        }
    }
}
