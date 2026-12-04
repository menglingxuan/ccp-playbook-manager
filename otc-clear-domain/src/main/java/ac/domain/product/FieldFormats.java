package ac.domain.product;

import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoField;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Value formats a field may declare, and the parsers behind them.
 *
 * <p>A format is stored on the field as a self describing spec, {@code TYPE|pattern}, so the field
 * keeps working even when the dictionary entry that offered the format is renamed or removed:
 *
 * <ul>
 *   <li>{@code DATE|yyyy-MM-dd}, {@code TIME|HH:mm:ss}, {@code DATETIME|yyyy-MM-dd HH:mm:ss} — a
 *       {@link DateTimeFormatter} pattern;</li>
 *   <li>{@code INTEGER|#,##0}, {@code DECIMAL|#,##0.00} — a number pattern; a {@code #,} prefix makes
 *       the grouping mark optional, the fraction digits are a maximum and {@code .*} means any
 *       number of digits;</li>
 *   <li>{@code BOOLEAN|true;false} — accepted texts for true and false, split by {@code ;}.</li>
 * </ul>
 *
 * <p>A pattern that spells a two digit year ({@code yy}) resolves it into 2000–2099, the window of
 * {@link DateTimeFormatter}; the normalized copy always keeps the full ISO year.
 *
 * <p>Every type that stores a normalized copy has a format, so the parser is never guessed: the
 * value type offers a fixed list of formats and each of them names exactly one spelling. The first
 * format of a type is its default, which is what a field without a stored spec is read with. A blank
 * text stays blank (whether that is allowed is the required flag of the field).
 */
public final class FieldFormats {

    /** Separates the value type from the pattern inside a stored spec. */
    public static final char SEPARATOR = '|';

    /**
     * One format offered in the user interface.
     *
     * @param label display label, usually the pattern itself
     * @param spec  stored value, {@code TYPE|pattern}
     * @param note  short explanation shown with the option
     */
    public record Definition(String label, String spec, String note) {
    }

    /** Formats of one value type, in display order. */
    public record Group(FieldType type, List<Definition> formats) {

        public Group {
            formats = List.copyOf(formats);
        }
    }

    /** Compiled temporal patterns, keyed by {@code TYPE|pattern}, so one import compiles each once. */
    private static final Map<String, DateTimeFormatter> COMPILED = new ConcurrentHashMap<>();

    private static final List<Group> PREDEFINED = List.of(
            new Group(FieldType.INTEGER, List.of(
                    new Definition("1,000", "INTEGER|#,##0", "千分位整数，逗号可省略"),
                    new Definition("1000", "INTEGER|0", "普通整数，允许正负号"))),
            new Group(FieldType.DECIMAL, List.of(
                    new Definition("任意小数", "DECIMAL|#,##0.*", "千分位小数，小数位不限"),
                    new Definition("1000.00", "DECIMAL|0.00", "定点小数，两位小数"),
                    new Definition("1,000.00", "DECIMAL|#,##0.00", "千分位小数，逗号可省略"),
                    new Definition("0.0000", "DECIMAL|0.0000", "四位小数，用于利率等"))),
            new Group(FieldType.DATE, List.of(
                    new Definition("yyyy-MM-dd", "DATE|yyyy-MM-dd", "ISO 日期"),
                    new Definition("MM/dd/yyyy", "DATE|MM/dd/yyyy", "月/日/年"),
                    new Definition("dd/MM/yyyy", "DATE|dd/MM/yyyy", "日/月/年"),
                    new Definition("yyyy/M/d", "DATE|yyyy/M/d", "斜杠日期，月日不补零"),
                    new Definition("yyyy.M.d", "DATE|yyyy.M.d", "点分日期，月日不补零"),
                    new Definition("yyyyMMdd", "DATE|yyyyMMdd", "紧凑八位日期"),
                    new Definition("dd MMM yyyy", "DATE|dd MMM yyyy", "英文月份缩写"),
                    new Definition("MMM d, yyyy", "DATE|MMM d, yyyy", "英文月份缩写在前，逗号分隔"),
                    new Definition("dd.MM.yyyy", "DATE|dd.MM.yyyy", "欧式点分日期，日在前"),
                    new Definition("yyyy年M月d日", "DATE|yyyy年M月d日", "中文年月日"),
                    new Definition("dd/MM/yy", "DATE|dd/MM/yy", "日/月/年，两位年份（= 20yy）"),
                    new Definition("MM/dd/yy", "DATE|MM/dd/yy", "月/日/年，两位年份（= 20yy）"),
                    new Definition("dd.MM.yy", "DATE|dd.MM.yy", "欧式点分日期，两位年份"),
                    new Definition("yy-MM-dd", "DATE|yy-MM-dd", "短横日期，两位年份"),
                    new Definition("yyMMdd", "DATE|yyMMdd", "紧凑六位日期，两位年份"))),
            new Group(FieldType.TIME, List.of(
                    new Definition("HH:mm:ss", "TIME|HH:mm:ss", "24 小时制到秒"),
                    new Definition("HH:mm:ss.SSS", "TIME|HH:mm:ss.SSS", "24 小时制到毫秒"),
                    new Definition("H:mm", "TIME|H:mm", "24 小时制到分，小时不补零"),
                    new Definition("h:mm a", "TIME|h:mm a", "12 小时制带 AM / PM"),
                    new Definition("HHmmss", "TIME|HHmmss", "紧凑六位时间"),
                    new Definition("HH.mm.ss", "TIME|HH.mm.ss", "点分时间"),
                    new Definition("HH:mm", "TIME|HH:mm", "24 小时制到分"),
                    new Definition("HHmm", "TIME|HHmm", "紧凑四位时间"),
                    new Definition("hh:mm:ss a", "TIME|hh:mm:ss a", "12 小时制补零到秒"),
                    new Definition("HH:mm:ss.SSSSSS", "TIME|HH:mm:ss.SSSSSS", "24 小时制到微秒"),
                    new Definition("HH时mm分ss秒", "TIME|HH时mm分ss秒", "中文时间"))),
            new Group(FieldType.DATETIME, List.of(
                    new Definition("yyyy-MM-dd HH:mm:ss", "DATETIME|yyyy-MM-dd HH:mm:ss",
                            "日期与时间，空格分隔"),
                    new Definition("yyyy-MM-dd HH:mm:ss.SSS", "DATETIME|yyyy-MM-dd HH:mm:ss.SSS",
                            "到毫秒"),
                    new Definition("yyyy-MM-dd'T'HH:mm:ss", "DATETIME|yyyy-MM-dd'T'HH:mm:ss",
                            "ISO 8601，T 分隔"),
                    new Definition("yyyy-MM-dd'T'HH:mm:ssZ", "DATETIME|yyyy-MM-dd'T'HH:mm:ssZ",
                            "带时区偏移（+0800），归一化副本换算成 UTC"),
                    new Definition("MM/dd/yyyy HH:mm:ss", "DATETIME|MM/dd/yyyy HH:mm:ss", "月/日/年 时:分:秒"),
                    new Definition("dd/MM/yyyy HH:mm:ss", "DATETIME|dd/MM/yyyy HH:mm:ss", "日/月/年 时:分:秒"),
                    new Definition("d/M/yyyy H:mm", "DATETIME|d/M/yyyy H:mm", "日/月/年 时:分"),
                    new Definition("yyyy-MM-dd HH:mm", "DATETIME|yyyy-MM-dd HH:mm", "日期与时间，到分钟"),
                    new Definition("yyyy/MM/dd HH:mm:ss", "DATETIME|yyyy/MM/dd HH:mm:ss", "斜杠日期 时:分:秒"),
                    new Definition("dd.MM.yyyy HH:mm:ss", "DATETIME|dd.MM.yyyy HH:mm:ss", "欧式点分日期 时:分:秒"),
                    new Definition("yyyy年M月d日 HH:mm:ss", "DATETIME|yyyy年M月d日 HH:mm:ss", "中文日期 时:分:秒"),
                    new Definition("yyyyMMddHHmmss", "DATETIME|yyyyMMddHHmmss", "紧凑十四位日期时间"),
                    new Definition("MM/dd/yyyy h:mm a", "DATETIME|MM/dd/yyyy h:mm a",
                            "月/日/年 + 12 小时制（AM / PM）"),
                    new Definition("yyyy-MM-dd'T'HH:mm:ss.SSSZ", "DATETIME|yyyy-MM-dd'T'HH:mm:ss.SSSZ",
                            "ISO 8601 到毫秒，带偏移（+0800），归一化副本换算成 UTC"),
                    new Definition("yyyy-MM-dd'T'HH:mm:ssXXX", "DATETIME|yyyy-MM-dd'T'HH:mm:ssXXX",
                            "ISO 8601 带冒号偏移（+08:00 或 Z），归一化副本换算成 UTC"),
                    new Definition("dd/MM/yy HH:mm:ss", "DATETIME|dd/MM/yy HH:mm:ss",
                            "日/月/年 时:分:秒，两位年份（= 20yy）"),
                    new Definition("MM/dd/yy HH:mm:ss", "DATETIME|MM/dd/yy HH:mm:ss",
                            "月/日/年 时:分:秒，两位年份"),
                    new Definition("dd.MM.yy HH:mm:ss", "DATETIME|dd.MM.yy HH:mm:ss",
                            "欧式点分日期 时:分:秒，两位年份"),
                    new Definition("yy-MM-dd HH:mm:ss", "DATETIME|yy-MM-dd HH:mm:ss",
                            "短横日期 时:分:秒，两位年份"),
                    new Definition("yyMMddHHmmss", "DATETIME|yyMMddHHmmss",
                            "紧凑十二位日期时间，两位年份"))),
            new Group(FieldType.TIMESTAMP, List.of(
                    new Definition("秒数", "TIMESTAMP|s", "1970-01-01T00:00:00Z 起的秒数"),
                    new Definition("毫秒数", "TIMESTAMP|ms", "1970-01-01T00:00:00Z 起的毫秒数"))),
            new Group(FieldType.BOOLEAN, List.of(
                    new Definition("常见写法", "BOOLEAN|true,yes,y,1;false,no,n,0",
                            "TRUE / FALSE、Y / N、1 / 0 均可，忽略大小写"),
                    new Definition("TRUE / FALSE", "BOOLEAN|true;false", "true / false，忽略大小写"),
                    new Definition("1 / 0", "BOOLEAN|1;0", "数字位"),
                    new Definition("true / yes / Y", "BOOLEAN|true,yes,y;false,no,n", "常见缩写与单词"))));

    private FieldFormats() {
    }

    /** Formats of every value type that carries a normalized copy, in display order. */
    public static List<Group> groups() {
        return PREDEFINED;
    }

    /** Formats of one value type, empty for text, enumerated and custom types. */
    public static List<Definition> of(FieldType type) {
        if (type == null) {
            return List.of();
        }
        return PREDEFINED.stream().filter(group -> group.type() == type).findFirst()
                .map(Group::formats).orElse(List.of());
    }

    /** Formats of one logical type, as a mutable list. */
    public static List<Definition> definitions(FieldType type) {
        return new ArrayList<>(of(type));
    }

    /**
     * Default format of a type: the first one it offers, empty for text and enumerated values.
     *
     * <p>A field that carries no spec is read with this format, so the parser of a normalized type is
     * never a guess.
     *
     * @param type logical type of the field
     */
    public static String defaultSpec(FieldType type) {
        List<Definition> definitions = of(type);
        return definitions.isEmpty() ? "" : definitions.get(0).spec();
    }

    /**
     * Format a spec is read with: the spec itself, or the default of the type when it is blank.
     *
     * @param type logical type of the field
     * @param spec stored spec, may be blank
     */
    public static String effective(FieldType type, String spec) {
        return isEmpty(spec) ? defaultSpec(type) : spec.trim();
    }

    /**
     * Format a field is read with: its own spec, or the default of its type when it carries none.
     *
     * @param field field definition
     */
    public static String effectiveSpec(FieldDef field) {
        return field == null ? "" : effective(field.type(), field.format());
    }

    /** Definition matching a stored spec, so the user interface can show its label. */
    public static Optional<Definition> bySpec(String spec) {
        if (isEmpty(spec)) {
            return Optional.empty();
        }
        String normalized = spec.trim();
        return PREDEFINED.stream().flatMap(group -> group.formats().stream())
                .filter(definition -> definition.spec().equalsIgnoreCase(normalized)).findFirst();
    }

    /** True when the spec is blank, which means the field is read with the default of its type. */
    public static boolean isEmpty(String spec) {
        return spec == null || spec.isBlank();
    }

    /** True when the type offers a format, which is every type that stores a normalized copy. */
    public static boolean supports(FieldType type) {
        return type != null && type != FieldType.TEXT && type != FieldType.ENUM;
    }

    /**
     * Value type a spec declares, empty when the spec is blank or malformed.
     *
     * @param spec stored value
     */
    public static Optional<FieldType> typeOf(String spec) {
        if (isEmpty(spec)) {
            return Optional.empty();
        }
        String raw = spec.trim();
        int at = raw.indexOf(SEPARATOR);
        if (at <= 0 || at == raw.length() - 1) {
            return Optional.empty();
        }
        try {
            return Optional.of(FieldType.valueOf(raw.substring(0, at).trim().toUpperCase(Locale.ROOT)));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /** Pattern part of a spec, empty when the spec carries none. */
    public static String patternOf(String spec) {
        if (isEmpty(spec)) {
            return "";
        }
        String raw = spec.trim();
        int at = raw.indexOf(SEPARATOR);
        return at < 0 ? raw : raw.substring(at + 1).trim();
    }

    /**
     * Checks that a spec can be stored on a field of the given type.
     *
     * @param type logical type of the field
     * @param spec stored value, blank means no format
     * @return problem text, empty when the pair is valid
     */
    public static Optional<String> problemOf(FieldType type, String spec) {
        if (isEmpty(spec)) {
            return Optional.empty();
        }
        if (!supports(type)) {
            return Optional.of("Type " + type + " has no value format");
        }
        Optional<FieldType> declared = typeOf(spec);
        if (declared.isEmpty()) {
            return Optional.of("Format '" + spec.trim() + "' is not 'TYPE|pattern'");
        }
        if (declared.get() != type) {
            return Optional.of("Format " + declared.get() + " does not fit a " + type + " field");
        }
        try {
            validate(type, patternOf(spec));
            return Optional.empty();
        } catch (IllegalArgumentException e) {
            return Optional.of("Format '" + spec.trim() + "' cannot be used: " + e.getMessage());
        }
    }

    /**
     * Strict conversion of one cell text with the format the field declares.
     *
     * @param field field carrying the spec, or the default of its type when it carries none
     * @param text  trimmed, non blank cell text
     * @return typed value
     * @throws FieldFormatException when the text does not match the declared format
     */
    public static Object parse(FieldDef field, String text) {
        FieldType type = field.type();
        String pattern = patternOf(effectiveSpec(field));
        try {
            return switch (type) {
                case INTEGER -> integer(field, pattern, text);
                case DECIMAL -> number(field, pattern, text);
                case DATE -> LocalDate.parse(text, temporal(type, pattern));
                case TIME -> LocalTime.parse(text, temporal(type, pattern));
                case DATETIME -> dateTime(field, pattern, text);
                case TIMESTAMP -> timestamp(field, pattern, text);
                case BOOLEAN -> bool(field, pattern, text);
                case TEXT, ENUM -> throw new IllegalArgumentException("Type " + type + " has no format");
            };
        } catch (DateTimeParseException | NumberFormatException e) {
            throw mismatch(field, text, pattern);
        }
    }

    /** Rejects a pattern the parser could not use, so a bad format never reaches a field. */
    static void validate(FieldType type, String pattern) {
        if (pattern.isBlank()) {
            throw new IllegalArgumentException("the pattern is empty");
        }
        switch (type) {
            case DATE, TIME, DATETIME -> temporal(type, pattern);
            case INTEGER, DECIMAL -> numberPattern(pattern);
            case TIMESTAMP -> timestampUnit(pattern);
            case BOOLEAN -> booleanPattern(pattern);
            default -> throw new IllegalArgumentException("type " + type + " has no format");
        }
    }

    /**
     * Compiles a date, time or timestamp pattern, once per {@code TYPE|pattern}.
     *
     * <p>A clock pattern accepts a fraction of a second even when it does not spell one, because the
     * cells of one column are written by the same tool with the same style and only the precision
     * differs; a pattern that spells {@code S} or carries a zone offset keeps its own precision.
     *
     * <p>Compilation is cached because one import parses every cell of a column with the same pattern.
     */
    private static DateTimeFormatter temporal(FieldType type, String pattern) {
        return COMPILED.computeIfAbsent(type.name() + SEPARATOR + pattern, key -> compile(type, pattern));
    }

    /** Compiles one pattern and proves it is usable by formatting a sample value with it. */
    private static DateTimeFormatter compile(FieldType type, String pattern) {
        DateTimeFormatter formatter = DateTimeFormatter.ofPattern(pattern, Locale.ROOT);
        boolean clock = type == FieldType.TIME || type == FieldType.DATETIME;
        if (clock && !pattern.contains("S") && !hasOffset(pattern)) {
            formatter = new DateTimeFormatterBuilder().append(formatter)
                    .optionalStart()
                    .appendFraction(ChronoField.NANO_OF_SECOND, 0, 9, true)
                    .optionalEnd()
                    .toFormatter(Locale.ROOT);
        }
        // compiling succeeds for a pattern that formats nothing, so a round trip proves it is usable
        switch (type) {
            case DATE -> LocalDate.of(2026, 11, 9).format(formatter);
            case TIME -> LocalTime.of(20, 34, 5).format(formatter);
            case DATETIME -> {
                if (hasOffset(pattern)) {
                    OffsetDateTime.of(2026, 11, 9, 0, 0, 0, 0, ZoneOffset.UTC).format(formatter);
                } else {
                    LocalDateTime.of(2026, 11, 9, 20, 34, 5).format(formatter);
                }
            }
            default -> throw new IllegalArgumentException("type " + type + " has no temporal pattern");
        }
        return formatter;
    }

    /** True when the pattern carries a zone offset, which a local date time cannot be formatted with. */
    private static boolean hasOffset(String pattern) {
        return pattern.indexOf('Z') >= 0 || pattern.indexOf('X') >= 0 || pattern.indexOf('x') >= 0;
    }

    /**
     * Parses a date with a clock time. A pattern with an offset is normalized to UTC, so values that
     * spell different offsets still sort as one timeline.
     */
    private static LocalDateTime dateTime(FieldDef field, String pattern, String text) {
        DateTimeFormatter formatter = temporal(FieldType.DATETIME, pattern);
        if (!hasOffset(pattern)) {
            return LocalDateTime.parse(text, formatter);
        }
        return OffsetDateTime.parse(text, formatter).withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime();
    }

    /**
     * Parses an epoch timestamp: seconds or milliseconds since 1970-01-01T00:00:00Z.
     *
     * @param pattern {@code s} or {@code ms}
     */
    private static LocalDateTime timestamp(FieldDef field, String pattern, String text) {
        boolean millis = timestampUnit(pattern);
        try {
            long value = Long.parseLong(text.trim());
            Instant instant = millis ? Instant.ofEpochMilli(value) : Instant.ofEpochSecond(value);
            return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
        } catch (NumberFormatException | DateTimeException e) {
            throw mismatch(field, text, pattern);
        }
    }

    /**
     * Validates the unit of an epoch timestamp pattern.
     *
     * @return true for milliseconds, false for seconds
     */
    private static boolean timestampUnit(String pattern) {
        String unit = pattern.trim().toLowerCase(Locale.ROOT);
        if ("ms".equals(unit)) {
            return true;
        }
        if ("s".equals(unit)) {
            return false;
        }
        throw new IllegalArgumentException("a timestamp pattern is 's' (seconds) or 'ms' (milliseconds)");
    }

    /**
     * Validates {@code [#,##]0[.0…]} and returns the count of fraction digits, {@code -1} for an
     * unlimited count.
     *
     * <p>The optional {@code #,##} prefix marks the thousands separator as allowed; Excel writes it
     * before the first digit group, so {@code #,##0} and {@code #,0} mean the same thing. The fraction
     * is either a run of zeros (that many digits at most) or a single {@code *} for "any number of
     * digits", which is the default of a decimal field.
     */
    private static int numberPattern(String pattern) {
        String remaining = pattern;
        while (!remaining.isEmpty() && (remaining.charAt(0) == '#' || remaining.charAt(0) == ',')) {
            remaining = remaining.substring(1);
        }
        int dot = remaining.indexOf('.');
        String whole = dot < 0 ? remaining : remaining.substring(0, dot);
        String fraction = dot < 0 ? "" : remaining.substring(dot + 1);
        boolean unlimited = "*".equals(fraction);
        if (!whole.matches("0+")
                || (dot >= 0 && !unlimited && (fraction.isEmpty() || !fraction.matches("0+")))) {
            throw new IllegalArgumentException(
                    "a number pattern is 0...[/0...|.*] with an optional #,## prefix");
        }
        return unlimited ? -1 : fraction.length();
    }

    /** True when the pattern allows the thousands separator. */
    private static boolean groupedNumber(String pattern) {
        return pattern.startsWith("#,");
    }

    private static void booleanPattern(String pattern) {
        int at = pattern.indexOf(';');
        if (at <= 0 || at == pattern.length() - 1) {
            throw new IllegalArgumentException("a boolean pattern is 'true,text;false,text'");
        }
    }

    private static Object integer(FieldDef field, String pattern, String text) {
        BigDecimal value = number(field, pattern, text);
        if (value.stripTrailingZeros().scale() > 0) {
            throw mismatch(field, text, pattern);
        }
        try {
            return value.longValueExact();
        } catch (ArithmeticException e) {
            throw new FieldFormatException(field.key(), text,
                    "Value '" + text + "' is out of the integer range");
        }
    }

    /**
     * Parses a number under a pattern: the grouping mark is optional, full width digits and inner
     * spaces are accepted, and the fraction may not exceed its digits ({@code .*} means no limit).
     */
    private static BigDecimal number(FieldDef field, String pattern, String text) {
        int maxFraction = numberPattern(pattern);
        boolean unlimitedFraction = maxFraction < 0;
        boolean grouped = groupedNumber(pattern);
        StringBuilder digits = new StringBuilder(text.length());
        int fraction = 0;
        boolean inFraction = false;
        boolean inExponent = false;
        for (int index = 0; index < text.length(); index++) {
            char raw = text.charAt(index);
            char c = raw >= '\uFF10' && raw <= '\uFF19' ? (char) (raw - 0xFEE0) : raw;
            if (c >= '0' && c <= '9') {
                digits.append(c);
                fraction += inFraction ? 1 : 0;
            } else if (c == '-' || c == '+') {
                if (index != 0 && !(inExponent && (text.charAt(index - 1) == 'e'
                        || text.charAt(index - 1) == 'E'))) {
                    throw mismatch(field, text, pattern);
                }
                digits.append(c);
            } else if ((c == 'e' || c == 'E') && unlimitedFraction && !inExponent) {
                inExponent = true;
                digits.append('e');
            } else if (c == ',' && grouped && !inFraction && !inExponent) {
                continue;
            } else if (c == '.') {
                if (inFraction || inExponent || (!unlimitedFraction && maxFraction == 0)) {
                    throw mismatch(field, text, pattern);
                }
                inFraction = true;
                digits.append('.');
            } else if (c == ' ' || c == '\'' || c == '\u00A0') {
                continue;
            } else {
                throw mismatch(field, text, pattern);
            }
        }
        String value = digits.toString();
        if (value.isEmpty() || value.equals("+") || value.equals("-")
                || (!unlimitedFraction && fraction > maxFraction)) {
            throw mismatch(field, text, pattern);
        }
        if (!unlimitedFraction) {
            return new BigDecimal(value);
        }
        // "any decimals" also means any decimal spelling, so a scientific exponent is accepted too
        if (!value.matches("[+-]?\\d+(\\.\\d*)?([eE][+-]?\\d+)?")) {
            throw mismatch(field, text, pattern);
        }
        try {
            return new BigDecimal(value);
        } catch (NumberFormatException e) {
            throw mismatch(field, text, pattern);
        }
    }

    private static Object bool(FieldDef field, String pattern, String text) {
        int at = pattern.indexOf(';');
        String value = text.trim().toLowerCase(Locale.ROOT).replace(" ", "");
        if (tokens(pattern.substring(0, at)).contains(value)) {
            return Boolean.TRUE;
        }
        if (tokens(pattern.substring(at + 1)).contains(value)) {
            return Boolean.FALSE;
        }
        throw mismatch(field, text, pattern);
    }

    private static Set<String> tokens(String raw) {
        Set<String> tokens = new LinkedHashSet<>();
        for (String token : raw.split(",")) {
            String text = token.trim().toLowerCase(Locale.ROOT).replace(" ", "");
            if (!text.isEmpty()) {
                tokens.add(text);
            }
        }
        return tokens;
    }

    private static FieldFormatException mismatch(FieldDef field, String text, String pattern) {
        return new FieldFormatException(field.key(), text,
                "Value '" + text + "' does not match the format " + pattern);
    }
}
