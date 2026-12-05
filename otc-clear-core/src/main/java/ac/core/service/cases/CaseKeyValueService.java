package ac.core.service.cases;

import ac.core.common.JsonSupport;
import ac.core.persistence.TestCaseRecord;
import ac.core.persistence.TestCaseRepository;
import ac.core.service.product.ProductCatalog;
import ac.domain.casefile.CellTexts;
import ac.domain.product.FieldCodec;
import ac.domain.product.FieldDef;
import ac.domain.product.ProductSchema;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * Keeps the stored key value of a case row in line with the product key field.
 *
 * <p>{@code test_case.key_value} and the key part of {@code search_text} are written when a row is
 * imported or edited, because they cannot be derived in SQL: they need the product definition. When
 * the key field of a product changes, the rows that are already stored are recomputed here so the
 * case list and the search index keep answering with the current key column.
 */
@Component
public class CaseKeyValueService {

    private static final int CHUNK = 500;

    private final TestCaseRepository caseRepository;
    private final ProductCatalog products;
    private final CaseJsonCodec codec;
    private final JsonSupport json;

    public CaseKeyValueService(TestCaseRepository caseRepository, ProductCatalog products,
            CaseJsonCodec codec, JsonSupport json) {
        this.caseRepository = caseRepository;
        this.products = products;
        this.codec = codec;
        this.json = json;
    }

    /**
     * Recomputes the key value of every case of one product.
     *
     * @return number of rows whose stored key value changed
     */
    public int refreshProduct(String tenantId, String productId) {
        Optional<ProductSchema> found = products.find(tenantId, productId);
        if (found.isEmpty()) {
            return 0;
        }
        ProductSchema schema = found.get();
        int updated = 0;
        String afterId = "";
        while (true) {
            List<TestCaseRecord> chunk = caseRepository.pageByProduct(tenantId, productId, afterId, CHUNK);
            if (chunk.isEmpty()) {
                return updated;
            }
            for (TestCaseRecord row : chunk) {
                afterId = row.id();
                updated += refresh(schema, row);
            }
        }
    }

    /** Rewrites key value and search text of one row when they differ; returns 1 when touched. */
    private int refresh(ProductSchema schema, TestCaseRecord row) {
        CellTexts texts = codec.texts(row);
        String keyValue = keyValue(schema, texts);
        String searchText = searchText(keyValue, texts, row);
        String current = row.keyValue() == null ? "" : row.keyValue();
        if (current.equals(keyValue == null ? "" : keyValue) && searchText.equals(row.searchText())) {
            return 0;
        }
        return caseRepository.updateKeyValue(row.tenantId(), row.id(), keyValue, searchText);
    }

    /** Unique key text of one row, taken from the original text of the key field. */
    private String keyValue(ProductSchema schema, CellTexts texts) {
        FieldDef unique = schema.uniqueField();
        if (unique == null) {
            return null;
        }
        String text = texts.trade(unique.key());
        return text == null || text.isBlank() ? null : FieldCodec.canonical(unique, text);
    }

    private String searchText(String keyValue, CellTexts texts, TestCaseRecord row) {
        StringBuilder sb = new StringBuilder();
        append(sb, keyValue);
        texts.data().values().forEach(value -> append(sb, value));
        texts.managed().values().forEach(value -> append(sb, value));
        Map<String, Object> extras = json.toMapOrEmpty(row.extrasJson());
        extras.values().forEach(value -> append(sb, value == null ? null : String.valueOf(value)));
        return sb.toString();
    }

    private static void append(StringBuilder sb, String value) {
        if (value == null || value.isBlank()) {
            return;
        }
        if (sb.length() > 0) {
            sb.append(' ');
        }
        sb.append(value);
    }
}
