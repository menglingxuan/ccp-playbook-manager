package ac.core.service.cases;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Advanced search expression of the batch case list.
 *
 * <p>A query is a space separated list of conditions that all have to hold (AND). Every condition is
 * a field reference plus a search expression, and that expression is the one the vertical case view
 * offers (minus its {@code field:} scope, which means nothing in a list):
 *
 * <pre>
 * [Trade ID]:contains:TRD          f("Trade ID"):contains:TRD     same condition, both spellings
 * [Notional]:decimal:&gt;1000         f('Account'):eq:ACC01
 * value:empty:                     any field value is empty
 * formula:contains:SUM             any formula contains SUM
 * id:startswith:TC-                the case id ($internal_data_id)
 * key:eq:TRD-0001                  the product key value
 * 12345                            bare text, matched against the case id and the key
 * !value:blank:                    negation with {@code !} or {@code not:}
 * </pre>
 *
 * <p>Field names are matched against the internal key, the header, its display form and the aliases,
 * ignoring case; a name with spaces needs the {@code f("...")} or {@code [...]} spelling so the
 * tokenizer keeps it in one token. Operators are the ones {@code static/js/query.js} implements, so
 * the list and the vertical view answer the same expression the same way.
 */
public final class CaseQuery {

    /** What a condition is matched against: a row is a hit when any of its texts passes the test. */
    private enum Scope {
        /** Bare text: the case id and the key value, which is what the plain search box offered. */
        PLAIN, ID, KEY, VALUE, FORMULA, FIELD
    }

    /** One text comparison of the shared expression language. */
    @FunctionalInterface
    private interface ValueTest {
        boolean test(String value);
    }

    /** A row of a batch as the query sees it; implemented by the case service on top of a record. */
    public interface Row {

        /** Derived case id shown in the list, matched by the {@code id:} scope. */
        String testCaseId();

        /** Product key value, matched by the {@code key:} scope. */
        String keyValue();

        /** Original text of one field (trade, managed or unmapped); null when the row has none. */
        String value(String fieldKey);

        /** Normalized copy of one field (ISO text); null when the type carries none. */
        String normalized(String fieldKey);

        /** Formula of one field, null when it has none. */
        String formula(String fieldKey);

        /** Internal keys of every field the row can carry: trade, managed and unmapped. */
        Collection<String> fieldKeys();

        /** Every formula of the row, the {@code formula:} scope. */
        Collection<String> formulas();

        /**
         * Extra texts a bare (unscoped) word is matched against.
         *
         * <p>The batch list answers with the case id and the key, which is what its search box always
         * did; a row of a stored export file carries no identity, so it offers every cell here and a
         * bare word searches the whole row.
         *
         * @return texts of the {@code PLAIN} scope beyond the id and the key
         */
        default Collection<String> plainTexts() {
            return List.of();
        }

        /**
         * Whether a bare word is matched against the case id as well.
         *
         * <p>The batch list always did; a stored export file may not even carry the id column, and the
         * export browser searches only the product key with a bare word, so it turns this off.
         *
         * @return true to include {@link #testCaseId()} in the {@code PLAIN} scope
         */
        default boolean plainMatchesId() {
            return true;
        }

        /** Internal key of a field named in the query, null when this row's product has no such field. */
        String resolveField(String name);
    }

    private record Condition(Scope scope, String field, boolean negate, ValueTest test) {

        /** True when the row satisfies this condition, honouring the negation. */
        boolean matches(Row row) {
            boolean hit = candidates(row).stream().anyMatch(test::test);
            return negate != hit;
        }

        private List<String> candidates(Row row) {
            List<String> texts = new ArrayList<>();
            switch (scope) {
                case PLAIN -> {
                    if (row.plainMatchesId()) {
                        add(texts, row.testCaseId());
                    }
                    add(texts, row.keyValue());
                    texts.addAll(row.plainTexts());
                }
                case ID -> add(texts, row.testCaseId());
                case KEY -> add(texts, row.keyValue());
                case VALUE -> {
                    for (String key : row.fieldKeys()) {
                        texts.add(orEmpty(row.value(key)));
                        add(texts, row.normalized(key));
                    }
                }
                case FORMULA -> texts.addAll(row.formulas());
                case FIELD -> {
                    String key = row.resolveField(field);
                    if (key != null) {
                        texts.add(orEmpty(row.value(key)));
                        add(texts, row.normalized(key));
                    }
                }
                default -> {
                }
            }
            return texts;
        }

        /** A field without a value is an empty text, so {@code empty:} and {@code blank:} answer. */
        private static String orEmpty(String value) {
            return value == null ? "" : value;
        }

        private static void add(List<String> texts, String value) {
            if (value != null) {
                texts.add(value);
            }
        }
    }

    private static final CaseQuery EMPTY = new CaseQuery(List.of(), List.of());

    private static final List<String> SYMBOLS = List.of(">=", "<=", "!=", ">", "<", "=");
    private static final List<String> TEXT_TAGS = List.of("contains", "startswith", "endswith", "eq");
    private static final List<String> NUMERIC_TAGS = List.of("gt", "lt", "gte", "lte");
    private static final List<String> TYPED_TAGS = List.of("decimal", "date", "time", "datetime", "timestamp");
    private static final List<String> SCOPES = List.of("id", "key", "value", "formula");
    /** Tag names of the expression language; everything else in front of a colon names a field. */
    private static final List<String> OPERATOR_TAGS = List.of("contains", "startswith", "endswith", "eq",
            "gt", "lt", "gte", "lte", "decimal", "date", "time", "datetime", "timestamp", "regex",
            "empty", "blank", "trim", "tab", "newline", "invisible", "punct", "fullwidth", "length");
    /** Shape tags answer "how does the text look" instead of comparing it; both pages share them. */
    private static final List<String> SHAPE_TAGS = List.of("empty", "blank", "trim", "tab", "newline",
            "invisible", "punct", "fullwidth");
    private static final Pattern INVISIBLE_CHARS = Pattern.compile(
            "[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F\\u007F-\\u009F\\u200B-\\u200F\\u2028\\u2029\\uFEFF]");
    private static final Pattern FULLWIDTH_CHARS = Pattern.compile("[\\u3000\\uFF01-\\uFF60\\uFFE0-\\uFFE6]");
    private static final Pattern PUNCT_CHARS = Pattern.compile("[\\p{P}\\p{Sc}\\p{Sm}\\p{Sk}]");
    private static final Pattern EPOCH = Pattern.compile("^-?\\d+$");
    private static final Pattern TIME_HEAD = Pattern.compile("^\\d{1,2}:\\d{2}(?::\\d{2})?$");
    private static final Pattern DATE_TAIL = Pattern.compile("\\d{4}[-/]\\d{1,2}(?:[-/]\\d{1,2})?$");
    private static final Pattern TIME_FIELD = Pattern.compile("^(\\d{1,2}):(\\d{2})(?::(\\d{2}))?");
    private static final Pattern TIME_TAIL = Pattern.compile("[T ](\\d{1,2}):(\\d{2})(?::(\\d{2}))?");
    private static final Pattern DATE_FIELD = Pattern.compile("^(\\d{4})[-/](\\d{1,2})(?:[-/](\\d{1,2}))?");

    private final List<Condition> conditions;
    private final List<String> fieldNames;

    private CaseQuery(List<Condition> conditions, List<String> fieldNames) {
        this.conditions = List.copyOf(conditions);
        this.fieldNames = List.copyOf(fieldNames);
    }

    /**
     * Parses an expression.
     *
     * @param text raw search box text, {@code null} or blank for the empty query
     * @return parsed query, never null
     */
    public static CaseQuery parse(String text) {
        List<String> tokens = mergeTimeFragments(tokenize(text));
        List<Condition> conditions = new ArrayList<>();
        List<String> fields = new ArrayList<>();
        for (String token : tokens) {
            Condition condition = condition(token, fields);
            if (condition != null) {
                conditions.add(condition);
            }
        }
        return conditions.isEmpty() ? EMPTY : new CaseQuery(conditions, fields);
    }

    /** True when nothing has to be matched, so the caller keeps its plain SQL path. */
    public boolean isEmpty() {
        return conditions.isEmpty();
    }

    /**
     * True when the query cannot be answered by a single {@code LIKE} on the key and the case id: it
     * names a field, a scope or an operator, or it carries several conditions, so the caller has to
     * read the rows of the batch instead.
     */
    public boolean advanced() {
        return !conditions.isEmpty()
                && (conditions.size() > 1 || conditions.get(0).scope() != Scope.PLAIN);
    }

    /** Field names written in the query, used to reject a typo before scanning the batch. */
    public List<String> fieldNames() {
        return fieldNames;
    }

    /** True when the row satisfies every condition. */
    public boolean matches(Row row) {
        for (Condition condition : conditions) {
            if (!condition.matches(row)) {
                return false;
            }
        }
        return true;
    }

    // ------------------------------------------------------------------ tokenizing

    /**
     * Splits the text into tokens: blanks separate, quotes and brackets keep a run together.
     *
     * <p>Quotes are dropped (a value with spaces becomes one token), brackets are kept so a field
     * reference stays recognisable.
     *
     * @param text raw expression
     * @return tokens in input order
     */
    static List<String> tokenize(String text) {
        List<String> tokens = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        char quote = 0;
        boolean bracket = false;
        for (char ch : String.valueOf(text == null ? "" : text).toCharArray()) {
            if (quote != 0) {
                if (ch == quote) {
                    quote = 0;
                } else {
                    current.append(ch);
                }
                continue;
            }
            if (bracket) {
                current.append(ch);
                if (ch == ']') {
                    bracket = false;
                }
                continue;
            }
            if (ch == '"' || ch == '\'') {
                quote = ch;
                continue;
            }
            if (ch == '[') {
                bracket = true;
                current.append(ch);
                continue;
            }
            if (Character.isWhitespace(ch)) {
                if (current.length() > 0) {
                    tokens.add(current.toString());
                    current.setLength(0);
                }
                continue;
            }
            current.append(ch);
        }
        if (current.length() > 0) {
            tokens.add(current.toString());
        }
        return tokens;
    }

    /** Joins "&gt;=2026-11-09 22:00" again after the tokenizer split it at the blank. */
    private static List<String> mergeTimeFragments(List<String> tokens) {
        List<String> merged = new ArrayList<>(tokens.size());
        for (int index = 0; index < tokens.size(); index++) {
            String token = tokens.get(index);
            String next = index + 1 < tokens.size() ? tokens.get(index + 1) : null;
            if (next != null && TIME_HEAD.matcher(next).matches() && DATE_TAIL.matcher(token).find()) {
                merged.add(token + " " + next);
                index++;
                continue;
            }
            merged.add(token);
        }
        return merged;
    }

    // ------------------------------------------------------------------ conditions

    /** Parses one token into a condition; null when the token carries no expression. */
    private static Condition condition(String token, List<String> fields) {
        String body = token;
        boolean negate = false;
        if (body.startsWith("!")) {
            negate = true;
            body = body.substring(1);
        } else if (body.toLowerCase(Locale.ROOT).startsWith("not:")) {
            negate = true;
            body = body.substring(4);
        }
        if (body.isBlank()) {
            return null;
        }

        String name = fieldReference(body);
        if (name != null) {
            ValueTest test = buildTest(afterFieldReference(body));
            if (test == null) {
                return null;
            }
            fields.add(name);
            return new Condition(Scope.FIELD, name, negate, test);
        }

        int colon = body.indexOf(':');
        if (colon > 0) {
            String head = body.substring(0, colon);
            String lowered = head.toLowerCase(Locale.ROOT);
            if (SCOPES.contains(lowered)) {
                ValueTest test = buildTest(body.substring(colon + 1));
                if (test == null) {
                    return null;
                }
                Scope scope = switch (lowered) {
                    case "id" -> Scope.ID;
                    case "key" -> Scope.KEY;
                    case "value" -> Scope.VALUE;
                    default -> Scope.FORMULA;
                };
                return new Condition(scope, null, negate, test);
            }
            // "Account:ACC01" is the short spelling of the field form: anything in front of the
            // colon that is not an operator names a field
            if (!OPERATOR_TAGS.contains(lowered)) {
                ValueTest test = buildTest(body.substring(colon + 1));
                if (test == null) {
                    return null;
                }
                fields.add(head);
                return new Condition(Scope.FIELD, head, negate, test);
            }
        }
        ValueTest test = buildTest(body);
        return test == null ? null : new Condition(Scope.PLAIN, null, negate, test);
    }

    /** Name written in front of a field condition, or null when the token carries no field reference. */
    static String fieldReference(String token) {
        String lowered = token.toLowerCase(Locale.ROOT);
        for (String head : List.of("field(", "f(")) {
            if (!lowered.startsWith(head)) {
                continue;
            }
            int close = token.indexOf(')', head.length());
            if (close < 0) {
                return null;
            }
            String name = token.substring(head.length(), close).trim();
            if (name.length() >= 2 && (name.startsWith("\"") || name.startsWith("'"))
                    && name.charAt(name.length() - 1) == name.charAt(0)) {
                name = name.substring(1, name.length() - 1).trim();
            }
            return name.isEmpty() ? null : name;
        }
        if (token.startsWith("[")) {
            int close = token.indexOf(']');
            return close <= 1 ? null : token.substring(1, close).trim();
        }
        return null;
    }

    /** Expression after a field reference, e.g. {@code contains:TRD} of {@code [Trade ID]:contains:TRD}. */
    static String afterFieldReference(String token) {
        int close = token.startsWith("[") ? token.indexOf(']') : token.indexOf(')');
        if (close < 0) {
            return "";
        }
        String rest = token.substring(close + 1).trim();
        return rest.startsWith(":") ? rest.substring(1).trim() : rest;
    }

    // ------------------------------------------------------------------ expression language

    /**
     * Builds the comparison of one expression, mirroring {@code buildCondition} of query.js.
     *
     * @param spec one expression such as {@code contains:abc}, {@code decimal:>1,000} or {@code abc}
     * @return the test, or null when the expression carries nothing
     */
    static ValueTest buildTest(String spec) {
        String token = spec == null ? "" : spec.trim();
        if (token.isEmpty()) {
            return null;
        }
        String lowered = token.toLowerCase(Locale.ROOT);
        if (lowered.startsWith("not:") || token.startsWith("!")) {
            String rest = token.startsWith("!") ? token.substring(1) : token.substring(4);
            ValueTest inner = buildTest(rest);
            return inner == null ? null : (value) -> !inner.test(value);
        }
        String symbol = leadingSymbol(token);
        if (!symbol.isEmpty()) {
            String expected = token.substring(symbol.length()).trim();
            if (expected.isEmpty()) {
                return null;
            }
            if ("=".equals(symbol) || "!=".equals(symbol)) {
                String wanted = expected.toLowerCase(Locale.ROOT);
                double numeric = numberOf(expected);
                boolean equal = "=".equals(symbol);
                return (value) -> {
                    String text = value == null ? "" : value;
                    boolean same = text.toLowerCase(Locale.ROOT).equals(wanted)
                            || (!Double.isNaN(numeric) && numberOf(text) == numeric);
                    return equal == same;
                };
            }
            String operator = switch (symbol) {
                case ">" -> "gt";
                case ">=" -> "gte";
                case "<" -> "lt";
                default -> "lte";
            };
            return compare(operator, expected);
        }
        int colon = token.indexOf(':');
        if (colon > 0) {
            String tag = lowered.substring(0, colon);
            String expected = token.substring(colon + 1);
            if (TEXT_TAGS.contains(tag)) {
                String wanted = expected.toLowerCase(Locale.ROOT);
                return (value) -> {
                    String text = String.valueOf(value == null ? "" : value).toLowerCase(Locale.ROOT);
                    return switch (tag) {
                        case "eq" -> text.equals(wanted);
                        case "startswith" -> text.startsWith(wanted);
                        case "endswith" -> text.endsWith(wanted);
                        default -> wanted.isEmpty() || text.contains(wanted);
                    };
                };
            }
            if (NUMERIC_TAGS.contains(tag)) {
                return compare(tag, expected);
            }
            if (TYPED_TAGS.contains(tag)) {
                return typed(tag, expected);
            }
            if ("regex".equals(tag)) {
                return regex(expected);
            }
            if ("empty".equals(tag) || "blank".equals(tag) || SHAPE_TAGS.contains(tag)) {
                boolean flip = "false".equalsIgnoreCase(expected.trim());
                ValueTest check = shape(tag);
                return flip ? (value) -> !check.test(value) : check;
            }
            if ("length".equals(tag)) {
                return compare("length", expected);
            }
        }
        String wanted = token.toLowerCase(Locale.ROOT);
        return (value) -> String.valueOf(value == null ? "" : value)
                .toLowerCase(Locale.ROOT).contains(wanted);
    }

    private static ValueTest regex(String expected) {
        Pattern pattern;
        try {
            pattern = Pattern.compile(expected, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
        } catch (PatternSyntaxException error) {
            String wanted = expected.toLowerCase(Locale.ROOT);
            return (value) -> String.valueOf(value == null ? "" : value)
                    .toLowerCase(Locale.ROOT).contains(wanted);
        }
        return (value) -> pattern.matcher(String.valueOf(value == null ? "" : value)).find();
    }

    /** Shape of a text, mirroring {@code matchesValueFilter} of {@code static/js/value-shape-rules.js}. */
    private static ValueTest shape(String tag) {
        return switch (tag) {
            case "empty" -> (value) -> text(value).isEmpty();
            case "blank" -> (value) -> jsTrim(text(value)).isEmpty();
            case "trim" -> (value) -> !text(value).equals(jsTrim(text(value)));
            case "tab" -> (value) -> text(value).indexOf('\t') >= 0;
            case "newline" -> (value) -> {
                String raw = text(value);
                return raw.indexOf('\n') >= 0 || raw.indexOf('\r') >= 0;
            };
            case "invisible" -> (value) -> INVISIBLE_CHARS.matcher(text(value)).find();
            case "punct" -> (value) -> PUNCT_CHARS.matcher(text(value)).find();
            case "fullwidth" -> (value) -> FULLWIDTH_CHARS.matcher(text(value)).find();
            default -> (value) -> false;
        };
    }

    /** A null cell reads as an empty text, like the JavaScript side. */
    private static String text(String value) {
        return value == null ? "" : value;
    }

    /**
     * JavaScript {@code trim}: whitespace, the space separators (non breaking and ideographic space)
     * and the byte order mark. Java's own trim only knows the first and the last of those.
     */
    private static String jsTrim(String value) {
        int start = 0;
        int end = value.length();
        while (start < end && isBlankChar(value.charAt(start))) {
            start++;
        }
        while (end > start && isBlankChar(value.charAt(end - 1))) {
            end--;
        }
        return value.substring(start, end);
    }

    private static boolean isBlankChar(char ch) {
        return Character.isWhitespace(ch) || Character.isSpaceChar(ch) || ch == '\uFEFF';
    }

    /** Numeric, empty/blank and length comparisons, mirroring {@code compare} of query.js. */
    private static ValueTest compare(String operator, String expected) {
        double target = numberOf(expected);
        return (value) -> {
            String text = value == null ? "" : value;
            switch (operator) {
                case "empty":
                    return text.isEmpty();
                case "blank":
                    return jsTrim(text).isEmpty();
                case "length": {
                    String symbol = leadingSymbol(expected);
                    double wanted = numberOf(expected.substring(symbol.length()).trim());
                    if (Double.isNaN(wanted)) {
                        return false;
                    }
                    return apply(symbol.isEmpty() ? "=" : symbol, text.length(), wanted);
                }
                case "gt", "gte", "lt", "lte": {
                    double actual = numberOf(text);
                    if (Double.isNaN(actual) || Double.isNaN(target)) {
                        return false;
                    }
                    return apply(operator, actual, target);
                }
                default:
                    return false;
            }
        };
    }

    /** First symbolic operator of a literal, "" when it carries none. */
    private static String leadingSymbol(String token) {
        for (String symbol : SYMBOLS) {
            if (token.startsWith(symbol)) {
                return symbol;
            }
        }
        return "";
    }

    /** Comparison of two numbers by operator, accepting both the tag and the symbol spelling. */
    private static boolean apply(String operator, double actual, double target) {
        return switch (operator) {
            case "gt", ">" -> actual > target;
            case "gte", ">=" -> actual >= target;
            case "lt", "<" -> actual < target;
            case "lte", "<=" -> actual <= target;
            case "ne", "!=" -> actual != target;
            default -> actual == target;
        };
    }

    /** Comparison of two canonical ISO keys by operator, at the precision of the literal. */
    private static boolean applyText(String operator, String actual, String target) {
        int order = actual.compareTo(target);
        return switch (operator) {
            case "gt", ">" -> order > 0;
            case "gte", ">=" -> order >= 0;
            case "lt", "<" -> order < 0;
            case "lte", "<=" -> order <= 0;
            case "ne", "!=" -> order != 0;
            default -> order == 0;
        };
    }

    /** Typed comparison such as {@code date:>=2026-01-01} or {@code decimal:>1000.5}. */
    private static ValueTest typed(String kind, String expected) {
        String symbol = leadingSymbol(expected);
        String operator = symbol.isEmpty() ? "=" : symbol;
        String rest = expected.substring(symbol.length()).trim();
        boolean numeric = "decimal".equals(kind) || "timestamp".equals(kind);
        if (numeric) {
            double literal = numericKey(kind, rest);
            if (Double.isNaN(literal)) {
                return (value) -> false;
            }
            return (value) -> {
                double key = numericKey(kind, value);
                return !Double.isNaN(key) && apply(operator, key, literal);
            };
        }
        String literal = isoKey(kind, rest);
        if (literal.isEmpty()) {
            return (value) -> false;
        }
        return (value) -> {
            String key = isoKey(kind, value);
            return !key.isEmpty() && applyText(operator, padKey(key, literal.length()), literal);
        };
    }

    /** Canonical number of a decimal or timestamp text; NaN when the text does not fit. */
    private static double numericKey(String kind, String text) {
        String raw = text == null ? "" : text.trim();
        if (raw.isEmpty()) {
            return Double.NaN;
        }
        if ("decimal".equals(kind)) {
            try {
                double parsed = Double.parseDouble(raw.replace(",", ""));
                return Double.isFinite(parsed) ? parsed : Double.NaN;
            } catch (NumberFormatException error) {
                return Double.NaN;
            }
        }
        if (!EPOCH.matcher(raw).matches()) {
            return Double.NaN;
        }
        try {
            int digits = raw.startsWith("-") ? raw.length() - 1 : raw.length();
            double parsed = Double.parseDouble(raw);
            return Double.isFinite(parsed) ? (digits >= 13 ? parsed : parsed * 1000) : Double.NaN;
        } catch (NumberFormatException error) {
            return Double.NaN;
        }
    }

    /** Canonical ISO key of a date, time or date time text; "" when the text does not fit. */
    private static String isoKey(String kind, String text) {
        String raw = text == null ? "" : text.trim();
        if (raw.isEmpty()) {
            return "";
        }
        if ("time".equals(kind)) {
            Matcher time = TIME_FIELD.matcher(raw);
            if (!time.find()) {
                time = TIME_TAIL.matcher(raw);
                if (!time.find()) {
                    return "";
                }
            }
            return pad2(time.group(1)) + ":" + time.group(2) + ":"
                    + (time.group(3) == null ? "00" : time.group(3));
        }
        Matcher date = DATE_FIELD.matcher(raw);
        if (!date.find()) {
            return "";
        }
        String month = date.group(1) + "-" + pad2(date.group(2));
        if ("date".equals(kind)) {
            return date.group(3) == null ? month : month + "-" + pad2(date.group(3));
        }
        if (date.group(3) == null) {
            return month;
        }
        String base = month + "-" + pad2(date.group(3));
        Matcher clock = TIME_TAIL.matcher(raw);
        if (!clock.find()) {
            return base;
        }
        return base + "T" + pad2(clock.group(1)) + ":" + clock.group(2) + ":"
                + (clock.group(3) == null ? "00" : clock.group(3));
    }

    /** Trims or pads a canonical key to the precision of the literal, mirroring {@code padKey}. */
    private static String padKey(String key, int width) {
        if (key.length() >= width) {
            return key.substring(0, width);
        }
        if (key.length() == 7 && width >= 10) {
            return key + "-01" + "T00:00:00".substring(0, Math.max(0, width - 10));
        }
        if (key.length() == 10 && width > 10) {
            return key + "T00:00:00".substring(0, width - 10);
        }
        return key;
    }

    private static double numberOf(String text) {
        String trimmed = text == null ? "" : text.trim();
        if (trimmed.isEmpty()) {
            return Double.NaN;
        }
        try {
            double value = Double.parseDouble(trimmed);
            return Double.isFinite(value) ? value : Double.NaN;
        } catch (NumberFormatException error) {
            return Double.NaN;
        }
    }

    private static String pad2(String text) {
        return text.length() >= 2 ? text : "0" + text;
    }
}
