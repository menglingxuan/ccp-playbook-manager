package ac.core.service.importflow;

import ac.domain.analysis.SheetPreview;

/**
 * Wizard preview response.
 *
 * @param upload      upload summary
 * @param sheetIndex  resolved sheet index
 * @param productId   product used for the preview
 * @param productName name of the previewed product
 * @param preview     analysed sheet
 */
public record PreviewResponse(UploadView upload, int sheetIndex, String productId, String productName,
        SheetPreview preview) {
}
