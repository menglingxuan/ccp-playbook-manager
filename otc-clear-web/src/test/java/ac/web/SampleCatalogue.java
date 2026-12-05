package ac.web;

import ac.core.config.SampleCatalogueInstaller;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;

/**
 * Copies the shipped sample catalogue database into a directory of the test build.
 *
 * <p>The integration tests run against a real file database, so their fixtures are byte for byte the
 * catalogue a deployment gets when {@code app.seed.sample-catalogue} is on. A class that asks for the
 * same name twice keeps the database it already has; a new JVM starts from a fresh copy.
 */
final class SampleCatalogue {

    private static final Set<String> PREPARED = new HashSet<>();

    private SampleCatalogue() {
    }

    /**
     * JDBC URL of the sample database of one test name, copied on first use.
     *
     * @param name directory name, one per test class or group of classes
     * @return H2 file URL of the prepared database
     */
    static synchronized String url(String name) {
        Path tenant = Path.of("build", "test-db", name, "tenants", "default");
        if (PREPARED.add(name)) {
            deleteRecursively(tenant.getParent().getParent());
            SampleCatalogueInstaller.Report report = SampleCatalogueInstaller.install(tenant, true);
            if (report.status() != SampleCatalogueInstaller.Status.INSTALLED) {
                throw new IllegalStateException("Cannot prepare the sample database for " + name + ": "
                        + report);
            }
        }
        return "jdbc:h2:file:./" + tenant.resolve("db").resolve("otc").toString().replace('\\', '/');
    }

    /**
     * Opens a plain JDBC connection to the sample database of one test name.
     *
     * <p>The application connects without a user name: the file URL is not treated as an embedded
     * database, so the datasource keeps the H2 default of an empty user instead of {@code sa}.
     *
     * @param name directory name, one per test class or group of classes
     * @return open connection, the caller closes it
     */
    static java.sql.Connection open(String name) throws java.sql.SQLException {
        return java.sql.DriverManager.getConnection(url(name), "", "");
    }

    /** Removes a directory left behind by a previous run; a file database must start clean. */
    private static void deleteRecursively(Path directory) {
        if (!Files.exists(directory)) {
            return;
        }
        try (var paths = Files.walk(directory)) {
            paths.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (java.io.IOException e) {
                    throw new IllegalStateException("Cannot reset " + path, e);
                }
            });
        } catch (java.io.IOException e) {
            throw new IllegalStateException("Cannot reset " + directory, e);
        }
    }
}
