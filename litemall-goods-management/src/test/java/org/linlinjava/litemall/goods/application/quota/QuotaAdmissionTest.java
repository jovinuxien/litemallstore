package org.linlinjava.litemall.goods.application.quota;

import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.linlinjava.litemall.db.dao.CatalogQuotaMapper;
import org.linlinjava.litemall.goods.application.quota.QuotaAdmission.Decision;
import org.linlinjava.litemall.goods.infrastructure.configuration.InventoryFlowProperties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The standing rule for NEW goods: on sale only where the segment has room. Cap 1,000. */
public class QuotaAdmissionTest {

    private CatalogQuotaMapper mapper;
    private InventoryFlowProperties properties;
    private QuotaAdmission admission;

    @BeforeEach
    public void setUp() {
        mapper = mock(CatalogQuotaMapper.class);
        when(mapper.selectAll()).thenReturn(QuotaFixtures.menAndBoys());
        properties = QuotaFixtures.properties(true, 1000);
        admission = new QuotaAdmission(QuotaFixtures.segments(mapper, properties), mapper, properties);
    }

    @Test
    public void offMeansTheCallerKeepsItsOldRule() {
        properties.setQuotaEnabled(false);
        assertEquals(Decision.NOT_ACTIVE, admission.admitNew(11, "Shirt"));
    }

    @Test
    public void aGoodOutsideEverySegmentStaysOffSale() {
        when(mapper.countCjByCategory()).thenReturn(List.of());
        assertEquals(Decision.NO_SEGMENT, admission.admitNew(91, "Stuff"));
        assertEquals(Decision.NO_SEGMENT, admission.admitNew(221, "Girl Dress"));
        assertEquals(Decision.NO_SEGMENT, admission.admitNew(null, "x"));
    }

    @Test
    public void aGirlsTitleInABoysCategoryStaysOffSale() {
        when(mapper.countCjByCategory()).thenReturn(List.of());
        assertEquals(Decision.TITLE_EXCLUDED, admission.admitNew(211, "Girls Party Dress"));
        assertEquals(Decision.ADMIT, admission.admitNew(211, "Boys T-Shirt"));
    }

    @Test
    public void aSegmentAdmitsUpToTheTopOfItsBandCountingWhatItAdmitted() {
        // men: 50% of 1,000 = 500, top of band 550. 548 already on sale.
        when(mapper.countCjByCategory()).thenReturn(List.of(QuotaFixtures.count(11, 800, 548)));
        assertEquals(Decision.ADMIT, admission.admitNew(11, "a"));
        assertEquals(Decision.ADMIT, admission.admitNew(12, "b"));
        assertEquals(Decision.SEGMENT_FULL, admission.admitNew(11, "c"));
        assertEquals(Decision.ADMIT, admission.admitNew(211, "Boys d"), "another segment still has room");
        verify(mapper, times(1)).countCjByCategory();
    }

    @Test
    public void theCapStopsEverySegment() {
        when(mapper.countCjByCategory()).thenReturn(List.of(
                QuotaFixtures.count(11, 500, 400), QuotaFixtures.count(91, 900, 600)));
        assertEquals(Decision.CAP_REACHED, admission.admitNew(11, "a"),
                "men's is under its target, but the store holds 1,000 already");
    }

    @Test
    public void invalidateReadsTheCountsAgain() {
        when(mapper.countCjByCategory()).thenReturn(List.of(QuotaFixtures.count(11, 800, 550)));
        assertEquals(Decision.SEGMENT_FULL, admission.admitNew(11, "a"));
        when(mapper.countCjByCategory()).thenReturn(List.of(QuotaFixtures.count(11, 800, 100)));
        assertEquals(Decision.SEGMENT_FULL, admission.admitNew(11, "a"), "snapshot still in use");
        admission.invalidate();
        assertEquals(Decision.ADMIT, admission.admitNew(11, "a"));
    }

    @Test
    public void unreadableCountsKeepThePreviousSnapshot() {
        when(mapper.countCjByCategory()).thenReturn(List.of(QuotaFixtures.count(11, 800, 100)));
        assertEquals(Decision.ADMIT, admission.admitNew(11, "a"));
        admission.invalidate();
        when(mapper.countCjByCategory()).thenThrow(new IllegalStateException("db down"));
        assertEquals(Decision.ADMIT, admission.admitNew(11, "b"));
    }
}
