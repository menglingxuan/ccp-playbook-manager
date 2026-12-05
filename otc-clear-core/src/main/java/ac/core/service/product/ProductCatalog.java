package ac.core.service.product;

import ac.core.common.ApiException;
import ac.core.common.ErrorCode;
import ac.core.persistence.BaseProductRepository;
import ac.core.persistence.ProductRepository;
import ac.domain.product.FieldDef;
import ac.domain.product.ProductSchema;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * Resolves the active product schemas used by import, export, clone and search.
 *
 * <p>Schemas are read from the product definition tables and cached until the definition changes.
 */
@Component
public class ProductCatalog {

    private final ProductRepository products;
    private final BaseProductRepository baseProducts;
    private final MetaLookup metaLookup;
    private final ProductSchemaMapper mapper;
    private final Map<String, ProductSchema> cache = new ConcurrentHashMap<>();

    public ProductCatalog(ProductRepository products, BaseProductRepository baseProducts,
            MetaLookup metaLookup, ProductSchemaMapper mapper) {
        this.products = products;
        this.baseProducts = baseProducts;
        this.metaLookup = metaLookup;
        this.mapper = mapper;
    }

    public List<ProductSchema> all(String tenantId) {
        MetaLookup.Lookup lookup = metaLookup.load(tenantId);
        List<ProductSchema> schemas = new ArrayList<>();
        for (ProductRepository.ProductRow row : products.listActive(tenantId)) {
            schemas.add(schemaOf(tenantId, row, lookup));
        }
        return List.copyOf(schemas);
    }

    /**
     * Product of a tenant together with the base product it derives from, so a picker can group by
     * base product.
     *
     * @param schema          resolved definition
     * @param baseProductId   owning base product
     * @param baseProductName display name of the base product, blank when it is missing
     */
    public record ProductWithBase(ProductSchema schema, String baseProductId, String baseProductName) {
    }

    /** Active products with their base product, in the catalogue order (base product then name). */
    public List<ProductWithBase> allWithBase(String tenantId) {
        Map<String, String> baseNames = new java.util.HashMap<>();
        for (BaseProductRepository.BaseProductRow base : baseProducts.listAll(tenantId)) {
            baseNames.put(base.id(), base.name());
        }
        MetaLookup.Lookup lookup = metaLookup.load(tenantId);
        List<ProductWithBase> entries = new ArrayList<>();
        for (ProductRepository.ProductRow row : products.listActive(tenantId)) {
            entries.add(new ProductWithBase(schemaOf(tenantId, row, lookup), row.baseProductId(),
                    baseNames.getOrDefault(row.baseProductId(), "")));
        }
        return List.copyOf(entries);
    }

    public Optional<ProductSchema> find(String tenantId, String productId) {
        if (productId == null || productId.isBlank()) {
            return Optional.empty();
        }
        String key = cacheKey(tenantId, productId.trim());
        ProductSchema cached = cache.get(key);
        if (cached != null) {
            return Optional.of(cached);
        }
        return products.findById(tenantId, productId.trim())
                .map(row -> schemaOf(tenantId, row, metaLookup.load(tenantId)));
    }

    public ProductSchema require(String tenantId, String productId) {
        if (productId == null || productId.isBlank()) {
            throw ApiException.invalid("Product id is required");
        }
        return find(tenantId, productId).orElseThrow(
                () -> ApiException.notFound("Unknown product '" + productId + "'"));
    }

    /**
     * Resolves a product that may be used for an import.
     *
     * @throws ApiException {@code PRODUCT_DEFINITION_INVALID} when the definition cannot map columns
     */
    public ProductSchema requireImportable(String tenantId, String productId) {
        ProductSchema schema = require(tenantId, productId);
        if (!schema.definitionValid()) {
            throw new ApiException(ErrorCode.PRODUCT_DEFINITION_INVALID,
                    "Product '" + schema.name() + "' cannot be imported: the column name(s) "
                            + String.join(", ", schema.duplicateTradeHeaders())
                            + " are declared more than once while strict matching is off."
                            + " Remove the duplicated column or enable strict matching.",
                    Map.of("productId", schema.id(),
                            "duplicateHeaders", schema.duplicateTradeHeaders()));
        }
        return schema;
    }

    public FieldDef requireField(String tenantId, String productId, String fieldKey) {
        return require(tenantId, productId).requireField(fieldKey);
    }

    public void invalidate(String tenantId) {
        String prefix = tenantId + "|";
        cache.keySet().removeIf(key -> key.startsWith(prefix));
    }

    public void invalidate(String tenantId, String productId) {
        if (productId != null) {
            cache.remove(cacheKey(tenantId, productId.trim()));
        }
    }

    /** Base product schema preview, used by the definition screens. */
    public ProductSchema baseSchema(String tenantId, String baseProductId) {
        BaseProductRepository.BaseProductRow base = baseProducts.findById(tenantId, baseProductId)
                .orElseThrow(() -> ApiException.notFound("Base product " + baseProductId + " does not exist"));
        return mapper.toBaseSchema(base, baseProducts.listFields(tenantId, baseProductId),
                metaLookup.load(tenantId));
    }

    private ProductSchema schemaOf(String tenantId, ProductRepository.ProductRow row, MetaLookup.Lookup lookup) {
        ProductSchema schema = mapper.toSchema(row, products.listFields(tenantId, row.id()), lookup);
        cache.put(cacheKey(tenantId, schema.id()), schema);
        return schema;
    }

    private static String cacheKey(String tenantId, String productId) {
        return tenantId + "|" + productId;
    }
}
