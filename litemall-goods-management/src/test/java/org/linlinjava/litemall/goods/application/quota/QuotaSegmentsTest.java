package org.linlinjava.litemall.goods.application.quota;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.linlinjava.litemall.db.dao.CatalogQuotaMapper;
import org.linlinjava.litemall.goods.infrastructure.configuration.InventoryFlowProperties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Segment membership: nodes of any level, excluded nodes, title terms, margin, the master switch. */
public class QuotaSegmentsTest {

    private CatalogQuotaMapper mapper;
    private InventoryFlowProperties properties;
    private QuotaSegments segments;

    @BeforeEach
    public void setUp() {
        mapper = mock(CatalogQuotaMapper.class);
        when(mapper.selectAll()).thenReturn(QuotaFixtures.menAndBoys());
        properties = QuotaFixtures.properties(true, 1000);
        segments = QuotaFixtures.segments(mapper, properties);
    }

    @Test
    public void aSegmentSpansSeveralTreesAndCutsExcludedNodesBackOut() {
        QuotaSegments.Segment men = segments.byKey("men");
        assertEquals(Set.of(1, 11, 12, 31, 311), men.categories(),
                "the whole Men's Clothing tree plus men's bags, without the girls' bags leaf");
        assertEquals("men", segments.ofCategory(311).key());
        assertNull(segments.ofCategory(312));
    }

    @Test
    public void aSegmentCanBeASubGroupOfATopLevelCategory() {
        assertEquals("boys", segments.ofCategory(211).key());
        assertEquals("boys", segments.ofCategory(21).key());
        assertNull(segments.ofCategory(221), "girls' clothing sits beside boys' in the same tree");
        assertNull(segments.ofCategory(2), "the top-level category itself is not in the segment");
        assertNull(segments.ofCategory(91));
        assertNull(segments.ofCategory(null));
    }

    @Test
    public void titleTermsKeepGirlsItemsOutUnlessTheTitleAlsoNamesBoys() {
        QuotaSegments.Segment boys = segments.byKey("boys");
        assertTrue(boys.titleAllowed("Boys Cotton T-Shirt"));
        assertFalse(boys.titleAllowed("Girls Summer Dress"));
        assertTrue(boys.titleAllowed("Kids Hoodie for Boys and Girls"));
        assertTrue(boys.titleAllowed(null));
        assertTrue(segments.byKey("men").titleAllowed("Girls Night Out Shirt"), "men's has no title rule");
    }

    @Test
    public void marginComesFromTheSegmentOnlyWhileTheModelIsOn() {
        assertEquals(new BigDecimal("2.5"), segments.marginForCategory(11));
        assertNull(segments.marginForCategory(211), "boys' row sets no margin: the category override applies");
        assertNull(segments.marginForCategory(91));
        assertTrue(segments.setsMargins());
        properties.setQuotaEnabled(false);
        assertNull(segments.marginForCategory(11));
        assertFalse(segments.setsMargins());
        assertFalse(segments.active());
    }

    @Test
    public void aDisabledSegmentOwnsNothing() {
        when(mapper.selectAll()).thenReturn(List.of(
                QuotaFixtures.row("men", "50", "2.5", "[1]", "[]", "[]", "[]", false)));
        segments.invalidate();
        assertNull(segments.ofCategory(11));
        assertFalse(segments.active(), "switched on, but no enabled segment to act on");
        assertEquals(1, segments.all().size());
    }

    @Test
    public void aFailedReadKeepsThePreviousSnapshot() {
        assertEquals(2, segments.all().size());
        when(mapper.selectAll()).thenThrow(new IllegalStateException("db down"));
        segments.invalidate();
        assertEquals(2, segments.all().size());
        assertEquals("men", segments.ofCategory(11).key());
    }

    @Test
    public void malformedListsAreTreatedAsEmpty() {
        assertEquals(List.of(), QuotaSegments.ints("not json"));
        assertEquals(List.of(), QuotaSegments.ints(null));
        assertEquals(List.of(1, 2), QuotaSegments.ints("[1,null,2]"));
        assertEquals(List.of("girl"), QuotaSegments.strings("[\"girl\",\" \"]"));
        assertEquals(List.of(), QuotaSegments.strings("{}"));
    }
}
