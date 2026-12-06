package ac.core.service.meta;

import java.util.Locale;

/**
 * Kind of a meta set.
 *
 * <p>{@link #VALUE} sets hold plain values (an item's content is the value text), {@link #FORMULA}
 * sets hold formula templates used to fill a field in bulk, {@link #TAG} sets hold predefined tags
 * offered when a batch is edited, {@link #VALIDATION} sets hold field value validation rules and
 * {@link #FORMAT} sets hold the value formats a field may declare (the item content is the
 * {@code TYPE|pattern} spec parsed by {@code FieldFormats}); the format dictionary is fixed in code,
 * so no set of that kind can be created by the user.
 * {@link #SYSTEM} sets (the value types, the field roles and the value formats) are maintained by the
 * application: they cannot be created, edited or deleted, hold no nickname and never reference
 * another set.
 */
public enum MetaSetType {
    VALUE,
    FORMULA,
    TAG,
    VALIDATION,
    FORMAT,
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

    /**
     * Kind shown by the screens: a system set still holds plain values, so it reports {@link #VALUE},
     * while the format dictionary reports {@link #FORMAT} because its members carry a spec.
     *
     * @param setId  id of the set
     * @param stored type stored on the set
     * @return the kind the page displays
     */
    public static String displayKind(String setId, String stored) {
        if (RequiredMeta.VALUE_FORMAT_SET_ID.equals(setId)) {
            return FORMAT.name();
        }
        return SYSTEM.name().equals(stored) ? VALUE.name() : stored;
    }
}
