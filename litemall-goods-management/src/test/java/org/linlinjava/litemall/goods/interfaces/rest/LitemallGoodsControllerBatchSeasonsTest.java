package org.linlinjava.litemall.goods.interfaces.rest;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.linlinjava.litemall.goods.domain.model.aggregates.LitemallGoodsAggregate;
import org.linlinjava.litemall.goods.domain.model.valueobjects.goods.LitemallGoodsId;
import org.linlinjava.litemall.goods.domain.service.elastic.SeasonSignalResolver;
import org.linlinjava.litemall.goods.infrastructure.services.api.LitemallGoodsServiceApi;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.when;

/**
 * {@code POST /srv/goods/batch} rows carry {@code seasons} for season members and nothing new for
 * everyone else. The season page and the home season rail resolve through this endpoint; without
 * the field their cards showed no season chip.
 */
public class LitemallGoodsControllerBatchSeasonsTest {

    private LitemallGoodsServiceApi goodsServiceApi;
    private SeasonSignalResolver seasonResolver;
    private LitemallGoodsController controller;

    @BeforeEach
    void setUp() {
        goodsServiceApi = Mockito.mock(LitemallGoodsServiceApi.class);
        seasonResolver = Mockito.mock(SeasonSignalResolver.class);
        controller = new LitemallGoodsController();
        ReflectionTestUtils.setField(controller, "goodsServiceApi", goodsServiceApi);
        ReflectionTestUtils.setField(controller, "seasonSignalResolver", seasonResolver);
    }

    private static LitemallGoodsAggregate goods(int id) {
        LitemallGoodsAggregate goods = new LitemallGoodsAggregate();
        goods.setGoodsId(new LitemallGoodsId(id));
        goods.setGoodsName("goods " + id);
        return goods;
    }

    private static Set<Integer> ids(Integer... ids) {
        return new LinkedHashSet<>(List.of(ids));
    }

    @SuppressWarnings("unchecked")
    private Map<Integer, LitemallGoodsAggregate> batch(Set<Integer> ids) {
        return (Map<Integer, LitemallGoodsAggregate>) controller.batchGoods(ids);
    }

    @Test
    void membersCarryTheirSeasonsAndOthersSerializeWithoutTheKey() throws Exception {
        when(goodsServiceApi.getAllGoodByIds(anyList())).thenReturn(List.of(goods(5), goods(6)));
        when(seasonResolver.seasonsFor(5)).thenReturn(List.of("autumn", "winter"));
        when(seasonResolver.seasonsFor(6)).thenReturn(List.of());

        Map<Integer, LitemallGoodsAggregate> map = batch(ids(5, 6));

        assertEquals(Set.of(5, 6), map.keySet());
        JsonNode json = new ObjectMapper().findAndRegisterModules().valueToTree(map);
        assertEquals("[\"autumn\",\"winter\"]", json.get("5").get("seasons").toString());
        assertFalse(json.get("6").has("seasons"), "a product in no season gains no key");
        assertTrue(json.get("6").has("goodsName"));
    }

    @Test
    void aFailedMembershipLookupLeavesTheBatchIntact() {
        when(goodsServiceApi.getAllGoodByIds(anyList())).thenReturn(List.of(goods(5), goods(6)));
        when(seasonResolver.seasonsFor(5)).thenThrow(new IllegalStateException("db down"));

        Map<Integer, LitemallGoodsAggregate> map = batch(ids(5, 6));

        assertEquals(2, map.size());
        assertEquals(null, map.get(5).getSeasons());
    }

    @Test
    void theIdCapStillRefusesBeforeAnyLookup() {
        Set<Integer> tooMany = new LinkedHashSet<>();
        for (int i = 1; i <= LitemallGoodsController.BATCH_MAX_IDS + 1; i++) {
            tooMany.add(i);
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> env = (Map<String, Object>) controller.batchGoods(tooMany);
        assertEquals(402, env.get("errno"));
        Mockito.verify(seasonResolver, Mockito.never()).seasonsFor(Mockito.any());
    }
}
