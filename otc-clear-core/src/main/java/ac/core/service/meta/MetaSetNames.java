package ac.core.service.meta;

import java.util.regex.Pattern;

/**
 * Rule of the meta set names. A set name doubles as the identifier shown in field expressions
 * ({@code SET:<name>}), so it cannot hold spaces or other punctuation.
 *
 * <p>The first character marks who owns the set: an ordinary set starts with a letter, a system set
 * with {@code $} and a built-in set the user fills with {@code _}. Every kind may use letters,
 * digits, {@code _} and {@code $} after that first character.
 */
public final class MetaSetNames {

    /** Maximum length of a set name. */
    public static final int MAX_LENGTH = 64;

    private static final Pattern PATTERN = Pattern.compile("^[A-Za-z][A-Za-z0-9_$]*$");
    private static final Pattern SYSTEM_PATTERN = Pattern.compile("^\\$[A-Za-z0-9_$]*$");
    private static final Pattern BUILT_IN_PATTERN = Pattern.compile("^_[A-Za-z0-9_$]*$");

    private MetaSetNames() {
    }

    /**
     * Tells whether an ordinary set name follows the rule: a letter first, then letters, digits,
     * {@code _} or {@code $}, at most {@value #MAX_LENGTH} characters.
     *
     * @param name candidate name
     * @return true when the name can be stored for a set the user maintains
     */
    public static boolean isValid(String name) {
        return name != null && name.length() <= MAX_LENGTH && PATTERN.matcher(name).matches();
    }

    /**
     * Tells whether the name carries the system marker: {@code $} first, then letters, digits,
     * {@code _} or {@code $}, at most {@value #MAX_LENGTH} characters.
     *
     * @param name candidate name
     * @return true when the name can be stored for a system set
     */
    public static boolean isSystemName(String name) {
        return name != null && name.length() <= MAX_LENGTH && SYSTEM_PATTERN.matcher(name).matches();
    }

    /**
     * Tells whether the name carries the built-in marker: {@code _} first, then letters, digits,
     * {@code _} or {@code $}, at most {@value #MAX_LENGTH} characters.
     *
     * @param name candidate name
     * @return true when the name can be stored for a built-in set the user fills
     */
    public static boolean isBuiltInName(String name) {
        return name != null && name.length() <= MAX_LENGTH && BUILT_IN_PATTERN.matcher(name).matches();
    }

    /**
     * Tells whether the name fits the given kind of set.
     *
     * @param name   candidate name
     * @param system true for a system set, false for an ordinary one
     * @return true when the name can be stored
     */
    public static boolean isValid(String name, boolean system) {
        return system ? isSystemName(name) : isValid(name);
    }

    /**
     * Tells whether the name fits the kind of set it belongs to.
     *
     * @param name  candidate name
     * @param setId id of the set the name belongs to, null when it does not exist
     * @return true when the name can be stored
     */
    public static boolean isValidFor(String name, String setId) {
        if (RequiredMeta.isOwnedSet(setId)) {
            return isBuiltInName(name);
        }
        return isValid(name);
    }

    /** Message of a rejected ordinary set name, shared by the API and the definition import. */
    public static String message(String name) {
        return "Meta set name must start with a letter and contain only letters, digits, '_'"
                + " or '$' (at most " + MAX_LENGTH + " characters); a leading '$' marks a system set"
                + " and a leading '_' a built-in set: " + name;
    }

    /** Message of a rejected built-in set name, shared by the API and the definition import. */
    public static String builtInMessage(String name) {
        return "Built-in meta set name must start with '_' and contain only letters, digits, '_'"
                + " or '$' (at most " + MAX_LENGTH + " characters): " + name;
    }
}
