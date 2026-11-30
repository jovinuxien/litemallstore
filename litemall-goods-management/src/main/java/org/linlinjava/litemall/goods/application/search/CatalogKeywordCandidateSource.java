package org.linlinjava.litemall.goods.application.search;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.linlinjava.litemall.db.domain.LitemallCategory;
import org.linlinjava.litemall.db.domain.LitemallGoods;
import org.linlinjava.litemall.db.service.LitemallCategoryService;
import org.linlinjava.litemall.db.service.LitemallGoodsService;
import org.linlinjava.litemall.goods.application.goods.CatalogGoodsCountService;
import org.linlinjava.litemall.goods.infrastructure.configuration.LitemallSearchStatsProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Hot-keyword candidates derived from what the store actually sells — the supply that does not
 * depend on search traffic we do not yet have (spec-dynamic-hot-keywords.md, Part A).
 *
 * <p>Two sources: the names of categories that hold on-sale goods (the navigation's and the
 * sitemap's own emptiness rule), and words / word pairs that recur across on-sale product
 * titles. Candidates are only PROPOSALS: the refresh runs each one against the index and drops
 * those that cannot fill a result page.
 */
@Service
public class CatalogKeywordCandidateSource {

    private static final Logger log = LoggerFactory.getLogger(CatalogKeywordCandidateSource.class);

    private static final int PAGE_SIZE = 200;
    private static final int MIN_TOKEN_LENGTH = 3;

    /**
     * English function words plus the noise CJ titles are full of: counts, sales adjectives,
     * colours, sizes and materials. None of these is something a shopper browses by.
     */
    private static final Set<String> STOP_WORDS = Set.of(
            "the", "and", "for", "with", "without", "from", "into", "your", "that", "this", "these",
            "are", "can", "all", "any", "not", "non", "out", "off", "per", "use", "used", "via",
            "pcs", "pieces", "piece", "pack", "packs", "set", "sets", "lot", "pair", "pairs",
            "units", "unit", "new", "hot", "sale", "style", "type", "model", "version", "design",
            "designed", "support", "pan", "european", "europe", "american", "nordic", "simple",
            "creative", "fashion", "fashionable", "cute", "cool", "high", "quality", "super",
            "ultra", "multi", "function", "functional", "multifunctional", "multifunction",
            "universal", "general", "portable", "household", "home", "large", "small", "big",
            "mini", "medium", "size", "sizes", "long", "short", "thick", "thin", "heavy", "light",
            "duty", "color", "colors", "colour", "colorful", "black", "white", "red", "blue",
            "green", "yellow", "pink", "grey", "gray", "brown", "gold", "silver", "purple",
            "orange", "beige", "transparent", "steel", "stainless", "plastic", "metal", "wood",
            "wooden", "cotton", "iron", "alloy", "aluminum", "silicone", "double", "single", "one",
            "two", "three", "four", "five", "six", "layer", "layers", "inch", "adjustable",
            "waterproof", "durable", "professional", "electric", "automatic", "manual", "indoor",
            "men", "women", "kids", "accessories", "accessory", "supplies", "products", "product",
            "tools", "tool", "other",
            // marketplace / supplier noise that CJ titles carry
            "cross", "border", "tiktok", "temu", "amazon", "walmart", "ebay", "shipping", "prohibited",
            "factory", "supply", "wholesale", "cifbuy", "pick", "service", "jue", "dropshipping",
            // attributes that are not things: they only produce pairs like "solar powered"
            "powered", "mounted", "rechargeable", "operated", "resistant", "anti", "slip", "pre", "lit",
            "modern", "minimalist", "vintage", "artificial", "decorative", "work", "display", "soft",
            // category-name parts that read badly alone ("Festive & Party Supplies")
            "festive");

    private final CatalogGoodsCountService goodsCountService;
    private final LitemallCategoryService categoryService;
    private final LitemallGoodsService goodsService;
    private final LitemallSearchStatsProperties properties;

    public CatalogKeywordCandidateSource(CatalogGoodsCountService goodsCountService,
                                         LitemallCategoryService categoryService,
                                         LitemallGoodsService goodsService,
                                         LitemallSearchStatsProperties properties) {
        this.goodsCountService = goodsCountService;
        this.categoryService = categoryService;
        this.goodsService = goodsService;
        this.properties = properties;
    }

    public enum Kind { CATEGORY, PHRASE, WORD }

    /**
     * One proposal. {@code supply} is how many on-sale products stand behind it, measured in
     * MySQL: the category's on-sale count, or the number of titles containing the term. It is
     * the ranking signal — the index's own hit count is not, because a two-word query also
     * matches products holding the words apart ("garden bed": 2,039 hits, 102 titles).
     */
    public record Candidate(String text, long supply, Kind kind) {
    }

    /** De-duplicated by text (first wins): category names, then title word pairs, then title words. */
    public List<Candidate> candidates() {
        Set<String> stopWords = stopWords();
        Map<String, Candidate> out = new LinkedHashMap<>();
        for (Candidate candidate : categoryCandidates(stopWords)) {
            out.putIfAbsent(candidate.text(), candidate);
        }
        for (Candidate candidate : titleCandidates(stopWords)) {
            out.putIfAbsent(candidate.text(), candidate);
        }
        return new ArrayList<>(out.values());
    }

    /**
     * Names of L1 roots with on-sale goods and of their populated children. A compound name
     * ("Home, Garden & Furniture") is split into its parts — the whole string is a department
     * label, not something anyone types into a search box.
     */
    List<Candidate> categoryCandidates(Set<String> stopWords) {
        Map<String, Candidate> out = new LinkedHashMap<>();
        Map<Integer, Long> countsByRoot = goodsCountService.countsByRoot();
        List<LitemallCategory> roots = categoryService.queryL1();
        for (LitemallCategory root : roots == null ? List.<LitemallCategory>of() : roots) {
            Long rootCount = countsByRoot.get(root.getId());
            if (rootCount == null || rootCount <= 0) {
                continue;
            }
            addNameParts(root.getName(), rootCount, stopWords, out);
            List<LitemallCategory> children = categoryService.queryByPid(root.getId());
            for (LitemallCategory child : children == null ? List.<LitemallCategory>of() : children) {
                long childCount = goodsCountService.countOnSaleInSubtree(child.getId());
                if (childCount > 0) {
                    addNameParts(child.getName(), childCount, stopWords, out);
                }
            }
        }
        return new ArrayList<>(out.values());
    }

    private static void addNameParts(String name, long supply, Set<String> stopWords, Map<String, Candidate> out) {
        if (name == null) {
            return;
        }
        for (String part : name.toLowerCase(Locale.ROOT).split("[,&/()]+")) {
            List<String> tokens = tokens(part);
            if (tokens.isEmpty() || tokens.stream().allMatch(stopWords::contains)) {
                continue;
            }
            String text = String.join(" ", tokens);
            out.putIfAbsent(text, new Candidate(text, supply, Kind.CATEGORY));
        }
    }

    /**
     * Words and adjacent word pairs ranked by how many on-sale TITLES contain them (document
     * frequency — a title repeating a word counts once). A stop word breaks adjacency.
     */
    List<Candidate> titleCandidates(Set<String> stopWords) {
        Map<String, Integer> df = new HashMap<>();
        int page = 1;
        while (true) {
            List<LitemallGoods> batch = goodsService.querySelective(null, null, null, page, PAGE_SIZE, "id", "asc");
            if (batch == null || batch.isEmpty()) {
                break;
            }
            for (LitemallGoods goods : batch) {
                if (!Boolean.TRUE.equals(goods.getIsOnSale())) {
                    continue;
                }
                for (String term : termsOf(goods.getName(), stopWords)) {
                    df.merge(term, 1, Integer::sum);
                }
            }
            if (batch.size() < PAGE_SIZE) {
                break;
            }
            page++;
        }
        int minFrequency = Math.max(1, properties.getCatalogMinTitleFrequency());
        // Word pairs and single words are ranked separately and each gets half of the scan
        // budget: single words always out-count pairs, so one shared ranking would spend the
        // whole budget on "wall", "box", "room" and never reach "string lights".
        List<Map.Entry<String, Integer>> pairs = new ArrayList<>();
        List<Map.Entry<String, Integer>> words = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : df.entrySet()) {
            if (entry.getValue() >= minFrequency) {
                (entry.getKey().indexOf(' ') >= 0 ? pairs : words).add(entry);
            }
        }
        int limit = Math.max(0, properties.getCatalogCandidateScanLimit());
        int wordQuota = limit / 2;
        List<Candidate> out = new ArrayList<>();
        out.addAll(topByFrequency(pairs, limit - wordQuota, Kind.PHRASE, minFrequency));
        out.addAll(topByFrequency(words, wordQuota, Kind.WORD, minFrequency));
        return out;
    }

    private static List<Candidate> topByFrequency(List<Map.Entry<String, Integer>> ranked, int quota,
                                                  Kind kind, int minFrequency) {
        ranked.sort(Comparator.<Map.Entry<String, Integer>>comparingInt(Map.Entry::getValue).reversed()
                .thenComparing(Map.Entry::getKey));
        if (ranked.size() > quota) {
            log.info("hot-keyword catalogue candidates: {} title terms of kind {} meet frequency {} — scanning the top {} only",
                    ranked.size(), kind, minFrequency, quota);
            ranked = ranked.subList(0, quota);
        }
        List<Candidate> out = new ArrayList<>(ranked.size());
        for (Map.Entry<String, Integer> entry : ranked) {
            out.add(new Candidate(entry.getKey(), entry.getValue(), kind));
        }
        return out;
    }

    /** The distinct unigrams and bigrams of one title. */
    static Set<String> termsOf(String title, Set<String> stopWords) {
        Set<String> terms = new HashSet<>();
        String previous = null;
        for (String token : tokens(title)) {
            if (stopWords.contains(token)) {
                previous = null;
                continue;
            }
            terms.add(token);
            if (previous != null && !previous.equals(token)) {
                terms.add(previous + " " + token);
            }
            previous = token;
        }
        return terms;
    }

    /** Lower-cased ASCII-letter runs of at least three letters; everything else separates. */
    static List<String> tokens(String text) {
        List<String> out = new ArrayList<>();
        if (text == null) {
            return out;
        }
        for (String token : text.toLowerCase(Locale.ROOT).split("[^a-z]+")) {
            if (token.length() >= MIN_TOKEN_LENGTH) {
                out.add(token);
            }
        }
        return out;
    }

    private Set<String> stopWords() {
        String extra = properties.getCatalogStopWords();
        if (extra == null || extra.isBlank()) {
            return STOP_WORDS;
        }
        Set<String> all = new HashSet<>(STOP_WORDS);
        for (String word : extra.toLowerCase(Locale.ROOT).split("[,\\s]+")) {
            if (!word.isBlank()) {
                all.add(word);
            }
        }
        return all;
    }

    static Set<String> defaultStopWords() {
        return STOP_WORDS;
    }
}
