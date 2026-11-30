package org.linlinjava.litemall.goods.application.season;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.HashSet;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.linlinjava.litemall.db.domain.LitemallSeasonRule;

/**
 * Checks a season-rule patch before it is stored. Pure: no Spring, no I/O.
 *
 * <p>The scorer reads {@code terms}, {@code categoryIds} and {@code weights} fail-soft, so a
 * malformed value used to be stored without complaint and then quietly degrade a season: unusable
 * weights fall back to defaults, unusable terms find no products. Until now the admin form was the
 * only gate. These are the same rules the form applies ({@code seasonFormat.ts validateDraft}),
 * enforced where they cannot be bypassed.
 *
 * <p>A patch is partial: a null field means "leave it alone" and is not checked. The one rule that
 * spans two fields — the price band's order — is checked against the stored rule's other bound
 * when the patch carries only one of them.
 */
public final class SeasonRuleValidator {

    static final int NAME_MAX = 63;
    static final int TERMS_MAX_CHARS = 2047;
    static final int CATEGORY_IDS_MAX_CHARS = 1023;
    static final int WEIGHTS_MAX_CHARS = 1023;
    static final int TERM_MAX = 63;
    static final double WEIGHT_MIN = 1.0;
    static final double WEIGHT_MAX = 3.0;
    /** DECIMAL(10,2). */
    private static final BigDecimal PRICE_MAX = new BigDecimal("99999999.99");

    private static final Set<String> WEIGHT_KEYS =
            Set.of("euMultiplier", "freshnessBonusMax", "categoryBoost", "demandWeight");
    private static final Pattern MONTH_DAY = Pattern.compile("^(\\d{2})-(\\d{2})$");
    private static final int[] DAYS_IN_MONTH = {31, 29, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31};

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private SeasonRuleValidator() {
    }

    /**
     * @param patch  the requested change; null fields are untouched and unchecked
     * @param stored the rule as it is stored now, or null when unknown (the cross-field price
     *               check then only runs when the patch carries both bounds)
     * @return the first problem found, naming the field, or empty when the patch may be stored
     */
    public static Optional<String> firstError(LitemallSeasonRule patch, LitemallSeasonRule stored) {
        if (patch == null) {
            return Optional.of("request body is required");
        }
        String error = name(patch.getName());
        if (error == null) {
            error = monthDay("windowStartMd", patch.getWindowStartMd());
        }
        if (error == null) {
            error = monthDay("windowEndMd", patch.getWindowEndMd());
        }
        if (error == null) {
            error = terms(patch.getTerms());
        }
        if (error == null) {
            error = categoryIds(patch.getCategoryIds());
        }
        if (error == null) {
            error = prices(patch, stored);
        }
        if (error == null) {
            error = weights(patch.getWeights());
        }
        return Optional.ofNullable(error);
    }

    private static String name(String name) {
        if (name == null) {
            return null;
        }
        if (name.isBlank()) {
            return "name must not be blank";
        }
        if (name.length() > NAME_MAX) {
            return "name is limited to " + NAME_MAX + " characters";
        }
        return null;
    }

    private static String monthDay(String field, String value) {
        if (value == null) {
            return null;
        }
        Matcher m = MONTH_DAY.matcher(value);
        if (m.matches()) {
            int month = Integer.parseInt(m.group(1));
            int day = Integer.parseInt(m.group(2));
            if (month >= 1 && month <= 12 && day >= 1 && day <= DAYS_IN_MONTH[month - 1]) {
                return null;
            }
        }
        return field + " must be a real date written MM-DD, for example 09-01";
    }

    private static String terms(String json) {
        if (json == null) {
            return null;
        }
        if (json.length() > TERMS_MAX_CHARS) {
            return "terms is limited to " + TERMS_MAX_CHARS + " characters";
        }
        JsonNode node = read(json);
        if (node == null || !node.isArray()) {
            return "terms must be a JSON array of strings";
        }
        Set<String> match = new HashSet<>();
        Set<String> exclude = new HashSet<>();
        for (JsonNode entry : node) {
            if (!entry.isTextual()) {
                return "terms must be a JSON array of strings";
            }
            String term = entry.asText().trim().toLowerCase(Locale.ROOT);
            boolean exclusion = term.startsWith(SeasonTerms.EXCLUSION_PREFIX);
            String bare = exclusion
                    ? term.substring(SeasonTerms.EXCLUSION_PREFIX.length()).trim() : term;
            if (bare.isEmpty()) {
                return "terms must not contain a blank term";
            }
            if (bare.length() > TERM_MAX) {
                return "a term is limited to " + TERM_MAX + " characters: " + bare;
            }
            (exclusion ? exclude : match).add(bare);
        }
        if (match.isEmpty()) {
            return "terms needs at least one match term; a season with none finds no products";
        }
        for (String term : match) {
            if (exclude.contains(term)) {
                return "a term cannot be both matched and excluded: " + term;
            }
        }
        return null;
    }

    private static String categoryIds(String json) {
        if (json == null) {
            return null;
        }
        if (json.length() > CATEGORY_IDS_MAX_CHARS) {
            return "categoryIds is limited to " + CATEGORY_IDS_MAX_CHARS + " characters";
        }
        JsonNode node = read(json);
        if (node == null || !node.isArray()) {
            return "categoryIds must be a JSON array of positive whole numbers";
        }
        for (JsonNode entry : node) {
            if (!entry.isIntegralNumber() || !entry.canConvertToInt() || entry.asInt() <= 0) {
                return "categoryIds must be a JSON array of positive whole numbers";
            }
        }
        return null;
    }

    private static String prices(LitemallSeasonRule patch, LitemallSeasonRule stored) {
        BigDecimal min = patch.getPriceMin();
        BigDecimal max = patch.getPriceMax();
        String error = price("priceMin", min);
        if (error == null) {
            error = price("priceMax", max);
        }
        if (error != null || (min == null && max == null)) {
            return error;
        }
        BigDecimal effectiveMin = min != null ? min : stored == null ? null : stored.getPriceMin();
        BigDecimal effectiveMax = max != null ? max : stored == null ? null : stored.getPriceMax();
        if (effectiveMin != null && effectiveMax != null && effectiveMin.compareTo(effectiveMax) > 0) {
            return "priceMax (" + effectiveMax.toPlainString() + ") is below priceMin ("
                    + effectiveMin.toPlainString() + ")";
        }
        return null;
    }

    private static String price(String field, BigDecimal value) {
        if (value == null) {
            return null;
        }
        if (value.signum() < 0) {
            return field + " must be 0 or more";
        }
        if (value.compareTo(PRICE_MAX) > 0) {
            return field + " is too large";
        }
        return null;
    }

    private static String weights(String json) {
        if (json == null) {
            return null;
        }
        if (json.length() > WEIGHTS_MAX_CHARS) {
            return "weights is limited to " + WEIGHTS_MAX_CHARS + " characters";
        }
        JsonNode node = read(json);
        if (node == null || !node.isObject()) {
            return "weights must be a JSON object";
        }
        var fields = node.fields();
        while (fields.hasNext()) {
            var field = fields.next();
            if (!WEIGHT_KEYS.contains(field.getKey())) {
                return "weights has an unknown key: " + field.getKey();
            }
            JsonNode value = field.getValue();
            if (!value.isNumber() || value.asDouble() < WEIGHT_MIN || value.asDouble() > WEIGHT_MAX) {
                return "weights." + field.getKey() + " must be a number between "
                        + WEIGHT_MIN + " and " + WEIGHT_MAX;
            }
        }
        return null;
    }

    private static JsonNode read(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (Exception ex) {
            return null;
        }
    }
}
