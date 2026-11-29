package ac.domain.product;

import java.math.BigDecimal;

/**
 * Converts between raw cell text and typed field values.
 *
 * <p>Parsing returns {@code null} for blank input and throws {@link FieldFormatException} for
 * unparsable input; callers decide whether that is a warning or an error.
 */
public final class FieldCodec {

    private FieldCodec() {
    }

    /**
     * Parses one cell text.
     *
     * <p>Every normalized type declares a format (see {@link FieldFormats}) and is parsed strictly
     * with it, so no other spelling is tried; a field that carries no spec uses the default format of
     * its type. A blank text always yields {@code null}, so the required flag decides whether that is
     * an error.
     */
    public static Object parse(FieldDef field, String raw) {
        String text = raw == null ? "" : raw.trim();
        if (text.isEmpty()) {
            return null;
        }
        if (FieldFormats.supports(field.type())) {
            return FieldFormats.parse(field, text);
        }
        return switch (field.type()) {
            case TEXT -> text;
            case ENUM -> parseEnumeration(field, text);
            default -> throw new IllegalArgumentException("Type " + field.type() + " has no format");
        };
    }

    /** Enumerated values must match one of the allowed labels (case-insensitive). */
    private static Object parseEnumeration(FieldDef field, String text) {
        if (!field.isEnumerated()) {
            return text;
        }
        for (String allowed : field.enumValues()) {
            if (allowed.equalsIgnoreCase(text)) {
                return allowed;
            }
        }
        throw new FieldFormatException(field.key(), text,
                "Value '" + text + "' is not one of " + String.join("/", field.enumValues()));
    }

    public static String format(FieldDef field, Object value) {
        if (value == null) {
            return "";
        }
        if (value instanceof BigDecimal decimal) {
            return decimal.toPlainString();
        }
        if (value instanceof Number number) {
            return new BigDecimal(number.toString()).toPlainString();
        }
        // booleans keep the Excel spelling so an edited value reads like the imported one
        if (value instanceof Boolean flag) {
            return flag ? "TRUE" : "FALSE";
        }
        return String.valueOf(value);
    }

    /**
     * Canonical representation used inside record id hashes: identical logical values must produce
     * identical text regardless of formatting differences in the source file.
     */
    public static String toCanonical(Object value) {
        if (value == null) {
            return "";
        }
        if (value instanceof BigDecimal decimal) {
            return decimal.signum() == 0 ? "0" : decimal.stripTrailingZeros().toPlainString();
        }
        if (value instanceof Number number) {
            return toCanonical(new BigDecimal(number.toString()));
        }
        return String.valueOf(value);
    }

    /**
     * Canonical representation aware of the field type, so a JSON round-tripped value hashes the
     * same way as a freshly parsed cell.
     */
    public static String canonical(FieldDef field, Object value) {
        if (value == null) {
            return "";
        }
        if (value instanceof String text) {
            try {
                return toCanonical(parse(field, text));
            } catch (RuntimeException e) {
                return text.trim();
            }
        }
        return toCanonical(value);
    }
}
