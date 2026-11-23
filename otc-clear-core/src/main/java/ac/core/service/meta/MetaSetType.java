package ac.core.service.meta;

import java.util.Locale;

/**
 * Kind of a meta set.
 *
 * <p>{@link #VALUE} sets hold plain values (an item's content is the value text), {@link #FORMULA}
 * sets hold formula templates used to fill a field in bulk, {@link #TAG} sets hold predefined tags
 * offered when a batch is edited and {@link #VALIDATION} sets hold field value validation rules.
 * {@link #SYSTEM} sets (the value types and the field roles) are maintained by the application:
 * they cannot be created, edited or deleted, hold no nickname and never reference another set.
 */
public enum MetaSetType {
    VALUE,
    FORMULA,
    TAG,
    VALIDATION,
    SYSTEM;

    /** Tells whether the type belongs to the dictionaries the application maintains itself. */
    public boolean isSystem() {
        return this == SYSTEM;
    }

    /** Parses a stored or requested type, defaulting to {@link #VALUE}. */
    public static MetaSetType of(String raw) {
        if (raw == null || raw.isBlank()) {
            return VALUE;
        }
        try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Unknown meta set type '" + raw + "'");
        }
    }
}
