package ac.core.service.cases;

import static org.assertj.core.api.Assertions.assertThat;

import ac.core.persistence.ProductRepository.ProductFieldRow;
import ac.core.service.meta.RequiredMeta;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Key rewriting of the managed column migration, without a database. */
class ManagedColumnKeyMigrationTest {

    private static ProductFieldRow field(String fieldKey, String header, String roleId) {
        return new ProductFieldRow("id-" + fieldKey, "default", "product", null, fieldKey, header, header,
                List.of(), RequiredMeta.TEXT_ID, roleId, List.of(), false, true, false, 1, null, "", "",
                null, false);
    }

    private static ProductFieldRow managed(String fieldKey, String header) {
        return field(fieldKey, header, RequiredMeta.MANAGED_ID);
    }

    private static ProductFieldRow trade(String fieldKey, String header) {
        return field(fieldKey, header, RequiredMeta.BUSINESS_ID);
    }

    @Test
    void aLegacyNameMovesToTheDeclaredHeader() {
        Map<String, String> renames = ManagedColumnKeyMigration.renames(List.of(
                managed("remarks", "Remark"),
                managed("caseId", "Case Id"),
                trade("tradeRef", "Trade Ref")));

        assertThat(renames).containsExactly(
                Map.entry("_Remarks", "Remark"),
                Map.entry("_TestCaseId", "Case Id"));
    }

    @Test
    void aHeaderThatIsAlreadyTheKeyNeedsNoRename() {
        assertThat(ManagedColumnKeyMigration.renames(List.of(
                managed("remarks", "_Remarks"),
                managed("testCaseId", "_TestCaseId"),
                managed("order", "Order No")))).isEmpty();
    }

    @Test
    void duplicatedNamesKeepTheirOwnColumn() {
        // "Remark" took the fixed key first, so the literal column was pushed to the "#2" variant
        Map<String, String> renames = ManagedColumnKeyMigration.renames(List.of(
                managed("remarks", "Remark"),
                managed("remarksLiteral", "_Remarks")));

        assertThat(renames).containsExactly(
                Map.entry("_Remarks", "Remark"),
                Map.entry("_Remarks#2", "_Remarks"));
    }

    @Test
    void theValuesFollowTheirKeys() {
        Map<String, String> values = new LinkedHashMap<>();
        values.put("_Remarks", "first");
        values.put("_Remarks#2", "second");
        values.put("Note", "third");
        Map<String, String> renames = new LinkedHashMap<>();
        renames.put("_Remarks", "Remark");
        renames.put("_Remarks#2", "_Remarks");

        // the two keys swap places, so the rewrite reads every value before it writes any key
        assertThat(ManagedColumnKeyMigration.renamed(values, renames)).containsExactly(
                Map.entry("Remark", "first"),
                Map.entry("_Remarks", "second"),
                Map.entry("Note", "third"));
    }

    @Test
    void legacyKeysUseTheSameDeduplication() {
        Set<String> used = new LinkedHashSet<>();
        assertThat(ManagedColumnKeyMigration.legacyStorageKey("Remarks", used)).isEqualTo("_Remarks");
        used.add("_Remarks");
        assertThat(ManagedColumnKeyMigration.legacyStorageKey("note", used)).isEqualTo("_Remarks#2");
        used.add("_Remarks#2");
        assertThat(ManagedColumnKeyMigration.legacyStorageKey("Case Id", used)).isEqualTo("_TestCaseId");
        assertThat(ManagedColumnKeyMigration.legacyStorageKey("Order No", Set.of())).isEqualTo("Order No");
        assertThat(ManagedColumnKeyMigration.legacyStorageKey("  ", Set.of())).isEqualTo("Column");
    }
}
