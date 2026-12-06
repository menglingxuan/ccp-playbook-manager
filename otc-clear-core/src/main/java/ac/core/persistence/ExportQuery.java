package ac.core.persistence;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Scoped search expression of the export list and of the export browser.
 *
 * <p>A query is a space separated list of conditions that all have to hold (AND). Every condition is
 * an optional scope plus a text to look for; the scopes name the parts of a record the panels show:
 *
 * <pre>
 * name:quarter         display name of the record, which defaults to the file name
 * file:2026-03         stored file name
 * product:IRS          product display name
 * note:monthly         free text remark of the record
 * tag:regression       one user tag
 * id:5f7a              export id
 * batch:79eb           batch the export came from
 * USD                  bare text: every scope at once, like the search box always did
 * !note:draft          negation with {@code !} or {@code not:}
 * product:"IRS Simple" a value with spaces goes in double quotes
 * </pre>
 *
 * <p>Matching is a case insensitive substring test, which is what the plain search box always did;
 * there is no operator language here, so a value that looks like {@code contains:abc} is searched as
 * written. The conditions are turned into SQL here, so the list stays paginated by the database.
 */
public final class ExportQuery {

    /** Parts of a record a condition can be matched against. */
    private enum Scope {
        /** Bare text: every scope at once. */
        ALL,
        NAME, FILE, PRODUCT, NOTE, TAG, ID, BATCH
    }

    private record Condition(Scope scope, boolean negate, String needle) {
    }

    private static final List<String> SCOPES = List.of("name", "file", "product", "note", "tag", "id", "batch");

    private final List<Condition> conditions;

    private ExportQuery(List<Condition> conditions) {
        this.conditions = List.copyOf(conditions);
    }

    /** Parses an expression; blank text answers the empty query, which matches every record. */
    public static ExportQuery parse(String text) {
        List<Condition> conditions = new ArrayList<>();
        for (String token : tokenize(text)) {
            Condition condition = condition(token);
            if (condition != null) {
                conditions.add(condition);
            }
        }
        return new ExportQuery(conditions);
    }

    /** True when nothing is filtered. */
    public boolean isEmpty() {
        return conditions.isEmpty();
    }

    /**
     * Appends the conditions to a WHERE clause.
     *
     * @param sql    clause being built; it already holds at least one condition
     * @param params bind parameters of the statement, extended here
     */
    public void append(StringBuilder sql, Map<String, Object> params) {
        int index = 0;
        for (Condition condition : conditions) {
            appendOne(sql, params, condition, index++);
        }
    }

    private static void appendOne(StringBuilder sql, Map<String, Object> params, Condition condition,
            int index) {
        String param = "exportQ" + index;
        String like = "%" + condition.needle().toLowerCase(Locale.ROOT) + "%";
        params.put(param, like);
        String not = condition.negate() ? "NOT " : "";
        String test = switch (condition.scope()) {
            case NAME -> "LOWER(e.name) " + not + "LIKE :" + param;
            case FILE -> "LOWER(e.file_name) " + not + "LIKE :" + param;
            case PRODUCT -> "LOWER(p.name) " + not + "LIKE :" + param;
            case NOTE -> "LOWER(e.note) " + not + "LIKE :" + param;
            case TAG -> not.isBlank()
                    ? "LOWER(e.tags) LIKE :" + param
                    : "(e.tags IS NULL OR LOWER(e.tags) NOT LIKE :" + param + ")";
            case ID -> "LOWER(e.id) " + not + "LIKE :" + param;
            case BATCH -> "LOWER(e.batch_id) " + not + "LIKE :" + param;
            case ALL -> {
                String any = "LOWER(e.name) LIKE :" + param
                        + " OR LOWER(e.file_name) LIKE :" + param
                        + " OR LOWER(p.name) LIKE :" + param
                        + " OR LOWER(e.note) LIKE :" + param
                        + " OR LOWER(e.tags) LIKE :" + param
                        + " OR LOWER(e.id) LIKE :" + param
                        + " OR LOWER(e.batch_id) LIKE :" + param;
                yield condition.negate() ? "NOT (" + any + ")" : "(" + any + ")";
            }
        };
        sql.append(" AND ").append(test);
    }

    /** Splits the text at spaces, keeping a quoted value in one token. */
    static List<String> tokenize(String text) {
        List<String> tokens = new ArrayList<>();
        if (text == null) {
            return tokens;
        }
        StringBuilder current = new StringBuilder();
        boolean quoted = false;
        for (int index = 0; index < text.length(); index++) {
            char ch = text.charAt(index);
            if (ch == '"') {
                quoted = !quoted;
                current.append(ch);
                continue;
            }
            if (Character.isWhitespace(ch) && !quoted) {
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

    /** One token: optional negation, optional scope, then the text to look for. */
    private static Condition condition(String token) {
        String text = token;
        boolean negate = false;
        while (true) {
            if (text.startsWith("!")) {
                negate = !negate;
                text = text.substring(1);
                continue;
            }
            if (text.regionMatches(true, 0, "not:", 0, 4)) {
                negate = !negate;
                text = text.substring(4);
                continue;
            }
            break;
        }
        int colon = text.indexOf(':');
        if (colon <= 0) {
            String needle = unquote(text).trim();
            return needle.isEmpty() ? null : new Condition(Scope.ALL, negate, needle);
        }
        String head = text.substring(0, colon).toLowerCase(Locale.ROOT);
        if (!SCOPES.contains(head)) {
            // not a scope: search the token as written, so "10:30" still finds a value
            String needle = unquote(text).trim();
            return needle.isEmpty() ? null : new Condition(Scope.ALL, negate, needle);
        }
        String needle = unquote(text.substring(colon + 1)).trim();
        if (needle.isEmpty()) {
            return null;
        }
        Scope scope = switch (head) {
            case "name" -> Scope.NAME;
            case "file" -> Scope.FILE;
            case "product" -> Scope.PRODUCT;
            case "note" -> Scope.NOTE;
            case "tag" -> Scope.TAG;
            case "id" -> Scope.ID;
            default -> Scope.BATCH;
        };
        return new Condition(scope, negate, needle);
    }

    private static String unquote(String value) {
        String text = value;
        if (text.length() >= 2 && text.startsWith("\"") && text.endsWith("\"")) {
            text = text.substring(1, text.length() - 1);
        }
        return text;
    }

    /** Tag filter of the list: every tag becomes its own LIKE, ALL requires each of them. */
    static void appendTags(StringBuilder sql, Map<String, Object> params, List<String> tags, String mode) {
        if (tags == null || tags.isEmpty()) {
            return;
        }
        boolean all = "ALL".equalsIgnoreCase(mode);
        List<String> parts = new ArrayList<>();
        int index = 0;
        for (String raw : tags) {
            String tag = raw == null ? "" : raw.trim();
            if (tag.isEmpty()) {
                continue;
            }
            String param = "exportTag" + index++;
            params.put(param, "%," + tag.toLowerCase(Locale.ROOT) + ",%");
            parts.add("LOWER(e.tags) LIKE :" + param);
        }
        if (parts.isEmpty()) {
            return;
        }
        sql.append(all ? " AND (" + String.join(" AND ", parts) + ")"
                : " AND (" + String.join(" OR ", parts) + ")");
    }
}
