package org.linlinjava.litemall.goods.application.search;

import java.util.Set;

/**
 * Lexical bar every AUTOMATIC hot-keyword candidate (demand- or catalogue-derived) must clear
 * before it may be served as a storefront "Trending" chip. Admin-curated rows are never judged
 * here — an administrator may curate any text they like.
 *
 * <p>Why it exists: on 2026-10-05 the demand pass promoted a raw CJ supplier legal name
 * ("shenzhen kagu technology co., ltd.") to a hot keyword because three searches in a week met
 * the threshold. A hot keyword is a short shopping phrase; a string with punctuation or a
 * company suffix is not one, whatever its search count.
 */
public final class KeywordQualityFilter {

    static final int MAX_LENGTH = 40;
    static final int MAX_WORDS = 5;

    /** Company-form tokens. Only the suffixes are banned, not words like "technology". */
    private static final Set<String> CORPORATE_SUFFIXES = Set.of(
            "co", "ltd", "llc", "inc", "gmbh", "corp", "limited", "pte", "plc", "srl", "bv");

    private KeywordQualityFilter() {
    }

    /** True when the (already normalized: trimmed, lower-cased) text reads as a shopping phrase. */
    public static boolean acceptable(String normalized) {
        if (normalized == null || normalized.isBlank() || normalized.length() > MAX_LENGTH) {
            return false;
        }
        boolean hasLetter = false;
        for (int i = 0; i < normalized.length(); i++) {
            char c = normalized.charAt(i);
            if (Character.isLetter(c)) {
                hasLetter = true;
            } else if (!Character.isDigit(c) && c != ' ' && c != '-') {
                return false;
            }
        }
        if (!hasLetter) {
            return false;
        }
        String[] words = normalized.trim().split("[ -]+");
        if (words.length > MAX_WORDS) {
            return false;
        }
        for (String word : words) {
            if (CORPORATE_SUFFIXES.contains(word)) {
                return false;
            }
        }
        return true;
    }
}
