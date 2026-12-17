package ac.core.service.product;

import ac.core.persistence.BaseProductRepository;
import ac.core.persistence.ProductRepository;
import ac.core.service.meta.RequiredMeta;
import ac.domain.product.FieldDef;
import ac.domain.product.FieldFormats;
import ac.domain.product.FieldRole;
import ac.domain.product.ProductSchema;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** Turns persisted product definition rows into runtime {@link ProductSchema} instances. */
@Component
public class ProductSchemaMapper {

    public ProductSchema toSchema(ProductRepository.ProductRow product,
            List<ProductRepository.ProductFieldRow> fields, MetaLookup.Lookup lookup) {
        List<FieldDef> defs = new ArrayList<>(fields.size());
        Map<String, String> valueTypeLabels = new LinkedHashMap<>();
        for (ProductRepository.ProductFieldRow field : fields) {
            defs.add(toFieldDef(field.fieldKey(), field.header(), field.aliases(), field.valueTypeId(),
                    field.roleId(), field.tags(), field.required(), field.businessKey(), field.keyFlag(),
                    field.sortOrder(), field.remark(), field.formatHint(), field.clonePattern(),
                    field.blankColumn(), lookup));
            valueTypeLabels.put(field.fieldKey(), lookup.valueType(field.valueTypeId()).label());
        }
        return ProductSchema.assemble(product.id(), product.name(), product.description(),
                product.strictMatch(), defs, valueTypeLabels);
    }

    /** Base product schemas are only used to preview inheritance, not for imports. */
    public ProductSchema toBaseSchema(BaseProductRepository.BaseProductRow base,
            List<BaseProductRepository.BaseFieldRow> fields, MetaLookup.Lookup lookup) {
        List<FieldDef> defs = new ArrayList<>(fields.size());
        Map<String, String> valueTypeLabels = new LinkedHashMap<>();
        for (BaseProductRepository.BaseFieldRow field : fields) {
            defs.add(toFieldDef(field.fieldKey(), field.header(), field.aliases(), field.valueTypeId(),
                    field.roleId(), field.tags(), field.required(), field.businessKey(), field.keyFlag(),
                    field.sortOrder(), field.remark(), field.formatHint(), field.clonePattern(),
                    field.blankColumn(), lookup));
            valueTypeLabels.put(field.fieldKey(), lookup.valueType(field.valueTypeId()).label());
        }
        return ProductSchema.assemble(base.id(), base.name(), base.description(), false, defs,
                valueTypeLabels);
    }

    private FieldDef toFieldDef(String key, String header, List<String> aliases, String valueTypeId,
            String roleId, List<String> tagIds, boolean required, boolean businessKey, boolean keyFlag,
            int sortOrder, String remark, String formatHint, String clonePattern, boolean blankColumn,
            MetaLookup.Lookup lookup) {
        MetaLookup.ValueTypeSpec spec = lookup.valueType(valueTypeId);
        FieldRole role = RequiredMeta.isManagedRole(roleId) ? FieldRole.MANAGED : FieldRole.BUSINESS;
        List<String> tagLabels = tagIds == null ? List.of()
                : tagIds.stream().map(lookup::tagLabel).toList();
        return new FieldDef(key, sortOrder, header, aliases, spec.fieldType(), role, required, businessKey,
                keyFlag, FieldFormats.effective(spec.fieldType(), formatHint),
                clonePattern == null ? "" : clonePattern, 1, tagLabels, spec.enumValues(), blankColumn);
    }
}
