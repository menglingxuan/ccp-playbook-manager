package ac.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** Global catalogue search and the three resolved locales through the real HTTP API. */
class CatalogSearchTest extends AbstractIntegrationTest {

    @Test
    void searchesBaseProductsProductsAndFields() {
        var byBaseName = api.get("/api/catalog/search?q=Interest");
        assertThat(byBaseName.ok()).as(byBaseName.body()).isTrue();
        JsonNode baseHits = byBaseName.json().get("hits");
        assertThat(baseHits).isNotEmpty();
        assertThat(hasKind(baseHits, "BASE_PRODUCT")).isTrue();

        var byHeader = api.get("/api/catalog/search?q=notional");
        assertThat(byHeader.ok()).as(byHeader.body()).isTrue();
        JsonNode fieldHits = byHeader.json().get("hits");
        assertThat(hasKind(fieldHits, "BASE_FIELD")).isTrue();
        JsonNode firstField = firstOfKind(fieldHits, "BASE_FIELD");
        assertThat(firstField.get("header").asString()).isEqualTo("Notional");
        assertThat(firstField.get("fieldId").asString()).isNotBlank();
        assertThat(firstField.get("groupName").asString()).isEqualTo("MW");
        assertThat(firstField.get("matchedIn").asString()).isEqualTo("HEADER");

        var byProductName = api.get("/api/catalog/search?q=IRS%20Simple");
        assertThat(byProductName.ok()).as(byProductName.body()).isTrue();
        JsonNode productHits = byProductName.json().get("hits");
        assertThat(hasKind(productHits, "PRODUCT")).isTrue();
        JsonNode product = firstOfKind(productHits, "PRODUCT");
        assertThat(product.get("productName").asString()).isEqualTo("IRS Simple");
        assertThat(product.get("productId").asString()).isNotBlank();

        assertThat(hasKind(fieldHits, "PRODUCT_FIELD")).isTrue();

        var byTag = api.get("/api/catalog/search?q=%E6%B8%85%E7%AE%97");
        assertThat(byTag.ok()).as(byTag.body()).isTrue();
        assertThat(hasKind(byTag.json().get("hits"), "BASE_FIELD")).isTrue();

        var blank = api.get("/api/catalog/search?q=");
        assertThat(blank.ok()).isTrue();
        assertThat(blank.json().get("total").asInt()).isZero();
    }

    @Test
    void searchCanBeLimitedToOneGroup() {
        var mw = api.get("/api/catalog/search?group=" + groupId("MW") + "&q=notional");
        assertThat(mw.ok()).as(mw.body()).isTrue();
        JsonNode mwHits = mw.json().get("hits");
        assertThat(mwHits).isNotEmpty();
        for (JsonNode hit : mwHits) {
            assertThat(hit.get("groupName").asString()).isEqualTo("MW");
        }
        assertThat(mw.json().get("group").asString()).isEqualTo(groupId("MW"));

        var cfets = api.get("/api/catalog/search?group=" + groupId("CFETS") + "&q=notional");
        assertThat(cfets.ok()).as(cfets.body()).isTrue();
        assertThat(cfets.json().get("total").asInt()).isZero();
    }

    @Test
    void aQualifierNarrowsAWordToASingleAttribute() {
        // field: reaches the column header, so the remark of a field cannot answer it
        var byField = api.get("/api/catalog/search?q=" + encode("field:Notional"));
        assertThat(byField.ok()).as(byField.body()).isTrue();
        assertThat(hasKind(byField.json().get("hits"), "BASE_FIELD")).isTrue();
        for (JsonNode hit : byField.json().get("hits")) {
            assertThat(hit.get("matchedIn").asString()).isIn("HEADER", "ALIAS");
        }

        // tags: reaches the tags and their labels
        var byTag = api.get("/api/catalog/search?q=" + encode("tags:" + "清算"));
        assertThat(byTag.ok()).as(byTag.body()).isTrue();
        assertThat(byTag.json().get("total").asInt()).isPositive();
        for (JsonNode hit : byTag.json().get("hits")) {
            assertThat(hit.get("matchedIn").asString()).isEqualTo("TAG");
            assertThat(hit.get("kind").asString()).isIn("BASE_FIELD", "PRODUCT_FIELD");
        }

        // product: names a derived product, so a base product is never a hit
        var byProduct = api.get("/api/catalog/search?q=" + encode("product:IRS Simple"));
        assertThat(byProduct.ok()).as(byProduct.body()).isTrue();
        JsonNode productHits = byProduct.json().get("hits");
        assertThat(hasKind(productHits, "PRODUCT")).isTrue();
        for (JsonNode hit : productHits) {
            assertThat(hit.get("matchedIn").asString()).isEqualTo("PRODUCT");
        }

        // the qualifier belongs to the word only: the next word is a plain one again
        var mixed = api.get("/api/catalog/search?q=" + encode("field:Notional 清算"));
        assertThat(mixed.ok()).as(mixed.body()).isTrue();
        assertThat(mixed.json().get("total").asInt()).as("both words have to match").isZero();
    }

    @Test
    void aWordMayBeNegatedAndQuoted() {
        // a word and its own negation can never hold at the same time
        var contradiction = api.get("/api/catalog/search?q=" + encode("tags:清算 !tags:清算"));
        assertThat(contradiction.ok()).as(contradiction.body()).isTrue();
        assertThat(contradiction.json().get("total").asInt()).isZero();

        var tagged = api.get("/api/catalog/search?q=" + encode("tags:清算"));
        var negated = api.get("/api/catalog/search?q=" + encode("!清算"));
        assertThat(tagged.json().get("total").asInt()).isPositive();
        for (JsonNode hit : negated.json().get("hits")) {
            assertThat(hit.get("tags").toString()).as("a negated tag").doesNotContain("CLEARING");
        }

        var quoted = api.get("/api/catalog/search?q=" + encode("\"IRS Simple\""));
        assertThat(quoted.ok()).as(quoted.body()).isTrue();
        assertThat(hasKind(quoted.json().get("hits"), "PRODUCT")).isTrue();

        var notPrefixed = api.get("/api/catalog/search?q=" + encode("not:清算"));
        assertThat(notPrefixed.ok()).as(notPrefixed.body()).isTrue();
        assertThat(notPrefixed.json().get("total").asInt())
                .as("not: and ! answer the same").isEqualTo(negated.json().get("total").asInt());
    }

    private static String encode(String query) {
        return java.net.URLEncoder.encode(query, java.nio.charset.StandardCharsets.UTF_8);
    }

    private static boolean hasKind(JsonNode hits, String kind) {
        return firstOfKind(hits, kind) != null;
    }

    private static JsonNode firstOfKind(JsonNode hits, String kind) {
        for (JsonNode hit : hits) {
            if (kind.equals(hit.get("kind").asString())) {
                return hit;
            }
        }
        return null;
    }

    @Test
    void servesThreeLocales() {
        var simplified = api.get("/api/i18n");
        assertThat(simplified.ok()).as(simplified.body()).isTrue();
        JsonNode zh = simplified.json();
        assertThat(zh.get("locale").asString()).startsWith("zh");
        assertThat(zh.get("messages").get("app.title").asString()).isEqualTo("表格化文本数据管理工具");
        assertThat(zh.get("messages").get("products.column.header").asString()).isEqualTo("列名");

        var hongKong = api.get("/api/i18n?lang=zh-HK");
        assertThat(hongKong.ok()).as(hongKong.body()).isTrue();
        assertThat(hongKong.json().get("locale").asString()).isEqualTo("zh-HK");
        assertThat(hongKong.json().get("messages").get("products.column.header").asString()).isEqualTo("欄名");
        assertThat(hongKong.json().get("messages").get("nav.products").asString()).isEqualTo("產品定義");

        var english = api.get("/api/i18n?lang=en");
        assertThat(english.ok()).as(english.body()).isTrue();
        assertThat(english.json().get("locale").asString()).isEqualTo("en");
        assertThat(english.json().get("messages").get("products.column.header").asString()).isEqualTo("Column");

        var page = api.get("/products?lang=en");
        assertThat(page.status()).isEqualTo(200);
        assertThat(page.body()).contains("Product field definition");
        assertThat(page.body()).contains("Metadata");
    }

    /** The top bar lists the theme before the language, and the light theme is just "浅色". */
    @Test
    void theTopBarListsTheThemeBeforeTheLanguage() {
        var page = api.get("/archives");
        assertThat(page.status()).isEqualTo(200);
        String body = page.body();
        assertThat(body.indexOf("id=\"themeSelect\"")).as("theme select comes first")
                .isPositive().isLessThan(body.indexOf("id=\"langSelect\""));
        assertThat(body).contains(">浅色<");
        // the configured default theme reaches the page before the scripts run
        assertThat(body).contains("name=\"app-theme\"");
    }
}
