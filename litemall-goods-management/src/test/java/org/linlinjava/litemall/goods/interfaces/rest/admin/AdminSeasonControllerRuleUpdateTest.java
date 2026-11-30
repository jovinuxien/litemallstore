package org.linlinjava.litemall.goods.interfaces.rest.admin;

import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.linlinjava.litemall.db.domain.LitemallSeasonRule;
import org.linlinjava.litemall.goods.application.season.SeasonAdminService;
import org.linlinjava.litemall.goods.application.season.SeasonScoringService;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** {@code PUT /insight/season-rules/{key}}: a refused patch names the field and writes nothing. */
public class AdminSeasonControllerRuleUpdateTest {

    private SeasonAdminService adminService;
    private AdminSeasonController controller;

    @BeforeEach
    void setUp() {
        adminService = Mockito.mock(SeasonAdminService.class);
        controller = new AdminSeasonController(adminService, Mockito.mock(SeasonScoringService.class));
        when(adminService.rule("autumn")).thenReturn(new LitemallSeasonRule());
        when(adminService.updateRule(any())).thenReturn(true);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object o) {
        return (Map<String, Object>) o;
    }

    @Test
    void aMalformedWeightIsRefusedWithTheFieldNamedAndNothingIsWritten() {
        AdminSeasonController.SeasonRuleRequest request = new AdminSeasonController.SeasonRuleRequest();
        request.weights = "{\"euMultiplier\":0}";

        Map<String, Object> env = asMap(controller.updateRule("autumn", request));

        assertEquals(402, env.get("errno"));
        assertEquals("weights.euMultiplier must be a number between 1.0 and 3.0", env.get("errmsg"));
        verify(adminService, never()).updateRule(any());
    }

    @Test
    void aValidPatchIsStoredUnchanged() {
        AdminSeasonController.SeasonRuleRequest request = new AdminSeasonController.SeasonRuleRequest();
        request.terms = "[\"wool\",\"-summer\"]";
        request.enabled = true;

        Map<String, Object> env = asMap(controller.updateRule("autumn", request));

        assertEquals(0, env.get("errno"));
        ArgumentCaptor<LitemallSeasonRule> stored = ArgumentCaptor.forClass(LitemallSeasonRule.class);
        verify(adminService).updateRule(stored.capture());
        assertEquals("autumn", stored.getValue().getSeasonKey());
        assertEquals("[\"wool\",\"-summer\"]", stored.getValue().getTerms());
    }

    @Test
    void anUnknownSeasonKeyKeepsItsOldAnswerAndWritesNothing() {
        AdminSeasonController.SeasonRuleRequest request = new AdminSeasonController.SeasonRuleRequest();
        request.name = "Monsoon";

        Map<String, Object> env = asMap(controller.updateRule("monsoon", request));

        assertEquals(402, env.get("errno"));
        assertEquals("Parameter value is wrong", env.get("errmsg"));
        verify(adminService, never()).updateRule(any());
    }
}
