package org.linlinjava.litemall.goods.application.inventoryflow;

import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.linlinjava.litemall.db.dao.InsightMapper;
import org.linlinjava.litemall.db.dao.LitemallRetireCandidateMapper;
import org.linlinjava.litemall.goods.application.quota.CatalogQuotaService;
import org.linlinjava.litemall.goods.application.quota.QuotaSegments;
import org.linlinjava.litemall.goods.domain.quota.QuotaPlan;
import org.linlinjava.litemall.goods.infrastructure.configuration.InventoryFlowProperties;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The governor under the quota model: proposals come from where the plan says, the single-target
 * top-up is not used, and stale proposals are cleared. With the model off nothing changes.
 */
public class RetirementGovernorQuotaTest {

    private InsightMapper insightMapper;
    private LitemallRetireCandidateMapper retireMapper;
    private RetireCandidateScorer scorer;
    private QuotaSegments segments;
    private CatalogQuotaService quotaService;
    private RetirementGovernor governor;

    @BeforeEach
    public void setUp() {
        insightMapper = mock(InsightMapper.class);
        retireMapper = mock(LitemallRetireCandidateMapper.class);
        scorer = mock(RetireCandidateScorer.class);
        segments = mock(QuotaSegments.class);
        quotaService = mock(CatalogQuotaService.class);
        InventoryFlowProperties properties = new InventoryFlowProperties();
        properties.setCatalogTarget(1000);
        governor = new RetirementGovernor(insightMapper, retireMapper, scorer, properties);
        governor.setQuota(segments, quotaService);
        when(retireMapper.selectByDay(any(), any())).thenReturn(List.of());
        when(scorer.proposeWeak(anyInt(), anyList())).thenReturn(true);
    }

    private static QuotaPlan plan(long a, long b, long unassigned) {
        return QuotaPlan.of(1000, List.of(
                new QuotaPlan.Segment("a", new BigDecimal("50"), a),
                new QuotaPlan.Segment("b", new BigDecimal("50"), b)), unassigned, 0.10);
    }

    @Test
    public void overTheCapItProposesUnassignedGoodsThenTheSegmentAboveTarget() {
        when(segments.active()).thenReturn(true);
        when(quotaService.plan()).thenReturn(plan(750, 450, 100));   // 300 over; a is 250 above target
        when(quotaService.unassignedOnSale(100)).thenReturn(List.of(901, 902));
        when(quotaService.worstOnSale("a", 200)).thenReturn(List.of(11, 12, 13));

        governor.governAfterCatalogRun();

        verify(scorer, times(5)).proposeWeak(anyInt(), anyList());
        verify(quotaService, never()).worstOnSale(eq("b"), anyLong());
        verify(insightMapper, never()).selectWeakestOnSale(anyInt());
        verify(quotaService).expireStaleProposals();
    }

    @Test
    public void atOrUnderTheCapItProposesNothingEvenIfASegmentIsAboveItsTarget() {
        when(segments.active()).thenReturn(true);
        when(quotaService.plan()).thenReturn(plan(700, 100, 0));
        governor.governAfterCatalogRun();
        verify(scorer, never()).proposeWeak(anyInt(), anyList());
        verify(quotaService, never()).worstOnSale(anyString(), anyLong());
    }

    @Test
    public void withTheModelOffTheSingleTargetGovernorRunsAsBefore() {
        when(segments.active()).thenReturn(false);
        when(insightMapper.countOnSaleCj()).thenReturn(900L);
        governor.governAfterCatalogRun();
        verify(insightMapper).countOnSaleCj();
        verify(quotaService, never()).plan();
        verify(quotaService, never()).expireStaleProposals();
    }
}
