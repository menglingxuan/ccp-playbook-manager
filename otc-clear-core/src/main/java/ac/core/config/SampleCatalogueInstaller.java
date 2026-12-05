package ac.core.config;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Installs the sample catalogue database into a tenant directory.
 *
 * <p>The sample catalogue is not part of the code: {@code seed/sample-catalogue.mv.db} is a prepared
 * tenant database (definitions and dictionaries only) that the launcher copies to
 * {@code tenants/<id>/db/otc.mv.db} before the context starts. Copying happens only when the switch
 * is on and the tenant has no database yet, so an existing catalogue is never replaced.
 */
public final class SampleCatalogueInstaller {

    /** Classpath location of the prepared tenant database. */
    public static final String SAMPLE_RESOURCE = "/seed/sample-catalogue.mv.db";

    /** Property that asks for the sample database, read before the context exists. */
    public static final String SWITCH = "app.seed.sample-catalogue";

    /** Name the datasource expects inside the {@code db} folder of a tenant. */
    private static final String DATABASE_FILE = "otc.mv.db";

    /** Outcome of one install attempt. */
    public enum Status {

        /** The sample database was copied into the tenant. */
        INSTALLED,
        /** The tenant already has a database, so nothing was touched. */
        KEPT,
        /** The switch is off. */
        DISABLED,
        /** The sample database could not be installed. */
        FAILED
    }

    /**
     * Result of one install attempt.
     *
     * @param status      what happened
     * @param database    database file of the tenant, {@code null} when disabled
     * @param problem     reason of a failure, {@code null} otherwise
     */
    public record Report(Status status, Path database, String problem) {
    }

    private SampleCatalogueInstaller() {
    }

    /**
     * Copies the sample database into the tenant when it is asked for and the tenant is empty.
     *
     * @param tenantDirectory tenant directory, {@code <dataRoot>/tenants/<id>}
     * @param requested       value of {@link #SWITCH}
     * @return what happened
     */
    public static Report install(Path tenantDirectory, boolean requested) {
        if (!requested) {
            return new Report(Status.DISABLED, null, null);
        }
        Path target = tenantDirectory.resolve("db").resolve(DATABASE_FILE);
        if (Files.exists(target)) {
            return new Report(Status.KEPT, target, null);
        }
        try (InputStream sample = SampleCatalogueInstaller.class.getResourceAsStream(SAMPLE_RESOURCE)) {
            if (sample == null) {
                return new Report(Status.FAILED, target,
                        "the sample database " + SAMPLE_RESOURCE + " is missing from the classpath");
            }
            Files.createDirectories(target.getParent());
            Files.copy(sample, target, StandardCopyOption.REPLACE_EXISTING);
            return new Report(Status.INSTALLED, target, null);
        } catch (IOException e) {
            return new Report(Status.FAILED, target, e.toString());
        }
    }

    /**
     * Reads {@link #SWITCH} from the JVM properties or the command line, the way the launcher has to
     * know it before the Spring context exists.
     *
     * @param args raw command line arguments
     * @return true when the sample database was asked for
     */
    public static boolean requested(String[] args) {
        String value = System.getProperty(SWITCH);
        String prefix = "--" + SWITCH + "=";
        for (String arg : args == null ? new String[0] : args) {
            if (arg != null && arg.startsWith(prefix)) {
                value = arg.substring(prefix.length());
            }
        }
        return value != null && Boolean.parseBoolean(value.trim());
    }
}
