package ac.domain.product;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import org.junit.jupiter.api.Test;

class FieldFormatsTest {

    private static FieldDef field(FieldType type, String spec) {
        return FieldDef.of("value", 1, "Value", List.of(), type, FieldRole.BUSINESS, false, true,
                spec, "", 1);
    }

    @Test
    void everyNormalizedTypeOffersFormats() {
        for (FieldType type : FieldType.values()) {
            if (type == FieldType.TEXT || type == FieldType.ENUM) {
                assertThat(FieldFormats.supports(type)).isFalse();
                assertThat(FieldFormats.of(type)).isEmpty();
            } else {
                assertThat(FieldFormats.supports(type)).isTrue();
                assertThat(FieldFormats.of(type)).isNotEmpty();
            }
        }
        assertThat(FieldFormats.of(null)).isEmpty();
    }

    @Test
    void predefinedSpecsAreConsistent() {
        FieldFormats.groups().forEach(group -> group.formats().forEach(definition -> {
            assertThat(FieldFormats.typeOf(definition.spec())).contains(group.type());
            assertThat(FieldFormats.problemOf(group.type(), definition.spec())).isEmpty();
            assertThat(FieldFormats.bySpec(definition.spec())).isPresent();
        }));
        assertThat(FieldFormats.bySpec("  date|yyyy-MM-dd ")).isPresent();
        assertThat(FieldFormats.bySpec("DATE|yyyy-MM-dd'T'HH:mm:ss")).isEmpty();
    }

    @Test
    void specIsSelfDescribing() {
        assertThat(FieldFormats.typeOf("DATE|yyyy-MM-dd")).contains(FieldType.DATE);
        assertThat(FieldFormats.patternOf("DATE|yyyy-MM-dd")).isEqualTo("yyyy-MM-dd");
        assertThat(FieldFormats.typeOf("yyyy-MM-dd")).isEmpty();
        assertThat(FieldFormats.typeOf("DATE|")).isEmpty();
        assertThat(FieldFormats.typeOf("NOPE|yyyy")).isEmpty();
        assertThat(FieldFormats.isEmpty("  ")).isTrue();
    }

    @Test
    void rejectsSpecsThatDoNotFitTheType() {
        assertThat(FieldFormats.problemOf(FieldType.DATE, "DECIMAL|0.00"))
                .hasValueSatisfying(problem -> assertThat(problem).contains("DECIMAL"));
        assertThat(FieldFormats.problemOf(FieldType.TEXT, "DATE|yyyy-MM-dd")).isPresent();
        assertThat(FieldFormats.problemOf(FieldType.DATE, "DATE|")).isPresent();
        assertThat(FieldFormats.problemOf(FieldType.DATE, "DATE|'unclosed")).isPresent();
        assertThat(FieldFormats.problemOf(FieldType.DECIMAL, "DECIMAL|0.0x")).isPresent();
        assertThat(FieldFormats.problemOf(FieldType.BOOLEAN, "BOOLEAN|true")).isPresent();
        assertThat(FieldFormats.problemOf(FieldType.DATE, "")).isEmpty();
    }

    @Test
    void dateIsParsedStrictly() {
        FieldDef iso = field(FieldType.DATE, "DATE|yyyy-MM-dd");
        assertThat(FieldFormats.parse(iso, "2026-11-03")).isEqualTo(LocalDate.of(2026, 11, 3));
        // the automatic parser would read both of these, a declared format does not
        assertThatThrownBy(() -> FieldFormats.parse(iso, "03/11/2026"))
                .isInstanceOf(FieldFormatException.class);
        assertThatThrownBy(() -> FieldFormats.parse(iso, "20261103"))
                .isInstanceOf(FieldFormatException.class);
        assertThat(FieldFormats.parse(field(FieldType.DATE, "DATE|MM/dd/yyyy"), "11/03/2026"))
                .isEqualTo(LocalDate.of(2026, 11, 3));
    }

    @Test
    void timeAndTimestampFollowThePattern() {
        assertThat(FieldFormats.parse(field(FieldType.TIME, "TIME|HH:mm:ss"), "09:30:15"))
                .isEqualTo(LocalTime.of(9, 30, 15));
        assertThat(FieldFormats.parse(field(FieldType.TIME, "TIME|h:mm a"), "9:30 PM"))
                .isEqualTo(LocalTime.of(21, 30));
        assertThat(FieldFormats.parse(field(FieldType.DATETIME, "DATETIME|yyyy-MM-dd HH:mm:ss"),
                "2026-11-03 09:30:15")).isEqualTo(LocalDateTime.of(2026, 11, 3, 9, 30, 15));
        assertThatThrownBy(() -> FieldFormats.parse(field(FieldType.DATETIME, "DATETIME|yyyy-MM-dd HH:mm:ss"),
                "2026-11-03")).isInstanceOf(FieldFormatException.class);
    }

    @Test
    void numbersHonourGroupingAndFractionDigits() {
        assertThat(FieldFormats.parse(field(FieldType.DECIMAL, "DECIMAL|#,##0.00"), "1,000.00"))
                .isEqualTo(new BigDecimal("1000.00"));
        // the grouping mark is optional, the fraction digits are a maximum
        assertThat(FieldFormats.parse(field(FieldType.DECIMAL, "DECIMAL|#,##0.00"), "1000.5"))
                .isEqualTo(new BigDecimal("1000.5"));
        assertThatThrownBy(() -> FieldFormats.parse(field(FieldType.DECIMAL, "DECIMAL|0.00"), "1,000.00"))
                .isInstanceOf(FieldFormatException.class);
        assertThatThrownBy(() -> FieldFormats.parse(field(FieldType.DECIMAL, "DECIMAL|0.00"), "1.005"))
                .isInstanceOf(FieldFormatException.class);
        assertThat(FieldFormats.parse(field(FieldType.INTEGER, "INTEGER|#,##0"), "1,234")).isEqualTo(1234L);
        assertThatThrownBy(() -> FieldFormats.parse(field(FieldType.INTEGER, "INTEGER|0"), "1.5"))
                .isInstanceOf(FieldFormatException.class);
    }

    @Test
    void booleanUsesTheDeclaredTexts() {
        assertThat(FieldFormats.parse(field(FieldType.BOOLEAN, "BOOLEAN|1;0"), "1")).isEqualTo(Boolean.TRUE);
        assertThat(FieldFormats.parse(field(FieldType.BOOLEAN, "BOOLEAN|1;0"), "0")).isEqualTo(Boolean.FALSE);
        assertThatThrownBy(() -> FieldFormats.parse(field(FieldType.BOOLEAN, "BOOLEAN|1;0"), "yes"))
                .isInstanceOf(FieldFormatException.class);
        assertThat(FieldFormats.parse(field(FieldType.BOOLEAN, "BOOLEAN|true,yes;false,no"), "YES"))
                .isEqualTo(Boolean.TRUE);
    }

    @Test
    void theDefaultOfEachTypeIsTheFirstFormatItOffers() {
        assertThat(FieldFormats.defaultSpec(FieldType.INTEGER)).isEqualTo("INTEGER|#,##0");
        assertThat(FieldFormats.defaultSpec(FieldType.DECIMAL)).isEqualTo("DECIMAL|#,##0.*");
        assertThat(FieldFormats.defaultSpec(FieldType.DATE)).isEqualTo("DATE|yyyy-MM-dd");
        assertThat(FieldFormats.defaultSpec(FieldType.TIME)).isEqualTo("TIME|HH:mm:ss");
        assertThat(FieldFormats.defaultSpec(FieldType.DATETIME)).isEqualTo("DATETIME|yyyy-MM-dd HH:mm:ss");
        assertThat(FieldFormats.defaultSpec(FieldType.BOOLEAN)).isEqualTo("BOOLEAN|true,yes,y,1;false,no,n,0");
        assertThat(FieldFormats.defaultSpec(FieldType.TEXT)).isEmpty();
        assertThat(FieldFormats.defaultSpec(FieldType.ENUM)).isEmpty();
        FieldFormats.groups().forEach(group -> assertThat(group.formats().get(0).spec())
                .as(group.type().name())
                .isEqualTo(FieldFormats.defaultSpec(group.type())));
    }

    @Test
    void aFieldWithoutASpecIsReadWithTheDefaultOfItsType() {
        // no spec means the default, not "try every spelling"
        assertThat(FieldFormats.effectiveSpec(field(FieldType.DATE, ""))).isEqualTo("DATE|yyyy-MM-dd");
        assertThat(FieldFormats.effective(FieldType.DECIMAL, null)).isEqualTo("DECIMAL|#,##0.*");
        assertThatThrownBy(() -> FieldCodec.parse(field(FieldType.DATE, ""), "03/11/2026"))
                .isInstanceOf(FieldFormatException.class);
        assertThat(FieldCodec.parse(field(FieldType.DATE, ""), "2026-11-03"))
                .isEqualTo(LocalDate.of(2026, 11, 3));
    }

    @Test
    void theDecimalDefaultKeepsEveryPrecision() {
        FieldDef loose = field(FieldType.DECIMAL, "");
        assertThat(FieldFormats.parse(loose, "-0.0325")).isEqualTo(new BigDecimal("-0.0325"));
        assertThat(FieldFormats.parse(loose, "1,234.5678901234"))
                .isEqualTo(new BigDecimal("1234.5678901234"));
        assertThat(FieldFormats.parse(loose, "1.5E3")).isEqualTo(new BigDecimal("1.5E3"));
        // a declared precision stays a maximum
        assertThatThrownBy(() -> FieldFormats.parse(field(FieldType.DECIMAL, "DECIMAL|#,##0.00"), "1.234"))
                .isInstanceOf(FieldFormatException.class);
    }

    @Test
    void theOptionalFractionOfASecondFitsAClockPattern() {
        FieldDef stamp = field(FieldType.DATETIME, "DATETIME|yyyy-MM-dd HH:mm:ss");
        assertThat(FieldFormats.parse(stamp, "2026-11-09 20:34:00"))
                .isEqualTo(LocalDateTime.of(2026, 11, 9, 20, 34, 0));
        assertThat(FieldFormats.parse(stamp, "2026-11-09 20:34:00.970"))
                .isEqualTo(LocalDateTime.of(2026, 11, 9, 20, 34, 0, 970_000_000));
        // the separator stays part of the pattern
        assertThatThrownBy(() -> FieldFormats.parse(stamp, "2026-11-09T20:34:00"))
                .isInstanceOf(FieldFormatException.class);
        assertThat(FieldFormats.parse(field(FieldType.TIME, "TIME|HH:mm:ss"), "09:30:15.5"))
                .isEqualTo(LocalTime.of(9, 30, 15, 500_000_000));
    }

    @Test
    void declaredFormatDrivesTheCodec() {
        assertThat(FieldCodec.parse(field(FieldType.DATE, "DATE|dd/MM/yyyy"), "03/11/2026"))
                .isEqualTo(LocalDate.of(2026, 11, 3));
        assertThatThrownBy(() -> FieldCodec.parse(field(FieldType.DATE, "DATE|dd/MM/yyyy"), "2026-11-03"))
                .isInstanceOf(FieldFormatException.class);
        // a blank cell stays blank, so the required flag decides whether it is an error
        assertThat(FieldCodec.parse(field(FieldType.DATE, "DATE|dd/MM/yyyy"), "  ")).isNull();
        // an empty spec falls back to the default of the type, never to another spelling
        assertThat(FieldCodec.parse(field(FieldType.DATE, ""), "2026-11-03"))
                .isEqualTo(LocalDate.of(2026, 11, 3));
        assertThatThrownBy(() -> FieldCodec.parse(field(FieldType.DATE, ""), "2026/11/03"))
                .isInstanceOf(FieldFormatException.class);
    }
}
