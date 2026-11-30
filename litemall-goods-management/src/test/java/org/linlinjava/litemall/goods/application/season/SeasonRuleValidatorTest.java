package org.linlinjava.litemall.goods.application.season;

import java.math.BigDecimal;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.linlinjava.litemall.db.domain.LitemallSeasonRule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The scorer reads a rule fail-soft, so anything stored is "valid" to it and a bad edit shows up
 * only as a thinner season. These pin what the endpoint refuses, and that a refusal names the
 * field.
 */
public class SeasonRuleValidatorTest {

    private static LitemallSeasonRule patch() {
        LitemallSeasonRule rule = new LitemallSeasonRule();
        rule.setSeasonKey("autumn");
        return rule;
    }

    private static LitemallSeasonRule stored(String min, String max) {
        LitemallSeasonRule rule = patch();
        rule.setPriceMin(min == null ? null : new BigDecimal(min));
        rule.setPriceMax(max == null ? null : new BigDecimal(max));
        return rule;
    }

    private static void assertRefused(LitemallSeasonRule patch, LitemallSeasonRule stored, String fragment) {
        Optional<String> error = SeasonRuleValidator.firstError(patch, stored);
        assertTrue(error.isPresent(), "expected a refusal mentioning: " + fragment);
        assertTrue(error.get().contains(fragment), "got: " + error.get());
    }

    private static void assertAccepted(LitemallSeasonRule patch, LitemallSeasonRule stored) {
        assertEquals(Optional.empty(), SeasonRuleValidator.firstError(patch, stored));
    }

    @Test
    public void anEmptyPatchAndAnEnabledOnlyPatchAreAccepted() {
        assertAccepted(patch(), stored("5", "80"));
        LitemallSeasonRule p = patch();
        p.setEnabled(false);
        assertAccepted(p, null);
    }

    @Test
    public void aFullValidPatchIsAccepted() {
        LitemallSeasonRule p = patch();
        p.setName("Autumn");
        p.setWindowStartMd("09-01");
        p.setWindowEndMd("11-30");
        p.setTerms("[\"halloween\",\"wool\",\"-summer\",\"-anti-fall\"]");
        p.setCategoryIds("[1036143,1036495]");
        p.setPriceMin(new BigDecimal("5.00"));
        p.setPriceMax(new BigDecimal("80"));
        p.setWeights("{\"euMultiplier\":1.4,\"demandWeight\":1}");
        assertAccepted(p, stored(null, null));
    }

    @Test
    public void nameMustNotBeBlankOrTooLong() {
        LitemallSeasonRule p = patch();
        p.setName("   ");
        assertRefused(p, null, "name must not be blank");
        p.setName("x".repeat(64));
        assertRefused(p, null, "name is limited to 63");
    }

    @Test
    public void windowsMustBeRealMonthDays() {
        for (String bad : new String[]{"", "9-1", "13-01", "02-30", "00-10", "11-31", "sept"}) {
            LitemallSeasonRule p = patch();
            p.setWindowStartMd(bad);
            assertRefused(p, null, "windowStartMd");
        }
        LitemallSeasonRule p = patch();
        p.setWindowEndMd("02-29");
        assertAccepted(p, null);
        p.setWindowEndMd("04-31");
        assertRefused(p, null, "windowEndMd");
    }

    @Test
    public void termsMustBeAJsonArrayOfUsableStrings() {
        LitemallSeasonRule p = patch();
        for (String bad : new String[]{"", "wool, rug", "{\"a\":1}", "[1,2]", "[\"wool\",null]"}) {
            p.setTerms(bad);
            assertRefused(p, null, "terms must be a JSON array of strings");
        }
        p.setTerms("[\"wool\",\"  \"]");
        assertRefused(p, null, "blank term");
        p.setTerms("[\"wool\",\"-\"]");
        assertRefused(p, null, "blank term");
        p.setTerms("[\"" + "w".repeat(64) + "\"]");
        assertRefused(p, null, "limited to 63");
    }

    @Test
    public void termsNeedAMatchTermAndMayNotContradictThemselves() {
        LitemallSeasonRule p = patch();
        p.setTerms("[]");
        assertRefused(p, null, "at least one match term");
        p.setTerms("[\"-summer\"]");
        assertRefused(p, null, "at least one match term");
        p.setTerms("[\"Wool\",\"- wool\"]");
        assertRefused(p, null, "both matched and excluded: wool");
    }

    @Test
    public void categoryIdsMustBePositiveWholeNumbers() {
        LitemallSeasonRule p = patch();
        for (String bad : new String[]{"1,2", "[\"12\"]", "[0]", "[-3]", "[1.5]", "[99999999999]"}) {
            p.setCategoryIds(bad);
            assertRefused(p, null, "categoryIds must be a JSON array of positive whole numbers");
        }
        p.setCategoryIds("[]");
        assertAccepted(p, null);
    }

    @Test
    public void pricesMustBeNonNegativeAndOrdered() {
        LitemallSeasonRule p = patch();
        p.setPriceMin(new BigDecimal("-0.01"));
        assertRefused(p, null, "priceMin must be 0 or more");

        p = patch();
        p.setPriceMin(new BigDecimal("50"));
        p.setPriceMax(new BigDecimal("20"));
        assertRefused(p, null, "priceMax (20) is below priceMin (50)");
    }

    @Test
    public void aSingleBoundIsCheckedAgainstTheStoredOtherBound() {
        LitemallSeasonRule p = patch();
        p.setPriceMin(new BigDecimal("90"));
        assertRefused(p, stored("5", "80"), "priceMax (80) is below priceMin (90)");
        assertAccepted(p, stored("5", null));

        p = patch();
        p.setPriceMax(new BigDecimal("3"));
        assertRefused(p, stored("5", "80"), "below priceMin");
        // Stored bounds that are already inverted do not block an unrelated edit.
        p = patch();
        p.setName("Autumn");
        assertAccepted(p, stored("90", "80"));
    }

    @Test
    public void weightsMustBeAnObjectOfKnownKeysInRange() {
        LitemallSeasonRule p = patch();
        p.setWeights("[1.2]");
        assertRefused(p, null, "weights must be a JSON object");
        p.setWeights("not json");
        assertRefused(p, null, "weights must be a JSON object");
        p.setWeights("{\"euMultiplyer\":1.2}");
        assertRefused(p, null, "unknown key: euMultiplyer");
        p.setWeights("{\"euMultiplier\":0}");
        assertRefused(p, null, "weights.euMultiplier must be a number between 1.0 and 3.0");
        p.setWeights("{\"demandWeight\":3.01}");
        assertRefused(p, null, "weights.demandWeight");
        p.setWeights("{\"categoryBoost\":\"1.2\"}");
        assertRefused(p, null, "weights.categoryBoost");
        p.setWeights("{}");
        assertAccepted(p, null);
        p.setWeights("{\"euMultiplier\":1,\"freshnessBonusMax\":3.0}");
        assertAccepted(p, null);
    }
}
