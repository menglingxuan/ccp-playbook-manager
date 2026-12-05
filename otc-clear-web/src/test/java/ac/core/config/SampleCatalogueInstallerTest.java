package ac.core.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Installation of the sample catalogue database: the switch never overwrites a tenant that already
 * owns a database, and a tenant without one receives the shipped file.
 */
class SampleCatalogueInstallerTest {

    @TempDir
    Path directory;

    @Test
    void installsTheSampleDatabaseIntoAnEmptyTenant() throws IOException {
        Path tenant = directory.resolve("tenants").resolve("acme");

        SampleCatalogueInstaller.Report report = SampleCatalogueInstaller.install(tenant, true);

        assertThat(report.status()).isEqualTo(SampleCatalogueInstaller.Status.INSTALLED);
        assertThat(report.database()).isEqualTo(tenant.resolve("db").resolve("otc.mv.db"));
        assertThat(Files.size(report.database())).as("sample database size").isPositive();
        // the file is a real H2 database: it starts with the MVStore header
        byte[] head = new byte[2];
        try (var in = Files.newInputStream(report.database())) {
            assertThat(in.read(head)).isEqualTo(2);
        }
        assertThat(new String(head, StandardCharsets.ISO_8859_1)).isEqualTo("H:");
    }

    @Test
    void keepsTheDatabaseOfAnExistingTenant() throws IOException {
        Path tenant = directory.resolve("tenants").resolve("acme");
        Path database = tenant.resolve("db").resolve("otc.mv.db");
        Files.createDirectories(database.getParent());
        Files.writeString(database, "already here", StandardCharsets.UTF_8);

        SampleCatalogueInstaller.Report report = SampleCatalogueInstaller.install(tenant, true);

        assertThat(report.status()).isEqualTo(SampleCatalogueInstaller.Status.KEPT);
        assertThat(Files.readString(database, StandardCharsets.UTF_8)).isEqualTo("already here");
    }

    @Test
    void doesNothingWhenTheSwitchIsOff() {
        Path tenant = directory.resolve("tenants").resolve("acme");

        SampleCatalogueInstaller.Report report = SampleCatalogueInstaller.install(tenant, false);

        assertThat(report.status()).isEqualTo(SampleCatalogueInstaller.Status.DISABLED);
        assertThat(directory.resolve("tenants")).doesNotExist();
    }

    @Test
    void readsTheSwitchFromTheJvmPropertyAndTheCommandLine() {
        String previous = System.getProperty(SampleCatalogueInstaller.SWITCH);
        try {
            System.clearProperty(SampleCatalogueInstaller.SWITCH);
            assertThat(SampleCatalogueInstaller.requested(new String[0])).isFalse();

            System.setProperty(SampleCatalogueInstaller.SWITCH, "true");
            assertThat(SampleCatalogueInstaller.requested(new String[0])).isTrue();

            // the command line wins over the property, so a script can switch it off again
            assertThat(SampleCatalogueInstaller.requested(
                    new String[] {"--app.seed.sample-catalogue=false"})).isFalse();
        } finally {
            if (previous == null) {
                System.clearProperty(SampleCatalogueInstaller.SWITCH);
            } else {
                System.setProperty(SampleCatalogueInstaller.SWITCH, previous);
            }
        }
    }
}
