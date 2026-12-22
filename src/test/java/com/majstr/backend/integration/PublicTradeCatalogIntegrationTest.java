package com.majstr.backend.integration;

import com.majstr.backend.dto.PublicTradeCatalog;
import com.majstr.backend.entity.Trade;
import com.majstr.backend.service.PublicTradeCatalogService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The library behind the public trade pages (iteration-seo-pages): every paged trade has enough WORK positions
 * for its table and at least one default bundle, no price ever leaves, and the door is open without an account.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PublicTradeCatalogIntegrationTest extends IntegrationTestBase {

    private static final List<Trade> PAGED = List.of(Trade.TILING, Trade.ELECTRICAL, Trade.PLUMBING, Trade.PAINTER,
            Trade.DRYWALL, Trade.FLOORING, Trade.DEMOLITION, Trade.BUILDER, Trade.DOORS_WINDOWS, Trade.CLIMATE,
            Trade.METAL);

    @Autowired PublicTradeCatalogService service;
    @Autowired Environment env;

    @Test
    void everyPagedTradeHasATableWorthOfWork_andABundleWhereTheLibraryShipsOne() {
        for (Trade trade : PAGED) {
            PublicTradeCatalog catalog = service.forTrade(trade);
            assertThat(catalog.positions()).as("%s positions", trade).hasSizeGreaterThanOrEqualTo(15);
            // V224: doors/windows and climate ship no default bundles (owner) — their pages show none.
            if (trade != Trade.DOORS_WINDOWS && trade != Trade.CLIMATE) {
                assertThat(catalog.bundles()).as("%s bundles", trade).isNotEmpty();
            }
            assertThat(catalog.bundles()).allSatisfy(b -> assertThat(b.steps()).isNotEmpty());
        }
    }

    @Test
    void anonymousAndWithoutAPrice_andOnlyForThePagedTrades() throws Exception {
        HttpResponse<String> tiling = get("/api/public/trade-catalog/TILING");
        assertThat(tiling.statusCode()).isEqualTo(200);
        assertThat(tiling.body()).doesNotContain("price").doesNotContain("Price").contains("\"positions\"");

        assertThat(get("/api/public/trade-catalog/GENERAL").statusCode()).isEqualTo(404);
        assertThat(get("/api/public/trade-catalog/NOT_A_TRADE").statusCode()).isEqualTo(400);
    }

    private HttpResponse<String> get(String path) throws Exception {
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://localhost:"
                        + env.getProperty("local.server.port") + path))
                .header("X-Forwarded-For", "198.51.100." + ThreadLocalRandom.current().nextInt(1, 250))
                .GET().build(), HttpResponse.BodyHandlers.ofString());
    }
}
