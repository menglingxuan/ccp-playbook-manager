package ac.core.service.product;

import ac.core.common.ApiException;
import ac.core.common.ErrorCode;
import ac.core.config.AppProperties;
import ac.core.service.meta.RequiredMeta;
import ac.core.service.product.ProductDefinitionService.QuickField;
import ac.domain.table.CsvTableReader;
import ac.domain.table.ExcelTableReader;
import ac.domain.table.RawRow;
import ac.domain.table.RawTable;
import ac.domain.table.SheetMeta;
import ac.domain.table.TableLimits;
import ac.domain.table.TableReadException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * Quick field import: turns the columns of a CSV or Excel file into field definitions.
 *
 * <p>Reading always works on a window of the sheet - sheet, header row, first and last column, first and
 * last data row - so a file with a title above the header and notes below the data still maps cleanly.
 * The window is scanned row by row: a column with an empty cell is suggested as optional while a column
 * filled everywhere is suggested as required, and the dialog may still override that per column.
 *
 * <p>The analysis (columns, blank counts, sample values) and the data pages are separate requests: the
 * browser keeps the chosen file and posts it again for another page, so no upload is stored on the
 * server. Creating the fields posts the reviewed column list and needs no file at all.
 */
@Slf4j
@Service
public class QuickFieldImportService {

    /** Data rows scanned for the required flag and the row count of the window. */
    static final int MAX_SCAN_ROWS = 20_000;

    /** Rows of one data preview page unless the caller asks otherwise. */
    static final int DEFAULT_PAGE_SIZE = 20;

    /** Largest page the data preview may request. */
    static final int MAX_PAGE_SIZE = 200;

    /** Rows converted per read when a page is fetched, so one page request stays cheap. */
    private static final int READ_CHUNK = 1_000;

    /** How the header text is rewritten before the field is created. */
    public enum HeaderCase {
        NONE, UPPER, LOWER
    }

    /**
     * Caller supplied window options; every value may be {@code null}, which selects the default.
     *
     * @param sheetIndex    zero based sheet, Excel only
     * @param headerRow     1-based row holding the column names, default 1
     * @param dataStartRow  1-based first data row, default the row after the header
     * @param dataEndRow    1-based last data row, {@code null} means "until the end of the sheet"
     * @param startColumn   1-based first column, default the first column
     * @param endColumn     1-based last column, default the last column of the header row
     * @param skipEmptyRows ignore completely blank data rows, default {@code true}
     * @param headerCase    rewrite of the header text, default {@link HeaderCase#NONE}
     * @param trim          strip the surrounding spaces of a data cell, default {@code true}; the
     *                      header text is always trimmed
     * @param offset        zero based index of the first data row of the preview page
     * @param limit         page size of the data preview, {@code null} means the default
     */
    public record Options(Integer sheetIndex, Integer headerRow, Integer dataStartRow, Integer dataEndRow,
            Integer startColumn, Integer endColumn, Boolean skipEmptyRows, Boolean trim,
            HeaderCase headerCase, Integer offset, Integer limit) {
    }

    /**
     * Last row and column that hold content.
     *
     * @param sheetName  analysed sheet
     * @param sheetIndex analysed sheet index
     * @param lastRow    1-based last row with content
     * @param lastColumn 1-based last column with content
     */
    public record Bounds(String sheetName, int sheetIndex, int lastRow, int lastColumn) {
    }

    /** Value type offered by the type column of the field preview. */
    public record ValueType(String id, String label) {
    }

    /**
     * One column of the analysed file.
     *
     * @param number     1-based position of the column inside the file, for the preview
     * @param header     header text after the case rewrite
     * @param exists     true when the owner already defines a field with this header (it is skipped)
     * @param required   suggested required flag, derived from the blank cells of the data rows
     * @param emptyCount data rows whose cell in this column is empty
     * @param sample     first non blank value of the column, empty when every cell is empty
     */
    public record Column(int number, String header, boolean exists, boolean required, int emptyCount,
            String sample) {
    }

    /**
     * Analysis of one file, backing the field preview and the first data page.
     *
     * @param fileName     original file name
     * @param fileType     {@code CSV}, {@code XLSX} or {@code XLS}
     * @param sheetName    analysed sheet, the file name for a delimited file
     * @param sheetNames   selectable sheets, one entry for a delimited file
     * @param sheetIndex   analysed sheet index, 0 for a delimited file
     * @param headerRow    resolved 1-based header row
     * @param dataStartRow resolved 1-based first data row of the window
     * @param dataEndRow   resolved 1-based last data row of the window, 0 when it runs to the end
     * @param startColumn  resolved 1-based first column
     * @param endColumn    resolved 1-based last column
     * @param totalRows    data rows of the window after blank rows were skipped
     * @param truncated    true when more data rows exist than the scan reads
     * @param columns      analysed columns in file order
     * @param rows         first data page, aligned with {@code columns}
     * @param offset       offset of {@code rows}
     * @param limit        page size of the data preview
     * @param hasMore      true when more data rows exist after this page
     * @param valueTypes   value types the dialog may assign to a column
     * @param defaultValueTypeId value type every column starts with, text
     * @param issue        why no column was found, {@code null} when the analysis is usable
     */
    public record Analysis(String fileName, String fileType, String sheetName, List<String> sheetNames,
            int sheetIndex, int headerRow, int dataStartRow, int dataEndRow, int startColumn, int endColumn,
            int totalRows, boolean truncated, List<Column> columns, List<List<String>> rows, int offset,
            int limit, boolean hasMore, List<ValueType> valueTypes, String defaultValueTypeId,
            String issue) {
    }

    /**
     * One page of the data preview.
     *
     * @param offset  zero based index of the first row
     * @param limit   requested page size
     * @param hasMore true when more data rows exist after this page
     * @param rows    cell texts, aligned with the analysed columns
     */
    public record Page(int offset, int limit, boolean hasMore, List<List<String>> rows) {
    }

    /** Resolved options, all defaults applied. */
    private record Resolved(int sheetIndex, int headerRow, int dataStartRow, int dataEndRow, int startColumn,
            int endColumn, boolean skipEmptyRows, boolean trim, HeaderCase headerCase, int offset,
            int limit) {
    }

    /** Sheet level facts shared by the analysis and the paging request. */
    private record Source(String fileName, String fileType, String sheetName, List<String> sheetNames,
            Resolved options) {
    }

    /** Column window of the file: position inside the sheet and resolved header text. */
    private record Columns(List<Integer> positions, List<String> headers) {
    }

    private final ProductDefinitionService definitions;
    private final MetaLookup metaLookup;
    private final AppProperties properties;

    public QuickFieldImportService(ProductDefinitionService definitions, MetaLookup metaLookup,
            AppProperties properties) {
        this.definitions = definitions;
        this.metaLookup = metaLookup;
        this.properties = properties;
    }

    // ------------------------------------------------------------------ preview

    /** Analyses a file for the base product, without creating anything. */
    public Analysis inspectBase(String tenantId, String baseProductId, InputStream content, String fileName,
            Options options) {
        return inspect(tenantId, content, fileName, options,
                definitions.baseFieldHeaders(tenantId, baseProductId));
    }

    /** Analyses a file for a product of a standalone base product, without creating anything. */
    public Analysis inspectProduct(String tenantId, String productId, InputStream content, String fileName,
            Options options) {
        return inspect(tenantId, content, fileName, options,
                definitions.productFieldHeaders(tenantId, productId));
    }

    /** Returns one page of the data preview for the base product window. */
    public Page rowsBase(String tenantId, String baseProductId, InputStream content, String fileName,
            Options options) {
        return page(content, fileName, options);
    }

    /** Returns one page of the data preview for the product window. */
    public Page rowsProduct(String tenantId, String productId, InputStream content, String fileName,
            Options options) {
        return page(content, fileName, options);
    }

    private Analysis inspect(String tenantId, InputStream content, String fileName, Options options,
            Set<String> existing) {
        return withTempFile(content, fileName, (file, type) -> {
            Source source = describe(file, type, fileName, options);
            Columns columns = columns(file, type, source);
            List<ValueType> valueTypes = valueTypes(tenantId);
            if (columns.positions().isEmpty()) {
                return emptyAnalysis(source, valueTypes, "Row " + source.options().headerRow() + " of '"
                        + fileName + "' has no column names inside the selected column range");
            }
            Map<String, Integer> blankCounts = new LinkedHashMap<>();
            Map<String, String> samples = new LinkedHashMap<>();
            Scan scan = scan(file, type, source, columns, blankCounts, samples);
            List<Column> analysed = new ArrayList<>(columns.positions().size());
            for (int index = 0; index < columns.positions().size(); index++) {
                String header = columns.headers().get(index);
                int empty = blankCounts.getOrDefault(header, 0);
                analysed.add(new Column(columns.positions().get(index) + 1, header,
                        existing.contains(header.toLowerCase(Locale.ROOT)), empty == 0, empty,
                        samples.getOrDefault(header, "")));
            }
            Resolved resolved = source.options();
            return new Analysis(fileName, type, source.sheetName(), source.sheetNames(),
                    resolved.sheetIndex(), resolved.headerRow(), resolved.dataStartRow(),
                    resolved.dataEndRow(), resolved.startColumn(), resolved.endColumn(), scan.totalRows(),
                    scan.truncated(), List.copyOf(analysed), scan.rows(), 0, resolved.limit(), scan.hasMore(),
                    valueTypes, RequiredMeta.TEXT_ID, null);
        });
    }

    private Page page(InputStream content, String fileName, Options options) {
        return withTempFile(content, fileName, (file, type) -> {
            Source source = describe(file, type, fileName, options);
            Columns columns = columns(file, type, source);
            if (columns.positions().isEmpty()) {
                return new Page(source.options().offset(), source.options().limit(), false, List.of());
            }
            return readPage(file, type, source, columns);
        });
    }

    // ------------------------------------------------------------------ create

    /** Creates the reviewed columns on the base product and returns the created field keys. */
    public List<String> createBase(String tenantId, String baseProductId, List<QuickField> fields) {
        return definitions.importBaseFields(tenantId, baseProductId, fields);
    }

    /** Creates the reviewed columns inside a product of a standalone base product. */
    public List<String> createProduct(String tenantId, String productId, List<QuickField> fields) {
        return definitions.importProductFields(tenantId, productId, fields);
    }

    /**
     * Last row and column that hold content, so the dialog can pin the end of the window.
     *
     * <p>A workbook answers from the sheet metadata, a delimited file has to be streamed once; either
     * way nothing is materialised and no cells are converted.
     */
    public Bounds bounds(String tenantId, InputStream content, String fileName, Options options) {
        return withTempFile(content, fileName, (file, type) -> {
            Source source = describe(file, type, fileName, options);
            int[] bounds = type.equals("CSV")
                    ? CsvTableReader.bounds(file, limits())
                    : ExcelTableReader.bounds(file, source.options().sheetIndex());
            return new Bounds(source.sheetName(), source.options().sheetIndex(), bounds[0], bounds[1]);
        });
    }

    /** Value types the dialog offers, system values first and custom ones after them. */
    public List<ValueType> valueTypes(String tenantId) {
        List<ValueType> types = new ArrayList<>();
        metaLookup.load(tenantId).valueTypes()
                .forEach((id, spec) -> types.add(new ValueType(id, spec.label())));
        return types;
    }

    // ------------------------------------------------------------------ reading

    /** Copies the upload to a temporary file so the readers can seek and re-read it. */
    private <T> T withTempFile(InputStream content, String fileName, FileWork<T> work) {
        if (fileName == null || fileName.isBlank()) {
            throw ApiException.invalid("File name is required");
        }
        if (content == null) {
            throw ApiException.invalid("Choose a file to read the column names from");
        }
        String type = detectType(fileName);
        String suffix = type.equals("CSV") ? ".csv" : "." + type.toLowerCase(Locale.ROOT);
        Path temp = null;
        try {
            temp = Files.createTempFile("quick-fields-", suffix);
            Files.copy(content, temp, StandardCopyOption.REPLACE_EXISTING);
            return work.apply(temp, type);
        } catch (TableReadException e) {
            throw ApiException.invalid(e.getMessage());
        } catch (IOException e) {
            log.warn("Cannot read the quick field source {}", fileName, e);
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "The file could not be read");
        } finally {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException e) {
                    log.debug("Cannot remove the temporary quick field file {}", temp, e);
                }
            }
        }
    }

    private interface FileWork<T> {
        T apply(Path file, String type) throws IOException;
    }

    /** Resolves the sheet and the option defaults of the request. */
    private Source describe(Path file, String type, String fileName, Options options) {
        List<SheetMeta> sheets = type.equals("CSV")
                ? List.of()
                : ExcelTableReader.listSheets(file, properties.getLimits().getMaxSheets());
        List<String> sheetNames = sheets.stream().map(SheetMeta::name).toList();
        int sheetIndex = resolveSheetIndex(options, sheets.size());
        String sheetName = sheets.isEmpty() ? fileName : sheets.get(sheetIndex).name();
        return new Source(fileName, type, sheetName,
                sheetNames.isEmpty() ? List.of(fileName) : sheetNames, resolve(options, sheetIndex));
    }

    /** Reads the header row and resolves which sheet columns take part in the import. */
    private Columns columns(Path file, String type, Source source) {
        Resolved resolved = source.options();
        RawTable head = readWindow(file, type, resolved.sheetIndex(), resolved.headerRow() - 1, 1);
        if (head.rowCount() == 0) {
            return new Columns(List.of(), List.of());
        }
        RawRow headerRow = head.row(0);
        int lastAvailable = Math.max(head.columnCount() - 1, lastNonBlank(headerRow));
        int firstColumn = resolved.startColumn() - 1;
        if (firstColumn > lastAvailable) {
            return new Columns(List.of(), List.of());
        }
        int lastColumn = Math.min(resolved.endColumn() - 1, Math.max(lastAvailable, firstColumn));
        List<Integer> positions = new ArrayList<>();
        List<String> headers = new ArrayList<>();
        for (int column = firstColumn; column <= lastColumn; column++) {
            // the header is always trimmed: it names the field
            String raw = headerRow.text(column).trim();
            if (raw.isEmpty()) {
                continue;
            }
            positions.add(column);
            headers.add(applyCase(raw, resolved.headerCase()));
        }
        return new Columns(List.copyOf(positions), List.copyOf(headers));
    }

    /** Blank cell count and first value per column, plus the row count of the window. */
    private Scan scan(Path file, String type, Source source, Columns columns,
            Map<String, Integer> blankCounts, Map<String, String> samples) {
        Resolved resolved = source.options();
        int windowRows = windowRows(resolved);
        List<List<String>> page = new ArrayList<>();
        int total = 0;
        int readRows = 0;
        boolean hasMore = false;
        while (readRows < windowRows) {
            int keep = Math.min(READ_CHUNK, windowRows - readRows);
            RawTable chunk = readWindow(file, type, resolved.sheetIndex(),
                    resolved.dataStartRow() - 1 + readRows, keep);
            if (chunk.rowCount() == 0) {
                break;
            }
            for (int index = 0; index < chunk.rowCount(); index++) {
                readRows++;
                RawRow row = chunk.row(index);
                if (resolved.skipEmptyRows() && row.isBlank()) {
                    continue;
                }
                List<String> values = new ArrayList<>(columns.positions().size());
                for (int column = 0; column < columns.positions().size(); column++) {
                    String text = cellText(row, columns.positions().get(column), resolved.trim());
                    String header = columns.headers().get(column);
                    if (text.isEmpty()) {
                        blankCounts.merge(header, 1, Integer::sum);
                    } else {
                        samples.putIfAbsent(header, text);
                    }
                    values.add(text);
                }
                if (total < resolved.limit()) {
                    page.add(values);
                } else {
                    hasMore = true;
                }
                total++;
            }
        }
        boolean truncated = resolved.dataEndRow() <= 0 && readRows >= windowRows;
        return new Scan(total, truncated, List.copyOf(page), hasMore);
    }

    /** Reads the requested page of the data preview. */
    private Page readPage(Path file, String type, Source source, Columns columns) {
        Resolved resolved = source.options();
        int windowRows = windowRows(resolved);
        int wanted = resolved.offset() + resolved.limit();
        List<List<String>> page = new ArrayList<>();
        boolean hasMore = false;
        int matched = 0;
        int readRows = 0;
        boolean done = false;
        while (readRows < windowRows && !done) {
            int keep = Math.min(READ_CHUNK, windowRows - readRows);
            RawTable chunk = readWindow(file, type, resolved.sheetIndex(),
                    resolved.dataStartRow() - 1 + readRows, keep);
            if (chunk.rowCount() == 0) {
                break;
            }
            for (int index = 0; index < chunk.rowCount(); index++) {
                readRows++;
                RawRow row = chunk.row(index);
                if (resolved.skipEmptyRows() && row.isBlank()) {
                    continue;
                }
                if (matched >= wanted) {
                    hasMore = true;
                    done = true;
                    break;
                }
                if (matched >= resolved.offset()) {
                    List<String> values = new ArrayList<>(columns.positions().size());
                    for (Integer position : columns.positions()) {
                        values.add(cellText(row, position, resolved.trim()));
                    }
                    page.add(values);
                }
                matched++;
            }
        }
        return new Page(resolved.offset(), resolved.limit(), hasMore, List.copyOf(page));
    }

    /** Cell text as the window asks for it: trimmed unless the caller keeps the raw value. */
    private static String cellText(RawRow row, int column, boolean trim) {
        String text = row.text(column);
        return trim ? text.trim() : text;
    }

    private TableLimits limits() {
        return new TableLimits(properties.getLimits().getMaxColumns(),
                properties.getLimits().getMaxCellLength());
    }

    private RawTable readWindow(Path file, String type, int sheetIndex, int skipRows, int keepRows) {
        TableLimits limits = limits();
        return type.equals("CSV")
                ? CsvTableReader.readPage(file, skipRows, keepRows, null, limits)
                : ExcelTableReader.readSheetPage(file, sheetIndex, skipRows, keepRows, limits);
    }

    /** Rows of the window that may be read, capped so a huge export stays a preview. */
    private static int windowRows(Resolved resolved) {
        int limit = resolved.dataEndRow() > 0
                ? Math.min(resolved.dataEndRow() - resolved.dataStartRow() + 1, MAX_SCAN_ROWS)
                : MAX_SCAN_ROWS;
        return Math.max(limit, 0);
    }

    /** Analysis of a window that holds no usable column, carrying the reason for the screen. */
    private static Analysis emptyAnalysis(Source source, List<ValueType> valueTypes, String issue) {
        Resolved resolved = source.options();
        return new Analysis(source.fileName(), source.fileType(), source.sheetName(), source.sheetNames(),
                resolved.sheetIndex(), resolved.headerRow(), resolved.dataStartRow(), resolved.dataEndRow(),
                resolved.startColumn(), resolved.endColumn(), 0, false, List.of(), List.of(), 0,
                resolved.limit(), false, valueTypes, RequiredMeta.TEXT_ID, issue);
    }

    /** Index of the last non blank cell of a row, {@code -1} when the row is empty. */
    private static int lastNonBlank(RawRow row) {
        String[] texts = row.texts();
        for (int column = texts.length - 1; column >= 0; column--) {
            if (!row.text(column).isBlank()) {
                return column;
            }
        }
        return -1;
    }

    private static String applyCase(String header, HeaderCase headerCase) {
        return switch (headerCase) {
            case NONE -> header;
            case UPPER -> header.toUpperCase(Locale.ROOT);
            case LOWER -> header.toLowerCase(Locale.ROOT);
        };
    }

    // ------------------------------------------------------------------ option resolution

    private static int resolveSheetIndex(Options options, int sheetCount) {
        int requested = options == null || options.sheetIndex() == null ? 0 : options.sheetIndex();
        if (requested < 0) {
            return 0;
        }
        if (sheetCount > 0 && requested >= sheetCount) {
            throw ApiException.invalid("Sheet " + (requested + 1) + " does not exist");
        }
        return requested;
    }

    /**
     * Applies the defaults and rejects ranges that cannot be read, so the preview and the creating
     * request never disagree about the rows or columns they work on.
     */
    private static Resolved resolve(Options options, int sheetIndex) {
        Options given = options == null
                ? new Options(null, null, null, null, null, null, null, null, null, null, null) : options;
        int headerRow = given.headerRow() == null ? 1 : given.headerRow();
        if (headerRow < 1) {
            throw ApiException.invalid("The header row must be 1 or greater");
        }
        int dataStartRow = given.dataStartRow() == null ? headerRow + 1 : given.dataStartRow();
        if (dataStartRow <= headerRow) {
            throw ApiException.invalid("The data start row must be after the header row");
        }
        int dataEndRow = given.dataEndRow() == null ? 0 : given.dataEndRow();
        if (dataEndRow > 0 && dataEndRow < dataStartRow) {
            throw ApiException.invalid("The data end row must not be before the data start row");
        }
        int startColumn = given.startColumn() == null ? 1 : given.startColumn();
        if (startColumn < 1) {
            throw ApiException.invalid("The start column must be 1 or greater");
        }
        if (given.endColumn() != null && given.endColumn() < startColumn) {
            throw ApiException.invalid("The end column must not be before the start column");
        }
        int endColumn = given.endColumn() == null ? Integer.MAX_VALUE : given.endColumn();
        int offset = given.offset() == null || given.offset() < 0 ? 0 : given.offset();
        int limit = given.limit() == null || given.limit() < 1
                ? DEFAULT_PAGE_SIZE : Math.min(given.limit(), MAX_PAGE_SIZE);
        return new Resolved(sheetIndex, headerRow, dataStartRow, dataEndRow, startColumn, endColumn,
                given.skipEmptyRows() == null || given.skipEmptyRows(),
                given.trim() == null || given.trim(),
                given.headerCase() == null ? HeaderCase.NONE : given.headerCase(), offset, limit);
    }

    /** Accepted file types, shared with the import wizard so both refuse the same files. */
    private static String detectType(String fileName) {
        String lower = fileName.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".xlsx")) {
            return "XLSX";
        }
        if (lower.endsWith(".xls")) {
            return "XLS";
        }
        if (lower.endsWith(".csv")) {
            return "CSV";
        }
        throw new ApiException(ErrorCode.UNSUPPORTED_MEDIA_TYPE,
                "Only .xlsx, .xls and .csv files are supported");
    }

    /** Result of {@link #scan}; the blank counts are collected into the caller maps. */
    private record Scan(int totalRows, boolean truncated, List<List<String>> rows, boolean hasMore) {
    }
}
