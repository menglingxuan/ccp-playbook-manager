package ac.core.service.batch;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Scoped search expression of the batch console.
 *
 * <p>A query is a space separated list of conditions that all have to hold (AND). Every condition is
 * an optional scope plus a text to look for; the scopes name the parts of a batch the console shows:
 *
 * <pre>
 * name:untitled        batch name
 * file:2026-03         source file name
 * sheet:Sheet1         sheet name of the source workbook
 * desc:monthly         batch description (the note of the console)
 * untitled             bare text: every column at once, like the search box always did
 * !sheet:Sheet2        negation with {@code !} or {@code not:}
 * name:"Untitled 2"    a value with spaces goes in double quotes
 * </pre>
 *
 * <p>Matching is a case insensitive substring test, which is what the plain search box always did;
 * there is no operator language here, so a value that looks like {@code contains:abc} is searched as
 * written.
 */
public final class BatchQuery {

    /** Where a condition looks. */
    private enum Scope {
        /** Every searchable column at once, which is what a bare word has always matched. */
        ALL, NAME, FILE, SHEET, DESC
    }

    /** A batch as the query sees it. */
    public interface Row {
        String name();

        String sourceFilename();

        String sheetName();

        String note();

        String tags();

        String productName();

        String id();
    }

    private record Condition(Scope scope, boolean negate, String needle) {

        boolean matches(Row row) {
            boolean hit = candidates(row).stream()
                    .anyMatch(text -> text.toLowerCase(Locale.ROOT).contains(needle));
            return negate != hit;
        }

        private List<String> candidates(Row row) {
            List<String> texts = new ArrayList<>();
            switch (scope) {
                case NAME -> add(texts, row.name());
                case FILE -> add(texts, row.sourceFilename());
                case SHEET -> add(texts, row.sheetName());
                case DESC -> add(texts, row.note());
                default -> {
                    add(texts, row.name());
                    add(texts, row.sourceFilename());
                    add(texts, row.sheetName());
                    add(texts, row.note());
                    add(texts, row.tags());
                    add(texts, row.productName());
                    add(texts, row.id());
                }
            }
            return texts;
        }

        private static void add(List<String> texts, String value) {
            texts.add(value == null ? "" : value);
        }
    }

    private static final BatchQuery EMPTY = new BatchQuery(List.of());

    private static final List<String> SCOPES = List.of("name", "file", "sheet", "desc");

    /**
     * Adapts a stored batch row to the view the query reads.
     *
     * @param row stored batch
     * @return row view
     */
    public static Row of(ac.core.persistence.ImportBatchRow row) {
        return new Row() {
            @Override
            public String name() {
                return row.name();
            }

            @Override
            public String sourceFilename() {
                return row.sourceFilename();
            }

            @Override
            public String sheetName() {
                return row.sheetName();
            }

            @Override
            public String note() {
                return row.note();
            }

            @Override
            public String tags() {
                return row.tags();
            }

            @Override
            public String productName() {
                return row.productName();
            }

            @Override
            public String id() {
                return row.id();
            }
        };
    }

    private final List<Condition> conditions;

    private BatchQuery(List<Condition> conditions) {
        this.conditions = List.copyOf(conditions);
    }

    /**
     * Parses an expression.
     *
     * @param text raw search box text, {@code null} or blank for the empty query
     * @return parsed query, never null
     */
    public static BatchQuery parse(String text) {
        List<Condition> conditions = new ArrayList<>();
        for (String token : tokenize(text)) {
            Condition condition = condition(token);
            if (condition != null) {
                conditions.add(condition);
            }
        }
        return conditions.isEmpty() ? EMPTY : new BatchQuery(conditions);
    }

    /** True when nothing has to be matched, so the caller keeps its plain SQL path. */
    public boolean isEmpty() {
        return conditions.isEmpty();
    }

    /**
     * True when the expression cannot be answered by the plain full text {@code LIKE} of the list:
     * it names a scope, it negates, or it carries more than one condition.
     */
    public boolean advanced() {
        return !conditions.isEmpty() && (conditions.size() > 1 || conditions.get(0).scope() != Scope.ALL
                || conditions.get(0).negate());
    }

    /** True when the batch satisfies every condition. */
    public boolean matches(Row row) {
        for (Condition condition : conditions) {
            if (!condition.matches(row)) {
                return false;
            }
        }
        return true;
    }

    // ------------------------------------------------------------------ parsing

    /** Splits the text on blanks, keeping quoted runs together. */
    static List<String> tokenize(String text) {
        List<String> tokens = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        char quote = 0;
        for (char ch : String.valueOf(text == null ? "" : text).toCharArray()) {
            if (quote != 0) {
                if (ch == quote) {
                    quote = 0;
                } else {
                    current.append(ch);
                }
                continue;
            }
            if (ch == '"' || ch == '\'') {
                quote = ch;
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

    /** Parses one token; null when it carries no expression. */
    private static Condition condition(String token) {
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
        int colon = body.indexOf(':');
        if (colon > 0) {
            String head = body.substring(0, colon).toLowerCase(Locale.ROOT);
            if (SCOPES.contains(head)) {
                String needle = body.substring(colon + 1).trim().toLowerCase(Locale.ROOT);
                if (needle.isEmpty()) {
                    return null;
                }
                Scope scope = switch (head) {
                    case "name" -> Scope.NAME;
                    case "file" -> Scope.FILE;
                    case "sheet" -> Scope.SHEET;
                    default -> Scope.DESC;
                };
                return new Condition(scope, negate, needle);
            }
        }
        return new Condition(Scope.ALL, negate, body.toLowerCase(Locale.ROOT));
    }
}
