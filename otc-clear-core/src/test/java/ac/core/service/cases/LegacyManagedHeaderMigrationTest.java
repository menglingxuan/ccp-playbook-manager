package ac.core.service.cases;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Header renaming rules of the legacy sample columns, without a database. */
class LegacyManagedHeaderMigrationTest {

    @Test
    void theSampleNamesMoveToTheirCurrentNames() {
        Map<String, String> renames = LegacyManagedHeaderMigration.renames(
                List.of("_TestCaseId", "_Remarks", "Trade ID"));

        assertThat(renames).containsExactly(
                Map.entry("_TestCaseId", "Case Id"),
                Map.entry("_Remarks", "Remark"));
    }

    @Test
    void aDefinitionWithoutTheSampleNamesIsLeftAlone() {
        assertThat(LegacyManagedHeaderMigration.renames(
                List.of("Case Id", "Remark", "Trade ID"))).isEmpty();
        assertThat(LegacyManagedHeaderMigration.renames(List.of())).isEmpty();
    }

    @Test
    void aColumnThatAlreadyUsesTheTargetNameKeepsBothColumns() {
        // the user already declared "Remark", so renaming "_Remarks" would create a duplicate header
        Map<String, String> renames = LegacyManagedHeaderMigration.renames(
                List.of("_Remarks", "Remark", "_TestCaseId"));

        assertThat(renames).containsExactly(Map.entry("_TestCaseId", "Case Id"));
    }

    @Test
    void aBlankOrNullHeaderIsIgnored() {
        assertThat(LegacyManagedHeaderMigration.renames(
                java.util.Arrays.asList(null, "  ", "_Remarks"))).hasSize(1);
    }
}
