package ac.core.service.meta;

import java.util.regex.Pattern;

/**
 * Rule of the meta set names. A set name doubles as the identifier shown in field expressions
 * ({@code SET:<name>}), so it cannot hold spaces or other punctuation.
 */
public final class MetaSetNames {

    /** Maximum length of a set name. */
    public static final int MAX_LENGTH = 64;

    private static final Pattern PATTERN = Pattern.compile("^[A-Za-z$][A-Za-z0-9_$]*$");

    private MetaSetNames() {
    }

    /**
     * Tells whether a name follows the rule: a letter or {@code $} first, then letters, digits,
     * {@code _} or {@code $}, at most {@value #MAX_LENGTH} characters.
     *
     * @param name candidate name
     * @return true when the name can be stored
     */
    public static boolean isValid(String name) {
        return name != null && name.length() <= MAX_LENGTH && PATTERN.matcher(name).matches();
    }

    /** Message of a rejected name, shared by the API and the definition import. */
    public static String message(String name) {
        return "Meta set name must start with a letter or '$' and contain only letters, digits, '_'"
                + " or '$' (at most " + MAX_LENGTH + " characters): " + name;
    }
}
