package ac.domain.table;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Source columns a preview reads, in the order they are shown.
 *
 * <p>An empty selection means "every column of the sheet, in its own order". Numbers are 1-based on
 * the way in, so they match the column numbers the wizard shows; duplicates keep their first position
 * and out of range numbers are dropped.
 */
public record ColumnSelection(List<Integer> columns) {

    /** Every column of the sheet. */
    public static final ColumnSelection ALL = new ColumnSelection(List.of());

    public ColumnSelection {
        columns = List.copyOf(columns == null ? List.of() : columns);
    }

    /**
     * Parses a comma separated list of 1-based column numbers.
     *
     * @param text request value, blank or {@code null} means every column
     * @return the selection
     * @throws IllegalArgumentException when a part is not a positive column number
     */
    public static ColumnSelection parse(String text) {
        if (text == null || text.isBlank()) {
            return ALL;
        }
        Set<Integer> unique = new LinkedHashSet<>();
        for (String part : text.split(",")) {
            String value = part.trim();
            if (value.isEmpty()) {
                continue;
            }
            int number;
            try {
                number = Integer.parseInt(value);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Unsupported column number '" + value + "'");
            }
            if (number <= 0) {
                throw new IllegalArgumentException("Unsupported column number '" + value + "'");
            }
            unique.add(number - 1);
        }
        return unique.isEmpty() ? ALL : new ColumnSelection(new ArrayList<>(unique));
    }

    /** Builds a selection from 0-based column indices, dropping duplicates. */
    public static ColumnSelection of(List<Integer> zeroBased) {
        if (zeroBased == null || zeroBased.isEmpty()) {
            return ALL;
        }
        return new ColumnSelection(new ArrayList<>(new LinkedHashSet<>(zeroBased)));
    }

    /** True when the preview reads fewer or reordered columns. */
    public boolean active() {
        return !columns.isEmpty();
    }

    public int size() {
        return columns.size();
    }

    /** Comma separated 1-based numbers, used inside cache keys and request values. */
    public String cacheKey() {
        return active()
                ? columns.stream().map(column -> String.valueOf(column + 1)).collect(Collectors.joining(","))
                : "all";
    }
}
