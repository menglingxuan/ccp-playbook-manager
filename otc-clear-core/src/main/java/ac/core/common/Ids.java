package ac.core.common;

import java.util.Locale;
import java.util.UUID;

/** Identifier helpers. */
public final class Ids {

    private Ids() {
    }

    public static String newId() {
        return UUID.randomUUID().toString();
    }

    /**
     * Short display form of a uuid-ish identifier.
     */
    public static String shortId(String id) {
        if (id == null) {
            return "";
        }
        int dash = id.indexOf('-');
        return dash > 0 ? id.substring(0, dash) : id.substring(0, Math.min(8, id.length()));
    }

    /**
     * Generated internal code: a prefix plus ten random hex digits.
     *
     * <p>Codes are never typed by the user, they only identify a row in stored references and export
     * files. The alphabet matches the established code patterns ({@code A-Z0-9_}), so an item code can
     * still be referenced from a validation expression.
     *
     * @param prefix two or three letters naming the entity, for example {@code MS} for a meta set
     */
    public static String shortCode(String prefix) {
        String hex = UUID.randomUUID().toString().replace("-", "").substring(0, 10)
                .toUpperCase(Locale.ROOT);
        return prefix + hex;
    }
}
