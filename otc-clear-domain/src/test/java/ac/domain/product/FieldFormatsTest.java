package ac.domain.product;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneOffset;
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
    void aTwoDigitYearIsReadInThe2000To2099Window() {
        assertThat(FieldFormats.parse(field(FieldType.DATE, "DATE|dd/MM/yy"), "03/11/26"))
                .isEqualTo(LocalDate.of(2026, 11, 3));
        assertThat(FieldFormats.parse(field(FieldType.DATE, "DATE|MM/dd/yy"), "11/03/99"))
                .isEqualTo(LocalDate.of(2099, 11, 3));
        assertThat(FieldFormats.parse(field(FieldType.DATE, "DATE|dd.MM.yy"), "09.11.26"))
                .isEqualTo(LocalDate.of(2026, 11, 9));
        assertThat(FieldFormats.parse(field(FieldType.DATE, "DATE|yy-MM-dd"), "26-11-03"))
                .isEqualTo(LocalDate.of(2026, 11, 3));
        assertThat(FieldFormats.parse(field(FieldType.DATE, "DATE|yyMMdd"), "261103"))
                .isEqualTo(LocalDate.of(2026, 11, 3));
        // the pattern fixes the width, so a four digit year is not swallowed
        assertThatThrownBy(() -> FieldFormats.parse(field(FieldType.DATE, "DATE|dd/MM/yy"), "03/11/2026"))
                .isInstanceOf(FieldFormatException.class);
        assertThat(FieldFormats.parse(field(FieldType.DATETIME, "DATETIME|dd/MM/yy HH:mm:ss"),
                "03/11/26 09:30:15")).isEqualTo(LocalDateTime.of(2026, 11, 3, 9, 30, 15));
        assertThat(FieldFormats.parse(field(FieldType.DATETIME, "DATETIME|yyMMddHHmmss"),
                "261103093015")).isEqualTo(LocalDateTime.of(2026, 11, 3, 9, 30, 15));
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
    void parsesTheAdditionalClockSpellings() {
        assertThat(FieldFormats.parse(field(FieldType.TIME, "TIME|HHmmss"), "093015"))
                .isEqualTo(LocalTime.of(9, 30, 15));
        assertThat(FieldFormats.parse(field(FieldType.TIME, "TIME|HH.mm.ss"), "09.30.15"))
                .isEqualTo(LocalTime.of(9, 30, 15));
        assertThatThrownBy(() -> FieldFormats.parse(field(FieldType.TIME, "TIME|HHmmss"), "09:30:15"))
                .isInstanceOf(FieldFormatException.class);
        // the sample values keep day and month apart, so the two slash orders cannot be confused
        assertThat(FieldFormats.parse(field(FieldType.DATETIME, "DATETIME|MM/dd/yyyy HH:mm:ss"),
                "11/09/2026 20:34:00")).isEqualTo(LocalDateTime.of(2026, 11, 9, 20, 34));
        assertThat(FieldFormats.parse(field(FieldType.DATETIME, "DATETIME|dd/MM/yyyy HH:mm:ss"),
                "09/11/2026 20:34:00")).isEqualTo(LocalDateTime.of(2026, 11, 9, 20, 34));
        assertThatThrownBy(() -> FieldFormats.parse(field(FieldType.DATETIME, "DATETIME|dd/MM/yyyy HH:mm:ss"),
                "2026-11-09 20:34:00")).isInstanceOf(FieldFormatException.class);
    }

    @Test
    void parsesTheWiderSetOfDateAndTimeSpellings() {
        assertThat(FieldFormats.parse(field(FieldType.DATE, "DATE|MMM d, yyyy"), "Nov 9, 2026"))
                .isEqualTo(LocalDate.of(2026, 11, 9));
        assertThat(FieldFormats.parse(field(FieldType.DATE, "DATE|dd.MM.yyyy"), "09.11.2026"))
                .isEqualTo(LocalDate.of(2026, 11, 9));
        assertThat(FieldFormats.parse(field(FieldType.DATE, "DATE|yyyy年M月d日"), "2026年11月9日"))
                .isEqualTo(LocalDate.of(2026, 11, 9));
        assertThatThrownBy(() -> FieldFormats.parse(field(FieldType.DATE, "DATE|dd.MM.yyyy"), "2026-11-09"))
                .isInstanceOf(FieldFormatException.class);

        assertThat(FieldFormats.parse(field(FieldType.TIME, "TIME|HH:mm"), "20:34"))
                .isEqualTo(LocalTime.of(20, 34));
        assertThat(FieldFormats.parse(field(FieldType.TIME, "TIME|HHmm"), "2034"))
                .isEqualTo(LocalTime.of(20, 34));
        assertThat(FieldFormats.parse(field(FieldType.TIME, "TIME|hh:mm:ss a"), "08:34:00 PM"))
                .isEqualTo(LocalTime.of(20, 34));
        assertThat(FieldFormats.parse(field(FieldType.TIME, "TIME|HH时mm分ss秒"), "20时34分00秒"))
                .isEqualTo(LocalTime.of(20, 34));
        assertThat(FieldFormats.parse(field(FieldType.TIME, "TIME|HH:mm:ss.SSSSSS"), "20:34:00.123456"))
                .isEqualTo(LocalTime.of(20, 34, 0, 123_456_000));

        assertThat(FieldFormats.parse(field(FieldType.DATETIME, "DATETIME|yyyy-MM-dd HH:mm"),
                "2026-11-09 20:34")).isEqualTo(LocalDateTime.of(2026, 11, 9, 20, 34));
        assertThat(FieldFormats.parse(field(FieldType.DATETIME, "DATETIME|yyyy/MM/dd HH:mm:ss"),
                "2026/11/09 20:34:00")).isEqualTo(LocalDateTime.of(2026, 11, 9, 20, 34));
        assertThat(FieldFormats.parse(field(FieldType.DATETIME, "DATETIME|dd.MM.yyyy HH:mm:ss"),
                "09.11.2026 20:34:00")).isEqualTo(LocalDateTime.of(2026, 11, 9, 20, 34));
        assertThat(FieldFormats.parse(field(FieldType.DATETIME, "DATETIME|yyyy年M月d日 HH:mm:ss"),
                "2026年11月9日 20:34:00")).isEqualTo(LocalDateTime.of(2026, 11, 9, 20, 34));
        assertThat(FieldFormats.parse(field(FieldType.DATETIME, "DATETIME|yyyyMMddHHmmss"),
                "20261109203400")).isEqualTo(LocalDateTime.of(2026, 11, 9, 20, 34));
        assertThat(FieldFormats.parse(field(FieldType.DATETIME, "DATETIME|MM/dd/yyyy h:mm a"),
                "11/09/2026 8:34 PM")).isEqualTo(LocalDateTime.of(2026, 11, 9, 20, 34));

        // both ISO variants with an offset keep their fraction and land in UTC
        assertThat(FieldFormats.parse(field(FieldType.DATETIME, "DATETIME|yyyy-MM-dd'T'HH:mm:ss.SSSZ"),
                "2026-11-09T20:34:00.970+0800"))
                .isEqualTo(LocalDateTime.of(2026, 11, 9, 12, 34, 0, 970_000_000));
        assertThat(FieldFormats.parse(field(FieldType.DATETIME, "DATETIME|yyyy-MM-dd'T'HH:mm:ssXXX"),
                "2026-11-09T20:34:00+08:00")).isEqualTo(LocalDateTime.of(2026, 11, 9, 12, 34));
        assertThat(FieldFormats.parse(field(FieldType.DATETIME, "DATETIME|yyyy-MM-dd'T'HH:mm:ssXXX"),
                "2026-11-09T20:34:00Z")).isEqualTo(LocalDateTime.of(2026, 11, 9, 20, 34));
    }

    @Test
    void aZoneOffsetIsNormalizedToUtc() {
        FieldDef offset = field(FieldType.DATETIME, "DATETIME|yyyy-MM-dd'T'HH:mm:ssZ");
        assertThat(FieldFormats.parse(offset, "2026-11-09T20:34:00+0800"))
                .isEqualTo(LocalDateTime.of(2026, 11, 9, 12, 34));
        assertThat(FieldFormats.parse(offset, "2026-11-09T20:34:00+0000"))
                .isEqualTo(LocalDateTime.of(2026, 11, 9, 20, 34));
        // the offset is part of the pattern, so a text without it does not fit
        assertThatThrownBy(() -> FieldFormats.parse(offset, "2026-11-09T20:34:00"))
                .isInstanceOf(FieldFormatException.class);
        assertThat(FieldFormats.problemOf(FieldType.DATETIME, "DATETIME|yyyy-MM-dd'T'HH:mm:ssZ")).isEmpty();
    }

    @Test
    void epochTimestampsAreSecondsOrMilliseconds() {
        assertThat(FieldFormats.defaultSpec(FieldType.TIMESTAMP)).isEqualTo("TIMESTAMP|s");
        long seconds = 1_794_268_440L;
        assertThat(FieldFormats.parse(field(FieldType.TIMESTAMP, "TIMESTAMP|s"), String.valueOf(seconds)))
                .isEqualTo(LocalDateTime.ofInstant(Instant.ofEpochSecond(seconds), ZoneOffset.UTC));
        assertThat(FieldFormats.parse(field(FieldType.TIMESTAMP, "TIMESTAMP|ms"),
                String.valueOf(seconds * 1000)))
                .isEqualTo(LocalDateTime.ofInstant(Instant.ofEpochSecond(seconds), ZoneOffset.UTC));
        assertThatThrownBy(() -> FieldFormats.parse(field(FieldType.TIMESTAMP, "TIMESTAMP|s"), "17.5"))
                .isInstanceOf(FieldFormatException.class);
        assertThatThrownBy(() -> FieldFormats.parse(field(FieldType.TIMESTAMP, "TIMESTAMP|ms"), "soon"))
                .isInstanceOf(FieldFormatException.class);
        assertThat(FieldFormats.problemOf(FieldType.TIMESTAMP, "TIMESTAMP|h")).isPresent();
        assertThat(FieldFormats.problemOf(FieldType.TIMESTAMP, "TIMESTAMP|ms")).isEmpty();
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
