package ac.core.service.product;

import ac.core.persistence.BaseProductRepository;
import ac.core.persistence.BaseProductRepository.BaseFieldRow;
import ac.core.persistence.BaseProductRepository.BaseProductRow;
import ac.core.persistence.MetaRepository;
import ac.core.persistence.ProductRepository;
import ac.core.persistence.ProductRepository.ProductFieldRow;
import ac.core.persistence.ProductRepository.ProductRow;
import ac.core.service.meta.RequiredMeta;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * Global search across the product catalogue: base products, derived products and their fields.
 *
 * <p>The query is a list of words separated by blanks, all of which have to match (AND). A word may
 * carry a scope, {@code field:} for the column header and its aliases, {@code tag:} (or
 * {@code tags:}) for the field tags, {@code remark:} for the field remark, {@code product:} for the
 * name of a derived product and {@code name:} for the name of a base or derived product; a word
 * without a scope matches any attribute the kind of row carries. A quoted word keeps its blanks, and
 * {@code !} or {@code not:} in front of a word negates it. The result is a flat list ordered by kind
 * so the UI can group it without a second round trip.
 */
@Service
public class ProductSearchService {

    /** Maximum number of hits returned for a single query. */
    static final int HIT_LIMIT = 200;

    private static final int SNIPPET_BEFORE = 24;
    private static final int SNIPPET_AFTER = 48;

    private final BaseProductRepository baseRepository;
    private final ProductRepository productRepository;
    private final MetaLookup metaLookup;
    private final MetaRepository metaRepository;

    public ProductSearchService(BaseProductRepository baseRepository, ProductRepository productRepository,
            MetaLookup metaLookup, MetaRepository metaRepository) {
        this.baseRepository = baseRepository;
        this.productRepository = productRepository;
        this.metaLookup = metaLookup;
        this.metaRepository = metaRepository;
    }

    /** Kinds returned by the search, in display order. */
    public enum Kind {
        BASE_PRODUCT, PRODUCT, BASE_FIELD, PRODUCT_FIELD
    }

    /** Attributes a hit was matched on. */
    public enum Match {
        NAME, NICK_NAME, HEADER, ALIAS, TAG, REMARK, PRODUCT
    }

    /** Attribute a word of the query is limited to; {@code ANY} matches every attribute of the row. */
    private enum Scope {
        ANY, NAME, FIELD, TAG, REMARK, PRODUCT
    }

    /** One search word with its optional scope and negation. */
    private record Term(Scope scope, String text, boolean negate) {
    }

    /**
     * One search hit.
     *
     * @param kind            hit kind
     * @param groupId         owning product group id
     * @param groupName       owning product group name
     * @param baseProductId   owning base product id
     * @param baseProductName owning base product name
     * @param productId       product id, only for product kinds
     * @param productName     product name, only for product kinds
     * @param productNickName product nickname, only for product kinds
     * @param fieldId         field id, only for field kinds
     * @param header          column header, only for field kinds
     * @param tags            field tags, only for field kinds
     * @param matchedIn       attribute that matched
     * @param snippet         text around the match, already collapsed
     */
    public record Hit(Kind kind, String groupId, String groupName, String baseProductId,
            String baseProductName, String productId, String productName, String productNickName,
            String fieldId, String header, List<String> tags, Match matchedIn, String snippet) {

        public Hit {
            tags = tags == null ? List.of() : List.copyOf(tags);
        }
    }

    /**
     * Search response.
     *
     * @param query    normalized query
     * @param group    product group the search was limited to, {@code null} when global
     * @param total    number of hits
     * @param hits     hits ordered by kind
     */
    public record Result(String query, String group, int total, List<Hit> hits) {

        public Result {
            hits = List.copyOf(hits);
        }
    }

    public Result search(String tenantId, String query) {
        return search(tenantId, null, query);
    }

    /**
     * Searches the catalogue, optionally limited to one product group.
     *
     * @param groupId product group filter, {@code null} or blank searches every group
     */
    public Result search(String tenantId, String groupId, String query) {
        List<Term> terms = parse(query);
        if (terms.isEmpty()) {
            return new Result("", null, 0, List.of());
        }
        String groupFilter = groupId == null || groupId.isBlank() ? null : groupId.trim();
        Map<String, String> groupNames = new LinkedHashMap<>();
        for (MetaRepository.MetaItemRow group : metaRepository.items(tenantId,
                RequiredMeta.BASE_PRODUCT_GROUP_SET_ID)) {
            groupNames.put(group.id(), group.label());
        }
        Map<String, String> tagLabels = metaLookup.load(tenantId).tagLabels();
        List<Hit> baseHits = new ArrayList<>();
        List<Hit> productHits = new ArrayList<>();
        List<Hit> baseFieldHits = new ArrayList<>();
        List<Hit> productFieldHits = new ArrayList<>();

        for (BaseProductRow base : baseRepository.listAll(tenantId)) {
            if (groupFilter != null && !groupFilter.equals(base.groupId())) {
                continue;
            }
            String groupName = groupNames.getOrDefault(base.groupId(), "");
            if (baseHits.size() + productHits.size() + baseFieldHits.size()
                    + productFieldHits.size() >= HIT_LIMIT) {
                break;
            }
            collectBaseProduct(base, groupName, terms, baseHits);
            for (BaseFieldRow field : baseRepository.listFields(tenantId, base.id())) {
                collectField(field, terms, tagLabels, base, groupName, null, Kind.BASE_FIELD, baseFieldHits);
            }
            for (ProductRow product : productRepository.listByBaseProduct(tenantId, base.id())) {
                collectProduct(base, groupName, product, terms, productHits);
                for (ProductFieldRow field : productRepository.listFields(tenantId, product.id())) {
                    collectProductField(field, terms, tagLabels, base, groupName, product, productFieldHits);
                }
            }
        }

        List<Hit> hits = new ArrayList<>();
        hits.addAll(baseHits);
        hits.addAll(productHits);
        hits.addAll(baseFieldHits);
        hits.addAll(productFieldHits);
        if (hits.size() > HIT_LIMIT) {
            hits = hits.subList(0, HIT_LIMIT);
        }
        return new Result(normalized(query), groupFilter, hits.size(), hits);
    }

    private void collectBaseProduct(BaseProductRow base, String groupName, List<Term> terms,
            List<Hit> sink) {
        Candidate candidate = Candidate.ofName(base.name(), base.nickName());
        Match match = match(candidate, terms);
        if (match == null) {
            return;
        }
        sink.add(new Hit(Kind.BASE_PRODUCT, base.groupId(), groupName, base.id(), base.name(),
                null, null, null, null, null, List.of(), match, snippet(candidate.text(match), terms)));
    }

    private void collectProduct(BaseProductRow base, String groupName, ProductRow product,
            List<Term> terms, List<Hit> sink) {
        Candidate candidate = Candidate.ofProduct(product.name(), product.nickName());
        Match match = match(candidate, terms);
        if (match == null) {
            return;
        }
        sink.add(new Hit(Kind.PRODUCT, base.groupId(), groupName, base.id(), base.name(),
                product.id(), product.name(), product.nickName(), null, null, List.of(), match,
                snippet(candidate.text(match), terms)));
    }

    private void collectField(BaseFieldRow field, List<Term> terms, Map<String, String> tagLabels,
            BaseProductRow base, String groupName, ProductRow product, Kind kind, List<Hit> sink) {
        Candidate candidate = Candidate.ofField(field.header(), field.aliases(), field.tags(),
                field.remark(), null, null, tagLabels);
        Match match = match(candidate, terms);
        if (match == null) {
            return;
        }
        sink.add(new Hit(kind, base.groupId(), groupName, base.id(), base.name(),
                product == null ? null : product.id(), product == null ? null : product.name(),
                product == null ? null : product.nickName(), field.id(), field.header(), field.tags(),
                match, snippet(candidate.text(match), terms)));
    }

    private void collectProductField(ProductFieldRow field, List<Term> terms,
            Map<String, String> tagLabels, BaseProductRow base, String groupName, ProductRow product,
            List<Hit> sink) {
        Candidate candidate = Candidate.ofField(field.header(), field.aliases(), field.tags(),
                field.remark(), product.name(), product.nickName(), tagLabels);
        Match match = match(candidate, terms);
        if (match == null) {
            return;
        }
        sink.add(new Hit(Kind.PRODUCT_FIELD, base.groupId(), groupName, base.id(), base.name(),
                product.id(), product.name(), product.nickName(), field.id(), field.header(), field.tags(),
                match, snippet(candidate.text(match), terms)));
    }

    /**
     * Matches one row against every word of the query.
     *
     * @return the attribute the first positive word matched, {@code null} when the row is not a hit
     */
    private static Match match(Candidate candidate, List<Term> terms) {
        Match matchedIn = null;
        for (Term term : terms) {
            boolean found = switch (term.scope()) {
                case ANY -> candidate.anyContains(term.text());
                case NAME -> candidate.nameContains(term.text());
                case FIELD -> candidate.fieldContains(term.text());
                case TAG -> candidate.tagContains(term.text());
                case REMARK -> candidate.remarkContains(term.text());
                case PRODUCT -> candidate.productContains(term.text());
            };
            // a negated word has to be absent, a positive one present
            if (found == term.negate()) {
                return null;
            }
            if (found && matchedIn == null) {
                matchedIn = candidate.detail(term);
            }
        }
        // a query built only of negations is reported on the attribute the kind always has
        return matchedIn == null ? (candidate.isField() ? Match.HEADER : Match.NAME) : matchedIn;
    }

    /** The searchable attributes of one row. */
    private record Candidate(String name, String nickName, String productName, String productNickName,
            String header, List<String> aliases, List<String> tags, String remark,
            Map<String, String> tagLabels) {

        static Candidate ofName(String name, String nickName) {
            return new Candidate(name, nickName, null, null, null, List.of(), List.of(), null, Map.of());
        }

        /** A derived product: its own name answers both the plain words and the {@code product:} scope. */
        static Candidate ofProduct(String name, String nickName) {
            return new Candidate(name, nickName, name, nickName, null, List.of(), List.of(), null, Map.of());
        }

        static Candidate ofField(String header, List<String> aliases, List<String> tags, String remark,
                String productName, String productNickName, Map<String, String> tagLabels) {
            return new Candidate(null, null, productName, productNickName, header, aliases, tags, remark,
                    tagLabels);
        }

        boolean isField() {
            return header != null;
        }

        /** Text the hit is reported on, empty when the row has no such attribute. */
        String text(Match match) {
            String value = switch (match) {
                case NAME -> name;
                case NICK_NAME -> nickName;
                case HEADER -> header;
                case ALIAS -> String.join(", ", aliases);
                case TAG -> String.join(", ", tags);
                case REMARK -> remark;
                case PRODUCT -> productName;
            };
            return value == null ? "" : value;
        }

        /** True when the word appears in any attribute the kind of row offers without a scope. */
        boolean anyContains(String text) {
            return isField()
                    ? fieldContains(text) || tagContains(text) || remarkContains(text)
                    : nameContains(text);
        }

        boolean nameContains(String text) {
            return !isField() && (contains(name, text) || contains(nickName, text));
        }

        boolean fieldContains(String text) {
            if (!isField()) {
                return false;
            }
            return headerContains(text) || aliasContains(text);
        }

        boolean tagContains(String text) {
            if (!isField()) {
                return false;
            }
            for (String tag : tags) {
                if (contains(tag, text) || contains(tagLabels.get(tag), text)) {
                    return true;
                }
            }
            return false;
        }

        boolean remarkContains(String text) {
            return isField() && contains(remark, text);
        }

        boolean productContains(String text) {
            return contains(productName, text) || contains(productNickName, text);
        }

        /** Attribute a positive word hit, used for the badge the page shows. */
        Match detail(Term term) {
            return switch (term.scope()) {
                case FIELD -> headerContains(term.text()) ? Match.HEADER : Match.ALIAS;
                case TAG -> Match.TAG;
                case REMARK -> Match.REMARK;
                case PRODUCT -> Match.PRODUCT;
                case NAME -> contains(name, term.text()) ? Match.NAME : Match.NICK_NAME;
                case ANY -> anyDetail(term.text());
            };
        }

        private Match anyDetail(String text) {
            if (!isField()) {
                return contains(name, text) ? Match.NAME : Match.NICK_NAME;
            }
            if (headerContains(text)) {
                return Match.HEADER;
            }
            return aliasContains(text) ? Match.ALIAS : tagContains(text) ? Match.TAG : Match.REMARK;
        }

        private boolean headerContains(String text) {
            return contains(header, text);
        }

        private boolean aliasContains(String text) {
            return aliases.stream().anyMatch(alias -> contains(alias, text));
        }
    }

    /** One normalized word of the query. */
    private static String normalized(String query) {
        return query == null ? "" : query.trim();
    }

    /**
     * Splits a query into words, honouring quotes and the {@code !} / {@code not:} prefixes.
     *
     * @param query raw query text
     * @return the words in typing order, empty when the query holds nothing searchable
     */
    private static List<Term> parse(String query) {
        List<Term> terms = new ArrayList<>();
        if (query == null) {
            return terms;
        }
        String text = query.trim();
        int index = 0;
        while (index < text.length()) {
            if (Character.isWhitespace(text.charAt(index))) {
                index++;
                continue;
            }
            boolean negate = false;
            if (text.charAt(index) == '!') {
                negate = true;
                index++;
            }
            // "not:" may sit in front of a qualifier as well, so it is read before the scope
            if (text.regionMatches(true, index, "not:", 0, 4)) {
                negate = true;
                index += 4;
            }
            int start = index;
            Scope scope = Scope.ANY;
            int colon = text.indexOf(':', start);
            if (colon > start && scopeOf(text.substring(start, colon)) != null) {
                scope = scopeOf(text.substring(start, colon));
                index = colon + 1;
            }
            while (index < text.length() && Character.isWhitespace(text.charAt(index))) {
                index++;
            }
            StringBuilder word = new StringBuilder();
            if (index < text.length() && text.charAt(index) == '"') {
                index++;
                while (index < text.length() && text.charAt(index) != '"') {
                    word.append(text.charAt(index));
                    index++;
                }
                index++;
            } else {
                int wordStart = index;
                while (index < text.length() && !Character.isWhitespace(text.charAt(index))) {
                    index++;
                }
                word.append(text, wordStart, index);
            }
            String value = word.toString().trim();
            if (!value.isEmpty()) {
                terms.add(new Term(scope, value.toLowerCase(Locale.ROOT), negate));
            }
        }
        return terms;
    }

    /** Scope of a qualifier token, {@code null} when the token is not a qualifier. */
    private static Scope scopeOf(String token) {
        return switch (token.toLowerCase(Locale.ROOT)) {
            case "field" -> Scope.FIELD;
            case "tag", "tags" -> Scope.TAG;
            case "remark" -> Scope.REMARK;
            case "product" -> Scope.PRODUCT;
            case "name" -> Scope.NAME;
            default -> null;
        };
    }

    private static boolean contains(String haystack, String needle) {
        return haystack != null && haystack.toLowerCase(Locale.ROOT).contains(needle);
    }

    /** Returns the text around the first match of a positive word, collapsed to a single line. */
    static String snippet(String text, List<Term> terms) {
        if (text == null || text.isBlank()) {
            return "";
        }
        String flat = text.replaceAll("\\s+", " ").trim();
        String lower = flat.toLowerCase(Locale.ROOT);
        int index = -1;
        String needle = "";
        for (Term term : terms) {
            if (term.negate()) {
                continue;
            }
            index = lower.indexOf(term.text());
            if (index >= 0) {
                needle = term.text();
                break;
            }
        }
        if (index < 0) {
            return flat.length() > SNIPPET_BEFORE + SNIPPET_AFTER
                    ? flat.substring(0, SNIPPET_BEFORE + SNIPPET_AFTER) + "…" : flat;
        }
        int start = Math.max(0, index - SNIPPET_BEFORE);
        int end = Math.min(flat.length(), index + needle.length() + SNIPPET_AFTER);
        String slice = flat.substring(start, end);
        return (start > 0 ? "…" : "") + slice + (end < flat.length() ? "…" : "");
    }
}
