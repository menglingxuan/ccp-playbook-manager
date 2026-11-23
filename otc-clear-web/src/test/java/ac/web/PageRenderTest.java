package ac.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Server rendered pages must return 200 and contain their shell markers. */
class PageRenderTest extends AbstractIntegrationTest {

    @Test
    void pagesRender() {
        String[] paths = {"/", "/import", "/batches", "/products", "/meta", "/about", "/outputs",
                "/resources", "/audit"};
        for (String path : paths) {
            var response = api.get(path);
            assertThat(response.status()).as(path + " -> " + response.body()).isEqualTo(200);
            assertThat(response.body()).contains("Tabular 结构化文本数据管理工具");
        }
    }

    @Test
    void auditLinkIsRenderedOnEveryPage() {
        for (String path : new String[] {"/", "/meta", "/resources", "/about", "/audit"}) {
            assertThat(api.get(path).body()).as(path).contains("href=\"/audit\"");
        }
    }

    @Test
    void tenantBadgeIsHiddenByDefault() {
        // the tenant stays private unless the deployment asks for it
        assertThat(api.get("/api/context").json().get("showTenant").asBoolean()).isFalse();
        for (String path : new String[] {"/", "/meta", "/resources", "/about"}) {
            assertThat(api.get(path).body()).as(path).doesNotContain("ctxBadge");
        }
    }

    @Test
    void unknownPageReturns404() {
        assertThat(api.get("/nope").status()).isEqualTo(404);
    }

    @Test
    void contextEndpointExposesProducts() {
        var response = api.get("/api/context");
        assertThat(response.ok()).isTrue();
        String body = response.body();
        assertThat(body).contains("IRS").contains("OIS").contains("CCSIRS");
        assertThat(body).contains("schemaHash");
    }

    @Test
    void productApiMarksDuplicateHeaders() {
        var response = api.get("/api/products/" + productId("MW", "IRS", "IRS Standard"));
        assertThat(response.ok()).isTrue();
        String body = response.body();
        assertThat(body).contains("\"header\":\"Rate\"");
        assertThat(body).contains("\"duplicate\":true");
    }
}
