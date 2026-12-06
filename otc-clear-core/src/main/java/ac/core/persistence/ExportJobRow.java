package ac.core.persistence;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;

/**
 * Persisted export job row.
 *
 * @param name display name of the record, editable; an export writes the file name here by default
 * @param note free text remark shown on the export list, may be {@code null}
 * @param favorite true when the browser keeps the record in its favorites
 * @param tags user tags of the browser, stored as {@code ,a,b,} so an exact tag match stays a LIKE
 */
public record ExportJobRow(
        String id,
        String tenantId,
        String productId,
        String productName,
        String scopeType,
        String batchId,
        int rowCount,
        String name,
        String fileName,
        String storagePath,
        long fileSize,
        String optionsJson,
        String status,
        String message,
        String note,
        boolean favorite,
        String tags,
        String createdBy,
        LocalDateTime createdAt) {

    /** Name the console shows: the stored name, or the file name for a row written without one. */
    public String displayName() {
        return name == null || name.isBlank() ? fileName : name;
    }

    /** Tags of the record without the matching sentinel characters. */
    public List<String> tagList() {
        if (tags == null || tags.isBlank()) {
            return List.of();
        }
        return Arrays.stream(tags.split(","))
                .map(String::trim)
                .filter(tag -> !tag.isEmpty())
                .toList();
    }
}
