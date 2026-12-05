package ac.core.service.cases;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Expression language of the batch case list: parsing, scopes and the operators of query.js. */
class CaseQueryTest {

    private static CaseQuery.Row row(String caseId, String key, Map<String, String> values,
            Map<String, String> normalized, List<String> formulas) {
        return new CaseQuery.Row() {
            @Override
            public String testCaseId() {
                return caseId;
            }

            @Override
            public String keyValue() {
                return key;
            }

            @Override
            public String value(String fieldKey) {
                return values.get(fieldKey);
            }

            @Override
            public String normalized(String fieldKey) {
                return normalized.get(fieldKey);
            }

            @Override
            public String formula(String fieldKey) {
                return formulas.isEmpty() ? null : formulas.get(0);
            }

            @Override
            public Collection<String> fieldKeys() {
                return values.keySet();
            }

            @Override
            public Collection<String> formulas() {
                return formulas;
            }

            @Override
            public String resolveField(String name) {
                String lowered = name.trim().toLowerCase(java.util.Locale.ROOT);
                return switch (lowered) {
                    case "trade id", "tradeid", "ti" -> "tradeId";
                    case "trade date" -> "tradeDate";
                    case "remark", "remarks" -> "remarks";
                    default -> values.containsKey(lowered) ? lowered : null;
                };
            }
        };
    }

    private static CaseQuery.Row sample() {
        Map<String, String> values = new LinkedHashMap<>();
        values.put("tradeId", "TRD-0001");
        values.put("notional", "1,500");
        values.put("tradeDate", "09.11.2026");
        values.put("direction", "BUY");
        values.put("remarks", "");
        Map<String, String> normalized = new LinkedHashMap<>();
        normalized.put("tradeDate", "2026-11-09");
        // the normalized copy of a decimal is the bare number, so a symbolic comparison reads it
        normalized.put("notional", "1500");
        return row("TC-ABC123", "TRD-0001", values, normalized, List.of());
    }

    @Test
    void plainTextMatchesTheCaseIdAndTheKeyOnly() {
        CaseQuery query = CaseQuery.parse("trd");
        assertThat(query.advanced()).isFalse();
        assertThat(query.matches(sample())).isTrue();
        assertThat(CaseQuery.parse("abc123").matches(sample())).isTrue();
        // a bare word is not a value search: that is what value: is for
        assertThat(CaseQuery.parse("BUY").matches(sample())).isFalse();
        assertThat(CaseQuery.parse("value:contains:buy").matches(sample())).isTrue();
    }

    @Test
    void scopesReachTheIdTheKeyTheValuesAndTheFormulas() {
        assertThat(CaseQuery.parse("id:startswith:tc-").matches(sample())).isTrue();
        assertThat(CaseQuery.parse("key:eq:trd-0001").matches(sample())).isTrue();
        assertThat(CaseQuery.parse("key:eq:TRD-0002").matches(sample())).isFalse();
        assertThat(CaseQuery.parse("value:contains:usd").matches(sample())).isFalse();
        assertThat(CaseQuery.parse("value:contains:buy").matches(sample())).isTrue();
        assertThat(CaseQuery.parse("formula:contains:sum").matches(sample())).isFalse();
    }

    @Test
    void fieldReferenceAcceptsBracketsQuotesAndThePlainKey() {
        for (String text : List.of("[Trade ID]:contains:trd", "f(\"Trade ID\"):contains:trd",
                "f('Trade ID'):contains:trd", "field(\"Trade ID\"):contains:trd", "tradeid:contains:trd")) {
            CaseQuery query = CaseQuery.parse(text);
            assertThat(query.advanced()).as(text).isTrue();
            assertThat(query.matches(sample())).as(text).isTrue();
        }
        assertThat(CaseQuery.parse("f(\"Trade ID\"):eq:TRD-0001").matches(sample())).isTrue();
        assertThat(CaseQuery.parse("[Trade ID]:endswith:0001").matches(sample())).isTrue();
        assertThat(CaseQuery.parse("[Trade ID]:endswith:0002").matches(sample())).isFalse();
    }

    @Test
    void fieldNamesAreReportedForValidation() {
        assertThat(CaseQuery.parse("[Notional]:>1 [Trade Date]:date:2026-11").fieldNames())
                .containsExactly("Notional", "Trade Date");
        assertThat(CaseQuery.parse("value:empty:").fieldNames()).isEmpty();
    }

    @Test
    void operatorsMatchTheOnesOfTheVerticalView() {
        // decimal drops the thousands separator
        assertThat(CaseQuery.parse("[Notional]:decimal:>1000").matches(sample())).isTrue();
        assertThat(CaseQuery.parse("[Notional]:decimal:=1500").matches(sample())).isTrue();
        assertThat(CaseQuery.parse("[Notional]:decimal:<1000").matches(sample())).isFalse();
        // the symbolic form compares numbers too
        assertThat(CaseQuery.parse("[Notional]:>1000").matches(sample())).isTrue();
        // a date literal without a day covers the whole month, reading the normalized copy
        assertThat(CaseQuery.parse("[Trade Date]:date:2026-11").matches(sample())).isTrue();
        assertThat(CaseQuery.parse("[Trade Date]:date:2026-10").matches(sample())).isFalse();
        assertThat(CaseQuery.parse("[Trade Date]:date:>=2026-01-01").matches(sample())).isTrue();
        // text and numeric operators stay distinct
        assertThat(CaseQuery.parse("[Trade ID]:startswith:TRD").matches(sample())).isTrue();
        assertThat(CaseQuery.parse("[Trade ID]:regex:^TRD-\\d{4}$").matches(sample())).isTrue();
        assertThat(CaseQuery.parse("[Trade ID]:length:8").matches(sample())).isTrue();
    }

    @Test
    void emptyAndBlankAnswerForAFieldWithoutAValue() {
        assertThat(CaseQuery.parse("[Remark]:empty:").matches(sample())).isTrue();
        assertThat(CaseQuery.parse("[Remark]:empty:false").matches(sample())).isFalse();
        assertThat(CaseQuery.parse("[Remark]:blank:").matches(sample())).isTrue();
        assertThat(CaseQuery.parse("[Direction]:empty:").matches(sample())).isFalse();
        // the value scope walks every field, so one empty column is enough
        assertThat(CaseQuery.parse("value:empty:").matches(sample())).isTrue();
    }

    @Test
    void valueShapeTagsCoverThePresetFilter() {
        CaseQuery.Row padded = row("TC-1", "K-1", Map.of(
                "tradeId", "  TRD-1  ",
                "direction", "BUY\tSELL\nHOLD",
                "account", "ＡＢＣ，",
                "control", "a\u0001b",
                "plain", "A360"), Map.of(), List.of());

        assertThat(CaseQuery.parse("[Trade ID]:trim:").matches(padded)).isTrue();
        assertThat(CaseQuery.parse("[Direction]:trim:").matches(padded)).isFalse();
        assertThat(CaseQuery.parse("[Direction]:tab:").matches(padded)).isTrue();
        assertThat(CaseQuery.parse("[Direction]:newline:").matches(padded)).isTrue();
        assertThat(CaseQuery.parse("[Account]:fullwidth:").matches(padded)).isTrue();
        assertThat(CaseQuery.parse("[Account]:punct:").matches(padded)).isTrue();
        assertThat(CaseQuery.parse("[Control]:invisible:").matches(padded)).isTrue();
        assertThat(CaseQuery.parse("[Plain]:punct:").matches(padded)).isFalse();

        // every shape tag takes "false" to flip the test, like empty: / blank:
        assertThat(CaseQuery.parse("[Trade ID]:trim:false").matches(padded)).isFalse();
        assertThat(CaseQuery.parse("[Plain]:fullwidth:false").matches(padded)).isTrue();
        // the same tags answer through the value scope
        assertThat(CaseQuery.parse("value:tab:").matches(padded)).isTrue();
        assertThat(CaseQuery.parse("value:trim:").matches(sample())).isFalse();
    }

    @Test
    void negationAndSeveralConditions() {
        assertThat(CaseQuery.parse("!value:contains:buy").matches(sample())).isFalse();
        assertThat(CaseQuery.parse("not:value:contains:sell").matches(sample())).isTrue();
        assertThat(CaseQuery.parse("!key:eq:TRD-0002").matches(sample())).isTrue();
        assertThat(CaseQuery.parse("[Direction]:eq:BUY [Notional]:decimal:>1000").matches(sample())).isTrue();
        assertThat(CaseQuery.parse("[Direction]:eq:BUY [Notional]:decimal:>2000").matches(sample())).isFalse();
    }

    @Test
    void quotedValuesWithSpacesStayInOneToken() {
        CaseQuery.Row row = row("TC-1", "K-1",
                Map.of("direction", "SELL TO CLOSE"), Map.of(), List.of());
        assertThat(CaseQuery.parse("[Direction]:eq:\"SELL TO CLOSE\"").matches(row)).isTrue();
        assertThat(CaseQuery.parse("value:contains:\"to close\"").matches(row)).isTrue();
    }

    @Test
    void emptyQueryKeepsTheSqlPath() {
        assertThat(CaseQuery.parse(null).isEmpty()).isTrue();
        assertThat(CaseQuery.parse("   ").isEmpty()).isTrue();
        assertThat(CaseQuery.parse("   ").advanced()).isFalse();
    }

    @Test
    void tokenizerKeepsBracketsAndDropsQuotes() {
        assertThat(CaseQuery.tokenize("[Trade ID]:contains:TRD value:empty:"))
                .containsExactly("[Trade ID]:contains:TRD", "value:empty:");
        assertThat(CaseQuery.tokenize("contains:\"new trade\""))
                .containsExactly("contains:new trade");
        assertThat(CaseQuery.fieldReference("[Trade ID]:contains:TRD")).isEqualTo("Trade ID");
        assertThat(CaseQuery.afterFieldReference("[Trade ID]:contains:TRD")).isEqualTo("contains:TRD");
    }
}
