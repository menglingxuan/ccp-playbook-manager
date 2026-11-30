package ac.core.service.product;

import ac.core.common.TimeProvider;
import ac.core.persistence.BaseProductRepository;
import ac.core.persistence.ProductRepository;
import java.time.LocalDateTime;
import org.springframework.stereotype.Component;

/**
 * Recomputes the stored definition fingerprints after a change that influences them.
 *
 * <p>A product fingerprint covers the field definition <em>and</em> the dictionary values its value
 * types allow, so adding, renaming, disabling or removing a meta member changes the fingerprint of
 * every product that uses that value type. The runtime schemas are cached per product, so the cache is
 * dropped as well: an import must validate against the dictionary as it stands now, not against the
 * one that was loaded before the edit.
 */
@Component
public class SchemaRefresher {

    private final BaseProductRepository bases;
    private final ProductRepository products;
    private final ProductSchemaMapper mapper;
    private final MetaLookup metaLookup;
    private final ProductCatalog catalog;
    private final TimeProvider time;

    public SchemaRefresher(BaseProductRepository bases, ProductRepository products,
            ProductSchemaMapper mapper, MetaLookup metaLookup, ProductCatalog catalog,
            TimeProvider time) {
        this.bases = bases;
        this.products = products;
        this.mapper = mapper;
        this.metaLookup = metaLookup;
        this.catalog = catalog;
        this.time = time;
    }

    /**
     * Recomputes the fingerprint of every base product and product of the tenant, then drops the
     * cached runtime schemas of that tenant.
     *
     * @param tenantId tenant whose definitions changed
     */
    public void refreshAll(String tenantId) {
        MetaLookup.Lookup lookup = metaLookup.load(tenantId);
        LocalDateTime now = time.nowUtc();
        for (BaseProductRepository.BaseProductRow base : bases.listAll(tenantId)) {
            String hash = mapper.toBaseSchema(base, bases.listFields(tenantId, base.id()), lookup)
                    .schemaHash();
            bases.updateSchemaHash(base.id(), hash, now);
        }
        for (ProductRepository.ProductRow product : products.listAll(tenantId)) {
            String hash = mapper.toSchema(product, products.listFields(tenantId, product.id()), lookup)
                    .schemaHash();
            products.updateSchemaHash(product.id(), hash, now);
        }
        catalog.invalidate(tenantId);
    }
}
