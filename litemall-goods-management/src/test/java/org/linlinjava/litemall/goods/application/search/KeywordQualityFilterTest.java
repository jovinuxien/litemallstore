package org.linlinjava.litemall.goods.application.search;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class KeywordQualityFilterTest {

    @Test
    public void theSupplierLegalNameThatReachedTheStorefrontIsRefused() {
        assertFalse(KeywordQualityFilter.acceptable("shenzhen kagu technology co., ltd."));
        // Even with the punctuation stripped the company suffixes give it away.
        assertFalse(KeywordQualityFilter.acceptable("shenzhen kagu technology co ltd"));
        assertFalse(KeywordQualityFilter.acceptable("evergreen shop llc"));
    }

    @Test
    public void ordinaryShoppingPhrasesPass() {
        assertTrue(KeywordQualityFilter.acceptable("garden hose"));
        assertTrue(KeywordQualityFilter.acceptable("led string lights"));
        assertTrue(KeywordQualityFilter.acceptable("anti-slip mat"));
        assertTrue(KeywordQualityFilter.acceptable("usb c cable 2m"));
        // "technology" is a word, not a company suffix.
        assertTrue(KeywordQualityFilter.acceptable("cooling technology fan"));
    }

    @Test
    public void lengthAndWordCapsHold() {
        assertFalse(KeywordQualityFilter.acceptable("a".repeat(41)));
        assertFalse(KeywordQualityFilter.acceptable("one two three four five six"));
        assertTrue(KeywordQualityFilter.acceptable("one two three four five"));
    }

    @Test
    public void punctuationAndEmptyTextAreRefused() {
        assertFalse(KeywordQualityFilter.acceptable(null));
        assertFalse(KeywordQualityFilter.acceptable("   "));
        assertFalse(KeywordQualityFilter.acceptable("home & garden"));
        assertFalse(KeywordQualityFilter.acceptable("lamp (new)"));
        assertFalse(KeywordQualityFilter.acceptable("12345"));
    }
}
