package org.linlinjava.litemall.order.infrastructure.services.acl.facades;

import org.junit.jupiter.api.Test;
import org.linlinjava.litemall.order.infrastructure.services.cj.CjTokenService;
import org.linlinjava.litemall.order.infrastructure.services.feignclients.cj.CjStockFeignClient;
import org.linlinjava.litemall.order.infrastructure.services.feignclients.cj.dto.stock.CjStockQueryResponse;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link CjStockFacadeImpl}: the per-country view the origin selector reads, and the
 * single figure the submit stock check has always read, come from one cached CJ answer.
 */
class CjStockFacadeImplTest {

    private final CjTokenService tokenStub = new CjTokenService(null, "e@x", "k", true) {
        @Override
        public String getValidToken() {
            return "tok";
        }
    };

    private static CjStockQueryResponse.WarehouseStock row(String country, Integer total) {
        CjStockQueryResponse.WarehouseStock w = new CjStockQueryResponse.WarehouseStock();
        w.setCountryCode(country);
        w.setTotalInventoryNum(total);
        return w;
    }

    private CjStockFacadeImpl facade(int[] calls, CjStockQueryResponse response) {
        CjStockFeignClient client = (token, vid) -> {
            calls[0]++;
            if (response == null) {
                throw new IllegalStateException("down");
            }
            return response;
        };
        return new CjStockFacadeImpl(client, tokenStub, "CN");
    }

    private static CjStockQueryResponse ok(CjStockQueryResponse.WarehouseStock... rows) {
        CjStockQueryResponse response = new CjStockQueryResponse();
        response.setResult(true);
        response.setData(new ArrayList<>(List.of(rows)));
        return response;
    }

    @Test
    void perCountryView_keepsTheBestWarehousePerCountry_upperCased_inCjOrder() {
        int[] calls = {0};
        CjStockFacadeImpl facade = facade(calls, ok(row("us", 12), row("DE", 3), row("US", 40)));

        Map<String, Integer> stock = facade.warehouseStock("v1").orElseThrow();

        assertEquals(List.of("US", "DE"), List.copyOf(stock.keySet()));
        assertEquals(40, stock.get("US"));
        assertEquals(3, stock.get("DE"));
    }

    @Test
    void availableStock_prefersTheDefaultOrigin_elseTheBestAnywhere_fromTheSameCachedAnswer() {
        int[] calls = {0};
        CjStockFacadeImpl withCn = facade(calls, ok(row("US", 40), row("CN", 7)));
        assertEquals(Optional.of(7), withCn.availableStock("v1"));
        withCn.warehouseStock("v1");
        assertEquals(1, calls[0], "one CJ call serves both views");

        assertEquals(Optional.of(40), facade(new int[]{0}, ok(row("US", 40), row("DE", 3))).availableStock("v2"));
    }

    @Test
    void noRows_orAFailedCall_isUnknown_neverZero() {
        assertTrue(facade(new int[]{0}, ok()).warehouseStock("v1").isEmpty());
        assertTrue(facade(new int[]{0}, null).warehouseStock("v1").isEmpty());
        assertTrue(facade(new int[]{0}, null).availableStock("v1").isEmpty());
    }
}
